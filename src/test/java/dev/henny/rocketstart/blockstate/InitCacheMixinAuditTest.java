package dev.henny.rocketstart.blockstate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

class InitCacheMixinAuditTest {
    private static final Set<String> STATE = InitCacheMixinAudit.STATE_METHODS;

    @Test
    void recognisesSelectorsInAllMappings() {
        assertTrue(InitCacheMixinAudit.matches("initCache", STATE));
        assertTrue(InitCacheMixinAudit.matches("initCache()V", STATE));
        assertTrue(InitCacheMixinAudit.matches("initShapeCache", STATE));
        assertTrue(InitCacheMixinAudit.matches("Lnet/minecraft/class_4970$class_4971;method_26200()V", STATE));
        assertTrue(InitCacheMixinAudit.matches("calculateSolid", STATE));
        assertTrue(InitCacheMixinAudit.matches("*", STATE));
        assertTrue(InitCacheMixinAudit.matches("/init.*/", STATE));
        assertFalse(InitCacheMixinAudit.matches("useItemOn", STATE));
        assertFalse(InitCacheMixinAudit.matches("getCollisionShape(Lnet/minecraft/world/level/BlockGetter;)V", STATE));
        assertTrue(InitCacheMixinAudit.matches("<init>", InitCacheMixinAudit.CACHE_METHODS));
        assertTrue(InitCacheMixinAudit.matches("<init>(Lnet/minecraft/world/level/block/state/BlockState;)V",
                InitCacheMixinAudit.CACHE_METHODS));
    }

    @Test
    void findsInjectorsAndOverwritesButIgnoresShadows() {
        assertTrue(InitCacheMixinAudit.touches(mixin("handler", "Lorg/spongepowered/asm/mixin/injection/Inject;",
                List.of("initCache")), STATE));
        assertTrue(InitCacheMixinAudit.touches(mixin("handler",
                "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;", "initCache"), STATE));
        assertFalse(InitCacheMixinAudit.touches(mixin("handler", "Lorg/spongepowered/asm/mixin/injection/Inject;",
                List.of("useItemOn")), STATE));
        assertTrue(InitCacheMixinAudit.touches(mixin("initCache", "Lorg/spongepowered/asm/mixin/Overwrite;", null), STATE));
        assertFalse(InitCacheMixinAudit.touches(mixin("calculateSolid", "Lorg/spongepowered/asm/mixin/Shadow;", null), STATE));
    }

    @Test
    void onlyAllowsKnownMixins() {
        InitCacheMixinAudit.Result result = InitCacheMixinAudit.classify(Set.of(InitCacheMixinAudit.FERRITE,
                "ca.spottedleaf.starlight.mixin.common.blockstate.BlockStateBaseMixin", "com.example.mixin.StateMixin"));
        assertTrue(result.ferrite());
        assertEquals(Set.of("com.example.mixin.StateMixin"), result.unknown());
        assertEquals(2, result.known().size());

        InitCacheMixinAudit.Result clean = InitCacheMixinAudit.classify(Set.of());
        assertFalse(clean.ferrite());
        assertTrue(clean.unknown().isEmpty());
    }

    private static ClassNode mixin(String methodName, String annotation, Object methodValue) {
        ClassNode node = new ClassNode();
        node.name = "com/example/mixin/StateMixin";
        MethodNode method = new MethodNode(Opcodes.ACC_PRIVATE, methodName, "()V", null, null);
        AnnotationNode node1 = new AnnotationNode(annotation);
        if (methodValue != null) node1.values = List.of("method", methodValue);
        method.visibleAnnotations = List.of(node1);
        node.methods.add(method);
        return node;
    }
}
