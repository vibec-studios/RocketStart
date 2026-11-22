package dev.henny.rocketstart.atlas;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.minecraft.client.renderer.texture.MipmapGenerator;
import net.minecraft.client.renderer.texture.MipmapStrategy;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Checks that cached mip chains are bit-identical to vanilla, using real textures from the client jar. */
class AtlasCacheTest {
    private static final int MAX_TEXTURES = 600;
    private static final List<byte[]> pngs = new ArrayList<>();
    private static final List<String> names = new ArrayList<>();
    private Path dir;
    private CacheKey env;

    @BeforeAll
    static void loadTextures() throws Exception {
        try {
            new NativeImage(1, 1, false).close();
        } catch (Throwable error) {
            Assumptions.abort("LWJGL natives unavailable: " + error);
        }
        Path jar = Path.of(Identifier.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                String name = entry.getName();
                boolean block = name.startsWith("assets/minecraft/textures/block/");
                boolean item = name.startsWith("assets/minecraft/textures/item/");
                boolean entity = name.startsWith("assets/minecraft/textures/entity/");
                if (!(block || item || entity) || !name.endsWith(".png") || pngs.size() >= MAX_TEXTURES) continue;
                if (!block && pngs.size() % 4 != 0) continue;
                try (InputStream in = zip.getInputStream(entry)) {
                    pngs.add(in.readAllBytes());
                }
                names.add(name.substring("assets/minecraft/textures/".length(), name.length() - 4));
            }
        }
        Assumptions.assumeTrue(pngs.size() > 50, "client textures not on the test classpath");
    }

    @BeforeEach
    void freshCache() throws IOException {
        dir = Files.createTempDirectory(Files.createDirectories(Path.of("build", "tmp", "rocketstart-tests")), "atlas");
        env = CacheKey.builder("test-env").putLong(System.nanoTime()).build();
        ResourceCaches.useForTests(dir, env);
    }

    private static byte[] pixels(NativeImage image) {
        ByteBuffer buffer = AtlasCache.pixels(image);
        byte[] out = new byte[buffer.remaining()];
        buffer.get(out);
        return out;
    }

    private static NativeImage copy(NativeImage image) {
        NativeImage copy = new NativeImage(image.getWidth(), image.getHeight(), false);
        copy.copyFrom(image);
        return copy;
    }

    private static NativeImage[] vanillaMips(String name, NativeImage image, int level) {
        Identifier id = Identifier.withDefaultNamespace(name);
        //? if >=26.1 {
        return MipmapGenerator.generateMipLevels(id, new NativeImage[]{image}, level, MipmapStrategy.AUTO, 0.0F, image.computeTransparency());
        //?} else {
        /*return MipmapGenerator.generateMipLevels(id, new NativeImage[]{image}, level, MipmapStrategy.AUTO, 0.0F);
        *///?}
    }

    private static NativeImage[] cachedMips(String name, NativeImage image, int level) {
        Identifier id = Identifier.withDefaultNamespace(name);
        NativeImage[] input = {image};
        //? if >=26.1 {
        var transparency = image.computeTransparency();
        int flags = (transparency.hasTransparent() ? 1 : 0) | (transparency.hasTranslucent() ? 2 : 0);
        return AtlasCache.generateMipLevels(id, input, level, MipmapStrategy.AUTO, 0.0F, flags,
                () -> MipmapGenerator.generateMipLevels(id, input, level, MipmapStrategy.AUTO, 0.0F, transparency));
        //?} else {
        /*return AtlasCache.generateMipLevels(id, input, level, MipmapStrategy.AUTO, 0.0F, -1,
                () -> MipmapGenerator.generateMipLevels(id, input, level, MipmapStrategy.AUTO, 0.0F));
        *///?}
    }

    private static void assertSameLevels(NativeImage[] expected, NativeImage[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i].getWidth(), actual[i].getWidth());
            assertEquals(expected[i].getHeight(), actual[i].getHeight());
            assertArrayEquals(pixels(expected[i]), pixels(actual[i]), "mip level " + i);
        }
    }

    private static void close(NativeImage[] levels) {
        for (NativeImage level : levels) level.close();
    }

    @Test
    void mipmapsMatchVanillaFromMemoryAndDisk() throws IOException {
        long vanillaNanos = 0;
        long hitNanos = 0;
        int checked = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < pngs.size(); i++) {
                try (NativeImage source = NativeImage.read(pngs.get(i))) {
                    int level = Math.min(4, Integer.numberOfTrailingZeros(Math.min(source.getWidth(), source.getHeight())));
                    if (i % 7 == 0) level = 0;
                    NativeImage vanillaInput = copy(source);
                    long a = System.nanoTime();
                    NativeImage[] vanilla = vanillaMips(names.get(i), vanillaInput, level);
                    vanillaNanos += pass == 1 ? System.nanoTime() - a : 0;
                    NativeImage input = copy(source);
                    long b = System.nanoTime();
                    NativeImage[] cached = cachedMips(names.get(i), input, level);
                    hitNanos += pass == 1 ? System.nanoTime() - b : 0;
                    assertSame(input, cached[0]);
                    if (level == 0) assertEquals(1, cached.length);
                    else assertNotSame(vanilla[1], cached[1]);
                    assertSameLevels(vanilla, cached);
                    close(vanilla);
                    close(cached);
                    checked++;
                }
            }
            if (pass == 0) {
                ResourceCaches.atlasStore().flush();
                ResourceCaches.useForTests(dir, env);
            }
        }
        assertTrue(ResourceCaches.atlasStore().entryCount() > 0);
        System.out.printf("[atlas] mip %d sprites: vanilla %.1f ms, cache hit %.1f ms, store %d KB, %d checks%n",
                pngs.size(), vanillaNanos / 1e6, hitNanos / 1e6, ResourceCaches.atlasStore().fileBytes() / 1024, checked);
    }

    @Test
    void differentMipParametersDoNotShareEntries() {
        byte[] png = pngs.get(1);
        try (NativeImage source = NativeImage.read(png)) {
            NativeImage[] two = cachedMips("block/a", copy(source), 2);
            NativeImage[] one = cachedMips("block/a", copy(source), 1);
            NativeImage[] asItem = cachedMips("item/a", copy(source), 1);
            NativeImage[] vanillaItem = vanillaMips("item/a", copy(source), 1);
            assertEquals(3, two.length);
            assertEquals(2, one.length);
            assertSameLevels(vanillaItem, asItem);
            close(two);
            close(one);
            close(asItem);
            close(vanillaItem);
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }
}
