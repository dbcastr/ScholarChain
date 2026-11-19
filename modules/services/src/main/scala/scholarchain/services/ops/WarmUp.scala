package scholarchain.services.ops

import java.util.concurrent.{
  Callable, ExecutionException, Executors, Future, ThreadFactory, TimeUnit, TimeoutException
}
import java.util.concurrent.atomic.AtomicInteger

import scholarchain.core.config.ServicesConfig
import scholarchain.services.http.LogSink

/**
 * One startup warm-up call: a fixed name and one cheap, read-only call through a port the service
 * already uses on its request path (for example the job-ledger read of the readiness probe's job
 * ID). It returns `Left(code)` with a fixed reason code (a storage error code) when the dependency
 * answered with an error; it never returns a message, so the warm-up log cannot carry endpoints,
 * keys, or data.
 */
final case class WarmUpStep(name: String, call: () => Either[String, Unit])

/** The outcome of one step: `OK`, `FAILED` (with the step's code), or `TIMED_OUT`. */
final case class WarmUpStepResult(name: String, status: String, reason: Option[String])

/** The outcome of one warm-up: every step's result and the time it took. */
final case class WarmUpReport(
    service: String,
    budgetMs: Long,
    elapsedMs: Long,
    steps: Vector[WarmUpStepResult]
) {
  def succeeded: Boolean = steps.forall(_.status == WarmUp.Ok)

  /** `WARMUP_TIMEOUT` when a step ran out of budget, else `WARMUP_STEP_FAILED`; None on success. */
  def reason: Option[String] =
    if (succeeded) None
    else if (steps.exists(_.status == WarmUp.TimedOut)) Some(WarmUp.TimeoutReason)
    else Some(WarmUp.StepFailedReason)
}

/**
 * The warm-up time bound: `budgetMs` for all steps together (they run in parallel).
 * [[WarmUpPolicy.from]] takes it from `storageRuntime.http.apiCallAttemptTimeoutMs`, the SDK's own
 * limit of one attempt (a first call is one attempt, so waiting longer cannot help it), capped at
 * [[WarmUp.MaxBudgetMs]].
 */
final case class WarmUpPolicy(budgetMs: Long) {
  require(budgetMs >= 1L, "budgetMs >= 1")
}

object WarmUpPolicy {
  def from(config: ServicesConfig): WarmUpPolicy =
    WarmUpPolicy(math.min(
      config.scholarChain.storageRuntime.http.apiCallAttemptTimeoutMs.toLong,
      WarmUp.MaxBudgetMs
    ))
}

/**
 * Startup warm-up (Phase 14 repair 30). The first call to a dependency pays one-time costs: SDK
 * client class loading, the ECS container-credentials fetch, DNS, the TLS handshake, connection
 * pool creation, and JIT. Deploy 2's smoke test saw them exceed a 2.5-3 s dependency time limit on
 * the first request to each new task. [[run]] pays them during startup instead, before the service
 * listens and before readiness can report READY (see `ServiceRunner`).
 *
 * Bounds and failure handling:
 *   - every step runs once, all in parallel, on daemon threads of a pool of their own; storage's
 *     retrier inside each call already retries retryable errors with backoff;
 *   - the whole warm-up ends within `budgetMs` (plus scheduling noise): a step still running at the
 *     deadline is TIMED_OUT and interrupted, and the call returns without waiting for it (a step
 *     that ignores interrupts ends on its daemon thread);
 *   - nothing a step does can end the process: an error result is FAILED with its code, an
 *     exception is FAILED with `EXCEPTION` (its message is never read), and [[run]] never throws;
 *   - one structured log line: `warmup_completed` (info) or `warmup_failed` (warn) with the reason
 *     code, budget, elapsed time and each step's name, status and code. Codes are reduced to
 *     `[A-Z0-9_]`, at most 64 characters.
 */
object WarmUp {
  val Ok = "OK"
  val Failed = "FAILED"
  val TimedOut = "TIMED_OUT"
  val TimeoutReason = "WARMUP_TIMEOUT"
  val StepFailedReason = "WARMUP_STEP_FAILED"
  val ExceptionCode = "EXCEPTION"

  /**
   * The largest warm-up budget: a services safety bound (like `AwsRuntime.MaxObjectBytes`), not an
   * environment value. The service listens only after warm-up, so this keeps the first load
   * balancer health check well inside the ECS health-check grace period of the deployment.
   */
  val MaxBudgetMs: Long = 30000L

  /** A reason code reduced to `[A-Z0-9_]{1,64}`; anything else is `UNKNOWN`. */
  def safeCode(raw: String): String =
    Option(raw).map(_.trim).filter(s =>
      s.nonEmpty && s.length <= 64 &&
        s.forall(c => (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_')
    ).getOrElse("UNKNOWN")

  def run(
      service: String,
      steps: Vector[WarmUpStep],
      policy: WarmUpPolicy,
      log: LogSink
  ): WarmUpReport = {
    val start = System.nanoTime()
    val deadline = start + policy.budgetMs * 1000000L
    val results =
      if (steps.isEmpty) Vector.empty
      else {
        val counter = new AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(
          steps.size,
          new ThreadFactory {
            def newThread(r: Runnable): Thread = {
              val t = new Thread(r, s"$service-warmup-${counter.incrementAndGet()}")
              t.setDaemon(true)
              t
            }
          }
        )
        try {
          val submitted: Vector[(WarmUpStep, Future[Either[String, Unit]])] = steps.map { s =>
            s -> pool.submit(new Callable[Either[String, Unit]] {
              def call(): Either[String, Unit] = s.call()
            })
          }
          submitted.map { case (s, f) => await(s.name, f, deadline) }
        } finally { val _ = pool.shutdownNow() }
      }
    val report = WarmUpReport(
      service,
      policy.budgetMs,
      (System.nanoTime() - start) / 1000000L,
      results
    )
    logReport(report, log)
    report
  }

  private def await(name: String, f: Future[Either[String, Unit]], deadline: Long)
      : WarmUpStepResult =
    try
      f.get(math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS) match {
        case Right(()) => WarmUpStepResult(name, Ok, None)
        case Left(code) => WarmUpStepResult(name, Failed, Some(safeCode(code)))
      }
    catch {
      case _: TimeoutException =>
        f.cancel(true)
        WarmUpStepResult(name, TimedOut, Some(TimeoutReason))
      case _: InterruptedException =>
        f.cancel(true)
        Thread.currentThread().interrupt()
        WarmUpStepResult(name, TimedOut, Some(TimeoutReason))
      case _: ExecutionException => WarmUpStepResult(name, Failed, Some(ExceptionCode))
      case _: java.util.concurrent.CancellationException =>
        WarmUpStepResult(name, Failed, Some(ExceptionCode))
    }

  private def logReport(r: WarmUpReport, log: LogSink): Unit = {
    val steps = ujson.Arr.from(r.steps.map { s =>
      ujson.Obj.from(
        Vector("name" -> ujson.Str(s.name), "status" -> ujson.Str(s.status)) ++
          s.reason.map(c => "reason" -> ujson.Str(c)).toVector
      )
    })
    val base = Vector[(String, ujson.Value)](
      "event" -> ujson.Str(if (r.succeeded) "warmup_completed" else "warmup_failed"),
      "service" -> ujson.Str(r.service)
    ) ++ r.reason.map(c => "reason" -> ujson.Str(c)).toVector ++ Vector(
      "budgetMs" -> ujson.Num(r.budgetMs.toDouble),
      "elapsedMs" -> ujson.Num(r.elapsedMs.toDouble),
      "steps" -> steps
    )
    val line = ujson.write(ujson.Obj.from(base))
    if (r.succeeded) log.info(line) else log.warn(line)
  }
}
