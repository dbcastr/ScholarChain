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

  lazy val samples: Path = repoRoot.resolve("datasets/samples")
  lazy val localConfig: Path = repoRoot.resolve("modules/hadoop/config/hadoop-local-bounded.yaml")

  /** The test-fixture DTD directory (declares the Latin-1 entities used by the samples). */
  lazy val fixtureDtdDir: Path =
    Paths.get(getClass.getResource("/scholarchain/hadoop/dtd/dblp-2023-06-28.dtd").toURI).getParent

  def read(p: Path): String = new String(Files.readAllBytes(p), StandardCharsets.UTF_8)

  def env(inputRoot: Path, outputRoot: Path, dtdDir: Path = fixtureDtdDir): Map[String, String] =
    Map(
      "SCHOLARCHAIN_HADOOP_INPUT_ROOT" -> inputRoot.toString,
      "SCHOLARCHAIN_HADOOP_OUTPUT_ROOT" -> outputRoot.toString,
      "SCHOLARCHAIN_DBLP_DTD_DIR" -> dtdDir.toString
    )

  /** Loads the committed local config, optionally rewriting its text first. */
  def config(
      inputRoot: Path,
      outputRoot: Path,
      edit: String => String = identity
  ): (HadoopConfig, String) = {
    val doc = ConfigLoader
      .fromText(edit(read(localConfig)), localConfig.toString, env(inputRoot, outputRoot))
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
