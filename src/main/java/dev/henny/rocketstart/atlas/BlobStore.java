package dev.henny.rocketstart.atlas;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32C;

/**
 * Persistent content-addressed blob store. One immutable, memory-mapped file per generation
 * ({@code <name>-<generation>.bin}); new data is collected in memory and written as a new generation.
 * Mapped files are never overwritten (Windows cannot replace them), stale generations are removed on the next open.
 */
public final class BlobStore {
    static final int MAGIC = 0x52534231; // "RSB1"
    static final int VERSION = 1;
    static final int HEADER_BYTES = 48;
    static final int ENTRY_BYTES = 40;
    static final int MAX_ENTRIES = 1_000_000;
    static final long MAX_FILE_BYTES = 1L << 30;
    /** Entries not used by the last this many written generations are dropped. */
    static final int MAX_AGE = 12;

    public record Blob(ByteBuffer data, int costMicros) {}

    public record FlushResult(int entries, int newEntries, int droppedEntries, long bytes, long millis) {}

    private static final class Entry {
        final CacheKey key;
        final int offset;
        final int length;
        final int crc;
        final int lastUsed;
        final int cost;
        volatile boolean used;
        volatile boolean bad;

        Entry(CacheKey key, int offset, int length, int crc, int lastUsed, int cost) {
            this.key = key;
            this.offset = offset;
            this.length = length;
            this.crc = crc;
            this.lastUsed = lastUsed;
            this.cost = cost;
        }
    }

    private record Snapshot(int generation, Path file, ByteBuffer data, Map<CacheKey, Entry> entries, long fileBytes) {
        static final Snapshot EMPTY = new Snapshot(0, null, null, Map.of(), 0L);
    }

    private record Pending(byte[] data, int cost) {}

    private record Out(CacheKey key, Entry old, Pending fresh, int length, int crc, int lastUsed, int cost) {}

    private final Path dir;
    private final String name;
    private final long maxBytes;
    private final long pendingBudget;
    private final Pattern fileName;
    private final Object flushLock = new Object();
    private final ConcurrentHashMap<CacheKey, Pending> pending = new ConcurrentHashMap<>();
    private final AtomicLong pendingBytes = new AtomicLong();
    private final AtomicLong corrupt = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private volatile Snapshot snapshot;
    private volatile long lastPutNanos;

    public BlobStore(Path dir, String name, long maxBytes, long pendingBudget) {
        this.dir = dir;
        this.name = name;
        this.maxBytes = Math.min(maxBytes, MAX_FILE_BYTES - HEADER_BYTES);
        this.pendingBudget = pendingBudget;
        this.fileName = Pattern.compile(Pattern.quote(name) + "-(\\d{1,9})\\.bin");
    }

    public Blob get(CacheKey key) {
        Pending fresh = pending.get(key);
        if (fresh != null) return new Blob(ByteBuffer.wrap(fresh.data).asReadOnlyBuffer(), fresh.cost);
        Snapshot current = snapshot();
        Entry entry = current.entries.get(key);
        if (entry == null || entry.bad) return null;
        ByteBuffer slice = current.data.slice(entry.offset, entry.length);
        if (crc(slice) != entry.crc) {
            entry.bad = true;
            corrupt.incrementAndGet();
            return null;
        }
        entry.used = true;
        return new Blob(slice, entry.cost);
    }

    /** Queues a blob for the next flush. Returns false if it does not fit into the memory budget. */
    public boolean put(CacheKey key, byte[] data, int costMicros) {
        long size = data.length;
        if (pending.containsKey(key)) return true;
        if (size > maxBytes / 2) {
            rejected.incrementAndGet();
            return false;
        }
        if (pendingBytes.addAndGet(size) > pendingBudget) {
            pendingBytes.addAndGet(-size);
            rejected.incrementAndGet();
            return false;
        }
        if (pending.putIfAbsent(key, new Pending(data, Math.max(0, costMicros))) != null) {
            pendingBytes.addAndGet(-size);
        } else {
            lastPutNanos = System.nanoTime();
        }
        return true;
    }

    public boolean hasPending() {
        return !pending.isEmpty();
    }

    public long lastPutNanos() {
        return lastPutNanos;
    }

    public long pendingBytes() {
        return pendingBytes.get();
    }

    public long corruptEntries() {
        return corrupt.get();
    }

    public long rejectedPuts() {
        return rejected.get();
    }

    public long fileBytes() {
        return snapshot().fileBytes;
    }

    public int entryCount() {
        return snapshot().entries.size();
    }

    public int generation() {
        return snapshot().generation;
    }

    private Snapshot snapshot() {
        Snapshot current = snapshot;
        if (current != null) return current;
        synchronized (this) {
            if (snapshot == null) snapshot = open();
            return snapshot;
        }
    }

    private Snapshot open() {
        if (!Files.isDirectory(dir)) return Snapshot.EMPTY;
        List<Path> generations = new ArrayList<>();
        List<Path> leftovers = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, name + "-*")) {
            for (Path file : files) {
                String fileNameText = file.getFileName().toString();
                if (fileName.matcher(fileNameText).matches()) generations.add(file);
                else if (fileNameText.endsWith(".tmp")) leftovers.add(file);
            }
        } catch (IOException | RuntimeException error) {
            return Snapshot.EMPTY;
        }
        generations.sort(Comparator.comparingInt(this::generationOf).reversed());
        Snapshot chosen = Snapshot.EMPTY;
        for (Path file : generations) {
            try {
                chosen = read(file);
                break;
            } catch (IOException | RuntimeException error) {
                corrupt.incrementAndGet();
                leftovers.add(file);
            }
        }
        for (Path file : generations) {
            if (!file.equals(chosen.file)) leftovers.add(file);
        }
        for (Path file : leftovers) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException | RuntimeException ignored) {
                // Still mapped by another instance; the next start retries.
            }
        }
        return chosen;
    }

    private int generationOf(Path file) {
        Matcher matcher = fileName.matcher(file.getFileName().toString());
        return matcher.matches() ? Integer.parseInt(matcher.group(1)) : -1;
    }

    private Snapshot read(Path file) throws IOException {
        long size = Files.size(file);
        if (size < HEADER_BYTES || size > MAX_FILE_BYTES) throw new IOException("Invalid cache size");
        MappedByteBuffer mapped;
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0, size);
        }
        ByteBuffer header = mapped.duplicate();
        if (header.getInt(0) != MAGIC || header.getInt(4) != VERSION) throw new IOException("Unknown cache format");
        int generation = header.getInt(8);
        int count = header.getInt(12);
        long dataStart = header.getLong(16);
        long dataLength = header.getLong(24);
        if (count < 0 || count > MAX_ENTRIES || dataStart != HEADER_BYTES + (long) count * ENTRY_BYTES ||
                dataLength < 0 || dataStart + dataLength != size || generation != generationOf(file)) {
            throw new IOException("Invalid cache header");
        }
        CRC32C crc = new CRC32C();
        crc.update(mapped.slice(0, 32));
        crc.update(mapped.slice(HEADER_BYTES, (int) (dataStart - HEADER_BYTES)));
        if ((int) crc.getValue() != header.getInt(32)) throw new IOException("Invalid cache index checksum");

        ByteBuffer data = mapped.slice((int) dataStart, (int) dataLength);
        Map<CacheKey, Entry> entries = new HashMap<>(Math.max(16, count * 4 / 3 + 1));
        for (int i = 0; i < count; i++) {
            int at = HEADER_BYTES + i * ENTRY_BYTES;
            CacheKey key = new CacheKey(header.getLong(at), header.getLong(at + 8));
            long offset = header.getLong(at + 16);
            int length = header.getInt(at + 24);
            if (offset < 0 || length < 0 || offset + length > dataLength) throw new IOException("Invalid cache entry");
            entries.put(key, new Entry(key, (int) offset, length, header.getInt(at + 28), header.getInt(at + 32), header.getInt(at + 36)));
        }
        return new Snapshot(generation, file, data, entries, size);
    }

    /** Writes all pending blobs plus still-used old blobs into a new generation. Returns null if nothing was pending. */
    public FlushResult flush() throws IOException {
        synchronized (flushLock) {
            if (pending.isEmpty()) return null;
            long start = System.nanoTime();
            Snapshot old = snapshot();
            int generation = old.generation + 1;
            Map<CacheKey, Pending> fresh = new HashMap<>(pending);

            List<Out> outs = new ArrayList<>(old.entries.size() + fresh.size());
            for (var pair : fresh.entrySet()) {
                Pending value = pair.getValue();
                outs.add(new Out(pair.getKey(), null, value, value.data.length, crc(ByteBuffer.wrap(value.data)), generation, value.cost));
            }
            int dropped = 0;
            for (Entry entry : old.entries.values()) {
                if (fresh.containsKey(entry.key)) continue;
                int lastUsed = entry.used ? generation : entry.lastUsed;
                if (entry.bad || generation - lastUsed > MAX_AGE) {
                    dropped++;
                    continue;
                }
                outs.add(new Out(entry.key, entry, null, entry.length, entry.crc, lastUsed, entry.cost));
            }
            outs.sort(Comparator.comparingInt(Out::lastUsed).reversed());
            long total = 0;
            int kept = 0;
            while (kept < outs.size() && total + outs.get(kept).length <= maxBytes) total += outs.get(kept++).length;
            dropped += outs.size() - kept;
            outs = new ArrayList<>(outs.subList(0, kept));
            if (outs.isEmpty()) {
                discardPending(fresh);
                return new FlushResult(0, 0, dropped, 0, 0);
            }

            Files.createDirectories(dir);
            Path target = dir.resolve(name + "-" + generation + ".bin");
            Path staged = dir.resolve(name + "-" + generation + ".tmp");
            long dataStart = HEADER_BYTES + (long) outs.size() * ENTRY_BYTES;
            ByteBuffer index = ByteBuffer.allocate((int) dataStart);
            index.putInt(MAGIC).putInt(VERSION).putInt(generation).putInt(outs.size()).putLong(dataStart).putLong(total);
            index.putInt(0).putInt(0).putLong(0L);
            long offset = 0;
            for (Out out : outs) {
                index.putLong(out.key.hi()).putLong(out.key.lo()).putLong(offset).putInt(out.length)
                        .putInt(out.crc).putInt(out.lastUsed).putInt(out.cost);
                offset += out.length;
            }
            CRC32C indexCrc = new CRC32C();
            indexCrc.update(index.array(), 0, 32);
            indexCrc.update(index.array(), HEADER_BYTES, (int) dataStart - HEADER_BYTES);
            index.putInt(32, (int) indexCrc.getValue());
            index.rewind();

            try {
                try (FileChannel channel = FileChannel.open(staged, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                    writeFully(channel, index);
                    for (Out out : outs) {
                        writeFully(channel, out.fresh != null ? ByteBuffer.wrap(out.fresh.data) : old.data.slice(out.old.offset, out.old.length));
                    }
                }
                try {
                    Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException error) {
                    Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(staged);
            }

            Snapshot written = read(target);
            for (Out out : outs) {
                Entry entry = written.entries.get(out.key);
                if (entry != null && (out.fresh != null || out.old.used)) entry.used = true;
            }
            snapshot = written;
            discardPending(fresh);
            if (old.file != null) {
                try {
                    Files.deleteIfExists(old.file);
                } catch (IOException | RuntimeException ignored) {
                    // Still mapped; removed on the next start.
                }
            }
            int newEntries = 0;
            for (Out out : outs) if (out.fresh != null) newEntries++;
            return new FlushResult(outs.size(), newEntries, dropped, written.fileBytes, (System.nanoTime() - start) / 1_000_000L);
        }
    }

    public void discardPending() {
        discardPending(new HashMap<>(pending));
    }

    private void discardPending(Map<CacheKey, Pending> written) {
        for (var pair : written.entrySet()) {
            if (pending.remove(pair.getKey(), pair.getValue())) pendingBytes.addAndGet(-pair.getValue().data.length);
        }
    }

    private static void writeFully(FileChannel channel, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) channel.write(buffer);
    }

    static int crc(ByteBuffer buffer) {
        CRC32C crc = new CRC32C();
        crc.update(buffer.duplicate());
        return (int) crc.getValue();
    }
}
