package scholarchain.rag.workflow

import scholarchain.rag.{HashedBagOfWords, RagFixtures}
import scholarchain.rag.context.{ContextQuery, SemanticContextRetriever}
import scholarchain.rag.embedding.QueryEmbedder
import scholarchain.storage.vectors.VectorQueryFilters

/**
 * The runtime side of "one model per index" (Phase 15 work order 42): the workflow refuses to start
 * when the query embedder is not the configured model or a configured index is bound to another
 * model, and every runtime vector query is filtered on the embedder's model version, so vectors of
 * another model are never returned even if an index held them.
 */
class EmbeddingModelGuardSuite extends munit.FunSuite {
  import WorkflowWorld.*

  private val cfg = WorkflowHarness.config()
  private def label = RagFixtures.modelVersion.label
  private val OtherModel = "voyage-4-lite/voyage-codec-v1/dim-256/norm/float"

  test("every runtime vector query carries the embedder's model version as a filter") {
    val storage = shared.env.storage
    val spec = shared.env.spec("researcher-profile")
    val q = Vector(ContextQuery(
      spec,
      5,
      VectorQueryFilters.none.copy(documentTypes = Vector("researcher-profile"))
    ))
    val question = "surface code decoding lattice qubits"
    val same = new SemanticContextRetriever(
      storage,
      storage.config.retrieval,
      QueryEmbedder.of(label)(HashedBagOfWords.query(256))
    )
    assertEquals(same.modelVersion, label)
    val hits = same.retrieve(question, q).fold(e => fail(e), identity).build.block.items
    assert(hits.nonEmpty, "the stored vectors are of the configured model")
    // The same vectors, queried as another model: the filter excludes every one of them.
    val other = new SemanticContextRetriever(
      storage,
      storage.config.retrieval,
      QueryEmbedder.of(OtherModel)(HashedBagOfWords.query(256))
    )
    assertEquals(
      other.retrieve(question, q).fold(e => fail(e), identity).build.block.items,
      Vector.empty
    )
    // The function form filters on the configured model version.
    val fn =
      new SemanticContextRetriever(storage, storage.config.retrieval, HashedBagOfWords.query(256))
    assertEquals(fn.modelVersion, label)
  }

  test("the workflow refuses a query embedder of another model") {
    val e = CollaborationWorkflow.forErRun(
      cfg,
      shared.env.storage,
      graph(),
      ErRunId,
      QueryEmbedder.of(OtherModel)(HashedBagOfWords.query(256)),
      new EchoModel(),
      new ManualWorkflowClock()
    )
    assert(e.left.exists(_.contains("the query embedder is")), e.toString)
    assert(
      CollaborationWorkflow.forErRun(
        cfg,
        shared.env.storage,
        graph(),
        ErRunId,
        QueryEmbedder.of(label)(HashedBagOfWords.query(256)),
        new EchoModel(),
        new ManualWorkflowClock()
      ).isRight
    )
  }

  test("the workflow refuses to start when a configured index is bound to another model") {
    val env = new RagFixtures.Env()
    val spec = env.spec("paper-abstract")
    assert(env.storage.indexBinder.bind(spec, OtherModel, RagFixtures.run.runId).isRight)
    val e = CollaborationWorkflow.fromStorage(
      cfg,
      env.storage,
      graph(),
      nameIndex,
      HashedBagOfWords.query(256),
      new EchoModel(),
      new ManualWorkflowClock()
    )
    assert(
      e.left.exists(m => m.contains("embedding model guard") && m.contains(spec.indexName)),
      e.toString
    )
    // An unbound catalog is fine (the first write binds it).
    val fresh = new RagFixtures.Env()
    assertEquals(
      CollaborationWorkflow.checkEmbeddingModel(
        fresh.storage,
        QueryEmbedder.of(label)(HashedBagOfWords.query(256))
      ),
      Right(())
    )
  }
}
