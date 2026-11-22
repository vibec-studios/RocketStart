package dev.henny.rocketstart.font;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.henny.rocketstart.atlas.CacheKey;
import dev.henny.rocketstart.atlas.ResourceCaches;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.client.gui.font.providers.UnihexProvider;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class UnihexCodecTest {
    private static final String NO_OVERRIDES = "[]";
    private static final String OVERRIDES = "[{\"from\":\"A\",\"to\":\"B\",\"left\":2,\"right\":5}]";

    static UnihexProvider.Definition definition(String file, String overrides) {
        var json = JsonParser.parseString("{\"hex_file\":\"" + file + "\",\"size_overrides\":" + overrides + "}");
        return UnihexProvider.Definition.CODEC.codec().parse(JsonOps.INSTANCE, json).getOrThrow();
    }

    static UnihexProvider parse(UnihexProvider.Definition definition, InputStream stream) throws IOException {
        try {
            Method loadData = UnihexProvider.Definition.class.getDeclaredMethod("loadData", InputStream.class);
            loadData.setAccessible(true);
            return (UnihexProvider) loadData.invoke(definition, stream);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof IOException io) throw io;
            throw new IllegalStateException(error.getCause());
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String hex(Random random, int digits) {
        StringBuilder out = new StringBuilder(digits);
        for (int i = 0; i < digits; i++) out.append("0123456789ABCDEF".charAt(random.nextInt(16)));
        return out.toString();
    }

    static byte[] zip(String hex) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("test.hex"));
            zip.write(hex.getBytes(StandardCharsets.US_ASCII));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    /** Glyphs of every width the format supports: 8, 16, 24 and 32 pixels. */
    static String sampleHex() {
        Random random = new Random(7);
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < 40; i++) hex.append(String.format("%04X:%s\n", 0x41 + i, hex(random, 32)));
        for (int i = 0; i < 40; i++) hex.append(String.format("%04X:%s\n", 0x4E00 + i, hex(random, 64)));
        for (int i = 0; i < 10; i++) hex.append(String.format("%05X:%s\n", 0x1F600 + i, hex(random, 96)));
        for (int i = 0; i < 10; i++) hex.append(String.format("%05X:%s\n", 0x10FF00 + i, hex(random, 128)));
        return hex.toString();
    }

    @Test
    void codecRestoresEveryGlyphExactly() throws Exception {
        UnihexProvider original = parse(definition("minecraft:font/test.zip", OVERRIDES), new ByteArrayInputStream(zip(sampleHex())));
        UnihexCodec codec = UnihexCodec.get();
        byte[] encoded = codec.encode(original);
        UnihexProvider restored = codec.decode(ByteBuffer.wrap(encoded));

        assertArrayEquals(encoded, codec.encode(restored));
        assertEquals(original.getSupportedGlyphs(), restored.getSupportedGlyphs());
        assertEquals(100, restored.getSupportedGlyphs().size());
        for (int codepoint : original.getSupportedGlyphs()) {
            assertSame(original.getGlyph(codepoint).getClass(), restored.getGlyph(codepoint).getClass());
            assertEquals(original.getGlyph(codepoint).toString().replaceAll("@[0-9a-f]+", ""),
                    restored.getGlyph(codepoint).toString().replaceAll("@[0-9a-f]+", ""));
        }
    }

    @Test
    void truncatedOrForeignBlobsAreRejected() throws Exception {
        UnihexCodec codec = UnihexCodec.get();
        byte[] encoded = codec.encode(parse(definition("minecraft:font/test.zip", NO_OVERRIDES), new ByteArrayInputStream(zip(sampleHex()))));
        assertThrows(RuntimeException.class, () -> codec.decode(ByteBuffer.wrap(encoded, 0, encoded.length - 3)));
        byte[] foreign = encoded.clone();
        foreign[0] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> codec.decode(ByteBuffer.wrap(foreign)));
    }

    @Test
    void keyCoversSourceFileAndOverrides() {
        CacheKey env = CacheKey.builder("env").build();
        byte[] source = {1, 2, 3};
        CacheKey key = UnifontCache.key(env, "minecraft:font/a.zip", "[]", source);
        assertEquals(key, UnifontCache.key(env, "minecraft:font/a.zip", "[]", source.clone()));
        assertNotEquals(key, UnifontCache.key(env, "minecraft:font/b.zip", "[]", source));
        assertNotEquals(key, UnifontCache.key(env, "minecraft:font/a.zip", "[x]", source));
        assertNotEquals(key, UnifontCache.key(env, "minecraft:font/a.zip", "[]", new byte[]{1, 2, 4}));
        assertNotEquals(key, UnifontCache.key(CacheKey.builder("env2").build(), "minecraft:font/a.zip", "[]", source));
    }

    @Test
    void cacheServesParsedProviderAcrossRestarts() throws Exception {
        Path dir = Files.createTempDirectory(Files.createDirectories(Path.of("build", "tmp", "rocketstart-tests")), "font");
        CacheKey env = CacheKey.builder("test-env").build();
        ResourceCaches.useForTests(dir, env);
        UnihexProvider.Definition definition = definition("minecraft:font/test.zip", OVERRIDES);
        byte[] zip = zip(sampleHex());
        int[] parses = new int[1];
        UnifontCache.Parser parser = stream -> {
            parses[0]++;
            return parse(definition, stream);
        };
        UnihexCodec codec = UnihexCodec.get();

        UnihexProvider first = UnifontCache.load("minecraft:font/test.zip", OVERRIDES, new ByteArrayInputStream(zip), parser);
        UnihexProvider second = UnifontCache.load("minecraft:font/test.zip", OVERRIDES, new ByteArrayInputStream(zip), parser);
        assertEquals(1, parses[0]);
        assertArrayEquals(codec.encode(first), codec.encode(second));

        ResourceCaches.fontStore().flush();
        ResourceCaches.useForTests(dir, env);
        UnihexProvider afterRestart = UnifontCache.load("minecraft:font/test.zip", OVERRIDES, new ByteArrayInputStream(zip), parser);
        assertEquals(1, parses[0]);
        assertArrayEquals(codec.encode(first), codec.encode(afterRestart));

        UnifontCache.load("minecraft:font/test.zip", NO_OVERRIDES, new ByteArrayInputStream(zip), parser);
        assertEquals(2, parses[0]);
    }

    /** Measures the real unifont when the launcher assets are available; prints numbers for the report. */
    @Test
    void realUnifontRoundTrip() throws Exception {
        Path unifont = Path.of(System.getProperty("rocketstart.unifont",
                "C:/Users/henny/AppData/Roaming/VibeLauncher/meta/assets/objects/cc/ccd5ac4767ce0a9c71d1dd62f2dc25449789b5dd"));
        Assumptions.assumeTrue(Files.isRegularFile(unifont), "unifont.zip not available");
        byte[] source = Files.readAllBytes(unifont);
        UnihexProvider.Definition definition = definition("minecraft:font/unifont.zip", NO_OVERRIDES);
        UnihexCodec codec = UnihexCodec.get();
        for (int round = 0; round < 3; round++) {
            long a = System.nanoTime();
            UnihexProvider parsed = parse(definition, new ByteArrayInputStream(source));
            long b = System.nanoTime();
            byte[] encoded = codec.encode(parsed);
            long c = System.nanoTime();
            UnihexProvider restored = codec.decode(ByteBuffer.wrap(encoded));
            long d = System.nanoTime();
            CacheKey key = UnifontCache.key(CacheKey.builder("env").build(), "minecraft:font/unifont.zip", NO_OVERRIDES, source);
            long e = System.nanoTime();
            assertEquals(parsed.getSupportedGlyphs().size(), restored.getSupportedGlyphs().size());
            if (round == 0) assertArrayEquals(encoded, codec.encode(restored));
            System.out.printf("[unifont] round %d: %d glyphs, parse %.1f ms, encode %.1f ms, restore %.1f ms, key %.2f ms, blob %d KB (%s)%n",
                    round, parsed.getSupportedGlyphs().size(), (b - a) / 1e6, (c - b) / 1e6, (d - c) / 1e6, (e - d) / 1e6,
                    encoded.length / 1024, key);
        }
    }
}
