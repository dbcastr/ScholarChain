# Phase 08 review report 02 (code-reviewer, re-review after repair 02), verbatim

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 08 re-review after repair loop 02, read-only. Scope: the whole uncommitted Phase 8 diff against HEAD 11dbb64 (build.sbt, project/**, modules/core/**, modules/storage/**, modules/rag/**, prompts/**), focused on what repair 02 changed.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `git status --porcelain --untracked-files=all`
- `git diff HEAD` on build.sbt, RunArtifacts.scala and S3Layout.scala
- `find modules project prompts build.sbt tests -newer .claude/.last-test-run -type f -not -path "*/target/*"`, which printed nothing
- `ls --time-style=full-iso` on the marker and the build files
- `cat`, `grep`, `rg` and Read on the files named below
- The guard blocked a few command forms: `cd`, rg patterns containing `|` or `(`, and a `wc ... ; rg` chain. I did not retry those forms; I used simpler commands or Read instead.
- I did not run sbt and left no sbt process running.

TEST RESULTS: Not run (the reviewer is read-only). I cite agent-report-09.md: `sbt -batch check` exited 0, rag Passed 117 with 2 ignored, storage Passed 250 with 2 ignored, and markTestRun touched .claude/.last-test-run. That marker's mtime is 2026-11-03 00:28:24.181. `find -newer` found no source, test or resource file under modules/, project/, prompts/ or tests/, and build.sbt is not newer either. build.sbt is from 23:01:46 and project/BuildPolicy.scala from 22:59:56, so that check run covered the current tree. scratchpad/check5.log is void, as the orchestrator's note says.

VALIDATION RESULTS:
- rag/Test truly excludes the AwsIntegration tag:
  - `awsIntegrationSettings` adds `Test / testOptions += --exclude-tags=AwsIntegration` (build.sbt:150-153), and rag applies it at build.sbt:498.
  - The `check` alias runs root `test`, which is `Test/test`, never `awsIntegration:test` (build.sbt:744-750).
  - Both rag AWS tests carry `.tag(AwsIntegration)` (AwsSuites.scala:17-20 and 72-75).
- The forked `ragIntegration` configuration forwards a closed list:
  - `forwardedEnv(ragIntegrationForwardedEnv)` is 7 RAG_IT names, plus SCHOLARCHAIN_CONFIG_FILE, plus the 27 placeholders.
  - Before forking, the task refuses a config file that is unreadable or uses an unlisted placeholder (build.sbt:499-514).
  - `BuildPolicy.checkRagIntegrationEnv` (project/BuildPolicy.scala:811-852) checks each list against RagIntegrationProfile, ConfigLoader.ConfigFileEnvVar and core's example file. It also flags SCHOLARCHAIN_RAG_IT* literals used anywhere in rag test sources.
  - Limit (disclosed): the forked JVM still inherits the sbt process environment.
- The scoped AWS ingestion cannot reach production (BoundedIngestion.scala:363-433, IntegrationScope.scala):
  - **S3 text:** writes go through ScopedObjectStore. ScopedWrites.recordObject only accepts the rag bucket, under `semantic-context/it-<token>/`, with no empty or dot-only segments.
  - **Vectors:** writes go through ScopedVectorStore. Only `it-*` indexes in the configured vector bucket are allowed. createIndex and deleteVectors are refused.
  - **DynamoDB:** the run uses a run-local `new InMemoryDynamoStore`, so no `vector-index-binding/<index>` record and no ledger item can reach the real table. The test asserts writeCount 0 and callCount 0.
  - **Reject reports:** `persistRejects = _ => Right(false)`, so nothing is written to the reports zone.
  - **Reads:** `input` only reads (sparkRunDirectory and openLoadExport, StorageComponents.scala:188-206).
  - **Cleanup:** ScopedCleanup only deletes recorded keys that are in scope or in an `it-*` index, and it always runs, including after a failure.
  - **Indexes:** a missing `it-*` index stops the run before any write.
- prompts/** is unchanged in repair 02.

VERDICT: APPROVE

PRIOR FINDINGS (status with code evidence)
1. **RESOLVED** (build-engineer). Evidence is under VALIDATION RESULTS above. One residue, a stale comment, is new finding B.
2. **RESOLVED** (rag-engineer). runAws now calls runScoped. Texts are written only to `semantic-context/it-<16hex>/it-<index>/run=<run>/<chunk>.json`, vectors only to the five `it-*` indexes, and bindings stay in a run-local store, so production bindings cannot be created. ScopedIngestionSuite tests this end to end with a planted production document left untouched. The only cleanup gap, the S3 object delete, is handled fail-closed: AwsSuites.scala:78-83 refuses to start while `objectDeleter == None`.
3. **RESOLVED** (rag-engineer). TextSuite.scala now has 19 tests. Each mutation I listed in round 1 fails at least one of them:
   - `checkRendered` returning `Vector.empty` fails at :56-57 (`f.exists(NonYearNumber)`), :60 and :100-101, and also at :124-125 through SemanticUnits.
   - `TextBuilder.fixed` accepting digits fails at :24-26 (`intercept[IllegalArgumentException]`).
   - Dropping `co-?authors?` fails at :256 on 'Coauthor: 42.'. No other term matches that sentence.
   - Dropping `k-core` fails at :256 on 'K-core: 42.' and at :263.
   - `isYear` accepting 5-digit runs fails at :133-135 on "10000" and "20155", and at :63-69 on "Seen 12345 times."
   - The Spark sentences (:141-163) and the clean sentences (:181-191) both have teeth: the first must be detected, the second must not.
4. **NOT RESOLVED, human action.** modules/rag/src/test/scala/scholarchain/rag/scratch/ScratchSuite.scala is still in the tree (untracked). Nothing references it.
5. **RESOLVED** (storage-engineer). EmbeddingWorker.run (EmbeddingWorker.scala:184-186) calls `EmbeddingQueueVerification.verify` under the retrier before it creates the pool or receives anything. A mismatch is a Left.
6. **PARTIALLY RESOLVED** (storage-engineer).
   - Stale facets are fixed for the in-order case. Run-scoped documents (S3Layout.semanticText adds `run=<runId>`) plus MetadataRefreshed (VectorWriter.scala:346 and 357-378, `refreshDetailed` at :162-215) bring metadata to the new run. rag's direct path calls `loader.refresh` (EmbeddingPipeline.scala:300-303), and the enqueuer refreshes too (EmbeddingEnqueuer.scala:188-266).
   - Out-of-order delivery can still revert the facets; see new finding A.
7. **RESOLVED** (storage-engineer).
   - `checkLocation` requires the text bucket and a first segment of `semantic-context`. Every segment must pass `safeSegment`: non-empty, not dots only, and only `[A-Za-z0-9._=-]`.
   - `resolve` also requires `loc == expected && loc.uri == textRef` before any read, then checks that the document's chunk, index, run and hash match (RunArtifacts.scala diff, `resolve`).
   - S3Suite.scala:372-414 covers `%2e%2e`, `?versionId`, fullwidth characters and the other tricks.
8. **RESOLVED** (rag-engineer). In runDirect, `bindAll(specs, model, runId)` (EmbeddingPipeline.scala:284) runs after checkEmbedder and before `states` and `embedAll`. EmbeddingPipelineSuite.scala:127-153 asserts 0 model calls and 0 writes.
9. **RESOLVED** (domain-engineer and storage-engineer).
   - Core's rule is in EmbeddingConfig.scala:136-207 and is applied in ScholarChainConfig.scala:407. Storage applies it again in EmbeddingQueueBounds.fromConfig (EmbeddingWork.scala:204-211).
   - Caveat, disclosed in agent-report-06: the rule bounds only the embed term. Sequential S3 and DynamoDB calls per message are not counted. On the other hand, the worker makes one embed call per message with no in-batch retrier, and the SDK apiCallTimeout covers SDK retries, so `maxAttempts * apiCallTimeoutMs` overstates that term. Correctness does not depend on the bound.
10. **RESOLVED** (storage-engineer and rag-engineer).
    - The CyclicBarrier rendezvous is deterministic. With exactly `bound` pool threads, every thread has to arrive at generation g before any can reach g+1.
    - A pool of bound+1 makes threads.size and peak differ. A pool smaller than bound times out at 30 s and raises `failures` above 0.
    - There are no sleeps (RagFixtures.scala:162-188; EmbeddingFixtures.scala:71-97; StorageComponentsSuite.scala:404-436; storage EmbeddingPipelineSuite.scala:420-428; rag EmbeddingPipelineSuite.scala:360-379).

NEW-DESIGN REVIEW (repair 02)
- **MetadataRefreshed cannot change the text, model or floats.**
  - `sameIdentity` requires entityId, documentType, summaryVersion, chunkOrdinal, textHash and modelVersion to be equal (VectorWriter.scala:409-414).
  - A refreshed key reuses the stored data: from `refreshDetailed`'s GetVectors, or read again at :360-363. AwsVectorStore requests returnData=true (AwsVectorStore.scala:156, 184), and float32 round-trips exactly.
  - The new textRef points to a document that resolve checks for the same hash.
  - A key that vanished between the two reads is written as a fresh key, which is correct.
  - Gate 1 still holds.
- **Last refresh wins:** confirmed, and depends on delivery order. See finding A.
- **Worker batches with a shared key:** one work per key per round, in receive order (EmbeddingWorker.scala:483-495). This prevents CONFLICTING_DUPLICATE. "Later" means later received, not the newer run.
- **Run-scoped documents:** put-if-absent with exact bytes. Another document under the same key is a CONFLICT. resolve and fetchText require doc.runId to equal the vector's runId. Old run documents still resolve.
- **Pointer hardening and queue verification:** as above.
- **Visibility formula:** as above.
- **DirectStorage.compose:** guarding vectors, texts and dynamo covers every write on the direct path, and the code agrees (DirectStorage.scala:61-91).
- **IntegrationScope and ScopedCleanup:** as above.
- **Bind before embed:** as above.

PHASE GATES (prompt.md)
1. **The same key cannot silently refer to different text: HOLDS.** The key binds the text hash, EXISTING_CONFLICT still applies to any identity or model difference, and a refresh keeps the text, model and floats.
2. **The embedding model version is stored: HOLDS.** It is in the metadata, and binding now happens before embedding on both write paths.
   - Caveat carried over from round 1: `StorageComponents.vectorWriter` (StorageComponents.scala:90) still bypasses the binder. No main-code caller uses it.
3. **Text can be fetched through the S3 pointer: HOLDS.** The pointer is now run-scoped and stricter, and RetrievalSmokeSuite and the second-run refresh test (rag EmbeddingPipelineSuite.scala:182-254) resolve it.
4. **Retrieval smoke tests pass: HOLDS.** Cited from the passing check.
5. **Exact metrics never come from vectors: HOLDS.** Layers 2 and 3 now have tests that fail if the code breaks (finding 3).
6. **Cost and object counts are reported: HOLDS.** Both harnesses are opt-in only and never run inside `sbt check`, both are scoped, and both clean up only what they recorded. Cost and object counts are in agent-report-08 and agent-report-09.

FINDINGS (severity | file:line | failure input | expected impact | owning agent)
A. **minor | storage EmbeddingWorker.scala:483-495 and 601-650, EmbeddingEnqueuer.scala:310-358, VectorWriter.scala:346 | out-of-order delivery reverts run-scoped facets to an older run | storage-engineer (design decision with rag-engineer; human if a run-ordering field is needed)**
   - Failure input:
     1. Run R1 enqueues unit U as message M1. The embed call fails transiently or M1 is delayed, so M1 returns to the queue.
     2. Run R2 enqueues the same U. The key is still Absent, and the work ID is run-scoped, so M2 is sent.
     3. The worker processes M2 first and writes the vector with R2 metadata.
     4. M1 is redelivered. `ledger.done(R1, ...)` is None and the state is Unchanged, so `refreshDetailed` puts R1 metadata back.
   - The same happens inside one batch, because rounds follow receive order, not run recency.
   - Impact: filters on `communityId` or `runId` for the current run R2 return stale or empty results. Text still resolves (R1's document exists and doc.runId equals R1) and no gate breaks. Storage's suggested mitigation, "enqueue only the current run", does not prevent this, because R1's message was already in flight.
   - Suggested fix: make the refresh monotonic, using a comparable run order (for example a run-start epoch in the metadata, or a current-run-per-index record in ArtifactRegistry). An older run's message would finish as superseded and be deleted without a put.
B. **minor | build.sbt:496-497 | the rag comment still says the AWS suites write "to the deployment's buckets and vector indexes" | the comment misdescribes the now run-scoped harness (documentation drift only) | build-engineer**
C. **minor (round-1 finding 4, carried) | modules/rag/src/test/scala/scholarchain/rag/scratch/ScratchSuite.scala | a 1-byte leftover file | dead file in the test tree | human architect deletes it (the guard blocks agents)**

ASSUMPTIONS:
- The test counts and throughput figures come from agent-report-09; I did not run anything to confirm them. The source tree is unchanged since that run (find -newer was empty).
- S3 Vectors returns stored metadata equal to the written wire form. If it does not, the result is now an extra refresh instead of a conflict. This cannot be verified offline.
- SQS standard queues give no ordering guarantee. Finding A relies on that.

RISKS:
- Assessment of the known open item (the S3 object-delete port):
  - rag's AwsIngestionSuite is the only consumer, and it lives in rag's test tree. The narrowest option is test-only: give rag/Test access to storage's test classes. That is a build change, `rag.dependsOn(storage % "compile->compile;test->test")`, owned by build-engineer. Storage's existing SdkScopedCleanup can then be reused, and no delete capability reaches the service image.
  - If the human puts it in storage main code instead, I recommend that storage itself refuse keys outside `semantic-context/it-*` (not only rag's ScopedCleanup), and that IAM restrict s3:DeleteObject to that prefix (Phase 12, infra-engineer).
  - Until then the suite refuses to start (fail-closed), which is acceptable.
- Concurrent scoped runs share the run-agnostic `it-*` indexes. Keys are content-addressed, so one run's cleanup can delete vectors another run also recorded. Operators should run one integration run at a time.
- Each run stores one text document per unit, so documents grow as units × runs, and every new run refreshes every unchanged vector once. Any lifecycle rule has to keep documents that evidence cites (disclosed by storage).
- Carried over: the model label contains the full model ID (ARN, account and Region exposure with inference profiles). The rag cost cap is checked before the run only.

MANUAL ACTION REQUIRED:
- Human: delete ScratchSuite.scala and its directory.
- Human: decide where the S3 object-delete capability goes (see RISKS).
- The bounded 10,000-vector AWS ingestion is still deferred to the cloud phases. It also needs the five `it-*` Terraform indexes, the worker's sqs:GetQueueAttributes permission, and a redrive maxReceiveCount equal to config (agent-report-08/09).

BLOCKED-ON OWNER: none (rag-engineer's BLOCKED-ON storage-engineer for the delete port is a known open item and was not counted as a defect)
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes the minor findings: A to storage-engineer (with rag-engineer for the design), B to build-engineer, C to the human. Then the human decides on the delete port and ratifies the phase. No critical or major finding is left.
