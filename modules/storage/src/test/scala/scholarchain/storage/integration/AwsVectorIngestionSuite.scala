package scholarchain.storage.integration

import scholarchain.core.config.VectorDistanceMetric
import scholarchain.storage.StorageFixtures
import scholarchain.storage.vectors.{
  IndexOutcome, IndexProvisioning, VectorIndexSpec, VectorIndexes, VectorMetadata
}

/**
 * The bounded AWS vector ingestion (Phase 8 target: 10,000 vectors), opt-in only. Skipped unless
 * [[IntegrationProfile]] is enabled with its bucket, vector bucket and `it-*` index targets AND the
 * harness manifest `vector-ingestion-harness.properties` says `enabled=true`. Not run in Phase 8:
 * no ScholarChain AWS infrastructure exists yet (Terraform Phase 12).
 *
 * Bounds: at most 10,000 vectors and objects (recorded in [[CreatedResources]] before each write),
 * the manifest's write-time budget (at most 3,600 s), synthetic embeddings (no model calls), the
 * storage HTTP bounds of the integration profile. Everything lives under the run scope
 * `it-<scope>`: text objects in `semantic-context/it-<scope>/...` of the integration bucket, and
 * recorded keys in the Terraform-provisioned `it-*` index. `afterAll` deletes exactly what was
 * recorded (S3 DeleteObjects per 1000 keys, DeleteVectors per 100 keys).
 */
class AwsVectorIngestionSuite extends munit.FunSuite {
  override val munitTimeout =
    scala.concurrent.duration.Duration(HarnessParams.MaxSecondsCap.toLong + 900L, "s")

  private val scope = java.util.UUID.randomUUID().toString.replace("-", "").take(16)
  private lazy val profile: Option[IntegrationProfile] =
    IntegrationProfile.fromVariables(
      sys.env,
      scope
    ).fold(e => throw new IllegalStateException(e), identity)
  private lazy val manifest =
    HarnessParams.load("/scholarchain/storage/integration/vector-ingestion-harness.properties")
      .fold(e => throw new IllegalStateException(e), identity)
  private var aws: Option[AwsPorts] = None
  private var created: Option[CreatedResources] = None

  override def afterAll(): Unit =
    aws.foreach { p =>
      try created.foreach { c =>
          val (objs, vecs, failures) = VectorIngestionHarness.cleanup(p.cleanup, c)
          println(
            s"[aws-ingestion] cleanup scope=${c.scope} objects=$objs vectors=$vecs failures=${failures.size}"
          )
          failures.foreach(f => println(s"[aws-ingestion] cleanup failure: $f"))
        }
      finally p.clients.close()
    }

  test(
    "S3 Vectors: bounded ingestion of up to 10,000 vectors with throughput and query latency".tag(
      AwsIntegration
    )
  ) {
    assume(profile.isDefined, s"${IntegrationProfile.EnableVar} is not 1: AWS integration disabled")
    val (enabled, params) = manifest
    assume(enabled, "vector-ingestion-harness.properties has enabled=false")
    val p = profile.get
    assume(
      p.bucket.isDefined && p.vectorBucket.isDefined,
      "bucket and vector bucket targets are required"
    )
    val ports = AwsPorts.forProfile(p).fold(e => fail(e), identity)
    aws = Some(ports)
    val spec = VectorIndexSpec(
      p.vectorIndex.get,
      IntegrationProfile.VectorDimension,
      VectorDistanceMetric.Cosine,
      VectorMetadata.NonFilterableKeys
    )
    assertEquals(
      VectorIndexes.ensure(
        ports.vectors.get,
        p.vectorBucket.get,
        spec,
        IndexProvisioning.DescribeOnly
      ),
      Right(IndexOutcome.AlreadyExists)
    )
    val c = new CreatedResources(p.runScope, params.maxVectors, 0, params.maxVectors)
    created = Some(c)
    val result = VectorIngestionHarness.run(
      scholarchain.storage.s3.ObjectStore.retrying(ports.objects.get, StorageFixtures.retrier()),
      ports.vectors.get,
      p.bucket.get,
      p.vectorBucket.get,
      spec,
      p.runScope,
      params,
      c,
      StorageFixtures.retrier(),
      "it-synthetic-embedding-v1",
      () => System.nanoTime()
    ).fold(e => fail(e), identity)
    println(
      f"[aws-ingestion] written=${result.written} rejected=${result.rejected} objects=${result.objectsCreated} " +
        f"putRequests=${result.putRequests} writeMs=${result.writeMillis}%.0f vectorsPerSecond=${result.vectorsPerSecond}%.1f " +
        f"rerunUnchanged=${result.rerunUnchanged} queryP50Ms=${result.latencyPercentile(0.5)}%.1f " +
        f"queryP95Ms=${result.latencyPercentile(0.95)}%.1f textsResolved=${result.textsResolved}/${result.queryLatenciesMs.size} " +
        f"stoppedEarly=${result.stoppedEarly}"
    )
    assertEquals(result.rejected, 0)
    assertEquals(result.textsResolved, result.queryLatenciesMs.size)
  }
}
