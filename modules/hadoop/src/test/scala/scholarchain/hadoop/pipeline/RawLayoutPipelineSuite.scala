package scholarchain.hadoop.pipeline

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import org.apache.hadoop.mapreduce.Job
import org.apache.hadoop.mapreduce.lib.output.FileOutputFormat
import scholarchain.core.config.{ConfigLoader, HadoopConfig}
import scholarchain.core.model.SourceType
import scholarchain.hadoop.TestSupport
import scholarchain.hadoop.io.RawLayout
import scholarchain.hadoop.jobs.NormalizeJob
import scholarchain.hadoop.mr.ConfKeys

/**
 * Driver- and job-level tests of raw-layout-v1 (decision D2): input expansion per dataset over the
 * committed local raw zone, refusal of the old layout and of snapshot mismatches before anything is
 * written, DTD resolution from the dblp snapshot prefix, and the mapper's provenance check.
 */
class RawLayoutPipelineSuite extends munit.FunSuite {
  override val munitTimeout = scala.concurrent.duration.Duration(300, "s")

  private def names(ps: Vector[org.apache.hadoop.fs.Path]): Vector[String] =
    ps.map(_.getName).sorted

  private def under(root: Path, source: SourceType): String =
    TestSupport.snapshotDir(root, source).toString + "/"

  /**
   * Loads the config through the core loader, applies `inject` to the loaded value (to reach the
   * driver with a config core would refuse), and runs every stage.
   */
  private def run(
      root: Path,
      out: Path,
      edit: String => String,
      dtd: Option[Path] = None,
      inject: HadoopConfig => HadoopConfig = identity
  ) = {
    val (cfg, hash) = TestSupport.config(root, out, edit, dtdDir = dtd)
    PipelineDriver.run(
      TestSupport.hadoopConf(out.resolveSibling(out.getFileName.toString + "-tmp")),
      inject(cfg),
      hash,
      TestSupport.CodeVersion,
      1,
      PipelineDriver.AllStages,
      _ => ()
    )
  }

  private def only(key: String, glob: String): String => String = { text =>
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
      keys.map(k => s"    $k: [${if (k == key) "\"" + glob + "\"" else ""}]\n").mkString +
      text.substring(end)
  }

  private val dblpHead = TestSupport.samples.resolve("dblp/dblp-synthetic-coauthorship-sample.xml")

  test("every dataset is read from <inputRoot>/<dataset_id>/snapshot_date=<snapshot>/") {
    val root = TestSupport.localRawZone
    val (cfg, _) = TestSupport.config(root, TestSupport.tempDir("expand-out"))
    val in = PipelineDriver
      .expandInputs(TestSupport.hadoopConf(TestSupport.tempDir("expand-tmp")), cfg)
      .fold(e => fail(e), identity)
    def check(files: Vector[org.apache.hadoop.fs.Path], source: SourceType): Unit = {
      assert(files.nonEmpty, source.wire)
      files.foreach(f =>
        assert(f.toUri.getPath.startsWith(under(root, source)), s"${source.wire}: $f")
      )
    }
    check(in.dblp, SourceType.Dblp)
    Vector(
      in.openalexWorks,
      in.openalexAuthors,
      in.openalexInstitutions,
      in.openalexSources,
      in.openalexTopics
    ).foreach(check(_, SourceType.OpenAlex))
    check(in.crossrefWorks, SourceType.Crossref)
    check(in.orcidSummaries, SourceType.Orcid)
    check(in.opencitations, SourceType.OpenCitations)
    assertEquals(
      names(in.dblp),
      Vector("dblp-2026-10-03-head-sample.xml", "dblp-synthetic-coauthorship-sample.xml")
    )
    assertEquals(in.orcidSummaries.size, 7)
    assertEquals(
      names(in.crossrefWorks),
      Vector("works-linked-to-dblp-sample.jsonl", "works-synthetic-sample.jsonl")
    )
    // The er-gold configuration adds the er-gold-v1 links of the same snapshot prefixes.
    val (gold, _) = TestSupport.config(
      root,
      TestSupport.tempDir("expand-gold-out"),
      file = TestSupport.erGoldConfig
    )
    val g = PipelineDriver
      .expandInputs(TestSupport.hadoopConf(TestSupport.tempDir("expand-gold-tmp")), gold)
      .fold(e => fail(e), identity)
    assertEquals(
      names(g.dblp),
      Vector(
        "dblp-2026-10-03-er-sample-v1.xml",
        "dblp-2026-10-03-head-sample.xml",
        "dblp-synthetic-coauthorship-sample.xml"
      )
    )
    assert(g.dblp.forall(_.toUri.getPath.startsWith(under(root, SourceType.Dblp))))
    assert(g.crossrefWorks.exists(_.toUri.getPath.contains("/er-gold-v1/")))
  }

  test("the old layout (no snapshot_date segment) is refused before anything is written") {
    val root = TestSupport.tempDir("old-layout-in")
    Files.createDirectories(root.resolve("dblp"))
    Files.copy(dblpHead, root.resolve("dblp/x.xml"))
    Files.copy(TestSupport.fixtureDtd, root.resolve("dblp/dblp-2023-06-28.dtd"))
    val out = TestSupport.tempDir("old-layout-out").resolve("out")
    // The old relative-to-root glob is refused by the core loader at load time...
    val doc = ConfigLoader
      .fromText(
        only("dblp", "dblp/*.xml")(TestSupport.read(TestSupport.localConfig)),
        "t.yaml",
        TestSupport.env(root, out)
      )
      .fold(es => fail(es.mkString("; ")), identity)
    val core = HadoopConfig.from(doc)
    assert(
      core.left.exists(_.exists(e =>
        e.path == "hadoop.inputs.dblp[0]" && e.message.contains("may not start with a dataset ID")
      )),
      core.toString
    )
    assert(!Files.exists(out), "a config refused by core writes no run directory")
    // ...and, injected past the core loader, by the driver's own layout check, by name...
    val named = run(
      root,
      out,
      only("dblp", "*.xml"),
      inject = c => c.copy(inputs = c.inputs.copy(dblp = Vector("dblp/*.xml")))
    )
    assert(named.left.exists(_.contains("starts with a dataset ID")), named.toString)
    assert(!Files.exists(out), "a glob refused by the driver writes no run directory")
    // ...and a snapshot-relative glob finds nothing outside the snapshot prefix.
    val r = run(root, out, only("dblp", "*.xml"))
    assert(
      r.left.exists(
        _.contains(s"matched no file under ${under(root, SourceType.Dblp).stripSuffix("/")}")
      ),
      r.toString
    )
    assert(!Files.exists(out), "a refused layout writes no run directory")
  }

  test("a snapshot date that disagrees with the path is refused") {
    // The files exist only under another snapshot date than hadoop.snapshots.dblp.
    val root = TestSupport.tempDir("mismatch-in")
    val other = Files.createDirectories(root.resolve("dblp/snapshot_date=2026-09-01"))
    Files.copy(dblpHead, other.resolve("x.xml"))
    Files.copy(TestSupport.fixtureDtd, other.resolve("dblp-2023-06-28.dtd"))
    val out = TestSupport.tempDir("mismatch-out").resolve("out")
    val r = run(root, out, only("dblp", "*.xml"))
    assert(r.left.exists(_.contains("snapshot_date=2026-10-03")), r.toString)
    // Pointing the DTD directory at the other snapshot is refused as well.
    val d = run(root, out, only("dblp", "*.xml"), dtd = Some(other))
    assert(d.left.exists(_.contains("hadoop.dblpDtdDirectory")), d.toString)
    assert(!Files.exists(out))
  }

  test("the DTD is resolved from the dblp snapshot prefix and nowhere else") {
    val conf = TestSupport.hadoopConf(TestSupport.tempDir("dtd-tmp"))
    // Committed local raw zone: the DTD named by the DOCTYPE, inside the dblp snapshot prefix.
    val (cfg, _) = TestSupport.config(TestSupport.localRawZone, TestSupport.tempDir("dtd-out"))
    val layout = RawLayout.resolve(cfg).fold(e => fail(e), identity)
    val in = PipelineDriver.expandInputs(conf, layout).fold(e => fail(e), identity)
    val (encoding, dtd) =
      PipelineDriver.resolveDblpDtd(conf, layout, in.dblp).fold(e => fail(e), identity)
    assertEquals(encoding, "ISO-8859-1")
    assertEquals(
      dtd.toUri.getPath,
      under(TestSupport.localRawZone, SourceType.Dblp) + "dblp-2023-06-28.dtd"
    )

    // A DTD present only outside the snapshot prefix is never used.
    val root = TestSupport.tempDir("dtd-missing-in")
    val dblp = Files.createDirectories(TestSupport.snapshotDir(root, SourceType.Dblp))
    Files.copy(dblpHead, dblp.resolve("x.xml"))
    Files.copy(TestSupport.fixtureDtd, root.resolve("dblp-2023-06-28.dtd"))
    Files.copy(TestSupport.fixtureDtd, root.resolve("dblp").resolve("dblp-2023-06-28.dtd"))
    val out = TestSupport.tempDir("dtd-missing-out").resolve("out")
    val r = run(root, out, only("dblp", "*.xml"))
    assert(r.left.exists(_.contains("not found in the dblp snapshot prefix")), r.toString)
    assert(!Files.exists(out))

    // A DOCTYPE system ID that is not a plain file name is refused (no network, no traversal).
    val net = TestSupport.rawZone("dtd-net-in")
    val xml = new String(Files.readAllBytes(dblpHead), StandardCharsets.ISO_8859_1)
      .replace("SYSTEM \"dblp-2023-06-28.dtd\"", "SYSTEM \"https:dblp.dtd\"")
    Files.write(
      TestSupport.snapshotDir(net, SourceType.Dblp).resolve("x.xml"),
      xml.getBytes(StandardCharsets.ISO_8859_1)
    )
    val n = run(net, TestSupport.tempDir("dtd-net-out").resolve("out"), only("dblp", "*.xml"))
    assert(n.left.exists(_.contains("system ID")), n.toString)
  }

  test("a mapper refuses a record whose input path does not carry its provenance snapshot") {
    val root = TestSupport.tempDir("mapper-in")
    val dir = Files.createDirectories(TestSupport.snapshotDir(root, SourceType.Crossref))
    Files.copy(
      TestSupport.samples.resolve("crossref/works-synthetic-sample.jsonl"),
      dir.resolve("w.jsonl")
    )
    val (cfg, _) = TestSupport.config(
      root,
      TestSupport.tempDir("mapper-cfg-out"),
      only("crossrefWorks", "*.jsonl")
    )
    val tmp = TestSupport.tempDir("mapper-tmp")
    val inputs = PipelineDriver
      .expandInputs(TestSupport.hadoopConf(tmp), cfg)
      .fold(e => fail(e), identity)

    /**
     * Runs the real normalize job (LocalJobRunner) with the given task snapshot for crossref;
     * returns whether it succeeded and its output directory. The two runs below differ only in that
     * snapshot, so the failure is caused by the provenance check. LocalJobRunner does not expose
     * task diagnostics; the refusal message is asserted in RawLayoutSuite.
     */
    def normalize(snapshot: String): (Boolean, Path) = {
      val conf = TestSupport.hadoopConf(tmp)
      ConfKeys.write(
        conf,
        TestSupport.RunId,
        cfg.copy(snapshots = cfg.snapshots.updated(SourceType.Crossref, snapshot))
      )
      val job = Job.getInstance(conf)
      NormalizeJob.configure(job, inputs, 1)
      val out = TestSupport.tempDir("mapper-out").resolve("normalize")
      FileOutputFormat.setOutputPath(job, new org.apache.hadoop.fs.Path(out.toString))
      (job.waitForCompletion(false), out)
    }

    // Control: the path's snapshot equals the configured one; every record carries it.
    val (ok, good) = normalize("2026-10-21")
    assert(ok)
    val works = Files
      .list(good.resolve("works"))
      .iterator()
      .asScala
      .filter(_.getFileName.toString.startsWith("part-"))
      .flatMap(f => Files.readAllLines(f, StandardCharsets.UTF_8).asScala)
      .map(l => upickle.default.read[scholarchain.core.model.WorkRecord](l))
      .toVector
    assertEquals(works.size, 3)
    works.foreach(w =>
      assertEquals(
        w.provenance.sources,
        Vector(scholarchain.core.model.SourceSnapshot(SourceType.Crossref, "2026-10-21"))
      )
    )

    // The task configuration names another snapshot than the path read: the task fails and no
    // record is written with the wrong snapshot.
    val (bad, out) = normalize("2026-10-20")
    assert(!bad)
    assert(!Files.exists(out.resolve("works")))
    assert(!Files.exists(out.resolve("_SUCCESS")))
  }
}
