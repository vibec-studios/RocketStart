package dev.henny.rocketstart.mixin.blockstate;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.henny.rocketstart.blockstate.ShapeArchive;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** See {@link ShapeArchive}: answers the four expensive calls of the cache constructor from the archive. */
@Mixin(targets = "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase$Cache")
abstract class ShapeArchiveCacheMixin {
    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Block;getCollisionShape(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;"),
            require = 0)
    private VoxelShape rocketstart$blockCollision(Block block, BlockState state, BlockGetter level, BlockPos pos,
            CollisionContext context, Operation<VoxelShape> original) {
        return ShapeArchive.blockCollision(block, state, () -> original.call(block, state, level, pos, context));
    }

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/SupportType;isSupporting(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z"),
            require = 0)
    private boolean rocketstart$supporting(SupportType type, BlockState state, BlockGetter level, BlockPos pos,
            Direction direction, Operation<Boolean> original) {
        return ShapeArchive.supporting(type, state, direction, () -> original.call(type, state, level, pos, direction));
    }

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;getCollisionShape(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/shapes/VoxelShape;"),
            require = 0)
    private VoxelShape rocketstart$stateCollision(BlockState state, BlockGetter level, BlockPos pos, Operation<VoxelShape> original) {
        return ShapeArchive.stateCollision(state, () -> original.call(state, level, pos));
    }

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Block;isShapeFullBlock(Lnet/minecraft/world/phys/shapes/VoxelShape;)Z"),
            require = 0)
    private boolean rocketstart$fullBlock(VoxelShape shape, Operation<Boolean> original) {
        return ShapeArchive.fullBlock(shape, () -> original.call(shape));
    }
}
