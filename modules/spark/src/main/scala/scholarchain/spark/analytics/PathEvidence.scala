package scholarchain.spark.analytics

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import org.apache.spark.storage.StorageLevel
import org.apache.spark.HashPartitioner
import scholarchain.core.ids.{CoauthorPair, IdOrdering}
import scholarchain.core.model.{CoauthorEdge, TimeWindow}
import scholarchain.spark.algorithms.{BoundedPaths, GraphIndex}
import scholarchain.spark.config.GraphAnalyticsConfig
import scholarchain.spark.exports.{
  DistanceEstimateRow,
  PathEvidenceRow,
  ProvRow,
  RowContracts,
  RowSchemas
}
import scholarchain.spark.graph.{IntegrityCode, IntegrityViolation, Producer, ProvenanceContext}
import scholarchain.spark.runtime.Bounded

/**
 * Job 5: bounded shortest paths with materialized evidence, and the sampled distance estimate.
 *
 * Benchmark pairs are chosen deterministically: the researchers with the largest weighted degree
 * (ties broken by researcher ID), then the first `paths.maxPairs` pairs of that set in
 * researcher-ID order. The selection is a function of the graph and the configuration, so a later
 * run with the same inputs materializes evidence for the same pairs.
 *
 * Every pair gets a row, including the pairs with no path:
 *   - `FOUND`: the row carries the full researcher path, the coauthor edge ID of every hop, and the
 *     joint publication count of every hop, so a runtime answer can cite exact evidence;
 *   - `BEYOND_DEPTH_BOUND`: both researchers are in the same component but farther apart than the
 *     configured depth bound. This is a bound of this run, not a statement about connectivity, and
 *     it is also written to `integrity-violations` so the gap is visible;
 *   - `DIFFERENT_COMPONENT`: the component table (exact) says no path exists.
 */
object PathEvidence {
  val Stage = "path-evidence"

  final case class Result(
      rows: RDD[PathEvidenceRow],
      violations: RDD[IntegrityViolation],
      queries: Long,
      found: Long,
      beyondDepth: Long,
      differentComponent: Long,
      meanHops: Double,
      bfsRounds: Int,
      bfsTruncated: Boolean
  )

  final case class DistanceResult(
      rows: RDD[DistanceEstimateRow],
      violations: RDD[IntegrityViolation],
      estimatedComponents: Long
  )

  val StatusFound = "FOUND"
  val StatusBeyondDepth = "BEYOND_DEPTH_BOUND"
  val StatusDifferentComponent = "DIFFERENT_COMPONENT"

  /** Every status a path row may carry, as `RowContracts` checks them. */
  val Statuses: Set[String] = Set(StatusFound, StatusBeyondDepth, StatusDifferentComponent)

  val DistanceLimitations: String =
    "sampled-root estimate: the mean distance and effective diameter are computed over the " +
      "distances from a seeded random sample of roots, truncated at the BFS depth bound, so pairs " +
      "farther apart than the bound are missing and both numbers are lower bounds; sampledRoots " +
      "is the number of roots actually drawn in the component (at most the configured bound, and " +
      "smaller in a component smaller than it), so the sample size of each estimate is explicit; " +
      "only components with at least two researchers are estimated, and only the configured " +
      "number of largest ones"

  def pathId(window: TimeWindow, source: String, target: String, ordinal: Int): String =
    s"path:${window.startYear}-${window.endYear}:$source->$target#$ordinal"

  def build(
      spark: SparkSession,
      graph: GraphIndex,
      edges: RDD[CoauthorEdge],
      componentGroups: Grouping.Groups,
      degree: RDD[(String, (Long, Double))],
      window: TimeWindow,
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext,
      largestComponentId: String
  ): Result = {
    val sc = spark.sparkContext
    val partitions = cfg.spark.graphPartitions
    val part = new HashPartitioner(partitions)
    val cap = cfg.spark.maxDriverRows
    val bounds = cfg.spark.paths

    // ---- seed selection (bounded) -----------------------------------------------------------
    val seedCount = math.min(bounds.maxSourceResearchers, math.max(1, graph.numVertices.toInt))
    val seeds = Bounded
      .topK(
        degree.map { case (researcherId, (_, weighted)) => (-weighted, researcherId) },
        seedCount,
        cap,
        s"path seeds of ${window.startYear}-${window.endYear}"
      )
      .map(_._2)
    val seedSet = seeds.toSet
    // The bound of these two materializations is the seed count, not the global driver bound:
    // there is one row per seed researcher, so asking for more would hide a defect behind a
    // bound two orders of magnitude larger than the result.
    val seedVids = Bounded
      .take(
        graph.vertexIndex.filter { case (researcherId, _) => seedSet.contains(researcherId) },
        seedCount,
        "seed vertex indices"
      )
      .toMap
    val seedComponents = Bounded
      .take(
        componentGroups.membership.filter { case (researcherId, _) =>
          seedSet.contains(researcherId)
        },
        seedCount,
        "seed component membership"
      )
      .toMap
    val orderedSeeds = seeds.sorted(IdOrdering)
    val candidatePairs = orderedSeeds
      .combinations(2)
      .collect { case Vector(a, b) => (a, b) }
      .toVector
      .take(bounds.maxPairs)
    val resolvablePairs = candidatePairs.filter { case (a, b) =>
      seedVids.contains(a) && seedVids.contains(b)
    }
    val sameComponent = resolvablePairs.filter { case (a, b) =>
      seedComponents.get(a).map(_._1) == seedComponents.get(b).map(_._1)
    }

    if (resolvablePairs.isEmpty)
      Result(
        sc.emptyRDD[PathEvidenceRow],
        sc.emptyRDD[IntegrityViolation],
        0L,
        0L,
        0L,
        0L,
        0.0,
        0,
        false
      )
    else {
      val sources = sameComponent.map { case (a, _) => seedVids(a) }.toSet
      val bfs = BoundedPaths.bfs(graph, sources, bounds.maxDepth, cfg.spark.checkpointInterval)
      val states = bfs.states.persist(StorageLevel.MEMORY_AND_DISK)
      val vertexPairs = sameComponent.map { case (a, b) => (seedVids(a), seedVids(b)) }.toSet
      val vertexPaths =
        BoundedPaths.reconstruct(states, vertexPairs, bounds.maxDepth, partitions)
      val named = Paths.namePaths(vertexPaths, graph.vertexById, partitions)
      // Hop evidence: the coauthor edge of every step of every path. The path count is bounded by
      // configuration, so this joins a small RDD against the window's edges.
      val steps = named.flatMap { p =>
        p.researcherPath
          .sliding(2)
          .toVector
          .zipWithIndex
          .flatMap { case (hop, i) =>
            if (hop.size < 2) None
            else
              CoauthorPair
                .canonical(hop(0), hop(1))
                .map(pair => (pair, (key(p), i)))
          }
      }
      val hopEvidence = edges
        .map(e => ((e.researcherA, e.researcherB), (e.edgeId, e.jointPublicationCount)))
        .join(steps, part)
        .map { case (_, ((edgeId, joint), (pathKey, i))) => (pathKey, Vector((i, edgeId, joint))) }
        .reduceByKey(part, (a, b) => a ++ b)
        .mapValues(_.sortBy(_._1))
      val withEvidence = named
        .map(p => (key(p), p))
        .leftOuterJoin(hopEvidence, part)
        .map { case (_, (p, evidence)) => (p, evidence.getOrElse(Vector.empty)) }
      val materialized = Bounded.take(
        withEvidence,
        math.max(1, bounds.maxPairs * bounds.maxPathsPerPair),
        s"path evidence of ${window.startYear}-${window.endYear}"
      )
      val foundPairs = materialized.map { case (p, _) =>
        unordered(p.sourceResearcherId, p.targetResearcherId)
      }.toSet
      val foundAttempts = materialized.map { case (p, evidence) =>
        val row = PathEvidenceRow(
          RowSchemas.PathEvidence,
          pathId(window, p.sourceResearcherId, p.targetResearcherId, 0),
          p.sourceResearcherId,
          p.targetResearcherId,
          p.hops,
          p.researcherPath,
          evidence.map(_._2),
          evidence.map(_._3),
          BoundedPaths.Algorithm,
          bounds.maxDepth,
          StatusFound,
          cfg.spark.metricVersion,
          prov.runId,
          ProvRow.of(
            prov.metric(
              Producer.Paths,
              Vector(p.sourceResearcherId, p.targetResearcherId) ++ evidence.map(_._2)
            )
          ),
          window.startYear,
          window.endYear
        )
        RowContracts.pathEvidence(Stage, row, StatusFound, Statuses)
      }
      val missing =
        resolvablePairs.filterNot(pair => foundPairs.contains(unordered(pair._1, pair._2)))
      val missingAttempts = missing.map { case (a, b) =>
        val status =
          if (seedComponents.get(a).map(_._1) == seedComponents.get(b).map(_._1)) StatusBeyondDepth
          else StatusDifferentComponent
        val row = PathEvidenceRow(
          RowSchemas.PathEvidence,
          pathId(window, a, b, 0),
          a,
          b,
          -1,
          Seq.empty,
          Seq.empty,
          Seq.empty,
          BoundedPaths.Algorithm,
          bounds.maxDepth,
          status,
          cfg.spark.metricVersion,
          prov.runId,
          ProvRow.of(prov.metric(Producer.Paths, Vector(a, b))),
          window.startYear,
          window.endYear
        )
        RowContracts.pathEvidence(Stage, row, StatusFound, Statuses)
      }
      // A row that fails its own contract is a defect of this stage: it is written to
      // integrity-violations instead of to the path-evidence table, never both and never neither.
      val foundRows = foundAttempts.flatMap(_.toOption)
      val missingRows = missingAttempts.flatMap(_.toOption)
      val contractViolations = (foundAttempts ++ missingAttempts).flatMap(_.left.toOption)
      val beyond = missingRows.count(_.status == StatusBeyondDepth)
      val different = missingRows.count(_.status == StatusDifferentComponent)
      val violations = missingRows.filter(_.status == StatusBeyondDepth).map { row =>
        IntegrityViolation(
          Stage,
          IntegrityCode.PathBeyondDepthBound,
          "researcher-pair",
          s"${row.sourceResearcherId}|${row.targetResearcherId}",
          s"no path within ${bounds.maxDepth} hops; both researchers are in component " +
            seedComponents.get(row.sourceResearcherId).map(_._1).getOrElse("unknown") +
            s" (largest component is '$largestComponentId')",
          Some(window.startYear),
          Some(window.endYear)
        )
      }
      val meanHops =
        if (foundRows.isEmpty) 0.0
        else foundRows.map(_.hopCount.toDouble).sum / foundRows.size.toDouble
      Result(
        sc.parallelize(foundRows ++ missingRows, 1),
        sc.parallelize(violations ++ contractViolations, 1),
        resolvablePairs.size.toLong,
        foundRows.size.toLong,
        beyond.toLong,
        different.toLong,
        meanHops,
        bfs.rounds,
        bfs.truncated
      )
    }
  }

  /** The sampled distance estimate of the largest components. */
  def distanceEstimates(
      spark: SparkSession,
      graph: GraphIndex,
      componentLabels: RDD[(Long, Long)],
      componentGroups: Grouping.Groups,
      window: TimeWindow,
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): DistanceResult = {
    val sc = spark.sparkContext
    val partitions = cfg.spark.graphPartitions
    val part = new HashPartitioner(partitions)
    val settings = cfg.spark.distanceEstimate
    val selected = Bounded.topK(
      componentGroups.byLabel
        .filter { case (_, (_, size)) => size >= 2L }
        .map { case (labelId, (componentId, size)) => (-size, componentId, labelId) },
      math.max(1, settings.maxComponents),
      math.max(1, settings.maxComponents),
      s"distance-estimate components of ${window.startYear}-${window.endYear}"
    )
    if (selected.isEmpty)
      DistanceResult(sc.emptyRDD[DistanceEstimateRow], sc.emptyRDD[IntegrityViolation], 0L)
    else {
      val labels = selected.map(_._3).toSet
      val roots = BoundedPaths
        .sampleRoots(
          componentLabels,
          labels,
          settings.sampleRoots,
          settings.seed,
          partitions
        )
        .persist(StorageLevel.MEMORY_AND_DISK)
      // The true sample size per component: `sampleRoots` is an upper bound, and a component with
      // fewer researchers than that yields fewer roots. The estimate rows carry this count, not
      // the configured bound, so the sampling bias is computable from the row.
      val rootCounts = BoundedPaths.rootCounts(roots, partitions)
      val sources = Bounded
        .take(
          roots.map(_._2),
          math.max(1, settings.sampleRoots * settings.maxComponents),
          s"distance-estimate roots of ${window.startYear}"
        )
        .toSet
      val bfs = BoundedPaths.bfs(
        graph,
        sources,
        cfg.spark.paths.maxDepth,
        cfg.spark.checkpointInterval
      )
      val stats = Paths.distanceStats(
        bfs.states,
        componentLabels,
        rootCounts,
        settings.effectiveDiameterQuantile,
        partitions
      )
      val attempts = stats
        .map(s => (s.componentLabel, s))
        .join(componentGroups.byLabel, part)
        .map { case (_, (s, (componentId, size))) =>
          val row = DistanceEstimateRow(
            RowSchemas.DistanceEstimate,
            componentId,
            size,
            s.sampledRoots,
            settings.sampleRoots,
            settings.seed,
            s.reachedPairs,
            s.meanDistance,
            settings.effectiveDiameterQuantile,
            s.effectiveDiameter,
            s.maxObservedDistance,
            cfg.spark.paths.maxDepth,
            bfs.truncated,
            BoundedPaths.Algorithm,
            DistanceLimitations,
            cfg.spark.metricVersion,
            prov.runId,
            ProvRow.of(prov.metric(Producer.Paths, Vector(componentId))),
            window.startYear,
            window.endYear
          )
          RowContracts.distanceEstimate(Stage, row)
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val rows = attempts.flatMap(_.toOption)
      DistanceResult(rows, attempts.flatMap(_.left.toOption), rows.count())
    }
  }

  private def key(p: NamedPath): String = s"${p.sourceResearcherId}->${p.targetResearcherId}"

  private def unordered(a: String, b: String): (String, String) =
    if (IdOrdering.compare(a, b) <= 0) (a, b) else (b, a)
}
