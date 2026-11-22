package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.NativeImage;
//? if >=26.1 {
import com.mojang.blaze3d.platform.Transparency;
//?}
import dev.henny.rocketstart.atlas.AtlasCache;
import net.minecraft.client.renderer.texture.MipmapStrategy;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SpriteContents.class)
abstract class SpriteContentsMipCacheMixin {
    //? if >=26.1 {
    @WrapOperation(method = "increaseMipLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/texture/MipmapGenerator;generateMipLevels(Lnet/minecraft/resources/Identifier;[Lcom/mojang/blaze3d/platform/NativeImage;ILnet/minecraft/client/renderer/texture/MipmapStrategy;FLcom/mojang/blaze3d/platform/Transparency;)[Lcom/mojang/blaze3d/platform/NativeImage;"))
    private NativeImage[] rocketstart$cachedMipLevels(Identifier name, NativeImage[] images, int mipLevel, MipmapStrategy strategy,
            float alphaCutoffBias, Transparency transparency, Operation<NativeImage[]> original) {
        int flags = transparency == null ? -2 : (transparency.hasTransparent() ? 1 : 0) | (transparency.hasTranslucent() ? 2 : 0);
        return AtlasCache.generateMipLevels(name, images, mipLevel, strategy, alphaCutoffBias, flags,
                () -> original.call(name, images, mipLevel, strategy, alphaCutoffBias, transparency));
    }
    //?} else {
    /*@WrapOperation(method = "increaseMipLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/texture/MipmapGenerator;generateMipLevels(Lnet/minecraft/resources/Identifier;[Lcom/mojang/blaze3d/platform/NativeImage;ILnet/minecraft/client/renderer/texture/MipmapStrategy;F)[Lcom/mojang/blaze3d/platform/NativeImage;"))
    private NativeImage[] rocketstart$cachedMipLevels(Identifier name, NativeImage[] images, int mipLevel, MipmapStrategy strategy,
            float alphaCutoffBias, Operation<NativeImage[]> original) {
        return AtlasCache.generateMipLevels(name, images, mipLevel, strategy, alphaCutoffBias, -1,
                () -> original.call(name, images, mipLevel, strategy, alphaCutoffBias));
    }
    *///?}
}
