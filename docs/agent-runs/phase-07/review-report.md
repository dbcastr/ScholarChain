# Phase 07 review report (code-reviewer, first review), verbatim

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 7 code review of the full working-tree diff against HEAD d1dbb0d (modules/storage/**, modules/core/**, build.sbt and project/**, modules/spark/**). Judged against the Phase 7 gate in docs/agent-runs/phase-07/prompt.md. I treated the agent reports (agent-report*.md, repair-01.md) as claims and checked them against the code.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: git status --porcelain; git diff --stat; git diff on build.sbt, project/Versions.scala, project/BuildPolicy.scala, the core ids/model/wire/oracle/config files, and the spark graph/exports/pipeline files; find over modules/storage (not target); wc -l; rg searches for METRIC_RECORD producers, GSI usage, RM2/W#, ClaimedWithoutSubmission and dependencies, hardcoded ARNs/regions/account IDs, cross-module imports (spark to storage: none), StorageRuntimeConfig usage, and the `http` key in the storage config fixture. I read every storage main source on the reviewed paths and the key tests (AwsAdaptersSuite, DynamoSuite, LoadExportSuite, IntegrationGateSuite, AwsStorageIntegrationSuite, IntegrationProfile). The guard hook blocked a few rg patterns that contained parentheses or brackets. I did not retry variants of the blocked commands; I read the files directly instead.
TEST RESULTS: not run (the reviewer is read-only and you asked for no JVM). The reports cite `sbt check` passing (agent-report-06: storage Passed 163, Ignored 1; markTestRun touched). I did not observe this myself, and see RISKS item 1: the tree has changed since that run.
VALIDATION RESULTS (gate, as verified):
- Long text not stuffed into vector metadata: MET. VectorMetadata.check forbids text/body/content/abstract/profile keys and caps strings and lists. Text goes to S3 (SemanticTextStore) with a textRef only. The adapter test asserts no `text` key in the PutVectors Document.
- Neptune IDs match Spark IDs: MET. CSV `:ID` values are the core node/edge IDs. CoauthorEdges is the default mode and uses `coauthor-<hex>`. GraphEdges mode filters work IDs and requires the single non-work entry to equal `coauthorEdgeId`.
- COAUTHORED_WITH traceable to supporting works: MET in the default composition. The planner requires the representative works to be loaded Work vertices, jointPublicationCount to equal the supporting-work count, and an absolute `evidenceRef`. GraphReader.coauthorEdgeEvidence refuses edges whose works are missing. (Risk: see RISKS item 3.)
- DynamoDB keys support the stated access patterns: NOT MET for RM2 (finding 2).
- Loaders are idempotent: MET for same-input reloads (S3 put-if-absent plus HEAD hash, DynamoDB attribute_not_exists plus a consistent-read hash compare, content-addressed Neptune plans and claims, vector pre-read). NOT MET on the Neptune claim/submit failure path (finding 1). Minor misreport on HEAD transitions retried after a lost response (finding 3).
- AWS integration tests bounded and separately enabled: MET. They are tagged AwsIntegration and excluded from Test, run through a separate forked config, and gated on `SCHOLARCHAIN_STORAGE_IT=1`. Caps are enforced before each write, and cleanup deletes only recorded in-scope resources. There is an env-forwarding gap (finding 10).
- Reviewer approves schema and failure-handling behaviour: NOT YET, because of findings 1 and 2.
- Other checks:
  - SDK retries are disabled on all clients. Error mapping is reasonable: 412 means CONDITION_FAILED, 409 is retried, ConditionalCheckFailed means CONDITION_FAILED, and throttling and 5xx are retried.
  - StartLoaderJob is never retried, so no duplicate loader jobs come from retries. PutVectors retries are idempotent upserts.
  - openCypher templates are constant and parameterized, end in LIMIT $limit, have one constant template per depth up to 6, and use a client-side time budget. GraphReader has no write method and CypherRequest has a package-private constructor.
  - Load-export verification covers tamper, unlisted files (only the `.crc` sidecar of a declared file is tolerated), truncated listing, sizes, counts and unsafe paths, and serves rows from the verified bytes.
  - No credentials, account IDs, ARNs or Regions are hardcoded in main code.
  - No Hadoop or Spark reaches runtime classpaths (checkRuntimeClasspaths plus inspectServicesJar). There are no spark-to-storage imports.
  - Every unverified service limit is labelled `verified=false`, with its source URL.
  - Ownership: every changed file is inside its author's territory. The orchestrator wrote only docs/agent-runs/phase-07/.
VERDICT: REQUEST_CHANGES
FINDINGS: severity | file:line | failure input | expected impact | owning agent
1. major | /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/neptune/NeptuneBulkLoad.scala:237-249 (with step at 182-200)
   - Failure input: execution 1 claims `LOAD#neptune-vertices#<plan>`. Then `loader.start` fails (the in-memory and real loader return THROTTLED when the 64-job queue is full; a client timeout after the server accepted the job maps to TRANSIENT), or `recordSubmission` fails after a successful start. The operator then reruns `execute`.
   - On the rerun, vertices are `ClaimedWithoutSubmission`. The relationship step still claims and submits, with `deps = Vector.empty`, because `case _ => Vector.empty`.
   - Impact: the relationship load runs with no dependency on a vertex load that never ran, or that is untracked and running concurrently. With failOnError=TRUE it fails or loads partially. The relationship claim is then consumed, so every later rerun returns AlreadySubmitted and COAUTHORED_WITH is never loaded without human repair. This contradicts the documented rule that "a claim without a submission record after a crash is reported to the operator rather than resubmitted blindly" (Repositories.scala:253-256).
   - No test covers this path.
   - Fix: when the vertex step is anything other than Submitted or AlreadySubmitted (or NothingToLoad), do not claim or submit relationships; return a step that needs operator action. Add a feature test that injects a vertex start failure, reruns, and asserts that zero relationship submissions happen.
   - Owner: storage-engineer.
2. major | /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/dynamodb/TableDesigns.scala:201-205 (key built at modules/storage/src/main/scala/scholarchain/storage/loaders/MetricsLoader.scala:26-27)
   - RM2 is declared as "list one researcher's metric windows for a graph run (begins_with W#)". The sort key is `W#<start>-<end>#M#<metricVersion>#R#<runId>`, with the run last, so no key condition can select one run.
   - Failure input: after graph runs A and B load the same researcher, `begins_with(sk, "W#")` with Limit k returns items from both runs, interleaved by window, and those pages are consumed by the other run.
   - Impact: the gate criterion "DynamoDB keys support stated access patterns" is false for RM2. No reader implements RM2. The DynamoSuite.scala:31-57 test checks only the operation shape, so it passes even though the key cannot serve the pattern.
   - Fix: either reorder the sort key (for example `R#<runId>#M#<mv>#W#<start>-<end>`, adjusting RM1) or restate RM2 as what the key actually serves. Add a test with two runs.
   - Owner: storage-engineer.
3. minor | /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/dynamodb/Repositories.scala:204-222 (and createHead at 171-186)
   - Failure input: a HEAD PutItem with `#v = :expected` is applied, then the response is lost (SdkClientException, mapped to TRANSIENT). The Retrier resends, and DynamoDB returns ConditionalCheckFailed because the version is now expected+1.
   - Impact: `transition` returns CONDITION_FAILED, a "lost race", for the caller's own successful write. createHead behaves the same way. There is no double-apply, but the outcome is ambiguous: the caller cannot tell its own win from a concurrent writer's.
   - Fix: on CONDITION_FAILED, do a consistent re-read and treat `status == to && version == expected+1`, with a writer token stored on HEAD, as success. Add a lost-response test like DynamoSuite's LostResponseStore.
   - Owner: storage-engineer.
4. minor | /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/VectorLoader.scala:147-151 (with modules/storage/src/main/scala/scholarchain/storage/s3/RunArtifacts.scala:110-125)
   - The semantic text object key is chunk-only (`semantic-context/<index>/<chunkId>.json`), but its bytes include `runId` and `provenance`.
   - Failure input: graph run B produces a chunk with the same ChunkId as run A (same entity, summary version, document type, window and text).
   - Impact: SemanticTextStore.put returns CONFLICT, so the loader rejects the unit as EXISTING_CONFLICT before VectorWriter's documented "runId-only difference is keptExisting" path (VectorWriter.scala:176) can run. Every unchanged unit of a new run shows up as a reject. The keptExisting behaviour is tested only on the writer directly and cannot be reached through the loader.
   - Fix: make the two components agree, either by run-scoping the text key or by excluding runId and provenance from the text object's identity comparison.
   - Owner: storage-engineer.
5. minor | /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/VectorLoader.scala:40-53
   - `researchers`, `topics` and `institutions` facets are silently truncated with `.take(8)`.
   - Failure input: a community-summary whose evidenceRefs name 20 researchers.
   - Impact: a researcherId filter for members 9 to 20 never matches that vector. Recall is lost silently, with no reject and no report.
   - Fix: record the truncation (a reject code or a stats counter), or document the cap as a retrieval limitation for rag-engineer.
   - Owner: storage-engineer.
6. minor | /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/neptune/NeptuneBulkLoad.scala:210-234
   - The "one graph run per cluster" check is a read of `registry.versions` followed by a put keyed `(neptune-graph/<cluster>, version=<runId>)`.
   - Failure input: two loaders for different runs execute concurrently. Both see no other run, both puts succeed (different sort keys), and both submit.
   - Impact: the invariant is not atomic.
   - Fix: use a single conditional lock item, for example `(neptune-graph/<cluster>, "CURRENT")` written with attribute_not_exists.
   - Owner: storage-engineer.
7. minor | /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/vectors/VectorWriter.scala:139-146 (with AwsErrors.scala:130-134)
   - Non-retryable batch errors that are not about one vector (AccessDenied mapped to INVALID, NotFound for a deleted index, ServiceQuotaExceeded) still trigger bisection.
   - Failure input: a missing `s3vectors:PutVectors` permission with a 500-vector batch.
   - Impact: about 999 PutVectors calls, followed by 500 SERVICE_REJECTED rejects, instead of one fast failure.
   - Fix: bisect only on validation-class errors; fail fast on access, not-found and quota errors.
   - Owner: storage-engineer.
8. minor | /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-07/agent-report-06.md:230 (also the AwsStorage.scala:29-32 doc comment)
   - The IAM requirement "neptune-db:ReadDataViaQuery on the reader only" cannot be expressed: Neptune data-plane IAM resources are cluster-scoped, not endpoint-scoped.
   - Impact: read-only access comes from the action set, not from the endpoint. If infra-engineer copies the claim literally into Terraform, it produces a wrong or impossible policy.
   - Fix: restate the requirement as "only read actions (ReadDataViaQuery, GetQueryStatus); the reader endpoint is a routing choice". The report is a record, so the correction belongs in the storage-engineer handoff and the infra-engineer work order.
   - Owner: storage-engineer (correction), infra-engineer (Phase 12).
9. minor | /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/model/Runtime.scala:79-80 and /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/graph/CoauthorGraph.scala:308
   - Two contract changes were made without version bumps:
     - (a) evidence-v1 now rejects formerly valid METRIC_RECORD referenceIds such as `metrics/<rid>/<window>`. Three frozen wire examples changed, and evidenceId and bundleId changed with them.
     - (b) COAUTHORED_WITH graph-edge IDs from the ratified Phase 6 pipeline change because sourceEvidence now includes the coauthor edge ID. Graph policyVersion (`coauthor-graph-v1`) stays the same.
   - Verified: nothing in the repository produces METRIC_RECORD evidence (no rag or services code), nothing has been persisted or loaded, the core GraphEdgeId formula is unchanged, and Spark run IDs change with codeVersion.
   - My judgment: both changes are acceptable as pre-release contract corrections. (b) fixes a real ID collision (174 rows sharing 87 IDs in the reported sample).
   - Condition: the human must record both as deliberate breaking changes in the Phase 7 gate record. I also recommend bumping the graph policy version (or noting why not), because the same policy version now maps to different edge IDs across code versions.
   - Owner: human decision; domain-engineer for (a), spark-engineer for (b).
10. minor | /home/daniel/Projects/ScholarChain/build.sbt:13-17 and 58-65
   - `storageIntegrationEnv` forwards only 4 variables, and the header says the build reads "exactly four". IntegrationProfile.AllVars (IntegrationProfile.scala:67-76) needs 8: TABLE, VECTOR_BUCKET, VECTOR_INDEX and NEPTUNE_READER are missing.
   - Impact: those targets work only through inherited sbt environment, and the documented interface is wrong. storage-engineer already reported this as BLOCKED-ON.
   - Owner: build-engineer.
11. minor | /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/rows/SparkLoadExport.scala:242 and 399-406
   - The manifest's own sha256 is computed but never compared with `graph-analytics-manifest.json` `loadExport.manifestSha256`, which Spark records.
   - Failure input: someone rewrites the manifest and the part files consistently.
   - Impact: the rewrite passes verification. This requires write access to the immutable run directory, so the risk is low. Adding an expected-manifest-hash check is cheap.
   - Owner: storage-engineer.
ASSUMPTIONS:
- AWS behaviour assumed from my own knowledge, not fetched this session:
  - S3 conditional writes return 412 (PreconditionFailed) or 409 (ConditionalRequestConflict).
  - The SDK raises NoSuchKeyException on HeadObject 404.
  - DynamoDB `attribute_not_exists(#pk)` on PutItem checks the full primary key.
  - Neptune IAM resources are cluster-scoped.
  - S3 Vectors PutVectors is an upsert.
- I ignored the concurrent `storageRuntime.http` core change except where it affects the validity of the reported test result (RISKS item 1).
RISKS:
1. The concurrent core change now requires `storageRuntime.http` (StorageRuntimeConfig.from, called at ScholarChainConfig.scala:389). The storage fixture /home/daniel/Projects/ScholarChain/modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml has no `http` section, so StorageComponentsSuite will probably fail to load its config. The `sbt check` pass in agent-report-06 predates this change. A fresh `sbt check` must be observed before ratification.
2. The fakes are more permissive than the services in places, with no current failing path:
   - The DynamoDB fake returns full items from KEYS_ONLY GSIs (byStage, byQuery).
   - The S3 fake's `head` on a foreign object returns None, while real S3 returns CORRUPT (missing sc-* metadata).
   - The fake's `head` on a missing bucket returns NOT_FOUND, while real S3 returns None.
   - The fake createIndex compares nonFilterableKeys by order, while the writer compares them as a set.
3. `NeptunePlanInput.supportingWork = None` silently disables the supporting-work check (NeptuneLoadPlanner.scala:448-463). StorageComponents always passes Some, but the API allows bypassing traceability.
4. Without `s3:ListBucket`, S3 returns 403 instead of 404 for a missing key. `get` and `head` then map to INVALID instead of None, so the runtime role's IAM needs ListBucket on the prefixes it reads.
5. Runtime services can construct AwsStorage.bulkLoader and StorageComponents.neptuneLoader. Read-only access holds by type only for GraphReader; IAM is the real control.
6. The path templates expand up to 6 hops before filtering and ordering. On dense graphs, the only bound is the time budget.
7. Every numeric service limit is still unverified (honestly labelled).
MANUAL ACTION REQUIRED:
- The human records the decision on finding 9 (evidence-v1 METRIC_RECORD tightening and the Phase 6 COAUTHORED_WITH edge-ID change) in the Phase 7 gate record.
- The bounded AWS integration suite has not been run (deferred to the cloud phases, as the reports state).
BLOCKED-ON OWNER: none (reviewer)
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes findings 1-7 and 11 to storage-engineer, finding 10 to build-engineer, finding 8 (handoff text) to storage-engineer and later infra-engineer, and finding 9 to the human. A fresh `sbt check` is needed after the storageRuntime.http change (RISKS item 1). Then code-reviewer re-reviews.
