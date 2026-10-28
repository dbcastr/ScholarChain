package scholarchain.spark

import java.nio.file.{Files, Path, Paths}

import org.apache.spark.sql.SparkSession

/**
 * One local `SparkSession` shared by every suite in this module.
 *
 * Why shared: starting a session costs seconds, and `sbt check` must stay fast. The session is
 * created lazily on first use and lives for the test JVM; nothing in the suites stops it.
 *
 * This is the only place in the module where `local[...]` appears. Production code never names a
 * master: on EMR `spark-submit` supplies it (see `GraphAnalyticsJob`).
 */
object SparkFixture {
  lazy val spark: SparkSession = {
    val session = SparkSession
      .builder()
      .master("local[2]")
      .appName("scholarchain-spark-tests")
      .config("spark.sql.shuffle.partitions", "2")
      .config("spark.ui.enabled", "false")
      .config("spark.driver.host", "localhost")
      .config("spark.sql.warehouse.dir", tempDirectory("warehouse").toString)
      .getOrCreate()
    session.sparkContext.setLogLevel("ERROR")
    session.sparkContext.setCheckpointDir(tempDirectory("checkpoints").toString)
    session
  }

  /** A fresh temporary directory outside the repository, deleted when the JVM exits. */
  def tempDirectory(prefix: String): Path = {
    val dir = Files.createTempDirectory(s"scholarchain-spark-$prefix-")
    dir.toFile.deleteOnExit()
    dir
  }

  /**
   * The committed Spark configuration file, found from either the module or the repository root.
   */
  def configFile: Path =
    Vector(
      Paths.get("config/spark-local-bounded.yaml"),
      Paths.get("modules/spark/config/spark-local-bounded.yaml")
    ).find(Files.exists(_))
      .getOrElse(
        throw new IllegalStateException(
          s"spark-local-bounded.yaml not found from ${Paths.get(".").toAbsolutePath}"
        )
      )
}
