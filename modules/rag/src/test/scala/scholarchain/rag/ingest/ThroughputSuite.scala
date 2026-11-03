package scholarchain.rag.ingest

import scholarchain.core.model.SourceType
import scholarchain.rag.{HashedBagOfWords, RagFixtures}
import scholarchain.rag.embedding.{BedrockEmbedder, DirectEmbeddingBounds, FakeBedrock}
import scholarchain.rag.render.{NamedRef, RenderProvenance, WorkRef, WorkSummaryInput}
import scholarchain.rag.units.SemanticUnits
import scholarchain.storage.common.CollectingRejectSink
import scholarchain.storage.queue.InMemoryMessageQueue

/**
 * Offline throughput of the full pipeline on the in-memory fakes (not AWS numbers): synthetic
 * representative-paper inputs -> render -> TextUnit -> skip check -> embed -> S3 text + S3 Vectors.
 * Printed for the phase report; the assertions check counts only, never timings.
 */
class ThroughputSuite extends munit.FunSuite {
  private val words = Vector(
    "quantum",
    "graph",
    "protein",
    "query",
    "network",
    "learning",
    "code",
    "decoder",
    "molecular",
    "community",
    "optimizer",
    "cardinality",
    "lattice",
    "spectral",
    "folding"
  )

  private def inputs(n: Int) = (0 until n).toVector.map { i =>
    val title = (0 until 6).map(k => words((i * 7 + k * 3 + k * k) % words.size)).mkString(" ") +
      s" study $i"
    WorkSummaryInput(
      WorkRef(s"openalex:W${200000 + i}", title, Some(2015 + i % 11), Some("Synthetic Venue")),
      Vector(NamedRef(RagFixtures.r("alice").id, "Alice Marlowe")),
      Vector(NamedRef("openalex:T101", "Quantum error correction")),
      RenderProvenance.of(SourceType.Dblp, "2026-10-01", s"openalex:W${200000 + i}")
    )
  }

  test("direct path: 3,000 rendered units embedded and stored; rerun skips all") {
    val env = new RagFixtures.Env()
    val t0 = System.nanoTime()
    val units = inputs(3000).map(SemanticUnits.render(RagFixtures.run, _).toOption.get)
    val renderMs = (System.nanoTime() - t0) / 1000000.0
    val t1 = System.nanoTime()
    val report = env.pipeline
      .runDirect(
        RagFixtures.run.runId,
        units,
        env.embedder,
        DirectEmbeddingBounds.fromConfig(env.config),
        new CollectingRejectSink
      )
      .toOption
      .get
    val loadMs = (System.nanoTime() - t1) / 1000000.0
    assertEquals(report.written, 3000)
    assertEquals(env.count("paper-abstract-v1"), 3000)
    val t2 = System.nanoTime()
    val again = env.pipeline
      .runDirect(
        RagFixtures.run.runId,
        units,
        env.embedder,
        DirectEmbeddingBounds.fromConfig(env.config),
        new CollectingRejectSink
      )
      .toOption
      .get
    val rerunMs = (System.nanoTime() - t2) / 1000000.0
    assertEquals(again.skippedUnchanged, 3000)
    println(
      f"THROUGHPUT direct: render+prepare 3000 units in $renderMs%.0f ms (${3000 / (renderMs / 1000)}%.0f units/s); " +
        f"embed+store in $loadMs%.0f ms (${3000 / (loadMs / 1000)}%.0f units/s, ${env.vectors.putRequestCount} PutVectors); " +
        f"skip-unchanged rerun in $rerunMs%.0f ms"
    )
  }

  test("queued path: 1,000 units through storage's enqueuer and worker with the Bedrock codec") {
    val env = new RagFixtures.Env()
    val queue = new InMemoryMessageQueue(env.clock)
    val vis = RagFixtures.config.embeddingQueue.visibilityTimeoutSeconds
    queue.createQueue(RagFixtures.DlqUrl, vis, 1209600, 1048576, None)
    queue.createQueue(RagFixtures.QueueUrl, vis, 345600, 1048576, Some(RagFixtures.DlqUrl -> 11))
    val units = inputs(1000).map(SemanticUnits.render(RagFixtures.run, _).toOption.get)
    val sink = new CollectingRejectSink
    val t0 = System.nanoTime()
    val enq =
      env.pipeline.enqueue(RagFixtures.run.runId, units, queue, sink).toOption.get.enqueue.get
    val enqMs = (System.nanoTime() - t0) / 1000000.0
    val t1 = System.nanoTime()
    val worked = env.pipeline.work(
      queue,
      new BedrockEmbedder(new FakeBedrock(256), env.version),
      sink
    ).toOption.get.worker.get
    val workMs = (System.nanoTime() - t1) / 1000000.0
    assertEquals(enq.enqueued, 1000)
    assertEquals(worked.written, 1000)
    println(
      f"THROUGHPUT queued: enqueue 1000 in $enqMs%.0f ms (${enq.sendRequests} SendMessageBatch); " +
        f"worker 1000 in $workMs%.0f ms (${1000 / (workMs / 1000)}%.0f units/s, ${worked.receiveRequests} receives)"
    )
    assertEquals(HashedBagOfWords.tokens("a bb ccc"), Vector("ccc"))
  }
}
