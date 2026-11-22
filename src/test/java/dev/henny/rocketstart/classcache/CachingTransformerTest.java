package dev.henny.rocketstart.classcache;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.IExtensionRegistry;

class CachingTransformerTest {
    private static final String INNER = "a.Mixed$Anonymous$0123456789abcdef0123456789abcdef";

    @TempDir(cleanup = CleanupMode.NEVER) // mapped files cannot be deleted on Windows while mapped
    Path dir;

    /** Stands in for Mixin: appends a marker to classes that "have mixins", generates one inner class. */
    static final class FakeTransformer implements IMixinTransformer {
        final Set<String> mixed = new HashSet<>();
        final Map<String, byte[]> generated = new HashMap<>();
        final List<String> calls = new ArrayList<>();
        final List<String> generateCalls = new ArrayList<>();
        RuntimeException failure;
        String suffix = "+mixin";

        @Override
        public byte[] transformClassBytes(String name, String transformedName, byte[] basicClass) {
            calls.add(transformedName);
            if (failure != null) throw failure;
            if (basicClass == null) return generated.get(transformedName);
            if (!mixed.contains(transformedName)) return basicClass;
            return (new String(basicClass, StandardCharsets.UTF_8) + suffix).getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public byte[] generateClass(MixinEnvironment environment, String name) {
            generateCalls.add(name);
            return generated.get(name);
        }

        @Override
        public void audit(MixinEnvironment environment) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<String> reload(String mixinClass, ClassNode classNode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean computeFramesForClass(MixinEnvironment environment, String name, ClassNode classNode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] transformClass(MixinEnvironment environment, String name, byte[] classBytes) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean transformClass(MixinEnvironment environment, String name, ClassNode classNode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean couldTransformClass(MixinEnvironment environment, String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean generateClass(MixinEnvironment environment, String name, ClassNode classNode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public IExtensionRegistry getExtensions() {
            return null;
        }
    }

    /** Stands in for the reflection bridge. */
    static class FakeAccess implements MixinAccess {
        MixinSnapshot snapshot;
        boolean pending;
        final List<String[]> innerToReport = new ArrayList<>();
        final FakeTransformer transformer;

        FakeAccess(FakeTransformer transformer, MixinSnapshot snapshot) {
            this.transformer = transformer;
            this.snapshot = snapshot;
        }

        @Override
        public MixinSnapshot trySnapshot() {
            return snapshot;
        }

        @Override
        public boolean configsPending() {
            return pending;
        }

        @Override
        public boolean afterLiveTransform(Sink sink) {
            for (String[] pair : innerToReport) {
                byte[] bytes = transformer.generateClass(null, pair[1]);
                if (bytes == null) sink.generationFailed(pair[0], pair[1]);
                else sink.generated(pair[0], pair[1], bytes);
            }
            innerToReport.clear();
            return true;
        }
    }

    static MixinSnapshot snapshot(String... mixedTargets) {
        MixinSnapshot.Builder builder = new MixinSnapshot.Builder();
        for (String target : mixedTargets) builder.mixin("test.mixins.json", "m." + target + "Mixin", 1000, target, false, false);
        return builder.build();
    }

    static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private CacheFile save(CachingTransformer transformer) throws IOException {
        CachingTransformer.SaveSet set = transformer.collectForSave(transformer.base, true);
        CacheFile.Meta meta = CacheFileTest.meta(set.order);
        Path file = dir.resolve("classes-" + System.nanoTime() + ".bin");
        CacheFile.write(file, meta, set.entries);
        transformer.markSaved(set);
        return CacheFile.open(file);
    }

    @Test
    void recordsFirstStartAndServesSecondStartWithoutMixin() throws IOException {
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Mixed");
        mixin.generated.put(INNER, bytes("inner"));
        FakeAccess access = new FakeAccess(mixin, snapshot("a.Mixed"));
        access.innerToReport.add(new String[] {"a.Mixed", INNER});
        CachingTransformer first = new CachingTransformer(mixin, access, null, 1, List.of());

        byte[] plain = bytes("plain");
        assertSame(plain, first.transformClassBytes("a.Plain", "a.Plain", plain));
        assertArrayEquals(bytes("mixed+mixin"), first.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed")));
        assertEquals(2, first.stats.misses.sum());
        assertEquals(1, mixin.generateCalls.size(), "inner class is generated eagerly");
        assertEquals(3, first.recordedCount());

        assertTrue(first.hasUnsaved());
        CacheFile base = save(first);
        assertFalse(first.hasUnsaved(), "nothing new after the save");
        assertEquals(0, first.recordedCount(), "saved entries are released from memory");
        assertEquals(List.of("a.Plain", "a.Mixed"), base.meta.order);
        assertEquals(CacheEntry.UNCHANGED, base.entries.get("a.Plain").kind);
        assertEquals(CacheEntry.TRANSFORMED, base.entries.get("a.Mixed").kind);
        assertEquals(CacheEntry.GENERATED, base.entries.get(INNER).kind);
        int group = base.entries.get("a.Mixed").group;
        assertTrue(group != 0);
        assertEquals(group, base.entries.get(INNER).group);

        FakeTransformer secondMixin = new FakeTransformer();
        CachingTransformer second = new CachingTransformer(secondMixin, new FakeAccess(secondMixin, snapshot("a.Mixed")),
                base, 2, List.of());
        byte[] plainAgain = bytes("plain");
        assertSame(plainAgain, second.transformClassBytes("a.Plain", "a.Plain", plainAgain));
        assertArrayEquals(bytes("mixed+mixin"), second.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed")));
        assertArrayEquals(bytes("inner"), second.transformClassBytes(INNER, INNER, null));
        assertEquals(List.of(), secondMixin.calls, "hits must not reach Mixin");
        assertEquals(3, second.stats.hits());
        assertTrue(second.wouldServe("a.Mixed"));
    }

    @Test
    void changedRawBytesAndChangedMixinsAreMisses() throws IOException {
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Mixed");
        mixin.mixed.add("a.Other");
        CachingTransformer first = new CachingTransformer(mixin, new FakeAccess(mixin, snapshot("a.Mixed", "a.Other")),
                null, 1, List.of());
        first.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed"));
        first.transformClassBytes("a.Other", "a.Other", bytes("other"));
        first.transformClassBytes("a.Plain", "a.Plain", bytes("plain"));
        CacheFile base = save(first);

        FakeTransformer secondMixin = new FakeTransformer();
        secondMixin.mixed.add("a.Mixed");
        secondMixin.mixed.add("a.Plain");
        // A config plugin now also applies a mixin to a.Plain and a different one to a.Other.
        MixinSnapshot changed = new MixinSnapshot.Builder()
                .mixin("test.mixins.json", "m.a.MixedMixin", 1000, "a.Mixed", false, false)
                .mixin("test.mixins.json", "m.a.OtherMixin2", 1000, "a.Other", false, false)
                .mixin("test.mixins.json", "m.a.PlainMixin", 1000, "a.Plain", false, false)
                .build();
        CachingTransformer second = new CachingTransformer(secondMixin, new FakeAccess(secondMixin, changed), base, 2,
                List.of());
        assertArrayEquals(bytes("mixed2+mixin"), second.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed2")));
        assertArrayEquals(bytes("other"), second.transformClassBytes("a.Other", "a.Other", bytes("other")));
        assertArrayEquals(bytes("plain+mixin"), second.transformClassBytes("a.Plain", "a.Plain", bytes("plain")));
        assertEquals(List.of("a.Mixed", "a.Other", "a.Plain"), secondMixin.calls);
        assertEquals(0, second.stats.hits());
        assertEquals(2, second.invalidCount());
    }

    @Test
    void delegatesWhileMixinIsSelectingAndForOwnClasses() {
        FakeTransformer mixin = new FakeTransformer();
        FakeAccess access = new FakeAccess(mixin, null);
        CachingTransformer transformer = new CachingTransformer(mixin, access, null, 1, List.of());
        transformer.transformClassBytes("a.Early", "a.Early", bytes("early"));
        transformer.transformClassBytes("dev.henny.rocketstart.classcache.X", "dev.henny.rocketstart.classcache.X", bytes("x"));
        assertEquals(0, transformer.recordedCount());
        assertEquals(List.of("a.Early", "dev.henny.rocketstart.classcache.X"), mixin.calls);

        access.snapshot = snapshot();
        transformer.transformClassBytes("a.Later", "a.Later", bytes("later"));
        transformer.transformClassBytes("dev.henny.rocketstart.classcache.Y", "dev.henny.rocketstart.classcache.Y", bytes("y"));
        assertEquals(1, transformer.recordedCount(), "own classes are never recorded");
    }

    @Test
    void lateConfigurationsAreLeftToMixinBeforeServingAgain() throws IOException {
        FakeTransformer mixin = new FakeTransformer();
        CachingTransformer first = new CachingTransformer(mixin, new FakeAccess(mixin, snapshot()), null, 1, List.of());
        first.transformClassBytes("a.Plain", "a.Plain", bytes("plain"));
        first.transformClassBytes("a.Other", "a.Other", bytes("other"));
        CacheFile base = save(first);

        // Mixin ignores the late configuration (it stays pending after a live call): serve again afterwards.
        FakeTransformer secondMixin = new FakeTransformer();
        FakeAccess access = new FakeAccess(secondMixin, snapshot());
        access.pending = true;
        CachingTransformer second = new CachingTransformer(secondMixin, access, base, 2, List.of());
        second.transformClassBytes("a.Plain", "a.Plain", bytes("plain"));
        second.transformClassBytes("a.Other", "a.Other", bytes("other"));
        assertEquals(List.of("a.Plain"), secondMixin.calls);
        assertTrue(second.serving());
        assertNull(second.disableReason());

        // Mixin selects the late configuration during the live call: the snapshot is taken again.
        FakeTransformer thirdMixin = new FakeTransformer();
        thirdMixin.mixed.add("a.Other");
        FakeAccess selecting = new FakeAccess(thirdMixin, snapshot()) {
            @Override
            public boolean configsPending() {
                return thirdMixin.calls.isEmpty();
            }
        };
        CachingTransformer third = new CachingTransformer(thirdMixin, selecting, base, 3, List.of());
        third.transformClassBytes("a.Plain", "a.Plain", bytes("plain"));
        selecting.snapshot = snapshot("a.Other");
        assertArrayEquals(bytes("other+mixin"), third.transformClassBytes("a.Other", "a.Other", bytes("other")));
        assertEquals(List.of("a.Plain", "a.Other"), thirdMixin.calls);
    }

    @Test
    void classLoadsTriggeredByTheSnapshotGoStraightToMixin() {
        FakeTransformer mixin = new FakeTransformer();
        CachingTransformer[] self = new CachingTransformer[1];
        int[] snapshots = new int[1];
        FakeAccess access = new FakeAccess(mixin, snapshot()) {
            @Override
            public MixinSnapshot trySnapshot() {
                snapshots[0]++;
                // Knot resolving a Mixin type used by the introspector re-enters the wrapper.
                self[0].transformClassBytes("org.spongepowered.Foreign", "org.spongepowered.Foreign", null);
                return super.trySnapshot();
            }
        };
        self[0] = new CachingTransformer(mixin, access, null, 1, List.of());
        self[0].transformClassBytes("a.Plain", "a.Plain", bytes("plain"));
        assertEquals(1, snapshots[0], "no recursion into the snapshot");
        assertEquals(List.of("org.spongepowered.Foreign", "a.Plain"), mixin.calls);
    }

    @Test
    void accessorWithoutItsTargetIsNotSaved() {
        MixinSnapshot coupled = new MixinSnapshot.Builder()
                .mixin("test.mixins.json", "m.TargetAccessor", 1000, "a.Target", false, true)
                .build();
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("m.TargetAccessor");
        CachingTransformer first = new CachingTransformer(mixin, new FakeAccess(mixin, coupled), null, 1, List.of());
        first.transformClassBytes("m.TargetAccessor", "m.TargetAccessor", bytes("accessor"));
        CachingTransformer.SaveSet set = first.collectForSave(null, false);
        assertTrue(set.entries.isEmpty());
        assertEquals(1, set.dropped);
    }

    @Test
    void partnersOfServedClassesStayCachedEvenWhenTheGroupBreaksLater() throws IOException {
        MixinSnapshot coupled = new MixinSnapshot.Builder()
                .mixin("test.mixins.json", "m.TargetAccessor", 1000, "a.Target", false, true)
                .build();
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Target");
        mixin.mixed.add("m.TargetAccessor");
        CachingTransformer first = new CachingTransformer(mixin, new FakeAccess(mixin, coupled), null, 1, List.of());
        first.transformClassBytes("a.Target", "a.Target", bytes("target"));
        first.transformClassBytes("m.TargetAccessor", "m.TargetAccessor", bytes("accessor"));
        CacheFile base = save(first);

        FakeTransformer secondMixin = new FakeTransformer();
        FakeAccess access = new FakeAccess(secondMixin, coupled);
        CachingTransformer second = new CachingTransformer(secondMixin, access, base, 2, List.of());
        assertArrayEquals(bytes("target+mixin"), second.transformClassBytes("a.Target", "a.Target", bytes("target")));
        access.pending = true; // would normally stop serving
        assertArrayEquals(bytes("accessor+mixin"),
                second.transformClassBytes("m.TargetAccessor", "m.TargetAccessor", bytes("accessor")));
        assertEquals(List.of(), secondMixin.calls);
    }

    @Test
    void parentSourcedLookupsDoNotBreakGroups() throws IOException {
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Mixed");
        mixin.generated.put(INNER, bytes("inner"));
        FakeAccess access = new FakeAccess(mixin, snapshot("a.Mixed"));
        access.innerToReport.add(new String[] {"a.Mixed", INNER});
        CachingTransformer first = new CachingTransformer(mixin, access, null, 1, List.of());
        first.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed"));
        CacheFile base = save(first);

        FakeTransformer secondMixin = new FakeTransformer();
        CachingTransformer second = new CachingTransformer(secondMixin, new FakeAccess(secondMixin, snapshot("a.Mixed")),
                base, 2, List.of());
        // Knot first asks without class bytes when a class is only visible through the parent loader.
        assertNull(second.transformClassBytes("a.Mixed", "a.Mixed", null));
        assertTrue(second.wouldServe(INNER));
        assertArrayEquals(bytes("mixed+mixin"), second.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed")));
    }

    @Test
    void volatileAndFailingClassesAreNotRecorded() {
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Args");
        mixin.suffix = "org/spongepowered/asm/synthetic/args/Args$1";
        CachingTransformer transformer = new CachingTransformer(mixin, new FakeAccess(mixin, snapshot("a.Args")), null, 1,
                List.of("a.excluded."));
        transformer.transformClassBytes("a.Args", "a.Args", bytes("args"));
        transformer.transformClassBytes("a.excluded.Thing", "a.excluded.Thing", bytes("thing"));
        assertEquals(0, transformer.recordedCount());
        assertEquals(1, transformer.stats.volatileSkipped.sum());

        mixin.failure = new IllegalStateException("broken mixin");
        assertThrows(IllegalStateException.class, () -> transformer.transformClassBytes("a.Broken", "a.Broken", bytes("b")));
        assertEquals(0, transformer.recordedCount());
    }

    @Test
    void ownerMissInvalidatesItsGeneratedClasses() throws IOException {
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Mixed");
        mixin.generated.put(INNER, bytes("inner"));
        FakeAccess access = new FakeAccess(mixin, snapshot("a.Mixed"));
        access.innerToReport.add(new String[] {"a.Mixed", INNER});
        CachingTransformer first = new CachingTransformer(mixin, access, null, 1, List.of());
        first.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed"));
        CacheFile base = save(first);

        FakeTransformer secondMixin = new FakeTransformer();
        secondMixin.mixed.add("a.Mixed");
        secondMixin.generated.put(INNER, bytes("inner-live"));
        CachingTransformer second = new CachingTransformer(secondMixin, new FakeAccess(secondMixin, snapshot("a.Mixed")),
                base, 2, List.of());
        // The owner's class file changed, so it is transformed live and its inner class must be generated live too.
        second.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed-v2"));
        assertArrayEquals(bytes("inner-live"), second.transformClassBytes(INNER, INNER, null));
        assertEquals(List.of("a.Mixed", INNER), secondMixin.calls);
    }

    @Test
    void staticAccessorAndTargetAreOnlyKeptTogether() throws IOException {
        MixinSnapshot coupled = new MixinSnapshot.Builder()
                .mixin("test.mixins.json", "m.TargetAccessor", 1000, "a.Target", false, true)
                .build();
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Target");
        mixin.mixed.add("m.TargetAccessor");
        CachingTransformer first = new CachingTransformer(mixin, new FakeAccess(mixin, coupled), null, 1, List.of());
        first.transformClassBytes("a.Target", "a.Target", bytes("target"));
        CachingTransformer.SaveSet incomplete = first.collectForSave(null, false);
        assertTrue(incomplete.entries.isEmpty(), "target without its accessor interface must not be cached");
        assertEquals(1, incomplete.dropped);

        first.transformClassBytes("m.TargetAccessor", "m.TargetAccessor", bytes("accessor"));
        CachingTransformer.SaveSet complete = first.collectForSave(null, false);
        assertEquals(2, complete.entries.size());
        assertEquals(complete.entries.get(0).group, complete.entries.get(1).group);
    }

    @Test
    void groupsFromDifferentSessionsAreDropped() throws IOException {
        MixinSnapshot coupled = new MixinSnapshot.Builder()
                .mixin("test.mixins.json", "m.TargetAccessor", 1000, "a.Target", false, true)
                .build();
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Target");
        mixin.mixed.add("m.TargetAccessor");
        CachingTransformer first = new CachingTransformer(mixin, new FakeAccess(mixin, coupled), null, 1, List.of());
        first.transformClassBytes("a.Target", "a.Target", bytes("target"));
        first.transformClassBytes("m.TargetAccessor", "m.TargetAccessor", bytes("accessor"));
        CacheFile base = save(first);

        // Second session: the target's class file changed, so it is recorded again with a new session tag.
        FakeTransformer secondMixin = new FakeTransformer();
        secondMixin.mixed.add("a.Target");
        CachingTransformer second = new CachingTransformer(secondMixin, new FakeAccess(secondMixin, coupled), base, 2,
                List.of());
        second.transformClassBytes("a.Target", "a.Target", bytes("target-v2"));
        assertFalse(second.wouldServe("m.TargetAccessor"), "group is broken once a member went live");
        CachingTransformer.SaveSet set = second.collectForSave(base, true);
        assertTrue(set.entries.isEmpty());
    }

    @Test
    void sensitivePluginTargetsAreNeverCached() {
        MixinSnapshot sensitive = new MixinSnapshot.Builder()
                .mixin("odd.mixins.json", "m.OddMixin", 1000, "a.Odd", true, false)
                .build();
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Odd");
        CachingTransformer transformer = new CachingTransformer(mixin, new FakeAccess(mixin, sensitive), null, 1, List.of());
        transformer.transformClassBytes("a.Odd", "a.Odd", bytes("odd"));
        assertEquals(0, transformer.recordedCount());
    }

    static MixinSnapshot guarded(Set<String> live, String... mixedTargets) {
        MixinSnapshot.Builder builder = new MixinSnapshot.Builder().liveGuard(live::contains);
        for (String target : mixedTargets) builder.mixin("test.mixins.json", "m." + target + "Mixin", 1000, target, false, false);
        return builder.build();
    }

    @Test
    void guardedClassesAreNeitherRecordedNorServed() throws IOException {
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Mixed");
        mixin.mixed.add("a.Replaced");
        mixin.generated.put(INNER, bytes("inner"));
        Set<String> live = new HashSet<>(Set.of("a.Replaced"));
        FakeAccess access = new FakeAccess(mixin, guarded(live, "a.Mixed", "a.Replaced"));
        CachingTransformer first = new CachingTransformer(mixin, access, null, 1, List.of());
        first.transformClassBytes("a.Replaced", "a.Replaced", bytes("replaced"));
        assertEquals(0, first.recordedCount(), "a class the extension rewrites is never recorded");

        // Recorded while nothing was guarded (e.g. an older session), then guarded at load time.
        FakeAccess plainAccess = new FakeAccess(mixin, snapshot("a.Mixed", "a.Late", "a.Replaced"));
        plainAccess.innerToReport.add(new String[] {"a.Mixed", INNER});
        CachingTransformer unguarded = new CachingTransformer(mixin, plainAccess, null, 1, List.of());
        unguarded.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed"));
        unguarded.transformClassBytes("a.Late", "a.Late", bytes("late"));
        unguarded.transformClassBytes("a.Replaced", "a.Replaced", bytes("replaced"));
        CacheFile base = save(unguarded);
        assertEquals(4, base.entries.size());

        FakeTransformer secondMixin = new FakeTransformer();
        secondMixin.mixed.add("a.Mixed");
        secondMixin.mixed.add("a.Late");
        secondMixin.mixed.add("a.Replaced");
        secondMixin.generated.put(INNER, bytes("inner-live"));
        Set<String> secondLive = new HashSet<>(Set.of("a.Replaced", "a.Mixed"));
        CachingTransformer second = new CachingTransformer(secondMixin,
                new FakeAccess(secondMixin, guarded(secondLive, "a.Mixed", "a.Late", "a.Replaced")), base, 2, List.of());
        assertArrayEquals(bytes("replaced+mixin"), second.transformClassBytes("a.Replaced", "a.Replaced", bytes("replaced")));
        assertFalse(second.wouldServe("a.Mixed"));
        assertFalse(second.wouldServe(INNER), "inner classes of a guarded owner stay live as well");
        secondLive.add("a.Late"); // registered after the snapshot
        assertFalse(second.wouldServe("a.Late"));
        second.transformClassBytes("a.Late", "a.Late", bytes("late"));
        assertEquals(List.of("a.Replaced", "a.Late"), secondMixin.calls);
        assertEquals(0, second.stats.hits());
    }

    @Test
    void generatedLookupsAvoidMixinForImpossibleNamesAndAbortPrefetch() {
        FakeTransformer mixin = new FakeTransformer();
        CachingTransformer transformer = new CachingTransformer(mixin, new FakeAccess(mixin, snapshot()), null, 1, List.of());
        assertNull(transformer.transformClassBytes("a.Missing", "a.Missing", null));
        assertEquals(List.of(), mixin.calls);
        assertEquals(1, transformer.stats.negativeShortcuts.sum());
        transformer.transformClassBytes(INNER, INNER, null);
        assertEquals(List.of(INNER), mixin.calls, "possible inner classes still ask Mixin");

        CachingTransformer.PREFETCHING.set("a.FromParent");
        try {
            assertThrows(CachingTransformer.PrefetchSkip.class,
                    () -> transformer.transformClassBytes("a.FromParent", "a.FromParent", null));
        } finally {
            CachingTransformer.PREFETCHING.remove();
        }
    }

    @Test
    void ownFailuresFallBackToMixinWithoutLosingTheClass() {
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Mixed");
        FakeAccess access = new FakeAccess(mixin, snapshot("a.Mixed")) {
            @Override
            public boolean afterLiveTransform(Sink sink) {
                throw new IllegalStateException("reflection broke");
            }
        };
        CachingTransformer transformer = new CachingTransformer(mixin, access, null, 1, List.of());
        assertArrayEquals(bytes("mixed+mixin"), transformer.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed")));
        assertEquals(List.of("a.Mixed"), mixin.calls, "Mixin ran exactly once");
        assertFalse(transformer.recording());
        assertTrue(transformer.disableReason().contains("reflection broke"));
        assertArrayEquals(bytes("plain"), transformer.transformClassBytes("a.Plain", "a.Plain", bytes("plain")));
        assertEquals(List.of("a.Mixed", "a.Plain"), mixin.calls);
    }

    @Test
    void innerClassesRegisteredDuringNestedTransformsAreCapturedBeforeSaving() {
        FakeTransformer mixin = new FakeTransformer();
        mixin.mixed.add("a.Mixed");
        mixin.generated.put(INNER, bytes("inner"));
        boolean[] busy = {true};
        FakeAccess access = new FakeAccess(mixin, snapshot("a.Mixed")) {
            @Override
            public boolean afterLiveTransform(Sink sink) {
                return !busy[0] && super.afterLiveTransform(sink);
            }
        };
        access.innerToReport.add(new String[] {"a.Mixed", INNER});
        CachingTransformer transformer = new CachingTransformer(mixin, access, null, 1, List.of());
        transformer.transformClassBytes("a.Mixed", "a.Mixed", bytes("mixed"));
        assertEquals(1, transformer.recordedCount(), "capture postponed while Mixin is busy");
        busy[0] = false;
        transformer.captureSynthetic();
        assertEquals(2, transformer.recordedCount());
    }

    @Test
    void recognisesMixinInnerClassNames() {
        assertEquals("a.Mixed", CachingTransformer.innerOwner(INNER));
        assertEquals("a.Outer$Inner", CachingTransformer.innerOwner("a.Outer$Inner$Anonymous$0123456789abcdef0123456789abcdef"));
        assertNull(CachingTransformer.innerOwner("a.Outer$Inner"));
        assertNull(CachingTransformer.innerOwner("a.Outer$$0123456789abcdef0123456789abcdef"));
        assertNull(CachingTransformer.innerOwner("a.Outer$X$0123456789ABCDEF0123456789abcdef"));
    }

    @Test
    void snapshotHashesDoNotDependOnRegistrationOrder() {
        MixinSnapshot one = new MixinSnapshot.Builder()
                .mixin("a.json", "m.A", 1000, "t.T", false, false)
                .mixin("b.json", "m.B", 900, "t.T", false, false)
                .build();
        MixinSnapshot two = new MixinSnapshot.Builder()
                .mixin("b.json", "m.B", 900, "t.T", false, false)
                .mixin("a.json", "m.A", 1000, "t.T", false, false)
                .build();
        MixinSnapshot priority = new MixinSnapshot.Builder()
                .mixin("a.json", "m.A", 1000, "t.T", false, false)
                .mixin("b.json", "m.B", 1100, "t.T", false, false)
                .build();
        assertEquals(one.hashFor("t.T"), two.hashFor("t.T"));
        assertTrue(one.hashFor("t.T") != priority.hashFor("t.T"));
        assertEquals(0, one.hashFor("t.Unrelated"));
        assertTrue(one.hashFor("m.A") != 0, "loadable mixin classes are validated too");
    }
}
