package dev.henny.rocketstart.classcache;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.henny.rocketstart.classcache.CacheFile.Fingerprint;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

class CacheKeyTest {
    @TempDir(cleanup = CleanupMode.NEVER) // mapped files cannot be deleted on Windows while mapped
    Path dir;

    @Test
    void keyIgnoresListOrderButNotContent() {
        List<String> env = List.of("mixin=0.8.7|0.17.5", "java=25");
        List<String> a = CacheKey.lines(env, List.of("b@1", "a@1"), List.of("/mods/b.jar", "/mods/a.jar"));
        List<String> b = CacheKey.lines(env, List.of("a@1", "b@1"), List.of("/mods/a.jar", "/mods/b.jar"));
        assertArrayEquals(CacheKey.digest(a), CacheKey.digest(b));

        List<String> updated = CacheKey.lines(env, List.of("a@2", "b@1"), List.of("/mods/a.jar", "/mods/b.jar"));
        assertFalse(Arrays.equals(CacheKey.digest(a), CacheKey.digest(updated)));
        assertEquals("neu: mod=a@2", CacheKey.firstDifference(a, updated));

        List<String> removed = CacheKey.lines(env, List.of("a@1"), List.of("/mods/a.jar"));
        assertTrue(CacheKey.firstDifference(a, removed).startsWith("entfernt: "));

        List<String> otherJava = CacheKey.lines(List.of("mixin=0.8.7|0.17.5", "java=21"), List.of("a@1", "b@1"),
                List.of("/mods/a.jar", "/mods/b.jar"));
        assertFalse(Arrays.equals(CacheKey.digest(a), CacheKey.digest(otherJava)));
    }

    @Test
    void fingerprintsUseSizeAndTimeFirstAndHashOnlyWhenTheTimeChanged() throws IOException {
        Path jar = Files.write(dir.resolve("mod.jar"), new byte[] {1, 2, 3, 4});
        Files.setLastModifiedTime(jar, FileTime.fromMillis(1_000_000));
        AtomicInteger hashed = new AtomicInteger();
        List<Fingerprint> stored = CacheKey.withHashes(CacheKey.capture(List.of(jar)), List.of(), path -> {
            hashed.incrementAndGet();
            return CacheKey.hashFile(path);
        });
        assertEquals(1, hashed.get());
        assertTrue(stored.get(0).hash() != 0);

        assertNull(CacheKey.check(stored, CacheKey.capture(List.of(jar)), path -> {
            throw new AssertionError("unchanged files must not be hashed");
        }));

        Files.setLastModifiedTime(jar, FileTime.fromMillis(2_000_000));
        assertNull(CacheKey.check(stored, CacheKey.capture(List.of(jar)), CacheKey::hashFile),
                "touched file with identical content stays valid");

        Files.write(jar, new byte[] {1, 2, 3, 5});
        Files.setLastModifiedTime(jar, FileTime.fromMillis(3_000_000));
        assertNotNull(CacheKey.check(stored, CacheKey.capture(List.of(jar)), CacheKey::hashFile),
                "same size, different content");

        Files.write(jar, new byte[] {1, 2, 3});
        assertNotNull(CacheKey.check(stored, CacheKey.capture(List.of(jar)), CacheKey::hashFile), "different size");
    }

    @Test
    void touchedFileWithoutStoredHashIsTreatedAsChanged() throws IOException {
        Path jar = Files.write(dir.resolve("mod.jar"), new byte[] {1, 2, 3, 4});
        Files.setLastModifiedTime(jar, FileTime.fromMillis(1_000_000));
        List<Fingerprint> stored = CacheKey.capture(List.of(jar));
        Files.setLastModifiedTime(jar, FileTime.fromMillis(2_000_000));
        assertNotNull(CacheKey.check(stored, CacheKey.capture(List.of(jar)), CacheKey::hashFile));
    }

    @Test
    void addedAndRemovedFilesInvalidate() throws IOException {
        Path a = Files.write(dir.resolve("a.jar"), new byte[] {1});
        Path b = Files.write(dir.resolve("b.jar"), new byte[] {2});
        List<Fingerprint> one = CacheKey.capture(List.of(a));
        List<Fingerprint> two = CacheKey.capture(List.of(a, b));
        assertTrue(CacheKey.check(one, two, CacheKey::hashFile).startsWith("neue Datei"));
        assertTrue(CacheKey.check(two, one, CacheKey::hashFile).startsWith("entfernte Datei"));
    }

    @Test
    void directoriesAreFingerprintedByTheirListing() throws IOException {
        Path classes = Files.createDirectories(dir.resolve("classes"));
        Path file = Files.write(classes.resolve("A.class"), new byte[] {1});
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_000_000));
        List<Fingerprint> stored = CacheKey.capture(List.of(classes));
        assertEquals(CacheKey.DIRECTORY, stored.get(0).size());
        assertNull(CacheKey.check(stored, CacheKey.capture(List.of(classes)), CacheKey::hashFile));
        Files.write(classes.resolve("B.class"), new byte[] {2});
        assertNotNull(CacheKey.check(stored, CacheKey.capture(List.of(classes)), CacheKey::hashFile));
    }

    @Test
    void reusesUnchangedHashes() throws IOException {
        Path jar = Files.write(dir.resolve("mod.jar"), new byte[] {1, 2});
        List<Fingerprint> first = CacheKey.withHashes(CacheKey.capture(List.of(jar)), List.of(), CacheKey::hashFile);
        List<Fingerprint> second = CacheKey.withHashes(CacheKey.capture(List.of(jar)), first, path -> {
            throw new AssertionError("must reuse the stored hash");
        });
        assertEquals(first, second);
    }

    @Test
    void storeValidatesKeyAndKeepsOnlyTheNewestGeneration() throws IOException {
        CacheStore store = new CacheStore(dir.resolve("classcache"));
        List<String> lines = List.of("format=1", "mod=a@1");
        byte[] digest = CacheKey.digest(lines);
        CacheFile.Meta meta = CacheFileTest.meta(List.of());
        meta.keyLines = lines;
        meta.keyDigest = digest;
        meta.fingerprints = List.of();
        CacheFile first = store.write(meta, List.of(
                CacheEntry.recorded("a.A", CacheEntry.UNCHANGED, 1, 2, 0, 1, "", null)));
        CacheFile second = store.write(meta, List.of(
                CacheEntry.recorded("a.B", CacheEntry.UNCHANGED, 1, 2, 0, 1, "", null)));
        assertTrue(second.meta.generation > first.meta.generation);

        CacheStore.Loaded loaded = store.load(digest, lines, List.of(), CacheKey::hashFile);
        assertNotNull(loaded.file());
        assertTrue(loaded.file().entries.containsKey("a.B"));

        List<String> changed = List.of("format=1", "mod=a@2");
        CacheStore.Loaded stale = store.load(CacheKey.digest(changed), changed, List.of(), CacheKey::hashFile);
        assertNull(stale.file());
        assertTrue(stale.reason().contains("mod=a@2"));

        assertFalse(store.markerExists());
        store.createMarker();
        assertTrue(store.markerExists());
        store.deleteMarker();
        assertFalse(store.markerExists());
    }

    @Test
    void deleteAllRemovesUnmappedGenerations() throws IOException {
        Path directory = Files.createDirectories(dir.resolve("crashed"));
        Files.write(directory.resolve("classes-3.bin"), new byte[] {1});
        Files.write(directory.resolve("classes-4.tmp"), new byte[] {1});
        Files.write(directory.resolve("other.txt"), new byte[] {1});
        CacheStore store = new CacheStore(directory);
        store.deleteAll();
        assertFalse(Files.exists(directory.resolve("classes-3.bin")));
        assertFalse(Files.exists(directory.resolve("classes-4.tmp")));
        assertTrue(Files.exists(directory.resolve("other.txt")));
        CacheStore.Loaded none = store.load(new byte[32], List.of(), List.of(), CacheKey::hashFile);
        assertNull(none.file());
        assertEquals("noch kein Cache vorhanden", none.reason());
    }
}
