package scholarchain.storage.loaders

import scholarchain.core.model.{CollaborationMetric, ResearcherMetrics, TimeWindow}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{InMemoryDynamoStore, Item, LogicalTable}

/**
 * ResearcherMetricCache access patterns against two graph runs that load the same researchers: RM1
 * (one window of one run), RM2 (one researcher's windows of one run, paged) and RM3 (top-k of one
 * run) must never return or page into the other run's items.
 */
class MetricWindowsSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val Window3 = TimeWindow(2024, 2026)

  private def inRun(m: ResearcherMetrics, run: String): ResearcherMetrics =
    m.copy(provenance = m.provenance.copy(runId = run))

  /** Run A: three windows of r(1); run B: the same researcher and windows, different values. */
  private val runA: Vector[ResearcherMetrics] = Vector(
    metrics(r(1), Window, 3, 2, 3.0),
    metrics(r(1), Window2, 1, 1, 1.0),
    metrics(r(1), Window3, 1, 1, 1.0),
    metrics(r(0), Window, 2, 1, 2.0)
  )
  private val runB: Vector[ResearcherMetrics] = Vector(
    inRun(metrics(r(1), Window, 9, 5, 9.0), OtherRun),
    inRun(metrics(r(1), Window2, 8, 4, 8.0), OtherRun),
    inRun(metrics(r(1), Window3, 7, 3, 7.0), OtherRun),
    inRun(metrics(r(0), Window, 20, 9, 20.0), OtherRun)
  )

  private def loaded(): InMemoryDynamoStore = {
    val store = new InMemoryDynamoStore
    val loader = new MetricsLoader(store, retrier())
    Vector(GraphRun -> runA, OtherRun -> runB).foreach { case (run, ms) =>
      val rep = loader.load(run, source("researcher-metrics", ms.map(metricsRow(_))), 3, 100)
        .fold(e => fail(e.toString), identity)
      assertEquals((rep.metricItemsCreated, rep.rejects), (4, Vector.empty), run)
    }
    store
  }

  private def allPages(
      reader: MetricsReader,
      researcher: String,
      run: String,
      limit: Int
  ): Vector[MetricWindowPage] = {
    val pages = Vector.newBuilder[MetricWindowPage]
    var after: Option[String] = None
    var more = true
    var guard = 0
    while (more && guard < 20) {
      val page = reader.metricWindows(researcher, run, MetricVersion, limit, after)
        .fold(e => fail(e.toString), identity)
      pages += page
      after = page.next
      more = page.next.isDefined
      guard += 1
    }
    pages.result()
  }

  test("metric sort keys start with the run and metric version, then the window") {
    assertEquals(
      MetricKeys.metricSk(Window, MetricVersion, GraphRun),
      s"R#$GraphRun#M#$MetricVersion#W#2015-2026"
    )
    val store = loaded()
    val sks = store.items(LogicalTable.ResearcherMetricCache)
      .filter(i => Item.str(i, "pk").contains(MetricKeys.metricPk(r(1))))
      .flatMap(Item.str(_, "sk"))
    assertEquals(sks.size, 6)
    assertEquals(
      sks.count(_.startsWith(MetricKeys.metricWindowsPrefix(GraphRun, MetricVersion))),
      3
    )
  }

  test("RM2: one researcher's windows of one run, paged, never items of the other run") {
    val store = loaded()
    val reader = new MetricsReader(store, retrier(), 5)
    Vector(GraphRun -> runA, OtherRun -> runB).foreach { case (run, expected) =>
      val wanted = expected.filter(_.researcherId == r(1))
      // One window per page: three pages, each continuing inside the same run.
      val paged = allPages(reader, r(1), run, 1)
      assertEquals(paged.map(_.metrics.size), Vector(1, 1, 1), run)
      assertEquals(paged.flatMap(_.metrics), wanted, run)
      assert(paged.flatMap(_.metrics).forall(_.provenance.runId == run), run)
      assertEquals(paged.last.next, None, run)
      // Two per page: two pages; one page of 10 holds all three.
      assertEquals(allPages(reader, r(1), run, 2).map(_.metrics.size), Vector(2, 1), run)
      val one = allPages(reader, r(1), run, 10)
      assertEquals((one.size, one.head.metrics), (1, wanted), run)
    }
    assertEquals(
      reader.metricWindows(r(1), GraphRun, "collab-metrics-v9", 10, None).map(_.metrics),
      Right(Vector.empty)
    )
  }

  private def refused(page: Either[StorageError, MetricWindowPage]): Boolean =
    page.left.exists(_.isInstanceOf[StorageError.Invalid])

  test("RM2: a continuation from another run or metric version is refused, not followed") {
    val store = loaded()
    val reader = new MetricsReader(store, retrier(), 5)
    val fromB = reader.metricWindows(r(1), OtherRun, MetricVersion, 1, None)
      .fold(e => fail(e.toString), identity)
    assert(fromB.next.isDefined)
    assert(refused(reader.metricWindows(r(1), GraphRun, MetricVersion, 1, fromB.next)))
    assert(refused(reader.metricWindows(r(1), OtherRun, "collab-metrics-v9", 1, fromB.next)))
    assert(reader.metricWindows(r(1), GraphRun, MetricVersion, 0, None).isLeft)
    assert(reader.metricWindows(r(1), GraphRun, MetricVersion, 101, None).isLeft)
  }

  test("RM2: a continuation from another researcher in the same run is refused, not followed") {
    val store = loaded()
    val reader = new MetricsReader(store, retrier(), 5)
    // r(1)'s first page in run A ends at window 2015-2026; r(0) holds exactly that window in run A.
    val fromR1 = reader.metricWindows(r(1), GraphRun, MetricVersion, 1, None)
      .fold(e => fail(e.toString), identity)
    assertEquals(fromR1.metrics, Vector(runA(0)))
    assert(fromR1.next.isDefined)
    // Followed as r(0)'s start key, it would silently skip r(0)'s 2015-2026 window.
    assert(refused(reader.metricWindows(r(0), GraphRun, MetricVersion, 1, fromR1.next)))
    // The same token still continues r(1)'s own paging.
    val second = reader.metricWindows(r(1), GraphRun, MetricVersion, 1, fromR1.next)
    assertEquals(second.map(_.metrics), Right(Vector(runA(1))))
    // A bare sort key (no researcher binding) is not a continuation.
    val bareSk = MetricKeys.metricSk(Window, MetricVersion, GraphRun)
    assert(refused(reader.metricWindows(r(0), GraphRun, MetricVersion, 1, Some(bareSk))))
    assert(refused(reader.metricWindows(r(1), GraphRun, MetricVersion, 1, Some(bareSk))))
    // A malformed researcher ID is refused before any token is interpreted.
    assert(refused(reader.metricWindows("R#x|y", GraphRun, MetricVersion, 1, None)))
  }

  test("RM1 and RM3 select one run: point lookups and top-k never mix runs") {
    val store = loaded()
    val reader = new MetricsReader(store, retrier(), 5)
    assertEquals(reader.metrics(r(1), Window2, MetricVersion, GraphRun), Right(Some(runA(1))))
    assertEquals(reader.metrics(r(1), Window2, MetricVersion, OtherRun), Right(Some(runB(1))))
    val topA = reader.topK(GraphRun, Window, MetricVersion, CollaborationMetric.PublicationCount, 2)
      .fold(e => fail(e.toString), identity)
    assertEquals(topA.map(t => (t.researcherId, t.value)), Vector(r(1) -> 3.0, r(0) -> 2.0))
    val topB = reader.topK(OtherRun, Window, MetricVersion, CollaborationMetric.PublicationCount, 2)
      .fold(e => fail(e.toString), identity)
    assertEquals(topB.map(t => (t.researcherId, t.value)), Vector(r(0) -> 20.0, r(1) -> 9.0))
    // Rank items point at the metric item of their own run.
    val rankSks = store.items(LogicalTable.ResearcherMetricCache)
      .filter(i => Item.str(i, "pk").exists(_.startsWith(s"K#$OtherRun#")))
      .flatMap(Item.str(_, "metricItemSk"))
    assert(rankSks.nonEmpty && rankSks.forall(_.startsWith(s"R#$OtherRun#")), rankSks.toString)
  }
}
