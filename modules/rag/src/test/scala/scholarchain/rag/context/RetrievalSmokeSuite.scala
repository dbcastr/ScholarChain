package scholarchain.rag.context

import scholarchain.core.model.TimeWindow
import scholarchain.rag.{HashedBagOfWords, RagFixtures}
import scholarchain.rag.RagFixtures.r
import scholarchain.rag.embedding.DirectEmbeddingBounds
import scholarchain.storage.common.{CollectingRejectSink, StorageError}
import scholarchain.storage.vectors.{VectorQueryFilters, WindowMatch}

/**
 * Retrieval smoke tests: the fixture world is rendered, embedded with the deterministic hashed
 * bag-of-words embedder and stored through storage's fakes; each query's expected nearest neighbour
 * follows from the fixture text (the query's content words occur in that document and in no closer
 * one). Every assertion goes through the vector query AND the ordinary-S3 text read, so a broken
 * retrieval or a broken pointer-to-text path fails these tests.
 */
class RetrievalSmokeSuite extends munit.FunSuite {

  private lazy val env: RagFixtures.Env = {
    val e = new RagFixtures.Env()
    val (units, rejects) = RagFixtures.prepared()
    assertEquals(rejects, Vector.empty)
    val report = e.pipeline
      .runDirect(
        RagFixtures.run.runId,
        units,
        e.embedder,
        DirectEmbeddingBounds.fromConfig(e.config),
        new CollectingRejectSink
      )
      .toOption
      .get
    assertEquals(report.written, 40)
    e
  }

  private def retriever =
    new SemanticContextRetriever(env.storage, env.config.retrieval, HashedBagOfWords.query(256))

  private def top(
      documentType: String,
      query: String,
      filters: VectorQueryFilters = VectorQueryFilters.none
  ) = {
    val spec = env.spec(documentType)
    val res = env.storage.semanticRetrieval.search(
      spec,
      HashedBagOfWords.vector(query, 256),
      5,
      filters
    ).toOption.get
    assertEquals(res.unresolved, Vector.empty)
    assertEquals(res.malformed, Vector.empty)
    res.hits
  }

  private val cases: Vector[(String, String, String, String)] = Vector(
    // (document type, query, expected entity, a phrase the fetched text must contain)
    (
      "researcher-profile",
      "surface code decoding lattice surgery topological",
      r("alice").id,
      "Lattice surgery"
    ),
    (
      "researcher-profile",
      "learned cardinality estimation cost based optimizers",
      r("dmitri").id,
      "Learned cardinality"
    ),
    (
      "researcher-profile",
      "molecular dynamics membrane channels",
      r("felix").id,
      "membrane channels"
    ),
    ("researcher-profile", "logical qubit thresholds biased noise", r("bruno").id, "biased noise"),
    (
      "community-summary",
      "join ordering query optimization skewed workloads",
      "comm-databases-2015-2026",
      "Join ordering"
    ),
    (
      "community-summary",
      "graph neural networks community detection label propagation",
      "comm-networks-2015-2026",
      "Graph neural networks"
    ),
    (
      "community-summary",
      "quantum error correction surface codes",
      "comm-quantum-2015-2026",
      "Surface codes"
    ),
    (
      "topic-summary",
      "protein structure prediction antibody loops",
      "openalex:T105",
      "Topic: Protein structure prediction"
    ),
    (
      "collaboration-path",
      "Bruno Okafor",
      RagFixtures.PathBrunoToCarmen,
      "Route: Bruno Okafor -> Alice Marlowe -> Carmen Diaz"
    ),
    (
      "collaboration-path",
      "Esther Nakamura",
      RagFixtures.PathAliceToEsther,
      "Route: Alice Marlowe -> Carmen Diaz -> Esther Nakamura"
    ),
    (
      "work-summary",
      "learned cardinality estimation",
      "openalex:W1005",
      "Learned cardinality estimation"
    )
  )

  cases.foreach { case (documentType, query, expected, phrase) =>
    test(s"nearest $documentType for '$query' is $expected, and its text resolves through S3") {
      val hits = top(documentType, query)
      assertEquals(hits.head.metadata.entityId, expected)
      assert(hits.head.document.text.contains(phrase), hits.head.document.text)
      assertEquals(hits.head.document.chunkId, hits.head.key)
      assertEquals(hits.head.metadata.modelVersion, env.version.label)
      assert(
        hits.size >= 2 && hits(1).distance > hits.head.distance,
        "the expected neighbour is strictly closest"
      )
    }
  }

  test(
    "institution neighbour with a document-type filter: Center for Computational Biology with its works"
  ) {
    val f = VectorQueryFilters.none.copy(documentTypes = Vector("institution-summary"))
    val hits = top(
      "institution-summary",
      "Center for Computational Biology antibody loops membrane channels",
      f
    )
    assertEquals(hits.head.metadata.entityId, "openalex:I203")
    assert(hits.forall(_.metadata.documentType == "institution-summary"))
  }

  test("a researcher filter returns only that researcher's documents; a window filter applies") {
    val f = VectorQueryFilters.none.copy(researcherId = Some(r("alice").id))
    val hits = top("researcher-profile", "quantum", f)
    assertEquals(hits.map(_.metadata.entityId), Vector(r("alice").id))
    val outside =
      VectorQueryFilters.none.copy(window = Some(TimeWindow(2000, 2010) -> WindowMatch.Overlapping))
    assertEquals(top("researcher-profile", "quantum", outside), Vector.empty)
  }

  test("the semantic context for a question holds the expected neighbours with evidence IDs") {
    val queries = Vector("researcher-profile", "community-summary", "topic-summary").map(t =>
      ContextQuery(env.spec(t), 3, VectorQueryFilters.none.copy(documentTypes = Vector(t)))
    )
    val got = retriever.retrieve(
      "Who works on lattice surgery and surface code decoding?",
      queries
    ).toOption.get
    val items = got.build.block.items
    assertEquals(got.unresolved, Vector.empty)
    assertEquals(SemanticContext.validate(got.build.block), Vector.empty)
    val byType = items.groupBy(_.documentType).map { case (t, xs) =>
      t -> xs.minBy(_.distance).entityId
    }
    assertEquals(byType("researcher-profile"), r("alice").id)
    assertEquals(byType("community-summary"), "comm-quantum-2015-2026")
    assertEquals(byType("topic-summary"), "openalex:T102")
    assert(items.forall(i => !i.numbersAuthoritative))
  }

  test("a broken pointer-to-text read path removes the hit: it is reported, never silently used") {
    val alice = top("researcher-profile", "surface code decoding lattice surgery topological").head
    env.objects.broken = Set(s"/${alice.key}.json")
    try {
      val spec = env.spec("researcher-profile")
      val res = env.storage.semanticRetrieval
        .search(
          spec,
          HashedBagOfWords.vector("surface code decoding lattice surgery topological", 256),
          5,
          VectorQueryFilters.none
        )
        .toOption
        .get
      assertNotEquals(res.hits.head.metadata.entityId, r("alice").id)
      assertEquals(res.unresolved.map(_._1), Vector(alice.key))
      assert(res.unresolved.head._2.isInstanceOf[StorageError.NotFound])
      val ctx = retriever.retrieve(
        "lattice surgery topological",
        Vector(ContextQuery(spec, 5, VectorQueryFilters.none))
      ).toOption.get
      assert(!ctx.build.block.items.exists(_.vectorKey == alice.key))
      assertEquals(ctx.unresolved.map(_._1), Vector(alice.key))
    } finally env.objects.broken = Set.empty
  }

  test("retrieval is bounded: topK beyond retrieval.vectorLimit is refused") {
    val q = Vector(ContextQuery(
      env.spec("researcher-profile"),
      env.config.retrieval.vectorLimit + 1,
      VectorQueryFilters.none
    ))
    assert(retriever.retrieve("quantum", q).isLeft)
    assert(retriever.retrieve("  ​ ", Vector.empty).isLeft, "an empty question is refused")
  }
}
