package scholarchain.storage.neptune

import scholarchain.core.config.{NeptuneConfig, RetrievalConfig}
import scholarchain.core.ids.{CoauthorEdgeId, ResearcherId, VersionLabel, WorkId}
import scholarchain.core.model.TimeWindow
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

  /** Every template text, for the read-only audit test. */
  def all: Vector[String] = Vector(ResearcherById, DirectCoauthors, CoauthorEdgeById, WorksByIds) ++
    PathsByDepth
}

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
}
