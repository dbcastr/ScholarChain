# Phase 06 repair loop 01

Routed by: orchestrator. Date: 2026-10-27.

## Findings routed

Source: `review-report.md` (code-reviewer, round 1, verdict `REQUEST_CHANGES`). 3 major + 6 minor findings,
all in `modules/spark/**`. Owner for every finding: `spark-engineer`.

No finding required a change in another owner's territory. The reviewer confirmed that `core` already
supports what M2 needs (`ResearcherMetrics.validator` has a `publicationCount == 0` branch), and that
no build change is implied, so no `BLOCKED-ON` was raised and no dependency edge changed.

| ID | Severity | Finding | Primary location |
|---|---|---|---|
| M1 | major | `DistanceEstimateRow.sampledRoots` records the configured roots-per-component, not the number actually sampled | `analytics/PathEvidence.scala:295-301,309`, `analytics/Paths.scala:18` |
| M2 | major | A canonical researcher can vanish from `researcher-metrics` in every window with no reject row | `metrics/WindowAnalytics.scala:401-424,188-201`, `metrics/TeamStats.scala:59-82` |
| M3 | major | The no-driver-collection static scan omits `fold`/`reduce`/`treeReduce`/`aggregate`/`lookup`/`show` and matches `take(` only on a 7-name receiver whitelist | `test/.../runtime/DriverCollectionGuardSuite.scala:24-39` |
| m1 | minor | `Rows.scala` scaladoc claims every row passed a core validator; nine exported row types have no validator | `exports/Rows.scala:20-21` |
| m2 | minor | `BridgeRow.distinctCommunitiesConnected` hardcoded `0L` on betweenness rows; inapplicable fields indistinguishable from true zero | `metrics/WindowAnalytics.scala:595,573-574` |
| m3 | minor | Community limitation text calls the tie-break "fixed" although it is configuration | `metrics/WindowAnalytics.scala:540-543`, `algorithms/LabelPropagation.scala:35-36` |
| m4 | minor | Committed config comment asserts an A/B tie-break result the archived evidence cannot support | `config/spark-local-bounded.yaml:54-58` |
| m5 | minor | Provenance uses the derived canonical ID where the real upstream source-record ID is in hand | `graph/CanonicalGraph.scala:307-321,269-284,323-358` |
| m6 | minor | Checkpoint directory inside the published run directory; `_checkpoints/` declared in no manifest | `pipeline/GraphAnalyticsPipeline.scala:178` |

Additionally passed to the owner from the reviewer's risk list, for judgment rather than as findings:
`KCore` neighbour histogram not deduplicated (`KCore.scala:63-72`); the config cross-check omitting
`bridge.parameters.sampledSources`; and the `Bounded` process-global singleton coupling.

## Orchestrator verification before routing

The three major findings were checked independently rather than taken on the reviewer's word:

- **M3 confirmed.** `grep` over `modules/spark/src/main/scala/` found three `.fold(` calls outside
  `runtime/Bounded.scala` (`report/Reports.scala:45`, `metrics/WindowAnalytics.scala:270`, `:320`), and
  reading `DriverCollectionGuardSuite.scala:24-39` confirmed the `forbidden` list omits
  `fold`/`reduce`/`treeReduce`/`aggregate`/`lookup`/`show` and that `rddTake` carries the seven-name
  receiver whitelist. Qualification recorded for the owner: those three calls are `RDD.fold` returning
  **scalars**, not rows, so they are not live driver-collection violations. The defect is the strength of
  the regression barrier, which advertises more than it enforces — not current behavior.
- **M2 confirmed.** The ER input holds **42** canonical researchers (`wc -l` = 42 on
  `researchers/part-00000.jsonl`; 42 distinct `researcherId`), while
  `reports/spark-run-report.json` reports `researchers: [41, 25, 14]` and `metricsRows: [41, 25, 14]`
  with `integrityViolations: {"total": 0, "byStageAndCode": []}`. One real researcher is absent from the
  all-covering window with no violation row: silent data loss.
- **M1 confirmed.** `BoundedPaths.sampleRoots` reduces with `.take(perComponent)` per component
  (`BoundedPaths.scala:190-194`), while `PathEvidence.scala:295-301` passes `settings.sampleRoots` into
  `Paths.distanceStats`, which surfaces as `s.sampledRoots` on the row. A component smaller than the
  configured value therefore records a root count larger than the number of roots that existed.

## Routed work order

`spark-engineer` was re-invoked in a fresh context with all nine findings, their verified failure
scenarios, the M3 qualification above, and the standing Phase 6 constraints (Scala 2.13 / `core2_13`
only, `spark-sql % Provided` only, AWS-free `sbt check`, EMR run still deferred, one sbt process at a
time, no commits).

Evidence required on return: exact `sbt check` output, `packageJobs`/`verifyJobJar`, and a fresh local
bounded end-to-end run through the Hadoop and entity-resolution CLIs; for M2, proof that all 42 canonical
researchers are accounted for in the all-covering window as metric rows or explicit violation rows; for
M1, the actual per-component root counts; for M3, the strengthened scan catching a deliberately planted
offender rather than only reporting zero.

## Outcome

Pending. Re-review by `code-reviewer` is required after the repair; the phase gate gives `APPROVE` as a
condition of done.
