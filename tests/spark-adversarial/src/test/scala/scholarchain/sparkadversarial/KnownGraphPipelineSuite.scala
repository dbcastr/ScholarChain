package scholarchain.sparkadversarial

import org.apache.spark.sql.Row
import scholarchain.core.ids.IdOrdering

/**
 * Known graphs through the whole Spark job: dblp papers in the Hadoop graph-export layout and an
 * entity-resolution run go in, the published Parquet datasets come out, and every value below is
 * computed by hand from the drawings. One run holds six disjoint components (window 2015-2026):
 * {{{
 *   barbell                    K4 plus pendant        star           path
 *   a1 = a3 - a4 = a5          k1 - k2                 s1  s2         p1-p2-p3-p4-p5
 *    \\ /       \\ /            | \\/ |                   \\ /
 *     a2         a6            | /\\ |                   s0
 *                              k3 - k4 - k5            /  \\
 *   (= : 2 joint papers;                              s3  s4
 *    triangle edges all weight 2,
 *    bridge a3-a4 weight 1)       isolated i1      duplicate/self pair d1 - d2
 * }}}
 * Papers: B1, B2 = {a1, a2, a3}; B3, B4 = {a4, a5, a6}; B5 = {a3, a4}; K1 = {k1, k2, k3, k4}, K2 =
 * {k4, k5}; S1..S4 = {s0, s_i}; P1..P4 = {p_i, p_i+1}; I1 = {i1}; D1 = {d1, d2} with every
 * pair-candidate line written twice; D2 = {d1, d2, d1}: d1 holds bylines 1 and 3, so Hadoop's pair
 * (d1#1, d1#3) becomes a self-pair after resolution and (d1#1, d2), (d2, d1#3) are the same
 * researcher pair on the same work.
 *
 * Window 2003-2014 contains no paper: it is the empty graph of the same run.
 */
class KnownGraphPipelineSuite extends munit.FunSuite {
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(15, "min")

  private val papers: Vector[Paper] = Vector(
    Paper("journals/adv/B1", 2016, Vector("a1", "a2", "a3")),
    Paper("journals/adv/B2", 2017, Vector("a1", "a2", "a3")),
    Paper("journals/adv/B3", 2016, Vector("a4", "a5", "a6")),
    Paper("journals/adv/B4", 2017, Vector("a4", "a5", "a6")),
    Paper("journals/adv/B5", 2018, Vector("a3", "a4")),
    Paper("journals/adv/K1", 2016, Vector("k1", "k2", "k3", "k4")),
    Paper("journals/adv/K2", 2019, Vector("k4", "k5")),
    Paper("journals/adv/S1", 2016, Vector("s0", "s1")),
    Paper("journals/adv/S2", 2017, Vector("s0", "s2")),
    Paper("journals/adv/S3", 2018, Vector("s0", "s3")),
    Paper("journals/adv/S4", 2019, Vector("s0", "s4")),
    Paper("journals/adv/P1", 2016, Vector("p1", "p2")),
    Paper("journals/adv/P2", 2017, Vector("p2", "p3")),
    Paper("journals/adv/P3", 2018, Vector("p3", "p4")),
    Paper("journals/adv/P4", 2019, Vector("p4", "p5")),
    Paper("journals/adv/I1", 2020, Vector("i1")),
    Paper("journals/adv/D1", 2016, Vector("d1", "d2")),
    Paper("journals/adv/D2", 2017, Vector("d1", "d2", "d1"))
  )

  private val barbell = Vector("a1", "a2", "a3", "a4", "a5", "a6")
  private val k4p = Vector("k1", "k2", "k3", "k4", "k5")
  private val star = Vector("s0", "s1", "s2", "s3", "s4")
  private val path = Vector("p1", "p2", "p3", "p4", "p5")
  private val dup = Vector("d1", "d2")
  private val components: Vector[Vector[String]] =
    Vector(barbell, k4p, star, path, Vector("i1"), dup)
  private val everyone: Vector[String] = components.flatten

  private lazy val written =
    UpstreamRun.write(
      LocalSpark.scratch("known"),
      papers,
      pairExpansionLimit = 100,
      fixture = "known-graphs-v1",
      duplicatePairLinesOf = Set("journals/adv/D1")
    )
  private lazy val out: AnalyticsRun.Output =
    AnalyticsRun.run(
      written,
      "known"
    ).fold(e => fail(s"the Spark job refused the run: $e"), identity)

  private def id(label: String): String = written.id(label)
  private def label: Map[String, String] = written.researcher.map(_.swap)
  private val W = AnalyticsRun.Window

  private lazy val metrics: Map[String, Row] =
    out.inWindow("researcher-metrics", W).map(r =>
      label(r.getAs[String]("researcherId")) -> r
    ).toMap

  private def bridgeRows(measure: String): Map[String, Row] =
    out.inWindow("bridges", W).filter(_.getAs[String]("measureName") == measure)
      .map(r => label(r.getAs[String]("researcherId")) -> r).toMap

  test("the run reads every record; the only integrity finding is the self-pair of D2") {
    assertEquals(out.rows("input-rejects"), Vector.empty)
    val violations = out.rows("integrity-violations")
    assertEquals(
      violations.map(_.getAs[String]("code")),
      Vector("PAIR_SELF_AFTER_RESOLUTION"),
      violations.map(r => s"${r.getAs[String]("code")} ${r.getAs[String]("subjectId")}").toString
    )
    val subject = violations.head.getAs[String]("subjectId")
    assertEquals(
      subject,
      Vector(
        UpstreamRun.workId("journals/adv/D2"),
        UpstreamRun.mentionId("journals/adv/D2", 1),
        UpstreamRun.mentionId("journals/adv/D2", 3)
      ).mkString("|")
    )
    assertEquals(metrics.keySet, everyone.toSet, "one metric row per researcher of the window")
  }

  test("distinct degree and weighted degree are exact: a 2-paper edge is one coauthor") {
    val expected: Map[String, (Long, Double)] = Map(
      "a1" -> (2L, 4.0),
      "a2" -> (2L, 4.0),
      "a3" -> (3L, 5.0),
      "a4" -> (3L, 5.0),
      "a5" -> (2L, 4.0),
      "a6" -> (2L, 4.0),
      "k1" -> (3L, 3.0),
      "k2" -> (3L, 3.0),
      "k3" -> (3L, 3.0),
      "k4" -> (4L, 4.0),
      "k5" -> (1L, 1.0),
      "s0" -> (4L, 4.0),
      "s1" -> (1L, 1.0),
      "s2" -> (1L, 1.0),
      "s3" -> (1L, 1.0),
      "s4" -> (1L, 1.0),
      "p1" -> (1L, 1.0),
      "p2" -> (2L, 2.0),
      "p3" -> (2L, 2.0),
      "p4" -> (2L, 2.0),
      "p5" -> (1L, 1.0),
      "i1" -> (0L, 0.0),
      "d1" -> (1L, 2.0),
      "d2" -> (1L, 2.0)
    )
    val got = metrics.map { case (l, r) =>
      l -> (r.getAs[Long]("distinctCoauthorCount"), r.getAs[Double]("weightedDegree"))
    }
    assertEquals(got, expected)
    // Every value here is exact: no work is above the pair-expansion limit.
    metrics.foreach { case (l, r) =>
      assert(r.getAs[Boolean]("degreeMeasuresComplete"), l)
      assert(r.getAs[Boolean]("structuralMeasuresComplete"), l)
      assertEquals(r.getAs[Long]("unexpandedTeamWorkCount"), 0L, l)
    }
    assertEquals(out.inWindow("edge-measure-exclusions", W), Vector.empty)
  }

  test(
    "duplicate pair lines and a self-pair after resolution: one d1-d2 edge of exactly 2 papers"
  ) {
    val edges = out.inWindow("coauthor-edges", W)
    assertEquals(edges.size, 7 + 7 + 4 + 4 + 1, "barbell 7, K4+pendant 7, star 4, path 4, d1-d2")
    edges.foreach { e =>
      val (a, b) = (e.getAs[String]("researcherA"), e.getAs[String]("researcherB"))
      assert(IdOrdering.compare(a, b) < 0, s"edge $a-$b is not canonical (or is a self-pair)")
    }
    val d = edges.filter(e =>
      Set(e.getAs[String]("researcherA"), e.getAs[String]("researcherB")) == Set(id("d1"), id("d2"))
    )
    assertEquals(d.size, 1)
    assertEquals(d.head.getAs[Long]("jointPublicationCount"), 2L)
    assertEquals(d.head.getAs[Int]("firstCollaborationYear"), 2016)
    assertEquals(d.head.getAs[Int]("lastCollaborationYear"), 2017)
    val supporting = out.inWindow("supporting-work-ids", W)
      .filter(_.getAs[String]("edgeId") == d.head.getAs[String]("edgeId"))
      .map(_.getAs[String]("workId")).sorted
    assertEquals(
      supporting,
      Vector(UpstreamRun.workId("journals/adv/D1"), UpstreamRun.workId("journals/adv/D2"))
    )
    // Team measures count distinct researchers per work: d1 is one researcher on D2.
    val d1 = metrics("d1")
    assertEquals(d1.getAs[Long]("publicationCount"), 2L)
    assertEquals(d1.getAs[Long]("totalCoauthorOccurrences"), 2L)
    assertEquals(d1.getAs[Long]("maximumCoauthorsOnOnePaper"), 1L)
  }

  test("connected components: six components with exact sizes and members") {
    val rows = out.inWindow("components", W)
    assertEquals(rows.map(_.getAs[Long]("size")).sorted, Vector(1L, 2L, 5L, 5L, 5L, 6L))
    components.foreach { members =>
      val ids = members.map(id)
      val expectedId = "component:" + ids.min(IdOrdering)
      members.foreach { m =>
        assertEquals(metrics(m).getAs[String]("componentId"), expectedId, m)
        assertEquals(metrics(m).getAs[Long]("componentSize"), members.size.toLong, m)
      }
      assert(rows.exists(r =>
        r.getAs[String]("componentId") == expectedId && r.getAs[Long]("size") == members.size
      ))
    }
    val largest = rows.filter(_.getAs[Boolean]("isLargest"))
    assertEquals(largest.map(_.getAs[Long]("size")), Vector(6L))
    assertEqualsDouble(largest.head.getAs[Double]("fractionOfResearchers"), 6.0 / 24.0, 1e-12)
  }

  test("k-core: the K4 is a 3-core and its pendant 1; the barbell is a 2-core; trees are 1") {
    val expected: Map[String, Int] =
      (barbell.map(_ -> 2) ++ Vector("k1", "k2", "k3", "k4").map(_ -> 3) ++
        Vector("k5" -> 1) ++ star.map(_ -> 1) ++ path.map(_ -> 1) ++ Vector("i1" -> 0) ++
        dup.map(_ -> 1)).toMap
    val got = metrics.map { case (l, r) =>
      l -> Option(r.getAs[Any]("coreness")).map(_.asInstanceOf[Int])
    }
    assertEquals(got, expected.map { case (k, v) => k -> Some(v) })
  }

  test("barbell: two communities joined by exactly one bridge edge; a3 and a4 are the brokers") {
    val community = barbell.map(l => l -> metrics(l).getAs[String]("communityId")).toMap
    assertEquals(community("a1"), community("a2"))
    assertEquals(community("a1"), community("a3"))
    assertEquals(community("a4"), community("a5"))
    assertEquals(community("a4"), community("a6"))
    assertNotEquals(community("a1"), community("a4"))
    val left = "community:" + Vector("a1", "a2", "a3").map(id).min(IdOrdering)
    val right = "community:" + Vector("a4", "a5", "a6").map(id).min(IdOrdering)
    assertEquals((community("a1"), community("a4")), (left, right))
    barbell.foreach(l => assertEquals(metrics(l).getAs[Long]("communitySize"), 3L, l))
    val comms = out.inWindow("communities", W)
      .filter(r => Set(left, right).contains(r.getAs[String]("communityId")))
    assertEquals(comms.size, 2)
    comms.foreach { c =>
      assertEquals(c.getAs[Long]("size"), 3L)
      assertEquals(c.getAs[Long]("internalEdges"), 3L)
      assertEquals(c.getAs[Long]("crossCommunityEdges"), 1L)
      assertEquals(c.getAs[Long]("distinctNeighbourCommunities"), 1L)
    }
    // The bridge edge a3-a4 is the only edge between the two communities.
    val between = out.inWindow("community-edges", W).filter(r =>
      Set(r.getAs[String]("communityA"), r.getAs[String]("communityB")) == Set(left, right)
    )
    assertEquals(between.size, 1)
    assertEquals(between.head.getAs[Long]("edgeCount"), 1L)
    assertEquals(between.head.getAs[Long]("jointPublicationCount"), 1L)

    // Cross-community degree (the selected measure): only the bridge endpoints touch another
    // community, each through one edge.
    val cross = bridgeRows("cross-community-degree")
    barbell.foreach { l =>
      val e = if (l == "a3" || l == "a4") 1.0 else 0.0
      assertEquals(cross(l).getAs[Double]("score"), e, l)
      assertEquals(cross(l).getAs[Double]("rawScore"), e, l)
      assert(cross(l).getAs[Boolean]("isSelectedMeasure"), l)
      assertEquals(metrics(l).getAs[String]("bridgeMetricName"), "cross-community-degree")
      assertEquals(metrics(l).getAs[Double]("bridgeScore"), e, l)
    }
    // Betweenness: a3 lies on the unique shortest path of {a1, a2} x {a4, a5, a6} (6 pairs), a4
    // on {a1, a2, a3} x {a5, a6} (6 pairs); nobody else brokers a pair.
    val bet = bridgeRows("approximate-betweenness")
    barbell.foreach { l =>
      val e = if (l == "a3" || l == "a4") 6.0 else 0.0
      assertEqualsDouble(bet(l).getAs[Double]("score"), e, 1e-9, l)
      assertEquals(bet(l).getAs[Int]("sampledSources"), 24, l)
      assertEquals(bet(l).getAs[Boolean]("truncated"), false, l)
      assert(!bet(l).getAs[Boolean]("isSelectedMeasure"), l)
    }
  }

  test("star versus path: degree and betweenness are exact on both trees") {
    val bet = bridgeRows("approximate-betweenness")
    // Star: s0 is on the path of all C(4,2) = 6 leaf pairs; leaves broker nothing.
    assertEqualsDouble(bet("s0").getAs[Double]("score"), 6.0, 1e-9)
    Vector("s1", "s2", "s3", "s4").foreach(l =>
      assertEqualsDouble(bet(l).getAs[Double]("score"), 0.0, 1e-9, l)
    )
    // Path: p2 brokers (p1, p3..p5) = 3, p3 brokers {p1, p2} x {p4, p5} = 4, p4 = 3.
    Vector("p1" -> 0.0, "p2" -> 3.0, "p3" -> 4.0, "p4" -> 3.0, "p5" -> 0.0).foreach {
      case (l, e) => assertEqualsDouble(bet(l).getAs[Double]("score"), e, 1e-9, l)
    }
    // K4 plus pendant: k4 is on the path of {k1, k2, k3} x {k5}.
    Vector("k1" -> 0.0, "k2" -> 0.0, "k3" -> 0.0, "k4" -> 3.0, "k5" -> 0.0).foreach {
      case (l, e) => assertEqualsDouble(bet(l).getAs[Double]("score"), e, 1e-9, l)
    }
    assertEquals(metrics("s0").getAs[Long]("distinctCoauthorCount"), 4L)
    assertEquals(
      path.map(l => metrics(l).getAs[Long]("distinctCoauthorCount")),
      Vector(1L, 2L, 2L, 2L, 1L)
    )
    assertEquals(
      metrics("s0").getAs[Long]("componentSize"),
      metrics("p3").getAs[Long]("componentSize")
    )
  }

  /** Hand-computed hop distances of every same-component pair (by label, unordered). */
  private val distance: Map[Set[String], Int] = {
    val barbellD = Vector(
      ("a1", "a2", 1),
      ("a1", "a3", 1),
      ("a2", "a3", 1),
      ("a4", "a5", 1),
      ("a4", "a6", 1),
      ("a5", "a6", 1),
      ("a3", "a4", 1),
      ("a1", "a4", 2),
      ("a2", "a4", 2),
      ("a3", "a5", 2),
      ("a3", "a6", 2),
      ("a1", "a5", 3),
      ("a1", "a6", 3),
      ("a2", "a5", 3),
      ("a2", "a6", 3)
    )
    val k4pD = Vector(
      ("k1", "k2", 1),
      ("k1", "k3", 1),
      ("k1", "k4", 1),
      ("k2", "k3", 1),
      ("k2", "k4", 1),
      ("k3", "k4", 1),
      ("k4", "k5", 1),
      ("k1", "k5", 2),
      ("k2", "k5", 2),
      ("k3", "k5", 2)
    )
    val starD = Vector(
      ("s0", "s1", 1),
      ("s0", "s2", 1),
      ("s0", "s3", 1),
      ("s0", "s4", 1),
      ("s1", "s2", 2),
      ("s1", "s3", 2),
      ("s1", "s4", 2),
      ("s2", "s3", 2),
      ("s2", "s4", 2),
      ("s3", "s4", 2)
    )
    val pathD = Vector(
      ("p1", "p2", 1),
      ("p2", "p3", 1),
      ("p3", "p4", 1),
      ("p4", "p5", 1),
      ("p1", "p3", 2),
      ("p2", "p4", 2),
      ("p3", "p5", 2),
      ("p1", "p4", 3),
      ("p2", "p5", 3),
      ("p1", "p5", 4)
    )
    (barbellD ++ k4pD ++ starD ++ pathD ++ Vector(("d1", "d2", 1)))
      .map { case (x, y, d) => Set(x, y) -> d }.toMap
  }

  private def pathRows: Vector[Row] = out.inWindow("path-evidence", W)

  private def rowOf(x: String, y: String): Row = {
    val pair = Set(id(x), id(y))
    val rs = pathRows.filter(r =>
      Set(r.getAs[String]("sourceResearcherId"), r.getAs[String]("targetResearcherId")) == pair
    )
    assertEquals(rs.size, 1, s"$x-$y")
    rs.head
  }

  private def labelsOf(r: Row): Vector[String] =
    r.getSeq[String](r.fieldIndex("researcherPath")).toVector.map(label)

  test("shortest paths: every pair of seeded researchers has a row with the hand-computed hops") {
    val seeded = everyone.filterNot(_ == "i1") // i1 has no coauthor, so it is no path seed
    assertEquals(pathRows.size, seeded.size * (seeded.size - 1) / 2)
    for {
      i <- seeded.indices
      j <- (i + 1) until seeded.size
    } {
      val (x, y) = (seeded(i), seeded(j))
      val r = rowOf(x, y)
      distance.get(Set(x, y)) match {
        case Some(d) =>
          assertEquals(r.getAs[String]("status"), "FOUND", s"$x-$y")
          assertEquals(r.getAs[Int]("hopCount"), d, s"$x-$y")
          val p = labelsOf(r)
          assertEquals(p.size, d + 1, s"$x-$y path $p")
          assertEquals(Set(p.head, p.last), Set(x, y), s"$x-$y path $p")
          // Every hop is a coauthor edge of the window, cited by its edge ID.
          assertEquals(r.getSeq[String](r.fieldIndex("edgeIds")).size, d, s"$x-$y")
          p.sliding(2).foreach(h =>
            assertEquals(distance.get(Set(h(0), h(1))), Some(1), s"$x-$y $p")
          )
        case None =>
          assertEquals(r.getAs[String]("status"), "DIFFERENT_COMPONENT", s"$x-$y")
          assertEquals(r.getAs[Int]("hopCount"), -1, s"$x-$y")
          assertEquals(labelsOf(r), Vector.empty, s"$x-$y")
      }
    }
    assert(!pathRows.exists(_.getAs[String]("status") == "BEYOND_DEPTH_BOUND"))
  }

  test("shortest paths with a unique answer take exactly the hand-drawn route") {
    def oriented(r: Row, expected: Vector[String]): Vector[String] = {
      val p = labelsOf(r)
      if (p.headOption == expected.headOption) p else p.reverse
    }
    Vector(
      Vector("a1", "a3", "a4", "a5"), // across the barbell's bridge edge
      Vector("p1", "p2", "p3", "p4", "p5"),
      Vector("s1", "s0", "s3"), // leaf to leaf through the centre
      Vector("k1", "k4", "k5")
    ).foreach(e => assertEquals(oriented(rowOf(e.head, e.last), e), e))
    // The barbell path cites the bridge edge, whose joint count is 1; its triangle hops count 2.
    val r = rowOf("a1", "a5")
    val joints = r.getSeq[Long](r.fieldIndex("jointPublicationCounts")).toVector
    assertEquals(joints.sorted, Vector(1L, 2L, 2L))
  }

  test("the empty window 2003-2014 is an empty graph: no row in any per-window dataset") {
    Vector(
      "researcher-metrics",
      "coauthor-edges",
      "supporting-work-ids",
      "components",
      "communities",
      "community-edges",
      "bridges",
      "path-evidence",
      "distance-estimates",
      "edge-measure-exclusions"
    ).foreach(d => assertEquals(out.inWindow(d, AnalyticsRun.EmptyWindow), Vector.empty, d))
  }
}
