package dev.henny.rocketstart.classcache;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;

final class Hashing {
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private Hashing() {}

    /** 64-bit content hash: two independent hardware-accelerated CRCs. */
    static long bytes(byte[] data) {
        return bytes(data, 0, data.length);
    }

    static long bytes(byte[] data, int offset, int length) {
        CRC32C c = new CRC32C();
        c.update(data, offset, length);
        CRC32 d = new CRC32();
        d.update(data, offset, length);
        return (c.getValue() << 32) | d.getValue();
    }

    static int crc32c(byte[] data, int offset, int length) {
        CRC32C c = new CRC32C();
        c.update(data, offset, length);
        return (int) c.getValue();
    }

    static long fnv(String text) {
        long hash = FNV_OFFSET;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            hash = (hash ^ (ch & 0xff)) * FNV_PRIME;
            hash = (hash ^ (ch >>> 8)) * FNV_PRIME;
        }
        return hash;
    }

    /** Order-sensitive hash of a list of strings; never returns 0 so 0 can mean "no mixins". */
    static long strings(List<String> parts) {
        long hash = FNV_OFFSET;
        for (String part : parts) {
            hash = (hash ^ fnv(part)) * FNV_PRIME;
            hash = (hash ^ part.length()) * FNV_PRIME;
        }
        return hash == 0 ? 1 : hash;
    }

    static byte[] sha256(List<String> lines) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String line : lines) {
                digest.update(line.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    static boolean contains(byte[] haystack, byte[] needle) {
        int last = haystack.length - needle.length;
        byte first = needle[0];
        outer:
        for (int i = 0; i <= last; i++) {
            if (haystack[i] != first) continue;
            for (int j = 1; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }
}
