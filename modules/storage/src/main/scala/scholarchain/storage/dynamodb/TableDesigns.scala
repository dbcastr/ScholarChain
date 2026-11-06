package scholarchain.storage.dynamodb

/** Logical DynamoDB tables. Physical names come from configuration (see the Phase 7 report). */
sealed abstract class LogicalTable(val name: String) extends Product with Serializable
object LogicalTable {
  case object RunLedger extends LogicalTable("RunLedger")
  case object EntityLinkCache extends LogicalTable("EntityLinkCache")
  case object QuerySession extends LogicalTable("QuerySession")
  case object EvidenceBundle extends LogicalTable("EvidenceBundle")
  case object ArtifactRegistry extends LogicalTable("ArtifactRegistry")
  case object ResearcherMetricCache extends LogicalTable("ResearcherMetricCache")

  /** Asynchronous query jobs of the REST microservices (`servicesRuntime.tables.queryJobs`). */
  case object QueryJob extends LogicalTable("QueryJob")

  /** Idempotency-Key records of the REST microservices (`servicesRuntime.tables.idempotency`). */
  case object Idempotency extends LogicalTable("Idempotency")

  /** The six tables named by `core` `dynamodb.tables`. */
  val pipelineTables: Vector[LogicalTable] = Vector(
    RunLedger,
    EntityLinkCache,
    QuerySession,
    EvidenceBundle,
    ArtifactRegistry,
    ResearcherMetricCache
  )

  /** The two tables named by `core` `servicesRuntime.tables`. */
  val serviceTables: Vector[LogicalTable] = Vector(QueryJob, Idempotency)

  val values: Vector[LogicalTable] = pipelineTables ++ serviceTables
}

final case class KeySchema(partitionKey: String, sortKey: Option[String])

final case class GsiDesign(name: String, keys: KeySchema, projection: String)

/** How an access pattern is served: one GetItem or one bounded Query on a key schema. */
sealed abstract class AccessOp extends Product with Serializable
object AccessOp {
  case object GetItem extends AccessOp
  final case class Query(index: Option[String], usesSortPrefix: Boolean) extends AccessOp
}

final case class AccessPattern(id: String, description: String, op: AccessOp)

/**
 * A table design: keys, indexes, TTL, write discipline, and the access patterns that justify each
 * key. `immutable` tables accept only `attribute_not_exists` puts (audit records are never
 * overwritten); `mutableItems` names the sort-key values that may be replaced under optimistic
 * concurrency.
 */
final case class TableDesign(
    table: LogicalTable,
    keys: KeySchema,
    gsis: Vector[GsiDesign],
    ttlAttribute: Option[String],
    ttlJustification: Option[String],
    immutable: Boolean,
    mutableItems: Vector[String],
    accessPatterns: Vector[AccessPattern]
) {
  def keyFor(index: Option[String]): Option[KeySchema] = index match {
    case None => Some(keys)
    case Some(n) => gsis.find(_.name == n).map(_.keys)
  }
}

/**
 * The eight table designs (six pipeline tables of `dynamodb.tables`, two service tables of
 * `servicesRuntime.tables`). Every key is justified by at least one access pattern, every GSI is
 * used by at least one pattern, and TTL is set only on genuinely disposable runtime state
 * (QuerySession, QueryJob, Idempotency); audit tables never expire. All key attributes are strings;
 * composite sort keys put the selecting component first (a pattern's `begins_with` prefix is a
 * whole key prefix ending in `#`) and use fixed-width numbers, so a prefix never matches another
 * run, policy or version. Each pattern names the repository method that serves it; DynamoSuite
 * proves each one against data of a second run/policy/query that must not leak into the result.
 */
object TableDesigns {
  val Pk = "pk"
  val Sk = "sk"

  val RunLedger: TableDesign = TableDesign(
    LogicalTable.RunLedger,
    KeySchema("runId", Some("recordKey")),
    Vector(GsiDesign("byStage", KeySchema("pipelineStage", Some("stageSortKey")), "KEYS_ONLY")),
    None,
    None,
    immutable = false,
    mutableItems = Vector("HEAD", "EMB#BUDGET"),
    accessPatterns = Vector(
      AccessPattern(
        "RL1",
        "get the manifest record of a run (runId, MANIFEST): getManifest",
        AccessOp.GetItem
      ),
      AccessPattern(
        "RL2",
        "list the events (begins_with EVENT#) or the load claims (begins_with LOAD#) of one run: " +
          "events, loadClaims",
        AccessOp.Query(None, usesSortPrefix = true)
      ),
      AccessPattern(
        "RL3",
        "read the current status head of a run (runId, HEAD): head",
        AccessOp.GetItem
      ),
      AccessPattern(
        "RL4",
        "list run IDs of one pipeline stage (byStage: pipelineStage, stageSortKey=runId; sparse, " +
          "manifest items only; KEYS_ONLY, so only runId is read): runsOfStage",
        AccessOp.Query(Some("byStage"), usesSortPrefix = false)
      ),
      AccessPattern(
        "RL5",
        "get the submission record of one load claim (runId, SUBMIT#<target>#<planHash>): submission",
        AccessOp.GetItem
      ),
      AccessPattern(
        "RL6",
        "list the embedding records of one run (begins_with EMB#) or the failed attempts of one " +
          "unit (begins_with EMB#ATTEMPT#<workId>#): EmbeddingLedgerRepository.summary, attempts",
        AccessOp.Query(None, usesSortPrefix = true)
      ),
      AccessPattern(
        "RL7",
        "get the claim, send or completion record of one unit of embedding work (runId, " +
          "EMB#CLAIM#|EMB#SENT#|EMB#DONE#<workId>): EmbeddingLedgerRepository.claimed, sent, done",
        AccessOp.GetItem
      ),
      AccessPattern(
        "RL8",
        "read and version-replace the enqueue budget of one run (runId, EMB#BUDGET): " +
          "EmbeddingLedgerRepository.reserve, budget",
        AccessOp.GetItem
      )
    )
  )

  val EntityLinkCache: TableDesign = TableDesign(
    LogicalTable.EntityLinkCache,
    KeySchema("sourceId", Some("policyRun")),
    Vector(GsiDesign("byTarget", KeySchema("targetId", Some("targetSortKey")), "ALL")),
    None,
    None,
    immutable = true,
    mutableItems = Vector.empty,
    accessPatterns = Vector(
      AccessPattern(
        "EL1",
        "resolve one author mention under a policy version and ER run " +
          "(sourceId, policyRun=<policyVersion>#<runId>): get",
        AccessOp.GetItem
      ),
      AccessPattern(
        "EL2",
        "list the decisions for a mention under one policy version, one per ER run " +
          "(begins_with <policyVersion>#): decisionsForMention",
        AccessOp.Query(None, usesSortPrefix = true)
      ),
      AccessPattern(
        "EL3",
        "list mentions accepted for a researcher under one policy and run (byTarget: targetId, " +
          "begins_with <policyVersion>#<runId>#; sparse, ACCEPTED only): acceptedMentions",
        AccessOp.Query(Some("byTarget"), usesSortPrefix = true)
      ),
      AccessPattern(
        "EL4",
        "get the name-index candidate of one researcher under one ER policy and run " +
          "(sourceId=R#<researcherId>, policyRun=<policyVersion>#<erRunId>): " +
          "DynamoResearcherNameIndex.candidateById",
        AccessOp.GetItem
      ),
      AccessPattern(
        "EL5",
        "list the entries under one name-key-v1 key for one ER policy and run: non-resolvable " +
          "markers (policyRun suffix !<markerId>) first, then candidates in researcher-ID order " +
          "(sourceId=N#<nameKey>, begins_with <policyVersion>#<erRunId>#, Limit 1..50, markers " +
          "count toward it): DynamoResearcherNameIndex.candidatesByName",
        AccessOp.Query(None, usesSortPrefix = true)
      )
    )
  )

  val QuerySession: TableDesign = TableDesign(
    LogicalTable.QuerySession,
    KeySchema("queryId", Some("recordKey")),
    Vector.empty,
    Some("expiresAt"),
    Some(
      "runtime session state (plan and answer copies) is disposable after the configured " +
        "retention; the audit trail lives in EvidenceBundle (no TTL) and the answer hash"
    ),
    immutable = true,
    mutableItems = Vector.empty,
    accessPatterns = Vector(
      AccessPattern(
        "QS1",
        "get the plan (queryId, PLAN) or the answer (queryId, ANSWER) of one query: getPlan, " +
          "getAnswer",
        AccessOp.GetItem
      )
    )
  )

  val EvidenceBundle: TableDesign = TableDesign(
    LogicalTable.EvidenceBundle,
    KeySchema("bundleId", Some("recordKey")),
    Vector(
      GsiDesign("byQuery", KeySchema("queryId", Some("bundleId")), "KEYS_ONLY"),
      GsiDesign("byEvidence", KeySchema("evidenceId", Some("bundleId")), "KEYS_ONLY")
    ),
    None,
    None,
    immutable = true,
    mutableItems = Vector.empty,
    accessPatterns = Vector(
      AccessPattern(
        "EB1",
        "load a whole bundle: GetItem (bundleId, HEADER), then Query begins_with EV# bounded by " +
          "the header's evidenceCount: get",
        AccessOp.Query(None, usesSortPrefix = true)
      ),
      AccessPattern(
        "EB2",
        "get one evidence item of a committed bundle (bundleId, EV#<evidenceId>), after its " +
          "HEADER: evidenceItem",
        AccessOp.GetItem
      ),
      AccessPattern(
        "EB3",
        "find the bundle IDs of a query (byQuery: queryId, bundleId; sparse, header items only; " +
          "KEYS_ONLY, so only bundleId is read): bundlesForQuery",
        AccessOp.Query(Some("byQuery"), usesSortPrefix = false)
      ),
      AccessPattern(
        "EB4",
        "get the audit record of one query (bundleId=QA#<queryId>, recordKey=QUERY_AUDIT; no " +
          "queryId attribute, so byQuery stays header-only): QueryAuditRepository.get",
        AccessOp.GetItem
      ),
      AccessPattern(
        "EB5",
        "find the bundles holding one evidence ID (byEvidence: evidenceId, bundleId; sparse, EV# " +
          "items only, the only items with an evidenceId attribute; KEYS_ONLY, so only bundleId " +
          "is read), in ascending bundle-ID order, then read the item of the first committed " +
          "bundle with EB2: evidenceItemById",
        AccessOp.Query(Some("byEvidence"), usesSortPrefix = false)
      )
    )
  )

  val ArtifactRegistry: TableDesign = TableDesign(
    LogicalTable.ArtifactRegistry,
    KeySchema("artifactName", Some("version")),
    Vector(GsiDesign("byRun", KeySchema("runId", Some("artifactVersionKey")), "ALL")),
    None,
    None,
    immutable = true,
    mutableItems = Vector.empty,
    accessPatterns = Vector(
      AccessPattern(
        "AR1",
        "get one version of an artifact (artifactName, version), including the Neptune cluster " +
          "lock (neptune-graph/<cluster>, CURRENT): get",
        AccessOp.GetItem
      ),
      AccessPattern(
        "AR2",
        "list versions of an artifact (for example the plans of each graph run loaded into one " +
          "Neptune cluster): versions",
        AccessOp.Query(None, usesSortPrefix = false)
      ),
      AccessPattern(
        "AR3",
        "list artifacts produced by one run (byRun: runId, artifactVersionKey; ALL): byRun",
        AccessOp.Query(Some("byRun"), usesSortPrefix = false)
      )
    )
  )

  val ResearcherMetricCache: TableDesign = TableDesign(
    LogicalTable.ResearcherMetricCache,
    KeySchema(Pk, Some(Sk)),
    Vector.empty,
    None,
    None,
    immutable = true,
    mutableItems = Vector.empty,
    accessPatterns = Vector(
      AccessPattern(
        "RM1",
        "get the metrics of one researcher in one graph run, metric version and window " +
          "(pk=R#<researcherId>, sk=R#<runId>#M#<metricVersion>#W#<start:4>-<end:4>): metrics",
        AccessOp.GetItem
      ),
      AccessPattern(
        "RM2",
        "list one researcher's metric windows for one graph run and metric version, paged " +
          "(pk=R#<researcherId>, begins_with R#<runId>#M#<metricVersion>#W#): metricWindows",
        AccessOp.Query(None, usesSortPrefix = true)
      ),
      AccessPattern(
        "RM3",
        "top-k researchers by one metric in one graph run, window and metric version, exact and " +
          "precomputed (pk=K#<runId>#<start:4>-<end:4>#<metricVersion>#<METRIC>, " +
          "sk=<rank:000000>, Limit k): topK",
        AccessOp.Query(None, usesSortPrefix = false)
      )
    )
  )

  /**
   * Asynchronous query jobs (`core` QueryJob, `query-job-v1`): one item per job, `jobId` plus
   * `recordKey = JOB`, replaced on every state change under compare-and-swap on the stored version
   * and the content hash of the record being replaced. TTL `expiresAt` (epoch seconds of the job's
   * `updatedAt` plus `servicesRuntime.query.jobTtlSeconds`).
   */
  val QueryJob: TableDesign = TableDesign(
    LogicalTable.QueryJob,
    KeySchema("jobId", Some("recordKey")),
    Vector.empty,
    Some("expiresAt"),
    Some(
      "a job record is runtime status for clients polling GET /v1/jobs; the durable trail of a " +
        "query is its QueryAuditRecord and evidence bundle (EvidenceBundle, no TTL), so the job " +
        "record is disposable after the configured retention"
    ),
    immutable = false,
    mutableItems = Vector("JOB"),
    accessPatterns = Vector(
      AccessPattern(
        "QJ1",
        "get, create (put-if-absent) and version-replace one job (jobId, recordKey=JOB): " +
          "QueryJobLedgerRepository.get, create, transition",
        AccessOp.GetItem
      )
    )
  )

  /**
   * Idempotency-Key records (`core` IdempotencyRecord, `idempotency-record-v1`): one item per
   * `recordId` (`idem-<hex64>`, a hash of principal, operation and the key's hash; the raw key is
   * never stored) plus `recordKey = IDEMPOTENCY`. Claimed with put-if-absent-or-expired, completed
   * with a conditional replace. TTL `expiresAt` (epoch seconds of the record's `expiresAt`).
   */
  val Idempotency: TableDesign = TableDesign(
    LogicalTable.Idempotency,
    KeySchema("recordId", Some("recordKey")),
    Vector.empty,
    Some("expiresAt"),
    Some(
      "an idempotency record only deduplicates client retries within the configured window " +
        "(servicesRuntime.query.idempotencyTtlSeconds); after it the same key may be used again"
    ),
    immutable = false,
    mutableItems = Vector("IDEMPOTENCY"),
    accessPatterns = Vector(
      AccessPattern(
        "ID1",
        "get, claim (put if absent or expired), takeOver (conditional replace of a live stale " +
          "claim) and complete (conditional replace) one idempotency record " +
          "(recordId=idem-<hex64>, recordKey=IDEMPOTENCY): " +
          "IdempotencyRepository.get, claim, takeOver, complete",
        AccessOp.GetItem
      )
    )
  )

  val all: Vector[TableDesign] = Vector(
    RunLedger,
    EntityLinkCache,
    QuerySession,
    EvidenceBundle,
    ArtifactRegistry,
    ResearcherMetricCache,
    QueryJob,
    Idempotency
  )

  def of(t: LogicalTable): TableDesign = all.find(_.table == t).get
}
