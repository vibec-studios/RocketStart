package dev.henny.rocketstart;

import dev.henny.rocketstart.report.StartReport;
import java.lang.management.ManagementFactory;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class RocketStart {
    static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final boolean ENABLED = !flag("disabled");
    private static final boolean FAST_BOOTSTRAP = ENABLED && !flag("legacyBootstrap");
    private static final boolean LEGACY_ATLAS_LOADING = flag("legacyAtlasLoading");
    private static final boolean BENCHMARK = flag("benchmark");
    private static final long DATA_FIXER_IDLE_NANOS = 3_000_000_000L;

    private static volatile Runnable dataFixerWarmup;
    private static long idleSince;
    private static volatile boolean menuShown;

    private RocketStart() {}

    private static boolean flag(String name) {
        return Boolean.parseBoolean(System.getProperty("rocketstart." + name, System.getProperty("rocketstar." + name)));
    }

    public static boolean beforeMenu() {
        return ENABLED && !menuShown;
    }

    public static boolean batchStartupAtlases() {
        return beforeMenu() && !LEGACY_ATLAS_LOADING;
    }

    public static boolean fastBootstrap() {
        return FAST_BOOTSTRAP;
    }

    public static boolean enabled() {
        return ENABLED;
    }

    public static void mark(String phase) {
        long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
        LOGGER.info("[RocketStart] {} nach {} ms JVM-Laufzeit", phase, uptime);
        StartReport.mark(phase, uptime);
    }

    public static void deferDataFixer(Runnable warmup) {
        dataFixerWarmup = warmup;
    }

    public static void postMainShutdownWatchdog(Runnable watchdog) {
        if (ENABLED && menuShown && ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .anyMatch(argument -> argument.startsWith("-XX:AOTCacheOutput="))) {
            // Java writes the archive while exiting, after Minecraft has closed its client.
            LOGGER.info("[RocketStart] Java erstellt den Launchpad-Startcache beim Beenden");
            CompletableFuture.delayedExecutor(5, TimeUnit.MINUTES).execute(watchdog);
            return;
        }
        watchdog.run();
    }

    private static void registerReportSections() {
        StartReport.section("countdown", dev.henny.rocketstart.countdown.Countdown::reportSection);
        StartReport.section("blockCaches", dev.henny.rocketstart.blockstate.BlockCacheWarmup::reportSection);
        StartReport.section("lateBlockCaches", dev.henny.rocketstart.blockstate.LateBlockCaches::reportSection);
        StartReport.section("shapeArchive", dev.henny.rocketstart.blockstate.ShapeArchive::reportSection);
        StartReport.section("resourceCaches", dev.henny.rocketstart.atlas.ResourceCaches::reportSection);
        StartReport.section("atlasUpload", dev.henny.rocketstart.atlas.FastAtlasUpload::reportSection);
        StartReport.section("menuFirst", dev.henny.rocketstart.reload.MenuFirst::reportSection);
        StartReport.section("continuityGate", dev.henny.rocketstart.reload.ContinuityAtlasGate::reportSection);
        StartReport.section("cpuInfo", dev.henny.rocketstart.CpuInfoPrefetch::reportSection);
        StartReport.section("classCache", dev.henny.rocketstart.classcache.ClassCache::reportSection);
    }

    public static void menuFrame(Minecraft minecraft, boolean titleReady) {
        if (!titleReady) {
            idleSince = 0L;
            return;
        }
        if (!menuShown) {
            menuShown = true;
            mark("Hauptmenü bereit");
            dev.henny.rocketstart.countdown.Countdown.menuShown();
            registerReportSections();
            CompletableFuture<Void> cacheWritten = Launchpad.writeAfterMenu();
            CompletableFuture<Void> reportWritten = StartReport.writeAfterMenu();
            CompletableFuture<Void> shapesWritten = dev.henny.rocketstart.blockstate.ShapeArchive.afterMenu();
            if (BENCHMARK) {
                CompletableFuture.allOf(cacheWritten, reportWritten, shapesWritten, dev.henny.rocketstart.atlas.ResourceCaches.flushNow())
                        .whenComplete((unused, failure) -> minecraft.execute(minecraft::stop));
                return;
            }
        }

        Runnable warmup = dataFixerWarmup;
        if (warmup == null) return;
        long now = System.nanoTime();
        if (idleSince == 0L) idleSince = now;
        if (now - idleSince < DATA_FIXER_IDLE_NANOS) return;

        dataFixerWarmup = null;
        startBackground("RocketStart-DataFixer", () -> {
            try {
                warmup.run();
            } catch (Exception error) {
                LOGGER.warn("[RocketStart] DataFixer-Vorberechnung fehlgeschlagen", error);
            }
        });
    }

    static void startBackground(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }
}
