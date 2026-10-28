package scholarchain.spark.graph

import scholarchain.core.model.{Provenance, SourceSnapshot}

/**
 * Run-level provenance that every record this job writes carries.
 *
 * Provenance policy of the Spark stage (`graph-provenance-v1`):
 *   - `sources` are the dataset snapshots of the upstream Hadoop run, read from its run manifest.
 *     They are run-level because every derived record depends on the whole upstream snapshot set,
 *     and because a per-record union of source snapshots would be unbounded.
 *   - `sourceRecordIds` are the identifiers of the immediate upstream records the row derives from
 *     (work IDs for an edge, the researcher ID for a metric row, the edge ID for path evidence),
 *     always a bounded, canonical set.
 *   - `runId` is this run's content-addressed ID, `producer` the stage that wrote the row, and
 *     `producerVersion` the graph policy version or the metric version, whichever governs the row.
 *   - `contentHash` is set where the row has exact content to address (the text of a semantic
 *     summary).
 * A row that cannot be given this provenance is rejected into `integrity-violations`, never
 * defaulted.
 */
final case class ProvenanceContext(
    sources: Vector[SourceSnapshot],
    runId: String,
    graphPolicyVersion: String,
    metricVersion: String,
    summaryVersion: String,
    hadoopRunId: String,
    erRunId: String
) extends Serializable {

  def of(
      producer: String,
      producerVersion: String,
      sourceRecordIds: Vector[String],
      contentHash: Option[String]
  ): Provenance =
    Provenance.canonical(
      sources,
      sourceRecordIds,
      runId,
      producer,
      producerVersion,
      contentHash
    )

  /** Provenance stamped with the graph policy version (structural records). */
  def graph(producer: String, sourceRecordIds: Vector[String]): Provenance =
    of(producer, graphPolicyVersion, sourceRecordIds, None)

  /** Provenance stamped with the metric version (computed measures). */
  def metric(producer: String, sourceRecordIds: Vector[String]): Provenance =
    of(producer, metricVersion, sourceRecordIds, None)

  /** Provenance stamped with the summary version and the exact text hash. */
  def summary(
      producer: String,
      sourceRecordIds: Vector[String],
      contentHash: String
  ): Provenance =
    of(producer, summaryVersion, sourceRecordIds, Some(contentHash))
}

/** Producer names recorded in provenance: one per job of the Spark stage. */
object Producer {
  val Canonical = "spark.canonical-graph"
  val CoauthorGraph = "spark.coauthor-graph"
  val Metrics = "spark.researcher-metrics"
  val Components = "spark.connected-components"
  val Communities = "spark.communities"
  val Bridges = "spark.bridges"
  val KCore = "spark.k-core"
  val Paths = "spark.bounded-paths"
  val Temporal = "spark.temporal-analysis"
  val Summaries = "spark.semantic-summaries"
}
