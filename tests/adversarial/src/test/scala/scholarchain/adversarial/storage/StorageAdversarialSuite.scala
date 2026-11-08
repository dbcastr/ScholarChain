package scholarchain.adversarial.storage

import scholarchain.core.config.VectorDistanceMetric
import scholarchain.core.ids.{ChunkId, ContentHash}
import scholarchain.core.model.TimeWindow
import scholarchain.storage.common.{
  Clock, CollectingRejectSink, RejectCode, Retrier, RetryPolicy, Sleeper, StorageError
}
import scholarchain.storage.dynamodb.{
  ArtifactRecord, ArtifactRegistryRepository, DynamoStore, InMemoryDynamoStore, Item, KeyCondition,
  LogicalTable, QueryPage, RunLedgerRepository, RunStatus, WriteCondition, WriteOutcome
}
import scholarchain.storage.embedding.{
  BindingOutcome, EmbeddingIndexState, UnitKey, UnitState, VectorIndexBinder
}
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.vectors.{
  InMemoryVectorStore, KeyOutcome, VectorIndexSpec, VectorMetadata, VectorRecord, VectorWriter
}

/**
 * Storage adversarial cases on the real storage ports and their in-memory adapters (which model the
 * documented service semantics): duplicate vector keys and stale embedding model versions, S3
 * Vectors throttling and transient failures, and DynamoDB conditional-write conflicts (lost
 * responses, concurrent writers, immutable records rewritten with other content).
 */
class StorageAdversarialSuite extends munit.FunSuite {

  private val RunId = "run-" + "f" * 64
  private val Run2 = "run-" + "9" * 64
  private val Bucket = "adv-vectors"
  private val ModelV1 = "amazon.titan-embed-text-v2:0/4"
  private val ModelV2 = "amazon.titan-embed-text-v3:0/4"
  private val Spec = VectorIndexSpec(
    "researcher-profile-v1",
    4,
    VectorDistanceMetric.Cosine,
    VectorMetadata.NonFilterableKeys
  )

  /** A clock and sleeper that never wait: the sleeper advances the clock by what it was asked. */
  private final class FakeTime extends Clock with Sleeper {
    @volatile var now = 1793000000000L
    val sleeps = Vector.newBuilder[Long]
    def nowMillis(): Long = now
    def sleep(millis: Long): Unit = { sleeps += millis; now += millis }
  }

  private def retrier(t: FakeTime, attempts: Int = 4): Retrier =
    new Retrier(RetryPolicy.of(attempts, 100L, 2000L, 60000L).toOption.get, t, t, () => 0.5)

  private def meta(
      entity: String,
      text: String,
      model: String = ModelV1,
      run: String = RunId,
      window: TimeWindow = TimeWindow(2015, 2026)
  ): VectorMetadata =
    VectorMetadata(
      entity,
      "researcher-profile",
      Some(window),
      Vector("dblp"),
      model,
      ContentHash.ofText(text),
      run,
      Vector(entity),
      Vector.empty,
      Vector.empty,
      None,
      "researcher-profile-template-v1",
      "collaboration-metrics-v1",
      s"s3://rag-bucket/rag/semantic-text/run=$run/x.json"
    )

  private def keyOf(m: VectorMetadata): String =
    ChunkId.of(
      m.entityId,
      m.summaryVersion,
      m.documentType,
      m.chunkOrdinal,
      m.textHash
    ).toOption.get

  private def rec(
      m: VectorMetadata,
      data: Vector[Float] = Vector(0.1f, 0.2f, 0.3f, 0.4f)
  ): VectorRecord =
    VectorRecord(keyOf(m), data, m)

  private val Ent = "orcid:0000-0002-1825-0097"
  private val Ent2 = "orcid:0000-0002-1694-233X"

  private final class World(attempts: Int = 4) {
    val time = new FakeTime
    val store = new InMemoryVectorStore(Set(Bucket))
    store.createIndex(Bucket, Spec)
    val rejects = new CollectingRejectSink
    val writer = new VectorWriter(
      store,
      Bucket,
      Spec,
      retrier(time, attempts),
      rejects,
      ServiceLimits.S3VectorsPutBatchMax.value.toInt,
      ServiceLimits.S3VectorsPutPayloadBudgetBytes.value
    )
  }

  // ---------------------------------------------------------------------------------------------
  // Duplicate vector keys
  // ---------------------------------------------------------------------------------------------

  test("duplicate vector keys: identical records collapse to one write") {
    val w = new World
    val r = rec(meta(Ent, "profile text one"))
    val out = w.writer.writeDetailed(Vector(r, r, r)).fold(e => fail(e.toString), identity)
    assertEquals(out.report.written, 1)
    assertEquals(out.report.duplicatesCollapsed, 2)
    assertEquals(out.report.rejected, 0)
    assertEquals(w.store.size(Bucket, Spec.indexName), 1)
  }

  test("duplicate vector keys: different records under one key are all rejected, in any order") {
    val m = meta(Ent, "profile text one")
    val a = rec(m)
    val b = rec(m, Vector(0.9f, 0.1f, 0.1f, 0.1f))
    for (input <- Vector(Vector(a, b), Vector(b, a))) {
      val w = new World
      val out = w.writer.writeDetailed(input).fold(e => fail(e.toString), identity)
      assertEquals(out.report.written, 0)
      assertEquals(out.report.rejected, 2)
      assertEquals(w.rejects.all.flatMap(_.codes).distinct, Vector(RejectCode.ConflictingDuplicate))
      assertEquals(out.outcomes(a.key).isInstanceOf[KeyOutcome.Rejected], true)
      assertEquals(w.store.size(Bucket, Spec.indexName), 0, "nothing written for a conflicting key")
    }
  }

  test(
    "a key that does not hash its own text is KEY_TEXT_MISMATCH (one key never names two texts)"
  ) {
    val w = new World
    val m = meta(Ent, "profile text one")
    val forged = VectorRecord(keyOf(meta(Ent, "another text")), Vector(0.1f, 0.2f, 0.3f, 0.4f), m)
    val out = w.writer.writeDetailed(Vector(forged)).fold(e => fail(e.toString), identity)
    assertEquals(out.report.written, 0)
    assertEquals(w.rejects.all.flatMap(_.codes), Vector(RejectCode.KeyTextMismatch))
  }

  test("a rerun of the same load is idempotent: Unchanged, no second write") {
    val w = new World
    val r = rec(meta(Ent, "profile text one"))
    w.writer.write(Vector(r)).fold(e => fail(e.toString), identity)
    val puts = w.store.vectorWriteCount
    val again = w.writer.writeDetailed(Vector(r)).fold(e => fail(e.toString), identity)
    assertEquals(again.report.unchanged, 1)
    assertEquals(again.report.written, 0)
    assertEquals(w.store.vectorWriteCount, puts)
  }

  test("a later run with the same text refreshes metadata but keeps the first stored vector") {
    val w = new World
    val first = rec(meta(Ent, "profile text one"))
    w.writer.write(Vector(first)).fold(e => fail(e.toString), identity)
    val later = rec(meta(Ent, "profile text one", run = Run2), Vector(0.5f, 0.5f, 0.5f, 0.5f))
    val out = w.writer.writeDetailed(Vector(later)).fold(e => fail(e.toString), identity)
    assertEquals(out.outcomes(later.key), KeyOutcome.MetadataRefreshed)
    val stored = w.store.getVectors(Bucket, Spec.indexName, Vector(later.key)).toOption.get.head
    assertEquals(stored.data, first.data, "re-embedding never replaces the stored vector")
    assertEquals(stored.metadata("runId"), scholarchain.storage.vectors.MetaValue.Str(Run2))
  }

  // ---------------------------------------------------------------------------------------------
  // Stale embedding model versions
  // ---------------------------------------------------------------------------------------------

  test(
    "stale model version: a vector of another model under an existing key is EXISTING_CONFLICT"
  ) {
    val w = new World
    val v1 = rec(meta(Ent, "profile text one", model = ModelV1))
    w.writer.write(Vector(v1)).fold(e => fail(e.toString), identity)
    val v2 = rec(meta(Ent, "profile text one", model = ModelV2), Vector(0.4f, 0.3f, 0.2f, 0.1f))
    assertEquals(v2.key, v1.key, "the key binds the text, not the model")
    val out = w.writer.writeDetailed(Vector(v2)).fold(e => fail(e.toString), identity)
    assertEquals(out.report.written, 0)
    assertEquals(w.rejects.all.flatMap(_.codes), Vector(RejectCode.ExistingConflict))
    assert(
      w.rejects.all.head.detail.contains("embedding model version differs"),
      w.rejects.all.head.detail
    )
    val stored = w.store.getVectors(Bucket, Spec.indexName, Vector(v1.key)).toOption.get.head
    assertEquals(
      stored.metadata("modelVersion"),
      scholarchain.storage.vectors.MetaValue.Str(ModelV1)
    )
    assertEquals(stored.data, v1.data)
  }

  test("stale model version: the skip-unchanged check reports a Conflict, never Unchanged") {
    val w = new World
    val v1 = rec(meta(Ent, "profile text one", model = ModelV1))
    w.writer.write(Vector(v1)).fold(e => fail(e.toString), identity)
    val state = new EmbeddingIndexState(w.store, Bucket, retrier(w.time))
    val got = state.check(
      Spec,
      Vector(
        UnitKey(v1.key, v1.metadata.textHash, ModelV2),
        UnitKey(v1.key, v1.metadata.textHash, ModelV1)
      )
    ).fold(e => fail(e.toString), identity)
    // The two UnitKeys share a chunk ID; the map keeps one entry per chunk ID, so check each alone.
    val v2Only =
      state.check(Spec, Vector(UnitKey(v1.key, v1.metadata.textHash, ModelV2))).toOption.get
    assert(v2Only(v1.key).isInstanceOf[UnitState.Conflict], v2Only.toString)
    val v1Only =
      state.check(Spec, Vector(UnitKey(v1.key, v1.metadata.textHash, ModelV1))).toOption.get
    assertEquals(v1Only(v1.key), UnitState.Unchanged)
    assertEquals(got.size, 1)
  }

  test(
    "stale model version: an index bound to one model refuses a binding to another (put-if-absent)"
  ) {
    val time = new FakeTime
    val dynamo = new InMemoryDynamoStore
    val artifacts = new ArtifactRegistryRepository(dynamo, retrier(time))
    val binderA = new VectorIndexBinder(artifacts, Bucket)
    val binderB = new VectorIndexBinder(artifacts, Bucket) // a second process with its own cache
    assertEquals(binderA.bind(Spec, ModelV1, RunId), Right(BindingOutcome.Bound))
    assertEquals(binderB.bind(Spec, ModelV1, Run2), Right(BindingOutcome.AlreadyBound(RunId)))
    val stale = binderB.bind(Spec, ModelV2, Run2)
    assert(stale.left.exists(_.isInstanceOf[StorageError.Conflict]), stale.toString)
    assert(stale.left.exists(_.message.contains("new index version")), stale.toString)
  }

  // ---------------------------------------------------------------------------------------------
  // S3 Vectors throttling and transient failure
  // ---------------------------------------------------------------------------------------------

  test("S3 Vectors throttling: retried with bounded backoff and then written once") {
    val w = new World(attempts = 4)
    w.store.injectFailures(StorageError.Throttled("SlowDown"), StorageError.Transient("503"))
    val r = rec(meta(Ent, "profile text one"))
    val out = w.writer.writeDetailed(Vector(r)).fold(e => fail(e.toString), identity)
    assertEquals(out.outcomes(r.key), KeyOutcome.Written)
    assertEquals(out.report.putRequests, 3, "two failures plus one success")
    assertEquals(w.time.sleeps.result(), Vector(50L, 100L), "full-jitter backoff 0.5 * (100, 200)")
    assertEquals(w.store.size(Bucket, Spec.indexName), 1)
  }

  test(
    "S3 Vectors throttling that outlasts the retry budget: RETRIES_EXHAUSTED, nothing lost silently"
  ) {
    val w = new World(attempts = 3)
    w.store.injectFailures(Vector.fill(10)(StorageError.Throttled("SlowDown"))*)
    val r1 = rec(meta(Ent, "profile text one"))
    val r2 = rec(meta(Ent2, "profile text two"))
    val out = w.writer.writeDetailed(Vector(r1, r2)).fold(e => fail(e.toString), identity)
    assertEquals(out.report.written, 0)
    assertEquals(out.report.rejected, 2)
    assertEquals(out.report.putRequests, 3)
    assertEquals(w.rejects.all.flatMap(_.codes).distinct, Vector(RejectCode.RetriesExhausted))
    assertEquals(w.rejects.all.map(_.recordKey).toSet, Set(r1.key, r2.key))
  }

  test(
    "S3 Vectors transient failure on the existing-key read is retried, then the write proceeds"
  ) {
    val w = new World(attempts = 3)
    w.store.injectReadFailures(StorageError.Transient("connection reset"))
    val r = rec(meta(Ent, "profile text one"))
    val out = w.writer.writeDetailed(Vector(r)).fold(e => fail(e.toString), identity)
    assertEquals(out.outcomes(r.key), KeyOutcome.Written)
  }

  test("a non-retryable whole-operation error (AccessDenied) stops the write and is returned") {
    val w = new World
    w.store.injectFailures(StorageError.AccessDenied("not authorized"))
    val out = w.writer.writeDetailed(Vector(rec(meta(Ent, "profile text one"))))
    assert(out.left.exists(_.isInstanceOf[StorageError.AccessDenied]), out.toString)
    assertEquals(w.store.putRequestCount, 1, "never retried")
  }

  test("one invalid vector in a batch is isolated by bisection; the others are written") {
    val w = new World
    val good = (1 to 7).map(i => rec(meta(Ent, s"profile text $i"))).toVector
    // The service rejects the batch once (validation), then accepts every half that is retried.
    w.store.injectFailures(StorageError.Invalid("bad vector"))
    val out = w.writer.writeDetailed(good).fold(e => fail(e.toString), identity)
    assertEquals(out.report.written, 7, out.toString)
    assertEquals(out.report.rejected, 0)
  }

  // ---------------------------------------------------------------------------------------------
  // DynamoDB conditional-write conflicts
  // ---------------------------------------------------------------------------------------------

  /** A store whose next write of `table` is applied but whose response is lost (Transient). */
  private final class LostResponse(inner: DynamoStore, table: LogicalTable) extends DynamoStore {
    @volatile var loseNext = 1
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition): Either[StorageError, Unit] = {
      val r = inner.putItem(t, item, c)
      if (t == table && r.isRight && loseNext > 0) {
        loseNext -= 1
        Left(StorageError.Transient("socket timeout after the write"))
      } else r
    }
    def getItem(t: LogicalTable, key: Item.Item): Either[StorageError, Option[Item.Item]] =
      inner.getItem(t, key)
    def query(
        t: LogicalTable,
        index: Option[String],
        condition: KeyCondition,
        limit: Int,
        start: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, condition, limit, start)
  }

  private def artifact(hash: String) = ArtifactRecord(
    "neptune-graph/adv-cluster",
    "v1",
    RunId,
    "s3://graph-bucket/plan.json",
    ContentHash.ofText(hash),
    "neptune-load-plan-v1",
    "storage.neptune-loader"
  )

  test(
    "DynamoDB conflict: an immutable record rewritten with other content is CONFLICT, untouched"
  ) {
    val time = new FakeTime
    val dynamo = new InMemoryDynamoStore
    val repo = new ArtifactRegistryRepository(dynamo, retrier(time))
    assertEquals(repo.put(artifact("plan-a")), Right(WriteOutcome.Created))
    assertEquals(repo.put(artifact("plan-a")), Right(WriteOutcome.Unchanged))
    val conflict = repo.put(artifact("plan-b"))
    assert(conflict.left.exists(_.isInstanceOf[StorageError.Conflict]), conflict.toString)
    assertEquals(
      repo.get("neptune-graph/adv-cluster", "v1").map(_.map(_.contentHash)),
      Right(Some(ContentHash.ofText("plan-a")))
    )
    assertEquals(dynamo.itemCount(LogicalTable.ArtifactRegistry), 1)
  }

  test(
    "DynamoDB conflict: a write applied but reported failed is retried into Unchanged, not CONFLICT"
  ) {
    val time = new FakeTime
    val inner = new InMemoryDynamoStore
    val repo = new ArtifactRegistryRepository(
      new LostResponse(inner, LogicalTable.ArtifactRegistry),
      retrier(time)
    )
    assertEquals(repo.put(artifact("plan-a")), Right(WriteOutcome.Unchanged))
    assertEquals(inner.itemCount(LogicalTable.ArtifactRegistry), 1)
  }

  test("DynamoDB conflict: two writers race on one run head; exactly one transition wins") {
    val time = new FakeTime
    val dynamo = new InMemoryDynamoStore
    val ledger = new RunLedgerRepository(dynamo, retrier(time))
    val head = ledger.createHead(RunId, RunStatus.Pending).fold(e => fail(e.toString), identity)
    assert(ledger.createHead(
      RunId,
      RunStatus.Pending
    ).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    val first = ledger.transition(head, RunStatus.Running)
    val second = ledger.transition(head, RunStatus.Failed) // stale version
    assertEquals(first.map(_.version), Right(2L))
    assert(second.left.exists(_.isInstanceOf[StorageError.ConditionFailed]), second.toString)
    assertEquals(ledger.head(RunId).map(_.map(_.status)), Right(Some(RunStatus.Running)))
  }

  test("DynamoDB conflict: a run-head write whose response was lost is recognized by its token") {
    val time = new FakeTime
    val inner = new InMemoryDynamoStore
    val ledger =
      new RunLedgerRepository(new LostResponse(inner, LogicalTable.RunLedger), retrier(time))
    assertEquals(ledger.createHead(RunId, RunStatus.Pending).map(_.version), Right(1L))
  }

  test("an illegal state transition is refused before any write") {
    val time = new FakeTime
    val dynamo = new InMemoryDynamoStore
    val ledger = new RunLedgerRepository(dynamo, retrier(time))
    val head = ledger.createHead(RunId, RunStatus.Pending).fold(e => fail(e.toString), identity)
    val writes = dynamo.writeCount
    assert(ledger.transition(
      head,
      RunStatus.Succeeded
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(dynamo.writeCount, writes)
  }

  test("a load claim is single-flight: the second claimer sees AlreadyClaimed") {
    val time = new FakeTime
    val dynamo = new InMemoryDynamoStore
    val ledger = new RunLedgerRepository(dynamo, retrier(time))
    val plan = "a" * 64
    val one = ledger.claimLoad(RunId, "neptune", plan, "s3://graph-bucket/plan")
    val two = ledger.claimLoad(RunId, "neptune", plan, "s3://graph-bucket/plan")
    assertEquals(one, Right(scholarchain.storage.dynamodb.LoadClaim.Claimed))
    assert(
      two.exists(_.isInstanceOf[scholarchain.storage.dynamodb.LoadClaim.AlreadyClaimed]),
      two.toString
    )
  }

  test("DynamoDB throttling on a conditional write is retried within the bound") {
    val time = new FakeTime
    val dynamo = new InMemoryDynamoStore
    dynamo.injectFailures(StorageError.Throttled("ProvisionedThroughputExceeded"))
    val repo = new ArtifactRegistryRepository(dynamo, retrier(time))
    assertEquals(repo.put(artifact("plan-a")), Right(WriteOutcome.Created))
    dynamo.injectFailures(Vector.fill(10)(StorageError.Throttled("again"))*)
    val exhausted =
      new ArtifactRegistryRepository(dynamo, retrier(time, attempts = 2)).put(artifact("plan-z"))
    assert(exhausted.left.exists(_.isInstanceOf[StorageError.Throttled]), exhausted.toString)
  }
}
