package scholarchain.storage.integration

import scholarchain.core.config.VectorDistanceMetric
import scholarchain.storage.StorageFixtures
import scholarchain.storage.embedding.EmbeddingFixtures
import scholarchain.storage.s3.InMemoryObjectStore
import scholarchain.storage.vectors.{InMemoryVectorStore, VectorIndexSpec, VectorMetadata}

/**
 * The ingestion harness and the queued embedding path against the fakes, offline, at the Phase 8
 * target size (10,000 vectors). Prints throughput and query latency (fake latencies, not AWS
 * numbers) and proves the run-scoped cleanup removes exactly what was written.
 */
class OfflineIngestionSuite extends munit.FunSuite {
  import StorageFixtures.*

  override val munitTimeout = scala.concurrent.duration.Duration(300, "s")

  test("the committed harness manifest keeps the AWS run disabled and within the hard caps") {
    val (enabled, params) =
      HarnessParams.load("/scholarchain/storage/integration/vector-ingestion-harness.properties")
        .fold(e => fail(e), identity)
    assertEquals(enabled, false)
    assertEquals((params.maxVectors, params.dimension), (10000, IntegrationProfile.VectorDimension))
    assert(HarnessParams.of(10001, 4, 500, 50, 10, 600, 900).isLeft)
    assert(HarnessParams.of(10, 4, 501, 50, 10, 600, 900).isLeft)
    assert(HarnessParams.of(10, 4, 500, 50, 10, 600, 3601).isLeft)
    val p = new java.util.Properties
    p.setProperty("enabled", "yes")
    assert(HarnessParams.fromProperties(p).isLeft)
  }

  test("offline: 10,000 vectors through the production write path, timed queries, exact cleanup") {
    val scope = "it-offline0001"
    val dim = 16
    val objects = new InMemoryObjectStore(Set("rag-bucket"))
    val vectors = new InMemoryVectorStore(Set(vectorBucket))
    val spec = VectorIndexSpec(
      "it-harness-v1",
      dim,
      VectorDistanceMetric.Cosine,
      VectorMetadata.NonFilterableKeys
    )
    vectors.createIndex(vectorBucket, spec)
    val params = HarnessParams.of(10000, dim, 500, 50, 10, 300, 300).toOption.get
    val created = new CreatedResources(scope, params.maxVectors, 0, params.maxVectors)
    val r = VectorIngestionHarness.run(
      objects,
      vectors,
      "rag-bucket",
      vectorBucket,
      spec,
      scope,
      params,
      created,
      retrier(),
      "offline-hash-embedding-v1",
      () => System.nanoTime()
    ).fold(e => fail(e), identity)
    println(
      f"[storage-throughput] harness written=${r.written} rejected=${r.rejected} objects=${r.objectsCreated} " +
        f"putRequests=${r.putRequests} writeMs=${r.writeMillis}%.0f vectorsPerSecond=${r.vectorsPerSecond}%.0f " +
        f"rerunUnchanged=${r.rerunUnchanged} queryP50Ms=${r.latencyPercentile(0.5)}%.2f " +
        f"queryP95Ms=${r.latencyPercentile(0.95)}%.2f textsResolved=${r.textsResolved}/${r.queryLatenciesMs.size}"
    )
    assertEquals((r.written, r.rejected, r.objectsCreated), (10000, 0, 10000))
    assertEquals(r.putRequests, 20) // 10,000 / 500 per PutVectors
    assertEquals(r.rerunUnchanged, 500)
    assertEquals((r.queryLatenciesMs.size, r.textsResolved), (50, 50))
    assertEquals((vectors.size(vectorBucket, spec.indexName), objects.size), (10000, 10000))
    // Cleanup deletes exactly what was recorded, and refuses anything else.
    val cleanup = new VectorIngestionHarness.InMemoryScopedCleanup(objects, vectors)
    assert(cleanup.deleteObjects(
      created,
      "rag-bucket",
      Vector("semantic-context/other/x.json")
    ).isLeft)
    assert(cleanup.deleteVectors(
      created,
      vectorBucket,
      "researcher-profile-v1",
      Vector("k")
    ).isLeft)
    val (objs, vecs, failures) = VectorIngestionHarness.cleanup(cleanup, created)
    assertEquals((objs, vecs, failures), (10000, 10000, Vector.empty))
    assertEquals((vectors.size(vectorBucket, spec.indexName), objects.size), (0, 0))
  }

  test("offline: queued path throughput (enqueue, worker with concurrency 4) and its ledger") {
    val env = new EmbeddingFixtures.Env(maxEnqueue = 5000)
    val units = EmbeddingFixtures.profiles(2000)
    val t0 = System.nanoTime()
    val enq = env.enqueuer.enqueue(GraphRun, EmbeddingFixtures.Model, units).fold(
      e => fail(e.toString),
      identity
    )
    val t1 = System.nanoTime()
    val rep = env.worker(
      maxMessages = 5000,
      concurrency = 4
    ).run(env.embedder()).fold(e => fail(e.toString), identity)
    val t2 = System.nanoTime()
    val enqueueMs = (t1 - t0) / 1e6
    val workerMs = (t2 - t1) / 1e6
    println(
      f"[storage-throughput] queue enqueued=${enq.enqueued} sendRequests=${enq.sendRequests} enqueueMs=$enqueueMs%.0f " +
        f"(${enq.enqueued / (enqueueMs / 1000)}%.0f units/s) worker written=${rep.written} receiveRequests=${rep.receiveRequests} " +
        f"deleted=${rep.deleted} workerMs=$workerMs%.0f (${rep.written / (workerMs / 1000)}%.0f vectors/s)"
    )
    assertEquals((enq.enqueued, enq.sendRequests), (2000, 200))
    assertEquals((rep.written, rep.deleted, rep.receiveRequests), (2000, 2000, 201))
    val s = env.ledger.summary(GraphRun, 10000).toOption.get
    assertEquals((s.claimed, s.sent, s.doneTotal, s.failedAttempts), (2000, 2000, 2000, 0))
    assert(env.rejects.all.isEmpty)
  }
}
