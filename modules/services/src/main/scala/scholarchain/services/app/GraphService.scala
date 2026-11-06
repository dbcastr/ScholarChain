package scholarchain.services.app

import java.nio.charset.StandardCharsets
import java.util.Base64

import scholarchain.core.ids.ContentHash
import scholarchain.core.model.{GraphEdgeType, TimeWindow}
import scholarchain.services.api.{Neighbor, NeighborsResponse, NodeResponse}
import scholarchain.services.http.{ApiError, ErrorDetail}
import scholarchain.services.resilience.Downstream
import scholarchain.storage.neptune.{GraphReader, LoadedGraphSchema, NeighborHit, NeighborKey}

/**
 * Bounds of the graph exploration API. `windows` and `policyVersion` are the configured graph
 * windows and coauthor-graph policy (`graph.windows`, `graph.policyVersion`); page sizes
 * (`servicesRuntime.graph.defaultPageSize`, `maxPageSize`, itself at most `retrieval.graphLimit`,
 * the storage limit) and the time limit (`servicesRuntime.graph.timeoutMs`) come from the services
 * configuration. Depth and edge types are bounded by what storage serves
 * (`LoadedGraphSchema.MaxNeighborDepth`, `LoadedGraphSchema.EdgeTypes`).
 */
final case class GraphSettings(
    windows: Vector[TimeWindow],
    policyVersion: String,
    defaultPageSize: Int,
    maxPageSize: Int,
    timeoutMs: Long
) {
  require(windows.nonEmpty, "at least one graph window")
  require(maxPageSize >= 1, "maxPageSize must be >= 1")
  require(
    defaultPageSize >= 1 && defaultPageSize <= maxPageSize,
    "defaultPageSize within 1..maxPageSize"
  )
  require(timeoutMs >= 1L, "timeoutMs must be >= 1")
}

/** The raw neighbor query parameters as received (validated by [[GraphService]]). */
final case class NeighborParams(
    window: Option[String],
    edgeTypes: Vector[String],
    depth: Option[String],
    pageSize: Option[String],
    cursor: Option[String]
)

/**
 * The opaque, validated neighbor-page cursor (`neighbors-cursor-v1`): base64url of a JSON object
 * that wraps storage's keyset position ([[NeighborKey]], the last item of the previous page) and
 * binds it to the node, window, edge types, depth, and page size of the request, plus a checksum of
 * those fields. A cursor is accepted only when it decodes canonically, its checksum matches, every
 * bound field equals the current request, and its key is a valid NeighborKey; anything else is 400
 * INVALID_REQUEST. A forged cursor can therefore only position a page inside the same bounded,
 * read-only neighborhood the caller may list anyway. It carries no secret and is not a credential.
 */
object NeighborCursor {
  val Version = "neighbors-cursor-v1"

  /** Fits the request-target bound (4096 characters of query string) with room for the rest. */
  val MaxLength = 3072
  private val enc = Base64.getUrlEncoder.withoutPadding()
  private val dec = Base64.getUrlDecoder

  final case class Binding(
      nodeId: String,
      window: Option[TimeWindow],
      edgeTypes: Vector[String],
      depth: Int,
      pageSize: Int
  )

  private def fields(b: Binding, after: String): Vector[(String, ujson.Value)] = Vector(
    "v" -> ujson.Str(Version),
    "node" -> ujson.Str(b.nodeId),
    "window" -> b.window.map(w => ujson.Str(s"${w.startYear}-${w.endYear}")).getOrElse(ujson.Null),
    "edgeTypes" -> ujson.Arr.from(b.edgeTypes.map(ujson.Str(_))),
    "depth" -> ujson.Num(b.depth.toDouble),
    "pageSize" -> ujson.Num(b.pageSize.toDouble),
    "after" -> ujson.Str(after)
  )

  private def checksum(b: Binding, after: String): String =
    ContentHash.ofText(ujson.write(ujson.Obj.from(fields(
      b,
      after
    )))).stripPrefix("sha256:").take(32)

  private def text(b: Binding, after: String): String =
    ujson.write(ujson.Obj.from(fields(b, after) :+ ("sum" -> ujson.Str(checksum(b, after)))))

  def encode(b: Binding, key: NeighborKey): String =
    enc.encodeToString(text(b, key.encode).getBytes(StandardCharsets.UTF_8))

  /** The keyset position of a cursor issued for exactly `b`. */
  def decode(cursor: String, b: Binding): Either[String, NeighborKey] =
    if (cursor.isEmpty || cursor.length > MaxLength) Left("the cursor length is out of bounds")
    else
      try {
        val raw = new String(dec.decode(cursor), StandardCharsets.UTF_8)
        val after = ujson.read(raw).obj.get("after").flatMap(_.strOpt)
        after match {
          case None => Left("the cursor is malformed")
          case Some(a) if text(b, a) != raw => Left("the cursor does not belong to this request")
          case Some(a) => NeighborKey.decode(a).left.map(_ => "the cursor is malformed")
        }
      } catch {
        case scala.util.control.NonFatal(_) => Left("the cursor is malformed")
      }
}

/**
 * The graph exploration API's application service. Every read goes through storage's read-only,
 * parameterized, bounded `GraphReader` templates (`node-by-id-v1`, `neighbors-page-v1`,
 * `neighbors-page-window-v1`); no traversal, ranking, or filtering happens here.
 *
 *   - Node lookup: any loaded label (Researcher, AuthorMention, Work, Venue, Institution, Topic).
 *   - Neighbors: one keyset page of the direct neighbors over the requested loaded edge types
 *     (default: every loaded type), optionally restricted to one configured window (only together
 *     with COAUTHORED_WITH, the one window-scoped type), `depth` 1..`MaxNeighborDepth`, `pageSize`
 *     1..`maxPageSize`, paged with a [[NeighborCursor]]. Each page is one bounded storage request;
 *     an empty first page additionally checks that the node exists (404 otherwise).
 *   - Bounds are refused, not clipped: out-of-range values are 400; edge types the `core` enum
 *     names but nothing loads (DERIVED_FROM, SUPPORTED_BY) and windows the graph was not built for
 *     are 422 UNSUPPORTED_CONSTRAINT.
 */
final class GraphService(graph: GraphReader, store: Downstream, settings: GraphSettings) {

  private def bad(field: String, issue: String): ApiError =
    ApiError.invalid("a graph request parameter is invalid", ErrorDetail(field, issue))

  private def checkNode(nodeId: String): Either[ApiError, Unit] =
    if (LoadedGraphSchema.labelsOf(nodeId).nonEmpty) Right(())
    else Left(bad("nodeId", "expected the stable ID of a loaded graph node"))

  def node(nodeId: String): Either[ApiError, NodeResponse] =
    checkNode(nodeId).flatMap { _ =>
      store.call(settings.timeoutMs)(graph.node(nodeId).map {
        case None => Left(ApiError.notFound("no graph node has this ID"))
        case Some(v) =>
          Right(NodeResponse(
            NodeResponse.SchemaVersion,
            nodeId,
            v.label.wire,
            GraphService.scalars(v.properties)
          ))
      })(StoreCall.classify)
    }

  private def intParam(name: String, raw: Option[String], default: Int, max: Int)
      : Either[ApiError, Int] =
    raw match {
      case None => Right(default)
      case Some(s) =>
        s.toIntOption.filter(v => v >= 1 && v <= max).toRight(bad(
          name,
          s"expected an integer within 1..$max"
        ))
    }

  private def edgeTypes(asked: Vector[String]): Either[ApiError, Vector[GraphEdgeType]] =
    if (asked.isEmpty) Right(LoadedGraphSchema.EdgeTypes)
    else {
      val parsed = asked.distinct.map(t => t -> GraphEdgeType.values.find(_.wire == t))
      parsed.collectFirst { case (_, None) => () } match {
        case Some(_) => Left(bad("edgeType", "unknown edge type"))
        case None =>
          val types = parsed.flatMap(_._2)
          types.find(t => !LoadedGraphSchema.EdgeTypes.contains(t)) match {
            case Some(t) =>
              Left(ApiError.unsupported(
                "this edge type is not loaded into the graph",
                ErrorDetail("edgeType", t.wire)
              ))
            case None => Right(LoadedGraphSchema.EdgeTypes.filter(types.contains))
          }
      }
    }

  private def window(raw: Option[String], types: Vector[GraphEdgeType])
      : Either[ApiError, Option[TimeWindow]] =
    raw match {
      case None => Right(None)
      case Some(w) =>
        TimeWindow.parse(w).left.map(_ => bad("window", "expected YYYY-YYYY with start <= end"))
          .flatMap { tw =>
            if (!types.contains(LoadedGraphSchema.WindowedEdgeType))
              Left(bad(
                "window",
                s"a window applies only to ${LoadedGraphSchema.WindowedEdgeType.wire}"
              ))
            else if (settings.windows.contains(tw)) Right(Some(tw))
            else
              Left(ApiError.unsupported(
                "exact edges exist only for the configured graph windows",
                ErrorDetail(
                  "window",
                  settings.windows.map(x => s"${x.startYear}-${x.endYear}").mkString(",")
                )
              ))
          }
    }

  def neighbors(nodeId: String, p: NeighborParams): Either[ApiError, NeighborsResponse] =
    for {
      _ <- checkNode(nodeId)
      types <- edgeTypes(p.edgeTypes)
      win <- window(p.window, types)
      depth <- intParam("depth", p.depth, 1, LoadedGraphSchema.MaxNeighborDepth)
      pageSize <- intParam("pageSize", p.pageSize, settings.defaultPageSize, settings.maxPageSize)
      binding = NeighborCursor.Binding(nodeId, win, types.map(_.wire), depth, pageSize)
      after <- p.cursor match {
        case None => Right(None)
        case Some(c) => NeighborCursor.decode(c, binding).map(Some(_)).left.map(bad("cursor", _))
      }
      page <- store.call(settings.timeoutMs)(
        graph.neighborsPage(
          nodeId,
          types.toSet,
          win,
          settings.policyVersion,
          depth,
          after,
          pageSize
        ).flatMap { page =>
          if (page.items.nonEmpty || after.isDefined) Right(Right(page))
          else
            graph.node(nodeId).map {
              case None => Left(ApiError.notFound("no graph node has this ID"))
              case Some(_) => Right(page)
            }
        }
      )(StoreCall.classify)
    } yield NeighborsResponse(
      NeighborsResponse.SchemaVersion,
      nodeId,
      win,
      binding.edgeTypes,
      depth,
      pageSize,
      page.items.map(GraphService.neighbor),
      page.next.map(NeighborCursor.encode(binding, _))
    )
}

object GraphService {

  /** Scalar properties as strings (whole numbers without a fraction); others dropped. */
  def scalars(props: Map[String, ujson.Value]): Map[String, String] =
    props.collect {
      case (k, ujson.Str(s)) => k -> s
      case (k, ujson.Bool(b)) => k -> b.toString
      case (k, ujson.Num(n)) => k ->
          (if (n == math.rint(n) && math.abs(n) < 1e15) n.toLong.toString else n.toString)
    }

  def neighbor(h: NeighborHit): Neighbor =
    Neighbor(
      h.neighborId,
      h.neighborLabel.wire,
      h.edgeType.wire,
      h.edgeId,
      h.direction.wire,
      h.hops,
      scalars(h.edgeProperties),
      scalars(h.neighborProperties)
    )
}
