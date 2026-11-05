# Phase 09 agent report 03: storage-engineer (storage prerequisites)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 09 storage prerequisites (modules/storage/** only). Item 0: add the ragRuntime section to the storage config fixture. Item 1: ResearcherNameIndex and ResearcherNameCandidate, keyed by core NameKey.of. Item 2: community size with metrics, plus an optional CommunityReader. Item 3: public GraphReader.works on works-by-ids-v1. Item 4: QueryAuditRepository over core QueryAuditRecord. Sources: docs/agent-runs/phase-09/agent-report-01.md (storage items 1-4) and agent-report-02.md (fixture item 1).

Summary: All four items are done except the optional CommunityReader, which I did not add (reason below). No BLOCKED-ON is needed.
- Display names exist in the ER outputs: CanonicalResearcher.displayName and nameVariants, in ER `researchers/`.
- Per-mention ACCEPTED/CONFLICT decisions with confidence exist in ER `assignments/` (MatchDecision).
- The ER outputs carry affiliations only as `institutionIds`. The institution names come from the Spark `graph-nodes` export (graph-node-v1, Institution node, `name` property), which storage already decodes. Nothing is invented: an institution without a name gets `name = None`.
- No new DynamoDB table and no core change. The name index lives in EntityLinkCache (new patterns EL4 and EL5). Query audits live in the immutable, no-TTL EvidenceBundle table (new pattern EB4).

FILES CREATED (under /home/daniel/Projects/ScholarChain/modules/storage/):
- src/main/scala/scholarchain/storage/dynamodb/ResearcherNameIndex.scala: ResearcherAffiliation, ResearcherNameCandidate (researcher-name-candidate-v1, with its validator), NameIndexKeys, the ResearcherNameIndex port, DynamoResearcherNameIndex (AWS and fake through the DynamoStore port), InMemoryResearcherNameIndex.
- src/main/scala/scholarchain/storage/loaders/ResearcherNameIndexLoader.scala: InstitutionNameSource, NameIndexInput, NameIndexBounds, NameIndexBuild, ResearcherNameIndexBuilder (pure), NameIndexLoadReport, ResearcherNameIndexLoader.
- src/main/scala/scholarchain/storage/dynamodb/QueryAudit.scala: QueryAuditKeys, QueryAuditRepository.
- src/test/scala/scholarchain/storage/loaders/ResearcherNameIndexSuite.scala (16 tests)
- src/test/scala/scholarchain/storage/loaders/CommunitySizeSuite.scala (4 tests)
- src/test/scala/scholarchain/storage/dynamodb/QueryAuditRepositorySuite.scala (7 tests)

FILES MODIFIED (under /home/daniel/Projects/ScholarChain/modules/storage/):
- src/test/resources/scholarchain/storage/storage-config-v1.yaml: the ragRuntime block, exactly as agent-report-02.md gives it.
- src/main/scala/scholarchain/storage/neptune/GraphQueries.scala: WorkVertex and public `works`. coauthorEdgeEvidence now shares the same bounded, validated works fetch; its behaviour is unchanged.
- src/main/scala/scholarchain/storage/loaders/MetricsLoader.scala: StoredResearcherMetrics and MetricsReader.metricsWithCommunitySize. `metrics` is unchanged.
- src/main/scala/scholarchain/storage/dynamodb/TableDesigns.scala: access patterns EL4, EL5 and EB4.
- src/main/scala/scholarchain/storage/common/Rejected.scala: new reject codes POLICY_MISMATCH, NOT_ACCEPTED, DECISIONS_INCOMPLETE, NAME_KEY_UNAVAILABLE.
- src/main/scala/scholarchain/storage/StorageComponents.scala: queryAudits, researcherNameIndex(erRunId), researcherNameIndexLoader, loadResearcherNameIndex(...).
- src/test/scala/scholarchain/storage/StorageComponentsSuite.scala: 3 composition tests.
- src/test/scala/scholarchain/storage/neptune/GraphQuerySuite.scala: 4 `works` tests.
- src/test/scala/scholarchain/storage/dynamodb/DynamoSuite.scala: access-pattern coverage map now includes EL4, EL5 and EB4.

NEW PUBLIC PORT SIGNATURES (for rag to adopt):
// scholarchain.storage.dynamodb
trait ResearcherNameIndex {
  def erPolicyVersion: String
  def erRunId: String
  def candidatesByName(nameKey: String, limit: Int): Either[StorageError, Vector[ResearcherNameCandidate]]
  def candidateById(researcherId: String): Either[StorageError, Option[ResearcherNameCandidate]]
}
object ResearcherNameIndex { val MaxCandidates = 50; val MaxNameKeyBytes = 512
  def fromConfig(store: DynamoStore, retrier: Retrier, er: EntityResolutionConfig, erRunId: String): Either[StorageError, DynamoResearcherNameIndex] }
object InMemoryResearcherNameIndex { def apply(candidates: Vector[ResearcherNameCandidate], erPolicyVersion: String, erRunId: String): Either[StorageError, InMemoryResearcherNameIndex] }
final case class ResearcherAffiliation(institutionId: String, name: Option[String])
final case class ResearcherNameCandidate(schemaVersion: String, researcherId: String, displayName: String,
  nameKeys: Vector[String], sourceIds: Vector[String], sourceIdCount: Long, orcid: Option[String],
  openAlexAuthorIds: Vector[String], openAlexAuthorIdCount: Int, affiliations: Vector[ResearcherAffiliation],
  affiliationCount: Int, affiliationNamesRunId: Option[String], confidence: Double,
  erPolicyVersion: String, erRunId: String, sourceUri: String, provenance: Provenance)
final class QueryAuditRepository(store: DynamoStore, retrier: Retrier) {
  def put(record: QueryAuditRecord): Either[StorageError, WriteOutcome]
  def putChecked(record: QueryAuditRecord, plan: Option[QueryPlan], bundle: EvidenceBundle, answer: AnswerResponse): Either[StorageError, WriteOutcome]
  def get(queryId: String): Either[StorageError, Option[QueryAuditRecord]] }
// scholarchain.storage.loaders
final case class StoredResearcherMetrics(metrics: ResearcherMetrics, communitySize: Option[Long], graphPolicyVersion: String, metricRecordId: String)
MetricsReader.metricsWithCommunitySize(researcherId: String, w: TimeWindow, metricVersion: String, graphRunId: String): Either[StorageError, Option[StoredResearcherMetrics]]
// scholarchain.storage.neptune
final case class WorkVertex(workId: String, properties: Map[String, String])
GraphReader.works(workIds: Vector[String], limit: Int): Either[StorageError, Vector[WorkVertex]]
// StorageComponents
val queryAudits: QueryAuditRepository
def researcherNameIndex(erRunId: String): Either[StorageError, ResearcherNameIndex]
def loadResearcherNameIndex(erRunId: String, researchers: RowSource, assignments: RowSource, researchersUri: String, institutionNames: Option[InstitutionNameSource], maxIdsPerList: Int): Either[StorageError, NameIndexLoadReport]

Where these differ from rag's draft:
- `metricsWithCommunitySize` returns a named case class instead of a tuple.
- `ResearcherAffiliation.name` is `Option[String]` (rag's NamedId has a required name).
- `sourceIds` holds the accepted author-mention IDs only. The ORCID iD and OpenAlex author IDs are separate fields, so truncating mention IDs never drops them. rag can merge them into its sourceIds.
- `candidatesByName` takes a NameKey.of output. A raw name is INVALID.

Rules each new port enforces:

ResearcherNameIndex:
- `limit` must be 1..50. The key must pass `NameKey.isKey` and be at most 512 UTF-8 bytes. Anything else is INVALID and sends no request.
- Results are ordered by researcher ID (IdOrdering, which equals DynamoDB's UTF-8 sort order). Exactly `limit` results means "possibly more".
- Reads are scoped to the configured ER policy and one ER run, and are retried through the Retrier.
- Each name entry carries the hash of its candidate's JSON. The reader re-verifies that hash and the candidate's own hash, and checks that the candidate lists the key. A mismatch is CORRUPT.

ACCEPTED-only rule: a researcher is indexed only if it has exactly `mentionCount` assignment decisions and every one is ACCEPTED. Otherwise it is rejected with a code:
- any CONFLICT, REJECTED or UNRESOLVED decision: NOT_ACCEPTED;
- missing or surplus decisions: DECISIONS_INCOMPLETE;
- a mention with two different decisions: CONFLICTING_DUPLICATE.

Builder rejects for rows and names:
- rows of another ER run: RUN_MISMATCH; another ER policy: POLICY_MISMATCH;
- rows without provenance: MISSING_PROVENANCE or MALFORMED_ROW;
- a decision for a researcher with no record: MISSING_ENDPOINT;
- a name with no key, or a key over 512 bytes: NAME_KEY_UNAVAILABLE (the candidate is still written);
- more distinct name keys than `maxIdsPerList`: OVERSIZE.

Other candidate fields:
- `confidence` is the minimum over the accepted decisions.
- Provenance: runId is the ER run, sourceRecordIds is [researcherId], contentHash is the hash of the source CanonicalResearcher's core JSON, producerVersion is researcher-name-index-v1.

Metrics, works and audit:
- metricsWithCommunitySize validates IDs, version and window first. The read is CORRUPT if communitySize is set without communityId (or the reverse), if communitySize is not an integer >= 1, or if graphPolicyVersion is missing.
- works:
  - `limit` must be within 1..graphLimit, and every ID must be a valid WorkId (duplicates are collapsed);
  - more distinct IDs than `limit` is INVALID, never truncated, and an empty list sends no request;
  - IDs travel only as the `workIds` parameter of the unchanged works-by-ids-v1 template, with LIMIT equal to the number of IDs;
  - an unrequested or duplicated row from the executor is CORRUPT; a work missing from the graph is simply absent from the result.
- QueryAuditRepository:
  - the core validator runs before any request, so an invalid record writes nothing and sends no call;
  - the write is attribute_not_exists: the same record again is Unchanged, a different record is CONFLICT and the stored one is never overwritten;
  - the item has no TTL and no `queryId` attribute, so the byQuery index still lists bundle headers only;
  - `putChecked` additionally runs QueryAuditRecord.checkAgainst;
  - `get` verifies the hash and that the record belongs to the requested query.

Item 2, CommunityReader: not added. Spark does produce `communities` and `community-edges` datasets (GraphAnalyticsPipeline, RowSchemas.Community and CommunityEdge). But they are not in the verified load-export manifest storage loads: SparkLoadExport.DatasetSchemas lists only graph-nodes, graph-edges, coauthor-edges, supporting-work-ids, researcher-metrics and semantic-summaries. So neighbour-community edge counts are not available from the exports storage loads. If you want it later, spark-engineer would add those two datasets to the load export, and storage would then add decoders, a key layout and the reader. This is optional, not a blocker.

COMMANDS RUN:
- `sbt --client` through the server the format hook had started: storage/compile, storage/Test/compile, storage/testOnly on the five touched suites, StorageComponentsSuite, storage/scalafmtAll, storage/scalafmtCheckAll, storage/Test/scalafmtCheckAll, storage/test. Then `sbt --client shutdown`.
- Mutation checks, each restored from a scratchpad backup and the restore confirmed:
  - ACCEPTED filter disabled: 4 tests failed;
  - reader order reversed plus limit bound widened: 4 failed;
  - audit validator skipped: 1 failed;
  - `works` bound removed: 1 failed;
  - community-size consistency check removed: 1 failed;
  - candidate-hash check disabled: this mutation first survived, so I added an isolated test case, and the mutation then failed 1 test.
- `sbt -batch check`, run once and alone. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-check-storage.log
- No sbt JVM is running now.

TEST RESULTS (exact lines from `sbt -batch check`):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[info] Passed: Total 287, Failed 0, Errors 0, Passed 287
[info] Passed: Total 287, Failed 0, Errors 0, Passed 287
[error] Failed: Total 128, Failed 81, Errors 0, Passed 47, Ignored 3      (rag)
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 284, Failed 0, Errors 0, Passed 284, Ignored 2      (storage)
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[error] (rag / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 391 s (0:06:31.0), completed Nov 3, 2026, 5:44:11 PM
exit=1. markTestRun did not run, as expected.

What the failures are:
- The log has 81 "==> X" failure entries, and all 81 are `java.lang.IllegalStateException: ConfigError(ragRuntime,required key is missing)`. The grep for failures without that cause returned 0. This is the known missing rag fixture section.
- The only failing task is rag/Test/test. Every other module passed, and storage passed fully: 284 tests, 2 ignored (the opt-in AWS suites), up from 1 failure before this change. StorageComponentsSuite now initializes (18/18).

VALIDATION RESULTS:
- scalafmt check passed for all projects, and checkBuildPolicy is OK.
- No new Cypher text and no new templates.
- `sbt check` stays AWS-free.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- Rerunning the same name-index load writes nothing: report (0 created, 3 unchanged, 0, 5), and writeCount is unchanged.
- A changed record for an already-indexed researcher is EXISTING_CONFLICT, and the stored candidate and its keys stay as they were.
- An audit put twice gives Created then Unchanged with writeCount 1. A rewrite with a different recordedAt or abstained is CONFLICT, and the stored record is returned unchanged.
- Bounds:
  - name lookup limit 1..50; key at most 512 bytes;
  - maxIdsPerList 1..1000 caps every stored list, with true counts kept;
  - each name-index input is bounded by storageRuntime.load.maxRecords (40 in the fixture; 41 rows is refused whole);
  - `works` limit is within graphLimit.
- Retries: throttling and transient errors are retried on every new read; AccessDenied fails fast.
- No bounded AWS load test was run (no infrastructure exists, and the work order does not approve one).

ASSUMPTIONS:
- The loader reads ER `researchers/` and `assignments/`, not the pair decisions under `decisions/`. Pair decisions are keyed by mention with many per mention; if fed by mistake they show up as CONFLICTING_DUPLICATE (fails safe).
- Researchers with any contested (CONFLICT) assignment are left out of the index, so the resolver gets NOT_FOUND and abstains rather than offering a contested identity.
- The name index is bound to one ER run ID, which services supply (as with graphRunId).
- `maxIdsPerList` is a caller parameter with a hard cap because core has no config key for it. An optional follow-up for domain-engineer would be `storageRuntime.nameIndex.maxIdsPerList`.

RISKS:
- candidatesByName does 1 Query plus one GetItem per candidate (up to `limit`; rag uses 5), because the DynamoStore port has no BatchGetItem.
- The stored `communitySize` attribute is not covered by the metric item's contentHash (which hashes metricsJson only); only its consistency with communityId is checked.
- ER outputs have no verified manifest with checksums like the Spark load export, so the caller must open the right run's files.
- Institution names come from a graph run that may not match the ER run. The run is recorded in `affiliationNamesRunId`.
- name-key-v1 depends on the JDK's Unicode tables, so the index build and the queries should run on the same JDK.

MANUAL ACTION REQUIRED:
- rag-engineer adds the rag fixture's ragRuntime section and adopts the ports above, then reruns `sbt check` for a passing markTestRun.
- For Phase 12 (infra-engineer), no new tables or GSIs are needed.
  - EntityLinkCache: the runtime role needs GetItem and Query on the table; the loader role needs conditional PutItem and GetItem.
  - EvidenceBundle: the runtime role needs conditional PutItem and GetItem for audits. Optionally restrict writes with dynamodb:LeadingKeys to `bundle-*` and `QA#*`. No TTL.
- Ratify the phase. Agents do not commit.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none. Optional, not blocking: spark-engineer could add `communities` and `community-edges` to the load export to enable a CommunityReader.
NEXT GATE: contract tests and bounded load test, code review. Then rag-engineer reruns in a fresh context, followed by code-reviewer on the whole phase diff.
```
