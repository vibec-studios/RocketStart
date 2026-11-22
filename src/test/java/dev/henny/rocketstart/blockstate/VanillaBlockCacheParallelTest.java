package dev.henny.rocketstart.blockstate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Recomputes every vanilla block state cache from scratch on worker threads and compares with the serial result. */
class VanillaBlockCacheParallelTest {
    private static final List<BlockState> STATES = new ArrayList<>();

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        for (Block block : BuiltInRegistries.BLOCK) STATES.addAll(block.getStateDefinition().getPossibleStates());
    }

    @Test
    void parallelCachesAreIdenticalToSerialOnes() throws IllegalAccessException {
        StateCacheSnapshot snapshot = new StateCacheSnapshot(BlockBehaviour.BlockStateBase.class);
        List<Map<String, Object>> serial = capture(snapshot);
        resetCaches();

        int threads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
        ParallelInit.Outcome outcome = ParallelInit.run(STATES, BlockCacheWarmup::parallelEligible, BlockState::getBlock,
                new ParallelInit.Hooks<>() {
                    @Override
                    public void parallel(BlockState state) {
                        state.initCache();
                    }

                    @Override
                    public void serial(BlockState state) {
                        state.initCache();
                    }
                }, threads, 60_000, "test-block-cache");

        assertFalse(outcome.stalled());
        assertEquals(0, outcome.failed());
        assertEquals(STATES.size(), outcome.parallel(), "all vanilla states run on workers");
        List<String> mismatches = new ArrayList<>();
        for (int i = 0; i < STATES.size(); i++) {
            List<String> differences = StateCacheSnapshot.differences(serial.get(i), snapshot.capture(STATES.get(i)));
            if (!differences.isEmpty()) mismatches.add(STATES.get(i) + ": " + differences);
        }
        assertEquals(List.of(), mismatches.subList(0, Math.min(10, mismatches.size())));
    }

    @Test
    void deferredStatesAreComputedOnFlush() throws IllegalAccessException {
        StateCacheSnapshot snapshot = new StateCacheSnapshot(BlockBehaviour.BlockStateBase.class);
        List<Map<String, Object>> serial = capture(snapshot);
        resetCaches();

        assertFalse(BlockCacheWarmup.defer(STATES.get(0)), "no session, no deferral");
        BlockCacheWarmup.beginSession();
        try {
            for (BlockState state : STATES) assertTrue(BlockCacheWarmup.defer(state));
            BlockCacheWarmup.flush("test");
        } finally {
            BlockCacheWarmup.endSession();
        }

        Map<String, Object> report = BlockCacheWarmup.reportSection();
        assertEquals(STATES.size(), report.get("statesGesamt"));
        assertTrue(report.get("modus") != null, report.toString());
        for (int i = 0; i < STATES.size(); i++) {
            assertEquals(List.of(), StateCacheSnapshot.differences(serial.get(i), snapshot.capture(STATES.get(i))),
                    STATES.get(i).toString());
        }
    }

    private static List<Map<String, Object>> capture(StateCacheSnapshot snapshot) {
        List<Map<String, Object>> result = new ArrayList<>(STATES.size());
        for (BlockState state : STATES) result.add(snapshot.capture(state));
        return result;
    }

    /** Back to what Blocks.<clinit> leaves before initCache: every field initCache writes is unset. */
    private static void resetCaches() throws IllegalAccessException {
        List<Field> written = new ArrayList<>();
        for (Field field : BlockBehaviour.BlockStateBase.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers())) continue;
            field.setAccessible(true);
            written.add(field);
        }
        assertTrue(written.size() >= 8, "initCache fields: " + written);
        for (BlockState state : STATES) {
            for (Field field : written) field.set(state, defaultValue(field.getType()));
        }
    }

    @Test
    void snapshotDetectsChangedCacheFields() {
        StateCacheSnapshot snapshot = new StateCacheSnapshot(BlockBehaviour.BlockStateBase.class);
        BlockState stone = BuiltInRegistries.BLOCK.getValue(net.minecraft.resources.Identifier.withDefaultNamespace("stone"))
                .defaultBlockState();
        BlockState glass = BuiltInRegistries.BLOCK.getValue(net.minecraft.resources.Identifier.withDefaultNamespace("glass"))
                .defaultBlockState();
        assertTrue(StateCacheSnapshot.differences(snapshot.capture(stone), snapshot.capture(stone)).isEmpty());
        List<String> differences = StateCacheSnapshot.differences(snapshot.capture(stone), snapshot.capture(glass));
        assertFalse(differences.isEmpty());
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        return (char) 0;
    }
}
