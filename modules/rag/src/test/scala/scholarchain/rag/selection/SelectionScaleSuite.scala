package scholarchain.rag.selection

import scholarchain.core.model.{
  CoauthorEdge, GraphEdge, GraphEdgeType, GraphNode, GraphNodeType, TimeWindow
}
import scholarchain.rag.RagFixtures
import scholarchain.rag.ingest.BoundedIngestion
import scholarchain.rag.render.GraphRecords
import scholarchain.storage.rows.MetricsRow

/**
 * The selection at the size it is for: a synthetic graph run of 6,000 researchers in three windows,
 * 12,000 works, 300 topics, 200 institutions and 36,000 coauthor edges renders about 33,000 units,
 * and `embedding-selection-v1` with target 10,000 must choose exactly 10,000 with the policy's
 * quotas, every window represented, deterministically. Rendering the run also exercises the indexed
 * coauthor lookup of the researcher profiles (a rows x edges scan would not finish in reasonable
 * time at this size).
 */
class SelectionScaleSuite extends munit.FunSuite {
  override val munitTimeout = scala.concurrent.duration.Duration(300, "s")

  private val Researchers = 6000
  private val Works = 12000
  private val Topics = 300
  private val Institutions = 200
  private val Communities = 400
  private val Windows =
    Vector(TimeWindow(1990, 2026), TimeWindow(2003, 2014), TimeWindow(2015, 2026))

  private def rid(i: Int) = RagFixtures.rid(s"scale-researcher-$i")
  private def wid(i: Int) = s"openalex:W${100000 + i}"
  private def tid(i: Int) = s"openalex:T${5000 + i}"
  private def iid(i: Int) = s"openalex:I${7000 + i}"
  private val rids = (0 until Researchers).map(rid).toVector

  private def node(t: GraphNodeType, id: String, props: Map[String, String]) =
    GraphNode(GraphNode.SchemaVersion, id, t, props, RagFixtures.prov(id))
  private var edgeN = 0
  private def edge(t: GraphEdgeType, from: String, to: String) = {
    edgeN += 1
    GraphEdge(
      GraphEdge.SchemaVersion,
      s"edge-$edgeN",
      t,
      from,
      to,
      RagFixtures.GraphPolicy,
      Vector(s"$from>$to"),
      Map.empty,
      RagFixtures.prov(from, to)
    )
  }

  private lazy val records: GraphRecords = {
    val authors = (0 until Works).map(w => w -> Vector(w % Researchers, (w * 7 + 1) % Researchers))
    val nodes =
      rids.zipWithIndex.map { case (id, i) =>
        node(GraphNodeType.Researcher, id, Map("displayName" -> s"Researcher $i"))
      } ++
        (0 until Works).map(w =>
          node(
            GraphNodeType.Work,
            wid(w),
            Map(
              "title" -> s"Study of collaboration structure $w",
              "year" -> (1991 + w % 35).toString
            )
          )
        ) ++
        (0 until Topics).map(t => node(GraphNodeType.Topic, tid(t), Map("name" -> s"Topic $t"))) ++
        (0 until Institutions).map(i =>
          node(GraphNodeType.Institution, iid(i), Map("name" -> s"Institute $i"))
        )
    val edges =
      authors.flatMap { case (w, as) =>
        as.distinct.map(a => edge(GraphEdgeType.Authored, rids(a), wid(w)))
      } ++
        (0 until Works).map(w => edge(GraphEdgeType.HasTopic, wid(w), tid(w % Topics))) ++
        rids.zipWithIndex.map { case (id, i) =>
          edge(GraphEdgeType.AffiliatedWith, id, iid((i * 13) % Institutions))
        }
    val coauthors = for {
      (w, i) <- Windows.zipWithIndex
      k <- 0 until Researchers * 2
    } yield {
      val a = rids(k % Researchers)
      val b = rids((k * 5 + 3 + i) % Researchers)
      val (x, y) = if (scholarchain.core.ids.IdOrdering.compare(a, b) < 0) (a, b) else (b, a)
      CoauthorEdge(
        CoauthorEdge.SchemaVersion,
        s"coauthor-$i-$k",
        x,
        y,
        w.startYear,
        w.endYear,
        RagFixtures.GraphPolicy,
        1L + k % 4,
        w.startYear,
        w.endYear,
        Vector(wid(k % Works)),
        None,
        RagFixtures.prov(x, y)
      )
    }
    val base = RagFixtures.metricsRow(RagFixtures.r("alice"), 1.0)
    val metrics = for {
      w <- Windows
      (id, i) <- rids.zipWithIndex
    } yield {
      val m = base.metrics.copy(
        researcherId = id,
        windowStartYear = w.startYear,
        windowEndYear = w.endYear,
        distinctCoauthorCount = ((i * 31 + w.startYear) % 97).toLong,
        weightedDegree = ((i * 17) % 89).toDouble,
        publicationCount = ((i * 11) % 23).toLong,
        communityId = Some(s"comm-${w.startYear}-${i % Communities}")
      )
      MetricsRow(m, Some(15L), RagFixtures.GraphPolicy)
    }
    GraphRecords(nodes.toVector, edges.toVector, coauthors.toVector, metrics, Vector.empty)
  }

  test("about 33,000 units: exactly 10,000 selected, policy quotas, every window, deterministic") {
    val (units, rejects, _) = BoundedIngestion.prepare(RagFixtures.run, records)
    assertEquals(rejects, Vector.empty)
    val profiles = Researchers * Windows.size
    assertEquals(units.size, profiles + Communities * Windows.size + Works + Topics + Institutions)
    val settings = SelectionSettings.of(EmbeddingSelection.PolicyVersion, 10000).toOption.get
    val sel = EmbeddingSelection.select(units, records, settings).fold(e => fail(e), identity)
    assertEquals(sel.outcome.selected, 10000)
    assertEquals(sel.units.size, 10000)
    // Shares 6000/1000/800/500/500/1200. Topics have 300 (500 spare), institutions 200 (300 spare),
    // there are no paths (500 spare): the 1,300 spare slots go to researcher profiles.
    assertEquals(
      sel.outcome.selectedPerType,
      Vector(
        "researcher-profile" -> 7300,
        "community-summary" -> 1000,
        "topic-summary" -> 300,
        "institution-summary" -> 200,
        "collaboration-path" -> 0,
        "work-summary" -> 1200
      )
    )
    // Every window has researcher profiles and community summaries.
    val byWindow = sel.units.filter(_.unit.documentType == "researcher-profile")
      .groupBy(_.unit.window).map { case (w, us) => w -> us.size }
    assertEquals(byWindow.keySet, Windows.map(Option(_)).toSet)
    byWindow.values.foreach(n => assert(n > 1000, byWindow))
    val communityWindows =
      sel.units.filter(_.unit.documentType == "community-summary").map(_.unit.window).toSet
    assertEquals(communityWindows, Windows.map(Option(_)).toSet)
    // Selected work summaries are the most recent ones.
    val years = sel.units.filter(_.unit.documentType == "work-summary")
      .map(u => records.nodes.find(_.nodeId == u.unit.entityId).get.properties("year").toInt)
    // 12,000 works over 1991-2025 (about 343 a year): the newest 1,200 reach back to 2022.
    assertEquals(years.max, 2025)
    assert(years.min >= 2022, s"oldest selected work year ${years.min}")
    // Same result from another input order.
    val again = EmbeddingSelection
      .select(new scala.util.Random(5).shuffle(units), records, settings)
      .fold(e => fail(e), identity)
    assertEquals(again.outcome, sel.outcome)
    // The per-run target of decision-08 (9,000-9,500; 9,250 recommended): exactly that many.
    val t9250 = EmbeddingSelection
      .select(
        units,
        records,
        SelectionSettings.of(EmbeddingSelection.PolicyVersion, 9250).toOption.get
      )
      .fold(e => fail(e), identity)
    assertEquals(t9250.outcome.selected, 9250)
    assertEquals(t9250.outcome.shortfall, 0)
    assertEquals(t9250.outcome.selectedPerType.map(_._2).sum, 9250)
  }
}
