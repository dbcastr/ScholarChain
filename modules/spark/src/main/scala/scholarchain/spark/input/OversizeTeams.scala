package scholarchain.spark.input

import scholarchain.core.ids.WorkId
import scholarchain.core.model.{Provenance, SourceType}
import scholarchain.core.validation.{Checks, Validator, ViolationCode}
import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * One record of the Hadoop `oversize-teams` dataset (`oversize-team-v1`): a publication team whose
 * author count exceeds the Hadoop setting `hadoop.teams.maxPairExpansionTeamSize`, so the Hadoop
 * team job wrote the team and all of its authorships but **no** coauthor pair candidates.
 *
 * This is the Hadoop stage's versioned data contract (`modules/hadoop`
 * `contracts/HadoopRecords.scala` `OversizeTeam`, written by `TeamJob` and listed in
 * `graph-export-manifest-v1` as the dataset `oversize-teams`, path `teams/oversize-teams`,
 * partition key `{workId}`). It is mirrored here rather than imported, because the Spark stage may
 * depend on `core` only (CLAUDE.md, module boundaries rule 2): stages exchange versioned files, not
 * compile-time types. The field names, types and invariants below must stay equal to that contract;
 * a new Hadoop schema version is a new entry in [[OversizeTeamRecord.SupportedSchemaVersions]],
 * never a silent best-effort parse.
 *
 * Why the Spark stage must read it: a work listed here contributes to the team measures (P, T, M,
 * which are computed from authorships) but to none of the coauthor edges, so without this dataset
 * every edge-derived measure of its authors would silently leave the work out.
 *
 * Decoding is strict (unknown keys rejected, schema version checked first) and every record passes
 * the validator below before it is used; a record that fails is an input reject, counted and
 * written, never defaulted.
 */
@allowUnknownKeys(false)
final case class OversizeTeamRecord(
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

object OversizeTeamRecord {
  val SchemaVersion = "oversize-team-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)

  /** The only disposition `oversize-team-v1` defines: the team's pairs were not expanded. */
  val PairsNotExpanded = "PAIRS_NOT_EXPANDED"

  implicit val rw: ReadWriter[OversizeTeamRecord] = macroRW

  implicit val validator: Validator[OversizeTeamRecord] =
    Validator[OversizeTeamRecord](SupportedSchemaVersions) { t =>
      Checks.record(t, t.provenance) { c =>
        c.schema("schemaVersion", t.schemaVersion, SupportedSchemaVersions)
        c.id("workId", t.workId, WorkId.isValid, "work")
        c.nonBlank("sourceRecordId", t.sourceRecordId)
        t.year.foreach(y => c.year("year", y))
        c.check(t.limit >= 1, "limit", ViolationCode.InvalidValue, "limit must be >= 1")
        c.check(
          t.teamSize > t.limit,
          "teamSize",
          ViolationCode.Inconsistent,
          "an oversize team is larger than the pair-expansion limit"
        )
        c.check(
          t.potentialPairs == t.teamSize.toLong * (t.teamSize.toLong - 1L) / 2L,
          "potentialPairs",
          ViolationCode.Inconsistent,
          "potentialPairs must be n * (n - 1) / 2"
        )
        c.check(
          t.disposition == PairsNotExpanded,
          "disposition",
          ViolationCode.InvalidValue,
          s"unknown disposition (oversize-team-v1 defines only $PairsNotExpanded)"
        )
        Provenance.check(c, "provenance", t.provenance)
      }
    }
}
