package scholarchain.storage.rows

import scholarchain.core.model.GraphNodeType
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.RejectCode

class SparkExportRowsSuite extends munit.FunSuite {
  import StorageFixtures.*

  private def row(v: ujson.Value) = SourceRow("test:1", v)
  private def codes[A](e: Either[RowError, A]): Vector[String] =
    e.left.toOption.map(_.codes).getOrElse(Vector.empty)

  test(
    "graph-node, graph-edge, coauthor-edge and metrics rows decode back to the exact core records"
  ) {
    allNodes.foreach(n => assertEquals(SparkExportRows.graphNode(row(nodeRow(n))), Right(n)))
    Vector(authored, resolves, coauthorGraphEdge(e01)).foreach(e =>
      assertEquals(SparkExportRows.graphEdge(row(edgeRow(e))), Right(e))
    )
    coauthorEdges.foreach(e =>
      assertEquals(SparkExportRows.coauthorEdge(row(coauthorRow(e))), Right(e))
    )
    val m = metrics(r(0), Window, 2, 1, 2.0)
    assertEquals(
      SparkExportRows.researcherMetrics(row(metricsRow(m))),
      Right(MetricsRow(m, Some(3L), Policy))
    )
  }

  test("semantic summaries and supporting-work rows decode with their checks") {
    val s =
      summary(r(0), "researcher-profile", "Researcher 0 profile.", Vector(r(0), w(1)), Some(Window))
    assertEquals(SparkExportRows.semanticSummary(row(summaryRow(s))), Right(s))
    val sw = SparkExportRows.supportingWork(row(supportingRows.head)).toOption.get
    assertEquals((sw.edgeId, sw.workId, sw.year), (e01.edgeId, w(1), 2016))
  }

  test("JSON Lines rows round-trip through the format-neutral source") {
    val lines = allNodes.map(n => ujson.write(nodeRow(n)))
    val src = RowSource.jsonLines("graph-nodes", "part-0.jsonl", () => lines.iterator)
    val decoded = src.open().map(_.flatMap(SparkExportRows.graphNode)).toVector
    assertEquals(decoded, allNodes.map(Right(_)))
  }

  test("a line that is not JSON is MALFORMED_ROW with its location, never skipped") {
    val src = RowSource.jsonLines(
      "graph-nodes",
      "part-0.jsonl",
      () => Iterator("{\"a\":", "", ujson.write(nodeRow(works.head)))
    )
    val out = src.open().toVector
    assertEquals(out.size, 2)
    assertEquals(
      out.head.left.map(e => (e.recordKey, e.codes)),
      Left(("part-0.jsonl:1", Vector(RejectCode.MalformedRow)))
    )
  }

  test("missing or null provenance is MISSING_PROVENANCE, not defaulted") {
    val n = nodeRow(works.head)
    assertEquals(
      codes(SparkExportRows.graphNode(row(ujson.Obj.from(n.value.toVector.filterNot(_._1 ==
        "provenance"))))),
      Vector(RejectCode.MissingProvenance)
    )
    val nulled = ujson.copy(n); nulled("provenance") = ujson.Null
    assertEquals(
      codes(SparkExportRows.graphNode(row(nulled))),
      Vector(RejectCode.MissingProvenance)
    )
    val noSources = ujson.copy(n); noSources("provenance")("sources") = ujson.Arr()
    assertEquals(
      codes(SparkExportRows.graphNode(row(noSources))),
      Vector(RejectCode.MissingProvenance)
    )
    val badSource = ujson.copy(n);
    badSource("provenance")("sources") = ujson.Arr("unknownsource/2026-01-01")
    assertEquals(
      codes(SparkExportRows.graphNode(row(badSource))),
      Vector(RejectCode.MissingProvenance)
    )
    val noRun = ujson.copy(n); noRun("provenance")("runId") = "not-a-run"
    assertEquals(codes(SparkExportRows.graphNode(row(noRun))), Vector(RejectCode.MissingProvenance))
  }

  test("unknown fields, missing fields, and missing partition columns are MALFORMED_ROW") {
    val extra = ujson.copy(nodeRow(works.head)); extra("surprise") = 1
    assertEquals(codes(SparkExportRows.graphNode(row(extra))), Vector(RejectCode.MalformedRow))
    val c = coauthorRow(e01)
    val noWindow = ujson.Obj.from(c.value.toVector.filterNot(_._1 == "windowStartYear"))
    assertEquals(
      codes(SparkExportRows.coauthorEdge(row(noWindow))),
      Vector(RejectCode.MalformedRow)
    )
    val wrongType = ujson.copy(c); wrongType("jointPublicationCount") = "two"
    assertEquals(
      codes(SparkExportRows.coauthorEdge(row(wrongType))),
      Vector(RejectCode.MalformedRow)
    )
    assertEquals(
      codes(SparkExportRows.graphNode(row(ujson.Arr(1)))),
      Vector(RejectCode.MalformedRow)
    )
  }

  test("contract violations of the rebuilt core record are CONTRACT_VIOLATION") {
    val reversed = ujson.copy(coauthorRow(e01))
    reversed("researcherA") = e01.researcherB
    reversed("researcherB") = e01.researcherA
    assertEquals(
      codes(SparkExportRows.coauthorEdge(row(reversed))),
      Vector(RejectCode.ContractViolation)
    )
    val wrongId = ujson.copy(coauthorRow(e01)); wrongId("edgeId") = e12.edgeId
    assertEquals(
      codes(SparkExportRows.coauthorEdge(row(wrongId))),
      Vector(RejectCode.ContractViolation)
    )
    val badNode = ujson.copy(nodeRow(node(r(0), GraphNodeType.Researcher)));
    badNode("nodeId") = "not-a-researcher"
    assertEquals(
      codes(SparkExportRows.graphNode(row(badNode))),
      Vector(RejectCode.ContractViolation)
    )
  }

  test("a row whose runId differs from its provenance is RUN_MISMATCH") {
    val n = ujson.copy(nodeRow(works.head)); n("runId") = OtherRun
    assertEquals(codes(SparkExportRows.graphNode(row(n))), Vector(RejectCode.RunMismatch))
  }

  test("semantic summaries with a wrong chunk ID, hash, document type, or window are rejected") {
    val s = summary(r(0), "researcher-profile", "text", Vector(r(0)), Some(Window))
    val base = summaryRow(s)
    val badHash = ujson.copy(base); badHash("text") = "changed"
    assertEquals(
      codes(SparkExportRows.semanticSummary(row(badHash))),
      Vector(RejectCode.ContractViolation)
    )
    val badChunk = ujson.copy(base); badChunk("entityId") = r(1)
    assertEquals(
      codes(SparkExportRows.semanticSummary(row(badChunk))),
      Vector(RejectCode.ContractViolation)
    )
    val badType = ujson.copy(base); badType("documentType") = "free-text"
    assertEquals(
      codes(SparkExportRows.semanticSummary(row(badType))),
      Vector(RejectCode.ContractViolation)
    )
    val halfWindow = ujson.copy(base); halfWindow("windowEndYear") = ujson.Null
    assertEquals(
      codes(SparkExportRows.semanticSummary(row(halfWindow))),
      Vector(RejectCode.ContractViolation)
    )
    val noProvHash = ujson.copy(base); noProvHash("provenance")("contentHash") = ujson.Null
    assertEquals(
      codes(SparkExportRows.semanticSummary(row(noProvHash))),
      Vector(RejectCode.MissingProvenance)
    )
  }

  test("supporting-work rows outside their window or with reversed pairs are rejected") {
    val outside = ujson.copy(supportingRows.head); outside("year") = 1999
    assertEquals(
      codes(SparkExportRows.supportingWork(row(outside))),
      Vector(RejectCode.ContractViolation)
    )
    val reversed = ujson.copy(supportingRows.head)
    reversed("researcherA") = e01.researcherB
    reversed("researcherB") = e01.researcherA
    assertEquals(
      codes(SparkExportRows.supportingWork(row(reversed))),
      Vector(RejectCode.ContractViolation)
    )
  }
}
