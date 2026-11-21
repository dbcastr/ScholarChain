package scholarchain.rag.workflow

import scholarchain.core.ids.VersionLabel
import scholarchain.rag.context.{PromptFragments, RepoFiles, TokenEstimate}
import software.amazon.awssdk.services.bedrockruntime.model as br

/**
 * Structured model output: schema validation before use, the bounded retry policy, fail-closed
 * behaviour, token and context budgets, the workflow deadline, the Bedrock Converse adapter, and
 * the versioned prompt and schema files.
 */
class ModelOutputSuite extends munit.FunSuite {

  private val question = "Who has the most distinct coauthors between 2015 and 2026?"
  private def run(b: WorkflowHarness.Built, q: String = question): WorkflowResult =
    b.workflow.run(WorkflowHarness.queryId(), q, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )

  /** Returns `bad` for the first `n` calls, then the fake synthesis model's output. */
  private final class FlakyModel(n: Int, bad: ModelRequest => Either[ModelFailure, ModelReply])
      extends ModelClient {
    val echo = new EchoModel()
    val requests = scala.collection.mutable.ArrayBuffer.empty[ModelRequest]
    def complete(r: ModelRequest): Either[ModelFailure, ModelReply] = {
      requests += r
      if (requests.size <= n) bad(r) else echo.complete(r)
    }
  }
  private def text(t: String): ModelRequest => Either[ModelFailure, ModelReply] =
    _ => Right(ModelReply(t, None, None, Some("end_turn")))

  test("malformed output is retried within the bound with violation codes only, then used") {
    val m = new FlakyModel(1, text("Sure! Here is the answer: carmen"))
    val r = run(WorkflowHarness.build(m))
    assertEquals(m.requests.size, 2)
    assert(!r.answer.abstained)
    assertEquals(r.audit.modelAttempts.map(_.outcome.wire), Vector("INVALID_OUTPUT", "VALID"))
    assertEquals(r.audit.modelAttempts.map(_.attempt), Vector(1, 2))
    assert(m.requests(1).user.contains("<previous_output_rejected>NOT_A_JSON_OBJECT"))
    assert(
      !m.requests(1).user.contains("Sure! Here is the answer"),
      "failing output is never echoed"
    )
  }

  test(
    "N1: unused assertion fields and pooled counts are output errors: retried, then fail closed"
  ) {

    val alice = "How many distinct coauthors does Alice Marlowe have?"

    /**
     * The honest output with a path on its first lone METRIC_VALUE, or two counts in one claim. (A
     * rank on a METRIC_VALUE is the compact form of its RANK_POSITION in
     * answer-synthesis-output-v2, see OutputSizeSuite.)
     */
    def corrupted(how: String): ModelRequest => Either[ModelFailure, ModelReply] = r =>
      new EchoModel().complete(r).map { reply =>
        val o = ujson.read(reply.text).obj
        val claims = o("claims").arr
        val i = claims.indexWhere(c =>
          c("assertions").arr.map(_("kind").str).toVector == Vector("METRIC_VALUE")
        )
        assert(i >= 0, "precondition: a claim with one METRIC_VALUE")
        val mv = claims(i)("assertions")(0).obj
        how match {
          case "path" =>
            mv("path") = ujson.Arr("orcid:0000-0002-1825-0097", "orcid:0000-0001-5109-3700")
          case _ =>
            val second = ujson.read(ujson.write(mv)).obj
            second("metric") = "PUBLICATION_COUNT"
            claims(i)("assertions").arr += second
        }
        reply.copy(text = ujson.write(o))
      }
    Vector(
      "path" -> "METRIC_VALUE does not use path (it must be null)",
      "two counts" -> "a claim may state at most one count"
    ).foreach { case (how, why) =>
      // Once malformed, then valid: the retry carries the violation and the answer is used.
      val once = new FlakyModel(1, corrupted(how))
      val r1 = run(WorkflowHarness.build(once), alice)
      assertEquals(once.requests.size, 2, how)
      assert(once.requests(1).user.contains(why), once.requests(1).user.takeRight(400))
      assertEquals(r1.audit.modelAttempts.map(_.outcome.wire), Vector("INVALID_OUTPUT", "VALID"))
      assert(!r1.answer.abstained)
      // Always malformed: fails closed after the bound, with no claim shown.
      val always = new FlakyModel(100, corrupted(how))
      val r2 = run(WorkflowHarness.build(always), alice)
      assertEquals(always.requests.size, 3, how)
      assert(r2.answer.abstained && r2.answer.claims.isEmpty, how)
      assert(r2.answer.summary.contains("SYNTHESIS_FAILED"), r2.answer.summary)
    }
  }

  test("output that never validates fails closed after 1 + operations.maxWorkflowRetries calls") {
    val cfg = WorkflowHarness.config()
    assertEquals(cfg.maxModelAttempts, 3)
    val m = new FlakyModel(100, text("{\"schemaVersion\":\"answer-synthesis-output-v1\"}"))
    val r = run(WorkflowHarness.build(m))
    assertEquals(m.requests.size, 3)
    assert(r.answer.abstained)
    assertEquals(r.answer.claims, Vector.empty)
    assert(r.answer.summary.contains("SYNTHESIS_FAILED"))
    assertEquals(r.audit.modelAttempts.map(_.outcome.wire), Vector.fill(3)("INVALID_OUTPUT"))
    assertEquals(r.audit.modelIds, Vector(cfg.synthesisModelId))
    assertEquals(r.answer.provenance.modelIds, Vector(cfg.synthesisModelId))
  }

  test("retries come from operations.maxWorkflowRetries (0..3) and stop once the deadline passes") {
    import scholarchain.core.config.OperationsConfig
    assertEquals(
      (OperationsConfig.MinWorkflowRetries, OperationsConfig.MaxWorkflowRetries),
      (0, 3)
    )
    // Every value of the core range is honoured exactly: 1 + maxWorkflowRetries calls.
    (0 to 3).foreach { n =>
      val c = WorkflowHarness.config("maxWorkflowRetries" -> n.toString)
      assertEquals((c.maxRetries, c.maxModelAttempts), (n, n + 1))
      val never = new FlakyModel(100, text("{}"))
      val r = run(WorkflowHarness.build(never, c))
      assertEquals(never.requests.size, n + 1, s"maxWorkflowRetries $n")
      assert(r.answer.abstained && r.answer.summary.contains("SYNTHESIS_FAILED"))
      assertEquals(r.audit.modelAttempts.map(_.attempt), (1 to n + 1).toVector)
    }
    // Above the core range the configuration is refused, so no hidden cap is needed.
    Vector("4", "-1", "1000").foreach { v =>
      val refused = scala.util.Try(WorkflowHarness.config("maxWorkflowRetries" -> v))
      assert(
        refused.failed.toOption.exists(_.getMessage.contains("operations.maxWorkflowRetries")),
        s"$v: $refused"
      )
    }
    // A hand-built configuration outside the range is refused by WorkflowConfig too.
    val base = WorkflowHarness.scholarChainConfig()
    val hand = base.copy(operations = base.operations.copy(maxWorkflowRetries = 4))
    assert(
      WorkflowConfig.from(hand, WorkflowHarness.binding).left.exists(_.contains("0..3")),
      "WorkflowConfig re-checks the core range"
    )

    // Each attempt takes 6 s of monotonic time. After the second (12 s), 3 s are left before the
    // 15 s deadline, less than an attempt takes, so no third attempt is started (it would end after
    // the deadline, where its output is discarded): the configured four attempts
    // (maxWorkflowRetries = 3) are never all made.
    val three = WorkflowHarness.config("maxWorkflowRetries" -> "3")
    assertEquals(three.deadlineMs, 15000L)
    val clock = new ManualWorkflowClock(0)
    val slow = new FlakyModel(
      100,
      _ => { clock.advance(6000); Right(ModelReply("{}", None, None, Some("end_turn"))) }
    )
    val r = run(WorkflowHarness.build(slow, three, clock = clock))
    assertEquals(slow.requests.size, 2)
    assert(r.answer.abstained && r.answer.summary.contains("DEADLINE_EXCEEDED"), r.answer.summary)
    assertEquals(r.audit.modelAttempts.size, 2)
    assertEquals(r.audit.modelAttempts.map(_.latencyMs), Vector.fill(2)(6000L))
    assert(r.answer.summary.contains("3000 ms left"), r.answer.summary)
    assert(r.abstention.exists(_.retriesStoppedByDeadline), r.abstention.toString)
  }

  test("ragRuntime bounds come from configuration and are re-checked") {
    val c = WorkflowHarness.config()
    assertEquals(c.settings, scholarchain.rag.RagFixtures.config.ragRuntime)
    assertEquals(c.settings.maxInputTokens, 60000)
    assertEquals(WorkflowHarness.config("maxClaims" -> "7").settings.maxClaims, 7)
    val base = WorkflowHarness.scholarChainConfig()
    val bad = base.copy(ragRuntime = base.ragRuntime.copy(maxPaths = 0, semanticTopKPerIndex = 11))
    val refused = WorkflowConfig.from(bad, WorkflowHarness.binding)
    assert(refused.left.exists(e => e.contains("ragRuntime.maxPaths")), refused.toString)
    assert(refused.left.exists(e => e.contains("semanticTopKPerIndex")), refused.toString)
    val other = base.copy(entityResolution = base.entityResolution.copy(policyVersion = "er-v2"))
    val cfg2 = WorkflowConfig.from(other, WorkflowHarness.binding).toOption.get
    assert(NameIndexDirectory.of(WorkflowWorld.nameIndex, cfg2).isLeft, "index of another policy")
  }

  test("a reasoning field, prose around a fence, truncation and budget overruns are rejected") {
    val echo = new EchoModel()
    val r0 = run(WorkflowHarness.build(echo))
    val valid = ujson.read(echo.complete(echo.requests.head).toOption.get.text).obj
    val withReasoning = {
      val o = ujson.read(ujson.write(valid)).obj; o("reasoning") = "step 1: think hard";
      ujson.write(o)
    }
    // One bare json fence is allowed by reply-format-v1 (ReplyShapeSuite); prose around it is not.
    val fenced = "Here is the JSON:\n```json\n" + ujson.write(valid) + "\n```"
    val cases = Vector[(String, ModelRequest => Either[ModelFailure, ModelReply])](
      "SCHEMA: $: unexpected field reasoning" -> text(withReasoning),
      "NOT_A_JSON_OBJECT (REPLY_FENCED_WITH_PROSE)" -> text(fenced),
      "OUTPUT_TRUNCATED" ->
        (_ => Right(ModelReply(ujson.write(valid), None, Some(10), Some("max_tokens")))),
      "OUTPUT_BUDGET_EXCEEDED" ->
        (r => Right(ModelReply(ujson.write(valid), None, Some(r.maxOutputTokens + 1), None)))
    )
    cases.foreach { case (code, bad) =>
      val m = new FlakyModel(1, bad)
      val r = run(WorkflowHarness.build(m))
      assert(m.requests(1).user.contains(code), s"$code: ${m.requests(1).user.takeRight(300)}")
      assert(!r.answer.abstained)
      assert(!ujson.write(upickle.default.writeJs(r.answer)).contains("step 1: think hard"))
    }
    assert(!r0.answer.abstained)
  }

  test("permanent model failures stop at once; transient ones use the same bound") {
    val permanent = new FlakyModel(100, _ => Left(ModelFailure.Permanent("ValidationException")))
    val r = run(WorkflowHarness.build(permanent))
    assertEquals(permanent.requests.size, 1)
    assert(r.answer.abstained && r.answer.summary.contains("MODEL_PERMANENT"))
    val transient = new FlakyModel(1, _ => Left(ModelFailure.Transient("ThrottlingException")))
    assert(!run(WorkflowHarness.build(transient)).answer.abstained)
    assertEquals(transient.requests.size, 2)
    val always = new FlakyModel(100, _ => Left(ModelFailure.Transient("ThrottlingException")))
    assert(run(WorkflowHarness.build(always)).answer.abstained)
    assertEquals(always.requests.size, 3)
  }

  test("the prompt must fit maxInputTokens: semantic context is dropped first, else no call") {
    val tiny = new EchoModel()
    val r = run(WorkflowHarness.build(
      tiny,
      WorkflowHarness.config("maxInputTokens" -> "256")
    ))
    assert(r.answer.abstained && r.answer.summary.contains("CONTEXT_BUDGET_EXCEEDED"))
    assert(tiny.requests.isEmpty)

    // A resolved researcher, so the profile index is queried and a semantic block exists.
    val full = run(WorkflowHarness.build(), "How many distinct coauthors does Alice Marlowe have?")
    assert(full.semanticBlock.isDefined)
    val built = BuiltEvidence(full.bundle, full.graphBlock.get, full.semanticBlock, Vector.empty)
    val agent0 = new AnswerSynthesisAgent(
      new StructuredCaller(new EchoModel(), new ManualWorkflowClock(0), new ModelCallLimiter(1)),
      WorkflowHarness.config()
    )
    val names = Facts.names(EvidenceBuilder.facts(full.bundle).values.toVector)
    def est(sem: Boolean) = TokenEstimate.of(Prompts.AnswerSynthesis.text) + TokenEstimate.of(
      agent0.userMessage(
        question,
        full.planned.get,
        names,
        Vector.empty,
        built,
        if (sem) full.semanticBlock else None,
        Vector.empty
      )
    )
    val (withSem, without) = (est(true), est(false))
    assert(without < withSem)
    val mid =
      WorkflowHarness.config("maxInputTokens" -> ((withSem + without) / 2).toString)
    val model = new EchoModel()
    val agent =
      new AnswerSynthesisAgent(
        new StructuredCaller(model, new ManualWorkflowClock(0), new ModelCallLimiter(1)),
        mid
      )
    val s = agent
      .synthesize(question, full.planned.get, names, Vector.empty, built, Vector.empty, () => false)
      .fold(f => fail(f.toString), identity)
    assert(!s.semanticIncluded)
    assertEquals(s.promptVersions, Vector(Prompts.AnswerSynthesis.id))
    assert(!model.requests.head.user.contains("<semantic_context"))
    assert(s.inputTokenEstimate <= mid.settings.maxInputTokens)
  }

  test("graph evidence budgets: item and token caps, with omitted evidence reported") {
    val items = run(WorkflowHarness.build(cfg =
      WorkflowHarness.config("maxGraphEvidenceItems" -> "2")
    ))
    assertEquals(items.bundle.graphEvidence.size, 2)
    assert(items.audit.omittedEvidenceIds.nonEmpty)
    assert(items.answer.summary.contains("left out by the evidence budget"))
    val tokens = run(WorkflowHarness.build(cfg =
      WorkflowHarness.config("maxGraphEvidenceTokens" -> "700")
    ))
    val block = tokens.graphBlock.get
    assert(block.estimatedTokens <= 700 && block.truncated && block.omittedEvidenceIds.nonEmpty)
    assertEquals(GraphEvidenceBlock.estimate(block), block.estimatedTokens)
  }

  test("the workflow deadline fails closed") {
    val clock = new ManualWorkflowClock(0)
    val slow = new ModelClient {
      val echo = new EchoModel()
      def complete(r: ModelRequest) = { clock.advance(20000); echo.complete(r) }
    }
    val r = run(WorkflowHarness.build(slow, clock = clock))
    assert(r.answer.abstained && r.answer.summary.contains("deadline"))
    assert(r.audit.issues.exists(_.code == "DEADLINE_EXCEEDED"))
    assert(r.audit.latencyMs >= 20000)
  }

  // ---- Bedrock Converse adapter (offline, fake port) --------------------------------------------

  test("the Converse adapter sends system, user and bounds, and reads only text and usage") {
    var seen: Option[br.ConverseRequest] = None
    val port = new ConversePort {
      def converse(r: br.ConverseRequest): br.ConverseResponse = {
        seen = Some(r)
        br.ConverseResponse.builder()
          .output(
            br.ConverseOutput.fromMessage(br.Message.builder().role(br.ConversationRole.ASSISTANT)
              .content(br.ContentBlock.fromText("{\"a\":"), br.ContentBlock.fromText("1}")).build())
          )
          .usage(br.TokenUsage.builder().inputTokens(11).outputTokens(7).totalTokens(18).build())
          .stopReason(br.StopReason.END_TURN).build()
      }
    }
    val reply = new BedrockConverseModel(port)
      .complete(ModelRequest("model-x", "answer-synthesis-v1", "SYS", "USER", 321, 0.0))
      .fold(f => fail(f.toString), identity)
    assertEquals(reply, ModelReply("{\"a\":1}", Some(11), Some(7), Some("end_turn")))
    val req = seen.get
    assertEquals(req.modelId(), "model-x")
    assertEquals(req.system().get(0).text(), "SYS")
    assertEquals(req.messages().get(0).content().get(0).text(), "USER")
    assertEquals(req.messages().get(0).role(), br.ConversationRole.USER)
    assertEquals(req.inferenceConfig().maxTokens().intValue, 321)
    assertEquals(req.inferenceConfig().temperature().floatValue, 0.0f)
    def failing(e: Throwable) = new BedrockConverseModel(new ConversePort {
      def converse(r: br.ConverseRequest): br.ConverseResponse = throw e
    }).complete(ModelRequest("m", "p-v1", "s", "u", 64, 0.0))
    assert(
      failing(br.ThrottlingException.builder().message("slow").build()).left.exists(_.retryable)
    )
    assert(
      failing(br.ValidationException.builder().message("bad").build()).left.exists(!_.retryable)
    )
  }

  // ---- schema subset and prompt registry --------------------------------------------------------

  test("the schema validator enforces types, enums, patterns, required and closed objects") {
    val s = Prompts.AnswerSynthesisOutputSchema
    val ok = ujson.Obj(
      "schemaVersion" -> "answer-synthesis-output-v1",
      "abstain" -> true,
      "summary" -> "x",
      "claims" -> ujson.Arr(),
      "missingEvidence" -> ujson.Arr()
    )
    assertEquals(JsonSchemaSubset.validate(s, ok), Vector.empty)
    def bad(edit: ujson.Obj => Unit) = {
      val o = ujson.read(ujson.write(ok)).asInstanceOf[ujson.Obj]; edit(o);
      JsonSchemaSubset.validate(s, o)
    }
    val noSummary = bad(o => { o.value.remove("summary"); () })
    assert(noSummary.exists(_.contains("missing summary")), noSummary.toString)
    assert(bad(_("abstain") = "yes").exists(_.contains("wrong type")))
    assert(bad(_("schemaVersion") = "v2").exists(_.contains("not an allowed value")))
    assert(bad(_("claims") =
      ujson.Arr(ujson.Obj(
        "claimId" -> "bad id",
        "text" -> "t",
        "evidenceIds" -> ujson.Arr("ev-x"),
        "assertions" -> ujson.Arr()
      ))
    ).size >= 2)
    assert(bad(_("summary") = "x" * 1501).exists(_.contains("too long")))
  }

  test("prompt and schema files are versioned, byte-identical to their runtime copies, CoT-free") {
    (Prompts.Texts :+ PromptFragments.SemanticContextPreamble).foreach { f =>
      assertEquals(RepoFiles.read(f.path), f.text + "\n", f.path)
      assert(VersionLabel.isValid(f.id), f.id)
      assert(f.path.endsWith(s"/${f.id}.txt"), f.path)
    }
    Prompts.Schemas.foreach { case (path, runtime) =>
      assertEquals(RepoFiles.read(path), runtime + "\n", path)
      val schema = ujson.read(runtime)
      val version = path.split('/').last.stripSuffix(".schema.json")
      assert(VersionLabel.isValid(version))
      assert(schema("$id").str.endsWith(version))
      assert(
        JsonSchemaSubset.keywords(schema).subsetOf(JsonSchemaSubset.Keywords),
        (JsonSchemaSubset.keywords(schema) -- JsonSchemaSubset.Keywords).toString
      )
    }
    val out = Prompts.AnswerSynthesisOutputSchema
    assertEquals(
      out("properties")("schemaVersion")("enum").arr.map(_.str).toVector,
      Prompts.AcceptedOutputSchemaLabels
    )
    assertEquals(
      Prompts.AcceptedOutputSchemaLabels.head,
      Prompts.AnswerSynthesisOutputSchemaVersion
    )
    val kinds = out("$defs")("assertion")("properties")("kind")("enum").arr.map(_.str).toSet
    assertEquals(
      kinds,
      AssertionKinds.Pairwise ++ Set(
        "METRIC_VALUE",
        "RANK_POSITION",
        "PATH",
        "COMPONENT_SIZE",
        "COMMUNITY_SIZE",
        "CROSS_COMMUNITY_COAUTHORS",
        "NEIGHBOR_COMMUNITIES",
        "PUBLICATION",
        "IDENTITY"
      )
    )
    val metrics =
      out("$defs")("assertion")("properties")("metric")("enum").arr.flatMap(_.strOpt).toSet
    assertEquals(metrics, scholarchain.core.model.CollaborationMetric.values.map(_.wire).toSet)
    assert(!out.toString.toLowerCase.contains("reasoning\":"), "no reasoning field in the schema")
    val sys = Prompts.AnswerSynthesis.text.toLowerCase
    assert(sys.contains("no reasoning") && sys.contains("chain of thought"))
    Vector("step by step", "think aloud", "show your work", "explain your reasoning").foreach(p =>
      assert(!sys.contains(p), p)
    )
  }

  test("graph evidence blocks of real runs validate against graph-evidence-v2") {
    val r = run(
      WorkflowHarness.build(),
      "What is the shortest path between Bruno Okafor and Esther Nakamura?"
    )
    val enc = GraphEvidenceBlock.encode(r.graphBlock.get)
    val json = ujson.read(enc.stripPrefix(GraphEvidenceBlock.OpenTag + "\n").stripSuffix("\n" +
      GraphEvidenceBlock.CloseTag))
    assertEquals(JsonSchemaSubset.validate(Prompts.GraphEvidenceSchema, json), Vector.empty)
    assertEquals(json("authority").str, GraphEvidenceBlock.Authority)
  }

}
