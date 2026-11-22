package dev.henny.rocketstart.atlas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ImageBlobsTest {
    private static ByteBuffer pixels(int width, int height, long seed) {
        byte[] bytes = new byte[width * height * 4];
        new Random(seed).nextBytes(bytes);
        return ByteBuffer.wrap(bytes);
    }

    @Test
    void mipRoundTripWithChangedBase() {
        ByteBuffer base = pixels(16, 16, 2);
        ImageBlobs.Level[] higher = {
                new ImageBlobs.Level(8, 8, pixels(8, 8, 3)),
                new ImageBlobs.Level(4, 4, pixels(4, 4, 4)),
        };
        ImageBlobs.Mips mips = ImageBlobs.decodeMips(ByteBuffer.wrap(ImageBlobs.encodeMips(16, 16, base, higher)));
        assertEquals(3, mips.levels());
        assertEquals(base, mips.level0().pixels());
        assertEquals(higher[1].pixels(), mips.higher()[1].pixels());
        assertEquals(4, mips.higher()[1].width());
    }

    @Test
    void mipWithoutBaseChangeStoresOnlyHigherLevels() {
        byte[] blob = ImageBlobs.encodeMips(16, 16, null, new ImageBlobs.Level[0]);
        assertEquals(12, blob.length);
        ImageBlobs.Mips mips = ImageBlobs.decodeMips(ByteBuffer.wrap(blob));
        assertNull(mips.level0());
        assertEquals(1, mips.levels());
    }

    @Test
    void malformedBlobsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> ImageBlobs.encodeMips(4, 4, pixels(4, 3, 5), new ImageBlobs.Level[0]));
        assertThrows(IllegalArgumentException.class, () -> ImageBlobs.encodeMips(0, 4, ByteBuffer.allocate(0), new ImageBlobs.Level[0]));

        byte[] mips = ImageBlobs.encodeMips(8, 8, pixels(8, 8, 6), new ImageBlobs.Level[]{new ImageBlobs.Level(4, 4, pixels(4, 4, 7))});
        assertThrows(IllegalArgumentException.class, () -> ImageBlobs.decodeMips(ByteBuffer.wrap(mips, 0, mips.length - 4)));
        byte[] trailing = java.util.Arrays.copyOf(mips, mips.length + 1);
        assertThrows(IllegalArgumentException.class, () -> ImageBlobs.decodeMips(ByteBuffer.wrap(trailing)));
        byte[] badVersion = mips.clone();
        badVersion[0] = 9;
        assertThrows(IllegalArgumentException.class, () -> ImageBlobs.decodeMips(ByteBuffer.wrap(badVersion)));
    }
}
