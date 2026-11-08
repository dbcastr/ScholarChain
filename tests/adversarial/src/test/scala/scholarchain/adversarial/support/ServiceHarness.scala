package scholarchain.adversarial.support

import scholarchain.core.model.TimeWindow
import scholarchain.services.app.{GraphService, GraphSettings}
import scholarchain.services.auth.{ApiKeyAuthenticator, ApiKeyEntry, ApiKeys, Scope}
import scholarchain.services.http.{ApiRequest, ApiResponse, HttpPipeline, LogSink, RequestIdSource}
import scholarchain.services.ops.{Health, Metrics}
import scholarchain.services.resilience.{BreakerPolicy, Bulkhead, CircuitBreaker, Downstream}
import scholarchain.services.runtime.{ApiAssembly, ApiBackend}
import scholarchain.storage.neptune.GraphReader

/**
 * Assembles real services pipelines (ApiAssembly, HttpPipeline, ApiKeyAuthenticator, Downstream)
 * over in-memory backends, with a log sink that captures every line. Keys are dummy test values.
 */
object ServiceHarness {
  val GraphKey = "adv-test-key-graph-read-0123456789abcdef"
  val QueryKey = "adv-test-key-query-write-0123456789abcdef"
  val OtherQueryKey = "adv-test-key-query-other-0123456789abcdef"
  val MetricsKey = "adv-test-key-metrics-read-0123456789abcde"

  /** A well-formed key that no entry has. */
  val UnknownKey = "adv-test-key-not-registered-0123456789abc"

  def authenticator: ApiKeyAuthenticator = ApiKeyAuthenticator.of(Vector(
    ApiKeyEntry("graph-reader", ApiKeys.digestHex(GraphKey), Set(Scope.GraphRead)),
    ApiKeyEntry("query-client", ApiKeys.digestHex(QueryKey), Set(Scope.QueryWrite, Scope.JobsRead)),
    ApiKeyEntry(
      "other-client",
      ApiKeys.digestHex(OtherQueryKey),
      Set(Scope.QueryWrite, Scope.JobsRead)
    ),
    ApiKeyEntry("metrics-reader", ApiKeys.digestHex(MetricsKey), Set(Scope.MetricsRead))
  )).fold(e => throw new IllegalStateException(e), identity)

  final class CapturingLog extends LogSink {
    private val buf = new java.util.concurrent.ConcurrentLinkedQueue[String]()
    def info(line: String): Unit = { buf.add(line); () }
    def warn(line: String): Unit = { buf.add(line); () }
    def all: Vector[String] = { import scala.jdk.CollectionConverters.*; buf.asScala.toVector }
  }

  def breaker(
      name: String,
      threshold: Int = 3,
      nowMillis: () => Long = () => System.currentTimeMillis()
  )
      : CircuitBreaker =
    new CircuitBreaker(
      name,
      BreakerPolicy.of(threshold, 30000L, 1).fold(
        e => throw new IllegalStateException(e),
        identity
      ),
      nowMillis
    )

  def downstream(name: String, metrics: Metrics, threshold: Int = 3): Downstream =
    new Downstream(name, breaker(name, threshold), new Bulkhead(s"$name-pool", 4, 4), metrics)

  final class Service(val pipeline: HttpPipeline, val metrics: Metrics, val log: CapturingLog) {
    def call(
        method: String,
        target: String,
        body: String = "",
        key: Option[String],
        headers: Map[String, String] = Map.empty
    ): ApiResponse = {
      val auth = key.map(k => "authorization" -> s"Bearer $k").toMap
      pipeline.handle(ApiRequest(method, target, auth ++ headers, body))
    }
  }

  def service(backend: ApiBackend, metrics: Metrics, breakers: Vector[CircuitBreaker]): Service = {
    val log = new CapturingLog
    val health = new Health(backend.kind.id, Vector.empty, 500L, 0L)
    val ids = new RequestIdSource(new java.util.Random(11L), () => 1793000000L)
    new Service(
      ApiAssembly.pipeline(backend, health, metrics, breakers, authenticator, log, ids, true),
      metrics,
      log
    )
  }

  final class GraphApi(val reader: GraphReader, timeoutMs: Long = 2000L, threshold: Int = 3) {
    val metrics = new Metrics("graph-api")
    val store: Downstream = downstream("graph-store", metrics, threshold)
    val settings: GraphSettings =
      GraphSettings(
        Vector(TimeWindow(2015, 2026), TimeWindow(2020, 2026)),
        GraphWorld.Policy,
        25,
        100,
        timeoutMs
      )
    val svc: Service =
      service(
        ApiBackend.Graph(new GraphService(reader, store, settings)),
        metrics,
        Vector(store.breaker)
      )
    def get(
        target: String,
        key: Option[String] = Some(GraphKey),
        headers: Map[String, String] = Map.empty
    )
        : ApiResponse =
      svc.call("GET", target, "", key, headers)
  }

  def errorCode(r: ApiResponse): String = ujson.read(r.body)("error")("code").str

  def header(r: ApiResponse, name: String): Option[String] =
    r.headers.find(_._1.equalsIgnoreCase(name)).map(_._2)

  def enc(s: String): String =
    java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8)
}
