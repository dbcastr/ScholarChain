# Phase 08 agent report 09 (rag-engineer, repair 02 step 4: findings 2, 3, 6, 8, 10 and fixture fallout), verbatim

Orchestrator note on the "foreign sbt check" this report mentions: build-engineer (agent-report-07) kept making tool calls in the background after delivering its COMPLETE report. The orchestrator stopped that agent (TaskStop) at about 00:20 on 2026-11-03. build.sbt (23:01) and project/BuildPolicy.scala (22:59) were not modified after its report, so agent-report-07 still describes the build files. The `sbt --client check` at 00:08:55 (scratchpad/check5.log) is most likely that stray run; its result is void, as rag-engineer states. rag-engineer's final `sbt -batch check` below ran with no other sbt process running.

## Phase 08 repair 02, step 4 (rag-engineer): result

All seven work-order items are done in modules/rag/** only. The single final `sbt -batch check` passed (exit 0, markTestRun ran, 0 `[error]` lines). rag now has 117 passing tests and 2 ignored; it had 89.

One thing is still blocked. storage's `ObjectStore` port has no delete operation, so the run-scoped AWS ingestion cannot clean up its S3 text objects through storage's ports. The code, its guards and the cleanup logic are written and tested offline. Until storage provides that port, the AWS suite refuses to start rather than leave objects behind. That is why the status is BLOCKED-ON storage-engineer.

Something else to know: during my mutation testing, another `sbt --client check` that I did not start ran on the shared sbt server (00:08:55 to about 00:17, log `scratchpad/check5.log`). It compiled mutation 8 while that mutation was on disk, so its red result (rag 1 failed) is invalid. I restored the file, did not touch that process, and ran my final check only after confirming no other sbt process was running. An earlier stale polling loop (waiting on check4.log) also suggests another agent was working in this repository at the same time.

```text
STATUS: BLOCKED-ON
OWNER: rag-engineer
WORK ORDER: Phase 08 repair 02, step 4: storage fallout and finding 6 (direct-path refresh), fixture fallout
  (visibility timeout), finding 3 (restore TextSuite), finding 2 (run-scoped opt-in AWS ingestion),
  finding 8 (bind before embedding), finding 10 rag part (deterministic concurrency test), no scratch files.

FILES CREATED (/home/daniel/Projects/ScholarChain/...):
- modules/rag/src/main/scala/scholarchain/rag/embedding/DirectStorage.scala
  The direct path's storage surface, built only from storage's public classes. `of(StorageComponents)`
  is the deployment storage; `compose(...)` takes explicit ports, text store and catalog.
- modules/rag/src/main/scala/scholarchain/rag/ingest/IntegrationScope.scala
  IntegrationScope (`it-<8..32 a-z0-9>`, the text prefix `semantic-context/it-<token>/`, a run-scoped
  locate, and the `it-*` catalog), ScopedWrites (records every write before it happens; bounded),
  ScopedObjectStore and ScopedVectorStore (guarded ports), ObjectDeleter (rag-side trait),
  CleanupReport and ScopedCleanup.
- modules/rag/src/test/scala/scholarchain/rag/ingest/ScopedIngestionSuite.scala (6 tests)

FILES MODIFIED:
- modules/rag/src/main/scala/scholarchain/rag/embedding/EmbeddingPipeline.scala
- modules/rag/src/main/scala/scholarchain/rag/ingest/BoundedIngestion.scala
- modules/rag/src/test/scala/scholarchain/rag/text/TextSuite.scala (was 1 byte; now 19 tests)
- modules/rag/src/test/scala/scholarchain/rag/embedding/EmbeddingPipelineSuite.scala
- modules/rag/src/test/scala/scholarchain/rag/RagFixtures.scala (adds RendezvousEmbedder and CountingEmbedder)
- modules/rag/src/test/scala/scholarchain/rag/context/SemanticContextSuite.scala (line 174: `location(spec.indexName, u.runId, u.chunkId)`)
- modules/rag/src/test/scala/scholarchain/rag/ingest/ThroughputSuite.scala (fake queue visibility taken from config)
- modules/rag/src/test/scala/scholarchain/rag/integration/AwsSuites.scala
- modules/rag/src/test/scala/scholarchain/rag/integration/RagIntegrationProfile.scala
- modules/rag/src/test/resources/scholarchain/rag/rag-config-v1.yaml (visibilityTimeoutSeconds 45 -> 150, with the formula)
- modules/rag/src/test/resources/scholarchain/rag/rag-integration.properties
- prompts/**: unchanged.

COMMANDS RUN:
- Read the phase docs and the storage, core and build sources.
- Iteration through the sbt server that the format hook started (`sbt --client`): rag/test,
  rag/Test/compile, rag/compile, and rag/testOnly on the changed suites.
- Mutation runs (below). Each mutated source was backed up to scratchpad/mut/, restored with cp and
  checked with cmp ("ALL-RESTORED").
- `sbt --client shutdown`; then waited until no sbt JVM was running.
- `sbt -batch -Dsbt.color=false check`, run once. Log:
  /tmp/claude-1000/-home-daniel-Projects-ScholarChain/b019f08f-86f8-496e-84d0-7afb2cf23967/scratchpad/check-rag-r02.log
- Blocked by guard-dangerous.sh: a python heredoc that edited EmbeddingPipeline.scala matched the
  secret-file pattern. I did not retry any variant; I used the Write and Edit tools instead.

TEST RESULTS (final sbt -batch check, exact lines):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
==> i scholarchain.storage.integration.AwsVectorIngestionSuite ignored 0.0s
==> i scholarchain.storage.integration.AwsStorageIntegrationSuite ignored 0.0s
==> i scholarchain.rag.integration.AwsIngestionSuite ignored 0.0s
==> i scholarchain.rag.integration.BedrockSmokeSuite ignored 0.0s
[info] Passed: Total 252, Failed 0, Errors 0, Passed 252
[info] Passed: Total 252, Failed 0, Errors 0, Passed 252
THROUGHPUT direct: render+prepare 3000 units in 2930 ms (1024 units/s); embed+store in 2703 ms (1110 units/s, 60 PutVectors); skip-unchanged rerun in 1738 ms
THROUGHPUT queued: enqueue 1000 in 622 ms (100 SendMessageBatch); worker 1000 in 2154 ms (464 units/s, 201 receives)
[info] Passed: Total 117, Failed 0, Errors 0, Passed 117, Ignored 2      (rag)
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 250, Failed 0, Errors 0, Passed 250, Ignored 2      (storage)
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 526 s (0:08:46.0), completed Nov 3, 2026, 12:28:24 AM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
exit=0
The log has 0 lines containing "[error]". No sbt process is left running.

New or changed tests (file :: test name):
- TextSuite.scala (19 tests):
  - "TextBuilder refuses every digit in template text; numbers enter only as years"
  - "TextBuilder refuses non-printable and non-ASCII template text and empty literals"
  - "TextBuilder records literal spans; templateOnly masks exactly the literals"
  - "checkRendered: a non-year number in template text is a finding"
  - "checkRendered masks literals: numbers in titles are source data, not claims"
  - "every fixture rendering passes checkRendered and writes digits only inside literals or years"
  - "a rendering whose template text states a number is refused as EXACT_METRIC_IN_TEXT"
  - "isYear: exactly four digits within 1000..2999"
  - "scan detects every metric sentence of Spark's semantic-summary-v1 templates" (20 sentences,
    copied from modules/spark/.../semantic/Summaries.scala with fixture values)
  - "scan ignores years, windows and numbers inside identifiers"
  - "each metric term is detected on its own, before and after a number" (49 term instances,
    including co-author/coauthor variants and k-core)
  - "every MetricTerms pattern is covered by a detected term instance"
  - "normalization: NFC first"
  - "normalization: controls, format, bidi, zero-width and separators become one space" (22 code points)
  - "normalization: runs collapse to one space; leading and trailing blanks are trimmed"
  - "normalization: unpaired surrogates are refused, never repaired; null is refused"
  - "normalization is idempotent"
  - "literal: bounded in code points, cut at a code-point boundary with an ASCII ellipsis"
  - "per-field limits of the templates: names 120, titles 300, venues 160 code points"
- EmbeddingPipelineSuite.scala (16 tests; 13 before):
  - new "binding first: an index bound to model A refuses model B before any model call or write" (finding 8)
  - new "existing keys under another model are EXISTING_CONFLICT even without a binding record"
  - new "second run, identical text, changed communityId: metadata refreshed, filters fresh, no model call" (finding 6)
  - new "a vector that vanishes between the check and the refresh is embedded, not lost"
  - rewritten "embeddingWorker.concurrency bounds parallel model calls (deterministic rendezvous)"
    (finding 10: CyclicBarrier, no sleeps; concurrency 4 and 3; asserts peak == threads == bound and failures == 0)
  - removed: the old "another model version is refused ..." test, which assumed binding happened after embedding.
- ScopedIngestionSuite.scala (6 tests):
  - "integration scope: it-<token> text prefix and it-* index specs with the configured dimension"
  - "scoped run: texts only under the scope, vectors only in it-*, no DynamoDB item, exact cleanup"
  - "a missing it-* index refuses the run before anything is written"
  - "cleanup runs when the session fails after writing"
  - "guarded ports refuse writes outside the scope, index creation and deletes"
  - "scoped cleanup refuses unrecorded keys, keys outside the scope and non-it indexes"

Mutation evidence (each reverted; cmp-verified):
1. checkRendered always returns Vector.empty: 3 TextSuite failures (the two checkRendered tests and the EXACT_METRIC_IN_TEXT test).
2. TextBuilder.fixed accepts digits: 1 failure ("TextBuilder refuses every digit...").
3. `co-?authors?` removed from MetricTerms: 4 failures (including "each metric term..." on 'Coauthor: 42.').
4. `k-core` removed from MetricTerms: 1 failure ('K-core: 42.').
5. isYear accepts 5-digit runs: 2 failures ("isYear..." on 10000, and "checkRendered: a non-year number...").
6. The direct path binds nothing up front, so binding happens only inside load (the original finding-8 bug): 1 failure ("binding first...").
7. Unchanged units are never refreshed: 2 failures (the communityId refresh test and the vanished-vector test).
8. Embedding pool sized at concurrency + 1: 1 failure (the rendezvous test, failed in 0.114 s, no hang). I observed this in my own run (scratchpad/mut8.log) and also in the foreign check5.log.
9. ScopedVectorStore records no vector keys: 2 ScopedIngestionSuite failures (the exact-cleanup test and the cleanup-after-failure test).

VALIDATION RESULTS:
- Item 1 (storage fallout): the compile error is fixed. DirectEmbeddingReport and IndexCounts now
  carry `metadataRefreshed`, and the report has `refreshReports`. Units in state Unchanged go to
  `loader(rejects).refresh(runId, model, units)` in batches of storageRuntime.load.maxRecords. A
  VECTOR_MISSING from the refresh, on a unit the check had seen as Unchanged, is re-routed to
  embedding instead of being reported. Every other refresh reject is forwarded to the sink.
  fetchText's runId rule is satisfied: the hit's document runId equals run 2, tested.
- Item 2 (fixture): visibilityTimeoutSeconds is 150. Core's minimums are 59 for the base fixture
  and 147 for the concurrency-1 edit (both stated in a YAML comment); the concurrency-3 edit needs
  at most 117. Every test config loads through ScholarChainConfig.from, which applies
  checkVisibilityTimeout. The fake queues pass storage's verification: the queued test asserts
  verifyEmbeddingQueue == Right(()), and the worker verifies again at startup.
- Item 3: TextSuite is restored with the tests above, and the 9 mutations above show they fail when the code is broken.
- Item 4 (finding 2): BoundedIngestion.runAws -> runScoped:
  - It requires the five `it-*` indexes to already exist with exact specs (DescribeOnly). Their names
    are `it-` plus each production name, with s3Vectors.dimension, s3Vectors.distanceMetric and
    storage's non-filterable keys.
  - Texts are written only under `semantic-context/it-<scope>/<it-index>/run=<run>/<chunk>.json`.
    Vectors are written only to `it-*` indexes in the configured vector bucket.
  - Each write is recorded before it happens, bounded by caps.maxVectors. A write outside the scope
    is refused by the guarded port.
  - Index-to-model bindings and refresh ledger records go to a run-local InMemoryDynamoStore. The run
    makes no DynamoDB call at all (tested: writeCount 0, callCount 0), so it can never write a
    production `vector-index-binding/<index>` record.
  - Rejects are returned in the result (rejectsPersisted=false), not written to the reports bucket.
  - Cleanup always runs, including after a failure or exception. It deletes only recorded,
    in-scope objects (through the ObjectDeleter) and recorded keys in `it-*` indexes (through
    VectorStore.deleteVectors), and refuses anything else.
  - The deployment path `BoundedIngestion.run(storage, ...)` is unchanged in behaviour and still
    writes the reject report.
  - RagIntegrationProfile docs and rag-integration.properties now state that the suites run only
    via `sbt ragIntegration`, that rag/Test excludes the tag, and how the run is scoped.
    AllVars (7 names) is unchanged and no new quoted SCHOLARCHAIN_RAG_IT* literal was added, so
    checkBuildPolicy stays OK (shown above).
- Item 5 (finding 8): the direct path calls `binder.bind` for every used index, in index-name
  order, before the state check, any model call or any write. A CONFLICT is a whole-session Left,
  matching the enqueuer.
- Item 6 (finding 10): done as described above.
- Item 7: I created no scratch or calibration files in the test tree. The 1-byte ScratchSuite.scala
  is untouched and nothing references it. Mutation backups are in the scratchpad only.

PROMPT AND MODEL VERSIONS: unchanged since agent-report-05.
- semantic-context-preamble-v1 and semantic-context-v1 (prompts/semantic-context/*).
- Templates rag-templates-v1, text-normalization-v1, exact-metric-guard-v1, abstract-chunking-v1.
- Embedding label `<models.embeddingModel>/titan-text-v2-codec-v1/dim-<s3Vectors.dimension>/norm/float`
  (fixture: amazon.titan-embed-text-v2:0/titan-text-v2-codec-v1/dim-256/norm/float).

GROUNDEDNESS AND RETRIEVAL RESULTS:
- RetrievalSmokeSuite and SemanticContextSuite are unchanged and pass inside the 117.
- Refresh retrieval check, on the researcher-profile index after a second run:
  - filter communityId = new community: returns exactly Alice, whose metadata and document are run 2;
  - filter on the old community: returns only Bruno;
  - filter runId = run 1: returns nothing; runId = run 2: returns all 8;
  - the old run-1 document still resolves.
- Exact-metric rule: layers 2 and 3 are now directly tested and mutation-checked. All 20 Spark
  metric sentences are detected; the 10 clean sentences (years, windows, IDs, ORCID) are not.
- Index counts in the scoped offline run (it-*): researcher-profile 8, collaboration-community 4,
  collaboration-path 2, paper-abstract 14, topic-institution-summary 12. That is 40 written and 40
  deleted, with 0 rejects, 0 production vectors and 0 DynamoDB writes.
- Offline throughput is in the TEST RESULTS block (in-memory fakes, not AWS numbers). The
  skip-unchanged rerun now includes a storage refresh check per unit, and was 1738 ms in the full
  check JVM.

ASSUMPTIONS:
- The `it-*` indexes are run-agnostic Terraform resources (as in storage's harness), and the scope
  lives in the text prefix and in the recorded keys. A rerun after a failed cleanup sees leftover
  `it-*` keys as Unchanged and refreshes them. Those keys are recorded first, so cleanup removes them.
- Run-local bindings in the scoped run are acceptable. The bind-before-embed ordering is still
  exercised; the conditional write against the real ArtifactRegistry is exercised only by the
  deployment path.
- A whole-session Left on a binding CONFLICT (rather than rejecting per index) matches storage's enqueuer.

RISKS:
- The AWS ingestion suite cannot run until the storage port below exists. When both gates are open
  it fails on purpose with "refusing to start: no scoped S3 object deleter".
- build.sbt's rag comment still says the AWS suites write "to the deployment's buckets and vector
  indexes". That is now stale. It is build-engineer's file, so I did not edit it.
- Concurrent sbt use by another session (described above) can invalidate check results. Treat
  scratchpad/check5.log as void.
- The S3 Vectors IAM action names listed below are from prior knowledge and were not re-verified this session.

MANUAL ACTION REQUIRED:
1. Human: delete modules/rag/src/test/scala/scholarchain/rag/scratch/ScratchSuite.scala and its directory (unchanged from before).
2. Human or orchestrator: find out which session ran `sbt --client check` at 00:08:55 (scratchpad/check5.log) and discard its result.
3. The bounded 10,000-vector AWS ingestion is still deferred to the cloud phases. Updated run instructions:
   - Prerequisites:
     - the storage object-delete port (below);
     - Terraform: the five production indexes plus it-researcher-profile-v1, it-collaboration-community-v1,
       it-paper-abstract-v1, it-collaboration-path-v1 and it-topic-institution-summary-v1 in
       s3Vectors.vectorBucket (dimension and metric from config, storage's non-filterable keys);
     - Bedrock model access;
     - a Spark graph run in the graph bucket;
     - the config file at SCHOLARCHAIN_CONFIG_FILE, using only the forwarded placeholders.
   - IAM for the integration principal (infra-engineer):
     - s3:GetObject on the graph run prefix;
     - s3:PutObject, s3:GetObject and s3:DeleteObject on arn:aws:s3:::<ragBucket>/semantic-context/it-*;
     - S3 Vectors GetVectorBucket, GetIndex, PutVectors, GetVectors, QueryVectors and DeleteVectors
       on the it-* index ARNs only;
     - bedrock:InvokeModel;
     - no DynamoDB permission is needed.
   - Run: set enabled=true locally in rag-integration.properties; export SCHOLARCHAIN_RAG_IT=1,
     SCHOLARCHAIN_RAG_IT_PROFILE, SCHOLARCHAIN_RAG_IT_GRAPH_RUN_ID, SCHOLARCHAIN_RAG_IT_CODE_VERSION
     and SCHOLARCHAIN_CONFIG_FILE; then run `sbt ragIntegration`. Never `sbt check`, and no longer
     `rag/testOnly`.
   - Caps: at most 10,000 vectors and 10,000 text objects recorded; 1,800,000 ms; a pre-run estimate
     of at most USD 0.50.
   - Objects: up to 10,000 S3 text objects and 10,000 it-* vectors are created, then deleted in the
     same run (about 10 DeleteObjects calls and 100 DeleteVectors calls). 0 DynamoDB items. 15
     timed queries (3 samples x 5 indexes).
   - Cost:
     - Bedrock = T/1000 x USD 0.00002. About 2.0M tokens, roughly USD 0.04, at 600 characters per
       unit; the worst case of 26.7M tokens (about USD 0.53) is refused by the 0.50 pre-run cap.
     - S3 and S3 Vectors request costs follow storage's formula in agent-report-02 (under USD 0.10).
       Storage-month cost is about 0, because the data is deleted at the end of the run.
     - Typical total about USD 0.15, worst case under USD 0.65.

BLOCKED-ON OWNER: storage-engineer
BLOCKED-ON EVIDENCE:
- storage's ObjectStore port has no delete. This is stated in storage's own doc on
  InMemoryObjectStore.deleteForTest: "the ObjectStore port itself has no delete". The only S3
  deletes live in storage's test tree (SdkScopedCleanup), which rag cannot use.
- Run-scoped locate and it-* catalog injection did NOT need a storage change: rag composes them
  from storage's public constructors (SemanticTextStore(store, bucket, locate), VectorIndexCatalog,
  VectorLoader, VectorWriter.fromConfig, VectorIndexBinder, EmbeddingIndexState).
- Requested signatures (storage main):
    package scholarchain.storage.s3
    /** Deletion of objects a bounded integration run wrote itself; never used by production paths. */
    trait ScopedObjectDeleter {
      /** S3 DeleteObjects (quiet = false) of 1..1000 keys of one bucket: Right(number deleted);
        * Left(Invalid) for more than 1000 keys; Left(Transient) when any key reports an error. */
      def deleteObjects(bucket: String, keys: Vector[String]): Either[StorageError, Int]
    }
    final class S3ObjectDeleter(client: software.amazon.awssdk.services.s3.S3Client) extends ScopedObjectDeleter
    object AwsStorage {
      def objectDeleter(config: ScholarChainConfig, credentials: AwsCredentialsProvider)
        : Either[String, (ScopedObjectDeleter, AwsClientSet)]
    }
    // InMemoryObjectStore: a matching fake (for example `def deleter: ScopedObjectDeleter`)
- rag will then adapt it to its ObjectDeleter and set RagIntegrationProfile.objectDeleter. Small
  rag follow-up, no change to the rest of the design.
- Non-blocking, for build-engineer: update the stale rag comment in build.sbt (see RISKS).

NEXT GATE: storage-engineer adds the object-delete port, then a short rag follow-up to wire it;
  code-reviewer re-review of the rag diff (EmbeddingPipeline, DirectStorage, IntegrationScope,
  BoundedIngestion, TextSuite, ScopedIngestionSuite, EmbeddingPipelineSuite); human ratification.
```
