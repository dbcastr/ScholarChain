package scholarchain.services.runtime

import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

import scala.jdk.CollectionConverters.*

import scholarchain.core.config.{ScholarChainConfig, ServicesConfig}
import scholarchain.rag.{ManualClock, ManualSleeper, RagFixtures}
import scholarchain.rag.embedding.{
  EmbeddingClients, EmbeddingModelVersion, EmbeddingTransports, FakeBedrock, FakeVoyage,
  QueryEmbedder
}
import scholarchain.rag.workflow.{EchoModel, ModelClient, WorkflowClock}
import scholarchain.services.{GraphFixture, ServiceFixtures}
import scholarchain.services.ServiceFixtures.{CapturingLog, FakeEngine}
import scholarchain.services.app.AnswerEngine
import scholarchain.storage.{ServicesStorageFixtures, StoragePorts}
import scholarchain.storage.common.{Clock, CollectingRejectSink, Sleeper}
import scholarchain.storage.dynamodb.InMemoryDynamoStore
import scholarchain.storage.neptune.CypherExecutor
import scholarchain.storage.queue.{InMemoryMessageQueue, QueryJobQueue, QueryJobQueueBounds}
import scholarchain.storage.s3.InMemoryObjectStore
import scholarchain.storage.vectors.InMemoryVectorStore

/**
 * Phase 15 work order 44: the runtime services use the configured embedding provider (rag's
 * `EmbeddingClients`), offline. Only query-api and the query worker open the query embedder; under
 * `models.embeddingProvider: voyage` they need `SCHOLARCHAIN_VOYAGE_API_KEY` and refuse to start
 * without it, with a reason that names the variable and never holds a key; jobs-api, evidence-api,
 * explain-api and graph-api start without it; bedrock behaves as before. The Voyage API and Bedrock
 * are rag's fakes (`FakeVoyage`, `FakeBedrock`); the key is rag's dummy test key. No network call.
 */
class QueryEmbeddingSuite extends munit.FunSuite {

  private val Key = RagFixtures.VoyageTestKey
  private val KeyVar = QueryEmbedding.KeyVariable
  private val keyEnv = Map(KeyVar -> Key)

  private def labelOf(c: ScholarChainConfig): String =
    EmbeddingModelVersion.fromConfig(c.models, c.s3Vectors).fold(e => fail(e), _.label)

  private val voyageLabel = labelOf(RagFixtures.voyageConfig)
  private val bedrockLabel = labelOf(RagFixtures.config)

  /** rag's transports over its fakes, counting every open and close. */
  private final class Transports(dimension: Int) {
    val voyage = new FakeVoyage(dimension)
    val bedrock = new FakeBedrock(dimension)
    val voyageOpened = new AtomicInteger(0)
    val bedrockOpened = new AtomicInteger(0)
    val closed = new AtomicInteger(0)
    private val closer: AutoCloseable = () => { val _ = closed.incrementAndGet() }
    val transports: EmbeddingTransports = EmbeddingTransports(
      () => {
        bedrockOpened.incrementAndGet()
        Right((bedrock, closer))
      },
      () => {
        voyageOpened.incrementAndGet()
        Right((voyage, closer))
      }
    )

    /** As `AwsRuntime` opens it (`EmbeddingClients.fromConfig`), over these transports. */
    def open(config: ScholarChainConfig, env: Map[String, String])
        : Either[String, (QueryEmbedder, AutoCloseable)] = {
      val clock = new ManualClock(1793000000000L)
      QueryEmbedding.open(env)(
        EmbeddingClients.of(config, env, transports, clock, new ManualSleeper(clock), () => 0.5)
      )
    }
  }

  /** A composed process world under `scholarChain` (in-memory ports, as the main classes use). */
  private final class World(scholarChain: ScholarChainConfig) {
    val config = ServicesConfig(scholarChain, ServicesStorageFixtures.runtime)
    val ports = StoragePorts(
      new InMemoryObjectStore(
        Set(
          "raw-bucket",
          "curated-bucket",
          "graph-bucket",
          "rag-bucket",
          "reports-bucket",
          "logs-bucket"
        )
      ),
      new InMemoryDynamoStore,
      new InMemoryVectorStore(Set(scholarChain.s3Vectors.vectorBucket))
    )
    val storage = Composition
      .storage(
        config,
        ports,
        Clock.system,
        new Sleeper { def sleep(m: Long): Unit = () },
        () => 0.5
      )
      .fold(e => fail(e), identity)
    val common = new Common(
      config,
      ports,
      storage,
      ServiceFixtures.authenticator,
      Clock.system,
      _ => new CapturingLog,
      ServiceFixtures.ids
    )
    private val mq = new InMemoryMessageQueue(Clock.system)
    mq.createQueue(ServicesStorageFixtures.JobDlqUrl, 30, 1209600, 262144, None)
    mq.createQueue(
      ServicesStorageFixtures.JobQueueUrl,
      30,
      345600,
      262144,
      Some(ServicesStorageFixtures.JobDlqUrl -> 3)
    )
    val queue = new QueryJobQueue(
      mq,
      QueryJobQueueBounds.fromConfig(ServicesStorageFixtures.config).fold(e => fail(e), identity),
      storage.retrier,
      new CollectingRejectSink
    )

    val queueOpened = new AtomicInteger(0)
    val queueClosed = new AtomicInteger(0)
    val graphOpened = new AtomicInteger(0)
    val graphClosed = new AtomicInteger(0)
    val engineOpened = new AtomicInteger(0)
    val modelOpened = new AtomicInteger(0)
    val modelClosed = new AtomicInteger(0)

    def graph(): Either[String, (CypherExecutor, AutoCloseable)] = {
      graphOpened.incrementAndGet()
      Right((GraphFixture.graph(), () => { val _ = graphClosed.incrementAndGet() }))
    }

    private def model(): Either[String, (ModelClient, AutoCloseable)] = {
      modelOpened.incrementAndGet()
      Right((new EchoModel(), () => { val _ = modelClosed.incrementAndGet() }))
    }

    /** The openers `AwsRuntime` builds, with the engine composed by `Composition.openEngine`. */
    def openers(embedder: () => Either[String, (QueryEmbedder, AutoCloseable)])
        : Composition.Openers =
      Composition.Openers(
        jobQueue = () => {
          queueOpened.incrementAndGet()
          Right((queue, () => { val _ = queueClosed.incrementAndGet() }))
        },
        engine = () => {
          engineOpened.incrementAndGet()
          Composition.openEngine(
            common,
            () => graph(),
            embedder,
            () => model(),
            WorkflowClock.system
          )
        },
        graph = () => graph()
      )

    /** Openers whose engine is a ready fake (for the composition-only checks). */
    def readyOpeners(engine: AnswerEngine): Composition.Openers =
      openers(() => Left("unused")).copy(engine = () => {
        engineOpened.incrementAndGet()
        Right((engine, Vector.empty))
      })
  }

  private def assertNoKey(text: String): Unit =
    assert(!text.contains(Key), s"the key leaked: $text")

  // ---- voyage, key present -------------------------------------------------------------------

  test("voyage with the key present: the Voyage client is opened and query embedding uses it") {
    val t = new Transports(RagFixtures.voyageConfig.s3Vectors.dimension)
    val (embedder, closer) = t.open(RagFixtures.voyageConfig, keyEnv).fold(e => fail(e), identity)
    assertEquals(t.voyageOpened.get, 1)
    assertEquals(t.bedrockOpened.get, 0, "bedrock is not opened under voyage")
    assertEquals(embedder.modelVersion, voyageLabel)
    assert(voyageLabel.startsWith("voyage-4-lite/"), voyageLabel)

    val v = embedder.embedQuery("graph neural networks for coauthorship").fold(
      e => fail(e.toString),
      identity
    )
    assertEquals(v.size, RagFixtures.voyageConfig.s3Vectors.dimension)
    val sent = t.voyage.requests.asScala.toVector
    assertEquals(sent.size, 1)
    assert(sent.head.uri.toString.startsWith("https://api.voyage.test/v1"), sent.head.uri.toString)
    assertEquals(t.voyage.bodies.head("input_type").str, "query")
    assertEquals(
      sent.head.headers.collectFirst { case (k, v) if k.equalsIgnoreCase("authorization") => v },
      Some(s"Bearer $Key")
    )
    assertEquals(t.bedrock.calls.get, 0)
    closer.close()
    assertEquals(t.closed.get, 1)
  }

  test("voyage with the key present: the engine passes the Voyage client to rag's model guard") {
    val w = new World(RagFixtures.voyageConfig)
    val t = new Transports(RagFixtures.voyageConfig.s3Vectors.dimension)
    val got = Composition.openEngine(
      w.common,
      () => w.graph(),
      () => t.open(RagFixtures.voyageConfig, keyEnv),
      () => Right((new EchoModel(), () => ())),
      WorkflowClock.system
    )
    // The guard accepted the Voyage label against the voyage configuration; startup then stops at
    // the next step (this world's run ledger has no manifest of the served graph run).
    assertEquals(got.map(_ => ()), Left("the served graph run has no manifest in the run ledger"))
    assertEquals(t.voyageOpened.get, 1)
    assertEquals(t.closed.get, 1, "the embedder is closed when a later step fails")
    assertEquals(w.graphClosed.get, 1, "the graph executor is closed when a later step fails")
  }

  // ---- voyage, key missing -------------------------------------------------------------------

  test(
    "voyage with the key missing: query-api and the worker refuse to start; nothing stays open"
  ) {
    val w = new World(RagFixtures.voyageConfig)
    val t = new Transports(RagFixtures.voyageConfig.s3Vectors.dimension)
    val env = RagFixtures.voyageEnv // the deployment's variables, without the key
    val openers = w.openers(() => t.open(RagFixtures.voyageConfig, env))

    val api = Composition.service(ServiceKind.QueryApi, w.common, openers)
    val reason = api.left.getOrElse(fail("query-api started without the Voyage API key"))
    assert(reason.startsWith(s"query embedder: $KeyVar is not set"), reason)
    assertEquals(t.voyageOpened.get, 0, "no transport is opened without the key")
    assertEquals(w.modelOpened.get, 0, "nothing after the embedder is opened")
    assertEquals(w.queueClosed.get, w.queueOpened.get)
    assertEquals(w.graphClosed.get, w.graphOpened.get)

    val worker = Composition.openWorker(w.common, openers)
    assertEquals(worker.left.toOption, Some(reason))
    assertEquals(w.queueOpened.get, 2)
    assertEquals(w.queueClosed.get, 2)
    assertEquals(w.graphClosed.get, 2)

    val line = ujson.read(ServiceProcess.startupFailedLine("query-api", reason, env))
    assertEquals(line("event").str, "startup_failed")
    assertEquals(line("service").str, "query-api")
    assert(line("reason").str.contains(KeyVar), line.toString)
  }

  test("voyage with a blank key or a refused Voyage setting: refused; the reason holds no key") {
    val t = new Transports(RagFixtures.voyageConfig.s3Vectors.dimension)
    val blank = t.open(RagFixtures.voyageConfig, RagFixtures.voyageEnv + (KeyVar -> "  \n"))
    assert(blank.left.exists(_.startsWith(s"query embedder: $KeyVar is empty")), blank.toString)

    // The key is present, but rag refuses the client (a Voyage attempt bound above
    // storageRuntime.http.apiCallTimeoutMs, 9700 ms in the fixture): the reason never has the key.
    val slow = RagFixtures.configWith(
      RagFixtures.voyageEnv,
      text =>
        RagFixtures.toVoyage(text).replace("requestTimeoutSeconds: 5", "requestTimeoutSeconds: 10")
    )
    val env = RagFixtures.voyageEnv ++ keyEnv
    val refused = t.open(slow, env)
    val reason = refused.left.getOrElse(fail("a refused Voyage setting opened a client"))
    assert(reason.startsWith("query embedder: models.voyage.requestTimeoutSeconds"), reason)
    assertNoKey(reason)
    assertNoKey(ServiceProcess.startupFailedLine("query-worker", reason, env))
    assertEquals(t.voyageOpened.get, 0)
  }

  // ---- bedrock -------------------------------------------------------------------------------

  test("bedrock behaves as before: the Titan client, no Voyage transport, no key needed") {
    val t = new Transports(RagFixtures.config.s3Vectors.dimension)
    val (embedder, _) = t.open(RagFixtures.config, RagFixtures.env).fold(e => fail(e), identity)
    assertEquals(embedder.modelVersion, bedrockLabel)
    assertEquals(bedrockLabel, RagFixtures.modelVersion.label)
    assertEquals(t.bedrockOpened.get, 1)
    assertEquals(t.voyageOpened.get, 0)
    val v = embedder.embedQuery("surface code decoding").fold(e => fail(e.toString), identity)
    assertEquals(v.size, RagFixtures.config.s3Vectors.dimension)
    assertEquals(t.bedrock.calls.get, 1)
    assertEquals(t.bedrock.lastModelId, RagFixtures.ModelId)

    // A key in the environment changes nothing under bedrock.
    val t2 = new Transports(RagFixtures.config.s3Vectors.dimension)
    val withKey = t2.open(RagFixtures.config, RagFixtures.env ++ keyEnv)
    assertEquals(withKey.map(_._1.modelVersion), Right(bedrockLabel))
    assertEquals(t2.voyageOpened.get, 0)

    // query-api composes over it exactly as before: the guard accepts the Titan label.
    val w = new World(RagFixtures.config)
    val api = Composition.service(
      ServiceKind.QueryApi,
      w.common,
      w.openers(() => new Transports(256).open(RagFixtures.config, RagFixtures.env))
    )
    assertEquals(api.map(_ => ()), Left("the served graph run has no manifest in the run ledger"))
    assertEquals(w.modelClosed.get, 1)
    assertEquals(w.queueClosed.get, 1)
  }

  test("the engine hands the client itself to the model guard: a provider mismatch stops startup") {
    val bedrockWorld = new World(RagFixtures.config)
    val voyageEmbedder = QueryEmbedder.of(voyageLabel)(_ => fail("never called"))
    val e1 = Composition.engine(
      bedrockWorld.common,
      GraphFixture.graph(),
      voyageEmbedder,
      new EchoModel(),
      WorkflowClock.system
    )
    assert(e1.left.exists(_.contains(s"the query embedder is $voyageLabel")), e1.toString)

    val voyageWorld = new World(RagFixtures.voyageConfig)
    val e2 = Composition.engine(
      voyageWorld.common,
      GraphFixture.graph(),
      QueryEmbedder.of(bedrockLabel)(_ => fail("never called")),
      new EchoModel(),
      WorkflowClock.system
    )
    assert(e2.left.exists(_.contains(s"the configuration names $voyageLabel")), e2.toString)
  }

  // ---- the other services --------------------------------------------------------------------

  test("jobs, evidence, explain and graph start under voyage without the key; only query opens") {
    val w = new World(RagFixtures.voyageConfig)
    val t = new Transports(RagFixtures.voyageConfig.s3Vectors.dimension)
    val openers = w.openers(() => t.open(RagFixtures.voyageConfig, RagFixtures.voyageEnv))
    val others =
      Vector(
        ServiceKind.JobsApi,
        ServiceKind.EvidenceApi,
        ServiceKind.ExplainApi,
        ServiceKind.GraphApi
      )
    others.foreach { kind =>
      val got = Composition.service(kind, w.common, openers)
      assertEquals(got.map(_._1.kind), Right(kind), s"$kind must start without $KeyVar")
    }
    assertEquals(w.engineOpened.get, 0, "no other service opens the engine")
    assertEquals(t.voyageOpened.get + t.bedrockOpened.get, 0, "no other service opens an embedder")
    assertEquals(w.queueOpened.get, 0, "no other service opens the job queue")
    assertEquals(w.graphOpened.get, 1, "graph-api opens only the graph executor")

    // query-api over a ready engine opens the job queue and the engine, and nothing is closed.
    val q = Composition.service(ServiceKind.QueryApi, w.common, w.readyOpeners(new FakeEngine()))
    assertEquals(q.map(_._1.kind), Right(ServiceKind.QueryApi))
    assertEquals(q.map(_._2.size), Right(1))
    assertEquals(w.engineOpened.get, 1)
    assertEquals(w.queueClosed.get, 0)
  }

  // ---- redaction -----------------------------------------------------------------------------

  test("redaction: the key's value never reaches a startup reason or the startup log line") {
    val echoed = QueryEmbedding.open(keyEnv)(Left(s"401 Unauthorized: Bearer $Key rejected"))
    assertEquals(
      echoed.left.toOption,
      Some("query embedder: 401 Unauthorized: Bearer <redacted> rejected")
    )

    val thrown = QueryEmbedding.open(keyEnv)(throw new IllegalStateException(s"boom $Key"))
    val reason = thrown.left.getOrElse(fail("a throwing opener opened"))
    assertNoKey(reason)
    assert(reason.contains("java.lang.IllegalStateException"), reason)

    // The key as injected with surrounding whitespace is redacted in its stripped form too.
    val padded = Map(KeyVar -> s"  $Key\n")
    assertEquals(QueryEmbedding.redact(s"x $Key y", padded), "x <redacted> y")
    assertEquals(QueryEmbedding.redact(s"x $Key y", Map.empty), s"x $Key y")
    assertEquals(QueryEmbedding.redact("x   y", Map(KeyVar -> "   ")), "x   y")

    val line = ServiceProcess.startupFailedLine("query-api", s"reason with $Key", keyEnv)
    assertNoKey(line)
    assertEquals(ujson.read(line)("reason").str, "reason with <redacted>")
  }

  test(
    "redaction: a Voyage 401 that echoes the request headers gives a query failure without key"
  ) {
    val t = new Transports(RagFixtures.voyageConfig.s3Vectors.dimension)
    t.voyage.always = Some(401)
    t.voyage.echoHeadersInBody = true
    val (embedder, _) = t.open(RagFixtures.voyageConfig, keyEnv).fold(e => fail(e), identity)
    val failure = embedder.embedQuery("who coauthored with Esther Nakamura?")
    assert(failure.isLeft, failure.toString)
    assertNoKey(failure.toString)
    assert(
      new String(t.voyage.requests.peek().body, StandardCharsets.UTF_8).contains("Esther"),
      "the fake saw the query"
    )
  }
}
