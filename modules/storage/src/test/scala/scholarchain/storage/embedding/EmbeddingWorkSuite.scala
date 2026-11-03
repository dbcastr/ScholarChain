package scholarchain.storage.embedding

import scholarchain.core.config.{EmbeddingQueueConfig, EmbeddingWorkerConfig}
import scholarchain.core.ids.{ChunkId, ContentHash, Hashing}
import scholarchain.core.model.TimeWindow
import scholarchain.storage.StorageFixtures
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.vectors.VectorMetadata

/** The work message, its identity, the queue and worker bounds, and the metadata byte budget. */
class EmbeddingWorkSuite extends munit.FunSuite {
  import EmbeddingFixtures.*
  import StorageFixtures.*

  private val chunk = unit(r(0), "researcher-profile", "A profile.", Vector(r(0)))
  private def message = EmbeddingWorkMessage.of(
    GraphRun,
    "researcher-profile-v1",
    "researcher-profile",
    chunk.chunkId,
    s"s3://rag-bucket/semantic-context/researcher-profile-v1/${chunk.chunkId}.json",
    chunk.textHash,
    Model
  ).fold(e => fail(e), identity)

  test("the work ID is deterministic per (run, index, unit, text hash, model) and nothing else") {
    val a =
      EmbeddingWorkId.of(GraphRun, "researcher-profile-v1", chunk.chunkId, chunk.textHash, Model)
    assertEquals(a, message.workId)
    assert(EmbeddingWorkId.isValid(a))
    val variants = Vector(
      EmbeddingWorkId.of(OtherRun, "researcher-profile-v1", chunk.chunkId, chunk.textHash, Model),
      EmbeddingWorkId.of(GraphRun, "paper-abstract-v1", chunk.chunkId, chunk.textHash, Model),
      EmbeddingWorkId.of(
        GraphRun,
        "researcher-profile-v1",
        chunk.chunkId,
        ContentHash.ofText("x"),
        Model
      ),
      EmbeddingWorkId.of(GraphRun, "researcher-profile-v1", chunk.chunkId, chunk.textHash, "m-v2")
    )
    assertEquals((variants :+ a).distinct.size, 5)
    // Frozen formula: the core Hashing preimage under the storage domain tag.
    assertEquals(
      a,
      "ewk-" + Hashing.digest(
        "scholarchain:storage:embedding-work:v1",
        Vector(
          GraphRun,
          "researcher-profile-v1",
          chunk.chunkId,
          chunk.textHash,
          Model
        ).map(Hashing.str)
      )
    )
  }

  test(
    "messages are compact pointers: round-trip, fixed key order, bounded size, strict decoding"
  ) {
    val m = message
    val body = EmbeddingWorkMessage.encode(m)
    assertEquals(EmbeddingWorkMessage.decode(body), Right(m))
    assertEquals(ujson.read(body).obj.keys.toVector, EmbeddingWorkMessage.Keys)
    val bytes = body.getBytes("UTF-8").length
    assert(bytes <= EmbeddingWorkMessage.MaxBodyBytes && bytes < 1024, s"$bytes bytes")
    assert(bytes <= ServiceLimits.SqsMessageMaxBytes.value)
    def tampered(k: String, v: ujson.Value): String = {
      val o = ujson.read(body); o(k) = v; ujson.write(o)
    }
    assert(EmbeddingWorkMessage.decode(tampered(
      "workId",
      "ewk-" + "0" * 64
    )).left.exists(_.contains("formula")))
    assert(EmbeddingWorkMessage.decode(tampered("textHash", "md5:1")).isLeft)
    assert(EmbeddingWorkMessage.decode(tampered("textRef", "http://x")).isLeft)
    assert(EmbeddingWorkMessage.decode(tampered("schemaVersion", "embedding-work-v0")).isLeft)
    assert(EmbeddingWorkMessage.decode(tampered("modelVersion", ujson.Num(1))).isLeft)
    val extra = { val o = ujson.read(body); o("text") = "smuggled"; ujson.write(o) }
    assert(EmbeddingWorkMessage.decode(extra).left.exists(_.contains("keys")))
    val missing = { val o = ujson.read(body); o.obj.remove("runId"); ujson.write(o) }
    assert(EmbeddingWorkMessage.decode(missing).isLeft)
    assert(EmbeddingWorkMessage.decode("[]").isLeft)
    assert(EmbeddingWorkMessage.decode("{").isLeft)
    assertEquals(EmbeddingWorkMessage.runIdOf(missing), None)
    assertEquals(EmbeddingWorkMessage.runIdOf(extra), Some(GraphRun))
  }

  test("bounds from config records: each key is re-checked against its cap and named on refusal") {
    val base = EmbeddingQueueConfig(QueueUrl, DlqUrl, 5, 300, 20, 10, 10000)
    val ok = EmbeddingQueueBounds.fromConfig(base, Http).fold(e => fail(e), identity)
    assertEquals(
      (
        ok.queueUrl,
        ok.deadLetterQueueUrl,
        ok.maxReceiveCount,
        ok.visibilityTimeoutSeconds,
        ok.receiveWaitTimeSeconds,
        ok.receiveBatchSize,
        ok.maxEnqueuePerRun
      ),
      (QueueUrl, DlqUrl, 5, 300, 20, 10, 10000)
    )
    // Edges are accepted.
    Vector(
      base.copy(maxReceiveCount = 1),
      base.copy(maxReceiveCount = 1000),
      base.copy(visibilityTimeoutSeconds = 1),
      base.copy(visibilityTimeoutSeconds = 43200),
      base.copy(receiveWaitTimeSeconds = 0),
      base.copy(receiveBatchSize = 1),
      base.copy(maxEnqueuePerRun = 1),
      base.copy(maxEnqueuePerRun = 1000000)
    ).foreach(c => assert(EmbeddingQueueBounds.fromConfig(c, Http).isRight, c.toString))
    // Just outside: refused, with the configuration key in the error and no URL echoed.
    Vector(
      base.copy(queueUrl = "http://x") -> "embeddingQueue.queueUrl",
      base.copy(deadLetterQueueUrl = QueueUrl + ".fifo") -> "embeddingQueue.deadLetterQueueUrl",
      base.copy(deadLetterQueueUrl = QueueUrl) -> "embeddingQueue.deadLetterQueueUrl must differ",
      base.copy(maxReceiveCount = 0) -> "embeddingQueue.maxReceiveCount",
      base.copy(maxReceiveCount = 1001) -> "embeddingQueue.maxReceiveCount",
      base.copy(visibilityTimeoutSeconds = 0) -> "embeddingQueue.visibilityTimeoutSeconds",
      base.copy(visibilityTimeoutSeconds = 43201) -> "embeddingQueue.visibilityTimeoutSeconds",
      base.copy(receiveWaitTimeSeconds = -1) -> "embeddingQueue.receiveWaitTimeSeconds",
      base.copy(receiveWaitTimeSeconds = 21) -> "embeddingQueue.receiveWaitTimeSeconds",
      base.copy(receiveBatchSize = 0) -> "embeddingQueue.receiveBatchSize",
      base.copy(receiveBatchSize = 11) -> "embeddingQueue.receiveBatchSize",
      base.copy(maxEnqueuePerRun = 0) -> "embeddingQueue.maxEnqueuePerRun",
      base.copy(maxEnqueuePerRun = 1000001) -> "embeddingQueue.maxEnqueuePerRun"
    ).foreach { case (c, key) =>
      val r = EmbeddingQueueBounds.fromConfig(c, Http)
      assert(r.left.exists(_.contains(key)), s"$c -> $r")
      assert(r.left.forall(e => !e.contains("123456789012")), r.toString)
    }
    // The long-poll rule against storageRuntime.http: strict on both timeouts.
    val socket = Http.copy(socketTimeoutMs = 20000)
    val attempt = Http.copy(apiCallAttemptTimeoutMs = 20000)
    assert(EmbeddingQueueBounds.fromConfig(base, socket).left.exists(
      _.contains("socketTimeoutMs")
    ))
    assert(EmbeddingQueueBounds.fromConfig(base, attempt).left.exists(
      _.contains("apiCallAttemptTimeoutMs")
    ))
    assert(EmbeddingQueueBounds.fromConfig(base, Http.copy(socketTimeoutMs = 20001)).isRight)
    // Several problems are reported together.
    assertEquals(
      EmbeddingQueueBounds.fromConfig(base.copy(maxReceiveCount = 0, receiveBatchSize = 0), Http)
        .left.map(_.split("; ").length),
      Left(2)
    )

    val w = EmbeddingWorkerBounds.fromConfig(EmbeddingWorkerConfig(7, 8L, 9))
      .fold(e => fail(e), identity)
    assertEquals((w.maxMessages, w.maxDurationMs, w.concurrency), (7, 8L, 9))
    assert(EmbeddingWorkerBounds.fromConfig(EmbeddingWorkerConfig(1000000, 86400000L, 64)).isRight)
    Vector(
      EmbeddingWorkerConfig(0, 1L, 1) -> "embeddingWorker.maxMessages",
      EmbeddingWorkerConfig(1000001, 1L, 1) -> "embeddingWorker.maxMessages",
      EmbeddingWorkerConfig(1, 0L, 1) -> "embeddingWorker.maxDurationMs",
      EmbeddingWorkerConfig(1, 86400001L, 1) -> "embeddingWorker.maxDurationMs",
      EmbeddingWorkerConfig(1, 1L, 0) -> "embeddingWorker.concurrency",
      EmbeddingWorkerConfig(1, 1L, 65) -> "embeddingWorker.concurrency"
    ).foreach { case (c, key) =>
      assert(EmbeddingWorkerBounds.fromConfig(c).left.exists(_.contains(key)), c.toString)
    }
  }

  test("text units: the chunk ID binds the text; provenance carries the text hash; bounds hold") {
    assertEquals(TextUnit.validate(chunk), Vector.empty)
    assertEquals(
      ChunkId.of(chunk.entityId, chunk.summaryVersion, chunk.documentType, None, chunk.textHash),
      Right(chunk.chunkId)
    )
    assertEquals(chunk.provenance.contentHash, Some(chunk.textHash))
    assert(TextUnit.validate(chunk.copy(text = "other")).exists(_.contains("textHash")))
    assert(TextUnit.validate(chunk.copy(chunkOrdinal = Some(0))).exists(_.contains("ChunkId")))
    assert(TextUnit.validate(chunk.copy(provenance = chunk.provenance.copy(contentHash = None)))
      .exists(_.contains("contentHash")))
    assert(TextUnit.validate(chunk.copy(provenance = null)).contains("provenance missing"))
    assert(TextUnit.validate(chunk.copy(evidenceRefs = Vector(r(1), r(0)).sorted.reverse)).nonEmpty)
    val huge = "x" * (TextUnit.MaxTextBytes + 1)
    assert(TextUnit.of(
      r(0),
      "researcher-profile",
      "t-v1",
      "m-v1",
      None,
      huge,
      Vector.empty,
      None,
      None,
      prov("p", "v", Vector(r(0)))
    ).isLeft)
  }

  /**
   * A realistic worst case: 8 researcher IDs (84 characters each), 8 topic and 8 institution IDs, a
   * 94-character community ID, both window years, two sources, a 28-character model version, a run
   * ID, the text hash, an ordinal and the text pointer.
   */
  test("metadata byte budget: the realistic worst case fits the filterable and total limits") {
    val researchers = (0 until 8).map(i =>
      s"sc-researcher:er-v1:${Hashing.sha256Hex(s"x$i".getBytes("UTF-8"))}"
    ).toVector.sorted
    val topics = (0 until 8).map(i => f"openalex:T$i%05d").toVector
    val institutions = (0 until 8).map(i => f"ror:0abcde$i%02d").toVector
    val m = VectorMetadata(
      researchers.head,
      "researcher-profile",
      Some(TimeWindow(2015, 2026)),
      Vector("dblp", "openalex"),
      Model,
      chunk.textHash,
      GraphRun,
      researchers,
      topics,
      institutions,
      Some("community:" + researchers.head),
      "profile-template-v1",
      MetricVersion,
      s"s3://scholarchain-dev-rag-123456789012/semantic-context/researcher-profile-v1/${chunk.chunkId}.json",
      Some(12)
    )
    val filterable = VectorMetadata.jsonBytes(m.filterable)
    val total = VectorMetadata.jsonBytes(m.wire)
    println(
      s"[storage-metadata-budget] filterable=$filterable bytes total=$total bytes keys=${m.wire.size}"
    )
    assert(filterable <= ServiceLimits.S3VectorsFilterableMetadataBytes.value, filterable.toString)
    assert(total <= ServiceLimits.S3VectorsTotalMetadataBytes.value)
    assert(m.wire.size <= ServiceLimits.S3VectorsMetadataKeysMax.value)
    assertEquals(VectorMetadata.check(m.wire), Vector.empty)
    assert(VectorMetadata.NonFilterableKeys.size <=
      ServiceLimits.S3VectorsNonFilterableKeysMax.value)
    assert(VectorMetadata.NonFilterableKeys.forall(_.length <=
      ServiceLimits.S3VectorsNonFilterableKeyNameMax.value))
    // A ninth researcher would breach the self-imposed list bound before any service limit.
    assert(VectorMetadata.check(m.copy(researcherIds = researchers :+ r(0)).wire).nonEmpty)
  }
}
