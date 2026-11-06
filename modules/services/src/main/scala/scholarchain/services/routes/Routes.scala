package scholarchain.services.routes

import scholarchain.services.api.QueryRequest
import scholarchain.services.app.{
  EvidenceService, ExplainService, GraphService, JobService, NeighborParams, QueryOutcome,
  QueryService
}
import scholarchain.services.auth.Scope
import scholarchain.services.http.{
  ApiError, ApiResponse, ErrorCode, JsonBody, Method, RequestContext, Route
}
import scholarchain.services.ops.{Health, Metrics}
import scholarchain.services.resilience.CircuitBreaker

/**
 * The route tables. Routes are thin: they read path, query, header, and body inputs, call one
 * application service method, and render its result; validation, storage reads, and the workflow
 * live in the application services.
 */
object Routes {

  /** The authenticated principal of a scoped route (the pipeline guarantees one). */
  def principal(ctx: RequestContext): Either[ApiError, String] =
    ctx.principal.map(_.id).toRight(
      ApiError(ErrorCode.Unauthenticated, "a valid bearer API key is required")
    )
}

object QueryRoutes {
  def apply(service: QueryService): Vector[Route] = Vector(
    Route(Method.Post, "/v1/query", Some(Scope.QueryWrite)) { (req, ctx) =>
      for {
        principal <- Routes.principal(ctx)
        body <- JsonBody.decode[QueryRequest](req, QueryRequest.shapeErrors)
        out <- service.submit(principal, body, req.header("idempotency-key"))
      } yield {
        val (response, replayed) = out match {
          case QueryOutcome.Answered(r, replay) => (JsonBody.ok(200, r), replay)
          case QueryOutcome.Queued(ref, replay) =>
            (JsonBody.ok(202, ref).withHeader("Location", ref.links.job), replay)
        }
        if (replayed) response.withHeader("Idempotent-Replayed", "true") else response
      }
    }
  )
}

/** Jobs API routes: job status and job result, visible only to the submitting principal. */
object JobsRoutes {
  def apply(service: JobService): Vector[Route] = Vector(
    Route(Method.Get, "/v1/jobs/{jobId}", Some(Scope.JobsRead)) { (_, ctx) =>
      for {
        principal <- Routes.principal(ctx)
        out <- service.status(principal, ctx.pathParams("jobId"))
      } yield JsonBody.ok(200, out)
    },
    Route(Method.Get, "/v1/jobs/{jobId}/result", Some(Scope.JobsRead)) { (_, ctx) =>
      for {
        principal <- Routes.principal(ctx)
        out <- service.result(principal, ctx.pathParams("jobId"))
      } yield {
        val r = JsonBody.ok(out.status, out.body)
        if (out.status == 202) r.withHeader("Retry-After", "1") else r
      }
    }
  )
}

/**
 * Evidence route: evidence is shared, but the `queryId` scope reads the query's audit, so it is
 * resolved only for the principal recorded on that audit (see [[EvidenceService]]).
 */
object EvidenceRoutes {
  def apply(service: EvidenceService): Vector[Route] = Vector(
    Route(Method.Get, "/v1/evidence/{evidenceId}", Some(Scope.EvidenceRead)) { (_, ctx) =>
      for {
        principal <- Routes.principal(ctx)
        bundleId <- ctx.queryParam("bundleId")
        queryId <- ctx.queryParam("queryId")
        out <- service.get(principal, ctx.pathParams("evidenceId"), bundleId, queryId)
      } yield JsonBody.ok(200, out)
    }
  )
}

object GraphRoutes {
  def apply(service: GraphService): Vector[Route] = Vector(
    Route(Method.Get, "/v1/graph/nodes/{nodeId}", Some(Scope.GraphRead)) { (_, ctx) =>
      service.node(ctx.pathParams("nodeId")).map(JsonBody.ok(200, _))
    },
    Route(Method.Get, "/v1/graph/nodes/{nodeId}/neighbors", Some(Scope.GraphRead)) { (_, ctx) =>
      for {
        window <- ctx.queryParam("window")
        depth <- ctx.queryParam("depth")
        pageSize <- ctx.queryParam("pageSize")
        cursor <- ctx.queryParam("cursor")
        out <- service.neighbors(
          ctx.pathParams("nodeId"),
          NeighborParams(
            window,
            ctx.query.getOrElse("edgeType", Vector.empty),
            depth,
            pageSize,
            cursor
          )
        )
      } yield JsonBody.ok(200, out)
    }
  )
}

/** Explain route: an audit is visible only to the principal recorded on it. */
object ExplainRoutes {
  def apply(service: ExplainService): Vector[Route] = Vector(
    Route(Method.Get, "/v1/explain/{queryId}", Some(Scope.ExplainRead)) { (_, ctx) =>
      for {
        principal <- Routes.principal(ctx)
        out <- service.explain(principal, ctx.pathParams("queryId"))
      } yield JsonBody.ok(200, out)
    }
  )
}

/**
 * Operations routes of every service. `/healthz` and `/readyz` are unauthenticated (load balancer
 * and container health checks cannot send credentials) and expose only fixed status words and check
 * names. `/metrics` requires the `metrics:read` scope and is present only when the deployment
 * enables it.
 */
object OpsRoutes {
  def apply(
      health: Health,
      metrics: Metrics,
      breakers: Vector[CircuitBreaker],
      metricsEnabled: Boolean
  ): Vector[Route] =
    Vector(
      Route(Method.Get, "/healthz", None)((_, _) => Right(JsonBody.ok(200, health.liveness))),
      Route(Method.Get, "/readyz", None) { (_, _) =>
        val r = health.readiness
        Right(JsonBody.ok(if (r.status == "READY") 200 else 503, r))
      }
    ) ++
      (if (metricsEnabled)
         Vector(Route(Method.Get, "/metrics", Some(Scope.MetricsRead)) { (_, _) =>
           Right(ApiResponse(
             200,
             metrics.render(breakers.map(b => b.name -> b.state.gauge)),
             ApiResponse.PrometheusType
           ))
         })
       else Vector.empty)
}
