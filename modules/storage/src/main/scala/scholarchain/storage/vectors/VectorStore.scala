package scholarchain.storage.vectors

import scholarchain.core.config.VectorDistanceMetric
import scholarchain.core.ids.IdOrdering
import scholarchain.storage.common.StorageError
import scholarchain.storage.limits.ServiceLimits

/** A stored vector as returned by GetVectors: metadata in wire form (decode with fromWire). */
final case class StoredVector(key: String, data: Vector[Float], metadata: Map[String, MetaValue])

final case class VectorHit(key: String, distance: Double, metadata: Map[String, MetaValue])

sealed abstract class IndexOutcome extends Product with Serializable
object IndexOutcome {
  case object Created extends IndexOutcome
  case object AlreadyExists extends IndexOutcome
}

/**
 * S3 Vectors port. Production buckets and indexes are created by Terraform (infra-engineer);
 * `createIndex` is idempotent (same spec: AlreadyExists, different spec: Conflict) and is used by
 * local runs and by the bounded integration suite on its own run-scoped index. `deleteVectors`
 * exists only for that suite's cleanup of keys it wrote itself.
 */
trait VectorStore {

  /** Describe a vector bucket: true when it exists. Buckets are created by Terraform only. */
  def vectorBucketExists(bucket: String): Either[StorageError, Boolean]
  def createIndex(bucket: String, spec: VectorIndexSpec): Either[StorageError, IndexOutcome]
  def getIndex(bucket: String, indexName: String): Either[StorageError, Option[VectorIndexSpec]]
  def putVectors(
      bucket: String,
      indexName: String,
      vectors: Vector[VectorRecord]
  ): Either[StorageError, Unit]
  def getVectors(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Vector[StoredVector]]

  /**
   * Stored metadata of existing keys (absent keys are omitted), at most 100 keys a call. Used by
   * the writer's existing-key check and the skip-unchanged check; the SDK adapter asks the service
   * not to return the vector data.
   */
  def getMetadata(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Vector[(String, Map[String, MetaValue])]] =
    getVectors(bucket, indexName, keys).map(_.map(v => v.key -> v.metadata))

  def queryVectors(
      bucket: String,
      indexName: String,
      query: Vector[Float],
      topK: Int,
      filter: Option[VectorFilter]
  ): Either[StorageError, Vector[VectorHit]]
  def deleteVectors(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Unit]
}

/**
 * In-memory S3 Vectors with the service rules the writer relies on: request size limits (500 per
 * put, 100 per get or delete, topK <= 100), duplicate keys in one request rejected, dimension and
 * finiteness checks, metadata budgets, whole-request failure on any invalid vector (so callers must
 * isolate the bad one), upsert on existing keys, exact nearest-neighbour search with filters, and
 * injectable failures for retry tests.
 */
final class InMemoryVectorStore(buckets: Set[String]) extends VectorStore {
  private val indexes = scala.collection.mutable.Map.empty[(String, String), VectorIndexSpec]
  private val data =
    scala.collection.mutable.Map.empty[(String, String), scala.collection.mutable.Map[
      String,
      StoredVector
    ]]
  private val injected = scala.collection.mutable.Queue.empty[StorageError]
  private var putRequests = 0
  private var vectorsWritten = 0

  def putRequestCount: Int = synchronized(putRequests)
  def vectorWriteCount: Int = synchronized(vectorsWritten)
  def size(bucket: String, index: String): Int =
    synchronized(data.get((bucket, index)).map(_.size).getOrElse(0))
  private val injectedReads = scala.collection.mutable.Queue.empty[StorageError]

  /** The next PutVectors calls fail with these errors, in order. */
  def injectFailures(errors: StorageError*): Unit = synchronized { injected.enqueueAll(errors); () }

  /** The next GetVectors or QueryVectors calls fail with these errors, in order. */
  def injectReadFailures(errors: StorageError*): Unit =
    synchronized { injectedReads.enqueueAll(errors); () }

  private def injectedError(): Option[StorageError] =
    if (injected.nonEmpty) Some(injected.dequeue()) else None

  private def injectedReadError(): Option[StorageError] =
    if (injectedReads.nonEmpty) Some(injectedReads.dequeue()) else None

  private def index(bucket: String, name: String): Either[StorageError, VectorIndexSpec] =
    if (!buckets.contains(bucket)) Left(StorageError.NotFound(s"vector bucket '$bucket'"))
    else indexes.get((bucket, name)).toRight(StorageError.NotFound(s"index '$name'"))

  def vectorBucketExists(bucket: String): Either[StorageError, Boolean] =
    synchronized(Right(buckets.contains(bucket)))

  def createIndex(bucket: String, spec: VectorIndexSpec): Either[StorageError, IndexOutcome] =
    synchronized {
      if (!buckets.contains(bucket)) Left(StorageError.NotFound(s"vector bucket '$bucket'"))
      else
        VectorIndexSpec.validate(spec) match {
          case Left(m) => Left(StorageError.Invalid(m))
          case Right(()) =>
            indexes.get((bucket, spec.indexName)) match {
              // As the adapter: the service keeps non-filterable keys as a set, so the order of
              // the keys in a request does not make a different index.
              case Some(existing) if VectorIndexes.sameSpec(existing, spec) =>
                Right(IndexOutcome.AlreadyExists)
              case Some(existing) =>
                Left(StorageError.Conflict(s"index ${spec.indexName} exists with $existing"))
              case None =>
                indexes.update((bucket, spec.indexName), spec)
                data.update((bucket, spec.indexName), scala.collection.mutable.Map.empty)
                Right(IndexOutcome.Created)
            }
        }
    }

  def getIndex(bucket: String, indexName: String): Either[StorageError, Option[VectorIndexSpec]] =
    synchronized {
      if (!buckets.contains(bucket)) Left(StorageError.NotFound(s"vector bucket '$bucket'"))
      else Right(indexes.get((bucket, indexName)))
    }

  private def validateOne(spec: VectorIndexSpec, v: VectorRecord): Option[String] =
    if (v.key.isEmpty || v.key.length > ServiceLimits.S3VectorsKeyMaxLength.value)
      Some(s"key length of '${v.key}'")
    else if (v.data.size != spec.dimension)
      Some(s"${v.key}: dimension ${v.data.size} != ${spec.dimension}")
    else if (v.data.exists(f => f.isNaN || f.isInfinite)) Some(s"${v.key}: non-finite value")
    else if (spec.distance == VectorDistanceMetric.Cosine && v.data.forall(_ == 0f))
      Some(s"${v.key}: zero vector under cosine")
    else {
      val wire = v.metadata.wire
      val filterable = wire.filterNot { case (k, _) => spec.nonFilterableKeys.contains(k) }
      if (
        VectorMetadata.jsonBytes(filterable) > ServiceLimits.S3VectorsFilterableMetadataBytes.value
      )
        Some(s"${v.key}: filterable metadata too large")
      else if (VectorMetadata.jsonBytes(wire) > ServiceLimits.S3VectorsTotalMetadataBytes.value)
        Some(s"${v.key}: metadata too large")
      else if (wire.size > ServiceLimits.S3VectorsMetadataKeysMax.value)
        Some(s"${v.key}: too many metadata keys")
      else None
    }

  def putVectors(
      bucket: String,
      indexName: String,
      vectors: Vector[VectorRecord]
  ): Either[StorageError, Unit] = synchronized {
    putRequests += 1
    injectedError() match {
      case Some(e) => Left(e)
      case None =>
        index(bucket, indexName).flatMap { spec =>
          val keys = vectors.map(_.key)
          if (vectors.isEmpty) Left(StorageError.Invalid("empty PutVectors request"))
          else if (vectors.size > ServiceLimits.S3VectorsPutBatchMax.value)
            Left(StorageError.LimitExceeded(
              s"${vectors.size} vectors > ${ServiceLimits.S3VectorsPutBatchMax.value} per request"
            ))
          else if (keys.distinct.size != keys.size)
            Left(StorageError.Invalid("duplicate keys in one PutVectors request"))
          else
            vectors.flatMap(validateOne(spec, _)).headOption match {
              case Some(m) => Left(StorageError.Invalid(m))
              case None =>
                val m = data((bucket, indexName))
                vectors.foreach(v => m.update(v.key, StoredVector(v.key, v.data, v.metadata.wire)))
                vectorsWritten += vectors.size
                Right(())
            }
        }
    }
  }

  def getVectors(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Vector[StoredVector]] =
    synchronized {
      injectedReadError() match {
        case Some(e) => Left(e)
        case None =>
          index(bucket, indexName).flatMap { _ =>
            if (keys.size > ServiceLimits.S3VectorsGetBatchMax.value)
              Left(StorageError.LimitExceeded(
                s"${keys.size} keys > ${ServiceLimits.S3VectorsGetBatchMax.value} per request"
              ))
            else Right(keys.distinct.flatMap(k => data((bucket, indexName)).get(k)))
          }
      }
    }

  def queryVectors(
      bucket: String,
      indexName: String,
      query: Vector[Float],
      topK: Int,
      filter: Option[VectorFilter]
  ): Either[StorageError, Vector[VectorHit]] = synchronized {
    injectedReadError() match {
      case Some(e) => Left(e)
      case None =>
        index(bucket, indexName).flatMap { spec =>
          if (topK < 1 || topK > ServiceLimits.S3VectorsTopKMax.value)
            Left(StorageError.LimitExceeded(
              s"topK $topK outside 1..${ServiceLimits.S3VectorsTopKMax.value}"
            ))
          else if (query.size != spec.dimension)
            Left(StorageError.Invalid(s"query dimension ${query.size} != ${spec.dimension}"))
          else {
            val hits = data((bucket, indexName)).values.toVector
              .filter(v => filter.forall(VectorFilter.matches(_, v.metadata)))
              .map(v =>
                VectorHit(
                  v.key,
                  InMemoryVectorStore.distance(spec.distance, query, v.data),
                  v.metadata
                )
              )
              .sortBy(h => (h.distance, h.key))(Ordering.Tuple2(
                Ordering.Double.TotalOrdering,
                IdOrdering
              ))
              .take(topK)
            Right(hits)
          }
        }
    }
  }

  def deleteVectors(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Unit] = synchronized {
    index(bucket, indexName).flatMap { _ =>
      if (keys.size > ServiceLimits.S3VectorsGetBatchMax.value)
        Left(StorageError.LimitExceeded("too many keys per delete"))
      else { keys.foreach(k => data((bucket, indexName)).remove(k)); Right(()) }
    }
  }
}

/** Whether index creation is permitted where an index is missing. */
sealed abstract class IndexProvisioning extends Product with Serializable
object IndexProvisioning {

  /**
   * Deployed environments: indexes are Terraform resources; a missing index is NOT_FOUND, never
   * created by application code.
   */
  case object DescribeOnly extends IndexProvisioning

  /** Local runs and fakes: create a missing index from the catalog spec. */
  case object CreateIfMissing extends IndexProvisioning
}

/**
 * Describe-or-create for vector buckets and indexes. The bucket is always describe-only. An
 * existing index must have exactly the catalog spec (dimension, metric, non-filterable keys): a
 * different spec is a CONFLICT, because an index is bound to one embedding model and changing it
 * requires a new versioned index name.
 */
object VectorIndexes {

  def ensure(
      store: VectorStore,
      bucket: String,
      spec: VectorIndexSpec,
      provisioning: IndexProvisioning
  ): Either[StorageError, IndexOutcome] =
    for {
      _ <- VectorIndexSpec.validate(spec).left.map(StorageError.Invalid(_))
      exists <- store.vectorBucketExists(bucket)
      _ <-
        if (exists) Right(())
        else Left(StorageError.NotFound(s"vector bucket '$bucket' does not exist (Terraform)"))
      existing <- store.getIndex(bucket, spec.indexName)
      outcome <- existing match {
        case Some(found) if VectorIndexes.sameSpec(found, spec) => Right(IndexOutcome.AlreadyExists)
        case Some(found) =>
          Left(StorageError.Conflict(s"index ${spec.indexName} exists with $found, expected $spec"))
        case None =>
          provisioning match {
            case IndexProvisioning.DescribeOnly =>
              Left(StorageError.NotFound(
                s"index ${spec.indexName} does not exist in $bucket; indexes are provisioned by Terraform"
              ))
            case IndexProvisioning.CreateIfMissing => store.createIndex(bucket, spec)
          }
      }
    } yield outcome

  /** Spec equality with the non-filterable key set compared as a set. */
  def sameSpec(a: VectorIndexSpec, b: VectorIndexSpec): Boolean =
    a.indexName == b.indexName && a.dimension == b.dimension && a.distance == b.distance &&
      a.nonFilterableKeys.toSet == b.nonFilterableKeys.toSet
}

object InMemoryVectorStore {
  def distance(metric: VectorDistanceMetric, a: Vector[Float], b: Vector[Float]): Double =
    metric match {
      case VectorDistanceMetric.Euclidean =>
        math.sqrt(a.indices.map(i => math.pow((a(i) - b(i)).toDouble, 2)).sum)
      case VectorDistanceMetric.Cosine =>
        val dot = a.indices.map(i => a(i).toDouble * b(i)).sum
        val na = math.sqrt(a.map(x => x.toDouble * x).sum)
        val nb = math.sqrt(b.map(x => x.toDouble * x).sum)
        if (na == 0 || nb == 0) 1.0 else 1.0 - dot / (na * nb)
    }
}
