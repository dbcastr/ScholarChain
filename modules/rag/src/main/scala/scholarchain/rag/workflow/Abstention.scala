package scholarchain.rag.workflow

import scholarchain.core.model.StageIssue

/**
 * Machine-readable abstention reasons (`abstention-reason-v1`). Every abstaining [[WorkflowResult]]
 * carries exactly one [[Abstention]] with one of these codes; an answer that does not abstain
 * carries none.
 *   - PLAN_REFUSED: the planner refused the question (query-planner).
 *   - UNPARSED_RESEARCHER_NAME: a person reference was not read as a name (query-planner).
 *   - IDENTITY_UNRESOLVED: a named researcher is ambiguous, below the threshold or not found
 *     (researcher-resolver).
 *   - NO_EVIDENCE: no graph evidence for a graph question, or no evidence at all
 *     (evidence-builder).
 *   - DEADLINE_EXCEEDED: the workflow deadline passed before or during synthesis.
 *   - CONTEXT_BUDGET_EXCEEDED: the prompt does not fit `maxInputTokens`; no model was called.
 *   - OUTPUT_TRUNCATED: the last model reply stopped at `max_tokens`.
 *   - OUTPUT_BUDGET_EXCEEDED: the last model reply used more than `maxOutputTokens`.
 *   - OUTPUT_INVALID: the last model reply was not one schema-valid, decodable JSON object.
 *   - MODEL_TRANSIENT, MODEL_PERMANENT: the last model call failed (throttling, timeout, 5xx; or
 *     validation, access, unknown model).
 *   - MODEL_ABSTAINED: the model's own output abstained.
 *   - NO_VERIFIED_CLAIM: no claim was VERIFIED or PARTIALLY_SUPPORTED (claim-verification).
 *   - VERIFICATION_FAILED: claim verification or the answer policy raised (claim-verification).
 * For the model codes the code is that of the last attempt; `retriesStoppedByDeadline` says that
 * the deadline (passed, or too close for another attempt of the same latency) stopped retries.
 */
object AbstentionReason {
  val Version = "abstention-reason-v1"

  val PlanRefused = "PLAN_REFUSED"
  val UnparsedResearcherName = "UNPARSED_RESEARCHER_NAME"
  val IdentityUnresolved = "IDENTITY_UNRESOLVED"
  val NoEvidence = "NO_EVIDENCE"
  val DeadlineExceeded = "DEADLINE_EXCEEDED"
  val ContextBudgetExceeded = "CONTEXT_BUDGET_EXCEEDED"
  val OutputTruncated = "OUTPUT_TRUNCATED"
  val OutputBudgetExceeded = "OUTPUT_BUDGET_EXCEEDED"
  val OutputInvalid = "OUTPUT_INVALID"
  val ModelTransient = "MODEL_TRANSIENT"
  val ModelPermanent = "MODEL_PERMANENT"
  val ModelAbstained = "MODEL_ABSTAINED"
  val NoVerifiedClaim = "NO_VERIFIED_CLAIM"
  val VerificationFailed = "VERIFICATION_FAILED"

  val values: Vector[String] = Vector(
    PlanRefused,
    UnparsedResearcherName,
    IdentityUnresolved,
    NoEvidence,
    DeadlineExceeded,
    ContextBudgetExceeded,
    OutputTruncated,
    OutputBudgetExceeded,
    OutputInvalid,
    ModelTransient,
    ModelPermanent,
    ModelAbstained,
    NoVerifiedClaim,
    VerificationFailed
  )

  /** The code of a rejected reply's violations (the first violation decides). */
  def ofViolations(errs: Vector[String]): String = errs.headOption match {
    case Some(e) if e.startsWith(OutputTruncated) => OutputTruncated
    case Some(e) if e.startsWith(OutputBudgetExceeded) => OutputBudgetExceeded
    case _ => OutputInvalid
  }

  /**
   * A model stop reason reduced to a safe token: lower-case letters and `_` only, at most 40
   * characters (Converse reports values such as `end_turn` and `max_tokens`); anything else is
   * dropped.
   */
  def safeStopReason(raw: Option[String]): Option[String] =
    raw.map(_.trim).filter(s =>
      s.nonEmpty && s.length <= 40 && s.forall(c =>
        (c >= 'a' && c <= 'z') || c == '_'
      )
    )
}

/**
 * Why a workflow run abstained, without any question text, evidence content, model text or personal
 * data: the [[AbstentionReason]] code, the workflow stage that decided it, and for model reasons
 * the number of model attempts, the last attempt's stop reason and reported output tokens, the
 * output cap, whether the deadline stopped retries, and, when the last reply was rejected for its
 * outer shape (`NOT_A_JSON_OBJECT`), that reply's [[ReplyShape]] class, and when it was rejected by
 * the output schema or the decoder, its violation codes (`violations`,
 * [[OutputViolations.contentCodes]]: codes and JSON paths only, never values). Services log these
 * fields ([[Abstention.logFields]]) together with the query ID; the audit record carries them as
 * one stage issue ([[Abstention.issue]]), and the violation codes also as the OUTPUT_VIOLATIONS
 * issue of each rejected attempt.
 */
final case class Abstention(
    code: String,
    stage: String,
    modelAttempts: Int,
    stopReason: Option[String],
    outputTokens: Option[Int],
    maxOutputTokens: Option[Int],
    retriesStoppedByDeadline: Boolean,
    replyShape: Option[String] = None,
    violations: Vector[String] = Vector.empty
) {

  /**
   * The fields a log line may carry, in a fixed order (no free text). `replyShape` follows the
   * seven fixed fields only when the last reply was rejected for its outer shape (a [[ReplyShape]]
   * code; any other value is never logged); `outputViolations` follows when the last reply was
   * rejected by the schema or the decoder (its safe violation codes, comma-separated, at most
   * [[Abstention.MaxLoggedViolations]]; a value that is not a safe code is never logged).
   */
  def logFields: Vector[(String, String)] = Vector(
    "abstentionReason" -> code,
    "abstentionStage" -> stage,
    "modelAttempts" -> modelAttempts.toString,
    "modelStopReason" -> stopReason.getOrElse("none"),
    "outputTokens" -> outputTokens.map(_.toString).getOrElse("unknown"),
    "maxOutputTokens" -> maxOutputTokens.map(_.toString).getOrElse("none"),
    "retriesStoppedByDeadline" -> retriesStoppedByDeadline.toString
  ) ++ safeShape.map("replyShape" -> _).toVector ++
    Option.when(safeViolations.nonEmpty)("outputViolations" -> safeViolations.mkString(","))
      .toVector

  private def safeShape: Option[String] = replyShape.filter(ReplyShape.values.contains)

  private def safeViolations: Vector[String] =
    violations.filter(OutputViolations.isSafeCode).take(Abstention.MaxLoggedViolations)

  /** The audit issue of this abstention (stage, code, and the numeric fields as its message). */
  def issue: StageIssue =
    Issues.of(
      stage,
      code,
      s"abstained ($code): model attempts $modelAttempts, last stop reason " +
        s"${stopReason.getOrElse("none")}, last output tokens " +
        s"${outputTokens.map(_.toString).getOrElse("unknown")} of " +
        s"${maxOutputTokens.map(_.toString).getOrElse("none")}, retries stopped by deadline " +
        retriesStoppedByDeadline + safeShape.map(s => s", last reply shape $s").getOrElse("") +
        Option.when(safeViolations.nonEmpty)(
          s", ${safeViolations.size} output violation kind(s) (see ${OutputViolations.Issue})"
        ).getOrElse("")
    )
}

object Abstention {

  /** At most this many violation codes are logged (the distinct kinds of one reply). */
  val MaxLoggedViolations: Int = OutputViolations.MaxKinds

  /** An abstention decided without a model call. */
  def withoutModel(code: String, stage: String): Abstention =
    Abstention(code, stage, 0, None, None, None, retriesStoppedByDeadline = false)
}
