# Dua Timber Exporters — Daily Manifest Tally

Concurrent manifest tally for Dua Timber Exporters. Reads daily port manifest files (`*.log`),
totals the timber weight loaded onto each vessel, and flags every container exceeding its legal
weight limit (`28,000 kg` domestic, `26,000 kg` export) before vessels sail.

Requires **JDK 21+** and has **zero runtime dependencies** (JUnit 5 is test-scope only).

## Write-Up & Evidence

- **[DIAGNOSIS.md](DIAGNOSIS.md)** — Initial observation list from the stress harness, committed
  before any code changes (`7b1e0bc`), backed by [`evidence/before/`](evidence/before/).
- **[REPORT.md](REPORT.md)** — Complete engineering report:
  1. Root-cause diagnosis and business risk ranking
  2. Defect-to-fix mapping
  3. Before/after stress evidence (`3,600 / 3,600` correct runs, `540,000 / 540,000` readers closed)
  4. Design decisions (thread confinement vs concurrent collections, sealed types for `TRANSHIPMENT`)
  5. Improvement beyond the brief (`--report` atomic full overweight export)

## Build

### With Maven (recommended)

```bash
mvn -q package
```

This compiles the code, runs the JUnit 5 test suite, and packages a runnable JAR at
`target/dua-timber-exporters.jar`.

### With plain `javac` (no Maven or network required)

```bash
javac -d target/classes -sourcepath src/main/java src/main/java/BatchTally.java
```

## Run

Using the packaged JAR (or replace `java -jar target/dua-timber-exporters.jar` with
`java -cp target/classes BatchTally`):

```bash
# Daily tally (stdout format matches the original program byte-for-byte)
java -jar target/dua-timber-exporters.jar run

# Export ALL overweight container flags (not just the 5 console examples) atomically to a file
java -jar target/dua-timber-exporters.jar run --report target/overweight-report.txt

# Optional flags: custom manifest directory, worker thread count, and timeout in seconds
java -jar target/dua-timber-exporters.jar run data --threads 16 --timeout 60

# Run the stress harness (default: 200 runs on 16 threads)
java -jar target/dua-timber-exporters.jar stress
java -jar target/dua-timber-exporters.jar stress 500 8

# Regenerate the deterministic sample dataset in data/ (overwrites data/*.log and EXPECTED.txt)
java -jar target/dua-timber-exporters.jar generate
```

On any I/O error, unknown consignment type, malformed row, or timeout, `run` prints a specific
error to `stderr`, prints no partial totals to `stdout`, and exits with code `1`.

## Test

```bash
mvn test
```

## Project Layout

```text
src/main/java/
  BatchTally.java                        Thin CLI entry point (default package for compatibility)
  com/duatimber/domain/
    Consignment.java                     Sealed interface (Domestic, Export records + code constants)
    WeightRules.java                     Exhaustive switch weight limits & warning formatting
  com/duatimber/io/
    ManifestParser.java                  Strict CSV line parser (fails loudly on bad/unknown rows)
    ManifestException.java               Checked parse exception with file name and 1-based line
    ManifestFiles.java                   NIO.2 manifest listing & UTF-8 / counting reader openers
    OverweightReportWriter.java          Atomic temp-file-then-move writer for full flag reports
  com/duatimber/tally/
    ManifestResult.java                  Immutable per-file result record
    TallyResult.java                     Immutable merged result record + deterministic merge
    ManifestTally.java                   Thread-confined parallel runner (Futures + deadline)
  com/duatimber/cli/
    TallyRunner.java                     CLI option parsing and run execution (returns exit code)
  com/duatimber/tools/
    StressHarness.java                   Multi-run concurrency & reader-leak verification harness
    SampleDataGenerator.java             Deterministic seed-42 manifest dataset generator
src/test/java/                           JUnit 5 unit & integration tests
evidence/                                Before, per-step, and after stress/CLI evidence (UTF-8)
```
