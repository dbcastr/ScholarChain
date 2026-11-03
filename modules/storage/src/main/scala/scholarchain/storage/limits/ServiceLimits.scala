package scholarchain.storage.limits

/**
 * Documented AWS service limits that the storage adapters, batchers, and in-memory fakes enforce.
 *
 * Verification status (`verified`):
 *   - Phase 8 (2026-11-02): the S3 Vectors and Amazon SQS values marked `verified = true` were read
 *     on 2026-11-02 from the cited AWS documentation pages (fetched as HTML in the storage-engineer
 *     session). Where the page states a larger value than the constant (for example topK), the
 *     constant is the bound this code uses and its comment says so.
 *   - Every other value (DynamoDB, S3, Neptune) was recorded in Phase 7 without access to the pages
 *     and stays `verified = false` until it is re-read before the cloud phases (12-14).
 *
 * Where a documented value is uncertain (for example "40 KB", which may mean 40,000 or 40,960
 * bytes), the constant is the more conservative of the candidate values, so an unverified or
 * ambiguous limit can only make a batch smaller than necessary, never too large.
 *
 * SDK cross-check (Phase 7 rerun, AWS SDK for Java 2.57.6): the generated model classes of `s3`,
 * `dynamodb`, `s3vectors` and `neptunedata` carry no length, range or count constraint traits
 * (inspected with `javap -v`: only location and payload traits), and the four service jars ship no
 * service model JSON (`s3` has two endpoint-rule files only). None of the numeric limits below can
 * therefore be confirmed from the SDK. What the SDK does confirm, and the adapter tests assert
 * against the SDK enums: the S3 Vectors distance metric wire values (`cosine`, `euclidean`) and
 * data type (`float32`), the Neptune loader parallelism values (`LOW`, `MEDIUM`, `HIGH`,
 * `OVERSUBSCRIBE`) and format (`opencypher`), and that `ExecuteOpenCypherQuery` has no per-query
 * timeout field (so the server-side bound is the `neptune_query_timeout` cluster parameter, and the
 * adapter enforces the request budget client-side).
 */
final case class DocumentedLimit(
    name: String,
    value: Long,
    unit: String,
    source: String,
    verified: Boolean
)

object ServiceLimits {

  private val S3VectorsLimitsDoc =
    "https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-limitations.html"
  private val S3VectorsMetadataDoc =
    "https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-metadata-filtering.html"
  private val S3VectorsPutApi =
    "https://docs.aws.amazon.com/AmazonS3/latest/API/API_S3VectorBuckets_PutVectors.html"
  private val S3VectorsNaming =
    "https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-indexes.html"
  private val DynamoLimitsDoc =
    "https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/ServiceQuotas.html"
  private val DynamoItemSizeDoc =
    "https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/CapacityUnitCalculations.html"
  private val DynamoTtlDoc =
    "https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/TTL.html"
  private val S3KeyDoc =
    "https://docs.aws.amazon.com/AmazonS3/latest/userguide/object-keys.html"
  private val S3MetadataDoc =
    "https://docs.aws.amazon.com/AmazonS3/latest/userguide/UsingMetadata.html"
  private val S3ConditionalDoc =
    "https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html"
  private val NeptuneLoaderDoc =
    "https://docs.aws.amazon.com/neptune/latest/userguide/load-api-reference-load.html"
  private val NeptuneOpenCypherCsvDoc =
    "https://docs.aws.amazon.com/neptune/latest/userguide/bulk-load-tutorial-format-opencypher.html"
  private val NeptuneParamsDoc =
    "https://docs.aws.amazon.com/neptune/latest/userguide/parameters.html"
  private val NeptuneOpenCypherParamsDoc =
    "https://docs.aws.amazon.com/neptune/latest/userguide/opencypher-parameterized-queries.html"

  // ---- S3 Vectors ------------------------------------------------------------------------------
  // Read 2026-11-02: s3-vectors-limitations.html (all numeric rows), API PutVectors (1..500 vectors,
  // index name 3..63), PutInputVector (key length 1..1024), s3-vectors-indexes.html (naming,
  // dimension 1..4096, at most 10 non-filterable keys of 1..63 characters), and
  // s3-vectors-metadata-filtering.html (filter operators, $eq on arrays matches any element).

  private val S3VectorsInputVectorApi =
    "https://docs.aws.amazon.com/AmazonS3/latest/API/API_S3VectorBuckets_PutInputVector.html"
  private val S3VectorsInsertDoc =
    "https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-index-create.html"

  /** Vectors per PutVectors request. */
  val S3VectorsPutBatchMax: DocumentedLimit =
    DocumentedLimit("s3vectors.putVectors.maxVectors", 500, "vectors", S3VectorsPutApi, true)

  /**
   * Keys per GetVectors request (documented 100). DeleteVectors allows 500 per call
   * ([[S3VectorsDeleteBatchMax]]); the integration cleanup still deletes at most this many per
   * call.
   */
  val S3VectorsGetBatchMax: DocumentedLimit =
    DocumentedLimit("s3vectors.getVectors.maxKeys", 100, "keys", S3VectorsLimitsDoc, true)

  /** Vectors per DeleteVectors request. */
  val S3VectorsDeleteBatchMax: DocumentedLimit =
    DocumentedLimit("s3vectors.deleteVectors.maxKeys", 500, "keys", S3VectorsLimitsDoc, true)

  /**
   * topK per QueryVectors request as used here: 100, the documented results per response page. The
   * service accepts topK up to 10,000 with pagination; this code never follows continuation tokens,
   * so it bounds topK by one page.
   */
  val S3VectorsTopKMax: DocumentedLimit =
    DocumentedLimit(
      "s3vectors.queryVectors.resultsPerPage",
      100,
      "results",
      S3VectorsLimitsDoc,
      true
    )

  /** Vector dimension range (float32 vectors). */
  val S3VectorsDimensionMin: DocumentedLimit =
    DocumentedLimit("s3vectors.index.minDimension", 1, "dimensions", S3VectorsLimitsDoc, true)
  val S3VectorsDimensionMax: DocumentedLimit =
    DocumentedLimit("s3vectors.index.maxDimension", 4096, "dimensions", S3VectorsLimitsDoc, true)

  /**
   * Total metadata (filterable plus non-filterable) per vector: documented "up to 40 KB"; the
   * conservative reading 40,000 bytes is used.
   */
  val S3VectorsTotalMetadataBytes: DocumentedLimit =
    DocumentedLimit("s3vectors.vector.totalMetadata", 40000, "bytes", S3VectorsLimitsDoc, true)

  /**
   * Filterable metadata per vector: documented "up to 2 KB"; the conservative reading 2,000 bytes
   * is used. Sizes are measured as the UTF-8 bytes of the compact JSON object, an approximation of
   * the service's accounting (the exact accounting is not documented).
   */
  val S3VectorsFilterableMetadataBytes: DocumentedLimit =
    DocumentedLimit("s3vectors.vector.filterableMetadata", 2000, "bytes", S3VectorsLimitsDoc, true)

  /** Metadata keys per vector. */
  val S3VectorsMetadataKeysMax: DocumentedLimit =
    DocumentedLimit("s3vectors.vector.metadataKeys", 50, "keys", S3VectorsLimitsDoc, true)

  /** Non-filterable metadata keys declared per index at creation. */
  val S3VectorsNonFilterableKeysMax: DocumentedLimit =
    DocumentedLimit("s3vectors.index.nonFilterableKeys", 10, "keys", S3VectorsLimitsDoc, true)

  /** Length of a non-filterable metadata key name. */
  val S3VectorsNonFilterableKeyNameMax: DocumentedLimit =
    DocumentedLimit("s3vectors.index.nonFilterableKeyName", 63, "characters", S3VectorsNaming, true)

  /** Vector key length. */
  val S3VectorsKeyMaxLength: DocumentedLimit =
    DocumentedLimit("s3vectors.vector.keyLength", 1024, "characters", S3VectorsInputVectorApi, true)

  /** Vector bucket and index names: 3 to 63 characters, lowercase letters, digits, '-' and '.'. */
  val S3VectorsNameMinLength: DocumentedLimit =
    DocumentedLimit("s3vectors.name.minLength", 3, "characters", S3VectorsNaming, true)
  val S3VectorsNameMaxLength: DocumentedLimit =
    DocumentedLimit("s3vectors.name.maxLength", 63, "characters", S3VectorsNaming, true)

  /** Request payload size of any S3 Vectors request. */
  val S3VectorsRequestPayloadBytes: DocumentedLimit =
    DocumentedLimit(
      "s3vectors.request.payload",
      20L * 1024 * 1024,
      "bytes",
      S3VectorsLimitsDoc,
      true
    )

  /**
   * Combined PutVectors and DeleteVectors requests per second per index, and combined vectors
   * inserted and deleted per second per index; above either, the service answers 429
   * TooManyRequestsException (THROTTLED, retried by the storage Retrier).
   */
  val S3VectorsWriteRequestsPerSecond: DocumentedLimit =
    DocumentedLimit(
      "s3vectors.index.writeRequestsPerSecond",
      1000,
      "requests/s",
      S3VectorsInsertDoc,
      true
    )
  val S3VectorsWriteVectorsPerSecond: DocumentedLimit =
    DocumentedLimit(
      "s3vectors.index.writeVectorsPerSecond",
      2500,
      "vectors/s",
      S3VectorsLimitsDoc,
      true
    )

  /**
   * Request payload budget the writer keeps per PutVectors call: a self-imposed 4 MiB, below the
   * documented 20 MiB request payload limit ([[S3VectorsRequestPayloadBytes]]).
   */
  val S3VectorsPutPayloadBudgetBytes: DocumentedLimit =
    DocumentedLimit(
      "scholarchain.s3vectors.putPayloadBudget",
      4L * 1024 * 1024,
      "bytes",
      "self-imposed, below s3vectors.request.payload",
      true
    )

  /**
   * PutVectors overwrites an existing key completely ("If you put a vector with a key that already
   * exists in the index, it will overwrite the existing vector completely"). The writer therefore
   * reads existing keys before every put and never relies on the service to refuse a rewrite.
   */
  val S3VectorsOverwriteNote: String =
    s"PutVectors on an existing key overwrites it completely ($S3VectorsInsertDoc)"

  /**
   * Filter semantics the fake implements: `$eq` and `$in` on a list-valued key match when any
   * element matches; non-filterable keys are fixed at index creation and cannot be filtered on.
   */
  val S3VectorsFilterNote: String =
    s"$$eq on an array value matches any element; non-filterable keys are not filterable ($S3VectorsMetadataDoc)"

  // ---- Amazon SQS ------------------------------------------------------------------------------
  // Read 2026-11-02: quotas-messages.html, quotas-queues.html, API SendMessageBatch, ReceiveMessage,
  // DeleteMessage, SetQueueAttributes, sqs-dead-letter-queues.html, sqs-visibility-timeout.html and
  // standard-queues-at-least-once-delivery.html.

  private val SqsMessageQuotas =
    "https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/quotas-messages.html"
  private val SqsQueueQuotas =
    "https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/quotas-queues.html"
  private val SqsSendBatchApi =
    "https://docs.aws.amazon.com/AWSSimpleQueueService/latest/APIReference/API_SendMessageBatch.html"
  private val SqsReceiveApi =
    "https://docs.aws.amazon.com/AWSSimpleQueueService/latest/APIReference/API_ReceiveMessage.html"
  private val SqsSetAttributesApi =
    "https://docs.aws.amazon.com/AWSSimpleQueueService/latest/APIReference/API_SetQueueAttributes.html"
  private val SqsDeleteApi =
    "https://docs.aws.amazon.com/AWSSimpleQueueService/latest/APIReference/API_DeleteMessage.html"
  private val SqsDlqDoc =
    "https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-dead-letter-queues.html"
  private val SqsPricing = "https://aws.amazon.com/sqs/pricing/"

  /** Message body size (1 byte to 1 MiB). */
  val SqsMessageMaxBytes: DocumentedLimit =
    DocumentedLimit("sqs.message.maxSize", 1048576, "bytes", SqsMessageQuotas, true)

  /** Entries per SendMessageBatch / DeleteMessageBatch request. */
  val SqsBatchMaxEntries: DocumentedLimit =
    DocumentedLimit("sqs.batch.maxEntries", 10, "messages", SqsMessageQuotas, true)

  /** Sum of the message bodies of one SendMessageBatch request. */
  val SqsBatchPayloadMaxBytes: DocumentedLimit =
    DocumentedLimit("sqs.batch.maxPayload", 1048576, "bytes", SqsSendBatchApi, true)

  /** Batch entry ID: up to 80 characters of [A-Za-z0-9_-]. */
  val SqsBatchEntryIdMaxLength: DocumentedLimit =
    DocumentedLimit("sqs.batch.entryIdLength", 80, "characters", SqsMessageQuotas, true)

  /** Messages per ReceiveMessage call (1 to 10). */
  val SqsReceiveMaxMessages: DocumentedLimit =
    DocumentedLimit("sqs.receive.maxMessages", 10, "messages", SqsReceiveApi, true)

  /** Long-polling wait time (0 to 20 seconds). */
  val SqsWaitTimeMaxSeconds: DocumentedLimit =
    DocumentedLimit("sqs.receive.maxWaitTime", 20, "seconds", SqsQueueQuotas, true)

  /** Visibility timeout (0 seconds to 12 hours). */
  val SqsVisibilityTimeoutMaxSeconds: DocumentedLimit =
    DocumentedLimit("sqs.visibilityTimeout.max", 43200, "seconds", SqsSetAttributesApi, true)

  /** Message retention period (60 seconds to 14 days). */
  val SqsRetentionMinSeconds: DocumentedLimit =
    DocumentedLimit("sqs.retention.min", 60, "seconds", SqsSetAttributesApi, true)
  val SqsRetentionMaxSeconds: DocumentedLimit =
    DocumentedLimit("sqs.retention.max", 1209600, "seconds", SqsSetAttributesApi, true)

  /**
   * In-flight messages of a standard queue (received, not deleted): approximately 120,000; a short
   * poll beyond it fails with OverLimit, a long poll returns no messages.
   */
  val SqsInFlightMax: DocumentedLimit =
    DocumentedLimit("sqs.standard.inFlight", 120000, "messages", SqsQueueQuotas, true)

  /**
   * Upper bound accepted for the redrive policy's `maxReceiveCount`. The SetQueueAttributes page
   * gives the default (10) but no range; 1,000 is the value known to the author and is unverified.
   */
  val SqsMaxReceiveCountMax: DocumentedLimit =
    DocumentedLimit("sqs.redrive.maxReceiveCount", 1000, "receives", SqsDlqDoc, false)

  /** Every 64 KB chunk of a request payload is billed as one request. */
  val SqsBilledChunkBytes: DocumentedLimit =
    DocumentedLimit("sqs.pricing.billedChunk", 65536, "bytes", SqsPricing, true)

  /**
   * Standard queues deliver at least once: a deleted message can be received again, and deleting
   * with a receipt handle that is not the most recent one "will succeed, but the message might not
   * be deleted". The worker is therefore idempotent and always deletes with the latest handle.
   */
  val SqsAtLeastOnceNote: String =
    s"standard queues deliver at least once; stale receipt handles delete nothing ($SqsDeleteApi)"

  /**
   * Redrive: when a message's receive count exceeds `maxReceiveCount`, SQS moves it to the
   * dead-letter queue; for standard queues the original enqueue timestamp is kept, so the DLQ
   * retention must be longer than the source queue's ([[EmbeddingQueueVerification]] checks it).
   */
  val SqsRedriveNote: String =
    s"redrive after maxReceiveCount receives; DLQ keeps the enqueue timestamp ($SqsDlqDoc)"

  // ---- DynamoDB --------------------------------------------------------------------------------

  /** Maximum item size including attribute names. */
  val DynamoItemMaxBytes: DocumentedLimit =
    DocumentedLimit("dynamodb.item.maxSize", 400L * 1024, "bytes", DynamoLimitsDoc, false)

  /** Partition key value length. */
  val DynamoPartitionKeyMaxBytes: DocumentedLimit =
    DocumentedLimit("dynamodb.partitionKey.maxLength", 2048, "bytes", DynamoLimitsDoc, false)

  /** Sort key value length. */
  val DynamoSortKeyMaxBytes: DocumentedLimit =
    DocumentedLimit("dynamodb.sortKey.maxLength", 1024, "bytes", DynamoLimitsDoc, false)

  /** Put or delete requests per BatchWriteItem (no condition expressions are allowed there). */
  val DynamoBatchWriteMax: DocumentedLimit =
    DocumentedLimit("dynamodb.batchWriteItem.maxRequests", 25, "requests", DynamoLimitsDoc, false)

  /** Actions per TransactWriteItems. */
  val DynamoTransactWriteMax: DocumentedLimit =
    DocumentedLimit(
      "dynamodb.transactWriteItems.maxActions",
      100,
      "actions",
      DynamoLimitsDoc,
      false
    )

  /** Items per BatchGetItem. */
  val DynamoBatchGetMax: DocumentedLimit =
    DocumentedLimit("dynamodb.batchGetItem.maxItems", 100, "items", DynamoLimitsDoc, false)

  /** Data returned per Query page before pagination. */
  val DynamoQueryPageMaxBytes: DocumentedLimit =
    DocumentedLimit("dynamodb.query.pageSize", 1024L * 1024, "bytes", DynamoItemSizeDoc, false)

  /** Global secondary indexes per table (default quota). */
  val DynamoGsiPerTableMax: DocumentedLimit =
    DocumentedLimit("dynamodb.table.gsiQuota", 20, "indexes", DynamoLimitsDoc, false)

  /**
   * TTL deletion is asynchronous: expired items are typically removed within a few days and stay
   * readable until then, so readers must filter on the TTL attribute themselves.
   */
  val DynamoTtlDeletionLagNote: String =
    s"TTL deletion is best-effort and delayed (days); readers filter expired items ($DynamoTtlDoc)"

  // ---- S3 --------------------------------------------------------------------------------------

  /** Object key length in UTF-8 bytes. */
  val S3KeyMaxBytes: DocumentedLimit =
    DocumentedLimit("s3.object.keyLength", 1024, "bytes", S3KeyDoc, false)

  /** User-defined metadata in a PUT request header (sum of keys and values, UTF-8). */
  val S3UserMetadataMaxBytes: DocumentedLimit =
    DocumentedLimit("s3.object.userMetadata", 2048, "bytes", S3MetadataDoc, false)

  /** S3 conditional writes (If-None-Match: *) return 412 when the key exists. */
  val S3ConditionalWriteNote: String =
    s"PutObject with If-None-Match: * fails with 412 Precondition Failed if the key exists ($S3ConditionalDoc)"

  // ---- Neptune ---------------------------------------------------------------------------------

  /** Load jobs that may be queued on a cluster with queueRequest=TRUE. */
  val NeptuneLoaderQueueMax: DocumentedLimit =
    DocumentedLimit("neptune.loader.queuedJobs", 64, "jobs", NeptuneLoaderDoc, false)

  /**
   * Default query timeout (neptune_query_timeout); queries may lower it, not exceed the cluster
   * value.
   */
  val NeptuneDefaultQueryTimeoutMs: DocumentedLimit =
    DocumentedLimit("neptune.query.defaultTimeout", 120000, "milliseconds", NeptuneParamsDoc, false)

  /**
   * Self-imposed bound on rows per generated openCypher CSV file, so a failed file is small to
   * inspect and retry. Not a service limit.
   */
  val NeptuneCsvRowsPerFileCap: DocumentedLimit =
    DocumentedLimit(
      "scholarchain.neptune.csvRowsPerFile",
      500000,
      "rows",
      "self-imposed",
      false
    )

  /**
   * openCypher bulk-load format facts the CSV writer relies on (source: the openCypher load-format
   * page): system columns `:ID`, `:LABEL`, `:START_ID`, `:END_ID`, `:TYPE`; typed property headers
   * `name:Type` with types Bool, Byte, Short, Int, Long, Float, Double, String, DateTime; RFC 4180
   * quoting. Array-typed properties are not used for relationships here (support for them on
   * relationships is unverified); list-valued relationship properties are written as JSON strings.
   */
  val NeptuneOpenCypherFormatNote: String =
    s"openCypher CSV system columns and types as used by OpenCypherCsv ($NeptuneOpenCypherCsvDoc)"

  /** Parameterized openCypher: parameters are passed as a JSON map next to the query text. */
  val NeptuneParameterizedQueryNote: String =
    s"openCypher parameters are sent as a JSON object, never spliced into the text ($NeptuneOpenCypherParamsDoc)"

  /** Every limit, for the report and for the test that checks fakes use them. */
  val all: Vector[DocumentedLimit] = Vector(
    S3VectorsPutBatchMax,
    S3VectorsGetBatchMax,
    S3VectorsTopKMax,
    S3VectorsDimensionMin,
    S3VectorsDimensionMax,
    S3VectorsTotalMetadataBytes,
    S3VectorsFilterableMetadataBytes,
    S3VectorsMetadataKeysMax,
    S3VectorsNonFilterableKeysMax,
    S3VectorsKeyMaxLength,
    S3VectorsNameMinLength,
    S3VectorsNameMaxLength,
    S3VectorsPutPayloadBudgetBytes,
    S3VectorsDeleteBatchMax,
    S3VectorsNonFilterableKeyNameMax,
    S3VectorsRequestPayloadBytes,
    S3VectorsWriteRequestsPerSecond,
    S3VectorsWriteVectorsPerSecond,
    SqsMessageMaxBytes,
    SqsBatchMaxEntries,
    SqsBatchPayloadMaxBytes,
    SqsBatchEntryIdMaxLength,
    SqsReceiveMaxMessages,
    SqsWaitTimeMaxSeconds,
    SqsVisibilityTimeoutMaxSeconds,
    SqsRetentionMinSeconds,
    SqsRetentionMaxSeconds,
    SqsInFlightMax,
    SqsMaxReceiveCountMax,
    SqsBilledChunkBytes,
    DynamoItemMaxBytes,
    DynamoPartitionKeyMaxBytes,
    DynamoSortKeyMaxBytes,
    DynamoBatchWriteMax,
    DynamoTransactWriteMax,
    DynamoBatchGetMax,
    DynamoQueryPageMaxBytes,
    DynamoGsiPerTableMax,
    S3KeyMaxBytes,
    S3UserMetadataMaxBytes,
    NeptuneLoaderQueueMax,
    NeptuneDefaultQueryTimeoutMs,
    NeptuneCsvRowsPerFileCap
  )
}
