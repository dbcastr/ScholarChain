package scholarchain.storage.cli

import scholarchain.storage.dynamodb.WriteOutcome
import scholarchain.storage.loaders.{RecordFailure, RunManifestRecorder}
import scholarchain.storage.s3.S3Zone

/**
 * `record-run-manifest`: records the run manifest of one committed Spark graph run in the RunLedger
 * (item `(runId, MANIFEST)`), the item the query services bind to at startup (services
 * `Composition.binding`). See [[RunManifestRecorder]] for the data contract and every check.
 *
 * `--graph-run-dir` must be exactly the canonical run directory
 * `s3://<storage.graphBucket>/graph/spark-graph-analytics/run=<graph-run-id>/` (exit 2 otherwise,
 * nothing read). Then `run-manifest.json` and the commit marker are read and checked (exit 4 on any
 * refusal, nothing written; exit 5 when S3 fails), and the manifest is written put-if-absent with
 * `manifestUri` = the `s3://` URI it was read from: exit 0 when created or already present with
 * identical content (`loaded` 1 or `skipped` 1), exit 8 when the run already holds another manifest
 * (CONFLICT, nothing overwritten), exit 5 when DynamoDB fails. Writes no rejects report (there are
 * no row-level rejects). Structured JSON lines go to standard error: `run_manifest_read` once the
 * manifest is accepted, then `run_manifest_recorded` or `run_manifest_refused`, each with the run
 * ID and, once known, the manifest URI and content hash; nothing else of the manifest is logged. No
 * secret is logged, and no configuration value other than the graph bucket name inside the run
 * directory URI and the manifest URI (also in the summary details and in error messages).
 */
object RecordRunManifestCommand extends LoaderCommand {
  final case class Args(graphRunId: String, graphRunDir: String)
  val name = "record-run-manifest"
  val flags: Set[String] = Set("graph-run-id", "graph-run-dir")
  val usage: String =
    s"$name --graph-run-id <run-...> --graph-run-dir " +
      s"s3://<graphBucket>/graph/${RunManifestRecorder.GraphStage}/run=<id>/"

  def parse(f: Flags): Either[CliFailure, Args] =
    for {
      run <- LoaderSteps.runId(f, "graph-run-id")
      dir <- f.required("graph-run-dir")
    } yield Args(run, dir)

  /** One structured log line (`event`, `command`, then `fields` in order). */
  def event(eventName: String, fields: Vector[(String, ujson.Value)]): String =
    ujson.write(
      ujson.Obj.from(Vector[(String, ujson.Value)]("event" -> eventName, "command" -> name) ++
        fields)
    )

  /** The exit-code failure of a recorder failure, and its problem codes. */
  def failure(f: RecordFailure): (CliFailure, Vector[String]) = f match {
    case RecordFailure.Refused(ps) =>
      (
        CliFailure.input(
          "run manifest refused: " + ps.take(20).map(p => s"${p.code} ${p.detail}").mkString("; ") +
            (if (ps.size > 20) s"; and ${ps.size - 20} more" else "")
        ),
        ps.map(_.code).distinct.sorted
      )
    case RecordFailure.Store(what, e) => (CliFailure.store(what, e), Vector(e.code))
  }

  def run(a: Args, ctx: LoaderContext): CommandOutcome = {
    val run = Some(a.graphRunId)
    val c = ctx.components
    val dir = for {
      d <- LoaderSteps.runDirectory(ctx, S3Zone.Graph, "graph-run-dir", a.graphRunDir, a.graphRunId)
      expected <- RunManifestRecorder.graphRunDirectory(c.layout, a.graphRunId).left
        .map(CliFailure.usage(_))
      _ <-
        if (d == expected) Right(())
        else Left(CliFailure.usage(s"--graph-run-dir must be ${expected.uri}"))
    } yield d
    dir match {
      case Left(f) => CommandOutcome.failed(run, f)
      case Right(d) =>
        val details = ujson.Obj("runDirectory" -> d.uri, "written" -> false)
        def refused(f: RecordFailure, where: Vector[(String, ujson.Value)]): CommandOutcome = {
          val (cli, codes) = failure(f)
          val codesJson = ujson.Arr.from(codes.map(ujson.Str(_)))
          details("problemCodes") = codesJson
          ctx.log(event(
            "run_manifest_refused",
            Vector[(String, ujson.Value)](
              "runId" -> a.graphRunId,
              "exitCode" -> cli.exitCode,
              "problemCodes" -> codesJson
            ) ++ where
          ))
          CommandOutcome(run, 0, 0, 0, details, Some(cli))
        }
        RunManifestRecorder.read(c.objects, d, a.graphRunId) match {
          case Left(f) => refused(f, Vector.empty)
          case Right(committed) =>
            val m = committed.manifest
            val where = Vector[(String, ujson.Value)](
              "manifestUri" -> committed.manifestUri,
              "contentHash" -> committed.contentHash
            )
            where.foreach { case (k, v) => details(k) = v }
            details("pipelineStage") = m.pipelineStage
            details("codeVersion") = m.codeVersion
            details("datasetSnapshots") = m.datasetSnapshots.size
            details("inputRunIds") = ujson.Arr.from(m.inputRunIds.map(ujson.Str(_)))
            ctx.log(event("run_manifest_read", Vector("runId" -> ujson.Str(m.runId)) ++ where))
            RunManifestRecorder.record(c.runLedger, committed) match {
              case Left(f) => refused(f, where)
              case Right(outcome) =>
                val wire = outcome match {
                  case WriteOutcome.Created => "CREATED"
                  case WriteOutcome.Unchanged => "UNCHANGED"
                }
                details("written") = true
                details("outcome") = wire
                ctx.log(event(
                  "run_manifest_recorded",
                  Vector[(String, ujson.Value)]("runId" -> m.runId, "outcome" -> wire) ++ where
                ))
                val created = if (outcome == WriteOutcome.Created) 1L else 0L
                CommandOutcome(run, created, 1L - created, 0, details, None)
            }
        }
    }
  }
}
