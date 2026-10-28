package scholarchain.spark.input

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{CanonicalResearcher, MatchDecision, RunManifest}
import scholarchain.spark.io.PathIo

/** Everything this job reads from one entity-resolution run. */
final case class ErInputs(
    runId: String,
    runDirectory: String,
    policyVersion: String,
    hadoopRunIds: Vector[String],
    assignments: RDD[MatchDecision],
    acceptedPairDecisions: RDD[MatchDecision],
    researchers: RDD[CanonicalResearcher],
    rejects: RDD[InputReject]
)

/**
 * Reads one entity-resolution run directory (`<out>/run=<runId>/`): `run-manifest.json`,
 * `assignments/` (one mention-to-researcher `MatchDecision` per clustered mention), `researchers/`
 * (`CanonicalResearcher`), and `decisions/accepted/` (the accepted pairwise link decisions, kept as
 * identity evidence).
 *
 * Identity policy this job obeys:
 *   - only an assignment whose decision is ACCEPTED resolves a mention to a researcher;
 *   - an assignment with any other outcome (in particular CONFLICT from the ORCID group guard)
 *     leaves its mention unresolved, and the mention stays in the graph as an AuthorMention node.
 *     No merge is forced and no identity decision is re-made here: that is
 *     entity-resolution-engineer's territory.
 */
object EntityResolutionRun {
  val RunManifestFile = "run-manifest.json"
  val AssignmentsDir = "assignments"
  val ResearchersDir = "researchers"
  val AcceptedDecisionsDir = "decisions/accepted"

  def read(
      spark: SparkSession,
      io: PathIo,
      runDirectory: String
  ): Either[String, ErInputs] =
    for {
      manifestText <- io.readText(io.path(runDirectory, RunManifestFile))
      manifest <- CoreJson
        .decode[RunManifest](manifestText)
        .left
        .map(e =>
          s"invalid entity-resolution $RunManifestFile: ${e.violations.map(_.code).distinct}"
        )
      policy <- manifest.parameters
        .get("policyVersion")
        .toRight(s"entity-resolution $RunManifestFile has no policyVersion parameter")
      _ <- Either.cond(
        manifest.inputRunIds.nonEmpty,
        (),
        s"entity-resolution $RunManifestFile names no input run"
      )
      _ <- Either.cond(
        io.exists(io.path(runDirectory, AssignmentsDir)),
        (),
        s"$runDirectory has no $AssignmentsDir directory"
      )
      _ <- Either.cond(
        io.exists(io.path(runDirectory, ResearchersDir)),
        (),
        s"$runDirectory has no $ResearchersDir directory"
      )
    } yield {
      def dir(d: String): Vector[String] =
        if (io.exists(io.path(runDirectory, d))) Vector(io.path(runDirectory, d)) else Vector.empty
      val assignments = JsonLines.read(
        spark,
        "er-assignments",
        dir(AssignmentsDir),
        s => CoreJson.decode[MatchDecision](s)
      )
      val researchers = JsonLines.read(
        spark,
        "er-researchers",
        dir(ResearchersDir),
        s => CoreJson.decode[CanonicalResearcher](s)
      )
      val accepted = JsonLines.read(
        spark,
        "er-decisions-accepted",
        dir(AcceptedDecisionsDir),
        s => CoreJson.decode[MatchDecision](s)
      )
      ErInputs(
        manifest.runId,
        runDirectory,
        policy,
        manifest.inputRunIds,
        assignments.records,
        accepted.records,
        researchers.records,
        spark.sparkContext.union(
          Vector(assignments.rejects, researchers.rejects, accepted.rejects)
        )
      )
    }
}
