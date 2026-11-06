package scholarchain.services.http

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** The HTTP methods the services route. Anything else is METHOD_NOT_ALLOWED. */
enum Method(val wire: String) {
  case Get extends Method("GET")
  case Post extends Method("POST")
}

object Method {
  def fromWire(s: String): Option[Method] = Method.values.find(_.wire == s)
}

/**
 * One HTTP request, independent of the server implementation, so routes and the pipeline are tested
 * without sockets. Header names are lower-cased; only the first value of each header is kept.
 * `rawPath` and `rawQuery` are the undecoded request-target parts.
 */
final case class ApiRequest(
    method: String,
    rawPath: String,
    rawQuery: Option[String],
    headers: Map[String, String],
    body: Array[Byte]
) {
  def header(name: String): Option[String] = headers.get(name.toLowerCase(java.util.Locale.ROOT))
  def bodyText: String = new String(body, StandardCharsets.UTF_8)
}

object ApiRequest {
  def apply(method: String, target: String, headers: Map[String, String], body: String)
      : ApiRequest = {
    val (p, q) = target.indexOf('?') match {
      case -1 => (target, None)
      case i => (target.substring(0, i), Some(target.substring(i + 1)))
    }
    ApiRequest(
      method,
      p,
      q,
      headers.map { case (k, v) => k.toLowerCase(java.util.Locale.ROOT) -> v },
      body.getBytes(StandardCharsets.UTF_8)
    )
  }
}

/** One HTTP response: status, extra headers, and a JSON (or text) body. */
final case class ApiResponse(
    status: Int,
    body: String,
    contentType: String = ApiResponse.JsonType,
    headers: Vector[(String, String)] = Vector.empty
) {
  def withHeader(name: String, value: String): ApiResponse =
    copy(headers = headers.filterNot(_._1.equalsIgnoreCase(name)) :+ (name -> value))
}

object ApiResponse {
  val JsonType = "application/json; charset=utf-8"
  val PrometheusType = "text/plain; version=0.0.4; charset=utf-8"

  def json(status: Int, body: String): ApiResponse = ApiResponse(status, body)
}

/**
 * Bounded parsing of the request target. Paths are split on `/` before percent-decoding, so an
 * encoded slash (`%2F`, as in DOI work IDs) stays inside its segment. Decoded segments and
 * parameter values must not contain control characters.
 */
object Target {
  val MaxPathLength = 2048
  val MaxQueryLength = 4096
  val MaxQueryParameters = 32

  private def decode(s: String): Either[String, String] =
    try {
      val d = URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8)
      if (d.exists(Character.isISOControl)) Left("control characters are not allowed")
      else Right(d)
    } catch { case _: IllegalArgumentException => Left("malformed percent-encoding") }

  /** Decoded path segments (no empty segments; a trailing slash is not significant). */
  def segments(rawPath: String): Either[String, Vector[String]] =
    if (rawPath == null || !rawPath.startsWith("/")) Left("the path must start with /")
    else if (rawPath.length > MaxPathLength) Left(s"the path exceeds $MaxPathLength characters")
    else {
      val raw = rawPath.split('/').toVector.filter(_.nonEmpty)
      val decoded = raw.map(decode)
      decoded.collectFirst { case Left(e) => e }.toLeft(decoded.collect { case Right(s) => s })
    }

  /** Query parameters; a repeated name keeps every value in order. */
  def query(rawQuery: Option[String]): Either[String, Map[String, Vector[String]]] =
    rawQuery.filter(_.nonEmpty) match {
      case None => Right(Map.empty)
      case Some(q) if q.length > MaxQueryLength =>
        Left(s"the query string exceeds $MaxQueryLength characters")
      case Some(q) =>
        val pairs = q.split('&').toVector.filter(_.nonEmpty)
        if (pairs.size > MaxQueryParameters)
          Left(s"more than $MaxQueryParameters query parameters")
        else {
          val decoded = pairs.map { p =>
            val i = p.indexOf('=')
            val (k, v) = if (i < 0) (p, "") else (p.substring(0, i), p.substring(i + 1))
            for { dk <- decode(k); dv <- decode(v) } yield dk -> dv
          }
          decoded.collectFirst { case Left(e) => e }.toLeft(
            decoded.collect { case Right(kv) => kv }.groupMap(_._1)(_._2)
          )
        }
    }
}
