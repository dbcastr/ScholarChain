package scholarchain.services.ops

import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger

import scholarchain.services.ServiceFixtures.CapturingLog
import scholarchain.storage.ServicesStorageFixtures

/**
 * Startup warm-up (Phase 14 repair 30): every step runs once, the whole warm-up ends within its
 * budget even when a dependency hangs, a failing or throwing step never escapes, and the one log
 * line carries fixed reason codes only. Readiness is gated on warm-up having finished.
 */
class WarmUpSuite extends munit.FunSuite {

  private def step(name: String)(body: => Either[String, Unit]): WarmUpStep =
    WarmUpStep(name, () => body)

  private def logged(log: CapturingLog): Vector[ujson.Value] = log.all.map(ujson.read(_))

  test("every step runs exactly once, in parallel, and a clean warm-up logs warmup_completed") {
    val calls = new AtomicInteger(0)
    // Two steps that each wait for the other: they only both finish if they run in parallel.
    val both = new CountDownLatch(2)
    def meet(): Either[String, Unit] = {
      calls.incrementAndGet()
      both.countDown()
      if (both.await(5, TimeUnit.SECONDS)) Right(()) else Left("NOT_PARALLEL")
    }
    val log = new CapturingLog
    val r =
      WarmUp.run("jobs-api", Vector(step("a")(meet()), step("b")(meet())), WarmUpPolicy(5000L), log)
    assertEquals(calls.get(), 2)
    assert(r.succeeded, r.toString)
    assertEquals(r.reason, None)
    assertEquals(
      r.steps,
      Vector(WarmUpStepResult("a", "OK", None), WarmUpStepResult("b", "OK", None))
    )
    val Vector(line) = logged(log)
    assertEquals(line("event").str, "warmup_completed")
    assertEquals(line("service").str, "jobs-api")
    assertEquals(line("budgetMs").num, 5000.0)
    assertEquals(
      line("steps").arr.map(s => s("name").str -> s("status").str).toVector,
      Vector("a" -> "OK", "b" -> "OK")
    )
    assert(!line.obj.contains("reason"))
  }

  test("warm-up ends within its budget when dependencies hang, and reports WARMUP_TIMEOUT") {
    val never = new CountDownLatch(1)
    val deaf = new java.util.concurrent.atomic.AtomicBoolean(true)
    val steps = Vector(
      step("fast")(Right(())),
      // Blocks until interrupted.
      step("hung")({ never.await(); Right(()) }),
      // Ignores interrupts (an SDK socket read can): warm-up must not wait for it either.
      step("deaf")({
        val until = System.nanoTime() + 10000000000L
        while (deaf.get() && System.nanoTime() < until) {
          try Thread.sleep(5L)
          catch { case _: InterruptedException => () }
        }
        Right(())
      })
    )
    val log = new CapturingLog
    val t0 = System.nanoTime()
    val r = WarmUp.run("explain-api", steps, WarmUpPolicy(300L), log)
    val elapsedMs = (System.nanoTime() - t0) / 1000000L
    deaf.set(false)
    assert(elapsedMs >= 290L, s"waited for the budget: $elapsedMs ms")
    assert(elapsedMs < 1500L, s"bounded by the 300 ms budget, not by the hung steps: $elapsedMs ms")
    assertEquals(
      r.steps,
      Vector(
        WarmUpStepResult("fast", "OK", None),
        WarmUpStepResult("hung", "TIMED_OUT", Some("WARMUP_TIMEOUT")),
        WarmUpStepResult("deaf", "TIMED_OUT", Some("WARMUP_TIMEOUT"))
      )
    )
    assertEquals(r.reason, Some("WARMUP_TIMEOUT"))
    val Vector(line) = logged(log)
    assertEquals(line("event").str, "warmup_failed")
    assertEquals(line("reason").str, "WARMUP_TIMEOUT")
    assertEquals(line("budgetMs").num, 300.0)
  }

  test("a failing or throwing step never escapes warm-up, and the log carries fixed codes only") {
    val log = new CapturingLog
    val steps = Vector(
      step("throttled")(Left("THROTTLED")),
      step("boom")(
        throw new RuntimeException("SECRETVALUE arn:aws:dynamodb:us-east-1:123456789012")
      ),
      step("linkage")(throw new NoClassDefFoundError("software/amazon/Missing")),
      step("free-text")(Left("connection to db.internal refused for SECRETVALUE"))
    )
    val r = WarmUp.run("query-api", steps, WarmUpPolicy(2000L), log)
    assertEquals(
      r.steps,
      Vector(
        WarmUpStepResult("throttled", "FAILED", Some("THROTTLED")),
        WarmUpStepResult("boom", "FAILED", Some("EXCEPTION")),
        WarmUpStepResult("linkage", "FAILED", Some("EXCEPTION")),
        WarmUpStepResult("free-text", "FAILED", Some("UNKNOWN"))
      )
    )
    assertEquals(r.reason, Some("WARMUP_STEP_FAILED"))
    val Vector(raw) = log.all
    val line = ujson.read(raw)
    assertEquals(line("event").str, "warmup_failed")
    assertEquals(line("reason").str, "WARMUP_STEP_FAILED")
    assertEquals(
      line("steps").arr.map(s => s("reason").str).toVector,
      Vector("THROTTLED", "EXCEPTION", "EXCEPTION", "UNKNOWN")
    )
    Vector("SECRETVALUE", "arn:aws", "123456789012", "db.internal", "Missing").foreach(s =>
      assert(!raw.contains(s), s"the log line must not carry '$s': $raw")
    )
  }

  test("no step at all is a successful, immediate warm-up") {
    val log = new CapturingLog
    val r = WarmUp.run("graph-api", Vector.empty, WarmUpPolicy(1000L), log)
    assert(r.succeeded)
    assert(r.elapsedMs < 1000L)
    assertEquals(ujson.read(log.all.head)("event").str, "warmup_completed")
  }

  test("the budget is storageRuntime.http.apiCallAttemptTimeoutMs, capped at 30 s") {
    val cfg = ServicesStorageFixtures.config
    val attempt = cfg.scholarChain.storageRuntime.http.apiCallAttemptTimeoutMs.toLong
    assertEquals(WarmUpPolicy.from(cfg).budgetMs, math.min(attempt, 30000L))
    def withAttempt(ms: Int) =
      cfg.copy(scholarChain =
        cfg.scholarChain.copy(storageRuntime =
          cfg.scholarChain.storageRuntime.copy(http =
            cfg.scholarChain.storageRuntime.http.copy(apiCallAttemptTimeoutMs = ms)
          )
        )
      )
    assertEquals(WarmUpPolicy.from(withAttempt(120000)).budgetMs, 30000L)
    assertEquals(WarmUpPolicy.from(withAttempt(20000)).budgetMs, 20000L)
  }

  test("a gated Health is NOT_READY without probing until warm-up has finished; liveness is UP") {
    val probes = new AtomicInteger(0)
    val h = new Health(
      "jobs-api",
      Vector(ReadinessCheck("job-ledger", () => { probes.incrementAndGet(); true })),
      500L,
      0L,
      warmUpGated = true
    )
    try {
      assertEquals(h.liveness.status, "UP")
      val before = h.readiness
      assertEquals(before.status, "NOT_READY")
      assertEquals(before.checks, Vector(CheckStatus("warm-up", "DOWN")))
      assertEquals(probes.get(), 0, "no dependency call while the gate is closed")
      assert(!h.isWarmedUp)
      h.warmUpFinished()
      val after = h.readiness
      assertEquals(after.status, "READY")
      assertEquals(after.checks, Vector(CheckStatus("job-ledger", "UP")))
      assertEquals(probes.get(), 1)
      h.startDraining()
      assertEquals(h.readiness.status, "DRAINING")
    } finally h.close()
  }

  test("draining wins over the closed warm-up gate") {
    val h = new Health("evidence-api", Vector.empty, 500L, 0L, warmUpGated = true)
    try {
      h.startDraining()
      assertEquals(h.readiness.status, "DRAINING")
    } finally h.close()
  }
}
