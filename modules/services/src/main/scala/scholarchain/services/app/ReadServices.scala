package scholarchain.services.app

import scholarchain.core.ids.{EvidenceBundleId, EvidenceId, QueryId}
import scholarchain.core.model.{EvidenceBundle, EvidenceItem, QueryAuditRecord, QueryPlan}
import scholarchain.services.api.{
  EvidenceResponse, ExplainCounters, ExplainEvidence, ExplainResponse, ExplainVerification,
  ScoreComponent, StageExecuted, TextPointer
}
import scholarchain.services.http.{ApiError, ErrorDetail}
import scholarchain.services.resilience.Downstream
import scholarchain.services.resilience.Downstream.Fault
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  EvidenceBundleRepository, QueryAuditRepository, QuerySessionRepository
}

/** A storage read whose result is either a client-level error (404, 400) or a value. */
private[app] object StoreCall {
  type Result[A] = Either[StorageError, Either[ApiError, A]]

  def classify[A](r: Result[A]): Either[Fault, A] = r match {
    case Left(e) => Left(Faults.storage(e))
    case Right(Left(e)) => Left(Fault.Client(e))
    case Right(Right(a)) => Right(a)
  }
}

/** Bounds of the evidence API (from the services configuration). */
final case class EvidenceSettings(timeoutMs: Long, maxContentCodePoints: Int) {
  require(timeoutMs >= 1L, "timeoutMs must be >= 1")
  require(
    maxContentCodePoints >= 0 && maxContentCodePoints <= 20000,
    "maxContentCodePoints 0..20000"
  )
}

/**
 * The evidence API's application service (route scope `evidence:read`). Given only the evidence ID,
 * with no `bundleId` or `queryId` parameter, `GET /v1/evidence/{evidenceId}` reads the item through
 * storage's evidence index (`EvidenceBundleRepository.evidenceItemById`, access patterns EB5 then
 * EB2), which returns it from the first committed bundle that cites it. Evidence IDs are
 * content-derived, so the same ID is cited by every bundle that uses the fact, while an item's
 * score belongs to one bundle; a caller that wants the item exactly as one answer cited it names
 * that bundle (`bundleId`, as every answer link carries) or the audited query (`queryId`, resolved
 * to its bundle through the query's audit record). At most one of them may be given.
 *
 * Evidence itself is shared: lookup by ID alone and with `bundleId` serves any caller holding
 * `evidence:read`. The `queryId` scope reads a query's audit, so it is principal-scoped exactly as
 * explain is: the audit is used only when `QueryAuditRecord.isRecordedFor(audit, caller)`. A
 * missing audit and an audit not recorded for the caller (another principal's, or a legacy
 * `query-audit-v1` record) give the same 404 ([[EvidenceService.UnknownQuery]]), decided before the
 * audit's citations are compared or the bundle is read, so another principal learns neither that
 * the query exists, nor which evidence it cites, nor its bundle ID.
 */
final class EvidenceService(
    bundles: EvidenceBundleRepository,
    audits: QueryAuditRepository,
    store: Downstream,
    settings: EvidenceSettings
) {

  def get(
      principalId: String,
      evidenceId: String,
      bundleId: Option[String],
      queryId: Option[String]
  ): Either[ApiError, EvidenceResponse] =
    for {
      _ <- check(EvidenceId.isValid(evidenceId), "evidenceId", "expected ev-<64 hex>")
      scope <- (bundleId, queryId) match {
        case (Some(b), None) =>
          check(EvidenceBundleId.isValid(b), "bundleId", "expected bundle-<64 hex>").map(_ =>
            Some(Left(b))
          )
        case (None, Some(q)) =>
          check(QueryId.isValid(q), "queryId", "expected qry-<id>").map(_ => Some(Right(q)))
        case (Some(_), Some(_)) =>
          Left(ApiError.invalid(
            "name the evidence scope once",
            ErrorDetail("bundleId", "give bundleId or queryId, not both")
          ))
        case (None, None) => Right(None)
      }
      found <-
        store.call(settings.timeoutMs)(read(principalId, evidenceId, scope))(StoreCall.classify)
    } yield EvidenceService.response(found._1, found._2, settings.maxContentCodePoints)

  private def read(
      principalId: String,
      evidenceId: String,
      scope: Option[Either[String, String]]
  ): StoreCall.Result[(String, EvidenceItem)] =
    scope match {
      case None =>
        bundles.evidenceItemById(evidenceId).map {
          case None => Left(ApiError.notFound("no committed evidence bundle has this evidence ID"))
          case Some(l) => Right(l.bundleId -> l.item)
        }
      case Some(s) =>
        val bundle: Either[StorageError, Either[ApiError, String]] = s match {
          case Left(b) => Right(Right(b))
          case Right(q) =>
            audits.get(q).map {
              // Visibility first: a missing audit and one not recorded for the caller are the same.
              case Some(a) if !QueryAuditRecord.isRecordedFor(a, principalId) =>
                Left(EvidenceService.UnknownQuery)
              case None => Left(EvidenceService.UnknownQuery)
              case Some(a) if !(a.graphEvidenceIds ++ a.semanticEvidenceIds).contains(evidenceId) =>
                Left(ApiError.notFound(
                  "the query's evidence bundle has no evidence item with this ID"
                ))
              case Some(a) => Right(a.evidenceBundleId)
            }
        }
        bundle.flatMap {
          case Left(e) => Right(Left(e))
          case Right(b) =>
            bundles.evidenceItem(b, evidenceId).map {
              case None => Left(ApiError.notFound("the bundle has no evidence item with this ID"))
              case Some(item) => Right(b -> item)
            }
        }
    }

  private def check(ok: Boolean, field: String, issue: String): Either[ApiError, Unit] =
    if (ok) Right(())
    else Left(ApiError.invalid("a request identifier is malformed", ErrorDetail(field, issue)))
}

object EvidenceService {

  /**
   * The one 404 of the `queryId` scope for a query the caller cannot see: no audit, or an audit not
   * recorded for the caller. The same error as explain's ([[ExplainService.NotFound]]).
   */
  val UnknownQuery: ApiError = ExplainService.NotFound

  /** The text cut to `max` code points, never inside a surrogate pair. */
  def compact(text: String, max: Int): (String, Boolean) = {
    val n = text.codePointCount(0, text.length)
    if (n <= max) (text, false) else (text.substring(0, text.offsetByCodePoints(0, max)), true)
  }

  def response(bundleId: String, e: EvidenceItem, maxContent: Int): EvidenceResponse = {
    val content = e.text.map(compact(_, maxContent))
    EvidenceResponse(
      EvidenceResponse.SchemaVersion,
      e.evidenceId,
      bundleId,
      e.evidenceType,
      e.evidenceType.deterministic,
      e.referenceId,
      e.researcherIds,
      e.workId,
      e.window,
      e.sourceUri,
      e.provenance.sourceRecordIds,
      e.provenance,
      e.graphPath,
      e.chunkId.map(TextPointer(_, e.sourceUri)),
      e.score,
      content.map(_._1),
      content.exists(_._2)
    )
  }
}

/**
 * The explain and audit API's application service: the query audit record of a query, its stored
 * QueryPlan (null when none was produced or the session copy expired), and the recorded evidence
 * scores of its bundle. Everything returned is a recorded audit field; no prompt text, model reply,
 * or reasoning exists to return.
 *
 * Access is principal-scoped, as for jobs: an audit is visible only to the principal recorded on it
 * (`QueryAuditRecord.isRecordedFor`; a legacy `query-audit-v1` record names no principal and is
 * visible to nobody). Any other caller gets exactly the 404 of a query that was never audited, and
 * the check runs before the plan or bundle is read. The recorded principal itself is never
 * returned. The only other read of a query's audit, the evidence API's `queryId` scope, applies the
 * same rule with the same 404 ([[EvidenceService.UnknownQuery]]), so no route lets one principal
 * tell another principal's query ID from an unknown one. (Evidence items themselves stay shared, by
 * ID alone or by `bundleId`: they are content-derived facts reused across bundles.)
 */
final class ExplainService(
    audits: QueryAuditRepository,
    sessions: QuerySessionRepository,
    bundles: EvidenceBundleRepository,
    store: Downstream,
    timeoutMs: Long
) {

  def explain(principalId: String, queryId: String): Either[ApiError, ExplainResponse] =
    if (!QueryId.isValid(queryId))
      Left(ApiError.invalid(
        "a request identifier is malformed",
        ErrorDetail("queryId", "expected qry-<id>")
      ))
    else
      store.call(timeoutMs)(read(principalId, queryId))(StoreCall.classify).map {
        case (a, p, b) => ExplainService.response(a, p, b)
      }

  private def read(principalId: String, queryId: String)
      : StoreCall.Result[(QueryAuditRecord, Option[QueryPlan], Option[EvidenceBundle])] =
    audits.get(queryId).flatMap {
      case Some(a) if QueryAuditRecord.isRecordedFor(a, principalId) =>
        for {
          plan <- sessions.getPlan(queryId)
          bundle <- bundles.get(a.evidenceBundleId)
        } yield Right((a, plan, bundle))
      case _ => Right(Left(ExplainService.NotFound))
    }
}

object ExplainService {

  /** The one 404 of explain: no audit, or an audit not recorded for the caller. */
  val NotFound: ApiError = ApiError.notFound("no audited query has this query ID")

  def response(
      a: QueryAuditRecord,
      plan: Option[QueryPlan],
      bundle: Option[EvidenceBundle]
  ): ExplainResponse = {
    val scores = bundle.toVector.flatMap(b =>
      b.graphEvidence.map(e => ScoreComponent(e.evidenceId, e.evidenceType, "graph", e.score)) ++
        b.semanticContext.map(e =>
          ScoreComponent(e.evidenceId, e.evidenceType, "semantic", e.score)
        )
    )
    ExplainResponse(
      ExplainResponse.SchemaVersion,
      a.queryId,
      a.recordedAt,
      a.questionHash,
      a.plannerVersion,
      plan,
      a.operations,
      a.identityOutcomes,
      a.stageTimings.map(t => StageExecuted(t.stage, t.millis)),
      a.stageVersions,
      a.promptVersions,
      a.schemaVersions,
      a.modelIds,
      a.modelAttempts,
      a.graphRunId,
      a.graphPolicyVersion,
      a.metricVersions,
      ExplainEvidence(
        a.evidenceBundleId,
        a.graphEvidenceIds,
        a.semanticEvidenceIds,
        a.omittedEvidenceIds
      ),
      scores,
      ExplainCounters(
        a.graphEvidenceIds.size,
        a.semanticEvidenceIds.size,
        a.omittedEvidenceIds.size,
        a.modelAttempts.size,
        a.inputTokens,
        a.outputTokens,
        a.inputTokenEstimate,
        a.latencyMs,
        a.verification.size,
        a.issues.size
      ),
      ExplainVerification(a.abstained, a.answerHash, a.verification),
      a.issues
    )
  }
}
