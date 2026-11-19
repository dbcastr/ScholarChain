package scholarchain.storage.s3

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.{ContentHash, RunId, VersionLabel}
import scholarchain.storage.common.StorageError
import scholarchain.storage.limits.ServiceLimits

/**
 * Provenance carried as S3 user metadata on every object ScholarChain writes. `contentHash` is the
 * SHA-256 of the object bytes; `sourceRefs` names the upstream records or files (bounded by the S3
 * user-metadata limit; long lists belong inside the object body).
 */
final case class ObjectMetadata(
    contentHash: String,
    schemaVersion: String,
    runId: String,
    contentType: String,
    sourceRefs: Vector[String]
) {

  /** The header form an adapter sends (`x-amz-meta-` prefix added by the SDK). */
  def headers: Vector[(String, String)] = Vector(
    "sc-content-hash" -> contentHash,
    "sc-schema-version" -> schemaVersion,
    "sc-run-id" -> runId,
    "sc-source-refs" -> sourceRefs.mkString(",")
  )

  /** User-metadata bytes as S3 counts them (UTF-8 keys plus values). */
  def userMetadataBytes: Int =
    headers.map { case (k, v) =>
      ("x-amz-meta-" + k).getBytes(StandardCharsets.UTF_8).length +
        v.getBytes(StandardCharsets.UTF_8).length
    }.sum
}

object ObjectMetadata {

  def validate(m: ObjectMetadata): Either[StorageError, Unit] =
    if (!ContentHash.isValid(m.contentHash))
      Left(StorageError.Invalid(s"content hash '${m.contentHash}' is not sha256:<hex64>"))
    else if (!VersionLabel.isValid(m.schemaVersion))
      Left(StorageError.Invalid(s"schema version '${m.schemaVersion}' is not a version label"))
    else if (!RunId.isValid(m.runId))
      Left(StorageError.Invalid(s"run ID '${m.runId}' is malformed"))
    else if (m.sourceRefs.isEmpty || m.sourceRefs.exists(r => r.trim.isEmpty || r.contains(",")))
      Left(StorageError.Invalid("source references must be non-empty and free of ','"))
    else if (m.userMetadataBytes > ServiceLimits.S3UserMetadataMaxBytes.value)
      Left(
        StorageError.LimitExceeded(
          s"user metadata is ${m.userMetadataBytes} bytes; S3 allows " +
            s"${ServiceLimits.S3UserMetadataMaxBytes.value}"
        )
      )
    else Right(())
}

final case class StoredObject(location: S3Location, bytes: Array[Byte], metadata: ObjectMetadata) {
  def text: String = new String(bytes, StandardCharsets.UTF_8)
}

/**
 * One entry of a bounded listing: the key and the size in bytes that S3 ListObjectsV2 reports for
 * it (`None` when the store behind the port does not report sizes).
 */
final case class ListedObject(location: S3Location, size: Option[Long]) {

  /**
   * An S3 directory marker: a zero-byte object whose key ends with `/`, as Hadoop's S3A connector,
   * Spark and `hadoop fs` create for directories (Hadoop 3.4 keeps them by default). A marker holds
   * no data. A key ending in `/` with a non-zero or unknown size is not a marker (fail closed).
   */
  def isDirectoryMarker: Boolean = location.key.endsWith("/") && size.contains(0L)
}

/**
 * The data objects of one bounded listing, with directory markers set aside.
 *
 * `objects` are the listed entries that are not directory markers, in key order. `markers` is the
 * number of directory markers dropped: entries at or below the listed prefix that satisfy
 * [[ListedObject.isDirectoryMarker]]. `truncated` is true when the raw listing returned `maxKeys`
 * entries, **counting markers**: a full page means more keys may exist, whatever their kind, so a
 * reader must refuse the directory rather than judge it from a partial view (fail closed).
 */
final case class DataListing(objects: Vector[ListedObject], markers: Int, truncated: Boolean)

object DataListing {

  /** One bounded sized listing of `prefix`, with its directory markers set aside. */
  def list(
      store: ObjectStore,
      bucket: String,
      prefix: String,
      maxKeys: Int
  ): Either[StorageError, DataListing] =
    store.listObjects(bucket, prefix, maxKeys).map { raw =>
      val (markers, data) =
        raw.partition(o => o.location.key.startsWith(prefix) && o.isDirectoryMarker)
      DataListing(data, markers.size, raw.size >= maxKeys)
    }
}

/** Result of an idempotent put. */
sealed abstract class PutOutcome extends Product with Serializable
object PutOutcome {

  /** The object did not exist and was written. */
  case object Created extends PutOutcome

  /** The object already existed with the same content hash; nothing was written. */
  case object AlreadyPresent extends PutOutcome
}

/**
 * Object-store port (S3). Writes are put-if-absent: an adapter sends `If-None-Match: *`; on 412 it
 * reads the existing object's `sc-content-hash` and returns `AlreadyPresent` when it equals the new
 * hash, or `Conflict` otherwise. An existing object is never overwritten.
 */
trait ObjectStore {
  def putIfAbsent(
      location: S3Location,
      bytes: Array[Byte],
      metadata: ObjectMetadata
  ): Either[StorageError, PutOutcome]

  def get(location: S3Location): Either[StorageError, Option[StoredObject]]

  def head(location: S3Location): Either[StorageError, Option[ObjectMetadata]]

  /**
   * Keys under a prefix, in key order, at most `maxKeys` (bounded listing). Directory markers (see
   * [[ListedObject.isDirectoryMarker]]) are listed like any other key.
   */
  def list(bucket: String, prefix: String, maxKeys: Int): Either[StorageError, Vector[S3Location]]

  /**
   * As [[list]], with each object's size as ListObjectsV2 reports it, so a reader can tell a
   * directory marker from data. The default (for wrappers that do not forward it) reports no size,
   * so no entry is ever taken for a marker there (fail closed). The S3 adapter, the in-memory fake
   * and [[ObjectStore.retrying]] report sizes.
   */
  def listObjects(
      bucket: String,
      prefix: String,
      maxKeys: Int
  ): Either[StorageError, Vector[ListedObject]] =
    list(bucket, prefix, maxKeys).map(_.map(ListedObject(_, None)))

  /**
   * The raw bytes of an object that was not written by ScholarChain (for example a Spark export
   * part file), without requiring `sc-*` metadata. An object larger than `maxBytes` is refused with
   * LIMIT_EXCEEDED before its body is read. The caller verifies the bytes against an external
   * record (the Spark load-export manifest's sha256 and byte length).
   */
  def getBytes(location: S3Location, maxBytes: Long): Either[StorageError, Option[Array[Byte]]]
}

object ObjectStore {

  /**
   * Retries every call of `store` under `retrier` (THROTTLED and TRANSIENT only). Put-if-absent
   * stays idempotent under retry: a first attempt whose response was lost makes the retry see 412,
   * and the hash comparison returns AlreadyPresent.
   */
  def retrying(store: ObjectStore, retrier: scholarchain.storage.common.Retrier): ObjectStore =
    new ObjectStore {
      def putIfAbsent(
          location: S3Location,
          bytes: Array[Byte],
          metadata: ObjectMetadata
      ): Either[StorageError, PutOutcome] =
        retrier.run(_ => store.putIfAbsent(location, bytes, metadata)).result
      def get(location: S3Location): Either[StorageError, Option[StoredObject]] =
        retrier.run(_ => store.get(location)).result
      def head(location: S3Location): Either[StorageError, Option[ObjectMetadata]] =
        retrier.run(_ => store.head(location)).result
      def list(
          bucket: String,
          prefix: String,
          maxKeys: Int
      ): Either[StorageError, Vector[S3Location]] =
        retrier.run(_ => store.list(bucket, prefix, maxKeys)).result
      override def listObjects(
          bucket: String,
          prefix: String,
          maxKeys: Int
      ): Either[StorageError, Vector[ListedObject]] =
        retrier.run(_ => store.listObjects(bucket, prefix, maxKeys)).result
      def getBytes(
          location: S3Location,
          maxBytes: Long
      ): Either[StorageError, Option[Array[Byte]]] =
        retrier.run(_ => store.getBytes(location, maxBytes)).result
    }

  /** Checks the metadata hash against the bytes before any write. */
  def checkHash(bytes: Array[Byte], metadata: ObjectMetadata): Either[StorageError, Unit] = {
    val actual = ContentHash.ofBytes(bytes)
    if (actual == metadata.contentHash) Right(())
    else Left(StorageError.Invalid(s"metadata hash ${metadata.contentHash} != bytes hash $actual"))
  }

  /** Reads an object and verifies its bytes against its recorded content hash. */
  def getVerified(store: ObjectStore, location: S3Location): Either[StorageError, StoredObject] =
    store.get(location).flatMap {
      case None => Left(StorageError.NotFound(s"${location.uri} does not exist"))
      case Some(o) =>
        val actual = ContentHash.ofBytes(o.bytes)
        if (actual == o.metadata.contentHash) Right(o)
        else
          Left(
            StorageError.Corrupt(
              s"${location.uri}: bytes hash $actual != recorded ${o.metadata.contentHash}"
            )
          )
    }
}

/**
 * In-memory S3 with the semantics the adapters rely on: put-if-absent with hash comparison,
 * user-metadata size limit, key length limit, bounded prefix listing, and existing buckets only.
 */
final class InMemoryObjectStore(buckets: Set[String]) extends ObjectStore {
  private val objects = scala.collection.mutable.TreeMap.empty[(String, String), StoredObject]
  private val foreign = scala.collection.mutable.TreeMap.empty[(String, String), Array[Byte]]
  private val injected = scala.collection.mutable.Queue.empty[StorageError]
  private var puts = 0

  /** Number of objects actually written (not counting AlreadyPresent no-ops). */
  def writeCount: Int = synchronized(puts)
  def size: Int = synchronized(objects.size)

  /** The next calls (any operation) fail with these errors, in order. */
  def injectFailures(errors: StorageError*): Unit = synchronized { injected.enqueueAll(errors); () }

  /**
   * Test hook: an object written by another producer (Spark), with no `sc-*` metadata. Readable
   * only through `getBytes` and `list`, as on S3, where `get` refuses it for missing provenance.
   */
  def putForeignForTest(location: S3Location, bytes: Array[Byte]): Unit = synchronized {
    foreign.update((location.bucket, location.key), bytes.clone()); ()
  }

  /**
   * Test hook: the directory marker S3A or `hadoop fs` leaves for `dirKey`, as S3 stores it: a
   * zero-byte object, without `sc-*` metadata, whose key is `dirKey` with a trailing `/`.
   */
  def putDirectoryMarkerForTest(bucket: String, dirKey: String): Unit =
    putForeignForTest(S3Location(bucket, dirKey.stripSuffix("/") + "/"), Array.emptyByteArray)

  private def requireBucket(b: String): Either[StorageError, Unit] =
    if (buckets.contains(b)) Right(()) else Left(StorageError.NotFound(s"bucket '$b' not found"))

  private def nextInjected(): Either[StorageError, Unit] =
    if (injected.nonEmpty) Left(injected.dequeue()) else Right(())

  def putIfAbsent(
      location: S3Location,
      bytes: Array[Byte],
      metadata: ObjectMetadata
  ): Either[StorageError, PutOutcome] = synchronized {
    for {
      _ <- nextInjected()
      _ <- requireBucket(location.bucket)
      _ <- S3Layout.checked(location.bucket, location.key).left.map(StorageError.LimitExceeded(_))
      _ <- ObjectMetadata.validate(metadata)
      _ <- ObjectStore.checkHash(bytes, metadata)
      outcome <- objects.get((location.bucket, location.key)) match {
        case Some(existing) if existing.metadata.contentHash == metadata.contentHash =>
          Right(PutOutcome.AlreadyPresent)
        case Some(existing) =>
          Left(
            StorageError.Conflict(
              s"${location.uri} exists with ${existing.metadata.contentHash}; " +
                s"refusing to overwrite with ${metadata.contentHash}"
            )
          )
        case None if foreign.contains((location.bucket, location.key)) =>
          Left(StorageError.Conflict(s"${location.uri} exists without ScholarChain provenance"))
        case None =>
          objects.update(
            (location.bucket, location.key),
            StoredObject(location, bytes.clone(), metadata)
          )
          puts += 1
          Right(PutOutcome.Created)
      }
    } yield outcome
  }

  def get(location: S3Location): Either[StorageError, Option[StoredObject]] = synchronized {
    nextInjected().flatMap(_ => requireBucket(location.bucket)).flatMap { _ =>
      if (foreign.contains((location.bucket, location.key)))
        Left(StorageError.Corrupt(s"${location.uri} has no ScholarChain provenance metadata"))
      else
        Right(objects.get((location.bucket, location.key)).map(o =>
          o.copy(bytes = o.bytes.clone())
        ))
    }
  }

  /**
   * As the S3 adapter: HEAD carries no error body, so a missing bucket and a missing key are both a
   * 404 and both None; an object without `sc-*` provenance metadata is CORRUPT.
   */
  def head(location: S3Location): Either[StorageError, Option[ObjectMetadata]] = synchronized {
    nextInjected().flatMap { _ =>
      if (!buckets.contains(location.bucket)) Right(None)
      else if (foreign.contains((location.bucket, location.key)))
        Left(StorageError.Corrupt(s"${location.uri} has no ScholarChain provenance metadata"))
      else Right(objects.get((location.bucket, location.key)).map(_.metadata))
    }
  }

  def list(bucket: String, prefix: String, maxKeys: Int): Either[StorageError, Vector[S3Location]] =
    listObjects(bucket, prefix, maxKeys).map(_.map(_.location))

  /**
   * As ListObjectsV2: keys in key order with their byte sizes. A directory marker is modelled as S3
   * returns it: a key ending in `/` with size 0 (see [[putDirectoryMarkerForTest]]).
   */
  override def listObjects(
      bucket: String,
      prefix: String,
      maxKeys: Int
  ): Either[StorageError, Vector[ListedObject]] =
    synchronized {
      if (maxKeys < 1 || maxKeys > 1000)
        Left(StorageError.Invalid("maxKeys must be within 1..1000"))
      else
        nextInjected().flatMap(_ => requireBucket(bucket)).map(_ =>
          (objects.keySet ++ foreign.keySet).iterator
            .filter { case (b, k) => b == bucket && k.startsWith(prefix) }
            .take(maxKeys)
            .map { case (b, k) =>
              val bytes = foreign.get((b, k)).orElse(objects.get((b, k)).map(_.bytes))
              ListedObject(S3Location(b, k), bytes.map(_.length.toLong))
            }
            .toVector
        )
    }

  def getBytes(location: S3Location, maxBytes: Long): Either[StorageError, Option[Array[Byte]]] =
    synchronized {
      nextInjected().flatMap(_ => requireBucket(location.bucket)).flatMap { _ =>
        val k = (location.bucket, location.key)
        foreign.get(k).orElse(objects.get(k).map(_.bytes)) match {
          case None => Right(None)
          case Some(b) if b.length.toLong > maxBytes =>
            Left(StorageError.LimitExceeded(s"${location.uri} is ${b.length} bytes > $maxBytes"))
          case Some(b) => Right(Some(b.clone()))
        }
      }
    }

  /**
   * Test hook: remove one object (the fake counterpart of the integration suite's scoped cleanup;
   * the [[ObjectStore]] port itself has no delete). True when an object was removed.
   */
  def deleteForTest(location: S3Location): Boolean = synchronized {
    objects.remove((location.bucket, location.key)).isDefined
  }

  /** Test hook: replace stored bytes without updating metadata (simulates corruption). */
  def corruptForTest(location: S3Location, bytes: Array[Byte]): Unit = synchronized {
    objects.get((location.bucket, location.key)).foreach(o =>
      objects.update((location.bucket, location.key), o.copy(bytes = bytes))
    )
  }
}
