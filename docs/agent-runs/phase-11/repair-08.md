# Phase 11 repair 08: F1, oversize-team works missing from the edge-derived metrics (spark-engineer)

## Rerun evidence from the previous step

- `agent-report-06.md` (entity-resolution-engineer, F2 and D2): `STATUS: COMPLETE`.
- Changes:
  - F2: assignments with UNRESOLVED links are capped strictly below the accept threshold, so rag returns LowConfidence instead of Resolved. No storage or rag change was needed.
  - D2: a candidate whose two records share one work ID is now `CandidateReject(SAME_WORK_ID)`.
  - Extra: `WORK_ID_MISMATCH`.
- 10 new ER tests. 8 of them were shown to fail on the HEAD code.
- Gold-set metrics are byte-identical before and after (none: P 1, R 0.9497, F1 0.9742).
- **`sbt check`: exit 0.** "markTestRun: all check steps passed; touched .../.claude/.last-test-run", elapsed 442 s.
  - adversarialTests 274/274; entityResolution 140; storage 391 (2 ignored); rag 260 (3 ignored); services 194; hadoop 101; spark 119; core 364 ×2.
  - Explicit `contractTests/test`: 5/5.

## Items carried to the human gate (not routed for autonomous change)

- Match-policy review:
  - Should the assignment-confidence rule change carry a new ER policy label (it is still `er-policy-v2`)?
  - Should an ACCEPTED link that clustering blocked (CLUSTER_CONSTRAINT → CONFLICT) also lower confidence?
- An unverified invariant: the `clustersWithInternalConflict` throw depends on `Features.researcher` giving a symmetric verdict for equal-ORCID pairs.
- The 5 AMBIGUOUS gold items from Phase 05 are still awaiting human labels.
- Added to the test-engineer rerun step: a cross-module test, ER output → storage name index → rag resolver, proving that an open identity link resolves as LowConfidence.

## Finding routed

- **F1 (major, `review-report.md`):**
  - Works with more than `maxPairExpansionTeamSize` authors produce authorships but no pairs in Hadoop, and an oversize-teams record that Spark never reads (`HadoopExport.scala:78-87`, `TeamStats.scala:59-82`, `WindowAnalytics.scala:158-235`).
  - The team measures count the work, but the edge-derived measures do not: distinct coauthors, weighted degree, component, community, k-core, paths, bridges.
  - The result is "0 distinct coauthors" or a singleton component, served as VERIFIED with no flag.
- **Carried from repair-04:** confirm that `graph-metrics-v1`, the value domain-engineer aligned in the core example's `servicesRuntime.binding.metricVersion`, is the intended deployment metric label. If it is not, say which label is intended.

## Owner and change

- spark-engineer, fresh context. Consume the oversize-teams output and choose one of these:
  - count those coauthors in the degree measures without materializing pairs;
  - or mark the affected metric rows so that the runtime cannot serve an incomplete edge-derived value as exact.
- Surface the exclusion in the run report and in the evidence. Add known-graph tests in `modules/spark/src/test/**`.
- Edits only under `modules/spark/**`.
  - If a core field is needed (for example a completeness flag on ResearcherMetrics), return `BLOCKED-ON domain-engineer`.
  - If storage or rag must honour it, return `BLOCKED-ON` those owners, with exact details.
- Run `sbt fmt`, then `sbt check`, which must stay green.
