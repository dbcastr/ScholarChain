package scholarchain.storage.aws

import scala.jdk.CollectionConverters.*

import scholarchain.core.config.VectorDistanceMetric
import scholarchain.storage.aws.AwsErrors.CallKind
import scholarchain.storage.common.StorageError
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.vectors.{
  IndexOutcome,
  MetaValue,
  StoredVector,
  VectorFilter,
  VectorHit,
  VectorIndexSpec,
  VectorIndexes,
  VectorRecord,
  VectorStore
}
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.s3vectors.model.{
  CreateIndexRequest,
  DataType,
  DeleteVectorsRequest,
  DistanceMetric,
  GetIndexRequest,
  GetVectorBucketRequest,
  GetVectorsRequest,
  Index,
  MetadataConfiguration,
  PutInputVector,
  PutVectorsRequest,
  QueryVectorsRequest,
  VectorData
}

/**
 * [[VectorStore]] on Amazon S3 Vectors (AWS SDK v2).
 *
 *   - Request bounds are checked before sending, exactly as the fake checks them (PutVectors at
 *     most [[ServiceLimits.S3VectorsPutBatchMax]] vectors with distinct keys; GetVectors and
 *     DeleteVectors at most [[ServiceLimits.S3VectorsGetBatchMax]] keys; topK within
 *     1..[[ServiceLimits.S3VectorsTopKMax]]).
 *   - Metadata is sent as a Document of the compact wire metadata (no text); filters are the
 *     Document form of [[VectorFilter.toJson]].
 *   - `createIndex` maps ConflictException (index exists) to a describe and a spec comparison: the
 *     same spec is AlreadyExists, a different spec is a CONFLICT.
 *   - QueryVectors returns at most `topK` hits; continuation tokens are not followed.
 * The adapter does not retry; the [[VectorWriter]] wraps writes with the storage Retrier.
 */
final class AwsVectorStore(client: S3VectorsClient) extends VectorStore {

  def vectorBucketExists(bucket: String): Either[StorageError, Boolean] =
    AwsErrors.call("s3vectors:GetVectorBucket", CallKind.Read, AwsErrors.s3Vectors)(
      client.getVectorBucket(GetVectorBucketRequest.builder().vectorBucketName(bucket).build())
    ) match {
      case Right(_) => Right(true)
      case Left(StorageError.NotFound(_)) => Right(false)
      case Left(e) => Left(e)
    }

  def createIndexRequest(bucket: String, spec: VectorIndexSpec): CreateIndexRequest =
    CreateIndexRequest
      .builder()
      .vectorBucketName(bucket)
      .indexName(spec.indexName)
      .dataType(DataType.FLOAT32)
      .dimension(Integer.valueOf(spec.dimension))
      .distanceMetric(AwsVectorStore.sdkMetric(spec.distance))
      .metadataConfiguration(
        MetadataConfiguration.builder().nonFilterableMetadataKeys(
          spec.nonFilterableKeys.asJava
        ).build()
      )
      .build()

  def createIndex(bucket: String, spec: VectorIndexSpec): Either[StorageError, IndexOutcome] =
    VectorIndexSpec.validate(spec).left.map(StorageError.Invalid(_)).flatMap { _ =>
      AwsErrors.call("s3vectors:CreateIndex", CallKind.Write, AwsErrors.s3Vectors)(
        client.createIndex(createIndexRequest(bucket, spec))
      ) match {
        case Right(_) => Right(IndexOutcome.Created)
        case Left(StorageError.ConditionFailed(_)) =>
          getIndex(bucket, spec.indexName).flatMap {
            case Some(found) if VectorIndexes.sameSpec(found, spec) =>
              Right(IndexOutcome.AlreadyExists)
            case Some(found) =>
              Left(StorageError.Conflict(s"index ${spec.indexName} exists with $found"))
            case None =>
              Left(StorageError.Transient(s"index ${spec.indexName}: conflict but absent"))
          }
        case Left(e) => Left(e)
      }
    }

  def getIndex(bucket: String, indexName: String): Either[StorageError, Option[VectorIndexSpec]] =
    AwsErrors.call("s3vectors:GetIndex", CallKind.Read, AwsErrors.s3Vectors)(
      client.getIndex(
        GetIndexRequest.builder().vectorBucketName(bucket).indexName(indexName).build()
      )
    ) match {
      case Left(StorageError.NotFound(_)) => Right(None)
      case Left(e) => Left(e)
      case Right(r) =>
        AwsVectorStore.specOf(r.index()).map(Some(_)).left.map(m =>
          StorageError.Corrupt(s"index $indexName: $m")
        )
    }

  def putRequest(
      bucket: String,
      indexName: String,
      vectors: Vector[VectorRecord]
  ): Either[StorageError, PutVectorsRequest] = {
    val keys = vectors.map(_.key)
    if (vectors.isEmpty) Left(StorageError.Invalid("empty PutVectors request"))
    else if (vectors.size > ServiceLimits.S3VectorsPutBatchMax.value)
      Left(StorageError.LimitExceeded(
        s"${vectors.size} vectors > ${ServiceLimits.S3VectorsPutBatchMax.value} per request"
      ))
    else if (keys.distinct.size != keys.size)
      Left(StorageError.Invalid("duplicate keys in one PutVectors request"))
    else
      Right(
        PutVectorsRequest
          .builder()
          .vectorBucketName(bucket)
          .indexName(indexName)
          .vectors(vectors.map { v =>
            PutInputVector
              .builder()
              .key(v.key)
              .data(VectorData.fromFloat32(v.data.map(java.lang.Float.valueOf).asJava))
              .metadata(SdkCodecs.metadataDocument(v.metadata.wire))
              .build()
          }.asJava)
          .build()
      )
  }

  def putVectors(
      bucket: String,
      indexName: String,
      vectors: Vector[VectorRecord]
  ): Either[StorageError, Unit] =
    putRequest(bucket, indexName, vectors).flatMap(req =>
      AwsErrors.call("s3vectors:PutVectors", CallKind.Write, AwsErrors.s3Vectors)(
        client.putVectors(req)
      ).map(_ => ())
    )

  def getVectors(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Vector[StoredVector]] = get(bucket, indexName, keys, returnData = true)

  override def getMetadata(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Vector[(String, Map[String, MetaValue])]] =
    get(bucket, indexName, keys, returnData = false).map(_.map(v => v.key -> v.metadata))

  private def get(
      bucket: String,
      indexName: String,
      keys: Vector[String],
      returnData: Boolean
  ): Either[StorageError, Vector[StoredVector]] =
    if (keys.size > ServiceLimits.S3VectorsGetBatchMax.value)
      Left(StorageError.LimitExceeded(
        s"${keys.size} keys > ${ServiceLimits.S3VectorsGetBatchMax.value} per request"
      ))
    else if (keys.isEmpty) Right(Vector.empty)
    else
      AwsErrors.call("s3vectors:GetVectors", CallKind.Read, AwsErrors.s3Vectors)(
        client.getVectors(
          GetVectorsRequest
            .builder()
            .vectorBucketName(bucket)
            .indexName(indexName)
            .keys(keys.distinct.asJava)
            .returnData(java.lang.Boolean.valueOf(returnData))
            .returnMetadata(java.lang.Boolean.TRUE)
            .build()
        )
      ).flatMap { r =>
        SdkCodecs
          .sequence(r.vectors().asScala.toVector.map { v =>
            SdkCodecs.metadataFromDocument(v.metadata()).map { m =>
              val data =
                if (v.data() != null && v.data().hasFloat32)
                  v.data().float32().asScala.toVector.map(_.floatValue())
                else Vector.empty
              StoredVector(v.key(), data, m)
            }
          })
          .left
          .map(m => StorageError.Corrupt(s"$indexName: $m"))
      }

  def queryRequest(
      bucket: String,
      indexName: String,
      query: Vector[Float],
      topK: Int,
      filter: Option[VectorFilter]
  ): Either[StorageError, QueryVectorsRequest] =
    if (topK < 1 || topK > ServiceLimits.S3VectorsTopKMax.value)
      Left(StorageError.LimitExceeded(
        s"topK $topK outside 1..${ServiceLimits.S3VectorsTopKMax.value}"
      ))
    else {
      val b = QueryVectorsRequest
        .builder()
        .vectorBucketName(bucket)
        .indexName(indexName)
        .topK(Integer.valueOf(topK))
        .queryVector(VectorData.fromFloat32(query.map(java.lang.Float.valueOf).asJava))
        .returnMetadata(java.lang.Boolean.TRUE)
        .returnDistance(java.lang.Boolean.TRUE)
      Right(filter.fold(b)(f => b.filter(SdkCodecs.toDocument(VectorFilter.toJson(f)))).build())
    }

  def queryVectors(
      bucket: String,
      indexName: String,
      query: Vector[Float],
      topK: Int,
      filter: Option[VectorFilter]
  ): Either[StorageError, Vector[VectorHit]] =
    queryRequest(bucket, indexName, query, topK, filter).flatMap(req =>
      AwsErrors.call("s3vectors:QueryVectors", CallKind.BoundedQuery, AwsErrors.s3Vectors)(
        client.queryVectors(req)
      ).flatMap { r =>
        SdkCodecs
          .sequence(r.vectors().asScala.toVector.map { v =>
            for {
              m <- SdkCodecs.metadataFromDocument(v.metadata())
              d <- Option(v.distance()).map(_.doubleValue()).toRight(s"${v.key()}: no distance")
            } yield VectorHit(v.key(), d, m)
          })
          .left
          .map(m => StorageError.Corrupt(s"$indexName: $m"))
          .flatMap(hits =>
            if (hits.size > topK)
              Left(StorageError.Corrupt(s"$indexName: ${hits.size} hits for topK $topK"))
            else Right(hits)
          )
      }
    )

  def deleteVectors(
      bucket: String,
      indexName: String,
      keys: Vector[String]
  ): Either[StorageError, Unit] =
    if (keys.size > ServiceLimits.S3VectorsGetBatchMax.value)
      Left(StorageError.LimitExceeded("too many keys per delete"))
    else if (keys.isEmpty) Right(())
    else
      AwsErrors.call("s3vectors:DeleteVectors", CallKind.Write, AwsErrors.s3Vectors)(
        client.deleteVectors(
          DeleteVectorsRequest.builder().vectorBucketName(bucket).indexName(indexName).keys(
            keys.asJava
          ).build()
        )
      ).map(_ => ())
}

object AwsVectorStore {

  def sdkMetric(m: VectorDistanceMetric): DistanceMetric = DistanceMetric.fromValue(m.wire)

  /** The storage spec of a described index; unknown data types or metrics are errors. */
  def specOf(i: Index): Either[String, VectorIndexSpec] =
    for {
      _ <-
        if (i.dataType() == DataType.FLOAT32) Right(())
        else Left(s"data type ${i.dataTypeAsString()} is not float32")
      metric <- VectorDistanceMetric
        .fromWire(i.distanceMetricAsString())
        .toRight(s"distance metric ${i.distanceMetricAsString()} is not supported")
      dim <- Option(i.dimension()).map(_.intValue()).toRight("index has no dimension")
    } yield {
      val keys = Option(i.metadataConfiguration())
        .filter(_.hasNonFilterableMetadataKeys)
        .map(_.nonFilterableMetadataKeys().asScala.toVector.sorted)
        .getOrElse(Vector.empty)
      VectorIndexSpec(i.indexName(), dim, metric, keys)
    }
}
