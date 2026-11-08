package scholarchain.storage

import scala.jdk.OptionConverters.*

import scholarchain.core.config.{
  ConfigLoader,
  NeptuneLoadParallelism,
  ScholarChainConfig,
  VectorDistanceMetric
}
import scholarchain.core.ids.{ChunkId, ContentHash}
import scholarchain.core.model.{
  CollaborationMetric,
  QueryOperation,
  QueryPlan
}
import scholarchain.storage.aws.{AwsClients, AwsStorage, HttpClientBounds}
import scholarchain.storage.common.{CollectingRejectSink, StorageError}
import scholarchain.storage.dynamodb.{DynamoTableNames, InMemoryDynamoStore, Item, LogicalTable}
import scholarchain.storage.embedding.{EmbeddingFixtures, TextEmbedder, TextUnit, WorkerReport}
import scholarchain.storage.neptune.{CoauthorSource, InMemoryNeptuneBulkLoader, NeptuneLoadPlanner}
import scholarchain.storage.queue.{
  InMemoryMessageQueue,
  MessageQueue,
  OutgoingMessage,
  QueueAttributes,
  ReceivedMessage
}
import scholarchain.storage.rows.{ExportProblem, LoadExportFixture}
import scholarchain.storage.s3.InMemoryObjectStore
import scholarchain.storage.vectors.{
  IndexProvisioning,
  InMemoryVectorStore,
  VectorIndexes,
  VectorMetadata,
  VectorQueryFilters,
  VectorRecord
}

/** Loads the storage test configuration (`storage-config-v1.yaml`) through the `core` loader. */
object ConfigFixture {

  /** Dummy-account queue URLs (123456789012 is the AWS documentation placeholder account). */
  val EmbeddingQueueUrl = "https://sqs.us-east-1.amazonaws.com/123456789012/embedding-work-test"
  val EmbeddingDlqUrl = "https://sqs.us-east-1.amazonaws.com/123456789012/embedding-dlq-test"

  val env: Map[String, String] = Map(
    "SCHOLARCHAIN_ENVIRONMENT" -> "test",
    "SCHOLARCHAIN_AWS_REGION" -> "us-east-1",
    "SCHOLARCHAIN_AWS_ACCOUNT_ID" -> "123456789012",
    "SCHOLARCHAIN_RAW_BUCKET" -> "raw-bucket",
    "SCHOLARCHAIN_CURATED_BUCKET" -> "curated-bucket",
    "SCHOLARCHAIN_GRAPH_BUCKET" -> "graph-bucket",
    "SCHOLARCHAIN_RAG_BUCKET" -> "rag-bucket",
    "SCHOLARCHAIN_REPORTS_BUCKET" -> "reports-bucket",
    "SCHOLARCHAIN_LOGS_BUCKET" -> "logs-bucket",
    "SCHOLARCHAIN_NEPTUNE_ENDPOINT" -> "writer.neptune.test",
    "SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT" -> "reader.neptune.test",
    "SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN" -> "arn:aws:iam::123456789012:role/configured-loader",
    "SCHOLARCHAIN_VECTOR_BUCKET" -> StorageFixtures.vectorBucket,
    "SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE" -> "t-run-ledger",
    "SCHOLARCHAIN_DDB_ENTITY_LINK_CACHE_TABLE" -> "t-entity-links",
    "SCHOLARCHAIN_DDB_QUERY_SESSION_TABLE" -> "t-query-sessions",
    "SCHOLARCHAIN_DDB_EVIDENCE_BUNDLE_TABLE" -> "t-evidence",
    "SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE" -> "t-artifacts",
    "SCHOLARCHAIN_DDB_RESEARCHER_METRIC_CACHE_TABLE" -> "t-metrics",
    "SCHOLARCHAIN_EMBEDDING_QUEUE_URL" -> ConfigFixture.EmbeddingQueueUrl,
    "SCHOLARCHAIN_EMBEDDING_DLQ_URL" -> ConfigFixture.EmbeddingDlqUrl,
    "SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> "embed-test",
    "SCHOLARCHAIN_SYNTHESIS_MODEL_ID" -> "synth-test",
    "SCHOLARCHAIN_VERIFICATION_MODEL_ID" -> "verify-test"
  )

  lazy val config: ScholarChainConfig = {
    val name = "/scholarchain/storage/storage-config-v1.yaml"
    val in = getClass.getResourceAsStream(name)
    val text =
      try new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
      finally in.close()
    ConfigLoader
      .fromText(text, name, env)
      .flatMap(ScholarChainConfig.from)
      .fold(es => throw new IllegalStateException(es.mkString("; ")), identity)
  }
}

/**
 * Storage composition reads every name and bound from `core` configuration: each assertion uses a
 * distinct value from the fixture so it would fail if the wiring read another key or a constant.
 */
class StorageComponentsSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val cfg = ConfigFixture.config

  private final class Env(config: ScholarChainConfig = cfg) {
    val clock = new FakeClock(5000000L)
    val sleeper = new RecordingSleeper(clock)
    val objects = new InMemoryObjectStore(buckets)
    val dynamo = new InMemoryDynamoStore
    val vectors = new InMemoryVectorStore(Set(vectorBucket))
    val c: StorageComponents = StorageComponents
      .from(config, StoragePorts(objects, dynamo, vectors), clock, sleeper, () => 0.999)
      .fold(e => fail(e), identity)
  }

  test("the configuration fixture parses through the core loader with the test values") {
    assertEquals(cfg.storageRuntime.retry.maxAttempts, 3)
    assertEquals(cfg.s3Vectors.distanceMetric, VectorDistanceMetric.Euclidean)
    assertEquals(cfg.neptune.loadParallelism, NeptuneLoadParallelism.High)
  }

  test("retry policy: storageRuntime.retry bounds attempts and delays") {
    val env = new Env
    env.dynamo.injectFailures(Vector.fill(10)(StorageError.Throttled("slow")): _*)
    assert(
      env.c.runLedger.getManifest(GraphRun).left.exists(_.isInstanceOf[StorageError.Throttled])
    )
    assertEquals(env.dynamo.callCount, 3)
    // ceilings 20 and 40 ms (base 20, cap 80), times jitter 0.999.
    assertEquals(env.sleeper.slept.toVector, Vector(19L, 39L))
    // The object store is wrapped with the same policy.
    // Three transient failures exhaust the three configured attempts; two are absorbed.
    val key = scholarchain.storage.s3.S3Location("raw-bucket", "k")
    env.objects.injectFailures(Vector.fill(3)(StorageError.Transient("reset")): _*)
    assert(env.c.objects.head(key).left.exists(_.isInstanceOf[StorageError.Transient]))
    env.objects.injectFailures(Vector.fill(2)(StorageError.Transient("reset")): _*)
    assertEquals(env.c.objects.head(key), Right(None))
  }

  test("QuerySession TTL comes from dynamodb.querySessionTtlSeconds; tables from dynamodb.tables") {
    val env = new Env
    val plan = QueryPlan(
      QueryPlan.SchemaVersion,
      "qry-config-1",
      "planner-v1",
      ContentHash.ofText("who?"),
      None,
      None,
      Vector(QueryOperation.DirectCoauthors),
      Some(Window),
      Vector.empty,
      Vector(r(0)),
      Vector.empty,
      Vector.empty,
      Vector.empty,
      None,
      10,
      5,
      2
    )
    assert(env.c.querySessions.putPlan(plan).isRight)
    val item = env.dynamo.items(LogicalTable.QuerySession).head
    assertEquals(
      Item.long(item, "expiresAt").zip(Item.long(item, "createdAt")).map { case (e, c) => e - c },
      Some(7200L)
    )
    val names = DynamoTableNames.from(cfg.dynamodb)
    assertEquals(
      LogicalTable.pipelineTables.map(t => names.physical(t).toOption.get),
      Vector(
        "t-run-ledger",
        "t-entity-links",
        "t-query-sessions",
        "t-evidence",
        "t-artifacts",
        "t-metrics"
      )
    )
  }

  private def record(i: Int): VectorRecord = {
    val hash = ContentHash.ofText(s"config text $i")
    VectorRecord(
      ChunkId.of(r(i % 5), SummaryVersion, "researcher-profile", None, hash).toOption.get,
      Vector(1f, i.toFloat, 0.5f, 0.25f),
      VectorMetadata(
        r(i % 5),
        "researcher-profile",
        Some(Window),
        Vector("dblp"),
        "embed-v1",
        hash,
        GraphRun,
        Vector(r(i % 5)),
        Vector.empty,
        Vector.empty,
        None,
        SummaryVersion,
        MetricVersion,
        s"s3://rag-bucket/semantic-context/researcher-profile-v1/$i.json"
      )
    )
  }

  test("vectors: catalog dimension and metric, bucket, batch size and topK come from s3Vectors") {
    val env = new Env
    val specs = env.c.vectorCatalog.indexes
    assertEquals(specs.size, 5)
    assert(specs.forall(s => s.dimension == 4 && s.distance == VectorDistanceMetric.Euclidean))
    val spec = env.c.vectorCatalog.indexFor("researcher-profile").get
    assert(VectorIndexes.ensure(
      env.vectors,
      vectorBucket,
      spec,
      IndexProvisioning.CreateIfMissing
    ).isRight)
    val report = env.c.vectorWriter(spec, new CollectingRejectSink)
      .write((0 until 15).toVector.map(record))
      .fold(e => fail(e.toString), identity)
    assertEquals(report.written, 15)
    assertEquals(env.vectors.putRequestCount, 3, "putBatchSize 7: batches of 7, 7, 1")
    val q = record(1).data
    assert(env.c.vectorReader.query(spec, q, 10, VectorQueryFilters.none).isLeft, "maxTopK 9")
    assertEquals(
      env.c.vectorReader.query(spec, q, 9, VectorQueryFilters.none).map(_._1.size),
      Right(9)
    )
  }

  private val QueueUrl = ConfigFixture.EmbeddingQueueUrl
  private val DlqUrl = ConfigFixture.EmbeddingDlqUrl

  /**
   * Records the arguments of every send and receive; each receive can advance the fake clock (to
   * drive the worker's wall-time bound deterministically).
   */
  private final class RecordingQueue(
      underlying: InMemoryMessageQueue,
      clock: FakeClock,
      receiveAdvanceMs: Long = 0L
  ) extends MessageQueue {
    val sends = scala.collection.mutable.ArrayBuffer.empty[(String, Int)]
    val receives = scala.collection.mutable.ArrayBuffer.empty[(String, Int, Int, Int)]
    def sendBatch(
        queueUrl: String,
        messages: Vector[OutgoingMessage]
    ): Either[StorageError, scholarchain.storage.queue.SendOutcome] = {
      synchronized { sends += (queueUrl -> messages.size) }
      underlying.sendBatch(queueUrl, messages)
    }
    def receive(
        queueUrl: String,
        maxMessages: Int,
        waitTimeSeconds: Int,
        visibilityTimeoutSeconds: Int
    ): Either[StorageError, Vector[ReceivedMessage]] = {
      synchronized {
        receives += ((queueUrl, maxMessages, waitTimeSeconds, visibilityTimeoutSeconds))
      }
      val r = underlying.receive(queueUrl, maxMessages, waitTimeSeconds, visibilityTimeoutSeconds)
      clock.now += receiveAdvanceMs
      r
    }
    def deleteBatch(
        queueUrl: String,
        entries: Vector[(String, String)]
    ): Either[StorageError, scholarchain.storage.queue.DeleteOutcome] =
      underlying.deleteBatch(queueUrl, entries)
    def attributes(queueUrl: String): Either[StorageError, QueueAttributes] =
      underlying.attributes(queueUrl)
  }

  /** The two queues as Terraform would create them, with the given redrive count. */
  private def provisionedQueues(env: Env, maxReceives: Int): InMemoryMessageQueue = {
    val q = new InMemoryMessageQueue(env.clock)
    q.createQueue(DlqUrl, 45, 1209600, 1048576, None)
    q.createQueue(QueueUrl, 45, 345600, 1048576, Some(DlqUrl -> maxReceives))
    q
  }

  private def ensureIndexes(env: Env): Unit =
    env.c.vectorCatalog.indexes.foreach(s =>
      VectorIndexes.ensure(env.vectors, vectorBucket, s, IndexProvisioning.CreateIfMissing)
    )

  private def profileUnits(n: Int): Vector[TextUnit] = (0 until n).toVector.map(i =>
    TextUnit.of(
      r(i % 6),
      "researcher-profile",
      "cfg-template-v1",
      MetricVersion,
      None,
      s"Configured profile $i.",
      Vector(r(i % 6)),
      Some(Window),
      None,
      prov("rag.render", "cfg-template-v1", Vector(r(i % 6)))
    ).fold(e => fail(e.mkString), identity)
  )

  private val hashEmbedder: TextEmbedder =
    TextEmbedder.of("embed-test", 4)(in => Right(EmbeddingFixtures.hashVector(in.text, 4)))

  private def runWorker(env: Env, q: MessageQueue, embedder: TextEmbedder): WorkerReport =
    env.c.embeddingWorker(q, new CollectingRejectSink).run(embedder)
      .fold(e => fail(e.toString), identity)

  test("embedding bounds: each embeddingQueue and embeddingWorker key reaches its own bound") {
    val b = new Env().c.embeddingQueueBounds
    assertEquals(
      (
        b.queueUrl,
        b.deadLetterQueueUrl,
        b.maxReceiveCount,
        b.visibilityTimeoutSeconds,
        b.receiveWaitTimeSeconds,
        b.receiveBatchSize,
        b.maxEnqueuePerRun
      ),
      (QueueUrl, DlqUrl, 11, 45, 1, 5, 33)
    )
    val w = new Env().c.embeddingWorkerBounds
    assertEquals((w.maxMessages, w.maxDurationMs, w.concurrency), (31, 123000L, 13))
  }

  test(
    "embedding queue from config: URLs and maxReceiveCount verified, maxEnqueuePerRun, receive " +
      "batch, wait and visibility, worker maxMessages"
  ) {
    val env = new Env
    ensureIndexes(env)
    // embeddingQueue.deadLetterQueueUrl and maxReceiveCount 11: verification accepts only a redrive
    // policy naming that DLQ after 11 receives.
    assertEquals(env.c.verifyEmbeddingQueue(provisionedQueues(env, 11)), Right(()))
    assert(env.c.verifyEmbeddingQueue(provisionedQueues(env, 3)).left.exists(
      _.isInstanceOf[StorageError.Conflict]
    ))
    // The worker runs the same verification before its first receive: on the mismatching queues
    // it refuses to start and receives nothing.
    val mismatched = new RecordingQueue(provisionedQueues(env, 3), env.clock)
    assert(env.c.embeddingWorker(
      mismatched,
      new CollectingRejectSink
    ).run(hashEmbedder).left.exists(
      _.isInstanceOf[StorageError.Conflict]
    ))
    assertEquals(mismatched.receives.size, 0)
    val inner = provisionedQueues(env, 11)
    val q = new RecordingQueue(inner, env.clock)
    val sink = new CollectingRejectSink
    // embeddingQueue.maxEnqueuePerRun 33: a call of 34 is refused whole, a call of 33 is accepted.
    assert(env.c.embeddingEnqueuer(q, sink).enqueue(GraphRun, "embed-test", profileUnits(34))
      .left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    assertEquals(q.sends.size, 0)
    val enq = env.c.embeddingEnqueuer(q, sink).enqueue(GraphRun, "embed-test", profileUnits(33))
      .fold(e => fail(e.toString), identity)
    assertEquals(enq.enqueued, 33)
    // embeddingQueue.queueUrl: every message went to the configured queue.
    assertEquals(q.sends.map(_._1).distinct.toVector, Vector(QueueUrl))
    assertEquals(inner.contents(QueueUrl).size, 33)
    // Catalog dimension 4 from s3Vectors.dimension: an 8-dimension embedder is refused up front.
    val wrongDim = TextEmbedder.of("embed-test", 8)(_ => Right(Vector.fill(8)(1f)))
    assert(env.c.embeddingWorker(q, sink).run(wrongDim).isLeft)
    assertEquals(q.receives.size, 0)
    // embeddingWorker.maxMessages 31 with receiveBatchSize 5: six receives of 5 and one of 1.
    val rep = runWorker(env, q, hashEmbedder)
    assertEquals((rep.received, rep.receiveRequests, rep.stoppedBy), (31, 7, "max-messages"))
    assertEquals(rep.written, 31)
    // Every receive used the configured queue URL, batch size, wait time 1 and visibility 45.
    assertEquals(
      q.receives.toVector,
      Vector.fill(6)((QueueUrl, 5, 1, 45)) :+ ((QueueUrl, 1, 1, 45))
    )
    assertEquals(inner.contents(QueueUrl).size, 2)
    // putBatchSize 7 from s3Vectors.putBatchSize: each receive batch of at most 5 is one put.
    assertEquals(env.vectors.putRequestCount, 7)
    // Text in the configured rag bucket; vectors in the configured vector bucket.
    assertEquals(env.objects.size, 33)
    val units = profileUnits(33)
    val res = env.c.semanticRetrieval.search(
      env.c.vectorCatalog.indexFor("researcher-profile").get,
      EmbeddingFixtures.hashVector(units(2).text, 4),
      9,
      VectorQueryFilters.none
    ).fold(e => fail(e.toString), identity)
    assertEquals(res.hits.head.document.text, units(2).text)
    assert(res.hits.head.metadata.textRef.startsWith("s3://rag-bucket/semantic-context/"))
    assertEquals(env.c.embeddingLedger.summary(GraphRun, 100).map(_.doneTotal), Right(31))
    // The model binding is recorded in the configured ArtifactRegistry.
    assert(env.c.artifacts.get(
      "vector-index-binding/researcher-profile-v1",
      vectorBucket
    ).exists(_.isDefined))
  }

  test("embedding worker from config: maxDurationMs stops receiving at 123000 ms") {
    val env = new Env
    ensureIndexes(env)
    val inner = provisionedQueues(env, 11)
    // Each receive advances the fake clock by 41 s: receives at 0, 41 and 82 s; at 123 s the
    // configured wall-time bound (embeddingWorker.maxDurationMs 123000) stops the session.
    val q = new RecordingQueue(inner, env.clock, receiveAdvanceMs = 41000L)
    assertEquals(
      env.c.embeddingEnqueuer(q, new CollectingRejectSink)
        .enqueue(GraphRun, "embed-test", profileUnits(20)).map(_.enqueued),
      Right(20)
    )
    val rep = runWorker(env, q, hashEmbedder)
    assertEquals((rep.receiveRequests, rep.received, rep.stoppedBy), (3, 15, "max-duration"))
    assertEquals(inner.contents(QueueUrl).size, 5)
  }

  test("embedding worker from config: embeddingWorker.concurrency bounds parallel embed calls") {
    // Five messages arrive in one receive (receiveBatchSize 5). The probe makes the embed calls
    // meet in generations of `bound` at a barrier: every generation passes only if `bound` calls
    // are in flight together (the bound is reached), and at most `bound` pool threads ever run a
    // call (it is never exceeded). No sleeps and no timing assumption in a passing run.
    def probeWith(config: ScholarChainConfig, bound: Int): EmbeddingFixtures.RendezvousEmbedder = {
      val env = new Env(config)
      ensureIndexes(env)
      val q = new RecordingQueue(provisionedQueues(env, 11), env.clock)
      assertEquals(
        env.c.embeddingEnqueuer(q, new CollectingRejectSink)
          .enqueue(GraphRun, "embed-test", profileUnits(5)).map(_.enqueued),
        Right(5)
      )
      val probe = new EmbeddingFixtures.RendezvousEmbedder("embed-test", 4, bound, total = 5)
      assertEquals(runWorker(env, q, probe.embedder).written, 5)
      assertEquals(probe.calls, 5)
      assertEquals(probe.failures.get(), 0, s"bound $bound was not reached")
      probe
    }
    // concurrency 2 from the configuration: generations of 2, 2 and 1. With concurrency 2 the
    // visibility rule (core checkVisibilityTimeout) needs visibilityTimeoutSeconds >= 88.
    val two = probeWith(
      cfg.copy(
        embeddingWorker = cfg.embeddingWorker.copy(concurrency = 2),
        embeddingQueue = cfg.embeddingQueue.copy(visibilityTimeoutSeconds = 88)
      ),
      bound = 2
    )
    assertEquals((two.peak.get(), two.threads.size), (2, 2))
    // The fixture's concurrency 13 exceeds receiveBatchSize 5, so one batch runs all 5 at once.
    val five = probeWith(cfg, bound = 5)
    assertEquals((five.peak.get(), five.threads.size), (5, 5))
  }

  test("the visibility-timeout rule of core is re-applied to configurations built in code") {
    val ports = () =>
      StoragePorts(
        new InMemoryObjectStore(buckets),
        new InMemoryDynamoStore,
        new InMemoryVectorStore(Set(vectorBucket))
      )
    val q = cfg.embeddingQueue
    val w = cfg.embeddingWorker
    def built(c: ScholarChainConfig) = StorageComponents.system(c, ports())
    // The fixture: batch 5, concurrency 13 (one round), 3 attempts of 9700 ms plus 2 delays of
    // 80 ms: worst case 29260 ms, so the minimum is 30 s (the fixture has 45).
    assert(built(cfg.copy(embeddingQueue = q.copy(visibilityTimeoutSeconds = 30))).isRight)
    val short = built(cfg.copy(embeddingQueue = q.copy(visibilityTimeoutSeconds = 29)))
    assert(
      short.left.exists(e =>
        e.contains("embeddingQueue.visibilityTimeoutSeconds") && e.contains("29260 ms")
      ),
      short.map(_ => "built").toString
    )
    // Concurrency 2 means 3 rounds (87780 ms): 45 s is refused, 88 s accepted.
    val slower = cfg.copy(embeddingWorker = w.copy(concurrency = 2))
    assert(built(slower).left.exists(_.contains("minimum visibilityTimeoutSeconds is 88")))
    assert(built(slower.copy(embeddingQueue = q.copy(visibilityTimeoutSeconds = 88))).isRight)
    // The SQS port refuses the same configuration before building a client.
    val anon = software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider.create()
    assert(AwsStorage.messageQueue(slower, anon).left.exists(
      _.contains("embeddingQueue.visibilityTimeoutSeconds")
    ))
  }

  test("an invalid embeddingQueue or embeddingWorker configuration is refused, naming the key") {
    val ports = () =>
      StoragePorts(
        new InMemoryObjectStore(buckets),
        new InMemoryDynamoStore,
        new InMemoryVectorStore(Set(vectorBucket))
      )
    val q = cfg.embeddingQueue
    val w = cfg.embeddingWorker
    Vector(
      cfg.copy(embeddingQueue = q.copy(queueUrl = "https://example.org/q")) ->
        "embeddingQueue.queueUrl",
      cfg.copy(embeddingQueue = q.copy(deadLetterQueueUrl = q.queueUrl)) ->
        "embeddingQueue.deadLetterQueueUrl",
      cfg.copy(embeddingQueue = q.copy(maxReceiveCount = 0)) -> "embeddingQueue.maxReceiveCount",
      cfg.copy(embeddingQueue = q.copy(visibilityTimeoutSeconds = 43201)) ->
        "embeddingQueue.visibilityTimeoutSeconds",
      // 5 s is inside 0..20 but not below apiCallAttemptTimeoutMs 4900: the long-poll rule.
      cfg.copy(embeddingQueue = q.copy(receiveWaitTimeSeconds = 5)) ->
        "embeddingQueue.receiveWaitTimeSeconds",
      cfg.copy(embeddingQueue = q.copy(receiveBatchSize = 11)) -> "embeddingQueue.receiveBatchSize",
      cfg.copy(embeddingQueue = q.copy(maxEnqueuePerRun = 0)) -> "embeddingQueue.maxEnqueuePerRun",
      cfg.copy(embeddingWorker = w.copy(maxMessages = 0)) -> "embeddingWorker.maxMessages",
      cfg.copy(embeddingWorker = w.copy(maxDurationMs = 0L)) -> "embeddingWorker.maxDurationMs",
      cfg.copy(embeddingWorker = w.copy(concurrency = 65)) -> "embeddingWorker.concurrency"
    ).foreach { case (bad, key) =>
      val built = StorageComponents.system(bad, ports())
      assert(built.left.exists(_.contains(key)), s"$key -> ${built.map(_ => "built")}")
    }
    // The SQS port is built from the same section, offline, and refuses what the bounds refuse.
    val anon = software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider.create()
    val (_, clients) = AwsStorage.messageQueue(cfg, anon).fold(e => fail(e), identity)
    try assertEquals(clients.size, 1)
    finally clients.close()
    val longPoll = cfg.copy(embeddingQueue = q.copy(receiveWaitTimeSeconds = 5))
    assert(
      AwsStorage.messageQueue(longPoll, anon).left.exists(
        _.contains("embeddingQueue.receiveWaitTimeSeconds")
      )
    )
  }

  test(
    "graph bounds from retrieval and neptune; bulk loader role, Region and parallelism from config"
  ) {
    val env = new Env
    assertEquals(
      (env.c.graphBounds.maxLimit, env.c.graphBounds.maxDepth, env.c.graphBounds.timeoutMs),
      (25, 4, 1750)
    )
    val dir =
      env.c.sparkRunDirectory("spark-graph-analytics", GraphRun).fold(e => fail(e), identity)
    assertEquals(dir, sparkRunDir)
    LoadExportFixture.writeS3(env.objects, dir, LoadExportFixture.build().all)
    val ex =
      env.c.openLoadExport(dir, GraphRun, scholarchain.storage.rows.SparkLoadExport.NeptuneDatasets)
        .fold(ps => fail(ps.toString), identity)
    val in =
      env.c.neptunePlanInput(ex, dir, CoauthorSource.CoauthorEdges).fold(e => fail(e), identity)
    assertEquals((in.maxRecords, in.rowsPerFile), (40, 3))
    val plan = NeptuneLoadPlanner.plan(in).fold(e => fail(e), identity)
    assert((plan.nodeFiles ++ plan.relationshipFiles).forall(_.rows <= 3))
    val bulk = new InMemoryNeptuneBulkLoader(64)
    assert(env.c.neptuneLoader(bulk, "config-cluster").execute(plan).isRight)
    val sent = bulk.submitted.head
    assertEquals(
      (sent.iamRoleArn, sent.region, sent.parallelism),
      ("arn:aws:iam::123456789012:role/configured-loader", "us-east-1", NeptuneLoadParallelism.High)
    )
    assert(sent.source.startsWith("s3://graph-bucket/graph/neptune-load/"))
  }

  test("metrics: rankingDepth bounds stored ranks and top-k; loads read the verified export") {
    val env = new Env
    LoadExportFixture.writeS3(env.objects, sparkRunDir, LoadExportFixture.build().all)
    val ex = env.c.openLoadExport(sparkRunDir, GraphRun, Set("researcher-metrics"))
      .fold(ps => fail(ps.toString), identity)
    val report = env.c.loadMetrics(ex).fold(e => fail(e.toString), identity)
    assertEquals(report.metricItemsCreated, 5)
    val top = env.c.metricsReader.topK(
      GraphRun,
      Window,
      MetricVersion,
      CollaborationMetric.PublicationCount,
      2
    )
      .fold(e => fail(e.toString), identity)
    assertEquals(top.map(_.rank), Vector(1, 2))
    assert(env.c.metricsReader.topK(
      GraphRun,
      Window,
      MetricVersion,
      CollaborationMetric.PublicationCount,
      3
    )
      .isLeft)
  }

  test("an export above storageRuntime.load.maxRecords is refused as a whole") {
    val env = new Env(cfg.copy(storageRuntime = cfg.storageRuntime.copy(loadMaxRecords = 10)))
    LoadExportFixture.writeS3(env.objects, sparkRunDir, LoadExportFixture.build().all)
    val r = env.c.openLoadExport(
      sparkRunDir,
      GraphRun,
      scholarchain.storage.rows.SparkLoadExport.NeptuneDatasets
    )
    assertEquals(r.left.toOption.map(_.map(_.code)), Some(Vector(ExportProblem.OverLimit)))
  }

  test("storageRuntime.http reaches the HTTP pool and SDK call timeouts of every AWS client") {
    val anon = software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider.create()
    val spec = AwsStorage.spec(cfg, anon).fold(e => fail(e), identity)
    val h = spec.http
    assertEquals(
      (
        h.maxConnections,
        h.connectionTimeoutMs,
        h.socketTimeoutMs,
        h.connectionAcquisitionTimeoutMs,
        h.connectionTimeToLiveMs,
        h.apiCallTimeoutMs,
        h.apiCallAttemptTimeoutMs
      ),
      (6, 1100, 5300, 1200, 61000L, 9700, 4900)
    )
    assertEquals(spec.region.id(), "us-east-1")
    val s3 = AwsClients.s3(spec)
    try {
      val oc = s3.serviceClientConfiguration().overrideConfiguration()
      assertEquals(oc.apiCallTimeout().toScala, Some(java.time.Duration.ofMillis(9700)))
      assertEquals(oc.apiCallAttemptTimeout().toScala, Some(java.time.Duration.ofMillis(4900)))
    } finally s3.close()
    // The composition builds all three data-port clients from the same configuration, offline.
    val (_, clients) = AwsStorage.ports(cfg, anon, 1024L).fold(e => fail(e), identity)
    try assertEquals(clients.size, 3)
    finally clients.close()
    // A configuration HttpClientBounds would refuse is refused by the composition, not clamped.
    val tooLong =
      cfg.storageRuntime.http.copy(apiCallTimeoutMs = HttpClientBounds.MaxApiCallTimeoutMs + 1)
    assert(
      AwsStorage.spec(cfg.copy(storageRuntime = cfg.storageRuntime.copy(http = tooLong)), anon)
        .left.exists(_.startsWith("storageRuntime.http"))
    )
  }

  test("invalid configured bounds are refused when the components are built") {
    val badCatalog =
      cfg.copy(s3Vectors = cfg.s3Vectors.copy(indexes = Map("x" -> "researcher-profile-v1")))
    assert(StorageComponents.system(
      badCatalog,
      StoragePorts(
        new InMemoryObjectStore(buckets),
        new InMemoryDynamoStore,
        new InMemoryVectorStore(Set(vectorBucket))
      )
    ).isLeft)
  }

  // ---- Phase 9 runtime ports -------------------------------------------------------------------

  private val erRun = "run-" + scholarchain.core.ids.Hashing.sha256Hex("er".getBytes("UTF-8"))

  private def erRows(policy: String, n: Int): (Vector[ujson.Value], Vector[ujson.Value]) = {
    import scholarchain.core.json.CoreJson
    import scholarchain.core.model.{
      CanonicalResearcher,
      MatchDecision,
      MatchEntityKind,
      MatchOutcome,
      Provenance
    }
    val rows = (0 until n).toVector.map { i =>
      val mention = s"mention:dblp:conf/test/p$i#1"
      val rid = s"sc-researcher:$policy:" +
        scholarchain.core.ids.Hashing.sha256Hex(s"c$i".getBytes("UTF-8"))
      val prov =
        Provenance.canonical(
          Vector(Dblp),
          Vector(mention),
          erRun,
          "entity-resolution.resolve",
          policy,
          None
        )
      val r = CanonicalResearcher(
        CanonicalResearcher.SchemaVersion,
        rid,
        "Wei Zhang",
        None,
        Vector.empty,
        Vector("Wei Zhang"),
        Vector.empty,
        1L,
        policy,
        prov
      )
      val d = MatchDecision(
        MatchDecision.SchemaVersion,
        MatchEntityKind.Researcher,
        mention,
        rid,
        Map.empty,
        Vector("CLUSTER_ASSIGNMENT"),
        MatchOutcome.Accepted,
        0.99,
        Vector("CLUSTER_MEMBER"),
        policy,
        None,
        None,
        "2026-11-01T00:00:00Z",
        erRun,
        prov
      )
      (ujson.read(CoreJson.encode(r).toOption.get), ujson.read(CoreJson.encode(d).toOption.get))
    }
    (rows.map(_._1), rows.map(_._2))
  }

  test("name index: the configured entityResolution.policyVersion binds reads and loads") {
    val env = new Env
    // The storage test configuration names the implemented ER policy (entity-resolution's
    // MatchPolicy label), and the load is bound to that label, not to a constant here.
    val erPolicy = cfg.entityResolution.policyVersion
    assertEquals(erPolicy, "er-policy-v2")
    val (rs, ds) = erRows(erPolicy, 2)
    val rep = env.c
      .loadResearcherNameIndex(
        erRun,
        source("rs", rs),
        source("ds", ds),
        "s3://curated-bucket/er/",
        None,
        10
      )
      .fold(e => fail(e.toString), identity)
    assertEquals((rep.candidatesCreated, rep.rejects), (2, Vector.empty))
    val idx = env.c.researcherNameIndex(erRun).fold(e => fail(e.toString), identity)
    assertEquals((idx.erPolicyVersion, idx.erRunId), (erPolicy, erRun))
    assertEquals(
      idx.candidatesByName("wei zhang", 5).map(l => (l.candidates.size, l.markers.size)),
      Right((2, 0))
    )
    // Rows of another policy are refused by a load bound to the configured one.
    val (otherRs, otherDs) = erRows("er-policy-v1", 1)
    val other = env.c
      .loadResearcherNameIndex(
        erRun,
        source("rs", otherRs),
        source("ds", otherDs),
        "s3://curated-bucket/er/",
        None,
        10
      )
      .fold(e => fail(e.toString), identity)
    assertEquals(other.candidatesCreated, 0)
    assert(
      other.rejects.nonEmpty && other.rejects.forall(_.codes == Vector("POLICY_MISMATCH")),
      other.rejects
    )
    // A configuration with another policy binds the reader to that policy: nothing of the
    // configured policy shows.
    val v9 = cfg.copy(entityResolution = cfg.entityResolution.copy(policyVersion = "er-v9"))
    val env9 = new Env(v9)
    assertEquals(env9.c.researcherNameIndex(erRun).map(_.erPolicyVersion), Right("er-v9"))
    assert(env.c.researcherNameIndex("run-x").isLeft)
  }

  test("name index loads are bounded by storageRuntime.load.maxRecords and maxIdsPerList") {
    val env = new Env
    assertEquals(cfg.storageRuntime.loadMaxRecords, 40)
    val (rs, ds) = erRows(cfg.entityResolution.policyVersion, 41)
    assert(env.c
      .loadResearcherNameIndex(
        erRun,
        source("rs", rs),
        source("ds", ds),
        "s3://curated-bucket/er/",
        None,
        10
      )
      .left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    val (rs40, ds40) = erRows(cfg.entityResolution.policyVersion, 40)
    assert(env.c
      .loadResearcherNameIndex(
        erRun,
        source("rs", rs40),
        source("ds", ds40),
        "s3://curated-bucket/er/",
        None,
        0
      )
      .left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env.dynamo.writeCount, 0)
  }

  test("query audits are composed on the configured EvidenceBundle table and are immutable") {
    val env = new Env
    assertEquals(env.c.queryAudits.get("qry-none"), Right(None))
    assert(env.c.queryAudits.get("bad").left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(
      DynamoTableNames.from(cfg.dynamodb).physical(LogicalTable.EvidenceBundle),
      Right("t-evidence")
    )
  }
}
