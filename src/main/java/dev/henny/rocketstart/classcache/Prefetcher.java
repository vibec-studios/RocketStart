package dev.henny.rocketstart.classcache;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;

/**
 * Loads (without initialising) the classes of the last start in their recorded order on daemon threads, so the
 * main thread finds them already defined. Only classes the cache can serve are loaded, so the workers do not compete
 * for Mixin's global lock.
 */
final class Prefetcher {
    final int threads;
    final LongAdder loaded = new LongAdder();
    final LongAdder failed = new LongAdder();
    final LongAdder skipped = new LongAdder();
    private final List<String> order;
    private final ClassLoader loader;
    private final Predicate<String> serveable;
    private final boolean link;
    private final AtomicInteger next = new AtomicInteger();
    private final AtomicInteger running = new AtomicInteger();
    private volatile boolean stopped;
    private volatile long startNanos;
    private volatile long elapsedNanos = -1;

    Prefetcher(List<String> order, ClassLoader loader, Predicate<String> serveable, int threads, boolean link) {
        this.order = order;
        this.loader = loader;
        this.serveable = serveable;
        this.threads = Math.max(1, threads);
        this.link = link;
    }

    static int defaultThreads() {
        Integer configured = Integer.getInteger("rocketstart.prefetch.threads");
        if (configured != null && configured > 0) return configured;
        return Math.max(1, Runtime.getRuntime().availableProcessors() - 2);
    }

    void start() {
        startNanos = System.nanoTime();
        running.set(threads);
        for (int i = 0; i < threads; i++) {
            Thread thread = new Thread(this::work, "RocketStart-Vorladen-" + (i + 1));
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            thread.setContextClassLoader(loader);
            thread.start();
        }
    }

    void stop() {
        stopped = true;
    }

    boolean finished() {
        return elapsedNanos >= 0;
    }

    long elapsedMillis() {
        long elapsed = elapsedNanos;
        return (elapsed >= 0 ? elapsed : System.nanoTime() - startNanos) / 1_000_000;
    }

    int total() {
        return order.size();
    }

    private void work() {
        try {
            while (!stopped) {
                int index = next.getAndIncrement();
                if (index >= order.size()) break;
                String name = order.get(index);
                if (!serveable.test(name)) {
                    skipped.increment();
                    continue;
                }
                CachingTransformer.PREFETCHING.set(name);
                try {
                    Class<?> type = Class.forName(name, false, loader);
                    // Reflection on declared members links the class (verification) in HotSpot.
                    if (link) type.getDeclaredConstructors();
                    loaded.increment();
                } catch (Exception | LinkageError error) {
                    failed.increment();
                } finally {
                    CachingTransformer.PREFETCHING.remove();
                }
            }
        } finally {
            if (running.decrementAndGet() == 0) elapsedNanos = System.nanoTime() - startNanos;
        }
    }
}
