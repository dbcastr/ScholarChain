package scholarchain.rag.workflow

import java.util.concurrent.{Callable, CountDownLatch, Executors, Future, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong}

import scala.collection.mutable.ArrayBuffer

/**
 * `operations.maxConcurrentLlmCalls` (`model-call-limit-v1`, [[ModelCallLimiter]]): at most N model
 * invocations are in flight however many callers there are; a caller that gets no permit before the
 * workflow deadline fails closed through DEADLINE_EXCEEDED with no invocation; permits are released
 * on success, failure, exception and cancellation; the workflow owns one limiter sized by
 * configuration and every synthesis call passes through it; waits are counted and logged as numbers
 * only.
 */
class ModelCallLimitSuite extends munit.FunSuite {

  override val munitTimeout = scala.concurrent.duration.Duration(60, "s")

  private val Schema = ujson.Obj("type" -> "object")
  private val Valid = "{}"
  private val Marker = "QUESTION-TEXT-MARKER-7f3a"
  private val Request =
    ModelRequest("model-x", "answer-synthesis-v6", "sys", s"user $Marker", 64, 0.0)

  private def reply(text: String): Either[ModelFailure, ModelReply] =
    Right(ModelReply(text, Some(5), Some(2), Some("end_turn")))

  /**
   * A model that records how many invocations are inside `complete` at once (and the peak), and
   * blocks every invocation on `gate` until the test opens it.
   */
  private final class GatedModel(gate: CountDownLatch) extends ModelClient {
    val inFlight = new AtomicInteger(0)
    val peak = new AtomicInteger(0)
    val entered = new AtomicInteger(0)
    def complete(r: ModelRequest): Either[ModelFailure, ModelReply] = {
      val now = inFlight.incrementAndGet()
      peak.accumulateAndGet(now, (a, b) => math.max(a, b))
      entered.incrementAndGet()
      try {
        if (!gate.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("gate never opened")
        reply(Valid)
      } finally { inFlight.decrementAndGet(); () }
    }
  }

  private final class Events {
    val seen = ArrayBuffer.empty[ModelCallLimiter.WaitEvent]
    val sink: ModelCallLimiter.WaitEvent => Unit = e => synchronized { seen += e; () }
    def all: Vector[ModelCallLimiter.WaitEvent] = synchronized(seen.toVector)
  }

  private def call(
      caller: StructuredCaller,
      remaining: () => Option[Long] = () => Some(30000L),
      deadlinePassed: () => Boolean = () => false,
      attempts: Int = 1
  ) = caller.call[ujson.Value](Request, Schema, attempts, v => Right(v), deadlinePassed, remaining)

  private def eventually(what: String, ms: Long = 10000L)(cond: => Boolean): Unit = {
    val end = System.nanoTime() + ms * 1000000L
    while (!cond && System.nanoTime() < end) Thread.sleep(5)
    assert(cond, s"timed out waiting for: $what")
  }

  /** Holds `n` permits of `limiter` on background threads until the returned latch is opened. */
  private def holdPermits(limiter: ModelCallLimiter, n: Int): (CountDownLatch, Vector[Thread]) = {
    val release = new CountDownLatch(1)
    val threads = Vector.fill(n)(new Thread(() => {
      limiter.withPermit(() => Some(30000L), () => false)(release.await(30, TimeUnit.SECONDS))
      ()
    }))
    threads.foreach(_.start())
    eventually(s"$n permits held")(limiter.inFlight == n)
    (release, threads)
  }

  /** Runs `callers` concurrent structured calls on a model gated until all of them are observed. */
  private def concurrentPeak(limit: Int, callers: Int): (GatedModel, ModelCallLimiter, Events) = {
    val gate = new CountDownLatch(1)
    val model = new GatedModel(gate)
    val events = new Events
    val limiter = new ModelCallLimiter(limit, events.sink)
    val caller = new StructuredCaller(model, new ManualWorkflowClock(0), limiter)
    val pool = Executors.newFixedThreadPool(callers)
    try {
      val futures: Vector[Future[Either[StructuredFailure, Structured[ujson.Value]]]] =
        Vector.fill(callers)(pool.submit(new Callable[Either[
          StructuredFailure,
          Structured[ujson.Value]
        ]] {
          def call() = ModelCallLimitSuite.this.call(caller)
        }))
      val admitted = math.min(limit, callers)
      eventually(s"$admitted invocations in flight")(model.inFlight.get() == admitted)
      eventually(s"${callers - admitted} waiters")(limiter.waiting == callers - admitted)
      Thread.sleep(150) // nobody else may enter while the first ones still hold their permits
      assertEquals(model.inFlight.get(), admitted)
      assertEquals(model.entered.get(), admitted)
      gate.countDown()
      val results = futures.map(_.get(30, TimeUnit.SECONDS))
      assert(results.forall(_.isRight), results)
      (model, limiter, events)
    } finally { pool.shutdownNow(); () }
  }

  test("a standalone caller without an explicit limiter is bounded to one invocation at a time") {
    val gate = new CountDownLatch(1)
    val model = new GatedModel(gate)
    val caller = new StructuredCaller(model, new ManualWorkflowClock(0))
    val threads = Vector.fill(3)(new Thread(() => { call(caller); () }))
    threads.foreach(_.start())
    eventually("one invocation in flight")(model.inFlight.get() == 1)
    Thread.sleep(150)
    assertEquals(model.entered.get(), 1)
    gate.countDown()
    threads.foreach(_.join(30000))
    assertEquals(model.entered.get(), 3)
    assertEquals(model.peak.get(), 1)
  }

  test("with limit N and more than N concurrent callers, at most N invocations are in flight") {
    val (model, limiter, events) = concurrentPeak(limit = 3, callers = 10)
    assertEquals(model.peak.get(), 3)
    assertEquals(model.entered.get(), 10)
    val s = limiter.stats
    assertEquals(s.limit, 3)
    assertEquals(s.peakInFlight, 3)
    assertEquals(s.inFlight, 0)
    assertEquals(s.permitsGranted, 10L)
    assertEquals(s.waits, 7L)
    assertEquals(s.waitsGranted, 7L)
    assertEquals(s.timeouts, 0L)
    assertEquals(s.interrupted, 0L)
    assertEquals(events.all.size, 7)
    assert(events.all.forall(_.outcome == ModelCallLimiter.Acquired), events.all)
    assert(events.all.forall(_.limit == 3), events.all)
  }

  test("control: the gated model observes more than N in flight when the limit allows it") {
    // Without this, the bound test above could pass because the fake never overlaps calls.
    val (model, limiter, events) = concurrentPeak(limit = 10, callers = 10)
    assertEquals(model.peak.get(), 10)
    assertEquals(limiter.stats.waits, 0L)
    assertEquals(events.all, Vector.empty)
  }

  test("a waiter that exceeds the time left before the deadline fails closed with no invocation") {
    val events = new Events
    val limiter = new ModelCallLimiter(1, events.sink)
    val calls = new AtomicInteger(0)
    val model = new ModelClient {
      def complete(r: ModelRequest) = { calls.incrementAndGet(); reply(Valid) }
    }
    val (release, threads) = holdPermits(limiter, 1)
    val started = System.nanoTime()
    val out = call(
      new StructuredCaller(model, new ManualWorkflowClock(0), limiter),
      () => Some(150L),
      attempts = 3
    )
    val tookMs = (System.nanoTime() - started) / 1000000L
    release.countDown(); threads.foreach(_.join(10000))
    val f = out.fold(identity, s => fail(s"expected a failure, got $s"))
    assertEquals(f.code, AbstentionReason.DeadlineExceeded)
    assertEquals(f.attempts, Vector.empty)
    assert(f.retriesStoppedByDeadline)
    assert(
      f.reason.startsWith("DEADLINE_EXCEEDED: no model permit for attempt 1 within "),
      f.reason
    )
    assert(f.reason.contains("maxConcurrentLlmCalls 1"), f.reason)
    assert(f.reason.contains("150 ms left before the workflow deadline"), f.reason)
    assertEquals(calls.get(), 0)
    assert(tookMs >= 140L && tookMs < 5000L, s"waited $tookMs ms for a 150 ms budget")
    assertEquals(limiter.stats.timeouts, 1L)
    val timedOut = events.all.filter(_.outcome == ModelCallLimiter.TimedOut)
    assertEquals(timedOut.size, 1)
    assertEquals(timedOut.head.maxWaitMs, Some(150L))
    assert(timedOut.head.waitedMs >= 140L, timedOut)
    // The synthesis abstention built from it is a schema-known reason (no new error type).
    assert(AbstentionReason.values.contains(f.code))
  }

  test("no time left (or a passed deadline) with no free permit fails closed at once") {
    val limiter = new ModelCallLimiter(1, _ => ())
    val model = new ModelClient { def complete(r: ModelRequest) = reply(Valid) }
    val caller = new StructuredCaller(model, new ManualWorkflowClock(0), limiter)
    val (release, threads) = holdPermits(limiter, 1)
    val t0 = System.nanoTime()
    val noTime = call(caller, () => Some(0L))
    val passed = call(caller, () => Some(10000L), () => true)
    val tookMs = (System.nanoTime() - t0) / 1000000L
    release.countDown(); threads.foreach(_.join(10000))
    assertEquals(noTime.left.map(_.code), Left(AbstentionReason.DeadlineExceeded))
    assertEquals(passed.left.map(_.code), Left(AbstentionReason.DeadlineExceeded))
    assert(tookMs < 2000L, s"took $tookMs ms")
  }

  test("with no known remaining time the wait is bounded by deadlinePassed") {
    val limiter = new ModelCallLimiter(1, _ => ())
    val model = new ModelClient { def complete(r: ModelRequest) = reply(Valid) }
    val (release, threads) = holdPermits(limiter, 1)
    val passed = new AtomicBoolean(false)
    val flipper = new Thread(() => { Thread.sleep(200); passed.set(true) })
    flipper.start()
    val out = call(
      new StructuredCaller(model, new ManualWorkflowClock(0), limiter),
      () => None,
      () => passed.get()
    )
    release.countDown(); threads.foreach(_.join(10000)); flipper.join(10000)
    val f = out.fold(identity, s => fail(s"expected a failure, got $s"))
    assertEquals(f.code, AbstentionReason.DeadlineExceeded)
    assert(f.reason.contains("no known time left before the workflow deadline"), f.reason)
  }

  test("a retry that gets no permit keeps the last attempt's code and stops on the deadline") {
    val limiter = new ModelCallLimiter(1, _ => ())
    val release = new CountDownLatch(1)
    var holder: Thread = null
    val calls = new AtomicInteger(0)
    val model = new ModelClient {
      def complete(r: ModelRequest) = {
        if (calls.incrementAndGet() == 1) {
          // Queue a competitor while this invocation holds the only permit: the fair limiter
          // hands the permit to it on release, so the retry must wait.
          holder = new Thread(() => {
            limiter.withPermit(() => Some(30000L), () => false)(release.await(30, TimeUnit.SECONDS))
            ()
          })
          holder.start()
          eventually("a queued competitor")(limiter.waiting == 1)
        }
        reply("not json")
      }
    }
    val out = call(
      new StructuredCaller(model, new ManualWorkflowClock(0), limiter),
      () => Some(120L),
      attempts = 3
    )
    release.countDown(); holder.join(10000)
    val f = out.fold(identity, s => fail(s"expected a failure, got $s"))
    assertEquals(calls.get(), 1)
    assertEquals(f.attempts.size, 1)
    assertEquals(f.code, AbstentionReason.OutputInvalid)
    assert(f.retriesStoppedByDeadline)
    assert(f.reason.startsWith("NOT_A_JSON_OBJECT"), f.reason)
    assert(
      f.reason.contains("; DEADLINE_EXCEEDED: no model permit for attempt 2 within "),
      f.reason
    )
  }

  /**
   * A model whose first invocation queues a competitor for the only permit of `limiter` (the fair
   * limiter hands it the permit on release, so a retry must wait), advances `clock` by `latencyMs`
   * (the attempt's recorded latency) and returns invalid output, so a retry follows. The competitor
   * holds the permit until `holdUntil()` returns.
   */
  private final class SlowFirstAttempt(
      limiter: ModelCallLimiter,
      clock: ManualWorkflowClock,
      latencyMs: Long,
      holdUntil: () => Unit
  ) extends ModelClient {
    val calls = new AtomicInteger(0)
    @volatile var holder: Thread = null
    def complete(r: ModelRequest) = {
      if (calls.incrementAndGet() == 1) {
        holder = new Thread(() => {
          limiter.withPermit(() => Some(30000L), () => false)(holdUntil())
          ()
        })
        holder.start()
        eventually("a queued competitor")(limiter.waiting == 1)
        clock.advance(latencyMs)
      }
      reply("not json")
    }
  }

  test("a retry waits for a permit at most the time left less the last attempt's latency") {
    // Review 04 finding 1: the retry rule (no retry with less time left than the last attempt
    // took) must still hold when the retry starts, so the wait may not use that time.
    val events = new Events
    val limiter = new ModelCallLimiter(1, events.sink)
    val clock = new ManualWorkflowClock(0)
    val release = new CountDownLatch(1)
    val model =
      new SlowFirstAttempt(limiter, clock, 400L, () => { release.await(30, TimeUnit.SECONDS); () })
    val out =
      try call(new StructuredCaller(model, clock, limiter), () => Some(1000L), attempts = 3)
      finally { release.countDown(); Option(model.holder).foreach(_.join(10000)) }
    val f = out.fold(identity, s => fail(s"expected a failure, got $s"))
    assertEquals(model.calls.get(), 1)
    assertEquals(f.attempts.map(_.latencyMs), Vector(400L))
    assertEquals(f.code, AbstentionReason.OutputInvalid)
    assert(f.retriesStoppedByDeadline)
    assert(
      f.reason.contains(
        "; DEADLINE_EXCEEDED: no model permit for attempt 2 within " // the waited ms follow
      ),
      f.reason
    )
    assert(
      f.reason.contains(
        "600 ms to wait: the time left before the workflow deadline less the 400 ms the last " +
          "attempt took"
      ),
      f.reason
    )
    val timedOut = events.all.filter(_.outcome == ModelCallLimiter.TimedOut)
    assertEquals(timedOut.map(_.maxWaitMs), Vector(Some(600L)))
    assert(timedOut.head.waitedMs >= 590L, timedOut)
  }

  test("a retry whose permit would leave less than the last attempt's latency is not invoked") {
    // The reviewer's failure input, scaled down: 1000 ms left after a 400 ms attempt, and the only
    // permit comes free at 800 ms, with 200 ms left. Without the reserve the retry would be
    // invoked there and end after the deadline, its paid output discarded.
    val limiter = new ModelCallLimiter(1, _ => ())
    val clock = new ManualWorkflowClock(0)
    val t0 = System.nanoTime()
    def elapsedMs = (System.nanoTime() - t0) / 1000000L
    val model = new SlowFirstAttempt(
      limiter,
      clock,
      400L,
      () => { while (elapsedMs < 800L) Thread.sleep(5) }
    )
    val out =
      try
        call(
          new StructuredCaller(model, clock, limiter),
          () => Some(1000L - elapsedMs),
          attempts = 3
        )
      finally Option(model.holder).foreach(_.join(10000))
    val f = out.fold(identity, s => fail(s"expected a failure, got $s"))
    assertEquals(model.calls.get(), 1)
    assertEquals(f.attempts.size, 1)
    assert(f.retriesStoppedByDeadline)
    assert(f.reason.contains("DEADLINE_EXCEEDED: no model permit for attempt 2"), f.reason)
    assertPermitFree(limiter)
  }

  /**
   * Holds the only permit of `limiter` until the latch opens, then runs `atRelease` and frees it.
   */
  private def holdThen(
      limiter: ModelCallLimiter,
      atRelease: () => Unit
  ): (CountDownLatch, Thread) = {
    val release = new CountDownLatch(1)
    val t = new Thread(() => {
      limiter.withPermit(() => Some(30000L), () => false) {
        release.await(30, TimeUnit.SECONDS)
        atRelease()
      }
      ()
    })
    t.start()
    eventually("the permit held")(limiter.inFlight == 1)
    (release, t)
  }

  test("a permit obtained by waiting is used only if the invocation can still start in time") {
    // Review 04 finding 2: the deadline and the time left are checked again after a wait.
    // Each case changes the deadline state while the permit is still held, just before release.
    final case class Case(
        name: String,
        reserveMs: Long,
        late: Boolean,
        atRelease: (AtomicBoolean, AtomicLong) => Unit
    )
    val cases = Vector(
      Case("the deadline passed during the wait", 0L, late = true, (p, _) => p.set(true)),
      Case("no time left after the wait", 0L, late = true, (_, l) => l.set(0L)),
      Case(
        "less time left than the reserve after the wait",
        400L,
        late = true,
        (_, l) => l.set(300L)
      ),
      Case("control: enough time left after the wait", 400L, late = false, (_, l) => l.set(500L))
    )
    for (c <- cases) {
      val events = new Events
      val limiter = new ModelCallLimiter(1, events.sink)
      val passed = new AtomicBoolean(false)
      val left = new AtomicLong(30000L)
      val (release, holder) = holdThen(limiter, () => c.atRelease(passed, left))
      val ran = new AtomicInteger(0)
      val result =
        new java.util.concurrent.atomic.AtomicReference[Either[ModelCallLimiter.NoPermit, Int]]()
      val waiter = new Thread(() =>
        result.set(limiter.withPermit(() => Some(left.get()), () => passed.get(), c.reserveMs)(
          ran.incrementAndGet()
        ))
      )
      waiter.start()
      eventually(s"${c.name}: one waiter")(limiter.waiting == 1)
      release.countDown(); holder.join(10000); waiter.join(10000)
      val s = limiter.stats
      if (c.late) {
        val np = result.get().fold(identity, v => fail(s"${c.name}: the body ran ($v)"))
        assert(np.grantedTooLate, s"${c.name}: $np")
        assertEquals(np.reserveMs, c.reserveMs, c.name)
        assertEquals(ran.get(), 0, c.name)
        assertEquals((s.waitsGranted, s.timeouts), (0L, 1L), c.name)
        assertEquals(events.all.map(_.outcome), Vector(ModelCallLimiter.TimedOut), c.name)
      } else {
        assertEquals(result.get(), Right(1), c.name)
        assertEquals((s.waitsGranted, s.timeouts), (1L, 0L), c.name)
        assertEquals(events.all.map(_.outcome), Vector(ModelCallLimiter.Acquired), c.name)
      }
      assertEquals(s.waits, s.waitsGranted + s.timeouts + s.interrupted, c.name)
      // The returned permit is free again.
      assertEquals(limiter.inFlight, 0, c.name)
      assertEquals(limiter.withPermit(() => Some(100L), () => false)(7), Right(7), c.name)
      assertEquals(limiter.stats.waits, s.waits, s"${c.name}: the permit was not free")
    }
  }

  test("a model permit that comes after the deadline makes no invocation and fails closed") {
    val events = new Events
    val limiter = new ModelCallLimiter(1, events.sink)
    val expired = new AtomicBoolean(false)
    val (release, holder) = holdThen(limiter, () => expired.set(true))
    val calls = new AtomicInteger(0)
    val model = new ModelClient {
      def complete(r: ModelRequest) = { calls.incrementAndGet(); reply(Valid) }
    }
    val caller = new StructuredCaller(model, new ManualWorkflowClock(0), limiter)
    val result = new java.util.concurrent.atomic.AtomicReference[
      Either[StructuredFailure, Structured[ujson.Value]]
    ]()
    val t = new Thread(() =>
      result.set(call(
        caller,
        () => if (expired.get()) Some(0L) else Some(30000L),
        () => expired.get(),
        attempts = 3
      ))
    )
    t.start()
    eventually("one waiter")(limiter.waiting == 1)
    release.countDown(); holder.join(10000); t.join(10000)
    val f = result.get().fold(identity, s => fail(s"expected a failure, got $s"))
    assertEquals(calls.get(), 0)
    assertEquals(f.attempts, Vector.empty)
    assertEquals(f.code, AbstentionReason.DeadlineExceeded)
    assert(f.retriesStoppedByDeadline)
    assert(
      f.reason.startsWith("DEADLINE_EXCEEDED: no model permit for attempt 1 in time: one came "),
      f.reason
    )
    assert(f.reason.contains("returned unused"), f.reason)
    assertEquals(limiter.stats.timeouts, 1L)
    assertEquals(events.all.map(_.outcome), Vector(ModelCallLimiter.TimedOut))
    assertPermitFree(limiter)
  }

  /** With limit 1, a call that must wait would time out in 100 ms; a leaked permit shows here. */
  private def assertPermitFree(limiter: ModelCallLimiter): Unit = {
    assertEquals(limiter.inFlight, 0)
    val before = limiter.stats.waits
    val ok = call(
      new StructuredCaller(
        new ModelClient { def complete(r: ModelRequest) = reply(Valid) },
        new ManualWorkflowClock(0),
        limiter
      ),
      () => Some(100L)
    )
    assert(ok.isRight, ok)
    assertEquals(limiter.stats.waits, before, "the permit was not free")
  }

  test("permits are released on success, returned failure and thrown exception") {
    val limiter = new ModelCallLimiter(1, _ => ())
    assertPermitFree(limiter)
    assertPermitFree(limiter) // the success above released its permit
    val failing = new ModelClient {
      def complete(r: ModelRequest) = Left(ModelFailure.Permanent("access denied"))
    }
    val failed = call(new StructuredCaller(failing, new ManualWorkflowClock(0), limiter))
    assertEquals(failed.left.map(_.code), Left(AbstentionReason.ModelPermanent))
    assertPermitFree(limiter)
    val throwing = new ModelClient {
      def complete(r: ModelRequest) = throw new IllegalStateException("adapter bug")
    }
    intercept[IllegalStateException](call(new StructuredCaller(
      throwing,
      new ManualWorkflowClock(0),
      limiter
    )))
    assertPermitFree(limiter)
    // Four free-permit checks, the failing call and the throwing call.
    assertEquals(limiter.stats.permitsGranted, 6L)
  }

  test("permits are released when the invocation is cancelled (interrupted)") {
    val limiter = new ModelCallLimiter(1, _ => ())
    val never = new CountDownLatch(1)
    val model = new GatedModel(never)
    val pool = Executors.newSingleThreadExecutor()
    try {
      val running = pool.submit(new Callable[Either[StructuredFailure, Structured[ujson.Value]]] {
        def call() = ModelCallLimitSuite.this.call(new StructuredCaller(
          model,
          new ManualWorkflowClock(0),
          limiter
        ))
      })
      eventually("the invocation holds the permit")(model.inFlight.get() == 1 &&
        limiter.inFlight == 1)
      running.cancel(true)
      eventually("the cancelled invocation ended")(model.inFlight.get() == 0)
      eventually("the permit was released")(limiter.inFlight == 0)
      assertPermitFree(limiter)
    } finally { pool.shutdownNow(); () }
  }

  test("a caller interrupted while waiting gets no permit and leaks none") {
    val limiter = new ModelCallLimiter(1, _ => ())
    val (release, threads) = holdPermits(limiter, 1)
    val model = new ModelClient { def complete(r: ModelRequest) = reply(Valid) }
    val pool = Executors.newSingleThreadExecutor()
    try {
      val waiting = pool.submit(new Callable[Either[StructuredFailure, Structured[ujson.Value]]] {
        def call() = ModelCallLimitSuite.this.call(new StructuredCaller(
          model,
          new ManualWorkflowClock(0),
          limiter
        ))
      })
      eventually("one waiter")(limiter.waiting == 1)
      waiting.cancel(true)
      eventually("the waiter left")(limiter.waiting == 0)
      intercept[java.util.concurrent.CancellationException](waiting.get())
      release.countDown(); threads.foreach(_.join(10000))
      assertPermitFree(limiter)
      assertEquals(limiter.stats.permitsGranted, 2L) // the holder and the check, not the waiter
    } finally { pool.shutdownNow(); () }
  }

  test("an interrupt while waiting propagates as InterruptedException and is counted") {
    val events = new Events
    val limiter = new ModelCallLimiter(1, events.sink)
    val (release, threads) = holdPermits(limiter, 1)
    val model = new ModelClient { def complete(r: ModelRequest) = reply(Valid) }
    val caught = new java.util.concurrent.atomic.AtomicReference[Throwable](null)
    val t = new Thread(() =>
      try { call(new StructuredCaller(model, new ManualWorkflowClock(0), limiter)); () }
      catch { case e: Throwable => caught.set(e) }
    )
    t.start()
    eventually("one waiter")(limiter.waiting == 1)
    t.interrupt(); t.join(10000)
    release.countDown(); threads.foreach(_.join(10000))
    assert(caught.get().isInstanceOf[InterruptedException], String.valueOf(caught.get()))
    // Every wait ends in exactly one recorded outcome.
    val s = limiter.stats
    assertEquals(s.waits, 1L)
    assertEquals(s.interrupted, 1L)
    assertEquals((s.waitsGranted, s.timeouts), (0L, 0L))
    assertEquals(s.waits, s.waitsGranted + s.timeouts + s.interrupted)
    assertEquals(events.all.map(_.outcome), Vector(ModelCallLimiter.Interrupted))
    assertPermitFree(limiter)
  }

  test("wait events and their log line carry numbers and a fixed outcome only") {
    val e = ModelCallLimiter.WaitEvent(ModelCallLimiter.TimedOut, 150L, Some(150L), 8, 8, 3L, 1L)
    val json = ujson.read(e.json).obj
    assertEquals(
      json.keySet.toSet,
      Set(
        "event",
        "policy",
        "outcome",
        "waitedMs",
        "maxWaitMs",
        "maxConcurrentLlmCalls",
        "inFlight",
        "waitsTotal",
        "timeoutsTotal"
      )
    )
    assertEquals(json("event").str, "model-permit-wait")
    assertEquals(json("policy").str, ModelCallLimiter.Version)
    assertEquals(json("outcome").str, "TIMED_OUT")
    assertEquals(json("waitedMs").num, 150.0)
    assertEquals(json("maxConcurrentLlmCalls").num, 8.0)
    assert(!e.json.contains(Marker))
    // The events of a real wait never carry the request text either.
    val (_, _, events) = concurrentPeak(limit = 1, callers = 3)
    assert(events.all.nonEmpty)
    assert(events.all.forall(ev => !ev.json.contains(Marker) && !ev.json.contains("model-x")))
  }

  test("a throwing event sink never breaks a call") {
    val limiter = new ModelCallLimiter(1, _ => throw new IllegalStateException("sink broke"))
    val (release, threads) = holdPermits(limiter, 1)
    val model = new ModelClient { def complete(r: ModelRequest) = reply(Valid) }
    val out =
      call(new StructuredCaller(model, new ManualWorkflowClock(0), limiter), () => Some(50L))
    release.countDown(); threads.foreach(_.join(10000))
    assertEquals(out.left.map(_.code), Left(AbstentionReason.DeadlineExceeded))
    assertPermitFree(limiter)
  }

  test("a fatal event sink after a granted wait propagates and keeps no permit") {
    val limiter =
      new ModelCallLimiter(
        1,
        e => if (e.outcome == ModelCallLimiter.Acquired) throw new InterruptedException("sink")
      )
    val (release, threads) = holdPermits(limiter, 1)
    val calls = new AtomicInteger(0)
    val model = new ModelClient {
      def complete(r: ModelRequest) = { calls.incrementAndGet(); reply(Valid) }
    }
    val caught = new java.util.concurrent.atomic.AtomicReference[Throwable](null)
    val t = new Thread(() =>
      try { call(new StructuredCaller(model, new ManualWorkflowClock(0), limiter)); () }
      catch { case e: Throwable => caught.set(e) }
    )
    t.start()
    eventually("one waiter")(limiter.waiting == 1)
    release.countDown(); threads.foreach(_.join(10000)); t.join(10000)
    assert(caught.get().isInstanceOf[InterruptedException], String.valueOf(caught.get()))
    assertEquals(calls.get(), 0)
    assertPermitFree(limiter)
  }

  test("the limit must be at least 1, in the limiter and in the configuration contract") {
    intercept[IllegalArgumentException](new ModelCallLimiter(0, _ => ()))
    intercept[IllegalArgumentException](new ModelCallLimiter(-1, _ => ()))
    for (bad <- Vector("0", "-2"))
      intercept[Throwable](WorkflowHarness.scholarChainConfig("maxConcurrentLlmCalls" -> bad))
    assertEquals(WorkflowHarness.config("maxConcurrentLlmCalls" -> "1").maxConcurrentModelCalls, 1)
    assertEquals(WorkflowHarness.config().maxConcurrentModelCalls, 8)
  }

  private val pathQuestion = "What is the shortest path between Bruno Okafor and Esther Nakamura?"

  test(
    "the workflow owns one limiter sized by operations.maxConcurrentLlmCalls and synthesis uses it"
  ) {
    val model = new EchoModel()
    val b =
      WorkflowHarness.build(model, cfg = WorkflowHarness.config("maxConcurrentLlmCalls" -> "5"))
    assertEquals(b.workflow.modelCallLimiter.maxConcurrent, 5)
    assert(b.workflow.stageVersions.contains(ModelCallLimiter.Version))
    val r = b.workflow.run(WorkflowHarness.queryId(), pathQuestion, WorkflowHarness.Principal)
      .fold(e => fail(s"${e.code}: ${e.message}"), identity)
    assert(!r.answer.abstained, r.answer.summary)
    assertEquals(b.workflow.modelCallLimiter.stats.permitsGranted, model.requests.size.toLong)
    assert(model.requests.nonEmpty)
    assert(r.audit.stageVersions.contains(ModelCallLimiter.Version), r.audit.stageVersions)
  }

  test(
    "a workflow whose permits are all taken until its deadline abstains with DEADLINE_EXCEEDED"
  ) {
    val model = new EchoModel()
    val cfg =
      WorkflowHarness.config("maxConcurrentLlmCalls" -> "2", "synchronousDeadlineMs" -> "300")
    val b = WorkflowHarness.build(model, cfg = cfg)
    val limiter = b.workflow.modelCallLimiter
    val (release, threads) = holdPermits(limiter, 2)
    val r =
      try
        b.workflow.run(WorkflowHarness.queryId(), pathQuestion, WorkflowHarness.Principal)
          .fold(e => fail(s"${e.code}: ${e.message}"), identity)
      finally { release.countDown(); threads.foreach(_.join(10000)) }
    assert(r.answer.abstained)
    val a = r.abstention.getOrElse(fail("no abstention"))
    assertEquals(a.code, AbstentionReason.DeadlineExceeded)
    assertEquals(a.stage, AnswerSynthesisAgent.Stage)
    assertEquals(a.modelAttempts, 0)
    assert(a.retriesStoppedByDeadline)
    assertEquals(model.requests.size, 0)
    assertEquals(limiter.stats.timeouts, 1L)
    assert(r.audit.issues.exists(i => i.code == AbstentionReason.DeadlineExceeded), r.audit.issues)
    assert(r.answer.summary.contains("no model permit"), r.answer.summary)
    assertEquals(r.writes.audit, scholarchain.storage.dynamodb.WriteOutcome.Created)
  }
}
