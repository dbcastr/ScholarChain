package scholarchain.rag.workflow

import scholarchain.core.model.{CollaborationMetric, TimeWindow, VerificationStatus}

/**
 * Re-review findings N1, N2 and N3 (verifier side): every stated number is bound to the field its
 * assertion's check verified and to the measure it describes; a year is never a count; "one", "two"
 * and "a single" are numbers; a single surname is not a researcher of the evidence.
 */
class NumberBindingSuite extends munit.FunSuite {
  import WorkflowWorld.*
  import VerificationStatus.*
  import CollaborationMetric as CM
  import ClaimText.NumberRole

  private lazy val pathRun: WorkflowResult = WorkflowHarness.build().workflow
    .run(
      "qry-bind-path",
      "What is the shortest path between Bruno Okafor and Esther Nakamura?",
      WorkflowHarness.Principal
    )
    .fold(e => fail(e.toString), identity)
  private lazy val bundle = pathRun.bundle
  private lazy val facts = EvidenceBuilder.facts(bundle)
  private def evOf(p: PartialFunction[Fact, Boolean]): String =
    facts.collectFirst { case (id, f) if p.applyOrElse(f, (_: Fact) => false) => id }.get
  private lazy val brunoMetric = evOf { case m: MetricFact => m.researcherId == id("bruno") }
  private lazy val edgeAB = evOf { case e: EdgeFact =>
    e.endpoints == Set(id("alice"), id("bruno"))
  }
  private lazy val pubW1001 = evOf { case p: PublicationFact => p.workId == "openalex:W1001" }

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
  private def verify(cl: SynthClaim, b: scholarchain.core.model.EvidenceBundle = bundle) =
    ClaimVerifier.verify(b, Vector(cl)).head
  private def bruno = id("bruno")
  private def brunoOne = a(
    "METRIC_VALUE",
    Vector(bruno),
    Some(CM.DistinctCoauthorCount),
    value =
      Some(1)
  )

  /** The answer-synthesis-output-v1 JSON of one claim, as a model would return it. */
  private def output(cl: SynthClaim): ujson.Value = {
    def o[A](x: Option[A])(f: A => ujson.Value): ujson.Value = x.map(f).getOrElse(ujson.Null)
    ujson.Obj(
      "schemaVersion" -> "answer-synthesis-output-v1",
      "abstain" -> false,
      "summary" -> "s",
      "claims" -> ujson.Arr(ujson.Obj(
        "claimId" -> cl.claimId,
        "text" -> cl.text,
        "evidenceIds" -> ujson.Arr.from(cl.evidenceIds.map(ujson.Str(_))),
        "assertions" -> ujson.Arr.from(cl.assertions.map(x =>
          ujson.Obj(
            "kind" -> x.kind,
            "researcherIds" -> ujson.Arr.from(x.researcherIds.map(ujson.Str(_))),
            "metric" -> o(x.metric)(m => ujson.Str(m.wire)),
            "window" ->
              o(x.window)(w => ujson.Obj("startYear" -> w.startYear, "endYear" -> w.endYear)),
            "value" -> o(x.value)(ujson.Num(_)),
            "rank" -> o(x.rank)(r => ujson.Num(r.toDouble)),
            "path" -> o(x.path)(p => ujson.Arr.from(p.map(ujson.Str(_)))),
            "workId" -> o(x.workId)(ujson.Str(_)),
            "title" -> o(x.title)(ujson.Str(_))
          )
        ))
      )),
      "missingEvidence" -> ujson.Arr()
    )
  }
  private def decodeErrors(cl: SynthClaim): Vector[String] = {
    val v = output(cl)
    assertEquals(
      JsonSchemaSubset.validate(Prompts.AnswerSynthesisOutputSchema, v),
      Vector.empty,
      "precondition: the output is schema-valid, so only decode can reject it"
    )
    AnswerSynthesisAgent.decode(v, 20).left.getOrElse(Vector.empty)
  }

  // ---- N1 input 1: a field the kind's check never reads ------------------------------------------

  test("N1 input 1: an unchecked rank or value field never backs a number; decode rejects it") {
    // METRIC_VALUE checks only `value` (1); rank = 7 was pooled into the allowed numbers before.
    val rankAsValue = c(
      "Bruno Okafor has 7 distinct coauthors in 2015-2026.",
      Vector(brunoMetric),
      brunoOne.copy(rank = Some(7))
    )
    // In answer-synthesis-output-v2 a METRIC_VALUE rank is the compact form of the RANK_POSITION
    // of the same researcher, metric and window, so decode expands it instead of rejecting it. The
    // rank is then checked like any RANK_POSITION (Bruno holds no rank 7), and 7 never becomes a
    // count: the decoded claim is not VERIFIED or PARTIALLY_SUPPORTED.
    assertEquals(decodeErrors(rankAsValue), Vector.empty)
    val decoded = AnswerSynthesisAgent.decode(output(rankAsValue), 20)
      .fold(e => fail(e.toString), _.claims.head)
    assertEquals(decoded.assertions.map(_.kind), Vector("METRIC_VALUE", "RANK_POSITION"))
    assertEquals(decoded.assertions.map(_.rank), Vector(None, Some(7)))
    assertEquals(decoded.assertions.map(_.value), Vector(Some(1.0), None))
    val dv = verify(decoded)
    assert(dv.status != Verified && dv.status != PartiallySupported, dv.reasons.toString)
    // A hand-built claim that keeps the rank on the METRIC_VALUE is refused by the verifier itself.
    val v = verify(rankAsValue)
    assertEquals(v.status, Unsupported, v.reasons.toString)
    assert(!v.allowedNumbers.contains(7.0), v.allowedNumbers.toString)
    // Dropping the field does not help: 7 is not the checked value.
    assertEquals(verify(rankAsValue.copy(assertions = Vector(brunoOne))).status, Unsupported)

    // RANK_POSITION checks only `rank`; an extra value = 99 is rejected the same way.
    val valueOnRank = c(
      "Bruno Okafor ranks first with 99 distinct coauthors in 2015-2026.",
      Vector(brunoMetric),
      a(
        "RANK_POSITION",
        Vector(bruno),
        Some(CM.DistinctCoauthorCount),
        rank = Some(1),
        value =
          Some(99)
      )
    )
    assert(decodeErrors(valueOnRank).exists(_.contains("RANK_POSITION does not use value")))
    assertEquals(verify(valueOnRank).status, Unsupported)

    // Every unused field of every kind is rejected.
    val unused = Vector(
      a("IDENTITY", Vector(bruno), window = Some(W)),
      a("PUBLICATION", Vector.empty, window = Some(W), workId = Some("openalex:W1001")),
      a("PUBLICATION", Vector(bruno), window = None, workId = Some("openalex:W1001")),
      a("COAUTHOR_EDGE", Vector(id("alice"), bruno), metric = Some(CM.PublicationCount)),
      a("COAUTHOR_EDGE", Vector(id("alice"), bruno), rank = Some(1)),
      a("SAME_COMPONENT", Vector(id("alice"), bruno), value = Some(3)),
      a("COMPONENT_SIZE", Vector(bruno), value = Some(7), rank = Some(2)),
      SynthAssertion(
        "PATH",
        Vector(bruno),
        None,
        Some(W),
        None,
        None,
        Some(Vector(bruno, id("alice"))),
        None,
        None
      )
    )
    unused.foreach { x =>
      assert(AnswerSynthesisAgent.requirements(x).exists(_.contains("must be")), x.toString)
    }
    // The verifier itself refuses a malformed claim (defense in depth): an IDENTITY assertion
    // carrying a window would otherwise let the text state that window.
    val identityEv = evOf { case i: IdentityFact => i.researcherId == bruno }
    val idWithWindow = c(
      s"The name Bruno Okafor resolves to $bruno in 2015-2026.",
      Vector(identityEv),
      a("IDENTITY", Vector(bruno), window = Some(W))
    )
    val iv = verify(idWithWindow)
    assertEquals(iv.status, Unsupported, iv.reasons.toString)
    assert(iv.reasons.exists(_.contains("malformed claim")), iv.reasons.toString)
    assertEquals(
      verify(c(
        s"The name Bruno Okafor resolves to $bruno.",
        Vector(identityEv),
        a("IDENTITY", Vector(bruno), window = None)
      )).status,
      Verified
    )
  }

  test("N1 input 1, decode-valid form: a rank stated as a count is not VERIFIED") {
    val ranking = WorkflowHarness.build().workflow
      .run(
        "qry-bind-rank",
        "Who has the most distinct coauthors between 2015 and 2026?",
        WorkflowHarness.Principal
      )
      .fold(e => fail(e.toString), identity)
    val rf = EvidenceBuilder.facts(ranking.bundle)
    val (ev, m, k) = rf.toVector.collectFirst(Function.unlift { (e: (String, Fact)) =>
      e._2 match {
        case m: MetricFact =>
          m.rankOf(CM.DistinctCoauthorCount).filter(k =>
            !m.value(CM.DistinctCoauthorCount).contains(k.toDouble)
          ).map(k => (e._1, m, k))
        case _ => None
      }
    }).getOrElse(fail("precondition: a ranked record whose rank differs from its value"))
    val v = m.value(CM.DistinctCoauthorCount).get
    val rid = m.researcherId
    val pair = Vector(
      a("RANK_POSITION", Vector(rid), Some(CM.DistinctCoauthorCount), rank = Some(k)),
      a("METRIC_VALUE", Vector(rid), Some(CM.DistinctCoauthorCount), value = Some(v))
    )
    def show(d: Double) = if (d == math.rint(d)) d.toLong.toString else d.toString
    val honest =
      c(s"$rid ranks $k by distinct coauthors with ${show(v)} in 2015-2026.", Vector(ev), pair*)
    assertEquals(
      verify(honest, ranking.bundle).status,
      Verified,
      verify(honest, ranking.bundle).reasons.toString
    )
    val rankAsCount = c(s"$rid has $k distinct coauthors in 2015-2026.", Vector(ev), pair*)
    val r1 = verify(rankAsCount, ranking.bundle)
    assertEquals(r1.status, Unsupported, r1.reasons.toString)
    assert(r1.reasons.exists(_.contains(s"$k (as a count)")), r1.reasons.toString)
    val swapped =
      c(s"$rid ranks ${show(v)} by distinct coauthors with $k in 2015-2026.", Vector(ev), pair*)
    assertEquals(verify(swapped, ranking.bundle).status, Unsupported)
    // The rank and its value must state one measure: a rank of another metric is rejected.
    val mixed = Vector(
      a("RANK_POSITION", Vector(rid), Some(CM.PublicationCount), rank = Some(k)),
      a("METRIC_VALUE", Vector(rid), Some(CM.DistinctCoauthorCount), value = Some(v))
    )
    assert(AnswerSynthesisAgent.claimShape(mixed).exists(_.contains("same researcher, metric")))
  }

  // ---- N1 input 2: swapped measures within one claim ---------------------------------------------

  test("N1 input 2: two counts in one claim are rejected; counts bind to their measure") {
    val m = metric("bruno")
    val values = Vector(
      CM.PublicationCount -> m.publicationCount.toDouble,
      CM.DistinctCoauthorCount -> m.distinctCoauthorCount.toDouble,
      CM.TotalCoauthorOccurrences -> m.totalCoauthorOccurrences.toDouble,
      CM.MaximumCoauthorsOnOnePaper -> m.maximumCoauthorsOnOnePaper.toDouble
    )
    val (m1, v1) = values(0)
    val (m2, v2) = values.drop(1).find(_._2 != v1).getOrElse(fail("precondition: two values"))
    def mv(metric: CM, v: Double) =
      a("METRIC_VALUE", Vector(bruno), Some(metric), value = Some(v))
    def show(d: Double) = d.toLong.toString
    val words = Map(
      CM.PublicationCount -> "publications",
      CM.DistinctCoauthorCount -> "distinct coauthors",
      CM.TotalCoauthorOccurrences -> "coauthor occurrences",
      CM.MaximumCoauthorsOnOnePaper -> "coauthors on one paper at most"
    )
    // The reviewer's input: the two values swapped between their measures.
    val swapped = c(
      s"Bruno Okafor has ${show(v2)} ${words(m1)} and ${show(v1)} ${words(m2)} in 2015-2026.",
      Vector(brunoMetric),
      mv(m1, v1),
      mv(m2, v2)
    )
    assert(
      decodeErrors(swapped).exists(_.contains("at most one count")),
      decodeErrors(swapped).toString
    )
    assertEquals(verify(swapped).status, Unsupported)
    // Not swapped is still one claim with two counts: it must be split.
    val pooled = swapped.copy(text =
      s"Bruno Okafor has ${show(v1)} ${words(m1)} and ${show(v2)} ${words(m2)} in 2015-2026."
    )
    assertEquals(verify(pooled).status, Unsupported)
    // Split, each claim is VERIFIED.
    Vector(m1 -> v1, m2 -> v2).foreach { case (metric, v) =>
      val one = c(
        s"Bruno Okafor has ${show(v)} ${words(metric)} in 2015-2026.",
        Vector(brunoMetric),
        mv(metric, v)
      )
      assertEquals(verify(one).status, Verified, s"$metric: ${verify(one).reasons}")
    }
    // A count must name its own measure, not a generic word of another measure.
    val tco = m.totalCoauthorOccurrences.toDouble
    val generic = c(
      s"Bruno Okafor has ${show(tco)} coauthors in 2015-2026.",
      Vector(brunoMetric),
      mv(CM.TotalCoauthorOccurrences, tco)
    )
    val g = verify(generic)
    assertEquals(g.status, Unsupported, g.reasons.toString)
    assert(g.reasons.exists(_.contains("without binding it")), g.reasons.toString)
  }

  // ---- N1 input 3: a year as a count -------------------------------------------------------------

  test("N1 input 3: a window year never backs a count") {
    val v = verify(c(
      "Bruno Okafor has 2015 distinct coauthors in 2015-2026.",
      Vector(brunoMetric),
      brunoOne
    ))
    assertEquals(v.status, Unsupported, v.reasons.toString)
    assert(v.reasons.exists(_.contains("2015 (as a count)")), v.reasons.toString)
    assertEquals(
      verify(c("Bruno Okafor has 2015-2026 distinct coauthors.", Vector(brunoMetric), brunoOne))
        .status,
      Unsupported,
      "a range followed by a count word is two counts"
    )
    assertEquals(
      verify(c(
        "Bruno Okafor has 1 distinct coauthor, up from 2015.",
        Vector(brunoMetric),
        brunoOne
      ))
        .status,
      Unsupported,
      "a change from a number is a count"
    )
    // Still VERIFIED where the text states a window or a year.
    Vector(
      "In 2015-2026 Bruno Okafor has 1 distinct coauthor.",
      "Bruno Okafor has 1 distinct coauthor between 2015 and 2026.",
      "Since 2015, Bruno Okafor has 1 distinct coauthor."
    ).foreach(t =>
      assertEquals(verify(c(t, Vector(brunoMetric), brunoOne)).status, Verified, t)
    )
    // A publication's year is its own year only, never a window bound.
    val pub = a(
      "PUBLICATION",
      Vector.empty,
      window = None,
      value = Some(2019),
      workId =
        Some("openalex:W1001")
    )
    assertEquals(
      verify(c("Work openalex:W1001 appeared in 2019.", Vector(pubW1001), pub)).status,
      Verified
    )
    assertEquals(
      verify(c("Work openalex:W1001 appeared in 2015.", Vector(pubW1001), pub)).status,
      Unsupported
    )
  }

  test("number roles: windows, years, ranks and counts") {
    def roles(t: String) = ClaimText.numbers(t).map(n => (n.value, n.role))
    import NumberRole.*
    assertEquals(roles("in 2015-2026"), Vector((2015.0, WindowBound), (2026.0, WindowBound)))
    assertEquals(roles("has 2015 distinct coauthors"), Vector((2015.0, Count)))
    assertEquals(roles("2015-2026 distinct coauthors"), Vector((2015.0, Count), (2026.0, Count)))
    assertEquals(roles("appeared in 2019."), Vector((2019.0, Year)))
    assertEquals(roles("the paper (2019) has"), Vector((2019.0, Year)))
    assertEquals(roles("in 2019 papers"), Vector((2019.0, Count)))
    assertEquals(roles("up from 2015"), Vector((2015.0, Count)))
    assertEquals(roles("ranks 2 by breadth"), Vector((2.0, Rank)))
    assertEquals(roles("ranked #3"), Vector((3.0, Rank)))
    assertEquals(roles("the 2nd place"), Vector((2.0, Rank)))
    assertEquals(roles("ranks first by breadth"), Vector((1.0, Rank)))
    assertEquals(roles("in first place"), Vector((1.0, Rank)))
    assertEquals(roles("first collaborated in 2016"), Vector((2016.0, Year)))
    assertEquals(roles("in 12 papers"), Vector((12.0, Count)))
  }

  // ---- N2: small number words --------------------------------------------------------------------

  test("N2: one, two and a single are counts, except in the documented fixed phrases") {
    def nums(t: String) = ClaimText.numbers(t).map(n => (n.value, n.role))
    import NumberRole.*
    assertEquals(nums("share two joint publications"), Vector((2.0, Count)))
    assertEquals(nums("share one joint publication"), Vector((1.0, Count)))
    assertEquals(nums("share a single joint publication"), Vector((1.0, Count)))
    assertEquals(nums("collaborated twice"), Vector((2.0, Count)))
    assertEquals(nums("a one-hop path"), Vector((1.0, Count)))
    assertEquals(nums("ranks number one"), Vector((1.0, Rank)))
    Vector(
      "is one of the coauthors",
      "they cite one another",
      "one or more papers",
      "one by one",
      "no one else",
      "any one paper",
      "each one of them",
      "every one of them",
      "the one with",
      "this one",
      "that one",
      "which one",
      "most coauthors on one paper",
      "at one point",
      "the two researchers",
      "these two researchers",
      "those two",
      "most coauthors on a single paper",
      "in a single year"
    ).foreach(t => assertEquals(nums(t), Vector.empty, t))
    assertEquals(
      ClaimText.NumberWordExclusions.map(_._1).toSet,
      Set("one", "two", "single"),
      "the exclusion list is documented and covers only these words"
    )
  }

  test("N2: the reviewer's case, a stated count needs a COAUTHOR_EDGE value") {
    val edgeNull = a("COAUTHOR_EDGE", Vector(id("alice"), bruno))
    val edgeOne = edgeNull.copy(value = Some(1))
    val two = verify(c(
      "Alice Marlowe and Bruno Okafor share two joint publications in 2015-2026.",
      Vector(edgeAB),
      edgeNull
    ))
    assertEquals(two.status, Unsupported, two.reasons.toString)
    assert(two.reasons.exists(_.contains("2 (as a count)")), two.reasons.toString)
    Vector("one", "a single").foreach { w =>
      val t = s"Alice Marlowe and Bruno Okafor share $w joint publication in 2015-2026."
      assertEquals(verify(c(t, Vector(edgeAB), edgeNull)).status, Unsupported, s"$w, null value")
      // An exact joint count cites the endpoint record that shows it exact (R2-2).
      assertEquals(verify(c(t, Vector(edgeAB), edgeOne)).status, PartiallySupported, s"$w, 1")
      assertEquals(
        verify(c(t, Vector(edgeAB, brunoMetric), edgeOne)).status,
        Verified,
        s"$w, value 1"
      )
    }
    assertEquals(
      verify(c(
        "Alice Marlowe and Bruno Okafor share two joint publications in 2015-2026.",
        Vector(edgeAB),
        edgeNull.copy(value = Some(2))
      )).status,
      Conflicting,
      "the edge holds one joint publication"
    )
    // "one of" is no count: the claim without a count stays VERIFIED.
    assertEquals(
      verify(c(
        "Bruno Okafor is one of the coauthors of Alice Marlowe in 2015-2026.",
        Vector(edgeAB),
        edgeNull
      )).status,
      Verified
    )
  }

  // ---- N3: single surnames (verifier side) -------------------------------------------------------

  test("N3: a single surname that is no researcher of the evidence is flagged") {
    val topic = WorkflowHarness.build().workflow
      .run("qry-bind-topic", "Who works on query optimization?", WorkflowHarness.Principal)
      .fold(e => fail(e.toString), identity)
    assert(topic.bundle.resolvedResearcherIds.isEmpty)
    val sem = topic.bundle.semanticContext.head.evidenceId
    Vector(
      "Zhang works on query optimization.",
      "Zhang's work covers query optimization.",
      "The cited abstract says Zhang proposed a cost model."
    ).foreach { t =>
      val v = verify(c(t, Vector(sem)), topic.bundle)
      assertEquals(v.status, Unsupported, t)
      assert(v.reasons.exists(_.contains("single name")), v.reasons.toString)
    }
    // Not flagged: common words, sentence starts without a person predicate, lower-case terms.
    Vector(
      "Query optimization is a theme of the cited document.",
      "Descriptive context on the research themes is in the cited document.",
      "Research on query optimization appears in the cited document."
    ).foreach { t =>
      assertEquals(verify(c(t, Vector(sem)), topic.bundle).status, PartiallySupported, t)
    }
    // A surname of a resolved researcher is covered.
    val profile = bundle.semanticContext.head.evidenceId
    assertEquals(
      verify(c("Okafor works on surface codes.", Vector(profile))).status,
      PartiallySupported
    )
    assertEquals(verify(c("Zhang works on surface codes.", Vector(profile))).status, Unsupported)
  }
}
