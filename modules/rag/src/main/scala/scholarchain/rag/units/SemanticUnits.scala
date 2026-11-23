package scholarchain.rag.units

import scholarchain.core.ids.{IdOrdering, RunId, WorkId}
import scholarchain.core.model.{Provenance, RunManifest, SourceSnapshot, SourceType}
import scholarchain.core.validation.Validator
import scholarchain.rag.chunk.{AbstractPermission, ChunkingPolicy}
import scholarchain.rag.render.{RenderInput, RenderProvenance, Rendering, Templates}
import scholarchain.rag.text.{ExactMetricGuard, MetricFinding}
import scholarchain.storage.embedding.TextUnit
import scholarchain.storage.rows.SemanticSummary

/** Where a unit's text came from; decides which exact-metric check applies. */
sealed abstract class UnitOrigin(val wire: String) extends Product with Serializable
object UnitOrigin {

  /** A rag template rendering (template text checked with literals masked). */
  case object Rendered extends UnitOrigin("rendered")

  /** A chunk of permitted source text (an abstract); its numbers are source data. */
  case object SourceChunk extends UnitOrigin("source-chunk")

  /** A text produced elsewhere (a Spark semantic summary), scanned as a whole. */
  case object External extends UnitOrigin("external")
}

/**
 * A storage `TextUnit` that passed rag's checks: the `core` provenance contract, the unit contract,
 * and the exact-metric rule for its origin. Only the factories in [[SemanticUnits]] create one, so
 * the embedding pipeline cannot be handed an unchecked text.
 */
final class PreparedUnit private[units] (val unit: TextUnit, val origin: UnitOrigin) {
  override def toString: String = s"PreparedUnit(${unit.chunkId}, ${origin.wire})"
}

/** A refused input, with the reject code and the reasons. */
final case class UnitReject(key: String, code: String, reasons: Vector[String])

object UnitRejectCode {
  val MissingProvenance = "MISSING_PROVENANCE"
  val RenderFailed = "RENDER_FAILED"
  val ContractViolation = "CONTRACT_VIOLATION"
  val ExactMetricInText = "EXACT_METRIC_IN_TEXT"
  val AbstractNotPermitted = "ABSTRACT_NOT_PERMITTED"
  val ChunkingFailed = "CHUNKING_FAILED"
}

/**
 * The rag embedding run: its `core` run ID (`RunId.of("rag-embedding", ...)`) with the graph run it
 * renders from as input run, the dataset snapshots, and parameters that pin the template set,
 * chunking policy, text normalization, exact-metric guard and embedding model version. Every unit
 * of the run carries this run ID in its provenance.
 */
final case class RagRun(runId: String, graphRunId: String)

object RagRun {
  val Stage = "rag-embedding"

  /** The run parameters that pin every text-producing policy and the embedding model version. */
  def parameters(modelVersion: String): Map[String, String] =
    Map(
      "templateSet" -> Templates.TemplateSetVersion,
      "chunkingPolicy" -> ChunkingPolicy.AbstractV1.policyVersion,
      "abstractPermission" -> AbstractPermission.Current.policyVersion,
      "textNormalization" -> scholarchain.rag.text.TextNormalization.Version,
      "exactMetricGuard" -> ExactMetricGuard.PolicyVersion,
      "embeddingModelVersion" -> modelVersion
    )

  /**
   * The run parameters plus `extra` (for example the embedding selection record of
   * `scholarchain.rag.selection.SelectionOutcome.manifestParameters`). An extra key that collides
   * with a base parameter is refused, never overwritten. With no extra parameters the result is
   * exactly [[parameters]], so a run without a selection keeps its run ID.
   */
  def allParameters(
      modelVersion: String,
      extra: Map[String, String]
  ): Either[String, Map[String, String]] = {
    val base = parameters(modelVersion)
    val clash = extra.keySet.intersect(base.keySet).toVector.sorted(IdOrdering)
    if (clash.nonEmpty) Left("extra run parameters collide with " + clash.mkString(","))
    else Right(base ++ extra)
  }

  def of(
      codeVersion: String,
      configHash: String,
      graphRunId: String,
      snapshots: Vector[(SourceType, String)],
      modelVersion: String,
      attempt: Int,
      extraParameters: Map[String, String] = Map.empty
  ): Either[String, RagRun] =
    if (!RunId.isValid(graphRunId)) Left(s"graph run ID '$graphRunId' is malformed")
    else
      allParameters(modelVersion, extraParameters).flatMap(ps =>
        RunId
          .of(Stage, codeVersion, configHash, snapshots, Vector(graphRunId), ps, attempt)
          .map(RagRun(_, graphRunId))
      )

  /**
   * The immutable `core` run manifest of the run [[of]] identifies (same stage, inputs and
   * parameters, so `manifest.runId` equals `of(...).runId`). It is validated by the `core` manifest
   * validator, which requires at least one dataset snapshot: a run without provenance of its
   * sources is refused, never defaulted.
   */
  def manifest(
      codeVersion: String,
      configHash: String,
      graphRunId: String,
      snapshots: Vector[(SourceType, String)],
      modelVersion: String,
      attempt: Int,
      extraParameters: Map[String, String] = Map.empty
  ): Either[String, RunManifest] =
    for {
      run <- of(
        codeVersion,
        configHash,
        graphRunId,
        snapshots,
        modelVersion,
        attempt,
        extraParameters
      )
      ps <- allParameters(modelVersion, extraParameters)
      m <- RunManifest.create(
        Stage,
        codeVersion,
        configHash,
        snapshots.map { case (t, d) => SourceSnapshot(t, d) },
        Vector(graphRunId),
        ps,
        attempt
      )
      _ <- Validator.validate(m)(RunManifest.validator) match {
        case Vector() => Right(())
        case vs => Left("run manifest: " + vs.map(v => s"${v.path}=${v.code}").mkString(","))
      }
      _ <-
        if (m.runId == run.runId) Right(())
        else Left(s"run manifest ID ${m.runId} differs from the run ID ${run.runId}")
    } yield m
}

/** A permitted abstract (or other long source text) of one work. */
final case class AbstractInput(
    workId: String,
    source: SourceType,
    text: String,
    provenance: RenderProvenance
)

/**
 * Factories from rag inputs to prepared storage text units.
 *
 * Provenance of every unit (records without provenance are rejected, not defaulted):
 *   - `sources` and `sourceRecordIds`: the input's [[RenderProvenance]] (canonical order);
 *   - `runId`: the rag run; `producer`: `rag.render` (renderings), `rag.chunk` (source chunks) or
 *     the original producer (external units, whose provenance is kept as written);
 *   - `producerVersion`: the template ID or chunking policy version;
 *   - `contentHash`: the text hash (set by storage's `TextUnit.of`).
 */
object SemanticUnits {
  val RenderProducer = "rag.render"
  val ChunkProducer = "rag.chunk"
  val AbstractDocumentType = "paper-abstract"

  private def provenance(
      p: RenderProvenance,
      runId: String,
      producer: String,
      version: String
  ): Provenance =
    Provenance.canonical(p.sources, p.sourceRecordIds, runId, producer, version, None)

  private def keyOf(r: Rendering): String = s"${r.template.documentType}/${r.entityId}"

  /** A rendering as a prepared unit. */
  def fromRendering(run: RagRun, r: Rendering): Either[UnitReject, PreparedUnit] = {
    val key = keyOf(r)
    val provErrs = RenderProvenance.validate(r.provenance)
    val findings = ExactMetricGuard.checkRendered(r.text)
    if (provErrs.nonEmpty) Left(UnitReject(key, UnitRejectCode.MissingProvenance, provErrs))
    else if (findings.nonEmpty) Left(metricReject(key, findings))
    else
      TextUnit
        .of(
          r.entityId,
          r.template.documentType,
          r.template.templateId,
          r.metricVersion,
          None,
          r.text.text,
          r.evidenceRefs,
          r.window,
          r.communityId,
          provenance(r.provenance, run.runId, RenderProducer, r.template.templateId)
        )
        .left
        .map(errs => UnitReject(key, codeFor(errs), errs))
        .map(new PreparedUnit(_, UnitOrigin.Rendered))
  }

  /** Renders one input and prepares its unit. */
  def render(run: RagRun, input: RenderInput): Either[UnitReject, PreparedUnit] =
    Templates.render(input) match {
      case Left(errs) =>
        val code =
          if (errs.exists(_.startsWith("provenance"))) UnitRejectCode.MissingProvenance
          else UnitRejectCode.RenderFailed
        Left(UnitReject(s"${input.getClass.getSimpleName}", code, errs))
      case Right(r) => fromRendering(run, r)
    }

  /**
   * Chunks of one abstract, each a `paper-abstract` unit with its ordinal. Refused unless the
   * permission policy allows the abstract's source; the whole abstract is refused if any chunk
   * fails.
   */
  def abstractChunks(
      run: RagRun,
      in: AbstractInput,
      policy: ChunkingPolicy,
      permission: AbstractPermission
  ): Either[UnitReject, Vector[PreparedUnit]] = {
    val key = s"$AbstractDocumentType/${in.workId}"
    val provErrs = RenderProvenance.validate(in.provenance)
    if (!WorkId.isValid(in.workId))
      Left(UnitReject(key, UnitRejectCode.ContractViolation, Vector("malformed work ID")))
    else if (provErrs.nonEmpty) Left(UnitReject(key, UnitRejectCode.MissingProvenance, provErrs))
    else if (!permission.permits(in.source))
      Left(
        UnitReject(
          key,
          UnitRejectCode.AbstractNotPermitted,
          Vector(s"${permission.policyVersion} does not permit ${in.source.wire} abstracts")
        )
      )
    else
      policy.chunk(in.text) match {
        case Left(e) => Left(UnitReject(key, UnitRejectCode.ChunkingFailed, Vector(e)))
        case Right(chunks) =>
          val units = chunks.map { c =>
            TextUnit.of(
              in.workId,
              AbstractDocumentType,
              policy.policyVersion,
              Templates.NoMetrics,
              Some(c.ordinal),
              c.text,
              Vector(in.workId),
              None,
              None,
              provenance(in.provenance, run.runId, ChunkProducer, policy.policyVersion)
            )
          }
          units.collectFirst { case Left(errs) => errs } match {
            case Some(errs) => Left(UnitReject(key, codeFor(errs), errs))
            case None =>
              Right(units.collect { case Right(u) => new PreparedUnit(u, UnitOrigin.SourceChunk) })
          }
      }
  }

  /**
   * A Spark `semantic-summaries` unit, accepted only when its text states no exact metric. Spark's
   * `semantic-summary-v1` researcher, community, path and topic texts print exact counts, sizes,
   * scores and hop counts, so they are refused here; rag renders those document types itself.
   */
  def fromSparkSummary(
      s: SemanticSummary,
      communityId: Option[String]
  ): Either[UnitReject, PreparedUnit] = {
    val u = TextUnit.fromSummary(s, communityId)
    val key = s"${s.documentType}/${s.entityId}"
    val errs = TextUnit.validate(u)
    val findings = ExactMetricGuard.scan(s.text)
    if (errs.nonEmpty) Left(UnitReject(key, codeFor(errs), errs))
    else if (findings.nonEmpty) Left(metricReject(key, findings))
    else Right(new PreparedUnit(u, UnitOrigin.External))
  }

  private def metricReject(key: String, fs: Vector[MetricFinding]): UnitReject =
    UnitReject(
      key,
      UnitRejectCode.ExactMetricInText,
      fs.map(f => s"${f.kind} at ${f.offset}: '${f.excerpt}'")
    )

  private def codeFor(errs: Vector[String]): String =
    if (errs.exists(_.startsWith("provenance"))) UnitRejectCode.MissingProvenance
    else UnitRejectCode.ContractViolation

  /**
   * The same prepared unit under another rag run of the same graph run: `runId` and
   * `provenance.runId` move from `from` to `to`; the text, chunk ID, evidence references and every
   * other provenance field stay. embed-enqueue with a selection policy needs it: the final rag run
   * ID depends on the selection record, so units are prepared under the run without that record,
   * selected, and only the selected ones are rebound to the run whose manifest records the
   * selection. A unit that does not belong to `from` (for example an external Spark unit, whose
   * provenance is kept as written) is refused, never rebound silently; the result is validated
   * again.
   */
  def rebind(p: PreparedUnit, from: RagRun, to: RagRun): Either[UnitReject, PreparedUnit] = {
    val u = p.unit
    val key = s"${u.documentType}/${u.entityId}"
    def refuse(why: String) = Left(UnitReject(key, UnitRejectCode.ContractViolation, Vector(why)))
    if (from.graphRunId != to.graphRunId) refuse("rag runs of different graph runs")
    else if (u.runId != from.runId || u.provenance == null || u.provenance.runId != from.runId)
      refuse(s"unit of run ${u.runId} is not of run ${from.runId}")
    else {
      val moved = u.copy(runId = to.runId, provenance = u.provenance.copy(runId = to.runId))
      TextUnit.validate(moved) match {
        case Vector() => Right(new PreparedUnit(moved, p.origin))
        case errs => Left(UnitReject(key, codeFor(errs), errs))
      }
    }
  }

  /** Canonical (sorted by chunk ID) order of prepared units, for deterministic downstream work. */
  def ordered(units: Vector[PreparedUnit]): Vector[PreparedUnit] =
    units.sortBy(_.unit.chunkId)(IdOrdering)
}
