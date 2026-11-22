package dev.henny.rocketstart.net;

import dev.henny.rocketstart.RocketStart;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Moves known fire-and-forget network calls of other mods off the main thread before the main menu: telemetry
 * pings and update checks whose result is only shown later, if at all. Each call runs once, in order, on one daemon
 * thread. Calls with a result the caller needs right away are never listed here.
 */
public final class BackgroundCalls {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final boolean SWITCH = !"false".equalsIgnoreCase(System.getProperty("rocketstart.backgroundNetwork"));
    private static final List<Map<String, Object>> CALLS = new ArrayList<>();
    private static ExecutorService executor;

    private BackgroundCalls() {}

    /** Returns false if the caller must run {@code call} itself. */
    public static boolean defer(String name, Runnable call) {
        if (!SWITCH || !RocketStart.beforeMenu()) return false;
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("aufruf", name);
        entry.put("thread", Thread.currentThread().getName());
        synchronized (CALLS) {
            CALLS.add(entry);
            if (executor == null) {
                executor = Executors.newSingleThreadExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "RocketStart-Netz");
                    thread.setDaemon(true);
                    return thread;
                });
            }
        }
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        executor.execute(() -> {
            Thread.currentThread().setContextClassLoader(loader);
            long start = System.nanoTime();
            try {
                call.run();
                entry.put("ergebnis", "ok");
            } catch (Throwable failure) {
                entry.put("ergebnis", failure.toString());
                LOGGER.debug("[RocketStart] Hintergrundaufruf {} fehlgeschlagen", name, failure);
            } finally {
                entry.put("dauerMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            }
        });
        LOGGER.info("[RocketStart] {} läuft im Hintergrund statt auf dem Main-Thread", name);
        return true;
    }

    public static List<Map<String, Object>> reportSection() {
        synchronized (CALLS) {
            List<Map<String, Object>> copy = new ArrayList<>();
            for (Map<String, Object> call : CALLS) copy.add(new LinkedHashMap<>(call));
            return copy;
        }
    }
}
