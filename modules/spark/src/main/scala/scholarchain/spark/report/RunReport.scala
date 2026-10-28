package scholarchain.spark.report

import scholarchain.core.model.RunManifest
import scholarchain.spark.config.{BridgeSettings, CommunitySettings, GraphAnalyticsConfig}
import scholarchain.spark.exports.ExportedDataset
import scholarchain.spark.input.{ErInputs, HadoopInputs}
import scholarchain.spark.pipeline.RunSettings

/**
 * The run report (`spark-run-report-v1`): the evidence a reviewer reads instead of trusting the
 * code.
 *
 * It records the run identity and its inputs, the configured windows and algorithms with their
 * parameters and stated limitations, the exported datasets with exact record counts, the per-window
 * graph counts, component and community counts, metric distributions, path-test results, the
 * sampled distance estimates, every integrity violation and input reject grouped by code, the
 * observed Spark stage, task and shuffle metrics, and the driver-materialization bound with what
 * the run actually materialized.
 */
object RunReport {
  val SchemaVersion = "spark-run-report-v1"

  def of(
      manifest: RunManifest,
      cfg: GraphAnalyticsConfig,
      community: CommunitySettings,
      bridge: BridgeSettings,
      settings: RunSettings,
      hadoop: HadoopInputs,
      er: ErInputs,
      datasets: Vector[ExportedDataset],
      windows: Vector[WindowReport],
      violations: Vector[((String, String), Long)],
      rejects: Vector[((String, String), Long)],
      collector: MetricsCollector,
      driverBounds: Map[String, Long],
      counters: Map[String, Long]
  ): ujson.Value =
    ujson.Obj(
      "schemaVersion" -> SchemaVersion,
      "runId" -> manifest.runId,
      "pipelineStage" -> manifest.pipelineStage,
      "codeVersion" -> manifest.codeVersion,
      "configHash" -> manifest.configHash,
      "attempt" -> manifest.attempt,
      "inputs" -> ujson.Obj(
        "hadoopRunId" -> hadoop.runId,
        "hadoopRunDirectory" -> settings.hadoopRunDirectory,
        "hadoopPartitionPolicy" -> hadoop.manifest.partitionPolicy,
        "hadoopDatasets" -> ujson.Arr.from(
          hadoop.manifest.datasets.sortBy(_.name).map { d =>
            ujson.Obj(
              "name" -> d.name,
              "path" -> d.path,
              "schemaVersion" -> d.schemaVersion,
              "partitionKey" -> d.partitionKey,
              "reducers" -> d.reducers,
              "files" -> d.files.size
            )
          }
        ),
        "entityResolutionRunId" -> er.runId,
        "entityResolutionRunDirectory" -> settings.erRunDirectory,
        "entityResolutionPolicyVersion" -> er.policyVersion,
        "datasetSnapshots" -> ujson.Arr.from(
          manifest.datasetSnapshots.map(s => ujson.Str(s"${s.source.wire}/${s.snapshot}"))
        )
      ),
      "policy" -> ujson.Obj(
        "graphPolicyVersion" -> cfg.graph.policyVersion,
        "metricVersion" -> cfg.spark.metricVersion,
        "summaryVersion" -> cfg.spark.summaryVersion,
        "maxRepresentativeWorkIds" -> cfg.graph.maxRepresentativeWorkIds,
        "windows" -> ujson.Arr.from(
          cfg.windows.map(w => ujson.Str(s"${w.startYear}-${w.endYear}"))
        ),
        "community" -> ujson.Obj(
          "name" -> community.name,
          "version" -> community.version,
          "maxIterations" -> community.maxIterations,
          "weighted" -> community.weighted,
          "tieBreak" -> community.tieBreak,
          "limitations" ->
            scholarchain.spark.metrics.WindowAnalytics.communityLimitations(community.tieBreak)
        ),
        "bridge" -> ujson.Obj(
          "selectedMeasure" -> bridge.name,
          "version" -> bridge.version,
          "sampledSources" -> bridge.sampledSources,
          "maxDepth" -> bridge.maxDepth,
          "seed" -> ujson.Num(bridge.seed.toDouble),
          "measures" -> ujson.Arr(
            ujson.Obj(
              "name" -> BridgeSettings.CrossCommunityDegree,
              "version" -> scholarchain.spark.analytics.Bridges.CrossCommunityDegreeVersion,
              "exact" -> true,
              "limitations" -> scholarchain.spark.analytics.Bridges.CrossCommunityLimitations
            ),
            ujson.Obj(
              "name" -> BridgeSettings.ApproximateBetweenness,
              "version" -> scholarchain.spark.algorithms.Betweenness.Algorithm,
              "exact" -> false,
              "limitations" -> scholarchain.spark.metrics.WindowAnalytics.BetweennessLimitations
            )
          )
        ),
        "paths" -> ujson.Obj(
          "algorithm" -> scholarchain.spark.algorithms.BoundedPaths.Algorithm,
          "maxDepth" -> cfg.spark.paths.maxDepth,
          "maxSourceResearchers" -> cfg.spark.paths.maxSourceResearchers,
          "maxPairs" -> cfg.spark.paths.maxPairs,
          "maxPathsPerPair" -> cfg.spark.paths.maxPathsPerPair,
          "allPairsShortestPaths" -> false,
          "distanceEstimate" -> ujson.Obj(
            "sampleRoots" -> cfg.spark.distanceEstimate.sampleRoots,
            "maxComponents" -> cfg.spark.distanceEstimate.maxComponents,
            "seed" -> ujson.Num(cfg.spark.distanceEstimate.seed.toDouble),
            "effectiveDiameterQuantile" -> cfg.spark.distanceEstimate.effectiveDiameterQuantile,
            "limitations" -> scholarchain.spark.analytics.PathEvidence.DistanceLimitations
          )
        )
      ),
      "partitioning" -> ujson.Obj(
        "shufflePartitions" -> cfg.spark.shufflePartitions,
        "graphPartitions" -> cfg.spark.graphPartitions,
        "outputPartitions" -> cfg.spark.outputPartitions,
        "checkpointInterval" -> cfg.spark.checkpointInterval,
        "explanation" -> ujson.Arr(
          ujson.Str(
            "ETL stages are keyed by a stable identifier (mention, work, researcher, canonical " +
              "pair) and use one HashPartitioner, so partition assignment is a hash of an ID and " +
              "is identical across runs"
          ),
          ujson.Str(
            "the researcher graph is indexed to Long vertex IDs once per window; the adjacency " +
              "list is partitioned by that index and cached, so the per-iteration join of vertex " +
              "state against adjacency is co-partitioned and only the message aggregation shuffles"
          ),
          ujson.Str(
            "components, label propagation and k-core therefore cost one shuffle per iteration; " +
              "the bounded BFS costs one shuffle per hop and runs from a bounded source set"
          ),
          ujson.Str(
            "iterative state is persisted and checkpointed every checkpointInterval iterations, " +
              "which truncates the lineage of the loop"
          ),
          ujson.Str(
            "the export repartitions each dataset to outputPartitions files per partition " +
              "directory, which is the only shuffle of job 11"
          )
        )
      ),
      "datasets" -> ujson.Arr.from(
        datasets.sortBy(_.name).map { d =>
          ujson.Obj(
            "name" -> d.name,
            "path" -> d.relativePath,
            "schemaVersion" -> d.schemaVersion,
            "partitionColumns" -> ujson.Arr.from(d.partitionColumns.map(ujson.Str(_))),
            "recordCount" -> ujson.Num(d.recordCount.toDouble)
          )
        }
      ),
      "windowReports" -> ujson.Arr.from(windows.map(windowJson)),
      "integrityViolations" -> ujson.Obj(
        "total" -> ujson.Num(violations.map(_._2).sum.toDouble),
        "byStageAndCode" -> ujson.Arr.from(violations.map { case ((stage, code), n) =>
          ujson.Obj("stage" -> stage, "code" -> code, "count" -> ujson.Num(n.toDouble))
        })
      ),
      "inputRejects" -> ujson.Obj(
        "total" -> ujson.Num(rejects.map(_._2).sum.toDouble),
        "byDatasetAndCode" -> ujson.Arr.from(rejects.map { case ((dataset, code), n) =>
          ujson.Obj("dataset" -> dataset, "code" -> code, "count" -> ujson.Num(n.toDouble))
        })
      ),
      "spark" -> ujson.Obj(
        "totals" -> ujson.Obj.from(
          collector.totals.toVector.sortBy(_._1).map { case (k, v) =>
            k -> (ujson.Num(v.toDouble): ujson.Value)
          }
        ),
        "heaviestStages" -> ujson.Arr.from(
          collector.topStages(25).map { s =>
            ujson.Obj(
              "stageId" -> s.stageId,
              "name" -> s.name,
              "tasks" -> s.tasks,
              "shuffleWriteBytes" -> ujson.Num(s.shuffleWriteBytes.toDouble),
              "shuffleWriteRecords" -> ujson.Num(s.shuffleWriteRecords.toDouble),
              "shuffleReadBytes" -> ujson.Num(s.shuffleReadBytes.toDouble),
              "shuffleReadRecords" -> ujson.Num(s.shuffleReadRecords.toDouble),
              "outputRecords" -> ujson.Num(s.outputRecords.toDouble)
            )
          }
        )
      ),
      "counters" -> ujson.Obj.from(
        counters.toVector.sortBy(_._1).map { case (k, v) =>
          k -> (ujson.Num(v.toDouble): ujson.Value)
        }
      ),
      "driverMaterialization" -> ujson.Obj.from(
        driverBounds.toVector.sortBy(_._1).map { case (k, v) =>
          k -> (ujson.Num(v.toDouble): ujson.Value)
        }
      ),
      "invariants" -> ujson.Arr(
        ujson.Str("coauthor pairs are undirected, canonical (researcherA < researcherB), " +
          "self-pairs dropped and duplicates aggregated"),
        ujson.Str("researcher-metrics is closed over each window's graph vertices, and every " +
          "canonical researcher with no metric row in any window is named by an explicit " +
          "RESEARCHER_WITHOUT_WINDOW_METRICS violation (see the counters below)"),
        ujson.Str("every exported row of a dataset this stage defines itself is checked against " +
          "RowContracts before export; a row that fails is written to integrity-violations " +
          "instead of to its table"),
        ujson.Str("no stage collects the full graph on the driver; every driver result is a " +
          "scalar aggregate or bounded by sparkAnalytics.maxDriverRows"),
        ujson.Str("all-pairs shortest paths are never computed"),
        ujson.Str("every output record carries metric or policy version, run ID, window where " +
          "applicable, and provenance; records that fail their contract are counted and written " +
          "to integrity-violations"),
        ujson.Str("the run is reproducible from run-manifest.json: the run ID is its content " +
          "address and has no wall-clock input")
      )
    )

  private def windowJson(w: WindowReport): ujson.Value =
    ujson.Obj(
      "window" -> s"${w.windowStartYear}-${w.windowEndYear}",
      "windowStartYear" -> w.windowStartYear,
      "windowEndYear" -> w.windowEndYear,
      "researchers" -> ujson.Num(w.researchers.toDouble),
      "coauthorEdges" -> ujson.Num(w.coauthorEdges.toDouble),
      "publicationsInWindow" -> ujson.Num(w.publicationsInWindow.toDouble),
      "metricsRows" -> ujson.Num(w.metricsRows.toDouble),
      "closure" -> ujson.Obj(
        "researchersWithoutMetricRow" -> ujson.Num(w.researchersWithoutMetricRow.toDouble),
        "coauthorEdgesExcluded" -> ujson.Num(w.coauthorEdgesExcluded.toDouble),
        "researchersWithEdgesButNoPublication" ->
          ujson.Num(w.researchersWithEdgesButNoPublication.toDouble),
        "rule" ->
          ("the window graph's vertices are exactly the researchers with a resolved publication " +
            "in the window; researcher-metrics holds one row per vertex, and a vertex without a " +
            "row is named by an integrity violation")
      ),
      "components" -> ujson.Obj(
        "count" -> ujson.Num(w.components.toDouble),
        "largestSize" -> ujson.Num(w.largestComponentSize.toDouble),
        "largestFraction" -> w.largestComponentFraction,
        "singletonResearchers" -> ujson.Num(w.singletonResearchers.toDouble)
      ),
      "communities" -> ujson.Obj(
        "count" -> ujson.Num(w.communities.toDouble),
        "largestSize" -> ujson.Num(w.largestCommunitySize.toDouble),
        "crossCommunityEdges" -> ujson.Num(w.crossCommunityEdges.toDouble)
      ),
      "maxCoreness" -> w.maxCoreness,
      "convergence" -> ujson.Arr.from(
        w.convergence.map(c =>
          ujson.Obj(
            "algorithm" -> c.algorithm,
            "iterations" -> c.iterations,
            "converged" -> c.converged,
            "changedInLastIteration" -> ujson.Num(c.changedInLastIteration.toDouble)
          )
        )
      ),
      "paths" -> ujson.Obj(
        "queries" -> ujson.Num(w.pathQueries.toDouble),
        "found" -> ujson.Num(w.pathsFound.toDouble),
        "beyondDepthBound" -> ujson.Num(w.pathsBeyondDepthBound.toDouble),
        "differentComponent" -> ujson.Num(w.pathsInDifferentComponents.toDouble),
        "meanHops" -> w.meanPathHops,
        "bfsRounds" -> w.bfsRounds,
        "bfsTruncated" -> w.bfsTruncated
      ),
      "bridge" -> ujson.Obj(
        "selectedMeasure" -> w.selectedBridgeMeasure,
        "betweennessSources" -> w.betweennessSources
      ),
      "distanceEstimatedComponents" -> ujson.Num(w.distanceEstimatedComponents.toDouble),
      "violations" -> ujson.Num(w.violations.toDouble),
      "partitionCounts" -> ujson.Obj.from(
        w.partitionCounts.toVector.sortBy(_._1).map { case (k, v) =>
          k -> (ujson.Num(v.toDouble): ujson.Value)
        }
      ),
      "distributions" -> ujson.Arr.from(
        w.distributions.map(d =>
          ujson.Obj(
            "name" -> d.name,
            "count" -> ujson.Num(d.count.toDouble),
            "min" -> d.min,
            "max" -> d.max,
            "mean" -> d.mean,
            "buckets" -> ujson.Arr.from(
              d.buckets.map(b =>
                ujson.Obj("bucket" -> b._1, "count" -> ujson.Num(b._2.toDouble))
              )
            )
          )
        )
      )
    )
}
