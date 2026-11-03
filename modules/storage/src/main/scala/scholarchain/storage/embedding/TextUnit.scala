package scholarchain.storage.embedding

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.{ChunkId, ContentHash, IdOrdering, RunId}
import scholarchain.core.model.{Provenance, TimeWindow}
import scholarchain.core.validation.{Checks, Validator}
import scholarchain.storage.rows.SemanticSummary

/**
 * One semantic text unit to persist and embed: a Spark semantic summary, or a rag-rendered profile,
 * path rendering, abstract chunk or institution summary. rag-engineer owns the text (templates and
 * chunking); storage owns its persistence, its queueing and its vector.
 *
 *   - `chunkId` must equal `core` `ChunkId.of(entityId, summaryVersion, documentType, chunkOrdinal,
 *     textHash)`; this binds the key to the text.
 *   - `summaryVersion` is the version label of the text producer (Spark summary version or rag
 *     rendering-template version); `metricVersion` names the metric version whose values the text
 *     mentions (a token; renderings must not carry exact metrics as authoritative values).
 *   - `chunkOrdinal` is set only for chunked text (0-based).
 *   - `communityId` is the run-scoped community the unit belongs to, when it has one.
 *   - Provenance is required: its `runId` must equal `runId` and its `contentHash` must be the text
 *     hash. Units without provenance are rejected, never defaulted.
 */
final case class TextUnit(
    chunkId: String,
    entityId: String,
    documentType: String,
    text: String,
    textHash: String,
    summaryVersion: String,
    metricVersion: String,
    chunkOrdinal: Option[Int],
    evidenceRefs: Vector[String],
    window: Option[TimeWindow],
    communityId: Option[String],
    runId: String,
    provenance: Provenance
)

object TextUnit {

  /** Largest text stored for one unit (UTF-8 bytes): a self-imposed bound on one S3 object. */
  val MaxTextBytes = 200000
  val MaxEvidenceRefs = 1000
  val MaxChunkOrdinal = 1000000

  private val TokenGrammar = "[A-Za-z0-9][A-Za-z0-9._:-]{0,63}"
  private val DocTypeGrammar = "[a-z][a-z0-9-]{0,62}"

  private val provenanceValidator: Validator[Provenance] =
    Validator[Provenance](Set.empty) { p =>
      val c = new Checks
      Provenance.check(c, "", p)
      c.result
    }

  /** Every violation of the unit contract; empty means valid. */
  def validate(u: TextUnit): Vector[String] = {
    val errs = Vector.newBuilder[String]
    def token(name: String, v: String): Unit =
      if (v == null || !v.matches(TokenGrammar)) errs += s"$name '$v' is not a token"
    if (u.text == null || u.text.isEmpty) errs += "text empty"
    else {
      val bytes = u.text.getBytes(StandardCharsets.UTF_8).length
      if (bytes > MaxTextBytes) errs += s"text is $bytes bytes (max $MaxTextBytes)"
      if (ContentHash.ofText(u.text) != u.textHash) errs += "textHash does not match text"
    }
    if (u.documentType == null || !u.documentType.matches(DocTypeGrammar))
      errs += s"documentType '${u.documentType}' is malformed"
    token("summaryVersion", u.summaryVersion)
    token("metricVersion", u.metricVersion)
    if (u.chunkOrdinal.exists(o => o < 0 || o > MaxChunkOrdinal)) errs +=
      "chunkOrdinal out of range"
    if (u.chunkId == null || !ChunkId.isValid(u.chunkId)) errs += "chunkId malformed"
    else if (
      u.entityId != null && u.documentType != null && u.summaryVersion != null &&
      !ChunkId.of(u.entityId, u.summaryVersion, u.documentType, u.chunkOrdinal, u.textHash)
        .contains(u.chunkId)
    ) errs += "chunkId does not match the core ChunkId formula"
    if (u.evidenceRefs == null) errs += "evidenceRefs missing"
    else {
      if (u.evidenceRefs.size > MaxEvidenceRefs) errs += s"more than $MaxEvidenceRefs evidenceRefs"
      if (u.evidenceRefs != IdOrdering.canonicalSet(u.evidenceRefs))
        errs += "evidenceRefs not canonical"
    }
    if (u.window == null) errs += "window missing (use None)"
    else u.window.foreach(w => if (w.startYear > w.endYear) errs += "window start > end")
    if (u.communityId == null) errs += "communityId missing (use None)"
    else
      u.communityId.foreach(c =>
        if (c.isEmpty || c.length > 256 || c.exists(ch => ch.isWhitespace || ch.isControl))
          errs += "communityId must be 1..256 characters without whitespace"
      )
    if (!RunId.isValid(u.runId)) errs += "runId malformed"
    if (u.provenance == null) errs += "provenance missing"
    else {
      Validator
        .validate(u.provenance)(provenanceValidator)
        .foreach(v => errs += s"provenance.${v.path}=${v.code}")
      if (u.provenance.runId != u.runId) errs += "runId differs from provenance.runId"
      if (!u.provenance.contentHash.contains(u.textHash))
        errs += "provenance.contentHash must be the text hash"
    }
    errs.result()
  }

  /**
   * Builds a unit from its parts, computing the text hash and the chunk ID, and setting the
   * provenance content hash to the text hash. The result is validated.
   */
  def of(
      entityId: String,
      documentType: String,
      summaryVersion: String,
      metricVersion: String,
      chunkOrdinal: Option[Int],
      text: String,
      evidenceRefs: Vector[String],
      window: Option[TimeWindow],
      communityId: Option[String],
      provenance: Provenance
  ): Either[Vector[String], TextUnit] =
    if (text == null || provenance == null) Left(Vector("text and provenance are required"))
    else {
      val hash = ContentHash.ofText(text)
      ChunkId.of(entityId, summaryVersion, documentType, chunkOrdinal, hash) match {
        case Left(e) => Left(Vector(e))
        case Right(chunk) =>
          val u = TextUnit(
            chunk,
            entityId,
            documentType,
            text,
            hash,
            summaryVersion,
            metricVersion,
            chunkOrdinal,
            IdOrdering.canonicalSet(evidenceRefs),
            window,
            communityId,
            provenance.runId,
            provenance.copy(contentHash = Some(hash))
          )
          val errs = validate(u)
          if (errs.isEmpty) Right(u) else Left(errs)
      }
    }

  /** A Spark semantic summary as a unit (Spark summaries are never chunked). */
  def fromSummary(s: SemanticSummary, communityId: Option[String]): TextUnit =
    TextUnit(
      s.chunkId,
      s.entityId,
      s.documentType,
      s.text,
      s.textHash,
      s.summaryVersion,
      s.metricVersion,
      None,
      s.evidenceRefs,
      s.window,
      communityId,
      s.runId,
      s.provenance
    )
}
