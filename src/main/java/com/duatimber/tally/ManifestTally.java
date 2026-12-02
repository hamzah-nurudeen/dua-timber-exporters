package com.duatimber.tally;

import com.duatimber.domain.Consignment;
import com.duatimber.domain.WeightRules;
import com.duatimber.io.ManifestException;
import com.duatimber.io.ManifestParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs manifest tallying concurrently using thread confinement and an immutable merge.
 *
 * Each worker parses one manifest into private local collections and returns an immutable
 * {@link ManifestResult}. No mutable state is shared across threads. Any I/O error, parse
 * error, or timeout aborts the entire run rather than returning a partial total.
 */
public final class ManifestTally {

    private static final Duration SHUTDOWN_CLEANUP_TIMEOUT = Duration.ofSeconds(5);

    @FunctionalInterface
    public interface ReaderOpener {
        BufferedReader open(Path file) throws IOException;
    }

    private final ReaderOpener readerOpener;

    public ManifestTally(ReaderOpener readerOpener) {
        this.readerOpener = Objects.requireNonNull(readerOpener, "readerOpener");
    }

    public TallyResult tally(List<Path> files, int threads, Duration timeout)
            throws IOException, ManifestException, TimeoutException, InterruptedException {
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be >= 1, got " + threads);
        }
        Objects.requireNonNull(files, "files");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive, got " + timeout);
        }

        long timeoutNanos = toClampedNanos(timeout);
        long startNanos = System.nanoTime();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        boolean completed = false;
        try {
            List<Future<ManifestResult>> futures = new ArrayList<>(files.size());
            for (Path file : files) {
                futures.add(pool.submit(() -> processFile(file)));
            }
            pool.shutdown();

            List<ManifestResult> partials = new ArrayList<>(futures.size());
            for (Future<ManifestResult> future : futures) {
                long elapsedNanos = System.nanoTime() - startNanos;
                long remainingNanos = timeoutNanos - elapsedNanos;
                if (remainingNanos <= 0) {
                    throw new TimeoutException("Manifest tally timed out after " + timeout);
                }
                try {
                    partials.add(future.get(remainingNanos, TimeUnit.NANOSECONDS));
                } catch (ExecutionException e) {
                    rethrowCause(e.getCause());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
            completed = true;
            return TallyResult.merge(partials);
        } finally {
            if (!completed) {
                pool.shutdownNow();
            }
            awaitCleanup(pool);
        }
    }

    private ManifestResult processFile(Path file) throws IOException, ManifestException {
        Map<String, Long> localTotals = new HashMap<>();
        long localOverweight = 0;
        List<String> localWarnings = new ArrayList<>();

        try (BufferedReader reader = readerOpener.open(file)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                Consignment consignment = ManifestParser.parseLine(file, lineNumber, line);
                localTotals.merge(consignment.vessel(), consignment.weightKg(), Long::sum);
                if (WeightRules.isOverweight(consignment)) {
                    localOverweight++;
                    localWarnings.add(WeightRules.warningMessage(consignment));
                }
            }
        }
        return new ManifestResult(localTotals, localOverweight, localWarnings);
    }

    private static long toClampedNanos(Duration duration) {
        try {
            return duration.toNanos();
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private static void awaitCleanup(ExecutorService pool) {
        if (pool.isTerminated()) {
            return;
        }
        boolean interrupted = Thread.interrupted();
        try {
            pool.awaitTermination(SHUTDOWN_CLEANUP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void rethrowCause(Throwable cause) throws IOException, ManifestException {
        if (cause instanceof IOException io) {
            throw io;
        }
        if (cause instanceof ManifestException me) {
            throw me;
        }
        if (cause instanceof RuntimeException re) {
            throw re;
        }
        if (cause instanceof Error err) {
            throw err;
        }
        throw new RuntimeException("Unexpected worker failure", cause);
    }
}
