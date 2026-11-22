package dev.henny.rocketstart.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * resource-locator-api (bundled with Polymer Patch Bundle) collects every file of every mod resource pack into a
 * fastutil {@code ObjectArraySet}, whose {@code add} scans all previous elements. The elements are fresh
 * {@code Tuple}s with identity equality, so the scan never finds a duplicate: the result is simply every file in
 * listing order, built in quadratic time (more than a minute in packs with hundreds of mods). See
 * {@link dev.henny.rocketstart.reload.ResourceLocatorFix} for the equivalent linear listing and its safety checks.
 * Minecraft 26.2 removed {@code Tuple}; no verified resource-locator-api build exists there, so nothing is wrapped.
 */
@Pseudo
@Mixin(targets = "nl.theepicblock.resourcelocatorapi.impl.CompositeResourcePack", remap = false)
abstract class ResourceLocatorFilesMixin {
    //? if <26.2 {
    /*@com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "locateFiles(Ljava/lang/String;)Ljava/util/Set;",
            require = 0, remap = false)
    private java.util.Set<?> rocketstart$locateFilesLinear(String path,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<java.util.Set<?>> original) {
        java.util.Set<?> files = dev.henny.rocketstart.reload.ResourceLocatorFix.locate(this, path);
        return files != null ? files : original.call(path);
    }
    *///?}
}
