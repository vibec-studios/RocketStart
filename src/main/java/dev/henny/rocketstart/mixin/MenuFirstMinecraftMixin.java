package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.reload.MenuFirst;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MenuFirstMinecraftMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void rocketstart$pumpBackgroundReload(boolean advanceGameTime, CallbackInfo ci) {
        MenuFirst.pump((Minecraft) (Object) this);
    }

    // Mod-class block caches are built in the background after the entrypoints; the integrated server must not start
    // calling the same mod shape code while that thread still runs.
    @Inject(method = "doWorldLoad", at = @At("HEAD"), require = 0)
    private void rocketstart$blockCachesBeforeWorld(CallbackInfo ci) {
        dev.henny.rocketstart.blockstate.LateBlockCaches.awaitModCaches("Einzelspielerwelt");
    }

    // The wait loop keeps the vanilla level loading screen up while the server starts in parallel.
    @WrapOperation(method = "doWorldLoad", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/server/IntegratedServer;isReady()Z"))
    private boolean rocketstart$waitForModels(IntegratedServer server, Operation<Boolean> original) {
        return MenuFirst.worldLoadMayContinue((Minecraft) (Object) this, original.call(server));
    }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void rocketstart$modelsBeforeLevel(ClientLevel level, CallbackInfo ci) {
        dev.henny.rocketstart.blockstate.LateBlockCaches.awaitModCaches("Welt betreten");
        MenuFirst.beforeLevel((Minecraft) (Object) this);
    }

    @WrapMethod(method = "selfTest")
    private void rocketstart$selfTestAfterModels(Operation<Void> original) {
        if (!MenuFirst.deferUntilReady((Minecraft) (Object) this, "Selbsttest", false, original::call)) original.call();
    }

    @Inject(method = "stop", at = @At("HEAD"))
    private void rocketstart$stop(CallbackInfo ci) {
        MenuFirst.onStop();
    }
}
