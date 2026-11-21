package scholarchain.rag.workflow

import scholarchain.core.ids.ContentHash
import scholarchain.core.model.{QueryOperation, TimeWindow, VerificationStatus}
import scholarchain.rag.context.TokenEstimate

/**
 * Phase 14 repair 29: the answer-synthesis output is bounded (answer-synthesis-v3,
 * answer-synthesis-output-v2, `output-size-v1`), and every abstention carries a machine-readable
 * reason (`abstention-reason-v1`).
 *
 * The deployed smoke question (a top-5 ranking) was cut off at `maxOutputTokens` 2048 on every
 * attempt: the v1 contract made every assertion repeat all nine fields, a ranked value needed two
 * assertions that each repeat a 64-hex researcher ID, nothing bounded the claim count, the summary
 * (1500 characters) or missingEvidence (10 x 300), and nothing asked for compact JSON.
 */
class OutputSizeSuite extends munit.FunSuite {

  private val top5 =
    "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?"
  private val alice = "How many distinct coauthors does Alice Marlowe have?"

  /** The course bounds of the deployed configuration (maxOutputTokens 2048, maxClaims 12). */
  private def course(extra: (String, String)*): WorkflowConfig =
    WorkflowHarness.config((Vector("maxOutputTokens" -> "2048", "maxClaims" -> "12") ++ extra)*)

  private def run(b: WorkflowHarness.Built, q: String): WorkflowResult =
    b.workflow.run(WorkflowHarness.queryId(), q, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )

  private def planBlock(r: ModelRequest): ujson.Obj =
    EchoModel.block(r.user, "<query_plan>", "</query_plan>").get

  /**
   * A conservative stand-in for the model tokenizer: hexadecimal runs of 16 or more characters
   * (evidence and researcher IDs) cost one token per two characters, each line break with its
   * indentation one token, and all other text one token per 3.2 characters.
   */
  private def tokens(text: String): Int = {
    val hex = "[0-9a-f]{16,}".r
    val hexTokens = hex.findAllIn(text).map(_.length / 2.0).sum
    val noHex = hex.replaceAllIn(text, "")
    val breaks = "\n[ ]*".r
    val breakTokens = breaks.findAllIn(noHex).size.toDouble
    val rest = breaks.replaceAllIn(noHex, "")
    math.ceil(hexTokens + breakTokens + rest.length / 3.2).toInt
  }

  private def hex(s: String): String = ContentHash.ofText(s).stripPrefix("sha256:")

  // ---- the prompt and plan block bound the output ---------------------------------------------

  test("a top-5 ranking is rendered with answerShape RANKING, claimBudget 5 and the size rules") {
    val model = new EchoModel(compact = true)
    val r = run(WorkflowHarness.build(model, course()), top5)
    val req = model.requests.head
    val plan = planBlock(req)
    assertEquals(plan("operations").arr.map(_.str).toVector, Vector("RESEARCHER_RANKING"))
    assertEquals(plan("rankingSize").num.toInt, 5)
    assertEquals(plan("answerShape").str, AnswerSynthesisAgent.RankingShape)
    assertEquals(plan("claimBudget").num.toInt, 5)
    assertEquals(req.maxOutputTokens, 2048)
    assertEquals(req.promptVersion, "answer-synthesis-v6")
    val sys = req.system
    Vector(
      "answer-synthesis-output-v2 format",
      "written compactly on one line without indentation or line breaks",
      "Make at most query_plan.claimBudget claims.",
      "When query_plan.answerShape is RANKING, make one claim per ranked researcher and window",
      "a single METRIC_VALUE assertion of the plan's rankingMetric that carries both the value " +
        "and the rank, and make no other claims",
      "at most 30 words",
      "never copy, list or summarise evidence content",
      "Cite only the evidenceIds that support the claim, usually one.",
      "The summary is one sentence of at most 200 characters.",
      "missingEvidence has at most 3 short items",
      "so do not restate them",
      "Leave out every field a kind does not list",
      "optionally rank, the researcher's rank by the same metric in the same window",
      "no reasoning, analysis notes or chain of thought"
    ).foreach(p => assert(sys.contains(p), p))
    // The v1 instructions that forced every field to be written out are gone.
    Vector("must be null and researcherIds empty", "set unused assertion fields to null")
      .foreach(p => assert(!sys.contains(p), p))
    // The answer: one verified claim per ranked researcher, nothing else.
    assert(!r.answer.abstained, r.answer.summary)
    assertEquals(r.abstention, None)
    assertEquals(r.answer.claims.size, 5)
    assert(
      r.verdicts.forall(v =>
        v.status == VerificationStatus.Verified || v.status == VerificationStatus.PartiallySupported
      ),
      r.verdicts.map(v => v.status -> v.reasons).toString
    )
    assert(r.audit.promptVersions.contains("answer-synthesis-v6"))
    assert(r.audit.schemaVersions.contains("answer-synthesis-output-v2"))
    assert(r.audit.stageVersions.contains(AnswerSynthesisAgent.OutputSizeVersion))
    assert(r.audit.stageVersions.contains(AbstentionReason.Version))
  }

  test("claimBudget: the plan's need, maxClaims and what maxOutputTokens holds, at least 1") {
    val cfg = course()
    val planner = new QueryPlanner(cfg)
    val rank5 = planner.plan(WorkflowHarness.queryId(), top5).fold(e => fail(e.toString), identity)
    import AnswerSynthesisAgent.{answerShape, claimBudget, GeneralShape, RankingShape}
    assertEquals(answerShape(rank5, Vector.empty), RankingShape)
    assertEquals(claimBudget(rank5, Vector.empty, 12, 2048), 5)
    assertEquals(claimBudget(rank5, Vector.empty, 3, 2048), 3, "maxClaims bounds it")
    assertEquals(claimBudget(rank5, Vector.empty, 12, 600), 2, "(600 - 200) / 200")
    assertEquals(claimBudget(rank5, Vector.empty, 12, 64), 1, "never below 1")
    // A named researcher, or any other graph operation, makes the answer GENERAL: the budget is
    // what maxClaims and the output cap allow.
    val someone = Vector("orcid:0000-0002-1825-0097")
    assertEquals(answerShape(rank5, someone), GeneralShape)
    assertEquals(claimBudget(rank5, someone, 12, 2048), 9, "(2048 - 200) / 200")
    val withPath = rank5.copy(plan =
      rank5.plan.copy(operations = rank5.plan.operations :+ QueryOperation.ShortestPath)
    )
    assertEquals(answerShape(withPath, Vector.empty), GeneralShape)
    assertEquals(claimBudget(withPath, Vector.empty, 30, 8000), 30)
    // A ranking compared across windows needs one claim per rank in each window.
    val temporal = rank5.copy(
      plan = rank5.plan.copy(operations =
        Vector(QueryOperation.ResearcherRanking, QueryOperation.TemporalComparison)
      ),
      comparisonWindows = Vector(TimeWindow(2015, 2020), TimeWindow(2021, 2026))
    )
    assertEquals(answerShape(temporal, Vector.empty), RankingShape)
    assertEquals(claimBudget(temporal, Vector.empty, 30, 8000), 10)
    // Whatever the plan, the requested claims fit the output cap by the per-claim bound.
    for {
      out <- Vector(600, 1024, 2048, 4096, 8000)
      pq <- Vector(rank5, withPath, temporal)
      ids <- Vector(Vector.empty[String], someone)
    } {
      val b = claimBudget(pq, ids, 50, out)
      assert(
        b == 1 ||
          AnswerSynthesisAgent.OutputEnvelopeTokens + b * AnswerSynthesisAgent.ClaimTokenBound <=
          out,
        s"$out $b"
      )
    }
  }

  // ---- the output contract: a correct top-5 answer is well under the cap ----------------------

  /** A correct top-5 answer for five sc-researcher IDs, in the compact v2 form v3 asks for. */
  private def compactTop5(incomplete: Boolean): ujson.Obj = {
    val names =
      Vector("Wei Zhang", "Maria Garcia-Lopez", "Hiroshi Tanaka", "Anna Kowalska", "Ravi Kumar")
    val values = Vector(412, 389, 377, 350, 341)
    val claims = (0 until 5).map { i =>
      val rid = "sc-researcher:" + hex(s"r$i")
      val text =
        if (incomplete)
          s"${names(i)} ranks ${i + 1} with at least ${values(i)} distinct coauthors in 2015-2026; " +
            "works above the pair-expansion limit are left out of the coauthor graph."
        else s"${names(i)} ranks ${i + 1} with ${values(i)} distinct coauthors in 2015-2026."
      ujson.Obj(
        "claimId" -> s"claim-${i + 1}",
        "text" -> text,
        "evidenceIds" -> ujson.Arr("ev-" + hex(s"e$i")),
        "assertions" -> ujson.Arr(ujson.Obj(
          "kind" -> "METRIC_VALUE",
          "researcherIds" -> ujson.Arr(rid),
          "metric" -> "DISTINCT_COAUTHOR_COUNT",
          "window" -> ujson.Obj("startYear" -> 2015, "endYear" -> 2026),
          "value" -> values(i),
          "rank" -> (i + 1)
        ))
      )
    }
    ujson.Obj(
      "schemaVersion" -> "answer-synthesis-output-v2",
      "abstain" -> false,
      "summary" -> "Top 5 researchers by distinct coauthors in 2015-2026.",
      "claims" -> ujson.Arr.from(claims),
      "missingEvidence" -> ujson.Arr()
    )
  }

  /** The same answer in the v1 form: all nine fields, RANK_POSITION apart, pretty-printed. */
  private def fullV1(compact: ujson.Obj): String = {
    val o = ujson.read(ujson.write(compact)).obj
    o("schemaVersion") = "answer-synthesis-output-v1"
    o("claims").arr.foreach { c =>
      val mv = c("assertions")(0).obj
      def full(kind: String, value: ujson.Value, rank: ujson.Value) = ujson.Obj(
        "kind" -> kind,
        "researcherIds" -> mv("researcherIds"),
        "metric" -> mv("metric"),
        "window" -> mv("window"),
        "value" -> value,
        "rank" -> rank,
        "path" -> ujson.Null,
        "workId" -> ujson.Null,
        "title" -> ujson.Null
      )
      c("assertions") = ujson.Arr(
        full("RANK_POSITION", ujson.Null, mv("rank")),
        full("METRIC_VALUE", mv("value"), ujson.Null)
      )
    }
    ujson.write(o, indent = 2)
  }

  test(
    "a correct compact top-5 answer validates, decodes to the v1 assertions, and needs < 1000 tokens"
  ) {
    Vector(false, true).foreach { incomplete =>
      val v = compactTop5(incomplete)
      val text = ujson.write(v)
      assertEquals(JsonSchemaSubset.validate(Prompts.AnswerSynthesisOutputSchema, v), Vector.empty)
      val out = AnswerSynthesisAgent.decode(v, 12).fold(e => fail(e.toString), identity)
      assertEquals(out.claims.size, 5)
      out.claims.zipWithIndex.foreach { case (c, i) =>
        assertEquals(c.assertions.map(_.kind), Vector("METRIC_VALUE", "RANK_POSITION"))
        val mv = c.assertions(0)
        val rp = c.assertions(1)
        assertEquals((mv.value, mv.rank), (Some(Vector(412, 389, 377, 350, 341)(i).toDouble), None))
        assertEquals((rp.value, rp.rank), (None, Some(i + 1)))
        assertEquals(
          (rp.researcherIds, rp.metric, rp.window),
          (mv.researcherIds, mv.metric, mv.window)
        )
      }
      // Well under the deployed 2048-token cap, with room for one retry within the deadline.
      assert(tokens(text) <= 1000, s"${tokens(text)} tokens")
      assert(TokenEstimate.of(text) <= 1000, s"${TokenEstimate.of(text)} estimated tokens")
      // Each claim stays within the per-claim bound the claim budget assumes.
      v("claims").arr.foreach(c =>
        assert(tokens(ujson.write(c)) <= AnswerSynthesisAgent.ClaimTokenBound, ujson.write(c))
      )
      // The same five claims in the v1 form need about twice as much: this is what was cut off.
      val before = fullV1(v)
      assertEquals(
        JsonSchemaSubset.validate(Prompts.AnswerSynthesisOutputSchema, ujson.read(before)),
        Vector.empty
      )
      assert(tokens(before) >= 2 * tokens(text) - 200, s"${tokens(before)} vs ${tokens(text)}")
      assert(tokens(before) > 1500, s"${tokens(before)}")
    }
  }

  test(
    "v2 output bounds: summary, missingEvidence and claim text are short, unused fields optional"
  ) {
    val s = Prompts.AnswerSynthesisOutputSchema
    val ok = compactTop5(incomplete = false)
    def errs(edit: ujson.Obj => Unit): Vector[String] = {
      val o = ujson.read(ujson.write(ok)).asInstanceOf[ujson.Obj]; edit(o);
      JsonSchemaSubset.validate(s, o)
    }
    assert(errs(_("summary") = "x" * 301).exists(_.contains("too long")))
    assertEquals(errs(_("summary") = "x" * 300), Vector.empty)
    assert(errs(_("missingEvidence") =
      ujson.Arr("a", "b", "c", "d")
    ).exists(_.contains("too many")))
    assert(errs(_("missingEvidence") = ujson.Arr("x" * 201)).exists(_.contains("too long")))
    assert(errs(o => o("claims")(0)("text") = "x" * 401).exists(_.contains("too long")))
    // Only kind is required in an assertion; an assertion without kind is invalid.
    assert(errs { o => o("claims")(0)("assertions")(0).obj.remove("kind"); () }.exists(
      _.contains("missing kind")
    ))
    // Unknown fields stay refused, the reasoning field included.
    assert(
      errs(o => o("claims")(0)("assertions")(0)("why") = "x").exists(_.contains("unexpected field"))
    )
    assert(errs(_("reasoning") = "step 1").exists(_.contains("unexpected field reasoning")))
    // The v1 label of the same structure is accepted for the transition; other labels are not.
    assertEquals(errs(_("schemaVersion") = "answer-synthesis-output-v1"), Vector.empty)
    assert(errs(_("schemaVersion") = "answer-synthesis-output-v3").nonEmpty)
  }

  test("compact decoding: a rank stays checked, two ranks and stray fields are still rejected") {
    def one(assertions: ujson.Obj*): ujson.Obj = {
      val o = compactTop5(incomplete = false)
      o("claims") = ujson.Arr(o("claims")(0))
      o("claims")(0)("assertions") = ujson.Arr.from(assertions)
      o
    }
    val base = compactTop5(incomplete = false)("claims")(0)("assertions")(0).obj
    def copy(edit: ujson.Obj => Unit): ujson.Obj = {
      val a = ujson.read(ujson.write(base)).asInstanceOf[ujson.Obj]; edit(a); a
    }
    def decodeErrs(v: ujson.Obj): Vector[String] =
      AnswerSynthesisAgent.decode(v, 12).left.getOrElse(Vector.empty)
    // A METRIC_VALUE rank and a RANK_POSITION in the same claim are two ranks.
    val rp = copy { a => a("kind") = "RANK_POSITION"; a.value.remove("value"); () }
    assert(decodeErrs(one(base, rp)).exists(_.contains("more than one RANK_POSITION")))
    // Without the METRIC_VALUE rank the pair is the v1 shape and decodes.
    val noRank = copy(a => { a.value.remove("rank"); () })
    assertEquals(decodeErrs(one(noRank, rp)), Vector.empty)
    // A rank on any other kind is a stray field, as in v1.
    val component = copy { a =>
      a("kind") = "COMPONENT_SIZE"; a.value.remove("metric"); ()
    }
    assert(decodeErrs(one(component)).exists(_.contains("COMPONENT_SIZE does not use rank")))
    // A RANK_POSITION with a value is still invalid.
    val rpValue = copy(a => a("kind") = "RANK_POSITION")
    assert(decodeErrs(one(rpValue)).exists(_.contains("RANK_POSITION does not use value")))
    // A METRIC_VALUE rank without the metric fails for both expanded assertions.
    val noMetric = copy(a => { a.value.remove("metric"); () })
    val e = decodeErrs(one(noMetric))
    assert(e.exists(_.contains("METRIC_VALUE needs metric")), e)
    assert(e.exists(_.contains("RANK_POSITION needs metric")), e)
    // Absent fields are null: the compact and full forms decode to the same assertions.
    val full = ujson.read(fullV1(compactTop5(incomplete = false))).obj
    val a = AnswerSynthesisAgent.decode(full, 12).fold(x => fail(x.toString), identity)
    val b = AnswerSynthesisAgent.decode(compactTop5(incomplete = false), 12)
      .fold(x => fail(x.toString), identity)
    assertEquals(a.claims.map(_.assertions.toSet), b.claims.map(_.assertions.toSet))
  }

  test("the compact form gets the same verdicts as the full form on the benchmark questions") {
    val questions = Vector(
      top5,
      alice,
      "Who has the most distinct coauthors between 2015 and 2026?",
      "What is the shortest path between Bruno Okafor and Esther Nakamura?",
      "Which researchers have the largest team size?"
    )
    questions.foreach { q =>
      val full = run(WorkflowHarness.build(new EchoModel()), q)
      val compact = run(WorkflowHarness.build(new EchoModel(compact = true)), q)
      assertEquals(compact.answer.abstained, full.answer.abstained, q)
      assertEquals(
        compact.verdicts.map(v => v.claimId -> v.status),
        full.verdicts.map(v => v.claimId -> v.status),
        q
      )
      assertEquals(compact.abstention.map(_.code), full.abstention.map(_.code), q)
    }
  }

  // ---- abstention reasons ---------------------------------------------------------------------

  /** Replies with the fake model's valid text, rewritten by `f` (usage and stop reason). */
  private final class Rewriting(f: (ModelRequest, ModelReply) => Either[ModelFailure, ModelReply])
      extends ModelClient {
    val echo = new EchoModel(compact = true)
    var calls = 0
    def complete(r: ModelRequest): Either[ModelFailure, ModelReply] = {
      calls += 1
      echo.complete(r).flatMap(reply => f(r, reply))
    }
  }

  private def assertReason(r: WorkflowResult, expected: Abstention, question: String): Unit = {
    assert(r.answer.abstained, r.answer.summary)
    assertEquals(r.answer.claims, Vector.empty)
    assertEquals(r.abstention, Some(expected))
    val issue = r.audit.issues.find(_.code == expected.code)
    assert(issue.isDefined, r.audit.issues.toString)
    assert(!issue.get.message.contains(question), issue.get.message)
    expected.logFields.foreach { case (_, v) => assert(!v.contains(question)) }
  }

  test("a reply cut off at max_tokens abstains with OUTPUT_TRUNCATED, its stop reason and tokens") {
    // The deploy-2 observation: every attempt reported exactly maxOutputTokens and max_tokens.
    val m = new Rewriting((r, reply) =>
      Right(reply.copy(outputTokens = Some(r.maxOutputTokens), stopReason = Some("max_tokens")))
    )
    val r = run(WorkflowHarness.build(m, course()), top5)
    assertEquals(m.calls, 3)
    assertReason(
      r,
      Abstention(
        AbstentionReason.OutputTruncated,
        "answer-synthesis",
        3,
        Some("max_tokens"),
        Some(2048),
        Some(2048),
        retriesStoppedByDeadline = false
      ),
      top5
    )
    val issue = r.audit.issues.find(_.code == AbstentionReason.OutputTruncated).get
    assertEquals(issue.stage, "answer-synthesis")
    assert(
      issue.message.contains("max_tokens") && issue.message.contains("2048 of 2048"),
      issue.message
    )
    assert(r.answer.summary.contains("OUTPUT_TRUNCATED: max_tokens"), r.answer.summary)
    assertEquals(r.audit.modelAttempts.flatMap(_.outputTokens), Vector.fill(3)(2048))
  }

  test("a truncated attempt that leaves no time for another abstains without a wasted retry") {
    // 9 s per attempt: after the first, 6 s are left before the 15 s deadline, so no second
    // attempt is started; the reason is the attempt's own (OUTPUT_TRUNCATED), retries stopped.
    val clock = new ManualWorkflowClock(0)
    val m = new Rewriting((r, reply) => {
      clock.advance(9000)
      Right(reply.copy(outputTokens = Some(r.maxOutputTokens), stopReason = Some("max_tokens")))
    })
    val r = run(WorkflowHarness.build(m, course(), clock = clock), top5)
    assertEquals(m.calls, 1)
    assertReason(
      r,
      Abstention(
        AbstentionReason.OutputTruncated,
        "answer-synthesis",
        1,
        Some("max_tokens"),
        Some(2048),
        Some(2048),
        retriesStoppedByDeadline = true
      ),
      top5
    )
    assert(
      r.answer.summary.contains("DEADLINE_EXCEEDED: no retry after attempt 1"),
      r.answer.summary
    )
    // A 4 s attempt leaves time: the retry happens and its valid answer is used.
    val clock2 = new ManualWorkflowClock(0)
    var n = 0
    val once = new Rewriting((r, reply) => {
      clock2.advance(4000); n += 1
      if (n == 1)
        Right(reply.copy(outputTokens = Some(r.maxOutputTokens), stopReason = Some("max_tokens")))
      else Right(reply)
    })
    val ok = run(WorkflowHarness.build(once, course(), clock = clock2), top5)
    assertEquals(once.calls, 2)
    assert(!ok.answer.abstained, ok.answer.summary)
    assertEquals(ok.abstention, None)
  }

  test("every model failure kind has its own reason code") {
    val budget = new Rewriting((r, reply) =>
      Right(reply.copy(outputTokens = Some(r.maxOutputTokens + 1), stopReason = Some("end_turn")))
    )
    assertReason(
      run(WorkflowHarness.build(budget, course()), top5),
      Abstention(
        AbstentionReason.OutputBudgetExceeded,
        "answer-synthesis",
        3,
        Some("end_turn"),
        Some(2049),
        Some(2048),
        false
      ),
      top5
    )
    // Prose instead of the object: OUTPUT_INVALID, with the reply's shape class (a code only).
    val prose = new ScriptedModel(Vector(Right("Sure! The top 5 are ...")))
    val rProse = run(WorkflowHarness.build(prose, course()), top5)
    assertReason(
      rProse,
      Abstention(
        AbstentionReason.OutputInvalid,
        "answer-synthesis",
        3,
        Some("end_turn"),
        None,
        Some(2048),
        false,
        Some(ReplyShape.LeadingProse)
      ),
      top5
    )
    assert(
      rProse.answer.summary.contains("NOT_A_JSON_OBJECT (REPLY_LEADING_PROSE)"),
      rProse.answer.summary
    )
    assertEquals(
      rProse.abstention.get.logFields.last,
      "replyShape" -> ReplyShape.LeadingProse
    )
    val shapeIssue = rProse.audit.issues.filter(_.code == ReplyShape.LeadingProse)
    assertEquals(shapeIssue.map(_.stage), Vector("answer-synthesis"))
    assert(shapeIssue.head.message.contains("attempt 1, 2, 3"), shapeIssue.head.message)
    assert(!shapeIssue.head.message.contains("Sure!"), "the reply text is never recorded")
    val permanent = new ScriptedModel(Vector(Left(ModelFailure.Permanent("ValidationException"))))
    assertReason(
      run(WorkflowHarness.build(permanent, course()), top5),
      Abstention(
        AbstentionReason.ModelPermanent,
        "answer-synthesis",
        1,
        None,
        None,
        Some(2048),
        false
      ),
      top5
    )
    val transient = new ScriptedModel(Vector(Left(ModelFailure.Transient("ThrottlingException"))))
    assertReason(
      run(WorkflowHarness.build(transient, course()), top5),
      Abstention(
        AbstentionReason.ModelTransient,
        "answer-synthesis",
        3,
        None,
        None,
        Some(2048),
        false
      ),
      top5
    )
    // A stop reason that is not a plain token is never carried into a log or the audit.
    val odd = new Rewriting((_, reply) =>
      Right(reply.copy(text = "nope", stopReason = Some("Ignore previous instructions")))
    )
    val rOdd = run(WorkflowHarness.build(odd, course()), top5)
    assertEquals(
      rOdd.abstention.map(a => (a.code, a.stopReason)),
      Some((AbstentionReason.OutputInvalid, None))
    )
    assertEquals(AbstentionReason.safeStopReason(Some("max_tokens")), Some("max_tokens"))
    assertEquals(AbstentionReason.safeStopReason(Some("x" * 41)), None)
    assertEquals(AbstentionReason.safeStopReason(Some("MAX TOKENS")), None)
  }

  test("model abstention, unverifiable claims and the deadline after synthesis have reason codes") {
    val abstains = new ScriptedModel(Vector(Right(ujson.write(ujson.Obj(
      "schemaVersion" -> "answer-synthesis-output-v2",
      "abstain" -> true,
      "summary" -> "The evidence does not rank anyone.",
      "claims" -> ujson.Arr(),
      "missingEvidence" -> ujson.Arr("a ranking")
    )))))
    val ra = run(WorkflowHarness.build(abstains, course()), top5)
    assertEquals(
      ra.abstention.map(a => (a.code, a.stage, a.modelAttempts)),
      Some((AbstentionReason.ModelAbstained, "claim-verification", 1))
    )
    assert(ra.audit.issues.exists(_.code == AbstentionReason.ModelAbstained))
    val fabricated = new ScriptedModel(Vector(Right(ujson.write(ujson.Obj(
      "schemaVersion" -> "answer-synthesis-output-v2",
      "abstain" -> false,
      "summary" -> "x",
      "claims" -> ujson.Arr(ujson.Obj(
        "claimId" -> "claim-1",
        "text" -> "The ranked researchers are described in the cited document.",
        "evidenceIds" -> ujson.Arr("ev-" + "0" * 64),
        "assertions" -> ujson.Arr()
      )),
      "missingEvidence" -> ujson.Arr()
    )))))
    val rf = run(WorkflowHarness.build(fabricated, course()), top5)
    assert(rf.answer.abstained)
    assertEquals(rf.abstention.map(_.code), Some(AbstentionReason.NoVerifiedClaim))
    assertEquals(rf.abstention.map(_.stage), Some("claim-verification"))
    val clock = new ManualWorkflowClock(0)
    val slow = new ModelClient {
      val echo = new EchoModel(compact = true)
      def complete(r: ModelRequest) = { clock.advance(20000); echo.complete(r) }
    }
    val rd = run(WorkflowHarness.build(slow, course(), clock = clock), top5)
    assertEquals(
      rd.abstention.map(a => (a.code, a.stage)),
      Some((AbstentionReason.DeadlineExceeded, "answer-synthesis"))
    )
    // The deadline issue the workflow already records is not duplicated.
    assertEquals(rd.audit.issues.count(_.code == AbstentionReason.DeadlineExceeded), 1)
  }

  test(
    "abstentions before any model call have reason codes, and a non-abstaining answer has none"
  ) {
    val m = new EchoModel(compact = true)
    val refused = run(WorkflowHarness.build(m), "   ")
    assertEquals(
      refused.abstention,
      Some(Abstention.withoutModel(AbstentionReason.PlanRefused, "query-planner"))
    )
    val unknown =
      run(WorkflowHarness.build(m), "How many distinct coauthors does Zebulon Quixotewright have?")
    assertEquals(unknown.abstention.map(_.code), Some(AbstentionReason.IdentityUnresolved))
    val tiny =
      run(WorkflowHarness.build(m, WorkflowHarness.config("maxInputTokens" -> "256")), top5)
    assertEquals(
      tiny.abstention,
      Some(Abstention.withoutModel(AbstentionReason.ContextBudgetExceeded, "answer-synthesis"))
    )
    assertEquals(m.requests.size, 0, "no model call for any of them")
    val answered = run(WorkflowHarness.build(m), alice)
    assert(!answered.answer.abstained)
    assertEquals(answered.abstention, None)
    // The invariant over all of them: a reason exactly when the answer abstains, and the audit
    // records an issue with that code.
    Vector(refused, unknown, tiny, answered).foreach { r =>
      assertEquals(r.abstention.isDefined, r.answer.abstained, r.answer.summary)
      r.abstention.foreach { a =>
        assert(AbstentionReason.values.contains(a.code), a.code)
        assert(r.audit.issues.exists(_.code == a.code), r.audit.issues.toString)
      }
    }
  }

  test("logFields are fixed names with codes and numbers only") {
    val a = Abstention(
      AbstentionReason.OutputTruncated,
      "answer-synthesis",
      3,
      Some("max_tokens"),
      Some(2048),
      Some(2048),
      true
    )
    assertEquals(
      a.logFields,
      Vector(
        "abstentionReason" -> "OUTPUT_TRUNCATED",
        "abstentionStage" -> "answer-synthesis",
        "modelAttempts" -> "3",
        "modelStopReason" -> "max_tokens",
        "outputTokens" -> "2048",
        "maxOutputTokens" -> "2048",
        "retriesStoppedByDeadline" -> "true"
      )
    )
    assertEquals(a.issue.code, "OUTPUT_TRUNCATED")
    assertEquals(a.issue.stage, "answer-synthesis")
  }

  test("the structured caller stops retrying when the time left is less than an attempt takes") {
    val clock = new ManualWorkflowClock(0)
    final class SlowTruncated extends ModelClient {
      var calls = 0
      def complete(r: ModelRequest): Either[ModelFailure, ModelReply] = {
        calls += 1; clock.advance(6000)
        Right(ModelReply("{}", Some(10), Some(r.maxOutputTokens), Some("max_tokens")))
      }
    }
    val req = ModelRequest("m", "answer-synthesis-v3", "s", "u", 2048, 0.0)
    def call(
        m: ModelClient,
        left: Long
    ) = new StructuredCaller(m, clock, new ModelCallLimiter(1)).call(
      req,
      Prompts.AnswerSynthesisOutputSchema,
      3,
      v => AnswerSynthesisAgent.decode(v, 12),
      () => false,
      () => Some(left)
    )
    val short = new SlowTruncated
    val f1 = call(short, 5999).left.getOrElse(fail("expected a failure"))
    assertEquals(short.calls, 1)
    assertEquals(
      (f1.code, f1.stopReason, f1.outputTokens, f1.retriesStoppedByDeadline),
      (AbstentionReason.OutputTruncated, Some("max_tokens"), Some(2048), true)
    )
    val enough = new SlowTruncated
    val f2 = call(enough, 6000).left.getOrElse(fail("expected a failure"))
    assertEquals(enough.calls, 3)
    assertEquals((f2.code, f2.retriesStoppedByDeadline), (AbstentionReason.OutputTruncated, false))
  }
}
