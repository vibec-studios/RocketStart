package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.datafixers.DSL;
import dev.henny.rocketstart.BootstrapShapes;
import dev.henny.rocketstart.RocketStart;
import dev.henny.rocketstart.countdown.Countdown;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import joptsimple.OptionException;
import joptsimple.OptionParser;
import joptsimple.OptionSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.main.GameConfig;
import net.minecraft.client.main.Main;
import net.minecraft.util.MemoryReserve;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Main.class)
abstract class ClientMainMixin {
    @Inject(method = "main", at = @At("HEAD"))
    private static void rocketstart$markMain(String[] args, CallbackInfo ci) {
        RocketStart.mark("Client-Start");
        dev.henny.rocketstart.blockstate.ShapeArchive.loadAsync();
        Countdown.begin(args);
    }

    // Standby point: bootstrap done, session arguments not read yet, no window and no render thread.
    @Inject(method = "main", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/Bootstrap;validate()V", shift = At.Shift.AFTER))
    private static void rocketstart$countdown(String[] args, CallbackInfo ci, @Local OptionParser parser,
            @Local LocalRef<OptionSet> options) {
        OptionSet started = Countdown.awaitStart(arguments -> {
            try {
                return parser.parse(arguments.toArray(String[]::new));
            } catch (OptionException invalid) {
                // Option names only; messages can quote values.
                throw new Countdown.Rejection("invalid_args", String.join(",", invalid.options()));
            }
        });
        if (started != null) options.set(started);
    }

    @WrapOperation(method = "main", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/datafix/DataFixers;optimize(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;"))
    private static CompletableFuture<?> rocketstart$deferWarmup(Set<DSL.TypeReference> types, Operation<CompletableFuture<?>> original) {
        if (!RocketStart.enabled() || types.isEmpty()) return original.call(types);
        RocketStart.deferDataFixer(() -> original.call(types).join());
        return CompletableFuture.completedFuture(null);
    }

    @WrapOperation(method = "main", at = @At(value = "INVOKE", target = "Lnet/minecraft/CrashReport;preload()V"))
    private static void rocketstart$skipTestCrashReport(Operation<Void> original) {
        if (RocketStart.fastBootstrap()) {
            // Keep the emergency memory reserve for real crashes.
            MemoryReserve.allocate();
        } else {
            original.call();
        }
    }

    @WrapOperation(method = "main", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/Bootstrap;bootStrap()V"))
    private static void rocketstart$bootstrap(Operation<Void> original) {
        RocketStart.mark("Vanilla-Bootstrap gestartet");
        dev.henny.rocketstart.GlxCpuInfo.prefetch();
        if (RocketStart.fastBootstrap()) {
            BootstrapShapes.run(() -> original.call());
        } else {
            original.call();
        }
        RocketStart.mark("Vanilla-Bootstrap fertig");
        dev.henny.rocketstart.blockstate.LateBlockCaches.open();
    }

    @WrapOperation(method = "main", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/ClientShutdownWatchdog;startShutdownWatchdog(Ljava/lang/String;ZLnet/minecraft/client/Minecraft;Lnet/minecraft/client/main/GameConfig;J)V"),
            require = 0)
    private static void rocketstart$allowAotCacheWrite(String phase, boolean forceExit, Minecraft minecraft,
            GameConfig config, long mainThreadId, Operation<Void> original) {
        if ("post-main".equals(phase)) {
            RocketStart.postMainShutdownWatchdog(() -> original.call(phase, forceExit, minecraft, config, mainThreadId));
        } else {
            original.call(phase, forceExit, minecraft, config, mainThreadId);
        }
    }

}
