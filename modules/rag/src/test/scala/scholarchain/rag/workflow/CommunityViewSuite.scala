package scholarchain.rag.workflow

import scholarchain.core.model.{TimeWindow, VerificationStatus}
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  AttrValue, DynamoStore, Item, KeyCondition, LogicalTable, QueryPage, WriteCondition
}
import scholarchain.storage.loaders.{MetricKeys, MetricsReader}

/**
 * Community views after review (findings 7 and 9): a per-researcher examination budget, partial
 * views (truncated lists, coauthors without a known community) verified as at most PARTIAL, real
 * issue codes for metric read errors, and the community-records gap note on every answer that uses
 * community views.
 */
class CommunityViewSuite extends munit.FunSuite {
  import WorkflowWorld.*
  import VerificationStatus.*

  private val storage = shared.env.storage

  /** Overrides the metric-record reads of selected researchers (absent or failing). */
  private final class MetricOverride(
      inner: DynamoStore,
      rules: Map[String, Either[StorageError, Option[Item.Item]]]
  ) extends DynamoStore {
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) = inner.putItem(t, item, c)
    def getItem(t: LogicalTable, key: Item.Item) =
      rules.collectFirst {
        case (rid, out)
            if t == LogicalTable.ResearcherMetricCache &&
              key.get("pk").contains(AttrValue.S(MetricKeys.metricPk(rid))) => out
      }.getOrElse(inner.getItem(t, key))
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, c, limit, start)
  }

  private def build(
      cfg: WorkflowConfig = WorkflowHarness.config(),
      rules: Map[String, Either[StorageError, Option[Item.Item]]] = Map.empty,
      model: ModelClient = new EchoModel()
  ): CollaborationWorkflow =
    new CollaborationWorkflow(
      cfg,
      storage.graphReader(graph()),
      new MetricsReader(new MetricOverride(shared.env.dynamo, rules), storage.retrier, 100),
      directory(),
      None,
      model,
      AuditPorts(storage.querySessions, storage.evidenceBundles, storage.queryAudits),
      new ManualWorkflowClock()
    )

  private def run(wf: CollaborationWorkflow, q: String): WorkflowResult =
    wf.run(WorkflowHarness.queryId(), q, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )

  private def views(r: WorkflowResult): Vector[(String, CommunityViewFact)] =
    EvidenceBuilder.facts(r.bundle).toVector.collect { case (e, v: CommunityViewFact) => e -> v }

  private def crossVerdicts(r: WorkflowResult): Vector[ClaimVerdict] =
    r.verdicts.filter(_.checks.exists(_.kind == AssertionKinds.CrossCommunityCoauthors))

  private val carmenQ = "Which communities does Carmen Diaz reach through her coauthors?"
  private val bridgeQ = "Who are the top bridge researchers between 2015 and 2026?"

  test("a complete view verifies; the budget is per researcher and recorded in the view") {
    val r = run(build(), carmenQ)
    val v = views(r).head._2
    assert(!v.partial && !v.truncated, v.toString)
    assertEquals(v.examinationBudget, 10)
    assertEquals(v.unclassifiedCoauthorIds, Vector.empty)
    assertEquals(crossVerdicts(r).map(_.status), Vector(Verified))

    // A budget of one per researcher: every ranked researcher is examined (none is starved by the
    // ones before it), and every count is verified as partial, never VERIFIED.
    val one = run(build(WorkflowHarness.config("maxEdgeEvidenceFetches" -> "1")), bridgeQ)
    val vs = views(one).map(_._2)
    assert(vs.size >= 3, vs.toString)
    assert(vs.forall(x => x.examinationBudget == 1 && x.examined == math.min(1, x.coauthorsSeen)))
    assert(vs.filter(_.coauthorsSeen > 1).forall(x => x.partial && x.truncated))
    val cross = crossVerdicts(one)
    assert(cross.nonEmpty)
    assert(
      cross.filter(_.text.contains(vs.find(_.partial).get.researcherId)).forall(_.status ==
        PartiallySupported)
    )
    assert(!cross.exists(v =>
      v.status == Verified && vs.exists(x =>
        x.partial &&
          v.text.contains(x.researcherId)
      )
    ))
    val labelled = one.answer.claims.filter(c => cross.exists(_.claimId == c.claimId))
    assert(labelled.forall(c =>
      c.verificationStatus == Verified || c.uncertainty.exists(_.contains("partial"))
    ))
  }

  test("budget zero: '0 cross-community coauthors' on an unexamined view is never VERIFIED") {
    val r = run(build(WorkflowHarness.config("maxEdgeEvidenceFetches" -> "0")), bridgeQ)
    val vs = views(r).map(_._2)
    assert(vs.nonEmpty && vs.forall(v => v.examined == 0 && v.crossCommunityCoauthorIds.isEmpty))
    assert(vs.filter(_.coauthorsSeen > 0).forall(_.partial))
    val zero = crossVerdicts(r)
    assert(zero.nonEmpty)
    assert(
      zero.forall(_.status == PartiallySupported),
      zero.map(v => v.status -> v.reasons).toString
    )
    assert(zero.forall(_.reasons.exists(_.contains("community view is partial"))))
    assert(r.audit.issues.exists(_.code == "COMMUNITY_VIEW_PARTIAL"))
  }

  test("a coauthor without a metric record is unclassified, and the view is partial") {
    val r = run(build(rules = Map(id("alice") -> Right(None))), carmenQ)
    val (ev, v) = views(r).find(_._2.researcherId == id("carmen")).get
    assertEquals(v.unclassifiedCoauthorIds, Vector(id("alice")))
    assert(!v.crossCommunityCoauthorIds.contains(id("alice")) && v.partial && !v.truncated)
    assertEquals(crossVerdicts(r).map(_.status), Vector(PartiallySupported))
    // The neighbouring-community count of a partial view is partial too, and a larger stated
    // count is not backed by it.
    def neighbours(n: Double) = SynthClaim(
      "claim-n",
      s"${id("carmen")} has coauthors in ${n.toLong} neighbouring communities.",
      Vector(ev),
      Vector(SynthAssertion(
        AssertionKinds.NeighborCommunities,
        Vector(id("carmen")),
        None,
        Some(TimeWindow(2015, 2026)),
        Some(n),
        None,
        None,
        None,
        None
      ))
    )
    val seen = v.neighborCommunities.size.toDouble
    assertEquals(
      ClaimVerifier.verify(r.bundle, Vector(neighbours(seen))).head.status,
      PartiallySupported
    )
    assertEquals(
      ClaimVerifier.verify(r.bundle, Vector(neighbours(seen + 1))).head.status,
      Unsupported
    )
    val complete = run(build(), carmenQ)
    val cev = views(complete).head._1
    assertEquals(
      ClaimVerifier.verify(
        complete.bundle,
        Vector(neighbours(views(complete).head._2.neighborCommunities.size.toDouble).copy(
          evidenceIds = Vector(cev)
        ))
      ).head.status,
      Verified
    )
  }

  test("metric read errors keep their code: CORRUPT is never reported as NO_METRIC_RECORD") {
    val corrupt = Left(StorageError.Corrupt("metric record from another graph run"))
    val r = run(build(rules = Map(id("alice") -> corrupt)), carmenQ)
    val stage = "community-analyst-v1"
    assert(
      r.audit.issues.exists(i => i.stage == stage && i.code == "CORRUPT"),
      r.audit.issues.toString
    )
    assert(!r.audit.issues.exists(i => i.stage == stage && i.code == "NO_METRIC_RECORD"))
    assertEquals(views(r).head._2.unclassifiedCoauthorIds, Vector(id("alice")))
    // The researcher's own record is corrupt: every stage reports CORRUPT.
    val own = run(build(rules = Map(id("carmen") -> corrupt)), carmenQ)
    assert(own.audit.issues.filter(_.stage == stage).exists(_.code == "CORRUPT"))
    assert(!own.audit.issues.exists(i => i.stage == stage && i.code == "NO_METRIC_RECORD"))
    assert(own.audit.issues.exists(i =>
      i.stage == "collaboration-metrics-v1" && i.code == "CORRUPT"
    ))
  }

  test("every answer that uses community views carries the community-records gap note") {
    Vector(
      bridgeQ,
      carmenQ,
      "Which researchers bridge different communities in 2020-2026?"
    ).foreach {
      q =>
        val r = run(build(), q)
        assert(views(r).nonEmpty, q)
        assert(!r.answer.abstained, q)
        assert(
          r.answer.summary.contains("COMMUNITY_RECORDS_UNAVAILABLE"),
          s"$q: ${r.answer.summary}"
        )
    }
    // Even when many other issues compete for the note bound.
    val busy = run(build(WorkflowHarness.config("maxEdgeEvidenceFetches" -> "0")), bridgeQ)
    assert(busy.answer.summary.contains("COMMUNITY_RECORDS_UNAVAILABLE"))
    assert(busy.answer.summary.contains("COMMUNITY_VIEW_PARTIAL"))
  }
}
