package scholarchain.services.routes

import scholarchain.services.ServiceFixtures.*
import scholarchain.services.app.{EvidenceService, EvidenceSettings, ExplainService}
import scholarchain.services.ops.Metrics
import scholarchain.services.runtime.ApiBackend
import scholarchain.storage.common.StorageError

class ReadRoutesSuite extends munit.FunSuite {

  private final class World(maxContent: Int = 200) {
    val stores = new Stores
    val answer = stores.persist(QueryId, Question)
    val bundle = bundleFor(QueryId)
    val evidenceMetrics = new Metrics("evidence-api")
    val evidenceStore = downstream("evidence-store", evidenceMetrics)
    val evidence = service(
      ApiBackend.Evidence(new EvidenceService(
        stores.bundles,
        stores.audits,
        evidenceStore,
        EvidenceSettings(1000L, maxContent)
      )),
      evidenceMetrics,
      Vector(evidenceStore.breaker)
    )
    val explainMetrics = new Metrics("explain-api")
    val explain = service(
      ApiBackend.Explain(new ExplainService(
        stores.audits,
        stores.sessions,
        stores.bundles,
        downstream("audit-store", explainMetrics),
        1000L
      )),
      explainMetrics
    )
  }

  private def code(r: scholarchain.services.http.ApiResponse): String = json(r)("error")("code").str

  test(
    "evidence by bundle returns provenance, source record, source URI, graph path, and content"
  ) {
    val w = new World
    val r =
      w.evidence.call("GET", s"/v1/evidence/${EdgeItem.evidenceId}?bundleId=${w.bundle.bundleId}")
    assertEquals(r.status, 200, r.body)
    val b = json(r)
    assertEquals(b("schemaVersion").str, "evidence-response-v1")
    assertEquals(b("evidenceType").str, "COAUTHOR_EDGE")
    assertEquals(b("deterministic").bool, true)
    assertEquals(b("sourceUri").str, EdgeItem.sourceUri)
    assertEquals(b("sourceRecordIds").arr.map(_.str).toVector, EdgeItem.provenance.sourceRecordIds)
    assertEquals(b("provenance")("runId").str, RunId)
    assertEquals(b("provenance")("producerVersion").str, "canonical-graph-v1")
    assertEquals(b("graphPath").arr.map(_.str).toVector, Vector(Ada, Bo))
    assert(b("textPointer").isNull)
  }

  test("semantic evidence by query ID returns its text pointer and compact, bounded content") {
    val w = new World(maxContent = 100)
    val r = w.evidence.call("GET", s"/v1/evidence/${ProfileItem.evidenceId}?queryId=$QueryId")
    assertEquals(r.status, 200, r.body)
    val b = json(r)
    assertEquals(b("bundleId").str, w.bundle.bundleId)
    assertEquals(b("deterministic").bool, false)
    assertEquals(b("textPointer")("chunkId").str, ChunkRef)
    assertEquals(b("content").str, ProfileText.take(100))
    assertEquals(b("contentTruncated").bool, true)
    assert(b("graphPath").isNull)
  }

  test("missing evidence is 404 NOT_FOUND with the trace ID") {
    val w = new World
    val absent = "ev-" + "0" * 64
    val inBundle = w.evidence.call("GET", s"/v1/evidence/$absent?bundleId=${w.bundle.bundleId}")
    assertEquals(inBundle.status, 404)
    assertEquals(code(inBundle), "NOT_FOUND")
    assert(json(inBundle)("error")("traceId").str.nonEmpty)
    assertEquals(w.evidence.call("GET", s"/v1/evidence/$absent?queryId=$QueryId").status, 404)
    assertEquals(
      w.evidence.call("GET", s"/v1/evidence/${EdgeItem.evidenceId}?queryId=qry-unknown").status,
      404
    )
    val otherBundle = "bundle-" + "f" * 64
    assertEquals(
      w.evidence.call("GET", s"/v1/evidence/${EdgeItem.evidenceId}?bundleId=$otherBundle").status,
      404
    )
  }

  test("evidence by ID alone (no query parameter) is served from its committed bundle") {
    val w = new World
    val r = w.evidence.call("GET", s"/v1/evidence/${EdgeItem.evidenceId}")
    assertEquals(r.status, 200, r.body)
    val b = json(r)
    assertEquals(b("evidenceId").str, EdgeItem.evidenceId)
    assertEquals(b("bundleId").str, w.bundle.bundleId)
    assertEquals(b("provenance")("runId").str, RunId)
    assertEquals(b("sourceRecordIds").arr.map(_.str).toVector, EdgeItem.provenance.sourceRecordIds)
    assertEquals(
      w.evidence.call("GET", s"/v1/evidence/${"ev-" + "0" * 64}").status,
      404,
      "an evidence ID no committed bundle cites"
    )
  }

  test("evidence requests are validated: identifiers, at most one scope, no repeated parameters") {
    val w = new World
    val id = EdgeItem.evidenceId
    val bundle = w.bundle.bundleId
    Vector(
      s"/v1/evidence/not-an-id?bundleId=$bundle",
      s"/v1/evidence/not-an-id",
      s"/v1/evidence/$id?bundleId=$bundle&queryId=$QueryId",
      s"/v1/evidence/$id?bundleId=bundle-xyz",
      s"/v1/evidence/$id?queryId=query-1",
      s"/v1/evidence/$id?bundleId=$bundle&bundleId=$bundle"
    ).foreach { t =>
      val r = w.evidence.call("GET", t)
      assertEquals(r.status, 400, t)
      assertEquals(code(r), "INVALID_REQUEST", t)
    }
  }

  test("evidence store failures are typed: transient is 502, a store timeout is 504") {
    val w = new World
    val target = s"/v1/evidence/${EdgeItem.evidenceId}?bundleId=${w.bundle.bundleId}"
    w.stores.dynamo.injectFailures(StorageError.Transient("connection reset by dynamodb.us-east-1"))
    val t = w.evidence.call("GET", target)
    assertEquals(t.status, 502)
    assertEquals(code(t), "DEPENDENCY_FAILED")
    assert(!t.body.contains("dynamodb.us-east-1"))
    w.stores.dynamo.injectFailures(StorageError.Timeout("read budget"))
    assertEquals(w.evidence.call("GET", target).status, 504)
    assertEquals(w.evidence.call("GET", target).status, 200, "a recovered store serves again")
  }

  test(
    "explain returns the recorded plan, stages, versions, evidence, scores, counters, verification"
  ) {
    val w = new World
    val r = w.explain.call("GET", s"/v1/explain/$QueryId")
    assertEquals(r.status, 200, r.body)
    val b = json(r)
    val audit = auditFor(QueryId, Question)
    assertEquals(b("schemaVersion").str, "explain-response-v1")
    assertEquals(
      upickle.default.read[scholarchain.core.model.QueryPlan](b("plan")),
      planFor(QueryId, Question)
    )
    assertEquals(
      b("stagesExecuted").arr.map(_("stage").str).toVector,
      audit.stageTimings.map(_.stage)
    )
    assertEquals(b("promptVersions").arr.map(_.str).toVector, PromptVersions)
    assertEquals(b("modelIds").arr.map(_.str).toVector, Vector(ModelId))
    assertEquals(b("evidence")("bundleId").str, w.bundle.bundleId)
    assertEquals(
      b("scoreComponents").arr.map(s => s("evidenceId").str -> s("score").num).toVector,
      Vector(
        MetricItem.evidenceId -> 1.0,
        EdgeItem.evidenceId -> 0.75,
        ProfileItem.evidenceId -> 0.42
      )
    )
    assertEquals(b("counters")("inputTokens").num, 900.0)
    assertEquals(b("counters")("claims").num, 2.0)
    assertEquals(b("verification")("abstained").bool, false)
    assertEquals(
      b("verification")("claims").arr.map(_("status").str).toVector,
      Vector("VERIFIED", "VERIFIED")
    )
  }

  test(
    "explain exposes only recorded audit fields: no prompts, reasoning, transcripts, or question"
  ) {
    val w = new World
    val r = w.explain.call("GET", s"/v1/explain/$QueryId")
    val b = json(r).obj
    assertEquals(
      b.keySet.toSet,
      Set(
        "schemaVersion",
        "queryId",
        "recordedAt",
        "questionHash",
        "plannerVersion",
        "plan",
        "operations",
        "identityOutcomes",
        "stagesExecuted",
        "stageVersions",
        "promptVersions",
        "schemaVersions",
        "modelIds",
        "modelAttempts",
        "graphRunId",
        "graphPolicyVersion",
        "metricVersions",
        "evidence",
        "scoreComponents",
        "counters",
        "verification",
        "issues"
      )
    )
    assertEquals(
      b("modelAttempts")(0).obj.keySet.toSet,
      Set("modelId", "attempt", "outcome", "inputTokens", "outputTokens", "latencyMs")
    )
    val lower = r.body.toLowerCase
    Vector(
      "reasoning",
      "chain",
      "thought",
      "transcript",
      "\"prompt\"",
      "system",
      "completion"
    ).foreach { w =>
      assert(!lower.contains(w), w)
    }
    assert(!r.body.contains(Question), "the question itself is never returned, only its hash")
  }

  test("explain: unknown queries are 404, malformed IDs are 400, an expired plan is null") {
    val w = new World
    assertEquals(w.explain.call("GET", "/v1/explain/qry-unknown").status, 404)
    assertEquals(w.explain.call("GET", "/v1/explain/not-a-query").status, 400)
    val stores = new Stores
    stores.bundles.put(bundleFor("qry-noplan")).toOption.get
    stores.audits.put(auditFor("qry-noplan", Question)).toOption.get
    val svc = service(
      ApiBackend.Explain(new ExplainService(
        stores.audits,
        stores.sessions,
        stores.bundles,
        downstream("audit-store", new Metrics("explain-api")),
        1000L
      )),
      new Metrics("explain-api")
    )
    val r = svc.call("GET", "/v1/explain/qry-noplan")
    assertEquals(r.status, 200)
    assert(json(r)("plan").isNull)
  }

  /** A stored legacy `query-audit-v1` record (no principal), written as storage once wrote it. */
  private def storeLegacyAudit(stores: Stores, queryId: String): Unit = {
    import scholarchain.storage.dynamodb.{AttrValue, LogicalTable, WriteCondition}
    val v2 = auditFor(queryId, Question)
    val legacy = v2.copy(
      schemaVersion = scholarchain.core.model.QueryAuditRecord.LegacySchemaVersionV1,
      principalId = None,
      schemaVersions = v2.schemaVersions.map(v =>
        if (v == scholarchain.core.model.QueryAuditRecord.SchemaVersion)
          scholarchain.core.model.QueryAuditRecord.LegacySchemaVersionV1
        else v
      )
    )
    val json = scholarchain.core.json.CoreJson.encode(legacy).toOption.get
    assert(!json.contains("principalId"), json)
    assert(stores.dynamo.putItem(
      LogicalTable.EvidenceBundle,
      Map(
        "bundleId" -> AttrValue.S("QA#" + queryId),
        "recordKey" -> AttrValue.S("QUERY_AUDIT"),
        "auditQueryId" -> AttrValue.S(queryId),
        "auditBundleId" -> AttrValue.S(legacy.evidenceBundleId),
        "auditSchemaVersion" ->
          AttrValue.S(scholarchain.core.model.QueryAuditRecord.LegacySchemaVersionV1),
        "auditJson" -> AttrValue.S(json),
        "contentHash" -> AttrValue.S(scholarchain.core.ids.ContentHash.ofText(json))
      ),
      WriteCondition.NotExists("bundleId")
    ).isRight)
    assertEquals(stores.audits.get(queryId).map(_.map(_.principalId)), Right(Some(None)))
  }

  /** The error body with its per-request identifiers removed. */
  private def shape(r: scholarchain.services.http.ApiResponse): ujson.Value = {
    val b = json(r)
    b("error").obj.remove("requestId")
    b("error").obj.remove("traceId")
    b
  }

  test(
    "explain is principal-scoped: the recording principal gets 200, any other principal the 404 of a missing audit"
  ) {
    val w = new World
    val owner = w.explain.call("GET", s"/v1/explain/$QueryId")
    assertEquals(owner.status, 200, owner.body)
    assert(!owner.body.contains(Operator), "the recorded principal is never returned")
    assert(!owner.body.contains("principalId"))

    val other = w.explain.call("GET", s"/v1/explain/$QueryId", key = Some(AuditorKey))
    val missing = w.explain.call("GET", "/v1/explain/qry-never-audited", key = Some(AuditorKey))
    assertEquals(other.status, 404, other.body)
    assertEquals(missing.status, 404)
    assertEquals(shape(other), shape(missing), "identical apart from the request identifiers")
    assert(json(other)("error")("requestId").str.nonEmpty)
    assert(json(other)("error")("traceId").str.nonEmpty)
    assert(!other.body.contains(QueryId) && !other.body.contains(Operator))
    // Evidence stays shared (content-derived facts): the other principal may read it.
    val ev = w.evidence.call(
      "GET",
      s"/v1/evidence/${EdgeItem.evidenceId}?bundleId=${w.bundle.bundleId}",
      key = Some(AuditorKey)
    )
    assertEquals(ev.status, 200)
  }

  test("explain checks the principal before reading the plan or the bundle") {
    val stores = new Stores
    stores.persist(QueryId, Question)
    val reads = new java.util.concurrent.atomic.AtomicInteger(0)
    val counting = new scholarchain.storage.dynamodb.DynamoStore {
      import scholarchain.storage.dynamodb.*
      def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) =
        stores.dynamo.putItem(t, item, c)
      def getItem(t: LogicalTable, key: Item.Item) = {
        reads.incrementAndGet()
        stores.dynamo.getItem(t, key)
      }
      def query(
          t: LogicalTable,
          index: Option[String],
          c: KeyCondition,
          limit: Int,
          start: Option[Item.Item]
      ) = stores.dynamo.query(t, index, c, limit, start)
    }
    val retrier = new scholarchain.storage.common.Retrier(
      scholarchain.storage.common.RetryPolicy.noRetry,
      scholarchain.storage.common.Clock.system,
      scholarchain.storage.common.Sleeper.blocking,
      () => 0.0
    )
    val m = new Metrics("explain-api")
    val svc = service(
      ApiBackend.Explain(new ExplainService(
        new scholarchain.storage.dynamodb.QueryAuditRepository(counting, retrier),
        new scholarchain.storage.dynamodb.QuerySessionRepository(
          counting,
          retrier,
          scholarchain.storage.common.Clock.system,
          86400L
        ),
        new scholarchain.storage.dynamodb.EvidenceBundleRepository(counting, retrier),
        downstream("audit-store", m),
        1000L
      )),
      m
    )
    assertEquals(svc.call("GET", s"/v1/explain/$QueryId", key = Some(AuditorKey)).status, 404)
    val forOther = reads.get()
    reads.set(0)
    assertEquals(svc.call("GET", s"/v1/explain/$QueryId").status, 200)
    assert(forOther < reads.get(), s"other principal: $forOther reads; owner: ${reads.get()}")
  }

  test("a legacy query-audit-v1 audit names no principal, so explain shows it to nobody (404)") {
    val stores = new Stores
    storeLegacyAudit(stores, "qry-legacy-1")
    val m = new Metrics("explain-api")
    val svc = service(
      ApiBackend.Explain(new ExplainService(
        stores.audits,
        stores.sessions,
        stores.bundles,
        downstream("audit-store", m),
        1000L
      )),
      m
    )
    Vector(Some(AllKey), Some(AuditorKey)).foreach { k =>
      val r = svc.call("GET", "/v1/explain/qry-legacy-1", key = k)
      assertEquals(r.status, 404, r.body)
      assertEquals(json(r)("error")("message").str, "no audited query has this query ID")
    }
  }

  // ---- N1: the evidence API's queryId scope is principal-scoped -------------------------------

  test(
    "evidence by queryId is principal-scoped: the recording principal gets 200, another principal the 404 of a missing query"
  ) {
    val w = new World
    val cited = ProfileItem.evidenceId
    val owner = w.evidence.call("GET", s"/v1/evidence/$cited?queryId=$QueryId")
    assertEquals(owner.status, 200, owner.body)
    assertEquals(json(owner)("bundleId").str, w.bundle.bundleId)

    val other =
      w.evidence.call("GET", s"/v1/evidence/$cited?queryId=$QueryId", key = Some(AuditorKey))
    val missing = w.evidence.call(
      "GET",
      s"/v1/evidence/$cited?queryId=qry-never-audited",
      key = Some(AuditorKey)
    )
    assertEquals(other.status, 404, other.body)
    assertEquals(missing.status, 404, missing.body)
    assertEquals(shape(other), shape(missing), "identical apart from the request identifiers")
    assertEquals(json(other)("error")("message").str, "no audited query has this query ID")
    assert(json(other)("error")("requestId").str.nonEmpty)
    assert(json(other)("error")("traceId").str.nonEmpty)
    assertNotEquals(
      json(other)("error")("requestId").str,
      json(missing)("error")("requestId").str
    )
    // Before: B got 200 with A's bundle ID.
    assert(!other.body.contains(w.bundle.bundleId) && !other.body.contains(QueryId), other.body)
    // The same 404 explain gives for a query the caller cannot see.
    val explainMissing =
      w.explain.call("GET", "/v1/explain/qry-never-audited", key = Some(AuditorKey))
    assertEquals(shape(other), shape(explainMissing))
  }

  test(
    "another principal cannot tell a query that exists but does not cite the evidence from no such query"
  ) {
    val w = new World
    val cited = EdgeItem.evidenceId
    val uncited = "ev-" + "0" * 64
    // The recording principal is told why (its own query exists).
    val ownUncited = w.evidence.call("GET", s"/v1/evidence/$uncited?queryId=$QueryId")
    assertEquals(ownUncited.status, 404)
    assertEquals(
      json(ownUncited)("error")("message").str,
      "the query's evidence bundle has no evidence item with this ID"
    )
    // Any other principal gets one answer for all four cases. Before: "exists, not cited" had its
    // own message, "exists, cited" was 200.
    val probes = for {
      q <- Vector(QueryId, "qry-never-audited")
      ev <- Vector(cited, uncited)
      key <- Vector(AuditorKey, ReaderKey)
    } yield (q, ev, key) -> w.evidence.call("GET", s"/v1/evidence/$ev?queryId=$q", key = Some(key))
    probes.foreach { case (probe, r) => assertEquals(r.status, 404, s"$probe ${r.body}") }
    assertEquals(
      probes.map(p => shape(p._2)).distinct.size,
      1,
      probes.map(_._2.body).mkString("\n")
    )
  }

  test("a legacy query-audit-v1 audit names no principal: its queryId scope is 404 for everybody") {
    val stores = new Stores
    stores.bundles.put(bundleFor("qry-legacy-1")).toOption.get
    storeLegacyAudit(stores, "qry-legacy-1")
    val m = new Metrics("evidence-api")
    val svc = service(
      ApiBackend.Evidence(new EvidenceService(
        stores.bundles,
        stores.audits,
        downstream("evidence-store", m),
        EvidenceSettings(1000L, 200)
      )),
      m
    )
    val missing = svc.call("GET", s"/v1/evidence/${EdgeItem.evidenceId}?queryId=qry-never-audited")
    Vector(AllKey, AuditorKey).foreach { k =>
      val r =
        svc.call("GET", s"/v1/evidence/${EdgeItem.evidenceId}?queryId=qry-legacy-1", key = Some(k))
      assertEquals(r.status, 404, r.body)
      assertEquals(shape(r), shape(missing))
    }
    val bundle = bundleFor("qry-legacy-1").bundleId
    assertEquals(
      svc.call(
        "GET",
        s"/v1/evidence/${EdgeItem.evidenceId}?bundleId=$bundle",
        key = Some(AuditorKey)
      )
        .status,
      200,
      "its bundle stays readable by bundleId"
    )
  }

  test("evidence by ID alone and by bundleId stays shared: other principals get the owner's item") {
    val w = new World
    Vector(
      s"/v1/evidence/${EdgeItem.evidenceId}",
      s"/v1/evidence/${EdgeItem.evidenceId}?bundleId=${w.bundle.bundleId}",
      s"/v1/evidence/${ProfileItem.evidenceId}?bundleId=${w.bundle.bundleId}"
    ).foreach { target =>
      val owner = w.evidence.call("GET", target)
      assertEquals(owner.status, 200, s"$target ${owner.body}")
      Vector(AuditorKey, ReaderKey).foreach { k =>
        val r = w.evidence.call("GET", target, key = Some(k))
        assertEquals(r.status, 200, s"$target ${r.body}")
        assertEquals(json(r), json(owner), target)
      }
    }
  }

  test(
    "the queryId scope checks the principal before comparing citations or reading the bundle"
  ) {
    val stores = new Stores
    stores.persist(QueryId, Question)
    val bundleId = bundleFor(QueryId).bundleId
    val reads = new java.util.concurrent.ConcurrentLinkedQueue[String]()
    val counting = new scholarchain.storage.dynamodb.DynamoStore {
      import scholarchain.storage.dynamodb.*
      def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) =
        stores.dynamo.putItem(t, item, c)
      def getItem(t: LogicalTable, key: Item.Item) = {
        reads.add(Item.str(key, "bundleId").getOrElse(key.toString))
        stores.dynamo.getItem(t, key)
      }
      def query(
          t: LogicalTable,
          index: Option[String],
          c: KeyCondition,
          limit: Int,
          start: Option[Item.Item]
      ) = {
        reads.add(s"query:$c")
        stores.dynamo.query(t, index, c, limit, start)
      }
    }
    val retrier = new scholarchain.storage.common.Retrier(
      scholarchain.storage.common.RetryPolicy.noRetry,
      scholarchain.storage.common.Clock.system,
      scholarchain.storage.common.Sleeper.blocking,
      () => 0.0
    )
    val m = new Metrics("evidence-api")
    val svc = service(
      ApiBackend.Evidence(new EvidenceService(
        new scholarchain.storage.dynamodb.EvidenceBundleRepository(counting, retrier),
        new scholarchain.storage.dynamodb.QueryAuditRepository(counting, retrier),
        downstream("evidence-store", m),
        EvidenceSettings(1000L, 200)
      )),
      m
    )
    def readsOf(target: String, key: String): (Int, Vector[String]) = {
      reads.clear()
      val status = svc.call("GET", target, key = Some(key)).status
      import scala.jdk.CollectionConverters.*
      status -> reads.asScala.toVector
    }
    val target = s"/v1/evidence/${EdgeItem.evidenceId}?queryId=$QueryId"
    val audit = "QA#" + QueryId
    val (foreignStatus, foreign) = readsOf(target, AuditorKey)
    assertEquals(foreignStatus, 404)
    assertEquals(foreign, Vector(audit), "only the audit is read for another principal's query")
    val (ownerStatus, owner) = readsOf(target, AllKey)
    assertEquals(ownerStatus, 200)
    assertEquals(owner.head, audit)
    assert(owner.contains(bundleId), s"the owner's lookup reads the bundle: $owner")
    val (missingStatus, missing) =
      readsOf(s"/v1/evidence/${EdgeItem.evidenceId}?queryId=qry-never-audited", AuditorKey)
    assertEquals(missingStatus, 404)
    assertEquals(missing.size, foreign.size, "the same reads as a query that does not exist")
  }

  test("read routes require their own scopes") {
    val w = new World
    assertEquals(w.explain.call("GET", s"/v1/explain/$QueryId", key = Some(ReaderKey)).status, 403)
    assertEquals(w.explain.call("GET", s"/v1/explain/$QueryId", key = None).status, 401)
    val ev = w.evidence.call(
      "GET",
      s"/v1/evidence/${EdgeItem.evidenceId}?bundleId=${w.bundle.bundleId}",
      key = Some(ReaderKey)
    )
    assertEquals(ev.status, 200)
  }
}
