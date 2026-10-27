package scholarchain.er

import scholarchain.core.ids.{AuthorMentionId, ContentHash, WorkId}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.*
import scholarchain.er.input.ExportInputs
import scholarchain.er.text.PersonName

/**
 * Synthetic test records. Every identifier is synthetic: DOI prefix 10.5555 (the Crossref test
 * prefix), dblp keys under `journals/er-synthetic/`, OpenAlex IDs with leading 9s, and the
 * synthetic ORCID iDs 0000-0000-0000-001X / -0028 / -0036 (valid check characters). No real person
 * appears.
 */
object Fx {
  val RunId: String = "run-" + "a" * 64
  val CodeSha = "0123456789abcdef0123456789abcdef01234567"
  val OrcidA = "0000-0000-0000-001X"
  val OrcidB = "0000-0000-0000-0028"
  val OrcidC = "0000-0000-0000-0036"

  val Snapshots: Map[SourceType, String] = Map(
    SourceType.Dblp -> "2026-10-03",
    SourceType.OpenAlex -> "2026-10-14",
    SourceType.Orcid -> "2025-10-20",
    SourceType.Crossref -> "2026-10-21",
    SourceType.OpenCitations -> "2026-09-08"
  )

  def snap(s: SourceType): SourceSnapshot = SourceSnapshot(s, Snapshots(s))

  def prov(s: SourceType, srid: String): Provenance =
    Provenance.canonical(
      Vector(snap(s)),
      Vector(srid),
      RunId,
      s"hadoop.${s.wire}-normalize",
      s"${s.wire}-normalize-v1",
      Some(ContentHash.ofText(srid))
    )

  def check[A](a: A)(implicit
      w: upickle.default.Writer[A],
      v: scholarchain.core.validation.Validator[A]
  ): A =
    CoreJson.encode(a).fold(e => throw new AssertionError(s"invalid fixture: $e"), _ => a)

  /** An author of a fixture work. */
  final case class Au(
      name: String,
      orcid: Option[String] = None,
      openAlex: Option[String] = None,
      institutions: Vector[String] = Vector.empty,
      affiliations: Vector[String] = Vector.empty
  )

  /**
   * A valid work. `recordId` is the source record ID: the dblp key for dblp, the DOI for Crossref,
   * the `W` ID for OpenAlex.
   */
  def work(
      source: SourceType,
      recordId: String,
      title: String,
      year: Option[Int],
      venue: Option[String],
      authors: Vector[Au],
      doi: Option[String] = None,
      externalIds: Vector[ExternalId] = Vector.empty
  ): WorkRecord = {
    val dblpKey = if (source == SourceType.Dblp) Some(recordId) else None
    val oaw = if (source == SourceType.OpenAlex) Some(recordId) else None
    val d = if (source == SourceType.Crossref) Some(recordId) else doi
    val workId = WorkId.preferred(d, dblpKey, oaw, None).toOption.flatten.getOrElse(
      WorkId.fromBibliographicFields(
        "work-v1",
        title.toLowerCase,
        year,
        authors.map(_.name.toLowerCase)
      ).toOption.get
    )
    val p = prov(source, recordId)
    val mentions = authors.zipWithIndex.map { case (a, i) =>
      AuthorMention(
        AuthorMention.SchemaVersion,
        AuthorMentionId.of(source, recordId, i + 1).toOption.get,
        workId,
        source,
        recordId,
        i + 1,
        a.name,
        PersonName.parse(a.name).normalized,
        a.orcid,
        a.openAlex,
        a.affiliations,
        a.institutions,
        p
      )
    }
    check(
      WorkRecord(
        WorkRecord.SchemaVersion,
        workId,
        source,
        recordId,
        Some("article"),
        title,
        title.toLowerCase,
        year,
        None,
        venue,
        d,
        dblpKey,
        oaw,
        None,
        mentions,
        Vector.empty,
        None,
        p,
        ExternalId.canonical(externalIds)
      )
    )
  }

  def ref(m: AuthorMention): CandidateRef =
    CandidateRef(m.mentionId, m.source, m.sourceRecordId, m.workId)
  def ref(w: WorkRecord): CandidateRef =
    CandidateRef(w.workId, w.source, w.sourceRecordId, w.workId)

  private def candidate(kind: MatchEntityKind, x: CandidateRef, y: CandidateRef): MatchCandidate =
    check(
      MatchCandidate
        .create(
          kind,
          x,
          y,
          Map("hadoop.feature" -> 1.0),
          Vector(if (kind == MatchEntityKind.Researcher) "R|fixture|f" else "W|fixture"),
          "blocking-v1",
          "match-features-v1",
          Provenance.canonical(
            Vector(snap(x.source), snap(y.source)),
            Vector(x.sourceRecordId, y.sourceRecordId),
            RunId,
            "hadoop.candidates",
            "candidates-v1",
            None
          )
        )
        .fold(e => throw new AssertionError(e), identity)
    )

  def rc(x: AuthorMention, y: AuthorMention): MatchCandidate =
    candidate(MatchEntityKind.Researcher, ref(x), ref(y))

  def wc(x: WorkRecord, y: WorkRecord): MatchCandidate =
    candidate(MatchEntityKind.Work, ref(x), ref(y))

  def inputs(
      works: Vector[WorkRecord],
      candidates: Vector[MatchCandidate],
      profiles: Vector[ResearcherProfileEvidence] = Vector.empty,
      citations: Vector[CitationLink] = Vector.empty
  ): ExportInputs =
    ExportInputs(
      RunId,
      candidates,
      works.flatMap(_.authors),
      works,
      profiles,
      citations,
      Vector.empty,
      Map.empty
    )

  def orcidProfile(orcid: String, name: String, dois: Vector[String]): ResearcherProfileEvidence =
    check(
      ResearcherProfileEvidence(
        ResearcherProfileEvidence.SchemaVersion,
        SourceType.Orcid,
        orcid,
        Some(orcid),
        None,
        name,
        PersonName.parse(name).normalized,
        Vector.empty,
        Vector.empty,
        Vector.empty,
        dois.sorted,
        prov(SourceType.Orcid, orcid)
      )
    )

  def citation(oci: String, citingDoi: String, citedDoi: String): CitationLink =
    check(
      CitationLink(
        CitationLink.SchemaVersion,
        oci,
        CitationEndpoint(
          Some("doi:" + citingDoi),
          Vector(citingDoi),
          Vector.empty,
          Vector.empty,
          Vector.empty
        ),
        CitationEndpoint(
          Some("doi:" + citedDoi),
          Vector(citedDoi),
          Vector.empty,
          Vector.empty,
          Vector.empty
        ),
        None,
        None,
        None,
        None,
        prov(SourceType.OpenCitations, oci)
      )
    )
}
