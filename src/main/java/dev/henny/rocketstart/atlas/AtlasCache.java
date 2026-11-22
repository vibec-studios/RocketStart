package dev.henny.rocketstart.atlas;

import com.mojang.blaze3d.platform.NativeImage;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

/**
 * Persistent cache for mipmap generation of atlas sprites ({@code MipmapGenerator.generateMipLevels}: solidify /
 * dark-cutout fill of level 0 plus all higher levels). It is a pure function of the base pixels and the mip
 * parameters, so the key is exactly that plus the environment fingerprint (mod list, Minecraft, LWJGL, format).
 * Listing, PNG decoding, metadata, SpriteContents, stitching, upload and every mod hook on them run unchanged.
 */
public final class AtlasCache {
    private static final boolean PROPERTY = ResourceCaches.property("atlasCache");

    private static final LongAdder mipHits = new LongAdder();
    private static final LongAdder mipMisses = new LongAdder();
    private static final LongAdder savedMicros = new LongAdder();
    private static final LongAdder restoreNanos = new LongAdder();
    private static final LongAdder errors = new LongAdder();

    private AtlasCache() {}

    private static volatile boolean disabled;

    public static boolean enabled() {
        return PROPERTY && !disabled && ResourceCaches.available();
    }

    private static void fail(Throwable error) {
        disabled = true;
        errors.increment();
        ResourceCaches.warnDisabled("Atlas-Cache", error);
    }

    /**
     * Replaces {@code MipmapGenerator.generateMipLevels}. {@code transparency} encodes the Transparency argument of
     * 26.x (bit 0 transparent, bit 1 translucent) or -1 where the method has none.
     */
    public static NativeImage[] generateMipLevels(Identifier name, NativeImage[] images, int mipLevel, Object strategy,
            float alphaCutoffBias, int transparency, Supplier<NativeImage[]> original) {
        if (!enabled() || images.length != 1 || images[0] == null || mipLevel < 0 || mipLevel >= ImageBlobs.MAX_LEVELS) {
            return original.get();
        }
        NativeImage base = images[0];
        if (base.format() != NativeImage.Format.RGBA || !ImageBlobs.validSize(base.getWidth(), base.getHeight())) return original.get();
        CacheKey key;
        CacheKey before;
        BlobStore store;
        long lookupStart = System.nanoTime();
        try {
            store = ResourceCaches.atlasStore();
            before = CacheKey.murmur3(pixels(base));
            key = CacheKey.builder("mip").putKey(ResourceCaches.environment()).putString(String.valueOf(name))
                    .putInt(base.getWidth()).putInt(base.getHeight()).putInt(mipLevel).putString(String.valueOf(strategy))
                    .putInt(Float.floatToIntBits(alphaCutoffBias)).putInt(transparency).putKey(before).build();
            NativeImage[] cached = restoreMips(store, key, images, mipLevel, lookupStart);
            if (cached != null) return cached;
        } catch (RuntimeException | LinkageError | InternalError error) {
            fail(error);
            return original.get();
        }

        long start = System.nanoTime();
        NativeImage[] result = original.get();
        int costMicros = (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - start) / 1_000L);
        mipMisses.increment();
        try {
            byte[] blob = encodeMips(base, before, result, mipLevel);
            if (blob != null) store.put(key, blob, costMicros);
        } catch (RuntimeException | LinkageError | InternalError error) {
            fail(error);
        }
        return result;
    }

    private static NativeImage[] restoreMips(BlobStore store, CacheKey key, NativeImage[] images, int mipLevel, long start) {
        BlobStore.Blob blob = store.get(key);
        if (blob == null) return null;
        NativeImage base = images[0];
        ImageBlobs.Mips mips;
        try {
            mips = ImageBlobs.decodeMips(blob.data());
            if (mips.width() != base.getWidth() || mips.height() != base.getHeight() || mips.levels() != mipLevel + 1) {
                throw new IllegalArgumentException("Mip blob does not match sprite");
            }
        } catch (IllegalArgumentException invalid) {
            errors.increment();
            return null;
        }
        if (mips.level0() != null) pixels(base).put(mips.level0().pixels().duplicate());
        NativeImage[] result;
        if (mips.levels() == 1) {
            result = images;
        } else {
            result = new NativeImage[mips.levels()];
            result[0] = base;
            for (int i = 1; i < result.length; i++) result[i] = restore(mips.higher()[i - 1]);
        }
        mipHits.increment();
        account(start, blob.costMicros());
        return result;
    }

    private static byte[] encodeMips(NativeImage base, CacheKey before, NativeImage[] result, int mipLevel) {
        if (result == null || result.length != mipLevel + 1 || result[0] != base) return null;
        ImageBlobs.Level[] higher = new ImageBlobs.Level[result.length - 1];
        for (int i = 1; i < result.length; i++) {
            NativeImage level = result[i];
            if (level == null || level.format() != NativeImage.Format.RGBA || !ImageBlobs.validSize(level.getWidth(), level.getHeight())) return null;
            higher[i - 1] = new ImageBlobs.Level(level.getWidth(), level.getHeight(), pixels(level));
        }
        ByteBuffer level0 = pixels(base);
        boolean changed = !CacheKey.murmur3(level0).equals(before);
        return ImageBlobs.encodeMips(base.getWidth(), base.getHeight(), changed ? level0 : null, higher);
    }

    private static NativeImage restore(ImageBlobs.Level level) {
        NativeImage image = new NativeImage(level.width(), level.height(), false);
        pixels(image).put(level.pixels().duplicate());
        return image;
    }

    static ByteBuffer pixels(NativeImage image) {
        return MemoryUtil.memByteBuffer(image.getPointer(), (int) ImageBlobs.pixelBytes(image.getWidth(), image.getHeight()));
    }

    private static void account(long startNanos, int costMicros) {
        long spent = System.nanoTime() - startNanos;
        restoreNanos.add(spent);
        savedMicros.add(Math.max(0L, costMicros - spent / 1_000L));
    }

    public static long mipHits() {
        return mipHits.sum();
    }

    public static long mipMisses() {
        return mipMisses.sum();
    }

    public static long savedMillis() {
        return savedMicros.sum() / 1_000L;
    }

    public static long restoreMillis() {
        return restoreNanos.sum() / 1_000_000L;
    }

    public static long errors() {
        return errors.sum();
    }
}
