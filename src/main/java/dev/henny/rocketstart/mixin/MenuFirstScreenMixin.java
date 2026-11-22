package dev.henny.rocketstart.mixin;

import dev.henny.rocketstart.reload.MenuFirst;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=26.2 {
import net.minecraft.client.gui.Gui;
//?}

//? if >=26.2 {
@Mixin(Gui.class)
//?} else {
/*@Mixin(Minecraft.class)
*///?}
abstract class MenuFirstScreenMixin {
    @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
    private void rocketstart$screenAfterModels(Screen screen, CallbackInfo ci) {
        if (MenuFirst.gateScreen(Minecraft.getInstance(), screen)) ci.cancel();
    }
}
