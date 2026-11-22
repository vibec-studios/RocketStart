package dev.henny.rocketstart.atlas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class CacheKeyTest {
    @Test
    void sameInputsGiveSameKey() {
        assertEquals(key("a", 1, "png"), key("a", 1, "png"));
    }

    @Test
    void everyFieldChangesTheKey() {
        CacheKey base = key("a", 1, "png");
        assertNotEquals(base, key("b", 1, "png"));
        assertNotEquals(base, key("a", 2, "png"));
        assertNotEquals(base, key("a", 1, "pnh"));
        assertNotEquals(CacheKey.builder("png").build(), CacheKey.builder("mip").build());
    }

    @Test
    void fieldBoundariesAreUnambiguous() {
        CacheKey split = CacheKey.builder("k").putString("ab").putString("c").build();
        CacheKey joined = CacheKey.builder("k").putString("a").putString("bc").build();
        assertNotEquals(split, joined);
        CacheKey asInt = CacheKey.builder("k").putInt(7).build();
        CacheKey asLong = CacheKey.builder("k").putLong(7).build();
        assertNotEquals(asInt, asLong);
    }

    @Test
    void heapDirectAndArrayBytesHashAlikeWithoutMovingTheBuffer() {
        byte[] bytes = "pixels".getBytes(StandardCharsets.UTF_8);
        ByteBuffer direct = ByteBuffer.allocateDirect(bytes.length).put(bytes).flip();
        CacheKey fromArray = CacheKey.builder("k").putBytes(bytes, 0, bytes.length).build();
        CacheKey fromDirect = CacheKey.builder("k").putBytes(direct).build();
        CacheKey fromHeap = CacheKey.builder("k").putBytes(ByteBuffer.wrap(bytes)).build();
        assertEquals(fromArray, fromDirect);
        assertEquals(fromArray, fromHeap);
        assertEquals(0, direct.position());
    }

    @Test
    void murmur3MatchesGuavaForEveryTailLength() {
        java.util.Random random = new java.util.Random(11);
        for (int length = 0; length < 80; length++) {
            byte[] bytes = new byte[length];
            random.nextBytes(bytes);
            ByteBuffer expected = ByteBuffer.wrap(com.google.common.hash.Hashing.murmur3_128().hashBytes(bytes).asBytes())
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            ByteBuffer direct = ByteBuffer.allocateDirect(length + 3).position(3);
            direct.put(bytes).position(3);
            CacheKey actual = CacheKey.murmur3(direct);
            assertEquals(new CacheKey(expected.getLong(), expected.getLong()), actual, "length " + length);
            assertEquals(actual, CacheKey.murmur3(ByteBuffer.wrap(bytes)));
        }
    }

    @Test
    void environmentCoversModsAndVersionsButNotTheirOrder() {
        CacheKey env = ResourceCaches.environment(1, "3.4.1", List.of("minecraft@26.3", "sodium@0.9.2", "continuity@3.0.1"));
        assertEquals(env, ResourceCaches.environment(1, "3.4.1", List.of("continuity@3.0.1", "minecraft@26.3", "sodium@0.9.2")));
        assertNotEquals(env, ResourceCaches.environment(1, "3.4.1", List.of("minecraft@26.3", "sodium@0.9.3", "continuity@3.0.1")));
        assertNotEquals(env, ResourceCaches.environment(1, "3.4.1", List.of("minecraft@26.3", "sodium@0.9.2")));
        assertNotEquals(env, ResourceCaches.environment(2, "3.4.1", List.of("minecraft@26.3", "sodium@0.9.2", "continuity@3.0.1")));
        assertNotEquals(env, ResourceCaches.environment(1, "3.3.3", List.of("minecraft@26.3", "sodium@0.9.2", "continuity@3.0.1")));
    }

    private static CacheKey key(String name, int level, String kind) {
        return CacheKey.builder(kind).putString(name).putInt(level).build();
    }
}
