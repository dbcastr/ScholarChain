package scholarchain.rag.embedding

import java.nio.charset.StandardCharsets
import java.util.concurrent.{ConcurrentLinkedQueue, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger

import scala.jdk.CollectionConverters.*

import scholarchain.core.config.{BedrockEmbeddingConfig, ScholarChainConfig, VoyageEmbeddingConfig}
import scholarchain.rag.{HashedBagOfWords, ManualClock, ManualSleeper, RagFixtures}
import scholarchain.storage.embedding.EmbedFailure

/**
 * A fake Voyage embeddings API (offline): records every request, answers with the deterministic
 * hashed bag-of-words vector of each input at the requested `output_dimension`, `usage.total_tokens`
 * = the words of all inputs, and the `data` items in reverse index order (so the client must put
 * them back in order). Scripted statuses and response shapes exercise every failure class. Never a
 * real network call.
 */
final class FakeVoyage(defaultDimension: Int) extends HttpPort {
  val requests = new ConcurrentLinkedQueue[HttpPost]()
  val statuses = new ConcurrentLinkedQueue[Integer]()
  @volatile var always: Option[Int] = None
  @volatile var refuseContaining: Option[String] = None
  @volatile var zeroFor: Option[String] = None
  @volatile var dropOne = false
  @volatile var duplicateIndex = false
  @volatile var wrongDimension = false
  @volatile var nanFor: Option[String] = None
  @volatile var echoHeadersInBody = false
  @volatile var throwTimeout = false
  @volatile var onRequest: Option[() => Unit] = None

  def bodies: Vector[ujson.Value] =
    requests.asScala.toVector.map(r => ujson.read(new String(r.body, StandardCharsets.UTF_8)))
  def inputs: Vector[Vector[String]] = bodies.map(_("input").arr.toVector.map(_.str))

  def post(request: HttpPost): HttpReply = {
    requests.add(request)
    onRequest.foreach(_())
    if (throwTimeout) throw new java.net.http.HttpTimeoutException("timed out")
    val body = ujson.read(new String(request.body, StandardCharsets.UTF_8))
    val texts = body("input").arr.toVector.map(_.str)
    val dim = body.obj.get("output_dimension").map(_.num.toInt).getOrElse(defaultDimension)
    val scripted = Option(statuses.poll()).map(_.intValue).orElse(always)
    val echo =
      if (echoHeadersInBody) request.headers.map { case (k, v) => s"$k=$v" }.mkString(";")
      else ""
    scripted match {
      case Some(s) if s != 200 =>
        HttpReply(s, s"""{"detail":"scripted $s $echo ${texts.mkString(" ")}"}""".getBytes)
      case _ if refuseContaining.exists(w => texts.exists(_.contains(w))) =>
        HttpReply(400, s"""{"detail":"input refused $echo"}""".getBytes)
      case _ =>
        val items = texts.zipWithIndex.map { case (t, i) =>
          val v: Vector[Double] =
            if (zeroFor.exists(t.contains)) Vector.fill(dim)(0.0)
            else if (wrongDimension) HashedBagOfWords.vector(t, dim + 1).map(_.toDouble)
            else HashedBagOfWords.vector(t, dim).map(_.toDouble)
          val arr =
            if (nanFor.exists(t.contains)) ujson.Arr.from(v.map(_ => ujson.Str("NaN")))
            else ujson.Arr.from(v.map(ujson.Num(_)))
          ujson.Obj(
            "object" -> "embedding",
            "embedding" -> arr,
            "index" -> (if (duplicateIndex) 0 else i)
          )
        }
        val data = (if (dropOne) items.drop(1) else items).reverse
        val tokens = texts.map(HashedBagOfWords.tokens(_).size.max(1)).sum
        val json = ujson.Obj(
          "object" -> "list",
          "data" -> ujson.Arr.from(data),
          "model" -> RagFixtures.VoyageModelId,
          "usage" -> ujson.Obj("total_tokens" -> tokens)
        )
        HttpReply(200, ujson.write(json).getBytes(StandardCharsets.UTF_8))
    }
  }
}

class VoyageEmbedderSuite extends munit.FunSuite {
  import RagFixtures.{VoyageTestKey, voyageConfig}

  private val dim = voyageConfig.s3Vectors.dimension
  private def settings: VoyageEmbeddingConfig =
    voyageConfig.models.embedding.asInstanceOf[VoyageEmbeddingConfig]
  private lazy val version: EmbeddingModelVersion =
    EmbeddingModelVersion.fromConfig(voyageConfig.models, voyageConfig.s3Vectors).toOption.get
  private def key: VoyageApiKey =
    VoyageApiKey.fromEnv(Map(VoyageApiKey.EnvVar -> VoyageTestKey)).toOption.get

  private final class World(val fake: FakeVoyage = new FakeVoyage(256)) {
    val clock = new ManualClock(1000000L)
    val sleeper = new ManualSleeper(clock)
    val client: ResilientEmbeddingClient =
      EmbeddingClients.voyage(fake, version, voyageConfig, settings, key, clock, sleeper, () => 0.5)
  }

  private def text(i: Int): String = s"surface code decoding study number $i with lattice qubits"

  // ---- model version and family --------------------------------------------------------------

  test("voyage-4-lite at 1024 has its own label, passes storage's grammar, and parses back") {
    val v = EmbeddingModelVersion.of("voyage-4-lite", 1024).toOption.get
    assertEquals(v.label, "voyage-4-lite/voyage-codec-v1/dim-1024/norm/float")
    assertEquals(v.family, EmbeddingFamily.VoyageText4Lite)
    assert(scholarchain.storage.embedding.ModelVersions.isValid(v.label))
    assertEquals(EmbeddingModelVersion.parse(v.label), Right(v))
    val titan = EmbeddingModelVersion.of(RagFixtures.ModelId, 1024).toOption.get
    assertNotEquals(v.label, titan.label)
    assert(EmbeddingModelVersion.of("voyage-4-lite", 768).isLeft, "unsupported dimension")
    assert(EmbeddingModelVersion.of("voyage-3", 1024).isLeft, "unsupported model")
    assertEquals(version.label, "voyage-4-lite/voyage-codec-v1/dim-256/norm/float")
  }

  test("the model family must belong to the configured provider") {
    val bedrockModelUnderVoyage = voyageConfig.models.copy(embeddingModel = RagFixtures.ModelId)
    val e = EmbeddingModelVersion.fromConfig(bedrockModelUnderVoyage, voyageConfig.s3Vectors)
    assert(e.left.exists(_.contains("models.embeddingProvider is voyage")), e.toString)
    val voyageUnderBedrock = RagFixtures.config.models.copy(embeddingModel = "voyage-4-lite")
    assert(EmbeddingModelVersion.fromConfig(
      voyageUnderBedrock,
      RagFixtures.config.s3Vectors
    ).isLeft)
  }

  // ---- API key ---------------------------------------------------------------------------------

  test(
    "a missing, empty or malformed key is refused at startup with a message that never holds the value"
  ) {
    val missing = VoyageApiKey.fromEnv(Map.empty)
    assert(
      missing.left.exists(_.contains("SCHOLARCHAIN_VOYAGE_API_KEY is not set")),
      missing.toString
    )
    val empty = VoyageApiKey.fromEnv(Map(VoyageApiKey.EnvVar -> "   \n"))
    assert(empty.left.exists(_.contains("is empty")), empty.toString)
    val bad = "abc\u0001secretvalue"
    val control = VoyageApiKey.fromEnv(Map(VoyageApiKey.EnvVar -> bad))
    assert(control.isLeft && !control.left.exists(_.contains("secretvalue")), control.toString)
    val ok = VoyageApiKey.fromEnv(Map(VoyageApiKey.EnvVar -> s"  $VoyageTestKey\n"))
    assertEquals(ok.map(_.value), Right(VoyageTestKey), "surrounding whitespace removed")
    assertEquals(ok.map(_.toString), Right("VoyageApiKey(<redacted>)"))
  }

  test("the key is sent only as the bearer header, and every request dump and error redacts it") {
    val w = new World
    w.fake.statuses.add(500)
    w.fake.echoHeadersInBody = true
    w.fake.always = Some(503)
    val r = w.client.embedDocuments(Vector(text(1)))
    w.fake.always = None
    val posts = w.fake.requests.asScala.toVector
    assert(posts.nonEmpty)
    posts.foreach { p =>
      assertEquals(p.headers, Vector("Authorization" -> s"Bearer $VoyageTestKey"))
      assert(!p.toString.contains(VoyageTestKey), p.toString)
      assert(p.toString.contains("Authorization: <redacted>"), p.toString)
      assert(!new String(p.body, StandardCharsets.UTF_8).contains(VoyageTestKey))
    }
    // The 5xx bodies echoed the key; no failure message carries a body, the key or the text.
    r.foreach {
      case Left(f) =>
        assert(!f.message.contains(VoyageTestKey), f.message)
        assert(!f.message.contains("lattice"), f.message)
      case Right(_) => fail("a 503 cannot succeed")
    }
    assertEquals(key.redact(s"x $VoyageTestKey y"), "x <redacted> y")
  }

  // ---- request shape ---------------------------------------------------------------------------

  test("request JSON: input array, model, input_type document or query, output_dimension, float") {
    val w = new World
    assert(w.client.embedDocuments(Vector(text(1), text(2))).forall(_.isRight))
    assert(w.client.embedQuery("who works on surface codes").isRight)
    val bodies = w.fake.bodies
    assertEquals(bodies.size, 2)
    assertEquals(
      bodies.head.obj.keys.toVector,
      Vector("input", "model", "input_type", "output_dimension", "output_dtype")
    )
    assertEquals(bodies.head("model").str, "voyage-4-lite")
    assertEquals(bodies.head("input_type").str, "document")
    assertEquals(bodies.head("output_dimension").num.toInt, voyageConfig.s3Vectors.dimension)
    assertEquals(bodies.head("output_dtype").str, "float")
    assertEquals(bodies.head("input").arr.size, 2)
    assertEquals(bodies(1)("input_type").str, "query")
    val post = w.fake.requests.peek()
    assertEquals(post.uri.toString, "https://api.voyage.test/v1/embeddings")
    assertEquals(post.timeoutMs, settings.requestTimeoutSeconds * 1000L)
  }

  test("batching respects maxTextsPerRequest and maxTokensPerRequest, in input order") {
    val w = new World
    val texts = (1 to 19).toVector.map(text)
    val out = w.client.embedDocuments(texts)
    assertEquals(out.map(_.isRight), Vector.fill(19)(true))
    val sizes = w.fake.inputs.map(_.size)
    assertEquals(sizes, Vector(8, 8, 3), "maxTextsPerRequest 8")
    assertEquals(w.fake.inputs.flatten, texts, "order kept")
    // Each result is the vector of its own text, although the fake answers in reverse order.
    texts.zip(out).foreach { case (t, r) =>
      assertEquals(r, Right(HashedBagOfWords.vector(t, dim)))
    }

    // Token bound: 4000 estimated tokens per request (ceil(chars / 3)); 1500-char texts are about
    // 500 tokens each, so at most 8 by count but also 8 by tokens; 3000-char texts (1000 tokens)
    // go 4 per request.
    val w2 = new World
    val long = (1 to 9).toVector.map(i => (text(i) + " ") * 50).map(_.take(3000))
    assert(w2.client.embedDocuments(long).forall(_.isRight))
    assertEquals(w2.fake.inputs.map(_.size), Vector(4, 4, 1))
    w2.fake.inputs.foreach(in =>
      assert(in.map(t => scholarchain.rag.ingest.EmbeddingCost.estimateTokens(t)).sum <= 4000L)
    )
    // A text whose estimate alone exceeds the token bound is refused without a request.
    val w3 = new World
    val huge = "lattice " * 2000
    assert(w3.client.embedDocuments(
      Vector(huge)
    ).head.left.exists(_.isInstanceOf[EmbedFailure.Permanent]))
    assertEquals(w3.fake.requests.size, 0)
  }

  // ---- response validation ---------------------------------------------------------------------

  test("response validation: count, index set, dimension, finite values and the zero vector") {
    def outcome(f: FakeVoyage => Unit, texts: Vector[String] = Vector(text(1), text(2))) = {
      val w = new World
      f(w.fake)
      (w.client.embedDocuments(texts), w.fake.requests.size)
    }
    // A wrong count or a repeated index is a malformed response: retried in-process, then Transient.
    val (dropped, droppedCalls) = outcome(_.dropOne = true)
    assert(dropped.forall(_.left.exists(_.isInstanceOf[EmbedFailure.Transient])), dropped.toString)
    assert(droppedCalls > 1, "malformed responses are retried")
    val (dup, _) = outcome(_.duplicateIndex = true)
    assert(dup.forall(_.left.exists(_.message.contains("indices"))), dup.toString)
    // Item problems fail only their own text, permanently.
    val (zero, _) = outcome(_.zeroFor = Some("number 2"))
    assert(zero(0).isRight)
    assert(zero(1).left.exists(f =>
      f.isInstanceOf[EmbedFailure.Permanent] && f.message.contains("zero")
    ))
    val (nan, _) = outcome(_.nanFor = Some("number 1"))
    assert(nan(0).left.exists(_.isInstanceOf[EmbedFailure.Transient]), "non-numeric element")
    val (wrong, _) = outcome(_.wrongDimension = true)
    assert(wrong.forall(_.left.exists(_.message.contains("dimensions"))), wrong.toString)
    // The codec on its own: non-finite (after float32 conversion) and garbage bodies.
    val item = ujson.Obj(
      "index" -> 0,
      "embedding" -> ujson.Arr.from(Vector.fill(dim)(ujson.Num(1e300)))
    )
    val big = ujson.write(ujson.Obj(
      "data" -> ujson.Arr(item),
      "usage" -> ujson.Obj("total_tokens" -> 3)
    )).getBytes
    assert(VoyageCodec.response(
      big,
      1,
      dim
    ).toOption.get.results.head.left.exists(_.message.contains("non-finite")))
    assert(VoyageCodec.response("nope".getBytes, 1, dim).isLeft)
    val noUsage = ujson.write(ujson.Obj("data" -> ujson.Arr())).getBytes
    assert(VoyageCodec.response(noUsage, 0, dim).left.exists(_.message.contains("total_tokens")))
  }

  test("a refused batch is retried text by text, so only the refused text fails") {
    val w = new World
    w.fake.refuseContaining = Some("number 3")
    val out = w.client.embedDocuments((1 to 5).toVector.map(text))
    assertEquals(out.map(_.isRight), Vector(true, true, false, true, true))
    assert(out(2).left.exists(_.isInstanceOf[EmbedFailure.Permanent]))
    assertEquals(w.fake.inputs.map(_.size), Vector(5, 1, 1, 1, 1, 1))
  }

  // ---- retries, throttles, pacing --------------------------------------------------------------

  test("429 and 5xx are retried in-process with backoff and succeed without surfacing a failure") {
    val w = new World
    Vector(429, 503, 500, 429).foreach(s => w.fake.statuses.add(s))
    val out = w.client.embedDocuments(Vector(text(1), text(2)))
    assert(out.forall(_.isRight), out.toString)
    assertEquals(w.fake.requests.size, 5)
    assertEquals(w.client.stats.throttles.get(), 2L)
    assertEquals(w.client.stats.retries.get(), 4L)
    assert(w.sleeper.sleeps.get() >= 4, "backoff between attempts")
  }

  test("timeouts are retryable; a persistent failure ends at the time budget, not before") {
    val w = new World
    val p = w.client.documents
    // Every attempt runs its full timeout (simulated), then fails with a timeout.
    w.fake.onRequest = Some(() => w.clock.advance(p.attemptTimeoutMs))
    w.fake.throwTimeout = true
    val start = w.clock.nowMillis()
    val out = w.client.embedDocuments(Vector(text(1)))
    assert(out.head.left.exists(f =>
      f.isInstanceOf[EmbedFailure.Transient] && f.message.contains("timed out")
    ))
    val elapsed = w.clock.nowMillis() - start
    val attempts = w.fake.requests.size
    // Attempts continued while one more could still finish inside the budget, and no longer.
    assert(elapsed <= p.budgetMs, s"$elapsed ms")
    assert(
      elapsed + p.attemptTimeoutMs > p.budgetMs - p.maxDelayMs,
      s"stopped early at $elapsed ms"
    )
    assertEquals(attempts.toLong, (p.budgetMs - p.attemptTimeoutMs) / p.attemptTimeoutMs + 1L)
  }

  test("401 and 403 are not retried and are counted as credential failures") {
    Vector(401, 403).foreach { s =>
      val w = new World
      w.fake.always = Some(s)
      val out = w.client.embedDocuments(Vector(text(1), text(2)))
      assertEquals(w.fake.requests.size, 1)
      assert(out.forall(_.left.exists(_.isInstanceOf[EmbedFailure.Transient])), "work stays queued")
      assertEquals(w.client.stats.authFailures.get(), 1L)
    }
  }

  test("query embedding makes one attempt and fails transiently on a throttle") {
    val w = new World
    w.fake.always = Some(429)
    assert(w.client.embedQuery("surface codes").left.exists(_.isInstanceOf[EmbedFailure.Transient]))
    assertEquals(w.fake.requests.size, 1)
  }

  test("the rate limiter enforces requests per minute and tokens per minute on a fake clock") {
    val clock = new ManualClock(0L)
    val sleeper = new ManualSleeper(clock)
    val rpm = new EmbeddingRateLimiter(60, None, clock, sleeper)
    val starts = (1 to 130).map(_ => { rpm.acquire(1L, Long.MaxValue); clock.nowMillis() }).toVector
    starts.foreach(t => assert(starts.count(x => x >= t && x < t + 60000L) <= 60, s"window at $t"))
    assertEquals(starts.take(3), Vector(0L, 1000L, 2000L))
    // Tokens: 6000 per minute; requests of 1000 tokens start 10 s apart even with a high RPM.
    val c2 = new ManualClock(0L)
    val tpm = new EmbeddingRateLimiter(6000, Some(6000L), c2, new ManualSleeper(c2))
    val t2 = (1 to 13).map(_ => { tpm.acquire(1000L, Long.MaxValue); c2.nowMillis() }).toVector
    assertEquals(t2.take(3), Vector(0L, 10000L, 20000L))
    t2.foreach(t =>
      assert(t2.count(x => x >= t && x < t + 60000L) * 1000L <= 6000L, s"window at $t")
    )
    // A response with more tokens than estimated delays the next slot by the difference.
    tpm.reconcile(1000L, 4000L)
    val before = c2.nowMillis()
    tpm.acquire(1L, Long.MaxValue)
    assertEquals(c2.nowMillis() - before, 10000L + 30000L)
    // A slot beyond the caller's latest start is refused without waiting or reserving.
    val c3 = new ManualClock(0L)
    val s3 = new ManualSleeper(c3)
    val l3 = new EmbeddingRateLimiter(1, None, c3, s3)
    assertEquals(l3.acquire(1L, 0L), Right(0L))
    assertEquals(l3.acquire(1L, 59999L), Left(60000L))
    assertEquals(s3.sleeps.get(), 0L)
    assertEquals(l3.acquire(1L, 60000L), Right(60000L))
  }

  test("the limiter paces concurrent callers: reserved slots are spaced by the request interval") {
    val clock = new ManualClock(0L)
    val limiter = new EmbeddingRateLimiter(600, None, clock, new ManualSleeper(clock))
    val pool = Executors.newFixedThreadPool(8)
    val slots = new ConcurrentLinkedQueue[java.lang.Long]()
    try {
      val tasks = (1 to 40).map(_ =>
        new java.util.concurrent.Callable[Unit] {
          def call(): Unit = { limiter.reserve(1L, Long.MaxValue).foreach(s => slots.add(s)); () }
        }
      )
      pool.invokeAll(tasks.asJava).asScala.foreach(_.get())
    } finally { pool.shutdownNow(); () }
    val sorted = slots.asScala.toVector.map(_.longValue).sorted
    assertEquals(sorted, (0 until 40).toVector.map(_ * 100L))
  }

  // ---- coalescing storage adapter --------------------------------------------------------------

  test("concurrent worker calls are coalesced into one request, each caller gets its own vector") {
    val w = new World
    val n = 6
    val batching = new BatchingTextEmbedder(
      new EmbeddingClient {
        def version: EmbeddingModelVersion = w.client.version
        def stats: EmbedderStats = w.client.stats
        def maxBatchTexts: Int = n // the batch closes when all n callers have joined
        def embedDocuments(texts: Vector[String]) = w.client.embedDocuments(texts)
        def embedQuery(text: String) = w.client.embedQuery(text)
        def textEmbedder = throw new IllegalStateException("unused")
      },
      lingerMs = 30000L
    )
    val pool = Executors.newFixedThreadPool(n)
    try {
      val tasks = (1 to n).map(i =>
        new java.util.concurrent.Callable[Either[EmbedFailure, Vector[Float]]] {
          def call() = batching.embed(HashedBagOfWords.input(text(i)))
        }
      )
      val results = pool.invokeAll(tasks.asJava, 60, TimeUnit.SECONDS).asScala.toVector.map(_.get())
      assertEquals(w.fake.requests.size, 1, "one request for the whole batch")
      assertEquals(w.fake.inputs.head.toSet, (1 to n).map(text).toSet)
      (1 to n).zip(results).foreach { case (i, r) =>
        assertEquals(r, Right(HashedBagOfWords.vector(text(i), dim)))
      }
      assertEquals(batching.batches.get(), 1L)
    } finally { pool.shutdownNow(); () }
  }

  test("a coalesced batch with one refused text fails only that caller") {
    val w = new World
    w.fake.refuseContaining = Some("number 2")
    val batching = w.client.textEmbedder
    assertEquals(batching.modelVersion, version.label)
    assertEquals(batching.dimension, dim)
    val pool = Executors.newFixedThreadPool(3)
    try {
      val tasks = (1 to 3).map(i =>
        new java.util.concurrent.Callable[Either[EmbedFailure, Vector[Float]]] {
          def call() = batching.embed(HashedBagOfWords.input(text(i)))
        }
      )
      val rs = pool.invokeAll(tasks.asJava, 60, TimeUnit.SECONDS).asScala.toVector.map(_.get())
      assertEquals(rs.map(_.isRight), Vector(true, false, true))
    } finally { pool.shutdownNow(); () }
  }

  test("Bedrock's client is never coalesced: one Titan request per text") {
    val clock = new ManualClock(0L)
    val b = BedrockEmbedder.paced(
      new BedrockEmbedder(new FakeBedrock(256), RagFixtures.modelVersion),
      RagFixtures.config,
      RagFixtures.config.models.embedding.asInstanceOf[BedrockEmbeddingConfig],
      clock,
      new ManualSleeper(clock),
      () => 0.5
    )
    assertEquals(b.maxBatchTexts, 1)
    val out = b.embedDocuments(Vector(text(1), text(2), text(3)))
    assert(out.forall(_.isRight))
    assertEquals(b.stats.calls.get(), 3L)
    assertEquals(clock.nowMillis(), 2000L, "60 requests per minute: one start per second")
    assertEquals(b.textEmbedder.embed(HashedBagOfWords.input(text(4))).map(_.size), Right(256))
  }

  // ---- provider selection ----------------------------------------------------------------------

  private final class CountingTransports {
    val bedrockOpened = new AtomicInteger(0)
    val voyageOpened = new AtomicInteger(0)
    val voyage = new FakeVoyage(256)
    val bedrock = new FakeBedrock(256)
    val transports = EmbeddingTransports(
      () => { bedrockOpened.incrementAndGet(); Right((bedrock, () => ())) },
      () => { voyageOpened.incrementAndGet(); Right((voyage, () => ())) }
    )
  }

  private def build(config: ScholarChainConfig, env: Map[String, String], t: CountingTransports) = {
    val clock = new ManualClock(0L)
    EmbeddingClients.of(config, env, t.transports, clock, new ManualSleeper(clock), () => 0.5)
  }

  test("the provider is selected by configuration, and query embedding uses the same provider") {
    val keyEnv = Map(VoyageApiKey.EnvVar -> VoyageTestKey)
    val tv = new CountingTransports
    val (voyage, _) = build(voyageConfig, keyEnv, tv).toOption.get
    assertEquals(voyage.modelVersion, version.label)
    assert(voyage.embedQuery("surface codes").isRight)
    assert(voyage.embedDocuments(Vector(text(1))).head.isRight)
    assertEquals((tv.voyageOpened.get(), tv.bedrockOpened.get()), (1, 0))
    assertEquals(tv.voyage.bodies.map(_("input_type").str), Vector("query", "document"))
    assertEquals(tv.bedrock.calls.get(), 0)

    val tb = new CountingTransports
    val (bedrock, _) = build(RagFixtures.config, keyEnv, tb).toOption.get
    assertEquals(bedrock.modelVersion, RagFixtures.modelVersion.label)
    assert(bedrock.embedQuery("surface codes").isRight)
    assertEquals((tb.voyageOpened.get(), tb.bedrockOpened.get()), (0, 1))
    assertEquals(tb.voyage.requests.size, 0)
    assertEquals(bedrock.rateLimiter.requestsPerMinute, 60)
    assertEquals(voyage.rateLimiter.requestsPerMinute, settings.requestsPerMinute)
    assertEquals(voyage.rateLimiter.tokensPerMinute, Some(settings.tokensPerMinute.toLong))
  }

  test(
    "voyage without a key, or with a request timeout above apiCallTimeoutMs, is refused before any transport opens"
  ) {
    val t = new CountingTransports
    val missing = build(voyageConfig, Map.empty, t)
    assert(missing.left.exists(_.contains(VoyageApiKey.EnvVar)), missing.toString)
    val slow = RagFixtures.configWith(
      RagFixtures.voyageEnv,
      s => RagFixtures.toVoyage(s).replace("requestTimeoutSeconds: 5", "requestTimeoutSeconds: 10")
    )
    val timeout = build(slow, Map(VoyageApiKey.EnvVar -> VoyageTestKey), t)
    assert(timeout.left.exists(_.contains("apiCallTimeoutMs")), timeout.toString)
    assertEquals(t.voyageOpened.get(), 0)
    // The raw Bedrock factory refuses a voyage configuration (no silent Titan fallback).
    val creds = software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider.create()
    assert(BedrockEmbedder.fromConfig(voyageConfig, creds).left.exists(_.contains("not bedrock")))
  }

  test("the document policy keeps every chain inside core's per-message visibility bound") {
    val c = RagFixtures.config
    val p = EmbeddingCallPolicy.documents(c, c.storageRuntime.http.apiCallTimeoutMs.toLong)
    val r = c.storageRuntime.retry
    val perMessage =
      r.maxAttempts.toLong * c.storageRuntime.http.apiCallTimeoutMs + (r.maxAttempts - 1L) *
        r.maxDelayMs
    assertEquals(EmbeddingCallPolicy.perMessageBoundMs(c), perMessage)
    assert(p.budgetMs + EmbeddingCallPolicy.CoalesceLingerMs <= perMessage)
    val q = EmbeddingCallPolicy.queries(c, 1000L)
    assertEquals(q.maxAttempts, 1)
    assertEquals(q.budgetMs, 1000L + EmbeddingCallPolicy.QueryMaxPacingWaitMs)
  }

  test("an input the family refuses fails alone and is never sent") {
    val w = new World
    val out = w.client.embedDocuments(Vector("", text(1), "x" * 32001, "bad \uD800 surrogate"))
    assertEquals(out.map(_.isRight), Vector(false, true, false, false))
    assertEquals(w.fake.inputs, Vector(Vector(text(1))))
  }
}
