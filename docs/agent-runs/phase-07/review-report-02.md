# Phase 07 review report 02 (code-reviewer, re-review after repair loop 02), verbatim

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 7 code re-review of the full working tree against HEAD d1dbb0d (tracked diffs plus untracked files under modules/storage/**, modules/core/**, modules/spark/**, build.sbt, project/**, docs/agent-runs/phase-07/). I checked my findings 1–11 and RISKS 1–4, reviewed every line the repairs changed, re-judged the gate, and confirmed the graph policy v2 bump. I treated the repair reports (agent-report-07 to -10, repair-02) as claims and checked them against the code.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: git status --short; git diff on build.sbt, project/BuildPolicy.scala and project/Versions.scala; find (storage source list; Scala files newer than .claude/.last-test-run; Scala files under 200 bytes); ls -l on the two test markers; grep/rg for: the coauthor-graph-v[0-9] label across the repo, policyVersion in Spark main code, the manifestSha256 producer, writeText, the IntegrationProfile variable names, versions() callers, LimitExceeded producers, and the StorageComponents wiring. I read the main and test files listed under each finding below. The guard blocked several rg/grep commands whose patterns held `|`, parentheses or `cd`. I did not retry those forms; I used single-pattern `-e` forms or read the files directly.
TEST RESULTS: not run (the reviewer is read-only; no JVM, as instructed). Cited, not observed by me: agent-report-10 `sbt -batch check` exit 0 at 21:59:25 (core 221/221, storage 189 passed and 1 ignored, then 130, 101, 135, 119 and 3; checkBuildPolicy OK). What I did verify: `.claude/.last-test-run` is dated 2026-10-28 21:59:25, and no file under modules/, project/, build.sbt or tests/ (excluding target/) is newer. So the cited pass covers the current tree.

VALIDATION RESULTS: previous findings, verified in code

- **F1 (major): FIXED.**
  - /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/neptune/NeptuneBulkLoad.scala:286-298: relationships are claimed only after the vertex step is Submitted, AlreadySubmitted or NothingToLoad. Any other state gives `HeldForVertices` (line 297) without touching the relationship claim. `operatorActionRequired` is at lines 120-125.
  - Would the tests fail on the old logic? Yes. I read NeptuneLoaderSafetySuite.scala:113-154 against the old `case _ => Vector.empty`: on rerun 1 the old code claims and submits relationships with no dependency, so `relationshipLoad.isInstanceOf[HeldForVertices]`, `relationshipRequests == Vector.empty` and `claimedTargets == Vector("neptune-vertices")` all fail. This matches the reported revert (2 of 5 fail).
- **F2 (major): FIXED.**
  - MetricsLoader.scala:27-47: the sort key is now `R#<run>#M#<mv>#W#<s>-<e>`. RM2 reader is at lines 390-426 (page size bounded 1..100, continuation must carry the run/version prefix). TableDesigns.scala:229-247 restates the pattern.
  - Would the tests fail on the old key? Yes. MetricWindowsSuite.scala:67-81 asserts the exact key string, and lines 83-103 load two runs for the same researcher, so the old `W#…#R#<run>` layout fails both.
- **F3: FIXED.** Repositories.scala:185-236 adds a per-call writerToken and, on CONDITION_FAILED, a consistent re-read (AwsDynamoStore.scala:90 sets ConsistentRead). Tests at DynamoSuite.scala:526-566 cover the lost response and the concurrent writer with a different token.
- **F4: FIXED.** RunArtifacts.scala:107-164 adds `KeptExisting` through `sameUnit`. VectorLoader.scala:200-210 passes the unit on to the writer. LoadersSuite.scala:353-382 tests it end to end (0 rewrites, stored runId still the first run).
- **F5: FIXED.** VectorLoader.scala:44-99 reports truncation in `VectorLoadReport.facetTruncations` and always keeps the unit's own entity. Tested at LoadersSuite.scala:387-426.
- **F6: FIXED.** NeptuneBulkLoad.scala:231-269 takes a single put-if-absent lock `(neptune-graph/<cluster>, CURRENT)`. The interleaving test (NeptuneLoaderSafetySuite.scala:194-218) would fail on the old read-then-put, and there is a threaded test at lines 220-249. The fakes are synchronized.
- **F7: FIXED.**
  - VectorWriter.scala:100-104, 156 and 183-184: the writer bisects only on INVALID_REQUEST; every other non-retryable error, including a failed pre-read, stops the write.
  - AwsErrors.scala:87-88 and 140/164 map 403 and the AccessDenied codes to the new ACCESS_DENIED.
  - Tests: VectorSuite.scala:382-419.
- **F8: FIXED.** The AwsStorage.scala:33-39 doc comment and the agent-report-08 IAM section now say read-only access comes from the cluster-scoped action set.
- **F9: COMPLETE (human decision).**
  - Spark config: modules/spark/config/spark-local-bounded.yaml:28 is `coauthor-graph-v2`, with the label history at lines 21-27.
  - Spark main code has no label literal. The only occurrence is a doc comment at CoauthorGraph.scala:239. Every use reads `cfg.graph.policyVersion`: CoauthorGraph.scala:77, CanonicalGraph.scala:99, LoadManifests.scala:88, GraphAnalyticsPipeline.scala:180/224/664, RunReport.scala:70, WindowAnalytics.scala:760.
  - Tests: CoauthorGraphSuite.scala:227-291 builds the same graph under v1 and v2 and recomputes every ID with the core formula, so a hardcoded label would fail. PipelineSuite.scala:843-864 checks the manifests and records.
  - Remaining `coauthor-graph-v1` uses, all synthetic:
    - frozen ID known answers and wire examples (core StableIdContractSuite, Fixtures, stable-id-oracle.py, the wire/*.json files);
    - StorageFixtures.scala:38;
    - storage-config-v1.yaml:80 (storage test fixture);
    - the core *test-resource* example config scholarchain-config-v1.example.yaml:90 (see RISKS).
  - None of these consumes real Spark output.
  - `evidence-v1` is unchanged, as decided.
- **F10: FIXED.**
  - build.sbt:66-75 forwards all 8 names, and the header is corrected.
  - BuildPolicy.checkStorageIntegrationEnv guards against drift with IntegrationProfile.scala:57-67 (8 literals).
- **F11: FIXED.**
  - SparkLoadExport.scala:415-478 checks the anchor (schema, manifest path and schema, run ID, `ContentHash.ofBytes(_manifest.json)`) before any part file is read.
  - It matches the producer byte for byte: GraphAnalyticsPipeline.scala:682 `ContentHash.ofText(loadExportManifest)`, and PathIo.scala:50 writes the same text as UTF-8.
  - Tests: LoadExportSuite.scala:244-309.
- **RISKS 1: RESOLVED.** The test marker is newer than every source file (see TEST RESULTS).
- **RISKS 2: FIXED.**
  - DynamoStore.scala:332-343: KEYS_ONLY projection.
  - ObjectStore.scala:237-244: HEAD returns None for a missing bucket and CORRUPT for a foreign object.
  - S3ObjectStore.scala:91-97: a 412 on a foreign object is CONFLICT.
  - The vector fake uses sameSpec.
- **RISKS 3: FIXED.** NeptuneLoadPlanner.scala:47-53 makes `supportingWork: RowSource` required. Lines 455-469 enforce it, and StorageComponents.scala:187-194 wires it.
- **RISKS 4: ADDRESSED.** A 403 is now ACCESS_DENIED, and the prefix-scoped `s3:ListBucket` requirement is in the report for Phase 12.

Phase 7 gate, re-judged:
- Long text is not stuffed into vector metadata: MET.
- Neptune IDs match Spark output IDs: MET (v2 IDs are used verbatim).
- COAUTHORED_WITH edges are traceable to supporting works: MET, and it can no longer be bypassed.
- DynamoDB keys support the stated access patterns: MET. Every pattern names its reader and is tested against data from a second run.
- Loaders are idempotent: MET, including the failure paths (F1, F3, F4, F6).
- AWS integration tests are bounded and separately enabled: MET, and the env forwarding is fixed.
- Schema and failure handling: approved; no critical or major finding remains.

VERDICT: APPROVE

FINDINGS: severity | file:line | failure input | expected impact | owning agent. All are minor and none blocks the gate.

1. minor | /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-07/agent-report-08.md:184 and :175 (IAM handoff text) | Two IAM requirements are imprecise:
   - **S3 Vectors runtime.** The report lists "QueryVectors (plus GetVectors if used)". VectorReader always sends filters, and AwsVectorStore.scala:206 always sets `returnMetadata(TRUE)`. As I understand the S3 Vectors documentation (from my own knowledge, not fetched this session), QueryVectors with metadata or a filter also needs `s3vectors:GetVectors`. A policy that grants only QueryVectors would fail every runtime retrieval with ACCESS_DENIED.
   - **Bulk-load role.** "`s3:ListBucket` on graph/neptune-load/*" is not a valid resource form. ListBucket goes on the bucket ARN with an `s3:prefix` condition, as the report already says correctly for the runtime role.

   Impact: Phase 12 Terraform copied from this text would be wrong. Owner: storage-engineer (correct the handoff), infra-engineer (Phase 12 work order).
2. minor | /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/MetricsLoader.scala:384-389 and 402; test name at /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/loaders/MetricWindowsSuite.scala:105 | The doc comment and the test name claim that a continuation from another *researcher* is refused. The check only verifies the run and metric-version prefix.

   Failure input: a `next` from researcher X's RM2 page, passed as `after` for researcher Y in the same run. It is accepted as Y's ExclusiveStartKey and silently skips Y's windows up to that position. It can never cross runs. The test does not exercise the researcher case.

   Fix: bind the researcher into the continuation, or correct the claim and the test name. Owner: storage-engineer.

ASSUMPTIONS:
- AWS behaviour from my own knowledge, not fetched this session:
  - S3 Vectors QueryVectors with returnMetadata or a filter requires `s3vectors:GetVectors`.
  - DynamoDB returns LastEvaluatedKey whenever Limit is reached.
  - Neptune data-plane IAM is cluster-scoped.
- I took the observed `sbt check` results from agent-report-10. The marker and mtime check shows they apply to the current tree.

RISKS (non-blocking, carried forward):
- **DynamoDB fake paging.** The fake returns `lastEvaluatedKey` only when more items remain (DynamoStore.scala:342-343). Real DynamoDB also returns it when Limit is hit exactly, so against the service an RM2 caller sees one extra empty page; MetricWindowsSuite's (1,1,1) would be (1,1,1,0) there. Callers terminate correctly, but the fake is more optimistic than the service.
- **Config labels.** Runtime and cloud configs must name `coauthor-graph-v2`, or storage queries that filter on `policyVersion` find no COAUTHORED_WITH edges. The core example config (test resource) and the storage fixture still say v1. domain-engineer and storage-engineer may want to align them; infra-engineer and deploy-engineer must use v2.
- **KMS permissions.** The IAM requirements omit `kms:Decrypt` and `kms:GenerateDataKey`, which are needed if the buckets and tables use SSE-KMS (Phase 12 decision).
- **Anchor coverage.** The Spark-to-storage anchor contract is proven only by the spark-engineer local run (agent-report-09). No `tests/contracts` test feeds a real Spark-produced run directory to `SparkLoadExport.open`. This is a candidate for test-engineer.
- **F1 recovery.** Recovery is manual; there is no tooling to record an operator's decision on a HeldForVertices or ClaimedWithoutSubmission load.
- **Earlier risks 5–7 carried.** Runtime services can construct loader adapters, so IAM is the real control. Path templates on dense graphs are bounded only by the time budget. Every numeric service limit is still `verified=false`.
- **Cosmetic.** The LoadExportSuite.scala:244 test name reads "an ex larger than maxRecords". I found no truncated or package-less Scala files despite the reported format-hook problems.
- **Ownership.** Every changed path is in its owner's territory: build.sbt and project/** build-engineer; modules/core/** domain-engineer; modules/spark/** spark-engineer; modules/storage/** storage-engineer; docs/agent-runs/phase-07/ the orchestrator. BuildPolicy reads storage's IntegrationProfile.scala but never writes it.

MANUAL ACTION REQUIRED:
- The human records in the Phase 7 gate record:
  - the graph policy bump to `coauthor-graph-v2`;
  - the `evidence-v1` METRIC_RECORD tightening, accepted as a pre-release correction.
- The bounded AWS integration suite has not been run; it is deferred to the cloud phases.
- Hook issues reported by agents (the format hook starting sbt servers, guard false positives) are for the human and factory-engineer.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: human ratification of Phase 7. The orchestrator may route the two minor findings: 1 to storage-engineer (handoff text) and the infra-engineer Phase 12 work order; 2 to storage-engineer. Neither requires a re-review before ratification.
