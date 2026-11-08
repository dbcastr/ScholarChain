package scholarchain.spark.analytics

import scholarchain.core.model.TimeWindow
import scholarchain.spark.SparkFixture
import scholarchain.spark.exports.{ProvRow, ResearcherMetricsRow}
import scholarchain.spark.fixtures.{CollaborationFixture, TestConfig, Upstream}

/** Temporal comparison: the deltas, and the explicit comparability of two windows. */
class TemporalSuite extends munit.FunSuite {
  private val spark = SparkFixture.spark
  private val cfg = TestConfig.config
  private val built = Upstream.build(CollaborationFixture.Specs)
  private val manifest = CollaborationFixture.sparkManifest(built, cfg.configHash)
  private val prov = CollaborationFixture.provenanceContext(
    built,
    manifest.runId,
    cfg.graph.policyVersion,
    cfg.spark.metricVersion,
    cfg.spark.summaryVersion
  )

  private def row(
      researcherId: String,
      window: TimeWindow,
      publications: Long,
      coauthors: Long,
      occurrences: Long,
      maximum: Long,
      weighted: Double,
      componentId: String,
      communityId: String,
      coreness: Int,
      bridge: Double
  ): ResearcherMetricsRow =
    ResearcherMetricsRow(
      scholarchain.core.model.ResearcherMetrics.SchemaVersion,
      researcherId,
      cfg.spark.metricVersion,
      publications,
      coauthors,
      occurrences,
      if (publications == 0L) 0.0 else occurrences.toDouble / publications.toDouble,
      maximum,
      Seq(Upstream.workId("conf/fix/W1")),
      weighted,
      componentId,
      1L,
      Some(communityId),
      Some(1L),
      Some(TestConfig.bridge.name),
      Some(bridge),
      Some(coreness),
      0L,
      Seq.empty,
      0L,
      None,
      true,
      true,
      cfg.graph.policyVersion,
      manifest.runId,
      ProvRow.of(prov.metric("spark.test", Vector(researcherId))),
      window.startYear,
      window.endYear
    )

  private val ada = built.researcher("Ada")
  private val ben = built.researcher("Ben")

  test("two disjoint windows of equal length are comparable and the deltas are exact") {
    val early = Vector(
      row(
        ada,
        CollaborationFixture.EarlyWindow,
        1L,
        1L,
        1L,
        1L,
        1.0,
        "component:x",
        "community:x",
        1,
        0.0
      )
    )
    val late = Vector(
      row(
        ada,
        CollaborationFixture.LateWindow,
        2L,
        2L,
        3L,
        2L,
        3.0,
        "component:y",
        "community:y",
        2,
        1.0
      )
    )
    val rows = Temporal
      .compare(
        spark,
        Vector(
          (CollaborationFixture.EarlyWindow, spark.sparkContext.parallelize(early, 1)),
          (CollaborationFixture.LateWindow, spark.sparkContext.parallelize(late, 1))
        ),
        cfg,
        prov
      )
      .rows
      .collect()
      .toVector
    assertEquals(rows.size, 1)
    val change = rows.head
    assertEquals(change.researcherId, ada)
    assertEquals(change.fromWindowStartYear, 2003)
    assertEquals(change.toWindowStartYear, 2015)
    assert(change.comparable, "2003-2014 and 2015-2026 are disjoint and both 12 years long")
    assert(change.windowLengthsEqual)
    assert(!change.windowsOverlap)
    assertEquals(change.publicationCountDelta, 1L)
    assertEquals(change.distinctCoauthorCountDelta, 1L)
    assertEquals(change.averageCoauthorsPerPaperDelta, 1.5 - 1.0)
    assertEquals(change.maximumCoauthorsOnOnePaperDelta, 1L)
    assertEquals(change.weightedDegreeDelta, 2.0)
    assertEquals(change.corenessDelta, Some(1))
    assertEquals(change.bridgeScoreDelta, Some(1.0))
    assert(change.componentChanged)
    assert(change.communityChanged)
    assert(change.presentInFromWindow && change.presentInToWindow)
    assertEquals(change.metricVersion, cfg.spark.metricVersion)
  }

  test("windows of different length or overlapping are reported as not comparable") {
    val full = Vector(
      row(
        ada,
        CollaborationFixture.FullWindow,
        3L,
        2L,
        4L,
        2L,
        4.0,
        "component:x",
        "community:x",
        2,
        1.0
      )
    )
    val early = Vector(
      row(
        ada,
        CollaborationFixture.EarlyWindow,
        1L,
        1L,
        1L,
        1L,
        1.0,
        "component:x",
        "community:x",
        1,
        0.0
      )
    )
    val change = Temporal
      .compare(
        spark,
        Vector(
          (CollaborationFixture.FullWindow, spark.sparkContext.parallelize(full, 1)),
          (CollaborationFixture.EarlyWindow, spark.sparkContext.parallelize(early, 1))
        ),
        cfg,
        prov
      )
      .rows
      .collect()
      .head
    assert(!change.comparable)
    assert(!change.windowLengthsEqual)
    assert(change.windowsOverlap)
    assert(change.inclusionNote.contains("different numbers of years"), change.inclusionNote)
    assert(change.inclusionNote.contains("windows overlap"), change.inclusionNote)
  }

  test("a researcher present in only one window is reported, not silently dropped") {
    val early = Vector(
      row(
        ada,
        CollaborationFixture.EarlyWindow,
        1L,
        1L,
        1L,
        1L,
        1.0,
        "component:x",
        "community:x",
        1,
        0.0
      )
    )
    val late = Vector(
      row(
        ben,
        CollaborationFixture.LateWindow,
        2L,
        2L,
        3L,
        2L,
        3.0,
        "component:y",
        "community:y",
        2,
        1.0
      )
    )
    val rows = Temporal
      .compare(
        spark,
        Vector(
          (CollaborationFixture.EarlyWindow, spark.sparkContext.parallelize(early, 1)),
          (CollaborationFixture.LateWindow, spark.sparkContext.parallelize(late, 1))
        ),
        cfg,
        prov
      )
      .rows
      .collect()
      .map(r => (r.researcherId, r))
      .toMap
    assertEquals(rows.size, 2)
    assert(rows(ada).presentInFromWindow && !rows(ada).presentInToWindow)
    assert(!rows(ada).comparable, "a one-sided researcher is never comparable")
    assertEquals(rows(ada).publicationCountDelta, -1L)
    assert(!rows(ben).presentInFromWindow && rows(ben).presentInToWindow)
    assertEquals(rows(ben).publicationCountDelta, 2L)
    assert(rows(ada).inclusionNote.contains("absent from a window"))
  }

  test("fewer than two windows produce no comparison") {
    val only = Vector(
      row(
        ada,
        CollaborationFixture.FullWindow,
        3L,
        2L,
        4L,
        2L,
        4.0,
        "component:x",
        "community:x",
        2,
        1.0
      )
    )
    assertEquals(
      Temporal
        .compare(
          spark,
          Vector((CollaborationFixture.FullWindow, spark.sparkContext.parallelize(only, 1))),
          cfg,
          prov
        )
        .rows
        .count(),
      0L
    )
  }
}
