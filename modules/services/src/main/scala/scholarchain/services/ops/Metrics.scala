package scholarchain.services.ops

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.LongAdder

import scala.jdk.CollectionConverters.*

/**
 * In-process request and dependency metrics, rendered in the Prometheus text exposition format
 * (0.0.4) by `GET /metrics`. Label values are bounded: the service name, the route template (never
 * the raw path), the method, the status code, the dependency name, and a fixed outcome vocabulary.
 * No request payload, identifier, or credential is ever a label.
 */
final class Metrics(service: String) {
  val LatencyBucketsMs: Vector[Long] = Vector(5L, 10L, 25L, 50L, 100L, 250L, 500L, 1000L, 2500L,
    5000L, 10000L, 30000L)

  private final class Histogram {
    val buckets: Vector[LongAdder] = LatencyBucketsMs.map(_ => new LongAdder)
    val count = new LongAdder
    val sum = new LongAdder
    def observe(ms: Long): Unit = {
      LatencyBucketsMs.zip(buckets).foreach { case (b, a) => if (ms <= b) a.increment() }
      count.increment()
      sum.add(ms)
    }
  }

  private val requests = new ConcurrentHashMap[(String, String, Int), LongAdder]()
  private val latency = new ConcurrentHashMap[String, Histogram]()
  private val dependency = new ConcurrentHashMap[(String, String), LongAdder]()

  def recordRequest(route: String, method: String, status: Int, latencyMs: Long): Unit = {
    requests.computeIfAbsent((route, method, status), _ => new LongAdder).increment()
    latency.computeIfAbsent(route, _ => new Histogram).observe(math.max(0L, latencyMs))
  }

  /** `outcome` is one of SUCCESS, FAILURE, TIMEOUT, REJECTED, CIRCUIT_OPEN. */
  def recordDependency(name: String, outcome: String): Unit =
    dependency.computeIfAbsent((name, outcome), _ => new LongAdder).increment()

  def requestCount(route: String, method: String, status: Int): Long =
    Option(requests.get((route, method, status))).map(_.sum()).getOrElse(0L)

  def dependencyCount(name: String, outcome: String): Long =
    Option(dependency.get((name, outcome))).map(_.sum()).getOrElse(0L)

  private def esc(s: String): String =
    s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

  def render(breakers: Vector[(String, Int)]): String = {
    val sb = new StringBuilder
    val svc = s"""service="${esc(service)}""""
    sb ++= "# TYPE scholarchain_http_requests_total counter\n"
    requests.asScala.toVector.sortBy(k => (k._1._1, k._1._2, k._1._3)).foreach {
      case ((r, m, s), n) =>
        sb ++= s"""scholarchain_http_requests_total{$svc,route="${esc(
            r
          )}",method="$m",status="$s"} ${n.sum()}\n"""
    }
    sb ++= "# TYPE scholarchain_http_request_duration_ms histogram\n"
    latency.asScala.toVector.sortBy(_._1).foreach { case (r, h) =>
      val l = s"""$svc,route="${esc(r)}""""
      LatencyBucketsMs.zip(h.buckets).foreach { case (b, a) =>
        sb ++= s"""scholarchain_http_request_duration_ms_bucket{$l,le="$b"} ${a.sum()}\n"""
      }
      sb ++= s"""scholarchain_http_request_duration_ms_bucket{$l,le="+Inf"} ${h.count.sum()}\n"""
      sb ++= s"""scholarchain_http_request_duration_ms_sum{$l} ${h.sum.sum()}\n"""
      sb ++= s"""scholarchain_http_request_duration_ms_count{$l} ${h.count.sum()}\n"""
    }
    sb ++= "# TYPE scholarchain_dependency_calls_total counter\n"
    dependency.asScala.toVector.sortBy(_._1).foreach { case ((d, o), n) =>
      sb ++= s"""scholarchain_dependency_calls_total{$svc,dependency="${esc(
          d
        )}",outcome="$o"} ${n.sum()}\n"""
    }
    sb ++= "# TYPE scholarchain_circuit_breaker_state gauge\n"
    breakers.sortBy(_._1).foreach { case (d, state) =>
      sb ++= s"""scholarchain_circuit_breaker_state{$svc,dependency="${esc(d)}"} $state\n"""
    }
    sb.result()
  }
}
