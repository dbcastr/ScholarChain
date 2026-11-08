package scholarchain.adversarial.crossmodule

import scholarchain.adversarial.hadoop.Adv
import scholarchain.adversarial.support.{GraphWorld, RepoConfig}
import scholarchain.core.ids.{ContentHash, NameKey}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  AuthorMention, CandidateRef, IdentityOutcomeStatus, MatchCandidate, MatchEntityKind,
  MatchOutcome, Provenance, QueryOperation, QueryPlan, SourceSnapshot, SourceType, TimeWindow,
  WorkRecord
}
import scholarchain.er.input.ExportInputs
import scholarchain.er.policy.MatchPolicy
import scholarchain.er.resolve.{ResolutionResult, Resolver, ResolverSettings}
import scholarchain.rag.workflow.{
  GraphBinding, NameIndexDirectory, NameResolution, ResearcherResolver, WorkflowConfig
}
import scholarchain.storage.common.{Clock, Retrier, RetryPolicy, Sleeper}
import scholarchain.storage.dynamodb.{InMemoryDynamoStore, ResearcherNameIndex}
import scholarchain.storage.loaders.{
  NameIndexBounds, NameIndexInput, NameIndexLoadReport, ResearcherNameIndexLoader
}
import scholarchain.storage.rows.RowSource

/**
 * Phase 11 finding F2 across the three modules that carry an identity to an answer:
 *   1. entity resolution (`Resolver.run`, the policy built from the configuration's
 *      `entityResolution` section) over dblp records normalized by the real Hadoop normalizer;
 *   2. storage's name index (`ResearcherNameIndexLoader` over an in-memory DynamoDB store) loaded
 *      from the run's `researchers` and `assignments` records exactly as encoded by `core`;
 *   3. rag's `ResearcherResolver` through the production `NameIndexDirectory` adapter.
 *
 * "J. Smith" and "John Smith" on two papers that share one coauthor score inside the configured
 * band (between `rejectThreshold` 0.35 and `acceptThreshold` 0.93 of the contract example; no
 * adjudicator is configured): the link stays UNRESOLVED, so the two mentions stay two researchers
 * under two different name keys. Before the F2 repair each still carried confidence 1.0 and the
 * name resolved as if entity resolution had been sure. The name must now come back LOW_CONFIDENCE,
 * never RESOLVED. Control: the same two names with three shared coauthors are one ACCEPTED
 * researcher, and the name resolves to it.
 *
 * The ER accept threshold and rag's identity threshold are one configuration value
 * (`entityResolution.acceptThreshold` of the contract example), as deployed.
 */
class OpenLinkIdentityCrossModuleSuite extends munit.FunSuite {

  private val scholar = RepoConfig.services.scholarChain
  private val policy: MatchPolicy =
    MatchPolicy.fromConfig(scholar.entityResolution).fold(e => fail(e), identity)
  private val ErRun = "run-" + "f1" * 32
  private val W = TimeWindow(2015, 2026)

  private lazy val cfg: WorkflowConfig = WorkflowConfig.from(
    scholar,
    GraphBinding.of(
      "run-" + "a" * 64,
      RepoConfig.graphPolicyVersion,
      RepoConfig.metricVersion,
      Vector(SourceSnapshot(SourceType.Dblp, Adv.Snapshot))
    ).fold(e => fail(e), identity)
  ).fold(e => fail(e), identity)

  private object FixedClock extends Clock { def nowMillis(): Long = 1793000000000L }
  private val retrier = new Retrier(RetryPolicy.noRetry, FixedClock, Sleeper.blocking, () => 0.0)

  private def work(key: String, authors: Seq[String], title: String, year: Int): WorkRecord = {
    val ws = Adv.validWorks(Adv.dblp(Adv.article(key, authors, title, year.toString)))
    assertEquals(ws.size, 1, s"dblp record $key did not normalize: ${Adv.rejects(Adv.dblp(key))}")
    ws.head
  }

  private def ref(m: AuthorMention) =
    CandidateRef(m.mentionId, m.source, m.sourceRecordId, m.workId)

  private def candidate(x: AuthorMention, y: AuthorMention): MatchCandidate =
    MatchCandidate.create(
      MatchEntityKind.Researcher,
      ref(x),
      ref(y),
      Map("blocking.shared" -> 1.0),
      Vector("surname:smith"),
      "blocking-v1",
      "match-features-v1",
      Provenance.canonical(
        Vector(SourceSnapshot(SourceType.Dblp, Adv.Snapshot)),
        Vector(x.sourceRecordId, y.sourceRecordId),
        Adv.RunId,
        "hadoop.candidates",
        "candidates-v1",
        None
      )
    ).fold(e => fail(e), identity)

  private def resolveEr(works: Vector[WorkRecord], smiths: (AuthorMention, AuthorMention))
      : ResolutionResult =
    Resolver.run(
      ExportInputs(
        Adv.RunId,
        Vector(candidate(smiths._1, smiths._2)),
        works.flatMap(_.authors),
        works,
        Vector.empty,
        Vector.empty,
        Vector.empty,
        Map.empty
      ),
      ResolverSettings(policy, ErRun, "2026-11-07T00:00:00Z", None)
    )

  /** Loads the ER run into storage's name index and returns rag's directory over it. */
  private def loadIndex(r: ResolutionResult): (NameIndexLoadReport, NameIndexDirectory) = {
    def rows(name: String, json: Vector[String]) =
      RowSource.fromValues(name, json.map(ujson.read(_)))
    val researchers =
      r.researchers.map(x => CoreJson.encode(x).fold(e => fail(e.toString), identity))
    val assignments =
      r.assignments.map(x => CoreJson.encode(x).fold(e => fail(e.toString), identity))
    val store = new InMemoryDynamoStore
    val report = new ResearcherNameIndexLoader(store, retrier)
      .load(
        NameIndexInput(
          scholar.entityResolution.policyVersion,
          ErRun,
          rows("researchers", researchers),
          rows("assignments", assignments),
          s"s3://dummy-curated/er/run=$ErRun/researchers/",
          None
        ),
        NameIndexBounds.of(50, 1000).fold(e => fail(e), identity)
      )
      .fold(e => fail(e.toString), identity)
    val index = ResearcherNameIndex
      .fromConfig(store, retrier, scholar.entityResolution, ErRun)
      .fold(e => fail(e.toString), identity)
    (report, NameIndexDirectory.of(index, cfg).fold(e => fail(e), identity))
  }

  private def plan(name: String): QueryPlan =
    QueryPlan(
      QueryPlan.SchemaVersion,
      "qry-adv-f2-1",
      "query-planner-v1",
      ContentHash.ofText(s"who is $name"),
      None,
      None,
      Vector(QueryOperation.DirectCoauthors),
      Some(W),
      Vector(name),
      Vector.empty,
      Vector.empty,
      Vector.empty,
      Vector.empty,
      None,
      50,
      10,
      3
    )

  private lazy val graph =
    GraphWorld.reader(GraphWorld.plan(Vector.empty, Vector.empty, Vector.empty).toOption.get)

  private def lookup(dir: NameIndexDirectory, name: String): NameResolution =
    new ResearcherResolver(dir, graph, cfg).resolve(plan(name)).resolutions.head

  test("premise: the ER accept threshold and rag's identity threshold are one configured value") {
    assertEquals(cfg.identityAcceptThreshold, policy.thresholds.accept)
    assertEquals(cfg.erPolicyVersion, policy.version)
  }

  test("open link: J. Smith vs John Smith is UNRESOLVED, and the name is LOW_CONFIDENCE in rag") {
    val wx = work("journals/adv/F2x", Seq("J. Smith", "Ann Lee"), "Sparse spectra.", 2016)
    val wy = work("journals/adv/F2y", Seq("John Smith", "Ann Lee"), "Dense flows.", 2019)
    val (x, y) = (wx.authors.head, wy.authors.head)
    val r = resolveEr(Vector(wx, wy), (x, y))

    // Entity resolution: the link stays open and the two mentions are two researchers.
    assertEquals(r.pairDecisions.map(_.outcome), Vector(MatchOutcome.Unresolved))
    val p = r.pairDecisions.head.score.get
    assert(p >= policy.thresholds.reject && p < policy.thresholds.accept, s"score $p")
    val ax = r.assignments.find(_.sourceId == x.mentionId).get
    val ay = r.assignments.find(_.sourceId == y.mentionId).get
    assertNotEquals(ax.targetId, ay.targetId)
    Vector(ax, ay).foreach { a =>
      assertEquals(a.decision, MatchOutcome.Accepted, "the mention stays in the graph")
      assert(a.confidence < policy.thresholds.accept, s"${a.sourceId}: ${a.confidence}")
      // Two singletons disagree with an open link of score p: confidence 1 - p.
      assertEqualsDouble(a.confidence, 1.0 - p, 1e-12, a.sourceId)
    }

    // Storage: both researchers are indexed (their assignments are ACCEPTED) with the capped
    // confidence; nothing is rejected.
    val (report, dir) = loadIndex(r)
    assertEquals(report.rejects, Vector.empty)
    val johnKey = NameKey.of("John Smith").get
    val stored = dir.candidatesByName(johnKey, 10).fold(e => fail(e.toString), identity)
    assertEquals(stored.candidates.map(_.researcherId), Vector(ay.targetId))
    assertEqualsDouble(stored.candidates.head.confidence, ay.confidence, 0.0)

    // rag: a unique name whose only candidate is below the threshold is LOW_CONFIDENCE.
    Vector("John Smith" -> ay, "J. Smith" -> ax).foreach { case (name, a) =>
      val res = lookup(dir, name)
      assertEquals(res.status, IdentityOutcomeStatus.LowConfidence, s"$name: ${res.reason}")
      assertEquals(res.chosen, None, name)
      assertEquals(res.candidates.map(_.researcherId), Vector(a.targetId), name)
    }
  }

  test("contrast: the same open-link run at the pre-F2 confidence 1.0 would RESOLVE the name") {
    // The UNRESOLVED run of the test above, with every assignment confidence put back to 1.0 (what
    // entity resolution wrote before F2). Storage and rag then resolve "John Smith" as if entity
    // resolution had been sure: the LOW_CONFIDENCE above comes from the capped confidence that
    // travels through the name index, not from the name or the fixtures.
    val wx = work("journals/adv/F2x", Seq("J. Smith", "Ann Lee"), "Sparse spectra.", 2016)
    val wy = work("journals/adv/F2y", Seq("John Smith", "Ann Lee"), "Dense flows.", 2019)
    val (x, y) = (wx.authors.head, wy.authors.head)
    val r = resolveEr(Vector(wx, wy), (x, y))
    assertEquals(r.pairDecisions.map(_.outcome), Vector(MatchOutcome.Unresolved))
    val preF2 = r.copy(assignments = r.assignments.map(_.copy(confidence = 1.0)))
    val (_, dir) = loadIndex(preF2)
    val res = lookup(dir, "John Smith")
    assertEquals(res.status, IdentityOutcomeStatus.Resolved, res.reason)
  }

  test("control: the same names with three shared coauthors are ACCEPTED and the name RESOLVES") {
    val team = Seq("Ann Lee", "Bob Stone", "Cara Diaz")
    val wx = work("journals/adv/F2a", "J. Smith" +: team, "Graph analytics one.", 2016)
    val wy = work("journals/adv/F2b", "John Smith" +: team, "Graph analytics two.", 2019)
    val (x, y) = (wx.authors.head, wy.authors.head)
    val r = resolveEr(Vector(wx, wy), (x, y))

    assertEquals(r.pairDecisions.map(_.outcome), Vector(MatchOutcome.Accepted))
    val ax = r.assignments.find(_.sourceId == x.mentionId).get
    val ay = r.assignments.find(_.sourceId == y.mentionId).get
    assertEquals(ax.targetId, ay.targetId, "one researcher")
    assert(ax.confidence >= policy.thresholds.accept, ax.confidence.toString)

    val (report, dir) = loadIndex(r)
    assertEquals(report.rejects, Vector.empty)
    val res = lookup(dir, "John Smith")
    assertEquals(res.status, IdentityOutcomeStatus.Resolved, res.reason)
    assertEquals(res.chosen, Some(ax.targetId))
  }
}
