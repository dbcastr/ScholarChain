# Phase 11 agent report 09: storage-engineer, repair-10 (F1 chain step 2)

Archived verbatim by the orchestrator from the storage-engineer's final report.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-10.md (F1 chain step 2: storage support for `researcher-metrics-v2`)

SUMMARY
- Storage is done and green: `storage/test` passed 399 of 399, with 2 ignored. Before this change it was 391 passed; I added 8 tests.
- `sbt check` still exits 1. It fails only at the two places you expected: sparkAnalytics main compile and rag test compile.
- The new rows are read, stored and returned with all six completeness fields:
  - **Reading Spark rows:** a row must carry all six fields to be accepted.
  - **Storing:** every metric item keeps them.
  - **Returning:** every read path hands them to rag.
- What gets refused:
  - v1 rows and v1 stored items;
  - a null or missing completeness field;
  - a completeness field of the wrong JSON type.
  None of these is ever returned as a complete metric.
- Rankings built from incomplete values now say so. No row is dropped.

FILES CREATED
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/loaders/MetricCompletenessSuite.scala (8 tests)

FILES MODIFIED (my edits only)
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/rows/SparkExportRows.scala
  - The six fields are added to the required field list, and the doc now says `researcher-metrics-v2`.
  - New check `completenessTypes`, run before the core read: the counts must be whole JSON numbers, the work IDs a list of strings, `pairExpansionLimit` a whole number or null, and the two flags JSON booleans. Anything else is rejected as MALFORMED_ROW.
  - Why the check was needed: my first test run showed `"degreeMeasuresComplete": "true"` (a string) decoding as `true`. uPickle accepts strings for booleans.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/rows/SparkLoadExport.scala: line 189 is now `"researcher-metrics" -> "researcher-metrics-v2"`. A load-export manifest that declares v1 is refused whole (DatasetSchemaMismatch).
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/MetricsLoader.scala
  - `MetricKeys.value` keeps its signature, so rag main still compiles. New `MetricKeys.valueComplete(m, metric)` encodes the core rule:
    - the team measures are always exact;
    - DistinctCoauthorCount and WeightedDegree are exact only when `degreeMeasuresComplete`;
    - BridgeScore and Coreness are exact only when `structuralMeasuresComplete`.
  - Metric items: `metricsJson` already holds the full v2 record. The item also stores `degreeMeasuresComplete` and `structuralMeasuresComplete` as boolean attributes, and the reader checks them against the JSON. If they are missing or disagree, the read fails as CORRUPT.
  - A stored v1 item now fails as `StorageError.Corrupt("UNSUPPORTED_SCHEMA_VERSION: metric item holds a record of an unsupported schema (supported: researcher-metrics-v2); reload it from a researcher-metrics-v2 graph run")`. This applies to RM1, RM1 with community size, and RM2.
  - `StoredResearcherMetrics` has the same constructor. It gains `degreeMeasuresComplete`, `structuralMeasuresComplete` and `valueComplete(metric)`.
  - `MetricWindowPage`: each record already carries its flags. It gains `incompleteWindows`.
  - `RankedResearcher` gains two fields. Rag only reads it by field name, so rag main still compiles:
      final case class RankedResearcher(rank: Int, researcherId: String, value: Double, metricRecordId: String,
          valueComplete: Boolean, rankingIncompleteValues: Int) { def rankingComplete: Boolean = rankingIncompleteValues == 0 }
    - `rankingIncompleteValues` counts incomplete values across all ranked rows of the (run, window, metric version), not only the top k. So a top-k list whose own entries are all exact still reports `rankingComplete = false` when a lower-bound row sits outside it.
    - Incomplete rows stay ranked by their stored value, marked with `valueComplete = false`.
    - Rank items store `valueComplete` (boolean) and `rankingIncompleteValues` (number), and both are part of the item's content hash. `topK` refuses an item that is missing either one, has a negative count, or has `valueComplete = false` with a count of 0 (CORRUPT).
  - New `object MetricsLoader` holds the four attribute names.
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/StorageFixtures.scala
  - Fixed the positional `ResearcherMetrics(...)` call (the compile break). The six fields default to the complete values: 0L, empty, 0L, None, true, true.
  - New helpers `degreeIncomplete` (Spark scope MEMBER) and `structureIncomplete` (scope COMPONENT).
  - `metricsRow` now writes the six keys.
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/rows/LoadExportSuite.scala: added assertions that the label is v2 and that a manifest declaring `researcher-metrics-v1` is refused.
- Changed before I started and not touched by me: NeptuneLoadPlanner.scala, storage-config-v1.yaml, StorageComponentsSuite.scala, and the untracked SupportingEvidenceScopeSuite.scala.

OPTIONAL edge-measure-exclusions: not loaded. The metric already carries what rag needs to cite the left-out work: `unexpandedTeamWorkIds` (canonical evidence work IDs), `unexpandedTeamWorkCount`, `unexpandedCoauthorOccurrences`, `pairExpansionLimit` and both flags. These come back on every metric read, and rag already fetches the metric record for every ranked researcher. Loading the exclusions would mean a seventh dataset in the load export, which is spark-owned and was deliberately left out.

COMMANDS RUN
- `sbt -batch fmt storage/test` (run 1): exit 1. 398 passed, 1 failed: the "flag as a string" case decoded. I added `completenessTypes`.
- `sbt -batch fmt storage/test` (run 2): exit 0, `Passed: Total 399, Failed 0, Errors 0, Passed 399, Ignored 2`.
- Checks that the new tests catch the old behaviour (the main files were backed up to the scratchpad, then restored):
  - Mutation run A–C: type check turned off, attribute check turned off, ranking flags forced to complete. 4 of 8 new tests failed.
  - Mutation run D: the old field list without the six keys, plus the v1 dataset label. 6 of 8 new tests failed, plus 2 LoadExportSuite tests.
  - The stored-v1-item test passes under every mutation. The old code already refused v1 items through core, so that test guards against a regression; it is not a new behaviour.
  - Files restored. I checked the restored lines by grep, and a later `storage/test` run on the final tree was green.
- `sbt -batch check`: exit 1 (details below).
- `sbt -batch storage/test` (final tree): exit 0, `Passed: Total 399, Failed 0, Errors 0, Passed 399, Ignored 2`.
- I ran one sbt process at a time with `-batch`. `pgrep` shows no sbt JVM left. Nothing was committed.

TEST RESULTS
- storage: 399 passed of 399, 2 ignored. The 8 new tests in MetricCompletenessSuite cover:
  1. A v2 row round-trips with its flags and IDs (MEMBER and COMPONENT rows).
  2. Refusals: 30 bad rows, rejected at decode and through the loader, with no items written:
     - v1 shape, and a v1 label on a v2 body;
     - each of the six keys missing;
     - nulls on complete and incomplete rows;
     - a null limit while works are left out;
     - contradicting flags;
     - a string flag, count or limit; a fractional count;
     - an unknown extra key.
  3. The flags come back on RM1, on RM1 with community size (including `valueComplete` per metric), and on RM2 across a continuation.
  4. Rankings: DistinctCoauthorCount, WeightedDegree and Coreness mark incomplete rows, and the top-1 still reports that the order is not exact. The team measures report complete.
  5. A stored v1 item, with or without the flag attributes, fails as CORRUPT UNSUPPORTED_SCHEMA_VERSION on RM1, RM1 with community size and RM2. A v1 body relabelled v2 fails as CORRUPT MALFORMED_JSON.
  6. Metric-item flag attributes that are missing, contradicting or not booleans fail as CORRUPT.
  7. Rank items with missing or inconsistent completeness attributes fail as CORRUPT.
  8. Reloading identical rows writes nothing. A reload that changes only a flag is an EXISTING_CONFLICT and the stored record is left as it was.

VALIDATION RESULTS (`sbt check`, exit 1)
- markTestAttempt touched `.claude/.last-test-attempt` at 2026-11-07 04:27:43. The scalafmt checks passed.
- It stops at compile with exactly:
  - `(sparkAnalytics / Compile / compileIncremental) Compilation failed`: WindowAnalytics.scala:865:40, "not enough arguments for method apply".
  - `(rag / Test / compileIncremental) Compilation failed`: RagFixtures.scala:594:26 and WorkflowWorld.scala:252:28 (E007 Type Mismatch).
- storage main and rag main compiled. Storage test no longer appears among the failures.
- markTestRun did not run, so `.claude/.last-test-run` is still 2026-11-06 19:50.

IDEMPOTENCY AND BOUNDS EVIDENCE
- Metric items and rank items are still put-if-absent with a content-hash comparison. A same-row reload gives 0 created, 5 unchanged, and `writeCount` does not change (test 8).
- A flag-only change hashes differently, so it is a conflict and never an overwrite.
- The rank payload now includes `valueComplete` and `rankingIncompleteValues`.
- No bound changed: ranking depth stays 1..10000, maxRecords and the RM2 page limit (1..100) are unchanged, and k is still bounded by `metricsRankingDepth`.
- No load test was run; storage I/O did not change, only what is written.

NOTES FOR RAG-ENGINEER (next step)
- In GraphStages, use `RankedResearcher.valueComplete` and `rankingComplete`, and `StoredResearcherMetrics.valueComplete(metric)` (or `MetricKeys.valueComplete`), before stating an exact value or an exact rank.
- Cite `metrics.unexpandedTeamWorkIds` for incomplete values.
- `communitySize` is a structural measure: it is exact only when `structuralMeasuresComplete`.

ASSUMPTIONS
- No v1 metric items or rank items exist in any deployed store; nothing is deployed. Any locally loaded items from before this change will be CORRUPT (metric items) or conflict (rank items) and must be reloaded from a v2 Spark run.
- Spark's JSON load export writes the counts and the limit as JSON numbers and the flags as JSON booleans. This matches Rows.scala as described in agent-report-07/08 and must hold after spark's step 4.

RISKS
- uPickle reads the string `"true"` as boolean true (observed). Storage now guards only the six completeness fields in the Spark row decoder. Other number and boolean fields in core records may accept strings in the same way; I did not verify this for numbers. This adds to domain-engineer's recommended general CoreJson strictness work order.
- Pre-existing: a partial reload whose subset produces different rank items fails with a ranking conflict. This is unchanged, but more likely now that completeness is in the rank hash.

MANUAL ACTION REQUIRED: none.
BLOCKED-ON OWNER: none for storage. The remaining red belongs to spark-engineer (WindowAnalytics.scala:865) and rag-engineer (RagFixtures.scala:594, WorkflowWorld.scala:252), both already routed. test-engineer should rerun tests/** once the chain compiles.
BLOCKED-ON EVIDENCE: logs in /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/storage-check.log, storage-test-final.log, mutation-1.log and mutation-2.log.
NEXT GATE: contract tests and bounded load test, code review; then the full `sbt check` after spark (step 3) and rag (step 4) land.
```
