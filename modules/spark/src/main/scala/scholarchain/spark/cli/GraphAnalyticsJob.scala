package scholarchain.spark.cli

import java.nio.file.Paths

import org.apache.spark.sql.SparkSession
import scholarchain.core.config.ConfigLoader
import scholarchain.spark.config.GraphAnalyticsConfig
import scholarchain.spark.io.PathIo
import scholarchain.spark.pipeline.{GraphAnalyticsPipeline, RunSettings, RunSummary}
import scholarchain.spark.report.MetricsCollector

/** Minimal `--key value` argument parsing; an unknown key is an error, never a silent option. */
object Args {
  def parse(args: Array[String], allowed: Set[String]): Either[String, Map[String, String]] = {
    val pairs = args.toVector.grouped(2).toVector
    if (args.length % 2 != 0 || pairs.exists(p => !p.head.startsWith("--")))
      Left("arguments must be --key value pairs")
    else {
      val m = pairs.map(p => p(0).stripPrefix("--") -> p(1)).toMap
      val unknown = m.keySet.diff(allowed).toVector.sorted
      if (unknown.nonEmpty) Left(s"unknown option(s): ${unknown.map("--" + _).mkString(", ")}")
      else Right(m)
    }
  }
}

/**
 * The EMR-submittable entry point of the Spark collaboration-analysis stage.
 *
 * {{{
 * spark-submit --class scholarchain.spark.cli.GraphAnalyticsJob scholarchain-sparkAnalytics.jar \
 *   --config        <configuration file (scholarchain-config-v1; graph and sparkAnalytics)> \
 *   --hadoop-run    <Hadoop run directory holding graph-export-manifest.json> \
 *   --er-run        <entity-resolution run directory (run=<runId>)> \
 *   --out           <output root; results go to <out>/run=<runId>/> \
 *   --code-version  <40-hex Git SHA of the code> \
 *   --attempt       <run attempt, >= 1> \
 *   [--checkpoint-root <scratch root for lineage checkpoints; defaults to <out>/_checkpoints,
 *                      and on EMR should be an HDFS path such as hdfs:///scholarchain/ckpt, so
 *                      no undeclared bytes are written into the published run directory>] \
 *   [--master <url>]      only for a local or standalone run; omit on EMR, where spark-submit
 *                         supplies the master (there is no local[*] default anywhere in this job)
 *   [--app-name <name>]
 * }}}
 *
 * Every path is a URI handled by the cluster's FileSystem (`s3://`, `hdfs://`, or a local path for
 * a bounded local run), and every policy value comes from the configuration file, so the same jar
 * and the same arguments run unchanged on a cluster.
 */
object GraphAnalyticsJob {
  val DefaultAppName = "scholarchain-graph-analytics"
  val MaxReportedStages = 2000

  val Options: Set[String] = Set(
    "config",
    "hadoop-run",
    "er-run",
    "out",
    "code-version",
    "attempt",
    "checkpoint-root",
    "master",
    "app-name"
  )

  def main(args: Array[String]): Unit =
    run(args, sys.env) match {
      case Right(summary) =>
        println(
          s"graph analytics run ${summary.runId} -> ${summary.runDirectory}\n" +
            ujson.write(summary.report, indent = 2)
        )
      case Left(error) =>
        System.err.println(s"graph-analytics: $error")
        sys.exit(2)
    }

  def run(args: Array[String], env: Map[String, String]): Either[String, RunSummary] =
    for {
      a <- Args.parse(args, Options)
      configPath <- a.get("config").toRight("--config is required")
      hadoopRun <- a.get("hadoop-run").toRight("--hadoop-run is required")
      erRun <- a.get("er-run").toRight("--er-run is required")
      out <- a.get("out").toRight("--out is required")
      codeVersion <- a.get("code-version").toRight("--code-version is required")
      attempt <- a
        .get("attempt")
        .flatMap(s => scala.util.Try(s.toInt).toOption)
        .filter(_ >= 1)
        .toRight("--attempt must be an integer >= 1")
      doc <- ConfigLoader
        .load(env, Some(Paths.get(configPath)))
        .left
        .map(_.map(e => s"${e.path}: ${e.message}").mkString("; "))
      cfg <- GraphAnalyticsConfig
        .from(doc)
        .left
        .map(_.map(e => s"${e.path}: ${e.message}").mkString("; "))
      result <- {
        val spark = session(cfg, a.get("master"), a.getOrElse("app-name", DefaultAppName))
        val collector = new MetricsCollector(MaxReportedStages)
        spark.sparkContext.addSparkListener(collector)
        try GraphAnalyticsPipeline.run(
            spark,
            new PathIo(spark.sparkContext.hadoopConfiguration),
            cfg,
            RunSettings(hadoopRun, erRun, out, codeVersion, attempt, a.get("checkpoint-root")),
            collector
          )
        finally spark.stop()
      }
    } yield result

  /**
   * Builds the session. The master is set only when `--master` is given: on EMR it comes from
   * `spark-submit`, so this job has no local-only default.
   */
  def session(
      cfg: GraphAnalyticsConfig,
      master: Option[String],
      appName: String
  ): SparkSession = {
    val builder = SparkSession
      .builder()
      .appName(appName)
      .config("spark.sql.shuffle.partitions", cfg.spark.shufflePartitions.toString)
      .config("spark.sql.sources.partitionOverwriteMode", "dynamic")
    master.foreach(m => builder.master(m): Unit)
    builder.getOrCreate()
  }
}
