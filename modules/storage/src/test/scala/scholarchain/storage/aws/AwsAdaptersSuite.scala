package scholarchain.storage.aws

import java.io.ByteArrayInputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64

import scala.collection.mutable.{ArrayBuffer, Queue}
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*

import scholarchain.core.config.{NeptuneLoadParallelism, VectorDistanceMetric}
import scholarchain.core.ids.{ChunkId, ContentHash}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.{CollectingRejectSink, StorageError}
import scholarchain.storage.dynamodb.{
  ArtifactRecord,
  ArtifactRegistryRepository,
  DynamoTableNames,
  EvidenceBundleRepository,
  LogicalTable,
  RunHead,
  RunLedgerRepository,
  RunStatus,
  WriteCondition,
  WriteOutcome
}
import scholarchain.storage.neptune.{
  BulkLoadRequest,
  CypherTemplates,
  GraphQueryBounds,
  GraphReader,
  LoadStatus
}
import scholarchain.storage.s3.{ObjectMetadata, ObjectStore, PutOutcome, S3Location}
import scholarchain.storage.vectors.{
  IndexOutcome,
  IndexProvisioning,
  VectorFilter,
  VectorIndexSpec,
  VectorIndexes,
  VectorMetadata,
  VectorRecord,
  VectorWriter
}
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider
import software.amazon.awssdk.core.ResponseInputStream
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.AbortableInputStream
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model as ddb
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model as nep
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model as s3m
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.s3vectors.model as vec

/**
 * The SDK adapters against stub SDK clients: the generated client interfaces are implemented
 * in-process, so these tests observe the exact requests the adapters send and feed back scripted
 * responses and SDK exceptions. No network, no credentials.
 */
class AwsAdaptersSuite extends munit.FunSuite {
  import StorageFixtures.*

  // ---- DynamoDB --------------------------------------------------------------------------------

  private final class StubDynamo extends DynamoDbClient {
    val puts = ArrayBuffer.empty[ddb.PutItemRequest]
    val gets = ArrayBuffer.empty[ddb.GetItemRequest]
    val queries = ArrayBuffer.empty[ddb.QueryRequest]
    val putFailures = Queue.empty[Throwable]
    var stored: Option[Map[String, ddb.AttributeValue]] = None
    var queryItems: Vector[Map[String, ddb.AttributeValue]] = Vector.empty
    var lastKey: Option[Map[String, ddb.AttributeValue]] = None
    def serviceName(): String = "dynamodb"
    def close(): Unit = ()
    override def putItem(r: ddb.PutItemRequest): ddb.PutItemResponse = {
      puts += r
      if (putFailures.nonEmpty) throw putFailures.dequeue()
      ddb.PutItemResponse.builder().build()
    }
    override def getItem(r: ddb.GetItemRequest): ddb.GetItemResponse = {
      gets += r
      stored.fold(ddb.GetItemResponse.builder().build())(i =>
        ddb.GetItemResponse.builder().item(i.asJava).build()
      )
    }
    override def query(r: ddb.QueryRequest): ddb.QueryResponse = {
      queries += r
      val b = ddb.QueryResponse.builder().items(queryItems.map(_.asJava).asJava)
      lastKey.fold(b)(k => b.lastEvaluatedKey(k.asJava)).build()
    }
  }

  private val tables = DynamoTableNames(
    Map(
      LogicalTable.RunLedger -> "phys-run-ledger",
      LogicalTable.ArtifactRegistry -> "phys-artifacts",
      LogicalTable.EvidenceBundle -> "phys-evidence"
    )
  )

  private val artifact = ArtifactRecord(
    "neptune-graph/test",
    "v1",
    GraphRun,
    "s3://graph-bucket/x",
    ContentHash.ofText("x"),
    "neptune-load-plan-v1",
    "storage.test"
  )

  private def ccf = ddb.ConditionalCheckFailedException.builder().statusCode(400).build()

  test(
    "DynamoDB put-if-absent sends attribute_not_exists on the physical table; replay is Unchanged"
  ) {
    val stub = new StubDynamo
    val repo = new ArtifactRegistryRepository(new AwsDynamoStore(stub, tables), retrier())
    assertEquals(repo.put(artifact), Right(WriteOutcome.Created))
    val req = stub.puts.head
    assertEquals(req.tableName(), "phys-artifacts")
    assertEquals(req.conditionExpression(), "attribute_not_exists(#pk)")
    assertEquals(req.expressionAttributeNames().asScala.toMap, Map("#pk" -> "artifactName"))
    assert(!req.hasExpressionAttributeValues, "no empty value map is sent")
    assertEquals(req.item().get("artifactName").s(), artifact.artifactName)

    // The same record again: the condition fails, the stored hash matches, nothing is overwritten.
    stub.putFailures.enqueue(ccf)
    stub.stored = Some(req.item().asScala.toMap)
    assertEquals(repo.put(artifact), Right(WriteOutcome.Unchanged))
    val get = stub.gets.last
    assertEquals(get.tableName(), "phys-artifacts")
    assertEquals(get.consistentRead(), java.lang.Boolean.TRUE)
    assertEquals(get.key().keySet().asScala.toSet, Set("artifactName", "version"))

    // A different record under the same key is a Conflict; still one stored version.
    stub.putFailures.enqueue(ccf)
    assert(repo.put(artifact.copy(uri = "s3://graph-bucket/y")).left.exists(
      _.isInstanceOf[StorageError.Conflict]
    ))
    assertEquals(stub.puts.size, 3)
  }

  test("DynamoDB throttling is retried by the storage Retrier exactly as against the fake") {
    val stub = new StubDynamo
    stub.putFailures.enqueue(
      ddb.ProvisionedThroughputExceededException.builder().statusCode(400).build(),
      ddb.InternalServerErrorException.builder().statusCode(500).build()
    )
    val repo = new ArtifactRegistryRepository(new AwsDynamoStore(stub, tables), retrier())
    assertEquals(repo.put(artifact), Right(WriteOutcome.Created))
    assertEquals(stub.puts.size, 3)
  }

  test("RunLedger HEAD transition is a version-checked put; a lost race is a condition failure") {
    val stub = new StubDynamo
    val ledger = new RunLedgerRepository(new AwsDynamoStore(stub, tables), retrier())
    val head = RunHead(GraphRun, RunStatus.Pending, 1L)
    assertEquals(
      ledger.transition(head, RunStatus.Running),
      Right(RunHead(GraphRun, RunStatus.Running, 2L))
    )
    val req = stub.puts.head
    assertEquals(req.tableName(), "phys-run-ledger")
    assertEquals(req.conditionExpression(), "#v = :expected")
    assertEquals(req.expressionAttributeNames().asScala.toMap, Map("#v" -> "version"))
    assertEquals(req.expressionAttributeValues().get(":expected").n(), "1")
    assertEquals(req.item().get("version").n(), "2")
    assertEquals(req.item().get("recordKey").s(), "HEAD")
    stub.putFailures.enqueue(ccf)
    assert(ledger.transition(head, RunStatus.Running).left.exists(
      _.isInstanceOf[StorageError.ConditionFailed]
    ))
    // An illegal transition never reaches the service.
    assert(ledger.transition(head, RunStatus.Succeeded).isLeft)
    assertEquals(stub.puts.size, 2)
  }

  test("DynamoDB write discipline and table mapping are enforced before any request") {
    val stub = new StubDynamo
    val store = new AwsDynamoStore(stub, tables)
    val item = Map(
      "artifactName" -> scholarchain.storage.dynamodb.AttrValue.S("a"),
      "version" -> scholarchain.storage.dynamodb.AttrValue.S("v1")
    )
    // ArtifactRegistry is immutable: a version-checked replace is refused locally.
    assert(store.putItem(LogicalTable.ArtifactRegistry, item, WriteCondition.VersionEquals("v", 1))
      .left.exists(_.isInstanceOf[StorageError.Invalid]))
    // A logical table without a configured physical name cannot be addressed.
    assert(store.putItem(
      LogicalTable.QuerySession,
      Map(
        "queryId" -> scholarchain.storage.dynamodb.AttrValue.S("q"),
        "recordKey" -> scholarchain.storage.dynamodb.AttrValue.S("PLAN")
      ),
      WriteCondition.NotExists("queryId")
    ).left.exists(_.isInstanceOf[StorageError.NotFound]))
    assertEquals(stub.puts.size, 0)
  }

  test(
    "DynamoDB queries use the declared key schema: GSI without consistency, prefix with begins_with"
  ) {
    val stub = new StubDynamo
    val store = new AwsDynamoStore(stub, tables)
    stub.queryItems = Vector(Map(
      "bundleId" -> ddb.AttributeValue.fromS("bundle-1"),
      "recordKey" -> ddb.AttributeValue.fromS("HEADER"),
      "queryId" -> ddb.AttributeValue.fromS("q-1")
    ))
    stub.lastKey = Some(Map("bundleId" -> ddb.AttributeValue.fromS("bundle-1")))
    val bundles = new EvidenceBundleRepository(store, retrier())
    assertEquals(bundles.bundlesForQuery("q-1", 5), Right(Vector("bundle-1")))
    val gsi = stub.queries.head
    assertEquals(gsi.tableName(), "phys-evidence")
    assertEquals(gsi.indexName(), "byQuery")
    assertEquals(gsi.consistentRead(), java.lang.Boolean.FALSE)
    assertEquals(gsi.keyConditionExpression(), "#pk = :pk")
    assertEquals(gsi.expressionAttributeNames().asScala.toMap, Map("#pk" -> "queryId"))
    assertEquals(gsi.limit(), Integer.valueOf(5))

    stub.queryItems = Vector.empty
    stub.lastKey = None
    val ledger = new RunLedgerRepository(store, retrier())
    assertEquals(ledger.events(GraphRun, 3), Right(Vector.empty))
    val pre = stub.queries.last
    assertEquals(pre.indexName(), null)
    assertEquals(pre.consistentRead(), java.lang.Boolean.TRUE)
    assertEquals(pre.keyConditionExpression(), "#pk = :pk AND begins_with(#sk, :skp)")
    assertEquals(
      pre.expressionAttributeNames().asScala.toMap,
      Map("#pk" -> "runId", "#sk" -> "recordKey")
    )
    assertEquals(pre.expressionAttributeValues().get(":skp").s(), "EVENT#")
    // An undeclared index is refused locally.
    assert(store.query(
      LogicalTable.EvidenceBundle,
      Some("byNothing"),
      scholarchain.storage.dynamodb.KeyCondition(
        "queryId",
        scholarchain.storage.dynamodb.AttrValue.S("q"),
        None,
        None
      ),
      5,
      None
    ).left.exists(_.isInstanceOf[StorageError.NotFound]))
    assertEquals(stub.queries.size, 2)
  }

  test("DynamoDB attribute codecs round-trip every storage type and refuse unsupported ones") {
    import scholarchain.storage.dynamodb.AttrValue.*
    val item = Map(
      "s" -> S("x"),
      "n" -> N("12"),
      "b" -> Bool(true),
      "l" -> L(Vector(S("a"), N("1"))),
      "m" -> M(Map("k" -> S("v"))),
      "ss" -> SS(Set("a", "b"))
    )
    assertEquals(SdkCodecs.fromItem(SdkCodecs.toItem(item)), Right(item))
    assert(SdkCodecs.fromAttribute(ddb.AttributeValue.fromNul(true)).isLeft)
  }

  // ---- S3 --------------------------------------------------------------------------------------

  private final class StubS3 extends S3Client {
    val puts = ArrayBuffer.empty[(s3m.PutObjectRequest, Array[Byte])]
    val putFailures = Queue.empty[Throwable]
    var headMeta: Option[Map[String, String]] = None
    var getResult: Option[(Array[Byte], Map[String, String], Long)] = None
    var aborted = false
    var listed: Vector[s3m.S3Object] = Vector.empty
    val lists = ArrayBuffer.empty[s3m.ListObjectsV2Request]
    override def listObjectsV2(r: s3m.ListObjectsV2Request): s3m.ListObjectsV2Response = {
      lists += r
      s3m.ListObjectsV2Response.builder().contents(listed.asJava).build()
    }
    def serviceName(): String = "s3"
    def close(): Unit = ()
    override def putObject(r: s3m.PutObjectRequest, body: RequestBody): s3m.PutObjectResponse = {
      val in = body.contentStreamProvider().newStream()
      try puts += (r -> in.readAllBytes())
      finally in.close()
      if (putFailures.nonEmpty) throw putFailures.dequeue()
      s3m.PutObjectResponse.builder().build()
    }
    override def headObject(r: s3m.HeadObjectRequest): s3m.HeadObjectResponse =
      headMeta match {
        case None => throw s3m.NoSuchKeyException.builder().statusCode(404).build()
        case Some(m) =>
          s3m.HeadObjectResponse.builder().metadata(m.asJava).contentType("text/plain").build()
      }
    override def getObject(r: s3m.GetObjectRequest): ResponseInputStream[s3m.GetObjectResponse] =
      getResult match {
        case None => throw s3m.NoSuchKeyException.builder().statusCode(404).build()
        case Some((bytes, meta, length)) =>
          val resp = s3m.GetObjectResponse
            .builder()
            .contentLength(java.lang.Long.valueOf(length))
            .metadata(meta.asJava)
            .contentType("text/plain")
            .build()
          new ResponseInputStream(
            resp,
            AbortableInputStream.create(
              new ByteArrayInputStream(bytes),
              () => { aborted = true }
            )
          )
      }
  }

  private val loc = S3Location("reports-bucket", s"reports/storage-load/run=$GraphRun/x.txt")
  private def metaOf(bytes: Array[Byte]) =
    ObjectMetadata(
      ContentHash.ofBytes(bytes),
      "storage-test-v1",
      GraphRun,
      "text/plain",
      Vector("src")
    )
  private def userMeta(m: ObjectMetadata) = m.headers.toMap

  test("S3 put-if-absent sends If-None-Match and the SHA-256 checksum of the recorded hash") {
    val stub = new StubS3
    val bytes = "hello".getBytes(StandardCharsets.UTF_8)
    val store = new S3ObjectStore(stub, 1024L)
    assertEquals(store.putIfAbsent(loc, bytes, metaOf(bytes)), Right(PutOutcome.Created))
    val (req, sent) = stub.puts.head
    assertEquals(req.ifNoneMatch(), "*")
    assertEquals((req.bucket(), req.key()), (loc.bucket, loc.key))
    assertEquals(sent.toVector, bytes.toVector)
    val expected =
      Base64.getEncoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
    assertEquals(req.checksumSHA256(), expected)
    assertEquals(req.metadata().asScala.toMap, userMeta(metaOf(bytes)))
    // Bytes that do not match the recorded hash never leave the process.
    assert(store.putIfAbsent(loc, "other".getBytes(StandardCharsets.UTF_8), metaOf(bytes)).isLeft)
    assertEquals(stub.puts.size, 1)
  }

  test("S3 412 resolves by the stored hash: same is AlreadyPresent, different is a Conflict") {
    val stub = new StubS3
    val bytes = "hello".getBytes(StandardCharsets.UTF_8)
    val store = ObjectStore.retrying(new S3ObjectStore(stub, 1024L), retrier())
    val precondition =
      s3m.S3Exception.builder().statusCode(412).build()
    stub.putFailures.enqueue(precondition)
    stub.headMeta = Some(userMeta(metaOf(bytes)))
    assertEquals(store.putIfAbsent(loc, bytes, metaOf(bytes)), Right(PutOutcome.AlreadyPresent))
    stub.putFailures.enqueue(precondition)
    stub.headMeta = Some(userMeta(metaOf("older".getBytes(StandardCharsets.UTF_8))))
    assert(store.putIfAbsent(loc, bytes, metaOf(bytes)).left.exists(
      _.isInstanceOf[StorageError.Conflict]
    ))
    // A throttled first attempt is retried; the retry sees 412 and the same hash.
    stub.putFailures.enqueue(
      s3m.S3Exception.builder().statusCode(503).build(),
      precondition
    )
    stub.headMeta = Some(userMeta(metaOf(bytes)))
    assertEquals(store.putIfAbsent(loc, bytes, metaOf(bytes)), Right(PutOutcome.AlreadyPresent))
    // 412 on an object without sc-* provenance (written by another producer): a CONFLICT, as
    // the in-memory fake reports, never an overwrite and never CORRUPT.
    stub.putFailures.enqueue(precondition)
    stub.headMeta = Some(Map.empty)
    assert(store.putIfAbsent(loc, bytes, metaOf(bytes)).left.exists(
      _.isInstanceOf[StorageError.Conflict]
    ))
  }

  test("S3 reads: provenance required for get, size bounded before the body, raw reads allowed") {
    val stub = new StubS3
    val store = new S3ObjectStore(stub, 16L)
    val bytes = "hello".getBytes(StandardCharsets.UTF_8)
    stub.getResult = Some((bytes, userMeta(metaOf(bytes)), bytes.length.toLong))
    assertEquals(ObjectStore.getVerified(store, loc).map(_.text), Right("hello"))
    // A Spark part file has no sc-* metadata: get refuses it, getBytes returns its bytes.
    stub.getResult = Some((bytes, Map.empty, bytes.length.toLong))
    assert(store.get(loc).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    assertEquals(store.getBytes(loc, 16L).map(_.map(_.toVector)), Right(Some(bytes.toVector)))
    // Too large: refused from Content-Length, the stream is aborted, not read.
    stub.getResult = Some((new Array[Byte](32), Map.empty, 32L))
    assert(store.getBytes(loc, 16L).left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    assert(stub.aborted)
    stub.getResult = None
    assertEquals(store.get(loc), Right(None))
    assertEquals(store.head(loc), Right(None))
  }

  test("S3 listObjects keeps the ListObjectsV2 Size, so a zero-byte 'dir/' key is a marker") {
    val stub = new StubS3
    val store = new S3ObjectStore(stub, 16L)
    def obj(k: String, size: java.lang.Long) = s3m.S3Object.builder().key(k).size(size).build()
    stub.listed = Vector(
      obj("run=x/researchers/", 0L),
      obj("run=x/researchers/full/", 3L),
      obj("run=x/researchers/part-00000.jsonl", 12L),
      s3m.S3Object.builder().key("run=x/researchers/nosize/").build()
    )
    val listedObjects = store.listObjects("curated-bucket", "run=x/researchers/", 1000)
      .fold(e => fail(e.toString), identity)
    assertEquals(
      listedObjects.map(o => o.location.key -> o.size),
      Vector(
        "run=x/researchers/" -> Some(0L),
        "run=x/researchers/full/" -> Some(3L),
        "run=x/researchers/part-00000.jsonl" -> Some(12L),
        "run=x/researchers/nosize/" -> None
      )
    )
    val req = stub.lists.head
    assertEquals(
      (req.bucket(), req.prefix(), req.maxKeys().intValue()),
      (
        "curated-bucket",
        "run=x/researchers/",
        1000
      )
    )
    // Only the zero-byte key is a marker; a non-zero or missing size fails closed as data.
    assertEquals(
      listedObjects.filter(_.isDirectoryMarker).map(_.location.key),
      Vector(
        "run=x/researchers/"
      )
    )
    assertEquals(
      store.list("curated-bucket", "run=x/researchers/", 1000).map(_.map(_.key)),
      Right(listedObjects.map(_.location.key))
    )
    assert(store.listObjects("curated-bucket", "p/", 0).isLeft)
  }

  // ---- S3 Vectors ------------------------------------------------------------------------------

  private final class StubVectors extends S3VectorsClient {
    val puts = ArrayBuffer.empty[vec.PutVectorsRequest]
    val queries = ArrayBuffer.empty[vec.QueryVectorsRequest]
    val creates = ArrayBuffer.empty[vec.CreateIndexRequest]
    val putFailures = Queue.empty[Throwable]
    var index: Option[vec.Index] = None
    var bucketExists = true
    var queryHits: Vector[vec.QueryOutputVector] = Vector.empty
    def serviceName(): String = "s3vectors"
    def close(): Unit = ()
    override def getVectorBucket(r: vec.GetVectorBucketRequest): vec.GetVectorBucketResponse =
      if (bucketExists) vec.GetVectorBucketResponse.builder().build()
      else throw vec.NotFoundException.builder().statusCode(404).build()
    override def getIndex(r: vec.GetIndexRequest): vec.GetIndexResponse =
      index match {
        case Some(i) => vec.GetIndexResponse.builder().index(i).build()
        case None => throw vec.NotFoundException.builder().statusCode(404).build()
      }
    override def createIndex(r: vec.CreateIndexRequest): vec.CreateIndexResponse = {
      creates += r
      if (index.isDefined) throw vec.ConflictException.builder().statusCode(409).build()
      vec.CreateIndexResponse.builder().build()
    }
    override def putVectors(r: vec.PutVectorsRequest): vec.PutVectorsResponse = {
      puts += r
      if (putFailures.nonEmpty) throw putFailures.dequeue()
      vec.PutVectorsResponse.builder().build()
    }
    val gets = ArrayBuffer.empty[vec.GetVectorsRequest]
    override def getVectors(r: vec.GetVectorsRequest): vec.GetVectorsResponse = {
      gets += r
      vec.GetVectorsResponse.builder().vectors(java.util.List.of[vec.GetOutputVector]()).build()
    }
    override def queryVectors(r: vec.QueryVectorsRequest): vec.QueryVectorsResponse = {
      queries += r
      vec.QueryVectorsResponse.builder().vectors(queryHits.asJava).build()
    }
  }

  private val spec =
    VectorIndexSpec(
      "researcher-profile-v1",
      4,
      VectorDistanceMetric.Cosine,
      VectorMetadata.NonFilterableKeys
    )

  private def sdkIndex(dimension: Int): vec.Index =
    vec.Index
      .builder()
      .indexName(spec.indexName)
      .dimension(Integer.valueOf(dimension))
      .dataType(vec.DataType.FLOAT32)
      .distanceMetric(vec.DistanceMetric.COSINE)
      .metadataConfiguration(
        vec.MetadataConfiguration.builder().nonFilterableMetadataKeys(
          VectorMetadata.NonFilterableKeys.reverse.asJava
        ).build()
      )
      .build()

  private def record(i: Int): VectorRecord = {
    val hash = ContentHash.ofText(s"text $i")
    VectorRecord(
      ChunkId.of(r(i), SummaryVersion, "researcher-profile", None, hash).toOption.get,
      Vector(1f, i.toFloat + 1f, 0.5f, 0.25f),
      VectorMetadata(
        r(i),
        "researcher-profile",
        Some(Window),
        Vector("dblp"),
        "embed-v1",
        hash,
        GraphRun,
        Vector(r(i)),
        Vector.empty,
        Vector.empty,
        None,
        SummaryVersion,
        MetricVersion,
        s"s3://rag-bucket/semantic-context/researcher-profile-v1/$i.json"
      )
    )
  }

  test(
    "S3 Vectors index describe-or-create: describe-only refuses a missing index, specs compared"
  ) {
    val stub = new StubVectors
    val store = new AwsVectorStore(stub)
    assert(VectorIndexes.ensure(store, vectorBucket, spec, IndexProvisioning.DescribeOnly).left
      .exists(_.isInstanceOf[StorageError.NotFound]))
    assertEquals(stub.creates.size, 0)
    assertEquals(
      VectorIndexes.ensure(store, vectorBucket, spec, IndexProvisioning.CreateIfMissing),
      Right(IndexOutcome.Created)
    )
    val c = stub.creates.head
    assertEquals(
      (
        c.vectorBucketName(),
        c.indexName(),
        c.dimension().intValue(),
        c.dataTypeAsString(),
        c.distanceMetricAsString()
      ),
      (vectorBucket, spec.indexName, 4, "float32", "cosine")
    )
    assertEquals(
      c.metadataConfiguration().nonFilterableMetadataKeys().asScala.toVector,
      VectorMetadata.NonFilterableKeys
    )
    // Existing with the same spec (keys in another order): AlreadyExists, also through createIndex.
    stub.index = Some(sdkIndex(4))
    assertEquals(
      VectorIndexes.ensure(store, vectorBucket, spec, IndexProvisioning.DescribeOnly),
      Right(IndexOutcome.AlreadyExists)
    )
    assertEquals(store.createIndex(vectorBucket, spec), Right(IndexOutcome.AlreadyExists))
    // A different dimension is a Conflict: an index is bound to one embedding model.
    stub.index = Some(sdkIndex(8))
    assert(VectorIndexes.ensure(store, vectorBucket, spec, IndexProvisioning.CreateIfMissing).left
      .exists(_.isInstanceOf[StorageError.Conflict]))
    stub.bucketExists = false
    assert(VectorIndexes.ensure(store, vectorBucket, spec, IndexProvisioning.CreateIfMissing).left
      .exists(_.isInstanceOf[StorageError.NotFound]))
  }

  test("S3 Vectors PutVectors carries compact metadata as a Document; throttling is retried") {
    val stub = new StubVectors
    stub.index = Some(sdkIndex(4))
    stub.putFailures.enqueue(vec.TooManyRequestsException.builder().statusCode(429).build())
    val sink = new CollectingRejectSink
    val writer = new VectorWriter(
      new AwsVectorStore(stub),
      vectorBucket,
      spec,
      retrier(),
      sink,
      10,
      64L * 1024
    )
    val records = (0 until 3).toVector.map(record)
    val report = writer.write(records).fold(e => fail(e.toString), identity)
    assertEquals((report.written, report.rejected, report.putRequests), (3, 0, 2))
    // The writer's existing-key check reads metadata only: no vector data comes back.
    assert(stub.gets.nonEmpty)
    assert(stub.gets.forall(g =>
      g.returnData() == java.lang.Boolean.FALSE && g.returnMetadata() == java.lang.Boolean.TRUE
    ))
    val sent = stub.puts.last.vectors().asScala.toVector
    assertEquals(sent.map(_.key()), records.map(_.key).sorted)
    sent.foreach { v =>
      val original = records.find(_.key == v.key()).get
      assertEquals(SdkCodecs.metadataFromDocument(v.metadata()), Right(original.metadata.wire))
      assertEquals(v.data().float32().asScala.toVector.map(_.floatValue()), original.data)
      assert(!v.metadata().asMap().containsKey("text"))
    }
    // Over the per-request limit or duplicate keys: refused locally.
    val store = new AwsVectorStore(stub)
    val before = stub.puts.size
    assert(store.putVectors(
      vectorBucket,
      spec.indexName,
      Vector.fill(501)(records.head)
    ).left.exists(
      _.isInstanceOf[StorageError.LimitExceeded]
    ))
    assert(store.putVectors(
      vectorBucket,
      spec.indexName,
      Vector(records.head, records.head)
    ).isLeft)
    assertEquals(stub.puts.size, before)
  }

  test("S3 Vectors QueryVectors sends the filter Document and decodes bounded hits") {
    val stub = new StubVectors
    val store = new AwsVectorStore(stub)
    val rec = record(1)
    stub.queryHits = Vector(
      vec.QueryOutputVector.builder().key(rec.key).distance(java.lang.Float.valueOf(0.125f))
        .metadata(SdkCodecs.metadataDocument(rec.metadata.wire)).build()
    )
    val filter = VectorFilter.And(Vector(
      VectorFilter.Eq(
        "documentType",
        scholarchain.storage.vectors.MetaValue.Str("researcher-profile")
      ),
      VectorFilter.Gte("windowStartYear", 2015.0)
    ))
    val hits = store.queryVectors(vectorBucket, spec.indexName, rec.data, 3, Some(filter))
      .fold(e => fail(e.toString), identity)
    assertEquals(hits.map(h => (h.key, h.distance)), Vector(rec.key -> 0.125))
    assertEquals(hits.head.metadata, rec.metadata.wire)
    val q = stub.queries.head
    assertEquals(q.topK(), Integer.valueOf(3))
    assertEquals(q.returnMetadata(), java.lang.Boolean.TRUE)
    assertEquals(SdkCodecs.fromDocument(q.filter()), Right(VectorFilter.toJson(filter)))
    // More hits than topK is a corrupt answer; topK beyond the limit is refused locally.
    assert(store.queryVectors(vectorBucket, spec.indexName, rec.data, 1, None).isRight)
    stub.queryHits = stub.queryHits ++ stub.queryHits
    assert(store.queryVectors(vectorBucket, spec.indexName, rec.data, 1, None).left.exists(
      _.isInstanceOf[StorageError.Corrupt]
    ))
    assert(store.queryVectors(vectorBucket, spec.indexName, rec.data, 101, None).left.exists(
      _.isInstanceOf[StorageError.LimitExceeded]
    ))
    assertEquals(stub.queries.size, 3)
  }

  // ---- Neptune ---------------------------------------------------------------------------------

  private final class StubNeptune extends NeptunedataClient {
    val loads = ArrayBuffer.empty[nep.StartLoaderJobRequest]
    val queries = ArrayBuffer.empty[nep.ExecuteOpenCypherQueryRequest]
    var status: Document = Document.fromNull()
    var results: Document = Document.fromList(java.util.List.of[Document]())
    val queryFailures = Queue.empty[Throwable]
    def serviceName(): String = "neptune-db"
    def close(): Unit = ()
    override def startLoaderJob(r: nep.StartLoaderJobRequest): nep.StartLoaderJobResponse = {
      loads += r
      nep.StartLoaderJobResponse.builder().status("200 OK").payload(
        Map("loadId" -> s"load-${loads.size}").asJava
      ).build()
    }
    val statusRequests = ArrayBuffer.empty[nep.GetLoaderJobStatusRequest]
    override def getLoaderJobStatus(r: nep.GetLoaderJobStatusRequest)
        : nep.GetLoaderJobStatusResponse = {
      statusRequests += r
      nep.GetLoaderJobStatusResponse.builder().status("200 OK").payload(status).build()
    }
    override def executeOpenCypherQuery(
        r: nep.ExecuteOpenCypherQueryRequest
    ): nep.ExecuteOpenCypherQueryResponse = {
      queries += r
      if (queryFailures.nonEmpty) throw queryFailures.dequeue()
      nep.ExecuteOpenCypherQueryResponse.builder().results(results).build()
    }
  }

  test("Neptune bulk loader request maps every field; status payloads map onto LoadStatus") {
    val stub = new StubNeptune
    val loader = new AwsNeptuneBulkLoader(stub)
    val req = BulkLoadRequest(
      "s3://graph-bucket/graph/neptune-load/run=x/plan=y/nodes/",
      neptuneConfig.bulkLoadRoleArn,
      "us-east-1",
      NeptuneLoadParallelism.High,
      Vector("load-0")
    )
    assertEquals(loader.start(req), Right("load-1"))
    val sent = stub.loads.head
    assertEquals(sent.formatAsString(), "opencypher")
    assertEquals(sent.source(), req.source)
    assertEquals(sent.iamRoleArn(), req.iamRoleArn)
    assertEquals(sent.s3BucketRegionAsString(), "us-east-1")
    assertEquals(sent.parallelismAsString(), "HIGH")
    assertEquals(sent.failOnError(), java.lang.Boolean.TRUE)
    assertEquals(sent.updateSingleCardinalityProperties(), java.lang.Boolean.FALSE)
    assertEquals(sent.queueRequest(), java.lang.Boolean.TRUE)
    assertEquals(sent.dependencies().asScala.toVector, Vector("load-0"))
    assert(loader.start(req.copy(iamRoleArn = "nope")).isLeft)
    assertEquals(stub.loads.size, 1)

    def payload(s: String) =
      SdkCodecs.toDocument(ujson.Obj("overallStatus" -> ujson.Obj("status" -> s)))
    stub.status = payload("LOAD_COMPLETED")
    assertEquals(loader.status("load-1"), Right(LoadStatus.Completed))
    stub.status = payload("LOAD_IN_PROGRESS")
    assertEquals(loader.status("load-1"), Right(LoadStatus.InProgress))
    stub.status = payload("LOAD_NOT_STARTED")
    assertEquals(loader.status("load-1"), Right(LoadStatus.InQueue))
    stub.status = payload("LOAD_S3_ACCESS_DENIED_ERROR")
    assertEquals(loader.status("load-1"), Right(LoadStatus.Failed("LOAD_S3_ACCESS_DENIED_ERROR")))
    stub.status = SdkCodecs.toDocument(ujson.Obj("feedCount" -> ujson.Arr()))
    assert(loader.status("load-1").left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test(
    "Neptune loader details: status asks for nothing extra; diagnostics ask details=true, " +
      "errors=true, page 1, a bounded errorsPerPage, and map the documented payload"
  ) {
    val stub = new StubNeptune
    val loader = new AwsNeptuneBulkLoader(stub)
    stub.status = SdkCodecs.toDocument(ujson.Obj(
      "feedCount" -> ujson.Arr(ujson.Obj("LOAD_FAILED" -> 1)),
      "overallStatus" -> ujson.Obj(
        "status" -> "LOAD_CANCELLED_DUE_TO_ERRORS",
        "totalRecords" -> 139941,
        "totalTimeSpent" -> 29,
        "insertErrors" -> 0,
        "parsingErrors" -> 1,
        "datatypeMismatchErrors" -> 0,
        "retryNumber" -> 0
      ),
      "errors" -> ujson.Obj(
        "startIndex" -> 1,
        "endIndex" -> 1,
        "errorLogs" -> ujson.Arr(ujson.Obj(
          "errorCode" -> "PARSING_ERROR",
          "errorMessage" -> "bad field",
          "fileName" ->
            "s3://graph-bucket-123456789012/graph/neptune-load/run=x/plan=y/nodes/Work-00000.csv",
          "recordNum" -> 7
        ))
      )
    ))
    // The polling call stays a plain status read.
    assertEquals(loader.status("load-1"), Right(LoadStatus.Failed("LOAD_CANCELLED_DUE_TO_ERRORS")))
    val plain = stub.statusRequests.last
    assertEquals((plain.details(), plain.errors(), plain.errorsPerPage()), (null, null, null))

    val d = loader.diagnostics("load-1", 10).fold(e => fail(e.toString), identity)
    val req = stub.statusRequests.last
    assertEquals(req.loadId(), "load-1")
    assertEquals(req.details(), java.lang.Boolean.TRUE)
    assertEquals(req.errors(), java.lang.Boolean.TRUE)
    assertEquals(req.page(), Integer.valueOf(1))
    assertEquals(req.errorsPerPage(), Integer.valueOf(10))
    assertEquals(d.status, "LOAD_CANCELLED_DUE_TO_ERRORS")
    assertEquals(
      (d.totalRecords, d.parsingErrors, d.insertErrors),
      (Some(139941L), Some(1L), Some(0L))
    )
    assertEquals(d.errorCodes, Vector("PARSING_ERROR"))
    assertEquals(d.errorLogs.head.file, "nodes/Work-00000.csv")
    assertEquals(d.errorLogs.head.recordNum, Some(7L))
    assert(!d.logLines.mkString.contains("123456789012"))
    // The page size is bounded both ways.
    loader.diagnostics("load-1", 500)
    assertEquals(stub.statusRequests.last.errorsPerPage(), Integer.valueOf(10))
    loader.diagnostics("load-1", 0)
    assertEquals(stub.statusRequests.last.errorsPerPage(), Integer.valueOf(1))
    // A payload without a status is corrupt, not a default.
    stub.status = SdkCodecs.toDocument(ujson.Obj("feedCount" -> ujson.Arr()))
    assert(loader.diagnostics("load-1", 10).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test(
    "openCypher: template text and JSON parameters sent separately, client timeout from bounds"
  ) {
    val stub = new StubNeptune
    val bounds = GraphQueryBounds.of(10, 3, 1500).toOption.get
    val reader = new GraphReader(new AwsCypherExecutor(stub), bounds)
    stub.results = SdkCodecs.toDocument(ujson.Arr(ujson.Obj(
      "coauthorId" -> r(1),
      "edgeId" -> e01.edgeId,
      "jointPublicationCount" -> 2,
      "firstCollaborationYear" -> 2016,
      "lastCollaborationYear" -> 2018,
      "evidenceRef" -> "s3://graph-bucket/x"
    )))
    val hits = reader.directCoauthors(r(0), Window, Policy, 5).fold(e => fail(e.toString), identity)
    assertEquals(hits.map(h => (h.coauthorId, h.jointPublicationCount)), Vector(r(1) -> 2L))
    val q = stub.queries.head
    assertEquals(q.openCypherQuery(), CypherTemplates.DirectCoauthors)
    assert(!q.openCypherQuery().contains(r(0)), "caller values never reach the query text")
    val params = ujson.read(q.parameters())
    assertEquals(params("researcherId").str, r(0))
    assertEquals(params("limit").num.toInt, 5)
    val oc = q.overrideConfiguration().toScala.get
    assertEquals(oc.apiCallTimeout().toScala, Some(Duration.ofMillis(1500)))
    assertEquals(oc.apiCallAttemptTimeout().toScala, Some(Duration.ofMillis(1500)))
    // A server-side time limit is a TIMEOUT and is not retried; the bound is the answer.
    stub.queryFailures.enqueue(nep.TimeLimitExceededException.builder().statusCode(500).build())
    assert(reader.directCoauthors(r(0), Window, Policy, 5).left.exists(
      _.isInstanceOf[StorageError.Timeout]
    ))
    assertEquals(stub.queries.size, 2)
    // A non-list result is corrupt.
    stub.results = Document.fromString("x")
    assert(reader.researcher(r(0)).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  // ---- clients ---------------------------------------------------------------------------------

  private val http = HttpClientBounds.of(8, 2000, 10000, 2000, 60000L, 20000, 10000).toOption.get

  test("clients use the explicit Region and credentials, no SDK retries, and bounded calls") {
    val spec = AwsClientSpec.of("us-east-1", AnonymousCredentialsProvider.create(), http)
      .fold(e => fail(e), identity)
    val clients: Vector[software.amazon.awssdk.awscore.AwsClient] =
      Vector(AwsClients.s3(spec), AwsClients.dynamoDb(spec), AwsClients.s3Vectors(spec))
    try clients.foreach { c =>
        val cfg = c.serviceClientConfiguration()
        assertEquals(cfg.region().id(), "us-east-1")
        val oc = cfg.overrideConfiguration()
        assertEquals(oc.retryStrategy().toScala.map(_.maxAttempts()), Some(1))
        assertEquals(oc.apiCallTimeout().toScala, Some(Duration.ofMillis(20000)))
        assertEquals(oc.apiCallAttemptTimeout().toScala, Some(Duration.ofMillis(10000)))
      }
    finally clients.foreach(_.close())
    val reader =
      AwsClients.neptuneData(spec, "reader.neptune.test", 8182).fold(e => fail(e), identity)
    try
      assertEquals(
        reader.serviceClientConfiguration().endpointOverride().toScala,
        Some(URI.create("https://reader.neptune.test:8182"))
      )
    finally reader.close()
    assert(AwsClients.neptuneData(spec, "bad host", 8182).isLeft)
    assert(AwsClientSpec.of("moon", AnonymousCredentialsProvider.create(), http).isLeft)
    assert(AwsClientSpec.of("us-east-1", null, http).isLeft)
  }

  test("HTTP client bounds are capped and ordered") {
    assert(HttpClientBounds.of(0, 1, 1, 1, 1L, 1, 1).isLeft)
    assert(HttpClientBounds.of(HttpClientBounds.MaxConnectionsCap + 1, 1, 1, 1, 1L, 1, 1).isLeft)
    assert(HttpClientBounds.of(1, HttpClientBounds.MaxConnectTimeoutMs + 1, 1, 1, 1L, 1, 1).isLeft)
    assert(HttpClientBounds.of(1, 1, 1, 1, 1L, HttpClientBounds.MaxApiCallTimeoutMs + 1, 1).isLeft)
    assert(HttpClientBounds.of(1, 1, 1, 1, 1L, 10, 11).isLeft, "attempt timeout above call timeout")
    assert(HttpClientBounds.of(1, 1, 1, 1, 1L, 10, 10).isRight)
  }

  test(
    "core wire values are known to the SDK model (distance metric, loader parallelism, format)"
  ) {
    VectorDistanceMetric.values.foreach(m =>
      assertNotEquals(
        AwsVectorStore.sdkMetric(m),
        vec.DistanceMetric.UNKNOWN_TO_SDK_VERSION,
        m.wire
      )
    )
    NeptuneLoadParallelism.values.foreach(p =>
      assertNotEquals(
        nep.Parallelism.fromValue(p.wire),
        nep.Parallelism.UNKNOWN_TO_SDK_VERSION,
        p.wire
      )
    )
    assertEquals(nep.Format.fromValue("opencypher"), nep.Format.OPENCYPHER)
    assertEquals(vec.DataType.fromValue("float32"), vec.DataType.FLOAT32)
  }
}
