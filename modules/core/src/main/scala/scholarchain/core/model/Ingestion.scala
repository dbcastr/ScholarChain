package scholarchain.core.model

import scholarchain.core.ids.{
  AuthorMentionId,
  ContentHash,
  DblpKey,
  Doi,
  InstitutionId,
  Omid,
  OpenAlexEntity,
  OpenAlexId,
  Orcid,
  RunId,
  SnapshotDate,
  VersionLabel,
  WorkId
}
import scholarchain.core.validation.{Checks, Validator, ViolationCode}
import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/*
 * Ingestion-stage data contracts produced by the Hadoop stage and consumed by entity resolution
 * (Phase 5) and Spark (Phase 6) through versioned files. Promoted from the Phase 04 hadoop drafts
 * with the same wire shapes; see each record for the validation it adds.
 */

/** One validation or parse failure attached to a reject. Same shape as a core Violation. */
@allowUnknownKeys(false)
final case class RejectViolation(path: String, code: String, message: String)

object RejectViolation {
  implicit val rw: ReadWriter[RejectViolation] = macroRW
}

/**
 * A rejected input record (or, when `recordRetained` is true, a rejected value inside a record that
 * was otherwise retained). Rejects are never silently dropped: every reject is counted and written.
 *
 * A reject carries flattened provenance instead of a [[Provenance]] value, because the record it
 * describes may have no usable source record ID: `source` and `snapshot` name the dataset,
 * `inputFile` and `inputLocator` locate the raw bytes, `rawContentHash` fingerprints them, and
 * `runId`, `producer`, `producerVersion` name the run and job.
 *
 * @param inputLocator
 *   where the raw record starts: `byte:<offset>` (XML record readers), `line-byte:<offset>` (JSON
 *   Lines), or `file` (whole-file inputs); offsets are non-negative decimal integers
 * @param reasonCode
 *   stable machine-readable reason, `[A-Z][A-Z0-9_]*`
 * @param rawExcerpt
 *   a bounded prefix of the raw record (the bound is configuration, `hadoop.rejects`)
 * @param rawLength
 *   length of the complete raw record in bytes
 * @param rawContentHash
 *   `sha256:<hex64>` of the complete raw record bytes
 */
@allowUnknownKeys(false)
final case class RejectRecord(
    schemaVersion: String,
    stage: String,
    source: SourceType,
    snapshot: String,
    inputFile: String,
    inputLocator: String,
    sourceRecordId: Option[String],
    reasonCode: String,
    violations: Vector[RejectViolation],
    recordRetained: Boolean,
    rawExcerpt: String,
    rawLength: Long,
    rawContentHash: String,
    runId: String,
    producer: String,
    producerVersion: String
)

object RejectRecord {
  val SchemaVersion = "reject-record-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[RejectRecord] = macroRW

  private val Locator = """(byte|line-byte):(0|[1-9][0-9]{0,18})|file""".r
  private val ReasonCode = """[A-Z][A-Z0-9_]*""".r

  def isValidLocator(s: String): Boolean = s != null && Locator.pattern.matcher(s).matches()
  def isValidReasonCode(s: String): Boolean = s != null && ReasonCode.pattern.matcher(s).matches()

  implicit val validator: Validator[RejectRecord] =
    Validator[RejectRecord](SupportedSchemaVersions) { r =>
      Checks.structure(r) { c =>
        c.schema("schemaVersion", r.schemaVersion, SupportedSchemaVersions)
        c.nonBlank("stage", r.stage)
        c.check(
          SnapshotDate.isValid(r.snapshot),
          "snapshot",
          ViolationCode.MissingProvenance,
          s"snapshot '${r.snapshot}' is not YYYY-MM-DD"
        )
        c.check(
          r.inputFile.trim.nonEmpty,
          "inputFile",
          ViolationCode.MissingProvenance,
          "missing input file"
        )
        c.check(
          isValidLocator(r.inputLocator),
          "inputLocator",
          ViolationCode.MissingProvenance,
          s"'${r.inputLocator}' is not byte:<n>, line-byte:<n>, or file"
        )
        r.sourceRecordId.foreach(s => c.nonBlank("sourceRecordId", s))
        c.check(
          isValidReasonCode(r.reasonCode),
          "reasonCode",
          ViolationCode.InvalidValue,
          s"'${r.reasonCode}' is not an upper-case reason code"
        )
        r.violations.zipWithIndex.foreach { case (v, i) =>
          c.nonBlank(s"violations[$i].code", v.code)
        }
        c.nonNegative("rawLength", r.rawLength)
        c.check(
          ContentHash.isValid(r.rawContentHash),
          "rawContentHash",
          ViolationCode.MissingProvenance,
          "raw content hash is not sha256:<hex64>"
        )
        c.check(
          RunId.isValid(r.runId),
          "runId",
          ViolationCode.MissingProvenance,
          s"missing or malformed run ID '${r.runId}'"
        )
        c.check(
          r.producer.trim.nonEmpty,
          "producer",
          ViolationCode.MissingProvenance,
          "missing producer"
        )
        c.check(
          VersionLabel.isValid(r.producerVersion),
          "producerVersion",
          ViolationCode.MissingProvenance,
          s"missing or malformed producer version '${r.producerVersion}'"
        )
      }
    }
}

/**
 * Researcher identity evidence from one profile-like source record: an ORCID record summary
 * (`source = orcid`, `sourceRecordId` = `orcid` = the canonical ORCID iD) or an OpenAlex author
 * (`source = openalex`, `sourceRecordId` = `openAlexAuthorId` = the canonical `A<digits>` ID).
 * Evidence only, never a researcher identity by itself.
 *
 * `institutionIds` and `workDois` (canonical bare DOIs) are canonical sets. `nameVariants` and
 * `rawAffiliations` keep source order.
 */
@allowUnknownKeys(false)
final case class ResearcherProfileEvidence(
    schemaVersion: String,
    source: SourceType,
    sourceRecordId: String,
    orcid: Option[String],
    openAlexAuthorId: Option[String],
    displayName: String,
    normalizedName: String,
    nameVariants: Vector[String],
    institutionIds: Vector[String],
    rawAffiliations: Vector[String],
    workDois: Vector[String],
    provenance: Provenance
)

object ResearcherProfileEvidence {
  val SchemaVersion = "researcher-profile-evidence-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)

  /** Datasets that publish researcher profiles. */
  val ProfileSources: Set[SourceType] = Set(SourceType.Orcid, SourceType.OpenAlex)

  implicit val rw: ReadWriter[ResearcherProfileEvidence] = macroRW

  private def isOpenAlexAuthor(s: String): Boolean =
    OpenAlexId.kindOf(s).contains(OpenAlexEntity.Author)

  implicit val validator: Validator[ResearcherProfileEvidence] =
    Validator[ResearcherProfileEvidence](SupportedSchemaVersions) { p =>
      Checks.record(p, p.provenance) { c =>
        c.schema("schemaVersion", p.schemaVersion, SupportedSchemaVersions)
        c.check(
          ProfileSources.contains(p.source),
          "source",
          ViolationCode.InvalidValue,
          s"'${p.source.wire}' does not publish researcher profiles (orcid, openalex)"
        )
        c.nonBlank("sourceRecordId", p.sourceRecordId)
        c.nonBlank("displayName", p.displayName)
        c.nonBlank("normalizedName", p.normalizedName)
        c.optId("orcid", p.orcid, Orcid.isCanonical, "ORCID")
        c.optId("openAlexAuthorId", p.openAlexAuthorId, isOpenAlexAuthor, "OpenAlex author")
        p.source match {
          case SourceType.Orcid =>
            c.check(
              p.orcid.contains(p.sourceRecordId),
              "orcid",
              ViolationCode.Inconsistent,
              "an ORCID profile must carry its own iD as orcid and sourceRecordId"
            )
          case SourceType.OpenAlex =>
            c.check(
              p.openAlexAuthorId.contains(p.sourceRecordId),
              "openAlexAuthorId",
              ViolationCode.Inconsistent,
              "an OpenAlex author profile must carry its own ID as openAlexAuthorId and sourceRecordId"
            )
          case _ => ()
        }
        p.nameVariants.zipWithIndex.foreach { case (n, i) => c.nonBlank(s"nameVariants[$i]", n) }
        c.ids("institutionIds", p.institutionIds, InstitutionId.isValid, "institution")
        c.canonicalSet("institutionIds", p.institutionIds)
        c.ids("workDois", p.workDois, Doi.isCanonical, "canonical DOI")
        c.canonicalSet("workDois", p.workDois)
        Provenance.check(c, "provenance", p.provenance)
        Provenance.checkOwnSource(c, "provenance", p.provenance, p.source, p.sourceRecordId)
      }
    }
}

/**
 * One side of a citation, with every exact identifier the source lists for it. `dois` are canonical
 * bare DOIs, `openAlexWorkIds` canonical `W<digits>`, `omids` `omid:br/<digits>`; `otherIds` are
 * other identifiers verbatim (`<scheme>:<value>`). Each list is a canonical set. `workId` is set
 * only when the endpoint's identifiers determine one work ID; it must then be one of `doi:<dois>`,
 * `openalex:<openAlexWorkIds>`, or one of `omids`.
 */
@allowUnknownKeys(false)
final case class CitationEndpoint(
    workId: Option[String],
    dois: Vector[String],
    openAlexWorkIds: Vector[String],
    omids: Vector[String],
    otherIds: Vector[String]
)

object CitationEndpoint {
  implicit val rw: ReadWriter[CitationEndpoint] = macroRW

  def check(c: Checks, path: String, e: CitationEndpoint): Unit = {
    c.optId(s"$path.workId", e.workId, WorkId.isValid, "work")
    c.ids(s"$path.dois", e.dois, Doi.isCanonical, "canonical DOI")
    c.ids(
      s"$path.openAlexWorkIds",
      e.openAlexWorkIds,
      s => OpenAlexId.kindOf(s).contains(OpenAlexEntity.Work),
      "OpenAlex work"
    )
    c.ids(s"$path.omids", e.omids, Omid.isBibliographicResource, "OMID")
    e.otherIds.zipWithIndex.foreach { case (o, i) => c.nonBlank(s"$path.otherIds[$i]", o) }
    c.canonicalSet(s"$path.dois", e.dois)
    c.canonicalSet(s"$path.openAlexWorkIds", e.openAlexWorkIds)
    c.canonicalSet(s"$path.omids", e.omids)
    c.canonicalSet(s"$path.otherIds", e.otherIds)
    c.check(
      e.dois.nonEmpty || e.openAlexWorkIds.nonEmpty || e.omids.nonEmpty || e.otherIds.nonEmpty,
      path,
      ViolationCode.EmptyField,
      "a citation endpoint needs at least one identifier"
    )
    e.workId.foreach { w =>
      val allowed = e.dois.map(WorkId.DoiPrefix + _) ++
        e.openAlexWorkIds.map(WorkId.OpenAlexPrefix + _) ++ e.omids
      c.check(
        allowed.contains(w),
        s"$path.workId",
        ViolationCode.Inconsistent,
        s"work ID '$w' is not one of the endpoint's identifiers"
      )
    }
  }
}

/**
 * One citation edge from OpenCitations, keyed by its OCI (`<digits>-<digits>`). `creation` is the
 * publication date of the citing work as published (`YYYY`, `YYYY-MM`, or `YYYY-MM-DD`); `timespan`
 * is an ISO-8601 duration of whole years, months, and days, optionally negative (for example `P5Y`,
 * `P1Y2M3D`, `-P2M`).
 */
@allowUnknownKeys(false)
final case class CitationLink(
    schemaVersion: String,
    oci: String,
    citing: CitationEndpoint,
    cited: CitationEndpoint,
    creation: Option[String],
    timespan: Option[String],
    journalSelfCitation: Option[Boolean],
    authorSelfCitation: Option[Boolean],
    provenance: Provenance
)

object CitationLink {
  val SchemaVersion = "citation-link-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[CitationLink] = macroRW

  private val Oci = """[0-9]+-[0-9]+""".r
  private val PartialDate = """[0-9]{4}(-(0[1-9]|1[0-2])(-(0[1-9]|[12][0-9]|3[01]))?)?""".r
  private val Duration = """-?P(?=[0-9])([0-9]+Y)?([0-9]+M)?([0-9]+D)?""".r

  def isValidOci(s: String): Boolean = s != null && Oci.pattern.matcher(s).matches()

  implicit val validator: Validator[CitationLink] =
    Validator[CitationLink](SupportedSchemaVersions) { l =>
      Checks.record(l, l.provenance) { c =>
        c.schema("schemaVersion", l.schemaVersion, SupportedSchemaVersions)
        c.id("oci", l.oci, isValidOci, "OCI")
        CitationEndpoint.check(c, "citing", l.citing)
        CitationEndpoint.check(c, "cited", l.cited)
        l.creation.foreach { d =>
          c.check(
            PartialDate.pattern.matcher(d).matches(),
            "creation",
            ViolationCode.InvalidValue,
            s"'$d' is not YYYY, YYYY-MM, or YYYY-MM-DD"
          )
        }
        l.timespan.foreach { t =>
          c.check(
            Duration.pattern.matcher(t).matches(),
            "timespan",
            ViolationCode.InvalidValue,
            s"'$t' is not an ISO-8601 duration of years, months, and days"
          )
        }
        Provenance.check(c, "provenance", l.provenance)
        Provenance.checkOwnSource(c, "provenance", l.provenance, SourceType.OpenCitations, l.oci)
      }
    }
}

/**
 * Abstract text of one work from one source record. `contentHash` is `ContentHash.ofText(text)`
 * (exact text, no normalization); the work's `WorkRecord.abstractTextRef` holds the same value.
 */
@allowUnknownKeys(false)
final case class WorkAbstract(
    schemaVersion: String,
    workId: String,
    source: SourceType,
    sourceRecordId: String,
    text: String,
    contentHash: String,
    provenance: Provenance
)

object WorkAbstract {
  val SchemaVersion = "work-abstract-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[WorkAbstract] = macroRW

  /** The abstract with `contentHash` computed from `text`. */
  def of(
      workId: String,
      source: SourceType,
      sourceRecordId: String,
      text: String,
      provenance: Provenance
  ): WorkAbstract =
    WorkAbstract(
      SchemaVersion,
      workId,
      source,
      sourceRecordId,
      text,
      ContentHash.ofText(text),
      provenance
    )

  implicit val validator: Validator[WorkAbstract] =
    Validator[WorkAbstract](SupportedSchemaVersions) { a =>
      Checks.record(a, a.provenance) { c =>
        c.schema("schemaVersion", a.schemaVersion, SupportedSchemaVersions)
        c.id("workId", a.workId, WorkId.isValid, "work")
        c.nonBlank("sourceRecordId", a.sourceRecordId)
        c.nonBlank("text", a.text)
        c.check(
          a.contentHash == ContentHash.ofText(a.text),
          "contentHash",
          ViolationCode.IdMismatch,
          "content hash differs from the text"
        )
        Provenance.check(c, "provenance", a.provenance)
        Provenance.checkOwnSource(c, "provenance", a.provenance, a.source, a.sourceRecordId)
      }
    }
}

/**
 * A record that carries an exact identifier, as listed in an [[ExactIdGroup]]. `ref` is unique per
 * record (or mention) within a run. `ids` are the member's exact identifiers, each with an `idType`
 * from `ExactIdGroup.MemberIdTypes`, in producer order without duplicates.
 *
 * `recordKind` is one of `ExactIdGroup.RecordKinds`: `work`, `mention` (then `mentionId` is set),
 * `profile`, `profile-claim` (a work DOI listed on a profile; its `ids` are the profile's own IDs,
 * not the group key), or `citation-endpoint`.
 */
@allowUnknownKeys(false)
final case class IdMember(
    ref: String,
    recordKind: String,
    source: SourceType,
    sourceRecordId: String,
    workId: Option[String],
    mentionId: Option[String],
    ids: Vector[ExternalId]
)

object IdMember {
  implicit val rw: ReadWriter[IdMember] = macroRW
}

/**
 * Join preparation for one exact identifier key held by two or more members.
 *
 * `idKey` is `ExactIdGroup.keyOf(memberIdType, value)`: `doi:<doi>`, `dblp:<key>`,
 * `openalex:W<digits>`, `openalex:A<digits>`, `omid:br/<digits>`, or `orcid:<iD>`; `idType` is the
 * text before the first `:` (`doi`, `dblp`, `openalex`, `omid`, `orcid`). `members` are sorted by
 * `ref` and capped by configuration (`hadoop.identifiers.maxGroupMembers`); `memberCount` is always
 * exact and `truncated` is true exactly when `memberCount` exceeds the listed members.
 * `duplicateWithinSource` marks an identifier carried by two or more distinct records of one
 * source. `sourceTypes` (canonical set of SourceType wire values) covers every member's source,
 * including unlisted members. `conflictTypes` (canonical set of member ID types) lists other exact
 * identifier types on which members disagree.
 */
@allowUnknownKeys(false)
final case class ExactIdGroup(
    schemaVersion: String,
    idKey: String,
    idType: String,
    memberCount: Long,
    members: Vector[IdMember],
    truncated: Boolean,
    sourceTypes: Vector[String],
    duplicateWithinSource: Boolean,
    conflictTypes: Vector[String],
    provenance: Provenance
)

object ExactIdGroup {
  val SchemaVersion = "exact-id-group-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[ExactIdGroup] = macroRW

  /** Exact identifier types carried by members, mapped to the group `idType` of their key. */
  val MemberIdTypes: Map[String, String] = Map(
    "doi" -> "doi",
    "dblp" -> "dblp",
    "openalex-work" -> "openalex",
    "openalex-author" -> "openalex",
    "omid" -> "omid",
    "orcid" -> "orcid"
  )

  val GroupIdTypes: Set[String] = MemberIdTypes.values.toSet

  val RecordKinds: Set[String] =
    Set("work", "mention", "profile", "profile-claim", "citation-endpoint")

  /** True when `value` is canonical for the member ID type `idType`. */
  def isValidMemberId(idType: String, value: String): Boolean = value != null &&
    (idType match {
      case "doi" => Doi.isCanonical(value)
      case "dblp" => DblpKey.isValid(value)
      case "openalex-work" => OpenAlexId.kindOf(value).contains(OpenAlexEntity.Work)
      case "openalex-author" => OpenAlexId.kindOf(value).contains(OpenAlexEntity.Author)
      case "omid" => Omid.isBibliographicResource(value)
      case "orcid" => Orcid.isCanonical(value)
      case _ => false
    })

  /** The group key of a member identifier, or `None` for an unknown type or invalid value. */
  def keyOf(idType: String, value: String): Option[String] =
    if (!isValidMemberId(idType, value)) None
    else
      Some(idType match {
        case "doi" => "doi:" + value
        case "dblp" => "dblp:" + value
        case "openalex-work" | "openalex-author" => "openalex:" + value
        case "omid" => value
        case _ => "orcid:" + value
      })

  /** True when `idKey` is a valid group key whose type prefix is `idType`. */
  def isValidKey(idType: String, idKey: String): Boolean =
    idKey != null && idKey.takeWhile(_ != ':') == idType && {
      val rest = idKey.substring(math.min(idKey.length, idType.length + 1))
      idType match {
        case "doi" => isValidMemberId("doi", rest)
        case "dblp" => isValidMemberId("dblp", rest)
        case "openalex" =>
          isValidMemberId("openalex-work", rest) || isValidMemberId("openalex-author", rest)
        case "omid" => isValidMemberId("omid", idKey)
        case "orcid" => isValidMemberId("orcid", rest)
        case _ => false
      }
    }

  private def checkMember(c: Checks, path: String, m: IdMember, idKey: String): Unit = {
    c.nonBlank(s"$path.ref", m.ref)
    c.check(
      RecordKinds.contains(m.recordKind),
      s"$path.recordKind",
      ViolationCode.InvalidValue,
      s"unknown record kind '${m.recordKind}'"
    )
    c.nonBlank(s"$path.sourceRecordId", m.sourceRecordId)
    c.optId(s"$path.workId", m.workId, WorkId.isValid, "work")
    c.optId(s"$path.mentionId", m.mentionId, AuthorMentionId.isValid, "author mention")
    if (m.recordKind == "mention")
      c.check(
        m.mentionId.isDefined,
        s"$path.mentionId",
        ViolationCode.Inconsistent,
        "a mention member must carry its mention ID"
      )
    c.check(m.ids.nonEmpty, s"$path.ids", ViolationCode.EmptyField, "a member needs an ID")
    c.check(
      m.ids.distinct.size == m.ids.size,
      s"$path.ids",
      ViolationCode.DuplicateValue,
      "duplicate IDs"
    )
    m.ids.zipWithIndex.foreach { case (e, i) =>
      if (!MemberIdTypes.contains(e.idType))
        c.fail(
          s"$path.ids[$i].idType",
          ViolationCode.InvalidValue,
          s"unknown ID type '${e.idType}'"
        )
      else c.id(s"$path.ids[$i].value", e.value, isValidMemberId(e.idType, _), e.idType)
    }
    if (m.recordKind != "profile-claim")
      c.check(
        m.ids.exists(e => keyOf(e.idType, e.value).contains(idKey)),
        s"$path.ids",
        ViolationCode.Inconsistent,
        s"member does not carry the group key '$idKey'"
      )
  }

  implicit val validator: Validator[ExactIdGroup] =
    Validator[ExactIdGroup](SupportedSchemaVersions) { g =>
      Checks.record(g, g.provenance) { c =>
        c.schema("schemaVersion", g.schemaVersion, SupportedSchemaVersions)
        c.check(
          GroupIdTypes.contains(g.idType),
          "idType",
          ViolationCode.InvalidValue,
          s"unknown group ID type '${g.idType}'"
        )
        c.id("idKey", g.idKey, isValidKey(g.idType, _), s"${g.idType} group key")
        c.check(g.members.nonEmpty, "members", ViolationCode.EmptyField, "no member listed")
        c.check(
          g.memberCount >= 2L && g.memberCount >= g.members.size.toLong,
          "memberCount",
          ViolationCode.Inconsistent,
          "memberCount must be >= 2 and >= the listed members"
        )
        c.check(
          g.truncated == (g.memberCount > g.members.size.toLong),
          "truncated",
          ViolationCode.Inconsistent,
          "truncated must be true exactly when memberCount exceeds the listed members"
        )
        g.members.zipWithIndex.foreach { case (m, i) => checkMember(c, s"members[$i]", m, g.idKey) }
        c.canonicalSet("members", g.members.map(_.ref))
        g.sourceTypes.zipWithIndex.foreach { case (s, i) =>
          c.check(
            SourceType.fromWire(s).isDefined,
            s"sourceTypes[$i]",
            ViolationCode.InvalidValue,
            s"unknown source type '$s'"
          )
        }
        c.canonicalSet("sourceTypes", g.sourceTypes)
        c.check(
          g.members.forall(m => g.sourceTypes.contains(m.source.wire)),
          "sourceTypes",
          ViolationCode.Inconsistent,
          "sourceTypes must include every member's source"
        )
        g.conflictTypes.zipWithIndex.foreach { case (t, i) =>
          c.check(
            MemberIdTypes.contains(t),
            s"conflictTypes[$i]",
            ViolationCode.InvalidValue,
            s"unknown ID type '$t'"
          )
        }
        c.canonicalSet("conflictTypes", g.conflictTypes)
        Provenance.check(c, "provenance", g.provenance)
      }
    }
}
