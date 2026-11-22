package dev.henny.rocketstart.mixin.net;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.henny.rocketstart.net.BackgroundCalls;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** Euphoria Patcher checks Modrinth for updates during preLaunch; the result only feeds a later update hint. */
@Pseudo
@Mixin(targets = "com.euphoriapatches.euphoria_patcher.util.UpdateChecker", remap = false)
abstract class EuphoriaUpdateCheckMixin {
    @WrapMethod(method = "checkForUpdates", require = 0, remap = false)
    private static void rocketstart$checkLater(Operation<Void> original) {
        if (!BackgroundCalls.defer("Euphoria Patcher Update-Prüfung", original::call)) original.call();
    }
}
