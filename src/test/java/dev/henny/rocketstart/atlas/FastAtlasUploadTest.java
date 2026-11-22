package dev.henny.rocketstart.atlas;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/** Compares the CPU band fill with a texel-exact model of vanilla's ANIMATE_SPRITE_BLIT draw. */
class FastAtlasUploadTest {
    @BeforeAll
    static void natives() {
        try {
            MemoryUtil.memFree(MemoryUtil.memAlloc(4));
        } catch (Throwable error) {
            Assumptions.abort("LWJGL natives unavailable: " + error);
        }
    }

    private record Sprite(int x, int y, int padding, int w, int h, int[][] levels) {}

    @Test
    void bandsMatchBlitOnEveryLevel() {
        Random random = new Random(42);
        int maxLevel = 4;
        int padding = 1 << maxLevel;
        int atlasW = 1024;
        int atlasH = 512;
        List<Sprite> sprites = new ArrayList<>();
        // Row layout like the stitcher: positions and sizes are multiples of 1 << maxLevel.
        int x = 0;
        int y = 0;
        int rowHeight = 0;
        while (true) {
            int w = 16 << random.nextInt(3);
            int h = 16 << random.nextInt(2);
            int qw = w + 2 * padding;
            int qh = h + 2 * padding;
            if (x + qw > atlasW) {
                x = 0;
                y += rowHeight + 16 * random.nextInt(2);
                rowHeight = 0;
            }
            if (y + qh > atlasH) break;
            int[][] levels = new int[maxLevel + 1][];
            for (int level = 0; level <= maxLevel; level++) {
                int[] pixels = new int[(w >> level) * (h >> level)];
                for (int i = 0; i < pixels.length; i++) pixels[i] = random.nextInt();
                levels[level] = pixels;
            }
            sprites.add(new Sprite(x, y, padding, w, h, levels));
            x += qw + 16 * random.nextInt(2);
            rowHeight = Math.max(rowHeight, qh);
        }

        List<Long> allocations = new ArrayList<>();
        try {
            List<FastAtlasUpload.Rect> rects = new ArrayList<>();
            for (Sprite sprite : sprites) {
                long[] pointers = new long[maxLevel + 1];
                for (int level = 0; level <= maxLevel; level++) {
                    int[] pixels = sprite.levels[level];
                    long address = MemoryUtil.nmemAlloc(4L * pixels.length);
                    allocations.add(address);
                    for (int i = 0; i < pixels.length; i++) MemoryUtil.memPutInt(address + 4L * i, pixels[i]);
                    pointers[level] = address;
                }
                rects.add(new FastAtlasUpload.Rect(sprite.x, sprite.y, sprite.padding, sprite.w, sprite.h, pointers));
            }

            for (int level = 0; level <= maxLevel; level++) {
                int width = atlasW >> level;
                int height = atlasH >> level;
                int[] expected = blit(sprites, width, height, level);
                // Uneven bands: rects crossing band borders must be split correctly.
                int bandRows = Math.max(1, 37 >> level);
                for (int top = 0; top < height; top += bandRows) {
                    int rows = Math.min(bandRows, height - top);
                    long band = MemoryUtil.nmemCalloc(1, 4L * rows * width);
                    try {
                        FastAtlasUpload.fill(band, top, rows, width, level, rects);
                        for (int row = 0; row < rows; row++) {
                            for (int column = 0; column < width; column++) {
                                int actual = MemoryUtil.memGetInt(band + 4L * ((long) row * width + column));
                                assertEquals(expected[(top + row) * width + column], actual,
                                        "level " + level + " at " + column + "," + (top + row));
                            }
                        }
                    } finally {
                        MemoryUtil.nmemFree(band);
                    }
                }
            }
        } finally {
            for (long address : allocations) MemoryUtil.nmemFree(address);
        }
    }

    /** Vanilla: one quad per sprite, texture coordinates extended by padding / size, NEAREST, clamp-to-edge. */
    private static int[] blit(List<Sprite> sprites, int width, int height, int level) {
        int[] atlas = new int[width * height];
        for (Sprite sprite : sprites) {
            int quadX = sprite.x >> level;
            int quadY = sprite.y >> level;
            int quadW = (sprite.w + sprite.padding * 2) >> level;
            int quadH = (sprite.h + sprite.padding * 2) >> level;
            float padU = (float) sprite.padding / sprite.w;
            float padV = (float) sprite.padding / sprite.h;
            int texW = sprite.w >> level;
            int texH = sprite.h >> level;
            for (int py = quadY; py < quadY + quadH; py++) {
                float tv = (py + 0.5F - quadY) / quadH;
                float v = tv + padV * (tv * 2.0F - 1.0F);
                int ty = Math.clamp((int) Math.floor(v * texH), 0, texH - 1);
                for (int px = quadX; px < quadX + quadW; px++) {
                    float tu = (px + 0.5F - quadX) / quadW;
                    float u = tu + padU * (tu * 2.0F - 1.0F);
                    int tx = Math.clamp((int) Math.floor(u * texW), 0, texW - 1);
                    atlas[py * width + px] = sprite.levels[level][ty * texW + tx];
                }
            }
        }
        return atlas;
    }
}
