package scholarchain.rag.cli

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.{GitSha, Hashing, IdOrdering}
import scholarchain.rag.embedding.{
  BedrockEmbedder, EmbeddingFamily, EmbeddingPipeline, RetryingEmbedder
}
import scholarchain.rag.ingest.{BoundedIngestion, EmbeddingCost}
import scholarchain.rag.units.{RagRun, UnitReject}
import scholarchain.storage.StorageComponents
import scholarchain.storage.cli.{CliFailure, CommandOutcome, Flags, LoaderSteps}
import scholarchain.storage.common.{CollectingRejectSink, RejectedRecord}
import scholarchain.storage.embedding.{EmbeddingQueueBounds, EmbeddingWorkerBounds, WorkerReport}
import scholarchain.storage.loaders.RejectReport
import scholarchain.storage.s3.{RunManifestStore, S3Zone}

/** Shared steps of the embedding commands. */
object EmbeddingSteps {

  /** Target of reject records of rendered or admitted units (as the direct path writes them). */
  val UnitTarget = "rag-embedding"

  /** Bound of the `--max-*-tokens` flags: 2,000,000,000 tokens (USD 40 at the list price). */
  val MaxTokensCap = 2000000000

  def renderReject(r: UnitReject, runId: String): RejectedRecord =
    RejectedRecord.of(
      UnitTarget,
      "semantic-units",
      r.key,
      Vector(r.code),
      r.reasons.mkString("; "),
      Some(runId),
      None
    )

  /** Canonical order of a reject set, so equal sets always give equal report bytes. */
  def canonical(rs: Vector[RejectedRecord]): Vector[RejectedRecord] =
    rs.sortBy(r => (r.dataset, r.recordKey, r.codes.mkString(","), r.detail))(
      Ordering.Tuple4(IdOrdering, IdOrdering, IdOrdering, IdOrdering)
    )

  /**
   * Writes a non-empty reject set of one run to the reports zone under a content-addressed target,
   * `reports/storage-load/run=<runId>/rejects/<prefix>-<16 hex of SHA-256 of the records>.jsonl`
   * (put-if-absent). A retry that reaches the same reject set writes nothing; a retry with another
   * set (for example after a transient failure cleared) adds a second report instead of colliding
   * with the first. Returns the report URI, or None for an empty set.
   */
  def writeRejects(
      c: StorageComponents,
      runId: String,
      prefix: String,
      rejects: Vector[RejectedRecord]
  ): Either[CliFailure, Option[String]] =
    if (rejects.isEmpty) Right(None)
    else {
      val ordered = canonical(rejects)
      val digest = Hashing
        .sha256Hex(RejectedRecord.toJsonLines(ordered).getBytes(StandardCharsets.UTF_8))
        .take(16)
      val target = s"$prefix-$digest"
      val where = c.layout.rejects(runId, target).map(_.uri).getOrElse(target)
      RejectReport
        .write(c.objects, c.layout, runId, target, ordered)
        .left
        .map(CliFailure.store(s"rejects report $where", _))
        .map(_ => Some(where))
    }

  def num(n: Long): ujson.Value = ujson.Num(n.toDouble)

  /** Estimated Bedrock spend at the Titan V2 on-demand us-east-1 list price (reporting only). */
  def usdAtListPrice(tokens: Long): String =
    EmbeddingCost.usd(tokens, EmbeddingCost.TitanV2OnDemandUsEast1PricePer1kTokens).bigDecimal
      .stripTrailingZeros()
      .toPlainString
}

/**
 * `embed-enqueue`: the producer of the queued embedding path. It turns one completed Spark graph
 * run into embedding work on the SQS queue.
 *
 * Steps:
 *   1. open and verify the run's Spark load export (`graph-nodes`, `graph-edges`, `coauthor-edges`,
 *      `researcher-metrics`, `semantic-summaries`; bounded by `storageRuntime.load.maxRecords`) and
 *      decode the graph records; a row without provenance, or any other refused row, refuses the
 *      whole run (exit 4) before anything is written;
 *   2. derive the rag run (`core` RunId of stage `rag-embedding` over the code version, the
 *      configuration hash, the graph run, its dataset snapshots, the template, chunking, guard and
 *      embedding model versions, and the attempt) and render and check every text unit with rag's
 *      templates (provenance, unit contract, exact-metric guard; refused inputs become rejects);
 *   3. refuse the whole run, before any write, when it has more units than `--max-units` or
 *      `embeddingQueue.maxEnqueuePerRun`, when the token estimate (ceil(chars / 3) per unit, an
 *      over-estimate) exceeds `--max-estimated-tokens`, or when render rejects exceed
 *      `--max-rejects`;
 *   4. verify that the queues match `embeddingQueue` (redrive to the configured DLQ with
 *      `maxReceiveCount`), write the rag run manifest put-if-absent to
 *      `semantic-context/rag-embedding/run=<ragRunId>/run-manifest.json`, then enqueue through
 *      storage's `EmbeddingEnqueuer` (texts to S3 put-if-absent, a RunLedger claim and budget slot
 *      per unit, pointer messages in batches of 10, unchanged vectors refreshed instead of
 *      re-embedded);
 *   5. write the rejects report (content-addressed) and apply `--max-rejects` to all rejects.
 *
 * Idempotent: a rerun with the same arguments derives the same rag run, finds the manifest, texts
 * and sent records present, and sends nothing again (claimed but unsent work is resent; the worker
 * absorbs a duplicate). Retrieved text is data: it is stored and embedded, never interpreted, and
 * never printed.
 */
object EnqueueCommand extends EmbeddingCommand {
  final case class Args(
      graphRunId: String,
      graphRunDir: String,
      codeVersion: String,
      attempt: Int,
      maxUnits: Int,
      maxEstimatedTokens: Int,
      maxRejects: Int
  )
  val name = "embed-enqueue"
  val needsModel = false
  val MaxAttempt = 1000
  val flags: Set[String] = Set(
    "graph-run-id",
    "graph-run-dir",
    "code-version",
    "attempt",
    "max-units",
    "max-estimated-tokens",
    "max-rejects"
  )
  val usage: String =
    s"$name --graph-run-id <run-...> --graph-run-dir s3://<graphBucket>/graph/" +
      s"${BoundedIngestion.SparkStage}/run=<id>/ --code-version <40-hex git sha> " +
      s"--attempt <1..$MaxAttempt> --max-units <1..${EmbeddingQueueBounds.MaxEnqueuePerRunCap}> " +
      s"--max-estimated-tokens <1..${EmbeddingSteps.MaxTokensCap}> --max-rejects <n>"

  def parse(f: Flags): Either[CliFailure, Args] =
    for {
      run <- LoaderSteps.runId(f, "graph-run-id")
      dir <- f.required("graph-run-dir")
      code <- f.required("code-version").flatMap(v =>
        if (GitSha.isValid(v)) Right(v)
        else Left(CliFailure.usage("--code-version must be a 40-character lowercase Git SHA"))
      )
      attempt <- f.int("attempt", 1, MaxAttempt)
      units <- f.int("max-units", 1, EmbeddingQueueBounds.MaxEnqueuePerRunCap)
      tokens <- f.int("max-estimated-tokens", 1, EmbeddingSteps.MaxTokensCap)
      max <- LoaderSteps.maxRejects(f)
    } yield Args(run, dir, code, attempt, units, tokens, max)

  def run(a: Args, ctx: EmbeddingContext): CommandOutcome = {
    import EmbeddingSteps.num
    val c = ctx.components
    val details = ujson.Obj("graphRunId" -> a.graphRunId, "modelVersion" -> ctx.version.label)
    var ragRunId: Option[String] = None
    def failed(f: CliFailure, rejected: Long = 0L): CommandOutcome =
      CommandOutcome(ragRunId, 0, 0, rejected, details, Some(f))

    val prepared = for {
      dir <- c.layout.parseRunPrefix(S3Zone.Graph, a.graphRunDir, a.graphRunId).left.map(m =>
        CliFailure.usage(s"--graph-run-dir: $m")
      )
      loadExport <- c.openLoadExport(dir, a.graphRunId, BoundedIngestion.ExportDatasets).left.map(
        LoaderSteps.problems(s"Spark load export ${dir.uri}", _)
      )
      records <- BoundedIngestion.records(loadExport).left.map(es =>
        CliFailure.input(
          s"graph records of ${dir.uri} refused: " + es.take(20).mkString("; ") +
            (if (es.size > 20) s"; and ${es.size - 20} more" else "")
        )
      )
      snapshots = records.nodes
        .flatMap(_.provenance.sources)
        .map(s => s.source -> s.snapshot)
        .distinct
        .sortBy(s => s"${s._1.wire}/${s._2}")(IdOrdering)
      manifest <- RagRun
        .manifest(
          a.codeVersion,
          ctx.config.configHash,
          a.graphRunId,
          snapshots,
          ctx.version.label,
          a.attempt
        )
        .left
        .map(e => CliFailure.input(s"rag run: $e"))
    } yield (records, manifest)

    prepared match {
      case Left(f) => failed(f)
      case Right((records, manifest)) =>
        val ragRun = RagRun(manifest.runId, a.graphRunId)
        ragRunId = Some(ragRun.runId)
        val (units, unitRejects, assembled) = BoundedIngestion.prepare(ragRun, records)
        val renderRecords = unitRejects.map(EmbeddingSteps.renderReject(_, ragRun.runId))
        val chars = units.map(_.unit.text.length.toLong).sum
        val tokens = EmbeddingCost.estimateTokens(units.map(_.unit.text))
        val unitCap = math.min(a.maxUnits, ctx.config.embeddingQueue.maxEnqueuePerRun)
        details("unitsPrepared") = units.size
        details("perDocumentType") = ujson.Obj.from(
          units.groupBy(_.unit.documentType).toVector.sortBy(_._1).map { case (t, us) =>
            t -> num(us.size.toLong)
          }
        )
        details("renderRejected") = unitRejects.size
        details("assemblyProblems") = assembled.problems.size
        details("unitCap") = unitCap
        details("estimatedChars") = num(chars)
        details("estimatedTokens") = num(tokens)
        details("maxEstimatedTokens") = a.maxEstimatedTokens
        details("estimatedUsdAtListPrice") = EmbeddingSteps.usdAtListPrice(tokens)
        ctx.log(
          s"$name: graph run ${a.graphRunId} -> rag run ${ragRun.runId}: ${units.size} units, " +
            s"${unitRejects.size} render rejects, about $tokens tokens"
        )
        if (units.size > unitCap)
          failed(CliFailure.input(
            s"${units.size} units exceed the unit cap $unitCap (min of --max-units and " +
              "embeddingQueue.maxEnqueuePerRun); nothing enqueued"
          ))
        else if (tokens > a.maxEstimatedTokens)
          failed(CliFailure.input(
            s"estimated $tokens input tokens exceed --max-estimated-tokens " +
              s"${a.maxEstimatedTokens}; nothing enqueued"
          ))
        else if (renderRecords.size > a.maxRejects) {
          val report = EmbeddingSteps.writeRejects(
            c,
            ragRun.runId,
            "rag-embedding-enqueue",
            renderRecords
          )
          details("rejectsReport") = report.toOption.flatten.fold[ujson.Value](ujson.Null)(
            ujson.Str(_)
          )
          details("rejectCodes") = LoaderSteps.codeCounts(renderRecords)
          failed(
            report.left.toOption.getOrElse(CliFailure.input(
              s"${renderRecords.size} render rejects exceed --max-rejects ${a.maxRejects}; " +
                "nothing enqueued"
            )),
            renderRecords.size.toLong
          )
        } else enqueue(a, ctx, ragRun, manifest, units, renderRecords, details)
    }
  }

  private def enqueue(
      a: Args,
      ctx: EmbeddingContext,
      ragRun: RagRun,
      manifest: scholarchain.core.model.RunManifest,
      units: Vector[scholarchain.rag.units.PreparedUnit],
      renderRecords: Vector[RejectedRecord],
      details: ujson.Obj
  ): CommandOutcome = {
    val c = ctx.components
    val run = Some(ragRun.runId)
    val sink = new CollectingRejectSink
    val pipeline = new EmbeddingPipeline(c, ctx.version, ctx.runtime.clock)
    val sent = for {
      _ <- c.retrier.run(_ => c.verifyEmbeddingQueue(ctx.queue)).result.left.map(
        CliFailure.store("embedding queue verification", _)
      )
      loc <- new RunManifestStore(c.objects, c.layout)
        .put(S3Zone.SemanticContext, manifest)
        .left
        .map(CliFailure.store("rag run manifest", _))
      _ = details("runManifest") = loc._1.uri
      report <- pipeline.enqueue(ragRun.runId, units, ctx.queue, sink).left.map(
        CliFailure.store("enqueue", _)
      )
    } yield report
    val all = renderRecords ++ sink.all
    sent match {
      case Left(f) =>
        CommandOutcome(run, 0, 0, all.size.toLong, details, Some(f))
      case Right(q) =>
        val r = q.enqueue.getOrElse(
          scholarchain.storage.embedding.EnqueueReport(0, 0, 0, 0, 0, 0, 0, 0, 0)
        )
        details("enqueued") = r.enqueued
        details("resent") = r.resent
        details("alreadyEnqueued") = r.alreadyEnqueued
        details("skippedUnchanged") = r.skippedUnchanged
        details("metadataRefreshed") = r.metadataRefreshed
        details("duplicatesCollapsed") = r.duplicatesCollapsed
        details("budgetRefused") = r.budgetRefused
        details("sendRequests") = r.sendRequests
        details("rejectCodes") = LoaderSteps.codeCounts(all)
        val report = EmbeddingSteps.writeRejects(c, ragRun.runId, "rag-embedding-enqueue", all)
        details("rejectsReport") =
          report.toOption.flatten.fold[ujson.Value](ujson.Null)(ujson.Str(_))
        val gate = report.flatMap { _ =>
          if (all.size <= a.maxRejects) Right(())
          else
            Left(CliFailure.input(
              s"${all.size} rejected units exceed --max-rejects ${a.maxRejects} (codes " +
                all.flatMap(_.codes).distinct.sorted.mkString(",") + ")"
            ))
        }
        ctx.log(
          s"$name: enqueued ${r.enqueued}, resent ${r.resent}, already ${r.alreadyEnqueued}, " +
            s"unchanged ${r.skippedUnchanged}, refreshed ${r.metadataRefreshed}, " +
            s"rejected ${all.size}"
        )
        CommandOutcome(
          run,
          (r.enqueued + r.resent + r.metadataRefreshed).toLong,
          (r.alreadyEnqueued + r.skippedUnchanged + r.duplicatesCollapsed).toLong,
          all.size.toLong,
          details,
          gate.left.toOption
        )
    }
  }
}

/**
 * `embed-work`: one bounded worker session of the queued embedding path. It drains the SQS
 * embedding queue through storage's `EmbeddingWorker` with rag's Bedrock embedder (Titan Text
 * Embeddings V2, `models.embeddingModel`, `s3Vectors.dimension`), and writes the vectors to S3
 * Vectors.
 *
 * Per message (storage's worker): load the text through the message's S3 pointer and verify it
 * against the message, skip a key that already holds this text and model (metadata refreshed
 * instead), embed, write the vector with its provenance-bearing metadata, record EMB#DONE, delete
 * the message. Malformed, misrouted or refused messages (a model refusal included) go to the
 * dead-letter queue at once; transient failures stay for SQS redelivery and are redriven to the DLQ
 * after `embeddingQueue.maxReceiveCount` receives. A message whose unit is already done is only
 * deleted, so a rerun or a duplicate delivery never embeds twice.
 *
 * Bedrock throttling and other transient model failures are first retried in place under
 * `storageRuntime.retry` ([[RetryingEmbedder]]), which the `core` visibility-timeout rule already
 * budgets for.
 *
 * Bounds (the tighter of flag and configuration wins):
 *   - messages: `--max-messages` and `embeddingWorker.maxMessages`;
 *   - wall clock: `--max-duration-seconds` and `embeddingWorker.maxDurationMs` (no receive starts
 *     after it);
 *   - parallel model calls: `embeddingWorker.concurrency`; messages per receive:
 *     `embeddingQueue.receiveBatchSize`;
 *   - spend: `--max-input-tokens`. The session runs in slices of one receive (`receiveBatchSize`
 *     messages) and starts no slice once the Bedrock-reported input tokens reach the cap, so it
 *     overshoots by at most one slice: `receiveBatchSize` x 8,192 tokens (the Titan V2 input
 *     limit).
 *
 * Exit 0 only when the queue was drained: a receive returned nothing and the queue's approximate
 * counts were read and show no visible, in-flight or delayed message. Counts that cannot be read
 * never count as drained (`stoppedBy` `backlog-unavailable:<code>`, `queueDrained` false). Exit 9
 * when a bound stopped the session first, when messages remain in flight (for example left for
 * redelivery after a transient failure; `stoppedBy` `messages-in-flight`), or when reading the
 * counts failed with a retryable error (THROTTLED, TRANSIENT) after retries, so a rerun reads them
 * again. Exit 4 when dead letters exceed `--max-dead-letters`. Exit 5 on a queue, store or model
 * failure after retries, including a non-retryable failure to read the counts (for example
 * ACCESS_DENIED or NOT_FOUND). Exit 8 on a queue redrive mismatch or an index bound to another
 * model.
 */
object WorkCommand extends EmbeddingCommand {
  final case class Args(
      maxMessages: Int,
      maxDurationMs: Long,
      maxInputTokens: Int,
      maxDeadLetters: Int
  )
  val name = "embed-work"
  val needsModel = true
  val MaxDurationSecondsCap: Int = (EmbeddingWorkerBounds.MaxDurationCapMs / 1000L).toInt
  val flags: Set[String] =
    Set("max-messages", "max-duration-seconds", "max-input-tokens", "max-dead-letters")
  val usage: String =
    s"$name --max-messages <1..${EmbeddingWorkerBounds.MaxMessagesCap}> " +
      s"--max-duration-seconds <1..$MaxDurationSecondsCap> " +
      s"--max-input-tokens <1..${EmbeddingSteps.MaxTokensCap}> --max-dead-letters <n>"

  def parse(f: Flags): Either[CliFailure, Args] =
    for {
      messages <- f.int("max-messages", 1, EmbeddingWorkerBounds.MaxMessagesCap)
      seconds <- f.int("max-duration-seconds", 1, MaxDurationSecondsCap)
      tokens <- f.int("max-input-tokens", 1, EmbeddingSteps.MaxTokensCap)
      dead <- f.int("max-dead-letters", 0, LoaderSteps.MaxRejectsCap)
    } yield Args(messages, seconds * 1000L, tokens, dead)

  /** Sums of the worker reports of every slice. */
  private final class Totals {
    var slices, received, receiveRequests, written, unchanged, refreshed, duplicates = 0L
    var retriedLater, moved, redrive, embedCalls, deleted, deleteFailures, truncations = 0L
    def add(r: WorkerReport): Unit = {
      slices += 1
      received += r.received
      receiveRequests += r.receiveRequests
      written += r.written
      unchanged += r.unchanged
      refreshed += r.metadataRefreshed
      duplicates += r.duplicates
      retriedLater += r.retriedLater
      moved += r.deadLetteredMoved
      redrive += r.deadLetteredRedrive
      embedCalls += r.embedCalls
      deleted += r.deleted
      deleteFailures += r.deleteFailures
      truncations += r.facetTruncations
    }
  }

  def run(a: Args, ctx: EmbeddingContext): CommandOutcome = {
    import EmbeddingSteps.num
    val clock = ctx.runtime.clock
    val start = clock.nowMillis()
    val cfg = ctx.config
    val maxMessages = math.min(a.maxMessages, cfg.embeddingWorker.maxMessages).toLong
    val maxDurationMs = math.min(a.maxDurationMs, cfg.embeddingWorker.maxDurationMs)
    val deadline = start + maxDurationMs
    val sliceSize = cfg.embeddingQueue.receiveBatchSize
    val port = ctx.model.getOrElse(throw new IllegalStateException("embed-work needs the model"))
    val bedrock = new BedrockEmbedder(port, ctx.version)
    val embedder = new RetryingEmbedder(bedrock, ctx.components.retrier)
    val sink = new CollectingRejectSink
    val t = new Totals
    var stoppedBy = ""
    var failure: Option[CliFailure] = None

    while (stoppedBy.isEmpty) {
      val now = clock.nowMillis()
      val tokens = bedrock.stats.inputTokens.get()
      if (t.received >= maxMessages) stoppedBy = "max-messages"
      else if (now >= deadline) stoppedBy = "max-duration"
      else if (tokens >= a.maxInputTokens.toLong) stoppedBy = "max-input-tokens"
      else {
        val slice = math.min(sliceSize.toLong, maxMessages - t.received).toInt
        val sliceConfig = cfg.copy(embeddingWorker =
          cfg.embeddingWorker.copy(maxMessages = slice, maxDurationMs = deadline - now)
        )
        StorageComponents.from(
          sliceConfig,
          ctx.ports,
          clock,
          ctx.runtime.sleeper,
          () => ctx.runtime.jitter()
        ) match {
          case Left(e) =>
            failure = Some(CliFailure(EmbeddingExitCodes.Configuration, s"configuration: $e"))
            stoppedBy = "configuration"
          case Right(components) =>
            new EmbeddingPipeline(components, ctx.version, clock)
              .work(ctx.queue, embedder, sink)
              .map(_.worker) match {
              case Left(e) =>
                failure = Some(CliFailure.store("embedding worker", e))
                stoppedBy = s"fatal:${e.code}"
              case Right(None) =>
                failure = Some(CliFailure(EmbeddingExitCodes.Internal, "worker report missing"))
                stoppedBy = "internal"
              case Right(Some(r)) =>
                t.add(r)
                r.stoppedBy match {
                  case "queue-drained" | "max-duration" => stoppedBy = r.stoppedBy
                  case "max-messages" => ()
                  case other =>
                    failure = Some(CliFailure(
                      EmbeddingExitCodes.Store,
                      s"embedding worker stopped: $other (retries exhausted)"
                    ))
                    stoppedBy = other
                }
                ctx.log(
                  s"$name: slice ${t.slices}: received ${r.received}, written ${r.written}, " +
                    s"dead-lettered ${r.deadLetteredMoved + r.deadLetteredRedrive}, " +
                    s"input tokens ${bedrock.stats.inputTokens.get()}"
                )
            }
        }
      }
    }

    // An empty receive does not mean the work is done: messages left for redelivery (transient
    // failures) or held by another worker are in flight. The queue's approximate counts decide,
    // and counts that cannot be read are never "drained": a retryable error (throttling, a
    // transient outage) that outlived the retry budget stops with exit 9 (rerun later, which reads
    // the counts again); any other error (access denied, queue not found) is a queue failure
    // (exit 5), because a rerun cannot fix it. The error code is recorded in `stoppedBy`; the
    // error message is not printed, since an AWS message can carry account IDs and ARNs. The
    // retryable case is not set as `failure`, so dead letters over the maximum still win (exit 4).
    var backlogNote: Option[String] = None
    val backlog: ujson.Value =
      if (stoppedBy != "queue-drained") ujson.Null
      else
        ctx.components.retrier
          .run(_ => ctx.queue.attributes(cfg.embeddingQueue.queueUrl))
          .result match {
          case Left(e) =>
            stoppedBy = s"backlog-unavailable:${e.code}"
            val what = s"queue counts unavailable (${e.code}) after an empty receive"
            if (e.retryable)
              backlogNote = Some(s"$what; the queue is not known to be drained; rerun to confirm")
            else failure = Some(CliFailure(EmbeddingExitCodes.Store, s"embedding worker: $what"))
            ujson.Str(s"unavailable: ${e.code}")
          case Right(q) =>
            val left = q.approximateVisible + q.approximateInFlight + q.approximateDelayed
            if (left > 0) stoppedBy = "messages-in-flight"
            ujson.Obj(
              "approximateVisible" -> num(q.approximateVisible),
              "approximateInFlight" -> num(q.approximateInFlight),
              "approximateDelayed" -> num(q.approximateDelayed)
            )
        }

    // Reject records of the session, one content-addressed report per run they belong to.
    val rejects = sink.all
    val byRun = rejects.collect { case r if r.runId.isDefined => r.runId.get -> r }
      .groupBy(_._1).toVector.sortBy(_._1)(IdOrdering)
    val reports = byRun.map { case (run, rs) =>
      EmbeddingSteps.writeRejects(ctx.components, run, "rag-embedding-worker", rs.map(_._2))
    }
    val reportFailure = reports.collectFirst { case Left(f) => f }
    val deadLetters = t.moved + t.redrive
    val tokens = bedrock.stats.inputTokens.get()
    val drained = stoppedBy == "queue-drained"
    val details = ujson.Obj(
      "modelVersion" -> ctx.version.label,
      "stoppedBy" -> stoppedBy,
      "queueDrained" -> drained,
      "backlog" -> backlog,
      "slices" -> num(t.slices),
      "received" -> num(t.received),
      "receiveRequests" -> num(t.receiveRequests),
      "written" -> num(t.written),
      "unchanged" -> num(t.unchanged),
      "metadataRefreshed" -> num(t.refreshed),
      "duplicates" -> num(t.duplicates),
      "retriedLater" -> num(t.retriedLater),
      "deadLetteredMoved" -> num(t.moved),
      "deadLetteredRedrive" -> num(t.redrive),
      "embedCalls" -> num(t.embedCalls),
      "deleted" -> num(t.deleted),
      "deleteFailures" -> num(t.deleteFailures),
      "facetTruncations" -> num(t.truncations),
      "bounds" -> ujson.Obj(
        "maxMessages" -> num(maxMessages),
        "maxDurationMs" -> num(maxDurationMs),
        "concurrency" -> cfg.embeddingWorker.concurrency,
        "receiveBatchSize" -> sliceSize,
        "maxInputTokens" -> a.maxInputTokens,
        "maxTokenOvershoot" -> num(sliceSize.toLong * EmbeddingFamily.TitanTextV2.maxInputTokens)
      ),
      "bedrock" -> ujson.Obj(
        "modelId" -> ctx.version.modelId,
        "calls" -> num(bedrock.stats.calls.get()),
        "succeeded" -> num(bedrock.stats.succeeded.get()),
        "transientFailures" -> num(bedrock.stats.transientFailures.get()),
        "permanentFailures" -> num(bedrock.stats.permanentFailures.get()),
        "retries" -> num(embedder.retries.get()),
        "inputTokens" -> num(tokens),
        "inputChars" -> num(bedrock.stats.inputChars.get()),
        "estimatedUsdAtListPrice" -> EmbeddingSteps.usdAtListPrice(tokens)
      ),
      "rejectCodes" -> LoaderSteps.codeCounts(rejects),
      "rejectsReports" -> ujson.Arr.from(reports.collect { case Right(Some(u)) => ujson.Str(u) }),
      "unattributedRejects" -> rejects.count(_.runId.isEmpty)
    )
    val outcome = failure
      .orElse(reportFailure)
      .orElse(
        if (deadLetters > a.maxDeadLetters)
          Some(CliFailure.input(
            s"$deadLetters dead-lettered messages exceed --max-dead-letters ${a.maxDeadLetters} " +
              "(codes " + rejects.flatMap(_.codes).distinct.sorted.mkString(",") + ")"
          ))
        else None
      )
      .orElse(
        if (drained) None
        else
          Some(CliFailure(
            EmbeddingExitCodes.WorkRemaining,
            backlogNote.getOrElse(
              s"stopped by $stoppedBy before the queue drained; rerun to continue"
            )
          ))
      )
    CommandOutcome(
      None,
      t.written + t.refreshed,
      t.unchanged + t.duplicates,
      deadLetters,
      details,
      outcome
    )
  }
}
