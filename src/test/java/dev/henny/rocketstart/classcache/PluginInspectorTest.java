package dev.henny.rocketstart.classcache;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

class PluginInspectorTest {
    public static class BasePlugin implements IMixinConfigPlugin {
        @Override
        public void onLoad(String mixinPackage) {
        }

        @Override
        public String getRefMapperConfig() {
            return null;
        }

        @Override
        public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
            return true;
        }

        @Override
        public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
        }

        @Override
        public List<String> getMixins() {
            return null;
        }

        @Override
        public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        }

        @Override
        public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        }
    }

    public static class InheritingPlugin extends BasePlugin {
    }

    public static class RecordingPlugin extends BasePlugin {
        static int applied;

        @Override
        public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
            applied++;
        }
    }

    public static class DelegatingToRecording extends RecordingPlugin {
        @Override
        public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
            super.postApply(targetClassName, targetClass, mixinClassName, mixinInfo);
        }
    }

    public static class DelegatingToEmpty extends BasePlugin {
        @Override
        public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
            super.preApply(targetClassName, targetClass, mixinClassName, mixinInfo);
        }
    }

    interface StaticAccessorMixin {
        @Accessor("value")
        static int getValue() {
            throw new AssertionError();
        }
    }

    interface InstanceAccessorMixin {
        @Accessor("value")
        int getValue();

        @Invoker("run")
        void callRun();
    }

    interface StaticInvokerMixin {
        @Invoker("create")
        static Object create() {
            throw new AssertionError();
        }
    }

    @Test
    void detectsApplyHooksWithSideEffects() {
        PluginInspector inspector = new PluginInspector(List.of());
        String desc = PluginInspector.PLUGIN_APPLY_DESC;
        assertFalse(inspector.hasSideEffects(new BasePlugin(), desc));
        assertFalse(inspector.hasSideEffects(new InheritingPlugin(), desc));
        assertFalse(inspector.hasSideEffects(new DelegatingToEmpty(), desc));
        assertTrue(inspector.hasSideEffects(new RecordingPlugin(), desc));
        assertTrue(inspector.hasSideEffects(new DelegatingToRecording(), desc));
        assertFalse(inspector.hasSideEffects(null, desc));
    }

    @Test
    void trustedPluginsAreAccepted() {
        PluginInspector inspector = new PluginInspector(List.of(RecordingPlugin.class.getName()));
        assertFalse(inspector.hasSideEffects(new RecordingPlugin(), PluginInspector.PLUGIN_APPLY_DESC));
        assertTrue(inspector.trusted("me.fallenbreath.conditionalmixin.api.mixin.RestrictiveMixinConfigPlugin"));
        assertTrue(inspector.trusted("some.mod.libs.conditionalmixin.api.mixin.RestrictiveMixinConfigPlugin"));
        assertTrue(inspector.trusted("com.llamalad7.mixinextras.injector.LateInjectionApplicatorExtension"));
        assertTrue(inspector.trusted("shadow.mod.mixinextras.sugar.impl.SugarPostProcessingExtension"));
        assertTrue(inspector.trusted("org.spongepowered.asm.mixin.transformer.ext.extensions.ExtensionLVTCleaner"));
        assertFalse(inspector.trusted("com.example.SomePlugin"));
    }

    @Test
    void findsStaticAccessorsOnly() throws IOException {
        assertTrue(MixinIntrospector.hasStaticAccessor(bytes(StaticAccessorMixin.class)));
        assertTrue(MixinIntrospector.hasStaticAccessor(bytes(StaticInvokerMixin.class)));
        assertFalse(MixinIntrospector.hasStaticAccessor(bytes(InstanceAccessorMixin.class)));
    }

    private static ClassNode bytes(Class<?> type) throws IOException {
        try (InputStream in = type.getClassLoader().getResourceAsStream(type.getName().replace('.', '/') + ".class")) {
            ClassNode node = new ClassNode();
            new ClassReader(in.readAllBytes()).accept(node, ClassReader.SKIP_CODE);
            return node;
        }
    }
}
