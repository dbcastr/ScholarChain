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
import scholarchain.storage.neptune.{CoauthorSource, InMemoryNeptuneBulkLoader, NeptuneLoadPlanner}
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
      LogicalTable.values.map(t => names.physical(t).toOption.get),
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
}
