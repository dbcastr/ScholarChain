package scholarchain.core.config

import Collect.*

/**
 * `embeddingQueue`: the bounded embedding work queue (Amazon SQS) and its redrive policy. Every key
 * is required; none is defaulted.
 *   - `queueUrl`, `deadLetterQueueUrl`: environment-specific placeholders (exactly one
 *     `${SCHOLARCHAIN_...}` each). The resolved value must be a standard SQS queue URL
 *     `https://sqs.<region>.amazonaws.com/<12-digit account>/<name>` with `<name>` matching
 *     `[A-Za-z0-9_-]{1,80}` (FIFO `.fifo` names are not accepted), and the two URLs must differ.
 *   - `maxReceiveCount` in 1..1000: receives before SQS moves a message to the dead-letter queue.
 *   - `visibilityTimeoutSeconds` in 1..43200. Where `embeddingWorker` and `storageRuntime` are also
 *     read (`ScholarChainConfig`), `visibilityTimeoutSeconds * 1000` must be strictly greater than
 *     the worst-case time a worker needs for one received batch; see
 *     `EmbeddingQueueConfig.checkVisibilityTimeout`.
 *   - `receiveWaitTimeSeconds` in 0..20: long-poll wait. Where `storageRuntime.http` is also read
 *     (`ScholarChainConfig`), `receiveWaitTimeSeconds * 1000` must be strictly less than both
 *     `storageRuntime.http.socketTimeoutMs` and `storageRuntime.http.apiCallAttemptTimeoutMs`; see
 *     `EmbeddingQueueConfig.checkLongPoll`.
 *   - `receiveBatchSize` in 1..10: messages per ReceiveMessage request.
 *   - `maxEnqueuePerRun` in 1..1000000: the most work items one run may enqueue.
 */
final case class EmbeddingQueueConfig(
    queueUrl: String,
    deadLetterQueueUrl: String,
    maxReceiveCount: Int,
    visibilityTimeoutSeconds: Int,
    receiveWaitTimeSeconds: Int,
    receiveBatchSize: Int,
    maxEnqueuePerRun: Int
)
object EmbeddingQueueConfig {
  val Section = "embeddingQueue"
  val MaxReceiveCount = 1000
  val MaxVisibilityTimeoutSeconds = 43200
  val MaxReceiveWaitTimeSeconds = 20
  val MaxReceiveBatchSize = 10
  val MaxEnqueuePerRun = 1000000

  /** Standard (non-FIFO) SQS queue URL; matched against the whole resolved value. */
  val QueueUrlPattern: scala.util.matching.Regex =
    """https://sqs\.[a-z]{2,}(-[a-z]+)*-[0-9]{1,2}\.amazonaws\.com/[0-9]{12}/[A-Za-z0-9_-]{1,80}""".r

  def isQueueUrl(s: String): Boolean = QueueUrlPattern.pattern.matcher(s).matches()

  private def queueUrl(doc: ConfigDocument, path: String): R[String] =
    doc.envString(path).flatMap { u =>
      if (isQueueUrl(u)) Right(u)
      else
        Left(
          Vector(
            ConfigError(
              path,
              "expected an SQS queue URL https://sqs.<region>.amazonaws.com/<12-digit account>/<name> with name [A-Za-z0-9_-]{1,80}"
            )
          )
        )
    }

  def from(doc: ConfigDocument): R[EmbeddingQueueConfig] = {
    val p = Section
    val url = queueUrl(doc, s"$p.queueUrl")
    val dlq = queueUrl(doc, s"$p.deadLetterQueueUrl")
    val receives = intInRange(doc, s"$p.maxReceiveCount", 1, MaxReceiveCount)
    val visibility =
      intInRange(doc, s"$p.visibilityTimeoutSeconds", 1, MaxVisibilityTimeoutSeconds)
    val wait = intInRange(doc, s"$p.receiveWaitTimeSeconds", 0, MaxReceiveWaitTimeSeconds)
    val batch = intInRange(doc, s"$p.receiveBatchSize", 1, MaxReceiveBatchSize)
    val enqueue = intInRange(doc, s"$p.maxEnqueuePerRun", 1, MaxEnqueuePerRun)
    val distinct = (url, dlq) match {
      case (Right(u), Right(d)) =>
        require(
          u != d,
          s"$p.deadLetterQueueUrl",
          "deadLetterQueueUrl must differ from queueUrl"
        )
      case _ => Right(())
    }
    build(url, dlq, receives, visibility, wait, batch, enqueue, distinct)(
      EmbeddingQueueConfig(
        get(url),
        get(dlq),
        get(receives),
        get(visibility),
        get(wait),
        get(batch),
        get(enqueue)
      )
    )
  }

  /**
   * Cross-section rule: a long poll must end before the storage HTTP client gives up on the call,
   * so `receiveWaitTimeSeconds * 1000` is strictly less than `http.socketTimeoutMs` and
   * `http.apiCallAttemptTimeoutMs`. Each violated bound is one error at
   * `embeddingQueue.receiveWaitTimeSeconds`.
   */
  def checkLongPoll(queue: EmbeddingQueueConfig, http: StorageHttpConfig): R[Unit] = {
    val waitMs = queue.receiveWaitTimeSeconds.toLong * 1000L
    val path = s"$Section.receiveWaitTimeSeconds"
    val socket = require(
      waitMs < http.socketTimeoutMs.toLong,
      path,
      "receiveWaitTimeSeconds * 1000 must be < storageRuntime.http.socketTimeoutMs"
    )
    val attempt = require(
      waitMs < http.apiCallAttemptTimeoutMs.toLong,
      path,
      "receiveWaitTimeSeconds * 1000 must be < storageRuntime.http.apiCallAttemptTimeoutMs"
    )
    build(socket, attempt)(())
  }

  /**
   * Worst-case wall-clock milliseconds a worker needs to process one received batch, from existing
   * configuration only:
   * {{{
   * rounds   = ceil(receiveBatchSize / min(concurrency, receiveBatchSize))
   * perChain = maxAttempts * apiCallTimeoutMs + (maxAttempts - 1) * maxDelayMs
   * worst    = rounds * perChain
   * }}}
   * `rounds` is the number of sequential waves of at most `min(concurrency, receiveBatchSize)`
   * parallel messages. `perChain` bounds one retried call: every attempt is bounded by
   * `storageRuntime.http.apiCallTimeoutMs` and every backoff before attempts 2..maxAttempts by
   * `storageRuntime.retry.maxDelayMs` (the jittered delay never exceeds it). Backoff is inside each
   * wave, so it is multiplied by `rounds`. `retry.maxElapsedMs` is deliberately not used: the
   * retrier checks it only before sleeping, so an attempt started just inside the budget can still
   * run a full `apiCallTimeoutMs`. The result is at most 10 * (10 * 300000 + 9 * 30000) = 32700000,
   * below the 43200 s visibility maximum, so every in-range configuration can satisfy the rule.
   *
   * Requires `receiveBatchSize >= 1`, `concurrency >= 1`, `maxAttempts >= 1`, `apiCallTimeoutMs >=
   * 1` and `maxDelayMs >= 0` (guaranteed by the section readers); otherwise throws
   * IllegalArgumentException.
   */
  def worstCaseBatchMs(
      receiveBatchSize: Int,
      concurrency: Int,
      retry: StorageRetryConfig,
      http: StorageHttpConfig
  ): Long = {
    if (
      receiveBatchSize < 1 || concurrency < 1 || retry.maxAttempts < 1 ||
      http.apiCallTimeoutMs < 1 || retry.maxDelayMs < 0
    )
      throw new IllegalArgumentException(
        "worstCaseBatchMs needs receiveBatchSize, concurrency, maxAttempts, apiCallTimeoutMs >= 1 and maxDelayMs >= 0"
      )
    val batch = receiveBatchSize.toLong
    val parallel = math.min(concurrency.toLong, batch)
    val rounds = (batch + parallel - 1L) / parallel
    val attempts = retry.maxAttempts.toLong
    val perChain = attempts * http.apiCallTimeoutMs.toLong + (attempts - 1L) * retry.maxDelayMs
    rounds * perChain
  }

  /**
   * The smallest `visibilityTimeoutSeconds` satisfying `visibilityTimeoutSeconds * 1000 >
   * worstCaseBatchMs(...)`, that is `floor(worst / 1000) + 1`.
   */
  def minVisibilityTimeoutSeconds(
      receiveBatchSize: Int,
      concurrency: Int,
      retry: StorageRetryConfig,
      http: StorageHttpConfig
  ): Long = worstCaseBatchMs(receiveBatchSize, concurrency, retry, http) / 1000L + 1L

  /**
   * Cross-section rule: a received message must stay invisible for longer than the worst-case time
   * a worker needs for its whole batch, or it is redelivered mid-processing (duplicate work and
   * repeated embedding cost). `visibilityTimeoutSeconds * 1000` must be strictly greater than
   * [[worstCaseBatchMs]] of `queue.receiveBatchSize`, `worker.concurrency`, `retry` and `http`. A
   * violation is one error at `embeddingQueue.visibilityTimeoutSeconds` naming the computed
   * minimum. Values outside the readers' ranges (possible only for programmatically built configs)
   * are reported at their own paths instead of evaluating the rule.
   */
  def checkVisibilityTimeout(
      queue: EmbeddingQueueConfig,
      worker: EmbeddingWorkerConfig,
      retry: StorageRetryConfig,
      http: StorageHttpConfig
  ): R[Unit] = {
    val ranges = build(
      require(queue.receiveBatchSize >= 1, s"$Section.receiveBatchSize", "must be >= 1"),
      require(
        worker.concurrency >= 1,
        s"${EmbeddingWorkerConfig.Section}.concurrency",
        "must be >= 1"
      ),
      require(retry.maxAttempts >= 1, "storageRuntime.retry.maxAttempts", "must be >= 1"),
      require(retry.maxDelayMs >= 0, "storageRuntime.retry.maxDelayMs", "must be >= 0"),
      require(http.apiCallTimeoutMs >= 1, "storageRuntime.http.apiCallTimeoutMs", "must be >= 1")
    )(())
    ranges.flatMap { _ =>
      val worst = worstCaseBatchMs(queue.receiveBatchSize, worker.concurrency, retry, http)
      val minimum = worst / 1000L + 1L
      require(
        queue.visibilityTimeoutSeconds.toLong * 1000L > worst,
        s"$Section.visibilityTimeoutSeconds",
        s"visibilityTimeoutSeconds * 1000 must be > the worst-case batch processing time ${worst} ms " +
          "(ceil(receiveBatchSize / min(embeddingWorker.concurrency, receiveBatchSize)) * " +
          "(storageRuntime.retry.maxAttempts * storageRuntime.http.apiCallTimeoutMs + " +
          "(storageRuntime.retry.maxAttempts - 1) * storageRuntime.retry.maxDelayMs)); " +
          s"minimum visibilityTimeoutSeconds is $minimum"
      )
    }
  }
}

/**
 * `embeddingWorker`: bounds of one embedding worker run. Every key is required; none is defaulted.
 *   - `maxMessages` in 1..1000000: the most queue messages one run processes.
 *   - `maxDurationMs` in 1..86400000: wall-clock budget of one run.
 *   - `concurrency` in 1..64: messages processed in parallel.
 */
final case class EmbeddingWorkerConfig(maxMessages: Int, maxDurationMs: Long, concurrency: Int)
object EmbeddingWorkerConfig {
  val Section = "embeddingWorker"
  val MaxMessages = 1000000
  val MaxDurationMs = 86400000L
  val MaxConcurrency = 64

  def from(doc: ConfigDocument): R[EmbeddingWorkerConfig] = {
    val p = Section
    val messages = intInRange(doc, s"$p.maxMessages", 1, MaxMessages)
    val duration = longInRange(doc, s"$p.maxDurationMs", 1L, MaxDurationMs)
    val concurrency = intInRange(doc, s"$p.concurrency", 1, MaxConcurrency)
    build(messages, duration, concurrency)(
      EmbeddingWorkerConfig(get(messages), get(duration), get(concurrency))
    )
  }
}
