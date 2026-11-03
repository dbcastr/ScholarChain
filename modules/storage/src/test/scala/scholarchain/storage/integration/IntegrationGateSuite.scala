package scholarchain.storage.integration

import scholarchain.storage.aws.{AwsCypherExecutor, AwsDynamoStore, AwsVectorStore, S3ObjectStore}
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.s3.S3Location
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider

/**
 * Offline checks of the integration gate: the AWS suite is off by default, needs every opt-in
 * variable, its bounds are capped, its cleanup touches only what it recorded, and an enabled
 * profile is wired to the real SDK adapters (built without any network call).
 */
class IntegrationGateSuite extends munit.FunSuite {
  private val scope = "abcdef0123456789"
  private val on = Map(
    IntegrationProfile.EnableVar -> "1",
    IntegrationProfile.ProfileVar -> "scholarchain-it",
    IntegrationProfile.RegionVar -> "us-east-1"
  )

  test("disabled unless the enable variable is exactly 1") {
    assertEquals(IntegrationProfile.fromVariables(Map.empty, scope), Right(None))
    assertEquals(
      IntegrationProfile.fromVariables(Map(IntegrationProfile.EnableVar -> "true"), scope),
      Right(None)
    )
  }

  test("enabled only with a well-formed profile name and Region; targets are validated") {
    val enable = Map(IntegrationProfile.EnableVar -> "1")
    assert(IntegrationProfile.fromVariables(enable, scope).isLeft)
    assert(IntegrationProfile.fromVariables(
      enable + (IntegrationProfile.ProfileVar -> "dev"),
      scope
    ).isLeft)
    assert(IntegrationProfile.fromVariables(
      enable + (IntegrationProfile.ProfileVar -> "a b") +
        (IntegrationProfile.RegionVar -> "us-east-1"),
      scope
    ).isLeft)
    // A vector bucket without its integration index, or a non-`it-` index, is refused.
    assert(IntegrationProfile.fromVariables(
      on + (IntegrationProfile.VectorBucketVar -> "it-vectors"),
      scope
    ).isLeft)
    assert(IntegrationProfile.fromVariables(
      on + (IntegrationProfile.VectorBucketVar -> "it-vectors") +
        (IntegrationProfile.VectorIndexVar -> "researcher-profile-v1"),
      scope
    ).isLeft)
    assert(IntegrationProfile.fromVariables(
      on + (IntegrationProfile.BucketVar -> "Bad_Bucket"),
      scope
    ).isLeft)
    val p = IntegrationProfile.fromVariables(on, scope).toOption.flatten.get
    assertEquals(p.runScope, s"it-$scope")
    assertEquals((p.bucket, p.table, p.vectorBucket, p.neptuneReader), (None, None, None, None))
    assert(p.maxItems <= IntegrationProfile.MaxItemsCap &&
      p.maxVectors <= IntegrationProfile.MaxVectorsCap)
    assert(p.maxVectors <= ServiceLimits.S3VectorsPutBatchMax.value)
    assert(p.maxSeconds <= IntegrationProfile.MaxSecondsCap)
  }

  test("resource bookkeeping refuses out-of-scope resources and enforces the count bounds") {
    val c = new CreatedResources(s"it-$scope", 2, 1, 1)
    c.recordObject(S3Location("b", s"reports/it-$scope/a.txt"))
    c.recordObject(S3Location("b", s"reports/it-$scope/a.txt")) // same object: no new slot
    c.recordObject(S3Location("b", s"reports/it-$scope/b.txt"))
    intercept[IllegalArgumentException](c.recordObject(S3Location("b", s"reports/it-$scope/c.txt")))
    intercept[IllegalArgumentException](c.recordObject(S3Location("b", "reports/other/probe.txt")))
    c.recordItem(s"storage-it/it-$scope", "v1")
    intercept[IllegalArgumentException](c.recordItem(s"storage-it/it-$scope", "v2"))
    intercept[IllegalArgumentException](c.recordItem("storage-it/other", "v1"))
    c.recordVector("vb", "it-probe-v1", "k1")
    intercept[IllegalArgumentException](c.recordVector("vb", "it-probe-v1", "k2"))
    intercept[IllegalArgumentException](c.recordVector("vb", "researcher-profile-v1", "k1"))
    assertEquals(c.objects.size, 2)
  }

  test("an enabled profile is wired to the SDK adapters, built offline, and cleanup is scoped") {
    val p = IntegrationProfile
      .fromVariables(
        on ++ Map(
          IntegrationProfile.BucketVar -> "it-bucket",
          IntegrationProfile.TableVar -> "it-artifacts",
          IntegrationProfile.VectorBucketVar -> "it-vectors",
          IntegrationProfile.VectorIndexVar -> "it-probe-v1",
          IntegrationProfile.NeptuneReaderVar -> "reader.neptune.test"
        ),
        scope
      )
      .toOption
      .flatten
      .get
    val ports =
      AwsPorts.build(p, AnonymousCredentialsProvider.create()).fold(e => fail(e), identity)
    try {
      assert(ports.objects.exists(_.isInstanceOf[S3ObjectStore]))
      assert(ports.dynamo.exists(_.isInstanceOf[AwsDynamoStore]))
      assert(ports.vectors.exists(_.isInstanceOf[AwsVectorStore]))
      assert(ports.graph.exists(_.isInstanceOf[AwsCypherExecutor]))
      assertEquals(ports.clients.size, 4)
      // Cleanup refuses anything this run did not record, before any request is sent.
      val c = new CreatedResources(p.runScope, 20, 50, 20)
      assert(ports.cleanup.deleteObject(
        c,
        S3Location("it-bucket", s"reports/${p.runScope}/x")
      ).isLeft)
      assert(ports.cleanup.deleteArtifactItem(c, s"storage-it/${p.runScope}", "v1").isLeft)
      val inScope = s"semantic-context/${p.runScope}/it-probe-v1/x.json"
      assert(ports.cleanup.deleteObjects(c, "it-bucket", Vector(inScope)).isLeft)
      c.recordObject(S3Location("it-bucket", inScope))
      assert(ports.cleanup.deleteObjects(c, "other-bucket", Vector(inScope)).isLeft)
      assert(ports.cleanup.deleteObjects(
        c,
        "it-bucket",
        Vector(inScope, "semantic-context/x")
      ).isLeft)
      assertEquals(ports.cleanup.deleteObjects(c, "it-bucket", Vector.empty), Right(0))
      assert(ports.cleanup.deleteVectors(c, "it-vectors", "it-probe-v1", Vector("k")).isLeft)
      c.recordVector("it-vectors", "it-probe-v1", "k")
      assert(ports.cleanup.deleteVectors(
        c,
        "it-vectors",
        "researcher-profile-v1",
        Vector("k")
      ).isLeft)
    } finally ports.clients.close()
  }

  test("the suite reads only SCHOLARCHAIN_STORAGE_IT* variables") {
    assert(IntegrationProfile.AllVars.forall(_.startsWith("SCHOLARCHAIN_STORAGE_IT")))
    assertEquals(IntegrationProfile.AllVars.distinct.size, IntegrationProfile.AllVars.size)
  }
}
