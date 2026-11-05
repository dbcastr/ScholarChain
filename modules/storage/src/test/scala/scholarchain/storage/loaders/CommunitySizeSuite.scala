package scholarchain.storage.loaders

import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{AttrValue, InMemoryDynamoStore, LogicalTable, WriteCondition}
import scholarchain.storage.rows.SparkExportRows
import scholarchain.storage.rows.SourceRow

/**
 * MetricsReader.metricsWithCommunitySize: the stored export-only `communitySize` comes back with
 * the verified metric record, scoped to one graph run, and an inconsistent item is CORRUPT.
 */
class CommunitySizeSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val withCommunity = metrics(r(1), Window, 3, 2, 3.0)
  private val noCommunity = metrics(r(2), Window, 1, 1, 1.0, community = None)
  private val otherRun = {
    val m = metrics(r(1), Window, 9, 5, 9.0)
    m.copy(provenance = m.provenance.copy(runId = OtherRun))
  }

  private def loaded(): InMemoryDynamoStore = {
    val store = new InMemoryDynamoStore
    val loader = new MetricsLoader(store, retrier())
    val a = loader.load(
      GraphRun,
      source(
        "researcher-metrics",
        Vector(metricsRow(withCommunity, Some(7L)), metricsRow(noCommunity))
      ),
      3,
      100
    ).fold(e => fail(e.toString), identity)
    assertEquals(a.rejects, Vector.empty)
    val b = loader.load(
      OtherRun,
      source("researcher-metrics", Vector(metricsRow(otherRun, Some(40L)))),
      3,
      100
    )
      .fold(e => fail(e.toString), identity)
    assertEquals(b.rejects, Vector.empty)
    store
  }

  test("the stored community size, graph policy and metric record ID come back with the record") {
    val reader = new MetricsReader(loaded(), retrier(), 10)
    val got = reader.metricsWithCommunitySize(r(1), Window, MetricVersion, GraphRun)
      .fold(e => fail(e.toString), identity).get
    assertEquals(got.metrics, withCommunity)
    assertEquals(got.communitySize, Some(7L))
    assertEquals(got.graphPolicyVersion, Policy)
    assertEquals(Right(got.metricRecordId), withCommunity.metricRecordId)
    // Same researcher and window in another graph run: that run's size, never this one's.
    val other = reader.metricsWithCommunitySize(r(1), Window, MetricVersion, OtherRun)
      .fold(e => fail(e.toString), identity).get
    assertEquals((other.communitySize, other.metrics.publicationCount), (Some(40L), 9L))
    // No community, no size; unknown windows and researchers are None.
    val none = reader.metricsWithCommunitySize(r(2), Window, MetricVersion, GraphRun)
      .fold(e => fail(e.toString), identity).get
    assertEquals((none.metrics.communityId, none.communitySize), (None, None))
    assertEquals(
      reader.metricsWithCommunitySize(r(1), Window2, MetricVersion, GraphRun),
      Right(None)
    )
    assertEquals(
      reader.metricsWithCommunitySize(r(5), Window, MetricVersion, GraphRun),
      Right(None)
    )
    // The plain RM1 read is unchanged.
    assertEquals(reader.metrics(r(1), Window, MetricVersion, GraphRun), Right(Some(withCommunity)))
  }

  test("malformed IDs, versions and windows are refused before any request") {
    val store = loaded()
    val reader = new MetricsReader(store, retrier(), 10)
    val before = store.callCount
    Vector(
      reader.metricsWithCommunitySize("x' OR 1=1", Window, MetricVersion, GraphRun),
      reader.metricsWithCommunitySize(r(1), Window, MetricVersion, "run-x"),
      reader.metricsWithCommunitySize(r(1), Window, "Metrics V1", GraphRun),
      reader.metricsWithCommunitySize(
        r(1),
        scholarchain.core.model.TimeWindow(2026, 2015),
        MetricVersion,
        GraphRun
      )
    ).foreach(out => assert(out.left.exists(_.isInstanceOf[StorageError.Invalid]), out))
    assertEquals(store.callCount, before)
  }

  test("reads are retried through throttling") {
    val store = loaded()
    val reader = new MetricsReader(store, retrier(), 10)
    store.injectFailures(StorageError.Throttled("slow"), StorageError.Transient("503"))
    assertEquals(
      reader.metricsWithCommunitySize(
        r(1),
        Window,
        MetricVersion,
        GraphRun
      ).map(_.flatMap(_.communitySize)),
      Right(Some(7L))
    )
  }

  test(
    "a size without a community, a community without a size, or a non-positive size is CORRUPT"
  ) {
    val loader = new MetricsLoader(new InMemoryDynamoStore, retrier())
    def row(m: scholarchain.core.model.ResearcherMetrics, size: Option[Long]) =
      SparkExportRows.researcherMetrics(SourceRow("t:1", metricsRow(m, size))).fold(
        e => fail(e.toString),
        identity
      )
    val base = loader.metricItem(
      GraphRun,
      row(withCommunity, Some(7L))
    ).fold(e => fail(e.toString), identity)
    val bare =
      loader.metricItem(GraphRun, row(noCommunity, None)).fold(e => fail(e.toString), identity)
    val cases = Vector(
      "community without size" -> (base - "communitySize"),
      "size zero" -> base.updated("communitySize", AttrValue.N("0")),
      "size not an integer" -> base.updated("communitySize", AttrValue.S("7")),
      "size without community" -> bare.updated("communitySize", AttrValue.N("3")),
      "no graph policy" -> (base - "graphPolicyVersion")
    )
    cases.foreach { case (what, item) =>
      val store = new InMemoryDynamoStore
      assert(store.putItem(
        LogicalTable.ResearcherMetricCache,
        item,
        WriteCondition.NotExists("pk")
      ).isRight)
      val rid = if (what == "size without community") r(2) else r(1)
      val out = new MetricsReader(
        store,
        retrier(),
        10
      ).metricsWithCommunitySize(rid, Window, MetricVersion, GraphRun)
      assert(out.left.exists(_.isInstanceOf[StorageError.Corrupt]), s"$what: $out")
    }
  }
}
