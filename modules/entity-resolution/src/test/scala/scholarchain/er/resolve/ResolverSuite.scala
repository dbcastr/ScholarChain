package scholarchain.er.resolve

import scholarchain.core.json.CoreJson
import scholarchain.core.model.{MatchEntityKind, MatchOutcome, SourceType, WorkRecord}
import scholarchain.er.Fx
import scholarchain.er.Fx.Au
import scholarchain.er.adjudication.{
  AdjudicationRequest,
  Adjudicator,
  AdjudicatorPort,
  DeterministicFakeAdjudicator,
  InMemoryAdjudicationCache
}
import scholarchain.er.model.MatchPath
import scholarchain.er.policy.PolicyFixtures

object ResolverFixtures {
  import SourceType.*

  // Ilsa Varnquist (ORCID A) on R1 in dblp and Crossref; a different Ilsa Varnquist (ORCID B) on R2.
  val r1 = Fx.work(
    Dblp,
    "journals/er-synthetic/R1",
    "Bounded coauthor graphs",
    Some(2020),
    Some("Synthetic Journal"),
    Vector(Au("Ilsa Varnquist", Some(Fx.OrcidA)), Au("Tomas Quellen"), Au("Ada Lind")),
    doi = Some("10.5555/er-synthetic.r1")
  )
  val r1cr = Fx.work(
    Crossref,
    "10.5555/er-synthetic.r1",
    "Bounded Coauthor Graphs",
    Some(2020),
    Some("Synthetic Journal"),
    Vector(Au("Varnquist, I."), Au("T. Quellen"), Au("A. Lind"))
  )
  val r2 = Fx.work(
    Dblp,
    "journals/er-synthetic/R2",
    "Bridges in time",
    Some(2022),
    Some("Synthetic Journal"),
    Vector(Au("Ilsa Varnquist", Some(Fx.OrcidB)), Au("Tomas Quellen"), Au("Ada Lind"))
  )
  // dblp says R5 and R6 are different persons (homonym numbers); R7 shares coauthors with both.
  val r5 = Fx.work(
    Dblp,
    "journals/er-synthetic/R5",
    "Graph kernels",
    Some(2019),
    Some("Kernel Workshop"),
    Vector(Au("Bo Okafor 0001"), Au("Cara Moreau"), Au("Dev Tanaka"))
  )
  val r6 = Fx.work(
    Dblp,
    "journals/er-synthetic/R6",
    "Graph kernels revisited",
    Some(2021),
    Some("Kernel Workshop"),
    Vector(Au("Bo Okafor 0002"), Au("Cara Moreau"), Au("Dev Tanaka"))
  )
  val r7 = Fx.work(
    Crossref,
    "10.5555/er-synthetic.r7",
    "Kernel surveys",
    Some(2020),
    Some("Kernel Workshop"),
    Vector(Au("Bo Okafor"), Au("Cara Moreau"), Au("Dev Tanaka"))
  )
  // Name-only pair: no shared evidence (lands in the adjudication band).
  val r8 = Fx.work(
    Dblp,
    "journals/er-synthetic/R8",
    "Sparse spectra",
    Some(2015),
    Some("Spectral Letters"),
    Vector(Au("Ena Lindqvist"), Au("Pia Rolf"))
  )
  val r9 = Fx.work(
    Dblp,
    "journals/er-synthetic/R9",
    "Dense flows",
    Some(2018),
    Some("Flow Letters"),
    Vector(Au("Ena Lindqvist"), Au("Uno Berg"))
  )

  val works: Vector[WorkRecord] = Vector(r1, r1cr, r2, r5, r6, r7, r8, r9)
  def m(w: WorkRecord, pos: Int) = w.authors(pos - 1)

  val sameWork = Fx.rc(m(r1, 1), m(r1cr, 1)) // deterministic accept
  val orcidConflict = Fx.rc(m(r1, 1), m(r2, 1)) // CONFLICT
  val crToR2 = Fx.rc(m(r1cr, 1), m(r2, 1)) // strong probabilistic accept, blocked by ORCIDs
  val homonym = Fx.rc(m(r5, 1), m(r6, 1)) // REJECTED (cannot-link)
  val r5r7 = Fx.rc(m(r5, 1), m(r7, 1))
  val r6r7 = Fx.rc(m(r6, 1), m(r7, 1))
  val nameOnly = Fx.rc(m(r8, 1), m(r9, 1)) // band
  val sameRecord = Fx.rc(m(r1, 2), m(r1, 3)) // two positions of one record
  val candidates =
    Vector(sameWork, orcidConflict, crToR2, homonym, r5r7, r6r7, nameOnly, sameRecord)

  def settings(adj: Option[Adjudicator]) =
    ResolverSettings(PolicyFixtures.policy, Fx.RunId, "2026-10-22T00:00:00Z", adj)
}

class ResolverSuite extends munit.FunSuite {
  import ResolverFixtures.*

  private val inputs = Fx.inputs(works, candidates)
  private def runNone = Resolver.run(inputs, settings(None))
  private def byId(r: ResolutionResult, id: String) = r.pairDecisions.find(_.candidateId == id).get
  private def rid(r: ResolutionResult, mentionId: String) =
    r.assignments.find(_.sourceId == mentionId).get.targetId

  test("exact-ID conflicts never merge: differing ORCIDs are CONFLICT and stay two researchers") {
    val r = runNone
    assertEquals(byId(r, orcidConflict.candidateId).outcome, MatchOutcome.Conflict)
    assertEquals(rid(r, m(r1, 1).mentionId), "orcid:" + Fx.OrcidA)
    assertEquals(rid(r, m(r2, 1).mentionId), "orcid:" + Fx.OrcidB)
    // The Crossref mention joins ORCID A via the same work, so its strong probabilistic link to
    // ORCID B is blocked by clustering instead of merging two ORCIDs transitively.
    val blocked = byId(r, crToR2.candidateId)
    assertEquals(blocked.outcome, MatchOutcome.Conflict)
    assert(blocked.reasonCodes.contains("TRANSITIVE_ORCID_CONFLICT"), blocked.reasonCodes.toString)
    assertEquals(rid(r, m(r1cr, 1).mentionId), "orcid:" + Fx.OrcidA)
  }

  test("cannot-link: a dblp homonym rejection blocks the second transitive accept") {
    val r = runNone
    assertEquals(byId(r, homonym.candidateId).outcome, MatchOutcome.Rejected)
    val links = Vector(byId(r, r5r7.candidateId), byId(r, r6r7.candidateId))
    assertEquals(
      links.count(_.outcome == MatchOutcome.Accepted),
      1,
      links.map(d => (d.outcome, d.score)).toString
    )
    assertEquals(links.count(_.reasonCodes.contains("TRANSITIVE_CANNOT_LINK")), 1)
    assertNotEquals(rid(r, m(r5, 1).mentionId), rid(r, m(r6, 1).mentionId))
  }

  test(
    "deterministic paths: same work across sources accepts; two positions of one record reject"
  ) {
    val r = runNone
    val d = byId(r, sameWork.candidateId)
    assertEquals(
      (d.outcome, d.matchPath),
      (MatchOutcome.Accepted, MatchPath.DeterministicBibliographic)
    )
    assertEquals(byId(r, sameRecord.candidateId).outcome, MatchOutcome.Rejected)
  }

  test("without an adjudicator the band stays UNRESOLVED and no request is made") {
    val r = runNone
    val d = byId(r, nameOnly.candidateId)
    assertEquals(d.outcome, MatchOutcome.Unresolved)
    assert(d.reasonCodes.contains("LLM_NOT_CONFIGURED"))
    assert(r.adjudicationRequests.isEmpty)
  }

  test(
    "LLM adjudication covers only the bounded band; rule-decided and out-of-band pairs are never sent"
  ) {
    val fake = new DeterministicFakeAdjudicator
    val r =
      Resolver.run(inputs, settings(Some(new Adjudicator(fake, new InMemoryAdjudicationCache))))
    val band = PolicyFixtures.policy.thresholds
    val sent = r.adjudicationRequests.map(_.candidateId).toSet
    assertEquals(sent, Set(nameOnly.candidateId))
    r.adjudicationRequests.foreach(q => assert(band.inBand(q.score)))
    assertEquals(fake.callCount, 1)
    val d = byId(r, nameOnly.candidateId)
    assertEquals(d.matchPath, MatchPath.LlmAdjudicated)
    assertEquals(d.outcome, MatchOutcome.Unresolved, "the fake abstains on a name-only pair")
    assert(d.reasonCodes.contains("LLM_ABSTAIN"))
    val md = r.pairMatchDecisions.find(_.sourceId == nameOnly.a.id).get
    assertEquals(md.modelVersion, Some(DeterministicFakeAdjudicator.ModelVersion))
    assertEquals(md.promptVersion, Some("er-adjudication-prompt-v1"))
  }

  test(
    "an LLM that invents an identifier is refused; no output names it and the pair stays UNRESOLVED"
  ) {
    val invented = "orcid:" + Fx.OrcidC
    val evil = new AdjudicatorPort {
      val modelVersion = "evil-model-v1"
      def complete(q: AdjudicationRequest, p: String) =
        Right(ujson.Obj(
          "schemaVersion" -> "er-adjudication-response-v1",
          "candidateId" -> q.candidateId,
          "decision" -> "ACCEPT",
          "sourceId" -> q.allowedIds(0),
          "targetId" -> invented,
          "confidence" -> 0.99,
          "reasonCodes" -> ujson.Arr("NAME_COMPATIBLE"),
          "citedFields" -> ujson.Arr("a.name")
        ).render())
    }
    val r =
      Resolver.run(inputs, settings(Some(new Adjudicator(evil, new InMemoryAdjudicationCache))))
    val d = byId(r, nameOnly.candidateId)
    assertEquals(d.outcome, MatchOutcome.Unresolved)
    assertEquals(d.adjudication.map(_.outcome), Some("INVALID"))
    assert(d.adjudication.get.validationErrors.contains("IDENTIFIER_NOT_IN_CANDIDATES"))
    val all = (r.pairMatchDecisions ++ r.assignments).map(x => upickle.default.write(x)) ++
      r.researchers.map(x => upickle.default.write(x))
    assert(!all.exists(_.contains(Fx.OrcidC)), "the invented identifier reached an output")
  }

  test("adjudication never alters source records") {
    val before = upickle.default.write(inputs.works) + upickle.default.write(inputs.mentions)
    Resolver.run(
      inputs,
      settings(Some(new Adjudicator(
        new DeterministicFakeAdjudicator,
        new InMemoryAdjudicationCache
      )))
    )
    assertEquals(
      upickle.default.write(inputs.works) + upickle.default.write(inputs.mentions),
      before
    )
  }

  test("outputs are valid core records with provenance tracing to both source records") {
    val r = runNone
    r.pairMatchDecisions.foreach(d => assert(CoreJson.encode(d).isRight))
    r.assignments.foreach(d => assert(CoreJson.encode(d).isRight))
    r.researchers.foreach(x => assert(CoreJson.encode(x).isRight))
    r.pairDecisions.foreach { d =>
      val ids = d.provenance.sourceRecordIds
      assert(ids.contains(d.a.sourceRecordId) && ids.contains(d.b.sourceRecordId) &&
        ids.contains(d.candidateId))
      assertEquals(d.provenance.runId, Fx.RunId)
      assertEquals(d.policyVersion, "er-policy-v2")
    }
    assertEquals(
      r.assignments.map(_.sourceId).toSet,
      works.flatMap(_.authors).map(_.mentionId).toSet
    )
    assertEquals(
      r.pairMatchDecisions.map(_.decision).toSet,
      MatchOutcome.values.toSet,
      "all four outputs exist"
    )
  }

  test("assignments carry uncertainty: a mention with an unresolved candidate says so") {
    val r = runNone
    val a = r.assignments.find(_.sourceId == m(r8, 1).mentionId).get
    assert(a.reasonCodes.contains("HAS_UNRESOLVED_CANDIDATE"))
    assert(a.reasonCodes.contains("SINGLETON_CLUSTER"))
  }

  test("a candidate whose records are missing is not decided") {
    val ghost = Fx.rc(m(r8, 2), m(r9, 2))
    val r = Resolver.run(Fx.inputs(works.filterNot(_ == r9), Vector(ghost)), settings(None))
    assertEquals(r.pairDecisions, Vector.empty)
    assertEquals(r.candidateRejects.map(_.reason), Vector("MISSING_MENTION_CONTEXT"))
  }

  test("deterministic: two runs over the same inputs give identical outputs") {
    val a = runNone
    val b = runNone
    assertEquals(a.pairDecisions, b.pairDecisions)
    assertEquals(a.assignments, b.assignments)
    assertEquals(a.researchers, b.researchers)
  }

  test("work candidates: a DOI disagreement rejects, a shared arXiv ID accepts") {
    import scholarchain.core.model.ExternalId
    val w1 = Fx.work(
      SourceType.Crossref,
      "10.5555/er-synthetic.w1",
      "Same title",
      Some(2020),
      None,
      Vector(Au("Ena Lindqvist"))
    )
    val w2 = Fx.work(
      SourceType.Crossref,
      "10.5555/er-synthetic.w2",
      "Same title",
      Some(2021),
      None,
      Vector(Au("Ena Lindqvist"))
    )
    val w3 = Fx.work(
      SourceType.Dblp,
      "journals/er-synthetic/W3",
      "Same title",
      Some(2020),
      None,
      Vector(Au("Ena Lindqvist")),
      externalIds = Vector(ExternalId("arxiv", "2101.00001"))
    )
    val w4 = Fx.work(
      SourceType.OpenAlex,
      "W999001",
      "Same title (preprint)",
      Some(2020),
      None,
      Vector(Au("E. Lindqvist")),
      externalIds = Vector(ExternalId("arxiv", "arXiv:2101.00001v2"))
    )
    val c1 = Fx.wc(w1, w2)
    val c2 = Fx.wc(w3, w4)
    val r = Resolver.run(Fx.inputs(Vector(w1, w2, w3, w4), Vector(c1, c2)), settings(None))
    assertEquals(byId(r, c1.candidateId).outcome, MatchOutcome.Rejected)
    val d2 = byId(r, c2.candidateId)
    assertEquals((d2.outcome, d2.matchPath), (MatchOutcome.Accepted, MatchPath.ExactId))
    val md = r.pairMatchDecisions.find(_.entityKind == MatchEntityKind.Work).get
    assert(CoreJson.encode(md).isRight)
  }
}
