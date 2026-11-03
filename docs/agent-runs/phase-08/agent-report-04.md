# Phase 08 agent report 04 (storage-engineer, step 2 rerun: wire core embedding config), verbatim

## Phase 08 step 2 rerun (storage-engineer)

The `sbt check` failure is fixed and the queue and worker bounds now come only from configuration. The single final `sbt -batch check` passed (exit 0, markTestRun ran). No sbt process was left running. Nothing outside modules/storage/** changed, nothing was created under modules/rag/** or prompts/**, and nothing was committed or run against AWS.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 08 step 2 rerun. (1) Add the embeddingQueue and embeddingWorker sections to the storage config fixture, plus the two dummy queue-URL env values. (2) Build EmbeddingQueueBounds and EmbeddingWorkerBounds from the core config records, wire them in StorageComponents and AwsStorage.messageQueue, and add tests for key-to-bound wiring and for refusal of invalid config. (3) Change only modules/storage/**. (4) Run sbt -batch check once.

FILES CREATED: none

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/storage/):
Main code:
- src/main/scala/scholarchain/storage/embedding/EmbeddingWork.scala
  - The public `.of` raw-value constructors are removed.
  - Added EmbeddingQueueBounds.fromConfig(config: ScholarChainConfig).
  - Added EmbeddingQueueBounds.fromConfig(queue: EmbeddingQueueConfig, http: StorageHttpConfig).
  - Added EmbeddingWorkerBounds.fromConfig(worker: EmbeddingWorkerConfig).
  - Validation is kept, but now only inside fromConfig, because it still earns its place: core config records are plain case classes that can be built or copy()'d without the reader. fromConfig re-checks every key against the ServiceLimits caps and applies core's EmbeddingQueueConfig.checkLongPoll. It collects all errors, names the config key in each, and never echoes a queue URL.
- src/main/scala/scholarchain/storage/StorageComponents.scala
  - StorageComponents.from builds both bounds from config and returns Left on invalid config.
  - New vals: embeddingQueueBounds, embeddingWorkerBounds.
  - New method: verifyEmbeddingQueue(queue).
  - embeddingEnqueuer and embeddingWorker no longer take bounds parameters (signatures below).
- src/main/scala/scholarchain/storage/aws/AwsStorage.scala
  - messageQueue(config, credentials) no longer takes receiveWaitTimeSeconds.
  - It validates config.embeddingQueue through EmbeddingQueueBounds.fromConfig, then runs SqsMessageQueue.checkTimeouts with the configured wait.
- src/main/scala/scholarchain/storage/queue/MessageQueue.scala
  - The queue URL grammar now matches core's EmbeddingQueueConfig.QueueUrlPattern: region `[a-z]{2,}(-[a-z]+)*-[0-9]{1,2}`, with ARN capture groups kept.
  - Before this, storage refused URLs core accepts, such as `test-region-1` or a two-digit region number.
Tests:
- src/test/resources/scholarchain/storage/storage-config-v1.yaml
  - embeddingQueue: queueUrl/deadLetterQueueUrl placeholders, maxReceiveCount 11, visibilityTimeoutSeconds 45, receiveWaitTimeSeconds 1, receiveBatchSize 5, maxEnqueuePerRun 33.
  - embeddingWorker: maxMessages 31, maxDurationMs 123000, concurrency 13.
  - Long poll: 1000 ms is below socketTimeoutMs 5300 and apiCallAttemptTimeoutMs 4900. All values are distinct from each other and from the fixture's other numbers.
- src/test/scala/scholarchain/storage/StorageComponentsSuite.scala
  - Env values SCHOLARCHAIN_EMBEDDING_QUEUE_URL = https://sqs.us-east-1.amazonaws.com/123456789012/embedding-work-test and SCHOLARCHAIN_EMBEDDING_DLQ_URL = .../123456789012/embedding-dlq-test. 123456789012 is the AWS documentation dummy account.
  - The old embedding wiring test is replaced by 5 tests (described under TEST RESULTS), with a RecordingQueue decorator over InMemoryMessageQueue.
- src/test/scala/scholarchain/storage/embedding/EmbeddingWorkSuite.scala: the bounds test is rewritten against fromConfig (edges accepted, just-outside values refused with the key named, long-poll rule, errors accumulated).
- src/test/scala/scholarchain/storage/embedding/EmbeddingFixtures.scala: builds bounds through fromConfig (Http, queueConfig, queueBounds helpers).
- src/test/scala/scholarchain/storage/embedding/EmbeddingPipelineSuite.scala: the wrongMax bounds now come from fromConfig.
- src/test/scala/scholarchain/storage/queue/MessageQueueSuite.scala: new test that storage and core agree on 12 URLs (4 accepted, 8 rejected, including .fifo, .com.cn, an 11-digit account, a 3-digit region and an 81-character name), plus a us-gov ARN case.

COMMANDS RUN (one sbt process at a time; no sbt server was running before or after, checked with pgrep):
- sbt -batch storage/scalafmtAll storage/Test/compile: [success], "Reformatted 2 Scala sources"
- sbt -batch storage/test: "Passed: Total 242, Failed 0, Errors 0, Passed 242, Ignored 2"
- sbt -batch check, run once in the background. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/b019f08f-86f8-496e-84d0-7afb2cf23967/scratchpad/check-storage-rerun.log. Exit 0.
- One read-only shell command (an `ls` of the test marker) was blocked by guard-dangerous.sh. I did not retry it; the markTestRun line in the log is the evidence.

TEST RESULTS (exact lines from the final sbt -batch check log, colour codes stripped):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration env)
[info] Passed: Total 243, Failed 0, Errors 0, Passed 243
[info] Passed: Total 243, Failed 0, Errors 0, Passed 243
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 242, Failed 0, Errors 0, Passed 242, Ignored 2
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 380 s (0:06:20.0), completed Nov 2, 2026, 9:43:45 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 2, 2026, 9:43:45 PM
exit=0
- The storage line is 242 passed with 2 ignored. The ignored ones are the AWS-tagged suites, skipped unless explicitly enabled.
- StorageComponentsSuite: 14 tests, previously failing with initializationError, now 0 failed.
- New or rewritten wiring tests, with the distinct fixture values each one checks:
  1. "each embeddingQueue and embeddingWorker key reaches its own bound": the queue bounds equal (queueUrl, dlqUrl, 11, 45, 1, 5, 33) and the worker bounds equal (31, 123000, 13).
  2. Queue behaviour:
     - verifyEmbeddingQueue passes only for a redrive policy of (configured DLQ, 11) and gives Conflict for (DLQ, 3).
     - Enqueuing 34 units gives LimitExceeded with 0 sends; 33 units are accepted.
     - Every send goes to the configured queueUrl.
     - The worker stops at "max-messages" after 31 messages and 7 receives.
     - Recorded receive arguments are exactly 6 × (queueUrl, 5, 1, 45) followed by (queueUrl, 1, 1, 45). This proves batch size, wait, visibility and maxMessages.
     - Also checked: text resolves through the pointer, the ledger shows 31 done, and the model binding was recorded.
  3. maxDurationMs: each receive advances the fake clock 41 s, so the worker stops after exactly 3 receives with stoppedBy "max-duration". The limit is 123000 ms, so 124000 would allow a 4th receive.
  4. concurrency: with config concurrency 2, peak parallel embed calls are 2. With the fixture's 13 (above receiveBatchSize 5), the peak is 5.
  5. Invalid config is refused, naming the key: StorageComponents.system returns Left for each of 10 bad values (bad URL, DLQ equal to queue, each range, and wait 5 s, which violates the long-poll rule against attempt timeout 4900). AwsStorage.messageQueue builds 1 client offline from the valid config and refuses the long-poll violation.

VALIDATION RESULTS: checkBuildPolicy OK, and scalafmt check, compile and all tests pass inside sbt check (above). No build change.

IDEMPOTENCY AND BOUNDS EVIDENCE: The idempotency mechanisms are unchanged from agent-report-02 (enqueue rerun, skip-unchanged, budget, key/text binding), and their suites still pass. In this change the bounds are proven to come from configuration only, with each key observed at its point of use (tests 1 to 5 above).

FINAL RAG-FACING PORT SIGNATURES (package scholarchain.storage unless noted):
Building text units (embedding.TextUnit):
- TextUnit.of(entityId: String, documentType: String, summaryVersion: String, metricVersion: String, chunkOrdinal: Option[Int], text: String, evidenceRefs: Vector[String], window: Option[TimeWindow], communityId: Option[String], provenance: Provenance): Either[Vector[String], TextUnit]
- TextUnit.fromSummary(s: SemanticSummary, communityId: Option[String]): TextUnit
- final case class TextUnit(chunkId, entityId, documentType, text, textHash, summaryVersion, metricVersion, chunkOrdinal: Option[Int], evidenceRefs: Vector[String], window: Option[TimeWindow], communityId: Option[String], runId: String, provenance: Provenance)
- Document types: researcher-profile, community-summary, work-summary, paper-abstract, collaboration-path, topic-summary, institution-summary.
- Model-version labels must match [A-Za-z0-9][A-Za-z0-9._:/-]{0,199}.
Embedder port (embedding):
- trait TextEmbedder { def modelVersion: String; def dimension: Int; def embed(input: EmbeddingInput): Either[EmbedFailure, Vector[Float]] }
- TextEmbedder.of(version: String, dims: Int)(f: EmbeddingInput => Either[EmbedFailure, Vector[Float]]): TextEmbedder
- final case class EmbeddingInput(chunkId: String, indexName: String, documentType: String, text: String, textHash: String)
- sealed abstract class EmbedFailure { def message: String }, with EmbedFailure.Transient(message) and EmbedFailure.Permanent(message).
- embed must be thread-safe. Its dimension must equal s3Vectors.dimension.
Skip-unchanged check:
- StorageComponents.embeddingIndexState: EmbeddingIndexState
- check(spec: VectorIndexSpec, units: Vector[UnitKey]): Either[StorageError, Map[String, UnitState]]
- UnitKey(chunkId: String, textHash: String, modelVersion: String)
- UnitState: Absent, Unchanged, or Conflict(detail).
Queued path (changed in this rerun):
- StorageComponents.embeddingQueueBounds: EmbeddingQueueBounds (from embeddingQueue.* plus storageRuntime.http)
- StorageComponents.embeddingWorkerBounds: EmbeddingWorkerBounds (from embeddingWorker.*)
- StorageComponents.verifyEmbeddingQueue(queue: queue.MessageQueue): Either[StorageError, Unit]
- StorageComponents.embeddingEnqueuer(queue: MessageQueue, rejects: RejectSink): EmbeddingEnqueuer
  - .enqueue(runId: String, modelVersion: String, units: Vector[TextUnit]): Either[StorageError, EnqueueReport]
  - EnqueueReport(enqueued, resent, alreadyEnqueued, skippedUnchanged, duplicatesCollapsed, textsKeptExisting, rejected, budgetRefused, sendRequests)
- StorageComponents.embeddingWorker(queue: MessageQueue, rejects: RejectSink): EmbeddingWorker
  - .run(embedder: TextEmbedder): Either[StorageError, WorkerReport]
  - WorkerReport(received, receiveRequests, written, unchanged, keptExisting, duplicates, retriedLater, deadLetteredMoved, deadLetteredRedrive, embedCalls, deleted, deleteFailures, facetTruncations, stoppedBy: String, elapsedMs: Long)
- aws.AwsStorage.messageQueue(config: ScholarChainConfig, credentials: AwsCredentialsProvider): Either[String, (MessageQueue, AwsClientSet)]
- EmbeddingQueueBounds.fromConfig(config: ScholarChainConfig): Either[String, EmbeddingQueueBounds]
- EmbeddingQueueBounds.fromConfig(queue: EmbeddingQueueConfig, http: StorageHttpConfig): Either[String, EmbeddingQueueBounds]
- EmbeddingWorkerBounds.fromConfig(worker: EmbeddingWorkerConfig): Either[String, EmbeddingWorkerBounds]
- In tests, use queue.InMemoryMessageQueue(clock), with createQueue(url, visibility, retention, maxBytes, redrive).
Direct path:
- StorageComponents.vectorLoader(rejects: RejectSink): VectorLoader
  - .load(runId: String, units: Vector[EmbeddedUnit]): Either[StorageError, VectorLoadReport]
  - EmbeddedUnit(unit: TextUnit, embedding: Vector[Float], modelVersion: String)
Read path:
- StorageComponents.semanticRetrieval: SemanticRetrieval
  - .search(spec: VectorIndexSpec, embedding: Vector[Float], topK: Int, filters: VectorQueryFilters): Either[StorageError, SemanticSearchResult]
  - SemanticSearchResult(hits: Vector[SemanticHit], malformed: Vector[(String, Vector[(String, String)])], unresolved: Vector[(String, StorageError)])
  - SemanticHit(key: String, distance: Double, metadata: VectorMetadata, document: SemanticTextDocument)
  - .fetchText(spec: VectorIndexSpec, key: String, metadata: VectorMetadata): Either[StorageError, SemanticTextDocument]
- Index specs: StorageComponents.vectorCatalog.indexFor(documentType): Option[VectorIndexSpec], and .indexes.

ASSUMPTIONS:
- Removing the public `.of` constructors is safe: no code outside storage used them (grep of modules/rag, modules/services and tests found nothing).
- Storage's queue URL grammar is now the same as core's, so storage refuses no URL that core accepts.
- receiveWaitTimeSeconds is 1 in the storage fixture because socket 5300 and attempt 4900 allow at most 4, and 4 is already the fixture's vector dimension.

RISKS:
- The concurrency test's peak assertions (exactly 2 and 5) depend on thread scheduling. Each embed sleeps 150 ms, so overlap is near-certain, but it is timing-based.
- Breaking API change for rag: embeddingEnqueuer, embeddingWorker and messageQueue lost their bounds or wait parameters. Rag has no code yet, so nothing breaks.

MANUAL ACTION REQUIRED:
- The bounded 10,000-vector AWS ingestion is still deferred to the cloud phases (12 and 14), as in agent-report-02.
- For Phase 12, deployment config files must gain the embeddingQueue and embeddingWorker sections, and the Terraform redrive maxReceiveCount must equal embeddingQueue.maxReceiveCount. verifyEmbeddingQueue refuses a mismatch at startup.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: contract tests and bounded load test (AWS harness deferred), then rag-engineer step 3 using the signatures above, then code review
```
