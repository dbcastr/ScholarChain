package scholarchain.services.runtime

import scholarchain.services.auth.Authenticator
import scholarchain.services.http.{HttpPipeline, LogSink, RequestIdSource, Route, Router}
import scholarchain.services.ops.{Health, Metrics}
import scholarchain.services.resilience.CircuitBreaker
import scholarchain.services.routes.{
  EvidenceRoutes, ExplainRoutes, GraphRoutes, JobsRoutes, OpsRoutes, QueryRoutes
}
import scholarchain.services.app.{
  EvidenceService, ExplainService, GraphService, JobService, QueryService
}

/**
 * The independently deployable services. All run from the one service image; each has its own main
 * class (ECS task definition command), listener, worker pool, time limits, circuit breakers, health
 * and readiness, so a slow Graph-RAG query never queues behind or in front of an evidence lookup.
 */
enum ServiceKind(val id: String) {
  case QueryApi extends ServiceKind("query-api")
  case JobsApi extends ServiceKind("jobs-api")
  case EvidenceApi extends ServiceKind("evidence-api")
  case GraphApi extends ServiceKind("graph-api")
  case ExplainApi extends ServiceKind("explain-api")
}

/** The application service of one kind; each kind's routes need exactly its own service. */
enum ApiBackend(val kind: ServiceKind) {
  case Query(service: QueryService) extends ApiBackend(ServiceKind.QueryApi)
  case Jobs(service: JobService) extends ApiBackend(ServiceKind.JobsApi)
  case Evidence(service: EvidenceService) extends ApiBackend(ServiceKind.EvidenceApi)
  case Graph(service: GraphService) extends ApiBackend(ServiceKind.GraphApi)
  case Explain(service: ExplainService) extends ApiBackend(ServiceKind.ExplainApi)
}

/** Composes one service's pipeline: its API routes plus the shared operations routes. */
object ApiAssembly {

  def apiRoutes(backend: ApiBackend): Vector[Route] = backend match {
    case ApiBackend.Query(s) => QueryRoutes(s)
    case ApiBackend.Jobs(s) => JobsRoutes(s)
    case ApiBackend.Evidence(s) => EvidenceRoutes(s)
    case ApiBackend.Graph(s) => GraphRoutes(s)
    case ApiBackend.Explain(s) => ExplainRoutes(s)
  }

  def pipeline(
      backend: ApiBackend,
      health: Health,
      metrics: Metrics,
      breakers: Vector[CircuitBreaker],
      authenticator: Authenticator,
      log: LogSink,
      ids: RequestIdSource,
      metricsEnabled: Boolean
  ): HttpPipeline =
    new HttpPipeline(
      backend.kind.id,
      new Router(apiRoutes(backend) ++ OpsRoutes(health, metrics, breakers, metricsEnabled)),
      authenticator,
      metrics,
      ids,
      log
    )
}
