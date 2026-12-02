package com.duatimber.cli;

import com.duatimber.io.ManifestException;
import com.duatimber.io.ManifestFiles;
import com.duatimber.io.OverweightReportWriter;
import com.duatimber.tally.ManifestTally;
import com.duatimber.tally.TallyResult;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

/**
 * Parses CLI options for the daily tally run, executes {@link ManifestTally},
 * and prints the standard report. Returns an exit code rather than calling
 * {@link System#exit(int)} so callers and tests stay in control.
 */
public final class TallyRunner {

    public static final Path DEFAULT_DATA_DIR = Path.of("data");
    public static final int DEFAULT_THREADS = 8;
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(1);
    public static final int EXAMPLE_WARNING_LIMIT = 5;

    private TallyRunner() {}

    public record RunOptions(Path dataDir, Path reportPath, int threads, Duration timeout) {}

    public static int run(String[] args, int startIndex, PrintStream out, PrintStream err) {
        RunOptions options;
        try {
            options = parseOptions(args, startIndex);
        } catch (IllegalArgumentException e) {
            err.println("Usage error: " + e.getMessage());
            return 1;
        }
        return execute(options, out, err);
    }

    public static RunOptions parseOptions(String[] args, int startIndex) {
        Path dataDir = DEFAULT_DATA_DIR;
        Path reportPath = null;
        int threads = DEFAULT_THREADS;
        Duration timeout = DEFAULT_TIMEOUT;
        boolean dirSet = false;

        for (int i = startIndex; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--report" -> {
                    reportPath = Path.of(requireOptionValue(args, i++, "--report"));
                }
                case "--threads" -> {
                    threads = parsePositiveInt(requireOptionValue(args, i++, "--threads"), "--threads");
                }
                case "--timeout" -> {
                    int seconds = parsePositiveInt(
                            requireOptionValue(args, i++, "--timeout"), "--timeout");
                    timeout = Duration.ofSeconds(seconds);
                }
                default -> {
                    if (arg.startsWith("--")) {
                        throw new IllegalArgumentException("unknown option '" + arg + "'");
                    }
                    if (dirSet) {
                        throw new IllegalArgumentException("unexpected argument '" + arg + "'");
                    }
                    dataDir = Path.of(arg);
                    dirSet = true;
                }
            }
        }
        return new RunOptions(dataDir, reportPath, threads, timeout);
    }

    public static int execute(RunOptions options, PrintStream out, PrintStream err) {
        try {
            List<Path> files = ManifestFiles.listManifests(options.dataDir());
            TallyResult result = new ManifestTally(ManifestFiles::openUtf8Reader)
                    .tally(files, options.threads(), options.timeout());

            if (options.reportPath() != null) {
                OverweightReportWriter.write(options.reportPath(), result);
            }

            out.println(result.vesselTotals().size()
                    + " vessels loaded, " + result.grandTotal() + " kg in total.");
            out.println(result.overweightContainers()
                    + " containers over their legal limit, for example:");
            result.warnings().stream()
                    .limit(EXAMPLE_WARNING_LIMIT)
                    .forEach(w -> out.println("  " + w));

            if (options.reportPath() != null) {
                err.println("Complete overweight report written to " + options.reportPath()
                        + " (" + result.warnings().size() + " flags).");
            }
            return 0;
        } catch (ManifestException | IOException | TimeoutException e) {
            err.println("Tally aborted: " + describeError(e) + ". No totals reported.");
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.println("Tally aborted: interrupted while processing manifests. No totals reported.");
            return 1;
        }
    }

    private static String describeError(Throwable error) {
        StringBuilder sb = new StringBuilder();
        if (error instanceof ManifestException) {
            sb.append(error.getMessage());
        } else {
            sb.append(error.getClass().getSimpleName());
            if (error.getMessage() != null && !error.getMessage().isBlank()) {
                sb.append(": ").append(error.getMessage());
            }
        }
        Throwable cause = error.getCause();
        while (cause != null) {
            sb.append(" (caused by ").append(cause.getClass().getSimpleName());
            if (cause.getMessage() != null && !cause.getMessage().isBlank()) {
                sb.append(": ").append(cause.getMessage());
            }
            sb.append(')');
            cause = cause.getCause();
        }
        return sb.toString();
    }

    private static String requireOptionValue(String[] args, int index, String flag) {
        if (index + 1 >= args.length) {
            throw new IllegalArgumentException(flag + " requires a value");
        }
        return args[index + 1];
    }

    public static int parsePositiveInt(String raw, String label) {
        int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " must be a positive integer, got '" + raw + "'");
        }
        if (value < 1) {
            throw new IllegalArgumentException(label + " must be >= 1, got " + value);
        }
        return value;
    }
}
