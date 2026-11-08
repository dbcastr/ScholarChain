package scholarchain.spark.input

import scala.util.control.NonFatal

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  AuthorMention,
  AuthorshipRecord,
  CoauthorPairCandidate,
  Institution,
  PublicationTeam,
  RunManifest,
  SourceSnapshot,
  Topic,
  Venue,
  WorkRecord
}
import scholarchain.spark.io.PathIo

/** One dataset entry of a `graph-export-manifest-v1` document. */
final case class ExportDataset(
    name: String,
    path: String,
    schemaVersion: String,
    partitionKey: String,
    reducers: Int,
    files: Vector[String]
)

/** The parsed Hadoop graph-export manifest of one run directory. */
final case class ExportManifest(
    runId: String,
    partitionPolicy: String,
    partitionKeySyntax: String,
    datasets: Vector[ExportDataset]
) {
  def get(name: String): Option[ExportDataset] = datasets.find(_.name == name)
}

/** Everything this job reads from one Hadoop run, plus the rejects of every dataset. */
final case class HadoopInputs(
    runId: String,
    runDirectory: String,
    snapshots: Vector[SourceSnapshot],
    manifest: ExportManifest,
    works: RDD[WorkRecord],
    mentions: RDD[AuthorMention],
    teams: RDD[PublicationTeam],
    authorships: RDD[AuthorshipRecord],
    pairCandidates: RDD[CoauthorPairCandidate],
    oversizeTeams: RDD[OversizeTeamRecord],
    venues: RDD[Venue],
    institutions: RDD[Institution],
    topics: RDD[Topic],
    rejects: RDD[InputReject]
)

/**
 * Reads the Hadoop stage's versioned data contract: `graph-export-manifest.json`
 * (`graph-export-manifest-v1`) and the JSON Lines datasets it names.
 *
 * The manifest is the only source of dataset locations: no path, reducer count, or file name is
 * hardcoded here, so a Hadoop run with different partitioning is read without a code change. A
 * dataset whose `schemaVersion` differs from the version this module reads is an error, not a
 * best-effort parse.
 *
 * The run's dataset snapshots come from the Hadoop `run-manifest.json` in the same directory: they
 * are the provenance `sources` of every record this job derives, and the manifest is also the
 * reproducibility link (its run ID becomes an `inputRunIds` entry of this job's run manifest).
 */
object HadoopExport {
  val ManifestFile = "graph-export-manifest.json"
  val RunManifestFile = "run-manifest.json"
  val SupportedManifestVersions: Set[String] = Set("graph-export-manifest-v1")

  /** Datasets consumed, with the schema version this module reads for each. */
  val Consumed: Vector[(String, String)] = Vector(
    "works" -> WorkRecord.SchemaVersion,
    "author-mentions" -> AuthorMention.SchemaVersion,
    "publication-teams" -> PublicationTeam.SchemaVersion,
    "authorships" -> AuthorshipRecord.SchemaVersion,
    "coauthor-pair-candidates" -> CoauthorPairCandidate.SchemaVersion,
    // Works whose pairs Hadoop did not expand (team larger than maxPairExpansionTeamSize). Required:
    // without it the edge-derived measures of their authors would silently omit those works.
    "oversize-teams" -> OversizeTeamRecord.SchemaVersion,
    "venues" -> Venue.SchemaVersion,
    "institutions" -> Institution.SchemaVersion,
    "topics" -> Topic.SchemaVersion
  )

  def parseManifest(text: String): Either[String, ExportManifest] =
    try {
      val js = ujson.read(text)
      val version = js("schemaVersion").str
      if (!SupportedManifestVersions.contains(version))
        Left(
          s"unsupported $ManifestFile schema version '$version' (supported: " +
            SupportedManifestVersions.toVector.sorted.mkString(", ") + ")"
        )
      else
        Right(
          ExportManifest(
            js("runId").str,
            js("partitionPolicy").str,
            js("partitionKeySyntax").str,
            js("datasets").arr.toVector.map { d =>
              ExportDataset(
                d("name").str,
                d("path").str,
                d("schemaVersion").str,
                d("partitionKey").str,
                d("reducers").num.toInt,
                d("files").arr.toVector.map(_.str)
              )
            }
          )
        )
    } catch {
      case NonFatal(e) => Left(s"cannot parse $ManifestFile: ${e.getClass.getSimpleName}")
    }

  /** Checks that every consumed dataset is present with the schema version this module reads. */
  def checkDatasets(m: ExportManifest): Vector[String] =
    Consumed.flatMap { case (name, schema) =>
      m.get(name) match {
        case None => Some(s"$ManifestFile has no dataset '$name'")
        case Some(d) if d.schemaVersion != schema =>
          Some(s"dataset '$name' has schema '${d.schemaVersion}', this job reads '$schema'")
        case Some(_) => None
      }
    }

  def read(
      spark: SparkSession,
      io: PathIo,
      runDirectory: String
  ): Either[String, HadoopInputs] =
    for {
      manifestText <- io.readText(io.path(runDirectory, ManifestFile))
      manifest <- parseManifest(manifestText)
      problems = checkDatasets(manifest)
      _ <- if (problems.isEmpty) Right(()) else Left(problems.mkString("; "))
      runManifestText <- io.readText(io.path(runDirectory, RunManifestFile))
      runManifest <- CoreJson
        .decode[RunManifest](runManifestText)
        .left
        .map(e => s"invalid Hadoop $RunManifestFile: ${e.violations.map(_.code).distinct}")
      _ <- Either.cond(
        runManifest.runId == manifest.runId,
        (),
        s"$RunManifestFile run ID '${runManifest.runId}' differs from $ManifestFile " +
          s"run ID '${manifest.runId}'"
      )
    } yield {
      def files(name: String): Vector[String] =
        manifest
          .get(name)
          .toVector
          .flatMap(d => d.files.map(f => io.path(io.path(runDirectory, d.path), f)))
      val works =
        JsonLines.read(spark, "works", files("works"), s => CoreJson.decode[WorkRecord](s))
      val mentions = JsonLines.read(
        spark,
        "author-mentions",
        files("author-mentions"),
        s => CoreJson.decode[AuthorMention](s)
      )
      val teams = JsonLines.read(
        spark,
        "publication-teams",
        files("publication-teams"),
        s => CoreJson.decode[PublicationTeam](s)
      )
      val authorships = JsonLines.read(
        spark,
        "authorships",
        files("authorships"),
        s => CoreJson.decode[AuthorshipRecord](s)
      )
      val pairs = JsonLines.read(
        spark,
        "coauthor-pair-candidates",
        files("coauthor-pair-candidates"),
        s => CoreJson.decode[CoauthorPairCandidate](s)
      )
      val oversize = JsonLines.read(
        spark,
        "oversize-teams",
        files("oversize-teams"),
        s => CoreJson.decode[OversizeTeamRecord](s)
      )
      val venues =
        JsonLines.read(spark, "venues", files("venues"), s => CoreJson.decode[Venue](s))
      val institutions = JsonLines.read(
        spark,
        "institutions",
        files("institutions"),
        s => CoreJson.decode[Institution](s)
      )
      val topics = JsonLines.read(spark, "topics", files("topics"), s => CoreJson.decode[Topic](s))
      val rejects = spark.sparkContext.union(
        Vector(
          works.rejects,
          mentions.rejects,
          teams.rejects,
          authorships.rejects,
          pairs.rejects,
          oversize.rejects,
          venues.rejects,
          institutions.rejects,
          topics.rejects
        )
      )
      HadoopInputs(
        manifest.runId,
        runDirectory,
        runManifest.datasetSnapshots,
        manifest,
        works.records,
        mentions.records,
        teams.records,
        authorships.records,
        pairs.records,
        oversize.records,
        venues.records,
        institutions.records,
        topics.records,
        rejects
      )
    }
}
