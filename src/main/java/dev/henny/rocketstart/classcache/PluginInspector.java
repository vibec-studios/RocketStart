package dev.henny.rocketstart.classcache;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Decides whether a config plugin or Mixin extension does more in its apply hooks than returning. Such hooks only
 * run when Mixin really transforms a class, so their side effects would be skipped on a cache hit.
 */
final class PluginInspector {
    static final String PLUGIN_APPLY_DESC =
            "(Ljava/lang/String;Lorg/objectweb/asm/tree/ClassNode;Ljava/lang/String;Lorg/spongepowered/asm/mixin/extensibility/IMixinInfo;)V";
    static final String EXTENSION_APPLY_DESC = "(Lorg/spongepowered/asm/mixin/transformer/ext/ITargetClassContext;)V";

    /**
     * Hooks that are known to only change the ClassNode (captured in the cached bytes): conditional-mixin's
     * annotation cleaner, C2ME's volatile transformer, Mixin and MixinExtras extensions, MixinSquared's
     * cancel/adjust extensions, MixinConstraints.
     */
    static final List<String> TRUSTED = List.of(
            "org.spongepowered.",
            "com.llamalad7.mixinextras.",
            ".mixinextras.",
            "conditionalmixin.api.mixin.RestrictiveMixinConfigPlugin",
            "com.ishland.c2me.fixes.worldgen.threading_issues.MixinPlugin",
            "com.bawnorton.mixinsquared.",
            // MixinConstraints only strips mixin members whose mod/version constraints fail; that depends on the
            // mod list, which is part of the cache key.
            "mixinconstraints.mixin.ConstraintsMixinExtension");

    enum Body { ABSENT, TRIVIAL, SUPER_ONLY, COMPLEX }

    private final List<String> trusted;
    private final Map<String, Boolean> cache = new HashMap<>();

    PluginInspector(List<String> extraTrusted) {
        this.trusted = new ArrayList<>(TRUSTED);
        this.trusted.addAll(extraTrusted);
    }

    boolean trusted(String className) {
        for (String entry : trusted) {
            boolean match;
            if (entry.startsWith(".")) {
                match = className.contains(entry); // relocated package
            } else if (entry.endsWith(".")) {
                match = className.startsWith(entry);
            } else {
                match = className.equals(entry) || className.endsWith("." + entry);
            }
            if (match) return true;
        }
        return false;
    }

    synchronized boolean hasSideEffects(Object instance, String desc) {
        if (instance == null) return false;
        Class<?> type = instance.getClass();
        String key = type.getName() + desc;
        Boolean known = cache.get(key);
        if (known != null) return known;
        boolean result = sideEffects(type, "preApply", desc) || sideEffects(type, "postApply", desc);
        cache.put(key, result);
        return result;
    }

    private boolean sideEffects(Class<?> start, String method, String desc) {
        for (Class<?> type = start; type != null && type != Object.class; type = type.getSuperclass()) {
            if (trusted(type.getName())) return false;
            Body body = inspect(type, method, desc);
            if (body == Body.TRIVIAL) return false;
            if (body == Body.COMPLEX) return true;
        }
        return false;
    }

    private static Body inspect(Class<?> type, String method, String desc) {
        String resource = type.getName().replace('.', '/') + ".class";
        ClassLoader loader = type.getClassLoader();
        try (InputStream in = loader != null ? loader.getResourceAsStream(resource)
                : ClassLoader.getSystemResourceAsStream(resource)) {
            if (in == null) return Body.COMPLEX;
            return inspect(in.readAllBytes(), method, desc);
        } catch (IOException | RuntimeException error) {
            return Body.COMPLEX;
        }
    }

    static Body inspect(byte[] classBytes, String method, String desc) {
        Finder finder = new Finder(method, desc);
        new ClassReader(classBytes).accept(finder, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (finder.analyzer == null) return Body.ABSENT;
        Analyzer analyzer = finder.analyzer;
        if (analyzer.complex) return Body.COMPLEX;
        if (!analyzer.hasCode) return Body.ABSENT;
        return analyzer.superCall ? Body.SUPER_ONLY : Body.TRIVIAL;
    }

    static final class Finder extends ClassVisitor {
        private final String method;
        private final String desc;
        private String superName;
        Analyzer analyzer;

        Finder(String method, String desc) {
            super(Opcodes.ASM9);
            this.method = method;
            this.desc = desc;
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            this.superName = superName;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            if (!method.equals(name) || !desc.equals(descriptor) || (access & Opcodes.ACC_BRIDGE) != 0) return null;
            analyzer = new Analyzer(superName, method, desc);
            return analyzer;
        }
    }

    /** Accepts only loads, returns and a call of the same method in the superclass. */
    static final class Analyzer extends MethodVisitor {
        private final String superName;
        private final String method;
        private final String desc;
        boolean complex;
        boolean superCall;
        boolean hasCode;

        Analyzer(String superName, String method, String desc) {
            super(Opcodes.ASM9);
            this.superName = superName;
            this.method = method;
            this.desc = desc;
        }

        @Override
        public void visitCode() {
            hasCode = true;
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode != Opcodes.RETURN) complex = true;
        }

        @Override
        public void visitVarInsn(int opcode, int varIndex) {
            if (opcode != Opcodes.ALOAD) complex = true;
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            if (opcode == Opcodes.INVOKESPECIAL && owner.equals(superName) && name.equals(method) && descriptor.equals(desc)) {
                superCall = true;
            } else if (opcode == Opcodes.INVOKESTATIC && owner.endsWith("kotlin/jvm/internal/Intrinsics")
                    && name.startsWith("check")) {
                // Kotlin's parameter null checks in otherwise empty hooks.
            } else {
                complex = true;
            }
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            complex = true;
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            complex = true;
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            complex = true;
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrapMethodHandle,
                Object... bootstrapMethodArguments) {
            complex = true;
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            complex = true;
        }

        @Override
        public void visitLdcInsn(Object value) {
            if (!(value instanceof String)) complex = true;
        }

        @Override
        public void visitIincInsn(int varIndex, int increment) {
            complex = true;
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            complex = true;
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            complex = true;
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
            complex = true;
        }
    }
}
