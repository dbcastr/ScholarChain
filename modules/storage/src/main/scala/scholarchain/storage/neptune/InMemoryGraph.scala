package scholarchain.storage.neptune

import scholarchain.core.ids.IdOrdering
import scholarchain.storage.common.StorageError

/**
 * An in-memory property graph that executes the [[CypherTemplates]] with their openCypher
 * semantics, built from the CSV files of a [[NeptuneLoadPlan]]. Loading the plan's own files is
 * deliberate: a query test then proves the round trip Spark row -> CSV -> graph -> typed result.
 *
 * The fake checks that each request's text is exactly the template registered for its ID, and it
 * enforces a work budget on path expansion, failing with TIMEOUT instead of running unbounded.
 */
final class InMemoryGraph private (
    val vertices: Map[String, (String, Map[String, ujson.Value])],
    val relationships: Map[String, (String, String, String, Map[String, ujson.Value])],
    maxExpansions: Int
) extends CypherExecutor {

  private val adjacency: Map[String, Vector[String]] =
    relationships.toVector
      .filter(_._2._3 == "COAUTHORED_WITH")
      .flatMap { case (id, (s, e, _, _)) => Vector(s -> id, e -> id) }
      .groupBy(_._1)
      .map { case (k, v) => k -> v.map(_._2).sorted(IdOrdering) }

  /** Every relationship incident to a vertex, of any type (for the neighbor templates). */
  private val incident: Map[String, Vector[String]] =
    relationships.toVector
      .flatMap { case (id, (s, e, _, _)) =>
        if (s == e) Vector(s -> id) else Vector(s -> id, e -> id)
      }
      .groupBy(_._1)
      .map { case (k, v) => k -> v.map(_._2).sorted(IdOrdering) }

  private def templateFor(id: String): Option[String] = id match {
    case "researcher-by-id-v1" => Some(CypherTemplates.ResearcherById)
    case "direct-coauthors-v1" => Some(CypherTemplates.DirectCoauthors)
    case "coauthor-edge-by-id-v1" => Some(CypherTemplates.CoauthorEdgeById)
    case "works-by-ids-v1" => Some(CypherTemplates.WorksByIds)
    case "node-by-id-v1" => Some(CypherTemplates.NodeById)
    case "neighbors-page-v1" => Some(CypherTemplates.NeighborsPage)
    case "neighbors-page-window-v1" => Some(CypherTemplates.NeighborsPageInWindow)
    case p if p.startsWith("paths-depth-") =>
      p.stripPrefix("paths-depth-").stripSuffix("-v1").toIntOption.filter(d =>
        d >= 1 && d <= CypherTemplates.PathsByDepth.size
      ).map(d => CypherTemplates.PathsByDepth(d - 1))
    case _ => None
  }

  def run(request: CypherRequest): Either[StorageError, Vector[ujson.Obj]] =
    templateFor(request.templateId) match {
      case None => Left(StorageError.Invalid(s"unknown template ${request.templateId}"))
      case Some(t) if t != request.text =>
        Left(StorageError.Invalid(s"text of ${request.templateId} is not its template"))
      case Some(_) =>
        val p = request.parameters.value
        val limit = p("limit").num.toInt
        request.templateId match {
          case "researcher-by-id-v1" =>
            Right(vertices.get(p("researcherId").str).filter(_._1 == "Researcher").toVector.map {
              case (_, props) =>
                ujson.Obj("id" -> p("researcherId").str, "props" -> ujson.Obj.from(props))
            }.take(limit))
          case "direct-coauthors-v1" => Right(direct(p, limit))
          case "coauthor-edge-by-id-v1" =>
            Right(relationships.get(p("edgeId").str).filter(_._3 ==
              "COAUTHORED_WITH").toVector.map { case (s, e, _, props) =>
              ujson.Obj(
                "edgeId" -> p("edgeId").str,
                "researcherA" -> s,
                "researcherB" -> e,
                "jointPublicationCount" -> props("jointPublicationCount"),
                "windowStartYear" -> props("windowStartYear"),
                "windowEndYear" -> props("windowEndYear"),
                "representativeWorkIds" -> props("representativeWorkIds"),
                "evidenceRef" -> props("evidenceRef")
              )
            }.take(limit))
          case "works-by-ids-v1" =>
            val ids = p("workIds").arr.toVector.map(_.str).toSet
            Right(
              vertices.toVector
                .collect {
                  case (id, ("Work", props)) if ids.contains(id) =>
                    ujson.Obj("workId" -> id, "props" -> ujson.Obj.from(props))
                }
                .sortBy(_("workId").str)(IdOrdering)
                .take(limit)
            )
          case "node-by-id-v1" =>
            val id = p("nodeId").str
            Right(vertices.get(id).toVector.map { case (label, props) =>
              ujson.Obj(
                "id" -> id,
                "labels" -> ujson.Arr(ujson.Str(label)),
                "props" -> ujson.Obj.from(props)
              )
            }.take(limit))
          case "neighbors-page-v1" => Right(neighbors(p, windowed = false, limit))
          case "neighbors-page-window-v1" => Right(neighbors(p, windowed = true, limit))
          case other => paths(p, other.stripPrefix("paths-depth-").stripSuffix("-v1").toInt, limit)
        }
    }

  /**
   * The neighbor templates with their openCypher semantics: undirected match over the requested
   * types and policy, the window filter on the windowed type only, the keyset predicate, ordering
   * by (neighbor ID, edge ID) under IdOrdering, and LIMIT.
   */
  private def neighbors(
      p: collection.Map[String, ujson.Value],
      windowed: Boolean,
      limit: Int
  ): Vector[ujson.Obj] = {
    val n = p("nodeId").str
    val types = p("edgeTypes").arr.map(_.str).toSet
    val afterN = p("afterNeighborId").str
    val afterE = p("afterEdgeId").str
    val keyOrder = Ordering.Tuple2(IdOrdering, IdOrdering)
    incident
      .getOrElse(n, Vector.empty)
      .flatMap { eid =>
        val (s, e, t, props) = relationships(eid)
        val m = if (s == n) e else s
        val windowOk = !windowed || t != p("windowedEdgeType").str ||
          (props.get("windowStartYear").contains(p("windowStartYear")) &&
            props.get("windowEndYear").contains(p("windowEndYear")))
        val afterKey =
          IdOrdering.compare(m, afterN) > 0 || (m == afterN && IdOrdering.compare(eid, afterE) > 0)
        if (
          types.contains(t) && props.get("policyVersion").contains(p("policyVersion")) &&
          windowOk && afterKey
        ) Some((m, eid, t, props))
        else None
      }
      .sortBy { case (m, eid, _, _) => (m, eid) }(keyOrder)
      .take(limit)
      .map { case (m, eid, t, props) =>
        val (label, nodeProps) = vertices(m)
        ujson.Obj(
          "neighborId" -> m,
          "neighborLabels" -> ujson.Arr(ujson.Str(label)),
          "edgeId" -> eid,
          "edgeType" -> t,
          "edgeProps" -> ujson.Obj.from(props),
          "neighborProps" -> ujson.Obj.from(nodeProps)
        )
      }
  }

  private def matchesWindow(
      props: Map[String, ujson.Value],
      p: collection.Map[String, ujson.Value]
  ): Boolean =
    props.get("windowStartYear").contains(p("windowStartYear")) &&
      props.get("windowEndYear").contains(p("windowEndYear")) &&
      props.get("policyVersion").contains(p("policyVersion"))

  private def direct(p: collection.Map[String, ujson.Value], limit: Int): Vector[ujson.Obj] = {
    val r = p("researcherId").str
    adjacency
      .getOrElse(r, Vector.empty)
      .map(id => id -> relationships(id))
      .filter { case (_, (_, _, _, props)) => matchesWindow(props, p) }
      .map { case (id, (s, e, _, props)) =>
        ujson.Obj(
          "coauthorId" -> (if (s == r) e else s),
          "edgeId" -> id,
          "jointPublicationCount" -> props("jointPublicationCount"),
          "firstCollaborationYear" -> props("firstCollaborationYear"),
          "lastCollaborationYear" -> props("lastCollaborationYear"),
          "evidenceRef" -> props("evidenceRef")
        )
      }
      .sortBy(o => (-o("jointPublicationCount").num, o("coauthorId").str))(Ordering.Tuple2(
        Ordering.Double.TotalOrdering,
        IdOrdering
      ))
      .take(limit)
  }

  private def paths(
      p: collection.Map[String, ujson.Value],
      depth: Int,
      limit: Int
  ): Either[StorageError, Vector[ujson.Obj]] = {
    val source = p("sourceId").str
    val target = p("targetId").str
    var expansions = 0
    val found = Vector.newBuilder[(Vector[String], Vector[String])]
    // Breadth-first over simple paths so results come out shortest first.
    var frontier = Vector((Vector(source), Vector.empty[String]))
    var d = 0
    var budgetExceeded = false
    while (d < depth && frontier.nonEmpty && !budgetExceeded) {
      val next = Vector.newBuilder[(Vector[String], Vector[String])]
      frontier.foreach { case (nodes, edges) =>
        adjacency.getOrElse(nodes.last, Vector.empty).foreach { eid =>
          val (s, e, _, props) = relationships(eid)
          if (matchesWindow(props, p)) {
            val other = if (s == nodes.last) e else s
            if (!nodes.contains(other)) {
              expansions += 1
              if (expansions > maxExpansions) budgetExceeded = true
              val path = (nodes :+ other, edges :+ eid)
              if (other == target) found += path else next += path
            }
          }
        }
      }
      frontier = next.result()
      d += 1
    }
    if (budgetExceeded) Left(StorageError.Timeout(s"path expansion exceeded $maxExpansions steps"))
    else
      Right(
        found
          .result()
          .sortBy { case (nodes, edges) => (nodes.size, edges.mkString(",")) }(Ordering.Tuple2(
            Ordering.Int,
            IdOrdering
          ))
          .take(limit)
          .map { case (nodes, edges) =>
            ujson.Obj(
              "researcherPath" -> ujson.Arr.from(nodes.map(ujson.Str(_))),
              "edgeIds" -> ujson.Arr.from(edges.map(ujson.Str(_))),
              "hops" -> edges.size
            )
          }
      )
  }
}

object InMemoryGraph {

  private def typed(header: String, raw: String): Option[(String, ujson.Value)] = {
    val colon = header.lastIndexOf(':')
    val (name, t) = (header.substring(0, colon), header.substring(colon + 1))
    if (raw.isEmpty) None
    else
      Some(name ->
        (t match {
          case "Int" | "Long" | "Double" => ujson.Num(raw.toDouble)
          case "Bool" => ujson.Bool(raw == "true")
          case _ => ujson.Str(raw)
        }))
  }

  /** Builds the graph from a plan's CSV files (vertex files first, as the loader does). */
  def fromPlan(plan: NeptuneLoadPlan, maxExpansions: Int): InMemoryGraph = {
    val vs = plan.nodeFiles.flatMap { f =>
      val rows = OpenCypherCsv.parse(f.content)
      val header = rows.head
      rows.tail.map { r =>
        r(0) -> (r(1), header.indices.drop(2).flatMap(i => typed(header(i), r(i))).toMap)
      }
    }.toMap
    val rs = plan.relationshipFiles.flatMap { f =>
      val rows = OpenCypherCsv.parse(f.content)
      val header = rows.head
      rows.tail.map { r =>
        r(0) ->
          (r(1), r(2), r(3), header.indices.drop(4).flatMap(i => typed(header(i), r(i))).toMap)
      }
    }.toMap
    val dangling = rs.values.flatMap { case (s, e, _, _) => Vector(s, e) }.filterNot(vs.contains)
    require(dangling.isEmpty, s"relationship endpoints missing: ${dangling.take(5).mkString(",")}")
    new InMemoryGraph(vs, rs, maxExpansions)
  }
}
