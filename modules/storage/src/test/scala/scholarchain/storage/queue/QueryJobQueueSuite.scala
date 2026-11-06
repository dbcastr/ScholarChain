package scholarchain.storage.queue

import scholarchain.core.ids.{ContentHash, Hashing}
import scholarchain.core.json.CoreJson
import scholarchain.storage.{ConfigFixture, ServicesStorageFixtures, StorageFixtures}
import scholarchain.storage.common.{CollectingRejectSink, RejectCode, StorageError}

/**
 * The asynchronous query-job queue on the MessageQueue port: bounds only from
 * `servicesRuntime.query` (re-checked, never clamped), validated enqueue, receive returning only
 * decoded and validated messages, malformed messages rejected and dead-lettered (never silently
 * dropped and never returned), ack by receipt handle, and the redrive verification.
 */
class QueryJobQueueSuite extends munit.FunSuite {
  import ServicesStorageFixtures.*
  import StorageFixtures.{retrier, FakeClock}

  private final class Env(maxReceive: Int = query.jobMaxReceiveCount) {
    val clock = new FakeClock(NowMillis)
    val sqs = new InMemoryMessageQueue(clock)
    sqs.createQueue(JobDlqUrl, 30, 1209600, 262144, None)
    sqs.createQueue(
      JobQueueUrl,
      query.jobVisibilityTimeoutSeconds,
      345600,
      262144,
      Some(JobDlqUrl -> maxReceive)
    )
    val rejects = new CollectingRejectSink
    val queue: QueryJobQueue =
      QueryJobQueue.fromConfig(sqs, config, retrier(), rejects).fold(e => fail(e), identity)
  }

  test("bounds come from servicesRuntime.query and are re-checked against the SQS limits") {
    val b = QueryJobQueueBounds.fromConfig(config).toOption.get
    assertEquals(
      (b.queueUrl, b.deadLetterQueueUrl, b.maxReceiveCount, b.visibilityTimeoutSeconds),
      (JobQueueUrl, JobDlqUrl, 3, 360)
    )
    assertEquals(
      (b.receiveWaitTimeSeconds, b.receiveBatchSize, b.maxQuestionCodePoints),
      (4, 5, 2000)
    )
    val http = ConfigFixture.config.storageRuntime.http
    def err(q: scholarchain.core.config.QueryServiceConfig) =
      QueryJobQueueBounds.fromConfig(q, http).left.toOption.get
    assert(err(query.copy(jobQueueUrl =
      "https://example.com/q"
    )).contains("servicesRuntime.query.jobQueueUrl"))
    assert(err(query.copy(jobDeadLetterQueueUrl = JobQueueUrl)).contains("must differ"))
    assert(err(query.copy(jobReceiveBatchSize =
      11
    )).contains("jobReceiveBatchSize must be within 1..10"))
    assert(err(query.copy(jobReceiveWaitTimeSeconds =
      21
    )).contains("jobReceiveWaitTimeSeconds must be within 0..20"))
    // The long poll must end before the storage HTTP socket (5300 ms) and attempt (4900 ms) timeouts.
    assert(err(query.copy(jobReceiveWaitTimeSeconds = 5)).contains("apiCallAttemptTimeoutMs"))
    // Visibility must exceed the worst-case batch: ceil(5 / 2) waves * 45000 ms = 135000 ms.
    val vis = err(query.copy(jobVisibilityTimeoutSeconds = 135))
    assert(vis.contains("135000ms") && vis.contains("at least 136s"), vis)
    assert(QueryJobQueueBounds.fromConfig(
      query.copy(jobVisibilityTimeoutSeconds = 136),
      http
    ).isRight)
    // Errors never echo a queue URL.
    assert(!err(query.copy(jobDeadLetterQueueUrl = JobQueueUrl)).contains("123456789012"))
  }

  test("enqueue sends the validated core JSON; receive returns it decoded with its receipt") {
    val env = new Env
    val m = message()
    val id = env.queue.enqueue(m)
    assert(id.isRight, id)
    assertEquals(env.sqs.contents(JobQueueUrl).map(_._2), Vector(CoreJson.encode(m).toOption.get))
    val got = env.queue.receive(5, 4).toOption.get
    assertEquals(got.map(_.message), Vector(m))
    assertEquals(got.head.messageId, id.toOption.get)
    assertEquals((got.head.receiveCount, got.head.lastReceive), (1, false))
    assertEquals(env.queue.ack(got.head), Right(()))
    assertEquals(env.sqs.contents(JobQueueUrl), Vector.empty)
    assertEquals(env.rejects.count, 0)
  }

  test("enqueue refuses invalid messages and questions over the deployed bound before sending") {
    val env = new Env
    val badHash = message().copy(questionHash = ContentHash.ofText("other"))
    assert(env.queue.enqueue(badHash).left.exists(e =>
      e.isInstanceOf[StorageError.Invalid] && e.message.contains("ID_MISMATCH")
    ))
    val long = "x" * 2001 // within the 10000 contract ceiling, over the configured 2000
    assert(env.queue.enqueue(message(question =
      long
    )).left.exists(_.message.contains("BOUND_EXCEEDED")))
    assert(env.queue.enqueue(null).isLeft)
    assertEquals(env.sqs.sendRequests, 0)
  }

  test(
    "malformed messages are rejected, copied to the DLQ and deleted; never returned or dropped"
  ) {
    val env = new Env
    val good = message()
    assert(env.queue.enqueue(good).isRight)
    val notJson = "not json at all"
    val wrongShape =
      ujson.write(ujson.Obj("schemaVersion" -> "query-job-message-v1", "jobId" -> "job-bad-1"))
    val overBound =
      CoreJson.encode(message(jobId = "job-long-1", question = "y" * 2001)).toOption.get
    env.sqs.sendBatch(
      JobQueueUrl,
      Vector(
        OutgoingMessage("a", notJson),
        OutgoingMessage("b", wrongShape),
        OutgoingMessage("c", overBound)
      )
    )
    val got = env.queue.receive(5, 0).toOption.get
    assertEquals(got.map(_.message), Vector(good))
    assertEquals(env.sqs.contents(JobDlqUrl).map(_._2).toSet, Set(notJson, wrongShape, overBound))
    assertEquals(
      env.sqs.contents(JobQueueUrl).map(_._2),
      Vector(CoreJson.encode(good).toOption.get)
    )
    val rs = env.rejects.all
    assertEquals(rs.size, 3)
    assert(rs.forall(r =>
      r.codes == Vector(RejectCode.MalformedMessage) && r.target == "query-job-queue"
    ))
    assertEquals(
      rs.map(_.recordKey).toSet,
      Set("body-" + Hashing.sha256Hex(notJson.getBytes("UTF-8")), "job-bad-1", "job-long-1")
    )
    assertEquals(
      rs.map(_.payloadHash).toSet,
      Set(notJson, wrongShape, overBound).map(b => Some(ContentHash.ofText(b)))
    )
    // The question text never reaches a reject record.
    assert(rs.forall(r => !r.toString.contains("yyyy")))
  }

  /** The env's queue, except that sends to `failSend` and deletes on `failDelete` fail with `e`. */
  private def failing(
      env: Env,
      e: StorageError,
      failSend: Option[String] = None,
      failDelete: Option[String] = None
  ): (MessageQueue, () => Int) = {
    var failures = 0
    val q = new MessageQueue {
      def sendBatch(u: String, ms: Vector[OutgoingMessage]) =
        if (failSend.contains(u)) { failures += 1; Left(e) }
        else env.sqs.sendBatch(u, ms)
      def receive(u: String, n: Int, w: Int, v: Int) = env.sqs.receive(u, n, w, v)
      def deleteBatch(u: String, es: Vector[(String, String)]) =
        if (failDelete.contains(u)) { failures += 1; Left(e) }
        else env.sqs.deleteBatch(u, es)
      def attributes(u: String) = env.sqs.attributes(u)
    }
    (q, () => failures)
  }

  test("a malformed message whose DLQ copy fails transiently is left for SQS to redrive") {
    val env = new Env
    env.sqs.sendBatch(JobQueueUrl, Vector(OutgoingMessage("a", "garbage")))
    // Only the dead-letter send fails, throttled on every retry attempt.
    val (flaky, dlqSends) = failing(env, StorageError.Throttled("slow down"), Some(JobDlqUrl))
    val q = new QueryJobQueue(flaky, env.queue.bounds, retrier(maxAttempts = 3), env.rejects)
    assertEquals(q.receive(1, 0), Right(Vector.empty))
    assertEquals(dlqSends(), 3)
    // Not deleted: SQS will redeliver it and redrive it after jobMaxReceiveCount receives.
    assertEquals(env.sqs.contents(JobQueueUrl).map(_._2), Vector("garbage"))
    assertEquals(env.sqs.deleteRequests, 0)
    assertEquals(env.rejects.count, 1)
    val r = env.rejects.all.head
    assertEquals(r.codes, Vector(RejectCode.MalformedMessage, RejectCode.TransientFailure).sorted)
    assert(r.detail.contains("dead-letter copy failed (THROTTLED)"), r.detail)
  }

  test("finding 6: a permanent DLQ copy failure keeps the valid messages of the same receive") {
    val env = new Env
    val (a, b) = (message(jobId = "job-good-1"), message(jobId = "job-good-2"))
    // The malformed message comes first, so a short-circuiting receive would lose both jobs.
    env.sqs.sendBatch(JobQueueUrl, Vector(OutgoingMessage("x", "garbage")))
    assert(env.queue.enqueue(a).isRight)
    assert(env.queue.enqueue(b).isRight)
    val (broken, _) = failing(env, StorageError.AccessDenied("no"), Some(JobDlqUrl))
    val q = new QueryJobQueue(broken, env.queue.bounds, retrier(), env.rejects)
    val got = q.receive(5, 0)
    assertEquals(got.map(_.map(_.message)), Right(Vector(a, b)))
    // The valid jobs are ackable with this receive's handles; the malformed one stays for SQS.
    got.toOption.get.foreach(j => assertEquals(q.ack(j), Right(())))
    assertEquals(env.sqs.contents(JobQueueUrl).map(_._2), Vector("garbage"))
    assertEquals(env.sqs.contents(JobDlqUrl), Vector.empty)
    assertEquals(env.rejects.count, 1)
    val r = env.rejects.all.head
    assertEquals(r.codes, Vector(RejectCode.MalformedMessage, RejectCode.ServiceRejected).sorted)
    assert(r.detail.contains("dead-letter copy failed (ACCESS_DENIED)"), r.detail)
    assert(!r.detail.contains("123456789012"), "no queue URL in a reject record")
    // Each later receive retries the copy until SQS redrives the message itself.
    (2 to query.jobMaxReceiveCount).foreach { _ =>
      env.clock.now += query.jobVisibilityTimeoutSeconds * 1000L
      assertEquals(q.receive(5, 0), Right(Vector.empty))
    }
    env.clock.now += query.jobVisibilityTimeoutSeconds * 1000L
    assertEquals(q.receive(5, 0), Right(Vector.empty))
    assertEquals(env.sqs.contents(JobDlqUrl).map(_._2), Vector("garbage"))
    assertEquals(env.rejects.count, query.jobMaxReceiveCount)
  }

  test("a failed delete after the DLQ copy keeps the valid messages and records the failure") {
    val env = new Env
    val good = message()
    env.sqs.sendBatch(JobQueueUrl, Vector(OutgoingMessage("x", "garbage")))
    assert(env.queue.enqueue(good).isRight)
    // Deletes on the job queue fail permanently.
    val (noDelete, _) = failing(env, StorageError.Invalid("bad"), failDelete = Some(JobQueueUrl))
    val q = new QueryJobQueue(noDelete, env.queue.bounds, retrier(), env.rejects)
    assertEquals(q.receive(5, 0).map(_.map(_.message)), Right(Vector(good)))
    assertEquals(env.sqs.contents(JobDlqUrl).map(_._2), Vector("garbage"))
    assertEquals(env.sqs.contents(JobQueueUrl).size, 2)
    val r = env.rejects.all.head
    assertEquals(r.codes, Vector(RejectCode.MalformedMessage, RejectCode.ServiceRejected).sorted)
    assert(r.detail.contains("dead-lettered, delete failed (INVALID_REQUEST)"), r.detail)
  }

  test("a failing ReceiveMessage call is still the receive's error") {
    val env = new Env
    env.sqs.injectFailures(StorageError.AccessDenied("no"))
    assert(env.queue.receive(1, 0).left.exists(_.isInstanceOf[StorageError.AccessDenied]))
    env.sqs.injectFailures(StorageError.AccessDenied("no"))
    assert(
      env.queue.receiveDeadLetters(1, 0).left.exists(_.isInstanceOf[StorageError.AccessDenied])
    )
  }

  // ---- dead-letter drain (finding 1 support) ---------------------------------------------------

  /** Receives and leaves the job message unacked until SQS redrives it to the dead-letter queue. */
  private def exhaust(env: Env): Unit = {
    (1 to query.jobMaxReceiveCount).foreach { _ =>
      assertEquals(env.queue.receive(5, 0).map(_.size), Right(1))
      env.clock.now += query.jobVisibilityTimeoutSeconds * 1000L
    }
    assertEquals(env.queue.receive(5, 0), Right(Vector.empty))
  }

  test("a job whose message exhausted jobMaxReceiveCount is drained from the DLQ and acked") {
    val env = new Env
    val m = message()
    assert(env.queue.enqueue(m).isRight)
    exhaust(env)
    assertEquals(env.sqs.contents(JobDlqUrl).size, 1)
    val sendsBefore = env.sqs.sendRequests
    val got = env.queue.receiveDeadLetters(5, 4).fold(e => fail(e.toString), identity)
    assertEquals(got.map(_.message), Vector(m))
    assertEquals(got.head.messageId, env.sqs.contents(JobDlqUrl).head._1)
    // In flight for the configured visibility: a second drain does not see it.
    assertEquals(env.queue.receiveDeadLetters(5, 0), Right(Vector.empty))
    assertEquals(env.queue.ackDeadLetter(got.head), Right(()))
    assertEquals(env.sqs.contents(JobDlqUrl), Vector.empty)
    env.clock.now += query.jobVisibilityTimeoutSeconds * 1000L
    assertEquals(env.queue.receiveDeadLetters(5, 0), Right(Vector.empty))
    assertEquals(env.sqs.sendRequests, sendsBefore, "the drain never sends")
    assertEquals(env.rejects.count, 0)
  }

  test("an unacked dead letter is delivered again after the visibility timeout (at least once)") {
    val env = new Env
    assert(env.queue.enqueue(message()).isRight)
    exhaust(env)
    val first = env.queue.receiveDeadLetters(1, 0).toOption.get
    assertEquals(first.size, 1)
    env.clock.now += query.jobVisibilityTimeoutSeconds * 1000L - 1L
    assertEquals(env.queue.receiveDeadLetters(1, 0), Right(Vector.empty))
    env.clock.now += 1L
    val again = env.queue.receiveDeadLetters(1, 0).toOption.get
    assertEquals(again.map(_.message), first.map(_.message))
    assertNotEquals(again.head.receiptHandle, first.head.receiptHandle)
    // The first receive's handle is stale: acking it deletes nothing; the current one deletes.
    assertEquals(env.queue.ackDeadLetter(first.head), Right(()))
    assertEquals(env.sqs.contents(JobDlqUrl).size, 1)
    assertEquals(env.queue.ackDeadLetter(again.head), Right(()))
    assertEquals(env.sqs.contents(JobDlqUrl), Vector.empty)
  }

  test("malformed dead letters are rejected and deleted, never returned or re-dead-lettered") {
    val env = new Env
    val good = message()
    val wrongShape =
      ujson.write(ujson.Obj("schemaVersion" -> "query-job-message-v1", "jobId" -> "job-bad-1"))
    env.sqs.sendBatch(
      JobDlqUrl,
      Vector(OutgoingMessage("a", "not json"), OutgoingMessage("b", wrongShape))
    )
    assert(env.sqs.sendBatch(
      JobDlqUrl,
      Vector(OutgoingMessage("c", CoreJson.encode(good).toOption.get))
    ).isRight)
    val sendsBefore = env.sqs.sendRequests
    val got = env.queue.receiveDeadLetters(5, 0).toOption.get
    assertEquals(got.map(_.message), Vector(good))
    assertEquals(env.sqs.sendRequests, sendsBefore, "never re-dead-lettered or sent anywhere")
    assertEquals(
      env.sqs.contents(JobDlqUrl).map(_._2),
      Vector(CoreJson.encode(good).toOption.get)
    )
    assertEquals(env.sqs.contents(JobQueueUrl), Vector.empty)
    val rs = env.rejects.all
    assertEquals(rs.size, 2)
    assert(rs.forall(r =>
      r.target == "query-job-dead-letter-queue" && r.codes == Vector(RejectCode.MalformedMessage)
    ))
    assertEquals(
      rs.map(_.recordKey).toSet,
      Set("body-" + Hashing.sha256Hex("not json".getBytes("UTF-8")), "job-bad-1")
    )
    assertEquals(
      rs.map(_.payloadHash).toSet,
      Set("not json", wrongShape).map(b => Some(ContentHash.ofText(b)))
    )
  }

  test("a dead letter over the deployed question bound is still returned, so its job can fail") {
    val env = new Env
    val long = message(jobId = "job-long-1", question = "y" * 2001)
    val body = CoreJson.encode(long).toOption.get
    env.sqs.sendBatch(JobQueueUrl, Vector(OutgoingMessage("a", body)))
    // The worker's receive refuses it (over 2000) and copies it to the DLQ ...
    assertEquals(env.queue.receive(5, 0), Right(Vector.empty))
    assertEquals(env.sqs.contents(JobDlqUrl).map(_._2), Vector(body))
    // ... where the drain identifies the job by the core contract (ceiling 10000).
    assertEquals(env.queue.receiveDeadLetters(5, 0).map(_.map(_.message)), Right(Vector(long)))
    assertEquals(env.rejects.all.map(_.target), Vector("query-job-queue"))
  }

  test("a malformed dead letter whose delete fails stays for a later drain and keeps the rest") {
    val env = new Env
    val good = message()
    env.sqs.sendBatch(JobDlqUrl, Vector(OutgoingMessage("a", "not json")))
    env.sqs.sendBatch(JobDlqUrl, Vector(OutgoingMessage("b", CoreJson.encode(good).toOption.get)))
    val (noDelete, deletes) =
      failing(env, StorageError.Transient("503"), failDelete = Some(JobDlqUrl))
    val q = new QueryJobQueue(noDelete, env.queue.bounds, retrier(maxAttempts = 2), env.rejects)
    assertEquals(q.receiveDeadLetters(5, 0).map(_.map(_.message)), Right(Vector(good)))
    assertEquals(deletes(), 2)
    assertEquals(env.sqs.contents(JobDlqUrl).size, 2)
    val r = env.rejects.all.head
    assertEquals(r.codes, Vector(RejectCode.MalformedMessage, RejectCode.TransientFailure).sorted)
    assert(r.detail.contains("delete failed (TRANSIENT)"), r.detail)
    assertEquals(env.sqs.sendRequests, 2, "only the two fixture sends; nothing re-dead-lettered")
  }

  test("the drain uses the job-queue bounds and acks only with a dead-letter receipt") {
    val env = new Env
    assert(env.queue.receiveDeadLetters(6, 0).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(env.queue.receiveDeadLetters(0, 0).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(env.queue.receiveDeadLetters(1, 5).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(env.queue.receiveDeadLetters(1, -1).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env.sqs.receiveRequests, 0)
    assert(env.queue.ackDeadLetter(null).left.exists(_.isInstanceOf[StorageError.Invalid]))
    val noHandle = DeadLetteredQueryJob(message(), "m", "", 1)
    assert(env.queue.ackDeadLetter(noHandle).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env.sqs.deleteRequests, 0)
    // A job-queue receipt is not a dead-letter receipt (ReceiptHandleIsInvalid for this queue).
    assert(env.queue.enqueue(message()).isRight)
    val live = env.queue.receive(1, 0).toOption.get.head
    val forged = DeadLetteredQueryJob(live.message, live.messageId, live.receiptHandle, 1)
    assert(env.queue.ackDeadLetter(forged).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env.sqs.contents(JobQueueUrl).size, 1)
  }

  test("receive and ack enforce the configured bounds; lastReceive marks the redrive receive") {
    val env = new Env
    assert(env.queue.receive(6, 0).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(env.queue.receive(0, 0).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(env.queue.receive(1, 5).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env.sqs.receiveRequests, 0)
    assert(env.queue.enqueue(message()).isRight)
    (1 to 3).foreach { n =>
      val got = env.queue.receive(1, 0).toOption.get
      assertEquals(got.map(j => (j.receiveCount, j.lastReceive)), Vector((n, n == 3)))
      env.clock.now += query.jobVisibilityTimeoutSeconds * 1000L
    }
    // SQS redrives it on the next receive; it is never returned a fourth time.
    assertEquals(env.queue.receive(1, 0), Right(Vector.empty))
    assertEquals(env.sqs.contents(JobDlqUrl).size, 1)
    assert(env.queue.ack(null).left.exists(_.isInstanceOf[StorageError.Invalid]))
  }

  test("verify checks the redrive target, maxReceiveCount and the DLQ's longer retention") {
    assertEquals(new Env().queue.verify(), Right(()))
    assert(new Env(maxReceive =
      5
    ).queue.verify().left.exists(_.isInstanceOf[StorageError.Conflict]))
  }
}
