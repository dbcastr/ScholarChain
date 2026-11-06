package scholarchain.storage.neptune

import scholarchain.core.model.{GraphEdgeType, GraphNodeType, TimeWindow}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError

/**
 * Graph exploration for the REST services: node lookup for every loaded label, and keyset-paged
 * direct neighbors over the loaded relationship types, built only from constant parameterized
 * templates, bounded in depth, types, window and page size, and checked on the way back. The graph
 * is the loader's own CSV output ([[InMemoryGraph.fromPlan]]).
 */
class GraphNeighborsSuite extends munit.FunSuite {
  import StorageFixtures.*

  // Researcher r(1) has coauthors r(0) and r(2) in Window, and r(0) also in Window2 (a second
  // window-scoped relationship to the same neighbor). Mention m(1,1) AUTHORED w(1) and
  // RESOLVES_TO r(0).
  private val e01w2 = coauthor(r(0), r(1), Window2, Vector(w(1)), (2021, 2021))

  private lazy val plan: NeptuneLoadPlan = NeptuneLoadPlanner
    .plan(
      NeptunePlanInput(
        GraphRun,
        sparkRunDir,
        source("graph-nodes", allNodes.map(nodeRow)),
        source("graph-edges", Vector(authored, resolves).map(edgeRow)),
        source("coauthor-edges", (coauthorEdges :+ e01w2).map(coauthorRow)),
        source("supporting-work-ids", supportingRows :+ supportingRow(e01w2, w(1), 2021)),
        CoauthorSource.CoauthorEdges,
        1000,
        1000
      )
    )
    .fold(e => fail(e), identity)

  private final class Recording(inner: CypherExecutor) extends CypherExecutor {
    val seen = scala.collection.mutable.ArrayBuffer.empty[CypherRequest]
    def run(r: CypherRequest): Either[StorageError, Vector[ujson.Obj]] = { seen += r; inner.run(r) }
  }

  private def reader(maxLimit: Int = 10, maxDepth: Int = 3) = {
    val rec = new Recording(InMemoryGraph.fromPlan(plan, 10000))
    (new GraphReader(rec, GraphQueryBounds.of(maxLimit, maxDepth, 1500).toOption.get), rec)
  }

  private val All = LoadedGraphSchema.EdgeTypes.toSet
  private val Coauthor = Set[GraphEdgeType](GraphEdgeType.CoauthoredWith)

  private def allPages(
      g: GraphReader,
      node: String,
      types: Set[GraphEdgeType],
      window: Option[TimeWindow],
      limit: Int
  ): Vector[NeighborPage] = {
    val pages = Vector.newBuilder[NeighborPage]
    var after: Option[NeighborKey] = None
    var done = false
    var guard = 0
    while (!done && guard < 50) {
      val p = g.neighborsPage(node, types, window, Policy, 1, after, limit).fold(
        e => fail(e.toString),
        identity
      )
      pages += p
      after = p.next
      done = p.next.isEmpty
      guard += 1
    }
    pages.result()
  }

  test("the loaded schema is exactly what the bulk load writes; nothing else is addressable") {
    assertEquals(
      LoadedGraphSchema.NodeLabels.map(_.wire),
      Vector("Researcher", "AuthorMention", "Work", "Venue", "Institution", "Topic")
    )
    assertEquals(
      LoadedGraphSchema.EdgeTypes.map(_.wire),
      Vector(
        "COAUTHORED_WITH",
        "AUTHORED",
        "RESOLVES_TO",
        "PUBLISHED_IN",
        "AFFILIATED_WITH",
        "HAS_TOPIC"
      )
    )
    // Every loaded type's endpoints, as the planner enforces them, are loaded labels.
    LoadedGraphSchema.EdgeTypes.foreach { t =>
      val (from, to) = NeptuneLoadPlanner.endpointLabels(t).get
      assert((from ++ to).subsetOf(LoadedGraphSchema.NodeLabels.map(_.wire).toSet), t)
    }
    assertEquals(LoadedGraphSchema.MaxNeighborDepth, 1)
    val (g, rec) = reader()
    assert(g.neighborsPage(r(1), Set(GraphEdgeType.DerivedFrom), None, Policy, 1, None, 5).isLeft)
    assert(g.neighborsPage(r(1), Set(GraphEdgeType.SupportedBy), None, Policy, 1, None, 5).isLeft)
    assert(g.node("snapshot:dblp/2026-10-03").left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(rec.seen.size, 0)
  }

  test("node returns any loaded vertex with its label and loaded properties") {
    val (g, rec) = reader()
    val researcher = g.node(r(1)).toOption.flatten.get
    assertEquals(researcher.label, GraphNodeType.Researcher)
    assertEquals(researcher.properties("name"), ujson.Str("Researcher 1"))
    assertEquals(researcher.properties("sc_runId"), ujson.Str(GraphRun))
    assertEquals(g.node(w(2)).map(_.map(_.label)), Right(Some(GraphNodeType.Work)))
    assertEquals(
      g.node(mention(1, 1)).map(_.map(_.label)),
      Right(Some(GraphNodeType.AuthorMention))
    )
    assertEquals(g.node(w(9)), Right(None))
    assertEquals(rec.seen.map(_.text).distinct.toVector, Vector(CypherTemplates.NodeById))
    assertEquals(rec.seen.head.parameters("nodeId").str, r(1))
    assert(!rec.seen.head.text.contains(r(1)))
    val before = rec.seen.size
    assert(g.node("x' OR 1=1 //").left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(rec.seen.size, before)
  }

  test("node refuses a stored vertex whose label its ID does not allow") {
    val wrong = new CypherExecutor {
      def run(r: CypherRequest) = Right(Vector(ujson.Obj(
        "id" -> r.parameters("nodeId").str,
        "labels" -> ujson.Arr("Work"),
        "props" -> ujson.Obj()
      )))
    }
    val g = new GraphReader(wrong, GraphQueryBounds.of(10, 3, 1500).toOption.get)
    assert(g.node(r(1)).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test("neighbors of all loaded types: labels, directions, provenance and the policy filter") {
    val (g, rec) = reader()
    val page = g.neighborsPage(mention(1, 1), All, None, Policy, 1, None, 10).toOption.get
    assertEquals(
      page.items.map(h => (h.neighborId, h.edgeType, h.neighborLabel, h.direction)).toSet,
      Set(
        (w(1), GraphEdgeType.Authored, GraphNodeType.Work, EdgeDirection.Out),
        (r(0), GraphEdgeType.ResolvesTo, GraphNodeType.Researcher, EdgeDirection.Out)
      )
    )
    assert(page.items.forall(h =>
      h.hops == 1 && h.edgeProperties("sc_runId") == ujson.Str(GraphRun)
    ))
    assertEquals(page.next, None)
    // Seen from the work, the same AUTHORED relationship points in.
    val fromWork =
      g.neighborsPage(w(1), Set(GraphEdgeType.Authored), None, Policy, 1, None, 10).toOption.get
    assertEquals(
      fromWork.items.map(h => (h.neighborId, h.direction)),
      Vector((mention(1, 1), EdgeDirection.In))
    )
    // Another policy matches nothing.
    assertEquals(
      g.neighborsPage(r(1), All, None, "other-policy-v9", 1, None, 10).map(_.items),
      Right(Vector.empty)
    )
    // Template text is constant; every caller value is a parameter.
    val req = rec.seen.head
    assertEquals(req.templateId, "neighbors-page-v1")
    assertEquals(req.text, CypherTemplates.NeighborsPage)
    assertEquals(
      req.parameters("edgeTypes").arr.map(_.str).toVector,
      LoadedGraphSchema.EdgeTypes.map(_.wire)
    )
    assertEquals(req.parameters("limit").num.toInt, 11)
    assert(!req.text.contains(mention(1, 1)) && !req.text.contains("AUTHORED"))
  }

  test("keyset paging visits every neighbor relationship exactly once, in key order") {
    val (g, _) = reader()
    val full = g.neighborsPage(r(1), Coauthor, None, Policy, 1, None, 10).toOption.get.items
    // r(0) twice (Window and Window2 relationships), r(2) once.
    assertEquals(
      full.map(_.neighborId),
      Vector(r(0), r(0), r(2)).sorted(scholarchain.core.ids.IdOrdering)
    )
    assertEquals(full.map(_.edgeId).distinct.size, 3)
    (1 to 3).foreach { size =>
      val pages = allPages(g, r(1), Coauthor, None, size)
      assertEquals(pages.flatMap(_.items), full, s"page size $size")
      assert(pages.init.forall(_.items.size == size))
      assert(pages.forall(_.items.size <= size))
      assertEquals(pages.last.next, None)
    }
  }

  test("a window restricts COAUTHORED_WITH only; other types stay unwindowed") {
    val (g, rec) = reader()
    val w2 = g.neighborsPage(r(1), Coauthor, Some(Window2), Policy, 1, None, 10).toOption.get
    assertEquals(w2.items.map(_.edgeId), Vector(e01w2.edgeId))
    val w1 = g.neighborsPage(r(1), Coauthor, Some(Window), Policy, 1, None, 10).toOption.get
    assertEquals(w1.items.map(_.edgeId).toSet, Set(e01.edgeId, e12.edgeId))
    val mixed = g.neighborsPage(r(0), All, Some(Window2), Policy, 1, None, 10).toOption.get
    assertEquals(
      mixed.items.map(h => (h.edgeType, h.neighborId)).toSet,
      Set((GraphEdgeType.CoauthoredWith, r(1)), (GraphEdgeType.ResolvesTo, mention(1, 1)))
    )
    val req = rec.seen.last
    assertEquals(req.text, CypherTemplates.NeighborsPageInWindow)
    assertEquals(req.parameters("windowedEdgeType").str, "COAUTHORED_WITH")
    assertEquals(req.parameters("windowStartYear").num.toInt, Window2.startYear)
  }

  test("bounds and inputs are refused before any request exists") {
    val (g, rec) = reader(maxLimit = 4)
    def bad(r: Either[StorageError, NeighborPage]): Unit =
      assert(r.left.exists(_.isInstanceOf[StorageError.Invalid]), r)
    bad(g.neighborsPage(r(1), Coauthor, None, Policy, 2, None, 2)) // depth > 1
    bad(g.neighborsPage(r(1), Coauthor, None, Policy, 0, None, 2))
    bad(g.neighborsPage(r(1), Coauthor, None, Policy, 1, None, 5)) // limit > maxLimit
    bad(g.neighborsPage(r(1), Coauthor, None, Policy, 1, None, 0))
    bad(g.neighborsPage(r(1), Set.empty, None, Policy, 1, None, 2))
    bad(g.neighborsPage(r(1), Coauthor, Some(TimeWindow(2026, 2015)), Policy, 1, None, 2))
    bad(g.neighborsPage(r(1), Set(GraphEdgeType.Authored), Some(Window), Policy, 1, None, 2))
    bad(g.neighborsPage(r(1), Coauthor, None, "Policy; DROP", 1, None, 2))
    bad(g.neighborsPage("x' OR 1=1", Coauthor, None, Policy, 1, None, 2))
    assertEquals(rec.seen.size, 0)
    // The limit bound is inclusive.
    assert(g.neighborsPage(r(1), Coauthor, None, Policy, 1, None, 4).isRight)
  }

  test("neighbor keys are opaque, canonical and validated; tampering is refused") {
    val (g, _) = reader()
    val first = g.neighborsPage(r(1), Coauthor, None, Policy, 1, None, 1).toOption.get
    val key = first.next.get
    val wire = key.encode
    assert(wire.startsWith("nk1.") && !wire.contains(r(0)))
    assertEquals(NeighborKey.decode(wire), Right(key))
    assert(NeighborKey.decode(wire + "A").isLeft)
    assert(NeighborKey.decode(wire.replace("nk1.", "nk2.")).isLeft)
    assert(NeighborKey.decode("nk1.!!!").isLeft)
    val forged = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(
      s"x' OR 1=1\t${e01.edgeId}".getBytes("UTF-8")
    )
    assert(NeighborKey.decode("nk1." + forged).isLeft)
    assert(NeighborKey.decode("nk1." + "A" * 3000).isLeft)
    assert(NeighborKey.of(r(0), "not-an-edge").isLeft)
    // The next page starts strictly after the key.
    val second = g.neighborsPage(r(1), Coauthor, None, Policy, 1, Some(key), 1).toOption.get
    assert(second.items.head.edgeId != first.items.head.edgeId)
  }

  test("results that violate the request are CORRUPT, not passed on") {
    def withRows(rows: Vector[ujson.Obj]) =
      new GraphReader(
        new CypherExecutor { def run(r: CypherRequest) = Right(rows) },
        GraphQueryBounds.of(10, 3, 1500).toOption.get
      )
    def row(n: String, label: String, edge: String, t: String, policy: String = Policy) = ujson.Obj(
      "neighborId" -> n,
      "neighborLabels" -> ujson.Arr(label),
      "edgeId" -> edge,
      "edgeType" -> t,
      "edgeProps" -> ujson.Obj("policyVersion" -> policy),
      "neighborProps" -> ujson.Obj()
    )
    val ok = row(r(0), "Researcher", e01.edgeId, "COAUTHORED_WITH")
    assert(withRows(Vector(ok)).neighborsPage(r(1), Coauthor, None, Policy, 1, None, 5).isRight)
    val corrupt = Vector(
      Vector(row(r(0), "Researcher", e01.edgeId, "AUTHORED")), // type not requested
      Vector(row(r(0), "Work", e01.edgeId, "COAUTHORED_WITH")), // label the ID does not allow
      Vector(row(r(0), "Researcher", "edge-bad", "COAUTHORED_WITH")), // malformed edge ID
      Vector(row(r(0), "Researcher", e01.edgeId, "COAUTHORED_WITH", "other-v1")), // other policy
      Vector(ok, ok), // not strictly ascending
      Vector.fill(7)(ok) // more than limit + 1 rows
    )
    corrupt.foreach { rows =>
      val r2 = withRows(rows).neighborsPage(r(1), Coauthor, None, Policy, 1, None, 5)
      assert(r2.left.exists(_.isInstanceOf[StorageError.Corrupt]), rows.toString)
    }
    // A row outside the requested window is CORRUPT too.
    val inWindow =
      withRows(Vector(ok)).neighborsPage(r(1), Coauthor, Some(Window), Policy, 1, None, 5)
    assert(inWindow.left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test("the new templates are read-only, parameterized and LIMIT-bounded like every template") {
    Vector(
      CypherTemplates.NodeById,
      CypherTemplates.NeighborsPage,
      CypherTemplates.NeighborsPageInWindow
    )
      .foreach { t =>
        assert(CypherTemplates.all.contains(t))
        assert(t.startsWith("MATCH ") && t.endsWith("LIMIT $limit"), t)
        assert(!t.contains("'") && !t.contains("\""), t)
        assert(!t.contains("*"), s"no variable-length expansion: $t")
      }
  }
}
