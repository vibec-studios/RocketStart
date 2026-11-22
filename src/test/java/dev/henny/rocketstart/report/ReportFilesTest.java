package dev.henny.rocketstart.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReportFilesTest {
    @TempDir
    Path dir;

    @Test
    void writesLatestReportAndKeepsTheNewestTenCopies() throws IOException {
        LocalDateTime start = LocalDateTime.of(2026, 11, 22, 10, 0);
        Path history = dir.resolve("reports");
        Files.createDirectories(history);
        Path foreign = Files.writeString(history.resolve("notes.json"), "{}");

        for (int i = 0; i < 12; i++) {
            ReportFiles.write(dir, "{\"run\": " + i + "}", start.plusMinutes(i), 10);
        }

        assertEquals("{\"run\": 11}", Files.readString(dir.resolve("report.json")));
        List<String> kept = names(history);
        assertEquals(11, kept.size(), kept::toString);
        assertTrue(kept.contains("notes.json"), "foreign files stay");
        assertTrue(Files.exists(foreign));
        assertTrue(kept.contains("2026-11-22_10-11-00-000.json"));
        assertTrue(kept.contains("2026-11-22_10-02-00-000.json"));
        assertFalse(kept.contains("2026-11-22_10-01-00-000.json"));
        assertFalse(kept.contains("2026-11-22_10-00-00-000.json"));
        assertEquals("{\"run\": 11}", Files.readString(history.resolve("2026-11-22_10-11-00-000.json")));
        assertTrue(names(dir).stream().noneMatch(name -> name.endsWith(".tmp")));
    }

    @Test
    void pruneOrdersByTimestampNotByWriteOrder() throws IOException {
        Path history = Files.createDirectories(dir.resolve("reports"));
        for (String name : List.of("2026-12-01_00-00-00-000.json", "2025-01-01_00-00-00-000.json", "2026-06-01_00-00-00-000.json")) {
            Files.writeString(history.resolve(name), "{}");
        }
        ReportFiles.prune(history, 2);
        assertEquals(List.of("2026-06-01_00-00-00-000.json", "2026-12-01_00-00-00-000.json"), names(history));
    }

    private static List<String> names(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }
}
