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

  private lazy val neptune =
    ujson.read(LoadManifests.neptune(runId, TestConfig.config, datasets))
  private lazy val dynamoDb =
    ujson.read(LoadManifests.dynamoDb(runId, TestConfig.config, datasets))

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
