package dev.henny.rocketstart.mixin;

import dev.henny.rocketstart.RocketStart;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void rocketstart$markClientInitialized(CallbackInfo ci) {
        dev.henny.rocketstart.blockstate.LateBlockCaches.close("Minecraft.<init>");
        RocketStart.mark("Client initialisiert");
    }

    @Inject(method = "runTick", at = @At("TAIL"))
    private void rocketstart$markMenu(boolean advanceGameTime, CallbackInfo ci) {
        Minecraft minecraft = (Minecraft) (Object) this;
        //? if >=26.2 {
        boolean titleReady = minecraft.gui.screen() instanceof TitleScreen && minecraft.gui.overlay() == null;
        //?} else {
        /*boolean titleReady = minecraft.screen instanceof TitleScreen && minecraft.getOverlay() == null;
        *///?}
        RocketStart.menuFrame(minecraft, titleReady);
        dev.henny.rocketstart.probe.JoinProbe.frame(minecraft);
    }
}
