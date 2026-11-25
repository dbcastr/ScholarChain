package scholarchain.storage.cli

import java.util.Locale

import scholarchain.core.ids.RunId
import scholarchain.storage.common.{
  CollectingRejectSink,
  RejectCode,
  RejectedRecord,
  StoreCallCounts,
  WriteConcurrency
}
import scholarchain.storage.loaders.{
  EmbeddedUnitFile,
  ErRunReader,
  InstitutionNameSource,
  MetricsLoadReport,
  NameIndexBounds,
  NameIndexExclusion,
  NameIndexExclusionReport,
  NameIndexInput,
  RejectReport,
  ResearcherNameIndexBuilder
}
import scholarchain.storage.neptune.{
  CoauthorSource,
  LoadDiagnostics,
  LoadExecution,
  LoadStatus,
  LoadStep,
  NeptuneBulkLoader,
  NeptuneLoadPlan,
  NeptuneLoadPlanner
}
import scholarchain.storage.rows.{ExportProblem, SparkLoadExport, VerifiedLoadExport}
import scholarchain.storage.s3.{S3Location, S3Zone}

/** Shared steps of the loader commands. */
object LoaderSteps {
  val MaxRejectsCap: Int = 10000000

  def problems(what: String, ps: Vector[ExportProblem]): CliFailure =
    CliFailure.input(
      s"$what refused: " + ps.take(20).map(p => s"${p.code} ${p.detail}").mkString("; ") +
        (if (ps.size > 20) s"; and ${ps.size - 20} more" else "")
    )

  def runId(flags: Flags, name: String): Either[CliFailure, String] =
    flags.required(name).flatMap(v =>
      if (RunId.isValid(v)) Right(v) else Left(CliFailure.usage(s"--$name is not a run ID"))
    )

  def maxRejects(flags: Flags): Either[CliFailure, Int] =
    flags.int("max-rejects", 0, MaxRejectsCap)

  /** A run directory URI checked against the configured zone bucket and the run ID. */
  def runDirectory(
      ctx: LoaderContext,
      zone: S3Zone,
      flag: String,
      uri: String,
      runId: String
  ): Either[CliFailure, S3Location] =
    ctx.components.layout.parseRunPrefix(zone, uri, runId).left.map(m =>
      CliFailure.usage(s"--$flag: $m")
    )

  /** The verified Spark load export of a graph run, bounded by `storageRuntime.load.maxRecords`. */
  def loadExport(
      ctx: LoaderContext,
      dir: S3Location,
      graphRunId: String,
      datasets: Set[String]
  ): Either[CliFailure, VerifiedLoadExport] =
    ctx.components.openLoadExport(dir, graphRunId, datasets).left.map(problems(
      s"Spark load export ${dir.uri}",
      _
    ))

  /**
   * Writes the rejects report of a load (`reports/storage-load/run=<runId>/rejects/<target>.jsonl`,
   * put-if-absent; a rerun with the same rejects is a no-op) and applies `--max-rejects`.
   */
  def rejects(
      ctx: LoaderContext,
      runId: String,
      target: String,
      rejected: Vector[RejectedRecord],
      maxRejects: Int
  ): Either[CliFailure, Unit] = {
    val c = ctx.components
    val where = c.layout.rejects(runId, target).map(_.uri).getOrElse(target)
    RejectReport.write(c.objects, c.layout, runId, target, rejected).left
      .map(CliFailure.store(s"rejects report $where", _))
      .flatMap { _ =>
        if (rejected.size <= maxRejects) Right(())
        else
          Left(CliFailure.input(
            s"${rejected.size} rejected records exceed --max-rejects $maxRejects (codes " +
              rejected.flatMap(_.codes).distinct.sorted.mkString(",") + s"); see $where"
          ))
      }
  }

  /** The write bound and the DynamoDB calls of a load (every attempt, retries, throttled). */
  def storeCalls(concurrency: WriteConcurrency, c: StoreCallCounts): ujson.Obj =
    ujson.Obj(
      "writeConcurrency" -> concurrency.value,
      "calls" -> c.calls.toDouble,
      "retries" -> c.retries.toDouble,
      "throttled" -> c.throttled.toDouble
    )

  def codeCounts(rejected: Vector[RejectedRecord]): ujson.Obj =
    ujson.Obj.from(
      rejected.flatMap(_.codes).groupBy(identity).toVector.sortBy(_._1).map { case (k, v) =>
        k -> ujson.Num(v.size.toDouble)
      }
    )
}

/**
 * `neptune-load`: plans, writes and submits the Neptune bulk load of one Spark graph run, then
 * polls the loader jobs to a terminal status.
 *
 * Steps: open and verify the run's load export (`graph-nodes`, `graph-edges`, `coauthor-edges`,
 * `supporting-work-ids`; bounded by `storageRuntime.load.maxRecords`); build the deterministic plan
 * (COAUTHORED_WITH from `coauthor-edges`, the source the runtime reader addresses); write the
 * rejects report and refuse, before any Neptune or ledger write, when rejects exceed
 * `--max-rejects`; execute the plan ([[scholarchain.storage.neptune.NeptuneLoader]]: put-if-absent
 * CSV files, the cluster graph lock, conditional load claims in the RunLedger); then poll every
 * submitted job every `--poll-interval-seconds` until all are LOAD_COMPLETED (exit 0), one fails
 * (exit 6) or `--max-wait-seconds` passes (exit 7). On exit 6 the loader's details and first error
 * page of every job that did not complete (the failed job and its dependent) go to standard error
 * and to `details.loadDiagnostics`, truncated and redacted ([[poll]]). A rerun finds its files and
 * claims present and polls the recorded jobs again, so retrying after a timeout is safe, and a
 * rerun after exit 6 reports the failed jobs' loader errors again without resubmitting. The loader
 * request carries format `opencypher` (the only format the planner writes),
 * `neptune.bulkLoadRoleArn`, `neptune.loadParallelism` and `application.region`. The cluster key of
 * the graph lock is the cluster identifier, the first DNS label of `neptune.endpoint`.
 */
object NeptuneLoadCommand extends LoaderCommand {
  final case class Args(
      graphRunId: String,
      graphRunDir: String,
      maxRejects: Int,
      maxWaitMs: Long,
      pollIntervalMs: Long
  )
  val name = "neptune-load"
  val MaxWaitSecondsCap = 86400
  val MaxPollIntervalSeconds = 600
  val flags: Set[String] =
    Set("graph-run-id", "graph-run-dir", "max-rejects", "max-wait-seconds", "poll-interval-seconds")
  val usage: String =
    s"$name --graph-run-id <run-...> --graph-run-dir s3://<graphBucket>/graph/<stage>/run=<id>/ " +
      s"--max-rejects <n> --max-wait-seconds <1..$MaxWaitSecondsCap> " +
      s"--poll-interval-seconds <1..$MaxPollIntervalSeconds>"

  def parse(f: Flags): Either[CliFailure, Args] =
    for {
      run <- LoaderSteps.runId(f, "graph-run-id")
      dir <- f.required("graph-run-dir")
      max <- LoaderSteps.maxRejects(f)
      waitS <- f.int("max-wait-seconds", 1, MaxWaitSecondsCap)
      pollS <- f.int("poll-interval-seconds", 1, MaxPollIntervalSeconds)
      _ <-
        if (pollS <= waitS) Right(())
        else Left(CliFailure.usage("--poll-interval-seconds must not exceed --max-wait-seconds"))
    } yield Args(run, dir, max, waitS * 1000L, pollS * 1000L)

  /** The cluster identifier: the first DNS label of the writer endpoint. */
  def clusterKey(endpoint: String): Either[String, String] = {
    val label =
      Option(endpoint).map(_.trim.toLowerCase(Locale.ROOT).takeWhile(_ != '.')).getOrElse("")
    if (label.matches("[a-z0-9][a-z0-9-]{0,62}")) Right(label)
    else Left("neptune.endpoint does not start with a cluster identifier label")
  }

  private def stepJson(s: LoadStep): ujson.Value = s match {
    case LoadStep.Submitted(id) => ujson.Obj("state" -> "SUBMITTED", "loadId" -> id)
    case LoadStep.AlreadySubmitted(id) => ujson.Obj("state" -> "ALREADY_SUBMITTED", "loadId" -> id)
    case LoadStep.ClaimedWithoutSubmission(uri) =>
      ujson.Obj("state" -> "CLAIMED_WITHOUT_SUBMISSION", "source" -> uri)
    case LoadStep.HeldForVertices(v) => ujson.Obj("state" -> "HELD_FOR_VERTICES", "vertexStep" -> v)
    case LoadStep.NothingToLoad => ujson.Obj("state" -> "NOTHING_TO_LOAD")
  }

  private def loadId(s: LoadStep): Option[String] = s match {
    case LoadStep.Submitted(id) => Some(id)
    case LoadStep.AlreadySubmitted(id) => Some(id)
    case _ => None
  }

  /** Error entries requested from the loader for each failed job (the loader's page bound). */
  val DiagnosticErrorsPerPage: Int = LoadDiagnostics.MaxErrorsPerPage

  /**
   * After one job fails, the other polled jobs (the dependent relationship load) are polled at most
   * this many more times, within `--max-wait-seconds`, so their final status is reported too.
   */
  val DependentSettleRounds = 3

  /** What [[poll]] observed: rounds, the outcome, and the loader details of every failed job. */
  final case class PollOutcome(
      rounds: Int,
      result: Either[CliFailure, Unit],
      diagnostics: Vector[LoadDiagnostics]
  )

  private def terminal(s: LoadStatus): Boolean = s match {
    case LoadStatus.Completed | LoadStatus.Failed(_) => true
    case _ => false
  }

  /**
   * Polls every job until all completed, one failed, or the time bound passes. When a job fails,
   * the other jobs of this round that are not yet terminal are polled up to
   * [[DependentSettleRounds]] more times (never past `maxWaitMs`); then the loader details and the
   * first error page (at most [[DiagnosticErrorsPerPage]] entries) of every job that did not
   * complete are fetched and logged (Phase 15 work order 61). Fetching details never changes the
   * outcome or the exit code: a detail call that fails is logged and skipped.
   */
  def poll(
      ctx: LoaderContext,
      loader: NeptuneBulkLoader,
      ids: Vector[String],
      maxWaitMs: Long,
      intervalMs: Long
  ): PollOutcome = {
    val clock = ctx.runtime.clock
    val start = clock.nowMillis()

    @annotation.tailrec
    def settle(
        order: Vector[String],
        last: Map[String, LoadStatus],
        left: Int
    ): Map[String, LoadStatus] = {
      val open = order.filter(id => last.get(id).forall(s => !terminal(s)))
      if (open.isEmpty || left <= 0 || clock.nowMillis() - start + intervalMs > maxWaitMs) last
      else {
        ctx.log(s"neptune-load: waiting for the final status of ${open.mkString(",")}")
        ctx.runtime.sleeper.sleep(intervalMs)
        val next = open.flatMap(id =>
          ctx.components.retrier.run(_ => loader.status(id)).result.toOption.map(id -> _)
        )
        settle(order, last ++ next, left - 1)
      }
    }

    def diagnose(
        order: Vector[String],
        observed: Map[String, LoadStatus]
    ): Vector[LoadDiagnostics] = {
      val settled = settle(order, observed, DependentSettleRounds)
      order.filter(id => !settled.get(id).contains(LoadStatus.Completed)).flatMap { id =>
        ctx.components.retrier.run(_ =>
          loader.diagnostics(id, DiagnosticErrorsPerPage)
        ).result match {
          case Right(d) =>
            d.logLines.foreach(ctx.log)
            Some(d)
          case Left(e) =>
            ctx.log(
              s"neptune-load: loader details of $id unavailable (status " +
                s"${settled.get(id).fold("?")(_.toString)}): " +
                LoadDiagnostics.sanitize(e.toString, 200)
            )
            None
        }
      }
    }

    @annotation.tailrec
    def round(pending: Vector[String], rounds: Int): PollOutcome = {
      val statuses = pending.map(id =>
        id -> ctx.components.retrier.run(_ => loader.status(id)).result
      )
      statuses.collectFirst { case (id, Left(e)) => (id, e) } match {
        case Some((id, e)) =>
          PollOutcome(
            rounds,
            Left(CliFailure.store(s"Neptune loader status of $id", e)),
            Vector.empty
          )
        case None =>
          statuses.collectFirst { case (id, Right(LoadStatus.Failed(d))) => (id, d) } match {
            case Some((id, d)) =>
              val observed = statuses.collect { case (i, Right(s)) => i -> s }.toMap
              val diags = diagnose(pending, observed)
              val codes = diags.find(_.loadId == id).toVector.flatMap(_.errorCodes)
              val suffix =
                if (codes.isEmpty) "" else s" (loader error codes: ${codes.mkString(",")})"
              PollOutcome(
                rounds,
                Left(CliFailure(ExitCodes.NeptuneLoadFailed, s"Neptune load $id: $d$suffix")),
                diags
              )
            case None =>
              val left = statuses.collect {
                case (id, Right(s)) if s != LoadStatus.Completed => id
              }
              if (left.isEmpty) PollOutcome(rounds, Right(()), Vector.empty)
              else {
                val elapsed = clock.nowMillis() - start
                if (elapsed + intervalMs > maxWaitMs)
                  PollOutcome(
                    rounds,
                    Left(CliFailure(
                      ExitCodes.NeptuneLoadTimeout,
                      s"Neptune loads ${left.mkString(",")} not terminal after ${elapsed} ms " +
                        s"(--max-wait-seconds ${maxWaitMs / 1000}); only a rerun with the same " +
                        "--graph-run-id resumes polling. The cluster's graph lock is held by this " +
                        "run, so a different graph run gets CONFLICT (exit 8) until a " +
                        "human-approved reset"
                    )),
                    Vector.empty
                  )
                else {
                  ctx.log(s"neptune-load: waiting for ${left.mkString(",")} (${elapsed} ms)")
                  ctx.runtime.sleeper.sleep(intervalMs)
                  round(left, rounds + 1)
                }
              }
          }
      }
    }
    if (ids.isEmpty) PollOutcome(0, Right(()), Vector.empty) else round(ids, 1)
  }

  def run(a: Args, ctx: LoaderContext): CommandOutcome = {
    val run = Some(a.graphRunId)
    def fail(f: CliFailure) = CommandOutcome.failed(run, f)
    val prepared: Either[CliFailure, NeptuneLoadPlan] = for {
      dir <-
        LoaderSteps.runDirectory(ctx, S3Zone.Graph, "graph-run-dir", a.graphRunDir, a.graphRunId)
      ex <- LoaderSteps.loadExport(ctx, dir, a.graphRunId, SparkLoadExport.NeptuneDatasets)
      in <- ctx.components.neptunePlanInput(ex, dir, CoauthorSource.CoauthorEdges).left
        .map(m => CliFailure.input(s"plan input: $m"))
      plan <- NeptuneLoadPlanner.plan(in).left.map(m => CliFailure.input(s"plan: $m"))
    } yield plan
    prepared match {
      case Left(f) => fail(f)
      case Right(plan) =>
        val rows = (plan.nodeFiles ++ plan.relationshipFiles).map(_.rows.toLong).sum
        val skipped = (plan.stats.duplicatesCollapsed + plan.stats.coauthorRowsNotSelected).toLong
        val base = ujson.Obj(
          "planHash" -> plan.planHash,
          "nodesByLabel" -> ujson.Obj.from(plan.stats.nodesByLabel.toVector.sorted.map {
            case (k, v) => k -> ujson.Num(v.toDouble)
          }),
          "relationshipsByType" ->
            ujson.Obj.from(plan.stats.relationshipsByType.toVector.sorted.map { case (k, v) =>
              k -> ujson.Num(v.toDouble)
            }),
          "duplicatesCollapsed" -> plan.stats.duplicatesCollapsed,
          "coauthorRowsNotSelected" -> plan.stats.coauthorRowsNotSelected,
          "rejectCodes" -> LoaderSteps.codeCounts(plan.rejects)
        )
        def outcome(loaded: Long, extra: ujson.Obj, f: Option[CliFailure]) = {
          extra.value.foreach { case (k, v) => base(k) = v }
          CommandOutcome(run, loaded, skipped, plan.rejects.size.toLong, base, f)
        }
        val gated = LoaderSteps.rejects(
          ctx,
          a.graphRunId,
          NeptuneLoadPlanner.Target,
          plan.rejects,
          a.maxRejects
        )
        gated match {
          case Left(f) => outcome(0, ujson.Obj("submitted" -> false), Some(f))
          case Right(()) =>
            val opened = for {
              key <- clusterKey(ctx.config.neptune.endpoint).left.map(m =>
                CliFailure(ExitCodes.Configuration, m)
              )
              l <- ctx.runtime.openBulkLoader(ctx.config).left.map(m =>
                CliFailure(ExitCodes.Configuration, s"Neptune client: $m")
              )
            } yield (key, l)
            opened match {
              case Left(f) => outcome(0, ujson.Obj("submitted" -> false), Some(f))
              case Right((key, (loader, closer))) =>
                try executeAndPoll(a, ctx, plan, key, loader, rows, outcome)
                finally
                  try closer.close()
                  catch { case scala.util.control.NonFatal(_) => () }
            }
        }
    }
  }

  private def executeAndPoll(
      a: Args,
      ctx: LoaderContext,
      plan: NeptuneLoadPlan,
      key: String,
      loader: NeptuneBulkLoader,
      rows: Long,
      outcome: (Long, ujson.Obj, Option[CliFailure]) => CommandOutcome
  ): CommandOutcome =
    ctx.components.neptuneLoader(loader, key).execute(plan) match {
      case Left(e) =>
        outcome(0, ujson.Obj("clusterKey" -> key), Some(CliFailure.store("Neptune load", e)))
      case Right(ex) =>
        val info = executionJson(ex, key)
        if (ex.operatorActionRequired)
          outcome(
            0,
            info,
            Some(CliFailure(
              ExitCodes.OperatorAction,
              "a load claim has no recorded submission; inspect the cluster's loader jobs " +
                "(vertex " + stepJson(ex.vertexLoad).render() + ", relationships " +
                stepJson(ex.relationshipLoad).render() + ")"
            ))
          )
        else {
          val ids = Vector(ex.vertexLoad, ex.relationshipLoad).flatMap(loadId)
          val polled = poll(ctx, loader, ids, a.maxWaitMs, a.pollIntervalMs)
          info("pollRounds") = polled.rounds
          if (polled.diagnostics.nonEmpty)
            info("loadDiagnostics") = ujson.Arr.from(polled.diagnostics.map(_.toJson))
          polled.result match {
            case Left(f) => outcome(0, info, Some(f))
            case Right(()) => outcome(rows, info, None)
          }
        }
    }

  private def executionJson(ex: LoadExecution, key: String): ujson.Obj =
    ujson.Obj(
      "clusterKey" -> key,
      "submitted" -> true,
      "filesCreated" -> ex.filesCreated,
      "filesAlreadyPresent" -> ex.filesAlreadyPresent,
      "vertexLoad" -> stepJson(ex.vertexLoad),
      "relationshipLoad" -> stepJson(ex.relationshipLoad)
    )
}

/**
 * `metrics-load`: loads the `researcher-metrics` dataset of one Spark graph run into
 * ResearcherMetricCache (immutable metric items and top-`storageRuntime.metrics.rankingDepth`
 * rankings, conditional puts: a rerun finds every item unchanged). Bounded by
 * `storageRuntime.load.maxRecords` (a larger export is refused whole). Rows with missing or invalid
 * provenance, another run, or conflicting duplicates, and metric items over the table's size
 * limits, are rejected, never loaded.
 *
 * Order: open and verify the export; validate every row and build every metric item without any
 * DynamoDB call ([[scholarchain.storage.loaders.MetricsLoader.prepare]]); write the rejects report
 * and refuse (exit 4, `written` false, no metric or ranking item) when those rejects exceed
 * `--max-rejects`; otherwise write the metric items, then the rankings of the items written, and
 * apply `--max-rejects` again to the rejects including the items the table refused at write time
 * (EXISTING_CONFLICT: an item of this run already stored with other content).
 */
object MetricsLoadCommand extends LoaderCommand {
  final case class Args(graphRunId: String, graphRunDir: String, maxRejects: Int)
  val name = "metrics-load"
  val Dataset = "researcher-metrics"
  val flags: Set[String] = Set("graph-run-id", "graph-run-dir", "max-rejects")
  val usage: String =
    s"$name --graph-run-id <run-...> --graph-run-dir s3://<graphBucket>/graph/<stage>/run=<id>/ " +
      "--max-rejects <n>"

  def parse(f: Flags): Either[CliFailure, Args] =
    for {
      run <- LoaderSteps.runId(f, "graph-run-id")
      dir <- f.required("graph-run-dir")
      max <- LoaderSteps.maxRejects(f)
    } yield Args(run, dir, max)

  private def counts(r: MetricsLoadReport): ujson.Obj =
    ujson.Obj(
      "metricItemsCreated" -> r.metricItemsCreated,
      "metricItemsUnchanged" -> r.metricItemsUnchanged,
      "rankingItemsCreated" -> r.rankingItemsCreated,
      "rankingItemsUnchanged" -> r.rankingItemsUnchanged,
      "duplicatesCollapsed" -> r.duplicatesCollapsed,
      "rejectCodes" -> LoaderSteps.codeCounts(r.rejects)
    )

  def run(a: Args, ctx: LoaderContext): CommandOutcome = {
    val run = Some(a.graphRunId)
    val c = ctx.components
    val target = c.metricsLoader.Target
    val prepared = for {
      dir <-
        LoaderSteps.runDirectory(ctx, S3Zone.Graph, "graph-run-dir", a.graphRunDir, a.graphRunId)
      ex <- LoaderSteps.loadExport(ctx, dir, a.graphRunId, Set(Dataset))
      plan <- c.prepareMetrics(ex).left.map(CliFailure.store("metrics load", _))
    } yield plan
    prepared match {
      case Left(f) => CommandOutcome.failed(run, f)
      case Right(plan) =>
        val planned = ujson.Obj(
          "metricItemsPlanned" -> plan.items.size,
          "duplicatesCollapsed" -> plan.duplicatesCollapsed
        )
        if (plan.rejects.size > a.maxRejects) {
          // The pattern of name-index-load: rejects report, then refusal before any DynamoDB write.
          val f = LoaderSteps.rejects(ctx, a.graphRunId, target, plan.rejects, a.maxRejects)
          planned("written") = false
          planned("rejectCodes") = LoaderSteps.codeCounts(plan.rejects)
          CommandOutcome(run, 0, 0, plan.rejects.size.toLong, planned, f.left.toOption)
        } else
          c.metricsLoader.write(plan) match {
            case Left(e) =>
              planned("written") = false
              CommandOutcome(
                run,
                0,
                0,
                plan.rejects.size.toLong,
                planned,
                Some(CliFailure.store("metrics load", e))
              )
            case Right(r) =>
              // Items the table refused at write time (EXISTING_CONFLICT) can still exceed the bound.
              val gate = LoaderSteps.rejects(ctx, a.graphRunId, target, r.rejects, a.maxRejects)
              val details = counts(r)
              details("metricItemsPlanned") = plan.items.size
              details("written") = true
              details("storeCalls") =
                LoaderSteps.storeCalls(c.metricsLoader.concurrency, r.storeCalls)
              CommandOutcome(
                run,
                (r.metricItemsCreated + r.rankingItemsCreated).toLong,
                (r.metricItemsUnchanged + r.rankingItemsUnchanged + r.duplicatesCollapsed).toLong,
                r.rejects.size.toLong,
                details,
                gate.left.toOption
              )
          }
    }
  }
}

/**
 * `name-index-load`: loads the researcher name index of one entity-resolution run into
 * EntityLinkCache, under the configured `entityResolution.policyVersion`.
 *
 * Reads the ER run directory ([[ErRunReader]]: the run manifest must name the run and the
 * configured ER policy), optionally the institution names of a Spark graph run (`graph-nodes` of
 * its verified load export), builds the index (pure), writes the exclusions report (policy
 * exclusions, see below), writes the rejects report and refuses before any DynamoDB write when the
 * build's rejects exceed `--max-rejects`, then writes markers, candidates and name entries with
 * conditional puts (a rerun finds them unchanged). Input is bounded by
 * `storageRuntime.load.maxRecords` rows per dataset and every stored list by `--max-ids-per-list`.
 *
 * Policy exclusions ([[NameIndexExclusion]]: researchers with complete decisions of which at least
 * one is CONFLICT, REJECTED or UNRESOLVED) are not candidates and are marked like every exclusion,
 * but they are not rejects: they never count against `--max-rejects` and are not in `rejected` or
 * `rejectCodes`. The summary reports them as `policyExclusions`, `policyExclusionsByOutcome` and
 * `policyExcludedAssignmentsByOutcome`; each is listed with its provenance in
 * `reports/storage-load/run=<erRunId>/rejects/<target>.exclusions.jsonl`, written (put-if-absent)
 * before any DynamoDB write, also when the load is refused. Fail closed without a flag: a build
 * with policy exclusions and no candidate at all is refused (exit 4, nothing written), since an
 * index that is empty only because the policy excluded everyone must not pass as a successful load.
 */
object NameIndexLoadCommand extends LoaderCommand {
  final case class Args(
      erRunId: String,
      erRunDir: String,
      maxIdsPerList: Int,
      maxRejects: Int,
      graph: Option[(String, String)]
  )
  val name = "name-index-load"
  val flags: Set[String] =
    Set(
      "er-run-id",
      "er-run-dir",
      "max-ids-per-list",
      "max-rejects",
      "graph-run-id",
      "graph-run-dir"
    )
  val usage: String =
    s"$name --er-run-id <run-...> --er-run-dir s3://<curatedBucket>/curated/<stage>/run=<id>/ " +
      s"--max-ids-per-list <1..${NameIndexBounds.HardMaxIdsPerList}> --max-rejects <n> " +
      "[--graph-run-id <run-...> --graph-run-dir s3://<graphBucket>/graph/<stage>/run=<id>/]"

  def parse(f: Flags): Either[CliFailure, Args] =
    for {
      run <- LoaderSteps.runId(f, "er-run-id")
      dir <- f.required("er-run-dir")
      ids <- f.int("max-ids-per-list", 1, NameIndexBounds.HardMaxIdsPerList)
      max <- LoaderSteps.maxRejects(f)
      graph <- (f.optional("graph-run-id"), f.optional("graph-run-dir")) match {
        case (None, None) => Right(None)
        case (Some(_), Some(d)) => LoaderSteps.runId(f, "graph-run-id").map(g => Some(g -> d))
        case _ =>
          Left(CliFailure.usage("--graph-run-id and --graph-run-dir must be given together"))
      }
    } yield Args(run, dir, ids, max, graph)

  /**
   * The summary fields of the policy exclusions: `policyExclusions` (researchers),
   * `policyExclusionsByOutcome` (researchers with at least one decision of each non-ACCEPTED
   * outcome; one researcher can count under several), `policyExcludedAssignmentsByOutcome` (their
   * non-ACCEPTED decisions per outcome). Every outcome is always present, zero included.
   */
  def exclusionCounts(es: Vector[NameIndexExclusion]): Vector[(String, ujson.Value)] = {
    def obj(kv: Vector[(String, Int)]): ujson.Value =
      ujson.Obj.from(kv.map { case (k, v) => k -> ujson.Num(v.toDouble) })
    Vector(
      "policyExclusions" -> ujson.Num(es.size.toDouble),
      "policyExclusionsByOutcome" -> obj(NameIndexExclusion.researchersByOutcome(es)),
      "policyExcludedAssignmentsByOutcome" -> obj(NameIndexExclusion.assignmentsByOutcome(es))
    )
  }

  /** Writes the exclusions report ([[NameIndexExclusionReport]]); every run writes one. */
  def exclusionsReport(
      ctx: LoaderContext,
      runId: String,
      target: String,
      es: Vector[NameIndexExclusion]
  ): Either[CliFailure, Unit] = {
    val c = ctx.components
    val where = c.layout.exclusions(runId, target).map(_.uri).getOrElse(target)
    NameIndexExclusionReport.write(c.objects, c.layout, runId, target, es).left
      .map(CliFailure.store(s"exclusions report $where", _)).map(_ => ())
  }

  def run(a: Args, ctx: LoaderContext): CommandOutcome = {
    val run = Some(a.erRunId)
    val c = ctx.components
    val target = ResearcherNameIndexBuilder.Target
    val built = for {
      dir <- LoaderSteps.runDirectory(ctx, S3Zone.Curated, "er-run-dir", a.erRunDir, a.erRunId)
      er <- ErRunReader.read(
        c.objects,
        dir,
        a.erRunId,
        ctx.config.entityResolution.policyVersion,
        SparkLoadExport.MaxCompressedBytesCap
      ).left.map(LoaderSteps.problems(s"entity-resolution run ${dir.uri}", _))
      institutions <- a.graph match {
        case None => Right(None)
        case Some((g, gdir)) =>
          for {
            d <- LoaderSteps.runDirectory(ctx, S3Zone.Graph, "graph-run-dir", gdir, g)
            ex <- LoaderSteps.loadExport(ctx, d, g, Set("graph-nodes"))
            rows <- ex.rowSource("graph-nodes").left.map(CliFailure.input(_))
          } yield Some(InstitutionNameSource(g, rows))
      }
      bounds <- NameIndexBounds.of(a.maxIdsPerList, ctx.config.storageRuntime.loadMaxRecords).left
        .map(CliFailure.usage(_))
      input = NameIndexInput(
        ctx.config.entityResolution.policyVersion,
        a.erRunId,
        er.researchers,
        er.assignments,
        er.researchersUri,
        institutions
      )
      build <- ResearcherNameIndexBuilder.build(input, bounds).left
        .map(CliFailure.store("name index build", _))
    } yield (build, er.researchers.dataset)
    built match {
      case Left(f) => CommandOutcome.failed(run, f)
      case Right((build, dataset)) =>
        val planned = ujson.Obj(
          "candidatesBuilt" -> build.candidates.size,
          "markersBuilt" -> build.markers.size,
          "erPolicyVersion" -> ctx.config.entityResolution.policyVersion
        )
        exclusionCounts(build.exclusions).foreach { case (k, v) => planned(k) = v }
        def refused(f: Option[CliFailure]): CommandOutcome = {
          planned("written") = false
          planned("rejectCodes") = LoaderSteps.codeCounts(build.rejects)
          CommandOutcome(run, 0, 0, build.rejects.size.toLong, planned, f)
        }
        // The exclusions report first: it exists whatever happens next, before any DynamoDB write.
        val excluded = exclusionsReport(ctx, a.erRunId, target, build.exclusions)
        if (excluded.isLeft) refused(excluded.left.toOption)
        else if (build.rejects.size > a.maxRejects) {
          val f = LoaderSteps.rejects(ctx, a.erRunId, target, build.rejects, a.maxRejects)
          refused(f.left.toOption)
        } else if (build.candidates.isEmpty && build.exclusions.nonEmpty) {
          // Fail closed: a policy that excludes every researcher would leave an empty index that
          // looks like a successful load.
          val where = c.layout.exclusions(a.erRunId, target).map(_.uri).getOrElse(target)
          val f = LoaderSteps.rejects(ctx, a.erRunId, target, build.rejects, a.maxRejects).flatMap {
            _ =>
              Left(CliFailure.input(
                s"no candidate remains while ${build.exclusions.size} researcher(s) are policy " +
                  s"exclusions (${RejectCode.NotAccepted}); refusing an empty name index " +
                  s"(nothing was written); see $where"
              ))
          }
          refused(f.left.toOption)
        } else
          c.researcherNameIndexLoader.write(build, dataset) match {
            case Left(e) =>
              planned("written") = false
              CommandOutcome(
                run,
                0,
                0,
                build.rejects.size.toLong,
                planned,
                Some(CliFailure.store("name index write", e))
              )
            case Right(r) =>
              val gate = LoaderSteps.rejects(ctx, a.erRunId, target, r.rejects, a.maxRejects)
              planned("written") = true
              planned("candidatesCreated") = r.candidatesCreated
              planned("candidatesUnchanged") = r.candidatesUnchanged
              planned("nameEntriesCreated") = r.nameEntriesCreated
              planned("nameEntriesUnchanged") = r.nameEntriesUnchanged
              planned("markersCreated") = r.markersCreated
              planned("markersUnchanged") = r.markersUnchanged
              planned("rejectCodes") = LoaderSteps.codeCounts(r.rejects)
              planned("storeCalls") =
                LoaderSteps.storeCalls(c.researcherNameIndexLoader.concurrency, r.storeCalls)
              CommandOutcome(
                run,
                (r.candidatesCreated + r.nameEntriesCreated + r.markersCreated).toLong,
                (r.candidatesUnchanged + r.nameEntriesUnchanged + r.markersUnchanged).toLong,
                r.rejects.size.toLong,
                planned,
                gate.left.toOption
              )
          }
    }
  }
}

/**
 * `vector-load`: persists the precomputed embeddings of one run (the embedded-units directory, see
 * [[EmbeddedUnitFile]]) on the direct path: each unit's text document to the semantic-context
 * bucket (put-if-absent), then its vector with compact metadata through the configured indexes
 * (`s3Vectors.*`; keys are chunk IDs, so a rerun finds every vector unchanged). Every index used is
 * bound to the units' model version first. The directory is verified whole and bounded by
 * `storageRuntime.load.maxRecords` lines; lines that do not decode (missing provenance included)
 * are rejected. Before any write the loader's store-free checks run on every unit
 * ([[scholarchain.storage.loaders.VectorLoader.precheck]]: unit contract, document type, run, model
 * version, dimension, text document, vector record rules, request budget); when the decode and
 * precheck rejects together exceed `--max-rejects`, the rejects report is written and nothing else
 * (no index binding, text document, vector or ledger entry; exit 4). Otherwise the load runs and
 * `--max-rejects` is applied again to every reject, including the ones only the stores can report
 * (existing content conflicts, duplicate keys in the load, service rejections).
 */
object VectorLoadCommand extends LoaderCommand {
  final case class Args(runId: String, inputDir: String, maxRejects: Int)
  val name = "vector-load"
  val flags: Set[String] = Set("run-id", "input-dir", "max-rejects")
  val usage: String =
    s"$name --run-id <run-...> --input-dir s3://<ragBucket>/semantic-context/" +
      s"${EmbeddedUnitFile.Stage}/run=<id>/ --max-rejects <n>"

  def parse(f: Flags): Either[CliFailure, Args] =
    for {
      run <- LoaderSteps.runId(f, "run-id")
      dir <- f.required("input-dir")
      max <- LoaderSteps.maxRejects(f)
    } yield Args(run, dir, max)

  def run(a: Args, ctx: LoaderContext): CommandOutcome = {
    val run = Some(a.runId)
    val c = ctx.components
    val target = EmbeddedUnitFile.VectorLoaderTarget
    val input = for {
      dir <- LoaderSteps.runDirectory(ctx, S3Zone.SemanticContext, "input-dir", a.inputDir, a.runId)
      expected <- EmbeddedUnitFile.prefix(c.layout, a.runId).left.map(CliFailure.usage(_))
      _ <-
        if (dir == expected) Right(())
        else Left(CliFailure.usage(s"--input-dir must be ${expected.uri}"))
      in <- EmbeddedUnitFile.read(
        c.objects,
        dir,
        a.runId,
        ctx.config.storageRuntime.loadMaxRecords,
        SparkLoadExport.MaxCompressedBytesCap
      ).left.map(LoaderSteps.problems(s"embedded units ${dir.uri}", _))
    } yield in
    input match {
      case Left(f) => CommandOutcome.failed(run, f)
      case Right(in) =>
        val details = ujson.Obj(
          "files" -> in.files,
          "lines" -> in.lines.toDouble,
          "manifestHash" -> in.manifestHash
        )
        val sink = new CollectingRejectSink
        val loader = c.vectorLoader(sink)
        // Decode rejects plus the rejects the loader is certain to produce, all found without a
        // store call; over the bound, nothing is bound, stored or written.
        val before = in.rejects ++ loader.precheck(a.runId, in.units)
        if (before.size > a.maxRejects) {
          val f = LoaderSteps.rejects(ctx, a.runId, target, before, a.maxRejects)
          details("written") = false
          details("rejectCodes") = LoaderSteps.codeCounts(before)
          CommandOutcome(run, 0, 0, before.size.toLong, details, f.left.toOption)
        } else {
          loader.load(a.runId, in.units) match {
            case Left(e) =>
              details("written") = false
              CommandOutcome(
                run,
                0,
                0,
                (in.rejects.size + sink.count).toLong,
                details,
                Some(CliFailure.store("vector load", e))
              )
            case Right(r) =>
              val all = in.rejects ++ sink.all
              val gate = LoaderSteps.rejects(ctx, a.runId, target, all, a.maxRejects)
              val reports = r.perIndex.toVector.sortBy(_._1)
              details("written") = true
              details("perIndex") = ujson.Obj.from(reports.map { case (idx, w) =>
                idx -> ujson.Obj(
                  "written" -> w.written,
                  "unchanged" -> w.unchanged,
                  "metadataRefreshed" -> w.metadataRefreshed,
                  "duplicatesCollapsed" -> w.duplicatesCollapsed,
                  "rejected" -> w.rejected,
                  "putRequests" -> w.putRequests
                )
              })
              details("truncatedUnits") = r.truncatedUnits
              details("rejectCodes") = LoaderSteps.codeCounts(all)
              CommandOutcome(
                run,
                reports.map(x => (x._2.written + x._2.metadataRefreshed).toLong).sum,
                reports.map(x => (x._2.unchanged + x._2.duplicatesCollapsed).toLong).sum,
                all.size.toLong,
                details,
                gate.left.toOption
              )
          }
        }
    }
  }

}
