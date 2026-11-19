package scholarchain.storage.aws

import scala.jdk.CollectionConverters.*

import scholarchain.storage.aws.AwsErrors.CallKind
import scholarchain.storage.common.StorageError
import scholarchain.storage.s3.{
  ListedObject,
  ObjectMetadata,
  ObjectStore,
  PutOutcome,
  S3Layout,
  S3Location,
  StoredObject
}
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.{
  ChecksumAlgorithm,
  GetObjectRequest,
  HeadObjectRequest,
  ListObjectsV2Request,
  PutObjectRequest
}

/**
 * [[ObjectStore]] on Amazon S3 (AWS SDK v2).
 *
 *   - `putIfAbsent` sends `If-None-Match: *` with the ScholarChain provenance as user metadata and
 *     the content hash as `x-amz-checksum-sha256`, so S3 rejects bytes that do not match the
 *     recorded hash. On 412 it reads the existing object's `sc-content-hash`: equal means
 *     AlreadyPresent, different is a Conflict. An existing object is never overwritten.
 *   - `get` and `getBytes` refuse objects larger than `maxObjectBytes` before reading the body;
 *     `get` refuses an object without `sc-*` provenance metadata (CORRUPT).
 *   - `list` and `listObjects` are one bounded ListObjectsV2 page (at most 1000 keys);
 *     `listObjects` keeps each key's `Size`, so readers can tell directory markers from data.
 * The adapter does not retry; wrap it with [[ObjectStore.retrying]].
 */
final class S3ObjectStore(client: S3Client, maxObjectBytes: Long) extends ObjectStore {
  require(
    maxObjectBytes >= 1 && maxObjectBytes <= S3ObjectStore.MaxObjectBytesCap,
    s"maxObjectBytes must be within 1..${S3ObjectStore.MaxObjectBytesCap}"
  )

  private def userMetadata(m: ObjectMetadata): java.util.Map[String, String] =
    m.headers.toMap.asJava

  def putRequest(
      location: S3Location,
      bytes: Array[Byte],
      metadata: ObjectMetadata
  ): Either[StorageError, PutObjectRequest] =
    for {
      _ <- S3Layout.checked(location.bucket, location.key).left.map(StorageError.LimitExceeded(_))
      _ <- ObjectMetadata.validate(metadata)
      _ <- ObjectStore.checkHash(bytes, metadata)
      checksum <- SdkCodecs.s3ChecksumSha256(metadata.contentHash).left.map(StorageError.Invalid(_))
    } yield PutObjectRequest
      .builder()
      .bucket(location.bucket)
      .key(location.key)
      .ifNoneMatch("*")
      .contentType(metadata.contentType)
      .contentLength(java.lang.Long.valueOf(bytes.length.toLong))
      .checksumAlgorithm(ChecksumAlgorithm.SHA256)
      .checksumSHA256(checksum)
      .metadata(userMetadata(metadata))
      .build()

  def putIfAbsent(
      location: S3Location,
      bytes: Array[Byte],
      metadata: ObjectMetadata
  ): Either[StorageError, PutOutcome] =
    putRequest(location, bytes, metadata).flatMap { req =>
      AwsErrors.call("s3:PutObject", CallKind.Write, AwsErrors.s3)(
        client.putObject(req, RequestBody.fromBytes(bytes))
      ) match {
        case Right(_) => Right(PutOutcome.Created)
        case Left(StorageError.ConditionFailed(_)) =>
          head(location).flatMap {
            case Some(existing) if existing.contentHash == metadata.contentHash =>
              Right(PutOutcome.AlreadyPresent)
            case Some(existing) =>
              Left(
                StorageError.Conflict(
                  s"${location.uri} exists with ${existing.contentHash}; refusing to overwrite " +
                    s"with ${metadata.contentHash}"
                )
              )
            case None =>
              Left(StorageError.Transient(s"${location.uri}: precondition failed but key absent"))
          } match {
            // An object without ScholarChain provenance under the key is a conflict and is never
            // replaced; the in-memory fake reports the same.
            case Left(StorageError.Corrupt(m)) =>
              Left(StorageError.Conflict(s"${location.uri} exists without provenance: $m"))
            case other => other
          }
        case Left(e) => Left(e)
      }
    }

  /** HEAD: a 404 (no such key) is None. S3 sends no error body on HEAD, so 404 is not split. */
  def head(location: S3Location): Either[StorageError, Option[ObjectMetadata]] =
    AwsErrors.call("s3:HeadObject", CallKind.Read, AwsErrors.s3)(
      client.headObject(
        HeadObjectRequest.builder().bucket(location.bucket).key(location.key).build()
      )
    ) match {
      case Left(StorageError.NotFound(_)) => Right(None)
      case Left(e) => Left(e)
      case Right(r) =>
        S3ObjectStore
          .provenance(r.metadata().asScala.toMap, r.contentType())
          .map(Some(_))
          .left
          .map(m => StorageError.Corrupt(s"${location.uri}: $m"))
    }

  private def fetch(
      op: String,
      location: S3Location,
      limit: Long
  ): Either[StorageError, Option[(Array[Byte], Map[String, String], String)]] = {
    val req = GetObjectRequest.builder().bucket(location.bucket).key(location.key).build()
    AwsErrors.call(op, CallKind.Read, AwsErrors.s3)(client.getObject(req)) match {
      case Left(StorageError.NotFound(m)) if !m.contains("NoSuchBucket") => Right(None)
      case Left(e) => Left(e)
      case Right(stream) =>
        try {
          val resp = stream.response()
          val length = Option(resp.contentLength()).map(_.longValue()).getOrElse(-1L)
          if (length < 0 || length > limit) {
            stream.abort()
            Left(StorageError.LimitExceeded(s"${location.uri} is $length bytes; limit $limit"))
          } else
            AwsErrors.call(op, CallKind.Read, AwsErrors.s3)(stream.readAllBytes()).flatMap { b =>
              if (b.length.toLong != length)
                Left(StorageError.Transient(s"${location.uri}: short read ${b.length}/$length"))
              else
                Right(Some((
                  b,
                  resp.metadata().asScala.toMap,
                  Option(resp.contentType()).getOrElse("")
                )))
            }
        } finally stream.close()
    }
  }

  def get(location: S3Location): Either[StorageError, Option[StoredObject]] =
    fetch("s3:GetObject", location, maxObjectBytes).flatMap {
      case None => Right(None)
      case Some((bytes, meta, contentType)) =>
        S3ObjectStore
          .provenance(meta, contentType)
          .left
          .map(m => StorageError.Corrupt(s"${location.uri}: $m"))
          .map(m => Some(StoredObject(location, bytes, m)))
    }

  def getBytes(location: S3Location, maxBytes: Long): Either[StorageError, Option[Array[Byte]]] =
    fetch("s3:GetObject", location, math.min(maxBytes, maxObjectBytes)).map(_.map(_._1))

  def list(bucket: String, prefix: String, maxKeys: Int): Either[StorageError, Vector[S3Location]] =
    listObjects(bucket, prefix, maxKeys).map(_.map(_.location))

  /** One ListObjectsV2 page, with the `Size` S3 returns for each key (None if S3 sent none). */
  override def listObjects(
      bucket: String,
      prefix: String,
      maxKeys: Int
  ): Either[StorageError, Vector[ListedObject]] =
    if (maxKeys < 1 || maxKeys > 1000) Left(StorageError.Invalid("maxKeys must be within 1..1000"))
    else
      AwsErrors.call("s3:ListObjectsV2", CallKind.Read, AwsErrors.s3)(
        client.listObjectsV2(
          ListObjectsV2Request.builder().bucket(bucket).prefix(prefix).maxKeys(maxKeys).build()
        )
      ).map(r =>
        r.contents().asScala.toVector.map(o =>
          ListedObject(S3Location(bucket, o.key()), Option(o.size()).map(_.longValue()))
        ).take(maxKeys)
      )
}

object S3ObjectStore {

  /** Self-imposed bound on one in-memory object read (not a service limit). */
  val MaxObjectBytesCap: Long = 512L * 1024 * 1024

  /** Rebuilds ScholarChain provenance from S3 user metadata (keys arrive lower-cased). */
  def provenance(meta: Map[String, String], contentType: String): Either[String, ObjectMetadata] = {
    val m = meta.map { case (k, v) => k.toLowerCase(java.util.Locale.ROOT) -> v }
    for {
      hash <- m.get("sc-content-hash").toRight("sc-content-hash metadata missing")
      schema <- m.get("sc-schema-version").toRight("sc-schema-version metadata missing")
      run <- m.get("sc-run-id").toRight("sc-run-id metadata missing")
      refs <- m.get("sc-source-refs").toRight("sc-source-refs metadata missing")
      om = ObjectMetadata(
        hash,
        schema,
        run,
        Option(contentType).getOrElse(""),
        refs.split(",", -1).toVector
      )
      _ <- ObjectMetadata.validate(om).left.map(_.message)
    } yield om
  }
}
