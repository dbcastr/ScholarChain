package scholarchain.core.config

import ConfigFixtures.{Env, ExampleText}
import EmbeddingConfigSuite.Knobs

/**
 * Embedding queue and worker configuration contracts: `embeddingQueue`, `embeddingWorker`, the
 * cross-section long-poll rule against `storageRuntime.http`, and the visibility-timeout rule
 * against the worst-case batch processing time. Every range is checked at and just outside both
 * bounds; every key is required.
 */
class EmbeddingConfigSuite extends munit.FunSuite {

  private type Read[A] = ConfigDocument => Either[Vector[ConfigError], A]

  private val QueueVar = "SCHOLARCHAIN_EMBEDDING_QUEUE_URL"
  private val DlqVar = "SCHOLARCHAIN_EMBEDDING_DLQ_URL"
  private val QueueUrl =
    "https://sqs.test-region-1.amazonaws.com/000000000000/dummy-embedding-queue"
  private val DlqUrl = "https://sqs.test-region-1.amazonaws.com/000000000000/dummy-embedding-dlq"

  private val QueueSection: String =
    """embeddingQueue:
      |  queueUrl: "${SCHOLARCHAIN_EMBEDDING_QUEUE_URL}"
      |  deadLetterQueueUrl: "${SCHOLARCHAIN_EMBEDDING_DLQ_URL}"
      |  maxReceiveCount: 5
      |  visibilityTimeoutSeconds: 1200
      |  receiveWaitTimeSeconds: 10
      |  receiveBatchSize: 10
      |  maxEnqueuePerRun: 20000
      |""".stripMargin

  private val WorkerSection: String =
    """embeddingWorker:
      |  maxMessages: 15000
      |  maxDurationMs: 3600000
      |  concurrency: 4
      |""".stripMargin

  private val QueueKeys = Vector(
    "queueUrl",
    "deadLetterQueueUrl",
    "maxReceiveCount",
    "visibilityTimeoutSeconds",
    "receiveWaitTimeSeconds",
    "receiveBatchSize",
    "maxEnqueuePerRun"
  )
  private val WorkerKeys = Vector("maxMessages", "maxDurationMs", "concurrency")

  private val ExpectedQueue =
    EmbeddingQueueConfig(QueueUrl, DlqUrl, 5, 1200, 10, 10, 20000)
  private val ExpectedWorker = EmbeddingWorkerConfig(15000, 3600000L, 4)

  private def doc(text: String, e: Map[String, String] = Env): ConfigDocument =
    ConfigLoader.fromText(text, "test.yaml", e).fold(es => fail(es.toString), identity)

  private def ok[A](read: Read[A], text: String, e: Map[String, String] = Env)(implicit
      loc: munit.Location
  ): A =
    read(doc(text, e)).fold(es => fail(es.toString), identity)

  private def errs[A](read: Read[A], text: String, e: Map[String, String] = Env)(implicit
      loc: munit.Location
  ): Vector[ConfigError] =
    read(doc(text, e)).fold(identity, a => fail(s"expected errors, got $a"))

  private def errorPaths[A](read: Read[A], text: String, e: Map[String, String] = Env)(implicit
      loc: munit.Location
  ): Vector[String] = errs(read, text, e).map(_.path)

  private def replaceOnce(text: String, from: String, to: String)(implicit
      loc: munit.Location
  ): String = {
    val i = text.indexOf(from)
    assert(i >= 0 && text.indexOf(from, i + 1) < 0, s"'$from' must occur exactly once")
    text.substring(0, i) + to + text.substring(i + from.length)
  }

  private def set(text: String, line: String, original: String, value: String)(implicit
      loc: munit.Location
  ): String = replaceOnce(text, s"$line$original\n", s"$line$value\n")

  /**
   * Accepted values read back through the section reader and through `ScholarChainConfig`; rejected
   * values fail with exactly one error at `path` in both; a missing line fails at `path` in both.
   */
  private def checkRange[A](
      read: Read[A],
      line: String,
      original: String,
      path: String,
      value: A => Long,
      accepted: Seq[Long],
      rejected: Seq[String],
      base: String = ExampleText
  )(implicit loc: munit.Location): Unit = {
    assertEquals(value(ok(read, base)), original.toLong)
    accepted.foreach { v =>
      val text = set(base, line, original, v.toString)
      assertEquals(value(ok(read, text)), v, s"value $v")
      assert(ScholarChainConfig.from(doc(text)).isRight, s"whole config rejects $v")
    }
    rejected.foreach { v =>
      val text = set(base, line, original, v)
      assertEquals(errorPaths(read, text), Vector(path), s"value $v")
      assertEquals(errorPaths(ScholarChainConfig.from, text), Vector(path), s"whole config, $v")
    }
    val missing = replaceOnce(base, s"$line$original\n", "")
    assertEquals(errorPaths(read, missing), Vector(path), "missing")
    assertEquals(errorPaths(ScholarChainConfig.from, missing), Vector(path), "missing, whole")
  }

  private def quoted(s: String): String = "\"" + s + "\""

  private val VisibilityLine = "  visibilityTimeoutSeconds: "

  /**
   * The example with visibilityTimeoutSeconds at its maximum (43200 s), which exceeds the
   * worst-case batch time of every in-range batch size and concurrency with the example's retry and
   * http values, so batch and concurrency ranges are tested alone through every reader.
   */
  private val WideVisibility: String = set(ExampleText, VisibilityLine, "1200", "43200")
  private def placeholder(variable: String): String = quoted("${" + variable + "}")

  // ---- valid load -----------------------------------------------------------------------------

  test("the example loads both sections with every value") {
    assertEquals(ok(EmbeddingQueueConfig.from, ExampleText), ExpectedQueue)
    assertEquals(ok(EmbeddingWorkerConfig.from, ExampleText), ExpectedWorker)
    val c = ok(ScholarChainConfig.from, ExampleText)
    assertEquals(c.embeddingQueue, ExpectedQueue)
    assertEquals(c.embeddingWorker, ExpectedWorker)
    assert(ExampleText.contains(QueueSection), "example queue section drifted from this suite")
    assert(ExampleText.contains(WorkerSection), "example worker section drifted from this suite")
  }

  test("the committed example holds placeholders, never a queue URL or account ID") {
    // Comments may describe the grammar (`sqs.<region>`), but no concrete URL or ID appears.
    assert(
      EmbeddingQueueConfig.QueueUrlPattern.findFirstIn(ExampleText).isEmpty,
      "example contains a literal SQS queue URL"
    )
    assert("https://sqs\\.[a-z0-9]".r.findFirstIn(ExampleText).isEmpty, "literal SQS host")
    assert("[0-9]{12}".r.findFirstIn(ExampleText).isEmpty, "example contains a 12-digit ID")
  }

  // ---- missing keys and sections --------------------------------------------------------------

  test("embeddingQueue: each missing key is reported at its own path") {
    QueueKeys.foreach { k =>
      val line = QueueSection.linesIterator.find(_.trim.startsWith(s"$k:")).get + "\n"
      val text = replaceOnce(ExampleText, line, "")
      assertEquals(errorPaths(EmbeddingQueueConfig.from, text), Vector(s"embeddingQueue.$k"), k)
      assertEquals(errorPaths(ScholarChainConfig.from, text), Vector(s"embeddingQueue.$k"), k)
    }
  }

  test("embeddingWorker: each missing key is reported at its own path") {
    WorkerKeys.foreach { k =>
      val line = WorkerSection.linesIterator.find(_.trim.startsWith(s"$k:")).get + "\n"
      val text = replaceOnce(ExampleText, line, "")
      assertEquals(errorPaths(EmbeddingWorkerConfig.from, text), Vector(s"embeddingWorker.$k"), k)
      assertEquals(errorPaths(ScholarChainConfig.from, text), Vector(s"embeddingWorker.$k"), k)
    }
  }

  test("a missing section is an error for every key, never a default") {
    val noQueue = replaceOnce(ExampleText, QueueSection, "")
    assertEquals(
      errorPaths(EmbeddingQueueConfig.from, noQueue),
      QueueKeys.map(k => s"embeddingQueue.$k")
    )
    assertEquals(
      errorPaths(ScholarChainConfig.from, noQueue),
      QueueKeys.map(k => s"embeddingQueue.$k")
    )
    val noWorker = replaceOnce(ExampleText, WorkerSection, "")
    assertEquals(
      errorPaths(ScholarChainConfig.from, noWorker),
      WorkerKeys.map(k => s"embeddingWorker.$k")
    )
    val neither = replaceOnce(noQueue, WorkerSection, "")
    assertEquals(
      errorPaths(ScholarChainConfig.from, neither),
      QueueKeys.map(k => s"embeddingQueue.$k") ++ WorkerKeys.map(k => s"embeddingWorker.$k")
    )
  }

  // ---- ranges ---------------------------------------------------------------------------------

  test("embeddingQueue.maxReceiveCount is within 1..1000") {
    checkRange[EmbeddingQueueConfig](
      EmbeddingQueueConfig.from,
      "  maxReceiveCount: ",
      "5",
      "embeddingQueue.maxReceiveCount",
      _.maxReceiveCount.toLong,
      Seq(1L, 2L, 999L, 1000L),
      Seq("0", "1001", "-1", "five")
    )
  }

  test("embeddingQueue.visibilityTimeoutSeconds is within 1..43200") {
    // The section reader applies the range alone. The whole configuration also applies the
    // batch-time rule (minimum 961 s for the example, tested below), so its lower accepted edge is
    // 961; out-of-range values report only the range error there (the rule is skipped).
    val path = Vector("embeddingQueue.visibilityTimeoutSeconds")
    def at(v: String) = set(ExampleText, VisibilityLine, "1200", v)
    assertEquals(ok(EmbeddingQueueConfig.from, ExampleText).visibilityTimeoutSeconds, 1200)
    Seq(1, 2, 43199, 43200).foreach { v =>
      assertEquals(ok(EmbeddingQueueConfig.from, at(v.toString)).visibilityTimeoutSeconds, v)
    }
    Seq(961, 962, 43199, 43200).foreach { v =>
      assertEquals(
        ok(ScholarChainConfig.from, at(v.toString)).embeddingQueue.visibilityTimeoutSeconds,
        v
      )
    }
    Seq("0", "43201", "-1", "5m").foreach { v =>
      assertEquals(errorPaths(EmbeddingQueueConfig.from, at(v)), path, v)
      assertEquals(errorPaths(ScholarChainConfig.from, at(v)), path, s"whole config, $v")
    }
    val missing = replaceOnce(ExampleText, s"${VisibilityLine}1200\n", "")
    assertEquals(errorPaths(EmbeddingQueueConfig.from, missing), path, "missing")
    assertEquals(errorPaths(ScholarChainConfig.from, missing), path, "missing, whole")
  }

  test("embeddingQueue.receiveWaitTimeSeconds is within 0..20") {
    // The example's apiCallAttemptTimeoutMs is 20000, so 20 s would break the long-poll rule; raise
    // it (and socketTimeoutMs stays 30000) to test the section range alone through every reader.
    val base = set(ExampleText, "    apiCallAttemptTimeoutMs: ", "20000", "21000")
    val line = "  receiveWaitTimeSeconds: "
    def at(v: String) = set(base, line, "10", v)
    Seq(0L, 1L, 19L, 20L).foreach { v =>
      assertEquals(ok(EmbeddingQueueConfig.from, at(v.toString)).receiveWaitTimeSeconds.toLong, v)
      assertEquals(
        ok(ScholarChainConfig.from, at(v.toString)).embeddingQueue.receiveWaitTimeSeconds.toLong,
        v
      )
    }
    Seq("-1", "21", "1.5").foreach { v =>
      val path = Vector("embeddingQueue.receiveWaitTimeSeconds")
      assertEquals(errorPaths(EmbeddingQueueConfig.from, at(v)), path, v)
      assertEquals(errorPaths(ScholarChainConfig.from, at(v)), path, v)
    }
    val missing = replaceOnce(base, s"${line}10\n", "")
    assertEquals(
      errorPaths(ScholarChainConfig.from, missing),
      Vector("embeddingQueue.receiveWaitTimeSeconds")
    )
  }

  test("embeddingQueue.receiveBatchSize is within 1..10") {
    checkRange[EmbeddingQueueConfig](
      EmbeddingQueueConfig.from,
      "  receiveBatchSize: ",
      "10",
      "embeddingQueue.receiveBatchSize",
      _.receiveBatchSize.toLong,
      Seq(1L, 2L, 9L, 10L),
      Seq("0", "11", "-1"),
      WideVisibility
    )
  }

  test("embeddingQueue.maxEnqueuePerRun is within 1..1000000") {
    checkRange[EmbeddingQueueConfig](
      EmbeddingQueueConfig.from,
      "  maxEnqueuePerRun: ",
      "20000",
      "embeddingQueue.maxEnqueuePerRun",
      _.maxEnqueuePerRun.toLong,
      Seq(1L, 2L, 999999L, 1000000L),
      Seq("0", "1000001", "-1", "2e4")
    )
  }

  test("embeddingWorker.maxMessages is within 1..1000000") {
    checkRange[EmbeddingWorkerConfig](
      EmbeddingWorkerConfig.from,
      "  maxMessages: ",
      "15000",
      "embeddingWorker.maxMessages",
      _.maxMessages.toLong,
      Seq(1L, 2L, 999999L, 1000000L),
      Seq("0", "1000001", "-1")
    )
  }

  test("embeddingWorker.maxDurationMs is within 1..86400000") {
    checkRange[EmbeddingWorkerConfig](
      EmbeddingWorkerConfig.from,
      "  maxDurationMs: ",
      "3600000",
      "embeddingWorker.maxDurationMs",
      _.maxDurationMs,
      Seq(1L, 2L, 86399999L, 86400000L),
      Seq("0", "86400001", "-1", "1h", "10000000000000000000")
    )
  }

  test("embeddingWorker.concurrency is within 1..64") {
    checkRange[EmbeddingWorkerConfig](
      EmbeddingWorkerConfig.from,
      "  concurrency: ",
      "4",
      "embeddingWorker.concurrency",
      _.concurrency.toLong,
      Seq(1L, 2L, 63L, 64L),
      Seq("0", "65", "-1"),
      WideVisibility
    )
  }

  // ---- queue URLs -----------------------------------------------------------------------------

  test("queue URLs are placeholders: literals, templated literals, and unset variables fail") {
    Vector(QueueVar -> "embeddingQueue.queueUrl", DlqVar -> "embeddingQueue.deadLetterQueueUrl")
      .foreach { case (variable, path) =>
        val p = placeholder(variable)
        // A literal, even a grammatical one, is rejected: account IDs are environment-specific.
        val literal = replaceOnce(ExampleText, p, quoted(Env(variable)))
        assertEquals(errorPaths(EmbeddingQueueConfig.from, literal), Vector(path), "literal")
        val templated = replaceOnce(
          ExampleText,
          p,
          quoted("https://sqs.test-region-1.amazonaws.com/000000000000/${" + variable + "}")
        )
        assertEquals(errorPaths(EmbeddingQueueConfig.from, templated), Vector(path), "templated")
        val unset = ConfigLoader
          .fromText(ExampleText, "test.yaml", Env - variable)
          .fold(_.map(_.path), _ => fail("unset variable accepted"))
        assertEquals(unset, Vector(path), "unset")
      }
  }

  test("resolved queue URLs must match the SQS queue URL grammar") {
    val name80 = "q" * 80
    val accepted = Vector(
      "https://sqs.us-east-1.amazonaws.com/123456789012/embedding-work",
      "https://sqs.us-gov-west-1.amazonaws.com/123456789012/Embedding_Work-2",
      "https://sqs.ap-southeast-2.amazonaws.com/123456789012/q",
      s"https://sqs.eu-central-1.amazonaws.com/123456789012/$name80"
    )
    accepted.foreach { u =>
      val q = ok(EmbeddingQueueConfig.from, ExampleText, Env + (QueueVar -> u))
      assertEquals(q.queueUrl, u)
      val d = ok(EmbeddingQueueConfig.from, ExampleText, Env + (DlqVar -> u))
      assertEquals(d.deadLetterQueueUrl, u)
    }
    val rejected = Vector(
      "not-a-url",
      "http://sqs.us-east-1.amazonaws.com/123456789012/q",
      "https://sqs.us-east-1.amazonaws.com/12345678901/q",
      "https://sqs.us-east-1.amazonaws.com/1234567890123/q",
      "https://sqs.us-east-1.amazonaws.com/12345678901a/q",
      "https://sqs.us-east-1.amazonaws.com/123456789012/",
      "https://sqs.us-east-1.amazonaws.com/123456789012/q/",
      "https://sqs.us-east-1.amazonaws.com/123456789012/q/extra",
      "https://sqs.us-east-1.amazonaws.com/123456789012/q.fifo",
      "https://sqs.us-east-1.amazonaws.com/123456789012/has space",
      "https://sqs.us-east-1.amazonaws.com/123456789012/q?Action=SendMessage",
      s"https://sqs.us-east-1.amazonaws.com/123456789012/${name80}q",
      "https://sqs.amazonaws.com/123456789012/q",
      "https://sqs.US-EAST-1.amazonaws.com/123456789012/q",
      "https://sqs.us-east-1.amazonaws.com.cn/123456789012/q",
      "https://sqs.us-east-1.example.com/123456789012/q",
      "https://queue.amazonaws.com/123456789012/q",
      " https://sqs.us-east-1.amazonaws.com/123456789012/q",
      "https://sqs.us-east-1.amazonaws.com/123456789012/q "
    )
    Vector(QueueVar -> "embeddingQueue.queueUrl", DlqVar -> "embeddingQueue.deadLetterQueueUrl")
      .foreach { case (variable, path) =>
        rejected.foreach { u =>
          val es = errs(EmbeddingQueueConfig.from, ExampleText, Env + (variable -> u))
          assertEquals(es.map(_.path), Vector(path), u)
          assert(!es.exists(_.message.contains(u.trim)), s"error leaks value $u")
          assertEquals(
            errorPaths(ScholarChainConfig.from, ExampleText, Env + (variable -> u)),
            Vector(path),
            u
          )
        }
      }
    rejected.foreach(u => assert(!EmbeddingQueueConfig.isQueueUrl(u), u))
    accepted.foreach(u => assert(EmbeddingQueueConfig.isQueueUrl(u), u))
  }

  test("the dead-letter queue must differ from the work queue") {
    // Two variables resolving to the same URL.
    val same = Env + (DlqVar -> QueueUrl)
    val es = errs(EmbeddingQueueConfig.from, ExampleText, same)
    assertEquals(es.map(_.path), Vector("embeddingQueue.deadLetterQueueUrl"))
    assert(es.head.message.contains("queueUrl"), es.head.message)
    assert(!es.head.message.contains(QueueUrl), "error leaks the queue URL")
    assertEquals(
      errorPaths(ScholarChainConfig.from, ExampleText, same),
      Vector("embeddingQueue.deadLetterQueueUrl")
    )
    // One variable referenced by both keys.
    val shared = replaceOnce(ExampleText, placeholder(DlqVar), placeholder(QueueVar))
    assertEquals(
      errorPaths(EmbeddingQueueConfig.from, shared),
      Vector("embeddingQueue.deadLetterQueueUrl")
    )
    // Differing only in the queue name, or only in the account, is enough.
    val otherAccount = Env +
      (DlqVar ->
        "https://sqs.test-region-1.amazonaws.com/000000000001/dummy-embedding-queue")
    assertEquals(
      ok(EmbeddingQueueConfig.from, ExampleText, otherAccount).deadLetterQueueUrl,
      "https://sqs.test-region-1.amazonaws.com/000000000001/dummy-embedding-queue"
    )
    // A malformed DLQ reports its grammar error, not a spurious equality error.
    val bad = Env ++ Map(QueueVar -> "x", DlqVar -> "x")
    assertEquals(
      errorPaths(EmbeddingQueueConfig.from, ExampleText, bad),
      Vector("embeddingQueue.queueUrl", "embeddingQueue.deadLetterQueueUrl")
    )
  }

  // ---- cross-section long-poll rule -----------------------------------------------------------

  private val WaitLine = "  receiveWaitTimeSeconds: "
  private val SocketLine = "    socketTimeoutMs: "
  private val AttemptLine = "    apiCallAttemptTimeoutMs: "

  private def withTimes(wait: Int, socket: Int, attempt: Int): String =
    set(
      set(set(ExampleText, WaitLine, "10", wait.toString), SocketLine, "30000", socket.toString),
      AttemptLine,
      "20000",
      attempt.toString
    )

  private def longPollErrors(text: String)(implicit loc: munit.Location): Vector[ConfigError] =
    errs(ScholarChainConfig.from, text)

  test("long poll: receiveWaitTimeSeconds * 1000 must be < apiCallAttemptTimeoutMs") {
    assertEquals(
      ok(
        ScholarChainConfig.from,
        withTimes(19, 30000, 20000)
      ).embeddingQueue.receiveWaitTimeSeconds,
      19
    )
    assertEquals(
      ok(
        ScholarChainConfig.from,
        withTimes(10, 30000, 10001)
      ).storageRuntime.http.apiCallAttemptTimeoutMs,
      10001
    )
    Vector(withTimes(20, 30000, 20000), withTimes(10, 30000, 10000), withTimes(10, 30000, 9999))
      .foreach { text =>
        val es = longPollErrors(text)
        assertEquals(es.map(_.path), Vector("embeddingQueue.receiveWaitTimeSeconds"))
        assert(es.head.message.contains("apiCallAttemptTimeoutMs"), es.head.message)
        assert(!es.head.message.contains("socketTimeoutMs"), es.head.message)
      }
  }

  test("long poll: receiveWaitTimeSeconds * 1000 must be < socketTimeoutMs") {
    // The largest wait (20 s) with both timeouts just above it.
    assertEquals(
      ok(ScholarChainConfig.from, withTimes(20, 20001, 20001)).embeddingQueue,
      ExpectedQueue.copy(receiveWaitTimeSeconds = 20)
    )
    assertEquals(
      ok(ScholarChainConfig.from, withTimes(10, 10001, 20000)).storageRuntime.http.socketTimeoutMs,
      10001
    )
    Vector(withTimes(10, 10000, 20000), withTimes(20, 20000, 20001), withTimes(10, 1, 20000))
      .foreach { text =>
        val es = longPollErrors(text)
        assertEquals(es.map(_.path), Vector("embeddingQueue.receiveWaitTimeSeconds"))
        assert(es.head.message.contains("socketTimeoutMs"), es.head.message)
        assert(!es.head.message.contains("apiCallAttemptTimeoutMs"), es.head.message)
      }
  }

  test("long poll: both violated bounds are reported; a zero wait is always allowed") {
    val es = longPollErrors(withTimes(10, 10000, 10000))
    assertEquals(es.map(_.path), Vector.fill(2)("embeddingQueue.receiveWaitTimeSeconds"))
    assert(es(0).message.contains("socketTimeoutMs"), es(0).message)
    assert(es(1).message.contains("apiCallAttemptTimeoutMs"), es(1).message)
    val zero = ok(ScholarChainConfig.from, withTimes(0, 1, 1))
    assertEquals(zero.embeddingQueue.receiveWaitTimeSeconds, 0)
  }

  test("long poll: the rule is cross-section, so the section reader alone does not apply it") {
    val text = withTimes(20, 20000, 20000)
    assertEquals(ok(EmbeddingQueueConfig.from, text).receiveWaitTimeSeconds, 20)
    assertEquals(ok(StorageHttpConfig.from, text).socketTimeoutMs, 20000)
    assert(ScholarChainConfig.from(doc(text)).isLeft)
    // The same rule is available to callers that hold both sections.
    val q = ok(EmbeddingQueueConfig.from, text)
    val h = ok(StorageHttpConfig.from, text)
    assertEquals(
      EmbeddingQueueConfig.checkLongPoll(q, h).swap.map(_.size),
      Right(2)
    )
    assertEquals(
      EmbeddingQueueConfig.checkLongPoll(q.copy(receiveWaitTimeSeconds = 19), h),
      Right(())
    )
  }

  test("long poll: not evaluated while either section has its own errors") {
    // An invalid http section reports only its own error, not a derived long-poll error.
    val badHttp = set(withTimes(20, 20000, 20000), "    maxConnections: ", "50", "0")
    assertEquals(
      errorPaths(ScholarChainConfig.from, badHttp),
      Vector("storageRuntime.http.maxConnections")
    )
    val badQueue = set(withTimes(20, 20000, 20000), "  maxReceiveCount: ", "5", "0")
    assertEquals(
      errorPaths(ScholarChainConfig.from, badQueue),
      Vector("embeddingQueue.maxReceiveCount")
    )
  }

  // ---- cross-section visibility-timeout rule --------------------------------------------------

  private val VisibilityPath = "embeddingQueue.visibilityTimeoutSeconds"

  private def withKnobs(k: Knobs, visibility: Long): String = {
    val t1 = set(ExampleText, "  receiveBatchSize: ", "10", k.batch.toString)
    val t2 = set(t1, "  concurrency: ", "4", k.concurrency.toString)
    val t3 = set(t2, "    maxAttempts: ", "5", k.attempts.toString)
    val t4 = set(t3, "    maxDelayMs: ", "5000", k.maxDelayMs.toString)
    val t5 = set(t4, "    apiCallTimeoutMs: ", "60000", k.callTimeoutMs.toString)
    set(t5, VisibilityLine, "1200", visibility.toString)
  }

  private def worstOf(text: String)(implicit loc: munit.Location): Long = {
    val q = ok(EmbeddingQueueConfig.from, text)
    val w = ok(EmbeddingWorkerConfig.from, text)
    val r = ok(StorageRuntimeConfig.from, text)
    EmbeddingQueueConfig.worstCaseBatchMs(q.receiveBatchSize, w.concurrency, r.retry, r.http)
  }

  /**
   * `visibility` is rejected at the visibility path with the minimum named; `visibility + 1` loads.
   */
  private def assertEdge(text: Long => String, rejected: Long, worst: Long)(implicit
      loc: munit.Location
  ): Unit = {
    val es = errs(ScholarChainConfig.from, text(rejected))
    assertEquals(es.map(_.path), Vector(VisibilityPath), s"visibility $rejected")
    assert(es.head.message.contains(s"$worst ms"), es.head.message)
    assert(
      es.head.message.contains(s"minimum visibilityTimeoutSeconds is ${rejected + 1}"),
      es.head.message
    )
    assertEquals(
      ok(
        ScholarChainConfig.from,
        text(rejected + 1)
      ).embeddingQueue.visibilityTimeoutSeconds.toLong,
      rejected + 1
    )
  }

  test(
    "visibility: the example's worst-case batch time is 960000 ms; equal is rejected, +1 loads"
  ) {
    // ceil(10 / min(4, 10)) * (5 * 60000 + 4 * 5000) = 3 * 320000.
    assertEquals(worstOf(ExampleText), 960000L)
    val r = ok(StorageRuntimeConfig.from, ExampleText)
    assertEquals(EmbeddingQueueConfig.minVisibilityTimeoutSeconds(10, 4, r.retry, r.http), 961L)
    assertEdge(v => withKnobs(Knobs(), v), 960L, 960000L)
    // Well below the bound is rejected too, with the same single error.
    assertEquals(
      errorPaths(ScholarChainConfig.from, withKnobs(Knobs(), 1L)),
      Vector(VisibilityPath)
    )
  }

  test("visibility: each participating field moves the bound") {
    val cases = Vector(
      // receiveBatchSize: fewer sequential waves of min(concurrency, batch) messages.
      Knobs(batch = 8) -> 640000L, // ceil(8 / 4) = 2 waves
      Knobs(batch = 3) -> 320000L, // min(4, 3) = 3 parallel, 1 wave
      Knobs(batch = 1) -> 320000L,
      // embeddingWorker.concurrency.
      Knobs(concurrency = 1) -> 3200000L, // 10 waves
      Knobs(concurrency = 5) -> 640000L, // 2 waves
      Knobs(concurrency = 10) -> 320000L, // 1 wave
      Knobs(concurrency = 64) -> 320000L, // concurrency above the batch size gains nothing
      // storageRuntime.retry.maxAttempts: attempts and the backoffs between them.
      Knobs(attempts = 1) -> 180000L, // 3 * (1 * 60000 + 0 * 5000)
      Knobs(attempts = 2) -> 375000L, // 3 * (2 * 60000 + 1 * 5000)
      Knobs(attempts = 10) -> 1935000L, // 3 * (10 * 60000 + 9 * 5000)
      // storageRuntime.retry.maxDelayMs.
      Knobs(maxDelayMs = 10000L) -> 1020000L, // 3 * (300000 + 4 * 10000)
      Knobs(maxDelayMs = 30000L) -> 1260000L, // 3 * (300000 + 4 * 30000)
      // storageRuntime.http.apiCallTimeoutMs.
      Knobs(callTimeoutMs = 30000) -> 510000L, // 3 * (5 * 30000 + 20000)
      Knobs(callTimeoutMs = 300000) -> 4560000L // 3 * (5 * 300000 + 20000)
    )
    cases.foreach { case (k, worst) =>
      assertNotEquals(worst, 960000L, k.toString)
      assertEquals(worstOf(withKnobs(k, 1200L)), worst, k.toString)
      assertEdge(v => withKnobs(k, v), worst / 1000L, worst)
    }
  }

  test("visibility: a bound that is not a whole second rounds the minimum up") {
    // 3 * (5 * 60000 + 4 * 5001) = 960012 ms: 960 s is too short, 961 s is enough.
    val k = Knobs(maxDelayMs = 5001L)
    assertEquals(worstOf(withKnobs(k, 1200L)), 960012L)
    assertEdge(v => withKnobs(k, v), 960L, 960012L)
  }

  test("visibility: fields outside the formula do not move the bound") {
    val variants = Vector(
      "    baseDelayMs: " -> ("100", "1"),
      "    maxElapsedMs: " -> ("60000", "1"),
      "    maxElapsedMs: " -> ("60000", "300000"),
      "    apiCallAttemptTimeoutMs: " -> ("20000", "60000"),
      "    socketTimeoutMs: " -> ("30000", "300000"),
      "  receiveWaitTimeSeconds: " -> ("10", "0"),
      "  maxReceiveCount: " -> ("5", "1000"),
      "  maxMessages: " -> ("15000", "1"),
      "  maxDurationMs: " -> ("3600000", "1")
    )
    variants.foreach { case (line, (from, to)) =>
      def text(v: Long) = set(withKnobs(Knobs(), v), line, from, to)
      assertEquals(worstOf(text(1200L)), 960000L, line)
      assertEdge(text, 960L, 960000L)
    }
  }

  test("visibility: every participating field at its maximum still fits within 43200 s") {
    // 10 waves * (10 * 300000 + 9 * 30000) = 32700000 ms.
    val k =
      Knobs(batch = 10, concurrency = 1, attempts = 10, maxDelayMs = 30000L, callTimeoutMs = 300000)
    assertEquals(worstOf(withKnobs(k, 43200L)), 32700000L)
    assertEdge(v => withKnobs(k, v), 32700L, 32700000L)
  }

  test("visibility: the rule is cross-section, so section readers alone do not apply it") {
    val text = withKnobs(Knobs(), 1L)
    val q = ok(EmbeddingQueueConfig.from, text)
    val w = ok(EmbeddingWorkerConfig.from, text)
    val r = ok(StorageRuntimeConfig.from, text)
    assertEquals(q.visibilityTimeoutSeconds, 1)
    assert(ScholarChainConfig.from(doc(text)).isLeft)
    // The same rule is available to callers that hold the sections (for example storage).
    val es = EmbeddingQueueConfig
      .checkVisibilityTimeout(q, w, r.retry, r.http)
      .fold(identity, _ => fail("accepted"))
    assertEquals(es.map(_.path), Vector(VisibilityPath))
    assert(es.head.message.contains("minimum visibilityTimeoutSeconds is 961"), es.head.message)
    assertEquals(
      EmbeddingQueueConfig.checkVisibilityTimeout(
        q.copy(visibilityTimeoutSeconds = 961),
        w,
        r.retry,
        r.http
      ),
      Right(())
    )
    assert(
      EmbeddingQueueConfig
        .checkVisibilityTimeout(q.copy(visibilityTimeoutSeconds = 960), w, r.retry, r.http)
        .isLeft
    )
  }

  test(
    "visibility: programmatic out-of-range inputs are errors at their own paths, never a crash"
  ) {
    val q = ok(EmbeddingQueueConfig.from, ExampleText)
    val w = ok(EmbeddingWorkerConfig.from, ExampleText)
    val r = ok(StorageRuntimeConfig.from, ExampleText)
    def paths(res: Either[Vector[ConfigError], Unit]) = res.fold(_.map(_.path), _ => Vector.empty)
    assertEquals(
      paths(EmbeddingQueueConfig.checkVisibilityTimeout(
        q,
        w.copy(concurrency = 0),
        r.retry,
        r.http
      )),
      Vector("embeddingWorker.concurrency")
    )
    assertEquals(
      paths(
        EmbeddingQueueConfig.checkVisibilityTimeout(
          q.copy(receiveBatchSize = 0),
          w,
          r.retry,
          r.http
        )
      ),
      Vector("embeddingQueue.receiveBatchSize")
    )
    assertEquals(
      paths(
        EmbeddingQueueConfig
          .checkVisibilityTimeout(
            q,
            w,
            r.retry.copy(maxAttempts = 0),
            r.http.copy(apiCallTimeoutMs = 0)
          )
      ),
      Vector("storageRuntime.retry.maxAttempts", "storageRuntime.http.apiCallTimeoutMs")
    )
    intercept[IllegalArgumentException](
      EmbeddingQueueConfig.worstCaseBatchMs(10, 0, r.retry, r.http)
    )
  }

  test("visibility: not evaluated while any participating section has its own errors") {
    // Each text violates the visibility rule (1 s) and has one section error; only that is reported.
    val tooShort = withKnobs(Knobs(), 1L)
    val cases = Vector(
      ("  maxReceiveCount: ", "5", "0", "embeddingQueue.maxReceiveCount"),
      ("  maxMessages: ", "15000", "0", "embeddingWorker.maxMessages"),
      ("    maxElapsedMs: ", "60000", "0", "storageRuntime.retry.maxElapsedMs"),
      ("    maxConnections: ", "50", "0", "storageRuntime.http.maxConnections"),
      ("    rankingDepth: ", "100", "0", "storageRuntime.metrics.rankingDepth")
    )
    cases.foreach { case (line, from, to, path) =>
      assertEquals(errorPaths(ScholarChainConfig.from, set(tooShort, line, from, to)), Vector(path))
    }
    // A participating field out of range reports its range error, not a derived rule error.
    assertEquals(
      errorPaths(ScholarChainConfig.from, set(tooShort, "  concurrency: ", "4", "0")),
      Vector("embeddingWorker.concurrency")
    )
    assertEquals(
      errorPaths(ScholarChainConfig.from, set(tooShort, "    maxAttempts: ", "5", "11")),
      Vector("storageRuntime.retry.maxAttempts")
    )
  }

  test("visibility and long-poll violations are reported together") {
    // Wait 20 s against apiCallAttemptTimeoutMs 20000 breaks the long-poll rule; 1 s visibility
    // breaks the batch-time rule.
    val text = set(withKnobs(Knobs(), 1L), WaitLine, "10", "20")
    assertEquals(
      errorPaths(ScholarChainConfig.from, text),
      Vector("embeddingQueue.receiveWaitTimeSeconds", VisibilityPath)
    )
  }

  test("errors in both sections and other sections are reported together") {
    val text = set(
      set(set(ExampleText, "  concurrency: ", "4", "65"), "  receiveBatchSize: ", "10", "11"),
      "    rankingDepth: ",
      "100",
      "0"
    )
    assertEquals(
      errorPaths(ScholarChainConfig.from, text),
      Vector(
        "storageRuntime.metrics.rankingDepth",
        "embeddingQueue.receiveBatchSize",
        "embeddingWorker.concurrency"
      )
    )
  }
}

object EmbeddingConfigSuite {

  /** The five fields of the worst-case batch time; defaults are the example's values. */
  final case class Knobs(
      batch: Int = 10,
      concurrency: Int = 4,
      attempts: Int = 5,
      maxDelayMs: Long = 5000L,
      callTimeoutMs: Int = 60000
  )
}
