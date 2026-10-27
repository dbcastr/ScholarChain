package scholarchain.er.evaluation

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import scholarchain.core.json.CoreJson
import scholarchain.core.model.RunManifest
import scholarchain.er.model.PairDecision
import scholarchain.er.pipeline.{Args, Out}
import scholarchain.er.policy.Thresholds
import scholarchain.er.review.{ReviewItem, ReviewQueue, SyntheticSamples}
import upickle.default.read

/**
 * Gold-set evaluation command.
 *
 * {{{
 * --run <dir>            an entity-resolution run directory (<out>/run=<runId>)
 * --queue <file>         the review queue the labels refer to
 * --labels <path>        a label file or a directory of *.jsonl label files (may be absent)
 * --samples <dir>        required: the datasets/samples root. The synthetic-ID set is recomputed
 *                        from its provenance sidecars; the queue is refused unless its manifest
 *                        (<queue>.manifest.json) records the same syntheticIdSetHash and count,
 *                        the root has a sidecar for every source in the queue, and every item's
 *                        synthetic flags equal the recomputed ones
 * --out <file>           optional report path (default <run>/reports/er-evaluation-report.json)
 * --require-gold true    exit with status 3 unless the report is GOLD
 * }}}
 */
object EvaluationCli {
  val Options: Set[String] = Set("run", "queue", "labels", "samples", "out", "require-gold")

  def main(args: Array[String]): Unit =
    run(args) match {
      case Right((report, text)) =>
        println(text)
        if (
          report.mode != Evaluation.Mode.Gold &&
          Args.parse(args, Options).toOption.flatMap(_.get("require-gold")).contains("true")
        ) {
          System.err.println("evaluation: gold metrics refused (see modeReason)")
          sys.exit(3)
        }
      case Left(e) =>
        System.err.println(s"evaluation: $e")
        sys.exit(2)
    }

  private def lines(p: Path): Vector[String] =
    new String(
      Files.readAllBytes(p),
      StandardCharsets.UTF_8
    ).split('\n').toVector.filter(_.trim.nonEmpty)

  /**
   * Fails closed unless the queue's synthetic flags are those of `samplesRoot`: the queue manifest
   * must exist, name the review-queue stage, own every item (run ID), and record the
   * `syntheticIdSetHash` and `syntheticIdCount` recomputed here; the root must cover every source
   * in the queue; and every item side's flag must equal the recomputed one.
   */
  def verifyQueue(
      queuePath: Path,
      queue: Vector[ReviewItem],
      samplesRoot: Path
  ): Either[String, Unit] = {
    val manifestPath = Paths.get(queuePath.toString + ".manifest.json")
    for {
      sidecars <- SyntheticSamples.loadSidecars(samplesRoot)
      synthetic = SyntheticSamples.ids(sidecars)
      _ <- SyntheticSamples.requireSources(samplesRoot, sidecars, ReviewQueue.sourcesOf(queue))
      _ <- if (Files.isRegularFile(manifestPath)) Right(())
      else Left(s"no queue run manifest at $manifestPath")
      manifest <- CoreJson.decode[RunManifest](
        new String(Files.readAllBytes(manifestPath), StandardCharsets.UTF_8).trim
      ).left.map(e => s"invalid queue run manifest $manifestPath: $e")
      _ <- if (manifest.pipelineStage == ReviewQueue.Producer) Right(())
      else Left(s"$manifestPath is not a review-queue manifest (${manifest.pipelineStage})")
      _ <- queue.find(_.provenance.runId != manifest.runId) match {
        case None => Right(())
        case Some(i) =>
          Left(s"queue item ${i.itemId} has run ${i.provenance.runId}, manifest ${manifest.runId}")
      }
      expected = SyntheticSamples.setHash(synthetic)
      recorded = manifest.parameters.get("syntheticIdSetHash")
      _ <- if (recorded.contains(expected)) Right(())
      else
        Left(
          s"queue manifest syntheticIdSetHash ${recorded.getOrElse("(absent)")} differs from " +
            s"$expected recomputed from --samples $samplesRoot: the queue was built against " +
            "other samples; rebuild it"
        )
      _ <- if (manifest.parameters.get("syntheticIdCount").contains(synthetic.size.toString))
        Right(())
      else Left(s"queue manifest syntheticIdCount differs from ${synthetic.size}")
      _ <- queue.flatMap(i => Vector(i.a, i.b).map(i -> _)).find { case (_, side) =>
        side.syntheticSourceRecord != SyntheticSamples.flagOf(side, synthetic)
      } match {
        case None => Right(())
        case Some((i, side)) =>
          Left(
            s"queue item ${i.itemId} side ${side.ref.id}: synthetic flag " +
              s"${side.syntheticSourceRecord} disagrees with --samples $samplesRoot"
          )
      }
    } yield ()
  }

  def run(args: Array[String]): Either[String, (Evaluation.Report, String)] =
    for {
      a <- Args.parse(args, Options)
      runDir <- a.get("run").map(Paths.get(_)).toRight("--run is required")
      queuePath <- a.get("queue").map(Paths.get(_)).toRight("--queue is required")
      labelsPath <- a.get("labels").map(Paths.get(_)).toRight("--labels is required")
      reportFile = runDir.resolve("reports/er-run-report.json")
      _ <- if (Files.exists(reportFile)) Right(()) else Left(s"no run report at $reportFile")
      runReport = ujson.read(new String(Files.readAllBytes(reportFile), StandardCharsets.UTF_8))
      t = runReport("thresholds")
      thresholds = Thresholds(
        t("acceptThreshold").num,
        t("rejectThreshold").num,
        t("llmBandMin").num,
        t("llmBandMax").num
      )
      decisions =
        lines(runDir.resolve("pair-decisions/part-00000.jsonl")).map(read[PairDecision](_))
      samplesArg <- a.get("samples").toRight(
        "--samples is required (the datasets/samples root the queue's synthetic flags come from)"
      )
      queue = ReviewQueue.load(queuePath)
      _ <- verifyQueue(queuePath, queue, Paths.get(samplesArg).normalize())
      loaded = GoldLabels.load(labelsPath)
    } yield {
      val report = Evaluation.evaluate(
        loaded._1,
        loaded._2,
        queue,
        decisions,
        thresholds,
        runReport("runId").str,
        runReport("policyVersion").str
      )
      val out = a.get(
        "out"
      ).map(Paths.get(_)).getOrElse(runDir.resolve("reports/er-evaluation-report.json"))
      val text = report.json.render(indent = 2)
      Out.writeText(out, text)
      (report, s"evaluation report (${report.mode.wire}) -> $out\n$text")
    }
}
