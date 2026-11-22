package dev.henny.rocketstart.mixin;

import dev.henny.rocketstart.RocketStart;
import dev.henny.rocketstart.reload.MenuFirst;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.packs.resources.ReloadInstance;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LoadingOverlay.class)
abstract class LoadingOverlayMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private boolean fadeIn;
    @Shadow @Final private ReloadInstance reload;
    @Shadow private long fadeOutStart;
    @Shadow private float currentProgress;
    @Unique private static final boolean ROCKETSTART$PROGRESS_SNAP =
            !"false".equalsIgnoreCase(System.getProperty("rocketstart.progressSnap", "true"));
    @Unique private boolean rocketstart$transitionShortened;

    @Inject(method = "tick", at = @At("TAIL"))
    private void rocketstart$shortenStartupFade(CallbackInfo ci) {
        if (rocketstart$transitionShortened || fadeOutStart < 0) return;
        if (MenuFirst.isWaitOverlay(this)) {
            // Loading screen shown while waiting for the background reload: hand control back quickly.
            fadeOutStart -= 1_500L;
            rocketstart$transitionShortened = true;
            return;
        }
        if (!RocketStart.beforeMenu() || fadeIn) return;
        //? if >=26.2 {
        boolean titleScreen = minecraft.gui.screen() instanceof TitleScreen;
        //?} else {
        /*boolean titleScreen = minecraft.screen instanceof TitleScreen;
        *///?}
        if (!titleScreen || !reload.done().isDone() || reload.done().isCompletedExceptionally()) return;
        // Vanilla removes the overlay at the end of its two-second transition.
        fadeOutStart -= 1_750L;
        // The bar only eases towards the finished value (5 % per frame). Vanilla no longer draws it once the
        // transition is shortened; overlays that keep it visible (e.g. RRLS) wait for it to reach 100 % first.
        if (ROCKETSTART$PROGRESS_SNAP) currentProgress = 1.0F;
        rocketstart$transitionShortened = true;
    }
}
