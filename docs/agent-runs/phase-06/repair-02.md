# Phase 06 repair loop 02

Routed by: orchestrator. Date: 2026-10-27.

## Findings routed

Source: `review-report-02.md` (code-reviewer, round 2, verdict `APPROVE`). The review gate was already met;
these three minor findings were introduced by repair loop 01 itself and the reviewer stated its approval
did not depend on them. Owner for all three: `spark-engineer`. Report: `agent-report-03.md`.

| ID | Finding | Primary location |
|---|---|---|
| R2 | The new k-core duplicate-pair test is non-discriminating — it would also pass against the pre-repair implementation; and the owner's stated justification for the change was unsound | `test/.../algorithms/AlgorithmSuite.scala:158-178`, `algorithms/KCore.scala` |
| R1 | A third, undocumented scan blind spot: an RDD held in a collection, and everything derived from it, is invisible to `DriverActionScan`; live instances in `Betweenness` | `test/.../runtime/DriverActionScan.scala:98-99,214-242`; `algorithms/Betweenness.scala:68,107,112-113` |
| R3 | The consumer-facing load manifests do not state the window-graph exclusion rule, so a Phase 7 loader can build a self-inconsistent store | `exports/LoadManifests.scala:76-84,115-122` |

## Why this loop was routed rather than deferred

The review gate (`APPROVE`) was satisfied before this loop, so routing it was a judgment call rather than a
gate requirement. R2 decided it: the repository's definition of done requires that "every behavior change
has a feature test in the owner's module test tree that would fail if the behavior were broken". A test that
cannot fail is the one defect class the definition of done names explicitly, so it should not enter the
phase commit. R1 and R3 are cheap and well-specified, so they were bundled rather than carried as debt —
R3 in particular is a Phase 7 handoff defect, and closing it here costs less than discovering it as an
inconsistent store later.

The human architect was told the gate was already met and that scaling this loop away was their call.

## Orchestrator verification after the repair

- **Restoration after the two deliberate reverts is byte-exact.** `sha256(KCore.scala)` =
  `9a8c578051e0d6b34c6445f968859dcf8d5b8aa24824f6dd5988312107594b78` and
  `sha256(DriverActionScan.scala)` = `599a03cc7738087a457dce99c15c1e2e87a50b4fc1815ae70bad2ba7d2ac7a0f`,
  both identical to the values reported pre-revert. No reverted shape, debug marker, or planted offender
  remains in either file.
- **R3 text is on disk, not merely in source.** The `neptune.json` and `dynamodb.json` of the fresh run each
  carry two `windowGraphExclusion` occurrences, and the rule text names `EDGE_WITHOUT_PUBLICATION`.
- **The fixes changed no computed value.** The fresh run (written to a different output directory,
  `graph-r2/`) produced run ID `run-58cf7c62f7c8b140641dcb8afea494475ce69794ecc442380d18533aa1019130` —
  bit-identical to repair loop 01's run in `graph-final2/`. The run directory is still a content address of
  the run manifest with no wall-clock input.
- **Scope and marker.** `git status --porcelain` shows changes confined to `modules/spark/{config,src}` plus
  `docs/agent-runs/phase-06/`; no source file is newer than `.claude/.last-test-run`, so the reported
  `sbt check` is not stale. The documented quote-literal claim was checked: 0 occurrences of `'"'` in
  `modules/spark/src/main/scala`.

## Evidence observed by the owner

`sbt check` exit 0 (392 s), 96 `sparkAnalytics` tests (was 92), 0 failed, 0 ignored; `packageJobs` exit 0
with all three job jars policy-clean. Both discrimination demonstrations were performed and reported in
both directions: reverting `KCore` made the new test fail on the predicted value (`v -> 2` instead of
`v -> 1`), and reverting the scan made both new checks fail; each file was then restored and re-run green.

## Outcome

All three findings closed. No `BLOCKED-ON` raised; no other owner's territory touched; no new dependency.

**Not re-reviewed.** These changes postdate the round-2 `APPROVE`. They are a corrected code comment, four
type annotations, a widened test-only static scan, a new test fixture, descriptive manifest text, and a new
3-test suite — no production algorithm changed, and the identical run ID is evidence of that. A round-3
review is available at the human architect's discretion but was not treated as required, since the gate
condition was met before this loop began.

## Open item for the human gate (not a finding)

`sbt check` runs near this machine's memory ceiling: during this loop `free` showed swap fully consumed
(2048/2048 MB) by pre-existing processes and free memory dropping to 81 MB mid-run, and in repair loop 01
one attempt was lost to swap exhaustion with a Spark heartbeat loss. Both runs here completed cleanly in
~392 s. spark-engineer correctly declined to touch `Test/javaOptions`, which is build-engineer's territory.
If this recurs, the route is a `BLOCKED-ON build-engineer` for the test JVM settings, not a Spark change.
