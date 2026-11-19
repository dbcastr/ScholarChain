package scholarchain.storage.loaders

import java.io.{BufferedReader, ByteArrayInputStream, InputStream, InputStreamReader}
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

import scholarchain.core.json.CoreJson
import scholarchain.core.model.RunManifest
import scholarchain.storage.rows.{ExportProblem, RowError, RowSource, SourceRow}
import scholarchain.storage.s3.{DataListing, ObjectStore, S3Location}

/**
 * The name-index inputs of one entity-resolution run directory, read from S3: the run's manifest
 * and its `researchers/` and `assignments/` JSON Lines part files.
 */
final case class ErRunInput(
    runId: String,
    policyVersion: String,
    manifest: RunManifest,
    researchers: RowSource,
    assignments: RowSource,
    researchersUri: String,
    files: Int,
    bytes: Long
)

/**
 * Reader of an entity-resolution run directory `<curated bucket>/curated/<stage>/run=<runId>/`, in
 * the layout entity-resolution-engineer's `ResolveCli.writeAll` writes (the same files Spark's
 * `EntityResolutionRun` reads): `run-manifest.json` (a `core` RunManifest whose `parameters` hold
 * `policyVersion`), `researchers/part-NNNNN.jsonl` (`core` CanonicalResearcher) and
 * `assignments/part-NNNNN.jsonl` (`core` MatchDecision). Part files are UTF-8 JSON Lines, plain or
 * gzip (`.jsonl.gz`).
 *
 * The run is refused as a whole, before any row is read by a loader, when the manifest is missing
 * or does not validate as a `core` RunManifest (the `core` validator recomputes the run ID from the
 * content), names another run, or was produced under another ER policy than `expectedPolicy`
 * (configuration `entityResolution.policyVersion`); when a directory is empty, holds anything but
 * part files, or lists 1000 or more objects; or when the part files together exceed `maxBytes`. S3
 * directory markers (zero-byte keys ending in `/`, which S3A and `hadoop fs` create) are not data
 * and are ignored ([[scholarchain.storage.s3.DataListing]]): a directory holding only a marker is
 * still empty, and a non-zero-byte key ending in `/` is still an unexpected file. Markers count
 * toward the 1000-object listing bound, so a full listing page is refused (fail closed). Row-level
 * checks (provenance, run, policy) stay with the name-index builder, which rejects rows and never
 * defaults.
 */
object ErRunReader {
  val RunManifestFile = "run-manifest.json"
  val ResearchersDir = "researchers"
  val AssignmentsDir = "assignments"
  val PolicyParameter = "policyVersion"
  val MaxManifestBytes: Long = 4L * 1024 * 1024
  private val MaxListing = 1000
  private val PartFile = """part-[0-9]{5}\.jsonl(\.gz)?""".r

  private def p(code: String, detail: String) = ExportProblem(code, detail)

  /** Lines of a plain or gzip JSON Lines file (gzip is detected by its magic bytes). */
  def lines(bytes: Array[Byte]): Iterator[String] = {
    val raw: InputStream = new ByteArrayInputStream(bytes)
    val in =
      if (bytes.length >= 2 && (bytes(0) & 0xff) == 0x1f && (bytes(1) & 0xff) == 0x8b)
        new GZIPInputStream(raw)
      else raw
    val reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))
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

  def read(
      objects: ObjectStore,
      runDir: S3Location,
      erRunId: String,
      expectedPolicy: String,
      maxBytes: Long
  ): Either[Vector[ExportProblem], ErRunInput] = {
    val base = runDir.key.stripSuffix("/") + "/"
    def loc(rel: String) = S3Location(runDir.bucket, base + rel)
    val manifest: Either[Vector[ExportProblem], RunManifest] =
      objects.getBytes(loc(RunManifestFile), MaxManifestBytes) match {
        case Left(e) => Left(Vector(p(ExportProblem.ReadFailed, s"$RunManifestFile: $e")))
        case Right(None) => Left(Vector(p(ExportProblem.MissingManifest, loc(RunManifestFile).uri)))
        case Right(Some(b)) =>
          CoreJson.decode[RunManifest](new String(b, StandardCharsets.UTF_8)).left.map(e =>
            Vector(p(ExportProblem.MalformedManifest, s"$RunManifestFile: $e"))
          )
      }
    manifest.flatMap { m =>
      val policy = m.parameters.get(PolicyParameter)
      if (m.runId != erRunId)
        Left(Vector(p(ExportProblem.RunMismatch, s"manifest run ${m.runId}, expected $erRunId")))
      else if (!policy.contains(expectedPolicy))
        Left(Vector(p(
          ExportProblem.RunMismatch,
          s"ER run policy ${policy.getOrElse("missing")}, configured $expectedPolicy"
        )))
      else {
        val problems = Vector.newBuilder[ExportProblem]
        var total = 0L
        def dataset(dir: String): Vector[(String, Array[Byte])] = {
          val prefix = base + dir + "/"
          DataListing.list(objects, runDir.bucket, prefix, MaxListing) match {
            case Left(e) => problems += p(ExportProblem.ReadFailed, s"$dir: $e"); Vector.empty
            case Right(listing) =>
              if (listing.truncated)
                problems += p(ExportProblem.ListingTruncated, s"$dir: $MaxListing or more objects")
              // Directory markers (zero-byte `.../` keys from S3A) are not data: dropped here,
              // they are never a part file, never satisfy the dataset, never count toward bytes.
              val names = listing.objects.map(_.location.key.stripPrefix(prefix))
              names.filterNot(n => PartFile.pattern.matcher(n).matches()).foreach(n =>
                problems += p(ExportProblem.UnlistedFile, s"$dir/$n")
              )
              val parts = names.filter(n => PartFile.pattern.matcher(n).matches()).sorted
              if (parts.isEmpty) problems += p(ExportProblem.MissingDataset, dir)
              parts.flatMap { n =>
                val remaining = maxBytes - total
                if (remaining < 1) {
                  problems += p(ExportProblem.OverLimit, s"part files exceed $maxBytes bytes")
                  None
                } else
                  objects.getBytes(loc(s"$dir/$n"), remaining) match {
                    case Left(scholarchain.storage.common.StorageError.LimitExceeded(_)) =>
                      problems += p(ExportProblem.OverLimit, s"part files exceed $maxBytes bytes")
                      None
                    case Left(e) => problems += p(ExportProblem.ReadFailed, s"$dir/$n: $e"); None
                    case Right(None) => problems += p(ExportProblem.MissingFile, s"$dir/$n"); None
                    case Right(Some(b)) => total += b.length; Some(s"$dir/$n" -> b)
                  }
              }
          }
        }
        val researchers = dataset(ResearchersDir)
        val assignments = dataset(AssignmentsDir)
        val ps = problems.result().distinct
        def source(name: String, files: Vector[(String, Array[Byte])]): RowSource =
          new RowSource {
            val dataset: String = name
            def open(): Iterator[Either[RowError, SourceRow]] =
              files.iterator.flatMap { case (path, b) =>
                RowSource.jsonLines(name, path, () => lines(b)).open()
              }
          }
        if (ps.nonEmpty) Left(ps)
        else
          Right(ErRunInput(
            m.runId,
            policy.get,
            m,
            source(s"er-$ResearchersDir", researchers),
            source(s"er-$AssignmentsDir", assignments),
            loc(ResearchersDir + "/").uri,
            researchers.size + assignments.size,
            total
          ))
      }
    }
  }
}
