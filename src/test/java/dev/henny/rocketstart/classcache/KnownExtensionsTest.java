package dev.henny.rocketstart.classcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class KnownExtensionsTest {
    /** Shape of Manningham Mills' extension: the replacer map keyed by internal names. */
    static final class FakeMmExtension {
        @SuppressWarnings("unused")
        private final Map<String, Object> classReplacers;

        FakeMmExtension(Map<String, Object> classReplacers) {
            this.classReplacers = classReplacers;
        }
    }

    static final class WithoutReplacers {
    }

    private static final byte[] CLASS_BYTES = "verified class file".getBytes(StandardCharsets.UTF_8);
    private static final Set<String> PINNED = Set.of(KnownExtensions.sha256(CLASS_BYTES));

    @Test
    void verifiedVersionGuardsExactlyTheReplacedClassesIncludingLateOnes() {
        Map<String, Object> replacers = new HashMap<>();
        replacers.put("net/minecraft/Replaced", new Object());
        KnownExtensions.Verdict verdict = KnownExtensions.verifyMm(new FakeMmExtension(replacers), CLASS_BYTES, PINNED);
        assertNotNull(verdict.guard);
        assertNull(verdict.rejection);
        assertTrue(verdict.guard.test("net.minecraft.Replaced"));
        assertFalse(verdict.guard.test("net.minecraft.Other"));
        replacers.put("net/minecraft/Other", new Object());
        assertTrue(verdict.guard.test("net.minecraft.Other"), "registered after the snapshot: still live");
    }

    @Test
    void otherVersionsAndShapesAreRejected() {
        KnownExtensions.Verdict unknown = KnownExtensions.verifyMm(new FakeMmExtension(new HashMap<>()),
                "other build".getBytes(StandardCharsets.UTF_8), PINNED);
        assertNull(unknown.guard);
        assertTrue(unknown.rejection.startsWith("unbekannte Version"), unknown.rejection);

        KnownExtensions.Verdict unreadable = KnownExtensions.verifyMm(new FakeMmExtension(new HashMap<>()), null, PINNED);
        assertNull(unreadable.guard);

        KnownExtensions.Verdict missingField = KnownExtensions.verifyMm(new WithoutReplacers(), CLASS_BYTES, PINNED);
        assertNull(missingField.guard);
        assertTrue(missingField.rejection.contains("classReplacers"), missingField.rejection);
    }

    @Test
    void failingLookupsCountAsLive() {
        Map<String, Object> broken = new HashMap<>() {
            @Override
            public boolean containsKey(Object key) {
                throw new IllegalStateException("concurrent change");
            }
        };
        KnownExtensions.Verdict verdict = KnownExtensions.verifyMm(new FakeMmExtension(broken), CLASS_BYTES, PINNED);
        assertTrue(verdict.guard.test("a.Anything"));
    }

    @Test
    void onlyManninghamMillsIsKnownAndTheSwitchTurnsItOff() {
        assertTrue(KnownExtensions.known(KnownExtensions.MM_EXTENSION));
        assertFalse(KnownExtensions.known("com.example.Extension"));
        assertNull(KnownExtensions.verify(new WithoutReplacers()), "unknown extensions are not judged here");
        for (String pin : KnownExtensions.MM_EXTENSION_SHA256) assertEquals(64, pin.length());

        String previous = System.getProperty("rocketstart.classCache.mmExtension");
        try {
            System.setProperty("rocketstart.classCache.mmExtension", "false");
            assertFalse(KnownExtensions.mmEnabled());
            System.clearProperty("rocketstart.classCache.mmExtension");
            assertTrue(KnownExtensions.mmEnabled());
        } finally {
            if (previous != null) System.setProperty("rocketstart.classCache.mmExtension", previous);
        }
    }
}
