package scholarchain.storage.loaders

import scholarchain.core.ids.ContentHash
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{CollaborationMetric, ResearcherMetrics}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.{RejectCode, StorageError}
import scholarchain.storage.dynamodb.{
  AttrValue, InMemoryDynamoStore, Item, LogicalTable, WriteCondition
}
import scholarchain.storage.rows.{MetricsRow, SourceRow, SparkExportRows}

/**
 * `researcher-metrics-v2` completeness in storage: the six completeness fields are required on
 * Spark rows, persisted with every metric item, and returned on every read path (RM1, RM1 with
 * community size, RM2 pages, RM3 rankings). Retired v1 rows and items are refused, never read as
 * complete, and a ranking built from incomplete values says so instead of dropping rows.
 */
class MetricCompletenessSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val CompletenessKeys = Vector(
    "unexpandedTeamWorkCount",
    "unexpandedTeamWorkIds",
    "unexpandedCoauthorOccurrences",
    "pairExpansionLimit",
    "degreeMeasuresComplete",
    "structuralMeasuresComplete"
  )

  /** Complete; distinct coauthors 1. */
  private val a = metrics(r(0), Window, 2, 1, 2.0)

  /** MEMBER scope: one work above the limit, 1 occurrence left out; distinct coauthors 2. */
  private val b = degreeIncomplete(metrics(r(1), Window, 3, 2, 3.0), Vector(w(2)), 1L)

  /** COMPONENT scope: degree measures exact, structural ones not; distinct coauthors 2. */
  private val c = structureIncomplete(metrics(r(2), Window, 2, 2, 2.0))

  /** Complete; the most distinct coauthors (3). */
  private val d = metrics(r(3), Window, 4, 3, 4.0)

  /** r(1) in a second window, complete. */
  private val b2 = metrics(r(1), Window2, 1, 1, 1.0)

  private val all = Vector(a, b, c, d, b2)

  private def loaded(): InMemoryDynamoStore = {
    val store = new InMemoryDynamoStore
    val rep = new MetricsLoader(store, retrier())
      .load(GraphRun, source("researcher-metrics", all.map(metricsRow(_))), 10, 100)
      .fold(e => fail(e.toString), identity)
    assertEquals((rep.metricItemsCreated, rep.rejects), (5, Vector.empty))
    store
  }

  private def reader(store: InMemoryDynamoStore) = new MetricsReader(store, retrier(), 10)

  private def decode(row: ujson.Value) = SparkExportRows.researcherMetrics(SourceRow("t:1", row))

  private def asObj(v: ujson.Value): ujson.Obj = v match {
    case o: ujson.Obj => o
    case other => fail(s"not a JSON object: $other")
  }

  private def edited(m: ResearcherMetrics)(change: ujson.Obj => Unit): ujson.Obj = {
    val row = asObj(ujson.copy(metricsRow(m)))
    change(row)
    row
  }

  private def drop(o: ujson.Obj, keys: Vector[String]): Unit = keys.foreach { k =>
    o.value.remove(k); ()
  }

  private def corruptWith(out: Either[StorageError, Any], text: String): Boolean =
    out match {
      case Left(StorageError.Corrupt(msg)) => msg.contains(text)
      case _ => false
    }

  test("a researcher-metrics-v2 row round-trips through the row decoder with its completeness") {
    Vector(a, b, c).foreach { m =>
      assertEquals(decode(metricsRow(m)), Right(MetricsRow(m, Some(3L), Policy)))
    }
    val got = decode(metricsRow(b)).fold(e => fail(e.toString), _.metrics)
    assertEquals(got.schemaVersion, "researcher-metrics-v2")
    assertEquals(
      (
        got.unexpandedTeamWorkCount,
        got.unexpandedTeamWorkIds,
        got.unexpandedCoauthorOccurrences,
        got.pairExpansionLimit,
        got.degreeMeasuresComplete,
        got.structuralMeasuresComplete
      ),
      (1L, Vector(w(2)), 1L, Some(100), false, false)
    )
    val gotC = decode(metricsRow(c)).fold(e => fail(e.toString), _.metrics)
    assertEquals((gotC.degreeMeasuresComplete, gotC.structuralMeasuresComplete), (true, false))
  }

  test("v1 rows and v2 rows with a missing, null or contradicting completeness field are refused") {
    val v1Shape = edited(a) { o =>
      drop(o, CompletenessKeys)
      o("schemaVersion") = ResearcherMetrics.RetiredSchemaVersionV1
    }
    val v1Label = edited(a)(o => o("schemaVersion") = ResearcherMetrics.RetiredSchemaVersionV1)
    val missing = CompletenessKeys.map(k => s"missing $k" -> edited(b)(o => drop(o, Vector(k))))
    val nulls = Vector(
      "unexpandedTeamWorkCount",
      "unexpandedTeamWorkIds",
      "unexpandedCoauthorOccurrences",
      "degreeMeasuresComplete",
      "structuralMeasuresComplete"
    ).flatMap(k =>
      Vector(
        s"null $k (incomplete row)" -> edited(b)(o => o(k) = ujson.Null),
        s"null $k (complete row)" -> edited(a)(o => o(k) = ujson.Null)
      )
    )
    val cases: Vector[(String, ujson.Obj)] = Vector(
      "v1 shape" -> v1Shape,
      "v1 label with v2 fields" -> v1Label
    ) ++ missing ++ nulls ++ Vector(
      "null pairExpansionLimit with unexpanded works" ->
        edited(b)(o => o("pairExpansionLimit") = ujson.Null),
      "degree flag true while occurrences are left out" ->
        edited(b)(o => o("degreeMeasuresComplete") = true),
      "structural flag true while degree is incomplete" ->
        edited(b)(o => o("structuralMeasuresComplete") = true),
      "degree flag false with nothing left out" ->
        edited(a)(o => o("degreeMeasuresComplete") = false),
      "flag as a string" -> edited(a)(o => o("degreeMeasuresComplete") = "true"),
      "count as a string" -> edited(a)(o => o("unexpandedTeamWorkCount") = "0"),
      "fractional count" -> edited(b)(o => o("unexpandedCoauthorOccurrences") = 0.5),
      "limit as a string" -> edited(b)(o => o("pairExpansionLimit") = "100"),
      "work IDs as one string" -> edited(b)(o => o("unexpandedTeamWorkIds") = w(2)),
      "unknown extra field" -> edited(a)(o => o("measureScope") = "MEMBER")
    )
    cases.foreach { case (what, row) =>
      val out = decode(row)
      assert(out.isLeft, s"$what decoded: $out")
      assert(
        out.left.exists(e =>
          e.codes.nonEmpty &&
            e.codes.forall(Set(RejectCode.MalformedRow, RejectCode.ContractViolation).contains)
        ),
        s"$what: $out"
      )
    }
    // Precise reasons for the cut-over and the null guard.
    assert(decode(v1Label).left.exists(_.detail.contains("UNSUPPORTED_SCHEMA_VERSION")))
    assert(
      decode(edited(a)(o => o("degreeMeasuresComplete") = "true")).left.exists(e =>
        e.codes == Vector(RejectCode.MalformedRow) &&
          e.detail.contains("degreeMeasuresComplete=string")
      )
    )
    assert(decode(v1Shape).left.exists(_.codes == Vector(RejectCode.MalformedRow)))
    assert(
      decode(edited(a)(o => o("degreeMeasuresComplete") = ujson.Null)).left.exists(e =>
        e.codes == Vector(RejectCode.MalformedRow) &&
          e.detail.contains("degreeMeasuresComplete=null")
      )
    )
    missing.foreach { case (what, row) =>
      val key = what.stripPrefix("missing ")
      assert(decode(row).left.exists(_.detail.contains(key)), what)
    }
    // Through the loader: every bad row is a reject; nothing reaches the table.
    val store = new InMemoryDynamoStore
    val rep = new MetricsLoader(store, retrier())
      .load(GraphRun, source("researcher-metrics", cases.map(_._2)), 10, 100)
      .fold(e => fail(e.toString), identity)
    assertEquals(rep.metricItemsCreated, 0)
    assertEquals(rep.rejects.size, cases.size)
    assertEquals(store.itemCount(LogicalTable.ResearcherMetricCache), 0)
  }

  test("the completeness fields are stored and returned by RM1, RM1 with community size and RM2") {
    val store = loaded()
    val rd = reader(store)
    // RM1: the exact v2 record, completeness included.
    Vector(a, b, c, d).foreach(m =>
      assertEquals(rd.metrics(m.researcherId, Window, MetricVersion, GraphRun), Right(Some(m)))
    )
    // The metric item carries the flags as attributes too.
    val items = store.items(LogicalTable.ResearcherMetricCache).filter(i =>
      Item.str(i, "pk").exists(_.startsWith("R#")) && Item.str(i, "sk").exists(_.endsWith(
        f"${Window.startYear}%04d-${Window.endYear}%04d"
      ))
    )
    val flags = items.map(i =>
      Item.str(i, "researcherId").get ->
        (
          i.get(MetricsLoader.DegreeCompleteAttr),
          i.get(MetricsLoader.StructuralCompleteAttr)
        )
    ).toMap
    assertEquals(flags(r(0)), (Some(AttrValue.Bool(true)), Some(AttrValue.Bool(true))))
    assertEquals(flags(r(1)), (Some(AttrValue.Bool(false)), Some(AttrValue.Bool(false))))
    assertEquals(flags(r(2)), (Some(AttrValue.Bool(true)), Some(AttrValue.Bool(false))))
    // RM1 with community size: flags, the consumer rule per metric, and the evidence work IDs.
    val sb = rd.metricsWithCommunitySize(r(1), Window, MetricVersion, GraphRun)
      .fold(e => fail(e.toString), identity).get
    assertEquals(sb.metrics, b)
    assertEquals((sb.degreeMeasuresComplete, sb.structuralMeasuresComplete), (false, false))
    assertEquals(sb.metrics.unexpandedTeamWorkIds, Vector(w(2)))
    assertEquals(sb.metrics.pairExpansionLimit, Some(100))
    val exactB = CollaborationMetric.values.map(m => m -> sb.valueComplete(m)).toMap
    assertEquals(
      exactB.filter(!_._2).keySet,
      Set[CollaborationMetric](
        CollaborationMetric.DistinctCoauthorCount,
        CollaborationMetric.WeightedDegree,
        CollaborationMetric.BridgeScore,
        CollaborationMetric.Coreness
      )
    )
    val sc = rd.metricsWithCommunitySize(r(2), Window, MetricVersion, GraphRun)
      .fold(e => fail(e.toString), identity).get
    assertEquals((sc.degreeMeasuresComplete, sc.structuralMeasuresComplete), (true, false))
    assertEquals(
      CollaborationMetric.values.filterNot(sc.valueComplete).toSet,
      Set[CollaborationMetric](CollaborationMetric.BridgeScore, CollaborationMetric.Coreness)
    )
    val sa = rd.metricsWithCommunitySize(r(0), Window, MetricVersion, GraphRun)
      .fold(e => fail(e.toString), identity).get
    assert(CollaborationMetric.values.forall(sa.valueComplete))
    // RM2, one window per page: every record keeps its completeness, across the continuation.
    val p1 = rd.metricWindows(r(1), GraphRun, MetricVersion, 1, None)
      .fold(e => fail(e.toString), identity)
    val p2 = rd.metricWindows(r(1), GraphRun, MetricVersion, 1, p1.next)
      .fold(e => fail(e.toString), identity)
    assertEquals(p1.metrics ++ p2.metrics, Vector(b, b2))
    assertEquals((p1.incompleteWindows, p2.incompleteWindows), (Vector(Window), Vector.empty))
    assertEquals(
      (p1.metrics ++ p2.metrics).map(m => (m.degreeMeasuresComplete, m.structuralMeasuresComplete)),
      Vector((false, false), (true, true))
    )
  }

  test("a ranking built from incomplete values marks them and keeps every row (RM3)") {
    val rd = reader(loaded())
    def top(metric: CollaborationMetric, k: Int) =
      rd.topK(GraphRun, Window, MetricVersion, metric, k).fold(e => fail(e.toString), identity)

    // Distinct coauthors: d 3, b 2 (lower bound), c 2, a 1. b is ranked by its stored value.
    val distinct = top(CollaborationMetric.DistinctCoauthorCount, 4)
    assertEquals(distinct.map(_.researcherId), Vector(r(3), r(1), r(2), r(0)))
    assertEquals(distinct.map(_.value), Vector(3.0, 2.0, 2.0, 1.0))
    assertEquals(distinct.map(_.valueComplete), Vector(true, false, true, true))
    assert(distinct.forall(_.rankingIncompleteValues == 1), distinct)
    assert(distinct.forall(!_.rankingComplete))
    // The top 1 is itself exact, but the order is not: the incomplete row outside it still shows.
    val first = top(CollaborationMetric.DistinctCoauthorCount, 1)
    assertEquals(first.map(r => (r.researcherId, r.valueComplete)), Vector(r(3) -> true))
    assertEquals(first.map(_.rankingComplete), Vector(false))
    // Weighted degree follows the degree flag too.
    val weighted = top(CollaborationMetric.WeightedDegree, 4)
    assertEquals(
      weighted.filterNot(_.valueComplete).map(_.researcherId),
      Vector(r(1))
    )
    // Coreness follows the structural flag: b (MEMBER) and c (COMPONENT).
    val core = top(CollaborationMetric.Coreness, 4)
    assertEquals(core.map(_.researcherId), Vector(r(0), r(1), r(2), r(3)))
    assertEquals(core.map(_.valueComplete), Vector(true, false, false, true))
    assert(core.forall(_.rankingIncompleteValues == 2))
    // Team measures are always exact.
    Vector(
      CollaborationMetric.PublicationCount,
      CollaborationMetric.TotalCoauthorOccurrences,
      CollaborationMetric.AverageCoauthorsPerPaper,
      CollaborationMetric.MaximumCoauthorsOnOnePaper
    ).foreach { m =>
      val ranks = top(m, 4)
      assertEquals(ranks.size, 4, m.wire)
      assert(ranks.forall(r => r.valueComplete && r.rankingComplete), m.wire)
    }
    // Another window of the same run has its own, complete, ranking.
    assertEquals(
      rd.topK(GraphRun, Window2, MetricVersion, CollaborationMetric.DistinctCoauthorCount, 3)
        .map(_.map(r => (r.researcherId, r.valueComplete, r.rankingIncompleteValues))),
      Right(Vector((r(1), true, 0)))
    )
  }

  test("a stored researcher-metrics-v1 item is CORRUPT on every read path, never complete") {
    val loader = new MetricsLoader(new InMemoryDynamoStore, retrier())
    val item = loader.metricItem(GraphRun, MetricsRow(a, Some(3L), Policy))
      .fold(e => fail(e.toString), identity)
    val v2 = asObj(ujson.read(CoreJson.encode(a).fold(e => fail(e.toString), identity)))
    val v1 = asObj(ujson.copy(v2))
    drop(v1, CompletenessKeys)
    v1("schemaVersion") = ResearcherMetrics.RetiredSchemaVersionV1
    val relabelled = asObj(ujson.copy(v1))
    relabelled("schemaVersion") = ResearcherMetrics.SchemaVersion
    def withJson(json: ujson.Obj, keepFlags: Boolean): Item.Item = {
      val text = ujson.write(json)
      val base = item ++ Map(
        "metricsJson" -> AttrValue.S(text),
        "contentHash" -> AttrValue.S(ContentHash.ofText(text))
      )
      if (keepFlags) base
      else base - MetricsLoader.DegreeCompleteAttr - MetricsLoader.StructuralCompleteAttr
    }
    val cases = Vector(
      "v1 item as written before the cut-over" ->
        (withJson(v1, false), "UNSUPPORTED_SCHEMA_VERSION"),
      "v1 record with flag attributes" -> (withJson(v1, true), "UNSUPPORTED_SCHEMA_VERSION"),
      "v1 body relabelled v2" -> (withJson(relabelled, true), "MALFORMED_JSON")
    )
    cases.foreach { case (what, (it, code)) =>
      val store = new InMemoryDynamoStore
      assert(store.putItem(
        LogicalTable.ResearcherMetricCache,
        it,
        WriteCondition.NotExists("pk")
      ).isRight)
      val rd = reader(store)
      val rm1 = rd.metrics(r(0), Window, MetricVersion, GraphRun)
      val withSize = rd.metricsWithCommunitySize(r(0), Window, MetricVersion, GraphRun)
      val rm2 = rd.metricWindows(r(0), GraphRun, MetricVersion, 10, None)
      assert(corruptWith(rm1, code), s"$what RM1: $rm1")
      assert(corruptWith(withSize, code), s"$what RM1+size: $withSize")
      assert(corruptWith(rm2, code), s"$what RM2: $rm2")
    }
    // The untouched v2 item reads back.
    val store = new InMemoryDynamoStore
    assert(store.putItem(LogicalTable.ResearcherMetricCache, item, WriteCondition.NotExists("pk"))
      .isRight)
    assertEquals(reader(store).metrics(r(0), Window, MetricVersion, GraphRun), Right(Some(a)))
  }

  test(
    "a metric item whose completeness attributes are missing or contradict its record is CORRUPT"
  ) {
    val loader = new MetricsLoader(new InMemoryDynamoStore, retrier())
    val item = loader.metricItem(GraphRun, MetricsRow(b, Some(3L), Policy))
      .fold(e => fail(e.toString), identity)
    val cases = Vector(
      "degree attribute says complete" ->
        item.updated(MetricsLoader.DegreeCompleteAttr, AttrValue.Bool(true)),
      "structural attribute says complete" ->
        item.updated(MetricsLoader.StructuralCompleteAttr, AttrValue.Bool(true)),
      "degree attribute missing" -> (item - MetricsLoader.DegreeCompleteAttr),
      "structural attribute not a boolean" ->
        item.updated(MetricsLoader.StructuralCompleteAttr, AttrValue.S("false"))
    )
    cases.foreach { case (what, it) =>
      val store = new InMemoryDynamoStore
      assert(store.putItem(LogicalTable.ResearcherMetricCache, it, WriteCondition.NotExists("pk"))
        .isRight)
      val rd = reader(store)
      val out = rd.metrics(r(1), Window, MetricVersion, GraphRun)
      assert(corruptWith(out, "completeness"), s"$what: $out")
      assert(
        corruptWith(rd.metricWindows(r(1), GraphRun, MetricVersion, 10, None), "completeness"),
        what
      )
    }
  }

  test("a ranking item without consistent completeness attributes fails the top-k read") {
    val store = loaded()
    val rank = store.items(LogicalTable.ResearcherMetricCache).find(i =>
      Item.str(i, "pk").exists(pk =>
        pk.startsWith("K#") && pk.endsWith("#" + CollaborationMetric.DistinctCoauthorCount.wire) &&
          pk.contains(f"${Window.startYear}%04d-${Window.endYear}%04d")
      ) && Item.str(i, "researcherId").contains(r(1))
    ).get
    assertEquals(rank.get(MetricsLoader.ValueCompleteAttr), Some(AttrValue.Bool(false)))
    assertEquals(rank.get(MetricsLoader.RankingIncompleteAttr), Some(AttrValue.N("1")))
    val cases = Vector(
      "valueComplete missing" -> (rank - MetricsLoader.ValueCompleteAttr),
      "count missing" -> (rank - MetricsLoader.RankingIncompleteAttr),
      "incomplete value with a zero count" ->
        rank.updated(MetricsLoader.RankingIncompleteAttr, AttrValue.N("0")),
      "negative count" -> rank.updated(MetricsLoader.RankingIncompleteAttr, AttrValue.N("-1")),
      "valueComplete not a boolean" ->
        rank.updated(MetricsLoader.ValueCompleteAttr, AttrValue.S("false"))
    )
    cases.foreach { case (what, it) =>
      val tampered = new InMemoryDynamoStore
      assert(tampered.putItem(
        LogicalTable.ResearcherMetricCache,
        it,
        WriteCondition.NotExists("pk")
      ).isRight)
      val out = reader(tampered).topK(
        GraphRun,
        Window,
        MetricVersion,
        CollaborationMetric.DistinctCoauthorCount,
        5
      )
      assert(corruptWith(out, "valueComplete"), s"$what: $out")
    }
  }

  test(
    "a reload whose completeness differs from the stored record conflicts; nothing is replaced"
  ) {
    val store = loaded()
    val loader = new MetricsLoader(store, retrier())
    val writes = store.writeCount
    // Same rows again: unchanged, no write.
    val same = loader.load(GraphRun, source("researcher-metrics", all.map(metricsRow(_))), 10, 100)
      .fold(e => fail(e.toString), identity)
    assertEquals(
      (same.metricItemsCreated, same.metricItemsUnchanged, same.rejects),
      (0, 5, Vector())
    )
    assertEquals(same.rankingItemsCreated, 0)
    assertEquals(store.writeCount, writes)
    // c relabelled as structurally complete, every value equal: refused as an existing conflict.
    val flipped = c.copy(structuralMeasuresComplete = true)
    val rep =
      loader.load(GraphRun, source("researcher-metrics", Vector(metricsRow(flipped))), 10, 100)
        .fold(e => fail(e.toString), identity)
    assertEquals(rep.metricItemsCreated, 0)
    assertEquals(
      rep.rejects.map(r => (r.recordKey, r.codes)),
      Vector(r(2) -> Vector(RejectCode.ExistingConflict))
    )
    assertEquals(store.writeCount, writes)
    assertEquals(reader(store).metrics(r(2), Window, MetricVersion, GraphRun), Right(Some(c)))
  }
}
