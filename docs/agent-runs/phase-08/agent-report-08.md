# Phase 08 agent report 08 (storage-engineer, repair 02 step 3: findings 5, 6, 7, 9, 10), verbatim

## Phase 08 repair 02, step 3 (storage-engineer): result

Findings 5, 6, 7, 10 (storage part) and 9 (storage part) are fixed, all in modules/storage/**. All 250 storage tests pass: Passed 250, 2 ignored (the opt-in AWS suites).

`sbt -batch check` ran once and **failed (exit 1)**. The failure is not the expected 56 rag test failures but one new rag test compile error, caused by my storage API change. Because root `Test/compile` aborts the alias, no tests ran in that check run. Fixing it is a one-line change in rag's test code (details below). Nothing was committed, nothing ran against AWS, and no sbt process is left running.

```text
STATUS: COMPLETE (storage work). sbt check is red only because of the one listed rag test compile error, which is rag-engineer's to fix next.
OWNER: storage-engineer
WORK ORDER: Phase 08 repair 02, step 3. Findings 5 (worker verifies the queue), 6 (stale run-scoped metadata on unchanged text), 7 (pointer dot and empty segments), 10 (storage part: deterministic concurrency tests), 9 (storage part: re-apply checkVisibilityTimeout). modules/storage/** only.

FILES CREATED: none

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/storage/src/):
main/scala/scholarchain/storage/
- StorageComponents.scala
- common/Rejected.scala (adds RejectCode.VectorMissing)
- dynamodb/EmbeddingLedger.scala
- embedding/EmbeddingEnqueuer.scala
- embedding/EmbeddingWork.scala
- embedding/EmbeddingWorker.scala
- embedding/SemanticRetrieval.scala
- loaders/VectorLoader.scala
- s3/RunArtifacts.scala
- s3/S3Layout.scala
- vectors/VectorWriter.scala
test/scala/scholarchain/storage/
- StorageComponentsSuite.scala
- embedding/EmbeddingFixtures.scala
- embedding/EmbeddingPipelineSuite.scala
- integration/VectorIngestionHarness.scala
- loaders/LoadersSuite.scala
- s3/S3Suite.scala
- vectors/VectorSuite.scala

COMMANDS RUN (one sbt JVM at a time):
- The PostToolUse format hook started an sbt server. I used it through `sbt --client` for:
  - storage/compile, storage/scalafmtAll, storage/Test/compile;
  - storage/test, twice: the first run had 1 failure (a test expectation I corrected, see Finding 6), the second passed;
  - four mutation runs (below);
  - rag/Test/compile;
  - services, adversarialTests, contractTests, integrationTests and endToEndTests Test/compile (all [success]).
- `sbt --client shutdown`, then pgrep showed no sbt JVM.
- `sbt -batch -Dsbt.color=false check` once. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/b019f08f-86f8-496e-84d0-7afb2cf23967/scratchpad/check-storage-r02.log
- Earlier, one shell edit command (a python heredoc) was blocked by guard-dangerous.sh's secret-file pattern. I did not retry it in any shell form and made those edits with the Edit and Write tools instead.

TEST RESULTS:
storage/test, final run:
`[info] Passed: Total 250, Failed 0, Errors 0, Passed 250, Ignored 2`
- Before this repair the total was 242. Per suite: EmbeddingPipelineSuite 20, StorageComponentsSuite 15, S3Suite 12, VectorSuite 20, LoadersSuite 15.

sbt -batch check, exact lines:
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [error] -- [E171] Type Error: /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/context/SemanticContextSuite.scala:174:40
  [error] 174 |      env.storage.semanticTexts.location(spec.indexName, u.chunkId).toOption.get.uri
  [error]     |missing argument for parameter chunkId of method location in class SemanticTextStore: (indexName: String, runId: String, chunkId: String): Either[...StorageError, ...S3Location]
  [error] one error found
  [error] (rag / Test / compileIncremental) Compilation failed
  exit=1
- Format checks and checkBuildPolicy passed. rag main compiles; this is the only compile error.
- The check stopped at Test/compile, so no tests ran in it and markTestRun did not run.
- The 56 known rag fixture failures (visibility timeout) will reappear once this compile error is fixed, until rag fixes rag-config-v1.yaml.

Mutation checks. Each mutation was reverted afterwards (confirmed by grep):
1. Removed the queue verification from EmbeddingWorker.run. The two verification tests failed: EmbeddingPipelineSuite "the worker verifies the queues…" and the StorageComponentsSuite queue-from-config test.
2. Made VectorWriter.sameIdentity always false (no refresh). 8 tests failed across VectorSuite, LoadersSuite and EmbeddingPipelineSuite.
3. Fixed pool of concurrency + 1 threads. Both concurrency tests failed: the distinct-thread count differs. The test is deterministic.
4. Made SemanticTextStore.safeSegment always true. The pointer-hardening test failed.

VALIDATION RESULTS: checkBuildPolicy OK. scalafmt check OK. storage, services and the tests/* projects compile.

IDEMPOTENCY AND BOUNDS EVIDENCE:
Finding 5 (verify on the worker path):
- EmbeddingWorker.run checks, in order, before creating the pool or receiving:
  1. the model version;
  2. the dimension;
  3. `retrier.run(EmbeddingQueueVerification.verify(queue, bounds))`.
- On mismatch it returns Left(Conflict) with 0 receives.
- Tests cover four mismatches: maxReceiveCount + 1, no redrive policy, redrive to another DLQ, and DLQ retention equal to the queue's. Each gives Conflict, receiveRequests 0, messages untouched, 0 embed calls, 0 vector writes.
- A transient GetQueueAttributes throttle is retried, then the run proceeds.
- In StorageComponentsSuite, queues with redrive 3 (config 11) give Conflict and 0 receives.

Finding 6 (design; invariants kept):
- Text documents are now run-scoped and immutable: `semantic-context/<index>/run=<runId>/<chunkId>.json`.
  - The vector key (chunk ID = text identity) is unchanged.
  - An unchanged text in a later run gets its own document with that run's facets and provenance. It never collides with the earlier run's object, so there is no EXISTING_CONFLICT.
  - The earlier document stays, so evidence citing it still resolves.
- VectorWriter decides per existing key:
  - identical metadata: Unchanged;
  - same text identity and model (entityId, documentType, summaryVersion, chunkOrdinal, textHash, modelVersion) with other metadata: MetadataRefreshed. The stored vector data is re-read with GetVectors returnData and put again with the new metadata. The first embedding is kept and nothing is re-embedded;
  - anything else: EXISTING_CONFLICT.
- A key never changes text, model or floats.
- The old runId-only "KeptExisting" rule is removed.
- New `VectorWriter.refreshDetailed(updates)` refreshes metadata without data. An absent key gives `KeyOutcome.Missing`, which is not a reject.
- Enqueuer, for check state Unchanged: stores the run's document, refreshes in place (no message, no embedding) and records RunLedger EMB#DONE METADATA_REFRESHED with receiveCount 0. EnqueueReport counts skippedUnchanged and metadataRefreshed separately. A vector that vanished in the meantime is enqueued.
- Worker: an Unchanged key is refreshed from the message's run document. Works of one batch that share a key (two runs) are processed in rounds in receive order, so they no longer collide as CONFLICTING_DUPLICATE.
- resolve and fetchText now also require doc.runId == the vector's runId. So hit metadata and document provenance always describe the same run, which rag's validateItem requires (provenance.runId == runId).
- Tests:
  - second run with identical text and a new communityId/runId: metadataRefreshed 4, enqueued 0, 0 embed calls, same floats;
  - comm-b/OtherRun filters return all 4 hits, resolving the OtherRun documents;
  - comm-a/GraphRun filter is empty; old documents still resolve;
  - ledger shows METADATA_REFRESHED 4; a rerun gives skippedUnchanged 4 with 0 writes;
  - changed text gets a new key and is embedded once;
  - another model gives a binding CONFLICT, and a direct refresh under it gives EXISTING_CONFLICT with metadata unchanged;
  - two runs in one batch: 3 embed calls, 3 written, 3 refreshed, later run's facets current;
  - direct path VectorLoader.refresh: 3 refreshed, rerun unchanged, missing vector gives VECTOR_MISSING, other model refused before any write.
- Behaviour change (one existing test expectation corrected): the last refresh wins. Re-enqueueing an older run after a newer one brings the facets back to the older run.

Finding 7 (pointer hardening):
- Every location and pointer must be in the text bucket, have first segment `semantic-context`, and have every segment non-empty, not all dots, and within `[A-Za-z0-9._=-]`.
- resolve then requires textRef to be exactly locate(index, runId, chunk), compared as a string as well.
- 18 tricks are refused as INVALID, even with the target object planted at the literal key: `..`, `.`, `...`, `//`, a leading `/`, a trailing `/`, %2e%2e, %2F, backslash, space, `?versionId`, `#`, fullwidth `=`, one-dot leader, upper-case zone, zone only.
- An injected locate that yields `..` is refused on write.

Finding 10:
- Both concurrency tests (StorageComponentsSuite, and the EmbeddingPipelineSuite worker-bounds test, which had the same issue) use EmbeddingFixtures.RendezvousEmbedder:
  - calls meet at a CyclicBarrier in generations of the bound;
  - failures 0 proves the bound was reached;
  - peak == bound and distinct pool threads == bound prove it was never exceeded;
  - there are no sleeps. The 30 s barrier wait only turns a hang into a failure.

Finding 9:
- EmbeddingQueueBounds.fromConfig(config) re-applies core's checkVisibilityTimeout, so StorageComponents.from and AwsStorage.messageQueue refuse a violation.
- Tests: 29 s is refused with the "29260 ms" detail and 30 s is accepted. Concurrency 2 needs 88 (45 is refused, 88 accepted). AwsStorage.messageQueue refuses it.
- No visibility heartbeat, because:
  - the rule bounds the dominant term (the retried embed chains of one batch);
  - redelivery after expiry is absorbed by EMB#DONE, the writer's existing-key check and stale-handle deletes, so correctness holds and only cost repeats;
  - ChangeMessageVisibility would need a new port method plus an IAM permission.

Refresh cost per 10k vectors (call counts; S3 Vectors GetVectors returnData pricing not verified): 100 GetVectors without data, 100 GetVectors with data, 20 PutVectors of 500, 10k S3 PUTs (run documents), 10k DynamoDB EMB#DONE puts, 0 Bedrock calls.

FINAL RAG-FACING SIGNATURES (package scholarchain.storage unless noted):
Unchanged:
- TextUnit.of / fromSummary / TextUnit fields
- TextEmbedder / EmbeddingInput / EmbedFailure
- StorageComponents.embeddingIndexState.check(spec: VectorIndexSpec, units: Vector[UnitKey]): Either[StorageError, Map[String, UnitState]]
- UnitKey(chunkId, textHash, modelVersion)
- UnitState: Absent | Unchanged | Conflict(detail). No new case. Unchanged now means "the key holds this text under this model: no embedding needed; run-scoped metadata may still differ and must be passed to storage".
- embeddingEnqueuer(queue: MessageQueue, rejects: RejectSink).enqueue(runId: String, modelVersion: String, units: Vector[TextUnit]): Either[StorageError, EnqueueReport]
- embeddingWorker(queue: MessageQueue, rejects: RejectSink).run(embedder: TextEmbedder): Either[StorageError, WorkerReport]. run now verifies the queues first and returns Left(Conflict) on mismatch.
- verifyEmbeddingQueue(queue): Either[StorageError, Unit]
- embeddingQueueBounds / embeddingWorkerBounds
- vectorLoader(rejects: RejectSink).load(runId: String, units: Vector[EmbeddedUnit]): Either[StorageError, VectorLoadReport]
- EmbeddedUnit(unit, embedding, modelVersion)
- semanticRetrieval.search(spec, embedding, topK, filters) / .fetchText(spec, key, metadata). fetchText now also requires doc.runId == metadata.runId.
- SemanticSearchResult / SemanticHit
- vectorCatalog
- aws.AwsStorage.messageQueue(config, credentials): Either[String, (MessageQueue, AwsClientSet)]
Changed or new:
- NEW `vectorLoader(rejects).refresh(runId: String, modelVersion: String, units: Vector[TextUnit]): Either[StorageError, VectorLoadReport]`. Call it for units whose check state is Unchanged. It writes no embedding. Per key: unchanged, metadataRefreshed, or rejected (VECTOR_MISSING / EXISTING_CONFLICT).
- `VectorLoadReport(perIndex: Map[String, VectorWriteReport], facetTruncations: Vector[FacetTruncation])`. `textsKeptExisting` is removed.
- `VectorWriteReport(written, unchanged, metadataRefreshed, duplicatesCollapsed, rejected, putRequests)`. `keptExisting` is replaced by `metadataRefreshed`.
- `EnqueueReport(enqueued, resent, alreadyEnqueued, skippedUnchanged, metadataRefreshed, duplicatesCollapsed, rejected, budgetRefused, sendRequests)`. `textsKeptExisting` is replaced by `metadataRefreshed` at position 5.
- `WorkerReport(received, receiveRequests, written, unchanged, metadataRefreshed, duplicates, retriedLater, deadLetteredMoved, deadLetteredRedrive, embedCalls, deleted, deleteFailures, facetTruncations, stoppedBy, elapsedMs)`. `keptExisting` is replaced by `metadataRefreshed`.
- vectors.KeyOutcome: Written | Unchanged | MetadataRefreshed | Missing | Rejected(code, detail). KeptExisting is removed.
- dynamodb.EmbeddingOutcome: WRITTEN | UNCHANGED | METADATA_REFRESHED. KEPT_EXISTING is removed.
- s3.SemanticTextStore:
  - constructor locate is now `(indexName, runId, chunkId) => Either[String, S3Location]`;
  - `location(indexName: String, runId: String, chunkId: String)`;
  - `locationOf(doc)`;
  - `resolve(textRef, chunkId, indexName, runId, textHash)`;
  - TextPutOutcome is Created | AlreadyPresent (KeptExisting removed);
  - `sameUnit` is removed.
- S3Layout.semanticText(indexName, runId, chunkId) gives `semantic-context/<index>/run=<runId>/<chunkId>.json`.
- RejectCode.VectorMissing = "VECTOR_MISSING".
Fake queues for rag tests: `InMemoryMessageQueue.createQueue(dlqUrl, vis, dlqRetention, maxBytes, None)` first, then `createQueue(queueUrl, vis, retention, maxBytes, Some(dlqUrl -> cfg.embeddingQueue.maxReceiveCount))`, where queueUrl and dlqUrl equal cfg.embeddingQueue.queueUrl and deadLetterQueueUrl and dlqRetention > retention. Rag's current EmbeddingPipelineSuite and ThroughputSuite setup (1209600 vs 345600, DlqUrl -> 11) already satisfies this, provided 11 is rag's configured maxReceiveCount.

ASSUMPTIONS:
- A refresh is triggered by any metadata difference, including runId and textRef, so every new run refreshes every unchanged vector once (cheap; no Bedrock).
- Storage has no notion of which run is newer: the last refresh wins.
- Direct-path Written keys are still not ledgered per key (unchanged from before); only refreshes are recorded there.

RISKS:
- Re-running an older run after a newer one reverts the facets. Orchestration should enqueue only the current run.
- Concurrent writers of one key from different runs: the last PutVectors wins (the residual race already disclosed).
- Each run stores its own copy of the text (units × runs objects). Any lifecycle rule must keep documents that evidence cites (human and infra decision).
- The equality of metadata S3 Vectors returns with the written form is still unverified offline. A mismatch now causes an extra refresh rather than a conflict.

MANUAL ACTION REQUIRED:
- Phase 12 (infra-engineer): the worker role needs sqs:GetQueueAttributes on the queue and the DLQ. The Terraform redrive maxReceiveCount must equal embeddingQueue.maxReceiveCount, and DLQ retention must be longer than the queue's, or the worker refuses to start.
- The bounded 10,000-vector AWS ingestion remains deferred, as before.

BLOCKED-ON OWNER: none for storage. rag-engineer next, by the planned routing.
BLOCKED-ON EVIDENCE: for rag-engineer:
1. Compile fix: modules/rag/src/test/scala/scholarchain/rag/context/SemanticContextSuite.scala:174 should become `location(spec.indexName, u.runId, u.chunkId)`.
2. Behaviour (needed for finding 6 on the direct path): in EmbeddingPipeline.runDirect, pass UnitState.Unchanged units to `storage.vectorLoader(rejects).refresh(runId, embedder.modelVersion, units)` instead of only counting them.
3. Rag's own fake queues already pass verification.
4. The 56 fixture failures still need visibilityTimeoutSeconds >= 147 in rag-config-v1.yaml.

NEXT GATE: rag-engineer repair (items above), then sbt check, code-review re-review of storage (VectorWriter, EmbeddingWorker, EmbeddingEnqueuer, VectorLoader, RunArtifacts), contract tests and bounded load test, human ratification.
```
