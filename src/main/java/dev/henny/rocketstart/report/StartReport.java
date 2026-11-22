package dev.henny.rocketstart.report;

import dev.henny.rocketstart.RocketStart;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Collects phase marks during startup and writes {@code rocketstart/report.json} once the main menu is shown.
 * Kept free of heavy dependencies so that recording marks on the main thread stays cheap.
 */
public final class StartReport {
    static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    static final String JVM_START = "JVM-Start";
    static final int KEEP_REPORTS = 10;

    private static final Map<String, Long> MARKS = new LinkedHashMap<>();
    private static final Map<String, Supplier<Map<String, Object>>> SECTIONS = new LinkedHashMap<>();
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private StartReport() {}

    public static boolean enabled() {
        return RocketStart.enabled() && !"false".equalsIgnoreCase(System.getProperty("rocketstart.report"));
    }

    /**
     * Registers an additional report section. The supplier runs on the report thread after the main menu is shown;
     * a failing supplier only replaces its own section with an error entry.
     */
    public static void section(String name, Supplier<Map<String, Object>> supplier) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(supplier, "supplier");
        synchronized (SECTIONS) {
            SECTIONS.put(name, supplier);
        }
    }

    public static void mark(String phase, long uptimeMillis) {
        synchronized (MARKS) {
            String key = phase;
            for (int i = 2; MARKS.containsKey(key); i++) key = phase + " #" + i;
            MARKS.put(key, uptimeMillis);
        }
    }

    public static Map<String, Long> marks() {
        synchronized (MARKS) {
            return new LinkedHashMap<>(MARKS);
        }
    }

    /** Starts writing the report in the background; the future always completes normally. */
    public static CompletableFuture<Void> writeAfterMenu() {
        if (!enabled() || !STARTED.compareAndSet(false, true)) return CompletableFuture.completedFuture(null);

        CompletableFuture<Void> finished = new CompletableFuture<>();
        try {
            // Snapshot JVM counters on the calling thread so the report thread's own class loading is not counted.
            Object runtime = runtimeSnapshot();
            Map<String, Long> marks = marks();
            Map<String, Supplier<Map<String, Object>>> sections;
            synchronized (SECTIONS) {
                sections = new LinkedHashMap<>(SECTIONS);
            }
            Thread thread = new Thread(() -> {
                try {
                    Path gameDir = FabricLoader.getInstance().getGameDir();
                    write(gameDir, marks, runtime, sections);
                } catch (Throwable error) {
                    LOGGER.warn("[RocketStart] Startbericht konnte nicht geschrieben werden", error);
                } finally {
                    finished.complete(null);
                }
            }, "RocketStart-Startbericht");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.start();
        } catch (Throwable error) {
            LOGGER.warn("[RocketStart] Startbericht konnte nicht gestartet werden", error);
            finished.complete(null);
        }
        return finished;
    }

    private static Object runtimeSnapshot() {
        try {
            return SystemProbe.runtimeCounters();
        } catch (Throwable error) {
            return Map.of("error", error.toString());
        }
    }

    private static void write(Path gameDir, Map<String, Long> marks, Object runtime,
            Map<String, Supplier<Map<String, Object>>> sections) throws Exception {
        Map<String, Supplier<?>> parts = new LinkedHashMap<>();
        parts.put("versions", SystemProbe::versions);
        parts.put("java", SystemProbe::java);
        parts.put("os", SystemProbe::os);
        parts.put("hardware", SystemProbe::hardware);
        parts.put("mods", SystemProbe::mods);
        parts.put("jvm", SystemProbe::jvm);
        parts.put("disk", () -> SystemProbe.disk(gameDir));
        ZonedDateTime now = ZonedDateTime.now();
        Map<String, Object> report = assemble(now, marks, runtime, parts, sections);

        Path dir = gameDir.resolve("rocketstart");
        ReportFiles.write(dir, ReportJson.write(report), now.toLocalDateTime(), KEEP_REPORTS);
        LOGGER.info("{}, gespeichert in rocketstart/report.json", summary(marks));
    }

    static Map<String, Object> assemble(ZonedDateTime created, Map<String, Long> marks, Object runtime,
            Map<String, Supplier<?>> parts, Map<String, Supplier<Map<String, Object>>> sections) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", 1);
        report.put("created", created.toOffsetDateTime().toString());
        for (var part : parts.entrySet()) report.put(part.getKey(), guarded(part.getKey(), part.getValue()));
        report.put("marks", new LinkedHashMap<>(marks));
        report.put("phases", phases(marks));
        Long menu = menuMillis(marks);
        if (menu != null) report.put("menuMs", menu);
        report.put("runtime", runtime);
        Map<String, Object> extra = new LinkedHashMap<>();
        for (var section : sections.entrySet()) extra.put(section.getKey(), guarded(section.getKey(), section.getValue()));
        report.put("sections", extra);
        return report;
    }

    /** Durations between consecutive marks in chronological order, starting at JVM start. */
    static Map<String, Long> phases(Map<String, Long> marks) {
        List<Map.Entry<String, Long>> ordered = new ArrayList<>(marks.entrySet());
        ordered.sort(Map.Entry.comparingByValue());
        Map<String, Long> phases = new LinkedHashMap<>();
        String previous = JVM_START;
        long previousTime = 0L;
        for (var mark : ordered) {
            phases.put(previous + " → " + mark.getKey(), mark.getValue() - previousTime);
            previous = mark.getKey();
            previousTime = mark.getValue();
        }
        return phases;
    }

    static String summary(Map<String, Long> marks) {
        List<Map.Entry<String, Long>> ordered = new ArrayList<>(marks.entrySet());
        ordered.sort(Map.Entry.comparingByValue());
        StringBuilder line = new StringBuilder("[RocketStart] Startbericht: ");
        Long menu = menuMillis(marks);
        line.append(menu != null ? "Hauptmenü nach " + seconds(menu) : "kein Hauptmenü");
        line.append(" (");
        long previous = 0L;
        for (int i = 0; i < ordered.size(); i++) {
            var mark = ordered.get(i);
            if (i > 0) line.append(" · ");
            line.append(mark.getKey()).append(' ').append(i == 0 ? "" : "+").append(seconds(mark.getValue() - previous));
            previous = mark.getValue();
        }
        return line.append(')').toString();
    }

    private static Long menuMillis(Map<String, Long> marks) {
        return marks.get("Hauptmenü bereit");
    }

    private static String seconds(long millis) {
        return String.format(Locale.GERMANY, "%.1f s", millis / 1000.0);
    }

    static Object guarded(String name, Supplier<?> supplier) {
        try {
            // Convert eagerly so that a broken value only affects its own section.
            return ReportJson.toJson(supplier.get());
        } catch (Throwable error) {
            LOGGER.warn("[RocketStart] Startbericht-Abschnitt {} fehlgeschlagen: {}", name, error.toString());
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("error", error.toString());
            return failed;
        }
    }
}
