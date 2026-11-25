package scholarchain.core.config

import java.net.{URI, URISyntaxException}

import scholarchain.core.model.WireValue

import Collect.*

/**
 * The embedding provider of one deployment (`models.embeddingProvider`). Exactly one provider is
 * active per deployment: pipeline embedding and query-time embedding read the same configuration,
 * so vectors of one provider are never searched with query vectors of the other. There is no
 * default provider.
 */
sealed abstract class EmbeddingProvider(val wire: String)
    extends WireValue
    with Product
    with Serializable
object EmbeddingProvider {

  /** Amazon Bedrock (Titan Text Embeddings V2 today), called with the AWS SDK. */
  case object Bedrock extends EmbeddingProvider("bedrock")

  /** The Voyage AI embeddings API (voyage-4-lite today), called over HTTPS. */
  case object Voyage extends EmbeddingProvider("voyage")

  val values: Vector[EmbeddingProvider] = Vector(Bedrock, Voyage)
  def fromWire(s: String): Option[EmbeddingProvider] = values.find(_.wire == s)
}

private[config] object ProviderSection {

  /** The section at `path` exists and is a mapping; one error otherwise. */
  def present(doc: ConfigDocument, path: String): R[Unit] =
    doc.lookup(path) match {
      case Some(_: ConfigValue.Mapping) => Right(())
      case Some(_) => Left(Vector(ConfigError(path, "expected a mapping")))
      case None => Left(Vector(ConfigError(path, "required key is missing")))
    }
}

/** The settings of the active embedding provider; see [[ModelsConfig]]. */
sealed trait EmbeddingProviderConfig extends Product with Serializable {
  def provider: EmbeddingProvider
}

/**
 * `models.bedrock`: settings of the Bedrock embedding path. Every key is required when the section
 * is read; unknown keys are rejected.
 *   - `embeddingRequestsPerMinute` in 1..[[BedrockEmbeddingConfig.MaxEmbeddingRequestsPerMinute]]:
 *     the request rate the embedding client paces itself to, across the whole worker (all
 *     concurrent calls together). It must sit at or below the account's Bedrock on-demand quota for
 *     the model (Titan Text Embeddings V2: 60 requests per minute, quota L-26C560CE, not
 *     adjustable). The upper bound is a sanity check, not a quota.
 */
final case class BedrockEmbeddingConfig(embeddingRequestsPerMinute: Int)
    extends EmbeddingProviderConfig {
  def provider: EmbeddingProvider = EmbeddingProvider.Bedrock
}
object BedrockEmbeddingConfig {
  val Section = "models.bedrock"
  val Keys: Vector[String] = Vector("embeddingRequestsPerMinute")
  val MaxEmbeddingRequestsPerMinute = 6000

  def from(doc: ConfigDocument): R[BedrockEmbeddingConfig] =
    ProviderSection.present(doc, Section).flatMap { _ =>
      val p = Section
      val keys = noExtraKeys(doc, p, Keys)
      val rpm =
        intInRange(doc, s"$p.embeddingRequestsPerMinute", 1, MaxEmbeddingRequestsPerMinute)
      build(keys, rpm)(BedrockEmbeddingConfig(get(rpm)))
    }
}

/**
 * `models.voyage`: settings of the Voyage AI embedding path. Every key is required when the section
 * is read; unknown keys are rejected (so a misplaced `apiKey` key is refused, never read).
 *   - `apiBaseUrl`: the API base URL, for example `https://api.voyageai.com/v1`. A literal or one
 *     `${SCHOLARCHAIN_...}` placeholder. It must be an absolute `https` URL with a host, no user
 *     information, query or fragment, a path that is empty or starts with `/`, no trailing `/`
 *     (clients append `/embeddings`), and no whitespace; at most 2048 characters.
 *   - `apiKeySecretArn`: exactly one `${SCHOLARCHAIN_...}` placeholder (it names an account). The
 *     resolved value must be an AWS Secrets Manager secret ARN
 *     `arn:<partition>:secretsmanager:<region>:<12-digit account>:secret:<name>`. **It is a
 *     reference, never the API key.** A value that is not such an ARN is refused, and so is an ARN
 *     whose secret name contains a credential-shaped token (24 or more characters mixing upper
 *     case, lower case and digits). The API key value lives only in Secrets Manager.
 *   - `maxTextsPerRequest` in 1..1000: texts per embeddings request (the Voyage per-request limit).
 *   - `maxTokensPerRequest` in 1..1000000: tokens per embeddings request (the Voyage per-request
 *     limit); it must not exceed `tokensPerMinute`.
 *   - `requestsPerMinute` in 1..[[VoyageEmbeddingConfig.MaxRequestsPerMinute]] and
 *     `tokensPerMinute` in 1..[[VoyageEmbeddingConfig.MaxTokensPerMinute]]: the rates the client
 *     paces itself to, across the whole worker. The upper bounds are three times the voyage-4-lite
 *     Tier 1 limits (2,000 requests and 16M tokens per minute, Voyage documentation read
 *     2026-11-24): sanity checks only. Deployed values must sit below the account's actual tier.
 *   - `requestTimeoutSeconds` in 1..[[VoyageEmbeddingConfig.MaxRequestTimeoutSeconds]]: the bound
 *     on one HTTP request.
 */
final case class VoyageEmbeddingConfig(
    apiBaseUrl: String,
    apiKeySecretArn: String,
    maxTextsPerRequest: Int,
    maxTokensPerRequest: Int,
    requestsPerMinute: Int,
    tokensPerMinute: Int,
    requestTimeoutSeconds: Int
) extends EmbeddingProviderConfig {
  def provider: EmbeddingProvider = EmbeddingProvider.Voyage

  /** The 12-digit account ID inside [[apiKeySecretArn]]. */
  def secretAccountId: String = apiKeySecretArn.split(':')(4)

  /** The Region inside [[apiKeySecretArn]]. */
  def secretRegion: String = apiKeySecretArn.split(':')(3)
}
object VoyageEmbeddingConfig {
  val Section = "models.voyage"
  val Keys: Vector[String] = Vector(
    "apiBaseUrl",
    "apiKeySecretArn",
    "maxTextsPerRequest",
    "maxTokensPerRequest",
    "requestsPerMinute",
    "tokensPerMinute",
    "requestTimeoutSeconds"
  )
  val MaxTextsPerRequest = 1000
  val MaxTokensPerRequest = 1000000
  val MaxRequestsPerMinute = 6000
  val MaxTokensPerMinute = 48000000
  val MaxRequestTimeoutSeconds = 300
  val MaxApiBaseUrlLength = 2048

  /** Voyage `output_dimension` values (voyage-4 family); per-model support is checked in rag. */
  val OutputDimensions: Set[Int] = Set(256, 512, 1024, 2048)

  /** A Secrets Manager secret ARN; matched against the whole resolved value. */
  val SecretArnPattern: scala.util.matching.Regex =
    ("""arn:aws(-[a-z]+)*:secretsmanager:[a-z]{2,}(-[a-z]+)*-[0-9]{1,2}:[0-9]{12}:""" +
      """secret:[A-Za-z0-9/_+=.@-]{1,512}""").r

  /**
   * True for a well-formed Secrets Manager secret ARN whose secret name holds no credential-shaped
   * token. Used for `apiKeySecretArn`.
   */
  def isSecretArn(s: String): Boolean =
    SecretArnPattern.pattern.matcher(s).matches() && !hasCredentialShapedToken(secretName(s))

  private def secretName(arn: String): String = arn.split(":", 7).lift(6).getOrElse("")

  /**
   * A token (split on `/ _ + = . @ -`) of at least 24 characters that mixes upper case, lower case
   * and digits: the shape of a generated API key, not of a human-chosen secret name (Secrets
   * Manager's own random suffix has 6 characters).
   */
  def hasCredentialShapedToken(s: String): Boolean =
    s.split("[/_+=.@-]").exists { t =>
      t.length >= 24 && t.exists(_.isUpper) && t.exists(_.isLower) && t.exists(_.isDigit)
    }

  /** The `apiBaseUrl` rules (see the class documentation). */
  def isApiBaseUrl(s: String): Boolean =
    s.length <= MaxApiBaseUrlLength && !s.exists(c => c.isWhitespace || c.isControl) &&
      !s.endsWith("/") && {
        try {
          val u = new URI(s)
          u.isAbsolute && !u.isOpaque && u.getScheme == "https" &&
          u.getHost != null && u.getHost.nonEmpty && u.getRawUserInfo == null &&
          u.getRawQuery == null && u.getRawFragment == null &&
          (u.getPort == -1 || (u.getPort >= 1 && u.getPort <= 65535)) &&
          (u.getRawPath == null || u.getRawPath.isEmpty || u.getRawPath.startsWith("/"))
        } catch { case _: URISyntaxException => false }
      }

  def from(doc: ConfigDocument): R[VoyageEmbeddingConfig] =
    ProviderSection.present(doc, Section).flatMap(_ => read(doc))

  private def read(doc: ConfigDocument): R[VoyageEmbeddingConfig] = {
    val p = Section
    val keys = noExtraKeys(doc, p, Keys)
    val url = doc.string(s"$p.apiBaseUrl").flatMap { u =>
      if (isApiBaseUrl(u)) Right(u)
      else
        Left(
          Vector(
            ConfigError(
              s"$p.apiBaseUrl",
              "expected an absolute https URL with a host and no user information, query, " +
                "fragment, whitespace or trailing '/'"
            )
          )
        )
    }
    val arn = doc.envString(s"$p.apiKeySecretArn").flatMap { a =>
      if (isSecretArn(a)) Right(a)
      else
        Left(
          Vector(
            ConfigError(
              s"$p.apiKeySecretArn",
              "expected a Secrets Manager secret ARN " +
                "arn:<partition>:secretsmanager:<region>:<12-digit account>:secret:<name>; " +
                "this key holds a reference to the secret, never the API key itself"
            )
          )
        )
    }
    val texts = intInRange(doc, s"$p.maxTextsPerRequest", 1, MaxTextsPerRequest)
    val tokens = intInRange(doc, s"$p.maxTokensPerRequest", 1, MaxTokensPerRequest)
    val rpm = intInRange(doc, s"$p.requestsPerMinute", 1, MaxRequestsPerMinute)
    val tpm = intInRange(doc, s"$p.tokensPerMinute", 1, MaxTokensPerMinute)
    val timeout = intInRange(doc, s"$p.requestTimeoutSeconds", 1, MaxRequestTimeoutSeconds)
    val tokenOrder = (tokens, tpm) match {
      case (Right(t), Right(m)) =>
        require(t <= m, s"$p.maxTokensPerRequest", "must not exceed tokensPerMinute")
      case _ => Right(())
    }
    build(keys, url, arn, texts, tokens, rpm, tpm, timeout, tokenOrder)(
      VoyageEmbeddingConfig(
        get(url),
        get(arn),
        get(texts),
        get(tokens),
        get(rpm),
        get(tpm),
        get(timeout)
      )
    )
  }
}
