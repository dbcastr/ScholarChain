package scholarchain.storage

import scholarchain.core.config.ScholarChainConfig
import scholarchain.storage.common.{Clock, RejectSink, Retrier, RetryPolicy, Sleeper, StorageError}
import scholarchain.storage.dynamodb.{
  ArtifactRegistryRepository,
  DynamoStore,
  EntityLinkCacheRepository,
  EvidenceBundleRepository,
  QuerySessionRepository,
  RunLedgerRepository
}
import scholarchain.storage.loaders.{MetricsLoadReport, MetricsLoader, MetricsReader, VectorLoader}
import scholarchain.storage.neptune.{
  CoauthorSource,
  CypherExecutor,
  GraphQueryBounds,
  GraphReader,
  NeptuneBulkLoader,
  NeptuneLoader,
  NeptunePlanInput
}
import scholarchain.storage.rows.{RowSource, SparkLoadExport, VerifiedLoadExport}
import scholarchain.storage.s3.{ObjectStore, S3Layout, S3Location, SemanticTextStore}
import scholarchain.storage.vectors.{
  VectorIndexCatalog,
  VectorIndexSpec,
  VectorReader,
  VectorStore,
  VectorWriter
}

/** The three data ports. Fakes in tests and local runs, SDK adapters in deployed environments. */
final case class StoragePorts(objects: ObjectStore, dynamo: DynamoStore, vectors: VectorStore)

/**
 * Storage composition from `core` configuration. Every bound and name comes from
 * [[ScholarChainConfig]]:
 *   - retry: `storageRuntime.retry`; load bound: `storageRuntime.load.maxRecords`; CSV rows per
 *     file: `storageRuntime.neptune.csvRowsPerFile`; ranking depth and top-k bound:
 *     `storageRuntime.metrics.rankingDepth`;
 *   - QuerySession TTL: `dynamodb.querySessionTtlSeconds` (table names are applied by the DynamoDB
 *     adapter, see `DynamoTableNames.from`);
 *   - S3 zones: `storage.*Bucket`;
 *   - vector catalog, bucket, batch size and topK bound: `s3Vectors.*`;
 *   - graph query bounds: `retrieval.graphLimit`, `retrieval.maxPathDepth`,
 *     `neptune.queryTimeoutMs`; bulk loader: `neptune.bulkLoadRoleArn`, `neptune.loadParallelism`,
 *     `application.region`.
 * The object store is wrapped in the configured retry policy; DynamoDB and vector calls are retried
 * by their repositories and writers with the same policy.
 */
final class StorageComponents private (
    val config: ScholarChainConfig,
    ports: StoragePorts,
    val retrier: Retrier,
    clock: Clock,
    val vectorCatalog: VectorIndexCatalog
) {
  val layout: S3Layout = new S3Layout(config.storage)
  val objects: ObjectStore = ObjectStore.retrying(ports.objects, retrier)
  val runLedger: RunLedgerRepository = new RunLedgerRepository(ports.dynamo, retrier)
  val entityLinks: EntityLinkCacheRepository = new EntityLinkCacheRepository(ports.dynamo, retrier)
  val querySessions: QuerySessionRepository =
    QuerySessionRepository.fromConfig(ports.dynamo, retrier, clock, config.dynamodb)
  val evidenceBundles: EvidenceBundleRepository =
    new EvidenceBundleRepository(ports.dynamo, retrier)
  val artifacts: ArtifactRegistryRepository = new ArtifactRegistryRepository(ports.dynamo, retrier)
  val metricsLoader: MetricsLoader = new MetricsLoader(ports.dynamo, retrier)
  val metricsReader: MetricsReader =
    new MetricsReader(ports.dynamo, retrier, config.storageRuntime.metricsRankingDepth)
  val vectorReader: VectorReader = VectorReader.fromConfig(ports.vectors, config.s3Vectors)
  val graphBounds: GraphQueryBounds = GraphQueryBounds.from(config.retrieval, config.neptune)

  def vectorWriter(spec: VectorIndexSpec, rejects: RejectSink): VectorWriter =
    VectorWriter.fromConfig(ports.vectors, config.s3Vectors, spec, retrier, rejects)

  def vectorLoader(rejects: RejectSink): VectorLoader =
    new VectorLoader(
      new SemanticTextStore(objects, layout),
      vectorCatalog,
      spec => vectorWriter(spec, rejects),
      rejects
    )

  /** Runtime graph reads through a reader-endpoint executor (read-only by type). */
  def graphReader(executor: CypherExecutor): GraphReader = new GraphReader(executor, graphBounds)

  def neptuneLoader(bulkLoader: NeptuneBulkLoader, clusterKey: String): NeptuneLoader =
    new NeptuneLoader(
      objects,
      layout,
      runLedger,
      artifacts,
      bulkLoader,
      clusterKey,
      config.neptune,
      config.application.region
    )

  /** The Spark run directory of a graph run in the graph bucket. */
  def sparkRunDirectory(stage: String, graphRunId: String): Either[String, S3Location] =
    layout.runPrefix(scholarchain.storage.s3.S3Zone.Graph, stage, graphRunId)

  /**
   * Opens and verifies the Spark load export of a graph run for the given datasets, bounded by
   * `storageRuntime.load.maxRecords`.
   */
  def openLoadExport(
      runDirectory: S3Location,
      graphRunId: String,
      datasets: Set[String]
  ): Either[Vector[scholarchain.storage.rows.ExportProblem], VerifiedLoadExport] =
    SparkLoadExport.open(
      scholarchain.storage.rows.ExportSource.objectStore(objects, runDirectory),
      graphRunId,
      datasets,
      config.storageRuntime.loadMaxRecords.toLong,
      SparkLoadExport.MaxCompressedBytesCap
    )

  /** The Neptune plan input of a verified export, with the configured bounds. */
  def neptunePlanInput(
      loadExport: VerifiedLoadExport,
      runDirectory: S3Location,
      coauthorSource: CoauthorSource
  ): Either[String, NeptunePlanInput] =
    StorageComponents.neptunePlanInput(
      loadExport,
      runDirectory,
      coauthorSource,
      config.storageRuntime.loadMaxRecords,
      config.storageRuntime.neptuneCsvRowsPerFile
    )

  def loadMetrics(
      loadExport: VerifiedLoadExport
  ): Either[StorageError, MetricsLoadReport] =
    loadExport
      .rowSource("researcher-metrics")
      .left
      .map(StorageError.Invalid(_))
      .flatMap(rows => metricsLoader.load(loadExport.manifest.runId, rows, config.storageRuntime))
}

object StorageComponents {

  def from(
      config: ScholarChainConfig,
      ports: StoragePorts,
      clock: Clock,
      sleeper: Sleeper,
      jitter: () => Double
  ): Either[String, StorageComponents] =
    for {
      policy <- RetryPolicy.fromConfig(config.storageRuntime.retry)
      catalog <- VectorIndexCatalog.from(config.s3Vectors)
    } yield new StorageComponents(
      config,
      ports,
      new Retrier(policy, clock, sleeper, jitter),
      clock,
      catalog
    )

  /** Production clock, sleeper and jitter. */
  def system(config: ScholarChainConfig, ports: StoragePorts): Either[String, StorageComponents] =
    from(
      config,
      ports,
      Clock.system,
      Sleeper.blocking,
      () => java.util.concurrent.ThreadLocalRandom.current().nextDouble()
    )

  def neptunePlanInput(
      loadExport: VerifiedLoadExport,
      runDirectory: S3Location,
      coauthorSource: CoauthorSource,
      maxRecords: Int,
      rowsPerFile: Int
  ): Either[String, NeptunePlanInput] = {
    def src(name: String): Either[String, RowSource] = loadExport.rowSource(name)
    for {
      nodes <- src("graph-nodes")
      edges <- src("graph-edges")
      coauthors <- src("coauthor-edges")
      supporting <- src("supporting-work-ids")
    } yield NeptunePlanInput(
      loadExport.manifest.runId,
      runDirectory,
      nodes,
      edges,
      coauthors,
      supporting,
      coauthorSource,
      maxRecords,
      rowsPerFile
    )
  }
}
