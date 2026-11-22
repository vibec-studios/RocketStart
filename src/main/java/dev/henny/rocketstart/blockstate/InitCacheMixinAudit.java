package dev.henny.rocketstart.blockstate;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

/** Finds mixins that change the block state cache computation and sorts them into known and unknown ones. */
public final class InitCacheMixinAudit {
    /** Mojang, Yarn and intermediary names of {@code initCache} and {@code calculateSolid}. */
    static final Set<String> STATE_METHODS = Set.of("initCache", "initShapeCache", "method_26200",
            "calculateSolid", "shouldBeSolid", "method_51365");
    static final Set<String> CACHE_METHODS = Set.of("<init>");
    private static final String SHADOW = "Lorg/spongepowered/asm/mixin/Shadow;";

    static final String FERRITE = "malte0811.ferritecore.mixin.blockstatecache.BlockStateBaseMixin";
    /**
     * Wilder Wild's snowlogging hooks are pure functions of the state, but they read the finished caches of the
     * vanilla snow layer states. Those are computed before the parallel phase (see {@link Result#snowFirst}).
     */
    static final String WILDER_WILD = "net.frozenblock.wilderwild.mixin.snowlogging.BlockStateBaseMixin";
    /** Mixins whose initCache injections only touch the state they run on. */
    static final Map<String, String> THREAD_SAFE = Map.of(
            "ca.spottedleaf.starlight.mixin.common.blockstate.BlockStateBaseMixin", "ScalableLux/Starlight",
            FERRITE, "FerriteCore",
            WILDER_WILD, "Wilder Wild",
            "dev.henny.rocketstart.mixin.blockstate.LateBlockCacheMixin", "RocketStart");

    record Result(Set<String> known, Set<String> unknown, boolean ferrite) {
        /** The snow layer states must have their caches before other states are computed in parallel. */
        boolean snowFirst() {
            return known.contains(WILDER_WILD);
        }
    }

    private InitCacheMixinAudit() {}

    /** Mixins outside RocketStart that inject into or replace one of {@code methods} of {@code target}. */
    public static Set<String> foreignMixins(Class<?> target, Set<String> methods) {
        Set<String> touching = new TreeSet<>();
        try {
            collect(target, methods, touching);
        } catch (RuntimeException | LinkageError ignored) {
            // ClassInfo is Mixin-internal; the merged-method scan below still covers the applied mixins.
        }
        collectMerged(target, methods, touching);
        touching.removeIf(mixin -> mixin.startsWith("dev.henny.rocketstart."));
        return touching;
    }

    static Result audit(Class<?> stateBase) {
        Set<String> touching = new TreeSet<>();
        try {
            collect(stateBase, STATE_METHODS, touching);
            for (Class<?> nested : stateBase.getDeclaredClasses()) collect(nested, CACHE_METHODS, touching);
        } catch (RuntimeException | LinkageError ignored) {
            // ClassInfo is Mixin-internal; the merged-method scan below still covers the applied mixins.
        }
        collectMerged(stateBase, STATE_METHODS, touching);
        for (Class<?> nested : stateBase.getDeclaredClasses()) collectMerged(nested, CACHE_METHODS, touching);
        return classify(touching);
    }

    /**
     * Class names of all mixins that target one of {@code methods} (by name) in {@code target}. Mixins that cannot
     * be inspected are listed too, so callers can treat the result conservatively.
     */
    public static Set<String> touching(Class<?> target, Set<String> methods) {
        Set<String> touching = new TreeSet<>();
        try {
            collect(target, methods, touching);
        } catch (RuntimeException | LinkageError ignored) {
            // ClassInfo is Mixin-internal; the merged-method scan below still covers the applied mixins.
        }
        collectMerged(target, methods, touching);
        return touching;
    }

    /**
     * Reads the mixins that actually merged code into {@code target} from their runtime-visible
     * {@link MixinMerged} markers. Mixin's ClassInfo does not always list applied mixins in production.
     */
    private static void collectMerged(Class<?> target, Set<String> methods, Set<String> out) {
        Set<String> merged = new TreeSet<>();
        try {
            for (Method method : target.getDeclaredMethods()) {
                MixinMerged marker = method.getAnnotation(MixinMerged.class);
                if (marker != null) merged.add(marker.mixin());
            }
        } catch (RuntimeException | LinkageError error) {
            out.add("<unlesbar: " + target.getName() + ">");
            return;
        }
        ClassLoader loader = target.getClassLoader();
        for (String mixin : merged) {
            if (out.contains(mixin)) continue;
            ClassNode node = readClass(loader, mixin);
            // A mixin we cannot inspect counts as touching the cache: the caller then stays serial.
            if (node == null || touches(node, methods)) out.add(mixin);
        }
    }

    private static ClassNode readClass(ClassLoader loader, String className) {
        if (loader == null) return null;
        try (InputStream in = loader.getResourceAsStream(className.replace('.', '/') + ".class")) {
            if (in == null) return null;
            ClassNode node = new ClassNode();
            new ClassReader(in.readAllBytes()).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return node;
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    static Result classify(Set<String> touching) {
        Set<String> known = new TreeSet<>();
        Set<String> unknown = new TreeSet<>();
        for (String mixin : touching) {
            // RocketStart's own mixins are written for the parallel paths.
            boolean ours = mixin.startsWith("dev.henny.rocketstart.");
            (ours || THREAD_SAFE.containsKey(mixin) ? known : unknown).add(mixin);
        }
        return new Result(known, unknown, known.contains(FERRITE));
    }

    private static void collect(Class<?> target, Set<String> methods, Set<String> out) {
        ClassInfo info = ClassInfo.forName(target.getName().replace('.', '/'));
        if (info == null) return;
        for (IMixinInfo mixin : info.getAppliedMixins()) {
            if (touches(mixin.getClassNode(0), methods)) out.add(mixin.getClassName());
        }
    }

    static boolean touches(ClassNode mixin, Set<String> methods) {
        for (MethodNode method : mixin.methods) {
            List<AnnotationNode> annotations = annotations(method);
            boolean shadow = annotations.stream().anyMatch(annotation -> SHADOW.equals(annotation.desc));
            // A same-named method that is not a shadow replaces the target method.
            if (!shadow && methods.contains(method.name) && !"<init>".equals(method.name)) return true;
            for (AnnotationNode annotation : annotations) {
                for (String selector : selectors(annotation)) {
                    if (matches(selector, methods)) return true;
                }
            }
        }
        return false;
    }

    static boolean matches(String selector, Set<String> methods) {
        String value = selector.trim();
        if (value.isEmpty()) return false;
        // Wildcards and regex selectors could hit the method; treat them as touching it.
        if (value.startsWith("/") || value.contains("*")) return true;
        if (value.startsWith("L") && value.indexOf(';') > 0) value = value.substring(value.indexOf(';') + 1);
        int descriptor = value.indexOf('(');
        if (descriptor >= 0) value = value.substring(0, descriptor);
        int colon = value.indexOf(':');
        if (colon >= 0) value = value.substring(0, colon);
        return methods.contains(value);
    }

    private static List<AnnotationNode> annotations(MethodNode method) {
        List<AnnotationNode> result = new ArrayList<>();
        if (method.visibleAnnotations != null) result.addAll(method.visibleAnnotations);
        if (method.invisibleAnnotations != null) result.addAll(method.invisibleAnnotations);
        return result;
    }

    private static List<String> selectors(AnnotationNode annotation) {
        List<String> result = new ArrayList<>();
        if (annotation.values == null) return result;
        for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
            if (!"method".equals(annotation.values.get(i))) continue;
            Object value = annotation.values.get(i + 1);
            if (value instanceof String text) {
                result.add(text);
            } else if (value instanceof List<?> list) {
                for (Object entry : list) if (entry instanceof String text) result.add(text);
            }
        }
        return result;
    }
}
