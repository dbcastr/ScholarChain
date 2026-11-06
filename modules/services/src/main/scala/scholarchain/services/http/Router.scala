package scholarchain.services.http

import scholarchain.services.auth.{Principal, Scope}

/** What a handler receives besides the request: IDs, the caller, path and query parameters. */
final case class RequestContext(
    ids: RequestIds,
    principal: Option[Principal],
    pathParams: Map[String, String],
    query: Map[String, Vector[String]]
) {

  /** The single value of a query parameter; a repeated parameter is a client error. */
  def queryParam(name: String): Either[ApiError, Option[String]] =
    query.get(name) match {
      case None => Right(None)
      case Some(Vector(v)) => Right(Some(v))
      case Some(_) =>
        Left(ApiError.invalid("a query parameter is repeated", ErrorDetail(name, "repeated")))
    }
}

/** A path template such as `/v1/evidence/{evidenceId}`: literal segments and named parameters. */
final case class PathTemplate(template: String) {
  val segments: Vector[Either[String, String]] =
    template.split('/').toVector.filter(_.nonEmpty).map { s =>
      if (s.startsWith("{") && s.endsWith("}")) Right(s.substring(1, s.length - 1)) else Left(s)
    }

  def matches(path: Vector[String]): Option[Map[String, String]] =
    if (path.size != segments.size) None
    else {
      val pairs = segments.zip(path)
      if (pairs.forall { case (Left(lit), p) => lit == p; case (Right(_), p) => p.nonEmpty })
        Some(pairs.collect { case (Right(name), p) => name -> p }.toMap)
      else None
    }
}

/**
 * One route: method, path template, the scope it requires (`None` only for the unauthenticated
 * health and readiness probes), and a thin handler that parses, calls one application service, and
 * maps the result.
 */
final case class Route(
    method: Method,
    path: PathTemplate,
    scope: Option[Scope],
    handler: (ApiRequest, RequestContext) => Either[ApiError, ApiResponse]
)

object Route {
  def apply(
      method: Method,
      template: String,
      scope: Option[Scope]
  )(handler: (ApiRequest, RequestContext) => Either[ApiError, ApiResponse]): Route =
    Route(method, PathTemplate(template), scope, handler)
}

/** The outcome of matching a request target against the route table. */
enum RouteMatch {
  case Found(route: Route, params: Map[String, String])
  case WrongMethod(allowed: Vector[Method])
  case NoRoute
}

final class Router(val routes: Vector[Route]) {
  require(
    routes.map(r => (r.method, r.path.template)).distinct.size == routes.size,
    "duplicate route"
  )

  def find(method: String, path: Vector[String]): RouteMatch = {
    val byPath = routes.flatMap(r => r.path.matches(path).map(r -> _))
    if (byPath.isEmpty) RouteMatch.NoRoute
    else
      byPath.find(_._1.method.wire == method) match {
        case Some((r, ps)) => RouteMatch.Found(r, ps)
        case None => RouteMatch.WrongMethod(byPath.map(_._1.method).distinct)
      }
  }

  /** `METHOD template` per route, for the route table report and tests. */
  def table: Vector[String] = routes.map(r => s"${r.method.wire} ${r.path.template}")
}
