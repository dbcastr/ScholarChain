package scholarchain.er.resolve

import scholarchain.core.ids.{IdOrdering, ResearcherId}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  CanonicalResearcher,
  MatchCandidate,
  MatchDecision,
  MatchEntityKind,
  MatchOutcome,
  Provenance,
  SourceSnapshot,
  SourceType
}
import scholarchain.er.adjudication.{AdjudicationRequest, Adjudicator}
import scholarchain.er.features.{F, Features}
import scholarchain.er.input.{ExportInputs, MatchContext, MentionView, WorkView}
import scholarchain.er.model.{AdjudicationTrace, MatchPath, PairDecision}
import scholarchain.er.policy.{MatchPolicy, Verdict}

/**
 * A candidate the resolver does not decide, with a stable reason code:
 *   - `MISSING_MENTION_CONTEXT` / `MISSING_WORK_CONTEXT`: a side's record is not in the run;
 *   - `MENTION_WORK_MISMATCH` / `WORK_ID_MISMATCH`: a side's record belongs to another work than
 *     the candidate says, so features over it would describe a different pair;
 *   - `SAME_WORK_ID`: a WORK candidate whose two source records already carry one work ID (for
 *     example two dblp records with one DOI). Identity is settled by the exact identifier and a
 *     work-to-work decision would be a self-pair, so there is nothing to decide.
 * One such candidate never aborts the run.
 */
final case class CandidateReject(candidateId: String, reason: String)
object CandidateReject {
  val MissingMentionContext = "MISSING_MENTION_CONTEXT"
  val MentionWorkMismatch = "MENTION_WORK_MISMATCH"
  val MissingWorkContext = "MISSING_WORK_CONTEXT"
  val WorkIdMismatch = "WORK_ID_MISMATCH"
  val SameWorkId = "SAME_WORK_ID"
}

/** Run-level settings. `decidedAt` is recorded data only; it never enters an ID or a decision. */
final case class ResolverSettings(
    policy: MatchPolicy,
    runId: String,
    decidedAt: String,
    adjudicator: Option[Adjudicator]
)

final case class ResolutionResult(
    pairDecisions: Vector[PairDecision],
    pairMatchDecisions: Vector[MatchDecision],
    assignments: Vector[MatchDecision],
    researchers: Vector[CanonicalResearcher],
    candidateRejects: Vector[CandidateReject],
    orphanMentions: Vector[String],
    adjudicationRequests: Vector[AdjudicationRequest],
    transitiveConflicts: Int,
    contestedOrcidGroups: Int,
    clustersWithInternalConflict: Int
)

/**
 * Entity resolution over one Hadoop run: features, policy, bounded adjudication, constrained
 * clustering, and the core output records. The resolver's inputs are the run's source-derived
 * records, the policy, and the settings; nothing else (in particular no evaluation label) is read.
 */
object Resolver {
  val Producer = "entity-resolution.resolve"

  private final case class Scored(
      candidate: MatchCandidate,
      features: Map[String, Double],
      outcome: MatchOutcome,
      path: MatchPath,
      score: Option[Double],
      confidence: Double,
      rules: Vector[String],
      reasons: Vector[String],
      adjudication: Option[AdjudicationTrace]
  )

  private def researcherFields(x: MentionView, prefix: String): Map[String, String] = {
    val m = x.mention
    val w = x.work.record
    Vector(
      Some("name" -> m.rawName),
      Some("normalizedName" -> x.name.normalized),
      Some("source" -> m.source.wire),
      Some("position" -> m.position.toString),
      Some("authorCount" -> w.authors.size.toString),
      Some("workTitle" -> w.title),
      w.year.map(y => "year" -> y.toString),
      w.venueName.map(v => "venue" -> v),
      Some("coauthors" -> x.coauthors.map(_.normalized).mkString("; ")),
      Some("affiliations" -> m.rawAffiliations.mkString("; ")),
      Some("institutionIds" -> m.institutionIds.mkString("; ")),
      m.orcid.map("orcid" -> _),
      m.openAlexAuthorId.map("openAlexAuthorId" -> _)
    ).flatten.map { case (k, v) => s"$prefix.$k" -> v }.toMap
  }

  private def workFields(x: WorkView, prefix: String): Map[String, String] = {
    val w = x.record
    Vector(
      Some("title" -> w.title),
      Some("source" -> w.source.wire),
      w.year.map(y => "year" -> y.toString),
      w.venueName.map(v => "venue" -> v),
      w.doi.map("doi" -> _),
      Some("authors" -> x.authorNames.map(_.normalized).mkString("; "))
    ).flatten.map { case (k, v) => s"$prefix.$k" -> v }.toMap
  }

  private def adjudicate(
      c: MatchCandidate,
      features: Map[String, Double],
      score: Double,
      fields: => Map[String, String],
      settings: ResolverSettings,
      requests: scala.collection.mutable.Builder[AdjudicationRequest, Vector[AdjudicationRequest]]
  ): Option[(MatchOutcome, Double, Vector[String], AdjudicationTrace)] =
    settings.adjudicator.map { adj =>
      val req = AdjudicationRequest(
        AdjudicationRequest.SchemaVersion,
        c.candidateId,
        c.entityKind,
        settings.policy.version,
        Vector(c.a.id, c.b.id),
        fields,
        features,
        score
      )
      requests += req
      val r = adj.adjudicate(req)
      val (outcome, conf, reasons, label) = r.response match {
        case Right(resp) =>
          resp.decision match {
            case "ACCEPT" =>
              (MatchOutcome.Accepted, resp.confidence, Vector("LLM_ACCEPT"), "ACCEPT")
            case "REJECT" =>
              (MatchOutcome.Rejected, resp.confidence, Vector("LLM_REJECT"), "REJECT")
            case _ => (MatchOutcome.Unresolved, score, Vector("LLM_ABSTAIN"), "ABSTAIN")
          }
        case Left(_) => (MatchOutcome.Unresolved, score, Vector("LLM_RESPONSE_INVALID"), "INVALID")
      }
      val trace = AdjudicationTrace(
        r.cacheKey,
        r.inputHash,
        adj.promptVersion,
        adj.modelVersion,
        r.cacheHit,
        label,
        r.response.toOption.map(_.confidence),
        r.response.toOption.map(_.reasonCodes).getOrElse(Vector.empty),
        r.response.toOption.map(_.citedFields).getOrElse(Vector.empty),
        r.response.left.toOption.getOrElse(Vector.empty)
      )
      (outcome, conf, reasons, trace)
    }

  private def evaluate(
      c: MatchCandidate,
      features: Map[String, Double],
      fields: => Map[String, String],
      settings: ResolverSettings,
      requests: scala.collection.mutable.Builder[AdjudicationRequest, Vector[AdjudicationRequest]]
  ): Scored =
    settings.policy.decide(c.entityKind, features) match {
      case Verdict.Ruled(o, p, conf, rules, reasons) =>
        Scored(c, features, o, p, None, conf, rules, reasons, None)
      case s: Verdict.Scored if s.inBand =>
        adjudicate(c, features, s.score, fields, settings, requests) match {
          case Some((o, conf, rs, trace)) =>
            // Every pair sent to the adjudicator is on the LLM path, including abstentions and
            // invalid responses (which stay UNRESOLVED), so the path's coverage is measurable.
            Scored(
              c,
              features,
              o,
              MatchPath.LlmAdjudicated,
              Some(s.score),
              conf,
              s.rulesFired :+ "LLM_ADJUDICATION",
              s.reasonCodes ++ rs,
              Some(trace)
            )
          case None =>
            Scored(
              c,
              features,
              MatchOutcome.Unresolved,
              MatchPath.Probabilistic,
              Some(s.score),
              s.confidence,
              s.rulesFired,
              s.reasonCodes :+ "LLM_NOT_CONFIGURED",
              None
            )
        }
      case s: Verdict.Scored =>
        Scored(
          c,
          features,
          s.outcome,
          MatchPath.Probabilistic,
          Some(s.score),
          s.confidence,
          s.rulesFired,
          s.reasonCodes,
          None
        )
    }

  def run(inputs: ExportInputs, settings: ResolverSettings): ResolutionResult = {
    val ctx = new MatchContext(inputs)
    val rejects = Vector.newBuilder[CandidateReject]
    val requests = Vector.newBuilder[AdjudicationRequest]
    val scored = inputs.candidates.sortBy(_.candidateId)(IdOrdering).flatMap { c =>
      c.entityKind match {
        case MatchEntityKind.Researcher =>
          (ctx.mentions.get(c.a.id), ctx.mentions.get(c.b.id)) match {
            case (Some(x), Some(y))
                if x.mention.workId == c.a.workId && y.mention.workId == c.b.workId =>
              val f = Features.researcher(x, y, ctx)
              Some(evaluate(
                c,
                f,
                researcherFields(x, "a") ++ researcherFields(y, "b"),
                settings,
                requests
              ))
            case (Some(_), Some(_)) =>
              rejects += CandidateReject(c.candidateId, CandidateReject.MentionWorkMismatch); None
            case _ =>
              rejects += CandidateReject(c.candidateId, CandidateReject.MissingMentionContext); None
          }
        case MatchEntityKind.Work if c.a.id == c.b.id =>
          // Two source records of one work ID: a WORK decision would be a self-pair (core
          // SELF_PAIR), and the shared exact identifier already settles the identity.
          rejects += CandidateReject(c.candidateId, CandidateReject.SameWorkId); None
        case MatchEntityKind.Work =>
          (
            ctx.worksByRecord.get((c.a.source, c.a.sourceRecordId)),
            ctx.worksByRecord.get((c.b.source, c.b.sourceRecordId))
          ) match {
            case (Some(x), Some(y)) if x.record.workId == c.a.id && y.record.workId == c.b.id =>
              val f = Features.work(x, y, ctx)
              Some(evaluate(c, f, workFields(x, "a") ++ workFields(y, "b"), settings, requests))
            case (Some(_), Some(_)) =>
              rejects += CandidateReject(c.candidateId, CandidateReject.WorkIdMismatch); None
            case _ =>
              rejects += CandidateReject(c.candidateId, CandidateReject.MissingWorkContext); None
          }
      }
    }

    // ORCID-group guard (er-policy-v2): every pair of mentions that share an ORCID, candidate or
    // not, is decided by the policy. A group with any pair the policy does not ACCEPT (same
    // record, dblp homonym disagreement, incompatible names) is contested: it is not seeded, its
    // ORCID anchors no researcher, and its mentions are pairwise cannot-linked.
    val guard = OrcidGroupGuard.evaluate(ctx, settings.policy)
    val inContested: Scored => Boolean = s =>
      s.candidate.entityKind == MatchEntityKind.Researcher && {
        val oa = ctx.mentions.get(s.candidate.a.id).flatMap(_.mention.orcid)
        oa.exists(guard.contested.contains) &&
        oa == ctx.mentions.get(s.candidate.b.id).flatMap(_.mention.orcid)
      }
    val guarded = scored.map { s =>
      if (!inContested(s)) s
      else if (s.outcome == MatchOutcome.Accepted)
        s.copy(
          outcome = MatchOutcome.Conflict,
          rules = s.rules :+ OrcidGroupGuard.Rule,
          reasons = s.reasons :+ OrcidGroupGuard.Reason
        )
      else s.copy(reasons = s.reasons :+ OrcidGroupGuard.Reason)
    }

    // Constrained clustering of researcher mentions.
    val mentionIds = ctx.mentions.keys.toVector
    val clustering = new Clustering(mentionIds, id => ctx.mentions.get(id).flatMap(_.mention.orcid))
    clustering.seedOrcids(guard.contested)
    val researcherPairs = guarded.filter(_.candidate.entityKind == MatchEntityKind.Researcher)
    researcherPairs
      .filter(s => s.outcome == MatchOutcome.Rejected || s.outcome == MatchOutcome.Conflict)
      .foreach(s => clustering.cannotLink(s.candidate.a.id, s.candidate.b.id))
    guard.groups.filter(g => guard.contested.contains(g._1)).foreach { case (_, members) =>
      for (i <- members.indices; j <- i + 1 until members.size)
        clustering.cannotLink(members(i), members(j))
    }
    val blocked = scala.collection.mutable.Map.empty[String, String]
    researcherPairs
      .filter(_.outcome == MatchOutcome.Accepted)
      // Stronger evidence tiers link first (exact ID, then deterministic, then LLM, then score),
      // so a probabilistic link can never pre-empt an identifier-backed one.
      .sortBy(s => (pathRank(s.path), -s.confidence, s.candidate.candidateId))
      .foreach { s =>
        clustering.link(s.candidate.a.id, s.candidate.b.id).foreach(r =>
          blocked(s.candidate.candidateId) = r
        )
      }
    val finalScored = guarded.map { s =>
      blocked.get(s.candidate.candidateId) match {
        case Some(r) => s.copy(
            outcome = MatchOutcome.Conflict,
            reasons = s.reasons :+ r,
            rules = s.rules :+ "CLUSTER_CONSTRAINT"
          )
        case None => s
      }
    }

    // Invariant: no cluster holds two mentions with a cannot-link between them.
    val internallyConflicted =
      clustering.clusters.count(c => clustering.internallyConflicted(c.head))
    if (internallyConflicted > 0)
      throw new IllegalStateException(
        s"$internallyConflicted clusters hold a cannot-linked pair; refusing to emit researchers"
      )

    // Researcher IDs per cluster. A contested ORCID never anchors a researcher ID.
    val clusters = clustering.clusters
    val ridOf: Map[String, String] = clusters.flatMap { members =>
      val orcids = members.flatMap(m => ctx.mentions(m).mention.orcid).distinct
      val rid =
        if (orcids.size == 1 && !guard.contested.contains(orcids.head))
          ResearcherId.fromOrcid(orcids.head).get
        else
          ResearcherId.forCluster(
            settings.policy.version,
            members
          ).fold(e => throw new IllegalStateException(e), identity)
      members.map(_ -> rid)
    }.toMap

    // A pair decision and its core MatchDecision carry the same provenance value; it is built once
    // and shared, so the two records do not hold two equal copies (memory at the 10K/50K scale).
    val pairProvenance = finalScored.map(s => candidateProvenance(s.candidate, settings))
    val pairDecisions = finalScored.lazyZip(pairProvenance).map(pairDecision(_, _, settings))
    val pairMatch = finalScored.lazyZip(pairProvenance).map(matchDecision(_, ridOf, _, settings))
    val linksByMention: Map[String, Vector[Scored]] = finalScored
      .filter(_.candidate.entityKind == MatchEntityKind.Researcher)
      .flatMap(s => Vector(s.candidate.a.id -> s, s.candidate.b.id -> s))
      .groupMap(_._1)(_._2)
    val assignments = clusters.flatMap { members =>
      members.map(m =>
        assignment(
          ctx.mentions(m),
          ridOf(m),
          members.size,
          linksByMention.getOrElse(m, Vector.empty),
          clustering.sameCluster,
          guard,
          settings
        )
      )
    }
    val researchers =
      clusters.map(members => researcher(members.map(ctx.mentions), ridOf(members.head), settings))
    ResolutionResult(
      pairDecisions,
      pairMatch,
      assignments,
      researchers,
      rejects.result(),
      ctx.orphanMentions,
      requests.result(),
      blocked.size,
      guard.contested.size,
      internallyConflicted
    )
  }

  private def pathRank(p: MatchPath): Int = p match {
    case MatchPath.ExactId => 0
    case MatchPath.DeterministicBibliographic => 1
    case MatchPath.LlmAdjudicated => 2
    case MatchPath.Probabilistic => 3
  }

  private def provenance(
      sources: Vector[SourceSnapshot],
      recordIds: Vector[String],
      settings: ResolverSettings
  ): Provenance =
    Provenance.canonical(
      sources,
      recordIds,
      settings.runId,
      Producer,
      settings.policy.version,
      None
    )

  private def candidateProvenance(c: MatchCandidate, settings: ResolverSettings): Provenance =
    provenance(
      c.provenance.sources,
      Vector(c.candidateId, c.a.id, c.b.id, c.a.sourceRecordId, c.b.sourceRecordId),
      settings
    )

  private def pairDecision(
      s: Scored,
      prov: Provenance,
      settings: ResolverSettings
  ): PairDecision = {
    val c = s.candidate
    PairDecision(
      PairDecision.SchemaVersion,
      c.candidateId,
      c.entityKind,
      c.a,
      c.b,
      s.outcome,
      s.path,
      s.score,
      clamp(s.confidence),
      s.features,
      s.rules,
      s.reasons,
      settings.policy.version,
      F.PolicyVersion,
      s.adjudication,
      prov
    )
  }

  private def clamp(d: Double): Double = math.max(0.0, math.min(1.0, d))

  private def encodeChecked(d: MatchDecision): MatchDecision =
    CoreJson.encode(d).fold(
      e => throw new IllegalStateException(s"invalid MatchDecision: $e"),
      _ => d
    )

  private def matchDecision(
      s: Scored,
      ridOf: Map[String, String],
      prov: Provenance,
      settings: ResolverSettings
  ): MatchDecision = {
    val c = s.candidate
    val target = c.entityKind match {
      case MatchEntityKind.Researcher => ridOf(c.b.id)
      case MatchEntityKind.Work => c.b.id
    }
    val llm = s.path == MatchPath.LlmAdjudicated
    encodeChecked(
      MatchDecision(
        MatchDecision.SchemaVersion,
        c.entityKind,
        c.a.id,
        target,
        s.features,
        s.rules,
        s.outcome,
        clamp(s.confidence),
        s.reasons,
        settings.policy.version,
        if (llm) s.adjudication.map(_.modelVersion) else None,
        if (llm) s.adjudication.map(_.promptVersion) else None,
        settings.decidedAt,
        settings.runId,
        prov
      )
    )
  }

  /** Rule recorded on an assignment whose confidence an open (UNRESOLVED) candidate link capped. */
  val UnresolvedLinkCapRule = "UNRESOLVED_LINK_CONFIDENCE_CAP"
  val UnresolvedLinkCapReason = "CONFIDENCE_CAPPED_BY_UNRESOLVED_LINK"

  /**
   * One mention's cluster assignment.
   *
   * Confidence (er-policy-v2 assignment rule):
   *   - contested ORCID: the strongest finding that contested the group (outcome CONFLICT);
   *   - otherwise the minimum confidence of the mention's accepted links (1.0 without any), and,
   *     when the mention has UNRESOLVED candidate links, never more than the agreement of the
   *     clustering with each of them nor than the largest value strictly below the configured
   *     accept threshold. The agreement with an open link of match score p is p when its two
   *     mentions ended in one cluster and 1 - p when they did not. The outcome stays ACCEPTED (the
   *     mention is still assigned to its best cluster, so the graph keeps it), but an open identity
   *     question can never be served at or above `entityResolution.acceptThreshold`, which is the
   *     same configuration value the runtime's identity check compares with
   *     (`UNRESOLVED_LINK_CONFIDENCE_CAP`, `CONFIDENCE_CAPPED_BY_UNRESOLVED_LINK`).
   */
  private def assignment(
      v: MentionView,
      rid: String,
      clusterSize: Int,
      links: Vector[Scored],
      sameCluster: (String, String) => Boolean,
      guard: OrcidGroupGuard.Result,
      settings: ResolverSettings
  ): MatchDecision = {
    val m = v.mention
    val accepted = links.filter(_.outcome == MatchOutcome.Accepted)
    val open = links.filter(_.outcome == MatchOutcome.Unresolved)
    val unresolved = open.size
    val conflicts = links.count(_.outcome == MatchOutcome.Conflict)
    val contested = m.orcid.exists(guard.contested.contains)
    // The group pairs that made this mention's ORCID contested and involve this mention.
    val findings = if (!contested) Vector.empty else guard.findingsOf(m.mentionId)
    val agreements = open.map { s =>
      val p = clamp(s.score.getOrElse(s.confidence))
      if (sameCluster(s.candidate.a.id, s.candidate.b.id)) p else 1.0 - p
    }
    val base =
      if (contested) findings.map(_.confidence).maxOption.getOrElse(1.0)
      else if (accepted.isEmpty) 1.0
      else accepted.map(_.confidence).min
    val capped = !contested && open.nonEmpty
    val confidence =
      if (!capped) base
      else (base +: agreements :+ Math.nextDown(settings.policy.thresholds.accept)).min
    val reasons = Vector(
      if (clusterSize == 1) Some("SINGLETON_CLUSTER") else Some("LINKED_CLUSTER"),
      if (m.orcid.isDefined && !contested) Some("ORCID_SEED") else None,
      if (contested) Some(OrcidGroupGuard.Reason) else None,
      if (contested) Some("ORCID_NOT_SEEDED") else None,
      if (unresolved > 0) Some("HAS_UNRESOLVED_CANDIDATE") else None,
      if (capped) Some(UnresolvedLinkCapReason) else None,
      if (conflicts > 0) Some("HAS_CONFLICT_CANDIDATE") else None
    ).flatten ++ findings.flatMap(_.rules).distinct.map("ORCID_GROUP_PAIR:" + _)
    encodeChecked(
      MatchDecision(
        MatchDecision.SchemaVersion,
        MatchEntityKind.Researcher,
        m.mentionId,
        rid,
        Map(
          "cluster.size" -> clusterSize.toDouble,
          "cluster.acceptedLinks" -> accepted.size.toDouble,
          "cluster.unresolvedLinks" -> unresolved.toDouble,
          "cluster.conflictLinks" -> conflicts.toDouble
        ) ++ m.orcid.flatMap(guard.groups.get).map(g => "orcid.groupSize" -> g.size.toDouble) ++
          (if (contested) Map("orcid.groupNonAcceptedPairs" -> findings.size.toDouble)
           else Map.empty) ++
          agreements.minOption.map(a => "cluster.unresolvedLinkAgreementMin" -> a),
        Vector("CLUSTER_ASSIGNMENT") ++
          (if (contested) Vector(OrcidGroupGuard.Rule) else Vector.empty) ++
          (if (capped) Vector(UnresolvedLinkCapRule) else Vector.empty),
        if (contested) MatchOutcome.Conflict else MatchOutcome.Accepted,
        clamp(confidence),
        reasons,
        settings.policy.version,
        None,
        None,
        settings.decidedAt,
        settings.runId,
        provenance(
          m.provenance.sources,
          Vector(m.mentionId, m.sourceRecordId) ++ accepted.map(_.candidate.candidateId) ++
            open.map(_.candidate.candidateId) ++
            findings.map(f => if (f.a == m.mentionId) f.b else f.a),
          settings
        )
      )
    )
  }

  private def researcher(
      members: Vector[MentionView],
      rid: String,
      settings: ResolverSettings
  ): CanonicalResearcher = {
    val anchor = ResearcherId.anchorOf(members.map(_.mention.mentionId)).toOption
      .flatMap(a => members.find(_.mention.mentionId == a))
      .getOrElse(members.head)
    val display = anchor.mention.rawName.replaceAll("""\s+[0-9]{4}$""", "")
    val r = CanonicalResearcher(
      CanonicalResearcher.SchemaVersion,
      rid,
      if (display.trim.nonEmpty) display else anchor.mention.rawName,
      ResearcherId.orcidOf(rid),
      IdOrdering.canonicalSet(members.flatMap(_.mention.openAlexAuthorId)),
      IdOrdering.canonicalSet(members.map(_.mention.rawName)),
      IdOrdering.canonicalSet(members.flatMap(_.mention.institutionIds)),
      members.size.toLong,
      settings.policy.version,
      provenance(
        members.flatMap(_.mention.provenance.sources),
        members.map(_.mention.mentionId),
        settings
      )
    )
    CoreJson.encode(r).fold(
      e => throw new IllegalStateException(s"invalid CanonicalResearcher: $e"),
      _ => r
    )
  }

  /** Sources present in a set of pair decisions (for the run manifest). */
  def sourcesOf(ds: Vector[PairDecision]): Vector[SourceType] =
    ds.flatMap(_.provenance.sources.map(_.source)).distinct
}
