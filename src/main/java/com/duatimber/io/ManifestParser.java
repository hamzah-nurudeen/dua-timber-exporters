package com.duatimber.io;

import com.duatimber.domain.Consignment;

import java.nio.file.Path;

/**
 * Parses a single CSV manifest line into a typed {@link Consignment}.
 * Rejects malformed rows and unknown consignment types loudly rather than dropping them.
 */
public final class ManifestParser {

    private ManifestParser() {}

    public static Consignment parseLine(Path file, int lineNumber, String line) throws ManifestException {
        String sanitized = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
        String[] parts = sanitized.split(",", -1);
        if (parts.length != 4) {
            throw new ManifestException(file, lineNumber,
                    "expected 4 comma-separated fields but found " + parts.length);
        }

        String vessel = parts[0];
        String containerId = parts[1];
        String type = parts[2];
        String rawWeight = parts[3];

        if (vessel.isBlank()) {
            throw new ManifestException(file, lineNumber, "blank vessel name");
        }
        if (containerId.isBlank()) {
            throw new ManifestException(file, lineNumber, "blank container ID");
        }

        long weightKg;
        try {
            weightKg = Long.parseLong(rawWeight);
        } catch (NumberFormatException e) {
            throw new ManifestException(file, lineNumber, "invalid weight '" + rawWeight + "'", e);
        }
        if (weightKg < 0) {
            throw new ManifestException(file, lineNumber, "negative weight " + weightKg);
        }

        return switch (type) {
            case Consignment.DOMESTIC_CODE -> new Consignment.Domestic(vessel, containerId, weightKg);
            case Consignment.EXPORT_CODE -> new Consignment.Export(vessel, containerId, weightKg);
            default -> throw new ManifestException(file, lineNumber,
                    "unknown consignment type '" + type + "'");
        };
    }
}
