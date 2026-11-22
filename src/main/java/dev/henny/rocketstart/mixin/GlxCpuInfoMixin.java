package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.henny.rocketstart.CpuInfoPrefetch;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

// GLX._getCpuInfo exists up to 26.2; the target is optional so later versions simply skip this mixin.
@Pseudo
@Mixin(targets = "com.mojang.blaze3d.platform.GLX")
abstract class GlxCpuInfoMixin {
    @WrapMethod(method = "_getCpuInfo", require = 0)
    private static String rocketstart$prefetchedCpuInfo(Operation<String> original) {
        return CpuInfoPrefetch.get(original::call);
    }
}
