package scholarchain.er.review

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import scala.jdk.CollectionConverters.*

import scholarchain.er.{Fx, SyntheticWorld}

object Repo {
  lazy val root: Path = {
    var p = Paths.get("").toAbsolutePath
    while (p != null && !Files.exists(p.resolve("datasets/dataset-manifest.yaml"))) p = p.getParent
    require(p != null, "repository root not found")
    p
  }
  lazy val module: Path = root.resolve("modules/entity-resolution")
  lazy val committedQueue: Path = module.resolve("review-queue/review-queue-samples-v1.jsonl")
}

class ReviewQueueSuite extends munit.FunSuite {

  test("items are blind: no score, outcome, rule, or path is shown to the labeler") {
    val (inputs, _) = SyntheticWorld.build(1)
    val items = ReviewQueue.build(inputs, Set.empty, Fx.RunId, None, "s")
    assertEquals(items.size, SyntheticWorld.Categories.size)
    items.foreach { i =>
      val keys = ujson.read(upickle.default.write(i)).obj.keySet
      Vector("score", "outcome", "decision", "matchPath", "rulesFired", "confidence").foreach(k =>
        assert(!keys.contains(k), k)
      )
    }
  }

  test("items copy source fields verbatim and carry both source record IDs in provenance") {
    val (inputs, world) = SyntheticWorld.build(1)
    val items = ReviewQueue.build(inputs, Set.empty, Fx.RunId, None, "s")
    val c = world.head.candidate
    val i = items.find(_.itemId == c.candidateId).get
    val ma = inputs.mentions.find(_.mentionId == c.a.id).get
    assertEquals(i.a.rawName, Some(ma.rawName))
    assertEquals(i.a.position, Some(ma.position))
    assert(i.provenance.sourceRecordIds.contains(c.a.sourceRecordId))
    assert(i.provenance.sourceRecordIds.contains(c.b.sourceRecordId))
    assertEquals(i.itemHash, ReviewItem.hashOf(i))
    assertNotEquals(ReviewItem.hashOf(i.copy(a = i.a.copy(rawName = Some("x")))), i.itemHash)
  }

  test("a capped queue is a deterministic hash sample") {
    val (inputs, _) = SyntheticWorld.build(3)
    val x = ReviewQueue.build(inputs, Set.empty, Fx.RunId, Some(10), "seed-1")
    val y = ReviewQueue.build(inputs, Set.empty, Fx.RunId, Some(10), "seed-1")
    val z = ReviewQueue.build(inputs, Set.empty, Fx.RunId, Some(10), "seed-2")
    assertEquals(x, y)
    assertEquals(x.size, 10)
    assertNotEquals(x.map(_.itemId), z.map(_.itemId))
    assert(x.forall(_.selection == "HASH_SAMPLE:seed-1:10"))
  }

  test("synthetic flags come from dataset provenance sidecars marked synthetic: true") {
    val ids = SyntheticSamples.sourceRecordIds(Repo.root.resolve("datasets/samples"))
    assert(ids.contains("journals/scholarchain-synthetic/VarnquistQO21"))
    assert(ids.contains("10.5555/scholarchain-synthetic.0001"))
    assert(!ids.contains("reference/vision/ShenGCB14"), "a real dblp record is not synthetic")
  }

  /** Identifiers listed by the committed dataset samples (first column and DOI columns). */
  private lazy val sampleIds: Set[String] = {
    val files = Files.walk(Repo.root.resolve("datasets/samples")).iterator().asScala.toVector
      .filter(_.getFileName.toString.endsWith(".ids.tsv"))
    files.flatMap { f =>
      val lines = new String(
        Files.readAllBytes(f),
        StandardCharsets.UTF_8
      ).split('\n').toVector.filter(_.nonEmpty)
      val header = lines.head.split('\t').toVector
      lines.tail.flatMap { l =>
        val cols = l.split('\t').toVector
        header.zip(cols).collect {
          case (h, v) if h == "doi" => v.toLowerCase
          case (h, v) if h == "openalex_id" => v.substring(v.lastIndexOf('/') + 1)
          case (h, v) if h == "dblp_key" || h == "orcid" || h == "oci" => v
        }
      }
    }.toSet
  }

  test("committed review queue: every item traces to source records in the committed samples") {
    val items = ReviewQueue.load(Repo.committedQueue)
    assert(items.nonEmpty)
    items.foreach { i =>
      assertEquals(
        i.itemHash,
        ReviewItem.hashOf(i),
        s"item ${i.itemId} was edited after generation"
      )
      Vector(i.a, i.b).foreach { s =>
        assert(
          sampleIds.contains(s.ref.sourceRecordId),
          s"${s.ref.sourceRecordId} is not a sample record"
        )
        assert(s.rawName.isDefined, s"${s.ref.id} has no source name")
        assert(i.provenance.sourceRecordIds.contains(s.ref.sourceRecordId))
      }
    }
    assertEquals(items.map(_.itemId).distinct.size, items.size)
  }

  test("committed review queue has a run manifest naming its input Hadoop run") {
    val m = ujson.read(new String(
      Files.readAllBytes(Paths.get(Repo.committedQueue.toString + ".manifest.json")),
      StandardCharsets.UTF_8
    ))
    assertEquals(m("pipelineStage").str, "entity-resolution.review-queue")
    val items = ReviewQueue.load(Repo.committedQueue)
    assert(items.forall(_.provenance.runId == m("runId").str))
    assertEquals(m("inputRunIds").arr.size, 1)
  }

  // Review finding 3: the synthetic-record exclusion fails closed.

  test("the queue command refuses to run without --samples (no silent empty synthetic set)") {
    val r = ReviewQueueCli.run(
      Array(
        "--export",
        "/nonexistent/export",
        "--out",
        "/nonexistent/q.jsonl",
        "--code-version",
        Fx.CodeSha
      )
    )
    assert(r.left.exists(_.contains("--samples is required")), r.toString)
  }

  test("the queue command refuses a --samples directory without provenance sidecars") {
    val empty = Files.createTempDirectory("er-no-sidecars")
    val r = ReviewQueueCli.run(Array(
      "--export",
      "/nonexistent/export",
      "--samples",
      empty.toString,
      "--out",
      "/nonexistent/q.jsonl",
      "--code-version",
      Fx.CodeSha
    ))
    assert(r.left.exists(_.contains("--samples")), r.toString)
    val missing = ReviewQueueCli.run(Array(
      "--export",
      "/nonexistent/export",
      "--samples",
      empty.resolve("absent").toString,
      "--out",
      "/nonexistent/q.jsonl",
      "--code-version",
      Fx.CodeSha
    ))
    assert(missing.left.exists(_.contains("--samples")), missing.toString)
  }

  test("committed review queue: synthetic flags equal the dataset sidecars' synthetic records") {
    val synthetic = SyntheticSamples.sourceRecordIds(Repo.root.resolve("datasets/samples"))
    assert(synthetic.nonEmpty)
    val items = ReviewQueue.load(Repo.committedQueue)
    items.foreach { i =>
      Vector(i.a, i.b).foreach { s =>
        val expected = synthetic.contains(s.ref.sourceRecordId) || s.doi.exists(synthetic.contains)
        assertEquals(
          s.syntheticSourceRecord,
          expected,
          s"${i.itemId} side ${s.ref.id}: synthetic flag disagrees with the sidecars"
        )
      }
    }
    assert(items.exists(i => i.a.syntheticSourceRecord || i.b.syntheticSourceRecord))
  }

  test("committed queue manifest records the samples root and the synthetic-ID set hash") {
    val m = ujson.read(new String(
      Files.readAllBytes(Paths.get(Repo.committedQueue.toString + ".manifest.json")),
      StandardCharsets.UTF_8
    ))
    val params = m("parameters").obj
    assertEquals(params.get("samplesRoot").map(_.str), Some("datasets/samples"))
    val ids = SyntheticSamples.sourceRecordIds(Repo.root.resolve("datasets/samples"))
    assertEquals(
      params.get("syntheticIdSetHash").map(_.str),
      Some(scholarchain.core.ids.ContentHash.ofText(ids.toVector.sorted.mkString("", "\n", "\n")))
    )
    assertEquals(params.get("syntheticIdCount").map(_.str), Some(ids.size.toString))
  }

  // Review-02 finding A: the synthetic-set loader fails closed.

  /** A sidecar with the generator's layout; `flag` is the raw `synthetic:` line (None: absent). */
  private def sidecar(dir: Path, name: String, dataset: String, flag: Option[String]): Path = {
    val body = Vector(
      "# test sidecar",
      s"""sample_file: "$name"""",
      s"""dataset: "$dataset""""
    ) ++ flag.toVector ++ Vector("source_record_ids:", """  - "er-test/record-1"""")
    val p = dir.resolve(name + ".provenance.yaml")
    Files.write(p, body.mkString("", "\n", "\n").getBytes(StandardCharsets.UTF_8))
    p
  }

  test("the sidecar loader refuses a synthetic: value that is not exactly true or false") {
    Vector(
      Some("synthetic: \"true\""),
      Some("synthetic: yes"),
      Some("synthetic: True"),
      Some("synthetic: true # hand-checked"),
      Some("synthetic:"),
      None
    ).foreach { flag =>
      val root = Files.createTempDirectory("er-sidecar-flag")
      sidecar(root, "good.jsonl", "dblp", Some("synthetic: false"))
      sidecar(root, "bad.jsonl", "crossref", flag)
      val r = SyntheticSamples.load(root)
      assert(r.isLeft, s"flag line $flag was accepted: $r")
      assert(r.left.exists(_.contains("bad.jsonl.provenance.yaml")), r.toString)
    }
    // Two flag lines in one sidecar are refused too (no "last one wins").
    val twice = Files.createTempDirectory("er-sidecar-flag")
    val p = sidecar(twice, "twice.jsonl", "dblp", Some("synthetic: false"))
    Files.write(
      p,
      (new String(Files.readAllBytes(p), StandardCharsets.UTF_8) + "synthetic: true\n")
        .getBytes(StandardCharsets.UTF_8)
    )
    assert(SyntheticSamples.load(twice).isLeft)
  }

  test("the sidecar loader accepts exactly synthetic: true and synthetic: false") {
    val root = Files.createTempDirectory("er-sidecar-flag")
    sidecar(root, "real.jsonl", "dblp", Some("synthetic: false"))
    sidecar(root, "fake.jsonl", "crossref", Some("synthetic: true"))
    assertEquals(SyntheticSamples.load(root), Right(Set("er-test/record-1")))
  }

  test("the queue command refuses a --samples subdirectory that lacks a candidate source") {
    // datasets/samples/openalex has sidecars, but none for dblp or crossref, the sources of these
    // candidates: with it, every synthetic dblp or Crossref record would become gold-eligible.
    val (in, _) = SyntheticWorld.build(1)
    val dir =
      scholarchain.er.pipeline.ExportFixture.write(Files.createTempDirectory("er-export"), in)
    val out = Files.createTempDirectory("er-queue").resolve("q.jsonl")
    val r = ReviewQueueCli.run(Array(
      "--export",
      dir.toString,
      "--samples",
      Repo.root.resolve("datasets/samples/openalex").toString,
      "--out",
      out.toString,
      "--code-version",
      Fx.CodeSha
    ))
    assert(r.left.exists(_.contains("no provenance sidecar for source")), r.toString)
    assert(r.left.exists(_.contains("crossref")) && r.left.exists(_.contains("dblp")), r.toString)
    assert(!Files.exists(out), "a refused queue must not be written")
  }

  test("committed queue: the manifest's synthetic-ID set hash matches the samples it names") {
    val m = ujson.read(new String(
      Files.readAllBytes(Paths.get(Repo.committedQueue.toString + ".manifest.json")),
      StandardCharsets.UTF_8
    ))
    val params = m("parameters").obj
    val root = Repo.root.resolve(params("samplesRoot").str)
    val ids = SyntheticSamples.load(root).toOption.get
    assertEquals(params("syntheticIdSetHash").str, SyntheticSamples.setHash(ids))
  }
}
