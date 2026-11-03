package scholarchain.storage.loaders

import scholarchain.core.ids.MetricRecordId
import scholarchain.core.model.CollaborationMetric
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  AttrValue, InMemoryDynamoStore, Item, LogicalTable, WriteCondition
}

/**
 * Metric evidence references: every stored metric item and ranking item carries the `core`
 * MetricRecordId of its record (`ResearcherMetrics.metricRecordId`, the `referenceId` of
 * METRIC_RECORD evidence), and readers verify it instead of trusting it.
 */
class MetricEvidenceSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val rows = Vector(
    metrics(r(0), Window, 2, 1, 2.0),
    metrics(r(1), Window, 3, 2, 3.0),
    metrics(r(2), Window, 2, 2, 2.0)
  )

  private def loaded(): InMemoryDynamoStore = {
    val store = new InMemoryDynamoStore
    new MetricsLoader(store, retrier())
      .load(GraphRun, source("researcher-metrics", rows.map(metricsRow(_))), 3, 100)
      .fold(e => fail(e.toString), identity)
    store
  }

  private def isMetricItem(i: Item.Item): Boolean = Item.str(i, "pk").exists(_.startsWith("R#"))
  private def isRankItem(i: Item.Item): Boolean = Item.str(i, "pk").exists(_.startsWith("K#"))

  test("metric items and ranking items carry the core MetricRecordId of their record") {
    val store = loaded()
    val items = store.items(LogicalTable.ResearcherMetricCache)
    val expected = rows.map(m => m.researcherId -> m.metricRecordId.toOption.get).toMap
    // The stored ID is exactly MetricRecordId.of(researcher, window, metric version).
    expected.foreach { case (rid, id) =>
      assert(MetricRecordId.isValid(id))
      assertEquals(
        MetricRecordId.of(rid, Window.startYear, Window.endYear, MetricVersion),
        Right(id)
      )
    }
    val metricItems = items.filter(isMetricItem)
    assertEquals(metricItems.size, 3)
    metricItems.foreach(i =>
      assertEquals(Item.str(i, "metricRecordId"), Item.str(i, "researcherId").flatMap(expected.get))
    )
    val rankItems = items.filter(isRankItem)
    assert(rankItems.nonEmpty)
    rankItems.foreach(i =>
      assertEquals(Item.str(i, "metricRecordId"), Item.str(i, "researcherId").flatMap(expected.get))
    )
    val top = new MetricsReader(store, retrier(), 3)
      .topK(GraphRun, Window, MetricVersion, CollaborationMetric.PublicationCount, 3)
      .fold(e => fail(e.toString), identity)
    assertEquals(top.map(_.metricRecordId), top.map(t => expected(t.researcherId)))
    assertEquals(top.head.researcherId, r(1))
  }

  test("a metric item whose stored MetricRecordId differs from its record is corrupt") {
    val store = loaded()
    val item = store
      .items(LogicalTable.ResearcherMetricCache)
      .find(i => isMetricItem(i) && Item.str(i, "researcherId").contains(r(0)))
      .get
    // A tampered table: the same item carrying another record's ID.
    val tampered = new InMemoryDynamoStore
    val other = rows(1).metricRecordId.toOption.get
    assert(tampered.putItem(
      LogicalTable.ResearcherMetricCache,
      item + ("metricRecordId" -> AttrValue.S(other)),
      WriteCondition.NotExists("pk")
    ).isRight)
    assert(new MetricsReader(tampered, retrier(), 3).metrics(r(0), Window, MetricVersion, GraphRun)
      .left
      .exists(_.isInstanceOf[StorageError.Corrupt]))
    assertEquals(
      new MetricsReader(store, retrier(), 3)
        .metrics(r(0), Window, MetricVersion, GraphRun)
        .map(_.map(_.researcherId)),
      Right(Some(r(0)))
    )
  }

  test("a ranking item without a well-formed MetricRecordId fails the top-k read") {
    val store = loaded()
    val rank = store.items(LogicalTable.ResearcherMetricCache).find(isRankItem).get
    val tampered = new InMemoryDynamoStore
    assert(tampered.putItem(
      LogicalTable.ResearcherMetricCache,
      rank + ("metricRecordId" -> AttrValue.S("metrics/legacy")),
      WriteCondition.NotExists("pk")
    ).isRight)
    val pk = Item.str(rank, "pk").get
    val metric = CollaborationMetric.values.find(m => pk.endsWith("#" + m.wire)).get
    assert(new MetricsReader(tampered, retrier(), 3)
      .topK(GraphRun, Window, MetricVersion, metric, 3)
      .left
      .exists(_.isInstanceOf[StorageError.Corrupt]))
  }
}
