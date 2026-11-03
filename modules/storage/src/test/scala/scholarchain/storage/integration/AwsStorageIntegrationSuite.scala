package scholarchain.storage.integration

import java.nio.charset.StandardCharsets

import scholarchain.core.config.VectorDistanceMetric
import scholarchain.core.ids.{ChunkId, ContentHash}
import scholarchain.core.model.TimeWindow
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.{CollectingRejectSink, StorageError}
import scholarchain.storage.dynamodb.{ArtifactRecord, ArtifactRegistryRepository, WriteOutcome}
import scholarchain.storage.neptune.{GraphQueryBounds, GraphReader}
import scholarchain.storage.s3.{ObjectMetadata, ObjectStore, PutOutcome, S3Location}
import scholarchain.storage.vectors.{
  IndexOutcome,
  IndexProvisioning,
  VectorIndexSpec,
  VectorIndexes,
  VectorMetadata,
  VectorQueryFilters,
  VectorReader,
  VectorRecord,
  VectorWriter
}

/**
 * munit tag for the bounded AWS suite; `sbt check` excludes it, `sbt storageIntegration` runs it.
 */
object AwsIntegration extends munit.Tag("AwsIntegration")

/**
 * Bounded AWS storage integration suite against the real SDK adapters. Skipped unless
 * [[IntegrationProfile]] is enabled, and each target's tests are skipped unless that target's
 * variable is set. Not run in Phase 7: no ScholarChain AWS resources exist yet (Terraform Phase 12,
 * deployment Phase 14); the human runs it with `sbt storageIntegration` once they do.
 *
 * Bounds per run, enforced by [[CreatedResources]] before each write: at most 20 objects, 50 items,
 * 20 vectors; every test checks the 300 s suite budget and every SDK call has a 30 s call timeout.
 * Everything written lives under the run scope `it-<scope>` (object keys, artifact names) or in the
 * Terraform-provisioned `it-*` vector index under keys recorded by this run. The suite creates no
 * bucket, table or index, and `afterAll` deletes exactly what it recorded.
 */
class AwsStorageIntegrationSuite extends munit.FunSuite {
  override val munitTimeout =
    scala.concurrent.duration.Duration(IntegrationProfile.MaxSecondsCap.toLong, "s")

  private val started = System.nanoTime()
  private val scope = java.util.UUID.randomUUID().toString.replace("-", "").take(16)
  private lazy val profile: Option[IntegrationProfile] =
    IntegrationProfile.fromVariables(
      sys.env,
      scope
    ).fold(e => throw new IllegalStateException(e), identity)
  private lazy val created = new CreatedResources(
    s"it-$scope",
    IntegrationProfile.MaxObjectsCap,
    IntegrationProfile.MaxItemsCap,
    IntegrationProfile.MaxVectorsCap
  )
  private var aws: Option[AwsPorts] = None

  private def ports(): AwsPorts = {
    assume(profile.isDefined, s"${IntegrationProfile.EnableVar} is not 1: AWS integration disabled")
    val elapsed = (System.nanoTime() - started) / 1000000000L
    assert(elapsed < profile.get.maxSeconds, s"suite time budget ${profile.get.maxSeconds}s spent")
    aws.getOrElse {
      val p = AwsPorts.forProfile(profile.get).fold(e => fail(e), identity)
      aws = Some(p)
      p
    }
  }

  override def afterAll(): Unit =
    aws.foreach { p =>
      try {
        created.objects.foreach(l => p.cleanup.deleteObject(created, l))
        created.items.foreach { case (n, v) => p.cleanup.deleteArtifactItem(created, n, v) }
        created.vectors.groupBy(v => (v._1, v._2)).foreach { case ((b, i), vs) =>
          vs.map(_._3).grouped(100).foreach(ks => p.cleanup.deleteVectors(created, b, i, ks))
        }
      } finally p.clients.close()
    }

  test("S3: put-if-absent is idempotent, refuses overwrite, and reads verify the hash".tag(
    AwsIntegration
  )) {
    val p = ports()
    val bucket = profile.flatMap(_.bucket)
    assume(bucket.isDefined, s"${IntegrationProfile.BucketVar} is not set")
    val store = ObjectStore.retrying(p.objects.get, StorageFixtures.retrier())
    val loc = S3Location(bucket.get, s"reports/${created.scope}/probe.txt")
    def meta(b: Array[Byte]) = ObjectMetadata(
      ContentHash.ofBytes(b),
      "storage-it-v1",
      StorageFixtures.GraphRun,
      "text/plain",
      Vector(created.scope)
    )
    val bytes = "probe".getBytes(StandardCharsets.UTF_8)
    created.recordObject(loc)
    assertEquals(store.putIfAbsent(loc, bytes, meta(bytes)), Right(PutOutcome.Created))
    assertEquals(store.putIfAbsent(loc, bytes, meta(bytes)), Right(PutOutcome.AlreadyPresent))
    val other = "other".getBytes(StandardCharsets.UTF_8)
    assert(store.putIfAbsent(
      loc,
      other,
      meta(other)
    ).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(ObjectStore.getVerified(store, loc).map(_.text), Right("probe"))
    assertEquals(
      store.getBytes(loc, 1024L).map(_.map(b => new String(b, StandardCharsets.UTF_8))),
      Right(Some("probe"))
    )
    assertEquals(store.list(bucket.get, s"reports/${created.scope}/", 10), Right(Vector(loc)))
  }

  test("DynamoDB: conditional put Created, then Unchanged, then Conflict; query by key".tag(
    AwsIntegration
  )) {
    val p = ports()
    assume(p.dynamo.isDefined, s"${IntegrationProfile.TableVar} is not set")
    val repo = new ArtifactRegistryRepository(p.dynamo.get, StorageFixtures.retrier())
    val rec = ArtifactRecord(
      s"storage-it/${created.scope}",
      "v1",
      StorageFixtures.GraphRun,
      "s3://x/y",
      ContentHash.ofText("x"),
      "storage-it-v1",
      "storage-it"
    )
    created.recordItem(rec.artifactName, rec.version)
    assertEquals(repo.put(rec), Right(WriteOutcome.Created))
    assertEquals(repo.put(rec), Right(WriteOutcome.Unchanged))
    assert(repo.put(rec.copy(uri = "s3://x/z")).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(repo.versions(rec.artifactName, 10), Right(Vector(rec)))
  }

  test("S3 Vectors: describe-only index, idempotent writes, filtered bounded query".tag(
    AwsIntegration
  )) {
    val p = ports()
    assume(p.vectors.isDefined, s"${IntegrationProfile.VectorBucketVar} is not set")
    val bucket = profile.get.vectorBucket.get
    val spec = VectorIndexSpec(
      profile.get.vectorIndex.get,
      IntegrationProfile.VectorDimension,
      VectorDistanceMetric.Cosine,
      VectorMetadata.NonFilterableKeys
    )
    assertEquals(
      VectorIndexes.ensure(p.vectors.get, bucket, spec, IndexProvisioning.DescribeOnly),
      Right(IndexOutcome.AlreadyExists)
    )
    val records = (0 until 3).toVector.map { i =>
      val text = s"${created.scope} probe $i"
      val hash = ContentHash.ofText(text)
      val entity = StorageFixtures.r(i)
      val key =
        ChunkId.of(entity, "summary-v1", "researcher-profile", None, hash).toOption.get
      VectorRecord(
        key,
        Vector(1f, i.toFloat + 1f, 0.5f, 0.25f),
        VectorMetadata(
          entity,
          "researcher-profile",
          Some(TimeWindow(2015, 2026)),
          Vector("dblp"),
          "it-embed-v1",
          hash,
          StorageFixtures.GraphRun,
          Vector(entity),
          Vector.empty,
          Vector.empty,
          None,
          "summary-v1",
          "collab-metrics-v1",
          s"s3://it-bucket/semantic-context/${created.scope}/$i.json"
        )
      )
    }
    records.foreach(v => created.recordVector(bucket, spec.indexName, v.key))
    val sink = new CollectingRejectSink
    val writer =
      new VectorWriter(p.vectors.get, bucket, spec, StorageFixtures.retrier(), sink, 10, 64L * 1024)
    val first = writer.write(records).fold(e => fail(e.toString), identity)
    assertEquals((first.written, first.rejected), (3, 0))
    val again = writer.write(records).fold(e => fail(e.toString), identity)
    assertEquals((again.written, again.unchanged), (0, 3))
    val reader = new VectorReader(p.vectors.get, bucket, 10)
    val filters = VectorQueryFilters.none.copy(researcherId = Some(StorageFixtures.r(1)))
    val (hits, malformed) =
      reader.query(spec, records(1).data, 3, filters).fold(e => fail(e.toString), identity)
    assertEquals(malformed, Vector.empty)
    assertEquals(hits.map(_._1), Vector(records(1).key))
  }

  test("Neptune reader: a parameterized bounded read returns within its time budget".tag(
    AwsIntegration
  )) {
    val p = ports()
    assume(p.graph.isDefined, s"${IntegrationProfile.NeptuneReaderVar} is not set")
    val reader = new GraphReader(p.graph.get, GraphQueryBounds.of(10, 2, 5000).toOption.get)
    // A well-formed researcher ID that no graph contains: an empty, bounded, read-only answer.
    assertEquals(reader.researcher(StorageFixtures.r(5)), Right(None))
  }
}
