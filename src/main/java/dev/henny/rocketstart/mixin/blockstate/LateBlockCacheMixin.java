package dev.henny.rocketstart.mixin.blockstate;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.blockstate.LateBlockCaches;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link LateBlockCaches}: builds the shape cache of late-registered blocks on worker threads. */
@Mixin(BlockBehaviour.BlockStateBase.class)
abstract class LateBlockCacheMixin {
    @WrapOperation(method = "initCache", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Block;hasDynamicShape()Z"), require = 0)
    private boolean rocketstart$deferCache(Block block, Operation<Boolean> original) {
        boolean dynamic = original.call(block);
        if (!dynamic && LateBlockCaches.defer((BlockState) (Object) this)) return true;
        return dynamic;
    }

    @Inject(method = "initCache", at = @At("TAIL"))
    private void rocketstart$commitCache(CallbackInfo ci) {
        LateBlockCaches.commit((BlockState) (Object) this);
    }
}
