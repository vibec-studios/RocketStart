package dev.henny.rocketstart.mixin.blockstate;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.blockstate.BlockCacheWarmup;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Blocks.class)
abstract class BlocksInitCacheMixin {
    // 26.3 moved the state loop of Blocks.<clinit> into a lambda.
    //? if >=26.1 {
    @WrapOperation(method = {"<clinit>", "/^lambda[$]static[$][0-9]+$/"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;initCache()V"), require = 0)
    //?} else {
    /*@WrapOperation(method = "<clinit>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;initCache()V"), require = 0)
    *///?}
    private static void rocketstart$collectState(BlockState state, Operation<Void> original) {
        if (!BlockCacheWarmup.defer(state)) original.call(state);
    }
}
