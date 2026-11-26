# Phase 15 work order 78: storage-engineer, make the LoaderScaleSuite stop-bound test deterministic

Issued by the orchestrator on 2026-11-26.
- **Evidence:** in scripts/check.sh run target/check/20261126T015108Z-8157b5427a17 (G5, `sbt check`), test "BoundedParallel: no element starts after a stop result; sequential stops exactly there" failed at modules/storage/src/test/scala/scholarchain/storage/loaders/LoaderScaleSuite.scala:653: `assert(started.get < 20 + 2 * 4 + 1, ...)` failed with 31 (1 of 20 tests in the suite).
  - The test uses 4 workers and `Thread.sleep(1)` per element, so how many elements start before the stop at element 20 is observed depends on scheduling.
  - It passed in every earlier check. No modules/** file has changed since dfeca3d.
- **Only one agent runs at a time.**

## Task
1. **Diagnose:** read BoundedParallel's contract (where the stop is observed, and how many elements may be in flight or start after a stop result). Decide whether 31 is a contract violation (a production bug) or only a scheduling-dependent bound in the test.
   - If it is a production bug, fix BoundedParallel and say so explicitly.
   - Otherwise, make the test deterministic.
2. **Make the test deterministic.** For example, gate the workers with latches so the stop is observed at a controlled point, and assert the real invariant: no element whose index is dispatched after the stop result has been seen starts, and every result beyond the stop is None.
   - Avoid `Thread.sleep`-based timing bounds.
   - The test must still fail if BoundedParallel ignored the stop. Show this by mutation, then restore the code.
3. Check the other BoundedParallel and concurrency tests in LoaderScaleSuite for the same timing pattern, and fix them the same way if they have it.

## Validation and limits
- `sbt -batch check` with its exact result line; markTestRun must run.
- Write only modules/storage/**. No commit, no AWS.
- **The working tree** has uncommitted infra/** and scripts/** changes (infra-engineer's work orders 74 and 76) and orchestrator files under docs/agent-runs/**. Leave them untouched; do not stash, revert or reset.
- Report `git diff HEAD -- modules/storage | sha256sum`.
