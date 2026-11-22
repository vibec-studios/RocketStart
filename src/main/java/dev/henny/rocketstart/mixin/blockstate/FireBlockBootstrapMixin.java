package dev.henny.rocketstart.mixin.blockstate;

import dev.henny.rocketstart.blockstate.BlockCacheWarmup;
import net.minecraft.world.level.block.FireBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FireBlock.class)
abstract class FireBlockBootstrapMixin {
    // FireBlock.bootStrap() is what initializes Blocks; once it returns, Blocks.<clinit> has completed.
    @Inject(method = "bootStrap", at = @At("RETURN"), require = 0)
    private static void rocketstart$computeBlockCaches(CallbackInfo ci) {
        BlockCacheWarmup.flush("FireBlock.bootStrap");
    }
}
