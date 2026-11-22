package dev.henny.rocketstart.classcache;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.IExtensionRegistry;

/**
 * Replaces Mixin's transformer in Knot. A valid cache entry is returned without calling Mixin; everything else is
 * delegated to the original transformer and recorded. Lookups only read immutable or concurrent structures.
 */
final class CachingTransformer implements IMixinTransformer {
    static final String OWN_PACKAGE = "dev.henny.rocketstart.classcache.";
    static final String SYNTHETIC_PREFIX = "org.spongepowered.asm.synthetic.";
    static final long MAX_RECORDED_BYTES = 512L * 1024 * 1024;
    private static final int MAX_ORDER = 200_000;
    private static final byte[][] VOLATILE_MARKERS = {
            // Mixin's numbered @ModifyArgs classes: the numbers depend on the order of live transformations.
            "org/spongepowered/asm/synthetic/".getBytes(StandardCharsets.US_ASCII),
            // MixinExtras defines its LocalRef implementations only while it transforms a class.
            "/sugar/impl/ref/generated/".getBytes(StandardCharsets.US_ASCII),
    };
    private static final ThreadLocal<int[]> DEPTH = ThreadLocal.withInitial(() -> new int[1]);
    /** Set while our own code talks to Mixin; class loads it triggers go straight to Mixin. */
    private static final ThreadLocal<int[]> OWN_CODE = ThreadLocal.withInitial(() -> new int[1]);
    /** Name the current prefetch thread is loading; such a class must not fall back to the parent loader. */
    static final ThreadLocal<String> PREFETCHING = new ThreadLocal<>();

    static final class PrefetchSkip extends RuntimeException {
        static final PrefetchSkip INSTANCE = new PrefetchSkip();

        private PrefetchSkip() {
            super("RocketStart prefetch skipped", null, false, false);
        }
    }

    static final class Stats {
        final LongAdder hitUnchanged = new LongAdder();
        final LongAdder hitTransformed = new LongAdder();
        final LongAdder hitGenerated = new LongAdder();
        final LongAdder misses = new LongAdder();
        final LongAdder corrupt = new LongAdder();
        final LongAdder volatileSkipped = new LongAdder();
        final LongAdder negativeShortcuts = new LongAdder();
        final LongAdder liveNanos = new LongAdder();
        final LongAdder liveTransformedNanos = new LongAdder();
        final LongAdder liveTransformedCount = new LongAdder();
        final LongAdder liveUnchangedNanos = new LongAdder();
        final LongAdder liveUnchangedCount = new LongAdder();

        long hits() {
            return hitUnchanged.sum() + hitTransformed.sum() + hitGenerated.sum();
        }
    }

    /** Entries chosen for a save plus the recorded entries they supersede. */
    static final class SaveSet {
        final List<CacheEntry> entries;
        final List<String> order;
        final Collection<CacheEntry> recordedIncluded;
        final int dropped;
        final long recordMark;

        SaveSet(List<CacheEntry> entries, List<String> order, Collection<CacheEntry> recordedIncluded, int dropped,
                long recordMark) {
            this.entries = entries;
            this.order = order;
            this.recordedIncluded = recordedIncluded;
            this.dropped = dropped;
            this.recordMark = recordMark;
        }
    }

    final IMixinTransformer original;
    final CacheFile base;
    final int sessionTag;
    final Stats stats = new Stats();
    private final MixinAccess access;
    private final List<String> excludedPrefixes;
    private final AccessSink sink = new AccessSink();

    private volatile MixinSnapshot snapshot;
    private volatile boolean resnapshot;
    private volatile Set<String> invalid = Set.of();
    private volatile boolean serving;
    private volatile boolean recording = true;
    private volatile String disableReason;
    private volatile boolean orderOpen = true;
    private volatile int invalidCount;
    private volatile boolean broken;
    private volatile boolean syntheticDirty;

    private final ConcurrentHashMap<String, CacheEntry> recorded = new ConcurrentHashMap<>();
    private final Set<Integer> brokenGroups = ConcurrentHashMap.newKeySet();
    private final Set<Integer> servedGroups = ConcurrentHashMap.newKeySet();
    private volatile boolean pendingIgnored;
    private final Set<String> liveNestHosts = ConcurrentHashMap.newKeySet();
    private final Set<String> noRecord = ConcurrentHashMap.newKeySet();
    private final Set<String> missedBase = ConcurrentHashMap.newKeySet();
    private final Set<String> orderSeen = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<String> order = new ConcurrentLinkedQueue<>();
    private final AtomicLong recordedBytes = new AtomicLong();
    private final AtomicLong records = new AtomicLong();
    private volatile long savedRecords;
    private volatile long snapshotNanos;

    CachingTransformer(IMixinTransformer original, MixinAccess access, CacheFile base, int sessionTag,
            List<String> excludedPrefixes) {
        this.original = original;
        this.access = access;
        this.base = base;
        this.sessionTag = sessionTag;
        this.excludedPrefixes = List.copyOf(excludedPrefixes);
        this.serving = base != null;
    }

    // --- IMixinTransformer -------------------------------------------------------------------------------------

    @Override
    public byte[] transformClassBytes(String name, String transformedName, byte[] basicClass) {
        if (broken || transformedName == null || transformedName.startsWith(OWN_PACKAGE) || OWN_CODE.get()[0] > 0) {
            return original.transformClassBytes(name, transformedName, basicClass);
        }
        MixinSnapshot snap;
        CacheEntry entry;
        String generatedOwner;
        try {
            snap = snapshot;
            if (snap == null || resnapshot) {
                MixinSnapshot fresh = refreshSnapshot();
                if (fresh != null) snap = fresh;
            }
            if (snap == null) {
                // Mixin is still selecting configurations; nothing reliable to compare against yet.
                return original.transformClassBytes(name, transformedName, basicClass);
            }
            if (basicClass == null) {
                byte[] cached = generatedHit(transformedName);
                if (cached != null) return cached;
                generatedOwner = innerOwner(transformedName);
                if (snap.onlyBuiltinGenerators && generatedOwner == null && !transformedName.startsWith(SYNTHETIC_PREFIX)
                        && !transformedName.equals(PREFETCHING.get())) {
                    // No generator could produce this name; Mixin would return null after taking its global lock.
                    stats.negativeShortcuts.increment();
                    return null;
                }
                entry = null;
            } else {
                generatedOwner = null;
                noteOrder(transformedName);
                entry = base == null ? null : base.entries.get(transformedName);
                if (entry != null && entry.kind != CacheEntry.GENERATED && usable(entry)
                        && entry.rawLength == basicClass.length && entry.rawHash == Hashing.bytes(basicClass)) {
                    if (entry.kind == CacheEntry.UNCHANGED) {
                        served(entry);
                        stats.hitUnchanged.increment();
                        return basicClass;
                    }
                    byte[] cached = entry.data();
                    if (cached != null) {
                        served(entry);
                        stats.hitTransformed.increment();
                        return cached;
                    }
                    stats.corrupt.increment();
                }
            }
        } catch (RuntimeException | LinkageError | InternalError error) {
            fail(error);
            return original.transformClassBytes(name, transformedName, basicClass);
        }
        if (basicClass == null) {
            // A prefetched name without class file would otherwise be defined by the parent class loader.
            if (transformedName.equals(PREFETCHING.get())) throw PrefetchSkip.INSTANCE;
            return generateLive(name, transformedName, generatedOwner);
        }
        return live(snap, entry, name, transformedName, basicClass);
    }

    @Override
    public void audit(MixinEnvironment environment) {
        original.audit(environment);
    }

    @Override
    public List<String> reload(String mixinClass, ClassNode classNode) {
        return original.reload(mixinClass, classNode);
    }

    @Override
    public boolean computeFramesForClass(MixinEnvironment environment, String name, ClassNode classNode) {
        return original.computeFramesForClass(environment, name, classNode);
    }

    @Override
    public byte[] transformClass(MixinEnvironment environment, String name, byte[] classBytes) {
        return original.transformClass(environment, name, classBytes);
    }

    @Override
    public boolean transformClass(MixinEnvironment environment, String name, ClassNode classNode) {
        return original.transformClass(environment, name, classNode);
    }

    @Override
    public boolean couldTransformClass(MixinEnvironment environment, String name) {
        return original.couldTransformClass(environment, name);
    }

    @Override
    public byte[] generateClass(MixinEnvironment environment, String name) {
        return original.generateClass(environment, name);
    }

    @Override
    public boolean generateClass(MixinEnvironment environment, String name, ClassNode classNode) {
        return original.generateClass(environment, name, classNode);
    }

    @Override
    public IExtensionRegistry getExtensions() {
        return original.getExtensions();
    }

    // --- lookup ------------------------------------------------------------------------------------------------

    /** Cached bytes of a class without class file (a generated mixin inner class), or null. */
    private byte[] generatedHit(String transformedName) {
        CacheEntry entry = base == null ? null : base.entries.get(transformedName);
        // Other kinds: the class file is simply not visible locally (parent-sourced), not a cache miss.
        if (entry == null || entry.kind != CacheEntry.GENERATED) return null;
        if (usable(entry)) {
            byte[] cached = entry.data();
            if (cached != null) {
                served(entry);
                stats.hitGenerated.increment();
                noteOrder(transformedName);
                return cached;
            }
            stats.corrupt.increment();
        }
        missed(entry);
        return null;
    }

    private byte[] generateLive(String name, String transformedName, String owner) {
        byte[] out = timed(name, transformedName, null);
        if (out != null && !broken) {
            try {
                noteOrder(transformedName);
                if (owner != null) sink.generated(owner, transformedName, out);
            } catch (RuntimeException | LinkageError | InternalError error) {
                fail(error);
            }
        }
        return out;
    }

    private byte[] live(MixinSnapshot snap, CacheEntry entry, String name, String transformedName, byte[] input) {
        boolean pendingConfigs = false;
        boolean outermost = DEPTH.get()[0] == 0;
        try {
            if (entry != null) missed(entry);
            stats.misses.increment();
            pendingConfigs = !pendingIgnored && access.configsPending();
        } catch (RuntimeException | LinkageError | InternalError error) {
            fail(error);
        }
        byte[] out = timed(name, transformedName, input);
        if (out == null || broken) return out;
        try {
            if (pendingConfigs) {
                if (!access.configsPending()) {
                    // Mixin selected the late configurations during this call; compare against the new state.
                    resnapshot = true;
                } else if (outermost) {
                    // Mixin only selects late configurations while it has not applied any mixin yet, so it ignores
                    // them for the rest of the session and its output stays what the cache recorded.
                    pendingIgnored = true;
                }
            }
            boolean unchanged = out == input || Arrays.equals(out, input);
            if (!unchanged) syntheticDirty = true;
            if (syntheticDirty && DEPTH.get()[0] == 0) {
                // Only when no transformation runs on this thread any more, so the owners are completely applied.
                syntheticDirty = false;
                if (!ownCode(() -> access.afterLiveTransform(sink))) syntheticDirty = true;
            }
            record(snap, transformedName, input, out, unchanged);
        } catch (RuntimeException | LinkageError | InternalError error) {
            fail(error);
        }
        return out;
    }

    private static boolean ownCode(java.util.function.BooleanSupplier action) {
        int[] own = OWN_CODE.get();
        own[0]++;
        try {
            return action.getAsBoolean();
        } finally {
            own[0]--;
        }
    }

    /** Captures inner classes Mixin registered since the last capture; called before every save. */
    void captureSynthetic() {
        if (broken) return;
        try {
            syntheticDirty = false;
            if (!ownCode(() -> access.afterLiveTransform(sink))) syntheticDirty = true;
        } catch (RuntimeException | LinkageError | InternalError error) {
            fail(error);
        }
    }

    private void served(CacheEntry entry) {
        if (entry.group != 0) servedGroups.add(entry.group);
    }

    private void fail(Throwable error) {
        boolean first = !broken;
        broken = true;
        serving = false;
        recording = false;
        if (disableReason == null) disableReason = "interner Fehler: " + error;
        if (first) {
            ClassCache.LOGGER.warn("[RocketStart] Klassen-Kühlhaus abgeschaltet, normales Klassenladen ab jetzt", error);
        }
    }

    private void missed(CacheEntry entry) {
        missedBase.add(entry.name);
        if (entry.group != 0) brokenGroups.add(entry.group);
    }

    private byte[] timed(String name, String transformedName, byte[] input) {
        int[] depth = DEPTH.get();
        long start = depth[0]++ == 0 ? System.nanoTime() : 0;
        byte[] out = null;
        try {
            out = original.transformClassBytes(name, transformedName, input);
            return out;
        } finally {
            if (--depth[0] == 0) {
                long elapsed = System.nanoTime() - start;
                stats.liveNanos.add(elapsed);
                if (input != null && out != null) {
                    if (out == input || Arrays.equals(out, input)) {
                        stats.liveUnchangedNanos.add(elapsed);
                        stats.liveUnchangedCount.increment();
                    } else {
                        stats.liveTransformedNanos.add(elapsed);
                        stats.liveTransformedCount.increment();
                    }
                }
            }
        }
    }

    private boolean usable(CacheEntry entry) {
        if (broken || invalid.contains(entry.name)) return false;
        // Once one member of a coupled group was served, the others must come from the same recording.
        if (entry.group != 0 && servedGroups.contains(entry.group)) return true;
        if (!serving) return false;
        MixinSnapshot snap = snapshot;
        // A verified extension may rewrite this class (or the owner of this generated class) now: stay live.
        if (snap != null && (snap.forcedLive(entry.name) || snap.forcedLive(entry.mixinSubject()))) return false;
        if (entry.group != 0 && brokenGroups.contains(entry.group)) return false;
        if (!liveNestHosts.isEmpty() && liveNestHosts.contains(entry.name)) return false;
        return pendingIgnored || !access.configsPending();
    }

    /** True if the entry would be served right now; used by the prefetcher. */
    boolean wouldServe(String name) {
        CacheEntry entry = base == null ? null : base.entries.get(name);
        return entry != null && snapshot != null && usable(entry);
    }

    private void noteOrder(String name) {
        if (orderOpen && orderSeen.size() < MAX_ORDER && orderSeen.add(name)) order.add(name);
    }

    // --- recording ---------------------------------------------------------------------------------------------

    private void record(MixinSnapshot snap, String name, byte[] input, byte[] out, boolean unchanged) {
        if (!recording || excluded(name, snap) || noRecord.contains(name)) return;
        if (!unchanged && isVolatile(out)) {
            stats.volatileSkipped.increment();
            return;
        }
        if (!unchanged && recordedBytes.addAndGet(out.length) > MAX_RECORDED_BYTES) {
            recording = false;
            return;
        }
        recorded.put(name, CacheEntry.recorded(name, unchanged ? CacheEntry.UNCHANGED : CacheEntry.TRANSFORMED,
                input.length, Hashing.bytes(input), snap.hashFor(name), sessionTag, "", unchanged ? null : out));
        records.incrementAndGet();
    }

    final class AccessSink implements MixinAccess.Sink {
        @Override
        public void generated(String owner, String name, byte[] bytes) {
            MixinSnapshot snap = snapshot;
            if (!recording || snap == null || bytes == null || excluded(owner, snap) || excluded(name, snap)) return;
            if (isVolatile(bytes)) {
                stats.volatileSkipped.increment();
                noRecord.add(owner);
                recorded.remove(owner);
                return;
            }
            recordedBytes.addAndGet(bytes.length);
            recorded.put(name, CacheEntry.recorded(name, CacheEntry.GENERATED, 0, 0, snap.hashFor(owner), sessionTag,
                    owner, bytes));
            records.incrementAndGet();
        }

        @Override
        public void generationFailed(String owner, String name) {
            noRecord.add(owner);
            recorded.remove(owner);
        }

        @Override
        public void nestHost(String name) {
            liveNestHosts.add(name);
        }
    }

    static boolean isVolatile(byte[] bytes) {
        for (byte[] marker : VOLATILE_MARKERS) {
            if (Hashing.contains(bytes, marker)) return true;
        }
        return false;
    }

    private boolean excluded(String name, MixinSnapshot snap) {
        if (name.startsWith(SYNTHETIC_PREFIX) || snap.sensitive.contains(name) || snap.forcedLive(name)) return true;
        for (String prefix : excludedPrefixes) {
            if (name.startsWith(prefix)) return true;
        }
        return false;
    }

    /** Owner of a Mixin-generated inner class ({@code Target$Name$<32 hex>}), or null for other names. */
    static String innerOwner(String name) {
        int last = name.lastIndexOf('$');
        if (last < 0 || name.length() - last - 1 != 32) return null;
        for (int i = last + 1; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) return null;
        }
        int middle = name.lastIndexOf('$', last - 1);
        if (middle <= 0 || middle == last - 1) return null;
        return name.substring(0, middle);
    }

    // --- snapshot ----------------------------------------------------------------------------------------------

    private MixinSnapshot refreshSnapshot() {
        long start = System.nanoTime();
        MixinSnapshot fresh;
        int[] own = OWN_CODE.get();
        own[0]++;
        try {
            fresh = access.trySnapshot();
        } finally {
            own[0]--;
        }
        if (fresh == null) return null;
        snapshotNanos += System.nanoTime() - start;
        synchronized (this) {
            if (snapshot != null && !resnapshot) return snapshot;
            resnapshot = false;
            if (fresh.disableReason != null) {
                disable(fresh.disableReason);
                recording = false;
            }
            if (base != null) invalid = computeInvalid(fresh);
            snapshot = fresh;
            return fresh;
        }
    }

    private Set<String> computeInvalid(MixinSnapshot snap) {
        Set<String> bad = new HashSet<>();
        Set<Integer> badGroups = new HashSet<>();
        for (CacheEntry entry : base.entries.values()) {
            boolean ok = !excluded(entry.name, snap) && !excluded(entry.mixinSubject(), snap)
                    && snap.hashFor(entry.mixinSubject()) == entry.mixinHash;
            if (!ok) {
                bad.add(entry.name);
                if (entry.group != 0) badGroups.add(entry.group);
            }
        }
        if (!badGroups.isEmpty()) {
            for (CacheEntry entry : base.entries.values()) {
                if (entry.group != 0 && badGroups.contains(entry.group)) bad.add(entry.name);
            }
        }
        invalidCount = bad.size();
        return Set.copyOf(bad);
    }

    void disable(String reason) {
        boolean first = disableReason == null;
        if (first) disableReason = reason;
        serving = false;
        // Nothing of this session will be saved: stop recording right away instead of paying for it until the menu.
        recording = false;
        broken = true;
        if (first) ClassCache.LOGGER.info("[RocketStart] Klassen-Kühlhaus für diesen Start abgeschaltet: {}", reason);
    }

    // --- session control ---------------------------------------------------------------------------------------

    void closeOrder() {
        orderOpen = false;
    }

    boolean serving() {
        return serving;
    }

    boolean recording() {
        return recording;
    }

    String disableReason() {
        return disableReason;
    }

    int invalidCount() {
        return invalidCount;
    }

    int recordedCount() {
        return recorded.size();
    }

    MixinSnapshot snapshot() {
        return snapshot;
    }

    /** Removes entries that were written by a save; entries recorded again in the meantime stay. */
    void markSaved(SaveSet set) {
        for (CacheEntry entry : set.recordedIncluded) recorded.remove(entry.name, entry);
        savedRecords = set.recordMark;
    }

    /** True if something was recorded since the last save. */
    boolean hasUnsaved() {
        return records.get() != savedRecords;
    }

    long snapshotMillis() {
        return snapshotNanos / 1_000_000;
    }

    /**
     * Builds the consistent set of entries to persist: the previous file's valid entries plus everything recorded.
     * Coupled classes (generated inner classes and their owner, static accessor mixins and their target) are only
     * kept if every member is present and all members come from the same session.
     */
    SaveSet collectForSave(CacheFile previous, boolean previousIsBase) {
        MixinSnapshot snap = snapshot;
        if (snap == null) return null;
        long recordMark = records.get();
        Map<String, CacheEntry> all = new HashMap<>();
        List<CacheEntry> fresh = new ArrayList<>(recorded.values());
        long freshBytes = 0;
        for (CacheEntry entry : fresh) freshBytes += entry.dataLength;
        if (previous != null) {
            Set<String> skip = previousIsBase ? invalid : Set.of();
            long carriedBytes = 0;
            for (CacheEntry entry : previous.entries.values()) {
                if (skip.contains(entry.name)) continue;
                // Missed this session and not recorded again: its stored version is outdated.
                if (missedBase.contains(entry.name) && entry.session != sessionTag) continue;
                // Unreadable data counts as absent, so the group check below drops its partners too.
                if (entry.hasData() && entry.data() == null) continue;
                if (freshBytes + carriedBytes + entry.dataLength > CacheFile.MAX_DATA_BYTES) continue;
                carriedBytes += entry.dataLength;
                all.put(entry.name, entry);
            }
        }
        for (CacheEntry entry : fresh) all.put(entry.name, entry);

        UnionFind groups = new UnionFind();
        for (CacheEntry entry : all.values()) {
            if (entry.kind == CacheEntry.GENERATED) groups.union(entry.name, entry.owner);
            List<String> companions = snap.companions.get(entry.name);
            if (companions != null) {
                for (String companion : companions) groups.union(entry.name, companion);
            }
            List<String> accessorTargets = snap.companionTargets.get(entry.name);
            if (accessorTargets != null) {
                for (String target : accessorTargets) groups.union(entry.name, target);
            }
        }
        Map<String, List<String>> members = groups.components();
        Set<String> drop = new HashSet<>();
        Map<String, Integer> groupIds = new HashMap<>();
        int nextGroup = 1;
        for (List<String> component : members.values()) {
            if (component.size() < 2) continue;
            boolean complete = true;
            int session = Integer.MIN_VALUE;
            for (String name : component) {
                CacheEntry entry = all.get(name);
                if (entry == null) {
                    complete = false;
                    break;
                }
                if (session == Integer.MIN_VALUE) {
                    session = entry.session;
                } else if (session != entry.session) {
                    complete = false;
                    break;
                }
            }
            if (!complete) {
                drop.addAll(component);
                continue;
            }
            int id = nextGroup++;
            for (String name : component) groupIds.put(name, id);
        }

        List<CacheEntry> entries = new ArrayList<>(all.size());
        int dropped = 0;
        for (CacheEntry entry : all.values()) {
            if (drop.contains(entry.name)) {
                dropped++;
                continue;
            }
            entries.add(entry.withGroup(groupIds.getOrDefault(entry.name, 0)));
        }
        entries.sort((a, b) -> a.name.compareTo(b.name));

        LinkedHashSet<String> mergedOrder = new LinkedHashSet<>();
        if (previous != null) mergedOrder.addAll(previous.meta.order);
        for (String name : order) {
            if (mergedOrder.size() >= MAX_ORDER) break;
            mergedOrder.add(name);
        }
        List<CacheEntry> included = new ArrayList<>();
        for (CacheEntry entry : fresh) {
            if (!drop.contains(entry.name)) included.add(entry);
        }
        return new SaveSet(entries, List.copyOf(mergedOrder), included, dropped, recordMark);
    }

    static final class UnionFind {
        private final Map<String, String> parent = new HashMap<>();

        void union(String a, String b) {
            String rootA = find(a);
            String rootB = find(b);
            if (!rootA.equals(rootB)) parent.put(rootA, rootB);
        }

        String find(String name) {
            String current = name;
            while (true) {
                String next = parent.get(current);
                if (next == null) {
                    parent.putIfAbsent(current, null);
                    break;
                }
                current = next;
            }
            String root = current;
            current = name;
            while (!current.equals(root)) {
                String next = parent.get(current);
                parent.put(current, root);
                current = next;
            }
            return root;
        }

        Map<String, List<String>> components() {
            Map<String, List<String>> result = new HashMap<>();
            for (String name : new ArrayList<>(parent.keySet())) {
                result.computeIfAbsent(find(name), k -> new ArrayList<>()).add(name);
            }
            return result;
        }
    }
}
