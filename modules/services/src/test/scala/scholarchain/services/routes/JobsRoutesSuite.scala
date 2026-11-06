package scholarchain.services.routes

import scholarchain.core.model.{AnswerResponse, QueryJobError}
import scholarchain.rag.workflow.WorkflowError
import scholarchain.services.ServiceFixtures.*
import scholarchain.services.http.ApiResponse
import scholarchain.services.worker.JobOutcome
import scholarchain.storage.common.StorageError

class JobsRoutesSuite extends munit.FunSuite {

  private def code(r: ApiResponse): String = json(r)("error")("code").str

  test("asynchronous query path: submit, QUEUED status, worker run, SUCCEEDED status and answer") {
    val w = new AsyncWorld
    val ref = w.submit()
    val jobId = ref("jobId").str
    val queryId = ref("queryId").str

    val queued = w.status(jobId)
    assertEquals(queued.status, 200, queued.body)
    val q = json(queued)
    assertEquals(q("schemaVersion").str, "job-status-v1")
    assertEquals(q("state").str, "QUEUED")
    assert(q("stage").isNull && q("startedAt").isNull && q("finishedAt").isNull &&
      q("error").isNull)
    assertEquals(q("attempt").num, 1.0)
    assertEquals(q("createdAt").str, "2026-11-05T12:00:00Z")
    assertEquals(q("links")("result").str, s"/v1/jobs/$jobId/result")

    val pending = w.result(jobId)
    assertEquals(pending.status, 202)
    assertEquals(header(pending, "Retry-After"), Some("1"))
    assertEquals(json(pending)("state").str, "QUEUED")
    assert(json(pending)("answer").isNull)

    w.clock.advance(1500L)
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    assertEquals(w.engine.calls.get(), 1)
    assertEquals(w.jobs.messages, Vector.empty, "acknowledged after the terminal write")

    val done = json(w.status(jobId))
    assertEquals(done("state").str, "SUCCEEDED")
    assertEquals(done("stage").str, "audit")
    assertEquals(done("startedAt").str, "2026-11-05T12:00:01.500Z")
    assertEquals(done("finishedAt").str, "2026-11-05T12:00:01.500Z")
    assertEquals(done("updatedAt").str, done("finishedAt").str)
    val r = w.result(jobId)
    assertEquals(r.status, 200, r.body)
    val body = json(r)
    assertEquals(body("schemaVersion").str, "job-result-v1")
    assertEquals(upickle.default.read[AnswerResponse](body("answer")), answerFor(queryId))
    assertEquals(body("links")("explain").str, s"/v1/explain/$queryId")
    assertEquals(body("links")("evidence").arr.size, answerFor(queryId).evidenceIds.size)
  }

  test("job status reports the workflow stage while the job runs") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    val seen = new java.util.concurrent.atomic.AtomicReference[ujson.Value](ujson.Null)
    // The workflow waits in "answer-synthesis" until that stage's progress write has been stored
    // (before: polling the status with a 5 s deadline).
    val written = new java.util.concurrent.CountDownLatch(1)
    w.jobs.slow.around = (t, item, proceed) => {
      val out = proceed()
      if (
        out.isRight && t == scholarchain.storage.dynamodb.LogicalTable.QueryJob &&
        jobOf(item).exists(_.stage.contains("answer-synthesis"))
      ) written.countDown()
      out
    }
    w.engine.onStage = st =>
      if (st == "answer-synthesis" && written.await(20, java.util.concurrent.TimeUnit.SECONDS))
        seen.set(json(w.status(jobId)))
    assertEquals(w.poll(), Vector(JobOutcome.Succeeded(jobId)))
    val mid = seen.get()
    assert(!mid.isNull, "the stage became visible while the workflow was still running")
    assertEquals(mid("state").str, "RUNNING")
    assertEquals(mid("stage").str, "answer-synthesis")
  }

  test("a FAILED job reports its typed error; its result is 200 with state FAILED and no answer") {
    val w = new AsyncWorld
    val jobId = w.submit()("jobId").str
    w.engine.failWith = Some(WorkflowError.InvalidRequest("planner refused: internal detail x9"))
    assertEquals(w.poll(), Vector(JobOutcome.Failed(jobId, "INVALID_REQUEST")))
    val s = json(w.status(jobId))
    assertEquals(s("state").str, "FAILED")
    assertEquals(
      upickle.default.read[QueryJobError](s("error")),
      QueryJobError("INVALID_REQUEST", "the workflow rejected the query", false)
    )
    val r = w.result(jobId)
    assertEquals(r.status, 200)
    assertEquals(json(r)("state").str, "FAILED")
    assert(json(r)("answer").isNull)
    assert(!r.body.contains("internal detail x9"), "downstream text is never returned")
  }

  test("jobs are principal-scoped: another principal's job is 404, exactly like a missing one") {
    val w = new AsyncWorld
    val jobId = w.submit(key = ClientKey)("jobId").str
    assertEquals(w.status(jobId, ClientKey).status, 200)
    val foreign = w.status(jobId, AllKey)
    assertEquals(foreign.status, 404)
    val missing = w.status("job-does-not-exist", AllKey)
    assertEquals(missing.status, 404)
    assertEquals(json(foreign)("error")("message"), json(missing)("error")("message"))
    assertEquals(w.result(jobId, AllKey).status, 404)
    assertEquals(w.result(jobId, ClientKey).status, 202)
  }

  test("jobs requests are validated and authorized; job-store failures are typed") {
    val w = new AsyncWorld
    assertEquals(w.status("not-a-job").status, 400)
    assertEquals(code(w.status("not-a-job")), "INVALID_REQUEST")
    assertEquals(w.status("job-x", ReaderKey).status, 403)
    assertEquals(w.jobsApi.call("GET", "/v1/jobs/job-x", key = None).status, 401)
    val jobId = w.submit()("jobId").str
    w.jobs.dynamo.injectFailures(StorageError.Timeout("query-jobs table read budget"))
    val t = w.status(jobId)
    assertEquals(t.status, 504)
    assertEquals(code(t), "TIMEOUT")
    assert(json(t)("error")("traceId").str.nonEmpty)
    w.jobs.dynamo.injectFailures(StorageError.Transient("dynamodb.us-east-1 connection reset"))
    val d = w.status(jobId)
    assertEquals(d.status, 502)
    assert(!d.body.contains("dynamodb"))
    assertEquals(w.status(jobId).status, 200, "recovered")
  }

  test("a SUCCEEDED job whose stored answer is not servable is 502, never an unaudited answer") {
    val w = new AsyncWorld
    val ref = w.submit()
    assertEquals(w.poll().size, 1)
    w.engine.answers.remove(ref("queryId").str)
    val r = w.result(ref("jobId").str)
    assertEquals(r.status, 502)
    assertEquals(code(r), "DEPENDENCY_FAILED")
  }
}
