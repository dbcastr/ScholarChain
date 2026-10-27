package scholarchain.er.pipeline

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import scholarchain.core.json.CoreJson
import scholarchain.core.model.{MatchDecision, RunManifest}
import scholarchain.er.{Fx, SyntheticWorld}
import scholarchain.er.evaluation.{EvaluationCli, GoldLabel}
import scholarchain.er.input.{ExportInputs, ExportReader}
import scholarchain.er.review.{Repo, ReviewQueue, ReviewQueueCli}

object ExportFixture {

  /** Writes inputs as a Hadoop graph export (graph-export-manifest-v1, one part file each). */
  def write(dir: Path, in: ExportInputs): Path = {
    def part(path: String, lines: Vector[String]): ujson.Value = {
      val d = dir.resolve(path)
      Files.createDirectories(d)
      Files.write(
        d.resolve("part-r-00000"),
        lines.map(_ + "\n").mkString.getBytes(StandardCharsets.UTF_8)
      )
      ujson.Arr("part-r-00000")
    }
    def enc[A: upickle.default.Writer: scholarchain.core.validation.Validator](a: A) =
      CoreJson.encode(a).toOption.get
    val datasets = Vector(
      (
        "match-candidates",
        "candidates/match-candidates",
        "match-candidate-v1",
        in.candidates.map(enc(_))
      ),
      ("author-mentions", "normalize/mentions", "author-mention-v1", in.mentions.map(enc(_))),
      ("works", "normalize/works", "work-v2", in.works.map(enc(_))),
      (
        "researcher-profile-evidence",
        "normalize/profiles",
        "researcher-profile-evidence-v1",
        in.profiles.map(enc(_))
      ),
      ("citations", "normalize/citations", "citation-link-v1", in.citations.map(enc(_)))
    )
    val manifest = ujson.Obj(
      "schemaVersion" -> "graph-export-manifest-v1",
      "runId" -> in.hadoopRunId,
      "datasets" -> ujson.Arr.from(datasets.map { case (n, p, v, ls) =>
        ujson.Obj("name" -> n, "path" -> p, "schemaVersion" -> v, "files" -> part(p, ls))
      })
    )
    Files.write(
      dir.resolve("graph-export-manifest.json"),
      manifest.render().getBytes(StandardCharsets.UTF_8)
    )
    dir
  }
}

class PipelineCliSuite extends munit.FunSuite {
  private def lines(p: Path) =
    new String(
      Files.readAllBytes(p),
      StandardCharsets.UTF_8
    ).split('\n').toVector.filter(_.nonEmpty)

  private val config = Repo.module.resolve("config/er-local.yaml").toString
  private val samplesRoot = Repo.root.resolve("datasets/samples")

  test("export reader validates every record and reports invalid lines instead of defaulting") {
    val (in, _) = SyntheticWorld.build(1)
    val dir = ExportFixture.write(Files.createTempDirectory("er-export"), in)
    val m = dir.resolve("normalize/mentions/part-r-00000")
    Files.write(
      m,
      (new String(Files.readAllBytes(m), StandardCharsets.UTF_8) +
        """{"schemaVersion":"author-mention-v1"}""" + "\n").getBytes(StandardCharsets.UTF_8)
    )
    val read = ExportReader.read(dir).toOption.get
    assertEquals(read.mentions.size, in.mentions.size)
    assertEquals(read.rejects.map(_.dataset), Vector("author-mentions"))
  }

  test("resolve, queue, and evaluate end to end on a synthetic export (NOT GOLD)") {
    val (in, world) = SyntheticWorld.build(2)
    val dir = ExportFixture.write(Files.createTempDirectory("er-export"), in)
    val out = Files.createTempDirectory("er-out")
    val summary = ResolveCli.run(
      Array(
        "--export",
        dir.toString,
        "--config",
        config,
        "--out",
        out.toString,
        "--code-version",
        Fx.CodeSha,
        "--attempt",
        "1",
        "--adjudicator",
        "fake",
        "--decided-at",
        "2026-10-22T00:00:00Z"
      ),
      Map.empty
    )
    assert(summary.isRight, summary.toString)
    val runDir = Files.list(out).iterator().asScala.toVector.head
    val manifest =
      CoreJson.decode[RunManifest](lines(runDir.resolve("run-manifest.json")).head).toOption.get
    assertEquals(runDir.getFileName.toString, s"run=${manifest.runId}")
    assertEquals(manifest.inputRunIds, Vector(Fx.RunId))
    val decided = Vector("accepted", "rejected", "unresolved", "conflict").flatMap { o =>
      lines(runDir.resolve(s"decisions/$o/part-00000.jsonl")).map(l =>
        CoreJson.decode[MatchDecision](l).toOption.get
      )
    }
    assertEquals(decided.size, world.size)
    assert(decided.forall(_.runId == manifest.runId))
    assertEquals(lines(runDir.resolve("assignments/part-00000.jsonl")).size, in.mentions.size)

    val queue = Files.createTempDirectory("er-queue").resolve("queue.jsonl")
    assert(ReviewQueueCli.run(Array(
      "--export",
      dir.toString,
      "--samples",
      scholarchain.er.review.Repo.root.resolve("datasets/samples").toString,
      "--out",
      queue.toString,
      "--code-version",
      Fx.CodeSha
    )).isRight)
    val items = ReviewQueue.load(queue)
    assertEquals(items.size, world.size)

    val labelsDir = Files.createTempDirectory("er-labels")
    val none = EvaluationCli.run(Array(
      "--run",
      runDir.toString,
      "--queue",
      queue.toString,
      "--labels",
      labelsDir.toString,
      "--samples",
      samplesRoot.toString
    ))
    assertEquals(none.map(_._1.json("mode").str), Right("NOT_GOLD"))
    val byId = items.map(i => i.itemId -> i).toMap
    val synthetic = world.map { p =>
      val i = byId(p.candidate.candidateId)
      upickle.default.write(GoldLabel(
        GoldLabel.SchemaVersion,
        i.itemId,
        i.itemHash,
        if (p.isMatch) "MATCH" else "NON_MATCH",
        GoldLabel.Synthetic,
        "synthetic-generator",
        "2026-10-22",
        None
      ))
    }
    Files.write(
      labelsDir.resolve("synthetic.jsonl"),
      synthetic.mkString("\n").getBytes(StandardCharsets.UTF_8)
    )
    val withLabels = EvaluationCli.run(Array(
      "--run",
      runDir.toString,
      "--queue",
      queue.toString,
      "--labels",
      labelsDir.toString,
      "--samples",
      samplesRoot.toString
    ))
    val json = withLabels.toOption.get._1.json
    assertEquals(json("mode").str, "NOT_GOLD")
    assertEquals(json("labels")("syntheticFixture").num.toInt, world.size)
    assert(Files.exists(runDir.resolve("reports/er-evaluation-report.json")))
  }

  test("the resolver refuses a configuration naming an unimplemented policy version") {
    val (in, _) = SyntheticWorld.build(1)
    val dir = ExportFixture.write(Files.createTempDirectory("er-export"), in)
    val cfg = Files.createTempFile("er-config", ".yaml")
    Files.write(
      cfg,
      new String(
        Files.readAllBytes(java.nio.file.Paths.get(config)),
        StandardCharsets.UTF_8
      ).replace("er-policy-v2", "er-policy-v7").getBytes(StandardCharsets.UTF_8)
    )
    val r = ResolveCli.run(
      Array(
        "--export",
        dir.toString,
        "--config",
        cfg.toString,
        "--out",
        Files.createTempDirectory("o").toString,
        "--code-version",
        Fx.CodeSha,
        "--attempt",
        "1"
      ),
      Map.empty
    )
    assert(r.left.exists(_.contains("er-policy-v7")), r.toString)
  }

  // Review-02 finding A: the evaluation recomputes the synthetic-ID set and checks the queue.

  /** Resolves a synthetic export and builds its queue against `samples`. */
  private def resolvedQueue(samples: Path): (Path, Path) = {
    val (in, _) = SyntheticWorld.build(1)
    val dir = ExportFixture.write(Files.createTempDirectory("er-export"), in)
    val out = Files.createTempDirectory("er-out")
    val resolved = ResolveCli.run(
      Array(
        "--export",
        dir.toString,
        "--config",
        config,
        "--out",
        out.toString,
        "--code-version",
        Fx.CodeSha,
        "--attempt",
        "1",
        "--decided-at",
        "2026-10-22T00:00:00Z"
      ),
      Map.empty
    )
    assert(resolved.isRight, resolved.toString)
    val queue = Files.createTempDirectory("er-queue").resolve("queue.jsonl")
    val q = ReviewQueueCli.run(Array(
      "--export",
      dir.toString,
      "--samples",
      samples.toString,
      "--out",
      queue.toString,
      "--code-version",
      Fx.CodeSha
    ))
    assert(q.isRight, q.toString)
    (Files.list(out).iterator().asScala.toVector.head, queue)
  }

  private def evaluate(runDir: Path, queue: Path, samples: Option[Path]) =
    EvaluationCli.run(Array(
      "--run",
      runDir.toString,
      "--queue",
      queue.toString,
      "--labels",
      Files.createTempDirectory("er-labels").toString
    ) ++ samples.toVector.flatMap(s => Vector("--samples", s.toString)))

  /**
   * A samples root with one non-synthetic sidecar per source: a valid root with no synthetic IDs.
   */
  private def realOnlySamples(): Path = {
    val root = Files.createTempDirectory("er-samples-real-only")
    Vector("crossref", "dblp", "openalex", "orcid", "opencitations").foreach { d =>
      Files.write(
        root.resolve(s"$d.jsonl.provenance.yaml"),
        s"""sample_file: "$d.jsonl"\ndataset: "$d"\nsynthetic: false\n"""
          .getBytes(StandardCharsets.UTF_8)
      )
    }
    root
  }

  test("evaluation refuses to run without --samples") {
    val (runDir, queue) = resolvedQueue(samplesRoot)
    val r = evaluate(runDir, queue, None)
    assert(r.left.exists(_.contains("--samples is required")), r.left.toString)
  }

  test("evaluation refuses a queue built against other samples (synthetic-ID set hash differs)") {
    // The queue was built against a root with no synthetic records, so its manifest is internally
    // consistent; recomputing from the real samples root exposes it.
    val (runDir, queue) = resolvedQueue(realOnlySamples())
    val r = evaluate(runDir, queue, Some(samplesRoot))
    assert(r.left.exists(_.contains("syntheticIdSetHash")), r.left.toString)
    assert(!Files.exists(runDir.resolve("reports/er-evaluation-report.json")))
    // A samples subdirectory is refused as well (it lacks the candidates' sources).
    val sub = evaluate(runDir, queue, Some(samplesRoot.resolve("openalex")))
    assert(sub.left.exists(_.contains("no provenance sidecar for source")), sub.left.toString)
  }

  test("evaluation accepts a queue whose manifest hash and item flags match the samples root") {
    val (runDir, queue) = resolvedQueue(samplesRoot)
    val r = evaluate(runDir, queue, Some(samplesRoot))
    assertEquals(r.map(_._1.json("mode").str), Right("NOT_GOLD"))
  }

  test("evaluation refuses a queue item whose synthetic flag disagrees with the samples") {
    // Any size of queue: every item is rechecked, not only the committed file.
    val (runDir, queue) = resolvedQueue(samplesRoot)
    val items = ReviewQueue.load(queue)
    val flipped = items.head.copy(a =
      items.head.a.copy(syntheticSourceRecord =
        !items.head.a.syntheticSourceRecord
      )
    )
    val rehashed = flipped.copy(itemHash = scholarchain.er.review.ReviewItem.hashOf(flipped))
    Files.write(
      queue,
      (rehashed +: items.tail).map(upickle.default.write(_)).mkString("", "\n", "\n")
        .getBytes(StandardCharsets.UTF_8)
    )
    val r = evaluate(runDir, queue, Some(samplesRoot))
    assert(r.left.exists(_.contains("synthetic flag")), r.left.toString)
  }

  test("evaluation refuses a queue without its run manifest") {
    val (runDir, queue) = resolvedQueue(samplesRoot)
    Files.delete(java.nio.file.Paths.get(queue.toString + ".manifest.json"))
    val r = evaluate(runDir, queue, Some(samplesRoot))
    assert(r.left.exists(_.contains("manifest")), r.left.toString)
  }

  // Review-03 finding C: the stage, run-ID and syntheticIdCount refusals each have a test. Every
  // replacement manifest below is a valid run-manifest-v1 (built with RunManifest.create, so its
  // run ID is recomputed) and differs from the original in one field only, so exactly one check
  // can refuse it.

  private def manifestPath(queue: Path) = java.nio.file.Paths.get(queue.toString + ".manifest.json")

  private def readManifest(queue: Path): RunManifest =
    CoreJson.decode[RunManifest](lines(manifestPath(queue)).head).toOption.get

  /** Replaces the queue manifest with a valid one built from `m`; returns the written manifest. */
  private def writeManifest(queue: Path, m: RunManifest): RunManifest = {
    val rebuilt = RunManifest.create(
      m.pipelineStage,
      m.codeVersion,
      m.configHash,
      m.datasetSnapshots,
      m.inputRunIds,
      m.parameters,
      m.attempt
    ).toOption.get
    Files.write(
      manifestPath(queue),
      CoreJson.encode(rebuilt).toOption.get.getBytes(StandardCharsets.UTF_8)
    )
    assert(CoreJson.decode[RunManifest](lines(manifestPath(queue)).head).isRight)
    rebuilt
  }

  /** Rewrites the provenance run ID of the items selected by `which`, rehashing each item. */
  private def rebindItems(queue: Path, runId: String, which: Int => Boolean): Unit = {
    val items = ReviewQueue.load(queue).zipWithIndex.map { case (i, n) =>
      if (!which(n)) i
      else {
        val moved = i.copy(provenance = i.provenance.copy(runId = runId))
        moved.copy(itemHash = scholarchain.er.review.ReviewItem.hashOf(moved))
      }
    }
    Files.write(
      queue,
      items.map(upickle.default.write(_)).mkString("", "\n", "\n").getBytes(StandardCharsets.UTF_8)
    ): Unit
  }

  test("evaluation refuses a queue paired with the manifest of another queue run (run ID)") {
    val (runDir, queue) = resolvedQueue(samplesRoot)
    val original = readManifest(queue)
    // Same stage, samples hash and count; only the attempt (hence the run ID) differs.
    val other = writeManifest(queue, original.copy(attempt = original.attempt + 1))
    assertNotEquals(other.runId, original.runId)
    val r = evaluate(runDir, queue, Some(samplesRoot))
    assert(r.left.exists(_.contains(s"manifest ${other.runId}")), r.left.toString)
    assert(r.left.exists(_.contains(s"has run ${original.runId}")), r.left.toString)
    assert(!Files.exists(runDir.resolve("reports/er-evaluation-report.json")))
  }

  test("evaluation refuses a queue with one item whose provenance run ID is another run's") {
    val (runDir, queue) = resolvedQueue(samplesRoot)
    val original = readManifest(queue)
    val foreign = RunManifest.create(
      original.pipelineStage,
      original.codeVersion,
      original.configHash,
      original.datasetSnapshots,
      original.inputRunIds,
      original.parameters,
      original.attempt + 1
    ).toOption.get.runId
    val items = ReviewQueue.load(queue)
    assert(items.size >= 2, "the fixture queue must have several items")
    val last = items.size - 1
    rebindItems(queue, foreign, _ == last)
    val r = evaluate(runDir, queue, Some(samplesRoot))
    assert(
      r.left.exists(_.contains(s"queue item ${items(last).itemId} has run $foreign")),
      r.left.toString
    )
    assert(!Files.exists(runDir.resolve("reports/er-evaluation-report.json")))
  }

  test("evaluation refuses a queue whose manifest names another pipeline stage") {
    val (runDir, queue) = resolvedQueue(samplesRoot)
    val original = readManifest(queue)
    val wrongStage =
      writeManifest(queue, original.copy(pipelineStage = "entity-resolution.resolve"))
    // Items follow the new run ID, so only the stage check can refuse.
    rebindItems(queue, wrongStage.runId, _ => true)
    val r = evaluate(runDir, queue, Some(samplesRoot))
    assert(
      r.left.exists(_.contains("is not a review-queue manifest (entity-resolution.resolve)")),
      r.left.toString
    )
    assert(!Files.exists(runDir.resolve("reports/er-evaluation-report.json")))
  }

  test("evaluation refuses a queue manifest whose syntheticIdCount alone disagrees") {
    val (runDir, queue) = resolvedQueue(samplesRoot)
    val original = readManifest(queue)
    val count = original.parameters("syntheticIdCount").toInt
    val drifted = writeManifest(
      queue,
      original.copy(parameters =
        original.parameters.updated("syntheticIdCount", (count + 1).toString)
      )
    )
    // The hash still matches the samples root and the items follow the new run ID, so only the
    // count check can refuse.
    assertEquals(
      drifted.parameters("syntheticIdSetHash"),
      original.parameters("syntheticIdSetHash")
    )
    rebindItems(queue, drifted.runId, _ => true)
    val r = evaluate(runDir, queue, Some(samplesRoot))
    assert(
      r.left.exists(_.contains(s"queue manifest syntheticIdCount differs from $count")),
      r.left.toString
    )
    assert(!Files.exists(runDir.resolve("reports/er-evaluation-report.json")))
  }
}
