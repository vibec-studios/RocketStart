package dev.henny.rocketstart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.Test;

class BootstrapShapesTest {
    @Test
    void reusesResultsOnlyInsideBootstrapAndKeepsRequirementsDistinct() {
        var full = Shapes.block();
        var empty = Shapes.empty();

        BootstrapShapes.run(() -> {
            assertNull(BootstrapShapes.cachedOnlySecond(full, full));
            BootstrapShapes.rememberOnlySecond(full, full, false);
            assertNull(BootstrapShapes.cachedOnlySecond(full, empty));
            BootstrapShapes.rememberOnlySecond(full, empty, true);
            assertNull(BootstrapShapes.cachedOnlySecond(empty, full));

            assertEquals(Boolean.FALSE, BootstrapShapes.cachedOnlySecond(full, full));
            assertEquals(Boolean.TRUE, BootstrapShapes.cachedOnlySecond(full, empty));
        });
        assertEquals(2, BootstrapShapes.lastHits());

        BootstrapShapes.run(() -> assertNull(BootstrapShapes.cachedOnlySecond(full, full)));
        BootstrapShapes.rememberOnlySecond(full, full, true);
        assertNull(BootstrapShapes.cachedOnlySecond(full, full));
    }

    @Test
    void comparesByIdentityAndIsSharedAcrossThreads() {
        VoxelShape box = Shapes.box(0, 0, 0, 0.5, 0.5, 0.5);
        VoxelShape equalBox = Shapes.box(0, 0, 0, 0.5, 0.5, 0.5);
        int threads = 4;
        int rounds = 500;

        BootstrapShapes.run(() -> {
            BootstrapShapes.rememberOnlySecond(box, Shapes.block(), true);
            assertNull(BootstrapShapes.cachedOnlySecond(equalBox, Shapes.block()));

            CountDownLatch start = new CountDownLatch(1);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            List<Thread> workers = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                Thread worker = new Thread(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < rounds; i++) {
                            assertEquals(Boolean.TRUE, BootstrapShapes.cachedOnlySecond(box, Shapes.block()));
                        }
                    } catch (Throwable error) {
                        failure.compareAndSet(null, error);
                    }
                });
                worker.start();
                workers.add(worker);
            }
            start.countDown();
            for (Thread worker : workers) {
                try {
                    worker.join();
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
            }
            assertNull(failure.get());
        });
        assertEquals((long) threads * rounds, BootstrapShapes.lastHits());
    }
}
