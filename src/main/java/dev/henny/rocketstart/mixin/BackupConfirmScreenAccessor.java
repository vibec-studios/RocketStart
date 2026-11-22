package dev.henny.rocketstart.mixin;

import net.minecraft.client.gui.screens.BackupConfirmScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets the diagnostic probe answer the backup prompt of a world it opens itself. */
@Mixin(BackupConfirmScreen.class)
public interface BackupConfirmScreenAccessor {
    @Accessor("onProceed")
    BackupConfirmScreen.Listener rocketstart$onProceed();
}
