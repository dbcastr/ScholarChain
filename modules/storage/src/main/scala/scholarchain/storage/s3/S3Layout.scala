package scholarchain.storage.s3

import java.nio.charset.StandardCharsets

import scholarchain.core.config.StorageConfig
import scholarchain.core.ids.{ChunkId, RunId, SnapshotDate, VersionLabel}
import scholarchain.core.model.SourceType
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
 * Storage zones. The bucket comes from `core` StorageConfig, one configured bucket per zone: raw ->
 * rawBucket, curated -> curatedBucket, graph -> graphBucket, semantic-context -> ragBucket, reports
 * -> reportsBucket, logs -> logsBucket. Every derived zone has a fixed top-level prefix inside its
 * bucket. The raw zone has none (its prefix is empty): the raw bucket is the raw zone, and its keys
 * start with the dataset ID of `datasets/dataset-manifest.yaml` (decision D2, see
 * [[S3Layout.rawObject]]). No dataset ID equals a derived-zone prefix, so a deployment may point
 * several zones at one bucket and their keys stay disjoint.
 */
sealed abstract class S3Zone(val prefix: String) extends Product with Serializable
object S3Zone {
  case object Raw extends S3Zone("")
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
 * addressed by dataset ID and snapshot date instead (`<dataset_id>/snapshot_date=YYYY-MM-DD/...`,
 * the dataset manifest's `raw_prefix_pattern`).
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
      _ <- S3Layout.require(zone != S3Zone.Raw, "raw-zone keys are addressed by dataset snapshot")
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

  /**
   * The raw-zone prefix of one dataset snapshot: `<dataset_id>/snapshot_date=<YYYY-MM-DD>/` in the
   * raw bucket, exactly the dataset manifest's `raw_prefix_pattern` (`s3://<raw
   * bucket>/<dataset_id>/snapshot_date=YYYY-MM-DD/`, decision D2). There is no `raw/` key prefix:
   * the bucket is already the raw zone. `datasetId` must be one of the manifest's dataset IDs (the
   * `core` SourceType wire values) and `snapshotDate` a real ISO calendar date.
   */
  def rawSnapshotPrefix(datasetId: String, snapshotDate: String): Either[String, S3Location] =
    for {
      _ <- S3Layout.requireDatasetId(datasetId)
      _ <- S3Layout.require(
        SnapshotDate.isValid(snapshotDate),
        s"snapshot date '$snapshotDate' is not a real ISO date YYYY-MM-DD"
      )
      loc <- S3Layout.checked(
        bucketFor(S3Zone.Raw),
        s"$datasetId/${S3Layout.SnapshotDatePartition}$snapshotDate/"
      )
    } yield loc

  /** [[rawSnapshotPrefix]] of a `core` SourceType. */
  def rawSnapshotPrefix(source: SourceType, snapshotDate: String): Either[String, S3Location] =
    rawSnapshotPrefix(Option(source).map(_.wire).orNull, snapshotDate)

  /**
   * One raw-zone object: `<dataset_id>/snapshot_date=<YYYY-MM-DD>/<relativePath>` in the raw bucket
   * (see [[rawSnapshotPrefix]]). `relativePath` is '/'-separated safe segments: no empty segment,
   * no `.` or `..`, no leading '/', no whitespace, control character or backslash.
   */
  def rawObject(
      datasetId: String,
      snapshotDate: String,
      relativePath: String
  ): Either[String, S3Location] =
    for {
      prefix <- rawSnapshotPrefix(datasetId, snapshotDate)
      _ <- S3Layout.requireRelative(relativePath)
      loc <- S3Layout.checked(prefix.bucket, prefix.key + relativePath)
    } yield loc

  /** [[rawObject]] of a `core` SourceType. */
  def rawObject(
      source: SourceType,
      snapshotDate: String,
      relativePath: String
  ): Either[String, S3Location] =
    rawObject(Option(source).map(_.wire).orNull, snapshotDate, relativePath)

  /**
   * Parses a run directory URI `s3://<bucket>/<zone>/<stage>/run=<runId>/` of a derived zone and
   * checks it against the configuration: the bucket must be the zone's configured bucket, the stage
   * a valid stage name, and the run segment must name `runId`. The result is the location
   * [[runPrefix]] builds for that stage, so it is always a canonical run prefix.
   */
  def parseRunPrefix(zone: S3Zone, uri: String, runId: String): Either[String, S3Location] =
    for {
      _ <- S3Layout.require(zone != S3Zone.Raw, "raw-zone keys are addressed by dataset snapshot")
      loc <- S3Location.parse(uri)
      _ <- S3Layout.require(
        loc.bucket == bucketFor(zone),
        s"'$uri' is not in the configured bucket of the ${zone.prefix} zone"
      )
      _ <- S3Layout.require(loc.key.endsWith("/"), s"'$uri' must end with '/'")
      parts = loc.key.stripSuffix("/").split("/", -1).toVector
      _ <- S3Layout.require(
        parts.size == 3 && parts(0) == zone.prefix && parts(2) == s"run=$runId",
        s"'$uri' is not ${zone.prefix}/<stage>/run=$runId/"
      )
      canonical <- runPrefix(zone, parts(1), runId)
      _ <- S3Layout.require(canonical == loc, s"'$uri' is not a canonical run prefix")
    } yield canonical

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

  /**
   * Policy exclusions of one load (records a loader leaves out by policy, never counted as
   * rejects): `reports/storage-load/run=<runId>/rejects/<target>.exclusions.jsonl`. It sits beside
   * the rejects report under the same `rejects/` prefix, so it shares that report's write grant and
   * retention; a target never contains '.', so the name cannot be taken for another target's
   * rejects report.
   */
  def exclusions(runId: String, target: String): Either[String, S3Location] =
    for {
      _ <- S3Layout.requireStage(target)
      loc <- runObject(
        S3Zone.Reports,
        S3Layout.StorageLoadStage,
        runId,
        s"rejects/$target.exclusions.jsonl"
      )
    } yield loc
}

object S3Layout {
  val RunManifestFile = "run-manifest.json"
  val NeptuneLoadStage = "neptune-load"
  val StorageLoadStage = "storage-load"

  /** The Hive-style partition segment of raw-zone snapshot prefixes. */
  val SnapshotDatePartition = "snapshot_date="

  private val StageGrammar = """[a-z0-9][a-z0-9-]{0,62}""".r

  private[s3] def require(cond: Boolean, msg: => String): Either[String, Unit] =
    if (cond) Right(()) else Left(msg)

  private[s3] def requireStage(stage: String): Either[String, Unit] =
    require(
      stage != null && StageGrammar.pattern.matcher(stage).matches(),
      s"stage or name '$stage' must match [a-z0-9][a-z0-9-]{0,62}"
    )

  /**
   * A dataset ID of `datasets/dataset-manifest.yaml`. The accepted IDs are exactly the manifest's
   * selected datasets, which are the `core` SourceType wire values; any other string is refused.
   */
  def requireDatasetId(datasetId: String): Either[String, Unit] =
    require(
      datasetId != null && SourceType.fromWire(datasetId).isDefined,
      s"dataset ID '$datasetId' is not a manifest dataset ID " +
        SourceType.values.map(_.wire).mkString("(", ", ", ")")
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
