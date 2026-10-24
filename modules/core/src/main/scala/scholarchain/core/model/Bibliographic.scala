package scholarchain.core.model

import scholarchain.core.ids.{
  AuthorMentionId,
  CoauthorPair,
  ContentHash,
  DblpKey,
  Doi,
  IdOrdering,
  InstitutionId,
  Omid,
  OpenAlexEntity,
  OpenAlexId,
  Orcid,
  ResearcherId,
  Ror,
  TopicId,
  VenueId,
  WorkExternalId,
  WorkId
}
import scholarchain.core.validation.{Checks, Validator, ViolationCode}
import upickle.default.{macroRW, read, reader, ReadWriter}
import upickle.implicits.{allowUnknownKeys, serializeDefaults}

/**
 * A typed identifier value. `idType` names the identifier scheme and `value` is its canonical form.
 * Which `idType` values are allowed, and how values are validated, depends on the field that
 * carries it (`WorkRecord.externalIds`: [[WorkExternalId]]; `IdMember.ids`: [[ExactIdGroup]]).
 */
@allowUnknownKeys(false)
final case class ExternalId(idType: String, value: String)

object ExternalId {
  implicit val rw: ReadWriter[ExternalId] = macroRW

  /** Canonical order: by `idType`, then by `value`, each under IdOrdering. */
  val ordering: Ordering[ExternalId] = new Ordering[ExternalId] {
    def compare(x: ExternalId, y: ExternalId): Int = {
      val t = IdOrdering.compare(x.idType, y.idType)
      if (t != 0) t else IdOrdering.compare(x.value, y.value)
    }
  }

  /** Distinct and sorted by [[ordering]]: the one serialization of a set of external IDs. */
  def canonical(ids: Vector[ExternalId]): Vector[ExternalId] = ids.distinct.sorted(ordering)

  /** Checks that `ids` is a canonical set (DUPLICATE_VALUE, then NON_CANONICAL_ORDER). */
  def checkCanonical(c: Checks, path: String, ids: Vector[ExternalId]): Unit =
    if (ids.distinct.size != ids.size) c.fail(path, ViolationCode.DuplicateValue, "duplicate IDs")
    else
      c.check(
        ids == canonical(ids),
        path,
        ViolationCode.NonCanonicalOrder,
        "IDs must be sorted by idType, then value, by Unicode code point"
      )
}

/**
 * One author position in one source record, before identity resolution.
 *
 * `mentionId` must equal `AuthorMentionId.of(source, sourceRecordId, position)`. `orcid` and
 * `openAlexAuthorId` are canonical identifiers asserted by the source (evidence, not identity).
 * `provenance` must name this mention's own `source` dataset and `sourceRecordId`.
 */
@allowUnknownKeys(false)
final case class AuthorMention(
    schemaVersion: String,
    mentionId: String,
    workId: String,
    source: SourceType,
    sourceRecordId: String,
    position: Int,
    rawName: String,
    normalizedName: String,
    orcid: Option[String],
    openAlexAuthorId: Option[String],
    rawAffiliations: Vector[String],
    institutionIds: Vector[String],
    provenance: Provenance
)

object AuthorMention {
  val SchemaVersion = "author-mention-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[AuthorMention] = macroRW

  def check(c: Checks, path: String, m: AuthorMention): Unit = {
    c.schema(s"$path.schemaVersion", m.schemaVersion, SupportedSchemaVersions)
    c.check(m.position >= 1, s"$path.position", ViolationCode.InvalidValue, "position must be >= 1")
    AuthorMentionId.of(m.source, m.sourceRecordId, m.position) match {
      case Right(expected) =>
        c.check(
          m.mentionId == expected,
          s"$path.mentionId",
          ViolationCode.IdMismatch,
          s"mention ID '${m.mentionId}' differs from '$expected'"
        )
      case Left(err) => c.fail(s"$path.mentionId", ViolationCode.MalformedId, err)
    }
    c.id(s"$path.workId", m.workId, WorkId.isValid, "work")
    c.nonBlank(s"$path.rawName", m.rawName)
    c.nonBlank(s"$path.normalizedName", m.normalizedName)
    c.optId(s"$path.orcid", m.orcid, Orcid.isCanonical, "ORCID")
    c.optId(
      s"$path.openAlexAuthorId",
      m.openAlexAuthorId,
      s => OpenAlexId.kindOf(s).contains(OpenAlexEntity.Author),
      "OpenAlex author"
    )
    c.ids(s"$path.institutionIds", m.institutionIds, InstitutionId.isValid, "institution")
    Provenance.check(c, s"$path.provenance", m.provenance)
    Provenance.checkOwnSource(c, s"$path.provenance", m.provenance, m.source, m.sourceRecordId)
  }

  implicit val validator: Validator[AuthorMention] =
    Validator[AuthorMention](SupportedSchemaVersions) { m =>
      Checks.record(m, m.provenance)(c => check(c, "", m))
    }
}

/**
 * A normalized work from one source record.
 *
 * `workId` must equal `WorkId.preferred(doi, dblpKey, openAlexWorkId, omid)` when any of those is
 * present, and must be an `sc-work:` fallback ID otherwise. `provenance` must name this record's
 * own `source` dataset and `sourceRecordId`. `authors` are ordered by position 1..n and belong to
 * this work and source record. `abstractTextRef`, when set, is the content hash (`sha256:<hex64>`)
 * of the work's `WorkAbstract.text`.
 *
 * Schema versions:
 *   - `work-v2` (written by producers): adds `externalIds`, the source-specific identifiers that
 *     have no dedicated field (for example OpenAlex `pmid`, `pmcid`, `mag`), as a canonical set
 *     validated by [[WorkExternalId]]. The key is always written, `[]` when there are none.
 *   - `work-v1` (read only, legacy): has no `externalIds` key; it decodes with `externalIds` empty,
 *     and a work-v1 record with external IDs is invalid.
 */
@allowUnknownKeys(false)
@serializeDefaults(true)
final case class WorkRecord(
    schemaVersion: String,
    workId: String,
    source: SourceType,
    sourceRecordId: String,
    recordType: Option[String],
    title: String,
    normalizedTitle: String,
    year: Option[Int],
    venueId: Option[String],
    venueName: Option[String],
    doi: Option[String],
    dblpKey: Option[String],
    openAlexWorkId: Option[String],
    omid: Option[String],
    authors: Vector[AuthorMention],
    topicIds: Vector[String],
    abstractTextRef: Option[String],
    provenance: Provenance,
    externalIds: Vector[ExternalId] = Vector.empty
)

object WorkRecord {
  val SchemaVersion = "work-v2"

  /** Legacy read-only version without `externalIds`. */
  val LegacySchemaVersionV1 = "work-v1"
  val SupportedSchemaVersions: Set[String] = Set(LegacySchemaVersionV1, SchemaVersion)

  private val derived: ReadWriter[WorkRecord] = macroRW

  /**
   * Writes with the derived codec (`externalIds` always written). Reads strictly per version: a
   * work-v2 object must contain the `externalIds` key and a work-v1 object must not, so the
   * case-class default (kept for source compatibility of positional constructors) never hides a
   * missing key.
   */
  implicit val rw: ReadWriter[WorkRecord] = ReadWriter.join(
    reader[ujson.Value].map[WorkRecord] { v =>
      v.objOpt.foreach { o =>
        val has = o.contains("externalIds")
        o.get("schemaVersion") match {
          case Some(ujson.Str(SchemaVersion)) if !has =>
            throw new IllegalArgumentException(s"$SchemaVersion requires the externalIds key")
          case Some(ujson.Str(LegacySchemaVersionV1)) if has =>
            throw new IllegalArgumentException(s"$LegacySchemaVersionV1 has no externalIds key")
          case _ => ()
        }
      }
      read[WorkRecord](v)(derived)
    },
    derived
  )

  implicit val validator: Validator[WorkRecord] =
    Validator[WorkRecord](SupportedSchemaVersions) { w =>
      Checks.record(w, w.provenance) { c =>
        c.schema("schemaVersion", w.schemaVersion, SupportedSchemaVersions)
        c.id("workId", w.workId, WorkId.isValid, "work")
        c.nonBlank("sourceRecordId", w.sourceRecordId)
        c.nonBlank("title", w.title)
        c.nonBlank("normalizedTitle", w.normalizedTitle)
        w.year.foreach(y => c.year("year", y))
        c.optId("venueId", w.venueId, VenueId.isValid, "venue")
        c.optId("doi", w.doi, Doi.isCanonical, "canonical DOI")
        c.optId("dblpKey", w.dblpKey, DblpKey.isValid, "dblp key")
        c.optId(
          "openAlexWorkId",
          w.openAlexWorkId,
          s => OpenAlexId.kindOf(s).contains(OpenAlexEntity.Work),
          "OpenAlex work"
        )
        c.optId("omid", w.omid, Omid.isBibliographicResource, "OMID")
        WorkId.preferred(w.doi, w.dblpKey, w.openAlexWorkId, w.omid) match {
          case Right(Some(expected)) =>
            c.check(
              w.workId == expected,
              "workId",
              ViolationCode.IdMismatch,
              s"work ID '${w.workId}' differs from the preferred authoritative ID '$expected'"
            )
          case Right(None) =>
            c.check(
              w.workId.startsWith(WorkId.FallbackPrefix),
              "workId",
              ViolationCode.IdMismatch,
              "a work without an authoritative identifier must use an sc-work: fallback ID"
            )
          case Left(_) => () // the malformed identifier is already reported above
        }
        c.ids("topicIds", w.topicIds, TopicId.isValid, "topic")
        w.abstractTextRef.foreach { h =>
          c.check(
            ContentHash.isValid(h),
            "abstractTextRef",
            ViolationCode.InvalidValue,
            s"abstract reference '$h' is not sha256:<64 lowercase hex>"
          )
        }
        w.externalIds.zipWithIndex.foreach { case (e, i) =>
          if (!WorkExternalId.isValidType(e.idType))
            c.fail(
              s"externalIds[$i].idType",
              ViolationCode.InvalidValue,
              s"'${e.idType}' is not an allowed external ID type (reserved types use their own field)"
            )
          else
            c.id(
              s"externalIds[$i].value",
              e.value,
              v => WorkExternalId.isValid(e.idType, v),
              e.idType
            )
        }
        ExternalId.checkCanonical(c, "externalIds", w.externalIds)
        if (w.schemaVersion == LegacySchemaVersionV1)
          c.check(
            w.externalIds.isEmpty,
            "externalIds",
            ViolationCode.Inconsistent,
            "work-v1 has no externalIds; write work-v2"
          )
        w.authors.zipWithIndex.foreach { case (a, i) =>
          val p = s"authors[$i]"
          AuthorMention.check(c, p, a)
          c.check(
            a.position == i + 1,
            s"$p.position",
            ViolationCode.Inconsistent,
            s"author at index $i has position ${a.position}; positions must be 1..n in order"
          )
          c.check(
            a.workId == w.workId,
            s"$p.workId",
            ViolationCode.Inconsistent,
            "mention belongs to a different work"
          )
          c.check(
            a.source == w.source && a.sourceRecordId == w.sourceRecordId,
            s"$p.sourceRecordId",
            ViolationCode.Inconsistent,
            "mention belongs to a different source record"
          )
        }
        Provenance.check(c, "provenance", w.provenance)
        Provenance.checkOwnSource(c, "provenance", w.provenance, w.source, w.sourceRecordId)
      }
    }
}

/**
 * A resolved researcher identity. `orcid` is set exactly when the identity is anchored on a
 * validated ORCID, in which case `researcherId == "orcid:" + orcid`. `openAlexAuthorIds` are
 * candidate evidence only.
 */
@allowUnknownKeys(false)
final case class CanonicalResearcher(
    schemaVersion: String,
    researcherId: String,
    displayName: String,
    orcid: Option[String],
    openAlexAuthorIds: Vector[String],
    nameVariants: Vector[String],
    institutionIds: Vector[String],
    mentionCount: Long,
    resolutionPolicyVersion: String,
    provenance: Provenance
)

object CanonicalResearcher {
  val SchemaVersion = "canonical-researcher-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[CanonicalResearcher] = macroRW

  implicit val validator: Validator[CanonicalResearcher] =
    Validator[CanonicalResearcher](SupportedSchemaVersions) { r =>
      Checks.record(r, r.provenance) { c =>
        c.schema("schemaVersion", r.schemaVersion, SupportedSchemaVersions)
        c.id("researcherId", r.researcherId, ResearcherId.isValid, "researcher")
        c.nonBlank("displayName", r.displayName)
        c.optId("orcid", r.orcid, Orcid.isCanonical, "ORCID")
        c.check(
          ResearcherId.orcidOf(r.researcherId) == r.orcid,
          "orcid",
          ViolationCode.Inconsistent,
          "orcid must be set exactly when researcherId is orcid:<that iD>"
        )
        c.ids(
          "openAlexAuthorIds",
          r.openAlexAuthorIds,
          s => OpenAlexId.kindOf(s).contains(OpenAlexEntity.Author),
          "OpenAlex author"
        )
        c.ids("institutionIds", r.institutionIds, InstitutionId.isValid, "institution")
        c.check(
          r.mentionCount >= 1,
          "mentionCount",
          ViolationCode.InvalidValue,
          "a researcher needs at least one author mention"
        )
        c.version("resolutionPolicyVersion", r.resolutionPolicyVersion)
        if (r.researcherId.startsWith(ResearcherId.ClusterPrefix))
          c.check(
            r.researcherId.startsWith(
              ResearcherId.ClusterPrefix + r.resolutionPolicyVersion + ":"
            ),
            "researcherId",
            ViolationCode.Inconsistent,
            "cluster researcher ID was minted under a different resolution policy version"
          )
        Provenance.check(c, "provenance", r.provenance)
      }
    }
}

/**
 * An author-paper record keyed by mention and work. `researcherId` is `None` for an unresolved
 * mention (never forced into a merge).
 */
@allowUnknownKeys(false)
final case class AuthorshipRecord(
    schemaVersion: String,
    workId: String,
    mentionId: String,
    researcherId: Option[String],
    position: Int,
    year: Option[Int],
    resolutionConfidence: Option[Double],
    provenance: Provenance
)

object AuthorshipRecord {
  val SchemaVersion = "authorship-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[AuthorshipRecord] = macroRW

  implicit val validator: Validator[AuthorshipRecord] =
    Validator[AuthorshipRecord](SupportedSchemaVersions) { a =>
      Checks.record(a, a.provenance) { c =>
        c.schema("schemaVersion", a.schemaVersion, SupportedSchemaVersions)
        c.id("workId", a.workId, WorkId.isValid, "work")
        c.id("mentionId", a.mentionId, AuthorMentionId.isValid, "author mention")
        c.optId("researcherId", a.researcherId, ResearcherId.isValid, "researcher")
        AuthorMentionId.parse(a.mentionId).foreach { case (_, _, pos) =>
          c.check(
            pos == a.position,
            "position",
            ViolationCode.Inconsistent,
            s"position ${a.position} differs from the mention ID position $pos"
          )
        }
        a.year.foreach(y => c.year("year", y))
        a.resolutionConfidence.foreach(d => c.confidence("resolutionConfidence", d))
        c.check(
          a.researcherId.isDefined || a.resolutionConfidence.isEmpty,
          "resolutionConfidence",
          ViolationCode.Inconsistent,
          "an unresolved mention has no resolution confidence"
        )
        Provenance.check(c, "provenance", a.provenance)
      }
    }
}

/** The ordered author mentions of one retained work. `teamSize == mentionIds.size`. */
@allowUnknownKeys(false)
final case class PublicationTeam(
    schemaVersion: String,
    workId: String,
    year: Option[Int],
    mentionIds: Vector[String],
    teamSize: Int,
    provenance: Provenance
)

object PublicationTeam {
  val SchemaVersion = "publication-team-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[PublicationTeam] = macroRW

  implicit val validator: Validator[PublicationTeam] =
    Validator[PublicationTeam](SupportedSchemaVersions) { t =>
      Checks.record(t, t.provenance) { c =>
        c.schema("schemaVersion", t.schemaVersion, SupportedSchemaVersions)
        c.id("workId", t.workId, WorkId.isValid, "work")
        t.year.foreach(y => c.year("year", y))
        c.check(t.mentionIds.nonEmpty, "mentionIds", ViolationCode.EmptyField, "empty team")
        c.ids("mentionIds", t.mentionIds, AuthorMentionId.isValid, "author mention")
        c.distinct("mentionIds", t.mentionIds)
        t.mentionIds.zipWithIndex.foreach { case (m, i) =>
          AuthorMentionId.parse(m).foreach { case (_, _, pos) =>
            c.check(
              pos == i + 1,
              s"mentionIds[$i]",
              ViolationCode.Inconsistent,
              s"mention at index $i has position $pos; mentions must be in position order 1..n"
            )
          }
        }
        c.check(
          t.teamSize == t.mentionIds.size,
          "teamSize",
          ViolationCode.Inconsistent,
          s"teamSize ${t.teamSize} differs from ${t.mentionIds.size} mentions"
        )
        Provenance.check(c, "provenance", t.provenance)
      }
    }
}

/**
 * One unordered coauthor pair from one work, before identity resolution. The pair is canonical:
 * `mentionIdA < mentionIdB` under IdOrdering; self-pairs are invalid. Positions are carried for
 * each side.
 */
@allowUnknownKeys(false)
final case class CoauthorPairCandidate(
    schemaVersion: String,
    workId: String,
    year: Option[Int],
    mentionIdA: String,
    positionA: Int,
    mentionIdB: String,
    positionB: Int,
    teamSize: Int,
    provenance: Provenance
)

object CoauthorPairCandidate {
  val SchemaVersion = "coauthor-pair-candidate-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[CoauthorPairCandidate] = macroRW

  implicit val validator: Validator[CoauthorPairCandidate] =
    Validator[CoauthorPairCandidate](SupportedSchemaVersions) { p =>
      Checks.record(p, p.provenance) { c =>
        c.schema("schemaVersion", p.schemaVersion, SupportedSchemaVersions)
        c.id("workId", p.workId, WorkId.isValid, "work")
        p.year.foreach(y => c.year("year", y))
        c.id("mentionIdA", p.mentionIdA, AuthorMentionId.isValid, "author mention")
        c.id("mentionIdB", p.mentionIdB, AuthorMentionId.isValid, "author mention")
        checkPairOrder(c, "mentionIdA", p.mentionIdA, p.mentionIdB)
        Vector(("positionA", p.mentionIdA, p.positionA), ("positionB", p.mentionIdB, p.positionB))
          .foreach { case (path, id, pos) =>
            AuthorMentionId.parse(id).foreach { case (_, _, idPos) =>
              c.check(
                idPos == pos,
                path,
                ViolationCode.Inconsistent,
                s"position $pos differs from the mention ID position $idPos"
              )
            }
            c.check(
              pos >= 1 && pos <= p.teamSize,
              path,
              ViolationCode.InvalidValue,
              s"position $pos outside 1..${p.teamSize}"
            )
          }
        c.check(
          p.teamSize >= 2,
          "teamSize",
          ViolationCode.InvalidValue,
          "a pair needs >= 2 authors"
        )
        Provenance.check(c, "provenance", p.provenance)
      }
    }

  /** Shared pair-order rule: a == b is a self-pair; a > b is an unordered pair. */
  def checkPairOrder(c: Checks, path: String, a: String, b: String): Unit = {
    val cmp = IdOrdering.compare(a, b)
    if (cmp == 0) c.fail(path, ViolationCode.SelfPair, s"self-pair '$a'")
    else if (cmp > 0)
      c.fail(
        path,
        ViolationCode.UnorderedPair,
        s"pair ('$a', '$b') is not in canonical order; expected ${CoauthorPair.canonical(a, b)}"
      )
  }
}

/** A publication venue. */
@allowUnknownKeys(false)
final case class Venue(
    schemaVersion: String,
    venueId: String,
    name: String,
    venueType: Option[String],
    issns: Vector[String],
    provenance: Provenance
)

object Venue {
  val SchemaVersion = "venue-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[Venue] = macroRW

  implicit val validator: Validator[Venue] =
    Validator[Venue](SupportedSchemaVersions) { v =>
      Checks.record(v, v.provenance) { c =>
        c.schema("schemaVersion", v.schemaVersion, SupportedSchemaVersions)
        c.id("venueId", v.venueId, VenueId.isValid, "venue")
        c.nonBlank("name", v.name)
        v.issns.zipWithIndex.foreach { case (s, i) => c.nonBlank(s"issns[$i]", s) }
        Provenance.check(c, "provenance", v.provenance)
      }
    }
}

/** A research institution. `rorId` is the bare lowercase ROR suffix when known. */
@allowUnknownKeys(false)
final case class Institution(
    schemaVersion: String,
    institutionId: String,
    name: String,
    rorId: Option[String],
    countryCode: Option[String],
    provenance: Provenance
)

object Institution {
  val SchemaVersion = "institution-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[Institution] = macroRW

  implicit val validator: Validator[Institution] =
    Validator[Institution](SupportedSchemaVersions) { i =>
      Checks.record(i, i.provenance) { c =>
        c.schema("schemaVersion", i.schemaVersion, SupportedSchemaVersions)
        c.id("institutionId", i.institutionId, InstitutionId.isValid, "institution")
        c.nonBlank("name", i.name)
        c.optId("rorId", i.rorId, Ror.isCanonicalBare, "ROR")
        if (i.institutionId.startsWith(InstitutionId.RorPrefix))
          c.check(
            i.rorId.contains(i.institutionId.substring(InstitutionId.RorPrefix.length)),
            "rorId",
            ViolationCode.Inconsistent,
            "a ror: institution ID must carry the same rorId"
          )
        i.countryCode.foreach { cc =>
          c.check(
            cc.length == 2 && cc.forall(ch => ch >= 'A' && ch <= 'Z'),
            "countryCode",
            ViolationCode.InvalidValue,
            s"country code '$cc' is not two uppercase letters"
          )
        }
        Provenance.check(c, "provenance", i.provenance)
      }
    }
}

/** A research topic. */
@allowUnknownKeys(false)
final case class Topic(
    schemaVersion: String,
    topicId: String,
    name: String,
    description: Option[String],
    provenance: Provenance
)

object Topic {
  val SchemaVersion = "topic-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[Topic] = macroRW

  implicit val validator: Validator[Topic] =
    Validator[Topic](SupportedSchemaVersions) { t =>
      Checks.record(t, t.provenance) { c =>
        c.schema("schemaVersion", t.schemaVersion, SupportedSchemaVersions)
        c.id("topicId", t.topicId, TopicId.isValid, "topic")
        c.nonBlank("name", t.name)
        Provenance.check(c, "provenance", t.provenance)
      }
    }
}
