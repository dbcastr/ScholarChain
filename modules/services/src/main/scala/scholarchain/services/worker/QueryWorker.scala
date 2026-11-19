package scholarchain.services.worker

import java.util.concurrent.{
  ArrayBlockingQueue, Callable, CountDownLatch, ExecutorService, Executors, Future, FutureTask,
  LinkedBlockingQueue, ThreadFactory, TimeUnit, TimeoutException
}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong, AtomicReference}

import scala.util.control.NonFatal

import scholarchain.core.config.ServicesRuntimeConfig
import scholarchain.core.model.{QueryJob, QueryJobError, QueryJobMessage, QueryJobState}
import scholarchain.rag.workflow.{StageListener, WorkflowError}
import scholarchain.services.app.{AbstentionLog, AnswerEngine, Stamps}
import scholarchain.services.http.LogSink
import scholarchain.services.resilience.{Bulkhead, BulkheadFailure}
import scholarchain.storage.common.{Clock, StorageError}
import scholarchain.storage.dynamodb.QueryJobLedgerRepository
import scholarchain.storage.queue.{DeadLetteredQueryJob, QueryJobQueue, ReceivedQueryJob}

/**
 * Bounds of the query worker, from `servicesRuntime.query` and `operations` (see
 * `Composition.workerSettings`):
 *   - `maxTimeoutMs` (`query.maxTimeoutMs`): the whole handling of one wave of jobs (ledger reads
 *     and writes, the workflow, the acknowledgement, and the settling of the wave's last
 *     deliveries) is bounded by it, as is the work done for a receive or a dead-letter drain after
 *     `stop` is set (see [[QueryWorker]]). `core`'s job visibility rule
 *     (`jobVisibilityTimeoutSeconds * 1000 > worstCaseJobBatchMs`) and drain rule
 *     (`http.drainSeconds * 1000 > maxTimeoutMs`) assume exactly this bound.
 *   - `terminalReserveMs` (`query.timeoutMs`, the per-call store time limit): kept back from the
 *     workflow's share of the budget for the terminal ledger write, and kept back once more from a
 *     last delivery's job for settling it (see `core`'s `QueryServiceConfig` doc). A last
 *     delivery's workflow therefore gets at most [[lastDeliveryWorkflowBudgetMs]] `= maxTimeoutMs -
 *     2 * terminalReserveMs` (`core`'s `ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs`).
 *   - `workflowDeadlineMs` (`operations.synchronousDeadlineMs`): the rag workflow's own deadline.
 *   - `concurrency` (`query.workerConcurrency`), `receiveBatchSize` (`query.jobReceiveBatchSize`),
 *     `receiveWaitSeconds` (`query.jobReceiveWaitTimeSeconds`).
 *   - `maxAttempts` (`query.jobMaxReceiveCount`, the same key that makes a delivery the last one,
 *     `ReceivedQueryJob.lastReceive`): a retryable failure requeues the job (attempt + 1) only
 *     while `attempt < maxAttempts`; then the job FAILS.
 *
 * Construction mirrors `core`'s configuration rules on the last-delivery budget, so a worker whose
 * settings would fail jobs without running them refuses to start (`Composition.worker` returns the
 * error, and the process exits at startup) instead:
 *   - `core` in-section rule `2 * query.timeoutMs < query.maxTimeoutMs`: here
 *     `lastDeliveryWorkflowBudgetMs > 0`, so a last delivery can run its workflow at all;
 *   - `core` cross-section rule (`ServicesRuntimeConfig.checkOperations`) `query.maxTimeoutMs - 2 *
 *     query.timeoutMs > operations.synchronousDeadlineMs`: here `lastDeliveryWorkflowBudgetMs >
 *     workflowDeadlineMs`, so a last delivery's budget covers a full workflow and the workflow's
 *     own deadline (with its audited abstention) fires before the worker's time limit. Like `core`,
 *     it does not budget the ledger calls made before the workflow starts.
 * Both time values are within `1..Int.MaxValue` (`core` keeps them within 1..300000), so the budget
 * is computed by `core`'s own formula.
 */
final case class WorkerSettings(
    maxTimeoutMs: Long,
    terminalReserveMs: Long,
    concurrency: Int,
    receiveBatchSize: Int,
    receiveWaitSeconds: Int,
    maxAttempts: Int,
    workflowDeadlineMs: Long
) {
  require(maxTimeoutMs >= 1L && maxTimeoutMs <= Int.MaxValue, "maxTimeoutMs 1..Int.MaxValue")
  require(
    terminalReserveMs >= 1L && terminalReserveMs <= Int.MaxValue,
    "terminalReserveMs (query.timeoutMs) 1..Int.MaxValue"
  )
  require(
    workflowDeadlineMs >= 1L && workflowDeadlineMs <= Int.MaxValue,
    "workflowDeadlineMs (operations.synchronousDeadlineMs) 1..Int.MaxValue"
  )

  /** `core`'s `ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs` of these settings. */
  val lastDeliveryWorkflowBudgetMs: Long =
    ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs(maxTimeoutMs.toInt, terminalReserveMs.toInt)

  require(
    lastDeliveryWorkflowBudgetMs > 0L,
    s"2 * terminalReserveMs (query.timeoutMs $terminalReserveMs) must be < maxTimeoutMs " +
      s"($maxTimeoutMs), the core rule 2 * query.timeoutMs < query.maxTimeoutMs: a last delivery's " +
      s"workflow would get $lastDeliveryWorkflowBudgetMs ms"
  )
  require(
    lastDeliveryWorkflowBudgetMs > workflowDeadlineMs,
    s"maxTimeoutMs - 2 * terminalReserveMs = $lastDeliveryWorkflowBudgetMs ms must be > " +
      s"workflowDeadlineMs (operations.synchronousDeadlineMs $workflowDeadlineMs), the core rule " +
      "query.maxTimeoutMs - 2 * query.timeoutMs > operations.synchronousDeadlineMs: a last " +
      "delivery's workflow budget must cover a full workflow"
  )
  require(concurrency >= 1 && concurrency <= 64, "concurrency 1..64")
  require(receiveBatchSize >= 1 && receiveBatchSize <= 10, "receiveBatchSize 1..10")
  require(receiveWaitSeconds >= 0 && receiveWaitSeconds <= 20, "receiveWaitSeconds 0..20")
  require(maxAttempts >= 1, "maxAttempts >= 1")
}

/** How the handling of one received job message ended. `acked`: the message was deleted. */
enum JobOutcome(val acked: Boolean) {
  case Succeeded(jobId: String) extends JobOutcome(true)
  case Failed(jobId: String, code: String) extends JobOutcome(true)
  case Requeued(jobId: String, attempt: Int) extends JobOutcome(true)

  /** Nothing to do (finished, superseded, unknown, or a message that does not match its job). */
  case Skipped(jobId: String, reason: String) extends JobOutcome(true)

  /** Not acknowledged: SQS redelivers it after the visibility timeout. */
  case Unacked(jobId: String, reason: String) extends JobOutcome(false)
}

/**
 * Reports workflow stages to the job ledger without ever slowing the workflow down. The listener
 * call only records the latest stage and signals a single-slot queue (it never blocks and never
 * throws); one updater task writes `RUNNING -> RUNNING` progress transitions for the latest stage
 * not yet written, so updates coalesce: at most one write is in flight, intermediate stages may be
 * skipped, and the number of writes is bounded by the number of stages. A transition that loses a
 * race (CONDITION_FAILED: the job changed under this worker) stops all further updates; any other
 * failure skips that update. [[finish]] fences the reporter (no write starts after it is called;
 * the caller's terminal write carries the last stage) and returns the latest stored job once the
 * write in flight, if any, has ended.
 */
final class ProgressReporter(
    ledger: QueryJobLedgerRepository,
    initial: QueryJob,
    clock: Clock,
    pool: ExecutorService
) extends StageListener {
  private object Tick
  private val latest = new AtomicReference[String](null)
  private val signal = new ArrayBlockingQueue[AnyRef](1)
  private val stopped = new AtomicBoolean(false)
  private val fenced = new AtomicBoolean(false)
  private val done = new CountDownLatch(1)
  private val current = new AtomicReference[QueryJob](initial)
  @volatile private var lost = false
  val writes = new AtomicInteger(0)

  def stageCompleted(stage: String, millis: Long): Unit = {
    latest.set(stage)
    val _ = signal.offer(Tick)
  }

  def lastStage: Option[String] = Option(latest.get())

  /** Starts the updater; when the pool refuses, progress is simply not reported. */
  def start(): Unit =
    try
      pool.execute(new Runnable {
        def run(): Unit =
          try {
            var finished = false
            while (!finished) {
              val _ = signal.take()
              flush()
              finished = stopped.get()
            }
          } catch { case _: InterruptedException => () }
          finally done.countDown()
      })
    catch { case NonFatal(_) => done.countDown() }

  private def flush(): Unit =
    try {
      val stage = latest.get()
      val cur = current.get()
      if (stage != null && !lost && !fenced.get() && !cur.stage.contains(stage)) {
        ledger.transition(cur, cur.progress(stage, Stamps.notBefore(clock, cur.updatedAt))) match {
          case Right(next) =>
            current.set(next)
            val _ = writes.incrementAndGet()
          case Left(_: StorageError.ConditionFailed) => lost = true
          case Left(_) => ()
        }
      }
    } catch { case NonFatal(_) => () }

  /**
   * Fences and stops the updater, waiting at most `waitMs` for a write already in flight. Returns
   * the job as last stored by this reporter, or None when that write has not ended (the caller
   * re-reads; the write may still land afterwards, at most this one).
   */
  def finish(waitMs: Long): Option[QueryJob] = {
    fenced.set(true)
    stopped.set(true)
    val _ = signal.offer(Tick)
    if (done.await(math.max(0L, waitMs), TimeUnit.MILLISECONDS)) Some(current.get()) else None
  }
}

/**
 * The asynchronous query worker (`QueryWorkerMain`): consumes `query-job-message-v1` messages from
 * the job queue and moves each job through the `query-job-v1` ledger, QUEUED -> RUNNING ->
 * (progress) -> SUCCEEDED | FAILED, or back to QUEUED (attempt + 1) for a retryable failure.
 *
 * Delivery is at least once, so the ledger, not the message, decides what to do (the `core`
 * stale-attempt rule, see `QueryJobMessage`):
 *   - unknown job, message not matching its job, or a finished job: acknowledged and skipped;
 *   - QUEUED: claimed by the conditional QUEUED -> RUNNING transition (a lost race leaves the
 *     message unacknowledged), then run. A message older than the job's attempt first enqueues a
 *     message for the job's current attempt (its carrier), before any claim; if that enqueue fails
 *     the job stays QUEUED, unclaimed, and the message unacknowledged;
 *   - RUNNING with a newer attempt than the message (`QueryJobMessage.isSuperseded`): skipped;
 *   - RUNNING and last updated within `maxTimeoutMs`: another worker owns it; left unacknowledged;
 *   - RUNNING and older than `maxTimeoutMs`: its worker exceeded the whole-job bound, so it is
 *     gone; taken over by RUNNING -> QUEUED (attempt + 1), a carrier message for the new attempt,
 *     then QUEUED -> RUNNING, or FAILED (`ATTEMPTS_EXHAUSTED`) when the attempts are used up.
 * Carriers keep the stale-attempt rule sound. Every claim of an attempt (QUEUED -> RUNNING: a
 * start, a stored-answer completion, or a settle) is made for a message of that attempt or, when
 * the message is older, only after the attempt's carrier was enqueued, so it holds even when the
 * claim's write lands but its result is lost. A message of a known job is acknowledged only once
 * that job is finished or past the message's attempt (each newer attempt with its carrier enqueued
 * as above), or after a fresh copy of it was enqueued. So every RUNNING attempt has a message of
 * its own attempt, in the job queue or (redriven) its dead-letter queue, until it finishes: a
 * message with an older attempt really is superseded, and acknowledging it can never leave a
 * running job without a message to recover it. This invariant covers the worker's claims. The one
 * exception is the Query API's unkeyed `failUnqueued` cleanup (`QueryService`): when its enqueue
 * failed and its QUEUED -> RUNNING write was applied but its RUNNING -> FAILED write was not, the
 * job stays RUNNING with no message, but its ID was never returned to a client, and it expires by
 * its ledger TTL.
 *
 * Before a takeover or a rerun (a QUEUED job past attempt 1, after its carrier as above), a
 * servable answer already stored for the job's query and principal (`AnswerEngine.stored`)
 * completes the job SUCCEEDED without running the workflow again (a first run whose terminal write
 * or acknowledgement failed).
 *
 * Every job reaches a terminal state:
 *   - the last delivery (`ReceivedQueryJob.lastReceive`: SQS redrives instead of delivering again)
 *     of a message whose handling would leave it unacknowledged is settled now: the job is re-read
 *     and moved to SUCCEEDED (servable answer stored) or FAILED (`TIMEOUT` after a time limit,
 *     otherwise `DELIVERY_EXHAUSTED`), then the message is acknowledged. A job another live worker
 *     is running is left to the dead-letter drain. The settle may end a recently updated RUNNING
 *     attempt only when it is this delivery's own: this delivery's QUEUED -> RUNNING write claimed
 *     that very attempt ([[QueryWorker.Claim]]) and its handling then ended at its time limit, by a
 *     worker exception, or with its own terminal or requeue write failed. A delivery that never
 *     claimed (its task never started, or it ended before its claim) is settled like any other
 *     message: a RUNNING attempt newer than the message is acknowledged as superseded (that attempt
 *     still has a message of its own, see carriers above), and a live one of the same attempt is
 *     left to the dead-letter drain. A settle that claims a QUEUED attempt newer than the message
 *     enqueues that attempt's carrier first, as a start does. A last delivery's job has its own
 *     deadline, `terminalReserveMs` before the wave's, where it is interrupted if it overruns; its
 *     settling starts as soon as that job ends (its handling returns, or its deadline passes),
 *     whatever the other jobs of the wave are doing, and runs until the wave's deadline. So every
 *     last delivery has at least `terminalReserveMs` to be settled. A settle not finished by the
 *     wave deadline is interrupted and its message left unacknowledged (`SETTLE_TIME_LIMIT`). That
 *     is safe: every write is conditional, and SQS redrives the message to the dead-letter queue,
 *     whose drain settles the job;
 *   - the dead-letter drain ([[drainDeadLetters]], one bounded receive per poll) does the same for
 *     redriven messages (lost workers, crashed processes): FAILED (`DELIVERY_EXHAUSTED`) or
 *     SUCCEEDED for a non-terminal job, a fresh carrier for a QUEUED job whose dead letter is of an
 *     older attempt, and only an acknowledgement for a finished or superseded job; a job still
 *     running elsewhere keeps its dead letter, which returns after the visibility timeout.
 * Every terminal write is a conditional ledger transition; a lost race re-reads the job (at most
 * [[QueryWorker.SettleRounds]] times).
 *
 * Stopping: once `stop` is set the worker starts no new wave and no job from a receive that returns
 * afterwards. Such a message is left for SQS to redeliver. A last delivery among them is handed on
 * as a fresh copy (`release`, so the deployment does not use up the job's last delivery) only on a
 * best-effort basis: the hand-off is bounded by the same stop deadline as all other work after
 * `stop` (below), because `core`'s drain rule budgets nothing beyond it. A last delivery whose
 * hand-off does not start before that deadline, or is cut off or fails, is left unacknowledged
 * (`STOPPING`): SQS redrives it to the dead-letter queue and the drain FAILS the job
 * (`DELIVERY_EXHAUSTED`, retryable, visible through the Jobs API), so the job loses its last run to
 * the deployment. That happens notably
 *   - for a later wave of the same receive (`receiveBatchSize > concurrency`) when `stop` is set
 *     while the wave in flight runs to its deadline: the later wave's hand-offs share that
 *     deadline;
 *   - for a receive that returns after `stop` was set once `maxTimeoutMs` has passed since the
 *     instant before it (a long poll, possible whenever `receiveWaitSeconds * 1000 >=
 *     maxTimeoutMs`, which `core` allows): its hand-offs never start.
 *
 * Bounds: messages are handled in waves of at most `concurrency` jobs. A wave's whole handling,
 * settling included, ends by its deadline, `maxTimeoutMs` after it starts: a job, settle, hand-off,
 * or dead letter that overruns its deadline is interrupted, and one whose task reaches a thread
 * only after its deadline does nothing ([[QueryWorker.startBy]]); either way its message is left
 * unacknowledged with its time-limit outcome. The workflow gets `maxTimeoutMs - terminalReserveMs`
 * minus what was already spent, and a last delivery's workflow one more `terminalReserveMs` less,
 * which [[WorkerSettings]] keeps above the workflow deadline. All work after `stop` ends within
 * `maxTimeoutMs` of the last instant `stop` was seen unset, which precedes SIGTERM: the wave in
 * flight by its own deadline (it started at that instant), and the hand-off of last deliveries and
 * a dead-letter drain under that same deadline (`STOPPING` or `DEAD_LETTER_TIME_LIMIT` when cut
 * off). So the drain rule holds for everything the worker does, and every message of a receive is
 * handled or abandoned within the visibility rule's `rounds * maxTimeoutMs`. Interruption is
 * cooperative: a store call that ignores interrupts (an SDK socket read, for example) can still
 * complete after its deadline; every such write is conditional, so a deadline bounds what the
 * worker waits for and reports, not the instant a late write can land. Logs carry job and query
 * IDs, attempts, and outcome codes, never the question.
 */
final class QueryWorker(
    queue: QueryJobQueue,
    ledger: QueryJobLedgerRepository,
    engine: AnswerEngine,
    settings: WorkerSettings,
    clock: Clock,
    log: LogSink
) {
  private val counter = new AtomicInteger(0)
  private def pool(name: String): ExecutorService =
    Executors.newFixedThreadPool(
      settings.concurrency,
      new ThreadFactory {
        def newThread(r: Runnable): Thread = {
          val t = new Thread(r, s"query-worker-$name-${counter.incrementAndGet()}")
          t.setDaemon(true)
          t
        }
      }
    )
  private val handlers = pool("job")
  private val settlers = pool("settle")
  private val reporters = pool("progress")
  private val workflow = new Bulkhead("query-worker-workflow", settings.concurrency, 0)
  val handled = new AtomicLong(0L)

  private def line(event: String, fields: (String, ujson.Value)*): String =
    ujson.write(ujson.Obj.from(
      Vector("event" -> ujson.Str(event), "service" -> ujson.Str("query-worker")) ++ fields
    ))

  private def logOutcome(event: String, m: QueryJobMessage, receiveCount: Int, o: JobOutcome)
      : Unit = {
    val _ = handled.incrementAndGet()
    log.info(line(
      event,
      "jobId" -> ujson.Str(m.jobId),
      "queryId" -> ujson.Str(m.queryId),
      "messageAttempt" -> ujson.Num(m.attempt.toDouble),
      "receiveCount" -> ujson.Num(receiveCount.toDouble),
      "outcome" -> ujson.Str(o.productPrefix),
      "acked" -> ujson.Bool(o.acked),
      "detail" -> ujson.Str(o match {
        case JobOutcome.Failed(_, c) => c
        case JobOutcome.Skipped(_, c) => c
        case JobOutcome.Unacked(_, c) => c
        case JobOutcome.Requeued(_, a) => s"attempt-$a"
        case JobOutcome.Succeeded(_) => ""
      })
    ))
  }

  /** One receive and the handling of every message it returned (never stops). */
  def pollOnce(): Either[StorageError, Vector[JobOutcome]] = pollOnce(new AtomicBoolean(false))

  /**
   * One receive and the handling of every message it returned, in waves of at most `concurrency`;
   * no wave starts once `stop` is set (see the class comment). The caller has seen `stop` unset
   * just before calling.
   */
  def pollOnce(stop: AtomicBoolean): Either[StorageError, Vector[JobOutcome]] =
    poll(stop, System.nanoTime())

  /**
   * [[pollOnce]], where `seen` (nanoTime) is the last instant `stop` was seen unset: work done once
   * `stop` is set ends within `maxTimeoutMs` of it.
   */
  private def poll(stop: AtomicBoolean, seen: Long): Either[StorageError, Vector[JobOutcome]] =
    queue.receive(settings.receiveBatchSize, settings.receiveWaitSeconds).map { received =>
      received.grouped(settings.concurrency).toVector.foldLeft(
        (seen, Vector.empty[JobOutcome])
      ) { case ((last, done), wave) =>
        val now = System.nanoTime()
        if (stop.get()) (last, done ++ releaseWave(wave, last + nanos(settings.maxTimeoutMs)))
        else (now, done ++ runWave(wave, now))
      }._2
    }

  /**
   * One wave (see the class comment). Each job runs on the handler pool under its own deadline. The
   * calling thread waits for whichever comes first, a job ending or the earliest pending job
   * deadline (where that job is interrupted), so each job's outcome is decided as soon as the job
   * ends or runs out of time, in that order rather than wave order, and a last delivery left
   * unacknowledged starts settling at that moment. Settles are collected at the wave deadline.
   */
  private def runWave(wave: Vector[ReceivedQueryJob], start: Long): Vector[JobOutcome] = {
    val deadline = start + nanos(settings.maxTimeoutMs)
    // A last delivery may have to be settled once its job has ended: its job keeps one reserve back.
    val deadlines = wave.map(r =>
      if (r.lastReceive) deadline - nanos(settings.terminalReserveMs) else deadline
    )
    def timeLimit(i: Int) = JobOutcome.Unacked(wave(i).message.jobId, "JOB_TIME_LIMIT")
    def failed(i: Int) = JobOutcome.Unacked(wave(i).message.jobId, "WORKER_EXCEPTION")
    val ended = new LinkedBlockingQueue[Integer]()
    val claims = wave.map(_ => new QueryWorker.Claim)
    val jobs = wave.indices.toVector.map { i =>
      submit(
        handlers,
        () =>
          QueryWorker.startBy(deadlines(i), timeLimit(i))(handle(wave(i), deadlines(i), claims(i))),
        () => { val _ = ended.offer(Integer.valueOf(i)) }
      )
    }
    val outcomes = Array.fill[Option[JobOutcome]](wave.size)(None)
    val settles = Array.fill[Option[Launched]](wave.size)(None)
    def decide(i: Int, o: JobOutcome): Unit = {
      outcomes(i) = Some(o)
      o match {
        case JobOutcome.Unacked(jobId, reason)
            if wave(i).lastReceive && reason != QueryWorker.RunningElsewhere =>
          settles(i) = Some(launch(
            deadline,
            Bounded(
              () => lastDelivery(wave(i), jobId, reason, claims(i)),
              JobOutcome.Unacked(jobId, "SETTLE_TIME_LIMIT")
            )
          ))
        case _ => ()
      }
    }
    var pending = Set.empty[Int]
    jobs.zipWithIndex.foreach {
      case (Some(_), i) => pending += i
      case (None, i) => decide(i, failed(i))
    }
    while (pending.nonEmpty) {
      val wait = pending.iterator.map(deadlines).min - System.nanoTime()
      val next: Integer = if (wait > 0L) ended.poll(wait, TimeUnit.NANOSECONDS) else null
      if (next != null) {
        val i = next.intValue
        if (pending(i)) {
          pending -= i
          decide(i, outcomeOf(jobs(i).get, failed(i)))
        }
      } else {
        val now = System.nanoTime()
        pending.filter(i => now - deadlines(i) >= 0L).foreach { i =>
          pending -= i
          val f = jobs(i).get
          // Interrupted if running, never run if not started; a job that just ended keeps its outcome.
          decide(i, if (f.cancel(true)) timeLimit(i) else outcomeOf(f, failed(i)))
        }
      }
    }
    wave.indices.toVector.map { i =>
      val o = settles(i).fold(outcomes(i).getOrElse(failed(i)))(collect(deadline, _))
      logOutcome("job", wave(i).message, wave(i).receiveCount, o)
      o
    }
  }

  /** A wave received while stopping: never started; last deliveries are handed on by `deadline`. */
  private def releaseWave(wave: Vector[ReceivedQueryJob], deadline: Long): Vector[JobOutcome] = {
    val outcomes = bounded(
      deadline,
      wave.map { r =>
        val stopping = JobOutcome.Unacked(r.message.jobId, "STOPPING")
        if (r.lastReceive) Left(Bounded(() => release(r), stopping)) else Right(stopping)
      }
    )
    wave.zip(outcomes).map { case (r, o) =>
      logOutcome("job", r.message, r.receiveCount, o)
      o
    }
  }

  /**
   * One bounded receive from the job dead-letter queue (at most `receiveBatchSize`, no long poll)
   * and the handling of every dead letter it returned (see the class comment), all within
   * `maxTimeoutMs`.
   */
  def drainDeadLetters(): Either[StorageError, Vector[JobOutcome]] = drain(System.nanoTime())

  /** [[drainDeadLetters]], ending within `maxTimeoutMs` of `seen` (see [[poll]]). */
  private def drain(seen: Long): Either[StorageError, Vector[JobOutcome]] =
    queue.receiveDeadLetters(settings.receiveBatchSize, 0).map { letters =>
      val outcomes = bounded(
        seen + nanos(settings.maxTimeoutMs),
        letters.map(d =>
          Left(Bounded(
            () => deadLetter(d),
            JobOutcome.Unacked(d.message.jobId, "DEAD_LETTER_TIME_LIMIT")
          ))
        )
      )
      letters.zip(outcomes).map { case (d, o) =>
        logOutcome("dead_letter", d.message, d.receiveCount, o)
        o
      }
    }

  /**
   * Polls (and drains the dead-letter queue) until `stop` is set; a failed receive backs off for
   * the long-poll wait (at least 1 s). The instant before each check of `stop` bounds the work that
   * check lets start (see the class comment).
   */
  def run(stop: AtomicBoolean): Unit = {
    var seen = System.nanoTime()
    while (!stop.get()) {
      poll(stop, seen) match {
        case Right(_) => ()
        case Left(e) =>
          log.warn(line("receive_failed", "code" -> ujson.Str(e.code)))
          try Thread.sleep(math.max(1, settings.receiveWaitSeconds) * 1000L)
          catch { case _: InterruptedException => stop.set(true) }
      }
      seen = System.nanoTime()
      if (!stop.get())
        drain(seen).left.foreach(e =>
          log.warn(line("dead_letter_receive_failed", "code" -> ujson.Str(e.code)))
        )
      seen = System.nanoTime()
    }
  }

  def close(): Unit = {
    handlers.shutdownNow()
    settlers.shutdownNow()
    reporters.shutdownNow()
    workflow.shutdown()
  }

  private def remainingMs(deadline: Long): Long = (deadline - System.nanoTime()) / 1000000L

  private def nanos(ms: Long): Long = ms * 1000000L

  /** A task to run within a deadline, and its outcome when it does not finish in time. */
  private final case class Bounded(task: () => JobOutcome, late: JobOutcome)

  /**
   * A [[Bounded]] task submitted to the settle pool (None: refused, or its deadline had passed).
   */
  private final case class Launched(late: JobOutcome, future: Option[Future[JobOutcome]])

  /**
   * `task` submitted to `on` (`onDone` runs once it has ended or been cancelled), or None when the
   * pool refuses it (it is closed).
   */
  private def submit(on: ExecutorService, task: () => JobOutcome, onDone: () => Unit = () => ())
      : Option[Future[JobOutcome]] = {
    val f = new FutureTask[JobOutcome](new Callable[JobOutcome] {
      def call(): JobOutcome = task()
    }) {
      override protected def done(): Unit = onDone()
    }
    try {
      on.execute(f)
      Some(f)
    } catch { case NonFatal(_) => None }
  }

  /** The outcome of an ended `f`, or `failed` if it threw or was cancelled. */
  private def outcomeOf(f: Future[JobOutcome], failed: => JobOutcome): JobOutcome =
    try f.get()
    catch { case NonFatal(_) => failed }

  /**
   * The outcome of `f` by `deadline` (nanoTime): `late` once the deadline has passed (`f` is
   * cancelled: interrupted if running, never run if not started), `failed` if it threw.
   */
  private def await(
      f: Future[JobOutcome],
      deadline: Long,
      late: => JobOutcome,
      failed: => JobOutcome
  ): JobOutcome =
    try f.get(math.max(1L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
    catch {
      case _: TimeoutException =>
        val _ = f.cancel(true)
        late
      case NonFatal(_) => failed
    }

  /**
   * Starts `b` on the settle pool now, unless `deadline` has passed (see [[QueryWorker.startBy]]).
   */
  private def launch(deadline: Long, b: Bounded): Launched =
    Launched(
      b.late,
      if (System.nanoTime() - deadline >= 0L) None
      else submit(settlers, () => QueryWorker.startBy(deadline, b.late)(b.task()))
    )

  /** The outcome of a launched task by `deadline` (its `late` outcome once that has passed). */
  private def collect(deadline: Long, l: Launched): JobOutcome =
    l.future.fold(l.late)(await(_, deadline, l.late, l.late))

  /**
   * Runs every `Left` task in parallel on the settle pool, all bounded by one `deadline`, and
   * returns the outcomes in order (a `Right` is already decided). A task whose thread picks it up
   * only after the deadline does nothing; a task not finished by it, refused, or failing ends as
   * its `late` outcome.
   */
  private def bounded(deadline: Long, items: Vector[Either[Bounded, JobOutcome]])
      : Vector[JobOutcome] =
    items.map(_.left.map(launch(deadline, _))).map {
      case Right(o) => o
      case Left(l) => collect(deadline, l)
    }

  private def ts(after: String): String = Stamps.notBefore(clock, after)

  private def stale(job: QueryJob): Boolean =
    Stamps.ageMs(clock, job.updatedAt).forall(_ >= settings.maxTimeoutMs)

  private def ack(r: ReceivedQueryJob, o: JobOutcome): JobOutcome =
    queue.ack(r) match {
      case Right(()) => o
      case Left(_) => JobOutcome.Unacked(r.message.jobId, "ACK_FAILED")
    }

  /** The message for `job`'s current attempt, enqueued now. */
  private def carrierOf(m: QueryJobMessage, job: QueryJob): QueryJobMessage =
    m.copy(enqueuedAt = ts(job.updatedAt), attempt = job.attempt)

  /**
   * What must precede any claim (QUEUED -> RUNNING) of `job` made on behalf of message `m`: when
   * `m` is older than the QUEUED attempt, that attempt's carrier, enqueued now (a Left leaves the
   * job QUEUED and unclaimed); otherwise nothing (`m` is itself of the attempt it would claim, or
   * the job is not QUEUED). This keeps the carrier invariant (see the class comment) for every
   * claim, whatever happens to the claim's write.
   */
  private def carry(m: QueryJobMessage, job: QueryJob): Either[StorageError, Unit] =
    if (job.state != QueryJobState.Queued || m.attempt >= job.attempt) Right(())
    else queue.enqueue(carrierOf(m, job)).map(_ => ())

  /** Handles one message (see the class comment); `deadline` bounds the whole job (nanoTime). */
  def handle(r: ReceivedQueryJob, deadline: Long): JobOutcome =
    handle(r, deadline, new QueryWorker.Claim)

  /** [[handle]], recording in `claim` the attempt this delivery claims, if it claims one. */
  private def handle(r: ReceivedQueryJob, deadline: Long, claim: QueryWorker.Claim): JobOutcome = {
    val m = r.message
    ledger.get(m.jobId) match {
      case Left(_) => JobOutcome.Unacked(m.jobId, "LEDGER_READ_FAILED")
      case Right(None) => ack(r, JobOutcome.Skipped(m.jobId, "UNKNOWN_JOB"))
      case Right(Some(job)) =>
        if (QueryJobMessage.checkAgainst(m, job).nonEmpty)
          ack(r, JobOutcome.Skipped(m.jobId, "MESSAGE_MISMATCH"))
        else if (job.state.terminal) ack(r, JobOutcome.Skipped(m.jobId, "ALREADY_FINISHED"))
        else
          job.state match {
            case QueryJobState.Queued =>
              // Both claims below (a start, or a stored-answer completion) come after the carrier.
              val claimAndRun = () =>
                if (job.attempt > 1) storedFirst(r, job, claim)(start(r, job, deadline, claim))
                else start(r, job, deadline, claim)
              carry(m, job) match {
                case Left(_) => JobOutcome.Unacked(m.jobId, "CARRIER_ENQUEUE_FAILED")
                case Right(()) => claimAndRun()
              }
            case _ if QueryJobMessage.isSuperseded(m, job) =>
              ack(r, JobOutcome.Skipped(m.jobId, "SUPERSEDED"))
            case _ if !stale(job) => JobOutcome.Unacked(m.jobId, QueryWorker.RunningElsewhere)
            case _ => storedFirst(r, job, claim)(takeOver(r, job, deadline, claim))
          }
    }
  }

  /** A stale RUNNING job: requeued to the next attempt with its carrier, then started. */
  private def takeOver(r: ReceivedQueryJob, job: QueryJob, deadline: Long, claim: QueryWorker.Claim)
      : JobOutcome =
    if (job.attempt >= settings.maxAttempts) fail(r, job, JobError.Abandoned)
    else
      ledger.transition(job, job.requeue(ts(job.updatedAt))) match {
        case Left(_) => JobOutcome.Unacked(job.jobId, "TAKEOVER_LOST")
        case Right(queued) =>
          queue.enqueue(carrierOf(r.message, queued)) match {
            // The job is QUEUED with no carrier; this message, redelivered, enqueues it again.
            case Left(_) => JobOutcome.Unacked(job.jobId, "CARRIER_ENQUEUE_FAILED")
            case Right(_) => start(r, queued, deadline, claim)
          }
      }

  /**
   * Before a rerun or takeover: a servable answer already stored for the job's query and principal
   * completes the job without running the workflow again; a failed read leaves the message for
   * later; no stored answer (or one rag refuses to serve) continues with `otherwise`. A QUEUED job
   * claimed on the way is recorded in `claim`; the caller has already enqueued its carrier when `r`
   * is older than the job's attempt ([[carry]]).
   */
  private def storedFirst(r: ReceivedQueryJob, job: QueryJob, claim: QueryWorker.Claim)(
      otherwise: => JobOutcome
  ): JobOutcome =
    engine.stored(job.queryId, job.principalId) match {
      case Right(_) =>
        succeedNow(job, claim.record) match {
          case Right(_) => ack(r, JobOutcome.Succeeded(job.jobId))
          case Left(_: StorageError.ConditionFailed) => JobOutcome.Unacked(job.jobId, "LOST_RACE")
          case Left(_) => JobOutcome.Unacked(job.jobId, "TERMINAL_WRITE_FAILED")
        }
      case Left(n) if n.code == QueryWorker.ReadFailed =>
        JobOutcome.Unacked(job.jobId, "STORED_READ_FAILED")
      case Left(_) => otherwise
    }

  /**
   * QUEUED -> RUNNING -> SUCCEEDED, or RUNNING -> SUCCEEDED (same attempt), conditionally;
   * `claimed` gets the RUNNING job when the QUEUED -> RUNNING write succeeded.
   */
  private def succeedNow(job: QueryJob, claimed: QueryJob => Unit = _ => ())
      : Either[StorageError, QueryJob] =
    terminalNow(job, running => running.succeed(ts(running.updatedAt)), claimed)

  private def terminalNow(
      job: QueryJob,
      finish: QueryJob => QueryJob,
      claimed: QueryJob => Unit = _ => ()
  ): Either[StorageError, QueryJob] =
    for {
      running <-
        if (job.state == QueryJobState.Queued)
          ledger.transition(job, job.start(ts(job.updatedAt))).map { j => claimed(j); j }
        else Right(job)
      done <- ledger.transition(running, finish(running))
    } yield done

  /** How [[settle]] ended. */
  private enum Settled {
    case Succeeded
    case Failed(code: String)
    case AlreadyFinished
    case Gone

    /** Left for later (another live worker, or a failed read or write). */
    case Busy(reason: String)
  }

  /**
   * Moves a non-terminal job to a terminal state: SUCCEEDED when a servable answer is stored for
   * its query and principal, else FAILED with `error`. A RUNNING job last updated within
   * `maxTimeoutMs` is left alone unless `own` holds for it (it is the attempt this delivery itself
   * claimed and left unfinished); `own` is asked again for every job re-read. A QUEUED job is
   * claimed on the way (QUEUED -> RUNNING), so when `m`, the message being settled, is older than
   * its attempt, that attempt's carrier is enqueued first ([[carry]]; if that fails the job is left
   * QUEUED). A lost race re-reads the job, at most [[QueryWorker.SettleRounds]] times.
   */
  private def settle(job0: QueryJob, error: JobError, own: QueryJob => Boolean, m: QueryJobMessage)
      : Settled = {
    def loop(job: QueryJob, rounds: Int): Settled =
      if (job.state.terminal) Settled.AlreadyFinished
      else if (job.state == QueryJobState.Running && !own(job) && !stale(job))
        Settled.Busy(QueryWorker.RunningElsewhere)
      else if (carry(m, job).isLeft) Settled.Busy("CARRIER_ENQUEUE_FAILED")
      else
        engine.stored(job.queryId, job.principalId) match {
          case Left(n) if n.code == QueryWorker.ReadFailed => Settled.Busy("STORED_READ_FAILED")
          case found =>
            val written =
              if (found.isRight) succeedNow(job)
              else terminalNow(job, running => running.fail(error.error, ts(running.updatedAt)))
            written match {
              case Right(_) =>
                if (found.isRight) Settled.Succeeded else Settled.Failed(error.error.code)
              case Left(_: StorageError.ConditionFailed) if rounds > 1 =>
                ledger.get(job.jobId) match {
                  case Right(Some(next)) => loop(next, rounds - 1)
                  case Right(None) => Settled.Gone
                  case Left(_) => Settled.Busy("LEDGER_READ_FAILED")
                }
              case Left(_: StorageError.ConditionFailed) => Settled.Busy("LOST_RACE")
              case Left(_) => Settled.Busy("TERMINAL_WRITE_FAILED")
            }
        }
    loop(job0, QueryWorker.SettleRounds)
  }

  /**
   * The last delivery of `r` ended unacknowledged for `reason` (never `RUNNING_ELSEWHERE`, which is
   * left to the dead-letter drain): settle its job now instead of leaving it to the redrive (see
   * the class comment). Runs on the settle pool within the wave's deadline. The job is this
   * delivery's own attempt only when `claim` holds that very RUNNING attempt and `reason` is one of
   * [[QueryWorker.OwnAttemptReasons]]; a running attempt that is not its own is never ended here
   * while it is live, and one newer than the message (superseded, so it has its own message) only
   * acknowledges this one.
   */
  private def lastDelivery(
      r: ReceivedQueryJob,
      jobId: String,
      reason: String,
      claim: QueryWorker.Claim
  ): JobOutcome = {
    val error = if (reason == "JOB_TIME_LIMIT") JobError.TimedOut else JobError.DeliveryExhausted
    val ownReason = QueryWorker.OwnAttemptReasons.contains(reason)
    def own(job: QueryJob): Boolean = ownReason && claim.owns(job)
    ledger.get(jobId) match {
      case Left(_) => JobOutcome.Unacked(jobId, reason)
      case Right(None) => ack(r, JobOutcome.Skipped(jobId, "UNKNOWN_JOB"))
      case Right(Some(job)) if QueryJobMessage.checkAgainst(r.message, job).nonEmpty =>
        ack(r, JobOutcome.Skipped(jobId, "MESSAGE_MISMATCH"))
      case Right(Some(job)) if !own(job) && QueryJobMessage.isSuperseded(r.message, job) =>
        ack(r, JobOutcome.Skipped(jobId, "SUPERSEDED"))
      case Right(Some(job)) =>
        settle(job, error, own, r.message) match {
          case Settled.Succeeded => ack(r, JobOutcome.Succeeded(jobId))
          case Settled.Failed(code) => ack(r, JobOutcome.Failed(jobId, code))
          case Settled.AlreadyFinished => ack(r, JobOutcome.Skipped(jobId, "ALREADY_FINISHED"))
          case Settled.Gone => ack(r, JobOutcome.Skipped(jobId, "UNKNOWN_JOB"))
          case Settled.Busy(why) => JobOutcome.Unacked(jobId, why)
        }
    }
  }

  /** A message received while stopping (see the class comment); never started. */
  private def release(r: ReceivedQueryJob): JobOutcome =
    if (!r.lastReceive) JobOutcome.Unacked(r.message.jobId, "STOPPING")
    else
      queue.enqueue(r.message.copy(enqueuedAt = ts(r.message.enqueuedAt))) match {
        case Right(_) => ack(r, JobOutcome.Skipped(r.message.jobId, "RELEASED"))
        case Left(_) => JobOutcome.Unacked(r.message.jobId, "STOPPING")
      }

  /** One dead letter of the drain (see the class comment). */
  private def deadLetter(d: DeadLetteredQueryJob): JobOutcome = {
    val m = d.message
    def done(o: JobOutcome): JobOutcome =
      queue.ackDeadLetter(d) match {
        case Right(()) => o
        case Left(_) => JobOutcome.Unacked(m.jobId, "ACK_FAILED")
      }
    ledger.get(m.jobId) match {
      case Left(_) => JobOutcome.Unacked(m.jobId, "LEDGER_READ_FAILED")
      case Right(None) => done(JobOutcome.Skipped(m.jobId, "UNKNOWN_JOB"))
      case Right(Some(job)) if QueryJobMessage.checkAgainst(m, job).nonEmpty =>
        done(JobOutcome.Skipped(m.jobId, "MESSAGE_MISMATCH"))
      case Right(Some(job)) if job.state.terminal =>
        done(JobOutcome.Skipped(m.jobId, "ALREADY_FINISHED"))
      case Right(Some(job)) if QueryJobMessage.isSuperseded(m, job) =>
        done(JobOutcome.Skipped(m.jobId, "SUPERSEDED"))
      case Right(Some(job)) if job.state == QueryJobState.Queued && m.attempt < job.attempt =>
        queue.enqueue(carrierOf(m, job)) match {
          case Right(_) => done(JobOutcome.Requeued(m.jobId, job.attempt))
          case Left(_) => JobOutcome.Unacked(m.jobId, "CARRIER_ENQUEUE_FAILED")
        }
      case Right(Some(job)) =>
        settle(job, JobError.DeliveryExhausted, own = _ => false, m) match {
          case Settled.Succeeded => done(JobOutcome.Succeeded(m.jobId))
          case Settled.Failed(code) => done(JobOutcome.Failed(m.jobId, code))
          case Settled.AlreadyFinished => done(JobOutcome.Skipped(m.jobId, "ALREADY_FINISHED"))
          case Settled.Gone => done(JobOutcome.Skipped(m.jobId, "UNKNOWN_JOB"))
          case Settled.Busy(why) => JobOutcome.Unacked(m.jobId, why)
        }
    }
  }

  /** The claim (QUEUED -> RUNNING, recorded in `claim` once written), then the run. */
  private def start(r: ReceivedQueryJob, queued: QueryJob, deadline: Long, claim: QueryWorker.Claim)
      : JobOutcome =
    ledger.transition(queued, queued.start(ts(queued.updatedAt))) match {
      case Left(_: StorageError.ConditionFailed) =>
        JobOutcome.Unacked(queued.jobId, "LOST_RACE")
      case Left(_) => JobOutcome.Unacked(queued.jobId, "LEDGER_WRITE_FAILED")
      case Right(running) =>
        claim.record(running)
        execute(r, running, deadline)
    }

  private def execute(r: ReceivedQueryJob, running: QueryJob, deadline: Long): JobOutcome = {
    val reporter = new ProgressReporter(ledger, running, clock, reporters)
    reporter.start()
    val budget = remainingMs(deadline) - settings.terminalReserveMs
    val result: Either[JobError, Unit] =
      if (budget <= 0L) Left(JobError.TimedOut)
      else
        workflow.run(budget)(
          engine.answerOutcome(running.queryId, r.message.question, running.principalId, reporter)
        ) match {
          case Right(Right(done)) =>
            done.abstention.foreach(a =>
              log.info(AbstentionLog.line("query-worker", running.queryId, Some(running.jobId), a))
            )
            Right(())
          case Right(Left(e)) => Left(JobError.of(e))
          case Left(BulkheadFailure.TimedOut) => Left(JobError.TimedOut)
          case Left(_) => Left(JobError.WorkerFailed)
        }
    val settled = reporter.finish(settings.terminalReserveMs / 2)
    val current = settled.orElse(ledger.get(running.jobId).toOption.flatten)
    // The reporter's write still in flight (finish timed out) may land after the re-read above.
    val write = ownWrite(running, lateProgress = settled.isEmpty)
    current match {
      case None => JobOutcome.Unacked(running.jobId, "LEDGER_READ_FAILED")
      case Some(cur) if cur.state != QueryJobState.Running || cur.attempt != running.attempt =>
        JobOutcome.Unacked(running.jobId, "JOB_CHANGED")
      case Some(cur) =>
        def withStage(j: QueryJob): QueryJob = j.copy(stage = reporter.lastStage.orElse(j.stage))
        result match {
          case Right(()) =>
            write(cur)(j => withStage(j).succeed(ts(j.updatedAt))) match {
              case Right(_) => ack(r, JobOutcome.Succeeded(cur.jobId))
              case Left(_) => JobOutcome.Unacked(cur.jobId, "TERMINAL_WRITE_FAILED")
            }
          case Left(e) if e.requeue && cur.attempt < settings.maxAttempts =>
            requeue(r, cur, write)
          case Left(e) =>
            write(cur)(j => withStage(j).fail(e.error, ts(j.updatedAt))) match {
              case Right(_) => ack(r, JobOutcome.Failed(cur.jobId, e.error.code))
              case Left(_) => JobOutcome.Unacked(cur.jobId, "TERMINAL_WRITE_FAILED")
            }
        }
    }
  }

  /** A transition of the RUNNING attempt this worker runs, from `cur` to `next(cur)`. */
  private type OwnWrite = QueryJob => (QueryJob => QueryJob) => Either[StorageError, QueryJob]

  /**
   * The attempt's own transitions after its workflow ended. With `lateProgress` (the reporter's
   * last write was still in flight when it was fenced), a CONDITION_FAILED is re-read once: when
   * the job is still RUNNING under this attempt, the only writer that can have changed it is that
   * progress write (a takeover changes the attempt, a settle or another worker's terminal write the
   * state), so the transition is applied once more to the re-read job. Anything else is returned.
   */
  private def ownWrite(running: QueryJob, lateProgress: Boolean): OwnWrite =
    cur =>
      next =>
        ledger.transition(cur, next(cur)) match {
          case Left(cf: StorageError.ConditionFailed) if lateProgress =>
            ledger.get(cur.jobId) match {
              case Right(Some(again))
                  if again.state == QueryJobState.Running && again.attempt == running.attempt =>
                ledger.transition(again, next(again))
              case Right(_) => Left(cf)
              case Left(e) => Left(e)
            }
          case other => other
        }

  private def requeue(r: ReceivedQueryJob, cur: QueryJob, write: OwnWrite): JobOutcome =
    write(cur)(j => j.requeue(ts(j.updatedAt))) match {
      case Left(_) => JobOutcome.Unacked(cur.jobId, "REQUEUE_WRITE_FAILED")
      case Right(queued) =>
        queue.enqueue(carrierOf(r.message, queued)) match {
          // The old message stays unacknowledged; redelivered, it starts the QUEUED job.
          case Left(_) => JobOutcome.Unacked(cur.jobId, "REQUEUE_ENQUEUE_FAILED")
          case Right(_) => ack(r, JobOutcome.Requeued(cur.jobId, queued.attempt))
        }
    }

  private def fail(r: ReceivedQueryJob, cur: QueryJob, e: JobError): JobOutcome =
    ledger.transition(cur, cur.fail(e.error, ts(cur.updatedAt))) match {
      case Right(_) => ack(r, JobOutcome.Failed(cur.jobId, e.error.code))
      case Left(_) => JobOutcome.Unacked(cur.jobId, "TERMINAL_WRITE_FAILED")
    }
}

object QueryWorker {

  /**
   * Conditional terminal writes attempted per settle (the first plus re-reads after lost races).
   */
  val SettleRounds = 3

  /** The NotServable code of a failed read (rag `servableAnswer`). */
  val ReadFailed = "READ_FAILED"

  /** The unacknowledged reason of a job another live worker is running (never settled here). */
  val RunningElsewhere = "RUNNING_ELSEWHERE"

  /**
   * The start of every bounded task (a job, settle, hand-off, or dead letter): `task` when it
   * starts before `deadline` (nanoTime), otherwise `late` without doing anything. A task can reach
   * a thread after its deadline when the pool's threads were held (by more tasks than threads, or
   * by cancelled tasks that ignore interrupts), and before the caller has cancelled it; this keeps
   * its logged time-limit outcome true.
   */
  def startBy(deadline: Long, late: => JobOutcome)(task: => JobOutcome): JobOutcome =
    if (System.nanoTime() - deadline >= 0L) late else task

  /**
   * Unacknowledged outcomes that can leave the job RUNNING under an attempt this delivery itself
   * claimed and no longer runs, so settling the last delivery may end that attempt even though it
   * was updated recently: only together with a [[Claim]] that holds that very attempt. The reason
   * alone is not enough: JOB_TIME_LIMIT and WORKER_EXCEPTION also end deliveries that never claimed
   * (a task cancelled before it started or turned away by [[startBy]], a pre-claim read or carrier
   * enqueue that overran or threw), while another message of the same job may be running it.
   */
  val OwnAttemptReasons: Set[String] =
    Set("JOB_TIME_LIMIT", "WORKER_EXCEPTION", "TERMINAL_WRITE_FAILED", "REQUEUE_WRITE_FAILED")

  /**
   * The attempt one delivery claimed: set once its own QUEUED -> RUNNING write has succeeded (a
   * start, a start after a takeover, or a stored-answer completion), read by its last-delivery
   * settle on another thread. [[owns]] holds only for that RUNNING attempt; a delivery that never
   * claimed owns nothing.
   */
  final class Claim {
    private val attempt = new AtomicInteger(0)
    def record(running: QueryJob): Unit = attempt.set(running.attempt)
    def owns(job: QueryJob): Boolean =
      job.state == QueryJobState.Running && job.attempt == attempt.get()
  }
}

/**
 * Why a job attempt failed: the `query-job-v1` error recorded on FAILED (fixed text, never a
 * downstream or exception message) and whether the worker requeues it while attempts remain.
 */
final case class JobError(error: QueryJobError, requeue: Boolean)

object JobError {
  val TimedOut: JobError = JobError(
    QueryJobError("TIMEOUT", "the query did not finish within its time limit", true),
    requeue = true
  )
  val WorkerFailed: JobError = JobError(
    QueryJobError("WORKER_FAILED", "the query worker failed while running the query", true),
    requeue = true
  )
  val DeliveryExhausted: JobError = JobError(
    QueryJobError(
      "DELIVERY_EXHAUSTED",
      "the query job was abandoned after its queue deliveries were exhausted",
      true
    ),
    requeue = false
  )
  val Abandoned: JobError = JobError(
    QueryJobError(
      "ATTEMPTS_EXHAUSTED",
      "the query was abandoned by its workers after the maximum number of attempts",
      true
    ),
    requeue = false
  )

  def of(e: WorkflowError): JobError = e.code match {
    case "INVALID_REQUEST" =>
      JobError(QueryJobError("INVALID_REQUEST", "the workflow rejected the query", false), false)
    case "AUDIT_FAILED" | "ANSWER_WRITE_FAILED" =>
      JobError(
        QueryJobError(e.code, "the answer could not be audited and stored", true),
        requeue = true
      )
    case _ => JobError(QueryJobError("INTERNAL", "the query workflow failed", true), false)
  }
}
