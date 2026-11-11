package scholarchain.storage.loaders

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.{ContentHash, IdOrdering, InstitutionId, ResearcherId, TopicId}
import scholarchain.core.model.TimeWindow
import scholarchain.storage.common.{RejectCode, RejectSink, RejectedRecord, StorageError}
import scholarchain.storage.dynamodb.{EmbeddingDone, EmbeddingLedgerRepository, EmbeddingOutcome}
import scholarchain.storage.embedding.{EmbeddingWorkId, ModelVersions, TextUnit, VectorIndexBinder}
import scholarchain.storage.rows.SemanticSummary
import scholarchain.storage.s3.{
  ObjectMetadata,
  ObjectStore,
  PutOutcome,
  S3Layout,
  S3Zone,
  SemanticTextDocument,
  SemanticTextStore
}
import scholarchain.storage.vectors.{
  KeyOutcome,
  VectorIndexCatalog,
  VectorIndexSpec,
  VectorMetadata,
  VectorRecord,
  VectorWriteReport,
  VectorWriteResult,
  VectorWriter
}

/**
 * One semantic text unit with its embedding. Produced by rag-engineer's embedding step (which owns
 * the embedding text and the model call); storage only persists it.
 */
final case class EmbeddedUnit(unit: TextUnit, embedding: Vector[Float], modelVersion: String)

/**
 * One filter facet that had more IDs than vector metadata may hold. The vector is still written
 * with the first [[VectorMetadata.MaxListItems]] IDs (the unit's own entity first, then canonical
 * order), so a metadata filter on a dropped ID does not match this vector: a retrieval limitation
 * that the load report states instead of hiding.
 */
final case class FacetTruncation(chunkId: String, facet: String, total: Int, kept: Vector[String])

/**
 * What one vector load or refresh did: per-index write reports (written, unchanged,
 * metadataRefreshed, rejected) and every truncated facet.
 */
final case class VectorLoadReport(
    perIndex: Map[String, VectorWriteReport],
    facetTruncations: Vector[FacetTruncation]
) {
  def truncatedUnits: Int = facetTruncations.map(_.chunkId).distinct.size
}

/**
 * Filter facets derived from a text unit's own IDs (its entity and evidence references), bounded by
 * [[VectorMetadata.MaxListItems]] to keep metadata compact. When a facet has more IDs, the unit's
 * own entity is kept first (so a researcher-profile vector always matches its researcher), then the
 * others in canonical order; [[VectorFacets.truncations]] reports what was dropped.
 */
object VectorFacets {
  val Researchers = "researcherIds"
  val Topics = "topicIds"
  val Institutions = "institutionIds"

  private def all(entityId: String, refs: Vector[String], valid: String => Boolean) =
    IdOrdering.canonicalSet((entityId +: refs).filter(valid))

  private def bounded(entityId: String, refs: Vector[String], valid: String => Boolean) = {
    val ids = all(entityId, refs, valid)
    if (ids.size <= VectorMetadata.MaxListItems) ids
    else {
      val own = ids.filter(_ == entityId)
      IdOrdering.canonicalSet(
        own ++ ids.filterNot(_ == entityId).take(VectorMetadata.MaxListItems - own.size)
      )
    }
  }

  private val facets: Vector[(String, String => Boolean)] = Vector(
    Researchers -> ResearcherId.isValid,
    Topics -> TopicId.isValid,
    Institutions -> InstitutionId.isValid
  )

  def researchers(u: TextUnit): Vector[String] =
    bounded(u.entityId, u.evidenceRefs, ResearcherId.isValid)
  def topics(u: TextUnit): Vector[String] = bounded(u.entityId, u.evidenceRefs, TopicId.isValid)
  def institutions(u: TextUnit): Vector[String] =
    bounded(u.entityId, u.evidenceRefs, InstitutionId.isValid)

  /** Every facet of `u` whose IDs exceed the metadata list bound. */
  def truncations(u: TextUnit): Vector[FacetTruncation] =
    facets.flatMap { case (name, valid) =>
      val total = all(u.entityId, u.evidenceRefs, valid).size
      if (total <= VectorMetadata.MaxListItems) None
      else Some(FacetTruncation(u.chunkId, name, total, bounded(u.entityId, u.evidenceRefs, valid)))
    }

  /**
   * Community of a Spark summary: the entity of a community summary, or the researcher's community
   * in the window (used by [[TextUnit.fromSummary]] callers).
   */
  def community(
      s: SemanticSummary,
      communityOf: (String, TimeWindow) => Option[String]
  ): Option[String] =
    if (s.documentType == "community-summary") Some(s.entityId)
    else if (ResearcherId.isValid(s.entityId)) s.window.flatMap(w => communityOf(s.entityId, w))
    else None

  /** A Spark summary as a text unit with its community. */
  def unitOf(s: SemanticSummary, communityOf: (String, TimeWindow) => Option[String]): TextUnit =
    TextUnit.fromSummary(s, community(s, communityOf))

  /**
   * The compact metadata of a unit's vector: facets, window, sources of its provenance, the
   * embedding model version, the text identity (hash, ordinal, producer version) and the pointer to
   * its ordinary-S3 text.
   */
  def metadata(u: TextUnit, modelVersion: String, textRef: String): VectorMetadata =
    VectorMetadata(
      u.entityId,
      u.documentType,
      u.window,
      u.provenance.sources.map(_.source.wire).distinct.sorted,
      modelVersion,
      u.textHash,
      u.runId,
      researchers(u),
      topics(u),
      institutions(u),
      u.communityId,
      u.summaryVersion,
      u.metricVersion,
      textRef,
      u.chunkOrdinal
    )
}

/**
 * Persists text units on the direct path (the queued path is
 * [[scholarchain.storage.embedding.EmbeddingWorker]]): the run's text document to ordinary S3
 * (put-if-absent, `semantic-context/<index>/run=<runId>/<chunkId>.json`), then the vector with
 * compact metadata that references that document, through one [[VectorWriter]] per index. Before
 * any write, every index used is bound to the units' model version ([[VectorIndexBinder]]). Invalid
 * units, units of another run, unknown document types, malformed model versions and embeddings of
 * the wrong dimension are rejected before anything is written.
 *
 *   - [[load]] takes embedded units (the skip-unchanged check said Absent).
 *   - [[refresh]] takes units the skip-unchanged check said Unchanged (same key, text hash and
 *     model): nothing is embedded; the run's document is stored and the stored vector's metadata is
 *     brought to this run (run, text pointer, community, window, facets, sources, metric version),
 *     reusing the stored vector data. A key already holding exactly this metadata is `unchanged`.
 *
 * Every key that ends `metadataRefreshed` (on either path) is recorded in the RunLedger as
 * `EMB#DONE` with outcome METADATA_REFRESHED and receive count 0. Truncated facets are reported in
 * [[VectorLoadReport.facetTruncations]].
 */
final class VectorLoader(
    texts: SemanticTextStore,
    catalog: VectorIndexCatalog,
    writerFor: VectorIndexSpec => VectorWriter,
    binder: VectorIndexBinder,
    ledger: EmbeddingLedgerRepository,
    rejects: RejectSink
) {
  val Target = "s3-vectors"

  private def reject(u: TextUnit, code: String, detail: String): Unit =
    rejects.reject(unitReject(u, code, detail))

  private def unitReject(u: TextUnit, code: String, detail: String): RejectedRecord =
    RejectedRecord.of(
      Target,
      "semantic-units",
      Option(u).flatMap(x => Option(x.chunkId)).getOrElse("unknown"),
      Vector(code),
      detail,
      Option(u).flatMap(x => Option(x.runId)),
      Option(u).flatMap(x => Option(x.textHash))
    )

  /** The checks of one unit that need no store call: its index, or the reject code and detail. */
  private def check(
      runId: String,
      u: TextUnit,
      modelVersion: String,
      dimension: Option[Int]
  ): Either[(String, String), VectorIndexSpec] = {
    val invalid = if (u == null) Vector("unit missing") else TextUnit.validate(u)
    if (invalid.nonEmpty)
      Left(
        (if (invalid.exists(_.startsWith("provenance"))) RejectCode.MissingProvenance
         else RejectCode.ContractViolation) -> invalid.mkString("; ")
      )
    else
      catalog.indexFor(u.documentType) match {
        case None => Left(RejectCode.ContractViolation -> s"no index stores ${u.documentType}")
        case Some(_) if u.runId != runId =>
          Left(RejectCode.RunMismatch -> s"unit of run ${u.runId}")
        case Some(_) if !ModelVersions.isValid(modelVersion) =>
          Left(RejectCode.MetadataMalformed -> "model version")
        case Some(spec) if dimension.exists(_ != spec.dimension) =>
          Left(
            RejectCode.DimensionMismatch ->
              s"embedding has ${dimension.getOrElse(0)} dimensions; ${spec.indexName} has ${spec.dimension}"
          )
        case Some(spec) => Right(spec)
      }
  }

  /**
   * The rejects [[load]] of these units is certain to produce, computed without any store call (no
   * index binding, text document, vector or ledger write, and no read). Covered: every check of a
   * unit ([[TextUnit]] validation and provenance, document type, run, model version, dimension),
   * the text document's validation and location, the index writer's pre-validation of the vector
   * record (key, key-to-text binding, finite non-zero data, metadata rules), and a record over the
   * request budget (once per index and key). Not covered: what only the stores can tell (a text
   * document or vector already stored with other content, service rejections) and duplicate keys
   * inside the load (their outcome depends on the text store). Each unit appears at most once, and
   * [[load]] rejects every unit listed here, so the list never overstates the load's rejects and a
   * caller may refuse a load whose precheck already exceeds its reject bound without writing.
   */
  def precheck(runId: String, units: Vector[EmbeddedUnit]): Vector[RejectedRecord] = {
    val oversizeKeys = scala.collection.mutable.Set.empty[(String, String)]
    units.flatMap { e =>
      val u = e.unit
      check(runId, u, e.modelVersion, Some(e.embedding.size)) match {
        case Left((code, detail)) => Some(unitReject(u, code, detail))
        case Right(spec) =>
          val doc = SemanticTextDocument.of(spec.indexName, u)
          val errs = SemanticTextDocument.validate(doc)
          if (errs.nonEmpty)
            Some(unitReject(u, RejectCode.ContractViolation, errs.mkString("; ")))
          else
            texts.locationOf(doc) match {
              case Left(err) => Some(unitReject(u, RejectCode.ContractViolation, err.message))
              case Right(loc) =>
                val meta = VectorFacets.metadata(u, e.modelVersion, loc.uri)
                val record = VectorRecord(u.chunkId, e.embedding, meta)
                val writer = writerFor(spec)
                def writerReject(code: String, detail: String) =
                  RejectedRecord.of(
                    writer.Target,
                    spec.indexName,
                    record.key,
                    Vector(code),
                    detail,
                    Some(meta.runId),
                    Some(meta.textHash)
                  )
                writer.precheck(record) match {
                  case Some((code, detail)) => Some(writerReject(code, detail))
                  case None
                      if record.wireBytes > writer.requestBudgetBytes &&
                        oversizeKeys.add(spec.indexName -> record.key) =>
                    Some(writerReject(
                      RejectCode.Oversize,
                      s"${record.wireBytes} bytes exceed the request budget " +
                        s"${writer.requestBudgetBytes}"
                    ))
                  case None => None
                }
            }
      }
    }
  }

  /**
   * Checks one unit, binds its index to the model and stores the run's text document. Returns the
   * index and the vector metadata, None after a reject, or Left for an error of the whole call.
   */
  private def admit(
      runId: String,
      u: TextUnit,
      modelVersion: String,
      dimension: Option[Int]
  ): Either[StorageError, Option[(VectorIndexSpec, VectorMetadata)]] = {
    def rejected(code: String, detail: String) = { reject(u, code, detail); Right(None) }
    check(runId, u, modelVersion, dimension) match {
      case Left((code, detail)) => rejected(code, detail)
      case Right(spec) =>
        binder.bind(spec, modelVersion, runId).flatMap { _ =>
          texts.put(SemanticTextDocument.of(spec.indexName, u)) match {
            case Left(err: StorageError.Invalid) =>
              rejected(RejectCode.ContractViolation, err.message)
            case Left(err: StorageError.Conflict) =>
              rejected(RejectCode.ExistingConflict, err.message)
            case Left(err) => Left(err)
            case Right((loc, _)) =>
              Right(Some(spec -> VectorFacets.metadata(u, modelVersion, loc.uri)))
          }
        }
    }
  }

  /** Records METADATA_REFRESHED for every refreshed key of one index write. */
  private def recordRefreshes(
      runId: String,
      spec: VectorIndexSpec,
      result: VectorWriteResult,
      metas: Map[String, VectorMetadata]
  ): Either[StorageError, Unit] =
    result.outcomes.toVector.sortBy(_._1)(IdOrdering).collect {
      case (key, KeyOutcome.MetadataRefreshed) => key
    }.foldLeft[Either[StorageError, Unit]](Right(())) { (acc, key) =>
      acc.flatMap { _ =>
        val m = metas(key)
        ledger.recordDone(
          EmbeddingDone(
            runId,
            EmbeddingWorkId.of(runId, spec.indexName, key, m.textHash, m.modelVersion),
            key,
            spec.indexName,
            m.textHash,
            m.modelVersion,
            EmbeddingOutcome.MetadataRefreshed,
            0
          )
        ).map(_ => ())
      }
    }

  private def report(
      reports: Map[String, VectorWriteReport],
      units: Vector[TextUnit]
  ): VectorLoadReport =
    VectorLoadReport(
      reports,
      units.flatMap(VectorFacets.truncations).distinct.sortBy(t => (t.chunkId, t.facet))(
        Ordering.Tuple2(IdOrdering, IdOrdering)
      )
    )

  /** Persists embedded units (text document, then vector); see the class documentation. */
  def load(runId: String, units: Vector[EmbeddedUnit]): Either[StorageError, VectorLoadReport] = {
    val admitted =
      units.foldLeft[Either[StorageError, Vector[(EmbeddedUnit, VectorIndexSpec, VectorMetadata)]]](
        Right(Vector.empty)
      ) { (acc, e) =>
        acc.flatMap(out =>
          admit(runId, e.unit, e.modelVersion, Some(e.embedding.size)).map {
            case Some((spec, meta)) => out :+ ((e, spec, meta))
            case None => out
          }
        )
      }
    admitted.flatMap { ok =>
      ok.groupBy(_._2).toVector.sortBy(_._1.indexName)(IdOrdering).foldLeft[Either[
        StorageError,
        Map[String, VectorWriteReport]
      ]](Right(Map.empty)) { case (acc, (spec, group)) =>
        acc.flatMap { m =>
          val records = group.map { case (e, _, meta) =>
            VectorRecord(e.unit.chunkId, e.embedding, meta)
          }
          writerFor(spec).writeDetailed(records).flatMap { r =>
            recordRefreshes(runId, spec, r, group.map(x => x._1.unit.chunkId -> x._3).toMap)
              .map(_ => m.updated(spec.indexName, r.report))
          }
        }
      }.map(reports => report(reports, ok.map(_._1.unit)))
    }
  }

  /**
   * Brings the stored vectors of units whose key already holds this text under `modelVersion`
   * (skip-unchanged state Unchanged) to this run without embedding: stores the run's text document
   * and refreshes the vector's metadata with the stored vector data. Per key: `unchanged` (metadata
   * already identical), `metadataRefreshed`, or rejected (VECTOR_MISSING when no vector is stored
   * under the key, which then needs [[load]]; EXISTING_CONFLICT for another text or model).
   */
  def refresh(
      runId: String,
      modelVersion: String,
      units: Vector[TextUnit]
  ): Either[StorageError, VectorLoadReport] = {
    val admitted =
      units.foldLeft[Either[StorageError, Vector[(TextUnit, VectorIndexSpec, VectorMetadata)]]](
        Right(Vector.empty)
      ) { (acc, u) =>
        acc.flatMap(out =>
          admit(runId, u, modelVersion, None).map {
            case Some((spec, meta)) => out :+ ((u, spec, meta))
            case None => out
          }
        )
      }
    admitted.flatMap { ok =>
      ok.groupBy(_._2).toVector.sortBy(_._1.indexName)(IdOrdering).foldLeft[Either[
        StorageError,
        Map[String, VectorWriteReport]
      ]](Right(Map.empty)) { case (acc, (spec, group)) =>
        acc.flatMap { m =>
          val updates = group.map { case (u, _, meta) => u.chunkId -> meta }
          writerFor(spec).refreshDetailed(updates).flatMap { r =>
            // No vector to refresh: the unit needs an embedding (load), so it is rejected here.
            val missing =
              group.map(_._1).filter(u => r.outcomes.get(u.chunkId).contains(KeyOutcome.Missing))
                .distinctBy(_.chunkId)
            missing.foreach(u =>
              reject(
                u,
                RejectCode.VectorMissing,
                s"no vector under ${u.chunkId} in ${spec.indexName}"
              )
            )
            recordRefreshes(runId, spec, r, updates.toMap).map(_ =>
              m.updated(
                spec.indexName,
                r.report.copy(rejected = r.report.rejected + missing.size)
              )
            )
          }
        }
      }.map(reports => report(reports, ok.map(_._1)))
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
