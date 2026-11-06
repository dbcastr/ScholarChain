package scholarchain.core.model

import scholarchain.core.ids.{
  ClaimId,
  ContentHash,
  EvidenceBundleId,
  EvidenceId,
  IdText,
  PrincipalId,
  QueryId,
  ResearcherId,
  RunId,
  VersionLabel
}
import scholarchain.core.validation.{Checks, Validator, Violation, ViolationCode}
import upickle.default.{macroRW, read, reader, writeJs, ReadWriter, Writer}
import upickle.implicits.allowUnknownKeys

/** Outcome of resolving one user-supplied name or ID to a canonical researcher. */
sealed abstract class IdentityOutcomeStatus(val wire: String)
    extends WireValue
    with Product
    with Serializable
object IdentityOutcomeStatus {
  case object Resolved extends IdentityOutcomeStatus("RESOLVED")
  case object Ambiguous extends IdentityOutcomeStatus("AMBIGUOUS")
  case object LowConfidence extends IdentityOutcomeStatus("LOW_CONFIDENCE")
  case object NotFound extends IdentityOutcomeStatus("NOT_FOUND")
  case object LookupFailed extends IdentityOutcomeStatus("LOOKUP_FAILED")

  val values: Vector[IdentityOutcomeStatus] =
    Vector(Resolved, Ambiguous, LowConfidence, NotFound, LookupFailed)
  def fromWire(s: String): Option[IdentityOutcomeStatus] = values.find(_.wire == s)
  implicit val rw: ReadWriter[IdentityOutcomeStatus] =
    WireEnum.readWriter("IdentityOutcomeStatus", values)
}

/** Outcome of one model call attempt. */
sealed abstract class ModelAttemptOutcome(val wire: String)
    extends WireValue
    with Product
    with Serializable
object ModelAttemptOutcome {

  /** The reply passed schema validation and was used. */
  case object Valid extends ModelAttemptOutcome("VALID")

  /** The model replied, but the reply failed validation (retried within the bounded policy). */
  case object InvalidOutput extends ModelAttemptOutcome("INVALID_OUTPUT")

  /** The call itself failed (throttling, timeout, service error). */
  case object ModelFailure extends ModelAttemptOutcome("MODEL_FAILURE")

  val values: Vector[ModelAttemptOutcome] = Vector(Valid, InvalidOutput, ModelFailure)
  def fromWire(s: String): Option[ModelAttemptOutcome] = values.find(_.wire == s)
  implicit val rw: ReadWriter[ModelAttemptOutcome] =
    WireEnum.readWriter("ModelAttemptOutcome", values)
}

/**
 * One name (or ID) of the question and how it resolved. `query` is the extracted name as planned
 * (1..200 code points, no control characters). `researcherId` is set exactly when `status` is
 * RESOLVED, and is then one of the record's `resolvedResearcherIds`.
 */
@allowUnknownKeys(false)
final case class IdentityOutcome(
    query: String,
    status: IdentityOutcomeStatus,
    researcherId: Option[String]
)
object IdentityOutcome {
  implicit val rw: ReadWriter[IdentityOutcome] = macroRW
}

/**
 * One model call attempt: the model called, the 1-based attempt number within its structured call,
 * the outcome, the token counts the model reported (if any), and the attempt's latency. No model
 * text is recorded.
 */
@allowUnknownKeys(false)
final case class ModelAttempt(
    modelId: String,
    attempt: Int,
    outcome: ModelAttemptOutcome,
    inputTokens: Option[Int],
    outputTokens: Option[Int],
    latencyMs: Long
)
object ModelAttempt {
  implicit val rw: ReadWriter[ModelAttempt] = macroRW
}

/** Milliseconds spent in one workflow stage. */
@allowUnknownKeys(false)
final case class StageTiming(stage: String, millis: Long)
object StageTiming {
  implicit val rw: ReadWriter[StageTiming] = macroRW
}

/** Verification status of one answer claim. */
@allowUnknownKeys(false)
final case class ClaimVerification(claimId: String, status: VerificationStatus)
object ClaimVerification {
  implicit val rw: ReadWriter[ClaimVerification] = macroRW
}

/**
 * A recorded workflow issue: the stage, a stable code (`[A-Z][A-Z0-9_]*`), and a single-line
 * message of at most 300 code points.
 */
@allowUnknownKeys(false)
final case class StageIssue(stage: String, code: String, message: String)
object StageIssue {
  implicit val rw: ReadWriter[StageIssue] = macroRW
}

/**
 * The audit record of one runtime query. It is keyed by `queryId` (one record per query, written
 * once); it has no derived ID, and `recordedAt` is data only, never an input to any identifier or
 * hash.
 *
 * Schema versions:
 *   - `query-audit-v2` (written by producers): adds `principalId`, the authenticated principal that
 *     submitted the query (the core `PrincipalId` grammar `[a-z0-9][a-z0-9-]{0,63}`). The key is
 *     always written and must hold a well-formed principal: a v2 record without one is rejected
 *     (MISSING_PROVENANCE), never defaulted. Reads of a query's audit are scoped to this principal
 *     ([[QueryAuditRecord.isRecordedFor]]).
 *   - `query-audit-v1` (read only, legacy): has no `principalId` key; it decodes with
 *     `principalId = None`, a v1 record carrying a principal is invalid, and it is written back
 *     without the key (byte-identical round trip). A v1 record names no principal, so
 *     [[QueryAuditRecord.isRecordedFor]] is false for every caller, and
 *     [[QueryAuditRecord.checkForWrite]] refuses to persist one.
 *
 * Field rules (validator):
 *   - `queryId` QueryId; `principalId` as above; `questionHash` and `answerHash` ContentHash
 *     (`sha256:<hex64>`); `graphRunId` RunId; `plannerVersion`, `graphPolicyVersion` version
 *     labels.
 *   - `operations` distinct (empty only when no plan was produced, for example a refused question).
 *   - `resolvedResearcherIds` distinct ResearcherIds. `identityOutcomes`: see [[IdentityOutcome]];
 *     every RESOLVED outcome's researcher ID is in `resolvedResearcherIds`.
 *   - `evidenceBundleId` must equal `EvidenceBundleId.of(queryId, graphEvidenceIds ++
 *     semanticEvidenceIds)`. `graphEvidenceIds`, `semanticEvidenceIds`, `omittedEvidenceIds` are
 *     EvidenceIds, distinct within and across the three lists (omitted evidence is not in the
 *     bundle).
 *   - `metricVersions` distinct version labels (may be empty). `promptVersions`, `schemaVersions`,
 *     `stageVersions` non-empty, distinct version labels.
 *   - `modelIds`: distinct tokens (no whitespace or control characters), exactly the distinct
 *     `modelAttempts[].modelId` values. Empty (no model called, no attempts) only when `abstained`.
 *   - `modelAttempts`: `attempt >= 1`, token counts `>= 0`, `latencyMs >= 0`.
 *   - `inputTokens` / `outputTokens`: the sum of the attempts' counts when there is at least one
 *     attempt and every attempt reports that count; otherwise null. `inputTokenEstimate >= 0`.
 *   - `stageTimings`: stage names `[a-z][a-z0-9-]{0,63}`, `millis >= 0`, and their sum `<=
 *     latencyMs`. `latencyMs >= 0`.
 *   - `verification`: distinct ClaimIds; non-empty unless `abstained`.
 *   - `issues`: stage names as above, codes `[A-Z][A-Z0-9_]{0,63}`, messages non-blank, at most 300
 *     code points, without control characters.
 *   - `recordedAt`: a UTC ISO-8601 instant `YYYY-MM-DDTHH:MM:SS[.fraction]Z` (fraction 1..9 digits)
 *     that `java.time.Instant.parse` accepts.
 *
 * Cross-record rules against the persisted plan, bundle and answer:
 * [[QueryAuditRecord.checkAgainst]].
 */
@allowUnknownKeys(false)
final case class QueryAuditRecord(
    schemaVersion: String,
    queryId: String,
    principalId: Option[String],
    questionHash: String,
    plannerVersion: String,
    operations: Vector[QueryOperation],
    resolvedResearcherIds: Vector[String],
    identityOutcomes: Vector[IdentityOutcome],
    evidenceBundleId: String,
    graphEvidenceIds: Vector[String],
    semanticEvidenceIds: Vector[String],
    omittedEvidenceIds: Vector[String],
    metricVersions: Vector[String],
    graphRunId: String,
    graphPolicyVersion: String,
    promptVersions: Vector[String],
    schemaVersions: Vector[String],
    stageVersions: Vector[String],
    modelIds: Vector[String],
    modelAttempts: Vector[ModelAttempt],
    inputTokens: Option[Long],
    outputTokens: Option[Long],
    inputTokenEstimate: Option[Int],
    stageTimings: Vector[StageTiming],
    latencyMs: Long,
    verification: Vector[ClaimVerification],
    abstained: Boolean,
    answerHash: String,
    issues: Vector[StageIssue],
    recordedAt: String
)

object QueryAuditRecord {
  val SchemaVersion = "query-audit-v2"

  /** Legacy read-only version without `principalId`. */
  val LegacySchemaVersionV1 = "query-audit-v1"
  val SupportedSchemaVersions: Set[String] = Set(LegacySchemaVersionV1, SchemaVersion)

  /** The JSON key added by `query-audit-v2`. */
  val PrincipalIdKey = "principalId"

  private val derived: ReadWriter[QueryAuditRecord] = macroRW

  /**
   * Reads strictly per version: a query-audit-v2 object must contain the `principalId` key (a JSON
   * null there decodes and is then rejected by the validator), and a query-audit-v1 object must not
   * (it decodes with `principalId = None`). Writes query-audit-v2 with the derived codec
   * (`principalId` always written) and query-audit-v1 without the key.
   */
  implicit val rw: ReadWriter[QueryAuditRecord] = ReadWriter.join(
    reader[ujson.Value].map[QueryAuditRecord] { v =>
      val adjusted = v.objOpt match {
        case Some(o) =>
          val has = o.contains(PrincipalIdKey)
          o.get("schemaVersion") match {
            case Some(ujson.Str(SchemaVersion)) if !has =>
              throw new IllegalArgumentException(s"$SchemaVersion requires the $PrincipalIdKey key")
            case Some(ujson.Str(LegacySchemaVersionV1)) if has =>
              throw new IllegalArgumentException(
                s"$LegacySchemaVersionV1 has no $PrincipalIdKey key"
              )
            case Some(ujson.Str(LegacySchemaVersionV1)) =>
              val copy = ujson.Obj.from(o.value)
              copy(PrincipalIdKey) = ujson.Null
              copy
            case _ => v
          }
        case None => v
      }
      read[QueryAuditRecord](adjusted)(derived)
    },
    new Writer[QueryAuditRecord] {
      override def write0[V](out: upickle.core.Visitor[?, V], r: QueryAuditRecord): V =
        if (r.schemaVersion == LegacySchemaVersionV1) {
          val js = writeJs(r)(derived)
          val _ = js.obj.remove(PrincipalIdKey)
          js.transform(out)
        } else derived.write0(out, r)
    }
  )

  val MaxQueryCodePoints = 200
  val MaxIssueMessageCodePoints = 300

  private val StageName = """[a-z][a-z0-9-]{0,63}""".r
  private val IssueCode = """[A-Z][A-Z0-9_]{0,63}""".r
  private val UtcInstant =
    """[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]{1,9})?Z""".r

  def isStageName(s: String): Boolean = s != null && StageName.pattern.matcher(s).matches()
  def isIssueCode(s: String): Boolean = s != null && IssueCode.pattern.matcher(s).matches()

  /** A UTC ISO-8601 instant in the `...Z` form that `java.time.Instant.parse` accepts. */
  def isRecordedAt(s: String): Boolean =
    s != null && UtcInstant.pattern.matcher(s).matches() &&
      (try { java.time.Instant.parse(s); true }
      catch { case _: java.time.format.DateTimeParseException => false })

  private def codePoints(s: String): Int = s.codePointCount(0, s.length)
  private def hasControl(s: String): Boolean = s.exists(ch => Character.isISOControl(ch))
  private def isToken(s: String): Boolean = s.nonEmpty && !s.exists(IdText.isForbiddenChar)

  /**
   * The aggregate token count rule: `Some(sum)` when there is at least one attempt and every
   * attempt reports the count, otherwise `None`.
   */
  def expectedTotal(counts: Vector[Option[Int]]): Option[Long] =
    if (counts.isEmpty || counts.exists(_.isEmpty)) None
    else Some(counts.flatten.map(_.toLong).sum)

  private def versions(c: Checks, path: String, vs: Vector[String], nonEmpty: Boolean): Unit = {
    if (nonEmpty)
      c.check(vs.nonEmpty, path, ViolationCode.MissingProvenance, "at least one version label")
    vs.zipWithIndex.foreach { case (v, i) => c.version(s"$path[$i]", v) }
    c.distinct(path, vs)
  }

  implicit val validator: Validator[QueryAuditRecord] =
    Validator[QueryAuditRecord](SupportedSchemaVersions) { r =>
      Checks.structure(r) { c =>
        c.schema("schemaVersion", r.schemaVersion, SupportedSchemaVersions)
        c.id("queryId", r.queryId, QueryId.isValid, "query")
        if (r.schemaVersion == LegacySchemaVersionV1)
          c.check(
            r.principalId.isEmpty,
            PrincipalIdKey,
            ViolationCode.Inconsistent,
            s"$LegacySchemaVersionV1 has no principalId; write $SchemaVersion"
          )
        else
          c.check(
            r.principalId.exists(PrincipalId.isValid),
            PrincipalIdKey,
            ViolationCode.MissingProvenance,
            "missing or malformed principal ID: the submitting principal is required"
          )
        c.check(
          ContentHash.isValid(r.questionHash),
          "questionHash",
          ViolationCode.MissingProvenance,
          "question hash must be sha256:<64 lowercase hex>"
        )
        c.check(
          VersionLabel.isValid(r.plannerVersion),
          "plannerVersion",
          ViolationCode.MissingProvenance,
          "missing or malformed planner version"
        )
        c.distinct("operations", r.operations.map(_.wire))

        // Identity.
        c.ids("resolvedResearcherIds", r.resolvedResearcherIds, ResearcherId.isValid, "researcher")
        c.distinct("resolvedResearcherIds", r.resolvedResearcherIds)
        val resolved = r.resolvedResearcherIds.toSet
        r.identityOutcomes.zipWithIndex.foreach { case (o, i) =>
          val p = s"identityOutcomes[$i]"
          c.nonBlank(s"$p.query", o.query)
          c.check(
            codePoints(o.query) <= MaxQueryCodePoints,
            s"$p.query",
            ViolationCode.BoundExceeded,
            s"query exceeds $MaxQueryCodePoints code points"
          )
          c.check(
            !hasControl(o.query),
            s"$p.query",
            ViolationCode.InvalidValue,
            "query must not contain control characters"
          )
          val isResolved = o.status == IdentityOutcomeStatus.Resolved
          c.check(
            o.researcherId.isDefined == isResolved,
            s"$p.researcherId",
            ViolationCode.Inconsistent,
            "researcherId is set exactly when the status is RESOLVED"
          )
          o.researcherId.foreach { id =>
            c.id(s"$p.researcherId", id, ResearcherId.isValid, "researcher")
            c.check(
              resolved.contains(id),
              s"$p.researcherId",
              ViolationCode.Inconsistent,
              "a RESOLVED researcher must be listed in resolvedResearcherIds"
            )
          }
        }

        // Evidence.
        c.ids("graphEvidenceIds", r.graphEvidenceIds, EvidenceId.isValid, "evidence")
        c.ids("semanticEvidenceIds", r.semanticEvidenceIds, EvidenceId.isValid, "evidence")
        c.ids("omittedEvidenceIds", r.omittedEvidenceIds, EvidenceId.isValid, "evidence")
        c.distinct("graphEvidenceIds", r.graphEvidenceIds)
        c.distinct("semanticEvidenceIds", r.semanticEvidenceIds)
        c.distinct("omittedEvidenceIds", r.omittedEvidenceIds)
        c.distinct(
          "evidenceIds",
          r.graphEvidenceIds.distinct ++ r.semanticEvidenceIds.distinct ++
            r.omittedEvidenceIds.distinct
        )
        EvidenceBundleId.of(r.queryId, r.graphEvidenceIds ++ r.semanticEvidenceIds) match {
          case Right(expected) =>
            c.check(
              r.evidenceBundleId == expected,
              "evidenceBundleId",
              ViolationCode.IdMismatch,
              s"bundle ID '${r.evidenceBundleId}' differs from '$expected'"
            )
          case Left(_) =>
            c.id("evidenceBundleId", r.evidenceBundleId, EvidenceBundleId.isValid, "bundle")
        }

        // Graph, prompt, schema and stage provenance.
        versions(c, "metricVersions", r.metricVersions, nonEmpty = false)
        c.check(
          RunId.isValid(r.graphRunId),
          "graphRunId",
          ViolationCode.MissingProvenance,
          "missing or malformed graph run ID"
        )
        c.check(
          VersionLabel.isValid(r.graphPolicyVersion),
          "graphPolicyVersion",
          ViolationCode.MissingProvenance,
          "missing or malformed graph policy version"
        )
        versions(c, "promptVersions", r.promptVersions, nonEmpty = true)
        versions(c, "schemaVersions", r.schemaVersions, nonEmpty = true)
        versions(c, "stageVersions", r.stageVersions, nonEmpty = true)

        // Models.
        r.modelIds.zipWithIndex.foreach { case (m, i) =>
          c.check(
            isToken(m),
            s"modelIds[$i]",
            ViolationCode.InvalidValue,
            "model IDs are non-empty and free of whitespace and control characters"
          )
        }
        c.distinct("modelIds", r.modelIds)
        c.check(
          r.modelIds.nonEmpty || r.abstained,
          "modelIds",
          ViolationCode.MissingProvenance,
          "a non-abstaining answer names the models that produced it"
        )
        c.check(
          r.modelIds.toSet == r.modelAttempts.map(_.modelId).toSet,
          "modelIds",
          ViolationCode.Inconsistent,
          "modelIds must be exactly the models of modelAttempts"
        )
        r.modelAttempts.zipWithIndex.foreach { case (a, i) =>
          val p = s"modelAttempts[$i]"
          c.check(a.attempt >= 1, s"$p.attempt", ViolationCode.InvalidValue, "must be >= 1")
          a.inputTokens.foreach(n => c.nonNegative(s"$p.inputTokens", n.toLong))
          a.outputTokens.foreach(n => c.nonNegative(s"$p.outputTokens", n.toLong))
          c.nonNegative(s"$p.latencyMs", a.latencyMs)
        }
        c.check(
          r.inputTokens == expectedTotal(r.modelAttempts.map(_.inputTokens)),
          "inputTokens",
          ViolationCode.Inconsistent,
          "inputTokens must be the attempts' sum when every attempt reports it, otherwise null"
        )
        c.check(
          r.outputTokens == expectedTotal(r.modelAttempts.map(_.outputTokens)),
          "outputTokens",
          ViolationCode.Inconsistent,
          "outputTokens must be the attempts' sum when every attempt reports it, otherwise null"
        )
        r.inputTokenEstimate.foreach(n => c.nonNegative("inputTokenEstimate", n.toLong))

        // Timing.
        c.nonNegative("latencyMs", r.latencyMs)
        r.stageTimings.zipWithIndex.foreach { case (t, i) =>
          c.check(
            isStageName(t.stage),
            s"stageTimings[$i].stage",
            ViolationCode.InvalidValue,
            "stage names match [a-z][a-z0-9-]{0,63}"
          )
          c.nonNegative(s"stageTimings[$i].millis", t.millis)
        }
        if (r.stageTimings.forall(_.millis >= 0))
          c.check(
            r.stageTimings.map(_.millis).sum <= r.latencyMs,
            "stageTimings",
            ViolationCode.Inconsistent,
            "stage timings sum to more than latencyMs"
          )

        // Verification and answer.
        r.verification.zipWithIndex.foreach { case (v, i) =>
          c.id(s"verification[$i].claimId", v.claimId, ClaimId.isValid, "claim")
        }
        c.distinct("verification.claimId", r.verification.map(_.claimId))
        c.check(
          r.abstained || r.verification.nonEmpty,
          "verification",
          ViolationCode.EmptyField,
          "a non-abstaining answer has at least one verified claim record"
        )
        c.check(
          ContentHash.isValid(r.answerHash),
          "answerHash",
          ViolationCode.MissingProvenance,
          "answer hash must be sha256:<64 lowercase hex>"
        )

        // Issues.
        r.issues.zipWithIndex.foreach { case (is, i) =>
          val p = s"issues[$i]"
          c.check(
            isStageName(is.stage),
            s"$p.stage",
            ViolationCode.InvalidValue,
            "stage names match [a-z][a-z0-9-]{0,63}"
          )
          c.check(
            isIssueCode(is.code),
            s"$p.code",
            ViolationCode.InvalidValue,
            "issue codes match [A-Z][A-Z0-9_]{0,63}"
          )
          c.nonBlank(s"$p.message", is.message)
          c.check(
            codePoints(is.message) <= MaxIssueMessageCodePoints,
            s"$p.message",
            ViolationCode.BoundExceeded,
            s"message exceeds $MaxIssueMessageCodePoints code points"
          )
          c.check(
            !hasControl(is.message),
            s"$p.message",
            ViolationCode.InvalidValue,
            "message must be one line without control characters"
          )
        }

        c.check(
          isRecordedAt(r.recordedAt),
          "recordedAt",
          ViolationCode.InvalidValue,
          "recordedAt must be a UTC ISO-8601 instant YYYY-MM-DDTHH:MM:SS[.fraction]Z"
        )
      }
    }

  /**
   * Whether `r` was recorded for `principalId`: true exactly when `principalId` is a well-formed
   * PrincipalId and equals the record's `principalId`. A query-audit-v1 record (no principal) is
   * recorded for nobody. This is the authorization rule for reading a query's audit (explain): a
   * caller for whom it is false is answered as if no audit existed.
   */
  def isRecordedFor(r: QueryAuditRecord, principalId: String): Boolean =
    r != null && PrincipalId.isValid(principalId) &&
      Option(r.principalId).flatten.contains(principalId)

  /**
   * [[isRecordedFor]] as violations, for a producer comparing a stored record with the principal of
   * its own run (for example a repeated query finding an audit already stored under its query ID).
   * Empty when the record was recorded for `principalId`; otherwise one violation at `principalId`:
   * MISSING_PROVENANCE when either side has no well-formed principal, ID_MISMATCH when they differ.
   */
  def checkPrincipal(r: QueryAuditRecord, principalId: String): Vector[Violation] = {
    val c = new Checks
    val recorded = Option(r).flatMap(x => Option(x.principalId)).flatten
    recorded.filter(PrincipalId.isValid) match {
      case Some(p) if PrincipalId.isValid(principalId) =>
        c.check(
          p == principalId,
          PrincipalIdKey,
          ViolationCode.IdMismatch,
          "the audit was recorded for another principal"
        )
      case _ =>
        c.fail(
          PrincipalIdKey,
          ViolationCode.MissingProvenance,
          "the audit or the caller has no well-formed principal ID"
        )
    }
    c.result
  }

  /**
   * The violations that stop `r` from being persisted: the validator's, plus
   * UNSUPPORTED_SCHEMA_VERSION at `schemaVersion` for a legacy query-audit-v1 record. Legacy
   * query-audit-v1 records stay readable but are never written, so every newly stored audit names
   * its principal.
   */
  def checkForWrite(r: QueryAuditRecord): Vector[Violation] = {
    val vs = validator.validate(r)
    // Any other unsupported version is already reported by the validator.
    if (r == null || r.schemaVersion != LegacySchemaVersionV1) vs
    else
      vs :+ Violation(
        "schemaVersion",
        ViolationCode.UnsupportedSchemaVersion,
        s"only $SchemaVersion records are written; '${r.schemaVersion}' is read only"
      )
  }

  /**
   * Cross-record consistency of an audit record with what the workflow persisted for the same
   * query. Paths are prefixed `plan.`, `bundle.` or `answer.`; codes are ID_MISMATCH (for IDs and
   * hashes) or INCONSISTENT. Pass `plan = None` when no plan was produced (then `operations` must
   * be empty).
   *   - plan: same queryId, questionHash, plannerVersion, and operations (same order); the plan's
   *     modelId, when set, is one of `modelIds`.
   *   - bundle: same bundleId, queryId, graphRunId; graph and semantic evidence IDs equal to the
   *     bundle's lists (same order); resolvedResearcherIds the same set.
   *   - answer: same queryId, answerHash, abstained, evidenceBundleId, graphRunId, plannerVersion,
   *     promptVersions and modelIds (same order); answer evidence IDs the same set as graph plus
   *     semantic IDs; `verification` equals the answer's claims as (claimId, status), in order.
   */
  def checkAgainst(
      r: QueryAuditRecord,
      plan: Option[QueryPlan],
      bundle: EvidenceBundle,
      answer: AnswerResponse
  ): Vector[Violation] = {
    val c = new Checks
    def same[A](path: String, code: String, audit: A, other: A): Unit =
      c.check(audit == other, path, code, s"audit value differs from the persisted $path")
    plan match {
      case Some(p) =>
        same("plan.queryId", ViolationCode.IdMismatch, r.queryId, p.queryId)
        same("plan.questionHash", ViolationCode.IdMismatch, r.questionHash, p.questionHash)
        same("plan.plannerVersion", ViolationCode.Inconsistent, r.plannerVersion, p.plannerVersion)
        same("plan.operations", ViolationCode.Inconsistent, r.operations, p.operations)
        p.modelId.foreach { m =>
          c.check(
            r.modelIds.contains(m),
            "plan.modelId",
            ViolationCode.Inconsistent,
            "a model-produced plan's model must be listed in modelIds"
          )
        }
      case None =>
        c.check(
          r.operations.isEmpty,
          "plan.operations",
          ViolationCode.Inconsistent,
          "operations recorded but no plan was persisted"
        )
    }
    same("bundle.bundleId", ViolationCode.IdMismatch, r.evidenceBundleId, bundle.bundleId)
    same("bundle.queryId", ViolationCode.IdMismatch, r.queryId, bundle.queryId)
    same("bundle.graphRunId", ViolationCode.IdMismatch, r.graphRunId, bundle.graphRunId)
    same(
      "bundle.graphEvidence",
      ViolationCode.Inconsistent,
      r.graphEvidenceIds,
      bundle.graphEvidence.map(_.evidenceId)
    )
    same(
      "bundle.semanticContext",
      ViolationCode.Inconsistent,
      r.semanticEvidenceIds,
      bundle.semanticContext.map(_.evidenceId)
    )
    same(
      "bundle.resolvedResearcherIds",
      ViolationCode.Inconsistent,
      r.resolvedResearcherIds.toSet,
      bundle.resolvedResearcherIds.toSet
    )
    if (answer.provenance == null)
      c.fail("answer.provenance", ViolationCode.MissingProvenance, "provenance is missing")
    else {
      val ap = answer.provenance
      same("answer.queryId", ViolationCode.IdMismatch, r.queryId, answer.queryId)
      same("answer.answerHash", ViolationCode.IdMismatch, r.answerHash, ap.answerHash)
      same("answer.abstained", ViolationCode.Inconsistent, r.abstained, answer.abstained)
      same(
        "answer.evidenceBundleId",
        ViolationCode.IdMismatch,
        r.evidenceBundleId,
        answer.evidenceBundleId
      )
      same("answer.graphRunId", ViolationCode.IdMismatch, r.graphRunId, ap.graphRunId)
      same("answer.plannerVersion", ViolationCode.Inconsistent, r.plannerVersion, ap.plannerVersion)
      same("answer.promptVersions", ViolationCode.Inconsistent, r.promptVersions, ap.promptVersions)
      same("answer.modelIds", ViolationCode.Inconsistent, r.modelIds, ap.modelIds)
      same(
        "answer.evidenceIds",
        ViolationCode.Inconsistent,
        (r.graphEvidenceIds ++ r.semanticEvidenceIds).toSet,
        answer.evidenceIds.toSet
      )
      same(
        "answer.claims",
        ViolationCode.Inconsistent,
        r.verification,
        answer.claims.map(cl => ClaimVerification(cl.claimId, cl.verificationStatus))
      )
    }
    c.result
  }
}
