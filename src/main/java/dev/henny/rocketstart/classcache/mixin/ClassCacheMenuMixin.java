package dev.henny.rocketstart.classcache.mixin;

import dev.henny.rocketstart.classcache.ClassCache;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class ClassCacheMenuMixin {
    @Inject(method = "runTick", at = @At("TAIL"))
    private void rocketstart$classCacheMenu(boolean advanceGameTime, CallbackInfo ci) {
        if (!ClassCache.menuPending()) return;
        Minecraft minecraft = (Minecraft) (Object) this;
        //? if >=26.2 {
        boolean titleReady = minecraft.gui.screen() instanceof TitleScreen && minecraft.gui.overlay() == null;
        //?} else {
        /*boolean titleReady = minecraft.screen instanceof TitleScreen && minecraft.getOverlay() == null;
        *///?}
        if (titleReady) ClassCache.onMainMenu();
    }
}
