package scholarchain.storage.neptune

import scholarchain.core.config.NeptuneLoadParallelism
import scholarchain.core.model.{GraphNodeType, TimeWindow}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.{RejectCode, StorageError}
import scholarchain.storage.dynamodb.{
  ArtifactRegistryRepository, InMemoryDynamoStore, RunLedgerRepository
}
import scholarchain.storage.s3.{InMemoryObjectStore, S3Layout}

class NeptuneLoadSuite extends munit.FunSuite {
  import StorageFixtures.*

  private def input(
      nodes: Vector[ujson.Value] = allNodes.map(nodeRow),
      edges: Vector[ujson.Value] = Vector(authored, resolves).map(edgeRow) ++
        coauthorEdges.map(e => edgeRow(coauthorGraphEdge(e))),
      coauthors: Vector[ujson.Value] = coauthorEdges.map(coauthorRow),
      supporting: Vector[ujson.Value] = supportingRows,
      mode: CoauthorSource = CoauthorSource.CoauthorEdges,
      maxRecords: Int = 1000,
      rowsPerFile: Int = 1000
  ) = NeptunePlanInput(
    GraphRun,
    sparkRunDir,
    source("graph-nodes", nodes),
    source("graph-edges", edges),
    source("coauthor-edges", coauthors),
    source("supporting-work-ids", supporting),
    mode,
    maxRecords,
    rowsPerFile
  )

  private def plan(in: NeptunePlanInput = input()): NeptuneLoadPlan =
    NeptuneLoadPlanner.plan(in).fold(e => fail(e), identity)

  private def relRows(p: NeptuneLoadPlan, relType: String): Vector[Map[String, String]] =
    p.relationshipFiles.filter(_.path.startsWith(s"relationships/$relType")).flatMap { f =>
      val rows = OpenCypherCsv.parse(f.content)
      rows.tail.map(r => rows.head.zip(r).toMap)
    }

  private def nodeIds(p: NeptuneLoadPlan): Set[String] =
    p.nodeFiles.flatMap(f => OpenCypherCsv.parse(f.content).tail.map(_.head)).toSet

  test("vertex and relationship IDs in the load files are exactly the Spark/core stable IDs") {
    val p = plan()
    assertEquals(nodeIds(p), allNodes.map(_.nodeId).toSet)
    val co = relRows(p, "COAUTHORED_WITH")
    assertEquals(co.map(_(":ID")).toSet, coauthorEdges.map(_.edgeId).toSet)
    assertEquals(relRows(p, "AUTHORED").map(_(":ID")), Vector(authored.edgeId))
    assertEquals(relRows(p, "RESOLVES_TO").map(_(":ID")), Vector(resolves.edgeId))
    assert(p.rejects.isEmpty, p.rejects.toString)
  }

  test(
    "COAUTHORED_WITH is loaded once, in canonical order, from coauthor-edges only (graph-edges copies not selected)"
  ) {
    val p = plan()
    val co = relRows(p, "COAUTHORED_WITH")
    assertEquals(co.size, coauthorEdges.size)
    co.foreach(r =>
      assert(scholarchain.core.ids.IdOrdering.compare(r(":START_ID"), r(":END_ID")) < 0)
    )
    assertEquals(p.stats.coauthorRowsNotSelected, coauthorEdges.size)
    assertEquals(p.stats.relationshipsByType("COAUTHORED_WITH"), coauthorEdges.size)
  }

  test("coauthor edges carry their properties, window, and an absolute evidence pointer") {
    val r01 = relRows(plan(), "COAUTHORED_WITH").find(_(":ID") == e01.edgeId).get
    assertEquals(r01("jointPublicationCount:Long"), "2")
    assertEquals(r01("firstCollaborationYear:Int"), "2016")
    assertEquals(r01("lastCollaborationYear:Int"), "2018")
    assertEquals(r01("windowStartYear:Int"), "2015")
    assertEquals(r01("windowEndYear:Int"), "2026")
    assertEquals(r01("policyVersion:String"), Policy)
    assertEquals(
      ujson.read(r01("representativeWorkIds:String")).arr.map(_.str).toVector,
      Vector(w(1), w(2))
    )
    assertEquals(
      r01("evidenceRef:String"),
      s"s3://graph-bucket/graph/spark-graph-analytics/run=$GraphRun/${e01.supportingWorkIdsRef.get}"
    )
    assertEquals(r01("sc_runId:String"), GraphRun)
  }

  test(
    "the plan is deterministic: shuffled and duplicated input gives byte-identical files and the same plan hash"
  ) {
    val a = plan()
    val b = plan(input(
      nodes = (allNodes ++ allNodes.take(2)).reverse.map(nodeRow),
      coauthors = coauthorEdges.reverse.map(coauthorRow)
    ))
    assertEquals(b.planHash, a.planHash)
    assertEquals(b.nodeFiles.map(_.content), a.nodeFiles.map(_.content))
    assertEquals(b.stats.duplicatesCollapsed, 2)
  }

  test("a relationship whose endpoint is not loaded is rejected as MISSING_ENDPOINT") {
    val p = plan(input(nodes = allNodes.filterNot(_.nodeId == r(3)).map(nodeRow)))
    val missing =
      p.rejects.filter(_.codes == Vector(RejectCode.MissingEndpoint)).map(_.recordKey).toSet
    assertEquals(missing, Set(e23.edgeId, e34.edgeId))
    assert(!relRows(p, "COAUTHORED_WITH").exists(_(":ID") == e23.edgeId))
  }

  test(
    "an edge whose endpoint vertex record is invalid is rejected with the vertex, never loaded dangling"
  ) {
    val wrong = coauthor(r(0), r(2), Window, Vector(w(1)), (2016, 2016))
    // r(2) arrives labelled Work: its own contract fails, so the edge has no endpoint.
    val relabelled = allNodes.map(nodeRow).map { v =>
      if (v("nodeId").str == r(2)) { val c = ujson.copy(v); c("nodeType") = "Work"; c }
      else v
    }
    val p =
      plan(input(
        nodes = relabelled,
        coauthors = Vector(coauthorRow(wrong)),
        supporting = Vector(supportingRow(wrong, w(1), 2016))
      ))
    val got = p.rejects.map(x => x.recordKey -> x.codes).toSet
    assert(got.contains(r(2) -> Vector(RejectCode.ContractViolation)), got.toString)
    assert(got.contains(wrong.edgeId -> Vector(RejectCode.MissingEndpoint)), got.toString)
    assertEquals(relRows(p, "COAUTHORED_WITH").size, 0)
  }

  test(
    "COAUTHORED_WITH edges must trace to supporting works: representative works must be Work vertices"
  ) {
    val p = plan(input(nodes = allNodes.filterNot(_.nodeId == w(4)).map(nodeRow)))
    assertEquals(
      p.rejects.filter(_.codes == Vector(RejectCode.MissingEvidence)).map(_.recordKey),
      Vector(e23.edgeId)
    )
  }

  test(
    "supporting-work rows must account for exactly jointPublicationCount works including the representatives"
  ) {
    val p = plan(input(supporting = supportingRows.filterNot(r => r("workId").str == w(2))))
    val r = p.rejects.find(_.recordKey == e01.edgeId).get
    assertEquals(r.codes, Vector(RejectCode.MissingEvidence))
    assert(r.detail.contains("jointPublicationCount 2 != 1"))
    val none =
      plan(input(supporting = supportingRows.filterNot(r => r("edgeId").str == e12.edgeId)))
    assert(none.rejects.exists(x =>
      x.recordKey == e12.edgeId && x.detail.contains("no supporting-work rows")
    ))
  }

  test("an edge without supportingWorkIdsRef is not traceable and is rejected") {
    val noRef = ujson.copy(coauthorRow(e01)); noRef("supportingWorkIdsRef") = ujson.Null
    val p = plan(input(coauthors = Vector(noRef)))
    assertEquals(
      p.rejects.map(r => (r.recordKey, r.codes)),
      Vector(e01.edgeId -> Vector(RejectCode.MissingEvidence))
    )
  }

  test(
    "window-graph exclusion: an edge whose endpoint has no metric row is still loaded, no metric is synthesized"
  ) {
    // r(4) has no researcher-metrics row in any fixture; e34 must be loaded regardless.
    val p = plan()
    assert(relRows(p, "COAUTHORED_WITH").exists(_(":ID") == e34.edgeId))
    assert(p.nodeFiles.forall(f => !f.path.contains("Metric")))
  }

  test("two different records under one vertex ID are all rejected, independent of order") {
    val v1 = node(w(1), GraphNodeType.Work, Map("title" -> "A"))
    val v2 = node(w(1), GraphNodeType.Work, Map("title" -> "B"))
    val base = allNodes.filterNot(_.nodeId == w(1))
    val p1 = plan(input(nodes = (base :+ v1 :+ v2).map(nodeRow)))
    val p2 = plan(input(nodes = (v2 +: v1 +: base).map(nodeRow)))
    assertEquals(p1.planHash, p2.planHash)
    assertEquals(
      p1.rejects.count(r =>
        r.recordKey == w(1) && r.codes == Vector(RejectCode.ConflictingDuplicate)
      ),
      2
    )
    assert(!nodeIds(p1).contains(w(1)))
  }

  test(
    "graph-edges mode loads Spark's current evidence shape: works selected by WorkId, coauthor ID matched"
  ) {
    // Spark's graph-edge sourceEvidence = representative works + the window-scoped coauthor edge ID.
    coauthorEdges.foreach(e =>
      assertEquals(
        coauthorGraphEdge(e).sourceEvidence.toSet,
        (e.representativeWorkIds :+ e.edgeId).toSet
      )
    )
    val p = plan(input(mode = CoauthorSource.GraphEdges))
    assertEquals(p.rejects, Vector.empty)
    val rows = relRows(p, "COAUTHORED_WITH")
    assertEquals(
      rows.map(_(":ID")).toSet,
      coauthorEdges.map(e => coauthorGraphEdge(e).edgeId).toSet
    )
    assertEquals(p.stats.coauthorRowsNotSelected, coauthorEdges.size)
    // Each loaded edge is traceable: its coauthorEdgeId property names the supporting-work list.
    assertEquals(
      rows.map(_("coauthorEdgeId:String")).toSet,
      coauthorEdges.map(_.edgeId).toSet
    )
    // The planner's own evidence split returns exactly the representative works.
    coauthorEdges.foreach(e =>
      assertEquals(
        NeptuneLoadPlanner.graphEdgeCoauthorEvidence(coauthorGraphEdge(e)).map(_._1.toSet),
        Right(e.representativeWorkIds.toSet)
      )
    )
  }

  test("graph-edges mode: two windows with the same works now load as two distinct edges") {
    val a = coauthor(r(2), r(3), Window, Vector(w(4)), (2021, 2021))
    val b = coauthor(r(2), r(3), Window2, Vector(w(4)), (2021, 2021))
    assertNotEquals(coauthorGraphEdge(a).edgeId, coauthorGraphEdge(b).edgeId)
    val p = plan(input(
      edges = Vector(coauthorGraphEdge(a), coauthorGraphEdge(b)).map(edgeRow),
      coauthors = Vector.empty,
      supporting = Vector(supportingRow(a, w(4), 2021), supportingRow(b, w(4), 2021)),
      mode = CoauthorSource.GraphEdges
    ))
    assertEquals(p.rejects, Vector.empty)
    assertEquals(
      relRows(p, "COAUTHORED_WITH").map(r =>
        (r("windowStartYear:Int"), r("coauthorEdgeId:String"))
      ).toSet,
      Set(("2015", a.edgeId), ("2020", b.edgeId))
    )
  }

  test(
    "graph-edges mode rejects evidence whose non-work entry is missing, foreign or not the edge's own"
  ) {
    val legacy = legacyCoauthorGraphEdge(e01)
    val foreign = coauthorGraphEdgeWithEvidence(e01, e01.representativeWorkIds :+ e12.edgeId)
    val extra = coauthorGraphEdgeWithEvidence(
      e01,
      e01.representativeWorkIds ++ Vector(e01.edgeId, mention(1, 1))
    )
    val noWorks = coauthorGraphEdgeWithEvidence(e01, Vector(e01.edgeId))
    Vector(legacy, foreign, extra, noWorks).foreach { bad =>
      val p = plan(input(
        edges = Vector(edgeRow(bad)),
        coauthors = Vector.empty,
        mode = CoauthorSource.GraphEdges
      ))
      assertEquals(
        p.rejects.map(r => (r.recordKey, r.codes)),
        Vector(bad.edgeId -> Vector(RejectCode.MissingEvidence)),
        bad.sourceEvidence.mkString(",")
      )
      assertEquals(relRows(p, "COAUTHORED_WITH"), Vector.empty)
    }
    // The old works-only shape also collided across windows; it never reaches the plan.
    val a = coauthor(r(2), r(3), Window, Vector(w(4)), (2021, 2021))
    val b = coauthor(r(2), r(3), Window2, Vector(w(4)), (2021, 2021))
    assertEquals(legacyCoauthorGraphEdge(a).edgeId, legacyCoauthorGraphEdge(b).edgeId)
  }

  test("the default coauthor-edges mode loads both windows of one pair without collision") {
    val a = coauthor(r(2), r(3), Window, Vector(w(4)), (2021, 2021))
    val b = coauthor(r(2), r(3), Window2, Vector(w(4)), (2021, 2021))
    assertNotEquals(a.edgeId, b.edgeId)
    val q = plan(input(
      edges = Vector.empty,
      coauthors = Vector(a, b).map(coauthorRow),
      supporting = Vector(supportingRow(a, w(4), 2021), supportingRow(b, w(4), 2021))
    ))
    assertEquals(relRows(q, "COAUTHORED_WITH").size, 2)
  }

  test("records of another run and records without provenance are rejected, never loaded") {
    val foreign = node(r(5), GraphNodeType.Researcher, Map.empty, OtherRun)
    val noProv = ujson.Obj.from(nodeRow(works.head).value.toVector.filterNot(_._1 == "provenance"))
    val p = plan(input(nodes = allNodes.map(nodeRow) :+ nodeRow(foreign) :+ noProv))
    assert(p.rejects.exists(x => x.recordKey == r(5) && x.codes == Vector(RejectCode.RunMismatch)))
    assert(p.rejects.exists(_.codes == Vector(RejectCode.MissingProvenance)))
    assert(!nodeIds(p).contains(r(5)))
  }

  test("input over maxRecords fails the whole plan instead of producing a partial one") {
    assert(NeptuneLoadPlanner.plan(input(maxRecords = 5)).isLeft)
    assert(NeptuneLoadPlanner.plan(input(rowsPerFile = 0)).isLeft)
  }

  test("files are split by rowsPerFile and named by label") {
    val p = plan(input(rowsPerFile = 2))
    assertEquals(p.nodeFiles.filter(_.path.startsWith("nodes/Work")).map(_.rows), Vector(2, 2, 1))
    assert(p.nodeFiles.map(_.path).contains("nodes/Work-00000.csv"))
  }

  test(
    "CSV quoting round-trips quotes and commas; line breaks and bad property names are refused"
  ) {
    val title = "Paper \"1\", part one"
    val workRow =
      OpenCypherCsv.parse(plan().nodeFiles.find(_.path.startsWith("nodes/Work")).get.content)
    assert(workRow.exists(_.contains(title)))
    assert(OpenCypherCsv.checkValue("t", CsvValue.S("a\nb")).isLeft)
    assert(OpenCypherCsv.checkName("bad:name").isLeft)
    assert(OpenCypherCsv.columns(Vector(
      Map("x" -> CsvValue.I(1)),
      Map("x" -> CsvValue.S("1"))
    )).isLeft)
  }

  // ---- execution ------------------------------------------------------------------------------

  private final class Env {
    val objects = new InMemoryObjectStore(buckets)
    val dynamo = new InMemoryDynamoStore
    val bulk = new InMemoryNeptuneBulkLoader(64)
    val loader = new NeptuneLoader(
      objects,
      new S3Layout(storageConfig),
      new RunLedgerRepository(dynamo, retrier()),
      new ArtifactRegistryRepository(dynamo, retrier()),
      bulk,
      "test-cluster",
      neptuneConfig,
      "us-east-1"
    )
  }

  test("executing a plan twice writes and submits once: idempotent reload") {
    val env = new Env
    val p = plan()
    val first = env.loader.execute(p).fold(e => fail(e.toString), identity)
    assertEquals(first.filesCreated, p.nodeFiles.size + p.relationshipFiles.size + 1)
    val vertexId =
      first.vertexLoad match { case LoadStep.Submitted(id) => id; case o => fail(o.toString) }
    assertEquals(first.relationshipLoad.getClass, classOf[LoadStep.Submitted])
    val second = env.loader.execute(p).fold(e => fail(e.toString), identity)
    assertEquals(second.filesCreated, 0)
    assertEquals(second.filesAlreadyPresent, first.filesCreated)
    assertEquals(second.vertexLoad, LoadStep.AlreadySubmitted(vertexId))
    assertEquals(env.bulk.submitted.size, 2)
    val rel = env.bulk.submitted(1)
    assertEquals(rel.dependencies, Vector(vertexId))
    val body = ujson.read(rel.toJson)
    assertEquals(body("format").str, "opencypher")
    assertEquals(body("updateSingleCardinalityProperties").str, "FALSE")
    // Loader role and parallelism come from core NeptuneConfig, never from code.
    assertEquals(body("iamRoleArn").str, neptuneConfig.bulkLoadRoleArn)
    assertEquals(body("parallelism").str, neptuneConfig.loadParallelism.wire)
    assertEquals(body("region").str, "us-east-1")
    assert(rel.source.endsWith(s"plan=${p.planHash}/relationships/"))
  }

  test(
    "a cluster holding one graph run refuses a different run (graph replacement needs a human)"
  ) {
    val env = new Env
    assert(env.loader.execute(plan()).isRight)
    val otherNodes = allNodes.map(n => n.copy(provenance = n.provenance.copy(runId = OtherRun)))
    val other = NeptuneLoadPlanner
      .plan(input(
        nodes = otherNodes.map(nodeRow),
        edges = Vector.empty,
        coauthors = Vector.empty,
        supporting = Vector.empty
      ).copy(graphRunId = OtherRun))
      .toOption
      .get
    assert(env.loader.execute(other).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(env.bulk.submitted.size, 2)
  }

  test("bulk-load requests are validated: role ARN, region, prefix source") {
    assert(BulkLoadRequest.validate(BulkLoadRequest(
      "s3://b/p/",
      "not-an-arn",
      "us-east-1",
      NeptuneLoadParallelism.Low,
      Vector.empty
    )).isLeft)
    assert(BulkLoadRequest.validate(BulkLoadRequest(
      "s3://b/p/",
      "arn:aws:iam::123456789012:role/r",
      "moon",
      NeptuneLoadParallelism.Low,
      Vector.empty
    )).isLeft)
    assert(BulkLoadRequest.validate(BulkLoadRequest(
      "s3://b/p",
      "arn:aws:iam::123456789012:role/r",
      "us-east-1",
      NeptuneLoadParallelism.Low,
      Vector.empty
    )).isLeft)
    assert(BulkLoadRequest.validate(BulkLoadRequest(
      "s3://b/p/",
      "arn:aws:iam::123456789012:role/r",
      "us-east-1",
      NeptuneLoadParallelism.Low,
      Vector.empty
    )).isRight)
  }

  test("a single-year window edge loads with its own window properties") {
    val single = coauthor(r(0), r(1), TimeWindow(2016, 2016), Vector(w(1)), (2016, 2016))
    val p = plan(input(
      coauthors = Vector(single).map(coauthorRow),
      supporting = Vector(supportingRow(single, w(1), 2016))
    ))
    assertEquals(relRows(p, "COAUTHORED_WITH").size, 1)
  }

  test(
    "supporting-work evidence cannot be switched off: an empty source rejects every COAUTHORED_WITH"
  ) {
    // The planner input has no optional bypass: `None` (the old opt-out) does not type-check.
    val bypass = compileErrors(
      """NeptunePlanInput(GraphRun, sparkRunDir, source("n", Vector.empty), source("e", Vector.empty), source("c", Vector.empty), None, CoauthorSource.CoauthorEdges, 1, 1)"""
    )
    assert(bypass.contains("None"), bypass)
    assertEquals(
      compileErrors(
        """NeptunePlanInput(GraphRun, sparkRunDir, source("n", Vector.empty), source("e", Vector.empty), source("c", Vector.empty), source("s", Vector.empty), CoauthorSource.CoauthorEdges, 1, 1)"""
      ),
      ""
    )
    // Without supporting-work rows no coauthor edge is traceable, so none is loaded (each is
    // MISSING_EVIDENCE), while other relationships load.
    val p = plan(input(supporting = Vector.empty))
    assertEquals(relRows(p, "COAUTHORED_WITH"), Vector.empty)
    assertEquals(
      p.rejects.filter(_.codes == Vector(RejectCode.MissingEvidence)).map(_.recordKey).toSet,
      coauthorEdges.map(_.edgeId).toSet
    )
    assert(p.rejects.forall(_.detail.contains("no supporting-work rows")), p.rejects.toString)
    assertEquals(relRows(p, "AUTHORED").size, 1)
  }
}
