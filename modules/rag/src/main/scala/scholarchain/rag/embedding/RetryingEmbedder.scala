package scholarchain.rag.embedding

import java.util.concurrent.atomic.AtomicLong

import scala.util.control.NonFatal

import scholarchain.storage.common.{Retrier, StorageError}
import scholarchain.storage.embedding.{EmbedFailure, EmbeddingInput, TextEmbedder}

/**
 * A [[TextEmbedder]] that retries transient model failures (Bedrock throttling, 5xx, model and
 * client timeouts, network errors; see [[BedrockErrors]]) under storage's retry policy
 * (`storageRuntime.retry`: attempts, jittered exponential backoff, elapsed budget), the same policy
 * the direct path uses. Permanent failures (validation, access, unknown model, an input the codec
 * refuses) are returned at once.
 *
 * On the queued path this keeps a throttled message inside its visibility timeout: the `core` rule
 * `EmbeddingQueueConfig.checkVisibilityTimeout` already sizes
 * `embeddingQueue.visibilityTimeoutSeconds` for `maxAttempts` attempts of
 * `storageRuntime.http.apiCallTimeoutMs` plus `maxAttempts - 1` backoffs per message. When the
 * retries are exhausted the worker leaves the message for SQS to redeliver, and SQS moves it to the
 * dead-letter queue after `embeddingQueue.maxReceiveCount` receives.
 *
 * Thread-safe: the retrier keeps no state between calls, and the counter is atomic.
 */
final class RetryingEmbedder(inner: TextEmbedder, retrier: Retrier) extends TextEmbedder {

  /** Model calls made after a transient failure (attempts beyond the first, summed over inputs). */
  val retries = new AtomicLong

  def modelVersion: String = inner.modelVersion
  def dimension: Int = inner.dimension

  def embed(input: EmbeddingInput): Either[EmbedFailure, Vector[Float]] = {
    // The retrier runs every attempt on the calling thread, so a local variable suffices.
    var last: Option[EmbedFailure] = None
    val outcome = retrier.run { attempt =>
      if (attempt > 1) { retries.incrementAndGet(); () }
      val r =
        try inner.embed(input)
        catch {
          case NonFatal(e) =>
            Left(EmbedFailure.Transient(s"embedder threw ${e.getClass.getSimpleName}"))
        }
      r match {
        case Right(v) => Right(v)
        case Left(f: EmbedFailure.Transient) =>
          last = Some(f); Left(StorageError.Throttled(f.message))
        case Left(f: EmbedFailure.Permanent) =>
          last = Some(f); Left(StorageError.Invalid(f.message))
      }
    }
    outcome.result.left.map(e => last.getOrElse(EmbedFailure.Transient(e.toString)))
  }
}
