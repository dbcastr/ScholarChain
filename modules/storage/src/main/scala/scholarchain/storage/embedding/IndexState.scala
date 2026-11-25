package scholarchain.storage.embedding

import scholarchain.core.ids.{ContentHash, IdOrdering}
import scholarchain.storage.common.{Retrier, StorageError}
import scholarchain.storage.dynamodb.{ArtifactRecord, ArtifactRegistryRepository, WriteOutcome}
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.vectors.{MetaValue, VectorIndexCatalog, VectorIndexSpec, VectorStore}

/** Embedding model version labels: a model ID with its version, as recorded in vector metadata. */
object ModelVersions {
  private val Grammar = "[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}"
  def isValid(v: String): Boolean = v != null && v.matches(Grammar)
}

/** Result of binding an index to an embedding model. */
sealed abstract class BindingOutcome extends Product with Serializable
object BindingOutcome {
  case object Bound extends BindingOutcome
  final case class AlreadyBound(firstRunId: String) extends BindingOutcome
}

/**
 * One configured index and the model its binding record names. `boundModel = None` means the index
 * is unbound: no writer has bound it yet, and the first write binds it.
 */
final case class IndexModelBinding(indexName: String, boundModel: Option[String])

/**
 * One configured index whose binding refuses the expected model: it is bound to `boundModel`, or to
 * the expected model with another dimension, distance metric or non-filterable key set (`reason`).
 */
final case class IndexModelMismatch(indexName: String, boundModel: String, reason: String)

/** Why [[VectorIndexBinder.checkModel]] refused a configured index catalog. */
sealed abstract class ModelBindingCheckError extends Product with Serializable {
  def message: String

  /** The same failure as a [[StorageError]], for callers that report storage errors uniformly. */
  def toStorageError: StorageError
  override def toString: String = message
}

object ModelBindingCheckError {

  /** The expected model label is not a valid model version label. */
  final case class InvalidModel(expectedModel: String) extends ModelBindingCheckError {
    def message: String = s"model version '$expectedModel' is malformed"
    def toStorageError: StorageError = StorageError.Invalid(message)
  }

  /** These indexes are bound to another model (or binding): querying them would mix models. */
  final case class Mismatched(
      expectedModel: String,
      vectorBucket: String,
      indexes: Vector[IndexModelMismatch]
  ) extends ModelBindingCheckError {
    def message: String =
      s"vector indexes in $vectorBucket refuse model $expectedModel: " +
        indexes.map(m => s"${m.indexName} (${m.reason})").mkString("; ")
    def toStorageError: StorageError = StorageError.Conflict(message)
  }

  /** A binding record could not be read (fail closed: the check does not pass). */
  final case class Unreadable(indexName: String, cause: StorageError)
      extends ModelBindingCheckError {
    def message: String = s"binding of $indexName could not be read: $cause"
    def toStorageError: StorageError = cause
  }
}

/**
 * Binds each vector index to exactly one embedding model version, dimension, distance metric and
 * non-filterable key set, with an immutable ArtifactRegistry record `vector-index-binding/<index>`
 * / `<vector bucket>` written put-if-absent. The first writer binds; every later writer with the
 * same binding sees AlreadyBound; a writer with another model (or dimension, metric, keys) gets
 * CONFLICT before it writes a single vector. This closes the race the per-key existing check leaves
 * open (two writers reading "absent" at the same time): the DynamoDB conditional write serializes
 * them. Changing the model means a new versioned index name.
 */
final class VectorIndexBinder(artifacts: ArtifactRegistryRepository, vectorBucket: String) {
  val SchemaVersion = "vector-index-binding-v1"
  val Producer = "storage.vector-index-binding"
  private val bound = scala.collection.concurrent.TrieMap.empty[(String, String), BindingOutcome]

  def artifactName(spec: VectorIndexSpec): String = s"vector-index-binding/${spec.indexName}"

  def bindingHash(spec: VectorIndexSpec, modelVersion: String): String =
    ContentHash.ofText(
      Vector(
        modelVersion,
        spec.dimension.toString,
        spec.distance.wire,
        spec.nonFilterableKeys.sorted(IdOrdering).mkString(",")
      ).mkString("\u0000")
    )

  /** Binds `spec` to `modelVersion` (first writer wins); cached per binder once bound. */
  def bind(
      spec: VectorIndexSpec,
      modelVersion: String,
      runId: String
  ): Either[StorageError, BindingOutcome] =
    if (!ModelVersions.isValid(modelVersion))
      Left(StorageError.Invalid(s"model version '$modelVersion' is malformed"))
    else
      bound.get((spec.indexName, modelVersion)) match {
        case Some(o) => Right(o)
        case None =>
          val record = ArtifactRecord(
            artifactName(spec),
            vectorBucket,
            runId,
            s"s3vectors://$vectorBucket/${spec.indexName}",
            bindingHash(spec, modelVersion),
            SchemaVersion,
            s"$Producer:$modelVersion"
          )
          val outcome = artifacts.put(record) match {
            case Right(WriteOutcome.Created) => Right(BindingOutcome.Bound)
            case Right(WriteOutcome.Unchanged) => Right(BindingOutcome.AlreadyBound(runId))
            case Left(_: StorageError.Conflict) =>
              artifacts.get(record.artifactName, record.version).flatMap {
                case Some(existing)
                    if existing.contentHash == record.contentHash &&
                      existing.producer == record.producer =>
                  Right(BindingOutcome.AlreadyBound(existing.runId))
                case Some(existing) =>
                  Left(StorageError.Conflict(
                    s"index ${spec.indexName} in $vectorBucket is bound to " +
                      s"${existing.producer.stripPrefix(s"$Producer:")} (${existing.contentHash}); " +
                      s"refusing $modelVersion: a new model needs a new index version"
                  ))
                case None =>
                  Left(StorageError.Transient(s"binding of ${spec.indexName}: conflict but absent"))
              }
            case Left(e) => Left(e)
          }
          outcome.foreach(o => bound.update((spec.indexName, modelVersion), o))
          outcome
      }

  /**
   * Read-only: the model version named by the binding record of `spec` in this binder's vector
   * bucket, or None when the index is unbound. Never writes and never caches (a binding written by
   * another process after a previous call is seen). A record whose producer does not name a valid
   * model version is CORRUPT.
   */
  def boundModel(spec: VectorIndexSpec): Either[StorageError, Option[String]] =
    bindingRecord(spec).flatMap {
      case None => Right(None)
      case Some(r) => modelOf(spec, r).map(Some(_))
    }

  /**
   * The startup check for runtime readers (rag, services): every index of `catalog` must be unbound
   * or bound to `expectedModel` with the catalog's dimension, distance metric and non-filterable
   * keys. Read-only. Returns every index with its bound model when the check passes; otherwise
   * Mismatched naming each refusing index (all indexes are read first), or Unreadable for the first
   * binding that could not be read when no index refuses. An unbound index passes: the first write
   * binds it.
   */
  def checkModel(
      catalog: VectorIndexCatalog,
      expectedModel: String
  ): Either[ModelBindingCheckError, Vector[IndexModelBinding]] =
    if (!ModelVersions.isValid(expectedModel))
      Left(ModelBindingCheckError.InvalidModel(expectedModel))
    else {
      val reads = catalog.indexes.map { spec =>
        spec -> bindingRecord(spec).flatMap {
          case None => Right(None)
          case Some(record) => modelOf(spec, record).map(model => Some(record -> model))
        }
      }
      val mismatches = reads.collect {
        case (spec, Right(Some((_, model)))) if model != expectedModel =>
          IndexModelMismatch(spec.indexName, model, s"bound to model $model")
        case (spec, Right(Some((record, model))))
            if record.contentHash != bindingHash(spec, expectedModel) =>
          IndexModelMismatch(
            spec.indexName,
            model,
            s"bound to model $model with another dimension, distance metric or key set"
          )
      }
      if (mismatches.nonEmpty)
        Left(ModelBindingCheckError.Mismatched(expectedModel, vectorBucket, mismatches))
      else
        reads.collectFirst { case (spec, Left(e)) =>
          ModelBindingCheckError.Unreadable(spec.indexName, e)
        } match {
          case Some(e) => Left(e)
          case None => Right(reads.collect { case (spec, Right(r)) =>
              IndexModelBinding(spec.indexName, r.map(_._2))
            })
        }
    }

  private def bindingRecord(spec: VectorIndexSpec): Either[StorageError, Option[ArtifactRecord]] =
    artifacts.get(artifactName(spec), vectorBucket)

  private def modelOf(spec: VectorIndexSpec, r: ArtifactRecord): Either[StorageError, String] = {
    val prefix = s"$Producer:"
    val model = r.producer.stripPrefix(prefix)
    if (r.producer.startsWith(prefix) && ModelVersions.isValid(model)) Right(model)
    else
      Left(StorageError.Corrupt(
        s"binding of ${spec.indexName} in $vectorBucket names no model version (${r.producer})"
      ))
  }
}

/** What the vector index already holds for one text unit under one model. */
sealed abstract class UnitState extends Product with Serializable
object UnitState {

  /** No vector under the key: embed it. */
  case object Absent extends UnitState

  /** The key holds this text hash under this model: skip, never re-embed. */
  case object Unchanged extends UnitState

  /** The key holds another text hash or another model: never embedded again, never overwritten. */
  final case class Conflict(detail: String) extends UnitState
}

/** One unit to check: its key, text hash and the model it would be embedded with. */
final case class UnitKey(chunkId: String, textHash: String, modelVersion: String)

/**
 * The storage-side skip-unchanged check: before any embedding call, the caller (rag's pipeline, the
 * enqueuer and the worker) asks which units the index already holds with the same
 * `(textHash, modelVersion)`. Reads metadata only (GetVectors without data, at most 100 keys a
 * call, retried under the storage policy). A key is content-derived, so changed text has a new key
 * and is Absent; the same key with another model version is a Conflict (that index is bound to
 * another model).
 */
final class EmbeddingIndexState(store: VectorStore, bucket: String, retrier: Retrier) {

  def check(
      spec: VectorIndexSpec,
      units: Vector[UnitKey]
  ): Either[StorageError, Map[String, UnitState]] = {
    val keys = units.map(_.chunkId).distinct
    val reads = keys
      .grouped(ServiceLimits.S3VectorsGetBatchMax.value.toInt)
      .toVector
      .map(ks => retrier.run(_ => store.getMetadata(bucket, spec.indexName, ks)).result)
    reads.collectFirst { case Left(e) => e } match {
      case Some(e) => Left(e)
      case None =>
        val stored = reads.collect { case Right(vs) => vs }.flatten.toMap
        Right(units.map { u =>
          u.chunkId ->
            (stored.get(u.chunkId) match {
              case None => UnitState.Absent
              case Some(m) =>
                val hash = m.get("textHash").collect { case MetaValue.Str(s) => s }
                val model = m.get("modelVersion").collect { case MetaValue.Str(s) => s }
                if (hash.contains(u.textHash) && model.contains(u.modelVersion)) UnitState.Unchanged
                else if (!hash.contains(u.textHash))
                  UnitState.Conflict(s"key holds text ${hash.getOrElse("?")}, not ${u.textHash}")
                else
                  UnitState.Conflict(
                    s"key holds an embedding of model ${model.getOrElse("?")}, not ${u.modelVersion}"
                  )
            })
        }.toMap)
    }
  }
}
