package scholarchain.rag.workflow

import scholarchain.core.config.VoyageEmbeddingConfig
import scholarchain.rag.RagFixtures
import scholarchain.rag.embedding.{
  EmbeddingClients, EmbeddingModelVersion, JdkHttpPort, LocalHttpServer, VoyageApiKey
}
import scholarchain.storage.common.{Clock, Sleeper}

/**
 * Review-19 finding 3 (work order 49): under voyage, a slow query embedding ends within the query
 * bound, min(models.voyage.requestTimeoutSeconds, storageRuntime.http.apiCallAttemptTimeoutMs), and
 * the workflow answers from graph evidence with the audited SEMANTIC_UNAVAILABLE issue, instead of
 * running to the document bound and past the clients' time limits.
 *
 * Real time and real sockets on the loopback interface (a local server that stalls the response
 * body); no external network, no Voyage call, no key. apiCallAttemptTimeoutMs is set to 1500 ms
 * (requestTimeoutSeconds stays 5 s) to keep the test short.
 */
class QueryEmbeddingBoundSuite extends munit.FunSuite {
  import WorkflowWorld.*

  private val QueryBoundMs = 1500L

  test("a stalled voyage query embedding ends at the query bound and yields SEMANTIC_UNAVAILABLE") {
    val voyage = RagFixtures.configWith(
      RagFixtures.voyageEnv,
      s =>
        RagFixtures.toVoyage(s).replace(
          "apiCallAttemptTimeoutMs: 4900",
          s"apiCallAttemptTimeoutMs: $QueryBoundMs"
        )
    )
    val settings = voyage.models.embedding.asInstanceOf[VoyageEmbeddingConfig]
    val documentBoundMs = settings.requestTimeoutSeconds * 1000L
    assert(QueryBoundMs < documentBoundMs)
    val version = EmbeddingModelVersion.fromConfig(voyage.models, voyage.s3Vectors).toOption.get
    val key =
      VoyageApiKey.fromEnv(Map(VoyageApiKey.EnvVar -> RagFixtures.VoyageTestKey)).toOption.get

    val server = new LocalHttpServer(LocalHttpServer.StallBody(1L << 20))
    try {
      val client = EmbeddingClients.voyage(
        LocalHttpServer.redirectedTo(
          server,
          new JdkHttpPort(JdkHttpPort.client(voyage.storageRuntime.http.connectionTimeoutMs.toLong))
        ),
        version,
        voyage,
        settings,
        key,
        Clock.system,
        Sleeper.blocking,
        () => 0.5
      )
      // The fixture world stores Titan vectors; the query never reaches a search because its
      // embedding fails, so the function form (labelled with the world's model) is enough here.
      val workflow = CollaborationWorkflow.fromStorage(
        WorkflowHarness.config(),
        shared.env.storage,
        graph(),
        nameIndex,
        (q: String) => client.embedQuery(q),
        new EchoModel(),
        new ManualWorkflowClock()
      ).fold(e => fail(e), identity)

      val t0 = System.nanoTime()
      val result = workflow.run(
        WorkflowHarness.queryId(),
        "Explain what Esther Nakamura researches",
        WorkflowHarness.Principal
      )
      val ms = (System.nanoTime() - t0) / 1000000L

      val r = result.fold(e => fail(s"a workflow error instead of an abstention: $e"), identity)
      assertEquals(server.requests.get(), 1, "one query attempt")
      assert(server.partialBodySent.get(), "the stall was mid-body")
      val issue = r.audit.issues.find(_.code == "SEMANTIC_UNAVAILABLE")
      assert(issue.exists(_.message.contains("timed out")), r.audit.issues.toString)
      assert(!r.audit.issues.exists(_.code == "TIMEOUT"), r.audit.issues.toString)
      assertEquals(r.semanticBlock, None)
      assert(!issue.exists(_.message.contains(RagFixtures.VoyageTestKey)))
      // Ended at the query bound, well before the 5 s document bound.
      assert(ms >= QueryBoundMs - 50L, s"ended early at $ms ms")
      assert(ms < documentBoundMs - 500L, s"$ms ms: the query was not bounded by $QueryBoundMs ms")
    } finally server.close()
  }
}
