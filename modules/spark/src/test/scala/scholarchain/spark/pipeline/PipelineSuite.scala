package scholarchain.spark.pipeline

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import org.apache.spark.sql.functions.col
import scholarchain.core.json.CoreJson
import scholarchain.core.model.RunManifest
import scholarchain.spark.SparkFixture
import scholarchain.spark.fixtures.{
  CollaborationFixture,
  LoadExportFiles,
  TestConfig,
  Upstream,
  WorkSpec
}
import scholarchain.spark.exports.{
  CoauthorEdgeRow,
  GraphEdgeRow,
  GraphNodeRow,
  LoadExport,
  LoadJson,
  LoadManifests,
  ResearcherMetricsRow,
  SemanticSummaryRow,
  SupportingWorkRow
}
import scholarchain.spark.graph.{IntegrityCode, RunInvariantFailure}
import scholarchain.spark.io.PathIo
import scholarchain.spark.report.MetricsCollector
import scholarchain.spark.runtime.Bounded

/**
 * The whole stage, end to end, against real upstream files: a Hadoop graph export written as
 * `graph-export-manifest-v1` plus JSON Lines part files, and an entity-resolution run with
 * assignments, researchers and accepted decisions.
 *
 * It asserts the contract reading, the exported Parquet tables and their partitioning, the run
 * manifest and dataset manifest, the four load manifests, the run report, the integrity violations,
 * and the driver-materialization bound of the run.
 */
class PipelineSuite extends munit.FunSuite {
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(10, "min")

  private val spark = SparkFixture.spark
  private val cfg = TestConfig.config

  /**
   * The hand-checked fixture plus three deliberate defects:
   *   - W2 carries an unknown topic, whose HAS_TOPIC edge must be refused as dangling;
   *   - W8 adds the person Ivo, whom entity resolution left unresolved, so Ivo must keep an
   *     AuthorMention node and the Ivo-Dan pair must be excluded with a written reason;
   *   - W9 adds Jan and Kim and carries no authorship record at all, so both are canonical,
   *     resolved researchers with a coauthor pair candidate but no resolved publication in any
   *     window. They must therefore appear in no window's metrics, and that must be stated by an
   *     explicit violation rather than shown only as a difference between two counts.
   */
  private val specs: Vector[WorkSpec] =
    CollaborationFixture.Specs ++ Vector(
      WorkSpec("conf/fix/W8", Some(2019), Vector("Ivo", "Dan")),
      WorkSpec("conf/fix/W9", Some(2017), Vector("Jan", "Kim"))
    )
  private val unknownTopic = "openalex:T99999"
  private val built = Upstream.build(
    specs,
    unresolvedPeople = Set("Ivo"),
    topicIdsOfWork = Map("conf/fix/W2" -> Vector(Upstream.TopicId, unknownTopic)),
    // One accepted work link between two fixture works, and one naming a work this run never saw.
    acceptedWorkLinks = Vector(
      (Upstream.workId("conf/fix/W1"), Upstream.workId("conf/fix/W2")),
      (Upstream.workId("conf/fix/W3"), Upstream.workId("conf/absent/W9"))
    ),
    worksWithoutAuthorships = Set("conf/fix/W9")
  )

  private lazy val result: (RunSummary, Path) = {
    val root = SparkFixture.tempDirectory("pipeline")
    val hadoopRun = Upstream.writeHadoopRun(root.resolve("hadoop"), built)
    val erRun = Upstream.writeErRun(root.resolve("er"), built)
    val out = root.resolve("graph")
    val collector = new MetricsCollector(1000)
    spark.sparkContext.addSparkListener(collector)
    Bounded.reset()
    val summary = GraphAnalyticsPipeline
      .run(
        spark,
        new PathIo(spark.sparkContext.hadoopConfiguration),
        cfg,
        RunSettings(
          hadoopRun.toString,
          erRun.toString,
          out.toString,
          CollaborationFixture.SparkCodeVersion,
          1
        ),
        collector
      )
      .fold(error => fail(s"pipeline failed: $error"), identity)
    (summary, out)
  }

  private def summary: RunSummary = result._1
  private def runDirectory: Path = java.nio.file.Paths.get(summary.runDirectory)

  private def read(dataset: String) =
    spark.read.parquet(runDirectory.resolve(dataset).toString)

  private def text(relative: String): String =
    new String(Files.readAllBytes(runDirectory.resolve(relative)), StandardCharsets.UTF_8)

  test("the run directory is content-addressed and holds its manifests and report") {
    assert(summary.runId.startsWith("run-"), summary.runId)
    assertEquals(runDirectory.getFileName.toString, s"run=${summary.runId}")
    val manifest = CoreJson
      .decode[RunManifest](text("run-manifest.json"))
      .fold(e => fail(s"invalid run manifest: $e"), identity)
    assertEquals(manifest.runId, summary.runId)
    assertEquals(manifest.pipelineStage, "spark-graph-analytics")
    assertEquals(manifest.codeVersion, CollaborationFixture.SparkCodeVersion)
    assertEquals(manifest.configHash, cfg.configHash)
    assertEquals(
      manifest.inputRunIds.toSet,
      Set(built.hadoopRunId, built.erRunId),
      "the run records both upstream runs, so it is reproducible from the manifest"
    )
    assertEquals(
      manifest.parameters("windows"),
      "1936-2026,2003-2014,2015-2026"
    )
    // The run ID has no wall-clock input: recomputing the manifest gives the same ID.
    val recomputed = RunManifest
      .create(
        manifest.pipelineStage,
        manifest.codeVersion,
        manifest.configHash,
        manifest.datasetSnapshots,
        manifest.inputRunIds,
        manifest.parameters,
        manifest.attempt
      )
      .fold(e => fail(e), identity)
    assertEquals(recomputed.runId, summary.runId)

    val datasetManifest = ujson.read(text("graph-analytics-manifest.json"))
    assertEquals(datasetManifest("schemaVersion").str, "graph-analytics-manifest-v1")
    assertEquals(datasetManifest("runId").str, summary.runId)
    assertEquals(datasetManifest("inputRunIds")("hadoop").str, built.hadoopRunId)
    assertEquals(datasetManifest("datasets").arr.size, summary.datasets.size)
    Vector("neptune", "dynamodb", "s3-vectors", "s3").foreach { target =>
      val doc = ujson.read(text(s"load-manifests/$target.json"))
      assertEquals(doc("schemaVersion").str, "graph-load-manifest-v1")
      assertEquals(doc("target").str, target)
      assertEquals(doc("runId").str, summary.runId)
      assert(doc("invariants").arr.nonEmpty)
      // The manifests written to disk, not only the generator, carry the one asymmetry between
      // the edge store and the metric store (see LoadManifestSuite).
      if (target == "neptune" || target == "dynamodb")
        assert(
          doc("invariants").arr.exists(_.str == LoadManifests.WindowGraphExclusionRule),
          s"the $target manifest on disk must state the window-graph exclusion rule"
        )
    }
    val report = ujson.read(text("reports/spark-run-report.json"))
    assertEquals(report("schemaVersion").str, "spark-run-report-v1")
    assertEquals(report("windowReports").arr.size, 3)
    assert(report("partitioning")("explanation").arr.size >= 4)
    assert(report("spark")("totals")("stages").num > 0.0)
    assert(report("policy")("bridge")("measures").arr.size == 2)
  }

  test("the coauthor graph is exported per window with exact weights") {
    val edges = read("coauthor-edges")
    assertEquals(
      edges.count(),
      19L,
      "(8 + 1 + 8) fixture edges plus the Jan-Kim pair of W9 in "
        + "the two windows that contain 2017"
    )
    assertEquals(
      edges.select("windowStartYear").distinct().collect().map(_.getInt(0)).sorted.toVector,
      Vector(1936, 2003, 2015),
      "the window columns are the partition columns"
    )
    val ada = built.researcher("Ada")
    val ben = built.researcher("Ben")
    val adaBen = edges
      .filter(col("windowStartYear") === 1936)
      .filter(
        (col("researcherA") === ada && col("researcherB") === ben) ||
          (col("researcherA") === ben && col("researcherB") === ada)
      )
      .collect()
      .toVector
    assertEquals(adaBen.size, 1)
    val row = adaBen.head
    assertEquals(row.getAs[Long]("jointPublicationCount"), 3L)
    assertEquals(row.getAs[Int]("firstCollaborationYear"), 2008)
    assertEquals(row.getAs[Int]("lastCollaborationYear"), 2017)
    assertEquals(row.getAs[String]("policyVersion"), cfg.graph.policyVersion)
    assert(Option(row.getAs[String]("supportingWorkIdsRef")).isDefined)
    // Partition directories exist on disk, one per window.
    assert(Files.isDirectory(runDirectory.resolve("coauthor-edges/windowStartYear=1936")))
    assertEquals(read("supporting-work-ids").count(), 22L)
  }

  test("nodes and edges are typed, partitioned, and endpoint-checked") {
    val nodes = read("graph-nodes")
    val nodeTypes = nodes.select("nodeType").distinct().collect().map(_.getString(0)).toSet
    assertEquals(
      nodeTypes,
      Set("Researcher", "AuthorMention", "Work", "Venue", "Topic", "Institution")
    )
    assertEquals(nodes.filter(col("nodeType") === "Work").count(), specs.size.toLong)
    assertEquals(
      nodes.filter(col("nodeType") === "Researcher").count(),
      built.researchers.size.toLong
    )
    val edges = read("graph-edges")
    val edgeTypes = edges.select("edgeType").distinct().collect().map(_.getString(0)).toSet
    assert(edgeTypes.contains("AUTHORED"))
    assert(edgeTypes.contains("RESOLVES_TO"))
    assert(edgeTypes.contains("COAUTHORED_WITH"))
    assert(edgeTypes.contains("PUBLISHED_IN"))
    assert(edgeTypes.contains("HAS_TOPIC"))
    assert(edgeTypes.contains("AFFILIATED_WITH"))
    // Every endpoint of every exported edge is an exported node.
    val nodeIds = nodes.select(col("nodeId").as("id"))
    val dangling = edges
      .select(col("fromId").as("id"))
      .union(edges.select(col("toId").as("id")))
      .distinct()
      .join(nodeIds, Seq("id"), "left_anti")
      .count()
    assertEquals(dangling, 0L, "the export contains no dangling edge endpoint")
  }

  test("integrity violations are counted and written, never silently dropped") {
    val violations = read("integrity-violations")
    val codes = violations.select("code").distinct().collect().map(_.getString(0)).toSet
    assert(
      codes.contains("DANGLING_EDGE_ENDPOINT"),
      s"the unknown topic on W2 must be refused: $codes"
    )
    val dangling = violations
      .filter(col("code") === "DANGLING_EDGE_ENDPOINT")
      .collect()
      .toVector
    assert(dangling.exists(_.getAs[String]("detail").contains(unknownTopic)))
    assert(
      violations.select("stage").distinct().count() >= 1L,
      "violations are partitioned by the stage that found them"
    )
    violations.collect().foreach { row =>
      assertEquals(row.getAs[String]("runId"), summary.runId)
      assert(row.getAs[String]("subjectId").nonEmpty)
    }
  }

  test("unresolved mentions stay unresolved and keep their own node") {
    val mentionNodes =
      read("graph-nodes").filter(col("nodeType") === "AuthorMention").collect().toVector
    assertEquals(
      mentionNodes.size,
      built.mentions.size,
      "every author mention keeps its own node, resolved or not"
    )
    val unresolved = mentionNodes.filter { node =>
      node
        .getAs[Map[String, String]]("properties")
        .get("resolutionStatus")
        .contains("UNRESOLVED")
    }
    assertEquals(unresolved.size, 1, "Ivo's single mention is not merged into a researcher")
    val properties = unresolved.head.getAs[Map[String, String]]("properties")
    assertEquals(properties.get("unresolvedReason"), Some("ASSIGNMENT_CONFLICT"))
    assertEquals(properties.get("normalizedName"), Some("ivo"))
    assertEquals(properties.get("researcherId"), None)
    // The unresolved mention still authored its work, through its own AUTHORED edge.
    val authored = read("graph-edges")
      .filter(col("edgeType") === "AUTHORED" &&
        col("fromId") === unresolved.head.getAs[String]("nodeId"))
      .count()
    assertEquals(authored, 1L)
    val resolvesTo = read("graph-edges").filter(col("edgeType") === "RESOLVES_TO").count()
    assertEquals(
      resolvesTo,
      built.assignments.count(_.decision == scholarchain.core.model.MatchOutcome.Accepted).toLong,
      "one RESOLVES_TO edge per accepted mention assignment"
    )
    val violations = read("integrity-violations")
      .filter(col("code") === "PAIR_UNRESOLVED_MENTION")
      .count()
    assertEquals(violations, 1L, "the Ivo-Dan pair is excluded with a written reason")
  }

  test("accepted work entity links are grouped and published, never applied as a merge") {
    val links = read("work-identity-links").collect().toVector
    val byWork = links.map(r => (r.getAs[String]("workId"), r)).toMap
    assertEquals(
      byWork.keySet,
      Set(Upstream.workId("conf/fix/W1"), Upstream.workId("conf/fix/W2")),
      "only the usable link's two works are grouped"
    )
    val canonical = byWork.values.map(_.getAs[String]("canonicalWorkId")).toSet
    assertEquals(canonical.size, 1, "both works map to one canonical work")
    assertEquals(
      canonical.head,
      Upstream.workId("conf/fix/W1"),
      "the smallest work ID is canonical"
    )
    byWork.values.foreach { row =>
      assertEquals(row.getAs[Long]("groupSize"), 2L)
      assertEquals(row.getAs[String]("entityResolutionRunId"), built.erRunId)
      assertEquals(row.getAs[String]("runId"), summary.runId)
    }
    // The work nodes are not merged: both works still exist as their own nodes.
    val workNodes = read("graph-nodes")
      .filter(col("nodeType") === "Work")
      .select("nodeId")
      .collect()
      .map(_.getString(0))
      .toSet
    assert(workNodes.contains(Upstream.workId("conf/fix/W1")))
    assert(workNodes.contains(Upstream.workId("conf/fix/W2")))
    // A link naming an unknown work is written as a violation instead of being followed.
    val unknownLink = read("integrity-violations")
      .filter(col("code") === "WORK_LINK_UNKNOWN_WORK")
      .collect()
      .toVector
    assertEquals(unknownLink.size, 1)
    assert(unknownLink.head.getAs[String]("detail").contains("conf/absent/W9"))
    val report = ujson.read(text("reports/spark-run-report.json"))
    assertEquals(report("counters")("acceptedWorkEntityLinks").num, 2.0)
    assertEquals(report("counters")("worksInWorkLinkGroups").num, 2.0)
  }

  test("researcher metrics are exported per window with provenance and versions") {
    val metrics = read("researcher-metrics")
    assertEquals(metrics.filter(col("windowStartYear") === 1936).count(), 8L)
    assertEquals(metrics.filter(col("windowStartYear") === 2003).count(), 2L)
    assertEquals(metrics.filter(col("windowStartYear") === 2015).count(), 8L)
    val ada = metrics
      .filter(col("windowStartYear") === 1936 && col("researcherId") === built.researcher("Ada"))
      .collect()
      .head
    assertEquals(ada.getAs[Long]("publicationCount"), 3L)
    assertEquals(ada.getAs[Long]("distinctCoauthorCount"), 2L)
    assertEquals(ada.getAs[Long]("totalCoauthorOccurrences"), 4L)
    assertEquals(ada.getAs[Double]("weightedDegree"), 4.0)
    assertEquals(ada.getAs[Long]("componentSize"), 7L)
    assertEquals(ada.getAs[String]("metricVersion"), cfg.spark.metricVersion)
    assertEquals(ada.getAs[Int]("windowEndYear"), 2026)
    val provenance = ada.getAs[org.apache.spark.sql.Row]("provenance")
    assertEquals(provenance.getAs[String]("runId"), summary.runId)
    assertEquals(provenance.getAs[String]("producerVersion"), cfg.spark.metricVersion)
    assert(provenance.getAs[Seq[String]]("sources").nonEmpty)
    assert(provenance.getAs[Seq[String]]("sourceRecordIds").nonEmpty)
  }

  test("components, communities, bridges, paths and distance estimates are exported") {
    assertEquals(read("components").filter(col("windowStartYear") === 1936).count(), 2L)
    assert(read("communities").count() > 0L)
    assertEquals(read("bridges").select("measureName").distinct().count(), 2L)
    val paths = read("path-evidence")
    assert(paths.count() > 0L)
    assertEquals(
      paths.select("algorithm").distinct().collect().map(_.getString(0)).toSet,
      Set("bounded-multi-source-bfs-v1")
    )
    assert(read("distance-estimates").count() > 0L)
    val temporal = read("temporal-changes")
    assert(temporal.count() > 0L)
    assertEquals(
      temporal.filter(
        col("comparable") === true
      ).select("fromWindowStartYear").distinct().collect().map(_.getInt(0)).toSet,
      Set(2003),
      "only the two disjoint equal-length windows are comparable"
    )
  }

  test("semantic summaries are text units of every document type, with chunk IDs and hashes") {
    val summaries = read("semantic-summaries")
    val types = summaries.select("documentType").distinct().collect().map(_.getString(0)).toSet
    assertEquals(
      types,
      Set(
        "researcher-profile",
        "community-summary",
        "collaboration-path",
        "work-summary",
        "topic-summary"
      )
    )
    val profile = summaries
      .filter(col("documentType") === "researcher-profile" && col("windowStartYear") === 1936)
      .filter(col("entityId") === built.researcher("Ada"))
      .collect()
      .head
    val body = profile.getAs[String]("text")
    assert(body.contains("Ada"), body)
    assert(body.contains("Publications in window: 3."), body)
    assert(body.contains("Distinct coauthors: 2."), body)
    assert(profile.getAs[String]("chunkId").startsWith("chunk-"))
    assertEquals(
      profile.getAs[String]("textHash"),
      scholarchain.core.ids.ContentHash.ofText(body),
      "the content hash addresses the exact text"
    )
    assertEquals(profile.getAs[String]("summaryVersion"), cfg.spark.summaryVersion)
    assert(profile.getAs[Seq[String]]("evidenceRefs").nonEmpty)
  }

  test("researcher-metrics is closed over the canonical researcher table") {
    val report = ujson.read(text("reports/spark-run-report.json"))
    val canonical = report("counters")("canonicalResearchers").num
    val withMetrics = report("counters")("researchersWithMetricsInAnyWindow").num
    val without = report("counters")("researchersWithoutMetricsInAnyWindow").num
    assertEquals(
      canonical,
      built.researchers.size.toDouble,
      "the counter counts the canonical researchers of the entity-resolution run"
    )
    assertEquals(withMetrics + without, canonical, "every canonical researcher is accounted for")
    assertEquals(without, 2.0, "Jan and Kim have no resolved publication in any window")

    // The exported Researcher node table equals the metric researchers plus the named gaps.
    val researcherNodes = read("graph-nodes")
      .filter(col("nodeType") === "Researcher")
      .select("nodeId")
      .collect()
      .map(_.getString(0))
      .toSet
    val metricResearchers = read("researcher-metrics")
      .select("researcherId")
      .distinct()
      .collect()
      .map(_.getString(0))
      .toSet
    val named = read("integrity-violations")
      .filter(col("code") === "RESEARCHER_WITHOUT_WINDOW_METRICS")
      .collect()
      .toVector
    assertEquals(
      named.map(_.getAs[String]("subjectId")).toSet,
      Set(built.researcher("Jan"), built.researcher("Kim")),
      "the researchers without any metric row are named, one violation row each"
    )
    assert(named.forall(_.getAs[String]("detail").contains("1936-2026,2003-2014,2015-2026")))
    assertEquals(
      metricResearchers ++ named.map(_.getAs[String]("subjectId")).toSet,
      researcherNodes,
      "no canonical researcher disappears between the node table and the metric table"
    )
    assertEquals(metricResearchers.size, researcherNodes.size - 2)

    // Their coauthor edge exists in the exported graph but is excluded from the window analytics,
    // with the reason and the edge count written out.
    val excluded = read("integrity-violations")
      .filter(col("code") === "EDGE_WITHOUT_PUBLICATION")
      .collect()
      .toVector
    assertEquals(
      excluded.map(_.getAs[String]("subjectId")).toSet,
      Set(built.researcher("Jan"), built.researcher("Kim"))
    )
    assertEquals(
      excluded.map(_.getAs[Int]("windowStartYear")).toSet,
      Set(1936, 2015),
      "only the windows that contain 2017 see the Jan-Kim edge"
    )
    assert(excluded.forall(_.getAs[String]("detail").contains("1 coauthor edge(s)")))
  }

  test("each window's metrics are closed over its graph, and component sizes agree with them") {
    val report = ujson.read(text("reports/spark-run-report.json"))
    report("windowReports").arr.foreach { w =>
      assertEquals(
        w("metricsRows").num,
        w("researchers").num,
        s"window ${w("window").str} has a metric row per graph vertex"
      )
      assertEquals(w("closure")("researchersWithoutMetricRow").num, 0.0)
    }
    val full = report("windowReports").arr
      .find(_("windowStartYear").num == 1936.0)
      .getOrElse(fail("no full window"))
    assertEquals(full("closure")("coauthorEdgesExcluded").num, 1.0)
    assertEquals(full("closure")("researchersWithEdgesButNoPublication").num, 2.0)

    // componentSize on a metric row equals the number of metric rows of that component.
    val metrics = read("researcher-metrics").filter(col("windowStartYear") === 1936)
    val rows = metrics
      .select("researcherId", "componentId", "componentSize")
      .collect()
      .map(r => (r.getString(0), r.getString(1), r.getLong(2)))
      .toVector
    val sizeByComponent = rows.groupBy(_._2).map { case (id, members) => (id, members.size.toLong) }
    rows.foreach { case (researcherId, componentId, size) =>
      assertEquals(
        sizeByComponent(componentId),
        size,
        s"componentSize of $researcherId counts researchers that have no metric row"
      )
    }
    assertEquals(rows.map(_._3).sum, 7L * 7L + 1L, "7 in the large component plus the singleton")
  }

  test("a bridge row leaves the fields of the other measure empty, never zero") {
    val bridges = read("bridges").filter(col("windowStartYear") === 1936).collect().toVector
    val cross = bridges.filter(_.getAs[String]("measureName") == "cross-community-degree")
    val betweenness = bridges.filter(_.getAs[String]("measureName") == "approximate-betweenness")
    assertEquals(cross.size, 8)
    assertEquals(betweenness.size, 8)
    cross.foreach { row =>
      assert(
        !row.isNullAt(row.fieldIndex("distinctCommunitiesConnected")),
        "the exact one-hop measure reports the number of connected communities"
      )
      assert(row.isNullAt(row.fieldIndex("sampledSources")), "it samples no source")
      assert(row.isNullAt(row.fieldIndex("maxDepth")), "it has no depth bound")
      assert(row.isNullAt(row.fieldIndex("truncated")), "so it cannot be truncated")
    }
    betweenness.foreach { row =>
      assert(
        row.isNullAt(row.fieldIndex("distinctCommunitiesConnected")),
        "betweenness does not count directly connected communities, and must not report 0"
      )
      assertEquals(row.getAs[Int]("sampledSources"), 8, "every vertex is a source at this size")
      assertEquals(row.getAs[Int]("maxDepth"), TestConfig.bridge.maxDepth)
      assertEquals(row.getAs[Boolean]("truncated"), false)
    }
  }

  test("distance estimates record the roots they actually drew") {
    val estimates = read("distance-estimates").collect().toVector
    assert(estimates.nonEmpty)
    estimates.foreach { row =>
      val sampled = row.getAs[Int]("sampledRoots")
      val requested = row.getAs[Int]("rootsRequestedPerComponent")
      val size = row.getAs[Long]("componentSize")
      assertEquals(requested, cfg.spark.distanceEstimate.sampleRoots)
      assert(sampled >= 1 && sampled <= requested, s"sampledRoots $sampled of $requested")
      assert(
        sampled.toLong <= size,
        s"a component of $size researchers cannot have $sampled sampled roots"
      )
    }
    val full = estimates.filter(_.getAs[Int]("windowStartYear") == 1936)
    assertEquals(full.size, 1, "only the component of seven researchers has at least two members")
    assertEquals(full.head.getAs[Int]("sampledRoots"), 7, "7 researchers, not the configured 8")
    assertEquals(full.head.getAs[Long]("reachedPairs"), 42L)
    assertEquals(full.head.getAs[Double]("meanDistance"), 92.0 / 42.0)
  }

  test("checkpoints are scratch outside the published run directory, and declared") {
    // Hidden files are skipped: the local Hadoop FileSystem writes a `.<name>.crc` sidecar beside
    // every small document it creates, which exists only on a local filesystem and never on S3.
    val children = Files
      .list(runDirectory)
      .iterator()
      .asScala
      .toVector
      .map(_.getFileName.toString)
      .filterNot(_.startsWith("."))
      .sorted
    assert(
      !children.contains("_checkpoints"),
      s"the run directory must hold no scratch: $children"
    )
    val declared = summary.datasets.map(_.relativePath).toSet ++
      Set(
        "run-manifest.json",
        "graph-analytics-manifest.json",
        "load-manifests",
        "reports",
        "load-exports"
      )
    assertEquals(children.toSet.diff(declared), Set.empty[String], "undeclared run-directory entry")
    val scratch = ujson.read(text("load-manifests/s3.json"))("scratch")
    val checkpointDirectory = scratch("checkpointDirectory").str
    assert(!checkpointDirectory.startsWith(summary.runDirectory), checkpointDirectory)
    assertEquals(
      checkpointDirectory,
      result._2.resolve("_checkpoints").resolve(s"run=${summary.runId}").toString
    )
    assert(Files.isDirectory(java.nio.file.Paths.get(checkpointDirectory)), checkpointDirectory)
    assertEquals(
      ujson.read(text("graph-analytics-manifest.json"))("checkpointDirectory").str,
      checkpointDirectory
    )
  }

  test("the run report states the counts, invariants and shuffle metrics of the run") {
    val report = ujson.read(text("reports/spark-run-report.json"))
    val windows = report("windowReports").arr.toVector
    val full = windows.find(_("windowStartYear").num == 1936.0).getOrElse(fail("no full window"))
    assertEquals(full("researchers").num, 8.0)
    assertEquals(full("coauthorEdges").num, 8.0)
    assertEquals(full("components")("count").num, 2.0)
    assertEquals(full("components")("largestSize").num, 7.0)
    assertEquals(full("components")("singletonResearchers").num, 1.0)
    assertEquals(full("maxCoreness").num, 2.0)
    assert(full("distributions").arr.nonEmpty)
    assert(full("paths")("queries").num > 0.0)
    assertEquals(report("integrityViolations")("byStageAndCode").arr.isEmpty, false)
    assert(report("spark")("totals")("shuffleWriteBytes").num > 0.0)
    assert(report("spark")("heaviestStages").arr.nonEmpty)
    assertEquals(report("inputs")("hadoopRunId").str, built.hadoopRunId)
    assertEquals(report("inputs")("entityResolutionRunId").str, built.erRunId)
  }

  test("the full graph never reaches the driver") {
    val exportedRows = summary.datasets.map(_.recordCount).sum
    assert(exportedRows > 100L, s"the fixture exports $exportedRows rows")
    assert(
      Bounded.maxSingleMaterialization <= cfg.spark.maxDriverRows.toLong,
      s"largest driver materialization ${Bounded.maxSingleMaterialization}"
    )
    assert(
      Bounded.rowsAtDriver < exportedRows,
      s"the driver saw ${Bounded.rowsAtDriver} rows of $exportedRows exported"
    )
    val report = ujson.read(text("reports/spark-run-report.json"))
    assertEquals(
      report("driverMaterialization")("maxDriverRows").num,
      cfg.spark.maxDriverRows.toDouble
    )
  }

  test("a mismatched pair of upstream runs is refused") {
    val root = SparkFixture.tempDirectory("mismatch")
    val other = Upstream.build(
      Vector(WorkSpec("conf/other/W1", Some(2016), Vector("Zoe", "Yan"))),
      fixture = "other-v1"
    )
    assert(other.hadoopRunId != built.hadoopRunId)
    val hadoopRun = Upstream.writeHadoopRun(root.resolve("hadoop"), other)
    val erRun = Upstream.writeErRun(root.resolve("er"), built)
    val error = GraphAnalyticsPipeline
      .run(
        spark,
        new PathIo(spark.sparkContext.hadoopConfiguration),
        cfg,
        RunSettings(
          hadoopRun.toString,
          erRun.toString,
          root.resolve("graph").toString,
          CollaborationFixture.SparkCodeVersion,
          1
        ),
        new MetricsCollector(10)
      )
      .swap
      .getOrElse("")
    assert(error.contains("was not derived from the Hadoop run"), error)
  }

  test("windows in the exported tables are explicit everywhere") {
    val windowed = Vector(
      "coauthor-edges",
      "researcher-metrics",
      "components",
      "communities",
      "bridges",
      "path-evidence",
      "distance-estimates",
      "supporting-work-ids"
    )
    windowed.foreach { dataset =>
      val columns = read(dataset).columns.toSet
      assert(columns.contains("windowStartYear"), s"$dataset has no window columns")
      assert(columns.contains("windowEndYear"), s"$dataset has no window columns")
    }
    assertEquals(
      read("coauthor-edges")
        .select("windowStartYear", "windowEndYear")
        .distinct()
        .collect()
        .map(r => (r.getInt(0), r.getInt(1)))
        .toSet,
      cfg.windows.map(w => (w.startYear, w.endYear)).toSet,
      "the exported windows are exactly the configured windows"
    )
  }

  // ---- the JSON Lines load export ----------------------------------------------------------------

  private def loadManifestText: String = text("load-exports/_manifest.json")

  private def loadLines(dataset: String): Vector[String] = {
    val entry = ujson.read(loadManifestText)("datasets")(dataset)
    entry("files").arr.toVector.flatMap(f =>
      LoadExportFiles.lines(runDirectory.resolve(f("path").str))
    )
  }

  test("the load-export manifest counts every record and hashes every file") {
    val doc = ujson.read(loadManifestText)
    assertEquals(doc("schemaVersion").str, "graph-load-export-v1")
    assertEquals(doc("runId").str, summary.runId)
    assertEquals(doc("datasets").obj.keySet.toSet, LoadExport.Datasets.toSet)
    assertEquals(summary.loadExports.map(_.name).sorted, LoadExport.Datasets)
    LoadExport.Datasets.foreach { dataset =>
      val entry = doc("datasets")(dataset)
      val parquetCount = read(dataset).count()
      assert(parquetCount > 0L, s"$dataset: the fixture exports rows")
      assertEquals(entry("recordCount").num.toLong, parquetCount, s"$dataset: equals Parquet")
      assertEquals(entry("parquetRecordCount").num.toLong, parquetCount, dataset)
      val files = entry("files").arr.toVector
      assertEquals(files.map(_("recordCount").num.toLong).sum, parquetCount, dataset)
      files.foreach { f =>
        val bytes = Files.readAllBytes(runDirectory.resolve(f("path").str))
        assertEquals(LoadExportFiles.sha256(bytes), f("sha256").str, f("path").str)
        assertEquals(bytes.length.toDouble, f("bytes").num, f("path").str)
        assertEquals(LoadExportFiles.lines(bytes).size.toLong, f("recordCount").num.toLong)
        assert(f("path").str.matches(s"load-exports/$dataset/part-[0-9]{5}\\.jsonl\\.gz"))
      }
      assertEquals(
        LoadExportFiles.visibleFiles(runDirectory.resolve(s"load-exports/$dataset")),
        files.map(_("path").str.split('/').last).sorted,
        s"$dataset: exactly the manifest's files, no temporary directory, no Hive partitions"
      )
    }
    assertEquals(
      LoadExportFiles.visibleFiles(runDirectory.resolve("load-exports")),
      ("_manifest.json" +: LoadExport.Datasets).sorted
    )
    val datasetManifest = ujson.read(text("graph-analytics-manifest.json"))
    assertEquals(
      datasetManifest("loadExport")("manifestSha256").str,
      scholarchain.core.ids.ContentHash.ofText(loadManifestText),
      "the dataset manifest pins the load-export manifest by hash"
    )
  }

  test("the load export holds exactly the Parquet records, field for field") {
    import spark.implicits.*
    def parquetLines(dataset: String, rows: Array[? <: Product]): Vector[String] =
      rows.toVector.map(r => LoadJson.line(r).fold(e => fail(s"$dataset: $e"), identity)).sorted
    val expected: Map[String, Vector[String]] = Map(
      "graph-nodes" -> parquetLines("graph-nodes", read("graph-nodes").as[GraphNodeRow].collect()),
      "graph-edges" -> parquetLines("graph-edges", read("graph-edges").as[GraphEdgeRow].collect()),
      "coauthor-edges" ->
        parquetLines("coauthor-edges", read("coauthor-edges").as[CoauthorEdgeRow].collect()),
      "supporting-work-ids" -> parquetLines(
        "supporting-work-ids",
        read("supporting-work-ids").as[SupportingWorkRow].collect()
      ),
      "researcher-metrics" -> parquetLines(
        "researcher-metrics",
        read("researcher-metrics").as[ResearcherMetricsRow].collect()
      ),
      "semantic-summaries" -> parquetLines(
        "semantic-summaries",
        read("semantic-summaries").as[SemanticSummaryRow].collect()
      )
    )
    LoadExport.Datasets.foreach { dataset =>
      val lines = loadLines(dataset)
      assertEquals(lines.sorted, expected(dataset), dataset)
      lines.map(ujson.read(_)).foreach { record =>
        assertEquals(record.obj.keySet.toSet, LoadExportFiles.StorageKeys(dataset), dataset)
        assertEquals(record("runId").str, summary.runId)
        assertEquals(record("provenance")("runId").str, summary.runId)
        assert(record("provenance")("sources").arr.forall(_.str.contains('/')), dataset)
      }
    }
  }

  test("load-export records decode as valid core records under the storage reader's rules") {
    import scholarchain.core.model.{CoauthorEdge, GraphEdge, GraphNode, ResearcherMetrics}
    def decodeAll[A](dataset: String, keys: Vector[String])(implicit
        r: upickle.default.Reader[A],
        v: scholarchain.core.validation.Validator[A]
    ): Vector[A] =
      loadLines(dataset).map { line =>
        CoreJson
          .decodeValue[A](LoadExportFiles.coreShape(ujson.read(line), keys))
          .fold(e => fail(s"$dataset: $e in $line"), identity)
      }
    val nodes = decodeAll[GraphNode](
      "graph-nodes",
      Vector("schemaVersion", "nodeId", "nodeType", "properties")
    )
    val edges = decodeAll[GraphEdge](
      "graph-edges",
      Vector(
        "schemaVersion",
        "edgeId",
        "edgeType",
        "fromId",
        "toId",
        "policyVersion",
        "sourceEvidence",
        "properties"
      )
    )
    val coauthor = decodeAll[CoauthorEdge](
      "coauthor-edges",
      Vector(
        "schemaVersion",
        "edgeId",
        "researcherA",
        "researcherB",
        "windowStartYear",
        "windowEndYear",
        "policyVersion",
        "jointPublicationCount",
        "firstCollaborationYear",
        "lastCollaborationYear",
        "representativeWorkIds",
        "supportingWorkIdsRef"
      )
    )
    val metrics = decodeAll[ResearcherMetrics](
      "researcher-metrics",
      LoadExportFiles.StorageKeys("researcher-metrics").toVector
        .filterNot(Set("communitySize", "graphPolicyVersion", "runId", "provenance"))
    )
    assertEquals(nodes.size.toLong, read("graph-nodes").count())
    assertEquals(metrics.size.toLong, read("researcher-metrics").count())
    // Every COAUTHORED_WITH graph edge names its window-scoped coauthor edge as evidence, next to
    // works only, and the coauthor edges are exactly those IDs.
    val coauthorIds = coauthor.map(_.edgeId).toSet
    val coauthored =
      edges.filter(_.edgeType == scholarchain.core.model.GraphEdgeType.CoauthoredWith)
    assertEquals(coauthored.size, coauthor.size)
    assertEquals(coauthored.map(_.properties("coauthorEdgeId")).toSet, coauthorIds)
    coauthored.foreach { e =>
      val (scoped, works) = e.sourceEvidence.partition(_.startsWith("coauthor-"))
      assertEquals(scoped, Vector(e.properties("coauthorEdgeId")))
      assert(works.nonEmpty && works.forall(scholarchain.core.ids.WorkId.isValid), works.toString)
    }
  }

  test("the run manifest, every load manifest and every edge record name graph policy v2") {
    // The label comes from the committed configuration only; the run records it everywhere a
    // loader or an auditor reads it, so a v2 edge ID is never presented under the v1 label.
    val label = "coauthor-graph-v2"
    assertEquals(cfg.graph.policyVersion, label, "the committed configuration")
    val manifest = CoreJson
      .decode[RunManifest](text("run-manifest.json"))
      .fold(e => fail(s"invalid run manifest: $e"), identity)
    assertEquals(manifest.parameters("graphPolicyVersion"), label)
    assertEquals(ujson.read(text("graph-analytics-manifest.json"))("graphPolicyVersion").str, label)
    assertEquals(
      ujson.read(text("reports/spark-run-report.json"))("policy")("graphPolicyVersion").str,
      label
    )
    val manifestTexts = Vector("neptune", "dynamodb", "s3-vectors", "s3").map { target =>
      val body = text(s"load-manifests/$target.json")
      assertEquals(ujson.read(body)("graphPolicyVersion").str, label, target)
      target -> body
    } ++ Vector(
      "run-manifest" -> text("run-manifest.json"),
      "graph-analytics-manifest" -> text("graph-analytics-manifest.json"),
      "load-export manifest" -> loadManifestText
    )
    manifestTexts.foreach { case (name, body) =>
      assert(!body.contains("coauthor-graph-v1"), s"$name names the previous graph policy")
    }
    val graphEdges = loadLines("graph-edges").map(ujson.read(_))
    val coauthorEdges = loadLines("coauthor-edges").map(ujson.read(_))
    assert(graphEdges.nonEmpty && coauthorEdges.nonEmpty)
    (graphEdges ++ coauthorEdges).foreach(r => assertEquals(r("policyVersion").str, label))
    loadLines("researcher-metrics").map(ujson.read(_)).foreach { r =>
      assertEquals(r("graphPolicyVersion").str, label)
    }
    assertEquals(
      read("graph-edges").filter(col("policyVersion") =!= label).count(),
      0L,
      "the Parquet copy carries the same label"
    )
  }

  test("graph-edge IDs are unique across the whole graph-edges dataset") {
    val edges = read("graph-edges")
    val total = edges.count()
    assertEquals(edges.select("edgeId").distinct().count(), total)
    assertEquals(
      edges.filter(col("edgeType") === "COAUTHORED_WITH").count(),
      read("coauthor-edges").count(),
      "one COAUTHORED_WITH row per window edge, none merged by an ID collision"
    )
  }

  test("a broken run invariant fails the run with its code") {
    val failed = GraphAnalyticsPipeline.guarded(
      throw new RunInvariantFailure(IntegrityCode.LoadExportNonFiniteDouble, "row x")
    )
    assert(failed.isLeft)
    assert(failed.swap.exists(_.contains("LOAD_EXPORT_NON_FINITE_DOUBLE: row x")), failed.toString)
    assertEquals(GraphAnalyticsPipeline.guarded(summary), Right(summary))
  }
}
