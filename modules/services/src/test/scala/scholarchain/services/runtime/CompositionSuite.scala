package scholarchain.services.runtime

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean

import scholarchain.core.config.ServicesConfig
import scholarchain.services.{GraphFixture, ServiceFixtures}
import scholarchain.services.ServiceFixtures.{AllKey, CapturingLog, FakeEngine, json}
import scholarchain.services.auth.ApiKeys
import scholarchain.services.http.{ApiRequest, ServerLimits}
import scholarchain.services.ops.WarmUpPolicy
import scholarchain.services.worker.WorkerSettings
import scholarchain.storage.{ServicesStorageFixtures, StorageFixtures, StoragePorts}
import scholarchain.storage.common.{Clock, CollectingRejectSink, Sleeper}
import scholarchain.storage.dynamodb.InMemoryDynamoStore
import scholarchain.storage.queue.{InMemoryMessageQueue, QueryJobQueue}
import scholarchain.storage.s3.InMemoryObjectStore
import scholarchain.storage.vectors.InMemoryVectorStore

/**
 * The six processes composed from `ServicesConfig` over in-memory ports (no AWS call): every
 * listener, dependency, readiness, worker, and authentication bound comes from configuration. The
 * fixture configuration is storage's `servicesRuntime` test section (ports 8081..8085, 16 workers,
 * queue 100, body 65536, drain 60 s, request limit 120 s, query time limits 16/20/45 s, readiness
 * cache 5 s).
 */
class CompositionSuite extends munit.FunSuite {
  private val cfg = ServicesStorageFixtures.config
  private val keyDoc =
    s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"demo-client","sha256":"${ApiKeys
        .digestHex(AllKey)}","scopes":["query:write","jobs:read","evidence:read","graph:read","explain:read","metrics:read"]}]}"""

  /** Delegates to an in-memory store and counts reads (readiness probes are reads). */
  private final class CountingDynamo extends scholarchain.storage.dynamodb.DynamoStore {
    import scholarchain.storage.dynamodb.*
    private val inner = new InMemoryDynamoStore
    val reads = new java.util.concurrent.atomic.AtomicInteger(0)
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) = inner.putItem(t, item, c)
    def getItem(t: LogicalTable, key: Item.Item) = {
      reads.incrementAndGet()
      inner.getItem(t, key)
    }
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item.Item]
    ) = {
      reads.incrementAndGet()
      inner.query(t, index, c, limit, start)
    }
  }

  private final class World(redrive: Boolean = true) {
    val dynamo = new CountingDynamo
    val ports = StoragePorts(
      new InMemoryObjectStore(StorageFixtures.buckets),
      dynamo,
      new InMemoryVectorStore(Set(StorageFixtures.vectorBucket))
    )
    val storage = Composition
      .storage(cfg, ports, Clock.system, new Sleeper { def sleep(m: Long): Unit = () }, () => 0.5)
      .fold(e => fail(e), identity)
    val auth =
      Composition.authenticator(cfg, Map(cfg.servicesRuntime.auth.apiKeysEnvVar -> keyDoc).get)
        .fold(e => fail(e), identity)
    val logs = scala.collection.mutable.Map.empty[String, CapturingLog]
    val common = new Common(
      cfg,
      ports,
      storage,
      auth,
      Clock.system,
      name => logs.synchronized(logs.getOrElseUpdate(name, new CapturingLog)),
      ServiceFixtures.ids
    )
    val mq = new InMemoryMessageQueue(Clock.system)
    mq.createQueue(ServicesStorageFixtures.JobDlqUrl, 30, 1209600, 262144, None)
    mq.createQueue(
      ServicesStorageFixtures.JobQueueUrl,
      30,
      345600,
      262144,
      Option.when(redrive)(ServicesStorageFixtures.JobDlqUrl -> 3)
    )
    val queue: QueryJobQueue = QueryJobQueue
      .fromConfig(mq, cfg, storage.retrier, new CollectingRejectSink)
      .fold(e => fail(e), identity)
    val engine = new FakeEngine()

    def all: Vector[Assembled] = Vector(
      Composition.queryApi(common, engine, queue),
      Composition.jobsApi(common),
      Composition.evidenceApi(common),
      Composition.graphApi(common, GraphFixture.graph()),
      Composition.explainApi(common)
    ).map(warmed)

    /** As the runner does before it listens: warm-up, which opens the readiness gate. */
    def warmed(a: Assembled): Assembled = {
      val _ = a.warmUp(WarmUpPolicy(5000L), new CapturingLog)
      a
    }
  }

  private def call(a: Assembled, method: String, target: String, body: String = "") =
    a.pipeline.handle(ApiRequest(
      method,
      target,
      Map("authorization" -> s"Bearer $AllKey") ++
        (if (method == "POST") Map("content-type" -> "application/json") else Map.empty),
      body
    ))

  test("five independently deployable APIs, each with listener bounds from its own configuration") {
    val w = new World
    val assembled = w.all
    assertEquals(
      assembled.map(a => a.kind -> a.limits),
      Vector(
        ServiceKind.QueryApi -> ServerLimits("0.0.0.0", 8081, 16, 100, 65536, 60),
        ServiceKind.JobsApi -> ServerLimits("0.0.0.0", 8082, 16, 100, 65536, 60),
        ServiceKind.EvidenceApi -> ServerLimits("0.0.0.0", 8083, 16, 100, 65536, 60),
        ServiceKind.GraphApi -> ServerLimits("0.0.0.0", 8084, 16, 100, 65536, 60),
        ServiceKind.ExplainApi -> ServerLimits("0.0.0.0", 8085, 16, 100, 65536, 60)
      )
    )
    val ops = Vector("GET /healthz", "GET /readyz", "GET /metrics")
    assertEquals(
      assembled.map(_.pipeline.table),
      Vector(
        Vector("POST /v1/query") ++ ops,
        Vector("GET /v1/jobs/{jobId}", "GET /v1/jobs/{jobId}/result") ++ ops,
        Vector("GET /v1/evidence/{evidenceId}") ++ ops,
        Vector("GET /v1/graph/nodes/{nodeId}", "GET /v1/graph/nodes/{nodeId}/neighbors") ++ ops,
        Vector("GET /v1/explain/{queryId}") ++ ops
      )
    )
    assembled.foreach { a =>
      val ready = call(a, "GET", "/readyz")
      assertEquals(ready.status, 200, s"${a.kind}: ${ready.body}")
      assertEquals(json(ready)("service").str, a.kind.id)
      assertEquals(call(a, "GET", "/healthz").status, 200)
      a.close()
    }
    assertEquals(
      w.all.map(a =>
        ujson.read(call(a, "GET", "/readyz").body)("checks").arr.map(_("name").str).toVector
      ),
      Vector(
        Vector("query-audit-store", "job-ledger", "idempotency-store", "job-queue"),
        Vector("job-ledger", "query-audit-store"),
        Vector("evidence-store"),
        Vector("graph-store"),
        Vector("query-audit-store")
      )
    )
  }

  test("the composed query-api queues ASYNC queries on the configured queue and ledger") {
    val w = new World
    val q = Composition.queryApi(w.common, w.engine, w.queue)
    val r = call(q, "POST", "/v1/query", """{"question":"q","mode":"ASYNC"}""")
    assertEquals(r.status, 202, r.body)
    val jobId = json(r)("jobId").str
    assert(scholarchain.core.ids.JobId.isValid(jobId) && jobId.matches("job-[0-9a-f-]{36}"))
    assertEquals(w.mq.contents(ServicesStorageFixtures.JobQueueUrl).size, 1)
    val jobs = Composition.jobsApi(w.common)
    assertEquals(json(call(jobs, "GET", s"/v1/jobs/$jobId"))("state").str, "QUEUED")
  }

  test("the composed query-api logs a workflow abstention to the query-api service log") {
    val w = new World
    w.engine.abstention = Some(scholarchain.rag.workflow.Abstention.withoutModel(
      scholarchain.rag.workflow.AbstentionReason.NoEvidence,
      "evidence-builder"
    ))
    val q = Composition.queryApi(w.common, w.engine, w.queue)
    val r = call(q, "POST", "/v1/query", """{"question":"Who coauthored with Zebulon?"}""")
    assertEquals(r.status, 200, r.body)
    val queryId = json(r)("queryId").str
    val lines = w.logs.synchronized(w.logs.get("query-api")).map(_.all).getOrElse(Vector.empty)
    val abstained = lines.map(ujson.read(_)).filter(_("event").str == "query_abstained")
    assertEquals(
      abstained.map(l => (l("queryId").str, l("abstentionReason").str)),
      Vector(queryId -> "NO_EVIDENCE")
    )
    assert(!lines.exists(_.contains("Zebulon")), lines.mkString("\n"))
  }

  test("readiness fails while liveness passes when a required port is unavailable") {
    val w = new World(redrive = false)
    val q = w.warmed(Composition.queryApi(w.common, w.engine, w.queue))
    val ready = call(q, "GET", "/readyz")
    assertEquals(ready.status, 503)
    assertEquals(
      json(ready)("checks").arr.map(c => c("name").str -> c("status").str).toVector,
      Vector(
        "query-audit-store" -> "UP",
        "job-ledger" -> "UP",
        "idempotency-store" -> "UP",
        "job-queue" -> "DOWN"
      )
    )
    assertEquals(call(q, "GET", "/healthz").status, 200)
    assert(!ready.body.contains("sqs") && !ready.body.contains("123456789012"))
  }

  test(
    "readiness is cached for the configured readinessCacheMs: repeated /readyz calls make one round of dependency reads"
  ) {
    assertEquals(cfg.servicesRuntime.explain.readinessCacheMs, 5000)
    val w = new World
    val explain = w.warmed(Composition.explainApi(w.common))
    val before = w.dynamo.reads.get()
    (1 to 20).foreach(_ => assertEquals(call(explain, "GET", "/readyz").status, 200))
    // One probe round: the query-audit read of the probe query ID (before: 20 rounds).
    assertEquals(w.dynamo.reads.get() - before, 1)
    explain.health.startDraining()
    assertEquals(json(call(explain, "GET", "/readyz"))("status").str, "DRAINING")
    assertEquals(w.dynamo.reads.get() - before, 1, "draining answers without probing")
  }

  test("API keys come only from the configured environment variable and are never echoed") {
    val name = cfg.servicesRuntime.auth.apiKeysEnvVar
    assertEquals(name, "SCHOLARCHAIN_API_KEYS_DOCUMENT")
    val missing = Composition.authenticator(cfg, Map.empty[String, String].get)
    assertEquals(missing, Left(s"the API key document variable $name is not set"))
    val bad = Composition.authenticator(cfg, Map(name -> "not a document SECRETVALUE").get)
    assert(bad.isLeft && !bad.left.toOption.get.contains("SECRETVALUE"), bad.toString)
    val other = Composition.authenticator(cfg, Map("API_KEYS" -> keyDoc).get)
    assert(other.isLeft, "a differently named variable is ignored")
    val ok = Composition.authenticator(cfg, Map(name -> keyDoc).get).toOption.get
    assertEquals(ok.authenticate(Some(s"Bearer $AllKey")).map(_.id), Right("demo-client"))
  }

  test(
    "the worker refuses to start when a last delivery's workflow budget breaks core's rules, instead of failing jobs"
  ) {
    val q = cfg.servicesRuntime.query
    def withQuery(timeoutMs: Int, maxTimeoutMs: Int, receives: Int) =
      cfg.copy(servicesRuntime =
        cfg.servicesRuntime.copy(query =
          q.copy(
            instance = q.instance.copy(timeoutMs = timeoutMs),
            maxTimeoutMs = maxTimeoutMs,
            jobMaxReceiveCount = receives
          )
        )
      )
    def withDeadline(c: ServicesConfig, ms: Int) =
      c.copy(scholarChain =
        c.scholarChain.copy(operations =
          c.scholarChain.operations.copy(synchronousDeadlineMs = ms)
        )
      )
    // The reviewer's input: before, every async job ended FAILED TIMEOUT without running.
    val reviewer = withQuery(25000, 45000, 1)
    val w = new World
    val c = w.common
    val refused = Composition.worker(
      new Common(reviewer, c.ports, c.storage, c.authenticator, c.clock, c.log, c.ids),
      w.engine,
      w.queue
    )
    assert(refused.isLeft, "the worker is not built")
    val err = refused.left.toOption.get
    assert(err.startsWith("servicesRuntime.query: "), err)
    assert(err.contains("2 * query.timeoutMs < query.maxTimeoutMs"), err)
    assert(err.contains("would get -5000 ms"), err)
    // The cross rule: 45000 - 2 * 15000 = 15000 is not above the 15000 ms workflow deadline.
    val atDeadline = Composition.workerSettings(withQuery(15000, 45000, 1))
    assert(
      atDeadline.left.exists(_.contains("must be > workflowDeadlineMs")),
      atDeadline.toString
    )
    assert(Composition.workerSettings(withQuery(14999, 45000, 1)).isRight)
    assert(Composition.workerSettings(withDeadline(cfg, 40000)).isLeft, "deadline above budget")
    assert(Composition.workerSettings(withDeadline(cfg, 39999)).isRight)
  }

  test("the worker is composed from servicesRuntime.query; an impossible reserve is refused") {
    assertEquals(cfg.scholarChain.operations.synchronousDeadlineMs, 15000)
    assertEquals(
      Composition.workerSettings(cfg),
      Right(WorkerSettings(45000L, 2500L, 2, 5, 4, 3, 15000L))
    )
    val w = new World
    assert(Composition.worker(w.common, w.engine, w.queue).isRight)
    val q = cfg.servicesRuntime.query
    val broken = cfg.copy(servicesRuntime =
      cfg.servicesRuntime.copy(query =
        q.copy(instance = q.instance.copy(timeoutMs = q.maxTimeoutMs))
      )
    )
    val err = Composition.workerSettings(broken)
    assert(err.left.exists(_.startsWith("servicesRuntime.query")), err.toString)
  }

  test("the JDK HTTP server's request and response time limits come from http.maxRequestSeconds") {
    assertEquals(
      ServiceProcess.httpTimeLimits(cfg.servicesRuntime.http),
      Map("sun.net.httpserver.maxReqTime" -> "120", "sun.net.httpserver.maxRspTime" -> "120")
    )
  }

  test("the served graph binding comes from the run ledger; a missing manifest stops startup") {
    val w = new World
    assertEquals(
      Composition.binding(cfg, w.storage),
      Left("the served graph run has no manifest in the run ledger")
    )
    // The storage fixture names an embedding model rag does not support ('embed-test'), so the
    // engine stops even earlier, at rag's model guard (QueryEmbeddingSuite covers the manifest
    // step under supported models).
    val engine = Composition.engine(
      w.common,
      GraphFixture.graph(),
      scholarchain.rag.embedding.QueryEmbedder.of("embed-test")(_ =>
        Left(scholarchain.storage.embedding.EmbedFailure.Permanent("unused"))
      ),
      new scholarchain.rag.workflow.EchoModel(),
      scholarchain.rag.workflow.WorkflowClock.system
    )
    assert(engine.left.exists(_.startsWith("embedding model")), engine.toString)
  }

  test("graceful drain on shutdown: readiness fails, in-flight requests finish, resources close") {
    val w = new World
    val q = Composition.queryApi(w.common, w.engine, w.queue)
    val closed = new AtomicBoolean(false)
    val assembled = new Assembled(
      q.kind,
      q.pipeline,
      q.health,
      q.limits.copy(host = "127.0.0.1", port = 0, drainSeconds = 20),
      q.warmUpSteps,
      Vector(() => closed.set(true))
    )
    val runner = new ServiceRunner(assembled, WarmUpPolicy(5000L), new CapturingLog)
    val port = runner.start()
    // The request is held in its workflow until the drain has begun (before: an 800 ms sleep raced
    // against a 5 s drain).
    val entered = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    w.engine.onStage = st =>
      if (st == "audit") {
        entered.countDown()
        val _ = release.await(20, TimeUnit.SECONDS)
      }
    val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    val inflight = client.sendAsync(
      HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/v1/query"))
        .timeout(Duration.ofSeconds(20))
        .header("authorization", s"Bearer $AllKey")
        .header("content-type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString("""{"question":"q"}"""))
        .build(),
      HttpResponse.BodyHandlers.ofString()
    )
    try {
      assert(entered.await(20, TimeUnit.SECONDS), "the request is in flight")
      val stopper = new Thread(() => runner.shutdown())
      stopper.setDaemon(true)
      stopper.start()
      val until = System.nanoTime() + 20000000000L
      while (q.health.readiness.status != "DRAINING" && System.nanoTime() < until) Thread.`yield`()
      assertEquals(q.health.readiness.status, "DRAINING", "readiness fails as the drain begins")
      assert(!inflight.isDone, "the request is still in flight while the service drains")
      release.countDown()
      stopper.join(20000L)
      assert(!stopper.isAlive, "the drain ended once the in-flight request finished")
      assertEquals(
        inflight.get(20, TimeUnit.SECONDS).statusCode(),
        200,
        "the in-flight request finished during the drain"
      )
    } finally release.countDown()
    assertEquals(q.health.readiness.status, "DRAINING")
    assert(closed.get(), "resources closed after the drain")
    runner.shutdown()
  }
}
