# Phase 11 agent report 08: domain-engineer, repair-09 (F1 chain step 1, `researcher-metrics-v2`)

Archived verbatim by the orchestrator from the domain-engineer's final report.

```text
STATUS: BLOCKED-ON storage-engineer; rag-engineer; spark-engineer
OWNER: domain-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-09.md (F1 runtime chain, step 1): add completeness fields to `ResearcherMetrics` under `researcher-metrics-v2`, per agent-report-07.md BLOCKED-ON EVIDENCE item 1.

SUMMARY
- `ResearcherMetrics` is now schema `researcher-metrics-v2` with the six fields spark-engineer asked for. Each field is validated, and the new wire fixtures and contract tests pass on both Scala builds.
- `core/test` passes 380/380 and `core2_13/test` passes 380/380.
- `sbt check` fails at the compile stage. The only causes are the downstream consumers that are the next steps in the chain (details below).

V1 HANDLING: option (b), a deliberate cut-over
- `SupportedSchemaVersions = Set("researcher-metrics-v2")`. `researcher-metrics-v1` is kept only as the named constant `RetiredSchemaVersionV1`.
- A v1 row is refused with UNSUPPORTED_SCHEMA_VERSION before the typed read. It is never read as complete.
- A v1 body relabelled v2 is MALFORMED_JSON, because the completeness keys are missing. The case class has no default values, so a missing key can never fill itself in.
- Why not (a): a v1 row has no completeness facts. Defaulting to "complete" is the silent-wrong case. Defaulting to "incomplete" would need a separate legacy path that guesses values.
- Nothing has been deployed, so no persisted v1 data needs a read path. Every Spark run rewrites all metric rows.
- Precedent: work-v1 and query-audit-v1 kept read paths because those records still have meaning without the new field. A metric row without completeness facts does not.

FINAL CONTRACT (modules/core/src/main/scala/scholarchain/core/model/Graph.scala)
- The new fields come right after `coreness` and before `provenance`, in this order:
  - `unexpandedTeamWorkCount: Long`
  - `unexpandedTeamWorkIds: Vector[String]`
  - `unexpandedCoauthorOccurrences: Long`
  - `pairExpansionLimit: Option[Int]`
  - `degreeMeasuresComplete: Boolean`
  - `structuralMeasuresComplete: Boolean`
- Validator rules, with their violation codes:
  - count >= 0 and occurrences >= 0 (INVALID_VALUE).
  - **count <= publicationCount** (INCONSISTENT). I added this rule; spark did not ask for it. It holds because spark's `UnexpandedTeams.compute` counts only in-window works where the researcher is a resolved author, using the same `workResearchers` and `workYears` inputs as the team statistics.
  - Work IDs: each a valid WorkId (MALFORMED_ID); a canonical set (DUPLICATE_VALUE / NON_CANONICAL_ORDER); size <= count (INCONSISTENT); non-empty when count > 0 (MISSING_EVIDENCE).
  - occurrences <= totalCoauthorOccurrences; occurrences == 0 when count == 0 (INCONSISTENT).
  - `pairExpansionLimit` defined exactly when count > 0 (INCONSISTENT), and >= 1 (INVALID_VALUE).
  - `degreeMeasuresComplete == (occurrences == 0)` (INCONSISTENT). The flag is exact both ways: a complete row cannot be labelled incomplete either.
  - `!degreeMeasuresComplete` implies `!structuralMeasuresComplete` (INCONSISTENT).
  - publicationCount == 0 requires count 0, occurrences 0, no IDs, limit None and both flags true (INCONSISTENT at `publicationCount`).
  - `weightedDegree + omitted == totalCoauthorOccurrences` is NOT a rule. The scaladoc says why, and a test proves a row that breaks it still passes.
  - Allowed on purpose: count > 0 with occurrences 0 (an oversize work whose other members are unresolved). The degree measures are complete, and the structural flag may be either value.
- **JSON nulls in number and boolean fields.** uPickle reads a JSON null in a Long, Int, Double or Boolean field as 0 or false, and the null scan cannot see it. Without a guard, `"unexpandedCoauthorOccurrences": null` plus `"degreeMeasuresComplete": true` decoded as a valid complete row; my first test run showed this.
  - Fix: a strict reader refuses JSON null at the 13 keys in `ResearcherMetrics.NonNullablePrimitiveKeys` (MALFORMED_JSON "<key> must not be null"). This also covers the existing number fields, such as `distinctCoauthorCount`.
  - A null `unexpandedTeamWorkIds` is NULL_FIELD. A null `pairExpansionLimit` means None.
- `MetricRecordId`: unchanged. A test asserts that the incomplete fixtures produce the same frozen `MetricKnown` ID.
- Scope enum (MEMBER / COMPONENT): not added. No core consumer needs it, because the two flags carry the same information. Under spark's RowContracts, MEMBER means `!degreeMeasuresComplete`, and COMPONENT means degree complete but `!structuralMeasuresComplete`. `edge-measure-exclusion-v1` is a dataset Spark both writes and owns, and storage does not load it.
- The consumer rule is written into the record's scaladoc:
  - distinctCoauthorCount and weightedDegree are exact only when degreeMeasuresComplete; otherwise they are lower bounds.
  - componentId, componentSize, communityId, coreness and bridgeScore, plus path, isolation and "different component" statements, are exact only when structuralMeasuresComplete.
  - An incomplete value is never presented as a verified exact value.

SAMPLE SERIALIZED RECORDS (frozen; only the completeness segment shown)
- `researcher-metrics-v2.json` (complete): `"coreness":2,"unexpandedTeamWorkCount":0,"unexpandedTeamWorkIds":[],"unexpandedCoauthorOccurrences":0,"pairExpansionLimit":null,"degreeMeasuresComplete":true,"structuralMeasuresComplete":true,"provenance":{...}`
- `researcher-metrics-v2-member.json`: totalCoauthorOccurrences 106, average 26.5, max 100, weightedDegree 6, then `"unexpandedTeamWorkCount":1,"unexpandedTeamWorkIds":["doi:10.5555/scholarchain-synthetic.0002"],"unexpandedCoauthorOccurrences":100,"pairExpansionLimit":100,"degreeMeasuresComplete":false,"structuralMeasuresComplete":false`
- `researcher-metrics-v2-component.json`: the complete example with `"structuralMeasuresComplete":false`.
- `researcher-metrics-v1.json` is kept unchanged as the retired example, and a test asserts it is refused.

FILES CREATED
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/wire/researcher-metrics-v2.json
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/wire/researcher-metrics-v2-member.json
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/wire/researcher-metrics-v2-component.json

FILES MODIFIED
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/model/Graph.scala: fields, scaladoc, `SchemaVersion`, `RetiredSchemaVersionV1`, `NonNullablePrimitiveKeys`, strict reader, `checkCompleteness`.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/Fixtures.scala: `Metrics` with the v2 fields; new `IncompleteMetrics` (MEMBER) and `ComponentIncompleteMetrics`.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/json/WireContractSuite.scala: 2 new frozen variants, plus tests for field order, v1 refusal, missing keys, JSON nulls and a contradicting flag; the declared version is now v2.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/validation/ValidationSuite.scala: 8 new tests, one per rule, each asserting the exact (path, code).
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/ids/StableIdContractSuite.scala: the metric record ID does not change when completeness fields do.
- Not mine: modules/core config files (scholarchain-config-v1.example.yaml, ConfigSuite.scala, ServicesRuntimeConfigSuite.scala) were already modified when I started. I did not touch them.

COMMANDS RUN
- `sbt -batch fmt core/test core2_13/test` (first run): fmt reformatted my sources. core failed 1 of 379: the JSON-null test caught `unexpandedTeamWorkCount = null` decoding as 0. I fixed it with the strict reader.
- `sbt -batch fmt core/test core2_13/test` (second run): exit 0.
- `sbt -batch check`: exit 1, recorded as an attempt (below).
- I ran one sbt process at a time with `-batch`. `pgrep` afterwards shows no sbt process left. Nothing was committed.

TEST RESULTS (observed)
- core (Scala 3): `[info] Passed: Total 380, Failed 0, Errors 0, Passed 380` (was 364).
- core2_13 (Scala 2.13): `[info] Passed: Total 380, Failed 0, Errors 0, Passed 380`.

VALIDATION RESULTS: `sbt check` (exit 1)
- markTestAttempt touched `.claude/.last-test-attempt`.
- The scalafmt check passed.
- It stops at compile with:
  - `(sparkAnalytics / Compile / compileIncremental) Compilation failed`, at WindowAnalytics.scala:865:40, "not enough arguments for method apply ... Unspecified value parameters unexpandedTeamWorkIds, unexpandedCoauthorOccurrences, pairExpansionLimit..."
  - `(storage / Test / compileIncremental) Compilation failed`, at StorageFixtures.scala:198:10, "Found: Provenance, Required: Long"
  - `(rag / Test / compileIncremental) Compilation failed`, at RagFixtures.scala:594:26 and WorkflowWorld.scala:252:28, same mismatch
- storage main and rag main compiled. services, hadoop, entityResolution and the tests/** projects were never tested, because check stopped first.
- markTestRun did not run. `.claude/.last-test-run` is still 2026-11-06 19:50.

CONTRACT CHANGES AND AFFECTED CONSUMERS
Contract change: `ResearcherMetrics` is `researcher-metrics-v2`, with the six fields above and a strict null-refusing reader. v1 is refused.

spark-engineer (modules/spark):
- Compile breaks:
  - src/main/scala/scholarchain/spark/metrics/WindowAnalytics.scala:865-884: pass the six fields from `UnexpandedTeams` (workCount, workIds, coauthorOccurrences, Some(limit) when count > 0, degree = occurrences == 0, structural = false for MEMBER or COMPONENT). The row must satisfy count <= publicationCount.
- Runtime and test changes:
  - src/main/scala/scholarchain/spark/exports/Rows.scala:153-200: `ResearcherMetricsRow` and `ResearcherMetricsRow.of` must carry the six fields. Otherwise rows say `researcher-metrics-v2` (via `ResearcherMetrics.SchemaVersion` at GraphAnalyticsPipeline.scala:455) but lack the keys.
  - src/test/scala/scholarchain/spark/analytics/TemporalSuite.scala:35-45: the positional `ResearcherMetricsRow(...)` call.
  - src/test/scala/scholarchain/spark/fixtures/LoadExportFiles.scala:85-108: the expected researcher-metrics key set.
  - src/test/scala/scholarchain/spark/exports/LoadExportSuite.scala:88, 374, 417, 448: `"researcher-metrics-v1"` becomes v2.

storage-engineer (modules/storage):
- Compile breaks:
  - src/test/scala/scholarchain/storage/StorageFixtures.scala:179-198: the positional `ResearcherMetrics(...)` call.
- Runtime and test changes:
  - src/main/scala/scholarchain/storage/rows/SparkExportRows.scala:319-338: add the six fields to the strict list, and update the doc at line 63.
  - src/main/scala/scholarchain/storage/rows/SparkLoadExport.scala:189: `"researcher-metrics" -> "researcher-metrics-v1"` becomes v2.
  - src/main/scala/scholarchain/storage/loaders/MetricsLoader.scala:72 (`value`) and 347 (`StoredResearcherMetrics`): expose the flags. A stored `metricsJson` item in v1 now decodes as Corrupt(UNSUPPORTED_SCHEMA_VERSION) at line 374.
  - src/test/scala/scholarchain/storage/StorageFixtures.scala:275-300: `metricsRow` must emit the six keys.

rag-engineer (modules/rag):
- Compile breaks:
  - src/test/scala/scholarchain/rag/RagFixtures.scala:575-606 and src/test/scala/scholarchain/rag/workflow/WorkflowWorld.scala:233-259: the positional `ResearcherMetrics(...)` calls.
- Runtime and test changes:
  - src/test/scala/scholarchain/rag/workflow/WorkflowWorld.scala:421-443: `metricsRow` must emit the six keys.
  - src/main/scala/scholarchain/rag/workflow/Facts.scala:42-102: metric facts must carry the flags. This is where to enforce no VERIFIED exact claim from incomplete measures (item 3).
- The `"researcher-metrics-v1"` strings in rag tests (RagFixtures.scala:337, AuditSuite.scala:80, TemplatesSuite.scala:35/136, EmbeddingPipelineSuite.scala:71, SemanticContextSuite.scala:156, ResolverGraphSuite.scala:119/121) are metricVersion labels, not the schema. They do not break.

service-engineer: no edit expected. ServiceFixtures.scala:38/76 uses "researcher-metrics-v1" only as a metricVersion label. Services tests could not compile because they depend on the storage and rag test fixtures.

test-engineer (tests/**): no direct compile break was found by search. ModelOutputAdversarialSuite.scala:368 edits text in a metric evidence item, not a metrics row. The tests/** projects were never compiled, so test-engineer should rerun them after the chain.

ASSUMPTIONS
- No v1 metric rows or DynamoDB items need to stay readable. Nothing has been deployed (infrastructure is Phase 12 and later).
- A work-ID list shorter than the count is a bounded sample, like `representativeWorkIds`. No maximum size is set in core.

RISKS
- The uPickle null-to-0/false hole is closed only for `ResearcherMetrics`. Other core records with number or boolean fields (for example CoauthorEdge, PublicationTeam, MatchDecision) still read a JSON null as 0 or false. Most such cases are then caught by range checks, but not all. I recommend a separate core work order for a general fix in `CoreJson`; it changes error codes that other modules see.
- I added the count <= publicationCount rule. If spark ever counts an unexpanded work using a different year source, it rejects the row.

MANUAL ACTION REQUIRED: none beyond routing the chain. Any v1 metric data loaded somewhere in a local or cloud store must be reloaded from a v2 Spark run.

BLOCKED-ON OWNER: storage-engineer; rag-engineer; spark-engineer. Then test-engineer reruns tests/** once the chain compiles.

BLOCKED-ON EVIDENCE: the `sbt check` compile errors and the per-consumer file:line list above. Full logs are in the scratchpad:
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/check.log
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/core-test2.log

NEXT GATE: contract tests (green for core and core2_13); `sbt check` after storage, rag and spark land; code review; human ratification.
```
