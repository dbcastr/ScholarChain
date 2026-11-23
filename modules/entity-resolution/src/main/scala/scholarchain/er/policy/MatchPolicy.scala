package scholarchain.er.policy

import scholarchain.core.config.EntityResolutionConfig
import scholarchain.core.model.{MatchEntityKind, MatchOutcome}
import scholarchain.er.features.F
import scholarchain.er.ids.ExactIds.Scheme
import scholarchain.er.model.MatchPath
import scholarchain.er.text.NameVariants

/**
 * Thresholds from core configuration (`entityResolution.*`). Probabilistic outcomes:
 *   - `score >= accept` -> ACCEPTED
 *   - `score < reject` -> REJECTED
 *   - otherwise UNRESOLVED; inside `[bandMin, bandMax]` the pair is eligible for LLM adjudication.
 * Core guarantees `reject <= bandMin <= bandMax <= accept` and `reject < accept`.
 */
final case class Thresholds(accept: Double, reject: Double, bandMin: Double, bandMax: Double) {
  def inBand(score: Double): Boolean = score >= bandMin && score <= bandMax
}
object Thresholds {
  def of(c: EntityResolutionConfig): Thresholds =
    Thresholds(c.acceptThreshold, c.rejectThreshold, c.llmBandMin, c.llmBandMax)
}

/** The policy's verdict on one pair, before adjudication and clustering. */
sealed abstract class Verdict extends Product with Serializable {
  def rulesFired: Vector[String]
  def reasonCodes: Vector[String]
}
object Verdict {

  /** A tier 1 or tier 2 rule decided the pair. */
  final case class Ruled(
      outcome: MatchOutcome,
      path: MatchPath,
      confidence: Double,
      rulesFired: Vector[String],
      reasonCodes: Vector[String]
  ) extends Verdict

  /** Tier 3: the weighted score against the thresholds. */
  final case class Scored(
      score: Double,
      outcome: MatchOutcome,
      inBand: Boolean,
      rulesFired: Vector[String],
      reasonCodes: Vector[String]
  ) extends Verdict {
    def confidence: Double = outcome match {
      case MatchOutcome.Rejected => 1.0 - score
      case _ => score
    }
  }
}

/**
 * A weighted term of the score. `contribution` maps the feature value to a logit contribution;
 * terms whose feature is absent contribute nothing (missing evidence is not evidence).
 * `onlyAcrossWorks` terms are skipped for two mentions of one work, whose titles, venues, years,
 * and coauthor lists are the same record described twice rather than independent evidence.
 */
final case class Term(feature: String, onlyAcrossWorks: Boolean, contribution: Double => Double)

/**
 * A versioned scoring policy: rules, weights, and rule confidences. Weights are part of the policy
 * definition: changing any of them requires a new policy version label (and a new gold-set
 * evaluation). Thresholds are not part of the code; they come from configuration.
 */
trait MatchPolicy {
  def version: String
  def thresholds: Thresholds
  def researcher(features: Map[String, Double]): Verdict
  def work(features: Map[String, Double]): Verdict
  def decide(kind: MatchEntityKind, features: Map[String, Double]): Verdict = kind match {
    case MatchEntityKind.Researcher => researcher(features)
    case MatchEntityKind.Work => work(features)
  }

  /** Re-scores a recorded score with other thresholds (threshold-sensitivity analysis only). */
  def outcomeAt(score: Double, t: Thresholds): MatchOutcome =
    if (score >= t.accept) MatchOutcome.Accepted
    else if (score < t.reject) MatchOutcome.Rejected
    else MatchOutcome.Unresolved
}

object MatchPolicy {

  /** Policy versions implemented in code. The configured `policyVersion` must name one. */
  val Known: Set[String] = Set(PolicyV2.Version)

  def fromConfig(c: EntityResolutionConfig): Either[String, MatchPolicy] =
    c.policyVersion match {
      case PolicyV2.Version => Right(new PolicyV2(Thresholds.of(c)))
      case other =>
        Left(
          s"entityResolution.policyVersion '$other' is not implemented (known: ${Known.toVector.sorted.mkString(", ")})"
        )
    }

  def sigmoid(x: Double): Double = 1.0 / (1.0 + math.exp(-x))
}

/**
 * Policy `er-policy-v2`. Weights and rule confidences are expert priors set before any gold-set
 * evaluation; they are recorded here, versioned, and must be justified or replaced (as a new
 * version) after the human-labeled gold set exists.
 *
 * Changes from `er-policy-v1` (Phase 05 repair; weights, terms, and thresholds unchanged):
 *   - rule `SAME_RECORD_ORCID_EQUAL` (new): two positions of one record that carry one ORCID are
 *     CONFLICT (an identifier contradicts the record), no longer a plain REJECTED;
 *   - rule `ORCID_EQUAL_NAME_INCOMPATIBLE` (new): an equal ORCID on names that rule
 *     `er-name-compat-v1` cannot explain is CONFLICT, not ACCEPTED;
 *   - clustering: an ORCID group that contains any pair this policy does not ACCEPT is contested.
 *     It is not seeded, its ORCID anchors no researcher, and none of its mentions merge with each
 *     other (see `scholarchain.er.resolve.Clustering` and `Resolver`).
 * Researcher IDs of non-ORCID clusters embed the policy version, so they change with v2.
 *
 * Researcher rules, in order (the first that fires decides):
 *   1. `SAME_RECORD_ORCID_EQUAL`: two positions of one source record share an ORCID -> CONFLICT.
 *   2. `SAME_RECORD`: two positions of one source record are different authors -> REJECTED.
 *   3. `ORCID_DISAGREE`: both mentions carry ORCIDs and they differ -> CONFLICT.
 *   4. `ORCID_EQUAL_DBLP_HOMONYM_DISAGREE`: equal ORCIDs but dblp's homonym numbers differ ->
 *      CONFLICT (two authoritative identity systems disagree).
 *   5. `ORCID_EQUAL_NAME_INCOMPATIBLE`: equal ORCIDs, both names present, and no name-variant rule
 *      explains the pair (`name.variantCompatible` = 0) -> CONFLICT.
 *   6. `ORCID_EQUAL` -> ACCEPTED.
 *   7. `DBLP_HOMONYM_DISTINCT`: dblp disambiguated the names as different persons -> REJECTED.
 *   8. `COUNTERPART_ELSEWHERE`: same work in two sources, and the name's unique compatible
 *      counterpart on the other record is a different author position -> REJECTED.
 *   9. `SAME_WORK_UNIQUE_NAME`: same work in two sources, compatible names, exactly one compatible
 *      name on the other record, no OpenAlex author or ORCID-profile disagreement -> ACCEPTED.
 *   10. Otherwise the weighted score (tier 3).
 * With equal ORCIDs a rule always decides (1, 4, 5, or 6), so the ORCID-group check in clustering
 * evaluates exactly these rules.
 *
 * Work rules: authoritative identifiers that both agree and disagree -> CONFLICT; disagreement
 * alone -> REJECTED, or CONFLICT when title, year, and author sequence are identical; agreement ->
 * ACCEPTED; identical normalized title, year, and author sequence -> ACCEPTED (tier 2); otherwise
 * the weighted score.
 */
final class PolicyV2(val thresholds: Thresholds) extends MatchPolicy {
  val version: String = PolicyV2.Version

  private def is1(f: Map[String, Double], k: String): Boolean = f.get(k).contains(1.0)
  private def is0(f: Map[String, Double], k: String): Boolean = f.get(k).contains(0.0)

  private def ruled(
      o: MatchOutcome,
      p: MatchPath,
      conf: Double,
      rule: String,
      reasons: String*
  ): Verdict = Verdict.Ruled(o, p, conf, Vector(rule), (rule +: reasons).toVector)

  private def score(
      f: Map[String, Double],
      bias: Double,
      terms: Vector[Term]
  ): (Double, Vector[String]) = {
    val acrossWorks = !is1(f, F.SameWork)
    val used = terms.filter(t => f.contains(t.feature) && (acrossWorks || !t.onlyAcrossWorks))
    val logit = bias + used.map(t => t.contribution(f(t.feature))).sum
    (MatchPolicy.sigmoid(logit), used.map(_.feature).distinct)
  }

  private def scored(f: Map[String, Double], bias: Double, terms: Vector[Term]): Verdict = {
    val (s, used) = score(f, bias, terms)
    val outcome = outcomeAt(s, thresholds)
    val reason = outcome match {
      case MatchOutcome.Accepted => "SCORE_AT_OR_ABOVE_ACCEPT_THRESHOLD"
      case MatchOutcome.Rejected => "SCORE_BELOW_REJECT_THRESHOLD"
      case _ =>
        if (thresholds.inBand(s)) "SCORE_IN_ADJUDICATION_BAND" else "SCORE_BETWEEN_THRESHOLDS"
    }
    Verdict.Scored(
      s,
      outcome,
      outcome == MatchOutcome.Unresolved && thresholds.inBand(s),
      Vector("WEIGHTED_SCORE") ++ used.map(PolicyV2.termRule),
      Vector(reason)
    )
  }

  def researcher(f: Map[String, Double]): Verdict =
    if (is1(f, F.SameSourceRecord) && is1(f, F.OrcidEqual))
      ruled(MatchOutcome.Conflict, MatchPath.ExactId, 0.95, "SAME_RECORD_ORCID_EQUAL")
    else if (is1(f, F.SameSourceRecord))
      ruled(MatchOutcome.Rejected, MatchPath.DeterministicBibliographic, 0.99, "SAME_RECORD")
    else if (is1(f, F.OrcidConflict))
      ruled(MatchOutcome.Conflict, MatchPath.ExactId, 0.99, "ORCID_DISAGREE")
    else if (is1(f, F.OrcidEqual) && is1(f, F.DblpHomonymConflict))
      ruled(
        MatchOutcome.Conflict,
        MatchPath.ExactId,
        0.95,
        "ORCID_EQUAL_DBLP_HOMONYM_DISAGREE"
      )
    else if (is1(f, F.OrcidEqual) && is0(f, F.NameVariantCompatible))
      ruled(
        MatchOutcome.Conflict,
        MatchPath.ExactId,
        0.9,
        "ORCID_EQUAL_NAME_INCOMPATIBLE",
        "NAME_RULE:" + NameVariants.Version
      )
    else if (is1(f, F.OrcidEqual))
      ruled(MatchOutcome.Accepted, MatchPath.ExactId, 0.99, "ORCID_EQUAL")
    else if (is1(f, F.DblpHomonymConflict))
      ruled(MatchOutcome.Rejected, MatchPath.ExactId, 0.97, "DBLP_HOMONYM_DISTINCT")
    else if (is1(f, F.SameWork) && is1(f, F.CounterpartElsewhere))
      ruled(
        MatchOutcome.Rejected,
        MatchPath.DeterministicBibliographic,
        0.95,
        "COUNTERPART_ELSEWHERE"
      )
    else if (
      is1(f, F.SameWork) && namesCompatible(f) &&
      f.get(F.CounterpartsOnOtherRecord).contains(1.0) &&
      !is1(f, F.OpenAlexAuthorConflict) && !is1(f, F.OrcidProfileDistinctClaims)
    )
      Verdict.Ruled(
        MatchOutcome.Accepted,
        MatchPath.DeterministicBibliographic,
        0.97,
        Vector("SAME_WORK_UNIQUE_NAME"),
        Vector("SAME_WORK_UNIQUE_NAME") ++
          (if (is0(f, F.PositionEqual)) Vector("AUTHOR_POSITION_DIFFERS") else Vector.empty)
      )
    else scored(f, PolicyV2.ResearcherBias, PolicyV2.ResearcherTerms)

  private def namesCompatible(f: Map[String, Double]): Boolean =
    is1(f, F.OrderSwapped) ||
      (is1(f, F.FamilyEqual) && !is0(f, F.GivenCompatible) && !is1(f, F.FullGivenConflict))

  def work(f: Map[String, Double]): Verdict = {
    val equal = Scheme.authoritative.filter(s => is1(f, F.idEqual(s))).map(_.key)
    val disagree = Scheme.authoritative.filter(s => is1(f, F.idConflict(s))).map(_.key)
    val bibliographic =
      is1(f, F.TitleExact) && is1(f, F.YearEqual) && is1(f, F.AuthorSequenceEqual)
    if (equal.nonEmpty && disagree.nonEmpty)
      Verdict.Ruled(
        MatchOutcome.Conflict,
        MatchPath.ExactId,
        0.99,
        Vector("EXACT_IDS_DISAGREE"),
        Vector("EXACT_IDS_DISAGREE") ++ equal.map("EQUAL:" + _) ++ disagree.map("DISAGREE:" + _)
      )
    else if (disagree.nonEmpty && bibliographic)
      Verdict.Ruled(
        MatchOutcome.Conflict,
        MatchPath.ExactId,
        0.9,
        Vector("EXACT_ID_DISAGREES_WITH_BIBLIOGRAPHIC"),
        Vector("EXACT_ID_DISAGREES_WITH_BIBLIOGRAPHIC") ++ disagree.map("DISAGREE:" + _)
      )
    else if (disagree.nonEmpty)
      Verdict.Ruled(
        MatchOutcome.Rejected,
        MatchPath.ExactId,
        0.97,
        Vector("EXACT_ID_DISAGREE"),
        Vector("EXACT_ID_DISAGREE") ++ disagree.map("DISAGREE:" + _)
      )
    else if (equal.nonEmpty)
      Verdict.Ruled(
        MatchOutcome.Accepted,
        MatchPath.ExactId,
        0.99,
        Vector("EXACT_ID_EQUAL"),
        Vector("EXACT_ID_EQUAL") ++ equal.map("EQUAL:" + _)
      )
    else if (bibliographic)
      ruled(
        MatchOutcome.Accepted,
        MatchPath.DeterministicBibliographic,
        0.95,
        "TITLE_YEAR_AUTHORS_IDENTICAL"
      )
    else scored(f, PolicyV2.WorkBias, PolicyV2.WorkTerms)
  }
}

object PolicyV2 {
  val Version = "er-policy-v2"

  private def flag(ifOne: Double, ifZero: Double): Double => Double =
    v => if (v == 1.0) ifOne else if (v == 0.0) ifZero else 0.0
  private def linear(w: Double, center: Double = 0.0): Double => Double = v => w * (v - center)
  private def capped(w: Double, cap: Double): Double => Double = v => w * math.min(v, cap)

  val ResearcherBias: Double = -3.0

  /** Researcher score terms of er-policy-v2 (logit contributions; unchanged from v1). */
  val ResearcherTerms: Vector[Term] = Vector(
    Term(F.NameExact, onlyAcrossWorks = false, flag(1.5, 0.0)),
    Term(F.NameJaroWinkler, onlyAcrossWorks = false, linear(4.0, 0.85)),
    Term(F.FamilyEqual, onlyAcrossWorks = false, flag(1.0, -2.5)),
    Term(F.OrderSwapped, onlyAcrossWorks = false, flag(2.0, 0.0)),
    Term(F.GivenCompatible, onlyAcrossWorks = false, flag(0.8, -2.5)),
    Term(F.FullGivenConflict, onlyAcrossWorks = false, flag(-2.0, 0.0)),
    Term(F.InitialsEqual, onlyAcrossWorks = false, flag(0.3, 0.0)),
    Term(F.SameWork, onlyAcrossWorks = false, flag(2.5, 0.0)),
    Term(F.PositionEqual, onlyAcrossWorks = false, flag(1.0, -0.5)),
    Term(F.CounterpartsOnOtherRecord, onlyAcrossWorks = false, v => -1.0 * math.max(0.0, v - 1.0)),
    Term(F.CoauthorOverlap, onlyAcrossWorks = true, capped(1.4, 3.0)),
    Term(F.CoauthorJaccard, onlyAcrossWorks = true, linear(1.0)),
    Term(F.InstitutionOverlap, onlyAcrossWorks = false, v => if (v > 0) 1.2 else 0.0),
    Term(F.InstitutionDisjoint, onlyAcrossWorks = false, flag(-0.4, 0.0)),
    Term(F.OpenAlexAuthorEqual, onlyAcrossWorks = false, flag(2.5, 0.0)),
    Term(F.OpenAlexAuthorConflict, onlyAcrossWorks = false, flag(-1.5, 0.0)),
    Term(F.OrcidProfileSharedClaim, onlyAcrossWorks = false, flag(3.0, 0.0)),
    Term(F.OrcidProfileDistinctClaims, onlyAcrossWorks = false, flag(-3.0, 0.0)),
    Term(F.TitleTokenJaccard, onlyAcrossWorks = true, linear(0.8)),
    Term(F.YearGap, onlyAcrossWorks = true, capped(-0.08, 25.0)),
    Term(F.VenueEqual, onlyAcrossWorks = true, flag(0.5, 0.0)),
    Term(F.CitationLinked, onlyAcrossWorks = true, flag(0.6, 0.0)),
    Term(F.CitationNeighbourJaccard, onlyAcrossWorks = true, linear(1.0)),
    Term(F.SourceReliabilityMin, onlyAcrossWorks = false, linear(2.0, 0.85))
  )

  /**
   * The rule code `TERM:<feature>` recorded for a score term. The codes of known terms are built
   * once and shared by every decision (the same strings as before, without one copy per pair).
   */
  private lazy val termRules: Map[String, String] = (ResearcherTerms ++ WorkTerms).map(t =>
    t.feature -> ("TERM:" + t.feature)
  ).toMap
  def termRule(feature: String): String = termRules.getOrElse(feature, "TERM:" + feature)

  val WorkBias: Double = -4.0

  /** Work score terms of er-policy-v2 (logit contributions; unchanged from v1). */
  val WorkTerms: Vector[Term] = Vector(
    Term(F.TitleExact, onlyAcrossWorks = false, flag(2.0, 0.0)),
    Term(F.TitleJaroWinkler, onlyAcrossWorks = false, linear(6.0, 0.9)),
    Term(F.TitleTokenJaccard, onlyAcrossWorks = false, linear(2.0)),
    Term(F.YearEqual, onlyAcrossWorks = false, flag(1.0, 0.0)),
    Term(F.YearGap, onlyAcrossWorks = false, capped(-0.5, 10.0)),
    Term(F.VenueTokenJaccard, onlyAcrossWorks = false, linear(0.8)),
    Term(F.AuthorSurnameJaccard, onlyAcrossWorks = false, linear(2.0)),
    Term(F.AuthorSequenceEqual, onlyAcrossWorks = false, flag(1.0, 0.0)),
    Term(F.AuthorCountGap, onlyAcrossWorks = false, capped(-0.3, 10.0)),
    Term(F.CitationNeighbourJaccard, onlyAcrossWorks = false, linear(1.5)),
    Term(F.idConflict(Scheme.DblpKey), onlyAcrossWorks = false, flag(-1.0, 0.0)),
    Term(F.SourceReliabilityMin, onlyAcrossWorks = false, linear(2.0, 0.85))
  )
}
