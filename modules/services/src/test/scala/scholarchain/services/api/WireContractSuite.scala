package scholarchain.services.api

import java.nio.charset.StandardCharsets

import scholarchain.rag.workflow.WorkflowError
import scholarchain.services.ServiceFixtures.*
import scholarchain.services.app.{EvidenceService, EvidenceSettings, ExplainService}
import scholarchain.services.ops.Metrics
import scholarchain.services.runtime.ApiBackend
import scholarchain.storage.StorageFixtures

/**
 * Frozen REST contract examples (`src/test/resources/scholarchain/services/wire/`): every example
 * object encodes to its fixture byte for byte, every fixture decodes and re-encodes to itself, and
 * the bytes the routes produce for the same inputs equal the fixture.
 */
class WireContractSuite extends munit.FunSuite {

  private def fixture(name: String): String = {
    val in = getClass.getResourceAsStream(s"/scholarchain/services/wire/$name")
    assert(in != null, s"missing fixture $name")
    try new String(in.readAllBytes(), StandardCharsets.UTF_8).trim
    finally in.close()
  }

  private def compact(text: String): String = ujson.write(ujson.read(text))

  WireExamples.all.foreach { ex =>
    test(s"${ex.file}: the example encodes to the frozen fixture") {
      assertEquals(WireExamples.render(ex), fixture(ex.file))
    }
    test(s"${ex.file}: the fixture decodes and re-encodes to itself") {
      val decoded = upickle.default.read(fixture(ex.file))(ex.rw)
      assertEquals(decoded, ex.value)
      assertEquals(upickle.default.write(decoded, indent = 2)(ex.rw), fixture(ex.file))
    }
  }

  private def fixedQuery(): QueryWorld = new QueryWorld(
    settings = scholarchain.services.app.QuerySettings(500, 5000L, 100L, 30000L, 1000L, 86400L),
    queryIds = Some(() => QueryId)
  )

  test("POST /v1/query produces the frozen query response for the fixture query") {
    val w = fixedQuery()
    val req = fixture(WireExamples.queryRequest.file)
    val r = w.post(req)
    assertEquals(r.status, 200, r.body)
    assertEquals(r.body, compact(fixture(WireExamples.queryResponse.file)))
  }

  test("an unsupported constraint produces the frozen error response") {
    val w = fixedQuery()
    val r = w.post(
      s"""{"question":"$Question","constraints":{"window":{"startYear":2015,"endYear":2026}}}""",
      Map(
        "x-request-id" -> WireExamples.RequestId,
        "x-amzn-trace-id" -> s"Root=${WireExamples.TraceId}"
      )
    )
    assertEquals(r.status, 422)
    assertEquals(r.body, compact(fixture(WireExamples.unsupportedConstraint.file)))
  }

  test("the asynchronous path produces the frozen job reference, status, and result responses") {
    val w = new AsyncWorld
    val posted = w.query.post(fixture(WireExamples.queryRequestAsync.file))
    assertEquals(posted.status, 202, posted.body)
    assertEquals(posted.body, compact(fixture(WireExamples.jobReference.file)))
    val pending = w.result(WireExamples.JobId)
    assertEquals(pending.status, 202)
    assertEquals(pending.body, compact(fixture(WireExamples.jobResultPending.file)))
    w.clock.advance(1500L)
    w.poll()
    assertEquals(
      w.status(WireExamples.JobId).body,
      compact(fixture(WireExamples.jobStatus.file))
    )
    assertEquals(w.result(WireExamples.JobId).body, compact(fixture(WireExamples.jobResult.file)))
  }

  test("a failed job produces the frozen failed status response") {
    val w = new AsyncWorld
    w.query.post(fixture(WireExamples.queryRequestAsync.file))
    w.engine.failWith = Some(WorkflowError.InvalidRequest("refused"))
    w.clock.advance(1500L)
    w.poll()
    assertEquals(
      w.status(WireExamples.JobId).body,
      compact(fixture(WireExamples.jobStatusFailed.file))
    )
  }

  test("GET /v1/evidence and GET /v1/explain produce the frozen responses") {
    val stores = new Stores
    stores.persist(QueryId, Question)
    val em = new Metrics("evidence-api")
    val ev = service(
      ApiBackend.Evidence(new EvidenceService(
        stores.bundles,
        stores.audits,
        downstream("e", em),
        EvidenceSettings(1000L, WireExamples.MaxContent)
      )),
      em
    )
    val r = ev.call("GET", s"/v1/evidence/${ProfileItem.evidenceId}?queryId=$QueryId")
    assertEquals(r.body, compact(fixture(WireExamples.evidence.file)))
    val xm = new Metrics("explain-api")
    val ex = service(
      ApiBackend.Explain(new ExplainService(
        stores.audits,
        stores.sessions,
        stores.bundles,
        downstream("x", xm),
        1000L
      )),
      xm
    )
    assertEquals(
      ex.call("GET", s"/v1/explain/$QueryId").body,
      compact(fixture(WireExamples.explain.file))
    )
  }

  test("GET /v1/graph routes produce the frozen node and neighbor responses") {
    val m = new Metrics("graph-api")
    val svc = service(ApiBackend.Graph(WireExamples.graphService()), m)
    val enc = (s: String) => java.net.URLEncoder.encode(s, StandardCharsets.UTF_8)
    assertEquals(
      svc.call("GET", s"/v1/graph/nodes/${enc(StorageFixtures.r(1))}").body,
      compact(fixture(WireExamples.node.file))
    )
    assertEquals(
      svc.call(
        "GET",
        s"/v1/graph/nodes/${enc(StorageFixtures.r(0))}/neighbors?edgeType=COAUTHORED_WITH&edgeType=RESOLVES_TO&pageSize=1"
      ).body,
      compact(fixture(WireExamples.neighbors.file))
    )
  }

  test("health and readiness produce the frozen responses") {
    val svc = service(
      jobsBackend(),
      new Metrics("jobs-api"),
      checks = Vector(
        scholarchain.services.ops.ReadinessCheck("query-audit-store", () => true),
        scholarchain.services.ops.ReadinessCheck("graph-store", () => false)
      )
    )
    val h = svc.call("GET", "/healthz", key = None)
    assertEquals(h.status, 200)
    assertEquals(
      h.body,
      compact(fixture(WireExamples.health.file)).replace("\"query-api\"", "\"jobs-api\"")
    )
    val r = svc.call("GET", "/readyz", key = None)
    assertEquals(
      r.body,
      compact(fixture(WireExamples.readiness.file)).replace("\"query-api\"", "\"jobs-api\"")
    )
  }
}
