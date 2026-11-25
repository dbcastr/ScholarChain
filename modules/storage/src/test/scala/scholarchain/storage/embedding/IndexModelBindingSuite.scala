package scholarchain.storage.embedding

import scholarchain.core.ids.ContentHash
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  ArtifactRecord,
  ArtifactRegistryRepository,
  DynamoStore,
  InMemoryDynamoStore,
  KeyCondition,
  LogicalTable,
  QueryPage,
  WriteCondition
}
import scholarchain.storage.dynamodb.Item.Item
import scholarchain.storage.vectors.{
  InMemoryVectorStore,
  MetaValue,
  VectorFilter,
  VectorIndexCatalog,
  VectorIndexSpec,
  VectorMetadata,
  VectorQueryFilters,
  VectorReader,
  VectorRecord
}

/**
 * Work order 40: the read-only model-binding startup check (`VectorIndexBinder.boundModel` and
 * `checkModel`) and the `modelVersion` query filter, against the local fakes.
 */
class IndexModelBindingSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val Titan = "amazon.titan-embed-text-v2:0/titan-codec-v1/dim-4/norm/float"
  private val Voyage = "voyage-4-lite/voyage-codec-v1/dim-4/norm/float"

  private val catalogV1 = VectorIndexCatalog.from(vectorsConfig).toOption.get
  private val catalogV2 = VectorIndexCatalog
    .from(vectorsConfig.copy(indexes = vectorsConfig.indexes.map { case (k, v) =>
      k -> v.replaceAll("-v1$", "-v2")
    }))
    .toOption
    .get
  private def spec(c: VectorIndexCatalog, documentType: String): VectorIndexSpec =
    c.indexFor(documentType).get

  private final class Env(store: DynamoStore = new InMemoryDynamoStore) {
    val artifacts = new ArtifactRegistryRepository(store, retrier())
    val binder = new VectorIndexBinder(artifacts, vectorBucket)
    def bindAll(c: VectorIndexCatalog, model: String): Unit =
      c.indexes.foreach(s => assert(binder.bind(s, model, GraphRun).isRight, s.indexName))
  }

  /** Reads of the ArtifactRegistry fail; writes go to an in-memory table. */
  private final class UnreadableStore(e: StorageError) extends DynamoStore {
    private val inner = new InMemoryDynamoStore
    def putItem(t: LogicalTable, i: Item, c: WriteCondition): Either[StorageError, Unit] =
      inner.putItem(t, i, c)
    def getItem(t: LogicalTable, k: Item): Either[StorageError, Option[Item]] = Left(e)
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, c, limit, start)
  }

  // ---- boundModel ------------------------------------------------------------------------------

  test("boundModel is None for an unbound index and names the model once the first write binds") {
    val env = new Env
    val s = spec(catalogV1, "researcher-profile")
    assertEquals(env.binder.boundModel(s), Right(None))
    assertEquals(env.binder.bind(s, Titan, GraphRun), Right(BindingOutcome.Bound))
    assertEquals(env.binder.boundModel(s), Right(Some(Titan)))
    // Only that index is bound; its neighbours and its -v2 successor stay unbound.
    assertEquals(env.binder.boundModel(spec(catalogV1, "community-summary")), Right(None))
    assertEquals(env.binder.boundModel(spec(catalogV2, "researcher-profile")), Right(None))
  }

  test("boundModel sees a binding written by another binder after an earlier lookup (no cache)") {
    val store = new InMemoryDynamoStore
    val reader = new Env(store)
    val writer = new Env(store)
    val s = spec(catalogV1, "paper-abstract")
    assertEquals(reader.binder.boundModel(s), Right(None))
    writer.binder.bind(s, Voyage, OtherRun)
    assertEquals(reader.binder.boundModel(s), Right(Some(Voyage)))
  }

  test("boundModel refuses a binding record that names no model version (CORRUPT)") {
    val env = new Env
    val s = spec(catalogV1, "collaboration-path")
    val forged = ArtifactRecord(
      env.binder.artifactName(s),
      vectorBucket,
      GraphRun,
      s"s3vectors://$vectorBucket/${s.indexName}",
      ContentHash.ofText("forged"),
      env.binder.SchemaVersion,
      "someone-else"
    )
    assert(env.artifacts.put(forged).isRight)
    assert(env.binder.boundModel(s).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    assert(env.binder.checkModel(catalogV1, Titan).left.exists {
      case ModelBindingCheckError.Unreadable(n, _: StorageError.Corrupt) => n == s.indexName
      case _ => false
    })
  }

  // ---- checkModel ------------------------------------------------------------------------------

  test("checkModel passes when every configured index is bound to the expected model") {
    val env = new Env
    env.bindAll(catalogV1, Titan)
    val result = env.binder.checkModel(catalogV1, Titan).fold(e => fail(e.message), identity)
    assertEquals(result.map(_.indexName), catalogV1.indexes.map(_.indexName))
    assertEquals(result.map(_.boundModel).distinct, Vector(Some(Titan)))
  }

  test("checkModel passes for unbound indexes (the first write binds them) and does not bind") {
    val env = new Env
    env.bindAll(catalogV1, Titan)
    // The Voyage deployment points at the empty -v2 set, next to the Titan-bound v1 set.
    val result = env.binder.checkModel(catalogV2, Voyage).fold(e => fail(e.message), identity)
    assertEquals(result.size, 5)
    assertEquals(result.map(_.boundModel).distinct, Vector(None))
    // Read-only: the check bound nothing, so a Titan writer could still bind the v2 set.
    catalogV2.indexes.foreach(s => assertEquals(env.binder.boundModel(s), Right(None)))
    // A partly bound set passes too: bound indexes match, the rest are unbound.
    env.binder.bind(spec(catalogV2, "researcher-profile"), Voyage, OtherRun)
    val partly = env.binder.checkModel(catalogV2, Voyage).fold(e => fail(e.message), identity)
    assertEquals(
      partly.collect { case IndexModelBinding(n, Some(m)) => n -> m },
      Vector("researcher-profile-v2" -> Voyage)
    )
  }

  test("checkModel fails for a mismatched model and names each index bound to another model") {
    val env = new Env
    env.binder.bind(spec(catalogV1, "researcher-profile"), Titan, GraphRun)
    env.binder.bind(spec(catalogV1, "paper-abstract"), Titan, GraphRun)
    env.binder.bind(spec(catalogV1, "community-summary"), Voyage, OtherRun)
    env.binder.checkModel(catalogV1, Voyage) match {
      case Left(e @ ModelBindingCheckError.Mismatched(expected, bucket, indexes)) =>
        assertEquals(expected, Voyage)
        assertEquals(bucket, vectorBucket)
        assertEquals(
          indexes.map(m => m.indexName -> m.boundModel),
          Vector("paper-abstract-v1" -> Titan, "researcher-profile-v1" -> Titan)
        )
        assert(e.message.contains("paper-abstract-v1"), e.message)
        assert(e.message.contains("researcher-profile-v1"), e.message)
        assert(!e.message.contains("collaboration-community-v1"), e.message)
        assert(e.toStorageError.isInstanceOf[StorageError.Conflict])
      case other => fail(s"expected Mismatched, got $other")
    }
    // The same catalog checked for Titan refuses the one Voyage-bound index.
    assert(env.binder.checkModel(catalogV1, Titan).left.exists {
      case ModelBindingCheckError.Mismatched(_, _, Vector(m)) =>
        m.indexName == "collaboration-community-v1" && m.boundModel == Voyage
      case _ => false
    })
  }

  test("checkModel refuses the expected model bound with another dimension or metric") {
    val env = new Env
    val s = spec(catalogV1, "topic-summary")
    env.binder.bind(s.copy(dimension = 8), Titan, GraphRun)
    assert(env.binder.checkModel(catalogV1, Titan).left.exists {
      case ModelBindingCheckError.Mismatched(_, _, Vector(m)) =>
        m.indexName == s.indexName && m.boundModel == Titan && m.reason.contains("dimension")
      case _ => false
    })
  }

  test("checkModel fails closed on an unreadable binding and on a malformed model label") {
    val env = new Env(new UnreadableStore(StorageError.AccessDenied("dynamodb:GetItem denied")))
    env.binder.checkModel(catalogV1, Titan) match {
      case Left(e @ ModelBindingCheckError.Unreadable(_, cause)) =>
        assert(cause.isInstanceOf[StorageError.AccessDenied])
        assertEquals(e.toStorageError, cause)
      case other => fail(s"expected Unreadable, got $other")
    }
    val ok = new Env
    assertEquals(
      ok.binder.checkModel(catalogV1, "bad model"),
      Left(ModelBindingCheckError.InvalidModel("bad model"))
    )
    assert(
      ok.binder.checkModel(catalogV1, "").left.exists(_.toStorageError.isInstanceOf[
        StorageError.Invalid
      ])
    )
  }

  // ---- modelVersion filter ---------------------------------------------------------------------

  test(
    "the modelVersion filter renders as an equality on modelVersion when set, absent when None"
  ) {
    val alone = VectorQueryFilters.none.copy(modelVersion = Some(Voyage)).toFilter
    assertEquals(alone, Some(VectorFilter.Eq("modelVersion", MetaValue.Str(Voyage))))
    assertEquals(
      VectorFilter.toJson(alone.get),
      ujson.Obj("modelVersion" -> ujson.Obj("$eq" -> ujson.Str(Voyage)))
    )
    val combined = VectorQueryFilters.none
      .copy(documentTypes = Vector("researcher-profile"), modelVersion = Some(Titan))
      .toFilter
      .get
    val json = VectorFilter.toJson(combined)
    assertEquals(json("$and").arr.size, 2)
    assertEquals(json("$and")(1)("modelVersion")("$eq").str, Titan)
    // None: no modelVersion condition anywhere, and existing filters render unchanged.
    assertEquals(VectorQueryFilters.none.modelVersion, None)
    assertEquals(VectorQueryFilters.none.toFilter, None)
    val withoutModel =
      VectorQueryFilters.none.copy(documentTypes = Vector("researcher-profile")).toFilter.get
    assertEquals(withoutModel, VectorFilter.In("documentType", Vector("researcher-profile")))
    assert(!VectorFilter.toJson(withoutModel).render().contains("modelVersion"))
  }

  test("a query with a modelVersion filter returns no vector of another model from the fake") {
    val s = spec(catalogV1, "researcher-profile")
    val store = new InMemoryVectorStore(Set(vectorBucket))
    assert(store.createIndex(vectorBucket, s).isRight)
    def meta(i: Int, model: String): VectorMetadata =
      VectorMetadata(
        r(i % 6),
        "researcher-profile",
        Some(Window),
        Vector("dblp"),
        model,
        ContentHash.ofText(s"profile $i $model"),
        GraphRun,
        Vector(r(i % 6)),
        Vector.empty,
        Vector.empty,
        None,
        SummaryVersion,
        MetricVersion,
        s"s3://rag-bucket/semantic-context/researcher-profile-v1/$i.json"
      )
    def vec(i: Int): Vector[Float] = Vector.tabulate(4)(j => if (j == i % 4) 1f else 0.1f)
    // The fake does not enforce the binding, so one index can hold both models here; the Titan
    // vectors are the nearest ones to the query.
    val titan = (0 until 4).map(i => VectorRecord(f"titan-$i%060d", vec(0), meta(i, Titan)))
    val voyage = (0 until 4).map(i => VectorRecord(f"voyage-$i%059d", vec(i), meta(i, Voyage)))
    assert(store.putVectors(vectorBucket, s.indexName, (titan ++ voyage).toVector).isRight)
    val reader = new VectorReader(store, vectorBucket, 20)

    val unfiltered = reader.query(s, vec(0), 8, VectorQueryFilters.none).toOption.get._1
    assertEquals(unfiltered.map(_._3.modelVersion).toSet, Set(Titan, Voyage))

    val (voyageHits, malformed) = reader
      .query(s, vec(0), 8, VectorQueryFilters.none.copy(modelVersion = Some(Voyage)))
      .fold(e => fail(e.toString), identity)
    assertEquals(malformed, Vector.empty)
    assertEquals(voyageHits.size, 4)
    assertEquals(voyageHits.map(_._3.modelVersion).distinct, Vector(Voyage))
    assert(voyageHits.forall(_._1.startsWith("voyage-")))

    val noModel = reader
      .query(s, vec(0), 8, VectorQueryFilters.none.copy(modelVersion = Some("other-model/v1")))
      .toOption
      .get
      ._1
    assertEquals(noModel, Vector.empty)
  }
}
