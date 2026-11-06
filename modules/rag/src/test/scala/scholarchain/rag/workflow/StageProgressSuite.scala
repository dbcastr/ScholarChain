package scholarchain.rag.workflow

import scholarchain.core.model.QueryAuditRecord

/**
 * The stage-progress hook ([[StageListener]], `CollaborationWorkflow.run(queryId, question,
 * principalId, progress)`): stages are reported synchronously, in order, exactly as the audit
 * records them; a throwing listener is counted and never changes the result, the audit or the
 * deadline handling; every abstaining path reports the stages it reaches.
 */
class StageProgressSuite extends munit.FunSuite {
  import WorkflowWorld.*

  private val path = "What is the shortest path between Bruno Okafor and Esther Nakamura?"

  private val fullStages = Vector(
    "query-planner",
    "researcher-resolver",
    "collaboration-metrics",
    "path-finder",
    "community-analyst",
    "semantic-context",
    "evidence-builder",
    "answer-synthesis",
    "claim-verification",
    "audit"
  )

  /** Records every reported stage. */
  private final class Recorder extends StageListener {
    val seen = scala.collection.mutable.ArrayBuffer.empty[(String, Long)]
    def stageCompleted(stage: String, millis: Long): Unit = seen += stage -> millis
  }

  /** Records every reported stage, then throws. */
  private final class Thrower extends StageListener {
    val seen = scala.collection.mutable.ArrayBuffer.empty[String]
    def stageCompleted(stage: String, millis: Long): Unit = {
      seen += stage
      throw new IllegalStateException(s"listener broke at $stage with secret-looking text")
    }
  }

  /** The fake synthesis model, taking `ms` of monotonic time per call. */
  private final class TimedModel(clock: ManualWorkflowClock, ms: Long) extends ModelClient {
    val echo = new EchoModel()
    def complete(r: ModelRequest): Either[ModelFailure, ModelReply] = {
      clock.advance(ms); echo.complete(r)
    }
  }

  private def timings(r: WorkflowResult): Vector[(String, Long)] =
    r.audit.stageTimings.map(t => t.stage -> t.millis)

  private def ok(x: Either[WorkflowError, WorkflowResult]): WorkflowResult =
    x.fold(e => fail(s"${e.code}: ${e.message}"), identity)

  test("a successful run reports every stage, in order, equal to the audited stage timings") {
    val clock = new ManualWorkflowClock()
    val b = WorkflowHarness.build(new TimedModel(clock, 7), clock = clock)
    val rec = new Recorder
    val r = ok(b.workflow.run("qry-progress-1", path, WorkflowHarness.Principal, rec))
    assert(!r.answer.abstained, r.answer.summary)
    assertEquals(rec.seen.toVector, timings(r))
    assertEquals(rec.seen.toVector.map(_._1), fullStages)
    assert(rec.seen.forall { case (s, _) => QueryAuditRecord.isStageName(s) }, rec.seen)
    assertEquals(rec.seen.toVector.collect { case ("answer-synthesis", ms) => ms }, Vector(7L))
    assertEquals(b.workflow.stageListenerFailures, 0L)
  }

  test("each stage is reported synchronously, after it ran and before the next one starts") {
    val storage = shared.env.storage
    val model = new EchoModel()
    val b = WorkflowHarness.build(model)
    val qid = "qry-progress-2"
    val observed = scala.collection.mutable.ArrayBuffer.empty[(String, Int, Boolean, Boolean)]
    val caller = Thread.currentThread()
    val listener = new StageListener {
      def stageCompleted(stage: String, millis: Long): Unit = {
        assert(Thread.currentThread() eq caller, "the listener runs on the calling thread")
        observed +=
          ((
            stage,
            model.requests.size,
            storage.queryAudits.get(qid).toOption.flatten.isDefined,
            storage.querySessions.getAnswer(qid).toOption.flatten.isDefined
          ))
      }
    }
    val r = ok(b.workflow.run(qid, path, WorkflowHarness.Principal, listener))
    val byStage = observed.map(o => o._1 -> o).toMap
    assertEquals(observed.toVector.map(_._1), fullStages)
    assertEquals(byStage("evidence-builder")._2, 0, "no model call before synthesis")
    assertEquals(byStage("answer-synthesis")._2, 1, "synthesis ran before it was reported")
    assertEquals(
      (byStage("audit")._3, byStage("audit")._4),
      (false, false),
      "audit is reported before the audit record and the answer are written"
    )
    assertEquals(storage.queryAudits.get(qid).toOption.flatten, Some(r.audit))
  }

  test("a throwing listener yields the same result and audit as no listener, and is counted") {
    def runIn(listener: Option[StageListener]): (WorkflowResult, CollaborationWorkflow) = {
      val clock = new ManualWorkflowClock()
      val b = WorkflowHarness.build(new TimedModel(clock, 5), clock = clock, loaded = new Loaded)
      val r = listener match {
        case None => b.workflow.run("qry-progress-3", path, WorkflowHarness.Principal)
        case Some(l) => b.workflow.run("qry-progress-3", path, WorkflowHarness.Principal, l)
      }
      (ok(r), b.workflow)
    }
    val (plain, plainWf) = runIn(None)
    val thrower = new Thrower
    val (thrown, thrownWf) = runIn(Some(thrower))
    assertEquals(thrown, plain)
    assertEquals(thrown.audit, plain.audit)
    assert(!thrown.answer.abstained, thrown.answer.summary)
    assertEquals(thrown.audit.issues, plain.audit.issues)
    assert(!thrown.audit.issues.exists(_.message.contains("listener")), thrown.audit.issues)
    assertEquals(thrower.seen.toVector, fullStages, "a throw never stops later reports")
    assertEquals(thrownWf.stageListenerFailures, fullStages.size.toLong)
    assertEquals(plainWf.stageListenerFailures, 0L)
  }

  test("a throwing listener does not change deadline handling") {
    val deadline = WorkflowHarness.config().deadlineMs
    def runIn(listener: StageListener): (WorkflowResult, CollaborationWorkflow) = {
      val clock = new ManualWorkflowClock()
      val b = WorkflowHarness.build(
        new TimedModel(clock, deadline + 1),
        clock = clock,
        loaded = new Loaded
      )
      (ok(b.workflow.run("qry-progress-4", path, WorkflowHarness.Principal, listener)), b.workflow)
    }
    val (plain, _) = runIn(StageListener.NoOp)
    val thrower = new Thrower
    val (thrown, wf) = runIn(thrower)
    assert(plain.answer.abstained, plain.answer.summary)
    assert(plain.audit.issues.exists(_.code == "DEADLINE_EXCEEDED"), plain.audit.issues)
    assertEquals(thrown, plain)
    assertEquals(thrower.seen.toVector, fullStages.filterNot(_ == "claim-verification"))
    assertEquals(wf.stageListenerFailures, thrower.seen.size.toLong)
  }

  test("abstaining paths report the stages they reach, equal to their audited timings") {
    Vector(
      // Refused by the planner (start year after end year).
      ("Who has the most coauthors between 2026 and 2015?", Vector("query-planner", "audit")),
      // A person reference the planner could not read.
      ("Who are the coauthors of Zhang?", Vector("query-planner", "audit")),
      // A name that resolves to nobody.
      (
        "Who are the coauthors of Nobody Atall?",
        Vector("query-planner", "researcher-resolver", "evidence-builder", "audit")
      )
    ).zipWithIndex.foreach { case ((q, expected), i) =>
      val model = new EchoModel()
      val b = WorkflowHarness.build(model)
      val rec = new Recorder
      val r = ok(b.workflow.run(s"qry-progress-abstain-$i", q, WorkflowHarness.Principal, rec))
      assert(r.answer.abstained, q)
      assertEquals(rec.seen.toVector.map(_._1), expected, q)
      assertEquals(rec.seen.toVector, timings(r), q)
      assert(model.requests.isEmpty, q)

      val thrower = new Thrower
      val t = ok(WorkflowHarness.build(new EchoModel()).workflow.run(
        s"qry-progress-abstain-thrown-$i",
        q,
        WorkflowHarness.Principal,
        thrower
      ))
      assert(t.answer.abstained, q)
      assertEquals(thrower.seen.toVector, expected, q)
      assertEquals(t.audit.stageTimings.map(_.stage), expected, q)
    }
  }

  test("a null listener is an invalid request and writes nothing") {
    val storage = shared.env.storage
    val b = WorkflowHarness.build()
    assertEquals(
      b.workflow.run("qry-progress-null", path, WorkflowHarness.Principal, null).left.map(_.code),
      Left("INVALID_REQUEST")
    )
    assertEquals(storage.queryAudits.get("qry-progress-null").toOption.flatten, None)
    assertEquals(storage.querySessions.getPlan("qry-progress-null").toOption.flatten, None)
  }

  test("invalid requests report no stage") {
    val rec = new Recorder
    val b = WorkflowHarness.build()
    assertEquals(
      b.workflow.run("bad id", path, WorkflowHarness.Principal, rec).left.map(_.code),
      Left("INVALID_REQUEST")
    )
    assertEquals(
      b.workflow.run("qry-progress-5", null, WorkflowHarness.Principal, rec).left.map(_.code),
      Left("INVALID_REQUEST")
    )
    assertEquals(
      b.workflow.run("qry-progress-6", path, "Not A Principal", rec).left.map(_.code),
      Left("INVALID_REQUEST")
    )
    assertEquals(shared.env.storage.queryAudits.get("qry-progress-6").toOption.flatten, None)
    assertEquals(rec.seen.toVector, Vector.empty)
  }
}
