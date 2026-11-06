package scholarchain.services.ops

import java.util.concurrent.{Callable, CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger

import scholarchain.services.ServiceFixtures.*

class HealthSuite extends munit.FunSuite {

  private def jobs(checks: Vector[ReadinessCheck]) =
    service(jobsBackend(), new Metrics("jobs-api"), checks = checks)

  test("liveness passes while readiness fails when a required port is unavailable") {
    @volatile var storeUp = true
    val svc = jobs(Vector(
      ReadinessCheck("query-audit-store", () => storeUp),
      ReadinessCheck("graph-store", () => true)
    ))
    val ready = svc.call("GET", "/readyz", key = None)
    assertEquals(ready.status, 200)
    assertEquals(json(ready)("status").str, "READY")
    storeUp = false
    val live = svc.call("GET", "/healthz", key = None)
    assertEquals(live.status, 200)
    assertEquals(
      json(live),
      ujson.Obj("schemaVersion" -> "health-v1", "service" -> "jobs-api", "status" -> "UP")
    )
    val notReady = svc.call("GET", "/readyz", key = None)
    assertEquals(notReady.status, 503)
    assertEquals(
      json(notReady),
      ujson.Obj(
        "schemaVersion" -> "readiness-v1",
        "service" -> "jobs-api",
        "status" -> "NOT_READY",
        "checks" -> ujson.Arr(
          ujson.Obj("name" -> "query-audit-store", "status" -> "DOWN"),
          ujson.Obj("name" -> "graph-store", "status" -> "UP")
        )
      )
    )
  }

  test(
    "a throwing or hanging probe is DOWN, bounded by the probe timeout, and exposes no details"
  ) {
    val svc = jobs(Vector(
      ReadinessCheck(
        "throws",
        () => throw new IllegalStateException("endpoint neptune.internal:8182 password=hunter2")
      ),
      ReadinessCheck("hangs", () => { new CountDownLatch(1).await(); true })
    ))
    val started = System.nanoTime()
    val r = svc.call("GET", "/readyz", key = None)
    val elapsedMs = (System.nanoTime() - started) / 1000000L
    assertEquals(r.status, 503)
    assert(elapsedMs < 5000L, s"readiness took $elapsedMs ms")
    assert(!r.body.contains("neptune") && !r.body.contains("hunter2") &&
      !r.body.contains("Exception"))
    assertEquals(json(r)("checks").arr.map(_("status").str).toVector, Vector("DOWN", "DOWN"))
  }

  test("draining fails readiness but not liveness") {
    val svc = jobs(Vector(ReadinessCheck("store", () => true)))
    svc.health.startDraining()
    assertEquals(svc.call("GET", "/healthz", key = None).status, 200)
    val r = svc.call("GET", "/readyz", key = None)
    assertEquals(r.status, 503)
    assertEquals(json(r)("status").str, "DRAINING")
  }

  test("health and readiness need no credentials; metrics need the metrics:read scope") {
    val svc = jobs(Vector.empty)
    assertEquals(svc.call("GET", "/healthz", key = None).status, 200)
    assertEquals(svc.call("GET", "/metrics", key = None).status, 401)
    assertEquals(svc.call("GET", "/metrics", key = Some(ReaderKey)).status, 403)
    val m = svc.call("GET", "/metrics")
    assertEquals(m.status, 200)
    assert(m.contentType.startsWith("text/plain; version=0.0.4"))
    assert(
      m.body.contains("scholarchain_http_requests_total{service=\"jobs-api\",route=\"/healthz\"")
    )
  }

  /** A monotonic clock that moves only when told to. */
  private final class Ticker {
    @volatile var ns: Long = 0L
    def advanceMs(ms: Long): Unit = ns += ms * 1000000L
  }

  private def counting(name: String, up: => Boolean, count: AtomicInteger): ReadinessCheck =
    ReadinessCheck(
      name,
      () => {
        count.incrementAndGet()
        up
      }
    )

  test(
    "/readyz results are cached for readinessCacheMs: repeated calls within the TTL make one probe round"
  ) {
    val t = new Ticker
    val a = new AtomicInteger(0)
    val b = new AtomicInteger(0)
    @volatile var up = true
    val svc = service(
      jobsBackend(),
      new Metrics("jobs-api"),
      checks = Vector(counting("query-audit-store", up, a), counting("job-ledger", true, b)),
      readinessCacheMs = 5000L,
      nanoTime = () => t.ns
    )
    (1 to 25).foreach(_ => assertEquals(svc.call("GET", "/readyz", key = None).status, 200))
    assertEquals((a.get(), b.get()), (1, 1), "one probe round for 25 calls")
    up = false
    t.advanceMs(4999L)
    assertEquals(svc.call("GET", "/readyz", key = None).status, 200, "still the cached result")
    assertEquals(a.get(), 1)
    t.advanceMs(1L)
    val expired = svc.call("GET", "/readyz", key = None)
    assertEquals(expired.status, 503, "a failure shows once the result has expired")
    assertEquals(json(expired)("status").str, "NOT_READY")
    assertEquals((a.get(), b.get()), (2, 2))
  }

  test("refresh is single-flight: concurrent first callers share one probe round") {
    val t = new Ticker
    val n = new AtomicInteger(0)
    val release = new CountDownLatch(1)
    val h = new Health(
      "jobs-api",
      Vector(ReadinessCheck(
        "store",
        () => {
          n.incrementAndGet()
          val _ = release.await(5, TimeUnit.SECONDS)
          true
        }
      )),
      5000L,
      1000L,
      () => t.ns
    )
    val pool = Executors.newFixedThreadPool(16)
    try {
      def callers(): Vector[java.util.concurrent.Future[ReadinessResponse]] =
        Vector.fill(16)(pool.submit(new Callable[ReadinessResponse] {
          def call(): ReadinessResponse = h.readiness
        }))
      // The very first round has no previous result: every caller waits for that one round.
      val first = callers()
      Thread.sleep(200L)
      release.countDown()
      assert(first.forall(_.get(5, TimeUnit.SECONDS).status == "READY"))
      assertEquals(n.get(), 1, "16 concurrent callers, one probe round")
      val again = callers()
      assert(again.forall(_.get(5, TimeUnit.SECONDS).status == "READY"))
      assertEquals(n.get(), 1, "within the TTL nobody probes")
    } finally { val _ = pool.shutdownNow() }
  }

  test(
    "an expired result is refreshed by one caller while concurrent callers get the previous result"
  ) {
    val t = new Ticker
    val n = new AtomicInteger(0)
    @volatile var gate: CountDownLatch = new CountDownLatch(0)
    @volatile var up = true
    val h = new Health(
      "jobs-api",
      Vector(ReadinessCheck(
        "store",
        () => {
          n.incrementAndGet()
          val _ = gate.await(5, TimeUnit.SECONDS)
          up
        }
      )),
      5000L,
      1000L,
      () => t.ns
    )
    assertEquals(h.readiness.status, "READY")
    assertEquals(n.get(), 1)
    t.advanceMs(1000L)
    up = false
    gate = new CountDownLatch(1)
    val pool = Executors.newSingleThreadExecutor()
    try {
      val refresher = pool.submit(new Callable[ReadinessResponse] {
        def call(): ReadinessResponse = h.readiness
      })
      val deadline = System.currentTimeMillis() + 5000L
      while (n.get() < 2 && System.currentTimeMillis() < deadline) Thread.sleep(5L)
      assertEquals(n.get(), 2, "the refresh round started")
      val during = (1 to 10).map(_ => h.readiness.status)
      assert(during.forall(_ == "READY"), s"previous result while refreshing: $during")
      assertEquals(n.get(), 2, "no second round while one is in flight")
      gate.countDown()
      assertEquals(refresher.get(5, TimeUnit.SECONDS).status, "NOT_READY")
      assertEquals(h.readiness.status, "NOT_READY")
      assertEquals(n.get(), 2)
    } finally {
      gate.countDown()
      val _ = pool.shutdownNow()
    }
  }

  test("draining bypasses the cache: DRAINING at once, with the last results, without probing") {
    val t = new Ticker
    val n = new AtomicInteger(0)
    val svc = service(
      jobsBackend(),
      new Metrics("jobs-api"),
      checks = Vector(counting("store", true, n)),
      readinessCacheMs = 60000L,
      nanoTime = () => t.ns
    )
    assertEquals(svc.call("GET", "/readyz", key = None).status, 200)
    svc.health.startDraining()
    val r = svc.call("GET", "/readyz", key = None)
    assertEquals(r.status, 503, "a cached READY is not served while draining")
    assertEquals(json(r)("status").str, "DRAINING")
    assertEquals(json(r)("checks"), ujson.Arr(ujson.Obj("name" -> "store", "status" -> "UP")))
    assertEquals(n.get(), 1, "no probe while draining")
    t.advanceMs(120000L)
    val expired = svc.call("GET", "/readyz", key = None)
    assertEquals(json(expired)("status").str, "DRAINING")
    assertEquals(n.get(), 1, "an expired result is not refreshed while draining")
  }

  test("the probes of one round run in parallel") {
    // Each probe answers UP only once all three probes have started: run one after another, the
    // first would wait for the others until the round's time limit and be DOWN. (Before: a timing
    // assertion on three hanging probes.)
    val all = new CountDownLatch(3)
    val meet = () => { all.countDown(); all.await(20, TimeUnit.SECONDS) }
    val h = new Health(
      "jobs-api",
      Vector(ReadinessCheck("a", meet), ReadinessCheck("b", meet), ReadinessCheck("c", meet)),
      20000L,
      1000L
    )
    try assertEquals(h.readiness.checks.map(_.status), Vector("UP", "UP", "UP"))
    finally h.close()
  }

  test("one probe round is bounded as a whole by readinessProbeTimeoutMs, not per probe") {
    // Three probes that never answer, a 1000 ms round limit: the round ends after about 1000 ms. A
    // per-probe limit would wait about 1000 ms for each in turn (>= 3000 ms). The bound asserted,
    // 2500 ms, separates the two with 1500 ms to spare (before: 400 ms limit, 1000 ms bound).
    val hang = () => { new CountDownLatch(1).await(); true }
    val h = new Health(
      "jobs-api",
      Vector(ReadinessCheck("a", hang), ReadinessCheck("b", hang), ReadinessCheck("c", hang)),
      1000L,
      1000L
    )
    try {
      val t0 = System.nanoTime()
      val r = h.readiness
      val ms = (System.nanoTime() - t0) / 1000000L
      assertEquals(r.checks.map(_.status), Vector("DOWN", "DOWN", "DOWN"))
      assert(
        ms < 2500L,
        s"three hanging probes took $ms ms (a per-probe limit would be >= 3000 ms)"
      )
    } finally h.close()
  }
}
