package com.duatimber.io;

import com.duatimber.tally.TallyResult;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/**
 * Writes the complete list of overweight container flags to a UTF-8 text report.
 *
 * Uses a write-to-temp-then-move pattern in the target directory so dock clerks
 * never observe a half-written report if the process is interrupted mid-write.
 */
public final class OverweightReportWriter {

    private OverweightReportWriter() {}

    public static void write(Path destination, TallyResult result) throws IOException {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(result, "result");

        Path normalized = destination.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path tempDir = parent != null ? parent : Path.of(".");
        Path tempFile = Files.createTempFile(tempDir, ".overweight-report-", ".tmp");
        try {
            try (BufferedWriter writer = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
                writer.write("Dua Timber Exporters - Complete Overweight Container Report");
                writer.newLine();
                writer.write("Vessels loaded: " + result.vesselTotals().size());
                writer.newLine();
                writer.write("Total weight: " + result.grandTotal() + " kg");
                writer.newLine();
                writer.write("Overweight containers: " + result.overweightContainers());
                writer.newLine();
                writer.write("Distinct overweight flags: " + result.warnings().size());
                writer.newLine();
                writer.newLine();

                if (result.warnings().isEmpty()) {
                    writer.write("No overweight containers found.");
                    writer.newLine();
                } else {
                    for (String warning : result.warnings()) {
                        writer.write(warning);
                        writer.newLine();
                    }
                }
            }

            moveIntoPlace(tempFile, normalized);
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException cleanupEx) {
                e.addSuppressed(cleanupEx);
            }
            throw e;
        }
    }

    private static void moveIntoPlace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
