package com.duatimber.tally;

import com.duatimber.io.ManifestException;
import com.duatimber.io.ManifestFiles;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ManifestTallyTest {

    @Test
    void talliesDomesticAndExportConcurrentlyInDeterministicOrderAndClosesReaders() throws Exception {
        Path f1 = Path.of("VESSEL_001_manifest.log");
        Path f2 = Path.of("VESSEL_002_manifest.log");
        Map<Path, String> contents = Map.of(
                f1, String.join("\n",
                        "VESSEL_001,DUA001-01,DOMESTIC,28000",   // exact domestic limit -> legal
                        "VESSEL_001,DUA001-02,DOMESTIC,28500",   // overweight domestic
                        "VESSEL_001,DUA001-03,EXPORT,26000"),    // exact export limit -> legal
                f2, String.join("\n",
                        "VESSEL_002,DUA002-01,EXPORT,26100",     // overweight export
                        "VESSEL_002,DUA002-02,DOMESTIC,20000")
        );

        AtomicInteger opened = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        ManifestTally tally = new ManifestTally(p -> countingReader(contents.get(p), opened, closed));

        TallyResult result = tally.tally(List.of(f1, f2), 4, Duration.ofSeconds(10));

        assertEquals(128_600L, result.grandTotal());
        assertEquals(Map.of("VESSEL_001", 82_500L, "VESSEL_002", 46_100L), result.vesselTotals());
        assertEquals(2L, result.overweightContainers());
        assertEquals(List.of(
                "Overweight: DUA001-02 on VESSEL_001, 28500 kg (domestic limit 28000)",
                "Overweight: DUA002-01 on VESSEL_002, 26100 kg (export limit 26000)"
        ), result.warnings());
        assertEquals(2, opened.get());
        assertEquals(2, closed.get());
    }

    @Test
    void rejectsNonPositiveThreadCount() {
        ManifestTally tally = new ManifestTally(p -> new BufferedReader(new StringReader("")));

        assertThrows(IllegalArgumentException.class,
                () -> tally.tally(List.of(), 0, Duration.ofSeconds(5)));
        assertThrows(IllegalArgumentException.class,
                () -> tally.tally(List.of(), -2, Duration.ofSeconds(5)));
    }

    @Test
    void handlesEmptyFileListAndEmptyManifestFile() throws Exception {
        AtomicInteger opened = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        ManifestTally tally = new ManifestTally(p -> countingReader("", opened, closed));

        TallyResult emptyListResult = tally.tally(List.of(), 2, Duration.ofSeconds(5));
        assertEquals(0L, emptyListResult.grandTotal());
        assertTrue(emptyListResult.vesselTotals().isEmpty());
        assertEquals(0L, emptyListResult.overweightContainers());
        assertTrue(emptyListResult.warnings().isEmpty());

        TallyResult emptyFileResult = tally.tally(
                List.of(Path.of("VESSEL_EMPTY_manifest.log")), 2, Duration.ofSeconds(5));
        assertEquals(0L, emptyFileResult.grandTotal());
        assertTrue(emptyFileResult.vesselTotals().isEmpty());
        assertEquals(1, opened.get());
        assertEquals(1, closed.get());
    }

    @Test
    void closesReadersAndPropagatesManifestExceptionOnUnknownType() {
        Path f1 = Path.of("VESSEL_001_manifest.log");
        Path f2 = Path.of("VESSEL_002_manifest.log");
        Map<Path, String> contents = Map.of(
                f1, "VESSEL_001,DUA001-01,EXPORT,20000\n",
                f2, "VESSEL_002,DUA002-01,DOMESTIC,20000\nVESSEL_002,DUA002-02,TRANSHIPMENT,22000\n"
        );

        AtomicInteger opened = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        ManifestTally tally = new ManifestTally(p -> countingReader(contents.get(p), opened, closed));

        ManifestException ex = assertThrows(ManifestException.class,
                () -> tally.tally(List.of(f1, f2), 2, Duration.ofSeconds(10)));

        assertEquals(f2, ex.file());
        assertEquals(2, ex.lineNumber());
        assertEquals(opened.get(), closed.get(), "every opened reader must be closed even on parse failure");
    }

    @Test
    void propagatesIoExceptionInsteadOfSkippingVessel() {
        Path ok = Path.of("VESSEL_001_manifest.log");
        Path broken = Path.of("VESSEL_002_manifest.log");

        ManifestTally tally = new ManifestTally(p -> {
            if (p.equals(broken)) {
                throw new IOException("simulated disk error");
            }
            return new BufferedReader(new StringReader("VESSEL_001,DUA001-01,EXPORT,20000\n"));
        });

        IOException ex = assertThrows(IOException.class,
                () -> tally.tally(List.of(ok, broken), 2, Duration.ofSeconds(10)));
        assertTrue(ex.getMessage().contains("simulated disk error"));
    }

    @Test
    void throwsTimeoutExceptionWhenWorkersExceedDeadline() {
        Path slow = Path.of("VESSEL_SLOW_manifest.log");
        ManifestTally tally = new ManifestTally(p -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new BufferedReader(new StringReader("VESSEL_SLOW,DUA001-01,EXPORT,20000\n"));
        });

        assertThrows(TimeoutException.class,
                () -> tally.tally(List.of(slow), 1, Duration.ofMillis(100)));
    }

    @Test
    void handlesVeryLargeTimeoutWithoutOverflow() throws Exception {
        Path f1 = Path.of("VESSEL_001_manifest.log");
        ManifestTally tally = new ManifestTally(
                p -> new BufferedReader(new StringReader("VESSEL_001,DUA001-01,EXPORT,20000\n")));

        TallyResult result = tally.tally(List.of(f1), 1, Duration.ofDays(365_000));
        assertEquals(20_000L, result.grandTotal());
    }

    @Test
    void restoresInterruptStatusAndCleansUpWhenInterrupted() throws Exception {
        CountDownLatch workerStarted = new CountDownLatch(1);
        Path slow = Path.of("VESSEL_BLOCKED_manifest.log");
        ManifestTally tally = new ManifestTally(p -> {
            workerStarted.countDown();
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new BufferedReader(new StringReader("VESSEL_BLOCKED,DUA001-01,EXPORT,20000\n"));
        });

        Thread caller = Thread.currentThread();
        Thread interrupter = new Thread(() -> {
            try {
                if (workerStarted.await(5, TimeUnit.SECONDS)) {
                    caller.interrupt();
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        interrupter.start();

        try {
            assertThrows(InterruptedException.class,
                    () -> tally.tally(List.of(slow), 1, Duration.ofSeconds(10)));
            assertTrue(Thread.currentThread().isInterrupted(),
                    "interrupt status must be preserved after catching InterruptedException");
        } finally {
            Thread.interrupted(); // clear flag for JUnit runner thread
            interrupter.join(5_000);
        }
    }

    @Test
    void matchesExpectedTotalsAcrossAllRealSampleManifestsWhenPresent() throws Exception {
        Path dataDir = Path.of("data");
        Path expectedFile = dataDir.resolve("EXPECTED.txt");
        Assumptions.assumeTrue(Files.isRegularFile(expectedFile),
                "Skipping real-dataset check: data/EXPECTED.txt not found in working directory");

        String[] expected = Files.readString(expectedFile, StandardCharsets.UTF_8).trim().split(",");
        long expGrand = Long.parseLong(expected[0]);
        long expOverweight = Long.parseLong(expected[1]);
        int expWarnings = Integer.parseInt(expected[2]);

        List<Path> files = ManifestFiles.listManifests(dataDir);
        ManifestFiles.CountingReaderOpener opener = new ManifestFiles.CountingReaderOpener();

        TallyResult result = new ManifestTally(opener).tally(files, 16, Duration.ofMinutes(1));

        assertEquals(files.size(), result.vesselTotals().size());
        assertEquals(expGrand, result.grandTotal());
        assertEquals(expOverweight, result.overweightContainers());
        assertEquals(expWarnings, result.warnings().size());
        assertEquals(files.size(), opener.opened());
        assertEquals(files.size(), opener.closed());
    }

    private static BufferedReader countingReader(String text, AtomicInteger opened, AtomicInteger closed) {
        opened.incrementAndGet();
        return new BufferedReader(new StringReader(text)) {
            @Override
            public void close() throws IOException {
                closed.incrementAndGet();
                super.close();
            }
        };
    }
}
