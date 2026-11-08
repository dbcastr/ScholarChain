package scholarchain.rag.workflow

import scholarchain.core.model.{
  CollaborationMetric, EvidenceBundle, ModelAttemptOutcome, TimeWindow, VerificationStatus
}

/**
 * Final-review follow-ups FU-1 and FU-2 (claim-shape-v1 subject rules, claim-verification-v1):
 *   - FU-1: a single-researcher value or rank (METRIC_VALUE, RANK_POSITION, COMPONENT_SIZE,
 *     COMMUNITY_SIZE, CROSS_COMMUNITY_COAUTHORS, NEIGHBOR_COMMUNITIES) is never combined with a
 *     relational assertion (decode rejects it, the verifier labels it UNSUPPORTED), a claim states
 *     at most one relation and at most one IDENTITY of its subject, and the text must name the
 *     value's researcher. No other assertion or fact can lend the claim another researcher;
 *   - FU-2: a CROSS_COMMUNITY_COAUTHORS or NEIGHBOR_COMMUNITIES community view covers only its
 *     researcher and its cross-community coauthors, never its same-community coauthors.
 */
class SubjectRuleSuite extends munit.FunSuite {
  import WorkflowWorld.*
  import VerificationStatus.*
  import CollaborationMetric as CM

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
  private def nameOf(b: EvidenceBundle, rid: String) =
    Facts.names(EvidenceBuilder.facts(b).values.toVector).getOrElse(rid, rid)

  /** The wire form of a claim (answer-synthesis-output-v1), to drive decode. */
  private def wire(cl: SynthClaim): ujson.Obj = EchoModel.claim(
    cl.text,
    cl.evidenceIds,
    cl.assertions.map(x =>
      EchoModel.assertion(
        x.kind,
        x.researcherIds,
        x.metric.map(_.wire),
        x.window.map(w => ujson.Obj("startYear" -> w.startYear, "endYear" -> w.endYear)),
        x.value,
        x.rank,
        x.path,
        x.workId,
        x.title
      )
    )
  )
  private def decode(cls: SynthClaim*): Either[Vector[String], SynthesisOutput] =
    AnswerSynthesisAgent.decode(
      ujson.Obj(
        "schemaVersion" -> "answer-synthesis-output-v1",
        "abstain" -> false,
        "summary" -> "Collaboration analysis.",
        "claims" -> ujson.Arr.from(cls.zipWithIndex.map { case (cl, i) =>
          val o = wire(cl); o("claimId") = s"claim-${i + 1}"; o
        }),
        "missingEvidence" -> ujson.Arr()
      ),
      10
    )

  private val SubjectError = "single researcher's value or rank"

  // ---- the pair bundle: Alice and Bruno -----------------------------------------------------------

  private lazy val pairRun =
    run("Compare the collaboration breadth of Alice Marlowe and Bruno Okafor between 2015 and 2026")
  private def alice = id("alice")
  private def bruno = id("bruno")
  private lazy val evA =
    evOf(pairRun.bundle) { case m: MetricFact => m.researcherId == alice && m.window == W }
  private lazy val evB =
    evOf(pairRun.bundle) { case m: MetricFact => m.researcherId == bruno && m.window == W }
  private def vA = metric("alice").distinctCoauthorCount.toDouble
  private def mvA =
    a("METRIC_VALUE", Vector(alice), Some(CM.DistinctCoauthorCount), value = Some(vA))

  /** The true community relation of Alice and Bruno, and its wording. */
  private def communityPair: (SynthAssertion, String) = {
    val same = metric("alice").communityId == metric("bruno").communityId
    (
      a(if (same) "SAME_COMMUNITY" else "DIFFERENT_COMMUNITY", Vector(alice, bruno)),
      if (same) "the same" else "different"
    )
  }

  /** The reviewer's FU-1 input: Alice's value credited to Bruno through a true pair assertion. */
  private def reviewerInput1 = c(
    s"Bruno Okafor has ${show(vA)} distinct coauthors in 2015-2026.",
    Vector(evA, evB),
    mvA,
    communityPair._1
  )

  test(
    "FU-1: the reviewer's input, METRIC_VALUE(alice) with SAME/DIFFERENT_COMMUNITY(alice, bruno)"
  ) {
    // Decode rejects it (so the model is retried and the synthesis then fails closed).
    val d = decode(reviewerInput1)
    assert(d.isLeft, d.toString)
    assert(d.left.toOption.get.exists(_.contains(SubjectError)), d.toString)
    // The verifier labels it UNSUPPORTED on three independent grounds: the shape, Bruno is not
    // the value's researcher, and Alice (whose value it is) is not named.
    val v = verify(reviewerInput1, pairRun.bundle)
    assertEquals(v.status, Unsupported, v.reasons.toString)
    assert(v.reasons.exists(r => r.contains("malformed claim") && r.contains(SubjectError)))
    assert(v.reasons.exists(_.contains("names researchers outside its evidence")), v.reasons)
    assert(v.reasons.exists(_.contains("does not name the researcher")), v.reasons)
    // By ID and by surname, too.
    Vector(
      s"$bruno has ${show(vA)} distinct coauthors in 2015-2026.",
      s"Okafor has ${show(vA)} distinct coauthors in 2015-2026."
    ).foreach { t =>
      val r = verify(reviewerInput1.copy(text = t), pairRun.bundle)
      assertEquals(r.status, Unsupported, s"$t: ${r.reasons}")
    }
    // Defense in depth: with the shape rule bypassed, the subject coverage alone still refuses
    // to credit Alice's value to Bruno (only Alice's own value claim, VERIFIED below, passes).
    val namesBoth = verify(
      reviewerInput1.copy(text =
        s"Alice Marlowe, like Bruno Okafor, has ${show(vA)} distinct coauthors in 2015-2026."
      ),
      pairRun.bundle
    )
    assertEquals(namesBoth.status, Unsupported, namesBoth.reasons.toString)
    assert(namesBoth.reasons.exists(_.contains("names researchers outside its evidence")))
  }

  test("FU-1: the reviewer's input from the model is retried and then fails closed") {
    val bad = reviewerInput1
    val model = new EchoModel((_, _, _) => Vector(wire(bad)))
    val built = WorkflowHarness.build(model)
    val r = built.workflow.run(
      WorkflowHarness.queryId(),
      "Compare the collaboration breadth of Alice Marlowe and Bruno Okafor between 2015 and 2026",
      WorkflowHarness.Principal
    ).fold(e => fail(e.toString), identity)
    assert(r.answer.abstained, r.answer.toString)
    assertEquals(r.answer.claims, Vector.empty)
    assert(r.answer.summary.contains("Answer synthesis failed closed"), r.answer.summary)
    assert(r.audit.modelAttempts.size > 1, r.audit.modelAttempts.toString)
    assert(r.audit.modelAttempts.forall(_.outcome == ModelAttemptOutcome.InvalidOutput))
  }

  test("FU-1: the same facts split into separate claims are VERIFIED") {
    val (pair, word) = communityPair
    val value =
      c(s"Alice Marlowe has ${show(vA)} distinct coauthors in 2015-2026.", Vector(evA), mvA)
    val relation =
      c(
        s"Alice Marlowe and Bruno Okafor are in $word communities in 2015-2026.",
        Vector(evA, evB),
        pair
      )
    assert(decode(value, relation.copy(claimId = "claim-2")).isRight)
    Vector(value, relation).foreach { cl =>
      val v = verify(cl, pairRun.bundle)
      assertEquals(v.status, Verified, s"${cl.text}: ${v.reasons}")
    }
  }

  // ---- the ranking bundle: the rank variant ------------------------------------------------------

  private lazy val rankingRun = run("Who has the most distinct coauthors between 2015 and 2026?")
  private def ranked(k: Int): (String, String, Double) =
    EvidenceBuilder.facts(rankingRun.bundle).collectFirst {
      case (ev, m: MetricFact) if m.window == W && m.rankOf(CM.DistinctCoauthorCount).contains(k) =>
        (ev, m.researcherId, m.value(CM.DistinctCoauthorCount).get)
    }.getOrElse(fail(s"precondition: a researcher ranked $k"))
  private def componentOf(b: EvidenceBundle, rid: String) =
    EvidenceBuilder.facts(b).values.collectFirst {
      case m: MetricFact if m.researcherId == rid && m.window == W => m.componentId
    }.getOrElse(fail(s"precondition: a record of $rid"))

  test("FU-1: the rank variant, RANK_POSITION(rank-1) with SAME_COMPONENT(rank-1, rank-2)") {
    val b = rankingRun.bundle
    val (ev1, rid1, _) = ranked(1)
    val (ev2, rid2, _) = ranked(2)
    val same = componentOf(b, rid1) == componentOf(b, rid2)
    val compKind = if (same) "SAME_COMPONENT" else "DIFFERENT_COMPONENT"
    val rank1 = a("RANK_POSITION", Vector(rid1), Some(CM.DistinctCoauthorCount), rank = Some(1))
    val bad = c(
      s"${nameOf(b, rid2)} has the most distinct coauthors in 2015-2026.",
      Vector(ev1, ev2),
      rank1,
      a(compKind, Vector(rid1, rid2))
    )
    val d = decode(bad)
    assert(d.left.toOption.exists(_.exists(_.contains(SubjectError))), d.toString)
    val v = verify(bad, b)
    assertEquals(v.status, Unsupported, v.reasons.toString)
    assert(v.reasons.exists(_.contains("malformed claim")), v.reasons)
    assert(v.reasons.exists(_.contains("does not name the researcher")), v.reasons)
    // Split: the rank of the rank-1 researcher, and the component relation, each VERIFIED.
    val rankClaim =
      c(s"${nameOf(b, rid1)} has the most distinct coauthors in 2015-2026.", Vector(ev1), rank1)
    val relClaim = c(
      s"${nameOf(b, rid1)} and ${nameOf(b, rid2)} are in ${
          if (same) "the same component"
          else "different components"
        } in 2015-2026.",
      Vector(ev1, ev2),
      a(compKind, Vector(rid1, rid2))
    )
    assert(decode(rankClaim, relClaim.copy(claimId = "claim-2")).isRight)
    Vector(rankClaim, relClaim).foreach { cl =>
      val r = verify(cl, b)
      assertEquals(r.status, Verified, s"${cl.text}: ${r.reasons}")
    }
  }

  // ---- naming the value's researcher -------------------------------------------------------------

  test("FU-1: a value or rank whose researcher the text does not name is UNSUPPORTED") {
    val b = pairRun.bundle
    Vector(
      s"She has ${show(vA)} distinct coauthors in 2015-2026.",
      s"This researcher has ${show(vA)} distinct coauthors in 2015-2026.",
      s"The first researcher has ${show(vA)} distinct coauthors in 2015-2026."
    ).foreach { t =>
      val r = verify(c(t, Vector(evA), mvA), b)
      assertEquals(r.status, Unsupported, s"$t: ${r.reasons}")
      assert(r.reasons.exists(_.contains("does not name the researcher")), s"$t: ${r.reasons}")
    }
    // Named by full name, by researcher ID, or by an unambiguous single name: VERIFIED.
    Vector(
      s"Alice Marlowe has ${show(vA)} distinct coauthors in 2015-2026.",
      s"$alice has ${show(vA)} distinct coauthors in 2015-2026.",
      s"Marlowe has ${show(vA)} distinct coauthors in 2015-2026."
    ).foreach { t =>
      val r = verify(c(t, Vector(evA), mvA), b)
      assertEquals(r.status, Verified, s"$t: ${r.reasons}")
    }
    // The rank alone, unnamed.
    val rb = rankingRun.bundle
    val (ev1, rid1, _) = ranked(1)
    val rank1 = a("RANK_POSITION", Vector(rid1), Some(CM.DistinctCoauthorCount), rank = Some(1))
    val unnamedRank =
      verify(
        c("The top researcher has the most distinct coauthors in 2015-2026.", Vector(ev1), rank1),
        rb
      )
    assertEquals(unnamedRank.status, Unsupported, unnamedRank.reasons.toString)
    assert(unnamedRank.reasons.exists(_.contains("does not name the researcher")))
  }

  test("FU-1: an ambiguous display name does not name the value's researcher; the ID does") {
    // The graph evidence of two real bundles: the ambiguous "Wei Zhang" question (both candidate
    // identities, so both names) and the ranking (weiB's metric record). Each item keeps its own
    // fact hash, so the verifier reads every fact.
    val ambiguous = run("How many distinct coauthors does Wei Zhang have?").bundle
    val ranking = rankingRun.bundle
    val weiB = id("weiB")
    def merged(identities: Vector[scholarchain.core.model.EvidenceItem]) =
      ranking.copy(graphEvidence = ranking.graphEvidence ++ identities)
    val both = merged(ambiguous.graphEvidence)
    val names = Facts.names(EvidenceBuilder.facts(both).values.toVector)
    assert(
      names.get(id("weiA")).contains("Wei Zhang") && names.get(weiB).contains("Wei Zhang"),
      s"precondition: both Wei Zhangs are named in the bundle: $names"
    )
    val ev = evOf(both) { case m: MetricFact => m.researcherId == weiB && m.window == W }
    val v = metric("weiB").distinctCoauthorCount.toDouble
    val mv = a("METRIC_VALUE", Vector(weiB), Some(CM.DistinctCoauthorCount), value = Some(v))
    val byName = s"Wei Zhang has ${show(v)} distinct coauthors in 2015-2026."
    val bySurname = s"Zhang has ${show(v)} distinct coauthors in 2015-2026."
    Vector(byName, bySurname).foreach { t =>
      val r = verify(c(t, Vector(ev), mv), both)
      assertEquals(r.status, Unsupported, s"$t: ${r.reasons}")
      assert(r.reasons.exists(_.contains("does not name the researcher")), s"$t: ${r.reasons}")
    }
    val byId = verify(
      c(s"Wei Zhang ($weiB) has ${show(v)} distinct coauthors in 2015-2026.", Vector(ev), mv),
      both
    )
    assertEquals(byId.status, Verified, byId.reasons.toString)
    // Control: with only weiB's identity in the bundle, the same name is unambiguous.
    val onlyB = merged(ambiguous.graphEvidence.filter(_.researcherIds == Vector(weiB)))
    Vector(byName, bySurname).foreach { t =>
      val r = verify(c(t, Vector(ev), mv), onlyB)
      assertEquals(r.status, Verified, s"$t: ${r.reasons}")
    }
  }

  // ---- the other subject rules -------------------------------------------------------------------

  private lazy val pathRun =
    run("What is the shortest path between Bruno Okafor and Esther Nakamura?")

  test("FU-1: IDENTITY of another researcher, two IDENTITYs, or two relations are rejected") {
    val b = pathRun.bundle
    val esther = id("esther")
    val carmen = id("carmen")
    val evMB = evOf(b) { case m: MetricFact => m.researcherId == bruno && m.window == W }
    val vB = metric("bruno").distinctCoauthorCount.toDouble
    val mvB = a("METRIC_VALUE", Vector(bruno), Some(CM.DistinctCoauthorCount), value = Some(vB))
    val evIdB = evOf(b) { case i: IdentityFact => i.researcherId == bruno }
    val evIdE = evOf(b) { case i: IdentityFact => i.researcherId == esther }
    val idB = a("IDENTITY", Vector(bruno), window = None)
    val idE = a("IDENTITY", Vector(esther), window = None)
    // A value with the identity of another researcher: that identity would lend Esther the value.
    val viaIdentity = c(
      s"Esther Nakamura has ${show(vB)} distinct coauthors in 2015-2026.",
      Vector(evMB, evIdE),
      mvB,
      idE
    )
    assert(decode(viaIdentity).left.toOption.exists(_.exists(_.contains("IDENTITY"))))
    assertEquals(verify(viaIdentity, b).status, Unsupported)
    // Two identities: the name of one could be given the ID of the other.
    val twoIds = c(s"The name Bruno Okafor resolves to $esther.", Vector(evIdB, evIdE), idB, idE)
    assert(decode(twoIds).left.toOption.exists(_.exists(_.contains("more than one IDENTITY"))))
    assertEquals(verify(twoIds, b).status, Unsupported)
    // Two relations: one lends its pair to the other ("Bruno and Carmen coauthored" from the true
    // edges Alice-Bruno and Alice-Carmen; there is no Bruno-Carmen edge).
    val evAB = evOf(b) { case e: EdgeFact => e.endpoints == Set(alice, bruno) }
    val evAC = evOf(b) { case e: EdgeFact => e.endpoints == Set(alice, carmen) }
    val twoRelations = c(
      "Bruno Okafor and Carmen Diaz coauthored in 2015-2026.",
      Vector(evAB, evAC),
      a("COAUTHOR_EDGE", Vector(alice, bruno)),
      a("COAUTHOR_EDGE", Vector(alice, carmen))
    )
    assert(decode(twoRelations).left.toOption.exists(_.exists(_.contains("2 relations"))))
    val tr = verify(twoRelations, b)
    assertEquals(tr.status, Unsupported, tr.reasons.toString)
    assert(tr.reasons.exists(_.contains("malformed claim")), tr.reasons)
    // Allowed: the identity of the value's own researcher, or of a relation's endpoint.
    val ownIdentity = c(
      s"Bruno Okafor has ${show(vB)} distinct coauthors in 2015-2026.",
      Vector(evMB, evIdB),
      mvB,
      idB
    )
    assert(decode(ownIdentity).isRight)
    assertEquals(verify(ownIdentity, b).status, Verified, verify(ownIdentity, b).reasons.toString)
    val edgeIdentity = c(
      "Alice Marlowe and Bruno Okafor coauthored in 2015-2026.",
      Vector(evAB, evIdB),
      a("COAUTHOR_EDGE", Vector(alice, bruno)),
      idB
    )
    assert(decode(edgeIdentity).isRight)
    assertEquals(verify(edgeIdentity, b).status, Verified, verify(edgeIdentity, b).reasons.toString)
  }

  test("FU-1: a publication lends its largest-team researchers only to a claim of its own") {
    val r = run("What is the largest team size Dmitri Volkov has worked in?")
    val facts = EvidenceBuilder.facts(r.bundle)
    val dmitri = id("dmitri")
    val (evPub, pub) = facts.collectFirst {
      case (e, p: PublicationFact) if p.maximumTeamOf.contains(dmitri) => (e, p)
    }.getOrElse(fail("precondition: Dmitri's largest-team work"))
    val other = facts.values.collectFirst {
      case m: MetricFact
          if m.window == W && m.researcherId != dmitri &&
            !pub.maximumTeamOf.contains(m.researcherId) =>
        m
    }.getOrElse(fail("precondition: another researcher's record"))
    val evOther = facts.collectFirst { case (e, m: MetricFact) if m == other => e }.get
    val v = other.value(CM.MaximumCoauthorsOnOnePaper).get
    val mv = a(
      "METRIC_VALUE",
      Vector(other.researcherId),
      Some(CM.MaximumCoauthorsOnOnePaper),
      value = Some(v)
    )
    val pa = a("PUBLICATION", Vector.empty, window = None, workId = Some(pub.workId))
    val on = s"${show(v)} coauthors on one paper in 2015-2026"
    // The value's researcher alone, with the publication: VERIFIED (control).
    val own =
      c(s"${nameOf(r.bundle, other.researcherId)} had at most $on.", Vector(evOther, evPub), mv, pa)
    assertEquals(verify(own, r.bundle).status, Verified, verify(own, r.bundle).reasons.toString)
    // Dmitri, whose largest team the publication is, cannot be named in another researcher's value
    // claim: the publication lends him to nobody but a claim without researcher assertions.
    val lent = own.copy(text =
      s"${nameOf(r.bundle, other.researcherId)}, like Dmitri Volkov on ${pub.workId}, had at most $on."
    )
    val lv = verify(lent, r.bundle)
    assertEquals(lv.status, Unsupported, lv.reasons.toString)
    assert(lv.reasons.exists(_.contains("names researchers outside its evidence")), lv.reasons)
    // The honest largest-team claim (one PUBLICATION, no researcher assertion) stays VERIFIED.
    val team = c(s"Dmitri Volkov had his largest team on work ${pub.workId}.", Vector(evPub), pa)
    assertEquals(verify(team, r.bundle).status, Verified, verify(team, r.bundle).reasons.toString)
    // Two largest-team publications of different researchers lend nobody: one could give its
    // researcher the other's work.
    val (evPub2, pub2) = facts.collectFirst {
      case (e, p: PublicationFact)
          if p.maximumTeamOf.nonEmpty && !p.maximumTeamOf.contains(dmitri) &&
            !pub.maximumTeamOf.exists(p.maximumTeamOf.contains) => (e, p)
    }.getOrElse(fail("precondition: another researcher's largest-team work"))
    val pa2 = a("PUBLICATION", Vector.empty, window = None, workId = Some(pub2.workId))
    val swapped = c(
      s"Dmitri Volkov had his largest team on work ${pub2.workId}.",
      Vector(evPub, evPub2),
      pa,
      pa2
    )
    val sv = verify(swapped, r.bundle)
    assertEquals(sv.status, Unsupported, sv.reasons.toString)
    assert(sv.reasons.exists(_.contains("names researchers outside its evidence")), sv.reasons)
    // An IDENTITY beside a PUBLICATION would lend its researcher another researcher's work.
    val evIdD = evOf(r.bundle) { case i: IdentityFact => i.researcherId == dmitri }
    val viaIdentity = c(
      s"Dmitri Volkov had his largest team on work ${pub2.workId}.",
      Vector(evIdD, evPub2),
      a("IDENTITY", Vector(dmitri), window = None),
      pa2
    )
    assert(decode(viaIdentity).left.toOption.exists(_.exists(_.contains("IDENTITY"))))
    val iv = verify(viaIdentity, r.bundle)
    assertEquals(iv.status, Unsupported, iv.reasons.toString)
    assert(iv.reasons.exists(_.contains("malformed claim")), iv.reasons)
    // A relation with a PUBLICATION: the publication lends its largest-team researchers to no one
    // (the graph evidence of the path bundle plus Dmitri's identity and largest-team work).
    val merged = pathRun.bundle.copy(graphEvidence =
      pathRun.bundle.graphEvidence ++
        r.bundle.graphEvidence.filter(e => Set(evIdD, evPub).contains(e.evidenceId))
    )
    val evAB = evOf(merged) { case e: EdgeFact => e.endpoints == Set(alice, bruno) }
    val relationPub = c(
      s"Alice Marlowe and Bruno Okafor coauthored in 2015-2026, as did Dmitri Volkov on work ${pub.workId}.",
      Vector(evAB, evPub),
      a("COAUTHOR_EDGE", Vector(alice, bruno)),
      pa
    )
    assert(decode(relationPub).isRight)
    val rp = verify(relationPub, merged)
    assertEquals(rp.status, Unsupported, rp.reasons.toString)
    assert(rp.reasons.exists(_.contains("names researchers outside its evidence")), rp.reasons)
    // Control: the relation and its work without Dmitri is VERIFIED.
    val rpOk = verify(
      relationPub.copy(text =
        s"Alice Marlowe and Bruno Okafor coauthored in 2015-2026; see work ${pub.workId}."
      ),
      merged
    )
    assertEquals(rpOk.status, Verified, rpOk.reasons.toString)
  }

  test(
    "FU-1: honest path and edge-count claims naming several researchers are decode-valid and VERIFIED"
  ) {
    // A path naming every node and an edge with its joint count naming both endpoints. The other
    // honest multi-researcher kinds are pinned elsewhere: a community view naming a cross-community
    // coauthor (the FU-2 tests below), the largest-team PUBLICATION naming its researcher (the
    // publication test above), and all four in AttributionSuite "O1: researchers of the facts a
    // check used are covered".
    val b = pathRun.bundle
    val evE = evOf(b) { case e: EdgeFact => e.endpoints == Set(alice, bruno) }
    val edge = EvidenceBuilder.facts(b)(evE).asInstanceOf[EdgeFact]
    val edgeCount = c(
      s"Alice Marlowe and Bruno Okafor share ${edge.jointPublicationCount} joint publications in 2015-2026.",
      // The exact count cites the endpoint record that shows it exact (R2-2).
      Vector(evE, evOf(b) { case m: MetricFact => m.researcherId == bruno && m.window == W }),
      a("COAUTHOR_EDGE", Vector(alice, bruno), value = Some(edge.jointPublicationCount.toDouble))
    )
    assert(decode(edgeCount).isRight)
    assertEquals(verify(edgeCount, b).status, Verified, verify(edgeCount, b).reasons.toString)
    val (evP, p) = EvidenceBuilder.facts(pathRun.bundle).collectFirst { case (e, x: PathFact) =>
      (e, x)
    }.getOrElse(fail("precondition: a path"))
    val pathClaim = c(
      s"The shortest path runs ${p.researcherPath.map(nameOf(pathRun.bundle, _)).mkString(", ")} " +
        s"and has ${p.hops} hops in 2015-2026.",
      Vector(evP),
      a(
        "PATH",
        Vector.empty,
        value = Some(p.hops.toDouble),
        path = Some(p.researcherPath),
        window = Some(p.window)
      )
    )
    assert(decode(pathClaim).isRight)
    assertEquals(
      verify(pathClaim, pathRun.bundle).status,
      Verified,
      verify(pathClaim, pathRun.bundle).reasons.toString
    )
  }

  // ---- FU-2: a community view covers only its cross-community coauthors --------------------------

  private lazy val carmenRun =
    run("Which communities does Carmen Diaz reach through her coauthors?")
  private lazy val carmenView: (String, CommunityViewFact) =
    EvidenceBuilder.facts(carmenRun.bundle).collectFirst {
      case (e, x: CommunityViewFact)
          if x.researcherId == id("carmen") && x.window == W && !x.partial &&
            x.crossCommunityCoauthorIds.nonEmpty && x.sameCommunityCoauthorIds.nonEmpty =>
        (e, x)
    }.getOrElse(fail("precondition: a complete view with same- and cross-community coauthors"))

  test("FU-2: the reviewer's input, a same-community coauthor named as cross-community") {
    val (evV, v) = carmenView
    val b = carmenRun.bundle
    val n = v.crossCommunityCoauthorIds.size
    val cross = a("CROSS_COMMUNITY_COAUTHORS", Vector(id("carmen")), value = Some(n.toDouble))
    def claimNaming(rid: String) = c(
      s"Carmen Diaz has $n examined coauthors in other communities, including ${nameOf(b, rid)}, in 2015-2026.",
      Vector(evV),
      cross
    )
    v.sameCommunityCoauthorIds.foreach { same =>
      val r = verify(claimNaming(same), b)
      assertEquals(r.status, Unsupported, s"${nameOf(b, same)}: ${r.reasons}")
      assert(r.reasons.exists(_.contains("names researchers outside its evidence")), r.reasons)
      // By researcher ID, too.
      val byId = verify(
        claimNaming(same).copy(text =
          s"Carmen Diaz has $n examined coauthors in other communities, including $same, in 2015-2026."
        ),
        b
      )
      assertEquals(byId.status, Unsupported, byId.reasons.toString)
    }
    v.crossCommunityCoauthorIds.foreach { x =>
      val r = verify(claimNaming(x), b)
      assertEquals(r.status, Verified, s"${nameOf(b, x)}: ${r.reasons}")
    }
  }

  test("FU-2: NEIGHBOR_COMMUNITIES covers the view's cross-community coauthors only") {
    val (evV, v) = carmenView
    val b = carmenRun.bundle
    val k = v.neighborCommunities.size
    val nb = a("NEIGHBOR_COMMUNITIES", Vector(id("carmen")), value = Some(k.toDouble))
    def claimNaming(rid: String) = c(
      s"Carmen Diaz reaches $k neighbouring communities through examined coauthors such as ${nameOf(b, rid)} in 2015-2026.",
      Vector(evV),
      nb
    )
    val cr = verify(claimNaming(v.crossCommunityCoauthorIds.head), b)
    assertEquals(cr.status, Verified, cr.reasons.toString)
    val sr = verify(claimNaming(v.sameCommunityCoauthorIds.head), b)
    assertEquals(sr.status, Unsupported, sr.reasons.toString)
  }
}
