package com.duatimber.cli;

import com.duatimber.tools.StressHarness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TallyRunnerTest {

    @Test
    void parsesValidRunOptions() {
        TallyRunner.RunOptions opts = TallyRunner.parseOptions(
                new String[]{"run", "custom_dir", "--report", "out.txt", "--threads", "4", "--timeout", "30"},
                1);

        assertEquals(Path.of("custom_dir"), opts.dataDir());
        assertEquals(Path.of("out.txt"), opts.reportPath());
        assertEquals(4, opts.threads());
        assertEquals(Duration.ofSeconds(30), opts.timeout());
    }

    @Test
    void rejectsMissingReportValueBadNumbersAndUnknownFlags() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int codeMissingReport = TallyRunner.run(
                new String[]{"run", "--report"}, 1, printStream(out), printStream(err));
        assertEquals(1, codeMissingReport);
        assertTrue(out.toString(StandardCharsets.UTF_8).isEmpty());
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("--report requires a value"));

        err.reset();
        int codeBadThreads = TallyRunner.run(
                new String[]{"run", "--threads", "zero"}, 1, printStream(out), printStream(err));
        assertEquals(1, codeBadThreads);
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("--threads must be a positive integer"));

        err.reset();
        int codeNonPositiveThreads = TallyRunner.run(
                new String[]{"run", "--threads", "0"}, 1, printStream(out), printStream(err));
        assertEquals(1, codeNonPositiveThreads);
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("--threads must be >= 1"));

        err.reset();
        int codeUnknownFlag = TallyRunner.run(
                new String[]{"run", "--bogus"}, 1, printStream(out), printStream(err));
        assertEquals(1, codeUnknownFlag);
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("unknown option '--bogus'"));
    }

    @Test
    void runsSuccessfullyOnTempDirectoryAndExportsFullReport(@TempDir Path tempDir) throws IOException {
        Path manifests = tempDir.resolve("manifests");
        Files.createDirectories(manifests);
        Files.writeString(manifests.resolve("VESSEL_001_manifest.log"), String.join("\n",
                "VESSEL_001,DUA001-01,DOMESTIC,28500",
                "VESSEL_001,DUA001-02,EXPORT,26100",
                "VESSEL_001,DUA001-03,EXPORT,20000") + "\n", StandardCharsets.UTF_8);

        Path report = tempDir.resolve("report.txt");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int code = TallyRunner.run(
                new String[]{"run", manifests.toString(), "--report", report.toString(), "--threads", "2"},
                1, printStream(out), printStream(err));

        assertEquals(0, code);
        String stdout = out.toString(StandardCharsets.UTF_8);
        assertTrue(stdout.contains("1 vessels loaded, 74600 kg in total."));
        assertTrue(stdout.contains("2 containers over their legal limit, for example:"));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("Complete overweight report written to"));

        List<String> reportLines = Files.readAllLines(report, StandardCharsets.UTF_8);
        assertTrue(reportLines.contains("Overweight: DUA001-01 on VESSEL_001, 28500 kg (domestic limit 28000)"));
        assertTrue(reportLines.contains("Overweight: DUA001-02 on VESSEL_001, 26100 kg (export limit 26000)"));
    }

    @Test
    void abortsLoudlyWithNoStdoutAndNoReportOnBadManifest(@TempDir Path tempDir) throws IOException {
        Path manifests = tempDir.resolve("manifests");
        Files.createDirectories(manifests);
        Files.writeString(manifests.resolve("VESSEL_001_manifest.log"),
                "VESSEL_001,DUA001-01,TRANSHIPMENT,24000\n", StandardCharsets.UTF_8);

        Path report = tempDir.resolve("should-not-exist.txt");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int code = TallyRunner.run(
                new String[]{"run", manifests.toString(), "--report", report.toString()},
                1, printStream(out), printStream(err));

        assertEquals(1, code);
        assertTrue(out.toString(StandardCharsets.UTF_8).isEmpty(), "must not print partial totals");
        assertFalse(Files.exists(report), "must not create report file on failure");
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("TRANSHIPMENT"));
    }

    @Test
    void handlesEmptyDirectoryCleanly(@TempDir Path tempDir) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int code = TallyRunner.run(
                new String[]{"run", tempDir.toString()}, 1, printStream(out), printStream(err));

        assertEquals(0, code);
        String stdout = out.toString(StandardCharsets.UTF_8);
        assertTrue(stdout.contains("0 vessels loaded, 0 kg in total."));
        assertTrue(stdout.contains("0 containers over their legal limit, for example:"));
        assertTrue(err.toString(StandardCharsets.UTF_8).isEmpty());
    }

    @Test
    void reportsConcreteIoTypeAndCauseChainOnErrors(@TempDir Path tempDir) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        Path missingDir = tempDir.resolve("missing");
        int missingCode = TallyRunner.run(
                new String[]{"run", missingDir.toString()}, 1, printStream(out), printStream(err));
        assertEquals(1, missingCode);
        assertTrue(out.toString(StandardCharsets.UTF_8).isEmpty());
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("NoSuchFileException"));

        Path badWeightDir = tempDir.resolve("bad-weight");
        Files.createDirectories(badWeightDir);
        Files.writeString(badWeightDir.resolve("VESSEL_001_manifest.log"),
                "VESSEL_001,DUA001-01,EXPORT,not_a_number\n", StandardCharsets.UTF_8);

        out.reset();
        err.reset();
        int parseCode = TallyRunner.run(
                new String[]{"run", badWeightDir.toString()}, 1, printStream(out), printStream(err));
        assertEquals(1, parseCode);
        String stderr = err.toString(StandardCharsets.UTF_8);
        assertTrue(stderr.contains("invalid weight 'not_a_number'"));
        assertTrue(stderr.contains("caused by NumberFormatException"));
    }

    @Test
    void stressHarnessValidatesArgumentsAndRunsOnTempFixture(@TempDir Path tempDir) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        assertEquals(1, StressHarness.run(
                new String[]{"stress", "not_a_number"}, tempDir, printStream(out), printStream(err)));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("runs must be a positive integer"));

        Files.writeString(tempDir.resolve("VESSEL_001_manifest.log"),
                "VESSEL_001,DUA001-01,EXPORT,26500\n", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("EXPECTED.txt"), "26500,1,1\n", StandardCharsets.UTF_8);

        out.reset();
        err.reset();
        assertEquals(0, StressHarness.run(
                new String[]{"stress", "5", "2"}, tempDir, printStream(out), printStream(err)));
        String output = out.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("0 wrong, 0 with a crashed worker, 5 correct"));
        assertTrue(output.contains("log readers opened: 5, closed: 5"));
    }

    private static PrintStream printStream(ByteArrayOutputStream out) {
        return new PrintStream(out, true, StandardCharsets.UTF_8);
    }
}
