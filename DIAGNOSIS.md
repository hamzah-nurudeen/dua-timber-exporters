# Diagnosis: initial observations (before any code change)

Quick observation list from running the provided stress harness against the **unmodified**
starter code. No fixes yet: this records what fails, how often, and under what conditions,
plus the suspects I intend to confirm.

## How I ran it

- Windows, 8 logical cores, OpenJDK 25.0.5
- `javac -d target/classes src/main/java/BatchTally.java`
- `java -cp target/classes BatchTally stress 200 <threads>` for 1, 4, 8, 16, 32 threads, and 16 again
- `tools/CrashProbe.java`: a diagnostic that calls the original `tally()` unchanged and records
  *which* exceptions kill worker threads, and how many vessels survive in the totals map
  (the harness only counts crashes, it does not name them)
- Raw output: `evidence/before/`

Expected answer (`data/EXPECTED.txt`): grand total **191,802,923 kg**, **251** overweight
containers, **251** overweight flags.

## Results

| Threads | Runs | Wrong | Runs with a crashed worker | Correct | Readers opened / closed |
|--------:|-----:|------:|---------------------------:|--------:|------------------------:|
| 1       | 200  | 0     | 0                          | 200     | 30000 / 0               |
| 4       | 200  | 200   | 5                          | 0       | 30000 / 0               |
| 8       | 200  | 200   | 12                         | 0       | 30000 / 0               |
| 16      | 200  | 200   | 10                         | 0       | 30000 / 0               |
| 32      | 200  | 199   | 7                          | 1       | 30000 / 0               |
| 16 (repeat) | 200 | 200 | 4                          | 0       | 30000 / 0               |

CrashProbe (200 runs each):

| Threads | Runs where totals map lost vessels | Fewest vessels seen | Worker exceptions |
|--------:|-----------------------------------:|--------------------:|-------------------|
| 4       | 163                                | 148 / 150           | NPE x235 at `addWarning` L70, CME x47 at `addWarning` L69 |
| 16      | 174                                | 149 / 150           | NPE x298 at L70, CME x72 at L69 |
| 32      | 181                                | 147 / 150           | NPE x301 at L70, CME x190 at L69 |

## What I observed

### Deterministic (every run, regardless of thread count)
- **Log readers are never closed**: 30,000 opened, 0 closed, at every thread count including 1.
  It leaks one file handle per manifest per run.
- On this Windows machine the leak **never** reached the point of failing to open a file
  (no "could not read" lines in any run). The handle limit here is high; the failure the clerks
  report (running out of handles) depends on the OS limit and on how fast GC reclaims abandoned
  readers, so it shows up only after enough files on a busy day.

### Only under load (never on 1 thread, almost always on 4+)
- **Wrong results**: 1 thread is correct 200/200; 4+ threads are wrong in 199-200 of 200 runs.
  On this machine "wrong" is near-certain under load; what is random is *how* wrong.
  This is the "works in a quiet week" pattern: a light, mostly sequential load hides the bugs.
- **A correct run proves nothing**: 32 threads produced 1 fully correct run out of 200, from
  the same broken code. A single passing run is luck, not evidence.
- **Every error is an under-count.** Grand total, overweight count and flag count are never
  higher than expected, only lower. Grand totals ranged from ~8 containers short to
  ~120 million kg short (72,135,780 vs 191,802,923).
- **Grand total can be badly wrong even when every file was fully read.** Example
  (16 threads, run 8): grand 72,135,780 but overweight containers 251 (correct). All overweight
  containers were seen, so no records were skipped; the per-vessel totals themselves were lost
  or overwritten. CrashProbe confirms the totals map loses whole vessels in ~80-90% of runs.
- **Overweight flags are wrong more often than the overweight count.** Many runs show
  count = 251 but flags = 236-249: entries go missing from the warnings list.

### Intermittent (random, a few runs in 200)
- **Worker crashes**: 4-12 runs in 200. The exceptions are `NullPointerException` at
  `w.equals(msg)` (L70) and `ConcurrentModificationException` in the loop over `warnings` (L69).
  No crash comes from file reading or parsing.
- **Crash runs are the worst runs** (e.g. 8 threads, run 9: grand 114,552,685, count 145,
  flags 51). A crashed worker abandons the rest of its manifest, so its containers' weight and
  overweight flags are silently missing from the report.
- Crashes cluster in the **first few runs** of each batch (runs 0-4). Hypothesis: before the JIT
  compiles the hot path the code runs slower and the race windows stay open longer. Not confirmed.
- Crashes are not reported by the program itself; only the harness's uncaught-exception
  handler notices them. A normal `run` would print a total as if nothing happened.

## Suspects (to confirm in the full diagnosis)

| Where | Suspect |
|-------|---------|
| L19, L49 | `HashMap` written by many threads; `put(k, getOrDefault(k) + v)` is read-modify-write, and concurrent resizes lose entries |
| L20, L51, L57 | `long` counter `x = x + 1` from many threads: lost updates |
| L21, L67-73 | `ArrayList` shared by many threads, with check-then-act dedup: lost adds, `null` slots (-> NPE), CME while iterating |
| L78 | `execute()`: a worker exception is invisible to `tally()`; rest of that file silently dropped |
| L40 | Reader opened, never closed: handle leak |
| L62-64 | I/O failure is printed and the vessel skipped, but a total is still reported as if complete |
| L80 | `awaitTermination` result ignored: a timeout would sum partial totals |
| L48-60 | No `else`: an unknown consignment type (e.g. future transhipment) is silently ignored |
| L18 | Comment assumes `final` makes the collections safe to share; it only fixes the reference |

## Early read on risk

The most worrying pattern is that **every failure under-reports** and **most do so silently**:
the run still prints a normal-looking total and a lower overweight count. For a business where
a missed overweight container means a fine or a refused shipment, a quiet under-count is worse
than a crash, because nobody knows to re-check. Full ranking to follow in the written diagnosis.
