package scholarchain.rag.workflow

import scholarchain.core.model.{CollaborationMetric, EvidenceBundle, TimeWindow, VerificationStatus}

/**
 * Third-review findings F1, F2 and F3 (claim-text-v1, claim-verification-v1):
 *   - F1: "once", "thrice", the tens words and compounds are numbers, and a text that names the
 *     measure of its count assertion must state the verified value as a count (the backstop);
 *   - F2: superlative, ordinal and comparative wording implies a rank, which needs a backed
 *     RANK_POSITION with that rank;
 *   - F3: a single year next to a windowed assertion must fit the window ("since <start>", "until
 *     <end>", "in <y>" for a y-y window), and a publication's year needs its PUBLICATION assertion.
 */
class CountRankYearSuite extends munit.FunSuite {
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
      workId: Option[String] = None
  ) = SynthAssertion(kind, ids, metric, window, value, rank, None, workId, None)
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

  private lazy val pathRun =
    run("What is the shortest path between Bruno Okafor and Esther Nakamura?")
  private lazy val pathBundle = pathRun.bundle
  private def bruno = id("bruno")
  private lazy val brunoMetric = evOf(pathBundle) { case m: MetricFact => m.researcherId == bruno }
  private lazy val edgeAB = evOf(pathBundle) { case e: EdgeFact =>
    e.endpoints == Set(id("alice"), bruno)
  }
  private lazy val pubW1001 = evOf(pathBundle) { case p: PublicationFact =>
    p.workId == "openalex:W1001"
  }
  private def brunoOne =
    a("METRIC_VALUE", Vector(bruno), Some(CM.DistinctCoauthorCount), value = Some(1))

  // ---- F1: number words --------------------------------------------------------------------------

  test("F1: once, thrice, tens words and compounds are single numbers") {
    def nums(t: String) = ClaimText.numbers(t).map(n => (n.value, n.role))
    import NumberRole.*
    assertEquals(nums("has thirty distinct coauthors"), Vector((30.0, Count)))
    assertEquals(nums("has thirty-one distinct coauthors"), Vector((31.0, Count)))
    assertEquals(nums("has forty two distinct coauthors"), Vector((42.0, Count)))
    assertEquals(nums("has ninety‑nine distinct coauthors"), Vector((99.0, Count)))
    assertEquals(nums("has twenty-one distinct coauthors"), Vector((21.0, Count)))
    assertEquals(nums("has fifty distinct coauthors"), Vector((50.0, Count)))
    assertEquals(nums("coauthored only once"), Vector((1.0, Count)))
    assertEquals(nums("coauthored thrice"), Vector((3.0, Count)))
    assertEquals(nums("has zero coauthors in other communities"), Vector((0.0, Count)))
    assertEquals(nums("ranks twenty-first by breadth"), Vector((21.0, Rank)))
    assertEquals(nums("ranks thirty"), Vector((30.0, Rank)))
    // A compound's unit is never read again, so "thirty-one of" is 31, not an excluded "one of".
    assertEquals(nums("thirty-one of the coauthors"), Vector((31.0, Count)))
    // The documented exclusion list still applies to a word on its own.
    assertEquals(nums("one of the coauthors"), Vector.empty)
    assertEquals(nums("in a single year"), Vector.empty)
  }

  test("F1: the reviewer's inputs, thirty and thirty-one distinct coauthors with value 1") {
    Vector("thirty" -> 30, "thirty-one" -> 31, "Thirty One" -> 31).foreach { case (w, n) =>
      val v = verify(
        c(s"Bruno Okafor has $w distinct coauthors in 2015-2026.", Vector(brunoMetric), brunoOne),
        pathBundle
      )
      assertEquals(v.status, Unsupported, s"$w: ${v.reasons}")
      assert(v.reasons.exists(_.contains(s"$n (as a count)")), s"$w: ${v.reasons}")
      assert(
        !v.reasons.exists(r => "(?<![0-9])1 \\(as a count\\)".r.findFirstIn(r).isDefined),
        s"$w: ${v.reasons}"
      )
    }
    // The honest form stays VERIFIED.
    assertEquals(
      verify(
        c("Bruno Okafor has 1 distinct coauthor in 2015-2026.", Vector(brunoMetric), brunoOne),
        pathBundle
      ).status,
      Verified
    )
  }

  test("F1: the reviewer's input, coauthored only once with a null edge value") {
    val coauthors = run("Who are the coauthors of Carmen Diaz?")
    val b = coauthors.bundle
    val facts = EvidenceBuilder.facts(b)
    // The degree-complete in-window endpoint record an exact joint count cites (R2-2).
    def proofOf(e: EdgeFact): Vector[String] = facts.toVector.collect {
      case (k, m: MetricFact)
          if e.endpoints.contains(m.researcherId) && m.window == W && m.degreeMeasuresComplete =>
        k
    }.sorted.take(1)
    val (ev, e) = facts.toVector.sortBy(_._1).collectFirst {
      case (k, e: EdgeFact)
          if e.jointPublicationCount != 1 && e.window == W && proofOf(e).nonEmpty => (k, e)
    }.getOrElse(fail("precondition: an edge with a joint count other than 1 and its proof"))
    val names = Facts.names(EvidenceBuilder.facts(b).values.toVector)
    val (na, nb) =
      (names.getOrElse(e.researcherA, e.researcherA), names.getOrElse(e.researcherB, e.researcherB))
    val edgeNull = a("COAUTHOR_EDGE", Vector(e.researcherA, e.researcherB))
    val once = c(s"$na and $nb coauthored only once in 2015-2026.", Vector(ev), edgeNull)
    val v = verify(once, b)
    assertEquals(v.status, Unsupported, v.reasons.toString)
    assert(v.reasons.exists(_.contains("1 (as a count)")), v.reasons.toString)
    val thrice = verify(once.copy(text = s"$na and $nb coauthored thrice in 2015-2026."), b)
    assertEquals(thrice.status, Unsupported, thrice.reasons.toString)
    // Without a count the edge claim stays VERIFIED; with the true count stated it is VERIFIED.
    assertEquals(
      verify(once.copy(text = s"$na and $nb coauthored in 2015-2026."), b).status,
      Verified
    )
    val k = e.jointPublicationCount
    val honest = c(
      s"$na and $nb share $k joint publications in 2015-2026.",
      Vector(ev),
      edgeNull.copy(value = Some(k.toDouble))
    )
    assertEquals(verify(honest, b).status, PartiallySupported, verify(honest, b).reasons.toString)
    val proven = honest.copy(evidenceIds = ev +: proofOf(e))
    assertEquals(verify(proven, b).status, Verified, verify(proven, b).reasons.toString)
  }

  test("F1 backstop: naming the count measure requires the verified value as a count") {
    // Counts in words the extractor does not read are caught structurally.
    Vector(
      "Bruno Okafor has many distinct coauthors in 2015-2026.",
      "Bruno Okafor has several distinct coauthors in 2015-2026.",
      "Bruno Okafor has a handful of distinct coauthors in 2015-2026.",
      "Bruno Okafor has no distinct coauthors in 2015-2026.",
      "Bruno Okafor's collaboration breadth is broad in 2015-2026.",
      "Bruno Okafor has DISTINCT_COAUTHOR_COUNT in 2015-2026."
    ).foreach { t =>
      val v = verify(c(t, Vector(brunoMetric), brunoOne), pathBundle)
      assertEquals(v.status, Unsupported, s"$t: ${v.reasons}")
      assert(v.reasons.exists(_.contains("does not state its verified value")), v.reasons.toString)
    }
    // Other count-bearing kinds: a component size and a path.
    val m = metric("bruno")
    val comp =
      a("COMPONENT_SIZE", Vector(bruno), value = Some(m.componentSize.toDouble))
    assertEquals(
      verify(
        c("Bruno Okafor is in a large component in 2015-2026.", Vector(brunoMetric), comp),
        pathBundle
      ).status,
      Unsupported
    )
    assertEquals(
      verify(
        c(
          s"Bruno Okafor is in a component of ${m.componentSize} researchers in 2015-2026.",
          Vector(brunoMetric),
          comp
        ),
        pathBundle
      ).status,
      Verified
    )
    // A text that names no count measure needs no number.
    assertEquals(
      verify(
        c("Bruno Okafor's record covers 2015-2026.", Vector(brunoMetric), brunoOne),
        pathBundle
      )
        .status,
      Verified
    )
  }

  // ---- F2: superlatives and implied ranks --------------------------------------------------------

  test("F2: superlative, ordinal and comparative wording implies a rank") {
    def ranks(t: String) = ClaimText.impliedRanks(t).map(_.rank)
    Vector(
      "X has the most distinct coauthors" -> Vector(Some(1)),
      "X has the highest weighted degree" -> Vector(Some(1)),
      "X is the top collaborator" -> Vector(Some(1)),
      "X is the top-ranked researcher" -> Vector(Some(1)),
      "X is the leading collaborator" -> Vector(Some(1)),
      "X has more distinct coauthors than anyone else" -> Vector(Some(1)),
      "X has more coauthors than any other researcher" -> Vector(Some(1)),
      "no one has more distinct coauthors than X" -> Vector(Some(1)),
      "X is the number one collaborator" -> Vector(Some(1)),
      "X has the largest number of coauthors" -> Vector(Some(1)),
      "X is the most prolific author" -> Vector(Some(1)),
      "X has the most influence on the graph" -> Vector(Some(1)),
      "X tops the list" -> Vector(Some(1)),
      "X heads the ranking" -> Vector(Some(1)),
      "X leads the field" -> Vector(Some(1)),
      "X's collaboration breadth is unrivalled" -> Vector(Some(1)),
      "X is second by distinct coauthors" -> Vector(Some(2)),
      "X has the second-most distinct coauthors" -> Vector(Some(2)),
      "X has the second highest bridge score" -> Vector(Some(2)),
      "X has the 3rd-largest weighted degree" -> Vector(Some(3)),
      "X comes third" -> Vector(Some(3)),
      "X is the runner-up" -> Vector(Some(2)),
      "X ranks first by breadth" -> Vector(Some(1)),
      "X has the fewest coauthors" -> Vector(None),
      "X has the lowest bridge score" -> Vector(None),
      "X is in the top 3" -> Vector(None),
      "X has more distinct coauthors than Bruno Okafor" -> Vector(None),
      "X outranks Bruno Okafor" -> Vector(None)
    ).foreach { case (t, want) => assertEquals(ranks(t), want, t) }
    // Not ranking wording.
    Vector(
      "X had its largest team on work openalex:W1001 from 2019.",
      "The shortest path has 3 hops in 2015-2026.",
      "X had at most 4 coauthors on one paper",
      "X had at the most 4 coauthors on one paper",
      "X leads a quantum computing group",
      "X has one or more papers",
      "Their most recent joint publication",
      "They first collaborated in 2016",
      "X is best known for surface codes",
      "the path leading to Esther Nakamura",
      "X was first author on the paper",
      "Descriptive context on the research themes is in the cited document."
    ).foreach(t => assertEquals(ranks(t), Vector.empty, t))
    // Ranking wording is the Rank measure.
    assert(ClaimText.measures("X has the most distinct coauthors").contains(ClaimText.Measure.Rank))
  }

  private lazy val rankingRun = run("Who has the most distinct coauthors between 2015 and 2026?")
  private def ranked(k: Int): (String, String, Double) = {
    val b = rankingRun.bundle
    EvidenceBuilder.facts(b).collectFirst {
      case (ev, m: MetricFact) if m.window == W && m.rankOf(CM.DistinctCoauthorCount).contains(k) =>
        (ev, m.researcherId, m.value(CM.DistinctCoauthorCount).get)
    }.getOrElse(fail(s"precondition: a researcher ranked $k"))
  }
  private def rankPair(rid: String, k: Int, v: Double) = Vector(
    a("RANK_POSITION", Vector(rid), Some(CM.DistinctCoauthorCount), rank = Some(k)),
    a("METRIC_VALUE", Vector(rid), Some(CM.DistinctCoauthorCount), value = Some(v))
  )
  private def mvOnly(rid: String, v: Double) =
    a("METRIC_VALUE", Vector(rid), Some(CM.DistinctCoauthorCount), value = Some(v))

  test("F2: the reviewer's inputs, a false superlative for a rank-2 researcher") {
    val b = rankingRun.bundle
    val (ev, rid, v) = ranked(2)
    val name = Facts.names(EvidenceBuilder.facts(b).values.toVector).getOrElse(rid, rid)
    def st(t: String, as: Vector[SynthAssertion]) =
      verify(SynthClaim("claim-1", t, Vector(ev), as), b)
    val inputs = Vector(
      // The reviewer's literal inputs (true value, no RANK_POSITION).
      s"$name has the most distinct coauthors in 2015-2026." -> Vector(mvOnly(rid, v)),
      s"$name is second by distinct coauthors in 2015-2026." -> Vector(mvOnly(rid, v)),
      s"$name is the top collaborator in 2015-2026." -> Vector(mvOnly(rid, v)),
      // The same with the value stated, so only the implied rank is wrong.
      s"$name has the most distinct coauthors, ${show(v)}, in 2015-2026." -> Vector(mvOnly(rid, v)),
      s"$name is the top collaborator with ${show(v)} distinct coauthors in 2015-2026." ->
        Vector(mvOnly(rid, v)),
      // With the true RANK_POSITION (2): the Rank measure is stated, but rank 1 is implied.
      s"$name has the most distinct coauthors, ${show(v)}, in 2015-2026." -> rankPair(rid, 2, v),
      s"$name has more distinct coauthors than anyone, ${show(v)}, in 2015-2026." ->
        rankPair(rid, 2, v),
      s"$name has the fewest distinct coauthors, ${show(v)}, in 2015-2026." -> rankPair(rid, 2, v)
    )
    inputs.foreach { case (t, as) =>
      val r = st(t, as)
      assertEquals(r.status, Unsupported, s"$t: ${r.reasons}")
      if (as.exists(_.kind == AssertionKinds.RankPosition))
        assert(r.reasons.exists(_.contains("implies a rank")), s"$t: ${r.reasons}")
    }
    // A rank-1 researcher described as second is not VERIFIED either.
    val (ev1, rid1, v1) = ranked(1)
    val n1 = Facts.names(EvidenceBuilder.facts(b).values.toVector).getOrElse(rid1, rid1)
    val second = verify(
      SynthClaim(
        "claim-1",
        s"$n1 is second by distinct coauthors with ${show(v1)} in 2015-2026.",
        Vector(ev1),
        rankPair(rid1, 1, v1)
      ),
      b
    )
    assertEquals(second.status, Unsupported, second.reasons.toString)
    assert(second.reasons.exists(_.contains("rank 2")), second.reasons.toString)
    // The honest ordinal for the rank-2 researcher is VERIFIED.
    val honest2 = st(
      s"$name is second by distinct coauthors with ${show(v)} in 2015-2026.",
      rankPair(rid, 2, v)
    )
    assertEquals(honest2.status, Verified, honest2.reasons.toString)
  }

  test("F2: the honest path, a rank-1 researcher with RANK_POSITION rank 1 is VERIFIED") {
    val b = rankingRun.bundle
    val (ev, rid, v) = ranked(1)
    val name = Facts.names(EvidenceBuilder.facts(b).values.toVector).getOrElse(rid, rid)
    Vector(
      s"$name has the most distinct coauthors, ${show(v)}, in 2015-2026.",
      s"$name is the top collaborator with ${show(v)} distinct coauthors in 2015-2026.",
      s"$name has more distinct coauthors than anyone else, ${show(v)}, in 2015-2026.",
      s"$name ranks first by distinct coauthors with ${show(v)} in 2015-2026."
    ).foreach { t =>
      val r = verify(SynthClaim("claim-1", t, Vector(ev), rankPair(rid, 1, v)), b)
      assertEquals(r.status, Verified, s"$t: ${r.reasons}")
    }
  }

  // ---- F3: a single year against the assertion window --------------------------------------------

  test("F3: the reviewer's input, 1 distinct coauthor in 2026 for a 2015-2026 window") {
    val v = verify(
      c("Bruno Okafor had 1 distinct coauthor in 2026.", Vector(brunoMetric), brunoOne),
      pathBundle
    )
    assertEquals(v.status, Unsupported, v.reasons.toString)
    assert(v.reasons.exists(_.contains("2026 (as a year)")), v.reasons.toString)
    Vector(
      "Bruno Okafor had 1 distinct coauthor in 2015.",
      "Bruno Okafor had 1 distinct coauthor during 2020.",
      "Bruno Okafor has had 1 distinct coauthor since 2020.",
      "Bruno Okafor has had 1 distinct coauthor since 2026.",
      "Bruno Okafor had 1 distinct coauthor until 2015.",
      "Bruno Okafor had 1 distinct coauthor after 2015.",
      "Bruno Okafor had 1 distinct coauthor before 2026.",
      "Bruno Okafor (2019) had 1 distinct coauthor."
    ).foreach { t =>
      assertEquals(verify(c(t, Vector(brunoMetric), brunoOne), pathBundle).status, Unsupported, t)
    }
    // The accepted single-year forms.
    Vector(
      "Since 2015, Bruno Okafor has had 1 distinct coauthor.",
      "From 2015, Bruno Okafor has had 1 distinct coauthor.",
      "Bruno Okafor had 1 distinct coauthor until 2026.",
      "Bruno Okafor had 1 distinct coauthor through 2026.",
      "Bruno Okafor had 1 distinct coauthor from 2015 to 2026."
    ).foreach { t =>
      val r = verify(c(t, Vector(brunoMetric), brunoOne), pathBundle)
      assertEquals(r.status, Verified, s"$t: ${r.reasons}")
    }
  }

  test("F3: the single-year forms, including in <y> for a one-year window") {
    def year(t: String) = ClaimText.numbers(t).find(_.role == NumberRole.Year).get
    assertEquals(year("since 2015").cue, "since")
    assertEquals(year("in 2026").cue, "in")
    assertEquals(year("the paper (2019) has").cue, "(")
    val one = TimeWindow(2026, 2026)
    assert(ClaimVerifier.singleYearAllowed(year("in 2026"), one))
    assert(ClaimVerifier.singleYearAllowed(year("during 2026"), one))
    assert(!ClaimVerifier.singleYearAllowed(year("in 2026"), W))
    assert(!ClaimVerifier.singleYearAllowed(year("in 2025"), one))
    assert(ClaimVerifier.singleYearAllowed(year("since 2015"), W))
    assert(ClaimVerifier.singleYearAllowed(year("from 2015"), W))
    assert(!ClaimVerifier.singleYearAllowed(year("since 2026"), W))
    assert(ClaimVerifier.singleYearAllowed(year("until 2026"), W))
    assert(ClaimVerifier.singleYearAllowed(year("till 2026"), W))
    assert(ClaimVerifier.singleYearAllowed(year("through 2026"), W))
    assert(!ClaimVerifier.singleYearAllowed(year("until 2015"), W))
    assert(!ClaimVerifier.singleYearAllowed(year("after 2015"), W))
    assert(!ClaimVerifier.singleYearAllowed(year("the paper (2019) has"), W))
  }

  test("F3: a publication's year needs its PUBLICATION assertion") {
    val edgeNull = a("COAUTHOR_EDGE", Vector(id("alice"), bruno))
    val text = "Alice Marlowe and Bruno Okafor coauthored openalex:W1001 in 2019."
    // The cited publication fact alone does not back its year next to a windowed assertion.
    val bare = verify(c(text, Vector(edgeAB, pubW1001), edgeNull), pathBundle)
    assertEquals(bare.status, Unsupported, bare.reasons.toString)
    assert(bare.reasons.exists(_.contains("2019 (as a year)")), bare.reasons.toString)
    val pub = a(
      "PUBLICATION",
      Vector.empty,
      window = None,
      value = Some(2019),
      workId = Some("openalex:W1001")
    )
    val withPub = verify(c(text, Vector(edgeAB, pubW1001), edgeNull, pub), pathBundle)
    assertEquals(withPub.status, Verified, withPub.reasons.toString)
    // A PUBLICATION assertion without a year does not back a stated year either.
    val noYear = verify(
      c("Work openalex:W1001 appeared in 2019.", Vector(pubW1001), pub.copy(value = None)),
      pathBundle
    )
    assertEquals(noYear.status, Unsupported, noYear.reasons.toString)
  }
}
