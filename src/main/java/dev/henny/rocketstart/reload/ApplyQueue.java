package dev.henny.rocketstart.reload;

import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Main-thread executor of the background reload; drained a little each frame. */
public final class ApplyQueue implements Executor {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");

    private final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final LongSupplier clock;
    private volatile Thread parked;
    private boolean running;
    private long busyNanos;

    public ApplyQueue() {
        this(System::nanoTime);
    }

    ApplyQueue(LongSupplier clock) {
        this.clock = clock;
    }

    @Override
    public void execute(Runnable task) {
        tasks.add(Objects.requireNonNull(task));
        wake();
    }

    public void wake() {
        Thread thread = parked;
        if (thread != null) LockSupport.unpark(thread);
    }

    /** Runs queued tasks until the budget is used up; at least one task runs if any is queued. */
    public int run(long budgetNanos) {
        if (running) return 0;
        running = true;
        int ran = 0;
        long start = clock.getAsLong();
        try {
            Runnable task;
            while ((task = tasks.poll()) != null) {
                try {
                    task.run();
                } catch (RuntimeException error) {
                    LOGGER.error("[RocketStart] Aufgabe des Hintergrund-Reloads fehlgeschlagen", error);
                }
                ran++;
                if (clock.getAsLong() - start >= budgetNanos) break;
            }
        } finally {
            running = false;
            busyNanos += clock.getAsLong() - start;
        }
        return ran;
    }

    /** Parks the calling thread until a task arrives, {@link #wake()} is called or the timeout passes. */
    public void await(long nanos) {
        if (!tasks.isEmpty()) return;
        parked = Thread.currentThread();
        try {
            if (tasks.isEmpty()) LockSupport.parkNanos(this, nanos);
        } finally {
            parked = null;
        }
    }

    public boolean isRunning() {
        return running;
    }

    public boolean isEmpty() {
        return tasks.isEmpty();
    }

    public long busyNanos() {
        return busyNanos;
    }
}
