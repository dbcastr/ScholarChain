package scholarchain.hadoop.io

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import org.apache.hadoop.mapreduce.{Job, TaskAttemptID}
import org.apache.hadoop.mapreduce.lib.input.{CombineFileSplit, FileInputFormat, MultipleInputs}
import org.apache.hadoop.mapreduce.lib.output.FileOutputFormat
import org.apache.hadoop.mapreduce.task.TaskAttemptContextImpl
import scholarchain.core.config.HadoopConfig
import scholarchain.core.ids.Orcid
import scholarchain.core.model.{
  RejectRecord,
  ResearcherProfileEvidence,
  SourceSnapshot,
  SourceType
}
import scholarchain.hadoop.TestSupport
import scholarchain.hadoop.jobs.{JobWiring, NormalizeJob, NormalizeReducer, OrcidMapper}
import scholarchain.hadoop.mr.ConfKeys
import scholarchain.hadoop.pipeline.PipelineDriver

/**
 * H-1 (Phase 15 work order 08): per-iD ORCID record files are read many files per split by
 * [[CombineWholeFileInputFormat]], registered per glob, with normalize output byte-identical to the
 * one-split-per-file [[WholeFileInputFormat]] wiring it replaces.
 *
 * Fixture: the ORCID 2026 subset layout `orcid/snapshot_date=<s>/subset-v2-10k/<last3>/<iD>.xml`
 * with valid records of varied size, locked-record `error:error` documents, a malformed file, an
 * empty file, and non-matching files the glob must not read.
 */
class CombineWholeFileInputFormatSuite extends munit.FunSuite {
  override val munitTimeout = scala.concurrent.duration.Duration(300, "s")

  private val Glob = "subset-v2-10k/*/*.xml"
  private val Snapshot = TestSupport.Snapshots(SourceType.Orcid)
  private val Valid = 40
  private val Locked = 3

  private def id(i: Int): String = {
    val base = f"000000000${100000 + i}%06d"
    val d = base + Orcid.checkCharacter(base)
    d.grouped(4).mkString("-")
  }

  private val recordTemplate =
    TestSupport.read(TestSupport.samples.resolve("orcid/synthetic/0000-0000-0000-001X.xml"))
  private val lockedTemplate =
    TestSupport.read(TestSupport.samples.resolve("orcid/summaries-2025/0000-0001-5029-1000.xml"))

  /** One synthetic record per iD; the padding comment varies the file sizes (0.5-12 KB extra). */
  private def record(i: Int): String = {
    val pad = s"<!-- ${"p" * ((i * 997) % 12000 + 500)} -->\n"
    val r =
      recordTemplate.replace("0000-0000-0000-001X", id(i)).replace("Varnquist", s"Varnquist$i")
    val at = r.indexOf("<record:record")
    r.substring(0, at) + pad + r.substring(at)
  }

  final case class Zone(root: Path, files: Vector[(String, Array[Byte])]) {
    def relative(name: String): String =
      s"orcid/snapshot_date=$Snapshot/subset-v2-10k/${name.stripSuffix(".xml").takeRight(3)}/$name"
    def totalBytes: Long = files.map(_._2.length.toLong).sum
  }

  /** The per-iD layout. `files` lists only what the glob must match (name, bytes). */
  private def zone(prefix: String): Zone = {
    val root = TestSupport.rawZone(prefix)
    val subset = TestSupport.snapshotDir(root, SourceType.Orcid).resolve("subset-v2-10k")
    def put(name: String, bytes: Array[Byte]): (String, Array[Byte]) = {
      val dir = Files.createDirectories(subset.resolve(name.stripSuffix(".xml").takeRight(3)))
      Files.write(dir.resolve(name), bytes)
      name -> bytes
    }
    val valid = (0 until Valid).map(i => put(s"${id(i)}.xml", record(i).getBytes("UTF-8")))
    val locked = (Valid until Valid + Locked).map { i =>
      put(
        s"${id(i)}.xml",
        lockedTemplate.replace("0000-0001-5029-1000", id(i)).getBytes(StandardCharsets.UTF_8)
      )
    }
    val malformed = put(s"${id(90)}.xml", "<record:record><unclosed>".getBytes("UTF-8"))
    val empty = put(s"${id(91)}.xml", Array.emptyByteArray)
    // Not matched by the glob: never read.
    Files.write(subset.resolve(id(0).takeRight(3)).resolve("README.txt"), "x".getBytes("UTF-8"))
    Files.write(subset.resolve(s"${id(1)}.xml"), record(1).getBytes("UTF-8"))
    Zone(root, (valid ++ locked :+ malformed :+ empty).toVector)
  }

  private def onlyOrcid(text: String): String = {
    val start = text.indexOf("  inputs:\n")
    val end = text.indexOf("  dblp:\n", start)
    val keys = Vector(
      "dblp",
      "openalexWorks",
      "openalexAuthors",
      "openalexInstitutions",
      "openalexSources",
      "openalexTopics",
      "crossrefWorks",
      "orcidSummaries",
      "opencitations"
    )
    text.substring(0, start) + "  inputs:\n" +
      keys
        .map(k => s"    $k: [${if (k == "orcidSummaries") "\"" + Glob + "\"" else ""}]\n")
        .mkString +
      text.substring(end)
  }

  private def configOf(z: Zone, out: Path): (HadoopConfig, String) =
    TestSupport.config(z.root, out, onlyOrcid)

  private def inputsOf(z: Zone): (HadoopConfig, NormalizeJob.Inputs) = {
    val (cfg, _) = configOf(z, TestSupport.tempDir("cwf-cfg-out"))
    val in = PipelineDriver
      .expandInputs(TestSupport.hadoopConf(TestSupport.tempDir("cwf-tmp")), cfg)
      .fold(e => fail(e), identity)
    (cfg, in)
  }

  private def ceilDiv(a: Long, b: Long): Long = (a + b - 1) / b

  private def readAll(
      format: CombineWholeFileInputFormat,
      job: Job,
      splits: Vector[org.apache.hadoop.mapreduce.InputSplit]
  ): Vector[(String, Array[Byte])] =
    splits.flatMap { s =>
      val ctx = new TaskAttemptContextImpl(job.getConfiguration, new TaskAttemptID())
      val r = format.createRecordReader(s, ctx)
      r.initialize(s, ctx)
      val b = Vector.newBuilder[(String, Array[Byte])]
      while (r.nextKeyValue()) {
        val v = r.getCurrentValue
        b += r.getCurrentKey.toString -> java.util.Arrays.copyOf(v.getBytes, v.getLength)
      }
      assertEquals(r.getProgress, 1.0f)
      r.close()
      b.result()
    }

  test("N per-iD files give at most ceil(totalBytes / maxSplit) splits, each file read once") {
    val z = zone("cwf-splits")
    val (_, in) = inputsOf(z)
    assertEquals(in.orcidSummaries.size, z.files.size)
    assertEquals(in.orcidGlobs.map(_.getName), Vector("*.xml"))
    val maxSplit = 16L * 1024
    val job = Job.getInstance(TestSupport.hadoopConf(TestSupport.tempDir("cwf-splits-tmp")))
    job.getConfiguration.setLong(CombineWholeFileInputFormat.MaxSplitBytesKey, maxSplit)
    FileInputFormat.setInputPaths(job, in.orcidGlobs*)
    CombineWholeFileInputFormat.pin(job.getConfiguration, in.orcidSummaries)
    val format = new CombineWholeFileInputFormat
    val splits = format.getSplits(job).asScala.toVector
    val bound = ceilDiv(z.totalBytes, maxSplit)
    assert(z.totalBytes > 8 * maxSplit, s"fixture too small: ${z.totalBytes}")
    assert(splits.size <= bound, s"${splits.size} splits > ceil(${z.totalBytes}/$maxSplit)=$bound")
    assert(splits.size >= 2 && splits.size < z.files.size, s"${splits.size} splits")
    val combined = splits.map(_.asInstanceOf[CombineFileSplit])
    // Every split but the last reaches the bound; files are never cut.
    assert(combined.count(_.getLength < maxSplit) <= 1, combined.map(_.getLength).toString)
    combined.foreach(s => assert(s.getStartOffsets.forall(_ == 0L)))

    // One record per file, keyed by the file path, holding the file's exact bytes.
    val records = readAll(format, job, splits)
    assertEquals(records.size, z.files.size)
    val byName = records.map { case (k, v) => new org.apache.hadoop.fs.Path(k).getName -> v }
    assertEquals(byName.map(_._1).sorted, z.files.map(_._1).sorted)
    val expected = z.files.toMap
    byName.foreach { case (n, v) => assert(java.util.Arrays.equals(v, expected(n)), n) }
    assertEquals(records.map(_._1).sorted, in.orcidSummaries.map(_.toString).sorted)

    // The default bound (64 MiB) puts this whole input in one split.
    val dflt = Job.getInstance(TestSupport.hadoopConf(TestSupport.tempDir("cwf-default-tmp")))
    FileInputFormat.setInputPaths(dflt, in.orcidGlobs*)
    CombineWholeFileInputFormat.pin(dflt.getConfiguration, in.orcidSummaries)
    assertEquals(new CombineWholeFileInputFormat().getSplits(dflt).size, 1)
    assertEquals(CombineWholeFileInputFormat.DefaultMaxSplitBytes, 64L * 1024 * 1024)
  }

  test("the job registers one input per glob and refuses a file set other than the validated one") {
    val z = zone("cwf-pin")
    val (_, in) = inputsOf(z)
    val job = Job.getInstance(TestSupport.hadoopConf(TestSupport.tempDir("cwf-pin-tmp")))
    NormalizeJob.configure(job, in, 1)
    val entries = job.getConfiguration.get("mapreduce.input.multipleinputs.dir.formats").split(',')
    assertEquals(entries.length, 1, entries.toVector.toString)
    assert(entries.head.endsWith(";" + classOf[CombineWholeFileInputFormat].getName))
    assert(entries.head.startsWith(in.orcidGlobs.head.toString))
    assert(
      job.getConfiguration.get(CombineWholeFileInputFormat.PinKey).startsWith(s"${z.files.size}:")
    )

    def splitsOf(pinned: Vector[org.apache.hadoop.fs.Path]) = {
      val j = Job.getInstance(TestSupport.hadoopConf(TestSupport.tempDir("cwf-pin-tmp")))
      FileInputFormat.setInputPaths(j, in.orcidGlobs*)
      if (pinned.nonEmpty) CombineWholeFileInputFormat.pin(j.getConfiguration, pinned)
      scala.util.Try(new CombineWholeFileInputFormat().getSplits(j).size)
    }
    assert(splitsOf(in.orcidSummaries).isSuccess)
    // A file that appeared after validation fails the job before any task runs.
    val extra = TestSupport.snapshotDir(z.root, SourceType.Orcid).resolve("subset-v2-10k/999")
    Files.createDirectories(extra)
    Files.write(extra.resolve("late.xml"), record(5).getBytes("UTF-8"))
    val changed = splitsOf(in.orcidSummaries)
    assert(
      changed.failed.toOption.exists(_.getMessage.contains("changed after validation")),
      changed.toString
    )
    // An unpinned registration is refused.
    val unpinned = splitsOf(Vector.empty)
    assert(unpinned.failed.toOption.exists(_.getMessage.contains("no file pin")), unpinned.toString)
    // A glob without validated files (or the reverse) is a wiring defect.
    val bad = Job.getInstance(TestSupport.hadoopConf(TestSupport.tempDir("cwf-pin-tmp")))
    intercept[IllegalArgumentException](
      CombineWholeFileInputFormat.register(bad, in.orcidGlobs, Vector.empty, classOf[OrcidMapper])
    )
  }

  /** Runs the real normalize job (LocalJobRunner) and returns its output files and counters. */
  private def runNormalize(
      cfg: HadoopConfig,
      wire: Job => Unit,
      conf: org.apache.hadoop.conf.Configuration => Unit = _ => ()
  ): (Map[String, Array[Byte]], Map[String, Long]) = {
    val tmp = TestSupport.tempDir("cwf-run-tmp")
    val c = TestSupport.hadoopConf(tmp)
    ConfKeys.write(c, TestSupport.RunId, cfg)
    conf(c)
    val job = Job.getInstance(c)
    wire(job)
    val out = TestSupport.tempDir("cwf-run-out").resolve("normalize")
    FileOutputFormat.setOutputPath(job, new org.apache.hadoop.fs.Path(out.toString))
    assert(job.waitForCompletion(false))
    val files = Files
      .walk(out)
      .iterator()
      .asScala
      .filter(Files.isRegularFile(_))
      .filterNot(_.getFileName.toString.startsWith("."))
      .filterNot(_.getFileName.toString == "_SUCCESS")
      .map(p => out.relativize(p).toString -> Files.readAllBytes(p))
      .toMap
    val group = job.getCounters.getGroup(s"scholarchain.${NormalizeJob.Stage}")
    (files, group.iterator().asScala.map(x => x.getName -> x.getValue).toMap)
  }

  /** The wiring this change replaces: one MultipleInputs entry and one split per ORCID file. */
  private def perFileWiring(in: NormalizeJob.Inputs, reducers: Int)(job: Job): Unit = {
    in.orcidSummaries.foreach(p =>
      MultipleInputs.addInputPath(job, p, classOf[WholeFileInputFormat], classOf[OrcidMapper])
    )
    JobWiring.shuffle(job, reducers)
    job.setReducerClass(classOf[NormalizeReducer])
  }

  private lazy val parity = {
    val z = zone("cwf-parity")
    val (cfg, in) = inputsOf(z)
    val reference = runNormalize(cfg, perFileWiring(in, 3))
    val combined = runNormalize(
      cfg,
      NormalizeJob.configure(_, in, 3),
      _.setLong(CombineWholeFileInputFormat.MaxSplitBytesKey, 24L * 1024)
    )
    (z, reference, combined)
  }

  private def lines(files: Map[String, Array[Byte]], dataset: String): Vector[String] =
    files.toVector
      .filter(_._1.startsWith(s"$dataset/part-"))
      .sortBy(_._1)
      .flatMap { case (_, b) =>
        new String(b, StandardCharsets.UTF_8).split('\n').filter(_.nonEmpty)
      }

  test("normalize output is byte-identical to the one-split-per-file wiring, in fewer map tasks") {
    val (z, (refFiles, refCounters), (files, counters)) = parity
    assertEquals(files.keySet, refFiles.keySet)
    assert(files.keySet.exists(_.startsWith("profiles/part-r-")), files.keySet.toString)
    assert(files.keySet.exists(_.startsWith("rejects/part-r-")), files.keySet.toString)
    files.foreach { case (k, v) => assert(java.util.Arrays.equals(v, refFiles(k)), k) }
    // Map tasks: one per file before, bounded by bytes now.
    assertEquals(refCounters(NormalizeJob.OrcidInputSplits), z.files.size.toLong)
    val splits = counters(NormalizeJob.OrcidInputSplits)
    assert(splits >= 2 && splits <= ceilDiv(z.totalBytes, 24L * 1024), s"$splits splits")
    assertEquals(
      counters - NormalizeJob.OrcidInputSplits,
      refCounters - NormalizeJob.OrcidInputSplits
    )
    assertEquals(counters("orcid.INPUT_RECORDS"), z.files.size.toLong)
    assertEquals(counters("orcid.ACCEPTED"), Valid.toLong)
    assertEquals(counters(NormalizeJob.RejectEmitted), counters("written.rejects"))
  }

  test("locked records (error:error documents) are still counted and written as rejects") {
    val (_, _, (files, counters)) = parity
    val rejects = lines(files, "rejects").map(upickle.default.read[RejectRecord](_))
    val locked = rejects.filter(_.reasonCode == "ORCID_ERROR_DOCUMENT")
    assertEquals(locked.size, Locked)
    assertEquals(
      locked.flatMap(_.sourceRecordId).sorted,
      (Valid until Valid + Locked).map(id).toVector
    )
    assertEquals(counters("orcid.UNSUPPORTED_RECORD"), Locked.toLong)
    // Malformed and empty files are rejects too: nothing is dropped.
    assertEquals(counters("orcid.REJECTED"), (Locked + 2).toLong)
    assertEquals(rejects.size, Locked + 2)
  }

  test("relative names and provenance are unchanged") {
    val (z, _, (files, _)) = parity
    val rejects = lines(files, "rejects").map(upickle.default.read[RejectRecord](_))
    val names = z.files.map(_._1).toSet
    rejects.foreach { r =>
      val name = r.inputFile.substring(r.inputFile.lastIndexOf('/') + 1)
      assert(names.contains(name), r.inputFile)
      assertEquals(r.inputFile, z.relative(name))
      assertEquals(r.inputLocator, "file")
      assertEquals(r.snapshot, Snapshot)
      assertEquals(r.runId, TestSupport.RunId)
    }
    val profiles = lines(files, "profiles").map(upickle.default.read[ResearcherProfileEvidence](_))
    assertEquals(profiles.map(_.sourceRecordId).sorted, (0 until Valid).map(id).toVector)
    profiles.foreach { p =>
      assertEquals(p.provenance.sources, Vector(SourceSnapshot(SourceType.Orcid, Snapshot)))
      assertEquals(p.provenance.sourceRecordIds, Vector(p.sourceRecordId))
      assertEquals(p.provenance.runId, TestSupport.RunId)
    }
  }

  test("the driver registers the configured ORCID glob and runs it in one split by default") {
    val z = zone("cwf-driver")
    val out = TestSupport.tempDir("cwf-driver-out")
    val (cfg, hash) = configOf(z, out)
    val r = PipelineDriver
      .run(
        TestSupport.hadoopConf(TestSupport.tempDir("cwf-driver-tmp")),
        cfg,
        hash,
        TestSupport.CodeVersion,
        1,
        PipelineDriver.AllStages,
        _ => ()
      )
      .fold(e => fail(e), identity)
    val n = r.stages.find(_.stage == NormalizeJob.Stage).get.counters
    def c(k: String) = n(s"scholarchain.${NormalizeJob.Stage}/$k")
    assertEquals(c(NormalizeJob.OrcidInputSplits), 1L)
    assertEquals(c("orcid.INPUT_RECORDS"), z.files.size.toLong)
    assertEquals(c("orcid.UNSUPPORTED_RECORD"), Locked.toLong)
    assertEquals(c("written.profiles"), Valid.toLong)
  }
}
