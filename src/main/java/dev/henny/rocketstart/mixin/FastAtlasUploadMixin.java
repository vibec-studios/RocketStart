package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.henny.rocketstart.atlas.FastAtlasUpload;
import java.nio.ByteBuffer;
import java.util.List;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
//? if >=26.3 {
import com.mojang.renderpearl.api.textures.GpuTexture;
//?} else {
/*import com.mojang.blaze3d.textures.GpuTexture;
*///?}

@Mixin(TextureAtlas.class)
abstract class FastAtlasUploadMixin {
    @Unique
    private static final FastAtlasUpload.SpriteAccess ROCKETSTART$ACCESS = new FastAtlasUpload.SpriteAccess() {
        @Override
        public int padding(TextureAtlasSprite sprite) {
            return ((AtlasSpriteAccessor) sprite).rocketstart$padding();
        }

        @Override
        public boolean animated(TextureAtlasSprite sprite) {
            return ((AtlasSpriteAccessor) sprite).rocketstart$isAnimated();
        }

        @Override
        public NativeImage[] mipLevels(SpriteContents contents) {
            return ((SpriteContentsAccessor) contents).rocketstart$byMipLevel();
        }
    };

    @Shadow private List<TextureAtlasSprite> sprites;
    @Shadow @Final private Identifier location;
    @Shadow private int width;
    @Shadow private int height;
    @Shadow private int maxMipLevel;

    @Shadow
    private void uploadAnimationFrames() {
        throw new AssertionError();
    }

    @WrapMethod(method = "uploadInitialContents")
    private void rocketstart$uploadDirectly(Operation<Void> original) {
        rocketstart$upload(original);
        String dump = System.getProperty("rocketstart.debugAtlasDump");
        if (dump != null) {
            // Debug aid: compare the uploaded atlas with -Drocketstart.fastAtlasUpload=false.
            try {
                ((TextureAtlas) (Object) this).dumpContents(location, java.nio.file.Path.of(dump));
            } catch (java.io.IOException | RuntimeException error) {
                org.slf4j.LoggerFactory.getLogger("RocketStart").warn("[RocketStart] Atlas-Dump fehlgeschlagen", error);
            }
        }
    }

    @Unique
    private void rocketstart$upload(Operation<Void> original) {
        List<TextureAtlasSprite> all = sprites;
        GpuTexture target = ((AbstractTexture) (Object) this).getTexture();
        List<TextureAtlasSprite> rest = FastAtlasUpload.upload(String.valueOf(location), all, width, height, maxMipLevel,
                ROCKETSTART$ACCESS, (level, pixels, y, rowWidth, rows) -> rocketstart$write(target, level, pixels, y, rowWidth, rows));
        if (rest == null) {
            original.call();
            return;
        }
        if (FastAtlasUpload.onlyAnimated(rest, ROCKETSTART$ACCESS)) {
            // Vanilla cannot run with zero static sprites (empty uniform buffer); its last step is this call.
            uploadAnimationFrames();
            return;
        }
        // Vanilla blits the remaining static sprites and draws the animation frames.
        sprites = rest;
        long start = System.nanoTime();
        try {
            original.call();
        } finally {
            sprites = all;
            FastAtlasUpload.recordVanilla(System.nanoTime() - start);
        }
    }

    @Unique
    private static void rocketstart$write(GpuTexture target, int level, ByteBuffer pixels, int y, int rowWidth, int rows) {
        //? if >=26.2 {
        RenderSystem.getDevice().createCommandEncoder().writeToTexture(target, pixels, level, 0, 0, y, rowWidth, rows);
        //?} else {
        /*RenderSystem.getDevice().createCommandEncoder().writeToTexture(target, pixels, NativeImage.Format.RGBA, level, 0, 0, y, rowWidth, rows);
        *///?}
    }
}
