package dev.henny.rocketstart.report;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class ReportFiles {
    static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSS");
    static final Pattern HISTORY_NAME = Pattern.compile("\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}-\\d{3}\\.json");

    private ReportFiles() {}

    /** Writes {@code report.json} and a timestamped copy under {@code reports/}, keeping the newest {@code keep} copies. */
    static Path write(Path dir, String json, LocalDateTime now, int keep) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        writeAtomically(dir.resolve("report.json"), bytes);
        Path history = dir.resolve("reports").resolve(STAMP.format(now) + ".json");
        writeAtomically(history, bytes);
        prune(history.getParent(), keep);
        return history;
    }

    static void prune(Path history, int keep) throws IOException {
        List<Path> reports;
        try (Stream<Path> files = Files.list(history)) {
            // Only files we named ourselves; the fixed-width timestamp sorts chronologically.
            reports = files.filter(file -> HISTORY_NAME.matcher(file.getFileName().toString()).matches())
                    .filter(Files::isRegularFile)
                    .sorted(Comparator.comparing((Path file) -> file.getFileName().toString()).reversed())
                    .toList();
        }
        for (int i = keep; i < reports.size(); i++) {
            try {
                Files.deleteIfExists(reports.get(i));
            } catch (IOException error) {
                StartReport.LOGGER.debug("[RocketStart] Alter Startbericht {} konnte nicht gelöscht werden", reports.get(i), error);
            }
        }
    }

    private static void writeAtomically(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Path staged = Files.createTempFile(target.getParent(), "report-", ".tmp");
        try {
            Files.write(staged, bytes);
            try {
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException error) {
                Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
