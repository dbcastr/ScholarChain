package scholarchain.sparkadversarial

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import org.apache.spark.sql.Row
import scholarchain.core.config.ConfigLoader
import scholarchain.spark.config.GraphAnalyticsConfig
import scholarchain.spark.io.PathIo
import scholarchain.spark.pipeline.{GraphAnalyticsPipeline, RunSettings, RunSummary}
import scholarchain.spark.report.MetricsCollector

/**
 * Runs the real Spark graph-analytics job (`GraphAnalyticsPipeline.run`, the code path of
 * `GraphAnalyticsJob`) over upstream runs written by [[UpstreamRun]], and reads its published
 * Parquet datasets back.
 *
 * Configuration: the committed `modules/spark/config/spark-local-bounded.yaml`, read in place and
 * loaded with `core` ConfigLoader exactly as the job loads it, with three values replaced for these
 * small hand-computed graphs (each replacement is checked to have happened):
 *   - `graph.windows`: 2003-2014 and 2015-2026. Every fixture paper lies in 2015-2026, so 2003-2014
 *     is an empty window graph of the same run;
 *   - `paths.maxSourceResearchers` 64 and `paths.maxPairs` 1000: every researcher with a coauthor
 *     is a path seed, so every pair gets a path row and every expected hop count can be checked.
 * Everything else (policy and metric labels, bridge and community settings, partition counts, depth
 * bound, driver bound) stays as committed. The betweenness sample (`sampledSources` 32) covers
 * every vertex of a fixture with at most 32 researchers, so the betweenness estimate is then the
 * exact betweenness (`raw * (n / k) / 2` with k = n).
 */
object AnalyticsRun {
  val EmptyWindow: (Int, Int) = (2003, 2014)
  val Window: (Int, Int) = (2015, 2026)

  lazy val repositoryRoot: Path = {
    var p = Paths.get(System.getProperty("user.dir")).toAbsolutePath
    while (p != null && !Files.exists(p.resolve("build.sbt"))) p = p.getParent
    if (p == null) sys.error("repository root (build.sbt) not found")
    p
  }

  private def replaceOnce(text: String, from: String, to: String): String = {
    val n = text.split(java.util.regex.Pattern.quote(from), -1).length - 1
    if (n != 1) sys.error(s"committed Spark config: expected '$from' exactly once, found $n")
    text.replace(from, to)
  }

  lazy val configText: String = {
    val committed = new String(
      Files.readAllBytes(repositoryRoot.resolve("modules/spark/config/spark-local-bounded.yaml")),
      StandardCharsets.UTF_8
    )
    Vector(
      """windows: ["1936-2026", "2003-2014", "2015-2026"]""" ->
        """windows: ["2003-2014", "2015-2026"]""",
      "maxSourceResearchers: 8" -> "maxSourceResearchers: 64",
      "maxPairs: 16" -> "maxPairs: 1000"
    ).foldLeft(committed) { case (t, (a, b)) => replaceOnce(t, a, b) }
  }

  lazy val config: GraphAnalyticsConfig = {
    val file = LocalSpark.scratch("config").resolve("spark-adversarial.yaml")
    Files.write(file, configText.getBytes(StandardCharsets.UTF_8))
    ConfigLoader
      .load(Map.empty, Some(file))
      .flatMap(GraphAnalyticsConfig.from)
      .fold(e => sys.error(e.map(x => s"${x.path}: ${x.message}").mkString("; ")), identity)
  }

  /** The published datasets of one finished run, read back from Parquet. */
  final class Output(val summary: RunSummary) {
    private val spark = LocalSpark.session

    /**
     * The rows of one dataset. A dataset with no row is a directory without any Parquet part file
     * (Spark writes no file for an empty partitioned output), which has no schema to read: it is
     * returned as no rows.
     */
    def rows(dataset: String): Vector[Row] = {
      val dir = Paths.get(summary.runDirectory.stripPrefix("file:")).resolve(dataset)
      val hasParts = Files.exists(dir) && {
        val s = Files.walk(dir)
        try s.anyMatch(p => p.getFileName.toString.endsWith(".parquet"))
        finally s.close()
      }
      if (!hasParts) Vector.empty
      else spark.read.parquet(dir.toString).collect().toVector
    }
    def inWindow(dataset: String, w: (Int, Int)): Vector[Row] =
      rows(dataset).filter(r =>
        r.getAs[Int]("windowStartYear") == w._1 && r.getAs[Int]("windowEndYear") == w._2
      )
  }

  def run(written: UpstreamRun.Written, name: String): Either[String, Output] = {
    val spark = LocalSpark.session
    val out = LocalSpark.scratch(s"out-$name")
    GraphAnalyticsPipeline
      .run(
        spark,
        new PathIo(spark.sparkContext.hadoopConfiguration),
        config,
        RunSettings(
          written.hadoopRunDirectory.toString,
          written.erRunDirectory.toString,
          out.toString,
          "5" * 40,
          1,
          Some(LocalSpark.scratch(s"ckpt-$name").toString)
        ),
        new MetricsCollector(2000)
      )
      .map(new Output(_))
  }
}
