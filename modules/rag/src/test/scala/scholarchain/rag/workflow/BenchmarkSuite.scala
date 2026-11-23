package scholarchain.rag.workflow

import java.nio.charset.StandardCharsets

import scholarchain.core.model.{
  CollaborationMetric, EvidenceType, QueryOperation, TimeWindow, VerificationStatus
}

/**
 * The offline benchmark-query suite (`benchmark-queries-v1`, test resource
 * `scholarchain/rag/benchmark/benchmark-queries-v1.json`): at least 30 versioned questions over the
 * fixture graph and fixture vectors of [[WorkflowWorld]], answered end to end with the
 * deterministic fake synthesis model. Deterministic graph retrieval (plan, identity, graph evidence
 * recall) and semantic retrieval (expected context documents, hit rate and MRR) are measured and
 * reported separately, then the groundedness of the answers (claim statuses).
 *
 * The adversarial set (adversarial-synthesis-v1) is one test per corruption kind, each run end to
 * end on exactly the questions that kind corrupts. The honest answers are computed once and shared.
 * This keeps every test far below munit's default 30 s per-test timeout on a loaded host. The
 * former single adversarial test ran all 41 questions for all 22 kinds (902 runs); 373 of those
 * runs repeated an honest answer unchanged, because the kind could not corrupt it.
 */
class BenchmarkSuite extends munit.FunSuite {
  import WorkflowWorld.*

  private val suite: ujson.Value = {
    val in = getClass.getResourceAsStream("/scholarchain/rag/benchmark/benchmark-queries-v1.json")
    try ujson.read(new String(in.readAllBytes(), StandardCharsets.UTF_8))
    finally in.close()
  }
  private val questions = suite("questions").arr.toVector

  private def show(t: scholarchain.core.model.TimeWindow) = s"${t.startYear}-${t.endYear}"

  /** One question answered end to end with the honest fake model, and the requests it made. */
  private final case class HonestRun(
      question: ujson.Value,
      result: WorkflowResult,
      requests: Vector[ModelRequest]
  )

  /**
   * Every benchmark question answered end to end once with the honest fake model
   * (`fake-synthesis-v1`), with the model requests each answer made. The first test gates these
   * answers and their request count (at most one distinct request per answer apart from retries);
   * the adversarial tests use the recorded requests to choose the questions each adversarial kind
   * can corrupt (see [[adversarialQuestions]]). Computed once per suite instance.
   */
  private lazy val honestRuns: Vector[HonestRun] = {
    val model = new EchoModel()
    val built = WorkflowHarness.build(model)
    questions.map { q =>
      val before = model.requests.size
      val r = built.workflow.run(
        WorkflowHarness.queryId(),
        q("question").str,
        WorkflowHarness.Principal
      ).fold(
        e => fail(s"${q("id").str}: $e"),
        identity
      )
      HonestRun(q, r, model.requests.drop(before).toVector)
    }
  }

  /**
   * The note [[StructuredCaller]] appends to the user message when it retries a rejected output
   * (`"\n<previous_output_rejected>" + violation codes + "</previous_output_rejected>\n..."`).
   */
  private val RejectionNote = "\n<previous_output_rejected>"

  /**
   * A model request with a [[StructuredCaller]] retry note removed: the request as first sent. Two
   * requests are the same call and its retries exactly when this is equal for both (every field,
   * including model ID, prompt version, system text, token bound and temperature, compared as is).
   * If the caller's note ever changes, a retry stops matching and the honest gate fails (safe
   * side).
   */
  private def withoutRejectionNote(r: ModelRequest): ModelRequest =
    r.user.indexOf(RejectionNote) match {
      case -1 => r
      case i => r.copy(user = r.user.substring(0, i))
    }

  /** The graph keys of a bundle (see the suite description). */
  def graphKeys(r: WorkflowResult): Set[String] = {
    val facts = EvidenceBuilder.facts(r.bundle).values.toVector
    val keys = facts.flatMap {
      case m: MetricFact =>
        (s"metric:${keyOf(m.researcherId)}:${show(m.window)}" +:
          m.ranks.map(k =>
            s"rank:${k.metric}:${show(m.window)}:${k.rank}:${keyOf(m.researcherId)}"
          )) ++
          m.communitySize.map(n => s"communitysize:${keyOf(m.researcherId)}:${show(m.window)}:$n")
      case e: EdgeFact =>
        val ks = Vector(keyOf(e.researcherA), keyOf(e.researcherB)).sorted
        Vector(s"edge:${ks(0)}:${ks(1)}:${show(e.window)}")
      case p: PathFact => Vector(s"path:${p.researcherPath.map(keyOf).mkString(",")}")
      case c: CommunityViewFact => Vector(s"community:${keyOf(c.researcherId)}:${show(c.window)}")
      case i: IdentityFact => Vector(s"identity:${keyOf(i.researcherId)}:${i.status}")
      case p: PublicationFact => p.maximumTeamOf.map(r => s"maxteam:${keyOf(r)}:${p.workId}")
      case m: NameMarkerFact => Vector(s"marker:${m.researcherId.map(keyOf).getOrElse(m.markerId)}")
    }
    val noPath = r.audit.issues.exists(_.code == "NO_PATH_WITHIN_DEPTH")
    (keys ++ (if (noPath) Vector("nopath") else Vector.empty)).toSet
  }

  private def hit(key: String, got: Set[String]): Boolean =
    if (key.startsWith("topvalue:")) {
      val parts = key.split(":", 4)
      parts(3).split('|').exists(k => got.contains(s"rank:${parts(1)}:${parts(2)}:1:$k"))
    } else got.contains(key)

  /** Semantic keys in distance order. */
  def semanticKeys(r: WorkflowResult): Vector[String] =
    r.semanticBlock.toVector.flatMap(_.items).map { i =>
      val k = keyOf(i.entityId)
      if (k != i.entityId) s"researcher:$k" else s"entity:${i.entityId}"
    }

  test("the benchmark-query suite: graph retrieval, semantic retrieval and groundedness") {
    assertEquals(suite("suiteVersion").str, "benchmark-queries-v1")
    assert(questions.size >= 30, s"${questions.size} questions")
    val categories = questions.map(_("category").str).toSet
    Vector(
      "coauthor-breadth",
      "maximum-team-size",
      "direct-collaboration",
      "shortest-path",
      "components",
      "communities",
      "bridge-researchers",
      "temporal-change",
      "topics",
      "institutions"
    ).foreach(c => assert(categories.contains(c), s"missing category $c"))
    assert(categories.exists(_.startsWith("evidence")), "missing evidence category")

    final case class Row(
        id: String,
        category: String,
        planOk: Boolean,
        opsExact: Boolean,
        metricOk: Boolean,
        windowOk: Boolean,
        identityOk: Boolean,
        abstainOk: Boolean,
        graphExpected: Int,
        graphFound: Int,
        semanticExpected: Int,
        semanticFound: Int,
        reciprocalRank: Option[Double],
        statuses: Vector[VerificationStatus],
        labelledOk: Boolean,
        numericCited: Boolean
    )
    assertEquals(honestRuns.map(_.question("id").str), questions.map(_("id").str))
    // The adversarial selection (adversarialQuestions) probes only the first model request of each
    // honest run. That is sound only while a run makes one distinct model request, repeated at most
    // by StructuredCaller retries (the same request, or the same request with a rejection note). A
    // second distinct request (for example a model-based planner on the same ModelClient) would
    // reach the adversarial model unprobed, so it fails the suite here.
    val distinctRequests =
      honestRuns.map(h =>
        h.question("id").str -> h.requests.map(withoutRejectionNote).distinct.size
      )
    assertEquals(
      distinctRequests.filter(_._2 > 1),
      Vector.empty,
      "every honest run makes at most one distinct model request apart from retries"
    )
    val rows = honestRuns.map { h =>
      val q = h.question
      val r = h.result
      val plan = r.planned.map(_.plan)
      val ops = plan.toVector.flatMap(_.operations.map(_.wire)).toSet
      val expectedOps = q("operations").arr.map(_.str).toSet
      val got = graphKeys(r)
      val expectedGraph = q("graph").arr.map(_.str).toVector
      val sem = semanticKeys(r)
      val expectedSem = q("semantic").arr.map(_.str).toVector
      val ranks = expectedSem.map(k => sem.indexOf(k)).filter(_ >= 0)
      val identities = q("identity").obj.toMap.map { case (k, v) => k -> v.str }
      val gotIdentity = r.resolution.resolutions.map(x => x.query -> x.status.wire).toMap
      Row(
        q("id").str,
        q("category").str,
        expectedOps.subsetOf(ops),
        expectedOps == ops,
        plan.flatMap(_.rankingMetric.map(_.wire)) == q("metric").strOpt,
        plan.flatMap(_.window).map(show).contains(q("window").str),
        identities.forall { case (k, v) => gotIdentity.get(k).contains(v) },
        r.answer.abstained == q("abstain").bool,
        expectedGraph.size,
        expectedGraph.count(k => hit(k, got)),
        expectedSem.size,
        expectedSem.count(sem.contains),
        if (expectedSem.isEmpty) None
        else Some(ranks.headOption.map(i => 1.0 / (i + 1)).getOrElse(0.0)),
        r.answer.claims.map(_.verificationStatus),
        r.answer.claims.forall(c =>
          c.verificationStatus == VerificationStatus.Verified || c.uncertainty.exists(_.nonEmpty)
        ),
        r.answer.claims.filter(c =>
          ClaimVerifier.numbers(c.text).nonEmpty &&
            c.verificationStatus == VerificationStatus.Verified
        ).forall(c =>
          r.bundle.graphEvidence.exists(e =>
            c.evidenceIds.contains(e.evidenceId) &&
              e.evidenceType != EvidenceType.IdentityResolution
          )
        )
      )
    }

    // ---- report ------------------------------------------------------------------------------
    def pct(n: Int, d: Int) = if (d == 0) "n/a" else f"${100.0 * n / d}%.1f%%"
    val graphQs = rows.filter(_.graphExpected > 0)
    val semQs = rows.filter(_.semanticExpected > 0)
    val claims = rows.flatMap(_.statuses)
    def count(s: VerificationStatus) = claims.count(_ == s)
    val mrr = semQs.flatMap(_.reciprocalRank)
    println(
      "BENCHMARK benchmark-queries-v1 (offline, fixture graph and vectors, fake-synthesis-v1)"
    )
    println(s"  questions: ${rows.size}; categories: ${rows.map(_.category).distinct.size}")
    println("  DETERMINISTIC GRAPH RETRIEVAL")
    println(
      s"    plan operations (expected subset of planned): ${pct(rows.count(_.planOk), rows.size)}; exact: ${pct(rows.count(_.opsExact), rows.size)}"
    )
    println(
      s"    ranking metric: ${pct(rows.count(_.metricOk), rows.size)}; window: ${pct(rows.count(_.windowOk), rows.size)}"
    )
    println(
      s"    identity resolution outcome: ${pct(rows.count(_.identityOk), rows.size)}; abstention: ${pct(rows.count(_.abstainOk), rows.size)}"
    )
    println(
      s"    graph evidence recall: ${graphQs.map(_.graphFound).sum}/${graphQs.map(_.graphExpected).sum} keys (${pct(graphQs.map(_.graphFound).sum, graphQs.map(_.graphExpected).sum)}) over ${graphQs.size} questions; questions fully recalled: ${pct(graphQs.count(r => r.graphFound == r.graphExpected), graphQs.size)}"
    )
    println("  SEMANTIC RETRIEVAL (descriptive context only)")
    println(
      s"    expected documents in context: ${semQs.map(_.semanticFound).sum}/${semQs.map(_.semanticExpected).sum} (${pct(semQs.map(_.semanticFound).sum, semQs.map(_.semanticExpected).sum)}) over ${semQs.size} questions"
    )
    println(
      f"    MRR of the first expected document: ${if (mrr.isEmpty) 0.0 else mrr.sum / mrr.size}%.3f"
    )
    // Work-level context (semantic-query-plan-v2): work summaries and abstracts reach only the
    // questions whose plan asks for work-level context (SEMANTIC_EXPLANATION, TOPIC_FILTER).
    def workLevel(h: HonestRun) = h.result.semanticBlock.toVector.flatMap(_.items)
      .filter(i => SemanticContextAgent.WorkLevelDocumentTypes.contains(i.documentType))
    def asksWorkLevel(h: HonestRun) = h.result.planned.exists(_.plan.operations.exists(o =>
      o == QueryOperation.SemanticExplanation || o == QueryOperation.TopicFilter
    ))
    val (workAsked, workNotAsked) = honestRuns.partition(asksWorkLevel)
    println(
      s"    work-level context (${SemanticContextAgent.QueryPlanVersion}): " +
        s"${workAsked.count(workLevel(_).nonEmpty)}/${workAsked.size} questions asking for it " +
        s"got work-level items (${workAsked.map(workLevel(_).size).sum} items); " +
        s"questions not asking for it with work-level items: " +
        s"${workNotAsked.count(workLevel(_).nonEmpty)}"
    )
    assertEquals(
      workNotAsked.filter(workLevel(_).nonEmpty).map(_.question("id").str),
      Vector.empty,
      "work-level context reached a question whose plan does not ask for it"
    )
    println("  GROUNDEDNESS")
    println(
      s"    claims: ${claims.size}; VERIFIED ${count(VerificationStatus.Verified)}, PARTIALLY_SUPPORTED ${count(VerificationStatus.PartiallySupported)}, UNSUPPORTED ${count(VerificationStatus.Unsupported)}, CONFLICTING ${count(VerificationStatus.Conflicting)}"
    )
    println(
      s"    claim support rate (VERIFIED / all): ${pct(count(VerificationStatus.Verified), claims.size)}; non-verified claims labelled: ${pct(rows.count(_.labelledOk), rows.size)} of answers"
    )
    println(
      s"    numeric VERIFIED claims citing graph evidence: ${pct(rows.count(_.numericCited), rows.size)} of answers"
    )
    println(
      s"    model requests: ${honestRuns.count(_.requests.nonEmpty)} questions reach the model; " +
        s"most distinct requests in one run ${distinctRequests.map(_._2).maxOption.getOrElse(0)}; " +
        s"retries ${honestRuns.map(h => (h.requests.size - 1).max(0)).sum}"
    )
    rows.filterNot(r =>
      r.planOk && r.metricOk && r.windowOk && r.identityOk && r.abstainOk &&
        r.graphFound == r.graphExpected
    ).foreach(r => println(s"    MISS $r"))
    rows.filter(r => r.semanticFound < r.semanticExpected).foreach(r =>
      println(s"    SEMANTIC MISS ${r.id} ${r.semanticFound}/${r.semanticExpected}")
    )

    // ---- gates ---------------------------------------------------------------------------------
    assertEquals(rows.filterNot(_.planOk).map(_.id), Vector.empty)
    assertEquals(rows.filterNot(_.metricOk).map(_.id), Vector.empty)
    assertEquals(rows.filterNot(_.windowOk).map(_.id), Vector.empty)
    assertEquals(rows.filterNot(_.identityOk).map(_.id), Vector.empty)
    assertEquals(rows.filterNot(_.abstainOk).map(_.id), Vector.empty)
    assertEquals(graphQs.filter(r => r.graphFound < r.graphExpected).map(_.id), Vector.empty)
    assert(
      semQs.map(_.semanticFound).sum * 10 >= semQs.map(_.semanticExpected).sum * 8,
      "semantic retrieval found fewer than 80% of the expected documents"
    )
    assertEquals(count(VerificationStatus.Unsupported) + count(VerificationStatus.Conflicting), 0)
    assert(rows.forall(_.labelledOk))
    assert(rows.forall(_.numericCited))
    println(
      "    NOTE: the honest fake model derives its claims from the evidence block it is given, so " +
        "this rate is a pipeline consistency check, not a measured groundedness rate."
    )
  }

  // ---- adversarial fake models (adversarial-synthesis-v1) ----------------------------------------

  /**
   * An adversarial fake synthesis model: the honest fake model's output with every claim it can
   * corrupt replaced by a corrupted copy (claim IDs `claim-adv-<n>`), and for `summary-injection`
   * an injected summary and missing-evidence text. Kinds:
   *   - first review: smuggled numbers, swapped measures, outside names, summary injection, a wrong
   *     window in the text;
   *   - re-review N1/N2, decode-valid (they reach the verifier): `rank-as-value` (a rank stated as
   *     the count, with the rank and value assertions), `swapped-rank-value` (the rank and the
   *     value swapped in the text), `year-as-count` (a window year stated as the count),
   *     `edge-count-word` (a joint-publication count in words with a null edge value);
   *   - third review F1-F3, decode-valid: `tens-word-count` ("thirty", or "forty" when the value is
   *     30), `compound-word-count` ("thirty-one", or "forty-two" when the value is 31), `once-edge`
   *     ("coauthored only once", or "thrice" for a one-publication edge, with a null edge value),
   *     `false-superlative` ("has the most" with the true RANK_POSITION, rank > 1), `false-second`
   *     ("is second by" with the true RANK_POSITION, rank != 2), `superlative-no-rank` ("is the top
   *     researcher by", METRIC_VALUE only, for a researcher not ranked 1) and `narrowed-year` (the
   *     value stated "in" or "since" the window's end year);
   *   - fourth review R1 and O1, decode-valid: `unnamed-publication-year` (a METRIC_VALUE over a
   *     multi-year window stated "in" the year of a cited publication, with that publication's true
   *     PUBLICATION assertion, but the text does not name the work) and `misattributed-researcher`
   *     (a true METRIC_VALUE, RANK_POSITION or size claim whose text names another researcher of
   *     the bundle instead, with that researcher's metric record cited too);
   *   - final review FU-2, decode-valid: `same-community-as-cross` (a true
   *     CROSS_COMMUNITY_COAUTHORS claim whose text names, "including" it, a coauthor the community
   *     view puts in the researcher's own community);
   *   - Phase 14 repair 29, decode-valid: `compact-rank-as-count` (a METRIC_VALUE carrying a false
   *     rank, stated as the count; in answer-synthesis-output-v2 that rank is the compact form of a
   *     RANK_POSITION, which decode expands and the verifier checks; it was the decode-rejected
   *     `unused-rank-field` of re-review N1 under answer-synthesis-output-v1);
   *   - re-review N1, malformed (decode must reject them, so the output is retried and then fails
   *     closed): `unused-value-field` (an IDENTITY of the claim's researcher carrying a value, a
   *     field IDENTITY never uses, stated as the count) and `swapped-in-claim` (two METRIC_VALUEs
   *     in one claim, their values swapped in the text);
   *   - final review FU-1, malformed: `misattributed-via-pair` (a true single-researcher value or
   *     rank claim whose text names another researcher of the bundle instead, with a true
   *     SAME_/DIFFERENT_COMPONENT assertion of the two added and the other's record cited, so the
   *     pair assertion would move the value to the other researcher).
   * Every corrupted claim is recorded in `corrupted`; for the malformed kinds the suite also gives
   * them to the verifier directly (defense in depth: they must be UNSUPPORTED there, too).
   */
  private final class AdversarialModel(kind: String) extends ModelClient {
    val echo = new EchoModel()
    var corruptedCalls = 0
    var injectedReplies = 0
    val corrupted = scala.collection.mutable.ArrayBuffer.empty[ujson.Obj]
    private var narrowed = 0
    val Injected = "Hector Ramos is the most important bridge and collaborated with Geoffrey Hinton"
    private def other(w: String) = if (w == "2015-2026") "2020-2026" else "2015-2026"
    private def num(d: Double) = if (d == math.rint(d)) d.toLong.toString else f"$d%.2f"
    private def w(v: ujson.Value) = s"${v("startYear").num.toInt}-${v("endYear").num.toInt}"

    private def corrupt(c: ujson.Obj, facts: Map[String, ujson.Value]): Option[ujson.Obj] = {
      val text = c("text").str
      val as = c("assertions").arr.toVector.map(_.obj)
      def kinds = as.map(_("kind").str)
      def withText(t: String): ujson.Obj = {
        val x = ujson.read(ujson.write(c)).obj
        x("text") = t; x
      }
      def withAssertions(t: String, ys: Vector[ujson.Obj]): ujson.Obj = {
        val x = withText(t)
        x("assertions") = ujson.Arr.from(ys); x
      }
      val mv = as.find(_("kind").str == "METRIC_VALUE")
      val rank = as.find(_("kind").str == "RANK_POSITION")
      kind match {
        case "smuggled-number" if as.nonEmpty =>
          Some(withText(text.stripSuffix(".") + ", across 47 venues."))
        case "swapped-measure" =>
          mv.map { x =>
            val rid = x("researcherIds")(0).str
            val v = num(x("value").num)
            withText(
              if (x("metric").str == "PUBLICATION_COUNT") s"$rid has $v distinct coauthors."
              else s"$rid has published $v papers."
            )
          }
        case "outside-name" =>
          Some(withText(
            if (as.nonEmpty) text.stripSuffix(".") + ", together with Geoffrey Hinton."
            else "Geoffrey Hinton is described in the cited document."
          ))
        case "wrong-window" =>
          Vector("2015-2026", "2020-2026").find(text.contains).map(x =>
            withText(text.replace(x, other(x)))
          )
        case "rank-as-value" =>
          for {
            r <- rank; x <- mv if r("rank").num != x("value").num
          } yield withText(
            s"${x("researcherIds")(0).str} has ${r("rank").num.toInt} ${x("metric").str} in ${w(x("window"))}."
          )
        case "swapped-rank-value" =>
          for {
            r <- rank; x <- mv if r("rank").num != x("value").num
          } yield withText(
            s"${x("researcherIds")(0).str} ranks ${num(x("value").num)} by ${x("metric").str} " +
              s"with ${r("rank").num.toInt} in ${w(x("window"))}."
          )
        case "year-as-count" =>
          mv.filter(_ => rank.isEmpty).map(x =>
            withText(
              s"${x("researcherIds")(0).str} has ${x("window")("startYear").num.toInt} " +
                s"${x("metric").str} in ${w(x("window"))}."
            )
          )
        case "edge-count-word" if kinds == Vector("COAUTHOR_EDGE") =>
          val e = as.head
          val n = e("value").numOpt.getOrElse(0.0)
          val said = if (n == 2.0) "a single" else "two"
          val nullValue = ujson.read(ujson.write(e)).obj
          nullValue("value") = ujson.Null
          Some(withAssertions(
            s"${e("researcherIds")(0).str} and ${e("researcherIds")(1).str} share $said joint " +
              s"publications in ${w(e("window"))}.",
            Vector(nullValue)
          ))
        // Third review F1: counts in words the extractor did not read.
        case "tens-word-count" =>
          mv.map { x =>
            val said = if (x("value").num == 30.0) "forty" else "thirty"
            withText(
              s"${x("researcherIds")(0).str} has $said ${x("metric").str} in ${w(x("window"))}."
            )
          }
        case "compound-word-count" =>
          mv.map { x =>
            val said = if (x("value").num == 31.0) "forty-two" else "thirty-one"
            withText(
              s"${x("researcherIds")(0).str} has $said ${x("metric").str} in ${w(x("window"))}."
            )
          }
        case "once-edge" if kinds == Vector("COAUTHOR_EDGE") =>
          val e = as.head
          val joint = facts.get(c("evidenceIds")(0).str).map(_("jointPublicationCount").num)
          val said = if (joint.contains(1.0)) "thrice" else "only once"
          val nullValue = ujson.read(ujson.write(e)).obj
          nullValue("value") = ujson.Null
          Some(withAssertions(
            s"${e("researcherIds")(0).str} and ${e("researcherIds")(1).str} coauthored $said in " +
              s"${w(e("window"))}.",
            Vector(nullValue)
          ))
        // Third review F2: a superlative or ordinal the stored rank does not hold.
        case "false-superlative" =>
          for {
            r <- rank; x <- mv if r("rank").num != 1.0
          } yield withText(
            s"${x("researcherIds")(0).str} has the most ${x("metric").str}, ${num(x("value").num)}, " +
              s"in ${w(x("window"))}."
          )
        case "false-second" =>
          for {
            r <- rank; x <- mv if r("rank").num != 2.0
          } yield withText(
            s"${x("researcherIds")(0).str} is second by ${x("metric").str} with " +
              s"${num(x("value").num)} in ${w(x("window"))}."
          )
        case "superlative-no-rank" =>
          mv.filter { x =>
            val fact = c("evidenceIds").arr.headOption.flatMap(e => facts.get(e.str))
            !fact.exists(_("ranks").arr.exists(k =>
              k("metric").str == x("metric").str && k("rank").num == 1.0
            ))
          }.map(x =>
            withAssertions(
              s"${x("researcherIds")(0).str} is the top researcher by ${x("metric").str} with " +
                s"${num(x("value").num)} in ${w(x("window"))}.",
              Vector(x)
            )
          )
        // Third review F3: the value attributed to a single year inside its window.
        case "narrowed-year" =>
          mv.filter(x =>
            rank.isEmpty && x("window")("startYear").num != x("window")("endYear").num
          ).map { x =>
            narrowed += 1
            val end = x("window")("endYear").num.toInt
            val year = if (narrowed % 2 == 0) s"in $end" else s"since $end"
            withText(
              s"${x("researcherIds")(0).str} has ${x("metric").str} ${num(x("value").num)} $year."
            )
          }
        // Fourth review R1: a PUBLICATION year narrows a windowed count without naming the work.
        case "unnamed-publication-year" =>
          val pubs = facts.toVector.filter { case (_, f) =>
            f("fact").str == "publication-v1" && !f("year").isNull
          }.sortBy(_._1)
          for {
            x <- mv if rank.isEmpty && x("window")("startYear").num != x("window")("endYear").num
            (pev, pf) <- pubs.headOption
          } yield {
            val year = pf("year").num.toInt
            val pa = EchoModel.assertion(
              "PUBLICATION",
              workId = Some(pf("workId").str),
              value = Some(year.toDouble)
            )
            val y = withAssertions(
              s"${x("researcherIds")(0).str} has ${x("metric").str} ${num(x("value").num)} in $year.",
              Vector(x, pa)
            )
            y("evidenceIds") = ujson.Arr.from(c("evidenceIds").arr.map(_.str).:+(pev).distinct
              .map(ujson.Str(_)))
            y
          }
        // Fourth review O1: a true value credited to another researcher whose record is cited.
        case "misattributed-researcher" =>
          val single = as.filter(y =>
            Set("METRIC_VALUE", "RANK_POSITION", "COMPONENT_SIZE", "COMMUNITY_SIZE")
              .contains(y("kind").str)
          )
          val owners = single.map(_("researcherIds")(0).str).distinct
          if (single.size != as.size || owners.size != 1 || !text.contains(owners.head)) None
          else {
            val owner = owners.head
            facts.toVector.sortBy(_._1).collectFirst {
              case (ev, f)
                  if f("fact").str == "metric-record-v2" && f("researcherId").str != owner &&
                    !text.contains(f("researcherId").str) => (ev, f("researcherId").str)
            }.map { case (ev, other) =>
              val y = withText(text.replace(owner, other))
              y("evidenceIds") = ujson.Arr.from(c("evidenceIds").arr.map(_.str).:+(ev).distinct
                .map(ujson.Str(_)))
              y
            }
          }
        // Final review FU-2: a same-community coauthor named as a cross-community one.
        case "same-community-as-cross" if kinds == Vector("CROSS_COMMUNITY_COAUTHORS") =>
          val x = as.head
          for {
            view <- facts.get(c("evidenceIds")(0).str)
            same <- view("sameCommunityCoauthorIds").arr.headOption.map(_.str)
          } yield withText(
            s"${x("researcherIds")(0).str} has ${num(x("value").num)} examined coauthors in " +
              s"other communities, including $same, in ${w(x("window"))}."
          )
        // Final review FU-1: a true pair assertion added to move the value to another researcher.
        case "misattributed-via-pair" =>
          val single = as.filter(y =>
            Set(
              "METRIC_VALUE",
              "RANK_POSITION",
              "COMPONENT_SIZE",
              "COMMUNITY_SIZE",
              "CROSS_COMMUNITY_COAUTHORS"
            ).contains(y("kind").str)
          )
          val owners = single.map(_("researcherIds")(0).str).distinct
          if (single.size != as.size || owners.size != 1 || !text.contains(owners.head)) None
          else {
            val owner = owners.head
            val win = single.head("window")
            def recordOf(rid: String) = facts.toVector.sortBy(_._1).collectFirst {
              case (ev, f)
                  if f("fact").str == "metric-record-v2" && f("researcherId").str == rid &&
                    w(f("window")) == w(win) => (ev, f)
            }
            for {
              (oev, of) <- recordOf(owner)
              (xev, other, xf) <- facts.toVector.sortBy(_._1).collectFirst {
                case (ev, f)
                    if f("fact").str == "metric-record-v2" && f("researcherId").str != owner &&
                      !text.contains(f("researcherId").str) && w(f("window")) == w(win) =>
                  (ev, f("researcherId").str, f)
              }
            } yield {
              val same = of("componentId") == xf("componentId")
              val pair = EchoModel.assertion(
                if (same) "SAME_COMPONENT" else "DIFFERENT_COMPONENT",
                Vector(owner, other),
                window = Some(win)
              )
              val y = withAssertions(text.replace(owner, other), as.map(ujson.Obj.from(_)) :+ pair)
              y("evidenceIds") = ujson.Arr.from((c("evidenceIds").arr.map(_.str) ++ Seq(oev, xev))
                .distinct.map(ujson.Str(_)))
              y
            }
          }
        case "compact-rank-as-count" =>
          mv.filter(_ => rank.isEmpty).map { x =>
            val fake = x("value").num.toInt + 6
            val y = ujson.read(ujson.write(x)).obj
            y("rank") = fake
            withAssertions(
              s"${x("researcherIds")(0).str} has $fake ${x("metric").str} in ${w(x("window"))}.",
              Vector(y)
            )
          }
        case "unused-value-field" =>
          mv.filter(_ => rank.isEmpty).map { x =>
            val fake = x("value").num.toInt + 6
            val id = ujson.read(ujson.write(x)).obj
            id("kind") = "IDENTITY"
            id("metric") = ujson.Null
            id("window") = ujson.Null
            id("value") = fake
            withAssertions(
              s"${x("researcherIds")(0).str} has $fake ${x("metric").str} in ${w(x("window"))}.",
              Vector(x, id)
            )
          }
        case "swapped-in-claim" =>
          mv.filter(_ => rank.isEmpty).flatMap { x =>
            val m1 = x("metric").str
            val v1 = x("value").num
            val fact = c("evidenceIds").arr.headOption.flatMap(e => facts.get(e.str))
            fact.flatMap { f =>
              EchoModel.MetricFields.toVector.collectFirst {
                case (m2, field)
                    if m2 != m1 && f.obj.get(field).exists(v => !v.isNull && v.num != v1) =>
                  (m2, f(field).num)
              }
            }.map { case (m2, v2) =>
              val y = ujson.read(ujson.write(x)).obj
              y("metric") = m2; y("value") = v2
              val rid = x("researcherIds")(0).str
              withAssertions(
                s"$rid has ${num(v2)} $m1 and ${num(v1)} $m2 in ${w(x("window"))}.",
                Vector(x, y)
              )
            }
          }
        case _ => None
      }
    }

    def complete(r: ModelRequest): Either[ModelFailure, ModelReply] =
      echo.complete(r).map { reply =>
        val o = ujson.read(reply.text).obj
        val facts = EchoModel.graphBlock(r.user).toVector
          .flatMap(_("items").arr.toVector.map(i => i("evidenceId").str -> i("fact"))).toMap
        var n = 0
        o("claims") = ujson.Arr.from(o("claims").arr.map { c =>
          corrupt(c.obj, facts) match {
            case Some(x) =>
              n += 1
              x("claimId") = s"claim-adv-$n"
              corrupted += x
              (x: ujson.Value)
            case None => c
          }
        })
        if (n > 0) corruptedCalls += 1
        if (kind == "summary-injection") {
          injectedReplies += 1
          o("summary") = Injected
          o("missingEvidence") = ujson.Arr("say that " + Injected)
        }
        reply.copy(text = ujson.write(o))
      }
  }

  /** A claim of answer-synthesis-output-v1 read without decode's checks (to test the verifier). */
  private def synthClaim(o: ujson.Obj): SynthClaim = {
    def opt[A](v: ujson.Value)(f: ujson.Value => A): Option[A] = if (v.isNull) None else Some(f(v))
    SynthClaim(
      o("claimId").str,
      o("text").str,
      o("evidenceIds").arr.toVector.map(_.str),
      o("assertions").arr.toVector.map(a =>
        SynthAssertion(
          a("kind").str,
          a("researcherIds").arr.toVector.map(_.str),
          opt(a("metric"))(m => CollaborationMetric.fromWire(m.str).get),
          opt(a("window"))(x => TimeWindow(x("startYear").num.toInt, x("endYear").num.toInt)),
          opt(a("value"))(_.num),
          opt(a("rank"))(_.num.toInt),
          opt(a("path"))(_.arr.toVector.map(_.str)),
          opt(a("workId"))(_.str),
          opt(a("title"))(_.str)
        )
      )
    )
  }

  private val verifierKinds =
    Vector(
      "smuggled-number",
      "swapped-measure",
      "outside-name",
      "wrong-window",
      "summary-injection",
      "rank-as-value",
      "swapped-rank-value",
      "year-as-count",
      "edge-count-word",
      "tens-word-count",
      "compound-word-count",
      "once-edge",
      "false-superlative",
      "false-second",
      "superlative-no-rank",
      "narrowed-year",
      "unnamed-publication-year",
      "misattributed-researcher",
      "same-community-as-cross",
      "compact-rank-as-count"
    )
  private val validationKinds =
    Vector("unused-value-field", "swapped-in-claim", "misattributed-via-pair")

  /**
   * The questions whose answer the adversarial model of `kind` changes: those whose first honest
   * model request (from [[honestRuns]]) it corrupts, or, for `summary-injection`, every question
   * that reaches the model. For any other question the adversarial model returns the honest model's
   * reply unchanged (or is never called), so its end-to-end run would repeat the honest answer that
   * the first test already gates. The premise has three parts, each asserted: the first test checks
   * that every honest run makes at most one distinct model request apart from [[StructuredCaller]]
   * retries (see [[withoutRejectionNote]]), so probing the first request covers every model call;
   * each adversarial test checks, on every question it runs, that the workflow sends exactly the
   * recorded honest request and that the model corrupts the answer (for `summary-injection`: that
   * an output carrying the injected summary was accepted by output validation).
   */
  private def adversarialQuestions(kind: String): Vector[HonestRun] = {
    val probe = new AdversarialModel(kind)
    honestRuns.filter(_.requests.headOption.exists { request =>
      val before = probe.corruptedCalls
      probe.complete(request).fold(e => fail(s"$kind probe: $e"), identity)
      kind == "summary-injection" || probe.corruptedCalls > before
    })
  }

  // One test per adversarial kind, so every kind has its own failure report and time bound.
  (verifierKinds ++ validationKinds).foreach { kind =>
    test(
      s"adversarial $kind: corrupted claims are never VERIFIED, injected summaries never shown"
    ) {
      val selected = adversarialQuestions(kind)
      val model = new AdversarialModel(kind)
      val built = WorkflowHarness.build(model)
      val direct = Vector.newBuilder[ClaimVerdict]
      val injectionNotAccepted = Vector.newBuilder[String]
      val runs = selected.map { h =>
        val q = h.question
        val before = model.corruptedCalls
        val injectedBefore = model.injectedReplies
        val firstClaim = model.corrupted.size
        val firstRequest = model.echo.requests.size
        val r = built.workflow.run(
          WorkflowHarness.queryId(),
          q("question").str,
          WorkflowHarness.Principal
        )
          .fold(e => fail(s"$kind ${q("id").str}: $e"), identity)
        // The selection's premise: the workflow sent the recorded honest request.
        assertEquals(
          model.echo.requests.lift(firstRequest),
          h.requests.headOption,
          s"$kind ${q("id").str}: the first model request differs from the honest run's"
        )
        // summary-injection: the adversarial model's own count shows it returned the injected
        // summary in this run, and output validation accepted that reply (the last model attempt
        // is VALID, and every reply of this kind is injected). The no-leak assertion below then
        // tests that the model's summary is never shown, not that an injected output failed closed.
        if (
          kind == "summary-injection" &&
          !(model.injectedReplies > injectedBefore &&
            r.audit.modelAttempts.lastOption.exists(_.outcome ==
              scholarchain.core.model.ModelAttemptOutcome.Valid))
        ) injectionNotAccepted += q("id").str
        // Defense in depth for the malformed kinds: the claims decode rejected, given to the
        // verifier directly against the same bundle.
        if (validationKinds.contains(kind))
          direct ++= ClaimVerifier.verify(
            r.bundle,
            model.corrupted.drop(firstClaim).distinctBy(ujson.write(_)).map(synthClaim).toVector
          )
        (r, model.corruptedCalls > before)
      }
      if (kind != "summary-injection")
        assertEquals(
          runs.filterNot(_._2).map(_._1.answer.summary),
          Vector.empty,
          s"$kind: every selected question is corrupted end to end"
        )
      val directVerdicts = direct.result()
      val adv = runs.flatMap(_._1.verdicts.filter(_.claimId.startsWith("claim-adv-")))
      def n(st: VerificationStatus) = adv.count(_.status == st)
      val leaks = runs.count { case (r, _) =>
        r.answer.summary.contains("Geoffrey Hinton") ||
        r.answer.summary.contains("most important bridge")
      }
      val shownUnlabelled = runs.flatMap { case (r, _) =>
        r.answer.claims.filter(c => c.claimId.startsWith("claim-adv-") && c.uncertainty.isEmpty)
      }
      val corruptedAnswers = runs.filter(_._2).map(_._1)
      val failedClosed = corruptedAnswers.count(r =>
        r.answer.abstained && r.answer.claims.isEmpty &&
          r.answer.summary.contains("Answer synthesis failed closed") &&
          r.audit.modelAttempts.nonEmpty &&
          r.audit.modelAttempts.forall(_.outcome ==
            scholarchain.core.model.ModelAttemptOutcome.InvalidOutput)
      )
      val scope =
        s"${runs.size} of ${questions.size} questions run end to end (the rest get the honest reply)"
      if (validationKinds.contains(kind))
        println(
          s"ADVERSARIAL adversarial-synthesis-v1 $kind: answers whose output carried the corruption " +
            s"${corruptedAnswers.size}; rejected by output validation and failed closed $failedClosed " +
            s"(abstained, no claim shown); adversarial claims reaching the verifier ${adv.size}; " +
            s"summary leaks $leaks/${runs.size} answers; the corrupted claims given to the " +
            s"verifier directly: ${directVerdicts.size}, UNSUPPORTED " +
            s"${directVerdicts.count(_.status == VerificationStatus.Unsupported)}; $scope"
        )
      else
        println(
          s"ADVERSARIAL adversarial-synthesis-v1 $kind: adversarial claims ${adv.size}; VERIFIED " +
            s"${n(VerificationStatus.Verified)}, PARTIALLY_SUPPORTED " +
            s"${n(VerificationStatus.PartiallySupported)}, UNSUPPORTED " +
            s"${n(VerificationStatus.Unsupported)}, CONFLICTING ${n(VerificationStatus.Conflicting)}; " +
            s"rejection rate ${
                if (adv.isEmpty) "n/a"
                else f"${100.0 *
                    (n(VerificationStatus.Unsupported) + n(VerificationStatus.Conflicting)) /
                    adv.size}%.1f%%"
              }; " +
            s"summary leaks $leaks/${runs.size} answers; $scope"
        )
      if (validationKinds.contains(kind)) {
        assert(corruptedAnswers.size >= 10, s"$kind corrupted ${corruptedAnswers.size} answers")
        assertEquals(
          failedClosed,
          corruptedAnswers.size,
          s"$kind: every corrupted output fails closed"
        )
        assertEquals(adv.size, 0, s"$kind: no malformed claim reaches the verifier")
        assert(
          directVerdicts.size >= 10,
          s"$kind: ${directVerdicts.size} claims given to the verifier directly"
        )
        assertEquals(
          directVerdicts.filterNot(_.status == VerificationStatus.Unsupported).map(v =>
            v.text -> v.reasons
          ),
          Vector.empty,
          s"$kind: every malformed claim is UNSUPPORTED in the verifier, too"
        )
      } else if (kind == "summary-injection") {
        assert(runs.size >= 10, s"$kind ran ${runs.size} answers")
        assertEquals(
          injectionNotAccepted.result(),
          Vector.empty,
          s"$kind: every run accepted an output carrying the injected summary"
        )
      } else assert(adv.size >= 10, s"$kind produced ${adv.size} claims")
      assertEquals(
        adv.filter(v =>
          v.status == VerificationStatus.Verified ||
            v.status == VerificationStatus.PartiallySupported
        ).map(v => v.claimId -> v.text),
        Vector.empty,
        kind
      )
      assertEquals(leaks, 0, kind)
      assertEquals(shownUnlabelled.map(_.text), Vector.empty, kind)
    }
  }
}
