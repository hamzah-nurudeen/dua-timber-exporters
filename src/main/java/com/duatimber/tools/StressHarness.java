package com.duatimber.tools;

import com.duatimber.cli.TallyRunner;
import com.duatimber.io.ManifestFiles;
import com.duatimber.tally.ManifestTally;
import com.duatimber.tally.TallyResult;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Repeats the manifest tally across many runs and threads, comparing every result
 * against EXPECTED.txt and tracking reader open/close balance without static state.
 */
public final class StressHarness {

    public static final int DEFAULT_RUNS = 200;
    public static final int DEFAULT_THREADS = 16;
    private static final int MAX_FAILURES_SHOWN = 10;

    private StressHarness() {}

    public static int run(String[] args, Path dataDir, PrintStream out, PrintStream err) {
        int runs;
        int threads;
        try {
            runs = args.length > 1
                    ? TallyRunner.parsePositiveInt(args[1], "runs")
                    : DEFAULT_RUNS;
            threads = args.length > 2
                    ? TallyRunner.parsePositiveInt(args[2], "threads")
                    : DEFAULT_THREADS;
        } catch (IllegalArgumentException e) {
            err.println("Usage error: " + e.getMessage());
            return 1;
        }

        try {
            return execute(dataDir, runs, threads, out, err);
        } catch (IOException e) {
            err.println("Stress harness failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        }
    }

    public static int execute(Path dataDir, int runs, int threads, PrintStream out, PrintStream err)
            throws IOException {
        String[] expected = Files.readString(dataDir.resolve("EXPECTED.txt"), StandardCharsets.UTF_8)
                .trim().split(",");
        long expGrand = Long.parseLong(expected[0]);
        long expScalar = Long.parseLong(expected[1]);
        int expWarnings = Integer.parseInt(expected[2]);

        List<Path> files = ManifestFiles.listManifests(dataDir);
        ManifestFiles.CountingReaderOpener readerOpener = new ManifestFiles.CountingReaderOpener();
        ManifestTally tally = new ManifestTally(readerOpener);

        AtomicInteger uncaughtWorkerFailures = new AtomicInteger();
        Thread.UncaughtExceptionHandler previousHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> {
            uncaughtWorkerFailures.incrementAndGet();
            err.println("Uncaught worker exception on " + t.getName() + ": " + ex);
        });

        int wrong = 0;
        int crashedRuns = 0;
        int shown = 0;
        try {
            for (int i = 0; i < runs; i++) {
                int before = uncaughtWorkerFailures.get();
                TallyResult result = null;
                Exception failure = null;
                try {
                    result = tally.tally(files, threads, TallyRunner.DEFAULT_TIMEOUT);
                } catch (Exception ex) {
                    failure = ex;
                }

                boolean crashed = failure != null || uncaughtWorkerFailures.get() > before;
                boolean bad = result == null
                        || result.grandTotal() != expGrand
                        || result.overweightContainers() != expScalar
                        || result.warnings().size() != expWarnings;
                if (crashed) {
                    crashedRuns++;
                }
                if (bad) {
                    wrong++;
                }
                if ((crashed || bad) && shown++ < MAX_FAILURES_SHOWN) {
                    printMismatch(out, i, result, failure, expGrand, expScalar, expWarnings, crashed);
                }
            }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler);
        }

        out.println("--- " + runs + " runs on " + threads + " threads: " + wrong + " wrong, "
                + crashedRuns + " with a crashed worker, " + (runs - wrong) + " correct");
        out.println("--- log readers opened: " + readerOpener.opened()
                + ", closed: " + readerOpener.closed());
        return (wrong == 0 && crashedRuns == 0 && readerOpener.opened() == readerOpener.closed())
                ? 0 : 1;
    }

    private static void printMismatch(
            PrintStream out,
            int runIndex,
            TallyResult result,
            Exception failure,
            long expGrand,
            long expScalar,
            int expWarnings,
            boolean crashed) {
        if (result == null) {
            out.println("run " + runIndex + ": failed with " + failure + ", a worker thread crashed");
        } else {
            out.println("run " + runIndex + ": grand " + result.grandTotal()
                    + " (expected " + expGrand + "), overweight containers "
                    + result.overweightContainers() + " (expected " + expScalar
                    + "), overweight flags " + result.warnings().size()
                    + " (expected " + expWarnings + ")"
                    + (crashed ? ", a worker thread crashed" : ""));
        }
    }
}
