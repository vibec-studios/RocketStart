package dev.henny.rocketstart.countdown;

import dev.henny.rocketstart.RocketStart;
import java.lang.management.ManagementFactory;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Countdown: the launcher pre-starts the instance, which loads through Fabric and the vanilla bootstrap
 * and then waits before the window for the real session arguments.
 */
public final class Countdown {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    /** Exit status when standby was requested but cannot be offered; the launcher should start normally. */
    public static final int EXIT_UNAVAILABLE = 75;
    private static final LongSupplier UPTIME = () -> ManagementFactory.getRuntimeMXBean().getUptime();
    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private static volatile Path handshakeFile;
    private static volatile StandbyServer server;
    private static volatile StandbySession session;
    private static volatile boolean fabricArgsUpdated;
    private static volatile long menuAfterGoMs = -1L;

    private Countdown() {}

    @FunctionalInterface
    public interface Preparer<T> {
        T prepare(List<String> args) throws Rejection;
    }

    /** Refuses a start signal; the instance keeps waiting for a corrected one. */
    public static final class Rejection extends Exception {
        private final String code;

        public Rejection(String code, String detail) {
            super(detail, null, false, false);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private static String handshakeProperty() {
        String value = System.getProperty("rocketstart.standby");
        return value == null || value.isBlank() ? null : value;
    }

    private static boolean featureEnabled() {
        return RocketStart.enabled() && !"false".equalsIgnoreCase(System.getProperty("rocketstart.countdown"));
    }

    /** Called at the start of {@code Main.main}. */
    public static void begin(String[] mainArgs) {
        String property = handshakeProperty();
        if (property == null || server != null) return;
        Path file;
        try {
            file = Path.of(property);
        } catch (InvalidPathException invalid) {
            LOGGER.warn("[RocketStart] Countdown: ungültiger Pfad in -Drocketstart.standby; die Instanz beendet sich");
            System.exit(EXIT_UNAVAILABLE);
            return;
        }
        if (!featureEnabled()) {
            LOGGER.warn("[RocketStart] Countdown ist abgeschaltet, aber ein Standby wurde angefordert; die Instanz beendet sich, damit der Launcher normal starten kann");
            unavailable(file, "disabled");
            return;
        }
        try {
            StandbyServer created = new StandbyServer(file, StandbyProtocol.newToken(new SecureRandom()),
                    ProcessHandle.current().pid(), Countdown::exitWaiting, UPTIME);
            created.start();
            handshakeFile = file;
            server = created;
            session = new StandbySession(created, List.of(mainArgs));
            LOGGER.info("[RocketStart] Countdown: Standby aktiv auf 127.0.0.1:{}, Handshake-Datei geschrieben", created.port());
            watchTimeout(created);
            watchParent(created);
        } catch (Exception | LinkageError failure) {
            LOGGER.warn("[RocketStart] Countdown-Standby konnte nicht eingerichtet werden; die Instanz beendet sich, damit der Launcher normal starten kann", failure);
            unavailable(file, "failed");
        }
    }

    private static void unavailable(Path file, String phase) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("protocol", StandbyProtocol.VERSION);
        content.put("pid", ProcessHandle.current().pid());
        content.put("phase", phase);
        try {
            HandshakeFile.write(file, content);
        } catch (Exception ignored) {
            // The exit status alone tells the launcher to start normally.
        }
        System.exit(EXIT_UNAVAILABLE);
    }

    private static void exitWaiting(String reason) {
        LOGGER.info("[RocketStart] Countdown: wartende Instanz wird beendet ({})", reason);
        System.exit(0);
    }

    private static void watchTimeout(StandbyServer target) {
        double minutes = 30.0;
        String raw = System.getProperty("rocketstart.standbyTimeoutMinutes");
        if (raw != null && !raw.isBlank()) {
            try {
                minutes = Double.parseDouble(raw.trim());
            } catch (NumberFormatException invalid) {
                LOGGER.warn("[RocketStart] Countdown: -Drocketstart.standbyTimeoutMinutes ist keine Zahl, verwende 30 Minuten");
            }
        }
        if (!(minutes > 0)) return;
        long millis = (long) (minutes * 60_000.0);
        String label = String.format(Locale.ROOT, "%.4g", minutes);
        Thread timer = new Thread(() -> {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException interrupted) {
                return;
            }
            target.terminate("Zeitlimit von " + label + " min abgelaufen");
        }, "RocketStart-Countdown-Zeitlimit");
        timer.setDaemon(true);
        timer.start();
    }

    private static void watchParent(StandbyServer target) {
        String raw = System.getProperty("rocketstart.standbyParentPid");
        if (raw == null || raw.isBlank()) return;
        long pid;
        try {
            pid = Long.parseLong(raw.trim());
        } catch (NumberFormatException invalid) {
            LOGGER.warn("[RocketStart] Countdown: -Drocketstart.standbyParentPid ist keine Prozess-ID, Überwachung aus");
            return;
        }
        Optional<ProcessHandle> parent = ProcessHandle.of(pid);
        if (parent.isEmpty() || !parent.get().isAlive()) {
            target.terminate("Launcher-Prozess nicht gefunden");
            return;
        }
        parent.get().onExit().thenRun(() -> target.terminate("Launcher-Prozess beendet"));
    }

    /**
     * Called in {@code Main.main} after the bootstrap and before the arguments are read. Blocks until the
     * start signal and returns the prepared arguments, or null when no standby is active.
     */
    public static <T> T awaitStart(Preparer<T> preparer) {
        StandbySession current = session;
        if (current == null) return null;
        RocketStart.mark("Countdown bereit, warte auf Startsignal");
        T result;
        try {
            result = current.await(preparer, true);
        } catch (InterruptedException | RuntimeException failure) {
            // Never continue with the placeholder session.
            LOGGER.error("[RocketStart] Countdown: Warten auf das Startsignal fehlgeschlagen ({}); die Instanz beendet sich",
                    failure.getClass().getSimpleName());
            HandshakeFile.deleteQuietly(handshakeFile);
            System.exit(EXIT_UNAVAILABLE);
            return null;
        }
        if (current.earlyGo()) {
            LOGGER.info("[RocketStart] Countdown: Startsignal kam während des Ladens, Fenster öffnet sofort");
        } else {
            LOGGER.info("[RocketStart] Countdown: Startsignal nach {} ms Wartezeit erhalten", current.waitMs());
        }
        fabricArgsUpdated = FabricLaunchArguments.update(current.takeResolvedArgs());
        return result;
    }

    /** Called once when the main menu is usable. */
    public static void menuShown() {
        StandbySession current = session;
        if (current == null || current.goNanos() == 0L || menuAfterGoMs >= 0L) return;
        menuAfterGoMs = (System.nanoTime() - current.goNanos()) / 1_000_000L;
        LOGGER.info("[RocketStart] Hauptmenü bereit nach {} ms ab Startsignal", menuAfterGoMs);
    }

    public static Map<String, Object> reportSection() {
        Map<String, Object> report = new LinkedHashMap<>();
        StandbyServer currentServer = server;
        StandbySession current = session;
        report.put("aktiv", currentServer != null);
        if (currentServer == null || current == null) return report;
        report.put("phase", currentServer.phase().wire);
        long ready = currentServer.readyUptimeMs();
        if (ready >= 0) report.put("bereitNachMs", ready);
        if (current.waitMs() >= 0) report.put("wartezeitMs", current.waitMs());
        report.put("startsignalWährendLaden", current.earlyGo());
        if (current.gcFreedBytes() >= 0) report.put("gcFreigegebenMiB", current.gcFreedBytes() / (1024 * 1024));
        if (current.mode() != null) report.put("argumentModus", current.mode().name().toLowerCase(Locale.ROOT));
        report.put("abgelehnteStartsignale", current.rejected());
        report.put("fabricArgumenteAktualisiert", fabricArgsUpdated);
        if (menuAfterGoMs >= 0) report.put("hauptmenüAbStartsignalMs", menuAfterGoMs);
        return report;
    }

    static void warnRejected(String code, String detail) {
        // Detail holds option names only, never values.
        LOGGER.warn("[RocketStart] Countdown: Startsignal abgelehnt ({}: {}), warte weiter", code, detail);
    }

    static void warnOnce(String message, Throwable failure) {
        if (!WARNED.compareAndSet(false, true)) return;
        if (failure == null) {
            LOGGER.warn("[RocketStart] Countdown: {}", message);
        } else {
            LOGGER.warn("[RocketStart] Countdown: {}", message, failure);
        }
    }
}
