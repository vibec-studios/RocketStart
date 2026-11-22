package dev.henny.rocketstart.mixin.net;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.net.XaeroNetwork;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "xaero.map.WorldMap", remap = false)
abstract class XaeroWorldMapMixin {
    @WrapOperation(method = "loadLater", at = @At(value = "INVOKE", target = "Lxaero/map/misc/Internet;checkModVersion()V", remap = false),
            require = 0, remap = false)
    private void rocketstart$checkVersionLater(Operation<Void> original) {
        if (!XaeroNetwork.deferWorldMapVersionCheck(this, original::call)) original.call();
    }
}
