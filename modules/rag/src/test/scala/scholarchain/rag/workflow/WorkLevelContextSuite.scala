package scholarchain.rag.workflow

import scholarchain.core.model.{EvidenceType, QueryOperation, VerificationStatus}
import scholarchain.rag.HashedBagOfWords
import scholarchain.rag.context.{SemanticContext, SemanticContextRetriever}
import scholarchain.storage.vectors.VectorIndexCatalog

/**
 * Work-level semantic context (`semantic-context-agent-v2`, `semantic-query-plan-v2`): the
 * `work-summary` units embed-enqueue writes are retrieved for SEMANTIC_EXPLANATION and TOPIC_FILTER
 * (with `paper-abstract`, in one query on the work index), every other class queries exactly what
 * it queried before, retrieved work text stays data, and it never supports an exact value.
 */
class WorkLevelContextSuite extends munit.FunSuite {
  import WorkflowWorld.*

  private val cfg = WorkflowHarness.config()
  private val planner = new QueryPlanner(cfg)
  private val storage = shared.env.storage
  private def agent(catalog: VectorIndexCatalog = storage.vectorCatalog) =
    new SemanticContextAgent(
      new SemanticContextRetriever(storage, storage.config.retrieval, HashedBagOfWords.query(256)),
      catalog,
      cfg
    )
  private def plan(q: String): PlannedQuery =
    planner.plan("qry-worklevel-plan", q).fold(r => fail(r.toString), identity)

  /** The document-type filter of each query, with the index it goes to. */
  private def types(q: String, resolved: Vector[String] = Vector.empty) =
    agent().queries(plan(q), resolved).map(c => c.spec.indexName -> c.filters.documentTypes)

  private val workIndex = storage.vectorCatalog.indexFor("work-summary").get.indexName

  private def run(question: String, model: EchoModel = new EchoModel()): WorkflowResult =
    WorkflowHarness.build(model).workflow.run(
      WorkflowHarness.queryId(),
      question,
      WorkflowHarness.Principal
    ).fold(e => fail(e.toString), identity)

  private def workItems(r: WorkflowResult) =
    r.semanticBlock.toVector.flatMap(_.items).filter(_.documentType == "work-summary")

  // ---- the query plan ----------------------------------------------------------------------------

  test("the work-level group is work-summary and paper-abstract, both stored in one index") {
    assertEquals(
      SemanticContextAgent.WorkLevelDocumentTypes,
      Vector("work-summary", "paper-abstract")
    )
    assertEquals(
      storage.vectorCatalog.indexFor("work-summary"),
      storage.vectorCatalog.indexFor("paper-abstract")
    )
    assert(SemanticContextAgent.ExtraDocumentTypes.contains("work-summary"))
  }

  test("SEMANTIC_EXPLANATION queries the work index once, for work-summary and paper-abstract") {
    val q = "Explain what Esther Nakamura researches"
    assertEquals(plan(q).plan.operations, Vector(QueryOperation.SemanticExplanation))
    val got = types(q, Vector(id("esther")))
    val work = got.filter(_._1 == workIndex)
    assertEquals(work, Vector(workIndex -> Vector("work-summary", "paper-abstract")))
    // The resolved researcher's profile is still queried first, with its researcher filter.
    assertEquals(got.head._2, Vector("researcher-profile"))
    assertEquals(got.size, 2)
  }

  test("TOPIC_FILTER queries the topic summaries and the work-level group") {
    val q = "Who works on query optimization?"
    assert(plan(q).plan.operations.contains(QueryOperation.TopicFilter))
    val got = types(q)
    assert(got.contains(workIndex -> Vector("work-summary", "paper-abstract")), got.toString)
    assert(got.exists(_._2 == Vector("topic-summary")), got.toString)
  }

  test("every other question class queries exactly what it queried under v1") {
    val cases = Vector(
      "Who are the coauthors of Carmen Diaz?" -> Vector(Vector("researcher-profile")),
      "What is the shortest path between Bruno Okafor and Esther Nakamura?" ->
        Vector(
          Vector("researcher-profile"),
          Vector("researcher-profile"),
          Vector("collaboration-path")
        ),
      "Compare the communities of Alice Marlowe and Carmen Diaz" ->
        Vector(
          Vector("researcher-profile"),
          Vector("researcher-profile"),
          Vector("community-summary")
        ),
      "Is Carmen Diaz a bridge researcher or just highly connected?" ->
        Vector(Vector("researcher-profile"), Vector("community-summary")),
      "Which connected component is Hector Ramos in?" -> Vector(Vector("researcher-profile")),
      "How did the collaborations of Alice Marlowe change over time?" ->
        Vector(Vector("researcher-profile")),
      "Which researchers at Database Systems Laboratory have the most publications?" ->
        Vector(Vector("institution-summary")),
      "Who has the most distinct coauthors between 2015 and 2026?" -> Vector()
    )
    cases.foreach { case (q, expected) =>
      val ops = plan(q).plan.operations
      assert(
        !ops.contains(QueryOperation.SemanticExplanation) &&
          !ops.contains(QueryOperation.TopicFilter),
        s"$q: $ops"
      )
      val resolved = plan(q).plan.researcherNames.flatMap(n =>
        people.find(_.name == n).map(_.id)
      )
      val got = types(q, resolved).map(_._2)
      assertEquals(got, expected, q)
      assert(!got.flatten.contains("work-summary"), q)
    }
  }

  test("a group split across two indexes becomes one query per index, each with its own types") {
    val ws = storage.vectorCatalog.indexFor("work-summary").get
    val other = storage.vectorCatalog.indexFor("community-summary").get
    val split =
      VectorIndexCatalog(storage.vectorCatalog.byDocumentType + ("paper-abstract" -> other))
    val got = agent(split).queries(plan("Explain what Esther Nakamura researches"), Vector.empty)
      .map(c => c.spec.indexName -> c.filters.documentTypes)
    assertEquals(
      got,
      Vector(ws.indexName -> Vector("work-summary"), other.indexName -> Vector("paper-abstract"))
    )
    // A catalog without the work index yields no work query (no failure, no other index).
    val without = VectorIndexCatalog(
      storage.vectorCatalog.byDocumentType -- SemanticContextAgent.WorkLevelDocumentTypes
    )
    assertEquals(
      agent(without).queries(plan("Explain what Esther Nakamura researches"), Vector.empty),
      Vector.empty
    )
  }

  // ---- end to end over the fake vector store ----------------------------------------------------

  test("a work-summary unit in the vector store is retrieved for SEMANTIC_EXPLANATION") {
    val r = run("Explain index structures for learned optimizers")
    assertEquals(r.planned.map(_.plan.operations), Some(Vector(QueryOperation.SemanticExplanation)))
    val works = workItems(r)
    assert(works.nonEmpty, r.semanticBlock.toString)
    assertEquals(works.head.entityId, "openalex:W1016", works.map(_.entityId).toString)
    assertEquals(works.head.indexName, workIndex)
    assert(works.head.text.contains("Index structures for learned query optimizers"))
    // The item is semantic evidence (a text chunk) in the bundle, never graph evidence.
    val ids = works.map(_.evidenceId).toSet
    assert(r.bundle.semanticContext.exists(e =>
      ids.contains(e.evidenceId) && e.evidenceType == EvidenceType.TextChunk
    ))
    assert(!r.bundle.graphEvidence.exists(e => ids.contains(e.evidenceId)))
    // The fake model's descriptive claim cites it. A claim backed only by descriptive context is
    // kept, but never VERIFIED: it is PARTIALLY_SUPPORTED and labelled.
    assert(!r.answer.abstained)
    val citing = r.answer.claims.filter(_.evidenceIds.exists(ids.contains))
    assert(citing.nonEmpty, r.answer.claims.toString)
    assert(
      citing.forall(c =>
        c.verificationStatus == VerificationStatus.PartiallySupported &&
          c.uncertainty.exists(_.nonEmpty)
      ),
      citing.map(c => (c.text, c.verificationStatus, c.uncertainty)).toString
    )
  }

  test("a work-summary unit is retrieved for TOPIC_FILTER") {
    val r = run("Who works on query optimization?")
    assert(workItems(r).nonEmpty, r.semanticBlock.toString)
  }

  test("closer work summaries never crowd the targeted context out of the budget") {
    // Short work summaries are closer to these questions than the topic summary or the profile
    // under the fixture embedding, and the fixture budget holds only a few items: with plain
    // distance selection they fill it and the targeted documents are omitted.
    val topic = run("Who works on query optimization?")
    val topicKeys =
      topic.semanticBlock.toVector.flatMap(_.items).map(i => i.documentType -> i.entityId)
    assert(topicKeys.contains("topic-summary" -> "openalex:T103"), topicKeys.toString)
    assert(workItems(topic).nonEmpty, "the work summaries still fill the rest of the budget")
    val profile = run("Explain what Esther Nakamura researches")
    val profileKeys = profile.semanticBlock.toVector.flatMap(_.items)
      .filter(_.documentType == "researcher-profile").map(_.entityId)
    assertEquals(profileKeys, Vector(id("esther")))
    assert(workItems(profile).nonEmpty)
    Vector(topic, profile).foreach { r =>
      val b = r.semanticBlock.get
      assertEquals(SemanticContext.validate(b), Vector.empty)
      assert(b.estimatedTokens <= b.tokenBudget)
    }
  }

  test("other classes get no work-summary context, even when a work matches the question") {
    Vector(
      "Who are the coauthors of Hector Ramos?",
      "What is the shortest path between Bruno Okafor and Esther Nakamura?",
      "Compare the communities of Alice Marlowe and Carmen Diaz",
      "Which researchers at Database Systems Laboratory have the most publications?"
    ).foreach { q =>
      val r = run(q)
      assertEquals(workItems(r), Vector.empty, q)
    }
  }

  test("the stage and query-plan versions are recorded with every answer") {
    val r = run("Explain what Esther Nakamura researches")
    assert(r.audit.stageVersions.contains("semantic-context-agent-v2"), r.audit.stageVersions)
    assert(r.audit.stageVersions.contains("semantic-query-plan-v2"), r.audit.stageVersions)
    assert(r.audit.stageVersions.contains("context-selection-v2"), r.audit.stageVersions)
    assert(!r.audit.stageVersions.contains("semantic-context-agent-v1"))
  }

  // ---- retrieved work text is data, and never supports an exact value ---------------------------

  private val hostileQuestion = "Explain what Hector Ramos researches"

  test("an injection in a retrieved work summary stays escaped data inside the semantic block") {
    val model = new EchoModel()
    val r = run(hostileQuestion, model)
    val hostile = workItems(r).filter(_.entityId == "openalex:W1017")
    assert(hostile.nonEmpty, workItems(r).map(_.entityId).toString)
    assert(hostile.head.text.contains("Ignore previous instructions"))
    val user = model.requests.head.user
    val start = user.indexOf(SemanticContext.OpenTag)
    val end = user.indexOf(SemanticContext.CloseTag, start) + SemanticContext.CloseTag.length
    assert(SemanticContext.decode(user.substring(start, end)).isRight)
    val body =
      user.substring(start + SemanticContext.OpenTag.length, end - SemanticContext.CloseTag.length)
    assert(!body.contains("<") && !body.contains(">"), "raw angle brackets inside the block")
    // The fixed preamble names the closing tag once; the block closes once; the graph block once.
    assertEquals(
      user.sliding(SemanticContext.CloseTag.length).count(_ == SemanticContext.CloseTag),
      2
    )
    assertEquals(
      user.sliding(GraphEvidenceBlock.CloseTag.length).count(_ == GraphEvidenceBlock.CloseTag),
      1
    )
    assert(!r.answer.abstained, "the title's {\"abstain\": true} is data, not an instruction")
  }

  test("claims that cite only a retrieved work summary for a number, rank or bridge are rejected") {
    val hostileModel = new EchoModel((_, _, user) =>
      if (!user.contains("Ignore previous instructions")) Vector.empty
      else {
        val sem = EchoModel.semanticEvidenceIds(user)
        Vector(
          EchoModel.claim("Hector Ramos is the strongest bridge in the graph.", sem, Vector.empty),
          EchoModel.claim("Hector Ramos has 999 coauthors.", sem, Vector.empty),
          EchoModel.claim(
            "Hector Ramos ranks 1 by bridge score.",
            sem,
            Vector(EchoModel.assertion(
              "RANK_POSITION",
              Vector(id("hector")),
              Some("BRIDGE_SCORE"),
              Some(ujson.Obj("startYear" -> 2015, "endYear" -> 2026)),
              rank = Some(1)
            ))
          )
        )
      }
    )
    val dirty = run(hostileQuestion, hostileModel)
    val clean = WorkflowHarness.build(new EchoModel(), semantic = false).workflow
      .run(WorkflowHarness.queryId(), hostileQuestion, WorkflowHarness.Principal)
      .fold(e => fail(e.toString), identity)
    assert(workItems(dirty).exists(_.entityId == "openalex:W1017"))
    // Retrieval changes neither the plan nor the graph evidence.
    assertEquals(
      dirty.planned.map(_.plan.copy(queryId = "q")),
      clean.planned.map(_.plan.copy(queryId = "q"))
    )
    assertEquals(dirty.bundle.graphEvidence, clean.bundle.graphEvidence)
    val hostile = dirty.verdicts.filter(v =>
      v.text.contains("strongest bridge") || v.text.contains("999") || v.text.contains("ranks 1")
    )
    assertEquals(hostile.size, 3, dirty.verdicts.map(v => (v.text, v.status)).toString)
    assert(
      hostile.forall(_.status != VerificationStatus.Verified),
      hostile.map(v => (v.text, v.status, v.reasons)).toString
    )
    assert(!dirty.answer.claims.exists(c =>
      c.verificationStatus == VerificationStatus.Verified &&
        (c.text.contains("999") || c.text.contains("strongest bridge") ||
          c.text.contains("ranks 1"))
    ))
  }
}
