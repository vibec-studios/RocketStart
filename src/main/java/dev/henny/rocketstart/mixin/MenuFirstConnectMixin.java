package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.henny.rocketstart.reload.MenuFirst;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(ConnectScreen.class)
abstract class MenuFirstConnectMixin {
    @WrapMethod(method = "startConnecting")
    private static void rocketstart$connectAfterModels(Screen parent, Minecraft minecraft, ServerAddress address,
            ServerData data, boolean quickPlay, TransferState transferState, Operation<Void> original) {
        Runnable connect = () -> original.call(parent, minecraft, address, data, quickPlay, transferState);
        if (!MenuFirst.deferUntilReady(minecraft, "Serververbindung", true, connect)) connect.run();
    }
}
