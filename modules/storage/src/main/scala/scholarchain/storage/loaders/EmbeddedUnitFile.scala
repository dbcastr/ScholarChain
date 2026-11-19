package scholarchain.storage.loaders

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

import scala.util.control.NonFatal

import scholarchain.core.ids.{ContentHash, IdOrdering, RunId}
import scholarchain.core.model.{Provenance, TimeWindow}
import scholarchain.storage.common.{RejectCode, RejectedRecord, StorageError}
import scholarchain.storage.embedding.TextUnit
import scholarchain.storage.rows.{ExportProblem, SparkLoadExport}
import scholarchain.storage.s3.{
  DataListing, ObjectMetadata, ObjectStore, PutOutcome, S3Layout, S3Location, S3Zone
}
import upickle.default.{macroRW, read => readJson, write => writeJson, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * One line of an embedded-units file (schema `embedded-unit-v1`): a [[TextUnit]] (the same fields
 * as the `semantic-text-v2` document, without the index name, which the catalog derives from the
 * document type) plus the embedding model version and the embedding. Unknown fields are refused.
 */
@allowUnknownKeys(false)
final case class EmbeddedUnitLine(
    schemaVersion: String,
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
    provenance: Provenance,
    modelVersion: String,
    embedding: Vector[Float]
) {
  def toEmbeddedUnit: EmbeddedUnit =
    EmbeddedUnit(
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
      ),
      embedding,
      modelVersion
    )
}

object EmbeddedUnitLine {
  val SchemaVersion = "embedded-unit-v1"
  implicit val rw: ReadWriter[EmbeddedUnitLine] = macroRW

  def of(e: EmbeddedUnit): EmbeddedUnitLine = {
    val u = e.unit
    EmbeddedUnitLine(
      SchemaVersion,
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
      u.provenance,
      e.modelVersion,
      e.embedding
    )
  }
}

/** One part file declared by an embedded-units manifest. */
final case class EmbeddedUnitPart(path: String, recordCount: Long, bytes: Long, sha256: String)
object EmbeddedUnitPart {
  implicit val rw: ReadWriter[EmbeddedUnitPart] = macroRW
}

/** `_manifest.json` of an embedded-units directory (schema `embedded-units-manifest-v1`). */
@allowUnknownKeys(false)
final case class EmbeddedUnitManifest(
    schemaVersion: String,
    runId: String,
    format: String,
    files: Vector[EmbeddedUnitPart]
)
object EmbeddedUnitManifest {
  implicit val rw: ReadWriter[EmbeddedUnitManifest] = macroRW
}

/**
 * A verified embedded-units directory: the decoded units (in file and line order) and every line
 * that could not become a unit, as a reject with a stable code.
 */
final case class EmbeddedUnitInput(
    runId: String,
    manifestHash: String,
    files: Int,
    lines: Long,
    units: Vector[EmbeddedUnit],
    rejects: Vector[RejectedRecord]
)

/** What [[EmbeddedUnitFile.write]] did. */
final case class EmbeddedUnitWrite(prefix: S3Location, filesCreated: Int, filesAlreadyPresent: Int)

/**
 * The embedded-units data contract: precomputed embeddings handed to the vector loader's direct
 * path ([[VectorLoader.load]]). This is the storage-owned seam between rag's embedding step (which
 * owns the text and the model call and may write the directory with [[write]]) and the storage
 * `vector-load` entry point (which reads it with [[read]]).
 *
 * Layout, in the semantic-context bucket (`storage.ragBucket`):
 * `semantic-context/embedded-units/run=<runId>/` holding `part-NNNNN.jsonl.gz` files (UTF-8 JSON
 * Lines, gzip, one [[EmbeddedUnitLine]] per line, lines ordered by chunk ID, at most
 * [[MaxRecordsPerFile]] lines per file) and `_manifest.json` ([[EmbeddedUnitManifest]]: run ID,
 * format `jsonl-gzip`, and per file its path relative to the directory, record count, byte length
 * and lowercase-hex SHA-256 of the compressed bytes). Every object is written put-if-absent with
 * deterministic bytes, the manifest last, so a rewrite of the same units is a no-op and a different
 * set of units for the same run is a CONFLICT.
 *
 * A reader refuses the whole directory (before any unit reaches a store) when the manifest is
 * missing, malformed or names another run, when a declared file is missing, unlisted, or differs
 * from the manifest in length, hash or record count, or when the declared totals exceed the
 * caller's bounds. The problem codes are those of the Spark load export ([[ExportProblem]]). S3
 * directory markers (zero-byte keys ending in `/`) in the directory are not data and are ignored;
 * they count toward the 1000-object listing bound ([[scholarchain.storage.s3.DataListing]]).
 */
object EmbeddedUnitFile {
  val Stage = "embedded-units"
  val ManifestFile = "_manifest.json"
  val ManifestSchema = "embedded-units-manifest-v1"
  val Format = "jsonl-gzip"
  val Dataset = "embedded-units"
  val MaxRecordsPerFile = 5000
  val MaxManifestBytes: Long = 4L * 1024 * 1024
  private val MaxListing = 1000
  private val PartFile = """part-[0-9]{5}\.jsonl\.gz""".r

  /** `semantic-context/embedded-units/run=<runId>/` in the semantic-context bucket. */
  def prefix(layout: S3Layout, runId: String): Either[String, S3Location] =
    layout.runPrefix(S3Zone.SemanticContext, Stage, runId)

  /** Gzip with a fixed header (Java writes mtime 0), so equal text gives equal bytes. */
  def gzip(text: String): Array[Byte] = {
    val bos = new ByteArrayOutputStream()
    val gz = new GZIPOutputStream(bos)
    try gz.write(text.getBytes(StandardCharsets.UTF_8))
    finally gz.close()
    bos.toByteArray
  }

  /**
   * The files of one directory for already encoded lines, in the given order: the part files and,
   * last, the manifest. Pure; [[write]] stores exactly these bytes.
   */
  def render(runId: String, lines: Vector[String]): Vector[(String, Array[Byte])] = {
    val parts = lines.grouped(MaxRecordsPerFile).toVector.zipWithIndex.map { case (ls, i) =>
      f"part-$i%05d.jsonl.gz" -> (ls, gzip(ls.map(_ + "\n").mkString))
    }
    val manifest = ujson.Obj(
      "schemaVersion" -> ManifestSchema,
      "runId" -> runId,
      "format" -> Format,
      "files" -> ujson.Arr.from(parts.map { case (path, (ls, bytes)) =>
        ujson.Obj(
          "path" -> path,
          "recordCount" -> ls.size,
          "bytes" -> bytes.length,
          "sha256" -> SparkLoadExport.sha256Hex(bytes)
        )
      })
    )
    parts.map { case (path, (_, bytes)) => path -> bytes } :+
      (ManifestFile -> ujson.write(manifest, indent = 2).getBytes(StandardCharsets.UTF_8))
  }

  /**
   * Writes the embedded units of one run (rag's seam). Every unit must satisfy the [[TextUnit]]
   * contract (provenance included: nothing is defaulted), belong to `runId`, carry a non-empty
   * embedding, and have a distinct chunk ID; otherwise nothing is written (INVALID_REQUEST).
   */
  def write(
      objects: ObjectStore,
      layout: S3Layout,
      runId: String,
      units: Vector[EmbeddedUnit]
  ): Either[StorageError, EmbeddedUnitWrite] = {
    val problems = units.flatMap { e =>
      val id = Option(e).flatMap(x => Option(x.unit)).flatMap(u => Option(u.chunkId))
        .getOrElse("unknown")
      val unitErrs =
        if (e == null || e.unit == null) Vector("unit missing") else TextUnit.validate(e.unit)
      val more =
        (if (e != null && e.unit != null && e.unit.runId != runId) Vector("unit of another run")
         else Vector.empty) ++
          (if (e != null && (e.embedding == null || e.embedding.isEmpty))
             Vector("embedding empty")
           else Vector.empty)
      (unitErrs ++ more).map(m => s"$id: $m")
    }
    val dupes = units.flatMap(e => Option(e).flatMap(x => Option(x.unit)).map(_.chunkId))
      .groupBy(identity).collect { case (k, vs) if vs.size > 1 => k }.toVector.sorted
    if (!RunId.isValid(runId)) Left(StorageError.Invalid("malformed run ID"))
    else if (problems.nonEmpty)
      Left(StorageError.Invalid(problems.take(20).mkString("; ")))
    else if (dupes.nonEmpty)
      Left(StorageError.Invalid(s"duplicate chunk IDs: ${dupes.take(20).mkString(", ")}"))
    else {
      val lines =
        units.sortBy(_.unit.chunkId)(IdOrdering).map(e => writeJson(EmbeddedUnitLine.of(e)))
      for {
        dir <- prefix(layout, runId).left.map(StorageError.Invalid(_))
        outcomes <- render(runId, lines).foldLeft[Either[StorageError, Vector[PutOutcome]]](
          Right(Vector.empty)
        ) { case (acc, (path, bytes)) =>
          acc.flatMap { os =>
            objects.putIfAbsent(
              S3Location(dir.bucket, dir.key + path),
              bytes,
              ObjectMetadata(
                ContentHash.ofBytes(bytes),
                if (path == ManifestFile) ManifestSchema else EmbeddedUnitLine.SchemaVersion,
                runId,
                if (path == ManifestFile) "application/json" else "application/gzip",
                Vector(s"$Stage:$runId")
              )
            ).map(os :+ _)
          }
        }
      } yield EmbeddedUnitWrite(
        dir,
        outcomes.count(_ == PutOutcome.Created),
        outcomes.count(_ == PutOutcome.AlreadyPresent)
      )
    }
  }

  private def p(code: String, detail: String) = ExportProblem(code, detail)

  /** Whether a raw line object lacks a usable `provenance` (absent or null). */
  private def provenanceAbsent(v: ujson.Value): Boolean =
    v.objOpt.forall(o => o.get("provenance").forall(_ == ujson.Null))

  /** One line as a unit, or the reject explaining why it is not one. */
  def decodeLine(
      runId: String,
      location: String,
      line: String
  ): Either[RejectedRecord, EmbeddedUnit] = {
    val hash = Some(ContentHash.ofText(line))
    def rej(key: String, code: String, detail: String, run: Option[String]) =
      RejectedRecord.of(VectorLoaderTarget, Dataset, key, Vector(code), detail, run, hash)
    val json =
      try Right(ujson.read(line))
      catch { case NonFatal(e) => Left(e.getClass.getSimpleName) }
    json match {
      case Left(m) => Left(rej(location, RejectCode.MalformedRow, s"not JSON: $m", None))
      case Right(v) =>
        val key = v.objOpt.flatMap(_.get("chunkId")).flatMap(_.strOpt).getOrElse(location)
        val run = v.objOpt.flatMap(_.get("runId")).flatMap(_.strOpt)
        if (provenanceAbsent(v))
          Left(rej(key, RejectCode.MissingProvenance, "provenance missing", run))
        else if (
          !v.objOpt.flatMap(_.get("schemaVersion")).flatMap(_.strOpt)
            .contains(EmbeddedUnitLine.SchemaVersion)
        )
          Left(rej(key, RejectCode.ContractViolation, "schemaVersion", run))
        else
          (try Right(readJson[EmbeddedUnitLine](v))
          catch { case NonFatal(e) => Left(e.getClass.getSimpleName) }) match {
            case Left(m) =>
              Left(rej(key, RejectCode.MalformedRow, s"not an embedded unit: $m", run))
            case Right(l) if l.runId != runId =>
              Left(rej(key, RejectCode.RunMismatch, s"unit of run ${l.runId}", Some(l.runId)))
            case Right(l) => Right(l.toEmbeddedUnit)
          }
    }
  }

  /** The reject target of the vector loader, shared with [[VectorLoader]]. */
  val VectorLoaderTarget = "s3-vectors"

  /**
   * Reads and verifies the embedded-units directory `dir` of `runId` (see the object
   * documentation), bounded by `maxRecords` declared lines and `maxBytes` declared compressed
   * bytes. Lines that do not decode become rejects (MALFORMED_ROW, MISSING_PROVENANCE,
   * CONTRACT_VIOLATION, RUN_MISMATCH); the unit contract itself is checked by the loader.
   */
  def read(
      objects: ObjectStore,
      dir: S3Location,
      runId: String,
      maxRecords: Int,
      maxBytes: Long
  ): Either[Vector[ExportProblem], EmbeddedUnitInput] = {
    val base = dir.key.stripSuffix("/") + "/"
    def loc(rel: String) = S3Location(dir.bucket, base + rel)
    objects.getBytes(loc(ManifestFile), MaxManifestBytes) match {
      case Left(e) => Left(Vector(p(ExportProblem.ReadFailed, s"$ManifestFile: $e")))
      case Right(None) => Left(Vector(p(ExportProblem.MissingManifest, loc(ManifestFile).uri)))
      case Right(Some(mbytes)) =>
        val parsed =
          try Right(readJson[EmbeddedUnitManifest](new String(mbytes, StandardCharsets.UTF_8)))
          catch { case NonFatal(e) => Left(e.getClass.getSimpleName) }
        parsed match {
          case Left(m) => Left(Vector(p(ExportProblem.MalformedManifest, s"$ManifestFile: $m")))
          case Right(m) => verify(objects, loc, m, mbytes, runId, maxRecords, maxBytes, base, dir)
        }
    }
  }

  private def verify(
      objects: ObjectStore,
      loc: String => S3Location,
      m: EmbeddedUnitManifest,
      mbytes: Array[Byte],
      runId: String,
      maxRecords: Int,
      maxBytes: Long,
      base: String,
      dir: S3Location
  ): Either[Vector[ExportProblem], EmbeddedUnitInput] = {
    val pre = Vector.newBuilder[ExportProblem]
    if (m.schemaVersion != ManifestSchema)
      pre += p(ExportProblem.UnsupportedSchema, s"schemaVersion must be $ManifestSchema")
    if (m.format != Format) pre += p(ExportProblem.UnsupportedSchema, s"format must be $Format")
    if (m.runId != runId)
      pre += p(ExportProblem.RunMismatch, s"manifest run ${m.runId}, expected $runId")
    m.files.filterNot(f => f.path != null && PartFile.pattern.matcher(f.path).matches())
      .foreach(f => pre += p(ExportProblem.UnsafePath, String.valueOf(f.path)))
    if (m.files.map(_.path).distinct.size != m.files.size)
      pre += p(ExportProblem.MalformedManifest, "a file is declared twice")
    if (m.files.exists(f => f.recordCount < 0 || f.bytes < 0))
      pre += p(ExportProblem.MalformedManifest, "negative recordCount or bytes")
    val records = m.files.map(_.recordCount).sum
    val bytes = m.files.map(_.bytes).sum
    if (records > maxRecords.toLong)
      pre += p(ExportProblem.OverLimit, s"$records records declared > maxRecords $maxRecords")
    if (bytes > maxBytes) pre += p(ExportProblem.OverLimit, s"$bytes bytes declared > $maxBytes")
    val early = pre.result()
    if (early.nonEmpty) Left(early)
    else {
      val problems = Vector.newBuilder[ExportProblem]
      DataListing.list(objects, dir.bucket, base, MaxListing) match {
        case Left(e) => problems += p(ExportProblem.ReadFailed, s"listing: $e")
        case Right(listing) =>
          if (listing.truncated)
            problems += p(ExportProblem.ListingTruncated, s"$MaxListing or more objects")
          val declared = m.files.map(_.path).toSet + ManifestFile
          // Directory markers (zero-byte `.../` keys) are not data and are not files to declare.
          listing.objects.map(
            _.location.key.stripPrefix(base)
          ).filterNot(declared.contains).foreach(k =>
            problems += p(ExportProblem.UnlistedFile, k)
          )
      }
      val verified = m.files.flatMap { f =>
        objects.getBytes(loc(f.path), f.bytes) match {
          case Left(StorageError.LimitExceeded(_)) =>
            problems += p(ExportProblem.ByteLengthMismatch, s"${f.path}: larger than ${f.bytes}")
            None
          case Left(e) => problems += p(ExportProblem.ReadFailed, s"${f.path}: $e"); None
          case Right(None) => problems += p(ExportProblem.MissingFile, f.path); None
          case Right(Some(b)) if b.length.toLong != f.bytes =>
            problems += p(ExportProblem.ByteLengthMismatch, s"${f.path}: ${b.length} bytes")
            None
          case Right(Some(b)) if SparkLoadExport.sha256Hex(b) != f.sha256 =>
            problems += p(ExportProblem.Sha256Mismatch, f.path); None
          case Right(Some(b)) =>
            SparkLoadExport.countRecords(b) match {
              case Left(e) => problems += p(ExportProblem.NotGzip, s"${f.path}: $e"); None
              case Right(n) if n != f.recordCount =>
                problems += p(ExportProblem.RecordCountMismatch, s"${f.path}: $n records")
                None
              case Right(_) => Some(f -> b)
            }
        }
      }
      val ps = problems.result()
      if (ps.nonEmpty) Left(ps)
      else {
        val units = Vector.newBuilder[EmbeddedUnit]
        val rejects = Vector.newBuilder[RejectedRecord]
        var n = 0L
        verified.foreach { case (f, b) =>
          SparkLoadExport.lines(b).zipWithIndex.filter(_._1.trim.nonEmpty).foreach {
            case (line, i) =>
              n += 1
              decodeLine(runId, s"${f.path}:${i + 1}", line) match {
                case Right(u) => units += u
                case Left(r) => rejects += r
              }
          }
        }
        Right(EmbeddedUnitInput(
          runId,
          ContentHash.ofBytes(mbytes),
          verified.size,
          n,
          units.result(),
          rejects.result()
        ))
      }
    }
  }
}
