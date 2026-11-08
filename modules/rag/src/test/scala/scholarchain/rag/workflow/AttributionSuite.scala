package scholarchain.rag.workflow

import scholarchain.core.model.{CollaborationMetric, EvidenceBundle, TimeWindow, VerificationStatus}
import scholarchain.rag.RagFixtures

/**
 * Fourth-review findings R1, R2, R3 and O1 (claim-text-v1, claim-verification-v1):
 *   - R1: a PUBLICATION year backs a stated year only when the text names that publication (its
 *     work ID or its quoted title), so it never narrows a windowed count to one year;
 *   - R2: digit ordinals are parsed with bounds (an ordinal that does not fit an Int is a rank that
 *     cannot be checked), and an unexpected exception in claim verification becomes an audited
 *     abstention instead of escaping the workflow;
 *   - R3: "number one" and "no. 1" are rank context (rank 1), never a count of 1;
 *   - O1: a researcher named in the text is covered only by the claim's assertions or by a fact one
 *     of their backing checks used; a merely cited fact covers no one.
 */
class AttributionSuite extends munit.FunSuite {
  import WorkflowWorld.*
  import VerificationStatus.*
  import CollaborationMetric as CM
  import ClaimText.NumberRole

  private val W = TimeWindow(2015, 2026)
  private def a(
      kind: String,
      ids: Vector[String],
      metric: Option[CollaborationMetric] = None,
      window: Option[TimeWindow] = Some(W),
      value: Option[Double] = None,
      rank: Option[Int] = None,
      path: Option[Vector[String]] = None,
      workId: Option[String] = None
  ) = SynthAssertion(kind, ids, metric, window, value, rank, path, workId, None)
  private def c(text: String, ev: Vector[String], as: SynthAssertion*) =
    SynthClaim("claim-1", text, ev, as.toVector)
  private def verify(cl: SynthClaim, b: EvidenceBundle) = ClaimVerifier.verify(b, Vector(cl)).head
  private def run(q: String): WorkflowResult =
    WorkflowHarness.build().workflow.run(WorkflowHarness.queryId(), q, WorkflowHarness.Principal)
      .fold(e => fail(e.toString), identity)
  private def evOf(b: EvidenceBundle)(p: PartialFunction[Fact, Boolean]): String =
    EvidenceBuilder.facts(b).collectFirst {
      case (id, f) if p.applyOrElse(f, (_: Fact) => false) => id
    }.getOrElse(fail("precondition: the bundle holds the fact"))
  private def show(d: Double) = if (d == math.rint(d)) d.toLong.toString else d.toString

  /** The display name of `rid` in the bundle, or its ID when the bundle holds no name for it. */
  private def nameOf(b: EvidenceBundle, rid: String) =
    Facts.names(EvidenceBuilder.facts(b).values.toVector).getOrElse(rid, rid)

  private lazy val pathRun =
    run("What is the shortest path between Bruno Okafor and Esther Nakamura?")
  private lazy val pathBundle = pathRun.bundle
  private def bruno = id("bruno")
  private lazy val brunoMetric = evOf(pathBundle) { case m: MetricFact =>
    m.researcherId == bruno && m.window == W
  }
  private lazy val pubW1001 = evOf(pathBundle) { case p: PublicationFact =>
    p.workId == "openalex:W1001"
  }
  private def brunoOne =
    a("METRIC_VALUE", Vector(bruno), Some(CM.DistinctCoauthorCount), value = Some(1))
  private def pub(year: Option[Double]) =
    a("PUBLICATION", Vector.empty, window = None, value = year, workId = Some("openalex:W1001"))

  // ---- R1: a PUBLICATION year only for a publication the text names ------------------------------

  test(
    "R1: the reviewer's input, a PUBLICATION year beside a windowed count is not a single year"
  ) {
    val v = verify(
      c(
        "Bruno Okafor had 1 distinct coauthor in 2019.",
        Vector(brunoMetric, pubW1001),
        brunoOne,
        pub(Some(2019))
      ),
      pathBundle
    )
    assertEquals(v.status, Unsupported, v.reasons.toString)
    assert(v.reasons.exists(_.contains("2019 (as a year)")), v.reasons.toString)
    // Every single-year form, with every preposition, is refused while the work is not named.
    Vector(
      "Bruno Okafor has had 1 distinct coauthor since 2019.",
      "Bruno Okafor had 1 distinct coauthor during 2019.",
      "Bruno Okafor had 1 distinct coauthor until 2019.",
      "Bruno Okafor had 1 distinct coauthor (2019)."
    ).foreach { t =>
      val r = verify(c(t, Vector(brunoMetric, pubW1001), brunoOne, pub(Some(2019))), pathBundle)
      assertEquals(r.status, Unsupported, s"$t: ${r.reasons}")
    }
    // The publication's own year, without a count, is refused when the work is not named, too.
    val unnamed =
      verify(c("The paper appeared in 2019.", Vector(pubW1001), pub(Some(2019))), pathBundle)
    assertEquals(unnamed.status, Unsupported, unnamed.reasons.toString)
    assert(unnamed.reasons.exists(_.contains("2019 (as a year)")), unnamed.reasons.toString)
    assertEquals(unnamed.reasons.size, 1, unnamed.reasons.toString)
  }

  test("R1: a PUBLICATION year is accepted when the text names the work by ID or quoted title") {
    val title = RagFixtures.works.find(_.id == "openalex:W1001").get.title
    Vector(
      "Work openalex:W1001 appeared in 2019.",
      s"\"$title\" appeared in 2019."
    ).foreach { t =>
      val r = verify(c(t, Vector(pubW1001), pub(Some(2019))), pathBundle)
      assertEquals(r.status, Verified, s"$t: ${r.reasons}")
    }
    // Beside a windowed count, the year is the named work's, and the count keeps its window.
    val both = verify(
      c(
        "Bruno Okafor had 1 distinct coauthor in 2015-2026; openalex:W1001 appeared in 2019.",
        Vector(brunoMetric, pubW1001),
        brunoOne,
        pub(Some(2019))
      ),
      pathBundle
    )
    assertEquals(both.status, Verified, both.reasons.toString)
    // A wrong year for the named work still conflicts with the record.
    val wrong = verify(
      c("Work openalex:W1001 appeared in 2020.", Vector(pubW1001), pub(Some(2020))),
      pathBundle
    )
    assertEquals(wrong.status, Conflicting, wrong.reasons.toString)
  }

  // ---- R2: bounded ordinals and the fail-closed verifier stage -----------------------------------

  test("R2: digit ordinals are parsed with bounds and never throw") {
    assertEquals(ClaimText.ordinalNumber("2nd"), Some(2))
    assertEquals(ClaimText.ordinalNumber("2147483647th"), Some(Int.MaxValue))
    assertEquals(ClaimText.ordinalNumber("2147483648th"), None)
    assertEquals(ClaimText.ordinalNumber("99999999999th"), None)
    assertEquals(ClaimText.ordinalNumber("٢nd"), Some(2))
    assertEquals(ClaimText.ordinalNumber("th"), None)
    Vector(
      "X is 99999999999th by distinct coauthors",
      "X ranks 2147483648th by distinct coauthors",
      "X has the 99999999999th-largest distinct coauthor count"
    ).foreach(t => assertEquals(ClaimText.impliedRanks(t).map(_.rank), Vector(None), t))
  }

  private lazy val rankingRun = run("Who has the most distinct coauthors between 2015 and 2026?")
  private def ranked(k: Int): (String, String, Double) =
    EvidenceBuilder.facts(rankingRun.bundle).collectFirst {
      case (ev, m: MetricFact) if m.window == W && m.rankOf(CM.DistinctCoauthorCount).contains(k) =>
        (ev, m.researcherId, m.value(CM.DistinctCoauthorCount).get)
    }.getOrElse(fail(s"precondition: a researcher ranked $k"))
  private def rankPair(rid: String, k: Int, v: Double) = Vector(
    a("RANK_POSITION", Vector(rid), Some(CM.DistinctCoauthorCount), rank = Some(k)),
    a("METRIC_VALUE", Vector(rid), Some(CM.DistinctCoauthorCount), value = Some(v))
  )

  test(
    "R2: the reviewer's out-of-range ordinals make the claim UNSUPPORTED, without an exception"
  ) {
    val b = rankingRun.bundle
    val (ev, rid, v) = ranked(1)
    val name = nameOf(b, rid)
    Vector(
      s"$name is 99999999999th by distinct coauthors with ${show(v)} in 2015-2026.",
      s"$name ranks 2147483648th by distinct coauthors with ${show(v)} in 2015-2026.",
      s"$name has the 99999999999th-largest distinct coauthor count, ${show(v)}, in 2015-2026."
    ).foreach { t =>
      val r = verify(SynthClaim("claim-1", t, Vector(ev), rankPair(rid, 1, v)), b)
      assertEquals(r.status, Unsupported, s"$t: ${r.reasons}")
      assert(r.reasons.exists(_.contains("not checkable")), s"$t: ${r.reasons}")
    }
  }

  test("R2: an out-of-range ordinal from the model is verified and audited end to end") {
    val model = new EchoModel((_, evidence, _) =>
      evidence("items").arr.toVector.map(_.obj).find(i =>
        i("fact")("fact").str == "metric-record-v2" && i("fact")("ranks").arr.nonEmpty
      ).toVector.map { i =>
        val f = i("fact")
        val rid = f("researcherId").str
        val r0 = f("ranks")(0)
        val m = r0("metric").str
        EchoModel.claim(
          s"$rid is 99999999999th by $m in ${f("window")("startYear").num.toInt}-${f("window")("endYear").num.toInt}.",
          Vector(i("evidenceId").str),
          Vector(EchoModel.assertion(
            "RANK_POSITION",
            Vector(rid),
            Some(m),
            Some(f("window")),
            rank = Some(r0("rank").num.toInt)
          ))
        )
      }
    )
    val built = WorkflowHarness.build(model)
    val qid = WorkflowHarness.queryId()
    val r = built.workflow.run(
      qid,
      "Who has the most distinct coauthors between 2015 and 2026?",
      WorkflowHarness.Principal
    )
      .fold(e => fail(e.toString), identity)
    val crash = r.verdicts.filter(_.text.contains("99999999999th"))
    assertEquals(crash.map(_.status), Vector(Unsupported), r.verdicts.map(_.text).toString)
    assert(!r.answer.claims.exists(c =>
      c.text.contains("99999999999th") && c.verificationStatus == Verified
    ))
    assert(WorkflowWorld.shared.env.storage.queryAudits.get(qid).toOption.flatten.isDefined)
  }

  test("R2: an exception inside claim verification becomes an audited abstention") {
    val storage = shared.env.storage
    val ports = AuditPorts(storage.querySessions, storage.evidenceBundles, storage.queryAudits)
    val wf = new CollaborationWorkflow(
      WorkflowHarness.config(),
      storage.graphReader(graph()),
      storage.metricsReader,
      directory(),
      None,
      new EchoModel(),
      ports,
      new ManualWorkflowClock(),
      (_, _) => throw new IllegalStateException("verifier-internal-detail")
    )
    val qid = WorkflowHarness.queryId()
    val r = wf.run(
      qid,
      "Who has the most distinct coauthors between 2015 and 2026?",
      WorkflowHarness.Principal
    )
      .fold(e => fail(s"the exception escaped as an error: $e"), identity)
    assert(r.answer.abstained, r.answer.toString)
    assertEquals(r.answer.claims, Vector.empty)
    assertEquals(r.verdicts, Vector.empty)
    assert(r.answer.summary.contains("Claim verification failed closed"), r.answer.summary)
    // The abstention is audited like any other answer: the audit names its hash and the issue,
    // and records the model calls; the exception's message is never stored.
    val stored = storage.queryAudits.get(qid).toOption.flatten.getOrElse(fail("no audit stored"))
    assertEquals(stored.answerHash, r.answer.provenance.answerHash)
    assert(stored.abstained)
    assert(stored.issues.exists(_.code == CollaborationWorkflow.VerificationFailed), stored.issues)
    assert(!stored.issues.exists(_.message.contains("verifier-internal-detail")))
    assert(stored.modelAttempts.nonEmpty)
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, qid, WorkflowHarness.Principal).map(_.abstained),
      Right(true)
    )
  }

  // ---- R3: "number one" and "no. 1" are rank 1 ---------------------------------------------------

  test("R3: number one and no. 1 are rank context, never a count") {
    def nums(t: String) = ClaimText.numbers(t).map(n => (n.value, n.role))
    import NumberRole.*
    assertEquals(nums("X is the number one collaborator"), Vector((1.0, Rank)))
    assertEquals(nums("X is the no. 1 collaborator"), Vector((1.0, Rank)))
    assertEquals(nums("X is the No. 1 collaborator"), Vector((1.0, Rank)))
    assertEquals(nums("X is the number two collaborator"), Vector((2.0, Rank)))
    assertEquals(
      nums("X is the number one collaborator with 25 distinct coauthors").toSet,
      Set((25.0, Count), (1.0, Rank))
    )
    // "the number of" is not rank context.
    assertEquals(nums("the number of distinct coauthors is 25"), Vector((25.0, Count)))
  }

  test("R3: the honest number one claim is VERIFIED; a false number one is UNSUPPORTED") {
    val b = rankingRun.bundle
    val (ev1, rid1, v1) = ranked(1)
    val n1 = nameOf(b, rid1)
    Vector(
      s"$n1 is the number one collaborator with ${show(v1)} distinct coauthors in 2015-2026.",
      s"$n1 is the no. 1 collaborator with ${show(v1)} distinct coauthors in 2015-2026."
    ).foreach { t =>
      val r = verify(SynthClaim("claim-1", t, Vector(ev1), rankPair(rid1, 1, v1)), b)
      assertEquals(r.status, Verified, s"$t: ${r.reasons}")
    }
    // Without the RANK_POSITION the rank is not backed.
    val noRank = verify(
      SynthClaim(
        "claim-1",
        s"$n1 is the number one collaborator with ${show(v1)} distinct coauthors in 2015-2026.",
        Vector(ev1),
        rankPair(rid1, 1, v1).drop(1)
      ),
      b
    )
    assertEquals(noRank.status, Unsupported, noRank.reasons.toString)
    // The rank-2 researcher called number one, with its true RANK_POSITION (2).
    val (ev2, rid2, v2) = ranked(2)
    val n2 = nameOf(b, rid2)
    Vector(
      s"$n2 is the number one collaborator with ${show(v2)} distinct coauthors in 2015-2026.",
      s"$n2 is the no. 1 collaborator with ${show(v2)} distinct coauthors in 2015-2026."
    ).foreach { t =>
      val r = verify(SynthClaim("claim-1", t, Vector(ev2), rankPair(rid2, 2, v2)), b)
      assertEquals(r.status, Unsupported, s"$t: ${r.reasons}")
      assert(r.reasons.exists(_.contains("1 (as a rank)")), s"$t: ${r.reasons}")
    }
  }

  // ---- O1: a merely cited fact covers no researcher ----------------------------------------------

  test("O1: the reviewer's input, a rank-2 researcher named with the rank-1 RANK_POSITION") {
    val b = rankingRun.bundle
    val (ev1, rid1, _) = ranked(1)
    val (ev2, rid2, _) = ranked(2)
    val n2 = nameOf(b, rid2)
    val rank1 = a("RANK_POSITION", Vector(rid1), Some(CM.DistinctCoauthorCount), rank = Some(1))
    Vector(
      s"$n2 has the most distinct coauthors in 2015-2026.",
      s"$rid2 has the most distinct coauthors in 2015-2026.",
      s"$n2 ranks 1 by distinct coauthors in 2015-2026."
    ).foreach { t =>
      val r = verify(c(t, Vector(ev1, ev2), rank1), b)
      assertEquals(r.status, Unsupported, s"$t: ${r.reasons}")
      assert(r.reasons.exists(_.contains("names researchers outside its evidence")), r.reasons)
    }
    // The rank-1 researcher, named with the same assertion and evidence, stays VERIFIED.
    val honest = verify(
      c(
        s"${nameOf(b, rid1)} has the most distinct coauthors in 2015-2026.",
        Vector(ev1, ev2),
        rank1
      ),
      b
    )
    assertEquals(honest.status, Verified, honest.reasons.toString)
  }

  private lazy val pairRun =
    run("Compare the collaboration breadth of Alice Marlowe and Bruno Okafor between 2015 and 2026")

  test("O1: the reviewer's input, Bruno named with Alice's METRIC_VALUE, citing both facts") {
    val b = pairRun.bundle
    val alice = id("alice")
    val evA = evOf(b) { case m: MetricFact => m.researcherId == alice && m.window == W }
    val evB = evOf(b) { case m: MetricFact => m.researcherId == bruno && m.window == W }
    val vA = metric("alice").distinctCoauthorCount.toDouble
    val mvA = a("METRIC_VALUE", Vector(alice), Some(CM.DistinctCoauthorCount), value = Some(vA))
    Vector(
      s"Bruno Okafor has ${show(vA)} distinct coauthors in 2015-2026.",
      s"$bruno has ${show(vA)} distinct coauthors in 2015-2026.",
      s"Okafor has ${show(vA)} distinct coauthors in 2015-2026."
    ).foreach { t =>
      val r = verify(c(t, Vector(evA, evB), mvA), b)
      assertEquals(r.status, Unsupported, s"$t: ${r.reasons}")
    }
    // Alice named with her own value stays VERIFIED with the same evidence.
    val honest =
      verify(
        c(s"Alice Marlowe has ${show(vA)} distinct coauthors in 2015-2026.", Vector(evA, evB), mvA),
        b
      )
    assertEquals(honest.status, Verified, honest.reasons.toString)
    // Naming both with one researcher's assertion is refused; naming both with a pairwise
    // assertion of both is VERIFIED.
    val both = verify(
      c(
        s"Alice Marlowe, unlike Bruno Okafor, has ${show(vA)} distinct coauthors in 2015-2026.",
        Vector(evA, evB),
        mvA
      ),
      b
    )
    assertEquals(both.status, Unsupported, both.reasons.toString)
    val m = metric("alice"); val mb = metric("bruno")
    val sameKind = if (m.communityId == mb.communityId) "SAME_COMMUNITY" else "DIFFERENT_COMMUNITY"
    val word = if (sameKind == "SAME_COMMUNITY") "the same" else "different"
    val pair = verify(
      c(
        s"Alice Marlowe and Bruno Okafor are in $word communities in 2015-2026.",
        Vector(evA, evB),
        a(sameKind, Vector(alice, bruno))
      ),
      b
    )
    assertEquals(pair.status, Verified, pair.reasons.toString)
  }

  test("O1: researchers of the facts a check used are covered (path nodes, edges, views, teams)") {
    // A path: its intermediate nodes are named.
    val (evP, p) = EvidenceBuilder.facts(pathBundle).collectFirst { case (e, x: PathFact) =>
      (e, x)
    }
      .getOrElse(fail("precondition: a path"))
    val names = p.researcherPath.map(r => nameOf(pathBundle, r))
    val pathClaim = c(
      s"The shortest path runs ${names.mkString(", ")} and has ${p.hops} hops in 2015-2026.",
      Vector(evP),
      a(
        "PATH",
        Vector.empty,
        value = Some(p.hops.toDouble),
        path = Some(p.researcherPath),
        window = Some(p.window)
      )
    )
    assertEquals(
      verify(pathClaim, pathBundle).status,
      Verified,
      verify(pathClaim, pathBundle).reasons.toString
    )
    // An edge: both endpoints are named.
    val evE = evOf(pathBundle) { case e: EdgeFact => e.endpoints == Set(id("alice"), bruno) }
    val edge = EvidenceBuilder.facts(pathBundle)(evE).asInstanceOf[EdgeFact]
    val edgeClaim = c(
      s"Alice Marlowe and Bruno Okafor share ${edge.jointPublicationCount} joint publications in 2015-2026.",
      Vector(evE, brunoMetric), // the exact count cites its proof (R2-2)
      a(
        "COAUTHOR_EDGE",
        Vector(id("alice"), bruno),
        value = Some(edge.jointPublicationCount.toDouble)
      )
    )
    assertEquals(verify(edgeClaim, pathBundle).status, Verified)
    // A community view: a cross-community coauthor of the view is named.
    val carmen = run("Which communities does Carmen Diaz reach through her coauthors?")
    val (evV, v) = EvidenceBuilder.facts(carmen.bundle).collectFirst {
      case (e, x: CommunityViewFact)
          if x.researcherId == id("carmen") && x.crossCommunityCoauthorIds.nonEmpty =>
        (e, x)
    }.getOrElse(fail("precondition: a view with cross-community coauthors"))
    val coName = nameOf(carmen.bundle, v.crossCommunityCoauthorIds.head)
    val n = v.crossCommunityCoauthorIds.size
    val cross = a(
      "CROSS_COMMUNITY_COAUTHORS",
      Vector(id("carmen")),
      value = Some(n.toDouble),
      window = Some(v.window)
    )
    val viewClaim =
      c(
        s"Carmen Diaz has $n examined coauthors in other communities, including $coName, in 2015-2026.",
        Vector(evV),
        cross
      )
    assertEquals(
      verify(viewClaim, carmen.bundle).status,
      Verified,
      verify(viewClaim, carmen.bundle).reasons.toString
    )
    // The same coauthor named beside a METRIC_VALUE that does not use the view: refused.
    val evC = evOf(carmen.bundle) { case m: MetricFact =>
      m.researcherId == id("carmen") && m.window == W
    }
    val vC = metric("carmen").distinctCoauthorCount.toDouble
    val mvClaim = c(
      s"Carmen Diaz has ${show(vC)} distinct coauthors, including $coName, in 2015-2026.",
      Vector(evC, evV),
      a("METRIC_VALUE", Vector(id("carmen")), Some(CM.DistinctCoauthorCount), value = Some(vC))
    )
    assertEquals(
      verify(mvClaim, carmen.bundle).status,
      Unsupported,
      verify(mvClaim, carmen.bundle).reasons.toString
    )
    // A largest-team publication: the researcher whose largest team it is is named.
    val team = run("Which papers gave Greta Lindqvist her largest team?")
    val (evT, t) = EvidenceBuilder.facts(team.bundle).collectFirst {
      case (e, x: PublicationFact) if x.maximumTeamOf.contains(id("greta")) => (e, x)
    }.getOrElse(fail("precondition: a largest-team work"))
    val teamClaim = c(
      s"Greta Lindqvist had her largest team on work ${t.workId}.",
      Vector(evT),
      a("PUBLICATION", Vector.empty, window = None, workId = Some(t.workId))
    )
    assertEquals(
      verify(teamClaim, team.bundle).status,
      Verified,
      verify(teamClaim, team.bundle).reasons.toString
    )
  }

  test("O1: a descriptive claim keeps its coverage (cited facts and resolved researchers)") {
    val r = run("What topics does Alice Marlowe work on?")
    val descriptive = r.verdicts.filter(_.checks.isEmpty)
    assert(descriptive.nonEmpty, r.verdicts.toString)
    assert(descriptive.forall(_.status == PartiallySupported), descriptive.map(_.reasons).toString)
    val sem = r.bundle.semanticContext.head.evidenceId
    val named = verify(
      c("Alice Marlowe works on topics described in the cited document.", Vector(sem)),
      r.bundle
    )
    assertEquals(named.status, PartiallySupported, named.reasons.toString)
  }
}
