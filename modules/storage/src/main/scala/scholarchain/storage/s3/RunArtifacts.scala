package scholarchain.storage.s3

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.{ContentHash, VersionLabel}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{Provenance, RunManifest, TimeWindow}
import scholarchain.storage.common.StorageError
import scholarchain.storage.embedding.TextUnit
import upickle.default.{macroRW, read, write, ReadWriter}
import upickle.implicits.allowUnknownKeys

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
 * The authoritative text behind one vector in one run, stored in ordinary S3
 * (`semantic-context/<index>/run=<runId>/<chunkId>.json`) so vector metadata keeps only a reference
 * (`textRef`). Schema `semantic-text-v2`: a [[TextUnit]] plus the index that stores its vector. The
 * document carries everything the embedding worker needs to build the vector's metadata, so a queue
 * message only points at it. Validation is the [[TextUnit]] contract (text hash, `core` chunk ID
 * formula, provenance with the text hash as content hash) plus a versioned index name. Unknown
 * fields are refused on read.
 *
 * Text identity and run-scoped data: the chunk ID (the vector key) fixes the text identity (entity,
 * summary version, document type, chunk ordinal, text hash); `runId`, `provenance`,
 * `metricVersion`, `evidenceRefs`, the window and `communityId` are the run-scoped part. Each run
 * stores its own immutable document under its own run segment, so an unchanged text in a later run
 * gets a new document with that run's facets instead of a conflict with the earlier run's object,
 * and the vector's metadata (including `textRef`) is refreshed to that run without re-embedding.
 *
 * Schema history: `semantic-text-v1` (Phase 7) lacked `summaryVersion`, `metricVersion`,
 * `chunkOrdinal` and `communityId`; no v1 object was ever written to AWS (no infrastructure existed
 * before Phase 12), so v1 is not readable. The key layout gained the `run=<runId>` segment in Phase
 * 8 (repair 02), also before any object was written to AWS.
 */
@allowUnknownKeys(false)
final case class SemanticTextDocument(
    schemaVersion: String,
    indexName: String,
    chunkId: String,
    entityId: String,
    documentType: String,
    text: String,
    textHash: String,
    summaryVersion: String,
    metricVersion: String,
    chunkOrdinal: Option[Int],
    evidenceRefs: Vector[String],
    windowStartYear: Option[Int],
    windowEndYear: Option[Int],
    communityId: Option[String],
    runId: String,
    provenance: Provenance
) {

  /** The unit this document stores; the window is None unless both years are set. */
  def unit: TextUnit =
    TextUnit(
      chunkId,
      entityId,
      documentType,
      text,
      textHash,
      summaryVersion,
      metricVersion,
      chunkOrdinal,
      evidenceRefs,
      windowStartYear.zip(windowEndYear).map { case (s, e) => TimeWindow(s, e) },
      communityId,
      runId,
      provenance
    )
}

object SemanticTextDocument {
  val SchemaVersion = "semantic-text-v2"
  implicit val rw: ReadWriter[SemanticTextDocument] = macroRW

  def of(indexName: String, u: TextUnit): SemanticTextDocument =
    SemanticTextDocument(
      SchemaVersion,
      indexName,
      u.chunkId,
      u.entityId,
      u.documentType,
      u.text,
      u.textHash,
      u.summaryVersion,
      u.metricVersion,
      u.chunkOrdinal,
      u.evidenceRefs,
      Option(u.window).flatten.map(_.startYear),
      Option(u.window).flatten.map(_.endYear),
      u.communityId,
      u.runId,
      u.provenance
    )

  def validate(d: SemanticTextDocument): Vector[String] = {
    val errs = Vector.newBuilder[String]
    if (d.schemaVersion != SchemaVersion) errs += s"schemaVersion '${d.schemaVersion}'"
    if (!VersionLabel.isValid(d.indexName)) errs += s"index '${d.indexName}' is not versioned"
    if (d.windowStartYear == null || d.windowEndYear == null) errs += "window fields missing"
    else if (d.windowStartYear.isDefined != d.windowEndYear.isDefined)
      errs += "window start and end must be set together"
    if (d.chunkOrdinal == null) errs += "chunkOrdinal missing (use null for unchunked text)"
    else errs ++= TextUnit.validate(d.unit)
    errs.result()
  }
}

/** Result of storing one semantic text document. */
sealed abstract class TextPutOutcome extends Product with Serializable
object TextPutOutcome {
  case object Created extends TextPutOutcome

  /** The run's document is already stored with exactly these bytes (a rerun of the same run). */
  case object AlreadyPresent extends TextPutOutcome
}

/**
 * Puts, gets and resolves semantic text documents, verifying hashes in both directions.
 *
 * The key is run-scoped and content-derived (`semantic-context/<index>/run=<runId>/<chunkId>.json`
 * in the configured semantic-context bucket by default; the bounded AWS ingestion harness injects a
 * run-scoped `locate`): the same for a unit in every rerun of one run, and different for every run.
 * A document is written put-if-absent and never replaced: a rerun of the same run finds identical
 * bytes (AlreadyPresent); any other document under the key is a CONFLICT and the existing object is
 * left untouched.
 *
 * Read path from a vector to its text: [[resolve]] follows a vector's `textRef` only when it is
 * exactly the location this store gives the vector's (index, run, chunk), after refusing any
 * pointer outside the text bucket or the `semantic-context/` zone and any key with an empty, `.` or
 * `..` segment, a segment of dots only, or a character outside `[A-Za-z0-9._=-]` (percent escapes,
 * backslashes, whitespace, query strings and look-alike Unicode never appear in a generated key).
 * The document must then name the same chunk, index, run and text hash as the vector. A pointer
 * elsewhere is refused, so vector metadata can never make a reader fetch arbitrary objects.
 */
final class SemanticTextStore(
    store: ObjectStore,
    val textBucket: String,
    locate: (String, String, String) => Either[String, S3Location]
) {

  def this(store: ObjectStore, layout: S3Layout) =
    this(store, layout.bucketFor(S3Zone.SemanticContext), layout.semanticText)

  /** Where the document of `chunkId` in `indexName` for run `runId` lives. */
  def location(
      indexName: String,
      runId: String,
      chunkId: String
  ): Either[StorageError, S3Location] =
    locate(indexName, runId, chunkId).left.map(StorageError.Invalid(_)).flatMap(loc =>
      checkLocation(loc).map(_ => loc)
    )

  /** The location of a document (its index, run and chunk). */
  def locationOf(doc: SemanticTextDocument): Either[StorageError, S3Location] =
    location(doc.indexName, doc.runId, doc.chunkId)

  /** Bucket, zone and key-segment rules every document location and every pointer must meet. */
  private def checkLocation(loc: S3Location): Either[StorageError, Unit] = {
    val segments = loc.key.split("/", -1).toVector
    if (loc.bucket != textBucket)
      Left(StorageError.Invalid(s"${loc.uri} is outside the text bucket $textBucket"))
    else if (segments.headOption.forall(_ != S3Zone.SemanticContext.prefix) || segments.size < 2)
      Left(StorageError.Invalid(s"${loc.uri} is outside the semantic-context zone"))
    else
      segments.find(seg => !SemanticTextStore.safeSegment(seg)) match {
        case Some(seg) =>
          Left(StorageError.Invalid(s"${loc.uri} has an unsafe key segment '$seg'"))
        case None => Right(())
      }
  }

  def put(doc: SemanticTextDocument): Either[StorageError, (S3Location, TextPutOutcome)] = {
    val errs = SemanticTextDocument.validate(doc)
    if (errs.nonEmpty) Left(StorageError.Invalid(errs.mkString("; ")))
    else
      for {
        loc <- locationOf(doc)
        bytes = write(doc).getBytes(StandardCharsets.UTF_8)
        meta = ObjectMetadata(
          ContentHash.ofBytes(bytes),
          SemanticTextDocument.SchemaVersion,
          doc.runId,
          "application/json",
          Vector(doc.chunkId)
        )
        outcome <- store.putIfAbsent(loc, bytes, meta).map {
          case PutOutcome.Created => TextPutOutcome.Created
          case PutOutcome.AlreadyPresent => TextPutOutcome.AlreadyPresent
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

  /**
   * The full text of a vector, fetched through its `textRef`: the pointer must pass the location
   * rules and be exactly the location of (`indexName`, `runId`, `chunkId`) (otherwise INVALID,
   * before any read); the stored document must have that chunk ID, index, run and `textHash` (a
   * missing object is NOT_FOUND, a mismatching one CORRUPT).
   */
  def resolve(
      textRef: String,
      chunkId: String,
      indexName: String,
      runId: String,
      textHash: String
  ): Either[StorageError, SemanticTextDocument] =
    for {
      loc <- S3Location.parse(textRef).left.map(StorageError.Invalid(_))
      _ <- checkLocation(loc)
      expected <- location(indexName, runId, chunkId)
      _ <-
        if (loc == expected && loc.uri == textRef) Right(())
        else
          Left(StorageError.Invalid(
            s"$textRef is not the text object of $chunkId in run $runId of index $indexName"
          ))
      doc <- get(loc)
      _ <-
        if (doc.chunkId != chunkId)
          Left(StorageError.Corrupt(s"$textRef holds chunk ${doc.chunkId}, not $chunkId"))
        else if (doc.indexName != indexName)
          Left(StorageError.Corrupt(s"$textRef belongs to index ${doc.indexName}, not $indexName"))
        else if (doc.runId != runId)
          Left(StorageError.Corrupt(s"$textRef belongs to run ${doc.runId}, not $runId"))
        else if (doc.textHash != textHash)
          Left(StorageError.Corrupt(s"$textRef holds text ${doc.textHash}, not $textHash"))
        else Right(())
    } yield doc
}

object SemanticTextStore {
  private val SegmentChars = "[A-Za-z0-9._=-]+"

  /**
   * A key segment a generated semantic-text key can contain: non-empty, not only dots (so neither
   * `.` nor `..`), and only `[A-Za-z0-9._=-]`.
   */
  def safeSegment(seg: String): Boolean =
    S3Layout.isSafeSegment(seg) && seg.matches(SegmentChars) && seg.exists(_ != '.')
}
