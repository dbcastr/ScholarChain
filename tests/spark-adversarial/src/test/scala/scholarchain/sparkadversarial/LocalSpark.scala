package scholarchain.sparkadversarial

import java.nio.file.{Files, Path}

import org.apache.spark.sql.SparkSession

/**
 * The one local SparkSession of the sparkAdversarialTests JVM (test-engineer's own fixture; the
 * sparkAnalytics test fixtures are not on this classpath). Created lazily, shared by every suite,
 * never stopped by a suite. `local[2]` and two shuffle partitions keep the forked JVM inside its 2
 * GB heap; no result asserted here depends on the partition count.
 */
object LocalSpark {
  lazy val session: SparkSession = {
    val s = SparkSession
      .builder()
      .master("local[2]")
      .appName("scholarchain-spark-adversarial-tests")
      .config("spark.sql.shuffle.partitions", "2")
      .config("spark.ui.enabled", "false")
      .config("spark.driver.host", "localhost")
      .config("spark.sql.warehouse.dir", scratch("warehouse").toString)
      .getOrCreate()
    s.sparkContext.setLogLevel("ERROR")
    s
  }

  /** A fresh directory under the JVM temp directory (never inside the repository). */
  def scratch(prefix: String): Path = {
    val d = Files.createTempDirectory(s"scholarchain-spark-adv-$prefix-")
    d.toFile.deleteOnExit()
    d
  }
}
