package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.henny.rocketstart.reload.MenuFirst;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleReloadInstance;
import net.minecraft.util.Unit;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(SimpleReloadInstance.class)
abstract class MenuFirstReloadInstanceMixin {
    // "of" receives the list after Fabric API has added and sorted the mod reloaders in "create".
    @WrapMethod(method = "of")
    private static ReloadInstance rocketstart$splitFirstReload(ResourceManager resourceManager,
            List<PreparableReloadListener> listeners, Executor backgroundExecutor, Executor mainExecutor,
            CompletableFuture<Unit> waitFor, Operation<ReloadInstance> original) {
        if (!MenuFirst.consumeArmed()) {
            return original.call(resourceManager, listeners, backgroundExecutor, mainExecutor, waitFor);
        }
        return MenuFirst.split(listeners, mainExecutor, waitFor, (parts, executor, gate) ->
                original.call(resourceManager, parts, backgroundExecutor, executor, gate));
    }
}
