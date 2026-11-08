package scholarchain.spark.exports

import java.nio.file.{Files, Path}

import scholarchain.core.ids.IdOrdering
import scholarchain.spark.SparkFixture
import scholarchain.spark.fixtures.LoadExportFiles
import scholarchain.spark.graph.{IntegrityCode, RunInvariantFailure}

/**
 * The JSON Lines load export: the encoding of every dataset's rows, the manifest's counts and
 * hashes, determinism, and the run-failing integrity checks. The end-to-end check against the
 * pipeline's real output (every record, decoded as core records) is in `PipelineSuite`.
 */
class LoadExportSuite extends munit.FunSuite {
  private val spark = SparkFixture.spark
  private val runId = "run-" + "a" * 64

  private val prov = ProvRow(
    Seq("dblp/2026-10-03", "openalex/2026-10-14"),
    Seq("dblp:conf/x/1", "dblp:conf/x/2"),
    runId,
    "spark.coauthor-graph",
    "coauthor-graph-v2",
    None
  )
  private val hashedProv = prov.copy(contentHash = Some("sha256:" + "f" * 64))

  /** More than four entries, inserted out of order: a Scala HashMap with no sorted iteration. */
  private val unsortedProperties: Map[String, String] = Map(
    "zeta" -> "z",
    "alpha" -> "a",
    "Mu" -> "m",
    "éclair" -> "e",
    "beta" -> "b",
    "10" -> "ten"
  )

  private val node = GraphNodeRow(
    "graph-node-v1",
    "orcid:0000-0000-0000-001X",
    "Researcher",
    unsortedProperties,
    runId,
    prov
  )
  private val edge = GraphEdgeRow(
    "graph-edge-v1",
    "edge-" + "1" * 64,
    "COAUTHORED_WITH",
    "orcid:0000-0000-0000-001X",
    "orcid:0000-0000-0000-0028",
    "coauthor-graph-v2",
    Seq("coauthor-" + "2" * 64, "dblp:conf/x/1"),
    Map("jointPublicationCount" -> "3", "windowStartYear" -> "2015"),
    runId,
    prov
  )
  private val coauthor = CoauthorEdgeRow(
    "coauthor-edge-v1",
    "coauthor-" + "2" * 64,
    "orcid:0000-0000-0000-001X",
    "orcid:0000-0000-0000-0028",
    "coauthor-graph-v2",
    3L,
    2016,
    2018,
    Seq("dblp:conf/x/1", "dblp:conf/x/2"),
    None,
    runId,
    prov,
    2015,
    2026
  )
  private val supporting = SupportingWorkRow(
    "supporting-work-v1",
    "coauthor-" + "2" * 64,
    "orcid:0000-0000-0000-001X",
    "orcid:0000-0000-0000-0028",
    "dblp:conf/x/1",
    2016,
    runId,
    prov,
    2015,
    2026
  )
  private val metrics = ResearcherMetricsRow(
    "researcher-metrics-v2",
    "orcid:0000-0000-0000-001X",
    "collaboration-metrics-v1",
    3L,
    2L,
    4L,
    1.0 / 3.0,
    2L,
    Seq.empty,
    4.0,
    "cc-1",
    MaxExact,
    None,
    None,
    None,
    None,
    None,
    0L,
    Seq.empty,
    0L,
    None,
    true,
    true,
    "coauthor-graph-v2",
    runId,
    prov,
    2015,
    2026
  )
  private lazy val MaxExact: Long = LoadJson.MaxExactInteger
  private val metricsWithCommunity = metrics.copy(
    researcherId = "orcid:0000-0000-0000-0028",
    communityId = Some("community-1"),
    communitySize = Some(5L),
    bridgeMetricName = Some("cross-community-degree"),
    bridgeScore = Some(1e-300),
    coreness = Some(2)
  )
  private val summaryText = "Ada \"Lovelace\"\nline two – café 中"
  private val summary = SemanticSummaryRow(
    "semantic-summary-v1",
    "chunk-" + "3" * 64,
    "orcid:0000-0000-0000-001X",
    summaryText,
    "sha256:" + "f" * 64,
    "semantic-summary-v1",
    "collaboration-metrics-v1",
    Seq("coauthor-" + "2" * 64),
    None,
    None,
    runId,
    hashedProv,
    "researcher-profile"
  )

  private def json(row: Product): (String, ujson.Value) = {
    val line = LoadJson.line(row).fold(e => fail(s"encoding failed: $e"), identity)
    (line, ujson.read(line))
  }

  private val rowsByDataset: Vector[(String, Product)] = Vector(
    "graph-nodes" -> node,
    "graph-edges" -> edge,
    "coauthor-edges" -> coauthor,
    "supporting-work-ids" -> supporting,
    "researcher-metrics" -> metrics,
    "semantic-summaries" -> summary
  )

  test(
    "every dataset's record has exactly the fields storage decodes, partition columns included"
  ) {
    rowsByDataset.foreach { case (dataset, row) =>
      val (_, value) = json(row)
      val keys = value.obj.keySet.toSet
      assertEquals(keys, LoadExportFiles.StorageKeys(dataset), dataset)
      assertEquals(keys, row.productElementNames.toSet, s"$dataset: every Rows.scala field")
      assert(
        LoadExportFiles.PartitionColumns(dataset).subsetOf(keys),
        s"$dataset: the Parquet partition columns must be in the record"
      )
      assertEquals(value("provenance").obj.keySet.toSet, LoadExportFiles.ProvenanceKeys)
      assertEquals(value("runId").str, runId)
    }
  }

  test("field types: null for None, arrays for Seq, nested provenance with source keys") {
    val (_, m) = json(metrics)
    Vector("communityId", "communitySize", "bridgeMetricName", "bridgeScore", "coreness")
      .foreach(k => assert(m(k).isNull, s"$k must be an explicit null"))
    assertEquals(m("maximumTeamWorkIds"), ujson.Arr(), "an empty Seq is an empty array")
    assertEquals(m("provenance")("contentHash"), ujson.Null)
    assertEquals(
      m("provenance")("sources").arr.map(_.str).toVector,
      Vector("dblp/2026-10-03", "openalex/2026-10-14")
    )
    val (_, c) = json(metricsWithCommunity)
    assertEquals(c("communityId").str, "community-1")
    assertEquals(c("communitySize").num, 5.0)
    assertEquals(c("coreness").num, 2.0)
    assertEquals(c("bridgeScore").num, 1e-300, "Some(x) is x itself, not a wrapper")
    val (_, e) = json(coauthor)
    assert(e("supportingWorkIdsRef").isNull)
    assertEquals(
      e("representativeWorkIds").arr.map(_.str).toVector,
      Vector("dblp:conf/x/1", "dblp:conf/x/2"),
      "a Seq keeps the row's order"
    )
    val (_, s) = json(summary)
    assert(s("windowStartYear").isNull && s("windowEndYear").isNull)
    assertEquals(s("provenance")("contentHash").str, "sha256:" + "f" * 64)
  }

  test("integers carry no decimal point and doubles read back exactly") {
    val (line, m) = json(metrics)
    Vector(
      "\"publicationCount\":3,",
      "\"distinctCoauthorCount\":2,",
      "\"windowStartYear\":2015,",
      "\"windowEndYear\":2026}",
      s"\"componentSize\":${LoadJson.MaxExactInteger},"
    ).foreach(fragment => assert(line.contains(fragment), s"missing $fragment in $line"))
    assert(!line.contains("2015.0") && !line.contains("3.0,"), line)
    assertEquals(m("averageCoauthorsPerPaper").num, 1.0 / 3.0, "no precision is lost")
    assertEquals(m("weightedDegree").num, 4.0)
    assertEquals(m("componentSize").num.toLong, LoadJson.MaxExactInteger)
    val (supportLine, _) = json(supporting)
    assert(supportLine.contains("\"year\":2016,"), supportLine)
  }

  test(
    "researcher-metrics-v2 completeness: counts and limit as JSON integers, flags as booleans"
  ) {
    // The JSON types storage's strict decoder (completenessTypes) requires: integral numbers for
    // the counts, a whole number or null for the limit, an array of strings, JSON booleans.
    val (completeLine, c) = json(metrics)
    Vector(
      "\"unexpandedTeamWorkCount\":0,",
      "\"unexpandedTeamWorkIds\":[],",
      "\"unexpandedCoauthorOccurrences\":0,",
      "\"pairExpansionLimit\":null,",
      "\"degreeMeasuresComplete\":true,",
      "\"structuralMeasuresComplete\":true,"
    ).foreach(f => assert(completeLine.contains(f), s"missing $f in $completeLine"))
    assertEquals(c("degreeMeasuresComplete"), ujson.Bool(true))
    val member = metricsWithCommunity.copy(
      unexpandedTeamWorkCount = 2L,
      unexpandedTeamWorkIds = Seq("dblp:conf/x/1", "dblp:conf/x/2"),
      unexpandedCoauthorOccurrences = 3L,
      pairExpansionLimit = Some(100),
      degreeMeasuresComplete = false,
      structuralMeasuresComplete = false
    )
    val (memberLine, m) = json(member)
    Vector(
      "\"coreness\":2,\"unexpandedTeamWorkCount\":2,",
      "\"unexpandedTeamWorkIds\":[\"dblp:conf/x/1\",\"dblp:conf/x/2\"],",
      "\"unexpandedCoauthorOccurrences\":3,",
      "\"pairExpansionLimit\":100,",
      "\"degreeMeasuresComplete\":false,",
      "\"structuralMeasuresComplete\":false,\"graphPolicyVersion\""
    ).foreach(f => assert(memberLine.contains(f), s"missing $f in $memberLine"))
    assert(!memberLine.contains("100.0") && !memberLine.contains("\"false\""), memberLine)
    assertEquals(m("degreeMeasuresComplete"), ujson.Bool(false))
    assertEquals(m("structuralMeasuresComplete"), ujson.Bool(false))
    assertEquals(m("pairExpansionLimit"), ujson.Num(100))
    assertEquals(m("unexpandedTeamWorkIds").arr.map(_.str).toVector.size, 2)
  }

  test("map keys are written in sorted order whatever the map's iteration order") {
    assertNotEquals(
      unsortedProperties.keys.toVector,
      unsortedProperties.keys.toVector.sorted(IdOrdering),
      "precondition: the fixture map does not iterate in sorted order"
    )
    val (line, n) = json(node)
    assertEquals(
      n("properties").obj.keys.toVector,
      Vector("10", "Mu", "alpha", "beta", "zeta", "éclair")
    )
    assert(line.contains("\"properties\":{\"10\":\"ten\",\"Mu\":\"m\",\"alpha\""), line)
    // The same map built in another insertion order encodes to the same bytes.
    val reordered = node.copy(properties = Map.from(unsortedProperties.toVector.reverse))
    assertEquals(json(reordered)._1, line)
  }

  test("text is one line per record and reads back exactly") {
    val (line, s) = json(summary)
    assert(!line.contains("\n"), "an embedded newline must be escaped")
    assertEquals(s("text").str, summaryText)
  }

  test("non-finite doubles and integers beyond 2^53 are refused, never substituted") {
    val nan = LoadJson.line(metrics.copy(averageCoauthorsPerPaper = Double.NaN))
    assertEquals(
      nan.left.map(e => (e.code, e.field)),
      Left((IntegrityCode.LoadExportNonFiniteDouble, "averageCoauthorsPerPaper"))
    )
    val inf = LoadJson.line(metricsWithCommunity.copy(bridgeScore = Some(Double.PositiveInfinity)))
    assertEquals(
      inf.left.map(e => (e.code, e.field)),
      Left((IntegrityCode.LoadExportNonFiniteDouble, "bridgeScore"))
    )
    val big = LoadJson.line(metrics.copy(componentSize = LoadJson.MaxExactInteger + 1))
    assertEquals(
      big.left.map(_.code),
      Left(IntegrityCode.LoadExportUnrepresentableInteger)
    )
    val nullField = LoadJson.line(node.copy(nodeId = null))
    assertEquals(
      nullField.left.map(e => (e.code, e.field)),
      Left((IntegrityCode.LoadExportUnencodableValue, "nodeId"))
    )
  }

  // ---- the distributed writer -----------------------------------------------------------------

  private def nodes(n: Int): Vector[GraphNodeRow] = (0 until n).toVector.map { i =>
    node.copy(
      nodeId = f"dblp:conf/x/$i%04d",
      nodeType = if (i % 3 == 0) "Work" else "Researcher",
      properties = Map("i" -> i.toString, "title" -> s"Work $i é")
    )
  }

  private def writeNodes(
      rows: Vector[GraphNodeRow],
      inputPartitions: Int,
      runDirectory: Path,
      files: Int = 4,
      parquetCount: Option[Long] = None
  ): LoadExportedDataset =
    LoadExport.write[GraphNodeRow](
      spark,
      spark.sparkContext.parallelize(rows, inputPartitions),
      "graph-nodes",
      "graph-node-v1",
      "graph-nodes",
      "nodeId",
      _.nodeId,
      runDirectory.toString,
      files,
      parquetCount.getOrElse(rows.size.toLong)
    )

  test("the manifest's per-file counts and SHA-256 hashes describe the bytes on disk") {
    val rows = nodes(120)
    val run = SparkFixture.tempDirectory("load-export-manifest")
    val result = writeNodes(rows, 3, run)
    assertEquals(result.recordCount, 120L)
    assertEquals(result.parquetRecordCount, 120L)
    assertEquals(result.files.map(_.recordCount).sum, 120L)
    assertEquals(result.files.size, 4, "120 keys fill all four files")
    val dir = run.resolve("load-exports/graph-nodes")
    assertEquals(
      LoadExportFiles.visibleFiles(dir),
      result.files.map(_.path.split('/').last).sorted,
      "the directory holds exactly the manifest's files, and no temporary directory"
    )
    val allLines = result.files.flatMap { f =>
      val bytes = Files.readAllBytes(run.resolve(f.path))
      assertEquals(LoadExportFiles.sha256(bytes), f.sha256, f.path)
      assertEquals(bytes.length.toLong, f.bytes, f.path)
      val lines = LoadExportFiles.lines(bytes)
      assertEquals(lines.size.toLong, f.recordCount, f.path)
      lines
    }
    assertEquals(
      allLines.sorted,
      rows.map(r => LoadJson.line(r).toOption.get).sorted,
      "every row is written exactly once"
    )
    val doc = ujson.read(LoadExport.manifest(runId, 4, Vector(result)))
    assertEquals(doc("schemaVersion").str, "graph-load-export-v1")
    assertEquals(doc("runId").str, runId)
    val entry = doc("datasets")("graph-nodes")
    assertEquals(entry("schemaVersion").str, "graph-node-v1")
    assertEquals(entry("recordCount").num, 120.0)
    assertEquals(entry("parquetRecordCount").num, 120.0)
    assertEquals(entry("path").str, "load-exports/graph-nodes")
    assertEquals(
      entry("files").arr.map(f =>
        (f("path").str, f("recordCount").num.toLong, f("sha256").str)
      ).toVector,
      result.files.map(f => (f.path, f.recordCount, f.sha256))
    )
    assert(entry("files").arr.forall(_("sha256").str.matches("[0-9a-f]{64}")))
  }

  test(
    "the output is deterministic: same files, same order, same bytes, whatever the input layout"
  ) {
    val rows = nodes(150)
    val shuffled = new scala.util.Random(7).shuffle(rows)
    val runA = SparkFixture.tempDirectory("load-export-a")
    val runB = SparkFixture.tempDirectory("load-export-b")
    val a = writeNodes(rows, 2, runA)
    val b = writeNodes(shuffled, 5, runB)
    assertEquals(a, b, "file names, record counts, byte lengths and hashes are identical")
    assertEquals(
      LoadExport.manifest(runId, 4, Vector(a)),
      LoadExport.manifest(runId, 4, Vector(b))
    )
    a.files.foreach { f =>
      val bytesA = Files.readAllBytes(runA.resolve(f.path))
      val bytesB = Files.readAllBytes(runB.resolve(f.path))
      assert(java.util.Arrays.equals(bytesA, bytesB), s"${f.path} differs between the runs")
      val index = f.path.stripSuffix(".jsonl.gz").takeRight(5).toInt
      val keyed = LoadExportFiles.lines(bytesA).map(l => (ujson.read(l)("nodeId").str, l))
      assertEquals(keyed, keyed.sorted(LoadExport.LineOrdering), s"${f.path} is sorted by key")
      keyed.foreach { case (k, _) =>
        assertEquals(LoadExport.fileIndexOf(k, 4), index, s"$k is in the file its hash names")
      }
    }
    // Rewriting into the same run directory replaces, it does not accumulate.
    val again = writeNodes(shuffled, 3, runA)
    assertEquals(again, a)
    assertEquals(
      LoadExportFiles.visibleFiles(runA.resolve("load-exports/graph-nodes")),
      a.files.map(_.path.split('/').last).sorted
    )
  }

  test("a non-finite double fails the dataset before any file is written") {
    val run = SparkFixture.tempDirectory("load-export-nan")
    val rows = Vector(metrics, metricsWithCommunity.copy(weightedDegree = Double.NegativeInfinity))
    val failure = intercept[RunInvariantFailure] {
      LoadExport.write[ResearcherMetricsRow](
        spark,
        spark.sparkContext.parallelize(rows, 2),
        "researcher-metrics",
        "researcher-metrics-v2",
        "researcher-metrics",
        "researcherId",
        _.researcherId,
        run.toString,
        2,
        2L
      )
    }
    assertEquals(failure.code, IntegrityCode.LoadExportNonFiniteDouble)
    assert(failure.detail.contains("1 row(s) of researcher-metrics"), failure.detail)
    assert(failure.detail.contains("weightedDegree"), failure.detail)
    assert(failure.detail.contains("orcid:0000-0000-0000-0028"), failure.detail)
    assert(
      !Files.exists(run.resolve("load-exports/researcher-metrics")),
      "nothing of a refused dataset is written"
    )
  }

  test("a record total that differs from the Parquet count fails the run") {
    val run = SparkFixture.tempDirectory("load-export-count")
    val failure =
      intercept[RunInvariantFailure](writeNodes(nodes(10), 2, run, parquetCount = Some(11L)))
    assertEquals(failure.code, IntegrityCode.LoadExportCountMismatch)
    assert(failure.detail.contains("holds 10 records"), failure.detail)
    assert(failure.detail.contains("11"), failure.detail)
  }

  test("an empty dataset writes no file and a zero count") {
    val run = SparkFixture.tempDirectory("load-export-empty")
    val result = writeNodes(Vector.empty, 2, run)
    assertEquals(result.files, Vector.empty[LoadExportFile])
    assertEquals(result.recordCount, 0L)
  }

  test("Parquet and load export come from one dataset, and the count is read back from Parquet") {
    val run = SparkFixture.tempDirectory("load-export-both")
    val rows = Vector(metrics, metricsWithCommunity)
    val (parquet, load) = Exporter.writeWithLoadExport[ResearcherMetricsRow](
      spark,
      spark.sparkContext.parallelize(rows, 2),
      "researcher-metrics",
      "researcher-metrics",
      "researcher-metrics-v2",
      Seq("windowStartYear", "windowEndYear"),
      run.toString,
      2,
      "researcherId",
      _.researcherId
    )
    assertEquals(parquet.recordCount, 2L)
    assertEquals(load.parquetRecordCount, 2L)
    assertEquals(load.recordCount, 2L)
    val fromParquet = {
      import spark.implicits.*
      spark.read.parquet(run.resolve("researcher-metrics").toString).as[ResearcherMetricsRow]
        .collect()
        .toVector
    }
    val lines = load.files.flatMap(f => LoadExportFiles.lines(run.resolve(f.path)))
    assertEquals(
      lines.sorted,
      fromParquet.map(r => LoadJson.line(r).toOption.get).sorted,
      "the load export holds exactly the Parquet records, field for field"
    )
    val nan = intercept[RunInvariantFailure] {
      Exporter.writeWithLoadExport[ResearcherMetricsRow](
        spark,
        spark.sparkContext.parallelize(
          Vector(metrics.copy(averageCoauthorsPerPaper = Double.NaN)),
          1
        ),
        "researcher-metrics",
        "researcher-metrics",
        "researcher-metrics-v2",
        Seq("windowStartYear", "windowEndYear"),
        SparkFixture.tempDirectory("load-export-both-nan").toString,
        2,
        "researcherId",
        _.researcherId
      )
    }
    assertEquals(nan.code, IntegrityCode.LoadExportNonFiniteDouble)
  }
}
