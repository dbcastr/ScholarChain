package scholarchain.spark.metrics

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import org.apache.spark.storage.StorageLevel
import org.apache.spark.HashPartitioner
import scholarchain.core.ids.IdOrdering
import scholarchain.core.model.{CoauthorEdge, ResearcherMetrics, TimeWindow}
import scholarchain.core.validation.Validator
import scholarchain.spark.algorithms.{
  Betweenness,
  BoundedPaths,
  ConnectedComponents,
  Convergence,
  GraphIndex,
  KCore,
  LabelPropagation,
  UndirectedEdge
}
import scholarchain.spark.analytics.{
  Bridges,
  CommunityStats,
  Grouping,
  PathEvidence,
  VertexBridge
}
import scholarchain.spark.config.{BridgeSettings, CommunitySettings, GraphAnalyticsConfig}
import scholarchain.spark.exports.{
  BridgeRow,
  CommunityEdgeRow,
  CommunityRow,
  ComponentRow,
  DistanceEstimateRow,
  EdgeMeasureExclusionRow,
  PathEvidenceRow,
  ProvRow,
  ResearcherMetricsRow,
  RowContracts,
  RowSchemas
}
import scholarchain.spark.graph.{IntegrityCode, IntegrityViolation, Producer, ProvenanceContext}
import scholarchain.spark.report.{DistributionSummary, UnexpandedTeamReport, WindowReport}
import scholarchain.spark.runtime.Bounded

/**
 * The per-researcher measures before they are assembled into one `ResearcherMetrics` record.
 *
 * `unexpanded` is the researcher's in-window works above the pair-expansion limit (if any), and
 * `inIncompleteComponent` says whether the researcher's component holds a researcher with
 * incomplete degree measures. They are the same facts the `edge-measure-exclusions` row of the
 * researcher is built from, so the completeness fields of the metric row and that row cannot
 * disagree.
 */
final case class MetricParts(
    team: TeamStats,
    distinctCoauthorCount: Long,
    weightedDegree: Double,
    component: Option[(String, Long)],
    community: Option[(String, Long)],
    coreness: Option[Int],
    bridgeScore: Option[Double],
    unexpanded: Option[UnexpandedTeams],
    inIncompleteComponent: Boolean
)

/**
 * Jobs 3 to 9 for one graph window: collaboration breadth and team size, connected components,
 * communities, bridges, k-core, bounded paths, and the sampled distance estimate.
 *
 * Why everything is per window: a window is the unit every measure is defined in. The window
 * columns are part of every output row, so no consumer can compare two windows by accident.
 *
 * Shuffle plan of this job (all keyed by researcher ID or vertex index):
 *   1. team statistics: 3 shuffles (team size, attach, fold);
 *   2. graph index: 3 shuffles once per window (distinct vertices, dictionary join, adjacency);
 *   3. components, label propagation, k-core: 1 shuffle per iteration each, against the
 *      co-partitioned adjacency list;
 *   4. bounded BFS: 1 shuffle per hop, from a bounded set of sources;
 *   5. metric assembly: 1 shuffle per joined measure (degree, component, community, coreness,
 *      bridge, unexpanded teams, incomplete-component membership), all on the same partitioner, so
 *      the joins after the first are co-partitioned;
 *   6. unexpanded teams (works above the Hadoop pair-expansion limit): 6 shuffles linear in the
 *      members of those works (see [[UnexpandedTeams.compute]]) and 4 linear in the researchers of
 *      the components they touch; never one per pair, so no team is expanded here either.
 */
object WindowAnalytics {
  val Stage = "window-analytics"

  /** Group-ID prefixes: a group ID is `<prefix>:<smallest researcher ID of the group>`. */
  val ComponentPrefix = "component"
  val CommunityPrefix = "community"

  /** The representative researcher ID inside a group ID. */
  def representativeOf(groupId: String): String = groupId.substring(groupId.indexOf(':') + 1)

  final case class Outputs(
      metrics: RDD[ResearcherMetricsRow],
      components: RDD[ComponentRow],
      communities: RDD[CommunityRow],
      communityEdges: RDD[CommunityEdgeRow],
      bridges: RDD[BridgeRow],
      paths: RDD[PathEvidenceRow],
      distances: RDD[DistanceEstimateRow],
      exclusions: RDD[EdgeMeasureExclusionRow],
      violations: RDD[IntegrityViolation],
      report: WindowReport
  )

  def empty(spark: SparkSession, window: TimeWindow, report: WindowReport): Outputs =
    Outputs(
      spark.sparkContext.emptyRDD[ResearcherMetricsRow],
      spark.sparkContext.emptyRDD[ComponentRow],
      spark.sparkContext.emptyRDD[CommunityRow],
      spark.sparkContext.emptyRDD[CommunityEdgeRow],
      spark.sparkContext.emptyRDD[BridgeRow],
      spark.sparkContext.emptyRDD[PathEvidenceRow],
      spark.sparkContext.emptyRDD[DistanceEstimateRow],
      spark.sparkContext.emptyRDD[EdgeMeasureExclusionRow],
      spark.sparkContext.emptyRDD[IntegrityViolation],
      report
    )

  def emptyReport(window: TimeWindow, bridge: String): WindowReport =
    WindowReport(
      windowStartYear = window.startYear,
      windowEndYear = window.endYear,
      researchers = 0L,
      coauthorEdges = 0L,
      coauthorEdgesExcluded = 0L,
      researchersWithEdgesButNoPublication = 0L,
      researchersWithoutMetricRow = 0L,
      publicationsInWindow = 0L,
      components = 0L,
      largestComponentSize = 0L,
      largestComponentFraction = 0.0,
      singletonResearchers = 0L,
      communities = 0L,
      largestCommunitySize = 0L,
      crossCommunityEdges = 0L,
      maxCoreness = 0,
      convergence = Vector.empty,
      pathQueries = 0L,
      pathsFound = 0L,
      pathsBeyondDepthBound = 0L,
      pathsInDifferentComponents = 0L,
      meanPathHops = 0.0,
      bfsRounds = 0,
      bfsTruncated = false,
      selectedBridgeMeasure = bridge,
      betweennessSources = 0,
      distanceEstimatedComponents = 0L,
      metricsRows = 0L,
      violations = 0L,
      distributions = Vector.empty,
      partitionCounts = Map.empty,
      unexpandedTeams = UnexpandedTeamReport.empty
    )

  def run(
      spark: SparkSession,
      window: TimeWindow,
      workResearchers: RDD[(String, String)],
      workYears: RDD[(String, Int)],
      allEdges: RDD[CoauthorEdge],
      unexpandedWorks: RDD[(String, Int)],
      cfg: GraphAnalyticsConfig,
      community: CommunitySettings,
      bridge: BridgeSettings,
      prov: ProvenanceContext
  ): Outputs = {
    val partitions = cfg.spark.graphPartitions
    val part = new HashPartitioner(partitions)
    val interval = cfg.spark.checkpointInterval
    val cap = cfg.spark.maxDriverRows
    val violations = Vector.newBuilder[RDD[IntegrityViolation]]

    val edges = allEdges
      .filter(e => e.windowStartYear == window.startYear && e.windowEndYear == window.endYear)
      .persist(StorageLevel.MEMORY_AND_DISK)
    val teamStats = TeamStats
      .compute(
        workResearchers,
        workYears,
        window,
        cfg.graph.maxRepresentativeWorkIds,
        partitions
      )
      .persist(StorageLevel.MEMORY_AND_DISK)
    // Works whose pairs the Hadoop stage did not expand (team above its pair-expansion limit):
    // counted by the team statistics above, absent from every coauthor edge below.
    val unexpanded = UnexpandedTeams.compute(
      unexpandedWorks,
      workResearchers,
      workYears,
      window,
      cfg.graph.maxRepresentativeWorkIds,
      partitions
    )
    val publications = workYears.filter { case (_, y) => window.contains(y) }.count()
    val researcherCount = teamStats.count()
    val candidateEdgeCount = edges.count()
    if (researcherCount == 0L && candidateEdgeCount == 0L) {
      empty(
        spark,
        window,
        emptyReport(window, bridge.name).copy(unexpandedTeams =
          UnexpandedTeamReport.empty.copy(works = unexpanded.inWindowWorks.count())
        )
      )
    } else {
      // ---- the window's researcher universe, and the closure of this job over it -------------
      // Every measure below is defined for a researcher with a resolved publication in the
      // window, so that set is the vertex set of the window graph and `researcher-metrics` is
      // closed over it: one metric row per vertex, or one violation row naming the vertex.
      //
      // A coauthor edge whose endpoint has no in-window publication contradicts that definition
      // (the upstream pair candidate exists, the authorship record behind it does not). Keeping
      // the endpoint as a graph vertex would make componentSize and communitySize count
      // researchers that can never have a metric row; so the endpoint and its edges are excluded
      // from the window graph and every exclusion is written, with the edge count, to
      // integrity-violations. Nothing is dropped silently and no count mixes the two populations.
      val endpointsWithoutPublication: RDD[(String, (Long, Double))] = edges
        .flatMap(e =>
          Vector(
            (e.researcherA, (1L, e.jointPublicationCount.toDouble)),
            (e.researcherB, (1L, e.jointPublicationCount.toDouble))
          )
        )
        .reduceByKey(part, (a, b) => (a._1 + b._1, a._2 + b._2))
        .subtractByKey(teamStats, part)
        .persist(StorageLevel.MEMORY_AND_DISK)
      val researchersWithoutPublication = endpointsWithoutPublication.count()
      violations +=
        endpointsWithoutPublication
          .map { case (researcherId, (edgesOfResearcher, weighted)) =>
            IntegrityViolation(
              Stage,
              IntegrityCode.EdgeWithoutPublication,
              "researcher",
              researcherId,
              s"has $edgesOfResearcher coauthor edge(s) in the window (weighted degree " +
                s"$weighted) but no resolved publication in it; the researcher gets no metric " +
                "row and its edges are excluded from the window graph, which stays closed over " +
                "the researchers with an in-window publication",
              Some(window.startYear),
              Some(window.endYear)
            )
          }
      val inWindowResearchers: RDD[(String, Unit)] = teamStats.mapValues(_ => ())
      val windowEdges: RDD[CoauthorEdge] = edges
        .map(e => (e.researcherA, e))
        .join(inWindowResearchers, part)
        .map { case (_, (e, _)) => (e.researcherB, e) }
        .join(inWindowResearchers, part)
        .map { case (_, (e, _)) => e }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val edgeCount = windowEdges.count()
      val excludedEdgeCount = candidateEdgeCount - edgeCount

      val graph = GraphIndex.build(
        teamStats.keys,
        windowEdges.map(e =>
          UndirectedEdge(e.researcherA, e.researcherB, e.jointPublicationCount)
        ),
        partitions
      )

      // ---- degree measures (C_r and W_r) ----------------------------------------------------
      val degree: RDD[(String, (Long, Double))] = windowEdges
        .flatMap(e =>
          Vector(
            (e.researcherA, (1L, e.jointPublicationCount.toDouble)),
            (e.researcherB, (1L, e.jointPublicationCount.toDouble))
          )
        )
        .reduceByKey(part, (a, b) => (a._1 + b._1, a._2 + b._2))
        .persist(StorageLevel.MEMORY_AND_DISK)

      // ---- components -----------------------------------------------------------------------
      val cc = ConnectedComponents.compute(graph, cfg.spark.componentsMaxIterations, interval)
      val componentGroups =
        Grouping.resolve(cc.labels, graph.vertexById, ComponentPrefix, partitions)
      val componentTable = componentGroups.groups.persist(StorageLevel.MEMORY_AND_DISK)
      val componentCount = componentTable.count()
      val largest = Bounded
        .topK(
          componentTable.map { case (id, (_, size)) => (-size, id) },
          1,
          cap,
          s"largest component of ${label(window)}"
        )
        .headOption
      val largestSize = largest.map(x => -x._1).getOrElse(0L)
      val largestId = largest.map(_._2).getOrElse("")
      val componentAttempts = componentTable.map { case (componentId, (representative, size)) =>
        val row = ComponentRow(
          RowSchemas.Component,
          componentId,
          representative,
          size,
          componentId == largestId,
          if (graph.numVertices == 0L) 0.0 else size.toDouble / graph.numVertices.toDouble,
          cfg.spark.metricVersion,
          ConnectedComponents.Algorithm,
          cc.convergence.iterations,
          cc.convergence.converged,
          prov.runId,
          ProvRow.of(prov.metric(Producer.Components, Vector(representative))),
          window.startYear,
          window.endYear
        )
        RowContracts.component(Stage, row)
      }
      violations += componentAttempts.flatMap(_.left.toOption)
      val componentRows = componentAttempts.flatMap(_.toOption)

      // ---- edge-derived measures this graph cannot complete ---------------------------------
      // A researcher who shares an unexpanded work with another resolved researcher (MEMBER) has
      // incomplete degree measures; every researcher of a component holding a MEMBER (COMPONENT)
      // has incomplete structural measures, because the omitted cliques could merge components,
      // move community labels, raise coreness and shorten paths. Both are written per researcher
      // to edge-measure-exclusions, so the omission is evidence, not a silent gap. Cost: linear in
      // the members of the unexpanded works and in the researchers of the affected components.
      val unexpandedByResearcher: RDD[(String, UnexpandedTeams)] =
        unexpanded.perResearcher.persist(StorageLevel.MEMORY_AND_DISK)
      val componentMembership: RDD[(String, (String, Long))] =
        componentGroups.membership.persist(StorageLevel.MEMORY_AND_DISK)
      val incompleteComponents: RDD[(String, Long)] = unexpandedByResearcher
        .filter { case (_, teams) => teams.degreeIncomplete }
        .join(componentMembership, part)
        .map { case (_, (_, (componentId, _))) => (componentId, 1L) }
        .reduceByKey(part, _ + _)
        .persist(StorageLevel.MEMORY_AND_DISK)
      // (researcher, (component, MEMBER researchers in it)) for every researcher of an
      // incomplete component: the researchers whose structural measures are incomplete. Both the
      // exclusion rows and the metric rows' completeness flags are derived from this one RDD.
      val incompleteMembers: RDD[(String, (String, Long))] = componentMembership
        .map { case (researcherId, (componentId, _)) => (componentId, researcherId) }
        .join(incompleteComponents, part)
        .map { case (componentId, (researcherId, members)) =>
          (researcherId, (componentId, members))
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val exclusionAttempts = incompleteMembers
        .leftOuterJoin(unexpandedByResearcher, part)
        .map { case (researcherId, ((componentId, members), teams)) =>
          exclusionRow(researcherId, componentId, members, teams, window, cfg, prov)
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      violations += exclusionAttempts.flatMap(_.left.toOption)
      val exclusionRows: RDD[EdgeMeasureExclusionRow] =
        exclusionAttempts.flatMap(_.toOption).persist(StorageLevel.MEMORY_AND_DISK)
      val (unexpandedWorkCount, worksWithCoauthors, resolvedPairsNotInGraph) = Bounded.foldScalar(
        unexpanded.works.map(w =>
          (1L, if (w.resolvedTeamSize >= 2L) 1L else 0L, w.resolvedPairs)
        ),
        (0L, 0L, 0L)
      )((a, b) => (a._1 + b._1, a._2 + b._2, a._3 + b._3))
      val occurrencesNotInGraph =
        Bounded.foldScalar(unexpandedByResearcher.map(_._2.coauthorOccurrences), 0L)(_ + _)
      val (exclusionRowCount, memberRowCount) = Bounded.foldScalar(
        exclusionRows.map(r => (1L, if (r.scope == EdgeMeasureExclusionRow.Member) 1L else 0L)),
        (0L, 0L)
      )((a, b) => (a._1 + b._1, a._2 + b._2))
      val unexpandedReport = UnexpandedTeamReport(
        unexpandedWorkCount,
        worksWithCoauthors,
        resolvedPairsNotInGraph,
        occurrencesNotInGraph,
        memberRowCount,
        exclusionRowCount,
        incompleteComponents.count(),
        Bounded
          .topK(
            unexpanded.inWindowWorks.map(_._2).distinct(),
            math.min(16, cap),
            cap,
            s"pair-expansion limits of ${label(window)}"
          )
          .sorted
      )

      // ---- communities ----------------------------------------------------------------------
      val lpa = LabelPropagation.compute(
        graph,
        community.maxIterations,
        interval,
        community.tieBreak == LabelPropagation.CurrentThenSmallestLabel
      )
      val communityGroups =
        Grouping.resolve(lpa.labels, graph.vertexById, CommunityPrefix, partitions)
      val communityTable = communityGroups.groups.persist(StorageLevel.MEMORY_AND_DISK)
      val communityCount = communityTable.count()
      val largestCommunity = Bounded
        .topK(
          communityTable.map { case (id, (_, size)) => (-size, id) },
          1,
          cap,
          s"largest community of ${label(window)}"
        )
        .headOption
        .map(x => -x._1)
        .getOrElse(0L)
      val structure = Bridges.communityStructure(graph, lpa.labels, partitions)
      // Every community gets a row, including a community of one isolated researcher, which has
      // no edge and therefore no entry in the edge-derived structure.
      val communityStats = communityGroups.byLabel
        .leftOuterJoin(structure.perCommunityLabel, part)
        .map { case (_, ((communityId, size), stats)) =>
          (communityId, (stats.getOrElse(CommunityStats(0L, 0L, 0L)), size))
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val crossCommunityEdges = Bounded.foldScalar(
        communityStats.map { case (_, (stats, _)) => stats.crossCommunityEdges },
        0L
      )(_ + _) / 2L
      val communityAttempts = communityStats.map { case (communityId, (stats, size)) =>
        val row = CommunityRow(
          RowSchemas.Community,
          communityId,
          representativeOf(communityId),
          size,
          stats.internalEdges,
          stats.crossCommunityEdges,
          stats.distinctNeighbourCommunities,
          community.name,
          community.version,
          community.parameters,
          lpa.convergence.iterations,
          lpa.convergence.converged,
          communityLimitations(community.tieBreak),
          cfg.spark.metricVersion,
          prov.runId,
          ProvRow.of(prov.metric(Producer.Communities, Vector(representativeOf(communityId)))),
          window.startYear,
          window.endYear
        )
        RowContracts.community(Stage, row)
      }
      violations += communityAttempts.flatMap(_.left.toOption)
      val communityRows = communityAttempts.flatMap(_.toOption)
      val communityEdgeAttempts = structure.communityPairs
        .map { case ((a, b), (pairEdges, joint)) => (a, (b, pairEdges, joint)) }
        .join(communityGroups.byLabel, part)
        .map { case (_, ((b, pairEdges, joint), (idA, _))) => (b, (idA, pairEdges, joint)) }
        .join(communityGroups.byLabel, part)
        .map { case (_, ((idA, pairEdges, joint), (idB, _))) =>
          val (first, second) = if (IdOrdering.compare(idA, idB) <= 0) (idA, idB) else (idB, idA)
          val row = CommunityEdgeRow(
            RowSchemas.CommunityEdge,
            first,
            second,
            pairEdges,
            joint,
            cfg.spark.metricVersion,
            prov.runId,
            ProvRow.of(prov.metric(Producer.Communities, Vector(first, second))),
            window.startYear,
            window.endYear
          )
          RowContracts.communityEdge(Stage, row)
        }
      violations += communityEdgeAttempts.flatMap(_.left.toOption)
      val communityEdgeRows = communityEdgeAttempts.flatMap(_.toOption)

      // ---- k-core ---------------------------------------------------------------------------
      val kcore = KCore.compute(graph, cfg.spark.kCoreMaxIterations, interval)
      val corenessByResearcher: RDD[(String, Int)] = kcore.coreness
        .join(graph.vertexById, part)
        .map { case (_, (coreness, researcherId)) => (researcherId, coreness) }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val maxCoreness =
        Bounded.foldScalar(corenessByResearcher.map(_._2), 0)(math.max)

      // ---- bridge measures ------------------------------------------------------------------
      // Both measures are defined for every researcher in the window: a researcher with no edge
      // leaving their community has a cross-community degree of 0, not a missing score, so the
      // selected measure is present on every metric row.
      val vertexBridge: RDD[(Long, VertexBridge)] = graph.vertices
        .leftOuterJoin(structure.perVertex, part)
        .mapValues { case (_, stats) => stats.getOrElse(VertexBridge(0L, 0L)) }
      val crossCommunity: RDD[(String, (VertexBridge, String))] = vertexBridge
        .join(graph.vertexById, part)
        .join(lpa.labels, part)
        .map { case (_, ((bridgeStats, researcherId), communityLabel)) =>
          (communityLabel, (bridgeStats, researcherId))
        }
        .join(communityGroups.byLabel, part)
        .map { case (_, ((bridgeStats, researcherId), (communityId, _))) =>
          (researcherId, (bridgeStats, communityId))
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val betweennessSources = Bounded
        .topK(
          graph.vertices.map { case (vid, _) => (BoundedPaths.hash(vid, bridge.seed), vid) },
          math.min(bridge.sampledSources, math.max(1, graph.numVertices.toInt)),
          cap,
          s"betweenness sources of ${label(window)}"
        )
        .map(_._2)
        .toSet
      val betweenness = Betweenness.compute(graph, betweennessSources, bridge.maxDepth, interval)
      val betweennessByResearcher: RDD[(String, Double)] = graph.vertices
        .leftOuterJoin(betweenness.scores, part)
        .mapValues { case (_, raw) => raw.getOrElse(0.0) }
        .join(graph.vertexById, part)
        .map { case (_, (raw, researcherId)) => (researcherId, raw) }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val selectedIsBetweenness = bridge.name == BridgeSettings.ApproximateBetweenness
      val bridgeAttempts = bridgeOutputs(
        crossCommunity,
        betweennessByResearcher,
        graph.numVertices,
        betweenness.sampledSources,
        betweenness.maxDepth,
        betweenness.truncated,
        bridge,
        cfg,
        prov,
        window,
        partitions
      )
      violations += bridgeAttempts.flatMap(_.left.toOption)
      val bridgeRows = bridgeAttempts.flatMap(_.toOption)
      val selectedBridgeScore: RDD[(String, Double)] =
        if (selectedIsBetweenness)
          betweennessByResearcher.mapValues(raw =>
            Betweenness.estimate(raw, graph.numVertices, betweenness.sampledSources)
          )
        else crossCommunity.mapValues { case (b, _) => b.distinctNeighbourCommunities.toDouble }

      // ---- bounded paths and distance estimate ----------------------------------------------
      val pathResult = PathEvidence.build(
        spark,
        graph,
        windowEdges,
        componentGroups,
        degree,
        window,
        cfg,
        prov,
        largestId
      )
      violations += pathResult.violations
      val distanceResult = PathEvidence.distanceEstimates(
        spark,
        graph,
        cc.labels,
        componentGroups,
        window,
        cfg,
        prov
      )
      violations += distanceResult.violations

      // ---- metric assembly ------------------------------------------------------------------
      val parts: RDD[(String, MetricParts)] = teamStats
        .leftOuterJoin(degree, part)
        .mapValues { case (team, d) =>
          MetricParts(
            team,
            d.map(_._1).getOrElse(0L),
            d.map(_._2).getOrElse(0.0),
            None,
            None,
            None,
            None,
            None,
            inIncompleteComponent = false
          )
        }
        .leftOuterJoin(componentGroups.membership, part)
        .mapValues { case (p, component) => p.copy(component = component) }
        .leftOuterJoin(communityGroups.membership, part)
        .mapValues { case (p, communityOfResearcher) =>
          p.copy(community = communityOfResearcher)
        }
        .leftOuterJoin(corenessByResearcher, part)
        .mapValues { case (p, coreness) => p.copy(coreness = coreness) }
        .leftOuterJoin(selectedBridgeScore, part)
        .mapValues { case (p, score) => p.copy(bridgeScore = score) }
        .leftOuterJoin(unexpandedByResearcher, part)
        .mapValues { case (p, teams) => p.copy(unexpanded = teams) }
        .leftOuterJoin(incompleteMembers, part)
        .mapValues { case (p, incomplete) => p.copy(inIncompleteComponent = incomplete.isDefined) }
        .persist(StorageLevel.MEMORY_AND_DISK)

      val assembled = parts
        .map { case (researcherId, p) =>
          assemble(researcherId, p, window, cfg, bridge, prov)
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      violations += assembled.flatMap(e => e.left.toOption)
      val metricRows = assembled.flatMap(_.toOption).persist(StorageLevel.MEMORY_AND_DISK)
      val metricsCount = metricRows.count()
      val singletons = metricRows.filter(_.componentSize == 1L).count()

      val distributions = Vector(
        DistributionSummary.of(
          "publicationCount",
          metricRows.map(_.publicationCount.toDouble),
          partitions
        ),
        DistributionSummary.of(
          "distinctCoauthorCount",
          metricRows.map(_.distinctCoauthorCount.toDouble),
          partitions
        ),
        DistributionSummary.of(
          "totalCoauthorOccurrences",
          metricRows.map(_.totalCoauthorOccurrences.toDouble),
          partitions
        ),
        DistributionSummary.of(
          "averageCoauthorsPerPaper",
          metricRows.map(_.averageCoauthorsPerPaper),
          partitions
        ),
        DistributionSummary.of(
          "maximumCoauthorsOnOnePaper",
          metricRows.map(_.maximumCoauthorsOnOnePaper.toDouble),
          partitions
        ),
        DistributionSummary.of("weightedDegree", metricRows.map(_.weightedDegree), partitions),
        DistributionSummary.of(
          "coreness",
          metricRows.flatMap(_.coreness.map(_.toDouble)),
          partitions
        ),
        DistributionSummary.of(
          "componentSize",
          metricRows.map(_.componentSize.toDouble),
          partitions
        ),
        DistributionSummary.of(
          "jointPublicationCount",
          windowEdges.map(_.jointPublicationCount.toDouble),
          partitions
        )
      )

      val windowViolations = spark.sparkContext.union(violations.result())
      val report = WindowReport(
        window.startYear,
        window.endYear,
        graph.numVertices,
        edgeCount,
        excludedEdgeCount,
        researchersWithoutPublication,
        researcherCount - metricsCount,
        publications,
        componentCount,
        largestSize,
        if (graph.numVertices == 0L) 0.0
        else largestSize.toDouble / graph.numVertices.toDouble,
        singletons,
        communityCount,
        largestCommunity,
        crossCommunityEdges,
        maxCoreness,
        Vector(cc.convergence, lpa.convergence, kcore.convergence) ++
          Vector(
            Convergence(
              Betweenness.Algorithm,
              betweenness.rounds,
              !betweenness.truncated,
              0L
            )
          ),
        pathResult.queries,
        pathResult.found,
        pathResult.beyondDepth,
        pathResult.differentComponent,
        pathResult.meanHops,
        pathResult.bfsRounds,
        pathResult.bfsTruncated,
        bridge.name,
        betweenness.sampledSources,
        distanceResult.estimatedComponents,
        metricsCount,
        windowViolations.count(),
        distributions,
        Map(
          "coauthorEdges" -> windowEdges.getNumPartitions,
          "adjacency" -> graph.adjacency.getNumPartitions,
          "researcherMetrics" -> metricRows.getNumPartitions,
          "components" -> componentRows.getNumPartitions,
          "communities" -> communityRows.getNumPartitions,
          "edgeMeasureExclusions" -> exclusionRows.getNumPartitions
        ),
        unexpandedReport
      )
      Outputs(
        metricRows,
        componentRows,
        communityRows,
        communityEdgeRows,
        bridgeRows,
        pathResult.rows,
        distanceResult.rows,
        exclusionRows,
        windowViolations,
        report
      )
    }
  }

  /**
   * The limitations written into every community row and into the run report.
   *
   * The tie-break is configuration (`graph.community.parameters.tieBreak`), not a property of this
   * code, so the text names the rule the run actually used instead of asserting a fixed one.
   */
  def communityLimitations(tieBreak: String): String =
    "label propagation optimizes no global objective, so the community count is not a modularity " +
      "optimum; synchronous updates can oscillate, so rounds are bounded and the round count and " +
      "convergence flag are recorded; membership depends on the configured label tie-break, " +
      s"which this run set to ${tieBreakDescription(tieBreak)}"

  /** How a configured tie-break rule is described wherever a limitation is stated. */
  def tieBreakDescription(tieBreak: String): String = tieBreak match {
    case LabelPropagation.SmallestLabel =>
      "'smallest-label' (the smallest of the labels carrying the maximum weight)"
    case LabelPropagation.CurrentThenSmallestLabel =>
      "'current-then-smallest-label' (the vertex keeps its own label when that label carries the " +
        "maximum weight, otherwise it takes the smallest of them)"
    case other => s"'$other'"
  }

  def label(w: TimeWindow): String = s"window ${w.startYear}-${w.endYear}"

  /**
   * Both bridge measures, with the selected one flagged, each row checked against its contract.
   *
   * A field that does not apply to a measure is left empty instead of zero: the exact one-hop
   * measure has no sampled source count, no depth bound and no truncation flag, and the sampled
   * betweenness measure does not count directly connected communities. A consumer reading one row
   * can therefore tell "this measure does not answer that" from "the answer is zero".
   */
  private def bridgeOutputs(
      crossCommunity: RDD[(String, (VertexBridge, String))],
      betweenness: RDD[(String, Double)],
      numVertices: Long,
      sampledSources: Int,
      maxDepth: Int,
      truncated: Boolean,
      bridge: BridgeSettings,
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext,
      window: TimeWindow,
      partitions: Int
  ): RDD[Either[IntegrityViolation, BridgeRow]] = {
    val part = new HashPartitioner(partitions)
    val crossRows = crossCommunity.map { case (researcherId, (stats, communityId)) =>
      val row = BridgeRow(
        RowSchemas.Bridge,
        researcherId,
        BridgeSettings.CrossCommunityDegree,
        Bridges.CrossCommunityDegreeVersion,
        stats.distinctNeighbourCommunities.toDouble,
        stats.crossCommunityEdges.toDouble,
        Some(stats.distinctNeighbourCommunities),
        Some(communityId),
        None,
        None,
        None,
        bridge.name == BridgeSettings.CrossCommunityDegree,
        Map("normalization" -> "none", "hops" -> "1", "exact" -> "true"),
        Bridges.CrossCommunityLimitations,
        cfg.spark.metricVersion,
        prov.runId,
        ProvRow.of(prov.metric(Producer.Bridges, Vector(researcherId))),
        window.startYear,
        window.endYear
      )
      RowContracts.bridge(Stage, row)
    }
    val betweennessRows = betweenness
      .leftOuterJoin(crossCommunity.mapValues(_._2), part)
      .map { case (researcherId, (raw, communityId)) =>
        val row = BridgeRow(
          RowSchemas.Bridge,
          researcherId,
          BridgeSettings.ApproximateBetweenness,
          Betweenness.Algorithm,
          Betweenness.estimate(raw, numVertices, sampledSources),
          raw,
          None,
          communityId,
          Some(sampledSources),
          Some(maxDepth),
          Some(truncated),
          bridge.name == BridgeSettings.ApproximateBetweenness,
          Map(
            "sampledSources" -> sampledSources.toString,
            "maxDepth" -> maxDepth.toString,
            "seed" -> bridge.seed.toString,
            "normalization" -> "raw * (vertices / sampledSources) / 2",
            "exact" -> "false"
          ),
          BetweennessLimitations,
          cfg.spark.metricVersion,
          prov.runId,
          ProvRow.of(prov.metric(Producer.Bridges, Vector(researcherId))),
          window.startYear,
          window.endYear
        )
        RowContracts.bridge(Stage, row)
      }
    crossRows.union(betweennessRows)
  }

  val BetweennessLimitations: String =
    "estimate from sampled sources (a broker between unsampled sources is undercounted); " +
      "shortest paths longer than the depth bound are truncated, undercounting brokers on long " +
      "chains; unweighted hop distances; comparable only across runs with the same sample size, " +
      "seed, depth bound and window"

  /**
   * Builds and checks the exclusion row of one researcher of an incomplete component.
   *
   * @param componentMembers
   *   the number of MEMBER researchers in the component (at least one, or there is no row)
   * @param teams
   *   the researcher's unexpanded works in the window, if any
   */
  def exclusionRow(
      researcherId: String,
      componentId: String,
      componentMembers: Long,
      teams: Option[UnexpandedTeams],
      window: TimeWindow,
      cfg: GraphAnalyticsConfig,
      prov: ProvenanceContext
  ): Either[IntegrityViolation, EdgeMeasureExclusionRow] = {
    val scope =
      if (teams.exists(_.degreeIncomplete)) EdgeMeasureExclusionRow.Member
      else EdgeMeasureExclusionRow.Component
    val workIds = teams.map(_.workIds).getOrElse(Vector.empty)
    val row = EdgeMeasureExclusionRow(
      RowSchemas.EdgeMeasureExclusion,
      researcherId,
      scope,
      EdgeMeasureExclusionRow.incompleteMeasuresOf(scope),
      teams.map(_.workCount).getOrElse(0L),
      workIds,
      teams.map(_.coauthorOccurrences).getOrElse(0L),
      teams.map(_.limit),
      componentId,
      componentMembers,
      cfg.spark.metricVersion,
      cfg.graph.policyVersion,
      EdgeMeasureExclusionRow.Limitations,
      prov.runId,
      ProvRow.of(prov.metric(Producer.Metrics, Vector(researcherId) ++ workIds)),
      window.startYear,
      window.endYear
    )
    RowContracts.edgeMeasureExclusion(Stage, row)
  }

  /** The six `researcher-metrics-v2` completeness fields of one researcher and window. */
  final case class Completeness(
      workCount: Long,
      workIds: Vector[String],
      coauthorOccurrences: Long,
      limit: Option[Int],
      degreeComplete: Boolean,
      structuralComplete: Boolean
  )

  /**
   * The completeness fields, from the same facts as the researcher's `edge-measure-exclusions` row:
   *   - an exclusion row of scope MEMBER (omitted coauthor occurrences > 0): degree and structural
   *     measures incomplete;
   *   - scope COMPONENT (no omitted occurrence, but the component holds a MEMBER): degree complete,
   *     structural incomplete;
   *   - no exclusion row: both complete. The researcher may still be the only resolved author of an
   *     unexpanded work; the count, IDs and limit then say so while both flags stay true, because
   *     no pair of resolved researchers is missing from the graph.
   * The work count, IDs and limit are the researcher's in-window unexpanded works, counted with the
   * same (work, researcher) pairs and work years as `publicationCount`, so the count never exceeds
   * it. The limit is set exactly when the count is above 0.
   */
  def completeness(p: MetricParts): Completeness = {
    val teams = p.unexpanded.filter(_.workCount > 0L)
    val occurrences = teams.map(_.coauthorOccurrences).getOrElse(0L)
    val degreeComplete = occurrences == 0L
    Completeness(
      teams.map(_.workCount).getOrElse(0L),
      teams.map(_.workIds).getOrElse(Vector.empty),
      occurrences,
      teams.map(_.limit),
      degreeComplete,
      degreeComplete && !p.inIncompleteComponent
    )
  }

  /** Builds and validates one `ResearcherMetrics` record and its export row. */
  def assemble(
      researcherId: String,
      p: MetricParts,
      window: TimeWindow,
      cfg: GraphAnalyticsConfig,
      bridge: BridgeSettings,
      prov: ProvenanceContext
  ): Either[IntegrityViolation, ResearcherMetricsRow] = {
    def fail(detail: String) =
      IntegrityViolation(
        Stage,
        IntegrityCode.OutputContractViolation,
        "researcher-metrics",
        researcherId,
        detail,
        Some(window.startYear),
        Some(window.endYear)
      )
    p.component match {
      case None => Left(fail("no component assignment for a researcher with publications"))
      case Some((componentId, componentSize)) =>
        val average =
          if (p.team.publicationCount == 0L) 0.0
          else p.team.totalCoauthorOccurrences.toDouble / p.team.publicationCount.toDouble
        val c = completeness(p)
        val metrics = ResearcherMetrics(
          ResearcherMetrics.SchemaVersion,
          researcherId,
          window.startYear,
          window.endYear,
          cfg.spark.metricVersion,
          p.team.publicationCount,
          p.distinctCoauthorCount,
          p.team.totalCoauthorOccurrences,
          average,
          p.team.maximumCoauthorsOnOnePaper,
          p.team.maximumTeamWorkIds,
          p.weightedDegree,
          componentId,
          componentSize,
          p.community.map(_._1),
          p.bridgeScore.map(_ => bridge.name),
          p.bridgeScore,
          p.coreness,
          c.workCount,
          c.workIds,
          c.coauthorOccurrences,
          c.limit,
          c.degreeComplete,
          c.structuralComplete,
          prov.metric(Producer.Metrics, Vector(researcherId) ++ c.workIds)
        )
        val issues = Validator.validate(metrics)
        if (issues.nonEmpty)
          Left(fail(issues.map(v => s"${v.path}=${v.code}").distinct.sorted.mkString(",")))
        else
          Right(
            ResearcherMetricsRow.of(metrics, p.community.map(_._2), cfg.graph.policyVersion)
          )
    }
  }
}
