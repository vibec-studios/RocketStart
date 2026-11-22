package dev.henny.rocketstart.probe;

import dev.henny.rocketstart.RocketStart;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * <b>Hänger-Sonde</b> (diagnostics only, off unless {@code rocketstart/probe.properties} exists).
 *
 * <p>A watchdog thread notices when the client thread has not finished a frame for {@link #STALL_MS} ms and samples
 * its stack every {@link #SAMPLE_MS} ms until the next frame. Each stall is logged with its length, the screen at
 * the time, the GC time inside it and the most frequent stacks. Optionally the probe joins one server once after
 * the main menu, stays a few seconds in the world and leaves again, so that the join can be measured unattended.
 *
 * <p>Properties: {@code autojoin=host[:port]} (optional), {@code leaveAfterMs=3000}. After an automatic join the file
 * is renamed to {@code probe.properties.done}, so the join happens only once. The report goes to
 * {@code rocketstart/probe-report.json} and the log.
 */
public final class JoinProbe {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final long STALL_MS = 200;
    private static final long SAMPLE_MS = 20;
    private static final int STACK_DEPTH = 24;

    private static volatile Boolean enabled;
    private static Properties config = new Properties();
    private static volatile long lastFrame = System.nanoTime();
    private static volatile Thread clientThread;
    private static volatile String screenName = "-";
    private static final long started = System.nanoTime();
    private static final List<Map<String, Object>> stalls = new ArrayList<>();
    private static final List<String> events = new ArrayList<>();

    private enum State { IDLE, WAIT_MENU, CONNECTING, IN_GAME, SCREEN_OPEN, RELOADING, LEAVING, DONE }

    /** Reload benchmark ({@code autoreload=N}): timings of the finished reloads. */
    private static final List<Long> reloadTimes = new ArrayList<>();
    private static int reloadsLeft;
    private static long reloadStart;
    private static volatile long reloadDone;

    private static State state = State.IDLE;
    private static long stateSince;
    private static long connectAt;

    private JoinProbe() {}

    /** Called at the end of every client frame. */
    public static void frame(Minecraft minecraft) {
        if (!enabled()) return;
        long now = System.nanoTime();
        lastFrame = now;
        if (clientThread == null) {
            clientThread = Thread.currentThread();
            startWatchdog();
            if (config.getProperty("autojoin") != null || config.getProperty("autoworld") != null
                    || config.getProperty("autoscreen") != null || config.getProperty("autoreload") != null) setState(State.WAIT_MENU, now);
        }
        Screen screen = screen(minecraft);
        String name = screen == null ? (minecraft.level == null ? "-" : "Spiel") : screen.getClass().getSimpleName();
        if (!name.equals(screenName)) {
            screenName = name;
            event("Bildschirm " + name);
        }
        autoJoin(minecraft, screen, now);
    }

    private static void autoJoin(Minecraft minecraft, Screen screen, long now) {
        switch (state) {
            case WAIT_MENU -> {
                if (screen instanceof TitleScreen && !RocketStart.beforeMenu() && millis(now - stateSince) > 2000
                        && !dev.henny.rocketstart.reload.MenuFirst.backgroundBusy()) {
                    consumeConfig();
                    connectAt = now;
                    setState(State.CONNECTING, now);
                    String reloads = config.getProperty("autoreload");
                    if (reloads != null) {
                        reloadsLeft = Integer.parseInt(reloads.trim());
                        setState(State.RELOADING, now);
                        startReload(minecraft);
                        return;
                    }
                    if ("packs".equals(config.getProperty("autoscreen", "").trim())) {
                        event("Öffne Ressourcenpaket-Bildschirm");
                        setState(State.SCREEN_OPEN, now);
                        show(minecraft, new net.minecraft.client.gui.screens.packs.PackSelectionScreen(
                                minecraft.getResourcePackRepository(), repository -> show(minecraft, new TitleScreen()),
                                minecraft.getResourcePackDirectory(), Component.translatable("resourcePack.title")));
                        event("Ressourcenpaket-Bildschirm offen");
                        return;
                    }
                    String world = config.getProperty("autoworld");
                    if (world != null) {
                        event("Öffne Welt " + world.trim());
                        minecraft.createWorldOpenFlows().openWorld(world.trim(), () -> event("Welt konnte nicht geöffnet werden"));
                        return;
                    }
                    String host = config.getProperty("autojoin").trim();
                    event("Verbinde mit " + host);
                    ConnectScreen.startConnecting(screen, minecraft, ServerAddress.parseString(host),
                            new ServerData("RocketStart-Sonde", host, ServerData.Type.OTHER), false, null);
                } else if (!(screen instanceof TitleScreen)) {
                    stateSince = now;
                }
            }
            case CONNECTING -> {
                if (config.getProperty("autoworld") != null
                        && screen instanceof net.minecraft.client.gui.screens.BackupConfirmScreen backup) {
                    // Only for worlds the probe opened itself: continue without a backup, like "Skip and join".
                    event("Sicherungsdialog: ohne Sicherung fortfahren");
                    ((dev.henny.rocketstart.mixin.BackupConfirmScreenAccessor) backup).rocketstart$onProceed().proceed(false, false);
                } else if (minecraft.level != null && screen == null) {
                    event("In der Welt (Terrain geladen)");
                    setState(State.IN_GAME, now);
                } else if (millis(now - stateSince) > 180_000) {
                    event("Abbruch: nach 180 s nicht in der Welt");
                    leave(minecraft, now);
                }
            }
            case SCREEN_OPEN -> {
                long stay = Long.parseLong(config.getProperty("leaveAfterMs", "3000").trim());
                if (millis(now - stateSince) >= stay && screen != null) {
                    event("Schließe Ressourcenpaket-Bildschirm");
                    setState(State.LEAVING, now);
                    screen.onClose();
                }
            }
            case RELOADING -> {
                if (reloadStart != 0 && reloadDone != 0) {
                    long ms = millis(reloadDone - reloadStart);
                    reloadTimes.add(ms);
                    event("Reload " + reloadTimes.size() + " fertig nach " + ms + " ms");
                    reloadStart = 0;
                    reloadDone = 0;
                    stateSince = now;
                    if (--reloadsLeft <= 0) {
                        setState(State.DONE, now);
                        writeReport();
                        if (Boolean.parseBoolean(config.getProperty("quitAfter", "false").trim())) minecraft.stop();
                    }
                } else if (reloadStart == 0
                        && millis(now - stateSince) >= Long.parseLong(config.getProperty("reloadGapMs", "3000").trim())) {
                    startReload(minecraft);
                }
            }
            case IN_GAME -> {
                long stay = Long.parseLong(config.getProperty("leaveAfterMs", "3000").trim());
                if (millis(now - stateSince) >= stay) leave(minecraft, now);
            }
            case LEAVING -> {
                if (minecraft.level == null && (screen instanceof TitleScreen || millis(now - stateSince) > 20_000)) {
                    event("Server verlassen, zurück im Menü");
                    setState(State.DONE, now);
                    writeReport();
                    if (Boolean.parseBoolean(config.getProperty("quitAfter", "false").trim())) minecraft.stop();
                }
            }
            default -> { }
        }
    }

    /** Starts one reload; with {@code reloadToggle=<pack id>} that pack is switched on or off first. */
    private static void startReload(Minecraft minecraft) {
        String toggle = config.getProperty("reloadToggle");
        if (toggle != null) {
            net.minecraft.server.packs.repository.PackRepository repository = minecraft.getResourcePackRepository();
            List<String> selected = new ArrayList<>(repository.getSelectedIds());
            boolean removed = selected.remove(toggle.trim());
            if (!removed) selected.add(toggle.trim());
            repository.setSelected(selected);
            event((removed ? "Pack aus: " : "Pack an: ") + toggle.trim());
        }
        event("Starte Reload " + (reloadTimes.size() + 1));
        reloadDone = 0;
        reloadStart = System.nanoTime();
        minecraft.reloadResourcePacks().whenComplete((ignored, error) -> {
            if (error != null) event("Reload fehlgeschlagen: " + error);
            reloadDone = System.nanoTime();
        });
    }

    private static void leave(Minecraft minecraft, long now) {
        event("Verlasse den Server");
        setState(State.LEAVING, now);
        if (minecraft.level == null) return;
        minecraft.disconnectFromWorld(Component.translatable("menu.disconnect"));
    }

    // ---------------------------------------------------------------- watchdog

    private static void startWatchdog() {
        Thread thread = new Thread(JoinProbe::watch, "RocketStart-Sonde");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
        event("Sonde aktiv");
    }

    private static void watch() {
        while (true) {
            try {
                Thread.sleep(10);
                long last = lastFrame;
                if (millis(System.nanoTime() - last) < STALL_MS) continue;
                recordStall(last);
            } catch (InterruptedException interrupted) {
                return;
            } catch (Throwable error) {
                LOGGER.warn("[RocketStart] Sonde: Fehler im Wächter", error);
            }
        }
    }

    private static void recordStall(long frameBefore) throws InterruptedException {
        Thread thread = clientThread;
        String screenAtStart = screenName;
        long gcBefore = gcMillis();
        Map<String, Integer> stacks = new HashMap<>();
        Map<String, Integer> tops = new HashMap<>();
        Map<String, Integer> states = new HashMap<>();
        int samples = 0;
        while (lastFrame == frameBefore) {
            StackTraceElement[] trace = thread.getStackTrace();
            states.merge(thread.getState().name(), 1, Integer::sum);
            StringBuilder key = new StringBuilder();
            for (int i = 0; i < Math.min(STACK_DEPTH, trace.length); i++) key.append(trace[i]).append('\n');
            stacks.merge(key.toString(), 1, Integer::sum);
            tops.merge(firstInteresting(trace), 1, Integer::sum);
            samples++;
            Thread.sleep(SAMPLE_MS);
        }
        long duration = millis(lastFrame - frameBefore);
        if (duration < STALL_MS) return;
        Map<String, Object> stall = new LinkedHashMap<>();
        stall.put("beginnMs", millis(frameBefore - started));
        stall.put("nachVerbindenMs", connectAt == 0 ? null : millis(frameBefore - connectAt));
        stall.put("dauerMs", duration);
        stall.put("bildschirm", screenAtStart);
        stall.put("gcMs", gcMillis() - gcBefore);
        stall.put("proben", samples);
        stall.put("threadZustand", states);
        stall.put("haeufigsteFrames", top(tops, 8));
        stall.put("haeufigsteStacks", top(stacks, 3));
        synchronized (stalls) {
            stalls.add(stall);
        }
        if (duration >= 1000) {
            LOGGER.warn("[RocketStart] Sonde: Hänger {} ms auf {} (GC {} ms), meist in {}", duration, screenAtStart,
                    stall.get("gcMs"), top(tops, 3));
            // Passive mode: keep the report current, the game may be closed right after a bad freeze.
            writeReport();
        }
    }

    /** First frame outside the JDK, Mixin plumbing and LWJGL wrappers. */
    private static String firstInteresting(StackTraceElement[] trace) {
        for (StackTraceElement element : trace) {
            String cls = element.getClassName();
            if (cls.startsWith("java.") || cls.startsWith("jdk.") || cls.startsWith("sun.") || cls.startsWith("org.lwjgl.")
                    || cls.startsWith("com.llamalad7.") || cls.startsWith("org.spongepowered.")) continue;
            return cls + "." + element.getMethodName();
        }
        return trace.length == 0 ? "-" : trace[0].toString();
    }

    private static List<Map<String, Object>> top(Map<String, Integer> counts, int limit) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : entries.subList(0, Math.min(limit, entries.size()))) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("anzahl", entry.getValue());
            item.put("wo", entry.getKey());
            result.add(item);
        }
        return result;
    }

    private static long gcMillis() {
        long total = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) total += Math.max(0, bean.getCollectionTime());
        return total;
    }

    // ---------------------------------------------------------------- config & report

    private static boolean enabled() {
        Boolean value = enabled;
        if (value != null) return value;
        Path file = dir().resolve("probe.properties");
        boolean on = Files.isRegularFile(file);
        if (on) {
            try (InputStream in = Files.newInputStream(file)) {
                config.load(in);
            } catch (IOException error) {
                LOGGER.warn("[RocketStart] Sonde: probe.properties unlesbar", error);
            }
        }
        enabled = on;
        return on;
    }

    private static void consumeConfig() {
        try {
            Files.move(dir().resolve("probe.properties"), dir().resolve("probe.properties.done"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) {
            LOGGER.warn("[RocketStart] Sonde: probe.properties konnte nicht umbenannt werden", error);
        }
    }

    private static synchronized void writeReport() {
        Map<String, Object> report = new LinkedHashMap<>();
        synchronized (events) {
            report.put("ereignisse", new ArrayList<>(events));
        }
        report.put("reloadsMs", new ArrayList<>(reloadTimes));
        synchronized (stalls) {
            report.put("haenger", new ArrayList<>(stalls));
            long total = 0;
            long longest = 0;
            for (Map<String, Object> stall : stalls) {
                long duration = (Long) stall.get("dauerMs");
                total += duration;
                longest = Math.max(longest, duration);
            }
            report.put("haengerGesamtMs", total);
            report.put("laengsterHaengerMs", longest);
        }
        try (Writer out = Files.newBufferedWriter(dir().resolve("probe-report.json"), StandardCharsets.UTF_8)) {
            out.write(dev.henny.rocketstart.report.ReportJson.write(report));
        } catch (IOException | RuntimeException error) {
            LOGGER.warn("[RocketStart] Sonde: Bericht konnte nicht geschrieben werden", error);
        }
        LOGGER.info("[RocketStart] Sonde: Bericht geschrieben ({} Hänger, längster {} ms)", stalls.size(), report.get("laengsterHaengerMs"));
    }

    private static void event(String what) {
        String line = String.format("%8d ms  %s", millis(System.nanoTime() - started), what);
        synchronized (events) {
            events.add(line);
        }
        LOGGER.info("[RocketStart] Sonde: {}", what);
    }

    private static void setState(State next, long now) {
        state = next;
        stateSince = now;
    }

    private static void show(Minecraft minecraft, Screen next) {
        //? if >=26.2 {
        minecraft.gui.setScreen(next);
        //?} else {
        /*minecraft.setScreen(next);
        *///?}
    }

    private static Screen screen(Minecraft minecraft) {
        //? if >=26.2 {
        return minecraft.gui.screen();
        //?} else {
        /*return minecraft.screen;
        *///?}
    }

    private static Path dir() {
        return FabricLoader.getInstance().getGameDir().resolve("rocketstart");
    }

    private static long millis(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }
}
