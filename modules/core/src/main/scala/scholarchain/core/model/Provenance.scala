package scholarchain.core.model

import scholarchain.core.ids.{ContentHash, IdOrdering, RunId, SnapshotDate, VersionLabel}
import scholarchain.core.validation.{Checks, ViolationCode}
import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/** A dataset and its snapshot date (`YYYY-MM-DD`, as in datasets/dataset-manifest.yaml). */
@allowUnknownKeys(false)
final case class SourceSnapshot(source: SourceType, snapshot: String)

object SourceSnapshot {
  implicit val rw: ReadWriter[SourceSnapshot] = macroRW
}

/**
 * Provenance carried by every data record.
 *
 * Both lists are sets in canonical form: distinct and sorted ascending by IdOrdering (`sources` by
 * the key `<sourceType wire>/<snapshot>`), as [[Provenance.canonical]] produces. The validator
 * rejects any other order, so equal provenance has exactly one serialization.
 *
 * @param sources
 *   datasets and snapshots the record derives from (non-empty, distinct, canonical order)
 * @param sourceRecordIds
 *   identifiers of the immediate upstream records (non-empty, distinct, canonical order): source
 *   record keys for parsed records, upstream ScholarChain IDs for derived records
 * @param runId
 *   the run that produced the record (`run-<hex64>`)
 * @param producer
 *   job, stage, or policy name (for example `hadoop.dblp-extract`)
 * @param producerVersion
 *   job or policy version label (for example `dblp-extract-v1`)
 * @param contentHash
 *   `sha256:<hex64>` of the source content where applicable
 */
@allowUnknownKeys(false)
final case class Provenance(
    sources: Vector[SourceSnapshot],
    sourceRecordIds: Vector[String],
    runId: String,
    producer: String,
    producerVersion: String,
    contentHash: Option[String]
)

object Provenance {
  implicit val rw: ReadWriter[Provenance] = macroRW

  /** Checks a non-null provenance value; `path` prefixes every violation path. */
  def check(c: Checks, path: String, p: Provenance): Unit =
    if (p == null) c.fail(path, ViolationCode.MissingProvenance, "provenance is missing")
    else {
      c.check(
        p.sources.nonEmpty,
        s"$path.sources",
        ViolationCode.MissingProvenance,
        "no source dataset"
      )
      p.sources.zipWithIndex.foreach { case (s, i) =>
        c.check(
          SnapshotDate.isValid(s.snapshot),
          s"$path.sources[$i].snapshot",
          ViolationCode.InvalidValue,
          s"snapshot '${s.snapshot}' is not YYYY-MM-DD"
        )
      }
      c.canonicalSet(s"$path.sources", p.sources.map(sourceKey))
      c.check(
        p.sourceRecordIds.nonEmpty,
        s"$path.sourceRecordIds",
        ViolationCode.MissingProvenance,
        "no source record identifier"
      )
      p.sourceRecordIds.zipWithIndex.foreach { case (r, i) =>
        c.check(
          r.trim.nonEmpty,
          s"$path.sourceRecordIds[$i]",
          ViolationCode.MissingProvenance,
          "blank source record identifier"
        )
      }
      c.canonicalSet(s"$path.sourceRecordIds", p.sourceRecordIds)
      c.check(
        RunId.isValid(p.runId),
        s"$path.runId",
        ViolationCode.MissingProvenance,
        s"missing or malformed run ID '${p.runId}'"
      )
      c.check(
        p.producer.trim.nonEmpty,
        s"$path.producer",
        ViolationCode.MissingProvenance,
        "missing producer"
      )
      c.check(
        VersionLabel.isValid(p.producerVersion),
        s"$path.producerVersion",
        ViolationCode.MissingProvenance,
        s"missing or malformed producer version '${p.producerVersion}'"
      )
      p.contentHash.foreach { h =>
        c.check(
          ContentHash.isValid(h),
          s"$path.contentHash",
          ViolationCode.InvalidValue,
          s"content hash '$h' is not sha256:<64 lowercase hex>"
        )
      }
    }

  /**
   * For a record parsed from one source record (WorkRecord, AuthorMention): the provenance must
   * locate that record, so `sources` must include the record's own `source` dataset and
   * `sourceRecordIds` must include its own `sourceRecordId`. Violations are MISSING_PROVENANCE.
   */
  def checkOwnSource(
      c: Checks,
      path: String,
      p: Provenance,
      source: SourceType,
      sourceRecordId: String
  ): Unit =
    if (p != null) {
      c.check(
        p.sources.exists(_.source == source),
        s"$path.sources",
        ViolationCode.MissingProvenance,
        s"provenance does not name the record's own source dataset '${source.wire}'"
      )
      c.check(
        p.sourceRecordIds.contains(sourceRecordId),
        s"$path.sourceRecordIds",
        ViolationCode.MissingProvenance,
        "provenance does not name the record's own source record ID"
      )
    }

  /** The ordering key of a source snapshot: `<sourceType wire>/<snapshot>`. */
  def sourceKey(s: SourceSnapshot): String = s"${s.source.wire}/${s.snapshot}"

  /** Sources in canonical order: distinct, sorted by `sourceKey` under IdOrdering. */
  def canonicalSources(sources: Vector[SourceSnapshot]): Vector[SourceSnapshot] =
    sources.distinct.sortBy(sourceKey)(IdOrdering)

  /** Provenance with both set-valued fields in canonical form (what producers should build). */
  def canonical(
      sources: Vector[SourceSnapshot],
      sourceRecordIds: Vector[String],
      runId: String,
      producer: String,
      producerVersion: String,
      contentHash: Option[String]
  ): Provenance =
    Provenance(
      canonicalSources(sources),
      IdOrdering.canonicalSet(sourceRecordIds),
      runId,
      producer,
      producerVersion,
      contentHash
    )
}

/** Inclusive year window. Valid only when `startYear <= endYear`. */
@allowUnknownKeys(false)
final case class TimeWindow(startYear: Int, endYear: Int) {
  def contains(year: Int): Boolean = year >= startYear && year <= endYear
}

object TimeWindow {
  implicit val rw: ReadWriter[TimeWindow] = macroRW

  /** Smart constructor rejecting start > end. */
  def of(startYear: Int, endYear: Int): Either[String, TimeWindow] =
    if (startYear <= endYear) Right(TimeWindow(startYear, endYear))
    else Left(s"start year $startYear exceeds end year $endYear")

  /**
   * Parses the configuration form `"<start>-<end>"` (for example `"2015-2026"`), four-digit years.
   */
  def parse(s: String): Either[String, TimeWindow] = {
    val m = """([0-9]{4})-([0-9]{4})""".r.pattern.matcher(if (s == null) "" else s)
    if (!m.matches()) Left(s"window '$s' is not YYYY-YYYY")
    else of(m.group(1).toInt, m.group(2).toInt)
  }
}
