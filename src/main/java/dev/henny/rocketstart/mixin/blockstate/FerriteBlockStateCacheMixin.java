package dev.henny.rocketstart.mixin.blockstate;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.henny.rocketstart.blockstate.BlockCacheWarmup;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** FerriteCore deduplicates cache objects through plain hash maps; workers leave that to the main thread. */
@Pseudo
@Mixin(targets = "malte0811.ferritecore.impl.BlockStateCacheImpl", remap = false)
abstract class FerriteBlockStateCacheMixin {
    @WrapMethod(method = "deduplicateCachePost", require = 0, remap = false)
    private static void rocketstart$deferDeduplication(BlockBehaviour.BlockStateBase state, Operation<Void> original) {
        if (!BlockCacheWarmup.deferFerritePost()) original.call(state);
    }
}
