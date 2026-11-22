package dev.henny.rocketstart.classcache;

/**
 * One cached class. Recorded entries carry their bytes in memory, loaded entries point into the mapped cache file.
 */
final class CacheEntry {
    /** Mixin returned the input unchanged; nothing but the fingerprint is stored. */
    static final byte UNCHANGED = 0;
    /** Mixin changed the class; the transformed bytes are stored. */
    static final byte TRANSFORMED = 1;
    /** Class without a class file that Mixin generated (mixin inner classes). */
    static final byte GENERATED = 2;

    final String name;
    final byte kind;
    final int rawLength;
    final long rawHash;
    final long mixinHash;
    final int session;
    final int group;
    final String owner;
    final long dataOffset;
    final int dataLength;
    final int dataCrc;
    final byte[] bytes;
    final CacheFile source;

    private CacheEntry(String name, byte kind, int rawLength, long rawHash, long mixinHash, int session, int group,
            String owner, long dataOffset, int dataLength, int dataCrc, byte[] bytes, CacheFile source) {
        this.name = name;
        this.kind = kind;
        this.rawLength = rawLength;
        this.rawHash = rawHash;
        this.mixinHash = mixinHash;
        this.session = session;
        this.group = group;
        this.owner = owner;
        this.dataOffset = dataOffset;
        this.dataLength = dataLength;
        this.dataCrc = dataCrc;
        this.bytes = bytes;
        this.source = source;
    }

    static CacheEntry recorded(String name, byte kind, int rawLength, long rawHash, long mixinHash, int session,
            String owner, byte[] bytes) {
        int length = bytes == null ? 0 : bytes.length;
        int crc = bytes == null ? 0 : Hashing.crc32c(bytes, 0, length);
        return new CacheEntry(name, kind, rawLength, rawHash, mixinHash, session, 0, owner, 0, length, crc, bytes, null);
    }

    static CacheEntry loaded(String name, byte kind, int rawLength, long rawHash, long mixinHash, int session, int group,
            String owner, long dataOffset, int dataLength, int dataCrc, CacheFile source) {
        return new CacheEntry(name, kind, rawLength, rawHash, mixinHash, session, group, owner, dataOffset, dataLength,
                dataCrc, null, source);
    }

    CacheEntry withGroup(int newGroup) {
        return new CacheEntry(name, kind, rawLength, rawHash, mixinHash, session, newGroup, owner, dataOffset, dataLength,
                dataCrc, bytes, source);
    }

    boolean hasData() {
        return kind != UNCHANGED;
    }

    /** Stored class bytes, or null if they are missing or corrupt. */
    byte[] data() {
        if (kind == UNCHANGED) return null;
        if (bytes != null) return bytes;
        return source == null ? null : source.read(this);
    }

    /** The name whose Mixin configuration decides about this entry. */
    String mixinSubject() {
        return owner.isEmpty() ? name : owner;
    }
}
