package scholarchain.rag.embedding

import java.net.{InetAddress, InetSocketAddress, URI}
import java.net.http.HttpTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}

import scala.jdk.CollectionConverters.*

import com.sun.net.httpserver.{HttpExchange, HttpServer}

import scholarchain.core.config.{ScholarChainConfig, VoyageEmbeddingConfig}
import scholarchain.rag.{ManualClock, ManualSleeper, RagFixtures}
import scholarchain.storage.embedding.EmbedFailure

/**
 * A local HTTP/1.1 server on the loopback interface (port chosen by the OS), for transport tests
 * that need real sockets: no external network, no Voyage, no key. Modes:
 *   - `StallBody`: sends 200 headers announcing `announcedBytes`, writes the first few bytes, then
 *     stalls until [[close]] (a body that stops mid-read);
 *   - `StallHeaders`: never sends the headers until [[close]];
 *   - `Reply(status, body)`: answers at once.
 */
final class LocalHttpServer(mode: LocalHttpServer.Mode) extends AutoCloseable {
  import LocalHttpServer.*

  private val release = new CountDownLatch(1)
  private val pool = Executors.newCachedThreadPool { (r: Runnable) =>
    val t = new Thread(r, "local-http-server")
    t.setDaemon(true)
    t
  }
  val requests = new AtomicInteger(0)
  val headersSent = new AtomicBoolean(false)
  val partialBodySent = new AtomicBoolean(false)

  private val server =
    HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress, 0), 0)
  server.setExecutor(pool)
  server.createContext(
    "/",
    (ex: HttpExchange) =>
      try {
        requests.incrementAndGet()
        ex.getRequestBody.readAllBytes(): Unit
        mode match {
          case StallBody(announced) =>
            ex.getResponseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, announced)
            headersSent.set(true)
            val out = ex.getResponseBody
            out.write("{\"data\":[".getBytes(StandardCharsets.UTF_8))
            out.flush()
            partialBodySent.set(true)
            release.await(60, TimeUnit.SECONDS): Unit
          case StallHeaders =>
            release.await(60, TimeUnit.SECONDS): Unit
          case Reply(status, body) =>
            ex.sendResponseHeaders(status, body.length.toLong)
            headersSent.set(true)
            ex.getResponseBody.write(body)
        }
      } catch { case _: Exception => () }
      finally ex.close()
  )
  server.start()

  val uri: URI =
    URI.create(
      s"http://${server.getAddress.getAddress.getHostAddress}:${server.getAddress.getPort}/v1/embeddings"
    )

  def close(): Unit = {
    release.countDown()
    server.stop(0)
    pool.shutdownNow(): Unit
  }
}

object LocalHttpServer {
  sealed trait Mode
  final case class StallBody(announcedBytes: Long) extends Mode
  case object StallHeaders extends Mode
  final case class Reply(status: Int, body: Array[Byte]) extends Mode

  /** An [[HttpPort]] that sends every request to `server` instead of its own URI. */
  def redirectedTo(server: LocalHttpServer, port: HttpPort): HttpPort =
    new HttpPort {
      def post(request: HttpPost): HttpReply = port.post(request.copy(uri = server.uri))
    }
}

/**
 * Review-19 findings 1-3 (work order 49): the time bounds of the Voyage client.
 *   1. One deadline per embedDocuments call, splits and per-text retries included.
 *   2. The JDK transport bounds the whole exchange, body included, and the timeout is transient.
 *   3. Query requests are bounded by min(requestTimeoutSeconds, apiCallAttemptTimeoutMs).
 */
class VoyageTimeBoundsSuite extends munit.FunSuite {
  import LocalHttpServer.*
  import RagFixtures.{VoyageTestKey, voyageConfig}

  private def settingsOf(c: ScholarChainConfig): VoyageEmbeddingConfig =
    c.models.embedding.asInstanceOf[VoyageEmbeddingConfig]
  private lazy val version: EmbeddingModelVersion =
    EmbeddingModelVersion.fromConfig(voyageConfig.models, voyageConfig.s3Vectors).toOption.get
  private def key: VoyageApiKey =
    VoyageApiKey.fromEnv(Map(VoyageApiKey.EnvVar -> VoyageTestKey)).toOption.get

  private final class World(config: ScholarChainConfig = voyageConfig) {
    val fake = new FakeVoyage(256)
    val clock = new ManualClock(1000000L)
    val sleeper = new ManualSleeper(clock)
    val client: ResilientEmbeddingClient =
      EmbeddingClients.voyage(
        fake,
        version,
        config,
        settingsOf(config),
        key,
        clock,
        sleeper,
        () => 0.5
      )
  }

  private def text(i: Int): String = s"surface code decoding study number $i with lattice qubits"

  private def elapsedMs(f: => Unit): Long = {
    val t0 = System.nanoTime()
    f
    (System.nanoTime() - t0) / 1000000L
  }

  // ---- finding 1: one deadline per received batch ---------------------------------------------

  test(
    "a refused batch's per-text retries share the call's one deadline (core's per-message bound)"
  ) {
    val w = new World
    val p = w.client.documents
    // The coalesced request is refused (400); every per-text request then runs its full attempt
    // timeout and times out. Before the fix each per-text retry had a fresh budget of its own.
    w.fake.statuses.add(400)
    w.fake.onRequest = Some(() =>
      if (w.fake.requests.size > 1) {
        w.clock.advance(p.attemptTimeoutMs)
        throw new HttpTimeoutException("timed out")
      }
    )
    val start = w.clock.nowMillis()
    val out = w.client.embedDocuments((1 to 5).toVector.map(text))
    val elapsed = w.clock.nowMillis() - start

    assert(elapsed <= p.budgetMs, s"$elapsed ms > ${p.budgetMs} ms")
    assert(
      elapsed + EmbeddingCallPolicy.CoalesceLingerMs <=
        EmbeddingCallPolicy.perMessageBoundMs(voyageConfig),
      s"$elapsed ms outside core's per-message bound"
    )
    // 5 texts with a fresh budget each would have needed about 5 budgets.
    assert(elapsed < 2L * p.budgetMs)
    assert(out.forall(_.left.exists(_.isInstanceOf[EmbedFailure.Transient])), out.toString)
    assert(out.head.left.exists(_.message.contains("timed out")), out.head.toString)
    // The later texts' turn came after the deadline: they fail transiently without a request.
    out.tail.foreach(r => assert(r.left.exists(_.message.contains("not started")), r.toString))
    assertEquals(w.client.stats.budgetRefusals.get(), 4L)
    val inputs = w.fake.inputs
    assertEquals(inputs.head.size, 5)
    assert(inputs.tail.forall(_ == Vector(text(1))), "only the first text was retried alone")
    assert(inputs.size - 1 <= (p.budgetMs / p.attemptTimeoutMs + 1L).toInt, s"${inputs.size}")
  }

  test("every request group of one call shares the call's deadline") {
    val w = new World
    val p = w.client.documents
    w.fake.onRequest = Some(() => {
      w.clock.advance(p.attemptTimeoutMs)
      throw new HttpTimeoutException("timed out")
    })
    val start = w.clock.nowMillis()
    val out = w.client.embedDocuments((1 to 19).toVector.map(text)) // groups of 8, 8 and 3
    val elapsed = w.clock.nowMillis() - start
    assert(elapsed <= p.budgetMs, s"$elapsed ms > ${p.budgetMs} ms")
    assertEquals(out.size, 19)
    assert(out.forall(_.left.exists(_.isInstanceOf[EmbedFailure.Transient])))
    assert(w.fake.requests.size <= (p.budgetMs / p.attemptTimeoutMs + 1L).toInt)
    assertEquals(w.client.stats.budgetRefusals.get(), 2L, "groups 2 and 3 never started")
  }

  // ---- finding 2: the whole HTTP exchange is bounded ------------------------------------------

  private val jdk = new JdkHttpPort(JdkHttpPort.client(1000L))

  private def post(uri: URI, timeoutMs: Long, maxBytes: Long = 1L << 20) =
    HttpPost(uri, Vector.empty, "{}".getBytes(StandardCharsets.UTF_8), timeoutMs, maxBytes)

  /** One complete exchange first, so class loading and connection setup do not eat the bound. */
  private def warmUp(): Unit = {
    val s = new LocalHttpServer(Reply(200, "{}".getBytes(StandardCharsets.UTF_8)))
    try assertEquals(jdk.post(post(s.uri, 10000L)).status, 200)
    finally s.close()
  }

  test("a body that stalls mid-read ends at the request's bound with HttpTimeoutException") {
    warmUp()
    val server = new LocalHttpServer(StallBody(1L << 20))
    try {
      val ms = elapsedMs {
        intercept[HttpTimeoutException](jdk.post(post(server.uri, 1000L))): Unit
      }
      assert(server.headersSent.get() && server.partialBodySent.get(), "the stall was mid-body")
      assert(ms >= 980L, s"ended early at $ms ms")
      assert(ms < 3500L, s"the stalled body ran $ms ms past a 1000 ms bound")
    } finally server.close()
  }

  test("a server that never answers ends at the request's bound") {
    val server = new LocalHttpServer(StallHeaders)
    try {
      val ms = elapsedMs {
        intercept[HttpTimeoutException](jdk.post(post(server.uri, 400L))): Unit
      }
      assert(ms >= 380L && ms < 3000L, s"$ms ms")
    } finally server.close()
  }

  test("the stalled exchange is classed as transient by the embedder, on the query bound") {
    val server = new LocalHttpServer(StallBody(1L << 20))
    try {
      val embedder = new VoyageEmbedder(
        redirectedTo(server, jdk),
        version,
        settingsOf(voyageConfig),
        key,
        queryAttemptTimeoutMs = 800L
      )
      warmUp()
      var r: Either[RequestFailure, BatchEmbedding] = null
      val ms = elapsedMs { r = embedder.request(Vector(text(1)), EmbeddingInputType.Query) }
      assert(server.partialBodySent.get(), "the stall was mid-body")
      assert(
        r.left.exists {
          case RequestFailure.Retryable(m) => m.contains("timed out") && !m.contains(VoyageTestKey)
          case _ => false
        },
        r.toString
      )
      assertEquals(embedder.stats.transientFailures.get(), 1L)
      assert(ms >= 780L && ms < 3500L, s"$ms ms")
    } finally server.close()
  }

  test("complete replies still arrive whole; an oversized body fails with ResponseTooLarge") {
    val body = """{"ok":true}""".getBytes(StandardCharsets.UTF_8)
    val ok = new LocalHttpServer(Reply(200, body))
    try {
      val r = jdk.post(post(ok.uri, 5000L))
      assertEquals(r.status, 200)
      assertEquals(new String(r.body, StandardCharsets.UTF_8), """{"ok":true}""")
    } finally ok.close()
    val refused = new LocalHttpServer(Reply(429, "{}".getBytes(StandardCharsets.UTF_8)))
    try assertEquals(jdk.post(post(refused.uri, 5000L)).status, 429)
    finally refused.close()
    val big = new LocalHttpServer(Reply(200, Array.fill[Byte](4096)('x'.toByte)))
    try {
      intercept[ResponseTooLarge](jdk.post(post(big.uri, 5000L, maxBytes = 1000L))): Unit
    } finally big.close()
  }

  // ---- finding 3: the query attempt bound -----------------------------------------------------

  test(
    "query requests use min(requestTimeoutSeconds, apiCallAttemptTimeoutMs); documents keep theirs"
  ) {
    val http = voyageConfig.storageRuntime.http
    val requestMs = settingsOf(voyageConfig).requestTimeoutSeconds * 1000L
    assert(http.apiCallAttemptTimeoutMs.toLong < requestMs, "the fixture makes the bounds differ")
    val w = new World
    assert(w.client.embedDocuments(Vector(text(1))).head.isRight)
    assert(w.client.embedQuery("surface codes").isRight)
    val posts = w.fake.requests.asScala.toVector
    assertEquals(posts.map(_.timeoutMs), Vector(requestMs, http.apiCallAttemptTimeoutMs.toLong))
    assertEquals(w.client.queries.attemptTimeoutMs, http.apiCallAttemptTimeoutMs.toLong)
    assertEquals(w.client.documents.attemptTimeoutMs, requestMs)

    // With apiCallAttemptTimeoutMs above the Voyage bound, the Voyage bound applies to queries.
    val wide = RagFixtures.configWith(
      RagFixtures.voyageEnv,
      s =>
        RagFixtures.toVoyage(s).replace(
          "apiCallAttemptTimeoutMs: 4900",
          "apiCallAttemptTimeoutMs: 9000"
        )
    )
    val w2 = new World(wide)
    assert(w2.client.embedQuery("surface codes").isRight)
    assertEquals(w2.fake.requests.peek().timeoutMs, requestMs)
    assertEquals(EmbeddingCallPolicy.queryAttemptMs(wide, requestMs), requestMs)
    assertEquals(EmbeddingCallPolicy.queryAttemptMs(voyageConfig, requestMs), 4900L)
  }

  test("a query bound above the document bound is refused") {
    intercept[IllegalArgumentException](
      new VoyageEmbedder(
        new FakeVoyage(256),
        version,
        settingsOf(voyageConfig),
        key,
        queryAttemptTimeoutMs = settingsOf(voyageConfig).requestTimeoutSeconds * 1000L + 1L
      )
    ): Unit
  }
}
