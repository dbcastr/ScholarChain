package scholarchain.storage.vectors

import scholarchain.core.config.VectorDistanceMetric
import scholarchain.core.model.TimeWindow
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.{CollectingRejectSink, RejectCode, StorageError}
import scholarchain.storage.limits.ServiceLimits

class VectorSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val dim = 8
  private val catalog =
    VectorIndexCatalog.from(vectorsConfig.copy(dimension = dim)).toOption.get
  private val spec = catalog.indexFor("researcher-profile").get

  private def meta(
      entity: String,
      window: Option[TimeWindow] = Some(Window),
      run: String = GraphRun,
      model: String = "embed-model-v1",
      text: String = null
  ): VectorMetadata =
    VectorMetadata(
      entity,
      "researcher-profile",
      window,
      Vector("dblp", "openalex"),
      model,
      scholarchain.core.ids.ContentHash.ofText(if (text == null) entity else text),
      run,
      Vector(entity),
      Vector.empty,
      Vector.empty,
      Some("comm-1"),
      SummaryVersion,
      MetricVersion,
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/$entity.json"
    )

  private def text(i: Int): String = s"profile $i"

  /** The metadata of record `i`: its text identity is the one its key was derived from. */
  private def metaFor(
      i: Int,
      window: Option[TimeWindow] = Some(Window),
      run: String = GraphRun,
      model: String = "embed-model-v1"
  ): VectorMetadata = meta(r(i % 6), window, run, model, text(i))

  private def key(i: Int): String =
    summary(r(i % 6), "researcher-profile", text(i), Vector(r(i % 6)), Some(Window)).chunkId

  private def vec(i: Int, seed: Float = 1f): Vector[Float] =
    Vector.tabulate(dim)(j => if (j == i % dim) seed else 0.1f)

  private def record(i: Int, m: VectorMetadata = null): VectorRecord =
    VectorRecord(key(i), vec(i), if (m == null) metaFor(i) else m)

  private def env(maxBatch: Int = 500) = {
    val store = new InMemoryVectorStore(Set(vectorBucket))
    assertEquals(store.createIndex(vectorBucket, spec), Right(IndexOutcome.Created))
    val sink = new CollectingRejectSink
    val writer = new VectorWriter(
      store,
      vectorBucket,
      spec,
      retrier(),
      sink,
      maxBatch,
      ServiceLimits.S3VectorsPutPayloadBudgetBytes.value
    )
    (store, sink, writer)
  }

  test("the catalog binds the five required indexes to Spark document types from configuration") {
    assertEquals(
      catalog.indexes.map(_.indexName),
      Vector(
        "collaboration-community-v1",
        "collaboration-path-v1",
        "paper-abstract-v1",
        "researcher-profile-v1",
        "topic-institution-summary-v1"
      )
    )
    assertEquals(catalog.indexFor("work-summary").map(_.indexName), Some("paper-abstract-v1"))
    assertEquals(
      catalog.indexFor("topic-summary").map(_.indexName),
      Some("topic-institution-summary-v1")
    )
    assert(VectorIndexCatalog.from(
      vectorsConfig.copy(indexes = vectorsConfig.indexes - "paths")
    ).isLeft)
    assert(VectorIndexCatalog.from(vectorsConfig.copy(dimension = 5000)).isLeft)
    assert(VectorIndexCatalog.from(vectorsConfig.copy(vectorBucket = "Bad_Bucket")).isLeft)
  }

  test("index creation is idempotent and refuses a different spec under the same name") {
    val store = new InMemoryVectorStore(Set(vectorBucket))
    assertEquals(store.createIndex(vectorBucket, spec), Right(IndexOutcome.Created))
    assertEquals(store.createIndex(vectorBucket, spec), Right(IndexOutcome.AlreadyExists))
    assert(store.createIndex(
      vectorBucket,
      spec.copy(dimension = dim + 1)
    ).left.exists(_.isInstanceOf[StorageError.Conflict]))
  }

  test(
    "metadata carries the required identity fields and stays compact: text never goes into metadata"
  ) {
    val m = meta(r(0))
    assertEquals(VectorMetadata.check(m.wire), Vector.empty)
    VectorMetadata.RequiredKeys.foreach(k => assert(m.wire.contains(k), k))
    assert(m.wire.contains("windowStartYear") && m.wire.contains("windowEndYear"))
    assert(VectorMetadata.jsonBytes(m.filterable) <=
      ServiceLimits.S3VectorsFilterableMetadataBytes.value)
    assertEquals(
      VectorMetadata.NonFilterableKeys.toSet,
      m.copy(chunkOrdinal = Some(0)).nonFilterable.keySet
    )
    assertEquals(m.nonFilterable.keySet, VectorMetadata.NonFilterableKeys.toSet - "chunkOrdinal")
    val stuffed = m.wire + ("text" -> MetaValue.Str("short"))
    assert(VectorMetadata.check(stuffed).exists(_._1 == RejectCode.MetadataTooLarge))
    val longEntity = meta("x" * 300)
    assert(VectorMetadata.check(longEntity.wire).exists(_._1 == RejectCode.MetadataTooLarge))
    val manyIds = m.copy(researcherIds = Vector.fill(9)(r(0)))
    assert(VectorMetadata.check(manyIds.wire).exists(_._1 == RejectCode.MetadataTooLarge))
  }

  test("metadata decoding rejects missing and malformed fields") {
    val m = meta(r(0))
    assertEquals(VectorMetadata.fromWire(m.wire), Right(m))
    val missing = VectorMetadata.fromWire(m.wire - "textHash" - "runId").left.toOption.get
    assertEquals(
      missing.filter(_._1 == RejectCode.MetadataMissing).map(_._2).toSet,
      Set("textHash missing", "runId missing")
    )
    val wrongType = VectorMetadata.fromWire(m.wire.updated(
      "windowStartYear",
      MetaValue.Str("2015")
    )).left.toOption.get
    assert(wrongType.exists(_._1 == RejectCode.MetadataMalformed))
    val noWindow =
      VectorMetadata.fromWire(m.wire - "windowStartYear" - "windowEndYear").left.toOption.get
    assert(noWindow.exists(e =>
      e._1 == RejectCode.MetadataMissing && e._2.contains("needs a window")
    ))
    val badHash = VectorMetadata.fromWire(m.wire.updated(
      "textHash",
      MetaValue.Str("md5:abc")
    )).left.toOption.get
    assert(badHash.exists(_._1 == RejectCode.MetadataMalformed))
    val badSource = VectorMetadata.fromWire(m.wire.updated(
      "sourceDatasets",
      MetaValue.StrList(Vector("wikipedia"))
    )).left.toOption.get
    assert(badSource.exists(_._1 == RejectCode.MetadataMalformed))
  }

  test("typed filters render to S3 Vectors filter JSON and select the right vectors") {
    val f = VectorQueryFilters(
      Some(r(1)),
      Some(Window -> WindowMatch.Overlapping),
      Vector("dblp"),
      Vector.empty,
      Vector.empty,
      Some("comm-1"),
      Vector("researcher-profile"),
      Some(GraphRun)
    ).toFilter.get
    val json = VectorFilter.toJson(f)
    assertEquals(json("$and").arr.size, 7)
    assertEquals(json("$and")(0)("$or")(0)("entityId")("$eq").str, r(1))
    assert(VectorFilter.matches(f, meta(r(1)).wire))
    assert(!VectorFilter.matches(f, meta(r(2)).wire))
    assert(!VectorFilter.matches(f, meta(r(1), run = OtherRun).wire))
    val within = VectorQueryFilters.none.copy(window =
      Some(TimeWindow(2016, 2030) -> WindowMatch.Within)
    ).toFilter.get
    assert(!VectorFilter.matches(within, meta(r(1)).wire))
    val exact =
      VectorQueryFilters.none.copy(window = Some(Window -> WindowMatch.Exact)).toFilter.get
    assert(VectorFilter.matches(exact, meta(r(1)).wire))
    val researcherInList = VectorQueryFilters.none.copy(researcherId = Some(r(4))).toFilter.get
    assert(VectorFilter.matches(
      researcherInList,
      meta(r(1)).copy(researcherIds = Vector(r(1), r(4))).wire
    ))
    assertEquals(VectorQueryFilters.none.toFilter, None)
  }

  test("writes are batched within the PutVectors limit and are idempotent on reload") {
    val (store, sink, writer) = env(maxBatch = 4)
    val records = (0 until 6).map(i => record(i)).toVector
    val first = writer.write(records).fold(e => fail(e.toString), identity)
    assertEquals((first.written, first.rejected), (6, 0))
    assertEquals(store.putRequestCount, 2)
    val second = writer.write(records).fold(e => fail(e.toString), identity)
    assertEquals((second.written, second.unchanged, second.putRequests), (0, 6, 0))
    assertEquals(store.vectorWriteCount, 6)
    assertEquals(store.size(vectorBucket, spec.indexName), 6)
    assert(sink.all.isEmpty)
  }

  test(
    "duplicate keys in one load: identical ones collapse, conflicting ones are all rejected in any order"
  ) {
    val (store, sink, writer) = env()
    val a = record(0)
    val b = record(0, metaFor(0, model = "embed-model-v2"))
    val rep = writer.write(Vector(a, record(1), record(1), b)).fold(e => fail(e.toString), identity)
    assertEquals((rep.written, rep.duplicatesCollapsed, rep.rejected), (1, 1, 2))
    assertEquals(
      sink.all.map(x => x.recordKey -> x.codes),
      Vector.fill(2)(a.key -> Vector(RejectCode.ConflictingDuplicate))
    )
    assertEquals(store.size(vectorBucket, spec.indexName), 1)
    val (_, _, reversedWriter) = env()
    val rep2 =
      reversedWriter.write(Vector(b, record(1), a, record(1))).fold(e => fail(e.toString), identity)
    assertEquals((rep2.written, rep2.duplicatesCollapsed, rep2.rejected), (1, 1, 2))
  }

  test("the service rejects duplicate keys and oversize batches in one request") {
    val (store, _, _) = env()
    assert(store.putVectors(
      vectorBucket,
      spec.indexName,
      Vector(record(0), record(0))
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    val many = (0 until 501).map(i => VectorRecord(f"chunk-$i%064x", vec(i), meta(r(0)))).toVector
    assert(store.putVectors(
      vectorBucket,
      spec.indexName,
      many
    ).left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    assert(store.queryVectors(
      vectorBucket,
      spec.indexName,
      vec(0),
      101,
      None
    ).left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    assert(store.getVectors(vectorBucket, spec.indexName, Vector.fill(101)("k")).isLeft)
  }

  test(
    "an existing vector's text and model never change: a later run's metadata is refreshed with " +
      "the stored data, another model is rejected"
  ) {
    val (store, sink, writer) = env()
    writer.write(Vector(record(0), record(1)))
    // Same key, text and model; later run with another community: refreshed in place. The record
    // carries other floats (a re-embedding); the first stored embedding is kept.
    val newerRun = record(0, metaFor(0, run = OtherRun).copy(communityId = Some("comm-2")))
      .copy(data = vec(0, seed = 0.5f))
    val changed = record(1, metaFor(1, model = "embed-model-v2"))
    val rep = writer.write(Vector(newerRun, changed)).fold(e => fail(e.toString), identity)
    assertEquals((rep.metadataRefreshed, rep.rejected, rep.written), (1, 1, 0))
    assertEquals(
      sink.all.map(x => x.recordKey -> x.codes),
      Vector(changed.key -> Vector(RejectCode.ExistingConflict))
    )
    val stored = store.getVectors(vectorBucket, spec.indexName, Vector(key(0))).toOption.get.head
    assertEquals(VectorMetadata.fromWire(stored.metadata), Right(newerRun.metadata))
    assertEquals(stored.data, vec(0))
    val kept = store.getVectors(vectorBucket, spec.indexName, Vector(key(1))).toOption.get.head
    assertEquals(VectorMetadata.fromWire(kept.metadata), Right(metaFor(1)))
    // A filter on the new run's community finds the refreshed vector, the old one does not.
    val byCommunity = (c: String) =>
      store.queryVectors(
        vectorBucket,
        spec.indexName,
        vec(0),
        10,
        VectorQueryFilters.none.copy(communityId = Some(c), runId = Some(OtherRun)).toFilter
      ).toOption.get.map(_.key)
    assertEquals(byCommunity("comm-2"), Vector(key(0)))
    assertEquals(byCommunity("comm-1"), Vector.empty)
    // Writing the same refreshed record again is unchanged.
    assertEquals(writer.write(Vector(newerRun)).map(r => (r.unchanged, r.written)), Right((1, 0)))
  }

  test(
    "refreshDetailed: metadata only, stored data reused; missing keys, other texts and models are not refreshed"
  ) {
    val (store, sink, writer) = env()
    writer.write(Vector(record(0), record(1), record(2)))
    val writes = store.vectorWriteCount
    val res = writer.refreshDetailed(Vector(
      key(0) -> metaFor(0, run = OtherRun),
      key(1) -> metaFor(1),
      key(2) -> metaFor(2, model = "embed-model-v2"),
      key(3) -> metaFor(3, run = OtherRun)
    )).fold(e => fail(e.toString), identity)
    assertEquals(res.outcomes(key(0)), KeyOutcome.MetadataRefreshed)
    assertEquals(res.outcomes(key(1)), KeyOutcome.Unchanged)
    assertEquals(
      res.outcomes(key(2)).asInstanceOf[KeyOutcome.Rejected].code,
      RejectCode.ExistingConflict
    )
    // Nothing stored under key(3): nothing to refresh, not a reject (the caller embeds it).
    assertEquals(res.outcomes(key(3)), KeyOutcome.Missing)
    assertEquals(
      (res.report.metadataRefreshed, res.report.unchanged, res.report.written, res.report.rejected),
      (1, 1, 0, 1)
    )
    assertEquals(store.vectorWriteCount, writes + 1)
    val stored = store.getVectors(vectorBucket, spec.indexName, Vector(key(0))).toOption.get.head
    assertEquals((stored.data, stored.metadata("runId")), (vec(0), MetaValue.Str(OtherRun)))
    assertEquals(sink.all.map(_.codes.head), Vector(RejectCode.ExistingConflict))
    // A stored key with metadata whose text identity does not hash to it is KEY_TEXT_MISMATCH.
    val mismatch = writer.refreshDetailed(Vector(key(1) -> metaFor(2, run = OtherRun)))
      .fold(e => fail(e.toString), identity)
    assertEquals(
      mismatch.outcomes(key(1)).asInstanceOf[KeyOutcome.Rejected].code,
      RejectCode.KeyTextMismatch
    )
    assertEquals(store.vectorWriteCount, writes + 1)
  }

  test("invalid vectors are rejected up front with their reason") {
    val (_, sink, writer) = env()
    val wrongDim = record(0).copy(data = Vector(1f, 2f))
    val nan = record(1).copy(data = vec(1).updated(0, Float.NaN))
    val zero = record(2).copy(data = Vector.fill(dim)(0f))
    val badKey = record(3).copy(key = "profile-of-r3")
    val noWindow = record(4, metaFor(4, window = None))
    val rep = writer.write(Vector(wrongDim, nan, zero, badKey, noWindow)).fold(
      e => fail(e.toString),
      identity
    )
    assertEquals(rep.rejected, 5)
    val codes = sink.all.map(_.codes.head).toSet
    assert(
      Set(
        RejectCode.DimensionMismatch,
        RejectCode.NonFiniteVector,
        RejectCode.MalformedRow,
        RejectCode.MetadataMissing
      ).subsetOf(codes),
      codes.toString
    )
  }

  /** Delegates to the fake but fails validation for any request containing `bad`. */
  private final class RejectingStore(inner: InMemoryVectorStore, bad: String) extends VectorStore {
    val requests = scala.collection.mutable.ArrayBuffer.empty[Int]
    def vectorBucketExists(b: String): Either[StorageError, Boolean] = inner.vectorBucketExists(b)
    def createIndex(b: String, s: VectorIndexSpec): Either[StorageError, IndexOutcome] =
      inner.createIndex(b, s)
    def getIndex(b: String, i: String): Either[StorageError, Option[VectorIndexSpec]] =
      inner.getIndex(b, i)
    def putVectors(b: String, i: String, vs: Vector[VectorRecord]): Either[StorageError, Unit] = {
      requests += vs.size
      if (vs.exists(_.key == bad)) Left(StorageError.Invalid(s"validation: $bad"))
      else inner.putVectors(b, i, vs)
    }
    def getVectors(
        b: String,
        i: String,
        ks: Vector[String]
    ): Either[StorageError, Vector[StoredVector]] =
      inner.getVectors(b, i, ks)
    def queryVectors(
        b: String,
        i: String,
        q: Vector[Float],
        k: Int,
        f: Option[VectorFilter]
    ): Either[StorageError, Vector[VectorHit]] = inner.queryVectors(b, i, q, k, f)
    def deleteVectors(b: String, i: String, ks: Vector[String]): Either[StorageError, Unit] =
      inner.deleteVectors(b, i, ks)
  }

  test("a vector the service rejects is isolated by bisection; the rest of its batch is written") {
    val inner = new InMemoryVectorStore(Set(vectorBucket))
    assertEquals(inner.createIndex(vectorBucket, spec), Right(IndexOutcome.Created))
    val store = new RejectingStore(inner, key(3))
    val sink = new CollectingRejectSink
    val writer = new VectorWriter(
      store,
      vectorBucket,
      spec,
      retrier(),
      sink,
      500,
      ServiceLimits.S3VectorsPutPayloadBudgetBytes.value
    )
    val rep =
      writer.write((0 until 6).map(i => record(i)).toVector).fold(e => fail(e.toString), identity)
    assertEquals((rep.written, rep.rejected), (5, 1))
    assertEquals(
      sink.all.map(x => x.recordKey -> x.codes),
      Vector(key(3) -> Vector(RejectCode.ServiceRejected))
    )
    assertEquals(inner.size(vectorBucket, spec.indexName), 5)
    // 6 -> 3+3 -> (1+2) -> (1+1): bounded by the bisection depth, never one request per vector
    assert(store.requests.size <= 7, store.requests.toString)
  }

  test("throttling is retried; exhausted retries reject the batch instead of dropping it") {
    val (store, sink, writer) = env()
    store.injectFailures(StorageError.Throttled("a"))
    val ok = writer.write(Vector(record(0))).fold(e => fail(e.toString), identity)
    assertEquals(ok.written, 1)
    store.injectFailures(Vector.fill(10)(StorageError.Throttled("b"))*)
    val bad = writer.write(Vector(record(1))).fold(e => fail(e.toString), identity)
    assertEquals(bad.rejected, 1)
    assert(sink.all.exists(_.codes == Vector(RejectCode.RetriesExhausted)))
  }

  test("writing to an index that does not exist or has a different spec fails fast") {
    val store = new InMemoryVectorStore(Set(vectorBucket))
    val writer =
      new VectorWriter(store, vectorBucket, spec, retrier(), new CollectingRejectSink, 10, 1000L)
    assert(writer.write(Vector(record(0))).left.exists(_.isInstanceOf[StorageError.NotFound]))
    store.createIndex(vectorBucket, spec.copy(distance = VectorDistanceMetric.Euclidean))
    assert(writer.write(Vector(record(0))).left.exists(_.isInstanceOf[StorageError.Conflict]))
    intercept[IllegalArgumentException](new VectorWriter(
      store,
      vectorBucket,
      spec,
      retrier(),
      new CollectingRejectSink,
      501,
      1000L
    ))
  }

  test("queries are bounded, filtered, nearest first, and report hits with malformed metadata") {
    val (store, _, writer) = env()
    writer.write((0 until 4).map(i => record(i)).toVector)
    store.putVectors(
      vectorBucket,
      spec.indexName,
      Vector(VectorRecord(f"chunk-${9}%064x", vec(0, 0.9f), meta(r(0)).copy(textHash = "bad")))
    )
    val reader = new VectorReader(store, vectorBucket, 20)
    val (hits, malformed) =
      reader.query(spec, vec(0), 10, VectorQueryFilters.none).fold(e => fail(e.toString), identity)
    assertEquals(hits.head._1, key(0))
    assertEquals(malformed.map(_._1), Vector(f"chunk-${9}%064x"))
    val (only1, _) = reader.query(
      spec,
      vec(0),
      10,
      VectorQueryFilters.none.copy(researcherId = Some(r(1)))
    ).toOption.get
    assertEquals(only1.map(_._3.entityId).distinct, Vector(r(1)))
    assert(reader.query(spec, vec(0), 21, VectorQueryFilters.none).isLeft)
  }

  test("whole-operation errors fail fast: no bisection, no further batches, one request each") {
    val fatal = Vector(
      StorageError.AccessDenied("s3vectors:PutVectors not allowed"),
      StorageError.NotFound("index deleted"),
      StorageError.LimitExceeded("ServiceQuotaExceeded")
    )
    fatal.foreach { err =>
      val (store, sink, writer) = env(maxBatch = 3)
      store.injectFailures(err)
      // 6 vectors in batches of 3: the first request fails, the second batch is never sent.
      assertEquals(writer.write((0 until 6).map(i => record(i)).toVector), Left(err), err.code)
      assertEquals(store.putRequestCount, 1, err.code)
      assertEquals(store.vectorWriteCount, 0, err.code)
      assertEquals(sink.all, Vector.empty, err.code)
    }
    // The existing-key pre-read denied: no PutVectors at all.
    val (store, _, writer) = env(maxBatch = 3)
    store.injectReadFailures(StorageError.AccessDenied("s3vectors:GetVectors not allowed"))
    assert(writer.write((0 until 6).map(i => record(i)).toVector).left.exists(
      _.isInstanceOf[StorageError.AccessDenied]
    ))
    assertEquals(store.putRequestCount, 0)
  }

  test("only a validation error (INVALID_REQUEST) is bisected") {
    val (store, sink, writer) = env(maxBatch = 6)
    store.injectFailures(StorageError.Invalid("validation"))
    val rep = writer.write((0 until 6).map(i => record(i)).toVector)
      .fold(e => fail(e.toString), identity)
    // 6 fails once, then 3 + 3 succeed.
    assertEquals(store.putRequestCount, 3)
    assertEquals((rep.written, rep.rejected), (6, 0))
    assert(sink.all.isEmpty)
    assert(writer.isPerVector(StorageError.Invalid("x")))
    assert(!writer.isPerVector(StorageError.AccessDenied("x")))
    assert(!writer.isPerVector(StorageError.NotFound("x")))
    assert(!writer.isPerVector(StorageError.LimitExceeded("x")))
  }

  test(
    "a vector key binds to exactly one text: a key that does not hash its text is refused, and a stored key is never rewritten with another text hash or model"
  ) {
    val (store, sink, writer) = env()
    assertEquals(writer.write(Vector(record(0))).map(_.written), Right(1))
    // Same key, metadata naming another text (hash of "profile 1"): the key does not hash it.
    val otherText = record(0, meta(r(0), text = text(1)))
    // Same key, same text, chunk ordinal added: the formula input changed, so the key no longer fits.
    val ordinal = record(0, metaFor(0).copy(chunkOrdinal = Some(2)))
    // Same key and text under another model: the stored vector is kept, the rewrite rejected.
    val otherModel = record(0, metaFor(0, model = "embed-model-v2"))
    val rep = writer.writeDetailed(Vector(otherText)).fold(e => fail(e.toString), identity)
    assertEquals(
      rep.outcomes(key(0)).asInstanceOf[KeyOutcome.Rejected].code,
      RejectCode.KeyTextMismatch
    )
    assert(writer.write(Vector(ordinal)).exists(_.rejected == 1))
    val model = writer.writeDetailed(Vector(otherModel)).fold(e => fail(e.toString), identity)
    model.outcomes(key(0)) match {
      case KeyOutcome.Rejected(code, detail) =>
        assertEquals(code, RejectCode.ExistingConflict)
        assert(detail.contains("embedding model version differs"), detail)
      case other => fail(s"expected a rejection, got $other")
    }
    assertEquals(
      sink.all.map(_.codes.head),
      Vector(RejectCode.KeyTextMismatch, RejectCode.KeyTextMismatch, RejectCode.ExistingConflict)
    )
    // The stored vector still names the first text and model.
    val stored = store.getVectors(vectorBucket, spec.indexName, Vector(key(0))).toOption.get.head
    assertEquals(VectorMetadata.fromWire(stored.metadata), Right(metaFor(0)))
    assertEquals(store.vectorWriteCount, 1)
    // A chunked unit binds through its ordinal.
    val chunkKey = scholarchain.core.ids.ChunkId
      .of(r(0), SummaryVersion, "researcher-profile", Some(2), metaFor(0).textHash).toOption.get
    assertEquals(VectorKeys.bindsText(chunkKey, metaFor(0).copy(chunkOrdinal = Some(2))), Right(()))
    assert(VectorKeys.bindsText(chunkKey, metaFor(0)).isLeft)
  }

  test("per-key outcomes name what happened to every key of a write") {
    val (_, _, writer) = env()
    writer.write(Vector(record(0), record(1)))
    val res = writer.writeDetailed(Vector(
      record(0),
      record(1, metaFor(1, run = OtherRun)),
      record(2),
      record(3).copy(data = Vector(1f))
    )).fold(e => fail(e.toString), identity)
    assertEquals(res.outcomes(key(0)), KeyOutcome.Unchanged)
    assertEquals(res.outcomes(key(1)), KeyOutcome.MetadataRefreshed)
    assertEquals(res.outcomes(key(2)), KeyOutcome.Written)
    assertEquals(
      res.outcomes(key(3)).asInstanceOf[KeyOutcome.Rejected].code,
      RejectCode.DimensionMismatch
    )
    assertEquals(res.outcomes.values.count(KeyOutcome.stored), 3)
  }

  test("the fake compares non-filterable keys as a set, like the service and the writer") {
    val store = new InMemoryVectorStore(Set(vectorBucket))
    assertEquals(store.createIndex(vectorBucket, spec), Right(IndexOutcome.Created))
    val reordered = spec.copy(nonFilterableKeys = spec.nonFilterableKeys.reverse)
    assertNotEquals(reordered.nonFilterableKeys, spec.nonFilterableKeys)
    assertEquals(store.createIndex(vectorBucket, reordered), Right(IndexOutcome.AlreadyExists))
    assert(store.createIndex(
      vectorBucket,
      spec.copy(nonFilterableKeys = spec.nonFilterableKeys.tail)
    )
      .left.exists(_.isInstanceOf[StorageError.Conflict]))
  }
}
