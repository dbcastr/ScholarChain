package scholarchain.storage.neptune

import java.nio.charset.StandardCharsets
import java.util.Base64

import scholarchain.core.config.{NeptuneConfig, RetrievalConfig}
import scholarchain.core.ids.{
  AuthorMentionId,
  CoauthorEdgeId,
  GraphEdgeId,
  IdOrdering,
  InstitutionId,
  ResearcherId,
  TopicId,
  VenueId,
  VersionLabel,
  WorkId
}
import scholarchain.core.model.{GraphEdgeType, GraphNodeType, TimeWindow}
import scholarchain.storage.common.StorageError

/**
 * One openCypher request: a constant template text, its parameters as JSON, and a time budget.
 * Instances are created only by [[CypherTemplates]]; caller values travel exclusively in
 * `parameters` and never reach `text`.
 */
final case class CypherRequest private[neptune] (
    templateId: String,
    text: String,
    parameters: ujson.Obj,
    timeoutMs: Int
) {

  /** The JSON an adapter posts to the openCypher endpoint (`query` plus `parameters`). */
  def httpBody: String =
    ujson.write(ujson.Obj("query" -> text, "parameters" -> ujson.write(parameters)))
}

/** Upper bounds of every runtime graph query, from configuration and hard caps. */
final case class GraphQueryBounds private (maxLimit: Int, maxDepth: Int, timeoutMs: Int)

object GraphQueryBounds {

  /** Hard caps independent of configuration. */
  val HardMaxLimit = 1000
  val HardMaxDepth = 6

  def from(retrieval: RetrievalConfig, neptune: NeptuneConfig): GraphQueryBounds =
    GraphQueryBounds(
      math.min(retrieval.graphLimit, HardMaxLimit),
      math.min(retrieval.maxPathDepth, HardMaxDepth),
      neptune.queryTimeoutMs
    )

  def of(maxLimit: Int, maxDepth: Int, timeoutMs: Int): Either[String, GraphQueryBounds] =
    if (maxLimit < 1 || maxLimit > HardMaxLimit) Left(s"maxLimit must be within 1..$HardMaxLimit")
    else if (maxDepth < 1 || maxDepth > HardMaxDepth)
      Left(s"maxDepth must be within 1..$HardMaxDepth")
    else if (timeoutMs < 1) Left("timeoutMs must be >= 1")
    else Right(GraphQueryBounds(maxLimit, maxDepth, timeoutMs))
}

/**
 * The closed set of runtime openCypher templates. Every template is read-only (MATCH ... RETURN),
 * filters by stable IDs through `id(...)`, and ends in `LIMIT $limit`. Variable-length path depth
 * cannot be a Cypher parameter, so there is one constant path template per depth 1..HardMaxDepth,
 * selected by a validated integer; no caller text is ever spliced into a template.
 */
object CypherTemplates {

  val ResearcherById: String =
    "MATCH (r:Researcher) WHERE id(r) = $researcherId " +
      "RETURN id(r) AS id, properties(r) AS props LIMIT $limit"

  val DirectCoauthors: String =
    "MATCH (r:Researcher)-[e:COAUTHORED_WITH]-(c:Researcher) " +
      "WHERE id(r) = $researcherId AND e.windowStartYear = $windowStartYear " +
      "AND e.windowEndYear = $windowEndYear AND e.policyVersion = $policyVersion " +
      "RETURN id(c) AS coauthorId, id(e) AS edgeId, e.jointPublicationCount AS jointPublicationCount, " +
      "e.firstCollaborationYear AS firstCollaborationYear, e.lastCollaborationYear AS lastCollaborationYear, " +
      "e.evidenceRef AS evidenceRef " +
      "ORDER BY jointPublicationCount DESC, coauthorId ASC LIMIT $limit"

  val CoauthorEdgeById: String =
    "MATCH (a:Researcher)-[e:COAUTHORED_WITH]->(b:Researcher) WHERE id(e) = $edgeId " +
      "RETURN id(e) AS edgeId, id(a) AS researcherA, id(b) AS researcherB, " +
      "e.jointPublicationCount AS jointPublicationCount, e.windowStartYear AS windowStartYear, " +
      "e.windowEndYear AS windowEndYear, e.representativeWorkIds AS representativeWorkIds, " +
      "e.evidenceRef AS evidenceRef LIMIT $limit"

  val WorksByIds: String =
    "MATCH (w:Work) WHERE id(w) IN $workIds " +
      "RETURN id(w) AS workId, properties(w) AS props ORDER BY workId ASC LIMIT $limit"

  private val PathHead = "MATCH p = (a:Researcher)-[:COAUTHORED_WITH"
  private val PathTail =
    "]-(b:Researcher) WHERE id(a) = $sourceId AND id(b) = $targetId " +
      "AND all(e IN relationships(p) WHERE e.windowStartYear = $windowStartYear " +
      "AND e.windowEndYear = $windowEndYear AND e.policyVersion = $policyVersion) " +
      "RETURN [n IN nodes(p) | id(n)] AS researcherPath, [e IN relationships(p) | id(e)] AS edgeIds, " +
      "length(p) AS hops ORDER BY hops ASC LIMIT $limit"

  /** Path templates for depth 1..HardMaxDepth, index = depth - 1. */
  val PathsByDepth: Vector[String] =
    Vector("*1..1", "*1..2", "*1..3", "*1..4", "*1..5", "*1..6").map(range =>
      PathHead + range + PathTail
    )

  /** One vertex of any loaded label by its stable ID ([[GraphReader.node]]). */
  val NodeById: String =
    "MATCH (n) WHERE id(n) = $nodeId " +
      "RETURN id(n) AS id, labels(n) AS labels, properties(n) AS props LIMIT $limit"

  private val NeighborsHead =
    "MATCH (n)-[e]-(m) WHERE id(n) = $nodeId AND type(e) IN $edgeTypes " +
      "AND e.policyVersion = $policyVersion "
  private val NeighborsKeyset =
    "AND (id(m) > $afterNeighborId OR (id(m) = $afterNeighborId AND id(e) > $afterEdgeId)) " +
      "RETURN id(m) AS neighborId, labels(m) AS neighborLabels, id(e) AS edgeId, " +
      "type(e) AS edgeType, properties(e) AS edgeProps, properties(m) AS neighborProps " +
      "ORDER BY neighborId ASC, edgeId ASC LIMIT $limit"

  /**
   * One keyset page of the direct (1-hop) neighbors of a vertex over the requested relationship
   * types, in either direction, ordered by (neighbor ID, edge ID); `$afterNeighborId` /
   * `$afterEdgeId` are the last key of the previous page (empty strings for the first page, which
   * every non-empty ID follows).
   */
  val NeighborsPage: String = NeighborsHead + NeighborsKeyset

  /**
   * [[NeighborsPage]] restricted to one time window for the window-scoped relationship type
   * (`$windowedEdgeType`, COAUTHORED_WITH); relationships of other types are not windowed.
   */
  val NeighborsPageInWindow: String =
    NeighborsHead +
      "AND (type(e) <> $windowedEdgeType OR (e.windowStartYear = $windowStartYear " +
      "AND e.windowEndYear = $windowEndYear)) " + NeighborsKeyset

  /** Every template text, for the read-only audit test. */
  def all: Vector[String] = Vector(
    ResearcherById,
    DirectCoauthors,
    CoauthorEdgeById,
    WorksByIds,
    NodeById,
    NeighborsPage,
    NeighborsPageInWindow
  ) ++ PathsByDepth
}

/**
 * What the Neptune bulk load actually puts into the graph, which is all the runtime graph
 * exploration may address. The loader ([[NeptuneLoadPlanner]], [[OpenCypherCsv]]) writes the
 * vertices of the Spark `graph-nodes` export and the relationships of the `graph-edges` export plus
 * COAUTHORED_WITH from `coauthor-edges` ([[CoauthorSource]]). The Spark canonical graph
 * (`CanonicalGraph`, `CoauthorGraph`) emits exactly these:
 *   - vertex labels Researcher, AuthorMention, Work, Venue, Institution, Topic;
 *   - relationship types COAUTHORED_WITH (Researcher-Researcher, undirected, window-scoped:
 *     `windowStartYear`, `windowEndYear`), AUTHORED (Researcher|AuthorMention -> Work), RESOLVES_TO
 *     (AuthorMention -> Researcher), PUBLISHED_IN (Work -> Venue), AFFILIATED_WITH
 *     (Researcher|AuthorMention -> Institution), HAS_TOPIC (Work|Researcher -> Topic).
 * Every loaded relationship carries `policyVersion` (the graph policy). The `core` enums also name
 * TextChunk, DatasetSnapshot, DERIVED_FROM and SUPPORTED_BY, which nothing loads; they are refused.
 */
object LoadedGraphSchema {
  import GraphEdgeType.*
  import GraphNodeType.*

  val NodeLabels: Vector[GraphNodeType] =
    Vector(Researcher, AuthorMention, Work, Venue, Institution, Topic)

  val EdgeTypes: Vector[GraphEdgeType] =
    Vector(CoauthoredWith, Authored, ResolvesTo, PublishedIn, AffiliatedWith, HasTopic)

  /** The only window-scoped relationship type. */
  val WindowedEdgeType: GraphEdgeType = CoauthoredWith

  /**
   * Largest neighborhood depth served. Depth 1 only: a multi-hop expansion has to materialize and
   * sort every path before `LIMIT` and keyset paging can apply, and its size is the product of the
   * degrees along the way (a Venue or Topic has as many 1-hop neighbors as it has works), which no
   * existing bound (`retrieval.graphLimit` caps the returned rows, not the expansion;
   * `neptune.queryTimeoutMs` only aborts it) keeps safe. Multi-hop questions use the bounded path
   * templates ([[GraphReader.paths]]).
   */
  val MaxNeighborDepth = 1

  private def idValid(label: GraphNodeType, id: String): Boolean = label match {
    case Researcher => ResearcherId.isValid(id)
    case AuthorMention => AuthorMentionId.isValid(id)
    case Work => WorkId.isValid(id)
    case Venue => VenueId.isValid(id)
    case Institution => InstitutionId.isValid(id)
    case Topic => TopicId.isValid(id)
    case _ => false
  }

  /** The loaded labels whose stable-ID grammar `id` satisfies (empty: not a loaded vertex ID). */
  def labelsOf(id: String): Vector[GraphNodeType] =
    if (id == null) Vector.empty else NodeLabels.filter(l => idValid(l, id))

  /**
   * Relationship IDs: `edge-<hex>`, and for COAUTHORED_WITH also window-scoped `coauthor-<hex>`.
   */
  def edgeIdValid(t: GraphEdgeType, id: String): Boolean =
    GraphEdgeId.isValid(id) || (t == CoauthoredWith && CoauthorEdgeId.isValid(id))

  def anyEdgeIdValid(id: String): Boolean = GraphEdgeId.isValid(id) || CoauthorEdgeId.isValid(id)

  /**
   * Direction of a loaded relationship seen from the queried vertex, from its type and the
   * neighbor's label: the loaded endpoint label sets of each directed type are disjoint, so the
   * neighbor's label decides. None when the label cannot be an endpoint of the type.
   */
  def direction(t: GraphEdgeType, neighborLabel: GraphNodeType): Option[EdgeDirection] =
    if (t.undirected)
      Option.when(t == CoauthoredWith && neighborLabel == Researcher)(EdgeDirection.Undirected)
    else
      NeptuneLoadPlanner.endpointLabels(t).flatMap { case (from, to) =>
        if (to.contains(neighborLabel.wire)) Some(EdgeDirection.Out)
        else if (from.contains(neighborLabel.wire)) Some(EdgeDirection.In)
        else None
      }
}

/** Direction of a relationship relative to the queried vertex. */
sealed abstract class EdgeDirection(val wire: String) extends Product with Serializable
object EdgeDirection {
  case object Out extends EdgeDirection("OUT")
  case object In extends EdgeDirection("IN")
  case object Undirected extends EdgeDirection("UNDIRECTED")
  val values: Vector[EdgeDirection] = Vector(Out, In, Undirected)
}

/**
 * Keyset position in a neighbor listing: the (neighbor ID, edge ID) of the last item of a page.
 * Opaque on the wire ([[encode]]: `nk1.` + unpadded base64url of `neighborId TAB edgeId`) and
 * validated on the way back ([[NeighborKey.decode]]): canonical encoding only, a loaded-vertex ID
 * and a relationship ID, at most [[NeighborKey.MaxEncodedLength]] characters. It carries no request
 * parameters; a caller that must bind a cursor to its request (node, edge types, window, page size)
 * wraps the key in its own cursor.
 */
final case class NeighborKey private (neighborId: String, edgeId: String) {
  def encode: String =
    NeighborKey.Prefix + Base64.getUrlEncoder.withoutPadding.encodeToString(
      (neighborId + NeighborKey.Separator + edgeId).getBytes(StandardCharsets.UTF_8)
    )
}

object NeighborKey {
  val Prefix = "nk1."
  val MaxEncodedLength = 2048
  private val Separator = "\t"

  def of(neighborId: String, edgeId: String): Either[String, NeighborKey] =
    if (LoadedGraphSchema.labelsOf(neighborId).isEmpty) Left("neighbor key: malformed vertex ID")
    else if (!LoadedGraphSchema.anyEdgeIdValid(edgeId)) Left("neighbor key: malformed edge ID")
    else Right(NeighborKey(neighborId, edgeId))

  def decode(s: String): Either[String, NeighborKey] =
    if (s == null || !s.startsWith(Prefix) || s.length > MaxEncodedLength)
      Left("neighbor key: not a key")
    else {
      val decoded =
        try
          Right(
            new String(
              Base64.getUrlDecoder.decode(s.substring(Prefix.length)),
              StandardCharsets.UTF_8
            )
          )
        catch { case _: IllegalArgumentException => Left("neighbor key: not base64url") }
      decoded.flatMap { text =>
        text.split(Separator, -1).toVector match {
          case Vector(n, e) =>
            of(n, e).flatMap(k =>
              if (k.encode == s) Right(k) else Left("neighbor key: not canonically encoded")
            )
          case _ => Left("neighbor key: malformed")
        }
      }
    }
}

/** One loaded vertex ([[GraphReader.node]]): its stable ID, label and properties as loaded. */
final case class GraphNodeView(
    nodeId: String,
    label: GraphNodeType,
    properties: Map[String, ujson.Value]
)

/**
 * One neighbor of a vertex ([[GraphReader.neighborsPage]]): the neighbor vertex and the
 * relationship that connects it, with both property maps as loaded (including the loader's `sc_`
 * provenance properties: producing run, producer, sources and content hash). `hops` is the distance
 * from the queried vertex (always 1, see [[LoadedGraphSchema.MaxNeighborDepth]]).
 */
final case class NeighborHit(
    neighborId: String,
    neighborLabel: GraphNodeType,
    edgeId: String,
    edgeType: GraphEdgeType,
    direction: EdgeDirection,
    hops: Int,
    edgeProperties: Map[String, ujson.Value],
    neighborProperties: Map[String, ujson.Value]
) {

  /** The keyset position of this item (its IDs were validated when the hit was built). */
  def key: NeighborKey =
    NeighborKey.of(neighborId, edgeId).fold(e => throw new IllegalStateException(e), identity)
}

/** One page of neighbors and the key of its last item when more items follow. */
final case class NeighborPage(items: Vector[NeighborHit], next: Option[NeighborKey])

final case class CoauthorHit(
    coauthorId: String,
    edgeId: String,
    jointPublicationCount: Long,
    firstCollaborationYear: Int,
    lastCollaborationYear: Int,
    evidenceRef: String
)

final case class EdgeEvidence(
    edgeId: String,
    researcherA: String,
    researcherB: String,
    jointPublicationCount: Long,
    window: TimeWindow,
    representativeWorkIds: Vector[String],
    evidenceRef: String,
    works: Vector[(String, Map[String, String])]
)

final case class PathHit(researcherPath: Vector[String], edgeIds: Vector[String], hops: Int)

/**
 * One Work vertex returned by [[GraphReader.works]]: its stable ID and its string-valued properties
 * as loaded (`title`, `year`, `venueId`, ... and the loader's provenance properties).
 */
final case class WorkVertex(workId: String, properties: Map[String, String])

/**
 * Executes a [[CypherRequest]] (SDK adapter: neptunedata ExecuteOpenCypherQuery, read-only role).
 */
trait CypherExecutor {
  def run(request: CypherRequest): Either[StorageError, Vector[ujson.Obj]]
}

/**
 * The runtime graph port. Read-only by construction: it builds requests only from
 * [[CypherTemplates]], validates every ID and bound before a request exists, and has no method that
 * accepts query text or performs a write. Limits above the configured bound are refused, not
 * clipped, so a caller learns that it asked for too much.
 */
final class GraphReader(executor: CypherExecutor, bounds: GraphQueryBounds) {

  private def invalid(m: String) = Left(StorageError.Invalid(m))

  private def checkLimit(limit: Int): Either[StorageError, Unit] =
    if (limit < 1 || limit > bounds.maxLimit) invalid(s"limit $limit outside 1..${bounds.maxLimit}")
    else Right(())

  private def req(id: String, text: String, params: (String, ujson.Value)*): CypherRequest =
    CypherRequest(id, text, ujson.Obj.from(params), bounds.timeoutMs)

  private def field[A](o: ujson.Obj, k: String)(f: ujson.Value => A): Either[StorageError, A] =
    o.value.get(k) match {
      case Some(v) =>
        try Right(f(v))
        catch {
          case scala.util.control.NonFatal(_) =>
            Left(StorageError.Corrupt(s"result field $k has the wrong type"))
        }
      case None => Left(StorageError.Corrupt(s"result field $k missing"))
    }

  private def all[A](xs: Vector[Either[StorageError, A]]): Either[StorageError, Vector[A]] =
    xs.collectFirst { case Left(e) => e }.toLeft(xs.collect { case Right(a) => a })

  private def bounded(
      rows: Vector[ujson.Obj],
      limit: Int
  ): Either[StorageError, Vector[ujson.Obj]] =
    if (rows.size > limit)
      Left(StorageError.Corrupt(s"executor returned ${rows.size} rows for LIMIT $limit"))
    else Right(rows)

  /** The Researcher vertex and its single-valued properties, if loaded. */
  def researcher(researcherId: String): Either[StorageError, Option[Map[String, ujson.Value]]] =
    if (!ResearcherId.isValid(researcherId)) invalid("malformed researcher ID")
    else
      for {
        rows <- executor.run(
          req(
            "researcher-by-id-v1",
            CypherTemplates.ResearcherById,
            "researcherId" -> researcherId,
            "limit" -> 1
          )
        )
        checked <- bounded(rows, 1)
        props <- all(checked.map(o => field(o, "props")(_.obj.toMap)))
      } yield props.headOption

  def directCoauthors(
      researcherId: String,
      window: TimeWindow,
      policyVersion: String,
      limit: Int
  ): Either[StorageError, Vector[CoauthorHit]] =
    if (!ResearcherId.isValid(researcherId)) invalid(s"malformed researcher ID")
    else if (window.startYear > window.endYear) invalid("window start > end")
    else if (!VersionLabel.isValid(policyVersion)) invalid("malformed policy version")
    else
      for {
        _ <- checkLimit(limit)
        rows <- executor.run(
          req(
            "direct-coauthors-v1",
            CypherTemplates.DirectCoauthors,
            "researcherId" -> researcherId,
            "windowStartYear" -> window.startYear,
            "windowEndYear" -> window.endYear,
            "policyVersion" -> policyVersion,
            "limit" -> limit
          )
        )
        checked <- bounded(rows, limit)
        hits <- all(checked.map { o =>
          for {
            c <- field(o, "coauthorId")(_.str)
            e <- field(o, "edgeId")(_.str)
            n <- field(o, "jointPublicationCount")(_.num.toLong)
            f <- field(o, "firstCollaborationYear")(_.num.toInt)
            l <- field(o, "lastCollaborationYear")(_.num.toInt)
            ev <- field(o, "evidenceRef")(_.str)
          } yield CoauthorHit(c, e, n, f, l, ev)
        })
      } yield hits

  /**
   * The edge and the Work vertices of its representative works. Fails (MISSING evidence surfaces as
   * Corrupt) when a representative work is not in the graph: an edge without traceable evidence is
   * not returned as evidence.
   */
  def coauthorEdgeEvidence(
      edgeId: String,
      maxWorks: Int
  ): Either[StorageError, Option[EdgeEvidence]] =
    if (!CoauthorEdgeId.isValid(edgeId)) invalid("malformed coauthor edge ID")
    else
      for {
        _ <- checkLimit(maxWorks)
        rows <- executor.run(req(
          "coauthor-edge-by-id-v1",
          CypherTemplates.CoauthorEdgeById,
          "edgeId" -> edgeId,
          "limit" -> 1
        ))
        checked <- bounded(rows, 1)
        out <- checked.headOption match {
          case None => Right(None)
          case Some(o) =>
            for {
              a <- field(o, "researcherA")(_.str)
              b <- field(o, "researcherB")(_.str)
              n <- field(o, "jointPublicationCount")(_.num.toLong)
              ws <- field(o, "windowStartYear")(_.num.toInt)
              we <- field(o, "windowEndYear")(_.num.toInt)
              reps <-
                field(o, "representativeWorkIds")(v => ujson.read(v.str).arr.toVector.map(_.str))
              ev <- field(o, "evidenceRef")(_.str)
              _ <- if (reps.forall(WorkId.isValid)) Right(())
              else Left(StorageError.Corrupt("malformed work ID in edge"))
              take = reps.take(maxWorks)
              works <- fetchWorks(take)
              _ <-
                if (works.map(_.workId).toSet == take.toSet) Right(())
                else Left(StorageError.Corrupt(
                  s"edge $edgeId cites works missing from the graph: ${take.filterNot(works.map(_.workId).toSet).mkString(",")}"
                ))
            } yield Some(EdgeEvidence(
              edgeId,
              a,
              b,
              n,
              TimeWindow(ws, we),
              reps,
              ev,
              works.map(w => w.workId -> w.properties)
            ))
        }
      } yield out

  /**
   * One works-by-ids-v1 request for `ids` (valid, distinct, at most the configured bound), with
   * `LIMIT ids.size`. Every returned row must be one of the requested works and appear once; rows
   * come back in IdOrdering of their work ID.
   */
  private def fetchWorks(ids: Vector[String]): Either[StorageError, Vector[WorkVertex]] =
    if (ids.isEmpty) Right(Vector.empty)
    else
      for {
        rows <- executor.run(
          req(
            "works-by-ids-v1",
            CypherTemplates.WorksByIds,
            "workIds" -> ujson.Arr.from(ids.map(ujson.Str(_))),
            "limit" -> ids.size
          )
        )
        checked <- bounded(rows, ids.size)
        works <- all(checked.map { w =>
          for {
            id <- field(w, "workId")(_.str)
            props <- field(w, "props")(_.obj.toVector.collect { case (k, ujson.Str(s)) =>
              k -> s
            }.toMap)
          } yield WorkVertex(id, props)
        })
        _ <-
          if (
            works.forall(w => ids.contains(w.workId)) &&
            works.map(_.workId).distinct == works.map(_.workId)
          )
            Right(())
          else Left(StorageError.Corrupt("works-by-ids-v1 returned a work that was not requested"))
      } yield works.sortBy(_.workId)(scholarchain.core.ids.IdOrdering)

  /**
   * The Work vertices of `workIds` (works-by-ids-v1), for example the titles of a researcher's
   * maximum-team works (`ResearcherMetrics.maximumTeamWorkIds`). `limit` must be within 1..the
   * configured graph limit and every ID a valid WorkId; duplicates are collapsed, and more distinct
   * IDs than `limit` is INVALID (refused, not truncated). The result holds the works the graph has,
   * in IdOrdering of their ID; a requested work missing from the graph is absent, so callers
   * compare the returned IDs with the requested ones. Read-only and parameterized: the IDs travel
   * only as the `workIds` parameter.
   */
  def works(workIds: Vector[String], limit: Int): Either[StorageError, Vector[WorkVertex]] =
    if (workIds == null || workIds.exists(id => !WorkId.isValid(id))) invalid("malformed work ID")
    else
      for {
        _ <- checkLimit(limit)
        ids = scholarchain.core.ids.IdOrdering.canonicalSet(workIds)
        _ <-
          if (ids.size <= limit) Right(())
          else invalid(s"${ids.size} distinct work IDs exceed limit $limit")
        out <- fetchWorks(ids)
      } yield out

  def paths(
      sourceId: String,
      targetId: String,
      window: TimeWindow,
      policyVersion: String,
      maxDepth: Int,
      limit: Int
  ): Either[StorageError, Vector[PathHit]] =
    if (!ResearcherId.isValid(sourceId) || !ResearcherId.isValid(targetId))
      invalid("malformed researcher ID")
    else if (sourceId == targetId) invalid("source and target are the same researcher")
    else if (maxDepth < 1 || maxDepth > bounds.maxDepth)
      invalid(s"maxDepth $maxDepth outside 1..${bounds.maxDepth}")
    else if (!VersionLabel.isValid(policyVersion)) invalid("malformed policy version")
    else
      for {
        _ <- checkLimit(limit)
        rows <- executor.run(
          req(
            s"paths-depth-$maxDepth-v1",
            CypherTemplates.PathsByDepth(maxDepth - 1),
            "sourceId" -> sourceId,
            "targetId" -> targetId,
            "windowStartYear" -> window.startYear,
            "windowEndYear" -> window.endYear,
            "policyVersion" -> policyVersion,
            "limit" -> limit
          )
        )
        checked <- bounded(rows, limit)
        hits <- all(checked.map { o =>
          for {
            p <- field(o, "researcherPath")(_.arr.toVector.map(_.str))
            e <- field(o, "edgeIds")(_.arr.toVector.map(_.str))
            h <- field(o, "hops")(_.num.toInt)
            _ <-
              if (
                h >= 1 && h <= maxDepth && e.size == h && p.size == h + 1 &&
                p.headOption.contains(sourceId) && p.lastOption.contains(targetId)
              )
                Right(())
              else Left(StorageError.Corrupt("path result violates its bounds"))
          } yield PathHit(p, e, h)
        })
      } yield hits

  /**
   * One loaded vertex by stable ID (node-by-id-v1), for any label in
   * [[LoadedGraphSchema.NodeLabels]]. The ID must satisfy the grammar of at least one loaded label
   * (INVALID_REQUEST otherwise, before any request), and the stored vertex must carry exactly one
   * of those labels (CORRUPT otherwise). None when no such vertex is loaded.
   */
  def node(nodeId: String): Either[StorageError, Option[GraphNodeView]] = {
    val candidates = LoadedGraphSchema.labelsOf(nodeId)
    if (candidates.isEmpty) invalid("malformed or unsupported vertex ID")
    else
      for {
        rows <- executor.run(
          req("node-by-id-v1", CypherTemplates.NodeById, "nodeId" -> nodeId, "limit" -> 1)
        )
        checked <- bounded(rows, 1)
        out <- checked.headOption match {
          case None => Right(None)
          case Some(o) =>
            for {
              id <- field(o, "id")(_.str)
              labels <- field(o, "labels")(_.arr.toVector.map(_.str))
              props <- field(o, "props")(_.obj.toMap)
              label <- labels match {
                case Vector(l) =>
                  candidates.find(_.wire == l).toRight(
                    StorageError.Corrupt(s"vertex $nodeId has label $l, not one its ID allows")
                  )
                case _ => Left(StorageError.Corrupt(s"vertex $nodeId has ${labels.size} labels"))
              }
              _ <-
                if (id == nodeId) Right(())
                else Left(StorageError.Corrupt("node-by-id-v1 returned another vertex"))
            } yield Some(GraphNodeView(nodeId, label, props))
        }
      } yield out
  }

  /**
   * One keyset page of the direct neighbors of a loaded vertex (neighbors-page-v1, or
   * neighbors-page-window-v1 when `window` is given). Everything is validated before a request
   * exists, and refused rather than clipped:
   *   - `nodeId`: a loaded-vertex ID ([[LoadedGraphSchema.labelsOf]]);
   *   - `edgeTypes`: non-empty subset of [[LoadedGraphSchema.EdgeTypes]], sent as the `$edgeTypes`
   *     parameter (never spliced);
   *   - `window`: start <= end, and only together with COAUTHORED_WITH, the one window-scoped type
   *     (other types are not windowed); without it COAUTHORED_WITH relationships of every window
   *     are listed (each window's relationship has its own edge ID);
   *   - `policyVersion`: a version label; every listed relationship carries it;
   *   - `depth`: 1..min([[LoadedGraphSchema.MaxNeighborDepth]], configured `maxDepth`), i.e. 1;
   *   - `after`: the [[NeighborKey]] of the previous page's last item, or None for the first page;
   *   - `limit`: 1..configured `maxLimit` (`retrieval.graphLimit`, hard cap 1000). The request
   *     reads `limit + 1` rows to learn whether another page follows.
   * Ordering is (neighbor ID, edge ID) ascending, which is total (edge IDs are unique), so paging
   * with `next` visits every neighbor exactly once and never repeats one, even when one neighbor is
   * linked by several relationships. Results are checked (CORRUPT otherwise): at most `limit + 1`
   * rows, strictly ascending and after `after`, each with one loaded label, a requested type, a
   * valid relationship ID, the requested policy version and window, and a label that can be that
   * type's endpoint. Time budget: `neptune.queryTimeoutMs` per request (one request per page).
   */
  def neighborsPage(
      nodeId: String,
      edgeTypes: Set[GraphEdgeType],
      window: Option[TimeWindow],
      policyVersion: String,
      depth: Int,
      after: Option[NeighborKey],
      limit: Int
  ): Either[StorageError, NeighborPage] = {
    val maxDepth = math.min(LoadedGraphSchema.MaxNeighborDepth, bounds.maxDepth)
    if (LoadedGraphSchema.labelsOf(nodeId).isEmpty) invalid("malformed or unsupported vertex ID")
    else if (edgeTypes == null || edgeTypes.isEmpty) invalid("at least one edge type is required")
    else if (edgeTypes.exists(t => !LoadedGraphSchema.EdgeTypes.contains(t)))
      invalid(
        s"edge types must be within ${LoadedGraphSchema.EdgeTypes.map(_.wire).mkString(",")}"
      )
    else if (window == null || after == null) invalid("window and after must not be null")
    else if (window.exists(w => w.startYear > w.endYear)) invalid("window start > end")
    else if (window.isDefined && !edgeTypes.contains(LoadedGraphSchema.WindowedEdgeType))
      invalid(s"a window applies only to ${LoadedGraphSchema.WindowedEdgeType.wire}")
    else if (!VersionLabel.isValid(policyVersion)) invalid("malformed policy version")
    else if (depth < 1 || depth > maxDepth) invalid(s"depth $depth outside 1..$maxDepth")
    else
      checkLimit(limit).flatMap { _ =>
        val types = LoadedGraphSchema.EdgeTypes.filter(edgeTypes.contains)
        val afterNeighbor = after.map(_.neighborId).getOrElse("")
        val afterEdge = after.map(_.edgeId).getOrElse("")
        val common = Vector[(String, ujson.Value)](
          "nodeId" -> nodeId,
          "edgeTypes" -> ujson.Arr.from(types.map(t => ujson.Str(t.wire))),
          "policyVersion" -> policyVersion,
          "afterNeighborId" -> afterNeighbor,
          "afterEdgeId" -> afterEdge,
          "limit" -> (limit + 1)
        )
        val request = window match {
          case None => req("neighbors-page-v1", CypherTemplates.NeighborsPage, common: _*)
          case Some(w) =>
            val windowed = common ++ Vector[(String, ujson.Value)](
              "windowedEdgeType" -> LoadedGraphSchema.WindowedEdgeType.wire,
              "windowStartYear" -> w.startYear,
              "windowEndYear" -> w.endYear
            )
            req("neighbors-page-window-v1", CypherTemplates.NeighborsPageInWindow, windowed: _*)
        }
        for {
          rows <- executor.run(request)
          checked <- bounded(rows, limit + 1)
          hits <- all(checked.map(o => neighborHit(o, types, window, policyVersion)))
          _ <- checkOrder(hits, afterNeighbor, afterEdge)
        } yield {
          val page = hits.take(limit)
          NeighborPage(page, if (hits.size > limit) page.lastOption.map(_.key) else None)
        }
      }
  }

  private def neighborHit(
      o: ujson.Obj,
      types: Vector[GraphEdgeType],
      window: Option[TimeWindow],
      policyVersion: String
  ): Either[StorageError, NeighborHit] =
    for {
      m <- field(o, "neighborId")(_.str)
      labels <- field(o, "neighborLabels")(_.arr.toVector.map(_.str))
      e <- field(o, "edgeId")(_.str)
      t <- field(o, "edgeType")(_.str)
      edgeProps <- field(o, "edgeProps")(_.obj.toMap)
      nodeProps <- field(o, "neighborProps")(_.obj.toMap)
      edgeType <- types.find(_.wire == t).toRight(
        StorageError.Corrupt(s"neighbor row has edge type $t, which was not requested")
      )
      label <- labels match {
        case Vector(l) =>
          LoadedGraphSchema.labelsOf(m).find(_.wire == l).toRight(
            StorageError.Corrupt(s"neighbor row has label $l, not one its ID allows")
          )
        case _ => Left(StorageError.Corrupt(s"neighbor row has ${labels.size} labels"))
      }
      _ <-
        if (LoadedGraphSchema.edgeIdValid(edgeType, e)) Right(())
        else Left(StorageError.Corrupt(s"neighbor row has a malformed ${edgeType.wire} edge ID"))
      dir <- LoadedGraphSchema.direction(edgeType, label).toRight(
        StorageError.Corrupt(s"${label.wire} cannot be an endpoint of ${edgeType.wire}")
      )
      _ <-
        if (edgeProps.get("policyVersion").contains(ujson.Str(policyVersion))) Right(())
        else Left(StorageError.Corrupt(s"edge $e is not of policy $policyVersion"))
      _ <- window match {
        case Some(w) if edgeType == LoadedGraphSchema.WindowedEdgeType =>
          val start = edgeProps.get("windowStartYear").flatMap(_.numOpt)
          val end = edgeProps.get("windowEndYear").flatMap(_.numOpt)
          if (start.contains(w.startYear.toDouble) && end.contains(w.endYear.toDouble)) Right(())
          else Left(StorageError.Corrupt(s"edge $e is outside the window"))
        case _ => Right(())
      }
    } yield NeighborHit(m, label, e, edgeType, dir, 1, edgeProps, nodeProps)

  private def checkOrder(
      hits: Vector[NeighborHit],
      afterNeighbor: String,
      afterEdge: String
  ): Either[StorageError, Unit] = {
    val keys = (afterNeighbor, afterEdge) +: hits.map(h => (h.neighborId, h.edgeId))
    val ordering = Ordering.Tuple2(IdOrdering, IdOrdering)
    val ascending = keys.zip(keys.drop(1)).forall { case (a, b) => ordering.compare(a, b) < 0 }
    if (ascending) Right(())
    else Left(StorageError.Corrupt("neighbor rows are not strictly ascending after the key"))
  }
}
