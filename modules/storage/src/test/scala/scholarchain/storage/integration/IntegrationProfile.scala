package scholarchain.storage.integration

import scala.jdk.CollectionConverters.*

import scholarchain.storage.aws.{
  AwsClientSet,
  AwsClientSpec,
  AwsClients,
  AwsCypherExecutor,
  AwsDynamoStore,
  AwsErrors,
  AwsVectorStore,
  HttpClientBounds,
  S3ObjectStore
}
import scholarchain.storage.aws.AwsErrors.CallKind
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{DynamoTableNames, LogicalTable}
import scholarchain.storage.neptune.CypherExecutor
import scholarchain.storage.s3.{ObjectStore, S3Location}
import scholarchain.storage.vectors.VectorStore
import software.amazon.awssdk.auth.credentials.{AwsCredentialsProvider, ProfileCredentialsProvider}
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.{AttributeValue, DeleteItemRequest}
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.{
  Delete, DeleteObjectRequest, DeleteObjectsRequest, ObjectIdentifier
}
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.s3vectors.model.DeleteVectorsRequest

/**
 * Opt-in profile of the bounded AWS storage integration suite.
 *
 * Enabled only when the enable variable is exactly "1" and both the profile-name and Region
 * variables are present and well formed. Each target is optional and its tests are skipped when its
 * variable is unset: the S3 bucket, an ArtifactRegistry-shaped DynamoDB table, a vector bucket plus
 * a run-agnostic integration index (name starting `it-`), and a Neptune reader endpoint. All
 * targets are Terraform resources; the suite creates none. This code reads only these variable
 * names; signing material is resolved by the SDK's named-profile provider and never handled here.
 * Every bound has a hard cap the variables cannot raise.
 */
final case class IntegrationProfile(
    awsProfile: String,
    region: String,
    runScope: String,
    bucket: Option[String],
    table: Option[String],
    vectorBucket: Option[String],
    vectorIndex: Option[String],
    neptuneReader: Option[String],
    maxObjects: Int,
    maxItems: Int,
    maxVectors: Int,
    maxSeconds: Int
)

object IntegrationProfile {
  val EnableVar = "SCHOLARCHAIN_STORAGE_IT"
  val ProfileVar = "SCHOLARCHAIN_STORAGE_IT_PROFILE"
  val RegionVar = "SCHOLARCHAIN_STORAGE_IT_REGION"
  val BucketVar = "SCHOLARCHAIN_STORAGE_IT_BUCKET"
  val TableVar = "SCHOLARCHAIN_STORAGE_IT_TABLE"
  val VectorBucketVar = "SCHOLARCHAIN_STORAGE_IT_VECTOR_BUCKET"
  val VectorIndexVar = "SCHOLARCHAIN_STORAGE_IT_VECTOR_INDEX"
  val NeptuneReaderVar = "SCHOLARCHAIN_STORAGE_IT_NEPTUNE_READER"

  /** Variable names the suite reads; build-engineer forwards them to the forked JVM. */
  val AllVars: Vector[String] = Vector(
    EnableVar,
    ProfileVar,
    RegionVar,
    BucketVar,
    TableVar,
    VectorBucketVar,
    VectorIndexVar,
    NeptuneReaderVar
  )

  val MaxObjectsCap = 20
  val MaxItemsCap = 50
  val MaxVectorsCap = 20
  val MaxSecondsCap = 300

  /** Dimension and metric the Terraform-provisioned integration index must have. */
  val VectorDimension = 4

  private val ProfileGrammar = "[A-Za-z0-9_-]{1,64}"
  private val RegionGrammar = "[a-z]{2}(-[a-z]+)+-[0-9]"
  private val ScopeGrammar = "[a-z0-9]{8,32}"
  private val BucketGrammar = "[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]"
  private val TableGrammar = "[A-Za-z0-9_.-]{3,255}"
  private val ItIndexGrammar = "it-[a-z0-9-]{1,50}-v[1-9][0-9]*"
  private val HostGrammar = "[A-Za-z0-9][A-Za-z0-9.-]{0,251}[A-Za-z0-9]"

  /** None when disabled (the default); Left when enabled but incomplete or malformed. */
  def fromVariables(
      vars: Map[String, String],
      scope: String
  ): Either[String, Option[IntegrationProfile]] =
    if (!vars.get(EnableVar).contains("1")) Right(None)
    else {
      def opt(name: String, grammar: String): Either[String, Option[String]] =
        vars.get(name).filter(_.nonEmpty) match {
          case None => Right(None)
          case Some(v) if v.matches(grammar) => Right(Some(v))
          case Some(_) => Left(s"$name is malformed")
        }
      val profile = vars.get(ProfileVar).filter(_.matches(ProfileGrammar))
      val region = vars.get(RegionVar).filter(_.matches(RegionGrammar))
      if (profile.isEmpty) Left(s"$EnableVar=1 but $ProfileVar is missing or malformed")
      else if (region.isEmpty) Left(s"$EnableVar=1 but $RegionVar is missing or malformed")
      else if (!scope.matches(ScopeGrammar)) Left("run scope must be 8-32 lowercase alphanumerics")
      else
        for {
          bucket <- opt(BucketVar, BucketGrammar)
          table <- opt(TableVar, TableGrammar)
          vb <- opt(VectorBucketVar, BucketGrammar)
          vi <- opt(VectorIndexVar, ItIndexGrammar)
          nr <- opt(NeptuneReaderVar, HostGrammar)
          _ <-
            if (vb.isDefined == vi.isDefined) Right(())
            else Left(s"$VectorBucketVar and $VectorIndexVar must be set together")
        } yield Some(
          IntegrationProfile(
            profile.get,
            region.get,
            s"it-$scope",
            bucket,
            table,
            vb,
            vi,
            nr,
            MaxObjectsCap,
            MaxItemsCap,
            MaxVectorsCap,
            MaxSecondsCap
          )
        )
    }

  /** Small pool, short timeouts: the suite makes a few dozen calls at most. */
  val httpBounds: HttpClientBounds =
    HttpClientBounds.of(4, 5000, 20000, 5000, 60000L, 30000, 15000).toOption.get
}

/**
 * The cleanup surface the suite needs. Each delete refuses anything outside the run scope or not
 * recorded as written by this run, so cleanup cannot touch data it did not create.
 */
trait ScopedCleanup {
  def deleteObject(created: CreatedResources, location: S3Location): Either[StorageError, Unit]

  /** Deletes up to 1000 recorded, in-scope keys of one bucket; returns how many were deleted. */
  def deleteObjects(
      created: CreatedResources,
      bucket: String,
      keys: Vector[String]
  ): Either[StorageError, Int]
  def deleteArtifactItem(
      created: CreatedResources,
      artifactName: String,
      version: String
  ): Either[StorageError, Unit]
  def deleteVectors(
      created: CreatedResources,
      bucket: String,
      index: String,
      keys: Vector[String]
  ): Either[StorageError, Unit]
}

/**
 * What the suite wrote, recorded before each write so a failed run can still be cleaned, and capped
 * so the suite cannot exceed its bounds: recording beyond a cap throws before the write happens.
 */
final class CreatedResources(val scope: String, maxObjects: Int, maxItems: Int, maxVectors: Int) {
  private val objects0 = scala.collection.mutable.LinkedHashSet.empty[S3Location]
  private val items0 = scala.collection.mutable.LinkedHashSet.empty[(String, String)]
  private val vectors0 = scala.collection.mutable.LinkedHashSet.empty[(String, String, String)]

  def objects: Vector[S3Location] = synchronized(objects0.toVector)
  def items: Vector[(String, String)] = synchronized(items0.toVector)
  def vectors: Vector[(String, String, String)] = synchronized(vectors0.toVector)

  def inScope(s: String): Boolean = s.contains(scope)

  def recordObject(l: S3Location): Unit = synchronized {
    require(inScope(l.key), s"object key ${l.key} is outside $scope")
    require(objects0.contains(l) || objects0.size < maxObjects, s"object bound $maxObjects reached")
    objects0 += l; ()
  }

  def recordItem(artifactName: String, version: String): Unit = synchronized {
    require(inScope(artifactName), s"item $artifactName is outside $scope")
    require(
      items0.contains(artifactName -> version) || items0.size < maxItems,
      s"item bound $maxItems reached"
    )
    items0 += (artifactName -> version); ()
  }

  def recordVector(bucket: String, index: String, key: String): Unit = synchronized {
    require(index.startsWith("it-"), s"index $index is not an integration index")
    require(
      vectors0.contains((bucket, index, key)) || vectors0.size < maxVectors,
      s"vector bound $maxVectors reached"
    )
    vectors0 += ((bucket, index, key)); ()
  }
}

/** SDK-backed ports for the suite. */
final case class AwsPorts(
    objects: Option[ObjectStore],
    dynamo: Option[AwsDynamoStore],
    vectors: Option[VectorStore],
    graph: Option[CypherExecutor],
    cleanup: ScopedCleanup,
    clients: AwsClientSet
)

object AwsPorts {

  /** The named-profile credentials of the profile (resolved by the SDK when first used). */
  def forProfile(p: IntegrationProfile): Either[String, AwsPorts] =
    build(p, ProfileCredentialsProvider.builder().profileName(p.awsProfile).build())

  /** Builds every configured adapter from explicit Region and credentials; no network call. */
  def build(p: IntegrationProfile, credentials: AwsCredentialsProvider): Either[String, AwsPorts] =
    AwsClientSpec.of(p.region, credentials, IntegrationProfile.httpBounds).flatMap { spec =>
      val s3 = p.bucket.map(_ => AwsClients.s3(spec))
      val ddb = p.table.map(_ => AwsClients.dynamoDb(spec))
      val vec = p.vectorBucket.map(_ => AwsClients.s3Vectors(spec))
      val nep = p.neptuneReader match {
        case None => Right(None)
        case Some(h) => AwsClients.neptuneData(spec, h, 8182).map(Some(_))
      }
      nep.map { neptune =>
        val all = Vector(s3, ddb, vec, neptune).flatten
        AwsPorts(
          s3.map(c => new S3ObjectStore(c, 1024L * 1024)),
          ddb.zip(p.table).map { case (c, t) =>
            new AwsDynamoStore(c, DynamoTableNames(Map(LogicalTable.ArtifactRegistry -> t)))
          },
          vec.map(new AwsVectorStore(_)),
          neptune.map(new AwsCypherExecutor(_)),
          new SdkScopedCleanup(s3, ddb.zip(p.table), vec),
          AwsClientSet.of(all)
        )
      }
    }
}

/** Deletes only recorded, in-scope resources, one call each, through the SDK. */
final class SdkScopedCleanup(
    s3: Option[S3Client],
    ddb: Option[(DynamoDbClient, String)],
    vectors: Option[S3VectorsClient]
) extends ScopedCleanup {

  private def refuse(m: String) = Left(StorageError.Invalid(s"cleanup refused: $m"))

  def deleteObject(created: CreatedResources, location: S3Location): Either[StorageError, Unit] =
    if (!created.objects.contains(location) || !created.inScope(location.key))
      refuse(s"${location.uri} was not written by ${created.scope}")
    else
      s3.toRight(StorageError.NotFound("no S3 client")).flatMap(c =>
        AwsErrors.call("s3:DeleteObject", CallKind.Write, AwsErrors.s3)(
          c.deleteObject(
            DeleteObjectRequest.builder().bucket(location.bucket).key(location.key).build()
          )
        ).map(_ => ())
      )

  def deleteObjects(
      created: CreatedResources,
      bucket: String,
      keys: Vector[String]
  ): Either[StorageError, Int] = {
    val recorded = created.objects.toSet
    if (keys.isEmpty) Right(0)
    else if (keys.size > 1000) refuse("at most 1000 keys per DeleteObjects")
    else if (keys.exists(k => !recorded.contains(S3Location(bucket, k)) || !created.inScope(k)))
      refuse(s"an object in $bucket was not written by ${created.scope}")
    else
      s3.toRight(StorageError.NotFound("no S3 client")).flatMap(c =>
        AwsErrors.call("s3:DeleteObjects", CallKind.Write, AwsErrors.s3)(
          c.deleteObjects(
            DeleteObjectsRequest
              .builder()
              .bucket(bucket)
              .delete(
                Delete.builder().objects(
                  keys.map(k => ObjectIdentifier.builder().key(k).build()).asJava
                ).quiet(java.lang.Boolean.FALSE).build()
              )
              .build()
          )
        ).flatMap { r =>
          if (r.hasErrors && !r.errors().isEmpty)
            Left(StorageError.Transient(s"DeleteObjects: ${r.errors().size()} keys not deleted"))
          else Right(r.deleted().size())
        }
      )
  }

  def deleteArtifactItem(
      created: CreatedResources,
      artifactName: String,
      version: String
  ): Either[StorageError, Unit] =
    if (!created.items.contains(artifactName -> version) || !created.inScope(artifactName))
      refuse(s"item $artifactName was not written by ${created.scope}")
    else
      ddb.toRight(StorageError.NotFound("no DynamoDB client")).flatMap { case (c, table) =>
        AwsErrors.call("dynamodb:DeleteItem", CallKind.Write, AwsErrors.dynamoDb)(
          c.deleteItem(
            DeleteItemRequest
              .builder()
              .tableName(table)
              .key(
                Map(
                  "artifactName" -> AttributeValue.fromS(artifactName),
                  "version" -> AttributeValue.fromS(version)
                ).asJava
              )
              .build()
          )
        ).map(_ => ())
      }

  def deleteVectors(
      created: CreatedResources,
      bucket: String,
      index: String,
      keys: Vector[String]
  ): Either[StorageError, Unit] = {
    val recorded = created.vectors.toSet
    if (!index.startsWith("it-")) refuse(s"index $index is not an integration index")
    else if (keys.exists(k => !recorded.contains((bucket, index, k))))
      refuse("a key was not written by this run")
    else if (keys.isEmpty) Right(())
    else
      vectors.toRight(StorageError.NotFound("no S3 Vectors client")).flatMap(c =>
        AwsErrors.call("s3vectors:DeleteVectors", CallKind.Write, AwsErrors.s3Vectors)(
          c.deleteVectors(
            DeleteVectorsRequest.builder().vectorBucketName(bucket).indexName(index).keys(
              keys.asJava
            ).build()
          )
        ).map(_ => ())
      )
  }
}
