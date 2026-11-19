package scholarchain.storage.loaders

import java.nio.charset.StandardCharsets

import scala.util.control.NonFatal

import scholarchain.core.ids.ContentHash
import scholarchain.core.json.{CodecError, CoreJson}
import scholarchain.core.model.RunManifest
import scholarchain.core.validation.ViolationCode
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{RunLedgerRepository, WriteOutcome}
import scholarchain.storage.rows.{
  ExportProblem,
  ExportSource,
  LoadExportManifest,
  SparkLoadExport
}
import scholarchain.storage.s3.{ObjectStore, S3Layout, S3Location, S3Zone}

/** Why a run manifest was refused. `code` is stable; `detail` names the file or field. */
final case class ManifestProblem(code: String, detail: String)

object ManifestProblem {
  val Missing = "RUN_MANIFEST_MISSING"
  val OverLimit = "RUN_MANIFEST_OVER_LIMIT"
  val Malformed = "RUN_MANIFEST_MALFORMED"
  val UnsupportedSchema = "RUN_MANIFEST_UNSUPPORTED_SCHEMA"
  val RunMismatch = "RUN_MANIFEST_RUN_MISMATCH"
  val StageMismatch = "RUN_MANIFEST_STAGE_MISMATCH"
  val MissingProvenance = "RUN_MANIFEST_MISSING_PROVENANCE"
  val Invalid = "RUN_MANIFEST_INVALID"
  val NotCanonical = "RUN_MANIFEST_NOT_CANONICAL"
  val NotCommitted = "RUN_NOT_COMMITTED"
}

/** A run manifest read from its run directory and accepted by every check. */
final case class CommittedRunManifest(
    manifest: RunManifest,
    manifestUri: String,
    canonicalJson: String,
    contentHash: String
)

/** Why recording stopped: the manifest was refused (input) or a store call failed. */
sealed abstract class RecordFailure extends Product with Serializable
object RecordFailure {
  final case class Refused(problems: Vector[ManifestProblem]) extends RecordFailure
  final case class Store(what: String, error: StorageError) extends RecordFailure
}

/**
 * Records the run manifest of one committed Spark graph run in the RunLedger (item `(runId,
 * MANIFEST)`), the item the query services bind to (services `Composition.binding` reads it with
 * [[RunLedgerRepository.getManifest]] and refuses to start without it).
 *
 * Data contract (versioned files only; nothing from the Spark module is imported):
 *   - `<graphBucket>/graph/spark-graph-analytics/run=<runId>/run-manifest.json`: the `core`
 *     RunManifest (`run-manifest-v1`) as the exact UTF-8 bytes of `CoreJson.encode`, written once
 *     by the Spark stage before it computes anything;
 *   - `load-exports/_manifest.json` (`graph-load-export-v1`), written last by the Spark stage and
 *     so its commit marker, anchored by `graph-analytics-manifest.json`
 *     (`loadExport.manifestSha256`, same run ID). A run without the marker failed or is still
 *     running and is refused.
 *
 * Checks, all before any DynamoDB call, each refusal with a stable [[ManifestProblem]] code: the
 * file exists (MISSING) within [[MaxManifestBytes]] (OVER_LIMIT); it is a JSON object (MALFORMED);
 * `schemaVersion` is `run-manifest-v1` (UNSUPPORTED_SCHEMA); `runId` is the requested run
 * (RUN_MISMATCH); `pipelineStage` is the stage of the run directory (STAGE_MISMATCH); the
 * provenance fields `datasetSnapshots`, `codeVersion`, `configHash` and `inputRunIds` are present
 * and non-empty (MISSING_PROVENANCE: a graph run derives from dataset snapshots through upstream
 * runs; nothing is defaulted); the `core` decoder and validator accept it, which recomputes the run
 * ID from the content (INVALID, or MISSING_PROVENANCE for the validator's own provenance
 * violations); the S3 object's bytes equal the UTF-8 bytes of the canonical `CoreJson.encode` form
 * byte for byte (NOT_CANONICAL), so the content hash logged and stored is the sha256 of the S3
 * object; and the run is committed (NOT_COMMITTED, or the load-export problem codes of
 * [[SparkLoadExport]] for a malformed, mismatching, oversize or unanchored marker or anchor). A
 * failed GET of any of the three files keeps its own StorageError (exit 5, ACCESS_DENIED stays
 * ACCESS_DENIED); a file over its cap is a refusal (exit 4).
 *
 * The write is put-if-absent ([[RunLedgerRepository.recordManifest]] through ImmutableWrites):
 * Created the first time, Unchanged for an identical replay, CONFLICT for other content under the
 * run (nothing is overwritten). After the write the item is read back with `getManifest` and must
 * equal the manifest read from S3.
 */
object RunManifestRecorder {

  /** The Spark graph-analytics stage: its run directories and its manifests' `pipelineStage`. */
  val GraphStage = "spark-graph-analytics"
  val RunManifestFile: String = S3Layout.RunManifestFile
  val MaxManifestBytes: Long = 4L * 1024 * 1024

  /** The provenance fields of a run manifest that must be present and non-empty. */
  val ProvenanceFields: Vector[String] =
    Vector("codeVersion", "configHash", "datasetSnapshots", "inputRunIds")

  private def p(code: String, detail: String) = ManifestProblem(code, detail)

  /** The canonical run directory of a graph run (`graph/spark-graph-analytics/run=<id>/`). */
  def graphRunDirectory(layout: S3Layout, runId: String): Either[String, S3Location] =
    layout.runPrefix(S3Zone.Graph, GraphStage, runId)

  /**
   * Checks manifest bytes against the requested run and stage and decodes them. Pure: no store
   * call. Every structural problem is reported, then the `core` decoder runs.
   */
  def validate(
      bytes: Array[Byte],
      expectedRunId: String,
      expectedStage: String,
      uri: String
  ): Either[Vector[ManifestProblem], (RunManifest, String)] = {
    val text = new String(bytes, StandardCharsets.UTF_8)
    val parsed =
      try Right(ujson.read(text))
      catch { case NonFatal(_) => Left(Vector(p(ManifestProblem.Malformed, s"$uri is not JSON"))) }
    parsed.flatMap {
      case root: ujson.Obj =>
        val o = root.value
        def str(k: String): Option[String] = o.get(k).flatMap(_.strOpt)
        val problems = Vector.newBuilder[ManifestProblem]
        if (!str("schemaVersion").contains(RunManifest.SchemaVersion))
          problems += p(
            ManifestProblem.UnsupportedSchema,
            s"schemaVersion ${str("schemaVersion").getOrElse("missing")}, expected " +
              RunManifest.SchemaVersion
          )
        str("runId") match {
          case None => problems += p(ManifestProblem.Malformed, "runId missing or not a string")
          case Some(r) if r != expectedRunId =>
            problems += p(ManifestProblem.RunMismatch, s"manifest run $r, expected $expectedRunId")
          case Some(_) => ()
        }
        str("pipelineStage") match {
          case Some(s) if s == expectedStage => ()
          case other =>
            problems += p(
              ManifestProblem.StageMismatch,
              s"pipelineStage ${other.getOrElse("missing")}, expected $expectedStage"
            )
        }
        ProvenanceFields.foreach { k =>
          val present = o.get(k) match {
            case Some(ujson.Str(s)) => s.trim.nonEmpty
            case Some(ujson.Arr(a)) => a.nonEmpty
            case _ => false
          }
          if (!present)
            problems += p(ManifestProblem.MissingProvenance, s"$k is missing or empty")
        }
        val early = problems.result()
        if (early.nonEmpty) Left(early)
        else
          CoreJson.decodeValue[RunManifest](root) match {
            case Left(CodecError.Malformed(m)) =>
              Left(Vector(p(ManifestProblem.Malformed, s"$uri: ${m.take(300)}")))
            case Left(CodecError.Invalid(vs)) =>
              Left(vs.map(v =>
                p(
                  if (v.code == ViolationCode.MissingProvenance) ManifestProblem.MissingProvenance
                  else ManifestProblem.Invalid,
                  s"${v.path}=${v.code}"
                )
              ).distinct)
            case Right(m) =>
              CoreJson.encode(m) match {
                case Left(e) =>
                  Left(Vector(p(ManifestProblem.Invalid, e.violations.map(_.code).mkString(","))))
                // Bytes, not decoded text: an invalid UTF-8 sequence decodes to U+FFFD and could
                // re-encode to the same text while the S3 object's sha256 differs.
                case Right(canonical)
                    if !java.util.Arrays.equals(
                      canonical.getBytes(StandardCharsets.UTF_8),
                      bytes
                    ) =>
                  Left(Vector(p(
                    ManifestProblem.NotCanonical,
                    s"$uri is not the canonical CoreJson encoding of its manifest " +
                      s"(${ContentHash.ofBytes(bytes)}, canonical ${ContentHash.ofText(canonical)})"
                  )))
                case Right(canonical) => Right((m, canonical))
              }
          }
      case _ => Left(Vector(p(ManifestProblem.Malformed, s"$uri is not a JSON object")))
    }
  }

  /**
   * Checks the run's commit marker: `load-exports/_manifest.json` exists, is a valid load-export
   * manifest of `runId`, and is anchored by `graph-analytics-manifest.json`. Reads only those two
   * files; no part file is read.
   */
  def checkCommitted(
      objects: ObjectStore,
      runDir: S3Location,
      runId: String
  ): Either[RecordFailure, Unit] = {
    val source = ExportSource.objectStore(objects, runDir)
    def refused(ps: Vector[ExportProblem]) =
      RecordFailure.Refused(ps.map(x => p(x.code, x.detail)))
    source.read(SparkLoadExport.ManifestPath, SparkLoadExport.MaxManifestBytes) match {
      case Left(StorageError.LimitExceeded(m)) =>
        Left(RecordFailure.Refused(Vector(p(ExportProblem.OverLimit, m))))
      case Left(e) =>
        Left(RecordFailure.Store(s"${source.describe}${SparkLoadExport.ManifestPath}", e))
      case Right(None) =>
        Left(RecordFailure.Refused(Vector(p(
          ManifestProblem.NotCommitted,
          s"${source.describe}${SparkLoadExport.ManifestPath} is absent: the Spark run did not commit"
        ))))
      case Right(Some(bytes)) =>
        SparkLoadExport.parseManifest(bytes).left.map(refused).flatMap { m =>
          if (m.runId != runId)
            Left(RecordFailure.Refused(Vector(p(
              ExportProblem.RunMismatch,
              s"${SparkLoadExport.ManifestPath} names run ${m.runId}, expected $runId"
            ))))
          else checkAnchor(source, m, bytes)
        }
    }
  }

  /**
   * Reads `graph-analytics-manifest.json` itself, so a failed GET keeps its own StorageError (a 403
   * stays ACCESS_DENIED, a throttle or 5xx stays retryable) and an anchor over the cap is a
   * contract refusal (LOAD_EXPORT_OVER_LIMIT), then runs every content check of
   * [[SparkLoadExport.checkAnchorBytes]] on the bytes read.
   */
  private def checkAnchor(
      source: ExportSource,
      m: LoadExportManifest,
      markerBytes: Array[Byte]
  ): Either[RecordFailure, Unit] = {
    val where = s"${source.describe}${SparkLoadExport.AnalyticsManifestPath}"
    source.read(SparkLoadExport.AnalyticsManifestPath, SparkLoadExport.MaxManifestBytes) match {
      case Left(StorageError.LimitExceeded(d)) =>
        Left(RecordFailure.Refused(Vector(p(ExportProblem.OverLimit, d))))
      case Left(e) => Left(RecordFailure.Store(where, e))
      case Right(None) =>
        Left(RecordFailure.Refused(Vector(p(ExportProblem.MissingAnalyticsManifest, where))))
      case Right(Some(anchorBytes)) =>
        SparkLoadExport.checkAnchorBytes(m, markerBytes, anchorBytes).left
          .map(ps => RecordFailure.Refused(ps.map(x => p(x.code, x.detail))))
    }
  }

  /** Reads and checks the run manifest and the commit marker of one graph run; no write. */
  def read(
      objects: ObjectStore,
      runDir: S3Location,
      runId: String
  ): Either[RecordFailure, CommittedRunManifest] = {
    val loc = S3Location(runDir.bucket, runDir.key.stripSuffix("/") + "/" + RunManifestFile)
    for {
      bytes <- objects.getBytes(loc, MaxManifestBytes) match {
        case Left(StorageError.LimitExceeded(m)) =>
          Left(RecordFailure.Refused(Vector(p(ManifestProblem.OverLimit, m))))
        case Left(e) => Left(RecordFailure.Store(loc.uri, e))
        case Right(None) =>
          Left(RecordFailure.Refused(Vector(p(ManifestProblem.Missing, loc.uri))))
        case Right(Some(b)) => Right(b)
      }
      checked <- validate(bytes, runId, GraphStage, loc.uri).left.map(RecordFailure.Refused(_))
      (manifest, canonical) = checked
      _ <- checkCommitted(objects, runDir, runId)
    } yield CommittedRunManifest(manifest, loc.uri, canonical, ContentHash.ofText(canonical))
  }

  /**
   * Writes the manifest put-if-absent and reads it back. Created or Unchanged on success; CONFLICT
   * (from the write, or from a read-back that differs) leaves the stored item untouched.
   */
  def record(
      ledger: RunLedgerRepository,
      committed: CommittedRunManifest
  ): Either[RecordFailure, WriteOutcome] = {
    val m = committed.manifest
    for {
      outcome <- ledger.recordManifest(m, committed.manifestUri).left
        .map(RecordFailure.Store(s"RunLedger ${m.runId} MANIFEST", _))
      stored <- ledger.getManifest(m.runId).left.map {
        case StorageError.Corrupt(d) =>
          RecordFailure.Store(
            s"RunLedger ${m.runId} MANIFEST read-back",
            StorageError.Conflict(s"stored item is corrupt: $d")
          )
        case e => RecordFailure.Store(s"RunLedger ${m.runId} MANIFEST read-back", e)
      }
      _ <- stored match {
        case Some(s) if s == m => Right(())
        case Some(_) =>
          Left(RecordFailure.Store(
            s"RunLedger ${m.runId} MANIFEST read-back",
            StorageError.Conflict("the stored manifest differs from the run's manifest in S3")
          ))
        case None =>
          Left(RecordFailure.Store(
            s"RunLedger ${m.runId} MANIFEST read-back",
            StorageError.Transient("the item is absent right after its write")
          ))
      }
    } yield outcome
  }
}
