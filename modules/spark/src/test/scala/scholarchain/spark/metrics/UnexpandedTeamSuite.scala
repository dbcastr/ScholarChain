package scholarchain.spark.metrics

import org.apache.spark.rdd.RDD
import scholarchain.core.model.MatchOutcome
import scholarchain.spark.SparkFixture
import scholarchain.spark.exports.{EdgeMeasureExclusionRow, ResearcherMetricsRow}
import scholarchain.spark.fixtures.{CollaborationFixture, TestConfig, Upstream, WorkSpec}
import scholarchain.spark.graph.CoauthorGraph
import scholarchain.spark.report.UnexpandedTeamReport

/**
 * Known graphs for works whose coauthor pairs the Hadoop stage did not expand (Phase 11 review
 * finding F1): Hadoop writes the team and every authorship of a work with more than
 * `maxPairExpansionTeamSize` authors (100 in modules/hadoop/config/hadoop-local-bounded.yaml), but
 * no pair candidate, and one `oversize-teams` record instead.
 *
 * Before this change the Spark stage never read `oversize-teams`: the 101 authors of such a work
 * got a metric row saying "0 distinct coauthors, component of size 1" with nothing marking it
 * incomplete, while the team measures said "100 coauthors on one paper". Every expected number
 * below is derived by hand in the test that asserts it.
 *
 * Window: 2015-2026 (every work below is from 2016-2020).
 */
class UnexpandedTeamSuite extends munit.FunSuite {
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(10, "min")

  private val spark = SparkFixture.spark
  private val cfg = TestConfig.config
  private val window = CollaborationFixture.LateWindow

  private def people(prefix: String, n: Int): Vector[String] = (1 to n).toVector.map(i =>
    f"$prefix$i%03d"
  )

  private final class Analysed(val built: Upstream.Built, val out: WindowAnalytics.Outputs) {
    lazy val metrics: Map[String, ResearcherMetricsRow] =
      out.metrics.collect().map(r => (r.researcherId, r)).toMap
    lazy val exclusions: Map[String, EdgeMeasureExclusionRow] =
      out.exclusions.collect().map(r => (r.researcherId, r)).toMap
    def id(person: String): String = built.researcher(person)
  }

  /**
   * Builds the upstream runs exactly as Hadoop and entity resolution would write them, the coauthor
   * graph from the pair candidates, and runs the window analytics with the `oversize-teams` works.
   */
  private def analyse(
      specs: Vector[WorkSpec],
      fixture: String,
      limit: Int = Upstream.DefaultPairExpansionLimit,
      unresolvedPeople: Set[String] = Set.empty,
      repeatOversizeRecords: Int = 1
  ): Analysed = {
    val built = Upstream.build(
      specs,
      unresolvedPeople = unresolvedPeople,
      fixture = fixture,
      pairExpansionLimit = limit
    )
    val manifest = CollaborationFixture.sparkManifest(built, cfg.configHash)
    val prov = CollaborationFixture.provenanceContext(
      built,
      manifest.runId,
      cfg.graph.policyVersion,
      cfg.spark.metricVersion,
      cfg.spark.summaryVersion
    )
    val sc = spark.sparkContext
    val resolution: RDD[(String, String)] = sc.parallelize(
      built.assignments
        .filter(_.decision == MatchOutcome.Accepted)
        .map(d => (d.sourceId, d.targetId)),
      2
    )
    val workResearchers: RDD[(String, String)] = sc.parallelize(
      specs
        .flatMap(s =>
          s.authors
            .filterNot(unresolvedPeople.contains)
            .map(p => (Upstream.workId(s.key), built.researcher(p)))
        )
        .distinct,
      2
    )
    val workYears: RDD[(String, Int)] =
      sc.parallelize(specs.flatMap(s => s.year.map(y => (Upstream.workId(s.key), y))), 2)
    val coauthor = CoauthorGraph.build(spark, sc.parallelize(built.pairs, 2), resolution, cfg, prov)
    val unexpanded: RDD[(String, Int)] = sc.parallelize(
      Vector.fill(repeatOversizeRecords)(built.oversizeTeams.map(t => (t.workId, t.limit))).flatten,
      2
    )
    val out = WindowAnalytics.run(
      spark,
      window,
      workResearchers,
      workYears,
      coauthor.edges,
      unexpanded,
      cfg,
      TestConfig.community,
      TestConfig.bridge,
      prov
    )
    new Analysed(built, out)
  }

  /** weightedDegree plus the omitted occurrences is the occurrence total of the authorships. */
  private def assertOccurrencesReconcile(a: Analysed): Unit =
    a.metrics.values.foreach { m =>
      val omitted = a.exclusions.get(m.researcherId).map(_.unexpandedCoauthorOccurrences)
      assertEquals(
        m.weightedDegree + omitted.getOrElse(0L).toDouble,
        m.totalCoauthorOccurrences.toDouble,
        s"W + omitted occurrences must equal T for ${m.researcherId}"
      )
    }

  /**
   * The six `researcher-metrics-v2` completeness fields of every metric row agree exactly with the
   * researcher's `edge-measure-exclusions` row: MEMBER is (degree false, structural false),
   * COMPONENT is (true, false), and a researcher without a row is (true, true) with no omitted
   * occurrence. Counts, work IDs and limit are the row's own values; every exclusion row has a
   * metric row; and the core rules count <= publicationCount and "limit set exactly when the count
   * is above 0" hold.
   */
  private def assertCompletenessAgrees(a: Analysed): Unit = {
    assert(
      a.exclusions.keySet.subsetOf(a.metrics.keySet),
      "every exclusion row names a researcher with a metric row"
    )
    a.metrics.values.foreach { m =>
      val id = m.researcherId
      val flags = (m.degreeMeasuresComplete, m.structuralMeasuresComplete)
      a.exclusions.get(id) match {
        case Some(e) =>
          assertEquals(
            (
              m.unexpandedTeamWorkCount,
              m.unexpandedTeamWorkIds,
              m.unexpandedCoauthorOccurrences,
              m.pairExpansionLimit
            ),
            (
              e.unexpandedWorkCount,
              e.unexpandedWorkIds,
              e.unexpandedCoauthorOccurrences,
              e.pairExpansionLimit
            ),
            s"$id: counts, IDs and limit equal the exclusion row"
          )
          val expected =
            if (e.scope == EdgeMeasureExclusionRow.Member) (false, false) else (true, false)
          assertEquals(flags, expected, s"$id: scope ${e.scope}")
          assertEquals(
            e.incompleteMeasures.contains("distinctCoauthorCount"),
            !m.degreeMeasuresComplete,
            s"$id: the row's measure list and the degree flag agree"
          )
        case None =>
          assertEquals(flags, (true, true), s"$id: no exclusion row, complete measures")
          assertEquals(m.unexpandedCoauthorOccurrences, 0L, id)
      }
      assert(m.unexpandedTeamWorkCount <= m.publicationCount, id)
      assertEquals(m.pairExpansionLimit.isDefined, m.unexpandedTeamWorkCount > 0L, id)
      assertEquals(m.schemaVersion, "researcher-metrics-v2", id)
    }
    assertEquals(
      a.out.violations.filter(_.code == "OUTPUT_CONTRACT_VIOLATION").count(),
      0L,
      "every metric row passed the core validator"
    )
  }

  /** The completeness fields of a researcher none of whose works was left out. */
  private def assertAllComplete(m: ResearcherMetricsRow): Unit = {
    assertEquals(m.unexpandedTeamWorkCount, 0L, m.researcherId)
    assertEquals(m.unexpandedTeamWorkIds, Seq.empty[String], m.researcherId)
    assertEquals(m.unexpandedCoauthorOccurrences, 0L, m.researcherId)
    assertEquals(m.pairExpansionLimit, None, m.researcherId)
    assert(m.degreeMeasuresComplete && m.structuralMeasuresComplete, m.researcherId)
  }

  private val allMeasures =
    Vector(
      "distinctCoauthorCount",
      "weightedDegree",
      "componentId",
      "componentSize",
      "communityId",
      "coreness",
      "bridgeScore"
    )
  private val structuralMeasures = allMeasures.drop(2)

  test("one 101-author work above the limit of 100: every author is marked, nothing is hidden") {
    val big = WorkSpec("conf/big/W101", Some(2020), people("P", 101))
    // The record is listed twice on purpose: a work is one work however often it is listed.
    val a = analyse(Vector(big), "unexpanded-101", repeatOversizeRecords = 2)
    val work = Upstream.workId(big.key)

    // Hadoop's view: team and authorships, no pairs, one oversize-team record.
    assertEquals(a.built.pairs.size, 0)
    assertEquals(
      a.built.oversizeTeams.map(t => (t.workId, t.teamSize, t.limit, t.potentialPairs)),
      Vector((work, 101, 100, 5050L))
    )

    // The metric values are unchanged (the graph has no edge), but each is now marked.
    assertEquals(a.metrics.size, 101)
    a.metrics.values.foreach { m =>
      assertEquals(m.publicationCount, 1L)
      assertEquals(m.totalCoauthorOccurrences, 100L, "100 other researchers on the work")
      assertEquals(m.maximumCoauthorsOnOnePaper, 100L)
      assertEquals(m.maximumTeamWorkIds, Seq(work))
      assertEquals(m.distinctCoauthorCount, 0L, "no coauthor edge exists for the work")
      assertEquals(m.weightedDegree, 0.0)
      assertEquals(m.componentSize, 1L)
    }
    assertEquals(a.exclusions.keySet, a.metrics.keySet, "every author has an exclusion row")
    a.exclusions.values.foreach { e =>
      assertEquals(e.scope, EdgeMeasureExclusionRow.Member)
      assertEquals(e.incompleteMeasures, allMeasures)
      assertEquals(e.unexpandedWorkCount, 1L)
      assertEquals(e.unexpandedWorkIds, Seq(work))
      assertEquals(e.unexpandedCoauthorOccurrences, 100L)
      assertEquals(e.pairExpansionLimit, Some(100))
      assertEquals(e.componentId, a.metrics(e.researcherId).componentId)
      assertEquals(e.componentMembersOnUnexpandedWorks, 1L, "a singleton component")
      assertEquals(e.metricVersion, cfg.spark.metricVersion)
      assertEquals(e.graphPolicyVersion, cfg.graph.policyVersion)
      assertEquals((e.windowStartYear, e.windowEndYear), (2015, 2026))
      assert(e.provenance.sourceRecordIds.contains(work), e.provenance.sourceRecordIds)
      assertEquals(e.provenance.runId, e.runId)
    }
    assertOccurrencesReconcile(a)
    assertCompletenessAgrees(a)
    a.metrics.values.foreach { m =>
      assertEquals(m.unexpandedTeamWorkCount, 1L)
      assertEquals(m.unexpandedTeamWorkIds, Seq(work))
      assertEquals(m.unexpandedCoauthorOccurrences, 100L)
      assertEquals(m.pairExpansionLimit, Some(100))
      assertEquals((m.degreeMeasuresComplete, m.structuralMeasuresComplete), (false, false))
    }
    assertEquals(
      a.out.report.unexpandedTeams,
      UnexpandedTeamReport(
        works = 1L,
        worksWithResolvedCoauthors = 1L,
        resolvedPairsNotInGraph = 5050L, // 101 * 100 / 2
        coauthorOccurrencesNotInGraph = 10100L, // 101 * 100
        researchersWithIncompleteDegreeMeasures = 101L,
        researchersWithIncompleteStructuralMeasures = 101L,
        componentsWithIncompleteMeasures = 101L,
        pairExpansionLimits = Vector(100)
      )
    )
    assertEquals(a.out.violations.filter(_.code == "OUTPUT_CONTRACT_VIOLATION").count(), 0L)
  }

  test("a normal team plus an oversize team: members, their component, and the untouched rest") {
    // W1 2016  Ada, Ben, Cleo        W3 2018  Cleo, Dan
    // W2 2020  Ada + O001..O100      W4 2019  Eve, Finn
    // (101 authors, above the limit)
    // Edges: Ada-Ben, Ada-Cleo, Ben-Cleo (W1), Cleo-Dan (W3), Eve-Finn (W4). W2 adds none.
    // Components: {Ada, Ben, Cleo, Dan}, {Eve, Finn}, and O001..O100 as 100 singletons.
    val specs = Vector(
      WorkSpec("conf/mix/W1", Some(2016), Vector("Ada", "Ben", "Cleo")),
      WorkSpec("conf/mix/W2", Some(2020), "Ada" +: people("O", 100)),
      WorkSpec("conf/mix/W3", Some(2018), Vector("Cleo", "Dan")),
      WorkSpec("conf/mix/W4", Some(2019), Vector("Eve", "Finn"))
    )
    val a = analyse(specs, "unexpanded-mixed")
    val w2 = Upstream.workId("conf/mix/W2")
    assertEquals(a.built.oversizeTeams.map(_.workId), Vector(w2))
    assertEquals(a.built.pairs.size, 3 + 1 + 1, "W1, W3 and W4 are expanded; W2 is not")

    val ada = a.metrics(a.id("Ada"))
    assertEquals(ada.publicationCount, 2L)
    assertEquals(ada.totalCoauthorOccurrences, 102L, "2 on W1 + 100 on W2")
    assertEquals(ada.maximumCoauthorsOnOnePaper, 100L)
    assertEquals(ada.maximumTeamWorkIds, Seq(w2))
    assertEquals(ada.distinctCoauthorCount, 2L, "Ben and Cleo: the W2 coauthors are not edges")
    assertEquals(ada.weightedDegree, 2.0)
    assertEquals(ada.componentSize, 4L)

    val adaRow = a.exclusions(a.id("Ada"))
    assertEquals(adaRow.scope, EdgeMeasureExclusionRow.Member)
    assertEquals(adaRow.incompleteMeasures, allMeasures)
    assertEquals(adaRow.unexpandedWorkIds, Seq(w2))
    assertEquals(adaRow.unexpandedCoauthorOccurrences, 100L)
    assertEquals(adaRow.componentMembersOnUnexpandedWorks, 1L, "Ada is the only member in it")

    // Ben, Cleo and Dan share no unexpanded work, but their component holds Ada.
    Vector("Ben", "Cleo", "Dan").foreach { p =>
      val row = a.exclusions.getOrElse(a.id(p), fail(s"$p has no exclusion row"))
      assertEquals(row.scope, EdgeMeasureExclusionRow.Component, p)
      assertEquals(row.incompleteMeasures, structuralMeasures, p)
      assertEquals(row.unexpandedWorkCount, 0L, p)
      assertEquals(row.unexpandedWorkIds, Seq.empty[String], p)
      assertEquals(row.unexpandedCoauthorOccurrences, 0L, p)
      assertEquals(row.pairExpansionLimit, None, p)
      assertEquals(row.componentId, ada.componentId, p)
    }
    assertEquals(a.metrics(a.id("Ben")).distinctCoauthorCount, 2L, "Ben's degree is complete")

    // Eve and Finn are untouched: complete measures, no row.
    Vector("Eve", "Finn").foreach { p =>
      assertEquals(a.exclusions.get(a.id(p)), None, p)
      assertEquals(a.metrics(a.id(p)).componentSize, 2L, p)
    }

    // The 100 other W2 authors are members in singleton components.
    people("O", 100).foreach { p =>
      val m = a.metrics(a.id(p))
      assertEquals((m.distinctCoauthorCount, m.componentSize), (0L, 1L), p)
      val row = a.exclusions(a.id(p))
      assertEquals(row.scope, EdgeMeasureExclusionRow.Member, p)
      assertEquals(row.unexpandedCoauthorOccurrences, 100L, p)
    }

    assertEquals(a.exclusions.size, 1 + 3 + 100)
    assertOccurrencesReconcile(a)
    assertCompletenessAgrees(a)
    // The metric rows carry the same three cases by hand: MEMBER, COMPONENT, untouched.
    assertEquals(
      (
        ada.unexpandedTeamWorkCount,
        ada.unexpandedTeamWorkIds,
        ada.unexpandedCoauthorOccurrences,
        ada.pairExpansionLimit,
        ada.degreeMeasuresComplete,
        ada.structuralMeasuresComplete
      ),
      (1L, Seq(w2), 100L, Some(100), false, false),
      "Ada: one left-out work with 100 resolved coauthors"
    )
    Vector("Ben", "Cleo", "Dan").foreach { p =>
      val m = a.metrics(a.id(p))
      assertEquals(
        (m.unexpandedTeamWorkCount, m.unexpandedTeamWorkIds, m.pairExpansionLimit),
        (0L, Seq.empty[String], None),
        p
      )
      assertEquals(
        (m.degreeMeasuresComplete, m.structuralMeasuresComplete),
        (true, false),
        s"$p: exact degree, but the component holds Ada"
      )
    }
    Vector("Eve", "Finn").foreach(p => assertAllComplete(a.metrics(a.id(p))))
    assertEquals(
      a.out.report.unexpandedTeams,
      UnexpandedTeamReport(
        works = 1L,
        worksWithResolvedCoauthors = 1L,
        resolvedPairsNotInGraph = 5050L,
        coauthorOccurrencesNotInGraph = 10100L,
        researchersWithIncompleteDegreeMeasures = 101L,
        researchersWithIncompleteStructuralMeasures = 104L,
        componentsWithIncompleteMeasures = 101L, // Ada's component and the 100 singletons
        pairExpansionLimits = Vector(100)
      )
    )
  }

  test("a team of exactly the limit is expanded in full and nothing is marked") {
    val atLimit = WorkSpec("conf/limit/W100", Some(2020), people("Q", 100))
    val a = analyse(Vector(atLimit), "unexpanded-at-limit")
    assertEquals(a.built.oversizeTeams, Vector.empty, "100 authors is not above the limit of 100")
    assertEquals(a.built.pairs.size, 4950, "100 * 99 / 2 pairs")
    assertEquals(a.metrics.size, 100)
    a.metrics.values.foreach { m =>
      assertEquals(m.distinctCoauthorCount, 99L)
      assertEquals(m.weightedDegree, 99.0)
      assertEquals(m.totalCoauthorOccurrences, 99L)
      assertEquals(m.componentSize, 100L)
      assertEquals(m.coreness, Some(99), "a 100-clique is a 99-core")
    }
    assertEquals(a.exclusions, Map.empty[String, EdgeMeasureExclusionRow])
    assertEquals(a.out.report.unexpandedTeams, UnexpandedTeamReport.empty)
    assertOccurrencesReconcile(a)
    // An exact-limit team was expanded, so every row is all-complete.
    a.metrics.values.foreach(assertAllComplete)
    assertCompletenessAgrees(a)
  }

  test("the limit is read from the oversize-team records, not assumed: the same team at 99") {
    val team = WorkSpec("conf/limit/W100b", Some(2020), people("R", 100))
    val a = analyse(Vector(team), "unexpanded-limit-99", limit = 99)
    assertEquals(a.built.pairs.size, 0)
    assertEquals(a.exclusions.size, 100)
    assert(a.exclusions.values.forall(_.pairExpansionLimit.contains(99)))
    assert(a.exclusions.values.forall(_.unexpandedCoauthorOccurrences == 99L))
    assertEquals(a.out.report.unexpandedTeams.pairExpansionLimits, Vector(99))
    assertOccurrencesReconcile(a)
    assertCompletenessAgrees(a)
    assert(a.metrics.values.forall(_.pairExpansionLimit.contains(99)), "the limit reaches the row")
    assert(a.metrics.values.forall(m => !m.degreeMeasuresComplete))
  }

  test("an unexpanded work with a single resolved researcher makes no measure incomplete") {
    // 101 mentions, but only Solo is resolved: no researcher pair is missing from the graph.
    val others = people("U", 100)
    val work = WorkSpec("conf/solo/W101", Some(2020), "Solo" +: others)
    val a = analyse(Vector(work), "unexpanded-solo", unresolvedPeople = others.toSet)
    assertEquals(a.metrics.keySet, Set(a.id("Solo")))
    assertEquals(a.metrics(a.id("Solo")).totalCoauthorOccurrences, 0L)
    assertEquals(a.exclusions, Map.empty[String, EdgeMeasureExclusionRow])
    assertEquals(
      a.out.report.unexpandedTeams,
      UnexpandedTeamReport.empty.copy(works = 1L, pairExpansionLimits = Vector(100)),
      "the work is counted, but it removes no edge contribution"
    )
    // The metric row still names the left-out work, but nothing is incomplete: no pair of
    // resolved researchers is missing from the graph.
    val solo = a.metrics(a.id("Solo"))
    assertEquals(
      (
        solo.unexpandedTeamWorkCount,
        solo.unexpandedTeamWorkIds,
        solo.unexpandedCoauthorOccurrences,
        solo.pairExpansionLimit,
        solo.degreeMeasuresComplete,
        solo.structuralMeasuresComplete
      ),
      (1L, Seq(Upstream.workId("conf/solo/W101")), 0L, Some(100), true, true)
    )
    assertCompletenessAgrees(a)
  }
}
