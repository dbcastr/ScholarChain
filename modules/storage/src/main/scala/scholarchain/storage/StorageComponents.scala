package scholarchain.storage

import scholarchain.core.config.ScholarChainConfig
import scholarchain.storage.common.{
  Clock,
  RejectSink,
  Retrier,
  RetryPolicy,
  Sleeper,
  StorageError,
  WriteConcurrency
}
import scholarchain.storage.dynamodb.{
  ArtifactRegistryRepository,
  DynamoStore,
  EmbeddingLedgerRepository,
  EntityLinkCacheRepository,
  EvidenceBundleRepository,
  QueryAuditRepository,
  QuerySessionRepository,
  ResearcherNameIndex,
  RunLedgerRepository
}
import scholarchain.storage.embedding.{
  EmbeddingEnqueuer,
  EmbeddingIndexState,
  EmbeddingQueueBounds,
  EmbeddingQueueVerification,
  EmbeddingWorker,
  EmbeddingWorkerBounds,
  SemanticRetrieval,
  VectorIndexBinder
}
import scholarchain.storage.loaders.{
  InstitutionNameSource,
  MetricsLoadPlan,
  MetricsLoadReport,
  MetricsLoader,
  MetricsReader,
  NameIndexBounds,
  NameIndexInput,
  NameIndexLoadReport,
  ResearcherNameIndexLoader,
  VectorLoader
}
import scholarchain.storage.queue.MessageQueue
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
 *   - DynamoDB load write concurrency: min(8, `storageRuntime.http.maxConnections`)
 *     ([[scholarchain.storage.common.WriteConcurrency]]);
 *   - retry: `storageRuntime.retry`; load bound: `storageRuntime.load.maxRecords`; CSV rows per
 *     file: `storageRuntime.neptune.csvRowsPerFile`; ranking depth and top-k bound:
 *     `storageRuntime.metrics.rankingDepth`;
 *   - QuerySession TTL: `dynamodb.querySessionTtlSeconds` (table names are applied by the DynamoDB
 *     adapter, see `DynamoTableNames.from`);
 *   - S3 zones: `storage.*Bucket`;
 *   - vector catalog, bucket, batch size and topK bound: `s3Vectors.*`;
 *   - graph query bounds: `retrieval.graphLimit`, `retrieval.maxPathDepth`,
 *     `neptune.queryTimeoutMs`; bulk loader: `neptune.bulkLoadRoleArn`, `neptune.loadParallelism`,
 *     `application.region`;
 *   - embedding queue names and bounds: `embeddingQueue.*` (checked with `storageRuntime.http`);
 *     embedding worker bounds: `embeddingWorker.*`.
 * The object store is wrapped in the configured retry policy; DynamoDB and vector calls are retried
 * by their repositories and writers with the same policy.
 */
final class StorageComponents private (
    val config: ScholarChainConfig,
    ports: StoragePorts,
    val retrier: Retrier,
    clock: Clock,
    val vectorCatalog: VectorIndexCatalog,
    val embeddingQueueBounds: EmbeddingQueueBounds,
    val embeddingWorkerBounds: EmbeddingWorkerBounds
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

  /** Immutable, never-expiring query audit records (EvidenceBundle table, EB4). */
  val queryAudits: QueryAuditRepository = new QueryAuditRepository(ports.dynamo, retrier)

  /**
   * The read-only researcher name index of one ER run under the configured ER policy
   * (`entityResolution.policyVersion`); EntityLinkCache EL4/EL5.
   */
  def researcherNameIndex(erRunId: String): Either[StorageError, ResearcherNameIndex] =
    ResearcherNameIndex.fromConfig(ports.dynamo, retrier, config.entityResolution, erRunId)

  /**
   * Store calls in flight per DynamoDB load (metrics-load, name-index-load):
   * min(WriteConcurrency.Default, `storageRuntime.http.maxConnections`).
   */
  val loadWriteConcurrency: WriteConcurrency =
    WriteConcurrency.fromHttp(config.storageRuntime.http)

  val researcherNameIndexLoader: ResearcherNameIndexLoader =
    new ResearcherNameIndexLoader(ports.dynamo, retrier, loadWriteConcurrency)

  /**
   * Loads the name index of one ER run under the configured ER policy, each input bounded by
   * `storageRuntime.load.maxRecords` and every stored list by `maxIdsPerList`.
   */
  def loadResearcherNameIndex(
      erRunId: String,
      researchers: RowSource,
      assignments: RowSource,
      researchersUri: String,
      institutionNames: Option[InstitutionNameSource],
      maxIdsPerList: Int
  ): Either[StorageError, NameIndexLoadReport] =
    NameIndexBounds
      .of(maxIdsPerList, config.storageRuntime.loadMaxRecords)
      .left
      .map(StorageError.Invalid(_))
      .flatMap(b =>
        researcherNameIndexLoader.load(
          NameIndexInput(
            config.entityResolution.policyVersion,
            erRunId,
            researchers,
            assignments,
            researchersUri,
            institutionNames
          ),
          b
        )
      )
  val metricsLoader: MetricsLoader =
    new MetricsLoader(ports.dynamo, retrier, loadWriteConcurrency)
  val metricsReader: MetricsReader =
    new MetricsReader(ports.dynamo, retrier, config.storageRuntime.metricsRankingDepth)
  val vectorReader: VectorReader = VectorReader.fromConfig(ports.vectors, config.s3Vectors)
  val graphBounds: GraphQueryBounds = GraphQueryBounds.from(config.retrieval, config.neptune)

  def vectorWriter(spec: VectorIndexSpec, rejects: RejectSink): VectorWriter =
    VectorWriter.fromConfig(ports.vectors, config.s3Vectors, spec, retrier, rejects)

  /**
   * Authoritative semantic text in the configured semantic-context bucket (`storage.ragBucket`).
   */
  val semanticTexts: SemanticTextStore = new SemanticTextStore(objects, layout)

  /** The skip-unchanged check rag calls before embedding (`s3Vectors.vectorBucket`). */
  val embeddingIndexState: EmbeddingIndexState =
    new EmbeddingIndexState(ports.vectors, config.s3Vectors.vectorBucket, retrier)

  /** Index-to-model bindings in the ArtifactRegistry. */
  val indexBinder: VectorIndexBinder =
    new VectorIndexBinder(artifacts, config.s3Vectors.vectorBucket)

  val embeddingLedger: EmbeddingLedgerRepository =
    new EmbeddingLedgerRepository(ports.dynamo, retrier, clock)

  /** Runtime read path from a vector query result to its S3 text. */
  val semanticRetrieval: SemanticRetrieval = new SemanticRetrieval(vectorReader, semanticTexts)

  /**
   * The direct path: `load` for embedded units (skip-unchanged state Absent), `refresh` for units
   * whose key already holds the text under the model (state Unchanged; run-scoped metadata is
   * brought to the run without embedding).
   */
  def vectorLoader(rejects: RejectSink): VectorLoader =
    new VectorLoader(
      semanticTexts,
      vectorCatalog,
      spec => vectorWriter(spec, rejects),
      indexBinder,
      embeddingLedger,
      rejects
    )

  /**
   * The check that the Terraform-provisioned queues match `embeddingQueue` (redrive target,
   * `maxReceiveCount`, DLQ retention longer than the queue's). Every [[embeddingWorker]] session
   * runs it before its first receive; it is exposed for deployment smoke tests.
   */
  def verifyEmbeddingQueue(queue: MessageQueue): Either[StorageError, Unit] =
    EmbeddingQueueVerification.verify(queue, embeddingQueueBounds)

  /** The embedding enqueuer on `queue`, bounded by `embeddingQueue` ([[embeddingQueueBounds]]). */
  def embeddingEnqueuer(queue: MessageQueue, rejects: RejectSink): EmbeddingEnqueuer =
    new EmbeddingEnqueuer(
      semanticTexts,
      vectorCatalog,
      embeddingIndexState,
      indexBinder,
      embeddingLedger,
      queue,
      embeddingQueueBounds,
      spec => vectorWriter(spec, rejects),
      retrier,
      rejects
    )

  /**
   * One embedding worker session's loop on `queue`, bounded by `embeddingQueue` and
   * `embeddingWorker` ([[embeddingQueueBounds]], [[embeddingWorkerBounds]]); rag passes its
   * embedder to `run`, which first verifies the queues ([[verifyEmbeddingQueue]]) and returns a
   * CONFLICT without receiving anything when they do not match the configuration.
   */
  def embeddingWorker(queue: MessageQueue, rejects: RejectSink): EmbeddingWorker =
    new EmbeddingWorker(
      queue,
      embeddingQueueBounds,
      embeddingWorkerBounds,
      semanticTexts,
      vectorCatalog,
      embeddingIndexState,
      indexBinder,
      spec => vectorWriter(spec, rejects),
      embeddingLedger,
      retrier,
      clock,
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

  /** [[prepareMetrics]], then the write of the plan, with no reject bound in between. */
  def loadMetrics(
      loadExport: VerifiedLoadExport
  ): Either[StorageError, MetricsLoadReport] =
    prepareMetrics(loadExport).flatMap(metricsLoader.write)

  /**
   * Validates the `researcher-metrics` dataset of a verified export and builds every metric item,
   * with the configured bounds and without any DynamoDB call ([[MetricsLoader.prepare]]). The
   * caller applies its reject bound to the plan before `metricsLoader.write`.
   */
  def prepareMetrics(
      loadExport: VerifiedLoadExport
  ): Either[StorageError, MetricsLoadPlan] =
    loadExport
      .rowSource("researcher-metrics")
      .left
      .map(StorageError.Invalid(_))
      .flatMap(rows =>
        metricsLoader.prepare(loadExport.manifest.runId, rows, config.storageRuntime)
      )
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
      queueBounds <- EmbeddingQueueBounds.fromConfig(config)
      workerBounds <- EmbeddingWorkerBounds.fromConfig(config.embeddingWorker)
    } yield new StorageComponents(
      config,
      ports,
      new Retrier(policy, clock, sleeper, jitter),
      clock,
      catalog,
      queueBounds,
      workerBounds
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
