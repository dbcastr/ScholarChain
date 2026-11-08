package scholarchain.spark.pipeline

import org.apache.spark.HashPartitioner
import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import org.apache.spark.storage.StorageLevel
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{RunManifest, TimeWindow}
import scholarchain.spark.analytics.Temporal
import scholarchain.spark.config.{BridgeSettings, CommunitySettings, GraphAnalyticsConfig}
import scholarchain.spark.exports.{
  CoauthorEdgeRow,
  ExportedDataset,
  Exporter,
  GraphEdgeRow,
  GraphNodeRow,
  InputRejectRow,
  IntegrityViolationRow,
  LoadExport,
  LoadExportedDataset,
  LoadManifests,
  ResearcherMetricsRow,
  SemanticSummaryRow,
  ProvRow,
  RowContracts,
  RowSchemas,
  SupportingWorkRow
}
import scholarchain.spark.graph.{
  CanonicalGraph,
  CoauthorGraph,
  GraphInvariants,
  IntegrityCode,
  IntegrityViolation,
  Producer,
  ProvenanceContext,
  RunInvariantFailure,
  WorkIdentity
}
import scholarchain.spark.input.{EntityResolutionRun, HadoopExport}
import scholarchain.spark.io.PathIo
import scholarchain.spark.metrics.WindowAnalytics
import scholarchain.spark.report.{MetricsCollector, RunReport, WindowReport}
import scholarchain.spark.runtime.Bounded
import scholarchain.spark.semantic.{Summaries, SummaryInputs}

/**
 * Command-line and environment inputs of one run.
 *
 * `checkpointRoot` is where the iterative algorithms truncate their lineage. It defaults to
 * `<outputRoot>/_checkpoints`, which is deliberately *outside* the published run directory: that
 * directory is declared immutable and all-Parquet by the S3 load manifest, so undeclared checkpoint
 * bytes must not live inside it. On a cluster this should point at HDFS
 * (`hdfs:///scholarchain/checkpoints`), which is both faster and discarded with the cluster.
 */
final case class RunSettings(
    hadoopRunDirectory: String,
    erRunDirectory: String,
    outputRoot: String,
    codeVersion: String,
    attempt: Int,
    checkpointRoot: Option[String] = None
)

/** What one run produced. */
final case class RunSummary(
    runId: String,
    runDirectory: String,
    datasets: Vector[ExportedDataset],
    report: ujson.Value,
    loadExports: Vector[LoadExportedDataset]
)

/**
 * The Spark collaboration-analysis pipeline: jobs 1 to 11 of Phase 6, in one submittable run.
 *
 * {{{
 *  Hadoop run (graph-export-manifest-v1)        entity-resolution run (run-manifest, assignments,
 *    works, author-mentions, authorships,         researchers, decisions/accepted)
 *    publication-teams, coauthor-pair-            |
 *    candidates, oversize-teams, venues,          |
 *    institutions, topics                         |
 *            \                                   /
 *             v                                 v
 *      [1 canonical graph] --resolution--> [2 temporal coauthor graph]
 *             |                                   |
 *             | works, work years, authorships,    | window edges
 *             | oversize-team works (pairs not     |
 *             | expanded above the Hadoop limit)   |
 *             v                                   v
 *      [3..8 per window: team statistics, components, communities, k-core,
 *            bridges, bounded paths, distance estimate, unexpanded teams
 *            -> edge-measure-exclusions and the metric completeness fields]
 *             |                      \
 *             | metrics per window     \
 *             v                          v
 *      [9 temporal comparison]      [10 semantic summaries]
 *                      \                 /
 *                       v               v
 *              [11 partitioned Parquet export + JSON Lines load export
 *                  + load manifests + run report]
 * }}}
 *
 * Reproducibility: the run ID is the content address of the run manifest (code version, config
 * hash, upstream dataset snapshots, the upstream run IDs, the algorithm parameters and the
 * attempt), with no wall-clock input. The same inputs and configuration therefore produce the same
 * run directory, and the manifest alone is enough to re-execute the run.
 */
object GraphAnalyticsPipeline {
  val PipelineStage = "spark-graph-analytics"
  val DatasetManifestFile = "graph-analytics-manifest.json"
  val DatasetManifestVersion = "graph-analytics-manifest-v1"
  val RunManifestFile = "run-manifest.json"

  def run(
      spark: SparkSession,
      io: PathIo,
      cfg: GraphAnalyticsConfig,
      settings: RunSettings,
      collector: MetricsCollector
  ): Either[String, RunSummary] =
    for {
      community <- CommunitySettings.from(cfg.graph.community)
      bridge <- BridgeSettings.from(cfg.graph.bridge)
      hadoop <- HadoopExport.read(spark, io, settings.hadoopRunDirectory)
      er <- EntityResolutionRun.read(spark, io, settings.erRunDirectory)
      _ <- Either.cond(
        er.hadoopRunIds.contains(hadoop.runId),
        (),
        s"the entity-resolution run ${er.runId} was not derived from the Hadoop run " +
          s"${hadoop.runId} (its input run IDs are ${er.hadoopRunIds.mkString(",")}); " +
          "the graph must be built from one consistent pair of upstream runs"
      )
      manifest <- RunManifest.create(
        PipelineStage,
        settings.codeVersion,
        cfg.configHash,
        hadoop.snapshots,
        Vector(hadoop.runId, er.runId),
        parameters(cfg, community, bridge, er.policyVersion),
        settings.attempt
      )
      manifestJson <- CoreJson.encode(manifest).left.map(e => s"invalid run manifest: $e")
      runDirectory = io.path(settings.outputRoot, s"run=${manifest.runId}")
      _ <- io.writeOnce(io.path(runDirectory, RunManifestFile), manifestJson)
      summary <- guarded(
        execute(
          spark,
          io,
          cfg,
          settings,
          collector,
          community,
          bridge,
          hadoop,
          er,
          manifest,
          runDirectory
        )
      )
    } yield summary

  /**
   * A broken run-level invariant ([[RunInvariantFailure]]: a graph-edge ID collision, a value the
   * load export cannot encode, a count or file mismatch) fails the run with its code; any other
   * exception is a defect and propagates unchanged.
   */
  private[pipeline] def guarded(body: => RunSummary): Either[String, RunSummary] =
    try Right(body)
    catch {
      case f: RunInvariantFailure =>
        Left(s"run invariant failed, the run is incomplete and has no load-export manifest: " +
          f.getMessage)
    }

  /** The run manifest parameters: every knob that changes a number in the outputs. */
  def parameters(
      cfg: GraphAnalyticsConfig,
      community: CommunitySettings,
      bridge: BridgeSettings,
      erPolicyVersion: String
  ): Map[String, String] =
    Map(
      "graphPolicyVersion" -> cfg.graph.policyVersion,
      "metricVersion" -> cfg.spark.metricVersion,
      "summaryVersion" -> cfg.spark.summaryVersion,
      "windows" -> cfg.windows.map(w => s"${w.startYear}-${w.endYear}").mkString(","),
      "maxRepresentativeWorkIds" -> cfg.graph.maxRepresentativeWorkIds.toString,
      "componentsAlgorithm" -> scholarchain.spark.algorithms.ConnectedComponents.Algorithm,
      "componentsMaxIterations" -> cfg.spark.componentsMaxIterations.toString,
      "kCoreAlgorithm" -> scholarchain.spark.algorithms.KCore.Algorithm,
      "kCoreMaxIterations" -> cfg.spark.kCoreMaxIterations.toString,
      "pathAlgorithm" -> scholarchain.spark.algorithms.BoundedPaths.Algorithm,
      "pathMaxDepth" -> cfg.spark.paths.maxDepth.toString,
      "pathMaxSourceResearchers" -> cfg.spark.paths.maxSourceResearchers.toString,
      "pathMaxPairs" -> cfg.spark.paths.maxPairs.toString,
      "distanceSampleRoots" -> cfg.spark.distanceEstimate.sampleRoots.toString,
      "distanceMaxComponents" -> cfg.spark.distanceEstimate.maxComponents.toString,
      "distanceSeed" -> cfg.spark.distanceEstimate.seed.toString,
      "effectiveDiameterQuantile" -> cfg.spark.distanceEstimate.effectiveDiameterQuantile.toString,
      "entityResolutionPolicyVersion" -> erPolicyVersion
    ) ++ GraphAnalyticsConfig.algorithmParameters(cfg)

  private def execute(
      spark: SparkSession,
      io: PathIo,
      cfg: GraphAnalyticsConfig,
      settings: RunSettings,
      collector: MetricsCollector,
      community: CommunitySettings,
      bridge: BridgeSettings,
      hadoop: scholarchain.spark.input.HadoopInputs,
      er: scholarchain.spark.input.ErInputs,
      manifest: RunManifest,
      runDirectory: String
  ): RunSummary = {
    val sc = spark.sparkContext
    val part = new HashPartitioner(cfg.spark.graphPartitions)
    // Scratch, not output: checkpoints are written beside the run directory, never inside it.
    val checkpointDirectory = io.path(
      settings.checkpointRoot.getOrElse(io.path(settings.outputRoot, "_checkpoints")),
      s"run=${manifest.runId}"
    )
    sc.setCheckpointDir(checkpointDirectory)
    val prov = ProvenanceContext(
      hadoop.snapshots,
      manifest.runId,
      cfg.graph.policyVersion,
      cfg.spark.metricVersion,
      cfg.spark.summaryVersion,
      hadoop.runId,
      er.runId
    )

    // ---- jobs 1 and 2 ------------------------------------------------------------------------
    val tables = CanonicalGraph.build(spark, hadoop, er, cfg, prov)
    val coauthor = CoauthorGraph.build(spark, hadoop.pairCandidates, tables.resolution, cfg, prov)
    val coauthorEdges = coauthor.edges.persist(StorageLevel.MEMORY_AND_DISK)
    // The accepted work entity links of the entity-resolution run, grouped and published for the
    // stores; they are never applied as a merge here (see WorkIdentity).
    val workIdentity = WorkIdentity.build(
      spark,
      er.acceptedPairDecisions,
      tables.works.map(_.workId),
      cfg,
      prov,
      er.policyVersion
    )

    // Works whose coauthor pairs the Hadoop stage did not expand (team above its pair-expansion
    // limit), as (work ID, limit). Each window marks the measures they leave incomplete.
    val unexpandedWorks: RDD[(String, Int)] = hadoop.oversizeTeams
      .map(t => (t.workId, t.limit))
      .reduceByKey(part, (a, b) => math.min(a, b))
      .persist(StorageLevel.MEMORY_AND_DISK)
    val unexpandedOutsideWindows: RDD[IntegrityViolation] = unexpandedWorks
      .leftOuterJoin(tables.workYears, part)
      .flatMap { case (workId, (limit, year)) =>
        val reason = year match {
          case None =>
            Some("no publication year in any work or authorship record of this run")
          case Some(y) if !cfg.windows.exists(_.contains(y)) =>
            Some(s"year $y lies outside every configured window")
          case Some(_) => None
        }
        reason.map(r =>
          IntegrityViolation(
            PipelineStage,
            IntegrityCode.UnexpandedTeamOutsideWindows,
            "work",
            workId,
            s"oversize team (pairs not expanded above limit $limit) enters no window: $r",
            None,
            None
          )
        )
      }
    val (oversizeTeamRecords, potentialPairsNotExpanded) = Bounded.foldScalar(
      hadoop.oversizeTeams.map(t => (1L, t.potentialPairs)),
      (0L, 0L)
    )((a, b) => (a._1 + b._1, a._2 + b._2))
    val unexpandedWorkCount = unexpandedWorks.count()

    // ---- jobs 3 to 8, per window -------------------------------------------------------------
    val perWindow: Vector[(TimeWindow, WindowAnalytics.Outputs)] = cfg.windows.map { window =>
      window -> WindowAnalytics.run(
        spark,
        window,
        tables.workResearchers,
        tables.workYears,
        coauthorEdges,
        unexpandedWorks,
        cfg,
        community,
        bridge,
        prov
      )
    }
    val metricsByWindow = perWindow.map { case (w, o) => (w, o.metrics) }

    // ---- job 9 -------------------------------------------------------------------------------
    val temporal = Temporal.compare(spark, metricsByWindow, cfg, prov)

    // ---- job 10 ------------------------------------------------------------------------------
    val summaries = Summaries.build(
      spark,
      SummaryInputs(
        metricsByWindow,
        perWindow.map { case (w, o) => (w, o.communities) },
        perWindow.map { case (w, o) => (w, o.paths) },
        perWindow.map { case (w, o) => (w, o.exclusions) },
        coauthorEdges,
        tables.researchers.map(r => (r.researcherId, r.displayName)),
        tables.works,
        tables.workResearchers,
        hadoop.topics.map(t => (t.topicId, t.name)),
        hadoop.works.flatMap(w => w.topicIds.map(t => (t, w.workId))).distinct()
      ),
      cfg,
      prov
    )

    // ---- job 11 ------------------------------------------------------------------------------
    val supportingAttempts = coauthor.supporting
      .map { s =>
        val row = SupportingWorkRow(
          RowSchemas.SupportingWork,
          s.edgeId,
          s.researcherA,
          s.researcherB,
          s.workId,
          s.year,
          manifest.runId,
          ProvRow.of(prov.graph(Producer.CoauthorGraph, Vector(s.workId))),
          s.windowStartYear,
          s.windowEndYear
        )
        RowContracts.supportingWork(CoauthorGraph.Stage, row)
      }

    // Closure of researcher-metrics over the canonical researcher table. Each window's metrics are
    // closed over that window's graph vertices (see WindowAnalytics), but a canonical researcher
    // whose works carry no resolved authorship inside any configured window appears in no window
    // at all. Without this check the only trace would be two counts that differ; with it, every
    // such researcher has a row of its own in integrity-violations.
    val canonicalResearchers: RDD[(String, Unit)] = tables.researchers
      .map(r => (r.researcherId, ()))
      .reduceByKey(part, (_, _) => ())
      .persist(StorageLevel.MEMORY_AND_DISK)
    val researchersWithMetrics: RDD[(String, Unit)] = sc
      .union(perWindow.map { case (_, o) => o.metrics.map(r => (r.researcherId, ())) })
      .reduceByKey(part, (_, _) => ())
      .persist(StorageLevel.MEMORY_AND_DISK)
    val researchersWithoutMetrics = canonicalResearchers
      .subtractByKey(researchersWithMetrics, part)
      .persist(StorageLevel.MEMORY_AND_DISK)
    val windowList = cfg.windows.map(w => s"${w.startYear}-${w.endYear}").mkString(",")
    val closureViolations: RDD[IntegrityViolation] = researchersWithoutMetrics.map {
      case (researcherId, _) =>
        IntegrityViolation(
          PipelineStage,
          IntegrityCode.ResearcherWithoutWindowMetrics,
          "researcher",
          researcherId,
          s"no researcher-metrics row in any configured window ($windowList): no work with a " +
            "resolved authorship of this researcher falls inside one, so no collaboration " +
            "measure is defined; the Researcher node and its edges are exported unchanged",
          None,
          None
        )
    }

    val violations: RDD[IntegrityViolation] = sc.union(
      Vector(
        tables.violations,
        coauthor.violations,
        workIdentity.violations,
        summaries.violations,
        temporal.violations,
        supportingAttempts.flatMap(_.left.toOption),
        closureViolations,
        unexpandedOutsideWindows
      ) ++
        perWindow.map { case (_, o) => o.violations }
    )
    val rejects = sc.union(Vector(hadoop.rejects, er.rejects))
    val runId = manifest.runId

    // Invariant: graph-edge IDs are unique across the whole graph-edges dataset. Checked before
    // anything is exported, so a collision never reaches a published table.
    // The load-export manifest of an earlier attempt is removed first, so that no failure path
    // below leaves a manifest describing files this attempt did not write.
    LoadExport.clearManifest(spark, runDirectory)
    val graphEdges: RDD[scholarchain.core.model.GraphEdge] =
      tables.edges.union(coauthor.graphEdges).persist(StorageLevel.MEMORY_AND_DISK)
    GraphInvariants.requireUniqueEdgeIds(graphEdges, part)
    val outParts = cfg.spark.outputPartitions
    val unresolvedMentionCount = tables.unresolvedMentions.count()
    val resolutionCount = tables.resolution.count()
    val canonicalResearcherCount = canonicalResearchers.count()
    val researchersWithMetricsCount = researchersWithMetrics.count()
    val researchersWithoutMetricsCount = researchersWithoutMetrics.count()

    // The six datasets the Phase 7 loaders read: Parquet plus the JSON Lines load export.
    val loaded: Vector[(ExportedDataset, LoadExportedDataset)] = Vector(
      Exporter.writeWithLoadExport[GraphNodeRow](
        spark,
        tables.nodes.map(GraphNodeRow.of),
        "graph-nodes",
        "graph-nodes",
        scholarchain.core.model.GraphNode.SchemaVersion,
        Seq("nodeType"),
        runDirectory,
        outParts,
        "nodeId",
        _.nodeId
      ),
      Exporter.writeWithLoadExport[GraphEdgeRow](
        spark,
        graphEdges.map(GraphEdgeRow.of),
        "graph-edges",
        "graph-edges",
        scholarchain.core.model.GraphEdge.SchemaVersion,
        Seq("edgeType"),
        runDirectory,
        outParts,
        "edgeId",
        _.edgeId
      ),
      Exporter.writeWithLoadExport[CoauthorEdgeRow](
        spark,
        coauthorEdges.map(CoauthorEdgeRow.of),
        "coauthor-edges",
        "coauthor-edges",
        scholarchain.core.model.CoauthorEdge.SchemaVersion,
        Seq("windowStartYear", "windowEndYear"),
        runDirectory,
        outParts,
        "edgeId",
        _.edgeId
      ),
      Exporter.writeWithLoadExport[SupportingWorkRow](
        spark,
        supportingAttempts.flatMap(_.toOption),
        "supporting-work-ids",
        "supporting-work-ids",
        RowSchemas.SupportingWork,
        Seq("windowStartYear", "windowEndYear"),
        runDirectory,
        outParts,
        "edgeId|workId",
        r => s"${r.edgeId}|${r.workId}"
      ),
      Exporter.writeWithLoadExport[ResearcherMetricsRow](
        spark,
        sc.union(perWindow.map { case (_, o) => o.metrics }),
        "researcher-metrics",
        "researcher-metrics",
        scholarchain.core.model.ResearcherMetrics.SchemaVersion,
        Seq("windowStartYear", "windowEndYear"),
        runDirectory,
        outParts,
        "researcherId|windowStartYear|windowEndYear",
        r => f"${r.researcherId}|${r.windowStartYear}%06d|${r.windowEndYear}%06d"
      ),
      Exporter.writeWithLoadExport[SemanticSummaryRow](
        spark,
        summaries.rows,
        "semantic-summaries",
        "semantic-summaries",
        RowSchemas.SemanticSummary,
        Seq("documentType"),
        runDirectory,
        outParts,
        "chunkId",
        _.chunkId
      )
    )
    val loadExports = loaded.map(_._2)

    val exported = loaded.map(_._1) ++ Vector(
      Exporter.write(
        spark,
        workIdentity.rows,
        "work-identity-links",
        "work-identity-links",
        WorkIdentity.SchemaVersion,
        Seq.empty,
        runDirectory,
        outParts
      ),
      Exporter.write(
        spark,
        sc.union(perWindow.map { case (_, o) => o.components }),
        "components",
        "components",
        RowSchemas.Component,
        Seq("windowStartYear", "windowEndYear"),
        runDirectory,
        outParts
      ),
      Exporter.write(
        spark,
        sc.union(perWindow.map { case (_, o) => o.communities }),
        "communities",
        "communities",
        RowSchemas.Community,
        Seq("windowStartYear", "windowEndYear"),
        runDirectory,
        outParts
      ),
      Exporter.write(
        spark,
        sc.union(perWindow.map { case (_, o) => o.communityEdges }),
        "community-edges",
        "community-edges",
        RowSchemas.CommunityEdge,
        Seq("windowStartYear", "windowEndYear"),
        runDirectory,
        outParts
      ),
      Exporter.write(
        spark,
        sc.union(perWindow.map { case (_, o) => o.bridges }),
        "bridges",
        "bridges",
        RowSchemas.Bridge,
        Seq("windowStartYear", "windowEndYear"),
        runDirectory,
        outParts
      ),
      Exporter.write(
        spark,
        sc.union(perWindow.map { case (_, o) => o.paths }),
        "path-evidence",
        "path-evidence",
        RowSchemas.PathEvidence,
        Seq("windowStartYear", "windowEndYear"),
        runDirectory,
        outParts
      ),
      Exporter.write(
        spark,
        sc.union(perWindow.map { case (_, o) => o.distances }),
        "distance-estimates",
        "distance-estimates",
        RowSchemas.DistanceEstimate,
        Seq("windowStartYear", "windowEndYear"),
        runDirectory,
        outParts
      ),
      Exporter.write(
        spark,
        sc.union(perWindow.map { case (_, o) => o.exclusions }),
        "edge-measure-exclusions",
        "edge-measure-exclusions",
        RowSchemas.EdgeMeasureExclusion,
        Seq("windowStartYear", "windowEndYear"),
        runDirectory,
        outParts
      ),
      Exporter.write(
        spark,
        temporal.rows,
        "temporal-changes",
        "temporal-changes",
        RowSchemas.TemporalChange,
        Seq.empty,
        runDirectory,
        outParts
      ),
      Exporter.write(
        spark,
        violations.map(v => IntegrityViolationRow.of(v, runId)),
        "integrity-violations",
        "integrity-violations",
        IntegrityViolationRow.SchemaVersion,
        Seq("stage"),
        runDirectory,
        outParts
      ),
      Exporter.write(
        spark,
        rejects.map(r => InputRejectRow.of(r, runId)),
        "input-rejects",
        "input-rejects",
        InputRejectRow.SchemaVersion,
        Seq("dataset"),
        runDirectory,
        outParts
      )
    )

    // ---- manifests and report ----------------------------------------------------------------
    val byName = exported.map(d => d.name -> d).toMap
    val loadsByName = loadExports.map(d => d.name -> d).toMap
    val loadExportManifest = LoadExport.manifest(runId, outParts, loadExports)
    io.writeText(
      io.path(runDirectory, DatasetManifestFile),
      datasetManifest(
        manifest,
        hadoop.runId,
        er.runId,
        cfg,
        exported,
        checkpointDirectory,
        loadExportManifest
      )
    )
    io.writeText(
      io.path(runDirectory, "load-manifests/neptune.json"),
      LoadManifests.neptune(runId, cfg, byName, loadsByName)
    )
    io.writeText(
      io.path(runDirectory, "load-manifests/dynamodb.json"),
      LoadManifests.dynamoDb(runId, cfg, byName, loadsByName)
    )
    io.writeText(
      io.path(runDirectory, "load-manifests/s3-vectors.json"),
      LoadManifests.s3Vectors(runId, cfg, byName, loadsByName)
    )
    io.writeText(
      io.path(runDirectory, "load-manifests/s3.json"),
      LoadManifests.s3(runId, cfg, exported, loadsByName, runDirectory, checkpointDirectory)
    )
    val windowReports: Vector[WindowReport] = perWindow.map { case (_, o) => o.report }
    val report = RunReport.of(
      manifest,
      cfg,
      community,
      bridge,
      settings,
      hadoop,
      er,
      exported,
      windowReports,
      violationCounts(violations, cfg),
      rejectCounts(rejects, cfg),
      collector,
      Map(
        "rowsAtDriver" -> Bounded.rowsAtDriver,
        "maxSingleMaterialization" -> Bounded.maxSingleMaterialization,
        "driverActions" -> Bounded.driverActions,
        "maxDriverRows" -> cfg.spark.maxDriverRows.toLong
      ),
      Map(
        "acceptedWorkEntityLinks" -> workIdentity.linkCount,
        "worksInWorkLinkGroups" -> workIdentity.groupedWorks,
        "unresolvedAuthorMentions" -> unresolvedMentionCount,
        "resolvedMentionToResearcherLinks" -> resolutionCount,
        "canonicalResearchers" -> canonicalResearcherCount,
        "researchersWithMetricsInAnyWindow" -> researchersWithMetricsCount,
        "researchersWithoutMetricsInAnyWindow" -> researchersWithoutMetricsCount,
        "oversizeTeamRecords" -> oversizeTeamRecords,
        "oversizeTeamWorks" -> unexpandedWorkCount,
        "oversizeTeamPotentialPairsNotExpanded" -> potentialPairsNotExpanded
      )
    )
    io.writeText(
      io.path(runDirectory, "reports/spark-run-report.json"),
      ujson.write(report, indent = 2)
    )
    // Last: the load-export manifest is the commit marker of the load export.
    io.writeText(LoadExport.manifestPath(runDirectory), loadExportManifest)
    val _ = graphEdges.unpersist(false)
    RunSummary(runId, runDirectory, exported, report, loadExports)
  }

  private def violationCounts(
      violations: RDD[IntegrityViolation],
      cfg: GraphAnalyticsConfig
  ): Vector[((String, String), Long)] =
    Bounded
      .take(
        violations
          .map(v => ((v.stage, v.code), 1L))
          .reduceByKey(_ + _),
        cfg.spark.maxReportedViolations,
        "integrity violation counts"
      )
      .sortBy(_._1)

  private def rejectCounts(
      rejects: RDD[scholarchain.spark.input.InputReject],
      cfg: GraphAnalyticsConfig
  ): Vector[((String, String), Long)] =
    Bounded
      .take(
        rejects
          .flatMap(r => r.codes.map(c => ((r.dataset, c), 1L)))
          .reduceByKey(_ + _),
        cfg.spark.maxReportedViolations,
        "input reject counts"
      )
      .sortBy(_._1)

  /** The dataset manifest: the versioned data contract this stage publishes downstream. */
  def datasetManifest(
      manifest: RunManifest,
      hadoopRunId: String,
      erRunId: String,
      cfg: GraphAnalyticsConfig,
      datasets: Vector[ExportedDataset],
      checkpointDirectory: String,
      loadExportManifest: String
  ): String =
    ujson.write(
      ujson.Obj(
        "schemaVersion" -> DatasetManifestVersion,
        "runId" -> manifest.runId,
        "pipelineStage" -> PipelineStage,
        "codeVersion" -> manifest.codeVersion,
        "configHash" -> manifest.configHash,
        "inputRunIds" -> ujson.Obj(
          "hadoop" -> hadoopRunId,
          "entityResolution" -> erRunId
        ),
        "graphPolicyVersion" -> cfg.graph.policyVersion,
        "metricVersion" -> cfg.spark.metricVersion,
        "summaryVersion" -> cfg.spark.summaryVersion,
        "windows" -> ujson.Arr.from(
          cfg.windows.map(w =>
            ujson.Obj("startYear" -> w.startYear, "endYear" -> w.endYear)
          )
        ),
        "format" -> "Apache Parquet, partitioned as declared per dataset",
        "runDirectoryContents" ->
          ("only the datasets below plus run-manifest.json, graph-analytics-manifest.json, " +
            "load-manifests/*.json, reports/spark-run-report.json and the load export under " +
            "load-exports/ (described by load-exports/_manifest.json); iterative checkpoints are " +
            "scratch and are written outside this directory"),
        "checkpointDirectory" -> checkpointDirectory,
        "loadExport" -> ujson.Obj(
          "manifest" -> s"${LoadExport.Directory}/${LoadExport.ManifestFile}",
          "schemaVersion" -> LoadExport.SchemaVersion,
          "manifestSha256" -> scholarchain.core.ids.ContentHash.ofText(loadExportManifest),
          "datasets" -> ujson.Arr.from(LoadExport.Datasets.map(ujson.Str(_)))
        ),
        "checkpointDirectoryNote" ->
          ("scratch written by the iterative algorithms to truncate their lineage; it is not " +
            "part of the published run, is safe to delete once the run has finished, and is " +
            "never read by a consumer"),
        "datasets" -> ujson.Arr.from(
          datasets.sortBy(_.name).map { d =>
            ujson.Obj(
              "name" -> d.name,
              "path" -> d.relativePath,
              "format" -> d.format,
              "schemaVersion" -> d.schemaVersion,
              "partitionColumns" -> ujson.Arr.from(d.partitionColumns.map(ujson.Str(_))),
              "recordCount" -> ujson.Num(d.recordCount.toDouble),
              "filePartitions" -> ujson.Num(d.filePartitions.toDouble),
              "sparkSchema" -> ujson.read(d.sparkSchemaJson)
            )
          }
        )
      ),
      indent = 2
    )
}
