package scholarchain.rag.render

import scholarchain.rag.RagFixtures
import scholarchain.rag.RagFixtures.r

class GraphRenderInputsSuite extends munit.FunSuite {
  private val assembled = GraphRenderInputs.assemble(RagFixtures.records)

  test("one input per metrics row, community, found path, work, topic and institution") {
    assertEquals(assembled.problems, Vector.empty)
    assertEquals(assembled.count(_.isInstanceOf[ResearcherProfileInput]), 8)
    assertEquals(assembled.count(_.isInstanceOf[CommunityProfileInput]), 4)
    assertEquals(assembled.count(_.isInstanceOf[CollaborationPathInput]), 2)
    assertEquals(assembled.count(_.isInstanceOf[WorkSummaryInput]), 14)
    assertEquals(assembled.count(_.isInstanceOf[TopicSummaryInput]), 8)
    assertEquals(assembled.count(_.isInstanceOf[InstitutionSummaryInput]), 4)
  }

  test("a researcher input names coauthors, topics, works and provenance, but no metric value") {
    val alice = assembled.inputs.collect {
      case i: ResearcherProfileInput if i.researcherId == r("alice").id => i
    }.head
    assertEquals(alice.coauthors.map(_.name).sorted, Vector("Bruno Okafor", "Carmen Diaz"))
    assertEquals(alice.institutions.map(_.name), Vector("Institute for Quantum Computing"))
    assertEquals(alice.works.size, 3)
    assertEquals(alice.communityId, Some("comm-quantum-2015-2026"))
    assert(alice.provenance.sourceRecordIds.contains(r("alice").id))
    assert(alice.provenance.sourceRecordIds.exists(_.startsWith("metric-")))
    // The input type itself has no field for a count, size, score or rank.
    val fieldNames = alice.productElementNames.toSet
    assert(
      !fieldNames.exists(n => n.toLowerCase.matches(".*(count|size|score|degree|rank|core).*")),
      fieldNames
    )
  }

  test("paths are reconstructed from Spark's edge references, from the smaller endpoint") {
    val p = assembled.inputs.collect {
      case i: CollaborationPathInput if i.pathId == RagFixtures.PathBrunoToCarmen => i
    }.head
    val ids = p.researchers.map(_.id)
    assertEquals(ids.toSet, Set(r("bruno").id, r("alice").id, r("carmen").id))
    assertEquals(ids(1), r("alice").id, "Alice is the middle of Bruno - Alice - Carmen")
    assert(scholarchain.core.ids.IdOrdering.compare(ids.head, ids.last) < 0)
    assertEquals(p.hops.map(_.supportingWork.map(_.workId)).flatten.size, 2)
  }

  test("a path whose edges are missing or do not chain is reported, not rendered") {
    val bad = RagFixtures.pathSummary("path-bad", Vector("alice", "carmen", "esther"))
    val missing = RagFixtures.records.copy(
      coauthorEdges = RagFixtures.records.coauthorEdges.filterNot(_ ==
        RagFixtures.edgeBetween("carmen", "esther")),
      pathSummaries = Vector(bad)
    )
    assertEquals(GraphRenderInputs.assemble(missing).problems.map(_._1), Vector("path-bad"))
    val e1 = RagFixtures.edgeBetween("alice", "bruno")
    val e2 = RagFixtures.edgeBetween("carmen", "dmitri")
    assert(GraphRenderInputs.chain(Vector(e1, e2)).isLeft, "two disjoint edges are not one path")
  }

  test("assembly is deterministic regardless of record order") {
    val shuffled = RagFixtures.records.copy(
      nodes = RagFixtures.records.nodes.reverse,
      edges = RagFixtures.records.edges.reverse,
      coauthorEdges = RagFixtures.records.coauthorEdges.reverse,
      metrics = RagFixtures.records.metrics.reverse
    )
    val a = assembled.inputs.map(Templates.render(_).toOption.get.text.text)
    val b =
      GraphRenderInputs.assemble(shuffled).inputs.map(Templates.render(_).toOption.get.text.text)
    assertEquals(b, a)
  }
}
