package scholarchain.rag.workflow

import scala.util.control.NonFatal

import scholarchain.core.ids.{ContentHash, Hashing, IdOrdering}
import scholarchain.core.model.{
  CollaborationMetric, EvidenceItem, EvidenceType, ResearcherMetrics, TimeWindow
}
import upickle.default.{macroRW, read, write, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * Typed deterministic facts (`fact-text-v2`: metric, path and community-view facts carry the
 * completeness of the coauthor-graph measures, see [[MetricFact]]). The `text` of every
 * deterministic EvidenceItem the workflow builds is the compact JSON of exactly one fact, so a
 * persisted evidence bundle can be re-verified without any store: [[Facts.parse]] reads the fact
 * back and the claim verifier checks claims against it. Facts are produced only from graph and
 * metric store records, never from model output or vector retrieval. Text fields inside facts
 * (titles, names) are source data.
 */
sealed trait Fact extends Product with Serializable {
  def fact: String
}

/**
 * One stored rank of a metric record. `rankingIncompleteValues` is storage's count of ranked
 * records of the whole ranking (graph run, window, metric version) whose value is not exact
 * (`RankedResearcher.rankingIncompleteValues`): when it is above 0 the stored order is the order of
 * lower-bound or inexact values, so the rank is not an exact rank.
 */
@allowUnknownKeys(false)
final case class RankEntry(metric: String, rank: Int, rankingIncompleteValues: Int) {
  def rankingComplete: Boolean = rankingIncompleteValues == 0
}
object RankEntry { implicit val rw: ReadWriter[RankEntry] = macroRW }

/**
 * One stored researcher-metrics record (`researcher-metrics-v2`, all measures) and the ranks it
 * holds, plus the size of its community (Spark's `communitySize`, read with the record by
 * `MetricsReader.metricsWithCommunitySize`; set exactly when `communityId` is). `sourceContentHash`
 * is the content hash the stored record's own provenance carries (None when the producer recorded
 * none). The evidence item of a metric fact, like every derived fact, carries the hash of the fact
 * text in its provenance (see [[EvidenceBuilder.item]]).
 *
 * Completeness (`metric-completeness-v1`, the `core` consumer rule): the coauthor graph leaves out
 * the coauthor pairs of works with more than `pairExpansionLimit` authors. Of this researcher's
 * works, `unexpandedTeamWorkCount` were left out (`unexpandedTeamWorkIds`, a bounded canonical
 * sample, cited as the evidence of the omission), holding `unexpandedCoauthorOccurrences`
 * (researcher, resolved team mate) occurrences.
 *   - `degreeMeasuresComplete`: distinctCoauthorCount and weightedDegree are exact; otherwise they
 *     are lower bounds.
 *   - `structuralMeasuresComplete`: componentId, componentSize, communityId, communitySize,
 *     coreness and bridgeScore (and path, isolation and component-separation statements about the
 *     researcher) are exact; otherwise they were computed on a graph that lacks the left-out works.
 *   - The team measures (publicationCount, totalCoauthorOccurrences, averageCoauthorsPerPaper,
 *     maximumCoauthorsOnOnePaper) come from authorships and are always exact.
 */
@allowUnknownKeys(false)
final case class MetricFact(
    fact: String,
    researcherId: String,
    window: TimeWindow,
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
    communitySize: Option[Long],
    bridgeMetricName: Option[String],
    bridgeScore: Option[Double],
    coreness: Option[Int],
    unexpandedTeamWorkCount: Long,
    unexpandedTeamWorkIds: Vector[String],
    unexpandedCoauthorOccurrences: Long,
    pairExpansionLimit: Option[Int],
    degreeMeasuresComplete: Boolean,
    structuralMeasuresComplete: Boolean,
    ranks: Vector[RankEntry],
    sourceContentHash: Option[String]
) extends Fact {

  /**
   * Whether the stored value of `m` is exact (the `core` consumer rule, as storage's
   * `MetricKeys.valueComplete`): the team measures always; distinct coauthors and weighted degree
   * only with complete degree measures; bridge score and coreness only with complete structural
   * measures.
   */
  def valueComplete(m: CollaborationMetric): Boolean = m match {
    case CollaborationMetric.DistinctCoauthorCount | CollaborationMetric.WeightedDegree =>
      degreeMeasuresComplete
    case CollaborationMetric.BridgeScore | CollaborationMetric.Coreness =>
      structuralMeasuresComplete
    case _ => true
  }

  /** True when any measure of the record is not exact. */
  def incomplete: Boolean = !degreeMeasuresComplete || !structuralMeasuresComplete

  /**
   * The omission, in words, for labels and issues: how many works were left out, above which limit,
   * and (bounded) which. Empty-safe: a structurally incomplete record with no left-out work of its
   * own names the reason (a left-out work elsewhere in its component).
   */
  def omission: String = MetricFact.omission(
    researcherId,
    unexpandedTeamWorkCount,
    unexpandedTeamWorkIds,
    pairExpansionLimit
  )

  /** The exact stored value of a measure; None when the measure is undefined for the record. */
  def value(m: CollaborationMetric): Option[Double] = m match {
    case CollaborationMetric.PublicationCount => Some(publicationCount.toDouble)
    case CollaborationMetric.DistinctCoauthorCount => Some(distinctCoauthorCount.toDouble)
    case CollaborationMetric.TotalCoauthorOccurrences => Some(totalCoauthorOccurrences.toDouble)
    case CollaborationMetric.AverageCoauthorsPerPaper => Some(averageCoauthorsPerPaper)
    case CollaborationMetric.MaximumCoauthorsOnOnePaper =>
      Some(maximumCoauthorsOnOnePaper.toDouble)
    case CollaborationMetric.WeightedDegree => Some(weightedDegree)
    case CollaborationMetric.BridgeScore => bridgeScore
    case CollaborationMetric.Coreness => coreness.map(_.toDouble)
  }

  def rankOf(m: CollaborationMetric): Option[Int] = ranks.find(_.metric == m.wire).map(_.rank)
}

object MetricFact {
  val Kind = "metric-record-v2"
  implicit val rw: ReadWriter[MetricFact] = macroRW

  /** How many left-out work IDs a label or issue names (the rest are counted). */
  val MaxNamedWorks = 5

  def omission(
      researcherId: String,
      count: Long,
      workIds: Vector[String],
      limit: Option[Int]
  ): String =
    if (count <= 0L)
      s"the coauthor-graph component of $researcherId contains works with more authors than " +
        "the pair-expansion limit, whose coauthor pairs were not expanded"
    else {
      val shown = workIds.take(MaxNamedWorks)
      val rest = count - shown.size
      s"the record of $researcherId leaves out $count work(s) with " +
        limit.map(l => s"more than $l authors (the pair-expansion limit)")
          .getOrElse("more authors than the pair-expansion limit") +
        s", whose coauthor pairs were not expanded: ${shown.mkString(", ")}" +
        (if (rest > 0) s" and $rest more" else "")
    }

  def of(
      m: ResearcherMetrics,
      communitySize: Option[Long],
      ranks: Vector[(CollaborationMetric, Int, Int)]
  ): MetricFact =
    MetricFact(
      Kind,
      m.researcherId,
      TimeWindow(m.windowStartYear, m.windowEndYear),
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
      m.unexpandedTeamWorkCount,
      m.unexpandedTeamWorkIds,
      m.unexpandedCoauthorOccurrences,
      m.pairExpansionLimit,
      m.degreeMeasuresComplete,
      m.structuralMeasuresComplete,
      ranks.sortBy(_._1.wire).map { case (k, r, n) => RankEntry(k.wire, r, n) },
      Option(m.provenance).flatMap(_.contentHash)
    )
}

@allowUnknownKeys(false)
final case class NamedId(id: String, name: String)
object NamedId { implicit val rw: ReadWriter[NamedId] = macroRW }

/** One COAUTHORED_WITH edge of the graph window (canonical endpoint order). */
@allowUnknownKeys(false)
final case class EdgeFact(
    fact: String,
    edgeId: String,
    researcherA: String,
    researcherB: String,
    window: TimeWindow,
    policyVersion: String,
    jointPublicationCount: Long,
    firstCollaborationYear: Option[Int],
    lastCollaborationYear: Option[Int],
    representativeWorkIds: Vector[String],
    researcherNames: Vector[NamedId]
) extends Fact {
  def endpoints: Set[String] = Set(researcherA, researcherB)
}

object EdgeFact {
  val Kind = "coauthor-edge-v1"
  implicit val rw: ReadWriter[EdgeFact] = macroRW
}

/**
 * One bounded shortest coauthorship path found by a path template, with its hop edges.
 *
 * Completeness: `incompleteEndpoints` are the endpoints whose metric record (plan window) has
 * incomplete structural measures, or could not be read (fail closed). All researchers of a path
 * share one component, so when it is empty the path's whole component holds no left-out work and
 * the path is a shortest path of the full coauthor graph. Otherwise the path exists (its hops are
 * stored edges) but a shorter one may run through works above the pair-expansion limit: `hops` is
 * then only an upper bound of the shortest distance. `unexpandedTeamWorkIds` are the endpoints'
 * left-out works (canonical, bounded), cited as the evidence of the omission.
 */
@allowUnknownKeys(false)
final case class PathFact(
    fact: String,
    pathRef: String,
    window: TimeWindow,
    policyVersion: String,
    researcherPath: Vector[String],
    edgeIds: Vector[String],
    hops: Int,
    maxDepth: Int,
    researcherNames: Vector[NamedId],
    incompleteEndpoints: Vector[String],
    unexpandedTeamWorkIds: Vector[String]
) extends Fact {
  def structurallyComplete: Boolean = incompleteEndpoints.isEmpty
}

object PathFact {
  val Kind = "graph-path-v2"
  val RefPrefix = "graph-path:"
  val DomainTag = "scholarchain:runtime-graph-path:v1"
  implicit val rw: ReadWriter[PathFact] = macroRW

  /**
   * Content address of a runtime path (`graph-path-id-v1`): `graph-path:<start>-<end>:<hex64>`,
   * SHA-256 over `[DomainTag, start, end, policyVersion, seq(nodes), seq(edges)]`. It never equals
   * a Spark `path:...` evidence-path ID, so the two producers cannot collide.
   */
  def ref(w: TimeWindow, policyVersion: String, nodes: Vector[String], edges: Vector[String]) =
    s"$RefPrefix${w.startYear}-${w.endYear}:" + Hashing.digest(
      DomainTag,
      Vector(
        Hashing.int(w.startYear.toLong),
        Hashing.int(w.endYear.toLong),
        Hashing.str(policyVersion),
        Hashing.seq(nodes),
        Hashing.seq(edges)
      )
    )
}

/**
 * A Work vertex (works-by-ids-v1): cited by the coauthor edges `edgeIds`, and/or one of the
 * maximum-team works (`ResearcherMetrics.maximumTeamWorkIds`) of the researchers `maximumTeamOf`.
 */
@allowUnknownKeys(false)
final case class PublicationFact(
    fact: String,
    workId: String,
    title: Option[String],
    year: Option[Int],
    edgeIds: Vector[String],
    maximumTeamOf: Vector[String]
) extends Fact

object PublicationFact {
  val Kind = "publication-v1"
  implicit val rw: ReadWriter[PublicationFact] = macroRW
}

/**
 * A neighbouring community seen through examined coauthors: how many of them are in it, and its
 * size when the coauthor's metric record carries one.
 */
@allowUnknownKeys(false)
final case class CommunityCount(communityId: String, coauthors: Int, communitySize: Option[Long])
object CommunityCount { implicit val rw: ReadWriter[CommunityCount] = macroRW }

/**
 * A researcher's community position derived from stored records: its community, and the community
 * of each examined direct coauthor (from the coauthors' metric records).
 *   - `coauthorsSeen`: direct coauthors returned by the bounded coauthor read;
 *   - `examinationBudget`: how many of them this view may examine (`maxEdgeEvidenceFetches`, per
 *     researcher); `examined`: how many were examined;
 *   - `sameCommunityCoauthorIds`, `crossCommunityCoauthorIds`: examined coauthors whose metric
 *     record names a community (the same as, or another than, the researcher's);
 *   - `unclassifiedCoauthorIds`: examined coauthors whose community is unknown (no metric record,
 *     no community in it, or a failed read); they are in neither list;
 *   - `truncated`: the coauthor list hit its limit, or the budget left coauthors unexamined;
 *   - `structuralMeasuresComplete`: the researcher's own metric record has complete structural
 *     measures (false when the record is unknown). When false, its coauthor list and the community
 *     labels of it and its coauthors (who share its component) were computed without the works
 *     above the pair-expansion limit (`unexpandedTeamWorkIds`, the researcher's own left-out
 *     works);
 *   - `partial`: the counts describe only part of the coauthors: `truncated`, any unclassified
 *     coauthor, the researcher's own community unknown, or incomplete structural measures. Counts
 *     of a partial view are lower bounds of the examined subset, never exact totals.
 */
@allowUnknownKeys(false)
final case class CommunityViewFact(
    fact: String,
    researcherId: String,
    window: TimeWindow,
    communityId: Option[String],
    communitySize: Option[Long],
    coauthorsSeen: Int,
    examinationBudget: Int,
    examined: Int,
    sameCommunityCoauthorIds: Vector[String],
    crossCommunityCoauthorIds: Vector[String],
    unclassifiedCoauthorIds: Vector[String],
    neighborCommunities: Vector[CommunityCount],
    truncated: Boolean,
    structuralMeasuresComplete: Boolean,
    unexpandedTeamWorkIds: Vector[String],
    partial: Boolean
) extends Fact

object CommunityViewFact {
  val Kind = "community-view-v2"
  val RefPrefix = "community-view-"
  implicit val rw: ReadWriter[CommunityViewFact] = macroRW
}

/** One affiliation: the institution ID and, when the index had it, the institution's name. */
@allowUnknownKeys(false)
final case class AffiliationRef(institutionId: String, name: Option[String]) {
  def label: String = name.getOrElse(institutionId)
}
object AffiliationRef { implicit val rw: ReadWriter[AffiliationRef] = macroRW }

/**
 * Identity evidence: one candidate researcher for a name in the question (or an ID given in it),
 * with the entity-resolution confidence, source identifiers (`sourceIdsTruncated` when the index
 * kept only part of them), affiliations and coauthor context used to disambiguate. `status` is
 * RESOLVED (the resolver chose it) or CANDIDATE (ambiguous).
 */
@allowUnknownKeys(false)
final case class IdentityFact(
    fact: String,
    researcherId: String,
    queryName: Option[String],
    displayName: Option[String],
    status: String,
    confidence: Double,
    sourceIds: Vector[String],
    sourceIdsTruncated: Boolean,
    affiliations: Vector[AffiliationRef],
    coauthorIds: Vector[String],
    erPolicyVersion: String,
    erRunId: String,
    reasons: Vector[String]
) extends Fact

object IdentityFact {
  val Kind = "identity-resolution-v1"
  val Resolved = "RESOLVED"
  val Candidate = "CANDIDATE"
  implicit val rw: ReadWriter[IdentityFact] = macroRW
}

/**
 * Identity evidence for a non-resolvable homonym: a marker of storage's name index
 * (`researcher-name-marker-v1`) under the name key of a name in the question. Entity resolution
 * left a researcher (or a refused researcher row) with this name out of resolvable candidacy, so
 * the name can never be resolved from the index. Only what the marker holds is shown: the marker
 * ID, the researcher ID when the marker has one, and the exclusion reason. No display name,
 * confidence, source IDs or affiliations exist for it, and none are invented. `status` is always
 * NOT_RESOLVABLE.
 */
@allowUnknownKeys(false)
final case class NameMarkerFact(
    fact: String,
    queryName: String,
    nameKey: String,
    markerId: String,
    researcherId: Option[String],
    reason: String,
    status: String,
    erPolicyVersion: String,
    erRunId: String
) extends Fact

object NameMarkerFact {
  val Kind = "identity-marker-v1"
  val NotResolvable = "NOT_RESOLVABLE"
  implicit val rw: ReadWriter[NameMarkerFact] = macroRW
}

/**
 * The comparison key of publication titles (`title-key-v1`): NFKC, case-folded (ROOT), every run of
 * characters that are not letters, digits or marks replaced by one space, trimmed. Unlike the
 * person-name key (`core` NameKey) it keeps every word, including trailing years, so two titles
 * that differ only in a number never compare equal. Used only to compare a stated title with a
 * publication record; it never becomes query text.
 */
object TitleKey {
  val Version = "title-key-v1"
  def of(title: String): String =
    java.text.Normalizer
      .normalize(Option(title).getOrElse(""), java.text.Normalizer.Form.NFKC)
      .toLowerCase(java.util.Locale.ROOT)
      .toUpperCase(java.util.Locale.ROOT)
      .toLowerCase(java.util.Locale.ROOT)
      .replaceAll("[^\\p{L}\\p{N}\\p{M}]+", " ")
      .trim
}

object Facts {
  val Version = "fact-text-v2"

  def render(f: Fact): String = f match {
    case x: MetricFact => write(x)
    case x: EdgeFact => write(x)
    case x: PathFact => write(x)
    case x: PublicationFact => write(x)
    case x: CommunityViewFact => write(x)
    case x: IdentityFact => write(x)
    case x: NameMarkerFact => write(x)
  }

  /** The evidence type a fact is carried by. */
  def evidenceType(f: Fact): EvidenceType = f match {
    case _: MetricFact => EvidenceType.MetricRecord
    case _: EdgeFact => EvidenceType.CoauthorEdge
    case _: PathFact => EvidenceType.GraphPath
    case _: PublicationFact => EvidenceType.Publication
    case _: CommunityViewFact => EvidenceType.CommunityRecord
    case _: IdentityFact => EvidenceType.IdentityResolution
    case _: NameMarkerFact => EvidenceType.IdentityResolution
  }

  def json(f: Fact): ujson.Value = ujson.read(render(f))

  /** Content address for derived records: `<prefix><hex64>` over the fact text. */
  def contentRef(prefix: String, f: Fact): String =
    prefix + ContentHash.ofText(render(f)).stripPrefix(ContentHash.Prefix)

  /** The fact of a deterministic evidence item; semantic items never carry facts. */
  def parse(e: EvidenceItem): Either[String, Fact] =
    if (!e.evidenceType.deterministic) Left(s"${e.evidenceType.wire} is semantic context")
    else
      e.text.toRight("deterministic evidence without fact text").flatMap { t =>
        try {
          val f: Fact = e.evidenceType match {
            case EvidenceType.MetricRecord => read[MetricFact](t)
            case EvidenceType.CoauthorEdge => read[EdgeFact](t)
            case EvidenceType.GraphPath => read[PathFact](t)
            case EvidenceType.Publication => read[PublicationFact](t)
            case EvidenceType.CommunityRecord => read[CommunityViewFact](t)
            case EvidenceType.IdentityResolution =>
              if (ujson.read(t).obj.get("fact").flatMap(_.strOpt).contains(NameMarkerFact.Kind))
                read[NameMarkerFact](t)
              else read[IdentityFact](t)
            case other => throw new IllegalArgumentException(s"no fact for ${other.wire}")
          }
          val expected = f match {
            case _: MetricFact => MetricFact.Kind
            case _: EdgeFact => EdgeFact.Kind
            case _: PathFact => PathFact.Kind
            case _: PublicationFact => PublicationFact.Kind
            case _: CommunityViewFact => CommunityViewFact.Kind
            case _: IdentityFact => IdentityFact.Kind
            case _: NameMarkerFact => NameMarkerFact.Kind
          }
          if (f.fact != expected) Left(s"fact kind ${f.fact} is not $expected")
          else if (render(f) != t) Left("fact text is not in canonical form")
          else Right(f)
        } catch {
          case NonFatal(ex) => Left(s"fact text does not decode: ${ex.getClass.getSimpleName}")
        }
      }

  /** Researcher display names known from facts (identity and edge or path name lists). */
  def names(fs: Vector[Fact]): Map[String, String] =
    fs.flatMap {
      case i: IdentityFact => i.displayName.map(i.researcherId -> _).toVector
      case e: EdgeFact => e.researcherNames.map(n => n.id -> n.name)
      case p: PathFact => p.researcherNames.map(n => n.id -> n.name)
      case _ => Vector.empty
    }.groupBy(_._1).map { case (k, v) => k -> v.map(_._2).min(IdOrdering) }
}
