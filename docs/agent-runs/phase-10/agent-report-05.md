# Phase 10 agent report 05: storage-engineer (storage ports, repair-04)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 10, repair-04. Storage prerequisites for the REST microservices (from agent-report-01, BLOCKED-ON EVIDENCE → storage-engineer, items 1–5): job ledger, idempotency repository, job queue, evidence lookup by ID alone, and graph node lookup with paged neighbors.

All five items are built in modules/storage/** only. No core or build change was needed. `sbt check` passed: EXIT=0, and the test marker was touched.

FILES CREATED (under /home/daniel/Projects/ScholarChain/modules/storage/src/):
- main/scala/scholarchain/storage/dynamodb/QueryJobs.scala: QueryJobLedgerRepository, IdempotencyRepository, ClaimOutcome.
- main/scala/scholarchain/storage/queue/QueryJobQueue.scala: QueryJobQueueBounds, QueryJobQueue, ReceivedQueryJob.
- test/scala/scholarchain/storage/ServicesStorageFixtures.scala
- test/scala/scholarchain/storage/dynamodb/ScriptedDynamoStore.scala: test-only wrapper that simulates lost responses and failed puts.
- test/scala/scholarchain/storage/dynamodb/QueryJobLedgerSuite.scala (10 tests)
- test/scala/scholarchain/storage/dynamodb/IdempotencyRepositorySuite.scala (10)
- test/scala/scholarchain/storage/dynamodb/EvidenceLookupSuite.scala (6)
- test/scala/scholarchain/storage/dynamodb/WriteConditionSuite.scala (4)
- test/scala/scholarchain/storage/queue/QueryJobQueueSuite.scala (7)
- test/scala/scholarchain/storage/neptune/GraphNeighborsSuite.scala (10)
- test/scala/scholarchain/storage/aws/ServiceAdaptersSuite.scala (7): checks the exact requests the AWS SDK adapters send, against stub clients.

FILES MODIFIED (same root):
- main/.../dynamodb/Items.scala: two new write conditions.
  - WriteCondition.NotExistsOrExpired: `attribute_not_exists(#pk) OR #ttl <= :now`.
  - WriteCondition.AttributesEqual: `#a0 = :v0 AND ...`, at most 8 attributes.
- main/.../dynamodb/DynamoStore.scala:
  - WritePolicy refuses both new conditions on immutable tables, on items that are not declared mutable, and with the wrong key or TTL attribute.
  - The in-memory fake evaluates both conditions.
  - New DynamoTableNames.from(dynamodb, servicesTables).
- main/.../dynamodb/TableDesigns.scala:
  - New logical tables QueryJob and Idempotency, plus LogicalTable.pipelineTables and LogicalTable.serviceTables.
  - New byEvidence index on EvidenceBundle and new access patterns EB5, QJ1, ID1.
- main/.../dynamodb/Repositories.scala: EV# items now carry an `evidenceId` attribute; new evidenceItemById and LocatedEvidence.
- main/.../neptune/GraphQueries.scala:
  - New templates NodeById, NeighborsPage, NeighborsPageInWindow.
  - New LoadedGraphSchema, EdgeDirection, NeighborKey, GraphNodeView, NeighborHit, NeighborPage.
  - New GraphReader.node and GraphReader.neighborsPage.
- main/.../neptune/InMemoryGraph.scala: supports the three new templates.
- main/.../aws/AwsStorage.scala: servicePorts and queryJobQueue, both built from ServicesConfig.
- test/.../dynamodb/DynamoSuite.scala and test/.../StorageComponentsSuite.scala: updated for 8 tables, the TTL tables, and the EB5/QJ1/ID1 coverage map.

COMMANDS RUN (all through one sbt server, which the format hook started):
- `sbt --client storage/compile` and `storage/Test/compile`. The first test compile hit two compile errors in my own test code; I fixed them and the next compile succeeded.
- `sbt --client "storage/testOnly <dynamodb, queue, neptune, ServiceAdaptersSuite, StorageComponentsSuite>"`: Passed: Total 164, Failed 0.
- Mutation check with a scratchpad script (python3 -I .../scratchpad/mutate.py). It broke one behavior at a time, ran the matching suite, then restored the file. sha256sum -c printed OK for all 5 touched files afterwards. Failing tests per mutation:
  - claim ignores expiry: 2
  - transition checks the version only: 1
  - transition skips checkTransition: 2
  - evidence lookup stops at an uncommitted bundle: 2
  - EV item missing its evidenceId attribute: 4
  - malformed job message not deleted: 1
  - neighbor order check loosened to allow duplicates: 1
  - in-memory graph ignores the window: 1
  - neighbor next key always None: 2
  - My first version of the order mutation produced no test result (probably a compile warning, not a pass), so I replaced it with the loosened check above.
- `sbt --client check`, first run: EXIT=1, "scalafmt: 2 files must be formatted" (Repositories.scala and TableDesigns.scala, which I had edited by script, so the format hook never saw them). Then `sbt --client "storage/scalafmtAll; storage/Test/scalafmtAll"` reformatted 2 files.
- `sbt --client check`, second run: EXIT=0 (output below).
- `sbt --client shutdown` printed "[info] disconnected"; pgrep afterwards found no sbt JVM.
- One shell heredoc was blocked by guard-dangerous.sh with "Secret access denied ...". It was probably a pattern false positive; the content was Scala source with no secret paths. I did not retry any variant and made those edits with the Edit tool.

TEST RESULTS (observed `sbt check` output, run 2):
EXIT=0
[info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (...), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[info] Passed: Total 344, Failed 0, Errors 0, Passed 344
[info] Passed: Total 344, Failed 0, Errors 0, Passed 344
[info] Passed: Total 78, Failed 0, Errors 0, Passed 78
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 350, Failed 0, Errors 0, Passed 350, Ignored 2
[info] Passed: Total 249, Failed 0, Errors 0, Passed 249, Ignored 3
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 399 s (0:06:39.0)
- 1853 passed, 0 failed, 5 ignored (the opt-in AWS suites).
- Storage went from 296 to 350 tests (+54 new). The previous green run had 1799 passed.

VALIDATION RESULTS:
- scalafmt and checkBuildPolicy pass.
- No AWS integration profile was run: it is not approved in the work order, and no infrastructure exists yet.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- Job ledger (QJ1), table servicesRuntime.tables.queryJobs.
  - Keys: jobId plus recordKey=JOB.
  - create: only a new job (QUEUED, attempt 1, version 0), written put-if-absent. The identical record again returns Unchanged; a different record returns CONFLICT and nothing is overwritten.
  - transition: the core QueryJob.checkTransition must pass, otherwise INVALID_REQUEST naming the violations (for example `next.state=INVALID_TRANSITION`). The write is conditional on the stored version AND the content hash of `current`, so a stale or forged `current` cannot overwrite (tested).
  - A lost race returns CONDITION_FAILED.
  - Lost response: if a retried write's first attempt was actually applied, it is recognised by a per-write writerToken and reported as success.
  - TTL: numeric expiresAt = epoch seconds of updatedAt + query.jobTtlSeconds, refreshed on every transition.
  - Reads: verified against the payload hash (CORRUPT on mismatch); expired items read as absent.
- Idempotency (ID1), table servicesRuntime.tables.idempotency.
  - Keys: recordId (an IdempotencyRecordId) plus recordKey=IDEMPOTENCY.
  - claim: written with `attribute_not_exists(#pk) OR #ttl <= :now`. A live record returns Existing(record); an expired one is claimed again.
  - Records are refused before any write if they are not IN_PROGRESS, live longer than idempotencyTtlSeconds, are already expired, or are invalid.
  - A claim that races with expiry is retried once, then returns TRANSIENT.
  - complete: conditional on state=IN_PROGRESS, the same requestHash, and the claimed record's content hash; uses the same lost-response token check.
  - TTL comes from the record's expiresAt.
  - A test asserts that no stored item and no error message contains the raw Idempotency-Key.
- Job queue.
  - Bounds come only from the servicesRuntime.query job keys and are re-checked, never clamped: URLs, DLQ ≠ queue, SQS ranges, the core visibility rule worstCaseJobBatchMs, and the long poll against storageRuntime.http. Error messages never echo a URL.
  - receive: maxMessages 1..jobReceiveBatchSize, waitTimeSeconds 0..jobReceiveWaitTimeSeconds; every receive sets the configured visibility timeout.
  - Malformed messages are handled like the embedding queue's:
    - A reject record MALFORMED_MESSAGE goes to the reject sink, keyed by the job ID if readable, else body-<sha256>, with the body's content hash. The question text never appears in it.
    - The body is copied to the DLQ and the message is deleted.
    - If the DLQ send fails transiently, the message is left for SQS to redrive.
  - lastReceive is true when receiveCount >= jobMaxReceiveCount.
- Evidence lookup (EB5, then EB2). Rule: read the item from the first committed bundle in ascending bundle-ID order (DynamoDB sorts the byEvidence sort key by UTF-8 bytes, which equals IdOrdering).
  - Uncommitted bundles (no HEADER) are skipped.
  - At most MaxEvidenceCandidates=25 index entries are examined, in pages of 10; beyond that the result is LIMIT_EXCEEDED.
  - The result is the same whatever the write order (tested).
  - Why this design: evidence IDs are content-derived, so the same ID appears in every bundle that cites it, and score/rank differ per bundle. A dedicated item would need a second write per evidence item; the sparse KEYS_ONLY index costs only one key attribute, and only EV# items have it.
- Graph.
  - Constant templates only; caller values travel as parameters: $nodeId, $edgeTypes, $policyVersion, the window, the after-key, and $limit. No template contains a literal or a variable-length `*` pattern.
  - Keyset order is (neighborId, edgeId) ascending. Full paging at sizes 1, 2 and 3 returns each relationship exactly once (tested).
  - Each request reads limit + 1 rows; limit is 1..retrieval.graphLimit, capped at 1000.
  - The timeout is neptune.queryTimeoutMs per page.
  - Every returned row is re-checked (CORRUPT otherwise): label, type, edge ID, policy, window, endpoint, strict order, and the row count.

LOADED GRAPH SCHEMA (from NeptuneLoadPlanner/OpenCypherCsv and what Spark's CanonicalGraph/CoauthorGraph actually emit):
- Node labels: Researcher, AuthorMention, Work, Venue, Institution, Topic.
- Edge types:
  - COAUTHORED_WITH: Researcher–Researcher, undirected, window-scoped.
  - AUTHORED: Researcher or AuthorMention → Work.
  - RESOLVES_TO: AuthorMention → Researcher.
  - PUBLISHED_IN: Work → Venue.
  - AFFILIATED_WITH: Researcher or AuthorMention → Institution.
  - HAS_TOPIC: Work or Researcher → Topic.
- Refused because nothing loads them: TextChunk, DatasetSnapshot, DERIVED_FROM, SUPPORTED_BY.
- Max neighbor depth is 1. A multi-hop expansion must materialise every path before LIMIT, and its size is the product of the degrees along the way. Existing limits cap the returned rows, not that expansion.

PUBLIC SIGNATURES FOR SERVICE-ENGINEER:
// scholarchain.storage.dynamodb
final class QueryJobLedgerRepository(store: DynamoStore, retrier: Retrier, clock: Clock, jobTtlSeconds: Long, newToken: () => String = <uuid>)
  def create(job: QueryJob): Either[StorageError, WriteOutcome]          // Created | Unchanged; Conflict
  def get(jobId: String): Either[StorageError, Option[QueryJob]]
  def transition(current: QueryJob, next: QueryJob): Either[StorageError, QueryJob]  // ConditionFailed on lost race
object QueryJobLedgerRepository { def fromConfig(store: DynamoStore, retrier: Retrier, clock: Clock, cfg: QueryServiceConfig): QueryJobLedgerRepository }
sealed abstract class ClaimOutcome; object ClaimOutcome { case object Claimed; final case class Existing(record: IdempotencyRecord) }
final class IdempotencyRepository(store: DynamoStore, retrier: Retrier, clock: Clock, maxTtlSeconds: Long, newToken: () => String = <uuid>)
  def claim(record: IdempotencyRecord): Either[StorageError, ClaimOutcome]
  def complete(claimed: IdempotencyRecord, jobId: Option[String]): Either[StorageError, IdempotencyRecord]
  def get(recordId: String): Either[StorageError, Option[IdempotencyRecord]]
object IdempotencyRepository { def fromConfig(store: DynamoStore, retrier: Retrier, clock: Clock, cfg: QueryServiceConfig): IdempotencyRepository }
final case class LocatedEvidence(bundleId: String, item: EvidenceItem)
EvidenceBundleRepository#evidenceItemById(evidenceId: String): Either[StorageError, Option[LocatedEvidence]]
DynamoTableNames.from(cfg: DynamoDbConfig, services: ServicesTablesConfig): DynamoTableNames
// scholarchain.storage.queue
final case class ReceivedQueryJob(message: QueryJobMessage, messageId: String, receiptHandle: String, receiveCount: Int, lastReceive: Boolean)
final class QueryJobQueue(queue: MessageQueue, val bounds: QueryJobQueueBounds, retrier: Retrier, rejects: RejectSink)
  def enqueue(message: QueryJobMessage): Either[StorageError, String]   // SQS message ID
  def receive(maxMessages: Int, waitTimeSeconds: Int): Either[StorageError, Vector[ReceivedQueryJob]]
  def ack(job: ReceivedQueryJob): Either[StorageError, Unit]
  def verify(): Either[StorageError, Unit]
object QueryJobQueue { def fromConfig(queue: MessageQueue, config: ServicesConfig, retrier: Retrier, rejects: RejectSink): Either[String, QueryJobQueue] }
object QueryJobQueueBounds { def fromConfig(config: ServicesConfig): Either[String, QueryJobQueueBounds] }
// scholarchain.storage.neptune
GraphReader#node(nodeId: String): Either[StorageError, Option[GraphNodeView]]
GraphReader#neighborsPage(nodeId: String, edgeTypes: Set[GraphEdgeType], window: Option[TimeWindow], policyVersion: String, depth: Int, after: Option[NeighborKey], limit: Int): Either[StorageError, NeighborPage]
final case class GraphNodeView(nodeId: String, label: GraphNodeType, properties: Map[String, ujson.Value])
final case class NeighborHit(neighborId: String, neighborLabel: GraphNodeType, edgeId: String, edgeType: GraphEdgeType, direction: EdgeDirection, hops: Int, edgeProperties: Map[String, ujson.Value], neighborProperties: Map[String, ujson.Value]) { def key: NeighborKey }
final case class NeighborPage(items: Vector[NeighborHit], next: Option[NeighborKey])
NeighborKey#encode: String;  NeighborKey.decode(s: String): Either[String, NeighborKey];  NeighborKey.of(neighborId, edgeId)
EdgeDirection: Out | In | Undirected (wire "OUT" | "IN" | "UNDIRECTED")
LoadedGraphSchema.{NodeLabels, EdgeTypes, WindowedEdgeType, MaxNeighborDepth = 1, labelsOf(id)}
// scholarchain.storage.aws
AwsStorage.servicePorts(config: ServicesConfig, credentials: AwsCredentialsProvider, maxObjectBytes: Long): Either[String, (StoragePorts, AwsClientSet)]
AwsStorage.queryJobQueue(config: ServicesConfig, credentials: AwsCredentialsProvider, rejects: RejectSink): Either[String, (QueryJobQueue, AwsClientSet)]

ASSUMPTIONS:
- A window is accepted only when COAUTHORED_WITH is among the requested types; other types are not windowed. Without a window, COAUTHORED_WITH relationships of every window are listed, each with its own edge ID.
- NeighborKey carries only (neighborId, edgeId). Service-engineer's cursor should wrap it to bind the request parameters.
- complete keeps the queryId chosen at claim time; the core record makes queryId required when claiming.
- The evidence candidate cap (25) is a fixed algorithmic bound, not an environment value (the same precedent as NeptuneCsvRowsPerFileCap).

RISKS:
- Not verified against Neptune documentation (I have no docs or web tool): that Neptune supports `type(e) IN $list`, labels() and properties() in RETURN, ORDER BY on result aliases, and orders strings by code point. For ASCII IDs code-point and UTF-16 order are the same; supplementary characters in IDs could order differently.
- The byEvidence index is eventually consistent, so a just-committed bundle can read as None for a short time.
- EV# items written before this change have no evidenceId attribute. No such data is deployed.
- service-engineer's current GraphService still uses offset paging, returns 422 for edge types other than COAUTHORED_WITH, and calls evidenceItem with a bundle. Its rerun should switch to the new methods.
- The services must still enforce query.maxTimeoutMs per job; the core visibility rule assumes it.

MANUAL ACTION REQUIRED: None for this step. For infra-engineer in Phase 12 (Terraform):
- EvidenceBundle table: add GSI byEvidence, partition key evidenceId (S), sort key bundleId (S), projection KEYS_ONLY.
- New table QueryJob: partition key jobId (S), sort key recordKey (S), TTL attribute expiresAt, no GSI.
- New table Idempotency: partition key recordId (S), sort key recordKey (S), TTL attribute expiresAt, no GSI.
- Job queue: redrive to the configured DLQ with jobMaxReceiveCount; the DLQ's retention must be longer than the queue's.
- Runtime task role needs dynamodb:PutItem, GetItem and Query (including on the index) for these tables, and sqs:SendMessage, ReceiveMessage, DeleteMessage and GetQueueAttributes on the job queue and DLQ.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: rag-engineer (progress hook), then the service-engineer rerun using the signatures above, then code-reviewer reviews the whole phase diff, then human ratification. Also pending: the storage gate's bounded load test, deferred until the cloud phases.
```
