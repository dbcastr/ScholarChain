package scholarchain.spark.exports

import scholarchain.core.model.{
  CoauthorEdge,
  GraphEdge,
  GraphNode,
  Provenance,
  ResearcherMetrics,
  SourceSnapshot
}
import scholarchain.spark.graph.IntegrityViolation
import scholarchain.spark.input.InputReject

/**
 * The Parquet schemas of this stage.
 *
 * Why separate row types instead of writing the `core` records directly: the core contracts use
 * `Vector`, `Option`, and `Map` in shapes that make a stable columnar schema awkward, and an export
 * schema is a published interface that storage-engineer loads in Phase 7. These rows are therefore
 * an explicit, versioned flattening.
 *
 * Validation, dataset by dataset:
 *   - the rows flattened from a `core` record (`GraphNodeRow`, `GraphEdgeRow`, `CoauthorEdgeRow`,
 *     `ResearcherMetricsRow`) are built only from a record that has already passed that record's
 *     `core` validator, so those tables cannot contain a record that violates its contract;
 *   - the nine datasets this stage defines itself (`ComponentRow`, `CommunityRow`,
 *     `CommunityEdgeRow`, `BridgeRow`, `PathEvidenceRow`, `DistanceEstimateRow`,
 *     `TemporalChangeRow`, `SupportingWorkRow` and `WorkIdentityRow`) have no `core` record, so
 *     each one is checked against [[RowContracts]] before export and a row that fails is written to
 *     `integrity-violations` instead of to its table;
 *   - `SemanticSummaryRow` is admitted only with a chunk ID minted by the `core` `ChunkId` formula
 *     over its content hash, and a text unit whose ID cannot be minted is written to
 *     `integrity-violations` by `Summaries`.
 * No exported row is therefore unchecked, and no check is a null check.
 *
 * Every row carries, at minimum: its schema version, the run ID, the metric or policy version that
 * governs it, its graph window where the row is windowed, and full provenance. A field that does
 * not apply to a row is `None`, never a zero: a consumer must be able to tell "not applicable" from
 * "measured as zero".
 */
final case class ProvRow(
    sources: Seq[String],
    sourceRecordIds: Seq[String],
    runId: String,
    producer: String,
    producerVersion: String,
    contentHash: Option[String]
)

object ProvRow {

  /** `<sourceType>/<snapshot>`, the same key the core provenance ordering uses. */
  def sourceKey(s: SourceSnapshot): String = Provenance.sourceKey(s)

  def of(p: Provenance): ProvRow =
    ProvRow(
      p.sources.map(sourceKey),
      p.sourceRecordIds,
      p.runId,
      p.producer,
      p.producerVersion,
      p.contentHash
    )
}

final case class GraphNodeRow(
    schemaVersion: String,
    nodeId: String,
    nodeType: String,
    properties: Map[String, String],
    runId: String,
    provenance: ProvRow
)

object GraphNodeRow {
  def of(n: GraphNode): GraphNodeRow =
    GraphNodeRow(
      n.schemaVersion,
      n.nodeId,
      n.nodeType.wire,
      n.properties,
      n.provenance.runId,
      ProvRow.of(n.provenance)
    )
}

final case class GraphEdgeRow(
    schemaVersion: String,
    edgeId: String,
    edgeType: String,
    fromId: String,
    toId: String,
    policyVersion: String,
    sourceEvidence: Seq[String],
    properties: Map[String, String],
    runId: String,
    provenance: ProvRow
)

object GraphEdgeRow {
  def of(e: GraphEdge): GraphEdgeRow =
    GraphEdgeRow(
      e.schemaVersion,
      e.edgeId,
      e.edgeType.wire,
      e.fromId,
      e.toId,
      e.policyVersion,
      e.sourceEvidence,
      e.properties,
      e.provenance.runId,
      ProvRow.of(e.provenance)
    )
}

final case class CoauthorEdgeRow(
    schemaVersion: String,
    edgeId: String,
    researcherA: String,
    researcherB: String,
    policyVersion: String,
    jointPublicationCount: Long,
    firstCollaborationYear: Int,
    lastCollaborationYear: Int,
    representativeWorkIds: Seq[String],
    supportingWorkIdsRef: Option[String],
    runId: String,
    provenance: ProvRow,
    windowStartYear: Int,
    windowEndYear: Int
)

object CoauthorEdgeRow {
  def of(e: CoauthorEdge): CoauthorEdgeRow =
    CoauthorEdgeRow(
      e.schemaVersion,
      e.edgeId,
      e.researcherA,
      e.researcherB,
      e.policyVersion,
      e.jointPublicationCount,
      e.firstCollaborationYear,
      e.lastCollaborationYear,
      e.representativeWorkIds,
      e.supportingWorkIdsRef,
      e.provenance.runId,
      ProvRow.of(e.provenance),
      e.windowStartYear,
      e.windowEndYear
    )
}

final case class ResearcherMetricsRow(
    schemaVersion: String,
    researcherId: String,
    metricVersion: String,
    publicationCount: Long,
    distinctCoauthorCount: Long,
    totalCoauthorOccurrences: Long,
    averageCoauthorsPerPaper: Double,
    maximumCoauthorsOnOnePaper: Long,
    maximumTeamWorkIds: Seq[String],
    weightedDegree: Double,
    componentId: String,
    componentSize: Long,
    communityId: Option[String],
    communitySize: Option[Long],
    bridgeMetricName: Option[String],
    bridgeScore: Option[Double],
    coreness: Option[Int],
    graphPolicyVersion: String,
    runId: String,
    provenance: ProvRow,
    windowStartYear: Int,
    windowEndYear: Int
)

object ResearcherMetricsRow {
  def of(
      m: ResearcherMetrics,
      communitySize: Option[Long],
      graphPolicyVersion: String
  ): ResearcherMetricsRow =
    ResearcherMetricsRow(
      m.schemaVersion,
      m.researcherId,
      m.metricVersion,
      m.publicationCount,
      m.distinctCoauthorCount,
      m.totalCoauthorOccurrences,
      m.averageCoauthorsPerPaper,
      m.maximumCoauthorsOnOnePaper,
      m.maximumTeamWorkIds,
      m.weightedDegree,
      m.componentId,
      m.componentSize,
      m.communityId,
      communitySize,
      m.bridgeMetricName,
      m.bridgeScore,
      m.coreness,
      graphPolicyVersion,
      m.provenance.runId,
      ProvRow.of(m.provenance),
      m.windowStartYear,
      m.windowEndYear
    )
}

final case class SupportingWorkRow(
    schemaVersion: String,
    edgeId: String,
    researcherA: String,
    researcherB: String,
    workId: String,
    year: Int,
    runId: String,
    provenance: ProvRow,
    windowStartYear: Int,
    windowEndYear: Int
)

final case class ComponentRow(
    schemaVersion: String,
    componentId: String,
    representativeResearcherId: String,
    size: Long,
    isLargest: Boolean,
    fractionOfResearchers: Double,
    metricVersion: String,
    algorithm: String,
    iterations: Int,
    converged: Boolean,
    runId: String,
    provenance: ProvRow,
    windowStartYear: Int,
    windowEndYear: Int
)

final case class CommunityRow(
    schemaVersion: String,
    communityId: String,
    representativeResearcherId: String,
    size: Long,
    internalEdges: Long,
    crossCommunityEdges: Long,
    distinctNeighbourCommunities: Long,
    algorithmName: String,
    algorithmVersion: String,
    algorithmParameters: Map[String, String],
    iterations: Int,
    converged: Boolean,
    limitations: String,
    metricVersion: String,
    runId: String,
    provenance: ProvRow,
    windowStartYear: Int,
    windowEndYear: Int
)

final case class CommunityEdgeRow(
    schemaVersion: String,
    communityA: String,
    communityB: String,
    edgeCount: Long,
    jointPublicationCount: Long,
    metricVersion: String,
    runId: String,
    provenance: ProvRow,
    windowStartYear: Int,
    windowEndYear: Int
)

/**
 * One bridge measure of one researcher in one window.
 *
 * `score` is the measure's comparable value and `rawScore` what the algorithm accumulated before
 * normalization. The three fields that describe a *sampled, depth-bounded* measure
 * (`sampledSources`, `maxDepth`, `truncated`) and the one that describes an *exact one-hop* measure
 * (`distinctCommunitiesConnected`) are optional, because they do not all apply to every measure: a
 * cross-community-degree row leaves the sampling fields empty, and an approximate-betweenness row
 * leaves `distinctCommunitiesConnected` empty rather than claiming zero connected communities.
 */
final case class BridgeRow(
    schemaVersion: String,
    researcherId: String,
    measureName: String,
    measureVersion: String,
    score: Double,
    rawScore: Double,
    distinctCommunitiesConnected: Option[Long],
    ownCommunityId: Option[String],
    sampledSources: Option[Int],
    maxDepth: Option[Int],
    truncated: Option[Boolean],
    isSelectedMeasure: Boolean,
    parameters: Map[String, String],
    limitations: String,
    metricVersion: String,
    runId: String,
    provenance: ProvRow,
    windowStartYear: Int,
    windowEndYear: Int
)

final case class PathEvidenceRow(
    schemaVersion: String,
    pathId: String,
    sourceResearcherId: String,
    targetResearcherId: String,
    hopCount: Int,
    researcherPath: Seq[String],
    edgeIds: Seq[String],
    jointPublicationCounts: Seq[Long],
    algorithm: String,
    maxDepth: Int,
    status: String,
    metricVersion: String,
    runId: String,
    provenance: ProvRow,
    windowStartYear: Int,
    windowEndYear: Int
)

/**
 * The sampled-root distance estimate of one component in one window.
 *
 * `sampledRoots` is the number of roots the sample actually drew in this component, which is what
 * the estimate's variance depends on; `rootsRequestedPerComponent` is the configured bound it was
 * drawn under. They differ whenever the component is smaller than the bound, and both are written
 * so that a consumer can judge the sampling bias from the row alone.
 */
final case class DistanceEstimateRow(
    schemaVersion: String,
    componentId: String,
    componentSize: Long,
    sampledRoots: Int,
    rootsRequestedPerComponent: Int,
    seed: Long,
    reachedPairs: Long,
    meanDistance: Double,
    effectiveDiameterQuantile: Double,
    effectiveDiameter: Int,
    maxObservedDistance: Int,
    maxDepth: Int,
    truncated: Boolean,
    method: String,
    limitations: String,
    metricVersion: String,
    runId: String,
    provenance: ProvRow,
    windowStartYear: Int,
    windowEndYear: Int
)

final case class TemporalChangeRow(
    schemaVersion: String,
    researcherId: String,
    fromWindowStartYear: Int,
    fromWindowEndYear: Int,
    toWindowStartYear: Int,
    toWindowEndYear: Int,
    windowsOverlap: Boolean,
    windowLengthsEqual: Boolean,
    comparable: Boolean,
    inclusionNote: String,
    publicationCountDelta: Long,
    distinctCoauthorCountDelta: Long,
    averageCoauthorsPerPaperDelta: Double,
    maximumCoauthorsOnOnePaperDelta: Long,
    weightedDegreeDelta: Double,
    corenessDelta: Option[Int],
    bridgeScoreDelta: Option[Double],
    componentChanged: Boolean,
    communityChanged: Boolean,
    presentInFromWindow: Boolean,
    presentInToWindow: Boolean,
    metricVersion: String,
    runId: String,
    provenance: ProvRow
)

final case class SemanticSummaryRow(
    schemaVersion: String,
    chunkId: String,
    entityId: String,
    text: String,
    textHash: String,
    summaryVersion: String,
    metricVersion: String,
    evidenceRefs: Seq[String],
    windowStartYear: Option[Int],
    windowEndYear: Option[Int],
    runId: String,
    provenance: ProvRow,
    documentType: String
)

final case class IntegrityViolationRow(
    schemaVersion: String,
    code: String,
    subjectType: String,
    subjectId: String,
    detail: String,
    windowStartYear: Option[Int],
    windowEndYear: Option[Int],
    runId: String,
    stage: String
)

object IntegrityViolationRow {
  val SchemaVersion = "graph-integrity-violation-v1"

  def of(v: IntegrityViolation, runId: String): IntegrityViolationRow =
    IntegrityViolationRow(
      SchemaVersion,
      v.code,
      v.subjectType,
      v.subjectId,
      v.detail,
      v.windowStartYear,
      v.windowEndYear,
      runId,
      v.stage
    )
}

final case class InputRejectRow(
    schemaVersion: String,
    file: String,
    recordHash: String,
    codes: Seq[String],
    fields: Seq[String],
    runId: String,
    dataset: String
)

object InputRejectRow {
  val SchemaVersion = "graph-input-reject-v1"

  def of(r: InputReject, runId: String): InputRejectRow =
    InputRejectRow(
      SchemaVersion,
      r.file,
      r.recordHash,
      r.codes,
      r.fields,
      runId,
      r.dataset
    )
}

/** Schema versions of the datasets this stage defines (the core records keep their own). */
object RowSchemas {
  val SupportingWork = "supporting-work-v1"
  val Component = "graph-component-v1"
  val Community = "graph-community-v1"
  val CommunityEdge = "graph-community-edge-v1"
  val Bridge = "graph-bridge-v1"
  val PathEvidence = "graph-path-evidence-v1"
  val DistanceEstimate = "graph-distance-estimate-v1"
  val TemporalChange = "graph-temporal-change-v1"
  val SemanticSummary = "semantic-summary-v1"
}
