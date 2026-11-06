package scholarchain.services.auth

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat

/** Authorization scopes. Each route names the one scope it requires. */
enum Scope(val wire: String) {
  case QueryWrite extends Scope("query:write")
  case JobsRead extends Scope("jobs:read")
  case EvidenceRead extends Scope("evidence:read")
  case GraphRead extends Scope("graph:read")
  case ExplainRead extends Scope("explain:read")
  case MetricsRead extends Scope("metrics:read")
}

object Scope {
  def fromWire(s: String): Option[Scope] = Scope.values.find(_.wire == s)
}

/** An authenticated caller: a stable principal ID (safe to log) and its granted scopes. */
final case class Principal(id: String, scopes: Set[Scope])

/** Why a request is not authenticated or not authorized. Never echoes the presented credential. */
enum AuthFailure {
  case Missing, Malformed, Unknown
}

/** Authenticates the `Authorization` header value (if any). */
trait Authenticator {
  def authenticate(authorization: Option[String]): Either[AuthFailure, Principal]
}

/** One accepted API key: the principal, the SHA-256 (lowercase hex) of the key, and its scopes. */
final case class ApiKeyEntry(principalId: String, sha256: String, scopes: Set[Scope])

/**
 * Bearer API-key authentication (`Authorization: Bearer <key>`), the course deployment's method:
 * clients are a small set of known callers (the demo client, smoke tests, operators) behind an
 * HTTPS Application Load Balancer.
 *
 *   - Only SHA-256 digests of keys are held; a presented key is hashed and compared with every
 *     entry using a constant-time comparison (`MessageDigest.isEqual`) without early exit.
 *   - A key is 32..512 characters of the RFC 6750 b64token alphabet; anything else is MALFORMED and
 *     is never hashed, logged, or echoed.
 *   - The entries come from an `api-keys-v1` document ([[ApiKeyDocument]]) that the runtime
 *     receives from AWS Secrets Manager; tests build entries directly.
 */
final class ApiKeyAuthenticator private (entries: Vector[ApiKeyEntry]) extends Authenticator {
  private val digests: Vector[(Array[Byte], ApiKeyEntry)] =
    entries.map(e => HexFormat.of().parseHex(e.sha256) -> e)

  def authenticate(authorization: Option[String]): Either[AuthFailure, Principal] =
    authorization.map(_.trim).filter(_.nonEmpty) match {
      case None => Left(AuthFailure.Missing)
      case Some(h) =>
        val i = h.indexOf(' ')
        if (i <= 0 || !h.substring(0, i).equalsIgnoreCase("Bearer")) Left(AuthFailure.Malformed)
        else {
          val token = h.substring(i + 1).trim
          if (!ApiKeys.isWellFormedKey(token)) Left(AuthFailure.Malformed)
          else {
            val presented = ApiKeys.digest(token)
            var found: Option[ApiKeyEntry] = None
            digests.foreach { case (d, e) =>
              if (MessageDigest.isEqual(d, presented) && found.isEmpty) found = Some(e)
            }
            found.map(e => Principal(e.principalId, e.scopes)).toRight(AuthFailure.Unknown)
          }
        }
    }
}

object ApiKeyAuthenticator {
  def of(entries: Vector[ApiKeyEntry]): Either[String, ApiKeyAuthenticator] =
    ApiKeys.check(entries).map(_ => new ApiKeyAuthenticator(entries))
}

object ApiKeys {
  val MinKeyLength = 32
  val MaxKeyLength = 512
  val MaxEntries = 100
  private val KeyGrammar = """[A-Za-z0-9._~+/=-]+""".r
  private val Sha256Hex = """[0-9a-f]{64}""".r

  def isWellFormedKey(token: String): Boolean =
    token.length >= MinKeyLength && token.length <= MaxKeyLength &&
      KeyGrammar.pattern.matcher(token).matches()

  def digest(token: String): Array[Byte] =
    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8))

  def digestHex(token: String): String = HexFormat.of().formatHex(digest(token))

  /** The `core` principal ID grammar ([[scholarchain.core.ids.PrincipalId]]). */
  def isPrincipalId(s: String): Boolean = scholarchain.core.ids.PrincipalId.isValid(s)

  def check(entries: Vector[ApiKeyEntry]): Either[String, Unit] =
    if (entries.isEmpty) Left("at least one API key entry is required")
    else if (entries.size > MaxEntries) Left(s"at most $MaxEntries API key entries")
    else if (entries.exists(e => !isPrincipalId(e.principalId)))
      Left("principal IDs match [a-z0-9][a-z0-9-]{0,63}")
    else if (
      entries.exists(e => e.sha256 == null || !Sha256Hex.pattern.matcher(e.sha256).matches())
    )
      Left("key digests are 64 lowercase hex characters")
    else if (entries.map(_.sha256).distinct.size != entries.size)
      Left("key digests must be distinct")
    else if (entries.exists(_.scopes.isEmpty)) Left("every key grants at least one scope")
    else Right(())
}

/**
 * The `api-keys-v1` document: the value of the API-key secret in AWS Secrets Manager.
 * {{{
 * {"schemaVersion":"api-keys-v1",
 *  "keys":[{"principalId":"demo-client","sha256":"<64 hex>","scopes":["query:write"]}]}
 * }}}
 * It holds digests only, never keys. Parse errors describe the position of the problem but never
 * echo any value of the document.
 */
object ApiKeyDocument {
  val SchemaVersion = "api-keys-v1"

  def parse(json: String): Either[String, Vector[ApiKeyEntry]] =
    try {
      val root = ujson.read(json).obj
      if (root.keySet != Set("schemaVersion", "keys"))
        Left("the document has exactly the keys schemaVersion and keys")
      else if (root("schemaVersion").strOpt.forall(_ != SchemaVersion))
        Left(s"schemaVersion must be $SchemaVersion")
      else {
        val parsed = root("keys").arr.toVector.zipWithIndex.map { case (k, i) =>
          val o = k.obj
          if (o.keySet != Set("principalId", "sha256", "scopes"))
            Left(s"keys[$i] has exactly principalId, sha256 and scopes")
          else {
            val scopes = o("scopes").arr.toVector.map(s => s.strOpt.flatMap(Scope.fromWire))
            if (scopes.exists(_.isEmpty)) Left(s"keys[$i].scopes has an unknown scope")
            else
              (o("principalId").strOpt, o("sha256").strOpt) match {
                case (Some(p), Some(h)) => Right(ApiKeyEntry(p, h, scopes.flatten.toSet))
                case _ => Left(s"keys[$i] principalId and sha256 are strings")
              }
          }
        }
        parsed.collectFirst { case Left(e) => e }.toLeft(parsed.collect { case Right(e) => e })
          .flatMap(es => ApiKeys.check(es).map(_ => es))
      }
    } catch {
      case scala.util.control.NonFatal(_) =>
        Left("the API key document is not valid api-keys-v1 JSON")
    }
}
