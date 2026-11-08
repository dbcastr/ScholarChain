package scholarchain.sparkadversarial

import org.apache.spark.sql.Row

/**
 * Teams below, at and above the Hadoop pair-expansion limit, through the whole Spark job (Phase 11
 * finding F1). The upstream Hadoop run uses `maxPairExpansionTeamSize` = 3, applied as the Hadoop
 * team job applies it: a team of at most 3 authors gets its pair candidates, a larger one gets none
 * and one `oversize-team-v1` record (limit 3) instead. Window 2015-2026:
 * {{{
 *   B1 2016 {b1, b2}            below the limit: pairs expanded
 *   T1 2017 {t1, t2, t3}        exactly at the limit: pairs expanded, nothing marked
 *   O1 2018 {o1, o2, o3, o4}    above the limit: no pair, one oversize record
 *   C1 2019 {o1, c1}            o1's only expanded coauthorship: c1 joins o1's component
 * }}}
 * Expected, by the `researcher-metrics-v2` and `edge-measure-exclusion-v1` contracts:
 *   - o1..o4 are MEMBER (they share O1 with other resolved researchers): both completeness flags
 *     false, O1 cited, 3 omitted coauthor occurrences each, limit 3;
 *   - c1 is COMPONENT (it shares a component with the MEMBER o1): degree exact, structure not;
 *   - b1, b2, t1, t2, t3 are complete, and the at-limit team has its exact clique values.
 */
class OversizeTeamLimitSuite extends munit.FunSuite {
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(15, "min")

  private val Limit = 3
  private val O1 = UpstreamRun.workId("journals/adv/O1")
  private val papers = Vector(
    Paper("journals/adv/B1", 2016, Vector("b1", "b2")),
    Paper("journals/adv/T1", 2017, Vector("t1", "t2", "t3")),
    Paper("journals/adv/O1", 2018, Vector("o1", "o2", "o3", "o4")),
    Paper("journals/adv/C1", 2019, Vector("o1", "c1"))
  )

  private lazy val written =
    UpstreamRun.write(LocalSpark.scratch("oversize"), papers, Limit, "oversize-limit-v1")
  private lazy val out: AnalyticsRun.Output =
    AnalyticsRun.run(
      written,
      "oversize"
    ).fold(e => fail(s"the Spark job refused the run: $e"), identity)
  private def label: Map[String, String] = written.researcher.map(_.swap)
  private val W = AnalyticsRun.Window

  private lazy val metrics: Map[String, Row] =
    out.inWindow("researcher-metrics", W).map(r =>
      label(r.getAs[String]("researcherId")) -> r
    ).toMap
  private lazy val exclusions: Map[String, Row] =
    out.inWindow("edge-measure-exclusions", W)
      .map(r => label(r.getAs[String]("researcherId")) -> r).toMap

  private def ids(r: Row, field: String): Vector[String] =
    r.getSeq[String](r.fieldIndex(field)).toVector
  private def limitOf(r: Row): Option[Int] =
    Option(r.getAs[Any]("pairExpansionLimit")).map(_.asInstanceOf[Int])
  private def flags(r: Row): (Boolean, Boolean) =
    (r.getAs[Boolean]("degreeMeasuresComplete"), r.getAs[Boolean]("structuralMeasuresComplete"))

  test("the oversize record is read and its work enters the window: no reject, no violation") {
    assertEquals(out.rows("input-rejects"), Vector.empty)
    assertEquals(out.rows("integrity-violations").map(_.getAs[String]("code")), Vector.empty)
    assertEquals(metrics.keySet, Set("b1", "b2", "t1", "t2", "t3", "o1", "o2", "o3", "o4", "c1"))
    // No coauthor edge exists among O1's authors: the pairs were never expanded.
    val oIds = Set("o1", "o2", "o3", "o4").map(written.id)
    val edges = out.inWindow("coauthor-edges", W)
    assert(
      !edges.exists(e =>
        oIds.contains(e.getAs[String]("researcherA")) &&
          oIds.contains(e.getAs[String]("researcherB"))
      ),
      "an edge between two O1 authors would mean the oversize team was expanded"
    )
    assertEquals(edges.size, 1 + 3 + 1, "b1-b2, the T1 triangle, o1-c1")
  }

  test("above the limit: every O1 author is MEMBER, both flags false, O1 cited, limit 3") {
    Vector("o1", "o2", "o3", "o4").foreach { l =>
      val m = metrics(l)
      assertEquals(flags(m), (false, false), l)
      assertEquals(m.getAs[Long]("unexpandedTeamWorkCount"), 1L, l)
      assertEquals(ids(m, "unexpandedTeamWorkIds"), Vector(O1), l)
      assertEquals(m.getAs[Long]("unexpandedCoauthorOccurrences"), 3L, l)
      assertEquals(limitOf(m), Some(Limit), l)
      // The team measures count O1: 3 coauthors on one paper.
      assertEquals(m.getAs[Long]("maximumCoauthorsOnOnePaper"), 3L, l)
      // weightedDegree + omitted occurrences = total coauthor occurrences.
      assertEquals(
        m.getAs[Double]("weightedDegree") + m.getAs[Long]("unexpandedCoauthorOccurrences"),
        m.getAs[Long]("totalCoauthorOccurrences").toDouble,
        l
      )
      val e = exclusions(l)
      assertEquals(e.getAs[String]("scope"), "MEMBER", l)
      assertEquals(ids(e, "unexpandedWorkIds"), Vector(O1), l)
      assertEquals(e.getAs[Long]("unexpandedCoauthorOccurrences"), 3L, l)
      assertEquals(limitOf(e), Some(Limit), l)
    }
    // o2..o4 have no expanded coauthorship at all: the stored "0 distinct coauthors" and
    // "component of 1" are lower bounds, and they are marked as such.
    Vector("o2", "o3", "o4").foreach { l =>
      val m = metrics(l)
      assertEquals(m.getAs[Long]("distinctCoauthorCount"), 0L, l)
      assertEquals(m.getAs[Double]("weightedDegree"), 0.0, l)
      assertEquals(m.getAs[Long]("componentSize"), 1L, l)
      assertEquals(m.getAs[Long]("publicationCount"), 1L, l)
      assertEquals(m.getAs[Long]("totalCoauthorOccurrences"), 3L, l)
    }
    val o1 = metrics("o1")
    assertEquals(o1.getAs[Long]("distinctCoauthorCount"), 1L)
    assertEquals(o1.getAs[Long]("publicationCount"), 2L)
    assertEquals(o1.getAs[Long]("totalCoauthorOccurrences"), 4L)
    assertEquals(o1.getAs[Long]("componentSize"), 2L)
  }

  test("a researcher in a MEMBER's component is COMPONENT: degree exact, structure not exact") {
    val c1 = metrics("c1")
    assertEquals(flags(c1), (true, false))
    assertEquals(c1.getAs[Long]("unexpandedTeamWorkCount"), 0L)
    assertEquals(ids(c1, "unexpandedTeamWorkIds"), Vector.empty)
    assertEquals(c1.getAs[Long]("unexpandedCoauthorOccurrences"), 0L)
    assertEquals(limitOf(c1), None)
    assertEquals(c1.getAs[Long]("distinctCoauthorCount"), 1L)
    val e = exclusions("c1")
    assertEquals(e.getAs[String]("scope"), "COMPONENT")
    assertEquals(e.getAs[Long]("componentMembersOnUnexpandedWorks"), 1L)
    assertEquals(e.getAs[String]("componentId"), c1.getAs[String]("componentId"))
    assertEquals(exclusions.keySet, Set("o1", "o2", "o3", "o4", "c1"))
  }

  test("at and below the limit: the teams are expanded, exact and never marked incomplete") {
    Vector("t1", "t2", "t3").foreach { l =>
      val m = metrics(l)
      assertEquals(flags(m), (true, true), l)
      assertEquals(m.getAs[Long]("distinctCoauthorCount"), 2L, l)
      assertEquals(m.getAs[Double]("weightedDegree"), 2.0, l)
      assertEquals(m.getAs[Long]("componentSize"), 3L, l)
      assertEquals(Option(m.getAs[Any]("coreness")), Some(2), l)
      assertEquals(m.getAs[Long]("unexpandedTeamWorkCount"), 0L, l)
      assertEquals(limitOf(m), None, l)
    }
    Vector("b1", "b2").foreach { l =>
      val m = metrics(l)
      assertEquals(flags(m), (true, true), l)
      assertEquals(m.getAs[Long]("distinctCoauthorCount"), 1L, l)
      assertEquals(limitOf(m), None, l)
    }
    assert(!exclusions.keySet.exists(l => l.startsWith("t") || l.startsWith("b")))
  }
}
