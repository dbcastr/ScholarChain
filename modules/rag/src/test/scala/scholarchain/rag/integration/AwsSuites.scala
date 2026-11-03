package scholarchain.rag.integration

import scholarchain.core.config.{ConfigLoader, ScholarChainConfig}
import scholarchain.rag.embedding.{BedrockEmbedder, BedrockInvokePort, EmbeddingModelVersion}
import scholarchain.rag.ingest.{BoundedIngestion, IngestionCaps, IntegrationScope}
import scholarchain.storage.aws.{AwsClientSpec, HttpClientBounds}

/**
 * Real-Bedrock smoke test (opt-in, see [[RagIntegrationProfile]]): three short texts through
 * InvokeModel with the Titan V2 codec. Checks dimension, finiteness, unit length (normalize =
 * true), the token count, and that two related texts are closer than an unrelated one. Cost: about
 * 30 input tokens, about USD 0.0000006 at USD 0.00002 per 1,000 tokens.
 */
class BedrockSmokeSuite extends munit.FunSuite {
  import RagIntegrationProfile.*

  test(
    "Bedrock Titan V2 embeds with the configured dimension, unit length and sensible neighbours".tag(
      AwsIntegration
    )
  ) {
    assume(skipReason.isEmpty, skipReason.getOrElse(""))
    val dim = env(Dimension).map(_.toInt).getOrElse(fail(s"$Dimension unset"))
    val version = EmbeddingModelVersion.of(
      env(ModelId).getOrElse(fail(s"$ModelId unset")),
      dim
    ).fold(e => fail(e), identity)
    val http =
      HttpClientBounds.of(4, 2000, 30000, 2000, 60000L, 30000, 20000).fold(e => fail(e), identity)
    val spec = AwsClientSpec.of(
      env(Region).getOrElse(fail(s"$Region unset")),
      credentials,
      http
    ).fold(e => fail(e), identity)
    val client = BedrockInvokePort.client(spec)
    try {
      val e = new BedrockEmbedder(new BedrockInvokePort(client), version)
      val texts = Vector(
        "Surface code decoding for quantum error correction.",
        "Decoders for surface codes in fault-tolerant quantum computing.",
        "Molecular dynamics simulation of protein folding."
      )
      val vs = texts.map(t => e.embedText(t).fold(f => fail(f.message), identity))
      vs.foreach { v =>
        assertEquals(v.vector.size, dim)
        assert(v.vector.forall(f => !f.isNaN && !f.isInfinite))
        val norm = math.sqrt(v.vector.map(x => x.toDouble * x).sum)
        assert(math.abs(norm - 1.0) < 1e-3, s"norm $norm")
        assert(v.inputTokens > 0)
      }
      def cos(a: Vector[Float], b: Vector[Float]) = a.zip(b).map { case (x, y) =>
        x.toDouble * y
      }.sum
      assert(cos(vs(0).vector, vs(1).vector) > cos(vs(0).vector, vs(2).vector))
      println(s"BEDROCK SMOKE ${version.label}: tokens ${vs.map(_.inputTokens).sum}")
    } finally client.close()
  }
}

/**
 * The bounded AWS ingestion (opt-in, `sbt ragIntegration` only): render a Spark graph run's load
 * export, embed with Bedrock, write run-scoped S3 text and `it-*` S3 Vectors, time sample queries,
 * then delete exactly what was written. Caps from rag-integration.properties. Run scope: a random
 * `it-<16 hex>` per suite instance; texts under `semantic-context/it-<scope>/` of the configured
 * semantic-context bucket; vectors only in the five Terraform-provisioned `it-*` indexes; no
 * DynamoDB writes (bindings are run-local). Requires the Terraform resources (Phase 12), the
 * storage object-delete port, and an approved run (Phase 14/15); not run in Phase 8.
 */
class AwsIngestionSuite extends munit.FunSuite {
  import RagIntegrationProfile.*

  test(
    "run-scoped render -> Bedrock -> it-* S3 Vectors ingestion within the caps, then scoped cleanup"
      .tag(AwsIntegration)
  ) {
    assume(skipReason.isEmpty, skipReason.getOrElse(""))
    assume(env(GraphRunId).isDefined, s"$GraphRunId unset")
    val deleter = objectDeleter.getOrElse(
      fail(
        "refusing to start: no scoped S3 object deleter (storage's ObjectStore port has no " +
          "delete), so the run could not clean up its text objects"
      )
    )
    val config: ScholarChainConfig =
      ConfigLoader.load(sys.env).flatMap(ScholarChainConfig.from).fold(
        es => fail(es.mkString("; ")),
        identity
      )
    val caps = IngestionCaps
      .of(
        prop("maxVectors").toInt,
        prop("maxDurationMs").toLong,
        BigDecimal(prop("maxCostUsd")),
        BigDecimal(prop("pricePer1kTokensUsd"))
      )
      .fold(e => fail(e), identity)
    val scoped = BoundedIngestion
      .runAws(
        config,
        credentials,
        IntegrationScope.random(),
        env(GraphRunId).get,
        env(CodeVersion).getOrElse(fail(s"$CodeVersion unset")),
        1,
        caps,
        Vector("quantum error correction", "graph neural networks", "query optimization"),
        deleter
      )
      .fold(e => fail(e), identity)
    println(
      s"AWS INGESTION scope ${scoped.scope.scope} recorded objects ${scoped.objectsRecorded} " +
        s"vectors ${scoped.vectorsRecorded}; cleanup deleted objects ${scoped.cleanup.objectsDeleted} " +
        s"vectors ${scoped.cleanup.vectorsDeleted} failures ${scoped.cleanup.failures.size}"
    )
    scoped.cleanup.failures.foreach(f => println(s"AWS INGESTION cleanup failure: $f"))
    assertEquals(scoped.cleanup.failures, Vector.empty)
    assertEquals(scoped.cleanup.objectsDeleted, scoped.objectsRecorded)
    assertEquals(scoped.cleanup.vectorsDeleted, scoped.vectorsRecorded)
    val result = scoped.outcome.fold(e => fail(e), identity)
    println(
      s"AWS INGESTION plan ${result.plan.perDocumentType} est tokens ${result.plan.estimatedTokens} est USD ${result.plan.estimatedUsd}"
    )
    println(
      s"AWS INGESTION written ${result.report.written} per index ${result.report.perIndex} elapsed ${result.report.elapsedMs} ms"
    )
    println(
      s"AWS INGESTION tokens ${result.inputTokens} USD ${result.actualUsd} rejected ${result.report.rejected.size}"
    )
    result.queryLatencies.foreach(l =>
      println(
        s"AWS QUERY ${l.indexName} '${l.query}' embed ${l.embedMs} ms search ${l.searchMs} ms hits ${l.hits}"
      )
    )
    assert(result.report.written + result.report.skippedUnchanged > 0)
    assert(result.actualUsd <= caps.maxCostUsd)
  }
}
