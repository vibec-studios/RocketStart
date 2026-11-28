package dev.henny.rocketstart.compat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MoreCulling rebuilds its per-state culling shape for every block state after each resource reload, on the main
 * thread ({@code CacheUtils.resetAllCache}): about two seconds with a million states. Each call only writes fields of
 * its own state; the model-level caches it reads are filled idempotently (and MoreCulling already calls the same
 * method from chunk builder threads). The second loop (translucency per state and model) stays serial: multipart
 * models of some mods (Diagonal Windows) select their parts through caches that are not thread-safe.
 */
public final class ParallelStates {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final boolean ENABLED = dev.henny.rocketstart.RocketStart.enabled()
            && !"false".equalsIgnoreCase(System.getProperty("rocketstart.moreCullingParallel"));
    private static volatile boolean logged;

    private ParallelStates() {}


    /**
     * States of vanilla block classes run in parallel. Mod block classes run serially on the calling thread, as in
     * the block cache: some fill lazy shape caches without locking (Diagonal Blocks).
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void forEach(Iterable<?> states, Consumer<?> action) {
        if (!ENABLED) {
            states.forEach((Consumer) action);
            return;
        }
        long start = System.nanoTime();
        List<Object> parallel = new ArrayList<>();
        List<Object> serial = new ArrayList<>();
        for (Object state : states) {
            boolean vanilla = state instanceof net.minecraft.world.level.block.state.BlockState blockState
                    && dev.henny.rocketstart.blockstate.LateBlockCaches.isVanillaClass(blockState.getBlock());
            (vanilla ? parallel : serial).add(state);
        }
        run(parallel, serial, (Consumer) action);
        if (!logged) {
            logged = true;
            LOGGER.info("[RocketStart] MoreCulling: Culling-Formen von {} Block-States neu berechnet ({} parallel) in {} ms",
                    parallel.size() + serial.size(), parallel.size(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        }
    }

    /** Runs {@code parallel} on all cores, then {@code serial} here; failed parallel items are retried serially. */
    private static <T> void run(List<T> parallel, List<T> serial, Consumer<T> action) {
        java.util.Queue<T> failed = new java.util.concurrent.ConcurrentLinkedQueue<>();
        java.util.concurrent.atomic.AtomicReference<Throwable> first = new java.util.concurrent.atomic.AtomicReference<>();
        parallel.parallelStream().forEach(item -> {
            try {
                action.accept(item);
            } catch (RuntimeException | LinkageError error) {
                failed.add(item);
                first.compareAndSet(null, error);
            }
        });
        if (!failed.isEmpty()) {
            LOGGER.warn("[RocketStart] MoreCulling: {} parallele Einträge fehlgeschlagen, werden seriell wiederholt (z. B. {})",
                    failed.size(), String.valueOf(failed.peek()), first.get());
        }
        for (T item : failed) action.accept(item);
        for (T item : serial) action.accept(item);
    }
}
