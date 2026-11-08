package scholarchain.spark.pipeline

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import org.apache.spark.sql.functions.col
import scholarchain.spark.SparkFixture
import scholarchain.spark.fixtures.{
  CollaborationFixture,
  LoadExportFiles,
  TestConfig,
  Upstream,
  WorkSpec
}
import scholarchain.spark.io.PathIo
import scholarchain.spark.report.MetricsCollector

/**
 * The whole stage against a Hadoop export that holds `oversize-teams` records, written exactly as
 * the Hadoop team job writes them (Phase 11 review finding F1). Pair-expansion limit 3, so that the
 * hand check stays small:
 * {{{
 *   U1 2020  Ana, Bo, Cy, Di     4 authors > 3: team and authorships, no pairs, oversize record
 *   U2 2019  Ana, Ed             expanded: edge Ana-Ed
 *   U3 2018  Fay, Gil            expanded: edge Fay-Gil
 *   U4 ----  Hal, Ivy, Jo, Kim   4 authors > 3 and no year: enters no window
 * }}}
 * In 1936-2026 and 2015-2026: Ana, Bo, Cy and Di are MEMBER rows (3 omitted occurrences each), Ed
 * is a COMPONENT row (his component {Ana, Ed} holds Ana), Fay and Gil have no row. 2003-2014 holds
 * none of these works.
 */
class UnexpandedTeamPipelineSuite extends munit.FunSuite {
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(10, "min")

  private val spark = SparkFixture.spark
  private val cfg = TestConfig.config

  private val specs = Vector(
    WorkSpec("conf/big/U1", Some(2020), Vector("Ana", "Bo", "Cy", "Di")),
    WorkSpec("conf/big/U2", Some(2019), Vector("Ana", "Ed")),
    WorkSpec("conf/big/U3", Some(2018), Vector("Fay", "Gil")),
    WorkSpec("conf/big/U4", None, Vector("Hal", "Ivy", "Jo", "Kim"))
  )
  private val built =
    Upstream.build(specs, fixture = "unexpanded-pipeline-v1", pairExpansionLimit = 3)
  private val u1 = Upstream.workId("conf/big/U1")

  private lazy val result: (RunSummary, Path) = {
    val root = SparkFixture.tempDirectory("unexpanded-pipeline")
    val hadoopRun = Upstream.writeHadoopRun(root.resolve("hadoop"), built)
    val erRun = Upstream.writeErRun(root.resolve("er"), built)
    val out = root.resolve("graph")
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
        new MetricsCollector(1000)
      )
      .fold(error => fail(s"pipeline failed: $error"), identity)
    (summary, out)
  }

  private def runDirectory: Path = java.nio.file.Paths.get(result._1.runDirectory)

  private def read(dataset: String) =
    spark.read.parquet(runDirectory.resolve(dataset).toString)

  private def text(relative: String): String =
    new String(Files.readAllBytes(runDirectory.resolve(relative)), StandardCharsets.UTF_8)

  test("the fixture is what Hadoop writes: no pairs for U1 and U4, one oversize record each") {
    assertEquals(
      built.oversizeTeams.map(t => (t.workId, t.teamSize, t.limit)).toSet,
      Set((u1, 4, 3), (Upstream.workId("conf/big/U4"), 4, 3))
    )
    assertEquals(
      built.pairs.map(_.workId).toSet,
      Set("conf/big/U2", "conf/big/U3").map(Upstream.workId)
    )
  }

  test(
    "edge-measure-exclusions names every researcher whose edge-derived measures are incomplete"
  ) {
    val rows = read("edge-measure-exclusions").collect().toVector
    val byWindow =
      rows.groupBy(r => (r.getAs[Int]("windowStartYear"), r.getAs[Int]("windowEndYear")))
    assertEquals(byWindow.keySet, Set((1936, 2026), (2015, 2026)), "2003-2014 holds no such work")
    byWindow.values.foreach { windowRows =>
      val scopes =
        windowRows.map(r => (r.getAs[String]("researcherId"), r.getAs[String]("scope"))).toMap
      assertEquals(
        scopes,
        Map(
          built.researcher("Ana") -> "MEMBER",
          built.researcher("Bo") -> "MEMBER",
          built.researcher("Cy") -> "MEMBER",
          built.researcher("Di") -> "MEMBER",
          built.researcher("Ed") -> "COMPONENT"
        )
      )
      windowRows.filter(_.getAs[String]("scope") == "MEMBER").foreach { r =>
        assertEquals(r.getAs[Long]("unexpandedCoauthorOccurrences"), 3L)
        assertEquals(r.getAs[Seq[String]]("unexpandedWorkIds"), Seq(u1))
        assertEquals(r.getAs[Int]("pairExpansionLimit"), 3)
      }
      windowRows.foreach { r =>
        assertEquals(r.getAs[String]("runId"), result._1.runId)
        assertEquals(r.getAs[String]("metricVersion"), cfg.spark.metricVersion)
        assertEquals(r.getAs[String]("schemaVersion"), "edge-measure-exclusion-v1")
      }
    }
    // The metric rows themselves are unchanged: Bo still shows 0 distinct coauthors, which is
    // exactly why the exclusion row must exist.
    val bo = read("researcher-metrics")
      .filter(col("researcherId") === built.researcher("Bo") && col("windowStartYear") === 1936)
      .collect()
      .head
    assertEquals(bo.getAs[Long]("distinctCoauthorCount"), 0L)
    assertEquals(bo.getAs[Long]("totalCoauthorOccurrences"), 3L)
  }

  test("the run report states the omitted works, pairs and incomplete researchers per window") {
    val report = ujson.read(text("reports/spark-run-report.json"))
    val windows = report("windowReports").arr.toVector
    def unexpanded(start: Int) =
      windows.find(_("windowStartYear").num == start.toDouble).getOrElse(fail(s"no $start"))(
        "unexpandedTeams"
      )
    Vector(1936, 2015).foreach { start =>
      val u = unexpanded(start)
      assertEquals(u("works").num, 1.0, s"$start: U1 only; U4 has no year")
      assertEquals(u("worksWithResolvedCoauthors").num, 1.0)
      assertEquals(u("resolvedPairsNotInGraph").num, 6.0, "4 * 3 / 2")
      assertEquals(u("coauthorOccurrencesNotInGraph").num, 12.0, "4 * 3")
      assertEquals(u("researchersWithIncompleteDegreeMeasures").num, 4.0)
      assertEquals(u("researchersWithIncompleteStructuralMeasures").num, 5.0)
      assertEquals(u("componentsWithIncompleteMeasures").num, 4.0, "{Ana, Ed}, {Bo}, {Cy}, {Di}")
      assertEquals(u("pairExpansionLimits").arr.map(_.num).toVector, Vector(3.0))
      assertEquals(u("dataset").str, "edge-measure-exclusions")
    }
    assertEquals(unexpanded(2003)("works").num, 0.0)
    assertEquals(report("counters")("oversizeTeamRecords").num, 2.0)
    assertEquals(report("counters")("oversizeTeamWorks").num, 2.0)
    assertEquals(report("counters")("oversizeTeamPotentialPairsNotExpanded").num, 12.0)
    assert(report("policy")("unexpandedTeams")("rule").str.contains("oversize-teams"))
    assert(
      report("invariants").arr.exists(_.str.contains("edge-measure-exclusions")),
      "the exclusion rule is one of the run's stated invariants"
    )
    val datasets = ujson.read(text("graph-analytics-manifest.json"))("datasets").arr
    val exclusions = datasets.find(_("name").str == "edge-measure-exclusions")
    assertEquals(exclusions.map(_("schemaVersion").str), Some("edge-measure-exclusion-v1"))
    assertEquals(exclusions.map(_("recordCount").num), Some(10.0))
  }

  private def loadLines(dataset: String): Vector[String] = {
    val entry = ujson.read(text("load-exports/_manifest.json"))("datasets")(dataset)
    entry("files").arr.toVector.flatMap(f =>
      LoadExportFiles.lines(runDirectory.resolve(f("path").str))
    )
  }

  test(
    "researcher-metrics-v2 rows carry completeness that agrees with edge-measure-exclusions"
  ) {
    val exclusions = read("edge-measure-exclusions")
      .collect()
      .map(r =>
        (
          (
            r.getAs[String]("researcherId"),
            r.getAs[Int]("windowStartYear"),
            r.getAs[Int]("windowEndYear")
          ),
          r
        )
      )
      .toMap
    val metrics = read("researcher-metrics").collect().toVector
    assertEquals(
      exclusions.keySet.subsetOf(
        metrics
          .map(m =>
            (
              m.getAs[String]("researcherId"),
              m.getAs[Int]("windowStartYear"),
              m.getAs[Int]("windowEndYear")
            )
          )
          .toSet
      ),
      true,
      "every exclusion row has a metric row"
    )
    metrics.foreach { m =>
      val key =
        (
          m.getAs[String]("researcherId"),
          m.getAs[Int]("windowStartYear"),
          m.getAs[Int]("windowEndYear")
        )
      val flags =
        (m.getAs[Boolean]("degreeMeasuresComplete"), m.getAs[Boolean]("structuralMeasuresComplete"))
      val fields = (
        m.getAs[Long]("unexpandedTeamWorkCount"),
        m.getAs[Seq[String]]("unexpandedTeamWorkIds").toVector,
        m.getAs[Long]("unexpandedCoauthorOccurrences"),
        Option(m.getAs[Any]("pairExpansionLimit")).map(_.asInstanceOf[Int])
      )
      assertEquals(m.getAs[String]("schemaVersion"), "researcher-metrics-v2")
      exclusions.get(key) match {
        case Some(e) =>
          assertEquals(
            fields,
            (
              e.getAs[Long]("unexpandedWorkCount"),
              e.getAs[Seq[String]]("unexpandedWorkIds").toVector,
              e.getAs[Long]("unexpandedCoauthorOccurrences"),
              Option(e.getAs[Any]("pairExpansionLimit")).map(_.asInstanceOf[Int])
            ),
            key.toString
          )
          val expected = if (e.getAs[String]("scope") == "MEMBER") (false, false) else (true, false)
          assertEquals(flags, expected, key.toString)
        case None =>
          assertEquals(flags, (true, true), key.toString)
          assertEquals(fields, (0L, Vector.empty[String], 0L, None), key.toString)
      }
    }
    // By hand, in 1936-2026 and 2015-2026: Ana, Bo, Cy, Di MEMBER (U1, 3 omitted, limit 3),
    // Ed COMPONENT, Fay and Gil complete. 2003-2014 holds none of these works.
    def at(person: String, start: Int) =
      metrics
        .find(m =>
          m.getAs[String]("researcherId") == built.researcher(person) &&
            m.getAs[Int]("windowStartYear") == start
        )
        .getOrElse(fail(s"no metric row for $person in $start"))
    Vector(1936, 2015).foreach { start =>
      Vector("Ana", "Bo", "Cy", "Di").foreach { p =>
        val m = at(p, start)
        assertEquals(
          (
            m.getAs[Long]("unexpandedTeamWorkCount"),
            m.getAs[Seq[String]]("unexpandedTeamWorkIds").toVector,
            m.getAs[Long]("unexpandedCoauthorOccurrences"),
            m.getAs[Int]("pairExpansionLimit"),
            m.getAs[Boolean]("degreeMeasuresComplete"),
            m.getAs[Boolean]("structuralMeasuresComplete")
          ),
          (1L, Vector(u1), 3L, 3, false, false),
          s"$p $start"
        )
      }
      val ed = at("Ed", start)
      assertEquals(
        (
          ed.getAs[Boolean]("degreeMeasuresComplete"),
          ed.getAs[Boolean]("structuralMeasuresComplete")
        ),
        (true, false)
      )
      Vector("Fay", "Gil").foreach { p =>
        val m = at(p, start)
        assert(m.getAs[Boolean]("degreeMeasuresComplete"), p)
        assert(m.getAs[Boolean]("structuralMeasuresComplete"), p)
      }
    }
    assert(
      metrics
        .filter(_.getAs[Int]("windowStartYear") == 2003)
        .forall(m => m.getAs[Boolean]("structuralMeasuresComplete")),
      "2003-2014 is all-complete"
    )
  }

  test("every exported researcher-metrics record passes storage's type rule and core validation") {
    import scholarchain.core.json.CoreJson
    import scholarchain.core.model.ResearcherMetrics
    val keys = LoadExportFiles.StorageKeys("researcher-metrics").toVector
      .filterNot(Set("communitySize", "graphPolicyVersion", "runId", "provenance"))
    val lines = loadLines("researcher-metrics")
    val decoded = lines.map { line =>
      val record = ujson.read(line)
      assertEquals(record.obj.keySet.toSet, LoadExportFiles.StorageKeys("researcher-metrics"))
      assertEquals(LoadExportFiles.completenessTypeErrors(record), Vector.empty[String], line)
      CoreJson
        .decodeValue[ResearcherMetrics](LoadExportFiles.coreShape(record, keys))
        .fold(e => fail(s"$e in $line"), identity)
    }
    assertEquals(decoded.size.toLong, read("researcher-metrics").count())
    assert(decoded.forall(_.schemaVersion == ResearcherMetrics.SchemaVersion))
    // The fixture exports all three cases, so the codec saw each of them.
    assertEquals(
      decoded
        .groupBy(m => (m.degreeMeasuresComplete, m.structuralMeasuresComplete))
        .view
        .mapValues(_.size)
        .toMap,
      Map((false, false) -> 8, (true, false) -> 2, (true, true) -> (decoded.size - 10))
    )
  }

  test("an oversize team that enters no window is written as a violation, not dropped") {
    val violations = read("integrity-violations")
      .filter(col("code") === "UNEXPANDED_TEAM_OUTSIDE_WINDOWS")
      .collect()
      .toVector
    assertEquals(
      violations.map(_.getAs[String]("subjectId")),
      Vector(Upstream.workId("conf/big/U4"))
    )
    assert(violations.head.getAs[String]("detail").contains("no publication year"))
  }

  test("researcher profiles state which measures are incomplete, from the exclusion row only") {
    val profiles = read("semantic-summaries")
      .filter(col("documentType") === "researcher-profile" && col("windowStartYear") === 1936)
      .collect()
      .map(r => (r.getAs[String]("entityId"), r))
      .toMap
    val bo = profiles(built.researcher("Bo"))
    val boText = bo.getAs[String]("text")
    assert(boText.contains("Distinct coauthors: 0."), boText)
    assert(
      boText.contains(
        s"Incomplete measures: 1 work(s) in this window (works $u1) exceed the pair-expansion " +
          "limit of 3 authors, so their 3 coauthor occurrences are not coauthor edges; " +
          "distinctCoauthorCount, weightedDegree, componentId, componentSize, communityId, " +
          "coreness, bridgeScore are computed without them"
      ),
      boText
    )
    assert(bo.getAs[Seq[String]]("evidenceRefs").contains(u1), "the omitted work is evidence")
    assertEquals(bo.getAs[String]("summaryVersion"), "graph-summary-v2")
    val edText = profiles(built.researcher("Ed")).getAs[String]("text")
    assert(edText.contains("Incomplete measures: the connected component"), edText)
    assert(!edText.contains("distinctCoauthorCount"), "Ed's degree measures are complete")
    val fayText = profiles(built.researcher("Fay")).getAs[String]("text")
    assert(!fayText.contains("Incomplete measures"), fayText)
  }
}
