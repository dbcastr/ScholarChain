package scholarchain.services.resilience

import java.util.concurrent.{CountDownLatch, TimeUnit}

import scholarchain.services.http.{ApiError, ErrorCode}
import scholarchain.services.ops.Metrics
import scholarchain.services.resilience.Downstream.Fault

class ResilienceSuite extends munit.FunSuite {

  private final class ManualClock(var now: Long = 1000L) { def apply(): Long = now }

  test("the breaker opens after the threshold, half-opens after openMs, and closes on success") {
    val clock = new ManualClock
    val b = new CircuitBreaker("dep", BreakerPolicy.of(3, 1000L, 1).toOption.get, () => clock())
    assert(b.tryAcquire()); b.onFailure()
    assert(b.tryAcquire()); b.onFailure()
    assertEquals(b.state, BreakerState.Closed)
    assert(b.tryAcquire()); b.onFailure()
    assertEquals(b.state, BreakerState.Open)
    assert(!b.tryAcquire())
    clock.now += 999L
    assert(!b.tryAcquire())
    clock.now += 1L
    assertEquals(b.state, BreakerState.HalfOpen)
    assert(b.tryAcquire(), "one trial call")
    assert(!b.tryAcquire(), "no second trial while the first is running")
    b.onSuccess()
    assertEquals(b.state, BreakerState.Closed)
  }

  test("a failed half-open trial re-opens the breaker; a success resets the failure count") {
    val clock = new ManualClock
    val b = new CircuitBreaker("dep", BreakerPolicy.of(2, 500L, 1).toOption.get, () => clock())
    b.onFailure(); b.onSuccess(); b.onFailure()
    assertEquals(b.state, BreakerState.Closed, "failures must be consecutive")
    b.onFailure()
    assertEquals(b.state, BreakerState.Open)
    clock.now += 500L
    assert(b.tryAcquire())
    b.onFailure()
    assertEquals(b.state, BreakerState.Open)
  }

  test("breaker policies are bounded") {
    assert(BreakerPolicy.of(0, 1000L, 1).isLeft)
    assert(BreakerPolicy.of(101, 1000L, 1).isLeft)
    assert(BreakerPolicy.of(5, 99L, 1).isLeft)
    assert(BreakerPolicy.of(5, 600001L, 1).isLeft)
    assert(BreakerPolicy.of(5, 1000L, 0).isLeft)
    assert(BreakerPolicy.of(5, 1000L, 11).isLeft)
  }

  /** Blocks until interrupted (a task that can only end by its time limit). */
  private def blockUntilInterrupted(): Unit = new CountDownLatch(1).await()

  test("the bulkhead times out slow work and rejects work beyond its capacity") {
    val bh = new Bulkhead("t", 1, 0)
    assertEquals(bh.run(1000L)(41 + 1), Right(42))
    // Before: the next call could be Rejected while the pool thread that ran the first call was
    // still on its way back to the hand-off queue.
    assertEquals(bh.run(50L)(blockUntilInterrupted()), Left(BulkheadFailure.TimedOut))
    bh.shutdown()
    val full = new Bulkhead("full", 1, 0)
    val release = new CountDownLatch(1)
    val started = new CountDownLatch(1)
    val t = new Thread(() => {
      val _ = full.run(5000L) { started.countDown(); release.await(5, TimeUnit.SECONDS) }
    })
    t.start()
    assert(started.await(5, TimeUnit.SECONDS))
    assertEquals(full.run(1000L)(1), Left(BulkheadFailure.Rejected))
    release.countDown()
    t.join(5000L)
    full.shutdown()
    val failing = new Bulkhead("failing", 1, 1)
    assert(failing.run(1000L)(throw new IllegalStateException("x")) match {
      case Left(BulkheadFailure.Failed(c)) => c == "java.lang.IllegalStateException"
      case _ => false
    })
    failing.shutdown()
  }

  test(
    "downstream maps open breakers, overload, timeouts, exceptions, and faults to typed errors"
  ) {
    val metrics = new Metrics("t")
    val clock = new ManualClock
    val breaker =
      new CircuitBreaker("dep", BreakerPolicy.of(2, 1000L, 1).toOption.get, () => clock())
    val d = new Downstream("dep", breaker, new Bulkhead("dep", 1, 4), metrics)
    def ok(x: Int): Either[Fault, Int] = Right(x)
    assertEquals(d.call(1000L)(1)(ok), Right(1))
    val client = d.call(1000L)(0)(_ => Left(Fault.Client(ApiError.notFound("nope"))))
    assertEquals(client.left.map(_.code), Left(ErrorCode.NotFound))
    assertEquals(breaker.state, BreakerState.Closed, "client faults do not trip the breaker")
    val timeout = d.call(30L)(blockUntilInterrupted())(_ => Right(()))
    assertEquals(timeout.left.map(_.code), Left(ErrorCode.Timeout))
    val boom = d.call(1000L)(throw new RuntimeException("secret"))(_ => Right(()))
    assertEquals(boom.left.map(_.code), Left(ErrorCode.Internal))
    assert(!boom.left.toOption.get.message.contains("secret"))
    assertEquals(breaker.state, BreakerState.Open)
    var ran = false
    val open = d.call(1000L) { ran = true; 1 }(ok)
    assertEquals(open.left.map(_.code), Left(ErrorCode.CircuitOpen))
    assert(!ran, "an open breaker does not call the dependency")
    assertEquals(metrics.dependencyCount("dep", "CIRCUIT_OPEN"), 1L)
    assertEquals(metrics.dependencyCount("dep", "TIMEOUT"), 1L)
    clock.now += 1000L
    val dep =
      d.call(1000L)(0)(_ => Left(Fault.Dependency(ApiError(ErrorCode.DependencyFailed, "x"))))
    assertEquals(dep.left.map(_.code), Left(ErrorCode.DependencyFailed))
    assertEquals(breaker.state, BreakerState.Open, "a failed trial re-opens")
  }

  test("a call rejected by a full bulkhead returns its half-open trial slot") {
    val clock = new ManualClock
    val breaker =
      new CircuitBreaker("dep", BreakerPolicy.of(1, 1000L, 1).toOption.get, () => clock())
    val bulkhead = new Bulkhead("dep-full", 1, 0)
    val d = new Downstream("dep", breaker, bulkhead, new Metrics("t"))
    breaker.onFailure()
    clock.now += 1000L
    assertEquals(breaker.state, BreakerState.HalfOpen)
    val release = new CountDownLatch(1)
    val started = new CountDownLatch(1)
    val t = new Thread(() => {
      val _ = bulkhead.run(5000L) { started.countDown(); release.await(5, TimeUnit.SECONDS) }
    })
    t.start()
    assert(started.await(5, TimeUnit.SECONDS))
    val rejected = d.call(1000L)(1)(x => Right(x))
    assertEquals(rejected.left.map(_.code), Left(ErrorCode.Overloaded))
    release.countDown()
    t.join(5000L)
    assert(breaker.tryAcquire(), "the trial slot is available again")
    bulkhead.shutdown()
  }

  test(
    "a call made after the previous call returned is never rejected by a full-capacity bulkhead"
  ) {
    // Capacity 1, no queue: every call is made only after the previous one returned its value, so
    // the bulkhead is never over capacity. Before: the pool admitted a call only when its single
    // thread was already back at the hand-off queue, so some of these calls were Rejected (seen
    // as 503 OVERLOADED, or WORKER_FAILED in the query worker) whenever that thread was slower to
    // get back than the caller.
    val bh = new Bulkhead("sequential", 1, 0)
    try {
      val rejected = (1 to 20000).count(i => bh.run(1000L)(i) != Right(i))
      assertEquals(rejected, 0)
      assertEquals(bh.available, 1, "every slot is free once its call has returned")
    } finally bh.shutdown()
  }

  test(
    "a call that times out while still waiting for a worker gives its slot back and never runs"
  ) {
    val bh = new Bulkhead("queued", 1, 1)
    val release = new CountDownLatch(1)
    val started = new CountDownLatch(1)
    val t = new Thread(() => {
      val _ = bh.run(10000L) { started.countDown(); release.await(10, TimeUnit.SECONDS) }
    })
    t.start()
    try {
      assert(started.await(10, TimeUnit.SECONDS))
      assertEquals(bh.available, 1, "the running call holds one of the two slots")
      val ran = new java.util.concurrent.atomic.AtomicBoolean(false)
      assertEquals(bh.run(20L)(ran.set(true)), Left(BulkheadFailure.TimedOut))
      assertEquals(bh.available, 1, "the abandoned call's slot is back at once")
      release.countDown()
      t.join(10000L)
      assertEquals(bh.run(1000L)(7), Right(7))
      assertEquals(bh.available, 2)
      assert(!ran.get(), "an abandoned call never starts later")
    } finally {
      release.countDown()
      bh.shutdown()
    }
  }
}
