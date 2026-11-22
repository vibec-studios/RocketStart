package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.BootstrapShapes;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = {"net.minecraft.world.level.block.SupportType$2", "net.minecraft.world.level.block.SupportType$3"})
abstract class SupportTypeMixin {
    // A mod can replace this comparison entirely. That implementation can run on its own.
    @WrapOperation(method = "isSupporting", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/phys/shapes/Shapes;joinIsNotEmpty(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Z"),
            require = 0)
    private boolean rocketstart$reuseShapeCheck(VoxelShape face, VoxelShape required, BooleanOp op, Operation<Boolean> original) {
        if (op != BooleanOp.ONLY_SECOND) return original.call(face, required, op);
        Boolean previous = BootstrapShapes.cachedOnlySecond(face, required);
        if (previous != null) return previous;

        boolean result = original.call(face, required, op);
        BootstrapShapes.rememberOnlySecond(face, required, result);
        return result;
    }
}
