package scholarchain.services.routes

import java.nio.charset.StandardCharsets
import java.util.Base64

import scholarchain.services.ServiceFixtures.{downstream, json, service}
import scholarchain.services.app.{GraphService, GraphSettings}
import scholarchain.services.http.ApiResponse
import scholarchain.services.ops.Metrics
import scholarchain.services.runtime.ApiBackend
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.neptune.{CypherExecutor, CypherRequest, GraphQueryBounds, GraphReader}

/**
 * Graph exploration over storage's `InMemoryGraph`, loaded from the bulk loader's own CSV output
 * (storage's graph fixtures): researchers r(0)..r(5), works, one author mention; r(1) has coauthors
 * r(0) (in two windows) and r(2); mention m(1,1) AUTHORED w(1) and RESOLVES_TO r(0).
 */
class GraphRoutesSuite extends munit.FunSuite {
  import StorageFixtures.*

  private final class Recording(inner: CypherExecutor) extends CypherExecutor {
    val seen = scala.collection.mutable.ArrayBuffer.empty[CypherRequest]
    @volatile var failWith: Option[StorageError] = None
    def run(r: CypherRequest): Either[StorageError, Vector[ujson.Obj]] = synchronized {
      seen += r
      failWith.map(Left(_)).getOrElse(inner.run(r))
    }
  }

  private final class World(maxPageSize: Int = 3, threshold: Int = 3) {
    val graph = new Recording(scholarchain.services.GraphFixture.graph())
    val metrics = new Metrics("graph-api")
    val reader = new GraphReader(graph, GraphQueryBounds.of(50, 6, 2000).toOption.get)
    val settings = GraphSettings(Vector(Window, Window2), Policy, 2, maxPageSize, 1000L)
    val store = downstream("graph-store", metrics, threshold)
    val svc = service(ApiBackend.Graph(new GraphService(reader, store, settings)), metrics)
    def get(target: String): ApiResponse = svc.call("GET", target)
  }

  private def code(r: ApiResponse): String = json(r)("error")("code").str
  private def enc(s: String): String = java.net.URLEncoder.encode(s, StandardCharsets.UTF_8)
  private def nb(id: String) = s"/v1/graph/nodes/${enc(id)}/neighbors"

  private def allPages(g: World, base: String): Vector[ujson.Value] = {
    val pages = Vector.newBuilder[ujson.Value]
    var next: Option[String] = None
    var guard = 0
    while (guard == 0 || (next.isDefined && guard < 20)) {
      val sep = if (base.contains("?")) "&" else "?"
      val r = g.get(base + next.map(c => s"${sep}cursor=$c").getOrElse(""))
      assertEquals(r.status, 200, r.body)
      val b = json(r)
      pages += b
      next = b("nextCursor").strOpt
      guard += 1
    }
    pages.result()
  }

  test("node lookup serves every loaded label; unknown nodes are 404; malformed IDs are 400") {
    val g = new World
    val r1 = json(g.get(s"/v1/graph/nodes/${enc(r(1))}"))
    assertEquals(r1("schemaVersion").str, "graph-node-v1")
    assertEquals(r1("nodeType").str, "Researcher")
    assertEquals(r1("properties")("name").str, "Researcher 1")
    assertEquals(r1("properties")("sc_runId").str, GraphRun, "loader provenance is returned")
    assertEquals(json(g.get(s"/v1/graph/nodes/${enc(w(2))}"))("nodeType").str, "Work")
    assertEquals(
      json(g.get(s"/v1/graph/nodes/${enc(mention(1, 1))}"))("nodeType").str,
      "AuthorMention"
    )
    assertEquals(g.get(s"/v1/graph/nodes/${enc(w(9))}").status, 404)
    assertEquals(g.get("/v1/graph/nodes/not-a-node").status, 400)
    assertEquals(g.get(s"/v1/graph/nodes/${enc("snapshot:dblp/2026-10-03")}").status, 400)
    assert(g.graph.seen.forall(_.templateId == "node-by-id-v1"))
  }

  test("neighbors of every loaded edge type, keyset-paged with a cursor, each relationship once") {
    val g = new World
    val pages = allPages(g, s"${nb(r(1))}?pageSize=1")
    val items = pages.flatMap(_("items").arr)
    assertEquals(pages.size, 3)
    assert(pages.init.forall(!_("nextCursor").isNull) && pages.last("nextCursor").isNull)
    assertEquals(items.map(_("edgeId").str).distinct.size, items.size, "no repeats")
    assertEquals(
      items.map(i => i("nodeId").str).sorted,
      Vector(r(0), r(0), r(2)).sorted,
      "r(0) twice: one relationship per window"
    )
    assert(items.forall(i => i("edgeType").str == "COAUTHORED_WITH"))
    assert(items.forall(i => i("direction").str == "UNDIRECTED"))
    assert(items.forall(_("edgeProperties")("policyVersion").str == Policy))
    assert(pages.forall(_("window").isNull))
    assertEquals(
      pages.head("edgeTypes").arr.map(_.str).toVector,
      Vector(
        "COAUTHORED_WITH",
        "AUTHORED",
        "RESOLVES_TO",
        "PUBLISHED_IN",
        "AFFILIATED_WITH",
        "HAS_TOPIC"
      )
    )
    val mention11 = allPages(g, s"${nb(mention(1, 1))}?pageSize=3").flatMap(_("items").arr)
    assertEquals(
      mention11.map(i => (i("nodeId").str, i("edgeType").str, i("direction").str)).toSet,
      Set((w(1), "AUTHORED", "OUT"), (r(0), "RESOLVES_TO", "OUT"))
    )
    val templates = g.graph.seen.map(_.templateId).distinct.toSet
    assertEquals(templates, Set("neighbors-page-v1"))
    assert(g.graph.seen.forall(_.parameters("limit").num <= 4), "limit is pageSize + 1")
  }

  test("a window restricts COAUTHORED_WITH to that configured window") {
    val g = new World
    val r = json(g.get(s"${nb(StorageFixtures.r(1))}?window=2020-2026&edgeType=COAUTHORED_WITH"))
    assertEquals(r("window"), ujson.Obj("startYear" -> 2020, "endYear" -> 2026))
    assertEquals(r("items").arr.map(_("nodeId").str).toVector, Vector(StorageFixtures.r(0)))
    assertEquals(g.graph.seen.last.templateId, "neighbors-page-window-v1")
  }

  test("tampered, foreign, or malformed cursors are 400") {
    val g = new World
    val base = nb(r(1))
    val cursor = json(g.get(s"$base?pageSize=1"))("nextCursor").str
    val decoded =
      ujson.read(new String(Base64.getUrlDecoder.decode(cursor), StandardCharsets.UTF_8)).obj
    def reencode(f: ujson.Obj => Unit): String = {
      val copy = ujson.read(ujson.write(decoded)).asInstanceOf[ujson.Obj]
      f(copy)
      Base64.getUrlEncoder.withoutPadding().encodeToString(
        ujson.write(copy).getBytes(StandardCharsets.UTF_8)
      )
    }
    Vector(
      s"$base?pageSize=1&cursor=${reencode(_("after") = "nk1.AAAA")}",
      s"$base?pageSize=1&cursor=${reencode(_("node") = r(2))}",
      s"$base?pageSize=1&cursor=${reencode(o => { val _ = o.value.remove("sum") })}",
      s"$base?pageSize=2&cursor=$cursor",
      s"$base?pageSize=1&edgeType=COAUTHORED_WITH&cursor=$cursor",
      s"$base?pageSize=1&window=2020-2026&cursor=$cursor",
      s"${nb(r(2))}?pageSize=1&cursor=$cursor",
      s"$base?pageSize=1&cursor=not-base64!!",
      s"$base?pageSize=1&cursor=${"A" * 3100}"
    ).foreach { t =>
      val r = g.get(t)
      assertEquals(r.status, 400, t)
      assertEquals(json(r)("error")("details")(0)("field").str, "cursor", t)
    }
  }

  test("depth, edge types, window, and page size are bounded and validated at their limits") {
    val g = new World(maxPageSize = 3)
    val base = nb(r(1))
    Vector(
      "depth=0",
      "depth=2",
      "depth=x",
      "pageSize=0",
      "pageSize=4",
      "edgeType=FRIEND_OF",
      "window=2026-2015",
      "window=x",
      "window=2015-2026&edgeType=AUTHORED"
    ).foreach { q =>
      val r = g.get(s"$base?$q")
      assertEquals(r.status, 400, q)
      assertEquals(code(r), "INVALID_REQUEST", q)
    }
    Vector("edgeType=DERIVED_FROM", "edgeType=SUPPORTED_BY", "window=2010-2026").foreach { q =>
      val r = g.get(s"$base?$q")
      assertEquals(r.status, 422, q)
      assertEquals(code(r), "UNSUPPORTED_CONSTRAINT", q)
    }
    assertEquals(g.graph.seen.size, 0, "nothing invalid reaches the graph")
    val atLimits = g.get(s"$base?depth=1&pageSize=3&window=2015-2026&edgeType=COAUTHORED_WITH")
    assertEquals(atLimits.status, 200)
    assertEquals(json(atLimits)("depth").num, 1.0)
    assertEquals(g.get(s"${nb(w(9))}").status, 404, "an empty first page checks the node")
  }

  test("a graph timeout is 504 and repeated failures open the graph breaker") {
    val g = new World
    g.graph.failWith = Some(StorageError.Timeout("neptune query budget"))
    val r = g.get(nb(StorageFixtures.r(1)))
    assertEquals(r.status, 504)
    assertEquals(code(r), "TIMEOUT")
    g.graph.failWith =
      Some(StorageError.Transient("neptune-reader.cluster-xyz.amazonaws.com reset"))
    assertEquals(g.get(s"/v1/graph/nodes/${enc(StorageFixtures.r(1))}").status, 502)
    val third = g.get(s"/v1/graph/nodes/${enc(StorageFixtures.r(1))}")
    assertEquals(third.status, 502)
    assert(!third.body.contains("amazonaws"))
    val open = g.get(s"/v1/graph/nodes/${enc(StorageFixtures.r(1))}")
    assertEquals(open.status, 503)
    assertEquals(code(open), "CIRCUIT_OPEN")
  }
}
