package scholarchain.storage.neptune

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.{CoauthorEdgeId, ContentHash, Hashing, IdOrdering, RunId, WorkId}
import scholarchain.core.model.{
  CoauthorEdge,
  GraphEdge,
  GraphEdgeType,
  GraphNode,
  GraphNodeType,
  Provenance,
  TimeWindow
}
import scholarchain.storage.common.{RejectCode, RejectedRecord}
import scholarchain.storage.limits.ServiceLimits
import scholarchain.storage.rows.{RowError, RowSource, SourceRow, SparkExportRows, SupportingWork}
import scholarchain.storage.s3.S3Location

/**
 * Which population provides COAUTHORED_WITH relationships. Spark exports the same relationship
 * twice (graph-edges COAUTHORED_WITH rows and the window-scoped coauthor-edges); exactly one is
 * loaded. `CoauthorEdges` is the default: its relationship IDs are the window-scoped
 * `coauthor-<hex>` IDs the runtime graph reader addresses, and its rows carry the representative
 * works and the supporting-work evidence pointer directly.
 *
 * `GraphEdges` loads the graph-edges rows instead (relationship ID `edge-<hex>`). Their
 * `sourceEvidence` is the canonical set of the representative work IDs plus the edge's own
 * window-scoped coauthor edge ID (Spark `CoauthorGraph.graphEdgeEvidence`), which is what keeps the
 * graph-edge IDs of two windows distinct. The planner selects the work IDs by `WorkId.isValid` as
 * the representative works, and requires the only other entry to be a valid coauthor edge ID equal
 * to the row's `coauthorEdgeId` property; any other evidence shape, including the older works-only
 * shape whose IDs collided across windows, is MISSING_EVIDENCE. The runtime [[GraphReader]]
 * addresses COAUTHORED_WITH by `coauthor-<hex>` ID, so deployed graphs use `CoauthorEdges`.
 */
sealed abstract class CoauthorSource(val wire: String) extends Product with Serializable
object CoauthorSource {
  case object CoauthorEdges extends CoauthorSource("coauthor-edges")
  case object GraphEdges extends CoauthorSource("graph-edges")
}

/**
 * Planner input. `supportingWork` (Spark `supporting-work-ids`) is required: every COAUTHORED_WITH
 * relationship is checked against it (jointPublicationCount equals the number of supporting works,
 * every representative work is one of them, the first and last collaboration years are the minimum
 * and maximum supporting-work years), so traceability to work evidence cannot be switched off by
 * the caller. An empty source rejects every COAUTHORED_WITH row as MISSING_EVIDENCE.
 *
 * A supporting-work row backs an edge only when it names that edge's collaboration: the same
 * researcher pair, the same window, the same run, and an `edgeId` equal to `CoauthorEdgeId.of` of
 * the row's pair and window under the edge's graph policy (the row has no policy column, so the
 * policy is checked through the stable-ID formula). A row that carries the edge's ID but names
 * another collaboration is CONTRACT_VIOLATION (it contradicts the core ID formula) and never counts
 * as evidence; the edge is then judged on its consistent rows alone and is MISSING_EVIDENCE when
 * they do not account for it. Two consistent rows that give one work different years are
 * CONFLICTING_DUPLICATE and that work does not count either. See
 * [[NeptuneLoadPlanner.supportingRowMismatch]].
 */
final case class NeptunePlanInput(
    graphRunId: String,
    sparkRunDirectory: S3Location,
    nodes: RowSource,
    edges: RowSource,
    coauthorEdges: RowSource,
    supportingWork: RowSource,
    coauthorSource: CoauthorSource,
    maxRecords: Int,
    rowsPerFile: Int
)

final case class CsvFile(path: String, rows: Int, content: String) {
  lazy val bytes: Array[Byte] = content.getBytes(StandardCharsets.UTF_8)
  lazy val contentHash: String = ContentHash.ofBytes(bytes)
}

/**
 * The collaboration a COAUTHORED_WITH candidate claims, against which its supporting-work rows are
 * checked: the window-scoped coauthor edge ID, the canonical researcher pair, the window, the graph
 * policy, the run of the edge record, and its first and last collaboration years.
 */
final case class CoauthorEvidenceScope(
    coauthorEdgeId: String,
    researcherA: String,
    researcherB: String,
    window: TimeWindow,
    policyVersion: String,
    runId: String,
    firstCollaborationYear: Int,
    lastCollaborationYear: Int
)

final case class PlanStats(
    nodesByLabel: Map[String, Int],
    relationshipsByType: Map[String, Int],
    duplicatesCollapsed: Int,
    coauthorRowsNotSelected: Int,
    rejected: Int
)

/**
 * A deterministic, content-addressed Neptune load plan. The same validated input, in any row order,
 * yields byte-identical files and the same `planHash`, so writing the files (put-if-absent) and
 * claiming the load (conditional ledger write) are idempotent.
 */
final case class NeptuneLoadPlan(
    graphRunId: String,
    planHash: String,
    nodeFiles: Vector[CsvFile],
    relationshipFiles: Vector[CsvFile],
    stats: PlanStats,
    rejects: Vector[RejectedRecord],
    manifestJson: String
)

object NeptuneLoadPlanner {
  val Target = "neptune"
  val PlanSchemaVersion = "neptune-load-plan-v1"
  val SystemPrefix = "sc_"

  /** Allowed endpoint labels per relationship type (None: any loaded vertex). */
  def endpointLabels(t: GraphEdgeType): Option[(Set[String], Set[String])] = {
    import GraphNodeType.*
    def l(ts: GraphNodeType*): Set[String] = ts.map(_.wire).toSet
    t match {
      case GraphEdgeType.CoauthoredWith => Some((l(Researcher), l(Researcher)))
      case GraphEdgeType.Authored => Some((l(Researcher, AuthorMention), l(Work)))
      case GraphEdgeType.ResolvesTo => Some((l(AuthorMention), l(Researcher)))
      case GraphEdgeType.PublishedIn => Some((l(Work), l(Venue)))
      case GraphEdgeType.AffiliatedWith => Some((l(Researcher, AuthorMention), l(Institution)))
      case GraphEdgeType.HasTopic => Some((l(Work, Researcher), l(Topic)))
      case GraphEdgeType.DerivedFrom =>
        Some((GraphNodeType.values.map(_.wire).toSet, l(DatasetSnapshot)))
      case GraphEdgeType.SupportedBy => None
    }
  }

  private def provenanceProps(p: Provenance): Map[String, CsvValue] =
    Map(
      s"${SystemPrefix}runId" -> CsvValue.S(p.runId),
      s"${SystemPrefix}producer" -> CsvValue.S(p.producer),
      s"${SystemPrefix}producerVersion" -> CsvValue.S(p.producerVersion),
      s"${SystemPrefix}sources" -> CsvValue.S(p.sources.map(Provenance.sourceKey).mkString(",")),
      s"${SystemPrefix}provenance" -> CsvValue.S(upickle.default.write(p))
    ) ++ p.contentHash.map(h => s"${SystemPrefix}contentHash" -> CsvValue.S(h))

  def nodeRow(n: GraphNode): Either[String, NodeRow] = {
    val user = n.properties.map { case (k, v) => k -> (CsvValue.S(v): CsvValue) }
    if (user.keys.exists(_.startsWith(SystemPrefix)))
      Left(s"property names may not start with $SystemPrefix")
    else {
      val props = user ++ provenanceProps(n.provenance)
      OpenCypherCsv.checkProperties(props).map(_ => NodeRow(n.nodeId, n.nodeType.wire, props))
    }
  }

  private def jsonList(xs: Vector[String]): CsvValue =
    CsvValue.S(ujson.write(ujson.Arr.from(xs.map(ujson.Str(_)))))

  /** Resolves Spark's run-relative `supportingWorkIdsRef` to an absolute evidence pointer. */
  def evidencePointer(runDir: S3Location, ref: String): String =
    s"s3://${runDir.bucket}/${runDir.key.stripSuffix("/")}/$ref"

  def coauthorRow(e: CoauthorEdge, runDir: S3Location): Either[String, RelationshipRow] =
    e.supportingWorkIdsRef match {
      case None => Left("supportingWorkIdsRef is required for a traceable COAUTHORED_WITH edge")
      case Some(ref) =>
        val props: Map[String, CsvValue] = Map(
          "jointPublicationCount" -> CsvValue.L(e.jointPublicationCount),
          "firstCollaborationYear" -> CsvValue.I(e.firstCollaborationYear),
          "lastCollaborationYear" -> CsvValue.I(e.lastCollaborationYear),
          "windowStartYear" -> CsvValue.I(e.windowStartYear),
          "windowEndYear" -> CsvValue.I(e.windowEndYear),
          "policyVersion" -> CsvValue.S(e.policyVersion),
          "representativeWorkIds" -> jsonList(e.representativeWorkIds),
          "supportingWorkIdsRef" -> CsvValue.S(ref),
          "evidenceRef" -> CsvValue.S(evidencePointer(runDir, ref)),
          "coauthorEdgeId" -> CsvValue.S(e.edgeId)
        ) ++ provenanceProps(e.provenance)
        OpenCypherCsv
          .checkProperties(props)
          .map(_ =>
            RelationshipRow(
              e.edgeId,
              e.researcherA,
              e.researcherB,
              GraphEdgeType.CoauthoredWith.wire,
              props
            )
          )
    }

  def edgeRow(e: GraphEdge): Either[String, RelationshipRow] = {
    val typed: Map[String, CsvValue] =
      if (e.edgeType == GraphEdgeType.CoauthoredWith)
        e.properties.map { case (k, v) =>
          k ->
            (if (GraphEdge.CoauthorProperties.contains(k)) {
               if (k == "jointPublicationCount") CsvValue.L(v.toLong) else CsvValue.I(v.toInt)
             } else CsvValue.S(v))
        }
      else e.properties.map { case (k, v) => k -> (CsvValue.S(v): CsvValue) }
    if (typed.keys.exists(_.startsWith(SystemPrefix)))
      Left(s"property names may not start with $SystemPrefix")
    else {
      val props = typed ++ Map(
        "policyVersion" -> CsvValue.S(e.policyVersion),
        "sourceEvidence" -> jsonList(e.sourceEvidence)
      ) ++ provenanceProps(e.provenance)
      OpenCypherCsv.checkProperties(props).map(_ =>
        RelationshipRow(e.edgeId, e.fromId, e.toId, e.edgeType.wire, props)
      )
    }
  }

  /**
   * The representative works and the coauthor edge ID of a graph-edges COAUTHORED_WITH row: work
   * IDs are the `sourceEvidence` entries with `WorkId.isValid`; the single remaining entry must be
   * a valid coauthor edge ID equal to the `coauthorEdgeId` property (see [[CoauthorSource]]).
   */
  def graphEdgeCoauthorEvidence(e: GraphEdge): Either[String, (Vector[String], String)] =
    graphEdgeCoauthorScope(e).map { case (works, scope) => (works, scope.coauthorEdgeId) }

  /**
   * [[graphEdgeCoauthorEvidence]] plus the collaboration the graph edge claims. The
   * `coauthorEdgeId` property must also equal `CoauthorEdgeId.of(fromId, toId, windowStartYear,
   * windowEndYear, policyVersion)` of the edge itself (Spark `CoauthorGraph.buildEdge`): a graph
   * edge that points at another collaboration's evidence list is refused, never loaded on it.
   */
  def graphEdgeCoauthorScope(
      e: GraphEdge
  ): Either[String, (Vector[String], CoauthorEvidenceScope)] = {
    val (works, others) = e.sourceEvidence.partition(WorkId.isValid)
    def int(k: String): Either[String, Int] =
      e.properties.get(k).flatMap(_.toIntOption).toRight(s"property $k is not an integer")
    e.properties.get("coauthorEdgeId") match {
      case None => Left("COAUTHORED_WITH graph edge has no coauthorEdgeId property")
      case Some(cid) if !CoauthorEdgeId.isValid(cid) => Left(s"coauthorEdgeId '$cid' is malformed")
      case Some(_) if works.isEmpty => Left("sourceEvidence names no representative work")
      case Some(cid) if others == Vector(cid) =>
        for {
          ws <- int("windowStartYear")
          we <- int("windowEndYear")
          first <- int("firstCollaborationYear")
          last <- int("lastCollaborationYear")
          own <- CoauthorEdgeId.of(e.fromId, e.toId, ws, we, e.policyVersion)
          _ <-
            if (own == cid) Right(())
            else
              Left(
                s"coauthorEdgeId $cid is not the coauthor edge ID $own of this edge's pair, " +
                  s"window $ws-$we and policy ${e.policyVersion}"
              )
        } yield (
          works,
          CoauthorEvidenceScope(
            cid,
            e.fromId,
            e.toId,
            TimeWindow(ws, we),
            e.policyVersion,
            e.provenance.runId,
            first,
            last
          )
        )
      case Some(cid) if others.isEmpty =>
        Left(s"sourceEvidence lacks the window-scoped coauthor edge ID $cid")
      case Some(cid) =>
        Left(
          s"sourceEvidence entries ${others.mkString(",")} are not works and not exactly the " +
            s"coauthorEdgeId $cid"
        )
    }
  }

  /** The collaboration a coauthor-edges row claims (its own fields; core checked its edge ID). */
  def coauthorScope(e: CoauthorEdge): CoauthorEvidenceScope =
    CoauthorEvidenceScope(
      e.edgeId,
      e.researcherA,
      e.researcherB,
      TimeWindow(e.windowStartYear, e.windowEndYear),
      e.policyVersion,
      e.provenance.runId,
      e.firstCollaborationYear,
      e.lastCollaborationYear
    )

  /**
   * Why supporting-work row `s` cannot be evidence for the edge `scope` (None when it can). The row
   * must carry the edge's coauthor edge ID, researcher pair, window and run, and its `edgeId` must
   * be `CoauthorEdgeId.of` its own pair and window under the edge's graph policy. Matching on the
   * edge ID alone is not enough: a row whose ID and fields disagree belongs to no edge.
   */
  def supportingRowMismatch(s: SupportingWork, scope: CoauthorEvidenceScope): Option[String] = {
    def window(w: TimeWindow) = s"${w.startYear}-${w.endYear}"
    val samePair = s.researcherA == scope.researcherA && s.researcherB == scope.researcherB
    val ownId = CoauthorEdgeId.of(
      s.researcherA,
      s.researcherB,
      s.window.startYear,
      s.window.endYear,
      scope.policyVersion
    )
    val problems = Vector(
      Option.when(s.edgeId != scope.coauthorEdgeId)(
        s"edgeId ${s.edgeId} is not the edge's ${scope.coauthorEdgeId}"
      ),
      Option.when(!samePair)(
        s"pair (${s.researcherA}, ${s.researcherB}) is not the edge's pair " +
          s"(${scope.researcherA}, ${scope.researcherB})"
      ),
      Option.when(s.window != scope.window)(
        s"window ${window(s.window)} is not the edge's window ${window(scope.window)}"
      ),
      Option.when(s.runId != scope.runId)(s"run ${s.runId} is not the edge's run ${scope.runId}"),
      Option.when(ownId != Right(s.edgeId))(
        "edgeId is not the coauthor edge ID of the row's own pair and window under policy " +
          scope.policyVersion
      )
    ).flatten
    Option.when(problems.nonEmpty)(problems.mkString("; "))
  }

  /**
   * What a planned record keeps of its input row: the location and the payload hash its rejects
   * report. The parsed JSON tree is not kept: at the 10K scale (about 770,000 rows) holding every
   * tree exhausted a 3 GB heap (Phase 15 work order 09).
   */
  private final case class RowRef(location: String, payloadHash: String)
  private object RowRef {
    def of(row: SourceRow): RowRef = RowRef(row.location, row.payloadHash)
  }

  private final case class Candidate(
      rel: RelationshipRow,
      dataset: String,
      evidenceWorks: Vector[String],
      jointCount: Option[Long],
      scope: Option[CoauthorEvidenceScope],
      provenance: Provenance
  )

  def plan(in: NeptunePlanInput): Either[String, NeptuneLoadPlan] =
    if (!RunId.isValid(in.graphRunId)) Left(s"malformed graph run ID '${in.graphRunId}'")
    else if (in.maxRecords < 1) Left("maxRecords must be >= 1")
    else if (in.rowsPerFile < 1 || in.rowsPerFile > ServiceLimits.NeptuneCsvRowsPerFileCap.value)
      Left(s"rowsPerFile must be within 1..${ServiceLimits.NeptuneCsvRowsPerFileCap.value}")
    else {
      val rejects = Vector.newBuilder[RejectedRecord]
      var rejected = 0
      var seen = 0L
      var overLimit = false
      def reject(dataset: String, e: RowError): Unit = {
        rejects += e.toReject(Target, dataset)
        rejected += 1
      }
      def reject2(
          dataset: String,
          key: String,
          code: String,
          detail: String,
          run: Option[String],
          hash: Option[String]
      ): Unit = {
        rejects += RejectedRecord.of(Target, dataset, key, Vector(code), detail, run, hash)
        rejected += 1
      }
      def rows(src: RowSource): Iterator[Either[RowError, SourceRow]] =
        src.open().map { r =>
          seen += 1
          if (seen > in.maxRecords) overLimit = true
          r
        }.takeWhile(_ => !overLimit)
      def runOk(dataset: String, row: SourceRow, key: String, p: Provenance): Boolean =
        if (p.runId == in.graphRunId) true
        else {
          reject2(
            dataset,
            key,
            RejectCode.RunMismatch,
            s"record of run ${p.runId}, plan for ${in.graphRunId}",
            Some(p.runId),
            Some(row.payloadHash)
          )
          false
        }

      // ---- vertices: collect versions per ID, then keep IDs with exactly one distinct version ----
      val nodeVersions =
        scala.collection.mutable.LinkedHashMap.empty[String, Vector[(GraphNode, RowRef)]]
      rows(in.nodes).foreach {
        case Left(e) => reject(in.nodes.dataset, e)
        case Right(row) =>
          SparkExportRows.graphNode(row) match {
            case Left(e) => reject(in.nodes.dataset, e)
            case Right(n) =>
              if (runOk(in.nodes.dataset, row, n.nodeId, n.provenance))
                nodeVersions.update(
                  n.nodeId,
                  nodeVersions.getOrElse(n.nodeId, Vector.empty) :+ (n -> RowRef.of(row))
                )
          }
      }
      var collapsed = 0
      val nodes = scala.collection.mutable.Map.empty[String, NodeRow]
      nodeVersions.foreach { case (id, versions) =>
        val distinct = versions.map(_._1).distinct
        if (distinct.size > 1)
          versions.foreach { case (n, row) =>
            reject2(
              in.nodes.dataset,
              id,
              RejectCode.ConflictingDuplicate,
              s"${distinct.size} different records share vertex ID",
              Some(n.provenance.runId),
              Some(row.payloadHash)
            )
          }
        else {
          collapsed += versions.size - 1
          nodeRow(distinct.head) match {
            case Left(m) => reject2(
                in.nodes.dataset,
                id,
                RejectCode.MalformedRow,
                m,
                Some(distinct.head.provenance.runId),
                Some(versions.head._2.payloadHash)
              )
            case Right(nr) => nodes.update(id, nr)
          }
        }
      }

      // ---- supporting works (complete evidence lists of coauthor edges) ----
      // Kept whole per edge ID: each row is checked against the collaboration of the edge that
      // claims it (pair, window, run, policy) before it counts as evidence.
      val supporting: Map[String, Vector[(SupportingWork, RowRef)]] = {
        val src = in.supportingWork
        val m =
          scala.collection.mutable.Map.empty[String, Vector[(SupportingWork, RowRef)]]
        rows(src).foreach {
          case Left(e) => reject(src.dataset, e)
          case Right(row) =>
            SparkExportRows.supportingWork(row) match {
              case Left(e) => reject(src.dataset, e)
              case Right(s) =>
                if (runOk(src.dataset, row, s.edgeId, s.provenance))
                  m.update(s.edgeId, m.getOrElse(s.edgeId, Vector.empty) :+ (s -> RowRef.of(row)))
            }
        }
        m.toMap
      }
      // A refused supporting row is reported once, even when two candidates name its edge ID.
      val supportRowsRefused = scala.collection.mutable.Set.empty[String]
      def refuseSupportRow(s: SupportingWork, row: RowRef, code: String, detail: String): Unit =
        if (supportRowsRefused.add(row.location + "\u0000" + row.payloadHash))
          reject2(
            in.supportingWork.dataset,
            s.edgeId,
            code,
            detail,
            Some(s.runId),
            Some(row.payloadHash)
          )

      /**
       * The work -> year evidence of `scope`: only rows consistent with the edge's collaboration,
       * and only works whose consistent rows agree on one year. Every other row is refused.
       */
      def evidenceFor(scope: CoauthorEvidenceScope): Map[String, Int] = {
        val claimed = supporting.getOrElse(scope.coauthorEdgeId, Vector.empty)
        val consistent = claimed.filter { case (s, row) =>
          supportingRowMismatch(s, scope) match {
            case None => true
            case Some(why) =>
              refuseSupportRow(
                s,
                row,
                RejectCode.ContractViolation,
                s"supporting-work row for ${s.workId} does not belong to edge " +
                  s"${scope.coauthorEdgeId}: $why"
              )
              false
          }
        }
        consistent.groupBy(_._1.workId).flatMap { case (work, rs) =>
          val years = rs.map(_._1.year).distinct
          if (years.size == 1) Some(work -> years.head)
          else {
            rs.foreach { case (s, row) =>
              refuseSupportRow(
                s,
                row,
                RejectCode.ConflictingDuplicate,
                s"supporting-work rows give work $work the years ${years.sorted.mkString(",")}"
              )
            }
            None
          }
        }
      }

      // ---- relationships ----
      var notSelected = 0
      val relVersions =
        scala.collection.mutable.LinkedHashMap.empty[String, Vector[(Candidate, RowRef)]]
      def addRel(c: Candidate, row: SourceRow): Unit =
        relVersions.update(
          c.rel.id,
          relVersions.getOrElse(c.rel.id, Vector.empty) :+ (c -> RowRef.of(row))
        )

      rows(in.edges).foreach {
        case Left(e) => reject(in.edges.dataset, e)
        case Right(row) =>
          SparkExportRows.graphEdge(row) match {
            case Left(e) => reject(in.edges.dataset, e)
            case Right(e)
                if e.edgeType == GraphEdgeType.CoauthoredWith &&
                  in.coauthorSource != CoauthorSource.GraphEdges =>
              notSelected += 1
            case Right(e) =>
              if (runOk(in.edges.dataset, row, e.edgeId, e.provenance))
                edgeRow(e) match {
                  case Left(m) => reject2(
                      in.edges.dataset,
                      e.edgeId,
                      RejectCode.MalformedRow,
                      m,
                      Some(e.provenance.runId),
                      Some(row.payloadHash)
                    )
                  case Right(rel) if e.edgeType == GraphEdgeType.CoauthoredWith =>
                    graphEdgeCoauthorScope(e) match {
                      case Left(m) =>
                        reject2(
                          in.edges.dataset,
                          e.edgeId,
                          RejectCode.MissingEvidence,
                          m,
                          Some(e.provenance.runId),
                          Some(row.payloadHash)
                        )
                      case Right((works, scope)) =>
                        addRel(
                          Candidate(
                            rel,
                            in.edges.dataset,
                            works,
                            e.properties.get("jointPublicationCount").map(_.toLong),
                            Some(scope),
                            e.provenance
                          ),
                          row
                        )
                    }
                  case Right(rel) =>
                    addRel(
                      Candidate(rel, in.edges.dataset, Vector.empty, None, None, e.provenance),
                      row
                    )
                }
          }
      }
      rows(in.coauthorEdges).foreach {
        case Left(e) => reject(in.coauthorEdges.dataset, e)
        case Right(row) =>
          SparkExportRows.coauthorEdge(row) match {
            case Left(e) => reject(in.coauthorEdges.dataset, e)
            case Right(_) if in.coauthorSource != CoauthorSource.CoauthorEdges => notSelected += 1
            case Right(e) =>
              if (runOk(in.coauthorEdges.dataset, row, e.edgeId, e.provenance))
                coauthorRow(e, in.sparkRunDirectory) match {
                  case Left(m) =>
                    reject2(
                      in.coauthorEdges.dataset,
                      e.edgeId,
                      RejectCode.MissingEvidence,
                      m,
                      Some(e.provenance.runId),
                      Some(row.payloadHash)
                    )
                  case Right(rel) =>
                    addRel(
                      Candidate(
                        rel,
                        in.coauthorEdges.dataset,
                        e.representativeWorkIds,
                        Some(e.jointPublicationCount),
                        Some(coauthorScope(e)),
                        e.provenance
                      ),
                      row
                    )
                }
          }
      }

      if (overLimit) Left(s"input exceeds maxRecords ${in.maxRecords}; refusing a partial plan")
      else {
        val rels = Vector.newBuilder[RelationshipRow]
        relVersions.foreach { case (id, versions) =>
          val distinct = versions.map(_._1.rel).distinct
          val (first, firstRow) = versions.head
          def rej(code: String, detail: String): Unit =
            reject2(
              first.dataset,
              id,
              code,
              detail,
              Some(first.provenance.runId),
              Some(firstRow.payloadHash)
            )
          if (distinct.size > 1)
            versions.foreach { case (c, row) =>
              reject2(
                c.dataset,
                id,
                RejectCode.ConflictingDuplicate,
                s"${distinct.size} different records share relationship ID",
                Some(c.provenance.runId),
                Some(row.payloadHash)
              )
            }
          else {
            collapsed += versions.size - 1
            val rel = first.rel
            val labels = GraphEdgeType.fromWire(rel.relType).flatMap(endpointLabels)
            val startLabel = nodes.get(rel.startId).map(_.label)
            val endLabel = nodes.get(rel.endId).map(_.label)
            val missingWorks = first.evidenceWorks.filterNot(w =>
              nodes.get(w).exists(_.label == GraphNodeType.Work.wire)
            )
            val supportProblem: Option[String] =
              for {
                scope <- first.scope
                problem <- {
                  val cid = scope.coauthorEdgeId
                  val works = evidenceFor(scope)
                  val years = works.values
                  if (works.isEmpty)
                    Some(
                      s"no supporting-work rows for $cid that name its pair, window " +
                        s"${scope.window.startYear}-${scope.window.endYear}, run and policy"
                    )
                  else if (first.jointCount.exists(_ != works.size.toLong))
                    Some(
                      s"jointPublicationCount ${first.jointCount.getOrElse(0L)} != ${works.size} supporting works"
                    )
                  else if (!first.evidenceWorks.forall(works.contains))
                    Some("a representative work is not a supporting work")
                  else if (
                    years.min != scope.firstCollaborationYear ||
                    years.max != scope.lastCollaborationYear
                  )
                    Some(
                      s"collaboration years ${scope.firstCollaborationYear}-" +
                        s"${scope.lastCollaborationYear} != supporting-work years " +
                        s"${years.min}-${years.max}"
                    )
                  else None
                }
              } yield problem
            if (startLabel.isEmpty || endLabel.isEmpty)
              rej(
                RejectCode.MissingEndpoint,
                s"endpoint not loaded: ${Vector(rel.startId, rel.endId).filterNot(nodes.contains).mkString(",")}"
              )
            else if (
              labels.exists { case (from, to) =>
                !from.contains(startLabel.get) || !to.contains(endLabel.get)
              }
            )
              rej(
                RejectCode.MissingEndpoint,
                s"${rel.relType} cannot connect ${startLabel.get} to ${endLabel.get}"
              )
            else if (rel.relType == GraphEdgeType.CoauthoredWith.wire && missingWorks.nonEmpty)
              rej(
                RejectCode.MissingEvidence,
                s"representative works not loaded as Work vertices: ${missingWorks.mkString(",")}"
              )
            else if (supportProblem.isDefined) rej(RejectCode.MissingEvidence, supportProblem.get)
            else rels += rel
          }
        }
        val relationships = rels.result()
        build(
          in,
          nodes.values.toVector,
          relationships,
          collapsed,
          notSelected,
          rejected,
          rejects.result()
        )
      }
    }

  private def chunk[A](
      prefix: String,
      rows: Vector[A],
      per: Int
  )(id: A => String)(render: Vector[A] => Either[String, String])
      : Either[String, Vector[CsvFile]] = {
    val sorted = rows.sortBy(id)(IdOrdering)
    sorted.grouped(per).zipWithIndex.foldLeft[Either[
      String,
      Vector[CsvFile]
    ]](Right(Vector.empty)) {
      case (acc, (group, i)) => acc.flatMap(fs =>
          render(group).map(c => fs :+ CsvFile(f"$prefix-$i%05d.csv", group.size, c))
        )
    }
  }

  private def build(
      in: NeptunePlanInput,
      nodes: Vector[NodeRow],
      rels: Vector[RelationshipRow],
      collapsed: Int,
      notSelected: Int,
      rejected: Int,
      rejects: Vector[RejectedRecord]
  ): Either[String, NeptuneLoadPlan] = {
    val byLabel = nodes.groupBy(_.label).toVector.sortBy(_._1)(IdOrdering)
    val byType = rels.groupBy(_.relType).toVector.sortBy(_._1)(IdOrdering)
    for {
      nodeFiles <- byLabel.foldLeft[Either[String, Vector[CsvFile]]](Right(Vector.empty)) {
        case (acc, (label, rs)) =>
          acc.flatMap(fs =>
            chunk(s"nodes/$label", rs, in.rowsPerFile)(_.id)(OpenCypherCsv.nodes).map(fs ++ _)
          )
      }
      relFiles <- byType.foldLeft[Either[String, Vector[CsvFile]]](Right(Vector.empty)) {
        case (acc, (t, rs)) =>
          acc.flatMap(fs =>
            chunk(
              s"relationships/$t",
              rs,
              in.rowsPerFile
            )(_.id)(OpenCypherCsv.relationships).map(fs ++ _)
          )
      }
    } yield {
      val all = nodeFiles ++ relFiles
      val planHash = Hashing.digest(
        "scholarchain:neptune-load-plan:v1",
        Vector(
          Hashing.str(in.graphRunId),
          Hashing.str(in.coauthorSource.wire),
          Hashing.seq(all.map(f => s"${f.path}\t${f.contentHash}"))
        )
      )
      val stats = PlanStats(
        byLabel.map { case (l, rs) => l -> rs.size }.toMap,
        byType.map { case (t, rs) => t -> rs.size }.toMap,
        collapsed,
        notSelected,
        rejected
      )
      val manifest = ujson.Obj(
        "schemaVersion" -> PlanSchemaVersion,
        "graphRunId" -> in.graphRunId,
        "planHash" -> planHash,
        "format" -> "opencypher",
        "coauthorSource" -> in.coauthorSource.wire,
        "sparkRunDirectory" -> in.sparkRunDirectory.uri,
        "files" -> ujson.Arr.from(all.map(f =>
          ujson.Obj("path" -> f.path, "rows" -> f.rows, "contentHash" -> f.contentHash)
        )),
        "stats" -> ujson.Obj(
          "nodesByLabel" -> ujson.Obj.from(stats.nodesByLabel.toVector.sortBy(_._1).map {
            case (k, v) => k -> ujson.Num(v.toDouble)
          }),
          "relationshipsByType" ->
            ujson.Obj.from(stats.relationshipsByType.toVector.sortBy(_._1).map { case (k, v) =>
              k -> ujson.Num(v.toDouble)
            }),
          "duplicatesCollapsed" -> collapsed,
          "coauthorRowsNotSelected" -> notSelected,
          "rejected" -> rejected
        ),
        "invariants" -> ujson.Arr(
          "vertex and relationship IDs are the core stable IDs from the Spark export, never regenerated",
          "COAUTHORED_WITH is stored once per window in canonical order (researcherA < researcherB)",
          "every relationship endpoint is a vertex of this plan; every COAUTHORED_WITH representative work is a Work vertex",
          "a window's coauthor edges are loaded whether or not their endpoints have researcher-metrics rows"
        )
      )
      NeptuneLoadPlan(
        in.graphRunId,
        planHash,
        nodeFiles,
        relFiles,
        stats,
        rejects.sortBy(r =>
          (r.dataset, r.recordKey, r.codes.mkString(","), r.payloadHash.getOrElse(""))
        )(
          Ordering.Tuple4(IdOrdering, IdOrdering, IdOrdering, IdOrdering)
        ),
        ujson.write(manifest, indent = 2)
      )
    }
  }
}
