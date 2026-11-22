package dev.henny.rocketstart.net;

import dev.henny.rocketstart.RocketStart;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs Xaero's blocking startup HTTP checks on one background daemon thread (FIFO, so the Patreon check always
 * finishes before the version checks that read its result). The "outdated" bookkeeping that Xaero's
 * {@code loadLater} does right after the version check is replayed on the client thread once the result is in.
 */
public final class XaeroNetwork {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final AtomicInteger PENDING_VERSION_CHECKS = new AtomicInteger();
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static final List<Map<String, Object>> TASKS = new ArrayList<>();
    private static ExecutorService executor;

    private XaeroNetwork() {}

    @FunctionalInterface
    interface Step {
        void run() throws Exception;
    }

    public static boolean enabled() {
        return RocketStart.enabled() && !"false".equalsIgnoreCase(System.getProperty("rocketstart.xaeroAsync"));
    }

    private static boolean active() {
        return enabled() && RocketStart.beforeMenu();
    }

    /** {@code XaeroLibClient.load}: the check is idempotent and locks on its own state, later callers simply wait. */
    public static boolean deferPatreon(Runnable original) {
        if (!active()) return false;
        return submit("xaero.lib.patreon.Patreon.checkPatreon", original, null);
    }

    /** {@code HudMod.loadLater}: version check of Xaero's Minimap. */
    public static boolean deferMinimapVersionCheck(Object hudMod, Runnable original) {
        if (!active()) return false;
        Step registration;
        try {
            registration = minimapRegistration(hudMod);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            warnOnce("Minimap-Versionsprüfung bleibt synchron", error);
            return false;
        }
        return submit("xaero.common.misc.Internet.checkModVersion", original, registration);
    }

    /** {@code WorldMap.loadLater}: version check of Xaero's World Map. */
    public static boolean deferWorldMapVersionCheck(Object worldMap, Runnable original) {
        if (!active()) return false;
        Step registration;
        try {
            registration = worldMapRegistration(worldMap);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            warnOnce("World-Map-Versionsprüfung bleibt synchron", error);
            return false;
        }
        return submit("xaero.map.misc.Internet.checkModVersion", original, registration);
    }

    /** While a deferred version check is pending, Xaero must not clear its "outdated" flag from a screen render. */
    public static boolean holdOutdatedReset() {
        return PENDING_VERSION_CHECKS.get() > 0;
    }

    public static Map<String, Object> reportSection() {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("async", enabled());
        synchronized (TASKS) {
            section.put("deferred", new ArrayList<>(TASKS));
        }
        return section;
    }

    private static boolean submit(String name, Runnable call, Step followUp) {
        boolean versionCheck = followUp != null;
        if (versionCheck) PENDING_VERSION_CHECKS.incrementAndGet();
        long queuedAt = ManagementFactory.getRuntimeMXBean().getUptime();
        try {
            executor().execute(() -> {
                long start = System.nanoTime();
                String result = "ok";
                try {
                    call.run();
                } catch (Throwable error) {
                    result = error.toString();
                    LOGGER.warn("[RocketStart] Xaero-Netzwerkaufruf {} im Hintergrund fehlgeschlagen", name, error);
                }
                record(name, queuedAt, (System.nanoTime() - start) / 1_000_000L, result);
                if (versionCheck) runOnClient(name, followUp);
            });
            return true;
        } catch (Throwable error) {
            if (versionCheck) PENDING_VERSION_CHECKS.decrementAndGet();
            warnOnce("Xaero-Netzwerkaufrufe bleiben synchron", error);
            return false;
        }
    }

    private static void runOnClient(String name, Step followUp) {
        Runnable task = () -> {
            try {
                followUp.run();
            } catch (Throwable error) {
                LOGGER.warn("[RocketStart] Xaero-Update-Hinweis nach {} konnte nicht registriert werden", name, error);
            } finally {
                PENDING_VERSION_CHECKS.decrementAndGet();
            }
        };
        try {
            Minecraft.getInstance().execute(task);
        } catch (Throwable error) {
            PENDING_VERSION_CHECKS.decrementAndGet();
            LOGGER.warn("[RocketStart] Xaero-Update-Hinweis nach {} konnte nicht eingeplant werden", name, error);
        }
    }

    private static void record(String name, long queuedAt, long millis, String result) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("call", name);
        task.put("queuedAtMs", queuedAt);
        task.put("ms", millis);
        task.put("result", result);
        synchronized (TASKS) {
            TASKS.add(task);
        }
        LOGGER.info("[RocketStart] {} lief im Hintergrund ({} ms statt auf dem Main-Thread)", name, millis);
    }

    private static synchronized ExecutorService executor() {
        if (executor == null) {
            executor = Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "RocketStart-Xaero-Netz");
                thread.setDaemon(true);
                return thread;
            });
        }
        return executor;
    }

    private static void warnOnce(String message, Throwable error) {
        if (WARNED.compareAndSet(false, true)) LOGGER.warn("[RocketStart] {}: {}", message, error.toString());
    }

    // Mirrors HudMod.loadLater right after Internet.checkModVersion(this).
    static Step minimapRegistration(Object mod) throws ReflectiveOperationException {
        Class<?> type = mod.getClass();
        Method isOutdated = type.getMethod("isOutdated");
        Method getPatreon = type.getMethod("getPatreon");
        Method getModJar = type.getMethod("getModJAR");
        Method getVersionId = type.getMethod("getVersionID");
        Method getLatestVersion = type.getMethod("getLatestVersion");
        Method getLatestMd5 = type.getMethod("getLatestVersionMD5");
        Method ignore = loadLaterLambda(type, "xaero.common.HudMod");
        PatreonApi patreon = PatreonApi.of(type.getClassLoader());
        return () -> {
            if (!(Boolean) isOutdated.invoke(mod)) return;
            Object patreonMod = getPatreon.invoke(mod);
            if (patreonMod == null) return;
            patreon.register(patreonMod, getModJar.invoke(mod), getVersionId.invoke(mod), getLatestVersion.invoke(mod),
                    getLatestMd5.invoke(mod), () -> invokeIgnore(ignore, mod));
        };
    }

    // Mirrors WorldMap.loadLater right after Internet.checkModVersion().
    static Step worldMapRegistration(Object worldMap) throws ReflectiveOperationException {
        Class<?> type = worldMap.getClass();
        Class<?> base = superclass(type, "xaero.map.WorldMap");
        Field isOutdated = staticField(base, "isOutdated");
        Field modJar = staticField(base, "modJAR");
        Field latestVersion = staticField(base, "latestVersion");
        Field latestMd5 = staticField(base, "latestVersionMD5");
        Method getVersionId = type.getMethod("getVersionID");
        Method getFileLayoutId = findMethod(type, "getFileLayoutID");
        Method ignore = loadLaterLambda(type, "xaero.map.WorldMap");
        PatreonApi patreon = PatreonApi.of(type.getClassLoader());
        return () -> {
            if (!isOutdated.getBoolean(null)) return;
            Object patreonMod = patreon.mods().get(getFileLayoutId.invoke(worldMap));
            if (patreonMod == null) return;
            patreon.register(patreonMod, modJar.get(null), getVersionId.invoke(worldMap), latestVersion.get(null),
                    latestMd5.get(null), () -> invokeIgnore(ignore, worldMap));
        };
    }

    private static void invokeIgnore(Method ignore, Object target) {
        try {
            ignore.invoke(target);
        } catch (ReflectiveOperationException error) {
            LOGGER.warn("[RocketStart] Xaero-Update konnte nicht ignoriert werden", error);
        }
    }

    private record PatreonApi(Method getMods, Method addOutdatedMod, Field modJar, Field currentVersion,
            Field latestVersion, Field md5, Field onVersionIgnore) {
        static PatreonApi of(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> patreon = Class.forName("xaero.lib.patreon.Patreon", false, loader);
            Class<?> mod = Class.forName("xaero.lib.patreon.PatreonMod", false, loader);
            Field onVersionIgnore = mod.getField("onVersionIgnore");
            if (onVersionIgnore.getType() != Runnable.class) throw new NoSuchFieldException("onVersionIgnore");
            return new PatreonApi(patreon.getMethod("getMods"), patreon.getMethod("addOutdatedMod", Object.class),
                    mod.getField("modJar"), mod.getField("currentVersion"), mod.getField("latestVersion"),
                    mod.getField("md5"), onVersionIgnore);
        }

        Map<?, ?> mods() throws ReflectiveOperationException {
            return (Map<?, ?>) getMods.invoke(null);
        }

        void register(Object patreonMod, Object jar, Object version, Object latest, Object hash, Runnable onIgnore)
                throws ReflectiveOperationException {
            modJar.set(patreonMod, jar);
            currentVersion.set(patreonMod, version);
            latestVersion.set(patreonMod, latest);
            md5.set(patreonMod, hash);
            onVersionIgnore.set(patreonMod, onIgnore);
            addOutdatedMod.invoke(null, patreonMod);
        }
    }

    /** The "ignore this update" callback is the only lambda created in loadLater; refuse to guess otherwise. */
    static Method loadLaterLambda(Class<?> type, String owner) throws ReflectiveOperationException {
        Class<?> declaring = superclass(type, owner);
        Method found = null;
        for (Method method : declaring.getDeclaredMethods()) {
            if (method.getName().startsWith("lambda$loadLater$") && method.getParameterCount() == 0
                    && method.getReturnType() == void.class && !Modifier.isStatic(method.getModifiers())) {
                if (found != null) throw new NoSuchMethodException("ambiguous loadLater lambda in " + owner);
                found = method;
            }
        }
        if (found == null) throw new NoSuchMethodException("loadLater lambda in " + owner);
        found.setAccessible(true);
        return found;
    }

    static Class<?> superclass(Class<?> type, String name) throws ClassNotFoundException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (current.getName().equals(name)) return current;
        }
        throw new ClassNotFoundException(name);
    }

    private static Field staticField(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getField(name);
        if (!Modifier.isStatic(field.getModifiers())) throw new NoSuchFieldException(name);
        return field;
    }

    static Method findMethod(Class<?> type, String name) throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == 0) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        throw new NoSuchMethodException(name);
    }
}
