package scholarchain.rag.workflow

import scholarchain.core.ids.MetricRecordId
import scholarchain.core.model.{CollaborationMetric, EvidenceType, QueryOperation}
import scholarchain.storage.common.StorageError

/** ResearcherResolverAgent and the deterministic graph stages over the fixture graph. */
class ResolverGraphSuite extends munit.FunSuite {
  import WorkflowWorld.*

  private val cfg = WorkflowHarness.config()
  private def run(q: String, b: WorkflowHarness.Built = WorkflowHarness.build()): WorkflowResult =
    b.workflow.run(WorkflowHarness.queryId(), q, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )

  private def resolver(dir: ResearcherDirectory = directory(), c: WorkflowConfig = cfg) =
    new ResearcherResolver(dir, shared.env.storage.graphReader(graph()), c)
  private def planOf(q: String) =
    new QueryPlanner(cfg).plan("qry-res-1", q).fold(r => fail(r.toString), identity).plan

  // ---- identity ----------------------------------------------------------------------------------

  test("two researchers named Wei Zhang never silently resolve to one; the answer abstains") {
    val rep = resolver().resolve(planOf("Who are the coauthors of Wei Zhang?"))
    val r = rep.resolutions.head
    assertEquals(r.status, scholarchain.core.model.IdentityOutcomeStatus.Ambiguous)
    assertEquals(r.chosen, None)
    assertEquals(rep.resolvedIds, Vector.empty)
    assertEquals(r.candidates.map(_.researcherId).toSet, Set(id("weiA"), id("weiB")))
    r.candidates.foreach { c =>
      assertEquals(c.status, IdentityFact.Candidate)
      assert(c.sourceIds.nonEmpty && c.affiliations.nonEmpty && c.confidence >= 0.95)
      assertEquals(c.erRunId, ErRunId)
    }
    assertEquals(
      r.candidates.find(_.researcherId == id("weiA")).get.coauthorIds,
      Vector(id("greta"))
    )
    val model = new EchoModel()
    val res = run("Who are the coauthors of Wei Zhang?", WorkflowHarness.build(model))
    assert(res.answer.abstained)
    assertEquals(res.answer.claims, Vector.empty)
    assert(res.answer.summary.contains(id("weiA")) && res.answer.summary.contains(id("weiB")))
    assert(res.answer.summary.contains("Network Science Institute"))
    assert(model.requests.isEmpty, "no model call for an unresolved identity")
    assertEquals(res.bundle.resolvedResearcherIds, Vector.empty)
    assert(res.bundle.graphEvidence.forall(_.evidenceType == EvidenceType.IdentityResolution))
  }

  test("context disambiguates: an institution or a resolved coauthor selects exactly one") {
    val byInst = resolver().resolve(
      planOf("Who are the coauthors of Wei Zhang at Database Systems Laboratory?")
    )
    assertEquals(byInst.resolutions.head.chosen, Some(id("weiB")))
    assert(byInst.resolutions.head.reason.contains("INSTITUTION_MATCH"))
    val byCoauthor = resolver().resolve(planOf("Has Wei Zhang coauthored with Greta Lindqvist?"))
    assertEquals(byCoauthor.resolvedIds, Vector(id("weiA"), id("greta")))
    assert(byCoauthor.resolutions.head.reason.contains("COAUTHOR_CONTEXT"))
  }

  test("low confidence, unknown names, a full candidate page and lookup errors abstain") {
    assertEquals(
      resolver().resolve(planOf("What does Lena Fischer work on?")).resolutions.head.status,
      scholarchain.core.model.IdentityOutcomeStatus.LowConfidence
    )
    assertEquals(
      resolver().resolve(planOf("Who are the coauthors of Nobody Atall?")).resolutions.head.status,
      scholarchain.core.model.IdentityOutcomeStatus.NotFound
    )
    val tight = WorkflowHarness.config("resolverCandidateLimit" -> "2")
    val full = resolver(c =
      tight
    ).resolve(planOf("Who are the coauthors of Wei Zhang at Network Science Institute?"))
    assertEquals(
      full.resolutions.head.status,
      scholarchain.core.model.IdentityOutcomeStatus.Ambiguous,
      "a full page may hide more"
    )
    val failing = new ResearcherDirectory {
      def candidatesByName(k: String, l: Int) = Left(StorageError.Throttled("slow down"))
      def candidateById(id: String) = Left(StorageError.Throttled("slow down"))
    }
    assertEquals(
      resolver(
        failing
      ).resolve(planOf("Who are the coauthors of Carmen Diaz?")).resolutions.head.status,
      scholarchain.core.model.IdentityOutcomeStatus.LookupFailed
    )
    val res = run("What does Lena Fischer work on?")
    assert(res.answer.abstained && res.answer.summary.contains("LOW_CONFIDENCE"))
  }

  test("a researcher ID in the question resolves only when entity resolution knows it") {
    val r = resolver().resolve(planOf(s"Who are the coauthors of ${id("weiB")}?"))
    assertEquals(r.resolvedIds, Vector(id("weiB")))
    val unknown = "sc-researcher:er-v1:" + "f" * 64
    assertEquals(
      resolver().resolve(planOf(s"Who are the coauthors of $unknown?")).resolutions.head.status,
      scholarchain.core.model.IdentityOutcomeStatus.NotFound
    )
  }

  // ---- graph stages ------------------------------------------------------------------------------

  private def facts(r: WorkflowResult): Vector[Fact] =
    EvidenceBuilder.facts(r.bundle).values.toVector

  test("metric evidence holds the exact stored values with metric version and graph run") {
    val r = run("How many distinct coauthors does Alice Marlowe have?")
    val alice = facts(r).collect { case m: MetricFact if m.researcherId == id("alice") => m }.head
    assertEquals(
      alice,
      MetricFact.of(metric("alice"), Some(communitySize("comm-quantum-2015-2026")), Vector.empty)
    )
    assertEquals(alice.communitySize, Some(communitySize("comm-quantum-2015-2026")))
    val item = r.bundle.graphEvidence.find(_.referenceId ==
      MetricRecordId.of(id("alice"), 2015, 2026, "researcher-metrics-v1").toOption.get).get
    assertEquals(item.provenance.runId, WorkflowHarness.binding.graphRunId)
    assertEquals(item.provenance.producerVersion, "researcher-metrics-v1")
    assert(item.sourceUri.startsWith("dynamodb:researcher-metric-cache/R#"))
  }

  test("rankings are the stored exact top-k: value descending, researcher ID ascending") {
    val r = run("Who are the top 5 researchers by distinct coauthors between 2015 and 2026?")
    val ranked = facts(r).collect { case m: MetricFact => m }
      .flatMap(m => m.rankOf(CollaborationMetric.DistinctCoauthorCount).map(_ -> m.researcherId))
      .sortBy(_._1).map(_._2)
    val expected = allMetrics.filter(m => m.windowStartYear == 2015)
      .sortBy(m => (-m.distinctCoauthorCount, m.researcherId))(
        Ordering.Tuple2(Ordering.Long, scholarchain.core.ids.IdOrdering)
      ).take(5).map(_.researcherId)
    assertEquals(ranked, expected)
    assertEquals(keyOf(ranked.head), "carmen")
  }

  test("a shortest path is backed hop by hop: edge weight, works, years and provenance") {
    val b = WorkflowHarness.build()
    val r = run("What is the shortest path between Bruno Okafor and Esther Nakamura?", b)
    val path = facts(r).collect { case p: PathFact => p }
    assertEquals(
      path.map(_.researcherPath.map(keyOf)),
      Vector(Vector("bruno", "alice", "carmen", "esther"))
    )
    assertEquals(path.head.hops, 3)
    assert(b.executor.seen.exists(_.templateId == "paths-depth-4-v1"))
    assert(
      b.executor.seen.filter(_.templateId.startsWith("paths-")).forall(_.parameters("limit").num ==
        3)
    )
    val edgesById = facts(r).collect { case e: EdgeFact => e.edgeId -> e }.toMap
    path.head.edgeIds.foreach { eid =>
      val e = edgesById(eid)
      val world = edges.find(_.edgeId == eid).get
      assertEquals(e.jointPublicationCount, world.jointPublicationCount)
      assertEquals(e.representativeWorkIds, world.representativeWorkIds)
    }
    val pubs = facts(r).collect { case p: PublicationFact => p }
    assert(pubs.exists(p =>
      p.workId == "openalex:W1001" &&
        p.title.contains("Fault tolerant surface code decoding with neural decoders") &&
        p.year.contains(2019)
    ))
    r.bundle.graphEvidence.filter(_.evidenceType == EvidenceType.GraphPath).foreach { e =>
      assertEquals(e.graphPath.map(_.size), Some(4))
      assertEquals(e.provenance.producer, "neptune.paths-depth-4-v1")
    }
  }

  test("depth and expansion bounds: no path within the depth is reported, a timeout is an issue") {
    val shallow = run("Shortest path between Bruno Okafor and Esther Nakamura within 2 hops")
    assert(shallow.audit.issues.exists(_.code == "NO_PATH_WITHIN_DEPTH"))
    assert(facts(shallow).collect { case p: PathFact => p }.isEmpty)
    val tight = WorkflowHarness.build(executor = graph(maxExpansions = 1))
    val r = run("What is the shortest path between Bruno Okafor and Esther Nakamura?", tight)
    assert(r.audit.issues.exists(_.code == "TIMEOUT"), r.audit.issues.toString)
    assert(facts(r).collect { case p: PathFact => p }.isEmpty)
    assert(r.answer.summary.contains("TIMEOUT"))
  }

  test("direct coauthors honour the plan limit and say when it was reached") {
    val b = WorkflowHarness.build()
    val r = run("Who are the top 2 coauthors of Carmen Diaz?", b)
    assertEquals(r.planned.get.plan.graphLimit, 2)
    assertEquals(facts(r).count(_.isInstanceOf[EdgeFact]), 2)
    assert(r.audit.issues.exists(_.code == "COAUTHOR_LIMIT_REACHED"))
    val direct = b.executor.seen.filter(r =>
      r.templateId == "direct-coauthors-v1" && r.parameters("researcherId").str == id("carmen")
    )
    assert(direct.exists(_.parameters("limit").num == 2), "the path finder used the plan limit")
    assert(direct.forall(_.parameters("limit").num <= 5), "only the plan limit or the context size")
  }

  test("community views separate same- and cross-community coauthors; bridges are not degree") {
    val r = run("Which communities does Carmen Diaz reach through her coauthors?")
    val v = facts(r).collect { case c: CommunityViewFact => c }.head
    assertEquals(v.communityId, Some("comm-databases-2015-2026"))
    assertEquals(v.crossCommunityCoauthorIds.map(keyOf).toSet, Set("alice", "esther"))
    assertEquals(v.sameCommunityCoauthorIds.map(keyOf).toSet, Set("dmitri", "weiB"))
    assertEquals(
      v.neighborCommunities.map(_.communityId).toSet,
      Set("comm-quantum-2015-2026", "comm-biology-2015-2026")
    )
    val bridges = run("Who are the top bridge researchers between 2015 and 2026?")
    assertEquals(bridges.planned.get.plan.operations, Vector(QueryOperation.BridgeRanking))
    val ms = facts(bridges).collect { case m: MetricFact => m }
    assert(ms.exists(_.rankOf(CollaborationMetric.BridgeScore).isDefined))
    assert(ms.exists(_.rankOf(CollaborationMetric.DistinctCoauthorCount).isDefined))
    val bridgeTop = ms.find(_.rankOf(CollaborationMetric.BridgeScore).contains(2)).get
    assert(
      bridgeTop.rankOf(CollaborationMetric.DistinctCoauthorCount).forall(_ != 2),
      "the second bridge is not the second by degree in this fixture"
    )
  }

  test("a window without stored metrics abstains without calling the model") {
    val model = new EchoModel()
    val r =
      run("Who had the most publications between 2010 and 2014?", WorkflowHarness.build(model))
    assert(r.answer.abstained)
    assert(r.audit.issues.exists(_.code == "NO_RANKING"))
    assert(model.requests.isEmpty)
    assert(r.answer.summary.contains("No deterministic graph evidence"))
  }
}
