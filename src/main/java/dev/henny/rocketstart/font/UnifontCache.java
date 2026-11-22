package dev.henny.rocketstart.font;

import dev.henny.rocketstart.atlas.BlobStore;
import dev.henny.rocketstart.atlas.CacheKey;
import dev.henny.rocketstart.atlas.ResourceCaches;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.client.gui.font.providers.UnihexProvider;

/**
 * Caches the parsed glyph table of unihex font providers (unifont_all_no_pua, unifont_pua, unifont_jp_patch ...).
 * The key covers the exact source bytes (whichever pack supplied them), the provider's file id and size overrides,
 * the codec version and the environment fingerprint.
 */
public final class UnifontCache {
    private static final boolean PROPERTY = ResourceCaches.property("fontCache");
    private static final int MAX_SOURCE_BYTES = 64 << 20;
    private static final LongAdder hits = new LongAdder();
    private static final LongAdder misses = new LongAdder();
    private static final LongAdder savedMicros = new LongAdder();
    private static final LongAdder errors = new LongAdder();
    private static volatile boolean disabled;

    @FunctionalInterface
    public interface Parser {
        UnihexProvider parse(InputStream stream) throws IOException;
    }

    private UnifontCache() {}

    public static boolean enabled() {
        return PROPERTY && !disabled && ResourceCaches.available();
    }

    public static UnihexProvider load(Object hexFile, Object sizeOverrides, InputStream stream, Parser original) throws IOException {
        if (!enabled()) return original.parse(stream);
        byte[] bytes = stream.readNBytes(MAX_SOURCE_BYTES + 1);
        if (bytes.length > MAX_SOURCE_BYTES) return original.parse(new SequenceInputStream(new ByteArrayInputStream(bytes), stream));

        CacheKey key;
        BlobStore store;
        UnihexCodec codec;
        long start = System.nanoTime();
        try {
            codec = UnihexCodec.get();
            store = ResourceCaches.fontStore();
            key = key(ResourceCaches.environment(), String.valueOf(hexFile), String.valueOf(sizeOverrides), bytes);
            BlobStore.Blob blob = store.get(key);
            if (blob != null) {
                try {
                    UnihexProvider cached = codec.decode(blob.data());
                    hits.increment();
                    savedMicros.add(Math.max(0L, blob.costMicros() - (System.nanoTime() - start) / 1_000L));
                    return cached;
                } catch (IllegalArgumentException | java.nio.BufferUnderflowException invalid) {
                    errors.increment();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError | InternalError error) {
            fail(error);
            return original.parse(new ByteArrayInputStream(bytes));
        }

        long parseStart = System.nanoTime();
        UnihexProvider parsed = original.parse(new ByteArrayInputStream(bytes));
        int costMicros = (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - parseStart) / 1_000L);
        misses.increment();
        try {
            if (parsed != null) store.put(key, codec.encode(parsed), costMicros);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError | InternalError error) {
            fail(error);
        }
        return parsed;
    }

    static CacheKey key(CacheKey environment, String hexFile, String sizeOverrides, byte[] source) {
        return CacheKey.builder("unihex").putKey(environment).putInt(UnihexCodec.VERSION).putString(hexFile)
                .putString(sizeOverrides).putBytes(source, 0, source.length).build();
    }

    private static void fail(Throwable error) {
        disabled = true;
        errors.increment();
        ResourceCaches.warnDisabled("Unifont-Cache", error);
    }

    public static long hits() {
        return hits.sum();
    }

    public static long misses() {
        return misses.sum();
    }

    public static long savedMillis() {
        return savedMicros.sum() / 1_000L;
    }

    public static long errors() {
        return errors.sum();
    }
}
