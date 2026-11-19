package scholarchain.services.worker

import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}

import scholarchain.core.ids.ContentHash
import scholarchain.core.model.{QueryJob, QueryJobMessage, QueryJobState}
import scholarchain.rag.workflow.{NotServable, WorkflowError}
import scholarchain.services.ServiceFixtures.*
import scholarchain.services.app.Stamps
import scholarchain.services.runtime.WorkerRunner
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.LogicalTable
import scholarchain.storage.queue.{
  MessageQueue, OutgoingMessage, QueryJobQueue, QueueAttributes, ReceivedMessage
}

class QueryWorkerSuite extends munit.FunSuite {

  private def job(w: AsyncWorld, jobId: String): QueryJob =
    w.jobs.ledger.get(jobId).toOption.flatten.get

  private def messages(w: AsyncWorld): Vector[QueryJobMessage] =
    w.jobs.messages.map(m => upickle.default.read[QueryJobMessage](m._2))

  /** Makes every in-flight message visible again (SQS redelivery after the visibility timeout). */
  private def redeliver(w: AsyncWorld): Unit = w.clock.advance(361000L)

  private def dlq(w: AsyncWorld): Vector[(String, String, Int)] = w.jobs.mq.contents(JobDlqUrl)

  /**
   * A worker process that dies mid-job on every delivery: it receives every visible message, starts
   * a QUEUED job (QUEUED -> RUNNING), and is killed before running it or acknowledging.
   */
  private def crash(w: AsyncWorld): Unit =
    w.jobs.queue.receive(5, 0).toOption.get.foreach { r =>
      w.jobs.ledger.get(r.message.jobId).toOption.flatten.filter(_.state == QueryJobState.Queued)
        .foreach(j => w.jobs.ledger.transition(j, j.start(Stamps.now(w.clock))).toOption.get)
    }

  /** A worker process that dies right after receiving (the job stays as it was). */
  private def drop(w: AsyncWorld): Unit = { val _ = w.jobs.queue.receive(5, 0).toOption.get }

  /** Puts a message body straight onto the job dead-letter queue (as an SQS redrive would). */
  private def deadLetter(w: AsyncWorld, m: QueryJobMessage): Unit = {
    val _ = w.jobs.mq.sendBatch(
      JobDlqUrl,
      Vector(OutgoingMessage("d0", upickle.default.write(m)))
    ).toOption.get
  }

  /** A progress write: RUNNING -> RUNNING with a stage (first attempts only). */
  private def isProgress(t: LogicalTable, item: scholarchain.storage.dynamodb.Item.Item): Boolean =
    t == LogicalTable.QueryJob &&
      jobOf(item).exists(j => j.state == QueryJobState.Running && j.stage.isDefined)

  private val Wait = 20L

  test(
    "progress updates are coalesced and never stall the workflow, even while the ledger is stuck"
  ) {
    val w = new AsyncWorld
    w.engine.stages = Vector(
      "query-planner",
      "researcher-resolver",
      "collaboration-metrics",
      "path-finder",
      "community-analyst",
      "semantic-context",
      "evidence-builder",
      "answer-synthesis",
      "claim-verification",
      "audit"
    )
    val jobId = w.submit()("jobId").str
    // The first progress write is held in the store until the workflow has reported all 10 stages
    // (it is released when the last stage is reported). Before (a timing assertion): 150 ms writes
    // and "10 listener calls take < 100 ms".
    val inFlight = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val held = new AtomicBoolean(false)
    w.jobs.slow.around = (t, item, proceed) =>
      if (isProgress(t, item) && held.compareAndSet(false, true)) {
        inFlight.countDown()
        val _ = release.await(Wait, TimeUnit.SECONDS)
        proceed()
      } else proceed()
    w.engine.onStage = st =>
      if (st == "audit") {
        assert(inFlight.await(Wait, TimeUnit.SECONDS), "a progress write is in flight")
        release.countDown()
      }
    val before = w.jobs.slow.jobPuts.get()
    // A listener call that waited for the store would never let the workflow reach "audit", which
    // releases the write; the job would end at its time limit instead of succeeding.
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    val puts = w.jobs.slow.jobPuts.get() - before
    // start + terminal + the held write + at most one coalesced write of the latest stage.
    assert(puts >= 3 && puts <= 4, s"$puts job writes")
    assertEquals(job(w, jobId).state, QueryJobState.Succeeded)
    assertEquals(job(w, jobId).stage, Some("audit"))
  }

  test(
    "a listener call never blocks: a progress update stuck in the store is abandoned, the job still finishes"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    w.jobs.slow.jobPutDelayMs = 0L
    val reporterPool = Executors.newSingleThreadExecutor()
    val stuck = new CountDownLatch(1)
    try {
      val running =
        w.jobs.ledger.transition(job(w, jobId), job(w, jobId).start(Stamps.now(w.clock)))
          .toOption.get
      val inFlight = new CountDownLatch(1)
      // Every job write is stuck in the store until the end of the test.
      w.jobs.slow.around = (t, _, proceed) =>
        if (t == LogicalTable.QueryJob) {
          inFlight.countDown()
          val _ = stuck.await(Wait, TimeUnit.SECONDS)
          proceed()
        } else proceed()
      val reporter = new ProgressReporter(w.jobs.ledger, running, w.clock, reporterPool)
      reporter.start()
      reporter.stageCompleted("stage-0", 1L)
      assert(inFlight.await(Wait, TimeUnit.SECONDS), "a progress write is stuck in the store")
      // Before (a timing assertion): "1000 calls take < 200 ms". Now: they all return while the
      // write is stuck; a call that waited for it would never return.
      val calls =
        new Thread(() => (1 to 1000).foreach(i => reporter.stageCompleted(s"stage-${i % 7}", 1L)))
      calls.setDaemon(true)
      calls.start()
      calls.join(Wait * 1000L)
      assert(!calls.isAlive, "1000 listener calls returned while a write was stuck")
      assertEquals(reporter.finish(50L), None, "a write still in flight is not waited for")
    } finally {
      stuck.countDown()
      val _ = reporterPool.shutdownNow()
    }
  }

  test("a retryable failure requeues the job with the next attempt; the next attempt succeeds") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    w.engine.failWith = Some(WorkflowError.AuditFailed("audit write throttled"))
    assertEquals(w.poll(), Vector(JobOutcome.Requeued(jobId, 2)))
    val requeued = job(w, jobId)
    assertEquals((requeued.state, requeued.attempt), (QueryJobState.Queued, 2))
    assertEquals(messages(w).map(_.attempt), Vector(2), "old message acknowledged, next enqueued")
    w.engine.failWith = None
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Succeeded, 2))
    assertEquals(w.engine.calls.get(), 2)
  }

  test("retries are bounded by jobMaxReceiveCount: the last attempt FAILS with a typed error") {
    val w = new AsyncWorld(settings = DefaultWorkerSettings.copy(maxAttempts = 2))
    val jobId = w.submit()("jobId").str
    w.engine.failWith = Some(WorkflowError.AnswerWriteFailed("answer put failed"))
    assertEquals(w.poll(), Vector(JobOutcome.Requeued(jobId, 2)))
    assertEquals(w.poll(), Vector(JobOutcome.Failed(jobId, "ANSWER_WRITE_FAILED")))
    val failed = job(w, jobId)
    assertEquals(failed.state, QueryJobState.Failed)
    assertEquals(failed.error.map(e => (e.code, e.retryable)), Some(("ANSWER_WRITE_FAILED", true)))
    assertEquals(w.jobs.messages, Vector.empty)
    assertEquals(w.poll(), Vector.empty)
  }

  test("a non-retryable workflow error fails the job at once") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    w.engine.failWith = Some(WorkflowError.Internal("NPE at Planner.scala:7"))
    assertEquals(w.poll(), Vector(JobOutcome.Failed(jobId, "INTERNAL")))
    assertEquals(job(w, jobId).error.map(_.message), Some("the query workflow failed"))
  }

  test(
    "duplicate deliveries run the workflow once; a late duplicate of a finished job is skipped"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    val m = messages(w).head
    w.jobs.queue.enqueue(m).toOption.get
    val outcomes = w.poll()
    assertEquals(outcomes.size, 2)
    assertEquals(outcomes.count(_ == JobOutcome.Succeeded(jobId)), 1, outcomes.toString)
    assertEquals(w.engine.calls.get(), 1)
    redeliver(w)
    val late = w.poll()
    assert(late.forall(_ == JobOutcome.Skipped(jobId, "ALREADY_FINISHED")), late.toString)
    assertEquals(w.jobs.messages, Vector.empty)
    assertEquals(w.engine.calls.get(), 1)
  }

  test(
    "a RUNNING job of a live worker is left alone; a stale one (past maxTimeoutMs) is taken over"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    val queued = job(w, jobId)
    w.jobs.ledger.transition(queued, queued.start(Stamps.now(w.clock))).toOption.get
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "RUNNING_ELSEWHERE")))
    assertEquals(w.engine.calls.get(), 0)
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    val taken = job(w, jobId)
    assertEquals((taken.state, taken.attempt), (QueryJobState.Succeeded, 2))
    assertEquals(w.engine.calls.get(), 1)
  }

  test("a stale RUNNING job on its last attempt is FAILED as abandoned") {
    val w = new AsyncWorld(settings = DefaultWorkerSettings.copy(maxAttempts = 1))
    val jobId = w.submit()("jobId").str
    val queued = job(w, jobId)
    w.jobs.ledger.transition(queued, queued.start(Stamps.now(w.clock))).toOption.get
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Failed(jobId, "ATTEMPTS_EXHAUSTED")))
    assertEquals(w.engine.calls.get(), 0)
  }

  test(
    "each job's whole handling is bounded by maxTimeoutMs: a slow workflow ends as TIMEOUT in time"
  ) {
    // A 3000 ms job bound with an 800 ms terminal reserve and one receive (every delivery is the
    // last): the job ends at 2200 ms, its workflow gets about 1400 ms (above the 1000 ms workflow
    // deadline), and the terminal write and the settle have 800 ms each. Before: (1500, 1000) with
    // production wiring left the workflow -500 ms, so the job "timed out" without running.
    val settings = WorkerSettings(3000L, 800L, 2, 5, 0, 1, 1000L)
    val w = new AsyncWorld(settings = settings)
    val jobId = w.submit()("jobId").str
    w.engine.sleepMs = 5000L
    val t0 = System.nanoTime()
    assertEquals(w.poll(), Vector(JobOutcome.Failed(jobId, "TIMEOUT")))
    val ms = (System.nanoTime() - t0) / 1000000L
    assert(ms < settings.maxTimeoutMs + 400L, s"handled in $ms ms")
    assertEquals(w.engine.calls.get(), 1, "the workflow ran")
    assert(ms >= settings.workflowDeadlineMs, s"the workflow had its deadline: $ms ms")
    assertEquals(job(w, jobId).error.map(_.retryable), Some(true))
  }

  test("unknown jobs and messages that do not match their job are acknowledged without running") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    val m = messages(w).head
    w.poll()
    val unknown = m.copy(jobId = "job-never-created")
    val other = "Who else?"
    val mismatch = m.copy(question = other, questionHash = ContentHash.ofText(other))
    w.jobs.queue.enqueue(unknown).toOption.get
    w.jobs.queue.enqueue(mismatch).toOption.get
    assertEquals(
      w.poll().toSet,
      Set[JobOutcome](
        JobOutcome.Skipped("job-never-created", "UNKNOWN_JOB"),
        JobOutcome.Skipped(jobId, "MESSAGE_MISMATCH")
      )
    )
    assertEquals(w.jobs.messages, Vector.empty)
    assertEquals(w.engine.calls.get(), 1)
  }

  test("worker logs carry IDs and outcomes, never the question") {
    val w = new AsyncWorld
    val secretish = "What did Ada publish with the private-marker-xyz group?"
    val jobId = w.submit(secretish)("jobId").str
    w.poll()
    val lines = w.workerLog.all
    assert(lines.exists(l => l.contains(jobId) && l.contains("Succeeded")), lines.toString)
    assert(lines.forall(!_.contains("private-marker-xyz")))
  }

  test("worker bounds are validated: the terminal reserve must fit inside the job time limit") {
    intercept[IllegalArgumentException](WorkerSettings(1000L, 1000L, 1, 1, 0, 1, 100L))
    intercept[IllegalArgumentException](WorkerSettings(1000L, 100L, 0, 1, 0, 1, 100L))
    intercept[IllegalArgumentException](WorkerSettings(1000L, 100L, 1, 11, 0, 1, 100L))
  }

  // ---- F1: a last delivery's workflow budget mirrors core's rules ---------------------------------

  private def settingsError(f: => WorkerSettings): String =
    intercept[IllegalArgumentException](f).getMessage

  test(
    "an invalid WorkerSettings is rejected at construction: 2 * terminalReserveMs < maxTimeoutMs and maxTimeoutMs - 2 * terminalReserveMs > workflowDeadlineMs, as core requires"
  ) {
    // The reviewer's input (query.timeoutMs 25000, maxTimeoutMs 45000, jobMaxReceiveCount 1):
    // before, the worker started and failed every async job TIMEOUT without running it.
    val reviewer = settingsError(WorkerSettings(45000L, 25000L, 2, 5, 0, 1, 15000L))
    assert(reviewer.contains("2 * query.timeoutMs < query.maxTimeoutMs"), reviewer)
    assert(reviewer.contains("would get -5000 ms"), reviewer)
    // In-section rule, exact boundary (with a 1 ms workflow deadline so only this rule binds).
    val zero = settingsError(WorkerSettings(45000L, 22500L, 2, 5, 0, 1, 1L))
    assert(zero.contains("would get 0 ms"), zero)
    assertEquals(WorkerSettings(45000L, 22499L, 2, 5, 0, 1, 1L).lastDeliveryWorkflowBudgetMs, 2L)
    // Cross-section rule, exact boundary: a budget equal to the workflow deadline is refused.
    val equal = settingsError(WorkerSettings(45000L, 15000L, 2, 5, 0, 1, 15000L))
    assert(equal.contains("= 15000 ms must be > workflowDeadlineMs"), equal)
    assert(equal.contains("operations.synchronousDeadlineMs 15000"), equal)
    val _ = WorkerSettings(45001L, 15000L, 2, 5, 0, 1, 15000L)
    val _ = WorkerSettings(45000L, 14999L, 2, 5, 0, 1, 15000L)
    val _ = WorkerSettings(45000L, 3000L, 2, 5, 0, 1, 38999L)
    intercept[IllegalArgumentException](WorkerSettings(45000L, 3000L, 2, 5, 0, 1, 39000L))
    // Ranges: no workflow deadline, or values core could never produce.
    intercept[IllegalArgumentException](WorkerSettings(45000L, 3000L, 2, 5, 0, 1, 0L))
    intercept[IllegalArgumentException](WorkerSettings(Int.MaxValue + 1L, 3000L, 2, 5, 0, 1, 1L))
    // The budget is core's own formula.
    for ((max, reserve) <- Seq((45000, 3000), (45000, 22499), (6002, 3000), (300000, 1)))
      assertEquals(
        WorkerSettings(max.toLong, reserve.toLong, 1, 1, 0, 1, 1L).lastDeliveryWorkflowBudgetMs,
        scholarchain.core.config.ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs(max, reserve)
      )
    // copy() goes through the same checks.
    intercept[IllegalArgumentException](DefaultWorkerSettings.copy(terminalReserveMs = 1500L))
  }

  test(
    "jobMaxReceiveCount = maxAttempts = 1, wired as in production: every delivery is the last, and an async job runs its workflow and succeeds"
  ) {
    val cfg = withJobMaxReceiveCount(1)
    val settings = scholarchain.services.runtime.Composition.workerSettings(cfg)
      .fold(e => fail(e), identity)
    assertEquals((settings.maxAttempts, settings.workflowDeadlineMs), (1, 15000L))
    val w = new AsyncWorld(settings = settings)
    assertEquals(w.jobs.config.servicesRuntime.query.jobMaxReceiveCount, 1)
    val jobId = w.submit()("jobId").str
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    assertEquals(w.engine.calls.get(), 1, "the workflow ran")
    assertEquals(json(w.status(jobId))("state").str, "SUCCEEDED")
    assertEquals(w.result(jobId).status, 200)
    // Receive 1 is the last delivery: a handling that ends unacknowledged is settled at once.
    val lost = w.submit("Who else?")("jobId").str
    w.jobs.slow.failJobPuts.put("RUNNING", 1)
    assertEquals(w.poll(), Vector(JobOutcome.Failed(lost, "DELIVERY_EXHAUSTED")))
    // A retryable failure on the only attempt FAILS with its own code after running, never TIMEOUT.
    val retry = w.submit("And who else?")("jobId").str
    w.engine.failWith = Some(WorkflowError.AuditFailed("audit write throttled"))
    assertEquals(w.poll(), Vector(JobOutcome.Failed(retry, "AUDIT_FAILED")))
    assertEquals(w.engine.calls.get(), 2)
    assertEquals((w.jobs.messages, dlq(w)), (Vector.empty, Vector.empty))
  }

  test(
    "a last delivery's workflow gets the whole workflow deadline: at the guard's bound, a workflow using all of it still succeeds"
  ) {
    // 3000 - 2 * 500 = 2000 ms of budget for a 1500 ms workflow deadline; one receive, so the
    // delivery is the last. The workflow takes the full 1500 ms.
    val settings = WorkerSettings(3000L, 500L, 1, 5, 0, 1, 1500L)
    val w = new AsyncWorld(settings = settings)
    val jobId = w.submit()("jobId").str
    w.engine.sleepMs = settings.workflowDeadlineMs
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    assertEquals(w.engine.calls.get(), 1)
  }

  test("a bounded task that reaches its thread after its deadline does nothing") {
    val ran = new AtomicBoolean(false)
    val late = JobOutcome.Unacked("job-x", "LATE")
    def task: JobOutcome = { ran.set(true); JobOutcome.Skipped("job-x", "RAN") }
    assertEquals(QueryWorker.startBy(System.nanoTime() - 1L, late)(task), late)
    assert(!ran.get(), "before: the task ran after its deadline, its logged outcome untrue")
    assertEquals(
      QueryWorker.startBy(System.nanoTime() + 60000000000L, late)(task),
      JobOutcome.Skipped("job-x", "RAN")
    )
    assert(ran.get())
  }

  // ---- finding 1: every job reaches a terminal state ---------------------------------------------

  test(
    "the last delivery of a job whose handling keeps failing is settled now: FAILED (DELIVERY_EXHAUSTED), visible through the Jobs API"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    w.jobs.slow.failJobPuts.put("RUNNING", 3)
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "LEDGER_WRITE_FAILED")))
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "LEDGER_WRITE_FAILED")))
    redeliver(w)
    // Receive 3 of jobMaxReceiveCount 3. Before: left unacknowledged, redriven, QUEUED until TTL.
    assertEquals(w.poll(), Vector(JobOutcome.Failed(jobId, "DELIVERY_EXHAUSTED")))
    val failed = job(w, jobId)
    assertEquals(failed.state, QueryJobState.Failed)
    assertEquals(failed.error.map(e => (e.code, e.retryable)), Some(("DELIVERY_EXHAUSTED", true)))
    assertEquals((w.jobs.messages, dlq(w)), (Vector.empty, Vector.empty))
    val status = w.status(jobId)
    assertEquals(json(status)("state").str, "FAILED")
    assertEquals(json(status)("error")("code").str, "DELIVERY_EXHAUSTED")
    val result = w.result(jobId)
    assertEquals(result.status, 200)
    assertEquals(json(result)("state").str, "FAILED")
    assert(json(result)("answer").isNull)
    assertEquals(json(result)("error")("code").str, "DELIVERY_EXHAUSTED")
    assertEquals(w.engine.calls.get(), 0)
  }

  test(
    "a poison job whose every worker dies mid-run ends FAILED through the dead-letter drain, visible through GET /v1/jobs/{id} and /result"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    (1 to 3).foreach { _ =>
      crash(w)
      redeliver(w)
    }
    assertEquals(job(w, jobId).state, QueryJobState.Running, "left RUNNING by a dead worker")
    assertEquals(w.poll(), Vector.empty, "SQS redrives the message after 3 receives")
    assertEquals(dlq(w).size, 1)
    assertEquals(
      w.worker.drainDeadLetters(),
      Right(Vector(JobOutcome.Failed(jobId, "DELIVERY_EXHAUSTED")))
    )
    assertEquals(dlq(w), Vector.empty, "the dead letter is acknowledged")
    assertEquals(json(w.status(jobId))("state").str, "FAILED")
    assertEquals(json(w.status(jobId))("error")("code").str, "DELIVERY_EXHAUSTED")
    val result = w.result(jobId)
    assertEquals((result.status, json(result)("state").str), (200, "FAILED"))
    assertEquals(json(result)("error")("retryable").bool, true)
    assertEquals(w.engine.calls.get(), 0)
    assertEquals(w.worker.drainDeadLetters(), Right(Vector.empty))
  }

  test(
    "a last delivery that overruns its whole-job bound is settled at once: FAILED (TIMEOUT) without a stored answer"
  ) {
    val w = new AsyncWorld(settings = WorkerSettings(2000L, 500L, 2, 5, 0, 3, 500L))
    val jobId = w.submit()("jobId").str
    drop(w)
    redeliver(w)
    drop(w)
    redeliver(w)
    // Non-retryable workflow failure, then the worker's own FAILED write hangs in the store until
    // the 2000 ms job bound interrupts it (before: a 1200 ms sleep against an 800 ms bound, raced by
    // a late progress write).
    w.engine.failWith = Some(WorkflowError.Internal("boom"))
    val hang = new CountDownLatch(1)
    val held = new AtomicBoolean(false)
    w.jobs.slow.around = (t, item, proceed) =>
      if (
        t == LogicalTable.QueryJob && jobOf(item).exists(_.state == QueryJobState.Failed) &&
        held.compareAndSet(false, true)
      ) {
        val _ = hang.await(Wait, TimeUnit.SECONDS)
        proceed()
      } else proceed()
    val outcome =
      try w.poll()
      finally hang.countDown()
    assertEquals(outcome, Vector(JobOutcome.Failed(jobId, "TIMEOUT")))
    val failed = job(w, jobId)
    assertEquals((failed.state, failed.error.map(_.code)), (QueryJobState.Failed, Some("TIMEOUT")))
    assertEquals(w.jobs.messages, Vector.empty)
  }

  test("dead letters of finished jobs are only acknowledged; the job record is untouched") {
    val w = new AsyncWorld
    val done = w.submit()("jobId").str
    val m = messages(w).head
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(done)))
    w.engine.failWith = Some(WorkflowError.Internal("refused"))
    val failed = w.submit("Who else?")("jobId").str
    val m2 = messages(w).head
    assertEquals(w.poll(), Vector(JobOutcome.Failed(failed, "INTERNAL")))
    val before = (job(w, done), job(w, failed))
    deadLetter(w, m)
    deadLetter(w, m2)
    assertEquals(
      w.worker.drainDeadLetters().map(_.toSet),
      Right(Set[JobOutcome](
        JobOutcome.Skipped(done, "ALREADY_FINISHED"),
        JobOutcome.Skipped(failed, "ALREADY_FINISHED")
      ))
    )
    assertEquals((job(w, done), job(w, failed)), before, "no ledger write")
    assertEquals(dlq(w), Vector.empty)
  }

  test(
    "a dead letter of a job still running elsewhere is kept until that attempt is stale, then the job FAILS"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    val m = messages(w).head
    drop(w)
    val queued = job(w, jobId)
    val running =
      w.jobs.ledger.transition(queued, queued.start(Stamps.now(w.clock))).toOption.get
    deadLetter(w, m)
    assertEquals(
      w.worker.drainDeadLetters(),
      Right(Vector(JobOutcome.Unacked(jobId, "RUNNING_ELSEWHERE")))
    )
    assertEquals(job(w, jobId), running, "a live attempt is never interrupted by the drain")
    assertEquals(dlq(w).size, 1, "the dead letter stays (it returns after its visibility timeout)")
    redeliver(w)
    assertEquals(
      w.worker.drainDeadLetters(),
      Right(Vector(JobOutcome.Failed(jobId, "DELIVERY_EXHAUSTED")))
    )
    assertEquals(dlq(w), Vector.empty)
  }

  test(
    "the drain's terminal write is conditional: a lost race re-reads the job and never overwrites it"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    val m = messages(w).head
    drop(w)
    deadLetter(w, m)
    // A competing worker finishes the job between the drain's read and its first write.
    w.jobs.slow.beforeJobPut = Some(() => {
      val q = job(w, jobId)
      val r = w.jobs.ledger.transition(q, q.start(Stamps.now(w.clock))).toOption.get
      val _ = w.jobs.ledger.transition(r, r.succeed(Stamps.now(w.clock))).toOption.get
    })
    assertEquals(
      w.worker.drainDeadLetters(),
      Right(Vector(JobOutcome.Skipped(jobId, "ALREADY_FINISHED")))
    )
    assertEquals(job(w, jobId).state, QueryJobState.Succeeded, "the competing result stands")
    assertEquals(dlq(w), Vector.empty)
  }

  test(
    "a dead letter of an older attempt of a QUEUED job enqueues the current attempt's message instead of failing it"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    val m = messages(w).head
    w.jobs.queue.receive(5, 0).toOption.get.foreach(r => w.jobs.queue.ack(r).toOption.get)
    val q = job(w, jobId)
    val r = w.jobs.ledger.transition(q, q.start(Stamps.now(w.clock))).toOption.get
    w.jobs.ledger.transition(r, r.requeue(Stamps.now(w.clock))).toOption.get
    deadLetter(w, m)
    assertEquals(w.worker.drainDeadLetters(), Right(Vector(JobOutcome.Requeued(jobId, 2))))
    assertEquals(messages(w).map(_.attempt), Vector(2))
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Succeeded, 2))
  }

  test(
    "a takeover whose carrier message cannot be enqueued leaves the job QUEUED, never orphaned"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    crash(w)
    redeliver(w)
    // The carrier send (the next queue call after the requeue write) fails.
    w.jobs.slow.beforeJobPut =
      Some(() => w.jobs.mq.injectFailures(StorageError.Transient("send failed")))
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "CARRIER_ENQUEUE_FAILED")))
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Queued, 2))
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)), "the old message restarts it")
    assertEquals(w.engine.calls.get(), 1)
  }

  test(
    "a worker that dies after taking over a stale job does not orphan it: the takeover's carrier message recovers the job"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    crash(w)
    redeliver(w)
    // The taking-over worker runs attempt 2, then its terminal write fails (it is gone).
    w.engine.failWith = Some(WorkflowError.Internal("boom"))
    w.jobs.slow.failJobPuts.put("FAILED", 1)
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "TERMINAL_WRITE_FAILED")))
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Running, 2))
    assertEquals(messages(w).map(_.attempt).sorted, Vector(1, 2), "the original and the carrier")
    w.engine.failWith = None
    redeliver(w)
    // Before: no carrier, so the only message (attempt 1) was acknowledged as superseded and the
    // job stayed RUNNING until its TTL.
    val outcomes = w.poll()
    assert(outcomes.contains(JobOutcome.Skipped(jobId, "SUPERSEDED")), outcomes.toString)
    assert(outcomes.contains(JobOutcome.Succeeded(jobId)), outcomes.toString)
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Succeeded, 3))
    redeliver(w)
    val late = w.poll()
    assert(late.forall(_ == JobOutcome.Skipped(jobId, "ALREADY_FINISHED")), late.toString)
    assertEquals(w.jobs.messages, Vector.empty)
  }

  // ---- finding 2: a stored answer completes a takeover without rerunning ----------------------

  test(
    "after a successful first run whose terminal write failed, the takeover completes the job from the stored answer without rerunning"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    w.jobs.slow.failJobPuts.put("SUCCEEDED", 1)
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "TERMINAL_WRITE_FAILED")))
    assertEquals(job(w, jobId).state, QueryJobState.Running)
    assertEquals(w.engine.calls.get(), 1)
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    // Before: taken over as attempt 2 and the workflow ran a second time.
    assertEquals(w.engine.calls.get(), 1, "the workflow did not run again")
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Succeeded, 1))
    val result = w.result(jobId)
    assertEquals(result.status, 200, result.body)
    assertEquals(json(result)("answer")("queryId").str, job(w, jobId).queryId)
    assertEquals(w.jobs.messages, Vector.empty)
  }

  test("after a successful first run whose acknowledgement failed, redelivery only acknowledges") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    w.engine.onStage = st =>
      if (st == "audit") w.jobs.mq.injectFailures(StorageError.Transient("delete failed"))
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "ACK_FAILED")))
    assertEquals(job(w, jobId).state, QueryJobState.Succeeded)
    w.engine.onStage = _ => ()
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Skipped(jobId, "ALREADY_FINISHED")))
    assertEquals(w.engine.calls.get(), 1)
  }

  test(
    "a stored-answer read failure before a takeover leaves the message for later; nothing reruns"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    crash(w)
    redeliver(w)
    w.engine.storedFailure = Some(NotServable("READ_FAILED", "audit: TRANSIENT"))
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "STORED_READ_FAILED")))
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Running, 1))
    assertEquals(w.engine.calls.get(), 0)
  }

  // ---- finding 4: drain --------------------------------------------------------------------------

  /**
   * A job-queue port whose receive sets `stop` before it returns (SIGTERM during a long poll), and
   * whose sends first run `beforeSend` (default: nothing).
   */
  private final class StopOnReceive(
      inner: MessageQueue,
      stop: AtomicBoolean,
      beforeSend: () => Unit = () => ()
  ) extends MessageQueue {
    def sendBatch(url: String, batch: Vector[OutgoingMessage]) = {
      beforeSend()
      inner.sendBatch(url, batch)
    }
    def receive(url: String, max: Int, wait: Int, visibility: Int)
        : Either[StorageError, Vector[ReceivedMessage]] = {
      val out = inner.receive(url, max, wait, visibility)
      stop.set(true)
      out
    }
    def deleteBatch(url: String, entries: Vector[(String, String)]) =
      inner.deleteBatch(url, entries)
    def attributes(url: String): Either[StorageError, QueueAttributes] = inner.attributes(url)
  }

  private def stoppingWorker(
      w: AsyncWorld,
      stop: AtomicBoolean,
      settings: WorkerSettings = DefaultWorkerSettings,
      beforeSend: () => Unit = () => ()
  ): QueryWorker = {
    val queue = QueryJobQueue
      .fromConfig(
        new StopOnReceive(w.jobs.mq, stop, beforeSend),
        w.jobs.config,
        w.jobs.retrier,
        w.jobs.rejects
      )
      .fold(e => fail(e), identity)
    new QueryWorker(queue, w.jobs.ledger, w.engine, settings, w.clock, w.workerLog)
  }

  test("a stopping worker starts no job from a receive that returns after stop") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    val stop = new AtomicBoolean(false)
    val outcomes = stoppingWorker(w, stop).pollOnce(stop)
    assertEquals(outcomes, Right(Vector(JobOutcome.Unacked(jobId, "STOPPING"))))
    assertEquals(w.engine.calls.get(), 0, "before: the job was started anyway")
    assertEquals(job(w, jobId).state, QueryJobState.Queued)
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)), "SQS redelivers it")
  }

  test("a stopping worker hands a last delivery on as a fresh copy instead of using it up") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    drop(w)
    redeliver(w)
    drop(w)
    redeliver(w)
    val stop = new AtomicBoolean(false)
    assertEquals(
      stoppingWorker(w, stop).pollOnce(stop),
      Right(Vector(JobOutcome.Skipped(jobId, "RELEASED")))
    )
    assertEquals(w.jobs.messages.map(_._3), Vector(0), "a fresh copy, never received")
    assertEquals(dlq(w), Vector.empty)
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
  }

  test("a stopping worker starts no new wave") {
    val w = new AsyncWorld
    val ids = (1 to 4).map(i => w.submit(s"Question $i?")("jobId").str).toSet
    val stop = new AtomicBoolean(false)
    w.engine.onStage = st => if (st == "audit") stop.set(true)
    val outcomes = w.worker.pollOnce(stop).toOption.get
    assertEquals(outcomes.size, 4)
    assertEquals(outcomes.count(_.isInstanceOf[JobOutcome.Succeeded]), 2, outcomes.toString)
    assertEquals(outcomes.count(_.productPrefix == "Unacked"), 2, outcomes.toString)
    assertEquals(w.engine.calls.get(), 2, "before: the second wave ran too")
    assertEquals(
      outcomes.map {
        case JobOutcome.Succeeded(id) => id
        case JobOutcome.Unacked(id, _) => id
        case o => o.toString
      }.toSet,
      ids
    )
  }

  // ---- N2: settling, hand-off, and the dead-letter drain stay inside maxTimeoutMs -------------

  /**
   * Worker bounds for the N2 tests: 1 s per wave, 300 ms reserve, batch 5, `jobMaxReceiveCount` (3)
   * attempts, a 200 ms workflow deadline (below the 400 ms last-delivery budget).
   */
  private def tight(concurrency: Int): WorkerSettings =
    WorkerSettings(1000L, 300L, concurrency, 5, 0, JobMaxReceiveCount, 200L)

  /**
   * A store write that can only end by being interrupted (the test's `Wait` cap aside). `held`
   * counts down when the write is entered, `interrupted` when an interrupt ends it, `exited` when
   * its thread has left the store (so nothing of it runs on after the assertions).
   */
  private final class Hang {
    val held = new CountDownLatch(1)
    val interrupted = new CountDownLatch(1)
    private val never = new CountDownLatch(1)
    private val inside = new java.util.concurrent.atomic.AtomicInteger(0)
    private val left = new java.util.concurrent.atomic.AtomicInteger(0)
    def apply[A](proceed: () => A, onInterrupt: => A): A = {
      val _ = inside.incrementAndGet()
      held.countDown()
      try {
        val _ = never.await(Wait, TimeUnit.SECONDS)
        proceed()
      } catch {
        case _: InterruptedException =>
          interrupted.countDown()
          onInterrupt
      } finally { val _ = left.incrementAndGet() }
    }
    def wasInterrupted: Boolean = interrupted.await(Wait, TimeUnit.SECONDS)
    def allExited(): Boolean = {
      val until = System.nanoTime() + Wait * 1000000000L
      while (left.get() < inside.get() && System.nanoTime() < until) Thread.`yield`()
      left.get() == inside.get()
    }
    def release(): Unit = never.countDown()
  }

  test(
    "a last delivery's settling ends by the wave deadline: a settle that hangs is interrupted and left for the dead-letter drain"
  ) {
    val w = new AsyncWorld(settings = tight(2))
    val jobId = w.submit()("jobId").str
    w.jobs.slow.failJobPuts.put("RUNNING", 3)
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "LEDGER_WRITE_FAILED")))
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "LEDGER_WRITE_FAILED")))
    redeliver(w)
    // Receive 3 (the last delivery): its settle's FAILED write hangs in the store. Before: the settle
    // ran after the wave deadline with no bound, so the receive stayed busy until the store answered
    // (here the 20 s cap), past maxTimeoutMs, and the write then landed.
    val hang = new Hang
    w.jobs.slow.around = (t, item, proceed) =>
      if (t == LogicalTable.QueryJob && jobOf(item).exists(_.state == QueryJobState.Failed))
        hang(proceed, Left(StorageError.Timeout("interrupted")))
      else proceed()
    val outcome =
      try w.poll()
      finally hang.release()
    assertEquals(outcome, Vector(JobOutcome.Unacked(jobId, "SETTLE_TIME_LIMIT")))
    assert(hang.wasInterrupted, "the settle was interrupted at the wave deadline")
    assert(hang.allExited())
    assertEquals(job(w, jobId).state, QueryJobState.Running, "the FAILED write never landed")
    // The message was not acknowledged: SQS redrives it, and the drain settles the job.
    w.jobs.slow.around = (_, _, proceed) => proceed()
    redeliver(w)
    assertEquals(w.poll(), Vector.empty)
    assertEquals(dlq(w).size, 1)
    assertEquals(
      w.worker.drainDeadLetters(),
      Right(Vector(JobOutcome.Failed(jobId, "DELIVERY_EXHAUSTED")))
    )
    assertEquals(dlq(w), Vector.empty)
  }

  test(
    "the dead-letter drain ends within maxTimeoutMs: a hung dead letter is interrupted, the others are still settled"
  ) {
    val w = new AsyncWorld(settings = tight(2))
    val stuck = w.submit()("jobId").str
    val other = w.submit("Who else?")("jobId").str
    val ms = messages(w)
    drop(w)
    ms.foreach(deadLetter(w, _))
    // Before: dead letters were handled one after another with no bound, so the drain waited for
    // the hung write (the 20 s cap) and only then reached the other letter.
    val hang = new Hang
    w.jobs.slow.around = (t, item, proceed) =>
      if (
        t == LogicalTable.QueryJob &&
        jobOf(item).exists(j => j.jobId == stuck && j.state == QueryJobState.Failed)
      ) hang(proceed, Left(StorageError.Timeout("interrupted")))
      else proceed()
    val outcomes =
      try w.worker.drainDeadLetters()
      finally hang.release()
    assertEquals(
      outcomes.map(_.toSet),
      Right(Set[JobOutcome](
        JobOutcome.Unacked(stuck, "DEAD_LETTER_TIME_LIMIT"),
        JobOutcome.Failed(other, "DELIVERY_EXHAUSTED")
      ))
    )
    assert(hang.wasInterrupted)
    assert(hang.allExited())
    assertEquals(job(w, stuck).state, QueryJobState.Running)
    assertEquals(dlq(w).size, 1, "the hung letter stays on the dead-letter queue")
    w.jobs.slow.around = (_, _, proceed) => proceed()
    redeliver(w)
    assertEquals(
      w.worker.drainDeadLetters(),
      Right(Vector(JobOutcome.Failed(stuck, "DELIVERY_EXHAUSTED")))
    )
    assertEquals(dlq(w), Vector.empty)
  }

  test(
    "handing on a last delivery while stopping ends within maxTimeoutMs: a hung hand-off is interrupted and never started work"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    drop(w)
    redeliver(w)
    drop(w)
    redeliver(w)
    val stop = new AtomicBoolean(false)
    val hang = new Hang
    // The hand-off's send hangs; interrupted, it sends nothing. Before: the release ran with no
    // bound (here the 20 s cap), then sent the copy (RELEASED).
    val worker = stoppingWorker(
      w,
      stop,
      tight(2),
      () => hang(() => (), throw new InterruptedException("send interrupted"))
    )
    val outcomes =
      try worker.pollOnce(stop)
      finally hang.release()
    assertEquals(outcomes, Right(Vector(JobOutcome.Unacked(jobId, "STOPPING"))))
    assert(hang.wasInterrupted)
    assert(hang.allExited())
    assertEquals(w.engine.calls.get(), 0)
    assertEquals(job(w, jobId).state, QueryJobState.Queued)
  }

  test(
    "after stop, a later wave's hand-off shares the deadline of the wave in flight: none starts once it has passed"
  ) {
    val w = new AsyncWorld(settings = tight(1))
    val ids = Vector(w.submit()("jobId").str, w.submit("Who else?")("jobId").str)
    drop(w)
    redeliver(w)
    drop(w)
    redeliver(w)
    // Both messages are last deliveries, in waves of one. The first wave's job fails, and every
    // FAILED write of that job (its own, then its settle's) hangs; stop is set while it hangs.
    w.engine.failWith = Some(WorkflowError.Internal("boom"))
    val stop = new AtomicBoolean(false)
    val hang = new Hang
    val ran = new java.util.concurrent.atomic.AtomicReference[String](null)
    w.jobs.slow.around = (t, item, proceed) =>
      jobOf(item).filter(_ => t == LogicalTable.QueryJob) match {
        case Some(j) if j.state == QueryJobState.Failed =>
          val _ = ran.compareAndSet(null, j.jobId)
          if (j.jobId == ran.get()) {
            stop.set(true)
            hang(proceed, Left(StorageError.Timeout("interrupted")))
          } else proceed()
        case _ => proceed()
      }
    val outcomes =
      try w.worker.pollOnce(stop).toOption.get
      finally hang.release()
    val first = ran.get()
    assert(first != null, "the first wave ran")
    val second = ids.filterNot(_ == first).head
    // Before: the settle ran on past the wave deadline (the 20 s cap) and landed (FAILED TIMEOUT),
    // then the second message was handed on (RELEASED) after maxTimeoutMs had passed.
    assertEquals(
      outcomes,
      Vector(
        JobOutcome.Unacked(first, "SETTLE_TIME_LIMIT"),
        JobOutcome.Unacked(second, "STOPPING")
      )
    )
    assert(hang.wasInterrupted)
    assert(hang.allExited())
    assertEquals(w.engine.calls.get(), 1, "the second wave never started")
    assertEquals(job(w, second).state, QueryJobState.Queued)
    assert(!w.jobs.messages.exists(_._3 == 0), "no fresh copy was sent after the deadline")
  }

  // ---- F2: each last delivery is settled as soon as its own job ends ------------------------------

  /**
   * Submits job B and uses up two of its deliveries (its next receive is the last, 3 of 3), then
   * submits job A (its next receive is the first): one poll then handles both in one wave.
   */
  private def lastAndFresh(w: AsyncWorld): (String, String) = {
    val b = w.submit("Question B?")("jobId").str
    drop(w)
    redeliver(w)
    drop(w)
    redeliver(w)
    (w.submit("Question A?")("jobId").str, b)
  }

  test(
    "a last delivery that ends early is settled at once, while a slower job of its wave is still running"
  ) {
    val w = new AsyncWorld // waves of 2, 5 s each
    val (a, b) = lastAndFresh(w)
    val claimFailed = new AtomicBoolean(false)
    val bSettled = new CountDownLatch(1)
    val aSawSettle = new AtomicBoolean(false)
    w.jobs.slow.around = (t, item, proceed) =>
      jobOf(item).filter(_ => t == LogicalTable.QueryJob) match {
        // B's handling ends early: its claim (QUEUED -> RUNNING) fails once (LEDGER_WRITE_FAILED).
        case Some(j)
            if j.jobId == b && j.state == QueryJobState.Running &&
              claimFailed.compareAndSet(false, true) =>
          Left(StorageError.Transient("claim failed"))
        // B's settle writes FAILED.
        case Some(j) if j.jobId == b && j.state == QueryJobState.Failed =>
          val out = proceed()
          bSettled.countDown()
          out
        // A cannot end before B is settled: its terminal write waits for B's settle.
        case Some(j) if j.jobId == a && j.state == QueryJobState.Succeeded =>
          aSawSettle.set(bSettled.await(Wait, TimeUnit.SECONDS))
          proceed()
        case _ => proceed()
      }
    val outcomes = w.poll()
    // Before: B's settle started only once every job of the wave had ended, so A waited until its
    // deadline (interrupted), and B's settle then came too late (SETTLE_TIME_LIMIT).
    assert(aSawSettle.get(), s"B was settled while A was still running: $outcomes")
    assertEquals(
      outcomes.toSet,
      Set[JobOutcome](JobOutcome.Succeeded(a), JobOutcome.Failed(b, "DELIVERY_EXHAUSTED"))
    )
    assertEquals(job(w, b).error.map(_.code), Some("DELIVERY_EXHAUSTED"))
    assertEquals(job(w, a).state, QueryJobState.Succeeded)
    assertEquals(w.jobs.messages, Vector.empty)
  }

  test(
    "an overrunning last delivery is interrupted at its own job deadline and settled within its window, while a slower job of its wave is still running"
  ) {
    // 3000 ms waves, 1000 ms reserve: B's job deadline is 2000 ms, its settle window 1000 ms.
    val w =
      new AsyncWorld(settings = WorkerSettings(3000L, 1000L, 2, 5, 0, JobMaxReceiveCount, 500L))
    val (a, b) = lastAndFresh(w)
    val hang = new Hang
    val claimed = new AtomicBoolean(false)
    val bSettled = new CountDownLatch(1)
    val aSawSettle = new AtomicBoolean(false)
    w.jobs.slow.around = (t, item, proceed) =>
      jobOf(item).filter(_ => t == LogicalTable.QueryJob) match {
        // B's claim hangs until interrupted: B overruns its job deadline.
        case Some(j)
            if j.jobId == b && j.state == QueryJobState.Running &&
              claimed.compareAndSet(false, true) =>
          hang(proceed, Left(StorageError.Timeout("interrupted")))
        case Some(j) if j.jobId == b && j.state == QueryJobState.Failed =>
          val out = proceed()
          bSettled.countDown()
          out
        case Some(j) if j.jobId == a && j.state == QueryJobState.Succeeded =>
          aSawSettle.set(bSettled.await(Wait, TimeUnit.SECONDS))
          proceed()
        case _ => proceed()
      }
    val outcomes =
      try w.poll()
      finally hang.release()
    // Before: an overrunning B was cancelled only when awaited, and settled only after every job
    // of the wave had ended: A waited until the wave deadline, B's settle got SETTLE_TIME_LIMIT.
    assert(hang.wasInterrupted, "B was interrupted")
    assert(hang.allExited())
    assert(aSawSettle.get(), s"B was settled while A was still running: $outcomes")
    assertEquals(
      outcomes.toSet,
      Set[JobOutcome](JobOutcome.Succeeded(a), JobOutcome.Failed(b, "TIMEOUT"))
    )
    assertEquals(job(w, b).error.map(_.code), Some("TIMEOUT"))
    assertEquals(w.jobs.messages, Vector.empty)
  }

  // ---- R1: only a delivery that claimed the attempt may end it while it is live -----------------

  /**
   * Worker bounds for the R1 tests: 4000 ms waves, a 1500 ms reserve (the last delivery's job ends
   * at 2500 ms and has 1500 ms to be settled), `jobMaxReceiveCount` (3) attempts, a 500 ms workflow
   * deadline (below the 1000 ms last-delivery budget).
   */
  private val SiblingSettings = WorkerSettings(4000L, 1500L, 2, 5, 0, JobMaxReceiveCount, 500L)

  /** A job-queue port whose sends first run `before`; a `Some` error fails the send. */
  private final class OnSend(inner: MessageQueue, before: () => Option[StorageError])
      extends MessageQueue {
    def sendBatch(url: String, batch: Vector[OutgoingMessage]) =
      before() match {
        case Some(e) => Left(e)
        case None => inner.sendBatch(url, batch)
      }
    def receive(url: String, max: Int, wait: Int, visibility: Int) =
      inner.receive(url, max, wait, visibility)
    def deleteBatch(url: String, entries: Vector[(String, String)]) =
      inner.deleteBatch(url, entries)
    def attributes(url: String): Either[StorageError, QueueAttributes] = inner.attributes(url)
  }

  /**
   * One wave of two messages for job `jobId`, QUEUED at attempt 2 (`queued`): X, its last delivery,
   * and Y, the other message. Exactly one of them is of attempt 1 and so enqueues a carrier before
   * its claim; its handler thread (the sender) tells X from Y. X ends JOB_TIME_LIMIT before ever
   * claiming: with `xSends`, X is the sender and its carrier enqueue hangs; otherwise Y is the
   * sender and X's claim write (QUEUED -> RUNNING, `queued.version + 1`) hangs. Either hang ends
   * only when X is interrupted at its own job deadline. Y's claim waits for both pre-claim reads
   * (each handler's first call), then proceeds, so Y runs its workflow from the start of the wave.
   * Every later read of the job is X's settle (Y and its progress reporter read nothing more before
   * Y's terminal write); it sees the job only once Y's claim is stored, and Y's SUCCEEDED write
   * waits for it, so the settle decides while Y's attempt is live. Latched, no wall-clock
   * assertion; the only margin is the 1500 ms reserve for in-memory work after X's deadline.
   */
  private final class SiblingRace(w: AsyncWorld, queued: QueryJob, xSends: Boolean) {
    val hang = new Hang
    private val sender = new java.util.concurrent.atomic.AtomicReference[Thread](null)
    private val senderKnown = new CountDownLatch(1)
    private val preReads = new CountDownLatch(2)
    private val reads = new AtomicInteger(0)
    private val yClaimed = new CountDownLatch(1)
    private val settleRead = new CountDownLatch(1)
    val ySawSettle = new AtomicBoolean(false)

    /** Job-queue sends attempted (each call of the queue port's sendBatch). */
    val sends = new AtomicInteger(0)
    val failedWrites = new AtomicInteger(0)
    private def isSender: Boolean = {
      val _ = senderKnown.await(Wait, TimeUnit.SECONDS)
      sender.get() eq Thread.currentThread()
    }
    val worker: QueryWorker = {
      val q = QueryJobQueue
        .fromConfig(
          new OnSend(
            w.jobs.mq,
            () => {
              val _ = sends.incrementAndGet()
              val first = sender.compareAndSet(null, Thread.currentThread())
              senderKnown.countDown()
              if (first && xSends) hang(() => None, Some(StorageError.Timeout("interrupted")))
              else None
            }
          ),
          w.jobs.config,
          w.jobs.retrier,
          w.jobs.rejects
        )
        .fold(e => fail(e), identity)
      new QueryWorker(q, w.jobs.ledger, w.engine, SiblingSettings, w.clock, w.workerLog)
    }
    w.jobs.slow.aroundGet = (t, _, proceed) =>
      if (t != LogicalTable.QueryJob) proceed()
      else if (reads.incrementAndGet() <= 2) {
        val out = proceed()
        preReads.countDown()
        out
      } else {
        val _ = yClaimed.await(Wait, TimeUnit.SECONDS)
        val out = proceed()
        settleRead.countDown()
        out
      }
    w.jobs.slow.around = (t, item, proceed) =>
      jobOf(item).filter(_ => t == LogicalTable.QueryJob) match {
        case Some(j) if j.state == QueryJobState.Running && j.version == queued.version + 1 =>
          if (!xSends && !isSender) hang(proceed, Left(StorageError.Timeout("interrupted")))
          else {
            val _ = preReads.await(Wait, TimeUnit.SECONDS)
            val out = proceed()
            if (out.isRight) yClaimed.countDown()
            out
          }
        case Some(j) if j.state == QueryJobState.Succeeded =>
          ySawSettle.set(settleRead.await(Wait, TimeUnit.SECONDS))
          proceed()
        case Some(j) if j.state == QueryJobState.Failed =>
          val _ = failedWrites.incrementAndGet()
          proceed()
        case _ => proceed()
      }

    /** One poll of the wave (the hang is released whatever happens). */
    def poll(): Vector[JobOutcome] =
      try worker.pollOnce().fold(e => fail(e.toString), identity)
      finally hang.release()

    def uninstall(): Unit = {
      w.jobs.slow.aroundGet = (_, _, proceed) => proceed()
      w.jobs.slow.around = (_, _, proceed) => proceed()
    }
  }

  /** The job, as an earlier worker leaves it when its attempt 1 is requeued: QUEUED, attempt 2. */
  private def requeuedOnce(w: AsyncWorld, jobId: String): QueryJob = {
    val q = job(w, jobId)
    val running =
      w.jobs.ledger.transition(q, q.start(Stamps.notBefore(w.clock, q.updatedAt))).toOption.get
    w.jobs.ledger
      .transition(running, running.requeue(Stamps.notBefore(w.clock, running.updatedAt)))
      .toOption.get
  }

  private def carrier(w: AsyncWorld, m: QueryJobMessage, queued: QueryJob): QueryJobMessage =
    m.copy(enqueuedAt = Stamps.notBefore(w.clock, queued.updatedAt), attempt = queued.attempt)

  test(
    "a last delivery that ends at its time limit before claiming never fails the live attempt another message of its job is running"
  ) {
    val w = new AsyncWorld(settings = SiblingSettings)
    val jobId = w.submit()("jobId").str
    val m = messages(w).head
    // An earlier worker requeued attempt 1: carrier C (attempt 2) enqueued, its own message acked.
    val first = w.jobs.queue.receive(5, 0).toOption.get.head
    val queued = requeuedOnce(w, jobId)
    w.jobs.queue.enqueue(carrier(w, m, queued)).toOption.get
    w.jobs.queue.ack(first).toOption.get
    drop(w)
    redeliver(w)
    drop(w)
    redeliver(w)
    // A late SQS duplicate of the old message: the wave is (X = C: attempt 2, receive 3 of 3, the
    // last delivery; Y = attempt 1, receive 1). X's message is of the job's attempt, so it is not
    // superseded: only the claim tells that the running attempt is not X's.
    w.jobs.queue.enqueue(m).toOption.get
    val race = new SiblingRace(w, queued, xSends = false)
    val outcomes = race.poll()
    assert(race.hang.wasInterrupted, "X's claim was cut off at X's job deadline")
    assert(race.hang.allExited())
    assert(race.ySawSettle.get(), s"X was settled while Y was running: $outcomes")
    // Before: JOB_TIME_LIMIT alone made X's settle treat the job as its own attempt, so it failed
    // Y's live attempt (FAILED TIMEOUT) and Y's SUCCEEDED write then lost its condition
    // (TERMINAL_WRITE_FAILED).
    assertEquals(
      outcomes,
      Vector[JobOutcome](
        JobOutcome.Unacked(jobId, "RUNNING_ELSEWHERE"),
        JobOutcome.Succeeded(jobId)
      )
    )
    assertEquals(race.failedWrites.get(), 0, "no FAILED write was attempted")
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Succeeded, 2))
    assertEquals(w.engine.calls.get(), 1)
    // X's message is left for SQS (beside the carrier Y enqueued before its claim).
    assertEquals(
      messages(w).map(_.attempt).zip(w.jobs.messages.map(_._3)),
      Vector(2 -> 3, 2 -> 0)
    )
    race.uninstall()
    // SQS redrives X instead of delivering it a 4th time; the drain only acknowledges it.
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Skipped(jobId, "ALREADY_FINISHED")))
    assertEquals(
      w.worker.drainDeadLetters(),
      Right(Vector(JobOutcome.Skipped(jobId, "ALREADY_FINISHED")))
    )
    assertEquals(w.jobs.messages, Vector.empty)
    assertEquals(dlq(w), Vector.empty)
    assertEquals(w.engine.calls.get(), 1)
  }

  test(
    "a last delivery of an older attempt that ends before claiming is acknowledged as superseded and never fails the attempt its carrier is running"
  ) {
    val w = new AsyncWorld(settings = SiblingSettings)
    val jobId = w.submit()("jobId").str
    val m = messages(w).head
    drop(w)
    redeliver(w)
    drop(w)
    redeliver(w)
    // An earlier worker requeued attempt 1 and enqueued carrier C (its acknowledgement failed): the
    // wave is (X = attempt 1, receive 3 of 3; Y = C, attempt 2). X's carrier enqueue hangs.
    val queued = requeuedOnce(w, jobId)
    w.jobs.queue.enqueue(carrier(w, m, queued)).toOption.get
    val race = new SiblingRace(w, queued, xSends = true)
    val outcomes = race.poll()
    assert(race.hang.wasInterrupted, "X's carrier enqueue was cut off at X's job deadline")
    assert(race.hang.allExited())
    assert(race.ySawSettle.get(), s"X was settled while Y was running: $outcomes")
    // X's hung send ends with StorageError.Timeout, which is not retryable, and the job queue's
    // retrier is RetryPolicy.noRetry anyway: X's carrier send is attempted exactly once, so it
    // leaves no second carrier behind (the queues are asserted empty below).
    assert(!StorageError.Timeout("interrupted").retryable)
    assertEquals(race.sends.get(), 1, "only X's carrier send, attempted once")
    // Attempt 2 is running under its own message (Y), so X is superseded and only acknowledged.
    assertEquals(
      outcomes,
      Vector[JobOutcome](JobOutcome.Skipped(jobId, "SUPERSEDED"), JobOutcome.Succeeded(jobId))
    )
    assertEquals(race.failedWrites.get(), 0, "no FAILED write was attempted")
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Succeeded, 2))
    assertEquals(w.engine.calls.get(), 1)
    assertEquals(w.jobs.messages, Vector.empty)
    assertEquals(dlq(w), Vector.empty)
  }

  test(
    "a last delivery of an older attempt that claimed the job and then overran is still settled as its own: FAILED (TIMEOUT), not skipped as superseded"
  ) {
    val w =
      new AsyncWorld(settings = WorkerSettings(2000L, 500L, 2, 5, 0, JobMaxReceiveCount, 500L))
    val jobId = w.submit()("jobId").str
    drop(w)
    redeliver(w)
    drop(w)
    redeliver(w)
    // The job was requeued to attempt 2 and has no carrier yet: the last delivery (attempt 1)
    // enqueues one, claims attempt 2, its workflow fails, and its own FAILED write hangs in the
    // store until the 2000 ms job bound interrupts it.
    val queued = requeuedOnce(w, jobId)
    w.engine.failWith = Some(WorkflowError.Internal("boom"))
    val hang = new Hang
    val held = new AtomicBoolean(false)
    w.jobs.slow.around = (t, item, proceed) =>
      if (
        t == LogicalTable.QueryJob && jobOf(item).exists(_.state == QueryJobState.Failed) &&
        held.compareAndSet(false, true)
      ) hang(proceed, Left(StorageError.Timeout("interrupted")))
      else proceed()
    val outcome =
      try w.poll()
      finally hang.release()
    assert(hang.wasInterrupted)
    // The message is older than the RUNNING attempt, but that attempt is the one this delivery
    // claimed: its settle ends it rather than leaving it to a takeover once stale.
    assertEquals(outcome, Vector(JobOutcome.Failed(jobId, "TIMEOUT")))
    val failed = job(w, jobId)
    assertEquals(
      (failed.state, failed.attempt, failed.error.map(_.code)),
      (QueryJobState.Failed, queued.attempt, Some("TIMEOUT"))
    )
    assertEquals(messages(w).map(_.attempt), Vector(2), "only the carrier it enqueued is left")
  }

  // ---- R2: an attempt's carrier is enqueued before any claim of it ------------------------------

  /** The answer the first run stored for `j`'s query and principal (servable to the worker). */
  private def storeAnswer(w: AsyncWorld, j: QueryJob): Unit = {
    val _ = w.engine.answers.put(j.queryId, j.principalId -> answerFor(j.queryId))
  }

  /**
   * The store answers the claim of `queued` (its QUEUED -> RUNNING write) with a failure after the
   * write has landed (its response is lost), once; every other write proceeds. `lost` tells that it
   * happened.
   */
  private def loseClaimResponse(w: AsyncWorld, queued: QueryJob, lost: AtomicBoolean): Unit =
    w.jobs.slow.around = (t, item, proceed) =>
      jobOf(item).filter(_ => t == LogicalTable.QueryJob) match {
        case Some(j)
            if j.state == QueryJobState.Running && j.version == queued.version + 1 &&
              lost.compareAndSet(false, true) =>
          proceed().flatMap(_ => Left(StorageError.Transient("response lost")))
        case _ => proceed()
      }

  test(
    "a last delivery of an older attempt completing a QUEUED job from its stored answer enqueues the carrier first: a claim whose response is lost never orphans the job"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    drop(w)
    redeliver(w)
    drop(w)
    redeliver(w)
    // A first run stored its answer, then its attempt 1 was requeued but the carrier enqueue failed
    // (REQUEUE_ENQUEUE_FAILED): QUEUED at attempt 2 with no carrier; the only message is attempt 1,
    // whose next receive (3 of 3) is its last delivery.
    val queued = requeuedOnce(w, jobId)
    storeAnswer(w, queued)
    val lost = new AtomicBoolean(false)
    loseClaimResponse(w, queued, lost)
    // The stored-answer claim lands but returns a failure, so it is not recorded and the settle
    // acknowledges the old message as superseded by the RUNNING attempt 2.
    assertEquals(w.poll(), Vector(JobOutcome.Skipped(jobId, "SUPERSEDED")))
    assert(lost.get(), "the claim's response was lost")
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Running, 2))
    // Before: no carrier was enqueued before the claim, so no message was left at all and the job
    // stayed RUNNING forever.
    assertEquals(
      messages(w).map(_.attempt),
      Vector(2),
      "attempt 2's carrier, enqueued before the claim"
    )
    w.jobs.slow.around = (_, _, proceed) => proceed()
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "RUNNING_ELSEWHERE")), "still live")
    redeliver(w)
    // Attempt 2 is now stale: the carrier's takeover completes it from the stored answer.
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Succeeded, 2))
    assertEquals(w.engine.calls.get(), 0, "the workflow never ran again")
    assertEquals(w.jobs.messages, Vector.empty)
    assertEquals(dlq(w), Vector.empty)
  }

  test(
    "a delivery of an older attempt that claims a QUEUED job for its stored answer and then fails its SUCCEEDED write leaves the carrier: the job still reaches SUCCEEDED"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    // As above, but the attempt-1 message's next receive is its first (not its last delivery).
    val queued = requeuedOnce(w, jobId)
    storeAnswer(w, queued)
    w.jobs.slow.failJobPuts.put("SUCCEEDED", 1)
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "TERMINAL_WRITE_FAILED")))
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Running, 2))
    // Before: no carrier, so the redelivered attempt-1 message was acknowledged as superseded and
    // the job stayed RUNNING forever.
    assertEquals(messages(w).map(_.attempt).sorted, Vector(1, 2), "the old message and the carrier")
    redeliver(w)
    // One wave: the carrier takes the stale attempt over and completes it from the stored answer;
    // the old message is acknowledged as superseded or, read after that, as finished.
    val outcomes = w.poll()
    assertEquals(outcomes.size, 2, outcomes.toString)
    assert(outcomes.contains(JobOutcome.Succeeded(jobId)), outcomes.toString)
    assert(
      outcomes.forall(o =>
        o == JobOutcome.Succeeded(jobId) || o == JobOutcome.Skipped(jobId, "SUPERSEDED") ||
          o == JobOutcome.Skipped(jobId, "ALREADY_FINISHED")
      ),
      outcomes.toString
    )
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Succeeded, 2))
    assertEquals(w.engine.calls.get(), 0, "the workflow never ran again")
    assertEquals(w.jobs.messages, Vector.empty)
  }

  test(
    "a last-delivery settle that claims a QUEUED attempt newer than its message enqueues that attempt's carrier first: a claim whose response is lost never orphans the job"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    drop(w)
    redeliver(w)
    drop(w)
    redeliver(w)
    val queued = requeuedOnce(w, jobId)
    storeAnswer(w, queued)
    // The handler's own read of the job fails (it never claims); its settle then claims attempt 2
    // for the stored answer, and that claim lands but returns a failure.
    val reads = new AtomicInteger(0)
    w.jobs.slow.aroundGet = (t, _, proceed) =>
      if (t == LogicalTable.QueryJob && reads.incrementAndGet() == 1)
        Left(StorageError.Transient("read failed"))
      else proceed()
    val lost = new AtomicBoolean(false)
    loseClaimResponse(w, queued, lost)
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "TERMINAL_WRITE_FAILED")))
    assert(lost.get(), "the settle's claim response was lost")
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Running, 2))
    // Before: the settle claimed without a carrier; the old message, redriven, was acknowledged as
    // superseded by the drain and the job stayed RUNNING forever.
    assertEquals(
      messages(w).map(_.attempt).sorted,
      Vector(1, 2),
      "the old message (redriven next) and attempt 2's carrier"
    )
    w.jobs.slow.aroundGet = (_, _, proceed) => proceed()
    w.jobs.slow.around = (_, _, proceed) => proceed()
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Succeeded, 2))
    assertEquals(
      w.worker.drainDeadLetters(),
      Right(Vector(JobOutcome.Skipped(jobId, "ALREADY_FINISHED")))
    )
    assertEquals(w.engine.calls.get(), 0)
    assertEquals(w.jobs.messages, Vector.empty)
    assertEquals(dlq(w), Vector.empty)
  }

  test(
    "a stored-answer completion of a QUEUED job whose carrier cannot be enqueued claims nothing: the job stays QUEUED and the message restarts it"
  ) {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    val queued = requeuedOnce(w, jobId)
    storeAnswer(w, queued)
    // The next queue call after the handler's read of the job (its carrier send) fails.
    val armed = new AtomicBoolean(true)
    w.jobs.slow.aroundGet = (t, _, proceed) => {
      val out = proceed()
      if (t == LogicalTable.QueryJob && armed.compareAndSet(true, false))
        w.jobs.mq.injectFailures(StorageError.Transient("send failed"))
      out
    }
    val puts = w.jobs.slow.jobPuts.get()
    assertEquals(w.poll(), Vector(JobOutcome.Unacked(jobId, "CARRIER_ENQUEUE_FAILED")))
    assertEquals(job(w, jobId), queued, "QUEUED at attempt 2, untouched")
    assertEquals(w.jobs.slow.jobPuts.get(), puts, "no claim was attempted")
    assertEquals(w.engine.storedReads.get(), 0)
    redeliver(w)
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)), "the old message completes it")
    assertEquals((job(w, jobId).state, job(w, jobId).attempt), (QueryJobState.Succeeded, 2))
    assertEquals(messages(w).map(_.attempt), Vector(2), "the carrier it enqueued first")
    assertEquals(w.poll(), Vector(JobOutcome.Skipped(jobId, "ALREADY_FINISHED")))
    assertEquals(w.engine.calls.get(), 0)
    assertEquals(w.jobs.messages, Vector.empty)
  }

  test("shutdown lets the job in flight finish within http.drainSeconds, then stops polling") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    // The job is held in its workflow until shutdown is waiting for it (before: a 700 ms sleep
    // raced against a 5 s drain).
    val entered = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    w.engine.onStage = st =>
      if (st == "audit") {
        entered.countDown()
        val _ = release.await(Wait, TimeUnit.SECONDS)
      }
    val runner = new WorkerRunner(w.worker, Wait.toInt, () => (), Vector.empty)
    val thread = new Thread(() =>
      runner.run(scholarchain.services.ops.WarmUpPolicy(1000L), new CapturingLog)
    )
    thread.setDaemon(true)
    thread.start()
    try {
      assert(entered.await(Wait, TimeUnit.SECONDS), "the job is in flight")
      val stopper = new Thread(() => runner.shutdown())
      stopper.setDaemon(true)
      stopper.start()
      // shutdown sets stop first, then waits for the wave: wait until it is waiting.
      val until = System.nanoTime() + Wait * 1000000000L
      while (
        stopper.getState != Thread.State.TIMED_WAITING && stopper.isAlive &&
        System.nanoTime() < until
      ) Thread.`yield`()
      assertEquals(stopper.getState, Thread.State.TIMED_WAITING, "shutdown waits for the job")
      assertEquals(job(w, jobId).state, QueryJobState.Running)
      release.countDown()
      stopper.join(Wait * 1000L)
      assert(!stopper.isAlive, "shutdown returned once the job finished")
      assertEquals(job(w, jobId).state, QueryJobState.Succeeded, "the in-flight job finished")
      thread.join(Wait * 1000L)
      assert(!thread.isAlive, "the poll loop ended")
    } finally release.countDown()
    val submitted = w.submit("After stop?")("jobId").str
    assertEquals(job(w, submitted).state, QueryJobState.Queued, "nothing polls after shutdown")
  }

  // ---- a progress write that lands late never fails the attempt's own write -------------------

  /**
   * Holds the first progress write in the store until the worker's own write out of RUNNING
   * (terminal or requeue) is about to be applied, then lets the progress write land first. The
   * worker's wait for the reporter (terminalReserveMs / 2) runs out meanwhile, so it re-reads the
   * job before the progress write lands: the exact interleaving of a loaded machine.
   */
  private def lateProgressWrite(w: AsyncWorld): Unit = {
    val inFlight = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val landed = new CountDownLatch(1)
    val heldProgress = new AtomicBoolean(false)
    val heldOwn = new AtomicBoolean(false)
    w.jobs.slow.around = (t, item, proceed) =>
      if (isProgress(t, item) && heldProgress.compareAndSet(false, true)) {
        inFlight.countDown()
        val _ = release.await(Wait, TimeUnit.SECONDS)
        val out = proceed()
        landed.countDown()
        out
      } else if (
        t == LogicalTable.QueryJob && jobOf(item).exists(_.state != QueryJobState.Running) &&
        heldProgress.get() && heldOwn.compareAndSet(false, true)
      ) {
        release.countDown()
        val _ = landed.await(Wait, TimeUnit.SECONDS)
        proceed()
      } else proceed()
    w.engine.onStage = st =>
      if (st == "audit") assert(inFlight.await(Wait, TimeUnit.SECONDS), "progress write in flight")
  }

  test(
    "a progress write that lands after the worker re-read the job never fails its terminal or requeue write"
  ) {
    // Before: the reporter's late write changed the job under the worker, whose conditional write
    // then failed: Unacked(TERMINAL_WRITE_FAILED / REQUEUE_WRITE_FAILED), the job stayed RUNNING
    // until redelivery and a takeover. This is the failure seen under load in "a non-retryable
    // workflow error fails the job at once".
    val failing = new AsyncWorld
    val failed = failing.submit()("jobId").str
    lateProgressWrite(failing)
    failing.engine.failWith = Some(WorkflowError.Internal("NPE at Planner.scala:7"))
    assertEquals(failing.poll(), Vector(JobOutcome.Failed(failed, "INTERNAL")))
    val f = job(failing, failed)
    assertEquals((f.state, f.stage), (QueryJobState.Failed, Some("audit")))
    assertEquals(f.error.map(_.message), Some("the query workflow failed"))

    val succeeding = new AsyncWorld
    val succeeded = succeeding.submit()("jobId").str
    lateProgressWrite(succeeding)
    assertEquals(succeeding.poll(), Vector(JobOutcome.Succeeded(succeeded)))
    val s = job(succeeding, succeeded)
    assertEquals((s.state, s.stage), (QueryJobState.Succeeded, Some("audit")))

    val requeueing = new AsyncWorld
    val requeued = requeueing.submit()("jobId").str
    lateProgressWrite(requeueing)
    requeueing.engine.failWith = Some(WorkflowError.AuditFailed("audit write throttled"))
    assertEquals(requeueing.poll(), Vector(JobOutcome.Requeued(requeued, 2)))
    assertEquals(job(requeueing, requeued).state, QueryJobState.Queued)
  }

  test(
    "a job changed by another worker is not overwritten by the retry after a late progress write"
  ) {
    // The other worker either finished the job or took it over as attempt 2 between the late
    // progress write and this worker's terminal write; the retry must not touch either.
    def run(other: (AsyncWorld, String) => Unit): (AsyncWorld, String, Vector[JobOutcome]) = {
      val w = new AsyncWorld
      val jobId = w.submit()("jobId").str
      val inFlight = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      val landed = new CountDownLatch(1)
      val heldProgress = new AtomicBoolean(false)
      val heldOwn = new AtomicBoolean(false)
      w.jobs.slow.around = (t, item, proceed) =>
        if (isProgress(t, item) && heldProgress.compareAndSet(false, true)) {
          inFlight.countDown()
          val _ = release.await(Wait, TimeUnit.SECONDS)
          val out = proceed()
          landed.countDown()
          out
        } else if (
          t == LogicalTable.QueryJob && jobOf(item).exists(_.state == QueryJobState.Failed) &&
          heldProgress.get() && heldOwn.compareAndSet(false, true)
        ) {
          release.countDown()
          val _ = landed.await(Wait, TimeUnit.SECONDS)
          other(w, jobId)
          proceed()
        } else proceed()
      w.engine.onStage = st =>
        if (st == "audit")
          assert(inFlight.await(Wait, TimeUnit.SECONDS), "progress write in flight")
      w.engine.failWith = Some(WorkflowError.Internal("boom"))
      (w, jobId, w.poll())
    }
    val (finished, f, fo) = run { (w, jobId) =>
      val cur = job(w, jobId)
      val _ = w.jobs.ledger.transition(cur, cur.succeed(Stamps.now(w.clock))).toOption.get
    }
    assertEquals(fo, Vector(JobOutcome.Unacked(f, "TERMINAL_WRITE_FAILED")))
    assertEquals(
      job(finished, f).state,
      QueryJobState.Succeeded,
      "the other worker's result stands"
    )
    val (taken, t, to) = run { (w, jobId) =>
      val cur = job(w, jobId)
      val q = w.jobs.ledger.transition(cur, cur.requeue(Stamps.now(w.clock))).toOption.get
      val _ = w.jobs.ledger.transition(q, q.start(Stamps.now(w.clock))).toOption.get
    }
    assertEquals(to, Vector(JobOutcome.Unacked(t, "TERMINAL_WRITE_FAILED")))
    val a2 = job(taken, t)
    assertEquals((a2.state, a2.attempt), (QueryJobState.Running, 2), "attempt 2 is not failed")
  }

  test("a fenced progress reporter starts no write after finish, even when its updater runs late") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    val running =
      w.jobs.ledger.transition(job(w, jobId), job(w, jobId).start(Stamps.now(w.clock))).toOption.get
    val pool = Executors.newSingleThreadExecutor()
    val gate = new CountDownLatch(1)
    try {
      // The reporter's updater waits behind this task, so it runs only after finish.
      pool.execute(() => { val _ = gate.await(Wait, TimeUnit.SECONDS) })
      val reporter = new ProgressReporter(w.jobs.ledger, running, w.clock, pool)
      reporter.start()
      reporter.stageCompleted("audit", 1L)
      assertEquals(reporter.finish(0L), None, "the updater has not run yet")
      gate.countDown()
      pool.shutdown()
      assert(pool.awaitTermination(Wait, TimeUnit.SECONDS), "the updater ran and ended")
      // Before: the late updater wrote the stage after finish, i.e. after the worker had re-read
      // the job for its terminal write.
      assertEquals(reporter.writes.get(), 0)
      assertEquals(job(w, jobId), running)
      assertEquals(
        reporter.lastStage,
        Some("audit"),
        "the stage is still known for the terminal write"
      )
    } finally {
      gate.countDown()
      val _ = pool.shutdownNow()
    }
  }
}
