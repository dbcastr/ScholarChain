package scholarchain.storage

import scholarchain.core.config.{
  CircuitBreakerConfig,
  EvidenceServiceConfig,
  GraphServiceConfig,
  QueryServiceConfig,
  ServiceInstanceConfig,
  ServicesAuthConfig,
  ServicesBindingConfig,
  ServicesConfig,
  ServicesHttpConfig,
  ServicesRuntimeConfig,
  ServicesTablesConfig
}
import scholarchain.core.ids.{ContentHash, IdempotencyRecordId, QueryId}
import scholarchain.core.model.{
  IdempotencyRecord,
  IdempotencyState,
  IdempotentOperation,
  QueryExecutionMode,
  QueryJob,
  QueryJobMessage
}

/**
 * The `servicesRuntime` section for storage tests, built directly (storage tests have no services
 * YAML): the same shape as the `core` example, with job-queue values that fit the storage test
 * configuration's `storageRuntime.http` (socket 5300 ms, attempt 4900 ms, so a 4 s long poll).
 * Every value used by an assertion is distinct, so a test fails if the wiring reads another key.
 */
object ServicesStorageFixtures {
  import StorageFixtures.GraphRun

  val JobQueueUrl = "https://sqs.us-east-1.amazonaws.com/123456789012/query-jobs-test"
  val JobDlqUrl = "https://sqs.us-east-1.amazonaws.com/123456789012/query-jobs-dlq-test"
  val JobTable = "t-query-jobs"
  val IdempotencyTable = "t-idempotency"

  val JobTtlSeconds = 604800
  val IdempotencyTtlSeconds = 86400

  private val breaker = CircuitBreakerConfig(5, 30000, 2)
  // readinessCacheMs 5000 >= readinessProbeTimeoutMs 2000 (the core readiness-cache rule).
  private def instance(port: Int) =
    ServiceInstanceConfig(port, 16, 100, 8, 32, 2500, breaker, 2000, 5000)

  val query: QueryServiceConfig = QueryServiceConfig(
    instance(8081),
    maxQuestionCodePoints = 2000,
    minTimeoutMs = 16000,
    defaultTimeoutMs = 20000,
    maxTimeoutMs = 45000,
    idempotencyTtlSeconds = IdempotencyTtlSeconds,
    jobTtlSeconds = JobTtlSeconds,
    jobQueueUrl = JobQueueUrl,
    workerConcurrency = 2,
    jobDeadLetterQueueUrl = JobDlqUrl,
    jobMaxReceiveCount = 3,
    jobVisibilityTimeoutSeconds = 360,
    jobReceiveWaitTimeSeconds = 4,
    jobReceiveBatchSize = 5
  )

  val runtime: ServicesRuntimeConfig = ServicesRuntimeConfig(
    ServicesBindingConfig(GraphRun, StorageFixtures.OtherRun, StorageFixtures.MetricVersion),
    ServicesTablesConfig(JobTable, IdempotencyTable),
    ServicesAuthConfig("SCHOLARCHAIN_API_KEYS_DOCUMENT"),
    metricsEnabled = true,
    // drainSeconds 60: 60000 ms > query.maxTimeoutMs 45000 (the core drain rule).
    ServicesHttpConfig("0.0.0.0", 65536, 60, 120),
    query,
    instance(8082),
    EvidenceServiceConfig(instance(8083), 4000),
    GraphServiceConfig(instance(8084), 10, 25),
    instance(8085)
  )

  lazy val config: ServicesConfig = ServicesConfig(ConfigFixture.config, runtime)

  // ---- records ---------------------------------------------------------------------------------

  /** Epoch millis of 2026-11-05T12:00:00Z, the fixture "now". */
  val NowMillis: Long = java.time.Instant.parse("2026-11-05T12:00:00Z").toEpochMilli

  def ts(secondsAfterNow: Long): String =
    java.time.Instant.ofEpochMilli(NowMillis).plusSeconds(secondsAfterNow).toString

  val Question = "Who are the closest collaborators of researcher 1?"
  val QueryA: String =
    QueryId.fromUuid(java.util.UUID.fromString("00000000-0000-4000-8000-00000000000a"))
  val JobA = "job-00000000-0000-4000-8000-0000000000a1"
  val Principal = "demo-client"

  def queued(jobId: String = JobA, at: String = ts(0)): QueryJob =
    QueryJob.queued(jobId, QueryA, Principal, ContentHash.ofText(Question), at)

  def message(jobId: String = JobA, question: String = Question): QueryJobMessage =
    QueryJobMessage(
      QueryJobMessage.SchemaVersion,
      jobId,
      QueryA,
      Principal,
      question,
      ContentHash.ofText(question),
      ts(1),
      1
    )

  /** The ContentHash of a client's Idempotency-Key; the key itself appears only here. */
  def keyHash(rawKey: String): String = ContentHash.ofText(rawKey)

  def idempotency(
      rawKey: String = "client-key-0001",
      body: String = """{"question":"q"}""",
      mode: QueryExecutionMode = QueryExecutionMode.Sync,
      jobId: Option[String] = None,
      createdAt: Long = 0L,
      lifetimeSeconds: Long = IdempotencyTtlSeconds.toLong
  ): IdempotencyRecord = {
    val kh = keyHash(rawKey)
    IdempotencyRecord(
      IdempotencyRecord.SchemaVersion,
      IdempotencyRecordId.of(Principal, IdempotentOperation.PostQuery, kh).toOption.get,
      Principal,
      IdempotentOperation.PostQuery,
      kh,
      ContentHash.ofText(body),
      mode,
      IdempotencyState.InProgress,
      QueryA,
      jobId,
      ts(createdAt),
      ts(createdAt + lifetimeSeconds)
    )
  }
}
