package dev.henny.rocketstart.classcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

/** Guards the reflective accesses against the Fabric Loader and Mixin versions on the build classpath. */
class InternalsCompatibilityTest {
    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, InternalsCompatibilityTest.class.getClassLoader());
    }

    private static Field field(String owner, String name, Class<?> expectedType) throws Exception {
        Field field = type(owner).getDeclaredField(name);
        assertTrue(expectedType.isAssignableFrom(field.getType()), owner + "." + name + " has type " + field.getType());
        return field;
    }

    @Test
    void knotExposesTheTransformerFieldAndCodeSources() throws Exception {
        field("net.fabricmc.loader.impl.launch.knot.KnotClassLoader", "delegate", Object.class);
        field("net.fabricmc.loader.impl.launch.knot.KnotCompatibilityClassLoader", "delegate", Object.class);
        Field transformer = field("net.fabricmc.loader.impl.launch.knot.KnotClassDelegate", "mixinTransformer",
                IMixinTransformer.class);
        assertTrue(!Modifier.isFinal(transformer.getModifiers()), "the transformer field must be replaceable");
        field("net.fabricmc.loader.impl.launch.knot.KnotClassDelegate", "codeSources", Collection.class);
    }

    @Test
    void mixinInternalsMatch() throws Exception {
        String transformer = "org.spongepowered.asm.mixin.transformer.MixinTransformer";
        assertTrue(IMixinTransformer.class.isAssignableFrom(type(transformer)));
        field(transformer, "processor", Object.class);
        field(transformer, "syntheticClassRegistry", Object.class);
        field(transformer, "nestHostCoprocessor", Object.class);
        String processor = "org.spongepowered.asm.mixin.transformer.MixinProcessor";
        field(processor, "lock", org.spongepowered.asm.util.ReEntranceLock.class);
        field(processor, "currentEnvironment", org.spongepowered.asm.mixin.MixinEnvironment.class);
        field(processor, "pendingConfigs", List.class);
        field(processor, "configs", List.class);
        field("org.spongepowered.asm.mixin.transformer.MixinConfig", "mixinMapping", Map.class);
        field("org.spongepowered.asm.mixin.transformer.SyntheticClassRegistry", "classes", Map.class);
        field("org.spongepowered.asm.mixin.transformer.MixinCoprocessorNestHost", "nestHosts", Map.class);
        assertNotNull(type("org.spongepowered.asm.mixin.transformer.MixinInfo").getMethod("isAccessor"));
        assertNotNull(type("org.spongepowered.asm.mixin.transformer.InnerClassGenerator$InnerClassInfo"));
        assertNotNull(org.spongepowered.asm.util.ReEntranceLock.class.getMethod("getDepth"));
        assertNotNull(org.spongepowered.asm.mixin.Mixins.class.getMethod("getUnvisitedCount"));
        assertEquals("org.spongepowered.asm.mixin.injection.invoke.arg.ArgsClassGenerator",
                type("org.spongepowered.asm.mixin.injection.invoke.arg.ArgsClassGenerator").getName());
    }
}
