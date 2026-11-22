package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.henny.rocketstart.RocketStart;
import dev.henny.rocketstart.StartupAtlasLoader;
import dev.henny.rocketstart.reload.ContinuityAtlasGate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.atlas.SpriteResourceLoader;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(SpriteLoader.class)
abstract class SpriteLoaderMixin {
    @Shadow @Final private Identifier location;

    @WrapMethod(method = "runSpriteSuppliers")
    private static CompletableFuture<List<SpriteContents>> rocketstart$batchStartupSprites(
            SpriteResourceLoader loader, List<SpriteSource.Loader> sprites, Executor executor,
            Operation<CompletableFuture<List<SpriteContents>>> original) {
        if (!RocketStart.batchStartupAtlases() || sprites.size() < StartupAtlasLoader.MIN_SPRITES) {
            return original.call(loader, sprites, executor);
        }
        return StartupAtlasLoader.load(loader, sprites, executor);
    }

    // Executor of the first task (sprite source list). Continuity modifies the supplier of the same call.
    @ModifyArg(method = "loadAndStitch", at = @At(value = "INVOKE",
            target = "Ljava/util/concurrent/CompletableFuture;supplyAsync(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;",
            ordinal = 0), index = 1, require = 0)
    private Executor rocketstart$gateContinuitySources(Executor executor) {
        return ContinuityAtlasGate.gate(location, executor);
    }
}
