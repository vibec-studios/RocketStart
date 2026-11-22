package dev.henny.rocketstart.classcache;

import dev.henny.rocketstart.classcache.CacheFile.Fingerprint;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

/**
 * Klassen-Kühlhaus: persistent cache of Mixin-transformed classes plus parallel prefetching of the recorded start.
 *
 * <p>Installed from the config plugin's {@code onLoad}, i.e. while Mixin selects its configurations during the first
 * class transformation after {@code Knot.init} set up the transformer, before any preLaunch entrypoint class is
 * transformed.
 */
public final class ClassCache {
    static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final String MIXIN_TRANSFORMER = "org.spongepowered.asm.mixin.transformer.MixinTransformer";
    private static final long SECOND_PASS_MILLIS = 3 * 60 * 1000L;
    /** Our own classes, loaded before the wrapper goes live so the wrapper never has to load them itself. */
    private static final Class<?>[] PRELOAD = {
            CacheEntry.class, CacheFile.class, CacheFile.Meta.class, CacheFile.Fingerprint.class, CacheKey.class,
            CacheStore.class, CacheStore.Loaded.class, CachingTransformer.class, CachingTransformer.AccessSink.class,
            CachingTransformer.PrefetchSkip.class, CachingTransformer.SaveSet.class, CachingTransformer.Stats.class,
            CachingTransformer.UnionFind.class, Hashing.class, KnownExtensions.class, KnownExtensions.ReplacerGuard.class,
            KnownExtensions.Verdict.class, MixinAccess.class, MixinAccess.Sink.class,
            MixinIntrospector.class,
            MixinSnapshot.class, MixinSnapshot.Builder.class, PluginInspector.class, PluginInspector.Analyzer.class,
            PluginInspector.Body.class, PluginInspector.Finder.class, Prefetcher.class,
    };

    private static final String[] FOREIGN = {
            "org.spongepowered.asm.launch.MixinBootstrap", "org.spongepowered.asm.mixin.MixinEnvironment",
            "org.spongepowered.asm.mixin.Mixins", "org.spongepowered.asm.mixin.extensibility.IMixinConfig",
            "org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin",
            "org.spongepowered.asm.mixin.extensibility.IMixinInfo",
            "org.spongepowered.asm.mixin.transformer.IMixinTransformer",
            "org.spongepowered.asm.mixin.transformer.ext.Extensions",
            "org.spongepowered.asm.mixin.transformer.ext.IClassGenerator",
            "org.spongepowered.asm.mixin.transformer.ext.IExtension",
            "org.spongepowered.asm.mixin.transformer.ext.IExtensionRegistry",
            "org.spongepowered.asm.service.ISyntheticClassInfo", "org.spongepowered.asm.util.ReEntranceLock",
            "org.objectweb.asm.ClassReader", "org.objectweb.asm.ClassVisitor", "org.objectweb.asm.Handle",
            "org.objectweb.asm.Label", "org.objectweb.asm.MethodVisitor", "org.objectweb.asm.Opcodes",
            "org.objectweb.asm.tree.AnnotationNode", "org.objectweb.asm.tree.ClassNode",
            "org.objectweb.asm.tree.MethodNode", "net.fabricmc.loader.api.FabricLoader",
            "net.fabricmc.loader.api.ModContainer", "org.slf4j.Logger",
    };

    private static final Object INSTALL_LOCK = new Object();
    private static final Object SAVE_LOCK = new Object();
    private static boolean installed;
    private static volatile CachingTransformer transformer;
    private static volatile CacheStore store;
    private static volatile Prefetcher prefetcher;
    private static volatile String inactiveReason;
    private static volatile String recordReason;
    private static volatile boolean menuReached;
    private static volatile String lastSave;
    private static List<String> keyLines = List.of();
    private static byte[] keyDigest = new byte[32];
    private static List<Fingerprint> fingerprints = List.of();
    private static CacheFile lastWritten;
    private static boolean lastIsBase;
    private static long installMillis;

    private ClassCache() {}

    /** Same switch as {@code RocketStart.enabled()}, read here so that class is not loaded during Mixin setup. */
    static boolean enabled() {
        return !Boolean.getBoolean("rocketstart.disabled") && !Boolean.getBoolean("rocketstar.disabled")
                && !"false".equalsIgnoreCase(System.getProperty("rocketstart.classCache"));
    }

    static boolean prefetchEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty("rocketstart.prefetch"));
    }

    /** Whether our own hooks (main start, main menu) are wanted at all. */
    static boolean hooksWanted() {
        return enabled();
    }

    static void install() {
        synchronized (INSTALL_LOCK) {
            if (installed) return;
            installed = true;
            long start = System.nanoTime();
            try {
                installNow();
            } catch (Throwable error) {
                inactiveReason = "Installation fehlgeschlagen: " + error;
                LOGGER.warn("[RocketStart] Klassen-Kühlhaus konnte nicht aktiviert werden, normales Klassenladen", error);
            } finally {
                installMillis = (System.nanoTime() - start) / 1_000_000;
            }
        }
    }

    private static void installNow() throws ReflectiveOperationException {
        if (!enabled()) {
            inactiveReason = "abgeschaltet (-Drocketstart.classCache=false oder -Drocketstart.disabled=true)";
            return;
        }
        String debug = mixinDebugProperty();
        if (debug != null) {
            inactiveReason = "Mixin-Debug-Option " + debug + " ist gesetzt";
            LOGGER.info("[RocketStart] Klassen-Kühlhaus inaktiv: {}", inactiveReason);
            return;
        }
        for (Class<?> type : PRELOAD) {
            if (type == null) throw new IllegalStateException("missing class");
        }
        ClassLoader loader = ClassCache.class.getClassLoader();
        // Resolve every foreign type our code touches through Knot now, while Knot still uses the plain transformer.
        for (String name : FOREIGN) Class.forName(name, false, loader);

        Object delegate = field(loader.getClass(), "delegate").get(loader);
        Field transformerField = field(delegate.getClass(), "mixinTransformer");
        Object current = transformerField.get(delegate);
        if (current == null || !MIXIN_TRANSFORMER.equals(current.getClass().getName())) {
            inactiveReason = "unerwarteter Mixin-Transformer " + (current == null ? "null" : current.getClass().getName());
            LOGGER.warn("[RocketStart] Klassen-Kühlhaus inaktiv: {}", inactiveReason);
            return;
        }
        IMixinTransformer original = (IMixinTransformer) current;
        Collection<?> codeSources = (Collection<?>) field(delegate.getClass(), "codeSources").get(delegate);

        Set<Path> paths = new LinkedHashSet<>();
        for (Object source : codeSources) {
            if (source instanceof Path path) paths.add(path);
        }
        for (String entry : System.getProperty("java.class.path", "").split(File.pathSeparator)) {
            if (entry.isEmpty()) continue;
            try {
                paths.add(Path.of(entry).toAbsolutePath().normalize());
            } catch (InvalidPathException ignored) {
                // Knot warns about such entries itself
            }
        }
        List<String> sources = new ArrayList<>();
        for (Path path : paths) sources.add(path.toString());
        keyLines = CacheKey.lines(environmentLines(original), modLines(), sources);
        keyDigest = CacheKey.digest(keyLines);
        fingerprints = CacheKey.capture(paths);

        CacheStore cacheStore = new CacheStore(FabricLoader.getInstance().getGameDir().resolve("rocketstart").resolve("classcache"));
        CacheFile base;
        if (cacheStore.markerExists()) {
            // The last start that used the cache never reached the main menu: distrust the whole cache.
            cacheStore.deleteAll();
            cacheStore.deleteMarker();
            base = null;
            recordReason = "letzter Start mit Kühlhaus hat das Hauptmenü nicht erreicht, Cache gelöscht";
            LOGGER.warn("[RocketStart] Klassen-Kühlhaus: {}", recordReason);
        } else {
            CacheStore.Loaded loaded = cacheStore.load(keyDigest, keyLines, fingerprints, CacheKey::hashFile);
            base = loaded.file();
            recordReason = loaded.reason();
        }

        PluginInspector inspector = new PluginInspector(listProperty("rocketstart.classCache.trust"));
        MixinIntrospector access = MixinIntrospector.create(original, inspector);
        int tag = ThreadLocalRandom.current().nextInt() | 1;
        CachingTransformer wrapper = new CachingTransformer(original, access, base, tag,
                listProperty("rocketstart.classCache.exclude"));
        lastWritten = base;
        lastIsBase = true;
        store = cacheStore;
        if (base != null) cacheStore.createMarker();
        transformerField.set(delegate, wrapper);
        transformer = wrapper;

        if (base != null) {
            LOGGER.info("[RocketStart] Klassen-Kühlhaus aktiv: {} Klassen aus Generation {} ({} MB)",
                    base.entries.size(), base.meta.generation, megabytes(base.dataBytes));
        } else {
            LOGGER.info("[RocketStart] Klassen-Kühlhaus nimmt diesen Start neu auf: {}", recordReason);
        }
    }

    private static List<String> environmentLines(IMixinTransformer original) {
        List<String> lines = new ArrayList<>();
        Package mixinPackage = original.getClass().getPackage();
        String implementation = mixinPackage == null ? null : mixinPackage.getImplementationVersion();
        lines.add("mixin=" + MixinBootstrap.VERSION + "|" + implementation);
        lines.add("java=" + Runtime.version() + "|" + System.getProperty("java.vm.name") + "|"
                + System.getProperty("java.vm.vendor"));
        lines.add("compat=" + MixinEnvironment.getCompatibilityLevel());
        FabricLoader loader = FabricLoader.getInstance();
        lines.add("side=" + loader.getEnvironmentType() + "|dev=" + loader.isDevelopmentEnvironment());
        TreeMap<String, String> mixinProperties = new TreeMap<>();
        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith("mixin.") || name.startsWith("rocketstart.classCache.")) {
                mixinProperties.put(name, System.getProperty(name));
            }
        }
        for (Map.Entry<String, String> property : mixinProperties.entrySet()) {
            lines.add("property=" + property.getKey() + "=" + property.getValue());
        }
        return lines;
    }

    private static List<String> modLines() {
        List<String> mods = new ArrayList<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            mods.add(mod.getMetadata().getId() + "@" + mod.getMetadata().getVersion().getFriendlyString());
        }
        return mods;
    }

    private static String mixinDebugProperty() {
        for (String name : System.getProperties().stringPropertyNames()) {
            boolean debug = name.startsWith("mixin.debug") || name.startsWith("mixin.checks")
                    || name.equals("mixin.hotSwap") || name.equals("mixin.dumpTargetOnFailure");
            if (debug && !"false".equalsIgnoreCase(System.getProperty(name))) return name;
        }
        return null;
    }

    private static List<String> listProperty(String name) {
        List<String> values = new ArrayList<>();
        for (String part : System.getProperty(name, "").split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) values.add(trimmed);
        }
        return values;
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

    // --- hooks -------------------------------------------------------------------------------------------------

    /** Start of {@code net.minecraft.client.main.Main.main}: every preLaunch entrypoint has run and registered its configs. */
    public static void onClientMain() {
        try {
            CachingTransformer active = transformer;
            if (active == null || active.base == null || !prefetchEnabled() || prefetcher != null) return;
            if (!active.serving() || active.snapshot() == null) return;
            List<String> order = active.base.meta.order;
            if (order.isEmpty()) return;
            Prefetcher started = new Prefetcher(order, ClassCache.class.getClassLoader(), active::wouldServe,
                    Prefetcher.defaultThreads(), Boolean.getBoolean("rocketstart.prefetch.link"));
            prefetcher = started;
            started.start();
            LOGGER.info("[RocketStart] Vorladen gestartet: {} Klassen auf {} Threads", order.size(), started.threads);
        } catch (RuntimeException error) {
            LOGGER.warn("[RocketStart] Vorladen konnte nicht starten", error);
        }
    }

    public static boolean menuPending() {
        return !menuReached;
    }

    /** First frame of the usable main menu. */
    public static void onMainMenu() {
        if (menuReached) return;
        menuReached = true;
        try {
            Prefetcher running = prefetcher;
            if (running != null) running.stop();
            CachingTransformer active = transformer;
            if (active == null) {
                if (inactiveReason != null) LOGGER.info("[RocketStart] Klassen-Kühlhaus inaktiv: {}", inactiveReason);
                return;
            }
            active.closeOrder();
            CacheStore cacheStore = store;
            if (cacheStore != null) cacheStore.deleteMarker();
            LOGGER.info("[RocketStart] {}", summary());
            if (active.disableReason() != null) {
                LOGGER.warn("[RocketStart] Klassen-Kühlhaus wurde abgeschaltet und speichert nicht: {}", active.disableReason());
                return;
            }
            background("RocketStart-Kuehlhaus", () -> save("nach dem Hauptmenü"));
            background("RocketStart-Kuehlhaus-Nachtrag", () -> {
                try {
                    Thread.sleep(SECOND_PASS_MILLIS);
                } catch (InterruptedException interrupted) {
                    return;
                }
                if (active.hasUnsaved()) save("Nachtrag");
            });
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                if (active.hasUnsaved()) save("beim Beenden");
            }, "RocketStart-Kuehlhaus-Ende"));
        } catch (RuntimeException error) {
            LOGGER.warn("[RocketStart] Klassen-Kühlhaus: Fehler nach dem Hauptmenü", error);
        }
    }

    private static void background(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    static void save(String when) {
        synchronized (SAVE_LOCK) {
            CachingTransformer active = transformer;
            CacheStore cacheStore = store;
            if (active == null || cacheStore == null || active.disableReason() != null) return;
            long start = System.nanoTime();
            try {
                active.captureSynthetic();
                CachingTransformer.SaveSet set = active.collectForSave(lastWritten, lastIsBase);
                if (set == null) return;
                CacheFile previous = lastWritten;
                CacheFile.Meta meta = new CacheFile.Meta();
                meta.keyDigest = keyDigest;
                meta.keyLines = keyLines;
                meta.sessionTag = active.sessionTag;
                CachingTransformer.Stats stats = active.stats;
                meta.avgTransformedNanos = average(stats.liveTransformedNanos.sum(), stats.liveTransformedCount.sum(),
                        previous == null ? 0 : previous.meta.avgTransformedNanos);
                meta.avgUnchangedNanos = average(stats.liveUnchangedNanos.sum(), stats.liveUnchangedCount.sum(),
                        previous == null ? 0 : previous.meta.avgUnchangedNanos);
                meta.fingerprints = CacheKey.withHashes(fingerprints,
                        previous == null ? List.of() : previous.meta.fingerprints, CacheKey::hashFile);
                meta.order = set.order;
                CacheFile written = cacheStore.write(meta, set.entries);
                active.markSaved(set);
                lastWritten = written;
                lastIsBase = false;
                lastSave = written.entries.size() + " Klassen, " + megabytes(written.dataBytes) + " MB, Generation "
                        + written.meta.generation;
                LOGGER.info("[RocketStart] Klassen-Kühlhaus gespeichert ({}): {} Klassen, {} MB, {} gekoppelte verworfen, {} ms",
                        when, written.entries.size(), megabytes(written.dataBytes), set.dropped,
                        (System.nanoTime() - start) / 1_000_000);
            } catch (IOException | RuntimeException error) {
                LOGGER.warn("[RocketStart] Klassen-Kühlhaus konnte nicht gespeichert werden ({})", when, error);
            }
        }
    }

    private static long average(long nanos, long count, long fallback) {
        // Only recording starts give a usable average; the few live classes of a cached start include
        // Mixin's config preparation and lock waits.
        return count >= 1000 ? nanos / count : fallback;
    }

    // --- statistics --------------------------------------------------------------------------------------------

    /** Statistics for the start report. */
    public static Map<String, Object> reportSection() {
        Map<String, Object> section = new LinkedHashMap<>();
        CachingTransformer active = transformer;
        if (active == null) {
            section.put("modus", "aus");
            section.put("grund", inactiveReason == null ? "nicht installiert" : inactiveReason);
            return section;
        }
        CachingTransformer.Stats stats = active.stats;
        String mode = active.disableReason() != null ? "abgeschaltet" : active.serving() ? "Cache" : "Aufnahme";
        section.put("modus", mode);
        if (active.disableReason() != null) section.put("grund", active.disableReason());
        if (active.base == null && recordReason != null) section.put("aufnahmeGrund", recordReason);
        section.put("treffer", stats.hits());
        section.put("trefferUnveraendert", stats.hitUnchanged.sum());
        section.put("trefferTransformiert", stats.hitTransformed.sum());
        section.put("trefferGeneriert", stats.hitGenerated.sum());
        section.put("fehlschlaege", stats.misses.sum());
        section.put("ungueltigVerworfen", active.invalidCount());
        section.put("nichtCachebar", stats.volatileSkipped.sum());
        section.put("beschaedigt", stats.corrupt.sum());
        section.put("mixinZeitMs", stats.liveNanos.sum() / 1_000_000);
        section.put("gespartMsGeschaetzt", savedMillis(active));
        section.put("installationMs", installMillis);
        section.put("mixinAbgleichMs", active.snapshotMillis());
        section.put("cacheEintraege", active.base == null ? 0 : active.base.entries.size());
        section.put("cacheMB", active.base == null ? 0 : megabytes(active.base.dataBytes));
        section.put("neuAufgenommen", active.recordedCount());
        if (lastSave != null) section.put("gespeichert", lastSave);
        Prefetcher running = prefetcher;
        if (running != null) {
            section.put("vorgeladen", running.loaded.sum());
            section.put("vorladenFehler", running.failed.sum());
            section.put("vorladenUebersprungen", running.skipped.sum());
            section.put("vorladenThreads", running.threads);
            section.put("vorladenMs", running.elapsedMillis());
        }
        return section;
    }

    private static long savedMillis(CachingTransformer active) {
        if (active.base == null) return 0;
        CachingTransformer.Stats stats = active.stats;
        long transformed = stats.hitTransformed.sum() + stats.hitGenerated.sum();
        return (transformed * active.base.meta.avgTransformedNanos
                + stats.hitUnchanged.sum() * active.base.meta.avgUnchangedNanos) / 1_000_000;
    }

    static String summary() {
        CachingTransformer active = transformer;
        if (active == null) return "Klassen-Kühlhaus inaktiv: " + inactiveReason;
        CachingTransformer.Stats stats = active.stats;
        StringBuilder line = new StringBuilder("Klassen-Kühlhaus: ");
        if (active.base == null) {
            line.append("Aufnahme (").append(recordReason).append("), ");
        }
        line.append(String.format(Locale.ROOT, "%d Treffer (%d unverändert, %d transformiert, %d generiert), %d live, "
                        + "Mixin-Zeit %d ms, gespart ca. %d ms, Cache %d Klassen / %s MB, %d verworfen",
                stats.hits(), stats.hitUnchanged.sum(), stats.hitTransformed.sum(), stats.hitGenerated.sum(),
                stats.misses.sum(), stats.liveNanos.sum() / 1_000_000, savedMillis(active),
                active.base == null ? 0 : active.base.entries.size(),
                active.base == null ? "0" : megabytes(active.base.dataBytes), active.invalidCount()));
        if (active.disableReason() != null) line.append(", abgeschaltet: ").append(active.disableReason());
        Prefetcher running = prefetcher;
        if (running != null) {
            line.append(String.format(Locale.ROOT, "; Vorladen: %d von %d Klassen in %d ms auf %d Threads (%d Fehler, %d übersprungen%s)",
                    running.loaded.sum(), running.total(), running.elapsedMillis(), running.threads, running.failed.sum(),
                    running.skipped.sum(), running.finished() ? "" : ", beim Hauptmenü abgebrochen"));
        }
        return line.toString();
    }

    private static String megabytes(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0));
    }
}
