package scholarchain.rag.embedding

import java.util.concurrent.atomic.AtomicLong

import scala.util.control.NonFatal

import scholarchain.core.config.{BedrockEmbeddingConfig, ScholarChainConfig}
import scholarchain.storage.aws.{AwsClientSpec, AwsClients, AwsErrors, AwsStorage}
import scholarchain.storage.common.{Clock, Sleeper}
import scholarchain.storage.embedding.{EmbedFailure, EmbeddingInput, TextEmbedder}
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.core.exception.{
  ApiCallAttemptTimeoutException,
  ApiCallTimeoutException,
  SdkClientException,
  SdkServiceException
}
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient
import software.amazon.awssdk.services.bedrockruntime.model as br

/**
 * The single model call the embedder makes: Bedrock Runtime `InvokeModel` with a JSON body,
 * returning the JSON response body. Implementations may throw AWS SDK exceptions; the embedder
 * classifies them ([[BedrockErrors]]). The SDK adapter is [[BedrockInvokePort]]; tests use fakes.
 */
trait InvokeModelPort {
  def invoke(modelId: String, body: Array[Byte]): Array[Byte]
}

/**
 * The AWS SDK v2 synchronous Bedrock Runtime client as an [[InvokeModelPort]] (`POST
 * /model/{modelId}/invoke`, content type and accept `application/json`). The client is thread-safe;
 * the caller owns and closes it.
 */
final class BedrockInvokePort(client: BedrockRuntimeClient) extends InvokeModelPort {
  def invoke(modelId: String, body: Array[Byte]): Array[Byte] =
    client
      .invokeModel(
        br.InvokeModelRequest
          .builder()
          .modelId(modelId)
          .contentType("application/json")
          .accept("application/json")
          .body(SdkBytes.fromByteArray(body))
          .build()
      )
      .body()
      .asByteArray()
}

object BedrockInvokePort {

  /**
   * A Bedrock Runtime client built like the storage clients: the Region of `application.region`,
   * the Apache HTTP client with the `storageRuntime.http` pool and timeouts, SDK retries disabled
   * (retries are bounded by the caller: the storage retry policy on the direct path, the queue's
   * receive count on the queued path), an empty profile file, and the caller's credentials.
   */
  def client(spec: AwsClientSpec): BedrockRuntimeClient =
    BedrockRuntimeClient
      .builder()
      .region(spec.region)
      .credentialsProvider(spec.credentials)
      .httpClient(AwsClients.httpClient(spec.http))
      .overrideConfiguration(AwsClients.overrides(spec.http))
      .fipsEnabled(false)
      .dualstackEnabled(false)
      .build()
}

/**
 * Maps Bedrock Runtime failures onto storage's [[EmbedFailure]] (InvokeModel errors from
 * https://docs.aws.amazon.com/bedrock/latest/APIReference/API_runtime_InvokeModel.html, read
 * 2026-11-02):
 *   - Transient (left for retry or redelivery): ThrottlingException (429), ServiceUnavailable
 *     (503), InternalServer (500), ModelTimeout (408), ModelNotReady (429), ServiceQuotaExceeded
 *     ("you can resubmit your request later"), ModelError (424, a model-side processing failure),
 *     any other 429, 5xx or 408, client-side timeouts and network failures.
 *   - Permanent (dead-lettered by the queued path, rejected by the direct path): Validation (400),
 *     AccessDenied (403), ResourceNotFound (404), any other 4xx, and anything unrecognized.
 * Messages carry the exception class, error code, HTTP status and request ID, never the input text
 * or credentials.
 */
object BedrockErrors {
  private def describe(e: SdkServiceException): String = {
    val code = e match {
      case a: AwsServiceException =>
        Option(a.awsErrorDetails()).flatMap(d => Option(d.errorCode())).getOrElse("")
      case _ => ""
    }
    val req = Option(e.requestId()).filter(_.nonEmpty).map(r => s", request $r").getOrElse("")
    s"InvokeModel: ${e.getClass.getSimpleName}${if (code.isEmpty) "" else s" $code"} " +
      s"(HTTP ${e.statusCode()}$req)"
  }

  /** A Bedrock throttle: ThrottlingException, HTTP 429, or an SDK throttling error code. */
  def isThrottle(e: Throwable): Boolean = e match {
    case _: br.ThrottlingException => true
    case x: SdkServiceException =>
      x.isThrottlingException || x.statusCode() == 429 ||
      AwsErrors.ThrottlingCodes.contains(AwsErrors.errorCode(x))
    case _ => false
  }

  def classify(e: Throwable): EmbedFailure = e match {
    case x: br.ThrottlingException => EmbedFailure.Transient(describe(x))
    case x: br.ServiceUnavailableException => EmbedFailure.Transient(describe(x))
    case x: br.InternalServerException => EmbedFailure.Transient(describe(x))
    case x: br.ModelTimeoutException => EmbedFailure.Transient(describe(x))
    case x: br.ModelNotReadyException => EmbedFailure.Transient(describe(x))
    case x: br.ServiceQuotaExceededException => EmbedFailure.Transient(describe(x))
    case x: br.ModelErrorException => EmbedFailure.Transient(describe(x))
    case x: br.ValidationException => EmbedFailure.Permanent(describe(x))
    case x: br.AccessDeniedException => EmbedFailure.Permanent(describe(x))
    case x: br.ResourceNotFoundException => EmbedFailure.Permanent(describe(x))
    case _: ApiCallTimeoutException | _: ApiCallAttemptTimeoutException =>
      EmbedFailure.Transient(s"InvokeModel: ${e.getClass.getSimpleName} (client time budget)")
    case x: SdkServiceException =>
      val status = x.statusCode()
      if (
        x.isThrottlingException || status == 429 || status == 408 || status >= 500 ||
        AwsErrors.ThrottlingCodes.contains(AwsErrors.errorCode(x))
      ) EmbedFailure.Transient(describe(x))
      else EmbedFailure.Permanent(describe(x))
    case x: SdkClientException =>
      EmbedFailure.Transient(s"InvokeModel: ${x.getClass.getSimpleName}")
    case _: java.io.IOException | _: java.io.UncheckedIOException =>
      EmbedFailure.Transient(s"InvokeModel: ${e.getClass.getSimpleName}")
    case other => EmbedFailure.Permanent(s"InvokeModel: ${other.getClass.getSimpleName}")
  }
}

/**
 * Counters of one embedder (thread-safe):
 *   - `calls`: model requests made; `texts`: texts sent in them (Bedrock: one per call);
 *   - `succeeded`, `permanentFailures`: texts embedded or refused (input checks included);
 *   - `transientFailures`: requests that failed retryably (throttles included); `throttles`: HTTP
 *     429 or Bedrock ThrottlingException among them; `refusedRequests`: whole requests refused;
 *   - `inputTokens`: tokens the provider reported; `inputChars`: characters sent;
 *   - `retries`: attempts beyond the first of a request chain; `pacingWaitMs`: time spent waiting
 *     for the rate limiter; `budgetRefusals`: chains that could not start inside their budget;
 *     `authFailures`: requests refused for the credentials.
 */
final class EmbedderStats {
  val calls = new AtomicLong
  val texts = new AtomicLong
  val succeeded = new AtomicLong
  val transientFailures = new AtomicLong
  val permanentFailures = new AtomicLong
  val throttles = new AtomicLong
  val refusedRequests = new AtomicLong
  val inputTokens = new AtomicLong
  val inputChars = new AtomicLong
  val retries = new AtomicLong
  val pacingWaitMs = new AtomicLong
  val budgetRefusals = new AtomicLong
  val authFailures = new AtomicLong
}

/**
 * storage's [[TextEmbedder]] backed by Amazon Bedrock (`InvokeModel`, Titan Text Embeddings V2
 * codec). `modelVersion` is the [[EmbeddingModelVersion]] label and `dimension` its dimension.
 * Every returned vector has exactly `dimension` finite components; anything else is a failure.
 *
 * It is also an [[EmbeddingClient]] without pacing or retries (one request per text, one attempt);
 * the deployed paths wrap it in [[BedrockEmbedder.paced]] (a [[ResilientEmbeddingClient]] over
 * [[BedrockBackend]]), which paces every call to `models.bedrock.embeddingRequestsPerMinute`.
 *
 * Thread safety: the embedder holds only immutable values, the thread-safe SDK client behind the
 * port, and atomic counters; `embed` may be called from any number of threads (storage's worker
 * calls it from `embeddingWorker.concurrency` threads).
 */
final class BedrockEmbedder(port: InvokeModelPort, val version: EmbeddingModelVersion)
    extends TextEmbedder
    with EmbeddingClient {
  val stats = new EmbedderStats

  override def modelVersion: String = version.label
  override def dimension: Int = version.dimension
  def maxBatchTexts: Int = 1
  def textEmbedder: TextEmbedder = this

  def embed(input: EmbeddingInput): Either[EmbedFailure, Vector[Float]] =
    embedText(input.text).map(_.vector)

  def embedDocuments(texts: Vector[String]): Vector[Either[EmbedFailure, Vector[Float]]] =
    texts.map(t => embedText(t).map(_.vector))

  /** A query embedding (Titan V2 has no separate query input type). */
  def embedQuery(text: String): Either[EmbedFailure, Vector[Float]] = embedText(text).map(_.vector)

  def embedText(text: String): Either[EmbedFailure, ModelEmbedding] = {
    val result = TitanV2Codec.request(text, version).flatMap { body =>
      stats.calls.incrementAndGet()
      stats.texts.incrementAndGet()
      stats.inputChars.addAndGet(text.length.toLong)
      val bytes =
        try Right(port.invoke(version.modelId, body))
        catch {
          case NonFatal(e) =>
            if (BedrockErrors.isThrottle(e)) stats.throttles.incrementAndGet(): Unit
            Left(BedrockErrors.classify(e))
        }
      bytes.flatMap(TitanV2Codec.response(_, version.dimension))
    }
    result match {
      case Right(e) =>
        stats.succeeded.incrementAndGet()
        stats.inputTokens.addAndGet(e.inputTokens.toLong)
      case Left(_: EmbedFailure.Transient) => stats.transientFailures.incrementAndGet()
      case Left(_: EmbedFailure.Permanent) => stats.permanentFailures.incrementAndGet()
    }
    result
  }
}

/**
 * [[BedrockEmbedder]] as an [[EmbeddingBackend]]: one text per request, the Titan V2 codec, the SDK
 * client's call timeout (`storageRuntime.http.apiCallTimeoutMs`) as the attempt bound. Transient
 * Bedrock failures (throttling, 5xx, timeouts) are retryable; permanent ones (validation, access,
 * unknown model) refuse the text, as before.
 */
final class BedrockBackend(embedder: BedrockEmbedder, val attemptTimeoutMs: Long)
    extends EmbeddingBackend {
  def version: EmbeddingModelVersion = embedder.version
  def stats: EmbedderStats = embedder.stats
  def maxTextsPerRequest: Int = 1
  def maxTokensPerRequest: Long = embedder.version.family.maxInputTokens.toLong * 3L

  def checkInput(text: String): Either[EmbedFailure, Unit] =
    TitanV2Codec.checkInput(text, embedder.version.family)

  def request(texts: Vector[String], inputType: EmbeddingInputType)
      : Either[RequestFailure, BatchEmbedding] =
    texts match {
      case Vector(text) =>
        embedder.embedText(text) match {
          case Right(e) => Right(BatchEmbedding(Vector(Right(e.vector)), e.inputTokens.toLong))
          case Left(EmbedFailure.Transient(m)) => Left(RequestFailure.Retryable(m))
          case Left(EmbedFailure.Permanent(m)) => Left(RequestFailure.Refused(m))
        }
      case _ =>
        Left(RequestFailure.Refused(s"Bedrock embeds one text per request, not ${texts.size}"))
    }
}

object BedrockEmbedder {

  /**
   * The configured Bedrock embedder: model from `models.embeddingModel`, dimension from
   * `s3Vectors.dimension` (refused unless the model family supports it), Region and HTTP bounds as
   * for the storage clients. The returned client must be closed by the caller. Refused unless
   * `models.embeddingProvider` is bedrock. This is the raw embedder (no pacing, no retries); use
   * [[EmbeddingClients.fromConfig]] for the configured provider's paced client.
   */
  def fromConfig(
      config: ScholarChainConfig,
      credentials: AwsCredentialsProvider
  ): Either[String, (BedrockEmbedder, BedrockRuntimeClient)] =
    for {
      _ <- config.models.embedding match {
        case _: BedrockEmbeddingConfig => Right(())
        case other =>
          Left(
            s"models.embeddingProvider is ${other.provider.wire}, not bedrock; " +
              "build the embedding client with EmbeddingClients.fromConfig"
          )
      }
      version <- EmbeddingModelVersion.fromConfig(config.models, config.s3Vectors)
      spec <- AwsStorage.spec(config, credentials)
    } yield {
      val client = BedrockInvokePort.client(spec)
      (new BedrockEmbedder(new BedrockInvokePort(client), version), client)
    }

  /**
   * The paced Bedrock client over `embedder`: every call reserves a slot of one shared limiter at
   * `models.bedrock.embeddingRequestsPerMinute`, throttles and other transient failures are retried
   * in-process within [[EmbeddingCallPolicy.documents]] (attempt bound
   * `storageRuntime.http.apiCallTimeoutMs`), and queries make one attempt.
   */
  def paced(
      embedder: BedrockEmbedder,
      config: ScholarChainConfig,
      settings: BedrockEmbeddingConfig,
      clock: Clock,
      sleeper: Sleeper,
      jitter: () => Double
  ): ResilientEmbeddingClient = {
    val attempt = config.storageRuntime.http.apiCallTimeoutMs.toLong
    new ResilientEmbeddingClient(
      new BedrockBackend(embedder, attempt),
      new EmbeddingRateLimiter(settings.embeddingRequestsPerMinute, None, clock, sleeper),
      EmbeddingCallPolicy.documents(config, attempt),
      // The SDK client bounds each attempt by apiCallAttemptTimeoutMs; the policy says the same.
      EmbeddingCallPolicy.queries(config, EmbeddingCallPolicy.queryAttemptMs(config, attempt)),
      clock,
      sleeper,
      jitter
    )
  }
}
