package scholarchain.storage.embedding

import java.nio.charset.StandardCharsets

import scholarchain.core.config.{EmbeddingQueueConfig, EmbeddingWorkerConfig, StorageHttpConfig}
import scholarchain.core.ids.Hashing
import scholarchain.core.model.TimeWindow
import scholarchain.storage.StorageFixtures
import scholarchain.storage.StorageFixtures.{FakeClock, RecordingSleeper}
import scholarchain.storage.common.{CollectingRejectSink, Retrier, RetryPolicy}
import scholarchain.storage.dynamodb.{
  ArtifactRegistryRepository, EmbeddingLedgerRepository, InMemoryDynamoStore
}
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.queue.InMemoryMessageQueue
import scholarchain.storage.s3.{InMemoryObjectStore, S3Layout, SemanticTextStore}
import scholarchain.storage.vectors.{InMemoryVectorStore, VectorIndexCatalog, VectorWriter}

/** Fakes and builders for the embedding path, all on one fake clock. */
object EmbeddingFixtures {
  import StorageFixtures.*

  val QueueUrl = "https://sqs.us-east-1.amazonaws.com/123456789012/sc-embedding-work"
  val DlqUrl = "https://sqs.us-east-1.amazonaws.com/123456789012/sc-embedding-work-dlq"
  val Model = "amazon.titan-embed-text-v2:0"
  val Dim = 4
  val MaxReceives = 3
  val VisibilitySeconds = 60

  /** HTTP settings whose socket and attempt timeouts admit a 20-second long poll. */
  val Http: StorageHttpConfig = StorageHttpConfig(8, 2000, 30000, 2000, 60000L, 40000, 25000)

  /** An `embeddingQueue` section as `core` would read it (wait 20 s; the fake never blocks). */
  def queueConfig(
      maxReceives: Int = MaxReceives,
      receiveBatch: Int = 10,
      maxEnqueue: Int = 1000
  ): EmbeddingQueueConfig =
    EmbeddingQueueConfig(
      QueueUrl,
      DlqUrl,
      maxReceives,
      VisibilitySeconds,
      20,
      receiveBatch,
      maxEnqueue
    )

  def queueBounds(config: EmbeddingQueueConfig): EmbeddingQueueBounds =
    EmbeddingQueueBounds.fromConfig(config, Http)
      .fold(e => throw new IllegalArgumentException(e), identity)

  /** A deterministic test embedder: SHA-256 of the text, folded into `dim` non-zero floats. */
  def hashVector(text: String, dim: Int): Vector[Float] = {
    val h = Hashing.sha256Hex(text.getBytes(StandardCharsets.UTF_8))
    Vector.tabulate(dim)(i =>
      (Integer.parseInt(h.substring((2 * i) % 62, (2 * i) % 62 + 2), 16) - 127.5f) / 127.5f + 0.01f
    )
  }

  /**
   * A deterministic concurrency probe for exactly `total` embedding calls under an expected bound.
   * Calls are numbered in arrival order and meet in generations of `bound` (the last one smaller)
   * at a barrier, so a generation passes only when all its calls are in flight at the same time: if
   * the worker ran fewer than `bound` calls at once, the barrier never trips and the call records a
   * failure (the 30-second wait only turns that hang into a failure; a passing run never depends on
   * timing). A call of the next generation can only start after its generation-mates passed the
   * barrier when at most `bound` threads run calls, so `peak` and the distinct calling `threads` (a
   * fixed pool starts one thread per task up to its size) show the bound was never exceeded.
   */
  final class RendezvousEmbedder(model: String, dim: Int, bound: Int, total: Int) {
    private val arrivals = new java.util.concurrent.atomic.AtomicInteger(0)
    private val inFlight = new java.util.concurrent.atomic.AtomicInteger(0)
    private val barriers =
      new java.util.concurrent.ConcurrentHashMap[Int, java.util.concurrent.CyclicBarrier]()
    val peak = new java.util.concurrent.atomic.AtomicInteger(0)
    val failures = new java.util.concurrent.atomic.AtomicInteger(0)
    val threads: java.util.Set[Thread] = java.util.concurrent.ConcurrentHashMap.newKeySet[Thread]()

    def calls: Int = arrivals.get()

    val embedder: TextEmbedder = TextEmbedder.of(model, dim) { in =>
      val i = arrivals.getAndIncrement()
      val generation = i / bound
      val parties = math.max(1, math.min(bound, total - generation * bound))
      threads.add(Thread.currentThread())
      peak.accumulateAndGet(inFlight.incrementAndGet(), (a, b) => math.max(a, b))
      try {
        barriers
          .computeIfAbsent(generation, _ => new java.util.concurrent.CyclicBarrier(parties))
          .await(30L, java.util.concurrent.TimeUnit.SECONDS)
        ()
      } catch { case scala.util.control.NonFatal(_) => failures.incrementAndGet(); () }
      finally { inFlight.decrementAndGet(); () }
      Right(hashVector(in.text, dim))
    }
  }

  final class Env(
      dim: Int = Dim,
      maxEnqueue: Int = 1000,
      maxReceives: Int = MaxReceives,
      receiveBatch: Int = 10
  ) {
    val clock = new FakeClock(1000000L)
    val retrier = new Retrier(
      RetryPolicy.of(4, 10L, 100L, 10000L).toOption.get,
      clock,
      new RecordingSleeper(clock),
      () => 0.5
    )
    val objects = new InMemoryObjectStore(buckets)
    val vectors = new InMemoryVectorStore(Set(vectorBucket))
    val dynamo = new InMemoryDynamoStore
    val queue = new InMemoryMessageQueue(clock)
    queue.createQueue(DlqUrl, VisibilitySeconds, 1209600, 1048576, None)
    queue.createQueue(QueueUrl, VisibilitySeconds, 345600, 1048576, Some(DlqUrl -> maxReceives))
    val catalog: VectorIndexCatalog =
      VectorIndexCatalog.from(vectorsConfig.copy(dimension = dim)).toOption.get
    catalog.indexes.foreach(vectors.createIndex(vectorBucket, _))
    val rejects = new CollectingRejectSink
    val texts = new SemanticTextStore(objects, new S3Layout(storageConfig))
    val state = new EmbeddingIndexState(vectors, vectorBucket, retrier)
    val artifacts = new ArtifactRegistryRepository(dynamo, retrier)
    val binder = new VectorIndexBinder(artifacts, vectorBucket)
    val ledger = new EmbeddingLedgerRepository(dynamo, retrier, clock)
    val bounds: EmbeddingQueueBounds =
      queueBounds(queueConfig(maxReceives, receiveBatch, maxEnqueue))

    def writer(spec: scholarchain.storage.vectors.VectorIndexSpec): VectorWriter =
      new VectorWriter(
        vectors,
        vectorBucket,
        spec,
        retrier,
        rejects,
        500,
        ServiceLimits.S3VectorsPutPayloadBudgetBytes.value
      )

    val enqueuer =
      new EmbeddingEnqueuer(
        texts,
        catalog,
        state,
        binder,
        ledger,
        queue,
        bounds,
        writer,
        retrier,
        rejects
      )

    /** The vector index of researcher profiles. */
    def profileSpec: scholarchain.storage.vectors.VectorIndexSpec =
      catalog.indexFor("researcher-profile").get

    /** The decoded stored metadata of one key of the researcher-profile index. */
    def storedMeta(chunkId: String): scholarchain.storage.vectors.VectorMetadata =
      scholarchain.storage.vectors.VectorMetadata
        .fromWire(
          vectors.getVectors(vectorBucket, profileSpec.indexName, Vector(chunkId)).toOption.get
            .head.metadata
        )
        .fold(e => throw new IllegalStateException(e.toString), identity)

    /** The stored vector data of one key of the researcher-profile index. */
    def storedData(chunkId: String): Vector[Float] =
      vectors.getVectors(
        vectorBucket,
        profileSpec.indexName,
        Vector(chunkId)
      ).toOption.get.head.data

    def worker(
        maxMessages: Int = 1000,
        maxDurationMs: Long = 3600000L,
        concurrency: Int = 2,
        on: scholarchain.storage.queue.MessageQueue = queue
    ) =
      new EmbeddingWorker(
        on,
        bounds,
        EmbeddingWorkerBounds
          .fromConfig(EmbeddingWorkerConfig(maxMessages, maxDurationMs, concurrency))
          .fold(e => throw new IllegalArgumentException(e), identity),
        texts,
        catalog,
        state,
        binder,
        writer,
        ledger,
        retrier,
        clock,
        rejects
      )

    val embedCalls = new java.util.concurrent.atomic.AtomicInteger(0)
    def embedder(dims: Int = dim, model: String = Model): TextEmbedder =
      TextEmbedder.of(model, dims) { in =>
        embedCalls.incrementAndGet()
        Right(hashVector(in.text, dims))
      }
  }

  def unit(
      entity: String,
      documentType: String,
      text: String,
      refs: Vector[String] = Vector.empty,
      window: Option[TimeWindow] = Some(Window),
      run: String = GraphRun,
      ordinal: Option[Int] = None,
      community: Option[String] = None
  ): TextUnit =
    TextUnit
      .of(
        entity,
        documentType,
        "profile-template-v1",
        MetricVersion,
        ordinal,
        text,
        refs,
        window,
        community,
        prov("rag.render", "profile-template-v1", Vector(entity), run)
      )
      .fold(e => throw new IllegalArgumentException(e.mkString("; ")), identity)

  /** `n` researcher profiles with distinct texts. */
  def profiles(n: Int, run: String = GraphRun): Vector[TextUnit] = (0 until n).toVector.map(i =>
    unit(
      r(i % 6),
      "researcher-profile",
      s"Researcher ${i % 6} profile variant $i.",
      Vector(r(i % 6)),
      run = run
    )
  )
}
