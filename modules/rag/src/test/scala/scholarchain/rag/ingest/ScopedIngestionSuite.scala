package scholarchain.rag.ingest

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.ContentHash
import scholarchain.rag.RagFixtures
import scholarchain.rag.embedding.{BedrockEmbedder, FakeBedrock, InvokeModelPort}
import scholarchain.storage.StoragePorts
import scholarchain.storage.common.{Clock, Sleeper, StorageError}
import scholarchain.storage.dynamodb.InMemoryDynamoStore
import scholarchain.storage.loaders.VectorFacets
import scholarchain.storage.s3.{InMemoryObjectStore, ObjectMetadata, S3Location, S3Zone}
import scholarchain.storage.vectors.{
  InMemoryVectorStore, VectorIndexCatalog, VectorMetadata, VectorRecord
}

/**
 * The opt-in integration ingestion is run-scoped (review finding 2): an `it-<scope>` text prefix,
 * the `it-*` index specs, every write recorded before it happens, no DynamoDB item (so never a
 * production `vector-index-binding/<index>` record), and a cleanup that deletes exactly the
 * recorded writes and refuses anything else. All offline, over storage's in-memory fakes.
 */
class ScopedIngestionSuite extends munit.FunSuite {
  private val config = RagFixtures.config
  private val vectorBucket = config.s3Vectors.vectorBucket
  private val textBucket = config.storage.ragBucket
  private val price = EmbeddingCost.TitanV2OnDemandUsEast1PricePer1kTokens
  private val caps = IngestionCaps.of(10000, 600000L, BigDecimal(1), price).toOption.get
  private val production = VectorIndexCatalog.from(config.s3Vectors).toOption.get
  private val itCatalog = IntegrationScope.catalog(production, config.s3Vectors).toOption.get
  private val noSleep = new Sleeper { def sleep(millis: Long): Unit = () }

  /** Fake AWS: every bucket, the production indexes and the Terraform-provisioned it-* indexes. */
  private final class World(withItIndexes: Boolean = true) {
    val objects = new InMemoryObjectStore(
      Set(
        "raw-bucket",
        "curated-bucket",
        "graph-bucket",
        textBucket,
        "reports-bucket",
        "logs-bucket"
      )
    )
    val dynamo = new InMemoryDynamoStore
    val vectors = new InMemoryVectorStore(Set(vectorBucket))
    production.indexes.foreach(s => assert(vectors.createIndex(vectorBucket, s).isRight))
    if (withItIndexes)
      itCatalog.indexes.foreach(s => assert(vectors.createIndex(vectorBucket, s).isRight))
    val ports = StoragePorts(objects, dynamo, vectors)
    val deleteRequests = Vector.newBuilder[S3Location]
    @volatile var itCountsAtCleanup: Map[String, Int] = Map.empty
    val deleter: ObjectDeleter = new ObjectDeleter {
      def deleteObjects(bucket: String, keys: Vector[String]): Either[StorageError, Int] = {
        // Cleanup deletes objects first, so this is the state the session left in the indexes.
        if (itCountsAtCleanup.isEmpty)
          itCountsAtCleanup = itCatalog.indexes.map(s => s.indexName -> count(s.indexName)).toMap
        keys.foreach(k => deleteRequests += S3Location(bucket, k))
        Right(keys.count(k => objects.deleteForTest(S3Location(bucket, k))))
      }
    }
    def count(index: String): Int = vectors.size(vectorBucket, index)
    def textObjects: Vector[S3Location] =
      objects.list(textBucket, S3Zone.SemanticContext.prefix, 1000).toOption.get
  }

  private def scope = IntegrationScope.of("abcd1234ef567890").toOption.get

  private lazy val sampleMeta: VectorMetadata = {
    val u = RagFixtures.prepared()._1.find(_.unit.documentType == "researcher-profile").get.unit
    VectorFacets.metadata(u, RagFixtures.modelVersion.label, s"s3://$textBucket/semantic-context/x")
  }

  private def objectMeta(bytes: Array[Byte]) =
    ObjectMetadata(
      ContentHash.ofBytes(bytes),
      "test-object-v1",
      RagFixtures.run.runId,
      "application/json",
      Vector("c")
    )

  private def embedderOver(port: InvokeModelPort) =
    new BedrockEmbedder(port, RagFixtures.modelVersion)

  private def runIn(
      w: World,
      port: InvokeModelPort = new FakeBedrock(256),
      samples: Vector[String] =
        Vector("quantum error correction", "protein structure")
  ) =
    BoundedIngestion.runScoped(
      config,
      w.ports,
      embedderOver(port),
      Clock.system,
      noSleep,
      () => 0.5,
      scope,
      caps,
      samples,
      w.deleter
    )(_ => Right((RagFixtures.run, RagFixtures.records)))

  test(
    "integration scope: it-<token> text prefix and it-* index specs with the configured dimension"
  ) {
    assert(IntegrationScope.of("short").isLeft)
    assert(IntegrationScope.of("UPPERCASE12").isLeft)
    assert(IntegrationScope.of("abc/../x1234").isLeft)
    assertEquals(scope.scope, "it-abcd1234ef567890")
    assertEquals(scope.textPrefix, "semantic-context/it-abcd1234ef567890/")
    assert(IntegrationScope.random().scope.matches("it-[0-9a-f]{16}"))
    assertEquals(
      itCatalog.indexes.map(_.indexName),
      Vector(
        "it-collaboration-community-v1",
        "it-collaboration-path-v1",
        "it-paper-abstract-v1",
        "it-researcher-profile-v1",
        "it-topic-institution-summary-v1"
      )
    )
    itCatalog.indexes.foreach { s =>
      assertEquals(s.dimension, config.s3Vectors.dimension)
      assertEquals(s.distance, config.s3Vectors.distanceMetric)
      assertEquals(s.nonFilterableKeys, VectorMetadata.NonFilterableKeys)
    }
    assertEquals(itCatalog.byDocumentType.keySet, production.byDocumentType.keySet)
    assertEquals(
      scope.locate(textBucket)("it-researcher-profile-v1", "run-x", "chunk-y"),
      Right(S3Location(
        textBucket,
        "semantic-context/it-abcd1234ef567890/it-researcher-profile-v1/run=run-x/chunk-y.json"
      ))
    )
    assert(scope.locate(textBucket)("researcher-profile-v1", "run-x", "chunk-y").isLeft)
  }

  test(
    "scoped run: texts only under the scope, vectors only in it-*, no DynamoDB item, exact cleanup"
  ) {
    val w = new World()
    // A production document that must stay untouched.
    val prodDoc = S3Location(textBucket, "semantic-context/researcher-profile-v1/run=r/c.json")
    w.objects.putForeignForTest(prodDoc, "production".getBytes(StandardCharsets.UTF_8))
    val result = runIn(w).fold(e => fail(e), identity)
    val ingestion = result.outcome.fold(e => fail(e), identity)

    assertEquals(ingestion.report.written, 40)
    assertEquals(ingestion.report.rejected, Vector.empty)
    assertEquals(ingestion.rejectsPersisted, false)
    assertEquals(ingestion.queryLatencies.size, 2 * 5)
    assert(ingestion.queryLatencies.forall(l => l.indexName.startsWith("it-")))
    assert(ingestion.queryLatencies.forall(l => l.hits >= 1 && l.unresolved == 0))
    // What the session left before cleanup: the fixture counts, in the it-* indexes only.
    assertEquals(
      w.itCountsAtCleanup,
      Map(
        "it-researcher-profile-v1" -> 8,
        "it-collaboration-community-v1" -> 4,
        "it-collaboration-path-v1" -> 2,
        "it-paper-abstract-v1" -> 14,
        "it-topic-institution-summary-v1" -> 12
      )
    )
    production.indexes.foreach(s => assertEquals(w.count(s.indexName), 0, s.indexName))
    // No DynamoDB write at all: bindings and ledger records were run-local.
    assertEquals(w.dynamo.writeCount, 0)
    assertEquals(w.dynamo.callCount, 0)
    // Every recorded object was a text under the scope prefix, and exactly those were deleted.
    assertEquals((result.objectsRecorded, result.vectorsRecorded), (40, 40))
    assertEquals(result.cleanup, CleanupReport(40, 40, Vector.empty))
    val deleted = w.deleteRequests.result()
    assertEquals(deleted.size, 40)
    assert(deleted.forall(l => l.bucket == textBucket && l.key.startsWith(scope.textPrefix)))
    assertEquals(w.textObjects, Vector(prodDoc))
    itCatalog.indexes.foreach(s => assertEquals(w.count(s.indexName), 0, s.indexName))
    assertEquals(
      w.objects.list("reports-bucket", S3Zone.Reports.prefix, 100).toOption.get,
      Vector.empty
    )
  }

  test("a missing it-* index refuses the run before anything is written") {
    val w = new World(withItIndexes = false)
    val r = runIn(w)
    assert(r.left.exists(_.contains("it-collaboration-community-v1")), r)
    assert(r.left.exists(_.contains("Terraform")), r)
    assertEquals(w.objects.writeCount, 0)
    assertEquals(w.vectors.vectorWriteCount, 0)
    assertEquals(w.dynamo.writeCount, 0)
  }

  test("cleanup runs when the session fails after writing") {
    val w = new World()
    val fake = new FakeBedrock(256)
    val failing = new InvokeModelPort {
      def invoke(modelId: String, body: Array[Byte]): Array[Byte] =
        if (new String(body, StandardCharsets.UTF_8).contains("boom query"))
          throw new IllegalStateException("query failure")
        else fake.invoke(modelId, body)
    }
    val result = runIn(w, failing, Vector("boom query")).fold(e => fail(e), identity)
    assert(result.outcome.isLeft, result.outcome)
    assertEquals((result.objectsRecorded, result.vectorsRecorded), (40, 40))
    assertEquals(result.cleanup, CleanupReport(40, 40, Vector.empty))
    assertEquals(w.textObjects, Vector.empty)
    itCatalog.indexes.foreach(s => assertEquals(w.count(s.indexName), 0, s.indexName))
  }

  test("guarded ports refuse writes outside the scope, index creation and deletes") {
    val w = new World()
    val writes = new ScopedWrites(scope, textBucket, vectorBucket, 2, 2)
    val objs = new ScopedObjectStore(w.objects, writes)
    val vecs = new ScopedVectorStore(w.vectors, writes)
    val bytes = "{}".getBytes(StandardCharsets.UTF_8)
    val meta = objectMeta(bytes)
    val outside = Vector(
      S3Location(textBucket, "semantic-context/researcher-profile-v1/run=r/c.json"),
      S3Location(textBucket, "semantic-context/it-otherscope99/x/c.json"),
      S3Location(textBucket, s"${scope.textPrefix}../researcher-profile-v1/c.json"),
      S3Location(textBucket, s"${scope.textPrefix}a//c.json"),
      S3Location("reports-bucket", s"${scope.textPrefix}c.json")
    )
    outside.foreach { l =>
      assert(objs.putIfAbsent(l, bytes, meta).left.exists(_.isInstanceOf[StorageError.Invalid]), l)
    }
    assertEquals(writes.objects, Vector.empty)
    assertEquals(w.objects.writeCount, 0)
    val rec = VectorRecord("k1", Vector.fill(256)(0.1f), sampleMeta)
    assert(vecs.putVectors(vectorBucket, "researcher-profile-v1", Vector(rec)).isLeft)
    assert(vecs.putVectors("other-bucket", "it-researcher-profile-v1", Vector(rec)).isLeft)
    assert(vecs.createIndex(vectorBucket, itCatalog.indexes.head).isLeft)
    assert(vecs.deleteVectors(vectorBucket, "it-researcher-profile-v1", Vector("k1")).isLeft)
    assertEquals(writes.vectors, Vector.empty)
    assertEquals(w.vectors.vectorWriteCount, 0)
    // Bounds: a third object or vector is refused before the write.
    val inside = (1 to 3).map(i => S3Location(textBucket, s"${scope.textPrefix}x/c$i.json"))
    assert(objs.putIfAbsent(inside(0), bytes, meta).isRight)
    assert(objs.putIfAbsent(inside(1), bytes, meta).isRight)
    assert(objs.putIfAbsent(inside(2), bytes, meta).left.exists(_.message.contains("bound")))
    assertEquals(writes.objects, inside.take(2).toVector)
    assert(writes.recordVectors(vectorBucket, "it-x-v1", Vector("a", "b", "c")).isLeft)
    assertEquals(writes.vectors, Vector.empty)
  }

  test("scoped cleanup refuses unrecorded keys, keys outside the scope and non-it indexes") {
    val w = new World()
    val writes = new ScopedWrites(scope, textBucket, vectorBucket, 10, 10)
    val mine = S3Location(textBucket, s"${scope.textPrefix}x/c.json")
    val prod = S3Location(textBucket, "semantic-context/researcher-profile-v1/run=r/c.json")
    val bytes = Array[Byte](1)
    Vector(mine, prod).foreach(l =>
      assert(w.objects.putIfAbsent(l, bytes, objectMeta(bytes)).isRight)
    )
    assert(writes.recordObject(mine).isRight)
    assert(writes.recordObject(prod).isLeft, "a production key is never recorded")
    // Unrecorded (the production document): refused, nothing deleted.
    val refusedObj = ScopedCleanup.deleteObjects(
      writes,
      w.deleter,
      textBucket,
      Vector(
        mine.key,
        prod.key
      )
    )
    assert(refusedObj.left.exists(_.message.contains("cleanup refused")), refusedObj)
    assertEquals(w.textObjects.toSet, Set(mine, prod))
    assertEquals(
      ScopedCleanup.deleteObjects(writes, w.deleter, textBucket, Vector(mine.key)),
      Right(1)
    )
    assertEquals(w.textObjects, Vector(prod))

    val spec = itCatalog.indexFor("researcher-profile").get
    val rec = VectorRecord("k1", Vector.fill(256)(0.1f), sampleMeta)
    assert(w.vectors.putVectors(vectorBucket, "researcher-profile-v1", Vector(rec)).isRight)
    assert(w.vectors.putVectors(vectorBucket, spec.indexName, Vector(rec, rec.copy(key = "k2")))
      .isRight)
    assert(writes.recordVectors(vectorBucket, spec.indexName, Vector("k1")).isRight)
    val nonIt = ScopedCleanup.deleteVectors(
      writes,
      w.vectors,
      vectorBucket,
      "researcher-profile-v1",
      Vector("k1")
    )
    assert(nonIt.left.exists(_.message.contains("not an integration index")), nonIt)
    assertEquals(w.count("researcher-profile-v1"), 1)
    val unrecorded =
      ScopedCleanup.deleteVectors(writes, w.vectors, vectorBucket, spec.indexName, Vector("k2"))
    assert(unrecorded.left.exists(_.message.contains("was not written")), unrecorded)
    assertEquals(w.count(spec.indexName), 2)
    assertEquals(
      ScopedCleanup.deleteVectors(writes, w.vectors, vectorBucket, spec.indexName, Vector("k1")),
      Right(1)
    )
    assertEquals(w.count(spec.indexName), 1)
    assertEquals(w.count("researcher-profile-v1"), 1)
  }
}
