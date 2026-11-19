package scholarchain.services.runtime

import java.net.{ConnectException, InetSocketAddress, Socket, URI}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}

import scholarchain.services.{GraphFixture, ServiceFixtures}
import scholarchain.services.ServiceFixtures.{AllKey, CapturingLog, FakeEngine, json}
import scholarchain.services.auth.ApiKeys
import scholarchain.services.http.ApiRequest
import scholarchain.services.ops.{WarmUpPolicy, WarmUpStep}
import scholarchain.storage.{ServicesStorageFixtures, StorageFixtures, StoragePorts}
import scholarchain.storage.common.{Clock, CollectingRejectSink, Sleeper, StorageError}
import scholarchain.storage.dynamodb.InMemoryDynamoStore
import scholarchain.storage.neptune.{CypherExecutor, CypherRequest}
import scholarchain.storage.queue.{InMemoryMessageQueue, QueryJobQueue}
import scholarchain.storage.s3.InMemoryObjectStore
import scholarchain.storage.vectors.InMemoryVectorStore

/**
 * Phase 14 repair 30, defect A: a new task's first request paid its dependencies' cold-start costs
 * inside the dependency time limit (HTTP 504 TIMEOUT at about 2.8 s on jobs-api and explain-api in
 * deploy 2's smoke test). Every composed service now warms the stores its request path reads, with
 * reads only, before it listens and before readiness can report READY; a warm-up is bounded, and
 * its failure is logged and never stops the service. All over in-memory ports (no AWS call).
 */
class WarmUpStartupSuite extends munit.FunSuite {
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(60, "s")

  private val cfg = ServicesStorageFixtures.config
  private val keyDoc =
    s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"demo-client","sha256":"${ApiKeys
        .digestHex(AllKey)}","scopes":["query:write","jobs:read","evidence:read","graph:read","explain:read","metrics:read"]}]}"""

  /** Delegates to an in-memory store and counts reads and writes. */
  private final class CountingDynamo extends scholarchain.storage.dynamodb.DynamoStore {
    import scholarchain.storage.dynamodb.*
    private val inner = new InMemoryDynamoStore
    val reads = new AtomicInteger(0)
    val writes = new AtomicInteger(0)
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) = {
      writes.incrementAndGet()
      inner.putItem(t, item, c)
    }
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

  /** A graph endpoint that never answers (Neptune off: nothing listens at the reader endpoint). */
  private final class UnreachableGraph extends CypherExecutor {
    val release = new CountDownLatch(1)
    val calls = new AtomicInteger(0)
    def run(request: CypherRequest): Either[StorageError, Vector[ujson.Obj]] = {
      calls.incrementAndGet()
      val _ = release.await(30, TimeUnit.SECONDS)
      Left(StorageError.Timeout("unreachable"))
    }
  }

  private final class World {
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
    val log = new CapturingLog
    val common =
      new Common(cfg, ports, storage, auth, Clock.system, _ => log, ServiceFixtures.ids)
    val mq = new InMemoryMessageQueue(Clock.system)
    mq.createQueue(ServicesStorageFixtures.JobDlqUrl, 30, 1209600, 262144, None)
    mq.createQueue(
      ServicesStorageFixtures.JobQueueUrl,
      30,
      345600,
      262144,
      Some(ServicesStorageFixtures.JobDlqUrl -> 3)
    )
    val queue: QueryJobQueue = QueryJobQueue
      .fromConfig(mq, cfg, storage.retrier, new CollectingRejectSink)
      .fold(e => fail(e), identity)
    val engine = new FakeEngine()
  }

  private def readyz(a: Assembled) =
    a.pipeline.handle(ApiRequest("GET", "/readyz", Map.empty, ""))

  private def freePort(): Int = {
    val s = new java.net.ServerSocket(0)
    try s.getLocalPort
    finally s.close()
  }

  private def listening(port: Int): Boolean = {
    val s = new Socket()
    try { s.connect(new InetSocketAddress("127.0.0.1", port), 500); true }
    catch { case _: ConnectException => false }
    finally s.close()
  }

  private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
  private def get(port: Int, path: String): HttpResponse[String] =
    client.send(
      HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path"))
        .timeout(Duration.ofSeconds(20)).GET().build(),
      HttpResponse.BodyHandlers.ofString()
    )

  /** The service on a local port, with the given warm-up steps and resources to close. */
  private def local(
      a: Assembled,
      port: Int,
      steps: Vector[WarmUpStep],
      closers: Vector[() => Unit] = Vector.empty
  ) =
    new Assembled(
      a.kind,
      a.pipeline,
      a.health,
      a.limits.copy(host = "127.0.0.1", port = port, drainSeconds = 1),
      steps,
      closers
    )

  test(
    "every composed service warms its request-path stores with reads only, and is not READY before"
  ) {
    val expected = Vector(
      ServiceKind.QueryApi ->
        Vector(
          "query-audit-store",
          "query-session-store",
          "job-ledger",
          "idempotency-store",
          "job-queue"
        ),
      ServiceKind.JobsApi -> Vector("job-ledger", "query-audit-store", "query-session-store"),
      ServiceKind.EvidenceApi -> Vector("evidence-store", "query-audit-store"),
      ServiceKind.GraphApi -> Vector("graph-store"),
      ServiceKind.ExplainApi -> Vector("query-audit-store", "query-session-store", "evidence-store")
    )
    val w = new World
    val all = Vector(
      Composition.queryApi(w.common, w.engine, w.queue),
      Composition.jobsApi(w.common),
      Composition.evidenceApi(w.common),
      Composition.graphApi(w.common, GraphFixture.graph()),
      Composition.explainApi(w.common)
    )
    assertEquals(all.map(a => a.kind -> a.warmUpSteps.map(_.name)), expected)
    all.foreach { a =>
      val before = w.dynamo.reads.get()
      val r = readyz(a)
      assertEquals(r.status, 503, s"${a.kind}: not ready before warm-up")
      assertEquals(json(r)("status").str, "NOT_READY")
      assertEquals(
        json(r)("checks").arr.map(c => c("name").str -> c("status").str).toVector,
        Vector("warm-up" -> "DOWN")
      )
      assertEquals(w.dynamo.reads.get(), before, s"${a.kind}: readiness probed nothing")
      val report = a.warmUp(WarmUpPolicy(5000L), w.log)
      assert(report.succeeded, s"${a.kind}: $report")
      val dynamoSteps = a.warmUpSteps.count(s => s.name != "job-queue" && s.name != "graph-store")
      assertEquals(w.dynamo.reads.get() - before, dynamoSteps, s"${a.kind}: one read per store")
      assertEquals(readyz(a).status, 200, s"${a.kind}: READY once warmed up")
      a.close()
    }
    assertEquals(w.dynamo.writes.get(), 0, "warm-up and readiness never write")
    assertEquals(w.mq.contents(ServicesStorageFixtures.JobQueueUrl), Vector.empty)
    val completed = w.log.all.map(ujson.read(_)).filter(_("event").str == "warmup_completed")
    assertEquals(completed.map(_("service").str), expected.map(_._1.id))
    assertEquals(
      Composition.workerWarmUp(w.common).map(_.name),
      Vector("job-ledger", "query-audit-store", "query-session-store")
    )
  }

  test("the runner does not listen, and readiness is NOT_READY, until warm-up has finished") {
    val w = new World
    val explain = Composition.explainApi(w.common)
    val entered = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val gate = WarmUpStep(
      "slow-first-call",
      () => {
        entered.countDown()
        val _ = release.await(30, TimeUnit.SECONDS)
        Right(())
      }
    )
    val port = freePort()
    val runner = new ServiceRunner(
      local(explain, port, explain.warmUpSteps :+ gate),
      WarmUpPolicy(20000L),
      w.log
    )
    val bound = new AtomicReference[Option[Int]](None)
    val starter = new Thread(() => bound.set(Some(runner.start())))
    starter.setDaemon(true)
    starter.start()
    try {
      assert(entered.await(20, TimeUnit.SECONDS), "warm-up is running")
      assert(!listening(port), "nothing listens during warm-up, so /healthz cannot pass")
      assertEquals(explain.health.readiness.status, "NOT_READY")
      assertEquals(readyz(explain).status, 503)
      release.countDown()
      starter.join(20000L)
      assertEquals(bound.get(), Some(port))
      assertEquals(get(port, "/healthz").statusCode(), 200)
      val ready = get(port, "/readyz")
      assertEquals(ready.statusCode(), 200, ready.body)
      assertEquals(
        ujson.read(ready.body)("checks").arr.map(_("name").str).toVector,
        Vector("query-audit-store")
      )
    } finally {
      release.countDown()
      runner.shutdown()
    }
  }

  test("a warm-up that fails or exceeds its budget is logged and never stops the service") {
    val w = new World
    val jobs = Composition.jobsApi(w.common)
    val never = new CountDownLatch(1)
    val steps = jobs.warmUpSteps ++ Vector(
      WarmUpStep("hung", () => { never.await(); Right(()) }),
      WarmUpStep("boom", () => throw new IllegalStateException("SECRETVALUE"))
    )
    val runner = new ServiceRunner(local(jobs, 0, steps), WarmUpPolicy(300L), w.log)
    try {
      val t0 = System.nanoTime()
      val port = runner.start()
      val ms = (System.nanoTime() - t0) / 1000000L
      assert(ms < 3000L, s"start is bounded by the warm-up budget: $ms ms")
      assertEquals(get(port, "/healthz").statusCode(), 200)
      // Readiness is decided by the probes again: the in-memory stores answer, so READY.
      assertEquals(get(port, "/readyz").statusCode(), 200)
      val failed = w.log.all.filter(_.contains("warmup_failed"))
      assertEquals(failed.size, 1, w.log.all.mkString("\n"))
      val line = ujson.read(failed.head)
      assertEquals(line("service").str, "jobs-api")
      assertEquals(line("reason").str, "WARMUP_TIMEOUT")
      assertEquals(
        line("steps").arr.map(s => s("name").str -> s("status").str).toVector,
        Vector(
          "job-ledger" -> "OK",
          "query-audit-store" -> "OK",
          "query-session-store" -> "OK",
          "hung" -> "TIMED_OUT",
          "boom" -> "FAILED"
        )
      )
      assert(!failed.head.contains("SECRETVALUE"))
    } finally {
      never.countDown()
      runner.shutdown()
    }
  }

  test(
    "graph-api without Neptune: warm-up is bounded, the service still starts, readiness is NOT_READY as before"
  ) {
    val w = new World
    val graph = new UnreachableGraph
    val g = Composition.graphApi(w.common, graph)
    val runner = new ServiceRunner(local(g, 0, g.warmUpSteps), WarmUpPolicy(300L), w.log)
    try {
      val t0 = System.nanoTime()
      val port = runner.start()
      assert((System.nanoTime() - t0) / 1000000L < 3000L, "bounded by the warm-up budget")
      assert(graph.calls.get() >= 1, "the graph store was called during warm-up")
      assertEquals(get(port, "/healthz").statusCode(), 200, "liveness passes: no crash loop")
      val ready = get(port, "/readyz")
      assertEquals(ready.statusCode(), 503)
      assertEquals(
        ujson.read(ready.body)("checks").arr.map(c => c("name").str -> c("status").str).toVector,
        Vector("graph-store" -> "DOWN")
      )
      assert(w.log.all.exists(l => l.contains("warmup_failed") && l.contains("graph-api")))
    } finally {
      graph.release.countDown()
      runner.shutdown()
    }
  }

  test("a shutdown during warm-up closes the resources, and the runner never binds") {
    val w = new World
    val evidence = Composition.evidenceApi(w.common)
    val entered = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val closed = new AtomicBoolean(false)
    val port = freePort()
    val runner = new ServiceRunner(
      local(
        evidence,
        port,
        Vector(WarmUpStep(
          "slow",
          () => { entered.countDown(); val _ = release.await(30, TimeUnit.SECONDS); Right(()) }
        )),
        Vector(() => closed.set(true))
      ),
      WarmUpPolicy(20000L),
      w.log
    )
    val outcome = new AtomicReference[String]("")
    val starter = new Thread(() =>
      outcome.set(
        try s"bound ${runner.start()}"
        catch { case _: IllegalStateException => "refused" }
      )
    )
    starter.setDaemon(true)
    starter.start()
    assert(entered.await(20, TimeUnit.SECONDS))
    runner.shutdown()
    assert(closed.get(), "resources closed at once")
    assertEquals(evidence.health.readiness.status, "DRAINING")
    release.countDown()
    starter.join(20000L)
    assertEquals(outcome.get(), "refused")
    assert(!listening(port))
  }

  test("the query worker warms up before it polls, and a failed warm-up does not stop it") {
    val w = new World
    val worker = Composition.worker(w.common, w.engine, w.queue).fold(e => fail(e), identity)
    val warmed = new CountDownLatch(1)
    val steps = Composition.workerWarmUp(w.common) ++ Vector(
      WarmUpStep("boom", () => { warmed.countDown(); throw new RuntimeException("x") })
    )
    val runner = new WorkerRunner(worker, 2, () => (), steps)
    val thread = new Thread(() => runner.run(WarmUpPolicy(2000L), w.log))
    thread.setDaemon(true)
    thread.start()
    try {
      assert(warmed.await(20, TimeUnit.SECONDS), "warm-up ran")
      // The worker went on to poll after the failed warm-up.
      Thread.sleep(200L)
      assert(thread.isAlive, "the worker is still running")
      val line = w.log.all.map(ujson.read(_)).find(_("event").str == "warmup_failed")
      assertEquals(line.map(_("service").str), Some("query-worker"))
    } finally runner.shutdown()
    thread.join(10000L)
    assert(!thread.isAlive, "shutdown stops it")
  }
}
