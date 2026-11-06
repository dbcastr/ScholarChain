package scholarchain.services.http

import scholarchain.services.ServiceFixtures.*
import scholarchain.services.auth.Scope
import scholarchain.services.ops.Metrics

class PipelineSuite extends munit.FunSuite {

  private def pipelineWith(routes: Vector[Route], log: CapturingLog = new CapturingLog) =
    new HttpPipeline(
      "test-api",
      new Router(routes),
      authenticator,
      new Metrics("test-api"),
      ids,
      log
    )

  private val echo = Route(Method.Get, "/v1/echo/{id}", Some(Scope.EvidenceRead)) { (_, ctx) =>
    Right(ApiResponse.json(200, ujson.write(ujson.Obj("id" -> ctx.pathParams("id")))))
  }

  private def get(p: HttpPipeline, target: String, headers: Map[String, String] = Map.empty) =
    p.handle(ApiRequest("GET", target, Map("authorization" -> s"Bearer $AllKey") ++ headers, ""))

  test("every error code renders error-v1 with its status, the request ID, and the trace ID") {
    ErrorCode.values.foreach { code =>
      val p = pipelineWith(Vector(Route(Method.Get, "/v1/fail", Some(Scope.EvidenceRead))((_, _) =>
        Left(ApiError(code, "fixed message", Vector(ErrorDetail("f", "i"))))
      )))
      val r = get(
        p,
        "/v1/fail",
        Map(
          "x-request-id" -> "client-req-1",
          "x-amzn-trace-id" -> "Root=1-6727a3c0-0123456789abcdef01234567;Sampled=1"
        )
      )
      assertEquals(r.status, code.status, code.wire)
      val body = upickle.default.read[ErrorResponse](r.body)
      assertEquals(body.schemaVersion, "error-v1")
      assertEquals(body.error.code, code.wire)
      assertEquals(body.error.status, code.status)
      assertEquals(body.error.retryable, code.retryable)
      assertEquals(body.error.requestId, "client-req-1")
      assertEquals(body.error.traceId, "1-6727a3c0-0123456789abcdef01234567")
      assertEquals(header(r, "X-Request-Id"), Some("client-req-1"))
      assertEquals(header(r, "X-Trace-Id"), Some("1-6727a3c0-0123456789abcdef01234567"))
      assertEquals(header(r, "Cache-Control"), Some("no-store"))
    }
  }

  test("the error statuses the gate names are all covered by the closed code set") {
    val statuses = ErrorCode.values.map(_.status).toSet
    Vector(
      400, 401, 403, 404, 409, 422, 503, 504, 500
    ).foreach(s => assert(statuses(s), s"status $s"))
  }

  test("unknown paths are 404 and wrong methods are 405 with Allow") {
    val p = pipelineWith(Vector(echo))
    val nf = get(p, "/v1/nothing")
    assertEquals(nf.status, 404)
    assertEquals(json(nf)("error")("code").str, "NOT_FOUND")
    val wm = p.handle(ApiRequest("DELETE", "/v1/echo/x", Map.empty, ""))
    assertEquals(wm.status, 405)
    assertEquals(header(wm, "Allow"), Some("GET"))
    assert(json(wm)("error")("traceId").str.nonEmpty)
  }

  test("authentication: missing, malformed, and unknown keys are 401; a missing scope is 403") {
    val p = pipelineWith(Vector(echo))
    val missing = p.handle(ApiRequest("GET", "/v1/echo/x", Map.empty, ""))
    assertEquals(missing.status, 401)
    assertEquals(header(missing, "WWW-Authenticate"), Some("Bearer realm=\"scholarchain\""))
    Vector(
      "Basic dXNlcjpwYXNz",
      "Bearer short",
      "Bearer " + ("z" * 40),
      "Token " + AllKey
    ).foreach {
      h =>
        val r = p.handle(ApiRequest("GET", "/v1/echo/x", Map("authorization" -> h), ""))
        assertEquals(r.status, 401, h)
        assertEquals(json(r)("error")("code").str, "UNAUTHENTICATED")
        assert(!r.body.contains(h.drop(7)), "the credential is never echoed")
    }
    val graphRoute = Route(Method.Get, "/v1/g", Some(Scope.GraphRead))((_, _) =>
      Right(ApiResponse.json(200, "{}"))
    )
    val p2 = pipelineWith(Vector(graphRoute))
    val forbidden =
      p2.handle(ApiRequest("GET", "/v1/g", Map("authorization" -> s"Bearer $ReaderKey"), ""))
    assertEquals(forbidden.status, 403)
    assertEquals(json(forbidden)("error")("details")(0)("issue").str, "graph:read")
    val ok = get(p, "/v1/echo/abc")
    assertEquals(ok.status, 200)
    assertEquals(json(ok)("id").str, "abc")
  }

  test(
    "request IDs: a safe client ID is kept; an unsafe one is replaced; trace IDs from traceparent"
  ) {
    val p = pipelineWith(Vector(echo))
    val unsafe = get(p, "/v1/echo/a", Map("x-request-id" -> "bad\"id\n{}"))
    val rid = header(unsafe, "X-Request-Id").get
    assert(rid.matches("req-[0-9a-f]{32}"), rid)
    val tp = get(
      p,
      "/v1/echo/a",
      Map("traceparent" -> "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
    )
    assertEquals(header(tp, "X-Trace-Id"), Some("4bf92f3577b34da6a3ce929d0e0e4736"))
    val generated = get(p, "/v1/echo/a")
    assert(header(generated, "X-Trace-Id").get.matches("1-[0-9a-f]{8}-[0-9a-f]{24}"))
  }

  test("a handler exception is 500 INTERNAL; its message reaches neither the client nor the log") {
    val log = new CapturingLog
    val boom = Route(Method.Get, "/v1/boom", Some(Scope.EvidenceRead)) { (_, _) =>
      throw new IllegalStateException("table scholarchain-prod-audit endpoint secret-value")
    }
    val r = get(pipelineWith(Vector(boom), log), "/v1/boom")
    assertEquals(r.status, 500)
    assertEquals(json(r)("error")("code").str, "INTERNAL")
    assert(!r.body.contains("secret-value"))
    assert(log.all.exists(_.contains("java.lang.IllegalStateException")))
    assert(log.all.forall(l =>
      !l.contains("secret-value") && !l.contains("scholarchain-prod-audit")
    ))
  }

  test(
    "access logs never contain the Authorization header, the Idempotency-Key, query values, or bodies"
  ) {
    val log = new CapturingLog
    val p = pipelineWith(Vector(echo), log)
    val r = p.handle(ApiRequest(
      "GET",
      "/v1/echo/x?token=query-secret-value",
      Map("authorization" -> s"Bearer $AllKey", "idempotency-key" -> "idem-secret-value"),
      "body-secret-value"
    ))
    assertEquals(r.status, 200)
    val lines = log.all
    assertEquals(lines.size, 1)
    val line = ujson.read(lines.head)
    assertEquals(line("route").str, "/v1/echo/{id}")
    assertEquals(line("principal").str, "test-operator")
    Vector(AllKey, "idem-secret-value", "query-secret-value", "body-secret-value").foreach(s =>
      assert(!lines.head.contains(s), s)
    )
  }

  test("malformed request targets are 400 with a fixed message") {
    val p = pipelineWith(Vector(echo))
    val r = get(p, "/v1/echo/%zz")
    assertEquals(r.status, 400)
    assertEquals(json(r)("error")("code").str, "INVALID_REQUEST")
    val ctl = get(p, "/v1/echo/a%0Ab")
    assertEquals(ctl.status, 400)
  }

  test("percent-encoded slashes stay inside one path segment") {
    val p = pipelineWith(Vector(echo))
    val r = get(p, "/v1/echo/doi:10.1145%2F3448016")
    assertEquals(r.status, 200)
    assertEquals(json(r)("id").str, "doi:10.1145/3448016")
  }

  test("metrics count requests by route template and status") {
    val metrics = new Metrics("test-api")
    val p = new HttpPipeline(
      "test-api",
      new Router(Vector(echo)),
      authenticator,
      metrics,
      ids,
      new CapturingLog
    )
    get(p, "/v1/echo/a"); get(p, "/v1/echo/b"); get(p, "/v1/none")
    assertEquals(metrics.requestCount("/v1/echo/{id}", "GET", 200), 2L)
    assertEquals(metrics.requestCount("unmatched", "GET", 404), 1L)
    val text = metrics.render(Vector.empty)
    assert(text.contains(
      """scholarchain_http_requests_total{service="test-api",route="/v1/echo/{id}",method="GET",status="200"} 2"""
    ))
    assert(!text.contains("/v1/echo/a"), "raw paths are never labels")
  }
}
