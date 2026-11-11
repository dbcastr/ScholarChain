package scholarchain.hadoop

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import org.apache.hadoop.conf.Configuration
import scholarchain.core.config.ConfigLoader
import scholarchain.core.config.HadoopConfig
import scholarchain.hadoop.sources.SourceInput
import scholarchain.core.model.SourceType

/** Shared fixtures: repository paths, the local config, and a LocalJobRunner configuration. */
object TestSupport {
  val RunId = "run-" + "a" * 64
  val CodeVersion = "0123456789abcdef0123456789abcdef01234567"

  lazy val repoRoot: Path = {
    var p = Paths.get("").toAbsolutePath
    while (p != null && !Files.exists(p.resolve("datasets/dataset-manifest.yaml"))) p = p.getParent
    require(p != null, "repository root not found")
    p
  }

  /** The committed samples (dataset-engineer's layout; read directly by unit tests only). */
  lazy val samples: Path = repoRoot.resolve("datasets/samples")

  /** The committed local raw zone: the samples in the canonical raw-layout-v1 layout. */
  lazy val localRawZone: Path = repoRoot.resolve("modules/hadoop/local-raw-zone")
  lazy val localConfig: Path = repoRoot.resolve("modules/hadoop/config/hadoop-local-bounded.yaml")
  lazy val erGoldConfig: Path = repoRoot.resolve("modules/hadoop/config/hadoop-local-er-gold.yaml")

  /** Snapshot dates of the committed local configs (`hadoop.snapshots`). */
  val Snapshots: Map[SourceType, String] = Map(
    SourceType.Dblp -> "2026-10-03",
    SourceType.OpenAlex -> "2026-10-14",
    SourceType.Orcid -> "2025-10-20",
    SourceType.Crossref -> "2026-10-21",
    SourceType.OpenCitations -> "2026-09-08"
  )

  /** `<root>/<dataset>/snapshot_date=<date>` for the committed snapshot of a dataset. */
  def snapshotDir(root: Path, source: SourceType): Path =
    root.resolve(source.wire).resolve(s"snapshot_date=${Snapshots(source)}")

  /** The test-fixture DTD (declares the Latin-1 entities used by the samples). */
  lazy val fixtureDtd: Path =
    Paths.get(getClass.getResource("/scholarchain/hadoop/dtd/dblp-2023-06-28.dtd").toURI)

  /** A fresh input root with the fixture DTD in its dblp snapshot prefix; returns the root. */
  def rawZone(prefix: String): Path = {
    val root = tempDir(prefix)
    val dblp = Files.createDirectories(snapshotDir(root, SourceType.Dblp))
    Files.copy(fixtureDtd, dblp.resolve(fixtureDtd.getFileName.toString))
    root
  }

  def read(p: Path): String = new String(Files.readAllBytes(p), StandardCharsets.UTF_8)

  /** Placeholder values; the DTD directory defaults to the input root's dblp snapshot prefix. */
  def env(
      inputRoot: Path,
      outputRoot: Path,
      dtdDir: Option[Path] = None
  ): Map[String, String] =
    Map(
      "SCHOLARCHAIN_HADOOP_INPUT_ROOT" -> inputRoot.toString,
      "SCHOLARCHAIN_HADOOP_OUTPUT_ROOT" -> outputRoot.toString,
      "SCHOLARCHAIN_DBLP_DTD_DIR" ->
        dtdDir.getOrElse(snapshotDir(inputRoot, SourceType.Dblp)).toString
    )

  /** Loads the committed local config, optionally rewriting its text first. */
  def config(
      inputRoot: Path,
      outputRoot: Path,
      edit: String => String = identity,
      file: Path = localConfig,
      dtdDir: Option[Path] = None
  ): (HadoopConfig, String) = {
    val doc = ConfigLoader
      .fromText(edit(read(file)), file.toString, env(inputRoot, outputRoot, dtdDir))
      .fold(es => throw new AssertionError(es.mkString("; ")), identity)
    val cfg =
      HadoopConfig.from(doc).fold(es => throw new AssertionError(es.mkString("; ")), identity)
    (cfg, doc.canonicalHash)
  }

  def hadoopConf(tmp: Path): Configuration = {
    val c = new Configuration()
    c.set("mapreduce.framework.name", "local")
    c.set("fs.defaultFS", "file:///")
    c.set("hadoop.tmp.dir", tmp.resolve("hadoop-tmp").toString)
    c
  }

  def tempDir(prefix: String): Path = Files.createTempDirectory(prefix)

  def input(source: SourceType, raw: String, snapshot: String = "2026-10-03"): SourceInput = {
    val bytes = raw.getBytes(StandardCharsets.UTF_8)
    SourceInput(source, snapshot, RunId, "test/input", "byte:0", raw, bytes, 2000)
  }
}
