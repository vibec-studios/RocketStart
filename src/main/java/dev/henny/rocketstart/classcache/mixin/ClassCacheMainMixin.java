package dev.henny.rocketstart.classcache.mixin;

import dev.henny.rocketstart.classcache.ClassCache;
import net.minecraft.client.main.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Main.class)
abstract class ClassCacheMainMixin {
    @Inject(method = "main", at = @At("HEAD"))
    private static void rocketstart$startPrefetch(String[] args, CallbackInfo ci) {
        ClassCache.onClientMain();
    }
}
