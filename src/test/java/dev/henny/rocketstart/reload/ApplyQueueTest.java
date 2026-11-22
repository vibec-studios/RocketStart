package dev.henny.rocketstart.reload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ApplyQueueTest {
    private long now;

    @Test
    void runsInOrderAndStopsWhenTheBudgetIsUsed() {
        var queue = new ApplyQueue(() -> now);
        var ran = new ArrayList<Integer>();
        for (int i = 0; i < 5; i++) {
            int index = i;
            queue.execute(() -> {
                ran.add(index);
                now += 3;
            });
        }

        assertEquals(3, queue.run(7));
        assertEquals(List.of(0, 1, 2), ran);
        assertEquals(2, queue.run(100));
        assertEquals(List.of(0, 1, 2, 3, 4), ran);
        assertTrue(queue.isEmpty());
        assertEquals(15, queue.busyNanos());
    }

    @Test
    void alwaysRunsAtLeastOneTask() {
        var queue = new ApplyQueue(() -> now);
        queue.execute(() -> now += 1_000);
        queue.execute(() -> now += 1_000);

        assertEquals(1, queue.run(0));
        assertFalse(queue.isEmpty());
    }

    @Test
    void doesNotRunNestedAndKeepsGoingAfterAFailure() {
        var queue = new ApplyQueue(() -> now);
        var nested = new int[] {-1};
        queue.execute(() -> {
            assertTrue(queue.isRunning());
            nested[0] = queue.run(100);
        });
        queue.execute(() -> {
            throw new IllegalStateException("broken task");
        });
        var after = new boolean[1];
        queue.execute(() -> after[0] = true);

        assertEquals(3, queue.run(100));
        assertEquals(0, nested[0]);
        assertTrue(after[0]);
        assertFalse(queue.isRunning());
    }

    @Test
    void awaitWakesUpWhenATaskArrives() throws InterruptedException {
        var queue = new ApplyQueue();
        var producer = new Thread(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            queue.execute(() -> {});
        });
        long start = System.nanoTime();
        producer.start();
        queue.await(TimeUnit.SECONDS.toNanos(10));
        producer.join();

        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
        assertEquals(1, queue.run(Long.MAX_VALUE));
    }
}
