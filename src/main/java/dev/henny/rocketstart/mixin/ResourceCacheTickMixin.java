package dev.henny.rocketstart.mixin;

import dev.henny.rocketstart.atlas.ResourceCaches;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class ResourceCacheTickMixin {
    @Inject(method = "runTick", at = @At("TAIL"))
    private void rocketstart$writeResourceCaches(boolean advanceGameTime, CallbackInfo ci) {
        ResourceCaches.tick();
    }
}
