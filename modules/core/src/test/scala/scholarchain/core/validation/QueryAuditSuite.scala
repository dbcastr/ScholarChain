package scholarchain.core.validation

import scholarchain.core.Fixtures.*
import scholarchain.core.ids.*
import scholarchain.core.json.{CodecError, CoreJson}
import scholarchain.core.model.*
import scholarchain.core.validation.ViolationCode.*

/**
 * `query-audit-v2` field rules (with the submitting principal), the legacy read-only
 * `query-audit-v1`, principal scoping, cross-record rules, and the no-model abstention rule.
 */
class QueryAuditSuite extends munit.FunSuite {

  private def violations(a: QueryAuditRecord): Vector[Violation] = Validator.validate(a)
  private def codes(a: QueryAuditRecord): Vector[String] = violations(a).map(_.code)

  private def rejects(a: QueryAuditRecord, path: String, code: String)(implicit
      loc: munit.Location
  ): Unit = {
    val vs = violations(a)
    assert(vs.exists(v => v.path == path && v.code == code), s"expected $path $code, got $vs")
  }

  private val AbstainedBundle: EvidenceBundle = Bundle.copy(resolvedResearcherIds = Vector.empty)

  test("the audit fixtures are valid and consistent with the persisted plan, bundle and answer") {
    assertEquals(violations(Audit), Vector.empty)
    assertEquals(violations(AbstainedAudit), Vector.empty)
    assertEquals(
      QueryAuditRecord.checkAgainst(Audit, Some(AuditPlan), Bundle, Answer),
      Vector.empty
    )
    assertEquals(
      QueryAuditRecord.checkAgainst(
        AbstainedAudit,
        Some(AuditPlan),
        AbstainedBundle,
        AbstainedAnswer
      ),
      Vector.empty
    )
  }

  test("query-audit-v2 requires the submitting principal: missing or malformed is rejected") {
    rejects(Audit.copy(principalId = None), "principalId", MissingProvenance)
    Vector("", "Demo-Client", "demo client", "-demo", "a" * 65, "démo").foreach { p =>
      rejects(Audit.copy(principalId = Some(p)), "principalId", MissingProvenance)
    }
    Vector("a", "0", "demo-client", "a" * 64, "client-2").foreach { p =>
      assertEquals(codes(Audit.copy(principalId = Some(p))), Vector.empty, p)
    }
    assertEquals(codes(Audit.copy(principalId = Some(null))), Vector(NullField))
  }

  test("legacy query-audit-v1 validates without a principal and rejects one") {
    assertEquals(violations(LegacyAudit), Vector.empty)
    assertEquals(violations(LegacyAbstainedAudit), Vector.empty)
    assertEquals(LegacyAudit.principalId, None)
    rejects(LegacyAudit.copy(principalId = Some(AuditPrincipal)), "principalId", Inconsistent)
    // The cross-record rules are the same for both versions.
    assertEquals(
      QueryAuditRecord.checkAgainst(LegacyAudit, Some(AuditPlan), Bundle, Answer),
      Vector.empty
    )
  }

  test("isRecordedFor: only the recorded principal; nobody for a legacy v1 record") {
    import QueryAuditRecord.isRecordedFor
    assert(isRecordedFor(Audit, AuditPrincipal))
    assert(isRecordedFor(AbstainedAudit, AuditPrincipal))
    Vector("other-client", "demo-client-2", "demo", "", "Demo-Client", null).foreach { p =>
      assert(!isRecordedFor(Audit, p), String.valueOf(p))
    }
    assert(!isRecordedFor(LegacyAudit, AuditPrincipal))
    assert(!isRecordedFor(Audit.copy(principalId = None), AuditPrincipal))
    // A malformed recorded value never matches, even byte for byte.
    assert(!isRecordedFor(Audit.copy(principalId = Some("Bad Id")), "Bad Id"))
    assert(!isRecordedFor(null, AuditPrincipal))
  }

  test("checkPrincipal: ID_MISMATCH for another principal, MISSING_PROVENANCE without one") {
    import QueryAuditRecord.checkPrincipal
    def pc(r: QueryAuditRecord, p: String) = checkPrincipal(r, p).map(v => v.path -> v.code)
    assertEquals(pc(Audit, AuditPrincipal), Vector.empty)
    assertEquals(pc(Audit, "other-client"), Vector("principalId" -> IdMismatch))
    assertEquals(pc(Audit, "Not Valid"), Vector("principalId" -> MissingProvenance))
    assertEquals(pc(Audit, null), Vector("principalId" -> MissingProvenance))
    assertEquals(pc(LegacyAudit, AuditPrincipal), Vector("principalId" -> MissingProvenance))
    assertEquals(pc(null, AuditPrincipal), Vector("principalId" -> MissingProvenance))
  }

  test("checkForWrite: only valid query-audit-v2 records are persisted") {
    import QueryAuditRecord.checkForWrite
    assertEquals(checkForWrite(Audit), Vector.empty)
    assertEquals(checkForWrite(AbstainedAudit), Vector.empty)
    assertEquals(
      checkForWrite(LegacyAudit).map(v => v.path -> v.code),
      Vector("schemaVersion" -> UnsupportedSchemaVersion)
    )
    assertEquals(
      checkForWrite(Audit.copy(principalId = None)).map(v => v.path -> v.code),
      Vector("principalId" -> MissingProvenance)
    )
    // An unknown version is reported once, by the validator.
    assertEquals(
      checkForWrite(Audit.copy(schemaVersion = "query-audit-v0")).map(_.code),
      Vector(UnsupportedSchemaVersion)
    )
  }

  test("schema version, query ID and hashes are checked") {
    rejects(Audit.copy(schemaVersion = "query-audit-v0"), "schemaVersion", UnsupportedSchemaVersion)
    rejects(Audit.copy(queryId = "query-1"), "queryId", MalformedId)
    rejects(Audit.copy(questionHash = "sha256:abc"), "questionHash", MissingProvenance)
    rejects(Audit.copy(answerHash = ""), "answerHash", MissingProvenance)
    rejects(
      Audit.copy(answerHash = "sha256:" + "A" * 64),
      "answerHash",
      MissingProvenance
    )
  }

  test("graph, planner, prompt, schema and stage provenance are required") {
    rejects(Audit.copy(graphRunId = "run-1"), "graphRunId", MissingProvenance)
    rejects(
      Audit.copy(graphPolicyVersion = "coauthor graph"),
      "graphPolicyVersion",
      MissingProvenance
    )
    rejects(Audit.copy(plannerVersion = ""), "plannerVersion", MissingProvenance)
    rejects(Audit.copy(promptVersions = Vector.empty), "promptVersions", MissingProvenance)
    rejects(Audit.copy(schemaVersions = Vector.empty), "schemaVersions", MissingProvenance)
    rejects(Audit.copy(stageVersions = Vector.empty), "stageVersions", MissingProvenance)
    rejects(Audit.copy(stageVersions = Vector("plan")), "stageVersions[0]", InvalidValue)
    rejects(
      Audit.copy(promptVersions = Vector("answer-synthesis-v1", "answer-synthesis-v1")),
      "promptVersions",
      DuplicateValue
    )
    rejects(Audit.copy(metricVersions = Vector("metrics")), "metricVersions[0]", InvalidValue)
    assertEquals(codes(Audit.copy(metricVersions = Vector.empty)), Vector.empty)
  }

  test("operations are distinct and may be empty only as data (no plan)") {
    rejects(
      Audit.copy(operations = Vector(QueryOperation.BridgeRanking, QueryOperation.BridgeRanking)),
      "operations",
      DuplicateValue
    )
    assertEquals(codes(AbstainedAudit.copy(operations = Vector.empty)), Vector.empty)
  }

  test("identity outcomes: status enum, bounded query, researcher ID set exactly when RESOLVED") {
    val o = Audit.identityOutcomes.head
    def withOutcome(x: IdentityOutcome) = Audit.copy(identityOutcomes = Vector(x))
    rejects(
      withOutcome(o.copy(researcherId = None)),
      "identityOutcomes[0].researcherId",
      Inconsistent
    )
    rejects(
      withOutcome(o.copy(status = IdentityOutcomeStatus.Ambiguous)),
      "identityOutcomes[0].researcherId",
      Inconsistent
    )
    rejects(
      withOutcome(o.copy(researcherId = Some(ResearcherB))),
      "identityOutcomes[0].researcherId",
      Inconsistent
    )
    rejects(
      withOutcome(o.copy(researcherId = Some("researcher-1"))),
      "identityOutcomes[0].researcherId",
      MalformedId
    )
    rejects(withOutcome(o.copy(query = "  ")), "identityOutcomes[0].query", EmptyField)
    rejects(withOutcome(o.copy(query = "a\nb")), "identityOutcomes[0].query", InvalidValue)
    // 200 code points pass even when they take 400 UTF-16 units; 201 fail.
    val astral = new String(Character.toChars(0x1d400))
    assertEquals(codes(withOutcome(o.copy(query = astral * 200))), Vector.empty)
    rejects(withOutcome(o.copy(query = "x" * 201)), "identityOutcomes[0].query", BoundExceeded)
    IdentityOutcomeStatus.values.filterNot(_ == IdentityOutcomeStatus.Resolved).foreach { s =>
      val unresolved =
        AbstainedAudit.copy(identityOutcomes = Vector(IdentityOutcome("W Z", s, None)))
      assertEquals(codes(unresolved), Vector.empty, s.wire)
    }
    rejects(
      Audit.copy(resolvedResearcherIds = Vector(ResearcherA, ResearcherA)),
      "resolvedResearcherIds",
      DuplicateValue
    )
  }

  test("evidence IDs are well formed, disjoint, and the bundle ID is derived from them") {
    rejects(
      Audit.copy(graphEvidenceIds = Vector("evidence-1")),
      "graphEvidenceIds[0]",
      MalformedId
    )
    rejects(
      Audit.copy(omittedEvidenceIds = Vector(MetricEvidence.evidenceId)),
      "evidenceIds",
      DuplicateValue
    )
    rejects(
      Audit.copy(semanticEvidenceIds = Vector.empty),
      "evidenceBundleId",
      IdMismatch
    )
    // Moving an ID between the graph and semantic lists keeps the bundle ID (it hashes the set).
    val swapped = Audit.copy(
      graphEvidenceIds = Audit.semanticEvidenceIds,
      semanticEvidenceIds = Audit.graphEvidenceIds
    )
    assertEquals(codes(swapped), Vector.empty)
    assert(
      QueryAuditRecord.checkAgainst(swapped, Some(AuditPlan), Bundle, Answer).nonEmpty,
      "the persisted bundle still pins which list each ID belongs to"
    )
  }

  test("model IDs are exactly the attempted models; empty only for an abstained audit") {
    rejects(Audit.copy(modelIds = Vector("model a")), "modelIds[0]", InvalidValue)
    rejects(Audit.copy(modelIds = Vector(SynthesisModel, "other-model")), "modelIds", Inconsistent)
    rejects(
      Audit.copy(modelIds = Vector(SynthesisModel, SynthesisModel)),
      "modelIds",
      DuplicateValue
    )
    val noModel = Audit.copy(
      modelIds = Vector.empty,
      modelAttempts = Vector.empty,
      inputTokens = None,
      outputTokens = None
    )
    rejects(noModel, "modelIds", MissingProvenance)
    assertEquals(codes(noModel.copy(abstained = true)), Vector.empty)
    rejects(
      AbstainedAudit.copy(modelAttempts = Audit.modelAttempts),
      "modelIds",
      Inconsistent
    )
  }

  test("model attempts and token totals: non-negative, and totals are the exact sum or null") {
    val a = Audit.modelAttempts.head
    def withFirst(x: ModelAttempt) = Audit.copy(modelAttempts = x +: Audit.modelAttempts.tail)
    rejects(withFirst(a.copy(attempt = 0)), "modelAttempts[0].attempt", InvalidValue)
    rejects(withFirst(a.copy(inputTokens = Some(-1))), "modelAttempts[0].inputTokens", InvalidValue)
    rejects(withFirst(a.copy(latencyMs = -1L)), "modelAttempts[0].latencyMs", InvalidValue)
    rejects(Audit.copy(inputTokens = Some(2449L)), "inputTokens", Inconsistent)
    rejects(Audit.copy(outputTokens = None), "outputTokens", Inconsistent)
    // One attempt without a count: the total must be null.
    val partial = withFirst(a.copy(outputTokens = None))
    rejects(partial, "outputTokens", Inconsistent)
    assertEquals(codes(partial.copy(outputTokens = None)), Vector.empty)
    // No attempts: totals are null.
    rejects(AbstainedAudit.copy(inputTokens = Some(0L)), "inputTokens", Inconsistent)
    assertEquals(
      QueryAuditRecord.expectedTotal(Vector(Some(Int.MaxValue), Some(1))),
      Some(2147483648L)
    )
    rejects(Audit.copy(inputTokenEstimate = Some(-5)), "inputTokenEstimate", InvalidValue)
  }

  test("stage timings and latency are non-negative and the stages fit in the latency") {
    rejects(Audit.copy(latencyMs = -1L), "latencyMs", InvalidValue)
    rejects(Audit.copy(latencyMs = 2030L), "stageTimings", Inconsistent)
    assertEquals(codes(Audit.copy(latencyMs = 2031L)), Vector.empty)
    rejects(
      Audit.copy(stageTimings = Vector(StageTiming("plan", -1L))),
      "stageTimings[0].millis",
      InvalidValue
    )
    rejects(
      Audit.copy(stageTimings = Vector(StageTiming("Plan Stage", 1L))),
      "stageTimings[0].stage",
      InvalidValue
    )
  }

  test("verification: distinct claim IDs, required unless abstained, statuses are the core enum") {
    val v = Audit.verification.head
    rejects(Audit.copy(verification = Vector(v, v)), "verification.claimId", DuplicateValue)
    rejects(
      Audit.copy(verification = Vector(v.copy(claimId = "c1"))),
      "verification[0].claimId",
      MalformedId
    )
    rejects(Audit.copy(verification = Vector.empty), "verification", EmptyField)
    val json = CoreJson.writeUnchecked(Audit).replace("\"VERIFIED\"", "\"PROBABLY\"")
    assert(CoreJson.decode[QueryAuditRecord](json).isLeft)
  }

  test("issues: stage, code grammar, single-line message of at most 300 code points") {
    val i = Audit.issues.head
    def withIssue(x: StageIssue) = Audit.copy(issues = Vector(x))
    rejects(withIssue(i.copy(code = "semantic_truncated")), "issues[0].code", InvalidValue)
    rejects(withIssue(i.copy(stage = "")), "issues[0].stage", InvalidValue)
    rejects(withIssue(i.copy(message = "")), "issues[0].message", EmptyField)
    rejects(withIssue(i.copy(message = "line one\nline two")), "issues[0].message", InvalidValue)
    assertEquals(codes(withIssue(i.copy(message = "m" * 300))), Vector.empty)
    rejects(withIssue(i.copy(message = "m" * 301)), "issues[0].message", BoundExceeded)
  }

  test("recordedAt is a UTC ISO-8601 instant and is data only") {
    Vector("2026-11-03T16:52:00Z", "2026-11-03T16:52:00.1Z", "2026-11-03T16:52:00.123456789Z")
      .foreach(t => assertEquals(codes(Audit.copy(recordedAt = t)), Vector.empty, t))
    Vector(
      "",
      "2026-11-03",
      "2026-11-03 16:52:00Z",
      "2026-11-03T16:52:00",
      "2026-11-03T16:52:00+01:00",
      "2026-11-03T16:52:00.1234567890Z",
      "2026-13-03T16:52:00Z",
      "2026-02-30T16:52:00Z",
      "2026-11-03T25:00:00Z"
    ).foreach(t => rejects(Audit.copy(recordedAt = t), "recordedAt", InvalidValue))
    // Changing the time changes no identifier: the bundle check and the cross-record check hold.
    val later = Audit.copy(recordedAt = "2030-01-01T00:00:00Z")
    assertEquals(codes(later), Vector.empty)
    assertEquals(
      QueryAuditRecord.checkAgainst(later, Some(AuditPlan), Bundle, Answer),
      Vector.empty
    )
  }

  test("null fields and malformed Unicode are rejected before the field rules") {
    assertEquals(codes(Audit.copy(recordedAt = null)), Vector(NullField))
    assertEquals(
      codes(Audit.copy(identityOutcomes =
        Vector(IdentityOutcome("W\uD800", IdentityOutcomeStatus.NotFound, None))
      )),
      Vector(MalformedUnicode)
    )
  }

  test("cross-record checks catch every disagreement with the plan, bundle and answer") {
    def paths(
        a: QueryAuditRecord,
        plan: Option[QueryPlan] = Some(AuditPlan),
        b: EvidenceBundle = Bundle,
        ans: AnswerResponse = Answer
    ) =
      QueryAuditRecord.checkAgainst(a, plan, b, ans).map(v => v.path -> v.code)
    assertEquals(
      paths(Audit.copy(questionHash = ContentHash.ofText("other"))),
      Vector("plan.questionHash" -> IdMismatch)
    )
    assertEquals(
      paths(Audit.copy(operations = Audit.operations.reverse)),
      Vector("plan.operations" -> Inconsistent)
    )
    assertEquals(paths(Audit, plan = Some(Plan)), Vector("plan.modelId" -> Inconsistent))
    assertEquals(paths(Audit, plan = None), Vector("plan.operations" -> Inconsistent))
    assertEquals(paths(Audit.copy(operations = Vector.empty), plan = None), Vector.empty)
    assertEquals(
      paths(Audit.copy(answerHash = ContentHash.ofText("other answer"))),
      Vector("answer.answerHash" -> IdMismatch)
    )
    assertEquals(
      paths(Audit.copy(verification =
        Vector(ClaimVerification("claim-1", VerificationStatus.Unsupported))
      )),
      Vector("answer.claims" -> Inconsistent)
    )
    assertEquals(
      paths(Audit.copy(promptVersions = Vector("answer-synthesis-v1"))),
      Vector("answer.promptVersions" -> Inconsistent)
    )
    assertEquals(
      paths(Audit, ans = Answer.copy(abstained = true)),
      Vector("answer.abstained" -> Inconsistent)
    )
    assertEquals(
      paths(Audit, b = Bundle.copy(resolvedResearcherIds = Vector(ResearcherB))),
      Vector("bundle.resolvedResearcherIds" -> Inconsistent)
    )
    assertEquals(
      paths(Audit, b = Bundle.copy(graphRunId = "run-" + "0" * 64)),
      Vector("bundle.graphRunId" -> IdMismatch)
    )
    assertEquals(
      paths(Audit, ans = Answer.copy(provenance = null)),
      Vector("answer.provenance" -> MissingProvenance)
    )
  }

  test("strict JSON: unknown and missing keys are rejected, the schema version is checked first") {
    val json = CoreJson.encode(Audit).fold(e => fail(e.toString), identity)
    val extra = ujson.read(json).obj
    extra("question") = ujson.Str("Who had the most coauthors?")
    assert(CoreJson.decode[QueryAuditRecord](ujson.write(extra)).isLeft)
    val missing = ujson.read(json).obj
    missing.remove("recordedAt")
    assert(CoreJson.decode[QueryAuditRecord](ujson.write(missing)).isLeft)
    val v0 = ujson.read(json).obj
    v0("schemaVersion") = ujson.Str("query-audit-v0")
    CoreJson.decode[QueryAuditRecord](ujson.write(v0)) match {
      case Left(CodecError.Invalid(vs)) =>
        assertEquals(vs.map(_.code), Vector(UnsupportedSchemaVersion))
      case other => fail(s"expected an unsupported schema version, got $other")
    }
    assert(CoreJson.encode(Audit.copy(latencyMs = -1L)).isLeft, "encode refuses invalid records")
  }
}
