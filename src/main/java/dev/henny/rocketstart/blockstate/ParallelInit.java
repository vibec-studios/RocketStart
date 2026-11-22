package dev.henny.rocketstart.blockstate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Runs a per-item action on worker threads. Consecutive eligible items with the same group key form one task that
 * a single worker processes in order. The calling thread only coordinates; afterwards it walks all items in their
 * original order and either runs {@link Hooks#afterParallel} (item done on a worker) or {@link Hooks#serial}.
 */
public final class ParallelInit {
    private static final int PENDING = 0;
    private static final int RUNNING = 1;
    private static final int DONE = 2;
    private static final int FAILED = 3;
    private static final int TAKEN = 4;

    private ParallelInit() {}

    public interface Hooks<T> {
        void parallel(T item);

        void serial(T item);

        default void afterParallel(T item) {}
    }

    public record Outcome(int parallel, int serial, int failed, int threads, boolean stalled,
            long parallelNanos, Throwable firstFailure, Thread[] stuckWorkers) {}

    /** True on a worker thread of this class. */
    public static boolean onWorker() {
        return Thread.currentThread() instanceof Worker;
    }

    public static <T> Outcome run(List<T> items, Predicate<? super T> eligible, Function<? super T, ?> groupKey,
            Hooks<T> hooks, int threads, long stallMillis, String threadName) {
        int count = items.size();
        List<int[]> groups = groups(items, eligible, groupKey);
        // Largest groups first keeps the tail short; results do not depend on the claim order.
        groups.sort((a, b) -> Integer.compare(b[1] - b[0], a[1] - a[0]));

        AtomicIntegerArray status = new AtomicIntegerArray(count);
        int workerCount = groups.isEmpty() ? 0 : Math.max(0, Math.min(threads, groups.size()));
        Worker[] workers = new Worker[workerCount];
        boolean stalled = false;
        long start = System.nanoTime();
        AtomicReference<Throwable> firstFailure = new AtomicReference<>();

        if (workerCount > 0) {
            AtomicInteger nextGroup = new AtomicInteger();
            AtomicInteger progress = new AtomicInteger();
            CountDownLatch finished = new CountDownLatch(workerCount);
            int[][] tasks = groups.toArray(new int[0][]);
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            Runnable body = () -> {
                try {
                    Worker self = (Worker) Thread.currentThread();
                    int index;
                    while (!self.abort && (index = nextGroup.getAndIncrement()) < tasks.length) {
                        int[] group = tasks[index];
                        for (int i = group[0]; i < group[1] && !self.abort; i++) {
                            if (!status.compareAndSet(i, PENDING, RUNNING)) continue;
                            try {
                                hooks.parallel(items.get(i));
                                status.set(i, DONE);
                            } catch (Throwable failure) {
                                status.set(i, FAILED);
                                firstFailure.compareAndSet(null, failure);
                            }
                            progress.incrementAndGet();
                        }
                    }
                } finally {
                    finished.countDown();
                }
            };
            for (int i = 0; i < workerCount; i++) {
                workers[i] = new Worker(body, threadName + "-" + (i + 1));
                workers[i].setDaemon(true);
                workers[i].setContextClassLoader(loader);
            }
            for (Worker worker : workers) worker.start();

            long stallNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(1L, stallMillis));
            int lastProgress = -1;
            long lastChange = System.nanoTime();
            try {
                while (!finished.await(20, TimeUnit.MILLISECONDS)) {
                    int now = progress.get();
                    long time = System.nanoTime();
                    if (now != lastProgress) {
                        lastProgress = now;
                        lastChange = time;
                    } else if (time - lastChange > stallNanos) {
                        stalled = true;
                        break;
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                stalled = true;
            }
            if (stalled) for (Worker worker : workers) worker.abort = true;
        }
        long parallelNanos = System.nanoTime() - start;

        int parallel = 0;
        int serial = 0;
        int failed = 0;
        for (int i = 0; i < count; i++) {
            T item = items.get(i);
            int state = status.get(i);
            if (state == PENDING && !status.compareAndSet(i, PENDING, TAKEN)) state = status.get(i);
            if (state == DONE) {
                hooks.afterParallel(item);
                parallel++;
            } else {
                if (state == FAILED) failed++;
                hooks.serial(item);
                serial++;
            }
        }

        List<Thread> stuck = new ArrayList<>();
        if (stalled) {
            for (Worker worker : workers) if (worker.isAlive()) stuck.add(worker);
        }
        return new Outcome(parallel, serial, failed, workerCount, stalled, parallelNanos, firstFailure.get(),
                stuck.toArray(new Thread[0]));
    }

    /** Half-open index ranges of consecutive eligible items sharing a group key. */
    static <T> List<int[]> groups(List<T> items, Predicate<? super T> eligible, Function<? super T, ?> groupKey) {
        List<int[]> groups = new ArrayList<>();
        int start = -1;
        Object key = null;
        for (int i = 0; i < items.size(); i++) {
            T item = items.get(i);
            if (!eligible.test(item)) {
                if (start >= 0) groups.add(new int[] {start, i});
                start = -1;
                continue;
            }
            Object itemKey = groupKey.apply(item);
            if (start >= 0 && itemKey != key) {
                groups.add(new int[] {start, i});
                start = -1;
            }
            if (start < 0) {
                start = i;
                key = itemKey;
            }
        }
        if (start >= 0) groups.add(new int[] {start, items.size()});
        return groups;
    }

    private static final class Worker extends Thread {
        volatile boolean abort;

        Worker(Runnable body, String name) {
            super(body, name);
        }
    }
}
