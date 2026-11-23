package dev.henny.rocketstart.blockstate;

import dev.henny.rocketstart.RocketStart;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Moves the shape cache of blocks that mods register after the vanilla bootstrap off the main thread.
 *
 * <p>Fabric API calls {@code initCache()} for every state of a block the moment the block is registered, on the main
 * thread and inside the mod entrypoints. Nearly all of that time goes into the constructor of
 * {@code BlockStateBase.Cache} (collision shape, face sturdiness, support shapes). Packs with many wall and stair
 * variants spend minutes there.
 *
 * <p>While the window is open, {@code initCache()} runs as if the block had a dynamic shape: every field except
 * {@code cache} is computed as usual and {@code cache} stays {@code null}. All vanilla readers of {@code cache} fall
 * back to computing the value live when it is {@code null}, exactly as they do for dynamic-shape blocks, so the
 * results are the same. Worker threads then build the cache objects and install them. All fields of the cache are
 * final, so a reader sees either {@code null} or a fully built cache. A failed worker only leaves the live fallback.
 */
public final class LateBlockCaches {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final String PREFIX = "rocketstart.lateBlockCaches";
    private static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty(PREFIX));
    private static final boolean MOD_CLASSES = !"false".equalsIgnoreCase(System.getProperty(PREFIX + ".modClasses"));

    private static volatile Thread owner;
    private static ExecutorService pool;
    private static MethodHandle cacheConstructor;
    private static VarHandle cacheField;

    // Only touched by the owner thread.
    private static BlockState staged;
    private static boolean stagedMod;
    private static List<BlockState> modStates = new ArrayList<>();
    private static volatile Thread modThread;
    private static Block batchBlock;
    private static List<BlockState> batch = new ArrayList<>();

    private static final AtomicInteger deferred = new AtomicInteger();
    private static final AtomicInteger kept = new AtomicInteger();
    private static final AtomicInteger modBuilt = new AtomicInteger();
    private static final AtomicInteger modFailed = new AtomicInteger();
    private static final AtomicReference<Throwable> modFirstFailure = new AtomicReference<>();
    private static final AtomicLong modWaitNanos = new AtomicLong();
    private static final AtomicInteger batches = new AtomicInteger();
    private static final AtomicInteger built = new AtomicInteger();
    private static final AtomicInteger failed = new AtomicInteger();
    private static final AtomicInteger outstanding = new AtomicInteger();
    private static final AtomicLong workerNanos = new AtomicLong();
    private static final AtomicReference<Throwable> firstFailure = new AtomicReference<>();
    private static final Map<String, Object> report = new LinkedHashMap<>();
    private static long openedAt;

    private LateBlockCaches() {}

    /** Opens the window on the calling (main) thread. Called once the vanilla bootstrap is done. */
    public static synchronized void open() {
        if (owner != null || pool != null) return;
        report.clear();
        report.put("aktiv", false);
        if (!ENABLED || !RocketStart.enabled()) {
            report.put("grund", "abgeschaltet");
            return;
        }
        String reason = blockReason();
        if (reason != null) {
            report.put("grund", reason);
            LOGGER.info("[RocketStart] Späte Block-Caches bleiben auf dem Main-Thread: {}", reason);
            return;
        }
        int threads = threadCount();
        AtomicInteger names = new AtomicInteger();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), runnable -> {
                    Thread thread = new Thread(runnable, "RocketStart-SpaetCache-" + names.incrementAndGet());
                    thread.setDaemon(true);
                    thread.setContextClassLoader(loader);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        pool = executor;
        report.put("aktiv", true);
        report.put("threads", threads);
        openedAt = System.nanoTime();
        owner = Thread.currentThread();
    }

    /**
     * Called from {@code initCache()} in place of {@code hasDynamicShape()} for static blocks. Returns true when the
     * cache is built later: the caller then skips building it now.
     */
    public static boolean defer(BlockState state) {
        if (owner != Thread.currentThread()) return false;
        boolean vanilla = VANILLA_CLASS.get(state.getBlock().getClass());
        if (!vanilla && !MOD_CLASSES) {
            kept.incrementAndGet();
            return false;
        }
        staged = state;
        stagedMod = !vanilla;
        return true;
    }

    /**
     * Only vanilla block classes go to the parallel workers, the same rule as the parallel bootstrap. Mod block
     * classes may fill shared lazy shape caches without locking (Diagonal Blocks does), which normally only ever
     * happens on the main thread during registration. Their caches are built later by a single thread, after all mod
     * entrypoints have finished: no two of them run at the same time, and no mod class can still be in the middle of
     * its static initializer on the main thread.
     */
    private static final ClassValue<Boolean> VANILLA_CLASS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return type.getName().startsWith("net.minecraft.");
        }
    };

    /** End of {@code initCache()}: hands the state to a worker once every other field is written. */
    public static void commit(BlockState state) {
        if (owner != Thread.currentThread() || staged != state) return;
        staged = null;
        if (stagedMod) {
            stagedMod = false;
            modStates.add(state);
            return;
        }
        deferred.incrementAndGet();
        Block block = state.getBlock();
        if (block != batchBlock) submitBatch();
        batchBlock = block;
        batch.add(state);
    }

    /**
     * Closes the window and waits for the workers. Caches still missing after the timeout keep the live fallback and
     * are installed whenever their worker finishes.
     */
    public static void close(String hook) {
        if (owner != Thread.currentThread()) return;
        submitBatch();
        owner = null;
        batchBlock = null;
        long waitStart = System.nanoTime();
        boolean complete = awaitWorkers(timeoutMillis());
        long waited = System.nanoTime() - waitStart;
        pool.shutdown();
        startModThread();
        synchronized (LateBlockCaches.class) {
            report.put("geschlossenBei", hook);
            report.put("statesVerschoben", deferred.get());
            report.put("statesModKlassenAufMainThread", kept.get());
            report.put("statesModKlassenNachher", modStates.size());
            report.put("bloecke", batches.get());
            report.put("cachesGebaut", built.get());
            report.put("fehlgeschlagen", failed.get());
            report.put("workerZeitMs", TimeUnit.NANOSECONDS.toMillis(workerNanos.get()));
            report.put("fensterMs", TimeUnit.NANOSECONDS.toMillis(waitStart - openedAt));
            report.put("warteZeitMs", TimeUnit.NANOSECONDS.toMillis(waited));
            report.put("vollstaendig", complete);
        }
        LOGGER.info("[RocketStart] Späte Block-Caches: {} States aus {} Blöcken im Hintergrund gebaut ({} ms Worker-Zeit,"
                        + " {} ms gewartet{})", built.get(), batches.get(),
                TimeUnit.NANOSECONDS.toMillis(workerNanos.get()), TimeUnit.NANOSECONDS.toMillis(waited),
                complete ? "" : ", Rest läuft weiter");
        if (failed.get() > 0) {
            LOGGER.warn("[RocketStart] {} späte Block-Caches fehlgeschlagen, diese States rechnen live",
                    failed.get(), firstFailure.get());
        }
    }

    /** Waits for the mod-class cache thread without counting it as a user-visible wait (background bookkeeping). */
    public static void joinModThread(long timeoutMillis) {
        Thread thread = modThread;
        if (thread == null || thread == Thread.currentThread()) return;
        try {
            thread.join(timeoutMillis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Waits for the mod-class caches, e.g. before a level is joined. Without the caches the game is only slower. */
    public static void awaitModCaches(String what) {
        Thread thread = modThread;
        if (thread == null || !thread.isAlive() || thread == Thread.currentThread()) return;
        long start = System.nanoTime();
        try {
            thread.join(timeoutMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        long waited = System.nanoTime() - start;
        modWaitNanos.addAndGet(waited);
        synchronized (LateBlockCaches.class) {
            report.put("modWarteZeitMs", TimeUnit.NANOSECONDS.toMillis(modWaitNanos.get()));
            report.put("modGewartetBei", what);
        }
    }

    public static synchronized Map<String, Object> reportSection() {
        Map<String, Object> section = new LinkedHashMap<>(report);
        if (modThread != null) section.put("modFertig", !modThread.isAlive());
        return section;
    }

    /** Builds the mod-class caches one after another on a single background thread. */
    private static void startModThread() {
        List<BlockState> states = modStates;
        modStates = new ArrayList<>();
        if (states.isEmpty()) return;
        long start = System.nanoTime();
        Thread thread = new Thread(() -> {
            for (BlockState state : states) {
                try {
                    Object cache = cacheConstructor.invoke(state);
                    cacheField.setRelease((BlockBehaviour.BlockStateBase) state, cache);
                    modBuilt.incrementAndGet();
                } catch (Throwable failure) {
                    modFailed.incrementAndGet();
                    modFirstFailure.compareAndSet(null, failure);
                }
            }
            long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            synchronized (LateBlockCaches.class) {
                report.put("modStates", states.size());
                report.put("modGebaut", modBuilt.get());
                report.put("modFehlgeschlagen", modFailed.get());
                report.put("modDauerMs", took);
            }
            LOGGER.info("[RocketStart] Späte Block-Caches der Mod-Klassen: {} States nachträglich gebaut in {} ms",
                    modBuilt.get(), took);
            if (modFailed.get() > 0) {
                LOGGER.warn("[RocketStart] {} Block-Caches von Mod-Klassen fehlgeschlagen, diese States rechnen live",
                        modFailed.get(), modFirstFailure.get());
            }
        }, "RocketStart-SpaetCache-Mod");
        thread.setDaemon(true);
        thread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
        // Lower priority: the resource reload on the other cores comes first.
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        modThread = thread;
        thread.start();
    }

    private static void submitBatch() {
        if (batch.isEmpty()) return;
        List<BlockState> states = batch;
        batch = new ArrayList<>();
        batches.incrementAndGet();
        outstanding.incrementAndGet();
        try {
            pool.execute(() -> build(states));
        } catch (RuntimeException rejected) {
            outstanding.decrementAndGet();
            // No worker: build here, as vanilla would have.
            build(states);
        }
    }

    private static void build(List<BlockState> states) {
        long start = System.nanoTime();
        try {
            for (BlockState state : states) {
                try {
                    Object cache = cacheConstructor.invoke(state);
                    cacheField.setRelease((BlockBehaviour.BlockStateBase) state, cache);
                    built.incrementAndGet();
                } catch (Throwable failure) {
                    failed.incrementAndGet();
                    firstFailure.compareAndSet(null, failure);
                }
            }
        } finally {
            workerNanos.addAndGet(System.nanoTime() - start);
            synchronized (outstanding) {
                if (outstanding.decrementAndGet() == 0) outstanding.notifyAll();
            }
        }
    }

    private static boolean awaitWorkers(long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        synchronized (outstanding) {
            while (outstanding.get() > 0) {
                long left = deadline - System.nanoTime();
                if (left <= 0) return false;
                try {
                    TimeUnit.NANOSECONDS.timedWait(outstanding, left);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return true;
    }

    public static boolean isVanillaClass(Block block) {
        return VANILLA_CLASS.get(block.getClass());
    }

    /** Constructor of {@code BlockStateBase.Cache} as {@code (BlockState) -> Object}, or null if unavailable. */
    static synchronized MethodHandle cacheConstructor() {
        bindQuietly();
        return cacheConstructor;
    }

    static synchronized VarHandle cacheField() {
        bindQuietly();
        return cacheField;
    }

    private static void bindQuietly() {
        if (cacheConstructor != null) return;
        try {
            bindCache();
        } catch (Throwable ignored) {
            cacheConstructor = null;
            cacheField = null;
        }
    }

    /** Null when the window may open, otherwise why not. */
    private static String blockReason() {
        try {
            if (!bindCache()) return "Cache-Klasse nicht gefunden";
        } catch (Throwable error) {
            return "Cache-Klasse nicht zugreifbar: " + error;
        }
        if (threadCount() < 1) return "keine Worker-Threads";
        InitCacheMixinAudit.Result audit = InitCacheMixinAudit.audit(BlockBehaviour.BlockStateBase.class);
        report.put("bekannteMixins", List.copyOf(audit.known()));
        if (!audit.unknown().isEmpty()) {
            report.put("unbekannteMixins", List.copyOf(audit.unknown()));
            return "unbekannte Mixins in initCache: " + audit.unknown();
        }
        return null;
    }

    /** Finds the nested cache class and the field holding it by type, so it works with every mapping. */
    private static boolean bindCache() throws ReflectiveOperationException {
        Class<?> base = BlockBehaviour.BlockStateBase.class;
        for (Class<?> nested : base.getDeclaredClasses()) {
            Constructor<?> constructor;
            try {
                constructor = nested.getDeclaredConstructor(BlockState.class);
            } catch (NoSuchMethodException notThisOne) {
                continue;
            }
            Field holder = null;
            for (Field field : base.getDeclaredFields()) {
                if (field.getType() != nested || Modifier.isStatic(field.getModifiers())) continue;
                if (holder != null) return false;
                holder = field;
            }
            if (holder == null || Modifier.isFinal(holder.getModifiers())) continue;
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(base, MethodHandles.lookup());
            MethodHandles.Lookup nestedLookup = MethodHandles.privateLookupIn(nested, MethodHandles.lookup());
            cacheConstructor = nestedLookup.unreflectConstructor(constructor)
                    .asType(MethodType.methodType(Object.class, BlockState.class));
            cacheField = lookup.unreflectVarHandle(holder);
            return true;
        }
        return false;
    }

    private static int threadCount() {
        int cores = Runtime.getRuntime().availableProcessors();
        // The main thread mostly waits for these workers at the end of the constructor; leave one core for it and one
        // for the OS.
        int fallback = Math.max(1, Math.min(14, cores - 2));
        try {
            return Integer.parseInt(System.getProperty(PREFIX + ".threads", Integer.toString(fallback)).trim());
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    private static long timeoutMillis() {
        try {
            return Long.parseLong(System.getProperty(PREFIX + ".timeoutMs", "60000").trim());
        } catch (NumberFormatException invalid) {
            return 60000L;
        }
    }
}
