package scholarchain.spark.config

import java.nio.charset.StandardCharsets
import java.nio.file.Files

import scholarchain.core.config.ConfigLoader
import scholarchain.spark.SparkFixture
import scholarchain.spark.fixtures.TestConfig

/**
 * The committed Spark configuration and its reader. Windows, algorithm names, versions, parameters
 * and bounds are configuration: the reader has no default for any of them, and a value that would
 * make a measure unreproducible is rejected.
 */
class ConfigSuite extends munit.FunSuite {
  private lazy val text: String =
    new String(Files.readAllBytes(SparkFixture.configFile), StandardCharsets.UTF_8)

  private def load(body: String) =
    ConfigLoader
      .fromText(body, "test.yaml", Map.empty)
      .flatMap(doc => GraphAnalyticsConfig.from(doc))

  test("the committed configuration loads and fixes every policy value") {
    val cfg = TestConfig.config
    assertEquals(cfg.configVersion, "scholarchain-config-v1")
    assert(cfg.configHash.startsWith("sha256:"))
    assertEquals(cfg.graph.policyVersion, "coauthor-graph-v1")
    assertEquals(cfg.spark.metricVersion, "graph-metrics-v1")
    assertEquals(cfg.spark.summaryVersion, "graph-summary-v1")
    assertEquals(
      cfg.windows.map(w => s"${w.startYear}-${w.endYear}"),
      Vector("1936-2026", "2003-2014", "2015-2026"),
      "windows are returned ordered by start year, then end year"
    )
    assertEquals(cfg.graph.maxRepresentativeWorkIds, 25)
    assert(cfg.spark.maxDriverRows >= cfg.spark.paths.maxPairs)
    assert(
      cfg.spark.maxDriverRows >=
        cfg.spark.distanceEstimate.sampleRoots * cfg.spark.distanceEstimate.maxComponents
    )
    assert(
      cfg.spark.maxDriverRows >= TestConfig.bridge.sampledSources,
      "the betweenness source sample is materialized on the driver too"
    )
    assertEquals(TestConfig.community.name, CommunitySettings.LabelPropagation)
    assertEquals(TestConfig.community.maxIterations, 10)
    assert(TestConfig.community.weighted)
    assertEquals(TestConfig.community.tieBreak, "smallest-label")
    assertEquals(TestConfig.bridge.name, BridgeSettings.CrossCommunityDegree)
    assertEquals(TestConfig.bridge.maxDepth, 6)
    assertEquals(TestConfig.bridge.sampledSources, 32)
    assertEquals(TestConfig.bridge.seed, 20261027L)
  }

  test("the committed configuration names no environment-specific value") {
    val values = text.linesIterator.filterNot(_.trim.startsWith("#")).mkString("\n")
    assert(!values.contains("${SCHOLARCHAIN_"), "paths are job arguments, not configuration")
  }

  test("a missing key is an error naming the key, never a default") {
    val broken = text.linesIterator.filterNot(_.trim.startsWith("metricVersion:")).mkString("\n")
    val errors = load(broken).swap.getOrElse(Vector.empty)
    assert(
      errors.exists(e => e.path == "sparkAnalytics.metricVersion"),
      errors.map(_.path).mkString(",")
    )
  }

  test("a driver bound below the largest bounded result is rejected") {
    val broken = text.replace("maxDriverRows: 2000", "maxDriverRows: 4")
    val errors = load(broken).swap.getOrElse(Vector.empty)
    assert(
      errors.exists(e => e.path == "sparkAnalytics.maxDriverRows"),
      errors.map(e => s"${e.path}: ${e.message}").mkString("; ")
    )
  }

  test("a driver bound below the betweenness source sample is rejected at load") {
    // The sample size lives in the graph.bridge parameters while the bound lives in
    // sparkAnalytics, so the check spans both sections. Without it the run would fail inside
    // Bounded.topK after building the graph instead of before reading a byte.
    val broken = text
      // 40 still satisfies the in-section bound (sampleRoots 8 x maxComponents 5), so the only
      // thing that can reject this file is the cross-section check.
      .replace("maxDriverRows: 2000", "maxDriverRows: 40")
      .replace("sampledSources: \"32\"", "sampledSources: \"64\"")
    val errors = load(broken).swap.getOrElse(Vector.empty)
    assert(
      errors.exists(e =>
        e.path == "sparkAnalytics.maxDriverRows" &&
          e.message.contains("graph.bridge.parameters.sampledSources")
      ),
      errors.map(e => s"${e.path}: ${e.message}").mkString("; ")
    )
    assert(load(text).isRight, "the committed configuration still loads")
  }

  test("an unimplemented algorithm name is rejected with the known names") {
    val broken = text.replace("name: \"cross-community-degree\"", "name: \"betweenness-exact\"")
    val cfg = load(broken).getOrElse(sys.error("the graph section still parses"))
    val error = BridgeSettings.from(cfg.graph.bridge).swap.getOrElse("")
    assert(error.contains("is not implemented"), error)
    assert(error.contains("cross-community-degree"), error)

    val brokenCommunity = text.replace("name: \"label-propagation\"", "name: \"louvain\"")
    val communityCfg =
      load(brokenCommunity).getOrElse(sys.error("the graph section still parses"))
    val communityError = CommunitySettings.from(communityCfg.graph.community).swap.getOrElse("")
    assert(communityError.contains("is not implemented"), communityError)
  }

  test("a missing or malformed algorithm parameter is rejected") {
    val broken = text.replace("      maxIterations: \"10\"", "      maxIterations: \"many\"")
    val cfg = load(broken).getOrElse(sys.error("the graph section still parses"))
    val error = CommunitySettings.from(cfg.graph.community).swap.getOrElse("")
    assert(error.contains("maxIterations"), error)

    val withoutSeed =
      text.linesIterator.filterNot(_.trim.startsWith("seed: \"20261027\"")).mkString("\n")
    val seedCfg = load(withoutSeed).getOrElse(sys.error("the graph section still parses"))
    val seedError = BridgeSettings.from(seedCfg.graph.bridge).swap.getOrElse("")
    assert(seedError.contains("seed"), seedError)
  }

  test("algorithm names accept the documented camel-case spellings") {
    val camel = text
      .replace("name: \"cross-community-degree\"", "name: \"approxBetweenness\"")
      .replace("name: \"label-propagation\"", "name: \"labelPropagation\"")
    val cfg = load(camel).getOrElse(sys.error("the graph section still parses"))
    assertEquals(
      BridgeSettings.from(cfg.graph.bridge).map(_.name),
      Right(BridgeSettings.ApproximateBetweenness)
    )
    assertEquals(
      CommunitySettings.from(cfg.graph.community).map(_.name),
      Right(CommunitySettings.LabelPropagation)
    )
  }

  test("the run manifest parameters cover every knob that changes a number") {
    val parameters = scholarchain.spark.pipeline.GraphAnalyticsPipeline.parameters(
      TestConfig.config,
      TestConfig.community,
      TestConfig.bridge,
      "er-policy-v2"
    )
    Vector(
      "graphPolicyVersion",
      "metricVersion",
      "summaryVersion",
      "windows",
      "maxRepresentativeWorkIds",
      "componentsAlgorithm",
      "kCoreAlgorithm",
      "pathAlgorithm",
      "pathMaxDepth",
      "distanceSeed",
      "effectiveDiameterQuantile",
      "entityResolutionPolicyVersion",
      "bridge.name",
      "bridge.version",
      "community.name",
      "community.version",
      "community.parameters.maxIterations",
      "bridge.parameters.sampledSources"
    ).foreach(key => assert(parameters.contains(key), s"$key is missing from the run parameters"))
    assertEquals(parameters("windows"), "1936-2026,2003-2014,2015-2026")
  }
}
