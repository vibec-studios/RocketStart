package dev.henny.rocketstart.mixin;

import dev.henny.rocketstart.Launchpad;
import dev.henny.rocketstart.RocketStart;
import java.nio.file.Path;
import net.minecraft.client.resources.IndexedAssetSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(IndexedAssetSource.class)
abstract class IndexedAssetSourceMixin {
    @Inject(method = "createIndexFs", at = @At("HEAD"), cancellable = true)
    private static void rocketstart$loadAssetIndex(Path assets, String index, CallbackInfoReturnable<Path> cir) {
        if (!RocketStart.enabled()) return;
        Path cached = Launchpad.tryLoad(assets, index);
        if (cached != null) cir.setReturnValue(cached);
    }
}
