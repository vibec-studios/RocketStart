package dev.henny.rocketstart.atlas;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * 128-bit content key (MurmurHash3 x64 128). Every builder field is type- and length-prefixed so different inputs
 * cannot concatenate to the same byte stream; bulk data is hashed first and only its digest enters the key stream.
 */
public record CacheKey(long hi, long lo) {
    private static final long C1 = 0x87c37b91114253d5L;
    private static final long C2 = 0x4cf5ad432745937fL;

    public static Builder builder(String kind) {
        return new Builder().putString(kind);
    }

    public static final class Builder {
        private ByteBuffer out = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN);

        private Builder() {}

        private ByteBuffer room(int bytes) {
            if (out.remaining() < bytes) {
                ByteBuffer grown = ByteBuffer.allocate(Math.max(out.capacity() * 2, out.position() + bytes)).order(ByteOrder.LITTLE_ENDIAN);
                grown.put(out.flip());
                out = grown;
            }
            return out;
        }

        public Builder putString(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            room(5 + bytes.length).put((byte) 1).putInt(bytes.length).put(bytes);
            return this;
        }

        public Builder putInt(int value) {
            room(5).put((byte) 2).putInt(value);
            return this;
        }

        public Builder putLong(long value) {
            room(9).put((byte) 3).putLong(value);
            return this;
        }

        public Builder putKey(CacheKey key) {
            room(17).put((byte) 4).putLong(key.hi).putLong(key.lo);
            return this;
        }

        public Builder putBytes(byte[] bytes, int offset, int length) {
            return putBytes(ByteBuffer.wrap(bytes, offset, length));
        }

        /** Hashes the remaining bytes without moving the buffer position. */
        public Builder putBytes(ByteBuffer bytes) {
            CacheKey content = murmur3(bytes);
            room(21).put((byte) 5).putInt(bytes.remaining()).putLong(content.hi).putLong(content.lo);
            return this;
        }

        public CacheKey build() {
            return murmur3(out.duplicate().flip());
        }
    }

    /**
     * MurmurHash3 x64 128 (seed 0) of the remaining bytes, identical to Guava's {@code murmur3_128().hashBytes},
     * reading 16-byte blocks straight from the (usually native) buffer.
     */
    public static CacheKey murmur3(ByteBuffer bytes) {
        ByteBuffer in = bytes.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int start = in.position();
        int length = in.remaining();
        int blocks = start + (length & ~15);
        long h1 = 0;
        long h2 = 0;
        for (int i = start; i < blocks; i += 16) {
            long k1 = in.getLong(i);
            long k2 = in.getLong(i + 8);
            h1 ^= mixK1(k1);
            h1 = Long.rotateLeft(h1, 27) + h2;
            h1 = h1 * 5 + 0x52dce729;
            h2 ^= mixK2(k2);
            h2 = Long.rotateLeft(h2, 31) + h1;
            h2 = h2 * 5 + 0x38495ab5;
        }
        long k1 = 0;
        long k2 = 0;
        int tail = length & 15;
        for (int i = tail - 1; i >= 8; i--) k2 ^= (in.get(blocks + i) & 0xFFL) << ((i - 8) * 8);
        for (int i = Math.min(tail, 8) - 1; i >= 0; i--) k1 ^= (in.get(blocks + i) & 0xFFL) << (i * 8);
        if (tail > 8) h2 ^= mixK2(k2);
        if (tail > 0) h1 ^= mixK1(k1);
        h1 ^= length;
        h2 ^= length;
        h1 += h2;
        h2 += h1;
        h1 = fmix64(h1);
        h2 = fmix64(h2);
        h1 += h2;
        h2 += h1;
        return new CacheKey(h1, h2);
    }

    private static long mixK1(long k1) {
        return Long.rotateLeft(k1 * C1, 31) * C2;
    }

    private static long mixK2(long k2) {
        return Long.rotateLeft(k2 * C2, 33) * C1;
    }

    private static long fmix64(long k) {
        k ^= k >>> 33;
        k *= 0xff51afd7ed558ccdL;
        k ^= k >>> 33;
        k *= 0xc4ceb9fe1a85ec53L;
        k ^= k >>> 33;
        return k;
    }

    @Override
    public String toString() {
        return String.format("%016x%016x", hi, lo);
    }
}
