package scholarchain.spark.exports

import scholarchain.spark.fixtures.TestConfig

/**
 * The load manifests are the Phase 7 handoff: storage-engineer reads them, not the run report. So
 * the one asymmetry between the stores has to be stated in them, with a pointer to the counters and
 * the violation code that make it auditable.
 *
 * The test is written against the text a loader can act on, not against formatting: it asserts the
 * asymmetry is stated on both edge entries of the Neptune manifest, on the `researcher-metrics`
 * item of the DynamoDB manifest, and in both manifests' `invariants`, and that the statement names
 * `EDGE_WITHOUT_PUBLICATION` and the two per-window `closure` counters.
 */
class LoadManifestSuite extends munit.FunSuite {
  private val runId = "run-" + "b" * 64

  private def dataset(name: String, partitions: Seq[String]) =
    ExportedDataset(name, name, "parquet", s"$name-v1", partitions, 7L, 1, "{}")

  private val datasets = Vector(
    dataset("graph-nodes", Seq("nodeType")),
    dataset("graph-edges", Seq("edgeType")),
    dataset("coauthor-edges", Seq("windowStartYear", "windowEndYear")),
    dataset("researcher-metrics", Seq("windowStartYear", "windowEndYear")),
    dataset("path-evidence", Seq("windowStartYear", "windowEndYear")),
    dataset("semantic-summaries", Seq("documentType"))
  ).map(d => (d.name, d)).toMap

  private def load(name: String) =
    LoadExportedDataset(
      name,
      s"$name-v1",
      s"load-exports/$name",
      name,
      "id",
      7L,
      7L,
      Vector(LoadExportFile(s"load-exports/$name/part-00001.jsonl.gz", 7L, 99L, "ab" * 32))
    )

  /** Every dataset of the load export except path-evidence, which has none. */
  private val loads = LoadExport.Datasets.map(n => (n, load(n))).toMap

  private lazy val neptune =
    ujson.read(LoadManifests.neptune(runId, TestConfig.config, datasets, loads))
  private lazy val dynamoDb =
    ujson.read(LoadManifests.dynamoDb(runId, TestConfig.config, datasets, loads))
  private lazy val s3Vectors =
    ujson.read(LoadManifests.s3Vectors(runId, TestConfig.config, datasets, loads))
  private lazy val s3 =
    ujson.read(
      LoadManifests.s3(runId, TestConfig.config, datasets.values.toVector, loads, "/run", "/cp")
    )

  test("each dataset entry points the loader at the load export and keeps Parquet, labeled") {
    val entries = Vector(
      neptune("vertices")(0)("dataset"),
      neptune("edges")(0)("dataset"),
      neptune("edges")(1)("dataset"),
      s3Vectors("textUnits")("dataset")
    ) ++ dynamoDb("items").arr.toVector.flatMap(_.obj.get("dataset")) ++ s3("datasets").arr
    val byName = entries.map(e => e("name").str -> e).toMap
    assertEquals(
      byName.keySet,
      Set(
        "graph-nodes",
        "graph-edges",
        "coauthor-edges",
        "researcher-metrics",
        "path-evidence",
        "semantic-summaries"
      )
    )
    entries.foreach { e =>
      val name = e("name").str
      assertEquals(e("parquet")("format").str, "parquet", name)
      assertEquals(e("parquet")("path").str, name)
      assert(e("parquet")("partitionColumns").arr.nonEmpty, name)
      if (name == "path-evidence") {
        assertEquals(e("loadFrom").str, "parquet")
        assert(e("loadExport").isNull, "a dataset without a load export must not claim one")
      } else {
        assertEquals(e("loadFrom").str, "loadExport", name)
        assertEquals(e("loadExport")("path").str, s"load-exports/$name")
        assertEquals(e("loadExport")("format").str, "jsonl-gzip")
        assertEquals(e("loadExport")("schemaVersion").str, "graph-load-export-v1")
        assertEquals(e("loadExport")("manifest").str, "load-exports/_manifest.json")
        assertEquals(e("loadExport")("fileCount").num, 1.0)
        assertEquals(e("loadExport")("recordCount").num, 7.0)
      }
    }
    assert(s3("documents").arr.exists(_.str == "load-exports/_manifest.json"))
  }

  test("the exclusion rule names the violation code and the per-window closure counters") {
    val rule = LoadManifests.WindowGraphExclusionRule
    Vector(
      "EDGE_WITHOUT_PUBLICATION",
      "closure.coauthorEdgesExcluded",
      "closure.researchersWithEdgesButNoPublication",
      "integrity-violations",
      "researcher-metrics"
    ).foreach(fragment =>
      assert(rule.contains(fragment), s"the exclusion rule must name $fragment: $rule")
    )
  }

  test("every Neptune edge entry states the window-graph exclusion rule") {
    val edges = neptune("edges").arr.toVector
    assertEquals(edges.size, 2, "graph-edges COAUTHORED_WITH and the window-scoped coauthor-edges")
    edges.foreach { e =>
      assertEquals(
        e("windowGraphExclusion").str,
        LoadManifests.WindowGraphExclusionRule,
        s"an edge entry without the exclusion rule would let a loader build a self-inconsistent " +
          s"store: ${ujson.write(e)}"
      )
    }
    assert(
      neptune("invariants").arr.exists(_.str == LoadManifests.WindowGraphExclusionRule),
      "the rule is an invariant of the load, not only a note on one dataset"
    )
  }

  test("the DynamoDB researcher-metrics item states that it is not closed over the edges") {
    val metrics = dynamoDb("items").arr.toVector
      .find(i => i.obj.get("dataset").exists(d => d("name").str == "researcher-metrics"))
      .getOrElse(fail(s"no researcher-metrics item: ${ujson.write(dynamoDb("items"))}"))
    assertEquals(metrics("windowGraphExclusion").str, LoadManifests.WindowGraphExclusionRule)
    assert(
      metrics("note").str.contains("no item here"),
      s"the item's own note must state the missing-researcher case: ${metrics("note").str}"
    )
    assert(
      dynamoDb("invariants").arr.exists(_.str == LoadManifests.WindowGraphExclusionRule),
      "the rule is an invariant of the load, not only a note on one dataset"
    )
  }
}
