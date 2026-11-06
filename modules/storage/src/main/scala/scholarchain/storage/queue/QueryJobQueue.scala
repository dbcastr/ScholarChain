package scholarchain.storage.queue

import java.nio.charset.StandardCharsets

import scholarchain.core.config.{
  QueryServiceConfig,
  ServicesConfig,
  ServicesRuntimeConfig,
  StorageHttpConfig
}
import scholarchain.core.ids.{ContentHash, Hashing, JobId}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.QueryJobMessage
import scholarchain.storage.common.{RejectCode, RejectSink, RejectedRecord, Retrier, StorageError}
import scholarchain.storage.limits.ServiceLimits

/**
 * Bounds of the asynchronous query-job queue, built only from `servicesRuntime.query`
 * ([[QueryJobQueueBounds.fromConfig]]; no defaults, no other source): the job queue and its
 * dead-letter queue, the receives before SQS redrives a message (`jobMaxReceiveCount`), the
 * visibility timeout every receive sets (`jobVisibilityTimeoutSeconds`), the longest long poll
 * (`jobReceiveWaitTimeSeconds`), the most messages per receive (`jobReceiveBatchSize`), and the
 * deployed question bound (`maxQuestionCodePoints`) every message must satisfy.
 */
final case class QueryJobQueueBounds private (
    queueUrl: String,
    deadLetterQueueUrl: String,
    maxReceiveCount: Int,
    visibilityTimeoutSeconds: Int,
    receiveWaitTimeSeconds: Int,
    receiveBatchSize: Int,
    maxQuestionCodePoints: Int
)

object QueryJobQueueBounds {

  /** `servicesRuntime.query` checked together with `storageRuntime.http` (the long-poll rule). */
  def fromConfig(config: ServicesConfig): Either[String, QueryJobQueueBounds] =
    fromConfig(config.servicesRuntime.query, config.scholarChain.storageRuntime.http)

  /**
   * The bounds of a `servicesRuntime.query` section and the storage HTTP settings its long polls
   * must fit inside. The `core` reader already enforces these rules on loaded files; they are
   * re-checked because configuration records are plain case classes that can be built without the
   * reader, and storage refuses (never clamps) a value outside the documented SQS limits. Errors
   * name the configuration key and never echo a queue URL.
   */
  def fromConfig(
      query: QueryServiceConfig,
      http: StorageHttpConfig
  ): Either[String, QueryJobQueueBounds] = {
    val p = s"${ServicesRuntimeConfig.Section}.query"
    def range(key: String, v: Long, min: Long, max: Long): Option[String] =
      if (v < min || v > max) Some(s"$p.$key must be within $min..$max") else None
    val ranges = Vector(
      if (MessageQueue.validQueueUrl(query.jobQueueUrl)) None
      else Some(s"$p.jobQueueUrl is not an SQS standard queue URL"),
      if (MessageQueue.validQueueUrl(query.jobDeadLetterQueueUrl)) None
      else Some(s"$p.jobDeadLetterQueueUrl is not an SQS standard queue URL"),
      if (query.jobQueueUrl != query.jobDeadLetterQueueUrl) None
      else Some(s"$p.jobDeadLetterQueueUrl must differ from $p.jobQueueUrl"),
      range(
        "jobMaxReceiveCount",
        query.jobMaxReceiveCount,
        1,
        ServiceLimits.SqsMaxReceiveCountMax.value
      ),
      range(
        "jobVisibilityTimeoutSeconds",
        query.jobVisibilityTimeoutSeconds,
        1,
        ServiceLimits.SqsVisibilityTimeoutMaxSeconds.value
      ),
      range(
        "jobReceiveWaitTimeSeconds",
        query.jobReceiveWaitTimeSeconds,
        0,
        ServiceLimits.SqsWaitTimeMaxSeconds.value
      ),
      range(
        "jobReceiveBatchSize",
        query.jobReceiveBatchSize,
        1,
        ServiceLimits.SqsReceiveMaxMessages.value
      ),
      range("workerConcurrency", query.workerConcurrency, 1, 64),
      range("maxTimeoutMs", query.maxTimeoutMs, 1, 300000),
      range(
        "maxQuestionCodePoints",
        query.maxQuestionCodePoints,
        1,
        QueryJobMessage.MaxQuestionCodePoints.toLong
      )
    ).flatten
    // The visibility rule (`core` worstCaseJobBatchMs) needs its inputs in range first.
    val visibility =
      if (ranges.nonEmpty) Vector.empty
      else {
        val worst = ServicesRuntimeConfig.worstCaseJobBatchMs(
          query.jobReceiveBatchSize,
          query.workerConcurrency,
          query.maxTimeoutMs
        )
        if (query.jobVisibilityTimeoutSeconds.toLong * 1000L > worst) Vector.empty
        else
          Vector(
            s"$p.jobVisibilityTimeoutSeconds must exceed the worst-case batch time ${worst}ms " +
              s"(at least ${worst / 1000L + 1L}s)"
          )
      }
    val waitMs = query.jobReceiveWaitTimeSeconds.toLong * 1000L
    val longPoll = Vector(
      if (waitMs < http.socketTimeoutMs.toLong) None
      else
        Some(
          s"$p.jobReceiveWaitTimeSeconds: ${waitMs}ms must be below " +
            s"storageRuntime.http.socketTimeoutMs ${http.socketTimeoutMs}"
        ),
      if (waitMs < http.apiCallAttemptTimeoutMs.toLong) None
      else
        Some(
          s"$p.jobReceiveWaitTimeSeconds: ${waitMs}ms must be below " +
            s"storageRuntime.http.apiCallAttemptTimeoutMs ${http.apiCallAttemptTimeoutMs}"
        )
    ).flatten
    val errors = ranges ++ visibility ++ longPoll
    if (errors.nonEmpty) Left(errors.mkString("; "))
    else
      Right(
        QueryJobQueueBounds(
          query.jobQueueUrl,
          query.jobDeadLetterQueueUrl,
          query.jobMaxReceiveCount,
          query.jobVisibilityTimeoutSeconds,
          query.jobReceiveWaitTimeSeconds,
          query.jobReceiveBatchSize,
          query.maxQuestionCodePoints
        )
      )
  }
}

/**
 * One received, decoded and validated query-job message. `receiptHandle` belongs to this receive
 * ([[QueryJobQueue.ack]] needs it); `receiveCount` is SQS's ApproximateReceiveCount including this
 * receive, and `lastReceive` is true when SQS will redrive the message to the dead-letter queue
 * instead of delivering it again (`receiveCount >= jobMaxReceiveCount`), so a worker that fails now
 * should record the job as FAILED rather than requeue it.
 */
final case class ReceivedQueryJob(
    message: QueryJobMessage,
    messageId: String,
    receiptHandle: String,
    receiveCount: Int,
    lastReceive: Boolean
)

/**
 * One decoded, contract-valid query-job message received from the job dead-letter queue: its job's
 * message was received `jobMaxReceiveCount` times without being acked, so SQS redrove it (or a
 * worker's receive copied it there because it exceeded the deployed question bound). The worker
 * records the job as FAILED if it is not terminal yet, then [[QueryJobQueue.ackDeadLetter]]s it.
 * `receiptHandle` belongs to this dead-letter receive; `receiveCount` is SQS's
 * ApproximateReceiveCount as reported for this receive (informational only; no decision uses it).
 */
final case class DeadLetteredQueryJob(
    message: QueryJobMessage,
    messageId: String,
    receiptHandle: String,
    receiveCount: Int
)

/**
 * The asynchronous query-job queue on the [[MessageQueue]] port (SQS standard queue; the queues and
 * their redrive policy are Terraform resources).
 *
 *   - `enqueue`: the message must be valid (`core` validator, `questionHash` = ContentHash of the
 *     question) and within the deployed `maxQuestionCodePoints`; its body is the `core` JSON.
 *     Returns the SQS message ID. A per-entry send failure is returned as its error.
 *   - `receive(maxMessages, waitTimeSeconds)`: `maxMessages` 1..`jobReceiveBatchSize`,
 *     `waitTimeSeconds` 0..`jobReceiveWaitTimeSeconds`; every receive sets the configured
 *     visibility timeout. Each body is decoded and validated; a malformed message (not JSON, not a
 *     valid `query-job-message-v1`, or over the deployed question bound) is never returned and
 *     never silently dropped: as for the embedding queue, its body is copied to the dead-letter
 *     queue and the message is deleted, and one reject record (`MALFORMED_MESSAGE`, keyed by its
 *     job ID when readable, else `body-<sha256 of the body>`, with the body's content hash; the
 *     question text and queue URLs are never in the record) goes to the reject sink. Handling a
 *     malformed message never fails the receive and never discards the valid messages of the same
 *     receive: if the dead-letter copy or the delete fails (after the Retrier), the message is left
 *     in the queue, the reject record also carries `TRANSIENT_FAILURE` (retryable error) or
 *     `SERVICE_REJECTED` (permanent error, for example a missing `sqs:SendMessage` grant on the
 *     dead-letter queue) with the error code, and SQS redelivers it, so each later receive tries
 *     again until SQS redrives it to the dead-letter queue after `jobMaxReceiveCount` receives (at
 *     most `jobMaxReceiveCount` reject records per malformed message). The receive itself fails
 *     only when the ReceiveMessage call fails.
 *   - `ack(job)`: deletes the message with this receive's handle (a stale handle succeeds without
 *     deleting, as SQS does).
 *   - `receiveDeadLetters(maxMessages, waitTimeSeconds)`: the bounded drain of the job dead-letter
 *     queue, with the same bounds as `receive` (`maxMessages` 1..`jobReceiveBatchSize`,
 *     `waitTimeSeconds` 0..`jobReceiveWaitTimeSeconds`, visibility `jobVisibilityTimeoutSeconds`).
 *     Each body is decoded with the `core` contract (not the deployed question bound: a dead letter
 *     is never run, only failed, so a job whose message exceeded the bound is still identified and
 *     can be failed). A malformed dead-letter body is recorded to the reject sink (target
 *     `query-job-dead-letter-queue`, same key and hash rules) and deleted from the dead-letter
 *     queue; it is never returned and never sent anywhere (no re-dead-lettering). If that delete
 *     fails, the record also carries `TRANSIENT_FAILURE` / `SERVICE_REJECTED` and the message is
 *     left for a later drain (the dead-letter queue has no redrive; its retention bounds the
 *     repeats). The drain never sends a message.
 *   - `ackDeadLetter(job)`: deletes the dead letter from the dead-letter queue with this receive's
 *     handle, once the worker has recorded the job's terminal state.
 * Delivery is at least once on both queues: a message or dead letter can be received twice. Workers
 * must deduplicate against the job ledger (the job's state and `attempt` versus the message's
 * `attempt`; a dead letter of an already terminal job is only acked). Every call is wrapped in the
 * storage [[Retrier]].
 */
final class QueryJobQueue(
    queue: MessageQueue,
    val bounds: QueryJobQueueBounds,
    retrier: Retrier,
    rejects: RejectSink
) {
  val Target = "query-job-queue"
  val DeadLetterTarget = "query-job-dead-letter-queue"
  val Dataset = "query-job-message"

  private def checkMessage(m: QueryJobMessage): Either[StorageError, String] =
    if (m == null) Left(StorageError.Invalid("message is null"))
    else
      CoreJson.encode(m).left.map(e => StorageError.Invalid(describe(e.violations))).flatMap {
        json =>
          val bound = QueryJobMessage.checkQuestionBound(m, bounds.maxQuestionCodePoints)
          if (bound.nonEmpty) Left(StorageError.Invalid(describe(bound))) else Right(json)
      }

  private def describe(vs: Vector[scholarchain.core.validation.Violation]): String =
    vs.map(v => s"${v.path}=${v.code}").distinct.sorted.mkString(",")

  /** Sends one job message (see the class comment); returns the SQS message ID. */
  def enqueue(message: QueryJobMessage): Either[StorageError, String] =
    checkMessage(message).flatMap { body =>
      retrier
        .run(_ => queue.sendBatch(bounds.queueUrl, Vector(OutgoingMessage("job0", body))))
        .result
        .flatMap(out =>
          out.failed.get("job0") match {
            case Some(e) => Left(e)
            case None =>
              out.sent.get("job0").toRight(StorageError.Corrupt("send result names no message"))
          }
        )
    }

  /** Decoded, validated messages of one receive (see the class comment). */
  def receive(
      maxMessages: Int,
      waitTimeSeconds: Int
  ): Either[StorageError, Vector[ReceivedQueryJob]] =
    checkReceive(maxMessages, waitTimeSeconds).flatMap { _ =>
      retrier
        .run(_ =>
          queue.receive(
            bounds.queueUrl,
            maxMessages,
            waitTimeSeconds,
            bounds.visibilityTimeoutSeconds
          )
        )
        .result
        .map(_.flatMap { m =>
          decode(m.body) match {
            case Right(job) =>
              Some(ReceivedQueryJob(
                job,
                m.messageId,
                m.receiptHandle,
                m.receiveCount,
                m.receiveCount >= bounds.maxReceiveCount
              ))
            case Left(detail) =>
              deadLetter(m, detail)
              None
          }
        })
    }

  /** Decoded, contract-valid dead letters of one receive (see the class comment). */
  def receiveDeadLetters(
      maxMessages: Int,
      waitTimeSeconds: Int
  ): Either[StorageError, Vector[DeadLetteredQueryJob]] =
    checkReceive(maxMessages, waitTimeSeconds).flatMap { _ =>
      retrier
        .run(_ =>
          queue.receive(
            bounds.deadLetterQueueUrl,
            maxMessages,
            waitTimeSeconds,
            bounds.visibilityTimeoutSeconds
          )
        )
        .result
        .map(_.flatMap { m =>
          decodeContract(m.body) match {
            case Right(job) =>
              Some(DeadLetteredQueryJob(job, m.messageId, m.receiptHandle, m.receiveCount))
            case Left(detail) =>
              discardDeadLetter(m, detail)
              None
          }
        })
    }

  /** Deletes a dead letter whose job is terminal (see the class comment). */
  def ackDeadLetter(job: DeadLetteredQueryJob): Either[StorageError, Unit] =
    if (job == null || job.receiptHandle == null || job.receiptHandle.isEmpty)
      Left(StorageError.Invalid("a dead-lettered job with its receipt handle is required"))
    else deleteOne(bounds.deadLetterQueueUrl, job.receiptHandle)

  private def checkReceive(maxMessages: Int, waitTimeSeconds: Int): Either[StorageError, Unit] =
    if (maxMessages < 1 || maxMessages > bounds.receiveBatchSize)
      Left(StorageError.Invalid(s"maxMessages $maxMessages outside 1..${bounds.receiveBatchSize}"))
    else if (waitTimeSeconds < 0 || waitTimeSeconds > bounds.receiveWaitTimeSeconds)
      Left(StorageError.Invalid(
        s"waitTimeSeconds $waitTimeSeconds outside 0..${bounds.receiveWaitTimeSeconds}"
      ))
    else Right(())

  /** The `core` contract only (used for dead letters, which are failed, never run). */
  private def decodeContract(body: String): Either[String, QueryJobMessage] =
    CoreJson.decode[QueryJobMessage](Option(body).getOrElse("")).left.map(e =>
      describe(e.violations)
    )

  /** The `core` contract plus the deployed question bound (used for messages a worker runs). */
  private def decode(body: String): Either[String, QueryJobMessage] =
    decodeContract(body).flatMap { m =>
      val bound = QueryJobMessage.checkQuestionBound(m, bounds.maxQuestionCodePoints)
      if (bound.nonEmpty) Left(describe(bound)) else Right(m)
    }

  /** A job ID readable from a malformed body, for the reject key; never the question. */
  private def jobIdOf(body: String): Option[String] =
    (try Some(ujson.read(body))
    catch { case scala.util.control.NonFatal(_) => None })
      .flatMap(_.objOpt)
      .flatMap(_.get("jobId"))
      .flatMap(_.strOpt)
      .filter(JobId.isValid)

  /**
   * One reject record per handling of a malformed body. `failure` is the step that failed (after
   * the Retrier), if any: its code is in the detail and its retryability selects the extra reject
   * code. Error messages are never copied (they can name a queue URL).
   */
  private def recordMalformed(
      target: String,
      body: String,
      detail: String,
      outcome: String,
      failure: Option[StorageError]
  ): Unit = {
    val key = jobIdOf(body).getOrElse(
      "body-" + Hashing.sha256Hex(body.getBytes(StandardCharsets.UTF_8))
    )
    val extra = failure.toVector.map(e =>
      if (e.retryable) RejectCode.TransientFailure else RejectCode.ServiceRejected
    )
    rejects.reject(
      RejectedRecord.of(
        target,
        Dataset,
        key,
        RejectCode.MalformedMessage +: extra,
        s"$detail; $outcome",
        None,
        Some(ContentHash.ofText(body))
      )
    )
  }

  /**
   * Copies a malformed job message to the dead-letter queue and deletes it; on any failure leaves
   * it for SQS to redeliver and redrive. Never fails the receive (see the class comment).
   */
  private def deadLetter(m: ReceivedMessage, detail: String): Unit = {
    val body = Option(m.body).getOrElse("")
    val copied =
      if (body.isEmpty) Right(()) // nothing to copy; SQS never delivers an empty body
      else
        retrier
          .run(_ =>
            queue.sendBatch(bounds.deadLetterQueueUrl, Vector(OutgoingMessage("dlq0", body)))
          )
          .result
          .flatMap(r => r.failed.get("dlq0").toLeft(()))
    copied match {
      case Left(e) =>
        recordMalformed(
          Target,
          body,
          detail,
          s"dead-letter copy failed (${e.code}); left in the queue for SQS redrive",
          Some(e)
        )
      case Right(()) =>
        deleteOne(bounds.queueUrl, m.receiptHandle) match {
          case Right(()) => recordMalformed(Target, body, detail, "dead-lettered", None)
          case Left(e) =>
            recordMalformed(
              Target,
              body,
              detail,
              s"dead-lettered, delete failed (${e.code}); left in the queue for SQS redrive",
              Some(e)
            )
        }
    }
  }

  /** Records and deletes a malformed dead letter; never sends it anywhere. */
  private def discardDeadLetter(m: ReceivedMessage, detail: String): Unit = {
    val body = Option(m.body).getOrElse("")
    deleteOne(bounds.deadLetterQueueUrl, m.receiptHandle) match {
      case Right(()) => recordMalformed(DeadLetterTarget, body, detail, "deleted", None)
      case Left(e) =>
        recordMalformed(
          DeadLetterTarget,
          body,
          detail,
          s"delete failed (${e.code}); left in the dead-letter queue",
          Some(e)
        )
    }
  }

  private def deleteOne(queueUrl: String, receiptHandle: String): Either[StorageError, Unit] =
    retrier
      .run(_ => queue.deleteBatch(queueUrl, Vector("del0" -> receiptHandle)))
      .result
      .flatMap(r => r.failed.get("del0").toLeft(()))

  /** Deletes a processed job message (see the class comment). */
  def ack(job: ReceivedQueryJob): Either[StorageError, Unit] =
    if (job == null || job.receiptHandle == null || job.receiptHandle.isEmpty)
      Left(StorageError.Invalid("a received job with its receipt handle is required"))
    else deleteOne(bounds.queueUrl, job.receiptHandle)

  /** The Terraform-provisioned queues match the bounds (see the class comment). */
  def verify(): Either[StorageError, Unit] =
    retrier.run { _ =>
      for {
        dlqArn <- MessageQueue.arnOf(bounds.deadLetterQueueUrl).left.map(StorageError.Invalid(_))
        source <- queue.attributes(bounds.queueUrl)
        dlq <- queue.attributes(bounds.deadLetterQueueUrl)
        _ <- source.redrive match {
          case Some(RedrivePolicy(arn, max)) if arn == dlqArn && max == bounds.maxReceiveCount =>
            Right(())
          case _ =>
            Left(StorageError.Conflict(
              s"job queue redrive does not name the configured dead-letter queue after " +
                s"${bounds.maxReceiveCount} receives"
            ))
        }
        _ <-
          if (dlq.retentionSeconds > source.retentionSeconds) Right(())
          else
            Left(StorageError.Conflict(
              s"job dead-letter retention ${dlq.retentionSeconds}s must exceed the queue's " +
                s"${source.retentionSeconds}s"
            ))
      } yield ()
    }.result
}

object QueryJobQueue {

  /** The queue bounded by `servicesRuntime.query` (checked with `storageRuntime.http`). */
  def fromConfig(
      queue: MessageQueue,
      config: ServicesConfig,
      retrier: Retrier,
      rejects: RejectSink
  ): Either[String, QueryJobQueue] =
    QueryJobQueueBounds.fromConfig(config).map(b => new QueryJobQueue(queue, b, retrier, rejects))
}
