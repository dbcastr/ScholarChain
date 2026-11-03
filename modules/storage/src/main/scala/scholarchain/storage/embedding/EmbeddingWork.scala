package scholarchain.storage.embedding

import scholarchain.core.config.{
  EmbeddingQueueConfig,
  EmbeddingWorkerConfig,
  ScholarChainConfig,
  StorageHttpConfig
}
import scholarchain.core.ids.{ChunkId, ContentHash, Hashing, RunId, VersionLabel}
import scholarchain.storage.common.StorageError
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.queue.{MessageQueue, RedrivePolicy}
import scholarchain.storage.s3.S3Location

/**
 * Identity of one unit of embedding work: `ewk-` + SHA-256 over the domain tag
 * `scholarchain:storage:embedding-work:v1` and (run ID, index name, chunk ID, text hash, model
 * version), with the `core` Hashing preimage encoding. The same unit of the same run, text and
 * model is the same work, so enqueueing is idempotent per (run, unit, text hash, model version).
 */
object EmbeddingWorkId {
  val Prefix = "ewk-"
  val DomainTag = "scholarchain:storage:embedding-work:v1"

  def of(
      runId: String,
      indexName: String,
      chunkId: String,
      textHash: String,
      modelVersion: String
  ): String =
    Prefix + Hashing.digest(
      DomainTag,
      Vector(runId, indexName, chunkId, textHash, modelVersion).map(Hashing.str)
    )

  def isValid(id: String): Boolean =
    id != null && id.startsWith(Prefix) && Hashing.isHex64(id.substring(Prefix.length))
}

/**
 * The SQS message of one unit of embedding work (schema `embedding-work-v1`). It carries pointers
 * and hashes only, never text or embeddings: the work ID, the run, the target index and document
 * type, the chunk ID (the vector key), the `s3://` pointer to the stored
 * [[scholarchain.storage.s3.SemanticTextDocument]], the text hash and the embedding model version.
 * Encoded as compact JSON with keys in a fixed order, at most
 * [[EmbeddingWorkMessage.MaxBodyBytes]]. Decoding is strict: exactly these keys, all strings, every
 * field valid, and `workId` equal to its formula.
 */
final case class EmbeddingWorkMessage(
    schemaVersion: String,
    workId: String,
    runId: String,
    indexName: String,
    documentType: String,
    chunkId: String,
    textRef: String,
    textHash: String,
    modelVersion: String
)

object EmbeddingWorkMessage {
  val SchemaVersion = "embedding-work-v1"

  /** Self-imposed body bound, far below the SQS 1 MiB message limit. */
  val MaxBodyBytes = 2048

  val Keys: Vector[String] = Vector(
    "schemaVersion",
    "workId",
    "runId",
    "indexName",
    "documentType",
    "chunkId",
    "textRef",
    "textHash",
    "modelVersion"
  )

  def of(
      runId: String,
      indexName: String,
      documentType: String,
      chunkId: String,
      textRef: String,
      textHash: String,
      modelVersion: String
  ): Either[String, EmbeddingWorkMessage] = {
    val m = EmbeddingWorkMessage(
      SchemaVersion,
      EmbeddingWorkId.of(runId, indexName, chunkId, textHash, modelVersion),
      runId,
      indexName,
      documentType,
      chunkId,
      textRef,
      textHash,
      modelVersion
    )
    val errs = validate(m)
    if (errs.isEmpty) Right(m) else Left(errs.mkString("; "))
  }

  def validate(m: EmbeddingWorkMessage): Vector[String] = {
    val errs = Vector.newBuilder[String]
    if (m.schemaVersion != SchemaVersion) errs += s"schemaVersion '${m.schemaVersion}'"
    if (!RunId.isValid(m.runId)) errs += "runId malformed"
    if (!VersionLabel.isValid(m.indexName)) errs += "indexName is not versioned"
    if (m.documentType == null || !m.documentType.matches("[a-z][a-z0-9-]{0,62}"))
      errs += "documentType malformed"
    if (!ChunkId.isValid(m.chunkId)) errs += "chunkId malformed"
    if (S3Location.parse(m.textRef).isLeft) errs += "textRef is not an s3:// URI"
    if (!ContentHash.isValid(m.textHash)) errs += "textHash malformed"
    if (!ModelVersions.isValid(m.modelVersion)) errs += "modelVersion malformed"
    if (
      errs.result().isEmpty &&
      m.workId != EmbeddingWorkId.of(m.runId, m.indexName, m.chunkId, m.textHash, m.modelVersion)
    ) errs += "workId does not match its formula"
    val all = errs.result()
    if (all.isEmpty && MessageQueue.bodyBytes(encode(m)) > MaxBodyBytes)
      all :+ s"body exceeds $MaxBodyBytes bytes"
    else all
  }

  def encode(m: EmbeddingWorkMessage): String =
    ujson.write(
      ujson.Obj.from(
        Keys.zip(
          Vector(
            m.schemaVersion,
            m.workId,
            m.runId,
            m.indexName,
            m.documentType,
            m.chunkId,
            m.textRef,
            m.textHash,
            m.modelVersion
          )
        ).map { case (k, v) => k -> ujson.Str(v) }
      )
    )

  def decode(body: String): Either[String, EmbeddingWorkMessage] =
    (try Right(ujson.read(body))
    catch { case scala.util.control.NonFatal(e) => Left(s"not JSON: ${e.getClass.getSimpleName}") })
      .flatMap {
        case o: ujson.Obj =>
          val present = o.value.keySet.toSet
          if (present != Keys.toSet)
            Left(
              s"keys ${present.toVector.sorted.mkString(",")} != ${Keys.sorted.mkString(",")}"
            )
          else if (Keys.exists(k => o.value(k).strOpt.isEmpty)) Left("a field is not a string")
          else {
            val v = Keys.map(k => o.value(k).str)
            val m = EmbeddingWorkMessage(v(0), v(1), v(2), v(3), v(4), v(5), v(6), v(7), v(8))
            val errs = validate(m)
            if (errs.isEmpty) Right(m) else Left(errs.mkString("; "))
          }
        case _ => Left("not a JSON object")
      }

  /** The run ID of a body that may be otherwise malformed (to record a dead letter in its run). */
  def runIdOf(body: String): Option[String] =
    try ujson.read(body).objOpt.flatMap(_.get("runId")).flatMap(_.strOpt).filter(RunId.isValid)
    catch { case scala.util.control.NonFatal(_) => None }
}

/**
 * The embedding queue's names and bounds, built only from `core` configuration
 * ([[EmbeddingQueueBounds.fromConfig]]; no defaults, no other source):
 *   - `queueUrl`, `deadLetterQueueUrl` (`embeddingQueue.queueUrl`, `.deadLetterQueueUrl`): SQS
 *     standard queue URLs (Terraform resources), distinct;
 *   - `maxReceiveCount` (`embeddingQueue.maxReceiveCount`, 1..1000): receives before SQS redrives a
 *     message to the DLQ; must equal the source queue's redrive policy
 *     ([[EmbeddingQueueVerification]]);
 *   - `visibilityTimeoutSeconds` (`embeddingQueue.visibilityTimeoutSeconds`, 1..43200): applied on
 *     every receive; `* 1000` must exceed the worst-case processing time of one received batch
 *     (`core` `EmbeddingQueueConfig.checkVisibilityTimeout`, applied by the
 *     `fromConfig(config: ScholarChainConfig)` overload);
 *   - `receiveWaitTimeSeconds` (`embeddingQueue.receiveWaitTimeSeconds`, 0..20): long polling;
 *     `* 1000` must be below `storageRuntime.http.socketTimeoutMs` and `.apiCallAttemptTimeoutMs`;
 *   - `receiveBatchSize` (`embeddingQueue.receiveBatchSize`, 1..10): messages per receive;
 *   - `maxEnqueuePerRun` (`embeddingQueue.maxEnqueuePerRun`, 1..1,000,000): the backlog bound of
 *     one run (enforced across processes by the RunLedger budget item).
 */
final case class EmbeddingQueueBounds private (
    queueUrl: String,
    deadLetterQueueUrl: String,
    maxReceiveCount: Int,
    visibilityTimeoutSeconds: Int,
    receiveWaitTimeSeconds: Int,
    receiveBatchSize: Int,
    maxEnqueuePerRun: Int
)

object EmbeddingQueueBounds {
  val MaxEnqueuePerRunCap = 1000000

  /**
   * `embeddingQueue` checked together with `storageRuntime.http` (the long-poll rule) and with
   * `embeddingWorker` and `storageRuntime.retry` (the `core` visibility-timeout rule
   * `EmbeddingQueueConfig.checkVisibilityTimeout`: `visibilityTimeoutSeconds * 1000` must exceed
   * the worst-case processing time of one received batch, so a message is not redelivered while its
   * batch is still being embedded). Both rules are re-applied because configuration records can be
   * built or copied without the `core` reader.
   */
  def fromConfig(config: ScholarChainConfig): Either[String, EmbeddingQueueBounds] = {
    val visibility = EmbeddingQueueConfig
      .checkVisibilityTimeout(
        config.embeddingQueue,
        config.embeddingWorker,
        config.storageRuntime.retry,
        config.storageRuntime.http
      )
      .left
      .toOption
      .toVector
      .flatten
      .map(e => s"${e.path}: ${e.message}")
    fromConfig(config.embeddingQueue, config.storageRuntime.http) match {
      case Left(e) => Left((e +: visibility).mkString("; "))
      case Right(_) if visibility.nonEmpty => Left(visibility.mkString("; "))
      case right => right
    }
  }

  /**
   * The bounds of an `embeddingQueue` section and the storage HTTP settings it must fit inside. The
   * `core` reader already enforces these rules on loaded files; they are re-checked here because
   * the configuration records are plain case classes that can be built or copied without the
   * reader, and storage refuses (never clamps) a value outside the documented SQS limits
   * ([[ServiceLimits]]). Every error names its configuration key and never echoes a queue URL.
   */
  def fromConfig(
      queue: EmbeddingQueueConfig,
      http: StorageHttpConfig
  ): Either[String, EmbeddingQueueBounds] = {
    val p = EmbeddingQueueConfig.Section
    def range(key: String, v: Long, min: Long, max: Long): Option[String] =
      if (v < min || v > max) Some(s"$p.$key must be within $min..$max") else None
    val errors = Vector(
      if (MessageQueue.validQueueUrl(queue.queueUrl)) None
      else Some(s"$p.queueUrl is not an SQS standard queue URL"),
      if (MessageQueue.validQueueUrl(queue.deadLetterQueueUrl)) None
      else Some(s"$p.deadLetterQueueUrl is not an SQS standard queue URL"),
      if (queue.queueUrl != queue.deadLetterQueueUrl) None
      else Some(s"$p.deadLetterQueueUrl must differ from $p.queueUrl"),
      range("maxReceiveCount", queue.maxReceiveCount, 1, ServiceLimits.SqsMaxReceiveCountMax.value),
      range(
        "visibilityTimeoutSeconds",
        queue.visibilityTimeoutSeconds,
        1,
        ServiceLimits.SqsVisibilityTimeoutMaxSeconds.value
      ),
      range(
        "receiveWaitTimeSeconds",
        queue.receiveWaitTimeSeconds,
        0,
        ServiceLimits.SqsWaitTimeMaxSeconds.value
      ),
      range(
        "receiveBatchSize",
        queue.receiveBatchSize,
        1,
        ServiceLimits.SqsReceiveMaxMessages.value
      ),
      range("maxEnqueuePerRun", queue.maxEnqueuePerRun, 1, MaxEnqueuePerRunCap.toLong)
    ).flatten ++
      EmbeddingQueueConfig.checkLongPoll(queue, http).left.toOption.toVector.flatten.map(e =>
        s"${e.path}: ${e.message}"
      )
    if (errors.nonEmpty) Left(errors.mkString("; "))
    else
      Right(
        EmbeddingQueueBounds(
          queue.queueUrl,
          queue.deadLetterQueueUrl,
          queue.maxReceiveCount,
          queue.visibilityTimeoutSeconds,
          queue.receiveWaitTimeSeconds,
          queue.receiveBatchSize,
          queue.maxEnqueuePerRun
        )
      )
  }
}

/**
 * Bounds of one worker session, built only from the `embeddingWorker` configuration section
 * ([[EmbeddingWorkerBounds.fromConfig]]): at most `maxMessages` messages received
 * (`embeddingWorker.maxMessages`, 1..1,000,000), at most `maxDurationMs` wall time before it stops
 * receiving (`embeddingWorker.maxDurationMs`, 1..86,400,000), and at most `concurrency` embedding
 * calls in parallel (`embeddingWorker.concurrency`, 1..64; parallelism is also bounded by the
 * messages of one receive, `embeddingQueue.receiveBatchSize`).
 */
final case class EmbeddingWorkerBounds private (
    maxMessages: Int,
    maxDurationMs: Long,
    concurrency: Int
)

object EmbeddingWorkerBounds {
  val MaxMessagesCap = 1000000
  val MaxDurationCapMs = 86400000L
  val MaxConcurrencyCap = 64

  /** Re-checks the caps for the same reason as [[EmbeddingQueueBounds.fromConfig]]. */
  def fromConfig(worker: EmbeddingWorkerConfig): Either[String, EmbeddingWorkerBounds] = {
    val p = EmbeddingWorkerConfig.Section
    def range(key: String, v: Long, max: Long): Option[String] =
      if (v < 1 || v > max) Some(s"$p.$key must be within 1..$max") else None
    val errors = Vector(
      range("maxMessages", worker.maxMessages, MaxMessagesCap.toLong),
      range("maxDurationMs", worker.maxDurationMs, MaxDurationCapMs),
      range("concurrency", worker.concurrency, MaxConcurrencyCap.toLong)
    ).flatten
    if (errors.nonEmpty) Left(errors.mkString("; "))
    else Right(EmbeddingWorkerBounds(worker.maxMessages, worker.maxDurationMs, worker.concurrency))
  }
}

/**
 * Startup check of the Terraform-provisioned queues against the bounds: the source queue's redrive
 * policy must name the configured dead-letter queue with the configured `maxReceiveCount`, and the
 * dead-letter queue must retain messages longer than the source queue (standard queues keep the
 * original enqueue timestamp on redrive, so a shorter DLQ retention would silently drop dead
 * letters).
 */
object EmbeddingQueueVerification {

  def verify(queue: MessageQueue, bounds: EmbeddingQueueBounds): Either[StorageError, Unit] =
    for {
      dlqArn <- MessageQueue.arnOf(bounds.deadLetterQueueUrl).left.map(StorageError.Invalid(_))
      source <- queue.attributes(bounds.queueUrl)
      dlq <- queue.attributes(bounds.deadLetterQueueUrl)
      _ <- source.redrive match {
        case Some(RedrivePolicy(arn, max)) if arn == dlqArn && max == bounds.maxReceiveCount =>
          Right(())
        case other =>
          Left(StorageError.Conflict(
            s"queue ${bounds.queueUrl} redrive is $other; expected $dlqArn after " +
              s"${bounds.maxReceiveCount} receives"
          ))
      }
      _ <-
        if (dlq.retentionSeconds > source.retentionSeconds) Right(())
        else
          Left(StorageError.Conflict(
            s"dead-letter retention ${dlq.retentionSeconds}s must exceed the queue's " +
              s"${source.retentionSeconds}s"
          ))
    } yield ()
}
