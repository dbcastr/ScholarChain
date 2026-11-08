package scholarchain.storage.rows

import scala.util.control.NonFatal

import scholarchain.core.ids.{
  ChunkId, ContentHash, CoauthorEdgeId, IdOrdering, ResearcherId, WorkId
}
import scholarchain.core.json.{CodecError, CoreJson}
import scholarchain.core.model.{
  CoauthorEdge,
  GraphEdge,
  GraphNode,
  Provenance,
  ResearcherMetrics,
  SourceSnapshot,
  SourceType,
  TimeWindow
}
import scholarchain.core.validation.{Checks, Validator, ViolationCode}
import scholarchain.storage.common.RejectCode
import upickle.default.Reader

/** A researcher-metrics row: the core record plus the two export-only columns. */
final case class MetricsRow(
    metrics: ResearcherMetrics,
    communitySize: Option[Long],
    graphPolicyVersion: String
)

/**
 * One semantic-context text unit from Spark's `semantic-summaries` dataset. There is no `core`
 * record for it; [[SparkExportRows.semanticSummary]] checks the chunk ID formula, the text hash,
 * the window, and the provenance.
 */
final case class SemanticSummary(
    chunkId: String,
    entityId: String,
    text: String,
    textHash: String,
    summaryVersion: String,
    metricVersion: String,
    evidenceRefs: Vector[String],
    window: Option[TimeWindow],
    runId: String,
    provenance: Provenance,
    documentType: String
)

/** One row of `supporting-work-ids`: the complete work list a coauthor edge points at. */
final case class SupportingWork(
    edgeId: String,
    researcherA: String,
    researcherB: String,
    workId: String,
    year: Int,
    window: TimeWindow,
    runId: String,
    provenance: Provenance
)

/**
 * Decoders for the Spark export row schemas (modules/spark `exports/Rows.scala`, schema versions
 * graph-node-v1, graph-edge-v1, coauthor-edge-v1, researcher-metrics-v2, semantic-summary-v1,
 * supporting-work-v1). This is a data contract mirrored here, not a compile-time dependency.
 *
 * `researcher-metrics-v2` carries the six completeness fields of `core` ResearcherMetrics
 * (`unexpandedTeamWorkCount`, `unexpandedTeamWorkIds`, `unexpandedCoauthorOccurrences`,
 * `pairExpansionLimit`, `degreeMeasuresComplete`, `structuralMeasuresComplete`). They are required
 * like every other field: a row without them, with a JSON null flag or count, or with schema
 * `researcher-metrics-v1` is rejected, never read as complete.
 *
 * Every decoder is strict: unknown fields, missing fields, wrong JSON types, and partition columns
 * missing from the record are MALFORMED_ROW; a missing or null provenance is MISSING_PROVENANCE; a
 * top-level `runId` different from `provenance.runId` is RUN_MISMATCH; and the rebuilt `core`
 * record must pass its `core` validator (CONTRACT_VIOLATION, or MISSING_PROVENANCE when the
 * validator says so). Nothing is defaulted.
 */
object SparkExportRows {
  val SemanticSummarySchema = "semantic-summary-v1"
  val SupportingWorkSchema = "supporting-work-v1"

  /** Spark's `documentType` values (modules/spark `semantic/Summaries.scala`). */
  val DocumentTypes: Vector[String] =
    Vector(
      "researcher-profile",
      "community-summary",
      "collaboration-path",
      "work-summary",
      "topic-summary"
    )

  private val ProvKeys =
    Set("sources", "sourceRecordIds", "runId", "producer", "producerVersion", "contentHash")

  private def keyOf(row: SourceRow, field: String): String =
    row.value.objOpt.flatMap(_.get(field)).flatMap(_.strOpt).getOrElse(row.location)

  private def runOf(row: SourceRow): Option[String] =
    row.value.objOpt.flatMap(_.get("runId")).flatMap(_.strOpt)

  private def err(row: SourceRow, key: String, code: String, detail: String): RowError =
    RowError(key, Vector(code), detail, runOf(row), Some(row.payloadHash))

  /** Exactly these keys must be present (values may be JSON null only where the row allows). */
  private def shape(row: SourceRow, key: String, keys: Set[String]): Either[RowError, ujson.Obj] =
    row.value match {
      case o: ujson.Obj =>
        val present = o.value.keySet.toSet
        val provenanceMissing =
          !present.contains("provenance") || o.value.get("provenance").exists(_.isNull)
        if (keys.contains("provenance") && provenanceMissing)
          Left(err(row, key, RejectCode.MissingProvenance, "row has no provenance"))
        else if (present != keys) {
          val unknown = (present -- keys).toVector.sorted
          val missing = (keys -- present).toVector.sorted
          Left(
            err(
              row,
              key,
              RejectCode.MalformedRow,
              s"unknown fields [${unknown.mkString(",")}], missing fields [${missing.mkString(",")}]"
            )
          )
        } else Right(o)
      case _ => Left(err(row, key, RejectCode.MalformedRow, "row is not a JSON object"))
    }

  /** ProvRow (sources as `<type>/<snapshot>` strings) to the core Provenance JSON shape. */
  private def provenanceJson(
      row: SourceRow,
      key: String,
      v: ujson.Value
  ): Either[RowError, ujson.Value] =
    v match {
      case o: ujson.Obj if o.value.keySet.toSet == ProvKeys =>
        val sources = o.value("sources").arrOpt.map(_.toVector)
        sources match {
          case None =>
            Left(err(row, key, RejectCode.MissingProvenance, "provenance.sources is not a list"))
          case Some(ss) =>
            val parsed = ss.map { s =>
              s.strOpt.flatMap { str =>
                val slash = str.indexOf('/')
                if (slash <= 0) None
                else
                  SourceType
                    .fromWire(str.substring(0, slash))
                    .map(t => ujson.Obj("source" -> t.wire, "snapshot" -> str.substring(slash + 1)))
              }
            }
            if (parsed.exists(_.isEmpty))
              Left(err(
                row,
                key,
                RejectCode.MissingProvenance,
                "provenance.sources entry is not <sourceType>/<snapshot>"
              ))
            else {
              val out = ujson.Obj()
              out.value.update("sources", ujson.Arr.from(parsed.flatten))
              Vector(
                "sourceRecordIds",
                "runId",
                "producer",
                "producerVersion",
                "contentHash"
              ).foreach(k =>
                out.value.update(k, o.value(k))
              )
              Right(out)
            }
        }
      case _ => Left(err(
          row,
          key,
          RejectCode.MissingProvenance,
          "provenance does not have the ProvRow fields"
        ))
    }

  private def decodeCore[A](row: SourceRow, key: String, json: ujson.Value)(implicit
      r: Reader[A],
      v: Validator[A]
  ): Either[RowError, A] =
    CoreJson.decodeValue[A](json).left.map {
      case CodecError.Malformed(m) => err(row, key, RejectCode.MalformedRow, m)
      case CodecError.Invalid(vs) =>
        val codes =
          if (vs.exists(_.code == ViolationCode.MissingProvenance))
            Vector(RejectCode.MissingProvenance)
          else Vector(RejectCode.ContractViolation)
        RowError(
          key,
          codes,
          vs.map(x => s"${x.path}=${x.code}").distinct.sorted.mkString(","),
          runOf(row),
          Some(row.payloadHash)
        )
    }

  private def sameRun(
      row: SourceRow,
      key: String,
      o: ujson.Obj,
      provRun: String
  ): Either[RowError, Unit] =
    o.value("runId").strOpt match {
      case Some(r) if r == provRun => Right(())
      case Some(r) =>
        Left(err(row, key, RejectCode.RunMismatch, s"row runId $r != provenance.runId $provRun"))
      case None => Left(err(row, key, RejectCode.MalformedRow, "runId is not a string"))
    }

  private def guard[A](
      row: SourceRow,
      key: String
  )(body: => Either[RowError, A]): Either[RowError, A] =
    try body
    catch {
      case NonFatal(e) => Left(err(
          row,
          key,
          RejectCode.MalformedRow,
          s"${e.getClass.getSimpleName}: ${e.getMessage}"
        ))
    }

  private def build(o: ujson.Obj, keys: Vector[String], prov: ujson.Value): ujson.Obj = {
    val out = ujson.Obj()
    keys.foreach(k => out.value.update(k, o.value(k)))
    out.value.update("provenance", prov)
    out
  }

  def graphNode(row: SourceRow): Either[RowError, GraphNode] = {
    val key = keyOf(row, "nodeId")
    guard(row, key) {
      for {
        o <- shape(
          row,
          key,
          Set("schemaVersion", "nodeId", "nodeType", "properties", "runId", "provenance")
        )
        prov <- provenanceJson(row, key, o.value("provenance"))
        node <- decodeCore[GraphNode](
          row,
          key,
          build(o, Vector("schemaVersion", "nodeId", "nodeType", "properties"), prov)
        )
        _ <- sameRun(row, key, o, node.provenance.runId)
      } yield node
    }
  }

  def graphEdge(row: SourceRow): Either[RowError, GraphEdge] = {
    val key = keyOf(row, "edgeId")
    guard(row, key) {
      for {
        o <- shape(
          row,
          key,
          Set(
            "schemaVersion",
            "edgeId",
            "edgeType",
            "fromId",
            "toId",
            "policyVersion",
            "sourceEvidence",
            "properties",
            "runId",
            "provenance"
          )
        )
        prov <- provenanceJson(row, key, o.value("provenance"))
        edge <- decodeCore[GraphEdge](
          row,
          key,
          build(
            o,
            Vector(
              "schemaVersion",
              "edgeId",
              "edgeType",
              "fromId",
              "toId",
              "policyVersion",
              "sourceEvidence",
              "properties"
            ),
            prov
          )
        )
        _ <- sameRun(row, key, o, edge.provenance.runId)
      } yield edge
    }
  }

  def coauthorEdge(row: SourceRow): Either[RowError, CoauthorEdge] = {
    val key = keyOf(row, "edgeId")
    val fields = Vector(
      "schemaVersion",
      "edgeId",
      "researcherA",
      "researcherB",
      "windowStartYear",
      "windowEndYear",
      "policyVersion",
      "jointPublicationCount",
      "firstCollaborationYear",
      "lastCollaborationYear",
      "representativeWorkIds",
      "supportingWorkIdsRef"
    )
    guard(row, key) {
      for {
        o <- shape(row, key, fields.toSet ++ Set("runId", "provenance"))
        prov <- provenanceJson(row, key, o.value("provenance"))
        edge <- decodeCore[CoauthorEdge](row, key, build(o, fields, prov))
        _ <- sameRun(row, key, o, edge.provenance.runId)
      } yield edge
    }
  }

  def researcherMetrics(row: SourceRow): Either[RowError, MetricsRow] = {
    val key = keyOf(row, "researcherId")
    val fields = Vector(
      "schemaVersion",
      "researcherId",
      "windowStartYear",
      "windowEndYear",
      "metricVersion",
      "publicationCount",
      "distinctCoauthorCount",
      "totalCoauthorOccurrences",
      "averageCoauthorsPerPaper",
      "maximumCoauthorsOnOnePaper",
      "maximumTeamWorkIds",
      "weightedDegree",
      "componentId",
      "componentSize",
      "communityId",
      "bridgeMetricName",
      "bridgeScore",
      "coreness",
      "unexpandedTeamWorkCount",
      "unexpandedTeamWorkIds",
      "unexpandedCoauthorOccurrences",
      "pairExpansionLimit",
      "degreeMeasuresComplete",
      "structuralMeasuresComplete"
    )
    guard(row, key) {
      for {
        o <- shape(
          row,
          key,
          fields.toSet ++ Set("communitySize", "graphPolicyVersion", "runId", "provenance")
        )
        _ <- completenessTypes(row, key, o)
        prov <- provenanceJson(row, key, o.value("provenance"))
        m <- decodeCore[ResearcherMetrics](row, key, build(o, fields, prov))
        _ <- sameRun(row, key, o, m.provenance.runId)
        size <- o.value("communitySize") match {
          case ujson.Null => Right(None)
          case ujson.Num(n) if n >= 1 && n == math.rint(n) => Right(Some(n.toLong))
          case other => Left(err(row, key, RejectCode.MalformedRow, s"communitySize $other"))
        }
        gpv <- o.value("graphPolicyVersion").strOpt
          .filter(scholarchain.core.ids.VersionLabel.isValid)
          .toRight(err(
            row,
            key,
            RejectCode.MalformedRow,
            "graphPolicyVersion is not a version label"
          ))
        _ <-
          if (size.isDefined == m.communityId.isDefined) Right(())
          else Left(err(
            row,
            key,
            RejectCode.ContractViolation,
            "communitySize and communityId must be set together"
          ))
      } yield MetricsRow(m, size, gpv)
    }
  }

  /**
   * JSON types of the `researcher-metrics-v2` completeness fields, checked before the `core` read:
   * uPickle reads a string `"true"` as a boolean and a string `"1"` as a number, so without this a
   * mistyped flag or count could pass. Counts are integral JSON numbers, the work IDs a list of
   * strings, `pairExpansionLimit` an integral number or null, and the flags JSON booleans. A null
   * anywhere but `pairExpansionLimit` is refused here too.
   */
  private def completenessTypes(
      row: SourceRow,
      key: String,
      o: ujson.Obj
  ): Either[RowError, Unit] = {
    def integral(v: ujson.Value): Boolean = v match {
      case ujson.Num(n) => n == math.rint(n) && !n.isInfinite
      case _ => false
    }
    def describe(v: ujson.Value): String = v match {
      case ujson.Null => "null"
      case ujson.Str(_) => "string"
      case ujson.Num(_) => "number"
      case ujson.Bool(_) => "boolean"
      case ujson.Arr(_) => "array"
      case _ => "object"
    }
    val checks: Vector[(String, ujson.Value => Boolean)] = Vector(
      "unexpandedTeamWorkCount" -> integral,
      "unexpandedTeamWorkIds" -> (v => v.arrOpt.exists(_.forall(_.strOpt.isDefined))),
      "unexpandedCoauthorOccurrences" -> integral,
      "pairExpansionLimit" -> (v => v.isNull || integral(v)),
      "degreeMeasuresComplete" -> (v => v.boolOpt.isDefined),
      "structuralMeasuresComplete" -> (v => v.boolOpt.isDefined)
    )
    val bad = checks.collect {
      case (k, ok) if !ok(o.value(k)) => s"$k=${describe(o.value(k))}"
    }
    if (bad.isEmpty) Right(())
    else Left(err(
      row,
      key,
      RejectCode.MalformedRow,
      s"completeness fields of the wrong JSON type: [${bad.mkString(",")}]"
    ))
  }

  private def provenanceValidator: Validator[Provenance] =
    Validator[Provenance](Set.empty) { p =>
      val c = new Checks
      Provenance.check(c, "provenance", p)
      c.result
    }

  private def readProvenance(
      row: SourceRow,
      key: String,
      v: ujson.Value
  ): Either[RowError, Provenance] =
    provenanceJson(row, key, v).flatMap { pj =>
      val p = upickle.default.read[Provenance](pj)
      val vs = provenanceValidator.validate(p)
      if (vs.isEmpty) Right(p)
      else Left(RowError(
        key,
        Vector(RejectCode.MissingProvenance),
        vs.map(x => s"${x.path}=${x.code}").mkString(","),
        runOf(row),
        Some(row.payloadHash)
      ))
    }

  private def optInt(v: ujson.Value): Either[String, Option[Int]] = v match {
    case ujson.Null => Right(None)
    case ujson.Num(n) if n == math.rint(n) && math.abs(n) < 1e9 => Right(Some(n.toInt))
    case other => Left(s"not an integer: $other")
  }

  private def int(v: ujson.Value): Either[String, Int] =
    optInt(v).flatMap(_.toRight("null integer"))

  private def strings(v: ujson.Value): Either[String, Vector[String]] =
    v.arrOpt match {
      case Some(a) if a.forall(_.strOpt.isDefined) => Right(a.toVector.map(_.str))
      case _ => Left("not a list of strings")
    }

  def semanticSummary(row: SourceRow): Either[RowError, SemanticSummary] = {
    val key = keyOf(row, "chunkId")
    val keys = Set(
      "schemaVersion",
      "chunkId",
      "entityId",
      "text",
      "textHash",
      "summaryVersion",
      "metricVersion",
      "evidenceRefs",
      "windowStartYear",
      "windowEndYear",
      "runId",
      "provenance",
      "documentType"
    )
    def bad(code: String, d: String) = Left(err(row, key, code, d))
    guard(row, key) {
      shape(row, key, keys).flatMap { o =>
        def s(k: String): Option[String] = o.value(k).strOpt
        readProvenance(row, key, o.value("provenance")).flatMap { prov =>
          (for {
            ws <- optInt(o.value("windowStartYear"))
            we <- optInt(o.value("windowEndYear"))
            refs <- strings(o.value("evidenceRefs"))
          } yield (ws, we, refs)) match {
            case Left(m) => bad(RejectCode.MalformedRow, m)
            case Right((ws, we, refs)) =>
              val strs = Vector(
                "schemaVersion",
                "chunkId",
                "entityId",
                "text",
                "textHash",
                "summaryVersion",
                "metricVersion",
                "runId",
                "documentType"
              )
              if (strs.exists(k => s(k).isEmpty))
                bad(RejectCode.MalformedRow, "a string field is not a string")
              else if (s("schemaVersion").get != SemanticSummarySchema)
                bad(RejectCode.ContractViolation, s"schemaVersion ${s("schemaVersion").get}")
              else if (!DocumentTypes.contains(s("documentType").get))
                bad(RejectCode.ContractViolation, s"unknown documentType ${s("documentType").get}")
              else if (ContentHash.ofText(s("text").get) != s("textHash").get)
                bad(RejectCode.ContractViolation, "textHash does not match text")
              else if (
                !ChunkId.of(
                  s("entityId").get,
                  s("summaryVersion").get,
                  s("documentType").get,
                  None,
                  s("textHash").get
                )
                  .contains(s("chunkId").get)
              ) bad(RejectCode.ContractViolation, "chunkId does not match the core ChunkId formula")
              else if (ws.isDefined != we.isDefined)
                bad(RejectCode.ContractViolation, "window start and end must be set together")
              else if (ws.zip(we).exists { case (a, b) => a > b })
                bad(RejectCode.ContractViolation, "window start > end")
              else if (refs != IdOrdering.canonicalSet(refs))
                bad(RejectCode.ContractViolation, "evidenceRefs not canonical")
              else if (s("runId").get != prov.runId)
                bad(RejectCode.RunMismatch, "row runId != provenance.runId")
              else if (!prov.contentHash.contains(s("textHash").get))
                bad(RejectCode.MissingProvenance, "provenance.contentHash must be the text hash")
              else
                Right(
                  SemanticSummary(
                    s("chunkId").get,
                    s("entityId").get,
                    s("text").get,
                    s("textHash").get,
                    s("summaryVersion").get,
                    s("metricVersion").get,
                    refs,
                    ws.zip(we).map { case (a, b) => TimeWindow(a, b) },
                    s("runId").get,
                    prov,
                    s("documentType").get
                  )
                )
          }
        }
      }
    }
  }

  def supportingWork(row: SourceRow): Either[RowError, SupportingWork] = {
    val key = keyOf(row, "edgeId")
    val keys = Set(
      "schemaVersion",
      "edgeId",
      "researcherA",
      "researcherB",
      "workId",
      "year",
      "runId",
      "provenance",
      "windowStartYear",
      "windowEndYear"
    )
    guard(row, key) {
      shape(row, key, keys).flatMap { o =>
        readProvenance(row, key, o.value("provenance")).flatMap { prov =>
          def s(k: String) = o.value(k).strOpt.getOrElse("")
          (for {
            y <- int(o.value("year"))
            ws <- int(o.value("windowStartYear"))
            we <- int(o.value("windowEndYear"))
          } yield (y, ws, we)) match {
            case Left(m) => Left(err(row, key, RejectCode.MalformedRow, m))
            case Right((y, ws, we)) =>
              val problems = Vector(
                (s("schemaVersion") != SupportingWorkSchema) -> "schemaVersion",
                !CoauthorEdgeId.isValid(s("edgeId")) -> "edgeId",
                !ResearcherId.isValid(s("researcherA")) -> "researcherA",
                !ResearcherId.isValid(s("researcherB")) -> "researcherB",
                !(IdOrdering.compare(s("researcherA"), s("researcherB")) < 0) -> "pair order",
                !WorkId.isValid(s("workId")) -> "workId",
                !(ws <= we && y >= ws && y <= we) -> "year outside window",
                (s("runId") != prov.runId) -> "runId"
              ).collect { case (true, what) => what }
              if (problems.nonEmpty)
                Left(err(row, key, RejectCode.ContractViolation, problems.mkString(",")))
              else Right(SupportingWork(
                s("edgeId"),
                s("researcherA"),
                s("researcherB"),
                s("workId"),
                y,
                TimeWindow(ws, we),
                prov.runId,
                prov
              ))
          }
        }
      }
    }
  }

  /** Re-exported so loaders can build rows in tests from core records without Spark. */
  def sourceKey(s: SourceSnapshot): String = Provenance.sourceKey(s)
}
