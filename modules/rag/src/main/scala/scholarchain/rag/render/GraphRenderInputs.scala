package scholarchain.rag.render

import scholarchain.core.ids.{CoauthorEdgeId, IdOrdering, ResearcherId, TopicId, WorkId}
import scholarchain.core.model.{
  CoauthorEdge, GraphEdge, GraphEdgeType, GraphNode, GraphNodeType, TimeWindow
}
import scholarchain.storage.rows.{MetricsRow, SemanticSummary}

/**
 * The decoded Spark load-export records rag renders from (storage's `openLoadExport` and
 * `SparkExportRows` decoders produce them): graph nodes (researcher display names, work titles and
 * years, venue, institution and topic names), graph edges (AUTHORED, AFFILIATED_WITH, HAS_TOPIC,
 * PUBLISHED_IN), coauthor edges, researcher-metrics rows (window, community assignment, metric
 * version), and Spark's collaboration-path summaries (which name the path's coauthor edges).
 */
final case class GraphRecords(
    nodes: Vector[GraphNode],
    edges: Vector[GraphEdge],
    coauthorEdges: Vector[CoauthorEdge],
    metrics: Vector[MetricsRow],
    pathSummaries: Vector[SemanticSummary]
)

/** Render inputs assembled from one graph run, plus records that could not be used and why. */
final case class AssembledInputs(inputs: Vector[RenderInput], problems: Vector[(String, String)]) {
  def count(p: RenderInput => Boolean): Int = inputs.count(p)
}

/**
 * Assembles render inputs from graph records, deterministically (every selection has a total order,
 * ties broken by ID under the core IdOrdering). Metric values are used only to choose which
 * examples to name (for example the coauthors with the most joint works, the members with the
 * highest weighted degree); they are never passed to a template, so no rendering states them.
 *
 *   - Researcher profiles: one per researcher-metrics row (researcher, window); works in the
 *     window; the most frequent topics of those works plus the researcher's own HAS_TOPIC topics;
 *     affiliations; coauthors in the window by joint works.
 *   - Community profiles: one per (window, community) of the metrics rows; members by weighted
 *     degree; topics and institutions by frequency among members; works with most member authors.
 *   - Collaboration paths: one per Spark collaboration-path summary whose coauthor edges exist and
 *     form one simple path in the summary's window (paths that were not found are skipped).
 *   - Representative-paper summaries: one per work node.
 *   - Topic and institution summaries: one per topic and institution node.
 */
object GraphRenderInputs {

  def assemble(r: GraphRecords): AssembledInputs = {
    val problems = Vector.newBuilder[(String, String)]
    val nodes = r.nodes.map(n => n.nodeId -> n).toMap
    def nodesOf(t: GraphNodeType) = r.nodes.filter(_.nodeType == t).sortBy(_.nodeId)(IdOrdering)
    def prop(id: String, key: String): Option[String] =
      nodes.get(id).flatMap(_.properties.get(key)).filter(_.trim.nonEmpty)
    def nodeProv(id: String): RenderProvenance =
      nodes.get(id) match {
        case Some(n) => RenderProvenance(n.provenance.sources, Vector(id))
        case None => RenderProvenance(Vector.empty, Vector(id))
      }
    def edgesOf(t: GraphEdgeType) = r.edges.filter(_.edgeType == t)
    def group(pairs: Vector[(String, String)]): Map[String, Vector[String]] =
      pairs.groupBy(_._1).map { case (k, v) => k -> IdOrdering.canonicalSet(v.map(_._2)) }
    def topBy(counts: Vector[String], n: Int): Vector[String] =
      counts.groupBy(identity).toVector
        .map { case (k, v) => (k, v.size) }
        .sortBy { case (k, c) => (-c, k) }(Ordering.Tuple2(Ordering.Int, IdOrdering))
        .take(n)
        .map(_._1)

    val authored = edgesOf(GraphEdgeType.Authored).filter(e => ResearcherId.isValid(e.fromId))
    val researcherWorks = group(authored.map(e => e.fromId -> e.toId))
    val workAuthors = group(authored.map(e => e.toId -> e.fromId))
    val affiliations = group(
      edgesOf(GraphEdgeType.AffiliatedWith).filter(e => ResearcherId.isValid(e.fromId))
        .map(e => e.fromId -> e.toId)
    )
    val institutionMembers = affiliations.toVector
      .flatMap { case (rid, is) => is.map(_ -> rid) }
      .groupBy(_._1)
      .map { case (k, v) => k -> IdOrdering.canonicalSet(v.map(_._2)) }
    val hasTopic = edgesOf(GraphEdgeType.HasTopic)
    val workTopics =
      group(hasTopic.filter(e => WorkId.isValid(e.fromId)).map(e => e.fromId -> e.toId))
    val researcherTopics =
      group(hasTopic.filter(e => ResearcherId.isValid(e.fromId)).map(e => e.fromId -> e.toId))
    val topicWorks = workTopics.toVector
      .flatMap { case (w, ts) => ts.map(_ -> w) }
      .groupBy(_._1)
      .map { case (k, v) => k -> IdOrdering.canonicalSet(v.map(_._2)) }
    val venueOf = edgesOf(GraphEdgeType.PublishedIn).map(e => e.fromId -> e.toId).toMap

    def year(workId: String): Option[Int] = prop(workId, "year").flatMap(_.toIntOption)
    def workRef(id: String): Option[WorkRef] =
      prop(id, "title").map { t =>
        val venue = venueOf.get(id).orElse(prop(id, "venueId")).flatMap(v => prop(v, "name"))
        WorkRef(id, t, year(id), venue)
      }
    def named(id: String, key: String): NamedRef = NamedRef(id, prop(id, key).getOrElse(id))
    def researcher(id: String): NamedRef = named(id, "displayName")
    def topic(id: String): NamedRef = named(id, "name")
    def institution(id: String): NamedRef = named(id, "name")
    def worksIn(rid: String, w: TimeWindow): Vector[String] =
      researcherWorks.getOrElse(rid, Vector.empty).filter(id => year(id).exists(w.contains))
    def recentFirst(ids: Vector[String]): Vector[String] =
      ids.sortBy(id => (-year(id).getOrElse(0), id))(Ordering.Tuple2(Ordering.Int, IdOrdering))

    val inputs = Vector.newBuilder[RenderInput]

    // Coauthors of each (researcher, window start, window end) with the joint work count, indexed
    // once: the same pairs as filtering every coauthor edge per metrics row (a self-pair counts
    // once), without the rows x edges scan that does not finish at tens of thousands of works.
    val coauthorsOf: Map[(String, Int, Int), Vector[(String, Long)]] =
      r.coauthorEdges
        .flatMap { e =>
          val a = (e.researcherA, e.windowStartYear, e.windowEndYear) ->
            (e.researcherB, e.jointPublicationCount)
          val b = (e.researcherB, e.windowStartYear, e.windowEndYear) ->
            (e.researcherA, e.jointPublicationCount)
          if (e.researcherA == e.researcherB) Vector(a) else Vector(a, b)
        }
        .groupBy(_._1)
        .map { case (k, v) => k -> v.map(_._2) }

    // ---- researcher profiles -----------------------------------------------------------------
    val metrics = r.metrics.sortBy(m =>
      (m.metrics.researcherId, m.metrics.windowStartYear, m.metrics.windowEndYear)
    )(Ordering.Tuple3(IdOrdering, Ordering.Int, Ordering.Int))
    metrics.foreach { row =>
      val m = row.metrics
      val w = TimeWindow(m.windowStartYear, m.windowEndYear)
      val works = worksIn(m.researcherId, w)
      val topics = topBy(
        works.flatMap(workTopics.getOrElse(_, Vector.empty)) ++
          researcherTopics.getOrElse(m.researcherId, Vector.empty),
        Templates.MaxTopics
      )
      val coauthors = coauthorsOf
        .getOrElse((m.researcherId, w.startYear, w.endYear), Vector.empty)
        .sortBy { case (id, joint) => (-joint, id) }(Ordering.Tuple2(Ordering.Long, IdOrdering))
        .take(Templates.MaxCoauthors)
        .map(c => researcher(c._1))
      val metricRecord = m.metricRecordId.toOption.toVector
      inputs += ResearcherProfileInput(
        m.researcherId,
        prop(m.researcherId, "displayName"),
        w,
        m.metricVersion,
        m.communityId,
        topics.map(topic),
        affiliations.getOrElse(m.researcherId, Vector.empty).map(institution),
        recentFirst(works).take(Templates.MaxWorks).flatMap(workRef),
        coauthors,
        RenderProvenance.merge(
          Vector(
            nodeProv(m.researcherId),
            RenderProvenance(m.provenance.sources, metricRecord)
          )
        )
      )
    }

    // ---- community profiles ------------------------------------------------------------------
    metrics
      .flatMap(row =>
        row.metrics.communityId.map(c =>
          ((row.metrics.windowStartYear, row.metrics.windowEndYear, c), row)
        )
      )
      .groupBy(_._1)
      .toVector
      .sortBy { case ((s, e, c), _) => (c, s, e) }(Ordering.Tuple3(
        IdOrdering,
        Ordering.Int,
        Ordering.Int
      ))
      .foreach { case ((s, e, communityId), rows) =>
        val w = TimeWindow(s, e)
        val ms = rows.map(_._2.metrics)
        val members = ms
          .sortBy(m => (-m.weightedDegree, m.researcherId))(Ordering.Tuple2(
            Ordering.Double.TotalOrdering,
            IdOrdering
          ))
          .take(Templates.MaxMembers)
        val memberWorks = ms.flatMap(m => worksIn(m.researcherId, w))
        val topWorks = memberWorks
          .groupBy(identity)
          .toVector
          .map { case (id, v) => (id, v.size) }
          .sortBy { case (id, n) => (-n, -year(id).getOrElse(0), id) }(
            Ordering.Tuple3(Ordering.Int, Ordering.Int, IdOrdering)
          )
          .take(Templates.MaxWorks)
          .flatMap(x => workRef(x._1))
        inputs += CommunityProfileInput(
          communityId,
          w,
          ms.map(_.metricVersion).min(IdOrdering),
          members.map(m => researcher(m.researcherId)),
          topBy(
            memberWorks.distinct.flatMap(workTopics.getOrElse(_, Vector.empty)),
            Templates.MaxTopics
          ).map(topic),
          topBy(
            ms.flatMap(m => affiliations.getOrElse(m.researcherId, Vector.empty)),
            Templates.MaxInstitutions
          )
            .map(institution),
          topWorks,
          RenderProvenance.merge(
            members.map(m =>
              RenderProvenance(m.provenance.sources, m.metricRecordId.toOption.toVector)
            )
          )
        )
      }

    // ---- collaboration paths -----------------------------------------------------------------
    val edgeById = r.coauthorEdges.map(e => e.edgeId -> e).toMap
    r.pathSummaries
      .filter(_.documentType == "collaboration-path")
      .sortBy(_.entityId)(IdOrdering)
      .foreach { s =>
        val edgeIds = s.evidenceRefs.filter(CoauthorEdgeId.isValid)
        val edges = edgeIds.flatMap(edgeById.get)
        if (edgeIds.isEmpty) () // a path that was not found has nothing to render
        else if (edges.size != edgeIds.size)
          problems += s.entityId -> "path edges missing from the coauthor edges"
        else if (
          !s.window.exists(w =>
            edges.forall(e => e.windowStartYear == w.startYear && e.windowEndYear == w.endYear)
          )
        )
          problems += s.entityId -> "path edges are outside the summary window"
        else
          chain(edges) match {
            case Left(why) => problems += s.entityId -> why
            case Right(order) =>
              val hops = order.zip(order.tail).map { case (a, b) =>
                val e = edges.find(x => Set(x.researcherA, x.researcherB) == Set(a, b)).get
                PathHop(e.edgeId, e.representativeWorkIds.headOption.flatMap(workRef))
              }
              inputs += CollaborationPathInput(
                s.entityId,
                s.window.get,
                s.metricVersion,
                order.map(researcher),
                hops,
                RenderProvenance.merge(
                  edges.map(e => RenderProvenance(e.provenance.sources, Vector(e.edgeId))) :+
                    RenderProvenance(s.provenance.sources, Vector(s.entityId))
                )
              )
          }
      }

    // ---- representative-paper, topic and institution summaries -------------------------------
    nodesOf(GraphNodeType.Work).foreach { n =>
      workRef(n.nodeId) match {
        case None => problems += n.nodeId -> "work node has no title"
        case Some(w) =>
          inputs += WorkSummaryInput(
            w,
            workAuthors.getOrElse(n.nodeId, Vector.empty).map(researcher),
            workTopics.getOrElse(n.nodeId, Vector.empty).filter(TopicId.isValid).map(topic),
            nodeProv(n.nodeId)
          )
      }
    }
    nodesOf(GraphNodeType.Topic).foreach { n =>
      val works = topicWorks.getOrElse(n.nodeId, Vector.empty)
      val researchers =
        topBy(works.flatMap(workAuthors.getOrElse(_, Vector.empty)), Templates.MaxResearchers)
      inputs += TopicSummaryInput(
        topic(n.nodeId),
        recentFirst(works).take(Templates.MaxWorks).flatMap(workRef),
        researchers.map(researcher),
        topBy(
          researchers.flatMap(affiliations.getOrElse(_, Vector.empty)),
          Templates.MaxInstitutions
        ).map(institution),
        nodeProv(n.nodeId)
      )
    }
    nodesOf(GraphNodeType.Institution).foreach { n =>
      val members = institutionMembers.getOrElse(n.nodeId, Vector.empty)
      val chosen = members
        .sortBy(id => (-researcherWorks.getOrElse(id, Vector.empty).size, id))(Ordering.Tuple2(
          Ordering.Int,
          IdOrdering
        ))
        .take(Templates.MaxResearchers)
      val works = members.flatMap(researcherWorks.getOrElse(_, Vector.empty)).distinct
      inputs += InstitutionSummaryInput(
        institution(n.nodeId),
        prop(n.nodeId, "countryCode"),
        topBy(works.flatMap(workTopics.getOrElse(_, Vector.empty)), Templates.MaxTopics).map(topic),
        chosen.map(researcher),
        recentFirst(works).take(Templates.MaxWorks).flatMap(workRef),
        nodeProv(n.nodeId)
      )
    }

    AssembledInputs(inputs.result(), problems.result())
  }

  /**
   * Orders the endpoints of a set of coauthor edges into one simple path, starting from the
   * endpoint that is smaller under IdOrdering (coauthorship is undirected).
   */
  def chain(edges: Vector[CoauthorEdge]): Either[String, Vector[String]] = {
    val adj = edges
      .flatMap(e => Vector(e.researcherA -> e.researcherB, e.researcherB -> e.researcherA))
      .groupBy(_._1)
      .map { case (k, v) => k -> v.map(_._2).distinct }
    val ends = adj.collect { case (k, v) if v.size == 1 => k }.toVector.sorted(IdOrdering)
    if (adj.size != edges.size + 1 || ends.size != 2 || adj.values.exists(_.size > 2))
      Left("path edges do not form one simple path")
    else {
      val order = Iterator
        .iterate((Option.empty[String], ends.head)) { case (prev, cur) =>
          (Some(cur), adj(cur).filterNot(prev.contains).headOption.getOrElse(cur))
        }
        .map(_._2)
        .take(adj.size)
        .toVector
      if (order.distinct.size == adj.size) Right(order)
      else Left("path edges do not form one simple path")
    }
  }
}
