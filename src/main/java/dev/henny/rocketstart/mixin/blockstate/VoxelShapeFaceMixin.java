package dev.henny.rocketstart.mixin.blockstate;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.blockstate.ParallelInit;
import java.lang.invoke.VarHandle;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(VoxelShape.class)
abstract class VoxelShapeFaceMixin {
    // getFaceShape publishes the new face through a plain array. Workers fence before that store so other
    // threads never see a partly constructed shape (mods may strip the final modifiers that would guarantee it).
    @WrapOperation(method = "getFaceShape", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/phys/shapes/VoxelShape;calculateFace(Lnet/minecraft/core/Direction;)Lnet/minecraft/world/phys/shapes/VoxelShape;"),
            require = 0)
    private VoxelShape rocketstart$publishSafely(VoxelShape shape, Direction direction, Operation<VoxelShape> original) {
        VoxelShape face = original.call(shape, direction);
        if (ParallelInit.onWorker()) VarHandle.releaseFence();
        return face;
    }
}
