package scholarchain.services.routes

import scholarchain.core.ids.ContentHash
import scholarchain.core.model.{IdempotencyState, QueryJobMessage, QueryJobState}
import scholarchain.rag.workflow.WorkflowError
import scholarchain.services.ServiceFixtures.*
import scholarchain.services.app.{IdempotencyKeys, QueryCanon}
import scholarchain.services.api.QueryRequest
import scholarchain.services.http.ApiResponse

class QueryRoutesSuite extends munit.FunSuite {

  private def code(r: ApiResponse): String = json(r)("error")("code").str

  test("a synchronous query returns the audited answer and links to its explanation and evidence") {
    val w = new QueryWorld
    val r = w.post(s"""{"question":"$Question"}""")
    assertEquals(r.status, 200, r.body)
    val body = json(r)
    assertEquals(body("schemaVersion").str, "query-response-v1")
    assertEquals(body("queryId").str, "qry-route-1")
    assertEquals(body("mode").str, "SYNC")
    assertEquals(body("status").str, "COMPLETED")
    val answer = upickle.default.read[scholarchain.core.model.AnswerResponse](body("answer"))
    assertEquals(answer, answerFor("qry-route-1"))
    assert(answer.claims.forall(_.evidenceIds.nonEmpty), "evidence-backed claims")
    assertEquals(body("links")("explain").str, "/v1/explain/qry-route-1")
    assertEquals(
      body("links")("evidence").arr.map(_.str).toVector,
      answer.evidenceIds.map(id => s"/v1/evidence/$id?bundleId=${answer.evidenceBundleId}")
    )
    assertEquals(header(r, "Idempotent-Replayed"), None)
    assertEquals(w.engine.calls.get(), 1)
    assertEquals(w.engine.lastQuestion, Some(Question))
    assertEquals(w.jobs.messages.size, 0, "a synchronous query enqueues nothing")
  }

  test("invalid JSON is 400 INVALID_JSON and never reaches the workflow") {
    val w = new QueryWorld
    Vector("{", """{"question": }""", "not json", "").foreach { b =>
      val r = w.post(b)
      assertEquals(r.status, 400, b)
      assertEquals(code(r), "INVALID_JSON")
      assert(json(r)("error")("traceId").str.nonEmpty)
    }
    assertEquals(w.engine.calls.get(), 0)
  }

  test("schema violations are 400 INVALID_REQUEST; a wrong media type is 415") {
    val w = new QueryWorld
    Vector(
      """{}""",
      """{"question":42}""",
      """{"question":"q","extra":true}""",
      """{"question":"q","mode":"LATER"}""",
      """{"question":"q","constraints":{"depth":2}}""",
      """{"question":"   "}""",
      s"""{"question":"${"x" * 201}"}""",
      """{"question":"a\u0007b"}""",
      """{"question":"q","constraints":{"timeoutMs":99}}""",
      """{"question":"q","constraints":{"timeoutMs":5001}}""",
      """{"question":"q","constraints":{"timeoutMs":"1500"}}""",
      """{"question":"q","constraints":[]}""",
      """{"question":"q","mode":1}""",
      """[]"""
    ).foreach { b =>
      val r = w.post(b)
      assertEquals(r.status, 400, b)
      assertEquals(code(r), "INVALID_REQUEST", b)
    }
    val media = w.post(s"""{"question":"q"}""", Map("content-type" -> "text/plain"))
    assertEquals(media.status, 415)
    assertEquals(w.engine.calls.get(), 0)
  }

  test("unsupported query constraints are 422 UNSUPPORTED_CONSTRAINT naming each constraint") {
    val w = new QueryWorld
    val r = w.post(
      """{"question":"q","constraints":{"window":{"startYear":2015,"endYear":2026},"maxPathDepth":3}}"""
    )
    assertEquals(r.status, 422)
    assertEquals(code(r), "UNSUPPORTED_CONSTRAINT")
    assertEquals(
      json(r)("error")("details").arr.map(_("field").str).toVector,
      Vector("constraints.window", "constraints.maxPathDepth")
    )
    assertEquals(w.engine.calls.get(), 0)
    val ok = w.post("""{"question":"q","constraints":{"timeoutMs":1500}}""")
    assertEquals(ok.status, 200, "timeoutMs is supported")
  }

  test("an asynchronous query is 202 with a job reference and Location; the job is queued") {
    val w = new QueryWorld
    val r = w.post(s"""{"question":"$Question","mode":"ASYNC"}""")
    assertEquals(r.status, 202, r.body)
    val b = json(r)
    assertEquals(b("schemaVersion").str, "job-reference-v1")
    assertEquals(b("jobId").str, "job-route-0001")
    assertEquals(b("queryId").str, "qry-route-1")
    assertEquals(b("mode").str, "ASYNC")
    assertEquals(b("state").str, "QUEUED")
    assertEquals(b("links")("job").str, "/v1/jobs/job-route-0001")
    assertEquals(b("links")("result").str, "/v1/jobs/job-route-0001/result")
    assertEquals(header(r, "Location"), Some("/v1/jobs/job-route-0001"))
    val job = w.jobs.ledger.get("job-route-0001").toOption.flatten.get
    assertEquals(job.state, QueryJobState.Queued)
    assertEquals(job.principalId, "test-operator")
    assertEquals(job.questionHash, ContentHash.ofText(Question))
    val msgs = w.jobs.messages
    assertEquals(msgs.size, 1)
    val m = upickle.default.read[QueryJobMessage](msgs.head._2)
    assertEquals(
      (m.jobId, m.queryId, m.question, m.attempt),
      ("job-route-0001", "qry-route-1", Question, 1)
    )
    assertEquals(w.engine.calls.get(), 0, "the workflow never runs in the request thread")
  }

  test(
    "idempotent repeated request: same key and body replays the original answer; the workflow ran once"
  ) {
    val w = new QueryWorld
    val key = Map("idempotency-key" -> "client-key-0001")
    val first = w.post(s"""{"question":"$Question"}""", key)
    assertEquals(first.status, 200, first.body)
    // Same request, different key order and whitespace and an explicit default.
    val second = w.post(s"""{ "mode": "SYNC", "question": "$Question" }""", key)
    assertEquals(second.status, 200, second.body)
    assertEquals(header(second, "Idempotent-Replayed"), Some("true"))
    assertEquals(json(second)("queryId").str, json(first)("queryId").str)
    assertEquals(json(second)("answer"), json(first)("answer"))
    assertEquals(w.engine.calls.get(), 1, "the workflow ran exactly once")
    val other = w.post(s"""{"question":"$Question"}""", Map("idempotency-key" -> "client-key-0002"))
    assertEquals(json(other)("queryId").str, "qry-route-3", "another key is another request")
    assertEquals(w.engine.calls.get(), 2)
  }

  test(
    "the same key with a different body is 409 IDEMPOTENCY_CONFLICT; keys are never echoed or stored"
  ) {
    val w = new QueryWorld
    val rawKey = "client-secret-looking-key-77"
    val key = Map("idempotency-key" -> rawKey)
    assertEquals(w.post("""{"question":"q one"}""", key).status, 200)
    val conflict = w.post("""{"question":"q two"}""", key)
    assertEquals(conflict.status, 409)
    assertEquals(code(conflict), "IDEMPOTENCY_CONFLICT")
    assertEquals(json(conflict)("error")("retryable").bool, false)
    assert(json(conflict)("error")("traceId").str.nonEmpty)
    val asyncSameKey = w.post("""{"question":"q one","mode":"ASYNC"}""", key)
    assertEquals(asyncSameKey.status, 409, "the mode is part of the body")
    assertEquals(w.engine.calls.get(), 1)
    Vector(conflict, asyncSameKey).foreach(r => assert(!r.body.contains(rawKey)))
    assert(!w.svc.log.all.exists(_.contains(rawKey)), "never logged")
    val stored = scholarchain.storage.dynamodb.LogicalTable.serviceTables
      .flatMap(w.jobs.dynamo.items(_))
      .map(_.toString)
      .mkString("\n")
    assert(stored.nonEmpty)
    assert(!stored.contains(rawKey), "only the key's hash is stored")
    assert(stored.contains(IdempotencyKeys.keyHash(rawKey)))
  }

  test("keys are scoped by principal: another principal's identical key is a separate request") {
    val w = new QueryWorld
    val key = Map("idempotency-key" -> "shared-key-1")
    assertEquals(w.post("""{"question":"q one"}""", key).status, 200)
    val other = w.svc.call(
      "POST",
      "/v1/query",
      """{"question":"q two"}""",
      Some(ClientKey),
      key
    )
    assertEquals(other.status, 200, "no conflict across principals")
    assertEquals(w.engine.calls.get(), 2)
  }

  test(
    "a concurrent in-progress duplicate is 409 IDEMPOTENCY_IN_PROGRESS (retryable) until the original ends"
  ) {
    val w = new QueryWorld
    val key = Map("idempotency-key" -> "slow-key-1")
    val entered = new java.util.concurrent.CountDownLatch(1)
    val release = new java.util.concurrent.CountDownLatch(1)
    w.engine.onStage = st => if (st == "audit") { entered.countDown(); release.await() }
    val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
    try {
      val first = pool.submit(new java.util.concurrent.Callable[ApiResponse] {
        def call(): ApiResponse = w.post("""{"question":"q"}""", key)
      })
      assert(entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
      val dup = w.post("""{"question":"q"}""", key)
      assertEquals(dup.status, 409)
      assertEquals(code(dup), "IDEMPOTENCY_IN_PROGRESS")
      assertEquals(json(dup)("error")("retryable").bool, true)
      assertEquals(header(dup, "Retry-After"), Some("1"))
      release.countDown()
      assertEquals(first.get(10, java.util.concurrent.TimeUnit.SECONDS).status, 200)
      val replay = w.post("""{"question":"q"}""", key)
      assertEquals(replay.status, 200)
      assertEquals(header(replay, "Idempotent-Replayed"), Some("true"))
      assertEquals(w.engine.calls.get(), 1)
    } finally {
      release.countDown()
      val _ = pool.shutdownNow()
    }
  }

  test(
    "a failed keyed request can be retried with the same key once the whole original call (claim time plus the full time limit) has passed"
  ) {
    val w = new QueryWorld(threshold = 10)
    val key = Map("idempotency-key" -> "retry-key-1")
    w.engine.failWith = Some(WorkflowError.AuditFailed("audit: TRANSIENT"))
    assertEquals(w.post("""{"question":"q"}""", key).status, 502)
    w.engine.failWith = None
    assertEquals(w.post("""{"question":"q"}""", key).status, 409, "may still be running")
    // Before: the window ended at createdAt + maxTimeoutMs, although the original call may start
    // its workflow up to one store-call limit after createdAt. Still in progress here:
    w.clock.advance(DefaultQuerySettings.maxTimeoutMs)
    val inWindow = w.post("""{"question":"q"}""", key)
    assertEquals(inWindow.status, 409, inWindow.body)
    assertEquals(code(inWindow), "IDEMPOTENCY_IN_PROGRESS")
    w.clock.advance(DefaultQuerySettings.storeTimeoutMs - 1L)
    assertEquals(w.post("""{"question":"q"}""", key).status, 409, "1 ms before the window ends")
    assertEquals(w.engine.calls.get(), 1)
    w.clock.advance(1L)
    val retried = w.post("""{"question":"q"}""", key)
    assertEquals(retried.status, 200, retried.body)
    assertEquals(json(retried)("queryId").str, "qry-route-1", "rerun under the original query ID")
    val replay = w.post("""{"question":"q"}""", key)
    assertEquals(header(replay, "Idempotent-Replayed"), Some("true"))
    assertEquals(w.engine.calls.get(), 2)
  }

  test("an expired idempotency record is reclaimed: the key can be reused for a different body") {
    val w = new QueryWorld
    val key = Map("idempotency-key" -> "expiring-key")
    assertEquals(w.post("""{"question":"q one"}""", key).status, 200)
    assertEquals(w.post("""{"question":"q two"}""", key).status, 409)
    w.clock.advance(DefaultQuerySettings.idempotencyTtlSeconds * 1000L + 1000L)
    val reused = w.post("""{"question":"q two"}""", key)
    assertEquals(reused.status, 200, reused.body)
    assertEquals(header(reused, "Idempotent-Replayed"), None)
    assertEquals(w.engine.calls.get(), 2)
  }

  test("an idempotent asynchronous request returns the same job and enqueues no second job") {
    val w = new QueryWorld
    val key = Map("idempotency-key" -> "async-key-1")
    val body = s"""{"question":"$Question","mode":"ASYNC"}"""
    val first = w.post(body, key)
    assertEquals(first.status, 202, first.body)
    val second = w.post(body, key)
    assertEquals(second.status, 202)
    assertEquals(header(second, "Idempotent-Replayed"), Some("true"))
    assertEquals(json(second)("jobId").str, json(first)("jobId").str)
    assertEquals(json(second)("queryId").str, json(first)("queryId").str)
    assertEquals(w.jobs.messages.size, 1, "a completed replay only reads the job")
    assertEquals(w.jobs.ledger.get(json(first)("jobId").str).map(_.isDefined), Right(true))
    val record = w.jobs.idempotency.get(
      scholarchain.core.ids.IdempotencyRecordId.of(
        "test-operator",
        scholarchain.core.model.IdempotentOperation.PostQuery,
        IdempotencyKeys.keyHash("async-key-1")
      ).toOption.get
    ).toOption.flatten.get
    assertEquals(record.state, IdempotencyState.Completed)
    assertEquals(record.jobId, Some(json(first)("jobId").str))
    assertEquals(
      record.requestHash,
      QueryCanon.requestHash(QueryRequest(Question, scholarchain.services.api.QueryMode.Async))
    )
  }

  test("a malformed Idempotency-Key is 400 and is not echoed") {
    val w = new QueryWorld
    Vector("bad key", "x" * 129, "café").foreach { k =>
      val r = w.post("""{"question":"q"}""", Map("idempotency-key" -> k))
      assertEquals(r.status, 400, k)
      assert(!r.body.contains(k))
    }
    assertEquals(w.engine.calls.get(), 0)
  }

  test("a job-ledger create failure on the asynchronous path is a typed 502 and enqueues nothing") {
    val w = new QueryWorld(threshold = 10)
    w.jobs.dynamo.injectFailures(
      scholarchain.storage.common.StorageError.Transient("dynamodb endpoint reset")
    )
    val r = w.post("""{"question":"q","mode":"ASYNC"}""")
    assertEquals(r.status, 502)
    assertEquals(code(r), "DEPENDENCY_FAILED")
    assert(!r.body.contains("dynamodb"))
    assertEquals(w.jobs.messages.size, 0)
    assertEquals(w.jobs.ledger.get("job-route-0001"), Right(None), "no job was recorded")
  }

  test(
    "an unkeyed ASYNC request whose enqueue fails after the job was created leaves no orphan: the job is FAILED (ENQUEUE_FAILED)"
  ) {
    val w = new QueryWorld(threshold = 10)
    w.jobs.mq.injectFailures(
      scholarchain.storage.common.StorageError.Transient("sqs endpoint reset")
    )
    val r = w.post("""{"question":"q","mode":"ASYNC"}""")
    assertEquals(r.status, 502, r.body)
    assertEquals(code(r), "DEPENDENCY_FAILED")
    assert(!r.body.contains("sqs") && !r.body.contains("job-route-0001"))
    assertEquals(w.jobs.messages.size, 0)
    // Before: the job stayed QUEUED with no message until jobTtlSeconds.
    val job = w.jobs.ledger.get("job-route-0001").toOption.flatten.get
    assertEquals(job.state, QueryJobState.Failed)
    assertEquals(job.error.map(e => (e.code, e.retryable)), Some(("ENQUEUE_FAILED", true)))
    assertEquals(w.engine.calls.get(), 0)
  }

  test(
    "a keyed ASYNC request whose enqueue fails keeps its QUEUED job; the same-key retry enqueues it"
  ) {
    val w = new QueryWorld(threshold = 10)
    val key = Map("idempotency-key" -> "async-enqueue-retry")
    val body = """{"question":"q","mode":"ASYNC"}"""
    w.jobs.mq.injectFailures(scholarchain.storage.common.StorageError.Transient("reset"))
    assertEquals(w.post(body, key).status, 502)
    assertEquals(w.jobs.messages.size, 0)
    assertEquals(
      w.jobs.ledger.get("job-route-0001").map(_.map(_.state)),
      Right(Some(QueryJobState.Queued))
    )
    val retried = w.post(body, key)
    assertEquals(retried.status, 202, retried.body)
    assertEquals(json(retried)("jobId").str, "job-route-0001")
    assertEquals(w.jobs.messages.size, 1, "the retry completed the submission")
  }

  test(
    "the whole synchronous request is bounded by maxTimeoutMs: a slow idempotency claim shortens the workflow's time"
  ) {
    // maxTimeoutMs 1500 and the client asks for all of it. The claim "spends" its time on the
    // request's monotonic clock without sleeping (before: a 600 ms sleep and an elapsed-time bound).
    val settings = scholarchain.services.app.QuerySettings(200, 1500L, 100L, 1500L, 1000L, 86400L)
    val body = """{"question":"q","constraints":{"timeoutMs":1500}}"""
    def slowClaim(w: QueryWorld, spentMs: Long): Unit = {
      val once = new java.util.concurrent.atomic.AtomicBoolean(false)
      w.jobs.slow.around = (t, _, proceed) => {
        if (
          t == scholarchain.storage.dynamodb.LogicalTable.Idempotency &&
          once.compareAndSet(false, true)
        )
          w.mono.advanceMs(spentMs)
        proceed()
      }
    }
    // The claim spends 1450 ms; the workflow would answer after 1000 ms. Given the 1500 ms the
    // client asked for it would answer 200; cut to the 50 ms that remain, it is a 504.
    val w = new QueryWorld(settings = settings, threshold = 10)
    slowClaim(w, 1450L)
    w.engine.sleepMs = 1000L
    val r = w.post(body, Map("idempotency-key" -> "budget-key"))
    assertEquals(r.status, 504, r.body)
    assertEquals(code(r), "TIMEOUT")
    assertEquals(w.engine.calls.get(), 1)
    // A claim that spends the whole budget: 504 without calling the workflow at all.
    val spent = new QueryWorld(settings = settings, threshold = 10)
    slowClaim(spent, 1500L)
    val r2 = spent.post(body, Map("idempotency-key" -> "budget-key"))
    assertEquals(r2.status, 504, r2.body)
    assertEquals(code(r2), "TIMEOUT")
    assertEquals(spent.engine.calls.get(), 0)
  }

  test("the synchronous query runs the workflow for the authenticated principal") {
    val w = new QueryWorld
    assertEquals(w.post("""{"question":"q"}""", key = Some(ClientKey)).status, 200)
    assertEquals(w.engine.lastPrincipal, Some("test-client"))
  }

  test("an idempotent SYNC replay is served only from the answer stored for the caller") {
    val w = new QueryWorld
    val key = Map("idempotency-key" -> "replay-principal")
    assertEquals(w.post("""{"question":"q"}""", key).status, 200)
    val before = w.engine.storedReads.get()
    val replay = w.post("""{"question":"q"}""", key)
    assertEquals(replay.status, 200)
    assertEquals(w.engine.storedReads.get(), before + 1, "the replay read the stored answer")
    assertEquals(w.engine.calls.get(), 1)
  }

  test("a workflow that exceeds the time limit is 504 TIMEOUT") {
    val w = new QueryWorld
    // The workflow can only end by being interrupted at its time limit (before: a 3 s sleep).
    w.engine.onStage = st => if (st == "audit") new java.util.concurrent.CountDownLatch(1).await()
    val r = w.post("""{"question":"q","constraints":{"timeoutMs":150}}""")
    assertEquals(r.status, 504)
    assertEquals(code(r), "TIMEOUT")
    assertEquals(json(r)("error")("retryable").bool, true)
  }

  test("downstream failures map to 502 or 500 without leaking downstream text") {
    val w = new QueryWorld(threshold = 10)
    w.engine.failWith =
      Some(WorkflowError.AuditFailed("query audit: TRANSIENT: table scholarchain-audit-prod"))
    val audit = w.post("""{"question":"q"}""")
    assertEquals(audit.status, 502)
    assertEquals(code(audit), "DEPENDENCY_FAILED")
    assert(!audit.body.contains("scholarchain-audit-prod"))
    w.engine.failWith = Some(WorkflowError.Internal("boom at Synthesis.scala:12"))
    val internal = w.post("""{"question":"q"}""")
    assertEquals(internal.status, 500)
    assert(!internal.body.contains("Synthesis.scala"))
    w.engine.failWith = Some(WorkflowError.InvalidRequest("malformed query ID"))
    assertEquals(w.post("""{"question":"q"}""").status, 400)
  }

  test("repeated workflow failures open the circuit breaker: 503 CIRCUIT_OPEN without calling it") {
    val w = new QueryWorld(threshold = 2)
    w.engine.failWith = Some(WorkflowError.AnswerWriteFailed("answer: TRANSIENT"))
    assertEquals(w.post("""{"question":"q"}""").status, 502)
    assertEquals(w.post("""{"question":"q"}""").status, 502)
    val open = w.post("""{"question":"q"}""")
    assertEquals(open.status, 503)
    assertEquals(code(open), "CIRCUIT_OPEN")
    assertEquals(open.headers.find(_._1 == "Retry-After").map(_._2), Some("1"))
    assertEquals(w.engine.calls.get(), 2)
  }

  test("an unauthenticated or unauthorized query is refused before validation") {
    val w = new QueryWorld
    assertEquals(w.post("""{"question":"q"}""", key = None).status, 401)
    assertEquals(w.post("""{"question":"q"}""", key = Some("x" * 40)).status, 401)
    assertEquals(w.post("""{"question":"q"}""", key = Some(ReaderKey)).status, 403)
    assertEquals(w.post("{", key = None).status, 401)
    assertEquals(w.engine.calls.get(), 0)
  }
}
