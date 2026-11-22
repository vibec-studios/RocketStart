package dev.henny.rocketstart.mixin;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(TextureAtlasSprite.class)
public interface AtlasSpriteAccessor {
    @Accessor("padding")
    int rocketstart$padding();

    @Invoker("isAnimated")
    boolean rocketstart$isAnimated();
}
