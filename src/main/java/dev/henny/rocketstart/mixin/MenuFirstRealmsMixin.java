package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.realmsclient.dto.RealmsServer;
import dev.henny.rocketstart.reload.MenuFirst;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.realms.RealmsConnect;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(RealmsConnect.class)
abstract class MenuFirstRealmsMixin {
    @WrapMethod(method = "connect")
    private void rocketstart$connectAfterModels(RealmsServer server, ServerAddress address, Operation<Void> original) {
        Runnable connect = () -> original.call(server, address);
        if (!MenuFirst.deferUntilReady(Minecraft.getInstance(), "Realms-Verbindung", true, connect)) connect.run();
    }
}
