# Phase 07 agent report 08 (storage-engineer, repair loop 02b), verbatim

STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 7 repair loop 02b. Fix the build (`storageRuntime.http`), then review findings F1–F8, F11 and reviewer RISKS 2–4 (docs/agent-runs/phase-07/review-report.md, agent-report-07.md). I wrote only under `modules/storage/**`. No commit, no AWS call.

## Summary
- **`sbt check` passes** (exit 0) and `markTestRun` touched `.claude/.last-test-run`.
- **Storage tests:** 189 pass, 1 ignored (the opt-in AWS suite). Before this loop there were 163.
- **All 9 findings and 3 reviewer risks routed to me are verified in the code and fixed**, each with a feature test.
- **Revert-and-restore was done for both majors (F1, F2):** with the fix reverted, the new tests fail; the fixed files were restored byte-identical (checked with `cmp`).
- **No sbt JVM is left running** (`ps` shows 0 java processes).

## FILES CREATED
All under /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/:
- `neptune/NeptuneLoaderSafetySuite.scala` (F1, F6)
- `loaders/MetricWindowsSuite.scala` (F2: RM1, RM2, RM3 across two runs)

## FILES MODIFIED
Main code, under /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/:
- `aws/AwsClients.scala`: adds `HttpClientBounds.fromConfig(StorageHttpConfig)`; doc comment updated.
- `aws/AwsStorage.scala`:
  - `spec`, `ports`, `graphExecutor` and `bulkLoader` no longer take an `http` parameter; the bounds come from `config.storageRuntime.http`.
  - IAM doc comment corrected (F8).
- `aws/AwsErrors.scala`: HTTP 403 and the codes AccessDenied, AccessDeniedException and UnrecognizedClientException map to ACCESS_DENIED, as do S3 Vectors and Neptune AccessDeniedException.
- `aws/S3ObjectStore.scala`: a 412 on an object without sc-* provenance is now CONFLICT (it was CORRUPT), matching the fake.
- `common/StorageError.scala`: new `AccessDenied` case (code `ACCESS_DENIED`, not retryable).
- `vectors/VectorWriter.scala` (F7): bisects only on INVALID_REQUEST. Any other non-retryable error stops the write and returns it; this includes a pre-read (GetVectors) failure.
- `vectors/VectorStore.scala`: the fake's createIndex compares specs with `sameSpec` (non-filterable keys as a set).
- `s3/RunArtifacts.scala` (F4): adds `TextPutOutcome` (Created, AlreadyPresent, KeptExisting) and `SemanticTextStore.sameUnit`.
- `s3/ObjectStore.scala`: the fake's `head` returns CORRUPT for a foreign object and None for a missing bucket.
- `loaders/VectorLoader.scala` (F4, F5): adds `VectorLoadReport` and `FacetTruncation`; facets keep the unit's own entity first.
- `dynamodb/DynamoStore.scala`: the fake projects KEYS_ONLY GSI results to key attributes only.
- `dynamodb/TableDesigns.scala`: every access pattern restated with its key layout and reader. QS2 removed, RL5 added, EB1 is now a prefix query, RM keys changed.
- `dynamodb/Repositories.scala`:
  - HEAD writes carry a writer token (F3).
  - New readers: `loadClaims`, `runsOfStage`, `decisionsForMention`, `evidenceItem`, `ArtifactRegistryRepository.get`.
  - New type `LoadClaimRecord`.
- `loaders/MetricsLoader.scala` (F2): new sort key; adds `MetricsReader.metricWindows` and `MetricWindowPage`; one shared item verifier.
- `neptune/NeptuneBulkLoad.scala` (F1, F6): adds `LoadStep.HeldForVertices`, `LoadExecution.operatorActionRequired`, and the cluster lock item.
- `neptune/NeptuneLoadPlanner.scala` (RISKS 3): `NeptunePlanInput.supportingWork` is now a required `RowSource`.
- `rows/SparkLoadExport.scala` (F11): adds `checkAnchor` and problem codes `LOAD_EXPORT_MISSING_ANALYTICS_MANIFEST` and `LOAD_EXPORT_MANIFEST_HASH_MISMATCH`.
- `StorageComponents.scala`: passes the required supporting-work source.

Tests and resources, under /home/daniel/Projects/ScholarChain/modules/storage/src/test/:
- `resources/scholarchain/storage/storage-config-v1.yaml`: new `storageRuntime.http` block. Values: maxConnections 6, connectionTimeoutMs 1100, socketTimeoutMs 5300, connectionAcquisitionTimeoutMs 1200, connectionTimeToLiveMs 61000, apiCallTimeoutMs 9700, apiCallAttemptTimeoutMs 4900. All are inside the agent-report-07 bounds.
- `scala/scholarchain/storage/`:
  - `StorageComponentsSuite.scala`, `dynamodb/DynamoSuite.scala`, `loaders/LoadersSuite.scala`, `vectors/VectorSuite.scala`, `rows/LoadExportSuite.scala`, `rows/LoadExportFixture.scala`, `s3/S3Suite.scala`, `s3/ObjectStorePortSuite.scala`
  - `aws/AwsAdaptersSuite.scala`, `aws/AwsErrorsSuite.scala`
  - `neptune/NeptuneLoadSuite.scala`, `neptune/GraphQuerySuite.scala`

## COMMANDS RUN
- `sbt --client storage/Test/compile`, several times through the hook-started server. Errors fixed on the way:
  - a `/*` inside a doc comment;
  - test call sites that passed `supporting = None`;
  - an unused default argument.
- `sbt --client storage/test`: 166 passed after the main changes and before the new tests, then 189 passed.
- Revert-and-restore runs with `sbt --client "storage/testOnly …"` (results in the table below).
- `sbt --client "storage/scalafmtAll; storage/scalafmtCheckAll; storage/test"`: 189 passed, 1 ignored.
- `sbt --client shutdown`, then confirmed with `ps` that 0 java processes remained, then a single `sbt -batch check` (log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/check-final-02b.log).
- Blocked by the guard hook: a `python3` heredoc editing `s3/ObjectStore.scala` and `aws/S3ObjectStore.scala` was refused as "Secret access denied", apparently a false match on the path text. I did not retry the shell form; I made those two edits with the Edit tool.
- Process deviation: twice I issued Scala edits in parallel (AwsClients.scala; then ObjectStore.scala and S3ObjectStore.scala). I checked each affected file's first line and content right afterwards; all were intact. Every Write after that was one at a time, and each new file's first line was verified.

## TEST RESULTS
Final lines of `sbt -batch check`, verbatim (ANSI codes removed):
```
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 117, Failed 0, Errors 0, Passed 117
[success] Total time: 402 s (0:06:42.0), completed Oct 28, 2026, 9:30:18 PM
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite started
scholarchain.contracts.core.RejectRecordUnicodeContractSuite: finished 0.079s
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite finished: 0 failed, 0 ignored, 3 total 0.082s
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 0 s, completed Oct 28, 2026, 9:30:18 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 28, 2026, 9:30:18 PM
exit=0
```
- Earlier lines in the same run:
  - `markTestAttempt: touched …`
  - `checkBuildPolicy: OK (13 projects; …)`
  - `AwsStorageIntegrationSuite finished: 0 failed, 1 ignored, 0 total` (excluded from check, as intended).
- Module summaries, in order:
  - core: 221 and 221 (two Scala builds)
  - **storage: `Passed: Total 189, Failed 0, Errors 0, Passed 189, Ignored 1`**
  - then 130, 101, 135, 117 and 3.

## PER-FINDING TABLE
| Finding | Verified? | Fix | Test(s) | Revert-and-restore |
|---|---|---|---|---|
| Step 1: `storageRuntime.http` | Yes. Without the block, StorageComponentsSuite failed at initialization. | Fixture block added; `HttpClientBounds.fromConfig`; AwsStorage builds every client from the config; doc comment updated. | StorageComponentsSuite "storageRuntime.http reaches the HTTP pool and SDK call timeouts of every AWS client". It checks all 7 values, the client apiCall and attempt timeouts (9700 and 4900 ms), that `ports` builds 3 clients, and that an over-cap value is refused rather than clamped. | n/a |
| F1 (major), NeptuneBulkLoad | Yes. On a rerun the old code ran `case _ => Vector.empty` and submitted relationships with no dependency. | Relationships are claimed and submitted only when the vertex step is Submitted, AlreadySubmitted or NothingToLoad. Otherwise the step is `HeldForVertices(<vertex step>)`, `operatorActionRequired = true`, and the relationship claim is left untouched. | NeptuneLoaderSafetySuite: "a failed vertex start holds the relationship load on every rerun; its claim is not consumed" (THROTTLED on start, 2 reruns, zero submissions, claims = [neptune-vertices]); "a vertex job started without a recorded submission also holds relationships"; "after a normal vertex submission, relationships are submitted with the vertex dependency". | Done. The old dependency logic, put back, failed 2 of 5 tests: "rerun 1: Submitted(load-00000001)" and "LoadExecution(…ClaimedWithoutSubmission…, Submitted…)". Restored; `cmp` identical. |
| F2 (major), RM2 | Yes. The old sk `W#…#M#…#R#<run>` cannot select a run. | Metric sk is now `R#<runId>#M#<metricVersion>#W#<start:4>-<end:4>`. New `MetricsReader.metricWindows` (begins_with `R#<run>#M#<mv>#W#`, limit 1..100, opaque continuation that must carry this run and version's prefix). Every metric read checks the record against its key. Rank items' `metricItemSk` follows the new key. | MetricWindowsSuite (4 tests): key layout; RM2 with two runs at page sizes 1, 2 and 10, no cross-run items, correct `next`; a continuation from another run is refused; RM1 and RM3 select one run each. | Done. The old key layout, put back, failed 4 of 4: run A's RM2 read returned `metric item W#2015-2026#M#collab-metrics-v1#R#run-b862…` from run B (reported CORRUPT). Restored; `cmp` identical. |
| F3, HEAD lost response | Yes | Every HEAD write stores a fresh `writerToken` (injectable `newToken`, a random UUID by default). On CONDITION_FAILED: consistent re-read; success only if status, the expected new version and the token all match. | DynamoSuite: "HEAD writes whose response was lost are recognized as the caller's own by the writer token" (createHead and transition each lose a response, both return Right, exactly 2 writes); "a concurrent writer making the same transition still loses: tokens differ". | n/a |
| F4, text key vs keptExisting | Yes | The text key stays chunk-scoped. A CONFLICT re-reads the stored document; if it differs only in `runId` and `provenance`, the result is `TextPutOutcome.KeptExisting(existingRunId)`, nothing is written, and the unit continues to the writer, which reports keptExisting. | LoadersSuite: "an unchanged unit from a later graph run reaches keptExisting through the loader (text and vector)" (3 kept at text level, 3 at vector level, 0 rejects, 0 new writes, stored runId still the first run). S3Suite semantic-text test extended: KeptExisting, and a CONFLICT when evidenceRefs differ. | n/a |
| F5, facet `.take(8)` | Yes | `VectorLoadReport.facetTruncations` (chunkId, facet, total, kept) plus `truncatedUnits`. The unit's own entity is always kept. Truncation is not a reject. | LoadersSuite "facets above the metadata list bound are truncated visibly: reported per unit, entity kept" (20 researchers, 8 kept, the profile keeps its own ID last in sort order, nothing in the reject sink). | n/a |
| F6, one run per cluster | Yes. It was a read followed by a put. | Lock item `(neptune-graph/<cluster>, CURRENT)` written put-if-absent; its content hash covers cluster and run. The same run is Unchanged; another run gets CONFLICT naming the holder. The per-run plan record is still written. | NeptuneLoaderSafetySuite: "two graph runs racing for one cluster: exactly one takes the lock and submits" (run B runs inside run A's check-to-write window; A gets CONFLICT naming B; every submission is B's; another cluster is independent); "concurrent loaders of two runs on threads: one winner per cluster, every time" (10 rounds). | n/a |
| F7, bisection | Yes | New `StorageError.AccessDenied`. The writer bisects only on INVALID_REQUEST. ACCESS_DENIED, NOT_FOUND, LIMIT_EXCEEDED (quota), CONFLICT and CORRUPT stop the write at the first such response and return Left; the remaining batches are not sent. | VectorSuite: "whole-operation errors fail fast…" (6 vectors in batches of 3: 1 PutVectors call, 0 written, 0 rejects, for each of the 3 errors; a denied pre-read gives 0 puts); "only a validation error (INVALID_REQUEST) is bisected" (3 calls). AwsErrorsSuite now expects ACCESS_DENIED for S3 403, S3 Vectors, Neptune, and DynamoDB 400 AccessDeniedException. | n/a |
| F8, IAM wording | Yes | AwsStorage doc comment rewritten; restated in the IAM section below. | Doc only | n/a |
| F11, manifest anchor | Yes. The sha was computed but never compared. | Before any part file is read, `graph-analytics-manifest.json` is read (bounded at 4 MiB) and checked: schemaVersion `graph-analytics-manifest-v1`; `loadExport.manifest == load-exports/_manifest.json`; `loadExport.schemaVersion == graph-load-export-v1`; runId equal to the manifest's; and `loadExport.manifestSha256 == ContentHash.ofBytes(_manifest.json bytes)` (`sha256:<hex>`, exactly what Spark records with `ContentHash.ofText`). | LoadExportSuite: "a consistent rewrite of the manifest and its part files is refused by the analytics manifest hash" (the same rewrite verifies with a recomputed anchor and is refused with `LOAD_EXPORT_MANIFEST_HASH_MISMATCH` against the original); "a missing, foreign-run or malformed analytics manifest refuses the export". The fixture now writes Spark's anchor. | n/a |
| RISKS 2, permissive fakes | Yes, all four | KEYS_ONLY projection, including the last evaluated key; S3 head on a foreign object is CORRUPT and on a missing bucket is None; vector createIndex uses sameSpec. Also aligned: the adapter's 412 on a foreign object is CONFLICT, as the fake already reported. | DynamoSuite "KEYS_ONLY indexes return only table and index key attributes"; ObjectStorePortSuite "HEAD matches the S3 adapter…"; AwsAdaptersSuite S3 412 test extended; VectorSuite "the fake compares non-filterable keys as a set…" | No existing test relied on these: all 166 passed after the fake changes. |
| RISKS 3, `supportingWork = None` | Yes. Six NeptuneLoadSuite call sites used `None` to skip the check. | `supportingWork: RowSource` is now required; there is no opt-out. The six call sites now pass real supporting rows. | NeptuneLoadSuite "supporting-work evidence cannot be switched off…". `compileErrors` shows that `None` does not type-check (a control snippet with a source compiles cleanly); at runtime an empty source rejects every COAUTHORED_WITH as MISSING_EVIDENCE while AUTHORED still loads. | n/a |
| RISKS 4, ListBucket | Report item | See IAM below | n/a | n/a |

## VALIDATION RESULTS (gate)
- **Long text is not in vector metadata:** unchanged and still MET.
- **Neptune IDs equal Spark IDs:** unchanged and still MET.
- **COAUTHORED_WITH traceable to work evidence:** MET, and the supporting-work check can no longer be bypassed (RISKS 3).
- **DynamoDB keys serve the stated access patterns:** now MET. Every pattern names its key and reader, and each is tested against distractor data (table below).
- **Loaders are idempotent:** MET, including the Neptune failure paths (F1), HEAD lost responses (F3), unchanged units in a new run (F4), and the atomic cluster lock (F6).
- **AWS tests bounded and separately enabled:** unchanged (ignored in check).

## IDEMPOTENCY AND BOUNDS EVIDENCE
- **Neptune load:**
  - A claim without a recorded submission is never resubmitted, and relationships are never submitted without the vertex dependency.
  - The relationship claim stays free until the operator resolves the vertex load, so a later rerun submits relationships with the dependency.
  - The cluster lock is one put-if-absent item, so exactly one run can hold it (deterministic interleaving test plus 10 threaded rounds).
- **RunLedger HEAD:**
  - A lost response followed by a retry gives Right, with exactly one item and two writes.
  - A different writer token gives CONDITION_FAILED.
- **Text and vectors:**
  - A new run of unchanged units writes 0 objects and 0 vectors and reports keptExisting at both levels.
  - Facets are bounded at 8 IDs, and truncation is reported.
- **Vector writes:**
  - A whole-operation error costs exactly 1 request; the remaining batches are not sent.
  - A validation error is bisected (one failed batch of 6, then 3 + 3).
- **Load export:** the anchor is checked before any part file is read; `maxRecords` is still enforced (reads are exactly `_manifest.json` and `graph-analytics-manifest.json`).
- **RM2:** page size 1..100; a continuation must carry the requested run and version's prefix.
- **HTTP:**
  - Pool and timeouts come from `storageRuntime.http`.
  - Every client gets apiCallTimeout and apiCallAttemptTimeout from it.
  - Values are re-checked against the same caps as `core`.
- **Load results:** in-memory fakes and SDK stubs only. No cloud load was run.

## SCHEMAS, KEYS, ACCESS PATTERNS (updated) and the tests that prove each
Table attribute names and GSIs are unchanged (Terraform is unaffected). What changed: the ResearcherMetricCache sort-key value format, the HEAD `writerToken` attribute, and the access-pattern statements.

| ID | Key / operation | Reader | Proven by |
|---|---|---|---|
| RL1 | GetItem (runId, MANIFEST) | getManifest | DynamoSuite "RL1-RL5…" |
| RL2 | Query runId, begins_with EVENT# or LOAD# | events, loadClaims | same |
| RL3 | GetItem (runId, HEAD); HEAD = {status, version, writerToken} | head | same, plus the F3 tests |
| RL4 | byStage (pipelineStage, stageSortKey=runId), KEYS_ONLY, sparse | runsOfStage (reads only runId) | same, plus "KEYS_ONLY indexes…" |
| RL5 (new) | GetItem (runId, SUBMIT#<target>#<planHash>) | submission | same |
| EL1 | GetItem (sourceId, `<policyVersion>#<runId>`) | get | DynamoSuite "EL1-EL3…" |
| EL2 | Query sourceId, begins_with `<policyVersion>#` | decisionsForMention | same (`er-v10` does not leak into `er-v1#`) |
| EL3 | byTarget (targetId, begins_with `<pv>#<run>#`), ALL, sparse | acceptedMentions | same |
| QS1 | GetItem (queryId, PLAN or ANSWER). QS2 removed: no reader, and two GetItems serve it. | getPlan, getAnswer | DynamoSuite "QS1, EB1-EB3, AR1-AR3…" |
| EB1 | GetItem HEADER, then Query begins_with EV# bounded by evidenceCount (now declared as a prefix query) | get | same |
| EB2 | GetItem (bundleId, EV#<evidenceId>), only after HEADER exists | evidenceItem | same (an uncommitted bundle is invisible) |
| EB3 | byQuery (queryId, bundleId), KEYS_ONLY, sparse | bundlesForQuery | same, plus "KEYS_ONLY…" |
| AR1 | GetItem (artifactName, version), including the lock (neptune-graph/<cluster>, CURRENT) | get | same, plus NeptuneLoaderSafetySuite |
| AR2 | Query artifactName | versions | same |
| AR3 | byRun (runId, artifactVersionKey), ALL | byRun | same |
| RM1 | GetItem pk=`R#<researcherId>`, sk=`R#<runId>#M#<metricVersion>#W#<start:4>-<end:4>` | metrics | MetricWindowsSuite |
| RM2 | Query pk, begins_with `R#<runId>#M#<metricVersion>#W#`, paged | metricWindows | MetricWindowsSuite |
| RM3 | Query pk=`K#<runId>#<start:4>-<end:4>#<metricVersion>#<METRIC>`, sk=`<rank:000000>`, Limit k | topK | MetricWindowsSuite |

A meta-test ("every declared access pattern is covered…") asserts this ID set equals the declared set.

Other changes:
- **New StorageError code:** `ACCESS_DENIED`.
- **New load-export problem codes:** `LOAD_EXPORT_MISSING_ANALYTICS_MANIFEST`, `LOAD_EXPORT_MANIFEST_HASH_MISMATCH`.
- **New report types:** `VectorLoadReport(perIndex, textsKeptExisting, facetTruncations)` and `LoadExecution.operatorActionRequired`.

## IAM REQUIREMENTS (corrected, for infra-engineer, Phase 12)
- **Neptune, runtime role (F8, restated):**
  - The action set may contain only `neptune-db:ReadDataViaQuery` and `neptune-db:GetQueryStatus`.
  - The resource is the cluster: `arn:aws:neptune-db:<region>:<account>:<cluster-resource-id>/*`.
  - Neptune data-plane IAM resources are cluster-scoped, so read-only access is expressed by the action set and cannot be expressed by endpoint.
  - `neptune.readerEndpoint` is a routing choice only; it keeps reads off the writer.
  - No write or loader actions (`WriteDataViaQuery`, `DeleteDataViaQuery`, `StartLoaderJob`, and so on).
- **Neptune, loader role:** `neptune-db:StartLoaderJob` and `neptune-db:GetLoaderJobStatus` on the cluster resource.
- **Bulk-load role attached to the cluster (`neptune.bulkLoadRoleArn`):** `s3:GetObject` and `s3:ListBucket` on `graph/neptune-load/*`.
- **S3, runtime role (RISKS 4):**
  - `s3:GetObject` on the prefixes it reads, plus `s3:ListBucket` on those buckets, restricted with an `s3:prefix` condition to the same prefixes (for example `semantic-context/*`).
  - Why: without ListBucket, S3 answers a missing key with 403 instead of 404. The adapter maps 404 to None (absent) but 403 to ACCESS_DENIED. Without the permission, a normal "not there yet" read becomes an access error and `head`/`get` stop distinguishing absent from forbidden.
- **S3, loader role:**
  - `s3:GetObject` and prefix-scoped `s3:ListBucket` on `graph/*/run=*/load-exports/*` and `graph/*/run=*/graph-analytics-manifest.json` (new, needed for F11).
  - Put-if-absent writes to the neptune-load, semantic-context and reports prefixes.
- **S3 Vectors:**
  - Loader: `GetVectorBucket`, `GetIndex`, `GetVectors`, `PutVectors`.
  - Runtime: `QueryVectors` (plus `GetVectors` if used).
- **DynamoDB:**
  - Repositories: `PutItem`, `GetItem` and `Query` on the tables and their GSIs (`index/*`), with no DeleteItem in production roles.
  - Loader on ArtifactRegistry: PutItem and GetItem, for the cluster lock.
- **Unchanged:** cluster parameter `neptune_query_timeout` ≤ `neptune.queryTimeoutMs`.

## RETRIEVAL LIMITATION FOR rag-engineer (F5)
- `researcherIds`, `topicIds` and `institutionIds` hold at most 8 IDs each (the unit's own entity first, then canonical order).
- A metadata filter on an ID beyond the first 8 does not match that vector; for example, community or summary units with more than 8 members.
- Truncations are listed in `VectorLoadReport.facetTruncations`.
- Retrieval must not treat a filter miss as "not a member": membership comes from the graph or metric stores.

## ASSUMPTIONS
- Neptune data-plane IAM resources are cluster-scoped; S3 without ListBucket returns 403 for missing keys; DynamoDB sends AccessDeniedException as HTTP 400. All from documentation knowledge, not re-read this session.
- QS2 was dropped as a stated pattern rather than given a reader. Plan and answer are two GetItems.
- A rerun that hits `HeldForVertices` needs an operator to check the cluster's loader jobs. No automatic recovery is implemented, by design.

## RISKS
- **Guard false positive:** the guard hook blocked a harmless shell edit of `aws/S3ObjectStore.scala` and `s3/ObjectStore.scala` as secret access, apparently because of path text. This is for factory-engineer or the human to review. I did not retry it and did not change the floor.
- **Recovery after F1 needs a human:** once a vertex claim exists without a submission record, resolving it is a manual action. There is no tooling yet to record an operator decision.
- **Unverified limits:** every numeric service limit is still labelled `verified=false` (unchanged).
- **Path template bounds:** path templates still rely on the time budget on dense graphs (reviewer RISKS 6, unchanged).

## MANUAL ACTION REQUIRED
- The bounded AWS integration suite was not run (deferred to the cloud phases).
- Two items for the infra-engineer Phase 12 work order:
  - the corrected Neptune IAM wording (F8);
  - the prefix-scoped `s3:ListBucket` for runtime and loader roles, and read access to `graph-analytics-manifest.json` for the loader.
- Findings 9 and 10 are not mine; they remain with the human and build-engineer.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: contract tests and bounded load test, code review (code-reviewer re-review of F1–F8, F11 and RISKS 2–4), then human ratification.
