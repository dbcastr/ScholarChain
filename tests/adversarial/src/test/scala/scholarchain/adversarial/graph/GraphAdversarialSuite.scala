package scholarchain.adversarial.graph

import scholarchain.adversarial.support.GraphWorld.*
import scholarchain.adversarial.support.ServiceHarness
import scholarchain.adversarial.support.ServiceHarness.{enc, errorCode}
import scholarchain.core.model.TimeWindow
import scholarchain.storage.common.{RejectCode, StorageError}
import scholarchain.storage.neptune.{InMemoryGraph, NeptuneLoadPlan}

/**
 * Known graphs through the runtime graph port: Spark export rows (data contract) -> storage's
 * NeptuneLoadPlanner -> openCypher CSV -> InMemoryGraph (the openCypher semantics of the runtime
 * templates) -> GraphReader. Covers empty and disconnected graphs, distinct degree, component
 * membership (path existence), bounded shortest paths, coauthor edges with unresolved or
 * conflicting endpoints, and Neptune timeouts at the storage and API layers.
 *
 * Bridges and k-core values are computed only by the Spark job (Scala 2.13, `sparkAnalytics`),
 * which these Scala 3 tests cannot reach; see the test-engineer report.
 */
class GraphAdversarialSuite extends munit.FunSuite {

  private val W = TimeWindow(2015, 2026)

  private def codesOf(p: NeptuneLoadPlan, key: String): Vector[String] =
    p.rejects.filter(_.recordKey == key).flatMap(_.codes).distinct.sorted

  // ---------------------------------------------------------------------------------------------
  // Empty and disconnected graphs
  // ---------------------------------------------------------------------------------------------

  test(
    "empty graph: an empty export plans to an empty graph and every read is empty, not an error"
  ) {
    val p = plan(Vector.empty, Vector.empty, Vector.empty).fold(e => fail(e), identity)
    assertEquals(p.nodeFiles, Vector.empty)
    assertEquals(p.relationshipFiles, Vector.empty)
    assertEquals(p.rejects, Vector.empty)
    val r = reader(p)
    val a = rid("A")
    val b = rid("B")
    assertEquals(r.node(a), Right(None))
    assertEquals(r.researcher(a), Right(None))
    assertEquals(r.directCoauthors(a, W, Policy, 10), Right(Vector.empty))
    assertEquals(r.paths(a, b, W, Policy, 6, 10), Right(Vector.empty))
  }

  test("empty graph over the API: node and neighbors of an absent researcher are 404 NOT_FOUND") {
    val p = plan(Vector.empty, Vector.empty, Vector.empty).fold(e => fail(e), identity)
    val api = new ServiceHarness.GraphApi(reader(p))
    val a = enc(rid("A"))
    val n = api.get(s"/v1/graph/nodes/$a")
    assertEquals(n.status, 404, n.body)
    assertEquals(errorCode(n), "NOT_FOUND")
    val nb = api.get(s"/v1/graph/nodes/$a/neighbors")
    assertEquals(nb.status, 404, nb.body)
    assertEquals(errorCode(nb), "NOT_FOUND")
  }

  // Known graph G1: path A-B-C-D-E, a separate component X-Y, an isolated researcher Z.
  private val g1 = Spec(
    Vector("A", "B", "C", "D", "E", "X", "Y", "Z"),
    Vector("A" -> "B", "B" -> "C", "C" -> "D", "D" -> "E", "X" -> "Y")
  )
  private lazy val g1Plan = planOf(g1)
  private lazy val g1Reader = reader(g1Plan)
  private def id(l: String) = g1.ids(l)

  test("G1 plans every vertex and relationship and rejects nothing") {
    assertEquals(g1Plan.rejects, Vector.empty)
    assertEquals(g1Plan.stats.nodesByLabel, Map("Researcher" -> 8, "Work" -> 5))
    assertEquals(g1Plan.stats.relationshipsByType, Map("COAUTHORED_WITH" -> 5))
  }

  test("distinct degree: direct coauthors are exactly the known neighbors (0, 1 and 2)") {
    def coauthors(l: String): Set[String] =
      g1Reader.directCoauthors(id(l), W, Policy, 100).fold(
        e => fail(e.toString),
        _.map(_.coauthorId)
      ).toSet
    assertEquals(coauthors("A"), Set(id("B")))
    assertEquals(coauthors("B"), Set(id("A"), id("C")))
    assertEquals(coauthors("C"), Set(id("B"), id("D")))
    assertEquals(coauthors("E"), Set(id("D")))
    assertEquals(coauthors("X"), Set(id("Y")))
    assertEquals(coauthors("Z"), Set.empty[String])
    // The isolated researcher is still a loaded vertex (degree 0 is not "unknown researcher").
    assertEquals(g1Reader.node(id("Z")).map(_.map(_.label.wire)), Right(Some("Researcher")))
  }

  test("distinct degree counts each coauthor once although the edge has several joint works") {
    val a = rid("P")
    val b = rid("Q")
    val e = Edge(a, b, Vector(wid("P1") -> 2016, wid("P2") -> 2018, wid("P3") -> 2020), 2015, 2026)
    val nodes = Vector(researcherNode(a, "P"), researcherNode(b, "Q")) ++
      e.works.map { case (w, y) => workNode(w, w, y) }
    val p = plan(nodes, Vector(coauthorRow(e)), supportRows(e)).fold(x => fail(x), identity)
    assertEquals(p.rejects, Vector.empty)
    val hits = reader(p).directCoauthors(a, W, Policy, 10).fold(x => fail(x.toString), identity)
    assertEquals(hits.map(_.coauthorId), Vector(b))
    assertEquals(hits.map(_.jointPublicationCount), Vector(3L))
    assertEquals(
      hits.map(h => (h.firstCollaborationYear, h.lastCollaborationYear)),
      Vector((2016, 2020))
    )
  }

  test("shortest path: A to E is the single 4-hop path, in node order, with its edge IDs") {
    val hits =
      g1Reader.paths(id("A"), id("E"), W, Policy, 6, 10).fold(e => fail(e.toString), identity)
    assertEquals(hits.size, 1)
    assertEquals(hits.head.hops, 4)
    assertEquals(hits.head.researcherPath, Vector("A", "B", "C", "D", "E").map(id))
    assertEquals(hits.head.edgeIds, g1.built.take(4).map(_.edgeId))
    // Reversed direction gives the reversed path (undirected edges).
    val back =
      g1Reader.paths(id("E"), id("A"), W, Policy, 6, 10).fold(e => fail(e.toString), identity)
    assertEquals(back.map(_.researcherPath), Vector(Vector("E", "D", "C", "B", "A").map(id)))
  }

  test("bounded depth: a 4-hop shortest path is not found at maxDepth 3, and is found at 4") {
    assertEquals(g1Reader.paths(id("A"), id("E"), W, Policy, 3, 10), Right(Vector.empty))
    assertEquals(
      g1Reader.paths(id("A"), id("E"), W, Policy, 4, 10).map(_.map(_.hops)),
      Right(Vector(4))
    )
  }

  test("components: researchers in different components have no path at any served depth") {
    (1 to 6).foreach { d =>
      assertEquals(
        g1Reader.paths(id("A"), id("X"), W, Policy, d, 10),
        Right(Vector.empty),
        s"depth $d"
      )
      assertEquals(
        g1Reader.paths(id("A"), id("Z"), W, Policy, d, 10),
        Right(Vector.empty),
        s"depth $d"
      )
    }
    assertEquals(
      g1Reader.paths(id("X"), id("Y"), W, Policy, 1, 10).map(_.map(_.hops)),
      Right(Vector(1))
    )
  }

  test("a path never jumps windows: the same pair in another window has no edge and no path") {
    assertEquals(
      g1Reader.directCoauthors(id("A"), TimeWindow(2020, 2026), Policy, 10),
      Right(Vector.empty)
    )
    assertEquals(
      g1Reader.paths(id("A"), id("B"), TimeWindow(2020, 2026), Policy, 6, 10),
      Right(Vector.empty)
    )
    assertEquals(
      g1Reader.paths(id("A"), id("B"), W, "coauthor-graph-v9", 6, 10),
      Right(Vector.empty)
    )
  }

  test("shortest paths in a 4-cycle: both 2-hop paths, shortest first, deterministic order") {
    val sq =
      Spec(Vector("A", "B", "C", "D"), Vector("A" -> "B", "B" -> "C", "C" -> "D", "D" -> "A"))
    val r = reader(planOf(sq))
    val hits =
      r.paths(sq.ids("A"), sq.ids("C"), W, Policy, 6, 10).fold(e => fail(e.toString), identity)
    assertEquals(hits.map(_.hops), Vector(2, 2))
    assertEquals(
      hits.map(_.researcherPath.map(x => sq.ids.find(_._2 == x).get._1)).toSet,
      Set(Vector("A", "B", "C"), Vector("A", "D", "C"))
    )
    assertEquals(
      r.paths(sq.ids("A"), sq.ids("C"), W, Policy, 6, 10),
      Right(hits),
      "same order again"
    )
  }

  test("barbell: every path between the two triangles crosses the single bridge edge C-D") {
    val bb = Spec(
      Vector("A", "B", "C", "D", "E", "F"),
      Vector("A" -> "B", "B" -> "C", "A" -> "C", "C" -> "D", "D" -> "E", "E" -> "F", "D" -> "F")
    )
    val bridge = bb.built(3).edgeId
    val r = reader(planOf(bb))
    val hits =
      r.paths(bb.ids("A"), bb.ids("F"), W, Policy, 6, 100).fold(e => fail(e.toString), identity)
    assert(hits.nonEmpty)
    assert(hits.forall(_.edgeIds.contains(bridge)), hits.toString)
    assertEquals(hits.head.hops, 3)
  }

  test("self-paths and malformed IDs are refused before any query") {
    assert(g1Reader.paths(
      id("A"),
      id("A"),
      W,
      Policy,
      3,
      10
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(g1Reader.paths(
      "orcid:bad",
      id("A"),
      W,
      Policy,
      3,
      10
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(g1Reader.paths(
      id("A"),
      id("E"),
      W,
      Policy,
      7,
      10
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(g1Reader.directCoauthors(
      id("A"),
      W,
      Policy,
      1001
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
  }

  test("large team: a 60-author paper's 1770 edges load, degree is exact, reads stay bounded") {
    val n = 60
    val labels = (1 to n).map(i => s"T$i").toVector
    val ids = labels.map(l => l -> rid(l)).toMap
    val team = wid("TEAM")
    val edges = for { i <- 0 until n; j <- i + 1 until n } yield Edge(
      ids(labels(i)),
      ids(labels(j)),
      Vector(team -> 2021),
      2015,
      2026
    )
    val nodes = labels.map(l => researcherNode(ids(l), l)) :+ workNode(team, "Big team paper", 2021)
    val p = plan(
      nodes,
      edges.map(coauthorRow).toVector,
      edges.flatMap(e => supportRows(e)).toVector
    ).fold(e => fail(e), identity)
    assertEquals(p.rejects, Vector.empty)
    assertEquals(p.stats.relationshipsByType, Map("COAUTHORED_WITH" -> 1770))
    val r = reader(p)
    assertEquals(r.directCoauthors(ids("T1"), W, Policy, 100).map(_.size), Right(59))
    assertEquals(
      r.directCoauthors(ids("T1"), W, Policy, 10).map(_.size),
      Right(10),
      "LIMIT is applied"
    )
    assert(
      r.directCoauthors(
        ids("T1"),
        W,
        Policy,
        2000
      ).left.exists(_.isInstanceOf[StorageError.Invalid]),
      "refused, not clipped"
    )
    assertEquals(
      r.paths(ids("T1"), ids("T60"), W, Policy, 1, 10).map(_.map(_.hops)),
      Right(Vector(1))
    )
  }

  // ---------------------------------------------------------------------------------------------
  // Coauthor edges with unresolved or conflicting researcher endpoints
  // ---------------------------------------------------------------------------------------------

  private val a = rid("EA")
  private val b = rid("EB")
  private val c = rid("EC")
  private val w1 = wid("EW1")
  private val baseNodes =
    Vector(researcherNode(a, "A"), researcherNode(b, "B"), workNode(w1, "T", 2020))

  test("unresolved endpoint: an edge to a researcher that is not a vertex is MISSING_ENDPOINT") {
    val e = Edge(a, c, Vector(w1 -> 2020), 2015, 2026)
    val p = plan(baseNodes, Vector(coauthorRow(e)), supportRows(e)).fold(x => fail(x), identity)
    assertEquals(codesOf(p, e.edgeId), Vector(RejectCode.MissingEndpoint))
    assertEquals(p.stats.relationshipsByType.getOrElse("COAUTHORED_WITH", 0), 0)
    val g = InMemoryGraph.fromPlan(p, 1000)
    assertEquals(g.relationships.size, 0, "no dangling relationship reaches the graph")
  }

  test("conflicting vertex versions: both versions are rejected and the edge loses its endpoint") {
    val e = Edge(a, b, Vector(w1 -> 2020), 2015, 2026)
    val nodes = baseNodes :+ researcherNode(b, "B (other version)")
    val p = plan(nodes, Vector(coauthorRow(e)), supportRows(e)).fold(x => fail(x), identity)
    assertEquals(codesOf(p, b), Vector(RejectCode.ConflictingDuplicate))
    assertEquals(p.rejects.count(_.recordKey == b), 2)
    assertEquals(codesOf(p, e.edgeId), Vector(RejectCode.MissingEndpoint))
    assertEquals(p.stats.nodesByLabel.get("Researcher"), Some(1))
  }

  test("conflicting edge versions under one edge ID are all rejected; identical copies collapse") {
    val e = Edge(a, b, Vector(w1 -> 2020), 2015, 2026)
    val row = coauthorRow(e)
    val dup = plan(baseNodes, Vector(row, row), supportRows(e)).fold(x => fail(x), identity)
    assertEquals(dup.rejects, Vector.empty)
    assertEquals(dup.stats.duplicatesCollapsed, 1)
    assertEquals(dup.stats.relationshipsByType, Map("COAUTHORED_WITH" -> 1))
    val other = ujson.copy(row).asInstanceOf[ujson.Obj]
    other("lastCollaborationYear") = 2020
    other("firstCollaborationYear") = 2016
    val conflict = plan(baseNodes, Vector(row, other), supportRows(e)).fold(x => fail(x), identity)
    assertEquals(codesOf(conflict, e.edgeId), Vector(RejectCode.ConflictingDuplicate))
    assertEquals(conflict.stats.relationshipsByType.getOrElse("COAUTHORED_WITH", 0), 0)
  }

  test("self-pairs and non-canonical endpoint order are contract violations, never loaded") {
    val e = Edge(a, b, Vector(w1 -> 2020), 2015, 2026)
    val self = ujson.copy(coauthorRow(e)).asInstanceOf[ujson.Obj]
    self("researcherB") = e.ra
    val reversed = ujson.copy(coauthorRow(e)).asInstanceOf[ujson.Obj]
    reversed("researcherA") = e.rb
    reversed("researcherB") = e.ra
    val p = plan(baseNodes, Vector(self, reversed), supportRows(e)).fold(x => fail(x), identity)
    assertEquals(p.rejects.map(_.codes), Vector.fill(2)(Vector(RejectCode.ContractViolation)))
    assertEquals(p.stats.relationshipsByType.getOrElse("COAUTHORED_WITH", 0), 0)
  }

  test("an edge whose edgeId is not its pair's stable ID is rejected (IdMismatch)") {
    val e = Edge(a, b, Vector(w1 -> 2020), 2015, 2026)
    val forged = ujson.copy(coauthorRow(e)).asInstanceOf[ujson.Obj]
    forged("edgeId") = Edge(a, c, Vector(w1 -> 2020), 2015, 2026).edgeId
    val p = plan(baseNodes, Vector(forged), supportRows(e)).fold(x => fail(x), identity)
    assertEquals(p.rejects.flatMap(_.codes), Vector(RejectCode.ContractViolation))
    assert(p.rejects.head.detail.contains("edgeId=ID_MISMATCH"), p.rejects.head.detail)
  }

  test("an edge without supporting-work rows is MISSING_EVIDENCE") {
    val e = Edge(a, b, Vector(w1 -> 2020), 2015, 2026)
    val p = plan(baseNodes, Vector(coauthorRow(e)), Vector.empty).fold(x => fail(x), identity)
    assertEquals(codesOf(p, e.edgeId), Vector(RejectCode.MissingEvidence))
  }

  test("supporting-work rows that name another researcher pair do not back the edge") {
    // The edge is A-B, but its supporting-work rows (same edgeId) claim the pair A-C: the evidence
    // list belongs to another collaboration, so the A-B edge has no traceable supporting work.
    val e = Edge(a, b, Vector(w1 -> 2020), 2015, 2026)
    val (x, y) = if (scholarchain.core.ids.IdOrdering.compare(a, c) < 0) (a, c) else (c, a)
    val nodes = baseNodes :+ researcherNode(c, "C")
    val p =
      plan(nodes, Vector(coauthorRow(e)), supportRows(e, Some(x -> y))).fold(x => fail(x), identity)
    assertEquals(
      p.stats.relationshipsByType.getOrElse("COAUTHORED_WITH", 0),
      0,
      s"edge loaded although its supporting rows name ($x, $y): rejects=${p.rejects}"
    )
  }

  test("supporting-work rows of another window do not back the edge") {
    val e = Edge(a, b, Vector(w1 -> 2020), 2015, 2026)
    val rows = supportRows(e).map { r =>
      val o = ujson.copy(r).asInstanceOf[ujson.Obj]
      o("windowStartYear") = 2020
      o
    }
    val p = plan(baseNodes, Vector(coauthorRow(e)), rows).fold(x => fail(x), identity)
    assertEquals(
      p.stats.relationshipsByType.getOrElse("COAUTHORED_WITH", 0),
      0,
      s"edge 2015-2026 loaded from 2020-2026 supporting rows: rejects=${p.rejects}"
    )
  }

  test("a row of another run is RUN_MISMATCH and never loaded") {
    val e = Edge(a, b, Vector(w1 -> 2020), 2015, 2026)
    val row = ujson.copy(coauthorRow(e)).asInstanceOf[ujson.Obj]
    val other = "run-" + "e" * 64
    row("runId") = other
    row("provenance").obj("runId") = other
    val p = plan(baseNodes, Vector(row), supportRows(e)).fold(x => fail(x), identity)
    assertEquals(codesOf(p, e.edgeId), Vector(RejectCode.RunMismatch))
  }

  test("an inverted window (start > end) is a contract violation") {
    val e = Edge(a, b, Vector(w1 -> 2020), 2015, 2026)
    val row = ujson.copy(coauthorRow(e)).asInstanceOf[ujson.Obj]
    row("windowStartYear") = 2027
    val p = plan(baseNodes, Vector(row), supportRows(e)).fold(x => fail(x), identity)
    assertEquals(p.rejects.flatMap(_.codes).distinct, Vector(RejectCode.ContractViolation))
  }

  test("the planner refuses a partial plan when the input exceeds maxRecords") {
    val r = plan(g1.nodes, g1.coauthors, g1.supporting, maxRecords = 5)
    assert(r.left.exists(_.contains("maxRecords")), r.toString)
  }

  test("the plan is independent of row order (same planHash and files)") {
    val p1 = planOf(g1)
    val p2 = plan(
      g1.nodes.reverse,
      g1.coauthors.reverse,
      g1.supporting.reverse
    ).fold(e => fail(e), identity)
    assertEquals(p2.planHash, p1.planHash)
    assertEquals(p2.nodeFiles.map(_.content), p1.nodeFiles.map(_.content))
  }

  // ---------------------------------------------------------------------------------------------
  // Neptune timeout
  // ---------------------------------------------------------------------------------------------

  private val clique = Spec(
    (1 to 12).map(i => s"K$i").toVector,
    (for { i <- 1 to 12; j <- i + 1 to 12 } yield s"K$i" -> s"K$j").toVector
  )

  test("Neptune timeout: an exhausted path-expansion budget is TIMEOUT, never a partial answer") {
    val r = reader(planOf(clique), maxExpansions = 50)
    val out = r.paths(clique.ids("K1"), clique.ids("K12"), W, Policy, 6, 10)
    assert(out.left.exists(_.isInstanceOf[StorageError.Timeout]), out.toString)
    assert(out.left.exists(!_.retryable), "a timeout is the answer, not retried")
  }

  test("Neptune timeout over the API: 504 TIMEOUT, retryable, no store text in the body") {
    val f = new Failing(StorageError.Timeout("neptune-reader.cluster-xyz.internal:8182 timed out"))
    val api = new ServiceHarness.GraphApi(new scholarchain.storage.neptune.GraphReader(f, bounds()))
    val r = api.get(s"/v1/graph/nodes/${enc(rid("A"))}")
    assertEquals(r.status, 504, r.body)
    assertEquals(errorCode(r), "TIMEOUT")
    assertEquals(ujson.read(r.body)("error")("retryable").bool, true)
    assert(!r.body.contains("neptune-reader"), r.body)
    assert(!r.body.contains("8182"), r.body)
  }

  test("repeated Neptune timeouts open the circuit: later calls fail fast without a query") {
    val f = new Failing(StorageError.Timeout("slow"))
    val api = new ServiceHarness.GraphApi(
      new scholarchain.storage.neptune.GraphReader(f, bounds()),
      threshold = 3
    )
    val target = s"/v1/graph/nodes/${enc(rid("A"))}"
    (1 to 3).foreach(_ => assertEquals(api.get(target).status, 504))
    val calls = f.calls
    val open = api.get(target)
    assertEquals(open.status, 503, open.body)
    assertEquals(errorCode(open), "CIRCUIT_OPEN")
    assertEquals(ServiceHarness.header(open, "Retry-After"), Some("1"))
    assertEquals(f.calls, calls, "an open breaker never reaches Neptune")
  }

  test("a Neptune query that hangs is cut at the graph time limit with 504 TIMEOUT") {
    val slow = new Slow(InMemoryGraph.fromPlan(g1Plan, 1000), 3000L)
    val api = new ServiceHarness.GraphApi(
      new scholarchain.storage.neptune.GraphReader(slow, bounds()),
      timeoutMs = 200L
    )
    val t0 = System.nanoTime()
    val r = api.get(s"/v1/graph/nodes/${enc(id("A"))}")
    val ms = (System.nanoTime() - t0) / 1000000L
    assertEquals(r.status, 504, r.body)
    assertEquals(errorCode(r), "TIMEOUT")
    assert(ms < 2500L, s"took $ms ms; the 200 ms limit was not enforced")
  }

  test("Neptune throttling over the API is 503 OVERLOADED (retryable), not a 500") {
    val f = new Failing(StorageError.Throttled("ThrottlingException"))
    val api = new ServiceHarness.GraphApi(new scholarchain.storage.neptune.GraphReader(f, bounds()))
    val r = api.get(s"/v1/graph/nodes/${enc(rid("A"))}/neighbors")
    assertEquals(r.status, 503, r.body)
    assertEquals(errorCode(r), "OVERLOADED")
  }
}
