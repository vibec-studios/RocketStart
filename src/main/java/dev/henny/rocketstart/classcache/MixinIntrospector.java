package dev.henny.rocketstart.classcache;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.Extensions;
import org.spongepowered.asm.mixin.transformer.ext.IClassGenerator;
import org.spongepowered.asm.mixin.transformer.ext.IExtension;
import org.spongepowered.asm.mixin.transformer.ext.IExtensionRegistry;
import org.spongepowered.asm.service.ISyntheticClassInfo;
import org.spongepowered.asm.util.ReEntranceLock;

/**
 * Reflection bridge into sponge-mixin 0.17.x (Mixin 0.8.7). All reads of Mixin's unsynchronised collections happen
 * while holding the transformer's and the processor's monitors, the same locks Mixin itself uses.
 */
final class MixinIntrospector implements MixinAccess {
    private static final String ACCESSOR_DESC = "Lorg/spongepowered/asm/mixin/gen/Accessor;";
    private static final String INVOKER_DESC = "Lorg/spongepowered/asm/mixin/gen/Invoker;";
    private static final Set<String> BUILTIN_GENERATORS = Set.of(
            "org.spongepowered.asm.mixin.injection.invoke.arg.ArgsClassGenerator",
            "org.spongepowered.asm.mixin.transformer.InnerClassGenerator");

    private final IMixinTransformer transformer;
    private final Object processor;
    private final Field lockField;
    private final Field environmentField;
    private final Field pendingField;
    private final Field configsField;
    private final Map<String, ?> synthetic;
    private final Map<String, ?> nestHosts;
    private final Set<?> registeredConfigs;
    private final PluginInspector inspector;
    private final Map<Class<?>, Field> mappingFields = new HashMap<>();
    private final Map<String, Boolean> staticAccessors = new HashMap<>();
    private final Set<String> loggedPlugins = new HashSet<>();
    private Method isAccessor;

    private final Set<String> seenSynthetic = new HashSet<>();
    private final Set<String> seenNestHosts = new HashSet<>();
    private int syntheticSize;
    private int nestHostSize;

    @SuppressWarnings("unchecked")
    private MixinIntrospector(IMixinTransformer transformer, PluginInspector inspector) throws ReflectiveOperationException {
        this.transformer = transformer;
        this.inspector = inspector;
        Class<?> type = transformer.getClass();
        this.processor = field(type, "processor").get(transformer);
        Class<?> processorType = processor.getClass();
        this.lockField = field(processorType, "lock");
        this.environmentField = field(processorType, "currentEnvironment");
        this.pendingField = field(processorType, "pendingConfigs");
        this.configsField = field(processorType, "configs");
        Object registry = field(type, "syntheticClassRegistry").get(transformer);
        this.synthetic = (Map<String, ?>) field(registry.getClass(), "classes").get(registry);
        Object nestHost = field(type, "nestHostCoprocessor").get(transformer);
        this.nestHosts = (Map<String, ?>) field(nestHost.getClass(), "nestHosts").get(nestHost);
        this.registeredConfigs = Mixins.getConfigs();
    }

    static MixinIntrospector create(IMixinTransformer transformer, PluginInspector inspector) throws ReflectiveOperationException {
        return new MixinIntrospector(transformer, inspector);
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                // continue with the superclass
            }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    @Override
    public MixinSnapshot trySnapshot() {
        synchronized (transformer) {
            synchronized (processor) {
                try {
                    ReEntranceLock lock = (ReEntranceLock) lockField.get(processor);
                    if (lock.getDepth() > 0 || environmentField.get(processor) == null) return null;
                    if (!((List<?>) pendingField.get(processor)).isEmpty()) return null;
                    return build((List<?>) configsField.get(processor));
                } catch (ReflectiveOperationException | RuntimeException error) {
                    return new MixinSnapshot.Builder().disable("Mixin-Interna nicht lesbar: " + error).build();
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private MixinSnapshot build(List<?> configs) throws ReflectiveOperationException {
        MixinSnapshot.Builder builder = new MixinSnapshot.Builder();
        for (Object raw : configs) {
            IMixinConfig config = (IMixinConfig) raw;
            Object plugin = config.getPlugin();
            boolean sensitive = inspector.hasSideEffects(plugin, PluginInspector.PLUGIN_APPLY_DESC);
            if (sensitive && loggedPlugins.add(plugin.getClass().getName())) {
                ClassCache.LOGGER.info("[RocketStart] Klassen-Kühlhaus: Mixin-Plugin {} ({}) hat eigene preApply/postApply-Logik, "
                        + "seine Zielklassen werden immer live transformiert", plugin.getClass().getName(), config.getName());
            }
            Map<String, List<?>> mapping = (Map<String, List<?>>) mappingField(raw.getClass()).get(raw);
            for (Map.Entry<String, List<?>> entry : mapping.entrySet()) {
                for (Object mixin : entry.getValue()) {
                    IMixinInfo info = (IMixinInfo) mixin;
                    builder.mixin(config.getName(), info.getClassName(), info.getPriority(), entry.getKey(), sensitive,
                            staticAccessor(mixin, info));
                }
            }
        }

        IExtensionRegistry registry = transformer.getExtensions();
        if (registry instanceof Extensions extensions) {
            List<String> blocking = new ArrayList<>();
            List<String> blockingNames = new ArrayList<>();
            for (IExtension extension : extensions.getExtensions()) {
                String name = extension.getClass().getName();
                // Verified extensions first: even if trusted by the user, their guard still applies.
                KnownExtensions.Verdict verdict = KnownExtensions.known(name) ? KnownExtensions.verify(extension) : null;
                if (verdict != null && verdict.guard != null) {
                    builder.liveGuard(verdict.guard);
                    if (loggedPlugins.add(name)) {
                        int size = verdict.guard instanceof KnownExtensions.ReplacerGuard guard ? guard.size() : -1;
                        ClassCache.LOGGER.info("[RocketStart] Klassen-Kühlhaus: Mixin-Erweiterung {} ({}) ist geprüft, "
                                + "die {} Klassen mit Ersatz-Transformern werden immer live transformiert "
                                + "(abschalten mit -Drocketstart.classCache.mmExtension=false)", name, verdict.label,
                                size < 0 ? "?" : Integer.toString(size));
                    }
                    continue;
                }
                if (!inspector.trusted(name) && inspector.hasSideEffects(extension, PluginInspector.EXTENSION_APPLY_DESC)) {
                    String detail = verdict != null && verdict.rejection != null ? " (" + verdict.rejection + ")" : "";
                    blocking.add(name + detail);
                    blockingNames.add(name);
                }
            }
            if (!blocking.isEmpty()) {
                builder.disable("Mixin-Erweiterung " + String.join(", ", blocking) + " mit unbekannter "
                        + "preApply/postApply-Logik (freigeben mit -Drocketstart.classCache.trust="
                        + String.join(",", blockingNames) + ")");
            }
            for (IClassGenerator generator : extensions.getGenerators()) {
                if (!BUILTIN_GENERATORS.contains(generator.getClass().getName())) builder.customGenerators();
            }
        } else {
            builder.customGenerators();
        }
        return builder.build();
    }

    private Field mappingField(Class<?> configType) throws NoSuchFieldException {
        Field field = mappingFields.get(configType);
        if (field == null) {
            field = field(configType, "mixinMapping");
            mappingFields.put(configType, field);
        }
        return field;
    }

    /** True for accessor mixins that declare static accessors or invokers. */
    private boolean staticAccessor(Object mixin, IMixinInfo info) {
        String name = info.getClassName();
        Boolean known = staticAccessors.get(name);
        if (known != null) return known;
        boolean result = false;
        try {
            if (isAccessor == null) {
                isAccessor = mixin.getClass().getMethod("isAccessor");
                isAccessor.setAccessible(true);
            }
            if ((Boolean) isAccessor.invoke(mixin)) {
                // getClassBytes() throws in Mixin 0.8.7; getClassNode parses the bytes Mixin keeps in memory.
                ClassNode node = info.getClassNode(ClassReader.SKIP_CODE);
                result = node == null || hasStaticAccessor(node);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            result = true; // couple conservatively
        }
        staticAccessors.put(name, result);
        return result;
    }

    static boolean hasStaticAccessor(ClassNode node) {
        for (MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_STATIC) == 0) continue;
            if (hasAccessorAnnotation(method.visibleAnnotations) || hasAccessorAnnotation(method.invisibleAnnotations)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAccessorAnnotation(List<AnnotationNode> annotations) {
        if (annotations == null) return false;
        for (AnnotationNode annotation : annotations) {
            if (ACCESSOR_DESC.equals(annotation.desc) || INVOKER_DESC.equals(annotation.desc)) return true;
        }
        return false;
    }

    @Override
    public boolean configsPending() {
        Set<?> configs = registeredConfigs;
        if (configs.isEmpty()) return false;
        try {
            return Mixins.getUnvisitedCount() > 0;
        } catch (RuntimeException concurrentChange) {
            return true;
        }
    }

    @Override
    public boolean afterLiveTransform(Sink sink) {
        List<String[]> generate = null;
        List<String> hosts = null;
        synchronized (transformer) {
            synchronized (processor) {
                try {
                    if (((ReEntranceLock) lockField.get(processor)).getDepth() > 0) return false;
                } catch (IllegalAccessException error) {
                    throw new IllegalStateException(error);
                }
            }
            if (synthetic.size() != syntheticSize) {
                syntheticSize = synthetic.size();
                for (Object value : new ArrayList<>(synthetic.values())) {
                    ISyntheticClassInfo info = (ISyntheticClassInfo) value;
                    String name = info.getClassName();
                    if (!seenSynthetic.add(name) || !info.getClass().getName().endsWith("$InnerClassInfo")) continue;
                    String owner = CachingTransformer.innerOwner(name);
                    if (owner == null) continue;
                    if (generate == null) generate = new ArrayList<>();
                    generate.add(new String[] {owner, name});
                }
            }
            if (nestHosts.size() != nestHostSize) {
                nestHostSize = nestHosts.size();
                for (String host : new ArrayList<>(nestHosts.keySet())) {
                    String name = host.replace('/', '.');
                    if (!seenNestHosts.add(name)) continue;
                    if (hosts == null) hosts = new ArrayList<>();
                    hosts.add(name);
                }
            }
            if (generate != null) {
                // Generate now: if the owner is a cache hit next time, Mixin will not know this class any more.
                MixinEnvironment environment = MixinEnvironment.getCurrentEnvironment();
                for (String[] pair : generate) {
                    byte[] bytes = null;
                    try {
                        bytes = transformer.generateClass(environment, pair[1]);
                    } catch (RuntimeException | LinkageError error) {
                        ClassCache.LOGGER.debug("[RocketStart] Klassen-Kühlhaus: {} nicht vorab erzeugbar", pair[1], error);
                    }
                    if (bytes != null) {
                        sink.generated(pair[0], pair[1], bytes);
                    } else {
                        sink.generationFailed(pair[0], pair[1]);
                    }
                }
            }
        }
        if (hosts != null) {
            for (String host : hosts) sink.nestHost(host);
        }
        return true;
    }
}
