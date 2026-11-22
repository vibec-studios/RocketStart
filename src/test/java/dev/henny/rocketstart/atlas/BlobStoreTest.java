package dev.henny.rocketstart.atlas;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;

class BlobStoreTest {
    private Path dir;

    // Memory-mapped files cannot be deleted on Windows until they are garbage collected, so no @TempDir.
    @BeforeEach
    void createDirectory() throws IOException {
        Path root = Path.of("build", "tmp", "rocketstart-tests");
        Files.createDirectories(root);
        dir = Files.createTempDirectory(root, "blobstore");
    }

    private BlobStore store(long maxBytes) {
        return new BlobStore(dir, "atlas", maxBytes, 1 << 20);
    }

    private static CacheKey key(int i) {
        return CacheKey.builder("test").putInt(i).build();
    }

    private static byte[] value(int i, int size) {
        byte[] bytes = new byte[size];
        Arrays.fill(bytes, (byte) i);
        return bytes;
    }

    private static byte[] bytes(BlobStore.Blob blob) {
        ByteBuffer data = blob.data().duplicate();
        byte[] out = new byte[data.remaining()];
        data.get(out);
        return out;
    }

    @Test
    void missingDirectoryIsAnEmptyStore() {
        assertNull(new BlobStore(dir.resolve("absent"), "atlas", 1 << 20, 1 << 20).get(key(1)));
    }

    @Test
    void pendingBlobsAreServedBeforeAndAfterFlush() throws IOException {
        BlobStore first = store(1 << 20);
        assertTrue(first.put(key(1), value(1, 100), 42));
        assertArrayEquals(value(1, 100), bytes(first.get(key(1))));

        BlobStore.FlushResult result = first.flush();
        assertNotNull(result);
        assertEquals(1, result.newEntries());
        assertTrue(Files.exists(dir.resolve("atlas-1.bin")));
        assertFalse(first.hasPending());
        assertArrayEquals(value(1, 100), bytes(first.get(key(1))));

        BlobStore reopened = store(1 << 20);
        BlobStore.Blob blob = reopened.get(key(1));
        assertArrayEquals(value(1, 100), bytes(blob));
        assertEquals(42, blob.costMicros());
        assertNull(reopened.get(key(2)));
        assertEquals(1, reopened.generation());
    }

    @Test
    void newGenerationKeepsOldEntriesAndLatestFileWins() throws IOException {
        BlobStore first = store(1 << 20);
        first.put(key(1), value(1, 10), 1);
        first.flush();
        BlobStore second = store(1 << 20);
        second.put(key(2), value(2, 20), 2);
        second.flush();

        BlobStore third = store(1 << 20);
        assertEquals(2, third.generation());
        assertArrayEquals(value(1, 10), bytes(third.get(key(1))));
        assertArrayEquals(value(2, 20), bytes(third.get(key(2))));
    }

    @Test
    void flushWithoutPendingWritesNothing() throws IOException {
        assertNull(store(1 << 20).flush());
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void sizeLimitKeepsMostRecentlyUsedEntries() throws IOException {
        BlobStore first = store(1 << 20);
        for (int i = 0; i < 4; i++) first.put(key(i), value(i, 50), 1);
        first.flush();

        BlobStore second = new BlobStore(dir, "atlas", 120, 1 << 20);
        assertNotNull(second.get(key(3)));
        assertTrue(second.put(key(9), value(9, 50), 1));
        BlobStore.FlushResult result = second.flush();
        assertEquals(2, result.entries());

        BlobStore third = store(1 << 20);
        assertNotNull(third.get(key(9)));
        assertNotNull(third.get(key(3)));
        assertNull(third.get(key(0)));
    }

    @Test
    void unusedEntriesAgeOut() throws IOException {
        BlobStore first = store(1 << 20);
        first.put(key(-1), value(1, 10), 1);
        first.flush();
        for (int generation = 0; generation <= BlobStore.MAX_AGE; generation++) {
            BlobStore next = store(1 << 20);
            next.put(key(generation), value(2, 10), 1);
            next.flush();
        }
        assertNull(store(1 << 20).get(key(-1)));
    }

    @Test
    void usedEntriesSurviveAging() throws IOException {
        BlobStore first = store(1 << 20);
        first.put(key(-1), value(1, 10), 1);
        first.flush();
        for (int generation = 0; generation <= BlobStore.MAX_AGE; generation++) {
            BlobStore next = store(1 << 20);
            assertNotNull(next.get(key(-1)));
            next.put(key(generation), value(2, 10), 1);
            next.flush();
        }
        assertNotNull(store(1 << 20).get(key(-1)));
    }

    @Test
    void corruptBlobIsAMissAndDroppedOnNextWrite() throws IOException {
        BlobStore first = store(1 << 20);
        first.put(key(1), value(1, 64), 1);
        first.put(key(2), value(2, 64), 1);
        first.flush();
        Path file = dir.resolve("atlas-1.bin");
        long size = Files.size(file);
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE, StandardOpenOption.READ)) {
            ByteBuffer last = ByteBuffer.allocate(1);
            channel.read(last, size - 1);
            last.put(0, (byte) (last.get(0) ^ 0x5A));
            channel.write(last.rewind(), size - 1);
        }

        BlobStore reopened = store(1 << 20);
        int intact = 0;
        int broken = 0;
        for (int i = 1; i <= 2; i++) {
            if (reopened.get(key(i)) != null) intact++;
            else broken++;
        }
        assertEquals(1, intact);
        assertEquals(1, broken);
        assertEquals(1, reopened.corruptEntries());
        reopened.put(key(3), value(3, 8), 1);
        assertEquals(2, reopened.flush().entries());
    }

    @Test
    void damagedIndexDiscardsTheFile() throws IOException {
        BlobStore first = store(1 << 20);
        first.put(key(1), value(1, 64), 1);
        first.flush();
        Path file = dir.resolve("atlas-1.bin");
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.write(ByteBuffer.wrap(new byte[]{1, 2, 3, 4}), BlobStore.HEADER_BYTES + 2);
        }
        BlobStore reopened = store(1 << 20);
        assertNull(reopened.get(key(1)));
        assertEquals(0, reopened.generation());
    }

    @Test
    void foreignFilesAreIgnored() throws IOException {
        Files.write(dir.resolve("atlas-7.bin"), new byte[]{1, 2, 3});
        Files.write(dir.resolve("font-3.bin"), new byte[100]);
        BlobStore store = store(1 << 20);
        assertNull(store.get(key(1)));
        assertEquals(0, store.generation());
    }

    @Test
    void pendingBudgetAndDuplicatesAreRespected() {
        BlobStore store = new BlobStore(dir, "atlas", 1 << 20, 150);
        assertTrue(store.put(key(1), value(1, 100), 1));
        assertTrue(store.put(key(1), value(1, 100), 1));
        assertEquals(100, store.pendingBytes());
        assertFalse(store.put(key(2), value(2, 100), 1));
        assertEquals(1, store.rejectedPuts());
    }
}
