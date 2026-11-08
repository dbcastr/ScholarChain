# Phase 11 agent report 05: storage-engineer, repair-06 (D1)

Archived verbatim by the orchestrator from the storage-engineer's final report.

```text
STATUS: COMPLETE (D1 is fixed. `sbt check` still exits 1, but the only failure left is the expected D2.)
OWNER: storage-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-06.md (D1, plus the carried ER policy label item)

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/neptune/SupportingEvidenceScopeSuite.scala (10 feature tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/neptune/NeptuneLoadPlanner.scala
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml (line 89: "er-v1" changed to "er-policy-v2")
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/StorageComponentsSuite.scala (the name-index tests now read the ER policy label from config instead of a hardcoded "er-v1")

WHAT CHANGED (D1):
- The planner used to group supporting rows by edgeId alone. It now keeps each row whole per edgeId and checks it against the edge that claims it.
- Each candidate edge carries a new public `CoauthorEvidenceScope`: coauthorEdgeId, the researcher pair, the window, the graph policy, the runId, and the first and last collaboration years. It is built by `coauthorScope(CoauthorEdge)` or `graphEdgeCoauthorScope(GraphEdge)`.
- New public `NeptuneLoadPlanner.supportingRowMismatch(SupportingWork, CoauthorEvidenceScope): Option[String]`. A row counts as evidence only when all of these match the edge:
  - edgeId
  - researcherA and researcherB
  - window
  - runId
  - `CoauthorEdgeId.of(row pair, row window, edge.policyVersion) == row.edgeId`. The row has no policy column, so this formula is how the policy gets checked.
- Which rejects I chose, and why:
  - A mismatched row is refused as **CONTRACT_VIOLATION**. Dataset `supporting-work-ids`, key = edgeId, with runId and payloadHash. Reason: the row contradicts the core stable-ID formula it claims, so the row itself is what's wrong.
  - The edge is then judged on its consistent rows only. If they don't account for it, the edge is **MISSING_EVIDENCE**, with detail "no supporting-work rows for <id> that name its pair, window ..., run and policy", or a count mismatch.
  - So both failing inputs now produce two typed rejects: one for the row and one for the edge.
  - A stray mismatched row next to complete, correct rows is refused on its own and the edge still loads. It is never silent.
- Each refused row is reported once (deduplicated by row location and payload hash).
- Rejects are sorted, so the planHash and the reject list do not depend on row order. A test covers this.
- I deliberately did not change the manifest `invariants` text. load-plan.json is written put-if-absent, so changing the text could clash with a manifest already written for the same plan hash.

OTHER SINGLE-ID JOINS (task 2):
Three gaps were confirmed and fixed, all in NeptuneLoadPlanner:
1. **graph-edges mode, `coauthorEdgeId` property.** It was only checked for shape and for being present in sourceEvidence. A graph edge between A and B could point at another collaboration's evidence list. The property must now equal `CoauthorEdgeId.of(fromId, toId, windowStartYear, windowEndYear, policyVersion)`. Otherwise the edge is MISSING_EVIDENCE ("... is not the coauthor edge ID ..."). This mirrors how Spark's `CoauthorGraph.buildEdge` builds it.
2. **Supporting works were joined by (edgeId, workId), ignoring the year.** Two consistent rows that give one work different years are now CONFLICTING_DUPLICATE, and that work does not count, which then shows up as an edge count mismatch.
3. **First and last collaboration years were never checked against the evidence.** They must now equal the minimum and maximum of the supporting-work years, as Spark computes them. Otherwise the edge is MISSING_EVIDENCE ("collaboration years X-Y != supporting-work years A-B").

Checked and left unchanged, because no gap was found:
- MetricsLoader: rows are keyed by (researcherId, window, metricVersion), and a different graphPolicyVersion under the same key already becomes CONFLICTING_DUPLICATE.
- ResearcherNameIndexLoader: decisions joined to researchers by targetId are both already checked for the load's run and policy (RUN_MISMATCH and POLICY_MISMATCH). Institution names are joined by nodeId after a graph-run check, and Institution nodes have no window or pair.
- Representative work to Work vertex: Work vertices have no pair or window.
- Evidence paths: storage loads no evidence-path dataset. `rag/ingest/BoundedIngestion.scala` reads Spark rows, but that is rag territory and I did not review it for this.

CARRIED ITEM: No storage test pinned "er-v1" on purpose. StorageComponentsSuite asserted it only because that was the config value. That test now reads `cfg.entityResolution.policyVersion`, checks that it equals "er-policy-v2", and uses "er-policy-v1" as the other policy that should be refused. No other storage resource or test depends on the ER label in config. The `sc-researcher:er-v1:` IDs in fixtures are only ID strings and are unaffected.

COMMANDS RUN (one sbt process at a time; none are left running):
1. `sbt -batch fmt storage/test`: the first attempt failed to compile on an operator-precedence error in my new code. I fixed it, and the rerun passed: "Passed: Total 391, Failed 0, Errors 0, Passed 391, Ignored 2".
2. `sbt -batch check`: exit 1. markTestAttempt touched `.claude/.last-test-attempt`. markTestRun did not run, so `.last-test-run` is still stale because of D2.
3. `sbt -batch contractTests/test`: "Passed: Total 5, Failed 0, Errors 0, Passed 5".

TEST RESULTS (`sbt check`, totals summed from the per-suite "Test run ... finished" lines):
| Project | Total | Failed | Ignored |
|---|---|---|---|
| core | 364 | 0 | 0 |
| core (second cross-build) | 364 | 0 | 0 |
| entityResolution | 130 | 0 | 0 |
| hadoop | 101 | 0 | 0 |
| sparkAnalytics | 119 | 0 | 0 |
| storage | 391 | 0 | 2 |
| rag | 260 | 0 | 3 |
| services | 194 | 0 | 0 |
| adversarialTests | 274 | 1 | 0 |

- adversarialTests reported "Failed: Total 274, Failed 1, Errors 0, Passed 273".
- The only failure is `EntityResolutionAdversarialSuite.scala:456` (D2, entity-resolution-engineer): "IllegalStateException: invalid MatchDecision ... SELF_PAIR".
- GraphAdversarialSuite: 30 total, 0 failed, so `:353` and `:368` now pass.
- contractTests: 5 passed, 0 failed.

VALIDATION RESULTS:
- `sbt fmt` was applied, and the format check inside `sbt check` passed.
- Existing storage tests still pass unchanged. That includes NeptuneLoadSuite, whose detail strings "no supporting-work rows" and "jointPublicationCount 2 != 1" are still produced.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- Plan files and planHash are unchanged for valid input; the new checks only add rejects.
- A test asserts that reversed row order gives the same planHash and the same rejects.
- Supporting rows are still read through the bounded `rows()` iterator, so maxRecords still refuses a partial plan. Held rows are bounded by maxRecords.
- No AWS calls. No load test run (none required by this work order).

New feature tests in SupportingEvidenceScopeSuite (each named one fails on the old planner):
- Wrong pair: the edge loaded with no rejects. Now CONTRACT_VIOLATION plus MISSING_EVIDENCE, and nothing else.
- Wrong window: same.
- One of two rows forged: loaded before.
- Stray row: refused silently? No, before it was ignored silently.
- Conflicting work years: loaded before.
- First and last year mismatch: loaded before.
- graph-edges mode, borrowed coauthorEdgeId: loaded before.
- graph-edges mode, row check: loaded before.
- Row-order independence of the refusals.
- Direct checks on `supportingRowMismatch`: policy, run, window, and another edge's ID.

I did not separately revert the fix and run the suite to see these fail; the "fails without the fix" claims come from reading the old code.

ASSUMPTIONS:
- Spark writes exactly one year per (edge, work), and first/last are the min/max of those years. I confirmed this in `modules/spark/.../graph/CoauthorGraph.scala` (pairWork reduceByKey min, and the aggregated min/max).
- graph-edges COAUTHORED_WITH properties carry integer window and year values; the core GraphEdge validator already requires them.

RISKS:
- Supporting rows whose edgeId matches no selected edge are still ignored without a reject. They back nothing and cannot be checked without an edge's policy.
- Graph edges are now refused when their `coauthorEdgeId` does not match the formula. Any Spark export that broke that formula would now lose those edges, with a visible MISSING_EVIDENCE reject.
- No AWS behaviour was exercised.

MANUAL ACTION REQUIRED: None from storage. Nothing was committed.
BLOCKED-ON OWNER: none. No core contract change was needed; the existing reject codes CONTRACT_VIOLATION, MISSING_EVIDENCE and CONFLICTING_DUPLICATE were enough.
BLOCKED-ON EVIDENCE: n/a. The remaining red check is D2, which is already routed to entity-resolution-engineer.
NEXT GATE: contract tests and bounded load test, code review. After D2 is repaired, test-engineer reruns `adversarialTests/test`, `contractTests/test` and `sbt check`.
```
