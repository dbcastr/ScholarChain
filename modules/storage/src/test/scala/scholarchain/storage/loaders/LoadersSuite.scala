package scholarchain.storage.loaders

import scholarchain.core.model.{CollaborationMetric, TimeWindow}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.{CollectingRejectSink, RejectCode, RejectedRecord}
import scholarchain.storage.dynamodb.{InMemoryDynamoStore, LogicalTable}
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
    val loader = new VectorLoader(
      new SemanticTextStore(objects, new S3Layout(storageConfig)),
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
      sink
    )
  }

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
  private def units = Vector(
    EmbeddedUnit(profile, Vector(1f, 0f, 0f, 0f), "embed-model-v1"),
    EmbeddedUnit(topicUnit, Vector(0f, 1f, 0f, 0f), "embed-model-v1"),
    EmbeddedUnit(community, Vector(0f, 0f, 1f, 0f), "embed-model-v1")
  )
  private val communityOf: (String, TimeWindow) => Option[String] =
    (id, w) => if (id == r(1) && w == Window) Some("comm-1") else None

  test("vector loading puts long text in S3 and only a reference plus compact facets in metadata") {
    val env = new VEnv
    val report =
      env.loader.load(GraphRun, units, communityOf).fold(e => fail(e.toString), identity)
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
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/${profile.chunkId}.json"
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
    env.loader.load(GraphRun, units, communityOf)
    val (objects, vectors) = (env.objects.writeCount, env.vectors.vectorWriteCount)
    val again = env.loader.load(GraphRun, units, communityOf).fold(e => fail(e.toString), identity)
    assertEquals(again.perIndex.values.map(_.unchanged).sum, 3)
    assertEquals((env.objects.writeCount, env.vectors.vectorWriteCount), (objects, vectors))
    assert(env.sink.all.isEmpty)
  }

  test(
    "units of another run, unknown document types, and bad model versions are rejected before writing"
  ) {
    val env = new VEnv
    val foreign = EmbeddedUnit(
      summary(r(2), "researcher-profile", "x", Vector(r(2)), Some(Window), OtherRun),
      Vector(1f, 1f, 0f, 0f),
      "m-1"
    )
    val unknown =
      EmbeddedUnit(profile.copy(documentType = "free-text"), Vector(1f, 0f, 0f, 0f), "m-1")
    val badModel = EmbeddedUnit(profile, Vector(1f, 0f, 0f, 0f), "model with spaces")
    env.loader.load(GraphRun, Vector(foreign, unknown, badModel), communityOf)
    assertEquals(
      env.sink.all.map(_.codes.head).toSet,
      Set(RejectCode.RunMismatch, RejectCode.ContractViolation, RejectCode.MetadataMalformed)
    )
    assertEquals(env.objects.writeCount, 0)
  }

  test(
    "loaded vectors are retrievable with typed filters (researcher, window, source, document type)"
  ) {
    val env = new VEnv
    env.loader.load(GraphRun, units, communityOf)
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

  test(
    "an unchanged unit from a later graph run reaches keptExisting through the loader (text and vector)"
  ) {
    val env = new VEnv
    env.loader.load(GraphRun, units, communityOf).fold(e => fail(e.toString), identity)
    val (objects, vectors) = (env.objects.writeCount, env.vectors.vectorWriteCount)
    def later(u: EmbeddedUnit): EmbeddedUnit = {
      val s = u.summary
      u.copy(summary =
        summary(s.entityId, s.documentType, s.text, s.evidenceRefs, s.window, OtherRun)
      )
    }
    val again = units.map(later)
    assertEquals(again.map(_.summary.chunkId), units.map(_.summary.chunkId))
    val report =
      env.loader.load(OtherRun, again, communityOf).fold(e => fail(e.toString), identity)
    assertEquals(report.textsKeptExisting, 3)
    assertEquals(report.perIndex.values.map(_.keptExisting).sum, 3)
    assertEquals(report.perIndex.values.map(_.rejected).sum, 0)
    assert(env.sink.all.isEmpty, env.sink.all.toString)
    // Nothing was rewritten: text objects and vectors still cite the first run.
    assertEquals((env.objects.writeCount, env.vectors.vectorWriteCount), (objects, vectors))
    val stored =
      env.vectors.getVectors(vectorBucket, "researcher-profile-v1", Vector(profile.chunkId))
        .toOption.get.head
    assertEquals(
      scholarchain.storage.vectors.VectorMetadata.fromWire(stored.metadata).map(_.runId),
      Right(GraphRun)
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
        EmbeddedUnit(big, Vector(0f, 0f, 1f, 0f), "embed-model-v1"),
        EmbeddedUnit(crowded, Vector(1f, 0f, 0f, 0f), "embed-model-v1"),
        units.head
      ),
      communityOf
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
