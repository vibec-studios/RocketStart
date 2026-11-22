package dev.henny.rocketstart.mixin.net;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.net.XaeroNetwork;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "xaero.map.events.ClientEvents", remap = false)
abstract class XaeroMapEventsMixin {
    // Screen rendering clears the flag when no notification is queued; keep it until the deferred result is registered.
    @WrapOperation(method = "handleDrawScreen", at = @At(value = "FIELD", target = "Lxaero/map/WorldMap;isOutdated:Z",
            opcode = Opcodes.PUTSTATIC, remap = false), require = 0, remap = false)
    private void rocketstart$keepOutdatedFlag(boolean outdated, Operation<Void> original) {
        if (outdated || !XaeroNetwork.holdOutdatedReset()) original.call(outdated);
    }
}
