package scholarchain.rag.embedding

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

import scala.util.control.NonFatal

import scholarchain.core.config.ScholarChainConfig
import scholarchain.rag.ingest.EmbeddingCost
import scholarchain.storage.common.{Clock, Sleeper}
import scholarchain.storage.embedding.{EmbedFailure, EmbeddingInput, TextEmbedder}

/**
 * The query side of an embedding model: the model version label the query vectors belong to (equal
 * to the label stored in every vector's metadata and bound to every index) and the query embedding
 * call. The runtime workflow filters every vector query on `modelVersion`, so vectors of one model
 * are never searched with query vectors of another.
 */
trait QueryEmbedder {
  def modelVersion: String
  def embedQuery(text: String): Either[EmbedFailure, Vector[Float]]
}

object QueryEmbedder {

  /** A query embedder from a label and a function (tests and simple adapters). */
  def of(label: String)(f: String => Either[EmbedFailure, Vector[Float]]): QueryEmbedder =
    new QueryEmbedder {
      def modelVersion: String = label
      def embedQuery(text: String): Either[EmbedFailure, Vector[Float]] = f(text)
    }
}

/** Voyage `input_type`; Titan V2 has none and embeds both kinds with the same request. */
sealed abstract class EmbeddingInputType(val wire: String) extends Product with Serializable
object EmbeddingInputType {
  case object Document extends EmbeddingInputType("document")
  case object Query extends EmbeddingInputType("query")
}

/**
 * The one embedding interface of rag, used by embed-work (through [[textEmbedder]], storage's
 * [[TextEmbedder]] port), the direct and bounded path, and runtime query embedding. Selected from
 * `models.embedding` by [[EmbeddingClients]]; every implementation returns, per text, a vector of
 * exactly `dimension` finite components or a failure, never throws, and is thread-safe.
 */
trait EmbeddingClient extends QueryEmbedder {
  def version: EmbeddingModelVersion
  def modelVersion: String = version.label
  def dimension: Int = version.dimension
  def stats: EmbedderStats

  /** The most texts one model request carries (1: one request per text). */
  def maxBatchTexts: Int

  /** Document embeddings, one result per text, in order. */
  def embedDocuments(texts: Vector[String]): Vector[Either[EmbedFailure, Vector[Float]]]

  /** storage's embedding port over this client. */
  def textEmbedder: TextEmbedder
}

/** One request's outcome: a result per text (in order) and the tokens the provider billed. */
final case class BatchEmbedding(
    results: Vector[Either[EmbedFailure, Vector[Float]]],
    billedTokens: Long
)

/** Why one model request failed as a whole. */
sealed abstract class RequestFailure extends Product with Serializable {
  def message: String
}
object RequestFailure {

  /** Throttling (429), 5xx, timeouts, network errors, a malformed response: retried in-process. */
  final case class Retryable(message: String) extends RequestFailure

  /** The provider refuses these texts (400 and other 4xx): permanent for them. */
  final case class Refused(message: String) extends RequestFailure

  /**
   * The provider refuses the credentials (401, 403): not the texts' fault and not retried; the work
   * stays on the queue (Transient) and embed-work stops the session.
   */
  final case class Unauthorized(message: String) extends RequestFailure
}

/**
 * One provider's request primitive: a single model request without pacing or retries. The
 * implementations are [[BedrockBackend]] (one text per request) and [[VoyageEmbedder]] (batched).
 */
trait EmbeddingBackend {
  def version: EmbeddingModelVersion
  def stats: EmbedderStats

  /** The most texts one request may carry. */
  def maxTextsPerRequest: Int

  /** The most estimated tokens one request may carry. */
  def maxTokensPerRequest: Long

  /** The per-request time bound of document requests (the document policy's attempt timeout). */
  def attemptTimeoutMs: Long

  /**
   * The per-request time bound of query requests (the query policy's attempt timeout); at most
   * [[attemptTimeoutMs]]. Queries are interactive, so a provider may bound them more tightly.
   */
  def queryAttemptTimeoutMs: Long = attemptTimeoutMs

  /** The input rules of the family (empty, unpaired surrogate, too long): Permanent otherwise. */
  def checkInput(text: String): Either[EmbedFailure, Unit]

  /** The pre-request token estimate (an over-estimate: ceil(chars / 3)). */
  def estimateTokens(text: String): Long = EmbeddingCost.estimateTokens(text)

  /** One request; must not throw. */
  def request(texts: Vector[String], inputType: EmbeddingInputType)
      : Either[RequestFailure, BatchEmbedding]
}

/**
 * The time and attempt bounds of one client call ([[EmbeddingClient.embedDocuments]] or
 * [[EmbeddingClient.embedQuery]]) and its request chains (pacing waits, attempts and backoffs):
 *   - `maxAttempts`: attempts per request chain;
 *   - `attemptTimeoutMs`: the bound of one attempt; an attempt starts only while it can finish
 *     inside the budget;
 *   - `budgetMs`: the wall-clock bound of the whole call, from its start: one deadline shared by
 *     every request chain of the call (each request group of a document call, and the per-text
 *     retries of a refused multi-text request), so no chain gets a budget of its own;
 *   - `baseDelayMs`, `maxDelayMs`: capped exponential backoff with full jitter after a retryable
 *     failure (`jitter * min(maxDelayMs, baseDelayMs * 2^(n-1))` after attempt n).
 */
final case class EmbeddingCallPolicy(
    maxAttempts: Int,
    attemptTimeoutMs: Long,
    budgetMs: Long,
    baseDelayMs: Long,
    maxDelayMs: Long
) {
  require(maxAttempts >= 1 && attemptTimeoutMs >= 1 && budgetMs >= attemptTimeoutMs)
  require(baseDelayMs >= 0 && maxDelayMs >= baseDelayMs)

  def delayCeilingMs(attempt: Int): Long =
    math.min(maxDelayMs, baseDelayMs * (1L << math.min(30, math.max(0, attempt - 1))))
}

object EmbeddingCallPolicy {

  /**
   * Hard bound of attempts per document request chain. With the course values (budget 320 s,
   * backoff at most 5 s, Titan paced at one request per second) the budget binds first; the cap
   * bounds the chain when the clock does not move (a stuck sleeper) and keeps a fast-failing
   * provider from being called without end.
   */
  val MaxDocumentAttempts = 64

  /**
   * How long a query embedding may wait for the rate limiter. Queries are interactive (the workflow
   * has its own deadline) and make one attempt; a query that cannot start within 2 s fails
   * transiently, and the workflow answers from graph evidence alone.
   */
  val QueryMaxPacingWaitMs = 2000L

  /**
   * The longest a coalescing leader waits for more texts ([[BatchingTextEmbedder]]). Taken off the
   * document budget, so a coalesced request still ends inside the `core` per-message bound.
   */
  val CoalesceLingerMs = 25L

  /**
   * The `core` visibility-timeout rule's bound of one embedding call chain
   * (`EmbeddingQueueConfig.worstCaseBatchMs`, per message): `retry.maxAttempts *
   * http.apiCallTimeoutMs + (retry.maxAttempts - 1) * retry.maxDelayMs`. Each
   * [[EmbeddingClient.embedDocuments]] call (one coalesced Voyage batch, or one Bedrock text) ends
   * inside it: the whole call (every request group, every per-text request of a refused batch,
   * every attempt and every backoff) shares one deadline of the [[documents]] budget, and an
   * attempt starts only while it can finish before that deadline (the transport bounds the whole
   * exchange, body included, to the attempt timeout). So a received batch stays inside
   * `embeddingQueue.visibilityTimeoutSeconds`.
   */
  def perMessageBoundMs(c: ScholarChainConfig): Long = {
    val r = c.storageRuntime.retry
    r.maxAttempts.toLong * c.storageRuntime.http.apiCallTimeoutMs.toLong +
      (r.maxAttempts.toLong - 1L) * r.maxDelayMs
  }

  /**
   * Document calls: up to [[MaxDocumentAttempts]] attempts of `attemptTimeoutMs` per request chain,
   * backoff from `storageRuntime.retry`, the whole call within [[perMessageBoundMs]] less
   * [[CoalesceLingerMs]]. Throttling is therefore retried in-process for up to the time `core`
   * already budgets per message, instead of returning the message to the queue and using up one of
   * its `maxReceiveCount` receives.
   */
  def documents(c: ScholarChainConfig, attemptTimeoutMs: Long): EmbeddingCallPolicy = {
    val r = c.storageRuntime.retry
    EmbeddingCallPolicy(
      MaxDocumentAttempts,
      attemptTimeoutMs,
      math.max(attemptTimeoutMs, perMessageBoundMs(c) - CoalesceLingerMs),
      r.baseDelayMs,
      math.max(r.baseDelayMs, r.maxDelayMs)
    )
  }

  /**
   * The attempt bound of query embedding: the provider's own request bound, but never above
   * `storageRuntime.http.apiCallAttemptTimeoutMs` (the attempt bound of the services' other runtime
   * calls). A slow query embedding then ends well inside the clients' time limits and the workflow
   * answers with SEMANTIC_UNAVAILABLE (graph evidence only), instead of the request timing out.
   */
  def queryAttemptMs(c: ScholarChainConfig, providerAttemptMs: Long): Long =
    math.max(1L, math.min(providerAttemptMs, c.storageRuntime.http.apiCallAttemptTimeoutMs.toLong))

  /** Query calls: one attempt, at most [[QueryMaxPacingWaitMs]] of pacing before it. */
  def queries(c: ScholarChainConfig, attemptTimeoutMs: Long): EmbeddingCallPolicy = {
    val r = c.storageRuntime.retry
    EmbeddingCallPolicy(
      1,
      attemptTimeoutMs,
      attemptTimeoutMs + QueryMaxPacingWaitMs,
      r.baseDelayMs,
      math.max(r.baseDelayMs, r.maxDelayMs)
    )
  }
}

/**
 * An [[EmbeddingClient]] over one [[EmbeddingBackend]], with the provider's shared
 * [[EmbeddingRateLimiter]] and in-process retries:
 *   - document texts are checked one by one (a refused text fails alone), then grouped in order
 *     into requests of at most `maxTextsPerRequest` texts and `maxTokensPerRequest` estimated
 *     tokens; a text whose estimate alone exceeds the token bound is refused;
 *   - every call has one deadline (the policy's budget from the call's start), shared by all its
 *     request chains: the request groups, and the per-text retries of a refused multi-text request;
 *   - every attempt first reserves a rate-limit slot that starts early enough to finish before the
 *     call's deadline; a chain that cannot start in time fails transiently without a call;
 *   - retryable failures (429, 5xx, timeouts, malformed responses) are retried with capped
 *     exponential backoff and full jitter, within the policy's attempts and deadline, so a throttle
 *     never reaches storage's worker while the budget lasts;
 *   - a refused multi-text request is split: each of its texts is retried alone, so one bad text
 *     does not fail the others;
 *   - an unauthorized request fails transiently at once and is counted in
 *     [[EmbedderStats.authFailures]] (embed-work stops the session on it).
 * The returned vectors are checked again: exactly `dimension` finite components, not all zero.
 */
final class ResilientEmbeddingClient(
    backend: EmbeddingBackend,
    limiter: EmbeddingRateLimiter,
    documentPolicy: EmbeddingCallPolicy,
    queryPolicy: EmbeddingCallPolicy,
    clock: Clock,
    sleeper: Sleeper,
    jitter: () => Double
) extends EmbeddingClient {
  def version: EmbeddingModelVersion = backend.version
  def stats: EmbedderStats = backend.stats
  def maxBatchTexts: Int = backend.maxTextsPerRequest
  def documents: EmbeddingCallPolicy = documentPolicy
  def queries: EmbeddingCallPolicy = queryPolicy
  def rateLimiter: EmbeddingRateLimiter = limiter

  lazy val textEmbedder: TextEmbedder =
    new BatchingTextEmbedder(this, EmbeddingCallPolicy.CoalesceLingerMs)

  private def checked(text: String): Either[EmbedFailure, Long] =
    backend.checkInput(text).flatMap { _ =>
      val t = backend.estimateTokens(text)
      if (t > backend.maxTokensPerRequest)
        Left(EmbedFailure.Permanent(
          s"input text needs about $t tokens, above the per-request bound ${backend.maxTokensPerRequest}"
        ))
      else Right(t)
    }

  /** Indices grouped in order into requests within the text and token bounds. */
  private def group(items: Vector[(Int, Long)]): Vector[Vector[Int]] = {
    val out = Vector.newBuilder[Vector[Int]]
    var current = Vector.empty[Int]
    var tokens = 0L
    items.foreach { case (i, t) =>
      if (
        current.nonEmpty &&
        (current.size >= backend.maxTextsPerRequest || tokens + t > backend.maxTokensPerRequest)
      ) {
        out += current
        current = Vector.empty
        tokens = 0L
      }
      current :+= i
      tokens += t
    }
    if (current.nonEmpty) out += current
    out.result()
  }

  def embedDocuments(texts: Vector[String]): Vector[Either[EmbedFailure, Vector[Float]]] = {
    // One deadline for the whole call: every group, split and retry below shares it, so a received
    // batch ends inside core's per-message bound (EmbeddingCallPolicy.perMessageBoundMs).
    val deadline = clock.nowMillis() + documentPolicy.budgetMs
    val results = Array.fill[Either[EmbedFailure, Vector[Float]]](texts.size)(
      Left(EmbedFailure.Transient("not embedded"))
    )
    val estimates = texts.zipWithIndex.flatMap { case (t, i) =>
      checked(t) match {
        case Left(f) =>
          stats.permanentFailures.incrementAndGet()
          results(i) = Left(f)
          None
        case Right(n) => Some(i -> n)
      }
    }
    val tokensOf = estimates.toMap
    group(estimates).foreach { idx =>
      val batch = idx.map(texts)
      val tokens = idx.map(tokensOf).sum
      chain(batch, tokens, EmbeddingInputType.Document, documentPolicy, deadline) match {
        case Right(rs) => idx.zip(rs).foreach { case (i, r) => results(i) = r }
        case Left(RequestFailure.Refused(_)) if idx.size > 1 =>
          // Find the refused text(s): each text alone, each a paced request of its own, all before
          // the call's deadline (a text whose turn comes too late fails transiently, unsent).
          idx.foreach { i =>
            results(i) =
              chain(
                Vector(texts(i)),
                tokensOf(i),
                EmbeddingInputType.Document,
                documentPolicy,
                deadline
              ).fold(f => Left(toEmbed(f)), _.head)
          }
        case Left(f) => idx.foreach(i => results(i) = Left(toEmbed(f)))
      }
    }
    results.toVector
  }

  def embedQuery(text: String): Either[EmbedFailure, Vector[Float]] =
    checked(text).flatMap { t =>
      val deadline = clock.nowMillis() + queryPolicy.budgetMs
      chain(Vector(text), t, EmbeddingInputType.Query, queryPolicy, deadline) match {
        case Right(rs) => rs.head
        case Left(f) => Left(toEmbed(f))
      }
    }

  private def toEmbed(f: RequestFailure): EmbedFailure = f match {
    case RequestFailure.Refused(m) => EmbedFailure.Permanent(m)
    case RequestFailure.Retryable(m) => EmbedFailure.Transient(m)
    case RequestFailure.Unauthorized(m) => EmbedFailure.Transient(m)
  }

  /** The final check of one returned vector (the codecs check it too). */
  private def vectorCheck(v: Vector[Float]): Either[EmbedFailure, Vector[Float]] =
    if (v.size != dimension)
      Left(EmbedFailure.Permanent(s"embedding has ${v.size} dimensions, expected $dimension"))
    else if (v.exists(f => f.isNaN || f.isInfinite))
      Left(EmbedFailure.Permanent("embedding has a non-finite component"))
    else if (v.forall(_ == 0f)) Left(EmbedFailure.Permanent("embedding is the zero vector"))
    else Right(v)

  /**
   * One request chain: pacing, attempts and backoff, ending by `deadline` (the one deadline of the
   * calling [[embedDocuments]] or [[embedQuery]]); an attempt starts only while it can finish by
   * then.
   */
  private def chain(
      texts: Vector[String],
      estimatedTokens: Long,
      inputType: EmbeddingInputType,
      policy: EmbeddingCallPolicy,
      deadline: Long
  ): Either[RequestFailure, Vector[Either[EmbedFailure, Vector[Float]]]] = {
    val latestStart = deadline - policy.attemptTimeoutMs
    var attempt = 0
    var outcome: Option[Either[RequestFailure, Vector[Either[EmbedFailure, Vector[Float]]]]] =
      None
    var last: Option[RequestFailure.Retryable] = None
    while (outcome.isEmpty) {
      attempt += 1
      limiter.acquire(estimatedTokens, latestStart) match {
        case Left(slot) =>
          stats.budgetRefusals.incrementAndGet()
          val why = s"the rate limit's next slot is ${math.max(0L, slot - clock.nowMillis())} ms " +
            s"away, beyond the deadline of the call's ${policy.budgetMs} ms budget"
          outcome = Some(Left(RequestFailure.Retryable(
            last.fold(s"embedding request not started: $why")(l => s"${l.message}; $why")
          )))
        case Right(waited) =>
          stats.pacingWaitMs.addAndGet(waited)
          if (attempt > 1) stats.retries.incrementAndGet(): Unit
          val r =
            try backend.request(texts, inputType)
            catch {
              case NonFatal(e) =>
                Left(
                  RequestFailure.Retryable(s"embedding request threw ${e.getClass.getSimpleName}")
                )
            }
          r match {
            case Right(b) if b.results.size != texts.size =>
              outcome = Some(Left(RequestFailure.Retryable(
                s"backend returned ${b.results.size} results for ${texts.size} texts"
              )))
            case Right(b) =>
              limiter.reconcile(estimatedTokens, b.billedTokens)
              outcome = Some(Right(b.results.map(_.flatMap(vectorCheck))))
            case Left(f: RequestFailure.Unauthorized) =>
              stats.authFailures.incrementAndGet()
              outcome = Some(Left(f))
            case Left(f: RequestFailure.Refused) => outcome = Some(Left(f))
            case Left(f: RequestFailure.Retryable) =>
              last = Some(f)
              val j = jitter()
              val bounded = if (j.isNaN || j < 0.0) 0.0 else if (j >= 1.0) 0.999999 else j
              val delay = (policy.delayCeilingMs(attempt).toDouble * bounded).toLong
              if (attempt >= policy.maxAttempts || clock.nowMillis() + delay > latestStart)
                outcome = Some(Left(f))
              else if (delay > 0) sleeper.sleep(delay)
          }
      }
    }
    outcome.get
  }
}

/**
 * storage's [[TextEmbedder]] over an [[EmbeddingClient]], coalescing concurrent calls into one
 * model request. storage's worker embeds the texts of one received batch from
 * `embeddingWorker.concurrency` threads at once (`invokeAll`); the first caller of an open batch
 * leads it: it waits until the batch holds `client.maxBatchTexts` texts or `lingerMs` passed,
 * closes it, embeds all its texts with one [[EmbeddingClient.embedDocuments]] call, and hands each
 * caller its own result. With `maxBatchTexts` 1 (Bedrock) every call goes straight to the client.
 * So with `embeddingWorker.concurrency >= embeddingQueue.receiveBatchSize`, one received batch is
 * one Voyage request; with a lower concurrency, each wave of concurrent calls is one request.
 *
 * Every caller gets exactly one result for its own text, whatever happens to the leader (a throw
 * becomes a Transient failure for every text of the batch). The linger uses real time.
 */
final class BatchingTextEmbedder(client: EmbeddingClient, lingerMs: Long) extends TextEmbedder {
  def modelVersion: String = client.modelVersion
  def dimension: Int = client.dimension

  private final class Slot(val text: String) {
    @volatile var result: Option[Either[EmbedFailure, Vector[Float]]] = None
  }
  private final class Open {
    val slots = scala.collection.mutable.ArrayBuffer.empty[Slot]
    var closed = false
  }

  private val lock = new ReentrantLock
  private val full = lock.newCondition()
  private val done = lock.newCondition()
  private var open: Option[Open] = None

  /** Requests made (batches led), for tests and reports. */
  val batches = new java.util.concurrent.atomic.AtomicLong

  def embed(input: EmbeddingInput): Either[EmbedFailure, Vector[Float]] =
    if (client.maxBatchTexts <= 1)
      client.embedDocuments(Vector(input.text)).headOption
        .getOrElse(Left(EmbedFailure.Transient("no embedding result")))
    else coalesced(input.text)

  private def coalesced(text: String): Either[EmbedFailure, Vector[Float]] = {
    val slot = new Slot(text)
    lock.lock()
    val (batch, leader) =
      try {
        val b = open match {
          case Some(o) if !o.closed && o.slots.size < client.maxBatchTexts => (o, false)
          case _ =>
            val o = new Open
            open = Some(o)
            (o, true)
        }
        b._1.slots += slot
        if (b._1.slots.size >= client.maxBatchTexts) {
          b._1.closed = true
          if (open.contains(b._1)) open = None
          full.signalAll()
        }
        b
      } finally lock.unlock()
    if (leader) lead(batch)
    else await(slot)
  }

  /** Closes `batch` (under the lock) and returns its slots. */
  private def close(batch: Open): Vector[Slot] = {
    batch.closed = true
    if (open.contains(batch)) open = None
    batch.slots.toVector
  }

  private def lead(batch: Open): Either[EmbedFailure, Vector[Float]] = {
    var slots = Vector.empty[Slot]
    var results = Vector.empty[Either[EmbedFailure, Vector[Float]]]
    try {
      lock.lock()
      try {
        var left = TimeUnit.MILLISECONDS.toNanos(lingerMs)
        while (!batch.closed && left > 0) left = full.awaitNanos(left)
        slots = close(batch)
      } finally lock.unlock()
      batches.incrementAndGet()
      results =
        try {
          val rs = client.embedDocuments(slots.map(_.text))
          if (rs.size == slots.size) rs
          else slots.map(_ => Left(EmbedFailure.Transient("embedding result count mismatch")))
        } catch {
          case NonFatal(e) =>
            slots.map(_ =>
              Left(EmbedFailure.Transient(s"embedder threw ${e.getClass.getSimpleName}"))
            )
        }
    } finally {
      // Every caller of the batch gets a result, even when the leader was interrupted.
      lock.lock()
      try {
        val all = if (slots.isEmpty) close(batch) else slots
        all.zipWithIndex.foreach { case (s, i) =>
          if (s.result.isEmpty)
            s.result = Some(results.lift(i).getOrElse(
              Left(EmbedFailure.Transient("embedding batch interrupted"))
            ))
        }
        done.signalAll()
      } finally lock.unlock()
    }
    batch.slots.head.result.get
  }

  private def await(slot: Slot): Either[EmbedFailure, Vector[Float]] = {
    lock.lock()
    try {
      while (slot.result.isEmpty) done.await()
      slot.result.get
    } finally lock.unlock()
  }
}
