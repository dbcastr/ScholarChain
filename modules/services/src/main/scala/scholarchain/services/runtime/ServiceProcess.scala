package scholarchain.services.runtime

import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean

import scala.util.control.NonFatal

import scholarchain.core.config.{ServicesConfig, ServicesHttpConfig}
import scholarchain.services.http.{JdkHttpServer, LogSink}
import scholarchain.services.ops.{WarmUp, WarmUpPolicy, WarmUpStep}
import scholarchain.services.worker.QueryWorker

/**
 * One running HTTP service: its listener over the assembled pipeline.
 *
 * [[start]] first runs the startup warm-up (`Assembled.warmUp`, bounded by `warmUpPolicy`), and
 * only then binds the listener. The load balancer's health check is `/healthz` (liveness, which
 * never calls a dependency), so not listening is the only state in which a new task gets no
 * traffic: the first request therefore never pays a dependency's cold-start costs. A warm-up that
 * fails or runs out of budget is logged with its reason code and the service starts listening
 * anyway, with readiness decided by its probes as before; refusing to listen would fail `/healthz`
 * and make the orchestrator replace the task over and over (a crash loop) for what is often only a
 * slow first call.
 *
 * [[shutdown]] is the graceful drain: readiness fails at once (DRAINING, bypassing the readiness
 * cache), the listener stops accepting, in-flight exchanges get up to `http.drainSeconds` in total
 * to finish (a query-api request is bounded by `query.maxTimeoutMs`, which `core` keeps below the
 * drain), then the service's resources are closed. Idempotent. A shutdown during warm-up closes the
 * resources at once, and [[start]] then refuses to bind.
 */
final class ServiceRunner(val assembled: Assembled, warmUpPolicy: WarmUpPolicy, log: LogSink) {
  private val stopped = new AtomicBoolean(false)
  private val lock = new Object
  private var server: Option[JdkHttpServer] = None

  /** Warms up, then starts listening; returns the bound port. */
  def start(): Int = {
    val _ = assembled.warmUp(warmUpPolicy, log)
    lock.synchronized {
      if (stopped.get()) throw new IllegalStateException("the service stopped during warm-up")
      val s = new JdkHttpServer(assembled.pipeline, assembled.limits)
      server = Some(s)
      s.start()
    }
  }

  def shutdown(): Unit =
    if (stopped.compareAndSet(false, true)) {
      assembled.health.startDraining()
      try lock.synchronized(server).foreach(_.stop())
      finally assembled.close()
    }
}

/**
 * The running query worker: [[shutdown]] sets `stop` (no new wave, no job from a receive that
 * returns afterwards, no further dead-letter drain) and waits up to `http.drainSeconds` for the
 * current wave. Everything the worker does once `stop` is set (the wave in flight with the settling
 * of its last deliveries, the hand-off of last deliveries received afterwards, a dead-letter drain
 * in flight) ends within `query.maxTimeoutMs` of the last instant the worker saw `stop` unset,
 * which precedes this call (see `QueryWorker`), and `core` guarantees `drainSeconds * 1000 >
 * maxTimeoutMs`, so that work finishes within the drain; anything cut off is not acknowledged and
 * SQS redelivers it (or redrives it to the dead-letter queue, whose drain settles the job).
 *
 * The hand-off of a last delivery received while stopping is best effort, inside that same bound:
 * one that cannot start before it (a later wave of the same receive behind a wave that runs to its
 * deadline, or a receive whose long poll returns after the bound has passed), or that is cut off,
 * is redriven and its job FAILED by the drain (`DELIVERY_EXHAUSTED`). A deployment can therefore
 * use up a job's last delivery; the job still ends with a typed, retryable error.
 */
final class WorkerRunner(
    worker: QueryWorker,
    drainSeconds: Int,
    onClose: () => Unit,
    warmUpSteps: Vector[WarmUpStep]
) {
  private val stop = new AtomicBoolean(false)
  private val finished = new CountDownLatch(1)

  /**
   * Runs the startup warm-up (bounded by `policy`; a failure is logged and never stops the worker),
   * then polls until [[shutdown]].
   */
  def run(policy: WarmUpPolicy, log: LogSink): Unit =
    try {
      if (!stop.get()) { val _ = WarmUp.run("query-worker", warmUpSteps, policy, log) }
      worker.run(stop)
    } finally finished.countDown()

  def shutdown(): Unit = {
    stop.set(true)
    val _ = finished.await(drainSeconds.toLong, TimeUnit.SECONDS)
    try worker.close()
    finally onClose()
  }
}

/**
 * Process plumbing shared by the six main classes: configuration, the JDK HTTP server's time
 * limits, the SIGTERM drain hook, and exit codes. Startup errors are logged as one structured line
 * (configuration paths and fixed reasons; never a value of a secret, key, or document) and end the
 * process with status 1.
 */
object ServiceProcess {

  /**
   * The JDK HTTP server's request and response time limits, in seconds, from
   * `http.maxRequestSeconds` (`sun.net.httpserver.maxReqTime`: the time to read a request;
   * `sun.net.httpserver.maxRspTime`: the time to write a response). The server reads them once,
   * when its first instance is created, so [[installHttpTimeLimits]] runs before any listener.
   */
  def httpTimeLimits(http: ServicesHttpConfig): Map[String, String] = Map(
    "sun.net.httpserver.maxReqTime" -> http.maxRequestSeconds.toString,
    "sun.net.httpserver.maxRspTime" -> http.maxRequestSeconds.toString
  )

  def installHttpTimeLimits(config: ServicesConfig): Unit =
    httpTimeLimits(config.servicesRuntime.http).foreach { case (k, v) =>
      val _ = System.setProperty(k, v)
    }

  /**
   * The one structured line a startup failure logs. The reason is redacted with
   * [[QueryEmbedding.redact]] (the Voyage API key's value never reaches a log, even if a reason
   * quoted it).
   */
  def startupFailedLine(service: String, reason: String, env: Map[String, String]): String =
    ujson.write(ujson.Obj(
      "event" -> "startup_failed",
      "service" -> service,
      "reason" -> QueryEmbedding.redact(reason, env)
    ))

  private def fail(log: LogSink, service: String, env: Map[String, String])(reason: String)
      : Nothing = {
    log.warn(startupFailedLine(service, reason, env))
    sys.exit(1)
  }

  private def hook(name: String)(body: => Unit): Unit =
    Runtime.getRuntime.addShutdownHook(new Thread(
      () =>
        try body
        catch { case NonFatal(_) => () },
      s"$name-drain"
    ))

  /** Runs one HTTP service until SIGTERM. */
  def runApi(kind: ServiceKind, env: Map[String, String] = sys.env): Unit = {
    val log = LogSink.slf4j(kind.id)
    val (config, assembled) = (for {
      config <- Composition.configFrom(env)
      _ = installHttpTimeLimits(config)
      auth <- Composition.authenticator(config, env.get)
      a <- AwsRuntime.assemble(kind, config, auth, env)
    } yield (config, a)).fold(fail(log, kind.id, env), identity)
    val runner = new ServiceRunner(assembled, WarmUpPolicy.from(config), log)
    val done = new CountDownLatch(1)
    hook(kind.id) {
      try runner.shutdown()
      finally done.countDown()
    }
    // Warm-up, then listen (see ServiceRunner). A SIGTERM during warm-up makes start refuse to
    // bind; the process then just waits for its shutdown hook to finish.
    val started =
      try Some(runner.start())
      catch { case _: IllegalStateException => None }
    started.foreach(port =>
      log.info(ujson.write(ujson.Obj(
        "event" -> "started",
        "service" -> kind.id,
        "port" -> port,
        "routes" -> ujson.Arr.from(assembled.pipeline.table.map(ujson.Str(_)))
      )))
    )
    done.await()
  }

  /** Runs the query worker until SIGTERM. */
  def runWorker(env: Map[String, String] = sys.env): Unit = {
    val name = "query-worker"
    val log = LogSink.slf4j(name)
    val (config, runner) = (for {
      config <- Composition.configFrom(env)
      r <- AwsRuntime.worker(config, env)
    } yield (config, r)).fold(fail(log, name, env), identity)
    hook(name)(runner.shutdown())
    log.info(ujson.write(ujson.Obj("event" -> "started", "service" -> name)))
    runner.run(WarmUpPolicy.from(config), log)
  }
}
