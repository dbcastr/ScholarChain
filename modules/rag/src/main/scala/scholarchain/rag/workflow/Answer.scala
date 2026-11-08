package scholarchain.rag.workflow

import scholarchain.core.ids.ContentHash
import scholarchain.core.model.{
  AnswerClaim, AnswerProvenance, AnswerResponse, EvidenceBundle, IdentityOutcomeStatus,
  QueryOperation, VerificationStatus
}
import upickle.default.writeJs

/**
 * The answer policy (`answer-policy-v2`): how verified claims become the final answer.
 *   - VERIFIED claims are kept as written, without a label.
 *   - PARTIALLY_SUPPORTED claims are kept and labelled with what is missing; a lower-bound or
 *     inexact measure (the verifier's `metric-completeness-v1` rule) is labelled with the omission
 *     and its left-out works, so it is never shown as an exact value.
 *   - CONFLICTING and UNSUPPORTED claims are kept only as explicitly labelled statements (with only
 *     their valid evidence IDs) and are never used in the summary.
 *   - The summary is always built deterministically: the texts of the VERIFIED claims, then, marked
 *     as partially supported, the texts of the PARTIALLY_SUPPORTED claims (each passed every text
 *     check of the verifier). The model's own `summary` and `missingEvidence` texts are never
 *     shown: they are unverified model output, so text injected there cannot reach the answer.
 *   - The deterministic missing-evidence notes of the workflow (stage issues, completeness gaps
 *     first), planner notes and the metric glossary (`metric-glossary-v2`, when the plan ranks or
 *     compares measures, or when a claim states a lower-bound or inexact measure) are appended in
 *     that order, so the summary bound cuts the glossary before any gap.
 *   - An answer with no VERIFIED or PARTIALLY_SUPPORTED claim, or where the model abstained,
 *     abstains.
 * The answer hash (`answer-hash-v1`) is the SHA-256 of the compact JSON of `[queryId, abstained,
 * summary, claims, evidenceBundleId, evidenceIds]`.
 */
object AnswerPolicy {
  val Version = "answer-policy-v2"
  val MaxSummaryChars = 4000

  def answerHash(
      queryId: String,
      abstained: Boolean,
      summary: String,
      claims: Vector[AnswerClaim],
      bundleId: String,
      evidenceIds: Vector[String]
  ): String =
    ContentHash.ofText(
      ujson.write(
        ujson.Arr(
          queryId,
          abstained,
          summary,
          ujson.Arr.from(claims.map(c => writeJs(c))),
          bundleId,
          ujson.Arr.from(evidenceIds.map(ujson.Str(_)))
        )
      )
    )

  private def label(v: ClaimVerdict): Option[String] = {
    val why = v.reasons.take(4).mkString("; ").take(600)
    v.status match {
      case VerificationStatus.Verified => None
      case VerificationStatus.PartiallySupported => Some(s"Partially supported: $why")
      case VerificationStatus.Conflicting =>
        Some(s"CONFLICTS with the cited evidence: $why. Do not rely on this statement.")
      case VerificationStatus.Unsupported =>
        Some(
          s"UNSUPPORTED by the evidence bundle: $why. Shown only as a labelled, unverified statement."
        )
    }
  }

  def claim(v: ClaimVerdict): AnswerClaim =
    AnswerClaim(v.claimId, v.text, v.evidenceIds, v.status, label(v))

  def glossaryRelevant(ops: Set[QueryOperation]): Boolean =
    Set[QueryOperation](
      QueryOperation.ResearcherRanking,
      QueryOperation.BridgeRanking,
      QueryOperation.MaximumTeamSize,
      QueryOperation.CommunityComparison,
      QueryOperation.TemporalComparison
    ).exists(ops.contains)

  def compose(
      queryId: String,
      pq: PlannedQuery,
      bundle: EvidenceBundle,
      verdicts: Vector[ClaimVerdict],
      output: SynthesisOutput,
      extraNotes: Vector[String],
      promptVersions: Vector[String],
      modelIds: Vector[String]
  ): AnswerResponse = {
    val claims = verdicts.map(claim)
    val verified = verdicts.filter(_.status == VerificationStatus.Verified)
    val partial = verdicts.filter(_.status == VerificationStatus.PartiallySupported)
    val labelled = verdicts.size - verified.size - partial.size
    val abstained = output.abstain || (verified.isEmpty && partial.isEmpty)
    val head =
      if (abstained)
        Prompts.Abstention.text + " " +
          (if (output.abstain) "The synthesis stage found the evidence insufficient."
           else "No statement of the synthesis could be verified against the evidence bundle.")
      else
        Vector(
          if (verified.isEmpty) None
          else Some("Verified: " + verified.map(_.text.trim).mkString(" ")),
          if (partial.isEmpty) None
          else
            Some("Partially supported (see the labels): " + partial.map(_.text.trim).mkString(" "))
        ).flatten.mkString(" ")
    val notes = Vector.newBuilder[String]
    if (labelled > 0)
      notes +=
        s"$labelled statement(s) could not be verified against the evidence and are labelled."
    // The deterministic gap notes come before the planner notes and the glossary, so the summary
    // bound never cuts a gap (an omission or a lower bound) in favour of the glossary.
    extraNotes.distinct.take(8).foreach(m => notes += s"Missing evidence: $m")
    notes ++= pq.notes.map(n => s"Note: $n.")
    if (
      glossaryRelevant(pq.plan.operations.toSet) ||
      verdicts.exists(v => v.checks.exists(_.incomplete))
    ) notes += Prompts.MetricGlossary.text
    val summary = (head +: notes.result()).mkString(" ").take(MaxSummaryChars)
    finish(
      queryId,
      abstained,
      summary,
      claims,
      bundle,
      pq.plan.plannerVersion,
      promptVersions,
      modelIds
    )
  }

  /**
   * A deterministic abstention: no model output is used (or none was produced). `modelIds` are the
   * models that were called for this query; it is empty when no model was called (allowed by `core`
   * AnswerProvenance only for an abstention without claims, which this always is).
   */
  def abstain(
      queryId: String,
      bundle: EvidenceBundle,
      plannerVersion: String,
      reasons: Vector[String],
      promptVersions: Vector[String],
      modelIds: Vector[String]
  ): AnswerResponse = {
    val summary = (Prompts.Abstention.text +: reasons.distinct.take(12).map(r => s"- $r")).mkString(
      " "
    ).take(
      MaxSummaryChars
    )
    finish(
      queryId,
      abstained = true,
      summary,
      Vector.empty,
      bundle,
      plannerVersion,
      (promptVersions :+ Prompts.Abstention.id).distinct,
      modelIds
    )
  }

  private def finish(
      queryId: String,
      abstained: Boolean,
      summary: String,
      claims: Vector[AnswerClaim],
      bundle: EvidenceBundle,
      plannerVersion: String,
      promptVersions: Vector[String],
      modelIds: Vector[String]
  ): AnswerResponse = {
    val ids = bundle.evidenceIds
    AnswerResponse(
      AnswerResponse.SchemaVersion,
      queryId,
      abstained,
      summary,
      claims,
      bundle.bundleId,
      ids,
      AnswerProvenance(
        bundle.graphRunId,
        plannerVersion,
        promptVersions.distinct,
        modelIds.distinct,
        answerHash(queryId, abstained, summary, claims, bundle.bundleId, ids)
      )
    )
  }

  /** Abstention reasons for unresolved identities, listing every candidate considered. */
  def identityReasons(report: ResolutionReport): Vector[String] =
    report.unresolved.map { r =>
      val cands = r.candidates.map { c =>
        val aff =
          if (c.affiliations.isEmpty) "no affiliation"
          else c.affiliations.map(_.label).mkString(", ")
        f"${c.researcherId} (${c.displayName.getOrElse("?")}; $aff; confidence ${c.confidence}%.2f; " +
          s"sources ${c.sourceIds.take(3).mkString(", ")})"
      }
      val marks = r.markers.map(m =>
        s"${m.researcherId.getOrElse(m.markerId)} (not resolvable: ${m.reason})"
      )
      s"'${r.query}' is ${r.status.wire}: ${r.reason}" +
        (if (cands.isEmpty) "" else s". Candidates: ${cands.mkString("; ")}") +
        (if (marks.isEmpty) "" else s". Excluded by entity resolution: ${marks.mkString("; ")}") +
        (if (r.status == IdentityOutcomeStatus.Ambiguous)
           ". Name an institution, a coauthor or a researcher ID to choose one."
         else "")
    }
}
