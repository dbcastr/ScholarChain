package scholarchain.core.config

import scholarchain.core.model.WireValue

import Collect.*

/**
 * Neptune bulk loader `parallelism` values. The wire strings are the loader API values; the config
 * key `neptune.loadParallelism` accepts exactly these.
 */
sealed abstract class NeptuneLoadParallelism(val wire: String)
    extends WireValue
    with Product
    with Serializable
object NeptuneLoadParallelism {
  case object Low extends NeptuneLoadParallelism("LOW")
  case object Medium extends NeptuneLoadParallelism("MEDIUM")
  case object High extends NeptuneLoadParallelism("HIGH")
  case object Oversubscribe extends NeptuneLoadParallelism("OVERSUBSCRIBE")

  val values: Vector[NeptuneLoadParallelism] = Vector(Low, Medium, High, Oversubscribe)
  def fromWire(s: String): Option[NeptuneLoadParallelism] = values.find(_.wire == s)
}

/**
 * S3 Vectors index distance metrics. The wire strings are the S3 Vectors API values; the config key
 * `s3Vectors.distanceMetric` accepts exactly these.
 */
sealed abstract class VectorDistanceMetric(val wire: String)
    extends WireValue
    with Product
    with Serializable
object VectorDistanceMetric {
  case object Cosine extends VectorDistanceMetric("cosine")
  case object Euclidean extends VectorDistanceMetric("euclidean")

  val values: Vector[VectorDistanceMetric] = Vector(Cosine, Euclidean)
  def fromWire(s: String): Option[VectorDistanceMetric] = values.find(_.wire == s)
}

/**
 * `dynamodb.tables`: physical table name per logical table. Every name is an environment-specific
 * placeholder; the six keys are exactly `DynamoDbTables.Keys` (a missing or unknown key is an
 * error), and two logical tables may not share one physical table.
 */
final case class DynamoDbTables(
    runLedger: String,
    entityLinkCache: String,
    querySession: String,
    evidenceBundle: String,
    artifactRegistry: String,
    researcherMetricCache: String
) {

  /** (config key, physical name) in `DynamoDbTables.Keys` order. */
  def all: Vector[(String, String)] = DynamoDbTables.Keys.zip(
    Vector(
      runLedger,
      entityLinkCache,
      querySession,
      evidenceBundle,
      artifactRegistry,
      researcherMetricCache
    )
  )
}
object DynamoDbTables {
  val Keys: Vector[String] = Vector(
    "runLedger",
    "entityLinkCache",
    "querySession",
    "evidenceBundle",
    "artifactRegistry",
    "researcherMetricCache"
  )
}

/**
 * `dynamodb`: table names and the QuerySession TTL in seconds, within
 * `MinQuerySessionTtlSeconds..MaxQuerySessionTtlSeconds` (1 hour to 400 days).
 */
final case class DynamoDbConfig(tables: DynamoDbTables, querySessionTtlSeconds: Int)
object DynamoDbConfig {
  val MinQuerySessionTtlSeconds = 3600
  val MaxQuerySessionTtlSeconds = 34560000

  def from(doc: ConfigDocument): R[DynamoDbConfig] = {
    val tablesPath = "dynamodb.tables"
    val tables = noExtraKeys(doc, tablesPath, DynamoDbTables.Keys).flatMap { _ =>
      val names = DynamoDbTables.Keys.map(k => doc.envString(s"$tablesPath.$k"))
      build(names: _*)(names.map(get(_))).flatMap { ns =>
        val dupes = DynamoDbTables.Keys
          .zip(ns)
          .groupBy(_._2)
          .toVector
          .collect { case (_, ks) if ks.size > 1 => ks.map(_._1) }
          .sortBy(ks => DynamoDbTables.Keys.indexOf(ks.head))
        if (dupes.nonEmpty)
          Left(dupes.map(ks =>
            ConfigError(
              tablesPath,
              s"logical tables ${ks.mkString(", ")} resolve to the same physical table"
            )
          ))
        else Right(DynamoDbTables(ns(0), ns(1), ns(2), ns(3), ns(4), ns(5)))
      }
    }
    val ttl = intInRange(
      doc,
      "dynamodb.querySessionTtlSeconds",
      MinQuerySessionTtlSeconds,
      MaxQuerySessionTtlSeconds
    )
    build(tables, ttl)(DynamoDbConfig(get(tables), get(ttl)))
  }
}

/**
 * `storageRuntime.retry`: capped exponential backoff for storage calls. `maxAttempts` in 1..10 (1
 * means no retry); `1 <= baseDelayMs <= maxDelayMs <= 30000`; `1 <= maxElapsedMs <= 300000`.
 */
final case class StorageRetryConfig(
    maxAttempts: Int,
    baseDelayMs: Long,
    maxDelayMs: Long,
    maxElapsedMs: Long
)
object StorageRetryConfig {
  val MaxAttempts = 10
  val MaxDelayMs = 30000L
  val MaxElapsedMs = 300000L

  def from(doc: ConfigDocument): R[StorageRetryConfig] = {
    val p = "storageRuntime.retry"
    val attempts = intInRange(doc, s"$p.maxAttempts", 1, MaxAttempts)
    val base = longInRange(doc, s"$p.baseDelayMs", 1L, MaxDelayMs)
    val maxDelay = longInRange(doc, s"$p.maxDelayMs", 1L, MaxDelayMs)
    val elapsed = longInRange(doc, s"$p.maxElapsedMs", 1L, MaxElapsedMs)
    build(attempts, base, maxDelay, elapsed)(()).flatMap { _ =>
      val order = require(
        get(base) <= get(maxDelay),
        s"$p.baseDelayMs",
        "baseDelayMs must be <= maxDelayMs"
      )
      build(order)(StorageRetryConfig(get(attempts), get(base), get(maxDelay), get(elapsed)))
    }
  }
}

/**
 * `storageRuntime.http`: bounds of the storage HTTP client connection pool and of every storage SDK
 * call. Every key is required; none is defaulted.
 *   - `maxConnections` in 1..200: connection pool size.
 *   - `connectionTimeoutMs` in 1..30000: TCP connect timeout.
 *   - `socketTimeoutMs` in 1..300000: read timeout on an open connection.
 *   - `connectionAcquisitionTimeoutMs` in 1..60000: wait for a free pooled connection.
 *   - `connectionTimeToLiveMs` in 1..3600000: maximum lifetime of a pooled connection.
 *   - `apiCallTimeoutMs` in 1..300000: total time of one call, all attempts included.
 *   - `apiCallAttemptTimeoutMs`: one attempt; `1 <= apiCallAttemptTimeoutMs <= apiCallTimeoutMs`.
 */
final case class StorageHttpConfig(
    maxConnections: Int,
    connectionTimeoutMs: Int,
    socketTimeoutMs: Int,
    connectionAcquisitionTimeoutMs: Int,
    connectionTimeToLiveMs: Long,
    apiCallTimeoutMs: Int,
    apiCallAttemptTimeoutMs: Int
)
object StorageHttpConfig {
  val MaxConnections = 200
  val MaxConnectionTimeoutMs = 30000
  val MaxSocketTimeoutMs = 300000
  val MaxConnectionAcquisitionTimeoutMs = 60000
  val MaxConnectionTimeToLiveMs = 3600000L
  val MaxApiCallTimeoutMs = 300000

  def from(doc: ConfigDocument): R[StorageHttpConfig] = {
    val p = "storageRuntime.http"
    val pool = intInRange(doc, s"$p.maxConnections", 1, MaxConnections)
    val connect = intInRange(doc, s"$p.connectionTimeoutMs", 1, MaxConnectionTimeoutMs)
    val socket = intInRange(doc, s"$p.socketTimeoutMs", 1, MaxSocketTimeoutMs)
    val acquire = intInRange(
      doc,
      s"$p.connectionAcquisitionTimeoutMs",
      1,
      MaxConnectionAcquisitionTimeoutMs
    )
    val ttl = longInRange(doc, s"$p.connectionTimeToLiveMs", 1L, MaxConnectionTimeToLiveMs)
    val call = intInRange(doc, s"$p.apiCallTimeoutMs", 1, MaxApiCallTimeoutMs)
    val attempt = intInRange(doc, s"$p.apiCallAttemptTimeoutMs", 1, MaxApiCallTimeoutMs)
    build(pool, connect, socket, acquire, ttl, call, attempt)(()).flatMap { _ =>
      val order = require(
        get(attempt) <= get(call),
        s"$p.apiCallAttemptTimeoutMs",
        "apiCallAttemptTimeoutMs must be <= apiCallTimeoutMs"
      )
      build(order)(
        StorageHttpConfig(
          get(pool),
          get(connect),
          get(socket),
          get(acquire),
          get(ttl),
          get(call),
          get(attempt)
        )
      )
    }
  }
}

/**
 * `storageRuntime`: storage loader and adapter bounds.
 *   - `retry`: see `StorageRetryConfig`.
 *   - `load.maxRecords` (>= 1): the most records one load accepts; a larger input is refused, never
 *     partially loaded.
 *   - `neptune.csvRowsPerFile` (1..500000): rows per Neptune bulk-load CSV file.
 *   - `metrics.rankingDepth` (1..10000): exact top-N researchers stored per metric ranking.
 *   - `http`: see `StorageHttpConfig`.
 */
final case class StorageRuntimeConfig(
    retry: StorageRetryConfig,
    loadMaxRecords: Int,
    neptuneCsvRowsPerFile: Int,
    metricsRankingDepth: Int,
    http: StorageHttpConfig
)
object StorageRuntimeConfig {
  val MaxCsvRowsPerFile = 500000
  val MaxRankingDepth = 10000

  def from(doc: ConfigDocument): R[StorageRuntimeConfig] = {
    val p = "storageRuntime"
    val retry = StorageRetryConfig.from(doc)
    val maxRecords = positiveInt(doc, s"$p.load.maxRecords")
    val rows = intInRange(doc, s"$p.neptune.csvRowsPerFile", 1, MaxCsvRowsPerFile)
    val depth = intInRange(doc, s"$p.metrics.rankingDepth", 1, MaxRankingDepth)
    val http = StorageHttpConfig.from(doc)
    build(retry, maxRecords, rows, depth, http)(
      StorageRuntimeConfig(get(retry), get(maxRecords), get(rows), get(depth), get(http))
    )
  }
}
