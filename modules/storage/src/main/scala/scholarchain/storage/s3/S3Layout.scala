package scholarchain.storage.s3

import java.nio.charset.StandardCharsets

import scholarchain.core.config.StorageConfig
import scholarchain.core.ids.{ChunkId, RunId, VersionLabel}
import scholarchain.storage.limits.ServiceLimits

/** An S3 object address. */
final case class S3Location(bucket: String, key: String) {
  def uri: String = s"s3://$bucket/$key"
}

object S3Location {

  /** Parses `s3://bucket/key`. */
  def parse(uri: String): Either[String, S3Location] =
    if (uri == null || !uri.startsWith("s3://")) Left(s"'$uri' is not an s3:// URI")
    else {
      val rest = uri.substring(5)
      val slash = rest.indexOf('/')
      if (slash <= 0 || slash == rest.length - 1) Left(s"'$uri' has no bucket or key")
      else Right(S3Location(rest.substring(0, slash), rest.substring(slash + 1)))
    }
}

/**
 * Storage zones. Each zone has a fixed top-level prefix inside its bucket. The bucket comes from
 * `core` StorageConfig, one configured bucket per zone: raw -> rawBucket, curated -> curatedBucket,
 * graph -> graphBucket, semantic-context -> ragBucket, reports -> reportsBucket, logs ->
 * logsBucket. A deployment may point several zones at one bucket; the zone prefixes keep their keys
 * disjoint.
 */
sealed abstract class S3Zone(val prefix: String) extends Product with Serializable
object S3Zone {
  case object Raw extends S3Zone("raw")
  case object Curated extends S3Zone("curated")
  case object Graph extends S3Zone("graph")
  case object SemanticContext extends S3Zone("semantic-context")
  case object Reports extends S3Zone("reports")
  case object Logs extends S3Zone("logs")

  val values: Vector[S3Zone] = Vector(Raw, Curated, Graph, SemanticContext, Reports, Logs)
}

/**
 * Versioned object key layout. Every derived object lives under a run-scoped prefix
 * `<zone>/<stage>/run=<runId>/`, and run IDs are content addresses of immutable run manifests, so a
 * key is written once and its bytes never change (writes are put-if-absent). Raw-zone keys are
 * addressed by source and snapshot date instead (`raw/<source>/<snapshot>/...`).
 *
 * Every key is validated: path segments are non-empty, contain no `..`, no control characters, no
 * whitespace, no backslash, and the whole key fits the S3 key length limit.
 */
final class S3Layout(config: StorageConfig) {

  def bucketFor(zone: S3Zone): String = zone match {
    case S3Zone.Raw => config.rawBucket
    case S3Zone.Curated => config.curatedBucket
    case S3Zone.Graph => config.graphBucket
    case S3Zone.SemanticContext => config.ragBucket
    case S3Zone.Reports => config.reportsBucket
    case S3Zone.Logs => config.logsBucket
  }

  /** `<zone>/<stage>/run=<runId>/` */
  def runPrefix(zone: S3Zone, stage: String, runId: String): Either[String, S3Location] =
    for {
      _ <- S3Layout.requireStage(stage)
      _ <- S3Layout.require(RunId.isValid(runId), s"malformed run ID '$runId'")
      _ <- S3Layout.require(zone != S3Zone.Raw, "raw-zone keys are addressed by source snapshot")
      loc <- S3Layout.checked(bucketFor(zone), s"${zone.prefix}/$stage/run=$runId/")
    } yield loc

  /** `<zone>/<stage>/run=<runId>/<relativePath>` */
  def runObject(
      zone: S3Zone,
      stage: String,
      runId: String,
      relativePath: String
  ): Either[String, S3Location] =
    for {
      prefix <- runPrefix(zone, stage, runId)
      _ <- S3Layout.requireRelative(relativePath)
      loc <- S3Layout.checked(prefix.bucket, prefix.key + relativePath)
    } yield loc

  /** `<zone>/<stage>/run=<runId>/run-manifest.json` */
  def runManifest(zone: S3Zone, stage: String, runId: String): Either[String, S3Location] =
    runObject(zone, stage, runId, S3Layout.RunManifestFile)

  /** `raw/<source>/<snapshot>/<relativePath>` */
  def rawObject(
      source: String,
      snapshot: String,
      relativePath: String
  ): Either[String, S3Location] =
    for {
      _ <- S3Layout.requireStage(source)
      _ <- S3Layout.require(
        scholarchain.core.ids.SnapshotDate.isValid(snapshot),
        s"snapshot '$snapshot' is not YYYY-MM-DD"
      )
      _ <- S3Layout.requireRelative(relativePath)
      loc <- S3Layout.checked(
        bucketFor(S3Zone.Raw),
        s"${S3Zone.Raw.prefix}/$source/$snapshot/$relativePath"
      )
    } yield loc

  /**
   * The text document of one vector in one run:
   * `semantic-context/<indexName>/run=<runId>/<chunkId>.json`. The chunk ID hashes entity, summary
   * version, document type, chunk ordinal and text hash (the text identity, which is also the
   * vector key); the run segment keeps each run's document, with that run's filter facets and
   * provenance, immutable next to the documents of earlier runs (a later run never rewrites an
   * earlier run's object, and evidence citing the earlier run keeps resolving).
   */
  def semanticText(indexName: String, runId: String, chunkId: String): Either[String, S3Location] =
    for {
      _ <- S3Layout.require(VersionLabel.isValid(indexName), s"index '$indexName' is not versioned")
      _ <- S3Layout.require(RunId.isValid(runId), s"malformed run ID '$runId'")
      _ <- S3Layout.require(ChunkId.isValid(chunkId), s"malformed chunk ID '$chunkId'")
      loc <- S3Layout.checked(
        bucketFor(S3Zone.SemanticContext),
        s"${S3Zone.SemanticContext.prefix}/$indexName/run=$runId/$chunkId.json"
      )
    } yield loc

  /** Neptune bulk-load files: `graph/neptune-load/run=<runId>/plan=<planHash>/<file>`. */
  def neptuneLoadFile(runId: String, planHash: String, file: String): Either[String, S3Location] =
    for {
      _ <- S3Layout.require(
        scholarchain.core.ids.Hashing.isHex64(planHash),
        "plan hash must be 64 lowercase hex characters"
      )
      loc <- runObject(S3Zone.Graph, S3Layout.NeptuneLoadStage, runId, s"plan=$planHash/$file")
    } yield loc

  /** Neptune bulk-load source prefix (the directory the loader is pointed at). */
  def neptuneLoadPrefix(runId: String, planHash: String): Either[String, S3Location] =
    neptuneLoadFile(runId, planHash, "x").map(l => l.copy(key = l.key.dropRight(1)))

  /** Rejected records of one load: `reports/storage-load/run=<runId>/rejects/<target>.jsonl`. */
  def rejects(runId: String, target: String): Either[String, S3Location] =
    for {
      _ <- S3Layout.requireStage(target)
      loc <- runObject(S3Zone.Reports, S3Layout.StorageLoadStage, runId, s"rejects/$target.jsonl")
    } yield loc
}

object S3Layout {
  val RunManifestFile = "run-manifest.json"
  val NeptuneLoadStage = "neptune-load"
  val StorageLoadStage = "storage-load"

  private val StageGrammar = """[a-z0-9][a-z0-9-]{0,62}""".r

  private[s3] def require(cond: Boolean, msg: => String): Either[String, Unit] =
    if (cond) Right(()) else Left(msg)

  private[s3] def requireStage(stage: String): Either[String, Unit] =
    require(
      stage != null && StageGrammar.pattern.matcher(stage).matches(),
      s"stage or name '$stage' must match [a-z0-9][a-z0-9-]{0,62}"
    )

  /** A relative path: '/'-separated safe segments. */
  def requireRelative(path: String): Either[String, Unit] =
    require(
      path != null && path.nonEmpty && !path.startsWith("/") &&
        path.split("/", -1).forall(isSafeSegment),
      s"unsafe relative path '$path'"
    )

  /**
   * A non-empty key segment that is not `.` or `..` and has no whitespace, control or backslash.
   */
  def isSafeSegment(s: String): Boolean =
    s.nonEmpty && s != "." && s != ".." &&
      !s.exists(c => Character.isWhitespace(c) || Character.isISOControl(c) || c == '\\')

  /** Checks the final key against the S3 key length limit. */
  def checked(bucket: String, key: String): Either[String, S3Location] = {
    val bytes = key.getBytes(StandardCharsets.UTF_8).length
    if (bucket == null || bucket.trim.isEmpty) Left("bucket is not configured")
    else if (bytes > ServiceLimits.S3KeyMaxBytes.value)
      Left(s"key is $bytes bytes; the S3 limit is ${ServiceLimits.S3KeyMaxBytes.value}")
    else Right(S3Location(bucket, key))
  }
}
