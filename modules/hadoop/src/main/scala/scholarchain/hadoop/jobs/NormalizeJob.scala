package scholarchain.hadoop.jobs

import java.nio.charset.Charset

import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{BytesWritable, LongWritable, NullWritable, Text}
import org.apache.hadoop.mapreduce.{Job, Mapper, Reducer}
import org.apache.hadoop.mapreduce.lib.input.{MultipleInputs, TextInputFormat}
import scholarchain.core.ids.IdOrdering
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  Institution,
  Provenance,
  SourceSnapshot,
  SourceType,
  Topic,
  Venue,
  WorkRecord
}
import scholarchain.core.model.{
  CitationLink,
  RejectRecord,
  ResearcherProfileEvidence,
  WorkAbstract
}
import scholarchain.hadoop.contracts.ConflictRecord
import scholarchain.hadoop.dblp.{
  DblpNormalizer,
  DblpRawRecord,
  DblpRecordInputFormat,
  DblpSettings,
  DtdEntities
}
import scholarchain.hadoop.io.CombineWholeFileInputFormat
import scholarchain.hadoop.mr.{CompositeKey, ConfKeys, Counters, NamedOutputs, StablePartition}
import scholarchain.hadoop.io.RawLayout
import scholarchain.hadoop.sources.{
  CrossrefNormalizer,
  Emission,
  NormalizeResult,
  NormalizeSupport,
  OpenAlexNormalizer,
  OpenCitationsNormalizer,
  OrcidNormalizer,
  SourceInput
}
import upickle.default.{read, write}

/**
 * Job 1, `normalize` (MapReduce): one mapper per dataset input normalizes raw records into core
 * contracts (or rejects); the reducer consolidates by entity key.
 *
 * Map output: key `<kind>\t<entity key>\u0000<sort key>`, value: the record JSON.
 *   - work: entity key = `<source>|<sourceRecordId>` (the source record, not the work ID: two
 *     versions of one source record can carry different DOIs and therefore different work IDs, yet
 *     mint the same mention IDs); sort key = `sha256(json)`
 *   - workid: entity key = work ID; sort key = `<source>|<sourceRecordId>|<sha256(json)>`; empty
 *     value. Counting only: source records of one dataset that share a work ID.
 *   - venue | institution | topic: entity key = entity ID; sort key =
 *     `<rank>|<sha256(record without provenance)>|<source>/<snapshot>|<sourceRecordId>`
 *   - profile | citation: entity key = source record key; sort key = `sha256(json)`
 *   - abstract: entity key = `<source>|<sourceRecordId>`; sort key = `sha256(json)`
 *   - reject: entity key = `<source>|<file>|<locator>`; sort key = `sha256(json)`
 * Partition: [[StablePartition]] over `<kind>\t<entity key>`; reducers =
 * `hadoop.partitions.normalize`.
 *
 * Reduce (per entity key, values in sort-key order):
 *   - work, profile, citation, abstract: identical copies of one source record are emitted once
 *     (`<kind>.DUPLICATE`); differing versions of one source record (whatever their work IDs) are
 *     all written to `conflicts` as QUARANTINED and none is emitted (`<kind>.CONFLICT`), so one
 *     source record yields at most one work and its mention IDs stay unique.
 *   - workid: `work.WORK_ID_SHARED_WITHIN_SOURCE` counts the source records of one dataset that
 *     share a work ID with another source record of that dataset (counted before quarantine).
 *   - venue, institution, topic: the lowest rank wins (an entity's own record over versions derived
 *     from works); among its versions the one with the most supporting records wins (ties: smallest
 *     content hash); provenance is merged (capped at `maxSourceRecordIds`); other versions are
 *     written to `conflicts` (`<kind>.CONFLICT`).
 *   - reject: written to `rejects`; byte-identical copies are written once and counted as
 *     `reject.DUPLICATE` (the mappers count every emitted reject as `reject.EMITTED`).
 * Outputs: works, mentions (the AuthorMentions of every emitted work), venues, institutions,
 * topics, profiles, citations, abstracts, rejects, conflicts.
 */
object NormalizeJob {
  val Stage = "normalize"
  val ConsolidateProducer = "hadoop.normalize-consolidate"
  val ConsolidateVersion = "normalize-consolidate-v1"
  val Outputs: Vector[String] = Vector(
    "works",
    "mentions",
    "venues",
    "institutions",
    "topics",
    "profiles",
    "citations",
    "abstracts",
    "rejects",
    "conflicts"
  )

  /** Mapper counter: every reject record a normalizer emitted (before consolidation). */
  val RejectEmitted = "reject.EMITTED"

  /** Reducer counter: byte-identical reject records collapsed into one written reject. */
  val RejectDuplicate = "reject.DUPLICATE"

  /** Mapper counter: ORCID map tasks, one per (combined) input split. */
  val OrcidInputSplits = "orcid.INPUT_SPLITS"

  /** Mapper counters: dblp raw records the record reader cut short, by reader status. */
  val DblpRecordTruncated = "dblp.RECORD_TRUNCATED"
  val DblpRecordOversize = "dblp.RECORD_OVERSIZE"

  /**
   * Mapper counter `<source>.PROVENANCE_PATH_MISMATCH`: an input file whose path does not carry the
   * record's dataset and snapshot (raw-layout-v1). The task then fails; the run produces no output.
   */
  val ProvenancePathMismatch = "PROVENANCE_PATH_MISMATCH"

  /**
   * Emits each distinct value of a run of values once (equal values are adjacent: they share a
   * content-hash sort key) and returns how many were collapsed. Counters and outputs reconcile:
   * `reject.EMITTED == written.rejects + reject.DUPLICATE`.
   */
  def emitDistinct(values: java.lang.Iterable[Text], emit: String => Unit): Long = {
    var last: String = null
    var collapsed = 0L
    values.forEach { v =>
      val s = v.toString
      if (s == last) collapsed += 1
      else emit(s)
      last = s
    }
    collapsed
  }

  /** The `provenance` object of a core record's JSON. */
  def provenanceOfJson(json: String): Provenance =
    upickle.default.read[Provenance](ujson.read(json)("provenance"))

  /**
   * Inputs per mapper. Every path is a concrete file validated by the driver (globs expanded, each
   * file under its snapshot prefix), except `orcidGlobs`: the configured ORCID globs under the
   * ORCID snapshot prefix, which are what the job registers ([[CombineWholeFileInputFormat]]),
   * while `orcidSummaries` (their validated expansion) is pinned in the job configuration.
   */
  final case class Inputs(
      dblp: Vector[Path],
      openalexWorks: Vector[Path],
      openalexAuthors: Vector[Path],
      openalexInstitutions: Vector[Path],
      openalexSources: Vector[Path],
      openalexTopics: Vector[Path],
      crossrefWorks: Vector[Path],
      orcidSummaries: Vector[Path],
      opencitations: Vector[Path],
      orcidGlobs: Vector[Path]
  )

  def configure(job: Job, inputs: Inputs, reducers: Int): Unit = {
    job.setJobName(s"scholarchain-$Stage")
    job.setJarByClass(classOf[NormalizeReducer])
    def add(
        ps: Vector[Path],
        fmt: Class[? <: org.apache.hadoop.mapreduce.InputFormat[?, ?]],
        m: Class[? <: Mapper[?, ?, ?, ?]]
    ): Unit =
      ps.foreach(p => MultipleInputs.addInputPath(job, p, fmt, m))
    add(inputs.dblp, classOf[DblpRecordInputFormat], classOf[DblpMapper])
    add(inputs.openalexWorks, classOf[TextInputFormat], classOf[OpenAlexWorksMapper])
    add(inputs.openalexAuthors, classOf[TextInputFormat], classOf[OpenAlexAuthorsMapper])
    add(inputs.openalexInstitutions, classOf[TextInputFormat], classOf[OpenAlexInstitutionsMapper])
    add(inputs.openalexSources, classOf[TextInputFormat], classOf[OpenAlexSourcesMapper])
    add(inputs.openalexTopics, classOf[TextInputFormat], classOf[OpenAlexTopicsMapper])
    add(inputs.crossrefWorks, classOf[TextInputFormat], classOf[CrossrefMapper])
    // ORCID: one record XML per iD (tens of thousands of small files). Registered per glob and
    // read many files per split, so map tasks are bounded by bytes, not by file count.
    CombineWholeFileInputFormat.register(
      job,
      inputs.orcidGlobs,
      inputs.orcidSummaries,
      classOf[OrcidMapper]
    )
    add(inputs.opencitations, classOf[TextInputFormat], classOf[OpenCitationsMapper])
    JobWiring.shuffle(job, reducers)
    job.setReducerClass(classOf[NormalizeReducer])
  }

  /** Shuffle key and value for one emission. */
  def shuffleOf(e: Emission): (Text, Text) = e match {
    case Emission.Work(w) =>
      plain("work", s"${w.source.wire}|${w.sourceRecordId}", encode(w))
    case Emission.VenueRec(v, rank) =>
      entity(
        "venue",
        v.venueId,
        rank,
        encode(v),
        encode(v.copy(provenance = BlankProvenance)),
        v.provenance
      )
    case Emission.InstitutionRec(i, rank) =>
      entity(
        "institution",
        i.institutionId,
        rank,
        encode(i),
        encode(i.copy(provenance = BlankProvenance)),
        i.provenance
      )
    case Emission.TopicRec(t, rank) =>
      entity(
        "topic",
        t.topicId,
        rank,
        encode(t),
        encode(t.copy(provenance = BlankProvenance)),
        t.provenance
      )
    case Emission.Profile(p) =>
      plain("profile", s"${p.source.wire}|${p.sourceRecordId}", encode(p))
    case Emission.Citation(c) => plain("citation", c.oci, encode(c))
    case Emission.Abstract(a) =>
      plain("abstract", s"${a.source.wire}|${a.sourceRecordId}", encode(a))
    case Emission.Reject(r) =>
      plain("reject", s"${r.source.wire}|${r.inputFile}|${r.inputLocator}", encode(r))
  }

  /** All shuffle records of one emission: a work also feeds the work-ID sharing count. */
  def shufflesOf(e: Emission): Vector[(Text, Text)] = e match {
    case Emission.Work(w) =>
      Vector(
        shuffleOf(e),
        (
          CompositeKey.of(
            s"workid\t${w.workId}",
            s"${w.source.wire}|${w.sourceRecordId}|${StablePartition.fingerprint(encode(w))}"
          ),
          new Text("")
        )
      )
    case _ => Vector(shuffleOf(e))
  }

  /** Provenance placeholder used only to fingerprint record content without provenance. */
  private val BlankProvenance = Provenance(Vector.empty, Vector.empty, "", "", "", None)

  private def entity(
      kind: String,
      id: String,
      rank: Int,
      json: String,
      contentJson: String,
      p: Provenance
  ): (Text, Text) = {
    val src = p.sources.map(Provenance.sourceKey).mkString(",")
    val ids = p.sourceRecordIds.mkString(",")
    (
      CompositeKey.of(
        s"$kind\t$id",
        s"$rank|${StablePartition.fingerprint(contentJson)}|$src|$ids"
      ),
      new Text(json)
    )
  }

  private def plain(kind: String, key: String, json: String): (Text, Text) =
    (CompositeKey.of(s"$kind\t$key", StablePartition.fingerprint(json)), new Text(json))

  /** Unvalidated write: every emission was validated by its normalizer. */
  private def encode[A: upickle.default.Writer](a: A): String = write(a)
}

/** Wiring shared by the normalize mappers: applies a [[NormalizeResult]] to the task context. */
abstract class NormalizeMapperBase[KI, VI] extends Mapper[KI, VI, Text, Text] {
  type Ctx = Mapper[KI, VI, Text, Text]#Context
  protected var runId: String = scala.compiletime.uninitialized
  protected var maxExcerpt: Int = 0
  private val group = Counters.group(NormalizeJob.Stage)

  override def setup(context: Ctx): Unit = {
    runId = ConfKeys.req(context.getConfiguration, ConfKeys.RunId)
    maxExcerpt = ConfKeys.reqInt(context.getConfiguration, ConfKeys.MaxRejectExcerptChars)
  }

  /** The last input file whose provenance passed [[RawLayout.checkProvenance]]. */
  private var checkedFile: String = null

  /**
   * The record input with its provenance. The snapshot written on the record must equal the
   * snapshot in the path actually read (`<source>/snapshot_date=<snapshot>/...` relative to the
   * input root); a mismatch fails the task (a run-level layout error, never a defaulted record).
   */
  protected def input(
      context: Ctx,
      source: SourceType,
      file: String,
      locator: String,
      raw: String,
      bytes: Array[Byte]
  ): SourceInput = {
    val snapshot = ConfKeys.snapshotOf(context.getConfiguration, source)
    if (file != checkedFile) {
      RawLayout.checkProvenance(source, snapshot, file) match {
        case Left(e) =>
          count(context, s"${source.wire}.${NormalizeJob.ProvenancePathMismatch}")
          throw new IllegalStateException(e)
        case Right(_) => checkedFile = file
      }
    }
    SourceInput(source, snapshot, runId, file, locator, raw, bytes, maxExcerpt)
  }

  protected def count(context: Ctx, name: String): Unit =
    context.getCounter(group, name).increment(1L)

  /**
   * Applies a normalizer result. A normalizer that throws (a defect, not bad data) does not fail
   * the task: the record is written as a reject with reason NORMALIZER_ERROR and counted, so the
   * defect is visible without losing the rest of the input.
   */
  protected def apply(context: Ctx, in: SourceInput, r: => NormalizeResult): Unit = {
    val source = in.source
    count(context, s"${source.wire}.${Counters.Input}")
    val result =
      try r
      catch {
        case scala.util.control.NonFatal(e) =>
          val msg = s"${e.getClass.getSimpleName}: ${Option(e.getMessage).getOrElse("")}".take(300)
          NormalizeSupport.rejected(
            source,
            in.reject(
              "hadoop.normalize",
              "normalize-guard-v1",
              None,
              "NORMALIZER_ERROR",
              Vector(NormalizeSupport.violation("", "NORMALIZER_ERROR", msg))
            ),
            "NORMALIZER_ERROR"
          )
      }
    result.counters.foreach(count(context, _))
    result.emissions.foreach { e =>
      if (e.isInstanceOf[Emission.Reject]) count(context, NormalizeJob.RejectEmitted)
      NormalizeJob.shufflesOf(e).foreach { case (k, v) => context.write(k, v) }
    }
  }
}

/** DBLP records from [[DblpRecordInputFormat]]. */
class DblpMapper extends NormalizeMapperBase[LongWritable, DblpRawRecord] {
  private var dtd: DtdEntities = scala.compiletime.uninitialized
  private var charset: Charset = scala.compiletime.uninitialized
  private var settings: DblpSettings = scala.compiletime.uninitialized

  override def setup(context: Ctx): Unit = {
    super.setup(context)
    val conf = context.getConfiguration
    val dtdPath = new Path(ConfKeys.req(conf, ConfKeys.DblpDtdPath))
    val in = dtdPath.getFileSystem(conf).open(dtdPath)
    val text =
      try new String(in.readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1)
      finally in.close()
    dtd = DtdEntities.parse(text).fold(
      e => throw new IllegalStateException(s"DTD $dtdPath: $e"),
      identity
    )
    charset = Charset.forName(ConfKeys.req(conf, ConfKeys.DblpEncoding))
    settings = DblpSettings(
      ConfKeys.reqStrings(conf, ConfKeys.DblpRetainedTypes).toSet,
      ConfKeys.reqInt(conf, ConfKeys.DblpYearStart),
      ConfKeys.reqInt(conf, ConfKeys.DblpYearEnd),
      ConfKeys.req(conf, ConfKeys.VenuePolicyVersion)
    )
  }

  override def map(key: LongWritable, value: DblpRawRecord, context: Ctx): Unit = {
    val in = input(
      context,
      SourceType.Dblp,
      JobWiring.relativeName(context.getConfiguration, new Path(value.file)),
      s"byte:${value.offset}",
      new String(value.bytes, charset),
      value.bytes
    )
    // Reader-status counts, reported prominently in pipeline-report.json (dblpRecordBoundary).
    if (value.status == DblpRawRecord.Truncated) count(context, NormalizeJob.DblpRecordTruncated)
    else if (value.status == DblpRawRecord.Oversize) count(context, NormalizeJob.DblpRecordOversize)
    apply(context, in, DblpNormalizer.normalize(in, value.status, dtd, settings))
  }
}

/** JSON Lines inputs: one record per non-blank line. */
abstract class JsonLinesMapper(source: SourceType) extends NormalizeMapperBase[LongWritable, Text] {
  private var file: String = ""

  override def setup(context: Ctx): Unit = {
    super.setup(context)
    file = JobWiring.inputFileName(context)
  }

  protected def normalize(in: SourceInput, context: Ctx): NormalizeResult

  override def map(key: LongWritable, value: Text, context: Ctx): Unit = {
    val bytes = java.util.Arrays.copyOf(value.getBytes, value.getLength)
    val raw = value.toString
    if (raw.trim.isEmpty) count(context, s"${source.wire}.BLANK_LINE")
    else {
      val in = input(context, source, file, s"line-byte:${key.get}", raw, bytes)
      apply(context, in, normalize(in, context))
    }
  }
}

class OpenAlexWorksMapper extends JsonLinesMapper(SourceType.OpenAlex) {
  protected def normalize(in: SourceInput, context: Ctx): NormalizeResult =
    OpenAlexNormalizer.normalize(in, OpenAlexNormalizer.Entity.Works)
}
class OpenAlexAuthorsMapper extends JsonLinesMapper(SourceType.OpenAlex) {
  protected def normalize(in: SourceInput, context: Ctx): NormalizeResult =
    OpenAlexNormalizer.normalize(in, OpenAlexNormalizer.Entity.Authors)
}
class OpenAlexInstitutionsMapper extends JsonLinesMapper(SourceType.OpenAlex) {
  protected def normalize(in: SourceInput, context: Ctx): NormalizeResult =
    OpenAlexNormalizer.normalize(in, OpenAlexNormalizer.Entity.Institutions)
}
class OpenAlexSourcesMapper extends JsonLinesMapper(SourceType.OpenAlex) {
  protected def normalize(in: SourceInput, context: Ctx): NormalizeResult =
    OpenAlexNormalizer.normalize(in, OpenAlexNormalizer.Entity.Sources)
}
class OpenAlexTopicsMapper extends JsonLinesMapper(SourceType.OpenAlex) {
  protected def normalize(in: SourceInput, context: Ctx): NormalizeResult =
    OpenAlexNormalizer.normalize(in, OpenAlexNormalizer.Entity.Topics)
}
class CrossrefMapper extends JsonLinesMapper(SourceType.Crossref) {
  protected def normalize(in: SourceInput, context: Ctx): NormalizeResult =
    CrossrefNormalizer.normalize(
      in,
      ConfKeys.req(context.getConfiguration, ConfKeys.VenuePolicyVersion)
    )
}
class OpenCitationsMapper extends JsonLinesMapper(SourceType.OpenCitations) {
  protected def normalize(in: SourceInput, context: Ctx): NormalizeResult =
    OpenCitationsNormalizer.normalize(in)
}

/**
 * ORCID record summaries, one XML file per record (key = file path, value = file bytes), read many
 * files per split by [[CombineWholeFileInputFormat]]. `orcid.INPUT_SPLITS` counts the map tasks
 * (one per split) and `orcid.INPUT_RECORDS` the files.
 */
class OrcidMapper extends NormalizeMapperBase[Text, BytesWritable] {
  override def setup(context: Ctx): Unit = {
    super.setup(context)
    count(context, NormalizeJob.OrcidInputSplits)
  }

  override def map(key: Text, value: BytesWritable, context: Ctx): Unit = {
    val bytes = java.util.Arrays.copyOf(value.getBytes, value.getLength)
    val in = input(
      context,
      SourceType.Orcid,
      JobWiring.relativeName(context.getConfiguration, new Path(key.toString)),
      "file",
      new String(bytes, java.nio.charset.StandardCharsets.UTF_8),
      bytes
    )
    apply(context, in, OrcidNormalizer.normalize(in))
  }
}

/** The consolidating reducer of [[NormalizeJob]]. */
class NormalizeReducer extends Reducer[Text, Text, NullWritable, Text] {
  type Ctx = Reducer[Text, Text, NullWritable, Text]#Context
  private var out: NamedOutputs = scala.compiletime.uninitialized
  private var runId: String = scala.compiletime.uninitialized
  private var maxProvIds: Int = 0
  private val group = Counters.group(NormalizeJob.Stage)

  override def setup(context: Ctx): Unit = {
    out = new NamedOutputs(context)
    runId = ConfKeys.req(context.getConfiguration, ConfKeys.RunId)
    maxProvIds = ConfKeys.reqInt(context.getConfiguration, ConfKeys.MaxProvenanceIds)
  }

  override def cleanup(context: Ctx): Unit = out.close()

  private def count(context: Ctx, name: String, n: Long = 1L): Unit =
    context.getCounter(group, name).increment(n)

  private def emit(context: Ctx, dataset: String, json: String): Unit = {
    out.write(dataset, json)
    count(context, s"written.$dataset")
  }

  /**
   * Writes one conflict version. Its provenance names the version's own source datasets and source
   * record IDs (capped at `maxSourceRecordIds`) and source content hash, this run, and the
   * consolidating producer.
   */
  private def conflict(
      context: Ctx,
      kind: String,
      groupKey: String,
      reason: String,
      disposition: String,
      support: Long,
      json: String,
      sources: Vector[SourceSnapshot],
      sourceRecordIds: Vector[String],
      contentHash: Option[String]
  ): Unit =
    emit(
      context,
      "conflicts",
      CoreJson
        .encode(
          ConflictRecord(
            ConflictRecord.SchemaVersion,
            NormalizeJob.Stage,
            kind,
            groupKey,
            reason,
            disposition,
            support,
            json,
            Provenance.canonical(
              sources,
              IdOrdering.canonicalSet(sourceRecordIds).take(maxProvIds),
              runId,
              NormalizeJob.ConsolidateProducer,
              NormalizeJob.ConsolidateVersion,
              contentHash
            )
          )
        )
        .fold(e => throw new IllegalStateException(e.toString), identity)
    )

  override def reduce(key: Text, values: java.lang.Iterable[Text], context: Ctx): Unit = {
    val groupKey = CompositeKey.group(key)
    val kind = groupKey.substring(0, groupKey.indexOf('\t'))
    kind match {
      case "work" | "profile" | "citation" | "abstract" =>
        sourceRecord(context, kind, groupKey, values)
      case "workid" => workIdSharing(context, key, values)
      case "reject" =>
        val collapsed = NormalizeJob.emitDistinct(values, s => emit(context, "rejects", s))
        if (collapsed > 0) count(context, NormalizeJob.RejectDuplicate, collapsed)
      case "venue" | "institution" | "topic" => entities(context, kind, groupKey, key, values)
      case other => throw new IllegalStateException(s"unknown shuffle kind '$other'")
    }
  }

  /**
   * One source record: identical copies are emitted once (DUPLICATE); differing versions are all
   * quarantined (CONFLICT) and none is emitted. Values arrive in content-hash order.
   */
  private def sourceRecord(
      context: Ctx,
      kind: String,
      groupKey: String,
      values: java.lang.Iterable[Text]
  ): Unit = {
    val versions = scala.collection.mutable.ArrayBuffer.empty[(String, Long)]
    values.forEach { v =>
      val s = v.toString
      if (versions.nonEmpty && versions.last._1 == s)
        versions.update(versions.size - 1, (s, versions.last._2 + 1))
      else versions += ((s, 1L))
    }
    if (versions.size == 1) {
      val (json, n) = versions.head
      if (n > 1) count(context, s"$kind.${Counters.Duplicate}", n - 1)
      emitRecord(context, kind, json)
    } else {
      count(context, s"$kind.${Counters.Conflict}")
      versions.foreach { case (json, n) =>
        val p = NormalizeJob.provenanceOfJson(json)
        conflict(
          context,
          kind,
          groupKey,
          "SOURCE_RECORD_VERSIONS_DIFFER",
          "QUARANTINED",
          n,
          json,
          p.sources,
          p.sourceRecordIds,
          p.contentHash
        )
      }
    }
  }

  /** Counts source records of one dataset that share a work ID (sort key `<source>|<srid>|..`). */
  private def workIdSharing(context: Ctx, key: Text, values: java.lang.Iterable[Text]): Unit = {
    val perSource = scala.collection.mutable.Map.empty[String, Int]
    var last: String = null
    values.forEach { _ =>
      val sk = CompositeKey.sort(key)
      val record = sk.substring(0, sk.lastIndexOf('|'))
      if (record != last) {
        val src = record.takeWhile(_ != '|')
        perSource.update(src, perSource.getOrElse(src, 0) + 1)
        last = record
      }
    }
    perSource.foreach { case (_, n) =>
      if (n > 1) count(context, "work.WORK_ID_SHARED_WITHIN_SOURCE", n.toLong)
    }
  }

  private def emitRecord(context: Ctx, kind: String, json: String): Unit = kind match {
    case "work" =>
      emit(context, "works", json)
      read[WorkRecord](json).authors.foreach(m => emit(context, "mentions", write(m)))
    case "profile" => emit(context, "profiles", json)
    case "citation" => emit(context, "citations", json)
    case "abstract" => emit(context, "abstracts", json)
    case other => throw new IllegalStateException(s"unexpected kind $other")
  }

  private final case class Version(
      fingerprint: String,
      json: String,
      count: Long,
      sources: Vector[SourceSnapshot],
      ids: Vector[String],
      capped: Boolean
  )

  /** Consolidates shared entities (venue, institution, topic). */
  private def entities(
      context: Ctx,
      kind: String,
      groupKey: String,
      key: Text,
      values: java.lang.Iterable[Text]
  ): Unit = {
    var bestRank = -1
    val versions = scala.collection.mutable.ArrayBuffer.empty[Version]
    var lowerRank = 0L
    values.forEach { v =>
      val sk = CompositeKey.sort(key)
      val parts = sk.split('|')
      val rank = parts(0).toInt
      val fp = parts(1)
      if (bestRank < 0) bestRank = rank
      if (rank != bestRank) lowerRank += 1
      else {
        val json = v.toString
        val prov = provenanceOf(kind, json)
        if (versions.nonEmpty && versions.last.fingerprint == fp) {
          val last = versions.last
          val merged = (last.ids ++ prov.sourceRecordIds).distinct
          versions.update(
            versions.size - 1,
            last.copy(
              count = last.count + 1,
              sources = (last.sources ++ prov.sources).distinct,
              ids = merged.take(maxProvIds),
              capped = last.capped || merged.size > maxProvIds
            )
          )
        } else
          versions += Version(
            fp,
            json,
            1L,
            prov.sources,
            prov.sourceRecordIds.take(maxProvIds),
            prov.sourceRecordIds.size > maxProvIds
          )
      }
    }
    if (lowerRank > 0) count(context, s"$kind.${Counters.Duplicate}", lowerRank)
    // Most supporting records wins; ties keep the earlier (smaller fingerprint) version.
    val winner = versions.foldLeft(versions.head)((b, x) => if (x.count > b.count) x else b)
    if (versions.size > 1) {
      count(context, s"$kind.${Counters.Conflict}")
      versions.foreach { x =>
        conflict(
          context,
          kind,
          groupKey,
          "ENTITY_VERSIONS_DIFFER",
          if (x eq winner) "SELECTED" else "NOT_SELECTED",
          x.count,
          x.json,
          x.sources,
          x.ids,
          None
        )
      }
    }
    if (winner.count > 1) count(context, s"$kind.${Counters.Duplicate}", winner.count - 1)
    if (winner.capped) count(context, s"$kind.PROVENANCE_CAPPED")
    val prov =
      if (winner.count == 1) None
      else
        Some(
          Provenance.canonical(
            winner.sources,
            IdOrdering.canonicalSet(winner.ids),
            runId,
            NormalizeJob.ConsolidateProducer,
            NormalizeJob.ConsolidateVersion,
            None
          )
        )
    val json = kind match {
      case "venue" =>
        val r = read[Venue](winner.json)
        check(CoreJson.encode(prov.fold(r)(p => r.copy(provenance = p))))
      case "institution" =>
        val r = read[Institution](winner.json)
        check(CoreJson.encode(prov.fold(r)(p => r.copy(provenance = p))))
      case _ =>
        val r = read[Topic](winner.json)
        check(CoreJson.encode(prov.fold(r)(p => r.copy(provenance = p))))
    }
    emit(context, s"${kind}s", json)
  }

  private def check(e: Either[scholarchain.core.json.CodecError, String]): String =
    e.fold(err => throw new IllegalStateException(s"consolidated record invalid: $err"), identity)

  private def provenanceOf(kind: String, json: String): Provenance = kind match {
    case "venue" => read[Venue](json).provenance
    case "institution" => read[Institution](json).provenance
    case _ => read[Topic](json).provenance
  }
}

/** Shuffle wiring shared by every job. */
object JobWiring {

  def shuffle(job: Job, reducers: Int): Unit = {
    job.setMapOutputKeyClass(classOf[Text])
    job.setMapOutputValueClass(classOf[Text])
    job.setPartitionerClass(classOf[scholarchain.hadoop.mr.GroupPartitioner])
    job.setGroupingComparatorClass(classOf[scholarchain.hadoop.mr.GroupComparator])
    job.setOutputKeyClass(classOf[NullWritable])
    job.setOutputValueClass(classOf[Text])
    job.setNumReduceTasks(reducers)
    org.apache.hadoop.mapreduce.lib.output.LazyOutputFormat
      .setOutputFormatClass(
        job,
        classOf[org.apache.hadoop.mapreduce.lib.output.TextOutputFormat[NullWritable, Text]]
      )
  }

  /** File name of the current map input split (works for MultipleInputs tagged splits). */
  def inputFileName(context: Mapper[?, ?, ?, ?]#Context): String =
    context.getInputSplit match {
      case f: org.apache.hadoop.mapreduce.lib.input.FileSplit =>
        relativeName(context.getConfiguration, f.getPath)
      case other =>
        // MultipleInputs wraps splits in a package-private TaggedInputSplit.
        val m = other.getClass.getDeclaredMethod("getInputSplit")
        m.setAccessible(true)
        m.invoke(other) match {
          case f: org.apache.hadoop.mapreduce.lib.input.FileSplit =>
            relativeName(context.getConfiguration, f.getPath)
          case x => x.toString
        }
    }

  /**
   * The input path relative to the configured input root (so reject locators do not depend on where
   * the input root is mounted), or the full path when it lies outside the root (another scheme,
   * bucket, or directory). Under raw-layout-v1 the relative name starts with
   * `<dataset_id>/snapshot_date=<date>/`, which [[RawLayout.checkProvenance]] verifies.
   */
  def relativeName(conf: org.apache.hadoop.conf.Configuration, path: Path): String = {
    val root = new Path(ConfKeys.req(conf, ConfKeys.InputRoot))
    val p = path.toUri.getPath
    val r = root.toUri.getPath.stripSuffix("/")
    if (RawLayout.isUnder(path, root)) p.substring(r.length + 1) else path.toString
  }
}
