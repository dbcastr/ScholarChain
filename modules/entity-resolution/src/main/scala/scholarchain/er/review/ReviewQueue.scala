package scholarchain.er.review

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import scala.jdk.CollectionConverters.*

import scholarchain.core.ids.{ContentHash, Hashing, IdOrdering}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  AuthorMention,
  CandidateRef,
  MatchCandidate,
  MatchEntityKind,
  Provenance,
  RunManifest,
  WorkRecord
}
import scholarchain.er.input.{ExportInputs, ExportReader}
import scholarchain.er.pipeline.{Args, Out}
import upickle.default.{macroRW, read, write, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * One side of a review item: what the labeler sees, copied verbatim from the source records.
 * `syntheticSourceRecord` is true when the record comes from a sample file marked `synthetic: true`
 * in its provenance sidecar (such items are excluded from gold metrics).
 */
@allowUnknownKeys(false)
final case class ReviewSide(
    ref: CandidateRef,
    sourceSnapshot: Option[String],
    rawName: Option[String],
    position: Option[Int],
    orcid: Option[String],
    openAlexAuthorId: Option[String],
    rawAffiliations: Vector[String],
    institutionIds: Vector[String],
    workTitle: Option[String],
    year: Option[Int],
    venue: Option[String],
    doi: Option[String],
    dblpKey: Option[String],
    openAlexWorkId: Option[String],
    authorNames: Vector[String],
    syntheticSourceRecord: Boolean
)
object ReviewSide {
  implicit val rw: ReadWriter[ReviewSide] = macroRW
}

/**
 * A human-review item (format `er-review-item-v1`). The item is blind: it carries no system score,
 * outcome, or rule, so the labeler is not anchored on the matcher's answer. `itemId` is the
 * candidate ID; `itemHash` is `sha256:` of the item's JSON with `itemHash` set to "" (labels quote
 * it, so a label always refers to the exact content that was reviewed).
 */
@allowUnknownKeys(false)
final case class ReviewItem(
    schemaVersion: String,
    queueVersion: String,
    itemId: String,
    entityKind: MatchEntityKind,
    selection: String,
    a: ReviewSide,
    b: ReviewSide,
    blockKeys: Vector[String],
    itemHash: String,
    provenance: Provenance
)
object ReviewItem {
  val SchemaVersion = "er-review-item-v1"
  implicit val rw: ReadWriter[ReviewItem] = macroRW

  def hashOf(i: ReviewItem): String = ContentHash.ofText(write(i.copy(itemHash = "")))
}

/**
 * Synthetic sample records, read from the dataset provenance sidecars (`*.provenance.yaml`). The
 * review-queue builder and the evaluation require them (fail closed): without the sidecars every
 * synthetic record would silently become gold-eligible.
 *
 * Every sidecar must carry exactly one `dataset:` line and exactly one flag line that reads
 * `synthetic: true` or `synthetic: false`, verbatim. Any other value (quoted, `yes`, a trailing
 * comment, an empty value) or a missing or repeated line refuses the whole root.
 */
object SyntheticSamples {

  /** One parsed sidecar. */
  final case class Sidecar(path: Path, dataset: String, synthetic: Boolean, ids: Vector[String])

  /** The `*.provenance.yaml` sidecars under `samplesRoot` (empty if it is not a directory). */
  def sidecars(samplesRoot: Path): Vector[Path] =
    if (!Files.isDirectory(samplesRoot)) Vector.empty
    else
      scala.util.Using.resource(Files.walk(samplesRoot))(_.iterator().asScala.toVector)
        .filter(p => p.getFileName.toString.endsWith(".provenance.yaml"))
        .sortBy(_.toString)

  /** `sha256:` of the sorted synthetic source record IDs, one per line (recorded in manifests). */
  def setHash(ids: Set[String]): String =
    ContentHash.ofText(ids.toVector.sorted.mkString("", "\n", "\n"))

  private def linesOf(p: Path): Vector[String] =
    new String(Files.readAllBytes(p), StandardCharsets.UTF_8).split('\n').toVector
      .map(_.stripSuffix("\r"))

  /** Parses one sidecar strictly (see the object comment). */
  def parse(p: Path): Either[String, Sidecar] = {
    val lines = linesOf(p)
    val flags = lines.filter(_.trim.startsWith("synthetic:"))
    val datasets = lines.filter(_.trim.startsWith("dataset:"))
    for {
      synthetic <- flags match {
        case Vector("synthetic: true") => Right(true)
        case Vector("synthetic: false") => Right(false)
        case Vector() => Left(s"$p has no synthetic: line")
        case Vector(other) =>
          Left(s"$p: '$other' is not exactly 'synthetic: true' or 'synthetic: false'")
        case _ => Left(s"$p has ${flags.size} synthetic: lines")
      }
      dataset <- datasets match {
        case Vector(d) if !d.startsWith(" ") =>
          val v = d.stripPrefix("dataset:").trim.stripPrefix("\"").stripSuffix("\"")
          if (v.nonEmpty) Right(v) else Left(s"$p has an empty dataset: value")
        case _ => Left(s"$p must have exactly one top-level dataset: line")
      }
      ids = idsOf(lines)
      _ <-
        if (synthetic && ids.isEmpty) Left(s"synthetic sidecar without source_record_ids: $p")
        else Right(())
    } yield Sidecar(p, dataset, synthetic, ids)
  }

  /**
   * Every sidecar under `samplesRoot`, failing closed: the root must be a directory with at least
   * one sidecar, every sidecar must parse, and every sidecar that declares `synthetic: true` must
   * list at least one source record ID.
   */
  def loadSidecars(samplesRoot: Path): Either[String, Vector[Sidecar]] = {
    val all = sidecars(samplesRoot)
    if (!Files.isDirectory(samplesRoot)) Left(s"--samples $samplesRoot is not a directory")
    else if (all.isEmpty) Left(s"--samples $samplesRoot holds no *.provenance.yaml sidecar")
    else {
      val parsed = all.map(parse)
      val errors = parsed.collect { case Left(e) => e }
      if (errors.nonEmpty) Left("--samples: invalid sidecar(s): " + errors.mkString("; "))
      else Right(parsed.collect { case Right(s) => s })
    }
  }

  /** The synthetic source record IDs under `samplesRoot` (see `loadSidecars`). */
  def load(samplesRoot: Path): Either[String, Set[String]] =
    loadSidecars(samplesRoot).map(ids)

  def ids(sidecars: Vector[Sidecar]): Set[String] =
    sidecars.filter(_.synthetic).flatMap(_.ids).toSet

  /**
   * Refuses a samples root that has no sidecar for one of `sources` (dataset names, the
   * `SourceType` wire values): such a root cannot say whether that source's records are synthetic,
   * for example a `datasets/samples/<source>` subdirectory passed instead of `datasets/samples`.
   */
  def requireSources(
      samplesRoot: Path,
      sidecars: Vector[Sidecar],
      sources: Set[String]
  ): Either[String, Unit] = {
    val missing = sources.diff(sidecars.map(_.dataset).toSet).toVector.sorted
    if (missing.isEmpty) Right(())
    else
      Left(
        s"--samples $samplesRoot has no provenance sidecar for source(s) ${missing.mkString(", ")}; " +
          "pass the datasets/samples root"
      )
  }

  /** Expected synthetic flag of one review side, given the synthetic-ID set. */
  def flagOf(side: ReviewSide, synthetic: Set[String]): Boolean =
    synthetic.contains(side.ref.sourceRecordId) || side.doi.exists(synthetic.contains)

  private def idsOf(lines: Vector[String]): Vector[String] = {
    val start = lines.indexWhere(_.trim == "source_record_ids:")
    if (start < 0) Vector.empty
    else
      lines.drop(start + 1).takeWhile(_.trim.startsWith("- ")).map(
        _.trim.stripPrefix("- ").trim.stripPrefix("\"").stripSuffix("\"")
      )
  }

  /** Source record IDs listed by every sidecar that declares `synthetic: true` (fails closed). */
  def sourceRecordIds(samplesRoot: Path): Set[String] =
    load(samplesRoot).fold(e => throw new IllegalArgumentException(e), identity)
}

/**
 * Builds the human-review queue from real Hadoop candidates and their source records. The queue
 * builder reads no labels and no matcher output.
 */
object ReviewQueue {
  val QueueVersion = "er-review-queue-v1"
  val Producer = "entity-resolution.review-queue"

  private def side(
      ref: CandidateRef,
      snapshots: Map[String, String],
      mentions: Map[String, AuthorMention],
      works: Map[(String, String), WorkRecord],
      synthetic: Set[String]
  ): ReviewSide = {
    val m = mentions.get(ref.id)
    val s = draftSide(ref, snapshots, m, works.get((ref.source.wire, ref.sourceRecordId)))
    s.copy(syntheticSourceRecord = SyntheticSamples.flagOf(s, synthetic))
  }

  private def draftSide(
      ref: CandidateRef,
      snapshots: Map[String, String],
      m: Option[AuthorMention],
      w: Option[WorkRecord]
  ): ReviewSide = {
    ReviewSide(
      ref,
      snapshots.get(ref.source.wire),
      m.map(_.rawName),
      m.map(_.position),
      m.flatMap(_.orcid),
      m.flatMap(_.openAlexAuthorId),
      m.map(_.rawAffiliations).getOrElse(Vector.empty),
      m.map(_.institutionIds).getOrElse(Vector.empty),
      w.map(_.title),
      w.flatMap(_.year),
      w.flatMap(_.venueName),
      w.flatMap(_.doi),
      w.flatMap(_.dblpKey),
      w.flatMap(_.openAlexWorkId),
      w.map(_.authors.sortBy(_.position).map(_.rawName)).getOrElse(Vector.empty),
      false
    )
  }

  /**
   * Items for every candidate (or a deterministic hash sample of `maxItems`, ordered by SHA-256 of
   * `seed` and the candidate ID), sorted by item ID.
   */
  def build(
      inputs: ExportInputs,
      synthetic: Set[String],
      runId: String,
      maxItems: Option[Int],
      seed: String
  ): Vector[ReviewItem] = {
    val mentions = inputs.mentions.map(m => m.mentionId -> m).toMap
    val works = inputs.works.map(w => (w.source.wire, w.sourceRecordId) -> w).toMap
    def sampleKey(c: MatchCandidate) =
      Hashing.digest(
        "scholarchain:er-review-sample:v1",
        Vector(Hashing.str(seed), Hashing.str(c.candidateId))
      )
    val all = inputs.candidates.sortBy(_.candidateId)(IdOrdering)
    val (chosen, selection) = maxItems match {
      case Some(n) if n < all.size => (all.sortBy(sampleKey).take(n), s"HASH_SAMPLE:$seed:$n")
      case _ => (all, "ALL_CANDIDATES")
    }
    chosen.sortBy(_.candidateId)(IdOrdering).map { c =>
      val snaps = c.provenance.sources.map(s => s.source.wire -> s.snapshot).toMap
      val draft = ReviewItem(
        ReviewItem.SchemaVersion,
        QueueVersion,
        c.candidateId,
        c.entityKind,
        selection,
        side(c.a, snaps, mentions, works, synthetic),
        side(c.b, snaps, mentions, works, synthetic),
        c.blockKeys,
        "",
        Provenance.canonical(
          c.provenance.sources,
          Vector(c.candidateId, c.a.id, c.b.id, c.a.sourceRecordId, c.b.sourceRecordId),
          runId,
          Producer,
          QueueVersion,
          None
        )
      )
      draft.copy(itemHash = ReviewItem.hashOf(draft))
    }
  }

  /** Dataset names (SourceType wire values) of every candidate side and provenance source. */
  def sourcesOf(inputs: ExportInputs): Set[String] =
    inputs.candidates.flatMap(c =>
      Vector(c.a.source.wire, c.b.source.wire) ++ c.provenance.sources.map(_.source.wire)
    ).toSet

  /** Dataset names of every item side and provenance source. */
  def sourcesOf(items: Vector[ReviewItem]): Set[String] =
    items.flatMap(i =>
      Vector(i.a.ref.source.wire, i.b.ref.source.wire) ++ i.provenance.sources.map(_.source.wire)
    ).toSet

  def load(p: Path): Vector[ReviewItem] =
    new String(Files.readAllBytes(p), StandardCharsets.UTF_8).split('\n').toVector
      .filter(_.trim.nonEmpty)
      .map(read[ReviewItem](_))
}

/**
 * Builds the review queue file.
 *
 * {{{
 * --export <dir>           Hadoop run directory holding graph-export-manifest.json
 * --samples <dir>          required: datasets/samples (synthetic-record flags from provenance
 *                          sidecars); recorded with the synthetic-ID set hash in the manifest
 * --out <file>             review queue (JSON Lines)
 * --code-version <sha>     40-hex Git SHA
 * --max-items <n>          optional cap (deterministic hash sample)
 * --seed <text>            sample seed (default er-review-v1)
 * }}}
 */
object ReviewQueueCli {
  def main(args: Array[String]): Unit =
    run(args) match {
      case Right(s) => println(s)
      case Left(e) =>
        System.err.println(s"review-queue: $e")
        sys.exit(2)
    }

  def run(args: Array[String]): Either[String, String] =
    for {
      a <- Args.parse(args, Set("export", "samples", "out", "code-version", "max-items", "seed"))
      exportDir <- a.get("export").map(Paths.get(_)).toRight("--export is required")
      // Fail closed: without the dataset sidecars every synthetic record would become
      // gold-eligible, and nothing in the queue would show it.
      samplesArg <- a.get("samples").toRight(
        "--samples is required (the datasets/samples root whose provenance sidecars mark synthetic records)"
      )
      samplesRoot = Paths.get(samplesArg).normalize()
      sidecars <- SyntheticSamples.loadSidecars(samplesRoot)
      synthetic = SyntheticSamples.ids(sidecars)
      out <- a.get("out").map(Paths.get(_)).toRight("--out is required")
      code <- a.get("code-version").toRight("--code-version is required")
      max <- a.get("max-items") match {
        case None => Right(None)
        case Some(v) =>
          v.toIntOption.filter(_ >= 1).map(Some(_)).toRight("--max-items must be >= 1")
      }
      inputs <- ExportReader.read(exportDir)
      _ <- if (inputs.candidates.nonEmpty) Right(()) else Left("the run has no match candidates")
      _ <- SyntheticSamples.requireSources(samplesRoot, sidecars, ReviewQueue.sourcesOf(inputs))
      seed = a.getOrElse("seed", "er-review-v1")
      syntheticHash = SyntheticSamples.setHash(synthetic)
      snapshots = inputs.candidates.flatMap(_.provenance.sources).distinct
      params = Map(
        "queueVersion" -> ReviewQueue.QueueVersion,
        "seed" -> seed,
        "maxItems" -> max.map(_.toString).getOrElse("all"),
        "samplesRoot" -> samplesRoot.toString,
        "syntheticIdSetHash" -> syntheticHash,
        "syntheticIdCount" -> synthetic.size.toString
      )
      manifest <- RunManifest.create(
        "entity-resolution.review-queue",
        code,
        ContentHash.ofText(params.toVector.sorted.map { case (k, v) => s"$k=$v\n" }.mkString),
        snapshots,
        Vector(inputs.hadoopRunId),
        params,
        1
      )
      _ <- CoreJson.encode(manifest).left.map(_.toString)
    } yield {
      val items = ReviewQueue.build(inputs, synthetic, manifest.runId, max, seed)
      Out.writeLines(out, items.map(write(_)))
      Out.writeText(
        Paths.get(out.toString + ".manifest.json"),
        CoreJson.encode(manifest).toOption.get
      )
      val synth = items.count(i => i.a.syntheticSourceRecord || i.b.syntheticSourceRecord)
      val byKind = items.groupBy(_.entityKind.wire).toVector.sortBy(_._1).map { case (k, v) =>
        s"$k=${v.size}"
      }.mkString(", ")
      s"review queue: ${items.size} items ($byKind); $synth touch a synthetic sample record; " +
        s"queue run ${manifest.runId}; input run ${inputs.hadoopRunId}; -> $out"
    }
}
