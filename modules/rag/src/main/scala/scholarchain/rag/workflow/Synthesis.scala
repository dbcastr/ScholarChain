package scholarchain.rag.workflow

import java.util.regex.Pattern

import scholarchain.core.ids.{IdOrdering, ResearcherId, WorkId}
import scholarchain.core.model.{
  CollaborationMetric, EvidenceBundle, ModelAttempt, QueryOperation, StageIssue, TimeWindow
}
import scholarchain.rag.context.{
  PromptFragments, SemanticContext, SemanticContextBlock, TokenEstimate
}

/** One typed, checkable fact a claim states (answer-synthesis-output-v1 `assertion`). */
final case class SynthAssertion(
    kind: String,
    researcherIds: Vector[String],
    metric: Option[CollaborationMetric],
    window: Option[TimeWindow],
    value: Option[Double],
    rank: Option[Int],
    path: Option[Vector[String]],
    workId: Option[String],
    title: Option[String]
)

final case class SynthClaim(
    claimId: String,
    text: String,
    evidenceIds: Vector[String],
    assertions: Vector[SynthAssertion]
)

/** The decoded, checked model output. */
final case class SynthesisOutput(
    abstain: Boolean,
    summary: String,
    claims: Vector[SynthClaim],
    missingEvidence: Vector[String]
)

/** The synthesis result: the output and the audit of the model calls. */
final case class SynthesisRun(
    output: SynthesisOutput,
    attempts: Vector[ModelAttempt],
    promptVersions: Vector[String],
    inputTokenEstimate: Int,
    semanticIncluded: Boolean,
    replyShapes: Vector[(Int, String)] = Vector.empty,
    aliasRewrites: Vector[(Int, Int)] = Vector.empty,
    rejections: Vector[(Int, Vector[String])] = Vector.empty
)

/**
 * A failed synthesis (fail closed): `code` is SYNTHESIS_FAILED or CONTEXT_BUDGET_EXCEEDED,
 * `message` the reason text; `abstention` is the machine-readable reason ([[AbstentionReason]]
 * code, model attempts, last stop reason and output tokens, the output cap, the last reply's shape
 * class when its shape was rejected, and its schema and decoder violation codes); `replyShapes` are
 * the [[ReplyShape]] codes of every checked reply by attempt number (codes only); `aliasRewrites`
 * and `rejections` are as in [[Structured]] (counts, codes and JSON paths only).
 */
final case class SynthesisFailure(
    code: String,
    message: String,
    attempts: Vector[ModelAttempt],
    promptVersions: Vector[String],
    abstention: Abstention =
      Abstention.withoutModel(AbstentionReason.OutputInvalid, AnswerSynthesisAgent.Stage),
    replyShapes: Vector[(Int, String)] = Vector.empty,
    aliasRewrites: Vector[(Int, Int)] = Vector.empty,
    rejections: Vector[(Int, Vector[String])] = Vector.empty
)

object AssertionKinds {
  val MetricValue = "METRIC_VALUE"
  val RankPosition = "RANK_POSITION"
  val CoauthorEdge = "COAUTHOR_EDGE"
  val Path = "PATH"
  val SameComponent = "SAME_COMPONENT"
  val DifferentComponent = "DIFFERENT_COMPONENT"
  val SameCommunity = "SAME_COMMUNITY"
  val DifferentCommunity = "DIFFERENT_COMMUNITY"
  val ComponentSize = "COMPONENT_SIZE"
  val CommunitySize = "COMMUNITY_SIZE"
  val CrossCommunityCoauthors = "CROSS_COMMUNITY_COAUTHORS"
  val NeighborCommunities = "NEIGHBOR_COMMUNITIES"
  val Publication = "PUBLICATION"
  val Identity = "IDENTITY"
  val Pairwise: Set[String] =
    Set(CoauthorEdge, SameComponent, DifferentComponent, SameCommunity, DifferentCommunity)

  /**
   * Relational assertions: they state a relation between researchers (two researcherIds, or the
   * nodes of a path). claim-shape-v1 allows at most one per claim.
   */
  val Relational: Set[String] = Pairwise + Path

  /**
   * Single-researcher value or rank assertions: they state one researcher's count, size or rank.
   * claim-shape-v1 never combines them with a relational assertion, and the claim's text must name
   * their researcher.
   */
  val SingleValue: Set[String] = Set(
    MetricValue,
    RankPosition,
    ComponentSize,
    CommunitySize,
    CrossCommunityCoauthors,
    NeighborCommunities
  )
}

/**
 * AnswerSynthesisAgent (`answer-synthesis-v6`). Builds the prompt from versioned parts only: the
 * system prompt `prompts/answer-synthesis/answer-synthesis-v6.txt` with its reply contract
 * (`reply-format-v1` and the `output-alias-v1` researcherId alias,
 * [[AnswerSynthesisAgent.modelRequest]]), and a user message of escaped data blocks (question, plan
 * summary with its `answerShape` and `claimBudget` (`output-size-v1`), graph-evidence-v2 block, the
 * semantic-context-v1 block with its preamble, and the known gaps). The prompt must fit
 * `maxInputTokens` (`token-estimate-v1`); otherwise the semantic block is dropped, and if it still
 * does not fit no model is called. The reply must satisfy `answer-synthesis-output-v2` and
 * [[AnswerSynthesisAgent.decode]], within the bounded retry policy of [[StructuredCaller]];
 * otherwise the synthesis fails closed with an [[Abstention]] reason.
 */
final class AnswerSynthesisAgent(caller: StructuredCaller, cfg: WorkflowConfig) {
  import AnswerSynthesisAgent.*

  def userMessage(
      question: String,
      pq: PlannedQuery,
      names: Map[String, String],
      resolved: Vector[String],
      built: BuiltEvidence,
      semantic: Option[SemanticContextBlock],
      issues: Vector[StageIssue]
  ): String = {
    val plan = pq.plan
    val planJson = ujson.Obj(
      "operations" -> ujson.Arr.from(plan.operations.map(o => ujson.Str(o.wire))),
      "rankingMetric" -> plan.rankingMetric.map(m => ujson.Str(m.wire)).getOrElse(ujson.Null),
      "window" ->
        plan.window.map(w => ujson.Obj("startYear" -> w.startYear, "endYear" -> w.endYear))
          .getOrElse(ujson.Null),
      "rankingSize" -> pq.rankingSize,
      "answerShape" -> answerShape(pq, resolved),
      "claimBudget" ->
        claimBudget(pq, resolved, cfg.settings.maxClaims, cfg.settings.maxOutputTokens),
      "resolvedResearchers" -> ujson.Arr.from(resolved.map(id =>
        ujson.Obj(
          "researcherId" -> id,
          "displayName" -> names.get(id).map(ujson.Str(_))
            .getOrElse(ujson.Null)
        )
      )),
      "topics" -> ujson.Arr.from(plan.topics.map(ujson.Str(_))),
      "institutions" -> ujson.Arr.from(plan.institutions.map(ujson.Str(_))),
      "plannerNotes" -> ujson.Arr.from(pq.notes.map(ujson.Str(_)))
    )
    val gaps = ujson.Obj("issues" -> ujson.Arr.from(issues.take(30).map(i =>
      ujson.Obj("stage" -> i.stage, "code" -> i.code, "message" -> i.message.take(200))
    )))
    val esc = GraphEvidenceBlock.escape _
    Vector(
      "<question>" + esc(ujson.write(ujson.Obj("text" -> question))) + "</question>",
      "<query_plan>" + esc(ujson.write(planJson)) + "</query_plan>",
      GraphEvidenceBlock.encode(built.graphBlock)
    ).++(semantic.toVector.flatMap(b =>
      Vector(PromptFragments.SemanticContextPreamble.text, SemanticContext.encode(b))
    )).:+("<known_gaps>" + esc(ujson.write(gaps)) + "</known_gaps>").mkString("\n")
  }

  /**
   * One bounded synthesis. `deadlinePassed` and `remainingMs` (the time left before the workflow
   * deadline, when known) stop retries as [[StructuredCaller.call]] describes.
   */
  def synthesize(
      question: String,
      pq: PlannedQuery,
      names: Map[String, String],
      resolved: Vector[String],
      built: BuiltEvidence,
      issues: Vector[StageIssue],
      deadlinePassed: () => Boolean,
      remainingMs: () => Option[Long] = () => None
  ): Either[SynthesisFailure, SynthesisRun] = {
    val system = Prompts.AnswerSynthesis.text
    def estimate(u: String): Int = TokenEstimate.of(system) + TokenEstimate.of(u)
    val withSemantic =
      userMessage(question, pq, names, resolved, built, built.semanticBlock, issues)
    val (user, semanticIncluded) =
      if (estimate(withSemantic) <= cfg.settings.maxInputTokens)
        (withSemantic, built.semanticBlock.isDefined)
      else (userMessage(question, pq, names, resolved, built, None, issues), false)
    val versions =
      Vector(Prompts.AnswerSynthesis.id) ++
        (if (semanticIncluded) Vector(PromptFragments.SemanticContextPreamble.id) else Vector.empty)
    if (estimate(user) > cfg.settings.maxInputTokens)
      Left(SynthesisFailure(
        "CONTEXT_BUDGET_EXCEEDED",
        s"the prompt needs ${estimate(user)} tokens; the budget is ${cfg.settings.maxInputTokens}",
        Vector.empty,
        versions,
        Abstention.withoutModel(AbstentionReason.ContextBudgetExceeded, Stage)
      ))
    else {
      val request =
        modelRequest(
          cfg.synthesisModelId,
          user,
          cfg.settings.maxOutputTokens,
          cfg.settings.temperature
        )
      caller.call(
        request,
        Prompts.AnswerSynthesisOutputSchema,
        cfg.maxModelAttempts,
        v => decode(v, cfg.settings.maxClaims),
        deadlinePassed,
        remainingMs
      ) match {
        case Left(f) =>
          Left(SynthesisFailure(
            "SYNTHESIS_FAILED",
            f.reason,
            f.attempts,
            versions,
            Abstention(
              f.code,
              Stage,
              f.attempts.size,
              f.stopReason,
              f.outputTokens,
              Some(cfg.settings.maxOutputTokens),
              f.retriesStoppedByDeadline,
              f.replyShape,
              f.violationCodes
            ),
            f.replyShapes,
            f.aliasRewrites,
            f.rejections
          ))
        case Right(s) =>
          Right(SynthesisRun(
            s.value,
            s.attempts,
            versions,
            estimate(user),
            semanticIncluded,
            s.replyShapes,
            s.aliasRewrites,
            s.rejections
          ))
      }
    }
  }
}

object AnswerSynthesisAgent {

  /** The workflow stage name of answer synthesis (stage timings, issues and abstentions). */
  val Stage = "answer-synthesis"

  /**
   * The synthesis model request for a user message: the current system prompt and its version
   * ([[Prompts.AnswerSynthesis]]) with its reply contract ([[Prompts.ReplyFormatVersion]]: the `{`
   * assistant prefill, one json fence allowed; and the `researcherId` alias of [[OutputAliases]]),
   * the configured model and output bounds.
   */
  def modelRequest(
      modelId: String,
      user: String,
      maxOutputTokens: Int,
      temperature: Double
  ): ModelRequest =
    ModelRequest(
      modelId,
      Prompts.AnswerSynthesis.id,
      Prompts.AnswerSynthesis.text,
      user,
      maxOutputTokens,
      temperature,
      prefillObjectBrace = Prompts.AnswerSynthesisPrefillsObjectBrace,
      acceptFencedJson = Prompts.AnswerSynthesisAcceptsFencedJson,
      acceptResearcherIdAlias = Prompts.AnswerSynthesisAcceptsResearcherIdAlias
    )

  /** The output-size policy of answer-synthesis-v3 and v4 (claim budget and answer shape). */
  val OutputSizeVersion = "output-size-v1"

  /**
   * Output tokens reserved for everything but the claims (schemaVersion, abstain, a one-sentence
   * summary, at most 3 missingEvidence items, punctuation), in compact answer-synthesis-output-v2.
   */
  val OutputEnvelopeTokens = 200

  /**
   * An upper estimate of the output tokens of one compact claim: a claim ID, a sentence of at most
   * 30 words, one or two `ev-<hex64>` evidence IDs and one or two assertions of which each repeats
   * a researcher ID that can be `sc-researcher:<hex64>` (hexadecimal text costs about one token per
   * two characters).
   */
  val ClaimTokenBound = 200

  /** `answerShape` in the plan block: RANKING (one claim per ranked researcher) or GENERAL. */
  val RankingShape = "RANKING"
  val GeneralShape = "GENERAL"

  /**
   * RANKING when the plan ranks one measure and asks nothing else of the graph: the operations
   * contain RESEARCHER_RANKING, every other operation is TEMPORAL_COMPARISON, and no researcher was
   * resolved (a named researcher brings value and relation claims of its own). GENERAL otherwise.
   */
  def answerShape(pq: PlannedQuery, resolved: Vector[String]): String = {
    val ops = pq.plan.operations.toSet
    val rankingOnly = ops.contains(QueryOperation.ResearcherRanking) &&
      ops.subsetOf(Set[QueryOperation](
        QueryOperation.ResearcherRanking,
        QueryOperation.TemporalComparison
      ))
    if (rankingOnly && resolved.isEmpty) RankingShape else GeneralShape
  }

  /**
   * The number of claims the model is asked for (`claimBudget` in the plan block, at least 1): the
   * smallest of `maxClaims`, what the output cap holds (`(maxOutputTokens - OutputEnvelopeTokens) /
   * ClaimTokenBound`), and, for a RANKING answer, what the plan needs (one claim per rank of
   * `rankingSize` in each ranked window). It bounds the request, not the check: decoding still
   * rejects more than `maxClaims` claims, and a reply cut off at `maxOutputTokens` still fails
   * closed.
   */
  def claimBudget(
      pq: PlannedQuery,
      resolved: Vector[String],
      maxClaims: Int,
      maxOutputTokens: Int
  ): Int = {
    val byOutput = (maxOutputTokens - OutputEnvelopeTokens) / ClaimTokenBound
    val byPlan =
      if (answerShape(pq, resolved) != RankingShape) maxClaims.toLong
      else {
        val windows =
          if (pq.plan.operations.contains(QueryOperation.TemporalComparison))
            math.max(1, pq.comparisonWindows.size)
          else 1
        pq.rankingSize.toLong * windows
      }
    math.max(1L, math.min(math.min(maxClaims.toLong, byOutput.toLong), byPlan.toLong)).toInt
  }

  /** An absent field and an explicit null both mean "not stated" (answer-synthesis-output-v2). */
  private def opt[A](a: ujson.Value, field: String)(f: ujson.Value => A): Option[A] =
    a.obj.get(field).filterNot(_.isNull).map(f)

  /**
   * The wire assertion as the typed assertions it states. A METRIC_VALUE that carries `rank`
   * (answer-synthesis-output-v2 compact form) states two facts and becomes the METRIC_VALUE without
   * rank plus the RANK_POSITION of the same researcher, metric and window, so [[requirements]],
   * [[claimShape]] and the verifier see exactly the assertions the v1 form had. Every other
   * assertion is one typed assertion as written (a stray rank stays and is rejected by
   * [[requirements]]).
   */
  def expand(a: SynthAssertion): Vector[SynthAssertion] =
    if (a.kind == AssertionKinds.MetricValue && a.rank.isDefined)
      Vector(
        a.copy(rank = None),
        SynthAssertion(
          AssertionKinds.RankPosition,
          a.researcherIds,
          a.metric,
          a.window,
          None,
          a.rank,
          None,
          None,
          None
        )
      )
    else Vector(a)

  /**
   * Typed decoding of a schema-valid output plus the checks the schema cannot express: distinct
   * claim IDs, at most `maxClaims` claims, non-blank texts, a non-abstaining answer with a claim,
   * windows with start <= end, the fields each assertion kind requires and the fields it must leave
   * null ([[requirements]]), and the claim shape ([[claimShape]]). Absent assertion fields are null
   * and a METRIC_VALUE rank is expanded first ([[expand]]). An output that breaks any of them is
   * rejected, so it is retried within the bounded policy and then fails closed.
   */
  def decode(v: ujson.Value, maxClaims: Int): Either[Vector[String], SynthesisOutput] = {
    val errs = Vector.newBuilder[String]
    val claims = v("claims").arr.toVector.zipWithIndex.map { case (c, i) =>
      val as = c("assertions").arr.toVector.zipWithIndex.flatMap { case (a, j) =>
        val wire = SynthAssertion(
          a("kind").str,
          opt(a, "researcherIds")(_.arr.toVector.map(_.str)).getOrElse(Vector.empty),
          opt(a, "metric")(m => CollaborationMetric.fromWire(m.str).get),
          opt(a, "window")(w => TimeWindow(w("startYear").num.toInt, w("endYear").num.toInt)),
          opt(a, "value")(_.num),
          opt(a, "rank")(_.num.toInt),
          opt(a, "path")(_.arr.toVector.map(_.str)),
          opt(a, "workId")(_.str),
          opt(a, "title")(_.str)
        )
        val typed = expand(wire)
        typed.flatMap(requirements).foreach(e => errs += s"claims[$i].assertions[$j]: $e")
        typed
      }
      claimShape(as).foreach(e => errs += s"claims[$i]: $e")
      val text = c("text").str
      if (text.trim.isEmpty) errs += s"claims[$i].text is blank"
      SynthClaim(c("claimId").str, text, c("evidenceIds").arr.toVector.map(_.str).distinct, as)
    }
    val out = SynthesisOutput(
      v("abstain").bool,
      v("summary").str,
      claims,
      v("missingEvidence").arr.toVector.map(_.str)
    )
    if (out.summary.trim.isEmpty) errs += "summary is blank"
    if (claims.size > maxClaims) errs += s"more than $maxClaims claims"
    if (claims.map(_.claimId).distinct.size != claims.size) errs += "claim IDs are not distinct"
    if (!out.abstain && claims.isEmpty) errs += "a non-abstaining answer needs a claim"
    errs.result() match {
      case Vector() => Right(out)
      case es => Left(es.map("OUTPUT: " + _))
    }
  }

  /**
   * The fields of each assertion kind (as decoded from answer-synthesis-output-v2, after
   * [[expand]], so a wire METRIC_VALUE rank is already a RANK_POSITION here): R = required, O =
   * optional, and every other field must be null or absent (researcherIds empty or absent). A field
   * a kind's check does not read can therefore never carry a number, window or researcher into the
   * claim.
   * {{{
   * kind                         researcherIds  metric  window  value  rank  path  workId  title
   * METRIC_VALUE                 1              R       R       R      -     -     -       -
   * RANK_POSITION                1              R       R       -      R     -     -       -
   * COAUTHOR_EDGE                2 distinct     -       R       O      -     -     -       -
   * SAME/DIFFERENT_COMPONENT,
   * SAME/DIFFERENT_COMMUNITY     2 distinct     -       R       -      -     -     -       -
   * PATH                         empty          -       R       O      -     R     -       -
   * COMPONENT_SIZE, COMMUNITY_SIZE,
   * CROSS_COMMUNITY_COAUTHORS,
   * NEIGHBOR_COMMUNITIES         1              -       R       R      -     -     -       -
   * PUBLICATION                  empty          -       -       O      -     -     R       O
   * IDENTITY                     1              -       -       -      -     -     -       -
   * }}}
   */
  def requirements(a: SynthAssertion): Vector[String] = {
    import AssertionKinds.*
    val e = Vector.newBuilder[String]
    def need(cond: Boolean, msg: String): Unit = if (!cond) { e += s"${a.kind} $msg"; () }
    a.window.foreach(w => need(w.startYear <= w.endYear, "window start after end"))
    final case class Shape(
        ids: Int,
        metric: Char,
        window: Char,
        value: Char,
        rank: Char,
        path: Char,
        workId: Char,
        title: Char
    )
    val shape: Option[Shape] = a.kind match {
      case MetricValue => Some(Shape(1, 'R', 'R', 'R', '-', '-', '-', '-'))
      case RankPosition => Some(Shape(1, 'R', 'R', '-', 'R', '-', '-', '-'))
      case CoauthorEdge => Some(Shape(2, '-', 'R', 'O', '-', '-', '-', '-'))
      case SameComponent | DifferentComponent | SameCommunity | DifferentCommunity =>
        Some(Shape(2, '-', 'R', '-', '-', '-', '-', '-'))
      case Path => Some(Shape(0, '-', 'R', 'O', '-', 'R', '-', '-'))
      case ComponentSize | CommunitySize | CrossCommunityCoauthors | NeighborCommunities =>
        Some(Shape(1, '-', 'R', 'R', '-', '-', '-', '-'))
      case Publication => Some(Shape(0, '-', '-', 'O', '-', '-', 'R', 'O'))
      case Identity => Some(Shape(1, '-', '-', '-', '-', '-', '-', '-'))
      case other => e += s"unknown kind $other"; None
    }
    shape.foreach { sh =>
      sh.ids match {
        case 0 => need(a.researcherIds.isEmpty, "takes no researcherIds (they must be empty)")
        case 1 => need(a.researcherIds.size == 1, "needs researcherIds with one ID")
        case _ =>
          need(
            a.researcherIds.size == 2 && a.researcherIds.distinct.size == 2,
            "needs researcherIds with two distinct IDs"
          )
      }
      def field(name: String, mode: Char, present: Boolean): Unit = mode match {
        case 'R' => need(present, s"needs $name")
        case '-' => need(!present, s"does not use $name (it must be null)")
        case _ => ()
      }
      field("metric", sh.metric, a.metric.isDefined)
      field("window", sh.window, a.window.isDefined)
      field("value", sh.value, a.value.isDefined)
      field("rank", sh.rank, a.rank.isDefined)
      field("path", sh.path, a.path.isDefined)
      field("workId", sh.workId, a.workId.isDefined)
      field("title", sh.title, a.title.isDefined)
      if (a.kind == Path) need(a.path.forall(_.size >= 2), "needs a path of at least 2 researchers")
    }
    e.result()
  }

  /** True when the assertion states a count: the number a claim's text may state as a count. */
  def countBearing(a: SynthAssertion): Boolean = {
    import AssertionKinds.*
    a.kind match {
      case MetricValue | Path | ComponentSize | CommunitySize | CrossCommunityCoauthors |
          NeighborCommunities => true
      case CoauthorEdge => a.value.isDefined
      case _ => false
    }
  }

  /**
   * The claim shape (claim-shape-v1), which binds every number of a claim to one measure and every
   * value, rank and relation to one subject.
   *
   * Measure rules:
   *   - at most one count-bearing assertion ([[countBearing]]), so counts of different measures
   *     cannot be pooled in one claim;
   *   - at most one RANK_POSITION, and a claim with both a rank and a count states one measure: the
   *     count is a METRIC_VALUE of the same researcher, metric and window as the rank;
   *   - at most one PUBLICATION with a year.
   *
   * Subject rules (FU-1), so no assertion can lend its researchers to another assertion's value:
   *   - a claim with a single-researcher value or rank assertion ([[AssertionKinds.SingleValue]]:
   *     METRIC_VALUE, RANK_POSITION, COMPONENT_SIZE, COMMUNITY_SIZE, CROSS_COMMUNITY_COAUTHORS,
   *     NEIGHBOR_COMMUNITIES) carries no relational assertion ([[AssertionKinds.Relational]]:
   *     COAUTHOR_EDGE, SAME_/DIFFERENT_COMPONENT, SAME_/DIFFERENT_COMMUNITY, PATH). The measure
   *     rules already make all its value and rank assertions one researcher's, so the claim is
   *     about that one researcher: state a relation in its own claim;
   *   - at most one relational assertion per claim, so a relation (or an edge's joint count or a
   *     path's hops) is about one pair or one path;
   *   - at most one IDENTITY, and in a claim with any other assertion it must be of a researcher of
   *     the claim's value, rank or relational assertions (so an IDENTITY never accompanies only a
   *     PUBLICATION, whose largest-team researchers it would otherwise replace).
   *
   * The verifier adds the text rule: in a claim with a single-researcher value or rank, the text
   * must name that researcher, and may name no other researcher except the cross-community
   * coauthors of its own community view ([[ClaimVerifier]], rule 3, researchers).
   */
  def claimShape(as: Vector[SynthAssertion]): Vector[String] = {
    import AssertionKinds.*
    val e = Vector.newBuilder[String]
    val counts = as.filter(countBearing)
    val ranks = as.filter(_.kind == RankPosition)
    if (counts.size > 1)
      e += s"states ${counts.size} counts (${counts.map(_.kind).mkString(", ")}); a claim may " +
        "state at most one count: split it into one claim per count"
    if (ranks.size > 1) e += "states more than one RANK_POSITION; split it"
    (ranks.headOption, counts.headOption) match {
      case (Some(r), Some(c))
          if !(c.kind == MetricValue && c.researcherIds == r.researcherIds &&
            c.metric == r.metric && c.window == r.window) =>
        e += "a claim with a RANK_POSITION may state only the METRIC_VALUE of the same " +
          "researcher, metric and window"
      case _ => ()
    }
    if (as.count(a => a.kind == Publication && a.value.isDefined) > 1)
      e += "states more than one publication year; split it"
    // Subject rules (FU-1).
    val values = as.filter(a => SingleValue.contains(a.kind))
    val relational = as.filter(a => Relational.contains(a.kind))
    if (values.nonEmpty && relational.nonEmpty)
      e += s"states a single researcher's value or rank (${values.map(_.kind).distinct
          .mkString(", ")}) together with a relation between researchers (${relational
          .map(_.kind).distinct.mkString(", ")}); a value or rank claim is about one " +
        "researcher: split it into one claim for the value and one for the relation"
    if (relational.size > 1)
      e += s"states ${relational.size} relations between researchers (${relational.map(_.kind)
          .mkString(", ")}); a claim may state at most one: split it"
    val identities = as.filter(_.kind == Identity)
    if (identities.size > 1) e += "states more than one IDENTITY; split it"
    val subject = (values ++ relational).flatMap(a => a.researcherIds ++ a.path.getOrElse(Vector()))
      .toSet
    // An IDENTITY accompanies only value or relational assertions about its researcher; with only
    // a PUBLICATION beside it, it would lend its researcher to that work.
    if (
      identities.nonEmpty && as.exists(_.kind != Identity) &&
      identities.exists(_.researcherIds.exists(r => !subject.contains(r)))
    ) e += "states the IDENTITY of a researcher its other assertions are not about; split it"
    e.result()
  }
}

/**
 * The checks of one assertion: SUPPORTED, PARTIAL (the value matches evidence that covers only part
 * of what it counts, for example a partial community view, or a lower-bound or inexact measure),
 * CONFLICTING or MISSING, with the reason. `incomplete` is true when the outcome is limited by the
 * completeness of the coauthor-graph measures (`metric-completeness-v1`: works above the
 * pair-expansion limit are left out), so the reason states the omission and its left-out works.
 */
final case class AssertionCheck(
    kind: String,
    outcome: String,
    reason: String,
    incomplete: Boolean = false
) {
  def backs: Boolean = outcome == AssertionCheck.Supported || outcome == AssertionCheck.Partial
}

object AssertionCheck {
  val Supported = "SUPPORTED"
  val Partial = "PARTIAL"
  val Conflicting = "CONFLICTING"
  val Missing = "MISSING"
}

/** The verifier's decision for one claim. */
final case class ClaimVerdict(
    claimId: String,
    text: String,
    status: scholarchain.core.model.VerificationStatus,
    evidenceIds: Vector[String],
    rejectedEvidenceIds: Vector[String],
    checks: Vector[AssertionCheck],
    reasons: Vector[String],
    allowedNumbers: Vector[Double]
)

/**
 * ClaimVerificationAgent (`claim-verification-v2`): a deterministic verifier over the evidence
 * bundle alone (facts are read back from the bundle's evidence text, [[Facts.parse]], and only when
 * their fact hash matches), so a stored bundle can be re-verified offline. Rules:
 *   1. Cited evidence must exist in the bundle; unknown (fabricated) IDs are removed and reported.
 *   2. Every assertion is checked against the cited deterministic facts: researcher identity
 *      (IDENTITY needs a RESOLVED identity fact), metric values (exact for counts, within 0.005 for
 *      averages, weighted degree and bridge score), ranks, coauthor edges and joint counts, path
 *      hops (the exact node sequence, either direction, and hop count), components and communities
 *      and their sizes (from metric records), cross-community coauthors and neighbouring
 *      communities (from community views; a partial view gives at most PARTIAL), publications (work
 *      ID, title by `title-key-v1`, year), and the time window (a record for another window
 *      CONFLICTS). Semantic items never support an assertion: an assertion cited only by vector
 *      evidence is MISSING ("vector-only evidence"). 0. The claim must be well formed: every
 *      assertion leaves the fields its kind does not use null
 *      ([[AnswerSynthesisAgent.requirements]]) and the claim has the claim-shape-v1 form (at most
 *      one count-bearing assertion, at most one rank, and a rank only with the METRIC_VALUE of the
 *      same researcher, metric and window; a single-researcher value or rank never with a
 *      relational assertion, at most one relational assertion, at most one IDENTITY and only of the
 *      claim's subject: [[AnswerSynthesisAgent.claimShape]]). Decoding already rejects such output;
 *      a malformed claim given to the verifier directly is UNSUPPORTED.
 *   3. The claim text ([[ClaimText]], `claim-text-v1`):
 *      - numbers, each in its role ([[ClaimText.NumberRole]]; Unicode digits, decimals, thousands,
 *        number words): a COUNT must be the verified count of the claim's one count-bearing
 *        SUPPORTED or PARTIAL assertion; a RANK the rank of its RANK_POSITION; a YEAR (a year after
 *        a year preposition) a year of [[allowedNumbers]]; a WINDOW bound is checked by the window
 *        rule only. A year never backs a count, and a field an assertion's check does not read
 *        never backs anything. A number next to a letter ("12k", "3x") or a magnitude word is never
 *        backed;
 *      - single years: with a windowed assertion, a YEAR is backed only as "since"/"from" the
 *        window's start, "until"/"till"/"through" its end, or "in"/"during" y for a y-y window
 *        ([[singleYearAllowed]]), or as the year of a backed PUBLICATION assertion whose work the
 *        text names (its work ID or its quoted title); a cited publication's year never backs a
 *        year without its PUBLICATION assertion, and a PUBLICATION year never backs a year in a
 *        text that does not name the work;
 *      - count binding: a claim that states a count must name the measure of its count-bearing
 *        assertion ([[ClaimText.countMeasures]]) and no measure of another assertion;
 *      - count backstop: a claim whose text names the measure of its count-bearing assertion must
 *        state that assertion's verified value as a COUNT, so a count in words the extractor does
 *        not read ("many", "several") is never VERIFIED;
 *      - implied ranks: superlative, ordinal and comparative wording ([[ClaimText.impliedRanks]])
 *        needs a backed RANK_POSITION with the implied rank ("the most" = rank 1, "second-most" =
 *        rank 2); wording whose rank cannot be checked ("fewest", "top 3", "more ... than Bruno")
 *        is never backed;
 *      - single names: a capitalized surname-like word ([[ClaimText.surnameTokens]]) must be a word
 *        of a covered researcher's name, of an affiliation, or a known term (a word the bundle's
 *        semantic text or the claim uses in lower case);
 *      - windows: every year range stated must be the window of a backing assertion (or, for a
 *        claim without assertions, of a cited fact), or the first-to-last years of a cited edge;
 *      - researchers: every researcher display name of the bundle it mentions (case-insensitive,
 *        whole words) and every researcher ID it contains must be covered by the claim's subject. A
 *        claim with a single-researcher value or rank (METRIC_VALUE, RANK_POSITION, COMPONENT_SIZE,
 *        COMMUNITY_SIZE, CROSS_COMMUNITY_COAUTHORS, NEIGHBOR_COMMUNITIES) covers that researcher,
 *        plus the cross-community coauthors of the community view its backing
 *        CROSS_COMMUNITY_COAUTHORS or NEIGHBOR_COMMUNITIES check used (never the view's
 *        same-community or unclassified coauthors), and nothing else; its text must also name that
 *        researcher (researcher ID, or a full name or single name word no other researcher of the
 *        bundle shares). Any other claim with assertions covers the researchers of its assertions
 *        (the pair of its one relation, the nodes of its path, its identity), and, only when no
 *        assertion names a researcher and it has exactly one PUBLICATION, the researchers whose
 *        largest team that backed publication is. A merely cited fact covers no one (without
 *        assertions: the researchers of its cited graph facts, or a resolved researcher; semantic
 *        items never vouch for a researcher). Every person-name span that is no researcher name of
 *        the bundle (and no affiliation) is an outside name;
 *      - works: every work ID it contains must be a work of its cited facts; every quoted title
 *        must be a cited publication's title;
 *      - measures: every measure it talks about must be one its non-conflicting assertions state
 *        ("published 1 paper" with a distinct-coauthor assertion fails); a claim without assertions
 *        may not state a graph measure, and one that states a graph relation from vector evidence
 *        only is unsupported.
 *   4. Status: CONFLICTING if any assertion conflicts; UNSUPPORTED if no assertion is supported or
 *      partial, the text fails rule 3, or nothing valid is cited; PARTIALLY_SUPPORTED if some
 *      assertions are missing or partial, unknown IDs were removed, or the claim is descriptive;
 *      VERIFIED otherwise.
 *   5. Completeness (`metric-completeness-v1`, the `core` consumer rule for researcher-metrics-v2).
 *      The coauthor graph leaves out the coauthor pairs of works above the pair-expansion limit, so
 *      a measure of an incomplete record is never VERIFIED as an exact value:
 *      - distinct coauthor count and weighted degree with incomplete degree measures, and component
 *        size and coreness with incomplete structural measures, are lower bounds: the stored value
 *        is PARTIAL, labelled as a lower bound with the left-out works; a larger stated value is
 *        MISSING; a smaller one CONFLICTS; and an isolation value the omission disproves (0
 *        distinct coauthors, weighted degree 0 or coreness 0 for a researcher who shares a left-out
 *        work with another resolved researcher, or a component of 1 for one) CONFLICTS;
 *      - bridge score, community size and SAME_/DIFFERENT_COMMUNITY of a structurally incomplete
 *        record are PARTIAL (not exact);
 *      - a RANK_POSITION in a ranking with inexact values (`RankEntry.rankingIncompleteValues`), or
 *        of an inexact value, is PARTIAL;
 *      - a PATH whose endpoints are structurally incomplete (or unknown) is PARTIAL: the path
 *        exists, but its hop count is only an upper bound of the shortest distance;
 *      - DIFFERENT_COMPONENT with a structurally incomplete researcher is MISSING (the left-out
 *        works may connect them); SAME_COMPONENT stays exact, because adding the left-out edges can
 *        merge components but never split them;
 *      - a COAUTHOR_EDGE joint count is exact only when the claim itself cites evidence that an
 *        endpoint has complete degree measures (an in-window metric record of an endpoint with
 *        complete degree measures, or a structurally complete in-window path through the edge,
 *        whose component then holds no left-out work): a left-out work is missing from a pair's
 *        count only when both are its members; otherwise it is PARTIAL, labelled as a lower bound,
 *        even when the bundle holds such evidence that the claim does not cite;
 *      - whole-bundle completeness knowledge only restricts: it refuses absence wording and
 *        explains a lower bound, but never makes a check SUPPORTED;
 *      - a community view of a structurally incomplete researcher is partial (rule 2);
 *      - text: a claim with a lower-bound or inexact backing check that uses exactness wording
 *        ("exactly", "a total of", "in total", "at most", ...) states a lower bound as exact and is
 *        UNSUPPORTED; a claim about a researcher with incomplete measures (any record, path or view
 *        of the bundle) that states an absence ("isolated", "no coauthors", "not connected", "no
 *        path", ...) is UNSUPPORTED.
 */
object ClaimVerifier {
  import AssertionCheck.*
  import AssertionKinds.*
  import scholarchain.core.model.VerificationStatus as VS

  val Version = "claim-verification-v2"

  /** Wording that presents a value as exact or complete (rule 5). */
  private val ExactWording = Pattern.compile(
    "(?iu)\\b(?:exactly|precisely|a\\s+total\\s+of|in\\s+total|altogether|in\\s+all|" +
      "(?:the|an)\\s+exact|exact\\s+(?:number|count|value|" +
      "size|rank)|complete\\s+(?:count|number|list|set)|definitive(?:ly)?|all\\s+of\\s+" +
      "(?:his|her|their|its)\\s+(?:co-?authors?|collaborators?))\\b"
  )

  /**
   * Wording that caps a value (rule 5): it restates a lower bound as exact, but is the honest form
   * of a path's hop count, which is an upper bound.
   */
  private val CapWording = Pattern.compile("(?iu)\\b(?:at\\s+most|no\\s+more\\s+than)\\b")

  /** Wording that states an absence of collaboration or connection (rule 5). */
  private val AbsenceWording = Pattern.compile(
    "(?iu)\\b(?:isolated|isolation|unconnected|disconnected|unreachable|" +
      "no\\s+(?:other\\s+)?(?:co-?authors?|collaborators?|co-?authorships?|collaborations?|" +
      "connections?|(?:co-?authorship\\s+|collaboration\\s+)?paths?|links?|edges?)|" +
      "without\\s+(?:any\\s+)?(?:co-?authors?|collaborators?|connections?)|" +
      "never\\s+(?:co-?authored|collaborated|published\\s+(?:together|with))|" +
      "not\\s+(?:connected|linked|reachable)|cannot\\s+be\\s+reached|" +
      "(?:did|does|has|have)\\s+not\\s+(?:co-?authored|collaborated)|solo)\\b"
  )

  private val QuotedTitle = Pattern.compile("[\"“]([^\"”]{8,600})[\"”]")
  private val RelationalTerms = Pattern.compile(
    "(?iu)\\bco-?authored with\\b|\\bcollaborated with\\b|\\bworked with\\b|\\bpublished with\\b|" +
      "\\bconnected to\\b|\\bpath (?:from|between|to)\\b|\\b(?:same|different) (?:component|" +
      "community)\\b|\\b(?:top|leading|strongest|highest|most) (?:bridge|connected|collaborat\\w*|" +
      "prolific)\\b|\\bbridge (?:researcher|between)\\b|\\branks? (?:first|second|third|\\d)|" +
      "\\bhops?\\b|\\bk-core\\b|\\bcoreness\\b"
  )

  /**
   * True when a single stated YEAR `n` fits the assertion window `w` (rule 3, single years):
   * "since" or "from" the window's start year, "until", "till" or "through" its end year, or "in"
   * or "during" a year y when the window is y-y. Any other year preposition, a parenthesized year,
   * or another year does not fit, so a value is never attributed to a narrower window than its
   * record.
   */
  def singleYearAllowed(n: ClaimText.Found, w: TimeWindow): Boolean =
    n.role == ClaimText.NumberRole.Year && !n.qualified &&
      (n.cue match {
        case "since" | "from" => n.value == w.startYear.toDouble
        case "until" | "till" | "through" => n.value == w.endYear.toDouble
        case "in" | "during" => w.startYear == w.endYear && n.value == w.startYear.toDouble
        case _ => false
      })

  /** The numbers stated in `text` (claim-text-v1; identifier tokens excluded). */
  def numbers(text: String): Vector[Double] =
    ClaimText.numbers(text).map(_.value).filterNot(_.isNaN)

  private def integerMetric(m: CollaborationMetric): Boolean = m match {
    case CollaborationMetric.AverageCoauthorsPerPaper | CollaborationMetric.WeightedDegree |
        CollaborationMetric.BridgeScore => false
    case _ => true
  }

  private def same(m: CollaborationMetric, stated: Double, actual: Double): Boolean =
    if (integerMetric(m)) stated == actual
    else math.abs(stated - actual) <= 0.005 + 1e-9 * math.abs(actual)

  /** Every identifier the bundle knows (items and the IDs inside their facts). */
  def knownIdentifiers(bundle: EvidenceBundle, facts: Iterable[Fact]): Set[String] = {
    val items = bundle.graphEvidence ++ bundle.semanticContext
    val fromItems = items.flatMap(e =>
      Vector(e.evidenceId, e.referenceId) ++ e.researcherIds ++ e.workId ++ e.chunkId
    )
    val fromFacts = facts.toVector.flatMap {
      case m: MetricFact =>
        Vector(m.researcherId, m.metricVersion, m.componentId) ++ m.communityId ++
          m.maximumTeamWorkIds ++ m.unexpandedTeamWorkIds ++ m.bridgeMetricName
      case e: EdgeFact =>
        Vector(e.edgeId, e.researcherA, e.researcherB, e.policyVersion) ++ e.representativeWorkIds
      case p: PathFact =>
        Vector(p.pathRef, p.policyVersion) ++ p.researcherPath ++ p.edgeIds ++
          p.unexpandedTeamWorkIds
      case p: PublicationFact => Vector(p.workId) ++ p.edgeIds ++ p.maximumTeamOf
      case c: CommunityViewFact =>
        Vector(c.researcherId) ++ c.communityId ++ c.sameCommunityCoauthorIds ++
          c.crossCommunityCoauthorIds ++ c.unclassifiedCoauthorIds ++
          c.neighborCommunities.map(_.communityId) ++ c.unexpandedTeamWorkIds
      case i: IdentityFact =>
        Vector(i.researcherId, i.erPolicyVersion, i.erRunId) ++ i.sourceIds ++
          i.affiliations.map(_.institutionId) ++ i.coauthorIds
      case m: NameMarkerFact =>
        Vector(m.markerId, m.erPolicyVersion, m.erRunId) ++ m.researcherId
    }
    (fromItems ++ fromFacts ++ Vector(bundle.bundleId, bundle.graphRunId, bundle.builderVersion))
      .filter(_.nonEmpty).toSet
  }

  def verify(bundle: EvidenceBundle, claims: Vector[SynthClaim]): Vector[ClaimVerdict] = {
    val facts = EvidenceBuilder.facts(bundle)
    val all = facts.values.toVector
    val ctx = Context(
      facts,
      bundle.evidenceIds.toSet,
      bundle.semanticContext.map(e => e.evidenceId -> e).toMap,
      Facts.names(all),
      facts.values.collect { case i: IdentityFact => i.affiliations.flatMap(_.name) }.flatten
        .toVector.distinct,
      knownIdentifiers(bundle, facts.values),
      bundle.resolvedResearcherIds.toSet,
      bundle.semanticContext.flatMap(_.text).flatMap(lowerWordsOf).toSet,
      Completeness(facts.toVector.sortBy(_._1))
    )
    claims.map(c => verifyClaim(c, ctx))
  }

  /**
   * The facts that show the joint count of `e` is exact (rule 5): an in-window metric record of an
   * endpoint with complete degree measures, or a structurally complete in-window path through the
   * edge (its whole component then holds no left-out work). A left-out work is missing from a
   * pair's count only when both researchers are its members, so one complete endpoint suffices. The
   * verifier applies it only to the facts a claim cites (R2-2).
   */
  private def edgeCountEvidence(e: EdgeFact, facts: Vector[Fact]): Vector[Fact] =
    facts.filter {
      case m: MetricFact =>
        e.endpoints.contains(m.researcherId) && m.window == e.window && m.degreeMeasuresComplete
      case p: PathFact =>
        p.window == e.window && p.edgeIds.contains(e.edgeId) && p.structurallyComplete
      case _ => false
    }

  /**
   * The completeness knowledge of the whole bundle (rule 5). Every rule here only restricts a claim
   * or explains a restriction: absence wording is refused for a researcher known incomplete, and
   * the reason of a lower-bound joint count names the incomplete endpoint records and the uncited
   * evidence that would make it exact. Nothing here makes a check SUPPORTED or a claim VERIFIED:
   * the upgrade of a joint count to exact reads only the claim's cited facts
   * ([[edgeCountEvidence]]), so an uncited fact can never make a claim stronger.
   */
  private final case class Completeness(keyed: Vector[(String, Fact)]) {
    private val metrics: Vector[MetricFact] = keyed.collect { case (_, m: MetricFact) => m }
    private val paths: Vector[PathFact] = keyed.collect { case (_, p: PathFact) => p }
    private val views: Vector[CommunityViewFact] =
      keyed.collect { case (_, v: CommunityViewFact) => v }

    /** Researchers with any incomplete measure in the bundle (records, path endpoints, views). */
    lazy val incompleteResearchers: Set[String] =
      (metrics.filter(_.incomplete).map(_.researcherId) ++ paths.flatMap(_.incompleteEndpoints) ++
        views.filter(!_.structuralMeasuresComplete).map(_.researcherId)).toSet

    /**
     * The evidence IDs of the bundle facts that would show the joint count of `e` is exact if the
     * claim cited them (used only in the reason of a lower-bound count).
     */
    def edgeCountEvidenceIds(e: EdgeFact): Vector[String] = {
      val shows = edgeCountEvidence(e, keyed.map(_._2)).toSet
      keyed.collect { case (k, f) if shows.contains(f) => k }.distinct
    }

    /** The in-window records of the endpoints of `e` that show incomplete degree measures. */
    def edgeIncompleteEndpoints(e: EdgeFact): Vector[MetricFact] =
      metrics.filter(m =>
        e.endpoints.contains(m.researcherId) && m.window == e.window && !m.degreeMeasuresComplete
      )
  }

  private final case class Context(
      facts: Map[String, Fact],
      known: Set[String],
      semantic: Map[String, scholarchain.core.model.EvidenceItem],
      names: Map[String, String],
      affiliationNames: Vector[String],
      knownIds: Set[String],
      resolved: Set[String],
      lowerWords: Set[String],
      completeness: Completeness
  )

  private def citedWorks(cited: Vector[Fact]): Set[String] = cited.flatMap {
    case p: PublicationFact => Vector(p.workId)
    case e: EdgeFact => e.representativeWorkIds
    case m: MetricFact => m.maximumTeamWorkIds ++ m.unexpandedTeamWorkIds
    case p: PathFact => p.unexpandedTeamWorkIds
    case v: CommunityViewFact => v.unexpandedTeamWorkIds
    case _ => Vector.empty
  }.toSet

  private def verifyClaim(c: SynthClaim, ctx: Context): ClaimVerdict = {
    val kept = c.evidenceIds.filter(ctx.known.contains)
    val rejected = c.evidenceIds.filterNot(ctx.known.contains)
    val cited: Vector[Fact] = kept.flatMap(ctx.facts.get)
    val citedSemantic = kept.flatMap(ctx.semantic.get)
    val checked = c.assertions.map(a => check(a, cited, citedSemantic.nonEmpty, ctx.completeness))
    val checks = checked.map(_._1)
    // The facts the backing checks actually read (O1). A merely cited fact covers no one; of the
    // used facts, only a community view's cross-community coauthors and a lone PUBLICATION's
    // largest-team researchers add to the researchers the text may name (rule 3).
    val usedFacts = checked.flatMap(_._2).distinct
    val reasons = Vector.newBuilder[String]
    if (rejected.nonEmpty) reasons +=
      s"cited unknown evidence IDs (removed): ${rejected.mkString(", ")}"
    checks.filter(_.outcome != Supported).foreach(ch => reasons += s"${ch.kind}: ${ch.reason}")
    val backing = c.assertions.zip(checks).collect { case (a, ch) if ch.backs => a }
    val descriptive = c.assertions.isEmpty

    // Rule 0: the shape of the claim and of each assertion (also enforced by decode).
    val shape = c.assertions.flatMap(AnswerSynthesisAgent.requirements) ++
      AnswerSynthesisAgent.claimShape(c.assertions)
    if (shape.nonEmpty) reasons += "malformed claim: " + shape.distinct.mkString("; ")

    // Rule 3: text checks. Each number is checked in its role (claim-text-v1).
    val ids = ClaimText.identifiers(c.text, ctx.knownIds)
    val titles = {
      val m = QuotedTitle.matcher(c.text)
      val b = Vector.newBuilder[String]
      while (m.find()) b += m.group(1)
      b.result()
    }
    // A PUBLICATION's year backs a stated year only when the text names that publication, by its
    // work ID or its quoted title (R1), so a publication year never narrows a windowed count.
    val textWorks = ids.filter(WorkId.isValid).toSet
    val quotedKeys = titles.map(TitleKey.of).toSet
    def namesWork(a: SynthAssertion): Boolean = a.workId.exists { w =>
      textWorks.contains(w) || cited.exists {
        case p: PublicationFact if p.workId == w =>
          p.title.exists(t => quotedKeys.contains(TitleKey.of(t)))
        case _ => false
      }
    }
    val found = ClaimText.numbers(c.text, ctx.knownIds)
    val allowed = allowedNumbers(backing, cited, namesWork)
    def backedBy(n: ClaimText.Found, vs: Vector[Double]) =
      !n.qualified && !n.value.isNaN && vs.exists(a => math.abs(a - n.value) <= 0.005)
    // A single year with a windowed assertion (F3): only "since/from <start>", "until/through/till
    // <end>", or "in/during <y>" for a one-year window y-y; a publication's year only from its
    // PUBLICATION assertion, and only when the text names that work (R1).
    val windows = backing.flatMap(_.window).distinct
    val publicationYears =
      backing.filter(a => a.kind == Publication && namesWork(a)).flatMap(_.value)
    def yearBacked(n: ClaimText.Found): Boolean =
      if (windows.isEmpty) backedBy(n, allowed.years)
      else
        backedBy(n, publicationYears) || windows.exists(w => singleYearAllowed(n, w))
    val unbacked = found.filter { n =>
      n.role match {
        case ClaimText.NumberRole.WindowBound => n.qualified
        case ClaimText.NumberRole.Rank => !backedBy(n, allowed.ranks)
        case ClaimText.NumberRole.Year => !yearBacked(n)
        case _ => !backedBy(n, allowed.counts)
      }
    }
    if (unbacked.nonEmpty)
      reasons += "the text states numbers its backed assertions do not hold: " +
        unbacked.map(n =>
          if (n.value.isNaN) "a magnitude word"
          else if (n.qualified) s"${fmt(n.value)} (with a unit or multiplier)"
          else s"${fmt(n.value)} (as a ${n.role.toLowerCase(java.util.Locale.ROOT)})"
        ).distinct.mkString(", ")
    val allowedWindows: Set[TimeWindow] =
      (backing.flatMap(_.window) ++
        (if (descriptive) cited.flatMap(factWindow) else Vector.empty) ++
        cited.collect {
          case e: EdgeFact
              if e.firstCollaborationYear.isDefined && e.lastCollaborationYear.isDefined =>
            TimeWindow(e.firstCollaborationYear.get, e.lastCollaborationYear.get)
        }).toSet
    val badWindows = ClaimText.windows(c.text, ctx.knownIds).filterNot(allowedWindows.contains)
    if (badWindows.nonEmpty)
      reasons += "the text states a window its assertions do not use: " +
        badWindows.map(QueryPlanner.show).distinct.mkString(", ")
    // Researchers the text may name (O1, FU-1, FU-2), by claim subject:
    //   - a single-researcher value or rank claim: that researcher, and the cross-community
    //     coauthors of the community view a backing CROSS_COMMUNITY_COAUTHORS or
    //     NEIGHBOR_COMMUNITIES check used (never its same-community or unclassified coauthors);
    //     nothing else, so no other assertion or fact can lend it a researcher;
    //   - any other claim with assertions: the researchers of its assertions (the pair, the path
    //     nodes, the identity), and, only when no assertion names a researcher and it has exactly
    //     one PUBLICATION, the researchers whose largest team that backed publication is;
    //   - a claim without assertions: the researchers of its cited graph facts and the resolved
    //     researchers.
    val valueOwners =
      c.assertions.filter(a => SingleValue.contains(a.kind)).flatMap(_.researcherIds).distinct
    val assertionResearchers =
      c.assertions.flatMap(a => a.researcherIds ++ a.path.getOrElse(Vector.empty)).distinct
    val covered: Set[String] =
      if (descriptive) cited.flatMap(f => factResearchers(Some(f))).toSet ++ ctx.resolved
      else if (valueOwners.nonEmpty)
        (valueOwners ++ usedFacts.collect {
          case v: CommunityViewFact if valueOwners.contains(v.researcherId) =>
            v.crossCommunityCoauthorIds
        }.flatten).toSet
      else if (assertionResearchers.nonEmpty) assertionResearchers.toSet
      else if (c.assertions.count(_.kind == Publication) == 1)
        usedFacts.collect { case p: PublicationFact => p.maximumTeamOf }.flatten.toSet
      else Set.empty
    // A single-researcher value or rank must be credited by name (FU-1): the text names its
    // researcher by researcher ID, or by a full name or a single name word that no other
    // researcher of the bundle shares (an ambiguous name needs the ID).
    val claimSurnames = ClaimText.surnameTokens(c.text, ctx.knownIds)
    def unambiguous(r: String, matches: String => Boolean): Boolean =
      !ctx.names.exists { case (o, n) => o != r && matches(n) }
    val unnamedOwners = valueOwners.filterNot { r =>
      ids.contains(r) || ctx.names.get(r).exists { n =>
        (ClaimText.mentions(c.text, n) && unambiguous(r, m => TitleKey.of(m) == TitleKey.of(n))) ||
        claimSurnames.exists(w =>
          ClaimText.mentions(n, w) && unambiguous(r, m => ClaimText.mentions(m, w))
        )
      }
    }
    if (unnamedOwners.nonEmpty)
      reasons += "the text does not name the researcher its value or rank is about (by full " +
        s"name, an unambiguous single name, or researcher ID): ${unnamedOwners.mkString(", ")}"
    val named = ctx.names.toVector.filter { case (_, n) =>
      n.length >= 4 && ClaimText.mentions(c.text, n)
    }
    val uncoveredNames = named.groupBy(_._2).toVector.collect {
      case (n, ids) if !ids.exists { case (id, _) => covered.contains(id) } => n
    }
    val uncoveredIds = ids.filter(ResearcherId.isValid).filterNot(covered.contains).distinct
    val outsideNames = ClaimText.personSpans(c.text, ctx.knownIds).filterNot { span =>
      ctx.names.values.exists(n => ClaimText.mentions(span, n)) ||
      ctx.affiliationNames.exists(n => ClaimText.mentions(span, n) || ClaimText.mentions(n, span))
    }
    if (uncoveredNames.nonEmpty || uncoveredIds.nonEmpty)
      reasons += "the text names researchers outside its evidence (not the subject of its " +
        "assertions, nor a cross-community coauthor of its community view or a largest-team " +
        "researcher of its publication): " +
        (uncoveredNames.sorted ++ uncoveredIds).mkString(", ")
    if (outsideNames.nonEmpty)
      reasons += "the text names people who are not in the evidence bundle: " +
        outsideNames.mkString(", ")
    // Single surname-like words: a word of a bundle name must belong to a covered researcher;
    // any other one must be a known term (a word the bundle's semantic text or the claim itself
    // uses in lower case, or a word of an affiliation).
    val claimLower = lowerWordsOf(c.text)
    val surnames = ClaimText.surnameTokens(c.text, ctx.knownIds).filterNot { w =>
      val lw = ClaimText.key(w).trim
      val owners = ctx.names.collect { case (rid, n) if ClaimText.mentions(n, w) => rid }
      if (owners.nonEmpty) owners.exists(covered.contains)
      else
        ctx.affiliationNames.exists(n => ClaimText.mentions(n, w)) ||
        ctx.lowerWords.contains(lw) || claimLower.contains(lw)
    }
    if (surnames.nonEmpty)
      reasons += "the text names a person by a single name that is not a researcher of its " +
        s"evidence: ${surnames.mkString(", ")}"
    val works = citedWorks(cited)
    val badWorks = ids.filter(WorkId.isValid).filterNot(works.contains).distinct
    if (badWorks.nonEmpty)
      reasons += s"the text names works that are not in its evidence: ${badWorks.mkString(", ")}"
    val citedTitles =
      cited.collect { case p: PublicationFact => p.title }.flatten.map(TitleKey.of).toSet
    val badTitles = titles.filterNot(t => citedTitles.contains(TitleKey.of(t)))
    if (badTitles.nonEmpty) reasons += "the text quotes a title that is not a cited publication"
    val measures = ClaimText.measures(c.text, ctx.knownIds)
    val unboundMeasures =
      if (descriptive) measures -- ClaimText.Measure.Generic
      else {
        val legit = c.assertions.zip(checks).collect {
          case (a, ch) if ch.outcome != Conflicting => ClaimText.legitimate(a)
        }.flatten.toSet
        measures -- legit
      }
    if (unboundMeasures.nonEmpty)
      reasons +=
        (if (descriptive) "a statement without typed assertions names graph measures: "
         else "the text talks about measures its assertions do not state: ") +
          unboundMeasures.map(_.label).toVector.sorted.mkString(", ")
    // A stated count is bound to its measure: the text must name what the one count-bearing
    // assertion counts, and may name no measure other than that assertion's (and its rank's).
    val statedCount = found.exists(_.role == ClaimText.NumberRole.Count)
    val countAssertion = c.assertions.find(AnswerSynthesisAgent.countBearing)
    val countUnbound = statedCount && countAssertion.exists { ca =>
      val own = ClaimText.legitimate(ca) ++
        c.assertions.filter(_.kind == RankPosition).flatMap(ClaimText.legitimate)
      (measures & ClaimText.countMeasures(ca)).isEmpty || (measures -- own).nonEmpty
    }
    if (countUnbound)
      reasons += "the text states a count without binding it to the measure of its assertion " +
        s"(${countAssertion.map(ca => ca.metric.map(_.wire).getOrElse(ca.kind)).getOrElse("")})"
    // The structural count backstop (F1): a text that names the measure of its count-bearing
    // assertion must state that assertion's verified value as a COUNT, so a count in words the
    // extractor cannot read ("many", "several", "dozens of") is never VERIFIED.
    val countMissing = countAssertion.exists { ca =>
      (measures & ClaimText.countMeasures(ca)).nonEmpty &&
      !found.exists(n => n.role == ClaimText.NumberRole.Count && backedBy(n, allowed.counts))
    }
    if (countMissing)
      reasons += "the text names the measure of its count assertion but does not state its " +
        "verified value as a number"
    // Implied ranks (F2): superlative, ordinal and comparative wording states a rank, which only
    // a backed RANK_POSITION with that rank supports.
    val badRanks = ClaimText.impliedRanks(c.text, ctx.knownIds).filterNot(ir =>
      ir.rank.exists(k => allowed.ranks.contains(k.toDouble))
    )
    if (badRanks.nonEmpty)
      reasons += "the text implies a rank its RANK_POSITION does not hold: " +
        badRanks.map(ir =>
          s"\"${ir.phrase}\" (${ir.rank.map(k => s"rank $k").getOrElse("not checkable")})"
        ).distinct.mkString(", ")
    val relationalFromVectors =
      descriptive && cited.isEmpty && citedSemantic.nonEmpty &&
        RelationalTerms.matcher(c.text).find()
    if (relationalFromVectors)
      reasons += "the text states a graph relation supported only by vector-similarity context"
    // Rule 5, text: a lower bound or inexact value is never restated as exact, and an absence of
    // collaboration or connection is never stated for a researcher with incomplete measures.
    val plainText = ClaimText.withoutIdentifiers(c.text, ctx.knownIds)
    val bounded = checks.filter(ch => ch.incomplete && ch.backs)
    val statesExact = bounded.nonEmpty &&
      (ExactWording.matcher(plainText).find() ||
        (bounded.exists(_.kind != Path) && CapWording.matcher(plainText).find()))
    if (statesExact)
      reasons += "the text states a lower-bound or inexact value as exact; works above the " +
        "pair-expansion limit are left out of the coauthor graph"
    val claimResearchers = covered ++ valueOwners ++ assertionResearchers
    val absentFor = IdOrdering.canonicalSet(
      claimResearchers.filter(ctx.completeness.incompleteResearchers.contains).toVector
    )
    val statesAbsence = absentFor.nonEmpty && AbsenceWording.matcher(plainText).find()
    if (statesAbsence)
      reasons +=
        "the text states an absence of collaboration or connection for researchers whose " +
          "coauthor-graph measures leave out works above the pair-expansion limit: " +
          absentFor.mkString(", ")
    val textFails = unbacked.nonEmpty || badWindows.nonEmpty || uncoveredNames.nonEmpty ||
      unnamedOwners.nonEmpty ||
      uncoveredIds.nonEmpty || outsideNames.nonEmpty || surnames.nonEmpty || badWorks.nonEmpty ||
      badTitles.nonEmpty || unboundMeasures.nonEmpty || countUnbound || countMissing ||
      badRanks.nonEmpty || relationalFromVectors || statesExact || statesAbsence

    val status =
      if (shape.nonEmpty) VS.Unsupported
      else if (checks.exists(_.outcome == Conflicting) && kept.nonEmpty) VS.Conflicting
      else if (kept.isEmpty) VS.Unsupported
      else if (!descriptive && !checks.exists(_.backs)) VS.Unsupported
      else if (textFails) VS.Unsupported
      else if (checks.exists(ch => ch.outcome == Missing || ch.outcome == Partial))
        VS.PartiallySupported
      else if (descriptive) {
        reasons +=
          "descriptive statement: its evidence exists but its wording is not machine-checkable"
        VS.PartiallySupported
      } else if (rejected.nonEmpty) VS.PartiallySupported
      else VS.Verified
    if (kept.isEmpty && c.evidenceIds.isEmpty) reasons += "cites no evidence"
    ClaimVerdict(
      c.claimId,
      c.text,
      status,
      kept,
      rejected,
      checks,
      reasons.result(),
      (allowed.counts ++ allowed.ranks ++ allowed.years).distinct
    )
  }

  private val LowerWord =
    Pattern.compile(
      "(?<![\\p{L}\\p{N}])(\\p{Ll}[\\p{Ll}\\p{M}'’\\-]*)",
      Pattern.UNICODE_CHARACTER_CLASS
    )

  /** The words a text uses in lower case (as comparison keys). */
  private def lowerWordsOf(text: String): Set[String] = {
    val m = LowerWord.matcher(Option(text).getOrElse(""))
    val b = Set.newBuilder[String]
    while (m.find()) b += ClaimText.key(m.group(1)).trim
    b.result()
  }

  private def fmt(d: Double): String =
    if (d == math.rint(d)) d.toLong.toString else d.toString

  private def factWindow(f: Fact): Option[TimeWindow] = f match {
    case m: MetricFact => Some(m.window)
    case e: EdgeFact => Some(e.window)
    case p: PathFact => Some(p.window)
    case c: CommunityViewFact => Some(c.window)
    case _ => None
  }

  /**
   * The researchers of a cited fact, for the coverage of a claim without assertions only. Such a
   * claim may not state a graph measure (so not a cross-community count either), which is why a
   * community view's same-community coauthors are included here and never for an assertion.
   */
  private def factResearchers(f: Option[Fact]): Vector[String] = f.toVector.flatMap {
    case m: MetricFact => Vector(m.researcherId)
    case e: EdgeFact => Vector(e.researcherA, e.researcherB)
    case p: PathFact => p.researcherPath
    case c: CommunityViewFact => c.researcherId +:
        (c.sameCommunityCoauthorIds ++ c.crossCommunityCoauthorIds)
    case i: IdentityFact => Vector(i.researcherId)
    case p: PublicationFact => p.maximumTeamOf
    case m: NameMarkerFact => m.researcherId.toVector
  }

  /** The numbers a claim may state, by role (see [[allowedNumbers]]). */
  private final case class Allowed(
      counts: Vector[Double],
      ranks: Vector[Double],
      years: Vector[Double]
  )

  /**
   * The numbers a claim may state, each only in its role and each only from the field its
   * assertion's check actually verified (`as` are the backing assertions):
   *   - counts: the verified count of the claim's one count-bearing assertion (METRIC_VALUE value;
   *     COAUTHOR_EDGE value; PATH value, or its hop count when the value is null, since the check
   *     verifies the exact node sequence; the size or community-view value);
   *   - ranks: the rank of a RANK_POSITION;
   *   - years: with a PUBLICATION that states a year and that the text names (by work ID or quoted
   *     title, `namesWork`), that year only; otherwise the window bounds of the assertions and the
   *     first and last collaboration years of cited edges (for a claim without assertions: also the
   *     windows and years of its cited facts). With a windowed assertion the verifier uses
   *     [[singleYearAllowed]] instead.
   * Window years never back a count or a rank.
   */
  private def allowedNumbers(
      as: Vector[SynthAssertion],
      cited: Vector[Fact],
      namesWork: SynthAssertion => Boolean
  ): Allowed = {
    val counts = as.filter(AnswerSynthesisAgent.countBearing).flatMap { a =>
      if (a.kind == Path) a.value.orElse(a.path.map(_.size - 1.0)).toVector
      else a.value.toVector
    }
    val ranks = as.filter(_.kind == RankPosition).flatMap(_.rank.map(_.toDouble))
    val pubYears = as.filter(a => a.kind == Publication && namesWork(a)).flatMap(_.value)
    val years =
      if (pubYears.nonEmpty) pubYears
      else {
        val descriptive = as.isEmpty
        val windows = as.flatMap(_.window.toVector.flatMap(w => Vector(w.startYear, w.endYear)))
        val factYears = cited.flatMap {
          case m: MetricFact if descriptive => Vector(m.window.startYear, m.window.endYear)
          case e: EdgeFact =>
            (if (descriptive) Vector(e.window.startYear, e.window.endYear) else Vector.empty) ++
              e.firstCollaborationYear ++ e.lastCollaborationYear
          case p: PathFact if descriptive => Vector(p.window.startYear, p.window.endYear)
          case p: PublicationFact if descriptive => p.year.toVector
          case c: CommunityViewFact if descriptive => Vector(c.window.startYear, c.window.endYear)
          case _ => Vector.empty
        }
        (windows ++ factYears).map(_.toDouble)
      }
    Allowed(counts.distinct, ranks.distinct, years.distinct)
  }

  private def vectorOnly(hasSemantic: Boolean, what: String): AssertionCheck =
    AssertionCheck(
      "",
      Missing,
      if (hasSemantic)
        s"$what is cited only by vector-similarity context, which is not graph evidence"
      else s"no cited graph evidence for $what"
    )

  /**
   * The check of one assertion against the cited facts, with the facts the check actually read to
   * reach its outcome (the record of the assertion's researcher and window, the edge, the exact
   * path, the community view, the publication or the identity). Only the facts of a backing check
   * (SUPPORTED or PARTIAL) are returned: a backed community view lends its cross-community
   * coauthors, and a claim's one backed PUBLICATION its largest-team researchers, to the
   * researchers its text may name (rule 3, researchers).
   */
  /**
   * The measures that can only grow when the left-out works are added (rule 5): adding edges never
   * lowers a distinct coauthor count, a weighted degree, a coreness or a component size, so their
   * stored value of an incomplete record is a lower bound. Bridge score and community labels move
   * in either direction: their stored value is only "not exact".
   */
  private def lowerBound(m: CollaborationMetric): Boolean = m match {
    case CollaborationMetric.DistinctCoauthorCount | CollaborationMetric.WeightedDegree |
        CollaborationMetric.Coreness => true
    case _ => false
  }

  /**
   * The check of a stated value against the stored value of an incomplete measure (rule 5).
   *   - `disproved`: the omission proves the stored value is below the true value (an isolation
   *     value of a researcher who shares a left-out work with another resolved researcher), so
   *     stating it CONFLICTS;
   *   - the stored value: PARTIAL, labelled as a lower bound (or as not exact) with the omission;
   *   - a lower bound and a larger stated value: MISSING (the evidence cannot confirm it);
   *   - anything else CONFLICTS with the record.
   */
  private def incompleteValue(
      kind: String,
      what: String,
      stated: Double,
      stored: Double,
      matches: (Double, Double) => Boolean,
      isLowerBound: Boolean,
      disproved: Boolean,
      omission: String
  ): AssertionCheck =
    if (matches(stated, stored) && disproved)
      AssertionCheck(
        kind,
        Conflicting,
        s"states $what = ${fmt(stated)}, but $omission, shared with at least one other resolved " +
          s"researcher, so the true value is above ${fmt(stored)}",
        incomplete = true
      )
    else if (matches(stated, stored))
      AssertionCheck(
        kind,
        Partial,
        (if (isLowerBound)
           s"lower bound: the true $what is at least ${fmt(stored)}, not exactly ${fmt(stored)}"
         else s"not exact: $what = ${fmt(stored)} was computed on a coauthor graph without " +
           "those works") + s", because $omission",
        incomplete = true
      )
    else if (isLowerBound && stated > stored)
      AssertionCheck(
        kind,
        Missing,
        s"states $what = ${fmt(stated)}; the record holds only the lower bound ${fmt(stored)}, " +
          s"because $omission",
        incomplete = true
      )
    else
      AssertionCheck(
        kind,
        Conflicting,
        s"states $what = ${fmt(stated)}; the record holds ${fmt(stored)}" +
          (if (isLowerBound) " as a lower bound" else ""),
        incomplete = true
      )

  private def check(
      a: SynthAssertion,
      cited: Vector[Fact],
      hasSemantic: Boolean,
      comp: Completeness
  ): (AssertionCheck, Vector[Fact]) = {
    var used: Vector[Fact] = Vector.empty
    def use[F <: Fact](f: F): F = { used = used :+ f; f }
    val metrics = cited.collect { case m: MetricFact => m }
    val r0 = a.researcherIds.headOption.getOrElse("")
    def wrongWindow(found: TimeWindow) =
      AssertionCheck(
        a.kind,
        Conflicting,
        s"the cited record is for window ${QueryPlanner.show(found)}, the claim states " +
          a.window.map(QueryPlanner.show).getOrElse("none")
      )
    val result: AssertionCheck = a.kind match {
      case MetricValue | RankPosition =>
        val mine = metrics.filter(_.researcherId == r0)
        if (mine.isEmpty) vectorOnly(hasSemantic, s"the metric of $r0")
        else
          mine.find(m => a.window.contains(m.window)).map(use) match {
            case None => wrongWindow(mine.head.window)
            case Some(m) =>
              val metric = a.metric.get
              if (a.kind == MetricValue)
                m.value(metric) match {
                  case None =>
                    AssertionCheck(a.kind, Missing, s"${metric.wire} is undefined in the record")
                  case Some(v) if !m.valueComplete(metric) =>
                    incompleteValue(
                      a.kind,
                      metric.wire,
                      a.value.get,
                      v,
                      same(metric, _, _),
                      lowerBound(metric),
                      // Isolation values the omission disproves: a researcher who shares a
                      // left-out work with another resolved researcher has a coauthor there.
                      v == 0.0 && m.unexpandedCoauthorOccurrences > 0 && lowerBound(metric),
                      m.omission
                    )
                  case Some(v) if same(metric, a.value.get, v) =>
                    AssertionCheck(a.kind, Supported, "")
                  case Some(v) =>
                    AssertionCheck(
                      a.kind,
                      Conflicting,
                      s"states ${metric.wire} = ${fmt(a.value.get)}; the record holds ${fmt(v)}"
                    )
                }
              else
                m.ranks.find(_.metric == metric.wire) match {
                  case None =>
                    AssertionCheck(a.kind, Missing, s"no stored ${metric.wire} rank is cited")
                  case Some(e)
                      if a.rank.contains(e.rank) &&
                        (!e.rankingComplete || !m.valueComplete(metric)) =>
                    AssertionCheck(
                      a.kind,
                      Partial,
                      s"not an exact rank: the stored ${metric.wire} ranking orders " +
                        s"${math.max(e.rankingIncompleteValues, 1)} value(s) that are lower " +
                        "bounds or not exact (works above the pair-expansion limit are left " +
                        s"out of the coauthor graph), so rank ${e.rank} is the order of the " +
                        "stored values" +
                        (if (!m.valueComplete(metric)) s"; ${m.omission}" else ""),
                      incomplete = true
                    )
                  case Some(e) if a.rank.contains(e.rank) => AssertionCheck(a.kind, Supported, "")
                  case Some(e) =>
                    AssertionCheck(
                      a.kind,
                      Conflicting,
                      s"states rank ${a.rank.get}; the ranking holds ${e.rank}"
                    )
                }
          }
      case CoauthorEdge =>
        val pair = a.researcherIds.toSet
        val edges = cited.collect { case e: EdgeFact if e.endpoints == pair => e }
        if (edges.isEmpty) vectorOnly(hasSemantic, "the coauthor edge")
        else
          edges.find(e => a.window.contains(e.window)).map(use) match {
            case None => wrongWindow(edges.head.window)
            case Some(e) if a.value.exists(_ != e.jointPublicationCount.toDouble) =>
              AssertionCheck(
                a.kind,
                Conflicting,
                s"states ${fmt(a.value.get)} joint publications; the edge holds ${e.jointPublicationCount}"
              )
            // The count is exact only through completeness evidence the claim itself cites (R2-2).
            case Some(e) if a.value.isDefined =>
              edgeCountEvidence(e, cited).headOption match {
                case Some(shows) =>
                  use(shows)
                  AssertionCheck(a.kind, Supported, "")
                case None =>
                  val uncited = comp.edgeCountEvidenceIds(e)
                  val known = comp.edgeIncompleteEndpoints(e)
                  AssertionCheck(
                    a.kind,
                    Partial,
                    s"lower bound: ${e.jointPublicationCount} joint publications is a lower " +
                      "bound, not an exact count, because " +
                      (if (uncited.nonEmpty)
                         "the claim cites no metric record or structurally complete path that " +
                           "shows complete coauthor counts for either researcher, so works above " +
                           "the pair-expansion limit may be left out of the count (cite " +
                           s"${uncited.mkString(", ")} with the edge to state it as exact)"
                       else if (known.nonEmpty) known.map(_.omission).mkString("; ") +
                         " (a left-out work both researchers are members of is not counted)"
                       else
                         "no metric record or structurally complete path of the evidence shows " +
                           "complete coauthor counts for either researcher, so works above the " +
                           "pair-expansion limit may be left out of the count"),
                    incomplete = true
                  )
              }
            case Some(_) => AssertionCheck(a.kind, Supported, "")
          }
      case Path =>
        val p = a.path.get
        val paths = cited.collect { case x: PathFact => x }
        val exact = paths.filter(x => x.researcherPath == p || x.researcherPath == p.reverse)
        val sameEnds = paths.filter(x =>
          Set(x.researcherPath.head, x.researcherPath.last) == Set(p.head, p.last)
        )
        if (exact.isEmpty && sameEnds.nonEmpty)
          AssertionCheck(a.kind, Conflicting, "the stated hops differ from the cited path")
        else if (exact.isEmpty) vectorOnly(hasSemantic, "the path")
        else
          exact.find(x => a.window.contains(x.window)).map(use) match {
            case None => wrongWindow(exact.head.window)
            case Some(x) if a.value.exists(_ != x.hops.toDouble) =>
              AssertionCheck(
                a.kind,
                Conflicting,
                s"states ${fmt(a.value.get)} hops; the path has ${x.hops}"
              )
            case Some(x) if !x.structurallyComplete =>
              AssertionCheck(
                a.kind,
                Partial,
                s"upper bound: the path exists, but ${x.hops} hops is only an upper bound of the " +
                  "shortest distance, because the structural measures of " +
                  s"${x.incompleteEndpoints.mkString(", ")} leave out works above the " +
                  "pair-expansion limit, through which a shorter path may run" +
                  (if (x.unexpandedTeamWorkIds.isEmpty) ""
                   else
                     s" (left-out works: ${x.unexpandedTeamWorkIds.take(MetricFact.MaxNamedWorks)
                         .mkString(", ")}" +
                       (if (x.unexpandedTeamWorkIds.size > MetricFact.MaxNamedWorks)
                          s" and ${x.unexpandedTeamWorkIds.size - MetricFact.MaxNamedWorks} more"
                        else "") + ")"),
                incomplete = true
              )
            case Some(_) => AssertionCheck(a.kind, Supported, "")
          }
      case SameComponent | DifferentComponent | SameCommunity | DifferentCommunity =>
        val component = a.kind == SameComponent || a.kind == DifferentComponent
        val wantSame = a.kind == SameComponent || a.kind == SameCommunity
        val recs = a.researcherIds.map(id => metrics.filter(_.researcherId == id))
        if (recs.exists(_.isEmpty))
          vectorOnly(hasSemantic, "the component or community of both researchers")
        else {
          val inWindow = recs.map(_.find(m => a.window.contains(m.window)).map(use))
          if (inWindow.exists(_.isEmpty)) wrongWindow(recs.flatten.head.window)
          else {
            val vs =
              inWindow.flatten.map(m => if (component) Some(m.componentId) else m.communityId)
            val incomplete = inWindow.flatten.filter(!_.structuralMeasuresComplete)
            val omission = incomplete.map(_.omission).mkString("; ")
            if (vs.exists(_.isEmpty)) AssertionCheck(a.kind, Missing, "a community is undefined")
            else if ((vs(0) == vs(1)) != wantSame)
              AssertionCheck(
                a.kind,
                Conflicting,
                s"the records hold ${vs.flatten.mkString(" and ")}"
              )
            // SAME_COMPONENT stays exact: adding the left-out edges merges components, never
            // splits them.
            else if (incomplete.isEmpty || a.kind == SameComponent)
              AssertionCheck(a.kind, Supported, "")
            else if (a.kind == DifferentComponent)
              AssertionCheck(
                a.kind,
                Missing,
                "different components cannot be verified: the left-out works may connect them, " +
                  s"because $omission",
                incomplete = true
              )
            else
              AssertionCheck(
                a.kind,
                Partial,
                s"not exact: the community labels were computed on a coauthor graph without the " +
                  s"left-out works, because $omission",
                incomplete = true
              )
          }
        }
      case ComponentSize =>
        val mine = metrics.filter(_.researcherId == r0)
        if (mine.isEmpty) vectorOnly(hasSemantic, s"the component of $r0")
        else
          mine.find(m => a.window.contains(m.window)).map(use) match {
            case None => wrongWindow(mine.head.window)
            case Some(m) if !m.structuralMeasuresComplete =>
              incompleteValue(
                a.kind,
                "component size",
                a.value.get,
                m.componentSize.toDouble,
                _ == _,
                isLowerBound = true,
                // A researcher who shares a left-out work with another resolved researcher is in
                // a component of at least 2.
                disproved = m.componentSize == 1L && m.unexpandedCoauthorOccurrences > 0,
                m.omission
              )
            case Some(m) if a.value.contains(m.componentSize.toDouble) =>
              AssertionCheck(a.kind, Supported, "")
            case Some(m) =>
              AssertionCheck(
                a.kind,
                Conflicting,
                s"states a component of ${fmt(a.value.get)}; the record holds ${m.componentSize}"
              )
          }
      case CommunitySize =>
        val mine = metrics.filter(_.researcherId == r0)
        if (mine.isEmpty) vectorOnly(hasSemantic, s"the community of $r0")
        else
          mine.find(m => a.window.contains(m.window)).map(use) match {
            case None => wrongWindow(mine.head.window)
            case Some(m) if m.communitySize.isEmpty =>
              AssertionCheck(a.kind, Missing, "the record has no community size")
            case Some(m) if !m.structuralMeasuresComplete =>
              incompleteValue(
                a.kind,
                "community size",
                a.value.get,
                m.communitySize.get.toDouble,
                (x, y) => x == y && x == math.rint(x),
                isLowerBound = false,
                disproved = false,
                m.omission
              )
            case Some(m)
                if a.value.exists(v => m.communitySize.contains(v.toLong) && v == math.rint(v)) =>
              AssertionCheck(a.kind, Supported, "")
            case Some(m) =>
              AssertionCheck(
                a.kind,
                Conflicting,
                s"states a community of ${fmt(a.value.get)}; the record holds ${m.communitySize.get}"
              )
          }
      case CrossCommunityCoauthors | NeighborCommunities =>
        val views = cited.collect { case v: CommunityViewFact if v.researcherId == r0 => v }
        val what =
          if (a.kind == CrossCommunityCoauthors) "cross-community coauthors"
          else "neighbouring communities"
        if (views.isEmpty) vectorOnly(hasSemantic, s"the community view of $r0")
        else
          views.find(v => a.window.contains(v.window)).map(use) match {
            case None => wrongWindow(views.head.window)
            case Some(v) =>
              val actual =
                if (a.kind == CrossCommunityCoauthors) v.crossCommunityCoauthorIds.size
                else v.neighborCommunities.size
              val stated = a.value.get
              val incomplete = !v.structuralMeasuresComplete
              if (stated == actual.toDouble && !v.partial) AssertionCheck(a.kind, Supported, "")
              else if (stated == actual.toDouble)
                AssertionCheck(
                  a.kind,
                  Partial,
                  s"the community view is partial (examined ${v.examined} of ${v.coauthorsSeen} " +
                    s"coauthors read, budget ${v.examinationBudget}, " +
                    s"${v.unclassifiedCoauthorIds.size} without a known community" +
                    (if (v.truncated) ", coauthor list truncated" else "") +
                    (if (v.communityId.isEmpty) ", own community unknown" else "") +
                    (if (incomplete)
                       ", " + MetricFact.omission(
                         v.researcherId,
                         v.unexpandedTeamWorkIds.size.toLong,
                         v.unexpandedTeamWorkIds,
                         None
                       )
                     else "") +
                    s"); $actual $what is a count over the examined coauthors only",
                  incomplete = incomplete
                )
              else if (v.partial && stated > actual.toDouble)
                AssertionCheck(
                  a.kind,
                  Missing,
                  s"states ${fmt(stated)} $what; the partial view shows $actual"
                )
              else
                AssertionCheck(
                  a.kind,
                  Conflicting,
                  s"states ${fmt(stated)} $what; the view holds $actual"
                )
          }
      case Publication =>
        cited.collectFirst { case p: PublicationFact if a.workId.contains(p.workId) => p }
          .map(use) match {
          case None => vectorOnly(hasSemantic, s"publication ${a.workId.get}")
          case Some(p)
              if a.title.exists(t => !p.title.exists(x => TitleKey.of(x) == TitleKey.of(t))) =>
            AssertionCheck(
              a.kind,
              Conflicting,
              "the stated title differs from the publication record"
            )
          case Some(p) if a.value.exists(y => !p.year.contains(y.toInt) || y != math.rint(y)) =>
            AssertionCheck(
              a.kind,
              Conflicting,
              "the stated year differs from the publication record"
            )
          case Some(_) => AssertionCheck(a.kind, Supported, "")
        }
      case Identity =>
        cited.collectFirst { case i: IdentityFact if i.researcherId == r0 => i }.map(use) match {
          case Some(i) if i.status == IdentityFact.Resolved => AssertionCheck(a.kind, Supported, "")
          case Some(_) =>
            AssertionCheck(a.kind, Conflicting, "the identity was not resolved (candidate only)")
          case None => vectorOnly(hasSemantic, s"the identity of $r0")
        }
      case other => AssertionCheck(other, Missing, "unknown assertion kind")
    }
    val out = result.copy(kind = a.kind)
    (out, if (out.backs) used.distinct else Vector.empty)
  }
}

/**
 * Versioned runtime prompts and schemas of the workflow (runtime copies of `prompts/` files). The
 * current versions are used; superseded versions (`...V1`, `...V2`) are kept, registered and
 * checked against their files, but never sent or shown.
 *   - answer-synthesis-v6 (was v5, Phase 14 repair 37): the v5 rules, with the RANKING claim text
 *     naming its researcher by the record's researcherId (metric records carry no names, so the v5
 *     example's full name could never be filled from a RANKING bundle and VERIFIED), the
 *     lower-bound wording of an incomplete record ("at least", and the pair-expansion omission),
 *     and the example rewritten to that form ([[RankingClaimExampleV6]],
 *     [[RankingClaimIncompleteTextV6]]); a copied placeholder claim is now dropped
 *     ([[CopiedExample]]);
 *   - answer-synthesis-v5 (was v4, Phase 14 repair 35): the v4 rules, with researcherIds named as
 *     an array for every kind ("researcherIds with one ID" where v4 said "one researcherId"), the
 *     fields of a RANKING claim spelled out, a field-name paragraph (the exact output field names,
 *     and how the evidence's own names map to them: a record's `researcherId` goes into
 *     `researcherIds`, `evidenceId` into `evidenceIds`, measure fields into metric plus value) and
 *     one literal RANKING claim example with placeholder IDs ([[RankingClaimExampleV5]]). Its
 *     requests also accept the `researcherId` alias ([[AnswerSynthesisAcceptsResearcherIdAlias]]);
 *   - answer-synthesis-v4 (was v3, Phase 14 repair 34, `reply-format-v1`): the v3 rules, plus a
 *     closing reply-format paragraph (the reply is the bare object: first character `{`, last
 *     character `}`, no code fence, no text before or after it, no second object). Its requests
 *     carry the `{` assistant prefill and allow exactly one json fence
 *     ([[AnswerSynthesisPrefillsObjectBrace]], [[AnswerSynthesisAcceptsFencedJson]]);
 *   - answer-synthesis-v3 (was v2, Phase 14 repair 29, `output-size-v1`): the v2 rules, plus a
 *     bounded output: compact one-line JSON, at most `query_plan.claimBudget` claims, one claim per
 *     ranked researcher for a ranking, short claim texts that never echo evidence content, a
 *     one-sentence summary and at most 3 missingEvidence items; assertions leave out unused fields
 *     and a METRIC_VALUE may carry its rank (answer-synthesis-output-v2);
 *   - answer-synthesis-v2 (was v1): tells the model which measures are lower bounds or inexact
 *     (`metric-completeness-v1`) and how to state them;
 *   - metric-glossary-v2 (was v1): says that coauthor-graph measures leave out works above the
 *     pair-expansion limit;
 *   - graph-evidence-v2 (was v1): metric-record-v2, graph-path-v2 and community-view-v2 facts;
 *   - answer-synthesis-output-v2 (was v1): the compact wire form above, with tighter text bounds.
 *     Decoding turns it into exactly the assertions v1 had, so completeness and every claim check
 *     are still decided by the verifier from the evidence, never by the model.
 */
object Prompts {
  import scholarchain.rag.context.PromptFragment

  val AnswerSynthesis: PromptFragment = PromptFragment(
    "answer-synthesis-v6",
    "prompts/answer-synthesis/answer-synthesis-v6.txt",
    PromptTexts.AnswerSynthesisV6
  )

  /**
   * The reply contract of answer-synthesis-v4, v5 and v6 ([[ReplyFormatVersion]]), sent with every
   * synthesis request: the assistant turn is prefilled with the object's opening brace, so the
   * model's text continues the object (the caller puts the brace back before parsing,
   * [[ReplyShape.reassemble]]), and exactly one json (or bare) code fence around exactly one object
   * is unwrapped ([[ReplyShape.FencedJson]]). Every other text before or after the object is still
   * rejected.
   */
  val AnswerSynthesisPrefillsObjectBrace: Boolean = true
  val AnswerSynthesisAcceptsFencedJson: Boolean = true
  val ReplyFormatVersion = "reply-format-v1"

  /**
   * Whether synthesis requests accept the `researcherId` alias (`output-alias-v1`,
   * [[OutputAliases]]): an assertion with a single valid researcher ID under `researcherId` and no
   * `researcherIds` is rewritten to `researcherIds` with that one ID before schema validation, and
   * each rewrite is audited (ALIAS_RESEARCHER_ID). Every other form still fails the schema.
   */
  val AnswerSynthesisAcceptsResearcherIdAlias: Boolean = true

  /**
   * The literal RANKING claim example of answer-synthesis-v5 (shape only; superseded). It is
   * schema-valid answer-synthesis-output-v2, but its evidence ID (`ev-` and 64 zeros) is in no
   * bundle, its researcher ID `sc-researcher:EXAMPLE` fails the researcher ID grammar, and its name
   * is no researcher's, so a copied example is never VERIFIED (FieldNameSuite checks it). Its text
   * names the researcher by a full name, which a RANKING bundle never holds (metric records carry
   * no names), so the template it shows cannot be VERIFIED either; answer-synthesis-v6 replaced it.
   */
  val RankingClaimExampleV5: String =
    """{"claimId":"claim-1","text":"Example Researcher ranks 1 with 42 distinct coauthors in """ +
      """2001-2002.","evidenceIds":["ev-""" + ("0" * 64) + """"],"assertions":[{"kind":""" +
      """"METRIC_VALUE","researcherIds":["sc-researcher:EXAMPLE"],"metric":""" +
      """"DISTINCT_COAUTHOR_COUNT","window":{"startYear":2001,"endYear":2002},"value":42,""" +
      """"rank":1}]}"""

  /**
   * The literal RANKING claim example of answer-synthesis-v6 (shape only). As in v5, its evidence
   * ID, researcher ID, window and numbers are placeholders, but its text names the researcher by
   * the researcher ID: filled from a real metric record (ID, rank, value, window, evidence ID) it
   * is VERIFIED under claim-text-v1 (FieldNameSuite fills it from every record of a top-5 bundle).
   * A claim that copies a placeholder is dropped before verification ([[CopiedExample]]).
   */
  val RankingClaimExampleV6: String =
    """{"claimId":"claim-1","text":"sc-researcher:EXAMPLE ranks 1 with 42 distinct coauthors """ +
      """in 2001-2002.","evidenceIds":["ev-""" + ("0" * 64) + """"],"assertions":[{"kind":""" +
      """"METRIC_VALUE","researcherIds":["sc-researcher:EXAMPLE"],"metric":""" +
      """"DISTINCT_COAUTHOR_COUNT","window":{"startYear":2001,"endYear":2002},"value":42,""" +
      """"rank":1}]}"""

  /**
   * The claim text answer-synthesis-v6 shows for the same example when the record's degree measures
   * are incomplete: the lower bound stated with "at least" and the omission named. Filled from an
   * incomplete record it is PARTIALLY_SUPPORTED (a lower bound is never VERIFIED as exact).
   */
  val RankingClaimIncompleteTextV6: String =
    "sc-researcher:EXAMPLE ranks 1 with at least 42 distinct coauthors in 2001-2002; works above " +
      "the pair-expansion limit are left out."

  val AnswerSynthesisV5: PromptFragment = PromptFragment(
    "answer-synthesis-v5",
    "prompts/answer-synthesis/answer-synthesis-v5.txt",
    PromptTexts.AnswerSynthesisV5
  )

  val AnswerSynthesisV4: PromptFragment = PromptFragment(
    "answer-synthesis-v4",
    "prompts/answer-synthesis/answer-synthesis-v4.txt",
    PromptTexts.AnswerSynthesisV4
  )

  val AnswerSynthesisV3: PromptFragment = PromptFragment(
    "answer-synthesis-v3",
    "prompts/answer-synthesis/answer-synthesis-v3.txt",
    PromptTexts.AnswerSynthesisV3
  )
  val AnswerSynthesisV2: PromptFragment = PromptFragment(
    "answer-synthesis-v2",
    "prompts/answer-synthesis/answer-synthesis-v2.txt",
    PromptTexts.AnswerSynthesisV2
  )
  val MetricGlossary: PromptFragment = PromptFragment(
    "metric-glossary-v2",
    "prompts/answer-synthesis/metric-glossary-v2.txt",
    PromptTexts.MetricGlossaryV2
  )
  val AnswerSynthesisV1: PromptFragment = PromptFragment(
    "answer-synthesis-v1",
    "prompts/answer-synthesis/answer-synthesis-v1.txt",
    PromptTexts.AnswerSynthesisV1
  )
  val MetricGlossaryV1: PromptFragment = PromptFragment(
    "metric-glossary-v1",
    "prompts/answer-synthesis/metric-glossary-v1.txt",
    PromptTexts.MetricGlossaryV1
  )
  val Abstention: PromptFragment = PromptFragment(
    "abstention-v1",
    "prompts/answer-synthesis/abstention-v1.txt",
    PromptTexts.AbstentionV1
  )

  val AnswerSynthesisOutputSchemaPath =
    "prompts/answer-synthesis/answer-synthesis-output-v2.schema.json"
  val AnswerSynthesisOutputSchemaV1Path =
    "prompts/answer-synthesis/answer-synthesis-output-v1.schema.json"
  val GraphEvidenceSchemaPath = "prompts/answer-synthesis/graph-evidence-v2.schema.json"
  val GraphEvidenceSchemaV1Path = "prompts/answer-synthesis/graph-evidence-v1.schema.json"
  val AnswerSynthesisOutputSchemaVersion = "answer-synthesis-output-v2"

  /**
   * The output labels answer-synthesis-output-v2 accepts: its own and, for the transition, the v1
   * label of fixtures written before v2. Both decode identically; the prompt asks for the v2 label.
   */
  val AcceptedOutputSchemaLabels: Vector[String] =
    Vector(AnswerSynthesisOutputSchemaVersion, "answer-synthesis-output-v1")

  lazy val AnswerSynthesisOutputSchema: ujson.Value =
    ujson.read(PromptTexts.AnswerSynthesisOutputSchemaV2)
  lazy val GraphEvidenceSchema: ujson.Value = ujson.read(PromptTexts.GraphEvidenceSchemaV2)

  /** Text artifacts (each byte-identical to its file without the final newline). */
  val Texts: Vector[PromptFragment] =
    Vector(
      AnswerSynthesis,
      MetricGlossary,
      Abstention,
      AnswerSynthesisV5,
      AnswerSynthesisV4,
      AnswerSynthesisV3,
      AnswerSynthesisV2,
      AnswerSynthesisV1,
      MetricGlossaryV1
    )

  /** Schema artifacts: (path, runtime text). */
  val Schemas: Vector[(String, String)] = Vector(
    AnswerSynthesisOutputSchemaPath -> PromptTexts.AnswerSynthesisOutputSchemaV2,
    AnswerSynthesisOutputSchemaV1Path -> PromptTexts.AnswerSynthesisOutputSchemaV1,
    GraphEvidenceSchemaPath -> PromptTexts.GraphEvidenceSchemaV2,
    GraphEvidenceSchemaV1Path -> PromptTexts.GraphEvidenceSchemaV1
  )
}

/**
 * The copied-example guard (`example-guard-v1`). The synthesis prompts (answer-synthesis-v5 and v6)
 * show one literal RANKING claim with placeholders. A claim that copies the example is dropped
 * before verification, so it is never shown to users, not even as a labelled UNSUPPORTED statement:
 * a claim that cites the placeholder evidence ID (`ev-` and 64 zeros), names the placeholder
 * researcher ID `sc-researcher:EXAMPLE` in an assertion or in its text, or has exactly the text of
 * a registered example. The workflow records the count in one code-only audit issue ([[Issue]]);
 * the claim text is never recorded. When every claim was a copy, nothing is verified and the answer
 * abstains (NO_VERIFIED_CLAIM).
 */
object CopiedExample {
  val Version = "example-guard-v1"

  /** The audit issue code of a reply with copied example claims. */
  val Issue = "EXAMPLE_COPIED"

  val PlaceholderEvidenceId: String = "ev-" + ("0" * 64)
  val PlaceholderResearcherId = "sc-researcher:EXAMPLE"

  /** The exact claim texts of every registered example, trimmed. */
  val PlaceholderTexts: Set[String] =
    (Vector(Prompts.RankingClaimExampleV5, Prompts.RankingClaimExampleV6).map(e =>
      ujson.read(e)("text").str
    ) :+ Prompts.RankingClaimIncompleteTextV6).map(_.trim).toSet

  /** True when `c` copies the example (see the object description). */
  def isCopy(c: SynthClaim): Boolean =
    c.evidenceIds.contains(PlaceholderEvidenceId) ||
      c.assertions.exists(a =>
        a.researcherIds.contains(PlaceholderResearcherId) ||
          a.path.exists(_.contains(PlaceholderResearcherId))
      ) ||
      PlaceholderTexts.contains(c.text.trim) ||
      c.text.contains(PlaceholderResearcherId)

  /** The output without its copied example claims, and how many were dropped. */
  def drop(output: SynthesisOutput): (SynthesisOutput, Int) = {
    val (copies, kept) = output.claims.partition(isCopy)
    (output.copy(claims = kept), copies.size)
  }
}
