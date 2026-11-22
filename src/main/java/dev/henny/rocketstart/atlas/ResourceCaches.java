package dev.henny.rocketstart.atlas;

import dev.henny.rocketstart.RocketStart;
import dev.henny.rocketstart.font.UnifontCache;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Shared configuration, environment fingerprint and background writer for the persistent resource caches. */
public final class ResourceCaches {
    static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    /** Bump when any cached representation changes. */
    public static final int FORMAT = 1;
    private static final long QUIET_NANOS = 3_000_000_000L;
    private static final long CHECK_NANOS = 500_000_000L;
    private static final long MAX_BYTES = Math.max(16L, Long.getLong("rocketstart.resourceCacheMaxMb", 512L)) << 20;
    private static final long PENDING_BUDGET = Math.min(MAX_BYTES, Runtime.getRuntime().maxMemory() / 8);

    private static final AtomicBoolean writing = new AtomicBoolean();
    private static final Set<String> warned = ConcurrentHashMap.newKeySet();
    private static volatile CacheKey environment;
    private static volatile Path directory;
    private static volatile BlobStore atlasStore;
    private static volatile BlobStore fontStore;
    private static volatile boolean broken;
    private static volatile boolean summaryLogged;
    private static volatile boolean writeDisabled;
    private static long lastCheck;
    private static long menuSeenAt;
    private static volatile long writeMillis;
    private static volatile long writtenBytes;
    private static volatile int writes;

    private ResourceCaches() {}

    public static boolean property(String name) {
        return !"false".equalsIgnoreCase(System.getProperty("rocketstart." + name, "true"));
    }

    public static boolean available() {
        return RocketStart.enabled() && !broken;
    }

    /** Logs one warning per cache; the caller switches itself to the vanilla path. */
    public static void warnDisabled(String what, Throwable error) {
        if (warned.add(what)) {
            LOGGER.warn("[RocketStart] {} deaktiviert, Minecraft lädt normal weiter", what, error);
        }
    }

    /** Unit tests run without Fabric Loader: point the caches at a directory and a fixed fingerprint. */
    public static synchronized void useForTests(Path dir, CacheKey env) {
        directory = dir;
        environment = env;
        atlasStore = null;
        fontStore = null;
    }

    private static void failAll(Throwable error) {
        broken = true;
        warnDisabled("Ressourcen-Cache", error);
    }

    public static CacheKey environment() {
        CacheKey key = environment;
        if (key != null) return key;
        synchronized (ResourceCaches.class) {
            if (environment == null) {
                try {
                    environment = computeEnvironment();
                } catch (RuntimeException | LinkageError error) {
                    failAll(error);
                    throw error;
                }
            }
            return environment;
        }
    }

    private static CacheKey computeEnvironment() {
        List<String> mods = new ArrayList<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            mods.add(mod.getMetadata().getId() + "@" + mod.getMetadata().getVersion().getFriendlyString());
        }
        String lwjgl;
        try {
            lwjgl = org.lwjgl.Version.getVersion();
        } catch (Throwable error) {
            lwjgl = "?";
        }
        return environment(FORMAT, lwjgl, mods);
    }

    /**
     * Everything besides the input bytes that can change what vanilla or mod code computes: the full mod list
     * (includes minecraft, java and fabricloader with their versions) and the native image library.
     */
    static CacheKey environment(int format, String lwjgl, List<String> mods) {
        List<String> sorted = new ArrayList<>(mods);
        sorted.sort(null);
        CacheKey.Builder builder = CacheKey.builder("rocketstart-env").putInt(format).putString(lwjgl);
        builder.putInt(sorted.size());
        for (String mod : sorted) builder.putString(mod);
        return builder.build();
    }

    public static Path directory() {
        Path dir = directory;
        if (dir == null) {
            dir = FabricLoader.getInstance().getGameDir().resolve("rocketstart").resolve("resourcecache");
            directory = dir;
        }
        return dir;
    }

    public static BlobStore atlasStore() {
        BlobStore store = atlasStore;
        if (store != null) return store;
        synchronized (ResourceCaches.class) {
            if (atlasStore == null) atlasStore = new BlobStore(directory(), "atlas", MAX_BYTES, PENDING_BUDGET);
            return atlasStore;
        }
    }

    public static BlobStore fontStore() {
        BlobStore store = fontStore;
        if (store != null) return store;
        synchronized (ResourceCaches.class) {
            if (fontStore == null) fontStore = new BlobStore(directory(), "font", Math.min(MAX_BYTES, 128L << 20), Math.min(PENDING_BUDGET, 128L << 20));
            return fontStore;
        }
    }

    /** Render-thread tick: once the menu is up and no new cache data arrived for a while, write in the background. */
    public static void tick() {
        if (!RocketStart.enabled() || RocketStart.beforeMenu() || writing.get() || writeDisabled) return;
        long now = System.nanoTime();
        if (menuSeenAt == 0L) {
            menuSeenAt = now;
        } else if (now - lastCheck < CHECK_NANOS) {
            return;
        }
        lastCheck = now;
        BlobStore atlas = atlasStore;
        BlobStore font = fontStore;
        boolean atlasPending = atlas != null && atlas.hasPending();
        boolean fontPending = font != null && font.hasPending();
        if (!atlasPending && !fontPending) {
            // Only hits (or nothing loaded yet): report once things have settled.
            if (!summaryLogged && now - menuSeenAt >= QUIET_NANOS) {
                summaryLogged = true;
                logSummary();
            }
            return;
        }
        boolean busy = (atlasPending && now - atlas.lastPutNanos() < QUIET_NANOS) || (fontPending && now - font.lastPutNanos() < QUIET_NANOS);
        if (busy || broken || !writing.compareAndSet(false, true)) return;
        Thread thread = new Thread(() -> {
            try {
                write(atlas, atlasPending);
                write(font, fontPending);
                summaryLogged = true;
                logSummary();
            } finally {
                writing.set(false);
            }
        }, "RocketStart-ResourceCache");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    /** Writes pending cache data right away (benchmark mode quits right after the menu). */
    public static java.util.concurrent.CompletableFuture<Void> flushNow() {
        if (!RocketStart.enabled() || writeDisabled || broken || !writing.compareAndSet(false, true)) {
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
        BlobStore atlas = atlasStore;
        BlobStore font = fontStore;
        return java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                write(atlas, atlas != null && atlas.hasPending());
                write(font, font != null && font.hasPending());
                summaryLogged = true;
                logSummary();
            } finally {
                writing.set(false);
            }
        });
    }

    private static void write(BlobStore store, boolean pending) {
        if (!pending) return;
        try {
            BlobStore.FlushResult result = store.flush();
            if (result == null) return;
            writes++;
            writeMillis += result.millis();
            writtenBytes += result.bytes();
            LOGGER.info("[RocketStart] Ressourcen-Cache geschrieben: {} mit {} Einträgen ({} neu, {} entfernt), {} KB in {} ms",
                    store == atlasStore ? "Atlas" : "Unifont", result.entries(), result.newEntries(), result.droppedEntries(),
                    result.bytes() / 1024, result.millis());
        } catch (Exception | LinkageError error) {
            // Do not retry every tick (read-only folder, second instance ...): drop the data for this session.
            store.discardPending();
            writeDisabled = true;
            LOGGER.warn("[RocketStart] Ressourcen-Cache konnte nicht geschrieben werden, der nächste Start lädt normal", error);
        }
    }

    private static void logSummary() {
        LOGGER.info("[RocketStart] Atlas-Cache: {} Mipmap-Ketten aus Cache, {} neu berechnet; ca. {} ms gespart",
                AtlasCache.mipHits(), AtlasCache.mipMisses(), AtlasCache.savedMillis());
        LOGGER.info("[RocketStart] Unifont-Cache: {} Treffer, {} neu geparst; ca. {} ms gespart",
                UnifontCache.hits(), UnifontCache.misses(), UnifontCache.savedMillis());
    }

    public static Map<String, Object> reportSection() {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("atlasCacheEnabled", AtlasCache.enabled());
        section.put("atlasMipHits", AtlasCache.mipHits());
        section.put("atlasMipMisses", AtlasCache.mipMisses());
        section.put("atlasSavedMs", AtlasCache.savedMillis());
        section.put("atlasRestoreMs", AtlasCache.restoreMillis());
        section.put("fontCacheEnabled", UnifontCache.enabled());
        section.put("fontHits", UnifontCache.hits());
        section.put("fontMisses", UnifontCache.misses());
        section.put("fontSavedMs", UnifontCache.savedMillis());
        BlobStore atlas = atlasStore;
        BlobStore font = fontStore;
        section.put("atlasCacheBytes", atlas != null ? atlas.fileBytes() : 0L);
        section.put("atlasCacheEntries", atlas != null ? atlas.entryCount() : 0);
        section.put("fontCacheBytes", font != null ? font.fileBytes() : 0L);
        section.put("pendingBytes", (atlas != null ? atlas.pendingBytes() : 0L) + (font != null ? font.pendingBytes() : 0L));
        section.put("corruptEntries", (atlas != null ? atlas.corruptEntries() : 0L) + (font != null ? font.corruptEntries() : 0L));
        section.put("rejectedEntries", (atlas != null ? atlas.rejectedPuts() : 0L) + (font != null ? font.rejectedPuts() : 0L));
        section.put("errors", AtlasCache.errors() + UnifontCache.errors());
        section.put("writes", writes);
        section.put("writeMs", writeMillis);
        section.put("writtenBytes", writtenBytes);
        section.put("disabledAfterError", broken);
        return section;
    }
}
