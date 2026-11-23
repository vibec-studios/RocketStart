package dev.henny.rocketstart.atlas;

import com.mojang.blaze3d.platform.NativeImage;
import dev.henny.rocketstart.RocketStart;
import dev.henny.rocketstart.blockstate.InitCacheMixinAudit;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Initial atlas upload without one scratch texture and one blit draw per sprite and mip level.
 *
 * <p>Vanilla ({@code TextureAtlas.uploadInitialContents}) uploads every static sprite into its own small texture and
 * draws it into the atlas with {@code ANIMATE_SPRITE_BLIT}: a quad of {@code (size + 2 * padding) >> level} pixels at
 * {@code (x >> level, y >> level)}, sampled with NEAREST and clamp-to-edge from texture coordinates that extend
 * {@code padding / size} beyond the sprite. For sizes, paddings and positions divisible by {@code 1 << level} this
 * writes exactly the sprite texels in the interior and the clamped edge texels in the padding border. This class
 * builds the same texels on the CPU, whole rows of the atlas at a time, and writes them with one texture write per
 * band. Sprites it cannot reproduce exactly (other sprite classes, overridden uploads, unexpected sizes) are left to
 * vanilla, which runs afterwards on the remaining sprites. Sprite regions never overlap, so the order is irrelevant.
 */
public final class FastAtlasUpload {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final boolean SWITCH = ResourceCaches.property("fastAtlasUpload");
    private static final long BAND_BYTES = 16L << 20;
    private static final int AHEAD = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() / 2));
    /** Mojang and intermediary (1.21.11) names of the methods whose behaviour this class reproduces. */
    static final Set<String> METHODS = Set.of("uploadInitialContents", "method_76314", "uploadFirstFrame",
            "method_45809", "method_4584", "uploadSpriteUbo", "method_76320");

    /** Writes {@code rows} full rows of RGBA pixels at row {@code y} of mip level {@code level}. */
    @FunctionalInterface
    public interface Writer {
        void write(int level, ByteBuffer pixels, int y, int width, int rows);
    }

    /** Reads the private sprite state the blit uses. */
    public interface SpriteAccess {
        int padding(TextureAtlasSprite sprite);

        boolean animated(TextureAtlasSprite sprite);

        NativeImage[] mipLevels(SpriteContents contents);
    }

    private static final List<String> BLIT_SHADERS = List.of("shaders/core/animate_sprite_blit.fsh",
            "shaders/core/animate_sprite.vsh", "shaders/include/animation_sprite.glsl");
    private static final Set<String> shaderOverrides = Collections.synchronizedSet(new TreeSet<>());
    private static final Map<Class<?>, Boolean> CONTENT_CLASSES = new ConcurrentHashMap<>();
    private static volatile Boolean auditPassed;
    private static volatile String status = SWITCH ? "noch nicht benutzt" : "aus (-Drocketstart.fastAtlasUpload=false)";
    private static volatile boolean failed;
    private static final Set<String> foreignMixins = Collections.synchronizedSet(new TreeSet<>());
    private static int atlases;
    private static long fastSprites;
    private static long vanillaSprites;
    private static long animatedSprites;
    private static final Map<String, Integer> skipReasons = new LinkedHashMap<>();
    private static long uploadedBytes;
    private static long nanos;
    private static long vanillaNanos;
    private static long largestAtlasNanos;
    private static String largestAtlas;

    private FastAtlasUpload() {}

    record Rect(int x, int y, int padding, int width, int height, long[] pixels) {}

    /**
     * Uploads all static sprites this class can reproduce. Returns the sprites vanilla still has to upload (same
     * order, animated ones included), or {@code null} if vanilla should handle the whole atlas.
     */
    public static List<TextureAtlasSprite> upload(String atlas, List<TextureAtlasSprite> sprites, int width, int height,
            int maxMipLevel, SpriteAccess access, Writer writer) {
        if (!enabled() || sprites.isEmpty() || maxMipLevel < 0) return null;
        if (!vanillaBlitShaders()) return null;
        if (rocketLoadPrepared()) return null;
        long start = System.nanoTime();
        List<Rect> rects = new ArrayList<>(sprites.size());
        Set<TextureAtlasSprite> fast = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<String, Integer> skipped = new LinkedHashMap<>();
        int animated = 0;
        try {
            for (TextureAtlasSprite sprite : sprites) {
                if (access.animated(sprite)) {
                    animated++;
                    continue;
                }
                Rect rect = rect(sprite, width, height, maxMipLevel, access, skipped);
                if (rect == null) continue;
                rects.add(rect);
                fast.add(sprite);
            }
        } catch (RuntimeException | LinkageError error) {
            fail(error);
            return null;
        }
        if (rects.isEmpty()) return null;

        try {
            long bytes = 0L;
            for (int level = 0; level <= maxMipLevel; level++) bytes += uploadLevel(rects, width >> level, height >> level, level, writer);
            record(atlas, rects.size(), sprites.size() - rects.size() - animated, animated, skipped, bytes, System.nanoTime() - start);
        } catch (RuntimeException | Error error) {
            // Vanilla uploads the whole atlas again and overwrites every sprite region written so far.
            fail(error);
            return null;
        }

        List<TextureAtlasSprite> rest = new ArrayList<>(sprites.size() - rects.size());
        for (TextureAtlasSprite sprite : sprites) {
            if (!fast.contains(sprite)) rest.add(sprite);
        }
        return rest;
    }

    /**
     * True if the direct upload is usable for the next atlas (queried by RocketLoad, which then skips its own
     * multi-frame pre-upload of scratch textures).
     */
    public static boolean available() {
        return enabled() && vanillaBlitShaders();
    }

    /** True if vanilla has no static sprite left to blit. */
    public static boolean onlyAnimated(List<TextureAtlasSprite> sprites, SpriteAccess access) {
        for (TextureAtlasSprite sprite : sprites) {
            if (!access.animated(sprite)) return false;
        }
        return true;
    }

    private static boolean enabled() {
        if (!SWITCH || failed || !RocketStart.enabled()) return false;
        Boolean passed = auditPassed;
        if (passed == null) {
            synchronized (FastAtlasUpload.class) {
                if (auditPassed == null) auditPassed = audit();
                passed = auditPassed;
            }
        }
        return passed;
    }

    private static final String ROCKETLOAD_ATLAS_MIXIN = "dev.henny.rocketload.mixin.TextureAtlasMixin";
    private static volatile java.lang.invoke.MethodHandle rocketLoadActive;
    /** 0 = not looked yet, 1 = no RocketLoad, 2 = RocketLoad with {@code active()}, 3 = older RocketLoad. */
    private static volatile int rocketLoad;

    /**
     * True while RocketLoad uploads this atlas from scratch textures it prepared over several frames. An older
     * RocketLoad without that query always counts as preparing.
     */
    private static boolean rocketLoadPrepared() {
        if (rocketLoad == 0) {
            int found;
            try {
                Class<?> type = Class.forName("dev.henny.rocketload.client.AtlasPreUpload", false,
                        FastAtlasUpload.class.getClassLoader());
                try {
                    rocketLoadActive = java.lang.invoke.MethodHandles.publicLookup().findStatic(type, "active",
                            java.lang.invoke.MethodType.methodType(boolean.class));
                    found = 2;
                } catch (ReflectiveOperationException old) {
                    found = 3;
                }
            } catch (ClassNotFoundException | LinkageError absent) {
                found = 1;
            }
            rocketLoad = found;
        }
        if (rocketLoad == 1) return false;
        if (rocketLoad == 3) return true;
        try {
            return (boolean) rocketLoadActive.invokeExact();
        } catch (Throwable error) {
            return true;
        }
    }

    private static boolean audit() {
        try {
            Set<String> touching = new TreeSet<>();
            touching.addAll(InitCacheMixinAudit.touching(net.minecraft.client.renderer.texture.TextureAtlas.class, METHODS));
            touching.addAll(InitCacheMixinAudit.touching(TextureAtlasSprite.class, METHODS));
            touching.addAll(InitCacheMixinAudit.touching(SpriteContents.class, METHODS));
            touching.removeIf(name -> name.startsWith("dev.henny.rocketstart."));
            // RocketLoad only swaps in scratch textures it uploaded ahead of time; while it has some, we step back.
            touching.remove(ROCKETLOAD_ATLAS_MIXIN);
            if (!touching.isEmpty()) {
                foreignMixins.addAll(touching);
                status = "aus (fremde Mixins im Atlas-Upload)";
                LOGGER.info("[RocketStart] Schneller Atlas-Upload aus, fremde Mixins ändern den Upload: {}", touching);
                return false;
            }
            status = "aktiv";
            return true;
        } catch (RuntimeException | LinkageError error) {
            status = "aus (Mixin-Prüfung fehlgeschlagen)";
            LOGGER.warn("[RocketStart] Schneller Atlas-Upload aus, Mixin-Prüfung fehlgeschlagen", error);
            return false;
        }
    }

    /** The CPU copy reproduces vanilla's blit shaders; a resource pack that replaces them gets the vanilla path. */
    private static boolean vanillaBlitShaders() {
        try {
            ResourceManager resources = Minecraft.getInstance().getResourceManager();
            for (String path : BLIT_SHADERS) {
                List<Resource> stack = resources.getResourceStack(Identifier.withDefaultNamespace(path));
                if (stack.size() != 1 || !"vanilla".equals(stack.get(0).sourcePackId())) {
                    String source = stack.isEmpty() ? "fehlt" : stack.get(stack.size() - 1).sourcePackId();
                    if (shaderOverrides.add(path + " aus " + source)) {
                        LOGGER.info("[RocketStart] Schneller Atlas-Upload aus, {} kommt aus {}", path, source);
                    }
                    return false;
                }
            }
            return true;
        } catch (RuntimeException | LinkageError error) {
            fail(error);
            return false;
        }
    }

    private static void fail(Throwable error) {
        failed = true;
        status = "aus nach Fehler: " + error;
        LOGGER.warn("[RocketStart] Schneller Atlas-Upload fehlgeschlagen, Minecraft lädt den Atlas normal", error);
    }

    /** The region vanilla's blit writes for this sprite on every level, or null if it cannot be reproduced. */
    private static Rect rect(TextureAtlasSprite sprite, int atlasWidth, int atlasHeight, int maxMipLevel, SpriteAccess access,
            Map<String, Integer> skipped) {
        String reason = null;
        Rect rect = null;
        SpriteContents contents = sprite.contents();
        if (sprite.getClass() != TextureAtlasSprite.class) {
            reason = sprite.getClass().getName();
        } else if (contents == null) {
            reason = "ohne Inhalt";
        } else if (!plainContents(contents.getClass())) {
            reason = contents.getClass().getName();
        } else {
            NativeImage[] mips = access.mipLevels(contents);
            int padding = access.padding(sprite);
            int x = sprite.getX();
            int y = sprite.getY();
            int w = contents.width();
            int h = contents.height();
            if (mips == null || mips.length <= maxMipLevel) {
                reason = "Mip-Ebenen fehlen";
            } else if (padding < 0 || w <= 0 || h <= 0 || x < 0 || y < 0) {
                reason = "Geometrie";
            } else {
                long[] pixels = new long[maxMipLevel + 1];
                for (int level = 0; level <= maxMipLevel && reason == null; level++) {
                    reason = checkLevel(mips[level], x, y, w, h, padding, level, atlasWidth, atlasHeight);
                    if (reason == null) pixels[level] = mips[level].getPointer();
                }
                if (reason == null) rect = new Rect(x, y, padding, w, h, pixels);
            }
        }
        if (reason != null) skipped.merge(reason, 1, Integer::sum);
        return rect;
    }

    private static String checkLevel(NativeImage image, int x, int y, int w, int h, int padding, int level, int atlasWidth, int atlasHeight) {
        int unit = (1 << level) - 1;
        if (((x | y | w | h | padding) & unit) != 0) return "nicht teilbar";
        if (image == null || image.format() != NativeImage.Format.RGBA) return "Format";
        if (image.getWidth() != w >> level || image.getHeight() != h >> level) return "Mip-Größe";
        int quadW = (w + 2 * padding) >> level;
        int quadH = (h + 2 * padding) >> level;
        if ((x >> level) + quadW > atlasWidth >> level || (y >> level) + quadH > atlasHeight >> level) return "außerhalb";
        if (image.getPointer() == 0L) return "geschlossen";
        return null;
    }

    /** True if the class uploads its first frame like {@link SpriteContents} (no override in a subclass). */
    static boolean plainContents(Class<?> type) {
        if (type == SpriteContents.class) return true;
        return CONTENT_CLASSES.computeIfAbsent(type, FastAtlasUpload::inheritsUpload);
    }

    private static boolean inheritsUpload(Class<?> type) {
        try {
            for (Class<?> current = type; current != null && current != SpriteContents.class; current = current.getSuperclass()) {
                for (var method : current.getDeclaredMethods()) {
                    // Name-independent: any (GpuTexture, int) method may be a remapped uploadFirstFrame override.
                    Class<?>[] parameters = method.getParameterTypes();
                    if (parameters.length == 2 && parameters[1] == int.class && parameters[0].getSimpleName().equals("GpuTexture")) return false;
                }
            }
            return true;
        } catch (RuntimeException | LinkageError error) {
            return false;
        }
    }

    private static final class Band implements Runnable {
        final int top;
        final int rows;
        final int width;
        final int level;
        final List<Rect> rects;
        final AtomicBoolean claimed = new AtomicBoolean();
        final CompletableFuture<ByteBuffer> result = new CompletableFuture<>();

        Band(int top, int rows, int width, int level, List<Rect> rects) {
            this.top = top;
            this.rows = rows;
            this.width = width;
            this.level = level;
            this.rects = rects;
        }

        @Override
        public void run() {
            if (!claimed.compareAndSet(false, true)) return;
            ByteBuffer buffer = null;
            try {
                buffer = MemoryUtil.memCalloc(rows * width * 4);
                fill(MemoryUtil.memAddress(buffer), top, rows, width, level, rects);
                result.complete(buffer);
            } catch (Throwable error) {
                if (buffer != null) MemoryUtil.memFree(buffer);
                result.completeExceptionally(error);
            }
        }

        ByteBuffer await() {
            run();
            return result.join();
        }

        void discard() {
            run();
            try {
                MemoryUtil.memFree(result.join());
            } catch (RuntimeException ignored) {
                // Failed bands own no buffer.
            }
        }
    }

    private static long uploadLevel(List<Rect> rects, int width, int height, int level, Writer writer) {
        int bandRows = (int) Math.max(1L, Math.min(height, BAND_BYTES / (4L * width)));
        int bandCount = (height + bandRows - 1) / bandRows;
        List<List<Rect>> perBand = new ArrayList<>(bandCount);
        for (int i = 0; i < bandCount; i++) perBand.add(new ArrayList<>());
        for (Rect rect : rects) {
            int top = rect.y >> level;
            int bottom = top + ((rect.height + 2 * rect.padding) >> level);
            for (int band = top / bandRows; band <= (bottom - 1) / bandRows; band++) perBand.get(band).add(rect);
        }

        ArrayDeque<Band> pending = new ArrayDeque<>();
        int next = 0;
        long bytes = 0L;
        try {
            for (int band = 0; band < bandCount; band++) {
                while (next < bandCount && next <= band + AHEAD) {
                    int top = next * bandRows;
                    Band job = new Band(top, Math.min(bandRows, height - top), width, level, perBand.get(next));
                    pending.add(job);
                    // Helpers only speed this up; the render thread fills any band nobody has started yet.
                    if (next > band) ForkJoinPool.commonPool().execute(job);
                    next++;
                }
                Band job = pending.poll();
                ByteBuffer pixels = job.await();
                try {
                    writer.write(level, pixels, job.top, width, job.rows);
                    bytes += (long) job.rows * width * 4;
                } finally {
                    MemoryUtil.memFree(pixels);
                }
            }
        } finally {
            // Workers may still read sprite pixels; wait for them before the caller can close any sprite.
            for (Band job : pending) job.discard();
        }
        return bytes;
    }

    /** Writes the blit result of every rect into rows {@code [top, top + rows)} of a zeroed band. */
    static void fill(long base, int top, int rows, int width, int level, List<Rect> rects) {
        for (Rect rect : rects) {
            int padding = rect.padding >> level;
            int spriteW = rect.width >> level;
            int spriteH = rect.height >> level;
            int x = rect.x >> level;
            int y = rect.y >> level;
            int from = Math.max(y, top);
            int to = Math.min(y + spriteH + 2 * padding, top + rows);
            long source = rect.pixels[level];
            long rowBytes = 4L * spriteW;
            for (int row = from; row < to; row++) {
                int sourceRow = Math.clamp(row - y - padding, 0, spriteH - 1);
                long src = source + sourceRow * rowBytes;
                long dst = base + ((long) (row - top) * width + x) * 4L;
                int first = MemoryUtil.memGetInt(src);
                int last = MemoryUtil.memGetInt(src + rowBytes - 4L);
                for (int i = 0; i < padding; i++) MemoryUtil.memPutInt(dst + 4L * i, first);
                MemoryUtil.memCopy(src, dst + 4L * padding, rowBytes);
                long right = dst + 4L * (padding + spriteW);
                for (int i = 0; i < padding; i++) MemoryUtil.memPutInt(right + 4L * i, last);
            }
        }
    }

    private static synchronized void record(String atlas, int fast, int vanilla, int animated, Map<String, Integer> skipped,
            long bytes, long elapsed) {
        atlases++;
        fastSprites += fast;
        vanillaSprites += vanilla;
        animatedSprites += animated;
        skipped.forEach((reason, count) -> skipReasons.merge(reason, count, Integer::sum));
        uploadedBytes += bytes;
        nanos += elapsed;
        if (elapsed > largestAtlasNanos) {
            largestAtlasNanos = elapsed;
            largestAtlas = atlas;
        }
        if (fast >= 1024) {
            LOGGER.info("[RocketStart] Atlas {}: {} Sprites direkt hochgeladen ({} MB) in {} ms, {} statische über Minecraft {}, {} animiert",
                    atlas, fast, bytes >> 20, TimeUnit.NANOSECONDS.toMillis(elapsed), vanilla, skipped, animated);
        }
    }

    /** Time vanilla spent on the sprites left to it (blits of the remaining static sprites, animation frames). */
    public static synchronized void recordVanilla(long elapsed) {
        vanillaNanos += elapsed;
    }

    public static synchronized Map<String, Object> reportSection() {
        var section = new LinkedHashMap<String, Object>();
        section.put("status", status);
        section.put("atlanten", atlases);
        section.put("spritesDirekt", fastSprites);
        section.put("spritesVanilla", vanillaSprites);
        section.put("spritesAnimiert", animatedSprites);
        if (!skipReasons.isEmpty()) section.put("vanillaGruende", new LinkedHashMap<>(skipReasons));
        section.put("hochgeladenMB", uploadedBytes >> 20);
        section.put("dauerMs", TimeUnit.NANOSECONDS.toMillis(nanos));
        section.put("vanillaRestMs", TimeUnit.NANOSECONDS.toMillis(vanillaNanos));
        if (largestAtlas != null) {
            section.put("groessterAtlas", largestAtlas);
            section.put("groessterAtlasMs", TimeUnit.NANOSECONDS.toMillis(largestAtlasNanos));
        }
        synchronized (foreignMixins) {
            if (!foreignMixins.isEmpty()) section.put("fremdeMixins", List.copyOf(foreignMixins));
        }
        synchronized (shaderOverrides) {
            if (!shaderOverrides.isEmpty()) section.put("ersetzteShader", List.copyOf(shaderOverrides));
        }
        return section;
    }
}
