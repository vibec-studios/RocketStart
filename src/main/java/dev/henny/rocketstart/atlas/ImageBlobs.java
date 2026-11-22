package dev.henny.rocketstart.atlas;

import java.nio.ByteBuffer;

/** Binary layout of cached mip chains (RGBA). Pure ByteBuffer code so it can be tested without native memory. */
final class ImageBlobs {
    static final int BYTES_PER_PIXEL = 4;
    static final int MAX_SIDE = 1 << 15;
    static final int MAX_LEVELS = 16;
    private static final byte MIP_VERSION = 1;
    private static final byte LEVEL0_CHANGED = 1;

    private ImageBlobs() {}

    record Level(int width, int height, ByteBuffer pixels) {}

    /** Level 0 is null when the mip generation left the base image untouched. */
    record Mips(int width, int height, Level level0, Level[] higher) {
        int levels() {
            return higher.length + 1;
        }
    }

    static long pixelBytes(int width, int height) {
        return (long) width * height * BYTES_PER_PIXEL;
    }

    static boolean validSize(int width, int height) {
        return width > 0 && height > 0 && width <= MAX_SIDE && height <= MAX_SIDE && pixelBytes(width, height) <= 1 << 30;
    }

    static byte[] encodeMips(int width, int height, ByteBuffer changedLevel0, Level[] higher) {
        if (higher.length + 1 > MAX_LEVELS) throw new IllegalArgumentException("Too many mip levels");
        long size = 12;
        if (changedLevel0 != null) size += checkedSize(width, height, changedLevel0);
        for (Level level : higher) size += 8 + checkedSize(level.width, level.height, level.pixels);
        if (size > Integer.MAX_VALUE - 16) throw new IllegalArgumentException("Mip blob too large");
        ByteBuffer out = ByteBuffer.allocate((int) size);
        out.put(MIP_VERSION).put(changedLevel0 != null ? LEVEL0_CHANGED : 0).putShort((short) (higher.length + 1));
        out.putInt(width).putInt(height);
        if (changedLevel0 != null) out.put(changedLevel0.duplicate());
        for (Level level : higher) out.putInt(level.width).putInt(level.height).put(level.pixels.duplicate());
        return out.array();
    }

    static Mips decodeMips(ByteBuffer blob) {
        ByteBuffer in = blob.duplicate();
        if (in.remaining() < 12 || in.get() != MIP_VERSION) throw new IllegalArgumentException("Invalid mip blob");
        byte flags = in.get();
        int levels = in.getShort();
        int width = in.getInt();
        int height = in.getInt();
        if ((flags & ~LEVEL0_CHANGED) != 0 || levels < 1 || levels > MAX_LEVELS || !validSize(width, height)) {
            throw new IllegalArgumentException("Invalid mip blob header");
        }
        Level level0 = (flags & LEVEL0_CHANGED) != 0 ? new Level(width, height, take(in, pixelBytes(width, height))) : null;
        Level[] higher = new Level[levels - 1];
        for (int i = 0; i < higher.length; i++) {
            if (in.remaining() < 8) throw new IllegalArgumentException("Truncated mip blob");
            int levelWidth = in.getInt();
            int levelHeight = in.getInt();
            if (!validSize(levelWidth, levelHeight)) throw new IllegalArgumentException("Invalid mip level size");
            higher[i] = new Level(levelWidth, levelHeight, take(in, pixelBytes(levelWidth, levelHeight)));
        }
        if (in.hasRemaining()) throw new IllegalArgumentException("Trailing mip data");
        return new Mips(width, height, level0, higher);
    }

    private static ByteBuffer take(ByteBuffer in, long size) {
        if (size > in.remaining()) throw new IllegalArgumentException("Truncated pixel data");
        ByteBuffer slice = in.slice(in.position(), (int) size);
        in.position(in.position() + (int) size);
        return slice;
    }

    private static int checkedSize(int width, int height, ByteBuffer pixels) {
        if (!validSize(width, height) || pixels.remaining() != pixelBytes(width, height)) {
            throw new IllegalArgumentException("Pixel buffer does not match " + width + "x" + height);
        }
        return pixels.remaining();
    }
}
