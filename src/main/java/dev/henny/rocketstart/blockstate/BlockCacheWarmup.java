package dev.henny.rocketstart.blockstate;

import dev.henny.rocketstart.BootstrapShapes;
import dev.henny.rocketstart.RocketStart;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Computes the block state caches of the vanilla bootstrap on several cores.
 *
 * <p>{@code Blocks.<clinit>} calls {@code initCache()} for every registered state. Running workers from inside that
 * static initializer could deadlock as soon as a worker touches {@code Blocks}. Instead the calls are only collected
 * there and computed once the class is fully initialized: right after {@code FireBlock.bootStrap()} (which triggers
 * {@code Blocks.<clinit>}) and, as a fallback, at the end of {@code Bootstrap.bootStrap()}. Nothing reads the caches
 * in between; mod entrypoints run much later in the Minecraft constructor.
 */
public final class BlockCacheWarmup {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final String PREFIX = "rocketstart.parallelBlockCaches";
    private static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty(PREFIX));
    private static final String VERIFY = System.getProperty("rocketstart.verifyBlockCaches", "false");
    private static final int MIN_PARALLEL_STATES = 512;
    private static final int VERIFY_SAMPLE = 2048;
    private static final String FERRITE_IMPL = "malte0811.ferritecore.impl.BlockStateCacheImpl";

    private static final List<BlockState> pending = new ArrayList<>();
    private static final Map<String, Object> report = Collections.synchronizedMap(new LinkedHashMap<>());
    private static volatile Thread sessionThread;
    private static volatile boolean ferriteWrapSeen;
    private static volatile boolean ferriteDeferral;
    private static boolean snowFirst;
    private static List<BlockState> verifyStates = List.of();

    private BlockCacheWarmup() {}

    public static boolean enabled() {
        return ENABLED && RocketStart.enabled();
    }

    /** Starts collecting on the calling thread; see {@link BootstrapShapes#run}. */
    public static void beginSession() {
        if (!enabled()) return;
        synchronized (pending) {
            pending.clear();
        }
        report.clear();
        sessionThread = Thread.currentThread();
    }

    public static void endSession() {
        if (sessionThread == null) return;
        sessionThread = null;
        if (!report.containsKey("modus")) {
            report.put("modus", "inaktiv");
            LOGGER.info("[RocketStart] Block-Caches: keine States aus Blocks.<clinit> abgefangen, Vanilla-Pfad");
        }
        synchronized (pending) {
            if (!pending.isEmpty()) {
                // Only reached when the bootstrap failed before flushing; the game is crashing anyway.
                LOGGER.warn("[RocketStart] {} Block-States ohne berechneten Cache verworfen", pending.size());
                pending.clear();
            }
        }
    }

    /** Called instead of {@code initCache()} in the bootstrap loop. Returns false to run it right away. */
    public static boolean defer(BlockState state) {
        if (sessionThread != Thread.currentThread() || solidDebugging()) return false;
        synchronized (pending) {
            pending.add(state);
        }
        return true;
    }

    /** FerriteCore's cache deduplication is not thread-safe; workers skip it and the main thread replays it. */
    public static boolean deferFerritePost() {
        if (ParallelInit.onWorker()) return ferriteDeferral;
        ferriteWrapSeen = true;
        return false;
    }

    /** Computes all collected caches. Safe to call repeatedly and from any hook. */
    public static void flush(String hook) {
        List<BlockState> states;
        synchronized (pending) {
            if (pending.isEmpty() || sessionThread != Thread.currentThread()) return;
            states = new ArrayList<>(pending);
            pending.clear();
        }
        long start = System.nanoTime();
        ferriteDeferral = false;
        report.put("aufgerufenVon", hook);
        report.put("statesGesamt", states.size());

        // States of the first block (air) are computed on this thread: warms up mod hooks and covers lookups of
        // EmptyBlockGetter's air state.
        int warmup = 0;
        Block first = states.get(0).getBlock();
        while (warmup < states.size() && states.get(warmup).getBlock() == first) states.get(warmup++).initCache();
        List<BlockState> rest = states.subList(warmup, states.size());

        String serialReason = null;
        int threads = 0;
        snowFirst = false;
        try {
            threads = threadCount();
            serialReason = serialReason(rest, threads);
        } catch (Throwable error) {
            LOGGER.warn("[RocketStart] Prüfung für parallele Block-Caches fehlgeschlagen, berechne seriell", error);
            serialReason = "Prüfung fehlgeschlagen: " + error;
            ferriteDeferral = false;
        }

        if (serialReason != null) {
            for (BlockState state : rest) state.initCache();
            report.put("modus", "seriell");
            report.put("grund", serialReason);
            report.put("statesParallel", 0);
            report.put("statesSeriell", states.size());
            report.put("dauerMs", millis(System.nanoTime() - start));
            LOGGER.info("[RocketStart] Block-Caches seriell berechnet ({} States, {} ms): {}", states.size(),
                    millis(System.nanoTime() - start), serialReason);
            return;
        }

        // Vanilla shapes call Block.asItem() (scaffolding), which would run Items.<clinit> with all item
        // registrations and their mod callbacks on a worker. Initialize it here, on the bootstrap thread.
        long itemsStart = System.nanoTime();
        java.util.Objects.requireNonNull(net.minecraft.world.item.Items.AIR);
        report.put("itemsInitMs", millis(System.nanoTime() - itemsStart));

        if (snowFirst) {
            List<BlockState> others = new ArrayList<>(rest.size());
            int snow = 0;
            for (BlockState state : rest) {
                if (state.getBlock() == net.minecraft.world.level.block.Blocks.SNOW) {
                    state.initCache();
                    snow++;
                } else {
                    others.add(state);
                }
            }
            warmup += snow;
            report.put("schneeVorab", snow);
            rest = others;
        }

        MethodHandle ferriteReplay = ferriteDeferral ? ferritePostHandle() : null;
        ParallelInit.Outcome outcome = ParallelInit.run(rest, BlockCacheWarmup::parallelEligible,
                BlockState::getBlock, new ParallelInit.Hooks<>() {
                    @Override
                    public void parallel(BlockState state) {
                        state.initCache();
                    }

                    @Override
                    public void serial(BlockState state) {
                        state.initCache();
                    }

                    @Override
                    public void afterParallel(BlockState state) {
                        if (ferriteReplay != null) replayFerrite(ferriteReplay, state);
                    }
                }, threads, stallMillis(), "RocketStart-BlockCache");
        // ferriteDeferral stays set: a worker that hung and resumes later must still skip the deduplication.

        long total = System.nanoTime() - start;
        report.put("modus", "parallel");
        report.put("threads", outcome.threads());
        report.put("statesParallel", outcome.parallel());
        report.put("statesSeriell", outcome.serial() + warmup);
        report.put("statesFehlgeschlagen", outcome.failed());
        report.put("haengerErkannt", outcome.stalled());
        report.put("parallelPhaseMs", millis(outcome.parallelNanos()));
        report.put("dauerMs", millis(total));
        if (outcome.stalled()) {
            LOGGER.warn("[RocketStart] Block-Cache-Worker hängen seit {} ms, Rest seriell berechnet: {}", stallMillis(),
                    Arrays.toString(outcome.stuckWorkers()));
            for (Thread stuck : outcome.stuckWorkers()) {
                LOGGER.warn("[RocketStart] Stack von {}: {}", stuck.getName(), Arrays.toString(stuck.getStackTrace()));
            }
        }
        if (outcome.firstFailure() != null) {
            LOGGER.warn("[RocketStart] {} Block-Caches im Worker fehlgeschlagen, seriell wiederholt", outcome.failed(),
                    outcome.firstFailure());
        }
        LOGGER.info("[RocketStart] Block-Caches: {} States parallel auf {} Threads, {} seriell in {} ms (parallele Phase {} ms)",
                outcome.parallel(), outcome.threads(), outcome.serial() + warmup, millis(total),
                millis(outcome.parallelNanos()));
        if (!"false".equalsIgnoreCase(VERIFY)) verifyStates = rest;
    }

    private static String serialReason(List<BlockState> states, int threads) {
        if (!enabled()) return "abgeschaltet";
        if (threads < 2) return "zu wenige Threads (" + threads + ")";
        if (solidDebugging()) return "DEBUG_CALCULATE_SOLID aktiv";
        if (onClassInitializer()) return "Aufruf innerhalb einer Klasseninitialisierung";
        int eligible = 0;
        for (BlockState state : states) if (parallelEligible(state)) eligible++;
        report.put("statesVanilla", eligible);
        if (eligible < MIN_PARALLEL_STATES) return "zu wenige Vanilla-States (" + eligible + ")";

        InitCacheMixinAudit.Result audit = InitCacheMixinAudit.audit(BlockBehaviour.BlockStateBase.class);
        report.put("bekannteMixins", List.copyOf(audit.known()));
        if (!audit.unknown().isEmpty()) {
            report.put("unbekannteMixins", List.copyOf(audit.unknown()));
            return "unbekannte Mixins in initCache: " + audit.unknown();
        }
        // The Ferrite wrapper firing for the serial air state is runtime proof, even if the audit missed it.
        if (audit.ferrite() || ferriteWrapSeen) {
            if (!ferriteWrapSeen || ferritePostHandle() == null) return "FerriteCore-Deduplizierung nicht abfangbar";
            ferriteDeferral = true;
        }
        snowFirst = audit.snowFirst();
        report.put("ferriteNachgeholt", ferriteDeferral);
        report.put("ferriteWrapperGesehen", ferriteWrapSeen);
        return null;
    }

    /** Vanilla blocks run on workers; anything a mod registered or subclassed stays on the main thread. */
    static boolean parallelEligible(BlockState state) {
        Block block = state.getBlock();
        if (!block.getClass().getName().startsWith("net.minecraft.")) return false;
        var key = BuiltInRegistries.BLOCK.getKey(block);
        return key != null && "minecraft".equals(key.getNamespace());
    }

    /** Debug mode: recomputes a sample serially and compares every field. Runs after the shape cache is closed. */
    public static void verifyIfRequested() {
        List<BlockState> states = verifyStates;
        verifyStates = List.of();
        if (states.isEmpty()) return;
        long start = System.nanoTime();
        boolean all = "all".equalsIgnoreCase(VERIFY);
        int step = all ? 1 : Math.max(1, states.size() / VERIFY_SAMPLE);
        StateCacheSnapshot snapshot = new StateCacheSnapshot(BlockBehaviour.BlockStateBase.class);
        int checked = 0;
        int mismatches = 0;
        for (int i = 0; i < states.size(); i += step) {
            BlockState state = states.get(i);
            Map<String, Object> parallel = snapshot.capture(state);
            state.initCache();
            List<String> differences = StateCacheSnapshot.differences(snapshot.capture(state), parallel);
            checked++;
            if (!differences.isEmpty()) {
                mismatches++;
                if (mismatches <= 20) LOGGER.warn("[RocketStart] Block-Cache weicht ab bei {}: {}", state, differences);
            }
        }
        report.put("verifiziert", checked);
        report.put("abweichungen", mismatches);
        LOGGER.info("[RocketStart] Block-Cache-Prüfung: {} States seriell nachgerechnet, {} Abweichungen ({} ms)",
                checked, mismatches, millis(System.nanoTime() - start));
    }

    public static Map<String, Object> reportSection() {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("aktiv", enabled());
        synchronized (report) {
            section.putAll(report);
        }
        section.put("formpruefungTreffer", BootstrapShapes.lastHits());
        return section;
    }

    private static boolean onClassInitializer() {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame -> "<clinit>".equals(frame.getMethodName())));
    }

    private static boolean solidDebugging() {
        //? if >=26.3 {
        return net.minecraft.SharedConstants.DEBUG_CALCULATE_SOLID;
        //?} else {
        /*return false;
        *///?}
    }

    private static int threadCount() {
        int cores = Runtime.getRuntime().availableProcessors();
        int fallback = Math.min(8, cores - 1);
        try {
            return Integer.parseInt(System.getProperty(PREFIX + ".threads", Integer.toString(fallback)).trim());
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    private static long stallMillis() {
        try {
            return Long.parseLong(System.getProperty(PREFIX + ".timeoutMs", "5000").trim());
        } catch (NumberFormatException invalid) {
            return 5000L;
        }
    }

    private static MethodHandle ferritePostHandle() {
        try {
            Class<?> impl = Class.forName(FERRITE_IMPL, false, BlockCacheWarmup.class.getClassLoader());
            return MethodHandles.publicLookup().findStatic(impl, "deduplicateCachePost",
                    MethodType.methodType(void.class, BlockBehaviour.BlockStateBase.class));
        } catch (ReflectiveOperationException | LinkageError missing) {
            return null;
        }
    }

    private static void replayFerrite(MethodHandle post, BlockState state) {
        try {
            post.invoke((BlockBehaviour.BlockStateBase) state);
        } catch (RuntimeException | Error error) {
            throw error;
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        }
    }

    private static long millis(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }
}
