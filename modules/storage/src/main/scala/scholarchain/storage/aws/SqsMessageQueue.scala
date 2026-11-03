package scholarchain.storage.aws

import scala.jdk.CollectionConverters.*

import scholarchain.storage.aws.AwsErrors.CallKind
import scholarchain.storage.common.StorageError
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.queue.{
  DeleteOutcome,
  MessageQueue,
  OutgoingMessage,
  QueueAttributes,
  ReceivedMessage,
  RedrivePolicy,
  SendOutcome
}
import software.amazon.awssdk.services.sqs.SqsClient
import software.amazon.awssdk.services.sqs.model.{
  BatchResultErrorEntry,
  DeleteMessageBatchRequest,
  DeleteMessageBatchRequestEntry,
  GetQueueAttributesRequest,
  MessageSystemAttributeName,
  QueueAttributeName,
  ReceiveMessageRequest,
  SendMessageBatchRequest,
  SendMessageBatchRequestEntry
}

/**
 * [[MessageQueue]] on Amazon SQS standard queues (AWS SDK v2, sync client).
 *
 *   - Request limits are checked before sending, exactly as the fake checks them
 *     ([[MessageQueue.checkSendBatch]], [[MessageQueue.checkBody]] against the 1 MiB message limit,
 *     [[MessageQueue.checkReceive]], [[MessageQueue.checkDelete]]); queue URLs must be `aws`
 *     partition SQS URLs.
 *   - Batch entry failures map per entry: `SenderFault = true` is INVALID_REQUEST (the entry itself
 *     is wrong), otherwise TRANSIENT (retried by the caller).
 *   - ReceiveMessage asks for ApproximateReceiveCount; a message without it is CORRUPT.
 *   - The redrive policy is parsed from the RedrivePolicy JSON attribute (`maxReceiveCount` as a
 *     number or a string).
 *   - Long polling: the caller must keep the HTTP socket and attempt timeouts above the wait time
 *     ([[SqsMessageQueue.checkTimeouts]]).
 * The adapter does not retry; callers use the storage Retrier.
 */
final class SqsMessageQueue(client: SqsClient) extends MessageQueue {

  private def checkUrl(url: String): Either[StorageError, Unit] =
    if (MessageQueue.validQueueUrl(url)) Right(())
    else Left(StorageError.Invalid(s"queue URL '$url'"))

  private def entryError(e: BatchResultErrorEntry): StorageError = {
    val what = s"${e.code()}: ${Option(e.message()).getOrElse("")}"
    if (java.lang.Boolean.TRUE.equals(e.senderFault())) StorageError.Invalid(what)
    else StorageError.Transient(what)
  }

  def sendRequest(
      queueUrl: String,
      messages: Vector[OutgoingMessage]
  ): Either[StorageError, SendMessageBatchRequest] =
    for {
      _ <- checkUrl(queueUrl)
      _ <- MessageQueue.checkSendBatch(messages)
      _ <- messages
        .flatMap(m => MessageQueue.checkBody(m.body, ServiceLimits.SqsMessageMaxBytes.value))
        .headOption
        .toLeft(())
    } yield SendMessageBatchRequest
      .builder()
      .queueUrl(queueUrl)
      .entries(messages.map(m =>
        SendMessageBatchRequestEntry.builder().id(m.entryId).messageBody(m.body).build()
      ).asJava)
      .build()

  def sendBatch(
      queueUrl: String,
      messages: Vector[OutgoingMessage]
  ): Either[StorageError, SendOutcome] =
    sendRequest(queueUrl, messages).flatMap(req =>
      AwsErrors.call("sqs:SendMessageBatch", CallKind.Write, AwsErrors.sqs)(
        client.sendMessageBatch(req)
      ).map(r =>
        SendOutcome(
          r.successful().asScala.toVector.map(s => s.id() -> s.messageId()).toMap,
          r.failed().asScala.toVector.map(f => f.id() -> entryError(f)).toMap
        )
      )
    )

  def receiveRequest(
      queueUrl: String,
      maxMessages: Int,
      waitTimeSeconds: Int,
      visibilityTimeoutSeconds: Int
  ): Either[StorageError, ReceiveMessageRequest] =
    for {
      _ <- checkUrl(queueUrl)
      _ <- MessageQueue.checkReceive(maxMessages, waitTimeSeconds, visibilityTimeoutSeconds)
    } yield ReceiveMessageRequest
      .builder()
      .queueUrl(queueUrl)
      .maxNumberOfMessages(Integer.valueOf(maxMessages))
      .waitTimeSeconds(Integer.valueOf(waitTimeSeconds))
      .visibilityTimeout(Integer.valueOf(visibilityTimeoutSeconds))
      .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
      .build()

  def receive(
      queueUrl: String,
      maxMessages: Int,
      waitTimeSeconds: Int,
      visibilityTimeoutSeconds: Int
  ): Either[StorageError, Vector[ReceivedMessage]] =
    receiveRequest(queueUrl, maxMessages, waitTimeSeconds, visibilityTimeoutSeconds).flatMap(req =>
      AwsErrors.call("sqs:ReceiveMessage", CallKind.Read, AwsErrors.sqs)(
        client.receiveMessage(req)
      ).flatMap { r =>
        val msgs = r.messages().asScala.toVector
        if (msgs.size > maxMessages)
          Left(StorageError.Corrupt(s"${msgs.size} messages for maxMessages $maxMessages"))
        else {
          val decoded = msgs.map { m =>
            Option(m.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT))
              .flatMap(_.toIntOption)
              .filter(_ >= 1)
              .toRight(StorageError.Corrupt(s"message ${m.messageId()} has no receive count"))
              .map(rc => ReceivedMessage(m.messageId(), m.receiptHandle(), m.body(), rc))
          }
          decoded.collectFirst { case Left(e) => e }.toLeft(decoded.collect { case Right(x) => x })
        }
      }
    )

  def deleteBatch(
      queueUrl: String,
      entries: Vector[(String, String)]
  ): Either[StorageError, DeleteOutcome] =
    checkUrl(queueUrl).flatMap(_ => MessageQueue.checkDelete(entries)).flatMap { _ =>
      AwsErrors.call("sqs:DeleteMessageBatch", CallKind.Write, AwsErrors.sqs)(
        client.deleteMessageBatch(
          DeleteMessageBatchRequest
            .builder()
            .queueUrl(queueUrl)
            .entries(entries.map { case (id, handle) =>
              DeleteMessageBatchRequestEntry.builder().id(id).receiptHandle(handle).build()
            }.asJava)
            .build()
        )
      ).map(r =>
        DeleteOutcome(
          r.successful().asScala.toVector.map(_.id()).toSet,
          r.failed().asScala.toVector.map(f => f.id() -> entryError(f)).toMap
        )
      )
    }

  def attributes(queueUrl: String): Either[StorageError, QueueAttributes] =
    checkUrl(queueUrl).flatMap { _ =>
      AwsErrors.call("sqs:GetQueueAttributes", CallKind.Read, AwsErrors.sqs)(
        client.getQueueAttributes(
          GetQueueAttributesRequest
            .builder()
            .queueUrl(queueUrl)
            .attributeNames(SqsMessageQueue.AttributeNames.asJava)
            .build()
        )
      ).flatMap(r => SqsMessageQueue.decodeAttributes(r.attributes().asScala.toMap))
    }
}

object SqsMessageQueue {

  val AttributeNames: Vector[QueueAttributeName] = Vector(
    QueueAttributeName.QUEUE_ARN,
    QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
    QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE,
    QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_DELAYED,
    QueueAttributeName.VISIBILITY_TIMEOUT,
    QueueAttributeName.MESSAGE_RETENTION_PERIOD,
    QueueAttributeName.MAXIMUM_MESSAGE_SIZE,
    QueueAttributeName.REDRIVE_POLICY
  )

  /** RedrivePolicy JSON: `{"deadLetterTargetArn": "...", "maxReceiveCount": 5 | "5"}`. */
  def parseRedrive(json: String): Either[String, RedrivePolicy] =
    (try Right(ujson.read(json))
    catch { case scala.util.control.NonFatal(_) => Left("RedrivePolicy is not JSON") }).flatMap {
      v =>
        val arn = v.objOpt.flatMap(_.get("deadLetterTargetArn")).flatMap(_.strOpt)
        val max = v.objOpt.flatMap(_.get("maxReceiveCount")).flatMap {
          case ujson.Num(n) if n == math.rint(n) => Some(n.toInt)
          case ujson.Str(s) => s.toIntOption
          case _ => None
        }
        (arn, max) match {
          case (Some(a), Some(m)) if a.startsWith("arn:") && m >= 1 => Right(RedrivePolicy(a, m))
          case _ => Left(s"RedrivePolicy '$json' is malformed")
        }
    }

  def decodeAttributes(attrs: Map[QueueAttributeName, String])
      : Either[StorageError, QueueAttributes] = {
    def num(n: QueueAttributeName): Either[StorageError, Long] =
      attrs.get(n).flatMap(_.toLongOption).toRight(StorageError.Corrupt(s"attribute $n missing"))
    for {
      arn <-
        attrs.get(QueueAttributeName.QUEUE_ARN).toRight(StorageError.Corrupt("QueueArn missing"))
      visible <- num(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES)
      inFlight <- num(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE)
      delayed <- num(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_DELAYED)
      vt <- num(QueueAttributeName.VISIBILITY_TIMEOUT)
      retention <- num(QueueAttributeName.MESSAGE_RETENTION_PERIOD)
      size <- num(QueueAttributeName.MAXIMUM_MESSAGE_SIZE)
      redrive <- attrs.get(QueueAttributeName.REDRIVE_POLICY).filter(_.nonEmpty) match {
        case None => Right(None)
        case Some(j) => parseRedrive(j).map(Some(_)).left.map(StorageError.Corrupt(_))
      }
    } yield QueueAttributes(
      arn,
      visible,
      inFlight,
      delayed,
      vt.toInt,
      retention.toInt,
      size.toInt,
      redrive
    )
  }

  /**
   * A long poll of `waitTimeSeconds` needs the HTTP socket timeout and the API-call attempt timeout
   * to exceed it, or the client aborts a healthy wait ("ensure that the HTTP response timeout for
   * ReceiveMessage requests is longer than the WaitTimeSeconds parameter").
   */
  def checkTimeouts(http: HttpClientBounds, waitTimeSeconds: Int): Either[String, Unit] = {
    val waitMs = waitTimeSeconds * 1000L
    if (http.socketTimeoutMs.toLong <= waitMs)
      Left(s"socketTimeoutMs ${http.socketTimeoutMs} must exceed the receive wait ${waitMs}ms")
    else if (http.apiCallAttemptTimeoutMs.toLong <= waitMs)
      Left(
        s"apiCallAttemptTimeoutMs ${http.apiCallAttemptTimeoutMs} must exceed the receive wait ${waitMs}ms"
      )
    else Right(())
  }
}
