package dev.henny.rocketstart.mixin;

import dev.henny.rocketstart.reload.MenuFirst;
import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ModelManager.class)
abstract class MenuFirstModelGuardMixin {
    //? if >=26.1 {
    @Inject(method = {"getItemModel", "getItemProperties", "getBlockStateModelSet", "getBlockModelSet"}, at = @At("HEAD"))
    //?} else {
    /*@Inject(method = {"getItemModel", "getItemProperties", "getBlockModelShaper", "getMissingBlockStateModel"}, at = @At("HEAD"))
    *///?}
    private void rocketstart$guardModels(CallbackInfoReturnable<?> cir) {
        MenuFirst.onModelAccess();
    }
}
