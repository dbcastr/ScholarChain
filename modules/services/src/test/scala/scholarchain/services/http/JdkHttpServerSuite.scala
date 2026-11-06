package scholarchain.services.http

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}

import scholarchain.services.ServiceFixtures.*
import scholarchain.services.app.{EvidenceService, EvidenceSettings, ExplainService, QueryService}
import scholarchain.services.auth.Scope
import scholarchain.services.ops.Metrics
import scholarchain.services.runtime.ApiBackend

class JdkHttpServerSuite extends munit.FunSuite {

  private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

  private def callable[A](f: => A): java.util.concurrent.Callable[A] =
    new java.util.concurrent.Callable[A] { def call(): A = f }

  private def limits(workers: Int = 4, queue: Int = 16, maxBody: Int = 4096) =
    ServerLimits("127.0.0.1", 0, workers, queue, maxBody, 0)

  private def withServer[A](p: HttpPipeline, l: ServerLimits = limits())(f: String => A): A = {
    val server = new JdkHttpServer(p, l)
    val port = server.start()
    try f(s"http://127.0.0.1:$port")
    finally server.stop()
  }

  private def send(
      method: String,
      url: String,
      body: Option[String] = None,
      headers: Map[String, String] = Map("authorization" -> s"Bearer $AllKey")
  ): HttpResponse[String] = {
    val b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
    headers.foreach { case (k, v) => b.header(k, v) }
    body match {
      case Some(t) =>
        b.header(
          "Content-Type",
          "application/json"
        ).method(method, HttpRequest.BodyPublishers.ofString(t))
      case None => b.method(method, HttpRequest.BodyPublishers.noBody())
    }
    client.send(b.build(), HttpResponse.BodyHandlers.ofString())
  }

  test(
    "full query-to-evidence lifecycle over real HTTP across three independently assembled services"
  ) {
    val stores = new Stores
    val engine = new FakeEngine(Some(stores))
    val query = new QueryWorld(engine, queryIds = Some(QueryService.newQueryIds)).svc
    val em = new Metrics("evidence-api")
    val evidence = service(
      ApiBackend.Evidence(new EvidenceService(
        stores.bundles,
        stores.audits,
        downstream("evidence-store", em),
        EvidenceSettings(2000L, 500)
      )),
      em
    )
    val xm = new Metrics("explain-api")
    val explain = service(
      ApiBackend.Explain(new ExplainService(
        stores.audits,
        stores.sessions,
        stores.bundles,
        downstream("audit-store", xm),
        2000L
      )),
      xm
    )
    withServer(query.pipeline) { q =>
      withServer(evidence.pipeline) { e =>
        withServer(explain.pipeline) { x =>
          val posted =
            send("POST", s"$q/v1/query", Some(ujson.write(ujson.Obj("question" -> Question))))
          assertEquals(posted.statusCode(), 200, posted.body())
          assert(posted.headers().firstValue("x-request-id").isPresent)
          val body = ujson.read(posted.body())
          val queryId = body("queryId").str
          assert(queryId.matches("qry-[0-9a-f-]{36}"), queryId)
          val claims = body("answer")("claims").arr.toVector
          assert(claims.nonEmpty && claims.forall(_("verificationStatus").str == "VERIFIED"))
          val cited = claims.flatMap(_("evidenceIds").arr.map(_.str)).distinct
          val links = body("links")("evidence").arr.map(_.str).toVector
          cited.foreach { id =>
            val link = links.find(_.startsWith(s"/v1/evidence/$id?")).get
            val ev = send("GET", s"$e$link")
            assertEquals(ev.statusCode(), 200, ev.body())
            val item = ujson.read(ev.body())
            assertEquals(item("evidenceId").str, id)
            assertEquals(item("provenance")("runId").str, RunId)
            assert(item("sourceUri").str.startsWith("s3://"))
          }
          val byQuery = send("GET", s"$e/v1/evidence/${cited.head}?queryId=$queryId")
          assertEquals(byQuery.statusCode(), 200)
          val ex = send("GET", s"$x${body("links")("explain").str}")
          assertEquals(ex.statusCode(), 200, ex.body())
          val explained = ujson.read(ex.body())
          assertEquals(explained("queryId").str, queryId)
          val explainedIds = explained("evidence")("graphEvidenceIds").arr.map(_.str).toVector ++
            explained("evidence")("semanticEvidenceIds").arr.map(_.str)
          assert(cited.forall(explainedIds.contains))
          assertEquals(
            explained("verification")("claims").arr.map(_("claimId").str).toVector,
            claims.map(_("claimId").str)
          )
          assertEquals(engine.calls.get(), 1)
        }
      }
    }
  }

  test(
    "liveness, invalid JSON, and unauthorized requests over real HTTP carry request and trace IDs"
  ) {
    val query = new QueryWorld().svc
    withServer(query.pipeline) { base =>
      val live = send("GET", s"$base/healthz", headers = Map.empty)
      assertEquals(live.statusCode(), 200)
      assertEquals(ujson.read(live.body())("status").str, "UP")
      val bad = send(
        "POST",
        s"$base/v1/query",
        Some("{not json"),
        Map("authorization" -> s"Bearer $AllKey", "X-Request-Id" -> "it-1")
      )
      assertEquals(bad.statusCode(), 400)
      assertEquals(bad.headers().firstValue("x-request-id").get(), "it-1")
      assertEquals(ujson.read(bad.body())("error")("requestId").str, "it-1")
      assert(bad.headers().firstValue("content-type").get().startsWith("application/json"))
      val unauth = send("POST", s"$base/v1/query", Some("""{"question":"q"}"""), Map.empty)
      assertEquals(unauth.statusCode(), 401)
      assert(unauth.headers().firstValue("www-authenticate").isPresent)
      assert(ujson.read(unauth.body())("error")("traceId").str.nonEmpty)
    }
  }

  test("an oversized body is 413 PAYLOAD_TOO_LARGE") {
    val engine = new FakeEngine()
    val query = new QueryWorld(engine).svc
    withServer(query.pipeline, limits(maxBody = 1024)) { base =>
      val r =
        send("POST", s"$base/v1/query", Some(ujson.write(ujson.Obj("question" -> ("x" * 5000)))))
      assertEquals(r.statusCode(), 413)
      assertEquals(ujson.read(r.body())("error")("code").str, "PAYLOAD_TOO_LARGE")
      assertEquals(engine.calls.get(), 0)
    }
  }

  test("admission control answers 503 OVERLOADED when workers and the queue are full") {
    val release = new CountDownLatch(1)
    val entered = new CountDownLatch(1)
    val slow = Route(Method.Get, "/v1/slow", Some(Scope.EvidenceRead)) { (_, _) =>
      entered.countDown()
      release.await(10, TimeUnit.SECONDS)
      Right(ApiResponse.json(200, "{}"))
    }
    val p = new HttpPipeline(
      "slow-api",
      new Router(Vector(slow)),
      authenticator,
      new Metrics("slow-api"),
      ids,
      new CapturingLog
    )
    withServer(p, limits(workers = 1, queue = 1)) { base =>
      val pool = Executors.newFixedThreadPool(6)
      try {
        val first = pool.submit(callable(send("GET", s"$base/v1/slow")))
        assert(entered.await(10, TimeUnit.SECONDS))
        val rest = (1 to 5).map(_ => pool.submit(callable(send("GET", s"$base/v1/slow"))))
        val overloaded = rest.take(4).exists { f =>
          val r = scala.util.Try(f.get(3, TimeUnit.SECONDS)).toOption
          r.exists(x =>
            x.statusCode() == 503 && ujson.read(x.body())("error")("code").str == "OVERLOADED"
          )
        }
        release.countDown()
        assert(overloaded, "at least one request is refused with 503 OVERLOADED")
        assertEquals(first.get(10, TimeUnit.SECONDS).statusCode(), 200)
      } finally {
        release.countDown()
        pool.shutdownNow()
        val _ = pool.awaitTermination(5, TimeUnit.SECONDS)
      }
    }
  }
}
