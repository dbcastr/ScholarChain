package scholarchain.rag.ingest

import scholarchain.core.config.ScholarChainConfig
import scholarchain.core.ids.IdOrdering
import scholarchain.rag.embedding.{
  DirectEmbeddingBounds,
  DirectEmbeddingReport,
  DirectStorage,
  EmbeddingClient,
  EmbeddingClients,
  EmbeddingPipeline,
  EmbeddingTransports
}
import scholarchain.rag.render.{AssembledInputs, GraphRecords, GraphRenderInputs}
import scholarchain.rag.units.{PreparedUnit, RagRun, SemanticUnits, UnitReject}
import scholarchain.storage.{StorageComponents, StoragePorts}
import scholarchain.storage.aws.AwsStorage
import scholarchain.storage.common.{Clock, CollectingRejectSink, RejectedRecord, Sleeper}
import scholarchain.storage.dynamodb.InMemoryDynamoStore
import scholarchain.storage.loaders.RejectReport
import scholarchain.storage.s3.SemanticTextStore
import scholarchain.storage.vectors.{
  IndexOutcome, IndexProvisioning, VectorIndexCatalog, VectorIndexes
}

import scala.util.control.NonFatal
import scholarchain.storage.rows.{
  ExportProblem, ExportSource, RowError, RowSource, SemanticSummary, SourceRow, SparkExportRows,
  SparkLoadExport, VerifiedLoadExport
}
import scholarchain.storage.s3.S3Location
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider

/**
 * Bedrock embedding cost model.
 *
 * Price: Amazon Titan Text Embeddings V2, on-demand, US East (N. Virginia), USD 0.00002 per 1,000
 * input tokens (batch: 0.00001). Read 2026-11-02 from the pricing data behind
 * https://aws.amazon.com/bedrock/pricing/ (the page renders prices client-side from
 * https://b0.p.awsstatic.com/pricing/2.0/meteredUnitMaps/bedrock/USD/current/bedrock.json,
 * published 2026-11-02T16:50:15Z; rate code EDNQYEHQ3XQ8N7EY.JRTCKXETXF.6YS6EN2CT7). The unit "per
 * 1,000 input tokens" is the page's column header; the same file gives Titan Text Express input
 * 0.0002, consistent with that unit. The price is a run parameter, never a constant in code paths
 * that decide anything.
 *
 * Token estimate before a run: ceil(characters / 3) per text, deliberately above AWS's stated
 * average of 4.7 characters per token for English, so the pre-run estimate over-states the cost.
 * After a run, the embedder's summed `inputTextTokenCount` gives the actual token count.
 *
 * cost_usd = input_tokens / 1000 * price_per_1k_tokens
 */
object EmbeddingCost {
  val TitanV2OnDemandUsEast1PricePer1kTokens: BigDecimal = BigDecimal("0.00002")

  /**
   * Voyage voyage-4-lite: USD 0.02 per million tokens (Voyage documentation as recorded in Phase 15
   * decision-14, read 2026-11-24; the first 200M tokens of an account are free, which this
   * reporting price ignores, so it over-states the spend).
   */
  val VoyageLite4PricePer1kTokens: BigDecimal = BigDecimal("0.00002")

  /** The reporting list price of a family. */
  def listPricePer1kTokens(family: scholarchain.rag.embedding.EmbeddingFamily): BigDecimal =
    family match {
      case scholarchain.rag.embedding.EmbeddingFamily.TitanTextV2 =>
        TitanV2OnDemandUsEast1PricePer1kTokens
      case scholarchain.rag.embedding.EmbeddingFamily.VoyageText4Lite =>
        VoyageLite4PricePer1kTokens
    }

  def estimateTokens(text: String): Long = (text.length.toLong + 2) / 3
  def estimateTokens(texts: Vector[String]): Long = texts.map(estimateTokens).sum
  def usd(tokens: Long, pricePer1k: BigDecimal): BigDecimal = BigDecimal(tokens) / 1000 * pricePer1k
}

/**
 * Caps of one bounded cloud ingestion: at most `maxVectors` (1..[[IngestionCaps.MaxVectorsCap]])
 * units, `maxDurationMs` (1..3,600,000) of model calls, and a pre-run cost estimate of at most
 * `maxCostUsd` (0..5 USD) at `pricePer1kTokensUsd`. The configuration bounds
 * (`embeddingQueue.maxEnqueuePerRun`, `embeddingWorker.*`, `storageRuntime.*`) still apply; the
 * tighter value wins.
 */
final case class IngestionCaps private (
    maxVectors: Int,
    maxDurationMs: Long,
    maxCostUsd: BigDecimal,
    pricePer1kTokensUsd: BigDecimal
)

object IngestionCaps {

  /**
   * Hard ceiling of one bounded session: 12,000 vectors, the same ceiling as
   * `EmbeddingSelection.MaxTargetCap` (see there for the justification; Phase 15 decision-14 asks
   * for at least 10,000 real vectors, with a target of 10,250 and a hard bound of 10,500).
   */
  val MaxVectorsCap = 12000
  val MaxDurationCapMs = 3600000L
  val MaxCostCapUsd: BigDecimal = BigDecimal(5)

  def of(
      maxVectors: Int,
      maxDurationMs: Long,
      maxCostUsd: BigDecimal,
      pricePer1kTokensUsd: BigDecimal
  ): Either[String, IngestionCaps] =
    if (maxVectors < 1 || maxVectors > MaxVectorsCap)
      Left(s"maxVectors must be within 1..$MaxVectorsCap")
    else if (maxDurationMs < 1 || maxDurationMs > MaxDurationCapMs)
      Left(s"maxDurationMs must be within 1..$MaxDurationCapMs")
    else if (maxCostUsd < 0 || maxCostUsd > MaxCostCapUsd)
      Left(s"maxCostUsd must be within 0..$MaxCostCapUsd")
    else if (pricePer1kTokensUsd <= 0) Left("pricePer1kTokensUsd must be > 0")
    else Right(IngestionCaps(maxVectors, maxDurationMs, maxCostUsd, pricePer1kTokensUsd))
}

/** What a bounded run will embed and what it is estimated to cost (worst case: every unit new). */
final case class IngestionPlan(
    units: Vector[PreparedUnit],
    perDocumentType: Map[String, Int],
    estimatedTokens: Long,
    estimatedUsd: BigDecimal,
    droppedByCap: Int
)

/** One timed semantic query after the load: query embedding time, search (+ S3 text) time. */
final case class QueryLatency(
    query: String,
    indexName: String,
    embedMs: Long,
    searchMs: Long,
    hits: Int,
    unresolved: Int
)

/**
 * One bounded session: the plan, the pipeline report, actual tokens and cost, render rejects,
 * assembly problems, query latency samples, and every storage reject record of the session.
 * `rejectsPersisted` says whether those records were also written to the reports zone (the
 * deployment path) or only returned (the run-scoped integration path, which writes nothing outside
 * its scope).
 */
final case class IngestionResult(
    plan: IngestionPlan,
    report: DirectEmbeddingReport,
    inputTokens: Long,
    actualUsd: BigDecimal,
    rejectedInputs: Vector[UnitReject],
    assemblyProblems: Vector[(String, String)],
    queryLatencies: Vector[QueryLatency],
    rejectRecords: Vector[RejectedRecord],
    rejectsPersisted: Boolean
)

/**
 * One run-scoped integration ingestion: its scope, what it recorded as written (text objects and
 * `it-*` vectors, recorded before each write), the session outcome (Left when it failed after the
 * scope was set up), and the cleanup of exactly the recorded objects and vectors, which always
 * runs.
 */
final case class ScopedIngestionResult(
    scope: IntegrationScope,
    objectsRecorded: Int,
    vectorsRecorded: Int,
    outcome: Either[String, IngestionResult],
    cleanup: CleanupReport
)

/**
 * The bounded render -> embed -> S3 Vectors ingestion. Nothing here runs in `sbt check`:
 *
 *   - [[BoundedIngestion.run]] runs one session against a given storage (the deployment's storage
 *     for the approved pipeline of the cloud phases, in-memory fakes in tests);
 *   - [[BoundedIngestion.runAws]] is the opt-in integration ingestion, called only by rag's
 *     `AwsIngestionSuite` through `sbt ragIntegration`. It is run-scoped ([[runScoped]]): texts
 *     under `semantic-context/it-<scope>/`, vectors only in the Terraform-provisioned `it-*`
 *     indexes, index-to-model bindings and refresh ledger records in a run-local registry (it
 *     writes no DynamoDB item at all, so never a `vector-index-binding/<production index>` record),
 *     every write recorded before it happens, and a cleanup of exactly those writes.
 */
object BoundedIngestion {

  /**
   * Chooses at most `caps.maxVectors` units round-robin over document types (each type in chunk ID
   * order), so a capped run still fills every index; refuses when the cost estimate exceeds the
   * cap.
   */
  def plan(units: Vector[PreparedUnit], caps: IngestionCaps): Either[String, IngestionPlan] = {
    val byType = units.groupBy(_.unit.documentType).toVector.sortBy(_._1)(IdOrdering)
      .map { case (t, us) => t -> SemanticUnits.ordered(us) }
    val longest = if (byType.isEmpty) 0 else byType.map(_._2.size).max
    val roundRobin = (0 until longest).toVector.flatMap(i => byType.flatMap(_._2.lift(i)))
    val chosen = roundRobin.take(caps.maxVectors)
    val tokens = EmbeddingCost.estimateTokens(chosen.map(_.unit.text))
    val usd = EmbeddingCost.usd(tokens, caps.pricePer1kTokensUsd)
    if (usd > caps.maxCostUsd)
      Left(
        s"estimated embedding cost USD $usd for $tokens tokens exceeds the cap USD ${caps.maxCostUsd}"
      )
    else
      Right(
        IngestionPlan(
          chosen,
          chosen.groupBy(_.unit.documentType).map { case (t, us) => t -> us.size },
          tokens,
          usd,
          units.size - chosen.size
        )
      )
  }

  /** Session bounds: the configured bounds, tightened by the caps. */
  def bounds(config: ScholarChainConfig, caps: IngestionCaps): DirectEmbeddingBounds = {
    val c = DirectEmbeddingBounds.fromConfig(config)
    c.copy(
      maxUnits = math.min(c.maxUnits, caps.maxVectors),
      maxEmbedCalls =
        math.min(c.maxEmbedCalls, caps.maxVectors * config.storageRuntime.retry.maxAttempts),
      maxDurationMs = math.min(c.maxDurationMs, caps.maxDurationMs)
    )
  }

  /**
   * Decodes the graph records rag renders from out of a verified Spark load export. Every row of
   * every dataset is decoded and checked (one refused row refuses the whole export, at most 100
   * reasons reported), but only the rows rag uses are kept: of `semantic-summaries`, only the
   * collaboration-path summaries (rag renders its own profiles, community, work and topic texts),
   * which Spark writes at most a few hundred of, while the dataset holds about one summary per
   * researcher window and per work. Rows stream through the decoder, so the rows not kept are never
   * held together.
   */
  def records(loadExport: VerifiedLoadExport): Either[Vector[String], GraphRecords] = {
    def rows[A](dataset: String, keep: A => Boolean = (_: A) => true)(
        decode: SourceRow => Either[RowError, A]
    ): Either[Vector[String], Vector[A]] =
      loadExport.rowSource(dataset).left.map(Vector(_)).flatMap { (src: RowSource) =>
        val kept = Vector.newBuilder[A]
        val errs = Vector.newBuilder[String]
        var errCount = 0
        src.open().map(_.flatMap(decode)).foreach {
          case Right(a) => if (keep(a)) kept += a
          case Left(e) =>
            if (errCount < 100) errs +=
              s"$dataset ${e.recordKey}: ${e.codes.mkString(",")} ${e.detail}"
            errCount += 1
        }
        if (errCount > 0) Left(errs.result()) else Right(kept.result())
      }
    for {
      nodes <- rows("graph-nodes")(SparkExportRows.graphNode)
      edges <- rows("graph-edges")(SparkExportRows.graphEdge)
      coauthors <- rows("coauthor-edges")(SparkExportRows.coauthorEdge)
      metrics <- rows("researcher-metrics")(SparkExportRows.researcherMetrics)
      paths <- rows[SemanticSummary]("semantic-summaries", _.documentType == PathDocumentType)(
        SparkExportRows.semanticSummary
      )
    } yield GraphRecords(nodes, edges, coauthors, metrics, paths)
  }

  /** The only Spark summary type rag reads ([[records]]). */
  val PathDocumentType = "collaboration-path"

  /**
   * Hard cap of an explicit record bound for the embedding path's export open (`embed-enqueue
   * --max-export-records`); see [[openExport]].
   */
  val MaxExportRecordsCap = 5000000

  /**
   * Opens and verifies the [[ExportDatasets]] of the Spark load export under `runDirectory` with
   * the declared record total, summed over the five datasets, bounded by `maxRecords` (refused
   * whole above it, before any data file is read; storage's [[SparkLoadExport.open]]), and the byte
   * bound storage applies to every export open. `storageRuntime.load.maxRecords` is the default
   * bound (storage's `openLoadExport`); the embedding path may set its own, because it opens five
   * datasets at once where each loader opens one to four, so a bound sized for the loaders can
   * refuse it at a scale the loaders accept.
   */
  def openExport(
      storage: StorageComponents,
      runDirectory: S3Location,
      graphRunId: String,
      maxRecords: Int
  ): Either[Vector[ExportProblem], VerifiedLoadExport] =
    if (maxRecords < 1 || maxRecords > MaxExportRecordsCap)
      Left(Vector(ExportProblem(
        ExportProblem.OverLimit,
        s"export record bound $maxRecords outside 1..$MaxExportRecordsCap"
      )))
    else
      SparkLoadExport.open(
        ExportSource.objectStore(storage.objects, runDirectory),
        graphRunId,
        ExportDatasets,
        maxRecords.toLong,
        SparkLoadExport.MaxCompressedBytesCap
      )

  /** The Spark pipeline stage whose run directory holds the load export (spark-engineer's name). */
  val SparkStage = "spark-graph-analytics"

  val ExportDatasets: Set[String] =
    Set("graph-nodes", "graph-edges", "coauthor-edges", "researcher-metrics", "semantic-summaries")

  /** Assembles, renders and prepares every unit of the graph records under `run`. */
  def prepare(
      run: RagRun,
      r: GraphRecords
  ): (Vector[PreparedUnit], Vector[UnitReject], AssembledInputs) = {
    val assembled = GraphRenderInputs.assemble(r)
    val all = assembled.inputs.map(SemanticUnits.render(run, _))
    (all.collect { case Right(u) => u }, all.collect { case Left(e) => e }, assembled)
  }

  /**
   * Plans and runs one bounded direct session with the given (deployment or fake) storage and
   * embedder; storage rejects are also written to the reports zone of the run.
   */
  def run(
      storage: StorageComponents,
      embedder: EmbeddingClient,
      clock: Clock,
      ragRun: RagRun,
      records: GraphRecords,
      caps: IngestionCaps,
      querySamples: Vector[String]
  ): Either[String, IngestionResult] =
    session(
      storage,
      DirectStorage.of(storage),
      embedder,
      clock,
      ragRun,
      records,
      caps,
      querySamples,
      rejects =>
        RejectReport
          .write(storage.objects, storage.layout, ragRun.runId, "rag-embedding", rejects)
          .left
          .map(e => s"reject report: $e")
          .map(_ => true)
    )

  /**
   * One session over `direct`; `persistRejects` stores the reject records or declines to. The
   * startup model guard runs first: every index of `direct.catalog` must be unbound or bound to the
   * embedder's model version (storage's read-only `checkModel`), else nothing is embedded.
   */
  private def session(
      storage: StorageComponents,
      direct: DirectStorage,
      embedder: EmbeddingClient,
      clock: Clock,
      ragRun: RagRun,
      records: GraphRecords,
      caps: IngestionCaps,
      querySamples: Vector[String],
      persistRejects: Vector[RejectedRecord] => Either[String, Boolean]
  ): Either[String, IngestionResult] = {
    val (units, rejected, assembled) = prepare(ragRun, records)
    for {
      _ <- direct.binder.checkModel(direct.catalog, embedder.modelVersion).left.map(e =>
        s"model guard: ${e.message}"
      )
      p <- plan(units, caps)
      pipeline = new EmbeddingPipeline(storage, embedder.version, clock, direct)
      sink = new CollectingRejectSink
      before = embedder.stats.inputTokens.get()
      report <- pipeline
        .runDirect(ragRun.runId, p.units, embedder.textEmbedder, bounds(direct.config, caps), sink)
        .left
        .map(_.toString)
      persisted <- persistRejects(sink.all)
      tokens = embedder.stats.inputTokens.get() - before
      latencies <- sampleQueries(direct, embedder, clock, querySamples.take(MaxQuerySamples))
    } yield IngestionResult(
      p,
      report,
      tokens,
      EmbeddingCost.usd(tokens, caps.pricePer1kTokensUsd),
      rejected,
      assembled.problems,
      latencies,
      sink.all,
      persisted
    )
  }

  val MaxQuerySamples = 50

  /**
   * Times each sample query against every index of `storage` (topK = min(5, maxTopK)), filtered to
   * the embedder's model version.
   */
  def sampleQueries(
      storage: DirectStorage,
      embedder: EmbeddingClient,
      clock: Clock,
      samples: Vector[String]
  ): Either[String, Vector[QueryLatency]] = {
    val topK = math.min(5, storage.config.s3Vectors.maxTopK)
    samples.foldLeft[Either[String, Vector[QueryLatency]]](Right(Vector.empty)) { (acc, q) =>
      acc.flatMap { done =>
        val t0 = clock.nowMillis()
        embedder.embedQuery(q).left.map(f => s"query embedding failed: ${f.message}").flatMap {
          vec =>
            val embedMs = clock.nowMillis() - t0
            storage.catalog.indexes.foldLeft[Either[
              String,
              Vector[QueryLatency]
            ]](Right(done)) {
              (inner, spec) =>
                inner.flatMap { xs =>
                  val t1 = clock.nowMillis()
                  storage.retrieval
                    .search(
                      spec,
                      vec,
                      topK,
                      scholarchain.storage.vectors.VectorQueryFilters.none
                        .copy(modelVersion = Some(embedder.modelVersion))
                    )
                    .left
                    .map(e => s"search of ${spec.indexName} failed: $e")
                    .map(r =>
                      xs :+ QueryLatency(
                        q,
                        spec.indexName,
                        embedMs,
                        clock.nowMillis() - t1,
                        r.hits.size,
                        r.unresolved.size
                      )
                    )
                }
            }
        }
      }
    }
  }

  /**
   * The run-scoped ingestion over `ports` (AWS adapters in [[runAws]], in-memory fakes in tests):
   *
   *   1. the `it-*` catalog ([[IntegrationScope.catalog]]) must already exist in the vector bucket
   *      with exactly its specs (describe only; a missing or different index is a Left before any
   *      write);
   *   2. storage is composed over guarded ports: objects through [[ScopedObjectStore]] (writes only
   *      under the scope's text prefix), vectors through [[ScopedVectorStore]] (writes only to
   *      `it-*` indexes), and a run-local in-memory DynamoDB store for the index-to-model bindings
   *      and refresh ledger records, so the run writes no DynamoDB item at all; every object and
   *      vector is recorded in [[ScopedWrites]] before it is written, within `caps.maxVectors`;
   *   3. `input` provides the run and its graph records (reads only), then one [[run]]-style
   *      session renders, embeds and loads into the `it-*` indexes and times the sample queries
   *      against them; reject records are returned, not written to the reports zone;
   *   4. [[ScopedCleanup.run]] deletes exactly the recorded objects (through `objectDeleter`) and
   *      vectors (through the unguarded `ports.vectors`), whatever the session outcome.
   */
  def runScoped(
      config: ScholarChainConfig,
      ports: StoragePorts,
      embedder: EmbeddingClient,
      clock: Clock,
      sleeper: Sleeper,
      jitter: () => Double,
      scope: IntegrationScope,
      caps: IngestionCaps,
      querySamples: Vector[String],
      objectDeleter: ObjectDeleter
  )(input: StorageComponents => Either[String, (RagRun, GraphRecords)])
      : Either[String, ScopedIngestionResult] = {
    val vectorBucket = config.s3Vectors.vectorBucket
    val textBucket = config.storage.ragBucket
    for {
      production <- VectorIndexCatalog.from(config.s3Vectors)
      catalog <- IntegrationScope.catalog(production, config.s3Vectors)
      _ <- catalog.indexes.foldLeft[Either[String, Unit]](Right(())) { (acc, spec) =>
        acc.flatMap(_ =>
          VectorIndexes
            .ensure(ports.vectors, vectorBucket, spec, IndexProvisioning.DescribeOnly)
            .left
            .map(e => s"integration index ${spec.indexName}: $e")
            .flatMap {
              case IndexOutcome.AlreadyExists => Right(())
              case other => Left(s"integration index ${spec.indexName}: unexpected $other")
            }
        )
      }
      writes = new ScopedWrites(scope, textBucket, vectorBucket, caps.maxVectors, caps.maxVectors)
      scoped = StoragePorts(
        new ScopedObjectStore(ports.objects, writes),
        new InMemoryDynamoStore,
        new ScopedVectorStore(ports.vectors, writes)
      )
      storage <- StorageComponents.from(config, scoped, clock, sleeper, jitter)
    } yield {
      val texts = new SemanticTextStore(storage.objects, textBucket, scope.locate(textBucket))
      val direct = DirectStorage.compose(
        config,
        storage.retrier,
        clock,
        catalog,
        texts,
        scoped.vectors,
        scoped.dynamo
      )
      val outcome =
        try
          input(storage).flatMap { case (ragRun, recs) =>
            session(
              storage,
              direct,
              embedder,
              clock,
              ragRun,
              recs,
              caps,
              querySamples,
              _ => Right(false)
            )
          }
        catch {
          case NonFatal(e) =>
            Left(s"integration session failed: ${e.getClass.getSimpleName}: ${e.getMessage}")
        }
      val cleanup = ScopedCleanup.run(writes, objectDeleter, ports.vectors)
      ScopedIngestionResult(scope, writes.objects.size, writes.vectors.size, outcome, cleanup)
    }
  }

  /**
   * The opt-in AWS integration ingestion ([[runScoped]] over the AWS adapters and the configured
   * provider's embedding client, [[EmbeddingClients]]; under voyage the API key comes from `env`),
   * reading the Spark load export of `graphRunId` from the graph bucket. Clients are closed before
   * returning. `objectDeleter` deletes the run's text objects during cleanup.
   */
  def runAws(
      config: ScholarChainConfig,
      credentials: AwsCredentialsProvider,
      scope: IntegrationScope,
      graphRunId: String,
      codeVersion: String,
      attempt: Int,
      caps: IngestionCaps,
      querySamples: Vector[String],
      objectDeleter: ObjectDeleter,
      env: Map[String, String] = sys.env
  ): Either[String, ScopedIngestionResult] =
    AwsStorage.ports(config, credentials, 256L * 1024 * 1024).flatMap {
      case (ports: StoragePorts, clients) =>
        try
          EmbeddingClients.of(
            config,
            env,
            EmbeddingTransports.aws(config, credentials),
            Clock.system,
            Sleeper.blocking,
            () => java.util.concurrent.ThreadLocalRandom.current().nextDouble()
          ).flatMap {
            case (embedder, bedrockClient) =>
              try
                runScoped(
                  config,
                  ports,
                  embedder,
                  Clock.system,
                  Sleeper.blocking,
                  () => java.util.concurrent.ThreadLocalRandom.current().nextDouble(),
                  scope,
                  caps,
                  querySamples,
                  objectDeleter
                ) { storage =>
                  for {
                    runDir <- storage.sparkRunDirectory(SparkStage, graphRunId)
                    loadExport <- storage.openLoadExport(
                      runDir,
                      graphRunId,
                      ExportDatasets
                    ).left.map(_.mkString("; "))
                    recs <- records(loadExport).left.map(_.mkString("; "))
                    snapshots = (recs.nodes.flatMap(_.provenance.sources).map(s =>
                      s.source -> s.snapshot
                    )).distinct
                    ragRun <- RagRun.of(
                      codeVersion,
                      config.configHash,
                      graphRunId,
                      snapshots,
                      embedder.version.label,
                      attempt
                    )
                  } yield (ragRun, recs)
                }
              finally bedrockClient.close()
          }
        finally clients.close()
    }
}
