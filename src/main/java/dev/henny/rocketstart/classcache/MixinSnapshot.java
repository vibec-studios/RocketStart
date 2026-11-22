package dev.henny.rocketstart.classcache;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Immutable view of the prepared Mixin configuration: which mixins apply to which class (after all config plugins
 * made their decisions), which classes are coupled and which must never be served from the cache.
 */
final class MixinSnapshot {
    /** Target or mixin class (binary name) to a hash of everything that decides its transformation. */
    final Map<String, Long> hashes;
    /**
     * Target to the accessor mixins with static accessors/invokers. Mixin names their implementations in the target
     * with the random session id, so target and accessor interface must always come from the same session.
     */
    final Map<String, List<String>> companions;
    /** Reverse of {@link #companions}: static accessor mixin to its targets. */
    final Map<String, List<String>> companionTargets;
    /** Targets of config plugins whose apply hooks have side effects, plus their mixins. */
    final Set<String> sensitive;
    /** True when only Mixin's own class generators are registered. */
    final boolean onlyBuiltinGenerators;
    /** Non-null when the cache must not be used at all in this session. */
    final String disableReason;
    /**
     * Live check of verified extensions (see {@link KnownExtensions}) for classes that must be transformed live, or
     * null. Unlike the rest of the snapshot it is evaluated at load time, so late registrations are honoured.
     */
    final Predicate<String> liveGuard;

    MixinSnapshot(Map<String, Long> hashes, Map<String, List<String>> companions, Set<String> sensitive,
            boolean onlyBuiltinGenerators, String disableReason) {
        this(hashes, companions, sensitive, onlyBuiltinGenerators, disableReason, null);
    }

    MixinSnapshot(Map<String, Long> hashes, Map<String, List<String>> companions, Set<String> sensitive,
            boolean onlyBuiltinGenerators, String disableReason, Predicate<String> liveGuard) {
        this.hashes = Map.copyOf(hashes);
        this.companions = Map.copyOf(companions);
        Map<String, List<String>> reverse = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : companions.entrySet()) {
            for (String mixin : entry.getValue()) reverse.computeIfAbsent(mixin, k -> new ArrayList<>()).add(entry.getKey());
        }
        Map<String, List<String>> sortedReverse = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : reverse.entrySet()) {
            List<String> targets = new ArrayList<>(entry.getValue());
            targets.sort(null);
            sortedReverse.put(entry.getKey(), List.copyOf(targets));
        }
        this.companionTargets = Map.copyOf(sortedReverse);
        this.sensitive = Set.copyOf(sensitive);
        this.onlyBuiltinGenerators = onlyBuiltinGenerators;
        this.disableReason = disableReason;
        this.liveGuard = liveGuard;
    }

    /** True if a verified extension may rewrite this class right now; such a class is never cached or served. */
    boolean forcedLive(String name) {
        Predicate<String> guard = liveGuard;
        if (guard == null || name == null) return false;
        try {
            return guard.test(name);
        } catch (RuntimeException | LinkageError error) {
            return true;
        }
    }

    long hashFor(String name) {
        Long hash = hashes.get(name);
        return hash == null ? 0 : hash;
    }

    /** Collects mixin descriptions per target and hashes them in a stable order. */
    static final class Builder {
        private final Map<String, List<String>> perTarget = new HashMap<>();
        private final Map<String, List<String>> mixinTargets = new HashMap<>();
        private final Map<String, String> mixinIdentity = new HashMap<>();
        private final Map<String, List<String>> companions = new HashMap<>();
        private final Set<String> sensitive = new HashSet<>();
        private boolean onlyBuiltinGenerators = true;
        private String disableReason;
        private Predicate<String> liveGuard;

        Builder mixin(String config, String mixinClass, int priority, String target, boolean sensitiveConfig,
                boolean staticAccessor) {
            String targetName = target.replace('/', '.');
            String mixinName = mixinClass.replace('/', '.');
            perTarget.computeIfAbsent(targetName, k -> new ArrayList<>()).add(config + "|" + mixinName + "|" + priority);
            List<String> targets = mixinTargets.computeIfAbsent(mixinName, k -> new ArrayList<>());
            if (!targets.contains(targetName)) targets.add(targetName);
            mixinIdentity.put(mixinName, config + "|" + priority);
            if (staticAccessor) {
                List<String> list = companions.computeIfAbsent(targetName, k -> new ArrayList<>());
                if (!list.contains(mixinName)) list.add(mixinName);
            }
            if (sensitiveConfig) {
                sensitive.add(targetName);
                sensitive.add(mixinName);
            }
            return this;
        }

        Builder sensitive(String name) {
            sensitive.add(name.replace('/', '.'));
            return this;
        }

        Builder customGenerators() {
            onlyBuiltinGenerators = false;
            return this;
        }

        Builder liveGuard(Predicate<String> guard) {
            liveGuard = liveGuard == null ? guard : liveGuard.or(guard);
            return this;
        }

        Builder disable(String reason) {
            if (disableReason == null) disableReason = reason;
            return this;
        }

        MixinSnapshot build() {
            Map<String, Long> hashes = new HashMap<>();
            for (Map.Entry<String, List<String>> entry : perTarget.entrySet()) {
                List<String> parts = new ArrayList<>(entry.getValue());
                parts.sort(null);
                hashes.put(entry.getKey(), Hashing.strings(parts));
            }
            for (Map.Entry<String, List<String>> entry : mixinTargets.entrySet()) {
                List<String> parts = new ArrayList<>(entry.getValue());
                parts.sort(null);
                parts.add(0, "mixin|" + mixinIdentity.get(entry.getKey()));
                // A mixin class is never a target itself, so both kinds share one map.
                hashes.putIfAbsent(entry.getKey(), Hashing.strings(parts));
            }
            Map<String, List<String>> sortedCompanions = new HashMap<>();
            for (Map.Entry<String, List<String>> entry : companions.entrySet()) {
                List<String> list = new ArrayList<>(entry.getValue());
                list.sort(null);
                sortedCompanions.put(entry.getKey(), List.copyOf(list));
            }
            return new MixinSnapshot(hashes, sortedCompanions, sensitive, onlyBuiltinGenerators, disableReason, liveGuard);
        }
    }
}
