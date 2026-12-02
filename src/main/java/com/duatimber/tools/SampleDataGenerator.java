package com.duatimber.tools;

import com.duatimber.domain.Consignment;
import com.duatimber.domain.WeightRules;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

/**
 * Deterministic sample manifest generator (seed 42) and EXPECTED.txt answer-key writer.
 */
public final class SampleDataGenerator {

    public static final int DEFAULT_FILES = 150;
    public static final int DEFAULT_RECORDS_PER_FILE = 60;
    private static final long RANDOM_SEED = 42L;
    private static final int MIN_WEIGHT_KG = 16_000;
    // Exclusive upper bound for Random.nextInt: generates weights in [16_000, 26_599] kg.
    private static final int WEIGHT_EXCLUSIVE_BOUND_KG = 10_600;

    private SampleDataGenerator() {}

    public static void generate(Path dataDir, PrintStream out) throws IOException {
        Files.createDirectories(dataDir);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dataDir, "*.log")) {
            for (Path p : ds) {
                Files.delete(p);
            }
        }

        Random rnd = new Random(RANDOM_SEED);
        long expectedGrand = 0;
        long expectedOverweight = 0;
        Set<String> expectedWarnings = new HashSet<>();

        for (int i = 0; i < DEFAULT_FILES; i++) {
            StringBuilder sb = new StringBuilder();
            String vessel = String.format("VESSEL_%03d", i + 1);
            for (int j = 0; j < DEFAULT_RECORDS_PER_FILE; j++) {
                String container = String.format("DUA%03d-%02d", i + 1, j + 1);
                boolean export = rnd.nextBoolean();
                long kg = MIN_WEIGHT_KG + rnd.nextInt(WEIGHT_EXCLUSIVE_BOUND_KG);
                String typeCode = export ? Consignment.EXPORT_CODE : Consignment.DOMESTIC_CODE;
                Consignment consignment = export
                        ? new Consignment.Export(vessel, container, kg)
                        : new Consignment.Domestic(vessel, container, kg);

                sb.append(vessel).append(',')
                        .append(container).append(',')
                        .append(typeCode).append(',')
                        .append(kg).append('\n');

                expectedGrand += kg;
                if (WeightRules.isOverweight(consignment)) {
                    expectedOverweight++;
                    expectedWarnings.add(WeightRules.warningMessage(consignment));
                }
            }
            Files.writeString(
                    dataDir.resolve(vessel + "_manifest.log"),
                    sb.toString(),
                    StandardCharsets.UTF_8);
        }

        Files.writeString(
                dataDir.resolve("EXPECTED.txt"),
                expectedGrand + "," + expectedOverweight + "," + expectedWarnings.size() + "\n",
                StandardCharsets.UTF_8);

        out.println("Generated " + DEFAULT_FILES + " files. Expected: grand total " + expectedGrand
                + ", overweight containers " + expectedOverweight + ", "
                + expectedWarnings.size() + " overweight flags.");
    }
}
