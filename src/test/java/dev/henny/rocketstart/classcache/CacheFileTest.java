package dev.henny.rocketstart.classcache;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.henny.rocketstart.classcache.CacheFile.Fingerprint;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

class CacheFileTest {
    @TempDir(cleanup = CleanupMode.NEVER) // mapped files cannot be deleted on Windows while mapped
    Path dir;

    static CacheFile.Meta meta(List<String> order) {
        CacheFile.Meta meta = new CacheFile.Meta();
        meta.generation = 7;
        meta.keyLines = List.of("format=1", "mod=a@1");
        meta.keyDigest = CacheKey.digest(meta.keyLines);
        meta.sessionTag = 42;
        meta.avgTransformedNanos = 1000;
        meta.avgUnchangedNanos = 10;
        meta.fingerprints = List.of(new Fingerprint("a.jar", 10, 20, 30));
        meta.order = order;
        return meta;
    }

    @Test
    void roundTripsEntriesMetaAndOrder() throws IOException {
        byte[] transformed = "transformed-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] generated = "generated".getBytes(StandardCharsets.UTF_8);
        String inner = "a.Mixed$Anonymous$0123456789abcdef0123456789abcdef";
        List<CacheEntry> entries = List.of(
                CacheEntry.recorded("a.Plain", CacheEntry.UNCHANGED, 5, 11, 0, 3, "", null),
                CacheEntry.recorded("a.Mixed", CacheEntry.TRANSFORMED, 6, 12, 99, 3, "", transformed).withGroup(4),
                CacheEntry.recorded(inner, CacheEntry.GENERATED, 0, 0, 99, 3, "a.Mixed", generated).withGroup(4));
        Path file = dir.resolve("classes-7.bin");
        assertEquals(3, CacheFile.write(file, meta(List.of("a.Plain", "a.Mixed")), entries));

        CacheFile read = CacheFile.open(file);
        assertEquals(7, read.meta.generation);
        assertEquals(42, read.meta.sessionTag);
        assertEquals(1000, read.meta.avgTransformedNanos);
        assertEquals(10, read.meta.avgUnchangedNanos);
        assertEquals(List.of("format=1", "mod=a@1"), read.meta.keyLines);
        assertArrayEquals(CacheKey.digest(read.meta.keyLines), read.meta.keyDigest);
        assertEquals(List.of(new Fingerprint("a.jar", 10, 20, 30)), read.meta.fingerprints);
        assertEquals(List.of("a.Plain", "a.Mixed"), read.meta.order);
        assertEquals(transformed.length + generated.length, read.dataBytes);

        CacheEntry plain = read.entries.get("a.Plain");
        assertEquals(CacheEntry.UNCHANGED, plain.kind);
        assertEquals(5, plain.rawLength);
        assertEquals(11, plain.rawHash);
        assertNull(plain.data());

        CacheEntry mixed = read.entries.get("a.Mixed");
        assertEquals(CacheEntry.TRANSFORMED, mixed.kind);
        assertEquals(99, mixed.mixinHash);
        assertEquals(4, mixed.group);
        assertEquals(3, mixed.session);
        assertArrayEquals(transformed, mixed.data());

        CacheEntry generatedEntry = read.entries.get(inner);
        assertEquals("a.Mixed", generatedEntry.owner);
        assertEquals("a.Mixed", generatedEntry.mixinSubject());
        assertArrayEquals(generated, generatedEntry.data());
    }

    @Test
    void rewritesLoadedEntriesIntoANewFile() throws IOException {
        byte[] transformed = {1, 2, 3, 4};
        Path first = dir.resolve("first.bin");
        CacheFile.write(first, meta(List.of()), List.of(
                CacheEntry.recorded("a.Mixed", CacheEntry.TRANSFORMED, 6, 12, 99, 3, "", transformed)));
        CacheFile loaded = CacheFile.open(first);
        Path second = dir.resolve("second.bin");
        CacheFile.write(second, meta(List.of()), List.of(loaded.entries.get("a.Mixed"),
                CacheEntry.recorded("a.New", CacheEntry.TRANSFORMED, 1, 2, 3, 4, "", new byte[] {9})));
        CacheFile again = CacheFile.open(second);
        assertArrayEquals(transformed, again.entries.get("a.Mixed").data());
        assertArrayEquals(new byte[] {9}, again.entries.get("a.New").data());
    }

    @Test
    void detectsCorruptDataIndexAndHeader() throws IOException {
        byte[] transformed = "0123456789".getBytes(StandardCharsets.UTF_8);
        Path file = dir.resolve("classes-1.bin");
        CacheFile.write(file, meta(List.of("a.Mixed")), List.of(
                CacheEntry.recorded("a.Mixed", CacheEntry.TRANSFORMED, 6, 12, 99, 3, "", transformed)));
        byte[] original = Files.readAllBytes(file);

        byte[] data = original.clone();
        data[CacheFile.HEADER_SIZE + 2] ^= 1;
        Path dataFile = Files.write(dir.resolve("data.bin"), data);
        assertNull(CacheFile.open(dataFile).entries.get("a.Mixed").data(), "flipped data byte must fail its checksum");

        byte[] index = original.clone();
        index[index.length - 3] ^= 1;
        Path indexFile = Files.write(dir.resolve("index.bin"), index);
        assertThrows(IOException.class, () -> CacheFile.open(indexFile));

        byte[] header = original.clone();
        header[9] ^= 1;
        Path headerFile = Files.write(dir.resolve("header.bin"), header);
        assertThrows(IOException.class, () -> CacheFile.open(headerFile));

        Path tiny = Files.write(dir.resolve("tiny.bin"), new byte[] {1, 2, 3});
        assertThrows(IOException.class, () -> CacheFile.open(tiny));
    }
}
