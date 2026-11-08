package scholarchain.rag.workflow

import java.time.Instant

import scholarchain.core.model.{
  ClaimVerification, IdentityOutcome, IdentityOutcomeStatus, ModelAttemptOutcome, QueryAuditRecord
}
import scholarchain.core.validation.Validator
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  DynamoStore, Item, KeyCondition, LogicalTable, QueryAuditRepository, QueryPage, WriteCondition,
  WriteOutcome
}

/**
 * The audit stage, against storage's QuerySession, EvidenceBundle and QueryAudit repositories
 * (in-memory fakes): the `core` query-audit-v2 record naming the submitting principal, its
 * persistence through `putChecked`, monotonic stage timings, sanitized issues, idempotent reruns,
 * principal-scoped replays, and fail-closed audit failures.
 */
class AuditSuite extends munit.FunSuite {
  import WorkflowWorld.*

  private val storage = shared.env.storage
  private val question = "What is the shortest path between Bruno Okafor and Esther Nakamura?"

  /** The fake synthesis model, taking `ms` of monotonic time per call. */
  private final class TimedModel(clock: ManualWorkflowClock, ms: Long) extends ModelClient {
    val echo = new EchoModel()
    def complete(r: ModelRequest): Either[ModelFailure, ModelReply] = {
      clock.advance(ms); echo.complete(r)
    }
  }

  test("plan, bundle, answer and the core audit record are persisted and consistent") {
    val clock = new ManualWorkflowClock()
    val model = new TimedModel(clock, 7)
    val b = WorkflowHarness.build(model, clock = clock)
    val r = b.workflow.run("qry-audit-1", question, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )
    assertEquals(
      r.writes,
      AuditWrites(
        Some(WriteOutcome.Created),
        WriteOutcome.Created,
        WriteOutcome.Created,
        WriteOutcome.Created
      )
    )
    assertEquals(
      storage.querySessions.getPlan("qry-audit-1").toOption.flatten,
      r.planned.map(_.plan)
    )
    assertEquals(storage.evidenceBundles.get(r.bundle.bundleId).toOption.flatten, Some(r.bundle))
    assertEquals(storage.querySessions.getAnswer("qry-audit-1").toOption.flatten, Some(r.answer))
    assertEquals(storage.queryAudits.get("qry-audit-1").toOption.flatten, Some(r.audit))

    val a = r.audit
    assertEquals(Validator.validate(a), Vector.empty)
    assertEquals(
      QueryAuditRecord.checkAgainst(a, r.planned.map(_.plan), r.bundle, r.answer),
      Vector.empty
    )
    assertEquals(a.schemaVersion, "query-audit-v2")
    assertEquals(a.queryId, "qry-audit-1")
    assertEquals(a.principalId, Some(WorkflowHarness.Principal))
    assertEquals(QueryAuditRecord.checkForWrite(a), Vector.empty)
    assertEquals(a.questionHash, r.planned.get.plan.questionHash)
    assertEquals(a.resolvedResearcherIds, Vector(id("bruno"), id("esther")))
    assertEquals(
      a.identityOutcomes,
      Vector(
        IdentityOutcome("Bruno Okafor", IdentityOutcomeStatus.Resolved, Some(id("bruno"))),
        IdentityOutcome("Esther Nakamura", IdentityOutcomeStatus.Resolved, Some(id("esther")))
      )
    )
    assertEquals(a.graphEvidenceIds ++ a.semanticEvidenceIds, r.answer.evidenceIds)
    assertEquals(a.metricVersions, Vector("researcher-metrics-v1"))
    assertEquals(a.graphRunId, WorkflowHarness.binding.graphRunId)
    assertEquals(a.graphPolicyVersion, WorkflowHarness.binding.graphPolicyVersion)
    assertEquals(a.promptVersions, Vector("answer-synthesis-v2", "semantic-context-preamble-v1"))
    val synth = WorkflowHarness.config().synthesisModelId
    assertEquals(a.modelIds, Vector(synth))
    assert(a.stageVersions.contains("claim-verification-v2") &&
      a.stageVersions.contains("query-planner-v1") && a.stageVersions.contains("name-key-v1"))
    assert(a.schemaVersions.contains("answer-synthesis-output-v1") &&
      a.schemaVersions.contains("query-audit-v2") && !a.schemaVersions.contains("query-audit-v1"))
    assertEquals(
      a.modelAttempts.map(m => (m.modelId, m.attempt, m.outcome, m.latencyMs)),
      Vector(
        (synth, 1, ModelAttemptOutcome.Valid, 7L)
      )
    )
    assertEquals(a.inputTokens, Some(model.echo.requests.head.user.length.toLong / 4))
    assert(a.outputTokens.exists(_ > 0) && a.inputTokenEstimate.exists(_ > 0))
    assertEquals(a.stageTimings.find(_.stage == "answer-synthesis").map(_.millis), Some(7L))
    assertEquals(a.latencyMs, 7L)
    assert(a.stageTimings.map(_.millis).sum <= a.latencyMs)
    assertEquals(
      a.verification,
      r.answer.claims.map(c => ClaimVerification(c.claimId, c.verificationStatus))
    )
    assertEquals(a.answerHash, r.answer.provenance.answerHash)
    assertEquals(a.recordedAt, "2026-11-03T12:00:00.123Z")
    assertEquals(
      r.answer.provenance.answerHash,
      AnswerPolicy.answerHash(
        r.answer.queryId,
        r.answer.abstained,
        r.answer.summary,
        r.answer.claims,
        r.answer.evidenceBundleId,
        r.answer.evidenceIds
      )
    )
  }

  test("a repeated identical query is idempotent; a different one under the same ID fails closed") {
    val clock = new ManualWorkflowClock()
    val b = WorkflowHarness.build(clock = clock)
    val first = b.workflow.run("qry-audit-2", question, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )
    clock.wall = Instant.parse("2026-11-03T13:30:00Z")
    clock.advance(5)
    val again = b.workflow.run("qry-audit-2", question, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )
    assertEquals(
      again.writes,
      AuditWrites(
        Some(WriteOutcome.Unchanged),
        WriteOutcome.Unchanged,
        WriteOutcome.Unchanged,
        WriteOutcome.Unchanged
      )
    )
    assertEquals(again.answer, first.answer)
    assertEquals(again.audit, first.audit, "the stored audit of the first run is returned")
    assertEquals(storage.queryAudits.get("qry-audit-2").toOption.flatten, Some(first.audit))
    val clash = b.workflow.run(
      "qry-audit-2",
      "Who are the coauthors of Carmen Diaz?",
      WorkflowHarness.Principal
    )
    assert(clash.left.exists(_.isInstanceOf[WorkflowError.AuditFailed]), clash.toString)
  }

  test("abstentions are audited too: no model, empty modelIds, candidates in the bundle") {
    val r =
      WorkflowHarness.build().workflow.run(
        "qry-audit-3",
        "Who are the coauthors of Wei Zhang?",
        WorkflowHarness.Principal
      )
        .fold(e => fail(e.toString), identity)
    assert(r.answer.abstained)
    assertEquals(r.answer.provenance.modelIds, Vector.empty, "no sentinel model ID")
    assertEquals(r.answer.provenance.promptVersions, Vector(Prompts.Abstention.id))
    assertEquals(Validator.validate(r.answer), Vector.empty)
    assertEquals(storage.querySessions.getAnswer("qry-audit-3").toOption.flatten, Some(r.answer))
    assertEquals(
      storage.evidenceBundles.get(r.bundle.bundleId).toOption.flatten.map(_.graphEvidence.size),
      Some(2)
    )
    assertEquals(
      r.audit.identityOutcomes,
      Vector(IdentityOutcome("Wei Zhang", IdentityOutcomeStatus.Ambiguous, None))
    )
    assertEquals(r.audit.modelIds, Vector.empty)
    assertEquals(r.audit.modelAttempts, Vector.empty)
    assertEquals(r.audit.inputTokens, None)
    assertEquals(r.audit.verification, Vector.empty)
    assertEquals(storage.queryAudits.get("qry-audit-3").toOption.flatten, Some(r.audit))
  }

  test("a refused plan is answered and audited without a plan record; bad requests are errors") {
    val r = WorkflowHarness.build().workflow.run(
      "qry-audit-4",
      "Who has the most coauthors between 2026 and 2015?",
      WorkflowHarness.Principal
    )
      .fold(e => fail(e.toString), identity)
    assert(r.answer.abstained && r.answer.summary.contains("INVALID_WINDOW"))
    assertEquals(r.writes.plan, None)
    assertEquals(r.audit.operations, Vector.empty)
    assertEquals(r.audit.identityOutcomes, Vector.empty)
    assertEquals(storage.querySessions.getAnswer("qry-audit-4").toOption.flatten, Some(r.answer))
    assertEquals(storage.queryAudits.get("qry-audit-4").toOption.flatten, Some(r.audit))
    assert(WorkflowHarness.build().workflow.run(
      "not-a-query-id",
      question,
      WorkflowHarness.Principal
    ).left.exists(_.code ==
      "INVALID_REQUEST"))
  }

  /** Fails every query-audit write (EB4 items, `QA#` partition), forwards everything else. */
  private final class AuditWritesFail(inner: DynamoStore, error: StorageError)
      extends DynamoStore {
    var refused = 0
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) =
      if (Item.str(item, "bundleId").exists(_.startsWith("QA#"))) { refused += 1; Left(error) }
      else inner.putItem(t, item, c)
    def getItem(t: LogicalTable, key: Item.Item) = inner.getItem(t, key)
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, c, limit, start)
  }

  test("an audit write failure returns an error and no answer") {
    Vector(
      StorageError.AccessDenied("no PutItem on the audit table"),
      StorageError.Throttled("rate exceeded")
    ).foreach { err =>
      val failing = new AuditWritesFail(shared.env.dynamo, err)
      val cfg = WorkflowHarness.config()
      val wf = new CollaborationWorkflow(
        cfg,
        storage.graphReader(graph()),
        storage.metricsReader,
        directory(),
        None,
        new EchoModel(),
        AuditPorts(
          storage.querySessions,
          storage.evidenceBundles,
          new QueryAuditRepository(failing, storage.retrier)
        ),
        new ManualWorkflowClock()
      )
      val qid = WorkflowHarness.queryId()
      val out = wf.run(qid, question, WorkflowHarness.Principal)
      assert(out.left.exists(_.isInstanceOf[WorkflowError.AuditFailed]), out.toString)
      assert(failing.refused >= 1)
      assertEquals(storage.queryAudits.get(qid).toOption.flatten, None)
      assertEquals(
        storage.querySessions.getAnswer(qid).toOption.flatten,
        None,
        "the audit is written before the answer: no unaudited answer is ever stored"
      )
    }
  }

  // ---- write order: the audit before the answer (finding 11) ----------------------------------

  /** Fails every ANSWER write of the QuerySession table while `failing`. */
  private final class AnswerWritesFail(inner: DynamoStore) extends DynamoStore {
    var refused = 0
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) =
      if (Item.str(item, "recordKey").contains("ANSWER")) {
        refused += 1; Left(StorageError.Throttled("rate exceeded"))
      } else inner.putItem(t, item, c)
    def getItem(t: LogicalTable, key: Item.Item) = inner.getItem(t, key)
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, c, limit, start)
  }

  private val ports =
    AuditPorts(storage.querySessions, storage.evidenceBundles, storage.queryAudits)

  private def workflow(model: ModelClient, p: AuditPorts = ports): CollaborationWorkflow =
    new CollaborationWorkflow(
      WorkflowHarness.config(),
      storage.graphReader(graph()),
      storage.metricsReader,
      directory(),
      None,
      model,
      p,
      new ManualWorkflowClock()
    )

  /**
   * The fake model plus one extra verified-looking claim: a different answer for the same query.
   */
  private def otherModel: EchoModel = new EchoModel((_, _, _) =>
    Vector(EchoModel.claim("A second statement.", Vector.empty, Vector.empty))
  )

  test("an audit write failure stores no answer; a retry with different output completes") {
    val qid = WorkflowHarness.queryId()
    val failing = new AuditWritesFail(shared.env.dynamo, StorageError.Throttled("rate exceeded"))
    val first = workflow(
      new EchoModel(),
      ports.copy(audits = new QueryAuditRepository(failing, storage.retrier))
    ).run(qid, question, WorkflowHarness.Principal)
    assert(first.left.exists(_.isInstanceOf[WorkflowError.AuditFailed]), first.toString)
    assertEquals(storage.querySessions.getAnswer(qid).toOption.flatten, None)
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, qid, WorkflowHarness.Principal).left.map(_.code),
      Left("NO_ANSWER")
    )
    // The retry's model output differs; no CONFLICT, because no answer or audit was stored.
    val retry = workflow(otherModel).run(qid, question, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )
    assertEquals(
      retry.writes,
      AuditWrites(
        Some(WriteOutcome.Unchanged),
        WriteOutcome.Unchanged,
        WriteOutcome.Created,
        WriteOutcome.Created
      )
    )
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, qid, WorkflowHarness.Principal),
      Right(retry.answer)
    )
  }

  test("an answer write failure after the audit: the same answer completes, another fails closed") {
    val sessions = scholarchain.storage.dynamodb.QuerySessionRepository.fromConfig(
      new AnswerWritesFail(shared.env.dynamo),
      storage.retrier,
      scholarchain.storage.common.Clock.system,
      scholarchain.rag.RagFixtures.config.dynamodb
    )
    val broken = ports.copy(sessions = sessions)
    val qid = WorkflowHarness.queryId()
    val first = workflow(new EchoModel(), broken).run(qid, question, WorkflowHarness.Principal)
    assert(first.left.exists(_.code == "ANSWER_WRITE_FAILED"), first.toString)
    val audited = storage.queryAudits.get(qid).toOption.flatten
    assert(audited.isDefined, "the audit landed first")
    assertEquals(storage.querySessions.getAnswer(qid).toOption.flatten, None)
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, qid, WorkflowHarness.Principal).left.map(_.code),
      Left("NO_ANSWER")
    )
    // The retry computes the same answer: the stored audit is consistent, the answer is stored.
    val retry = workflow(new EchoModel()).run(qid, question, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )
    assertEquals(retry.audit, audited.get, "the first audit is the audit of the served answer")
    assertEquals(
      (retry.writes.audit, retry.writes.answer),
      (WriteOutcome.Unchanged, WriteOutcome.Created)
    )
    assertEquals(retry.audit.answerHash, retry.answer.provenance.answerHash)
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, qid, WorkflowHarness.Principal),
      Right(retry.answer)
    )

    // A retry with different output cannot complete under the same query ID; nothing is served.
    val qid2 = WorkflowHarness.queryId()
    assert(workflow(new EchoModel(), broken).run(qid2, question, WorkflowHarness.Principal).isLeft)
    val other = workflow(otherModel).run(qid2, question, WorkflowHarness.Principal)
    assert(other.left.exists(_.isInstanceOf[WorkflowError.AuditFailed]), other.toString)
    assertEquals(storage.querySessions.getAnswer(qid2).toOption.flatten, None)
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, qid2, WorkflowHarness.Principal).left.map(_.code),
      Left("NO_ANSWER")
    )
  }

  test("an answer without its audit is never servable") {
    val qid = WorkflowHarness.queryId()
    val bundleId = scholarchain.core.ids.EvidenceBundleId.of(qid, Vector.empty).toOption.get
    val empty = scholarchain.core.model.EvidenceBundle(
      scholarchain.core.model.EvidenceBundle.SchemaVersion,
      bundleId,
      qid,
      WorkflowHarness.binding.graphRunId,
      EvidenceBuilder.Version,
      Vector.empty,
      Vector.empty,
      Vector.empty
    )
    val orphan = AnswerPolicy.abstain(
      qid,
      empty,
      QueryPlanner.PlannerVersion,
      Vector("written without the workflow"),
      Vector.empty,
      Vector.empty
    )
    assert(storage.evidenceBundles.put(empty).isRight)
    assert(storage.querySessions.putAnswer(orphan).isRight)
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, qid, WorkflowHarness.Principal).left.map(_.code),
      Left("UNAUDITED")
    )
    val served = WorkflowHarness.build().workflow.run(
      WorkflowHarness.queryId(),
      question,
      WorkflowHarness.Principal
    )
      .fold(e => fail(e.toString), identity)
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, served.audit.queryId, WorkflowHarness.Principal),
      Right(served.answer)
    )
  }

  /**
   * Serves every QuerySession ANSWER item rewritten by `f`, as a writer with table access would
   * store it: the payload re-encoded and its item content hash recomputed.
   */
  private final class AnswerRewritten(
      inner: DynamoStore,
      f: scholarchain.core.model.AnswerResponse => scholarchain.core.model.AnswerResponse
  ) extends DynamoStore {
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) = inner.putItem(t, item, c)
    def getItem(t: LogicalTable, key: Item.Item) = inner.getItem(t, key).map(_.map { it =>
      if (!Item.str(it, "recordKey").contains("ANSWER")) it
      else {
        val stored = upickle.default.read[scholarchain.core.model.AnswerResponse](
          Item.str(it, "payload").get
        )
        val json = upickle.default.write(f(stored))
        it ++ Map(
          "payload" -> scholarchain.storage.dynamodb.AttrValue.S(json),
          scholarchain.storage.dynamodb.ImmutableWrites.ContentHashAttr ->
            scholarchain.storage.dynamodb.AttrValue.S(
              scholarchain.core.ids.ContentHash.ofText(json)
            )
        )
      }
    })
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, c, limit, start)
  }

  test("N5: an answer rewritten out of band with its provenance hash kept is never served") {
    val served =
      workflow(new EchoModel()).run(WorkflowHarness.queryId(), question, WorkflowHarness.Principal)
        .fold(e => fail(e.toString), identity)
    val qid = served.audit.queryId
    assert(served.answer.claims.nonEmpty)
    def portsServing(
        f: scholarchain.core.model.AnswerResponse => scholarchain.core.model.AnswerResponse
    ) =
      ports.copy(sessions =
        scholarchain.storage.dynamodb.QuerySessionRepository.fromConfig(
          new AnswerRewritten(shared.env.dynamo, f),
          storage.retrier,
          scholarchain.storage.common.Clock.system,
          scholarchain.rag.RagFixtures.config.dynamodb
        )
      )
    // The unmodified answer is served through the same read path.
    assertEquals(
      CollaborationWorkflow.servableAnswer(portsServing(identity), qid, WorkflowHarness.Principal),
      Right(served.answer)
    )
    val rewrites
        : Vector[(
            String,
            scholarchain.core.model.AnswerResponse => scholarchain.core.model.AnswerResponse
        )] =
      Vector(
        "summary" -> (x => x.copy(summary = x.summary + " Hector Ramos is the top bridge.")),
        "claim text" ->
          (x =>
            x.copy(claims =
              x.claims.updated(
                0,
                x.claims(0).copy(text = "Bruno Okafor has 99 distinct coauthors.")
              )
            )
          ),
        "a claim's evidence IDs" ->
          (x =>
            x.copy(claims =
              x.claims.updated(
                0,
                x.claims(0).copy(evidenceIds =
                  x.evidenceIds.filterNot(x.claims(0).evidenceIds.contains).take(1) ++
                    x.claims(0).evidenceIds
                )
              )
            )
          )
      )
    rewrites.foreach { case (what, f) =>
      val tampered = f(served.answer)
      assertNotEquals(tampered, served.answer, what)
      assertEquals(tampered.provenance.answerHash, served.audit.answerHash, s"$what: hash kept")
      assertEquals(
        CollaborationWorkflow.servableAnswer(
          portsServing(f),
          qid,
          WorkflowHarness.Principal
        ).left.map(_.code),
        Left("ANSWER_HASH_MISMATCH"),
        what
      )
    }
  }

  test("N5: servableAnswer optionally re-checks metric facts against the metric store") {
    val served =
      workflow(new EchoModel()).run(WorkflowHarness.queryId(), question, WorkflowHarness.Principal)
        .fold(e => fail(e.toString), identity)
    val qid = served.audit.queryId
    assert(served.bundle.graphEvidence.exists(
      _.evidenceType == scholarchain.core.model.EvidenceType.MetricRecord
    ))
    val cfg = WorkflowHarness.config()
    val access = new GraphAccess(storage.graphReader(graph()), storage.metricsReader, cfg)
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, qid, WorkflowHarness.Principal, Some(access)),
      Right(served.answer)
    )
    // A metric store without the cited records: the re-check refuses.
    val lost = new DynamoStore {
      def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) =
        shared.env.dynamo.putItem(t, item, c)
      def getItem(t: LogicalTable, key: Item.Item) = Right(None)
      def query(
          t: LogicalTable,
          index: Option[String],
          c: KeyCondition,
          limit: Int,
          start: Option[Item.Item]
      ): Either[StorageError, QueryPage] = shared.env.dynamo.query(t, index, c, limit, start)
    }
    val emptyMetrics = new GraphAccess(
      storage.graphReader(graph()),
      new scholarchain.storage.loaders.MetricsReader(lost, storage.retrier, 10),
      cfg
    )
    assertEquals(
      CollaborationWorkflow.servableAnswer(
        ports,
        qid,
        WorkflowHarness.Principal,
        Some(emptyMetrics)
      ).left.map(_.code),
      Left("EVIDENCE_RECHECK_FAILED")
    )
    // A re-check bound to another graph run refuses too.
    val otherRun = WorkflowConfig.from(
      WorkflowHarness.scholarChainConfig(),
      GraphBinding.of(
        "run-" + "0" * 64,
        scholarchain.rag.RagFixtures.GraphPolicy,
        scholarchain.rag.RagFixtures.MetricVersion,
        scholarchain.rag.RagFixtures.Sources
      ).fold(e => fail(e), identity)
    ).fold(e => fail(e), identity)
    val other = new GraphAccess(storage.graphReader(graph()), storage.metricsReader, otherRun)
    assertEquals(
      CollaborationWorkflow.servableAnswer(
        ports,
        qid,
        WorkflowHarness.Principal,
        Some(other)
      ).left.map(_.code),
      Left("EVIDENCE_RECHECK_FAILED")
    )
  }

  test("stage timings stay non-negative and within latencyMs when the clock steps back") {
    val clock = new ManualWorkflowClock()
    val stepping = new ModelClient {
      val echo = new EchoModel()
      def complete(r: ModelRequest) = { clock.advance(30); clock.stepBack(50); echo.complete(r) }
    }
    val b = WorkflowHarness.build(stepping, clock = clock)
    val r =
      b.workflow.run(WorkflowHarness.queryId(), question, WorkflowHarness.Principal).fold(
        e => fail(e.toString),
        identity
      )
    assert(r.audit.stageTimings.nonEmpty)
    assert(r.audit.stageTimings.forall(_.millis >= 0), r.audit.stageTimings.toString)
    assert(r.audit.modelAttempts.forall(_.latencyMs >= 0))
    assert(r.audit.stageTimings.map(_.millis).sum <= r.audit.latencyMs)
    assertEquals(Validator.validate(r.audit), Vector.empty)

    val sc = new StageClock(clock)
    clock.advance(10); sc.mark("a")
    clock.stepBack(100); sc.mark("b")
    clock.advance(95); sc.mark("c")
    clock.advance(20); sc.mark("d")
    assertEquals(sc.timings, Vector("a" -> 10L, "b" -> 0L, "c" -> 0L, "d" -> 15L))
    assertEquals(sc.elapsedMillis, 25L)
  }

  test("issues are sanitized: no control characters, at most 300 code points, valid codes") {
    val raw = "line one\nline two\r\n\ttabbed\u0000nul " + ("😀" * 400)
    val i = Issues.of("Semantic Context", "storage error!", raw)
    assertEquals(i.stage, "semantic-context")
    assertEquals(i.code, "STORAGE_ERROR_")
    assert(!i.message.exists(Character.isISOControl), i.message)
    assert(i.message.startsWith("line one line two tabbed nul "))
    assertEquals(i.message.codePointCount(0, i.message.length), 300)
    assert(!Character.isHighSurrogate(i.message.last), "never cut inside a surrogate pair")
    assertEquals(Issues.sanitize(i), i)
    assertEquals(Issues.of("x", "", " \n ").message, "ISSUE")
    assert(QueryAuditRecord.isStageName(i.stage) && QueryAuditRecord.isIssueCode(i.code))

    // Issues of a real run (a Neptune timeout) pass the audit validator and are stored.
    val tight = WorkflowHarness.build(executor = graph(maxExpansions = 1))
    val r =
      tight.workflow.run(WorkflowHarness.queryId(), question, WorkflowHarness.Principal).fold(
        e => fail(e.toString),
        identity
      )
    assert(r.audit.issues.exists(_.code == "TIMEOUT"))
    assert(r.audit.issues.forall(x =>
      !x.message.exists(Character.isISOControl) && x.message.codePointCount(0, x.message.length) <=
        300
    ))
    assertEquals(storage.queryAudits.get(r.audit.queryId).toOption.flatten, Some(r.audit))
  }

  // ---- the submitting principal (query-audit-v2, repair-07) -----------------------------------

  test("the authenticated principal is recorded in the stored audit") {
    Vector(WorkflowHarness.Principal, "analyst-7", "0").foreach { principal =>
      val qid = WorkflowHarness.queryId()
      val r = workflow(new EchoModel()).run(qid, question, principal)
        .fold(e => fail(e.toString), identity)
      assertEquals(r.audit.principalId, Some(principal))
      assertEquals(r.audit.schemaVersion, QueryAuditRecord.SchemaVersion)
      val stored = storage.queryAudits.get(qid).toOption.flatten
      assertEquals(stored, Some(r.audit))
      assertEquals(stored.flatMap(_.principalId), Some(principal), "the principal survives storage")
      assert(QueryAuditRecord.isRecordedFor(stored.get, principal))
      assert(!QueryAuditRecord.isRecordedFor(stored.get, "someone-else"))
      assertEquals(
        CollaborationWorkflow.servableAnswer(ports, qid, principal),
        Right(r.answer)
      )
    }
    // Abstaining paths record the principal too (refused plan, unparsed name, unresolved name).
    Vector(
      "Who has the most coauthors between 2026 and 2015?",
      "Who are the coauthors of Zhang?",
      "Who are the coauthors of Wei Zhang?"
    ).foreach { q =>
      val r = workflow(new EchoModel()).run(WorkflowHarness.queryId(), q, "analyst-7")
        .fold(e => fail(e.toString), identity)
      assert(r.answer.abstained, q)
      assertEquals(r.audit.principalId, Some("analyst-7"), q)
      assertEquals(storage.queryAudits.get(r.audit.queryId).toOption.flatten, Some(r.audit), q)
    }
  }

  test("a malformed principal is an INVALID_REQUEST: nothing is written, no stage is reported") {
    val malformed = Vector(
      null,
      "",
      "Not A Principal",
      "Demo-Client",
      "-demo",
      "demo_client",
      "demo-client\n",
      "a" * 65
    )
    malformed.foreach { principal =>
      val stages = scala.collection.mutable.ArrayBuffer.empty[String]
      val listener: StageListener = (stage, _) => { stages += stage; () }
      val model = new EchoModel()
      val wf = workflow(model)
      val qid = WorkflowHarness.queryId()
      val withListener = wf.run(qid, question, principal, listener)
      assertEquals(
        withListener.left.map(e => (e.code, e.message)),
        Left(("INVALID_REQUEST", "malformed principal ID")),
        String.valueOf(principal)
      )
      assertEquals(wf.run(qid, question, principal).left.map(_.code), Left("INVALID_REQUEST"))
      assertEquals(stages.toVector, Vector.empty, "no stage is reported")
      assert(model.requests.isEmpty, "no model call")
      assertEquals(storage.querySessions.getPlan(qid).toOption.flatten, None)
      assertEquals(storage.querySessions.getAnswer(qid).toOption.flatten, None)
      assertEquals(storage.queryAudits.get(qid).toOption.flatten, None)
      assertEquals(
        CollaborationWorkflow.servableAnswer(ports, qid, principal).left.map(_.code),
        Left(CollaborationWorkflow.PrincipalMismatch)
      )
    }
  }

  test("the same query ID under another principal fails closed and serves nothing of the first") {
    val qid = WorkflowHarness.queryId()
    val first = workflow(new EchoModel()).run(qid, question, WorkflowHarness.Principal)
      .fold(e => fail(e.toString), identity)
    // Same question, same evidence, same model output: only the principal differs.
    val other = workflow(new EchoModel()).run(qid, question, "other-client")
    other match {
      case Left(e: WorkflowError.AuditFailed) =>
        assert(!e.message.contains(WorkflowHarness.Principal), "the other principal is not named")
      case x => fail(s"expected AUDIT_FAILED, got $x")
    }
    // The stored audit and answer are untouched and still served to their own principal only.
    assertEquals(storage.queryAudits.get(qid).toOption.flatten, Some(first.audit))
    assertEquals(storage.querySessions.getAnswer(qid).toOption.flatten, Some(first.answer))
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, qid, "other-client").left.map(_.code),
      Left(CollaborationWorkflow.PrincipalMismatch)
    )
    assertEquals(
      CollaborationWorkflow.servableAnswer(ports, qid, WorkflowHarness.Principal),
      Right(first.answer)
    )
    // The owner's identical replay is still idempotent.
    val again = workflow(new EchoModel()).run(qid, question, WorkflowHarness.Principal)
      .fold(e => fail(e.toString), identity)
    assertEquals((again.audit, again.answer), (first.audit, first.answer))
    assertEquals(again.writes.audit, WriteOutcome.Unchanged)
  }

  /**
   * Serves every query audit item (`QA#` partition) re-encoded as a legacy query-audit-v1 record.
   */
  private final class AuditAsLegacyV1(inner: DynamoStore) extends DynamoStore {
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) = inner.putItem(t, item, c)
    def getItem(t: LogicalTable, key: Item.Item) = inner.getItem(t, key).map(_.map { it =>
      if (!Item.str(it, "bundleId").exists(_.startsWith("QA#"))) it
      else {
        val stored = upickle.default.read[QueryAuditRecord](Item.str(it, "auditJson").get)
        val legacy = stored.copy(
          schemaVersion = QueryAuditRecord.LegacySchemaVersionV1,
          principalId = None,
          schemaVersions = stored.schemaVersions.map(v =>
            if (v == QueryAuditRecord.SchemaVersion) QueryAuditRecord.LegacySchemaVersionV1 else v
          )
        )
        val json = upickle.default.write(legacy)
        it ++ Map(
          "auditJson" -> scholarchain.storage.dynamodb.AttrValue.S(json),
          "auditSchemaVersion" ->
            scholarchain.storage.dynamodb.AttrValue.S(QueryAuditRecord.LegacySchemaVersionV1),
          scholarchain.storage.dynamodb.ImmutableWrites.ContentHashAttr ->
            scholarchain.storage.dynamodb.AttrValue.S(
              scholarchain.core.ids.ContentHash.ofText(json)
            )
        )
      }
    })
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, c, limit, start)
  }

  test("a stored legacy query-audit-v1 audit (no principal) serves its answer to nobody") {
    val qid = WorkflowHarness.queryId()
    val first = workflow(new EchoModel()).run(qid, question, WorkflowHarness.Principal)
      .fold(e => fail(e.toString), identity)
    val legacyPorts =
      ports.copy(audits =
        new QueryAuditRepository(new AuditAsLegacyV1(shared.env.dynamo), storage.retrier)
      )
    val legacy = legacyPorts.audits.get(qid).toOption.flatten
    assertEquals(legacy.map(r => (r.schemaVersion, r.principalId)), Some(("query-audit-v1", None)))
    assertEquals(
      CollaborationWorkflow.servableAnswer(legacyPorts, qid, WorkflowHarness.Principal)
        .left.map(_.code),
      Left(CollaborationWorkflow.PrincipalMismatch)
    )
    // A replay over the legacy audit is not adopted either: no principal is recorded on it.
    val replay =
      workflow(new EchoModel(), legacyPorts).run(qid, question, WorkflowHarness.Principal)
    assert(replay.left.exists(_.isInstanceOf[WorkflowError.AuditFailed]), replay.toString)
    assertEquals(storage.querySessions.getAnswer(qid).toOption.flatten, Some(first.answer))
  }
}
