package scholarchain.storage.limits

/**
 * Documented AWS service limits that the storage adapters, batchers, and in-memory fakes enforce.
 *
 * Verification status: every value below is recorded from the cited AWS documentation page as known
 * to the author on 2026-10-28, but the pages could NOT be fetched in the Phase 7 session (no
 * documentation tool was available to the storage agent). Each value is therefore marked
 * `verified = false` and must be re-read from the cited URL before the cloud phases (12-14). The
 * adapters use these as hard upper bounds; configured batch sizes may be smaller, never larger.
 *
 * Where a documented value is uncertain, the constant is the more conservative of the candidate
 * values, so an unverified limit can only make a batch smaller than necessary, never too large.
 *
 * SDK cross-check (Phase 7 rerun, AWS SDK for Java 2.57.6): the generated model classes of `s3`,
 * `dynamodb`, `s3vectors` and `neptunedata` carry no length, range or count constraint traits
 * (inspected with `javap -v`: only location and payload traits), and the four service jars ship no
 * service model JSON (`s3` has two endpoint-rule files only). None of the numeric limits below can
 * therefore be confirmed from the SDK; they stay `verified = false`. What the SDK does confirm, and
 * the adapter tests assert against the SDK enums: the S3 Vectors distance metric wire values
 * (`cosine`, `euclidean`) and data type (`float32`), the Neptune loader parallelism values (`LOW`,
 * `MEDIUM`, `HIGH`, `OVERSUBSCRIBE`) and format (`opencypher`), and that `ExecuteOpenCypherQuery`
 * has no per-query timeout field (so the server-side bound is the `neptune_query_timeout` cluster
 * parameter, and the adapter enforces the request budget client-side).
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
  private val S3VectorsGetApi =
    "https://docs.aws.amazon.com/AmazonS3/latest/API/API_S3VectorBuckets_GetVectors.html"
  private val S3VectorsQueryApi =
    "https://docs.aws.amazon.com/AmazonS3/latest/API/API_S3VectorBuckets_QueryVectors.html"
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

  /** Vectors per PutVectors request. */
  val S3VectorsPutBatchMax: DocumentedLimit =
    DocumentedLimit("s3vectors.putVectors.maxVectors", 500, "vectors", S3VectorsPutApi, false)

  /** Keys per GetVectors request (also used for DeleteVectors by the integration cleanup). */
  val S3VectorsGetBatchMax: DocumentedLimit =
    DocumentedLimit("s3vectors.getVectors.maxKeys", 100, "keys", S3VectorsGetApi, false)

  /** topK per QueryVectors request (100 at general availability; 30 during preview). */
  val S3VectorsTopKMax: DocumentedLimit =
    DocumentedLimit("s3vectors.queryVectors.maxTopK", 100, "results", S3VectorsQueryApi, false)

  /** Vector dimension range (float32 vectors). */
  val S3VectorsDimensionMin: DocumentedLimit =
    DocumentedLimit("s3vectors.index.minDimension", 1, "dimensions", S3VectorsLimitsDoc, false)
  val S3VectorsDimensionMax: DocumentedLimit =
    DocumentedLimit("s3vectors.index.maxDimension", 4096, "dimensions", S3VectorsLimitsDoc, false)

  /** Total metadata (filterable plus non-filterable) per vector. */
  val S3VectorsTotalMetadataBytes: DocumentedLimit =
    DocumentedLimit("s3vectors.vector.totalMetadata", 40960, "bytes", S3VectorsMetadataDoc, false)

  /** Filterable metadata per vector. */
  val S3VectorsFilterableMetadataBytes: DocumentedLimit =
    DocumentedLimit(
      "s3vectors.vector.filterableMetadata",
      2048,
      "bytes",
      S3VectorsMetadataDoc,
      false
    )

  /** Metadata keys per vector. */
  val S3VectorsMetadataKeysMax: DocumentedLimit =
    DocumentedLimit("s3vectors.vector.metadataKeys", 50, "keys", S3VectorsMetadataDoc, false)

  /** Non-filterable metadata keys declared per index at creation. */
  val S3VectorsNonFilterableKeysMax: DocumentedLimit =
    DocumentedLimit("s3vectors.index.nonFilterableKeys", 10, "keys", S3VectorsMetadataDoc, false)

  /** Vector key length. */
  val S3VectorsKeyMaxLength: DocumentedLimit =
    DocumentedLimit("s3vectors.vector.keyLength", 1024, "characters", S3VectorsLimitsDoc, false)

  /** Vector bucket and index names: 3 to 63 characters, lowercase letters, digits, '-' and '.'. */
  val S3VectorsNameMinLength: DocumentedLimit =
    DocumentedLimit("s3vectors.name.minLength", 3, "characters", S3VectorsNaming, false)
  val S3VectorsNameMaxLength: DocumentedLimit =
    DocumentedLimit("s3vectors.name.maxLength", 63, "characters", S3VectorsNaming, false)

  /**
   * Request payload budget the writer keeps per PutVectors call. No documented byte limit was
   * available to the author; 4 MiB is a conservative self-imposed bound, not a service limit.
   */
  val S3VectorsPutPayloadBudgetBytes: DocumentedLimit =
    DocumentedLimit(
      "scholarchain.s3vectors.putPayloadBudget",
      4L * 1024 * 1024,
      "bytes",
      "self-imposed (no documented limit verified)",
      false
    )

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
