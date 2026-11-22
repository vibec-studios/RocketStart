package dev.henny.rocketstart.blockstate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.junit.jupiter.api.Test;

class ParallelInitTest {
    private record Item(int index, String group, boolean vanilla) {}

    private static List<Item> items(int groups, int perGroup) {
        List<Item> items = new ArrayList<>();
        for (int g = 0; g < groups; g++) {
            // Group keys are compared by identity, like blocks.
            String group = ("g" + g).intern();
            for (int i = 0; i < perGroup; i++) items.add(new Item(items.size(), group, g % 7 != 3));
        }
        return items;
    }

    @Test
    void groupsSplitAtKeyChangesAndIneligibleItems() {
        List<Item> items = List.of(new Item(0, "a", true), new Item(1, "a", true), new Item(2, "b", true),
                new Item(3, "b", false), new Item(4, "b", true), new Item(5, "c", true));
        List<int[]> groups = ParallelInit.groups(items, Item::vanilla, Item::group);
        assertEquals(4, groups.size());
        assertArrayEquals(new int[] {0, 2}, groups.get(0));
        assertArrayEquals(new int[] {2, 3}, groups.get(1));
        assertArrayEquals(new int[] {4, 5}, groups.get(2));
        assertArrayEquals(new int[] {5, 6}, groups.get(3));
    }

    @Test
    void runsEligibleItemsOnWorkersAndFinishesInOriginalOrder() {
        List<Item> items = items(200, 7);
        AtomicIntegerArray computed = new AtomicIntegerArray(items.size());
        Set<String> groupThreads = ConcurrentHashMap.newKeySet();
        Set<String> threads = ConcurrentHashMap.newKeySet();
        List<Integer> finishOrder = Collections.synchronizedList(new ArrayList<>());
        Thread caller = Thread.currentThread();

        ParallelInit.Outcome outcome = ParallelInit.run(items, Item::vanilla, Item::group, new ParallelInit.Hooks<>() {
            @Override
            public void parallel(Item item) {
                assertTrue(ParallelInit.onWorker());
                computed.incrementAndGet(item.index());
                groupThreads.add(item.group() + "@" + Thread.currentThread().getName());
                threads.add(Thread.currentThread().getName());
            }

            @Override
            public void serial(Item item) {
                assertEquals(caller, Thread.currentThread());
                assertFalse(item.vanilla());
                computed.incrementAndGet(item.index());
                finishOrder.add(item.index());
            }

            @Override
            public void afterParallel(Item item) {
                assertEquals(caller, Thread.currentThread());
                finishOrder.add(item.index());
            }
        }, 4, 10_000, "test-worker");

        for (int i = 0; i < items.size(); i++) assertEquals(1, computed.get(i), "item " + i);
        for (int i = 0; i < items.size(); i++) assertEquals(i, finishOrder.get(i));
        long vanilla = items.stream().filter(Item::vanilla).count();
        assertEquals(vanilla, outcome.parallel());
        assertEquals(items.size() - vanilla, outcome.serial());
        assertEquals(4, outcome.threads());
        assertFalse(outcome.stalled());
        assertFalse(ParallelInit.onWorker());
        // Each group stays on one thread.
        long distinctGroups = items.stream().filter(Item::vanilla).map(Item::group).distinct().count();
        assertEquals(distinctGroups, groupThreads.size());
        assertTrue(threads.size() >= 1);
    }

    @Test
    void retriesFailedItemsSeriallyOnTheCaller() {
        List<Item> items = items(20, 3);
        AtomicIntegerArray serial = new AtomicIntegerArray(items.size());
        ParallelInit.Outcome outcome = ParallelInit.run(items, item -> true, Item::group, new ParallelInit.Hooks<>() {
            @Override
            public void parallel(Item item) {
                if (item.index() % 5 == 0) throw new IllegalStateException("boom " + item.index());
            }

            @Override
            public void serial(Item item) {
                serial.incrementAndGet(item.index());
            }
        }, 3, 10_000, "test-worker");

        assertEquals(12, outcome.failed());
        assertEquals(12, outcome.serial());
        assertEquals(48, outcome.parallel());
        assertTrue(outcome.firstFailure() instanceof IllegalStateException);
        for (int i = 0; i < items.size(); i++) assertEquals(i % 5 == 0 ? 1 : 0, serial.get(i));
    }

    @Test
    void stalledWorkersFallBackToTheCaller() throws InterruptedException {
        List<Item> items = items(10, 4);
        CountDownLatch release = new CountDownLatch(1);
        AtomicIntegerArray serial = new AtomicIntegerArray(items.size());
        ParallelInit.Outcome outcome = ParallelInit.run(items, item -> true, Item::group, new ParallelInit.Hooks<>() {
            @Override
            public void parallel(Item item) {
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }

            @Override
            public void serial(Item item) {
                serial.incrementAndGet(item.index());
            }
        }, 2, 200, "test-worker");
        release.countDown();

        assertTrue(outcome.stalled());
        assertEquals(items.size(), outcome.serial());
        assertEquals(0, outcome.parallel());
        for (int i = 0; i < items.size(); i++) assertEquals(1, serial.get(i));
        for (Thread worker : outcome.stuckWorkers()) worker.join(5_000);
    }

    @Test
    void withoutWorkersEverythingRunsSerially() {
        List<Item> items = items(3, 2);
        List<Integer> order = new ArrayList<>();
        ParallelInit.Outcome outcome = ParallelInit.run(items, item -> true, Item::group, new ParallelInit.Hooks<>() {
            @Override
            public void parallel(Item item) {
                throw new AssertionError("no workers expected");
            }

            @Override
            public void serial(Item item) {
                order.add(item.index());
            }
        }, 0, 1_000, "test-worker");
        assertEquals(0, outcome.threads());
        assertEquals(List.of(0, 1, 2, 3, 4, 5), order);
    }
}
