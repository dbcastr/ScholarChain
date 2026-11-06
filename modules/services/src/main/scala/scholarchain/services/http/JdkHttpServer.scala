package scholarchain.services.http

import java.io.{ByteArrayOutputStream, InputStream}
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.{
  ArrayBlockingQueue, RejectedExecutionHandler, ThreadFactory, ThreadPoolExecutor, TimeUnit
}
import java.util.concurrent.atomic.AtomicInteger

import scala.jdk.CollectionConverters.*

import com.sun.net.httpserver.{HttpExchange, HttpHandler, HttpServer}

/**
 * Listener bounds of one service process: bind address and port, request worker threads, the
 * bounded queue of accepted requests waiting for a worker, and the maximum request body size.
 */
final case class ServerLimits(
    host: String,
    port: Int,
    workerThreads: Int,
    queueCapacity: Int,
    maxBodyBytes: Int,
    drainSeconds: Int
) {
  require(port >= 0 && port <= 65535, "port must be within 0..65535")
  require(workerThreads >= 1 && workerThreads <= 512, "workerThreads must be within 1..512")
  require(queueCapacity >= 1 && queueCapacity <= 10000, "queueCapacity must be within 1..10000")
  require(
    maxBodyBytes >= 256 && maxBodyBytes <= 1048576,
    "maxBodyBytes must be within 256..1048576"
  )
  require(drainSeconds >= 0 && drainSeconds <= 120, "drainSeconds must be within 0..120")
}

/**
 * The HTTP listener: the JDK's built-in `com.sun.net.httpserver` (no extra dependency, no Netty),
 * delegating every request to the [[HttpPipeline]].
 *
 *   - Admission control: requests run on `workerThreads` threads with at most `queueCapacity`
 *     waiting. When both are full the request is answered at once, on the accepting thread, with
 *     503 OVERLOADED (`Retry-After`), so overload never grows an unbounded queue.
 *   - Body bound: a declared `Content-Length` above `maxBodyBytes` is refused before reading; a
 *     body that grows past it while reading is refused too (413 PAYLOAD_TOO_LARGE).
 *   - Graceful stop: [[stop]] stops accepting and lets in-flight exchanges finish for up to
 *     `drainSeconds`.
 */
final class JdkHttpServer(pipeline: HttpPipeline, limits: ServerLimits) {
  private val overloaded = new ThreadLocal[Boolean] {
    override def initialValue(): Boolean = false
  }
  private val counter = new AtomicInteger(0)
  private val executor = new ThreadPoolExecutor(
    limits.workerThreads,
    limits.workerThreads,
    60L,
    TimeUnit.SECONDS,
    new ArrayBlockingQueue[Runnable](limits.queueCapacity),
    new ThreadFactory {
      def newThread(r: Runnable): Thread = {
        val t = new Thread(r, s"${pipeline.service}-http-${counter.incrementAndGet()}")
        t.setDaemon(true)
        t
      }
    },
    new RejectedExecutionHandler {
      // Runs the exchange on the accepting thread with the overload flag set: the handler then only
      // writes a small 503 and never does request work there.
      def rejectedExecution(r: Runnable, e: ThreadPoolExecutor): Unit = {
        overloaded.set(true)
        try r.run()
        finally overloaded.set(false)
      }
    }
  )

  private val server: HttpServer =
    HttpServer.create(new InetSocketAddress(limits.host, limits.port), limits.queueCapacity)

  server.setExecutor(executor)
  server.createContext(
    "/",
    new HttpHandler {
      def handle(ex: HttpExchange): Unit =
        try respond(ex, process(ex))
        finally ex.close()
    }
  )

  private def headersOf(ex: HttpExchange): Map[String, String] =
    ex.getRequestHeaders.asScala.toMap.collect {
      case (k, vs) if k != null && !vs.isEmpty => k.toLowerCase(java.util.Locale.ROOT) -> vs.get(0)
    }

  private def readBounded(in: InputStream, max: Int): Option[Array[Byte]] = {
    val out = new ByteArrayOutputStream()
    val buf = new Array[Byte](8192)
    var total = 0
    var n = in.read(buf)
    while (n >= 0 && total <= max) {
      total += n
      if (total <= max) out.write(buf, 0, n)
      n = if (total <= max) in.read(buf) else -1
    }
    if (total > max) None else Some(out.toByteArray)
  }

  private def process(ex: HttpExchange): ApiResponse = {
    val uri = ex.getRequestURI
    val headers = headersOf(ex)
    val head = ApiRequest(
      ex.getRequestMethod,
      Option(uri.getRawPath).getOrElse("/"),
      Option(uri.getRawQuery),
      headers,
      Array.emptyByteArray
    )
    val declared = headers.get("content-length").flatMap(_.trim.toLongOption)
    if (overloaded.get())
      pipeline.reject(
        head,
        ApiError(ErrorCode.Overloaded, "the service is at capacity; retry later")
      )
    else if (declared.exists(_ > limits.maxBodyBytes))
      pipeline.reject(head, ApiError(ErrorCode.PayloadTooLarge, "the request body is too large"))
    else
      readBounded(ex.getRequestBody, limits.maxBodyBytes) match {
        case None =>
          pipeline.reject(
            head,
            ApiError(ErrorCode.PayloadTooLarge, "the request body is too large")
          )
        case Some(body) => pipeline.handle(head.copy(body = body))
      }
  }

  private def respond(ex: HttpExchange, r: ApiResponse): Unit = {
    val bytes = r.body.getBytes(StandardCharsets.UTF_8)
    val h = ex.getResponseHeaders
    h.set("Content-Type", r.contentType)
    r.headers.foreach { case (k, v) => h.set(k, v) }
    ex.sendResponseHeaders(r.status, if (bytes.isEmpty) -1L else bytes.length.toLong)
    if (bytes.nonEmpty) {
      val os = ex.getResponseBody
      try os.write(bytes)
      finally os.close()
    }
  }

  /** Starts listening; returns the bound port (useful with port 0 in tests). */
  def start(): Int = {
    server.start()
    server.getAddress.getPort
  }

  /**
   * Stops accepting, then gives the exchanges in flight one shared deadline of `drainSeconds` in
   * total (the listener's own wait and the request workers' termination together, never twice the
   * drain).
   */
  def stop(): Unit = {
    val deadline = System.nanoTime() + limits.drainSeconds.toLong * 1000000000L
    server.stop(limits.drainSeconds)
    executor.shutdown()
    val _ =
      executor.awaitTermination(math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
  }
}
