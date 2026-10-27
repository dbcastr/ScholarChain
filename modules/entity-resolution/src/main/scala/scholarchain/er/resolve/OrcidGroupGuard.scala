package scholarchain.er.resolve

import scholarchain.core.ids.IdOrdering
import scholarchain.core.model.MatchOutcome
import scholarchain.er.features.Features
import scholarchain.er.input.MatchContext
import scholarchain.er.policy.{MatchPolicy, Verdict}

/**
 * ORCID-group guard of policy `er-policy-v2` (Phase 05 review findings 1 and 2).
 *
 * An ORCID is the authoritative researcher identifier, but a record can carry a wrong one (an
 * algorithmically attached OpenAlex iD, a duplicated authorship, or an iD that dblp's own
 * disambiguation contradicts). Before any mention is seeded by its ORCID, every pair of mentions
 * that share the ORCID, whether or not Hadoop emitted a candidate for it, is decided by the policy.
 * With equal ORCIDs the policy always rules (`SAME_RECORD_ORCID_EQUAL`,
 * `ORCID_EQUAL_DBLP_HOMONYM_DISAGREE`, `ORCID_EQUAL_NAME_INCOMPATIBLE`, or `ORCID_EQUAL`).
 *
 * A group with at least one pair that is not ACCEPTED is contested. For a contested group:
 *   - the group is not seeded and its ORCID anchors no researcher ID;
 *   - every pair of its mentions is a cannot-link, so none of them merge with each other, also not
 *     transitively through a third mention;
 *   - accepted candidate pairs inside it become CONFLICT (`ORCID_GROUP_GUARD`);
 *   - each member's assignment is CONFLICT and names the pairs that contested the group.
 *
 * Cost: quadratic in the size of each ORCID group (groups are small in bounded runs).
 */
object OrcidGroupGuard {
  val Rule = "ORCID_GROUP_GUARD"
  val Reason = "ORCID_GROUP_CONTESTED"

  /** A pair inside an ORCID group that the policy did not accept. */
  final case class Finding(
      orcid: String,
      a: String,
      b: String,
      rules: Vector[String],
      confidence: Double
  )

  final case class Result(
      /** ORCID -> member mention IDs (IdOrdering), only groups of two or more mentions. */
      groups: Map[String, Vector[String]],
      findings: Vector[Finding]
  ) {
    val contested: Set[String] = findings.map(_.orcid).toSet
    private val byMention: Map[String, Vector[Finding]] =
      findings.flatMap(f => Vector(f.a -> f, f.b -> f)).groupMap(_._1)(_._2)
    def findingsOf(mentionId: String): Vector[Finding] =
      byMention.getOrElse(mentionId, Vector.empty)
  }

  def evaluate(ctx: MatchContext, policy: MatchPolicy): Result = {
    val groups = ctx.mentions.values.toVector
      .flatMap(v => v.mention.orcid.map(_ -> v))
      .groupMap(_._1)(_._2)
      .filter(_._2.size > 1)
      .map { case (o, vs) => o -> vs.sortBy(_.mention.mentionId)(IdOrdering) }
    val findings = groups.toVector.sortBy(_._1).flatMap { case (orcid, vs) =>
      for {
        i <- vs.indices.toVector
        j <- (i + 1 until vs.size).toVector
        f <- policy.researcher(Features.researcher(vs(i), vs(j), ctx)) match {
          case Verdict.Ruled(MatchOutcome.Accepted, _, _, _, _) => None
          case Verdict.Ruled(_, _, conf, rules, _) =>
            Some(Finding(orcid, vs(i).mention.mentionId, vs(j).mention.mentionId, rules, conf))
          // Not reachable with equal ORCIDs under er-policy-v2; treated as contested if it is.
          case s: Verdict.Scored =>
            Some(Finding(
              orcid,
              vs(i).mention.mentionId,
              vs(j).mention.mentionId,
              s.rulesFired,
              s.confidence
            ))
        }
      } yield f
    }
    Result(groups.map { case (o, vs) => o -> vs.map(_.mention.mentionId) }, findings)
  }
}
