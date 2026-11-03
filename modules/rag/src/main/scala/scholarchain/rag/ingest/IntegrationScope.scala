package scholarchain.rag.ingest

import scholarchain.core.config.S3VectorsConfig
import scholarchain.core.ids.IdOrdering
import scholarchain.storage.common.StorageError
import scholarchain.storage.s3.{
  ObjectMetadata, ObjectStore, PutOutcome, S3Location, S3Zone, StoredObject
}
import scholarchain.storage.vectors.{
  IndexOutcome,
  MetaValue,
  StoredVector,
  VectorFilter,
  VectorHit,
  VectorIndexCatalog,
  VectorIndexSpec,
  VectorMetadata,
  VectorRecord,
  VectorStore
}

/**
 * The run scope of one opt-in integration ingestion, `it-<token>` (token: 8 to 32 lowercase
 * alphanumerics, random per run). Everything the run writes is inside it:
 *
 *   - text objects under `semantic-context/it-<token>/<it-index>/run=<runId>/<chunkId>.json` in the
 *     configured semantic-context bucket (never the deployment's `semantic-context/<index>/...`
 *     documents: a production index name never starts with `it-`, because the catalog requires the
 *     five production base names);
 *   - vectors only in the `it-*` integration indexes ([[IntegrationScope.catalog]]: `it-` plus the
 *     production index name, with `s3Vectors.dimension`, `s3Vectors.distanceMetric` and storage's
 *     non-filterable keys). Those five indexes are Terraform resources the run only describes; it
 *     creates and deletes no index.
 */
final case class IntegrationScope private (scope: String) {

  /** Key prefix of every text object of the run (ends with `/`). */
  def textPrefix: String = s"${S3Zone.SemanticContext.prefix}/$scope/"

  /** The run-scoped location function for storage's `SemanticTextStore`. */
  def locate(textBucket: String): (String, String, String) => Either[String, S3Location] =
    (index, runId, chunkId) =>
      if (!index.startsWith(IntegrationScope.IndexPrefix))
        Left(s"index $index is not an integration index")
      else Right(S3Location(textBucket, s"$textPrefix$index/run=$runId/$chunkId.json"))
}

object IntegrationScope {
  val IndexPrefix = "it-"
  private val TokenGrammar = "[a-z0-9]{8,32}"

  def of(token: String): Either[String, IntegrationScope] =
    if (token != null && token.matches(TokenGrammar)) Right(IntegrationScope(s"it-$token"))
    else Left("integration scope token must be 8-32 lowercase alphanumerics")

  /** A fresh random scope (16 hex characters of a random UUID). */
  def random(): IntegrationScope =
    IntegrationScope(s"it-${java.util.UUID.randomUUID().toString.replace("-", "").take(16)}")

  /**
   * The `it-*` catalog: every production document type routed to `it-<production index>` with the
   * configured dimension and distance metric and storage's non-filterable keys.
   */
  def catalog(
      production: VectorIndexCatalog,
      cfg: S3VectorsConfig
  ): Either[String, VectorIndexCatalog] = {
    val specs = production.byDocumentType.toVector.sortBy(_._1)(IdOrdering).map { case (t, s) =>
      t -> VectorIndexSpec(
        s"$IndexPrefix${s.indexName}",
        cfg.dimension,
        cfg.distanceMetric,
        VectorMetadata.NonFilterableKeys
      )
    }
    specs.map(_._2).distinct.map(VectorIndexSpec.validate).collectFirst { case Left(e) =>
      e
    } match {
      case Some(e) => Left(e)
      case None => Right(VectorIndexCatalog(specs.toMap))
    }
  }
}

/**
 * Every object and vector the scoped run writes, recorded BEFORE the write so a failed run can
 * still be cleaned. Recording refuses anything outside the scope (another bucket, a key outside
 * [[IntegrationScope.textPrefix]], a non-`it-*` index, another vector bucket) and anything beyond
 * the bounds, so the guarded ports below refuse the write itself.
 */
final class ScopedWrites(
    val scope: IntegrationScope,
    val textBucket: String,
    val vectorBucket: String,
    maxObjects: Int,
    maxVectors: Int
) {
  private val objects0 = scala.collection.mutable.LinkedHashSet.empty[S3Location]
  private val vectors0 = scala.collection.mutable.LinkedHashSet.empty[(String, String, String)]

  def objects: Vector[S3Location] = synchronized(objects0.toVector)
  def vectors: Vector[(String, String, String)] = synchronized(vectors0.toVector)

  private def refuse(m: String) = Left(StorageError.Invalid(s"scoped write refused: $m"))

  def inScope(l: S3Location): Boolean =
    l.bucket == textBucket && l.key.startsWith(scope.textPrefix) &&
      !l.key.split("/", -1).exists(seg => seg.isEmpty || seg.forall(_ == '.'))

  def recordObject(l: S3Location): Either[StorageError, Unit] = synchronized {
    if (!inScope(l)) refuse(s"${l.uri} is outside s3://$textBucket/${scope.textPrefix}")
    else if (!objects0.contains(l) && objects0.size >= maxObjects)
      refuse(s"object bound $maxObjects reached")
    else { objects0 += l; Right(()) }
  }

  def recordVectors(
      bucket: String,
      index: String,
      keys: Vector[String]
  ): Either[StorageError, Unit] = synchronized {
    val fresh = keys.distinct.filterNot(k => vectors0.contains((bucket, index, k)))
    if (bucket != vectorBucket) refuse(s"vector bucket $bucket is not $vectorBucket")
    else if (!index.startsWith(IntegrationScope.IndexPrefix))
      refuse(s"index $index is not an integration index")
    else if (vectors0.size + fresh.size > maxVectors) refuse(s"vector bound $maxVectors reached")
    else { fresh.foreach(k => vectors0 += ((bucket, index, k))); Right(()) }
  }
}

/** Object-store port whose writes are recorded first and confined to the scope; reads pass. */
final class ScopedObjectStore(inner: ObjectStore, writes: ScopedWrites) extends ObjectStore {
  def putIfAbsent(
      location: S3Location,
      bytes: Array[Byte],
      metadata: ObjectMetadata
  ): Either[StorageError, PutOutcome] =
    writes.recordObject(location).flatMap(_ => inner.putIfAbsent(location, bytes, metadata))
  def get(location: S3Location): Either[StorageError, Option[StoredObject]] = inner.get(location)
  def head(location: S3Location): Either[StorageError, Option[ObjectMetadata]] =
    inner.head(location)
  def list(bucket: String, prefix: String, maxKeys: Int): Either[StorageError, Vector[S3Location]] =
    inner.list(bucket, prefix, maxKeys)
  def getBytes(location: S3Location, maxBytes: Long): Either[StorageError, Option[Array[Byte]]] =
    inner.getBytes(location, maxBytes)
}

/**
 * S3 Vectors port whose writes are recorded first and confined to `it-*` indexes of the configured
 * vector bucket. It creates no index and deletes nothing (cleanup goes through [[ScopedCleanup]]);
 * reads pass through.
 */
final class ScopedVectorStore(inner: VectorStore, writes: ScopedWrites) extends VectorStore {
  private def refuse(m: String) = Left(StorageError.Invalid(s"scoped write refused: $m"))

  def vectorBucketExists(bucket: String): Either[StorageError, Boolean] =
    inner.vectorBucketExists(bucket)
  def createIndex(bucket: String, spec: VectorIndexSpec): Either[StorageError, IndexOutcome] =
    refuse(s"the integration run creates no index (${spec.indexName} is a Terraform resource)")
  def getIndex(bucket: String, indexName: String): Either[StorageError, Option[VectorIndexSpec]] =
    inner.getIndex(bucket, indexName)
  def putVectors(
      bucket: String,
      indexName: String,
      vectors: Vector[VectorRecord]
  ): Either[StorageError, Unit] =
    writes.recordVectors(bucket, indexName, vectors.map(_.key)).flatMap(_ =>
      inner.putVectors(bucket, indexName, vectors)
    )
  def getVectors(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Vector[StoredVector]] = inner.getVectors(bucket, indexName, keys)
  override def getMetadata(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Vector[(String, Map[String, MetaValue])]] =
    inner.getMetadata(bucket, indexName, keys)
  def queryVectors(
      bucket: String,
      indexName: String,
      query: Vector[Float],
      topK: Int,
      filter: Option[VectorFilter]
  ): Either[StorageError, Vector[VectorHit]] =
    inner.queryVectors(bucket, indexName, query, topK, filter)
  def deleteVectors(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Unit] =
    refuse("deletes go through ScopedCleanup")
}

/**
 * Deletion of S3 objects the scoped run wrote. storage's `ObjectStore` port has no delete
 * operation, so rag cannot implement this over storage's ports; the AWS implementation is requested
 * from storage-engineer (the in-memory fake's `deleteForTest` backs the offline tests).
 */
trait ObjectDeleter {

  /** Deletes at most 1000 keys of one bucket; the number deleted, or why not. */
  def deleteObjects(bucket: String, keys: Vector[String]): Either[StorageError, Int]
}

final case class CleanupReport(objectsDeleted: Int, vectorsDeleted: Int, failures: Vector[String])

/**
 * Deletes exactly what a scoped run recorded. Every call refuses (INVALID, nothing deleted) an
 * object that was not recorded or lies outside the scope, and a vector that was not recorded or
 * lies outside an `it-*` index; objects go in groups of at most 1000 keys, vectors 100.
 */
object ScopedCleanup {
  private def refuse(m: String) = Left(StorageError.Invalid(s"cleanup refused: $m"))

  def deleteObjects(
      writes: ScopedWrites,
      deleter: ObjectDeleter,
      bucket: String,
      keys: Vector[String]
  ): Either[StorageError, Int] = {
    val recorded = writes.objects.toSet
    if (keys.isEmpty) Right(0)
    else if (keys.size > 1000) refuse("at most 1000 keys per call")
    else
      keys.find(k => !recorded.contains(S3Location(bucket, k))) match {
        case Some(k) => refuse(s"s3://$bucket/$k was not written by ${writes.scope.scope}")
        case None =>
          keys.find(k => !writes.inScope(S3Location(bucket, k))) match {
            case Some(k) => refuse(s"s3://$bucket/$k is outside ${writes.scope.scope}")
            case None => deleter.deleteObjects(bucket, keys)
          }
      }
  }

  def deleteVectors(
      writes: ScopedWrites,
      store: VectorStore,
      bucket: String,
      index: String,
      keys: Vector[String]
  ): Either[StorageError, Int] = {
    val recorded = writes.vectors.toSet
    if (!index.startsWith(IntegrationScope.IndexPrefix))
      refuse(s"index $index is not an integration index")
    else if (keys.size > 100) refuse("at most 100 keys per call")
    else
      keys.find(k => !recorded.contains((bucket, index, k))) match {
        case Some(k) => refuse(s"vector $k in $index was not written by ${writes.scope.scope}")
        case None => if (keys.isEmpty) Right(0)
          else store.deleteVectors(bucket, index, keys).map(_ =>
            keys.size
          )
      }
  }

  /** Deletes every recorded object and vector; failures are reported, never thrown. */
  def run(writes: ScopedWrites, deleter: ObjectDeleter, vectors: VectorStore): CleanupReport = {
    val failures = Vector.newBuilder[String]
    var objs, vecs = 0
    writes.objects.groupBy(_.bucket).toVector.sortBy(_._1).foreach { case (bucket, locs) =>
      locs.map(_.key).grouped(1000).foreach { keys =>
        deleteObjects(writes, deleter, bucket, keys) match {
          case Right(n) => objs += n
          case Left(e) => failures += e.toString
        }
      }
    }
    writes.vectors.groupBy(v => (v._1, v._2)).toVector.sortBy(_._1).foreach { case ((b, i), vs) =>
      vs.map(_._3).grouped(100).foreach { keys =>
        deleteVectors(writes, vectors, b, i, keys) match {
          case Right(n) => vecs += n
          case Left(e) => failures += e.toString
        }
      }
    }
    CleanupReport(objs, vecs, failures.result())
  }
}
