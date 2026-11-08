package scholarchain.core.model

import scala.util.Try

import scholarchain.core.ids.{
  AuthorMentionId,
  ChunkId,
  CoauthorEdgeId,
  DatasetSnapshotId,
  GraphEdgeId,
  IdOrdering,
  InstitutionId,
  MetricRecordId,
  ResearcherId,
  RunId,
  TopicId,
  VenueId,
  WorkId
}
import scholarchain.core.json.MapCodecs.*
import scholarchain.core.validation.{Checks, Validator, ViolationCode}
import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * A consolidated undirected coauthorship edge for one graph window and policy version.
 *
 * Pair rule: `researcherA < researcherB` under IdOrdering; self-pairs are invalid. `edgeId` must
 * equal `CoauthorEdgeId.of(researcherA, researcherB, windowStartYear, windowEndYear,
 * policyVersion)`. `representativeWorkIds` is a sorted, distinct, bounded sample;
 * `supportingWorkIdsRef` points at the complete list when it is stored separately.
 */
@allowUnknownKeys(false)
final case class CoauthorEdge(
    schemaVersion: String,
    edgeId: String,
    researcherA: String,
    researcherB: String,
    windowStartYear: Int,
    windowEndYear: Int,
    policyVersion: String,
    jointPublicationCount: Long,
    firstCollaborationYear: Int,
    lastCollaborationYear: Int,
    representativeWorkIds: Vector[String],
    supportingWorkIdsRef: Option[String],
    provenance: Provenance
)

object CoauthorEdge {
  val SchemaVersion = "coauthor-edge-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[CoauthorEdge] = macroRW

  implicit val validator: Validator[CoauthorEdge] =
    Validator[CoauthorEdge](SupportedSchemaVersions) { e =>
      Checks.record(e, e.provenance) { c =>
        c.schema("schemaVersion", e.schemaVersion, SupportedSchemaVersions)
        c.id("researcherA", e.researcherA, ResearcherId.isValid, "researcher")
        c.id("researcherB", e.researcherB, ResearcherId.isValid, "researcher")
        CoauthorPairCandidate.checkPairOrder(c, "researcherA", e.researcherA, e.researcherB)
        c.window("window", e.windowStartYear, e.windowEndYear)
        c.version("policyVersion", e.policyVersion)
        c.check(
          e.jointPublicationCount >= 1,
          "jointPublicationCount",
          ViolationCode.InvalidValue,
          "an edge needs at least one joint publication"
        )
        c.check(
          e.firstCollaborationYear <= e.lastCollaborationYear,
          "firstCollaborationYear",
          ViolationCode.InvalidTimeWindow,
          s"first collaboration year ${e.firstCollaborationYear} exceeds last ${e.lastCollaborationYear}"
        )
        c.check(
          e.firstCollaborationYear >= e.windowStartYear &&
            e.lastCollaborationYear <= e.windowEndYear,
          "firstCollaborationYear",
          ViolationCode.InvalidTimeWindow,
          "collaboration years fall outside the graph window"
        )
        c.check(
          e.representativeWorkIds.nonEmpty,
          "representativeWorkIds",
          ViolationCode.MissingEvidence,
          "an edge needs at least one supporting work"
        )
        c.ids("representativeWorkIds", e.representativeWorkIds, WorkId.isValid, "work")
        c.check(
          e.representativeWorkIds == IdOrdering.canonicalSet(e.representativeWorkIds),
          "representativeWorkIds",
          ViolationCode.Inconsistent,
          "representative work IDs must be sorted and distinct"
        )
        c.check(
          e.representativeWorkIds.size.toLong <= e.jointPublicationCount,
          "representativeWorkIds",
          ViolationCode.Inconsistent,
          "more representative works than joint publications"
        )
        e.supportingWorkIdsRef.foreach(r => c.nonBlank("supportingWorkIdsRef", r))
        CoauthorEdgeId.of(
          e.researcherA,
          e.researcherB,
          e.windowStartYear,
          e.windowEndYear,
          e.policyVersion
        ) match {
          case Right(expected) =>
            c.check(
              e.edgeId == expected,
              "edgeId",
              ViolationCode.IdMismatch,
              s"edge ID '${e.edgeId}' differs from '$expected'"
            )
          case Left(_) =>
            c.id("edgeId", e.edgeId, CoauthorEdgeId.isValid, "coauthor edge")
        }
        Provenance.check(c, "provenance", e.provenance)
      }
    }
}

/**
 * Spark-computed collaboration measures for one researcher and one window. All components stay
 * visible; there is no composite score. Invariants: `averageCoauthorsPerPaper ==
 * totalCoauthorOccurrences / publicationCount` (0 when there are no publications),
 * `totalCoauthorOccurrences >= distinctCoauthorCount`, and `bridgeMetricName` is set exactly when
 * `bridgeScore` is.
 *
 * Completeness (`researcher-metrics-v2`). The coauthor graph leaves out the pairs of works whose
 * team exceeds the Hadoop pair-expansion limit (Hadoop `oversize-teams`). The team measures
 * (`publicationCount`, `totalCoauthorOccurrences`, `averageCoauthorsPerPaper`,
 * `maximumCoauthorsOnOnePaper`, `maximumTeamWorkIds`) come from authorships and are always
 * complete. The edge-derived measures may not be:
 *   - `unexpandedTeamWorkCount`: in-window works on which this researcher is a resolved author and
 *     whose pairs were not expanded (`<= publicationCount`).
 *   - `unexpandedTeamWorkIds`: a canonical (IdOrdering-sorted, distinct), possibly bounded sample
 *     of those works; the evidence. Non-empty exactly when the count is above 0, and never larger
 *     than the count.
 *   - `unexpandedCoauthorOccurrences`: the coauthor occurrences on those works that the graph does
 *     not contain (`<= totalCoauthorOccurrences`, 0 when the count is 0).
 *   - `pairExpansionLimit`: the limit those works exceeded; defined exactly when the count is above
 *     0, and at least 1.
 *   - `degreeMeasuresComplete`: equals `unexpandedCoauthorOccurrences == 0`.
 *   - `structuralMeasuresComplete`: false whenever the degree measures are incomplete; it can also
 *     be false for a researcher whose component holds an incomplete researcher.
 *
 * Consumer rule (binding on every reader, including storage, RAG and services):
 *   - `distinctCoauthorCount` and `weightedDegree` are exact only when `degreeMeasuresComplete`;
 *     otherwise they are lower bounds for the graph that includes the left-out works.
 *   - `componentId`, `componentSize`, `communityId`, `coreness` and `bridgeScore` (and path,
 *     isolation or "different component" statements involving this researcher) are exact only when
 *     `structuralMeasuresComplete`.
 *   - An incomplete value is never presented as a verified exact value.
 *
 * `weightedDegree + unexpandedCoauthorOccurrences == totalCoauthorOccurrences` is deliberately not
 * a validation rule: work-year disagreements and edges excluded for other reasons can break it
 * legitimately. A record with no publications in the window has no unexpanded works and both flags
 * true. Schema `researcher-metrics-v1` (no completeness fields) is retired and no longer decodes,
 * so an old row is never read as complete.
 */
@allowUnknownKeys(false)
final case class ResearcherMetrics(
    schemaVersion: String,
    researcherId: String,
    windowStartYear: Int,
    windowEndYear: Int,
    metricVersion: String,
    publicationCount: Long,
    distinctCoauthorCount: Long,
    totalCoauthorOccurrences: Long,
    averageCoauthorsPerPaper: Double,
    maximumCoauthorsOnOnePaper: Long,
    maximumTeamWorkIds: Vector[String],
    weightedDegree: Double,
    componentId: String,
    componentSize: Long,
    communityId: Option[String],
    bridgeMetricName: Option[String],
    bridgeScore: Option[Double],
    coreness: Option[Int],
    unexpandedTeamWorkCount: Long,
    unexpandedTeamWorkIds: Vector[String],
    unexpandedCoauthorOccurrences: Long,
    pairExpansionLimit: Option[Int],
    degreeMeasuresComplete: Boolean,
    structuralMeasuresComplete: Boolean,
    provenance: Provenance
) {

  /**
   * The stable ID of this record (`MetricRecordId.of(researcherId, windowStartYear, windowEndYear,
   * metricVersion)`); it is the `referenceId` of METRIC_RECORD evidence citing this record. Not a
   * wire field.
   */
  def metricRecordId: Either[String, String] =
    MetricRecordId.of(researcherId, windowStartYear, windowEndYear, metricVersion)
}

object ResearcherMetrics {
  val SchemaVersion = "researcher-metrics-v2"

  /**
   * Retired: v1 rows carry no completeness fields, so reading one would mean guessing them. They
   * are refused (UNSUPPORTED_SCHEMA_VERSION) rather than read as complete.
   */
  val RetiredSchemaVersionV1 = "researcher-metrics-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)

  /**
   * The non-optional numeric and boolean keys. uPickle reads a JSON null there as 0 or false, which
   * the null scan cannot see, so a null count or flag could read as "nothing omitted, complete".
   * The reader refuses JSON null at these keys instead.
   */
  val NonNullablePrimitiveKeys: Vector[String] = Vector(
    "windowStartYear",
    "windowEndYear",
    "publicationCount",
    "distinctCoauthorCount",
    "totalCoauthorOccurrences",
    "averageCoauthorsPerPaper",
    "maximumCoauthorsOnOnePaper",
    "weightedDegree",
    "componentSize",
    "unexpandedTeamWorkCount",
    "unexpandedCoauthorOccurrences",
    "degreeMeasuresComplete",
    "structuralMeasuresComplete"
  )

  private val derived: ReadWriter[ResearcherMetrics] = macroRW

  /**
   * Writes with the derived codec. Reads strictly: every key is required (no case-class defaults),
   * unknown keys are rejected, and JSON null at a [[NonNullablePrimitiveKeys]] key is refused.
   */
  implicit val rw: ReadWriter[ResearcherMetrics] = ReadWriter.join(
    upickle.default.reader[ujson.Value].map[ResearcherMetrics] { v =>
      v.objOpt.foreach { o =>
        NonNullablePrimitiveKeys.foreach { k =>
          if (o.get(k).contains(ujson.Null))
            throw new IllegalArgumentException(s"$k must not be null")
        }
      }
      upickle.default.read[ResearcherMetrics](v)(derived)
    },
    derived
  )

  /** Relative tolerance for the A_r = T_r / P_r invariant. */
  val AverageTolerance = 1e-9

  implicit val validator: Validator[ResearcherMetrics] =
    Validator[ResearcherMetrics](SupportedSchemaVersions) { m =>
      Checks.record(m, m.provenance) { c =>
        c.schema("schemaVersion", m.schemaVersion, SupportedSchemaVersions)
        c.id("researcherId", m.researcherId, ResearcherId.isValid, "researcher")
        c.window("window", m.windowStartYear, m.windowEndYear)
        c.version("metricVersion", m.metricVersion)
        c.nonNegative("publicationCount", m.publicationCount)
        c.nonNegative("distinctCoauthorCount", m.distinctCoauthorCount)
        c.nonNegative("totalCoauthorOccurrences", m.totalCoauthorOccurrences)
        c.nonNegative("maximumCoauthorsOnOnePaper", m.maximumCoauthorsOnOnePaper)
        c.finite("averageCoauthorsPerPaper", m.averageCoauthorsPerPaper)
        c.finite("weightedDegree", m.weightedDegree)
        c.check(
          m.weightedDegree >= 0,
          "weightedDegree",
          ViolationCode.InvalidValue,
          "weighted degree is negative"
        )
        c.check(
          m.totalCoauthorOccurrences >= m.distinctCoauthorCount,
          "totalCoauthorOccurrences",
          ViolationCode.Inconsistent,
          "total coauthor occurrences below the distinct coauthor count"
        )
        if (m.publicationCount == 0) {
          c.check(
            m.distinctCoauthorCount == 0 && m.totalCoauthorOccurrences == 0 &&
              m.maximumCoauthorsOnOnePaper == 0 && m.averageCoauthorsPerPaper == 0.0 &&
              m.maximumTeamWorkIds.isEmpty,
            "publicationCount",
            ViolationCode.Inconsistent,
            "a researcher with no publications in the window has zero collaboration measures"
          )
        } else {
          val expected = m.totalCoauthorOccurrences.toDouble / m.publicationCount.toDouble
          c.check(
            math.abs(m.averageCoauthorsPerPaper - expected) <=
              AverageTolerance * math.max(1.0, expected),
            "averageCoauthorsPerPaper",
            ViolationCode.Inconsistent,
            s"average ${m.averageCoauthorsPerPaper} differs from total/publications = $expected"
          )
          c.check(
            m.maximumTeamWorkIds.nonEmpty,
            "maximumTeamWorkIds",
            ViolationCode.MissingEvidence,
            "the works responsible for the maximum team size are required"
          )
        }
        c.ids("maximumTeamWorkIds", m.maximumTeamWorkIds, WorkId.isValid, "work")
        c.distinct("maximumTeamWorkIds", m.maximumTeamWorkIds)
        c.nonBlank("componentId", m.componentId)
        c.check(
          m.componentSize >= 1,
          "componentSize",
          ViolationCode.InvalidValue,
          "a component contains at least the researcher"
        )
        m.communityId.foreach(x => c.nonBlank("communityId", x))
        c.check(
          m.bridgeMetricName.isDefined == m.bridgeScore.isDefined,
          "bridgeMetricName",
          ViolationCode.Inconsistent,
          "bridgeMetricName and bridgeScore must be set together"
        )
        m.bridgeMetricName.foreach(x => c.nonBlank("bridgeMetricName", x))
        m.bridgeScore.foreach(x => c.finite("bridgeScore", x))
        m.coreness.foreach(k =>
          c.check(k >= 0, "coreness", ViolationCode.InvalidValue, "coreness is negative")
        )
        checkCompleteness(c, m)
        Provenance.check(c, "provenance", m.provenance)
      }
    }

  private def checkCompleteness(c: Checks, m: ResearcherMetrics): Unit = {
    val n = m.unexpandedTeamWorkCount
    val omitted = m.unexpandedCoauthorOccurrences
    c.nonNegative("unexpandedTeamWorkCount", n)
    c.nonNegative("unexpandedCoauthorOccurrences", omitted)
    c.check(
      n <= m.publicationCount,
      "unexpandedTeamWorkCount",
      ViolationCode.Inconsistent,
      s"$n unexpanded team works exceed the ${m.publicationCount} publications in the window"
    )
    c.ids("unexpandedTeamWorkIds", m.unexpandedTeamWorkIds, WorkId.isValid, "work")
    c.canonicalSet("unexpandedTeamWorkIds", m.unexpandedTeamWorkIds)
    c.check(
      m.unexpandedTeamWorkIds.size.toLong <= math.max(n, 0L),
      "unexpandedTeamWorkIds",
      ViolationCode.Inconsistent,
      s"more unexpanded team work IDs than unexpandedTeamWorkCount $n"
    )
    c.check(
      n <= 0L || m.unexpandedTeamWorkIds.nonEmpty,
      "unexpandedTeamWorkIds",
      ViolationCode.MissingEvidence,
      "unexpanded team works need at least one work ID as evidence"
    )
    c.check(
      omitted <= m.totalCoauthorOccurrences,
      "unexpandedCoauthorOccurrences",
      ViolationCode.Inconsistent,
      s"$omitted omitted occurrences exceed totalCoauthorOccurrences ${m.totalCoauthorOccurrences}"
    )
    c.check(
      n != 0L || omitted == 0L,
      "unexpandedCoauthorOccurrences",
      ViolationCode.Inconsistent,
      "omitted coauthor occurrences without any unexpanded team work"
    )
    c.check(
      m.pairExpansionLimit.isDefined == (n > 0L),
      "pairExpansionLimit",
      ViolationCode.Inconsistent,
      "pairExpansionLimit is set exactly when unexpandedTeamWorkCount is above 0"
    )
    m.pairExpansionLimit.foreach(l =>
      c.check(l >= 1, "pairExpansionLimit", ViolationCode.InvalidValue, s"limit $l is below 1")
    )
    c.check(
      m.degreeMeasuresComplete == (omitted == 0L),
      "degreeMeasuresComplete",
      ViolationCode.Inconsistent,
      s"degreeMeasuresComplete must equal (unexpandedCoauthorOccurrences == 0), which is ${omitted ==
          0L}"
    )
    c.check(
      m.degreeMeasuresComplete || !m.structuralMeasuresComplete,
      "structuralMeasuresComplete",
      ViolationCode.Inconsistent,
      "structural measures cannot be complete while the degree measures are incomplete"
    )
    if (m.publicationCount == 0L)
      c.check(
        n == 0L && omitted == 0L && m.unexpandedTeamWorkIds.isEmpty &&
          m.pairExpansionLimit.isEmpty && m.degreeMeasuresComplete &&
          m.structuralMeasuresComplete,
        "publicationCount",
        ViolationCode.Inconsistent,
        "a researcher with no publications in the window has no unexpanded works and complete measures"
      )
  }
}

/**
 * One entity-linkage decision. `features` are the deterministic feature values used, `rulesFired`
 * the policy rules that fired, and `reasonCodes` the reasons for the outcome. `modelVersion` and
 * `promptVersion` are set together, only for LLM-adjudicated decisions. `decidedAt` is an ISO-8601
 * instant; it is recorded data and never an input to any ID.
 *
 * Identifier contract by `entityKind`:
 *   - RESEARCHER: `sourceId` is an author-mention ID; `targetId` is a valid ResearcherId
 *     (`orcid:<iD with valid check character>` or `sc-researcher:<policy>:<hex64>`). OpenAlex
 *     author IDs and other candidate external IDs are evidence (features, reason codes,
 *     provenance), never `targetId`.
 *   - WORK: `sourceId` and `targetId` are valid WorkIds.
 */
@allowUnknownKeys(false)
final case class MatchDecision(
    schemaVersion: String,
    entityKind: MatchEntityKind,
    sourceId: String,
    targetId: String,
    features: Map[String, Double],
    rulesFired: Vector[String],
    decision: MatchOutcome,
    confidence: Double,
    reasonCodes: Vector[String],
    policyVersion: String,
    modelVersion: Option[String],
    promptVersion: Option[String],
    decidedAt: String,
    runId: String,
    provenance: Provenance
)

object MatchDecision {
  val SchemaVersion = "match-decision-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[MatchDecision] = macroRW

  implicit val validator: Validator[MatchDecision] =
    Validator[MatchDecision](SupportedSchemaVersions) { d =>
      Checks.record(d, d.provenance) { c =>
        c.schema("schemaVersion", d.schemaVersion, SupportedSchemaVersions)
        d.entityKind match {
          case MatchEntityKind.Work =>
            c.id("sourceId", d.sourceId, WorkId.isValid, "work")
            c.id("targetId", d.targetId, WorkId.isValid, "work")
          case MatchEntityKind.Researcher =>
            c.id("sourceId", d.sourceId, AuthorMentionId.isValid, "author mention")
            // The target is a canonical researcher identity (orcid:<valid iD> or sc-researcher:).
            // Candidate external IDs such as openalex:A... are features or evidence, never targets.
            c.id("targetId", d.targetId, ResearcherId.isValid, "researcher")
        }
        c.check(
          d.sourceId != d.targetId,
          "targetId",
          ViolationCode.SelfPair,
          "a record cannot be matched to itself"
        )
        d.features.foreach { case (k, v) =>
          c.nonBlank(s"features{$k}", k)
          c.finite(s"features[$k]", v)
        }
        d.rulesFired.zipWithIndex.foreach { case (r, i) => c.nonBlank(s"rulesFired[$i]", r) }
        c.confidence("confidence", d.confidence)
        c.check(
          d.reasonCodes.nonEmpty,
          "reasonCodes",
          ViolationCode.EmptyField,
          "a decision needs at least one reason code"
        )
        d.reasonCodes.zipWithIndex.foreach { case (r, i) => c.nonBlank(s"reasonCodes[$i]", r) }
        c.version("policyVersion", d.policyVersion)
        c.check(
          d.modelVersion.isDefined == d.promptVersion.isDefined,
          "modelVersion",
          ViolationCode.Inconsistent,
          "modelVersion and promptVersion must be set together"
        )
        d.modelVersion.foreach(x => c.nonBlank("modelVersion", x))
        d.promptVersion.foreach(x => c.version("promptVersion", x))
        c.check(
          Try(java.time.Instant.parse(d.decidedAt)).isSuccess,
          "decidedAt",
          ViolationCode.InvalidValue,
          s"'${d.decidedAt}' is not an ISO-8601 instant"
        )
        c.id("runId", d.runId, RunId.isValid, "run")
        c.check(
          d.provenance.runId == d.runId,
          "runId",
          ViolationCode.Inconsistent,
          "runId differs from provenance.runId"
        )
        Provenance.check(c, "provenance", d.provenance)
      }
    }
}

/** A node of the research graph. `nodeId` must be a valid ID for `nodeType`. */
@allowUnknownKeys(false)
final case class GraphNode(
    schemaVersion: String,
    nodeId: String,
    nodeType: GraphNodeType,
    properties: Map[String, String],
    provenance: Provenance
)

object GraphNode {
  val SchemaVersion = "graph-node-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[GraphNode] = macroRW

  /** The ID validator for each node class. */
  def idValidator(t: GraphNodeType): String => Boolean = t match {
    case GraphNodeType.Researcher => ResearcherId.isValid
    case GraphNodeType.AuthorMention => AuthorMentionId.isValid
    case GraphNodeType.Work => WorkId.isValid
    case GraphNodeType.Venue => VenueId.isValid
    case GraphNodeType.Institution => InstitutionId.isValid
    case GraphNodeType.Topic => TopicId.isValid
    case GraphNodeType.TextChunk => ChunkId.isValid
    case GraphNodeType.DatasetSnapshot => DatasetSnapshotId.isValid
  }

  implicit val validator: Validator[GraphNode] =
    Validator[GraphNode](SupportedSchemaVersions) { n =>
      Checks.record(n, n.provenance) { c =>
        c.schema("schemaVersion", n.schemaVersion, SupportedSchemaVersions)
        c.id("nodeId", n.nodeId, idValidator(n.nodeType), n.nodeType.wire)
        n.properties.keys.foreach(k => c.nonBlank(s"properties{$k}", k))
        Provenance.check(c, "provenance", n.provenance)
      }
    }
}

/**
 * A typed graph edge. Undirected types store endpoints in canonical order and reject self-loops.
 * `edgeId` must equal `GraphEdgeId.of(edgeType, fromId, toId, policyVersion, sourceEvidence)`.
 * COAUTHORED_WITH edges must carry the integer properties `jointPublicationCount` (>= 1),
 * `firstCollaborationYear` <= `lastCollaborationYear`, and `windowStartYear` <= `windowEndYear`.
 */
@allowUnknownKeys(false)
final case class GraphEdge(
    schemaVersion: String,
    edgeId: String,
    edgeType: GraphEdgeType,
    fromId: String,
    toId: String,
    policyVersion: String,
    sourceEvidence: Vector[String],
    properties: Map[String, String],
    provenance: Provenance
)

object GraphEdge {
  val SchemaVersion = "graph-edge-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[GraphEdge] = macroRW

  val CoauthorProperties: Vector[String] = Vector(
    "jointPublicationCount",
    "firstCollaborationYear",
    "lastCollaborationYear",
    "windowStartYear",
    "windowEndYear"
  )

  private def isResearcherOrMention(s: String): Boolean =
    ResearcherId.isValid(s) || AuthorMentionId.isValid(s)

  /** Endpoint validators (from, to) per edge type, where the type constrains them. */
  def endpointValidators(t: GraphEdgeType): Option[(String => Boolean, String => Boolean)] =
    t match {
      case GraphEdgeType.CoauthoredWith => Some((ResearcherId.isValid, ResearcherId.isValid))
      case GraphEdgeType.Authored => Some((isResearcherOrMention, WorkId.isValid))
      case GraphEdgeType.ResolvesTo => Some((AuthorMentionId.isValid, ResearcherId.isValid))
      case GraphEdgeType.PublishedIn => Some((WorkId.isValid, VenueId.isValid))
      case GraphEdgeType.AffiliatedWith => Some((isResearcherOrMention, InstitutionId.isValid))
      case GraphEdgeType.HasTopic =>
        Some(((s: String) => WorkId.isValid(s) || ResearcherId.isValid(s), TopicId.isValid))
      case GraphEdgeType.DerivedFrom => Some(((s: String) => s.nonEmpty, DatasetSnapshotId.isValid))
      case GraphEdgeType.SupportedBy => None
    }

  implicit val validator: Validator[GraphEdge] =
    Validator[GraphEdge](SupportedSchemaVersions) { e =>
      Checks.record(e, e.provenance) { c =>
        c.schema("schemaVersion", e.schemaVersion, SupportedSchemaVersions)
        c.nonBlank("fromId", e.fromId)
        c.nonBlank("toId", e.toId)
        endpointValidators(e.edgeType).foreach { case (vf, vt) =>
          c.id("fromId", e.fromId, vf, s"${e.edgeType.wire} source")
          c.id("toId", e.toId, vt, s"${e.edgeType.wire} target")
        }
        if (e.edgeType.undirected)
          CoauthorPairCandidate.checkPairOrder(c, "fromId", e.fromId, e.toId)
        c.version("policyVersion", e.policyVersion)
        c.check(
          e.sourceEvidence.nonEmpty,
          "sourceEvidence",
          ViolationCode.MissingEvidence,
          "an edge needs source evidence"
        )
        c.check(
          e.sourceEvidence == IdOrdering.canonicalSet(e.sourceEvidence),
          "sourceEvidence",
          ViolationCode.Inconsistent,
          "source evidence must be sorted and distinct"
        )
        if (e.edgeType == GraphEdgeType.CoauthoredWith) checkCoauthorProperties(c, e.properties)
        GraphEdgeId.of(e.edgeType, e.fromId, e.toId, e.policyVersion, e.sourceEvidence) match {
          case Right(expected) =>
            c.check(
              e.edgeId == expected,
              "edgeId",
              ViolationCode.IdMismatch,
              s"edge ID '${e.edgeId}' differs from '$expected'"
            )
          case Left(_) => c.id("edgeId", e.edgeId, GraphEdgeId.isValid, "graph edge")
        }
        Provenance.check(c, "provenance", e.provenance)
      }
    }

  private def checkCoauthorProperties(c: Checks, props: Map[String, String]): Unit = {
    val parsed = CoauthorProperties.map { k =>
      val v = props.get(k).flatMap(s => Try(s.toLong).toOption.filter(_ => s.matches("-?[0-9]+")))
      c.check(
        v.isDefined,
        s"properties[$k]",
        ViolationCode.EmptyField,
        s"COAUTHORED_WITH requires integer property $k"
      )
      k -> v
    }.toMap
    for {
      n <- parsed("jointPublicationCount")
    } c.check(
      n >= 1,
      "properties[jointPublicationCount]",
      ViolationCode.InvalidValue,
      "must be >= 1"
    )
    for {
      f <- parsed("firstCollaborationYear")
      l <- parsed("lastCollaborationYear")
    } c.check(
      f <= l,
      "properties[firstCollaborationYear]",
      ViolationCode.InvalidTimeWindow,
      "first collaboration year exceeds last"
    )
    for {
      s <- parsed("windowStartYear")
      e <- parsed("windowEndYear")
    } c.check(
      s <= e,
      "properties[windowStartYear]",
      ViolationCode.InvalidTimeWindow,
      s"start year $s exceeds end year $e"
    )
  }
}
