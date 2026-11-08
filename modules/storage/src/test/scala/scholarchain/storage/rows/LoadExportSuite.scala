package scholarchain.storage.rows

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scholarchain.core.ids.Hashing
import scholarchain.storage.StorageComponents
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{InMemoryDynamoStore, LogicalTable}
import scholarchain.storage.loaders.MetricsLoader
import scholarchain.storage.neptune.{CoauthorSource, NeptuneLoadPlanner, NeptunePlanInput}
import scholarchain.storage.s3.InMemoryObjectStore

/**
 * Consuming spark-engineer's `load-exports/` (schema `graph-load-export-v1`) in its exact layout:
 * gzip JSON Lines part files plus `_manifest.json`, produced by [[LoadExportFixture]]. Every file's
 * sha256, byte length and record count is verified before any row reaches a loader, and a run with
 * a missing or mismatched manifest is refused as a whole.
 */
class LoadExportSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val all = SparkLoadExport.NeptuneDatasets + "researcher-metrics"

  private val tmp = FunFixture[Path](
    setup = _ => Files.createTempDirectory("sc-load-export-"),
    teardown = d => {
      val s = Files.walk(d)
      try
        s.sorted(java.util.Comparator.reverseOrder()).forEach { p =>
          Files.deleteIfExists(p): Unit
        }
      finally s.close()
    }
  )

  private def local(dir: Path, files: Map[String, Array[Byte]]): ExportSource =
    ExportSource.localDirectory(LoadExportFixture.writeLocal(dir, files))

  private def open(src: ExportSource, datasets: Set[String] = all, maxRecords: Long = 1000L) =
    SparkLoadExport.open(src, GraphRun, datasets, maxRecords, 64L * 1024 * 1024)

  private def codes(r: Either[Vector[ExportProblem], VerifiedLoadExport]): Set[String] =
    r.left.toOption.getOrElse(Vector.empty).map(_.code).toSet

  private def inMemoryInput(mode: CoauthorSource): NeptunePlanInput =
    NeptunePlanInput(
      GraphRun,
      sparkRunDir,
      source("graph-nodes", allNodes.map(nodeRow)),
      source(
        "graph-edges",
        Vector(authored, resolves).map(edgeRow) ++
          coauthorEdges.map(e => edgeRow(coauthorGraphEdge(e)))
      ),
      source("coauthor-edges", coauthorEdges.map(coauthorRow)),
      source("supporting-work-ids", supportingRows),
      mode,
      1000,
      1000
    )

  tmp.test("a verified local export feeds the Neptune planner and the metrics loader") { dir =>
    val built = LoadExportFixture.build()
    val ex = open(local(dir, built.all)).fold(ps => fail(ps.toString), identity)
    assertEquals(ex.manifest.runId, GraphRun)
    assertEquals(ex.manifest.manifestSha256, Hashing.sha256Hex(built.manifestBytes))
    assertEquals(ex.datasets.toSet, all)
    // Rows read back from gzip JSON Lines are exactly the exported rows.
    val nodes = ex.rowSource("graph-nodes").toOption.get.open().toVector
    assertEquals(
      nodes.collect { case Right(r) => r.value }.toSet,
      allNodes.map(nodeRow).toSet[ujson.Value]
    )
    assert(nodes.forall(_.isRight))
    assert(nodes.collect { case Right(r) => r.location }.forall(_.startsWith(
      "load-exports/graph-nodes/part-"
    )))
    // The planner gives the same plan as from in-memory rows, in both coauthor modes.
    Vector(CoauthorSource.CoauthorEdges, CoauthorSource.GraphEdges).foreach { mode =>
      val in = StorageComponents.neptunePlanInput(ex, sparkRunDir, mode, 1000, 1000)
        .fold(e => fail(e), identity)
      val fromExport = NeptuneLoadPlanner.plan(in).fold(e => fail(e), identity)
      val fromRows = NeptuneLoadPlanner.plan(inMemoryInput(mode)).fold(e => fail(e), identity)
      assertEquals(fromExport.rejects, Vector.empty, mode.wire)
      assertEquals(fromExport.planHash, fromRows.planHash, mode.wire)
      assertEquals(fromExport.stats.relationshipsByType("COAUTHORED_WITH"), coauthorEdges.size)
    }
    val store = new InMemoryDynamoStore
    val report = new MetricsLoader(store, retrier())
      .load(GraphRun, ex.rowSource("researcher-metrics").toOption.get, 3, 100)
      .fold(e => fail(e.toString), identity)
    assertEquals((report.metricItemsCreated, report.rejects), (5, Vector.empty))
    assert(store.itemCount(LogicalTable.ResearcherMetricCache) > 5)
  }

  test("the same export read from S3 through the object-store port verifies and loads") {
    val built = LoadExportFixture.build()
    val objects = new InMemoryObjectStore(buckets)
    LoadExportFixture.writeS3(objects, sparkRunDir, built.all)
    val ex =
      open(ExportSource.objectStore(objects, sparkRunDir)).fold(ps => fail(ps.toString), identity)
    val in =
      StorageComponents.neptunePlanInput(ex, sparkRunDir, CoauthorSource.CoauthorEdges, 1000, 1000)
        .fold(e => fail(e), identity)
    assertEquals(
      NeptuneLoadPlanner.plan(in).map(_.planHash),
      NeptuneLoadPlanner.plan(inMemoryInput(CoauthorSource.CoauthorEdges)).map(_.planHash)
    )
  }

  tmp.test("a tampered part file (same length, different bytes) refuses the whole run") { dir =>
    val built = LoadExportFixture.build()
    val target = built.files.keys.filter(_.startsWith("load-exports/coauthor-edges/")).min
    val bytes = built.files(target).clone()
    bytes(bytes.length / 2) = (bytes(bytes.length / 2) ^ 0x5a).toByte
    val r = open(local(dir, built.all + (target -> bytes)))
    assertEquals(
      r.left.toOption.map(_.map(p => (p.code, p.detail.startsWith(target)))),
      Some(Vector(
        (ExportProblem.Sha256Mismatch, true)
      ))
    )
  }

  tmp.test("a rewritten file with an updated hash but an extra record fails the record count") {
    dir =>
      val built = LoadExportFixture.build()
      val target = built.files.keys.filter(_.startsWith("load-exports/graph-nodes/")).min
      val extra = LoadExportFixture.gzip(
        SparkLoadExport.lines(built.files(target)).map(_ + "\n").mkString +
          ujson.write(nodeRow(works.head)) + "\n"
      )
      val ds = built.manifest("datasets")("graph-nodes")
      ds("files").arr.find(_("path").str == target).foreach { f =>
        f("sha256") = Hashing.sha256Hex(extra)
        f("bytes") = extra.length
      }
      val r = open(local(dir, built.copy(files = built.files + (target -> extra)).all))
      assertEquals(codes(r), Set(ExportProblem.RecordCountMismatch))
  }

  tmp.test("a declared byte length that differs from the file is refused") { dir =>
    val built = LoadExportFixture.build()
    val f = built.manifest("datasets")("supporting-work-ids")("files").arr.head
    f("bytes") = f("bytes").num + 1
    assertEquals(codes(open(local(dir, built.all))), Set(ExportProblem.ByteLengthMismatch))
    f("bytes") = f("bytes").num - 2
    assertEquals(codes(open(local(dir, built.all))), Set(ExportProblem.ByteLengthMismatch))
  }

  tmp.test("missing manifest, malformed manifest, wrong schema version and wrong run are refused") {
    dir =>
      val built = LoadExportFixture.build()
      assertEquals(codes(open(local(dir, built.files))), Set(ExportProblem.MissingManifest))
      val garbage = built.files +
        (SparkLoadExport.ManifestPath -> "{not json".getBytes(StandardCharsets.UTF_8))
      assertEquals(codes(open(local(dir, garbage))), Set(ExportProblem.MalformedManifest))
      val v2 = ujson.copy(built.manifest); v2("schemaVersion") = "graph-load-export-v2"
      assertEquals(
        codes(open(local(
          dir,
          built.files + (SparkLoadExport.ManifestPath -> ujson.write(v2).getBytes("UTF-8"))
        ))),
        Set(ExportProblem.UnsupportedSchema)
      )
      val other = LoadExportFixture.build(runId = OtherRun)
      assertEquals(codes(open(local(dir, other.all))), Set(ExportProblem.RunMismatch))
  }

  tmp.test(
    "Hadoop checksum sidecars of declared files are tolerated; any other hidden file is not"
  ) {
    dir =>
      val built = LoadExportFixture.build()
      val part = built.files.keys.filter(_.startsWith("load-exports/graph-nodes/")).min
      val leaf = part.stripPrefix("load-exports/graph-nodes/")
      val crc = s"load-exports/graph-nodes/.$leaf.crc"
      assert(open(local(dir, built.all + (crc -> Array[Byte](1, 2)))).isRight)
      val orphan = "load-exports/graph-nodes/.part-00009.jsonl.gz.crc"
      assertEquals(
        codes(open(local(dir, built.all + (orphan -> Array[Byte](1))))),
        Set(ExportProblem.UnlistedFile)
      )
  }

  tmp.test("a missing file, an unlisted extra file and a missing dataset are refused") { dir =>
    val built = LoadExportFixture.build()
    val target = built.files.keys.filter(_.startsWith("load-exports/graph-edges/")).min
    assertEquals(codes(open(local(dir, built.all - target))), Set(ExportProblem.MissingFile))
    Files.deleteIfExists(dir.resolve(target))
    val stale = "load-exports/graph-edges/part-00007.jsonl.gz"
    assertEquals(
      codes(open(local(dir, built.all + (stale -> LoadExportFixture.gzip("{}\n"))))),
      Set(ExportProblem.UnlistedFile)
    )
    val noMetrics = ujson.copy(built.manifest)
    noMetrics("datasets").obj.remove("researcher-metrics")
    val noMetricsBytes = ujson.write(noMetrics).getBytes("UTF-8")
    val r = open(local(
      dir,
      built.withAnchorFor(noMetricsBytes) - stale +
        (SparkLoadExport.ManifestPath -> noMetricsBytes)
    ))
    assert(codes(r).contains(ExportProblem.MissingDataset), r.toString)
  }

  tmp.test("unsafe paths, inconsistent counts and non-hex hashes are malformed manifests") { dir =>
    val built = LoadExportFixture.build()
    def withChange(change: ujson.Value => Unit): Set[String] = {
      val m = ujson.copy(built.manifest)
      change(m)
      codes(open(local(
        dir,
        built.files + (SparkLoadExport.ManifestPath -> ujson.write(m).getBytes("UTF-8"))
      )))
    }
    assertEquals(
      withChange(m =>
        m("datasets")("graph-nodes")("files").arr.head("path") =
          "load-exports/graph-nodes/../../x.gz"
      ),
      Set(ExportProblem.UnsafePath)
    )
    assertEquals(
      withChange(m => m("datasets")("graph-nodes")("path") = "graph-nodes"),
      Set(ExportProblem.UnsafePath)
    )
    assertEquals(
      withChange(m => m("datasets")("graph-nodes")("recordCount") = 999),
      Set(ExportProblem.CountMismatch)
    )
    assertEquals(
      withChange(m => m("datasets")("graph-nodes")("files").arr.head("sha256") = "sha256:abc"),
      Set(ExportProblem.MalformedManifest)
    )
    assertEquals(
      withChange(m => m("datasets")("graph-nodes")("schemaVersion") = "graph-node-v2"),
      Set(ExportProblem.DatasetSchemaMismatch)
    )
    // researcher-metrics-v1 (no completeness fields) is retired: a v1 export is refused whole.
    assertEquals(SparkLoadExport.DatasetSchemas("researcher-metrics"), "researcher-metrics-v2")
    assertEquals(
      withChange(m =>
        m("datasets")("researcher-metrics")("schemaVersion") = "researcher-metrics-v1"
      ),
      Set(ExportProblem.DatasetSchemaMismatch)
    )
  }

  test("an ex larger than maxRecords is refused before any part file is read") {
    val built = LoadExportFixture.build()
    var reads = Vector.empty[String]
    val counting = new ExportSource {
      val describe = "counting"
      def read(rel: String, maxBytes: Long): Either[StorageError, Option[Array[Byte]]] = {
        reads :+= rel
        Right(built.all.get(rel))
      }
      def list(dir: String, max: Int): Either[StorageError, Vector[String]] =
        Right(built.files.keys.filter(_.startsWith(dir + "/")).toVector.sorted)
    }
    val r = open(counting, all, maxRecords = 5L)
    assertEquals(codes(r), Set(ExportProblem.OverLimit))
    assertEquals(reads, Vector(SparkLoadExport.ManifestPath, SparkLoadExport.AnalyticsManifestPath))
  }

  tmp.test(
    "a consistent rewrite of the manifest and its part files is refused by the analytics manifest hash"
  ) { dir =>
    val built = LoadExportFixture.build()
    val anchor = built.analyticsManifestBytes
    // Rewrite one graph-nodes part with an extra record and update every count, length and hash in
    // the load-export manifest, so the manifest alone is consistent with the files.
    val target = built.files.keys.filter(_.startsWith("load-exports/graph-nodes/")).min
    val extra = LoadExportFixture.gzip(
      SparkLoadExport.lines(built.files(target)).map(_ + "\n").mkString +
        ujson.write(nodeRow(works.head.copy(nodeId = "dblp:conf/test/p99"))) + "\n"
    )
    val ds = built.manifest("datasets")("graph-nodes")
    ds("files").arr.find(_("path").str == target).foreach { f =>
      f("sha256") = Hashing.sha256Hex(extra)
      f("bytes") = extra.length
      f("recordCount") = f("recordCount").num + 1
    }
    ds("recordCount") = ds("recordCount").num + 1
    ds("parquetRecordCount") = ds("parquetRecordCount").num + 1
    val rewritten = built.copy(files = built.files + (target -> extra))
    // With an anchor recomputed for the rewrite, the export verifies: the rewrite is consistent.
    assert(open(local(dir, rewritten.all)).isRight)
    // With the run's original analytics manifest, it is refused before any part file is read.
    val r = open(local(dir, rewritten.all + (SparkLoadExport.AnalyticsManifestPath -> anchor)))
    assertEquals(codes(r), Set(ExportProblem.ManifestHashMismatch))
  }

  tmp.test("a missing, foreign-run or malformed analytics manifest refuses the export") { dir =>
    val built = LoadExportFixture.build()
    assertEquals(
      codes(open(local(dir, built.all - SparkLoadExport.AnalyticsManifestPath))),
      Set(ExportProblem.MissingAnalyticsManifest)
    )
    val foreign = LoadExportFixture.analyticsManifest(OtherRun, built.manifestBytes)
    assertEquals(
      codes(open(local(dir, built.all + (SparkLoadExport.AnalyticsManifestPath -> foreign)))),
      Set(ExportProblem.RunMismatch)
    )
    val noHash = ujson.read(built.analyticsManifestBytes)
    noHash("loadExport").obj.remove("manifestSha256")
    assertEquals(
      codes(open(local(
        dir,
        built.all + (SparkLoadExport.AnalyticsManifestPath -> ujson.write(noHash).getBytes("UTF-8"))
      ))),
      Set(ExportProblem.MalformedManifest)
    )
  }

  tmp.test("a part file that is not gzip is refused even when its hash matches") { dir =>
    val built = LoadExportFixture.build()
    val target = built.files.keys.filter(_.startsWith("load-exports/coauthor-edges/")).min
    val junk = "not gzip at all".getBytes(StandardCharsets.UTF_8)
    val f =
      built.manifest("datasets")("coauthor-edges")("files").arr.find(_("path").str == target).get
    f("sha256") = Hashing.sha256Hex(junk)
    f("bytes") = junk.length
    assertEquals(codes(open(local(dir, built.all + (target -> junk)))), Set(ExportProblem.NotGzip))
  }

  test("record counting counts non-blank lines, with or without a trailing newline") {
    assertEquals(SparkLoadExport.countRecords(LoadExportFixture.gzip("a\nb\n")), Right(2L))
    assertEquals(SparkLoadExport.countRecords(LoadExportFixture.gzip("a\n\n  \nb")), Right(2L))
    assertEquals(SparkLoadExport.countRecords(LoadExportFixture.gzip("")), Right(0L))
    assert(SparkLoadExport.countRecords("x".getBytes("UTF-8")).isLeft)
  }
}
