package dev.henny.rocketstart;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * {@code GLX._getCpuInfo()} asks OSHI for the CPU name (JNA and WMI on Windows) when the render device is created,
 * on the main thread in the client constructor. The result only depends on the machine, so RocketStart computes
 * it during the vanilla bootstrap on a background thread with the original method. Every caller then gets that
 * value; a caller that comes too early waits for it instead of running the method a second time.
 */
public final class CpuInfoPrefetch {
    private static final boolean SWITCH = !"false".equalsIgnoreCase(System.getProperty("rocketstart.cpuInfoPrefetch"));
    private static volatile CompletableFuture<String> result;
    private static volatile Thread worker;
    private static volatile long computeNanos = -1L;
    private static volatile long waitedNanos;

    private CpuInfoPrefetch() {}

    public static void start(Runnable call) {
        if (!SWITCH || !RocketStart.enabled() || result != null) return;
        var future = new CompletableFuture<String>();
        Thread thread = new Thread(() -> {
            long start = System.nanoTime();
            try {
                call.run();
            } catch (Throwable ignored) {
                // The original catches everything itself; complete in any case so callers never wait forever.
            } finally {
                computeNanos = System.nanoTime() - start;
                if (!future.isDone()) future.complete(null);
            }
        }, "RocketStart-CPU-Info");
        thread.setDaemon(true);
        worker = thread;
        result = future;
        thread.start();
    }

    /** Wraps {@code GLX._getCpuInfo()}. */
    public static String get(Supplier<String> original) {
        CompletableFuture<String> future = result;
        if (future == null || Thread.currentThread() == worker) {
            String value = original.get();
            if (future != null && Thread.currentThread() == worker) future.complete(value);
            return value;
        }
        String value;
        if (future.isDone()) {
            value = future.join();
        } else {
            long start = System.nanoTime();
            value = future.join();
            waitedNanos += System.nanoTime() - start;
        }
        // The worker ran the original to the end (it caches its result); null only if it did not return.
        return value != null ? value : original.get();
    }

    public static Map<String, Object> reportSection() {
        var section = new LinkedHashMap<String, Object>();
        section.put("aktiv", result != null);
        section.put("dauerImHintergrundMs", computeNanos < 0L ? -1L : TimeUnit.NANOSECONDS.toMillis(computeNanos));
        section.put("gewartetMs", TimeUnit.NANOSECONDS.toMillis(waitedNanos));
        return section;
    }
}
