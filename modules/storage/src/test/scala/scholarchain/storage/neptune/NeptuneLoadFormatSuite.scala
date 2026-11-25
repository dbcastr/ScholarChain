package scholarchain.storage.neptune

import java.nio.charset.StandardCharsets

import scholarchain.core.model.GraphNodeType
import scholarchain.storage.StorageFixtures
import scholarchain.storage.dynamodb.{
  ArtifactRegistryRepository, InMemoryDynamoStore, RunLedgerRepository
}
import scholarchain.storage.s3.{InMemoryObjectStore, S3Layout, S3Location}

/**
 * The planner's files checked against the documented Neptune openCypher load format
 * (bulk-load-tutorial-format-opencypher.html and load-api-reference-load.html, read 2026-11-25;
 * Phase 15 work order 61). Each test names the format rule it pins, so a change that breaks the
 * rule fails here before a real load does.
 */
class NeptuneLoadFormatSuite extends munit.FunSuite {
  import StorageFixtures.*

  /** Free-text values of the kinds DBLP and OpenAlex carry (titles, names, institution names). */
  private val hardTitles = Vector(
    "Quotes \"inside\", commas, and; semicolons",
    "Ends with a backslash \\",
    "Backslash before quote \\\"x\\\"",
    "Unicode: Müller, Øyvind, 東京大学, 𝔉raktur",
    "TeX $\\mathcal{O}(n \\log n)$ bound",
    "",
    "   padded   ",
    "a;b;c"
  )

  private val hardWorks = hardTitles.zipWithIndex.map { case (t, i) =>
    node(w(100 + i), GraphNodeType.Work, Map("title" -> t))
  }

  private def input(nodes: Vector[scholarchain.core.model.GraphNode]) = NeptunePlanInput(
    GraphRun,
    sparkRunDir,
    source("graph-nodes", nodes.map(nodeRow)),
    source("graph-edges", Vector(authored, resolves).map(edgeRow)),
    source("coauthor-edges", coauthorEdges.map(coauthorRow)),
    source("supporting-work-ids", supportingRows),
    CoauthorSource.CoauthorEdges,
    1000,
    3
  )

  private def plan(nodes: Vector[scholarchain.core.model.GraphNode] = allNodes ++ hardWorks) =
    NeptuneLoadPlanner.plan(input(nodes)).fold(e => fail(e), identity)

  private val PropertyHeader = "[A-Za-z][A-Za-z0-9_]*:(String|Int|Long|Double|Bool)".r
  private val NodeSystem = Vector(":ID", ":LABEL")
  private val RelSystem = Vector(":ID", ":START_ID", ":END_ID", ":TYPE")
  private val System = Set(":ID", ":LABEL", ":START_ID", ":END_ID", ":TYPE")

  test(
    "headers: system columns first and once, case-exact; property headers name:Type, no arrays"
  ) {
    val p = plan()
    def check(f: CsvFile, system: Vector[String]): Unit = {
      val header = OpenCypherCsv.parse(f.content).head
      assertEquals(header.take(system.size), system, f.path)
      val props = header.drop(system.size)
      props.foreach { h =>
        assert(PropertyHeader.pattern.matcher(h).matches(), s"${f.path}: header '$h'")
        assert(!h.contains("[]"), s"${f.path}: array type '$h' is not an openCypher type")
      }
      assertEquals(header.distinct.size, header.size, s"${f.path}: duplicate column")
      assert(props.forall(h => !System.contains(h)), f.path)
      // No space, comma, CR or LF in any header name.
      assert(header.forall(h => !h.exists(c => c == ' ' || c == ',' || c == '\r' || c == '\n')))
    }
    p.nodeFiles.foreach(check(_, NodeSystem))
    p.relationshipFiles.foreach(check(_, RelSystem))
  }

  test("every row has exactly the header's width and every typed value parses as its type") {
    val p = plan()
    (p.nodeFiles ++ p.relationshipFiles).foreach { f =>
      val rows = OpenCypherCsv.parse(f.content)
      val header = rows.head
      rows.tail.foreach { r =>
        assertEquals(r.size, header.size, s"${f.path}: row width")
        header.zip(r).foreach {
          case (h, v) if v.isEmpty => ()
          case (h, v) if h.endsWith(":Int") => assert(v.toIntOption.isDefined, s"$h=$v")
          case (h, v) if h.endsWith(":Long") => assert(v.toLongOption.isDefined, s"$h=$v")
          case (h, v) if h.endsWith(":Double") => assert(v.toDoubleOption.isDefined, s"$h=$v")
          case (h, v) if h.endsWith(":Bool") => assert(v == "true" || v == "false", s"$h=$v")
          case _ => ()
        }
      }
    }
  }

  test(
    "RFC 4180: quotes doubled, commas, semicolons, backslashes and Unicode round-trip verbatim"
  ) {
    val p = plan()
    val titles = p.nodeFiles.filter(_.path.startsWith("nodes/Work-")).flatMap { f =>
      val rows = OpenCypherCsv.parse(f.content)
      val col = rows.head.indexOf("title:String")
      rows.tail.map(r => r.head -> r(col))
    }.toMap
    hardWorks.foreach(n => assertEquals(titles(n.nodeId), n.properties("title")))
    // Every string field is quoted and a quote inside a field is doubled, never backslash-escaped.
    val raw = p.nodeFiles.map(f => new String(f.bytes, StandardCharsets.UTF_8)).mkString
    assert(raw.contains("\"Quotes \"\"inside\"\", commas, and; semicolons\""))
    assert(raw.contains("\"Ends with a backslash \\\""), "a trailing backslash is written verbatim")
    assert(!raw.contains("\r"), "no carriage return anywhere")
    assert(!raw.startsWith("﻿"), "no byte-order mark")
  }

  test("node IDs are unique across all node files of the load; relationship IDs likewise") {
    val p = plan()
    val nodeIds = p.nodeFiles.flatMap(f => OpenCypherCsv.parse(f.content).tail.map(_.head))
    assertEquals(nodeIds.distinct.size, nodeIds.size)
    assert(p.nodeFiles.size > NodeSystem.size, "the plan spans several node files (rowsPerFile 3)")
    val relIds = p.relationshipFiles.flatMap(f => OpenCypherCsv.parse(f.content).tail.map(_.head))
    assertEquals(relIds.distinct.size, relIds.size)
  }

  test(
    "duplicate vertex IDs never reach the files: identical copies collapse to one row, an ID " +
      "with other properties is rejected whole, a copy under another label is refused (no ID " +
      "spaces are used)"
  ) {
    val shared = w(200)
    val asWork = node(shared, GraphNodeType.Work, Map("title" -> "T"))
    val asVenue = node(shared, GraphNodeType.Venue, Map("name" -> "V"))
    val changed = node(w(201), GraphNodeType.Work, Map("title" -> "A"))
    val changed2 = node(w(201), GraphNodeType.Work, Map("title" -> "B"))
    val twin = node(w(202), GraphNodeType.Work, Map("title" -> "same"))
    val p = plan(allNodes ++ Vector(asWork, asVenue, changed, changed2, twin, twin, twin))
    val ids = p.nodeFiles.flatMap(f => OpenCypherCsv.parse(f.content).tail.map(_.head))
    assertEquals(ids.distinct.size, ids.size, "no ID twice across all node files and parts")
    // core GraphNode requires nodeId to be valid for nodeType, so the Venue copy of a Work ID is
    // refused at decode and only the Work row remains: never two labels for one ID.
    assertEquals(ids.count(_ == shared), 1)
    assert(
      p.nodeFiles.filter(_.path.startsWith("nodes/Venue-"))
        .forall(f => !OpenCypherCsv.parse(f.content).tail.exists(_.head == shared))
    )
    assert(p.rejects.exists(_.recordKey == shared), "the mislabelled copy is a reported reject")
    assert(!ids.contains(w(201)), "an ID with two property sets is in no file")
    assertEquals(ids.count(_ == w(202)), 1, "identical copies collapse")
    assertEquals(p.stats.duplicatesCollapsed, 2)
    val conflicts = p.rejects.filter(_.codes == Vector(
      scholarchain.storage.common.RejectCode.ConflictingDuplicate
    )).map(_.recordKey)
    assertEquals(conflicts.toSet, Set(w(201)))
    // Parts of one label are disjoint, consecutive ranges of the sorted IDs.
    val parts = p.nodeFiles.filter(_.path.startsWith("nodes/Work-"))
    assert(parts.size > 1, parts.map(_.path).toString)
    val perPart = parts.map(f => OpenCypherCsv.parse(f.content).tail.map(_.head).toSet)
    for (i <- perPart.indices; j <- perPart.indices if i < j)
      assert(perPart(i).intersect(perPart(j)).isEmpty, s"parts $i and $j share an ID")
    assertEquals(perPart.map(_.size).sum, perPart.reduce(_ ++ _).size)
  }

  test(
    "the vertex source prefix holds only node files, the relationship prefix only relationship " +
      "files, and the manifest is under neither"
  ) {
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
    val p = plan()
    assert(loader.execute(p).isRight)
    assertEquals(bulk.submitted.size, 2)
    val (vertexReq, relReq) = (bulk.submitted(0), bulk.submitted(1))
    def under(uri: String): Vector[(String, String)] = {
      val loc = S3Location.parse(uri).fold(e => fail(e), identity)
      objects.list(loc.bucket, loc.key, 1000).fold(e => fail(e.toString), identity).map { l =>
        val bytes = objects.getBytes(l, 1L << 30).toOption.flatten.get
        l.key -> new String(bytes, StandardCharsets.UTF_8)
      }
    }
    val vertexObjects = under(vertexReq.source)
    val relObjects = under(relReq.source)
    assertEquals(vertexObjects.size, p.nodeFiles.size)
    assertEquals(relObjects.size, p.relationshipFiles.size)
    vertexObjects.foreach { case (k, text) =>
      assert(k.endsWith(".csv"), k)
      assert(text.startsWith(":ID,:LABEL"), k)
      assert(!text.linesIterator.next().contains(":START_ID"), k)
    }
    relObjects.foreach { case (k, text) =>
      assert(k.endsWith(".csv"), k)
      assert(text.startsWith(":ID,:START_ID,:END_ID,:TYPE"), k)
    }
    assert((vertexObjects ++ relObjects).forall(!_._1.endsWith("load-plan.json")))
    // The prefixes end in '/', so `nodes/` cannot match a sibling such as `nodes-old/`.
    assert(vertexReq.source.endsWith(s"plan=${p.planHash}/nodes/"))
    assert(relReq.source.endsWith(s"plan=${p.planHash}/relationships/"))
    // Request: openCypher, fail on first error, relationships wait for vertices, no edge-ID flag
    // (so `:ID` is required in relationship files and the planner writes it).
    val body = ujson.read(relReq.toJson).obj
    assertEquals(body("format").str, "opencypher")
    assertEquals(body("failOnError").str, "TRUE")
    assertEquals(body("dependencies").arr.map(_.str).toVector.size, 1)
    assert(!body.contains("userProvidedEdgeIds"))
  }
}
