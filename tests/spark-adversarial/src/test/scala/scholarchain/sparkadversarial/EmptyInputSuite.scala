package scholarchain.sparkadversarial

/**
 * An upstream pair of runs with no record at all (a contract-valid Hadoop export whose datasets are
 * empty, and an entity-resolution run with no assignment): the Spark job must complete with an
 * empty graph in every window, not fail, and not invent a row.
 */
class EmptyInputSuite extends munit.FunSuite {
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(15, "min")

  test("no papers: the run completes and every published dataset is empty") {
    val written = UpstreamRun.write(LocalSpark.scratch("empty"), Vector.empty, 100, "empty-v1")
    val out = AnalyticsRun.run(written, "empty").fold(e => fail(s"refused: $e"), identity)
    // The reference records (one venue, institution and topic) may become nodes; no researcher,
    // work or author mention can exist without a paper.
    assertEquals(
      out.rows("graph-nodes").map(_.getAs[String]("nodeType")).toSet
        .intersect(Set("Researcher", "Work", "AuthorMention")),
      Set.empty[String]
    )
    Vector(
      "researcher-metrics",
      "coauthor-edges",
      "supporting-work-ids",
      "components",
      "communities",
      "community-edges",
      "bridges",
      "path-evidence",
      "distance-estimates",
      "edge-measure-exclusions",
      "integrity-violations",
      "input-rejects"
    ).foreach(d => assertEquals(out.rows(d).size, 0, d))
    // The load export still declares the researcher-metrics schema for the (empty) dataset.
    val metricsExport = out.summary.loadExports.find(_.name == "researcher-metrics")
    assert(metricsExport.isDefined, out.summary.loadExports.map(_.name).toString)
  }
}
