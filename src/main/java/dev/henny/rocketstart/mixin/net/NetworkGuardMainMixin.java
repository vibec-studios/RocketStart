package dev.henny.rocketstart.mixin.net;

import dev.henny.rocketstart.net.NetworkGuard;
import net.minecraft.client.main.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Main.class)
abstract class NetworkGuardMainMixin {
    @Inject(method = "main", at = @At("HEAD"))
    private static void rocketstart$installNetworkGuard(String[] args, CallbackInfo ci) {
        NetworkGuard.install();
    }
}
