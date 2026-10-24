package scholarchain.core.model

import scholarchain.core.ids.{AuthorMentionId, IdOrdering, MatchCandidateId, WorkId}
import scholarchain.core.json.MapCodecs.sortedDoubleMapRW
import scholarchain.core.validation.{Checks, Validator, ViolationCode}
import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * One side of a match candidate. For RESEARCHER candidates `id` is an author-mention ID whose
 * source and record ID equal `source` and `sourceRecordId`; for WORK candidates `id` is a work ID
 * and equals `workId`. `workId` is always the work the side belongs to.
 */
@allowUnknownKeys(false)
final case class CandidateRef(
    id: String,
    source: SourceType,
    sourceRecordId: String,
    workId: String
)

object CandidateRef {
  implicit val rw: ReadWriter[CandidateRef] = macroRW

  /** Side key `<id>|<sourceType>|<sourceRecordId>`; sides are ordered by it under IdOrdering. */
  def key(r: CandidateRef): String = s"${r.id}|${r.source.wire}|${r.sourceRecordId}"
}

/**
 * A pair of records that share at least one bounded blocking key, with deterministic features. Not
 * a decision: entity resolution decides (MatchDecision).
 *
 *   - `a` and `b` are distinct and canonical: `key(a) < key(b)` under IdOrdering.
 *   - `candidateId` is `MatchCandidateId.of(entityKind, key(a), key(b), blockingPolicyVersion)`.
 *   - `features` is non-empty, with finite values; written with keys sorted.
 *   - `blockKeys` is a non-empty canonical set of the blocking keys the pair shares.
 *   - `provenance` names both sides' source datasets and source record IDs.
 */
@allowUnknownKeys(false)
final case class MatchCandidate(
    schemaVersion: String,
    candidateId: String,
    entityKind: MatchEntityKind,
    a: CandidateRef,
    b: CandidateRef,
    features: Map[String, Double],
    blockKeys: Vector[String],
    blockingPolicyVersion: String,
    featurePolicyVersion: String,
    provenance: Provenance
)

object MatchCandidate {
  val SchemaVersion = "match-candidate-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[MatchCandidate] = macroRW

  /** The candidate ID of two sides (in either order). */
  def idOf(
      kind: MatchEntityKind,
      x: CandidateRef,
      y: CandidateRef,
      blockingPolicyVersion: String
  ): Either[String, String] =
    MatchCandidateId.of(kind, CandidateRef.key(x), CandidateRef.key(y), blockingPolicyVersion)

  /**
   * Builds a canonical candidate: orders the sides, canonicalizes `blockKeys`, and computes the ID.
   * The result still has to pass the validator (producers encode through CoreJson).
   */
  def create(
      kind: MatchEntityKind,
      x: CandidateRef,
      y: CandidateRef,
      features: Map[String, Double],
      blockKeys: Vector[String],
      blockingPolicyVersion: String,
      featurePolicyVersion: String,
      provenance: Provenance
  ): Either[String, MatchCandidate] =
    idOf(kind, x, y, blockingPolicyVersion).map { id =>
      val (a, b) =
        if (IdOrdering.compare(CandidateRef.key(x), CandidateRef.key(y)) < 0) (x, y) else (y, x)
      MatchCandidate(
        SchemaVersion,
        id,
        kind,
        a,
        b,
        features,
        IdOrdering.canonicalSet(blockKeys),
        blockingPolicyVersion,
        featurePolicyVersion,
        provenance
      )
    }

  private def checkSide(c: Checks, path: String, kind: MatchEntityKind, r: CandidateRef): Unit = {
    c.nonBlank(s"$path.sourceRecordId", r.sourceRecordId)
    c.id(s"$path.workId", r.workId, WorkId.isValid, "work")
    kind match {
      case MatchEntityKind.Researcher =>
        c.id(s"$path.id", r.id, AuthorMentionId.isValid, "author mention")
        AuthorMentionId.parse(r.id).foreach { case (src, srid, _) =>
          c.check(
            src == r.source && srid == r.sourceRecordId,
            s"$path.id",
            ViolationCode.Inconsistent,
            "mention ID names a different source record than source and sourceRecordId"
          )
        }
      case MatchEntityKind.Work =>
        c.id(s"$path.id", r.id, WorkId.isValid, "work")
        c.check(
          r.id == r.workId,
          s"$path.workId",
          ViolationCode.Inconsistent,
          "a WORK candidate side must have id == workId"
        )
    }
  }

  implicit val validator: Validator[MatchCandidate] =
    Validator[MatchCandidate](SupportedSchemaVersions) { m =>
      Checks.record(m, m.provenance) { c =>
        c.schema("schemaVersion", m.schemaVersion, SupportedSchemaVersions)
        checkSide(c, "a", m.entityKind, m.a)
        checkSide(c, "b", m.entityKind, m.b)
        CoauthorPairCandidate.checkPairOrder(c, "a", CandidateRef.key(m.a), CandidateRef.key(m.b))
        c.id("candidateId", m.candidateId, MatchCandidateId.isValid, "match candidate")
        idOf(m.entityKind, m.a, m.b, m.blockingPolicyVersion).foreach { expected =>
          c.check(
            m.candidateId == expected,
            "candidateId",
            ViolationCode.IdMismatch,
            s"candidate ID differs from its formula ('$expected')"
          )
        }
        c.check(m.features.nonEmpty, "features", ViolationCode.EmptyField, "no feature")
        m.features.foreach { case (k, v) =>
          c.nonBlank(s"features{$k}", k)
          c.finite(s"features[$k]", v)
        }
        c.check(m.blockKeys.nonEmpty, "blockKeys", ViolationCode.EmptyField, "no block key")
        m.blockKeys.zipWithIndex.foreach { case (k, i) => c.nonBlank(s"blockKeys[$i]", k) }
        c.canonicalSet("blockKeys", m.blockKeys)
        c.version("blockingPolicyVersion", m.blockingPolicyVersion)
        c.version("featurePolicyVersion", m.featurePolicyVersion)
        Provenance.check(c, "provenance", m.provenance)
        Provenance.checkOwnSource(c, "provenance", m.provenance, m.a.source, m.a.sourceRecordId)
        Provenance.checkOwnSource(c, "provenance", m.provenance, m.b.source, m.b.sourceRecordId)
      }
    }
}
