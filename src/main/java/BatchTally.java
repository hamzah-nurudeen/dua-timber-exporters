import com.duatimber.tally.ManifestResult;
import com.duatimber.tally.TallyResult;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

// Dua Timber Exporters: daily manifest tally.
// Reads the port's manifest files, one per vessel, totals the weight loaded on each
// vessel, and flags every container over its legal limit before the ship sails.
// Domestic and export consignments have different limits.
public class BatchTally {

    static final int FILES = 150;
    static final int RECORDS_PER_FILE = 60;
    static final Path DATA = Paths.get("data");

    // Counts every log reader opened and closed. The stress mode reports them.
    static final AtomicInteger READERS_OPENED = new AtomicInteger();
    static final AtomicInteger READERS_CLOSED = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "run";
        switch (cmd) {
            case "generate" -> generate();
            case "stress" -> stress(args.length > 1 ? Integer.parseInt(args[1]) : 200,
                                    args.length > 2 ? Integer.parseInt(args[2]) : 16);
            default -> new BatchTally().runOnce();
        }
    }

    // Read one log file into thread-confined local structures and return an immutable result.
    ManifestResult processFile(Path f) {
        Map<String, Long> localTotals = new HashMap<>();
        long localOverweight = 0;
        List<String> localWarnings = new ArrayList<>();
        try (BufferedReader r = openLog(f)) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split(",");
                String key = p[0];
                String id = p[1];
                String type = p[2];
                long value = Long.parseLong(p[3]);
                if (type.equals("DOMESTIC")) {
                    localTotals.merge(key, value, Long::sum);
                    if (value > 28000) {
                        localOverweight++;
                        localWarnings.add("Overweight: " + id + " on " + key + ", " + value + " kg (domestic limit 28000)");
                    }
                } else if (type.equals("EXPORT")) {
                    localTotals.merge(key, value, Long::sum);
                    if (value > 26000) {
                        localOverweight++;
                        localWarnings.add("Overweight: " + id + " on " + key + ", " + value + " kg (export limit 26000)");
                    }
                }
            }
        } catch (IOException e) {
            System.out.println("could not read " + f + ": " + e.getMessage());
        }
        return new ManifestResult(localTotals, localOverweight, localWarnings);
    }

    TallyResult tally(int threads) throws Exception {
        List<Path> files = listData();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<ManifestResult>> futures = new ArrayList<>(files.size());
            for (Path f : files) {
                futures.add(pool.submit(() -> processFile(f)));
            }
            pool.shutdown();

            long deadlineNanos = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
            List<ManifestResult> partials = new ArrayList<>(futures.size());
            for (Future<ManifestResult> future : futures) {
                long remaining = deadlineNanos - System.nanoTime();
                if (remaining <= 0) {
                    throw new TimeoutException("Manifest tally timed out after 1 minute");
                }
                partials.add(future.get(remaining, TimeUnit.NANOSECONDS));
            }
            return TallyResult.merge(partials);
        } finally {
            pool.shutdownNow();
        }
    }

    void runOnce() throws Exception {
        TallyResult result = tally(8);
        System.out.println(result.vesselTotals().size() + " vessels loaded, " + result.grandTotal() + " kg in total.");
        System.out.println(result.overweightContainers() + " containers over their legal limit, for example:");
        result.warnings().stream().limit(5).forEach(w -> System.out.println("  " + w));
    }

    static BufferedReader openLog(Path f) throws IOException {
        Reader raw = new InputStreamReader(Files.newInputStream(f), java.nio.charset.StandardCharsets.UTF_8);
        READERS_OPENED.incrementAndGet();
        return new BufferedReader(raw) {
            @Override public void close() throws IOException {
                READERS_CLOSED.incrementAndGet();
                super.close();
            }
        };
    }

    static List<Path> listData() throws IOException {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(DATA, "*.log")) {
            for (Path p : ds) out.add(p);
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    // ---------------------------------------------------------------- generate
    static void generate() throws IOException {
        Files.createDirectories(DATA);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(DATA, "*.log")) {
            for (Path p : ds) Files.delete(p);
        }
        Random rnd = new Random(42);
        long expectedGrand = 0, expectedScalar = 0;
        Set<String> expectedWarnings = new HashSet<>();
        for (int i = 0; i < FILES; i++) {
            StringBuilder sb = new StringBuilder();
            String vessel = String.format("VESSEL_%03d", i + 1);
            for (int j = 0; j < RECORDS_PER_FILE; j++) {
                String container = String.format("DUA%03d-%02d", i + 1, j + 1);
                boolean export = rnd.nextBoolean();
                long kg = 16000 + rnd.nextInt(10600);
                long limit = export ? 26000 : 28000;
                sb.append(vessel).append(',').append(container).append(export ? ",EXPORT," : ",DOMESTIC,").append(kg).append('\n');
                expectedGrand += kg;
                if (kg > limit) {
                    expectedScalar++;
                    expectedWarnings.add("Overweight: " + container + " on " + vessel + ", " + kg + " kg ("
                            + (export ? "export limit 26000" : "domestic limit 28000") + ")");
                }
            }
            Files.writeString(DATA.resolve(vessel + "_manifest.log"), sb.toString());
        }
        Files.writeString(DATA.resolve("EXPECTED.txt"),
                expectedGrand + "," + expectedScalar + "," + expectedWarnings.size() + "\n");
        System.out.println("Generated " + FILES + " files. Expected: grand total " + expectedGrand
                + ", overweight containers " + expectedScalar + ", " + expectedWarnings.size() + " overweight flags.");
    }

    // ---------------------------------------------------------------- stress
    static void stress(int runs, int threads) throws Exception {
        String[] e = Files.readString(DATA.resolve("EXPECTED.txt")).trim().split(",");
        long expGrand = Long.parseLong(e[0]), expScalar = Long.parseLong(e[1]);
        int expWarnings = Integer.parseInt(e[2]);
        AtomicInteger crashedWorkers = new AtomicInteger();
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> crashedWorkers.incrementAndGet());
        READERS_OPENED.set(0);
        READERS_CLOSED.set(0);
        int wrong = 0, crashedRuns = 0, shown = 0;
        for (int i = 0; i < runs; i++) {
            int before = crashedWorkers.get();
            BatchTally job = new BatchTally();
            TallyResult result = null;
            Exception failure = null;
            try {
                result = job.tally(threads);
            } catch (Exception ex) {
                failure = ex;
            }
            boolean crashed = failure != null || crashedWorkers.get() > before;
            boolean bad = result == null
                    || result.grandTotal() != expGrand
                    || result.overweightContainers() != expScalar
                    || result.warnings().size() != expWarnings;
            if (crashed) crashedRuns++;
            if (bad) wrong++;
            if ((crashed || bad) && shown++ < 10) {
                if (result == null) {
                    System.out.println("run " + i + ": failed with " + failure + ", a worker thread crashed");
                } else {
                    System.out.println("run " + i + ": grand " + result.grandTotal() + " (expected " + expGrand
                            + "), overweight containers " + result.overweightContainers() + " (expected " + expScalar
                            + "), overweight flags " + result.warnings().size() + " (expected " + expWarnings + ")"
                            + (crashed ? ", a worker thread crashed" : ""));
                }
            }
        }
        System.out.println("--- " + runs + " runs on " + threads + " threads: " + wrong + " wrong, "
                + crashedRuns + " with a crashed worker, " + (runs - wrong) + " correct");
        System.out.println("--- log readers opened: " + READERS_OPENED.get() + ", closed: " + READERS_CLOSED.get());
    }
}
