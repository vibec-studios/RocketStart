package dev.henny.rocketstart.mixin.net;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.net.XaeroNetwork;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Pseudo
@Mixin(targets = "xaero.common.HudMod", remap = false)
abstract class XaeroHudModMixin {
    @WrapOperation(method = "loadLater", at = @At(value = "INVOKE",
            target = "Lxaero/common/misc/Internet;checkModVersion(Lxaero/common/IXaeroMinimap;)V", remap = false),
            require = 0, remap = false)
    private void rocketstart$checkVersionLater(@Coerce Object mod, Operation<Void> original) {
        if (!XaeroNetwork.deferMinimapVersionCheck(this, () -> original.call(mod))) original.call(mod);
    }
}
