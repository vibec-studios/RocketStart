package dev.henny.rocketstart.mixin.net;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.net.XaeroNetwork;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "xaero.lib.client.XaeroLibClient", remap = false)
abstract class XaeroLibClientMixin {
    @WrapOperation(method = "load", at = @At(value = "INVOKE", target = "Lxaero/lib/patreon/Patreon;checkPatreon()V", remap = false),
            require = 0, remap = false)
    private void rocketstart$checkPatreonLater(Operation<Void> original) {
        if (!XaeroNetwork.deferPatreon(original::call)) original.call();
    }
}
