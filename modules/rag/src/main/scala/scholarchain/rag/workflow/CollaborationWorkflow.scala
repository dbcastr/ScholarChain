package scholarchain.rag.workflow

import java.util.concurrent.atomic.AtomicLong

import scala.util.control.NonFatal

import scholarchain.core.ids.{
  ContentHash, EvidenceBundleId, IdOrdering, NameKey, PrincipalId, QueryId
}
import scholarchain.core.model.{
  AnswerResponse, ClaimVerification, EvidenceBundle, IdentityOutcome, ModelAttempt,
  QueryAuditRecord, QueryOperation, QueryPlan, StageIssue, StageTiming
}
import scholarchain.core.validation.Validator
import scholarchain.rag.context.SemanticContextRetriever
import scholarchain.rag.embedding.{EmbeddingModelVersion, QueryEmbedder}
import scholarchain.storage.StorageComponents
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  EvidenceBundleRepository, QueryAuditRepository, QuerySessionRepository, ResearcherNameIndex,
  WriteOutcome
}
import scholarchain.storage.embedding.EmbedFailure
import scholarchain.storage.loaders.MetricsReader
import scholarchain.storage.neptune.{CypherExecutor, GraphReader}

/**
 * What the audit stage wrote, each with its outcome (CREATED or UNCHANGED): the plan (none for a
 * refused question), the evidence bundle, the answer, and the `query-audit-v2` record. The write
 * order is plan, bundle, audit, answer (see [[CollaborationWorkflow]]).
 */
final case class AuditWrites(
    plan: Option[WriteOutcome],
    bundle: WriteOutcome,
    answer: WriteOutcome,
    audit: WriteOutcome
)

/**
 * One workflow run: the plan, identities, evidence, the answer, the claim verdicts, the audit
 * record and its writes. `abstention` is set exactly when `answer.abstained` holds: the
 * machine-readable reason ([[AbstentionReason]], `abstention-reason-v1`), which the audit record
 * also carries as a stage issue with the same code.
 */
final case class WorkflowResult(
    planned: Option[PlannedQuery],
    resolution: ResolutionReport,
    bundle: EvidenceBundle,
    graphBlock: Option[GraphEvidenceBlock],
    semanticBlock: Option[scholarchain.rag.context.SemanticContextBlock],
    answer: AnswerResponse,
    verdicts: Vector[ClaimVerdict],
    audit: QueryAuditRecord,
    writes: AuditWrites,
    abstention: Option[Abstention] = None
)

sealed abstract class WorkflowError(val code: String) extends Product with Serializable {
  def message: String
}
object WorkflowError {
  final case class InvalidRequest(message: String) extends WorkflowError("INVALID_REQUEST")

  /** The answer was computed but could not be audited, so it is not returned (fail closed). */
  final case class AuditFailed(message: String) extends WorkflowError("AUDIT_FAILED")

  /**
   * The audit landed but the answer could not be stored. Nothing is servable for the query yet; a
   * retry that computes the same answer completes it.
   */
  final case class AnswerWriteFailed(message: String) extends WorkflowError("ANSWER_WRITE_FAILED")
  final case class Internal(message: String) extends WorkflowError("INTERNAL")
}

/** Why a stored answer is not servable. */
final case class NotServable(code: String, message: String)

/**
 * The audit ports of storage the workflow writes through: the QuerySession plan and answer records,
 * the EvidenceBundle table's bundles, and its immutable query audits (EB4).
 */
final case class AuditPorts(
    sessions: QuerySessionRepository,
    bundles: EvidenceBundleRepository,
    audits: QueryAuditRepository
)

/**
 * The runtime collaboration-analysis workflow (`collaboration-workflow-v1`), the library entry
 * point Phase 10 services compose. One call answers one question:
 *
 *   1. QueryPlannerAgent: question -> typed, allowlisted QueryPlan (no model, no query text).
 *   2. ResearcherResolverAgent: names and IDs -> canonical researcher IDs; any unresolved name
 *      (ambiguous, low confidence, not found) ends in an abstaining answer listing candidates.
 *   3. CollaborationMetricsAgent, 4. PathFinderAgent, 5. CommunityAnalystAgent: deterministic graph
 *      and metric evidence through storage's parameterized, bounded reads.
 *   6. SemanticContextAgent: descriptive context from S3 Vectors (never proof of a graph fact).
 *   7. EvidenceBuilderAgent: the bounded EvidenceBundle, graph and semantic evidence separate.
 *   8. AnswerSynthesisAgent: schema-validated structured output within the retry bound.
 *   9. ClaimVerificationAgent: every claim checked against the bundle; the answer policy removes,
 *      weakens or labels what is not verified.
 *   10. Audit: the plan and the bundle, then the `core` QueryAuditRecord (`query-audit-v2`, naming
 *       the authenticated principal that submitted the query) through
 *       `QueryAuditRepository.putChecked` (validated and checked against the plan, bundle and
 *       answer before an immutable write), and only then the answer. The audit is the commit
 *       record: it names the answer hash, so it is the audit intent written before the answer.
 *       - An audit write failure leaves no answer stored, so nothing unaudited is ever servable,
 *         and a retry (even with different model output) starts clean: the audit was never written.
 *       - An answer write failure after the audit returns ANSWER_WRITE_FAILED; a retry that
 *         computes the same answer finds the stored audit consistent and stores the answer. A retry
 *         that computes a different answer cannot complete under that query ID (the audit is
 *         immutable) and fails closed with AUDIT_FAILED; nothing is servable for it.
 *       - [[CollaborationWorkflow.servableAnswer]] serves a stored answer only together with its
 *         consistent audit.
 *
 * Durations come from the monotonic clock ([[StageClock]]): stage timings are non-negative and sum
 * to at most `latencyMs`; `recordedAt` is the wall-clock instant of the audit. Issue messages are
 * sanitized and bounded ([[Issues]]).
 *
 * The workflow fails closed: a refused plan, unresolved identity, missing evidence, exceeded budget
 * or deadline (`operations.synchronousDeadlineMs`), invalid model output after the bounded retries,
 * or an unexpected exception inside claim verification or the answer policy (VERIFICATION_FAILED)
 * yields an abstaining answer that is audited like any other; any audit write failure yields an
 * error and no answer. A repeated identical query (same query ID, question and evidence) is
 * idempotent: its plan, bundle and answer are unchanged, and the stored audit record of the first
 * run, re-checked against them, is returned.
 */
final class CollaborationWorkflow private[workflow] (
    cfg: WorkflowConfig,
    graph: GraphReader,
    metrics: MetricsReader,
    directory: ResearcherDirectory,
    semantic: Option[SemanticContextAgent],
    model: ModelClient,
    audit: AuditPorts,
    clock: WorkflowClock,
    verifier: (EvidenceBundle, Vector[SynthClaim]) => Vector[ClaimVerdict]
) {

  /** The workflow with the claim verifier `claim-verification-v1` ([[ClaimVerifier.verify]]). */
  def this(
      cfg: WorkflowConfig,
      graph: GraphReader,
      metrics: MetricsReader,
      directory: ResearcherDirectory,
      semantic: Option[SemanticContextAgent],
      model: ModelClient,
      audit: AuditPorts,
      clock: WorkflowClock
  ) = this(cfg, graph, metrics, directory, semantic, model, audit, clock, ClaimVerifier.verify)

  val Version = "collaboration-workflow-v1"
  private val planner = new QueryPlanner(cfg)
  private val resolver = new ResearcherResolver(directory, graph, cfg)
  private val access = new GraphAccess(graph, metrics, cfg)
  private val metricsAgent = new CollaborationMetricsAgent(access, cfg)
  private val pathAgent = new PathFinderAgent(access, cfg)
  private val communityAgent = new CommunityAnalystAgent(access, cfg)

  /**
   * The one bound on concurrent model invocations of this workflow
   * (`operations.maxConcurrentLlmCalls`, [[ModelCallLimiter]]). Services compose one workflow per
   * process, so it is the per-process bound; every model call of every run passes through it
   * ([[StructuredCaller]]).
   */
  val modelCallLimiter: ModelCallLimiter = new ModelCallLimiter(cfg.maxConcurrentModelCalls)
  private val synthesis =
    new AnswerSynthesisAgent(new StructuredCaller(model, clock, modelCallLimiter), cfg)

  def stageVersions: Vector[String] = Vector(
    Version,
    QueryPlanner.PlannerVersion,
    resolver.Version,
    metricsAgent.Stage,
    pathAgent.Stage,
    communityAgent.Stage,
    SemanticContextAgent.Version,
    SemanticContextAgent.QueryPlanVersion,
    scholarchain.rag.context.SemanticContextBuilder.SelectionVersion,
    EvidenceBuilder.Version,
    Prompts.AnswerSynthesis.id,
    AnswerSynthesisAgent.OutputSizeVersion,
    OutputAliases.Version,
    OutputViolations.Version,
    ModelCallLimiter.Version,
    CopiedExample.Version,
    AbstentionReason.Version,
    ClaimVerifier.Version,
    ClaimText.Version,
    AnswerPolicy.Version,
    Facts.Version,
    NameKey.Version,
    TitleKey.Version
  )

  private val listenerFailures = new AtomicLong(0L)

  /**
   * How many times a [[StageListener]] threw a non-fatal exception on this workflow instance, over
   * all runs. Only the count is kept: the exception and its message are discarded, so nothing a
   * listener raises reaches the result, the audit record or a log.
   */
  def stageListenerFailures: Long = listenerFailures.get()

  private final class Run(
      queryId: String,
      question: String,
      principalId: String,
      progress: StageListener
  ) {
    val stages = new StageClock(clock)
    val issues = scala.collection.mutable.ArrayBuffer.empty[StageIssue]

    /**
     * Ends `stage` and reports it with the duration just recorded. The listener runs after the
     * timing is recorded, and its exceptions are counted and dropped.
     */
    def mark(stage: String): Unit = {
      stages.mark(stage)
      val (name, millis) = stages.timings.last
      try progress.stageCompleted(name, millis)
      catch { case NonFatal(_) => listenerFailures.incrementAndGet(); () }
    }
    def overDeadline: Boolean = stages.elapsedMillis > cfg.deadlineMs
    def deadlineIssue(stage: String): StageIssue =
      Issues.of(
        stage,
        "DEADLINE_EXCEEDED",
        s"the workflow deadline of ${cfg.deadlineMs} ms passed"
      )
    val qid: String = queryId
    val text: String = question
    val principal: String = principalId
  }

  /** Answers `question` under `queryId` for `principalId`, reporting no progress. */
  def run(
      queryId: String,
      question: String,
      principalId: String
  ): Either[WorkflowError, WorkflowResult] =
    run(queryId, question, principalId, StageListener.NoOp)

  /**
   * Answers `question` under `queryId` for the authenticated principal `principalId` and reports
   * each completed stage to `progress` synchronously, in order (see [[StageListener]]).
   *   - The principal is recorded in the query audit (`query-audit-v2`). A malformed principal
   *     (core `PrincipalId`), like a malformed query ID, a null question or a null listener, is an
   *     INVALID_REQUEST: nothing is written and no stage is reported.
   *   - A query ID whose stored audit names another principal is never served: the run fails closed
   *     with AUDIT_FAILED and returns neither that audit nor its answer.
   *   - The listener never changes the outcome: the result is the same as from
   *     `run(queryId, question, principalId)`.
   */
  def run(
      queryId: String,
      question: String,
      principalId: String,
      progress: StageListener
  ): Either[WorkflowError, WorkflowResult] =
    if (!QueryId.isValid(queryId)) Left(WorkflowError.InvalidRequest("malformed query ID"))
    else if (!PrincipalId.isValid(principalId))
      Left(WorkflowError.InvalidRequest("malformed principal ID"))
    else if (question == null) Left(WorkflowError.InvalidRequest("no question"))
    else if (progress == null) Left(WorkflowError.InvalidRequest("no progress listener"))
    else {
      val r = new Run(queryId, question, principalId, progress)
      planner.plan(queryId, question) match {
        case Left(refusal) =>
          r.mark("query-planner")
          emptyBundle(queryId).flatMap { b =>
            val answer = AnswerPolicy.abstain(
              queryId,
              b,
              QueryPlanner.PlannerVersion,
              Vector(s"The question could not be planned (${refusal.code}): ${refusal.message}"),
              Vector.empty,
              Vector.empty
            )
            persist(
              r,
              None,
              ResolutionReport(Vector.empty),
              BuiltOrEmpty(b, None, Vector.empty),
              answer,
              Vector.empty,
              None,
              ContentHash.ofText(question),
              Some(Abstention.withoutModel(AbstentionReason.PlanRefused, "query-planner"))
            )
          }
        case Right(pq) if pq.unparsedNames.nonEmpty => unparsed(r, pq)
        case Right(pq) => afterPlan(r, pq)
      }
    }

  private final case class BuiltOrEmpty(
      bundle: EvidenceBundle,
      graphBlock: Option[GraphEvidenceBlock],
      omitted: Vector[String],
      semanticBlock: Option[scholarchain.rag.context.SemanticContextBlock] = None
  )

  private def emptyBundle(queryId: String): Either[WorkflowError, EvidenceBundle] =
    EvidenceBundleId.of(queryId, Vector.empty).left.map(WorkflowError.Internal(_)).map(id =>
      EvidenceBundle(
        EvidenceBundle.SchemaVersion,
        id,
        queryId,
        cfg.binding.graphRunId,
        EvidenceBuilder.Version,
        Vector.empty,
        Vector.empty,
        Vector.empty
      )
    )

  private def build(
      r: Run,
      resolved: Vector[String],
      facts: Vector[SourcedFact],
      sem: SemanticFindings
  ): Either[WorkflowError, BuiltEvidence] =
    EvidenceBuilder.build(r.qid, cfg, resolved, facts, sem.block, sem.items)
      .left.map(WorkflowError.Internal(_))

  /**
   * The question refers to a person the planner could not read: abstain before any lookup, so no
   * identity is ever chosen by vector similarity.
   */
  private def unparsed(r: Run, pq: PlannedQuery): Either[WorkflowError, WorkflowResult] = {
    r.mark("query-planner")
    r.issues += Issues.of(
      QueryPlanner.PlannerVersion,
      "UNPARSED_RESEARCHER_NAME",
      s"person references not read as a researcher name: ${pq.unparsedNames.mkString(", ")}"
    )
    emptyBundle(r.qid).flatMap { b =>
      val answer = AnswerPolicy.abstain(
        r.qid,
        b,
        pq.plan.plannerVersion,
        pq.unparsedNames.map(n =>
          s"The question refers to a researcher the planner could not read ('$n'). Give the " +
            "full name (two to four words, any letter case, or in double quotes) or a researcher ID."
        ),
        Vector.empty,
        Vector.empty
      )
      persist(
        r,
        Some(pq),
        ResolutionReport(Vector.empty),
        BuiltOrEmpty(b, None, Vector.empty),
        answer,
        Vector.empty,
        None,
        pq.plan.questionHash,
        Some(
          Abstention.withoutModel(AbstentionReason.UnparsedResearcherName, "query-planner")
        )
      )
    }
  }

  private def afterPlan(r: Run, pq: PlannedQuery): Either[WorkflowError, WorkflowResult] = {
    r.mark("query-planner")
    val plan = pq.plan
    val resolution = resolver.resolve(plan)
    r.mark("researcher-resolver")
    val identityFacts = resolution.resolutions.flatMap(_.sourcedFacts)
    val noSemantic = SemanticFindings(None, Vector.empty, Vector.empty, Vector.empty)
    if (!resolution.allResolved) {
      val reasons = AnswerPolicy.identityReasons(resolution)
      build(r, resolution.resolvedIds, identityFacts, noSemantic).flatMap { built =>
        r.mark("evidence-builder")
        val answer = AnswerPolicy.abstain(
          r.qid,
          built.bundle,
          plan.plannerVersion,
          reasons,
          Vector.empty,
          Vector.empty
        )
        persist(
          r,
          Some(pq),
          resolution,
          BuiltOrEmpty(
            built.bundle,
            Some(built.graphBlock),
            built.omittedGraphEvidenceIds
          ),
          answer,
          Vector.empty,
          None,
          plan.questionHash,
          Some(
            Abstention.withoutModel(AbstentionReason.IdentityUnresolved, "researcher-resolver")
          )
        )
      }
    } else {
      val resolved = resolution.resolvedIds
      val m = metricsAgent.run(pq, resolved)
      r.mark("collaboration-metrics")
      val p = pathAgent.run(pq, resolved)
      r.mark("path-finder")
      val metricFacts = (m.facts ++ p.facts).map(_.fact).collect { case x: MetricFact => x }
      val c = communityAgent.run(pq, resolved, metricFacts)
      r.mark("community-analyst")
      val graphFindings = m ++ p ++ c
      r.issues ++= graphFindings.issues
      val sem =
        if (r.overDeadline) noSemantic
        else semantic.map(_.run(r.text, pq, resolved)).getOrElse(
          noSemantic.copy(issues =
            Vector(Issues.of(
              SemanticContextAgent.Version,
              "SEMANTIC_DISABLED",
              "no semantic context is configured"
            ))
          )
        )
      r.mark("semantic-context")
      r.issues ++= sem.issues
      build(r, resolved, identityFacts ++ graphFindings.facts, sem).flatMap { built =>
        r.mark("evidence-builder")
        val bundle = built.bundle
        val graphOps = plan.operations.exists(o =>
          o != QueryOperation.SemanticExplanation && o != QueryOperation.TopicFilter &&
            o != QueryOperation.InstitutionFilter
        )
        val hasGraph = bundle.graphEvidence.exists(_.evidenceType !=
          scholarchain.core.model.EvidenceType.IdentityResolution)
        val empty = BuiltOrEmpty(
          bundle,
          Some(built.graphBlock),
          built.omittedGraphEvidenceIds,
          built.semanticBlock
        )
        def stop(code: String, reasons: Vector[String]) =
          persist(
            r,
            Some(pq),
            resolution,
            empty,
            AnswerPolicy.abstain(
              r.qid,
              bundle,
              plan.plannerVersion,
              reasons,
              Vector.empty,
              Vector.empty
            ),
            Vector.empty,
            None,
            plan.questionHash,
            Some(Abstention.withoutModel(code, "evidence-builder"))
          )
        val issueText = r.issues.toVector.map(i => s"${i.code}: ${i.message}")
        if (r.overDeadline) {
          r.issues += r.deadlineIssue("evidence-builder")
          stop(
            AbstentionReason.DeadlineExceeded,
            Vector(s"The workflow deadline of ${cfg.deadlineMs} ms passed before synthesis.")
          )
        } else if (graphOps && !hasGraph)
          stop(
            AbstentionReason.NoEvidence,
            "No deterministic graph evidence answers this question." +: issueText
          )
        else if (!graphOps && bundle.semanticContext.isEmpty && !hasGraph)
          stop(
            AbstentionReason.NoEvidence,
            "No evidence (graph or semantic) was found for this question." +: issueText
          )
        else synthesize(r, pq, resolution, built, issueText)
      }
    }
  }

  private def synthesize(
      r: Run,
      pq: PlannedQuery,
      resolution: ResolutionReport,
      built: BuiltEvidence,
      issueText: Vector[String]
  ): Either[WorkflowError, WorkflowResult] = {
    val plan = pq.plan
    val bundle = built.bundle
    val names = Facts.names(EvidenceBuilder.facts(bundle).values.toVector)
    val empty = BuiltOrEmpty(
      bundle,
      Some(built.graphBlock),
      built.omittedGraphEvidenceIds,
      built.semanticBlock
    )
    val outcome = synthesis.synthesize(
      r.text,
      pq,
      names,
      resolution.resolvedIds,
      built,
      r.issues.toVector,
      () => r.overDeadline,
      () => Some(cfg.deadlineMs - r.stages.elapsedMillis)
    )
    r.mark("answer-synthesis")
    recordReplyShapes(r, outcome.fold(_.replyShapes, _.replyShapes))
    recordAliasRewrites(r, outcome.fold(_.aliasRewrites, _.aliasRewrites))
    recordRejections(r, outcome.fold(_.rejections, _.rejections))
    outcome match {
      case Left(f) =>
        val answer = AnswerPolicy.abstain(
          r.qid,
          bundle,
          plan.plannerVersion,
          Vector(
            s"Answer synthesis failed closed (${f.code}): " +
              f.message.take(CollaborationWorkflow.MaxSynthesisFailureChars)
          ),
          f.promptVersions,
          modelIdsOf(f.attempts)
        )
        persist(
          r,
          Some(pq),
          resolution,
          empty,
          answer,
          Vector.empty,
          Some((f.attempts, None)),
          plan.questionHash,
          Some(f.abstention)
        )
      case Right(s) if r.overDeadline =>
        r.issues += r.deadlineIssue("answer-synthesis")
        val answer = AnswerPolicy.abstain(
          r.qid,
          bundle,
          plan.plannerVersion,
          Vector(s"The workflow deadline of ${cfg.deadlineMs} ms passed during synthesis."),
          s.promptVersions,
          modelIdsOf(s.attempts)
        )
        persist(
          r,
          Some(pq),
          resolution,
          empty,
          answer,
          Vector.empty,
          Some((s.attempts, Some(s.inputTokenEstimate))),
          plan.questionHash,
          Some(modelAbstention(AbstentionReason.DeadlineExceeded, AnswerSynthesisAgent.Stage, s))
        )
      case Right(s) =>
        val omittedNote =
          if (built.omittedGraphEvidenceIds.isEmpty) Vector.empty
          else Vector(
            s"${built.omittedGraphEvidenceIds.size} graph evidence items were left out by the evidence budget"
          )
        // Gap notes that must never be cut by the note bound come first (including the
        // completeness gaps: measures and rankings that are lower bounds or not exact).
        val (gaps, other) = issueText.filter(t => importantIssue(t)).partition(t =>
          t.startsWith(CommunityAnalystAgent.RecordsUnavailable + ":") ||
            t.startsWith("COMMUNITY_VIEW_PARTIAL:") ||
            t.startsWith(GraphAccess.MeasuresIncomplete + ":") ||
            t.startsWith(GraphAccess.RankingIncomplete + ":") ||
            t.startsWith(GraphAccess.SeparationIncomplete + ":")
        )
        // The verifier stage fails closed: an unexpected exception in claim verification or the
        // answer policy never escapes `run`; it becomes an audited abstention (VERIFICATION_FAILED)
        // that shows no claim.
        // A claim that copies the prompt's placeholder example is dropped before verification and
        // never shown (example-guard-v1); only its count is audited.
        val (output, copied) = CopiedExample.drop(s.output)
        if (copied > 0)
          r.issues += Issues.of(
            AnswerSynthesisAgent.Stage,
            CopiedExample.Issue,
            s"$copied claim(s) copied the prompt's placeholder example and were dropped before " +
              s"verification (${CopiedExample.Version}); the claim text is not recorded"
          )
        val composed =
          try {
            val verdicts = verifier(bundle, output.claims)
            val answer = AnswerPolicy.compose(
              r.qid,
              pq,
              bundle,
              verdicts,
              output,
              gaps.distinct ++ omittedNote ++ other.take(4),
              s.promptVersions,
              modelIdsOf(s.attempts)
            )
            Right((verdicts, answer))
          } catch { case NonFatal(e) => Left(e) }
        r.mark("claim-verification")
        composed match {
          case Right((verdicts, answer)) =>
            persist(
              r,
              Some(pq),
              resolution,
              empty,
              answer,
              verdicts,
              Some((s.attempts, Some(s.inputTokenEstimate))),
              plan.questionHash,
              Some(modelAbstention(
                if (s.output.abstain) AbstentionReason.ModelAbstained
                else AbstentionReason.NoVerifiedClaim,
                "claim-verification",
                s
              ))
            )
          case Left(e) =>
            r.issues += Issues.of(
              ClaimVerifier.Version,
              CollaborationWorkflow.VerificationFailed,
              s"claim verification raised ${e.getClass.getSimpleName}; no claim is shown"
            )
            val answer = AnswerPolicy.abstain(
              r.qid,
              bundle,
              plan.plannerVersion,
              Vector(
                s"Claim verification failed closed (${CollaborationWorkflow.VerificationFailed}): " +
                  "the model output could not be verified, so no claim is shown."
              ),
              s.promptVersions,
              modelIdsOf(s.attempts)
            )
            persist(
              r,
              Some(pq),
              resolution,
              empty,
              answer,
              Vector.empty,
              Some((s.attempts, Some(s.inputTokenEstimate))),
              plan.questionHash,
              Some(modelAbstention(
                AbstentionReason.VerificationFailed,
                "claim-verification",
                s
              ))
            )
        }
    }
  }

  /**
   * One audit issue (stage answer-synthesis) per [[ReplyShape]] class other than a bare JSON object
   * that a synthesis reply had, in first-seen order, with the attempt numbers: for example
   * REPLY_FENCED_JSON for an accepted fenced reply, or REPLY_LEADING_PROSE for a rejected one. The
   * issue holds codes and numbers only, never reply text.
   */
  private def recordReplyShapes(r: Run, shapes: Vector[(Int, String)]): Unit =
    shapes.map(_._2).filter(_ != ReplyShape.JsonObject).distinct.foreach { shape =>
      val ns = shapes.collect { case (n, s) if s == shape => n }
      r.issues += Issues.of(
        AnswerSynthesisAgent.Stage,
        shape,
        s"model reply shape $shape (${ReplyShape.Version}) on attempt ${ns.mkString(", ")}; " +
          "the reply text is not recorded"
      )
    }

  /**
   * One audit issue (stage answer-synthesis, ALIAS_RESEARCHER_ID) per synthesis reply in which the
   * `researcherId` alias was rewritten ([[OutputAliases]], `output-alias-v1`), with the attempt
   * number and the count. Counts only, never reply text.
   */
  private def recordAliasRewrites(r: Run, rewrites: Vector[(Int, Int)]): Unit =
    rewrites.foreach { case (n, count) =>
      r.issues += Issues.of(
        AnswerSynthesisAgent.Stage,
        OutputAliases.ResearcherIdIssue,
        s"researcherId rewritten to researcherIds in $count assertion(s) on attempt $n " +
          s"(${OutputAliases.Version}); the reply text is not recorded"
      )
    }

  /**
   * One audit issue (stage answer-synthesis, OUTPUT_VIOLATIONS) per synthesis reply rejected by the
   * output schema or the decoder, with the attempt number and its de-duplicated violation codes
   * ([[OutputViolations.contentCodes]]: codes and JSON paths only), whole codes within the issue
   * message bound, so explain shows why the reply was rejected.
   */
  private def recordRejections(r: Run, rejections: Vector[(Int, Vector[String])]): Unit =
    rejections.foreach { case (n, codes) =>
      val head = s"attempt $n (${OutputViolations.Version}): "
      r.issues += Issues.of(
        AnswerSynthesisAgent.Stage,
        OutputViolations.Issue,
        head + OutputViolations.fit(codes, Issues.MaxMessageCodePoints - head.length)
      )
    }

  /**
   * The abstention of a run whose synthesis returned a valid reply: its attempts and the last
   * attempt's reported output tokens (a valid reply stopped normally, so no stop reason is kept).
   */
  private def modelAbstention(code: String, stage: String, s: SynthesisRun): Abstention =
    Abstention(
      code,
      stage,
      s.attempts.size,
      None,
      s.attempts.lastOption.flatMap(_.outputTokens),
      Some(cfg.settings.maxOutputTokens),
      retriesStoppedByDeadline = false
    )

  /** The models actually called, in first-call order (the answer's and the audit's modelIds). */
  private def modelIdsOf(attempts: Vector[ModelAttempt]): Vector[String] =
    attempts.map(_.modelId).distinct

  /**
   * Issues shown in the answer as missing evidence (issue text is `CODE: message`): absent records
   * (`NO_...`, `..._MISSING`), unavailable stores or records (`..._UNAVAILABLE`, for example the
   * community-level records this phase has no reader for), timeouts, deadlines and limits.
   */
  private def importantIssue(t: String): Boolean = {
    val code = t.takeWhile(_ != ':')
    code.startsWith("NO_") ||
    Vector(
      "DEADLINE",
      "TIMEOUT",
      "UNAVAILABLE",
      "LIMIT",
      "MISSING",
      "PARTIAL",
      "CORRUPT",
      "INCOMPLETE"
    )
      .exists(code.contains)
  }

  private def persist(
      r: Run,
      pq: Option[PlannedQuery],
      resolution: ResolutionReport,
      built: BuiltOrEmpty,
      answer: AnswerResponse,
      verdicts: Vector[ClaimVerdict],
      model: Option[(Vector[ModelAttempt], Option[Int])],
      questionHash: String,
      abstention: Option[Abstention]
  ): Either[WorkflowError, WorkflowResult] = {
    // The abstention reason is kept exactly when the answer abstains, and the audit records it as
    // a stage issue unless an issue with its code is already recorded (for example the deadline).
    val reason = abstention.filter(_ => answer.abstained)
    reason.foreach(a => if (!r.issues.exists(_.code == a.code)) r.issues += a.issue)
    val answerOk = Validator.validate(answer)
    if (answerOk.nonEmpty)
      Left(WorkflowError.Internal(answerOk.take(5).map(v => s"${v.path}=${v.code}").mkString(",")))
    else {
      def fail(what: String)(e: StorageError) = WorkflowError.AuditFailed(s"$what: $e")
      val plan = pq.map(_.plan)
      val records = for {
        p <- plan.map(x => audit.sessions.putPlan(x).left.map(fail("plan")).map(Some(_)))
          .getOrElse(Right(None))
        b <- audit.bundles.put(built.bundle).left.map(fail("evidence bundle"))
      } yield (p, b)
      r.mark("audit")
      for {
        written <- records
        (p, b) = written
        record = auditRecord(r, plan, resolution, built, answer, model, questionHash)
        stored <- writeAudit(record, r.principal, plan, built.bundle, answer)
        a <- audit.sessions.putAnswer(answer).left.map(e =>
          WorkflowError.AnswerWriteFailed(s"answer: $e")
        )
      } yield WorkflowResult(
        pq,
        resolution,
        built.bundle,
        built.graphBlock,
        built.semanticBlock,
        answer,
        verdicts,
        stored._1,
        AuditWrites(p, b, a, stored._2),
        reason
      )
    }
  }

  /**
   * The audit record through `QueryAuditRepository.putChecked` (validated, cross-checked against
   * the plan, bundle and answer about to be served, written once). A CONFLICT means an audit is
   * already stored for this query: a repeated identical query, or a retry after the answer write
   * failed. The stored record is used only when it was recorded for this run's principal
   * (`QueryAuditRecord.checkPrincipal`) and is consistent with this run's plan, bundle and answer
   * (same answer hash, evidence and claim statuses); otherwise the query fails closed, and the
   * stored record (another principal's, or another answer's) is never returned.
   */
  private def writeAudit(
      record: QueryAuditRecord,
      principalId: String,
      plan: Option[QueryPlan],
      bundle: EvidenceBundle,
      answer: AnswerResponse
  ): Either[WorkflowError, (QueryAuditRecord, WriteOutcome)] =
    audit.audits.putChecked(record, plan, bundle, answer) match {
      case Right(o) => Right(record -> o)
      case Left(_: StorageError.Conflict) =>
        audit.audits.get(record.queryId) match {
          case Right(Some(prior)) if QueryAuditRecord.checkPrincipal(prior, principalId).nonEmpty =>
            Left(WorkflowError.AuditFailed(
              "query audit: the audit stored for this query ID was not recorded for this " +
                "principal; use a new query ID"
            ))
          case Right(Some(prior))
              if QueryAuditRecord.checkAgainst(prior, plan, bundle, answer).isEmpty =>
            Right(prior -> WriteOutcome.Unchanged)
          case Right(_) =>
            Left(WorkflowError.AuditFailed(
              "query audit: a different audit record (another answer) is stored for this query " +
                "ID; use a new query ID"
            ))
          case Left(e) => Left(WorkflowError.AuditFailed(s"query audit: $e"))
        }
      case Left(e) => Left(WorkflowError.AuditFailed(s"query audit: $e"))
    }

  private def auditRecord(
      r: Run,
      plan: Option[QueryPlan],
      resolution: ResolutionReport,
      built: BuiltOrEmpty,
      answer: AnswerResponse,
      model: Option[(Vector[ModelAttempt], Option[Int])],
      questionHash: String
  ): QueryAuditRecord = {
    val facts = EvidenceBuilder.facts(built.bundle).values.toVector
    val attempts = model.map(_._1).getOrElse(Vector.empty)
    val timings = r.stages.timings.map { case (stage, ms) => StageTiming(stage, ms) }
    QueryAuditRecord(
      QueryAuditRecord.SchemaVersion,
      r.qid,
      Some(r.principal),
      questionHash,
      QueryPlanner.PlannerVersion,
      plan.toVector.flatMap(_.operations),
      resolution.resolvedIds,
      resolution.resolutions.map(x => IdentityOutcome(x.query, x.status, x.chosen)),
      built.bundle.bundleId,
      built.bundle.graphEvidence.map(_.evidenceId),
      built.bundle.semanticContext.map(_.evidenceId),
      built.omitted.distinct,
      IdOrdering.canonicalSet(facts.collect { case m: MetricFact => m.metricVersion }),
      cfg.binding.graphRunId,
      cfg.binding.graphPolicyVersion,
      answer.provenance.promptVersions,
      Vector(
        "query-plan-v1",
        "evidence-bundle-v1",
        "answer-response-v1",
        QueryAuditRecord.SchemaVersion,
        Prompts.AnswerSynthesisOutputSchemaVersion,
        GraphEvidenceBlock.SchemaVersion,
        "semantic-context-v1"
      ),
      stageVersions,
      answer.provenance.modelIds,
      attempts,
      QueryAuditRecord.expectedTotal(attempts.map(_.inputTokens)),
      QueryAuditRecord.expectedTotal(attempts.map(_.outputTokens)),
      model.flatMap(_._2),
      timings,
      r.stages.elapsedMillis,
      answer.claims.map(c => ClaimVerification(c.claimId, c.verificationStatus)),
      answer.abstained,
      answer.provenance.answerHash,
      r.issues.toVector.map(Issues.sanitize),
      WorkflowClock.recordedAt(clock.now())
    )
  }
}

object CollaborationWorkflow {

  /**
   * The issue code of an unexpected exception inside claim verification (an audited abstention).
   */
  val VerificationFailed = "VERIFICATION_FAILED"

  /**
   * How much of a synthesis failure reason the abstaining answer's summary shows (was 300). The
   * reason starts with the de-duplicated violation digest ([[OutputViolations.texts]], at most
   * [[OutputViolations.MaxKinds]] lines of at most [[OutputViolations.MaxLineChars]] characters),
   * then the deadline note, so the first instance of every violation kind is shown; the answer
   * summary stays within `AnswerPolicy.MaxSummaryChars`.
   */
  val MaxSynthesisFailureChars = 1600

  /**
   * The issue code of a stored answer whose audit was not recorded for the caller's principal.
   */
  val PrincipalMismatch = "PRINCIPAL_MISMATCH"

  /**
   * The stored answer of a query for the authenticated principal `principalId`, only when it is
   * servable:
   *   - `principalId` is a well-formed core PrincipalId (PRINCIPAL_MISMATCH otherwise, before any
   *     read);
   *   - the answer, its audit record and its evidence bundle are all stored;
   *   - the audit was recorded for `principalId` (`QueryAuditRecord.checkPrincipal`;
   *     PRINCIPAL_MISMATCH otherwise, checked right after the audit is read and before anything
   *     else of the answer is examined). A query-audit-v1 record names no principal and is servable
   *     to nobody;
   *   - the answer hash recomputed with [[AnswerPolicy.answerHash]] from the stored answer's own
   *     query ID, abstention flag, summary, claims (texts, statuses and labels), bundle ID and
   *     evidence IDs equals the audit's `answerHash` and the answer's `provenance.answerHash`
   *     (ANSWER_HASH_MISMATCH otherwise), so an answer rewritten out of band is never served even
   *     when its stored provenance hash was kept;
   *   - the audit is consistent with them (`checkAgainst`: same answer hash, bundle, evidence,
   *     claim statuses, prompt and model versions; with the plan when one is stored);
   *   - with `recheck` (a [[GraphAccess]] bound to the answer's graph run), every metric fact of
   *     the bundle still equals the metric store ([[EvidenceRecheck.metricRecords]];
   *     EVIDENCE_RECHECK_FAILED otherwise, also when the bundle is of another graph run).
   * An answer without its audit (for example written by an older write order, or by hand) is
   * NOT_SERVABLE, never served.
   */
  def servableAnswer(
      ports: AuditPorts,
      queryId: String,
      principalId: String,
      recheck: Option[GraphAccess] = None
  ): Either[NotServable, AnswerResponse] = {
    def read[A](what: String, x: Either[StorageError, Option[A]]): Either[NotServable, Option[A]] =
      x.left.map(e => NotServable("READ_FAILED", s"$what: ${e.code}"))
    val notForCaller =
      NotServable(PrincipalMismatch, "the answer was not recorded for this principal")
    for {
      _ <- if (PrincipalId.isValid(principalId)) Right(()) else Left(notForCaller)
      answer <- read("answer", ports.sessions.getAnswer(queryId))
        .flatMap(_.toRight(NotServable("NO_ANSWER", "no answer is stored for this query")))
      record <- read("audit", ports.audits.get(queryId))
        .flatMap(_.toRight(NotServable("UNAUDITED", "the answer has no audit record")))
      _ <-
        if (QueryAuditRecord.checkPrincipal(record, principalId).isEmpty) Right(())
        else Left(notForCaller)
      _ <- {
        val recomputed = AnswerPolicy.answerHash(
          answer.queryId,
          answer.abstained,
          answer.summary,
          answer.claims,
          answer.evidenceBundleId,
          answer.evidenceIds
        )
        if (
          answer.queryId == queryId && recomputed == record.answerHash &&
          recomputed == answer.provenance.answerHash
        ) Right(())
        else
          Left(NotServable(
            "ANSWER_HASH_MISMATCH",
            "the stored answer does not hash to the audited answer hash" +
              (if (answer.queryId != queryId) " (it is stored for another query ID)" else "")
          ))
      }
      bundle <- read("bundle", ports.bundles.get(answer.evidenceBundleId))
        .flatMap(_.toRight(NotServable("NO_BUNDLE", "the answer's evidence bundle is not stored")))
      plan <- read("plan", ports.sessions.getPlan(queryId))
      _ <- QueryAuditRecord.checkAgainst(record, plan, bundle, answer) match {
        case Vector() => Right(())
        case vs =>
          Left(NotServable(
            "AUDIT_MISMATCH",
            vs.map(v => s"${v.path}=${v.code}").distinct.sorted.mkString(",")
          ))
      }
      _ <- recheck match {
        case None => Right(())
        case Some(access) if access.graphRunId != bundle.graphRunId =>
          Left(NotServable(
            "EVIDENCE_RECHECK_FAILED",
            s"the bundle is of graph run ${bundle.graphRunId}; the re-check is bound to " +
              access.graphRunId
          ))
        case Some(access) =>
          EvidenceRecheck.metricRecords(bundle, access) match {
            case Vector() => Right(())
            case ms =>
              Left(NotServable(
                "EVIDENCE_RECHECK_FAILED",
                ms.map(m => s"${m.evidenceId}: ${m.reason}").take(5).mkString("; ")
              ))
          }
      }
    } yield answer
  }

  /**
   * The workflow over storage's configured components: the graph reader on `executor` (a Neptune
   * reader-endpoint executor in deployments, `InMemoryGraph` offline), the metric reader, the
   * semantic retriever with `embedQuery` (the Phase 8 query embedder), the researcher name index
   * `nameIndex` (through [[NameIndexDirectory]]; it must be bound to the configured ER policy), and
   * the QuerySession, EvidenceBundle and QueryAudit repositories as audit ports.
   */
  def fromStorage(
      cfg: WorkflowConfig,
      storage: StorageComponents,
      executor: CypherExecutor,
      nameIndex: ResearcherNameIndex,
      embedQuery: String => Either[EmbedFailure, Vector[Float]],
      model: ModelClient,
      clock: WorkflowClock
  ): Either[String, CollaborationWorkflow] =
    configuredModel(storage).flatMap(label =>
      fromStorage(
        cfg,
        storage,
        executor,
        nameIndex,
        QueryEmbedder.of(label)(embedQuery),
        model,
        clock
      )
    )

  /** The configured embedding model version label (provider, model and dimension). */
  private def configuredModel(storage: StorageComponents): Either[String, String] =
    EmbeddingModelVersion
      .fromConfig(storage.config.models, storage.config.s3Vectors)
      .map(_.label)
      .left
      .map(e => s"embedding model: $e")

  /**
   * The runtime model guard: the query embedder's model version must be the configured one, and
   * every configured vector index must be unbound or bound to it (storage's read-only
   * `indexBinder.checkModel`). Otherwise the workflow is not built: querying an index bound to
   * another model would compare vectors of two models.
   */
  def checkEmbeddingModel(storage: StorageComponents, embedder: QueryEmbedder)
      : Either[String, Unit] =
    configuredModel(storage).flatMap { label =>
      if (embedder.modelVersion != label)
        Left(
          s"embedding model: the query embedder is ${embedder.modelVersion}, " +
            s"the configuration names $label"
        )
      else
        storage.indexBinder.checkModel(storage.vectorCatalog, label).left.map(e =>
          s"embedding model guard: ${e.message}"
        ).map(_ => ())
    }

  /**
   * [[fromStorage]] with a [[QueryEmbedder]] (for example the configured provider's
   * `EmbeddingClients` client). The model guard ([[checkEmbeddingModel]]) runs first, and every
   * semantic query is filtered on the embedder's model version.
   */
  def fromStorage(
      cfg: WorkflowConfig,
      storage: StorageComponents,
      executor: CypherExecutor,
      nameIndex: ResearcherNameIndex,
      embedder: QueryEmbedder,
      model: ModelClient,
      clock: WorkflowClock
  ): Either[String, CollaborationWorkflow] =
    checkEmbeddingModel(storage, embedder).flatMap(_ => NameIndexDirectory.of(nameIndex, cfg)).map {
      directory =>
        val retriever = new SemanticContextRetriever(storage, storage.config.retrieval, embedder)
        new CollaborationWorkflow(
          cfg,
          storage.graphReader(executor),
          storage.metricsReader,
          directory,
          Some(new SemanticContextAgent(retriever, storage.vectorCatalog, cfg)),
          model,
          AuditPorts(storage.querySessions, storage.evidenceBundles, storage.queryAudits),
          clock
        )
    }

  /**
   * [[fromStorage]] with storage's DynamoDB name index of the ER run `erRunId` (EntityLinkCache
   * EL4/EL5), the production composition. Services supply the ER run ID, as they supply the graph
   * binding.
   */
  def forErRun(
      cfg: WorkflowConfig,
      storage: StorageComponents,
      executor: CypherExecutor,
      erRunId: String,
      embedQuery: String => Either[EmbedFailure, Vector[Float]],
      model: ModelClient,
      clock: WorkflowClock
  ): Either[String, CollaborationWorkflow] =
    configuredModel(storage).flatMap(label =>
      forErRun(cfg, storage, executor, erRunId, QueryEmbedder.of(label)(embedQuery), model, clock)
    )

  /**
   * [[forErRun]] with a [[QueryEmbedder]]: the services pass the configured provider's client
   * (`EmbeddingClients.fromConfig(config, credentials, sys.env)`), so query embedding uses the same
   * provider and model version as embed-work. The model guard runs at construction, and every
   * semantic query is filtered on the embedder's model version.
   */
  def forErRun(
      cfg: WorkflowConfig,
      storage: StorageComponents,
      executor: CypherExecutor,
      erRunId: String,
      embedder: QueryEmbedder,
      model: ModelClient,
      clock: WorkflowClock
  ): Either[String, CollaborationWorkflow] =
    storage.researcherNameIndex(erRunId).left.map(e => s"researcher name index: ${e.code}")
      .flatMap(index => fromStorage(cfg, storage, executor, index, embedder, model, clock))
}
