package scholarchain.storage.aws

import scala.collection.mutable.{ArrayBuffer, Queue}
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*

import scholarchain.storage.StorageFixtures
import scholarchain.storage.aws.AwsErrors.CallKind
import scholarchain.storage.common.StorageError
import scholarchain.storage.queue.{OutgoingMessage, RedrivePolicy}
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider
import software.amazon.awssdk.services.sqs.SqsClient
import software.amazon.awssdk.services.sqs.model as sqsm

/**
 * The SQS adapter against a stub SDK client: the exact requests it sends, per-entry results,
 * receive-count decoding, redrive parsing, exception mapping, and client settings. No network.
 */
class SqsAdapterSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val Q = "https://sqs.us-east-1.amazonaws.com/123456789012/work"

  private final class StubSqs extends SqsClient {
    val sends = ArrayBuffer.empty[sqsm.SendMessageBatchRequest]
    val receives = ArrayBuffer.empty[sqsm.ReceiveMessageRequest]
    val deletes = ArrayBuffer.empty[sqsm.DeleteMessageBatchRequest]
    val failures = Queue.empty[Throwable]
    var failedSendIds: Map[String, Boolean] = Map.empty
    var messages: Vector[sqsm.Message] = Vector.empty
    var attrs: Map[sqsm.QueueAttributeName, String] = Map.empty
    def serviceName(): String = "sqs"
    def close(): Unit = ()
    private def maybeFail(): Unit = if (failures.nonEmpty) throw failures.dequeue()
    override def sendMessageBatch(r: sqsm.SendMessageBatchRequest)
        : sqsm.SendMessageBatchResponse = {
      sends += r
      maybeFail()
      val (bad, good) = r.entries().asScala.toVector.partition(e => failedSendIds.contains(e.id()))
      sqsm.SendMessageBatchResponse.builder()
        .successful(good.map(e =>
          sqsm.SendMessageBatchResultEntry.builder().id(e.id()).messageId(s"mid-${e.id()}").build()
        ).asJava)
        .failed(bad.map(e =>
          sqsm.BatchResultErrorEntry.builder().id(
            e.id()
          ).code("X").senderFault(java.lang.Boolean.valueOf(failedSendIds(e.id()))).build()
        ).asJava)
        .build()
    }
    override def receiveMessage(r: sqsm.ReceiveMessageRequest): sqsm.ReceiveMessageResponse = {
      receives += r
      maybeFail()
      sqsm.ReceiveMessageResponse.builder().messages(messages.asJava).build()
    }
    override def deleteMessageBatch(r: sqsm.DeleteMessageBatchRequest)
        : sqsm.DeleteMessageBatchResponse = {
      deletes += r
      maybeFail()
      sqsm.DeleteMessageBatchResponse.builder()
        .successful(r.entries().asScala.map(e =>
          sqsm.DeleteMessageBatchResultEntry.builder().id(e.id()).build()
        ).asJava)
        .build()
    }
    override def getQueueAttributes(r: sqsm.GetQueueAttributesRequest)
        : sqsm.GetQueueAttributesResponse = {
      maybeFail()
      sqsm.GetQueueAttributesResponse.builder().attributes(attrs.asJava).build()
    }
  }

  private def msg(id: String, body: String, rc: Option[String]): sqsm.Message = {
    val b = sqsm.Message.builder().messageId(id).receiptHandle(s"rh-$id").body(body)
    rc.fold(b)(c =>
      b.attributes(Map(sqsm.MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT -> c).asJava)
    ).build()
  }

  test("SendMessageBatch carries the bodies; per-entry failures map by sender fault") {
    val stub = new StubSqs
    val q = new SqsMessageQueue(stub)
    stub.failedSendIds = Map("b" -> true, "c" -> false)
    val out = q.sendBatch(
      Q,
      Vector(OutgoingMessage("a", "1"), OutgoingMessage("b", "2"), OutgoingMessage("c", "3"))
    )
      .fold(e => fail(e.toString), identity)
    assertEquals(out.sent, Map("a" -> "mid-a"))
    assert(out.failed("b").isInstanceOf[StorageError.Invalid])
    assert(out.failed("c").isInstanceOf[StorageError.Transient])
    val req = stub.sends.head
    assertEquals(req.queueUrl(), Q)
    assertEquals(
      req.entries().asScala.map(e => e.id() -> e.messageBody()).toVector,
      Vector("a" -> "1", "b" -> "2", "c" -> "3")
    )
    // Local limits: refused before any request.
    val before = stub.sends.size
    assert(q.sendBatch(Q, (0 until 11).toVector.map(i => OutgoingMessage(s"e$i", "x"))).isLeft)
    assert(q.sendBatch(Q, Vector(OutgoingMessage("a", "x" * 1048577))).isLeft)
    assert(q.sendBatch("https://example.org/q", Vector(OutgoingMessage("a", "x"))).isLeft)
    assert(q.sendBatch(Q, Vector(OutgoingMessage("a", "bad\u0000"))).isLeft)
    assertEquals(stub.sends.size, before)
  }

  test("ReceiveMessage asks for the receive count, long-polls, and refuses messages without it") {
    val stub = new StubSqs
    val q = new SqsMessageQueue(stub)
    stub.messages = Vector(msg("m1", "body", Some("3")))
    assertEquals(
      q.receive(Q, 10, 20, 300),
      Right(Vector(scholarchain.storage.queue.ReceivedMessage("m1", "rh-m1", "body", 3)))
    )
    val r = stub.receives.head
    assertEquals(
      (
        r.maxNumberOfMessages().intValue(),
        r.waitTimeSeconds().intValue(),
        r.visibilityTimeout().intValue()
      ),
      (10, 20, 300)
    )
    assertEquals(
      r.messageSystemAttributeNames().asScala.toVector,
      Vector(sqsm.MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
    )
    stub.messages = Vector(msg("m2", "body", None))
    assert(q.receive(Q, 1, 0, 30).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    stub.messages = Vector(msg("m3", "b", Some("1")), msg("m4", "b", Some("1")))
    assert(q.receive(Q, 1, 0, 30).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    assert(q.receive(Q, 11, 0, 30).isLeft)
    assert(q.receive(Q, 1, 21, 30).isLeft)
  }

  test("DeleteMessageBatch sends the receipt handles; queue attributes decode the redrive policy") {
    val stub = new StubSqs
    val q = new SqsMessageQueue(stub)
    assertEquals(
      q.deleteBatch(Q, Vector("d0" -> "rh-1", "d1" -> "rh-2")).map(_.deleted),
      Right(Set("d0", "d1"))
    )
    assertEquals(
      stub.deletes.head.entries().asScala.map(_.receiptHandle()).toVector,
      Vector("rh-1", "rh-2")
    )
    import sqsm.QueueAttributeName.*
    val base = Map(
      QUEUE_ARN -> "arn:aws:sqs:us-east-1:123456789012:work",
      APPROXIMATE_NUMBER_OF_MESSAGES -> "7",
      APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE -> "2",
      APPROXIMATE_NUMBER_OF_MESSAGES_DELAYED -> "0",
      VISIBILITY_TIMEOUT -> "300",
      MESSAGE_RETENTION_PERIOD -> "345600",
      MAXIMUM_MESSAGE_SIZE -> "1048576"
    )
    stub.attrs = base +
      (REDRIVE_POLICY ->
        """{"deadLetterTargetArn":"arn:aws:sqs:us-east-1:123456789012:work-dlq","maxReceiveCount":"5"}""")
    val a = q.attributes(Q).fold(e => fail(e.toString), identity)
    assertEquals(
      (a.approximateVisible, a.approximateInFlight, a.visibilityTimeoutSeconds),
      (7L, 2L, 300)
    )
    assertEquals(a.redrive, Some(RedrivePolicy("arn:aws:sqs:us-east-1:123456789012:work-dlq", 5)))
    assertEquals(
      SqsMessageQueue.parseRedrive("""{"deadLetterTargetArn":"arn:x","maxReceiveCount":4}"""),
      Right(RedrivePolicy("arn:x", 4))
    )
    stub.attrs = base + (REDRIVE_POLICY -> "{}")
    assert(q.attributes(Q).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    stub.attrs = base
    assertEquals(q.attributes(Q).map(_.redrive), Right(None))
    stub.attrs = base - QUEUE_ARN
    assert(q.attributes(Q).isLeft)
  }

  test("SQS exceptions map onto the storage taxonomy; throttling is retried like the fake") {
    val cases: Vector[(Throwable, String)] = Vector(
      sqsm.RequestThrottledException.builder().statusCode(400).build() -> "THROTTLED",
      sqsm.KmsThrottledException.builder().statusCode(400).build() -> "THROTTLED",
      sqsm.QueueDoesNotExistException.builder().statusCode(400).build() -> "NOT_FOUND",
      sqsm.OverLimitException.builder().statusCode(403).build() -> "LIMIT_EXCEEDED",
      sqsm.BatchRequestTooLongException.builder().statusCode(400).build() -> "LIMIT_EXCEEDED",
      sqsm.TooManyEntriesInBatchRequestException.builder().statusCode(400).build() ->
        "LIMIT_EXCEEDED",
      sqsm.EmptyBatchRequestException.builder().statusCode(400).build() -> "INVALID_REQUEST",
      sqsm.InvalidMessageContentsException.builder().statusCode(400).build() -> "INVALID_REQUEST",
      sqsm.ReceiptHandleIsInvalidException.builder().statusCode(400).build() -> "INVALID_REQUEST",
      sqsm.KmsAccessDeniedException.builder().statusCode(400).build() -> "ACCESS_DENIED",
      sqsm.SqsException.builder().statusCode(500).build() -> "TRANSIENT"
    )
    cases.foreach { case (e, expected) =>
      assertEquals(AwsErrors.sqs("op", CallKind.Write, e).code, expected, e.getClass.getSimpleName)
    }
    val stub = new StubSqs
    stub.failures.enqueue(sqsm.RequestThrottledException.builder().statusCode(400).build())
    stub.messages = Vector(msg("m1", "b", Some("1")))
    val out = retrier().run(_ => new SqsMessageQueue(stub).receive(Q, 1, 0, 30))
    assertEquals((out.result.map(_.size), out.attempts), (Right(1), 2))
  }

  test("the SQS client is bounded like the other storage clients; long polls fit the timeouts") {
    val http = HttpClientBounds.of(8, 2000, 30000, 2000, 60000L, 40000, 25000).toOption.get
    val spec = AwsClientSpec.of(
      "us-east-1",
      AnonymousCredentialsProvider.create(),
      http
    ).fold(e => fail(e), identity)
    val c = AwsClients.sqs(spec)
    try {
      val oc = c.serviceClientConfiguration().overrideConfiguration()
      assertEquals(c.serviceClientConfiguration().region().id(), "us-east-1")
      assertEquals(oc.retryStrategy().toScala.map(_.maxAttempts()), Some(1))
    } finally c.close()
    assertEquals(SqsMessageQueue.checkTimeouts(http, 20), Right(()))
    val short = HttpClientBounds.of(8, 2000, 10000, 2000, 60000L, 40000, 25000).toOption.get
    assert(SqsMessageQueue.checkTimeouts(short, 20).isLeft)
    val shortAttempt = HttpClientBounds.of(8, 2000, 30000, 2000, 60000L, 40000, 15000).toOption.get
    assert(SqsMessageQueue.checkTimeouts(shortAttempt, 20).isLeft)
  }
}
