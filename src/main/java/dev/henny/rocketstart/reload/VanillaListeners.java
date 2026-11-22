package dev.henny.rocketstart.reload;

import net.minecraft.client.PeriodicNotificationManager;
import net.minecraft.client.gui.font.FontManager;
import net.minecraft.client.gui.screens.CreateFlatWorldScreen;
import net.minecraft.client.gui.screens.PresetFlatWorldScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.particle.ParticleResources;
import net.minecraft.client.renderer.CloudRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.GpuWarnlistManager;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.DryFoliageColorReloadListener;
import net.minecraft.client.resources.FoliageColorReloadListener;
import net.minecraft.client.resources.GrassColorReloadListener;
import net.minecraft.client.resources.SplashManager;
import net.minecraft.client.resources.WaypointStyleManager;
import net.minecraft.client.resources.language.LanguageManager;
import net.minecraft.client.resources.model.EquipmentAssetManager;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.sounds.SoundManager;
//? if >=26.1 {
import net.minecraft.client.resources.model.sprite.AtlasManager;
//?} else {
/*import net.minecraft.client.resources.model.AtlasManager;
*///?}
//? if >=26.2 {
import net.minecraft.client.renderer.extract.LevelExtractor;
//?}
//? if >=26.3 {
import net.minecraft.client.resources.palette.PalettedTextureManager;
//?}
//? if <26.1 {
/*import net.minecraft.client.renderer.block.BlockRenderDispatcher;
*///?}

/**
 * Vanilla client reload listeners, from the constructor of {@code Minecraft} in 1.21.11, 26.1.2, 26.2 and 26.3.
 *
 * <p>World: block/item models and everything built from them or only used in a level. Menu: what the title
 * screen needs (language, textures, shaders and pipelines, sounds, all atlases including GUI sprites, fonts,
 * splash texts, panorama via GameRenderer) plus small listeners that verifiably do not read world listeners.
 */
public final class VanillaListeners {
    private VanillaListeners() {}

    public static MenuFirstPlan.Kind classify(Object listener) {
        if (isWorld(listener)) return MenuFirstPlan.Kind.WORLD;
        if (isMenu(listener)) return MenuFirstPlan.Kind.MENU;
        return MenuFirstPlan.Kind.UNKNOWN;
    }

    static boolean isModels(Object listener) {
        return listener instanceof ModelManager;
    }

    private static boolean isWorld(Object listener) {
        return listener instanceof ModelManager
                || listener instanceof EquipmentAssetManager
                || listener instanceof EntityRenderDispatcher
                || listener instanceof BlockEntityRenderDispatcher
                || listener instanceof ParticleResources
                //? if >=26.3 {
                || listener instanceof PalettedTextureManager
                //?}
                //? if <26.1 {
                /*|| listener instanceof BlockRenderDispatcher
                *///?}
                ;
    }

    private static boolean isMenu(Object listener) {
        return listener instanceof LanguageManager
                || listener instanceof TextureManager
                || listener instanceof ShaderManager
                || listener instanceof SoundManager
                || listener instanceof SplashManager
                || listener instanceof AtlasManager
                || listener instanceof FontManager
                || listener instanceof GrassColorReloadListener
                || listener instanceof FoliageColorReloadListener
                || listener instanceof DryFoliageColorReloadListener
                || listener instanceof WaypointStyleManager
                || listener instanceof GameRenderer
                || listener instanceof LevelRenderer
                || listener instanceof CloudRenderer
                || listener instanceof GpuWarnlistManager
                || listener instanceof PeriodicNotificationManager
                //? if >=26.2 {
                || listener instanceof LevelExtractor
                //?}
                ;
    }

    /** Vanilla screens that are safe while models are missing; anything from a mod has to wait. */
    public static boolean screenAllowedEarly(Screen screen) {
        // Title screen variants (e.g. ForceCloseLoadingScreen's TitleBridgeScreen) are the menu itself.
        if (screen instanceof net.minecraft.client.gui.screens.TitleScreen) return true;
        String name = screen.getClass().getName();
        if (!name.startsWith("net.minecraft.") && !name.startsWith("com.mojang.")) return false;
        return !(screen instanceof AbstractContainerScreen<?>
                || screen instanceof CreateFlatWorldScreen
                || screen instanceof PresetFlatWorldScreen);
    }
}
