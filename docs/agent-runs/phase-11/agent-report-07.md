# Phase 11 agent report 07: spark-engineer, repair-08 (F1)

Archived verbatim by the orchestrator from the spark-engineer's final report.

```text
STATUS: BLOCKED-ON
OWNER: spark-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-08.md. F1: oversize-team works were left out of the edge-derived metrics. Also the carried metricVersion label check.

SUMMARY
- The Spark side of F1 is done and tested. `sbt check` exits 0.
- Spark now reads Hadoop's `oversize-teams` dataset. For every researcher and window whose edge-derived measures are incomplete, it writes a row to a new dataset `edge-measure-exclusions`. It also reports the exclusions per window in the run report and adds a sentence to the affected researcher profiles.
- The runtime still serves the incomplete values as VERIFIED. No metric value changed, and the existing metric row has no field to carry a flag. Fixing that needs core, storage and rag changes, listed below. This is why the status is BLOCKED-ON.

DESIGN CHOICE AND TRADE-OFF
I chose fix (b), marking incomplete rows, plus exact accounting of what is missing.
- Why not fix (a), correcting the values:
  - An exact distinct-coauthor count for someone on two or more oversize works needs every (researcher, team mate) pair. That is the O(n²) expansion the Hadoop limit exists to prevent.
  - Components could be made exact by adding a star of n-1 edges per oversize work. Paths, k-core, communities and bridges cannot: a star gives distance 2 where the clique gives 1, and coreness and label propagation differ.
  - So I left every value as defined on the expanded graph and marked it, rather than present a partial correction or an estimate as exact.
- What is exact: `unexpandedCoauthorOccurrences`. `weightedDegree` plus this number equals the weighted degree with the oversize works included. The tests assert `weightedDegree + omitted occurrences == totalCoauthorOccurrences` for every researcher.
- Marking rule:
  - Scope MEMBER: the researcher shares an in-window oversize work with at least one other resolved researcher. Incomplete: distinctCoauthorCount, weightedDegree, componentId, componentSize, communityId, coreness, bridgeScore.
  - Scope COMPONENT: the researcher is in a component that holds a MEMBER. Incomplete: componentId, componentSize, communityId, coreness, bridgeScore, plus that component's path, bridge, community and distance rows. The left-out cliques could merge components, move community labels, raise coreness and shorten paths.
  - The team measures (P, T, A, M) are computed from authorships and are complete.
- Cost: linear in the members of the oversize works and in the researchers of the affected components. No pair is ever materialized. No new driver collection (only scalar folds, `count`, and one top-16 call).
- Scale risk: in full DBLP the giant component probably contains some oversize team. Then most researchers in it would get a COMPONENT row. That is honest, but if the runtime refuses COMPONENT-marked values outright, most structural answers would disappear. Making components exact with star edges is a possible follow-up that would narrow the COMPONENT scope.

FILES CREATED
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/input/OversizeTeams.scala: Spark's own reader for the `oversize-team-v1` format, with strict decoding (unknown keys rejected) and a validator. It mirrors Hadoop's format rather than importing it, because Spark may depend only on `core`.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/metrics/UnexpandedTeams.scala
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/metrics/UnexpandedTeamSuite.scala
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/pipeline/UnexpandedTeamPipelineSuite.scala

FILES MODIFIED (all under modules/spark)
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/input/HadoopExport.scala: `oversize-teams` is now a required dataset. A manifest without it is refused by name, so a missing dataset is never read as "no oversize teams". Rejects are counted as input rejects.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/metrics/WindowAnalytics.scala: new `unexpandedWorks` input; builds the exclusion rows and the report counts.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/exports/Rows.scala: new `EdgeMeasureExclusionRow`, schema `edge-measure-exclusion-v1`.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/exports/RowContracts.scala: row checks, e.g. MEMBER exactly when omitted occurrences > 0, the measure list matches the scope, work IDs are canonical, and the limit is present exactly when the work count is above 0.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/graph/Integrity.scala: new violation code `UNEXPANDED_TEAM_OUTSIDE_WINDOWS`, for an oversize work that falls in no window.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/pipeline/GraphAnalyticsPipeline.scala: exports `edge-measure-exclusions` as Parquet partitioned by window; adds the violation and three run counters (oversizeTeamRecords, oversizeTeamWorks, oversizeTeamPotentialPairsNotExpanded).
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/report/Reports.scala: new `UnexpandedTeamReport` per window.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/report/RunReport.scala: `windowReports[].unexpandedTeams`, `policy.unexpandedTeams`, and one new invariant line.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/semantic/Summaries.scala: a researcher profile with an exclusion row ends with an "Incomplete measures: ..." sentence, and the left-out work IDs are added to its evidence references.
- /home/daniel/Projects/ScholarChain/modules/spark/config/spark-local-bounded.yaml:
  - `summaryVersion` changed from graph-summary-v1 to graph-summary-v2, because the profile text rule changed. A label history comment is added. Nothing outside Spark binds this label.
  - `metricVersion` stays graph-metrics-v1 (no value changed), with a history comment.
- Tests:
  - /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/config/ConfigSuite.scala (summary label v2)
  - /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/exports/RowContractSuite.scala
  - /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/fixtures/Upstream.scala: new `pairExpansionLimit` parameter, default 100. Above it, the fixture writes no pairs and one `oversize-teams` record, the way TeamJob does. The manifest lists no files when there is no record.
  - /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/input/InputContractSuite.scala
  - /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/metrics/MetricsSuite.scala (passes an empty unexpanded-works input)

COMMANDS RUN
- `sbt -batch sparkAnalytics/Test/compile`: success.
- `sbt -batch "sparkAnalytics/testOnly ..."` on the new and changed suites: one run had 2 test-code failures (a closure that captured the test suite; a fixture that broke two checks at once). Both were fixed, and the reruns passed.
- Old-behaviour check: I temporarily fed UnexpandedTeamSuite an empty oversize input, which is what the old code effectively did. Result: 4 of 5 tests failed (101-author, mixed, limit-99, solo). The at-limit test passed, as it should, since nothing is marked at the limit. The file was then restored from a backup.
- `sbt -batch fmt`: reformatted 7 sources.
- `sbt -batch "export hadoop/Compile/fullClasspath" "export entityResolution/Compile/fullClasspath" "export sparkAnalytics/Compile/fullClasspath"`
- Local bounded run with `java -cp` (Hadoop, then ER, then Spark), twice:
  - Variant a: committed Hadoop config, limit 100.
  - Variant b: a scratch copy with `maxPairExpansionTeamSize: 10`. No repository file was changed.
  - All six processes exited 0.
- `sbt -batch check` (only one sbt process at a time; `-batch` exits by itself, and no sbt process is left running).

TEST RESULTS (`sbt check`, observed)
- Exit 0, 7m45s, ending with "markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run".
- Per project:

| Project | Passed |
|---|---|
| core (×2) | 364 / 364 |
| entityResolution | 140 |
| storage | 391 (2 ignored) |
| rag | 260 (3 ignored) |
| services | 194 |
| hadoop | 101 |
| sparkAnalytics | 134 (was 119; +15 new) |
| adversarialTests | 274 |
| contractTests | 5 |

- The 15 new Spark tests:
  - UnexpandedTeamSuite, 5:
    - 101 authors at limit 100 (the record is listed twice and counted once);
    - mixed normal team plus oversize team;
    - a team of exactly 100, fully expanded, coreness 99, nothing marked;
    - the same 100 authors at limit 99, which shows the limit comes from the data;
    - an oversize work with a single resolved researcher, which marks nothing.
  - UnexpandedTeamPipelineSuite, 5: end to end with limit 3.
  - InputContractSuite, +4: oversize-teams read correctly; empty dataset; missing dataset refused; bad records rejected.
  - RowContractSuite, +1.

VALIDATION RESULTS: local bounded run on datasets/samples (output in the session scratchpad)
- Variant a (limit 100), Spark run run-e26bc56f…:
  - 0 oversize records; 0 exclusion rows.
  - Windows (researchers / edges): 1936-2026 41/88, 2003-2014 25/18, 2015-2026 14/69.
  - totalCoauthorOccurrences equals weightedDegree on every one of the 80 metric rows.
- Variant b (limit 10), Spark run run-b22e2717…:
  - 1 oversize record, the real Hadoop line for doi:10.5555/scholarchain-synthetic.0004 (teamSize 12, limit 10, potentialPairs 66, year 2023). It decoded with 0 rejects.
  - Full-window edges drop from 88 to 25. In 1936-2026 and 2015-2026: 12 MEMBER rows, 14 rows in total, 10 affected components, 66 pairs and 132 occurrences left out, limits [10].
  - Exactly 12 metric rows per window have totalCoauthorOccurrences − weightedDegree = 11, matching the 11 omitted occurrences on each MEMBER row.
  - 28 edge-measure-exclusions rows in total; profiles use summaryVersion graph-summary-v2 and contain the "Incomplete measures:" sentence.
- Both variants:
  - integrity violations: 1 (RESEARCHER_WITHOUT_WINDOW_METRICS); input rejects: 0;
  - driver: at most 32 rows in one materialization (bound 2000), 65 actions;
  - all partition counts 8.
  - Shuffle: variant a 4.62 MB written / 5.33 MB read; variant b 3.53 MB / 4.24 MB.

GRAPH COUNTS AND INVARIANTS
- New invariants:
  - every in-window oversize work is either counted in that window's report or written as UNEXPANDED_TEAM_OUTSIDE_WINDOWS;
  - every researcher with incomplete edge-derived measures has exactly one exclusion row per window;
  - occurrences reconcile: weightedDegree + omitted = totalCoauthorOccurrences, asserted on the known graphs and observed on the samples;
  - a team of exactly the limit is never marked.
- The existing pair law, closure, driver bounds and run reproducibility are unchanged. The full PipelineSuite still passes.

OUTPUT PATHS AND RUN MANIFEST
- New dataset: `<run>/edge-measure-exclusions/windowStartYear=…/windowEndYear=…/` (Parquet, `edge-measure-exclusion-v1`). It is listed in graph-analytics-manifest.json and load-manifests/s3.json. It is not in the JSON Lines load export, because storage reads a fixed set of six datasets.
- Run report: `reports/spark-run-report.json` → `windowReports[].unexpandedTeams`, `policy.unexpandedTeams`, `counters.oversizeTeam*`.
- Local runs: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/run/{a,b}/graph/run=*/

CARRIED ITEM
graph-metrics-v1 is the right deployment metric label. It is the only label Spark stamps on metric rows (`sparkAnalytics.metricVersion`), and this change keeps it because no metric value changed. "collaboration-metrics-v1" is rag's workflow stage name, which appears in audit `stageVersions` and fixtures; it is not a data metric label. domain-engineer's alignment of `servicesRuntime.binding.metricVersion` to graph-metrics-v1 is correct.

ASSUMPTIONS
- Hadoop's `oversize-team-v1` format is as committed in modules/hadoop contracts/HadoopRecords.scala and TeamJob. A real output line was confirmed to decode.
- A work's year for windowing comes from Spark's own work-year table (the same one the team statistics use), not from the oversize record's `year` field.
- If records disagree on the limit, the smallest is used.

RISKS
- Runtime exposure stays until the dependencies below land: "0 distinct coauthors" or "isolated" can still be served as VERIFIED. If the human wants a stopgap first, one option is to leave MEMBER rows out of the load export (written as violations instead). It is safe but would also drop the correct P, T and M values; I did not implement it.
- The COMPONENT scope can cover the whole giant component at full-DBLP scale (see the trade-off above).
- I do not check that Hadoop wrote no pair candidates for an oversize work. Doing so needs a join over all pairs.
- The guard hook falsely blocked two `python3` heredoc edits, apparently because the text contains `.key` (as in `spec.key`), which matches the private-key pattern. I did not retry those commands; I made the same edits with the Edit tool.
- The pipeline's ASCII data-flow comment does not yet list `oversize-teams`. Fixing it is doc-only, but would need another `sbt check` run.

MANUAL ACTION REQUIRED: none beyond routing the dependencies below and the human gate.

BLOCKED-ON OWNER: domain-engineer, then storage-engineer, then rag-engineer, then spark-engineer again.

BLOCKED-ON EVIDENCE
1. domain-engineer (modules/core):
   - Add these fields to `ResearcherMetrics` and make the new schema `researcher-metrics-v2`. Keep v1 decodable, or make a deliberate cut-over.

     | Field | Type | Rule |
     |---|---|---|
     | `unexpandedTeamWorkCount` | Long | ≥ 0 |
     | `unexpandedTeamWorkIds` | Vector[String] | every entry a valid WorkId; canonical set (`c.canonicalSet`); size ≤ count; non-empty when count > 0 |
     | `unexpandedCoauthorOccurrences` | Long | ≥ 0; ≤ totalCoauthorOccurrences; 0 when count is 0 |
     | `pairExpansionLimit` | Option[Int] | defined exactly when count > 0; ≥ 1 |
     | `degreeMeasuresComplete` | Boolean | equals (unexpandedCoauthorOccurrences == 0) |
     | `structuralMeasuresComplete` | Boolean | `!degreeMeasuresComplete` implies `!structuralMeasuresComplete` |

   - When publicationCount is 0: count 0, occurrences 0, IDs empty, limit None, both flags true.
   - `MetricRecordId` stays unchanged.
   - Do not add `weightedDegree + omitted == totalCoauthorOccurrences` to the validator. Work-year disagreements and EDGE_WITHOUT_PUBLICATION exclusions can break it legitimately.
   - Update wire fixtures and contract tests.
2. storage-engineer (modules/storage):
   - SparkExportRows.researcherMetrics: add the six fields to the strict field list and accept the v2 schema.
   - MetricsLoader: persist the fields in the metric item and return them with the metric (`StoredResearcherMetrics`, `value`).
   - Rule for consumers: distinctCoauthorCount and weightedDegree are exact only when `degreeMeasuresComplete`; componentId, componentSize, communityId, coreness and bridgeScore are exact only when `structuralMeasuresComplete`.
   - Optional: load `edge-measure-exclusions` (Parquet, `edge-measure-exclusion-v1`) for evidence lookups.
3. rag-engineer (modules/rag and prompts/**):
   - Never emit a VERIFIED exact claim for distinctCoauthorCount or weightedDegree when `degreeMeasuresComplete == false`. Label it as a lower bound that leaves out N works above limit L, citing `unexpandedTeamWorkIds`, or reject it.
   - When `structuralMeasuresComplete == false`, the same applies to component, community, coreness and bridge values, to "isolated", "no path" and "different components" claims, and to path-length claims involving that researcher.
   - Version the glossary (prompts/answer-synthesis/metric-glossary-v1.txt → v2) to state that coauthor-graph measures leave out works above the pair-expansion limit.
4. spark-engineer, after (1):
   - Fill the new fields from the exclusion data already computed in WindowAnalytics.
   - Emit `researcher-metrics-v2` in the Parquet and load exports.
   - Add tests that the fields agree with the `edge-measure-exclusions` rows.

NEXT GATE: Spark tests, sample run, output invariants, code review. Then route the dependencies above. Then test-engineer: a cross-module check that a MEMBER researcher's coauthor count is not served as VERIFIED.
```
