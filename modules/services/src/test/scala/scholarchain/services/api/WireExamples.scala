package scholarchain.services.api

import upickle.default.ReadWriter

import scholarchain.core.ids.ContentHash
import scholarchain.core.model.{QueryJob, QueryJobError}
import scholarchain.services.{GraphFixture, ServiceFixtures}
import scholarchain.services.ServiceFixtures.*
import scholarchain.services.app.{
  EvidenceService, ExplainService, GraphService, GraphSettings, JobService, NeighborParams,
  QueryService
}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.neptune.{GraphQueryBounds, GraphReader}
import scholarchain.services.http.{ApiError, ErrorDetail, ErrorResponse}
import scholarchain.services.ops.{CheckStatus, HealthResponse, ReadinessResponse}

/** One frozen wire example: its fixture file name under `scholarchain/services/wire/`. */
final case class WireExample[A](file: String, value: A)(implicit val rw: ReadWriter[A])

/**
 * The request and response examples of the REST contract. Each is frozen as a fixture file and
 * asserted in both directions by WireContractSuite; several are also asserted against the bytes the
 * routes actually produce.
 */
object WireExamples {
  val RequestId = "req-example-1"
  val TraceId = "1-6727a3c0-0123456789abcdef01234567"
  val MaxContent = 120

  val queryRequest: WireExample[QueryRequest] = WireExample(
    "query-request-v1.json",
    QueryRequest(Question, constraints = QueryConstraints(timeoutMs = Some(20000L)))
  )

  val queryRequestAsync: WireExample[QueryRequest] =
    WireExample("query-request-async-v1.json", QueryRequest(Question, QueryMode.Async))

  val queryResponse: WireExample[QueryResponse] =
    WireExample("query-response-v1.json", QueryService.response(QueryId, answerFor(QueryId)))

  val unsupportedConstraint: WireExample[ErrorResponse] = WireExample(
    "error-unsupported-constraint-v1.json",
    ErrorResponse.of(
      ApiError.unsupported(
        "the query workflow cannot apply these constraints; state them in the question",
        ErrorDetail("constraints.window", "unsupported")
      ),
      RequestId,
      TraceId
    )
  )

  val evidence: WireExample[EvidenceResponse] = WireExample(
    "evidence-response-v1.json",
    EvidenceService.response(bundleFor(QueryId).bundleId, ProfileItem, MaxContent)
  )

  val explain: WireExample[ExplainResponse] = WireExample(
    "explain-response-v1.json",
    ExplainService.response(
      auditFor(QueryId, Question),
      Some(planFor(QueryId, Question)),
      Some(bundleFor(QueryId))
    )
  )

  /** The graph service over the loaded fixture graph (see [[GraphFixture]]). */
  def graphService(): GraphService =
    new GraphService(
      new GraphReader(GraphFixture.graph(), GraphQueryBounds.of(50, 6, 2000).toOption.get),
      downstream("graph-store", new scholarchain.services.ops.Metrics("graph-api")),
      GraphSettings(
        Vector(StorageFixtures.Window, StorageFixtures.Window2),
        StorageFixtures.Policy,
        2,
        10,
        1000L
      )
    )

  val node: WireExample[NodeResponse] =
    WireExample("graph-node-v1.json", graphService().node(StorageFixtures.r(1)).toOption.get)

  val NeighborsQuery: NeighborParams =
    NeighborParams(None, Vector("COAUTHORED_WITH", "RESOLVES_TO"), None, Some("1"), None)

  val neighbors: WireExample[NeighborsResponse] = WireExample(
    "graph-neighbors-v1.json",
    graphService().neighbors(StorageFixtures.r(0), NeighborsQuery).toOption.get
  )

  // ---- jobs: the IDs and clock of ServiceFixtures.AsyncWorld (job-route-0001, qry-route-1) ------

  val JobId = "job-route-0001"
  val JobQueryId = "qry-route-1"
  val Created = "2026-11-05T12:00:00Z"
  val Started = "2026-11-05T12:00:01.500Z"

  val queuedJob: QueryJob =
    QueryJob.queued(JobId, JobQueryId, "test-operator", ContentHash.ofText(Question), Created)
  val succeededJob: QueryJob =
    queuedJob.start(Started).progress("audit", Started).succeed(Started)
  val failedJob: QueryJob = queuedJob.start(Started).copy(stage = Some("audit")).fail(
    QueryJobError("INVALID_REQUEST", "the workflow rejected the query", false),
    Started
  )

  val jobReference: WireExample[JobReferenceResponse] =
    WireExample("job-reference-v1.json", QueryService.reference(queuedJob))

  val jobStatus: WireExample[JobStatusResponse] =
    WireExample("job-status-v1.json", JobService.status(succeededJob))

  val jobStatusFailed: WireExample[JobStatusResponse] =
    WireExample("job-status-failed-v1.json", JobService.status(failedJob))

  val jobResult: WireExample[JobResultResponse] = WireExample(
    "job-result-v1.json",
    JobService.result(succeededJob, Some(ServiceFixtures.answerFor(JobQueryId)))
  )

  val jobResultPending: WireExample[JobResultResponse] =
    WireExample("job-result-pending-v1.json", JobService.result(queuedJob, None))

  val health: WireExample[HealthResponse] =
    WireExample("health-v1.json", HealthResponse(HealthResponse.SchemaVersion, "query-api", "UP"))

  val readiness: WireExample[ReadinessResponse] = WireExample(
    "readiness-v1.json",
    ReadinessResponse(
      ReadinessResponse.SchemaVersion,
      "query-api",
      "NOT_READY",
      Vector(CheckStatus("query-audit-store", "UP"), CheckStatus("graph-store", "DOWN"))
    )
  )

  val all: Vector[WireExample[?]] = Vector(
    queryRequest,
    queryRequestAsync,
    queryResponse,
    unsupportedConstraint,
    evidence,
    explain,
    node,
    neighbors,
    jobReference,
    jobStatus,
    jobStatusFailed,
    jobResult,
    jobResultPending,
    health,
    readiness
  )

  def render[A](e: WireExample[A]): String = upickle.default.write(e.value, indent = 2)(e.rw)
}
