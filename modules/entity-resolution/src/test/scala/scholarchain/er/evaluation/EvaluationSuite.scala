package scholarchain.er.evaluation

import scholarchain.core.model.{MatchEntityKind, MatchOutcome}
import scholarchain.er.{Fx, SyntheticWorld}
import scholarchain.er.adjudication.{
  Adjudicator, DeterministicFakeAdjudicator, InMemoryAdjudicationCache
}
import scholarchain.er.model.PairDecision
import scholarchain.er.policy.PolicyFixtures
import scholarchain.er.resolve.{Resolver, ResolverSettings}
import scholarchain.er.review.{ReviewItem, ReviewQueue}

/**
 * SYNTHETIC FIXTURE evaluation: resolves the synthetic world, builds its review queue, and labels
 * it from the generator's truth with `labelSource = SYNTHETIC_FIXTURE`. Nothing here is a gold
 * label, and nothing is written to `modules/entity-resolution/gold/`.
 */
object SyntheticEvaluation {
  final case class Setup(
      queue: Vector[ReviewItem],
      decisions: Vector[PairDecision],
      labels: Vector[(String, Int, GoldLabel)],
      world: Vector[SyntheticWorld.Pair]
  )

  def setup(perCategory: Int): Setup = {
    val (inputs, world) = SyntheticWorld.build(perCategory)
    val adj = new Adjudicator(new DeterministicFakeAdjudicator, new InMemoryAdjudicationCache)
    val r = Resolver.run(
      inputs,
      ResolverSettings(PolicyFixtures.policy, Fx.RunId, "2026-10-22T00:00:00Z", Some(adj))
    )
    val synthetic = inputs.works.map(_.sourceRecordId).toSet
    val queue = ReviewQueue.build(inputs, synthetic, Fx.RunId, None, "er-review-v1")
    val byId = queue.map(i => i.itemId -> i).toMap
    val labels = world.zipWithIndex.map { case (p, i) =>
      val item = byId(p.candidate.candidateId)
      (
        "synthetic-fixture.jsonl",
        i + 1,
        syntheticLabel(item, if (p.isMatch) "MATCH" else "NON_MATCH")
      )
    }
    Setup(queue, r.pairDecisions, labels, world)
  }

  def syntheticLabel(item: ReviewItem, label: String): GoldLabel =
    GoldLabel(
      GoldLabel.SchemaVersion,
      item.itemId,
      item.itemHash,
      label,
      GoldLabel.Synthetic,
      "synthetic-generator",
      "2026-10-22",
      Some("generator truth")
    )

  def report(s: Setup) =
    Evaluation.evaluate(
      s.labels,
      Vector.empty,
      s.queue,
      s.decisions,
      PolicyFixtures.policy.thresholds,
      Fx.RunId,
      "er-policy-v2"
    )
}

class EvaluationSuite extends munit.FunSuite {
  import SyntheticEvaluation.*

  test("metric definitions: precision, recall, F1, coverage, and the confusion matrix") {
    val ps = Vector(
      (true, MatchOutcome.Accepted),
      (true, MatchOutcome.Accepted),
      (true, MatchOutcome.Unresolved),
      (true, MatchOutcome.Rejected),
      (false, MatchOutcome.Accepted),
      (false, MatchOutcome.Rejected),
      (false, MatchOutcome.Conflict),
      (false, MatchOutcome.Rejected)
    )
    val m = Metrics.slice(ps)
    assertEquals(m.confusion("MATCH")("ACCEPTED"), 2)
    assertEquals(m.confusion("NON_MATCH")("ACCEPTED"), 1)
    assertEquals(m.confusion("NON_MATCH")("CONFLICT"), 1)
    assertEqualsDouble(m.precision.get, 2.0 / 3, 1e-12)
    assertEqualsDouble(m.recall.get, 2.0 / 4, 1e-12)
    assertEqualsDouble(m.f1.get, 2 * (2.0 / 3) * 0.5 / (2.0 / 3 + 0.5), 1e-12)
    assertEqualsDouble(m.coverage.get, 6.0 / 8, 1e-12)
    assertEqualsDouble(m.unresolvedRate.get, 1.0 / 8, 1e-12)
    assertEqualsDouble(m.conflictRate.get, 1.0 / 8, 1e-12)
  }

  test("a zero denominator is null, never 0 or 1") {
    val m = Metrics.slice(Vector((false, MatchOutcome.Rejected)))
    assertEquals(m.precision, None)
    assertEquals(m.recall, None)
    assertEquals(m.f1, None)
    assertEquals(Metrics.slice(Vector.empty).coverage, None)
  }

  test("synthetic fixtures never yield GOLD, however many labels there are") {
    val s = setup(perCategory = 20)
    val r = report(s)
    assertEquals(r.mode, Evaluation.Mode.NotGold)
    assert(r.json("modeReason").str.startsWith("REFUSED: 0 eligible"))
    assertEquals(r.json("labels")("syntheticFixture").num.toInt, s.world.size)
    assert(s.world.size >= 200)
    assertEquals(r.json("labels")("eligibleHumanGold").num.toInt, 0)
  }

  test(
    "the gold gate: 199 eligible human labels refuse, 200 pass (in-memory gate mechanics only)"
  ) {
    // Gate mechanics only: in-memory labels shaped as HUMAN on items marked non-synthetic, built
    // from the synthetic world, never written to a file and never reported as results.
    val s = setup(perCategory = 16)
    val items = s.queue.map(i =>
      i.copy(
        a = i.a.copy(syntheticSourceRecord = false),
        b = i.b.copy(syntheticSourceRecord = false)
      )
    )
    val rehashed = items.map(i => i.copy(itemHash = ReviewItem.hashOf(i)))
    val byId = rehashed.map(i => i.itemId -> i).toMap
    def humanShaped(k: Int) = s.world.take(k).zipWithIndex.map { case (p, i) =>
      val it = byId(p.candidate.candidateId)
      (
        "gate.jsonl",
        i + 1,
        syntheticLabel(it, if (p.isMatch) "MATCH" else "NON_MATCH").copy(labelSource =
          GoldLabel.Human
        )
      )
    }
    def mode(k: Int) =
      Evaluation.evaluate(
        humanShaped(k),
        Vector.empty,
        rehashed,
        s.decisions,
        PolicyFixtures.policy.thresholds,
        Fx.RunId,
        "er-policy-v2"
      ).mode
    assertEquals(mode(199), Evaluation.Mode.NotGold)
    assertEquals(mode(200), Evaluation.Mode.Gold)
    // Human-shaped labels on items that touch a synthetic sample record are not eligible.
    val onSynthetic = s.world.take(200).zipWithIndex.map { case (p, i) =>
      val it = s.queue.find(_.itemId == p.candidate.candidateId).get
      ("gate.jsonl", i + 1, syntheticLabel(it, "MATCH").copy(labelSource = GoldLabel.Human))
    }
    assertEquals(
      Evaluation.evaluate(
        onSynthetic,
        Vector.empty,
        s.queue,
        s.decisions,
        PolicyFixtures.policy.thresholds,
        Fx.RunId,
        "er-policy-v2"
      ).mode,
      Evaluation.Mode.NotGold
    )
  }

  test(
    "label hygiene: hash mismatch, unknown item, disagreeing duplicates, and AMBIGUOUS are excluded and reported"
  ) {
    val s = setup(perCategory = 2)
    val i0 = s.queue(0)
    val i1 = s.queue(1)
    val i2 = s.queue(2)
    val labels = Vector(
      ("l.jsonl", 1, syntheticLabel(i0, "MATCH").copy(itemHash = "sha256:" + "0" * 64)),
      ("l.jsonl", 2, syntheticLabel(i1, "MATCH")),
      ("l.jsonl", 3, syntheticLabel(i1, "NON_MATCH")),
      ("l.jsonl", 4, syntheticLabel(i2, "AMBIGUOUS")),
      ("l.jsonl", 5, syntheticLabel(i2, "AMBIGUOUS").copy(itemId = "cand-" + "9" * 64))
    )
    val (joined, issues) = GoldLabels.join(labels, s.queue, s.decisions)
    assertEquals(
      issues.map(_.code).sorted,
      Vector("DISAGREEING_DUPLICATE_LABELS", "ITEM_HASH_MISMATCH", "UNKNOWN_ITEM")
    )
    assertEquals(joined.map(_.label.label), Vector("AMBIGUOUS"))
    val r = Evaluation.evaluate(
      labels,
      Vector.empty,
      s.queue,
      s.decisions,
      PolicyFixtures.policy.thresholds,
      Fx.RunId,
      "er-policy-v2"
    )
    assertEquals(r.json("labels")("ambiguousItems").arr.map(_.str).toVector, Vector(i2.itemId))
  }

  test("label files: malformed lines and invalid fields are rejected with stable codes") {
    val dir = java.nio.file.Files.createTempDirectory("er-labels")
    val good = upickle.default.write(GoldLabel(
      GoldLabel.SchemaVersion,
      "cand-x",
      "sha256:x",
      "MATCH",
      "HUMAN",
      "dc",
      "2026-10-23",
      None
    ))
    val lines = Vector(
      good,
      good.replace("\"MATCH\"", "\"SAME\""),
      good.replace("\"dc\"", "\"someone@example.org\""),
      good.replace("2026-10-23", "yesterday"),
      "{not json"
    )
    java.nio.file.Files.write(dir.resolve("a.jsonl"), lines.mkString("\n").getBytes("UTF-8"))
    val (ok, bad) = GoldLabels.load(dir)
    assertEquals(ok.size, 1)
    assertEquals(
      bad.map(_.code),
      Vector(
        "LABEL_NOT_IN_ENUM",
        "LABELER_MUST_NOT_BE_AN_EMAIL",
        "LABELED_AT_NOT_ISO_8601",
        "MALFORMED_LABEL"
      )
    )
  }

  test("synthetic report: metrics per path, at least ten FP and FN examples, separate P and R") {
    val r = report(setup(perCategory = 10))
    val res = r.json("metrics")("RESEARCHER")
    val overall = res("overall")
    assert(overall("precision").numOpt.isDefined && overall("recall").numOpt.isDefined)
    assert(res("errors")("falsePositives").num >= 10, res("errors").render())
    assert(res("errors")("falseNegatives").num >= 10, res("errors").render())
    assertEquals(
      res("byMatchPath").obj.keySet.toSet,
      Set("EXACT_ID", "DETERMINISTIC_BIBLIOGRAPHIC", "PROBABILISTIC", "LLM_ADJUDICATED")
    )
    assert(res("byMatchPath")("LLM_ADJUDICATED")("n").num > 0)
    assertEquals(r.json("metrics")("WORK")("n").num.toInt, 0)
  }

  test(
    "threshold sensitivity: a higher accept threshold never accepts more pairs; config is untouched"
  ) {
    val r = report(setup(perCategory = 10))
    val sweep = r.json("metrics")("RESEARCHER")("thresholdSensitivity")("acceptSweep").arr.toVector
    val accepted = sweep.map(_("accepted").num)
    assert(accepted.size >= 4)
    accepted.sliding(2).foreach(w => assert(w(0) >= w(1), accepted.toString))
    assertEquals(PolicyFixtures.policy.thresholds.accept, 0.9)
  }

  // Review finding 5: gold sufficiency is decided per entity kind and marked per slice.
  private def kindGate(researcher: Int, work: Int, unlabeledWork: Int = 0) = {
    val s = setup(perCategory = 16)
    assert(s.world.size >= researcher + work)
    val chosen = s.world.take(researcher + work)
    val chosenIds = chosen.map(_.candidate.candidateId).toSet
    val unlabeledIds = s.world
      .filterNot(p => chosenIds.contains(p.candidate.candidateId))
      .take(unlabeledWork)
      .map(_.candidate.candidateId)
      .toSet
    assertEquals(unlabeledIds.size, unlabeledWork)
    val workIds = chosen.drop(researcher).map(_.candidate.candidateId).toSet ++ unlabeledIds
    val items = s.queue.map { i =>
      val k = if (workIds.contains(i.itemId)) MatchEntityKind.Work else i.entityKind
      val x = i.copy(
        entityKind = k,
        a = i.a.copy(syntheticSourceRecord = false),
        b = i.b.copy(syntheticSourceRecord = false)
      )
      x.copy(itemHash = ReviewItem.hashOf(x))
    }
    val decisions = s.decisions.map(d =>
      if (workIds.contains(d.candidateId)) d.copy(entityKind = MatchEntityKind.Work) else d
    )
    val byId = items.map(i => i.itemId -> i).toMap
    val labels = chosen.zipWithIndex.map { case (p, i) =>
      (
        "gate.jsonl",
        i + 1,
        syntheticLabel(byId(p.candidate.candidateId), if (p.isMatch) "MATCH" else "NON_MATCH")
          .copy(labelSource = GoldLabel.Human)
      )
    }
    Evaluation.evaluate(
      labels,
      Vector.empty,
      items,
      decisions,
      PolicyFixtures.policy.thresholds,
      Fx.RunId,
      "er-policy-v2"
    )
  }

  test("gold is per entity kind: 199 researcher labels plus 1 work label are not gold") {
    val r = kindGate(researcher = 199, work = 1)
    assertEquals(r.mode, Evaluation.Mode.NotGold)
    assertEquals(r.json("metrics")("RESEARCHER")("mode").str, "NOT_GOLD")
    assertEquals(r.json("metrics")("WORK")("mode").str, "NOT_GOLD")
    assertEquals(r.json("metrics")("RESEARCHER")("eligibleHumanGold").num.toInt, 199)
    assertEquals(r.json("metrics")("WORK")("eligibleHumanGold").num.toInt, 1)
  }

  test(
    "200 researcher labels with work items in the queue below 200 is NOT_GOLD at the top level"
  ) {
    val r = kindGate(researcher = 200, work = 1)
    assertEquals(r.mode, Evaluation.Mode.NotGold)
    assertEquals(r.json("mode").str, "NOT_GOLD")
    // Each kind's own mode stays visible.
    val res = r.json("metrics")("RESEARCHER")
    assertEquals(res("mode").str, "GOLD")
    assertEquals(r.json("metrics")("WORK")("mode").str, "NOT_GOLD")
    assert(r.json("modeReason").str.contains("WORK"), r.json("modeReason").str)
    // Each per-path slice carries its own sufficiency marker.
    res("byMatchPath").obj.values.foreach { slice =>
      val n = slice("n").num.toInt
      val expected =
        if (n >= Evaluation.MinimumGoldSlicePairs) "GOLD" else "INSUFFICIENT_FOR_GOLD"
      assertEquals(slice("sufficiency").str, expected, slice.render())
    }
    assert(
      res("byMatchPath").obj.values.exists(_("sufficiency").str == "INSUFFICIENT_FOR_GOLD"),
      "the fixture has small path slices"
    )
    assertEquals(res("overall")("sufficiency").str, "GOLD")
    assertEquals(r.json("metrics")("WORK")("overall")("sufficiency").str, "NOT_GOLD")
  }

  test("200 researcher labels and no work items in the queue is GOLD; WORK is not evaluated") {
    val r = kindGate(researcher = 200, work = 0)
    assertEquals(r.json("queue")("workItems").num.toInt, 0)
    assertEquals(r.mode, Evaluation.Mode.Gold)
    assertEquals(r.json("metrics")("RESEARCHER")("mode").str, "GOLD")
    assertEquals(r.json("metrics")("WORK")("mode").str, "NOT_EVALUATED")
  }

  test("a queue work item with no label at all still blocks GOLD for 200 researcher labels") {
    val r = kindGate(researcher = 200, work = 0, unlabeledWork = 1)
    assertEquals(r.json("queue")("workItems").num.toInt, 1)
    assertEquals(r.mode, Evaluation.Mode.NotGold)
    assertEquals(r.json("metrics")("RESEARCHER")("mode").str, "GOLD")
    assertEquals(r.json("metrics")("WORK")("mode").str, "NOT_EVALUATED")
  }

  test("the report mode has no PARTIAL_GOLD value") {
    val modes = Vector(kindGate(200, 1), kindGate(200, 0), kindGate(199, 1)).map(_.json("mode").str)
    assertEquals(modes.toSet.subsetOf(Set("GOLD", "NOT_GOLD")), true)
  }
}
