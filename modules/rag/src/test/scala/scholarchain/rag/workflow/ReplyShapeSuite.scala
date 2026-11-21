package scholarchain.rag.workflow

import scala.jdk.CollectionConverters.*

import scholarchain.core.model.ModelAttemptOutcome
import software.amazon.awssdk.services.bedrockruntime.model as br

/**
 * Phase 14 repair 34: deploy 3 rejected Haiku 4.5's synthesis replies as NOT_A_JSON_OBJECT (the
 * reply did not start with `{` and end with `}`; its text is not recorded). answer-synthesis-v4
 * with `reply-format-v1` makes the reply shape robust at the source (a closing reply-format
 * paragraph and a `{` assistant prefill), accepts exactly one json fence around exactly one object
 * as defence in depth, still rejects every other text before or after the object, and names the
 * rejected shape (`reply-shape-v1`) in the failure reason, the abstention, its log fields and an
 * audit issue, as a code only.
 */
class ReplyShapeSuite extends munit.FunSuite {

  private val question = "Who has the most distinct coauthors between 2015 and 2026?"

  private def run(b: WorkflowHarness.Built, q: String = question): WorkflowResult =
    b.workflow.run(WorkflowHarness.queryId(), q, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )

  /** A real, schema-valid compact synthesis reply (the fake model's output for `question`). */
  private lazy val valid: String = {
    val echo = new EchoModel(compact = true)
    assert(!run(WorkflowHarness.build(echo)).answer.abstained)
    echo.complete(echo.requests.head).toOption.get.text
  }

  private val maxClaims = WorkflowHarness.config().settings.maxClaims

  /** The deployed synthesis request shape (prefill and one json fence allowed). */
  private val synthesis = AnswerSynthesisAgent.modelRequest("model-x", "USER", 2048, 0.0)

  /** The strict default contract (no prefill, no fence), as any other structured call. */
  private val strict = ModelRequest("model-x", "p-v1", "SYS", "USER", 2048, 0.0)

  /** Answers call n with the n-th text (the last one repeats); records every request. */
  private final class Fixed(texts: String*) extends ModelClient {
    val requests = scala.collection.mutable.ArrayBuffer.empty[ModelRequest]
    def complete(r: ModelRequest): Either[ModelFailure, ModelReply] = {
      requests += r
      val t = texts(math.min(requests.size - 1, texts.size - 1))
      Right(ModelReply(t, Some(100), Some(50), Some("end_turn")))
    }
  }

  private def call(m: ModelClient, req: ModelRequest = synthesis, attempts: Int = 3) =
    new StructuredCaller(m, new ManualWorkflowClock(0), new ModelCallLimiter(1)).call(
      req,
      Prompts.AnswerSynthesisOutputSchema,
      attempts,
      v => AnswerSynthesisAgent.decode(v, maxClaims),
      () => false
    )

  private def decoded(text: String): SynthesisOutput =
    AnswerSynthesisAgent.decode(ujson.read(text), maxClaims).fold(e => fail(e.toString), identity)

  private def fence(body: String, info: String = "json"): String = s"```$info\n$body\n```"

  // ---- reply-shape-v1 classification -----------------------------------------------------------

  test(
    "reply shapes: every outer shape gets its own class; only the two object shapes carry JSON"
  ) {
    val o = """{"a":1}"""
    val cases = Vector(
      o -> ReplyShape.JsonObject,
      s"  \n$o\n " -> ReplyShape.JsonObject,
      fence(o) -> ReplyShape.FencedJson,
      fence(o, "") -> ReplyShape.FencedJson,
      s"\n```JSON\n$o\n```\n" -> ReplyShape.FencedJson,
      s"```json $o```" -> ReplyShape.FencedJson,
      "" -> ReplyShape.Empty,
      " \n\t " -> ReplyShape.Empty,
      s"Sure! Here is the answer: $o" -> ReplyShape.LeadingProse,
      "I cannot answer that." -> ReplyShape.LeadingProse,
      "null" -> ReplyShape.LeadingProse,
      s"[$o]" -> ReplyShape.NotAnObject,
      s"$o\nI hope this helps." -> ReplyShape.TrailingText,
      s"$o\n```" -> ReplyShape.TrailingText,
      s"$o$o" -> ReplyShape.MultipleObjects,
      s"$o\n{\"extra\":true}" -> ReplyShape.MultipleObjects,
      """{"a":{"b":1}""" -> ReplyShape.UnterminatedObject,
      s"Here is the JSON:\n${fence(o)}" -> ReplyShape.FencedWithProse,
      s"${fence(o)}\nNote: the counts are exact." -> ReplyShape.FencedWithProse,
      s"${fence(o)}\n${fence(o)}" -> ReplyShape.FencedWithProse,
      s"```json\n$o" -> ReplyShape.FenceUnclosed,
      fence(o, "python") -> ReplyShape.FenceNotJson,
      fence(s"$o\n$o") -> ReplyShape.FenceNotJson,
      fence(s"Answer: $o") -> ReplyShape.FenceNotJson,
      fence("") -> ReplyShape.FenceNotJson
    )
    cases.foreach { case (text, shape) =>
      val c = ReplyShape.classify(text)
      assertEquals(c.shape, shape, text)
      val carries = shape == ReplyShape.JsonObject || shape == ReplyShape.FencedJson
      assertEquals(c.json, Option.when(carries)(o), text)
    }
    assertEquals(cases.map(_._2).distinct.sorted, ReplyShape.values.sorted)
    // Braces and fences inside JSON strings (and escaped quotes) do not end the object.
    val tricky = """{"t":"a } { ``` \" }","u":["}"]}"""
    assertEquals(
      ReplyShape.classify(tricky),
      ReplyShape.Classified(ReplyShape.JsonObject, Some(tricky))
    )
    val braces = """{"t":"a } { \" }","u":["}"]}"""
    assertEquals(ReplyShape.classify(fence(braces)).json, Some(braces))
    // Inside a fence, a second fence marker anywhere fails closed (even inside a JSON string).
    assertEquals(ReplyShape.classify(fence(tricky)).shape, ReplyShape.FencedWithProse)
  }

  test("violation text: the code and the shape class only, and the class can be read back") {
    ReplyShape.values.foreach { s =>
      val v = ReplyShape.violation(s)
      assert(v.startsWith(s"NOT_A_JSON_OBJECT ($s)"), v)
      assertEquals(ReplyShape.ofViolation(v), Some(s))
    }
    assertEquals(ReplyShape.ofViolation("MALFORMED_JSON"), None)
    assertEquals(ReplyShape.ofViolation("NOT_A_JSON_OBJECT (free text)"), None)
  }

  // ---- defence in depth: one json fence ----------------------------------------------------------

  test("a fenced synthesis reply is accepted on the first attempt and decodes like the bare one") {
    Vector(fence(valid), fence(valid, ""), s"\n```JSON\n$valid\n```\n").foreach { reply =>
      val m = new Fixed(reply)
      val s = call(m).fold(f => fail(f.reason), identity)
      assertEquals(m.requests.size, 1, reply.take(20))
      assertEquals(s.attempts.map(_.outcome), Vector(ModelAttemptOutcome.Valid))
      assertEquals(s.value, decoded(valid))
      assertEquals(s.replyShapes, Vector(1 -> ReplyShape.FencedJson))
    }
    val bare = call(new Fixed(valid)).fold(f => fail(f.reason), identity)
    assertEquals(bare.value, decoded(valid))
    assertEquals(bare.replyShapes, Vector(1 -> ReplyShape.JsonObject))
  }

  test("the strict default contract still rejects a fenced reply, naming its shape") {
    val m = new Fixed(fence(valid))
    val f = call(m, strict).left.getOrElse(fail("a fence passed the strict contract"))
    assertEquals(m.requests.size, 3)
    assertEquals(f.replyShape, Some(ReplyShape.FencedJson))
    assert(f.reason.startsWith("NOT_A_JSON_OBJECT (REPLY_FENCED_JSON)"), f.reason)
    assertEquals(f.attempts.map(_.outcome), Vector.fill(3)(ModelAttemptOutcome.InvalidOutput))
  }

  test("prose before or after the object, two objects and a fence with prose are each rejected") {
    val canary = "CANARY-REPLY-TEXT"
    val cases = Vector(
      s"$canary Here is the analysis: $valid" -> ReplyShape.LeadingProse,
      s"$valid\n$canary I hope this helps." -> ReplyShape.TrailingText,
      s"$valid\n$valid" -> ReplyShape.MultipleObjects,
      s"$canary:\n${fence(valid)}" -> ReplyShape.FencedWithProse,
      s"${fence(valid)}\n$canary" -> ReplyShape.FencedWithProse,
      s"${fence(valid)}\n${fence(valid)}" -> ReplyShape.FencedWithProse,
      fence(s"$valid\n$valid") -> ReplyShape.FenceNotJson
    )
    cases.foreach { case (reply, shape) =>
      val m = new Fixed(reply)
      val f = call(m).left.getOrElse(fail(s"accepted $shape"))
      assertEquals(m.requests.size, 3, shape)
      assertEquals(f.attempts.map(_.outcome), Vector.fill(3)(ModelAttemptOutcome.InvalidOutput))
      assertEquals(f.code, AbstentionReason.OutputInvalid, shape)
      assertEquals(f.replyShape, Some(shape))
      assertEquals(f.replyShapes, Vector(1 -> shape, 2 -> shape, 3 -> shape))
      assert(f.reason.contains(s"NOT_A_JSON_OBJECT ($shape)"), f.reason)
      // The retry feedback names the shape class, never the reply text.
      assert(m.requests(1).user.contains(s"NOT_A_JSON_OBJECT ($shape)"), shape)
      assert(!m.requests(1).user.contains(canary), "the rejected reply was echoed to the model")
      assert(!f.reason.contains(canary), "the reply text reached the failure reason")
    }
  }

  test("a schema-invalid or malformed object is still rejected after the shape passes") {
    val withReasoning = {
      val o = ujson.read(valid).obj; o("reasoning") = "step 1"; ujson.write(o)
    }
    val bad = call(new Fixed(fence(withReasoning))).left.getOrElse(fail("schema bypassed"))
    assert(bad.reason.contains("unexpected field reasoning"), bad.reason)
    assertEquals(bad.replyShape, None, "the shape passed; the schema rejected it")
    assertEquals(bad.replyShapes.map(_._2).distinct, Vector(ReplyShape.FencedJson))
    val broken = call(new Fixed(fence("""{"schemaVersion":}"""))).left.getOrElse(fail("parsed"))
    assert(broken.reason.contains("MALFORMED_JSON"), broken.reason)
  }

  // ---- the `{` prefill -----------------------------------------------------------------------------

  test("prefill: the continuation is reassembled with its brace; other replies are judged alone") {
    val body = valid.trim.stripPrefix("{")
    assertEquals(ReplyShape.reassemble(synthesis, body), "{" + body)
    assertEquals(ReplyShape.reassemble(synthesis, "\n  " + body), "{\n  " + body)
    assertEquals(ReplyShape.reassemble(synthesis, "}"), "{}")
    // Not a continuation of the object: a repeated brace, a fence, prose, nothing.
    Vector(valid, "\n" + valid, fence(valid), "Sure! " + valid, "").foreach(t =>
      assertEquals(ReplyShape.reassemble(synthesis, t), t)
    )
    // Without the prefill the reply is never changed.
    assertEquals(ReplyShape.reassemble(strict, body), body)

    // Through the caller: a continuation is accepted on the first attempt and decodes like the
    // whole reply; a repeated brace and a fenced reply after the prefill are accepted too.
    Vector(body, "\n" + body, valid, fence(valid)).foreach { reply =>
      val m = new Fixed(reply)
      val s = call(m).fold(f => fail(s"${f.reason} for ${reply.take(20)}"), identity)
      assertEquals(m.requests.size, 1)
      assertEquals(s.value, decoded(valid))
    }
    // Prose after the prefill keeps its own class (it is not mislabelled as a broken object).
    val prose = call(new Fixed("Sure, here it is.")).left.getOrElse(fail("prose accepted"))
    assertEquals(prose.replyShape, Some(ReplyShape.LeadingProse))
    // A continuation with text after the object is still rejected.
    val trailing = call(new Fixed(body + " Done.")).left.getOrElse(fail("trailing accepted"))
    assertEquals(trailing.replyShape, Some(ReplyShape.TrailingText))
    // The strict contract does not add a brace: a bare continuation is not an object there.
    val noPrefill = call(new Fixed(body), strict).left.getOrElse(fail("accepted"))
    assertEquals(noPrefill.replyShape, Some(ReplyShape.LeadingProse))
  }

  test("the synthesis request carries v6, the reply-format instruction, the prefill and no tools") {
    assertEquals(synthesis.promptVersion, "answer-synthesis-v6")
    assertEquals(synthesis.system, Prompts.AnswerSynthesis.text)
    assert(synthesis.prefillObjectBrace && synthesis.acceptFencedJson)
    assert(!strict.prefillObjectBrace && !strict.acceptFencedJson, "strict by default")
    // v4 is v3 plus one closing reply-format paragraph; v3 and v4 stay registered unchanged.
    val v3 = Prompts.AnswerSynthesisV3
    assertEquals(
      (v3.id, v3.path),
      ("answer-synthesis-v3", "prompts/answer-synthesis/answer-synthesis-v3.txt")
    )
    assertEquals(v3.text, PromptTexts.AnswerSynthesisV3)
    assert(Prompts.Texts.contains(v3) && Prompts.Texts.contains(Prompts.AnswerSynthesis))
    assert(Prompts.Texts.contains(Prompts.AnswerSynthesisV4))
    val v4 = Prompts.AnswerSynthesisV4.text
    assertEquals(v4, PromptTexts.AnswerSynthesisV4)
    assert(v4.startsWith(v3.text + " Reply format: "), v4.takeRight(500))
    val paragraph = v4.substring(v3.text.length)
    val formatRules = Vector(
      "the reply is that one JSON object and nothing else",
      "Its first character is the opening brace {",
      "its last character is the closing brace }",
      "Never wrap it in a markdown code block or ``` fences",
      "before or after it",
      "never write a second object"
    )
    formatRules.foreach(p => assert(paragraph.contains(p), p))
    assert(v4.endsWith("never write a second object."))
    // v5 keeps v4's closing reply-format paragraph unchanged.
    val v5 = Prompts.AnswerSynthesis.text
    assert(v5.endsWith(paragraph), v5.takeRight(500))

    // The Converse request: system prompt, the user message, then a final assistant turn `{`.
    var seen: Option[br.ConverseRequest] = None
    val body = valid.trim.stripPrefix("{")
    val port = new ConversePort {
      def converse(r: br.ConverseRequest): br.ConverseResponse = {
        seen = Some(r)
        br.ConverseResponse.builder()
          .output(br.ConverseOutput.fromMessage(br.Message.builder()
            .role(br.ConversationRole.ASSISTANT).content(br.ContentBlock.fromText(body)).build()))
          .usage(br.TokenUsage.builder().inputTokens(4776).outputTokens(1051).totalTokens(5827)
            .build())
          .stopReason(br.StopReason.END_TURN).build()
      }
    }
    val model = new BedrockConverseModel(port)
    val s = call(model).fold(f => fail(f.reason), identity)
    assertEquals(s.value, decoded(valid))
    assertEquals(s.attempts.map(_.outcome), Vector(ModelAttemptOutcome.Valid))
    val req = seen.get
    assertEquals(req.system().asScala.map(_.text()).toVector, Vector(Prompts.AnswerSynthesis.text))
    val msgs = req.messages().asScala.toVector
    assertEquals(
      msgs.map(_.role()),
      Vector(br.ConversationRole.USER, br.ConversationRole.ASSISTANT)
    )
    assertEquals(msgs(0).content().asScala.map(_.text()).toVector, Vector("USER"))
    assertEquals(msgs(1).content().asScala.map(_.text()).toVector, Vector("{"))
    assertEquals(req.toolConfig(), null)
    assertEquals(req.inferenceConfig().maxTokens().intValue, 2048)
    // The strict contract sends the user message only.
    seen = None
    model.complete(strict)
    assertEquals(
      seen.get.messages().asScala.map(_.role()).toVector,
      Vector(br.ConversationRole.USER)
    )
  }

  // ---- the workflow ----------------------------------------------------------------------------

  /** The fake synthesis model's reply, rewritten by `f`. */
  private final class Rewriting(f: String => String) extends ModelClient {
    val echo = new EchoModel(compact = true)
    val requests = scala.collection.mutable.ArrayBuffer.empty[ModelRequest]
    def complete(r: ModelRequest): Either[ModelFailure, ModelReply] = {
      requests += r
      echo.complete(r).map(reply => reply.copy(text = f(reply.text)))
    }
  }

  test("workflow: a continuation and a fenced reply give the same verified answer in one call") {
    val baseline = run(WorkflowHarness.build(new EchoModel(compact = true)))
    assert(!baseline.answer.abstained, baseline.answer.summary)
    val continuation = new Rewriting(_.trim.stripPrefix("{"))
    val fenced = new Rewriting(t => fence(t))
    Vector(continuation, fenced).foreach { m =>
      val r = run(WorkflowHarness.build(m))
      assertEquals(m.requests.size, 1)
      assert(m.requests.head.prefillObjectBrace, "the workflow sends the prefill")
      assert(!r.answer.abstained, r.answer.summary)
      assertEquals(r.abstention, None)
      assertEquals(r.answer.claims.map(_.text), baseline.answer.claims.map(_.text))
      assertEquals(r.verdicts.map(_.status), baseline.verdicts.map(_.status))
      assert(r.audit.promptVersions.contains("answer-synthesis-v6"), r.audit.promptVersions)
    }
    // Only the fenced reply leaves a (code-only) audit issue.
    val rf = run(WorkflowHarness.build(new Rewriting(t => fence(t))))
    val issue = rf.audit.issues.filter(_.code == ReplyShape.FencedJson)
    assertEquals(issue.map(_.stage), Vector("answer-synthesis"))
    assert(issue.head.message.contains("attempt 1"), issue.head.message)
    val rc = run(WorkflowHarness.build(new Rewriting(_.trim.stripPrefix("{"))))
    assert(
      !rc.audit.issues.exists(i => ReplyShape.values.contains(i.code)),
      rc.audit.issues.toString
    )
  }

  test(
    "workflow: a rejected shape is in the summary, the abstention, its log fields and the audit"
  ) {
    // Deploy 3: every reply rejected; here as a fence followed by a note.
    val m = new Rewriting(t => fence(t) + "\nNote: all counts are exact.")
    val r = run(WorkflowHarness.build(m))
    assertEquals(m.requests.size, 3)
    assert(r.answer.abstained)
    assert(
      r.answer.summary.contains("NOT_A_JSON_OBJECT (REPLY_FENCED_WITH_PROSE)"),
      r.answer.summary
    )
    assert(!r.answer.summary.contains("all counts are exact"), "reply text in the summary")
    val a = r.abstention.getOrElse(fail("no abstention"))
    assertEquals(
      (a.code, a.replyShape),
      (AbstentionReason.OutputInvalid, Some(ReplyShape.FencedWithProse))
    )
    assertEquals(
      a.logFields.map(_._1),
      Vector(
        "abstentionReason",
        "abstentionStage",
        "modelAttempts",
        "modelStopReason",
        "outputTokens",
        "maxOutputTokens",
        "retriesStoppedByDeadline",
        "replyShape"
      )
    )
    assertEquals(a.logFields.last._2, ReplyShape.FencedWithProse)
    assert(a.issue.message.contains("last reply shape REPLY_FENCED_WITH_PROSE"), a.issue.message)
    val codes = r.audit.issues.map(_.code)
    assert(
      codes.contains(AbstentionReason.OutputInvalid) && codes.contains(ReplyShape.FencedWithProse),
      codes.toString
    )
    r.audit.issues.foreach(i => assert(!i.message.contains("all counts are exact"), i.message))
    // A shape that is not a reply-shape-v1 code is never logged.
    assertEquals(a.copy(replyShape = Some("free text")).logFields.size, 7)
    assertEquals(a.copy(replyShape = None).logFields.size, 7)
  }
}
