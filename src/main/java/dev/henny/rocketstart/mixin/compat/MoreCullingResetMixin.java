package dev.henny.rocketstart.mixin.compat;

import dev.henny.rocketstart.compat.ParallelStates;
import java.util.function.Consumer;
import net.minecraft.core.IdMapper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** See {@link ParallelStates}. */
@Pseudo
@Mixin(targets = "ca.fxco.moreculling.utils.CacheUtils", remap = false)
abstract class MoreCullingResetMixin {
    @Redirect(method = "resetAllCache", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/core/IdMapper;forEach(Ljava/util/function/Consumer;)V", remap = true))
    private static void rocketstart$parallel(IdMapper<?> states, Consumer<?> action) {
        ParallelStates.forEach(states, action);
    }

}
