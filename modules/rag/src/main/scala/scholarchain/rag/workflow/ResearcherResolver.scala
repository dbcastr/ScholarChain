package scholarchain.rag.workflow

import scholarchain.core.ids.{
  CoauthorEdgeId, IdOrdering, NameKey, ResearcherId, RunId, VersionLabel
}
import scholarchain.core.model.{IdentityOutcomeStatus, Provenance, QueryPlan, TimeWindow}
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  ResearcherNameCandidate, ResearcherNameIndex, ResearcherNameMarker
}
import scholarchain.storage.neptune.GraphReader

/**
 * One canonical researcher that entity resolution linked to a name: the researcher ID, the display
 * name, the source identifiers (accepted author-mention IDs, plus the ORCID iD as `orcid:<iD>` and
 * the OpenAlex author IDs, kept as evidence), whether any of those lists was truncated by the
 * index, the affiliations (institution ID and, when known, its name), the confidence of the
 * accepted decisions (the minimum over the researcher's accepted assignments), and the ER policy
 * and run that produced them. `provenance.runId` must equal `erRunId`.
 */
final case class ResearcherCandidate(
    researcherId: String,
    displayName: String,
    sourceIds: Vector[String],
    sourceIdsTruncated: Boolean,
    affiliations: Vector[AffiliationRef],
    confidence: Double,
    erPolicyVersion: String,
    erRunId: String,
    sourceUri: String,
    provenance: Provenance
)

/**
 * One name lookup as the resolver sees it (mirrors storage's `ResearcherNameLookup`): the
 * resolvable candidates and the non-resolvable markers listed under `nameKey`, at most `limit`
 * entries in total (markers count toward the page).
 *   - `possiblyMore`: the page is full (`entryCount >= limit`), so more entries may exist;
 *   - `contested`: at least one marker, so a homonym was excluded from resolvable candidacy and the
 *     name must not be resolved from the index;
 *   - `mayResolve`: the only state in which a single candidate may be chosen.
 */
final case class DirectoryLookup(
    nameKey: String,
    limit: Int,
    candidates: Vector[ResearcherCandidate],
    markers: Vector[ResearcherNameMarker]
) {
  def entryCount: Int = candidates.size + markers.size
  def possiblyMore: Boolean = entryCount >= limit
  def contested: Boolean = markers.nonEmpty
  def mayResolve: Boolean = candidates.nonEmpty && !contested && !possiblyMore
}

/**
 * The name-to-researcher lookup of the entity-resolution outputs, as the resolver sees it. The
 * production implementation is [[NameIndexDirectory]] over storage's ResearcherNameIndex
 * (EntityLinkCache EL4/EL5); tests use the same adapter over storage's in-memory index.
 *   - `candidatesByName(nameKey, limit)`: the entries listed under the `core` NameKey
 *     (`name-key-v1`) `nameKey`: researchers all of whose assignments are ACCEPTED under the
 *     configured ER policy (candidates, researcher-ID order) and markers of excluded homonyms, at
 *     most `limit` (1..50) entries in total.
 *   - `candidateById(researcherId)`: the candidate record of one researcher ID, if any.
 */
trait ResearcherDirectory {
  def candidatesByName(nameKey: String, limit: Int): Either[StorageError, DirectoryLookup]
  def candidateById(researcherId: String): Either[StorageError, Option[ResearcherCandidate]]
}

/**
 * [[ResearcherDirectory]] over storage's [[ResearcherNameIndex]] (`researcher-name-index-v1`). The
 * index must be bound to the configured ER policy (`entityResolution.policyVersion`). Each storage
 * candidate becomes a [[ResearcherCandidate]]:
 *   - `sourceIds`: the canonical set of the accepted mention IDs, `orcid:<iD>` when the record has
 *     an ORCID iD, and the OpenAlex author IDs;
 *   - `sourceIdsTruncated`: the index kept fewer mention or OpenAlex IDs than the record has;
 *   - `affiliations`: institution IDs with their names when the graph run had them (a missing name
 *     stays missing; it is never invented).
 * Every other field is copied. Markers are passed through unchanged. A lookup for another name key
 * or limit than requested is CORRUPT. Reads are the index's (read-only, bounded, retried by
 * storage).
 */
final class NameIndexDirectory private (index: ResearcherNameIndex) extends ResearcherDirectory {
  def erRunId: String = index.erRunId
  def erPolicyVersion: String = index.erPolicyVersion

  def candidatesByName(nameKey: String, limit: Int): Either[StorageError, DirectoryLookup] =
    index.candidatesByName(nameKey, limit).flatMap { l =>
      if (l == null || l.nameKey != nameKey || l.limit != limit)
        Left(StorageError.Corrupt("the name index answered for another name key or limit"))
      else
        Right(DirectoryLookup(
          l.nameKey,
          l.limit,
          l.candidates.map(NameIndexDirectory.toCandidate),
          l.markers
        ))
    }

  def candidateById(researcherId: String): Either[StorageError, Option[ResearcherCandidate]] =
    index.candidateById(researcherId).map(_.map(NameIndexDirectory.toCandidate))
}

object NameIndexDirectory {
  val Version = "name-index-directory-v1"

  def of(index: ResearcherNameIndex, cfg: WorkflowConfig): Either[String, NameIndexDirectory] =
    if (index == null) Left("no researcher name index")
    else if (index.erPolicyVersion != cfg.erPolicyVersion)
      Left(
        s"the name index is for ER policy ${index.erPolicyVersion}, the configuration names " +
          cfg.erPolicyVersion
      )
    else Right(new NameIndexDirectory(index))

  def toCandidate(c: ResearcherNameCandidate): ResearcherCandidate =
    ResearcherCandidate(
      c.researcherId,
      c.displayName,
      IdOrdering.canonicalSet(
        c.sourceIds ++ c.orcid.map(ResearcherId.OrcidPrefix + _) ++ c.openAlexAuthorIds
      ),
      c.sourceIdCount > c.sourceIds.size.toLong ||
        c.openAlexAuthorIdCount > c.openAlexAuthorIds.size,
      c.affiliations.map(a => AffiliationRef(a.institutionId, a.name)),
      c.confidence,
      c.erPolicyVersion,
      c.erRunId,
      c.sourceUri,
      c.provenance
    )
}

/**
 * The resolution of one name (or ID) of the question. `chosen` is set only for RESOLVED; every
 * candidate considered is listed with its identity fact (confidence, source IDs, affiliations,
 * coauthor context), and every marker of the name with its marker fact, so an unresolved answer can
 * show them.
 */
final case class NameResolution(
    query: String,
    status: IdentityOutcomeStatus,
    chosen: Option[String],
    candidates: Vector[IdentityFact],
    candidateRecords: Vector[ResearcherCandidate],
    reason: String,
    markers: Vector[NameMarkerFact] = Vector.empty,
    markerRecords: Vector[ResearcherNameMarker] = Vector.empty
) {

  /** The identity evidence of this resolution, with the source pointer and provenance of each. */
  def sourcedFacts: Vector[SourcedFact] =
    candidateRecords.flatMap(c =>
      candidates.find(_.researcherId == c.researcherId).map(f =>
        SourcedFact(f, c.sourceUri, c.provenance)
      )
    ) ++ markers.flatMap(f =>
      markerRecords.find(m => m.markerId == f.markerId && m.nameKey == f.nameKey).map(m =>
        SourcedFact(f, m.sourceUri, m.provenance)
      )
    )
}

final case class ResolutionReport(resolutions: Vector[NameResolution]) {
  def resolvedIds: Vector[String] = resolutions.flatMap(_.chosen).distinct
  def unresolved: Vector[NameResolution] =
    resolutions.filter(_.status != IdentityOutcomeStatus.Resolved)
  def allResolved: Boolean = unresolved.isEmpty
}

/**
 * ResearcherResolverAgent (`researcher-resolver-v1`). For each name and ID in the plan:
 *   1. IDs: resolved when the directory knows the ID (confidence of its decisions); an ID is never
 *      guessed from a name.
 *   2. Names: the directory entries under the `core` NameKey (`name-key-v1`), at most
 *      `resolverCandidateLimit`; a name without a key matches nobody (NOT_FOUND). Any marker (a
 *      homonym excluded from resolvable candidacy) makes the name AMBIGUOUS, whatever the context;
 *      a full page (markers count) is "possibly more" and AMBIGUOUS. Only `mayResolve` lookups go
 *      on.
 *   3. With more than one candidate, the question's context may narrow them: an institution of the
 *      plan that matches exactly one candidate's named affiliation, or a researcher resolved in the
 *      first pass who is a direct coauthor (plan window) of exactly one candidate. Coauthorship is
 *      checked per pair with storage's `coauthor-edge-by-id-v1` template (the stable edge ID of the
 *      pair, window and graph policy), never by scanning a bounded coauthor list; any failed check
 *      (error, timeout, corrupt answer) ends in LOOKUP_FAILED, never in a choice.
 *   4. RESOLVED only when exactly one candidate remains and its confidence is at least
 *      `entityResolution.acceptThreshold`; otherwise AMBIGUOUS (several remain), LOW_CONFIDENCE,
 *      NOT_FOUND or LOOKUP_FAILED. Nothing is ever silently chosen: the workflow abstains when a
 *      name does not resolve, listing the candidates and markers.
 * The coauthor context shown in identity facts (at most `coauthorContextSize` coauthors) is display
 * evidence only; a failed or full read is recorded in the fact's reasons
 * (COAUTHOR_CONTEXT_UNAVAILABLE, COAUTHOR_CONTEXT_TRUNCATED), never shown as "no coauthors".
 */
final class ResearcherResolver(
    directory: ResearcherDirectory,
    graph: GraphReader,
    cfg: WorkflowConfig
) {
  val Version = "researcher-resolver-v1"
  private val s = cfg.settings

  private def window(plan: QueryPlan): TimeWindow = plan.window.getOrElse(cfg.defaultWindow)

  /** Display coauthor context and the reasons describing its completeness. */
  private def context(id: String, w: TimeWindow): (Vector[String], Vector[String]) =
    if (s.coauthorContextSize < 1) (Vector.empty, Vector.empty)
    else
      graph.directCoauthors(id, w, cfg.binding.graphPolicyVersion, s.coauthorContextSize) match {
        case Left(_) => (Vector.empty, Vector("COAUTHOR_CONTEXT_UNAVAILABLE"))
        case Right(hits) =>
          (
            hits.map(_.coauthorId).sorted(IdOrdering),
            if (hits.size >= s.coauthorContextSize) Vector("COAUTHOR_CONTEXT_TRUNCATED")
            else Vector.empty
          )
      }

  /**
   * Whether `a` and `b` share a COAUTHORED_WITH edge in window `w` under the bound graph policy:
   * one `coauthor-edge-by-id-v1` read of the pair's stable edge ID. An answer for another pair or
   * window is CORRUPT.
   */
  private def coauthored(a: String, b: String, w: TimeWindow): Either[StorageError, Boolean] =
    CoauthorEdgeId.of(a, b, w.startYear, w.endYear, cfg.binding.graphPolicyVersion) match {
      case Left(_) => Right(false)
      case Right(edgeId) =>
        graph.coauthorEdgeEvidence(edgeId, 1).flatMap {
          case None => Right(false)
          case Some(e) if Set(e.researcherA, e.researcherB) == Set(a, b) && e.window == w =>
            Right(true)
          case Some(_) =>
            Left(StorageError.Corrupt("the edge read by ID names another pair or window"))
        }
    }

  private def checkRecord(c: ResearcherCandidate): Option[String] =
    if (!ResearcherId.isValid(c.researcherId)) Some("malformed researcher ID")
    else if (!RunId.isValid(c.erRunId) || c.provenance == null || c.provenance.runId != c.erRunId)
      Some("ER run and provenance run differ")
    else if (!VersionLabel.isValid(c.erPolicyVersion)) Some("malformed ER policy version")
    else if (c.erPolicyVersion != cfg.erPolicyVersion) Some("candidate of another ER policy")
    else if (c.confidence.isNaN || c.confidence < 0 || c.confidence > 1) Some("bad confidence")
    else None

  private def fact(
      c: ResearcherCandidate,
      query: String,
      status: String,
      w: TimeWindow,
      reasons: Vector[String]
  ): IdentityFact = {
    val (coauthorIds, contextReasons) = context(c.researcherId, w)
    IdentityFact(
      IdentityFact.Kind,
      c.researcherId,
      Some(query),
      Some(c.displayName),
      status,
      c.confidence,
      IdOrdering.canonicalSet(c.sourceIds),
      c.sourceIdsTruncated,
      c.affiliations.distinctBy(_.institutionId).sortBy(_.institutionId)(IdOrdering),
      coauthorIds,
      c.erPolicyVersion,
      c.erRunId,
      reasons ++ contextReasons
    )
  }

  private def markerFact(m: ResearcherNameMarker, query: String): NameMarkerFact =
    NameMarkerFact(
      NameMarkerFact.Kind,
      query,
      m.nameKey,
      m.markerId,
      m.researcherId,
      m.reason,
      NameMarkerFact.NotResolvable,
      m.erPolicyVersion,
      m.erRunId
    )

  def resolve(plan: QueryPlan): ResolutionReport = {
    val w = window(plan)
    val byId = plan.researcherIds.map { id =>
      directory.candidateById(id) match {
        case Left(e) =>
          NameResolution(
            id,
            IdentityOutcomeStatus.LookupFailed,
            None,
            Vector.empty,
            Vector.empty,
            e.code
          )
        case Right(None) =>
          NameResolution(
            id,
            IdentityOutcomeStatus.NotFound,
            None,
            Vector.empty,
            Vector.empty,
            "the researcher ID is not in the entity-resolution outputs"
          )
        case Right(Some(c)) =>
          checkRecord(c) match {
            case Some(why) =>
              NameResolution(
                id,
                IdentityOutcomeStatus.LookupFailed,
                None,
                Vector.empty,
                Vector.empty,
                why
              )
            case None if c.researcherId != id =>
              NameResolution(
                id,
                IdentityOutcomeStatus.LookupFailed,
                None,
                Vector.empty,
                Vector.empty,
                "the directory returned another researcher for the ID"
              )
            case None if c.confidence < cfg.identityAcceptThreshold =>
              NameResolution(
                id,
                IdentityOutcomeStatus.LowConfidence,
                None,
                Vector(fact(c, id, IdentityFact.Candidate, w, Vector("ID_BELOW_THRESHOLD"))),
                Vector(c),
                "identity confidence below the accept threshold"
              )
            case None =>
              NameResolution(
                id,
                IdentityOutcomeStatus.Resolved,
                Some(id),
                Vector(fact(c, id, IdentityFact.Resolved, w, Vector("ID_IN_QUESTION"))),
                Vector(c),
                "researcher ID given in the question"
              )
          }
      }
    }
    val first = plan.researcherNames.map(n => n -> lookup(n))
    val firstPass = byId.flatMap(_.chosen) ++ first.collect {
      case (_, Right(Some(l)))
          if l.mayResolve && l.candidates.size == 1 &&
            l.candidates.head.confidence >= cfg.identityAcceptThreshold =>
        l.candidates.head.researcherId
    }
    val byName = first.map { case (n, found) => decide(n, found, plan, firstPass, w) }
    ResolutionReport(byId ++ byName)
  }

  /**
   * The directory entries of a name: Left(reason) on a lookup failure or a malformed record;
   * Right(None) when the name has no `name-key-v1` key (it can match nobody); otherwise the lookup
   * with its candidates distinct and in IdOrdering.
   */
  private def lookup(name: String): Either[String, Option[DirectoryLookup]] =
    NameKey.of(name) match {
      case None => Right(None)
      case Some(key) =>
        directory.candidatesByName(key, s.resolverCandidateLimit) match {
          case Left(e) => Left(e.code)
          case Right(l) if l == null => Left("no lookup result")
          case Right(l) =>
            l.candidates.flatMap(checkRecord).headOption match {
              case Some(why) => Left(why)
              case None =>
                Right(Some(l.copy(candidates =
                  l.candidates.distinctBy(_.researcherId).sortBy(_.researcherId)(IdOrdering)
                )))
            }
        }
    }

  private def decide(
      name: String,
      found: Either[String, Option[DirectoryLookup]],
      plan: QueryPlan,
      firstPass: Vector[String],
      w: TimeWindow
  ): NameResolution = found match {
    case Left(code) =>
      NameResolution(
        name,
        IdentityOutcomeStatus.LookupFailed,
        None,
        Vector.empty,
        Vector.empty,
        code
      )
    case Right(None) =>
      NameResolution(
        name,
        IdentityOutcomeStatus.NotFound,
        None,
        Vector.empty,
        Vector.empty,
        "the name has no name-key-v1 key, so it matches no researcher"
      )
    case Right(Some(l)) if l.contested =>
      // A marker means a homonym was excluded from resolvable candidacy: never resolve.
      val reasons = l.markers.map(_.reason).distinct.sorted
      NameResolution(
        name,
        IdentityOutcomeStatus.Ambiguous,
        None,
        l.candidates.map(c => fact(c, name, IdentityFact.Candidate, w, Vector("NAME_CONTESTED"))),
        l.candidates,
        s"entity resolution left ${l.markers.size} researcher record(s) with this name out of " +
          s"resolvable candidacy (${reasons.mkString(", ")}), so the name cannot be resolved" +
          (if (l.possiblyMore) "; the lookup page is also full" else ""),
        l.markers.map(markerFact(_, name)),
        l.markers
      )
    case Right(Some(l)) if l.candidates.isEmpty =>
      NameResolution(
        name,
        IdentityOutcomeStatus.NotFound,
        None,
        Vector.empty,
        Vector.empty,
        "no researcher with this name in the entity-resolution outputs"
      )
    case Right(Some(l)) if l.possiblyMore =>
      // Exactly `limit` entries means "possibly more": a full page never resolves.
      val cs = l.candidates
      NameResolution(
        name,
        IdentityOutcomeStatus.Ambiguous,
        None,
        cs.map(c => fact(c, name, IdentityFact.Candidate, w, Vector("CANDIDATE_LIMIT_REACHED"))),
        cs,
        s"the candidate page is full (${s.resolverCandidateLimit}), so more researchers may " +
          "share this name"
      )
    case Right(Some(l)) =>
      val cs = l.candidates
      narrow(cs, plan, firstPass.filterNot(id => cs.exists(_.researcherId == id)), w) match {
        case Left(code) =>
          NameResolution(
            name,
            IdentityOutcomeStatus.LookupFailed,
            None,
            cs.map(c =>
              fact(c, name, IdentityFact.Candidate, w, Vector("COAUTHOR_CHECK_FAILED"))
            ),
            cs,
            s"the coauthor-context check failed ($code), so the name is not resolved"
          )
        case Right((remaining, why)) =>
          remaining match {
            case Vector(c) if c.confidence >= cfg.identityAcceptThreshold =>
              val reasons =
                if (cs.size == 1) Vector("UNIQUE_NAME", "CONFIDENCE_AT_LEAST_THRESHOLD")
                else Vector(why, "CONFIDENCE_AT_LEAST_THRESHOLD")
              NameResolution(
                name,
                IdentityOutcomeStatus.Resolved,
                Some(c.researcherId),
                cs.map(x =>
                  if (x.researcherId == c.researcherId)
                    fact(x, name, IdentityFact.Resolved, w, reasons)
                  else fact(x, name, IdentityFact.Candidate, w, Vector("EXCLUDED_BY_CONTEXT"))
                ),
                cs,
                if (cs.size == 1) "unique name with accepted confidence"
                else s"disambiguated by $why"
              )
            case Vector(c) =>
              NameResolution(
                name,
                IdentityOutcomeStatus.LowConfidence,
                None,
                Vector(fact(c, name, IdentityFact.Candidate, w, Vector("BELOW_THRESHOLD"))),
                cs,
                f"identity confidence ${c.confidence}%.2f is below ${cfg.identityAcceptThreshold}%.2f"
              )
            case _ =>
              NameResolution(
                name,
                IdentityOutcomeStatus.Ambiguous,
                None,
                cs.map(c => fact(c, name, IdentityFact.Candidate, w, Vector("SHARED_NAME"))),
                cs,
                s"${cs.size} researchers share this name and the question does not distinguish them"
              )
          }
      }
  }

  /**
   * Context narrowing: institutions first, then coauthorship with an already resolved researcher,
   * checked pair by pair (every pair is checked; any failed check is Left, never a choice).
   */
  private def narrow(
      cs: Vector[ResearcherCandidate],
      plan: QueryPlan,
      others: Vector[String],
      w: TimeWindow
  ): Either[String, (Vector[ResearcherCandidate], String)] =
    if (cs.size <= 1) Right((cs, "UNIQUE_NAME"))
    else {
      val insts = plan.institutions.flatMap(NameKey.of)
      val byInst = cs.filter(c =>
        c.affiliations.exists(a => a.name.flatMap(NameKey.of).exists(insts.contains))
      )
      if (insts.nonEmpty && byInst.size == 1) Right((byInst, "INSTITUTION_MATCH"))
      else if (others.nonEmpty) {
        val checks = cs.map(c => c -> others.map(o => coauthored(c.researcherId, o, w)))
        checks.flatMap(_._2).collectFirst { case Left(e) => e } match {
          case Some(e) => Left(e.code)
          case None =>
            val byCoauthor = checks.collect {
              case (c, results) if results.contains(Right(true)) => c
            }
            if (byCoauthor.size == 1) Right((byCoauthor, "COAUTHOR_CONTEXT"))
            else Right((cs, "SHARED_NAME"))
        }
      } else Right((cs, "SHARED_NAME"))
    }
}
