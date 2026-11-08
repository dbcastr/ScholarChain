package scholarchain.rag.workflow

import scholarchain.core.ids.{ContentHash, IdOrdering, NameKey, ResearcherId}
import scholarchain.core.model.{IdentityOutcomeStatus, Provenance}
import scholarchain.rag.HashedBagOfWords
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  InMemoryResearcherNameIndex, ResearcherAffiliation, ResearcherNameCandidate, ResearcherNameIndex
}

/**
 * The ResearcherDirectory seam over storage's ResearcherNameIndex: the production adapter
 * [[NameIndexDirectory]] (here over storage's in-memory index, and once over the DynamoDB index of
 * the storage fakes), the candidate mapping (ORCID and OpenAlex IDs merged into source IDs,
 * optional affiliation names, truncation), the full-page rule, names without a key, the ER policy
 * binding, and lookup failures.
 */
class NameIndexDirectorySuite extends munit.FunSuite {
  import WorkflowWorld.*

  private val cfg = WorkflowHarness.config()
  private val Orcid = "0000-0002-1825-0097"
  private val OrcidResearcher: String = ResearcherId.fromOrcid(Orcid).get
  private val anaMentions =
    IdOrdering.canonicalSet(Vector("mention:dblp:conf/fixture/ana#1", "mention:dblp:conf/x/ana#2"))

  /** An ORCID-anchored researcher with truncated lists and one unnamed institution. */
  private val ana: ResearcherNameCandidate = ResearcherNameCandidate(
    ResearcherNameCandidate.SchemaVersion,
    OrcidResearcher,
    "Ana Lima",
    NameKey.of("Ana Lima").toVector,
    anaMentions,
    4L,
    Some(Orcid),
    Vector("openalex:A1", "openalex:A2"),
    3,
    Vector(
      ResearcherAffiliation("openalex:I201", Some("Quantum Systems Institute")),
      ResearcherAffiliation("openalex:I299", None)
    ),
    2,
    Some(scholarchain.rag.RagFixtures.GraphRunId),
    0.97,
    scholarchain.rag.RagFixtures.ErPolicy,
    ErRunId,
    ErUri,
    Provenance.canonical(
      scholarchain.rag.RagFixtures.Sources,
      Vector(OrcidResearcher),
      ErRunId,
      "entity-resolution.resolve",
      scholarchain.rag.RagFixtures.ErPolicy,
      Some(ContentHash.ofText("canonical-researcher:ana"))
    )
  )

  private lazy val index: InMemoryResearcherNameIndex =
    InMemoryResearcherNameIndex(candidates :+ ana, scholarchain.rag.RagFixtures.ErPolicy, ErRunId)
      .fold(e => fail(e.toString), identity)

  private def planOf(q: String) =
    new QueryPlanner(cfg).plan("qry-names-1", q).fold(r => fail(r.toString), identity).plan
  private def resolver(dir: ResearcherDirectory, c: WorkflowConfig = cfg) =
    new ResearcherResolver(dir, shared.env.storage.graphReader(graph()), c)

  test("storage candidates become resolver candidates: ORCID and OpenAlex IDs are source IDs") {
    val d = directory(index)
    val got =
      d.candidatesByName(NameKey.of("Ana Lima").get, 5).fold(e => fail(e.toString), identity)
    assertEquals(got.candidates.map(_.researcherId), Vector(OrcidResearcher))
    assertEquals((got.markers, got.mayResolve), (Vector.empty, true))
    val c = got.candidates.head
    assertEquals(
      c.sourceIds,
      IdOrdering.canonicalSet(anaMentions ++ Vector(OrcidResearcher, "openalex:A1", "openalex:A2"))
    )
    assert(c.sourceIds.contains(s"orcid:$Orcid"))
    assert(c.sourceIdsTruncated, "4 mentions and 3 OpenAlex IDs exist, fewer are listed")
    assertEquals(
      c.affiliations,
      Vector(
        AffiliationRef("openalex:I201", Some("Quantum Systems Institute")),
        AffiliationRef("openalex:I299", None)
      )
    )
    assertEquals(c.affiliations.map(_.label), Vector("Quantum Systems Institute", "openalex:I299"))
    assertEquals(
      (c.confidence, c.erPolicyVersion, c.erRunId, c.sourceUri),
      (0.97, scholarchain.rag.RagFixtures.ErPolicy, ErRunId, ErUri)
    )
    assertEquals(c.provenance, ana.provenance)

    val carmen = d.candidateById(id("carmen")).fold(e => fail(e.toString), identity).get
    assert(!carmen.sourceIdsTruncated)
    assert(carmen.sourceIds.contains("openalex:A-carmen"))
    assertEquals(carmen.affiliations.map(_.name), Vector(institutionNames.get("openalex:I202")))

    // The identity evidence carries what disambiguation used, never an invented name.
    val rep = resolver(d).resolve(planOf("Who are the coauthors of Ana Lima?"))
    assertEquals(rep.resolvedIds, Vector(OrcidResearcher))
    val fact = rep.resolutions.head.candidates.head
    assert(fact.sourceIds.contains(OrcidResearcher) && fact.sourceIdsTruncated)
    assert(fact.affiliations.contains(AffiliationRef("openalex:I299", None)))
  }

  test("an institution without a name is shown by its ID and cannot match an institution name") {
    val r = WorkflowHarness.build().workflow.run(
      WorkflowHarness.queryId(),
      "What does Lena Fischer work on?",
      WorkflowHarness.Principal
    )
      .fold(e => fail(e.toString), identity)
    assert(r.answer.abstained && r.answer.summary.contains("LOW_CONFIDENCE"))
    assert(r.answer.summary.contains("openalex:I203"), r.answer.summary)
    assert(!r.answer.summary.contains(institutionNames("openalex:I203")))
  }

  test("exactly `limit` candidates means possibly more: a full page never resolves") {
    val one = WorkflowHarness.config("resolverCandidateLimit" -> "1")
    val full = resolver(directory(index, one), one)
      .resolve(planOf("Who are the coauthors of Carmen Diaz?")).resolutions.head
    assertEquals(full.status, IdentityOutcomeStatus.Ambiguous)
    assertEquals(full.chosen, None)
    assert(full.reason.contains("candidate page is full"), full.reason)
    assert(full.candidates.forall(_.reasons.contains("CANDIDATE_LIMIT_REACHED")))
    val wf = WorkflowHarness.build(cfg = one)
    val res = wf.workflow.run(
      WorkflowHarness.queryId(),
      "Who are the coauthors of Carmen Diaz?",
      WorkflowHarness.Principal
    )
      .fold(e => fail(e.toString), identity)
    assert(res.answer.abstained)
    assertEquals(wf.directory.calls.toVector.map(_._2).distinct, Vector(1))

    val two = WorkflowHarness.config("resolverCandidateLimit" -> "2")
    val ok = resolver(directory(index, two), two)
      .resolve(planOf("Who are the coauthors of Carmen Diaz?")).resolutions.head
    assertEquals(ok.status, IdentityOutcomeStatus.Resolved)
    assertEquals(ok.chosen, Some(id("carmen")))
  }

  test("a name without a name-key-v1 key is unresolved and is never looked up") {
    assertEquals(NameKey.of("-- ' --"), None)
    val rec = new RecordingNameIndex(index)
    val plan =
      planOf("Who are the coauthors of Carmen Diaz?").copy(researcherNames = Vector("-- ' --"))
    val r = resolver(directory(rec)).resolve(plan).resolutions.head
    assertEquals(r.status, IdentityOutcomeStatus.NotFound)
    assert(r.reason.contains("name-key-v1"))
    assertEquals(rec.calls.toVector, Vector.empty)
  }

  test("the index must be of the configured ER policy; lookup failures never resolve") {
    val otherPolicy = InMemoryResearcherNameIndex(Vector.empty, "er-v2", ErRunId)
      .fold(e => fail(e.toString), identity)
    assert(NameIndexDirectory.of(otherPolicy, cfg).left.exists(_.contains("er-v2")))
    val failing = new ResearcherNameIndex {
      def erPolicyVersion = scholarchain.rag.RagFixtures.ErPolicy
      def erRunId = ErRunId
      def candidatesByName(k: String, l: Int) = Left(StorageError.Throttled("slow\ndown"))
      def candidateById(i: String) = Left(StorageError.AccessDenied("no GetItem"))
    }
    val rep = resolver(directory(failing))
      .resolve(planOf(s"Has Carmen Diaz coauthored with ${id("dmitri")}?"))
    assertEquals(
      rep.resolutions.map(_.status).toSet,
      Set[IdentityOutcomeStatus](IdentityOutcomeStatus.LookupFailed)
    )
    assertEquals(rep.resolvedIds, Vector.empty)
  }

  test("production composition: the DynamoDB name index of an ER run, through the adapter") {
    val storage = shared.env.storage
    val model = new EchoModel()
    val wf = CollaborationWorkflow.forErRun(
      cfg,
      storage,
      graph(),
      ErRunId,
      HashedBagOfWords.query(256),
      model,
      new ManualWorkflowClock()
    ).fold(e => fail(e), identity)
    val qid = WorkflowHarness.queryId()
    val r =
      wf.run(qid, "Who are the coauthors of Carmen Diaz?", WorkflowHarness.Principal).fold(
        e => fail(e.toString),
        identity
      )
    // No index was loaded into the DynamoDB fake for this ER run: the name is not found.
    assertEquals(r.resolution.resolutions.map(_.status), Vector(IdentityOutcomeStatus.NotFound))
    assert(r.answer.abstained && model.requests.isEmpty)
    assertEquals(storage.queryAudits.get(qid).toOption.flatten, Some(r.audit))
    assert(
      CollaborationWorkflow.forErRun(
        cfg,
        storage,
        graph(),
        "run-bad",
        HashedBagOfWords.query(256),
        model,
        new ManualWorkflowClock()
      ).left.exists(_.contains("researcher name index"))
    )
  }
}
