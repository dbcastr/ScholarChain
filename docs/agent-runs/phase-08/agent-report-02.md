# Phase 08 agent report 02 (storage-engineer, step 2: embedding queue and S3 Vectors ingestion), verbatim

I'm returning BLOCKED-ON domain-engineer. The storage work for step 2 is written and its tests pass, but two things are open: the queue and worker settings have no `core` configuration section yet, and the definition-of-done run of `sbt -batch check` did not finish. It was killed partway through because the machine ran low on memory. Following the notice, I did not restart it. Nothing was committed and nothing was run against AWS.

```text
STATUS: BLOCKED-ON
OWNER: storage-engineer
WORK ORDER: Phase 08 step 2 (docs/agent-runs/phase-08/prompt.md): bounded SQS embedding queue, S3 Vectors write batches, authoritative text in ordinary S3 with a pointer read path, compact metadata, skip-unchanged check, key/text binding, RunLedger failure and retry records, worker loop with an injected embedder, opt-in 10,000-vector AWS ingestion harness (not run).

FILES CREATED (all under /home/daniel/Projects/ScholarChain/modules/storage/):
- src/main/scala/scholarchain/storage/queue/MessageQueue.scala (port, shared request checks, InMemoryMessageQueue fake)
- src/main/scala/scholarchain/storage/aws/SqsMessageQueue.scala (SQS adapter, AWS SDK v2 sync client)
- src/main/scala/scholarchain/storage/embedding/TextUnit.scala
- src/main/scala/scholarchain/storage/embedding/EmbeddingWork.scala (EmbeddingWorkId, EmbeddingWorkMessage, EmbeddingQueueBounds, EmbeddingWorkerBounds, EmbeddingQueueVerification)
- src/main/scala/scholarchain/storage/embedding/IndexState.scala (ModelVersions, VectorIndexBinder, EmbeddingIndexState, UnitKey, UnitState)
- src/main/scala/scholarchain/storage/embedding/EmbeddingEnqueuer.scala
- src/main/scala/scholarchain/storage/embedding/EmbeddingWorker.scala (TextEmbedder port, EmbeddingInput, EmbedFailure, WorkerReport)
- src/main/scala/scholarchain/storage/embedding/SemanticRetrieval.scala
- src/main/scala/scholarchain/storage/dynamodb/EmbeddingLedger.scala
- src/test/scala/scholarchain/storage/queue/MessageQueueSuite.scala
- src/test/scala/scholarchain/storage/embedding/{EmbeddingFixtures,EmbeddingPipelineSuite,EmbeddingWorkSuite}.scala
- src/test/scala/scholarchain/storage/dynamodb/EmbeddingLedgerSuite.scala
- src/test/scala/scholarchain/storage/aws/SqsAdapterSuite.scala
- src/test/scala/scholarchain/storage/integration/{VectorIngestionHarness,AwsVectorIngestionSuite,OfflineIngestionSuite}.scala
- src/test/resources/scholarchain/storage/integration/vector-ingestion-harness.properties (enabled=false)

FILES MODIFIED (modules/storage/):
- main: StorageComponents.scala; aws/{AwsClients,AwsErrors,AwsStorage,AwsVectorStore}.scala; common/Rejected.scala; dynamodb/TableDesigns.scala; limits/ServiceLimits.scala; loaders/VectorLoader.scala; s3/{ObjectStore,RunArtifacts}.scala; vectors/{VectorModel,VectorStore,VectorWriter}.scala
- test: StorageComponentsSuite, aws/AwsAdaptersSuite, dynamodb/DynamoSuite, integration/{IntegrationGateSuite,IntegrationProfile}, loaders/LoadersSuite, s3/S3Suite, vectors/VectorSuite
- No file outside modules/storage/** was touched. Nothing under modules/rag/** or prompts/**.

COMMANDS RUN (one sbt process at a time):
- curl (read-only) of the AWS documentation and pricing pages listed under service limits below, read 2026-11-02
- sbt -batch storage/compile: success
- sbt -batch storage/Test/compile: failed once (an E175 discarded-value error in EmbeddingLedgerSuite), fixed, then success
- sbt -batch storage/test (twice): last run "Passed: Total 237, Failed 0, Errors 0, Passed 237, Ignored 2"
- sbt -batch storage/scalafmtAll storage/scalafmtCheckAll: "Reformatted 3 Scala sources", both tasks [success]
- sbt -batch check (background): KILLED by Claude Code because the system ran low on memory. It was stopped, not failed. Not restarted, as instructed.
- One inline shell edit was blocked by guard-dangerous.sh: the literal ".key" in the script text matched the private-key pattern. I did not retry it in the shell and made the same edits with the Edit and Write tools.

TEST RESULTS:
- sbt -batch check did NOT complete. Observed lines from its log before the kill:
    [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
    [info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration env)
    [info] Passed: Total 221, Failed 0, Errors 0, Passed 221
    [info] Passed: Total 221, Failed 0, Errors 0, Passed 221
    [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
    [info] Passed: Total 237, Failed 0, Errors 0, Passed 237, Ignored 2   (storage)
  - It was killed while the hadoop tests were running.
  - markTestRun never ran, so .claude/.last-test-run is stale.
  - The definition of done is NOT met until the human or orchestrator reruns `sbt -batch check` with enough free memory.
- New storage suites (all passing):
  - EmbeddingPipelineSuite: 16
  - VectorSuite: 19 (2 new)
  - MessageQueueSuite: 9
  - EmbeddingWorkSuite: 5
  - SqsAdapterSuite: 5
  - EmbeddingLedgerSuite: 4
  - OfflineIngestionSuite: 3
  - StorageComponentsSuite: +1 test
  - LoadersSuite: +1 test
  - S3Suite: +1 test
- The 2 ignored tests are the AWS-tagged suites (AwsStorageIntegrationSuite and the new AwsVectorIngestionSuite). They are skipped unless explicitly enabled.

VALIDATION RESULTS:
- checkBuildPolicy: OK (observed inside the killed check).
- scalafmtCheckAll for storage: success.
- No build change was needed. The harness reads a test-resource properties file, not new SCHOLARCHAIN_STORAGE_IT* variables, so the storageIntegration env drift check still passes.

QUEUE DESIGN AND MESSAGE SCHEMA:
- SQS standard queue plus a dead-letter queue. Both are Terraform resources; storage never creates queues.
- Enqueuer, per run and per model version:
  1. Validate each TextUnit.
  2. Collapse identical duplicates; reject conflicting ones.
  3. Bind each index used to the model (VectorIndexBinder).
  4. Skip-unchanged check.
  5. Store the text in S3 (put-if-absent).
  6. Write the RunLedger claim, then send a batch of up to 10 messages, then write the sent record.
  - A rerun resends work that was claimed but never sent.
- Backlog bound:
  - A call with more than maxEnqueuePerRun units is refused whole.
  - Every new claim first reserves a slot in the run's RunLedger budget item (versioned, shared by all enqueuers of that run).
  - Units that find the budget used up are rejected with BUDGET_EXHAUSTED and never sent.
- Message `embedding-work-v1`:
  - Compact JSON, fixed key order: schemaVersion, workId, runId, indexName, documentType, chunkId, textRef (s3:// pointer), textHash, modelVersion.
  - Self-imposed limit of 2,048 bytes; a real message is under 1 KiB. No text, no embeddings.
  - Decoding is strict: exactly these keys, all strings, all fields valid.
- workId = "ewk-" + core Hashing.digest("scholarchain:storage:embedding-work:v1", [runId, indexName, chunkId, textHash, modelVersion]). This makes enqueue idempotent per (run, unit, text hash, model version).
- Fake semantics, as the real service behaves:
  - 1 MiB message and batch limits; batches of 1 to 10 with distinct entry IDs of [A-Za-z0-9_-]{1,80}; only SQS-permitted characters.
  - Visibility timeout; receive count; a new receipt handle on every receive.
  - Redrive to the DLQ when a receive would exceed maxReceiveCount; the original send time is kept.
  - A stale receipt handle "succeeds and deletes nothing"; retention; the 120,000 in-flight limit.
  - Injectable duplicate deliveries and lost deletes (at-least-once), and injectable failures.

WORKER:
- Loop: receive, then for each message:
  1. Done check against RunLedger (EMB#DONE).
  2. Resolve the text through the pointer (confined to the text bucket, the semantic-context zone, and that chunk's object; chunk, index and hash must match).
  3. Skip-unchanged check.
  4. Bind the index to the model.
  5. Embed in parallel, at most `concurrency` calls at once.
  6. writeDetailed, record EMB#DONE, then batch-delete with the latest receipt handle.
- Permanent failures are sent to the DLQ at once, recorded as EMB#DLQ MOVED, then deleted. They are:
  - malformed body, model mismatch, misrouted document type;
  - text missing or mismatched;
  - key held under another model; embedder refusal;
  - wrong dimension or non-finite values; a permanent writer rejection.
- Transient failures write an EMB#ATTEMPT record and the message is left for redelivery. On the last allowed receive the worker also writes EMB#DLQ REDRIVE; SQS moves the message on the next receive.
- Bounds:
  - maxMessages, maxDurationMs (checked before every receive), concurrency, receiveBatchSize.
  - The embedder's dimension must equal every index's dimension, checked before the first receive.
  - Duplicate copies within one batch are processed once; the extra copies are deleted only after that work finishes.

KEY DESIGN AND KEY/TEXT BINDING RULE:
- Vector key = core ChunkId.of(entityId, summaryVersion, documentType, chunkOrdinal, textHash).
- VectorWriter.precheck recomputes the key from the vector's own metadata. A mismatch is rejected as KEY_TEXT_MISMATCH, so one key can never name two texts.
- PutVectors overwrites an existing key (documented). So:
  - Before every batch, the writer reads stored metadata only (GetVectors without vector data).
  - A different model or text hash under an existing key is rejected as EXISTING_CONFLICT and never overwritten.
  - A difference only in runId is kept as is (keptExisting).
- VectorIndexBinder writes an immutable ArtifactRegistry record `vector-index-binding/<index>` with version = the vector bucket name. It fixes the model, dimension, metric and non-filterable keys of the index. A second model gets CONFLICT before any vector is written; that closes the race between two writers.
- Proven against the fakes:
  - VectorSuite: the binding test and the per-key outcome test.
  - LoadersSuite: a load under another model is refused.
  - EmbeddingPipelineSuite: an index bound to one model refuses another; the skip check reports Conflict.

VECTOR METADATA SCHEMA AND BYTE BUDGET:
- Filterable keys: entityId, documentType, sourceDatasets, modelVersion, runId, windowStartYear/EndYear (when there is a window), researcherIds, topicIds, institutionIds, communityId. Lists hold at most 8 items; strings at most 256 characters.
- Non-filterable keys (fixed at index creation): chunkOrdinal, metricVersion, summaryVersion, textHash, textRef.
  - chunkOrdinal is new in this phase, so Terraform must create the indexes with all five keys.
- Measured realistic worst case (8 researcher, 8 topic and 8 institution IDs, a 94-character community ID, window, ordinal):
  - filterable 1,462 bytes (limit 2,000 used, the conservative reading of "2 KB");
  - total 1,806 bytes (limit 40,000, from "40 KB");
  - 16 keys (limit 50).
  - Sizes are measured as compact JSON, an approximation; the exact service accounting is not documented.
- SemanticTextDocument is now `semantic-text-v2`: a TextUnit plus indexName, unknown keys refused. No v1 objects exist in AWS.

SKIP-UNCHANGED:
- EmbeddingIndexState.check(spec, Vector[UnitKey]) reads metadata only, at most 100 keys per call, retried.
- Returns Absent (embed), Unchanged (same text hash and model: skip), or Conflict (another model or hash: never re-embed).
- Changed text gets a new key, so it is Absent.
- Used by the enqueuer and the worker, and public for rag.

RUNLEDGER RECORDS (partition runId; RL6 to RL8 added to TableDesigns):
- EMB#CLAIM#<workId>, EMB#SENT#<workId>, EMB#DONE#<workId> (first outcome kept), EMB#DLQ#<workId or body-<sha256>>, EMB#ATTEMPT#<workId>#<receiveCount:4>#<delivery hash 16>.
  - All are immutable puts that compare content hashes.
- EMB#BUDGET is the only new mutable item: versioned, with a writer token so a lost response is not counted twice.
- Per-unit retry history: attempts(runId, workId, limit). Per-run summary: summary(runId, maxItems), bounded, reports truncation.

BATCH SIZES AND RETRY POLICY:
- PutVectors uses s3Vectors.putBatchSize (at most 500) and a self-imposed 4 MiB payload budget (documented limit is 20 MiB).
- GetVectors uses 100 keys per call. SQS send, receive and delete use up to 10.
- Retries use storageRuntime.retry (capped exponential backoff with full jitter). SDK retries are off on every client, including SQS.
- Per-entry SQS failures: SenderFault=true maps to INVALID_REQUEST; otherwise TRANSIENT, which is retried.
- AwsErrors.sqs:
  - RequestThrottled and KmsThrottled are THROTTLED; QueueDoesNotExist is NOT_FOUND.
  - OverLimit and BatchRequestTooLong are LIMIT_EXCEEDED; malformed batch, contents or receipt handle is INVALID_REQUEST.
- Long polling: the receive wait must stay below the HTTP socket timeout and the attempt timeout (SqsMessageQueue.checkTimeouts).

SERVICE LIMITS (read 2026-11-02; marked verified=true in ServiceLimits):
- https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-limitations.html
  - dimension 1..4096; total metadata 40 KB; filterable 2 KB; 50 keys per vector; 10 non-filterable keys per index;
  - PutVectors 500, DeleteVectors 500, GetVectors 100 per call;
  - topK up to 10,000 but 100 results per page, so the code bounds topK at 100;
  - 20 MiB request payload; 1,000 write requests/s and 2,500 vectors/s per index.
- https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-metadata-filtering.html
  - $eq on an array matches any element. Vector buckets created on or after 2026-09-30 create ENHANCED (pre-filter) indexes.
- https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-indexes.html: naming 3..63 characters; non-filterable key names 1..63; settings immutable after creation.
- https://docs.aws.amazon.com/AmazonS3/latest/API/API_S3VectorBuckets_PutInputVector.html: key length 1..1024.
- https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-index-create.html: PutVectors on an existing key overwrites it completely.
- https://docs.aws.amazon.com/AmazonS3/latest/API/API_S3VectorBuckets_QueryVectors.html: returnMetadata requires the s3vectors:GetVectors permission.
- SQS pages:
  - quotas-messages.html, quotas-queues.html: 1 MiB message; 10 per batch; entry ID 80 characters; retention 60 s..14 days; visibility 0..12 h; wait 0..20 s; about 120,000 in flight.
  - API_SendMessageBatch.html: 1 MiB per batch. API_ReceiveMessage.html: up to 10 messages.
  - API_DeleteMessage.html: stale handle succeeds without deleting. API_SetQueueAttributes.html.
  - sqs-dead-letter-queues.html: the DLQ keeps the original timestamp, so DLQ retention must exceed the source queue's. standard-queues-at-least-once-delivery.html.
- Unverified: the maxReceiveCount range 1..1000 (the page gives only the default, 10). The Phase 7 DynamoDB, S3 and Neptune limits remain verified=false.

OFFLINE THROUGHPUT (in-memory fakes; not AWS numbers):
- Harness, 10,000 vectors (dim 16, batches of 500):
  - From storage/test: written 10000, rejected 0, 20 PutVectors, about 7,100 to 7,500 vectors/s.
  - From the killed check run: 2,951 vectors/s; query p50 36.8 ms, p95 66.1 ms.
  - Rerunning the first batch gave 500 unchanged; 50 of 50 query results resolved to their text through the pointer.
  - Cleanup removed exactly 10,000 objects and 10,000 vectors, and refused out-of-scope deletes.
- Queued path, 2,000 units, worker concurrency 4:
  - Enqueue: 200 send requests, about 2,900 to 7,900 units/s.
  - Worker: 201 receive requests, 2,000 written and deleted, about 1,750 to 3,450 vectors/s.

DUPLICATES AND REJECTED-RECORD EVIDENCE (from fake-backed tests):
- At-least-once (EmbeddingPipelineSuite):
  - Setup: an enqueuer resend, a concurrent consumer's duplicate delivery, and one lost delete.
  - First worker run: received 5, written 4, embed calls 4, duplicates 1, deleted 5.
  - The concurrent consumer's stale-handle delete succeeds and deletes nothing.
  - After the visibility timeout, the surviving copy is absorbed: received 1, duplicate 1, embed calls 0.
  - Total vector writes stayed at 4.
- Poison: 5 messages moved to the DLQ with codes MALFORMED_MESSAGE, TEXT_MISMATCH, CONTRACT_VIOLATION and MODEL_MISMATCH; the 4 with a readable run ID are in the ledger as MOVED.
- Transient: 3 retries recorded as (1,2,3, TRANSIENT_FAILURE, retryable), plus 1 REDRIVE; the fake then moved the message to the DLQ with receiveCount 3.
- Rejected at enqueue: MISSING_PROVENANCE, RUN_MISMATCH, CONTRACT_VIOLATION (twice), CONFLICTING_DUPLICATE (twice). No S3 write happened.

PORTS RAG-ENGINEER SHOULD USE:
- Build units:
  - TextUnit.of(entityId: String, documentType: String, summaryVersion: String, metricVersion: String, chunkOrdinal: Option[Int], text: String, evidenceRefs: Vector[String], window: Option[TimeWindow], communityId: Option[String], provenance: Provenance): Either[Vector[String], TextUnit]
  - TextUnit.fromSummary(s: SemanticSummary, communityId: Option[String]): TextUnit
  - Document types: researcher-profile, community-summary, work-summary, paper-abstract, collaboration-path, topic-summary, institution-summary.
- Skip check: EmbeddingIndexState.check(spec: VectorIndexSpec, units: Vector[UnitKey]): Either[StorageError, Map[String, UnitState]], with UnitKey(chunkId, textHash, modelVersion). Available as StorageComponents.embeddingIndexState.
- Embedder port: trait TextEmbedder { def modelVersion: String; def dimension: Int; def embed(input: EmbeddingInput): Either[EmbedFailure, Vector[Float]] }
  - EmbeddingInput(chunkId, indexName, documentType, text, textHash); EmbedFailure.Transient(message) or EmbedFailure.Permanent(message).
  - TextEmbedder.of(version, dims)(f). embed must be thread-safe.
- Queued path:
  - StorageComponents.embeddingEnqueuer(queue: MessageQueue, bounds: EmbeddingQueueBounds, rejects: RejectSink).enqueue(runId: String, modelVersion: String, units: Vector[TextUnit]): Either[StorageError, EnqueueReport]
  - StorageComponents.embeddingWorker(queue, bounds, workerBounds: EmbeddingWorkerBounds, rejects).run(embedder: TextEmbedder): Either[StorageError, WorkerReport]
  - AwsStorage.messageQueue(config, credentials, receiveWaitTimeSeconds): Either[String, (MessageQueue, AwsClientSet)]
- Direct path: StorageComponents.vectorLoader(rejects).load(runId: String, units: Vector[EmbeddedUnit]), with EmbeddedUnit(unit: TextUnit, embedding: Vector[Float], modelVersion: String).
- Read path: StorageComponents.semanticRetrieval.search(spec, embedding, topK, filters): Either[StorageError, SemanticSearchResult]
  - The result has hits (key, distance, metadata, document), malformed, and unresolved.
  - fetchText(spec, key, metadata) resolves a single result.
- Model-version labels must match [A-Za-z0-9][A-Za-z0-9._:/-]{0,199}.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- Enqueue rerun: alreadyEnqueued=5, sendRequests=0.
- After the worker ran: skippedUnchanged=5, and 5 more for the same texts in a later run, with 0 embed calls.
- Harness rerun: 500 unchanged.
- Budget: a call of 6 with cap 5 was refused whole; then 4 accepted, 3 refused, 1 accepted; ledger budget (5,5).
- Worker bounds: stopped at max-messages (7), at max-duration (2.5 s), and peak concurrency stayed at or below 3.
- Lost-race and lost-response budget writes resolve correctly (EmbeddingLedgerSuite).

ASSUMPTIONS:
- The embedding message type stays in storage (only storage and rag use it), so no core record is needed.
- I extended VectorIndexCatalog with paper-abstract and institution-summary for rag's units; rag may need others.
- Storage needs no Spark or dataset export changes. Abstract text and institution data are inputs to rag's renderings.
- The integration index's dimension stays 4.

RISKS:
- `sbt -batch check` is incomplete (killed for low memory), so the Stop hook marker is stale.
- Community IDs are scoped to a run. Identical text under a new community ID is an EXISTING_CONFLICT for the S3 object and the vector, by design (never overwritten).
- Two concurrent writers of the same key, text and model can both PutVectors; the later one's runId wins. The key and the model binding stay correct.
- GetVectors after every batch costs one read request per 100 keys.

MANUAL ACTION REQUIRED:
1. Rerun `sbt -batch check` from /home/daniel/Projects/ScholarChain when enough memory is free, and paste its final output into the evidence. The run in this session was killed by the system's low-memory reaper (not a test failure); storage alone passed 237/237.
2. The bounded AWS ingestion of 10,000 vectors is deferred to the cloud phases (12 and 14).
   - Prerequisites: Terraform targets exist; SCHOLARCHAIN_STORAGE_IT=1 plus the profile, Region, bucket, vector bucket and it-* index variables; enabled=true set locally in vector-ingestion-harness.properties. Then run `sbt storageIntegration`.
   - Embeddings are synthetic; there are no Bedrock calls.
   - Object counts: 10,000 S3 objects, 10,000 vectors, 20 PutVectors, about 105 GetVectors, 50 QueryVectors, 50 S3 GETs, 10 DeleteObjects, 100 DeleteVectors.
   - Cost formula (us-east-1, from the pricing page read 2026-11-02), with S = 4·d + key bytes + metadata bytes per vector:
       N·S/2^30·$0.20                 (S3 Vectors PUT; minimum 128 KB per request)
     + N·S/2^30·$0.06·hours/730       (S3 Vectors storage)
     + Q·$2.50e-6 + Q·N·(4d + key + filterable)/2^40·$0.004   (queries)
     + (requests for GetVectors and DeleteVectors)·P_other/1000   (P_other: per-1,000 price not rendered on the page, unverified)
     + N·$0.005/1000                  (S3 PUTs of text objects; price unverified)
   - At N=10,000, d=4 the S3 Vectors PUT is about $0.002 (d=1024: about $0.011), and the whole run is under $0.10 by this formula.
   - The queued path adds about 0.3 SQS requests per unit (inside the 1M-requests/month free tier; otherwise about $0.40 per million, unverified) and about 6 DynamoDB requests per unit.
   - Bedrock embedding cost is rag-engineer's to report.
3. IAM requirements for infra-engineer (Phase 12):
   - Queues: standard queue plus DLQ; redrive policy {DLQ ARN, maxReceiveCount = config}; DLQ retention longer than the source queue's; SSE.
   - Enqueuer role:
     - sqs:SendMessage on the queue; sqs:GetQueueAttributes on the queue and the DLQ;
     - s3:PutObject and s3:GetObject on rag-bucket/semantic-context/*;
     - s3vectors:GetVectors and s3vectors:GetIndex on the five indexes;
     - dynamodb:GetItem, PutItem and Query on RunLedger; dynamodb:GetItem and PutItem on ArtifactRegistry.
   - Worker role:
     - sqs:ReceiveMessage, DeleteMessage and GetQueueAttributes on the queue; sqs:SendMessage on the DLQ;
     - s3:GetObject on semantic-context/*;
     - s3vectors:GetIndex, GetVectors and PutVectors on the indexes;
     - the same DynamoDB actions as the enqueuer; bedrock:InvokeModel (rag); KMS permissions if CMKs are used.
     - No delete actions.
   - Runtime query role: s3vectors:QueryVectors and s3vectors:GetVectors (needed for returnMetadata); s3:GetObject on semantic-context/*.
   - Integration principal: also s3:DeleteObject on the it-scoped prefix and s3vectors:DeleteVectors on the it-* index.
   - Indexes: the five indexes with dimension and metric from config and non-filterable keys [chunkOrdinal, metricVersion, summaryVersion, textHash, textRef]; plus an it-* index (dimension 4, cosine, same keys).
   - (Batch SQS actions authorize via sqs:SendMessage and sqs:DeleteMessage: known to the author, not re-read this session.)

BLOCKED-ON OWNER: domain-engineer
BLOCKED-ON EVIDENCE:
- Add to modules/core a configuration section, read without defaults, with records EmbeddingQueueConfig and EmbeddingWorkerConfig on ScholarChainConfig:
  - embeddingQueue.queueUrl: envString; must match https://sqs.<region>.amazonaws.com/<12 digits>/<[A-Za-z0-9_-]{1,80}>
  - embeddingQueue.deadLetterQueueUrl: same grammar; must differ from queueUrl
  - embeddingQueue.maxReceiveCount: Int 1..1000
  - embeddingQueue.visibilityTimeoutSeconds: Int 1..43200
  - embeddingQueue.receiveWaitTimeSeconds: Int 0..20
  - embeddingQueue.receiveBatchSize: Int 1..10
  - embeddingQueue.maxEnqueuePerRun: Int 1..1000000
  - embeddingWorker.maxMessages: Int 1..1000000
  - embeddingWorker.maxDurationMs: Long 1..86400000
  - embeddingWorker.concurrency: Int 1..64
- Cross-field rule: receiveWaitTimeSeconds·1000 must be less than storageRuntime.http.socketTimeoutMs and apiCallAttemptTimeoutMs.
- Reason: these are environment values. Until the section exists, storage takes them as explicit, validated parameters (EmbeddingQueueBounds.of, EmbeddingWorkerBounds.of; validation only, not a config reader). After the core change, storage adds fromConfig and wires them in StorageComponents.
- No build-engineer, spark-engineer or dataset-engineer dependency.

NEXT GATE: contract tests and bounded load test (rerun of sbt check; AWS harness deferred), code review
```
