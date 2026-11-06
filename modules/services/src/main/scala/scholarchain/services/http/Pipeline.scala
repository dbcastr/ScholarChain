package scholarchain.services.http

import scala.util.control.NonFatal

import scholarchain.services.auth.Authenticator
import scholarchain.services.ops.Metrics

/** Where structured log lines go (one JSON object per line). Tests capture them. */
trait LogSink {
  def info(line: String): Unit
  def warn(line: String): Unit
}

object LogSink {

  /** SLF4J, logger `scholarchain.services.<name>`; the logback layout prints the message only. */
  def slf4j(name: String): LogSink = new LogSink {
    private val log = org.slf4j.LoggerFactory.getLogger(s"scholarchain.services.$name")
    def info(line: String): Unit = log.info(line)
    def warn(line: String): Unit = log.warn(line)
  }
}

/**
 * The request pipeline every service shares, independent of the HTTP server:
 *
 *   1. request and trace IDs ([[RequestIdSource]]);
 *   2. target parsing and routing (404 NOT_FOUND, 405 METHOD_NOT_ALLOWED with `Allow`);
 *   3. authentication and authorization for every route that names a scope (401 UNAUTHENTICATED
 *      with `WWW-Authenticate: Bearer`, 403 FORBIDDEN);
 *   4. the route's thin handler; an exception becomes 500 INTERNAL (its message is not returned);
 *   5. response headers: `X-Request-Id`, `X-Trace-Id`, `Cache-Control: no-store`,
 *      `X-Content-Type-Options: nosniff`;
 *   6. one structured access-log line and the request metrics.
 *
 * The access log holds the service, IDs, method, route template, status, error code, latency, and
 * the principal ID. It never holds headers (so no `Authorization` or `Idempotency-Key`), query
 * values, request bodies, or exception messages.
 */
final class HttpPipeline(
    val service: String,
    router: Router,
    authenticator: Authenticator,
    metrics: Metrics,
    ids: RequestIdSource,
    log: LogSink,
    nanoTime: () => Long = () => System.nanoTime()
) {

  def table: Vector[String] = router.table

  def handle(req: ApiRequest): ApiResponse = {
    val started = nanoTime()
    val rid = ids.of(req.header)
    val (routeLabel, principal, outcome) = route(req, rid)
    finish(req.method, routeLabel, rid, outcome, principal, started)
  }

  private def guarded(
      rid: RequestIds
  )(run: => Either[ApiError, ApiResponse]): Either[ApiError, ApiResponse] =
    try run
    catch {
      case NonFatal(e) =>
        log.warn(HttpPipeline.line(
          "handler_exception",
          service,
          rid,
          Vector("exception" -> ujson.Str(e.getClass.getName))
        ))
        Left(ApiError(ErrorCode.Internal, "the request failed unexpectedly"))
    }

  /**
   * A request refused before routing (by the server adapter: overload, oversized body). It still
   * gets IDs, an error body, a log line, and metrics.
   */
  def reject(req: ApiRequest, error: ApiError, principalId: Option[String] = None): ApiResponse = {
    val started = nanoTime()
    finish(req.method, "rejected", ids.of(req.header), Left(error), principalId, started)
  }

  private def route(
      req: ApiRequest,
      rid: RequestIds
  ): (String, Option[String], Either[ApiError, ApiResponse]) =
    (for {
      path <- Target.segments(req.rawPath)
      query <- Target.query(req.rawQuery)
    } yield (path, query)) match {
      case Left(problem) =>
        (
          "unmatched",
          None,
          Left(ApiError.invalid("the request target is malformed", ErrorDetail("target", problem)))
        )
      case Right((path, query)) =>
        router.find(req.method, path) match {
          case RouteMatch.NoRoute =>
            ("unmatched", None, Left(ApiError.notFound("no resource matches the request path")))
          case RouteMatch.WrongMethod(allowed) =>
            (
              "unmatched",
              None,
              Right(
                errorResponse(
                  ApiError(
                    ErrorCode.MethodNotAllowed,
                    "the method is not allowed on this resource"
                  ),
                  rid
                ).withHeader("Allow", allowed.map(_.wire).mkString(", "))
              )
            )
          case RouteMatch.Found(r, params) =>
            val label = r.path.template
            val authorized = r.scope match {
              case None => Right(None)
              case Some(scope) =>
                authenticator.authenticate(req.header("authorization")) match {
                  case Left(_) =>
                    Left(ApiError(ErrorCode.Unauthenticated, "a valid bearer API key is required"))
                  case Right(p) if !p.scopes.contains(scope) =>
                    Left(ApiError(
                      ErrorCode.Forbidden,
                      "the API key does not grant the scope this resource requires",
                      Vector(ErrorDetail("scope", scope.wire))
                    ))
                  case Right(p) => Right(Some(p))
                }
            }
            authorized match {
              case Left(e) => (label, None, Left(e))
              case Right(principal) =>
                (
                  label,
                  principal.map(_.id),
                  guarded(rid)(r.handler(req, RequestContext(rid, principal, params, query)))
                )
            }
        }
    }

  private def errorResponse(e: ApiError, rid: RequestIds): ApiResponse = {
    val base = ApiResponse.json(
      e.code.status,
      upickle.default.write(ErrorResponse.of(e, rid.requestId, rid.traceId))
    )
    e.code match {
      case ErrorCode.Unauthenticated =>
        base.withHeader("WWW-Authenticate", "Bearer realm=\"scholarchain\"")
      case ErrorCode.Overloaded | ErrorCode.CircuitOpen | ErrorCode.NotReady |
          ErrorCode.IdempotencyInProgress =>
        base.withHeader("Retry-After", "1")
      case _ => base
    }
  }

  private def finish(
      method: String,
      routeLabel: String,
      rid: RequestIds,
      outcome: Either[ApiError, ApiResponse],
      principalId: Option[String],
      started: Long
  ): ApiResponse = {
    val response = outcome.fold(errorResponse(_, rid), identity)
      .withHeader("X-Request-Id", rid.requestId)
      .withHeader("X-Trace-Id", rid.traceId)
      .withHeader("Cache-Control", "no-store")
      .withHeader("X-Content-Type-Options", "nosniff")
    val latencyMs = math.max(0L, (nanoTime() - started) / 1000000L)
    val safeMethod = Method.fromWire(method).map(_.wire).getOrElse("OTHER")
    metrics.recordRequest(routeLabel, safeMethod, response.status, latencyMs)
    val fields = Vector(
      "method" -> ujson.Str(safeMethod),
      "route" -> ujson.Str(routeLabel),
      "status" -> ujson.Num(response.status.toDouble),
      "latencyMs" -> ujson.Num(latencyMs.toDouble)
    ) ++ outcome.left.toOption.map(e => "errorCode" -> ujson.Str(e.code.wire)) ++
      principalId.map(p => "principal" -> ujson.Str(p))
    log.info(HttpPipeline.line("request", service, rid, fields))
    response
  }
}

object HttpPipeline {

  /** One structured log line. Values are JSON-escaped, so no field can break the line. */
  def line(event: String, service: String, rid: RequestIds, fields: Vector[(String, ujson.Value)])
      : String =
    ujson.write(ujson.Obj.from(
      Vector(
        "event" -> ujson.Str(event),
        "service" -> ujson.Str(service),
        "requestId" -> ujson.Str(rid.requestId),
        "traceId" -> ujson.Str(rid.traceId)
      ) ++ fields
    ))
}
