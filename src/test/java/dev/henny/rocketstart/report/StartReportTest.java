package dev.henny.rocketstart.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class StartReportTest {
    private static Map<String, Long> marks() {
        Map<String, Long> marks = new LinkedHashMap<>();
        marks.put("Client-Start", 3_100L);
        marks.put("Vanilla-Bootstrap gestartet", 3_200L);
        marks.put("Vanilla-Bootstrap fertig", 11_000L);
        marks.put("Client initialisiert", 18_000L);
        marks.put("Hauptmenü bereit", 24_200L);
        return marks;
    }

    @Test
    void computesPhasesInChronologicalOrder() {
        Map<String, Long> marks = new LinkedHashMap<>();
        marks.put("B", 500L);
        marks.put("A", 200L);
        Map<String, Long> phases = StartReport.phases(marks);
        assertEquals(List.of("JVM-Start → A", "A → B"), List.copyOf(phases.keySet()));
        assertEquals(List.of(200L, 300L), List.copyOf(phases.values()));
    }

    @Test
    void summarisesPhasesInSeconds() {
        assertEquals("[RocketStart] Startbericht: Hauptmenü nach 24,2 s (Client-Start 3,1 s · Vanilla-Bootstrap gestartet +0,1 s"
                + " · Vanilla-Bootstrap fertig +7,8 s · Client initialisiert +7,0 s · Hauptmenü bereit +6,2 s)",
                StartReport.summary(marks()));
    }

    @Test
    void writesValidJsonAndIsolatesFailingSections() {
        Map<String, Supplier<?>> parts = new LinkedHashMap<>();
        parts.put("os", () -> Map.of("name", "Testix"));
        parts.put("hardware", () -> {
            throw new IllegalStateException("no cpu");
        });
        Map<String, Supplier<Map<String, Object>>> sections = new LinkedHashMap<>();
        sections.put("classCache", () -> {
            Map<String, Object> section = new LinkedHashMap<>();
            section.put("hits", 12);
            section.put("ratio", Double.NaN);
            section.put("path", Path.of("cache", "classes.bin"));
            section.put("nested", List.of(Map.of("a", true), new int[] {1, 2}));
            section.put("missing", null);
            return section;
        });
        sections.put("broken", () -> {
            throw new UnsupportedOperationException("kaputt");
        });

        Map<String, Object> report = StartReport.assemble(ZonedDateTime.of(2026, 11, 22, 14, 3, 5, 0, ZoneOffset.UTC),
                marks(), Map.of("classes", Map.of("loaded", 35_173)), parts, sections);
        JsonObject json = JsonParser.parseString(ReportJson.write(report)).getAsJsonObject();

        assertEquals("2026-11-22T14:03:05Z", json.get("created").getAsString());
        assertEquals("Testix", json.getAsJsonObject("os").get("name").getAsString());
        assertTrue(json.getAsJsonObject("hardware").get("error").getAsString().contains("no cpu"));
        assertEquals(24_200L, json.get("menuMs").getAsLong());
        assertEquals(3_100L, json.getAsJsonObject("marks").get("Client-Start").getAsLong());
        assertEquals(7_800L, json.getAsJsonObject("phases").get("Vanilla-Bootstrap gestartet → Vanilla-Bootstrap fertig").getAsLong());
        assertEquals(35_173, json.getAsJsonObject("runtime").getAsJsonObject("classes").get("loaded").getAsInt());

        JsonObject cache = json.getAsJsonObject("sections").getAsJsonObject("classCache");
        assertEquals(12, cache.get("hits").getAsInt());
        assertEquals("NaN", cache.get("ratio").getAsString());
        assertEquals(Path.of("cache", "classes.bin").toString(), cache.get("path").getAsString());
        assertEquals(2, cache.getAsJsonArray("nested").get(1).getAsJsonArray().get(1).getAsInt());
        assertTrue(cache.get("missing").isJsonNull());
        assertTrue(json.getAsJsonObject("sections").getAsJsonObject("broken").get("error").getAsString().contains("kaputt"));
    }

    @Test
    void numbersRepeatedMarks() {
        StartReport.mark("Testphase-Wiederholung", 1L);
        StartReport.mark("Testphase-Wiederholung", 2L);
        Map<String, Long> marks = StartReport.marks();
        assertEquals(1L, marks.get("Testphase-Wiederholung"));
        assertEquals(2L, marks.get("Testphase-Wiederholung #2"));
    }
}
