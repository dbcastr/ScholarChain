package scholarchain.adversarial.services

import scholarchain.adversarial.support.{GraphWorld, QueryHarness, ServiceHarness}
import scholarchain.adversarial.support.QueryHarness.q
import scholarchain.adversarial.support.ServiceHarness.{enc, errorCode, header}
import scholarchain.rag.workflow.WorkflowError

/**
 * REST API adversarial cases on the assembled services pipelines: authentication, authorization
 * (scopes and principal isolation), malformed bodies and request targets, time limits, replayed
 * requests and Idempotency-Key handling, and logging redaction.
 */
class ApiAdversarialSuite extends munit.FunSuite {

  private def graphApi = new ServiceHarness.GraphApi(GraphWorld.reader(GraphWorld.planOf(
    GraphWorld.Spec(Vector("A", "B"), Vector("A" -> "B"))
  )))
  private val nodeA = s"/v1/graph/nodes/${enc(GraphWorld.rid("A"))}"

  private def body(r: scholarchain.services.http.ApiResponse): ujson.Value = ujson.read(r.body)

  // ---------------------------------------------------------------------------------------------
  // Authentication
  // ---------------------------------------------------------------------------------------------

  test(
    "authentication: missing, malformed, wrong-scheme, short and unknown keys are 401 with a challenge"
  ) {
    val api = graphApi
    val cases: Vector[Map[String, String]] = Vector(
      Map.empty,
      Map("authorization" -> ""),
      Map("authorization" -> "Bearer"),
      Map("authorization" -> "Bearer "),
      Map("authorization" -> s"Basic ${ServiceHarness.GraphKey}"),
      Map("authorization" -> s"Token ${ServiceHarness.GraphKey}"),
      Map("authorization" -> "Bearer short-key"),
      Map("authorization" -> s"Bearer ${ServiceHarness.UnknownKey}"),
      Map("authorization" -> s"Bearer ${ServiceHarness.GraphKey}\r\nX-Admin: 1"),
      Map("authorization" -> s"Bearer ${ServiceHarness.GraphKey} ${ServiceHarness.GraphKey}"),
      Map("authorization" -> s"Bearer ${ServiceHarness.GraphKey.toUpperCase}"),
      Map("authorization" -> s"Bearer ${"a" * 513}")
    )
    cases.foreach { h =>
      val r = api.get(nodeA, key = None, headers = h)
      assertEquals(r.status, 401, s"$h -> ${r.body}")
      assertEquals(errorCode(r), "UNAUTHENTICATED")
      assertEquals(header(r, "WWW-Authenticate"), Some("Bearer realm=\"scholarchain\""))
    }
  }

  test("authentication failures never echo the presented credential") {
    val api = graphApi
    val presented = "Bearer " + ServiceHarness.UnknownKey
    val r = api.get(nodeA, key = None, headers = Map("authorization" -> presented))
    assertEquals(r.status, 401)
    assert(!r.body.contains(ServiceHarness.UnknownKey), r.body)
    assert(!r.headers.exists(_._2.contains(ServiceHarness.UnknownKey)), r.headers.toString)
  }

  test("the bearer scheme is case-insensitive and surrounding spaces are ignored (control)") {
    val api = graphApi
    val r = api.get(
      nodeA,
      key = None,
      headers = Map("authorization" -> s"  bearer ${ServiceHarness.GraphKey}  ")
    )
    assertEquals(r.status, 200, r.body)
  }

  // ---------------------------------------------------------------------------------------------
  // Authorization
  // ---------------------------------------------------------------------------------------------

  test(
    "authorization: a valid key without the route's scope is 403 naming the scope; no work is done"
  ) {
    val w = new QueryHarness.World
    val r = w.post(q("Who coauthored with Ada?"), key = Some(ServiceHarness.GraphKey))
    assertEquals(r.status, 403, r.body)
    assertEquals(errorCode(r), "FORBIDDEN")
    assertEquals(body(r)("error")("details")(0)("issue").str, "query:write")
    assertEquals(w.engine.calls.get, 0)
    val g = graphApi.get(nodeA, key = Some(ServiceHarness.QueryKey))
    assertEquals(g.status, 403, g.body)
    assertEquals(body(g)("error")("details")(0)("issue").str, "graph:read")
  }

  test(
    "authorization: /metrics needs metrics:read; /healthz and /readyz are open and reveal no internals"
  ) {
    val api = graphApi
    assertEquals(api.get("/metrics", key = None).status, 401)
    assertEquals(api.get("/metrics", key = Some(ServiceHarness.GraphKey)).status, 403)
    assertEquals(api.get("/metrics", key = Some(ServiceHarness.MetricsKey)).status, 200)
    val h = api.get("/healthz", key = None)
    assertEquals(h.status, 200)
    assertEquals(body(h).obj.keySet.toSet, Set("schemaVersion", "service", "status"))
    assertEquals(api.get("/readyz", key = None).status, 200)
  }

  test("authorization: a job is invisible to another principal (404, same as a missing job)") {
    val w = new QueryHarness.World
    val sub = w.post(q("Who coauthored with Ada?", "ASYNC"))
    assertEquals(sub.status, 202, sub.body)
    val jobId = body(sub)("jobId").str
    val mine = w.jobs.call("GET", s"/v1/jobs/$jobId", key = Some(ServiceHarness.QueryKey))
    assertEquals(mine.status, 200, mine.body)
    val theirs = w.jobs.call("GET", s"/v1/jobs/$jobId", key = Some(ServiceHarness.OtherQueryKey))
    val missing =
      w.jobs.call("GET", "/v1/jobs/job-adv-9999", key = Some(ServiceHarness.OtherQueryKey))
    assertEquals(theirs.status, 404, theirs.body)
    assertEquals(missing.status, 404)
    assertEquals(body(theirs)("error")("message"), body(missing)("error")("message"))
    val res =
      w.jobs.call("GET", s"/v1/jobs/$jobId/result", key = Some(ServiceHarness.OtherQueryKey))
    assertEquals(res.status, 404, res.body)
  }

  test("authorization: an Idempotency-Key never lets one principal replay another's answer") {
    val w = new QueryHarness.World
    val a = w.keyed(q("How many coauthors does Ada have?"), "shared-key-1")
    val b =
      w.keyed(q("How many coauthors does Ada have?"), "shared-key-1", ServiceHarness.OtherQueryKey)
    assertEquals(a.status, 200, a.body)
    assertEquals(b.status, 200, b.body)
    assertEquals(header(b, "Idempotent-Replayed"), None)
    assertNotEquals(body(a)("queryId").str, body(b)("queryId").str)
    assertEquals(w.engine.calls.get, 2)
  }

  // ---------------------------------------------------------------------------------------------
  // Malformed bodies and targets
  // ---------------------------------------------------------------------------------------------

  test(
    "malformed bodies: media type, invalid and truncated JSON, wrong shapes are typed 4xx, never 500"
  ) {
    val w = new QueryHarness.World
    def post(b: String, ct: Option[String]) =
      w.post(b, headers = ct.map("content-type" -> _).toMap)
    val cases: Vector[(String, Option[String], Int, String)] = Vector(
      (q("x"), None, 415, "UNSUPPORTED_MEDIA_TYPE"),
      (q("x"), Some("text/plain"), 415, "UNSUPPORTED_MEDIA_TYPE"),
      (q("x"), Some("application/json-patch+json"), 415, "UNSUPPORTED_MEDIA_TYPE"),
      ("", Some("application/json"), 400, "INVALID_JSON"),
      ("not json", Some("application/json"), 400, "INVALID_JSON"),
      ("""{"question":""", Some("application/json"), 400, "INVALID_JSON"),
      ("""{"question":"a"}}""", Some("application/json"), 400, "INVALID_JSON"),
      ("""{"question":"a",}""", Some("application/json"), 400, "INVALID_JSON"),
      ("[]", Some("application/json"), 400, "INVALID_REQUEST"),
      ("null", Some("application/json"), 400, "INVALID_REQUEST"),
      ("\"just a string\"", Some("application/json"), 400, "INVALID_REQUEST"),
      ("""{"question":42}""", Some("application/json"), 400, "INVALID_REQUEST"),
      ("""{"question":["a"]}""", Some("application/json"), 400, "INVALID_REQUEST"),
      ("""{"question":"a","mode":"TURBO"}""", Some("application/json"), 400, "INVALID_REQUEST"),
      ("""{"question":"a","mode":1}""", Some("application/json"), 400, "INVALID_REQUEST"),
      ("""{"question":"a","admin":true}""", Some("application/json"), 400, "INVALID_REQUEST"),
      (
        """{"question":"a","constraints":{"timeoutMs":"1000"}}""",
        Some("application/json"),
        400,
        "INVALID_REQUEST"
      ),
      ("""{"question":"a","constraints":[]}""", Some("application/json"), 400, "INVALID_REQUEST"),
      ("""{}""", Some("application/json"), 400, "INVALID_REQUEST"),
      ("""{"question":"   "}""", Some("application/json"), 400, "INVALID_REQUEST"),
      ("""{"question":"a\u0000b"}""", Some("application/json"), 400, "INVALID_REQUEST"),
      ("""{"question":"a\u001bb"}""", Some("application/json"), 400, "INVALID_REQUEST"),
      (q("x" * 201), Some("application/json"), 400, "INVALID_REQUEST"),
      (
        """{"question":"a","constraints":{"timeoutMs":50}}""",
        Some("application/json"),
        400,
        "INVALID_REQUEST"
      ),
      (
        """{"question":"a","constraints":{"timeoutMs":999999}}""",
        Some("application/json"),
        400,
        "INVALID_REQUEST"
      ),
      (
        """{"question":"a","constraints":{"window":{"startYear":2015,"endYear":2026}}}""",
        Some("application/json"),
        422,
        "UNSUPPORTED_CONSTRAINT"
      ),
      (
        """{"question":"a","constraints":{"maxPathDepth":9}}""",
        Some("application/json"),
        422,
        "UNSUPPORTED_CONSTRAINT"
      )
    )
    val wrong = cases.flatMap { case (b, ct, status, code) =>
      val r = post(b, ct)
      val got = scala.util.Try(errorCode(r)).getOrElse("<no error body>")
      if (r.status == status && got == code) None
      else Some(s"${b.take(60)} [$ct] -> ${r.status} $got")
    }
    assertEquals(wrong, Vector.empty, wrong.mkString("\n"))
    assertEquals(w.engine.calls.get, 0, "no malformed request reaches the workflow")
  }

  test("malformed bodies: parser messages and body fragments are never echoed in the error") {
    val w = new QueryHarness.World
    val canary = "CANARY-7f3a"
    val r = w.post(s"""{"question":"$canary", "x": }""")
    assertEquals(r.status, 400)
    assert(!r.body.contains(canary), r.body)
    val r2 = w.post(s"""{"question":"q","$canary":1}""")
    assertEquals(r2.status, 400)
    assert(!r2.body.contains(canary), r2.body)
  }

  test("malformed bodies: deeply nested JSON is rejected as a typed 4xx, not a crash") {
    val w = new QueryHarness.World
    val depth = 20000
    val r = scala.util.Try(w.post("[" * depth + "]" * depth))
    assert(r.isSuccess, s"the pipeline threw: ${r.failed.map(_.getClass.getName)}")
    assertEquals(r.get.status, 400, r.get.body)
    val obj = scala.util.Try(w.post("""{"question":""" + "[" * depth + "]" * depth + "}"))
    assert(obj.isSuccess, s"the pipeline threw: ${obj.failed.map(_.getClass.getName)}")
    assertEquals(obj.get.status, 400, obj.get.body)
  }

  test(
    "malformed targets: control characters, bad percent-encoding, overlong paths and queries are 400"
  ) {
    val api = graphApi
    val targets = Vector(
      s"/v1/graph/nodes/abc%00def",
      s"/v1/graph/nodes/abc%0d%0aSet-Cookie:%20x",
      s"/v1/graph/nodes/%zz",
      "/v1/graph/nodes/" + "a" * 2100,
      s"$nodeA/neighbors?" + (1 to 40).map(i => s"p$i=1").mkString("&"),
      s"$nodeA/neighbors?window=" + "9" * 4100
    )
    targets.foreach { t =>
      val r = api.get(t)
      assertEquals(r.status, 400, s"$t -> ${r.body}")
      assertEquals(errorCode(r), "INVALID_REQUEST")
    }
  }

  test(
    "graph parameters are refused, not clipped: depth, pageSize, window, edge type, forged cursor"
  ) {
    val api = graphApi
    val bad = Vector(
      "depth=2" -> 400,
      "depth=0" -> 400,
      "pageSize=0" -> 400,
      "pageSize=101" -> 400,
      "pageSize=1e2" -> 400,
      "window=2026-2015" -> 400,
      "window=2015-2026&edgeType=AUTHORED" -> 400,
      "window=2010-2026" -> 422,
      "edgeType=SUPPORTED_BY" -> 422,
      "edgeType=DROP_ALL" -> 400,
      "cursor=eyJ2IjoibmVpZ2hib3JzLWN1cnNvci12MSJ9" -> 400,
      "cursor=%25%25%25" -> 400
    )
    bad.foreach { case (qs, status) =>
      val r = api.get(s"$nodeA/neighbors?$qs")
      assertEquals(r.status, status, s"$qs -> ${r.body}")
    }
    val okPage = api.get(s"$nodeA/neighbors?pageSize=1")
    assertEquals(okPage.status, 200, okPage.body)
  }

  test("unknown routes are 404 and wrong methods 405 with Allow, before authentication") {
    val api = graphApi
    assertEquals(api.get("/v1/admin", key = None).status, 404)
    val m = api.svc.call("DELETE", nodeA, "", Some(ServiceHarness.GraphKey))
    assertEquals(m.status, 405)
    assertEquals(header(m, "Allow"), Some("GET"))
  }

  // ---------------------------------------------------------------------------------------------
  // Timeouts
  // ---------------------------------------------------------------------------------------------

  test("timeouts: a workflow slower than the client limit is 504 TIMEOUT within the limit") {
    val w = new QueryHarness.World
    w.engine.sleepMs = 3000L
    val t0 = System.nanoTime()
    val r = w.post("""{"question":"Who coauthored with Ada?","constraints":{"timeoutMs":200}}""")
    val ms = (System.nanoTime() - t0) / 1000000L
    assertEquals(r.status, 504, r.body)
    assertEquals(errorCode(r), "TIMEOUT")
    assertEquals(body(r)("error")("retryable").bool, true)
    assert(ms < 2000L, s"took $ms ms for a 200 ms limit")
  }

  test("timeouts: an exception inside the workflow is 500 INTERNAL with a fixed message") {
    val w = new QueryHarness.World
    w.engine.throwWith = Some(new IllegalStateException("db password=hunter2 at 10.0.0.12"))
    val r = w.post(q("Who coauthored with Ada?"))
    assertEquals(r.status, 500, r.body)
    assertEquals(errorCode(r), "INTERNAL")
    assert(!r.body.contains("hunter2") && !r.body.contains("10.0.0.12"), r.body)
  }

  // ---------------------------------------------------------------------------------------------
  // Replayed workflow and idempotency
  // ---------------------------------------------------------------------------------------------

  test("replay: the same key and body run the workflow once and replay the same answer") {
    val w = new QueryHarness.World
    val first = w.keyed(q("How many coauthors does Ada have?"), "k-replay-1")
    val again = w.keyed(q("How many coauthors does Ada have?"), "k-replay-1")
    assertEquals(first.status, 200, first.body)
    assertEquals(again.status, 200, again.body)
    assertEquals(header(again, "Idempotent-Replayed"), Some("true"))
    assertEquals(header(first, "Idempotent-Replayed"), None)
    assertEquals(body(again)("queryId"), body(first)("queryId"))
    assertEquals(body(again)("answer"), body(first)("answer"))
    assertEquals(w.engine.calls.get, 1)
  }

  test("replay: key order, whitespace and an explicit default mode do not change the request") {
    val w = new QueryHarness.World
    w.keyed(q("How many coauthors does Ada have?"), "k-canon-1")
    val reordered = """ { "mode" : "SYNC",  "question":"How many coauthors does Ada have?" } """
    val r = w.keyed(reordered, "k-canon-1")
    assertEquals(r.status, 200, r.body)
    assertEquals(header(r, "Idempotent-Replayed"), Some("true"))
    assertEquals(w.engine.calls.get, 1)
  }

  test("replay: the same key with a different body is 409 IDEMPOTENCY_CONFLICT; nothing runs") {
    val w = new QueryHarness.World
    w.keyed(q("How many coauthors does Ada have?"), "k-conflict-1")
    val r = w.keyed(q("How many coauthors does Bo have?"), "k-conflict-1")
    assertEquals(r.status, 409, r.body)
    assertEquals(errorCode(r), "IDEMPOTENCY_CONFLICT")
    val m = w.keyed(q("How many coauthors does Ada have?", "ASYNC"), "k-conflict-1")
    assertEquals(m.status, 409, "a different mode is a different request")
    assertEquals(w.engine.calls.get, 1)
  }

  test("replay: an async request replayed with its key returns the same job and enqueues once") {
    val w = new QueryHarness.World
    val a = w.keyed(q("Who coauthored with Ada?", "ASYNC"), "k-async-1")
    val b = w.keyed(q("Who coauthored with Ada?", "ASYNC"), "k-async-1")
    assertEquals(a.status, 202, a.body)
    assertEquals(b.status, 202, b.body)
    assertEquals(body(b)("jobId"), body(a)("jobId"))
    assertEquals(header(b, "Location"), header(a, "Location"))
    assertEquals(w.messages.size, 1, w.messages.toString)
    assertEquals(w.engine.calls.get, 0, "async never runs the workflow in the request thread")
  }

  test(
    "replay: a key whose first run failed is in progress, then taken over once the window passes"
  ) {
    val w = new QueryHarness.World
    w.engine.failWith = Some(WorkflowError.Internal("model unavailable"))
    val first = w.keyed(q("How many coauthors does Ada have?"), "k-takeover-1")
    assertEquals(first.status, 500, first.body)
    w.engine.failWith = None
    val busy = w.keyed(q("How many coauthors does Ada have?"), "k-takeover-1")
    assertEquals(busy.status, 409, busy.body)
    assertEquals(errorCode(busy), "IDEMPOTENCY_IN_PROGRESS")
    assertEquals(header(busy, "Retry-After"), Some("1"))
    assertEquals(w.engine.calls.get, 1)
    w.clock.advance(w.service.inProgressWindowMs + 1L)
    val retried = w.keyed(q("How many coauthors does Ada have?"), "k-takeover-1")
    assertEquals(retried.status, 200, retried.body)
    assertEquals(w.engine.calls.get, 2)
    val queries = {
      import scala.jdk.CollectionConverters.*; w.engine.questions.asScala.toVector.map(_._1)
    }
    assertEquals(queries.distinct.size, 1, s"the takeover reuses the record's query ID: $queries")
    val replay = w.keyed(q("How many coauthors does Ada have?"), "k-takeover-1")
    assertEquals(header(replay, "Idempotent-Replayed"), Some("true"))
    assertEquals(w.engine.calls.get, 2)
  }

  test("replay: malformed Idempotency-Keys are refused before any work and never echoed") {
    val w = new QueryHarness.World
    val keys = Vector("", "has space", "k" * 129, "tab\tkey", "café")
    keys.foreach { k =>
      val r = w.keyed(q("How many coauthors does Ada have?"), k)
      assertEquals(r.status, 400, s"'$k' -> ${r.body}")
      if (k.length > 3) assert(!r.body.contains(k), r.body)
    }
    assertEquals(w.engine.calls.get, 0)
    assertEquals(w.dynamo.itemCount(scholarchain.storage.dynamodb.LogicalTable.Idempotency), 0)
  }

  test("replay: the idempotency record stores only the key hash, never the key") {
    val w = new QueryHarness.World
    val key = "k-secret-idempotency-0001"
    w.keyed(q("How many coauthors does Ada have?"), key)
    val items = w.dynamo.items(scholarchain.storage.dynamodb.LogicalTable.Idempotency)
    assertEquals(items.size, 1)
    assert(!items.head.toString.contains(key), items.head.toString)
  }

  test(
    "replayed message: a job message delivered again after its delete was lost runs the workflow once"
  ) {
    val w = new QueryHarness.World
    val canary = "WORKER-LOG-REDACT-ME"
    val sub = w.post(q(s"Who coauthored with Ada? $canary", "ASYNC"))
    assertEquals(sub.status, 202, sub.body)
    val jobId = body(sub)("jobId").str
    val log = new ServiceHarness.CapturingLog
    val worker = new scholarchain.services.worker.QueryWorker(
      w.queue,
      w.ledger,
      w.engine,
      scholarchain.services.worker.WorkerSettings(5000L, 1000L, 2, 2, 0, 3, 2000L),
      w.clock,
      log
    )
    w.mq.injectLostDeletes(1)
    val first = worker.pollOnce().fold(e => fail(e.toString), identity)
    assertEquals(
      first.collect { case o: scholarchain.services.worker.JobOutcome.Succeeded => o.jobId },
      Vector(jobId)
    )
    w.clock.advance(
      361000L
    ) // past the receive visibility timeout (360 s): the lost-delete copy returns
    val second = worker.pollOnce().fold(e => fail(e.toString), identity)
    assertEquals(second.size, 1, "the duplicate was delivered again")
    assert(
      !second.exists(_.isInstanceOf[scholarchain.services.worker.JobOutcome.Succeeded]),
      second.toString
    )
    assertEquals(w.engine.calls.get, 1, "the workflow ran exactly once for the job")
    val st = w.jobs.call("GET", s"/v1/jobs/$jobId", key = Some(ServiceHarness.QueryKey))
    assertEquals(body(st)("state").str, "SUCCEEDED")
    val leaks = log.all.filter(_.contains(canary))
    assertEquals(leaks, Vector.empty, "the worker log never holds the question text")
  }

  // ---------------------------------------------------------------------------------------------
  // Logging redaction
  // ---------------------------------------------------------------------------------------------

  test(
    "logging redaction: access logs hold no credential, idempotency key, query value, body or exception text"
  ) {
    val w = new QueryHarness.World
    val idem = "idem-REDACT-ME-0001"
    val question = "How many coauthors does Ada have? BODY-REDACT-ME"
    w.keyed(q(question), idem)
    w.post("not json BODY2-REDACT-ME")
    w.post(q("x"), key = Some(ServiceHarness.UnknownKey))
    w.engine.throwWith = Some(new RuntimeException("EXCEPTION-REDACT-ME secret=hunter2"))
    w.post(q("boom"))
    val api = graphApi
    api.get(s"$nodeA/neighbors?window=QUERY-REDACT-ME")
    val lines = w.api.log.all ++ api.svc.log.all
    assert(lines.size >= 5, lines.toString)
    val secrets = Vector(
      ServiceHarness.QueryKey,
      ServiceHarness.GraphKey,
      ServiceHarness.UnknownKey,
      idem,
      "BODY-REDACT-ME",
      "BODY2-REDACT-ME",
      "EXCEPTION-REDACT-ME",
      "hunter2",
      "QUERY-REDACT-ME",
      "Bearer"
    )
    val leaks = for { l <- lines; s <- secrets if l.contains(s) } yield s"$s in $l"
    assertEquals(leaks, Vector.empty, leaks.mkString("\n"))
    // Every line is one JSON object (no line can be split or forged).
    lines.foreach(l => assert(scala.util.Try(ujson.read(l).obj).isSuccess, l))
  }

  test("logging redaction: API-key document errors never echo a digest, principal or key value") {
    val secretDigest = "f" * 63 + "Z"
    val docs = Vector(
      s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"demo","sha256":"$secretDigest","scopes":["query:write"]}]}""",
      s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"BAD PRINCIPAL $secretDigest","sha256":"${"a" *
          64}","scopes":["query:write"]}]}""",
      s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"demo","sha256":"${"a" *
          64}","scopes":["root:$secretDigest"]}]}""",
      s"""{"schemaVersion":"api-keys-v1","keys":[ $secretDigest""",
      s"""{"schemaVersion":"$secretDigest","keys":[]}"""
    )
    docs.foreach { d =>
      val r = scholarchain.services.auth.ApiKeyDocument.parse(d)
      assert(r.isLeft, d)
      assert(!r.left.exists(_.contains(secretDigest)), s"error echoes the document: $r")
    }
  }

  test("logging redaction: a forged X-Request-Id cannot inject log lines or fields") {
    val api = graphApi
    val forged = "abc\n{\"event\":\"request\",\"principal\":\"admin\"}"
    val r = api.get(nodeA, headers = Map("x-request-id" -> forged))
    assertEquals(r.status, 200)
    val rid = header(r, "X-Request-Id").get
    assert(rid.startsWith("req-"), s"forged request ID was accepted: $rid")
    api.svc.log.all.foreach { l =>
      assert(!l.contains("admin"), l)
      assert(!l.contains("\n"), l)
    }
  }

  test("logging redaction: the access log names the principal ID, never the key, on success") {
    val api = graphApi
    api.get(nodeA)
    val line = ujson.read(api.svc.log.all.last)
    assertEquals(line("principal").str, "graph-reader")
    assertEquals(line("route").str, "/v1/graph/nodes/{nodeId}")
    assert(!api.svc.log.all.last.contains(GraphWorld.rid("A")), "path values are not logged")
  }
}
