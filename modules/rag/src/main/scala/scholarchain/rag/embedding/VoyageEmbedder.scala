package scholarchain.rag.embedding

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse, HttpTimeoutException}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.{
  CompletableFuture,
  CompletionException,
  CompletionStage,
  ExecutionException,
  Flow,
  TimeUnit,
  TimeoutException
}
import java.util.concurrent.atomic.AtomicReference

import scala.util.control.NonFatal

import scholarchain.core.config.VoyageEmbeddingConfig
import scholarchain.core.ids.UnicodeText
import scholarchain.storage.embedding.EmbedFailure

/**
 * The Voyage API key, read only from the environment variable [[VoyageApiKey.EnvVar]] (injected by
 * ECS from AWS Secrets Manager; never from configuration, arguments or files). The value is never
 * printed: `toString` is redacted, error messages name the variable but never quote it, and the
 * only reader of [[VoyageApiKey.value]] is the request builder of [[VoyageEmbedder]].
 */
final class VoyageApiKey private (private[embedding] val value: String) {
  override def toString: String = "VoyageApiKey(<redacted>)"
  override def equals(o: Any): Boolean = o match {
    case k: VoyageApiKey => k.value == value
    case _ => false
  }
  override def hashCode: Int = value.hashCode

  /** Replaces every occurrence of the key in `line` (defensive output redaction). */
  def redact(line: String): String =
    if (line == null || value.isEmpty) line else line.replace(value, "<redacted>")
}

object VoyageApiKey {

  /** The one variable the key is read from (work order 42; infra work order 43 injects it). */
  val EnvVar = "SCHOLARCHAIN_VOYAGE_API_KEY"

  /** Bound of the key length; Voyage keys are far shorter. */
  val MaxLength = 4096

  /**
   * The key from `env`: surrounding whitespace removed (a value written with a trailing newline
   * still works); missing, empty, too long, or holding a character outside visible ASCII is a Left
   * that names the variable and never contains the value.
   */
  def fromEnv(env: Map[String, String]): Either[String, VoyageApiKey] =
    env.get(EnvVar) match {
      case None =>
        Left(
          s"$EnvVar is not set: models.embeddingProvider is voyage, and the Voyage API key is " +
            "read only from this variable (injected from AWS Secrets Manager)"
        )
      case Some(raw) =>
        val v = if (raw == null) "" else raw.strip()
        if (v.isEmpty) Left(s"$EnvVar is empty: the Voyage API key secret has no value")
        else if (v.length > MaxLength) Left(s"$EnvVar is longer than $MaxLength characters")
        else if (!v.forall(c => c >= '!' && c <= '~'))
          Left(s"$EnvVar holds a character that is not visible ASCII (value not shown)")
        else Right(new VoyageApiKey(v))
    }
}

/** One HTTPS POST: the target, headers, body and time bound. `toString` redacts credentials. */
final case class HttpPost(
    uri: URI,
    headers: Vector[(String, String)],
    body: Array[Byte],
    timeoutMs: Long,
    maxResponseBytes: Long
) {
  override def toString: String =
    s"HttpPost($uri, " +
      headers.map { case (k, v) =>
        if (k.equalsIgnoreCase("authorization")) s"$k: <redacted>" else s"$k: $v"
      }.mkString("[", ", ", "]") + s", ${body.length} bytes, ${timeoutMs} ms)"
}

/** An HTTP response: status and body bytes. */
final case class HttpReply(status: Int, body: Array[Byte])

/** The response body exceeded [[HttpPost.maxResponseBytes]]. */
final class ResponseTooLarge(limit: Long)
    extends java.io.IOException(s"response above $limit bytes")

/**
 * The HTTP transport of [[VoyageEmbedder]]. Implementations may throw `IOException` (timeouts and
 * network errors included); the embedder classifies them. The JDK adapter is [[JdkHttpPort]]; tests
 * use fakes.
 */
trait HttpPort {
  def post(request: HttpPost): HttpReply
}

/**
 * The JDK `java.net.http.HttpClient` as an [[HttpPort]]: no redirects (the bearer credential is
 * never sent to another host), a response body collected up to the request's byte bound, and the
 * request's `timeoutMs` as the bound of the **whole exchange**: connecting, sending, the response
 * headers and reading the whole body. (`HttpRequest.timeout` alone ends at the response headers, so
 * a body that stalls mid-read would block without a deadline.) On the bound the exchange is
 * cancelled (the body subscription and the request future) and `HttpTimeoutException` is thrown,
 * which [[VoyageEmbedder]] classes as retryable. The client is thread-safe.
 */
final class JdkHttpPort(client: HttpClient) extends HttpPort {
  def post(request: HttpPost): HttpReply = {
    val timeoutMs = math.max(1L, request.timeoutMs)
    val b = HttpRequest
      .newBuilder(request.uri)
      .timeout(Duration.ofMillis(timeoutMs))
      .header("Content-Type", "application/json")
      .header("Accept", "application/json")
    request.headers.foreach { case (k, v) => b.header(k, v) }
    val body = new JdkHttpPort.BoundedBody(request.maxResponseBytes)
    val handler: HttpResponse.BodyHandler[Array[Byte]] = _ => body
    val exchange =
      client.sendAsync(
        b.POST(HttpRequest.BodyPublishers.ofByteArray(request.body)).build(),
        handler
      )
    try {
      val response = exchange.get(timeoutMs, TimeUnit.MILLISECONDS)
      HttpReply(response.statusCode(), response.body())
    } catch {
      case _: TimeoutException =>
        body.cancel()
        exchange.cancel(true): Unit
        throw new HttpTimeoutException(s"HTTP exchange not complete within $timeoutMs ms")
      case e: ExecutionException => throw JdkHttpPort.cause(e)
      case e: InterruptedException =>
        body.cancel()
        exchange.cancel(true): Unit
        throw e
    }
  }
}

object JdkHttpPort {

  /** A client with a connect timeout and redirects disabled. */
  def client(connectTimeoutMs: Long): HttpClient =
    HttpClient
      .newBuilder()
      .connectTimeout(Duration.ofMillis(math.max(1L, connectTimeoutMs)))
      .followRedirects(HttpClient.Redirect.NEVER)
      .build()

  /**
   * The exception a failed exchange carries: a [[ResponseTooLarge]] or `HttpTimeoutException`
   * anywhere in the cause chain, else the first exception below the future's wrappers (an
   * `IOException` where the client gave one).
   */
  private[embedding] def cause(e: Throwable): Throwable = {
    val chain = Iterator.iterate(e)(_.getCause).takeWhile(_ != null).take(16).toVector
    chain.collectFirst {
      case t: ResponseTooLarge => t
      case t: HttpTimeoutException => t
    }.getOrElse {
      chain.find(c => !c.isInstanceOf[ExecutionException] && !c.isInstanceOf[CompletionException])
        .getOrElse(e) match {
        case io: java.io.IOException => io
        case r: RuntimeException => r
        case other => new java.io.IOException(other.getClass.getSimpleName)
      }
    }
  }

  /**
   * A response body collected into memory, failing with [[ResponseTooLarge]] (and cancelling the
   * subscription, which closes the stream) beyond `limit` bytes. `cancel` ends the subscription on
   * the caller's deadline. Reactive-streams signals are serial, so the buffer needs no lock.
   */
  final class BoundedBody(limit: Long) extends HttpResponse.BodySubscriber[Array[Byte]] {
    private val result = new CompletableFuture[Array[Byte]]()
    private val out = new java.io.ByteArrayOutputStream
    private var total = 0L
    private val subscription = new AtomicReference[Flow.Subscription](null)

    def getBody: CompletionStage[Array[Byte]] = result

    def onSubscribe(s: Flow.Subscription): Unit =
      if (!subscription.compareAndSet(null, s) || result.isDone) s.cancel()
      else s.request(Long.MaxValue)

    def onNext(items: java.util.List[ByteBuffer]): Unit =
      if (!result.isDone) {
        val it = items.iterator()
        while (it.hasNext && !result.isDone) {
          val buf = it.next()
          total += buf.remaining().toLong
          if (total > limit) {
            result.completeExceptionally(new ResponseTooLarge(limit)): Unit
            Option(subscription.get()).foreach(_.cancel())
          } else {
            val bytes = new Array[Byte](buf.remaining())
            buf.get(bytes)
            out.write(bytes, 0, bytes.length)
          }
        }
      }

    def onError(t: Throwable): Unit = result.completeExceptionally(t): Unit

    def onComplete(): Unit = result.complete(out.toByteArray): Unit

    /** Ends the exchange from the caller's side (deadline or interrupt). */
    def cancel(): Unit = {
      result.completeExceptionally(new HttpTimeoutException("HTTP exchange cancelled")): Unit
      Option(subscription.get()).foreach(_.cancel())
    }
  }
}

/**
 * Request and response codec of the Voyage embeddings API (`voyage-codec-v1`).
 *
 * Request body (compact JSON, this field order, UTF-8):
 * {{{
 *   {"input":["<text>",...],"model":"<modelId>","input_type":"document"|"query",
 *    "output_dimension":<d>,"output_dtype":"float"}
 * }}}
 * Response: a JSON object whose `data` is an array with exactly one object per input, each with an
 * integer `index` (every index 0..n-1 exactly once; results are put in index order) and an
 * `embedding` array of numbers; `usage.total_tokens` is a non-negative integer. Structural problems
 * (not JSON, wrong count, missing or repeated index, missing usage) fail the whole request as
 * retryable. Per item: a vector of the wrong dimension, with a non-finite component (after
 * conversion to float32) or equal to the zero vector is a Permanent failure of that text only.
 * Messages never contain input text.
 */
object VoyageCodec {

  def requestJson(texts: Vector[String], v: EmbeddingModelVersion, inputType: EmbeddingInputType)
      : String =
    ujson.write(
      ujson.Obj(
        "input" -> ujson.Arr.from(texts.map(ujson.Str(_))),
        "model" -> ujson.Str(v.modelId),
        "input_type" -> ujson.Str(inputType.wire),
        "output_dimension" -> ujson.Num(v.dimension.toDouble),
        "output_dtype" -> ujson.Str(v.embeddingType)
      )
    )

  /** Input rules: non-empty, well-formed Unicode, at most the family's character bound. */
  def checkInput(text: String, family: EmbeddingFamily): Either[EmbedFailure, Unit] =
    if (text == null || text.isEmpty) Left(EmbedFailure.Permanent("input text is empty"))
    else if (!UnicodeText.isWellFormed(text))
      Left(EmbedFailure.Permanent("input text has an unpaired surrogate"))
    else if (text.length > family.maxInputChars)
      Left(EmbedFailure.Permanent(
        s"input text has ${text.length} characters (model limit ${family.maxInputChars})"
      ))
    else Right(())

  private def nonNegativeInt(v: Option[ujson.Value]): Option[Long] =
    v.flatMap(_.numOpt).filter(n => n >= 0 && n == math.rint(n) && n <= Long.MaxValue.toDouble)
      .map(_.toLong)

  def response(bytes: Array[Byte], count: Int, dimension: Int)
      : Either[RequestFailure, BatchEmbedding] = {
    def bad(m: String) = Left(RequestFailure.Retryable(s"Voyage response: $m"))
    val parsed =
      try Right(ujson.read(new String(bytes, StandardCharsets.UTF_8)))
      catch { case NonFatal(_) => Left(()) }
    parsed match {
      case Left(_) => bad("body is not JSON")
      case Right(json) =>
        json.objOpt match {
          case None => bad("body is not a JSON object")
          case Some(o) =>
            val tokens =
              nonNegativeInt(o.get("usage").flatMap(_.objOpt).flatMap(_.get("total_tokens")))
            val data = o.get("data").flatMap(_.arrOpt).map(_.toVector)
            (data, tokens) match {
              case (None, _) => bad("data is not an array")
              case (_, None) => bad("usage.total_tokens is not a non-negative integer")
              case (Some(items), _) if items.size != count =>
                bad(s"${items.size} embeddings for $count inputs")
              case (Some(items), Some(n)) =>
                val indexed = items.map { it =>
                  val obj = it.objOpt
                  val idx = obj.flatMap(x => nonNegativeInt(x.get("index"))).filter(_ < count)
                  (idx, obj.flatMap(_.get("embedding")))
                }
                val indices = indexed.flatMap(_._1)
                if (indices.size != count || indices.distinct.size != count)
                  bad("indices are not exactly 0..n-1")
                else {
                  val byIndex = indexed.collect { case (Some(i), e) => i.toInt -> e }.toMap
                  Right(BatchEmbedding(
                    (0 until count).toVector.map(i => item(byIndex(i), dimension)),
                    n
                  ))
                }
            }
        }
    }
  }

  private def item(e: Option[ujson.Value], dimension: Int): Either[EmbedFailure, Vector[Float]] =
    e.flatMap(_.arrOpt) match {
      case None => Left(EmbedFailure.Transient("Voyage response: embedding is not an array"))
      case Some(xs) =>
        val nums = xs.toVector.map(_.numOpt)
        if (nums.exists(_.isEmpty))
          Left(EmbedFailure.Transient("Voyage response: embedding has a non-numeric element"))
        else {
          val fs = nums.flatten.map(_.toFloat)
          if (fs.size != dimension)
            Left(EmbedFailure.Permanent(
              s"embedding has ${fs.size} dimensions, expected $dimension"
            ))
          else if (fs.exists(f => f.isNaN || f.isInfinite))
            Left(EmbedFailure.Permanent("embedding has a non-finite component"))
          else if (fs.forall(_ == 0f)) Left(EmbedFailure.Permanent("embedding is the zero vector"))
          else Right(fs)
        }
    }
}

/**
 * The Voyage embeddings API as an [[EmbeddingBackend]]: one `POST {apiBaseUrl}/embeddings` per
 * request with `Authorization: Bearer <key>`, at most `maxTextsPerRequest` texts and
 * `maxTokensPerRequest` estimated tokens (`models.voyage`), `output_dimension` =
 * `s3Vectors.dimension`. Time bound of one request (the whole HTTP exchange, body included):
 * `requestTimeoutSeconds` for documents, `queryAttemptTimeoutMs` (at most that; the services pass
 * [[EmbeddingCallPolicy.queryAttemptMs]]) for queries.
 *
 * Failure classes: HTTP 429, 408 and 5xx, timeouts, network errors, an oversized or malformed 200
 * response: retryable. 401 and 403: unauthorized. Other statuses: refused (the texts). Messages
 * carry the HTTP status and the exception class only, never the response body (which may quote
 * input), the input text, or the key.
 *
 * Thread-safe: immutable values, a thread-safe transport, atomic counters.
 */
final class VoyageEmbedder(
    port: HttpPort,
    val version: EmbeddingModelVersion,
    settings: VoyageEmbeddingConfig,
    key: VoyageApiKey,
    override val queryAttemptTimeoutMs: Long
) extends EmbeddingBackend {
  require(
    version.family == EmbeddingFamily.VoyageText4Lite,
    s"${version.family.id} is not a Voyage family"
  )
  def attemptTimeoutMs: Long = settings.requestTimeoutSeconds.toLong * 1000L
  require(
    queryAttemptTimeoutMs >= 1L && queryAttemptTimeoutMs <= attemptTimeoutMs,
    "queryAttemptTimeoutMs must be in 1..requestTimeoutSeconds * 1000"
  )
  val stats = new EmbedderStats
  val endpoint: URI = URI.create(settings.apiBaseUrl + "/embeddings")
  def maxTextsPerRequest: Int = settings.maxTextsPerRequest
  def maxTokensPerRequest: Long = settings.maxTokensPerRequest.toLong

  /** The time bound of one request of `inputType`. */
  def timeoutMs(inputType: EmbeddingInputType): Long = inputType match {
    case EmbeddingInputType.Document => attemptTimeoutMs
    case EmbeddingInputType.Query => queryAttemptTimeoutMs
  }

  def checkInput(text: String): Either[EmbedFailure, Unit] =
    VoyageCodec.checkInput(text, version.family)

  /** The request this embedder sends (its `toString` redacts the key). */
  def post(texts: Vector[String], inputType: EmbeddingInputType): HttpPost =
    HttpPost(
      endpoint,
      Vector("Authorization" -> s"Bearer ${key.value}"),
      VoyageCodec.requestJson(texts, version, inputType).getBytes(StandardCharsets.UTF_8),
      timeoutMs(inputType),
      // Generous: about 24 characters per float component, plus the envelope.
      texts.size.toLong * version.dimension.toLong * 32L + 65536L
    )

  def request(texts: Vector[String], inputType: EmbeddingInputType)
      : Either[RequestFailure, BatchEmbedding] = {
    stats.calls.incrementAndGet()
    stats.texts.addAndGet(texts.size.toLong)
    stats.inputChars.addAndGet(texts.map(_.length.toLong).sum)
    val reply =
      try Right(port.post(post(texts, inputType)))
      catch {
        case _: HttpTimeoutException =>
          Left(RequestFailure.Retryable("Voyage embeddings: request timed out"))
        case e: ResponseTooLarge =>
          Left(RequestFailure.Retryable(s"Voyage embeddings: ${e.getMessage}"))
        case NonFatal(e) =>
          Left(RequestFailure.Retryable(s"Voyage embeddings: ${e.getClass.getSimpleName}"))
      }
    val result = reply.flatMap { r =>
      val status = r.status
      if (status == 200) VoyageCodec.response(r.body, texts.size, version.dimension)
      else if (status == 429) {
        stats.throttles.incrementAndGet()
        Left(RequestFailure.Retryable("Voyage embeddings: HTTP 429 (rate limited)"))
      } else if (status == 408 || status >= 500)
        Left(RequestFailure.Retryable(s"Voyage embeddings: HTTP $status"))
      else if (status == 401 || status == 403)
        Left(RequestFailure.Unauthorized(
          s"Voyage embeddings: HTTP $status (the API key in ${VoyageApiKey.EnvVar} was refused)"
        ))
      else Left(RequestFailure.Refused(s"Voyage embeddings: HTTP $status"))
    }
    result match {
      case Right(b) =>
        stats.succeeded.addAndGet(b.results.count(_.isRight).toLong)
        stats.permanentFailures.addAndGet(b.results.count(_.isLeft).toLong)
        stats.inputTokens.addAndGet(b.billedTokens)
      case Left(_: RequestFailure.Refused) => stats.refusedRequests.incrementAndGet()
      case Left(_) => stats.transientFailures.incrementAndGet()
    }
    result
  }
}
