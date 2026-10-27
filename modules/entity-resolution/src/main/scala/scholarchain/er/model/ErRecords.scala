package scholarchain.er.model

import scholarchain.core.json.MapCodecs.sortedDoubleMapRW
import scholarchain.core.model.{
  CandidateRef,
  MatchEntityKind,
  MatchOutcome,
  Provenance,
  WireEnum,
  WireValue
}
import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * The evidence tier that produced a pair outcome (spec "Entity linkage policy", tiers 1 to 4).
 * Metrics are reported per path.
 */
sealed abstract class MatchPath(val wire: String) extends WireValue with Product with Serializable
object MatchPath {

  /** Tier 1: an authoritative identifier rule (DOI, arXiv, ORCID, OpenAlex, S2, repository URL). */
  case object ExactId extends MatchPath("EXACT_ID")

  /** Tier 2: exact normalized bibliographic fields or record structure. */
  case object DeterministicBibliographic extends MatchPath("DETERMINISTIC_BIBLIOGRAPHIC")

  /** Tier 3: the versioned weighted score against the configured thresholds. */
  case object Probabilistic extends MatchPath("PROBABILISTIC")

  /** Tier 4: an LLM adjudication inside the bounded band. */
  case object LlmAdjudicated extends MatchPath("LLM_ADJUDICATED")

  val values: Vector[MatchPath] =
    Vector(ExactId, DeterministicBibliographic, Probabilistic, LlmAdjudicated)
  def fromWire(s: String): Option[MatchPath] = values.find(_.wire == s)
  implicit val rw: ReadWriter[MatchPath] = WireEnum.readWriter("MatchPath", values)
}

/** What the adjudication step did for one pair (absent when the pair was never in the band). */
@allowUnknownKeys(false)
final case class AdjudicationTrace(
    cacheKey: String,
    inputHash: String,
    promptVersion: String,
    modelVersion: String,
    cacheHit: Boolean,
    /** `ACCEPT`, `REJECT`, `ABSTAIN`, or `INVALID` (a response that failed the schema). */
    outcome: String,
    confidence: Option[Double],
    reasonCodes: Vector[String],
    citedFields: Vector[String],
    validationErrors: Vector[String]
)
object AdjudicationTrace {
  implicit val rw: ReadWriter[AdjudicationTrace] = macroRW
}

/**
 * One decision about one candidate pair (format `er-pair-decision-v1`, internal to entity
 * resolution and its evaluation; downstream stages consume core MatchDecision and
 * CanonicalResearcher records instead).
 *
 * `score` is the probabilistic score when the policy computed one (it is computed for every pair
 * that reaches tier 3, and recorded for audit and threshold-sensitivity analysis). `confidence` is
 * the confidence of `outcome`. `features` are every feature value used.
 */
@allowUnknownKeys(false)
final case class PairDecision(
    schemaVersion: String,
    candidateId: String,
    entityKind: MatchEntityKind,
    a: CandidateRef,
    b: CandidateRef,
    outcome: MatchOutcome,
    matchPath: MatchPath,
    score: Option[Double],
    confidence: Double,
    features: Map[String, Double],
    rulesFired: Vector[String],
    reasonCodes: Vector[String],
    policyVersion: String,
    featurePolicyVersion: String,
    adjudication: Option[AdjudicationTrace],
    provenance: Provenance
)
object PairDecision {
  val SchemaVersion = "er-pair-decision-v1"
  implicit val rw: ReadWriter[PairDecision] = macroRW
}
