package scholarchain.storage.queue

import scholarchain.storage.StorageFixtures.FakeClock
import scholarchain.storage.common.StorageError
import scholarchain.storage.limits.ServiceLimits

/** The in-memory SQS fake enforces the service semantics the embedding path depends on. */
class MessageQueueSuite extends munit.FunSuite {

  private val Q = "https://sqs.us-east-1.amazonaws.com/123456789012/work"
  private val Dlq = "https://sqs.us-east-1.amazonaws.com/123456789012/work-dlq"

  private def env(maxReceives: Int = 2, maxBytes: Int = 1048576) = {
    val clock = new FakeClock(0L)
    val q = new InMemoryMessageQueue(clock)
    q.createQueue(Dlq, 30, 1209600, 1048576, None)
    q.createQueue(Q, 30, 3600, maxBytes, Some(Dlq -> maxReceives))
    (clock, q)
  }

  private def send(q: InMemoryMessageQueue, bodies: String*): SendOutcome =
    q.sendBatch(Q, bodies.toVector.zipWithIndex.map { case (b, i) => OutgoingMessage(s"e$i", b) })
      .fold(e => fail(e.toString), identity)

  test("batch limits: 1..10 entries, distinct well-formed entry IDs, 1 MiB per batch") {
    val (_, q) = env()
    assert(q.sendBatch(Q, Vector.empty).left.exists(_.isInstanceOf[StorageError.Invalid]))
    val eleven = (0 until 11).toVector.map(i => OutgoingMessage(s"e$i", "x"))
    assert(q.sendBatch(Q, eleven).left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    assert(q.sendBatch(Q, Vector(OutgoingMessage("a", "x"), OutgoingMessage("a", "y"))).isLeft)
    assert(q.sendBatch(Q, Vector(OutgoingMessage("bad id!", "x"))).isLeft)
    assert(q.sendBatch(Q, Vector(OutgoingMessage("x" * 81, "x"))).isLeft)
    val big = "y" * 200000
    val sixBig = (0 until 6).toVector.map(i => OutgoingMessage(s"e$i", big))
    assert(q.sendBatch(Q, sixBig).left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    assertEquals(q.contents(Q), Vector.empty)
    assertEquals(ServiceLimits.SqsBatchMaxEntries.value, 10L)
  }

  test("message size and content: per-entry failures, the rest of the batch is sent") {
    val (_, q) = env(maxBytes = 1024)
    val out = send(q, "ok", "z" * 1025, "bad\u0001char", "")
    assertEquals(out.sent.keySet, Set("e0"))
    assert(out.failed("e1").isInstanceOf[StorageError.LimitExceeded])
    assert(out.failed("e2").isInstanceOf[StorageError.Invalid])
    assert(out.failed("e3").isInstanceOf[StorageError.Invalid])
    assertEquals(q.contents(Q).map(_._2), Vector("ok"))
  }

  test(
    "visibility timeout hides a received message; receive count and receipt handle change per receive"
  ) {
    val (clock, q) = env(maxReceives = 5)
    send(q, "m")
    val r1 = q.receive(Q, 10, 0, 30).toOption.get
    assertEquals(r1.map(_.receiveCount), Vector(1))
    assertEquals(q.receive(Q, 10, 0, 30), Right(Vector.empty))
    clock.now += 29999
    assertEquals(q.receive(Q, 10, 0, 30), Right(Vector.empty))
    clock.now += 1
    val r2 = q.receive(Q, 10, 0, 30).toOption.get
    assertEquals(r2.map(_.receiveCount), Vector(2))
    assertNotEquals(r2.head.receiptHandle, r1.head.receiptHandle)
    assertEquals(r2.head.messageId, r1.head.messageId)
    val attrs = q.attributes(Q).toOption.get
    assertEquals((attrs.approximateVisible, attrs.approximateInFlight), (0L, 1L))
  }

  test("deletes need the latest receipt handle; a stale one succeeds and deletes nothing") {
    val (clock, q) = env(maxReceives = 5)
    send(q, "m")
    val old = q.receive(Q, 1, 0, 0).toOption.get.head
    val latest = q.receive(Q, 1, 0, 30).toOption.get.head
    assertEquals(q.deleteBatch(Q, Vector("a" -> old.receiptHandle)).map(_.deleted), Right(Set("a")))
    assertEquals(q.contents(Q).size, 1)
    assertEquals(
      q.deleteBatch(Q, Vector("b" -> latest.receiptHandle)).map(_.deleted),
      Right(Set("b"))
    )
    assertEquals(q.contents(Q), Vector.empty)
    val unknown = q.deleteBatch(Q, Vector("c" -> "never-issued")).toOption.get
    assert(unknown.failed("c").isInstanceOf[StorageError.Invalid])
    clock.now += 60000
    assertEquals(q.receive(Q, 10, 0, 30), Right(Vector.empty))
  }

  test("redrive: after maxReceiveCount receives the next receive moves the message to the DLQ") {
    val (clock, q) = env(maxReceives = 2)
    send(q, "poison", "fine")
    val first = q.receive(Q, 10, 0, 30).toOption.get
    q.deleteBatch(Q, Vector("f" -> first.find(_.body == "fine").get.receiptHandle))
    clock.now += 31000
    assertEquals(q.receive(Q, 10, 0, 30).map(_.map(_.receiveCount)), Right(Vector(2)))
    clock.now += 31000
    assertEquals(q.receive(Q, 10, 0, 30), Right(Vector.empty))
    assertEquals(q.contents(Q), Vector.empty)
    assertEquals(q.contents(Dlq).map(m => (m._2, m._3)), Vector("poison" -> 2))
    assertEquals(
      q.attributes(Q).map(_.redrive),
      Right(Some(RedrivePolicy("arn:aws:sqs:us-east-1:123456789012:work-dlq", 2)))
    )
  }

  test("retention: messages older than the retention period disappear (DLQ keeps the send time)") {
    val (clock, q) = env(maxReceives = 1)
    send(q, "old")
    q.receive(Q, 1, 0, 0)
    clock.now += 1000
    q.receive(Q, 1, 0, 0) // exceeds maxReceiveCount = 1: moved to the DLQ
    assertEquals(q.contents(Dlq).size, 1)
    clock.now += 1209600L * 1000
    assertEquals(q.contents(Dlq), Vector.empty)
    send(q, "young")
    clock.now += 3600L * 1000
    assertEquals(q.contents(Q), Vector.empty)
  }

  test("at-least-once: duplicate deliveries and lost deletes are injectable and deterministic") {
    val (clock, q) = env(maxReceives = 10)
    send(q, "a")
    q.injectDuplicateDeliveries(1)
    val one = q.receive(Q, 1, 0, 30).toOption.get.head
    val two = q.receive(Q, 1, 0, 30).toOption.get.head
    assertEquals((one.messageId, one.receiveCount, two.receiveCount), (two.messageId, 1, 2))
    q.injectLostDeletes(1)
    assertEquals(q.deleteBatch(Q, Vector("x" -> two.receiptHandle)).map(_.deleted), Right(Set("x")))
    clock.now += 31000
    val back = q.receive(Q, 1, 0, 30).toOption.get
    assertEquals(back.map(_.body), Vector("a"))
  }

  test("receive bounds and injected failures") {
    val (_, q) = env()
    assert(q.receive(Q, 0, 0, 30).isLeft)
    assert(q.receive(Q, 11, 0, 30).isLeft)
    assert(q.receive(Q, 1, 21, 30).isLeft)
    assert(q.receive(Q, 1, 0, 43201).isLeft)
    assert(q.receive("https://sqs.us-east-1.amazonaws.com/123456789012/missing", 1, 0, 30).left
      .exists(_.isInstanceOf[StorageError.NotFound]))
    q.injectFailures(StorageError.Throttled("RequestThrottled"))
    assert(q.receive(Q, 1, 0, 30).left.exists(_.retryable))
    assertEquals(q.receive(Q, 1, 0, 30), Right(Vector.empty))
  }

  test("queue URLs and ARNs") {
    assert(MessageQueue.validQueueUrl(Q))
    assert(!MessageQueue.validQueueUrl("https://example.org/queue"))
    assertEquals(MessageQueue.arnOf(Q), Right("arn:aws:sqs:us-east-1:123456789012:work"))
    assertEquals(
      MessageQueue.arnOf("https://sqs.us-gov-west-1.amazonaws.com/000000000000/q_1"),
      Right("arn:aws:sqs:us-gov-west-1:000000000000:q_1")
    )
  }

  test("the queue URL grammar is the core configuration grammar") {
    val urls = Vector(
      Q,
      "https://sqs.us-gov-west-1.amazonaws.com/000000000000/q_1",
      "https://sqs.test-region-1.amazonaws.com/000000000000/dummy-embedding-queue",
      "https://sqs.eu-central-12.amazonaws.com/000000000000/q",
      "https://sqs.us-east-1.amazonaws.com/000000000000/work.fifo",
      "https://sqs.us-east-1.amazonaws.com.cn/000000000000/work",
      "https://sqs.us-east-1.amazonaws.com/00000000000/work",
      "https://sqs.us-east-123.amazonaws.com/000000000000/work",
      "http://sqs.us-east-1.amazonaws.com/000000000000/work",
      "https://sqs.us-east-1.amazonaws.com/000000000000/" + "a" * 81,
      "https://sqs.useast.amazonaws.com/000000000000/work",
      "https://example.org/queue"
    )
    val agree = urls.map(u =>
      MessageQueue.validQueueUrl(u) == scholarchain.core.config.EmbeddingQueueConfig.isQueueUrl(u)
    )
    assert(agree.forall(identity), urls.zip(agree).filterNot(_._2).map(_._1).toString)
    assertEquals(urls.count(MessageQueue.validQueueUrl), 4)
    assert(!MessageQueue.validQueueUrl(null))
    assert(MessageQueue.validBodyChars("emoji 😀 ok\n"))
    assert(!MessageQueue.validBodyChars("nul \u0000"))
  }
}
