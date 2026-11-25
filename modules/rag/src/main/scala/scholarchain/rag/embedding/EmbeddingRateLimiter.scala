package scholarchain.rag.embedding

import scholarchain.storage.common.{Clock, Sleeper}

/**
 * The client-side pace of one embedding provider, shared by every thread of one process (all
 * concurrent calls of embed-work, the direct path, or a service together). Two limits, both from
 * configuration:
 *   - `requestsPerMinute`: `models.bedrock.embeddingRequestsPerMinute` (Titan: 60, the account's
 *     not-adjustable on-demand quota L-26C560CE) or `models.voyage.requestsPerMinute`;
 *   - `tokensPerMinute` (Voyage only): `models.voyage.tokensPerMinute`.
 *
 * Algorithm (a generic cell rate algorithm with no burst allowance, so the pace is smooth rather
 * than a burst at the start of each minute): request starts are spaced at least `60000 /
 * requestsPerMinute` ms apart, and a request of `t` estimated tokens delays the next start by `t *
 * 60000 / tokensPerMinute` ms. So in any half-open window of 60 s at most `requestsPerMinute`
 * requests start, and the tokens started in it exceed `tokensPerMinute` by at most one request's
 * estimate. When a response reports more tokens than were estimated, [[reconcile]] moves the next
 * token slot by the difference.
 *
 * [[acquire]] reserves the earliest start slot and sleeps until it; it never reserves a slot later
 * than the caller's `latestStartMs` (the caller's time budget), and then returns Left with the slot
 * it would have had, so a caller never waits past its budget. It sleeps at most once (through the
 * injected [[Sleeper]]) and never polls, so a test clock and sleeper make it deterministic.
 * Thread-safe: reservations are serialized; sleeping happens outside the lock.
 */
final class EmbeddingRateLimiter(
    val requestsPerMinute: Int,
    val tokensPerMinute: Option[Long],
    clock: Clock,
    sleeper: Sleeper
) {
  require(requestsPerMinute >= 1, "requestsPerMinute must be >= 1")
  require(tokensPerMinute.forall(_ >= 1L), "tokensPerMinute must be >= 1")

  /** Milliseconds between request starts. */
  val requestIntervalMs: Double = 60000.0 / requestsPerMinute

  /** Milliseconds of pace per token (0 without a token limit). */
  val tokenIntervalMs: Double = tokensPerMinute.fold(0.0)(t => 60000.0 / t.toDouble)

  private var nextRequestAt = Double.NegativeInfinity
  private var nextTokenAt = Double.NegativeInfinity

  /**
   * Reserves the earliest start slot for one request of `estimatedTokens`, if it is not later than
   * `latestStartMs`: Right(start time), and the next slots move on. Otherwise Left(the slot it
   * would have had), and nothing changes.
   */
  def reserve(estimatedTokens: Long, latestStartMs: Long): Either[Long, Long] = synchronized {
    val now = clock.nowMillis().toDouble
    val start = math.max(now, math.max(nextRequestAt, nextTokenAt))
    val slot = math.ceil(start).toLong
    if (slot > latestStartMs) Left(slot)
    else {
      nextRequestAt = start + requestIntervalMs
      nextTokenAt = start + math.max(0L, estimatedTokens).toDouble * tokenIntervalMs
      Right(slot)
    }
  }

  /**
   * [[reserve]], then sleeps until the slot: Right(milliseconds waited), or Left(the slot) when it
   * would start after `latestStartMs` (no wait, no reservation).
   */
  def acquire(estimatedTokens: Long, latestStartMs: Long): Either[Long, Long] =
    reserve(estimatedTokens, latestStartMs).map { slot =>
      val wait = math.max(0L, slot - clock.nowMillis())
      if (wait > 0) sleeper.sleep(wait)
      wait
    }

  /** Moves the next token slot by the tokens a response reported beyond the estimate. */
  def reconcile(estimatedTokens: Long, actualTokens: Long): Unit =
    if (tokenIntervalMs > 0 && actualTokens > estimatedTokens) synchronized {
      nextTokenAt += (actualTokens - estimatedTokens).toDouble * tokenIntervalMs
    }
}
