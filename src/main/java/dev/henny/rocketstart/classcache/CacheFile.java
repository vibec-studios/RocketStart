package dev.henny.rocketstart.classcache;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Single-file cache: fixed header, data region with the class bytes, meta region with key, fingerprints, index
 * and the recorded load order. The file is memory-mapped; the index is parsed into a read-only map.
 */
final class CacheFile {
    static final int MAGIC = 0x52534B48;
    static final int VERSION = 1;
    static final int HEADER_SIZE = 128;
    static final long MAX_DATA_BYTES = 1L << 30;
    private static final int MAX_ENTRIES = 1_000_000;
    private static final int MAX_META_BYTES = 256 * 1024 * 1024;

    record Fingerprint(String path, long size, long modified, long hash) {}

    static final class Meta {
        long generation;
        byte[] keyDigest = new byte[32];
        List<String> keyLines = List.of();
        int sessionTag;
        long avgTransformedNanos;
        long avgUnchangedNanos;
        List<Fingerprint> fingerprints = List.of();
        List<String> order = List.of();
    }

    final Path path;
    final Meta meta;
    final Map<String, CacheEntry> entries;
    final long dataBytes;
    private final ByteBuffer data;

    private CacheFile(Path path, Meta meta, Map<String, CacheEntry> entries, long dataBytes, ByteBuffer data) {
        this.path = path;
        this.meta = meta;
        this.entries = entries;
        this.dataBytes = dataBytes;
        this.data = data;
    }

    /** The key digest of a cache file from its header alone, or null if the header is unreadable. */
    static byte[] peekKey(Path path) {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer head = ByteBuffer.allocate(HEADER_SIZE);
            while (head.hasRemaining() && channel.read(head) >= 0) {
                // read the whole header
            }
            if (head.hasRemaining()) return null;
            head.flip();
            if (head.getInt() != MAGIC || head.getInt() != VERSION) return null;
            head.getLong();
            byte[] key = new byte[32];
            head.get(key);
            return key;
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    static CacheFile open(Path path) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            long size = channel.size();
            if (size < HEADER_SIZE || size > MAX_DATA_BYTES + MAX_META_BYTES) throw new IOException("Invalid cache size");
            ByteBuffer mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0, size);
            byte[] header = new byte[HEADER_SIZE];
            mapped.get(0, header, 0, HEADER_SIZE);
            ByteBuffer head = ByteBuffer.wrap(header);
            if (head.getInt() != MAGIC || head.getInt() != VERSION) throw new IOException("Unknown cache format");
            Meta meta = new Meta();
            meta.generation = head.getLong();
            head.get(meta.keyDigest);
            meta.sessionTag = head.getInt();
            meta.avgTransformedNanos = head.getLong();
            meta.avgUnchangedNanos = head.getLong();
            long dataOffset = head.getLong();
            long dataLength = head.getLong();
            long metaOffset = head.getLong();
            int metaLength = head.getInt();
            int metaCrc = head.getInt();
            int headerEnd = head.position();
            if (head.getInt() != Hashing.crc32c(header, 0, headerEnd)) throw new IOException("Corrupt cache header");
            if (dataOffset != HEADER_SIZE || dataLength < 0 || dataLength > MAX_DATA_BYTES
                    || metaOffset != dataOffset + dataLength || metaLength < 0 || metaLength > MAX_META_BYTES
                    || metaOffset + metaLength != size) {
                throw new IOException("Corrupt cache layout");
            }
            byte[] metaBytes = new byte[metaLength];
            mapped.get((int) metaOffset, metaBytes, 0, metaLength);
            if (Hashing.crc32c(metaBytes, 0, metaLength) != metaCrc) throw new IOException("Corrupt cache index");
            ByteBuffer dataRegion = mapped.slice((int) dataOffset, (int) dataLength);
            return parse(path, meta, metaBytes, dataLength, dataRegion);
        }
    }

    private static CacheFile parse(Path path, Meta meta, byte[] metaBytes, long dataLength, ByteBuffer dataRegion)
            throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(metaBytes))) {
            int keyCount = count(in.readInt());
            List<String> keyLines = new ArrayList<>(keyCount);
            for (int i = 0; i < keyCount; i++) keyLines.add(in.readUTF());
            meta.keyLines = List.copyOf(keyLines);
            int fingerprintCount = count(in.readInt());
            List<Fingerprint> fingerprints = new ArrayList<>(fingerprintCount);
            for (int i = 0; i < fingerprintCount; i++) {
                fingerprints.add(new Fingerprint(in.readUTF(), in.readLong(), in.readLong(), in.readLong()));
            }
            meta.fingerprints = List.copyOf(fingerprints);
            int entryCount = count(in.readInt());
            // Filled before the file object is published; read-only afterwards.
            Map<String, CacheEntry> entries = new HashMap<>(Math.max(16, entryCount * 4 / 3 + 1));
            CacheFile file = new CacheFile(path, meta, entries, dataLength, dataRegion);
            for (int i = 0; i < entryCount; i++) {
                String name = in.readUTF();
                byte kind = in.readByte();
                if (kind < CacheEntry.UNCHANGED || kind > CacheEntry.GENERATED) throw new IOException("Invalid entry kind");
                int rawLength = in.readInt();
                long rawHash = in.readLong();
                long mixinHash = in.readLong();
                int session = in.readInt();
                int group = in.readInt();
                String owner = in.readUTF();
                long offset = in.readLong();
                int length = in.readInt();
                int crc = in.readInt();
                if (offset < 0 || length < 0 || offset + length > dataLength) throw new IOException("Entry outside data");
                entries.put(name, CacheEntry.loaded(name, kind, rawLength, rawHash, mixinHash, session, group, owner,
                        offset, length, crc, file));
            }
            int orderCount = count(in.readInt());
            List<String> order = new ArrayList<>(orderCount);
            for (int i = 0; i < orderCount; i++) order.add(in.readUTF());
            meta.order = List.copyOf(order);
            if (in.read() != -1) throw new IOException("Trailing cache index data");
            return file;
        }
    }

    private static int count(int value) throws IOException {
        if (value < 0 || value > MAX_ENTRIES) throw new IOException("Invalid count");
        return value;
    }

    /** Copy of the stored bytes, or null if the region fails its checksum. Lock-free. */
    byte[] read(CacheEntry entry) {
        if (entry.dataOffset + entry.dataLength > dataBytes) return null;
        byte[] out = new byte[entry.dataLength];
        data.get((int) entry.dataOffset, out, 0, out.length);
        return Hashing.crc32c(out, 0, out.length) == entry.dataCrc ? out : null;
    }

    /** Writes all entries, or fails without a usable file if any data is missing; returns the entry count. */
    static int write(Path target, Meta meta, Collection<CacheEntry> entries) throws IOException {
        List<CacheEntry> written = new ArrayList<>(entries.size());
        long[] offsets = new long[entries.size()];
        long dataLength = 0;
        try (FileChannel channel = FileChannel.open(target, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            channel.position(HEADER_SIZE);
            OutputStream out = new BufferedOutputStream(Channels.newOutputStream(channel), 1 << 16);
            for (CacheEntry entry : entries) {
                byte[] bytes = null;
                if (entry.hasData()) {
                    bytes = entry.data();
                    // Skipping single entries could separate coupled classes, so the whole write fails instead.
                    if (bytes == null) throw new IOException("Missing data for " + entry.name);
                    if (dataLength + bytes.length > MAX_DATA_BYTES) throw new IOException("Cache too large");
                }
                offsets[written.size()] = dataLength;
                written.add(entry);
                if (bytes != null) {
                    out.write(bytes);
                    dataLength += bytes.length;
                }
            }

            ByteArrayOutputStream metaBuffer = new ByteArrayOutputStream(1 << 20);
            try (DataOutputStream m = new DataOutputStream(metaBuffer)) {
                m.writeInt(meta.keyLines.size());
                for (String line : meta.keyLines) m.writeUTF(line);
                m.writeInt(meta.fingerprints.size());
                for (Fingerprint fingerprint : meta.fingerprints) {
                    m.writeUTF(fingerprint.path());
                    m.writeLong(fingerprint.size());
                    m.writeLong(fingerprint.modified());
                    m.writeLong(fingerprint.hash());
                }
                m.writeInt(written.size());
                for (int i = 0; i < written.size(); i++) {
                    CacheEntry entry = written.get(i);
                    m.writeUTF(entry.name);
                    m.writeByte(entry.kind);
                    m.writeInt(entry.rawLength);
                    m.writeLong(entry.rawHash);
                    m.writeLong(entry.mixinHash);
                    m.writeInt(entry.session);
                    m.writeInt(entry.group);
                    m.writeUTF(entry.owner);
                    m.writeLong(entry.hasData() ? offsets[i] : 0);
                    m.writeInt(entry.hasData() ? entry.dataLength : 0);
                    m.writeInt(entry.hasData() ? entry.dataCrc : 0);
                }
                m.writeInt(meta.order.size());
                for (String name : meta.order) m.writeUTF(name);
            }
            byte[] metaBytes = metaBuffer.toByteArray();
            out.write(metaBytes);
            out.flush();

            ByteBuffer head = ByteBuffer.allocate(HEADER_SIZE);
            head.putInt(MAGIC).putInt(VERSION).putLong(meta.generation).put(meta.keyDigest, 0, 32)
                    .putInt(meta.sessionTag).putLong(meta.avgTransformedNanos).putLong(meta.avgUnchangedNanos)
                    .putLong(HEADER_SIZE).putLong(dataLength).putLong(HEADER_SIZE + dataLength)
                    .putInt(metaBytes.length).putInt(Hashing.crc32c(metaBytes, 0, metaBytes.length));
            head.putInt(Hashing.crc32c(head.array(), 0, head.position()));
            head.position(0);
            channel.write(head, 0);
            channel.force(false);
        }
        return written.size();
    }
}
