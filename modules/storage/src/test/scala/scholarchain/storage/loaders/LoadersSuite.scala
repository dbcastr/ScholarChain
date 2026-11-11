package scholarchain.storage.loaders

import scholarchain.core.model.{CollaborationMetric, TimeWindow}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.{CollectingRejectSink, RejectCode, RejectedRecord}
import scholarchain.storage.dynamodb.{ArtifactRegistryRepository, InMemoryDynamoStore, LogicalTable}
import scholarchain.storage.embedding.{TextUnit, VectorIndexBinder}
import scholarchain.storage.rows.SemanticSummary
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.s3.{
  InMemoryObjectStore, PutOutcome, S3Layout, S3Location, SemanticTextStore
}
import scholarchain.storage.vectors.{
  InMemoryVectorStore,
  VectorIndexCatalog,
  VectorMetadata,
  VectorQueryFilters,
  VectorReader,
  VectorWriter
}

class LoadersSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val metricRows: Vector[ujson.Value] = Vector(
    metricsRow(metrics(r(0), Window, 2, 1, 2.0)),
    metricsRow(metrics(r(1), Window, 3, 2, 3.0)),
    metricsRow(metrics(r(2), Window, 2, 2, 2.0)),
    metricsRow(metrics(r(3), Window, 2, 2, 2.0)),
    metricsRow(metrics(r(1), Window2, 1, 1, 1.0))
  )

  test("metric items load once; a reload of the same rows writes nothing (idempotent)") {
    val store = new InMemoryDynamoStore
    val loader = new MetricsLoader(store, retrier())
    val first = loader.load(GraphRun, source("researcher-metrics", metricRows), 3, 100).fold(
      e => fail(e.toString),
      identity
    )
    assertEquals((first.metricItemsCreated, first.metricItemsUnchanged), (5, 0))
    assert(first.rankingItemsCreated > 0)
    val writes = store.writeCount
    val second = loader.load(
      GraphRun,
      source("researcher-metrics", metricRows.reverse),
      3,
      100
    ).fold(e => fail(e.toString), identity)
    assertEquals((second.metricItemsCreated, second.metricItemsUnchanged), (0, 5))
    assertEquals(
      (second.rankingItemsCreated, second.rankingItemsUnchanged),
      (0, first.rankingItemsCreated)
    )
    assertEquals(store.writeCount, writes)
  }

  test("metrics prepare validates and rejects without any DynamoDB call; write stores the plan") {
    val store = new InMemoryDynamoStore
    val loader = new MetricsLoader(store, retrier())
    val noProvenance = ujson.Obj.from(metricRows(3).obj.toVector)
    noProvenance.value.remove("provenance")
    val rows = metricRows.updated(3, noProvenance)
    val plan = loader.prepare(GraphRun, source("researcher-metrics", rows), 3, 100)
      .fold(e => fail(e.toString), identity)
    assertEquals((store.callCount, store.writeCount), (0, 0), "prepare touches no table")
    assertEquals(plan.items.size, 4)
    assertEquals(plan.rejects.map(_.codes), Vector(Vector(RejectCode.MissingProvenance)))
    val report = loader.write(plan).fold(e => fail(e.toString), identity)
    assertEquals(report.metricItemsCreated, 4)
    assertEquals(report.rejects, plan.rejects)
    assert(report.rankingItemsCreated > 0)
    assertEquals(
      store.itemCount(LogicalTable.ResearcherMetricCache),
      report.metricItemsCreated + report.rankingItemsCreated
    )
    // load is prepare then write: the same rows give the same report on a fresh table.
    val fresh = new InMemoryDynamoStore
    assertEquals(
      new MetricsLoader(
        fresh,
        retrier()
      ).load(GraphRun, source("researcher-metrics", rows), 3, 100),
      Right(report)
    )
  }

  test(
    "point lookup returns the exact core record; no item exists for an edge endpoint without a metric row"
  ) {
    val store = new InMemoryDynamoStore
    new MetricsLoader(
      store,
      retrier()
    ).load(GraphRun, source("researcher-metrics", metricRows), 3, 100)
    val reader = new MetricsReader(store, retrier(), 10)
    assertEquals(
      reader.metrics(r(1), Window, MetricVersion, GraphRun),
      Right(Some(metrics(r(1), Window, 3, 2, 3.0)))
    )
    assertEquals(reader.metrics(r(1), Window, MetricVersion, OtherRun), Right(None))
    assertEquals(reader.metrics(r(4), Window, MetricVersion, GraphRun), Right(None))
    val pks = store.items(
      LogicalTable.ResearcherMetricCache
    ).flatMap(scholarchain.storage.dynamodb.Item.str(_, "researcherId"))
    assert(!pks.contains(r(4)))
  }

  test("rankings are exact: value descending, ties by researcher ID, bounded by depth and k") {
    val store = new InMemoryDynamoStore
    val loader = new MetricsLoader(store, retrier())
    loader.load(GraphRun, source("researcher-metrics", metricRows), 3, 100)
    val reader = new MetricsReader(store, retrier(), 10)
    val top = reader.topK(
      GraphRun,
      Window,
      MetricVersion,
      CollaborationMetric.WeightedDegree,
      3
    ).fold(e => fail(e.toString), identity)
    val tied = Vector(r(0), r(2), r(3)).sorted(scholarchain.core.ids.IdOrdering).take(2)
    assertEquals(top.map(_.researcherId), r(1) +: tied)
    assertEquals(top.map(_.rank), Vector(1, 2, 3))
    assertEquals(top.map(_.value), Vector(3.0, 2.0, 2.0))
    assertEquals(
      reader.topK(
        GraphRun,
        Window,
        MetricVersion,
        CollaborationMetric.WeightedDegree,
        2
      ).map(_.size),
      Right(2)
    )
    assertEquals(
      reader.topK(
        GraphRun,
        Window2,
        MetricVersion,
        CollaborationMetric.PublicationCount,
        5
      ).map(_.map(_.researcherId)),
      Right(Vector(r(1)))
    )
    // BridgeScore is undefined for every row: no ranking items, rather than zeros.
    assertEquals(
      reader.topK(GraphRun, Window, MetricVersion, CollaborationMetric.BridgeScore, 5),
      Right(Vector.empty)
    )
    assert(reader.topK(
      GraphRun,
      Window,
      MetricVersion,
      CollaborationMetric.WeightedDegree,
      11
    ).isLeft)
  }

  test("metric rows without provenance, of another run, or conflicting duplicates are rejected") {
    val store = new InMemoryDynamoStore
    val noProv = ujson.Obj.from(metricRows.head.obj.value.toVector.filterNot(_._1 == "provenance"))
    val foreign = metricsRow(metrics(r(5), Window, 1, 0, 0.0).copy(provenance =
      prov("spark.researcher-metrics", MetricVersion, Vector(r(5)), OtherRun)
    ))
    val conflicting = metricsRow(metrics(r(0), Window, 2, 1, 2.5))
    val rep = new MetricsLoader(store, retrier())
      .load(
        GraphRun,
        source("researcher-metrics", Vector(noProv, foreign, conflicting) ++ metricRows),
        3,
        100
      )
      .fold(e => fail(e.toString), identity)
    val codes = rep.rejects.map(x => x.recordKey -> x.codes.head)
    assert(codes.contains(r(5) -> RejectCode.RunMismatch))
    assert(codes.exists(_._2 == RejectCode.MissingProvenance))
    assertEquals(codes.count(_ == (r(0) -> RejectCode.ConflictingDuplicate)), 2)
    assertEquals(rep.metricItemsCreated, 4)
  }

  test("an existing metric item with different content is never overwritten") {
    val store = new InMemoryDynamoStore
    val loader = new MetricsLoader(store, retrier())
    loader.load(GraphRun, source("researcher-metrics", metricRows.take(1)), 3, 100)
    val changed = loader.load(
      GraphRun,
      source("researcher-metrics", Vector(metricsRow(metrics(r(0), Window, 2, 1, 9.0)))),
      3,
      100
    ).toOption.get
    assertEquals(changed.rejects.map(_.codes), Vector(Vector(RejectCode.ExistingConflict)))
    assertEquals(
      new MetricsReader(
        store,
        retrier(),
        5
      ).metrics(r(0), Window, MetricVersion, GraphRun).map(_.map(_.weightedDegree)),
      Right(Some(2.0))
    )
  }

  test("metric loads over maxRecords fail instead of loading partially") {
    val store = new InMemoryDynamoStore
    assert(new MetricsLoader(
      store,
      retrier()
    ).load(GraphRun, source("researcher-metrics", metricRows), 3, 2).isLeft)
    assertEquals(store.writeCount, 0)
  }

  // ---- vectors ----------------------------------------------------------------------------------

  private val dim = 4
  private val catalog =
    VectorIndexCatalog.from(vectorsConfig.copy(dimension = dim)).toOption.get

  private final class VEnv {
    val objects = new InMemoryObjectStore(buckets)
    val vectors = new InMemoryVectorStore(Set(vectorBucket))
    catalog.indexes.foreach(vectors.createIndex(vectorBucket, _))
    val sink = new CollectingRejectSink
    val dynamo = new InMemoryDynamoStore
    val binder =
      new VectorIndexBinder(new ArtifactRegistryRepository(dynamo, retrier()), vectorBucket)
    val ledger = new scholarchain.storage.dynamodb.EmbeddingLedgerRepository(
      dynamo,
      retrier(),
      new FakeClock(1000000L)
    )
    val texts = new SemanticTextStore(objects, new S3Layout(storageConfig))
    val loader = new VectorLoader(
      texts,
      catalog,
      spec =>
        new VectorWriter(
          vectors,
          vectorBucket,
          spec,
          retrier(),
          sink,
          100,
          ServiceLimits.S3VectorsPutPayloadBudgetBytes.value
        ),
      binder,
      ledger,
      sink
    )

    def meta(index: String, chunkId: String): scholarchain.storage.vectors.VectorMetadata =
      scholarchain.storage.vectors.VectorMetadata
        .fromWire(vectors.getVectors(
          vectorBucket,
          index,
          Vector(chunkId)
        ).toOption.get.head.metadata)
        .fold(e => fail(e.toString), identity)
  }

  private def unit(s: SemanticSummary): TextUnit = VectorFacets.unitOf(s, communityOf)

  private val profile = summary(
    r(1),
    "researcher-profile",
    "Researcher 1 collaborates with Researcher 0. " * 40,
    Vector(r(0), r(1), w(1)),
    Some(Window)
  )
  private val topicUnit =
    summary("openalex:T10", "topic-summary", "Topic ten.", Vector("openalex:T10", w(2)), None)
  private val community =
    summary("comm-1", "community-summary", "Community one.", Vector("comm-1"), Some(Window))
  private def communityOf: (String, TimeWindow) => Option[String] =
    (id, w) => if (id == r(1) && w == Window) Some("comm-1") else None
  private def units = Vector(
    EmbeddedUnit(unit(profile), Vector(1f, 0f, 0f, 0f), "embed-model-v1"),
    EmbeddedUnit(unit(topicUnit), Vector(0f, 1f, 0f, 0f), "embed-model-v1"),
    EmbeddedUnit(unit(community), Vector(0f, 0f, 1f, 0f), "embed-model-v1")
  )

  test("vector loading puts long text in S3 and only a reference plus compact facets in metadata") {
    val env = new VEnv
    val report =
      env.loader.load(GraphRun, units).fold(e => fail(e.toString), identity)
    val reports = report.perIndex
    assertEquals(report.facetTruncations, Vector.empty)
    assertEquals(
      reports.keySet,
      Set("researcher-profile-v1", "topic-institution-summary-v1", "collaboration-community-v1")
    )
    assertEquals(reports.values.map(_.written).sum, 3)
    val stored = env.vectors.getVectors(
      vectorBucket,
      "researcher-profile-v1",
      Vector(profile.chunkId)
    ).toOption.get.head
    val m = scholarchain.storage.vectors.VectorMetadata.fromWire(stored.metadata).toOption.get
    assertEquals(
      m.textRef,
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/run=$GraphRun/${profile.chunkId}.json"
    )
    assertEquals(
      (m.entityId, m.textHash, m.runId, m.modelVersion),
      (r(1), profile.textHash, GraphRun, "embed-model-v1")
    )
    assertEquals(m.researcherIds, Vector(r(0), r(1)).sorted(scholarchain.core.ids.IdOrdering))
    assertEquals(m.communityId, Some("comm-1"))
    assertEquals(m.sourceDatasets, Vector("dblp", "openalex"))
    assert(!stored.metadata.values.exists {
      case scholarchain.storage.vectors.MetaValue.Str(s) => s.contains("collaborates");
      case _ => false
    })
    val text = env.objects.get(S3Location.parse(m.textRef).toOption.get).toOption.flatten.get.text
    assert(text.contains("collaborates with Researcher 0"))
    val topicMeta = env.vectors.getVectors(
      vectorBucket,
      "topic-institution-summary-v1",
      Vector(topicUnit.chunkId)
    ).toOption.get.head.metadata
    assertEquals(
      topicMeta("topicIds"),
      scholarchain.storage.vectors.MetaValue.StrList(Vector("openalex:T10"))
    )
    assert(!topicMeta.contains("windowStartYear"))
  }

  test("vector loading is idempotent: a reload creates no objects and no vectors") {
    val env = new VEnv
    env.loader.load(GraphRun, units)
    val (objects, vectors) = (env.objects.writeCount, env.vectors.vectorWriteCount)
    val again = env.loader.load(GraphRun, units).fold(e => fail(e.toString), identity)
    assertEquals(again.perIndex.values.map(_.unchanged).sum, 3)
    assertEquals((env.objects.writeCount, env.vectors.vectorWriteCount), (objects, vectors))
    assert(env.sink.all.isEmpty)
  }

  test(
    "units of another run, unknown document types, and bad model versions are rejected before writing"
  ) {
    val env = new VEnv
    val foreign = EmbeddedUnit(
      unit(summary(r(2), "researcher-profile", "x", Vector(r(2)), Some(Window), OtherRun)),
      Vector(1f, 1f, 0f, 0f),
      "m-1"
    )
    // A document type no index stores (a valid unit, so only the catalog refuses it).
    val freeText = summary(r(3), "free-text", "free", Vector(r(3)), None)
    val unknown = EmbeddedUnit(unit(freeText), Vector(1f, 0f, 0f, 0f), "m-1")
    val badModel = EmbeddedUnit(unit(profile), Vector(1f, 0f, 0f, 0f), "model with spaces")
    val wrongDim = EmbeddedUnit(unit(profile), Vector(1f, 0f), "m-1")
    val noProvenance =
      EmbeddedUnit(unit(profile).copy(provenance = null), Vector(1f, 0f, 0f, 0f), "m-1")
    env.loader.load(GraphRun, Vector(foreign, unknown, badModel, wrongDim, noProvenance))
    assertEquals(
      env.sink.all.map(_.codes.head),
      Vector(
        RejectCode.RunMismatch,
        RejectCode.ContractViolation,
        RejectCode.MetadataMalformed,
        RejectCode.DimensionMismatch,
        RejectCode.MissingProvenance
      )
    )
    assertEquals(env.objects.writeCount, 0)
  }

  test("vector precheck finds exactly the store-free rejects of a load, without any store call") {
    val env = new VEnv
    val foreign = EmbeddedUnit(
      unit(summary(r(2), "researcher-profile", "x", Vector(r(2)), Some(Window), OtherRun)),
      Vector(1f, 1f, 0f, 0f),
      "m-1"
    )
    val unknown =
      EmbeddedUnit(unit(summary(r(3), "free-text", "free", Vector(r(3)), None)), Vector(1f), "m-1")
    val badModel = EmbeddedUnit(unit(topicUnit), Vector(0f, 1f, 0f, 0f), "model with spaces")
    val wrongDim = EmbeddedUnit(unit(community), Vector(1f, 0f), "m-1")
    val zero = EmbeddedUnit(unit(profile), Vector(0f, 0f, 0f, 0f), "m-1")
    val mixed = Vector(units(1), foreign, unknown, badModel, wrongDim, zero)
    val pre = env.loader.precheck(GraphRun, mixed)
    // Nothing is bound, stored, written or read.
    assertEquals(
      (env.objects.writeCount, env.vectors.vectorWriteCount, env.dynamo.callCount),
      (0, 0, 0)
    )
    assertEquals(env.sink.all, Vector.empty)
    assertEquals(
      pre.map(_.codes.head),
      Vector(
        RejectCode.RunMismatch,
        RejectCode.ContractViolation,
        RejectCode.MetadataMalformed,
        RejectCode.DimensionMismatch,
        RejectCode.NonFiniteVector
      )
    )
    // The load produces the same rejects, record for record, and writes the valid unit.
    val report = env.loader.load(GraphRun, mixed).fold(e => fail(e.toString), identity)
    assertEquals(env.sink.all.sortBy(_.recordKey), pre.sortBy(_.recordKey))
    assertEquals(report.perIndex.values.map(_.written).sum, 1)
    assertEquals(env.loader.precheck(GraphRun, units), Vector.empty)
  }

  test("an index bound to one embedding model refuses a load under another model") {
    val env = new VEnv
    env.loader.load(GraphRun, units).fold(e => fail(e.toString), identity)
    val v2 = units.map(_.copy(modelVersion = "embed-model-v2"))
    val refused = env.loader.load(GraphRun, v2)
    assert(refused.left.exists(_.isInstanceOf[scholarchain.storage.common.StorageError.Conflict]))
    assert(refused.left.exists(_.message.contains("embed-model-v1")), refused.toString)
    assertEquals(env.vectors.vectorWriteCount, 3)
  }

  test(
    "loaded vectors are retrievable with typed filters (researcher, window, source, document type)"
  ) {
    val env = new VEnv
    env.loader.load(GraphRun, units)
    val reader = new VectorReader(env.vectors, vectorBucket, 10)
    val spec = catalog.indexFor("researcher-profile").get
    val f = VectorQueryFilters.none.copy(
      researcherId = Some(r(0)),
      sourceDatasets = Vector("dblp"),
      documentTypes = Vector("researcher-profile")
    )
    val (hits, bad) = reader.query(spec, Vector(1f, 0f, 0f, 0f), 5, f).toOption.get
    assertEquals(hits.map(_._1), Vector(profile.chunkId))
    assert(bad.isEmpty)
    val none = reader.query(
      spec,
      Vector(1f, 0f, 0f, 0f),
      5,
      VectorQueryFilters.none.copy(sourceDatasets = Vector("crossref"))
    ).toOption.get
    assertEquals(none._1, Vector.empty)
  }

  test("rejected records are written once to the configured reports bucket as JSON Lines") {
    val objects = new InMemoryObjectStore(buckets)
    val layout = new S3Layout(storageConfig)
    val rs = Vector(
      RejectedRecord.of("neptune", "graph-nodes", "b", Vector("X"), "d", None, None),
      RejectedRecord.of("neptune", "graph-nodes", "a", Vector("Y"), "d", None, None)
    )
    assertEquals(
      RejectReport.write(objects, layout, GraphRun, "neptune", rs),
      Right(PutOutcome.Created)
    )
    assertEquals(
      RejectReport.write(objects, layout, GraphRun, "neptune", rs.reverse),
      Right(PutOutcome.AlreadyPresent)
    )
    val loc = layout.rejects(GraphRun, "neptune").toOption.get
    assertEquals(
      loc.uri,
      s"s3://reports-bucket/reports/storage-load/run=$GraphRun/rejects/neptune.jsonl"
    )
    assertEquals(
      objects.get(loc).toOption.flatten.get.text.split("\n").map(l =>
        ujson.read(l)("recordKey").str
      ).toVector,
      Vector("a", "b")
    )
  }

  /** The units of a later graph run: same texts (same keys), another community for the profile. */
  private def laterRun(newCommunity: String): Vector[TextUnit] =
    units.map { u =>
      val s = u.unit
      val later = summary(s.entityId, s.documentType, s.text, s.evidenceRefs, s.window, OtherRun)
      VectorFacets.unitOf(
        later,
        (id, w) => if (id == r(1) && w == Window) Some(newCommunity) else None
      )
    }

  test(
    "direct path: a later run's unchanged units are refreshed (run, community, text pointer) " +
      "without embedding; the earlier run's documents stay"
  ) {
    val env = new VEnv
    env.loader.load(GraphRun, units).fold(e => fail(e.toString), identity)
    val dataBefore =
      env.vectors.getVectors(vectorBucket, "researcher-profile-v1", Vector(profile.chunkId))
        .toOption.get.head.data
    val oldRef = env.meta("researcher-profile-v1", profile.chunkId).textRef
    val later = laterRun("comm-9")
    assertEquals(later.map(_.chunkId), units.map(_.unit.chunkId))
    // refresh takes text units, no embeddings: rag calls it for units the check said Unchanged.
    val report =
      env.loader.refresh(OtherRun, "embed-model-v1", later).fold(e => fail(e.toString), identity)
    assertEquals(report.perIndex.values.map(_.metadataRefreshed).sum, 3)
    assertEquals(report.perIndex.values.map(r => r.written + r.rejected).sum, 0)
    assert(env.sink.all.isEmpty, env.sink.all.toString)
    val m = env.meta("researcher-profile-v1", profile.chunkId)
    assertEquals((m.runId, m.communityId), (OtherRun, Some("comm-9")))
    assertEquals(
      m.textRef,
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/run=$OtherRun/${profile.chunkId}.json"
    )
    // The vector data is the first stored embedding; the new document carries the new facets.
    assertEquals(
      env.vectors.getVectors(vectorBucket, "researcher-profile-v1", Vector(profile.chunkId))
        .toOption.get.head.data,
      dataBefore
    )
    val spec = catalog.indexFor("researcher-profile").get
    assertEquals(
      env.texts.resolve(m.textRef, profile.chunkId, spec.indexName, OtherRun, m.textHash)
        .map(d => (d.runId, d.communityId, d.provenance.runId)),
      Right((OtherRun, Some("comm-9"), OtherRun))
    )
    assertEquals(
      env.texts.resolve(oldRef, profile.chunkId, spec.indexName, GraphRun, m.textHash)
        .map(_.communityId),
      Right(Some("comm-1"))
    )
    // The refreshes are recorded in the later run's RunLedger.
    assertEquals(
      env.ledger.summary(OtherRun, 100).map(_.done),
      Right(Map(scholarchain.storage.dynamodb.EmbeddingOutcome.MetadataRefreshed -> 3))
    )
    // Again: already current, nothing written.
    val writes = env.vectors.vectorWriteCount
    val again =
      env.loader.refresh(OtherRun, "embed-model-v1", later).fold(e => fail(e.toString), identity)
    assertEquals(again.perIndex.values.map(_.unchanged).sum, 3)
    assertEquals(env.vectors.vectorWriteCount, writes)
  }

  test("direct path: refresh never embeds, never changes a model, and rejects a missing vector") {
    val env = new VEnv
    env.loader.load(GraphRun, units.take(2)).fold(e => fail(e.toString), identity)
    val later = laterRun("comm-9")
    // The community summary was never embedded: VECTOR_MISSING (it needs load, with an embedding).
    val report =
      env.loader.refresh(OtherRun, "embed-model-v1", later).fold(e => fail(e.toString), identity)
    assertEquals(report.perIndex.values.map(_.metadataRefreshed).sum, 2)
    assertEquals(report.perIndex("collaboration-community-v1").rejected, 1)
    assertEquals(
      env.sink.all.map(x => x.recordKey -> x.codes),
      Vector(community.chunkId -> Vector(RejectCode.VectorMissing))
    )
    assertEquals(env.vectors.size(vectorBucket, "collaboration-community-v1"), 0)
    // Another model: the index binding refuses it before anything is written.
    val writes = (env.objects.writeCount, env.vectors.vectorWriteCount)
    assert(env.loader.refresh(OtherRun, "embed-model-v2", later.take(1)).left.exists(
      _.isInstanceOf[scholarchain.storage.common.StorageError.Conflict]
    ))
    assertEquals((env.objects.writeCount, env.vectors.vectorWriteCount), writes)
    // Units of another run, or without provenance, are rejected as on the load path.
    val before = env.sink.count
    env.loader.refresh(
      GraphRun,
      "embed-model-v1",
      Vector(later.head, later(1).copy(provenance = null))
    )
    assertEquals(
      env.sink.all.drop(before).map(_.codes.head),
      Vector(RejectCode.RunMismatch, RejectCode.MissingProvenance)
    )
  }

  private def extraResearcher(i: Int): String =
    s"sc-researcher:er-v1:${scholarchain.core.ids.Hashing.sha256Hex(s"extra$i".getBytes("UTF-8"))}"

  test(
    "facets above the metadata list bound are truncated visibly: reported per unit, entity kept"
  ) {
    val env = new VEnv
    val members = researchers ++ (0 until 14).map(extraResearcher)
    val big =
      summary("comm-9", "community-summary", "Big community.", "comm-9" +: members, Some(Window))
    // A researcher profile whose own ID sorts last must still carry its own ID.
    val self = members.max(scholarchain.core.ids.IdOrdering)
    val crowded = summary(self, "researcher-profile", "Crowded profile.", members, Some(Window))
    val report = env.loader.load(
      GraphRun,
      Vector(
        EmbeddedUnit(unit(big), Vector(0f, 0f, 1f, 0f), "embed-model-v1"),
        EmbeddedUnit(unit(crowded), Vector(1f, 0f, 0f, 0f), "embed-model-v1"),
        units.head
      )
    ).fold(e => fail(e.toString), identity)
    assertEquals(report.perIndex.values.map(_.written).sum, 3)
    assertEquals(report.truncatedUnits, 2)
    assertEquals(
      report.facetTruncations.map(t => (t.chunkId, t.facet, t.total, t.kept.size)).toSet,
      Set(
        (big.chunkId, VectorFacets.Researchers, 20, VectorMetadata.MaxListItems),
        (crowded.chunkId, VectorFacets.Researchers, 20, VectorMetadata.MaxListItems)
      )
    )
    val kept = report.facetTruncations.find(_.chunkId == crowded.chunkId).get.kept
    assert(kept.contains(self), kept.toString)
    val meta =
      env.vectors.getVectors(vectorBucket, "researcher-profile-v1", Vector(crowded.chunkId))
        .toOption.get.head.metadata
    assertEquals(
      scholarchain.storage.vectors.VectorMetadata.fromWire(meta).map(_.researcherIds),
      Right(kept)
    )
    // Truncation is not a reject: nothing went to the reject sink.
    assert(env.sink.all.isEmpty, env.sink.all.toString)
  }
}
