package scholarchain.spark.graph

import scholarchain.core.model.{CoauthorPairCandidate, MatchOutcome}
import scholarchain.spark.SparkFixture
import scholarchain.spark.fixtures.{CollaborationFixture, TestConfig, Upstream}

/**
 * The pair law and the weighted temporal graph, on the hand-checked collaboration fixture.
 *
 * Expected values come from the table in [[CollaborationFixture]], derived on paper.
 */
class CoauthorGraphSuite extends munit.FunSuite {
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

  private def resolutionPairs: Vector[(String, String)] =
    built.assignments
      .filter(_.decision == MatchOutcome.Accepted)
      .map(d => (d.sourceId, d.targetId))

  private def run(
      pairs: Vector[CoauthorPairCandidate],
      resolution: Vector[(String, String)] = resolutionPairs
  ): CoauthorGraph.Result =
    CoauthorGraph.build(
      spark,
      spark.sparkContext.parallelize(pairs, 2),
      spark.sparkContext.parallelize(resolution, 2),
      cfg,
      prov
    )

  private def edgeOf(result: CoauthorGraph.Result, a: String, b: String, startYear: Int) = {
    val (x, y) =
      if (scholarchain.core.ids.IdOrdering.compare(a, b) <= 0) (a, b) else (b, a)
    result.edges
      .filter(e =>
        e.researcherA == x && e.researcherB == y && e.windowStartYear == startYear
      )
      .collect()
      .toVector
  }

  test("pair weights, first and last collaboration year, and canonical pair order") {
    val result = run(built.pairs)
    val full = result.edges.filter(_.windowStartYear == 1936).collect().toVector
    assertEquals(full.size, 8, "eight coauthor pairs in the full window")
    full.foreach { e =>
      assert(
        scholarchain.core.ids.IdOrdering.compare(e.researcherA, e.researcherB) < 0,
        "every pair is stored in canonical order"
      )
      assert(e.representativeWorkIds == e.representativeWorkIds.distinct.sorted)
      assert(e.representativeWorkIds.size <= cfg.graph.maxRepresentativeWorkIds)
      assert(e.supportingWorkIdsRef.exists(_.contains("supporting-work-ids")))
      assertEquals(e.provenance.runId, manifest.runId)
      assertEquals(e.policyVersion, cfg.graph.policyVersion)
    }
    val adaBen = edgeOf(result, built.researcher("Ada"), built.researcher("Ben"), 1936)
    assertEquals(adaBen.size, 1)
    assertEquals(adaBen.head.jointPublicationCount, 3L)
    assertEquals(adaBen.head.firstCollaborationYear, 2008)
    assertEquals(adaBen.head.lastCollaborationYear, 2017)
    assertEquals(adaBen.head.representativeWorkIds.size, 3)
    val cleoDan = edgeOf(result, built.researcher("Cleo"), built.researcher("Dan"), 1936)
    assertEquals(cleoDan.head.jointPublicationCount, 1L)
    assertEquals(cleoDan.head.firstCollaborationYear, 2018)
  }

  test("configured windows select the edges and recompute the weights") {
    val result = run(built.pairs)
    val early = result.edges.filter(_.windowStartYear == 2003).collect().toVector
    assertEquals(early.size, 1, "only W7 (2008) falls in 2003-2014")
    assertEquals(early.head.jointPublicationCount, 1L)
    assertEquals(early.head.firstCollaborationYear, 2008)
    assertEquals(early.head.lastCollaborationYear, 2008)
    val late = result.edges.filter(_.windowStartYear == 2015).collect().toVector
    assertEquals(late.size, 8)
    val adaBenLate = edgeOf(result, built.researcher("Ada"), built.researcher("Ben"), 2015)
    assertEquals(adaBenLate.head.jointPublicationCount, 2L, "W1 and W2 only")
    assertEquals(result.edges.count(), 17L, "8 + 1 + 8 window edges")
    assertEquals(result.graphEdges.count(), 17L, "one COAUTHORED_WITH graph edge per window edge")
    // Supporting rows: one per (window, pair, work).
    assertEquals(result.supporting.count(), 20L)
    assertEquals(result.violations.count(), 0L)
  }

  test("duplicate pair rows are aggregated, not counted twice") {
    val duplicated = built.pairs ++ built.pairs
    val result = run(duplicated)
    val adaBen = edgeOf(result, built.researcher("Ada"), built.researcher("Ben"), 1936)
    assertEquals(adaBen.head.jointPublicationCount, 3L, "the same work supports a pair once")
    assertEquals(result.edges.filter(_.windowStartYear == 1936).count(), 8L)
  }

  test("a self-pair created by identity resolution is dropped and written") {
    // Resolve Ada's and Ben's mentions onto one researcher: every Ada-Ben pair becomes a self-pair.
    val merged = built.researcher("Ada")
    val resolution = resolutionPairs.map { case (mention, researcher) =>
      if (researcher == built.researcher("Ben")) (mention, merged) else (mention, researcher)
    }
    val result = run(built.pairs, resolution)
    val violations = result.violations.collect().toVector
    val selfPairs = violations.filter(_.code == IntegrityCode.PairSelfAfterResolution)
    assertEquals(selfPairs.size, 3, "W1, W2 and W7 each produce one self-pair")
    assert(selfPairs.forall(_.detail.contains(merged)))
    val full = result.edges.filter(_.windowStartYear == 1936).collect().toVector
    assertEquals(full.size, 6, "the three Ada-Ben pair rows are gone, Ada-Cleo and Ben-Cleo merge")
    assert(
      full.forall(e => e.researcherA != e.researcherB),
      "no self-pair survives into the graph"
    )
  }

  test("an unresolved mention excludes its pairs and is written as a violation") {
    val cleo = built.researcher("Cleo")
    val resolution = resolutionPairs.filterNot { case (_, researcher) => researcher == cleo }
    val result = run(built.pairs, resolution)
    val violations = result.violations.collect().toVector
    val unresolved = violations.filter(_.code == IntegrityCode.PairUnresolvedMention)
    assertEquals(unresolved.size, 3, "Cleo appears in three pairs (W1 twice, W3 once)")
    val full = result.edges.filter(_.windowStartYear == 1936).collect().toVector
    assertEquals(full.size, 5, "the three pairs touching Cleo are excluded")
  }

  test("a pair without a year, and a pair outside every window, are written as violations") {
    val noYear = built.pairs.head.copy(year = None)
    val ancient = built.pairs.head.copy(year = Some(1900))
    val result = run(Vector(noYear, ancient))
    val codes = result.violations.collect().toVector.map(_.code).toSet
    assert(codes.contains(IntegrityCode.PairMissingYear), codes.toString)
    assert(codes.contains(IntegrityCode.PairOutsideWindows), codes.toString)
    assertEquals(result.edges.count(), 0L)
  }

  test("the supporting-work reference names the window and the edge") {
    val result = run(built.pairs)
    val edge = result.edges.filter(_.windowStartYear == 2015).collect().head
    val reference = edge.supportingWorkIdsRef.getOrElse("")
    assert(reference.contains("windowStartYear=2015"), reference)
    assert(reference.contains("windowEndYear=2026"), reference)
    assert(reference.contains(edge.edgeId), reference)
  }
}
