package scholarchain.spark.config

import scholarchain.core.config.{Collect, ConfigDocument, ConfigError, GraphConfig}
import scholarchain.core.model.TimeWindow

import Collect.*

/**
 * `sparkAnalytics`: the Spark graph-analytics section of `scholarchain-config-v1`.
 *
 * Every value is required; there is no default anywhere in this reader. Nothing here is
 * environment-specific: the Hadoop run directory, the entity-resolution run directory, and the
 * output root are command-line arguments of the job (so one configuration file, and therefore one
 * config hash, describes the policy for every environment), while every window, algorithm name,
 * version, bound, and iteration limit is read from the file.
 *
 * Cross-field rules: `graphPartitions` and `shufflePartitions` are >= 1; `maxDriverRows` bounds
 * every driver-side materialization (see `scholarchain.spark.runtime.Bounded`), so it must be at
 * least as large as the largest bounded result the job builds (`paths.maxPairs`,
 * `paths.maxSourceResearchers`, `distanceEstimate.sampleRoots`).
 */
final case class SparkAnalyticsConfig(
    metricVersion: String,
    summaryVersion: String,
    shufflePartitions: Int,
    graphPartitions: Int,
    outputPartitions: Int,
    maxDriverRows: Int,
    checkpointInterval: Int,
    componentsMaxIterations: Int,
    kCoreMaxIterations: Int,
    paths: PathConfig,
    distanceEstimate: DistanceEstimateConfig,
    maxListedItems: Int,
    maxReportedViolations: Int
)

/**
 * `sparkAnalytics.paths`: bounds of every path query. `maxDepth` is the hop bound of the bounded
 * BFS (a pair farther apart than `maxDepth` has no path evidence and is reported as
 * `BEYOND_DEPTH_BOUND`, never as "not connected"); `maxSourceResearchers` bounds how many BFS
 * sources one run expands; `maxPairs` bounds the benchmark pairs; `maxPathsPerPair` bounds the
 * materialized shortest paths per pair.
 */
final case class PathConfig(
    maxDepth: Int,
    maxSourceResearchers: Int,
    maxPairs: Int,
    maxPathsPerPair: Int
)

/**
 * `sparkAnalytics.distanceEstimate`: the sampled-root distance estimate. `sampleRoots` roots are
 * drawn per component with the fixed `seed` (so the estimate is reproducible from the run
 * manifest); `effectiveDiameterQuantile` in (0, 1] is the reachable-pair quantile reported as the
 * effective diameter.
 */
final case class DistanceEstimateConfig(
    sampleRoots: Int,
    maxComponents: Int,
    seed: Long,
    effectiveDiameterQuantile: Double
)

/** The whole configuration this job reads: core `graph` plus `sparkAnalytics`. */
final case class GraphAnalyticsConfig(
    configVersion: String,
    configHash: String,
    graph: GraphConfig,
    spark: SparkAnalyticsConfig
) {

  /** Configured windows in a canonical order: by start year, then end year. */
  def windows: Vector[TimeWindow] =
    graph.windows.distinct.sortBy(w => (w.startYear, w.endYear))
}

object SparkAnalyticsConfig {
  private val P = "sparkAnalytics"

  def from(doc: ConfigDocument): R[SparkAnalyticsConfig] = {
    val metric = version(doc, s"$P.metricVersion")
    val summary = version(doc, s"$P.summaryVersion")
    val shuffle = positiveInt(doc, s"$P.shufflePartitions")
    val graphParts = positiveInt(doc, s"$P.graphPartitions")
    val outParts = positiveInt(doc, s"$P.outputPartitions")
    val driverRows = positiveInt(doc, s"$P.maxDriverRows")
    val checkpoint = positiveInt(doc, s"$P.checkpointInterval")
    val components = positiveInt(doc, s"$P.components.maxIterations")
    val kcore = positiveInt(doc, s"$P.kcore.maxIterations")
    val paths = readPaths(doc)
    val distance = readDistance(doc)
    val listed = positiveInt(doc, s"$P.summaries.maxListedItems")
    val violations = positiveInt(doc, s"$P.integrity.maxReportedViolations")
    build(
      metric,
      summary,
      shuffle,
      graphParts,
      outParts,
      driverRows,
      checkpoint,
      components,
      kcore,
      paths,
      distance,
      listed,
      violations
    )(()).flatMap { _ =>
      val p = get(paths)
      val d = get(distance)
      val needed = Vector(
        p.maxPairs,
        p.maxSourceResearchers,
        d.sampleRoots * d.maxComponents
      ).max
      val bound = require(
        get(driverRows) >= needed,
        s"$P.maxDriverRows",
        s"must be >= the largest bounded driver result ($needed)"
      )
      build(bound)(
        SparkAnalyticsConfig(
          get(metric),
          get(summary),
          get(shuffle),
          get(graphParts),
          get(outParts),
          get(driverRows),
          get(checkpoint),
          get(components),
          get(kcore),
          p,
          d,
          get(listed),
          get(violations)
        )
      )
    }
  }

  private def readPaths(doc: ConfigDocument): R[PathConfig] = {
    val depth = positiveInt(doc, s"$P.paths.maxDepth")
    val sources = positiveInt(doc, s"$P.paths.maxSourceResearchers")
    val pairs = positiveInt(doc, s"$P.paths.maxPairs")
    val perPair = positiveInt(doc, s"$P.paths.maxPathsPerPair")
    build(depth, sources, pairs, perPair)(
      PathConfig(get(depth), get(sources), get(pairs), get(perPair))
    )
  }

  private def readDistance(doc: ConfigDocument): R[DistanceEstimateConfig] = {
    val roots = positiveInt(doc, s"$P.distanceEstimate.sampleRoots")
    val components = positiveInt(doc, s"$P.distanceEstimate.maxComponents")
    val seed = doc.long(s"$P.distanceEstimate.seed")
    val quantile = doc.double(s"$P.distanceEstimate.effectiveDiameterQuantile").flatMap { q =>
      if (q > 0.0 && q <= 1.0) Right(q)
      else
        Left(
          Vector(
            ConfigError(s"$P.distanceEstimate.effectiveDiameterQuantile", "must be within (0, 1]")
          )
        )
    }
    build(roots, components, seed, quantile)(
      DistanceEstimateConfig(get(roots), get(components), get(seed), get(quantile))
    )
  }
}

object GraphAnalyticsConfig {

  /**
   * Reads both sections, collecting every error in both, and cross-checks the bounds that span
   * them.
   *
   * `sparkAnalytics.maxDriverRows` bounds every driver-side materialization, and one of those is
   * the betweenness source sample, whose size lives in the `graph.bridge` parameters. Checking it
   * here fails the run at configuration load with a message naming both keys, instead of inside
   * `Bounded.topK` after the graph has already been built.
   */
  def from(doc: ConfigDocument): R[GraphAnalyticsConfig] = {
    val v = doc.string("configVersion")
    val g = GraphConfig.from(doc)
    val s = SparkAnalyticsConfig.from(doc)
    build(v, g, s)(GraphAnalyticsConfig(get(v), doc.canonicalHash, get(g), get(s))).flatMap { cfg =>
      val sampledSources = BridgeSettings
        .from(cfg.graph.bridge)
        .map(_.sampledSources)
        .getOrElse(0)
      build(
        require(
          cfg.spark.maxDriverRows >= sampledSources,
          "sparkAnalytics.maxDriverRows",
          s"must be >= graph.bridge.parameters.sampledSources ($sampledSources), which is " +
            "materialized on the driver as the betweenness source sample"
        )
      )(cfg)
    }
  }

  /** The bridge and community algorithm parameters, as the run manifest records them. */
  def algorithmParameters(cfg: GraphAnalyticsConfig): Map[String, String] = {
    def params(prefix: String, name: String, ver: String, ps: Map[String, String]) =
      Map(s"$prefix.name" -> name, s"$prefix.version" -> ver) ++
        ps.map { case (k, v) => s"$prefix.parameters.$k" -> v }
    params(
      "bridge",
      cfg.graph.bridge.name,
      cfg.graph.bridge.version,
      cfg.graph.bridge.parameters
    ) ++
      params(
        "community",
        cfg.graph.community.name,
        cfg.graph.community.version,
        cfg.graph.community.parameters
      )
  }
}
