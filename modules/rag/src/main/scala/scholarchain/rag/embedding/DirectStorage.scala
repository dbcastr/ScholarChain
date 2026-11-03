package scholarchain.rag.embedding

import scholarchain.core.config.ScholarChainConfig
import scholarchain.storage.StorageComponents
import scholarchain.storage.common.{Clock, RejectSink, Retrier}
import scholarchain.storage.dynamodb.{
  ArtifactRegistryRepository, DynamoStore, EmbeddingLedgerRepository
}
import scholarchain.storage.embedding.{EmbeddingIndexState, SemanticRetrieval, VectorIndexBinder}
import scholarchain.storage.loaders.VectorLoader
import scholarchain.storage.s3.SemanticTextStore
import scholarchain.storage.vectors.{VectorIndexCatalog, VectorReader, VectorStore, VectorWriter}

/**
 * The storage surface of the direct embedding path, assembled only from storage's public ports and
 * classes: the index catalog, the semantic-text store, the skip-unchanged check, the index-to-model
 * binder, the vector loader (load and refresh) and the read path. Two compositions exist:
 *
 *   - [[DirectStorage.of]]: exactly the deployment's storage (`StorageComponents`), used by the
 *     pipeline in every non-test path;
 *   - [[DirectStorage.compose]]: the same classes over explicitly given ports, text store and
 *     catalog. The opt-in integration ingestion uses it with a run-scoped text store, `it-*` index
 *     specs, guarded ports and a run-local binding registry (see `scholarchain.rag.ingest`).
 */
final class DirectStorage private (
    val config: ScholarChainConfig,
    val retrier: Retrier,
    val catalog: VectorIndexCatalog,
    val texts: SemanticTextStore,
    val indexState: EmbeddingIndexState,
    val binder: VectorIndexBinder,
    val retrieval: SemanticRetrieval,
    loaderOf: RejectSink => VectorLoader
) {

  /** Storage's direct-path loader (`load` for embedded units, `refresh` for unchanged ones). */
  def loader(rejects: RejectSink): VectorLoader = loaderOf(rejects)
}

object DirectStorage {

  /** The deployment's storage: catalog, text store, binder and loader of `StorageComponents`. */
  def of(storage: StorageComponents): DirectStorage =
    new DirectStorage(
      storage.config,
      storage.retrier,
      storage.vectorCatalog,
      storage.semanticTexts,
      storage.embeddingIndexState,
      storage.indexBinder,
      storage.semanticRetrieval,
      storage.vectorLoader
    )

  /**
   * Storage's classes over the given ports: vectors in `config.s3Vectors.vectorBucket` under the
   * given `catalog`, texts through `texts`, bindings and refresh ledger records in `dynamo`. Every
   * write goes through `vectors`, `texts` (whose object store the caller chooses) and `dynamo`, so
   * a caller that guards those three guards every write of the direct path.
   */
  def compose(
      config: ScholarChainConfig,
      retrier: Retrier,
      clock: Clock,
      catalog: VectorIndexCatalog,
      texts: SemanticTextStore,
      vectors: VectorStore,
      dynamo: DynamoStore
  ): DirectStorage = {
    val bucket = config.s3Vectors.vectorBucket
    val binder = new VectorIndexBinder(new ArtifactRegistryRepository(dynamo, retrier), bucket)
    val ledger = new EmbeddingLedgerRepository(dynamo, retrier, clock)
    new DirectStorage(
      config,
      retrier,
      catalog,
      texts,
      new EmbeddingIndexState(vectors, bucket, retrier),
      binder,
      new SemanticRetrieval(VectorReader.fromConfig(vectors, config.s3Vectors), texts),
      rejects =>
        new VectorLoader(
          texts,
          catalog,
          spec => VectorWriter.fromConfig(vectors, config.s3Vectors, spec, retrier, rejects),
          binder,
          ledger,
          rejects
        )
    )
  }
}
