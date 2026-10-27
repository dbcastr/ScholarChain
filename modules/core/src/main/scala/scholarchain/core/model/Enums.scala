package scholarchain.core.model

import upickle.default.{readwriter, ReadWriter}

/**
 * Closed vocabularies. Each value has one frozen wire string; decoding an unknown string fails.
 * Implemented as sealed classes with case objects so the same source compiles for Scala 3 and Scala
 * 2.13.
 */
trait WireValue {
  def wire: String
}

object WireEnum {

  /** Codec writing `wire` as a JSON string and rejecting unknown strings on read. */
  def readWriter[A <: WireValue](typeName: String, values: Vector[A]): ReadWriter[A] =
    readwriter[String].bimap[A](
      _.wire,
      s =>
        values
          .find(_.wire == s)
          .getOrElse(throw new IllegalArgumentException(s"unknown $typeName value: '$s'"))
    )
}

/** Selected datasets (datasets/dataset-manifest.yaml). opencitations is optional enrichment. */
sealed abstract class SourceType(val wire: String) extends WireValue with Product with Serializable
object SourceType {
  case object Dblp extends SourceType("dblp")
  case object OpenAlex extends SourceType("openalex")
  case object Orcid extends SourceType("orcid")
  case object Crossref extends SourceType("crossref")
  case object OpenCitations extends SourceType("opencitations")

  val values: Vector[SourceType] = Vector(Dblp, OpenAlex, Orcid, Crossref, OpenCitations)
  def fromWire(s: String): Option[SourceType] = values.find(_.wire == s)
  implicit val rw: ReadWriter[SourceType] = WireEnum.readWriter("SourceType", values)
}

/** Entity-linkage outcomes required by the spec's entity linkage policy. */
sealed abstract class MatchOutcome(val wire: String)
    extends WireValue
    with Product
    with Serializable
object MatchOutcome {
  case object Accepted extends MatchOutcome("ACCEPTED")
  case object Rejected extends MatchOutcome("REJECTED")
  case object Unresolved extends MatchOutcome("UNRESOLVED")
  case object Conflict extends MatchOutcome("CONFLICT")

  val values: Vector[MatchOutcome] = Vector(Accepted, Rejected, Unresolved, Conflict)
  def fromWire(s: String): Option[MatchOutcome] = values.find(_.wire == s)
  implicit val rw: ReadWriter[MatchOutcome] = WireEnum.readWriter("MatchOutcome", values)
}

/** What a MatchDecision links. */
sealed abstract class MatchEntityKind(val wire: String)
    extends WireValue
    with Product
    with Serializable
object MatchEntityKind {
  case object Researcher extends MatchEntityKind("RESEARCHER")
  case object Work extends MatchEntityKind("WORK")

  val values: Vector[MatchEntityKind] = Vector(Researcher, Work)
  def fromWire(s: String): Option[MatchEntityKind] = values.find(_.wire == s)
  implicit val rw: ReadWriter[MatchEntityKind] = WireEnum.readWriter("MatchEntityKind", values)
}

/**
 * Evidence kinds. `deterministic` evidence comes from graph or metric stores and may support exact
 * counts, paths, components, communities, bridges, and k-core values; non-deterministic evidence is
 * semantic context from vector retrieval and never supports those claims.
 */
sealed abstract class EvidenceType(val wire: String, val deterministic: Boolean)
    extends WireValue
    with Product
    with Serializable
object EvidenceType {
  case object MetricRecord extends EvidenceType("METRIC_RECORD", true)
  case object CoauthorEdge extends EvidenceType("COAUTHOR_EDGE", true)
  case object GraphPath extends EvidenceType("GRAPH_PATH", true)
  case object Publication extends EvidenceType("PUBLICATION", true)
  case object CommunityRecord extends EvidenceType("COMMUNITY_RECORD", true)
  case object IdentityResolution extends EvidenceType("IDENTITY_RESOLUTION", true)
  case object TextChunk extends EvidenceType("TEXT_CHUNK", false)
  case object ResearcherProfile extends EvidenceType("RESEARCHER_PROFILE", false)
  case object CommunitySummary extends EvidenceType("COMMUNITY_SUMMARY", false)
  case object PathSummary extends EvidenceType("PATH_SUMMARY", false)
  case object TopicInstitutionSummary extends EvidenceType("TOPIC_INSTITUTION_SUMMARY", false)

  val values: Vector[EvidenceType] = Vector(
    MetricRecord,
    CoauthorEdge,
    GraphPath,
    Publication,
    CommunityRecord,
    IdentityResolution,
    TextChunk,
    ResearcherProfile,
    CommunitySummary,
    PathSummary,
    TopicInstitutionSummary
  )
  def fromWire(s: String): Option[EvidenceType] = values.find(_.wire == s)
  implicit val rw: ReadWriter[EvidenceType] = WireEnum.readWriter("EvidenceType", values)
}

/** Spark-computed per-researcher collaboration measures (no opaque composite score). */
sealed abstract class CollaborationMetric(val wire: String)
    extends WireValue
    with Product
    with Serializable
object CollaborationMetric {
  case object PublicationCount extends CollaborationMetric("PUBLICATION_COUNT")
  case object DistinctCoauthorCount extends CollaborationMetric("DISTINCT_COAUTHOR_COUNT")
  case object TotalCoauthorOccurrences extends CollaborationMetric("TOTAL_COAUTHOR_OCCURRENCES")
  case object AverageCoauthorsPerPaper extends CollaborationMetric("AVERAGE_COAUTHORS_PER_PAPER")
  case object MaximumCoauthorsOnOnePaper
      extends CollaborationMetric("MAXIMUM_COAUTHORS_ON_ONE_PAPER")
  case object WeightedDegree extends CollaborationMetric("WEIGHTED_DEGREE")
  case object BridgeScore extends CollaborationMetric("BRIDGE_SCORE")
  case object Coreness extends CollaborationMetric("CORENESS")

  val values: Vector[CollaborationMetric] = Vector(
    PublicationCount,
    DistinctCoauthorCount,
    TotalCoauthorOccurrences,
    AverageCoauthorsPerPaper,
    MaximumCoauthorsOnOnePaper,
    WeightedDegree,
    BridgeScore,
    Coreness
  )
  def fromWire(s: String): Option[CollaborationMetric] = values.find(_.wire == s)
  implicit val rw: ReadWriter[CollaborationMetric] =
    WireEnum.readWriter("CollaborationMetric", values)
}

/** Allowlisted query-plan operations (spec Phase 9, QueryPlannerAgent). */
sealed abstract class QueryOperation(val wire: String)
    extends WireValue
    with Product
    with Serializable
object QueryOperation {
  case object ResearcherRanking extends QueryOperation("RESEARCHER_RANKING")
  case object MaximumTeamSize extends QueryOperation("MAXIMUM_TEAM_SIZE")
  case object DirectCoauthors extends QueryOperation("DIRECT_COAUTHORS")
  case object ShortestPath extends QueryOperation("SHORTEST_PATH")
  case object ComponentLookup extends QueryOperation("COMPONENT_LOOKUP")
  case object CommunityComparison extends QueryOperation("COMMUNITY_COMPARISON")
  case object BridgeRanking extends QueryOperation("BRIDGE_RANKING")
  case object TemporalComparison extends QueryOperation("TEMPORAL_COMPARISON")
  case object TopicFilter extends QueryOperation("TOPIC_FILTER")
  case object InstitutionFilter extends QueryOperation("INSTITUTION_FILTER")
  case object SemanticExplanation extends QueryOperation("SEMANTIC_EXPLANATION")

  val values: Vector[QueryOperation] = Vector(
    ResearcherRanking,
    MaximumTeamSize,
    DirectCoauthors,
    ShortestPath,
    ComponentLookup,
    CommunityComparison,
    BridgeRanking,
    TemporalComparison,
    TopicFilter,
    InstitutionFilter,
    SemanticExplanation
  )
  def fromWire(s: String): Option[QueryOperation] = values.find(_.wire == s)
  implicit val rw: ReadWriter[QueryOperation] = WireEnum.readWriter("QueryOperation", values)
}

/** Claim verification outcomes (spec Phase 9, ClaimVerificationAgent). */
sealed abstract class VerificationStatus(val wire: String)
    extends WireValue
    with Product
    with Serializable
object VerificationStatus {
  case object Verified extends VerificationStatus("VERIFIED")
  case object PartiallySupported extends VerificationStatus("PARTIALLY_SUPPORTED")
  case object Unsupported extends VerificationStatus("UNSUPPORTED")
  case object Conflicting extends VerificationStatus("CONFLICTING")

  val values: Vector[VerificationStatus] =
    Vector(Verified, PartiallySupported, Unsupported, Conflicting)
  def fromWire(s: String): Option[VerificationStatus] = values.find(_.wire == s)
  implicit val rw: ReadWriter[VerificationStatus] =
    WireEnum.readWriter("VerificationStatus", values)
}

/** Required node classes of the research graph model. */
sealed abstract class GraphNodeType(val wire: String)
    extends WireValue
    with Product
    with Serializable
object GraphNodeType {
  case object Researcher extends GraphNodeType("Researcher")
  case object AuthorMention extends GraphNodeType("AuthorMention")
  case object Work extends GraphNodeType("Work")
  case object Venue extends GraphNodeType("Venue")
  case object Institution extends GraphNodeType("Institution")
  case object Topic extends GraphNodeType("Topic")
  case object TextChunk extends GraphNodeType("TextChunk")
  case object DatasetSnapshot extends GraphNodeType("DatasetSnapshot")

  val values: Vector[GraphNodeType] =
    Vector(Researcher, AuthorMention, Work, Venue, Institution, Topic, TextChunk, DatasetSnapshot)
  def fromWire(s: String): Option[GraphNodeType] = values.find(_.wire == s)
  implicit val rw: ReadWriter[GraphNodeType] = WireEnum.readWriter("GraphNodeType", values)
}

/**
 * Required edge classes. `undirected` edges are logical undirected relationships: their endpoints
 * are stored in canonical order (fromId < toId by IdOrdering) and self-loops are invalid.
 */
sealed abstract class GraphEdgeType(val wire: String, val undirected: Boolean)
    extends WireValue
    with Product
    with Serializable
object GraphEdgeType {
  case object Authored extends GraphEdgeType("AUTHORED", false)
  case object ResolvesTo extends GraphEdgeType("RESOLVES_TO", false)
  case object CoauthoredWith extends GraphEdgeType("COAUTHORED_WITH", true)
  case object PublishedIn extends GraphEdgeType("PUBLISHED_IN", false)
  case object AffiliatedWith extends GraphEdgeType("AFFILIATED_WITH", false)
  case object HasTopic extends GraphEdgeType("HAS_TOPIC", false)
  case object DerivedFrom extends GraphEdgeType("DERIVED_FROM", false)
  case object SupportedBy extends GraphEdgeType("SUPPORTED_BY", false)

  val values: Vector[GraphEdgeType] = Vector(
    Authored,
    ResolvesTo,
    CoauthoredWith,
    PublishedIn,
    AffiliatedWith,
    HasTopic,
    DerivedFrom,
    SupportedBy
  )
  def fromWire(s: String): Option[GraphEdgeType] = values.find(_.wire == s)
  implicit val rw: ReadWriter[GraphEdgeType] = WireEnum.readWriter("GraphEdgeType", values)
}
