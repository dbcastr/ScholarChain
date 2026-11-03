package scholarchain.storage.s3

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.{ChunkId, ContentHash, IdOrdering}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{Provenance, RunManifest}
import scholarchain.core.validation.Validator
import scholarchain.storage.common.StorageError
import upickle.default.{macroRW, read, write, ReadWriter}

/**
 * Writes and reads run manifests at their versioned key. The manifest is validated by its `core`
 * validator (which recomputes the run ID from the manifest content) before it is written, and
 * verified again on read, so a stored manifest always matches its key.
 */
final class RunManifestStore(store: ObjectStore, layout: S3Layout) {

  def put(zone: S3Zone, manifest: RunManifest): Either[StorageError, (S3Location, PutOutcome)] =
    for {
      json <- CoreJson
        .encode(manifest)
        .left
        .map(e => StorageError.Invalid(e.violations.map(v => s"${v.path}=${v.code}").mkString(",")))
      loc <- layout
        .runManifest(zone, manifest.pipelineStage, manifest.runId)
        .left
        .map(StorageError.Invalid(_))
      bytes = json.getBytes(StandardCharsets.UTF_8)
      meta = ObjectMetadata(
        ContentHash.ofBytes(bytes),
        RunManifest.SchemaVersion,
        manifest.runId,
        "application/json",
        Vector(s"run-manifest:${manifest.runId}")
      )
      outcome <- store.putIfAbsent(loc, bytes, meta)
    } yield (loc, outcome)

  def get(zone: S3Zone, stage: String, runId: String): Either[StorageError, RunManifest] =
    for {
      loc <- layout.runManifest(zone, stage, runId).left.map(StorageError.Invalid(_))
      obj <- ObjectStore.getVerified(store, loc)
      manifest <- CoreJson
        .decode[RunManifest](obj.text)
        .left
        .map(e => StorageError.Corrupt(e.violations.map(v => s"${v.path}=${v.code}").mkString(",")))
      _ <-
        if (manifest.runId == runId && manifest.pipelineStage == stage) Right(())
        else Left(StorageError.Corrupt(s"${loc.uri} holds the manifest of ${manifest.runId}"))
    } yield manifest
}

/**
 * The long text behind one vector, stored in ordinary S3 (`semantic-context/<index>/<chunk>.json`)
 * so vector metadata keeps only a reference. `textHash` must equal the content hash of `text` and
 * `chunkId` must be a valid chunk ID; provenance is required.
 */
final case class SemanticTextDocument(
    schemaVersion: String,
    chunkId: String,
    entityId: String,
    documentType: String,
    indexName: String,
    text: String,
    textHash: String,
    evidenceRefs: Vector[String],
    windowStartYear: Option[Int],
    windowEndYear: Option[Int],
    runId: String,
    provenance: Provenance
)

object SemanticTextDocument {
  val SchemaVersion = "semantic-text-v1"
  implicit val rw: ReadWriter[SemanticTextDocument] = macroRW

  def validate(d: SemanticTextDocument): Vector[String] = {
    val errs = Vector.newBuilder[String]
    if (d.schemaVersion != SchemaVersion) errs += s"schemaVersion '${d.schemaVersion}'"
    if (!ChunkId.isValid(d.chunkId)) errs += "chunkId malformed"
    if (d.text == null || d.text.isEmpty) errs += "text empty"
    else if (ContentHash.ofText(d.text) != d.textHash) errs += "textHash does not match text"
    if (d.provenance == null) errs += "provenance missing"
    else {
      Validator
        .validate(d.provenance)(provenanceValidator)
        .foreach(v => errs += s"provenance.${v.path}=${v.code}")
      if (d.provenance.runId != d.runId) errs += "runId differs from provenance.runId"
    }
    if (d.evidenceRefs != IdOrdering.canonicalSet(d.evidenceRefs))
      errs += "evidenceRefs not canonical"
    if (d.windowStartYear.isDefined != d.windowEndYear.isDefined)
      errs += "window start and end must be set together"
    for { s <- d.windowStartYear; e <- d.windowEndYear } if (s > e) errs += "window start > end"
    errs.result()
  }

  private val provenanceValidator: Validator[Provenance] =
    Validator[Provenance](Set.empty) { p =>
      val c = new scholarchain.core.validation.Checks
      Provenance.check(c, "", p)
      c.result
    }
}

/** Result of storing one semantic text document. */
sealed abstract class TextPutOutcome extends Product with Serializable
object TextPutOutcome {
  case object Created extends TextPutOutcome
  case object AlreadyPresent extends TextPutOutcome

  /**
   * The object already holds this text unit as written by an earlier graph run: every field is
   * equal except `runId` and `provenance`. The earlier object is kept unchanged (it is never
   * overwritten), so evidence citing the earlier run stays valid. This is the same rule as the
   * [[scholarchain.storage.vectors.VectorWriter]]'s `keptExisting`.
   */
  final case class KeptExisting(existingRunId: String) extends TextPutOutcome
}

/**
 * Puts and gets semantic text documents, verifying hashes in both directions. The key is the chunk
 * ID (`semantic-context/<index>/<chunkId>.json`), which is content-derived and the same for an
 * unchanged unit in every graph run; identity of a stored document therefore excludes `runId` and
 * `provenance` (see [[TextPutOutcome.KeptExisting]]). Any other difference is a CONFLICT and the
 * existing object is left untouched.
 */
final class SemanticTextStore(store: ObjectStore, layout: S3Layout) {

  /** Equal as a text unit: every field except `runId` and `provenance`. */
  def sameUnit(a: SemanticTextDocument, b: SemanticTextDocument): Boolean =
    a.copy(runId = b.runId, provenance = b.provenance) == b

  def put(doc: SemanticTextDocument): Either[StorageError, (S3Location, TextPutOutcome)] = {
    val errs = SemanticTextDocument.validate(doc)
    if (errs.nonEmpty) Left(StorageError.Invalid(errs.mkString("; ")))
    else
      for {
        loc <- layout.semanticText(doc.indexName, doc.chunkId).left.map(StorageError.Invalid(_))
        bytes = write(doc).getBytes(StandardCharsets.UTF_8)
        meta = ObjectMetadata(
          ContentHash.ofBytes(bytes),
          SemanticTextDocument.SchemaVersion,
          doc.runId,
          "application/json",
          Vector(doc.chunkId)
        )
        outcome <- store.putIfAbsent(loc, bytes, meta) match {
          case Right(PutOutcome.Created) => Right(TextPutOutcome.Created)
          case Right(PutOutcome.AlreadyPresent) => Right(TextPutOutcome.AlreadyPresent)
          case Left(conflict: StorageError.Conflict) =>
            get(loc) match {
              case Right(existing) if sameUnit(existing, doc) =>
                Right(TextPutOutcome.KeptExisting(existing.runId))
              case Right(_) => Left(conflict)
              // An unreadable or foreign object under the key: still a conflict, never replaced.
              case Left(_: StorageError.Corrupt) | Left(_: StorageError.NotFound) => Left(conflict)
              case Left(other) => Left(other)
            }
          case Left(other) => Left(other)
        }
      } yield (loc, outcome)
  }

  def get(location: S3Location): Either[StorageError, SemanticTextDocument] =
    for {
      obj <- ObjectStore.getVerified(store, location)
      doc <-
        try Right(read[SemanticTextDocument](obj.text))
        catch {
          case scala.util.control.NonFatal(e) =>
            Left(StorageError.Corrupt(s"${location.uri}: ${e.getMessage}"))
        }
      _ <- {
        val errs = SemanticTextDocument.validate(doc)
        if (errs.isEmpty) Right(()) else Left(StorageError.Corrupt(errs.mkString("; ")))
      }
    } yield doc
}
