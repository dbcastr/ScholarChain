package scholarchain.services.http

import java.security.SecureRandom
import java.util.HexFormat

/** The identifiers every request carries through logs, responses, and error bodies. */
final case class RequestIds(requestId: String, traceId: String)

/**
 * Request and trace IDs.
 *   - Request ID: the client's `X-Request-Id` when it matches `[A-Za-z0-9][A-Za-z0-9._:-]{0,127}`
 *     (so it can never inject into a log line), otherwise a generated `req-<32 hex>`.
 *   - Trace ID: the `Root` of an AWS `X-Amzn-Trace-Id` header (`1-<8 hex>-<24 hex>`, as set by an
 *     Application Load Balancer), else the trace ID of a W3C `traceparent` header (`<32 hex>`),
 *     else a generated X-Ray-format ID `1-<epoch seconds, 8 hex>-<24 hex>`.
 * Both are echoed in the `X-Request-Id` and `X-Trace-Id` response headers and in every error body.
 */
final class RequestIdSource(random: java.util.Random, nowSeconds: () => Long) {
  private val hex = HexFormat.of()

  private def randomHex(bytes: Int): String = {
    val b = new Array[Byte](bytes)
    random.nextBytes(b)
    hex.formatHex(b)
  }

  def of(headers: String => Option[String]): RequestIds =
    RequestIds(
      headers("x-request-id").map(_.trim).filter(RequestIdSource.isClientRequestId)
        .getOrElse("req-" + randomHex(16)),
      headers("x-amzn-trace-id").flatMap(RequestIdSource.amznRoot)
        .orElse(headers("traceparent").flatMap(RequestIdSource.w3cTraceId))
        .getOrElse(f"1-${nowSeconds() & 0xffffffffL}%08x-${randomHex(12)}")
    )
}

object RequestIdSource {
  private val ClientRequestId = """[A-Za-z0-9][A-Za-z0-9._:-]{0,127}""".r
  private val AmznRoot = """1-[0-9a-f]{8}-[0-9a-f]{24}""".r
  private val TraceParent = """00-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}""".r

  def isClientRequestId(s: String): Boolean = ClientRequestId.pattern.matcher(s).matches()

  def amznRoot(header: String): Option[String] =
    header.split(';').toVector.map(_.trim).collectFirst {
      case kv if kv.startsWith("Root=") && AmznRoot.pattern.matcher(kv.drop(5)).matches() =>
        kv.drop(5)
    }

  def w3cTraceId(header: String): Option[String] =
    header.trim match {
      case TraceParent(id) if id != "0" * 32 => Some(id)
      case _ => None
    }

  def system: RequestIdSource =
    new RequestIdSource(new SecureRandom(), () => System.currentTimeMillis() / 1000L)
}
