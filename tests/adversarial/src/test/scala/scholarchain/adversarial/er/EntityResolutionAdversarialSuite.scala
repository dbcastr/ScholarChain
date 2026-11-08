package scholarchain.adversarial.er

import scholarchain.adversarial.hadoop.Adv
import scholarchain.core.model.{
  AuthorMention, CandidateRef, MatchCandidate, MatchEntityKind, MatchOutcome, Provenance,
  SourceSnapshot, SourceType, WorkRecord
}
import scholarchain.er.features.{F, Features}
import scholarchain.er.input.{ExportInputs, MatchContext}
import scholarchain.er.policy.{PolicyV2, Thresholds}
import scholarchain.er.resolve.{ResolutionResult, Resolver, ResolverSettings}

/**
 * Entity-resolution adversarial cases on the real resolver (er-policy-v2, constrained clustering)
 * over WorkRecords and AuthorMentions produced by the real Hadoop dblp normalizer: common author
 * names, reordered author lists, very large blocking groups, homonym chains, and duplicate or
 * conflicting DOI work records.
 */
class EntityResolutionAdversarialSuite extends munit.FunSuite {

  private val RunId = "run-" + "e" * 64
  private val HadoopRun = Adv.RunId
  // The thresholds of modules/entity-resolution/config/er-local.yaml (and the contract example).
  private val policy = new PolicyV2(Thresholds(0.93, 0.35, 0.65, 0.93))
  private val settings = ResolverSettings(policy, RunId, "2026-11-06T00:00:00Z", None)

  private def article(
      key: String,
      authors: Seq[String],
      title: String,
      year: Int,
      journal: String,
      extra: String = ""
  )
      : String =
    s"""<article key="$key" mdate="2026-01-01">""" +
      authors.map(a => s"<author>$a</author>").mkString +
      s"<title>$title</title><year>$year</year><journal>$journal</journal>$extra</article>"

  private def work(xml: String): WorkRecord = {
    val ws = Adv.validWorks(Adv.dblp(xml))
    assertEquals(ws.size, 1, s"dblp record did not normalize: ${Adv.rejects(Adv.dblp(xml))}")
    ws.head
  }

  private def ref(m: AuthorMention) =
    CandidateRef(m.mentionId, m.source, m.sourceRecordId, m.workId)
  private def wref(w: WorkRecord) = CandidateRef(w.workId, w.source, w.sourceRecordId, w.workId)

  private def candidate(kind: MatchEntityKind, x: CandidateRef, y: CandidateRef): MatchCandidate =
    MatchCandidate.create(
      kind,
      x,
      y,
      Map("blocking.shared" -> 1.0),
      Vector("adv-block"),
      "blocking-v1",
      "match-features-v1",
      Provenance.canonical(
        Vector(SourceSnapshot(SourceType.Dblp, Adv.Snapshot)),
        Vector(x.sourceRecordId, y.sourceRecordId),
        HadoopRun,
        "hadoop.candidates",
        "candidates-v1",
        None
      )
    ).fold(e => throw new IllegalStateException(e), identity)

  /** All pairs of the given mentions as researcher candidates. */
  private def allPairs(ms: Vector[AuthorMention]): Vector[MatchCandidate] =
    for { i <- ms.indices.toVector; j <- (i + 1) until ms.size } yield candidate(
      MatchEntityKind.Researcher,
      ref(ms(i)),
      ref(ms(j))
    )

  private def inputs(works: Vector[WorkRecord], candidates: Vector[MatchCandidate]): ExportInputs =
    ExportInputs(
      HadoopRun,
      candidates,
      works.flatMap(_.authors),
      works,
      Vector.empty,
      Vector.empty,
      Vector.empty,
      Map.empty
    )

  private def researcherOf(r: ResolutionResult): Map[String, String] =
    r.assignments.map(a => a.sourceId -> a.targetId).toMap

  private val surnames = Vector(
    "Abara",
    "Bekele",
    "Castillo",
    "Dubois",
    "Eriksen",
    "Fujita",
    "Gallo",
    "Haddad",
    "Ivanova",
    "Jensen",
    "Kowalski",
    "Larsen",
    "Moreau",
    "Nakamura",
    "Okafor",
    "Petrov",
    "Quinn",
    "Rossi",
    "Sato",
    "Tanaka",
    "Ueda",
    "Varga",
    "Weber",
    "Xavier",
    "Yilmaz",
    "Zhou",
    "Arora",
    "Brandt",
    "Costa",
    "Dimitrov"
  )
  private val topics = Vector(
    "Quantum error correction",
    "Protein folding",
    "Glacier dynamics",
    "Compiler verification",
    "Urban mobility",
    "Soil microbiomes",
    "Auction design",
    "Speech synthesis",
    "Coral reef ecology",
    "Battery chemistry",
    "Medieval manuscripts",
    "Seismic imaging",
    "Crop genomics",
    "Robot grasping",
    "Dark matter halos",
    "Wireless scheduling",
    "Tax policy",
    "Fluid turbulence",
    "Sleep physiology",
    "Graph databases",
    "Volcanic ash",
    "Malaria vaccines",
    "Ocean acoustics",
    "Ancient pottery",
    "Polymer rheology",
    "Exoplanet atmospheres",
    "Child literacy",
    "Traffic forecasting",
    "Bird migration",
    "Cache coherence"
  )

  // ---------------------------------------------------------------------------------------------
  // Common author names
  // ---------------------------------------------------------------------------------------------

  /** 30 papers by "Wei Wang" with nothing else in common: no coauthor, topic, or title overlap. */
  private def commonNameWorld(year: Int => Int, journal: Int => String): Vector[WorkRecord] =
    (0 until 30).toVector.map { i =>
      work(article(
        s"journals/adv/WW$i",
        Seq("Wei Wang", s"${surnames(i)} Alpha", s"${surnames((i + 7) % 30)} Beta"),
        s"${topics(i)} in practice.",
        year(i),
        journal(i)
      ))
    }

  test("common name: 30 'Wei Wang' papers with no shared coauthors or topics are never merged") {
    val ws = commonNameWorld(_ => 2020, _ => "J. Adv.")
    val ww = ws.map(_.authors.head)
    assert(ww.forall(_.rawName == "Wei Wang"))
    val r = Resolver.run(inputs(ws, allPairs(ww)), settings)
    assertEquals(r.candidateRejects, Vector.empty)
    assertEquals(r.pairDecisions.size, 435)
    val accepted = r.pairDecisions.filter(_.outcome == MatchOutcome.Accepted)
    val ids = ww.map(m => researcherOf(r)(m.mentionId)).distinct
    assertEquals(
      ids.size,
      30,
      s"${accepted.size} of 435 name-only pairs ACCEPTED; e.g. score=${accepted.headOption.flatMap(_.score)} " +
        s"rules=${accepted.headOption.map(_.rulesFired)} features=${accepted.headOption.map(_.features.filter(_._2 !=
            0.0))}"
    )
  }

  test("common name: name-only pairs across different venues and years are not merged either") {
    val ws = commonNameWorld(i => 1995 + i, i => s"J. ${surnames(i)} Studies")
    val ww = ws.map(_.authors.head)
    val r = Resolver.run(inputs(ws, allPairs(ww)), settings)
    assertEquals(ww.map(m => researcherOf(r)(m.mentionId)).distinct.size, 30)
  }

  test("common name control: the same Wei Wang with the same three coauthors is linked") {
    val a = work(article(
      "journals/adv/C1",
      Seq("Wei Wang", "Ann Lee", "Bob Stone", "Cara Diaz"),
      "Graph analytics one.",
      2019,
      "J. Adv."
    ))
    val b = work(article(
      "journals/adv/C2",
      Seq("Wei Wang", "Ann Lee", "Bob Stone", "Cara Diaz"),
      "Graph analytics two.",
      2020,
      "J. Adv."
    ))
    val r =
      Resolver.run(inputs(Vector(a, b), allPairs(Vector(a.authors.head, b.authors.head))), settings)
    assertEquals(r.pairDecisions.map(_.outcome), Vector(MatchOutcome.Accepted))
    assertEquals(
      researcherOf(r)(a.authors.head.mentionId),
      researcherOf(r)(b.authors.head.mentionId)
    )
  }

  // ---------------------------------------------------------------------------------------------
  // Reordered author lists
  // ---------------------------------------------------------------------------------------------

  test("reordered author lists: coauthor features and the decision do not depend on author order") {
    val base = work(article(
      "journals/adv/R0",
      Seq("Wei Wang", "Ann Lee", "Bob Stone", "Cara Diaz"),
      "Temporal graphs.",
      2019,
      "J. Adv."
    ))
    val orders = Vector(
      Seq("Wei Wang", "Ann Lee", "Bob Stone", "Cara Diaz"),
      Seq("Cara Diaz", "Bob Stone", "Ann Lee", "Wei Wang"),
      Seq("Ann Lee", "Wei Wang", "Cara Diaz", "Bob Stone")
    )
    val results = orders.zipWithIndex.map { case (o, i) =>
      val w =
        work(article(s"journals/adv/R${i + 1}", o, "Collaboration networks.", 2020, "J. Adv."))
      val wwOther = w.authors.find(_.rawName == "Wei Wang").get
      val ctx = new MatchContext(inputs(Vector(base, w), Vector.empty))
      val f = Features.researcher(
        ctx.mentions(base.authors.head.mentionId),
        ctx.mentions(wwOther.mentionId),
        ctx
      )
      val r = Resolver.run(
        inputs(Vector(base, w), allPairs(Vector(base.authors.head, wwOther))),
        settings
      )
      (f, r.pairDecisions.head.outcome)
    }
    val order = Set(F.PositionEqual, F.RelativePositionGap)
    results.foreach { case (f, _) =>
      assertEquals(f(F.CoauthorOverlap), 3.0)
      assertEquals(f(F.CoauthorJaccard), 1.0)
      assertEquals(
        f.filterNot(kv => order.contains(kv._1)),
        results.head._1.filterNot(kv => order.contains(kv._1))
      )
    }
    assertEquals(
      results.map(_._2).distinct,
      Vector(MatchOutcome.Accepted),
      results.map(_._2).toString
    )
  }

  test("reordered name parts: 'Wang Wei' and 'Wei Wang' are recognized as an order swap") {
    val a = work(article(
      "journals/adv/S1",
      Seq("Wei Wang", "Ann Lee"),
      "Graph analytics.",
      2019,
      "J. Adv."
    ))
    val b =
      work(article("journals/adv/S2", Seq("Wang Wei", "Ann Lee"), "Graph mining.", 2020, "J. Adv."))
    val ctx = new MatchContext(inputs(Vector(a, b), Vector.empty))
    val f = Features.researcher(
      ctx.mentions(a.authors.head.mentionId),
      ctx.mentions(b.authors.head.mentionId),
      ctx
    )
    assertEquals(f(F.OrderSwapped), 1.0)
  }

  test("determinism: candidate and record order do not change any decision or researcher ID") {
    val ws = commonNameWorld(i => 2000 + (i % 5), _ => "J. Adv.") ++ Vector(
      work(article(
        "journals/adv/D1",
        Seq("Wei Wang", "Ann Lee", "Bob Stone"),
        "Graph analytics one.",
        2019,
        "J. Adv."
      )),
      work(article(
        "journals/adv/D2",
        Seq("Bob Stone", "Wei Wang", "Ann Lee"),
        "Graph analytics two.",
        2020,
        "J. Adv."
      ))
    )
    val ww = ws.flatMap(_.authors).filter(_.rawName == "Wei Wang")
    val cs = allPairs(ww)
    val r1 = Resolver.run(inputs(ws, cs), settings)
    val rnd = new scala.util.Random(42)
    val r2 = Resolver.run(inputs(rnd.shuffle(ws), rnd.shuffle(cs)), settings)
    assertEquals(r2.pairDecisions.sortBy(_.candidateId), r1.pairDecisions.sortBy(_.candidateId))
    assertEquals(researcherOf(r2), researcherOf(r1))
    assertEquals(
      r2.researchers.map(_.researcherId).sorted,
      r1.researchers.map(_.researcherId).sorted
    )
  }

  // ---------------------------------------------------------------------------------------------
  // Very large blocking groups and homonym chains
  // ---------------------------------------------------------------------------------------------

  test(
    "very large blocking group: 150 'J. Smith' mentions (11175 pairs) resolve within bounds, invariants hold"
  ) {
    val ws = (0 until 150).toVector.map { i =>
      work(article(
        s"journals/adv/JS$i",
        Seq("J. Smith", s"${surnames(i % 30)} ${surnames((i / 30 + 3) % 30)}"),
        s"${topics(i % 30)} part ${('A' + i / 30).toChar}.",
        1990 + (i % 35),
        s"J. ${surnames((i * 7) % 30)}"
      ))
    }
    val js = ws.map(_.authors.head)
    val cs = allPairs(js)
    assertEquals(cs.size, 11175)
    val t0 = System.nanoTime()
    val r = Resolver.run(inputs(ws, cs), settings)
    val ms = (System.nanoTime() - t0) / 1000000L
    assert(ms < 60000L, s"resolution of one large block took $ms ms")
    assertEquals(r.pairDecisions.size, 11175)
    assertEquals(r.clustersWithInternalConflict, 0)
    assertEquals(
      r.assignments.size,
      ws.flatMap(_.authors).size,
      "every mention is assigned exactly once"
    )
    val sizes = js.groupBy(m => researcherOf(r)(m.mentionId)).values.map(_.size)
    assert(sizes.max <= 5, s"an initial-only common name collapsed into a cluster of ${sizes.max}")
  }

  test(
    "homonym chain: dblp-numbered homonyms never end in one researcher, whatever links B to both"
  ) {
    val shared = Seq("Ann Lee", "Bob Stone", "Cara Diaz")
    val a = work(article(
      "journals/adv/H1",
      "John Smith 0001" +: shared,
      "Graph analytics one.",
      2019,
      "J. Adv."
    ))
    val b = work(article(
      "journals/adv/H2",
      "John Smith" +: shared,
      "Graph analytics two.",
      2019,
      "J. Adv."
    ))
    val c = work(article(
      "journals/adv/H3",
      "John Smith 0002" +: shared,
      "Graph analytics three.",
      2019,
      "J. Adv."
    ))
    val ms = Vector(a, b, c).map(_.authors.head)
    val r = Resolver.run(inputs(Vector(a, b, c), allPairs(ms)), settings)
    val rid = researcherOf(r)
    assertNotEquals(rid(ms(0).mentionId), rid(ms(2).mentionId))
    val ac =
      r.pairDecisions.find(d => Set(d.a.id, d.b.id) == Set(ms(0).mentionId, ms(2).mentionId)).get
    assertEquals(ac.outcome, MatchOutcome.Rejected)
    assert(ac.rulesFired.contains("DBLP_HOMONYM_DISTINCT"), ac.rulesFired.toString)
  }

  // ---------------------------------------------------------------------------------------------
  // Duplicate and conflicting DOI records
  // ---------------------------------------------------------------------------------------------

  test(
    "conflicting DOIs: identical bibliographic records with different DOIs are CONFLICT, never merged"
  ) {
    val x = work(article(
      "journals/adv/X1",
      Seq("Ann Lee", "Bob Stone"),
      "A study of graphs.",
      2020,
      "J. Adv.",
      "<ee>https://doi.org/10.1145/1111111</ee>"
    ))
    val y = work(article(
      "journals/adv/X2",
      Seq("Ann Lee", "Bob Stone"),
      "A study of graphs.",
      2020,
      "J. Adv.",
      "<ee>https://doi.org/10.1145/2222222</ee>"
    ))
    assertNotEquals(x.workId, y.workId)
    val r = Resolver.run(
      inputs(Vector(x, y), Vector(candidate(MatchEntityKind.Work, wref(x), wref(y)))),
      settings
    )
    assertEquals(
      r.pairDecisions.map(_.outcome),
      Vector(MatchOutcome.Conflict),
      r.pairDecisions.map(_.rulesFired).toString
    )
  }

  test(
    "duplicate DOI: a contract-valid WORK candidate of two records sharing one DOI does not abort the run"
  ) {
    // Two dblp records carry one DOI, so both have the same work ID. core's MatchCandidate contract
    // accepts such a pair (the sides differ by source record), Hadoop happens to skip it
    // (EXACT_ID_PAIR_SKIPPED), and entity resolution must not abort a whole run on it: the pair is
    // either refused per record (candidate reject) or decided without a self-pair MatchDecision.
    val x = work(article(
      "journals/adv/Y1",
      Seq("Ann Lee"),
      "A study of graphs.",
      2020,
      "J. Adv.",
      "<ee>https://doi.org/10.1145/3333333</ee>"
    ))
    val y = work(article(
      "journals/adv/Y2",
      Seq("Ann Lee"),
      "A study of graphs (extended).",
      2021,
      "J. Adv.",
      "<ee>https://doi.org/10.1145/3333333</ee>"
    ))
    assertEquals(x.workId, y.workId, "one DOI is one work ID")
    val c = candidate(MatchEntityKind.Work, wref(x), wref(y))
    assertEquals(
      scholarchain.core.json.CoreJson.encode(c).isRight,
      true,
      "the candidate is contract-valid"
    )
    val other = work(article("journals/adv/Y3", Seq("Bo Chen"), "Unrelated.", 2020, "J. Adv."))
    val run = scala.util.Try(Resolver.run(inputs(Vector(x, y, other), Vector(c)), settings))
    assert(run.isSuccess, s"the whole ER run aborted: ${run.failed.map(_.toString).getOrElse("")}")
    assert(run.get.pairMatchDecisions.forall(d => d.sourceId != d.targetId))
    assertEquals(run.get.researchers.size, 3, "every mention of the run is still resolved")
  }

  test(
    "unresolvable candidates: a candidate whose mention has no work record is rejected, not decided"
  ) {
    val a = work(article("journals/adv/O1", Seq("Ann Lee"), "A title.", 2020, "J. Adv."))
    val b = work(article("journals/adv/O2", Seq("Ann Lee"), "Another title.", 2020, "J. Adv."))
    val c = candidate(MatchEntityKind.Researcher, ref(a.authors.head), ref(b.authors.head))
    val r = Resolver.run(
      ExportInputs(
        HadoopRun,
        Vector(c),
        Vector(a, b).flatMap(_.authors),
        Vector(a),
        Vector.empty,
        Vector.empty,
        Vector.empty,
        Map.empty
      ),
      settings
    )
    assertEquals(r.candidateRejects.map(_.reason), Vector("MISSING_MENTION_CONTEXT"))
    assertEquals(r.pairDecisions, Vector.empty)
    assertEquals(r.orphanMentions, Vector(b.authors.head.mentionId))
  }
}
