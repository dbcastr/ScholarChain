package scholarchain.services.ops

import java.util.concurrent.{
  ArrayBlockingQueue, Callable, RejectedExecutionException, ThreadFactory, ThreadPoolExecutor,
  TimeUnit, TimeoutException
}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import java.util.concurrent.locks.ReentrantLock

import scala.util.control.NonFatal

import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * One readiness probe: a fixed name (shown in `/readyz`) and a cheap, read-only call to a required
 * port (for example the query-audit read of a probe query ID). It returns true when the port
 * answered; it never returns a message, so `/readyz` cannot leak endpoints, configuration, or error
 * text.
 */
final case class ReadinessCheck(name: String, probe: () => Boolean)

@allowUnknownKeys(false)
final case class HealthResponse(schemaVersion: String, service: String, status: String)
object HealthResponse {
  val SchemaVersion = "health-v1"
  implicit val rw: ReadWriter[HealthResponse] = macroRW
}

@allowUnknownKeys(false)
final case class CheckStatus(name: String, status: String)
object CheckStatus {
  implicit val rw: ReadWriter[CheckStatus] = macroRW
}

@allowUnknownKeys(false)
final case class ReadinessResponse(
    schemaVersion: String,
    service: String,
    status: String,
    checks: Vector[CheckStatus]
)
object ReadinessResponse {
  val SchemaVersion = "readiness-v1"
  implicit val rw: ReadWriter[ReadinessResponse] = macroRW
}

/**
 * Liveness and readiness, kept distinct:
 *   - liveness (`/healthz`): the process serves HTTP. It calls no dependency, so a downstream
 *     outage never makes the orchestrator restart healthy tasks.
 *   - readiness (`/readyz`): every required port answered its probe, and the service is not
 *     draining. A failing readiness check takes the task out of the load balancer without
 *     restarting it.
 *
 * Bounds (`/readyz` is unauthenticated, so its dependency calls must not scale with its request
 * rate):
 *   - one probe round runs every probe in parallel on a small pool of its own (at most one thread
 *     and one waiting task per probe; a further task is refused and that probe is DOWN), and the
 *     whole round is bounded by `probeTimeoutMs` (`readinessProbeTimeoutMs`): a probe that has not
 *     answered by then is DOWN and interrupted, so a hung dependency can never exhaust the request
 *     workers;
 *   - a round's result is reused for `cacheMs` (`readinessCacheMs`), so there is at most one probe
 *     round per `cacheMs` per instance however often `/readyz` is called;
 *   - refresh is single-flight: when the result has expired, one caller runs the round while
 *     concurrent callers get the previous result at once (only the very first round, with no
 *     previous result, is waited for);
 *   - draining bypasses the cache: once [[startDraining]] is called, `/readyz` answers DRAINING at
 *     once, with the last known check results, without probing.
 *
 * Warm-up gate (`warmUpGated`, set by `Composition` for every deployed service): until
 * [[warmUpFinished]] is called, `/readyz` answers NOT_READY with the single check
 * [[Health.WarmUpCheck]] DOWN, without probing, so readiness can never report READY before the
 * startup warm-up (`WarmUp`) has run. Once warm-up has finished, successfully or not, the gate is
 * open for good and readiness is decided by the probes alone, exactly as without a gate: a
 * dependency that is really down keeps its probe DOWN (NOT_READY), while one that was only slow to
 * answer its first call is READY at the next probe round. Liveness is never gated. `nanoTime` is
 * the monotonic clock of the cache (injectable for tests).
 */
final class Health(
    val service: String,
    checks: Vector[ReadinessCheck],
    probeTimeoutMs: Long,
    cacheMs: Long,
    nanoTime: () => Long = () => System.nanoTime(),
    warmUpGated: Boolean = false
) {
  require(checks.map(_.name).distinct.size == checks.size, "readiness check names are distinct")
  require(probeTimeoutMs >= 1L, "probeTimeoutMs >= 1")
  require(cacheMs >= 0L, "cacheMs >= 0")
  private val draining = new AtomicBoolean(false)
  private val warmedUp = new AtomicBoolean(!warmUpGated)
  private val refresh = new ReentrantLock()
  @volatile private var cached: Option[(Long, Vector[CheckStatus])] = None
  private val counter = new AtomicInteger(0)
  private val size = math.max(1, checks.size)
  private val probes = new ThreadPoolExecutor(
    size,
    size,
    60L,
    TimeUnit.SECONDS,
    new ArrayBlockingQueue[Runnable](size),
    new ThreadFactory {
      def newThread(r: Runnable): Thread = {
        val t = new Thread(r, s"$service-readiness-${counter.incrementAndGet()}")
        t.setDaemon(true)
        t
      }
    },
    new ThreadPoolExecutor.AbortPolicy()
  )
  probes.allowCoreThreadTimeOut(true)

  def liveness: HealthResponse = HealthResponse(HealthResponse.SchemaVersion, service, "UP")

  def readiness: ReadinessResponse =
    if (draining.get()) response("DRAINING", cached.map(_._2).getOrElse(Vector.empty))
    else if (!warmedUp.get())
      response("NOT_READY", Vector(CheckStatus(Health.WarmUpCheck, "DOWN")))
    else {
      val results = current()
      val status =
        if (draining.get()) "DRAINING"
        else if (results.forall(_.status == "UP")) "READY"
        else "NOT_READY"
      response(status, results)
    }

  private def response(status: String, results: Vector[CheckStatus]): ReadinessResponse =
    ReadinessResponse(ReadinessResponse.SchemaVersion, service, status, results)

  private def fresh: Option[Vector[CheckStatus]] =
    cached.collect { case (at, r) if nanoTime() - at < cacheMs * 1000000L => r }

  private def current(): Vector[CheckStatus] =
    fresh.getOrElse {
      if (refresh.tryLock())
        try fresh.getOrElse(round())
        finally refresh.unlock()
      else
        cached match {
          case Some((_, previous)) => previous
          case None =>
            refresh.lock()
            try fresh.getOrElse(round())
            finally refresh.unlock()
        }
    }

  /** One probe round, all probes in parallel, bounded as a whole by `probeTimeoutMs`. */
  private def round(): Vector[CheckStatus] = {
    val deadline = System.nanoTime() + probeTimeoutMs * 1000000L
    val submitted = checks.map { c =>
      val task = new Callable[Boolean] {
        def call(): Boolean =
          try c.probe()
          catch { case NonFatal(_) => false }
      }
      c ->
        (try Some(probes.submit(task))
        catch { case _: RejectedExecutionException => None })
    }
    val results = submitted.map { case (c, f) =>
      val up = f.exists { fu =>
        try fu.get(math.max(1L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
        catch {
          case _: TimeoutException =>
            fu.cancel(true)
            false
          case _: InterruptedException =>
            fu.cancel(true)
            Thread.currentThread().interrupt()
            false
          case NonFatal(_) => false
        }
      }
      CheckStatus(c.name, if (up) "UP" else "DOWN")
    }
    cached = Some((nanoTime(), results))
    results
  }

  /** Opens the warm-up gate for good (called once startup warm-up has ended, in any way). */
  def warmUpFinished(): Unit = warmedUp.set(true)

  /** True once the warm-up gate is open (always true for an ungated instance). */
  def isWarmedUp: Boolean = warmedUp.get()

  /** Stops admitting new traffic: readiness fails from now on (graceful shutdown). */
  def startDraining(): Unit = draining.set(true)

  def close(): Unit = { probes.shutdownNow(); () }
}

object Health {

  /** The check `/readyz` shows DOWN while the startup warm-up has not finished. */
  val WarmUpCheck = "warm-up"
}
