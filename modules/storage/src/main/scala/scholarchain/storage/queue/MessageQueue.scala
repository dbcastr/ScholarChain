package scholarchain.storage.queue

import java.nio.charset.StandardCharsets

import scholarchain.storage.common.{Clock, StorageError}
import scholarchain.storage.limits.ServiceLimits

/** One entry of a send batch: a batch-unique entry ID and the message body. */
final case class OutgoingMessage(entryId: String, body: String)

/** Per-entry results of a send batch: entry ID -> message ID, entry ID -> error. */
final case class SendOutcome(sent: Map[String, String], failed: Map[String, StorageError])

/**
 * One received message. `receiptHandle` is the handle of this receive (a later receive of the same
 * message has another one); `receiveCount` is SQS's ApproximateReceiveCount, including this
 * receive.
 */
final case class ReceivedMessage(
    messageId: String,
    receiptHandle: String,
    body: String,
    receiveCount: Int
)

/** Per-entry results of a delete batch. */
final case class DeleteOutcome(deleted: Set[String], failed: Map[String, StorageError])

/** A queue's redrive policy: the dead-letter queue ARN and the receives allowed before redrive. */
final case class RedrivePolicy(deadLetterTargetArn: String, maxReceiveCount: Int)

/** The queue attributes the worker and the backlog metrics read (approximate counts). */
final case class QueueAttributes(
    queueArn: String,
    approximateVisible: Long,
    approximateInFlight: Long,
    approximateDelayed: Long,
    visibilityTimeoutSeconds: Int,
    retentionSeconds: Int,
    maximumMessageBytes: Int,
    redrive: Option[RedrivePolicy]
)

/**
 * Message-queue port (Amazon SQS standard queues). Queues, their dead-letter queues and redrive
 * policies are Terraform resources (infra-engineer); this port only sends, receives, deletes and
 * describes. Every adapter checks the request limits before sending, exactly as the fake does:
 * 1..10 entries per batch with distinct entry IDs of up to 80 `[A-Za-z0-9_-]` characters, each body
 * 1 byte..1 MiB of SQS-permitted characters, at most 1 MiB per send batch; receive 1..10 messages,
 * wait 0..20 s, visibility 0..43,200 s. The port does not retry; callers wrap calls in the storage
 * Retrier.
 */
trait MessageQueue {
  def sendBatch(
      queueUrl: String,
      messages: Vector[OutgoingMessage]
  ): Either[StorageError, SendOutcome]

  def receive(
      queueUrl: String,
      maxMessages: Int,
      waitTimeSeconds: Int,
      visibilityTimeoutSeconds: Int
  ): Either[StorageError, Vector[ReceivedMessage]]

  /** Deletes by (entry ID, receipt handle); a stale handle may succeed without deleting (SQS). */
  def deleteBatch(
      queueUrl: String,
      entries: Vector[(String, String)]
  ): Either[StorageError, DeleteOutcome]

  def attributes(queueUrl: String): Either[StorageError, QueueAttributes]
}

/** Local request checks shared by the fake and the SQS adapter. */
object MessageQueue {
  private val EntryIdGrammar = "[A-Za-z0-9_-]{1,80}"

  /**
   * Standard queue URLs of the `aws` partition:
   * `https://sqs.<region>.amazonaws.com/<account>/<name>`. The same language as the `core`
   * configuration grammar `EmbeddingQueueConfig.QueueUrlPattern` (so a URL the configuration
   * accepts is never refused here), with capture groups for the ARN.
   */
  private val QueueUrlGrammar =
    """https://sqs\.([a-z]{2,}(?:-[a-z]+)*-[0-9]{1,2})\.amazonaws\.com/([0-9]{12})/([A-Za-z0-9_-]{1,80})""".r

  def validQueueUrl(url: String): Boolean =
    url != null && QueueUrlGrammar.pattern.matcher(url).matches()

  /** The queue ARN of a queue URL (used to compare a redrive target with the configured DLQ). */
  def arnOf(url: String): Either[String, String] = url match {
    case QueueUrlGrammar(region, account, name) => Right(s"arn:aws:sqs:$region:$account:$name")
    case _ => Left(s"'$url' is not an SQS queue URL")
  }

  /** Whether every character is one SQS accepts in a message body. */
  def validBodyChars(body: String): Boolean = {
    var i = 0
    var ok = true
    while (ok && i < body.length) {
      val cp = body.codePointAt(i)
      ok = cp == 0x9 || cp == 0xa || cp == 0xd ||
        (cp >= 0x20 && cp <= 0xd7ff) ||
        (cp >= 0xe000 && cp <= 0xfffd) ||
        (cp >= 0x10000 && cp <= 0x10ffff)
      i += Character.charCount(cp)
    }
    ok
  }

  def bodyBytes(body: String): Int = body.getBytes(StandardCharsets.UTF_8).length

  /** Request-level checks of a send batch (whole-request errors, as SQS returns them). */
  def checkSendBatch(messages: Vector[OutgoingMessage]): Either[StorageError, Unit] = {
    val ids = messages.map(_.entryId)
    if (messages.isEmpty) Left(StorageError.Invalid("empty batch request"))
    else if (messages.size > ServiceLimits.SqsBatchMaxEntries.value)
      Left(StorageError.LimitExceeded(
        s"${messages.size} entries > ${ServiceLimits.SqsBatchMaxEntries.value} per batch"
      ))
    else if (ids.exists(id => id == null || !id.matches(EntryIdGrammar)))
      Left(StorageError.Invalid("batch entry IDs are 1..80 characters of [A-Za-z0-9_-]"))
    else if (ids.distinct.size != ids.size)
      Left(StorageError.Invalid("batch entry IDs not distinct"))
    else if (
      messages.map(m => Option(m.body).map(bodyBytes).getOrElse(0).toLong).sum >
        ServiceLimits.SqsBatchPayloadMaxBytes.value
    ) Left(StorageError.LimitExceeded("batch payload exceeds 1 MiB"))
    else Right(())
  }

  /** Per-message body check: 1 byte..`maxBytes`, permitted characters only. */
  def checkBody(body: String, maxBytes: Long): Option[StorageError] =
    if (body == null || body.isEmpty) Some(StorageError.Invalid("empty message body"))
    else if (bodyBytes(body) > maxBytes)
      Some(StorageError.LimitExceeded(s"message body is ${bodyBytes(body)} bytes > $maxBytes"))
    else if (!validBodyChars(body))
      Some(StorageError.Invalid("message body has characters SQS does not accept"))
    else None

  def checkReceive(
      maxMessages: Int,
      waitTimeSeconds: Int,
      visibilityTimeoutSeconds: Int
  ): Either[StorageError, Unit] =
    if (maxMessages < 1 || maxMessages > ServiceLimits.SqsReceiveMaxMessages.value)
      Left(StorageError.Invalid(s"maxMessages $maxMessages outside 1..10"))
    else if (waitTimeSeconds < 0 || waitTimeSeconds > ServiceLimits.SqsWaitTimeMaxSeconds.value)
      Left(StorageError.Invalid(s"waitTimeSeconds $waitTimeSeconds outside 0..20"))
    else if (
      visibilityTimeoutSeconds < 0 ||
      visibilityTimeoutSeconds > ServiceLimits.SqsVisibilityTimeoutMaxSeconds.value
    ) Left(
      StorageError.Invalid(s"visibilityTimeoutSeconds $visibilityTimeoutSeconds outside 0..43200")
    )
    else Right(())

  def checkDelete(entries: Vector[(String, String)]): Either[StorageError, Unit] = {
    val ids = entries.map(_._1)
    if (entries.isEmpty) Left(StorageError.Invalid("empty batch request"))
    else if (entries.size > ServiceLimits.SqsBatchMaxEntries.value)
      Left(StorageError.LimitExceeded(s"${entries.size} entries > 10 per batch"))
    else if (ids.exists(id => id == null || !id.matches(EntryIdGrammar)))
      Left(StorageError.Invalid("batch entry IDs are 1..80 characters of [A-Za-z0-9_-]"))
    else if (ids.distinct.size != ids.size)
      Left(StorageError.Invalid("batch entry IDs not distinct"))
    else if (entries.exists(e => e._2 == null || e._2.isEmpty))
      Left(StorageError.Invalid("empty receipt handle"))
    else Right(())
  }
}

/**
 * In-memory SQS standard queues with the semantics the embedding path relies on:
 *   - request limits as [[MessageQueue]] documents them; bodies over the queue's maximum message
 *     size or with forbidden characters fail per entry;
 *   - visibility timeout: a received message is invisible until `now + visibility`; each receive
 *     increments its receive count and issues a new receipt handle;
 *   - redrive: when a receive would make the receive count exceed the redrive policy's
 *     `maxReceiveCount`, the message moves to the dead-letter queue instead of being returned (its
 *     original send time is kept, as for standard queues);
 *   - deletes need the latest receipt handle: a stale handle succeeds and deletes nothing; an
 *     unknown handle is INVALID_REQUEST (ReceiptHandleIsInvalid);
 *   - retention: messages older than the queue's retention disappear;
 *   - in-flight limit: a receive with 120,000 messages in flight is LIMIT_EXCEEDED (OverLimit);
 *   - at-least-once delivery, made deterministic: [[injectDuplicateDeliveries]] returns the next
 *     messages without starting their visibility timeout (a concurrent receive gets them again),
 *     and [[injectLostDeletes]] makes the next deletes succeed while a copy survives;
 *   - injectable failures for retry tests.
 * Long polling does not block: an empty queue answers immediately. Time is the injected clock.
 */
final class InMemoryMessageQueue(clock: Clock) extends MessageQueue {

  private final case class QueueState(
      url: String,
      visibilityTimeoutSeconds: Int,
      retentionSeconds: Int,
      maxMessageBytes: Int,
      redrive: Option[(String, Int)]
  )

  private final class Msg(
      val id: String,
      val body: String,
      val sentAtMs: Long,
      var receiveCount: Int,
      var visibleAtMs: Long,
      var latestHandle: Option[String]
  )

  private val queues = scala.collection.mutable.LinkedHashMap.empty[String, QueueState]
  private val messages =
    scala.collection.mutable.Map.empty[String, scala.collection.mutable.ArrayBuffer[Msg]]
  private val handles = scala.collection.mutable.Map.empty[String, (String, String)]
  private val injected = scala.collection.mutable.Queue.empty[StorageError]
  private var duplicateDeliveries = 0
  private var lostDeletes = 0
  private var nextId = 0L
  private var sends = 0
  private var receives = 0
  private var deletes = 0

  def sendRequests: Int = synchronized(sends)
  def receiveRequests: Int = synchronized(receives)
  def deleteRequests: Int = synchronized(deletes)

  /**
   * A queue as Terraform would create it; `redrive` is (dead-letter queue URL, maxReceiveCount).
   */
  def createQueue(
      url: String,
      visibilityTimeoutSeconds: Int,
      retentionSeconds: Int,
      maxMessageBytes: Int,
      redrive: Option[(String, Int)]
  ): Unit = synchronized {
    require(MessageQueue.validQueueUrl(url), s"queue URL $url")
    require(
      visibilityTimeoutSeconds >= 0 &&
        visibilityTimeoutSeconds <= ServiceLimits.SqsVisibilityTimeoutMaxSeconds.value
    )
    require(
      retentionSeconds >= ServiceLimits.SqsRetentionMinSeconds.value &&
        retentionSeconds <= ServiceLimits.SqsRetentionMaxSeconds.value
    )
    require(maxMessageBytes >= 1024 && maxMessageBytes <= ServiceLimits.SqsMessageMaxBytes.value)
    redrive.foreach { case (dlq, max) =>
      require(queues.contains(dlq), s"dead-letter queue $dlq must exist first")
      require(max >= 1 && max <= ServiceLimits.SqsMaxReceiveCountMax.value)
    }
    queues.update(
      url,
      QueueState(url, visibilityTimeoutSeconds, retentionSeconds, maxMessageBytes, redrive)
    )
    messages.getOrElseUpdate(url, scala.collection.mutable.ArrayBuffer.empty)
    ()
  }

  def injectFailures(errors: StorageError*): Unit = synchronized { injected.enqueueAll(errors); () }

  /** The next `n` delivered messages stay visible (they will be delivered again). */
  def injectDuplicateDeliveries(n: Int): Unit = synchronized { duplicateDeliveries += n }

  /** The next `n` successful deletes leave a copy that is delivered again after its timeout. */
  def injectLostDeletes(n: Int): Unit = synchronized { lostDeletes += n }

  /** Test view: (message ID, body, receive count) of every message in a queue, in send order. */
  def contents(url: String): Vector[(String, String, Int)] = synchronized {
    expire()
    messages.get(
      url
    ).map(_.toVector.map(m => (m.id, m.body, m.receiveCount))).getOrElse(Vector.empty)
  }

  private def queue(url: String): Either[StorageError, QueueState] =
    queues.get(url).toRight(StorageError.NotFound(s"queue $url does not exist"))

  private def nextInjected(): Either[StorageError, Unit] =
    if (injected.nonEmpty) Left(injected.dequeue()) else Right(())

  private def expire(): Unit = {
    val now = clock.nowMillis()
    queues.values.foreach { q =>
      messages(q.url).filterInPlace(m => now - m.sentAtMs < q.retentionSeconds * 1000L)
    }
  }

  private def newId(prefix: String): String = { nextId += 1; f"$prefix-$nextId%08d" }

  def sendBatch(
      queueUrl: String,
      batch: Vector[OutgoingMessage]
  ): Either[StorageError, SendOutcome] = synchronized {
    sends += 1
    for {
      _ <- nextInjected()
      q <- queue(queueUrl)
      _ <- MessageQueue.checkSendBatch(batch)
    } yield {
      val now = clock.nowMillis()
      val results = batch.map { m =>
        MessageQueue.checkBody(m.body, q.maxMessageBytes.toLong) match {
          case Some(e) => m.entryId -> Left(e)
          case None =>
            val msg = new Msg(newId("msg"), m.body, now, 0, now, None)
            messages(queueUrl) += msg
            m.entryId -> Right(msg.id)
        }
      }
      SendOutcome(
        results.collect { case (id, Right(mid)) => id -> mid }.toMap,
        results.collect { case (id, Left(e)) => id -> e }.toMap
      )
    }
  }

  def receive(
      queueUrl: String,
      maxMessages: Int,
      waitTimeSeconds: Int,
      visibilityTimeoutSeconds: Int
  ): Either[StorageError, Vector[ReceivedMessage]] = synchronized {
    receives += 1
    for {
      _ <- nextInjected()
      q <- queue(queueUrl)
      _ <- MessageQueue.checkReceive(maxMessages, waitTimeSeconds, visibilityTimeoutSeconds)
      _ <- {
        expire()
        val now = clock.nowMillis()
        val inFlight = messages(queueUrl).count(_.visibleAtMs > now)
        if (inFlight >= ServiceLimits.SqsInFlightMax.value)
          Left(StorageError.LimitExceeded("OverLimit: too many messages in flight"))
        else Right(())
      }
    } yield {
      val now = clock.nowMillis()
      val out = Vector.newBuilder[ReceivedMessage]
      var taken = 0
      val candidates = messages(queueUrl).toVector.filter(_.visibleAtMs <= now)
      val it = candidates.iterator
      while (taken < maxMessages && it.hasNext) {
        val m = it.next()
        val count = m.receiveCount + 1
        q.redrive match {
          case Some((dlq, max)) if count > max =>
            messages(queueUrl) -= m
            m.latestHandle = None
            m.visibleAtMs = now
            messages(dlq) += m
          case _ =>
            m.receiveCount = count
            val handle = newId(s"rh-${m.id}")
            m.latestHandle = Some(handle)
            handles.update(handle, (queueUrl, m.id))
            if (duplicateDeliveries > 0) duplicateDeliveries -= 1
            else m.visibleAtMs = now + visibilityTimeoutSeconds * 1000L
            out += ReceivedMessage(m.id, handle, m.body, count)
            taken += 1
        }
      }
      out.result()
    }
  }

  def deleteBatch(
      queueUrl: String,
      entries: Vector[(String, String)]
  ): Either[StorageError, DeleteOutcome] = synchronized {
    deletes += 1
    for {
      _ <- nextInjected()
      _ <- queue(queueUrl)
      _ <- MessageQueue.checkDelete(entries)
    } yield {
      val results = entries.map { case (entryId, handle) =>
        handles.get(handle) match {
          case None => entryId -> Some(StorageError.Invalid("ReceiptHandleIsInvalid"))
          case Some((url, _)) if url != queueUrl =>
            entryId -> Some(StorageError.Invalid("ReceiptHandleIsInvalid for this queue"))
          case Some((_, id)) =>
            messages(queueUrl).find(_.id == id) match {
              case Some(m) if m.latestHandle.contains(handle) =>
                if (lostDeletes > 0) lostDeletes -= 1
                else messages(queueUrl) -= m
              case _ => () // already deleted, or a stale handle: success without effect
            }
            entryId -> None
        }
      }
      DeleteOutcome(
        results.collect { case (id, None) => id }.toSet,
        results.collect { case (id, Some(e)) => id -> e }.toMap
      )
    }
  }

  def attributes(queueUrl: String): Either[StorageError, QueueAttributes] = synchronized {
    for {
      _ <- nextInjected()
      q <- queue(queueUrl)
      arn <- MessageQueue.arnOf(queueUrl).left.map(StorageError.Invalid(_))
      redrive <- q.redrive match {
        case None => Right(None)
        case Some((dlq, max)) =>
          MessageQueue.arnOf(dlq).left.map(StorageError.Invalid(_)).map(a =>
            Some(RedrivePolicy(a, max))
          )
      }
    } yield {
      expire()
      val now = clock.nowMillis()
      val ms = messages(queueUrl)
      QueueAttributes(
        arn,
        ms.count(_.visibleAtMs <= now).toLong,
        ms.count(_.visibleAtMs > now).toLong,
        0L,
        q.visibilityTimeoutSeconds,
        q.retentionSeconds,
        q.maxMessageBytes,
        redrive
      )
    }
  }
}
