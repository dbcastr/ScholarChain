package scholarchain.hadoop.contracts

import scholarchain.core.ids.{IdOrdering, WorkId}
import scholarchain.core.model.{MatchEntityKind, Provenance, SourceType}
import scholarchain.core.validation.{Checks, Validator, ViolationCode}
import upickle.default.{macroRW, ReadWriter}

/*
 * Hadoop operational record formats owned by hadoop-engineer (the modules/hadoop tree): conflict,
 * oversize-block, oversize-team, and per-reducer stats. The data contracts the Hadoop stage hands
 * to later stages (WorkRecord, AuthorMention, RejectRecord, ResearcherProfileEvidence,
 * CitationLink, WorkAbstract, ExactIdGroup, MatchCandidate, ...) are core types
 * (scholarchain.core.model) and are not redefined here.
 */

/**
 * A record that could not be consolidated without a choice. `disposition` is `QUARANTINED` (no
 * version retained), `SELECTED` (the retained version), or `NOT_SELECTED` (an alternative written
 * here instead of the main output). `provenance` names the source datasets and snapshots and the
 * source record IDs of this version (capped at `hadoop.provenance.maxSourceRecordIds`), the run,
 * and the consolidating producer; `contentHash` is the version's source content hash when it has
 * one.
 */
final case class ConflictRecord(
    schemaVersion: String,
    stage: String,
    kind: String,
    groupKey: String,
    reasonCode: String,
    disposition: String,
    supportCount: Long,
    recordJson: String,
    provenance: Provenance
)
object ConflictRecord {
  val SchemaVersion = "conflict-record-v1"
  val Dispositions: Set[String] = Set("QUARANTINED", "SELECTED", "NOT_SELECTED")
  implicit val rw: ReadWriter[ConflictRecord] = macroRW
  implicit val validator: Validator[ConflictRecord] =
    Validator[ConflictRecord](Set(SchemaVersion)) { r =>
      Checks.record(r, r.provenance) { c =>
        c.schema("schemaVersion", r.schemaVersion, Set(SchemaVersion))
        c.nonBlank("groupKey", r.groupKey)
        c.nonBlank("reasonCode", r.reasonCode)
        c.check(
          Dispositions.contains(r.disposition),
          "disposition",
          ViolationCode.InvalidValue,
          "unknown disposition"
        )
        c.check(r.supportCount >= 1, "supportCount", ViolationCode.InvalidValue, "must be >= 1")
        Provenance.check(c, "provenance", r.provenance)
      }
    }
}

/**
 * A blocking group larger than `hadoop.blocking.maxBlockSize`: no candidates were generated.
 *
 * `sampleMemberIds` are the first members in sort-key order (at most the configured sample size).
 * `provenance.sources` are the datasets and snapshots of every member; `provenance.sourceRecordIds`
 * are the members' source record IDs, the first `hadoop.provenance.maxSourceRecordIds` in canonical
 * order, with `sourceRecordIdsCapped` set when more existed.
 */
final case class OversizeBlock(
    schemaVersion: String,
    blockKey: String,
    entityKind: MatchEntityKind,
    memberCount: Long,
    limit: Int,
    sampleMemberIds: Vector[String],
    disposition: String,
    blockingPolicyVersion: String,
    sourceRecordIdsCapped: Boolean,
    provenance: Provenance
)
object OversizeBlock {
  val SchemaVersion = "oversize-block-v1"
  implicit val rw: ReadWriter[OversizeBlock] = macroRW
  implicit val validator: Validator[OversizeBlock] =
    Validator[OversizeBlock](Set(SchemaVersion)) { b =>
      Checks.record(b, b.provenance) { c =>
        c.schema("schemaVersion", b.schemaVersion, Set(SchemaVersion))
        c.nonBlank("blockKey", b.blockKey)
        c.check(
          b.memberCount > b.limit.toLong,
          "memberCount",
          ViolationCode.Inconsistent,
          "<= limit"
        )
        c.check(
          b.sampleMemberIds.nonEmpty && b.sampleMemberIds.size.toLong <= b.memberCount,
          "sampleMemberIds",
          ViolationCode.Inconsistent,
          "sample must be non-empty and no larger than memberCount"
        )
        c.version("blockingPolicyVersion", b.blockingPolicyVersion)
        Provenance.check(c, "provenance", b.provenance)
      }
    }
}

/** A publication team larger than `hadoop.teams.maxPairExpansionTeamSize`: pairs not expanded. */
final case class OversizeTeam(
    schemaVersion: String,
    workId: String,
    source: SourceType,
    sourceRecordId: String,
    year: Option[Int],
    teamSize: Int,
    limit: Int,
    potentialPairs: Long,
    disposition: String,
    provenance: Provenance
)
object OversizeTeam {
  val SchemaVersion = "oversize-team-v1"
  implicit val rw: ReadWriter[OversizeTeam] = macroRW
  implicit val validator: Validator[OversizeTeam] =
    Validator[OversizeTeam](Set(SchemaVersion)) { t =>
      Checks.record(t, t.provenance) { c =>
        c.schema("schemaVersion", t.schemaVersion, Set(SchemaVersion))
        c.id("workId", t.workId, WorkId.isValid, "work")
        c.check(t.teamSize > t.limit, "teamSize", ViolationCode.Inconsistent, "<= limit")
        c.check(
          t.potentialPairs == t.teamSize.toLong * (t.teamSize.toLong - 1) / 2,
          "potentialPairs",
          ViolationCode.Inconsistent,
          "potentialPairs must be n * (n - 1) / 2"
        )
        Provenance.check(c, "provenance", t.provenance)
      }
    }
}

/** A maximum observed by one reduce task: `value` and the record that reached it (`witness`). */
final case class StatEntry(name: String, value: Long, witness: String)
object StatEntry {
  implicit val rw: ReadWriter[StatEntry] = macroRW

  /** Larger value wins; on a tie the smaller witness (IdOrdering), so merging is deterministic. */
  def better(x: StatEntry, y: StatEntry): StatEntry =
    if (x.value != y.value) { if (x.value > y.value) x else y }
    else if (IdOrdering.compare(x.witness, y.witness) <= 0) x
    else y
}
