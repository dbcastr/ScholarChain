package scholarchain.spark.graph

import org.apache.spark.HashPartitioner
import scholarchain.core.ids.{CoauthorEdgeId, GraphEdgeId, IdOrdering}
import scholarchain.core.model.{CoauthorPairCandidate, GraphEdgeType, MatchOutcome}
import scholarchain.core.validation.Validator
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

  test("two windows sharing their representative works mint two graph-edge IDs") {
    // W3 (2018, Cleo and Dan) lies in both 1936-2026 and 2015-2026, so the Cleo-Dan edge of each
    // window has the same endpoints, policy and representative works, and differs only in its
    // window. A graph-edge ID over the representative works alone collided here.
    val w3 = Upstream.workId("conf/fix/W3")
    val result = run(built.pairs.filter(_.workId == w3))
    val coauthorEdges = result.edges.collect().toVector.sortBy(_.windowStartYear)
    assertEquals(
      coauthorEdges.map(e => (e.windowStartYear, e.windowEndYear)),
      Vector((1936, 2026), (2015, 2026))
    )
    assertEquals(
      coauthorEdges.map(_.representativeWorkIds).distinct,
      Vector(Vector(w3)),
      "precondition: both windows have the same representative works"
    )
    val graphEdges = result.graphEdges.collect().toVector
    assertEquals(graphEdges.size, 2)
    assertEquals(
      graphEdges.map(_.edgeId).distinct.size,
      2,
      s"one graph-edge ID per window edge: ${graphEdges.map(_.edgeId)}"
    )
    graphEdges.foreach { g =>
      val coauthorId = g.properties("coauthorEdgeId")
      val window = coauthorEdges.find(_.edgeId == coauthorId).getOrElse(fail(coauthorId))
      assertEquals(g.properties("windowStartYear"), window.windowStartYear.toString)
      assertEquals(
        g.sourceEvidence,
        IdOrdering.canonicalSet(Vector(w3, coauthorId)),
        "the evidence is the representative works plus the window-scoped coauthor edge ID"
      )
      assertEquals(
        GraphEdgeId.of(
          GraphEdgeType.CoauthoredWith,
          g.fromId,
          g.toId,
          g.policyVersion,
          g.sourceEvidence
        ),
        Right(g.edgeId),
        "the ID is the unchanged core formula"
      )
      assert(Validator.validate(g).isEmpty, Validator.validate(g).toString)
    }
    GraphInvariants.requireUniqueEdgeIds(result.graphEdges, new HashPartitioner(2))
  }

  test("graph-edge IDs are unique across the whole graph, and a collision fails the run") {
    val result = run(built.pairs)
    val ids = result.graphEdges.map(_.edgeId).collect().toVector
    assertEquals(ids.size, 17)
    assertEquals(ids.distinct.size, 17, "17 window edges, 17 distinct graph-edge IDs")
    GraphInvariants.requireUniqueEdgeIds(result.graphEdges, new HashPartitioner(2))
    // An exact duplicate row and a different row under one ID are both refused.
    val first = result.graphEdges.collect().minBy(_.edgeId)
    val planted = result.graphEdges.union(
      spark.sparkContext.parallelize(
        Vector(first, first.copy(properties = first.properties + ("note" -> "different"))),
        1
      )
    )
    val failure = intercept[RunInvariantFailure](
      GraphInvariants.requireUniqueEdgeIds(planted, new HashPartitioner(2))
    )
    assertEquals(failure.code, IntegrityCode.GraphEdgeIdCollision)
    assert(failure.detail.startsWith("1 graph-edge ID(s)"), failure.detail)
    assert(failure.detail.contains(s"${first.edgeId} x3"), failure.detail)
  }

  test("the configured graph policy label is an input to every coauthor and graph edge ID") {
    // The committed configuration runs the v2 rules (window-scoped graph-edge evidence). The same
    // input under the previous label must mint different identities: one label names one set of
    // ID rules, so a v2 edge can never be mistaken for a v1 edge with the same endpoints.
    val previous = "coauthor-graph-v1"
    assertEquals(cfg.graph.policyVersion, "coauthor-graph-v2", "the committed configuration")
    def runUnder(label: String) = {
      val labelled = cfg.copy(graph = cfg.graph.copy(policyVersion = label))
      val labelledProv = prov.copy(graphPolicyVersion = label)
      val result = CoauthorGraph.build(
        spark,
        spark.sparkContext.parallelize(built.pairs, 2),
        spark.sparkContext.parallelize(resolutionPairs, 2),
        labelled,
        labelledProv
      )
      val edges = result.edges.collect().toVector
      val graphEdges = result.graphEdges.collect().toVector
      edges.foreach { e =>
        assertEquals(e.policyVersion, label)
        assertEquals(e.provenance.producerVersion, label)
        assertEquals(
          CoauthorEdgeId.of(
            e.researcherA,
            e.researcherB,
            e.windowStartYear,
            e.windowEndYear,
            label
          ),
          Right(e.edgeId),
          "the coauthor edge ID is the core formula over the configured label"
        )
      }
      graphEdges.foreach { g =>
        assertEquals(g.policyVersion, label)
        assertEquals(g.provenance.producerVersion, label)
        assertEquals(
          GraphEdgeId.of(g.edgeType, g.fromId, g.toId, label, g.sourceEvidence),
          Right(g.edgeId),
          "the graph edge ID is the core formula over the configured label"
        )
        assert(g.sourceEvidence.contains(g.properties("coauthorEdgeId")), g.sourceEvidence.toString)
      }
      def key(a: String, b: String, start: String, end: String) = (a, b, start, end)
      (
        edges.map(e =>
          key(e.researcherA, e.researcherB, e.windowStartYear.toString, e.windowEndYear.toString) ->
            e
        ).toMap,
        graphEdges.map(g =>
          key(g.fromId, g.toId, g.properties("windowStartYear"), g.properties("windowEndYear")) ->
            g
        ).toMap
      )
    }
    val (v1Edges, v1Graph) = runUnder(previous)
    val (v2Edges, v2Graph) = runUnder(cfg.graph.policyVersion)
    assertEquals(v1Edges.size, 17)
    assertEquals(v1Edges.keySet, v2Edges.keySet, "the same window edges under both labels")
    assertEquals(v1Graph.keySet, v2Graph.keySet)
    assertEquals(v2Graph.keySet, v2Edges.keySet)
    v2Edges.foreach { case (k, v2) =>
      val v1 = v1Edges(k)
      assertEquals(v1.jointPublicationCount, v2.jointPublicationCount, "weights are label-free")
      assertEquals(v1.representativeWorkIds, v2.representativeWorkIds)
      assertNotEquals(v1.edgeId, v2.edgeId, s"coauthor edge $k")
      assertNotEquals(v1Graph(k).edgeId, v2Graph(k).edgeId, s"graph edge $k")
    }
    assert(
      v1Edges.values.map(_.edgeId).toSet.intersect(v2Edges.values.map(_.edgeId).toSet).isEmpty,
      "no coauthor edge ID is shared between the two labels"
    )
    assert(
      v1Graph.values.map(_.edgeId).toSet.intersect(v2Graph.values.map(_.edgeId).toSet).isEmpty,
      "no graph edge ID is shared between the two labels"
    )
  }
}
