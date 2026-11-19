package scholarchain.services.routes

import scholarchain.rag.workflow.{
  Abstention, AbstentionReason, AuditPorts, EchoModel, StageListener, WorkflowHarness,
  WorkflowWorld
}
import scholarchain.services.ServiceFixtures.*
import scholarchain.services.app.{AbstentionLog, AnswerEngine, QueryService}
import scholarchain.services.worker.JobOutcome

/**
 * Phase 14 repair 30, defect B: an abstaining workflow run's machine-readable reason (rag's
 * `WorkflowResult.abstention`, `abstention-reason-v1`) reaches the logs of query-api's synchronous
 * path and of the query worker as one structured `query_abstained` line with the query ID and
 * exactly `Abstention.logFields`, and never the question, the answer text, the principal, or a key.
 */
class AbstentionLogSuite extends munit.FunSuite {

  /** A question with a distinctive name, so any leak of it into a log line is visible. */
  private val Secretive =
    "How many distinct coauthors does Zebulon Quixotewright have in 2015-2026?"

  private val Truncated = Abstention(
    AbstentionReason.OutputTruncated,
    "answer-synthesis",
    2,
    Some("max_tokens"),
    Some(1024),
    Some(1024),
    retriesStoppedByDeadline = true
  )

  private val ExpectedFields = Vector(
    "abstentionReason" -> "OUTPUT_TRUNCATED",
    "abstentionStage" -> "answer-synthesis",
    "modelAttempts" -> "2",
    "modelStopReason" -> "max_tokens",
    "outputTokens" -> "1024",
    "maxOutputTokens" -> "1024",
    "retriesStoppedByDeadline" -> "true"
  )

  private def abstained(lines: Vector[String]): Vector[ujson.Value] =
    lines.map(ujson.read(_)).filter(_.obj.get("event").exists(_.str == AbstentionLog.Event))

  private def assertNoLeak(lines: Vector[String]): Unit =
    lines.foreach { l =>
      Vector(
        Secretive,
        "Zebulon",
        "Quixotewright",
        answerFor("qry-route-1").summary,
        Operator,
        AllKey
      ).foreach(s => assert(!l.contains(s), s"a log line carries '$s': $l"))
    }

  test("a synchronous abstained answer logs one query_abstained line with the reason fields") {
    val w = new QueryWorld
    w.engine.abstention = Some(Truncated)
    val r = w.post(ujson.write(ujson.Obj("question" -> Secretive)))
    assertEquals(r.status, 200, r.body)
    val queryId = json(r)("queryId").str
    val Vector(line) = abstained(w.serviceLog.all)
    assertEquals(
      line.obj.toVector.map { case (k, v) => k -> v.str },
      Vector("event" -> "query_abstained", "service" -> "query-api", "queryId" -> queryId) ++
        ExpectedFields
    )
    assertNoLeak(w.serviceLog.all)
    // The HTTP response is unchanged by the log: no abstention field in the response body.
    assert(!r.body.contains("abstentionReason"), r.body)
  }

  test("an answer without abstention logs no query_abstained line") {
    val w = new QueryWorld
    val r = w.post(ujson.write(ujson.Obj("question" -> Secretive)))
    assertEquals(r.status, 200, r.body)
    assertEquals(abstained(w.serviceLog.all), Vector.empty)
  }

  test("the query worker logs the abstention of a job with its job and query IDs") {
    val w = new AsyncWorld
    w.engine.abstention =
      Some(Abstention.withoutModel(AbstentionReason.NoEvidence, "evidence-builder"))
    val ref = w.submit(question = Secretive)
    val jobId = ref("jobId").str
    val queryId = ref("queryId").str
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    val Vector(line) = abstained(w.workerLog.all)
    assertEquals(
      line.obj.toVector.map { case (k, v) => k -> v.str },
      Vector(
        "event" -> "query_abstained",
        "service" -> "query-worker",
        "queryId" -> queryId,
        "jobId" -> jobId,
        "abstentionReason" -> "NO_EVIDENCE",
        "abstentionStage" -> "evidence-builder",
        "modelAttempts" -> "0",
        "modelStopReason" -> "none",
        "outputTokens" -> "unknown",
        "maxOutputTokens" -> "none",
        "retriesStoppedByDeadline" -> "false"
      )
    )
    assertNoLeak(w.workerLog.all ++ w.query.serviceLog.all)
  }

  test("a job that does not abstain logs no query_abstained line in the worker") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    assertEquals(abstained(w.workerLog.all), Vector.empty)
  }

  test("the workflow engine passes rag's abstention through instead of dropping it") {
    val loaded = new WorkflowWorld.Loaded
    val built = WorkflowHarness.build(model = new EchoModel(compact = true), loaded = loaded)
    val s = loaded.env.storage
    val engine =
      AnswerEngine.workflow(
        built.workflow,
        AuditPorts(s.querySessions, s.evidenceBundles, s.queryAudits)
      )
    val unknown = engine
      .answerOutcome(QueryService.newQueryIds(), Secretive, "demo-client", StageListener.NoOp)
      .fold(e => fail(e.toString), identity)
    assert(unknown.answer.abstained, unknown.answer.summary)
    assertEquals(unknown.abstention.map(_.code), Some(AbstentionReason.IdentityUnresolved))
    val refused = engine
      .answerOutcome(QueryService.newQueryIds(), "   ", "demo-client", StageListener.NoOp)
      .fold(e => fail(e.toString), identity)
    assertEquals(
      refused.abstention,
      Some(Abstention.withoutModel(AbstentionReason.PlanRefused, "query-planner"))
    )
    // The line built from a real abstention holds only the fixed fields.
    val line = ujson.read(AbstentionLog.line("query-api", "qry-x", None, unknown.abstention.get))
    assertEquals(
      line.obj.keys.toVector,
      Vector("event", "service", "queryId") ++ unknown.abstention.get.logFields.map(_._1)
    )
    assertNoLeak(Vector(ujson.write(line)))
  }
}
