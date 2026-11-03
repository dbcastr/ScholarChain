package scholarchain.storage.common

import scholarchain.storage.StorageFixtures.{FakeClock, RecordingSleeper}

class RetryBatchingSuite extends munit.FunSuite {

  private def setup(maxAttempts: Int, maxElapsed: Long, jitter: Double) = {
    val clock = new FakeClock(0L)
    val sleeper = new RecordingSleeper(clock)
    val policy = RetryPolicy.of(maxAttempts, 100L, 1000L, maxElapsed).toOption.get
    (new Retrier(policy, clock, sleeper, () => jitter), sleeper)
  }

  test("transient failures are retried with capped exponential full-jitter backoff") {
    val (retrier, sleeper) = setup(5, 100000L, 0.5)
    var calls = 0
    val out = retrier.run { _ =>
      calls += 1
      if (calls < 4) Left(StorageError.Throttled("slow down")) else Right("ok")
    }
    assertEquals(out.result, Right("ok"))
    assertEquals(out.attempts, 4)
    // ceilings 100, 200, 400 times jitter 0.5
    assertEquals(out.delaysMs, Vector(50L, 100L, 200L))
    assertEquals(sleeper.slept.toVector, Vector(50L, 100L, 200L))
  }

  test("backoff ceiling is capped at maxDelayMs") {
    val policy = RetryPolicy.of(10, 100L, 1000L, 100000L).toOption.get
    assertEquals(
      (1 to 8).map(policy.ceilingMs).toVector,
      Vector(0L, 100L, 200L, 400L, 800L, 1000L, 1000L, 1000L)
    )
  }

  test("non-retryable errors fail on the first attempt") {
    val (retrier, sleeper) = setup(5, 100000L, 0.5)
    var calls = 0
    val out = retrier.run[Unit] { _ => calls += 1; Left(StorageError.ConditionFailed("exists")) }
    assertEquals(calls, 1)
    assertEquals(out.result, Left(StorageError.ConditionFailed("exists")))
    assert(sleeper.slept.isEmpty)
  }

  test("retries stop at maxAttempts and return the last error") {
    val (retrier, _) = setup(3, 100000L, 0.9)
    var calls = 0
    val out = retrier.run[Unit] { n => calls += 1; Left(StorageError.Transient(s"attempt $n")) }
    assertEquals(calls, 3)
    assertEquals(out.result, Left(StorageError.Transient("attempt 3")))
  }

  test("retries stop when the elapsed-time budget would be exceeded") {
    val (retrier, _) = setup(10, 250L, 0.99)
    var calls = 0
    val out = retrier.run[Unit] { _ => calls += 1; Left(StorageError.Throttled("x")) }
    // delays 99 then 198 would make 297 > 250, so only one wait happens
    assertEquals(calls, 2)
    assertEquals(out.delaysMs, Vector(99L))
  }

  test("retry policy rejects values outside its hard caps") {
    assert(RetryPolicy.of(0, 10, 100, 1000).isLeft)
    assert(RetryPolicy.of(RetryPolicy.MaxAttemptsCap + 1, 10, 100, 1000).isLeft)
    assert(RetryPolicy.of(3, 200, 100, 1000).isLeft)
    assert(RetryPolicy.of(3, 10, RetryPolicy.MaxDelayCapMs + 1, 1000).isLeft)
    assert(RetryPolicy.of(3, 10, 100, RetryPolicy.MaxElapsedCapMs + 1).isLeft)
  }

  test("batches respect the item count and byte budget and keep order") {
    val items = (1 to 10).toVector
    val out = Batching.group(items.iterator, 3, 1000L)(_ => 10L).toVector
    assertEquals(
      out.collect { case Batched.Batch(xs, _) => xs },
      Vector(Vector(1, 2, 3), Vector(4, 5, 6), Vector(7, 8, 9), Vector(10))
    )
    val byBytes = Batching.group(items.iterator, 100, 25L)(_ => 10L).toVector
    assert(byBytes.forall { case Batched.Batch(xs, b) => xs.size <= 2 && b <= 25; case _ => false })
    assertEquals(byBytes.collect { case Batched.Batch(xs, _) => xs }.flatten, items)
  }

  test("an item larger than the byte budget is emitted as Oversize in its position") {
    val out =
      Batching.group(Vector(1, 2, 99, 3).iterator, 10, 50L)(i => if (i == 99) 51L else 10L).toVector
    assertEquals(
      out,
      Vector(
        Batched.Batch(Vector(1, 2), 20L),
        Batched.Oversize(99, 51L),
        Batched.Batch(Vector(3), 10L)
      )
    )
  }

  test("rejected records serialize to sorted-code JSON Lines") {
    val r =
      RejectedRecord.of("neptune", "graph-nodes", "k1", Vector("B", "A", "B"), "d", None, None)
    assertEquals(r.codes, Vector("A", "B"))
    val jl = RejectedRecord.toJsonLines(Vector(r, r))
    assertEquals(jl.split("\n").length, 2)
    assertEquals(upickle.default.read[RejectedRecord](jl.split("\n")(0)), r)
  }
}
