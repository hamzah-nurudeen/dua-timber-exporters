package com.duatimber.io;

import com.duatimber.tally.TallyResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class OverweightReportWriterTest {

    @Test
    void writesAllWarningsAndSummaryInDeterministicOrderAndLeavesNoTempFiles(@TempDir Path tempDir)
            throws IOException {
        Path report = tempDir.resolve("nested/overweight-report.txt");
        TallyResult result = new TallyResult(
                Map.of("VESSEL_001", 100_000L, "VESSEL_002", 80_000L),
                3,
                List.of(
                        "Overweight: DUA001-01 on VESSEL_001, 28500 kg (domestic limit 28000)",
                        "Overweight: DUA001-02 on VESSEL_001, 26300 kg (export limit 26000)",
                        "Overweight: DUA002-01 on VESSEL_002, 26100 kg (export limit 26000)"
                ));

        OverweightReportWriter.write(report, result);

        List<String> lines = Files.readAllLines(report, StandardCharsets.UTF_8);
        assertEquals("Dua Timber Exporters - Complete Overweight Container Report", lines.get(0));
        assertEquals("Vessels loaded: 2", lines.get(1));
        assertEquals("Total weight: 180000 kg", lines.get(2));
        assertEquals("Overweight containers: 3", lines.get(3));
        assertEquals("Distinct overweight flags: 3", lines.get(4));
        assertEquals("", lines.get(5));
        assertEquals(result.warnings(), lines.subList(6, lines.size()));

        try (Stream<Path> entries = Files.list(report.getParent())) {
            assertEquals(List.of(report), entries.toList(), "no stray temp files should remain");
        }
    }

    @Test
    void writesExplicitNoneLineWhenNoContainersAreOverweight(@TempDir Path tempDir) throws IOException {
        Path report = tempDir.resolve("clean.txt");
        TallyResult result = new TallyResult(Map.of("VESSEL_001", 40_000L), 0, List.of());

        OverweightReportWriter.write(report, result);

        List<String> lines = Files.readAllLines(report, StandardCharsets.UTF_8);
        assertEquals("Overweight containers: 0", lines.get(3));
        assertEquals("No overweight containers found.", lines.get(6));
    }

    @Test
    void replacesExistingReportCleanly(@TempDir Path tempDir) throws IOException {
        Path report = tempDir.resolve("report.txt");
        Files.writeString(report, "stale report content\n", StandardCharsets.UTF_8);

        TallyResult updated = new TallyResult(
                Map.of("VESSEL_001", 29_000L),
                1,
                List.of("Overweight: DUA001-01 on VESSEL_001, 29000 kg (domestic limit 28000)"));

        OverweightReportWriter.write(report, updated);

        String content = Files.readString(report, StandardCharsets.UTF_8);
        assertFalse(content.contains("stale report content"));
        assertTrue(content.contains("DUA001-01"));
    }

    @Test
    void cleansUpTempFileWhenTargetIsADirectory(@TempDir Path tempDir) throws IOException {
        Path existingDir = tempDir.resolve("blocked-target");
        Files.createDirectory(existingDir);
        TallyResult result = new TallyResult(Map.of("VESSEL_001", 20_000L), 0, List.of());

        assertThrows(IOException.class, () -> OverweightReportWriter.write(existingDir, result));

        try (Stream<Path> entries = Files.list(tempDir)) {
            assertEquals(List.of(existingDir), entries.toList(), "temp file must be deleted on failure");
        }
    }
}
