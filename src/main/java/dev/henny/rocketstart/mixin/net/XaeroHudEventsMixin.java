package dev.henny.rocketstart.mixin.net;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.net.XaeroNetwork;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Pseudo
@Mixin(targets = "xaero.common.events.ClientEvents", remap = false)
abstract class XaeroHudEventsMixin {
    // Screen rendering clears the flag when no notification is queued; keep it until the deferred result is registered.
    @WrapOperation(method = "handleDrawScreenEventPost", at = @At(value = "INVOKE",
            target = "Lxaero/common/HudMod;setOutdated(Z)V", remap = false), require = 0, remap = false)
    private void rocketstart$keepOutdatedFlag(@Coerce Object mod, boolean outdated, Operation<Void> original) {
        if (outdated || !XaeroNetwork.holdOutdatedReset()) original.call(mod, outdated);
    }
}
