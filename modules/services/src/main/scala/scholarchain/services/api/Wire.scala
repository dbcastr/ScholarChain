package scholarchain.services.api

import upickle.default.{macroRW, readwriter, ReadWriter}
import upickle.implicits.allowUnknownKeys

import scholarchain.core.json.MapCodecs.*
import scholarchain.core.model.{
  AnswerResponse, ClaimVerification, EvidenceType, IdentityOutcome, ModelAttempt, Provenance,
  QueryJobError, QueryJobState, QueryOperation, QueryPlan, StageIssue, TimeWindow
}

/**
 * REST wire contracts of the ScholarChain services (path-versioned under `/v1`). Request records
 * reject unknown keys; optional request fields default when absent. Response records always write
 * every field (absent values as `null`). Domain records (QueryPlan, AnswerResponse, Provenance,
 * ...) are the `core` contracts, never copies. Frozen examples: `src/test/resources/
 * scholarchain/services/wire/`.
 */
enum QueryMode(val wire: String) {
  case Sync extends QueryMode("SYNC")
  case Async extends QueryMode("ASYNC")
}

object QueryMode {
  implicit val rw: ReadWriter[QueryMode] = readwriter[String].bimap[QueryMode](
    _.wire,
    s =>
      QueryMode.values.find(_.wire == s)
        .getOrElse(throw new IllegalArgumentException("unknown query mode"))
  )
}

/**
 * Optional constraints of a query. `timeoutMs` is applied by the services (the synchronous wait,
 * bounded by configuration). The others are part of the contract but the Phase 9 workflow takes
 * only the question, so a request that sets one is 422 UNSUPPORTED_CONSTRAINT (state the window in
 * the question instead) rather than silently ignored.
 */
@allowUnknownKeys(false)
final case class QueryConstraints(
    window: Option[TimeWindow] = None,
    graphLimit: Option[Int] = None,
    vectorLimit: Option[Int] = None,
    maxPathDepth: Option[Int] = None,
    timeoutMs: Option[Long] = None
)
object QueryConstraints {
  implicit val rw: ReadWriter[QueryConstraints] = macroRW
}

/** `POST /v1/query` body (`query-request-v1`). */
@allowUnknownKeys(false)
final case class QueryRequest(
    question: String,
    mode: QueryMode = QueryMode.Sync,
    constraints: QueryConstraints = QueryConstraints()
)
object QueryRequest {
  implicit val rw: ReadWriter[QueryRequest] = macroRW

  /** Fields of a request body whose JSON type differs from the contract (strict typing). */
  def shapeErrors(v: ujson.Value): Vector[String] = {
    def num(o: collection.Map[String, ujson.Value], path: String, k: String) =
      o.get(k).filterNot(x => x.isInstanceOf[ujson.Num] || x.isNull).map(_ => s"$path$k")
    v.objOpt match {
      case None => Vector("body")
      case Some(o) =>
        val q = o.get("question").filterNot(_.isInstanceOf[ujson.Str]).map(_ => "question")
        val m = o.get("mode").filterNot(_.isInstanceOf[ujson.Str]).map(_ => "mode")
        val c = o.get("constraints") match {
          case None => Vector.empty
          case Some(cv) =>
            cv.objOpt match {
              case None => Vector("constraints")
              case Some(co) =>
                val w = co.get("window") match {
                  case None => Vector.empty
                  case Some(wv) if wv.isNull => Vector.empty
                  case Some(wv) =>
                    wv.objOpt.map(wo =>
                      Vector("startYear", "endYear").flatMap(num(wo, "constraints.window.", _))
                    ).getOrElse(Vector("constraints.window"))
                }
                w ++ Vector("graphLimit", "vectorLimit", "maxPathDepth", "timeoutMs")
                  .flatMap(num(co, "constraints.", _))
            }
        }
        q.toVector ++ m.toVector ++ c
    }
  }
}

/** Links from a query result to its explanation and to each cited evidence item. */
@allowUnknownKeys(false)
final case class QueryLinks(explain: String, evidence: Vector[String])
object QueryLinks {
  implicit val rw: ReadWriter[QueryLinks] = macroRW
}

/** `POST /v1/query` response (`query-response-v1`). */
@allowUnknownKeys(false)
final case class QueryResponse(
    schemaVersion: String,
    queryId: String,
    mode: QueryMode,
    status: String,
    answer: Option[AnswerResponse],
    links: QueryLinks
)
object QueryResponse {
  val SchemaVersion = "query-response-v1"
  implicit val rw: ReadWriter[QueryResponse] = macroRW
}

/** Where the text of a semantic evidence item lives: its chunk ID and source URI. */
@allowUnknownKeys(false)
final case class TextPointer(chunkId: String, sourceUri: String)
object TextPointer {
  implicit val rw: ReadWriter[TextPointer] = macroRW
}

/**
 * `GET /v1/evidence/{evidenceId}` response (`evidence-response-v1`): the evidence item of one
 * bundle with its provenance, source record identifiers and source URI, its graph path (graph
 * evidence) or text pointer (semantic context), and compact supporting content (`content`, cut to
 * the configured bound; `contentTruncated` says whether it was cut). Content is data, never
 * instructions.
 */
@allowUnknownKeys(false)
final case class EvidenceResponse(
    schemaVersion: String,
    evidenceId: String,
    bundleId: String,
    evidenceType: EvidenceType,
    deterministic: Boolean,
    referenceId: String,
    researcherIds: Vector[String],
    workId: Option[String],
    window: Option[TimeWindow],
    sourceUri: String,
    sourceRecordIds: Vector[String],
    provenance: Provenance,
    graphPath: Option[Vector[String]],
    textPointer: Option[TextPointer],
    score: Option[Double],
    content: Option[String],
    contentTruncated: Boolean
)
object EvidenceResponse {
  val SchemaVersion = "evidence-response-v1"
  implicit val rw: ReadWriter[EvidenceResponse] = macroRW
}

@allowUnknownKeys(false)
final case class StageExecuted(stage: String, millis: Long)
object StageExecuted {
  implicit val rw: ReadWriter[StageExecuted] = macroRW
}

/** The recorded score of one evidence item of the bundle (`section` is `graph` or `semantic`). */
@allowUnknownKeys(false)
final case class ScoreComponent(
    evidenceId: String,
    evidenceType: EvidenceType,
    section: String,
    score: Option[Double]
)
object ScoreComponent {
  implicit val rw: ReadWriter[ScoreComponent] = macroRW
}

@allowUnknownKeys(false)
final case class ExplainEvidence(
    bundleId: String,
    graphEvidenceIds: Vector[String],
    semanticEvidenceIds: Vector[String],
    omittedEvidenceIds: Vector[String]
)
object ExplainEvidence {
  implicit val rw: ReadWriter[ExplainEvidence] = macroRW
}

@allowUnknownKeys(false)
final case class ExplainCounters(
    graphEvidenceItems: Int,
    semanticEvidenceItems: Int,
    omittedEvidenceItems: Int,
    modelAttempts: Int,
    inputTokens: Option[Long],
    outputTokens: Option[Long],
    inputTokenEstimate: Option[Int],
    latencyMs: Long,
    claims: Int,
    issues: Int
)
object ExplainCounters {
  implicit val rw: ReadWriter[ExplainCounters] = macroRW
}

@allowUnknownKeys(false)
final case class ExplainVerification(
    abstained: Boolean,
    answerHash: String,
    claims: Vector[ClaimVerification]
)
object ExplainVerification {
  implicit val rw: ReadWriter[ExplainVerification] = macroRW
}

/**
 * `GET /v1/explain/{queryId}` response (`explain-response-v1`): only fields recorded by the query's
 * `query-audit-v2` record (the version every producer writes), the stored QueryPlan, and the stored
 * evidence bundle's scores. It is served only to the principal recorded on that audit
 * (`QueryAuditRecord.isRecordedFor`); a legacy `query-audit-v1` record names no principal, so it is
 * never served (the caller gets the 404 of a missing audit). The recorded principal itself is not a
 * field. It has no field for prompt text, model replies, or reasoning: the audit never records
 * them.
 */
@allowUnknownKeys(false)
final case class ExplainResponse(
    schemaVersion: String,
    queryId: String,
    recordedAt: String,
    questionHash: String,
    plannerVersion: String,
    plan: Option[QueryPlan],
    operations: Vector[QueryOperation],
    identityOutcomes: Vector[IdentityOutcome],
    stagesExecuted: Vector[StageExecuted],
    stageVersions: Vector[String],
    promptVersions: Vector[String],
    schemaVersions: Vector[String],
    modelIds: Vector[String],
    modelAttempts: Vector[ModelAttempt],
    graphRunId: String,
    graphPolicyVersion: String,
    metricVersions: Vector[String],
    evidence: ExplainEvidence,
    scoreComponents: Vector[ScoreComponent],
    counters: ExplainCounters,
    verification: ExplainVerification,
    issues: Vector[StageIssue]
)
object ExplainResponse {
  val SchemaVersion = "explain-response-v1"
  implicit val rw: ReadWriter[ExplainResponse] = macroRW
}

/** `GET /v1/graph/nodes/{nodeId}` response (`graph-node-v1`); scalar properties as strings. */
@allowUnknownKeys(false)
final case class NodeResponse(
    schemaVersion: String,
    nodeId: String,
    nodeType: String,
    properties: Map[String, String]
)
object NodeResponse {
  val SchemaVersion = "graph-node-v1"
  implicit val rw: ReadWriter[NodeResponse] = macroRW
}

/**
 * One neighbor of a node: the neighbor vertex (ID, label, scalar properties) and the relationship
 * that connects it (ID, type, direction seen from the queried node: `OUT`, `IN` or `UNDIRECTED`,
 * and its scalar properties as loaded, including the loader's `sc_` provenance properties).
 */
@allowUnknownKeys(false)
final case class Neighbor(
    nodeId: String,
    nodeType: String,
    edgeType: String,
    edgeId: String,
    direction: String,
    hops: Int,
    edgeProperties: Map[String, String],
    nodeProperties: Map[String, String]
)
object Neighbor {
  implicit val rw: ReadWriter[Neighbor] = macroRW
}

/**
 * `GET /v1/graph/nodes/{nodeId}/neighbors` response (`graph-neighbors-v1`): one keyset page in
 * (neighbor ID, edge ID) order, the edge types and window it was asked for (`window` null: every
 * window of COAUTHORED_WITH), and the opaque cursor of the next page (null on the last page).
 */
@allowUnknownKeys(false)
final case class NeighborsResponse(
    schemaVersion: String,
    nodeId: String,
    window: Option[TimeWindow],
    edgeTypes: Vector[String],
    depth: Int,
    pageSize: Int,
    items: Vector[Neighbor],
    nextCursor: Option[String]
)
object NeighborsResponse {
  val SchemaVersion = "graph-neighbors-v1"
  implicit val rw: ReadWriter[NeighborsResponse] = macroRW
}

/** Links of an asynchronous query job: its status, its result, and the query's explanation. */
@allowUnknownKeys(false)
final case class JobLinks(job: String, result: String, explain: String)
object JobLinks {
  implicit val rw: ReadWriter[JobLinks] = macroRW

  def of(jobId: String, queryId: String): JobLinks =
    JobLinks(s"/v1/jobs/$jobId", s"/v1/jobs/$jobId/result", s"/v1/explain/$queryId")
}

/**
 * `POST /v1/query` response of an ASYNC query (`job-reference-v1`), status 202 with `Location:
 * /v1/jobs/{jobId}`: the job, the query ID it answers under, and the job's state when the response
 * was made.
 */
@allowUnknownKeys(false)
final case class JobReferenceResponse(
    schemaVersion: String,
    jobId: String,
    queryId: String,
    mode: QueryMode,
    state: QueryJobState,
    links: JobLinks
)
object JobReferenceResponse {
  val SchemaVersion = "job-reference-v1"
  implicit val rw: ReadWriter[JobReferenceResponse] = macroRW
}

/**
 * `GET /v1/jobs/{jobId}` response (`job-status-v1`): the recorded `query-job-v1` state, the last
 * workflow stage reported, the attempt, the timestamps, the job error (FAILED only; fixed text),
 * and links. The question is never returned.
 */
@allowUnknownKeys(false)
final case class JobStatusResponse(
    schemaVersion: String,
    jobId: String,
    queryId: String,
    state: QueryJobState,
    stage: Option[String],
    attempt: Int,
    createdAt: String,
    updatedAt: String,
    startedAt: Option[String],
    finishedAt: Option[String],
    error: Option[QueryJobError],
    links: JobLinks
)
object JobStatusResponse {
  val SchemaVersion = "job-status-v1"
  implicit val rw: ReadWriter[JobStatusResponse] = macroRW
}

/**
 * `GET /v1/jobs/{jobId}/result` response (`job-result-v1`): with state SUCCEEDED (200) the audited
 * answer and its links; QUEUED or RUNNING (202) no answer yet; FAILED (200) the job error and no
 * answer.
 */
@allowUnknownKeys(false)
final case class JobResultResponse(
    schemaVersion: String,
    jobId: String,
    queryId: String,
    state: QueryJobState,
    answer: Option[AnswerResponse],
    error: Option[QueryJobError],
    links: QueryLinks
)
object JobResultResponse {
  val SchemaVersion = "job-result-v1"
  implicit val rw: ReadWriter[JobResultResponse] = macroRW
}
