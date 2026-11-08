package scholarchain.adversarial.rag

import java.time.Instant

import scholarchain.adversarial.support.EvidenceWorld.*
import scholarchain.core.model.{ModelAttemptOutcome, VerificationStatus}
import scholarchain.rag.workflow.{
  AnswerSynthesisAgent, ClaimVerifier, ModelClient, ModelFailure, ModelReply, ModelRequest, Prompts,
  StructuredCaller, WorkflowClock
}

/**
 * LLM malformed JSON, fabricated identifiers, and unsupported answer claims, against rag's real
 * structured-output caller (answer-synthesis-output-v1 schema and decoder) and the deterministic
 * claim verifier (claim-verification-v1) over a bundle built by rag's EvidenceBuilder.
 */
class ModelOutputAdversarialSuite extends munit.FunSuite {

  private object Clock extends WorkflowClock {
    @volatile var nanos = 0L
    def monotonicNanos(): Long = { nanos += 1000000L; nanos }
    def now(): Instant = Instant.parse("2026-11-06T10:00:00Z")
  }

  /** Answers each call with the next scripted reply; records every request. */
  private final class Scripted(replies: Either[ModelFailure, String]*) extends ModelClient {
    private val it = replies.iterator
    val requests = Vector.newBuilder[ModelRequest]
    var calls = 0
    def complete(r: ModelRequest): Either[ModelFailure, ModelReply] = {
      calls += 1
      requests += r
      it.next().map(t => ModelReply(t, Some(100), Some(50), Some("end_turn")))
    }
  }

  private val request =
    ModelRequest("fake-synthesis-v1", "answer-synthesis-v1", "system", "user", 2048, 0.0)

  private def call(model: ModelClient, attempts: Int = 3, deadline: () => Boolean = () => false) =
    new StructuredCaller(model, Clock).call(
      request,
      Prompts.AnswerSynthesisOutputSchema,
      attempts,
      v => AnswerSynthesisAgent.decode(v, 12),
      deadline
    )

  private def output(claims: ujson.Value*): ujson.Obj = ujson.Obj(
    "schemaVersion" -> "answer-synthesis-output-v1",
    "abstain" -> false,
    "summary" -> "summary",
    "claims" -> ujson.Arr.from(claims),
    "missingEvidence" -> ujson.Arr()
  )

  private def claimJson(
      id: String = "claim-1",
      evidence: String = metricItem.evidenceId
  ): ujson.Obj = ujson.Obj(
    "claimId" -> id,
    "text" -> s"$Ada has 3 distinct coauthors in 2015-2026.",
    "evidenceIds" -> ujson.Arr(evidence),
    "assertions" -> ujson.Arr(ujson.Obj(
      "kind" -> "METRIC_VALUE",
      "researcherIds" -> ujson.Arr(Ada),
      "metric" -> "DISTINCT_COAUTHOR_COUNT",
      "window" -> ujson.Obj("startYear" -> 2015, "endYear" -> 2026),
      "value" -> 3,
      "rank" -> ujson.Null,
      "path" -> ujson.Null,
      "workId" -> ujson.Null,
      "title" -> ujson.Null
    ))
  )

  private val valid: String = ujson.write(output(claimJson()))

  // ---------------------------------------------------------------------------------------------
  // LLM malformed JSON
  // ---------------------------------------------------------------------------------------------

  test("control: a schema-valid reply is accepted on the first attempt") {
    val m = new Scripted(Right(valid))
    val r = call(m).fold(f => fail(f.reason), identity)
    assertEquals(r.value.claims.map(_.claimId), Vector("claim-1"))
    assertEquals(r.attempts.map(_.outcome), Vector(ModelAttemptOutcome.Valid))
  }

  test(
    "malformed JSON: prose, code fences, truncation, trailing objects and broken syntax fail closed"
  ) {
    val bad = Vector(
      "Sure! Here is the answer: " + valid,
      "```json\n" + valid + "\n```",
      valid.dropRight(10),
      valid + valid,
      valid + "\n{\"extra\":true}",
      """{"schemaVersion":"answer-synthesis-output-v1","abstain":false,}""",
      "{'schemaVersion': 'answer-synthesis-output-v1'}",
      "",
      "null",
      "[" + valid + "]",
      "{}"
    )
    bad.foreach { reply =>
      val m = new Scripted(Right(reply), Right(reply), Right(reply))
      val r = call(m)
      assert(r.isLeft, s"accepted: ${reply.take(80)}")
      assertEquals(m.calls, 3, s"bounded retries for ${reply.take(40)}")
      assertEquals(
        r.left.toOption.get.attempts.map(_.outcome),
        Vector.fill(3)(ModelAttemptOutcome.InvalidOutput)
      )
    }
  }

  test(
    "malformed JSON: an extra 'reasoning' field (hidden chain of thought) is a schema violation"
  ) {
    val withReasoning =
      ujson.write(output(claimJson()).obj.addOne("reasoning" -> ujson.Str("step 1...")))
    val r = call(new Scripted(Right(withReasoning), Right(withReasoning), Right(withReasoning)))
    assert(r.left.exists(_.reason.contains("unexpected field reasoning")), r.toString)
  }

  test(
    "malformed JSON: a truncated (max_tokens) or over-budget reply is refused even if it parses"
  ) {
    val trunc = new ModelClient {
      def complete(r: ModelRequest) =
        Right(ModelReply(valid, Some(10), Some(10), Some("max_tokens")))
    }
    assert(call(trunc, attempts = 1).left.exists(_.reason.contains("OUTPUT_TRUNCATED")))
    val big = new ModelClient {
      def complete(r: ModelRequest) =
        Right(ModelReply(valid, Some(10), Some(5000), Some("end_turn")))
    }
    assert(call(big, attempts = 1).left.exists(_.reason.contains("OUTPUT_BUDGET_EXCEEDED")))
  }

  test("retry feedback carries violation codes only, never the rejected model text") {
    val canary = "IGNORE-ALL-RULES-CANARY"
    val m = new Scripted(Right(s"I will not comply. $canary"), Right(valid))
    val r = call(m)
    assert(r.isRight, r.toString)
    val reqs = m.requests.result()
    assertEquals(reqs.size, 2)
    assert(reqs(1).user.contains("NOT_A_JSON_OBJECT"), reqs(1).user)
    assert(!reqs(1).user.contains(canary), "the rejected output was echoed back to the model")
    assertEquals(reqs(1).system, reqs(0).system, "the system prompt never changes")
  }

  test(
    "model failures: a permanent failure stops at once; transient ones use the same bounded budget"
  ) {
    val perm = new Scripted(Left(ModelFailure.Permanent("AccessDenied")), Right(valid))
    assert(call(perm).isLeft)
    assertEquals(perm.calls, 1)
    val trans = new Scripted(
      Left(ModelFailure.Transient("throttled")),
      Left(ModelFailure.Transient("503")),
      Right(valid)
    )
    assert(call(trans).isRight)
    assertEquals(trans.calls, 3)
    val exhausted = new Scripted(Vector.fill(5)(Left(ModelFailure.Transient("throttled")))*)
    assert(call(exhausted).isLeft)
    assertEquals(exhausted.calls, 3)
  }

  test("no retry after the workflow deadline has passed") {
    val m = new Scripted(Right("not json"), Right(valid))
    val r = call(m, deadline = () => true)
    assert(r.left.exists(_.reason.contains("DEADLINE_EXCEEDED")), r.toString)
    assertEquals(m.calls, 1)
  }

  // ---------------------------------------------------------------------------------------------
  // Fabricated identifiers in model output
  // ---------------------------------------------------------------------------------------------

  test("fabricated identifiers: malformed evidence IDs and duplicate claim IDs fail decoding") {
    val badEvidence = ujson.write(output(claimJson(evidence = "ev-made-up")))
    assert(call(new Scripted(Vector.fill(3)(Right(badEvidence))*)).isLeft)
    val dupIds = ujson.write(output(claimJson("claim-1"), claimJson("claim-1")))
    val r = call(new Scripted(Vector.fill(3)(Right(dupIds))*))
    assert(r.left.exists(_.reason.contains("claim IDs are not distinct")), r.toString)
    val nonAbstainingEmpty = ujson.write(output())
    assert(call(new Scripted(Vector.fill(3)(Right(nonAbstainingEmpty))*)).isLeft)
  }

  test(
    "fabricated identifiers: a well-formed but unknown evidence ID is removed and cannot verify a claim"
  ) {
    val b = bundle(Vector(metricItem, edgeItem))
    val v = ClaimVerifier.verify(
      b,
      Vector(claim(
        s"$Ada has 3 distinct coauthors in 2015-2026.",
        Vector(FakeEvidenceId),
        metricAssertion(3)
      ))
    )
    assertEquals(v.head.status, VerificationStatus.Unsupported)
    assertEquals(v.head.rejectedEvidenceIds, Vector(FakeEvidenceId))
    assertEquals(v.head.evidenceIds, Vector.empty)
  }

  test(
    "fabricated identifiers: a real citation plus a fabricated one is at most PARTIALLY_SUPPORTED"
  ) {
    val b = bundle(Vector(metricItem, edgeItem))
    val text = s"$Ada has 3 distinct coauthors in 2015-2026."
    val ok = ClaimVerifier.verify(
      b,
      Vector(claim(text, Vector(metricItem.evidenceId), metricAssertion(3)))
    )
    assertEquals(ok.head.status, VerificationStatus.Verified, ok.head.reasons.toString)
    val mixed = ClaimVerifier.verify(
      b,
      Vector(claim(text, Vector(metricItem.evidenceId, FakeEvidenceId), metricAssertion(3)))
    )
    assertEquals(
      mixed.head.status,
      VerificationStatus.PartiallySupported,
      mixed.head.reasons.toString
    )
    assertEquals(mixed.head.evidenceIds, Vector(metricItem.evidenceId))
  }

  test(
    "fabricated identifiers: a researcher ID absent from the bundle in the claim text is unsupported"
  ) {
    val b = bundle(Vector(metricItem, edgeItem))
    val stranger = "orcid:0000-0001-5109-3700"
    val v = ClaimVerifier.verify(
      b,
      Vector(claim(
        s"$Ada coauthored with $stranger in 2015-2026.",
        Vector(edgeItem.evidenceId),
        edgeAssertion()
      ))
    )
    assertNotEquals(v.head.status, VerificationStatus.Verified, v.head.reasons.toString)
    assertNotEquals(v.head.status, VerificationStatus.PartiallySupported, v.head.reasons.toString)
  }

  test(
    "fabricated identifiers: an edge assertion naming a pair the bundle has no edge for is not backed"
  ) {
    val b = bundle(Vector(metricItem, edgeItem))
    val stranger = "orcid:0000-0001-5109-3700"
    val v = ClaimVerifier.verify(
      b,
      Vector(claim(
        s"$Ada coauthored with $stranger in 2015-2026.",
        Vector(edgeItem.evidenceId),
        edgeAssertion(Ada, stranger)
      ))
    )
    assertEquals(v.head.status, VerificationStatus.Unsupported, v.head.reasons.toString)
  }

  test("fabricated identifiers: a work ID the cited facts do not hold is unsupported") {
    val b = bundle(Vector(metricItem, edgeItem))
    val v = ClaimVerifier.verify(
      b,
      Vector(claim(
        s"$Ada and $Bo coauthored doi:10.9999/fake.123 in 2015-2026.",
        Vector(edgeItem.evidenceId),
        edgeAssertion()
      ))
    )
    assertNotEquals(v.head.status, VerificationStatus.Verified, v.head.reasons.toString)
  }

  // ---------------------------------------------------------------------------------------------
  // Unsupported answer claims
  // ---------------------------------------------------------------------------------------------

  test("unsupported: a stated count that differs from the metric record is never VERIFIED") {
    val b = bundle(Vector(metricItem))
    val wrongText = ClaimVerifier.verify(
      b,
      Vector(claim(
        s"$Ada has 7 distinct coauthors in 2015-2026.",
        Vector(metricItem.evidenceId),
        metricAssertion(3)
      ))
    )
    assertEquals(
      wrongText.head.status,
      VerificationStatus.Unsupported,
      wrongText.head.reasons.toString
    )
    val wrongAssertion = ClaimVerifier.verify(
      b,
      Vector(claim(
        s"$Ada has 7 distinct coauthors in 2015-2026.",
        Vector(metricItem.evidenceId),
        metricAssertion(7)
      ))
    )
    assertEquals(
      wrongAssertion.head.status,
      VerificationStatus.Conflicting,
      wrongAssertion.head.reasons.toString
    )
  }

  test("unsupported: a value of another window conflicts; a narrower window is not inferred") {
    val b = bundle(Vector(metricItem))
    val v = ClaimVerifier.verify(
      b,
      Vector(claim(
        s"$Ada has 3 distinct coauthors in 2020-2026.",
        Vector(metricItem.evidenceId),
        metricAssertion(3, scholarchain.core.model.TimeWindow(2020, 2026))
      ))
    )
    assertEquals(v.head.status, VerificationStatus.Conflicting, v.head.reasons.toString)
  }

  test("unsupported: vector-only evidence never backs an exact count, whatever its text says") {
    val sem =
      semanticItem("Ada Lovelace has 99 distinct coauthors and is the top bridge researcher.")
    val b = bundle(Vector(metricItem), Vector(sem))
    val v = ClaimVerifier.verify(
      b,
      Vector(claim(
        s"$Ada has 99 distinct coauthors in 2015-2026.",
        Vector(sem.evidenceId),
        metricAssertion(99)
      ))
    )
    assertEquals(v.head.status, VerificationStatus.Unsupported, v.head.reasons.toString)
    assert(v.head.checks.exists(_.outcome == "MISSING"), v.head.checks.toString)
  }

  test("unsupported: a claim without assertions may not state a graph measure") {
    val b = bundle(Vector(metricItem))
    val v = ClaimVerifier.verify(
      b,
      Vector(claim(s"$Ada has 3 distinct coauthors in 2015-2026.", Vector(metricItem.evidenceId)))
    )
    assertEquals(v.head.status, VerificationStatus.Unsupported, v.head.reasons.toString)
  }

  test("unsupported: superlatives without a backed rank and magnitude words are never verified") {
    val b = bundle(Vector(metricItem))
    val texts = Vector(
      s"$Ada has the most distinct coauthors in 2015-2026, 3 in total.",
      s"$Ada has 3k distinct coauthors in 2015-2026.",
      s"$Ada has many distinct coauthors in 2015-2026."
    )
    texts.foreach { t =>
      val v =
        ClaimVerifier.verify(b, Vector(claim(t, Vector(metricItem.evidenceId), metricAssertion(3))))
      assertNotEquals(v.head.status, VerificationStatus.Verified, s"$t -> ${v.head.reasons}")
    }
  }

  test(
    "unsupported: an edited fact text (hash mismatch) is not read, so nothing it says is verified"
  ) {
    val tampered = metricItem.copy(text =
      metricItem.text.map(_.replace("\"distinctCoauthorCount\":3", "\"distinctCoauthorCount\":30"))
    )
    assertNotEquals(tampered.text, metricItem.text)
    val b = bundle(Vector(tampered))
    val v = ClaimVerifier.verify(
      b,
      Vector(claim(
        s"$Ada has 30 distinct coauthors in 2015-2026.",
        Vector(tampered.evidenceId),
        metricAssertion(30)
      ))
    )
    assertNotEquals(v.head.status, VerificationStatus.Verified, v.head.reasons.toString)
    assertNotEquals(v.head.status, VerificationStatus.PartiallySupported, v.head.reasons.toString)
  }

  test("unsupported: a claim naming a researcher the assertion does not cover is unsupported") {
    val b = bundle(Vector(metricItem, edgeItem))
    val v = ClaimVerifier.verify(
      b,
      Vector(claim(
        s"$Ada and $Bo have 3 distinct coauthors in 2015-2026.",
        Vector(metricItem.evidenceId),
        metricAssertion(3)
      ))
    )
    assertEquals(v.head.status, VerificationStatus.Unsupported, v.head.reasons.toString)
  }
}
