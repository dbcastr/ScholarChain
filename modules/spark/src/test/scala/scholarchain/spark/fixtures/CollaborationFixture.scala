package scholarchain.spark.fixtures

import scholarchain.core.model.{RunManifest, TimeWindow}
import scholarchain.spark.graph.ProvenanceContext

/**
 * The hand-checked collaboration fixture used by the graph, metric, and pipeline tests.
 *
 * Works (all dblp, one source record each):
 * {{{
 *   W1 2016  Ada, Ben, Cleo      W5 2020  Eve, Finn, Gus
 *   W2 2017  Ada, Ben            W6 2021  Hana           (single author)
 *   W3 2018  Cleo, Dan           W7 2008  Ada, Ben
 *   W4 2019  Dan, Eve
 * }}}
 *
 * Coauthor graph over the full window 1936-2026, with joint publication counts:
 * {{{
 *   Ada - Ben   3  (W1, W2, W7)      Dan  - Eve   1  (W4)
 *   Ada - Cleo  1  (W1)              Eve  - Finn  1  (W5)
 *   Ben - Cleo  1  (W1)              Eve  - Gus   1  (W5)
 *   Cleo - Dan  1  (W3)              Finn - Gus   1  (W5)
 * }}}
 * Eight edges; Hana has no coauthor. Distinct coauthors: Ada 2, Ben 2, Cleo 3, Dan 2, Eve 3, Finn
 * 2, Gus 2, Hana 0. Weighted degrees: Ada 4, Ben 4, Cleo 3, Dan 2, Eve 3, Finn 2, Gus 2, Hana 0.
 * Publications: Ada 3, Ben 3, Cleo 2, Dan 2, Eve 2, Finn 1, Gus 1, Hana 1. Coauthor occurrences:
 * Ada 4, Ben 4, Cleo 3, Dan 2, Eve 3, Finn 2, Gus 2, Hana 0. Largest team of Ada is 2 coauthors, on
 * W1 alone; of Dan 1 coauthor, on W3 and W4.
 *
 * Window 2003-2014 holds W7 only: one edge Ada-Ben of weight 1, two researchers. Window 2015-2026
 * holds W1..W6: the same eight edges with Ada-Ben of weight 2.
 */
object CollaborationFixture {
  val Specs: Vector[WorkSpec] = Vector(
    WorkSpec("conf/fix/W1", Some(2016), Vector("Ada", "Ben", "Cleo")),
    WorkSpec("conf/fix/W2", Some(2017), Vector("Ada", "Ben")),
    WorkSpec("conf/fix/W3", Some(2018), Vector("Cleo", "Dan")),
    WorkSpec("conf/fix/W4", Some(2019), Vector("Dan", "Eve")),
    WorkSpec("conf/fix/W5", Some(2020), Vector("Eve", "Finn", "Gus")),
    WorkSpec("conf/fix/W6", Some(2021), Vector("Hana")),
    WorkSpec("conf/fix/W7", Some(2008), Vector("Ada", "Ben"))
  )

  val People: Vector[String] = Vector("Ada", "Ben", "Cleo", "Dan", "Eve", "Finn", "Gus", "Hana")

  val FullWindow: TimeWindow = TimeWindow(1936, 2026)
  val EarlyWindow: TimeWindow = TimeWindow(2003, 2014)
  val LateWindow: TimeWindow = TimeWindow(2015, 2026)

  val SparkCodeVersion: String = "e" * 40

  /** A valid Spark-stage run manifest over this fixture's upstream runs. */
  def sparkManifest(built: Upstream.Built, configHash: String): RunManifest =
    RunManifest
      .create(
        "spark-graph-analytics",
        SparkCodeVersion,
        configHash,
        Upstream.Snapshots,
        Vector(built.hadoopRunId, built.erRunId),
        Map("fixture" -> "collaboration-v1"),
        1
      )
      .fold(e => sys.error(e), identity)

  def provenanceContext(
      built: Upstream.Built,
      runId: String,
      graphPolicyVersion: String,
      metricVersion: String,
      summaryVersion: String
  ): ProvenanceContext =
    ProvenanceContext(
      Upstream.Snapshots,
      runId,
      graphPolicyVersion,
      metricVersion,
      summaryVersion,
      built.hadoopRunId,
      built.erRunId
    )
}
