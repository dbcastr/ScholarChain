package scholarchain.rag.workflow

import scholarchain.core.ids.{IdOrdering, MetricRecordId}
import scholarchain.core.model.{
  CollaborationMetric, Provenance, QueryOperation, ResearcherMetrics, StageIssue, TimeWindow
}
import scholarchain.storage.common.StorageError
import scholarchain.storage.loaders.{MetricKeys, MetricsReader, StoredResearcherMetrics}
import scholarchain.storage.neptune.{CoauthorHit, EdgeEvidence, GraphReader, WorkVertex}

/** A deterministic fact with the pointer and provenance of the store record it came from. */
final case class SourcedFact(fact: Fact, sourceUri: String, provenance: Provenance)

final case class GraphFindings(facts: Vector[SourcedFact], issues: Vector[StageIssue]) {
  def ++(o: GraphFindings): GraphFindings = GraphFindings(facts ++ o.facts, issues ++ o.issues)
}

object GraphFindings {
  val empty: GraphFindings = GraphFindings(Vector.empty, Vector.empty)
}

/**
 * The shared, bounded read helpers of the graph stages. Every read goes through storage's
 * [[GraphReader]] (parameterized, read-only openCypher templates with validated IDs, LIMIT and
 * timeout) or [[MetricsReader]] (DynamoDB point reads and stored exact rankings). Nothing here
 * accepts query text. Neptune results carry no provenance, so their facts take the graph run's
 * dataset snapshots from the [[GraphBinding]] and name the template that produced them.
 */
final class GraphAccess(graph: GraphReader, metrics: MetricsReader, cfg: WorkflowConfig) {
  private val b = cfg.binding

  def show(w: TimeWindow): String = s"${w.startYear}-${w.endYear}"

  def issue(stage: String, e: StorageError, what: String): StageIssue =
    Issues.of(stage, e.code, s"$what: ${e.message}")

  def metricVersion: String = b.metricVersion

  /** The graph run this access is bound to. */
  def graphRunId: String = b.graphRunId

  def neptuneProvenance(template: String, records: Vector[String], fact: Fact): Provenance =
    derivedProvenance(s"neptune.$template", template, records, fact)

  def derivedProvenance(
      producer: String,
      version: String,
      records: Vector[String],
      fact: Fact
  ): Provenance =
    Provenance.canonical(
      b.sources,
      records,
      b.graphRunId,
      producer,
      version,
      Some(scholarchain.core.ids.ContentHash.ofText(Facts.render(fact)))
    )

  def metricUri(m: ResearcherMetrics): String =
    s"dynamodb:researcher-metric-cache/${MetricKeys.metricPk(m.researcherId)}/" +
      MetricKeys.metricSk(
        TimeWindow(m.windowStartYear, m.windowEndYear),
        m.metricVersion,
        b.graphRunId
      )

  /**
   * The stored metric record of one researcher and window, with its community size
   * (`MetricsReader.metricsWithCommunitySize`). It must belong to the bound graph run and graph
   * policy, and its stored metricRecordId must be the record's own; otherwise the read is CORRUPT.
   */
  def metricRecord(
      id: String,
      w: TimeWindow
  ): Either[StorageError, Option[StoredResearcherMetrics]] =
    metrics.metricsWithCommunitySize(id, w, b.metricVersion, b.graphRunId).flatMap {
      case Some(s) if s.metrics.provenance.runId != b.graphRunId =>
        Left(StorageError.Corrupt("metric record from another graph run"))
      case Some(s) if s.graphPolicyVersion != b.graphPolicyVersion =>
        Left(StorageError.Corrupt("metric record of another graph policy"))
      case Some(s) if !s.metrics.metricRecordId.toOption.contains(s.metricRecordId) =>
        Left(StorageError.Corrupt("stored metricRecordId differs from the record"))
      case other => Right(other)
    }

  /**
   * The Work vertices of `ids` (storage's works-by-ids-v1 through `GraphReader.works`): at most
   * `plan.graphLimit` distinct IDs per request, so the request is never refused for size.
   */
  def works(ids: Vector[String], limit: Int): Either[StorageError, Vector[WorkVertex]] =
    graph.works(ids, limit)

  def ranking(
      w: TimeWindow,
      metric: CollaborationMetric,
      k: Int
  ): Either[StorageError, Vector[scholarchain.storage.loaders.RankedResearcher]] =
    metrics.topK(b.graphRunId, w, b.metricVersion, metric, k)

  def coauthors(id: String, w: TimeWindow, limit: Int): Either[StorageError, Vector[CoauthorHit]] =
    graph.directCoauthors(id, w, b.graphPolicyVersion, limit)

  def edge(edgeId: String): Either[StorageError, Option[EdgeEvidence]] =
    graph.coauthorEdgeEvidence(edgeId, cfg.settings.maxWorksPerEdge)

  def displayName(id: String): Option[String] =
    graph.researcher(id).toOption.flatten.flatMap(_.get("displayName")).flatMap(_.strOpt)
      .filter(_.trim.nonEmpty)

  def paths(a: String, z: String, w: TimeWindow, depth: Int) =
    graph.paths(a, z, w, b.graphPolicyVersion, depth, cfg.settings.maxPaths)

  def metricFact(
      s: StoredResearcherMetrics,
      ranks: Vector[(CollaborationMetric, Int)]
  ): SourcedFact =
    SourcedFact(
      MetricFact.of(s.metrics, s.communitySize, ranks),
      metricUri(s.metrics),
      s.metrics.provenance
    )

  /** A publication fact for one of the maximum-team works of `researchers`. */
  def maximumTeamWorkFact(w: WorkVertex, researchers: Vector[String]): SourcedFact = {
    val pf = PublicationFact(
      PublicationFact.Kind,
      w.workId,
      w.properties.get("title").filter(_.trim.nonEmpty),
      w.properties.get("year").flatMap(_.toIntOption),
      Vector.empty,
      IdOrdering.canonicalSet(researchers)
    )
    SourcedFact(
      pf,
      s"neptune:works-by-ids-v1/${w.workId}",
      neptuneProvenance("works-by-ids-v1", Vector(w.workId), pf)
    )
  }

  /** An edge fact, a publication fact per work, from the edge-by-ID template. */
  def edgeFacts(
      e: EdgeEvidence,
      hit: Option[CoauthorHit],
      names: Vector[NamedId]
  ): Vector[SourcedFact] = {
    val ef = EdgeFact(
      EdgeFact.Kind,
      e.edgeId,
      e.researcherA,
      e.researcherB,
      e.window,
      b.graphPolicyVersion,
      e.jointPublicationCount,
      hit.map(_.firstCollaborationYear),
      hit.map(_.lastCollaborationYear),
      e.representativeWorkIds,
      names.filter(n => n.id == e.researcherA || n.id == e.researcherB).sortBy(_.id)(IdOrdering)
    )
    val edgeFact = SourcedFact(
      ef,
      e.evidenceRef,
      neptuneProvenance("coauthor-edge-by-id-v1", Vector(e.edgeId), ef)
    )
    val pubs = e.works.map { case (workId, props) =>
      val pf = PublicationFact(
        PublicationFact.Kind,
        workId,
        props.get("title").filter(_.trim.nonEmpty),
        props.get("year").flatMap(_.toIntOption),
        Vector(e.edgeId),
        Vector.empty
      )
      SourcedFact(pf, e.evidenceRef, neptuneProvenance("works-by-ids-v1", Vector(workId), pf))
    }
    edgeFact +: pubs
  }

  /** An edge fact from a direct-coauthors row only (no work lookup). */
  def hitFact(
      researcherId: String,
      hit: CoauthorHit,
      w: TimeWindow,
      names: Vector[NamedId]
  ): SourcedFact = {
    val (a, z) =
      if (IdOrdering.compare(researcherId, hit.coauthorId) < 0) (researcherId, hit.coauthorId)
      else (hit.coauthorId, researcherId)
    val ef = EdgeFact(
      EdgeFact.Kind,
      hit.edgeId,
      a,
      z,
      w,
      b.graphPolicyVersion,
      hit.jointPublicationCount,
      Some(hit.firstCollaborationYear),
      Some(hit.lastCollaborationYear),
      Vector.empty,
      names.filter(n => n.id == a || n.id == z).sortBy(_.id)(IdOrdering)
    )
    SourcedFact(
      ef,
      hit.evidenceRef,
      neptuneProvenance("direct-coauthors-v1", Vector(hit.edgeId), ef)
    )
  }
}

/**
 * CollaborationMetricsAgent (`collaboration-metrics-v1`): exact Spark-computed values only.
 *   - For each resolved researcher and window (the plan window, plus the configured windows of a
 *     TEMPORAL_COMPARISON): the stored metric record (publication count, distinct coauthors, total
 *     occurrences, average and maximum team size, weighted degree, component, community, bridge
 *     score, coreness) with its metric version and graph run ID.
 *   - For a ranking (RESEARCHER_RANKING, BRIDGE_RANKING, MAXIMUM_TEAM_SIZE without a named
 *     researcher): the stored exact top-k of the plan's metric (value descending, ID ascending,
 *     ties visible), each rank backed by the ranked researcher's full metric record, whose value
 *     must equal the ranked value. BRIDGE_RANKING also reads the distinct-coauthor ranking so that
 *     direct degree and bridge importance can be told apart.
 *   - Every metric record carries its community size (`metricsWithCommunitySize`).
 *   - For MAXIMUM_TEAM_SIZE (unless the question asks for the average team size): the works of the
 *     largest team (`maximumTeamWorkIds` of the plan-window records), with titles and years, from
 *     one `GraphReader.works` request of at most `plan.graphLimit` distinct work IDs, at most
 *     `ragRuntime.maxWorksPerEdge` per researcher; IDs left out by these bounds and works missing
 *     from the graph are issues.
 * A missing record (no publications in the window, or a window without stored metrics) is an issue,
 * never a zero.
 */
final class CollaborationMetricsAgent(access: GraphAccess, cfg: WorkflowConfig) {
  val Stage = "collaboration-metrics-v1"

  def run(pq: PlannedQuery, resolved: Vector[String]): GraphFindings = {
    val plan = pq.plan
    val w = plan.window.get
    val windows = (w +: pq.comparisonWindows).distinct
    val ops = plan.operations.toSet
    val issues = Vector.newBuilder[StageIssue]
    val rankingOps = Set[QueryOperation](
      QueryOperation.ResearcherRanking,
      QueryOperation.BridgeRanking,
      QueryOperation.MaximumTeamSize
    )
    val rankingMetrics: Vector[CollaborationMetric] =
      if (!ops.exists(rankingOps.contains)) Vector.empty
      else
        plan.rankingMetric.toVector ++
          (if (ops.contains(QueryOperation.BridgeRanking))
             Vector(CollaborationMetric.DistinctCoauthorCount)
           else Vector.empty)
    // (researcherId, window) -> ranks held
    val ranks = scala.collection.mutable.LinkedHashMap.empty[(String, TimeWindow), Vector[
      (CollaborationMetric, Int, Double)
    ]]
    val rankWindows = if (ops.contains(QueryOperation.TemporalComparison)) windows else Vector(w)
    for {
      metric <- rankingMetrics.distinct
      rw <- rankWindows
    } access.ranking(rw, metric, pq.rankingSize) match {
      case Left(e) => issues += access.issue(Stage, e, s"ranking ${metric.wire} ${access.show(rw)}")
      case Right(Vector()) =>
        issues += Issues.of(
          Stage,
          "NO_RANKING",
          s"no stored ${metric.wire} ranking for window ${access.show(rw)}"
        )
      case Right(rs) =>
        rs.foreach { r =>
          val k = (r.researcherId, rw)
          ranks.update(k, ranks.getOrElse(k, Vector.empty) :+ ((metric, r.rank, r.value)))
        }
    }
    val wanted =
      (ranks.keys.toVector ++ (for { id <- resolved; x <- windows } yield (id, x))).distinct
    val facts = wanted.flatMap { case (id, x) =>
      access.metricRecord(id, x) match {
        case Left(e) => issues += access.issue(Stage, e, s"metrics of $id ${access.show(x)}"); None
        case Right(None) =>
          issues += Issues.of(
            Stage,
            "NO_METRIC_RECORD",
            s"no metric record for $id in window ${access.show(x)} (metric version " +
              s"${access.metricVersion})"
          )
          None
        case Right(Some(m)) =>
          val held = ranks.getOrElse((id, x), Vector.empty)
          val bad = held.filter { case (metric, _, v) =>
            !MetricKeys.value(m.metrics, metric).exists(mv =>
              math.abs(mv - v) <= 1e-9 * math.max(1.0, math.abs(v))
            )
          }
          val recordOk = m.metrics.metricRecordId.toOption.exists(MetricRecordId.isValid)
          if (bad.nonEmpty || !recordOk) {
            issues += Issues.of(
              Stage,
              "RANKING_RECORD_MISMATCH",
              s"stored ranking value differs from the metric record of $id"
            )
            None
          } else Some(access.metricFact(m, held.map { case (metric, r, _) => (metric, r) }))
      }
    }
    val teamWorks =
      if (
        ops.contains(QueryOperation.MaximumTeamSize) &&
        !plan.rankingMetric.contains(CollaborationMetric.AverageCoauthorsPerPaper)
      ) maximumTeamWorks(
        facts.map(_.fact).collect { case m: MetricFact if m.window == w => m },
        resolved,
        plan.graphLimit
      )
      else GraphFindings.empty
    GraphFindings(facts, issues.result()) ++ teamWorks
  }

  /**
   * The largest-team works of `records` (bounded, one works-by-ids-v1 request). The question's
   * resolved researchers come first, then ranked ones in rank order, so a bound never drops a named
   * researcher's works in favour of a ranked one's.
   */
  private def maximumTeamWorks(
      records: Vector[MetricFact],
      resolved: Vector[String],
      limit: Int
  ): GraphFindings = {
    val perResearcher = cfg.settings.maxWorksPerEdge
    val ordered = records.sortBy(m =>
      (
        if (resolved.contains(m.researcherId)) 0 else 1,
        m.ranks.map(_.rank).minOption.getOrElse(Int.MaxValue)
      )
    )
    val wanted = ordered.flatMap(m =>
      m.maximumTeamWorkIds.take(perResearcher).map(_ -> m.researcherId)
    )
    val ids = wanted.map(_._1).distinct
    val kept = IdOrdering.canonicalSet(ids.take(limit))
    val issues = Vector.newBuilder[StageIssue]
    val cut = records.count(_.maximumTeamWorkIds.size > perResearcher) + (ids.size - kept.size)
    if (cut > 0)
      issues += Issues.of(
        Stage,
        "MAX_TEAM_WORKS_LIMITED",
        s"largest-team works limited to $perResearcher per researcher and $limit in total"
      )
    if (kept.isEmpty) GraphFindings(Vector.empty, issues.result())
    else
      access.works(kept, limit) match {
        case Left(e) =>
          issues += access.issue(Stage, e, "largest-team works")
          GraphFindings(Vector.empty, issues.result())
        case Right(found) =>
          val missing = kept.filterNot(id => found.exists(_.workId == id))
          if (missing.nonEmpty)
            issues += Issues.of(
              Stage,
              "WORK_MISSING",
              s"${missing.size} largest-team works are not in the graph: ${missing.take(5).mkString(", ")}"
            )
          val facts = found.map(wv =>
            access.maximumTeamWorkFact(wv, wanted.filter(_._1 == wv.workId).map(_._2).distinct)
          )
          GraphFindings(facts, issues.result())
      }
  }
}

/**
 * PathFinderAgent (`path-finder-v1`): bounded parameterized Neptune templates only.
 *   - DIRECT_COAUTHORS: the `direct-coauthors-v1` template per resolved researcher (plan window and
 *     graph policy, LIMIT `plan.graphLimit`), then, for the strongest `maxEdgeEvidenceFetches`
 *     edges, the edge-by-ID and works-by-IDs templates (joint publication count = edge weight,
 *     representative works with titles and years) and the coauthor's display name.
 *   - SHORTEST_PATH: the depth-specific `paths-depth-<d>-v1` template (d = `plan.maxPathDepth`, at
 *     most `maxPaths` results, server timeout `neptune.queryTimeoutMs`) between the first two
 *     resolved researchers; only paths of the minimum hop count are kept, and every hop is backed
 *     by its edge fact (weight, works, years, provenance). No path within the depth bound is an
 *     issue, and the endpoints' metric records (components) are added so that "not connected" can
 *     be stated from evidence. A template timeout or expansion budget overrun is an issue.
 */
final class PathFinderAgent(access: GraphAccess, cfg: WorkflowConfig) {
  val Stage = "path-finder-v1"

  private def names(ids: Vector[String]): Vector[NamedId] =
    ids.distinct.take(cfg.settings.maxEdgeEvidenceFetches + 2).flatMap(id =>
      access.displayName(id).map(NamedId(id, _))
    )

  def run(pq: PlannedQuery, resolved: Vector[String]): GraphFindings = {
    val plan = pq.plan
    val w = plan.window.get
    val ops = plan.operations.toSet
    val direct =
      if (ops.contains(QueryOperation.DirectCoauthors))
        resolved.map(directOf(_, w, plan.graphLimit))
      else Vector.empty
    val path =
      if (ops.contains(QueryOperation.ShortestPath) && resolved.size >= 2)
        Vector(shortest(resolved(0), resolved(1), w, plan.maxPathDepth))
      else if (ops.contains(QueryOperation.ShortestPath))
        Vector(GraphFindings(
          Vector.empty,
          Vector(Issues.of(
            Stage,
            "NEEDS_TWO_RESEARCHERS",
            "a shortest path needs two resolved researchers"
          ))
        ))
      else Vector.empty
    (direct ++ path).foldLeft(GraphFindings.empty)(_ ++ _)
  }

  private def directOf(id: String, w: TimeWindow, limit: Int): GraphFindings =
    access.coauthors(id, w, limit) match {
      case Left(e) =>
        GraphFindings(Vector.empty, Vector(access.issue(Stage, e, s"coauthors of $id")))
      case Right(Vector()) =>
        GraphFindings(
          Vector.empty,
          Vector(Issues.of(
            Stage,
            "NO_COAUTHORS",
            s"no coauthor edges for $id in window ${access.show(w)}"
          ))
        )
      case Right(hits) =>
        val detailed = hits.take(cfg.settings.maxEdgeEvidenceFetches)
        val ns = names(id +: detailed.map(_.coauthorId))
        val issues = Vector.newBuilder[StageIssue]
        val details = detailed.flatMap { h =>
          access.edge(h.edgeId) match {
            case Right(Some(e)) => access.edgeFacts(e, Some(h), ns)
            case Right(None) =>
              issues += Issues.of(Stage, "EDGE_MISSING", s"edge ${h.edgeId} not found by ID")
              Vector(access.hitFact(id, h, w, ns))
            case Left(err) =>
              issues += access.issue(Stage, err, s"edge ${h.edgeId}")
              Vector(access.hitFact(id, h, w, ns))
          }
        }
        val rest = hits.drop(detailed.size).map(h => access.hitFact(id, h, w, ns))
        if (hits.size >= limit)
          issues += Issues.of(
            Stage,
            "COAUTHOR_LIMIT_REACHED",
            s"coauthor list of $id limited to $limit"
          )
        GraphFindings(details ++ rest, issues.result())
    }

  private def shortest(a: String, z: String, w: TimeWindow, depth: Int): GraphFindings =
    access.paths(a, z, w, depth) match {
      case Left(e) =>
        val endpoints = endpointsMetrics(a, z, w)
        GraphFindings(
          endpoints.facts,
          access.issue(Stage, e, s"path search $a -> $z (depth $depth)") +: endpoints.issues
        )
      case Right(Vector()) =>
        val endpoints = endpointsMetrics(a, z, w)
        GraphFindings(
          endpoints.facts,
          Issues.of(
            Stage,
            "NO_PATH_WITHIN_DEPTH",
            s"no coauthorship path of at most $depth hops between $a and $z in window " +
              access.show(w)
          ) +: endpoints.issues
        )
      case Right(found) =>
        val minHops = found.map(_.hops).min
        val kept = found.filter(_.hops == minHops)
        val ns = names(kept.flatMap(_.researcherPath))
        val issues = Vector.newBuilder[StageIssue]
        val edgeIds = kept.flatMap(_.edgeIds).distinct
        val edgeFacts =
          edgeIds.take(math.max(cfg.settings.maxEdgeEvidenceFetches, minHops)).flatMap {
            id =>
              access.edge(id) match {
                case Right(Some(e)) => access.edgeFacts(e, None, ns)
                case Right(None) =>
                  issues += Issues.of(Stage, "EDGE_MISSING", s"path edge $id not found by ID");
                  Vector.empty
                case Left(err) => issues += access.issue(Stage, err, s"path edge $id"); Vector.empty
              }
          }
        val backed = edgeFacts.collect { case SourcedFact(e: EdgeFact, _, _) => e.edgeId }.toSet
        val pathFacts = kept.filter(_.edgeIds.forall(backed.contains)).map { p =>
          val draft = PathFact(
            PathFact.Kind,
            "",
            w,
            cfg.binding.graphPolicyVersion,
            p.researcherPath,
            p.edgeIds,
            p.hops,
            depth,
            ns.filter(n => p.researcherPath.contains(n.id)).sortBy(_.id)(IdOrdering)
          )
          val pf = draft.copy(pathRef =
            PathFact.ref(w, cfg.binding.graphPolicyVersion, p.researcherPath, p.edgeIds)
          )
          SourcedFact(
            pf,
            s"neptune:paths-depth-$depth-v1",
            access.neptuneProvenance(s"paths-depth-$depth-v1", p.edgeIds, pf)
          )
        }
        if (pathFacts.size < kept.size)
          issues += Issues.of(
            Stage,
            "PATH_HOP_UNBACKED",
            "a path whose hop edges could not all be read was dropped"
          )
        GraphFindings(pathFacts ++ edgeFacts, issues.result())
    }

  private def endpointsMetrics(a: String, z: String, w: TimeWindow): GraphFindings = {
    val issues = Vector.newBuilder[StageIssue]
    val facts = Vector(a, z).flatMap { id =>
      access.metricRecord(id, w) match {
        case Right(Some(m)) => Some(access.metricFact(m, Vector.empty))
        case Right(None) => None
        case Left(e) => issues += access.issue(Stage, e, s"metrics of $id"); None
      }
    }
    GraphFindings(facts, issues.result())
  }
}

/**
 * CommunityAnalystAgent (`community-analyst-v1`). For COMMUNITY_COMPARISON, COMPONENT_LOOKUP and
 * BRIDGE_RANKING it reports, per researcher (the resolved ones, or the top of the bridge ranking):
 * the community from its metric record, and a community view derived from stored records only: its
 * direct coauthors (direct-coauthors template, plan window) and each examined coauthor's community
 * (their metric records), giving same-community and cross-community coauthors and the neighbouring
 * communities with counts.
 *   - Budget: each researcher's view examines at most `maxEdgeEvidenceFetches` coauthors (its own
 *     budget, recorded in the view), so a later researcher is never starved by an earlier one. The
 *     number of researchers is bounded by the plan (`maxResearcherNames`, or the ranking size).
 *   - Partial views: a coauthor whose community is unknown (no metric record, no community, or a
 *     failed read) is listed as unclassified, never silently dropped; a view with unclassified or
 *     unexamined coauthors, a full coauthor page, or an unknown own community is `partial`, and its
 *     counts are verified as partial (COMMUNITY_VIEW_PARTIAL).
 *   - Read errors keep their real issue code (for example CORRUPT for a record of another graph
 *     run); only an absent record is NO_METRIC_RECORD.
 * The community sizes (the researcher's own and each neighbouring community's) come from the stored
 * metric records (`metricsWithCommunitySize`). The metric records keep bridge score (structural
 * brokerage) next to distinct coauthor count and weighted degree (direct degree), so the two are
 * never conflated. Community-level records (a community's full member list and its cross-community
 * edge counts) have no storage reader in this phase: neighbouring communities are only those seen
 * through the examined direct coauthors, and every answer that uses community views carries the gap
 * as missing evidence (COMMUNITY_RECORDS_UNAVAILABLE), never filled in.
 */
final class CommunityAnalystAgent(access: GraphAccess, cfg: WorkflowConfig) {
  val Stage = "community-analyst-v1"

  def run(
      pq: PlannedQuery,
      resolved: Vector[String],
      metricFacts: Vector[MetricFact]
  ): GraphFindings = {
    val plan = pq.plan
    val w = plan.window.get
    val ops = plan.operations.toSet
    val wanted =
      ops.contains(QueryOperation.CommunityComparison) || ops.contains(QueryOperation.BridgeRanking)
    if (!wanted) GraphFindings.empty
    else {
      val subjects =
        if (resolved.nonEmpty) resolved
        else
          metricFacts
            .filter(m => m.window == w && m.rankOf(CollaborationMetric.BridgeScore).isDefined)
            .sortBy(_.rankOf(CollaborationMetric.BridgeScore).get)
            .map(_.researcherId)
            .take(pq.rankingSize)
      val budget = cfg.settings.maxEdgeEvidenceFetches
      val issues = Vector.newBuilder[StageIssue]
      val facts = subjects.flatMap { id =>
        val known = metricFacts.find(m => m.researcherId == id && m.window == w)
        val fetched: Option[SourcedFact] =
          if (known.isDefined) None
          else
            access.metricRecord(id, w) match {
              case Right(Some(m)) => Some(access.metricFact(m, Vector.empty))
              case Right(None) =>
                issues += Issues.of(
                  Stage,
                  "NO_METRIC_RECORD",
                  s"no metric record (community) for $id in ${access.show(w)}"
                )
                None
              case Left(e) =>
                issues += access.issue(Stage, e, s"metrics of $id"); None
            }
        val own = known.orElse(fetched.map(_.fact).collect { case m: MetricFact => m })
        access.coauthors(id, w, plan.graphLimit) match {
          case Left(e) => issues += access.issue(Stage, e, s"coauthors of $id"); fetched.toVector
          case Right(hits) =>
            val examined = hits.take(math.max(0, budget))
            val communities: Vector[(String, Option[(String, Option[Long])])] = examined.map { h =>
              access.metricRecord(h.coauthorId, w) match {
                case Right(Some(m)) =>
                  h.coauthorId -> m.metrics.communityId.map(_ -> m.communitySize)
                case Right(None) => h.coauthorId -> None
                case Left(e) =>
                  issues += access.issue(Stage, e, s"metrics of ${h.coauthorId}")
                  h.coauthorId -> None
              }
            }
            val mine = own.flatMap(_.communityId)
            val classified = if (mine.isEmpty) Vector.empty
            else communities.collect {
              case (c, Some((x, size))) => (c, x, size)
            }
            val same = classified.collect { case (c, x, _) if mine.contains(x) => c }
            val cross = classified.collect { case (c, x, _) if !mine.contains(x) => c }
            val unclassified =
              communities.map(_._1).filterNot(c => same.contains(c) || cross.contains(c))
            val neighbours = classified
              .collect { case (_, x, size) if !mine.contains(x) => x -> size }
              .groupBy(_._1).toVector
              .map { case (k, v) => CommunityCount(k, v.size, v.flatMap(_._2).headOption) }
              .sortBy(c => (-c.coauthors, c.communityId))(Ordering.Tuple2(Ordering.Int, IdOrdering))
            val truncated = hits.size >= plan.graphLimit || examined.size < hits.size
            val partial = truncated || unclassified.nonEmpty || mine.isEmpty
            val view = CommunityViewFact(
              CommunityViewFact.Kind,
              id,
              w,
              mine,
              own.flatMap(_.communitySize),
              hits.size,
              budget,
              examined.size,
              same.sorted(IdOrdering),
              cross.sorted(IdOrdering),
              unclassified.sorted(IdOrdering),
              neighbours,
              truncated,
              partial
            )
            if (partial)
              issues += Issues.of(
                Stage,
                "COMMUNITY_VIEW_PARTIAL",
                s"the community view of $id covers ${same.size + cross.size} of ${hits.size} " +
                  s"coauthors read (budget $budget, ${unclassified.size} unclassified" +
                  (if (hits.size >= plan.graphLimit)
                     s", coauthor list limited to ${plan.graphLimit}"
                   else "") + (if (mine.isEmpty) ", own community unknown" else "") + ")"
              )
            val records = (id +: communities.map(_._1)).flatMap(x =>
              scholarchain.core.ids.MetricRecordId.of(
                x,
                w.startYear,
                w.endYear,
                cfg.binding.metricVersion
              )
                .toOption
            )
            fetched.toVector :+
              SourcedFact(
                view,
                s"dynamodb:researcher-metric-cache/${MetricKeys.metricPk(id)}",
                access.derivedProvenance("rag.community-analyst", Stage, records, view)
              )
        }
      }
      issues += Issues.of(
        Stage,
        CommunityAnalystAgent.RecordsUnavailable,
        "community-level records (full member lists and cross-community edge counts) are not " +
          "available in this phase; neighbouring communities are only those of the examined " +
          "direct coauthors"
      )
      GraphFindings(facts, issues.result())
    }
  }
}

object CommunityAnalystAgent {
  val RecordsUnavailable = "COMMUNITY_RECORDS_UNAVAILABLE"
}
