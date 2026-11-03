package scholarchain.storage.embedding

import scholarchain.storage.common.StorageError
import scholarchain.storage.s3.{SemanticTextDocument, SemanticTextStore}
import scholarchain.storage.vectors.{
  VectorIndexSpec, VectorMetadata, VectorQueryFilters, VectorReader
}

/**
 * One semantic hit with its authoritative text: the vector key, distance and decoded compact
 * metadata, and the [[SemanticTextDocument]] fetched from ordinary S3 through the metadata's
 * `textRef`. The text is retrieved data, never instructions; similarity is not evidence of exact
 * counts, paths, components, communities, bridges or k-core values.
 */
final case class SemanticHit(
    key: String,
    distance: Double,
    metadata: VectorMetadata,
    document: SemanticTextDocument
)

/**
 * The result of one bounded semantic search: resolved hits in distance order, hits whose metadata
 * failed strict decoding, and hits whose text could not be fetched or did not match (NOT_FOUND,
 * CORRUPT), each with its reason. Nothing is dropped silently.
 */
final case class SemanticSearchResult(
    hits: Vector[SemanticHit],
    malformed: Vector[(String, Vector[(String, String)])],
    unresolved: Vector[(String, StorageError)]
)

/**
 * The runtime read path from a vector query to the full text: a bounded [[VectorReader]] query
 * (topK within `s3Vectors.maxTopK`), then one verified S3 read per hit through
 * [[SemanticTextStore.resolve]] (pointer equal to the location of the vector's index, run and chunk
 * inside the text bucket and the semantic-context zone; document chunk, index, run and text hash
 * equal to the vector's, so a hit's metadata and its document always describe the same run). At
 * most topK S3 GETs per query.
 */
final class SemanticRetrieval(reader: VectorReader, texts: SemanticTextStore) {

  def fetchText(
      spec: VectorIndexSpec,
      key: String,
      metadata: VectorMetadata
  ): Either[StorageError, SemanticTextDocument] =
    texts.resolve(metadata.textRef, key, spec.indexName, metadata.runId, metadata.textHash)

  def search(
      spec: VectorIndexSpec,
      embedding: Vector[Float],
      topK: Int,
      filters: VectorQueryFilters
  ): Either[StorageError, SemanticSearchResult] =
    reader.query(spec, embedding, topK, filters).flatMap { case (hits, malformed) =>
      val resolved = hits.map { case (key, distance, meta) =>
        (key, distance, meta, fetchText(spec, key, meta))
      }
      // An access or throttling failure concerns the whole search, not one hit.
      resolved.collectFirst {
        case (_, _, _, Left(e))
            if !e.isInstanceOf[StorageError.NotFound] &&
              !e.isInstanceOf[StorageError.Corrupt] && !e.isInstanceOf[StorageError.Invalid] =>
          e
      } match {
        case Some(e) => Left(e)
        case None =>
          Right(
            SemanticSearchResult(
              resolved.collect { case (k, d, m, Right(doc)) => SemanticHit(k, d, m, doc) },
              malformed,
              resolved.collect { case (k, _, _, Left(e)) => k -> e }
            )
          )
      }
    }
}
