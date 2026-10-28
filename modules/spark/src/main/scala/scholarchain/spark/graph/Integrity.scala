package scholarchain.spark.graph

import scholarchain.core.ids.IdOrdering

/**
 * One integrity violation or deliberate exclusion, counted and written to the run's
 * `integrity-violations` dataset. Nothing is dropped silently: a record that cannot enter the graph
 * leaves a row naming the stage, the code, the subject, and a message that quotes identifiers only.
 */
final case class IntegrityViolation(
    stage: String,
    code: String,
    subjectType: String,
    subjectId: String,
    detail: String,
    windowStartYear: Option[Int],
    windowEndYear: Option[Int]
)

/** Stable violation codes. Consumers match on these, never on `detail`. */
object IntegrityCode {

  /** A record that did not satisfy its core contract and was excluded. */
  val RecordContractViolation = "RECORD_CONTRACT_VIOLATION"

  /** An edge endpoint that has no node in the canonical node tables; the edge is excluded. */
  val DanglingEdgeEndpoint = "DANGLING_EDGE_ENDPOINT"

  /** One mention carries accepted assignments to more than one researcher. */
  val MentionMultipleResearchers = "MENTION_MULTIPLE_RESEARCHERS"

  /** An accepted assignment names a researcher that has no canonical researcher record. */
  val ResolutionTargetMissing = "RESOLUTION_TARGET_MISSING"

  /** Two canonical researcher records share one researcher ID. */
  val DuplicateResearcher = "DUPLICATE_RESEARCHER"

  /** Source records of one work disagree on its publication year; the smallest year is used. */
  val WorkYearDisagreement = "WORK_YEAR_DISAGREEMENT"

  /** A pair candidate whose mention is not resolved to a researcher; the pair is excluded. */
  val PairUnresolvedMention = "PAIR_UNRESOLVED_MENTION"

  /** Identity resolution mapped both sides of a pair onto one researcher; the pair is dropped. */
  val PairSelfAfterResolution = "PAIR_SELF_AFTER_RESOLUTION"

  /** A pair candidate without a publication year; it cannot enter any window. */
  val PairMissingYear = "PAIR_MISSING_YEAR"

  /** A pair candidate whose year lies outside every configured window. */
  val PairOutsideWindows = "PAIR_OUTSIDE_WINDOWS"

  /** An accepted work link names a work ID with no canonical work record. */
  val WorkLinkUnknownWork = "WORK_LINK_UNKNOWN_WORK"

  /** A work's publication team disagrees with the number of its authorship records. */
  val TeamSizeMismatch = "TEAM_SIZE_MISMATCH"

  /** A work without a publication year; its authorships cannot enter any window. */
  val WorkMissingYear = "WORK_MISSING_YEAR"

  /**
   * A coauthor edge exists for a researcher with no resolved publication in the same window. The
   * researcher is not a vertex of that window's graph and has no metric row there, and its
   * in-window edges are excluded from the window graph.
   */
  val EdgeWithoutPublication = "EDGE_WITHOUT_PUBLICATION"

  /**
   * A canonical researcher that has no `researcher-metrics` row in any configured window, because
   * no work with a resolved authorship of theirs falls inside one. The researcher keeps its node
   * and its edges; this code is what makes the gap between the canonical researcher table and the
   * metric table explicit instead of a silent difference in two counts.
   */
  val ResearcherWithoutWindowMetrics = "RESEARCHER_WITHOUT_WINDOW_METRICS"

  /** A benchmark pair with no path within the configured depth bound. */
  val PathBeyondDepthBound = "PATH_BEYOND_DEPTH_BOUND"

  /** A derived output record that failed its core contract before export. */
  val OutputContractViolation = "OUTPUT_CONTRACT_VIOLATION"
}

/** Bounded, canonical identifier sets: the one serialization of an evidence list. */
object Ids {

  /**
   * The `max` smallest identifiers of the union, sorted and distinct. Commutative and associative,
   * so it is a valid `reduceByKey` combiner: merging bounded samples of two halves yields the same
   * bounded sample as the whole.
   */
  def merge(a: Vector[String], b: Vector[String], max: Int): Vector[String] =
    IdOrdering.canonicalSet(a ++ b).take(max)

  def bounded(ids: Vector[String], max: Int): Vector[String] =
    IdOrdering.canonicalSet(ids).take(max)
}
