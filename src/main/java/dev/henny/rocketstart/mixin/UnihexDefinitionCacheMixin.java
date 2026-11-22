package dev.henny.rocketstart.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.henny.rocketstart.font.UnifontCache;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import net.minecraft.client.gui.font.providers.UnihexProvider;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(UnihexProvider.Definition.class)
abstract class UnihexDefinitionCacheMixin {
    @Shadow @Final private Identifier hexFile;
    @Shadow @Final private List<?> sizeOverrides;

    @WrapMethod(method = "loadData")
    private UnihexProvider rocketstart$cachedGlyphs(InputStream stream, Operation<UnihexProvider> original) throws IOException {
        return UnifontCache.load(hexFile, sizeOverrides, stream, source -> original.call(source));
    }
}
