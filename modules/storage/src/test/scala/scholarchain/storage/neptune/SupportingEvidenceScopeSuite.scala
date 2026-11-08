package scholarchain.storage.neptune

import scholarchain.core.ids.{CoauthorEdgeId, IdOrdering}
import scholarchain.core.model.{GraphEdgeType, TimeWindow}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.RejectCode
import scholarchain.storage.rows.{SourceRow, SparkExportRows}

/**
 * A supporting-work row backs a COAUTHORED_WITH edge only when it names that edge's collaboration:
 * the same researcher pair, window, run, and an edge ID that is the core CoauthorEdgeId of the
 * row's own pair and window under the edge's graph policy. Matching the edge ID alone is not
 * enough. A mismatching row is CONTRACT_VIOLATION and never counts as evidence; the edge is then
 * judged on its consistent rows and is MISSING_EVIDENCE when they do not account for it.
 */
class SupportingEvidenceScopeSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val SupportDataset = "supporting-work-ids"
  private val CoauthorDataset = "coauthor-edges"

  private def input(
      supporting: Vector[ujson.Value],
      edges: Vector[ujson.Value] = Vector(authored, resolves).map(edgeRow),
      coauthors: Vector[ujson.Value] = coauthorEdges.map(coauthorRow),
      mode: CoauthorSource = CoauthorSource.CoauthorEdges
  ) = NeptunePlanInput(
    GraphRun,
    sparkRunDir,
    source("graph-nodes", allNodes.map(nodeRow)),
    source("graph-edges", edges),
    source(CoauthorDataset, coauthors),
    source(SupportDataset, supporting),
    mode,
    1000,
    1000
  )

  private def plan(in: NeptunePlanInput): NeptuneLoadPlan =
    NeptuneLoadPlanner.plan(in).fold(e => fail(e), identity)

  private def loadedCoauthorIds(p: NeptuneLoadPlan): Set[String] =
    p.relationshipFiles.filter(_.path.startsWith("relationships/COAUTHORED_WITH")).flatMap { f =>
      val rows = OpenCypherCsv.parse(f.content)
      val id = rows.head.indexOf(":ID")
      rows.tail.map(_(id))
    }.toSet

  private def rejectsOf(p: NeptuneLoadPlan, dataset: String, key: String) =
    p.rejects.filter(r => r.dataset == dataset && r.recordKey == key)

  private def canonical(a: String, b: String): (String, String) =
    if (IdOrdering.compare(a, b) < 0) (a, b) else (b, a)

  /** e23's supporting row (w(4), 2021) with fields overridden; the edge ID stays e23's. */
  private def e23Row(overrides: (String, ujson.Value)*): ujson.Obj = {
    val o = ujson.copy(supportingRow(e23, w(4), 2021)).asInstanceOf[ujson.Obj]
    overrides.foreach { case (k, v) => o(k) = v }
    o
  }

  private val othersRows: Vector[ujson.Value] =
    supportingRows.filterNot(_("edgeId").str == e23.edgeId)

  private def assertOnlyE23Refused(p: NeptuneLoadPlan, rowDetail: String): Unit = {
    assertEquals(loadedCoauthorIds(p), Set(e01.edgeId, e12.edgeId, e34.edgeId))
    val edge = rejectsOf(p, CoauthorDataset, e23.edgeId)
    assertEquals(edge.map(_.codes), Vector(Vector(RejectCode.MissingEvidence)), p.rejects.toString)
    assert(edge.head.detail.contains("no supporting-work rows"), edge.head.detail)
    val row = rejectsOf(p, SupportDataset, e23.edgeId)
    assertEquals(row.map(_.codes), Vector(Vector(RejectCode.ContractViolation)), p.rejects.toString)
    assert(row.head.detail.contains(rowDetail), row.head.detail)
    assertEquals(row.head.runId, Some(GraphRun))
    assertEquals(p.rejects.size, 2, p.rejects.toString)
    assertEquals(p.stats.rejected, 2)
  }

  test("rows that carry the edge's ID but name another researcher pair are refused") {
    val (x, y) = canonical(r(2), r(4))
    val p = plan(input(othersRows :+ e23Row("researcherA" -> x, "researcherB" -> y)))
    assertOnlyE23Refused(p, "is not the edge's pair")
  }

  test("rows that carry the edge's ID but name another window are refused") {
    // 2021 lies inside both 2015-2026 and 2020-2026, so the row itself is well-formed.
    val p = plan(input(othersRows :+ e23Row("windowStartYear" -> 2020)))
    assertOnlyE23Refused(p, "window 2020-2026 is not the edge's window 2015-2026")
  }

  test("one mismatched row of a two-work edge leaves it short of evidence") {
    val (x, y) = canonical(r(0), r(3))
    val forged = ujson.copy(supportingRow(e01, w(2), 2018)).asInstanceOf[ujson.Obj]
    forged("researcherA") = x
    forged("researcherB") = y
    val rows = supportingRows.filterNot(r => r("workId").str == w(2)) :+ forged
    val p = plan(input(rows))
    assert(!loadedCoauthorIds(p).contains(e01.edgeId))
    val edge = rejectsOf(p, CoauthorDataset, e01.edgeId)
    assertEquals(edge.map(_.codes), Vector(Vector(RejectCode.MissingEvidence)))
    assert(edge.head.detail.contains("jointPublicationCount 2 != 1"), edge.head.detail)
    assertEquals(
      rejectsOf(p, SupportDataset, e01.edgeId).map(_.codes),
      Vector(Vector(RejectCode.ContractViolation))
    )
  }

  test("a stray mismatched row is refused visibly even when the edge's own rows are complete") {
    val (x, y) = canonical(r(2), r(4))
    val stray = e23Row("researcherA" -> x, "researcherB" -> y, "workId" -> w(5))
    val p = plan(input(supportingRows :+ stray))
    assertEquals(loadedCoauthorIds(p), coauthorEdges.map(_.edgeId).toSet)
    assertEquals(
      p.rejects.map(r => (r.dataset, r.recordKey, r.codes)),
      Vector((SupportDataset, e23.edgeId, Vector(RejectCode.ContractViolation)))
    )
  }

  test("two rows that give one supporting work different years are CONFLICTING_DUPLICATE") {
    val rows = supportingRows :+ supportingRow(e01, w(1), 2017)
    val p = plan(input(rows))
    assert(!loadedCoauthorIds(p).contains(e01.edgeId))
    assertEquals(
      rejectsOf(p, SupportDataset, e01.edgeId).map(_.codes),
      Vector.fill(2)(Vector(RejectCode.ConflictingDuplicate))
    )
    val edge = rejectsOf(p, CoauthorDataset, e01.edgeId)
    assertEquals(edge.map(_.codes), Vector(Vector(RejectCode.MissingEvidence)))
    assert(edge.head.detail.contains("jointPublicationCount 2 != 1"), edge.head.detail)
  }

  test("first and last collaboration years must be the supporting-work years") {
    // e01 claims 2016-2018; its rows say 2016 and 2017 (both inside the window).
    val rows = supportingRows.map { r =>
      if (r("workId").str == w(2)) supportingRow(e01, w(2), 2017) else r
    }
    val p = plan(input(rows))
    val edge = rejectsOf(p, CoauthorDataset, e01.edgeId)
    assertEquals(edge.map(_.codes), Vector(Vector(RejectCode.MissingEvidence)))
    assert(
      edge.head.detail.contains("collaboration years 2016-2018 != supporting-work years 2016-2017"),
      edge.head.detail
    )
    assertEquals(loadedCoauthorIds(p), Set(e12.edgeId, e23.edgeId, e34.edgeId))
  }

  test("the refusals do not depend on row order: same rejects and plan hash") {
    val (x, y) = canonical(r(2), r(4))
    val rows = supportingRows :+ e23Row("researcherA" -> x, "researcherB" -> y, "workId" -> w(5))
    val a = plan(input(rows))
    val b = plan(input(rows.reverse, coauthors = coauthorEdges.reverse.map(coauthorRow)))
    assertEquals(b.planHash, a.planHash)
    assertEquals(b.rejects, a.rejects)
  }

  test("graph-edges mode: a coauthorEdgeId that is not the edge's own collaboration is refused") {
    // An r0-r1 graph edge that points at e12's (r1-r2) evidence list and copies its counts.
    val props = Map(
      "jointPublicationCount" -> "1",
      "firstCollaborationYear" -> "2019",
      "lastCollaborationYear" -> "2019",
      "windowStartYear" -> "2015",
      "windowEndYear" -> "2026",
      "coauthorEdgeId" -> e12.edgeId
    )
    val borrowed =
      edge(
        GraphEdgeType.CoauthoredWith,
        e01.researcherA,
        e01.researcherB,
        Vector(w(3), e12.edgeId),
        props
      )
        .copy(provenance = e01.provenance)
    val p = plan(input(
      supportingRows,
      edges = Vector(edgeRow(borrowed)),
      coauthors = Vector.empty,
      mode = CoauthorSource.GraphEdges
    ))
    assertEquals(loadedCoauthorIds(p), Set.empty[String])
    assertEquals(
      p.rejects.map(r => (r.recordKey, r.codes)),
      Vector(borrowed.edgeId -> Vector(RejectCode.MissingEvidence))
    )
    assert(p.rejects.head.detail.contains("is not the coauthor edge ID"), p.rejects.head.detail)
    assert(NeptuneLoadPlanner.graphEdgeCoauthorEvidence(borrowed).isLeft)
    // The consistent graph edges of the fixture still load in this mode.
    val ok = plan(input(
      supportingRows,
      edges = coauthorEdges.map(e => edgeRow(coauthorGraphEdge(e))),
      coauthors = Vector.empty,
      mode = CoauthorSource.GraphEdges
    ))
    assertEquals(ok.rejects, Vector.empty)
    assertEquals(loadedCoauthorIds(ok), coauthorEdges.map(e => coauthorGraphEdge(e).edgeId).toSet)
  }

  test("graph-edges mode applies the same row check to the supporting rows") {
    val p = plan(input(
      othersRows :+ e23Row("windowStartYear" -> 2020),
      edges = coauthorEdges.map(e => edgeRow(coauthorGraphEdge(e))),
      coauthors = Vector.empty,
      mode = CoauthorSource.GraphEdges
    ))
    val g23 = coauthorGraphEdge(e23).edgeId
    assertEquals(
      loadedCoauthorIds(p),
      Vector(e01, e12, e34).map(e => coauthorGraphEdge(e).edgeId).toSet
    )
    assertEquals(
      rejectsOf(p, "graph-edges", g23).map(_.codes),
      Vector(Vector(RejectCode.MissingEvidence))
    )
    assertEquals(
      rejectsOf(p, SupportDataset, e23.edgeId).map(_.codes),
      Vector(Vector(RejectCode.ContractViolation))
    )
  }

  test(
    "supportingRowMismatch checks pair, window, run and the policy through the edge ID formula"
  ) {
    val decode = (v: ujson.Value) =>
      SparkExportRows.supportingWork(SourceRow("t:1", v)).fold(e => fail(e.toString), identity)
    val good = decode(supportingRow(e23, w(4), 2021))
    val scope = NeptuneLoadPlanner.coauthorScope(e23)
    assertEquals(NeptuneLoadPlanner.supportingRowMismatch(good, scope), None)
    // Another graph policy: the row's edge ID is not CoauthorEdgeId of its pair and window under it.
    val otherPolicy = scope.copy(policyVersion = "coauthor-graph-v9")
    assert(
      NeptuneLoadPlanner.supportingRowMismatch(good, otherPolicy)
        .exists(_.contains("under policy coauthor-graph-v9")),
      NeptuneLoadPlanner.supportingRowMismatch(good, otherPolicy).toString
    )
    assert(
      NeptuneLoadPlanner.supportingRowMismatch(good, scope.copy(runId = OtherRun))
        .exists(_.contains(s"run $GraphRun is not the edge's run $OtherRun"))
    )
    val wrongWindow = good.copy(window = TimeWindow(2020, 2026))
    assert(NeptuneLoadPlanner.supportingRowMismatch(wrongWindow, scope).exists(m =>
      m.contains("is not the edge's window") && m.contains("under policy")
    ))
    // Another edge's ID with otherwise matching fields is refused as well.
    val e23w2 = CoauthorEdgeId.of(e23.researcherA, e23.researcherB, 2020, 2026, Policy).toOption.get
    assert(
      NeptuneLoadPlanner.supportingRowMismatch(good.copy(edgeId = e23w2), scope)
        .exists(_.contains(s"edgeId $e23w2 is not the edge's"))
    )
  }
}
