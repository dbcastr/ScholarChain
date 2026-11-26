# Phase 15 agent report 104: storage-engineer, deterministic LoaderScaleSuite concurrency tests (work order 78)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.
- **Orchestrator verification:**
  - only modules/storage/src/test/scala/scholarchain/storage/loaders/LoaderScaleSuite.scala changed;
  - `git diff HEAD -- modules/storage | sha256sum` = 387664142c02900cf93fa84441fc0f99ecbe206499718d08271e8c35b62a12c5;
  - the infra/scripts diff is unchanged (985fbbea…).

STATUS: COMPLETE
OWNER: storage-engineer

## Diagnosis
- **No production bug.** BoundedParallel checks `stopped` before each dispatch and sets it right after a stop result or a throwable. Elements already running finish.
- The old bound `started < 20 + 2*4 + 1` assumed the workers moved in lockstep. If the thread running element 20 was descheduled in `Thread.sleep(1)`, the others could legally dispatch more elements before the stop existed, so 31 is legal.
- The fatal-error test (`started < 17`) had the same flaw.
- BoundedParallel.scala is byte-identical to HEAD (sha256 fdbf57d6…d23c).

## Changes (test only, 87 insertions, 26 deletions)
- **New helper `StopGate(concurrency, stopAt)`:** latches plus a `Thread.join` on the stop element's thread put a happens-before edge after `stopped.set(true)`. Every later element is therefore dispatched after the stop is visible.
  - Its 30 s waits fire only on a broken executor. Timeouts are recorded and asserted empty.
- **Stop test, now exact:**
  - sequential: Some(0..10) followed by 39 Nones, and 11 starts;
  - parallel (4 workers, stop at 20): the started set equals {0..20}, and the results are Some(0..20) followed by 479 Nones.
- **Fatal-error test:** the StackOverflowError reaches the caller, and the started set equals {0..7}.
- **InFlightStore:** the 2 s latch timeout is now the `waitMillis` parameter (30 s for parallel cases; returns early). The sequential case keeps 2 s.

## Validation
- **Stability:** LoaderScaleSuite 20/20, and 10 consecutive runs at 20/20.
- **Mutations** (BoundedParallel restored afterwards):
  - M1: stop ignored, so the sequential assertion fails;
  - M1b: stop ignored on worker threads only, so the startedSet assertion fails (no hang);
  - M2: no stop on a throwable, so the fatal test fails;
  - M3: no `!stopped.get` checks, so both parallel tests fail.
- **`sbt -batch check`:** exit 0.
  - The first attempt failed scalafmtCheck; the agent ran storage/Test/scalafmt, then the second attempt passed.
  - Per-project totals 402, 402, 159, 526 (+2 ignored), 445 (+3 ignored), 224, 125, 137, 15, 286, 5, 5, all with 0 failures.
  - `[info] markTestRun: all check steps passed; touched …/.claude/.last-test-run`

## Risks
- The helper relies on BoundedParallel dispatching groups in index order.
- `Refs.live()` (GC reachability) still sleeps 20 ms. Out of scope, and not observed to flake.
