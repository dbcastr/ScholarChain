package scholarchain.er.resolve

import java.nio.charset.StandardCharsets
import java.nio.file.Files

import scala.jdk.CollectionConverters.*

import scholarchain.core.json.CoreJson
import scholarchain.core.model.{MatchDecision, MatchOutcome, SourceType}
import scholarchain.er.Fx
import scholarchain.er.Fx.Au
import scholarchain.er.adjudication.{
  AdjudicationRequest,
  Adjudicator,
  AdjudicatorPort,
  DeterministicFakeAdjudicator,
  InMemoryAdjudicationCache
}
import scholarchain.er.model.{MatchPath, PairDecision}
import scholarchain.er.pipeline.{ExportFixture, ResolveCli}
import scholarchain.er.policy.{MatchPolicy, PolicyFixtures}

/**
 * Phase 11 F2: an assignment with an open (UNRESOLVED) candidate link must not be served as a fully
 * confident identity. Storage's name index takes the minimum assignment confidence of a researcher,
 * and rag resolves a single candidate only at or above `entityResolution.acceptThreshold`, the same
 * configuration value as the policy's accept threshold. So every assignment touched by an open link
 * must stay strictly below that threshold.
 */
class AssignmentConfidenceSuite extends munit.FunSuite {
  import SourceType.*

  private val accept = PolicyFixtures.policy.thresholds.accept

  // "J. Smith" and "John Smith" on two unrelated works: a name-only pair in the review band.
  private val wx = Fx.work(
    Dblp,
    "journals/er-synthetic/S1",
    "Sparse spectra",
    Some(2015),
    Some("Spectral Letters"),
    Vector(Au("J. Smith"), Au("Pia Rolf"))
  )
  private val wy = Fx.work(
    Dblp,
    "journals/er-synthetic/S2",
    "Dense flows",
    Some(2018),
    Some("Flow Letters"),
    Vector(Au("John Smith"), Au("Uno Berg"))
  )
  private val x = wx.authors.head
  private val y = wy.authors.head
  private val xy = Fx.rc(x, y)

  private def settings(adj: Option[Adjudicator], policy: MatchPolicy = PolicyFixtures.policy) =
    ResolverSettings(policy, Fx.RunId, "2026-10-22T00:00:00Z", adj)

  private def withPort(port: AdjudicatorPort) =
    Some(new Adjudicator(port, new InMemoryAdjudicationCache))

  private def assignmentOf(r: ResolutionResult, mentionId: String): MatchDecision =
    r.assignments.find(_.sourceId == mentionId).get

  private def pair(r: ResolutionResult, candidateId: String): PairDecision =
    r.pairDecisions.find(_.candidateId == candidateId).get

  /** A port that answers a fixed response per candidate ID and abstains on every other pair. */
  private def scripted(answers: Map[String, (String, Double)]): AdjudicatorPort =
    new AdjudicatorPort {
      val modelVersion = "scripted-model-v1"
      def complete(q: AdjudicationRequest, prompt: String) = {
        val (decision, conf) = answers.getOrElse(q.candidateId, ("ABSTAIN", 0.5))
        Right(ujson.Obj(
          "schemaVersion" -> "er-adjudication-response-v1",
          "candidateId" -> q.candidateId,
          "decision" -> decision,
          "sourceId" -> q.allowedIds(0),
          "targetId" -> q.allowedIds(1),
          "confidence" -> conf,
          "reasonCodes" ->
            ujson.Arr(if (decision == "ABSTAIN") "INSUFFICIENT_EVIDENCE" else "NAME_COMPATIBLE"),
          "citedFields" -> ujson.Arr("a.name", "b.name")
        ).render())
      }
    }

  private val invalidPort = new AdjudicatorPort {
    val modelVersion = "broken-model-v1"
    def complete(q: AdjudicationRequest, prompt: String) = Right("not json at all")
  }

  test(
    "fixtures: J. Smith vs John Smith is UNRESOLVED between the thresholds; Ena vs Ena is in the band"
  ) {
    val r = Resolver.run(Fx.inputs(Vector(wx, wy), Vector(xy)), settings(None))
    val d = pair(r, xy.candidateId)
    assertEquals(d.outcome, MatchOutcome.Unresolved)
    assert(d.reasonCodes.contains("SCORE_BETWEEN_THRESHOLDS"), d.reasonCodes.toString)
    val e = Fx.rc(e1.authors.head, e2.authors.head)
    val band = Resolver.run(Fx.inputs(Vector(e1, e2), Vector(e)), settings(None))
    val de = pair(band, e.candidateId)
    assertEquals(de.outcome, MatchOutcome.Unresolved)
    assert(de.score.exists(PolicyFixtures.policy.thresholds.inBand), de.score.toString)
  }

  test(
    "singletons: an UNRESOLVED link (between thresholds, no adjudicator, abstention, invalid output) caps both assignments below accept"
  ) {
    val smith = (wx, wy, "SCORE_BETWEEN_THRESHOLDS", Option.empty[Adjudicator])
    val variants = Vector(
      smith,
      (e1, e2, "LLM_NOT_CONFIGURED", None),
      (e1, e2, "LLM_ABSTAIN", withPort(new DeterministicFakeAdjudicator)),
      (e1, e2, "LLM_RESPONSE_INVALID", withPort(invalidPort))
    )
    variants.foreach { case (w1, w2, why, adj) =>
      val (mx, my) = (w1.authors.head, w2.authors.head)
      val c = Fx.rc(mx, my)
      val r = Resolver.run(Fx.inputs(Vector(w1, w2), Vector(c)), settings(adj))
      val d = pair(r, c.candidateId)
      assertEquals(d.outcome, MatchOutcome.Unresolved, why)
      assert(d.reasonCodes.contains(why), s"$why: ${d.reasonCodes}")
      val p = d.score.get
      assertNotEquals(
        assignmentOf(r, mx.mentionId).targetId,
        assignmentOf(r, my.mentionId).targetId
      )
      Vector(mx, my).foreach { m =>
        val a = assignmentOf(r, m.mentionId)
        // Still assigned (the graph keeps the mention), but never at full confidence.
        assertEquals(a.decision, MatchOutcome.Accepted, why)
        assert(a.confidence < accept, s"$why: ${m.rawName} confidence ${a.confidence} >= $accept")
        // Two singletons disagree with a link of match score p with weight 1 - p.
        assertEqualsDouble(a.confidence, 1.0 - p, 1e-12, why)
        assert(a.rulesFired.contains(Resolver.UnresolvedLinkCapRule), a.rulesFired.toString)
        assert(a.reasonCodes.contains(Resolver.UnresolvedLinkCapReason), a.reasonCodes.toString)
        assert(a.reasonCodes.contains("HAS_UNRESOLVED_CANDIDATE"))
        assertEqualsDouble(a.features("cluster.unresolvedLinkAgreementMin"), 1.0 - p, 1e-12)
        assert(
          a.provenance.sourceRecordIds.contains(c.candidateId),
          "the open link that capped the confidence is in the provenance"
        )
        assert(CoreJson.encode(a).isRight)
      }
    }
  }

  test("a mention without any open link keeps its full confidence (no cap, no cap rule)") {
    val r = Resolver.run(Fx.inputs(Vector(wx, wy), Vector.empty), settings(None))
    Vector(x, y).foreach { m =>
      val a = assignmentOf(r, m.mentionId)
      assertEquals(a.decision, MatchOutcome.Accepted)
      assertEqualsDouble(a.confidence, 1.0, 0.0)
      assert(!a.rulesFired.contains(Resolver.UnresolvedLinkCapRule))
      assert(!a.reasonCodes.contains(Resolver.UnresolvedLinkCapReason))
    }
  }

  // Linked cluster: X (dblp) and its Crossref copy are one researcher by a deterministic rule; X
  // also has an open link to Y on another work.
  private val wxCr = Fx.work(
    Crossref,
    "10.5555/er-synthetic.s1",
    "Sparse Spectra",
    Some(2015),
    Some("Spectral Letters"),
    Vector(Au("Smith, J."), Au("P. Rolf"))
  )
  private val wxD = Fx.work(
    Dblp,
    "journals/er-synthetic/S1",
    "Sparse spectra",
    Some(2015),
    Some("Spectral Letters"),
    Vector(Au("J. Smith"), Au("Pia Rolf")),
    doi = Some("10.5555/er-synthetic.s1")
  )

  test(
    "linked cluster: an open link to an outside mention caps the researcher, not only the linked mention"
  ) {
    val xd = wxD.authors.head
    val xc = wxCr.authors.head
    val sameWork = Fx.rc(xd, xc)
    val open = Fx.rc(xd, y)
    val r = Resolver.run(Fx.inputs(Vector(wxD, wxCr, wy), Vector(sameWork, open)), settings(None))
    val link = pair(r, sameWork.candidateId)
    assertEquals(link.outcome, MatchOutcome.Accepted)
    assert(link.confidence >= accept, "the deterministic link alone would be served as accepted")
    val o = pair(r, open.candidateId)
    assertEquals(o.outcome, MatchOutcome.Unresolved)
    val ax = assignmentOf(r, xd.mentionId)
    val ac = assignmentOf(r, xc.mentionId)
    assertEquals(ax.targetId, ac.targetId, "X and its Crossref copy are one researcher")
    assertNotEquals(ax.targetId, assignmentOf(r, y.mentionId).targetId)
    assertEquals(ax.features("cluster.size"), 2.0)
    // Old rule: min(accepted link confidences) = the deterministic confidence, ignoring the open
    // link. New rule: capped by the disagreement with the open link.
    assertEqualsDouble(ax.confidence, math.min(link.confidence, 1.0 - o.score.get), 1e-12)
    assert(ax.confidence < accept)
    // What storage serves for the researcher: the minimum over its assignments.
    val researcherConfidence =
      r.assignments.filter(_.targetId == ax.targetId).map(_.confidence).min
    assert(researcherConfidence < accept, s"$researcherConfidence")
    // The Crossref copy itself has no open link and keeps the deterministic confidence.
    assertEqualsDouble(ac.confidence, link.confidence, 1e-12)
  }

  // Three name-only mentions of "Ena Lindqvist" on unrelated works.
  private def ena(key: String, title: String, year: Int) = Fx.work(
    Dblp,
    s"journals/er-synthetic/$key",
    title,
    Some(year),
    Some(s"$title Letters"),
    Vector(Au("Ena Lindqvist"), Au(s"Coauthor $key"))
  )
  private val e1 = ena("E1", "Sparse spectra", 2015)
  private val e2 = ena("E2", "Dense flows", 2018)
  private val e3 = ena("E3", "Bridges in time", 2021)

  test(
    "linked cluster: an open link inside the cluster caps every member at the link's match score"
  ) {
    val (m1, m2, m3) = (e1.authors.head, e2.authors.head, e3.authors.head)
    val c12 = Fx.rc(m1, m2)
    val c23 = Fx.rc(m2, m3)
    val c13 = Fx.rc(m1, m3)
    // The LLM accepts 1-2 and 2-3 at 0.95 and abstains on 1-3; transitivity merges all three.
    val port =
      scripted(Map(c12.candidateId -> ("ACCEPT", 0.95), c23.candidateId -> ("ACCEPT", 0.95)))
    val r =
      Resolver.run(Fx.inputs(Vector(e1, e2, e3), Vector(c12, c23, c13)), settings(withPort(port)))
    assertEquals(pair(r, c12.candidateId).outcome, MatchOutcome.Accepted)
    assertEquals(pair(r, c23.candidateId).outcome, MatchOutcome.Accepted)
    val open = pair(r, c13.candidateId)
    assertEquals(
      (open.outcome, open.matchPath),
      (MatchOutcome.Unresolved, MatchPath.LlmAdjudicated)
    )
    val p = open.score.get
    assert(p < accept)
    val rids = Vector(m1, m2, m3).map(m => assignmentOf(r, m.mentionId).targetId).distinct
    assertEquals(rids.size, 1, "the accepted links merge all three mentions")
    // m1 and m3 carry the open link; it agrees with the merge only with weight p.
    Vector(m1, m3).foreach { m =>
      val a = assignmentOf(r, m.mentionId)
      assertEquals(a.decision, MatchOutcome.Accepted)
      assertEqualsDouble(a.confidence, math.min(0.95, p), 1e-12)
      assert(a.confidence < accept)
      assert(a.rulesFired.contains(Resolver.UnresolvedLinkCapRule))
    }
    // m2 has only accepted links; the researcher's minimum is still capped through m1 and m3.
    assertEqualsDouble(assignmentOf(r, m2.mentionId).confidence, 0.95, 1e-12)
    assert(r.assignments.map(_.confidence).min < accept)
  }

  test(
    "the cap holds even when 1 - score reaches the accept threshold (reject threshold below 1 - accept)"
  ) {
    val base = Resolver.run(Fx.inputs(Vector(wx, wy), Vector(xy)), settings(None))
    val p = pair(base, xy.candidateId).score.get
    // Thresholds around the pair's own score so that it stays UNRESOLVED while 1 - p >= accept:
    // reject <= p < accept <= 1 - p. Needs p < 0.5; the fixture is checked first.
    assert(p < 0.5, s"fixture score $p")
    val acc = 1.0 - p
    val policy =
      MatchPolicy.fromConfig(PolicyFixtures.config(acc, p / 2, p / 2, p / 2)).toOption.get
    val r = Resolver.run(Fx.inputs(Vector(wx, wy), Vector(xy)), settings(None, policy))
    assertEquals(pair(r, xy.candidateId).outcome, MatchOutcome.Unresolved)
    Vector(x, y).foreach { m =>
      val a = assignmentOf(r, m.mentionId)
      assert(a.confidence < acc, s"${a.confidence} >= $acc")
      assertEqualsDouble(a.confidence, Math.nextDown(acc), 0.0)
    }
  }

  test("the run report counts capped assignments and accepted assignments below accept") {
    val dir = ExportFixture.write(
      Files.createTempDirectory("er-export"),
      Fx.inputs(Vector(wx, wy), Vector(xy))
    )
    val out = Files.createTempDirectory("er-out")
    val res = ResolveCli.run(
      Array(
        "--export",
        dir.toString,
        "--config",
        scholarchain.er.review.Repo.module.resolve("config/er-local.yaml").toString,
        "--out",
        out.toString,
        "--code-version",
        Fx.CodeSha,
        "--attempt",
        "1",
        "--adjudicator",
        "none",
        "--decided-at",
        "2026-10-22T00:00:00Z"
      ),
      Map.empty
    )
    assert(res.isRight, res.toString)
    val runDir = Files.list(out).iterator().asScala.toVector.head
    val report = ujson.read(new String(
      Files.readAllBytes(runDir.resolve("reports/er-run-report.json")),
      StandardCharsets.UTF_8
    ))
    val clustering = report("clustering")
    // Four mentions; J. Smith and John Smith are capped, their coauthors are not.
    assertEquals(clustering("assignmentsCappedByUnresolvedLink").num, 2.0)
    assertEquals(clustering("acceptedAssignmentsBelowAcceptThreshold").num, 2.0)
    assertEquals(clustering("assignmentsByOutcome")("ACCEPTED").num, 4.0)
  }
}
