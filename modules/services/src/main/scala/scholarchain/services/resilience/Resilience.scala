package scholarchain.services.resilience

import java.util.concurrent.{
  Callable, CancellationException, ExecutionException, LinkedBlockingQueue,
  RejectedExecutionException, Semaphore, ThreadFactory, ThreadPoolExecutor, TimeUnit,
  TimeoutException
}
import java.util.concurrent.atomic.AtomicInteger

import scholarchain.services.http.{ApiError, ErrorCode}
import scholarchain.services.ops.Metrics

/**
 * Circuit-breaker policy: `failureThreshold` consecutive failures open the breaker for `openMs`;
 * then at most `halfOpenMaxCalls` trial calls run, and one success closes it again while one
 * failure re-opens it.
 */
final case class BreakerPolicy private (failureThreshold: Int, openMs: Long, halfOpenMaxCalls: Int)

object BreakerPolicy {
  def of(
      failureThreshold: Int,
      openMs: Long,
      halfOpenMaxCalls: Int
  ): Either[String, BreakerPolicy] =
    if (failureThreshold < 1 || failureThreshold > 100)
      Left("failureThreshold must be within 1..100")
    else if (openMs < 100L || openMs > 600000L) Left("openMs must be within 100..600000")
    else if (halfOpenMaxCalls < 1 || halfOpenMaxCalls > 10)
      Left("halfOpenMaxCalls must be within 1..10")
    else Right(BreakerPolicy(failureThreshold, openMs, halfOpenMaxCalls))
}

enum BreakerState(val gauge: Int) {
  case Closed extends BreakerState(0)
  case Open extends BreakerState(1)
  case HalfOpen extends BreakerState(2)
}

/** A thread-safe consecutive-failure circuit breaker on an injectable millisecond clock. */
final class CircuitBreaker(val name: String, policy: BreakerPolicy, nowMillis: () => Long) {
  private var st: BreakerState = BreakerState.Closed
  private var failures = 0
  private var openedAt = 0L
  private var trials = 0

  def state: BreakerState = synchronized {
    if (st == BreakerState.Open && nowMillis() - openedAt >= policy.openMs) {
      st = BreakerState.HalfOpen
      trials = 0
    }
    st
  }

  /** True when a call may proceed; a half-open breaker admits a bounded number of trial calls. */
  def tryAcquire(): Boolean = synchronized {
    state match {
      case BreakerState.Closed => true
      case BreakerState.Open => false
      case BreakerState.HalfOpen =>
        if (trials < policy.halfOpenMaxCalls) { trials += 1; true }
        else false
    }
  }

  /**
   * Returns an admitted call's half-open trial slot without an outcome (the call never reached the
   * dependency, for example because the bulkhead was full), so the breaker cannot stay half-open
   * with every trial slot consumed.
   */
  def release(): Unit = synchronized {
    if (st == BreakerState.HalfOpen && trials > 0) trials -= 1
  }

  def onSuccess(): Unit = synchronized {
    st = BreakerState.Closed
    failures = 0
    trials = 0
  }

  def onFailure(): Unit = synchronized {
    if (st == BreakerState.HalfOpen) open()
    else {
      failures += 1
      if (failures >= policy.failureThreshold) open()
    }
  }

  private def open(): Unit = {
    st = BreakerState.Open
    openedAt = nowMillis()
    failures = 0
    trials = 0
  }
}

/** How a bulkhead call ended when it did not produce a value. */
enum BulkheadFailure {
  case Rejected
  case TimedOut
  case Failed(exceptionClass: String)
}

/**
 * A bounded worker pool with a per-call time limit. At most `maxConcurrent` calls run and at most
 * `maxConcurrent + maxQueued` are admitted at once (running or waiting for a worker); a further
 * call is REJECTED immediately (never queued without bound). A call that exceeds its time limit is
 * TIMED_OUT and its worker is interrupted. Threads are daemon threads named `<name>-<n>`.
 *
 * Admission is a semaphore of `maxConcurrent + maxQueued` permits, taken by the caller before the
 * task is handed to the pool and given back by the task itself before its result is published (or
 * by the caller when a timed-out task never started). So a slot is free exactly when the call that
 * held it has returned its value to its caller: a caller that has its result can never be refused
 * by its next call because the pool thread that ran the previous one has not yet gone back to
 * waiting for work (the hand-off race of a `SynchronousQueue` pool). A timed-out task that ignores
 * its interrupt keeps its slot until it really ends.
 */
final class Bulkhead(val name: String, maxConcurrent: Int, maxQueued: Int) {
  require(maxConcurrent >= 1 && maxConcurrent <= 1024, "maxConcurrent must be within 1..1024")
  require(maxQueued >= 0 && maxQueued <= 10000, "maxQueued must be within 0..10000")

  private val counter = new AtomicInteger(0)
  private val permits = new Semaphore(maxConcurrent + maxQueued)

  // Unbounded only nominally: admission (the semaphore) bounds what is ever queued here.
  private val pool = new ThreadPoolExecutor(
    maxConcurrent,
    maxConcurrent,
    60L,
    TimeUnit.SECONDS,
    new LinkedBlockingQueue[Runnable](),
    new ThreadFactory {
      def newThread(r: Runnable): Thread = {
        val t = new Thread(r, s"$name-${counter.incrementAndGet()}")
        t.setDaemon(true)
        t
      }
    },
    new ThreadPoolExecutor.AbortPolicy()
  )
  pool.allowCoreThreadTimeOut(true)

  /** Pending (0), started (1), or abandoned before it started (2). */
  private final class Slot {
    private val state = new AtomicInteger(0)
    def start(): Boolean = state.compareAndSet(0, 1)
    def abandon(): Unit = if (state.compareAndSet(0, 2)) permits.release()
  }

  def run[A](timeoutMs: Long)(task: => A): Either[BulkheadFailure, A] =
    if (!permits.tryAcquire()) Left(BulkheadFailure.Rejected)
    else {
      val slot = new Slot
      val callable = new Callable[A] {
        def call(): A =
          if (!slot.start()) throw new CancellationException("abandoned before it started")
          else
            try task
            finally permits.release()
      }
      val future =
        try Right(pool.submit(callable))
        catch {
          case _: RejectedExecutionException =>
            permits.release()
            Left(BulkheadFailure.Rejected)
        }
      future.flatMap { f =>
        try Right(f.get(math.max(1L, timeoutMs), TimeUnit.MILLISECONDS))
        catch {
          case _: TimeoutException =>
            f.cancel(true)
            slot.abandon()
            Left(BulkheadFailure.TimedOut)
          case e: ExecutionException =>
            Left(BulkheadFailure.Failed(Option(e.getCause).getOrElse(e).getClass.getName))
          case _: InterruptedException =>
            f.cancel(true)
            slot.abandon()
            Thread.currentThread().interrupt()
            Left(BulkheadFailure.TimedOut)
        }
      }
    }

  /** Admission slots currently free (for tests and metrics). */
  def available: Int = permits.availablePermits()

  def shutdown(): Unit = { pool.shutdownNow(); () }
}

/**
 * One downstream dependency as seen from a route: a circuit breaker, a bulkhead, and a time limit.
 * `call` maps every non-value outcome onto the typed error model:
 *   - breaker open: 503 CIRCUIT_OPEN (the call is not attempted);
 *   - bulkhead full: 503 OVERLOADED (not counted as a dependency failure);
 *   - time limit exceeded: 504 TIMEOUT (a failure);
 *   - exception: 500 INTERNAL (a failure; the message is not returned);
 *   - a value that `classify` maps to an error: that error, and a failure when the error is a
 *     dependency fault (timeout, unavailable, corrupt), not when it is the client's (invalid, not
 *     found).
 * Retries are not added here: storage reads are already retried by the configured storage `Retrier`
 * (bounded attempts and elapsed time), and model calls by the workflow's bounded structured-output
 * retries, so a second layer would only amplify load.
 */
final class Downstream(
    val name: String,
    val breaker: CircuitBreaker,
    bulkhead: Bulkhead,
    metrics: Metrics
) {

  def call[A, B](timeoutMs: Long)(task: => A)(classify: A => Either[Downstream.Fault, B])
      : Either[ApiError, B] =
    if (!breaker.tryAcquire()) {
      metrics.recordDependency(name, "CIRCUIT_OPEN")
      Left(ApiError(ErrorCode.CircuitOpen, s"the $name dependency is temporarily unavailable"))
    } else
      bulkhead.run(timeoutMs)(task) match {
        case Left(BulkheadFailure.Rejected) =>
          breaker.release()
          metrics.recordDependency(name, "REJECTED")
          Left(ApiError(ErrorCode.Overloaded, "the service is at capacity; retry later"))
        case Left(BulkheadFailure.TimedOut) =>
          breaker.onFailure()
          metrics.recordDependency(name, "TIMEOUT")
          Left(ApiError(ErrorCode.Timeout, s"the $name dependency did not answer in time"))
        case Left(BulkheadFailure.Failed(_)) =>
          breaker.onFailure()
          metrics.recordDependency(name, "FAILURE")
          Left(ApiError(ErrorCode.Internal, "the request failed unexpectedly"))
        case Right(a) =>
          classify(a) match {
            case Right(b) =>
              breaker.onSuccess()
              metrics.recordDependency(name, "SUCCESS")
              Right(b)
            case Left(Downstream.Fault.Client(e)) =>
              breaker.onSuccess()
              metrics.recordDependency(name, "SUCCESS")
              Left(e)
            case Left(Downstream.Fault.Dependency(e)) =>
              breaker.onFailure()
              metrics.recordDependency(
                name,
                if (e.code == ErrorCode.Timeout) "TIMEOUT" else "FAILURE"
              )
              Left(e)
          }
      }
}

object Downstream {

  /** A classified error: the client's fault (no breaker effect) or the dependency's. */
  enum Fault {
    case Client(error: ApiError)
    case Dependency(error: ApiError)
  }
}
