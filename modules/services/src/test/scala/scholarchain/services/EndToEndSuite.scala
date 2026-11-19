package scholarchain.services

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

import scholarchain.core.config.ServicesConfig
import scholarchain.core.model.{AnswerResponse, VerificationStatus}
import scholarchain.rag.RagFixtures
import scholarchain.rag.workflow.{
  AuditPorts, EchoModel, NotServable, Prompts, StageListener, WorkflowError, WorkflowHarness,
  WorkflowWorld
}
import scholarchain.services.ServiceFixtures.{AllKey, CapturingLog}
import scholarchain.services.app.{AnswerEngine, EngineAnswer}
import scholarchain.services.ops.WarmUpPolicy
import scholarchain.services.runtime.{Assembled, Common, Composition, ServiceRunner}
import scholarchain.services.worker.JobOutcome
import scholarchain.storage.{ServicesStorageFixtures, StoragePorts}
import scholarchain.storage.common.{Clock, CollectingRejectSink}
import scholarchain.storage.queue.{InMemoryMessageQueue, QueryJobQueue, QueryJobQueueBounds}

/**
 * The gate's end-to-end API test: real in-process HTTP servers (the JDK server the images run) for
 * query-api, evidence-api, explain-api, and jobs-api, composed by `Composition` exactly as the main
 * classes compose them, over rag's REAL `CollaborationWorkflow` (planner, resolver, graph and
 * metric agents, semantic context, evidence builder, synthesis with rag's deterministic fake model,
 * claim verification, audit) and storage's in-memory fakes loaded with rag's bounded fixture world
 * (graph, metrics, embedded semantic units, name index). No AWS call is made.
 *
 * It reaches an evidence-backed answer through POST /v1/query, follows every cited evidence ID
 * through GET /v1/evidence/{id} with no query parameter, and checks GET /v1/explain/{queryId}; a
 * repeated request with the same Idempotency-Key replays it without running the workflow again.
 * Then the same through the ASYNC path, with the query worker driven in-process. Finally, over
 * rag's incomplete world (a work above the pair-expansion limit), a lower-bound claim reaches the
 * client as PARTIALLY_SUPPORTED with rag's `uncertainty` label byte for byte, through the query
 * response, its idempotent replay, and the job result; explain carries the same status.
 *
 * Prompt and stage versions are compared with rag's own constants (`Prompts.AnswerSynthesis.id`,
 * the workflow's `stageVersions`), never with literals, so this suite follows rag's versioning.
 */
class EndToEndSuite extends munit.FunSuite {
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(120, "s")

  private val question = "What is the shortest path between Bruno Okafor and Esther Nakamura?"
  private val OtherKey = "sc-e2e-key-other-principal-0123456789ab"

  private final class World(val loaded: WorkflowWorld.Loaded = new WorkflowWorld.Loaded) {
    val model = new EchoModel()
    val built = WorkflowHarness.build(model = model, loaded = loaded)
    val storage = loaded.env.storage
    val runs = new AtomicInteger(0)
    private val real = AnswerEngine.workflow(
      built.workflow,
      AuditPorts(storage.querySessions, storage.evidenceBundles, storage.queryAudits)
    )
    val engine: AnswerEngine = new AnswerEngine {
      def answer(
          q: String,
          text: String,
          principal: String,
          p: StageListener
      ): Either[WorkflowError, AnswerResponse] =
        answerOutcome(q, text, principal, p).map(_.answer)
      override def answerOutcome(
          q: String,
          text: String,
          principal: String,
          p: StageListener
      ): Either[WorkflowError, EngineAnswer] = {
        runs.incrementAndGet()
        real.answerOutcome(q, text, principal, p)
      }
      def stored(q: String, principal: String): Either[NotServable, AnswerResponse] =
        real.stored(q, principal)
    }
    val config = ServicesConfig(RagFixtures.config, ServicesStorageFixtures.runtime)
    val ports = StoragePorts(loaded.env.objects, loaded.env.dynamo, loaded.env.vectors)
    val auth = Composition.authenticator(
      config,
      Map(config.servicesRuntime.auth.apiKeysEnvVar -> ujson.write(ujson.Obj(
        "schemaVersion" -> "api-keys-v1",
        "keys" -> ujson.Arr(
          ujson.Obj(
            "principalId" -> "demo-client",
            "sha256" -> scholarchain.services.auth.ApiKeys.digestHex(AllKey),
            "scopes" -> ujson.Arr("query:write", "jobs:read", "evidence:read", "explain:read")
          ),
          ujson.Obj(
            "principalId" -> "other-client",
            "sha256" -> scholarchain.services.auth.ApiKeys.digestHex(OtherKey),
            "scopes" -> ujson.Arr("query:write", "jobs:read", "evidence:read", "explain:read")
          )
        )
      ))).get
    ).fold(e => fail(e), identity)
    val common = new Common(
      config,
      ports,
      storage,
      auth,
      Clock.system,
      _ => new CapturingLog,
      ServiceFixtures.ids
    )
    val mq = new InMemoryMessageQueue(Clock.system)
    mq.createQueue(ServicesStorageFixtures.JobDlqUrl, 30, 1209600, 262144, None)
    mq.createQueue(
      ServicesStorageFixtures.JobQueueUrl,
      30,
      345600,
      262144,
      Some(ServicesStorageFixtures.JobDlqUrl -> 3)
    )
    val queue = new QueryJobQueue(
      mq,
      QueryJobQueueBounds.fromConfig(ServicesStorageFixtures.config).fold(e => fail(e), identity),
      storage.retrier,
      new CollectingRejectSink
    )
    val worker = Composition.worker(common, engine, queue).fold(e => fail(e), identity)
  }

  private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

  private def local(a: Assembled): ServiceRunner =
    new ServiceRunner(
      new Assembled(
        a.kind,
        a.pipeline,
        a.health,
        a.limits.copy(host = "127.0.0.1", port = 0, drainSeconds = 1),
        a.warmUpSteps,
        Vector.empty
      ),
      WarmUpPolicy(5000L),
      new CapturingLog
    )

  private def send(
      method: String,
      url: String,
      body: Option[String] = None,
      headers: Map[String, String] = Map.empty,
      key: String = AllKey
  ): HttpResponse[String] = {
    val b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60))
      .header("authorization", s"Bearer $key")
    headers.foreach { case (k, v) => b.header(k, v) }
    body match {
      case Some(t) =>
        b.header("content-type", "application/json")
          .method(method, HttpRequest.BodyPublishers.ofString(t))
      case None => b.method(method, HttpRequest.BodyPublishers.noBody())
    }
    client.send(b.build(), HttpResponse.BodyHandlers.ofString())
  }

  private def withServers[A](w: World)(f: (String, String, String, String) => A): A = {
    val runners = Vector(
      local(Composition.queryApi(w.common, w.engine, w.queue)),
      local(Composition.evidenceApi(w.common)),
      local(Composition.explainApi(w.common)),
      local(Composition.jobsApi(w.common))
    )
    val urls = runners.map(r => s"http://127.0.0.1:${r.start()}")
    try f(urls(0), urls(1), urls(2), urls(3))
    finally runners.foreach(_.shutdown())
  }

  /**
   * The answer is evidence-backed; every cited evidence ID resolves with provenance; explain
   * agrees.
   */
  private def followEvidence(
      answer: ujson.Value,
      queryId: String,
      evidenceUrl: String,
      explainUrl: String,
      stageVersions: Vector[String]
  ): Unit = {
    val a = upickle.default.read[AnswerResponse](answer)
    assertEquals(a.queryId, queryId)
    assert(!a.abstained, s"expected an answer, got an abstention: ${a.summary}")
    assert(a.claims.nonEmpty)
    assert(a.claims.forall(_.evidenceIds.nonEmpty), "every claim cites evidence")
    assert(a.claims.exists(_.verificationStatus == VerificationStatus.Verified))
    assert(a.claims.flatMap(_.evidenceIds).forall(a.evidenceIds.contains))
    val cited = a.claims.flatMap(_.evidenceIds).distinct
    cited.foreach { id =>
      val ev = send("GET", s"$evidenceUrl/v1/evidence/$id")
      assertEquals(ev.statusCode(), 200, ev.body())
      val item = ujson.read(ev.body())
      assertEquals(item("evidenceId").str, id)
      assertEquals(item("bundleId").str, a.evidenceBundleId)
      assert(scholarchain.core.ids.RunId.isValid(item("provenance")("runId").str))
      assert(item("sourceUri").str.trim.nonEmpty, "every evidence item names its source")
      assert(item("sourceRecordIds").arr.nonEmpty)
    }
    val ex = send("GET", s"$explainUrl/v1/explain/$queryId")
    assertEquals(ex.statusCode(), 200, ex.body())
    val e = ujson.read(ex.body())
    val explained = e("evidence")("graphEvidenceIds").arr.map(_.str).toVector ++
      e("evidence")("semanticEvidenceIds").arr.map(_.str)
    assert(cited.forall(explained.contains))
    assertEquals(e("evidence")("bundleId").str, a.evidenceBundleId)
    assertEquals(
      e("verification")("claims").arr.map(_("claimId").str).toVector,
      a.claims.map(_.claimId)
    )
    assertEquals(e("verification")("answerHash").str, a.provenance.answerHash)
    assert(
      e("promptVersions").arr.map(_.str).contains(Prompts.AnswerSynthesis.id),
      e("promptVersions").toString
    )
    assertEquals(e("stageVersions").arr.map(_.str).toVector, stageVersions)
    assertEquals(e("modelIds").arr.map(_.str).toVector, a.provenance.modelIds)
    assert(e("stagesExecuted").arr.map(_("stage").str).contains("claim-verification"))
  }

  test(
    "synchronous: POST /v1/query reaches an evidence-backed answer; evidence and explain follow it"
  ) {
    val w = new World
    withServers(w) { (query, evidence, explain, _) =>
      val key = Map("Idempotency-Key" -> "e2e-sync-0001")
      val posted =
        send("POST", s"$query/v1/query", Some(ujson.write(ujson.Obj("question" -> question))), key)
      assertEquals(posted.statusCode(), 200, posted.body())
      val body = ujson.read(posted.body())
      val queryId = body("queryId").str
      followEvidence(body("answer"), queryId, evidence, explain, w.built.workflow.stageVersions)
      assertEquals(w.runs.get(), 1)
      assertEquals(w.model.requests.size, 1, "one synthesis call")

      // The real workflow recorded the submitting principal: explain is scoped to it, evidence
      // stays shared.
      val audit = w.storage.queryAudits.get(queryId).toOption.flatten.get
      assertEquals(audit.principalId, Some("demo-client"))
      val foreign = send("GET", s"$explain/v1/explain/$queryId", key = OtherKey)
      assertEquals(foreign.statusCode(), 404, foreign.body())
      assert(!foreign.body().contains("demo-client"))
      val cited = upickle.default.read[AnswerResponse](body("answer")).evidenceIds.head
      assertEquals(send("GET", s"$evidence/v1/evidence/$cited", key = OtherKey).statusCode(), 200)

      val replay =
        send("POST", s"$query/v1/query", Some(ujson.write(ujson.Obj("question" -> question))), key)
      assertEquals(replay.statusCode(), 200, replay.body())
      assertEquals(replay.headers().firstValue("idempotent-replayed").orElse(""), "true")
      assertEquals(ujson.read(replay.body())("answer"), body("answer"))
      assertEquals(w.runs.get(), 1, "the replay is served from the audited store")
      assertEquals(w.model.requests.size, 1)
    }
  }

  test(
    "asynchronous: 202 job reference, the worker runs it in-process, the result is evidence-backed"
  ) {
    val w = new World
    withServers(w) { (query, evidence, explain, jobs) =>
      val posted = send(
        "POST",
        s"$query/v1/query",
        Some(ujson.write(ujson.Obj("question" -> question, "mode" -> "ASYNC")))
      )
      assertEquals(posted.statusCode(), 202, posted.body())
      val ref = ujson.read(posted.body())
      val jobId = ref("jobId").str
      val queryId = ref("queryId").str
      assertEquals(posted.headers().firstValue("location").orElse(""), s"/v1/jobs/$jobId")
      assertEquals(w.runs.get(), 0, "nothing runs in the request thread")
      assertEquals(ujson.read(send("GET", s"$jobs/v1/jobs/$jobId").body())("state").str, "QUEUED")
      assertEquals(send("GET", s"$jobs/v1/jobs/$jobId/result").statusCode(), 202)

      assertEquals(w.worker.pollOnce(), Right(Vector(JobOutcome.Succeeded(jobId))))
      assertEquals(w.runs.get(), 1)

      val status = ujson.read(send("GET", s"$jobs/v1/jobs/$jobId").body())
      assertEquals(status("state").str, "SUCCEEDED")
      assertEquals(status("stage").str, "audit", "the real workflow's last stage was reported")
      assertEquals(status("attempt").num, 1.0)
      assert(!status("startedAt").isNull && !status("finishedAt").isNull)
      val result = send("GET", s"$jobs/v1/jobs/$jobId/result")
      assertEquals(result.statusCode(), 200, result.body())
      val r = ujson.read(result.body())
      assertEquals(r("state").str, "SUCCEEDED")
      followEvidence(r("answer"), queryId, evidence, explain, w.built.workflow.stageVersions)
      assertEquals(w.mq.contents(ServicesStorageFixtures.JobQueueUrl), Vector.empty)
    }
  }

  // ---- incomplete metrics: a lower bound reaches the client with its label --------------------

  /**
   * rag's incomplete world (CompletenessSuite's worldC): Carmen Diaz and Esther Nakamura share
   * `WorkflowWorld.UnexpandedWork`, a work above `WorkflowWorld.PairExpansionLimit` (Spark scope
   * MEMBER), and every other researcher of their component is COMPONENT-scoped.
   */
  private def incompleteWorld(): WorkflowWorld.Loaded = {
    import WorkflowWorld.*
    val comps = components(Main)
    val label = comps(id("esther"))._1
    val component = people.filter(p => comps.get(p.id).exists(_._1 == label)).map(_.key).toSet
    val members = Set("carmen", "esther")
    new Loaded(withUnexpandedTeam(members, component -- members))
  }

  private val lowerBoundQuestion = "How many distinct coauthors does Carmen Diaz have?"

  /**
   * The claims of a wire answer: claim ID, the raw status string, and the raw uncertainty value.
   */
  private def wireClaims(answer: ujson.Value): Vector[(String, String, ujson.Value)] =
    answer("claims").arr.toVector.map(c =>
      (c("claimId").str, c("verificationStatus").str, c("uncertainty"))
    )

  /**
   * Reads the answer rag recorded for `queryId`, requires its lower-bound claims (Carmen's distinct
   * coauthor count: PARTIALLY_SUPPORTED, labelled "lower bound" with the left-out work), and checks
   * that the wire answer carries every claim's status and label exactly as recorded. Returns the
   * lower-bound claim IDs.
   */
  private def assertLabelsIntact(w: World, queryId: String, wire: ujson.Value): Vector[String] = {
    val recorded = w.storage.querySessions.getAnswer(queryId).toOption.flatten
      .getOrElse(fail(s"rag recorded no answer for $queryId"))
    val carmen = WorkflowWorld.id("carmen")
    val lowerBound = recorded.claims.filter(c =>
      c.verificationStatus == VerificationStatus.PartiallySupported &&
        c.text.contains(carmen) && c.text.contains("DISTINCT_COAUTHOR_COUNT")
    )
    assert(
      lowerBound.nonEmpty,
      s"precondition: rag labels Carmen's count a lower bound: ${recorded.claims}"
    )
    lowerBound.foreach { c =>
      val label = c.uncertainty.getOrElse(fail(s"${c.claimId} has no uncertainty label"))
      assert(label.contains("lower bound"), label)
      assert(label.contains(WorkflowWorld.UnexpandedWork), label)
    }
    // Byte for byte: the raw wire status and label of every claim equal the recorded ones.
    assertEquals(
      wireClaims(wire),
      recorded.claims.map(c =>
        (
          c.claimId,
          c.verificationStatus.wire,
          c.uncertainty.map(u => ujson.Str(u): ujson.Value).getOrElse(ujson.Null)
        )
      )
    )
    val byId = wireClaims(wire).map(t => t._1 -> t).toMap
    lowerBound.foreach { c =>
      assertEquals(byId(c.claimId)._2, "PARTIALLY_SUPPORTED")
      assertEquals(byId(c.claimId)._3.str, c.uncertainty.get)
    }
    // And the whole wire answer decodes to exactly the recorded one.
    assertEquals(upickle.default.read[AnswerResponse](wire), recorded)
    lowerBound.map(_.claimId)
  }

  /** Explain carries each claim's recorded status, PARTIALLY_SUPPORTED included. */
  private def assertExplainStatuses(
      explainUrl: String,
      queryId: String,
      wire: ujson.Value,
      lowerBound: Vector[String]
  ): Unit = {
    val ex = send("GET", s"$explainUrl/v1/explain/$queryId")
    assertEquals(ex.statusCode(), 200, ex.body())
    val statuses = ujson.read(ex.body())("verification")("claims").arr.toVector.map(c =>
      c("claimId").str -> c("status").str
    )
    assertEquals(statuses, wireClaims(wire).map(t => t._1 -> t._2))
    lowerBound.foreach(id => assert(statuses.contains(id -> "PARTIALLY_SUPPORTED"), id))
  }

  test(
    "synchronous: a lower-bound claim reaches the client PARTIALLY_SUPPORTED with its label intact"
  ) {
    val w = new World(incompleteWorld())
    withServers(w) { (query, evidence, explain, _) =>
      val key = Map("Idempotency-Key" -> "e2e-lower-bound-0001")
      val req = Some(ujson.write(ujson.Obj("question" -> lowerBoundQuestion)))
      val posted = send("POST", s"$query/v1/query", req, key)
      assertEquals(posted.statusCode(), 200, posted.body())
      val body = ujson.read(posted.body())
      val queryId = body("queryId").str
      val answer = body("answer")
      val lowerBound = assertLabelsIntact(w, queryId, answer)
      assertExplainStatuses(explain, queryId, answer, lowerBound)
      // The evidence cited by each lower-bound claim resolves.
      upickle.default.read[AnswerResponse](answer).claims
        .filter(c => lowerBound.contains(c.claimId)).flatMap(_.evidenceIds).distinct
        .foreach(id =>
          assertEquals(send("GET", s"$evidence/v1/evidence/$id").statusCode(), 200, id)
        )

      // The idempotent replay is served from the audited store with the same statuses and labels.
      val replay = send("POST", s"$query/v1/query", req, key)
      assertEquals(replay.statusCode(), 200, replay.body())
      assertEquals(replay.headers().firstValue("idempotent-replayed").orElse(""), "true")
      assertEquals(ujson.read(replay.body())("answer"), answer)
      assertEquals(w.runs.get(), 1)
    }
  }

  test("asynchronous: GET /v1/jobs/{id}/result carries the lower-bound claim and its label") {
    val w = new World(incompleteWorld())
    withServers(w) { (query, _, explain, jobs) =>
      val posted = send(
        "POST",
        s"$query/v1/query",
        Some(ujson.write(ujson.Obj("question" -> lowerBoundQuestion, "mode" -> "ASYNC")))
      )
      assertEquals(posted.statusCode(), 202, posted.body())
      val ref = ujson.read(posted.body())
      val jobId = ref("jobId").str
      val queryId = ref("queryId").str
      assertEquals(w.worker.pollOnce(), Right(Vector(JobOutcome.Succeeded(jobId))))
      val result = send("GET", s"$jobs/v1/jobs/$jobId/result")
      assertEquals(result.statusCode(), 200, result.body())
      val r = ujson.read(result.body())
      assertEquals(r("state").str, "SUCCEEDED")
      val lowerBound = assertLabelsIntact(w, queryId, r("answer"))
      assertExplainStatuses(explain, queryId, r("answer"), lowerBound)
    }
  }
}
