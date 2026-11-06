package scholarchain.services.routes

import java.util.concurrent.{
  Callable, CountDownLatch, CyclicBarrier, ExecutorCompletionService, Executors, TimeUnit
}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}

import scholarchain.core.ids.IdempotencyRecordId
import scholarchain.core.model.{
  IdempotencyRecord, IdempotencyState, IdempotentOperation, QueryJobState
}
import scholarchain.rag.workflow.WorkflowError
import scholarchain.services.ServiceFixtures.*
import scholarchain.services.app.{IdempotencyKeys, QuerySettings, Stamps}
import scholarchain.services.http.ApiResponse
import scholarchain.services.worker.JobOutcome
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{Item, LogicalTable}

/**
 * Finding 3b: a stale IN_PROGRESS SYNC record (its holder's request ended without completing it) is
 * taken over single-flight through storage's `takeOver` compare-and-swap. Every test here fails on
 * the old behaviour, which re-ran the workflow under the stale record without any write.
 */
class IdempotencyTakeOverSuite extends munit.FunSuite {

  private val Wait = 20L

  /** A 30 s request bound, so requests held on latches never reach their time limit. */
  private val Wide = QuerySettings(200, 2000L, 100L, 30000L, 1000L, 86400L)
  private val Body = """{"question":"q","constraints":{"timeoutMs":30000}}"""

  private def code(r: ApiResponse): String = json(r)("error")("code").str

  private def recordId(key: String): String =
    IdempotencyRecordId.of(Operator, IdempotentOperation.PostQuery, IdempotencyKeys.keyHash(key))
      .toOption.get

  private def record(w: QueryWorld, key: String): IdempotencyRecord =
    w.jobs.idempotency.get(recordId(key)).toOption.flatten.get

  private def window(w: QueryWorld): Long = w.service.inProgressWindowMs

  /** A keyed request whose workflow failed: its record stays IN_PROGRESS. */
  private def failedOriginal(w: QueryWorld, key: String, body: String = Body): IdempotencyRecord = {
    w.engine.failWith = Some(WorkflowError.AuditFailed("audit: TRANSIENT"))
    assertEquals(w.post(body, Map("idempotency-key" -> key)).status, 502)
    w.engine.failWith = None
    val r = record(w, key)
    assertEquals(r.state, IdempotencyState.InProgress)
    r
  }

  /** A takeover write: the stale record's query ID, IN_PROGRESS (a fresh claim has a new ID). */
  private def isTakeOver(t: LogicalTable, item: Item.Item, stale: IdempotencyRecord): Boolean =
    t == LogicalTable.Idempotency &&
      idempotencyOf(item).exists(r =>
        r.state == IdempotencyState.InProgress && r.queryId == stale.queryId
      )

  private def call(f: => ApiResponse): Callable[ApiResponse] = new Callable[ApiResponse] {
    def call(): ApiResponse = f
  }

  test(
    "two concurrent same-key retries after the window run the workflow exactly once: the loser gets 409, then the replay"
  ) {
    val w = new QueryWorld(settings = Wide, threshold = 100)
    val pool = Executors.newFixedThreadPool(2)
    try
      (1 to 10).foreach { round =>
        val key = s"race-key-$round"
        val headers = Map("idempotency-key" -> key)
        val stale = failedOriginal(w, key)
        w.clock.advance(window(w))
        val runsBefore = w.engine.calls.get()
        // Both takeover writes wait for each other, so both retries read the same stale record and
        // propose the same next record (one manual clock): only the compare-and-swap can tell them
        // apart. The winner is then held in its workflow until the loser has answered.
        val barrier = new CyclicBarrier(2)
        val release = new CountDownLatch(1)
        w.jobs.slow.around = (t, item, proceed) => {
          if (isTakeOver(t, item, stale)) { val _ = barrier.await(Wait, TimeUnit.SECONDS) }
          proceed()
        }
        w.engine.onStage = st =>
          if (st == "audit") { val _ = release.await(Wait, TimeUnit.SECONDS) }
        val done = new ExecutorCompletionService[ApiResponse](pool)
        (1 to 2).foreach(_ => done.submit(call(w.post(Body, headers))))
        try {
          val first = done.poll(Wait, TimeUnit.SECONDS)
          assert(
            first != null,
            s"round $round: one retry answers while the other runs the workflow"
          )
          val loser = first.get()
          assertEquals(loser.status, 409, loser.body)
          assertEquals(code(loser), "IDEMPOTENCY_IN_PROGRESS")
          assertEquals(json(loser)("error")("retryable").bool, true)
          val held = record(w, key)
          assertEquals(held.state, IdempotencyState.InProgress)
          assertEquals(held.createdAt, Stamps.now(w.clock), "the winner's takeover is stored")
          release.countDown()
          val winner = done.poll(Wait, TimeUnit.SECONDS).get()
          assertEquals(winner.status, 200, winner.body)
          assertEquals(
            json(winner)("queryId").str,
            stale.queryId,
            "rerun under the original query ID"
          )
        } finally release.countDown()
        assertEquals(w.engine.calls.get() - runsBefore, 1, s"round $round: the workflow ran once")
        val completed = record(w, key)
        assertEquals(completed.state, IdempotencyState.Completed)
        assertEquals(completed.createdAt, Stamps.now(w.clock), "the taken record was completed")
        w.jobs.slow.around = (_, _, proceed) => proceed()
        w.engine.onStage = _ => ()
        val replay = w.post(Body, headers)
        assertEquals(replay.status, 200)
        assertEquals(header(replay, "Idempotent-Replayed"), Some("true"))
        assertEquals(json(replay)("queryId").str, stale.queryId)
        assertEquals(w.engine.calls.get() - runsBefore, 1)
      }
    finally { val _ = pool.shutdownNow() }
  }

  test(
    "a loser that finds the taken record already completed replays its answer without running the workflow"
  ) {
    val w = new QueryWorld(settings = Wide, threshold = 100)
    val key = "lost-then-completed"
    val stale = failedOriginal(w, key)
    w.clock.advance(window(w))
    // Between this request's read of the stale record and its takeover write, another request
    // takes the record over, runs, and completes it.
    val once = new AtomicBoolean(false)
    w.jobs.slow.around = (t, item, proceed) => {
      if (isTakeOver(t, item, stale) && once.compareAndSet(false, true)) {
        val other = stale.copy(createdAt = Stamps.now(w.clock))
        assertEquals(
          w.jobs.idempotency.takeOver(stale, other),
          Right(scholarchain.storage.dynamodb.ClaimOutcome.Claimed)
        )
        val _ =
          w.engine.answer(
            stale.queryId,
            "q",
            Operator,
            scholarchain.rag.workflow.StageListener.NoOp
          )
        val _ = w.jobs.idempotency.complete(other, None).toOption.get
      }
      proceed()
    }
    val r = w.post(Body, Map("idempotency-key" -> key))
    assertEquals(r.status, 200, r.body)
    assertEquals(header(r, "Idempotent-Replayed"), Some("true"))
    assertEquals(json(r)("queryId").str, stale.queryId)
    assertEquals(
      w.engine.calls.get(),
      2,
      "the original and the other request; this one did not run"
    )
  }

  test(
    "the old holder's completion after being taken over does not overwrite the new holder's record"
  ) {
    val w = new QueryWorld(settings = Wide, threshold = 100)
    val key = "old-holder"
    val headers = Map("idempotency-key" -> key)
    val entered = Vector.fill(2)(new CountDownLatch(1))
    val release = Vector.fill(2)(new CountDownLatch(1))
    val n = new AtomicInteger(0)
    w.engine.onStage = st =>
      if (st == "audit") {
        val i = n.getAndIncrement()
        entered(i).countDown()
        val _ = release(i).await(Wait, TimeUnit.SECONDS)
      }
    val pool = Executors.newFixedThreadPool(2)
    try {
      // A: the original holder, still running (it lost its time, e.g. a stalled thread).
      val a = pool.submit(call(w.post(Body, headers)))
      assert(entered(0).await(Wait, TimeUnit.SECONDS))
      val original = record(w, key)
      w.clock.advance(window(w))
      // B: a retry after the window takes the record over and runs.
      val b = pool.submit(call(w.post(Body, headers)))
      assert(entered(1).await(Wait, TimeUnit.SECONDS))
      val taken = record(w, key)
      assertEquals(taken, original.copy(createdAt = Stamps.now(w.clock)), "B holds the record")
      // A finishes first; its completion of the record it claimed is refused.
      release(0).countDown()
      assertEquals(a.get(Wait, TimeUnit.SECONDS).status, 200)
      assertEquals(record(w, key), taken, "A's completion did not overwrite B's record")
      release(1).countDown()
      val rb = b.get(Wait, TimeUnit.SECONDS)
      assertEquals(rb.status, 200, rb.body)
      assertEquals(json(rb)("queryId").str, original.queryId)
      assertEquals(record(w, key), taken.copy(state = IdempotencyState.Completed))
      assertEquals(w.engine.calls.get(), 2)
    } finally {
      release.foreach(_.countDown())
      val _ = pool.shutdownNow()
    }
  }

  test(
    "a takeover that finds the record expired in the meantime claims the key afresh: a new query ID, one run"
  ) {
    val w = new QueryWorld(settings = Wide, threshold = 100)
    val key = "expired-during-takeover"
    val stale = failedOriginal(w, key)
    w.clock.advance(window(w))
    // The record expires between this request's read and its takeover write: the write fails its
    // condition and the re-read finds the record expired (storage answers NOT_FOUND).
    val once = new AtomicBoolean(false)
    w.jobs.slow.around = (t, item, proceed) =>
      if (isTakeOver(t, item, stale) && once.compareAndSet(false, true)) {
        w.clock.advance(w.settings.idempotencyTtlSeconds * 1000L)
        Left(StorageError.ConditionFailed("Idempotency: the record expired"))
      } else proceed()
    val r = w.post(Body, Map("idempotency-key" -> key))
    assertEquals(r.status, 200, r.body)
    assert(once.get(), "the takeover was attempted")
    val fresh = json(r)("queryId").str
    assertNotEquals(fresh, stale.queryId, "a fresh claim is a new request")
    assertEquals(header(r, "Idempotent-Replayed"), None)
    assertEquals(w.engine.calls.get(), 2)
    val now = record(w, key)
    assertEquals((now.state, now.queryId), (IdempotencyState.Completed, fresh))
  }

  test(
    "a stale record with less than the in-progress window of life left is not taken over: 409 until it expires, then a fresh claim"
  ) {
    val w = new QueryWorld(settings = Wide, threshold = 100)
    val key = "near-expiry"
    val stale = failedOriginal(w, key)
    val lifeMs = w.settings.idempotencyTtlSeconds * 1000L
    // Stale (far past the window) with window - 1 ms of life left: a takeover's run could outlive
    // the record, and a fresh claim after its expiry would run the workflow a second time.
    w.clock.advance(lifeMs - window(w) + 1L)
    val r = w.post(Body, Map("idempotency-key" -> key))
    assertEquals(r.status, 409, r.body)
    assertEquals(code(r), "IDEMPOTENCY_IN_PROGRESS")
    assertEquals(record(w, key), stale, "the record is untouched")
    assertEquals(w.engine.calls.get(), 1)
    w.clock.advance(window(w))
    val after = w.post(Body, Map("idempotency-key" -> key))
    assertEquals(after.status, 200, after.body)
    assertNotEquals(json(after)("queryId").str, stale.queryId)
    assertEquals(w.engine.calls.get(), 2)
    // Exactly the window of life left is enough for a takeover.
    val edge = new QueryWorld(settings = Wide, threshold = 100)
    val edgeStale = failedOriginal(edge, key)
    edge.clock.advance(lifeMs - window(edge))
    val taken = edge.post(Body, Map("idempotency-key" -> key))
    assertEquals(taken.status, 200, taken.body)
    assertEquals(json(taken)("queryId").str, edgeStale.queryId)
  }

  test(
    "the whole-request budget bounds the takeover: a slow takeover leaves no time for the workflow"
  ) {
    val w = new QueryWorld(settings = Wide, threshold = 100)
    val key = "slow-takeover"
    val stale = failedOriginal(w, key)
    w.clock.advance(window(w))
    // The takeover write "spends" the whole request budget on the request's monotonic clock.
    val once = new AtomicBoolean(false)
    w.jobs.slow.around = (t, item, proceed) => {
      if (isTakeOver(t, item, stale) && once.compareAndSet(false, true))
        w.mono.advanceMs(w.settings.maxTimeoutMs)
      proceed()
    }
    val r = w.post(Body, Map("idempotency-key" -> key))
    assertEquals(r.status, 504, r.body)
    assertEquals(code(r), "TIMEOUT")
    assert(once.get(), "the takeover was written")
    assertEquals(w.engine.calls.get(), 1, "no time remained for the workflow")
    val held = record(w, key)
    assertEquals(held, stale.copy(createdAt = Stamps.now(w.clock)), "this request took it over")
    w.jobs.slow.around = (_, _, proceed) => proceed()
    val retry = w.post(Body, Map("idempotency-key" -> key))
    assertEquals(retry.status, 409, "the takeover starts a new in-progress window")
  }

  test("no takeover is written once the request budget is used up before it") {
    val w = new QueryWorld(settings = Wide, threshold = 100)
    val key = "budget-before-takeover"
    val stale = failedOriginal(w, key)
    w.clock.advance(window(w))
    // The stored-answer read (just before the takeover) "spends" what remains of the budget.
    w.engine.onStored = () => w.mono.advanceMs(w.settings.maxTimeoutMs)
    val r = w.post(Body, Map("idempotency-key" -> key))
    assertEquals(r.status, 504, r.body)
    assertEquals(code(r), "TIMEOUT")
    assertEquals(record(w, key), stale, "no takeover was written")
    assertEquals(w.engine.calls.get(), 1)
  }

  test(
    "ASYNC keyed records need no takeover: concurrent same-key retries of an unfinished submission make one job, run once"
  ) {
    // An ASYNC request holds nothing while it runs: each step (put-if-absent job create under the
    // record's job ID, enqueue, complete) is idempotent and the worker's conditional ledger
    // transitions decide who runs the job, so concurrent retries simply finish the submission.
    val a = new AsyncWorld
    val key = Map("idempotency-key" -> "async-race")
    val body = """{"question":"q","mode":"ASYNC"}"""
    a.jobs.mq.injectFailures(StorageError.Transient("send failed"))
    assertEquals(a.query.post(body, key).status, 502)
    assertEquals(a.jobs.messages.size, 0)
    val barrier = new CyclicBarrier(2)
    a.jobs.slow.around = (t, item, proceed) => {
      if (t == LogicalTable.QueryJob && jobOf(item).exists(_.state == QueryJobState.Queued)) {
        val _ = barrier.await(Wait, TimeUnit.SECONDS)
      }
      proceed()
    }
    val pool = Executors.newFixedThreadPool(2)
    val responses =
      try {
        val fs = (1 to 2).map(_ => pool.submit(call(a.query.post(body, key))))
        fs.map(_.get(Wait, TimeUnit.SECONDS))
      } finally { val _ = pool.shutdownNow() }
    a.jobs.slow.around = (_, _, proceed) => proceed()
    responses.foreach(r => assertEquals(r.status, 202, r.body))
    assertEquals(responses.map(r => json(r)("jobId").str).toSet, Set("job-route-0001"))
    assert(a.jobs.messages.nonEmpty && a.jobs.messages.size <= 2, a.jobs.messages.toString)
    val outcomes = a.poll()
    assertEquals(outcomes.count(_ == JobOutcome.Succeeded("job-route-0001")), 1, outcomes.toString)
    a.clock.advance(361000L)
    val late = a.poll()
    assert(
      late.forall(_ == JobOutcome.Skipped("job-route-0001", "ALREADY_FINISHED")),
      late.toString
    )
    assertEquals(a.engine.calls.get(), 1, "the workflow ran once")
  }
}
