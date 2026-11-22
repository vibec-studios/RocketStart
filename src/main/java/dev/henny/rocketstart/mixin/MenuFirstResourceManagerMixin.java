package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.henny.rocketstart.reload.MenuFirst;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.util.Unit;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(ReloadableResourceManager.class)
abstract class MenuFirstResourceManagerMixin {
    @Shadow @Final private PackType type;

    @WrapMethod(method = "createReload")
    private ReloadInstance rocketstart$menuFirst(Executor backgroundExecutor, Executor mainExecutor,
            CompletableFuture<Unit> waitFor, List<PackResources> packs, Operation<ReloadInstance> original) {
        return MenuFirst.createReload(type == PackType.CLIENT_RESOURCES,
                () -> original.call(backgroundExecutor, mainExecutor, waitFor, packs));
    }
}
