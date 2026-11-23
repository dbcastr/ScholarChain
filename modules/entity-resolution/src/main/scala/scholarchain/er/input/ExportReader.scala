package scholarchain.er.input

import java.io.{BufferedReader, InputStreamReader}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scala.util.control.NonFatal

import scholarchain.core.json.{CodecError, CoreJson}
import scholarchain.core.model.{
  AuthorMention,
  CitationLink,
  MatchCandidate,
  ResearcherProfileEvidence,
  WorkRecord
}
import scholarchain.core.validation.Validator
import upickle.default.Reader

/** One input record that failed its core contract; it is counted and excluded, never defaulted. */
final case class InputReject(dataset: String, file: String, line: Int, codes: Vector[String])

/** Everything the resolver reads from one Hadoop run (`graph-export-manifest-v1`). */
final case class ExportInputs(
    hadoopRunId: String,
    candidates: Vector[MatchCandidate],
    mentions: Vector[AuthorMention],
    works: Vector[WorkRecord],
    profiles: Vector[ResearcherProfileEvidence],
    citations: Vector[CitationLink],
    rejects: Vector[InputReject],
    recordCounts: Map[String, Int]
)

/**
 * Reads the Hadoop stage's graph-export manifest and the datasets this module consumes. The
 * manifest is the versioned data contract between the stages (CLAUDE.md module rule 2): dataset
 * names, paths, schema versions, and part files. Every line is decoded with CoreJson (schema
 * version check, strict keys, validation).
 */
object ExportReader {
  val ManifestFile = "graph-export-manifest.json"
  val SupportedManifestVersions: Set[String] = Set("graph-export-manifest-v1")

  /** Datasets read, with the schema version this module supports for each. */
  val Consumed: Vector[(String, String)] = Vector(
    "match-candidates" -> MatchCandidate.SchemaVersion,
    "author-mentions" -> AuthorMention.SchemaVersion,
    "works" -> WorkRecord.SchemaVersion,
    "researcher-profile-evidence" -> ResearcherProfileEvidence.SchemaVersion,
    "citations" -> CitationLink.SchemaVersion
  )

  /** Datasets that may be absent from a run (enrichment). */
  val Optional: Set[String] = Set("researcher-profile-evidence", "citations")

  final case class DatasetEntry(
      name: String,
      path: String,
      schemaVersion: String,
      files: Vector[String]
  )

  def readManifest(root: Path): Either[String, (String, Vector[DatasetEntry])] =
    try {
      val text = new String(Files.readAllBytes(root.resolve(ManifestFile)), StandardCharsets.UTF_8)
      val js = ujson.read(text)
      val version = js("schemaVersion").str
      if (!SupportedManifestVersions.contains(version))
        Left(s"unsupported manifest schema version '$version'")
      else {
        val entries = js("datasets").arr.toVector.map { d =>
          DatasetEntry(
            d("name").str,
            d("path").str,
            d("schemaVersion").str,
            d("files").arr.toVector.map(_.str)
          )
        }
        Right((js("runId").str, entries))
      }
    } catch {
      case NonFatal(e) =>
        Left(s"cannot read $ManifestFile: ${e.getClass.getSimpleName}: ${e.getMessage}")
    }

  /**
   * Streams the lines of one part file to `f` with their 1-based line numbers (`er-input-io-v1`).
   * The file is never held in memory as one array or string, so a part file larger than the JVM's 2
   * GiB array limit is read like any other. Lines are split on `\n` only, exactly as before (a `\r`
   * stays part of its line), so line numbers and decoded records are unchanged.
   */
  private def foreachLine(p: Path)(f: (String, Int) => Unit): Unit = {
    val in = new BufferedReader(
      new InputStreamReader(Files.newInputStream(p), StandardCharsets.UTF_8),
      1 << 16
    )
    try {
      val sb = new java.lang.StringBuilder
      var n = 0
      var pending = false
      val buf = new Array[Char](1 << 16)
      var len = in.read(buf)
      while (len >= 0) {
        var start = 0
        var i = 0
        while (i < len) {
          if (buf(i) == '\n') {
            sb.append(buf, start, i - start)
            n += 1
            f(sb.toString, n)
            sb.setLength(0)
            pending = false
            start = i + 1
          }
          i += 1
        }
        if (start < len) {
          sb.append(buf, start, len - start)
          pending = true
        }
        len = in.read(buf)
      }
      if (pending) f(sb.toString, n + 1)
    } finally in.close()
  }

  /**
   * Candidate and mention line counts of the run under `root` (streamed, nothing decoded), for the
   * memory preflight. A dataset missing from the manifest counts 0; `read` reports it.
   */
  def preflightCounts(root: Path): Either[String, (Long, Long)] =
    readManifest(root).map { case (_, entries) =>
      def count(name: String) =
        entries.find(_.name == name).map(countRecords(root, _)).getOrElse(0L)
      (count("match-candidates"), count("author-mentions"))
    }

  /** Number of non-blank lines of a dataset's part files (streamed; nothing is decoded). */
  def countRecords(root: Path, entry: DatasetEntry): Long = {
    var n = 0L
    entry.files.foreach(f =>
      foreachLine(root.resolve(entry.path).resolve(f))((line, _) =>
        if (line.trim.nonEmpty) n += 1
      )
    )
    n
  }

  private def decodeAll[A](
      root: Path,
      entry: Option[DatasetEntry],
      rejects: scala.collection.mutable.Builder[InputReject, Vector[InputReject]],
      compact: A => A = (a: A) => a
  )(implicit r: Reader[A], v: Validator[A]): Vector[A] = {
    val out = Vector.newBuilder[A]
    entry.foreach { e =>
      e.files.foreach { f =>
        foreachLine(root.resolve(e.path).resolve(f)) { (line, i) =>
          if (line.trim.nonEmpty)
            CoreJson.decode[A](line) match {
              case Right(a) => out += compact(a)
              case Left(err) => rejects += InputReject(e.name, s"${e.path}/$f", i, codes(err))
            }
        }
      }
    }
    out.result()
  }

  private def codes(e: CodecError): Vector[String] = e.violations.map(_.code).distinct

  /** Reads and validates every consumed dataset of the run under `root`. */
  def read(root: Path): Either[String, ExportInputs] =
    readManifest(root).flatMap { case (runId, entries) =>
      val byName = entries.map(e => e.name -> e).toMap
      val problems = Consumed.flatMap { case (name, version) =>
        byName.get(name) match {
          case None if Optional.contains(name) => None
          case None => Some(s"manifest has no dataset '$name'")
          case Some(e) if e.schemaVersion != version =>
            Some(s"dataset '$name' has schema '${e.schemaVersion}', this module reads '$version'")
          case Some(_) => None
        }
      }
      if (problems.nonEmpty) Left(problems.mkString("; "))
      else {
        val rejects = Vector.newBuilder[InputReject]
        val pool = new CandidatePool
        val candidates = decodeAll[MatchCandidate](
          root,
          byName.get("match-candidates"),
          rejects,
          pool.candidate
        )
        val mentions = decodeAll[AuthorMention](root, byName.get("author-mentions"), rejects)
        val works = decodeAll[WorkRecord](root, byName.get("works"), rejects)
        val profiles =
          decodeAll[ResearcherProfileEvidence](
            root,
            byName.get("researcher-profile-evidence"),
            rejects
          )
        val citations = decodeAll[CitationLink](root, byName.get("citations"), rejects)
        Right(
          ExportInputs(
            runId,
            candidates,
            mentions,
            works,
            profiles,
            citations,
            rejects.result(),
            Map(
              "match-candidates" -> candidates.size,
              "author-mentions" -> mentions.size,
              "works" -> works.size,
              "researcher-profile-evidence" -> profiles.size,
              "citations" -> citations.size
            )
          )
        )
      }
    }
}
