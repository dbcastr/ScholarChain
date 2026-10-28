package scholarchain.spark.fixtures

import scholarchain.core.config.{ConfigDocument, ConfigLoader}
import scholarchain.spark.SparkFixture
import scholarchain.spark.config.{BridgeSettings, CommunitySettings, GraphAnalyticsConfig}

/**
 * The committed Spark configuration, loaded exactly as the job loads it. The tests run against the
 * real `modules/spark/config/spark-local-bounded.yaml`, so a configuration change that breaks a
 * policy assumption fails the tests instead of surviving until a cloud run.
 */
object TestConfig {
  lazy val document: ConfigDocument =
    ConfigLoader
      .load(Map.empty, Some(SparkFixture.configFile))
      .fold(
        errors => sys.error(errors.map(e => s"${e.path}: ${e.message}").mkString("; ")),
        identity
      )

  lazy val config: GraphAnalyticsConfig =
    GraphAnalyticsConfig
      .from(document)
      .fold(
        errors => sys.error(errors.map(e => s"${e.path}: ${e.message}").mkString("; ")),
        identity
      )

  lazy val community: CommunitySettings =
    CommunitySettings.from(config.graph.community).fold(e => sys.error(e), identity)

  lazy val bridge: BridgeSettings =
    BridgeSettings.from(config.graph.bridge).fold(e => sys.error(e), identity)
}
