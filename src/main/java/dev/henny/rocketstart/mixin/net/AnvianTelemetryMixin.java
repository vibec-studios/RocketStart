package dev.henny.rocketstart.mixin.net;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.henny.rocketstart.net.BackgroundCalls;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** Anvian's Lib sends a telemetry ping from the mod entrypoint; nothing waits for its answer. */
@Pseudo
@Mixin(targets = "net.anvian.anvianslib.telemetry.TelemetrySender", remap = false)
abstract class AnvianTelemetryMixin {
    @WrapMethod(method = "send", require = 0, remap = false)
    private static void rocketstart$sendLater(String a, String b, String c, String d, boolean e, Operation<Void> original) {
        if (!BackgroundCalls.defer("Anvian's Lib Telemetrie", () -> original.call(a, b, c, d, e))) original.call(a, b, c, d, e);
    }
}
