package scholarchain.storage.rows

import java.io.{BufferedReader, ByteArrayInputStream, InputStreamReader}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.zip.GZIPInputStream

import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

import scholarchain.core.ids.{ContentHash, Hashing, RunId}
import scholarchain.storage.common.StorageError
import scholarchain.storage.s3.{DataListing, ObjectStore, S3Layout, S3Location}

/** One part file of a load-export dataset, as declared by the manifest. */
final case class ExportFile(path: String, recordCount: Long, bytes: Long, sha256: String)

/** One dataset of the load export, as declared by the manifest. */
final case class ExportDataset(
    name: String,
    schemaVersion: String,
    path: String,
    recordCount: Long,
    parquetRecordCount: Option[Long],
    files: Vector[ExportFile]
)

/** `load-exports/_manifest.json` (schema `graph-load-export-v1`), parsed and shape-checked. */
final case class LoadExportManifest(
    runId: String,
    datasets: Map[String, ExportDataset],
    manifestSha256: String
)

/** Why a load export was refused. `code` is stable; `detail` names the file or field. */
final case class ExportProblem(code: String, detail: String)

object ExportProblem {
  val MissingManifest = "LOAD_EXPORT_MISSING_MANIFEST"
  val MalformedManifest = "LOAD_EXPORT_MALFORMED_MANIFEST"
  val UnsupportedSchema = "LOAD_EXPORT_UNSUPPORTED_SCHEMA"
  val RunMismatch = "LOAD_EXPORT_RUN_MISMATCH"
  val MissingDataset = "LOAD_EXPORT_MISSING_DATASET"
  val DatasetSchemaMismatch = "LOAD_EXPORT_DATASET_SCHEMA_MISMATCH"
  val UnsafePath = "LOAD_EXPORT_UNSAFE_PATH"
  val CountMismatch = "LOAD_EXPORT_COUNT_MISMATCH"
  val MissingFile = "LOAD_EXPORT_MISSING_FILE"
  val UnlistedFile = "LOAD_EXPORT_UNLISTED_FILE"
  val ListingTruncated = "LOAD_EXPORT_LISTING_TRUNCATED"
  val ByteLengthMismatch = "LOAD_EXPORT_BYTE_LENGTH_MISMATCH"
  val Sha256Mismatch = "LOAD_EXPORT_SHA256_MISMATCH"
  val RecordCountMismatch = "LOAD_EXPORT_RECORD_COUNT_MISMATCH"
  val NotGzip = "LOAD_EXPORT_NOT_GZIP"
  val OverLimit = "LOAD_EXPORT_OVER_LIMIT"
  val ReadFailed = "LOAD_EXPORT_READ_FAILED"
  val MissingAnalyticsManifest = "LOAD_EXPORT_MISSING_ANALYTICS_MANIFEST"
  val ManifestHashMismatch = "LOAD_EXPORT_MANIFEST_HASH_MISMATCH"
}

/**
 * Where a Spark run directory's files are read from. Paths are relative to the run directory, as in
 * the manifest (`pathsRelativeTo: runDirectory`).
 */
trait ExportSource {
  def describe: String

  /** The bytes of one file, or None when absent; LIMIT_EXCEEDED when larger than `maxBytes`. */
  def read(relativePath: String, maxBytes: Long): Either[StorageError, Option[Array[Byte]]]

  /**
   * Relative paths of every file below `relativeDir`, at most `maxEntries`. Directories are not
   * files: a local source lists regular files only, and an S3 source drops directory markers
   * (zero-byte keys ending in `/`). A source that cannot list everything below `relativeDir` within
   * `maxEntries` either returns `maxEntries` paths or LIMIT_EXCEEDED; both are a truncated listing.
   */
  def list(relativeDir: String, maxEntries: Int): Either[StorageError, Vector[String]]
}

object ExportSource {

  /**
   * A run directory in S3 (`s3://<graphBucket>/.../run=<runId>/`), read through the port. `list`
   * drops S3 directory markers ([[DataListing]]); markers count toward `maxEntries`, and a listing
   * that returns `maxEntries` objects (markers included) is LIMIT_EXCEEDED, so a full page whose
   * markers were dropped can never pass for a complete directory (fail closed).
   */
  def objectStore(store: ObjectStore, runDirectory: S3Location): ExportSource = new ExportSource {
    private val base = runDirectory.key.stripSuffix("/") + "/"
    val describe: String = s"s3://${runDirectory.bucket}/$base"
    def read(relativePath: String, maxBytes: Long): Either[StorageError, Option[Array[Byte]]] =
      store.getBytes(S3Location(runDirectory.bucket, base + relativePath), maxBytes)
    def list(relativeDir: String, maxEntries: Int): Either[StorageError, Vector[String]] = {
      val prefix = base + relativeDir.stripSuffix("/") + "/"
      DataListing.list(store, runDirectory.bucket, prefix, maxEntries).flatMap { l =>
        if (l.truncated)
          Left(StorageError.LimitExceeded(
            s"$describe$relativeDir: listing returned $maxEntries objects (directory markers included)"
          ))
        else Right(l.objects.map(_.location.key.stripPrefix(base)))
      }
    }
  }

  /** A run directory on a local file system (local bounded runs and tests). */
  def localDirectory(runDirectory: Path): ExportSource = new ExportSource {
    private val root = runDirectory.toAbsolutePath.normalize()
    val describe: String = root.toString
    private def resolve(rel: String): Either[StorageError, Path] = {
      val p = root.resolve(rel).normalize()
      if (p.startsWith(root)) Right(p)
      else Left(StorageError.Invalid(s"'$rel' escapes the run directory"))
    }
    def read(relativePath: String, maxBytes: Long): Either[StorageError, Option[Array[Byte]]] =
      resolve(relativePath).flatMap { p =>
        try
          if (!Files.isRegularFile(p)) Right(None)
          else if (Files.size(p) > maxBytes)
            Left(StorageError.LimitExceeded(s"$relativePath is ${Files.size(p)} bytes > $maxBytes"))
          else Right(Some(Files.readAllBytes(p)))
        catch {
          case NonFatal(e) =>
            Left(StorageError.Transient(s"$relativePath: ${e.getClass.getSimpleName}"))
        }
      }
    def list(relativeDir: String, maxEntries: Int): Either[StorageError, Vector[String]] =
      resolve(relativeDir).flatMap { d =>
        try
          if (!Files.isDirectory(d)) Right(Vector.empty)
          else {
            val s = Files.walk(d)
            try
              Right(
                s.iterator()
                  .asScala
                  .filter(Files.isRegularFile(_))
                  .map(f => root.relativize(f).toString.replace(java.io.File.separatorChar, '/'))
                  .take(maxEntries)
                  .toVector
                  .sorted
              )
            finally s.close()
          }
        catch {
          case NonFatal(e) =>
            Left(StorageError.Transient(s"$relativeDir: ${e.getClass.getSimpleName}"))
        }
      }
  }
}

/**
 * A load export whose manifest and every requested file were verified: each file's byte length,
 * lowercase-hex SHA-256 of the compressed bytes, and decompressed record count equal the manifest,
 * each dataset's file counts sum to its `recordCount`, and no unlisted file sits in a requested
 * dataset directory. Rows are served from the verified bytes held here, so nothing read after
 * verification can differ from what was verified.
 */
final class VerifiedLoadExport private[rows] (
    val manifest: LoadExportManifest,
    verified: Map[String, Vector[(ExportFile, Array[Byte])]]
) {
  def datasets: Vector[String] = verified.keys.toVector.sorted

  /** JSON Lines rows of one verified dataset, file by file in manifest order. */
  def rowSource(dataset: String): Either[String, RowSource] =
    verified.get(dataset).toRight(s"dataset $dataset was not opened").map { files =>
      val name = dataset
      new RowSource {
        def dataset: String = name
        def open(): Iterator[Either[RowError, SourceRow]] =
          files.iterator.flatMap { case (f, bytes) =>
            RowSource.jsonLines(name, f.path, () => SparkLoadExport.lines(bytes)).open()
          }
      }
    }
}

/**
 * Reader of the Spark load export (`<runDir>/load-exports/`, schema `graph-load-export-v1`, written
 * by spark-engineer's LoadExport): gzip JSON Lines part files plus `_manifest.json`. A run with a
 * missing, malformed or mismatching manifest, or with any file that differs from it, is refused as
 * a whole before any row reaches a loader.
 *
 * The manifest itself is anchored in the run's dataset manifest: `graph-analytics-manifest.json`
 * (schema `graph-analytics-manifest-v1`, written by spark-engineer's GraphAnalyticsPipeline before
 * the load export's commit marker) records `loadExport.manifestSha256` = `sha256:<hex>` of the
 * `_manifest.json` bytes, with `loadExport.manifest` = `load-exports/_manifest.json` and
 * `loadExport.schemaVersion` = `graph-load-export-v1`. A manifest whose hash differs (for example a
 * consistent rewrite of the manifest and its part files) is refused before any part file is read.
 */
object SparkLoadExport {
  val SchemaVersion = "graph-load-export-v1"
  val ManifestPath = "load-exports/_manifest.json"
  val AnalyticsManifestPath = "graph-analytics-manifest.json"
  val AnalyticsManifestSchema = "graph-analytics-manifest-v1"
  val Format = "jsonl-gzip"
  val PathsRelativeTo = "runDirectory"

  /** Dataset name -> row schema version, as exported by Spark. */
  val DatasetSchemas: Map[String, String] = Map(
    "graph-nodes" -> "graph-node-v1",
    "graph-edges" -> "graph-edge-v1",
    "coauthor-edges" -> "coauthor-edge-v1",
    "supporting-work-ids" -> "supporting-work-v1",
    "researcher-metrics" -> "researcher-metrics-v2",
    "semantic-summaries" -> "semantic-summary-v1"
  )

  /** Datasets the Neptune plan reads. */
  val NeptuneDatasets: Set[String] =
    Set("graph-nodes", "graph-edges", "coauthor-edges", "supporting-work-ids")

  val MaxManifestBytes: Long = 4L * 1024 * 1024

  /** Self-imposed in-memory bound on the compressed bytes of one open (not a service limit). */
  val MaxCompressedBytesCap: Long = 1024L * 1024 * 1024

  /** Self-imposed bound on decompressed bytes per file (gzip-bomb guard). */
  val MaxDecompressedBytesPerFile: Long = 8L * 1024 * 1024 * 1024

  private val PartFile = """part-[0-9]{5}\.jsonl\.gz"""
  private val MaxListing = 1000

  def sha256Hex(bytes: Array[Byte]): String = Hashing.sha256Hex(bytes)

  private def p(code: String, detail: String) = ExportProblem(code, detail)

  private def nonNegativeLong(v: ujson.Value): Option[Long] = v match {
    case ujson.Num(d) if d >= 0 && d == math.rint(d) && d < 9.007199254740992e15 => Some(d.toLong)
    case _ => None
  }

  def parseManifest(bytes: Array[Byte]): Either[Vector[ExportProblem], LoadExportManifest] = {
    val bad = (d: String) => Left(Vector(p(ExportProblem.MalformedManifest, d)))
    val json =
      try Right(ujson.read(new String(bytes, StandardCharsets.UTF_8)))
      catch { case NonFatal(_) => Left(Vector(p(ExportProblem.MalformedManifest, "not JSON"))) }
    json.flatMap {
      case root: ujson.Obj =>
        val o = root.value
        val problems = Vector.newBuilder[ExportProblem]
        def str(k: String): Option[String] = o.get(k).flatMap(_.strOpt)
        if (!str("schemaVersion").contains(SchemaVersion))
          problems += p(
            ExportProblem.UnsupportedSchema,
            s"schemaVersion ${str("schemaVersion").getOrElse("missing")}, expected $SchemaVersion"
          )
        if (!str("format").contains(Format))
          problems += p(ExportProblem.UnsupportedSchema, s"format must be $Format")
        if (!str("pathsRelativeTo").contains(PathsRelativeTo))
          problems +=
            p(ExportProblem.UnsupportedSchema, s"pathsRelativeTo must be $PathsRelativeTo")
        val runId = str("runId").filter(RunId.isValid)
        if (runId.isEmpty) problems +=
          p(ExportProblem.MalformedManifest, "runId missing or malformed")
        val datasets = o.get("datasets").flatMap(_.objOpt) match {
          case None =>
            problems += p(ExportProblem.MalformedManifest, "datasets must be an object"); Map.empty
          case Some(ds) =>
            ds.toVector.flatMap { case (name, v) =>
              parseDataset(name, v) match {
                case Left(ps) => problems ++= ps; None
                case Right(d) => Some(name -> d)
              }
            }.toMap
        }
        val ps = problems.result()
        if (ps.nonEmpty) Left(ps)
        else Right(LoadExportManifest(runId.get, datasets, sha256Hex(bytes)))
      case _ => bad("manifest is not a JSON object")
    }
  }

  private def parseDataset(
      name: String,
      v: ujson.Value
  ): Either[Vector[ExportProblem], ExportDataset] = {
    val problems = Vector.newBuilder[ExportProblem]
    def mal(d: String): Unit = {
      problems += p(ExportProblem.MalformedManifest, s"$name: $d")
      ()
    }
    v.objOpt match {
      case None => Left(Vector(p(ExportProblem.MalformedManifest, s"$name: not an object")))
      case Some(o) =>
        val schema = o.get("schemaVersion").flatMap(_.strOpt).getOrElse("")
        val path = o.get("path").flatMap(_.strOpt).getOrElse("")
        val count = o.get("recordCount").flatMap(nonNegativeLong)
        val parquet = o.get("parquetRecordCount") match {
          case None | Some(ujson.Null) => Right(None)
          case Some(x) => nonNegativeLong(x).map(Some(_)).toRight(())
        }
        if (count.isEmpty) mal("recordCount must be a non-negative integer")
        if (parquet.isLeft) mal("parquetRecordCount must be a non-negative integer")
        DatasetSchemas.get(name).foreach(expected =>
          if (schema != expected)
            problems +=
              p(ExportProblem.DatasetSchemaMismatch, s"$name: $schema, expected $expected")
        )
        if (path != s"load-exports/$name")
          problems += p(ExportProblem.UnsafePath, s"$name: path '$path' is not load-exports/$name")
        val files = o.get("files").flatMap(_.arrOpt) match {
          case None => mal("files must be an array"); Vector.empty
          case Some(fs) =>
            fs.toVector.zipWithIndex.flatMap { case (f, i) =>
              val fo = f.objOpt.getOrElse(scala.collection.mutable.LinkedHashMap.empty[
                String,
                ujson.Value
              ])
              val fp = fo.get("path").flatMap(_.strOpt)
              val rc = fo.get("recordCount").flatMap(nonNegativeLong)
              val by = fo.get("bytes").flatMap(nonNegativeLong)
              val sh = fo.get("sha256").flatMap(_.strOpt).filter(Hashing.isHex64)
              (fp, rc, by, sh) match {
                case (Some(fpath), Some(r), Some(b), Some(h)) =>
                  val leaf = fpath.stripPrefix(s"$path/")
                  if (
                    !fpath.startsWith(s"$path/") || !leaf.matches(PartFile) ||
                    S3Layout.requireRelative(fpath).isLeft
                  ) {
                    problems += p(ExportProblem.UnsafePath, s"$name: file path '$fpath'")
                    None
                  } else Some(ExportFile(fpath, r, b, h))
                case _ =>
                  mal(s"files[$i] needs path, recordCount, bytes and a lowercase hex sha256")
                  None
              }
            }
        }
        if (files.map(_.path).distinct.size != files.size) mal("duplicate file paths")
        // The file sum is meaningful only when every declared file entry was accepted.
        val allFilesAccepted = o.get("files").flatMap(_.arrOpt).exists(_.size == files.size)
        for (c <- count) {
          val sum = files.map(_.recordCount).sum
          if (allFilesAccepted && sum != c)
            problems +=
              p(ExportProblem.CountMismatch, s"$name: files hold $sum records, recordCount $c")
          parquet.toOption.flatten.foreach(pc =>
            if (pc != c)
              problems +=
                p(ExportProblem.CountMismatch, s"$name: parquetRecordCount $pc != recordCount $c")
          )
        }
        val ps = problems.result()
        if (ps.nonEmpty) Left(ps)
        else Right(ExportDataset(name, schema, path, count.get, parquet.toOption.flatten, files))
    }
  }

  /**
   * Streams the decompressed bytes once, counting non-blank lines, bounded by
   * [[MaxDecompressedBytesPerFile]]. Left on a gzip error or an exceeded bound.
   */
  def countRecords(bytes: Array[Byte]): Either[String, Long] =
    try {
      val in = new GZIPInputStream(new ByteArrayInputStream(bytes), 65536)
      try {
        val buf = new Array[Byte](65536)
        var total = 0L
        var lines = 0L
        var content = false
        var n = in.read(buf)
        while (n >= 0) {
          total += n
          if (total > MaxDecompressedBytesPerFile)
            throw new IllegalStateException("decompressed size over bound")
          var i = 0
          while (i < n) {
            val b = buf(i)
            if (b == '\n'.toByte) { if (content) lines += 1; content = false }
            else if (b != ' '.toByte && b != '\t'.toByte && b != '\r'.toByte) content = true
            i += 1
          }
          n = in.read(buf)
        }
        if (content) lines += 1
        Right(lines)
      } finally in.close()
    } catch {
      case e: IllegalStateException => Left(e.getMessage)
      case NonFatal(e) => Left(s"not gzip: ${e.getClass.getSimpleName}")
    }

  /** Decompressed lines of verified bytes; the stream is closed when the iterator is exhausted. */
  def lines(bytes: Array[Byte]): Iterator[String] = {
    val reader = new BufferedReader(
      new InputStreamReader(
        new GZIPInputStream(new ByteArrayInputStream(bytes)),
        StandardCharsets.UTF_8
      )
    )
    new Iterator[String] {
      private var nextLine: String = reader.readLine()
      if (nextLine == null) reader.close()
      def hasNext: Boolean = nextLine != null
      def next(): String = {
        if (nextLine == null) throw new NoSuchElementException("no more lines")
        val l = nextLine
        nextLine = reader.readLine()
        if (nextLine == null) reader.close()
        l
      }
    }
  }

  /**
   * Reads and verifies the manifest and every file of `datasets`, then returns the verified export.
   * Refused, with every problem found, when: the manifest is missing or malformed, its runId is not
   * `expectedRunId`, a requested dataset is missing, the declared record total exceeds `maxRecords`
   * or the declared bytes exceed `maxCompressedBytes`, a file is missing, unlisted, or differs from
   * the manifest in byte length, SHA-256 or record count.
   */
  def open(
      source: ExportSource,
      expectedRunId: String,
      datasets: Set[String],
      maxRecords: Long,
      maxCompressedBytes: Long
  ): Either[Vector[ExportProblem], VerifiedLoadExport] =
    if (maxCompressedBytes < 1 || maxCompressedBytes > MaxCompressedBytesCap)
      Left(Vector(p(
        ExportProblem.OverLimit,
        s"maxCompressedBytes outside 1..$MaxCompressedBytesCap"
      )))
    else
      source.read(ManifestPath, MaxManifestBytes) match {
        case Left(e) => Left(Vector(p(ExportProblem.ReadFailed, s"$ManifestPath: $e")))
        case Right(None) =>
          Left(Vector(p(ExportProblem.MissingManifest, s"${source.describe}$ManifestPath")))
        case Right(Some(mbytes)) =>
          parseManifest(mbytes).flatMap(m =>
            checkAnchor(source, m, mbytes).flatMap(_ =>
              verify(source, m, expectedRunId, datasets, maxRecords, maxCompressedBytes)
            )
          )
      }

  /**
   * Checks the manifest bytes against `graph-analytics-manifest.json` `loadExport.manifestSha256`
   * and the run ID recorded there. Reads only that file (bounded by [[MaxManifestBytes]]).
   */
  def checkAnchor(
      source: ExportSource,
      m: LoadExportManifest,
      manifestBytes: Array[Byte]
  ): Either[Vector[ExportProblem], Unit] =
    source.read(AnalyticsManifestPath, MaxManifestBytes) match {
      case Left(e) => Left(Vector(p(ExportProblem.ReadFailed, s"$AnalyticsManifestPath: $e")))
      case Right(None) =>
        Left(Vector(p(
          ExportProblem.MissingAnalyticsManifest,
          s"${source.describe}$AnalyticsManifestPath"
        )))
      case Right(Some(bytes)) => checkAnchorBytes(m, manifestBytes, bytes)
    }

  /**
   * The content checks of [[checkAnchor]] on `anchorBytes`, the bytes of
   * `graph-analytics-manifest.json` already read by the caller (within [[MaxManifestBytes]]): its
   * schema, its `loadExport` reference, its run ID, and `loadExport.manifestSha256` against
   * `manifestBytes`. Pure: no store call. For callers that map the anchor's read errors themselves.
   */
  def checkAnchorBytes(
      m: LoadExportManifest,
      manifestBytes: Array[Byte],
      anchorBytes: Array[Byte]
  ): Either[Vector[ExportProblem], Unit] = {
    val bad = (d: String) =>
      Left(Vector(p(ExportProblem.MalformedManifest, s"$AnalyticsManifestPath: $d")))
    val parsed =
      try Right(ujson.read(new String(anchorBytes, StandardCharsets.UTF_8)))
      catch { case NonFatal(_) => Left(()) }
    parsed match {
      case Left(()) => bad("not JSON")
      case Right(root) =>
        val o = root.objOpt.getOrElse(
          scala.collection.mutable.LinkedHashMap.empty[String, ujson.Value]
        )
        def str(v: Option[ujson.Value]): Option[String] = v.flatMap(_.strOpt)
        val le = o.get("loadExport").flatMap(_.objOpt)
        val recorded = str(le.flatMap(_.get("manifestSha256")))
        if (!str(o.get("schemaVersion")).contains(AnalyticsManifestSchema))
          Left(Vector(p(
            ExportProblem.UnsupportedSchema,
            s"$AnalyticsManifestPath: schemaVersion must be $AnalyticsManifestSchema"
          )))
        else if (le.isEmpty || recorded.forall(h => !ContentHash.isValid(h)))
          bad("loadExport.manifestSha256 missing or malformed")
        else if (
          !str(le.flatMap(_.get("manifest"))).contains(ManifestPath) ||
          !str(le.flatMap(_.get("schemaVersion"))).contains(SchemaVersion)
        ) bad(s"loadExport must name $ManifestPath with schema $SchemaVersion")
        else if (!str(o.get("runId")).contains(m.runId))
          Left(Vector(p(
            ExportProblem.RunMismatch,
            s"$AnalyticsManifestPath names run ${str(o.get("runId")).getOrElse("none")}, " +
              s"$ManifestPath names ${m.runId}"
          )))
        else if (!recorded.contains(ContentHash.ofBytes(manifestBytes)))
          Left(Vector(p(
            ExportProblem.ManifestHashMismatch,
            s"$ManifestPath is ${ContentHash.ofBytes(manifestBytes)}; " +
              s"$AnalyticsManifestPath records ${recorded.getOrElse("")}"
          )))
        else Right(())
    }
  }

  private def verify(
      source: ExportSource,
      m: LoadExportManifest,
      expectedRunId: String,
      datasets: Set[String],
      maxRecords: Long,
      maxCompressedBytes: Long
  ): Either[Vector[ExportProblem], VerifiedLoadExport] = {
    val pre = Vector.newBuilder[ExportProblem]
    if (m.runId != expectedRunId)
      pre += p(ExportProblem.RunMismatch, s"manifest run ${m.runId}, expected $expectedRunId")
    val missing = datasets.toVector.sorted.filterNot(m.datasets.contains)
    missing.foreach(d => pre += p(ExportProblem.MissingDataset, d))
    val wanted = datasets.toVector.sorted.flatMap(m.datasets.get)
    val records = wanted.map(_.recordCount).sum
    val bytes = wanted.flatMap(_.files).map(_.bytes).sum
    if (records > maxRecords)
      pre += p(ExportProblem.OverLimit, s"$records records declared > maxRecords $maxRecords")
    if (bytes > maxCompressedBytes)
      pre += p(ExportProblem.OverLimit, s"$bytes bytes declared > $maxCompressedBytes")
    val early = pre.result()
    if (early.nonEmpty) Left(early)
    else {
      val problems = Vector.newBuilder[ExportProblem]
      val verified = wanted.map { d =>
        source.list(d.path, MaxListing) match {
          case Left(StorageError.LimitExceeded(m)) =>
            problems += p(ExportProblem.ListingTruncated, s"${d.path}: $m")
          case Left(e) => problems += p(ExportProblem.ReadFailed, s"${d.path}: $e")
          case Right(listed) =>
            if (listed.size >= MaxListing)
              problems += p(ExportProblem.ListingTruncated, s"${d.path}: $MaxListing or more files")
            val declared = d.files.map(_.path).toSet
            // Hadoop's local ChecksumFileSystem writes `.<file>.crc` next to each part file;
            // exactly the sidecar of a declared file is tolerated, any other file is refused.
            val sidecars =
              d.files.map(f => s"${d.path}/.${f.path.stripPrefix(d.path + "/")}.crc").toSet
            listed.filterNot(f => declared.contains(f) || sidecars.contains(f)).foreach(f =>
              problems += p(ExportProblem.UnlistedFile, f)
            )
        }
        d.name -> d.files.flatMap { f =>
          source.read(f.path, f.bytes) match {
            case Left(StorageError.LimitExceeded(_)) =>
              problems +=
                p(ExportProblem.ByteLengthMismatch, s"${f.path}: larger than ${f.bytes} bytes")
              None
            case Left(e) => problems += p(ExportProblem.ReadFailed, s"${f.path}: $e"); None
            case Right(None) => problems += p(ExportProblem.MissingFile, f.path); None
            case Right(Some(b)) =>
              if (b.length.toLong != f.bytes) {
                problems += p(
                  ExportProblem.ByteLengthMismatch,
                  s"${f.path}: ${b.length} bytes, manifest ${f.bytes}"
                )
                None
              } else if (sha256Hex(b) != f.sha256) {
                problems += p(
                  ExportProblem.Sha256Mismatch,
                  s"${f.path}: sha256 ${sha256Hex(b)}, manifest ${f.sha256}"
                )
                None
              } else
                countRecords(b) match {
                  case Left(e) => problems += p(ExportProblem.NotGzip, s"${f.path}: $e"); None
                  case Right(n) if n != f.recordCount =>
                    problems += p(
                      ExportProblem.RecordCountMismatch,
                      s"${f.path}: $n records, manifest ${f.recordCount}"
                    )
                    None
                  case Right(_) => Some(f -> b)
                }
          }
        }
      }
      val ps = problems.result()
      if (ps.nonEmpty) Left(ps) else Right(new VerifiedLoadExport(m, verified.toMap))
    }
  }
}
