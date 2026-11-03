package scholarchain.storage.vectors

import scholarchain.core.config.{S3VectorsConfig, VectorDistanceMetric}
import scholarchain.core.ids.IdOrdering
import scholarchain.storage.common.{
  Batched, Batching, RejectCode, RejectSink, RejectedRecord, Retrier, StorageError
}
import scholarchain.storage.limits.ServiceLimits

/** Counts of one write; `rejected` records are in the reject sink with their codes. */
final case class VectorWriteReport(
    written: Int,
    unchanged: Int,
    keptExisting: Int,
    duplicatesCollapsed: Int,
    rejected: Int,
    putRequests: Int
)

/**
 * Idempotent, bounded vector writes into one index.
 *
 * Idempotency strategy: the key is the chunk ID (content-derived), and an index is bound to one
 * embedding model and dimension, so a key always denotes the same text under the same model. Before
 * each batch the writer reads the existing vectors (GetVectors, at most 100 keys a call):
 *   - absent: written;
 *   - present with identical metadata: `unchanged`, not rewritten (re-embedding the same text may
 *     produce slightly different floats; the first stored embedding is kept);
 *   - present with metadata equal except `runId`: `keptExisting`, not rewritten, so evidence that
 *     cites the earlier run stays valid;
 *   - present with different metadata: rejected as EXISTING_CONFLICT, never overwritten.
 * Duplicate keys inside one load: identical records collapse to one; differing records under one
 * key are all rejected (CONFLICTING_DUPLICATE), independent of input order.
 *
 * Failure handling: retryable errors are retried by the [[Retrier]]; a batch still failing with a
 * retryable error is rejected as RETRIES_EXHAUSTED; a batch failing validation (INVALID_REQUEST,
 * the only error one vector can cause) is split in halves until the offending vectors are isolated
 * and rejected as SERVICE_REJECTED, so one bad vector never blocks the other 499. Every other
 * non-retryable error (ACCESS_DENIED, NOT_FOUND for a deleted index or bucket, LIMIT_EXCEEDED for a
 * service quota, CONFLICT, CORRUPT) is about the whole operation: the write stops at the first such
 * response, without splitting and without sending the remaining batches, and returns the error.
 * Batches written before it stay written; a rerun is idempotent.
 */
final class VectorWriter(
    store: VectorStore,
    bucket: String,
    spec: VectorIndexSpec,
    retrier: Retrier,
    rejects: RejectSink,
    maxBatch: Int,
    payloadBudgetBytes: Long
) {
  require(
    maxBatch >= 1 && maxBatch <= ServiceLimits.S3VectorsPutBatchMax.value,
    "maxBatch outside the PutVectors limit"
  )
  require(
    payloadBudgetBytes >= 1 &&
      payloadBudgetBytes <= ServiceLimits.S3VectorsPutPayloadBudgetBytes.value,
    "payload budget outside the writer bound"
  )

  val Target = "s3-vectors"

  private def reject(v: VectorRecord, code: String, detail: String): Unit =
    rejects.reject(
      RejectedRecord.of(
        Target,
        spec.indexName,
        v.key,
        Vector(code),
        detail,
        Some(v.metadata.runId),
        Some(v.metadata.textHash)
      )
    )

  /** Pre-validation of one record against the index and the metadata rules. */
  def precheck(v: VectorRecord): Option[(String, String)] =
    VectorKeys.validate(v.key).left.toOption.map(RejectCode.MalformedRow -> _).orElse {
      if (v.data.size != spec.dimension)
        Some(RejectCode.DimensionMismatch -> s"dimension ${v.data.size} != ${spec.dimension}")
      else if (v.data.exists(f => f.isNaN || f.isInfinite))
        Some(RejectCode.NonFiniteVector -> "non-finite component")
      else if (spec.distance == VectorDistanceMetric.Cosine && v.data.forall(_ == 0f))
        Some(RejectCode.NonFiniteVector -> "zero vector under cosine")
      else VectorMetadata.check(v.metadata.wire).headOption.orElse {
        VectorMetadata.fromWire(v.metadata.wire).left.toOption.flatMap(_.headOption)
      }
    }

  def write(records: Vector[VectorRecord]): Either[StorageError, VectorWriteReport] =
    store.getIndex(bucket, spec.indexName).flatMap {
      case None => Left(StorageError.NotFound(s"index ${spec.indexName} does not exist in $bucket"))
      case Some(existing) if !VectorIndexes.sameSpec(existing, spec) =>
        Left(StorageError.Conflict(s"index ${spec.indexName} has spec $existing, expected $spec"))
      case Some(_) => writeChecked(records)
    }

  /** Whether a failed PutVectors may be caused by one of its vectors (and so may be bisected). */
  def isPerVector(e: StorageError): Boolean = e match {
    case StorageError.Invalid(_) => true
    case _ => false
  }

  private def writeChecked(records: Vector[VectorRecord])
      : Either[StorageError, VectorWriteReport] = {
    var rejected = 0
    var collapsed = 0
    val valid = records.filter { v =>
      precheck(v) match {
        case Some((code, detail)) => reject(v, code, detail); rejected += 1; false
        case None => true
      }
    }
    // Duplicates inside the load, resolved independently of input order.
    val byKey = valid.groupBy(_.key)
    val unique = byKey.toVector.sortBy(_._1)(IdOrdering).flatMap { case (key, vs) =>
      val distinctMeta = vs.map(_.metadata).distinct
      if (distinctMeta.size > 1) {
        vs.foreach(v =>
          reject(
            v,
            RejectCode.ConflictingDuplicate,
            s"${distinctMeta.size} different records share key $key"
          )
        )
        rejected += vs.size
        None
      } else {
        collapsed += vs.size - 1
        Some(vs.head)
      }
    }
    var written = 0
    var unchanged = 0
    var kept = 0
    var requests = 0
    var fatal: Option[StorageError] = None

    def put(batch: Vector[VectorRecord]): Unit =
      if (fatal.isEmpty) {
        val outcome = retrier.run(_ => store.putVectors(bucket, spec.indexName, batch))
        requests += outcome.attempts
        outcome.result match {
          case Right(()) => written += batch.size
          case Left(e) if e.retryable =>
            batch.foreach(v =>
              reject(
                v,
                RejectCode.RetriesExhausted,
                s"${e.code} after ${outcome.attempts} attempts"
              )
            )
            rejected += batch.size
          case Left(e) if !isPerVector(e) => fatal = Some(e)
          case Left(e) if batch.size == 1 =>
            reject(batch.head, RejectCode.ServiceRejected, e.toString)
            rejected += 1
          case Left(_) =>
            val (a, b) = batch.splitAt(batch.size / 2)
            put(a)
            put(b)
        }
      }

    Batching.group(unique.iterator, maxBatch, payloadBudgetBytes)(_.wireBytes).takeWhile(_ =>
      fatal.isEmpty
    ).foreach {
      case Batched.Oversize(v, bytes) =>
        reject(
          v,
          RejectCode.Oversize,
          s"$bytes bytes exceed the request budget $payloadBudgetBytes"
        )
        rejected += 1
      case Batched.Batch(batch, _) =>
        val existing = batch
          .map(_.key)
          .grouped(ServiceLimits.S3VectorsGetBatchMax.value.toInt)
          .toVector
          .map(keys => retrier.run(_ => store.getVectors(bucket, spec.indexName, keys)).result)
        existing.collectFirst { case Left(e) => e } match {
          case Some(e) if !e.retryable => fatal = Some(e)
          case Some(e) =>
            batch.foreach(v =>
              reject(v, RejectCode.RetriesExhausted, s"existing-key read failed: $e")
            )
            rejected += batch.size
          case None =>
            val found =
              existing.collect { case Right(vs) => vs }.flatten.map(s => s.key -> s.metadata).toMap
            val toWrite = batch.filter { v =>
              found.get(v.key) match {
                case None => true
                case Some(m) if m == v.metadata.wire => unchanged += 1; false
                case Some(m) if (m - "runId") == (v.metadata.wire - "runId") => kept += 1; false
                case Some(_) =>
                  reject(
                    v,
                    RejectCode.ExistingConflict,
                    "stored metadata differs; vectors are never overwritten"
                  )
                  rejected += 1
                  false
              }
            }
            if (toWrite.nonEmpty) put(toWrite)
        }
    }
    fatal.toLeft(VectorWriteReport(written, unchanged, kept, collapsed, rejected, requests))
  }
}

object VectorWriter {

  /**
   * The writer of one catalog index as configured: the vector bucket and the PutVectors batch size
   * come from `core` S3VectorsConfig (`vectorBucket`, `putBatchSize`); the payload budget is the
   * writer's self-imposed request bound.
   */
  def fromConfig(
      store: VectorStore,
      cfg: S3VectorsConfig,
      spec: VectorIndexSpec,
      retrier: Retrier,
      rejects: RejectSink
  ): VectorWriter =
    new VectorWriter(
      store,
      cfg.vectorBucket,
      spec,
      retrier,
      rejects,
      cfg.putBatchSize,
      ServiceLimits.S3VectorsPutPayloadBudgetBytes.value
    )
}

object VectorReader {

  /** The reader of the configured vector bucket, bounded by `core` S3VectorsConfig `maxTopK`. */
  def fromConfig(store: VectorStore, cfg: S3VectorsConfig): VectorReader =
    new VectorReader(store, cfg.vectorBucket, cfg.maxTopK)
}

/** Typed, bounded semantic retrieval over one index. Hits with malformed metadata are reported. */
final class VectorReader(store: VectorStore, bucket: String, maxTopK: Int) {
  require(
    maxTopK >= 1 && maxTopK <= ServiceLimits.S3VectorsTopKMax.value,
    "maxTopK outside the QueryVectors limit"
  )

  def query(
      spec: VectorIndexSpec,
      embedding: Vector[Float],
      topK: Int,
      filters: VectorQueryFilters
  ): Either[
    StorageError,
    (Vector[(String, Double, VectorMetadata)], Vector[(String, Vector[(String, String)])])
  ] =
    if (topK < 1 || topK > maxTopK) Left(StorageError.Invalid(s"topK $topK outside 1..$maxTopK"))
    else if (embedding.size != spec.dimension)
      Left(StorageError.Invalid("query dimension mismatch"))
    else
      store.queryVectors(bucket, spec.indexName, embedding, topK, filters.toFilter).map { hits =>
        val decoded = hits.map(h => h -> VectorMetadata.fromWire(h.metadata))
        (
          decoded.collect { case (h, Right(m)) => (h.key, h.distance, m) },
          decoded.collect { case (h, Left(errs)) => h.key -> errs }
        )
      }
}
