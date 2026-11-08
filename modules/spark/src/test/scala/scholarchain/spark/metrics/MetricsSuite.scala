package scholarchain.spark.metrics

import org.apache.spark.rdd.RDD
import scholarchain.core.ids.CoauthorPair
import scholarchain.core.model.{CoauthorEdge, MatchOutcome, TimeWindow}
import scholarchain.spark.SparkFixture
import scholarchain.spark.exports.ResearcherMetricsRow
import scholarchain.spark.fixtures.{CollaborationFixture, TestConfig, Upstream}
import scholarchain.spark.graph.CoauthorGraph

/**
 * Collaboration breadth and team-size statistics, and the per-window analytics assembled on top of
 * them, on the hand-checked collaboration fixture. Every expected number is the one derived on
 * paper in [[CollaborationFixture]].
 */
class MetricsSuite extends munit.FunSuite {
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(10, "min")

  private val spark = SparkFixture.spark
  private val cfg = TestConfig.config
  private val built = Upstream.build(CollaborationFixture.Specs)
  private val manifest = CollaborationFixture.sparkManifest(built, cfg.configHash)
  private val prov = CollaborationFixture.provenanceContext(
    built,
    manifest.runId,
    cfg.graph.policyVersion,
    cfg.spark.metricVersion,
    cfg.spark.summaryVersion
  )

  private def workResearchers: RDD[(String, String)] =
    spark.sparkContext.parallelize(
      CollaborationFixture.Specs.flatMap(s =>
        s.authors.map(p => (Upstream.workId(s.key), built.researcher(p)))
      ),
      2
    )

  private def workYears: RDD[(String, Int)] =
    spark.sparkContext.parallelize(
      CollaborationFixture.Specs.flatMap(s => s.year.map(y => (Upstream.workId(s.key), y))),
      2
    )

  /** The collaboration fixture has no team above the Hadoop pair-expansion limit. */
  private def noUnexpandedWorks: RDD[(String, Int)] = spark.sparkContext.emptyRDD[(String, Int)]

  private lazy val coauthor: CoauthorGraph.Result =
    CoauthorGraph.build(
      spark,
      spark.sparkContext.parallelize(built.pairs, 2),
      spark.sparkContext.parallelize(
        built.assignments
          .filter(_.decision == MatchOutcome.Accepted)
          .map(d => (d.sourceId, d.targetId)),
        2
      ),
      cfg,
      prov
    )

  private lazy val edges: RDD[CoauthorEdge] = coauthor.edges.cache()

  private def stats(window: TimeWindow): Map[String, TeamStats] =
    TeamStats
      .compute(workResearchers, workYears, window, cfg.graph.maxRepresentativeWorkIds, 2)
      .collect()
      .toMap

  // ---- job 3: every component of the collaboration measures stays visible -------------------

  test("publication count, coauthor occurrences, maximum team and its works (full window)") {
    val s = stats(CollaborationFixture.FullWindow)
    assertEquals(s.size, 8)
    val ada = s(built.researcher("Ada"))
    assertEquals(ada.publicationCount, 3L, "W1, W2, W7")
    assertEquals(ada.totalCoauthorOccurrences, 4L, "2 on W1, 1 on W2, 1 on W7")
    assertEquals(ada.maximumCoauthorsOnOnePaper, 2L)
    assertEquals(ada.maximumTeamWorkIds, Vector(Upstream.workId("conf/fix/W1")))
    val dan = s(built.researcher("Dan"))
    assertEquals(dan.publicationCount, 2L)
    assertEquals(dan.totalCoauthorOccurrences, 2L)
    assertEquals(dan.maximumCoauthorsOnOnePaper, 1L)
    assertEquals(
      dan.maximumTeamWorkIds,
      Vector(Upstream.workId("conf/fix/W3"), Upstream.workId("conf/fix/W4")),
      "both works reach Dan's maximum, so both are evidence"
    )
    val hana = s(built.researcher("Hana"))
    assertEquals(hana.publicationCount, 1L)
    assertEquals(hana.totalCoauthorOccurrences, 0L)
    assertEquals(hana.maximumCoauthorsOnOnePaper, 0L)
    assertEquals(hana.maximumTeamWorkIds, Vector(Upstream.workId("conf/fix/W6")))
  }

  test("team statistics are recomputed per window") {
    val early = stats(CollaborationFixture.EarlyWindow)
    assertEquals(early.size, 2, "only W7's two authors publish in 2003-2014")
    assertEquals(early(built.researcher("Ada")).publicationCount, 1L)
    assertEquals(early(built.researcher("Ada")).totalCoauthorOccurrences, 1L)
    val late = stats(CollaborationFixture.LateWindow)
    assertEquals(late.size, 8)
    assertEquals(late(built.researcher("Ada")).publicationCount, 2L, "W1 and W2")
    assertEquals(late(built.researcher("Ada")).totalCoauthorOccurrences, 3L)
  }

  // ---- jobs 3 to 8 assembled ------------------------------------------------------------------

  /** One analytics run per window, reused by the tests below: a window costs several seconds. */
  private val analysed =
    scala.collection.mutable.Map.empty[TimeWindow, WindowAnalytics.Outputs]

  private def analytics(window: TimeWindow): WindowAnalytics.Outputs =
    analysed.getOrElseUpdate(
      window,
      WindowAnalytics.run(
        spark,
        window,
        workResearchers,
        workYears,
        edges,
        noUnexpandedWorks,
        cfg,
        TestConfig.community,
        TestConfig.bridge,
        prov
      )
    )

  private def rowsOf(out: WindowAnalytics.Outputs): Map[String, ResearcherMetricsRow] =
    out.metrics.collect().map(r => (r.researcherId, r)).toMap

  test("researcher metrics keep P, C, T, A, M, W and the works behind M visible") {
    val out = analytics(CollaborationFixture.FullWindow)
    val rows = rowsOf(out)
    assertEquals(rows.size, 8)
    val ada = rows(built.researcher("Ada"))
    assertEquals(ada.publicationCount, 3L)
    assertEquals(ada.distinctCoauthorCount, 2L, "Ben and Cleo")
    assertEquals(ada.totalCoauthorOccurrences, 4L)
    assertEquals(ada.averageCoauthorsPerPaper, 4.0 / 3.0)
    assertEquals(ada.maximumCoauthorsOnOnePaper, 2L)
    assertEquals(ada.maximumTeamWorkIds, Seq(Upstream.workId("conf/fix/W1")))
    assertEquals(ada.weightedDegree, 4.0, "Ada-Ben 3 plus Ada-Cleo 1")
    assertEquals(ada.metricVersion, cfg.spark.metricVersion)
    assertEquals(ada.windowStartYear, 1936)
    assertEquals(ada.windowEndYear, 2026)
    assertEquals(ada.provenance.runId, manifest.runId)
    assertEquals(ada.graphPolicyVersion, cfg.graph.policyVersion)

    assertEquals(rows(built.researcher("Cleo")).distinctCoauthorCount, 3L)
    assertEquals(rows(built.researcher("Cleo")).weightedDegree, 3.0)
    assertEquals(rows(built.researcher("Eve")).distinctCoauthorCount, 3L)
    assertEquals(rows(built.researcher("Finn")).weightedDegree, 2.0)
    val hana = rows(built.researcher("Hana"))
    assertEquals(hana.distinctCoauthorCount, 0L)
    assertEquals(hana.weightedDegree, 0.0)
    assertEquals(hana.averageCoauthorsPerPaper, 0.0)
  }

  test("components: one component of seven researchers plus one singleton") {
    val out = analytics(CollaborationFixture.FullWindow)
    val rows = rowsOf(out)
    val components = out.components.collect().toVector
    assertEquals(components.size, 2)
    assertEquals(components.map(_.size).sorted.toVector, Vector(1L, 7L))
    val largest = components.filter(_.isLargest)
    assertEquals(largest.size, 1)
    assertEquals(largest.head.size, 7L)
    assertEquals(largest.head.fractionOfResearchers, 7.0 / 8.0)
    assert(components.forall(_.converged))
    assertEquals(rows(built.researcher("Ada")).componentSize, 7L)
    assertEquals(rows(built.researcher("Hana")).componentSize, 1L)
    assertEquals(
      Vector("Ada", "Ben", "Cleo", "Dan", "Eve", "Finn", "Gus")
        .map(p => rows(built.researcher(p)).componentId)
        .distinct
        .size,
      1
    )
    assert(
      rows(built.researcher("Hana")).componentId != rows(built.researcher("Ada")).componentId
    )
    assertEquals(out.report.components, 2L)
    assertEquals(out.report.singletonResearchers, 1L)
    assertEquals(out.report.largestComponentSize, 7L)
  }

  test("k-core, community membership and the selected bridge measure reach the metric rows") {
    val out = analytics(CollaborationFixture.FullWindow)
    val rows = rowsOf(out)
    Vector("Ada", "Ben", "Cleo", "Dan", "Eve", "Finn", "Gus").foreach { person =>
      assertEquals(rows(built.researcher(person)).coreness, Some(2))
    }
    assertEquals(rows(built.researcher("Hana")).coreness, Some(0))
    rows.values.foreach { row =>
      assert(row.communityId.isDefined, "every researcher in the window has a community")
      assert(row.communitySize.exists(_ >= 1L))
      assertEquals(row.bridgeMetricName, Some(TestConfig.bridge.name))
      assert(row.bridgeScore.isDefined)
    }
    val communities = out.communities.collect().toVector
    assertEquals(communities.map(_.size).sum, 8L, "every researcher is in exactly one community")
    assert(communities.forall(_.algorithmName == TestConfig.community.name))
    assert(communities.forall(_.limitations.contains("label propagation")))
    val bridges = out.bridges.collect().toVector
    val measures = bridges.map(_.measureName).distinct.sorted
    assertEquals(
      measures,
      Vector("approximate-betweenness", "cross-community-degree"),
      "both documented measures are written"
    )
    assert(bridges.filter(_.isSelectedMeasure).forall(_.measureName == TestConfig.bridge.name))
    assert(bridges.forall(_.limitations.nonEmpty), "every bridge row states its limitations")
  }

  test("bounded path evidence between benchmark pairs, with per-hop edge evidence") {
    val out = analytics(CollaborationFixture.FullWindow)
    val paths = out.paths.collect().toVector
    assert(paths.nonEmpty)
    val found = paths.filter(_.status == "FOUND")
    assert(found.nonEmpty, "the fixture has reachable benchmark pairs")
    found.foreach { p =>
      assertEquals(p.researcherPath.size, p.hopCount + 1)
      assertEquals(p.edgeIds.size, p.hopCount)
      assertEquals(p.jointPublicationCounts.size, p.hopCount)
      assertEquals(p.maxDepth, cfg.spark.paths.maxDepth)
      assertEquals(p.windowStartYear, 1936)
      assert(p.pathId.contains("1936-2026"))
    }
    val different = paths.filter(_.status == "DIFFERENT_COMPONENT")
    assert(
      different.forall(p => p.hopCount == -1 && p.researcherPath.isEmpty),
      "an unreachable pair carries no fabricated path"
    )
    assertEquals(out.report.pathQueries, paths.size.toLong)
    val distances = out.distances.collect().toVector
    assertEquals(distances.size, 1, "only the component of seven researchers has two members")
    val estimate = distances.head
    // The configured bound is 8 roots per component, but this component holds 7 researchers, so
    // the sample can only have drawn 7 and the row must say 7. All 42 ordered pairs are reached.
    assertEquals(estimate.rootsRequestedPerComponent, cfg.spark.distanceEstimate.sampleRoots)
    assertEquals(estimate.componentSize, 7L)
    assertEquals(estimate.sampledRoots, 7)
    assert(
      estimate.sampledRoots <= estimate.componentSize.toInt,
      "a sample cannot be larger than the component it was drawn from"
    )
    assertEquals(estimate.reachedPairs, 42L)
    assertEquals(estimate.meanDistance, 92.0 / 42.0)
    assertEquals(estimate.effectiveDiameter, 4)
    assertEquals(estimate.seed, cfg.spark.distanceEstimate.seed)
    assert(estimate.limitations.contains("sampled-root estimate"))
    assert(estimate.limitations.contains("actually drawn"))
  }

  test("every window's metrics are closed over that window's graph vertices") {
    Vector(
      CollaborationFixture.FullWindow,
      CollaborationFixture.EarlyWindow,
      CollaborationFixture.LateWindow
    ).foreach { w =>
      val out = analytics(w)
      val rows = out.metrics.collect().toVector
      assertEquals(
        rows.size.toLong,
        out.report.researchers,
        s"window $w has ${out.report.researchers} graph vertices and ${rows.size} metric rows"
      )
      assertEquals(out.report.metricsRows, rows.size.toLong)
      assertEquals(out.report.researchersWithoutMetricRow, 0L)
      assertEquals(out.report.coauthorEdgesExcluded, 0L)
      assertEquals(out.report.researchersWithEdgesButNoPublication, 0L)
      // Component sizes count exactly the researchers that have a metric row.
      val sizes = rows.groupBy(_.componentId).map { case (id, members) =>
        (id, members.size.toLong)
      }
      rows.foreach(r => assertEquals(sizes(r.componentId), r.componentSize))
      assertEquals(
        out.components.collect().map(_.size).sum,
        rows.size.toLong,
        "the component table partitions exactly the researchers with metric rows"
      )
    }
  }

  test("an edge endpoint without a publication in the window is excluded and named") {
    // One edge of the window carries a researcher who has no resolved publication in it: the
    // upstream pair candidate exists, the authorship record does not. The window graph stays
    // closed over the researchers with an in-window publication, and the exclusion is written.
    val ghost = built.researcher("Hana")
    val (pairA, pairB) = CoauthorPair
      .canonical(built.researcher("Ada"), ghost)
      .getOrElse(fail("the fixture pair is not canonicalizable"))
    val extra = CoauthorGraph
      .buildEdge(
        CollaborationFixture.EarlyWindow.startYear,
        CollaborationFixture.EarlyWindow.endYear,
        pairA,
        pairB,
        1L,
        2008,
        2008,
        Vector(Upstream.workId("conf/fix/W7")),
        cfg.graph.policyVersion,
        prov
      )
      .fold(v => fail(s"invalid fixture edge: $v"), _._1)
    val withGhost = edges.union(spark.sparkContext.parallelize(Vector(extra), 1))
    val out = WindowAnalytics.run(
      spark,
      CollaborationFixture.EarlyWindow,
      workResearchers,
      workYears,
      withGhost,
      noUnexpandedWorks,
      cfg,
      TestConfig.community,
      TestConfig.bridge,
      prov
    )
    val rows = out.metrics.collect().toVector
    assertEquals(rows.size, 2, "Hana publishes nothing in 2003-2014, so she is not a vertex")
    assertEquals(out.report.researchers, 2L)
    assertEquals(out.report.coauthorEdges, 1L, "the Ada-Hana edge is excluded from the graph")
    assertEquals(out.report.coauthorEdgesExcluded, 1L)
    assertEquals(out.report.researchersWithEdgesButNoPublication, 1L)
    assertEquals(rows.find(_.researcherId == ghost), None)
    val excluded = out.violations
      .collect()
      .toVector
      .filter(_.code == "EDGE_WITHOUT_PUBLICATION")
    assertEquals(excluded.map(_.subjectId), Vector(ghost))
    assert(excluded.head.detail.contains("1 coauthor edge(s)"), excluded.head.detail)
    assertEquals(excluded.head.windowStartYear, Some(2003))
    assertEquals(rows.map(_.componentSize).toSet, Set(2L), "Ada and Ben are still a component")
  }

  test("an early window recomputes every measure over its own edges only") {
    val out = analytics(CollaborationFixture.EarlyWindow)
    val rows = rowsOf(out)
    assertEquals(rows.size, 2)
    val ada = rows(built.researcher("Ada"))
    assertEquals(ada.publicationCount, 1L)
    assertEquals(ada.distinctCoauthorCount, 1L)
    assertEquals(ada.weightedDegree, 1.0)
    assertEquals(ada.componentSize, 2L)
    assertEquals(ada.coreness, Some(1))
    assertEquals(out.report.coauthorEdges, 1L)
    assertEquals(out.report.components, 1L)
    assertEquals(out.report.windowStartYear, 2003)
    assertEquals(out.report.windowEndYear, 2014)
  }

  test("metric distributions are reported per window") {
    val out = analytics(CollaborationFixture.LateWindow)
    val byName = out.report.distributions.map(d => (d.name, d)).toMap
    assertEquals(byName("distinctCoauthorCount").count, 8L)
    assertEquals(byName("distinctCoauthorCount").max, 3.0)
    assertEquals(byName("distinctCoauthorCount").min, 0.0)
    assertEquals(byName("publicationCount").count, 8L)
    assert(byName("weightedDegree").mean > 0.0)
    assert(byName("coreness").count > 0L)
    assert(byName("distinctCoauthorCount").buckets.nonEmpty)
  }
}
