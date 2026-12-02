# Dua Timber Exporters: Tally Repair Report

1. [Diagnosis](#1-diagnosis): what was wrong, why, and the risk to the business
2. [Fixes](#2-fixes): each defect mapped to its fix, tool, and commit
3. [Evidence (before and after)](#3-evidence-before-and-after): stress harness, cold runs, output compatibility, and failure paths
4. [Design decisions](#4-design-decisions): why these choices over the alternatives, and how `TRANSHIPMENT` slots in safely
5. [Improvement beyond the brief](#5-improvement-beyond-the-brief): complete overweight report export (`--report`) with atomic write

The initial observation list, committed before any code change, is in [DIAGNOSIS.md](DIAGNOSIS.md).
Line numbers below refer to the **original** `src/main/java/BatchTally.java` (commit `1ce25e2`).

---

## 1. Diagnosis

### 1.1 Summary

The program processes up to N manifests at the same time on a thread pool, and every worker writes
into the **same three unsynchronised objects**: a `HashMap` of vessel totals, a plain `long`
counter and an `ArrayList` of warnings. Each update looks like one step but is several, and other
threads get in between. On top of that, failures are swallowed rather than reported, and every
file handle is leaked.

Every grand total and overweight count we observed was **too low**, and most failures are **silent**:
the run prints a normal-looking report and exits with code 0. The vessel count is wrong in both
directions (148-153 against 150). In the way the clerks actually use the program, one fresh `run`
per day, **20 of 20 runs crashed workers and produced a wrong report**, each missing 4-26
overweight containers. For a business where a missed overweight container means a fine or a
refused shipment, that is the core danger. The single most dangerous defect is the
**warnings-list race (D1)**, for the reasons in [1.4](#14-risk-ranking).

### 1.2 Why the failures are intermittent and only appear under load

A race only bites when two threads land inside the same few-instruction window at the same moment.
Whether that happens depends on OS scheduling, core count, JIT compilation and cache timing, which
differ on every run. That is why the same input gives a different wrong answer each time, and why
one run in 200 at 32 threads was correct with completely broken code.

- **1 thread: correct 200 of 200.** No two updates can interleave, so the races cannot happen. The
  file-handle leak is still there (0 of 30,000 closed), because it has nothing to do with threads.
- **4+ threads: wrong in 199-200 of 200 runs** on an 8-core machine. More threads means more
  overlapping updates per second, so more collisions.
- **Why a quiet week hides it** (reasoning from the code, not measured): the two most destructive
  mechanisms are tied to growth. With fewer than 13 vessels the `HashMap` never resizes after it is
  created (threshold 16 x 0.75 = 12), and with 10 or fewer overweight containers the `ArrayList`
  never re-grows past its first array. A busy day (150 vessels, 251 flags) forces 4 map resizes and
  10 list re-allocations while other threads are writing. Fewer manifests also means fewer leaked
  handles, so the handle limit is never reached.
- **Cold runs crash far more than warm ones.** In the harness, crashes are "intermittent" (4-12 of
  200 runs) and cluster in runs 0-4. A fresh `java BatchTally run`, which is how the program is
  used each day, crashed workers in **20 of 20** runs (6-18 stack traces each,
  `evidence/before/run_mode_cold_20x.txt`). The likely reason: before the JIT compiles the hot
  loop, each `addWarning` scan runs slowly, so the window for another thread to modify the list is
  much wider. The harness reuses one warm JVM for 200 runs, so it **under-states** the crash rate
  of a real daily run. Exactly when the JIT kicks in varies, which is another source of the
  run-to-run variation.

### 1.3 The defects

Each defect follows the same format: **what**, **root cause**, **why it's intermittent**,
**evidence**, **business risk**.

#### D1. Overweight warnings list is corrupted by concurrent writers (L21, L67-73)
- **What:** `warnings` is a plain `ArrayList` shared by all workers. `addWarning` scans it for a
  duplicate, then appends.
- **Root cause:** `ArrayList` is not thread-safe, and the scan-then-add is a **check-then-act**
  compound action. This gives three failure modes:
  1. *Lost flags*: two threads read the same `size`, both write the same slot, one flag is overwritten.
  2. *Null slots, then a cascade of crashes*: if one thread writes into the old backing array while
     another is copying it into a bigger one, the element is lost but `size` still grows, leaving a
     `null` in the list. Every later `addWarning` in that run scans past it, so `w.equals(msg)`
     throws `NullPointerException` (L70). One corruption kills every subsequent worker that finds an
     overweight container.
  3. *`ConcurrentModificationException`* (L69): a thread iterating the list sees another thread's
     `add` change it underneath.
- **Why intermittent:** it needs two warning writes to overlap. There are only about 251 per run,
  but the O(n) duplicate scan (up to 250 string comparisons per add) holds the list open for a long
  time, which makes the window wide.
- **Evidence:** flags are short in almost every loaded run, including runs with no crash
  (e.g. count 251, flags 236). CrashProbe: 235-301 `NullPointerException`s and 47-190
  `ConcurrentModificationException`s per 200 runs, all inside `addWarning`.
- **Business risk:** **critical.** The flag list tells the clerks *which* containers to pull.
  Entries vanish silently, so an overweight container ships with nothing in the report to show it
  was ever over.

#### D2. Worker failures are swallowed, so the rest of the manifest is silently dropped (L78)
- **What:** tasks are submitted with `pool.execute(...)`, which returns nothing to the caller.
- **Root cause:** when a worker throws (from D1, or a malformed line causing
  `NumberFormatException` / `ArrayIndexOutOfBoundsException`), the exception ends that task and the
  **remaining lines of that manifest are never read**. `tally()` has no `Future` to check, so it
  sums whatever made it into the totals and returns as if complete. In a normal `run` the JVM prints
  a stack trace to stderr, but the report still prints and the program exits 0. Nothing ties the
  trace to the report being incomplete. (The check-in note said crashes were invisible outside the
  harness. More precisely, they are visible as a stack trace but disconnected from the result.)
- **Why intermittent:** it fires whenever another defect throws, so it inherits their timing.
- **Evidence:** the crash runs are the worst runs: 8 threads, run 9 gave count 145 / 251 and
  flags 51 / 251. In normal `run` mode, all 20 cold runs printed worker stack traces, then printed a
  full report anyway, and **exited with code 0**. A scheduler or script would treat each of them as
  a success.
- **Business risk:** **critical.** It turns *any* error, today's race or tomorrow's bad line, into
  a believable report with missing overweight containers. It amplifies every other defect.

#### D3. Overweight counter loses increments (L20, L51, L57)
- **What:** `overweightContainers = overweightContainers + 1` on a plain `long` from many threads.
- **Root cause:** read-modify-write, not atomic. Two threads read the same value, both add 1, both
  write back: two containers, one increment. (`final` or `volatile` would not help. `volatile`
  fixes visibility, not compound actions. On a 32-bit JVM a plain `long` write may not even be
  atomic, per JLS 17.7.)
- **Why intermittent:** only about 251 increments per run, each a few instructions long, so
  collisions are rare. It is much rarer than D1, which holds its window open far longer.
- **Evidence:** 8 threads, run 6: count 250 with **no** crash, a pure lost update. Larger drops
  come from D2 cutting manifests short.
- **Business risk:** **high.** The headline number ("N containers over their legal limit") is
  silently low.

#### D4. Vessel totals map is corrupted by concurrent writers (L19, L49)
- **What:** `totals` is a plain `HashMap` written by all workers via
  `put(key, getOrDefault(key, 0) + value)`.
- **Root cause:** each vessel is written by only one thread (one manifest per vessel), so the
  per-key read-modify-write is *not* the main problem. The map's **shared internal structure** is.
  When a resize starts, the new table is installed before the entries are copied across. A thread
  that looks up its vessel in that window finds nothing, gets `0` from `getOrDefault`, and writes a
  fresh total. Either that replaces the vessel's accumulated weight, or it is overwritten when the
  copy reaches that bucket. Two threads inserting new vessels into the same bucket can also drop
  one of them completely. The vessel count goes wrong in **both** directions: a thread that misses
  its vessel during a resize inserts it as new and increments the unsynchronised `size`, even if the
  copy later discards one of the two nodes. So `size` counts entries that no longer exist.
- **Why intermittent:** a write has to coincide with one of the 4 resizes or a same-bucket insert.
- **Evidence:** 16 threads, run 8: grand total 72,135,780 kg against 191,802,923, yet the
  overweight count was a correct 251. Every record was read, but more than half the weight vanished
  from the map. CrashProbe: the map lost whole vessels in 163-181 of 200 runs (down to 147 / 150).
  Cold `run` mode reported **148 to 153 vessels loaded**, for a port that loaded 150.
- **Business risk:** **high.** The declared tonnage per vessel and in total is silently wrong, by up
  to 60% in our runs, and the "N vessels loaded" line can be wrong too. It does not hide overweight
  containers (that check is per record), which is why it ranks below D1-D3.

#### D5. File readers are never closed: handle leak (L40, L93-101)
- **What:** `openLog` opens a `FileReader`, and nothing ever calls `close()`.
- **Root cause:** no try-with-resources. The OS handle is only released if and when the garbage
  collector reclaims the abandoned reader. Small objects create little heap pressure, so GC can lag
  far behind. Even an explicit `close()` at the end would leak whenever a line threw first (D2),
  which is why the right tool is try-with-resources, not a `close()` call.
- **Why it fails only under load:** the leak itself is **deterministic**: 150 handles per run,
  every run, at every thread count. The *failure* depends on volume. On a busy day handles are
  opened faster than GC frees them, until the OS limit (typically 1,024 per process on Linux) is
  reached and every further open fails. That is the "fails to open new ones at all" symptom. On this
  Windows machine the limit is far higher, so we saw the leak (0 of 30,000 closed) but never the
  failure. Windows has its own cost: an open handle locks the file, so manifests cannot be moved or
  deleted while the process runs.
- **Business risk:** **high, once triggered.** Once the limit is hit, every remaining manifest that
  day is lost, and through D6 that loss is quiet.

#### D6. Read failures are printed, then the vessel is skipped (L62-64)
- **What:** an `IOException` prints "could not read ..." to stdout, and processing carries on.
- **Root cause:** the error is reported, not handled. The vessel drops out of the totals and flags
  (or is half-counted, if the failure happens mid-file), and the final report gives no sign that it
  is incomplete.
- **Why intermittent:** it depends on I/O conditions, most likely D5 handle exhaustion on a busy day.
- **Evidence:** not triggered on this machine (no "could not read" lines). Follows directly from
  the code and D5.
- **Business risk:** **high.** A whole vessel's overweight containers can disappear behind one easily
  missed log line.

#### D7. Unknown consignment types are silently ignored (L48-60)
- **What:** `if DOMESTIC ... else if EXPORT ...` with no `else`.
- **Root cause:** any other type string (the coming `TRANSHIPMENT`, or simply `"Export"` /
  `"EXPORT "`) is neither totalled nor checked, and no error is raised. The weight rule is also
  copy-pasted per type (total, counter, warning), so adding a type means editing several places,
  and missing one fails silently.
- **Why intermittent:** it isn't. It is **latent and deterministic**: harmless today, certain to
  fail once transhipment loads appear.
- **Business risk:** **high, from next quarter.** Every transhipment container would be missing from
  the tonnage and *never* flagged. This is exactly the regression the operations lead is worried about.

#### D8. `awaitTermination` result is ignored (L80)
- **What:** the boolean that says whether the pool actually finished is discarded.
- **Root cause:** if the work takes longer than 1 minute (slow share, very large day), `tally()`
  sums the totals while workers are still writing. The result is partial, and without completed
  termination there is no happens-before edge, so the main thread may not even see all completed
  writes.
- **Why intermittent:** it depends on run time. Not observed here (runs take milliseconds).
- **Business risk:** **medium.** Latent, but silent when it happens.

#### Underlying cause: "final, so safe to share" (L18)
The comment on L18 shows the misconception behind D1, D3 and D4. `final` freezes the *reference*,
not the object's contents. A `final HashMap` is still a mutable, non-thread-safe map. Immutability
or confinement makes sharing safe. `final` does not.

#### Looked at, not a defect
- **Charset:** `FileReader` uses the platform default charset. On JDK 18+ that is UTF-8 (JEP 400),
  and the data is ASCII.
- **Overflow:** the grand total of about 192 million kg is far below `Long.MAX_VALUE`.
- **Limit boundary:** `>` (not `>=`) means exactly 26,000 / 28,000 kg is legal. It must be kept
  identical.
- **Test data gap:** generated weights max out at 26,599 kg, so **no domestic container can ever be
  overweight** in the sample data. The domestic branch is never exercised by the harness.

### 1.4 Risk ranking

Ranked by **how likely an overweight container is to ship unnoticed**, so silence counts more than
frequency.

| Rank | Defect | Silent? | When it fires | What the business loses |
|----:|--------|---------|---------------|-------------------------|
| 1 | D1 Warnings-list race | Yes | Almost every busy run; every cold daily run | Specific overweight containers missing from the flag list |
| 2 | D2 Swallowed worker failures | Yes (stack trace only) | Whenever anything throws | Rest of a manifest, including its overweight containers |
| 3 | D3 Counter lost updates | Yes | Occasionally under load | Headline overweight count too low |
| 4 | D5 + D6 Handle leak, then skipped manifests | Mostly (one log line each) | Long busy days, Linux limits | Whole vessels missing from tonnage and flags |
| 5 | D4 Totals map corruption | Yes | Most busy runs | Tonnage wrong by up to 60%, vessel count wrong |
| 6 | D7 Unknown type ignored | Yes | Certain, from next quarter | Every transhipment container unflagged |
| 7 | D8 Ignored timeout | Yes | Very long runs only | Partial totals |

**Why D1 is the most dangerous for Dua Timber.** The business exists to stop overweight containers
sailing. D1 attacks exactly that output, in almost every busy run, and leaves **no trace at all**:
no crash, no log line, the count can even look right while the list of containers to pull is
short. D2 is a close second and makes things far worse, because it turns every crash into missing
manifests. But fixing D2 alone would still leave D1 silently dropping flags. Fixing D1 alone would
still leave any future exception silently truncating manifests, so both must go. D4 produces the
most dramatic numbers, but it corrupts the tonnage, not the overweight checks, so it ranks lower
for this business's specific risk.

### 1.5 What changed since the check-in

The committed [DIAGNOSIS.md](DIAGNOSIS.md) was written from the stress harness alone. Further
investigation refined three of its observations. The check-in is left as committed:

- *"Every error is an under-count"*: still true for the grand total and overweight counts, but the
  **vessel count can be too high** (up to 153 of 150, see D4).
- *"Crashes are intermittent (4-12 in 200)"*: true inside the warm harness. A **cold daily `run`
  crashed in 20 of 20** attempts (see 1.2), so for the real usage pattern crashes are routine.
- *"Crashes are not reported by the program"*: a stack trace does reach stderr in `run` mode, but
  the report still prints and the exit code is 0 (see D2).
- The JIT hypothesis is now better supported by the cold-run result, but it is still an inference,
  not a measurement.

---

## 2. Fixes

The defects were fixed in three incremental commits, each verified against the stress harness
before moving on, followed by a JUnit 5 test suite and the improvement beyond the brief.

| Defect | Root cause | Fix applied | Right tool for the job | Where |
|---|---|---|---|---|
| **D5** Handle leak | Reader opened and never closed | `try (BufferedReader reader = readerOpener.open(file))` plus NIO.2 `Files.newInputStream` with explicit `StandardCharsets.UTF_8`; reader count incremented only after open succeeds | Try-with-resources + NIO.2 | `ManifestTally.java`, `ManifestFiles.java` (`db84dc4`, `76a1fc5`) |
| **D1** Warnings list race | Shared `ArrayList` + O(n) check-then-act scan | Removed shared list; each worker appends to a private local `ArrayList`, returned inside an immutable `ManifestResult`; single-threaded merge deduplicates in O(1) with `LinkedHashSet` | Thread confinement + immutable records + `LinkedHashSet` | `ManifestResult.java`, `TallyResult.java`, `ManifestTally.java` (`8679ac8`) |
| **D3** Overweight counter race | Shared non-atomic `long` increment | Removed shared counter; each worker counts locally and the merge sums | Thread confinement | `ManifestResult.java`, `TallyResult.java`, `ManifestTally.java` (`8679ac8`) |
| **D4** Totals map corruption | Shared `HashMap` written concurrently during resizes | Removed shared map; each worker populates a private `HashMap`, copied via `Map.copyOf`; merge combines them with `totals.merge(vessel, kg, Long::sum)` on the main thread | Thread confinement + immutable `Map.copyOf` | `ManifestResult.java`, `TallyResult.java`, `ManifestTally.java` (`8679ac8`) |
| **D2** Swallowed worker failures | `pool.execute(...)` discards worker exceptions | Switched to `pool.submit(...)` returning `Future<ManifestResult>`; `future.get(...)` re-throws `ExecutionException`'s cause on the main thread, aborting the run cleanly; `finally` calls `pool.shutdownNow()` and awaits worker cleanup | `ExecutorService.submit` + `Future.get` | `ManifestTally.java` (`8679ac8`, `0305661`) |
| **D8** Ignored timeout | Return value of `awaitTermination` discarded | Single overall deadline (`System.nanoTime() + timeout.toNanos()`); each `future.get(remaining, NANOSECONDS)` throws `TimeoutException` if exceeded | Explicit deadline + timed `Future.get` | `ManifestTally.java` (`8679ac8`, `76a1fc5`) |
| **D6** Skipped manifests on I/O error | `catch (IOException)` printed one line and returned | Removed swallowing `catch`; `IOException` and `ManifestException` propagate out of `tally()`; `TallyRunner` prints `Tally aborted: ... No totals reported.` to `stderr`, prints nothing to `stdout`, and returns exit code `1` | Strict error propagation + fail-loud CLI | `ManifestTally.java`, `TallyRunner.java`, `BatchTally.java` (`76a1fc5`) |
| **D7** Unknown type silently ignored | `if DOMESTIC ... else if EXPORT ...` with no `else` and duplicated logic | Introduced `sealed interface Consignment permits Domestic, Export`, exhaustive `switch` expressions (no `default`) in `WeightRules`, and strict `ManifestParser` that rejects unknown types or malformed rows with file name and 1-based line number | Sealed interfaces, records, exhaustive pattern matching | `Consignment.java`, `WeightRules.java`, `ManifestParser.java`, `ManifestException.java` (`76a1fc5`) |
| **L18** "`final` means safe" | Mistook fixed reference for immutability | All cross-thread data objects (`Consignment`, `ManifestResult`, `TallyResult`) are `record`s that defensively copy collections via `Map.copyOf` / `List.copyOf` | True immutability | `Consignment.java`, `ManifestResult.java`, `TallyResult.java` |

### Stress-harness integrity note

The provided stress checks (comparing grand total, overweight container count, distinct flag count,
and readers opened vs closed against `data/EXPECTED.txt`) were kept intact (extracted into
`StressHarness`). Two minimal updates were required:
1. Reading the three metrics from the returned immutable `TallyResult` instead of the removed
   mutable fields.
2. Catching exceptions thrown out of `tally()` and counting them as crashed/wrong runs. Because
   `submit()`/`Future.get()` now surfaces worker exceptions to the caller instead of letting them
   escape to the default uncaught-exception handler, leaving the harness unchanged would have
   falsely reported "0 crashes" if a worker ever threw. Catching them keeps the harness honest.

---

## 3. Evidence (before and after)

All raw outputs are committed under `evidence/before/`, `evidence/step1_resources/`,
`evidence/step2_confinement/`, and `evidence/after/`.

### 3.1 Step-by-step progression (16 threads, 200 runs each)

| Stage | Wrong / 200 | Crashed / 200 | Correct / 200 | Readers opened / closed | Evidence |
|---|---:|---:|---:|---:|---|
| **Before** (original `1ce25e2`) | 200 | 10 | 0 | 30,000 / **0** | `evidence/before/stress_200x16.txt` |
| **After Step 1** (D5 try-with-resources only) | 200 | 7 | 0 | 30,000 / **30,000** | `evidence/step1_resources/stress_200x16.txt` |
| **After Step 2** (confinement + Futures + deadline) | **0** | **0** | **200** | 30,000 / **30,000** | `evidence/step2_confinement/stress_200x16.txt` |
| **After Step 3** (sealed types + strict parser + packages) | **0** | **0** | **200** | 30,000 / **30,000** | `evidence/after/stress_200x16.txt` |

Step 1 proves two things independently: the handle leak is unrelated to the concurrency races (totals
remained 200/200 wrong), and try-with-resources closed **all 30,000 readers even on the 7 runs where
workers crashed mid-file**.

### 3.2 Full stress matrix: before vs after

| Configuration | Before: wrong / crashed / correct | Before: readers closed | After: wrong / crashed / correct | After: readers closed | Evidence |
|---|---|---|---|---|---|
| 200 runs × 1 thread | 0 / 0 / 200 | 0 / 30,000 | **0 / 0 / 200** | **30,000 / 30,000** | `before/stress_200x1.txt` → `after/stress_200x1.txt` |
| 200 runs × 4 threads | 200 / 5 / 0 | 0 / 30,000 | **0 / 0 / 200** | **30,000 / 30,000** | `before/stress_200x4.txt` → `after/stress_200x4.txt` |
| 200 runs × 8 threads | 200 / 12 / 0 | 0 / 30,000 | **0 / 0 / 200** | **30,000 / 30,000** | `before/stress_200x8.txt` → `after/stress_200x8.txt` |
| 200 runs × 16 threads | 200 / 10 / 0 | 0 / 30,000 | **0 / 0 / 200** | **30,000 / 30,000** | `before/stress_200x16.txt` → `after/stress_200x16.txt` |
| 200 runs × 16 threads (repeat 2) | 200 / 4 / 0 | 0 / 30,000 | **0 / 0 / 200** | **30,000 / 30,000** | `before/stress_200x16_repeat.txt` → `after/stress_200x16_repeat2.txt` |
| 200 runs × 16 threads (repeat 3) | — | — | **0 / 0 / 200** | **30,000 / 30,000** | `after/stress_200x16_repeat3.txt` |
| 200 runs × 32 threads | 199 / 7 / 1 | 0 / 30,000 | **0 / 0 / 200** | **30,000 / 30,000** | `before/stress_200x32.txt` → `after/stress_200x32.txt` |
| 200 runs × 64 threads | — | — | **0 / 0 / 200** | **30,000 / 30,000** | `after/stress_200x64.txt` |
| **Soak: 2,000 runs × 16 threads** | — | — | **0 / 0 / 2,000** | **300,000 / 300,000** | `after/stress_2000x16.txt` |

Across **3,600 post-fix stress runs** (540,000 manifest file reads) spanning 1 to 64 threads:
**3,600 correct, 0 wrong, 0 crashed, 540,000 / 540,000 readers closed.**

### 3.3 Cold daily runs (`java BatchTally run`, 20 fresh JVMs)

| Metric | Before (`evidence/before/run_mode_cold_20x.txt`) | After (`evidence/after/run_mode_cold_20x.txt`) |
|---|---|---|
| Runs with worker crashes | **20 / 20** (6–18 `ConcurrentModificationException`s each) | **0 / 20** |
| Vessels reported (expected 150) | 148–153 | **150** every run |
| Grand total (expected 191,802,923 kg) | 138,060,626 – 186,965,263 kg | **191,802,923 kg** every run |
| Overweight count (expected 251) | 225–247 (4–26 missed per run) | **251** every run |
| Byte-for-byte identical across all 20 runs | No | **Yes (20 / 20)** |

### 3.4 Output compatibility, failure paths, and unit tests

- **Byte-for-byte output compatibility** (`evidence/after/output_diff_vs_original_1thread.txt`):
  the fixed 8-thread output is **byte-for-byte identical** to the unmodified starter (`1ce25e2`)
  executed safely on 1 thread.
- **Failure-path verification** (`evidence/after/failure_paths.txt`, tested against temporary copies
  so `data/` stays untouched):
  - Unknown type (`TRANSHIPMENT`) → exit `1`, empty `stdout`, `stderr`: `Tally aborted: VESSEL_002_manifest.log line 61: unknown consignment type 'TRANSHIPMENT'. No totals reported.`
  - Malformed weight (`twenty_thousand`) → exit `1`, empty `stdout`, `stderr` names file and line 1.
  - Missing directory and unreadable manifest inside a worker → exit `1`, empty `stdout`, clear error on `stderr`.
- **JUnit 5 test suite** (`mvn test`, **38 / 38 passing**): closes the sample-data gap identified in
  §1.3 by explicitly testing domestic containers at `28,000 kg` (legal) and `28,001 kg` (overweight),
  export boundaries (`26,000` vs `26,001`), malformed rows, record immutability/defensive copying,
  reader closure on parse failure, `IOException` propagation, timeout enforcement, thread
  interruption, non-positive thread rejection, empty manifests/directories, CLI option validation,
  and atomic report writing. (The one-off `tools/CrashProbe.java` script that inspected the broken
  starter's mutable fields was removed once those fields were eliminated so every `.java` file in
  the repository compiles cleanly; its output stays in `evidence/before/crash_probe.txt` and its
  source remains in commit `7b1e0bc`.)

---

## 4. Design decisions

### 4.1 Thread confinement + immutable merge vs concurrent collections vs `synchronized`

| Option | Pros | Cons | Decision |
|---|---|---|---|
| **Coarse `synchronized` blocks** | Easy to add | Serialises workers or adds lock contention on every one of 9,000 records; easy for a future maintainer to miss a lock on a new field | Rejected |
| **Synchronized collections** (`Collections.synchronizedMap`/`List`) | Drop-in wrapper | Does **not** fix compound actions (`getOrDefault` + `put`, iterate-then-add); still throws `ConcurrentModificationException` on unlocked iteration | Rejected |
| **Concurrent collections + atomics** (`ConcurrentHashMap.merge`, `LongAdder`, `ConcurrentHashMap.newKeySet`) | Genuinely parallel, lock-free/striped, minimal structural change | Still shares mutable state across threads; every future addition (e.g. a per-type subtotal for transhipment) must remember to pick a thread-safe type and atomic compound ops; `newKeySet()` gives non-deterministic warning order | Runner-up |
| **Thread confinement + immutable merge** (chosen) | **Zero shared mutable state** while workers run; parsing stays 100% parallel; per-file code is ordinary single-threaded Java so future changes cannot easily reintroduce races; failed tasks discard cleanly without polluting shared state; deterministic file-then-line output order for free | Holds 150 small `ManifestResult` objects in memory until merge (a few KB here) | **Chosen** |

**Memory visibility guarantee:** `Future.get()` establishes a **happens-before** edge between every
write performed by a worker task and the main thread reading the returned `ManifestResult`
(JLS §17.4.5 / `java.util.concurrent` memory consistency properties). Combined with defensive copying
into `final` record components (`Map.copyOf`, `List.copyOf`), the single-threaded merge requires no
locks and has no visibility hazards.

**When confinement would *not* be the right tool:** if workers needed to coordinate mid-run (e.g. a
live shared cache) or if each partial result were gigabytes in size, concurrent collections or
streaming reduction would be preferred. Manifest tallying is embarrassingly parallel with small
per-file summaries, making confinement the cleanest fit.

### 4.2 How the new `TRANSHIPMENT` consignment type slots in safely

The brief warns that next quarter a second port will introduce a third consignment type,
**transhipment loads**, with its own weight rules, and nothing must be silently missed.

The codebase is structured around clean package boundaries (`com.duatimber.domain`,
`com.duatimber.io`, `com.duatimber.tally`):

1. **Closed domain model (`Consignment`)**: `public sealed interface Consignment permits Domestic, Export`
   with immutable `record` subtypes and shared type-code constants (`DOMESTIC_CODE`, `EXPORT_CODE`).
   Unlike a regular `interface` (which is open, forcing `switch` to require a `default` branch), a
   `sealed interface` tells the Java compiler the exact, complete set of permitted types. Unlike a
   plain `enum` tag, each `record` subtype can also carry type-specific fields next quarter (e.g. a
   relay port or customs code for `Transhipment`).
2. **Exhaustive rules (`WeightRules`)**: `legalLimitKg(Consignment)` and `typeLabel(Consignment)`
   are **exhaustive `switch` expressions with no `default` branch**. When a developer adds
   `record Transhipment(...)` to `Consignment`'s `permits` clause, **compilation fails immediately**
   at every `switch` over `Consignment` until `Transhipment` is explicitly handled. Any future
   rules class (e.g. port fees or customs checks) that switches on `Consignment` inherits the same
   compile-time guarantee automatically.
3. **Zero per-type duplication in the tally loop (`ManifestTally`)**: the original duplicated the
   totalling, counter, and warning logic inside `if (DOMESTIC)` and `else if (EXPORT)`. Now
   `ManifestTally` operates purely on `Consignment` and `WeightRules` — there are **no per-type
   branches** in the tallying or concurrency code, so adding a third type cannot reintroduce a race
   or be forgotten during totalling.
4. **Honest limit at the text boundary (`ManifestParser`)**: `ManifestParser` switches on a raw
   `String`, which is an open type, so its `switch` must have a `default ->` branch. That means the
   **compiler does not catch** a forgotten `case "TRANSHIPMENT"` in `ManifestParser` the way it
   catches `WeightRules`. Instead, that single boundary is protected by **failing loudly at
   runtime**: the `default` branch throws `ManifestException` with the exact file name, 1-based line
   number, and unknown value, aborting the run with exit code `1` rather than silently dropping the
   record as the original `if/else if` did.

### 4.3 Fail loudly vs partial report on error

When a manifest cannot be read (`IOException`), contains a malformed line or unknown type
(`ManifestException`), or exceeds the deadline (`TimeoutException`), `TallyRunner` prints a
specific diagnostic to `stderr`, prints **no totals** to `stdout`, and returns exit code `1`
(which `BatchTally.main` passes to `System.exit`).

- **Why not skip the bad manifest and print a partial total?** A normal-looking total that quietly
  omits one vessel is the exact failure mode that made Dua Timber's clerks stop trusting the tool.
  A complete tally over 150 files runs in well under a second, so fixing the bad file and re-running
  is fast and safe.
- **Resource cleanup on failure:** `ManifestTally`'s `finally` block calls `pool.shutdownNow()` and
  waits briefly (`pool.awaitTermination(5, SECONDS)`, preserving interrupt status) so interrupted
  workers finish exiting their try-with-resources blocks before `tally()` returns or throws.

### 4.4 Package layout and testability without mocking frameworks

Responsibilities are split into focused packages:
- `com.duatimber.domain` (`Consignment`, `WeightRules`)
- `com.duatimber.io` (`ManifestParser`, `ManifestException`, `ManifestFiles`, `OverweightReportWriter`)
- `com.duatimber.tally` (`ManifestResult`, `TallyResult`, `ManifestTally`)
- `com.duatimber.cli` (`TallyRunner`, returning an exit code with no `System.exit` calls)
- `com.duatimber.tools` (`StressHarness` with instance-scoped `CountingReaderOpener` — zero static
  counters — and `SampleDataGenerator`)
- `BatchTally` remains in the default package as a thin entry point so both
  `java -jar target/dua-timber-exporters.jar ...` and `java -cp target/classes BatchTally ...`
  remain compatible.

`ManifestTally` accepts a `@FunctionalInterface` (`ReaderOpener`) rather than hard-coding
`Files.newBufferedReader`. Production runs pass `ManifestFiles::openUtf8Reader`; `StressHarness`
passes a per-run `CountingReaderOpener`; JUnit 5 tests inject lambdas for in-memory manifests,
simulated `IOException`s, slow readers, and open/close counters — giving full unit coverage
without Mockito or any runtime dependencies.

---

## 5. Improvement beyond the brief

### What was added
**Complete overweight container report export** (`--report <path>`), implemented in
[`com.duatimber.io.OverweightReportWriter`](src/main/java/com/duatimber/io/OverweightReportWriter.java)
and wired into `BatchTally run` (`java -cp target/classes BatchTally run --report target/overweight-report.txt`).

### Why it matters to Dua Timber
The original program prints only **5 example warnings** to the console:

```text
251 containers over their legal limit, for example:
  Overweight: DUA001-23 on VESSEL_001, 26334 kg (export limit 26000)
  ... (4 more)
```

Even with every concurrency bug fixed, **246 of the 251 overweight containers are never shown on
screen**. The brief explains that clerks went back to checking manifests by hand because missing an
overweight container causes fines or refused shipments; without a complete list of *which*
containers to pull from each vessel, the console summary alone still leaves clerks unable to act on
the remaining 246 flags.

### How it is engineered safely
- **Backwards-compatible:** running `BatchTally run` without `--report` creates no extra files and
  produces byte-for-byte identical output. Even with `--report`, `stdout` remains unchanged (the
  confirmation line goes to `stderr`).
- **Atomic write (no half-written reports):** `OverweightReportWriter` writes the full UTF-8 report
  (summary header + all 251 flags in deterministic vessel-then-container order) to a temporary file
  in the target directory inside try-with-resources, then moves it into place with
  `Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)` (with fallback to `REPLACE_EXISTING` on
  filesystems that do not support atomic moves). On any error, the temporary file is deleted.
- **No partial reports on tally failure:** the report is written only *after* `tally()` completes
  successfully and *before* printing totals to `stdout`. If a manifest fails, no report file is
  created; if writing the report itself fails, the run aborts with exit code `1` and prints no
  totals.
- **Verified:** covered by 4 JUnit 5 tests in `OverweightReportWriterTest` and an end-to-end CLI
  check saved in `evidence/after/overweight_report_check.txt`.
