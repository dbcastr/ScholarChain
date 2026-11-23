package scholarchain.hadoop.pipeline

import java.nio.charset.StandardCharsets

import scala.jdk.CollectionConverters.*

import org.apache.hadoop.conf.{Configuration, Configured}
import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.hadoop.io.compress.{CompressionCodec, CompressionCodecFactory}
import org.apache.hadoop.mapreduce.Job
import org.apache.hadoop.mapreduce.lib.output.FileOutputFormat
import org.apache.hadoop.util.{Tool, ToolRunner}
import scholarchain.core.config.{ConfigLoader, HadoopConfig}
import scholarchain.core.ids.IdOrdering
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  AuthorMention,
  AuthorshipRecord,
  CitationLink,
  CoauthorPairCandidate,
  ExactIdGroup,
  Institution,
  MatchCandidate,
  PublicationTeam,
  ResearcherProfileEvidence,
  RunManifest,
  SourceSnapshot,
  SourceType,
  Topic,
  Venue,
  WorkAbstract,
  WorkRecord
}
import scholarchain.hadoop.contracts.{OversizeBlock, OversizeTeam, StatEntry}
import scholarchain.hadoop.dblp.{DblpProlog, DtdEntities}
import scholarchain.hadoop.io.RawLayout
import scholarchain.hadoop.jobs.{
  BlockingJob,
  CandidateJob,
  IdentifierJob,
  NormalizeJob,
  TeamJob
}
import scholarchain.hadoop.mr.{ConfKeys, StablePartition}
import scholarchain.hadoop.text.TextNormalization

/** Outcome of one stage. */
final case class StageResult(stage: String, status: String, counters: Map[String, Long])

/** Outcome of a pipeline run (also written as `reports/pipeline-report.json`). */
final case class PipelineResult(
    runId: String,
    runDir: Path,
    stages: Vector[StageResult],
    stats: Vector[StatEntry]
)

/**
 * Driver for the Hadoop stage (pipeline stage `hadoop`). Job graph:
 *
 * {{{
 *   raw inputs ──> [1 normalize] ──works──> [2 identifiers]
 *                        │      ──works──> [3 blocking] ──drafts──> [4 candidates]
 *                        │      ──works──> [5 teams]
 *                        └─ profiles, citations ──> [2 identifiers]
 * }}}
 *
 * Input layout ([[RawLayout]], `raw-layout-v1`, decision D2): each dataset is read from
 * `<hadoop.inputRoot>/<dataset_id>/snapshot_date=<hadoop.snapshots[dataset_id]>/<glob>`, and the
 * dblp DTD from that same dblp prefix. The layout is validated before anything is written; a record
 * whose input path does not carry its provenance dataset and snapshot fails the run.
 *
 * Output layout (idempotent): `<outputRoot>/run=<runId>/snapshot=<tag>/` where the run ID is the
 * content address of the run manifest (code version, config hash, dataset snapshots, parameters,
 * attempt; no wall-clock input) and `<tag>` lists every dataset snapshot. Each stage writes
 * `<stage>/<dataset>/part-r-NNNNN` and a `_SUCCESS` marker. A stage whose directory already has
 * `_SUCCESS` is skipped (same run ID means same inputs and configuration); a stage directory
 * without `_SUCCESS` stops the run for human inspection (nothing is deleted).
 */
object PipelineDriver {
  val PipelineStage = "hadoop"
  val AllStages: Vector[String] =
    Vector(
      NormalizeJob.Stage,
      IdentifierJob.Stage,
      BlockingJob.Stage,
      CandidateJob.Stage,
      TeamJob.Stage
    )

  /** `snapshot=` path component: `<dataset>-<date>` for every configured dataset, sorted. */
  def snapshotTag(snapshots: Map[SourceType, String]): String =
    snapshots.toVector.map { case (s, d) => s"${s.wire}-$d" }.sorted(IdOrdering).mkString("_")

  def manifest(
      cfg: HadoopConfig,
      configHash: String,
      codeVersion: String,
      attempt: Int,
      stages: Vector[String]
  ): Either[String, RunManifest] =
    RunManifest.create(
      PipelineStage,
      codeVersion,
      configHash,
      cfg.snapshots.toVector.map { case (s, d) => SourceSnapshot(s, d) },
      Vector.empty,
      Map(
        "stages" -> stages.mkString(","),
        "partitionPolicy" -> StablePartition.PolicyVersion,
        "rawLayout" -> RawLayout.PolicyVersion,
        "textNormalization" -> TextNormalization.PolicyVersion
      ),
      attempt
    )

  def runDirOf(cfg: HadoopConfig, runId: String): Path =
    new Path(new Path(cfg.outputRoot, s"run=$runId"), s"snapshot=${snapshotTag(cfg.snapshots)}")

  /** Runs the requested stages in dependency order. */
  def run(
      base: Configuration,
      cfg: HadoopConfig,
      configHash: String,
      codeVersion: String,
      attempt: Int,
      stages: Vector[String],
      log: String => Unit
  ): Either[String, PipelineResult] =
    for {
      _ <- Either.cond(
        stages.forall(AllStages.contains),
        (),
        s"unknown stage in ${stages.mkString(",")}"
      )
      // The raw layout, the input files, and the DTD are checked before anything is written.
      layout <- RawLayout.resolve(cfg)
      inputs <- expandInputs(base, layout)
      dblp <-
        if (inputs.dblp.nonEmpty) resolveDblpDtd(base, layout, inputs.dblp).map(Some(_))
        else Right(None)
      m <- manifest(cfg, configHash, codeVersion, attempt, AllStages.filter(stages.contains))
      runDir = runDirOf(cfg, m.runId)
      fs = runDir.getFileSystem(base)
      _ <- writeOnce(
        fs,
        new Path(runDir, "run-manifest.json"),
        CoreJson.encode(m).fold(e => throw new IllegalStateException(e.toString), identity)
      )
      conf = {
        val c = new Configuration(base)
        ConfKeys.write(c, m.runId, cfg)
        c.setBoolean("mapreduce.map.output.compress", true)
        c.set("mapreduce.map.output.compress.codec", cfg.intermediateCompressionCodec)
        dblp.foreach { case (encoding, dtd) =>
          c.set(ConfKeys.DblpEncoding, encoding)
          c.set(ConfKeys.DblpDtdPath, dtd.toString)
        }
        c
      }
      results <- runStages(conf, cfg, runDir, inputs, AllStages.filter(stages.contains), log)
    } yield {
      val stats = readStats(fs, runDir)
      val result = PipelineResult(m.runId, runDir, results, stats)
      writeReports(fs, runDir, cfg, result)
      result
    }

  private def writeOnce(fs: FileSystem, p: Path, content: String): Either[String, Unit] =
    if (fs.exists(p)) {
      val in = fs.open(p)
      val existing = try new String(in.readAllBytes(), StandardCharsets.UTF_8)
      finally in.close()
      Either.cond(
        existing == content,
        (),
        s"$p exists with different content; refusing to overwrite"
      )
    } else Right(write(fs, p, content))

  private def write(fs: FileSystem, p: Path, content: String): Unit = {
    val out = fs.create(p, true)
    try out.write(content.getBytes(StandardCharsets.UTF_8))
    finally out.close()
  }

  /**
   * Expands every configured glob under its dataset's snapshot prefix
   * (`<inputRoot>/<dataset_id>/snapshot_date=<snapshot>/<glob>`, [[RawLayout]]). A glob with no
   * file is an error, and so is a matched file outside its snapshot prefix.
   */
  def expandInputs(
      conf: Configuration,
      cfg: HadoopConfig
  ): Either[String, NormalizeJob.Inputs] =
    RawLayout.resolve(cfg).flatMap(expandInputs(conf, _))

  /** [[expandInputs]] over an already validated layout. */
  def expandInputs(
      conf: Configuration,
      layout: RawLayout.Resolved
  ): Either[String, NormalizeJob.Inputs] = {
    val fs = layout.inputRoot.getFileSystem(conf)
    val expanded = layout.inputs.map { in =>
      val files = in.globs.map { g =>
        val st = Option(fs.globStatus(new Path(in.prefix, g)))
          .map(_.toVector)
          .getOrElse(Vector.empty)
          .filter(_.isFile)
          .map(_.getPath)
        val outside = st.filterNot(RawLayout.isUnder(_, in.prefix))
        if (st.isEmpty) Left(s"input '${in.key}' glob '$g' matched no file under ${in.prefix}")
        else if (outside.nonEmpty)
          Left(s"input '${in.key}' glob '$g' matched ${outside.head}, outside ${in.prefix}")
        else Right(st)
      }
      files.collectFirst { case Left(e) => e } match {
        case Some(e) => Left(e)
        case None =>
          Right(in.key -> files.flatMap(_.toOption.get).distinct.sortBy(_.toString)(IdOrdering))
      }
    }
    expanded.collectFirst { case Left(e) => e } match {
      case Some(e) => Left(e)
      case None =>
        val m = expanded.map(_.toOption.get).toMap.withDefaultValue(Vector.empty[Path])
        Right(
          NormalizeJob.Inputs(
            m("dblp"),
            m("openalexWorks"),
            m("openalexAuthors"),
            m("openalexInstitutions"),
            m("openalexSources"),
            m("openalexTopics"),
            m("crossrefWorks"),
            m("orcidSummaries"),
            m("opencitations"),
            // Registered per glob (CombineWholeFileInputFormat); the files above are pinned.
            layout.inputs
              .filter(_.key == "orcidSummaries")
              .flatMap(in => in.globs.map(g => new Path(in.prefix, g)))
          )
        )
    }
  }

  /**
   * Reads every dblp prolog (one encoding and one DOCTYPE system ID) and returns the dblp encoding
   * and the DTD named by the DOCTYPE system ID, resolved inside the dblp snapshot prefix
   * (`hadoop.dblpDtdDirectory` equals that prefix, [[RawLayout.resolve]]). The DTD must exist there
   * and declare parseable entities; it is never fetched from the network.
   */
  def resolveDblpDtd(
      conf: Configuration,
      layout: RawLayout.Resolved,
      files: Vector[Path]
  ): Either[String, (String, Path)] = {
    val factory = new CompressionCodecFactory(conf)
    val prologs = files.map { f =>
      val fs = f.getFileSystem(conf)
      val raw = fs.open(f)
      val codec: CompressionCodec = factory.getCodec(f)
      val in = if (codec == null) raw else codec.createInputStream(raw)
      try {
        val buf = new Array[Byte](4096)
        val n = in.readNBytes(buf, 0, buf.length)
        DblpProlog.parse(java.util.Arrays.copyOf(buf, n)).left.map(e => s"$f: $e")
      } finally in.close()
    }
    for {
      ps <- prologs.collectFirst { case Left(e) => Left(e) }.getOrElse(Right(
        prologs.map(_.toOption.get)
      ))
      _ <- Either.cond(
        ps.distinct.size == 1,
        (),
        s"dblp inputs declare different prologs: ${ps.distinct}"
      )
      p = ps.head
      _ <- Either.cond(
        java.nio.charset.Charset.isSupported(p.encoding),
        (),
        s"unsupported dblp encoding ${p.encoding}"
      )
      dir <- layout.dblpDtdDirectory.toRight("dblp inputs without a dblp snapshot prefix")
      dtd <- RawLayout.dtdPath(dir, p.systemId)
      text <- {
        val fs = dtd.getFileSystem(conf)
        if (!fs.exists(dtd))
          Left(s"DTD $dtd (DOCTYPE system ID) not found in the dblp snapshot prefix $dir")
        else {
          val in = fs.open(dtd)
          try Right(new String(in.readAllBytes(), StandardCharsets.ISO_8859_1))
          finally in.close()
        }
      }
      _ <- DtdEntities.parse(text).left.map(e => s"DTD $dtd: $e")
    } yield (p.encoding, dtd)
  }

  private def runStages(
      conf: Configuration,
      cfg: HadoopConfig,
      runDir: Path,
      inputs: NormalizeJob.Inputs,
      stages: Vector[String],
      log: String => Unit
  ): Either[String, Vector[StageResult]] = {
    val fs = runDir.getFileSystem(conf)
    def dir(stage: String) = new Path(runDir, stage)
    def existing(stage: String, dataset: String): Option[Path] =
      Some(new Path(dir(stage), dataset)).filter(fs.exists)
    val results = Vector.newBuilder[StageResult]
    var error: Option[String] = None
    stages.foreach { stage =>
      if (error.isEmpty) {
        val out = dir(stage)
        val success = new Path(out, "_SUCCESS")
        if (fs.exists(success)) {
          log(s"stage $stage: already complete at $out (idempotent skip)")
          results += StageResult(stage, "SKIPPED_ALREADY_COMPLETE", readCounters(fs, runDir, stage))
        } else if (fs.exists(out)) {
          error = Some(
            s"stage $stage: $out exists without _SUCCESS (incomplete earlier attempt); inspect and remove it, or use a new attempt number"
          )
        } else {
          val prerequisite = stage match {
            case NormalizeJob.Stage => None
            case CandidateJob.Stage => Some(new Path(dir(BlockingJob.Stage), "_SUCCESS"))
            case _ => Some(new Path(dir(NormalizeJob.Stage), "_SUCCESS"))
          }
          if (prerequisite.exists(p => !fs.exists(p)))
            error =
              Some(s"stage $stage: prerequisite ${prerequisite.get.getParent} is not complete")
          else {
            val job = Job.getInstance(conf)
            stage match {
              case NormalizeJob.Stage =>
                NormalizeJob.configure(job, inputs, cfg.partitions.normalize)
              case IdentifierJob.Stage =>
                IdentifierJob.configure(
                  job,
                  existing(NormalizeJob.Stage, "works"),
                  existing(NormalizeJob.Stage, "profiles"),
                  existing(NormalizeJob.Stage, "citations"),
                  cfg.partitions.identifiers
                )
              case BlockingJob.Stage =>
                BlockingJob.configure(
                  job,
                  new Path(dir(NormalizeJob.Stage), "works"),
                  cfg.partitions.blocking
                )
              case CandidateJob.Stage =>
                CandidateJob.configure(
                  job,
                  new Path(dir(BlockingJob.Stage), "drafts"),
                  cfg.partitions.candidates
                )
              case TeamJob.Stage =>
                TeamJob.configure(
                  job,
                  new Path(dir(NormalizeJob.Stage), "works"),
                  cfg.partitions.teams
                )
            }
            val missingInput = stage match {
              case IdentifierJob.Stage =>
                Vector("works", "profiles", "citations").forall(d =>
                  existing(NormalizeJob.Stage, d).isEmpty
                )
              case BlockingJob.Stage | TeamJob.Stage =>
                existing(NormalizeJob.Stage, "works").isEmpty
              case CandidateJob.Stage => existing(BlockingJob.Stage, "drafts").isEmpty
              case _ => false
            }
            if (missingInput) {
              // Nothing upstream to process: record an empty, complete stage.
              fs.mkdirs(out)
              fs.create(success, false).close()
              log(s"stage $stage: no upstream records; wrote empty stage")
              results += StageResult(stage, "EMPTY_INPUT", Map.empty)
            } else {
              FileOutputFormat.setOutputPath(job, out)
              cfg.outputCompressionCodec.foreach { codec =>
                FileOutputFormat.setCompressOutput(job, true)
                FileOutputFormat.setOutputCompressorClass(
                  job,
                  conf.getClassByName(codec).asSubclass(classOf[CompressionCodec])
                )
              }
              log(s"stage $stage: running ${job.getJobName} -> $out")
              if (!job.waitForCompletion(false))
                error = Some(
                  s"stage $stage: job failed (${job.getStatus.getFailureInfo}); ${failureDiagnostics(job)}"
                )
              else {
                val counters = scholarChainCounters(job)
                writeCountersReport(fs, runDir, stage, counters)
                results += StageResult(stage, "RAN", counters)
              }
            }
          }
        }
      }
    }
    error.toLeft(results.result())
  }

  /** Diagnostics of the first failed task attempts (bounded), for the failure message. */
  private def failureDiagnostics(job: Job): String = {
    val events = job.getTaskCompletionEvents(0, 1000).toVector
    val failed = events.filter(e =>
      e.getStatus == org.apache.hadoop.mapreduce.TaskCompletionEvent.Status.FAILED ||
        e.getStatus == org.apache.hadoop.mapreduce.TaskCompletionEvent.Status.TIPFAILED
    )
    val diags = failed.take(2).flatMap(e =>
      job.getTaskDiagnostics(e.getTaskAttemptId).toVector.map(_.take(600))
    )
    if (diags.isEmpty) "no task diagnostics" else diags.mkString(" | ")
  }

  private def scholarChainCounters(job: Job): Map[String, Long] =
    job.getCounters.getGroupNames.asScala.toVector
      .filter(_.startsWith("scholarchain."))
      .flatMap { g =>
        job.getCounters.getGroup(g).asScala.toVector.map(c => s"$g/${c.getName}" -> c.getValue)
      }
      .toMap

  private def countersJson(counters: Map[String, Long]): String = {
    val obj = ujson.Obj()
    counters.toVector.sortBy(_._1)(IdOrdering).foreach { case (k, v) =>
      obj.value.update(k, ujson.Num(v.toDouble))
    }
    ujson.write(obj, indent = 2)
  }

  private def writeCountersReport(
      fs: FileSystem,
      runDir: Path,
      stage: String,
      counters: Map[String, Long]
  ): Unit =
    write(fs, new Path(runDir, s"reports/$stage-counters.json"), countersJson(counters))

  private def readCounters(fs: FileSystem, runDir: Path, stage: String): Map[String, Long] = {
    val p = new Path(runDir, s"reports/$stage-counters.json")
    if (!fs.exists(p)) Map.empty
    else {
      val in = fs.open(p)
      val text = try new String(in.readAllBytes(), StandardCharsets.UTF_8)
      finally in.close()
      ujson.read(text).obj.toVector.map { case (k, v) => k -> v.num.toLong }.toMap
    }
  }

  /** Merges the per-reducer `stats` outputs of every stage (largest value, smallest witness). */
  def readStats(fs: FileSystem, runDir: Path): Vector[StatEntry] = {
    val files = Option(fs.globStatus(new Path(
      runDir,
      "*/stats/part-*"
    ))).map(_.toVector).getOrElse(Vector.empty)
    val entries = files.flatMap { st =>
      val in = fs.open(st.getPath)
      val text = try new String(in.readAllBytes(), StandardCharsets.UTF_8)
      finally in.close()
      text.split('\n').toVector.filter(_.nonEmpty).map(upickle.default.read[StatEntry](_))
    }
    entries.groupBy(
      _.name
    ).toVector.map { case (_, es) => es.reduce(StatEntry.better) }.sortBy(_.name)
  }

  /**
   * Syntax of a graph-export `partitionKey` (`partition-key-template-v1`): literal text (a tab is a
   * real U+0009 character, written `\t` in JSON) with `{path}` placeholders, where `path` is a
   * dot-separated field path into the output record's JSON and the field is a string. The rendered
   * text is the exact shuffle group key; the record is in part file `part-r-NNNNN` with NNNNN =
   * StablePartition (`partition-sha256-v1`) of that key modulo `reducers`.
   */
  val PartitionKeySyntax = "partition-key-template-v1"

  /** One graph-export dataset: name, path under the run directory, schema, key, reducers. */
  final case class ExportDataset(
      name: String,
      path: String,
      schemaVersion: String,
      partitionKey: String,
      reducers: Int
  )

  /**
   * Graph-export datasets for Spark. Each `partitionKey` is the group key the producing reducer
   * actually partitions by (see the job Scaladocs): normalize groups works (and so their mentions)
   * and abstracts by source record, not by work ID, because conflict quarantine works per source
   * record; one work ID can therefore appear in several part files, once per source record.
   */
  def graphExport(cfg: HadoopConfig): Vector[ExportDataset] = {
    val p = cfg.partitions
    val sourceRecord = "{source}|{sourceRecordId}"
    def side(s: String) = s"{$s.id}|{$s.source}|{$s.sourceRecordId}"
    Vector(
      ExportDataset(
        "works",
        "normalize/works",
        WorkRecord.SchemaVersion,
        s"work\t$sourceRecord",
        p.normalize
      ),
      // A mention is written by its work's reducer group; its source and sourceRecordId are the
      // work's.
      ExportDataset(
        "author-mentions",
        "normalize/mentions",
        AuthorMention.SchemaVersion,
        s"work\t$sourceRecord",
        p.normalize
      ),
      ExportDataset(
        "venues",
        "normalize/venues",
        Venue.SchemaVersion,
        "venue\t{venueId}",
        p.normalize
      ),
      ExportDataset(
        "institutions",
        "normalize/institutions",
        Institution.SchemaVersion,
        "institution\t{institutionId}",
        p.normalize
      ),
      ExportDataset(
        "topics",
        "normalize/topics",
        Topic.SchemaVersion,
        "topic\t{topicId}",
        p.normalize
      ),
      ExportDataset(
        "researcher-profile-evidence",
        "normalize/profiles",
        ResearcherProfileEvidence.SchemaVersion,
        s"profile\t$sourceRecord",
        p.normalize
      ),
      ExportDataset(
        "citations",
        "normalize/citations",
        CitationLink.SchemaVersion,
        "citation\t{oci}",
        p.normalize
      ),
      ExportDataset(
        "abstracts",
        "normalize/abstracts",
        WorkAbstract.SchemaVersion,
        s"abstract\t$sourceRecord",
        p.normalize
      ),
      ExportDataset(
        "publication-teams",
        "teams/teams",
        PublicationTeam.SchemaVersion,
        "{workId}",
        p.teams
      ),
      ExportDataset(
        "authorships",
        "teams/authorships",
        AuthorshipRecord.SchemaVersion,
        "{workId}",
        p.teams
      ),
      ExportDataset(
        "coauthor-pair-candidates",
        "teams/pairs",
        CoauthorPairCandidate.SchemaVersion,
        "{workId}",
        p.teams
      ),
      ExportDataset(
        "oversize-teams",
        "teams/oversize-teams",
        OversizeTeam.SchemaVersion,
        "{workId}",
        p.teams
      ),
      ExportDataset(
        "exact-id-groups",
        "identifiers/groups",
        ExactIdGroup.SchemaVersion,
        "{idKey}",
        p.identifiers
      ),
      ExportDataset(
        "match-candidates",
        "candidates/match-candidates",
        MatchCandidate.SchemaVersion,
        s"{entityKind}|${side("a")}|${side("b")}",
        p.candidates
      ),
      ExportDataset(
        "oversize-blocks",
        "blocking/oversize-blocks",
        OversizeBlock.SchemaVersion,
        "{blockKey}",
        p.blocking
      )
    )
  }

  /**
   * The dblp record-boundary summary of a run (review ruling (c)): raw records the record reader
   * cut short at the end of input (TRUNCATED) or at `hadoop.dblp.maxRecordBytes` (OVERSIZE). A
   * non-zero OVERSIZE count must be escalated to the human architect.
   */
  def dblpRecordBoundary(cfg: HadoopConfig, normalize: Map[String, Long]): ujson.Obj = {
    def c(name: String) = normalize.getOrElse(s"scholarchain.${NormalizeJob.Stage}/$name", 0L)
    val truncated = c(NormalizeJob.DblpRecordTruncated)
    val oversize = c(NormalizeJob.DblpRecordOversize)
    ujson.Obj(
      "truncatedRecords" -> ujson.Num(truncated.toDouble),
      "oversizeRecords" -> ujson.Num(oversize.toDouble),
      "truncatedRecordRejects" ->
        ujson.Num(c(s"dblp.${scholarchain.hadoop.mr.Counters.TruncatedRecord}").toDouble),
      "maxRecordBytes" -> ujson.Num(cfg.dblp.maxRecordBytes.toDouble),
      "escalation" ->
        (if (oversize > 0)
           "REQUIRED: dblp OVERSIZE records > 0; report to the human architect before accepting the run"
         else "none")
    )
  }

  /**
   * Reject reconciliation: every reject a normalizer emitted is either written or collapsed as a
   * byte-identical copy (`reject.EMITTED == written.rejects + reject.DUPLICATE`).
   */
  def rejectReconciliation(normalize: Map[String, Long]): ujson.Obj = {
    def c(name: String) = normalize.getOrElse(s"scholarchain.${NormalizeJob.Stage}/$name", 0L)
    val emitted = c(NormalizeJob.RejectEmitted)
    val written = c("written.rejects")
    val collapsed = c(NormalizeJob.RejectDuplicate)
    ujson.Obj(
      "emitted" -> ujson.Num(emitted.toDouble),
      "written" -> ujson.Num(written.toDouble),
      "duplicatesCollapsed" -> ujson.Num(collapsed.toDouble),
      "reconciled" -> ujson.Bool(emitted == written + collapsed)
    )
  }

  private def writeReports(
      fs: FileSystem,
      runDir: Path,
      cfg: HadoopConfig,
      r: PipelineResult
  ): Unit = {
    val exportManifest = ujson.Obj(
      "schemaVersion" -> "graph-export-manifest-v1",
      "runId" -> r.runId,
      "partitionPolicy" -> StablePartition.PolicyVersion,
      "partitionKeySyntax" -> PartitionKeySyntax,
      "format" -> "JSON Lines (UTF-8), one record per line, files part-r-NNNNN",
      "datasets" -> ujson.Arr.from(graphExport(cfg).map { d =>
        val files = Option(fs.globStatus(new Path(
          runDir,
          s"${d.path}/part-*"
        ))).map(_.toVector).getOrElse(Vector.empty)
        ujson.Obj(
          "name" -> d.name,
          "path" -> d.path,
          "schemaVersion" -> d.schemaVersion,
          "partitionKey" -> d.partitionKey,
          "reducers" -> d.reducers,
          "files" ->
            ujson.Arr.from(files.map(_.getPath.getName).sorted(IdOrdering).map(ujson.Str(_)))
        )
      })
    )
    write(
      fs,
      new Path(runDir, "graph-export-manifest.json"),
      ujson.write(exportManifest, indent = 2)
    )
    val normalizeCounters =
      r.stages.find(_.stage == NormalizeJob.Stage).map(_.counters).getOrElse(Map.empty)
    val report = ujson.Obj(
      "schemaVersion" -> "hadoop-pipeline-report-v1",
      "runId" -> r.runId,
      "dblpRecordBoundary" -> dblpRecordBoundary(cfg, normalizeCounters),
      "rejectReconciliation" -> rejectReconciliation(normalizeCounters),
      "stages" -> ujson.Arr.from(r.stages.map { s =>
        ujson.Obj(
          "stage" -> s.stage,
          "status" -> s.status,
          "counters" -> ujson.read(countersJson(s.counters))
        )
      }),
      "stats" -> ujson.Arr.from(r.stats.map(s =>
        ujson.Obj("name" -> s.name, "value" -> s.value.toDouble, "witness" -> s.witness)
      ))
    )
    write(fs, new Path(runDir, "reports/pipeline-report.json"), ujson.write(report, indent = 2))
  }

  /**
   * Command line: `--config <file> --code-version <git sha> --attempt <n> [--stages a,b]`. The
   * input root and DTD directory come from the configuration (placeholders
   * `SCHOLARCHAIN_HADOOP_INPUT_ROOT`, the raw bucket root such as `s3://<raw-bucket>/`, and
   * `SCHOLARCHAIN_DBLP_DTD_DIR`, the dblp snapshot prefix
   * `s3://<raw-bucket>/dblp/snapshot_date=<hadoop.snapshots.dblp>/`), not from flags.
   */
  def main(args: Array[String]): Unit = {
    val code = ToolRunner.run(new Configuration(), new PipelineTool, args)
    if (code != 0) sys.exit(code)
  }
}

/** Hadoop Tool wrapper (accepts generic options such as `-D key=value` before the arguments). */
class PipelineTool extends Configured with Tool {
  override def run(args: Array[String]): Int = {
    val opts =
      args.sliding(2, 2).collect { case Array(k, v) if k.startsWith("--") => k.drop(2) -> v }.toMap
    def need(k: String) = opts.get(k).toRight(s"missing --$k")
    val result = for {
      configPath <- need("config")
      codeVersion <- need("code-version")
      attempt <- need("attempt").flatMap(a => a.toIntOption.toRight("--attempt must be an integer"))
      doc <- ConfigLoader
        .load(sys.env, Some(java.nio.file.Paths.get(configPath)))
        .left
        .map(_.map(e => s"${e.path}: ${e.message}").mkString("; "))
      cfg <-
        HadoopConfig.from(doc).left.map(_.map(e => s"${e.path}: ${e.message}").mkString("; "))
      stages = opts.get(
        "stages"
      ).map(_.split(',').toVector.map(_.trim)).getOrElse(PipelineDriver.AllStages)
      r <- PipelineDriver.run(
        getConf,
        cfg,
        doc.canonicalHash,
        codeVersion,
        attempt,
        stages,
        s => System.err.println(s)
      )
    } yield (cfg, r)
    result match {
      case Left(e) =>
        System.err.println(s"scholarchain-hadoop: $e")
        1
      case Right((cfg, r)) =>
        System.out.println(s"runId=${r.runId}")
        System.out.println(s"runDir=${r.runDir}")
        r.stages.foreach(s => System.out.println(s"stage ${s.stage}: ${s.status}"))
        r.stages.find(_.stage == NormalizeJob.Stage).foreach { s =>
          val b = PipelineDriver.dblpRecordBoundary(cfg, s.counters)
          System.out.println(
            s"dblp records cut short: truncated=${b("truncatedRecords").num.toLong} " +
              s"oversize=${b("oversizeRecords").num.toLong} escalation=${b("escalation").str}"
          )
        }
        r.stats.foreach(s => System.out.println(s"stat ${s.name}=${s.value} (${s.witness})"))
        0
    }
  }
}
