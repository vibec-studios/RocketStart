package dev.henny.rocketstart;

import dev.henny.rocketstart.blockstate.BlockCacheWarmup;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Memoizes vanilla support-shape comparisons during the client registry bootstrap. Shared by all threads, so the
 * parallel block cache workers use it as well; shapes are compared by identity.
 */
public final class BootstrapShapes {
    private static volatile BootstrapShapes active;
    private static volatile long lastHits;
    private final ConcurrentHashMap<Key, Boolean> comparisons = new ConcurrentHashMap<>(8192);
    private final LongAdder hits = new LongAdder();

    private BootstrapShapes() {}

    public static void run(Runnable bootstrap) {
        BootstrapShapes cache = new BootstrapShapes();
        active = cache;
        BlockCacheWarmup.beginSession();
        boolean completed = false;
        try {
            bootstrap.run();
            BlockCacheWarmup.flush("Bootstrap.bootStrap");
            completed = true;
        } finally {
            BlockCacheWarmup.endSession();
            active = null;
            lastHits = cache.hits.sum();
            RocketStart.LOGGER.info("[RocketStart] {} wiederholte Blockformprüfungen im Bootstrap gespart", lastHits);
        }
        if (completed) BlockCacheWarmup.verifyIfRequested();
    }

    /** Hits of the last completed bootstrap. */
    public static long lastHits() {
        return lastHits;
    }

    public static Boolean cachedOnlySecond(VoxelShape face, VoxelShape required) {
        BootstrapShapes cache = active;
        if (cache == null) return null;
        Boolean previous = cache.comparisons.get(new Key(face, required));
        if (previous != null) cache.hits.increment();
        return previous;
    }

    public static void rememberOnlySecond(VoxelShape face, VoxelShape required, boolean result) {
        BootstrapShapes cache = active;
        if (cache == null) return;
        cache.comparisons.putIfAbsent(new Key(face, required), result);
    }

    private record Key(VoxelShape face, VoxelShape required) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && key.face == face && key.required == required;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(face) * 31 + System.identityHashCode(required);
        }
    }
}
