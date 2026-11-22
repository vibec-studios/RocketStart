package dev.henny.rocketstart.classcache;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Mixin extensions whose apply hooks were verified by hand and are safe as long as a few classes are always
 * transformed live. Only the exact class files that were verified are accepted (pinned by SHA-256); any other version
 * falls back to the general rule, which switches the cache off for the session.
 *
 * <p>Manningham Mills ({@code com.chocohead.mm.Extension}, Fabric-ASM 2.3), verified from its bytecode:
 * <ul>
 *   <li>{@code preApply}: for target classes that are not mixins, looks up {@code classReplacers.get(name)} and, if
 *       present, lets that consumer rewrite the class. Nothing else. Every class registered through
 *       {@code ClassTinkerers.addReplacement} also receives a generated mixin in {@code mixins.mm.json}, whose plugin
 *       has apply hooks, so these classes are transformed live anyway. The guard below additionally keeps every class
 *       that is in the map at load time live, which covers replacements registered after Mixin selected its
 *       configurations.</li>
 *   <li>{@code postApply}: removes {@code L<mixinPackage><name>;} from the class signature. A pure function of the
 *       transformed class and a constant from MM's mixin config (part of the jar, hence of the cache key), so its
 *       effect is captured in the cached bytes.</li>
 *   <li>{@code export} and {@code checkActive}: no side effects.</li>
 * </ul>
 */
final class KnownExtensions {
    static final String MM_EXTENSION = "com.chocohead.mm.Extension";
    /** Fabric-ASM 2.3 (the same class file ships in every jar-in-jar copy seen so far). */
    static final Set<String> MM_EXTENSION_SHA256 =
            Set.of("456436aa0483e43d9e6d7f1e9f289769dff9083dfd7139f348ee2bfb6ff11432");

    private KnownExtensions() {}

    /** {@code -Drocketstart.classCache.mmExtension=false} restores the old behaviour (cache off with MM present). */
    static boolean mmEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty("rocketstart.classCache.mmExtension"));
    }

    /** Outcome of a verification: either a guard for classes that must stay live, or why it was rejected. */
    static final class Verdict {
        final Predicate<String> guard;
        final String label;
        final String rejection;

        private Verdict(Predicate<String> guard, String label, String rejection) {
            this.guard = guard;
            this.label = label;
            this.rejection = rejection;
        }

        static Verdict accepted(Predicate<String> guard, String label) {
            return new Verdict(guard, label, null);
        }

        static Verdict rejected(String reason) {
            return new Verdict(null, null, reason);
        }
    }

    /** True if {@link #verify} knows something about this extension class. */
    static boolean known(String className) {
        return MM_EXTENSION.equals(className);
    }

    /** Null if the extension is not one of ours to judge. */
    static Verdict verify(Object extension) {
        String name = extension.getClass().getName();
        if (!known(name)) return null;
        if (!mmEnabled()) return Verdict.rejected("Freigabe abgeschaltet mit -Drocketstart.classCache.mmExtension=false");
        return verifyMm(extension, classBytes(extension.getClass()), MM_EXTENSION_SHA256);
    }

    static Verdict verifyMm(Object extension, byte[] classBytes, Set<String> pinned) {
        if (classBytes == null) return Verdict.rejected("Klassendatei nicht lesbar");
        String sha = sha256(classBytes);
        if (!pinned.contains(sha)) return Verdict.rejected("unbekannte Version (SHA-256 " + sha.substring(0, 16) + "…)");
        Map<?, ?> replacers;
        try {
            Field field = extension.getClass().getDeclaredField("classReplacers");
            field.setAccessible(true);
            Object value = field.get(extension);
            if (!(value instanceof Map<?, ?> map)) return Verdict.rejected("classReplacers ist keine Map");
            replacers = map;
        } catch (ReflectiveOperationException | RuntimeException error) {
            return Verdict.rejected("classReplacers nicht lesbar: " + error);
        }
        return Verdict.accepted(new ReplacerGuard(replacers), "Manningham Mills");
    }

    /** Classes that MM's extension would rewrite in preApply; binary names in, MM uses internal names. */
    static final class ReplacerGuard implements Predicate<String> {
        private final Map<?, ?> replacers;

        ReplacerGuard(Map<?, ?> replacers) {
            this.replacers = replacers;
        }

        @Override
        public boolean test(String binaryName) {
            try {
                return replacers.containsKey(binaryName.replace('.', '/'));
            } catch (RuntimeException concurrentChange) {
                return true; // unsure: transform live
            }
        }

        int size() {
            try {
                return replacers.size();
            } catch (RuntimeException concurrentChange) {
                return -1;
            }
        }
    }

    private static byte[] classBytes(Class<?> type) {
        String resource = type.getName().replace('.', '/') + ".class";
        ClassLoader loader = type.getClassLoader();
        try (InputStream in = loader != null ? loader.getResourceAsStream(resource)
                : ClassLoader.getSystemResourceAsStream(resource)) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
