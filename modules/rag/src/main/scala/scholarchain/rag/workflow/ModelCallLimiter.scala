package scholarchain.rag.workflow

import java.util.concurrent.{Semaphore, TimeUnit}
import java.util.concurrent.atomic.{AtomicInteger, AtomicLong}

/**
 * The per-process bound on concurrent model invocations (`model-call-limit-v1`), sized by
 * `operations.maxConcurrentLlmCalls` ([[WorkflowConfig.maxConcurrentModelCalls]]).
 *
 * Scope: every text-generation model invocation of the runtime workflow, that is every
 * [[ModelClient.complete]] call, which only [[StructuredCaller]] makes (one permit per attempt,
 * held for the duration of that one invocation and released before a retry is considered). The
 * Titan query embedding is not an LLM call and is not covered: `models` names it separately
 * (`embeddingModel`), batch embedding has its own bound (`embeddingWorker.concurrency`), and a
 * query makes exactly one embedding call before synthesis, so its concurrency is already the query
 * concurrency of the process.
 *
 * Per process: services compose exactly one [[CollaborationWorkflow]] per process (query-api and
 * the worker are separate processes, each with one answer engine), and the workflow owns exactly
 * one limiter, so the bound holds per process without any runtime wiring beyond the configuration.
 *
 * Waiting: a permit that is free is taken at once (no event). Otherwise the caller waits in FIFO
 * order (a fair semaphore) for at most the time left before the workflow deadline less `reserveMs`
 * (the time the invocation must still have when it starts: for a retry, the latency of the attempt
 * before it, see [[StructuredCaller]]); with no known remaining time it waits in [[PollSliceMs]]
 * slices only while `deadlinePassed()` is false. A permit obtained by waiting is used only if,
 * after the wait, the deadline has not passed and the time left (when known) is above zero and at
 * least `reserveMs`; otherwise it is released at once and the wait counts as TIMED_OUT. A caller
 * that gets no usable permit in time receives [[ModelCallLimiter.NoPermit]], and
 * [[StructuredCaller]] fails closed through the existing DEADLINE_EXCEEDED abstention, so there is
 * no unbounded wait, no invocation after the deadline and no new error type. An interrupt while
 * waiting is counted (INTERRUPTED) and propagates as `InterruptedException` with no permit held.
 * The permit of an invocation is released in a `finally`, so success, a returned failure, a thrown
 * exception and an interrupt all release it.
 *
 * Every wait is counted ([[stats]]: `waits == waitsGranted + timeouts + interrupted`) and reported
 * to `events` as a [[ModelCallLimiter.WaitEvent]] that carries only numbers and a fixed outcome
 * token: no question, prompt, model text, model ID or credential. The default sink writes one JSON
 * object per line through SLF4J (logger `scholarchain.rag.workflow.ModelCallLimiter`): INFO for a
 * wait that got a permit, WARN for a wait that timed out or was interrupted.
 */
final class ModelCallLimiter(
    val maxConcurrent: Int,
    events: ModelCallLimiter.WaitEvent => Unit = ModelCallLimiter.slf4jSink
) {
  import ModelCallLimiter.*

  require(maxConcurrent >= 1, "maxConcurrent must be >= 1")

  private val permits = new Semaphore(maxConcurrent, true)
  private val inFlightNow = new AtomicInteger(0)
  private val peak = new AtomicInteger(0)
  private val granted = new AtomicLong(0L)
  private val waitsCount = new AtomicLong(0L)
  private val waitsGrantedCount = new AtomicLong(0L)
  private val timeoutsCount = new AtomicLong(0L)
  private val interruptedCount = new AtomicLong(0L)
  private val waitedTotal = new AtomicLong(0L)
  private val waitedMax = new AtomicLong(0L)

  /** Invocations holding a permit right now. */
  def inFlight: Int = inFlightNow.get()

  /** Callers waiting for a permit right now (an estimate, as `Semaphore.getQueueLength`). */
  def waiting: Int = permits.getQueueLength

  def stats: Stats =
    Stats(
      maxConcurrent,
      inFlightNow.get(),
      peak.get(),
      granted.get(),
      waitsCount.get(),
      timeoutsCount.get(),
      waitedTotal.get(),
      waitedMax.get(),
      waitsGrantedCount.get(),
      interruptedCount.get()
    )

  /**
   * Runs `body` holding one permit, or returns [[NoPermit]] when no usable permit became free in
   * time: within the time left before the deadline (`remainingMs()`) less `reserveMs`, or before
   * `deadlinePassed()` holds when the time left is unknown, and still usable after the wait (see
   * the class description).
   */
  def withPermit[A](
      remainingMs: () => Option[Long],
      deadlinePassed: () => Boolean,
      reserveMs: Long = 0L
  )(body: => A): Either[NoPermit, A] =
    acquire(remainingMs, deadlinePassed, math.max(0L, reserveMs)) match {
      case Left(np) => Left(np)
      case Right(()) =>
        val now = inFlightNow.incrementAndGet()
        peak.accumulateAndGet(now, (a, b) => math.max(a, b))
        granted.incrementAndGet()
        try Right(body)
        finally {
          inFlightNow.decrementAndGet()
          permits.release()
        }
    }

  private def elapsedMs(started: Long): Long =
    math.max(0L, (System.nanoTime() - started) / 1000000L)

  private def recordWait(waited: Long): Unit = {
    waitedTotal.addAndGet(waited)
    waitedMax.accumulateAndGet(waited, (a, b) => math.max(a, b))
    ()
  }

  private def event(outcome: String, waited: Long, budget: Option[Long]): WaitEvent =
    WaitEvent(
      outcome,
      waited,
      budget,
      maxConcurrent,
      inFlightNow.get(),
      waitsCount.get(),
      timeoutsCount.get()
    )

  private def acquire(
      remainingMs: () => Option[Long],
      deadlinePassed: () => Boolean,
      reserveMs: Long
  ): Either[NoPermit, Unit] =
    // A zero-timeout tryAcquire honours the fair ordering (an untimed tryAcquire would barge).
    if (permits.tryAcquire(0L, TimeUnit.MILLISECONDS)) Right(())
    else {
      waitsCount.incrementAndGet()
      val started = System.nanoTime()
      val budget = remainingMs().map(ms => math.max(0L, ms - reserveMs))
      val acquired =
        try
          budget match {
            case Some(ms) => ms > 0L && !deadlinePassed() &&
              permits.tryAcquire(ms, TimeUnit.MILLISECONDS)
            case None =>
              var ok = false
              while (!ok && !deadlinePassed())
                ok = permits.tryAcquire(PollSliceMs, TimeUnit.MILLISECONDS)
              ok
          }
        catch {
          case ie: InterruptedException =>
            // No permit is held: the wait is counted as INTERRUPTED and the interrupt propagates.
            val waited = elapsedMs(started)
            recordWait(waited)
            interruptedCount.incrementAndGet()
            try events(event(Interrupted, waited, budget))
            catch { case t: Throwable => ie.addSuppressed(t) }
            throw ie
        }
      // The wait used time: a permit granted at the end of it is used only if the invocation can
      // still start before the deadline with at least `reserveMs` left; otherwise it is returned.
      val usable = acquired && !deadlinePassed() &&
        remainingMs().forall(left => left > 0L && left >= reserveMs)
      if (acquired && !usable) permits.release()
      val waited = elapsedMs(started)
      recordWait(waited)
      if (usable) waitsGrantedCount.incrementAndGet() else timeoutsCount.incrementAndGet()
      val e = event(if (usable) Acquired else TimedOut, waited, budget)
      // A failing sink never changes the outcome; a fatal one (for example an interrupt raised
      // while logging) propagates without keeping the permit just granted.
      try events(e)
      catch {
        case scala.util.control.NonFatal(_) => ()
        case fatal: Throwable =>
          if (usable) permits.release()
          throw fatal
      }
      if (usable) Right(())
      else Left(NoPermit(waited, budget, maxConcurrent, reserveMs, grantedTooLate = acquired))
    }
}

object ModelCallLimiter {
  val Version = "model-call-limit-v1"

  /** The wait slice when the remaining time before the deadline is unknown. */
  val PollSliceMs: Long = 50L

  val Acquired = "ACQUIRED"
  val TimedOut = "TIMED_OUT"
  val Interrupted = "INTERRUPTED"

  /**
   * No usable permit within `waitedMs` under `limit`. `maxWaitMs` is the wait budget, when known
   * (the time left before the deadline less `reserveMs`). `grantedTooLate` means a permit did come,
   * but after the wait too little time was left (or the deadline had passed), so it was returned
   * unused.
   */
  final case class NoPermit(
      waitedMs: Long,
      maxWaitMs: Option[Long],
      limit: Int,
      reserveMs: Long = 0L,
      grantedTooLate: Boolean = false
  )

  /** One wait for a permit: numbers and a fixed outcome token only. */
  final case class WaitEvent(
      outcome: String,
      waitedMs: Long,
      maxWaitMs: Option[Long],
      limit: Int,
      inFlight: Int,
      waitsTotal: Long,
      timeoutsTotal: Long
  ) {

    /** The log line: one JSON object. */
    def json: String =
      ujson.write(
        ujson.Obj(
          "event" -> "model-permit-wait",
          "policy" -> Version,
          "outcome" -> outcome,
          "waitedMs" -> waitedMs.toDouble,
          "maxWaitMs" ->
            maxWaitMs.map(v => ujson.Num(v.toDouble): ujson.Value).getOrElse(ujson.Null),
          "maxConcurrentLlmCalls" -> limit,
          "inFlight" -> inFlight,
          "waitsTotal" -> waitsTotal.toDouble,
          "timeoutsTotal" -> timeoutsTotal.toDouble
        )
      )
  }

  /**
   * Counters since the limiter was made (process lifetime in deployments). Every wait ends in
   * exactly one of `waitsGranted`, `timeouts` (including a permit returned unused because it came
   * too late) or `interrupted`, so `waits == waitsGranted + timeouts + interrupted` once no wait is
   * in progress. `permitsGranted` also counts permits taken at once without a wait.
   */
  final case class Stats(
      limit: Int,
      inFlight: Int,
      peakInFlight: Int,
      permitsGranted: Long,
      waits: Long,
      timeouts: Long,
      totalWaitMs: Long,
      maxWaitMs: Long,
      waitsGranted: Long,
      interrupted: Long
  )

  private lazy val logger = org.slf4j.LoggerFactory.getLogger(classOf[ModelCallLimiter])

  /** The default sink: INFO for a wait that got a permit, WARN for one that did not. */
  val slf4jSink: WaitEvent => Unit = e =>
    if (e.outcome == Acquired) logger.info(e.json) else logger.warn(e.json)
}
