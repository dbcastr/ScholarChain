package scholarchain.storage.vectors

import scholarchain.core.config.{S3VectorsConfig, VectorDistanceMetric}
import scholarchain.core.ids.IdOrdering
import scholarchain.storage.common.{
  Batched, Batching, RejectCode, RejectSink, RejectedRecord, Retrier, StorageError
}
import scholarchain.storage.limits.ServiceLimits

/** What happened to one key of a write. */
sealed abstract class KeyOutcome extends Product with Serializable
object KeyOutcome {
  case object Written extends KeyOutcome

  /** The key already holds exactly this metadata: nothing was written. */
  case object Unchanged extends KeyOutcome

  /**
   * The key holds this text identity under this model with other run-scoped metadata (run,
   * `textRef`, community, window, facets, sources, metric version): the stored vector data was put
   * again with the new metadata. The key's text, model and vector are unchanged; nothing was
   * re-embedded.
   */
  case object MetadataRefreshed extends KeyOutcome

  /**
   * Only from [[VectorWriter.refreshDetailed]]: no vector is stored under the key, so there is
   * nothing to refresh and nothing was written (the unit needs an embedding). Not a reject: the
   * caller decides (the enqueuer enqueues it, the worker embeds it, the direct loader rejects it as
   * VECTOR_MISSING).
   */
  case object Missing extends KeyOutcome
  final case class Rejected(code: String, detail: String) extends KeyOutcome

  /** Whether the key is stored (now or before) with exactly this text identity. */
  def stored(o: KeyOutcome): Boolean = o match {
    case Written | Unchanged | MetadataRefreshed => true
    case Missing | Rejected(_, _) => false
  }
}

/** Counts of one write; `rejected` records are in the reject sink with their codes. */
final case class VectorWriteReport(
    written: Int,
    unchanged: Int,
    metadataRefreshed: Int,
    duplicatesCollapsed: Int,
    rejected: Int,
    putRequests: Int
)

/**
 * A write with the outcome of every distinct key of the input (the embedding worker deletes a queue
 * message only when its key ended Written, Unchanged or MetadataRefreshed).
 */
final case class VectorWriteResult(report: VectorWriteReport, outcomes: Map[String, KeyOutcome])

/**
 * Idempotent, bounded vector writes into one index.
 *
 * Idempotency strategy: the key is the chunk ID (content-derived) and must hash the record's own
 * text identity ([[VectorKeys.bindsText]]; otherwise KEY_TEXT_MISMATCH), and an index is bound to
 * one embedding model and dimension, so a key always denotes the same text under the same model.
 * PutVectors overwrites an existing key ([[ServiceLimits.S3VectorsOverwriteNote]]), so before each
 * batch the writer reads the existing vectors' metadata (GetVectors without data, at most 100 keys
 * a call):
 *   - absent: written;
 *   - present with identical metadata: `unchanged`, not rewritten;
 *   - present with the same text identity and model ([[VectorWriter.IdentityKeys]]) but other
 *     run-scoped metadata (a later run's `runId` and `textRef`, community, window, facets): the
 *     stored vector data is read (GetVectors with data) and put again with the new metadata,
 *     `metadataRefreshed`. The first stored embedding is kept (re-embedding the same text may give
 *     slightly different floats), so the key's text, model and vector never change, while filters
 *     on the new run's facets find it;
 *   - present with another text hash, model version or other text identity: rejected as
 *     EXISTING_CONFLICT, never overwritten.
 * [[refreshDetailed]] applies new metadata to stored vectors without any embedding (the
 * skip-unchanged path); an absent key is [[KeyOutcome.Missing]] there.
 *
 * Duplicate keys inside one load: identical records collapse to one; differing records under one
 * key, or any record under a key whose other record is invalid, are all rejected
 * (CONFLICTING_DUPLICATE), independent of input order.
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

  def indexSpec: VectorIndexSpec = spec

  /** The request byte budget: a record whose own wire size exceeds it is rejected as OVERSIZE. */
  def requestBudgetBytes: Long = payloadBudgetBytes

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

  /** Pre-validation of one record against the index, the key binding and the metadata rules. */
  def precheck(v: VectorRecord): Option[(String, String)] =
    VectorKeys.validate(v.key).left.toOption.map(RejectCode.MalformedRow -> _).orElse {
      VectorKeys.bindsText(v.key, v.metadata).left.toOption.map(RejectCode.KeyTextMismatch -> _)
    }.orElse {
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
    writeDetailed(records).map(_.report)

  /** As [[write]], with the outcome of every distinct key of the input. */
  def writeDetailed(records: Vector[VectorRecord]): Either[StorageError, VectorWriteResult] =
    checkIndex.flatMap(_ => writeChecked(records, Map.empty))

  /**
   * Applies new metadata to stored vectors without any embedding. For each (key, metadata) the
   * stored vector is read with its data (GetVectors, at most 100 keys a call) and then classified
   * as in [[writeDetailed]]: identical metadata is `unchanged`; the same text identity and model
   * with other run-scoped metadata is put again with the stored data (`metadataRefreshed`); another
   * text identity or model is EXISTING_CONFLICT; metadata whose text identity does not hash to the
   * key is KEY_TEXT_MISMATCH. An absent key is [[KeyOutcome.Missing]] (it needs an embedding, not a
   * refresh; not counted as rejected); keys whose read still fails after retries are
   * RETRIES_EXHAUSTED.
   */
  def refreshDetailed(
      updates: Vector[(String, VectorMetadata)]
  ): Either[StorageError, VectorWriteResult] =
    checkIndex.flatMap { _ =>
      val reads = updates
        .map(_._1)
        .distinct
        .grouped(ServiceLimits.S3VectorsGetBatchMax.value.toInt)
        .toVector
        .map(keys =>
          keys -> retrier.run(_ => store.getVectors(bucket, spec.indexName, keys)).result
        )
      reads.collectFirst { case (_, Left(e)) if !e.retryable => e } match {
        case Some(e) => Left(e)
        case None =>
          val stored =
            reads.collect { case (_, Right(vs)) => vs }.flatten.map(v => v.key -> v).toMap
          val unreadable = reads.collect { case (ks, Left(e)) => ks.map(_ -> e) }.flatten.toMap
          var rejected = 0
          val early = scala.collection.mutable.Map.empty[String, KeyOutcome]
          def rejectUpdate(key: String, m: VectorMetadata, code: String, detail: String): Unit = {
            rejects.reject(
              RejectedRecord.of(
                Target,
                spec.indexName,
                key,
                Vector(code),
                detail,
                Option(m).map(_.runId),
                Option(m).map(_.textHash)
              )
            )
            rejected += 1
            if (!early.contains(key)) early.update(key, KeyOutcome.Rejected(code, detail))
          }
          val records = updates.flatMap { case (key, m) =>
            (unreadable.get(key), stored.get(key)) match {
              case (Some(e), _) =>
                rejectUpdate(key, m, RejectCode.RetriesExhausted, s"stored-vector read failed: $e")
                None
              case (None, None) =>
                if (!early.contains(key)) early.update(key, KeyOutcome.Missing)
                None
              case (None, Some(v)) => Some(VectorRecord(key, v.data, m))
            }
          }
          writeChecked(records, stored).map(r =>
            VectorWriteResult(
              r.report.copy(rejected = r.report.rejected + rejected),
              early.toMap ++ r.outcomes
            )
          )
      }
    }

  private def checkIndex: Either[StorageError, Unit] =
    store.getIndex(bucket, spec.indexName).flatMap {
      case None => Left(StorageError.NotFound(s"index ${spec.indexName} does not exist in $bucket"))
      case Some(existing) if !VectorIndexes.sameSpec(existing, spec) =>
        Left(StorageError.Conflict(s"index ${spec.indexName} has spec $existing, expected $spec"))
      case Some(_) => Right(())
    }

  /** Whether a failed PutVectors may be caused by one of its vectors (and so may be bisected). */
  def isPerVector(e: StorageError): Boolean = e match {
    case StorageError.Invalid(_) => true
    case _ => false
  }

  /**
   * The write of `records`. `prefetched` holds stored vectors (with data) the caller already read:
   * a refreshed key reuses that data; any other refreshed key is read with data first.
   */
  private def writeChecked(
      records: Vector[VectorRecord],
      prefetched: Map[String, StoredVector]
  ): Either[StorageError, VectorWriteResult] = {
    var rejected = 0
    var collapsed = 0
    val outcomes = scala.collection.mutable.Map.empty[String, KeyOutcome]
    def rejectKey(v: VectorRecord, code: String, detail: String): Unit = {
      reject(v, code, detail)
      rejected += 1
      // The first rejection of a key wins; a valid duplicate cannot turn it into a success.
      if (!outcomes.get(v.key).exists(_.isInstanceOf[KeyOutcome.Rejected]))
        outcomes.update(v.key, KeyOutcome.Rejected(code, detail))
    }
    val valid = records.filter { v =>
      precheck(v) match {
        case Some((code, detail)) => rejectKey(v, code, detail); false
        case None => true
      }
    }
    val prerejected = outcomes.keySet.toSet
    // Duplicates inside the load, resolved independently of input order. A key with any invalid
    // record is not written at all.
    val byKey = valid.groupBy(_.key)
    val unique = byKey.toVector.sortBy(_._1)(IdOrdering).flatMap { case (key, vs) =>
      if (prerejected.contains(key)) {
        vs.foreach(v =>
          rejectKey(v, RejectCode.ConflictingDuplicate, s"another record under key $key is invalid")
        )
        None
      } else if (vs.map(_.metadata).distinct.size > 1 || vs.map(_.data).distinct.size > 1) {
        vs.foreach(v =>
          rejectKey(
            v,
            RejectCode.ConflictingDuplicate,
            s"${vs.size} different records share key $key"
          )
        )
        None
      } else {
        collapsed += vs.size - 1
        Some(vs.head)
      }
    }
    var written = 0
    var unchanged = 0
    var refreshedCount = 0
    var requests = 0
    var fatal: Option[StorageError] = None
    // Keys being put again with their stored data and new metadata.
    val refreshing = scala.collection.mutable.Set.empty[String]

    def put(batch: Vector[VectorRecord]): Unit =
      if (fatal.isEmpty) {
        val outcome = retrier.run(_ => store.putVectors(bucket, spec.indexName, batch))
        requests += outcome.attempts
        outcome.result match {
          case Right(()) =>
            batch.foreach { v =>
              if (refreshing.contains(v.key)) {
                refreshedCount += 1
                outcomes.update(v.key, KeyOutcome.MetadataRefreshed)
              } else {
                written += 1
                outcomes.update(v.key, KeyOutcome.Written)
              }
            }
          case Left(e) if e.retryable =>
            batch.foreach(v =>
              rejectKey(
                v,
                RejectCode.RetriesExhausted,
                s"${e.code} after ${outcome.attempts} attempts"
              )
            )
          case Left(e) if !isPerVector(e) => fatal = Some(e)
          case Left(e) if batch.size == 1 =>
            rejectKey(batch.head, RejectCode.ServiceRejected, e.toString)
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
        rejectKey(
          v,
          RejectCode.Oversize,
          s"$bytes bytes exceed the request budget $payloadBudgetBytes"
        )
      case Batched.Batch(batch, _) =>
        readAll(batch.map(_.key))(ks => store.getMetadata(bucket, spec.indexName, ks)) match {
          case Left(e) if !e.retryable => fatal = Some(e)
          case Left(e) =>
            batch.foreach(v =>
              rejectKey(v, RejectCode.RetriesExhausted, s"existing-key read failed: $e")
            )
          case Right(existing) =>
            val found = existing.toMap
            val fresh = Vector.newBuilder[VectorRecord]
            val refresh = Vector.newBuilder[VectorRecord]
            batch.foreach { v =>
              found.get(v.key) match {
                case None => fresh += v
                case Some(m) if m == v.metadata.wire =>
                  unchanged += 1
                  outcomes.update(v.key, KeyOutcome.Unchanged)
                case Some(m) if VectorWriter.sameIdentity(m, v.metadata.wire) => refresh += v
                case Some(m) =>
                  val what =
                    if (m.get("modelVersion") != v.metadata.wire.get("modelVersion"))
                      "embedding model version differs"
                    else if (m.get("textHash") != v.metadata.wire.get("textHash"))
                      "text hash differs"
                    else "stored text identity differs"
                  rejectKey(v, RejectCode.ExistingConflict, s"$what; vectors are never overwritten")
              }
            }
            val toRefresh = refresh.result()
            // A refreshed key keeps its stored vector data: reuse what the caller read, read the
            // rest with data.
            val unread = toRefresh.map(_.key).filterNot(prefetched.contains)
            val more =
              if (unread.isEmpty) Right(Vector.empty[StoredVector])
              else readAll(unread)(ks => store.getVectors(bucket, spec.indexName, ks))
            more match {
              case Left(e) if !e.retryable => fatal = Some(e)
              case Left(e) =>
                toRefresh.foreach(v =>
                  rejectKey(v, RejectCode.RetriesExhausted, s"stored-vector read failed: $e")
                )
                val toWrite = fresh.result()
                if (toWrite.nonEmpty) put(toWrite)
              case Right(read) =>
                val data = prefetched ++ read.map(v => v.key -> v)
                // A key that vanished between the two reads is written as a new key.
                val reused = toRefresh.map(v => data.get(v.key).fold(v)(s => v.copy(data = s.data)))
                refreshing ++= toRefresh.map(_.key).filter(data.contains)
                val toWrite = fresh.result() ++ reused
                if (toWrite.nonEmpty) put(toWrite)
            }
        }
    }
    fatal.toLeft(
      VectorWriteResult(
        VectorWriteReport(written, unchanged, refreshedCount, collapsed, rejected, requests),
        outcomes.toMap
      )
    )
  }

  /** Reads `keys` in groups of at most 100 under the retry policy; the first failure wins. */
  private def readAll[A](keys: Vector[String])(
      call: Vector[String] => Either[StorageError, Vector[A]]
  ): Either[StorageError, Vector[A]] = {
    val reads = keys
      .grouped(ServiceLimits.S3VectorsGetBatchMax.value.toInt)
      .toVector
      .map(ks => retrier.run(_ => call(ks)).result)
    reads.collectFirst { case Left(e) => e }.toLeft(reads.collect { case Right(vs) => vs }.flatten)
  }
}

object VectorWriter {

  /**
   * The metadata keys naming a vector's text identity and its model. A stored vector is refreshed
   * only when every one of them is equal (the key already binds the first five through the `core`
   * chunk ID formula); any difference is EXISTING_CONFLICT.
   */
  val IdentityKeys: Vector[String] =
    Vector("entityId", "documentType", "summaryVersion", "chunkOrdinal", "textHash", "modelVersion")

  /** Whether stored and new wire metadata name the same text identity and model. */
  def sameIdentity(stored: Map[String, MetaValue], next: Map[String, MetaValue]): Boolean =
    IdentityKeys.forall(k => stored.get(k) == next.get(k))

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
