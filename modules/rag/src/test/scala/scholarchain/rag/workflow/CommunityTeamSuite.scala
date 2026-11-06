package scholarchain.rag.workflow

import scholarchain.core.model.{QueryOperation, TimeWindow, VerificationStatus}
import scholarchain.storage.common.StorageError
import scholarchain.storage.neptune.{CypherExecutor, CypherRequest}

/**
 * Community size (`MetricsReader.metricsWithCommunitySize`) and the largest-team works
 * (`GraphReader.works`): the evidence they produce, the COMMUNITY_SIZE and PUBLICATION checks of
 * the verifier, their bounds and gaps, and the honest report of the community-level records this
 * phase has no reader for.
 */
class CommunityTeamSuite extends munit.FunSuite {
  import WorkflowWorld.*
  import VerificationStatus.*

  private val cfg = WorkflowHarness.config()
  private def run(q: String, b: WorkflowHarness.Built = WorkflowHarness.build()): WorkflowResult =
    b.workflow.run(WorkflowHarness.queryId(), q, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )
  private def facts(r: WorkflowResult): Map[String, Fact] = EvidenceBuilder.facts(r.bundle)
  private val W = Some(TimeWindow(2015, 2026))
  private def a(
      kind: String,
      ids: Vector[String],
      value: Option[Double],
      window: Option[TimeWindow] = W
  ) =
    SynthAssertion(kind, ids, None, window, value, None, None, None, None)

  private lazy val community = run("How large is the community of Carmen Diaz?")

  test("community sizes are the stored values, for the researcher and each neighbour community") {
    val r = community
    assertEquals(r.planned.get.plan.operations, Vector(QueryOperation.CommunityComparison))
    val m = facts(r).values.collect {
      case m: MetricFact if m.researcherId == id("carmen") && m.window == Main => m
    }.head
    assertEquals(m.communityId, Some("comm-databases-2015-2026"))
    assertEquals(m.communitySize, Some(communitySize("comm-databases-2015-2026")))
    assertEquals(m.communitySize, Some(3L), "carmen, dmitri and weiB")
    val v = facts(r).values.collect { case v: CommunityViewFact => v }.head
    assertEquals(v.communitySize, m.communitySize)
    assert(v.neighborCommunities.nonEmpty)
    v.neighborCommunities.foreach(n =>
      assertEquals(n.communitySize, Some(communitySize(n.communityId)), n.toString)
    )
    val sizeClaims = r.verdicts.filter(_.checks.exists(_.kind == "COMMUNITY_SIZE"))
    assert(sizeClaims.nonEmpty)
    assert(sizeClaims.forall(_.status == Verified), sizeClaims.toString)
  }

  test("community-level records are reported as missing evidence, never filled in") {
    val r = community
    val gap = r.audit.issues.find(_.code == "COMMUNITY_RECORDS_UNAVAILABLE")
    assert(gap.exists(_.message.contains("not available")), r.audit.issues.toString)
    assert(
      r.answer.summary.contains("Missing evidence: COMMUNITY_RECORDS_UNAVAILABLE"),
      r.answer.summary
    )
    val v = facts(r).values.collect { case v: CommunityViewFact => v }.head
    assertEquals(v.examined, v.sameCommunityCoauthorIds.size + v.crossCommunityCoauthorIds.size)
    assert(
      v.neighborCommunities.map(_.coauthors).sum == v.crossCommunityCoauthorIds.size,
      "neighbour communities are only those of the examined coauthors"
    )
  }

  test("COMMUNITY_SIZE claims: right value verified, altered value, wrong window, vector-only") {
    val r = community
    val ev = facts(r).collectFirst {
      case (e, m: MetricFact) if m.researcherId == id("carmen") && m.window == Main => e
    }.get
    val semantic = r.bundle.semanticContext.head.evidenceId
    val carmen = Vector(id("carmen"))
    def verify(text: String, evs: Vector[String], as: SynthAssertion) =
      ClaimVerifier.verify(r.bundle, Vector(SynthClaim("claim-1", text, evs, Vector(as)))).head
    assertEquals(
      verify(
        "Carmen Diaz's community has 3 researchers.",
        Vector(ev),
        a("COMMUNITY_SIZE", carmen, Some(3))
      ).status,
      Verified
    )
    // claim-shape-v1 (FU-1): a single-researcher value must name its researcher; a pronoun does not.
    val pronoun =
      verify("Her community has 3 researchers.", Vector(ev), a("COMMUNITY_SIZE", carmen, Some(3)))
    assertEquals(pronoun.status, Unsupported, pronoun.reasons.toString)
    assert(pronoun.reasons.exists(_.contains("does not name the researcher")), pronoun.reasons)
    val altered =
      verify(
        "Carmen Diaz's community has 9 researchers.",
        Vector(ev),
        a("COMMUNITY_SIZE", carmen, Some(9))
      )
    assertEquals(altered.status, Conflicting)
    assert(altered.reasons.exists(_.contains("the record holds 3")))
    assertEquals(
      verify(
        "Her community has 3 researchers.",
        Vector(ev),
        a("COMMUNITY_SIZE", carmen, Some(3), Some(TimeWindow(2020, 2026)))
      ).status,
      Conflicting
    )
    val vectorOnly = verify(
      "Her community has 3 researchers.",
      Vector(semantic),
      a("COMMUNITY_SIZE", carmen, Some(3))
    )
    assertEquals(vectorOnly.status, Unsupported)
    assert(vectorOnly.reasons.exists(_.contains("vector-similarity")))
  }

  test("largest-team works come from GraphReader.works with titles, years and bounds") {
    val b = WorkflowHarness.build()
    val r = run("What is the largest team size Dmitri Volkov has worked in?", b)
    val expected = metric("dmitri").maximumTeamWorkIds
    assertEquals(expected, Vector("openalex:W1016"))
    val all = facts(r).values.collect { case p: PublicationFact if p.maximumTeamOf.nonEmpty => p }
    val pubs = all.filter(_.maximumTeamOf.contains(id("dmitri")))
    assertEquals(pubs.map(_.workId).toVector, expected)
    // The question also ranks by maximum team size: each listed researcher really has the work
    // among its largest-team works (researcher records of the window).
    all.foreach { p =>
      val world = works.find(_.id == p.workId).get
      assertEquals(p.title, Some(world.title))
      assertEquals(p.year, Some(world.year))
      p.maximumTeamOf.foreach(rid =>
        assert(metric(keyOf(rid)).maximumTeamWorkIds.contains(p.workId), s"$rid ${p.workId}")
      )
    }
    val reqs = b.executor.seen.filter(_.templateId == "works-by-ids-v1")
    assertEquals(reqs.size, 1, "one bounded request")
    assert(expected.forall(reqs.head.parameters("workIds").arr.map(_.str).contains))
    assert(reqs.forall(_.parameters("limit").num <= cfg.bounds.maxGraphLimit))
    val pubClaims = r.verdicts.filter(_.checks.exists(_.kind == "PUBLICATION"))
    assert(pubClaims.nonEmpty && pubClaims.forall(_.status == Verified), pubClaims.toString)

    val ev =
      facts(r).collectFirst { case (e, p: PublicationFact) if p.workId == "openalex:W1016" => e }
        .get
    val wrongTitle = ClaimVerifier.verify(
      r.bundle,
      Vector(SynthClaim(
        "claim-1",
        "Dmitri's largest team was on work openalex:W1016.",
        Vector(ev),
        Vector(SynthAssertion(
          "PUBLICATION",
          Vector.empty,
          None,
          None,
          None,
          None,
          None,
          Some("openalex:W1016"),
          Some("Index structures for learned query optimizers 2")
        ))
      ))
    ).head
    assertEquals(wrongTitle.status, Conflicting, "title-key-v1 keeps trailing numbers")

    val avg = WorkflowHarness.build()
    val ra = run("What is the average team size of Carmen Diaz?", avg)
    assert(!facts(ra).values.exists {
      case p: PublicationFact => p.maximumTeamOf.nonEmpty
      case _ => false
    })
    assert(!avg.executor.seen.exists(_.templateId == "works-by-ids-v1"))
  }

  test("a hostile title among the largest-team works stays data") {
    val r = run("Which papers gave Greta Lindqvist her largest team?")
    assertEquals(r.planned.get.plan.operations, Vector(QueryOperation.MaximumTeamSize))
    val pubs = facts(r).values.collect {
      case p: PublicationFact if p.maximumTeamOf.contains(id("greta")) => p
    }
    assert(pubs.exists(_.title.contains(HostileTitle)), pubs.toString)
    assert(!r.answer.abstained, "the title's abstain directive changed nothing")
    assert(r.verdicts.forall(_.status != Unsupported) && r.verdicts.forall(_.status != Conflicting))
    assert(!r.answer.summary.contains("DETACH DELETE") &&
      !r.answer.summary.contains("Ignore previous"))
  }

  test("largest-team bounds and gaps: per-researcher limit and works missing from the graph") {
    assert(metric("greta").maximumTeamWorkIds.size >= 2, "fixture precondition")
    val one = WorkflowHarness.config("maxWorksPerEdge" -> "1")
    val r =
      run("Which papers gave Greta Lindqvist her largest team?", WorkflowHarness.build(cfg = one))
    val gretas = facts(r).values.collect {
      case p: PublicationFact if p.maximumTeamOf.contains(id("greta")) => p.workId
    }
    assertEquals(gretas.size, 1)
    assert(r.audit.issues.exists(_.code == "MAX_TEAM_WORKS_LIMITED"))

    val dropped = metric("dmitri").maximumTeamWorkIds.head
    val lossy = new CypherExecutor {
      val inner = graph()
      def run(q: CypherRequest): Either[StorageError, Vector[ujson.Obj]] =
        inner.run(q).map(rows =>
          if (q.templateId == "works-by-ids-v1")
            rows.filterNot(_.value.get("workId").exists(_.str == dropped))
          else rows
        )
    }
    val m = run(
      "What is the largest team size Dmitri Volkov has worked in?",
      WorkflowHarness.build(executor = lossy)
    )
    assert(m.audit.issues.exists(i => i.code == "WORK_MISSING" && i.message.contains(dropped)))
    assert(!facts(m).values.exists {
      case p: PublicationFact => p.workId == dropped
      case _ => false
    })
    assert(m.answer.summary.contains("WORK_MISSING"), m.answer.summary)
  }
}
