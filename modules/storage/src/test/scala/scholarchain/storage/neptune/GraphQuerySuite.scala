package scholarchain.storage.neptune

import scholarchain.core.config.{NeptuneConfig, NeptuneLoadParallelism, RetrievalConfig}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError

class GraphQuerySuite extends munit.FunSuite {
  import StorageFixtures.*

  private lazy val plan: NeptuneLoadPlan = NeptuneLoadPlanner
    .plan(
      NeptunePlanInput(
        GraphRun,
        sparkRunDir,
        source("graph-nodes", allNodes.map(nodeRow)),
        source("graph-edges", Vector(authored, resolves).map(edgeRow)),
        source("coauthor-edges", coauthorEdges.map(coauthorRow)),
        source("supporting-work-ids", supportingRows),
        CoauthorSource.CoauthorEdges,
        1000,
        1000
      )
    )
    .fold(e => fail(e), identity)

  private val bounds = GraphQueryBounds.of(10, 3, 2000).toOption.get

  /** Records every request it forwards. */
  private final class Recording(inner: CypherExecutor) extends CypherExecutor {
    val seen = scala.collection.mutable.ArrayBuffer.empty[CypherRequest]
    def run(r: CypherRequest): Either[StorageError, Vector[ujson.Obj]] = { seen += r; inner.run(r) }
  }

  private def reader(maxExpansions: Int = 10000) = {
    val rec = new Recording(InMemoryGraph.fromPlan(plan, maxExpansions))
    (new GraphReader(rec, bounds), rec)
  }

  test("every template is read-only, parameterized by ID, and bounded by LIMIT $limit") {
    val writeClauses = Vector(
      "CREATE",
      "MERGE",
      " SET ",
      "REMOVE",
      "DELETE",
      "DETACH",
      "LOAD CSV",
      "CALL ",
      "FOREACH"
    )
    CypherTemplates.all.foreach { t =>
      writeClauses.foreach(k => assert(!t.toUpperCase.contains(k), s"template contains $k: $t"))
      assert(t.startsWith("MATCH "), t)
      assert(t.endsWith("LIMIT $limit"), t)
      assert(!t.contains("'") && !t.contains("\""), s"template has a literal: $t")
    }
    assertEquals(CypherTemplates.PathsByDepth.size, GraphQueryBounds.HardMaxDepth)
    CypherTemplates.PathsByDepth.zipWithIndex.foreach { case (t, i) =>
      assert(t.contains(s"*1..${i + 1}]"))
    }
  }

  test("caller values travel only in parameters; template text is constant") {
    val (g, rec) = reader()
    assert(g.directCoauthors(r(1), Window, Policy, 5).isRight)
    val req = rec.seen.head
    assertEquals(req.text, CypherTemplates.DirectCoauthors)
    assertEquals(req.parameters("researcherId").str, r(1))
    assertEquals(req.timeoutMs, 2000)
    assert(!req.text.contains(r(1)))
    assertEquals(ujson.read(req.httpBody)("query").str, CypherTemplates.DirectCoauthors)
  }

  test("malformed or injected IDs are refused before any request exists") {
    val (g, rec) = reader()
    val injected = "sc-researcher:er-v1:x' OR 1=1 //"
    assert(g.directCoauthors(
      injected,
      Window,
      Policy,
      5
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(g.coauthorEdgeEvidence("coauthor-xyz", 5).isLeft)
    assert(g.paths(r(0), "MATCH (n) RETURN n", Window, Policy, 2, 5).isLeft)
    assert(g.researcher("orcid:not-valid").isLeft)
    assert(rec.seen.isEmpty)
  }

  test("limits and depths above the configured bound are refused, not clipped") {
    val (g, rec) = reader()
    assert(g.directCoauthors(r(0), Window, Policy, 11).isLeft)
    assert(g.directCoauthors(r(0), Window, Policy, 0).isLeft)
    assert(g.paths(r(0), r(3), Window, Policy, 4, 5).isLeft)
    assert(rec.seen.isEmpty)
    assert(GraphQueryBounds.of(GraphQueryBounds.HardMaxLimit + 1, 3, 10).isLeft)
    assert(GraphQueryBounds.of(10, GraphQueryBounds.HardMaxDepth + 1, 10).isLeft)
  }

  test("bounds from configuration are clipped to the hard caps") {
    val b = GraphQueryBounds.from(
      RetrievalConfig(5000, 50, 9, 12000, "fusion-v1"),
      NeptuneConfig(
        "endpoint",
        "reader",
        8182,
        1500,
        "arn:aws:iam::000000000000:role/test",
        NeptuneLoadParallelism.Medium
      )
    )
    assertEquals(
      (b.maxLimit, b.maxDepth, b.timeoutMs),
      (GraphQueryBounds.HardMaxLimit, GraphQueryBounds.HardMaxDepth, 1500)
    )
  }

  test("direct coauthors come back from the loaded graph, ordered by joint publications") {
    val (g, _) = reader()
    val hits = g.directCoauthors(r(1), Window, Policy, 10).fold(e => fail(e.toString), identity)
    assertEquals(
      hits.map(h => (h.coauthorId, h.edgeId, h.jointPublicationCount)),
      Vector((r(0), e01.edgeId, 2L), (r(2), e12.edgeId, 1L))
    )
    assertEquals(g.directCoauthors(r(1), Window2, Policy, 10), Right(Vector.empty))
  }

  test("a coauthor edge resolves to its supporting Work vertices and evidence pointer") {
    val (g, _) = reader()
    val ev = g.coauthorEdgeEvidence(e01.edgeId, 5).fold(e => fail(e.toString), identity).get
    assertEquals(
      (ev.researcherA, ev.researcherB, ev.jointPublicationCount),
      (e01.researcherA, e01.researcherB, 2L)
    )
    assertEquals(ev.works.map(_._1), Vector(w(1), w(2)))
    assert(ev.evidenceRef.startsWith("s3://graph-bucket/") &&
      ev.evidenceRef.endsWith(s"#edgeId=${e01.edgeId}"))
    assertEquals(
      g.coauthorEdgeEvidence(coauthor(r(4), r(5), Window, Vector(w(1)), (2016, 2016)).edgeId, 5),
      Right(None)
    )
  }

  test("an edge citing a work missing from the graph is not returned as evidence") {
    val broken = new CypherExecutor {
      private val inner = InMemoryGraph.fromPlan(plan, 100)
      def run(r: CypherRequest): Either[StorageError, Vector[ujson.Obj]] =
        if (r.templateId == "works-by-ids-v1") Right(Vector.empty) else inner.run(r)
    }
    assert(new GraphReader(
      broken,
      bounds
    ).coauthorEdgeEvidence(e01.edgeId, 5).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test("paths are bounded by depth, shortest first, and window-scoped") {
    val (g, _) = reader()
    val hits = g.paths(r(0), r(3), Window, Policy, 3, 5).fold(e => fail(e.toString), identity)
    assertEquals(hits.map(_.researcherPath), Vector(Vector(r(0), r(1), r(2), r(3))))
    assertEquals(hits.head.edgeIds, Vector(e01.edgeId, e12.edgeId, e23.edgeId))
    assertEquals(g.paths(r(0), r(3), Window, Policy, 2, 5), Right(Vector.empty))
    assertEquals(g.paths(r(0), r(3), Window2, Policy, 3, 5), Right(Vector.empty))
  }

  test("an executor returning more rows than LIMIT is treated as corrupt") {
    val flood = new CypherExecutor {
      def run(r: CypherRequest): Either[StorageError, Vector[ujson.Obj]] =
        Right(Vector.fill(3)(ujson.Obj(
          "coauthorId" -> "x",
          "edgeId" -> "y",
          "jointPublicationCount" -> 1,
          "firstCollaborationYear" -> 1,
          "lastCollaborationYear" -> 1,
          "evidenceRef" -> "z"
        )))
    }
    assert(new GraphReader(
      flood,
      bounds
    ).directCoauthors(r(0), Window, Policy, 2).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test("the fake enforces a work budget on path expansion (timeout instead of unbounded work)") {
    val (g, _) = reader(maxExpansions = 1)
    assert(g.paths(
      r(0),
      r(3),
      Window,
      Policy,
      3,
      5
    ).left.exists(_.isInstanceOf[StorageError.Timeout]))
  }

  test("the fake refuses a request whose text is not its registered template") {
    val g = InMemoryGraph.fromPlan(plan, 100)
    val forged = CypherRequest(
      "direct-coauthors-v1",
      CypherTemplates.DirectCoauthors + " ",
      ujson.Obj("limit" -> 1),
      10
    )
    assert(g.run(forged).left.exists(_.isInstanceOf[StorageError.Invalid]))
  }

  test("researcher lookup returns the vertex properties with provenance") {
    val (g, _) = reader()
    val props = g.researcher(r(0)).fold(e => fail(e.toString), identity).get
    assertEquals(props("name").str, "Researcher 0")
    assertEquals(props("sc_runId").str, GraphRun)
  }

  // ---- works (works-by-ids-v1) ---------------------------------------------------------------------

  test("works returns the requested Work vertices in ID order through the constant template") {
    val (g, rec) = reader()
    val got = g.works(Vector(w(2), w(1), w(1)), 5).fold(e => fail(e.toString), identity)
    assertEquals(got.map(_.workId), Vector(w(1), w(2)))
    assertEquals(
      got.map(_.properties("title")),
      Vector("Paper \"1\", part one", "Paper \"2\", part one")
    )
    assertEquals(rec.seen.size, 1)
    val req = rec.seen.head
    assertEquals((req.templateId, req.text), ("works-by-ids-v1", CypherTemplates.WorksByIds))
    assertEquals(req.parameters("workIds").arr.map(_.str).toVector, Vector(w(1), w(2)))
    assertEquals(req.parameters("limit").num.toInt, 2)
    assertEquals(req.timeoutMs, 2000)
    assert(!req.text.contains(w(1)))
  }

  test("works absent from the graph are simply absent; an empty request sends nothing") {
    val (g, rec) = reader()
    assertEquals(
      g.works(Vector(w(1), "dblp:conf/test/p99"), 5).map(_.map(_.workId)),
      Right(Vector(w(1)))
    )
    assertEquals(g.works(Vector.empty, 5), Right(Vector.empty))
    assertEquals(rec.seen.size, 1)
  }

  test("works refuses bad limits, too many IDs and malformed or injected IDs before any request") {
    val (g, rec) = reader()
    Vector(
      g.works(Vector(w(1)), 0),
      g.works(Vector(w(1)), bounds.maxLimit + 1),
      g.works(Vector(w(1), w(2), w(3)), 2),
      g.works(Vector(w(1), "x' OR 1=1 RETURN n //"), 5),
      g.works(Vector("MATCH (n) DETACH DELETE n"), 5),
      g.works(Vector(w(1), ""), 5),
      g.works(null, 5)
    ).foreach(out => assert(out.left.exists(_.isInstanceOf[StorageError.Invalid]), out))
    assertEquals(rec.seen.size, 0)
    assert(g.works(Vector(w(1)), bounds.maxLimit).isRight)
  }

  test("an executor returning an unrequested work or too many rows is treated as corrupt") {
    val stray = new CypherExecutor {
      def run(r: CypherRequest): Either[StorageError, Vector[ujson.Obj]] =
        Right(Vector(ujson.Obj("workId" -> w(3), "props" -> ujson.Obj("title" -> "t"))))
    }
    val g = new GraphReader(stray, bounds)
    assert(g.works(Vector(w(1)), 5).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    val flood = new CypherExecutor {
      def run(r: CypherRequest): Either[StorageError, Vector[ujson.Obj]] =
        Right(Vector(w(1), w(1)).map(id => ujson.Obj("workId" -> id, "props" -> ujson.Obj())))
    }
    assert(new GraphReader(
      flood,
      bounds
    ).works(Vector(w(1)), 5).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }
}
