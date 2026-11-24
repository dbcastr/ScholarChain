package scholarchain.storage.dynamodb

import java.nio.charset.StandardCharsets

import scholarchain.core.config.EntityResolutionConfig
import scholarchain.core.ids.{
  AuthorMentionId,
  ContentHash,
  IdOrdering,
  InstitutionId,
  NameKey,
  ResearcherId,
  RunId,
  VersionLabel
}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.Provenance
import scholarchain.core.validation.{Checks, Validator, ViolationCode}
import scholarchain.storage.common.{RejectCode, Retrier, StorageError}
import scholarchain.storage.dynamodb.AttrValue.S
import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * One institution of a researcher: the `core` InstitutionId from the ER record and, when the
 * institution-name source had it, the institution's name (Spark graph-nodes `Institution.name`). A
 * missing name is None, never invented.
 */
@allowUnknownKeys(false)
final case class ResearcherAffiliation(institutionId: String, name: Option[String])
object ResearcherAffiliation {
  implicit val rw: ReadWriter[ResearcherAffiliation] = macroRW
}

/**
 * One entry of the researcher name index (`researcher-name-candidate-v1`, storage-owned): a
 * canonical researcher of one ER run whose every author-mention assignment under the ER policy is
 * ACCEPTED.
 *
 *   - `nameKeys`: the `core` NameKey (`name-key-v1`) keys of the display name and of the ER name
 *     variants, as a canonical set; the index lists the candidate under each key.
 *   - `sourceIds`: the accepted author-mention IDs (`MatchDecision.sourceId` of the accepted
 *     assignments), canonical, at most the load's `maxIdsPerList`; `sourceIdCount` is their total,
 *     so `sourceIdCount > sourceIds.size` means the list is truncated.
 *   - `orcid`, `openAlexAuthorIds` (bounded, with `openAlexAuthorIdCount`): external identifiers
 *     kept as evidence, exactly as the ER record has them.
 *   - `affiliations`: the ER record's institution IDs in IdOrdering, bounded, with
 *     `affiliationCount`; names come from the graph run `affiliationNamesRunId`.
 *   - `confidence`: the minimum confidence over the accepted assignment decisions.
 *   - `erPolicyVersion`, `erRunId`: the ER policy and run that produced the record;
 *     `provenance.runId == erRunId`, `provenance.sourceRecordIds` contains the researcher ID, and
 *     `provenance.contentHash` is the hash of the source CanonicalResearcher's `core` JSON.
 *   - `sourceUri`: where the ER researchers dataset was read.
 */
@allowUnknownKeys(false)
final case class ResearcherNameCandidate(
    schemaVersion: String,
    researcherId: String,
    displayName: String,
    nameKeys: Vector[String],
    sourceIds: Vector[String],
    sourceIdCount: Long,
    orcid: Option[String],
    openAlexAuthorIds: Vector[String],
    openAlexAuthorIdCount: Int,
    affiliations: Vector[ResearcherAffiliation],
    affiliationCount: Int,
    affiliationNamesRunId: Option[String],
    confidence: Double,
    erPolicyVersion: String,
    erRunId: String,
    sourceUri: String,
    provenance: Provenance
)

object ResearcherNameCandidate {
  val SchemaVersion = "researcher-name-candidate-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  val MaxSourceUriBytes = 1024
  implicit val rw: ReadWriter[ResearcherNameCandidate] = macroRW

  private def utf8(s: String): Int = s.getBytes(StandardCharsets.UTF_8).length

  implicit val validator: Validator[ResearcherNameCandidate] =
    Validator[ResearcherNameCandidate](SupportedSchemaVersions) { r =>
      Checks.record(r, r.provenance) { c =>
        c.schema("schemaVersion", r.schemaVersion, SupportedSchemaVersions)
        c.id("researcherId", r.researcherId, ResearcherId.isValid, "researcher")
        c.nonBlank("displayName", r.displayName)
        r.nameKeys.zipWithIndex.foreach { case (k, i) =>
          c.check(
            NameKey.isKey(k),
            s"nameKeys[$i]",
            ViolationCode.InvalidValue,
            "not a name-key-v1 key"
          )
          c.check(
            utf8(k) <= ResearcherNameIndex.MaxNameKeyBytes,
            s"nameKeys[$i]",
            ViolationCode.BoundExceeded,
            s"name key exceeds ${ResearcherNameIndex.MaxNameKeyBytes} UTF-8 bytes"
          )
        }
        c.canonicalSet("nameKeys", r.nameKeys)
        c.ids("sourceIds", r.sourceIds, AuthorMentionId.isValid, "author mention")
        c.canonicalSet("sourceIds", r.sourceIds)
        c.check(
          r.sourceIds.nonEmpty,
          "sourceIds",
          ViolationCode.EmptyField,
          "a candidate has at least one accepted mention"
        )
        c.check(
          r.sourceIdCount >= r.sourceIds.size.toLong,
          "sourceIdCount",
          ViolationCode.Inconsistent,
          "sourceIdCount is below the listed source IDs"
        )
        c.check(
          ResearcherId.orcidOf(r.researcherId) == r.orcid,
          "orcid",
          ViolationCode.Inconsistent,
          "orcid must be set exactly when researcherId is orcid:<that iD>"
        )
        r.openAlexAuthorIds.zipWithIndex.foreach { case (o, i) =>
          c.nonBlank(s"openAlexAuthorIds[$i]", o)
        }
        c.canonicalSet("openAlexAuthorIds", r.openAlexAuthorIds)
        c.check(
          r.openAlexAuthorIdCount >= r.openAlexAuthorIds.size,
          "openAlexAuthorIdCount",
          ViolationCode.Inconsistent,
          "openAlexAuthorIdCount is below the listed IDs"
        )
        r.affiliations.zipWithIndex.foreach { case (a, i) =>
          c.id(
            s"affiliations[$i].institutionId",
            a.institutionId,
            InstitutionId.isValid,
            "institution"
          )
          a.name.foreach(n => c.nonBlank(s"affiliations[$i].name", n))
        }
        c.canonicalSet("affiliations.institutionId", r.affiliations.map(_.institutionId))
        c.check(
          r.affiliationCount >= r.affiliations.size,
          "affiliationCount",
          ViolationCode.Inconsistent,
          "affiliationCount is below the listed affiliations"
        )
        r.affiliationNamesRunId.foreach(x => c.id("affiliationNamesRunId", x, RunId.isValid, "run"))
        c.check(
          r.affiliations.forall(_.name.isEmpty) || r.affiliationNamesRunId.isDefined,
          "affiliationNamesRunId",
          ViolationCode.MissingProvenance,
          "institution names need the graph run that supplied them"
        )
        c.confidence("confidence", r.confidence)
        c.version("erPolicyVersion", r.erPolicyVersion)
        c.id("erRunId", r.erRunId, RunId.isValid, "run")
        c.check(
          r.sourceUri.nonEmpty && !r.sourceUri.exists(_.isWhitespace) &&
            utf8(r.sourceUri) <= MaxSourceUriBytes,
          "sourceUri",
          ViolationCode.MissingProvenance,
          s"sourceUri must be 1..$MaxSourceUriBytes bytes without whitespace"
        )
        Provenance.check(c, "provenance", r.provenance)
        if (r.provenance != null) {
          c.check(
            r.provenance.runId == r.erRunId,
            "provenance.runId",
            ViolationCode.Inconsistent,
            "provenance.runId must equal erRunId"
          )
          c.check(
            r.provenance.sourceRecordIds.contains(r.researcherId),
            "provenance.sourceRecordIds",
            ViolationCode.MissingProvenance,
            "provenance must name the researcher record"
          )
          c.check(
            r.provenance.contentHash.isDefined,
            "provenance.contentHash",
            ViolationCode.MissingProvenance,
            "provenance must carry the source record's content hash"
          )
        }
      }
    }
}

/**
 * A non-resolvable marker of the researcher name index (`researcher-name-marker-v1`,
 * storage-owned): under one name key, a researcher (or a researcher row) of the load's ER run that
 * would have been listed under this key but was excluded from resolvable candidacy. A marker
 * carries no candidate data (no display name, source IDs, affiliations or confidence); it only
 * reveals that a contested or excluded homonym exists, so a lookup can never silently return only
 * the resolvable researchers of a name.
 *
 *   - `nameKey`: the `core` NameKey (`name-key-v1`) key the marker is listed under; one marker per
 *     key, each a self-contained index entry.
 *   - `markerId`: the marker's subject within the run. It is the researcher ID when the exclusion
 *     was decided for a decoded researcher of the run (then `researcherId` holds the same ID), or
 *     `row:<sha256 of the raw row>` for a single researcher row that was refused as a whole
 *     (another run or policy, or a row that does not validate); `researcherId` then holds the row's
 *     researcher ID only when it is a valid one.
 *   - `reason`: the exclusion reason, one of [[ResearcherNameMarker.Reasons]] (the reject code the
 *     load reports for the same researcher or row, or NOT_ACCEPTED for a policy exclusion, which
 *     the load lists in its exclusions report instead of its rejects).
 *   - `erPolicyVersion`, `erRunId`, `sourceUri`: the ER policy, run and researchers dataset of the
 *     load that wrote the marker.
 *   - `provenance`: `runId == erRunId`, `sourceRecordIds` contains `markerId`, `sources` are the
 *     source datasets of the excluded record(s), and `contentHash` is the hash of the excluded
 *     `core` record (or of the raw row, or of the record hashes when several differing records
 *     share one researcher ID).
 */
@allowUnknownKeys(false)
final case class ResearcherNameMarker(
    schemaVersion: String,
    nameKey: String,
    markerId: String,
    researcherId: Option[String],
    reason: String,
    erPolicyVersion: String,
    erRunId: String,
    sourceUri: String,
    provenance: Provenance
)

object ResearcherNameMarker {
  val SchemaVersion = "researcher-name-marker-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[ResearcherNameMarker] = macroRW

  /** Prefix of the marker ID of a refused researcher row: `row:<sha256:hex of the row>`. */
  val RowPrefix = "row:"

  /** Every exclusion reason a marker can carry (stable reject codes). */
  val Reasons: Set[String] = Set(
    RejectCode.NotAccepted,
    RejectCode.DecisionsIncomplete,
    RejectCode.ConflictingDuplicate,
    RejectCode.Oversize,
    RejectCode.ExistingConflict,
    RejectCode.RunMismatch,
    RejectCode.PolicyMismatch,
    RejectCode.ContractViolation,
    RejectCode.MissingProvenance,
    RejectCode.MalformedRow
  )

  def rowMarkerId(rowPayloadHash: String): String = RowPrefix + rowPayloadHash

  def isRowMarkerId(id: String): Boolean =
    id != null && id.startsWith(RowPrefix) && ContentHash.isValid(id.substring(RowPrefix.length))

  private def utf8(s: String): Int = s.getBytes(StandardCharsets.UTF_8).length

  /**
   * The marker of an already-built candidate that could not be written under `nameKey` (for example
   * EXISTING_CONFLICT): the candidate's researcher, run and source provenance, nothing else of it.
   */
  def forCandidate(
      c: ResearcherNameCandidate,
      nameKey: String,
      reason: String
  ): ResearcherNameMarker =
    ResearcherNameMarker(
      SchemaVersion,
      nameKey,
      c.researcherId,
      Some(c.researcherId),
      reason,
      c.erPolicyVersion,
      c.erRunId,
      c.sourceUri,
      Provenance.canonical(
        c.provenance.sources,
        Vector(c.researcherId),
        c.erRunId,
        c.provenance.producer,
        c.provenance.producerVersion,
        c.provenance.contentHash
      )
    )

  implicit val validator: Validator[ResearcherNameMarker] =
    Validator[ResearcherNameMarker](SupportedSchemaVersions) { m =>
      Checks.record(m, m.provenance) { c =>
        c.schema("schemaVersion", m.schemaVersion, SupportedSchemaVersions)
        c.check(
          NameKey.isKey(m.nameKey),
          "nameKey",
          ViolationCode.InvalidValue,
          "not a name-key-v1 key"
        )
        c.check(
          m.nameKey == null || utf8(m.nameKey) <= ResearcherNameIndex.MaxNameKeyBytes,
          "nameKey",
          ViolationCode.BoundExceeded,
          s"name key exceeds ${ResearcherNameIndex.MaxNameKeyBytes} UTF-8 bytes"
        )
        c.optId("researcherId", m.researcherId, ResearcherId.isValid, "researcher")
        c.check(
          isRowMarkerId(m.markerId) ||
            (ResearcherId.isValid(m.markerId) && m.researcherId.contains(m.markerId)),
          "markerId",
          ViolationCode.Inconsistent,
          "markerId must be the marker's researcherId or row:<sha256 of the row>"
        )
        c.check(
          m.reason != null && Reasons.contains(m.reason),
          "reason",
          ViolationCode.InvalidValue,
          "not a marker exclusion reason"
        )
        c.version("erPolicyVersion", m.erPolicyVersion)
        c.id("erRunId", m.erRunId, RunId.isValid, "run")
        c.check(
          m.sourceUri != null && m.sourceUri.nonEmpty && !m.sourceUri.exists(_.isWhitespace) &&
            utf8(m.sourceUri) <= ResearcherNameCandidate.MaxSourceUriBytes,
          "sourceUri",
          ViolationCode.MissingProvenance,
          s"sourceUri must be 1..${ResearcherNameCandidate.MaxSourceUriBytes} bytes without whitespace"
        )
        Provenance.check(c, "provenance", m.provenance)
        if (m.provenance != null) {
          c.check(
            m.provenance.runId == m.erRunId,
            "provenance.runId",
            ViolationCode.Inconsistent,
            "provenance.runId must equal erRunId"
          )
          c.check(
            m.provenance.sourceRecordIds.contains(m.markerId),
            "provenance.sourceRecordIds",
            ViolationCode.MissingProvenance,
            "provenance must name the marker's subject"
          )
          c.check(
            m.provenance.contentHash.isDefined,
            "provenance.contentHash",
            ViolationCode.MissingProvenance,
            "provenance must carry the excluded record's content hash"
          )
        }
      }
    }
}

/**
 * The result of one name lookup: the index entries listed under `nameKey`, at most `limit`, in the
 * index's deterministic entry order. Markers sort before candidates (marker entries by `markerId`,
 * then candidates by researcher ID, both IdOrdering), so a page that holds any candidate has also
 * returned every marker of the name.
 *
 *   - `candidates`: resolvable researchers (every assignment ACCEPTED), researcher-ID order.
 *   - `markers`: excluded or contested homonyms, `markerId` order. Any marker means the name must
 *     not be resolved from this index (it is `contested`).
 *   - Markers count toward `limit`: `possiblyMore` holds when the page is full (`candidates.size +
 *     markers.size == limit`), and then more candidates or markers may exist.
 *   - `mayResolve`: the only state in which a caller may pick a single candidate: at least one
 *     candidate, no marker, and not a full page.
 */
final case class ResearcherNameLookup(
    nameKey: String,
    limit: Int,
    candidates: Vector[ResearcherNameCandidate],
    markers: Vector[ResearcherNameMarker]
) {
  def entryCount: Int = candidates.size + markers.size
  def possiblyMore: Boolean = entryCount >= limit
  def contested: Boolean = markers.nonEmpty
  def mayResolve: Boolean = candidates.nonEmpty && !contested && !possiblyMore
}

/**
 * Item layout of the name index in the EntityLinkCache table (the ER outputs cache). Author-mention
 * IDs start with `mention:`, so the `R#` and `N#` partition values never meet a mention's items,
 * and no item kind has `targetId`, so the sparse `byTarget` index is unaffected.
 *   - EL4, one candidate: `sourceId = R#<researcherId>`, `policyRun = <policyVersion>#<erRunId>`,
 *     holding the candidate JSON and its hash.
 *   - EL5, one name entry per (key, candidate): `sourceId = N#<nameKey>`, `policyRun =
 *     <policyVersion>#<erRunId>#<researcherId>`, holding the researcher ID and the hash of the
 *     candidate it was written for.
 *   - EL5, one marker entry per (key, marker): `sourceId = N#<nameKey>`, `policyRun =
 *     <policyVersion>#<erRunId>#!<markerId>`, holding the marker JSON and its hash (self-contained:
 *     a marker has no EL4 item).
 * One `begins_with <policyVersion>#<erRunId>#` Query lists the markers and candidates of a name in
 * entry order (UTF-8 byte order, which is IdOrdering). Researcher IDs start with a lowercase letter
 * (`orcid:`, `sc-researcher:`) and `!` (0x21) sorts below every letter, so markers come first.
 * Version labels and run IDs contain no `#`, so a prefix never matches another policy or run.
 */
object NameIndexKeys {
  val CandidateAttr = "candidateJson"
  val CandidateHashAttr = "candidateHash"
  val MarkerAttr = "markerJson"
  val ResearcherAttr = "researcherId"
  val KindAttr = "itemKind"
  val CandidateKind = "NAME_CANDIDATE"
  val NameEntryKind = "NAME_ENTRY"
  val MarkerKind = "NAME_MARKER"

  /** Sort-key tag of marker entries; sorts before every researcher ID. */
  val MarkerTag = "!"

  def candidatePk(researcherId: String): String = s"R#$researcherId"
  def candidateSk(policyVersion: String, erRunId: String): String = s"$policyVersion#$erRunId"
  def namePk(nameKey: String): String = s"N#$nameKey"
  def namePrefix(policyVersion: String, erRunId: String): String = s"$policyVersion#$erRunId#"
  def nameSk(policyVersion: String, erRunId: String, researcherId: String): String =
    namePrefix(policyVersion, erRunId) + researcherId
  def markerSk(policyVersion: String, erRunId: String, markerId: String): String =
    namePrefix(policyVersion, erRunId) + MarkerTag + markerId

  /** The entry-order key of a candidate (its researcher ID) within one name's prefix. */
  def candidateOrderKey(c: ResearcherNameCandidate): String = c.researcherId

  /** The entry-order key of a marker (`!<markerId>`) within one name's prefix. */
  def markerOrderKey(m: ResearcherNameMarker): String = MarkerTag + m.markerId

  /** The candidate item; its content hash is the hash of the candidate JSON. */
  def candidateItem(c: ResearcherNameCandidate): Either[StorageError, Item.Item] =
    Records.encode(c).map { json =>
      Map(
        "sourceId" -> S(candidatePk(c.researcherId)),
        "policyRun" -> S(candidateSk(c.erPolicyVersion, c.erRunId)),
        KindAttr -> S(CandidateKind),
        ResearcherAttr -> S(c.researcherId),
        CandidateAttr -> S(json),
        ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(json))
      )
    }

  /** The name entry of `nameKey` for a written candidate whose JSON hash is `candidateHash`. */
  def nameItem(nameKey: String, c: ResearcherNameCandidate, candidateHash: String): Item.Item =
    Map(
      "sourceId" -> S(namePk(nameKey)),
      "policyRun" -> S(nameSk(c.erPolicyVersion, c.erRunId, c.researcherId)),
      KindAttr -> S(NameEntryKind),
      ResearcherAttr -> S(c.researcherId),
      CandidateHashAttr -> S(candidateHash),
      ImmutableWrites.ContentHashAttr -> S(
        ContentHash.ofText(
          Vector(nameKey, c.erPolicyVersion, c.erRunId, c.researcherId, candidateHash)
            .mkString("\u0000")
        )
      )
    )

  /** The marker entry of a validated marker; its content hash is the hash of the marker JSON. */
  def markerItem(m: ResearcherNameMarker): Either[StorageError, Item.Item] =
    Records.encode(m).map { json =>
      Map(
        "sourceId" -> S(namePk(m.nameKey)),
        "policyRun" -> S(markerSk(m.erPolicyVersion, m.erRunId, m.markerId)),
        KindAttr -> S(MarkerKind),
        MarkerAttr -> S(json),
        ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(json))
      )
    }
}

/**
 * Read port of the researcher name index: the canonical researchers of one ER run and policy,
 * looked up by `core` NameKey (`name-key-v1`) or by researcher ID. Only researchers whose
 * author-mention assignments under the policy are all ACCEPTED are candidates; every researcher
 * excluded from candidacy leaves a [[ResearcherNameMarker]] under each of its name keys (see
 * ResearcherNameIndexBuilder).
 *
 *   - `candidatesByName(nameKey, limit)`: the [[ResearcherNameLookup]] of `nameKey`: its markers
 *     and candidates in entry order (markers first), together at most `limit`. `limit` must be
 *     within 1..[[ResearcherNameIndex.MaxCandidates]] and `nameKey` a `name-key-v1` key
 *     (`NameKey.isKey`) of at most [[ResearcherNameIndex.MaxNameKeyBytes]] UTF-8 bytes; anything
 *     else is INVALID_REQUEST. A full page means "possibly more". Two researchers sharing a name
 *     are two entries: the index never chooses between them, and a marker means the name must not
 *     be resolved.
 *   - `candidateById(researcherId)`: the candidate of one researcher, if it is a candidate.
 * Implementations are read-only.
 */
trait ResearcherNameIndex {
  def erPolicyVersion: String
  def erRunId: String

  def candidatesByName(nameKey: String, limit: Int): Either[StorageError, ResearcherNameLookup]

  def candidateById(researcherId: String): Either[StorageError, Option[ResearcherNameCandidate]]
}

object ResearcherNameIndex {
  val Version = "researcher-name-index-v1"
  val MaxCandidates = 50

  /**
   * Upper bound of an indexed key, in UTF-8 bytes: far above any real name (rag bounds names at
   * `ragRuntime.maxNameLength` <= 200 characters before keying) and far below DynamoDB's 2048-byte
   * partition-key limit, so an NFKD expansion can never produce an unwritable key. Longer keys are
   * not indexed (reported as rejects) and are refused on lookup.
   */
  val MaxNameKeyBytes = 512

  def checkBinding(erPolicyVersion: String, erRunId: String): Either[StorageError, Unit] =
    if (!VersionLabel.isValid(erPolicyVersion))
      Left(StorageError.Invalid("malformed ER policy version"))
    else if (!RunId.isValid(erRunId)) Left(StorageError.Invalid("malformed ER run ID"))
    else Right(())

  def checkLookup(nameKey: String, limit: Int): Either[StorageError, Unit] =
    if (limit < 1 || limit > MaxCandidates)
      Left(StorageError.Invalid(s"limit $limit outside 1..$MaxCandidates"))
    else if (!NameKey.isKey(nameKey)) Left(StorageError.Invalid("not a name-key-v1 key"))
    else if (nameKey.getBytes(StandardCharsets.UTF_8).length > MaxNameKeyBytes)
      Left(StorageError.Invalid(s"name key exceeds $MaxNameKeyBytes UTF-8 bytes"))
    else Right(())

  /**
   * The DynamoDB-backed index (EntityLinkCache, EL4/EL5) for the configured ER policy
   * (`entityResolution.policyVersion`) and one ER run. Fakes use an InMemoryDynamoStore, deployed
   * services the AWS DynamoDB adapter; the semantics are those of the table.
   */
  def fromConfig(
      store: DynamoStore,
      retrier: Retrier,
      er: EntityResolutionConfig,
      erRunId: String
  ): Either[StorageError, DynamoResearcherNameIndex] =
    DynamoResearcherNameIndex(store, retrier, er.policyVersion, erRunId)
}

/** The name index over the EntityLinkCache table. Read-only; every read is retried. */
final class DynamoResearcherNameIndex private (
    store: DynamoStore,
    retrier: Retrier,
    val erPolicyVersion: String,
    val erRunId: String
) extends ResearcherNameIndex {
  private val T = LogicalTable.EntityLinkCache

  def candidatesByName(nameKey: String, limit: Int): Either[StorageError, ResearcherNameLookup] =
    ResearcherNameIndex.checkLookup(nameKey, limit).flatMap { _ =>
      val prefix = NameIndexKeys.namePrefix(erPolicyVersion, erRunId)
      entries(NameIndexKeys.namePk(nameKey), prefix, limit).flatMap { items =>
        val out
            : Vector[Either[StorageError, Either[ResearcherNameMarker, ResearcherNameCandidate]]] =
          items.map { it =>
            Item.str(it, "policyRun") match {
              case Some(sk) if sk.startsWith(prefix + NameIndexKeys.MarkerTag) =>
                marker(it, nameKey, sk).map(Left(_))
              case Some(sk) if sk.startsWith(prefix) =>
                candidate(it, nameKey, prefix).map(Right(_))
              case _ => Left(StorageError.Corrupt("name entry outside the index's policy and run"))
            }
          }
        out.collectFirst { case Left(e) => e }.toLeft {
          val ok = out.collect { case Right(x) => x }
          ResearcherNameLookup(
            nameKey,
            limit,
            ok.collect { case Right(c) => c }.sortBy(_.researcherId)(IdOrdering),
            ok.collect { case Left(m) => m }.sortBy(_.markerId)(IdOrdering)
          )
        }
      }
    }

  /** An EL5 candidate entry: verified against the EL4 candidate it was written for. */
  private def candidate(
      it: Item.Item,
      nameKey: String,
      prefix: String
  ): Either[StorageError, ResearcherNameCandidate] =
    for {
      _ <-
        if (Item.str(it, NameIndexKeys.KindAttr).contains(NameIndexKeys.NameEntryKind)) Right(())
        else Left(StorageError.Corrupt("name entry has another item kind"))
      rid <- Item.str(it, NameIndexKeys.ResearcherAttr).filter(ResearcherId.isValid)
        .toRight(StorageError.Corrupt("name entry has no valid researcher ID"))
      _ <-
        if (Item.str(it, "policyRun").contains(prefix + rid)) Right(())
        else Left(StorageError.Corrupt(s"name entry key does not name researcher $rid"))
      hash <- Item.str(it, NameIndexKeys.CandidateHashAttr)
        .toRight(StorageError.Corrupt("name entry has no candidate hash"))
      found <- read(rid)
      c <- found match {
        case Some((c, h)) if h == hash => Right(c)
        case Some(_) =>
          Left(StorageError.Corrupt(s"name entry of $rid points at another candidate version"))
        case None => Left(StorageError.Corrupt(s"name entry of $rid has no candidate item"))
      }
      _ <-
        if (c.nameKeys.contains(nameKey)) Right(())
        else Left(StorageError.Corrupt(s"candidate $rid is not listed under this key"))
    } yield c

  /** An EL5 marker entry: its stored hash re-verified, decoded, validated and bound to its key. */
  private def marker(
      it: Item.Item,
      nameKey: String,
      sk: String
  ): Either[StorageError, ResearcherNameMarker] =
    for {
      _ <-
        if (Item.str(it, NameIndexKeys.KindAttr).contains(NameIndexKeys.MarkerKind)) Right(())
        else Left(StorageError.Corrupt("marker entry has another item kind"))
      json <- Records.verified(it, NameIndexKeys.MarkerAttr)
      m <- Records.decode[ResearcherNameMarker](json)
      _ <-
        if (m.nameKey == nameKey) Right(())
        else Left(StorageError.Corrupt(s"marker ${m.markerId} is not listed under this key"))
      _ <-
        if (m.erPolicyVersion == erPolicyVersion && m.erRunId == erRunId) Right(())
        else Left(StorageError.Corrupt(s"marker ${m.markerId} belongs to another policy or run"))
      _ <-
        if (sk == NameIndexKeys.markerSk(erPolicyVersion, erRunId, m.markerId)) Right(())
        else Left(StorageError.Corrupt(s"marker entry key does not name marker ${m.markerId}"))
    } yield m

  def candidateById(researcherId: String): Either[StorageError, Option[ResearcherNameCandidate]] =
    if (!ResearcherId.isValid(researcherId)) Left(StorageError.Invalid("malformed researcher ID"))
    else read(researcherId).map(_.map(_._1))

  /** EL4: the verified candidate and its JSON hash. */
  private def read(rid: String): Either[StorageError, Option[(ResearcherNameCandidate, String)]] =
    retrier
      .run(_ =>
        store.getItem(
          T,
          Map(
            "sourceId" -> S(NameIndexKeys.candidatePk(rid)),
            "policyRun" -> S(NameIndexKeys.candidateSk(erPolicyVersion, erRunId))
          )
        )
      )
      .result
      .flatMap {
        case None => Right(None)
        case Some(it) =>
          for {
            json <- Records.verified(it, NameIndexKeys.CandidateAttr)
            c <- Records.decode[ResearcherNameCandidate](json)
            _ <-
              if (
                c.researcherId == rid && c.erPolicyVersion == erPolicyVersion &&
                c.erRunId == erRunId
              ) Right(())
              else Left(StorageError.Corrupt(s"candidate item of $rid holds another record"))
          } yield Some(c -> ContentHash.ofText(json))
      }

  /** EL5: up to `limit` entries, following continuation keys (bounded by `limit`). */
  private def entries(
      pk: String,
      prefix: String,
      limit: Int
  ): Either[StorageError, Vector[Item.Item]] = {
    var acc = Vector.empty[Item.Item]
    var start: Option[Item.Item] = None
    var err: Option[StorageError] = None
    var done = false
    var pages = 0
    while (!done && err.isEmpty) {
      pages += 1
      retrier
        .run(_ =>
          store.query(
            T,
            None,
            KeyCondition("sourceId", S(pk), Some("policyRun"), Some(prefix)),
            limit - acc.size,
            start
          )
        )
        .result match {
        case Left(e) => err = Some(e)
        case Right(page) =>
          acc = acc ++ page.items
          start = page.lastEvaluatedKey
          done = start.isEmpty || acc.size >= limit || pages > limit
      }
    }
    err.toLeft(acc.take(limit))
  }
}

object DynamoResearcherNameIndex {
  def apply(
      store: DynamoStore,
      retrier: Retrier,
      erPolicyVersion: String,
      erRunId: String
  ): Either[StorageError, DynamoResearcherNameIndex] =
    ResearcherNameIndex.checkBinding(erPolicyVersion, erRunId).map(_ =>
      new DynamoResearcherNameIndex(store, retrier, erPolicyVersion, erRunId)
    )
}

/**
 * An in-memory name index over already-built candidates and markers (rag and service tests). Every
 * candidate and marker must validate and belong to the index's ER policy and run; lookups follow
 * the same rules and entry order as the DynamoDB index (contract-tested together in
 * ResearcherNameIndexSuite).
 */
final class InMemoryResearcherNameIndex private (
    candidates: Vector[ResearcherNameCandidate],
    markers: Vector[ResearcherNameMarker],
    val erPolicyVersion: String,
    val erRunId: String
) extends ResearcherNameIndex {
  private val byId: Map[String, ResearcherNameCandidate] =
    candidates.map(c => c.researcherId -> c).toMap

  def candidatesByName(nameKey: String, limit: Int): Either[StorageError, ResearcherNameLookup] =
    ResearcherNameIndex.checkLookup(nameKey, limit).map { _ =>
      val page: Vector[Either[ResearcherNameMarker, ResearcherNameCandidate]] =
        (markers.filter(_.nameKey == nameKey).map(m =>
          NameIndexKeys.markerOrderKey(m) -> Left(m)
        ) ++
          candidates.filter(_.nameKeys.contains(nameKey))
            .map(c => NameIndexKeys.candidateOrderKey(c) -> Right(c)))
          .sortBy(_._1)(IdOrdering).take(limit).map(_._2)
      ResearcherNameLookup(
        nameKey,
        limit,
        page.collect { case Right(c) => c },
        page.collect { case Left(m) => m }
      )
    }

  def candidateById(researcherId: String): Either[StorageError, Option[ResearcherNameCandidate]] =
    if (!ResearcherId.isValid(researcherId)) Left(StorageError.Invalid("malformed researcher ID"))
    else Right(byId.get(researcherId))
}

object InMemoryResearcherNameIndex {
  def apply(
      candidates: Vector[ResearcherNameCandidate],
      erPolicyVersion: String,
      erRunId: String,
      markers: Vector[ResearcherNameMarker] = Vector.empty
  ): Either[StorageError, InMemoryResearcherNameIndex] =
    for {
      _ <- ResearcherNameIndex.checkBinding(erPolicyVersion, erRunId)
      _ <- candidates.map(c => CoreJson.encode(c).left.map(e => Records.describe(e))).collectFirst {
        case Left(m) => StorageError.Invalid(m)
      }.toLeft(())
      _ <- markers.map(m => CoreJson.encode(m).left.map(e => Records.describe(e))).collectFirst {
        case Left(m) => StorageError.Invalid(m)
      }.toLeft(())
      _ <-
        if (
          candidates.forall(c => c.erPolicyVersion == erPolicyVersion && c.erRunId == erRunId) &&
          markers.forall(m => m.erPolicyVersion == erPolicyVersion && m.erRunId == erRunId)
        ) Right(())
        else Left(StorageError.Invalid("a candidate or marker belongs to another ER policy or run"))
      _ <-
        if (candidates.map(_.researcherId).distinct.size == candidates.size) Right(())
        else Left(StorageError.Invalid("duplicate researcher IDs"))
      _ <-
        if (markers.map(m => (m.nameKey, m.markerId)).distinct.size == markers.size) Right(())
        else Left(StorageError.Invalid("duplicate markers for one name key"))
    } yield new InMemoryResearcherNameIndex(candidates, markers, erPolicyVersion, erRunId)
}
