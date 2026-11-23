package scholarchain.er.scale

import java.nio.charset.StandardCharsets
import java.nio.file.Files

import scholarchain.core.config.EntityResolutionConfig
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{MatchEntityKind, SourceType}
import scholarchain.er.Fx
import scholarchain.er.Fx.Au
import scholarchain.er.features.Features
import scholarchain.er.input.{CandidatePool, ExportReader, MatchContext}
import scholarchain.er.pipeline.{ExportFixture, Out}
import scholarchain.er.policy.{MatchPolicy, Verdict}
import scholarchain.er.resolve.{Resolver, ResolverSettings}

/**
 * Phase 15 scale behaviour (`er-input-io-v1`, `er-output-io-v1`, shared values): streamed input and
 * output with unchanged records and bytes, and value-preserving sharing of repeated strings, boxes
 * and provenance. Each test fails if the behaviour is removed.
 */
class ScaleIoSuite extends munit.FunSuite {

  private val world = ScaleWorld.build(ScaleWorld.Params(works = 40, seed = 7L))

  private def lines(p: java.nio.file.Path): Vector[String] =
    new String(Files.readAllBytes(p), StandardCharsets.UTF_8).split('\n').toVector

  test("the synthetic scale world emits Hadoop-shaped candidates with blocking counts") {
    val stats = world.stats.toMap
    assert(stats("candidates") > 0L, stats.toString)
    assertEquals(stats("candidates"), world.inputs.candidates.size.toLong)
    assertEquals(stats("mentions"), world.inputs.mentions.size.toLong)
    assert(world.inputs.candidates.forall(_.features.size >= 9))
    assert(world.inputs.candidates.forall(c => CoreJson.encode(c).isRight))
  }

  test("streamed reading decodes every record across buffer boundaries, unchanged and in order") {
    val dir = ExportFixture.write(Files.createTempDirectory("er-scale-io"), world.inputs)
    val part = dir.resolve("candidates/match-candidates/part-r-00000")
    // The part file is far larger than the reader's 64 KiB buffer, so lines cross boundaries.
    assert(Files.size(part) > 3L * 65536, Files.size(part).toString)
    val read = ExportReader.read(dir).fold(e => fail(e), identity)
    assertEquals(read.candidates, world.inputs.candidates)
    assertEquals(read.mentions, world.inputs.mentions)
    assertEquals(read.works, world.inputs.works)
    assertEquals(read.rejects, Vector.empty)
  }

  test(
    "streamed reading keeps 1-based line numbers, blank lines, and a last line without newline"
  ) {
    val dir = ExportFixture.write(Files.createTempDirectory("er-scale-io"), world.inputs)
    val part = dir.resolve("normalize/mentions/part-r-00000")
    val original = lines(part).filter(_.nonEmpty)
    // line 1 valid, line 2 blank, line 3 malformed, line 4 valid, then valid lines, and the
    // last line has no trailing newline.
    val text = Vector(original.head, "", """{"schemaVersion":"author-mention-v1"}""") ++
      original.tail
    Files.write(part, text.mkString("\n").getBytes(StandardCharsets.UTF_8))
    val read = ExportReader.read(dir).fold(e => fail(e), identity)
    assertEquals(read.mentions.size, original.size)
    assertEquals(read.mentions.last, world.inputs.mentions.last)
    assertEquals(read.rejects.map(r => (r.dataset, r.line)), Vector(("author-mentions", 3)))
    val entry = ExportReader.readManifest(dir).toOption.get._2.find(_.name == "author-mentions").get
    assertEquals(ExportReader.countRecords(dir, entry), original.size.toLong + 1L)
  }

  test("decoded candidates share repeated strings and 0/1 boxes, and stay equal to the source") {
    val dir = ExportFixture.write(Files.createTempDirectory("er-scale-io"), world.inputs)
    val read = ExportReader.read(dir).fold(e => fail(e), identity).candidates
    val (c1, c2) = (read(0), read(1))
    assert(c1.provenance.runId eq c2.provenance.runId)
    assert(c1.schemaVersion eq c2.schemaVersion)
    assert(c1.blockingPolicyVersion eq c2.blockingPolicyVersion)
    val shared = c1.features.keySet.intersect(c2.features.keySet).head
    assert(c1.features.keys.find(_ == shared).get eq c2.features.keys.find(_ == shared).get)
    // Two candidates of one mention hold one instance of its ID.
    val byMention = read.groupBy(_.a.id).values.find(_.size > 1).get
    assert(byMention(0).a.id eq byMention(1).a.id)
    val ones = read.flatMap(_.features.asInstanceOf[Map[String, AnyRef]].values)
      .filter(_ == java.lang.Double.valueOf(1.0))
    assert(ones.size > 1 && ones.forall(_ eq ones.head))
    // Values are untouched, including -0.0, which keeps its own value.
    val pool = new CandidatePool
    val neg = c1.copy(features = c1.features + ("hadoop.negativeZero" -> -0.0))
    val pooled = pool.candidate(neg)
    assertEquals(pooled, neg)
    assertEquals(
      java.lang.Double.doubleToRawLongBits(pooled.features("hadoop.negativeZero")),
      java.lang.Double.doubleToRawLongBits(-0.0)
    )
  }

  test("streamed writing replaces unpaired surrogates exactly as String.getBytes(UTF_8) does") {
    val dir = Files.createTempDirectory("er-scale-out")
    val hi = "\uD83D" // high surrogate without its pair
    val lo = "\uDE00" // low surrogate without its pair
    val ls = Vector(
      s"""{"name":"Ada $hi"}""", // lone high surrogate just before the line end
      s"""{"name":"$lo Lind"}""", // lone low surrogate
      s"""{"name":"x${hi}y"}""", // high surrogate followed by a non-surrogate
      s"""{"name":"$lo$hi"}""", // reversed pair
      s"""{"name":"ok 😀 é"}""", // a valid pair and a BMP character stay intact
      // A lone high surrogate at and around the writer's internal buffer boundaries.
      "a" * 8191 + hi + "b",
      "c" * 65535 + hi,
      "d" * 65534 + hi + lo + "e"
    )
    val expected = ls.map(_ + "\n").mkString.getBytes(StandardCharsets.UTF_8)
    Out.writeLines(dir.resolve("s.jsonl"), ls.iterator)
    val written = Files.readAllBytes(dir.resolve("s.jsonl"))
    assert(java.util.Arrays.equals(written, expected), "bytes differ from getBytes(UTF_8)")
    // The old implementation's replacement byte is '?', one per malformed character.
    assert(new String(written, StandardCharsets.UTF_8).startsWith("""{"name":"Ada ?"}"""))
    Out.writeText(dir.resolve("t.json"), s"x$hi")
    assertEquals(
      Files.readAllBytes(dir.resolve("t.json")).toVector,
      s"x$hi\n".getBytes(StandardCharsets.UTF_8).toVector
    )
  }

  test("streamed writing produces the same bytes as joining the lines, for any iterator") {
    val dir = Files.createTempDirectory("er-scale-out")
    val ls = Vector("""{"a":1}""", "", """{"b":"é"}""")
    Out.writeLines(dir.resolve("v.jsonl"), ls)
    Out.writeLines(dir.resolve("i.jsonl"), ls.iterator)
    Out.writeLines(dir.resolve("e.jsonl"), Iterator.empty)
    val expected = ls.map(_ + "\n").mkString.getBytes(StandardCharsets.UTF_8)
    assertEquals(Files.readAllBytes(dir.resolve("v.jsonl")).toVector, expected.toVector)
    assertEquals(Files.readAllBytes(dir.resolve("i.jsonl")).toVector, expected.toVector)
    assertEquals(Files.size(dir.resolve("e.jsonl")), 0L)
    // An iterator is consumed once and never materialized: a large lazy stream is fine.
    var produced = 0
    Out.writeLines(
      dir.resolve("big.jsonl"),
      Iterator.tabulate(200000) { i => produced += 1; s"""{"i":$i}""" }
    )
    assertEquals(produced, 200000)
    assertEquals(lines(dir.resolve("big.jsonl")).size, 200000)
  }

  test("feature maps share 0/1 boxes and score-term rule codes are shared strings") {
    val w = Fx.work(
      SourceType.Dblp,
      "journals/er-synthetic/SC1",
      "Scale test one",
      Some(2020),
      Some("Venue"),
      Vector(Au("Ilka Norberg"), Au("Ivo Pals"))
    )
    val v = Fx.work(
      SourceType.Dblp,
      "journals/er-synthetic/SC2",
      "Scale test two",
      Some(2021),
      Some("Venue"),
      Vector(Au("Ilka Norberg"), Au("Ivo Pals"))
    )
    val ctx = new MatchContext(Fx.inputs(Vector(w, v), Vector.empty))
    val f1 = Features.researcher(
      ctx.mentions(w.authors(0).mentionId),
      ctx.mentions(v.authors(0).mentionId),
      ctx
    )
    val f2 = Features.researcher(
      ctx.mentions(w.authors(1).mentionId),
      ctx.mentions(v.authors(1).mentionId),
      ctx
    )
    val boxes =
      (f1.asInstanceOf[Map[String, AnyRef]].values ++
        f2.asInstanceOf[Map[String, AnyRef]].values).filter(_ == java.lang.Double.valueOf(1.0))
    assert(boxes.size > 2 && boxes.forall(_ eq boxes.head))
    val policy = MatchPolicy.fromConfig(EntityResolutionConfig(
      "er-policy-v2",
      0.9,
      0.15,
      0.35,
      0.85
    )).toOption.get
    (policy.researcher(f1), policy.researcher(f2)) match {
      case (a: Verdict.Scored, b: Verdict.Scored) =>
        val ta = a.rulesFired.filter(_.startsWith("TERM:"))
        val tb = b.rulesFired.filter(_.startsWith("TERM:"))
        assertEquals(ta.size, a.rulesFired.size - 1)
        val common = ta.intersect(tb)
        assert(common.nonEmpty)
        common.foreach(t => assert(ta.find(_ == t).get eq tb.find(_ == t).get, t))
        assertEquals(ta.head, "TERM:" + ta.head.stripPrefix("TERM:"))
      case other => fail(s"expected two scored verdicts, got $other")
    }
  }

  test("a pair decision and its MatchDecision share one provenance value") {
    val policy = MatchPolicy.fromConfig(EntityResolutionConfig(
      "er-policy-v2",
      0.9,
      0.15,
      0.35,
      0.85
    )).toOption.get
    val r =
      Resolver.run(world.inputs, ResolverSettings(policy, Fx.RunId, "2026-11-22T00:00:00Z", None))
    assertEquals(r.pairDecisions.size, r.pairMatchDecisions.size)
    r.pairDecisions.lazyZip(r.pairMatchDecisions).foreach { (p, m) =>
      assert(p.provenance eq m.provenance)
      assertEquals(
        p.provenance.sourceRecordIds.toSet,
        Set(p.candidateId, p.a.id, p.b.id, p.a.sourceRecordId, p.b.sourceRecordId)
      )
    }
    assert(r.pairDecisions.exists(_.entityKind == MatchEntityKind.Researcher))
  }
}
