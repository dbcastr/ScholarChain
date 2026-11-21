package scholarchain.rag.workflow

import java.time.Instant
import java.time.temporal.ChronoUnit

import scholarchain.core.config.{OperationsConfig, RagRuntimeConfig, ScholarChainConfig}
import scholarchain.core.ids.{RunId, VersionLabel}
import scholarchain.core.model.{
  Provenance, QueryAuditRecord, QueryBounds, SourceSnapshot, StageIssue, TimeWindow
}

/**
 * The graph snapshot the runtime reads: the Spark graph run loaded into Neptune and the metric
 * cache, the coauthor-graph policy version of its COAUTHORED_WITH edges, the metric version of its
 * researcher metrics, and the dataset snapshots of its run manifest
 * (`RunManifest.datasetSnapshots`, used as the provenance sources of evidence read from Neptune,
 * whose query results carry no provenance). Services bind it per deployment (Phase 10, from the
 * artifact registry record of the loaded graph and the run ledger manifest); every evidence item
 * and answer records it.
 */
final case class GraphBinding private (
    graphRunId: String,
    graphPolicyVersion: String,
    metricVersion: String,
    sources: Vector[SourceSnapshot]
)

object GraphBinding {
  def of(
      graphRunId: String,
      graphPolicyVersion: String,
      metricVersion: String,
      sources: Vector[SourceSnapshot]
  ): Either[String, GraphBinding] =
    if (!RunId.isValid(graphRunId)) Left("graphRunId must be run-<hex64>")
    else if (!VersionLabel.isValid(graphPolicyVersion)) Left("graphPolicyVersion is not a version")
    else if (!VersionLabel.isValid(metricVersion)) Left("metricVersion is not a version label")
    else if (sources.isEmpty) Left("the graph run's dataset snapshots are required")
    else
      Right(
        GraphBinding(
          graphRunId,
          graphPolicyVersion,
          metricVersion,
          Provenance.canonicalSources(sources)
        )
      )
}

/**
 * The clocks of the workflow. Durations (stage timings, model-attempt latencies, total latency) and
 * the workflow deadline are measured on the monotonic clock only, so a wall-clock step can never
 * produce a negative or inflated duration. The wall clock is read once per query, for the audit
 * record's `recordedAt` (data only, never an input to an ID or hash).
 */
trait WorkflowClock {

  /** A monotonic reading in nanoseconds (only differences are meaningful). */
  def monotonicNanos(): Long

  /** The current UTC instant (wall clock). */
  def now(): Instant
}

object WorkflowClock {

  /** `System.nanoTime` for durations and `Instant.now` for the record time. */
  val system: WorkflowClock = new WorkflowClock {
    def monotonicNanos(): Long = System.nanoTime()
    def now(): Instant = Instant.now()
  }

  /** `recordedAt` text: the UTC instant at millisecond precision, `YYYY-MM-DDTHH:MM:SS[.fff]Z`. */
  def recordedAt(i: Instant): String = i.truncatedTo(ChronoUnit.MILLIS).toString
}

/**
 * Stage durations on the monotonic clock, robust to a clock that does not advance or steps back:
 * each stage takes the non-negative time since the previous mark (the latest reading seen), and
 * durations are floored to whole milliseconds, so the sum of the stage timings never exceeds the
 * total latency (`elapsedMillis`), as `query-audit-v2` requires.
 */
final class StageClock(clock: WorkflowClock) {
  private val started: Long = clock.monotonicNanos()
  private var latest: Long = started
  private var lastMark: Long = started
  private val marks = scala.collection.mutable.ArrayBuffer.empty[(String, Long)]

  private def read(): Long = synchronized {
    val n = clock.monotonicNanos()
    if (n > latest) latest = n
    latest
  }

  /** Ends the current stage. Stage names follow `query-audit-v2` (`[a-z][a-z0-9-]{0,63}`). */
  def mark(stage: String): Unit = {
    val n = read()
    synchronized {
      marks += stage -> math.max(0L, (n - lastMark) / 1000000L)
      lastMark = n
    }
  }

  def elapsedMillis: Long = math.max(0L, (read() - started) / 1000000L)

  def timings: Vector[(String, Long)] = synchronized(marks.toVector)
}

/**
 * Issues recorded by the workflow (`core` StageIssue, `query-audit-v2`): the stage name, a stable
 * code and a single-line message. Messages often carry store or model error text, so every issue is
 * sanitized when it is made: control characters (including line breaks) become spaces, runs of
 * whitespace collapse, and the message is cut to at most 300 code points (never inside a surrogate
 * pair); an empty message becomes the code. Codes are upper-cased with other characters mapped to
 * `_`; stage names are lower-cased likewise. The result always passes the audit validator.
 */
object Issues {
  val MaxMessageCodePoints: Int = QueryAuditRecord.MaxIssueMessageCodePoints

  def message(raw: String): String = {
    val cps = Option(raw).getOrElse("").codePoints().toArray.map { cp =>
      if (Character.isISOControl(cp) || Character.isWhitespace(cp) || Character.isSpaceChar(cp))
        ' '.toInt
      else cp
    }
    val oneLine = new String(cps, 0, cps.length).trim.replaceAll(" +", " ")
    val n = oneLine.codePointCount(0, oneLine.length)
    if (n <= MaxMessageCodePoints) oneLine
    else oneLine.substring(0, oneLine.offsetByCodePoints(0, MaxMessageCodePoints)).trim
  }

  private def token(raw: String, upper: Boolean, fallback: String): String = {
    val s = Option(raw).getOrElse("")
    val mapped = s.map { ch =>
      val c = if (upper) ch.toUpper else ch.toLower
      val ok =
        if (upper) (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'
        else (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-'
      if (ok) c else if (upper) '_' else '-'
    }.take(64)
    if (mapped.nonEmpty && mapped.head.isLetter) mapped else fallback
  }

  def code(raw: String): String = token(raw, upper = true, "ISSUE")
  def stage(raw: String): String = token(raw, upper = false, "workflow")

  def of(stage: String, code: String, message: String): StageIssue = {
    val c = Issues.code(code)
    val m = Issues.message(message)
    StageIssue(Issues.stage(stage), c, if (m.isEmpty) c else m)
  }

  /** Idempotent: an already sanitized issue is unchanged. */
  def sanitize(i: StageIssue): StageIssue = of(i.stage, i.code, i.message)
}

/**
 * Everything the workflow reads from configuration (all from `core` sections):
 *   - `retrieval`: plan bounds (`graphLimit`, `vectorLimit`, `maxPathDepth`) and the semantic
 *     context budget `contextTokenBudget`;
 *   - `graph.windows`: the windows exact metrics exist for (the first is the default window);
 *   - `entityResolution.acceptThreshold` (the minimum identity confidence for a resolution) and
 *     `entityResolution.policyVersion` (the only ER policy whose candidates are accepted);
 *   - `models.synthesisModel`: the answer-synthesis model ID;
 *   - `operations.synchronousDeadlineMs` (workflow deadline, which also stops structured-output
 *     retries) and `operations.maxWorkflowRetries` (structured-output retries per model call,
 *     `OperationsConfig.MinWorkflowRetries..MaxWorkflowRetries`, 0..3, so at most four model calls
 *     per question);
 *   - `operations.maxConcurrentLlmCalls` (>= 1): the per-process bound on concurrent model
 *     invocations ([[ModelCallLimiter]], `model-call-limit-v1`);
 *   - `storageRuntime.metricsRankingDepth`: the deepest stored exact ranking;
 *   - `ragRuntime`: every other runtime bound (ranking size, extraction bounds, candidate and
 *     coauthor-context limits, edge, work and path limits, graph evidence and prompt budgets,
 *     semantic top-k, output tokens, claims, temperature).
 * The only constructor reads a validated [[ScholarChainConfig]]; the `ragRuntime` ranges and the
 * `semanticTopKPerIndex <= retrieval.vectorLimit` rule are checked again here, so a hand-built
 * configuration cannot bypass them.
 */
final case class WorkflowConfig private (
    bounds: QueryBounds,
    contextTokenBudget: Int,
    windows: Vector[TimeWindow],
    identityAcceptThreshold: Double,
    erPolicyVersion: String,
    synthesisModelId: String,
    deadlineMs: Long,
    maxRetries: Int,
    maxConcurrentModelCalls: Int,
    rankingDepth: Int,
    settings: RagRuntimeConfig,
    binding: GraphBinding
) {
  def defaultWindow: TimeWindow = windows.head
  def maxModelAttempts: Int = maxRetries + 1
}

object WorkflowConfig {

  private def checkRuntime(rt: RagRuntimeConfig, vectorLimit: Int): Vector[String] = {
    val values = Vector(
      rt.defaultRankingSize,
      rt.maxResearcherNames,
      rt.maxNameLength,
      rt.maxFilterTermLength,
      rt.resolverCandidateLimit,
      rt.coauthorContextSize,
      rt.maxEdgeEvidenceFetches,
      rt.maxWorksPerEdge,
      rt.maxPaths,
      rt.maxGraphEvidenceItems,
      rt.maxGraphEvidenceTokens,
      rt.semanticTopKPerIndex,
      rt.maxInputTokens,
      rt.maxOutputTokens,
      rt.maxClaims
    )
    val ints = RagRuntimeConfig.IntBounds.zip(values).collect {
      case (b, v) if v < b.min || v > b.max =>
        s"${RagRuntimeConfig.Section}.${b.key} must be within ${b.min}..${b.max}"
    }
    val t =
      if (rt.temperature.isNaN || rt.temperature < 0.0 || rt.temperature > 1.0)
        Vector(s"${RagRuntimeConfig.Section}.temperature must be within [0, 1]")
      else Vector.empty
    val cross =
      if (rt.semanticTopKPerIndex > vectorLimit)
        Vector(s"${RagRuntimeConfig.Section}.semanticTopKPerIndex must be <= retrieval.vectorLimit")
      else Vector.empty
    ints ++ t ++ cross
  }

  def from(config: ScholarChainConfig, binding: GraphBinding): Either[String, WorkflowConfig] = {
    val bounds = config.retrieval.bounds
    val windows = config.graph.windows
    val threshold = config.entityResolution.acceptThreshold
    val model = config.models.synthesisModel
    val runtime = checkRuntime(config.ragRuntime, config.retrieval.vectorLimit)
    if (runtime.nonEmpty) Left(runtime.mkString("; "))
    else if (windows.isEmpty) Left("at least one graph window is required")
    else if (bounds.maxGraphLimit < 1 || bounds.maxVectorLimit < 1 || bounds.maxPathDepth < 1)
      Left("retrieval bounds must be >= 1")
    else if (config.retrieval.contextTokenBudget < 1) Left("contextTokenBudget must be >= 1")
    else if (threshold.isNaN || threshold <= 0.0 || threshold > 1.0)
      Left("identity accept threshold must be within (0, 1]")
    else if (!VersionLabel.isValid(config.entityResolution.policyVersion))
      Left("entityResolution.policyVersion is not a version label")
    else if (model == null || model.trim.isEmpty || model.exists(_.isWhitespace))
      Left("synthesis model ID must be non-empty without whitespace")
    else if (config.operations.synchronousDeadlineMs < 1) Left("deadline must be >= 1 ms")
    else if (
      config.operations.maxWorkflowRetries < OperationsConfig.MinWorkflowRetries ||
      config.operations.maxWorkflowRetries > OperationsConfig.MaxWorkflowRetries
    )
      Left(
        s"maxWorkflowRetries must be within ${OperationsConfig.MinWorkflowRetries}.." +
          OperationsConfig.MaxWorkflowRetries
      )
    else if (config.operations.maxConcurrentLlmCalls < 1)
      Left("operations.maxConcurrentLlmCalls must be >= 1")
    else if (config.storageRuntime.metricsRankingDepth < 1) Left("rankingDepth must be >= 1")
    else
      Right(
        WorkflowConfig(
          bounds,
          config.retrieval.contextTokenBudget,
          windows,
          threshold,
          config.entityResolution.policyVersion,
          model,
          config.operations.synchronousDeadlineMs.toLong,
          config.operations.maxWorkflowRetries,
          config.operations.maxConcurrentLlmCalls,
          config.storageRuntime.metricsRankingDepth,
          config.ragRuntime,
          binding
        )
      )
  }
}
