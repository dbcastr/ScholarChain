package scholarchain.rag.ingest

import scholarchain.rag.RagFixtures
import scholarchain.rag.embedding.{BedrockEmbedder, FakeBedrock}
import scholarchain.storage.s3.S3Zone

class BoundedIngestionSuite extends munit.FunSuite {
  private val price = EmbeddingCost.TitanV2OnDemandUsEast1PricePer1kTokens
  private def caps(maxVectors: Int = 10000, cost: String = "1") =
    IngestionCaps.of(maxVectors, 600000L, BigDecimal(cost), price).toOption.get

  test("cost formula: tokens / 1000 * price per 1,000 input tokens") {
    assertEquals(EmbeddingCost.usd(10000000L, price), BigDecimal("0.2"))
    assertEquals(EmbeddingCost.usd(1000L, price), BigDecimal("0.00002"))
    assertEquals(EmbeddingCost.estimateTokens("x" * 300), 100L)
    assertEquals(EmbeddingCost.estimateTokens("x" * 301), 101L, "ceil(chars / 3)")
  }

  test("caps are bounded: at most 12,000 vectors, one hour, USD 5") {
    assertEquals(IngestionCaps.MaxVectorsCap, 12000)
    assert(IngestionCaps.of(10250, 1000L, BigDecimal(1), price).isRight)
    assert(IngestionCaps.of(10500, 1000L, BigDecimal(1), price).isRight)
    assert(IngestionCaps.of(12001, 1000L, BigDecimal(1), price).isLeft)
    assert(IngestionCaps.of(0, 1000L, BigDecimal(1), price).isLeft)
    assert(IngestionCaps.of(10, 3600001L, BigDecimal(1), price).isLeft)
    assert(IngestionCaps.of(10, 1000L, BigDecimal(6), price).isLeft)
    assert(IngestionCaps.of(10, 1000L, BigDecimal(1), BigDecimal(0)).isLeft)
  }

  test("a capped plan fills every document type round-robin; a cost over the cap is refused") {
    val units = RagFixtures.prepared()._1
    val p = BoundedIngestion.plan(units, caps(maxVectors = 6)).toOption.get
    assertEquals(p.units.size, 6)
    assertEquals(
      p.perDocumentType.keySet,
      Set(
        "collaboration-path",
        "community-summary",
        "institution-summary",
        "researcher-profile",
        "topic-summary",
        "work-summary"
      )
    )
    assertEquals(p.droppedByCap, 34)
    assert(p.estimatedTokens > 0)
    assert(BoundedIngestion.plan(
      units,
      caps(cost = "0")
    ).left.exists(_.contains("exceeds the cap")))
  }

  test("session bounds are the configured bounds tightened by the caps") {
    val b = BoundedIngestion.bounds(RagFixtures.config, caps(maxVectors = 7))
    assertEquals(b.maxUnits, 7)
    assertEquals(b.maxEmbedCalls, 7 * RagFixtures.config.storageRuntime.retry.maxAttempts)
    assertEquals(b.concurrency, RagFixtures.config.embeddingWorker.concurrency)
  }

  test(
    "offline run over the fakes: render, Bedrock codec, S3 Vectors, reject report, token cost, query latency"
  ) {
    val env = new RagFixtures.Env()
    val fake = new FakeBedrock(256)
    val embedder = new BedrockEmbedder(fake, env.version)
    val result = BoundedIngestion
      .run(
        env.storage,
        embedder,
        env.clock,
        RagFixtures.run,
        RagFixtures.records,
        caps(),
        Vector("quantum error correction", "protein structure")
      )
      .toOption
      .get
    assertEquals(result.report.written, 40)
    assertEquals(result.plan.droppedByCap, 0)
    assert(result.inputTokens > 0)
    assertEquals(result.actualUsd, EmbeddingCost.usd(result.inputTokens, price))
    assert(
      result.plan.estimatedTokens >= result.inputTokens,
      "the pre-run estimate over-states the tokens"
    )
    assertEquals(result.queryLatencies.size, 2 * 5)
    assert(result.queryLatencies.forall(l => l.hits >= 1 && l.unresolved == 0))
    val reports = env.rawObjects.list("reports-bucket", S3Zone.Reports.prefix, 100).toOption.get
    assert(reports.exists(_.key.contains("rag-embedding")), reports)
  }
}
