package scholarchain.storage.common

/** Wall-clock source, injectable so retry budgets are deterministic in tests. */
trait Clock {
  def nowMillis(): Long
}

object Clock {
  val system: Clock = new Clock {
    def nowMillis(): Long = System.currentTimeMillis()
  }
}

/** Waits between attempts, injectable so tests never sleep. */
trait Sleeper {
  def sleep(millis: Long): Unit
}

object Sleeper {
  val blocking: Sleeper = new Sleeper {
    def sleep(millis: Long): Unit = if (millis > 0) Thread.sleep(millis)
  }
}

/**
 * Retry policy for transient storage failures: capped exponential backoff with full jitter (delay
 * for attempt n >= 2 is `jitter * min(maxDelayMs, baseDelayMs * 2^(n-2))`, jitter in [0, 1)),
 * bounded by an attempt count and a total elapsed-time budget.
 *
 * Values come from `core` StorageRuntimeConfig `storageRuntime.retry` ([[RetryPolicy.fromConfig]]);
 * [[RetryPolicy.of]] rejects values outside the hard caps below, so a misconfigured deployment
 * cannot retry without bound.
 */
final case class RetryPolicy private (
    maxAttempts: Int,
    baseDelayMs: Long,
    maxDelayMs: Long,
    maxElapsedMs: Long
) {

  /** Upper bound of the backoff before attempt `attempt` (2-based; attempt 1 has no delay). */
  def ceilingMs(attempt: Int): Long =
    if (attempt <= 1) 0L
    else {
      val shift = math.min(attempt - 2, 30)
      math.min(maxDelayMs, baseDelayMs * (1L << shift))
    }
}

object RetryPolicy {

  /** Hard caps independent of configuration. */
  val MaxAttemptsCap = 10
  val MaxDelayCapMs = 30000L
  val MaxElapsedCapMs = 300000L

  def of(
      maxAttempts: Int,
      baseDelayMs: Long,
      maxDelayMs: Long,
      maxElapsedMs: Long
  ): Either[String, RetryPolicy] =
    if (maxAttempts < 1 || maxAttempts > MaxAttemptsCap)
      Left(s"maxAttempts must be within 1..$MaxAttemptsCap")
    else if (baseDelayMs < 1 || baseDelayMs > maxDelayMs)
      Left("baseDelayMs must be >= 1 and <= maxDelayMs")
    else if (maxDelayMs > MaxDelayCapMs) Left(s"maxDelayMs must be <= $MaxDelayCapMs")
    else if (maxElapsedMs < 1 || maxElapsedMs > MaxElapsedCapMs)
      Left(s"maxElapsedMs must be within 1..$MaxElapsedCapMs")
    else Right(RetryPolicy(maxAttempts, baseDelayMs, maxDelayMs, maxElapsedMs))

  /** The policy of `core` StorageRuntimeConfig `storageRuntime.retry`, within the hard caps. */
  def fromConfig(c: scholarchain.core.config.StorageRetryConfig): Either[String, RetryPolicy] =
    of(c.maxAttempts, c.baseDelayMs, c.maxDelayMs, c.maxElapsedMs)

  /** A policy that never retries (for operations whose bound is the answer, such as queries). */
  val noRetry: RetryPolicy = RetryPolicy(1, 1L, 1L, 1L)
}

/** The result of a retried operation, with the attempt count and the delays actually waited. */
final case class RetryOutcome[A](
    result: Either[StorageError, A],
    attempts: Int,
    delaysMs: Vector[Long]
)

/**
 * Runs an operation under a [[RetryPolicy]]. Only errors with `retryable = true` are retried; the
 * last error is returned when attempts or the elapsed budget run out. `jitter` must return values
 * in [0, 1); tests inject a fixed sequence.
 */
final class Retrier(
    policy: RetryPolicy,
    clock: Clock,
    sleeper: Sleeper,
    jitter: () => Double
) {

  def run[A](op: Int => Either[StorageError, A]): RetryOutcome[A] = {
    val start = clock.nowMillis()
    val delays = Vector.newBuilder[Long]
    var attempt = 1
    var result = op(attempt)
    var stop = false
    while (!stop && result.isLeft && result.left.exists(_.retryable)) {
      if (attempt >= policy.maxAttempts) stop = true
      else {
        val j = jitter()
        val bounded = if (j.isNaN || j < 0.0) 0.0 else if (j >= 1.0) 0.999999 else j
        val delay = (policy.ceilingMs(attempt + 1).toDouble * bounded).toLong
        val elapsed = clock.nowMillis() - start
        if (elapsed + delay > policy.maxElapsedMs) stop = true
        else {
          sleeper.sleep(delay)
          delays += delay
          attempt += 1
          result = op(attempt)
        }
      }
    }
    RetryOutcome(result, attempt, delays.result())
  }
}

object Retrier {
  def system(policy: RetryPolicy): Retrier =
    new Retrier(
      policy,
      Clock.system,
      Sleeper.blocking,
      () => java.util.concurrent.ThreadLocalRandom.current().nextDouble()
    )
}
