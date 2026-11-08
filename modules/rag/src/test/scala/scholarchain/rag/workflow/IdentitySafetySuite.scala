package scholarchain.rag.workflow

import scholarchain.core.ids.{CoauthorEdgeId, ContentHash, NameKey}
import scholarchain.core.model.{EvidenceType, IdentityOutcomeStatus, Provenance, VerificationStatus}
import scholarchain.rag.RagFixtures
import scholarchain.storage.common.{RejectCode, StorageError}
import scholarchain.storage.dynamodb.{
  InMemoryResearcherNameIndex, ResearcherNameIndex, ResearcherNameLookup, ResearcherNameMarker
}
import scholarchain.storage.neptune.{CypherExecutor, CypherRequest}

/**
 * Identity safety after review (findings 1, 2 and 3): storage's name-index markers make a name
 * AMBIGUOUS end to end, coauthor-context narrowing is a per-pair edge check that never resolves on
 * a failed or truncated read, and person references the title-case rule misses are read
 * case-insensitively or make the workflow abstain, so no identity is ever chosen by vectors.
 */
class IdentitySafetySuite extends munit.FunSuite {
  import WorkflowWorld.*

  private val WeiKey = NameKey.of("Wei Zhang").get

  /** The mixed homonym: weiA is excluded (one CONFLICT assignment), weiB fully accepted. */
  private val weiAMarker: ResearcherNameMarker =
    ResearcherNameMarker.forCandidate(
      candidates.find(_.researcherId == id("weiA")).get,
      WeiKey,
      RejectCode.NotAccepted
    )

  /** A refused researcher row with a readable name but no valid researcher ID. */
  private val rowMarker: ResearcherNameMarker = {
    val markerId = ResearcherNameMarker.rowMarkerId(ContentHash.ofText("malformed wei zhang row"))
    ResearcherNameMarker(
      ResearcherNameMarker.SchemaVersion,
      WeiKey,
      markerId,
      None,
      RejectCode.MalformedRow,
      scholarchain.rag.RagFixtures.ErPolicy,
      ErRunId,
      ErUri,
      Provenance.canonical(
        RagFixtures.Sources,
        Vector(markerId),
        ErRunId,
        "storage.researcher-name-index",
        "researcher-name-index-v1",
        Some(ContentHash.ofText("malformed wei zhang row"))
      )
    )
  }

  private def indexWith(
      markers: Vector[ResearcherNameMarker],
      drop: Set[String]
  ): InMemoryResearcherNameIndex =
    InMemoryResearcherNameIndex(
      candidates.filterNot(c => drop.contains(c.researcherId)),
      scholarchain.rag.RagFixtures.ErPolicy,
      ErRunId,
      markers
    ).fold(e => fail(e.toString), identity)

  private lazy val mixed = indexWith(Vector(weiAMarker), drop = Set(id("weiA")))

  private def run(b: WorkflowHarness.Built, q: String): WorkflowResult =
    b.workflow.run(WorkflowHarness.queryId(), q, WorkflowHarness.Principal).fold(
      e => fail(e.toString),
      identity
    )

  // ---- finding 1: markers ------------------------------------------------------------------------

  test("mixed homonym: A contested, B fully accepted; the name is AMBIGUOUS end to end") {
    // Precondition: without its marker, the index would hold only weiB under the name.
    val bare = indexWith(Vector.empty, drop = Set(id("weiA")))
    val alone = new ResearcherResolver(
      directory(bare),
      shared.env.storage.graphReader(graph()),
      WorkflowHarness.config()
    ).resolve(
      new QueryPlanner(WorkflowHarness.config()).plan(
        "qry-mix-0",
        "Who are the coauthors of Wei Zhang?"
      )
        .toOption.get.plan
    )
    assertEquals(alone.resolvedIds, Vector(id("weiB")), "the failure the marker prevents")

    val model = new EchoModel()
    val b = WorkflowHarness.build(model, index = mixed)
    Vector(
      "Who are the coauthors of Wei Zhang?",
      "Who are the coauthors of Wei Zhang at Database Systems Laboratory?",
      "Has Wei Zhang coauthored with Carmen Diaz?"
    ).foreach { q =>
      val r = run(b, q)
      val wei = r.resolution.resolutions.find(_.query == "Wei Zhang").get
      assertEquals(wei.status, IdentityOutcomeStatus.Ambiguous, q)
      assertEquals(wei.chosen, None, q)
      assert(wei.reason.contains("NOT_ACCEPTED"), wei.reason)
      assert(r.answer.abstained, q)
      assertEquals(r.answer.claims, Vector.empty)
      assert(r.answer.summary.contains(id("weiA")) && r.answer.summary.contains("NOT_ACCEPTED"))
      assert(!r.bundle.resolvedResearcherIds.contains(id("weiB")), q)
      // The marker is identity evidence: the ID it has and its reason, nothing invented.
      val markers = EvidenceBuilder.facts(r.bundle).values.collect { case m: NameMarkerFact => m }
      assertEquals(
        markers.toVector.map(m => (m.researcherId, m.reason, m.status)),
        Vector((Some(id("weiA")), RejectCode.NotAccepted, NameMarkerFact.NotResolvable))
      )
      val item = r.bundle.graphEvidence.find(_.text.exists(_.contains(NameMarkerFact.Kind))).get
      assertEquals(item.evidenceType, EvidenceType.IdentityResolution)
      assertEquals(item.researcherIds, Vector(id("weiA")))
      assertEquals(item.provenance.runId, ErRunId)
      assertEquals(
        ujson.read(item.text.get).obj.keySet.toSet - "$type",
        Set(
          "fact",
          "queryName",
          "nameKey",
          "markerId",
          "researcherId",
          "reason",
          "status",
          "erPolicyVersion",
          "erRunId"
        ),
        "no display name, confidence, source IDs or affiliations for a marker"
      )
      assertEquals(r.audit.resolvedResearcherIds.contains(id("weiB")), false)
    }
    assert(model.requests.isEmpty, "no model call for a contested name")
  }

  test("a row marker without a researcher ID, and markers alone, keep the name unresolvable") {
    val r = run(
      WorkflowHarness.build(index = indexWith(Vector(rowMarker), drop = Set(id("weiA")))),
      "Who are the coauthors of Wei Zhang?"
    )
    val wei = r.resolution.resolutions.head
    assertEquals(wei.status, IdentityOutcomeStatus.Ambiguous)
    assert(r.answer.summary.contains(rowMarker.markerId), r.answer.summary)
    val item = r.bundle.graphEvidence.find(_.text.exists(_.contains(NameMarkerFact.Kind))).get
    assertEquals(item.researcherIds, Vector.empty, "no researcher ID is invented for a row marker")
    val onlyMarkers = run(
      WorkflowHarness.build(index =
        indexWith(Vector(weiAMarker), drop = Set(id("weiA"), id("weiB")))
      ),
      "Who are the coauthors of Wei Zhang?"
    )
    assertEquals(onlyMarkers.resolution.resolutions.head.status, IdentityOutcomeStatus.Ambiguous)
    assert(onlyMarkers.answer.abstained)
  }

  test("the adapter passes markers through, and only mayResolve lookups can resolve") {
    val d = directory(mixed)
    val l = d.candidatesByName(WeiKey, 5).fold(e => fail(e.toString), identity)
    assertEquals(l.candidates.map(_.researcherId), Vector(id("weiB")))
    assertEquals(l.markers, Vector(weiAMarker))
    assert(l.contested && !l.mayResolve && !l.possiblyMore)
    // Markers count toward the page: one candidate and one marker fill a page of two.
    assert(d.candidatesByName(WeiKey, 2).toOption.get.possiblyMore)
    // An index answering for another key or limit is refused, never used.
    val wrong = new ResearcherNameIndex {
      def erPolicyVersion = scholarchain.rag.RagFixtures.ErPolicy
      def erRunId = ErRunId
      def candidatesByName(k: String, limit: Int) =
        Right(ResearcherNameLookup("carmen diaz", limit, Vector.empty, Vector.empty))
      def candidateById(i: String) = Right(None)
    }
    assert(directory(wrong).candidatesByName(WeiKey, 5).left.exists(_.code == "CORRUPT"))
    val r = run(WorkflowHarness.build(index = wrong), "Who are the coauthors of Wei Zhang?")
    assertEquals(r.resolution.resolutions.head.status, IdentityOutcomeStatus.LookupFailed)
  }

  // ---- finding 2: coauthor-context narrowing ----------------------------------------------------

  /** Fails or rewrites selected graph requests, forwards the rest. */
  private final class Rigged(
      inner: CypherExecutor,
      rule: CypherRequest => Option[Either[StorageError, Vector[ujson.Obj]]]
  ) extends CypherExecutor {
    val seen = scala.collection.mutable.ArrayBuffer.empty[CypherRequest]
    def run(r: CypherRequest): Either[StorageError, Vector[ujson.Obj]] = synchronized {
      seen += r; rule(r).getOrElse(inner.run(r))
    }
  }

  private def edgeOf(a: String, b: String): String =
    CoauthorEdgeId.of(
      id(a),
      id(b),
      Main.startYear,
      Main.endYear,
      RagFixtures.GraphPolicy
    ).toOption.get

  private val coauthorQuestion = "Has Wei Zhang coauthored with Greta Lindqvist?"

  test("narrowing checks the pair edge by ID; a failed check never resolves (LOOKUP_FAILED)") {
    // Healthy: weiA and Greta share an edge, weiB does not; checked pair by pair.
    val ok = new Rigged(graph(), _ => None)
    val good = run(WorkflowHarness.build(executor = ok), coauthorQuestion)
    assertEquals(good.resolution.resolvedIds, Vector(id("weiA"), id("greta")))
    val pairChecks = ok.seen.filter(_.templateId == "coauthor-edge-by-id-v1")
      .map(_.parameters("edgeId").str).toSet
    assert(
      Set(edgeOf("weiA", "greta"), edgeOf("weiB", "greta")).subsetOf(pairChecks),
      pairChecks.toString
    )
    // Candidate A's pair check fails: B is NOT chosen by elimination.
    Vector[StorageError](
      StorageError.Throttled("rate exceeded"),
      StorageError.Timeout("query timeout"),
      StorageError.Corrupt("bad row")
    ).foreach { err =>
      val failing = new Rigged(
        graph(),
        r =>
          if (
            r.templateId == "coauthor-edge-by-id-v1" &&
            r.parameters("edgeId").str == edgeOf("weiA", "greta")
          ) Some(Left(err))
          else None
      )
      val model = new EchoModel()
      val r = run(WorkflowHarness.build(model, executor = failing), coauthorQuestion)
      val wei = r.resolution.resolutions.find(_.query == "Wei Zhang").get
      assertEquals(wei.status, IdentityOutcomeStatus.LookupFailed, err.toString)
      assertEquals(wei.chosen, None)
      assert(wei.reason.contains(err.code), wei.reason)
      assert(wei.candidates.forall(_.reasons.contains("COAUTHOR_CHECK_FAILED")))
      assert(r.answer.abstained && model.requests.isEmpty)
    }
  }

  test("narrowing does not depend on a bounded coauthor list (truncated or failed lists)") {
    // Every direct-coauthor list comes back empty (as if truncated before Greta): the pair check
    // still finds the edge, so the decision is right and the display context says it is missing.
    val truncated = new Rigged(
      graph(),
      r => if (r.templateId == "direct-coauthors-v1") Some(Right(Vector.empty)) else None
    )
    val res = new ResearcherResolver(
      directory(),
      shared.env.storage.graphReader(truncated),
      WorkflowHarness.config()
    ).resolve(new QueryPlanner(WorkflowHarness.config()).plan("qry-trunc", coauthorQuestion)
      .toOption.get.plan)
    assertEquals(res.resolvedIds, Vector(id("weiA"), id("greta")))
    // A failed display read is recorded as unavailable, never as "no coauthors".
    val failingLists = new Rigged(
      graph(),
      r =>
        if (r.templateId == "direct-coauthors-v1") Some(Left(StorageError.Throttled("slow")))
        else None
    )
    val rep = new ResearcherResolver(
      directory(),
      shared.env.storage.graphReader(failingLists),
      WorkflowHarness.config()
    ).resolve(new QueryPlanner(WorkflowHarness.config()).plan("qry-trunc-2", coauthorQuestion)
      .toOption.get.plan)
    assertEquals(rep.resolvedIds, Vector(id("weiA"), id("greta")))
    assert(rep.resolutions.flatMap(_.candidates).forall(_.reasons.contains(
      "COAUTHOR_CONTEXT_UNAVAILABLE"
    )))
    // A full display page is flagged as truncated.
    val one = WorkflowHarness.config("coauthorContextSize" -> "1")
    val small = new ResearcherResolver(directory(), shared.env.storage.graphReader(graph()), one)
      .resolve(new QueryPlanner(one).plan("qry-trunc-3", "Who are the coauthors of Carmen Diaz?")
        .toOption.get.plan)
    assert(small.resolutions.head.candidates.head.reasons.contains("COAUTHOR_CONTEXT_TRUNCATED"))
  }

  // ---- finding 3: names the title-case rule misses ---------------------------------------------

  private val cfg = WorkflowHarness.config()
  private def planned(q: String): PlannedQuery =
    new QueryPlanner(cfg).plan("qry-names-x", q).fold(r => fail(r.toString), identity)

  test("lowercase and uppercase names after a person cue are read case-insensitively") {
    assertEquals(
      planned("Who are the coauthors of wei zhang?").plan.researcherNames,
      Vector("wei zhang")
    )
    assertEquals(
      planned("WHO ARE THE COAUTHORS OF WEI ZHANG?").plan.researcherNames,
      Vector("WEI ZHANG")
    )
    assertEquals(planned("show wei zhang's coauthors").plan.researcherNames, Vector("wei zhang"))
    assertEquals(
      planned("has alice marlowe coauthored with bruno okafor?").plan.researcherNames.toSet,
      Set("alice marlowe", "bruno okafor")
    )
    assertEquals(
      planned("what is the shortest path between bruno okafor and esther nakamura?")
        .plan.researcherNames,
      Vector("bruno okafor", "esther nakamura")
    )
    // Title-case names are not read twice.
    assertEquals(
      planned(
        "Who are the coauthors of Wei Zhang at Network Science Institute?"
      ).plan.researcherNames,
      Vector("Wei Zhang")
    )
    val model = new EchoModel()
    val b = WorkflowHarness.build(model)
    Vector("Who are the coauthors of wei zhang?", "WHO ARE THE COAUTHORS OF WEI ZHANG?").foreach {
      q =>
        val r = run(b, q)
        assertEquals(
          r.resolution.resolutions.map(_.status),
          Vector(IdentityOutcomeStatus.Ambiguous),
          q
        )
        assert(r.answer.abstained)
    }
    assert(model.requests.isEmpty)
    val lower = run(WorkflowHarness.build(), "who are the coauthors of carmen diaz?")
    assertEquals(lower.resolution.resolvedIds, Vector(id("carmen")))
    assert(!lower.answer.abstained)
  }

  test("a single-word or missing name after a person cue abstains before any lookup") {
    Vector(
      "Who are the coauthors of Zhang?" -> "Zhang",
      "what does zhang work on?" -> "zhang",
      "Has Carmen Diaz coauthored with zhang?" -> "zhang",
      "Who are the coauthors of ...?" -> "(no name after the person cue)"
    ).foreach { case (q, ref) =>
      assertEquals(planned(q).unparsedNames, Vector(ref), q)
      val model = new EchoModel()
      val b = WorkflowHarness.build(model)
      val r = run(b, q)
      assert(r.answer.abstained, q)
      assert(r.answer.summary.contains("could not read"), r.answer.summary)
      assert(r.audit.issues.exists(_.code == "UNPARSED_RESEARCHER_NAME"))
      assertEquals(b.directory.calls.toVector, Vector.empty, "no name lookup")
      assertEquals(b.executor.seen.toVector, Vector.empty, "no graph read")
      assertEquals(r.bundle.semanticContext, Vector.empty, "no vector query")
      assert(model.requests.isEmpty)
      assert(r.planned.isDefined && r.writes.plan.isDefined, "the plan is still audited")
    }
    // Questions without a person reference are not flagged.
    Vector(
      "Who has collaborated with the most researchers?",
      "Who has the most distinct coauthors between 2015 and 2026?",
      "Which researchers bridge different communities in 2020-2026?",
      "Who works on query optimization?",
      "Describe the research of Network Science Institute"
    ).foreach(q => assertEquals(planned(q).unparsedNames, Vector.empty, q))
  }

  test("N3: research of, work of, about, known for and tell me about are person cues") {
    // The reviewer's input: abstains before any lookup, graph read, vector query or model call.
    val model = new EchoModel()
    val b = WorkflowHarness.build(model)
    val r = run(b, "Describe the research of zhang")
    assertEquals(r.planned.get.unparsedNames, Vector("zhang"))
    assert(r.answer.abstained)
    assert(r.audit.issues.exists(_.code == "UNPARSED_RESEARCHER_NAME"))
    assertEquals(b.directory.calls.toVector, Vector.empty, "no name lookup")
    assertEquals(b.executor.seen.toVector, Vector.empty, "no graph read")
    assertEquals(r.bundle.semanticContext, Vector.empty, "no vector query")
    assert(model.requests.isEmpty, "no model call")
    // Single words abstain; full names are read and resolved (case-insensitively).
    Vector(
      "describe the RESEARCH OF ZHANG" -> "ZHANG",
      "Summarize the work of zhang." -> "zhang",
      "Tell me about zhang" -> "zhang",
      "tell me more about Zhang?" -> "Zhang",
      "What about zhang?" -> "zhang",
      "Which papers are about zhang?" -> "zhang",
      "What is zhang known for?" -> "zhang",
      "is Zhang known for databases?" -> "Zhang"
    ).foreach { case (q, ref) => assertEquals(planned(q).unparsedNames, Vector(ref), q) }
    Vector(
      "Describe the research of wei zhang" -> "wei zhang",
      "What is wei zhang known for?" -> "wei zhang",
      "list the publications of carmen diaz" -> "carmen diaz"
    ).foreach { case (q, name) =>
      val p = planned(q)
      assertEquals((p.plan.researcherNames, p.unparsedNames), (Vector(name), Vector.empty), q)
    }
    val known = run(WorkflowHarness.build(), "What is wei zhang known for?")
    assertEquals(
      known.resolution.resolutions.map(_.status),
      Vector(IdentityOutcomeStatus.Ambiguous)
    )
    assert(known.answer.abstained)
    // Not person references: topics after "about", institutions, and subject words.
    Vector(
      "Which papers are about graph databases?",
      "Tell me about query optimization",
      "Describe the research of Network Science Institute",
      "How about collaborations between 2015 and 2026?",
      "Has Wei Zhang at Network Science Institute coauthored with Greta Lindqvist about community detection?"
    ).foreach(q => assertEquals(planned(q).unparsedNames, Vector.empty, q))
    assertEquals(
      planned("Which papers are about graph databases?").plan.researcherNames,
      Vector.empty
    )
    assertEquals(
      planned("Which papers are about graph databases?").plan.topics,
      Vector("graph databases")
    )
  }

  test("a semantic answer never names or describes a researcher who was not resolved") {
    // Nothing is resolved, so no researcher profile is retrieved at all.
    val b = WorkflowHarness.build(new EchoModel((_, _, user) =>
      EchoModel.semanticEvidenceIds(user).take(1).flatMap(ev =>
        Vector(
          EchoModel.claim("Wei Zhang works on query optimization.", Vector(ev), Vector.empty),
          EchoModel.claim("WEI ZHANG leads this area.", Vector(ev), Vector.empty)
        )
      )
    ))
    val r = run(b, "Who works on query optimization?")
    assert(r.bundle.resolvedResearcherIds.isEmpty)
    assert(
      r.semanticBlock.toVector.flatMap(_.items).forall(_.documentType != "researcher-profile"),
      "a researcher profile is never chosen by vector similarity"
    )
    assert(!b.executor.seen.exists(_.templateId == "researcher-by-id-v1"))
    val named = r.verdicts.filter(v => v.text.toLowerCase.contains("wei zhang"))
    assertEquals(named.size, 2)
    assert(named.forall(_.status == VerificationStatus.Unsupported), named.map(_.reasons).toString)
    assert(!r.answer.summary.toLowerCase.contains("wei zhang"), r.answer.summary)
  }
}
