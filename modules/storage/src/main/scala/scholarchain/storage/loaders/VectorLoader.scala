package scholarchain.storage.loaders

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.{ContentHash, IdOrdering, InstitutionId, ResearcherId, TopicId}
import scholarchain.core.model.TimeWindow
import scholarchain.storage.common.{RejectCode, RejectSink, RejectedRecord, StorageError}
import scholarchain.storage.rows.SemanticSummary
import scholarchain.storage.s3.{
  ObjectMetadata,
  ObjectStore,
  PutOutcome,
  S3Layout,
  S3Zone,
  SemanticTextDocument,
  SemanticTextStore,
  TextPutOutcome
}
import scholarchain.storage.vectors.{
  VectorIndexCatalog,
  VectorIndexSpec,
  VectorMetadata,
  VectorRecord,
  VectorWriteReport,
  VectorWriter
}

/**
 * One semantic text unit with its embedding. Produced by rag-engineer's embedding step (which owns
 * the embedding text and the model call); storage only persists it.
 */
final case class EmbeddedUnit(
    summary: SemanticSummary,
    embedding: Vector[Float],
    modelVersion: String
)

/**
 * One filter facet that had more IDs than vector metadata may hold. The vector is still written
 * with the first [[VectorMetadata.MaxListItems]] IDs (the unit's own entity first, then canonical
 * order), so a metadata filter on a dropped ID does not match this vector: a retrieval limitation
 * that the load report states instead of hiding.
 */
final case class FacetTruncation(chunkId: String, facet: String, total: Int, kept: Vector[String])

/**
 * What one vector load did: per-index write reports, text objects kept from an earlier graph run
 * ([[scholarchain.storage.s3.TextPutOutcome.KeptExisting]]), and every truncated facet.
 */
final case class VectorLoadReport(
    perIndex: Map[String, VectorWriteReport],
    textsKeptExisting: Int,
    facetTruncations: Vector[FacetTruncation]
) {
  def truncatedUnits: Int = facetTruncations.map(_.chunkId).distinct.size
}

/**
 * Filter facets derived from a text unit's own IDs, bounded by [[VectorMetadata.MaxListItems]] to
 * keep metadata compact. When a facet has more IDs, the unit's own entity is kept first (so a
 * researcher-profile vector always matches its researcher), then the others in canonical order;
 * [[VectorFacets.truncations]] reports what was dropped.
 */
object VectorFacets {
  val Researchers = "researcherIds"
  val Topics = "topicIds"
  val Institutions = "institutionIds"

  private def all(s: SemanticSummary, valid: String => Boolean): Vector[String] =
    IdOrdering.canonicalSet((s.entityId +: s.evidenceRefs).filter(valid))

  private def bounded(s: SemanticSummary, valid: String => Boolean): Vector[String] = {
    val ids = all(s, valid)
    if (ids.size <= VectorMetadata.MaxListItems) ids
    else {
      val own = ids.filter(_ == s.entityId)
      IdOrdering.canonicalSet(
        own ++ ids.filterNot(_ == s.entityId).take(VectorMetadata.MaxListItems - own.size)
      )
    }
  }

  private val facets: Vector[(String, String => Boolean)] = Vector(
    Researchers -> ResearcherId.isValid,
    Topics -> TopicId.isValid,
    Institutions -> InstitutionId.isValid
  )

  def researchers(s: SemanticSummary): Vector[String] = bounded(s, ResearcherId.isValid)
  def topics(s: SemanticSummary): Vector[String] = bounded(s, TopicId.isValid)
  def institutions(s: SemanticSummary): Vector[String] = bounded(s, InstitutionId.isValid)

  /** Every facet of `s` whose IDs exceed the metadata list bound. */
  def truncations(s: SemanticSummary): Vector[FacetTruncation] =
    facets.flatMap { case (name, valid) =>
      val total = all(s, valid).size
      if (total <= VectorMetadata.MaxListItems) None
      else Some(FacetTruncation(s.chunkId, name, total, bounded(s, valid)))
    }

  /** Community: the entity of a community summary, or the researcher's community in the window. */
  def community(
      s: SemanticSummary,
      communityOf: (String, TimeWindow) => Option[String]
  ): Option[String] =
    if (s.documentType == "community-summary") Some(s.entityId)
    else if (ResearcherId.isValid(s.entityId)) s.window.flatMap(w => communityOf(s.entityId, w))
    else None

  def metadata(
      s: SemanticSummary,
      modelVersion: String,
      textRef: String,
      communityOf: (String, TimeWindow) => Option[String]
  ): VectorMetadata =
    VectorMetadata(
      s.entityId,
      s.documentType,
      s.window,
      s.provenance.sources.map(_.source.wire).distinct.sorted,
      modelVersion,
      s.textHash,
      s.runId,
      researchers(s),
      topics(s),
      institutions(s),
      community(s, communityOf),
      s.summaryVersion,
      s.metricVersion,
      textRef
    )
}

/**
 * Persists embedded text units: the full text to ordinary S3 (put-if-absent, content-addressed by
 * chunk ID), then the vector with compact metadata that references that text, through one
 * [[VectorWriter]] per index. Units of another graph run, unknown document types, and malformed
 * model versions are rejected before anything is written.
 *
 * An unchanged unit of a later graph run (same chunk ID, same text, refs and window) keeps the
 * stored text object ([[TextPutOutcome.KeptExisting]]) and reaches the writer, whose stored
 * metadata then differs only in `runId`: it is `keptExisting` there too. Truncated facets are
 * reported in [[VectorLoadReport.facetTruncations]].
 */
final class VectorLoader(
    texts: SemanticTextStore,
    catalog: VectorIndexCatalog,
    writerFor: VectorIndexSpec => VectorWriter,
    rejects: RejectSink
) {
  val Target = "s3-vectors"
  private val ModelGrammar = "[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}"

  private def reject(u: EmbeddedUnit, code: String, detail: String): Unit =
    rejects.reject(
      RejectedRecord.of(
        Target,
        "semantic-summaries",
        u.summary.chunkId,
        Vector(code),
        detail,
        Some(u.summary.runId),
        Some(u.summary.textHash)
      )
    )

  def load(
      graphRunId: String,
      units: Vector[EmbeddedUnit],
      communityOf: (String, TimeWindow) => Option[String]
  ): Either[StorageError, VectorLoadReport] = {
    val perIndex = scala.collection.mutable.Map.empty[VectorIndexSpec, Vector[VectorRecord]]
    val truncations = Vector.newBuilder[FacetTruncation]
    var textsKept = 0
    var fatal: Option[StorageError] = None
    units.foreach { u =>
      if (fatal.isEmpty) {
        val s = u.summary
        catalog.indexFor(s.documentType) match {
          case None => reject(u, RejectCode.ContractViolation, s"no index stores ${s.documentType}")
          case Some(_) if s.runId != graphRunId =>
            reject(u, RejectCode.RunMismatch, s"unit of run ${s.runId}")
          case Some(_) if !u.modelVersion.matches(ModelGrammar) =>
            reject(u, RejectCode.MetadataMalformed, "model version")
          case Some(spec) =>
            val doc = SemanticTextDocument(
              SemanticTextDocument.SchemaVersion,
              s.chunkId,
              s.entityId,
              s.documentType,
              spec.indexName,
              s.text,
              s.textHash,
              s.evidenceRefs,
              s.window.map(_.startYear),
              s.window.map(_.endYear),
              s.runId,
              s.provenance
            )
            texts.put(doc) match {
              case Left(e: StorageError.Invalid) =>
                reject(u, RejectCode.ContractViolation, e.message)
              case Left(e: StorageError.Conflict) =>
                reject(u, RejectCode.ExistingConflict, e.message)
              case Left(e) => fatal = Some(e)
              case Right((loc, outcome)) =>
                outcome match {
                  case TextPutOutcome.KeptExisting(_) => textsKept += 1
                  case TextPutOutcome.Created | TextPutOutcome.AlreadyPresent => ()
                }
                truncations ++= VectorFacets.truncations(s)
                val meta = VectorFacets.metadata(s, u.modelVersion, loc.uri, communityOf)
                perIndex.update(
                  spec,
                  perIndex.getOrElse(spec, Vector.empty) :+
                    VectorRecord(s.chunkId, u.embedding, meta)
                )
            }
        }
      }
    }
    fatal.toLeft(()).flatMap { _ =>
      perIndex.toVector.sortBy(_._1.indexName)(IdOrdering).foldLeft[Either[
        StorageError,
        Map[String, VectorWriteReport]
      ]](Right(Map.empty)) {
        case (acc, (spec, records)) =>
          acc.flatMap(m => writerFor(spec).write(records).map(r => m.updated(spec.indexName, r)))
      }.map(reports =>
        VectorLoadReport(
          reports,
          textsKept,
          truncations.result().sortBy(t => (t.chunkId, t.facet))(Ordering.Tuple2(
            IdOrdering,
            IdOrdering
          ))
        )
      )
    }
  }
}

/** Writes a load's rejected records to the reports zone (JSON Lines, put-if-absent). */
object RejectReport {
  def write(
      objects: ObjectStore,
      layout: S3Layout,
      runId: String,
      target: String,
      rejects: Vector[RejectedRecord]
  ): Either[StorageError, PutOutcome] = {
    val ordered =
      rejects.sortBy(r => (r.dataset, r.recordKey, r.codes.mkString(",")))(Ordering.Tuple3(
        IdOrdering,
        IdOrdering,
        IdOrdering
      ))
    val bytes = RejectedRecord.toJsonLines(ordered).getBytes(StandardCharsets.UTF_8)
    for {
      loc <- layout.rejects(runId, target).left.map(StorageError.Invalid(_))
      out <- objects.putIfAbsent(
        loc,
        bytes,
        ObjectMetadata(
          ContentHash.ofBytes(bytes),
          RejectedRecord.SchemaVersion,
          runId,
          "application/x-ndjson",
          Vector(s"${S3Zone.Reports.prefix}:$target")
        )
      )
    } yield out
  }
}
