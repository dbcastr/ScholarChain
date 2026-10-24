package scholarchain.hadoop.dblp

import scholarchain.core.ids.{AuthorMentionId, DblpKey, Doi, IdOrdering, Orcid, VenueId, WorkId}
import scholarchain.core.model.{AuthorMention, SourceType, Venue, WorkRecord}
import scholarchain.core.validation.{Validator, ViolationCode}
import scholarchain.hadoop.mr.Counters
import scholarchain.hadoop.sources.{Emission, NormalizeResult, RejectCollector, SourceInput}
import scholarchain.hadoop.sources.NormalizeSupport.*
import scholarchain.hadoop.text.TextNormalization

/** Settings of the dblp normalizer, from the `hadoop.dblp` configuration section. */
final case class DblpSettings(
    retainedRecordTypes: Set[String],
    yearStart: Int,
    yearEnd: Int,
    venuePolicyVersion: String
)

/**
 * dblp normalizer `dblp-normalize-v1`: one raw dblp record to one WorkRecord (with ordered
 * AuthorMentions) plus a derived Venue, or to a reject.
 *
 * Rules (each failure is a reject with a reason code and a counter, never a default):
 *   - incomplete raw record (end of input or size bound before the end tag): TRUNCATED_RECORD
 *   - malformed XML or an entity the DTD does not declare: SCHEMA_FAILURE
 *   - missing or malformed `key`: MISSING_KEY
 *   - record type not in `retainedRecordTypes`: UNSUPPORTED_RECORD
 *   - missing title, missing year, no author: MISSING_REQUIRED_FIELD; non-numeric year:
 *     SCHEMA_FAILURE; year outside the window: OUT_OF_SCOPE
 *   - the assembled record fails the core WorkRecord validator: SCHEMA_FAILURE
 * Value-level problems keep the record and write a value reject (INVALID_IDENTIFIER): an `ee` DOI
 * link or `orcid` attribute that does not validate, or two different DOIs in one record (the DOI is
 * then left empty and the work keeps its dblp-key ID; no DOI is guessed).
 *
 * Work ID: `WorkId.preferred(doi, dblpKey, None, None)`, so a single valid DOI wins. Venue: the
 * `journal` (article) or `booktitle` (other types), with a `sc-venue:` name-hash ID. A derived
 * Venue that fails its contract is a DERIVED_CONTRACT_VIOLATION reject (record retained) and the
 * work then carries no `venueId`: a work references only a Venue that is emitted with it.
 */
object DblpNormalizer {
  val Producer = "hadoop.dblp-normalize"
  val Version = "dblp-normalize-v1"
  private val DoiResolverPrefixes = Vector(
    "https://doi.org/",
    "http://doi.org/",
    "https://dx.doi.org/",
    "http://dx.doi.org/"
  )
  private val S = SourceType.Dblp

  private def isDoiLink(ee: String): Boolean = {
    val lower = ee.trim.toLowerCase(java.util.Locale.ROOT)
    DoiResolverPrefixes.exists(lower.startsWith)
  }

  def normalize(
      in: SourceInput,
      status: String,
      dtd: DtdEntities,
      settings: DblpSettings
  ): NormalizeResult = {
    def reject(srid: Option[String], reason: String, counter: String, path: String, msg: String) =
      rejected(
        S,
        in.reject(Producer, Version, srid, reason, Vector(violation(path, reason, msg))),
        counter
      )

    if (status != DblpRawRecord.Complete)
      reject(
        None,
        status,
        Counters.TruncatedRecord,
        "",
        if (status == DblpRawRecord.Oversize) "record exceeds hadoop.dblp.maxRecordBytes"
        else "input ended before the record's end tag"
      )
    else
      DblpXml.parse(in.raw, dtd) match {
        case Left(e) => reject(None, e.code, Counters.SchemaFailure, "", e.message)
        case Right(p) =>
          p.key.map(_.trim) match {
            case None | Some("") =>
              reject(None, "MISSING_KEY", Counters.MissingKey, "key", "record has no key attribute")
            case Some(k) if !DblpKey.isValid(k) =>
              reject(None, "MALFORMED_KEY", Counters.MissingKey, "key", "key is not a dblp key")
            case Some(k) => fromParsed(in, p, k, settings)
          }
      }
  }

  private def fromParsed(
      in: SourceInput,
      p: DblpParsed,
      key: String,
      settings: DblpSettings
  ): NormalizeResult = {
    def reject(reason: String, counter: String, path: String, msg: String) =
      rejected(
        S,
        in.reject(Producer, Version, Some(key), reason, Vector(violation(path, reason, msg))),
        counter
      )
    val yearParsed: Either[(String, String, String), Int] = p.year match {
      case None => Left(("MISSING_YEAR", Counters.MissingRequiredField, "record has no year"))
      case Some(y) if y.matches("[0-9]{4}") => Right(y.toInt)
      case Some(_) => Left(("MALFORMED_YEAR", Counters.SchemaFailure, "year is not four digits"))
    }
    if (!settings.retainedRecordTypes.contains(p.element))
      reject(
        "UNSUPPORTED_RECORD_TYPE",
        Counters.UnsupportedRecord,
        "element",
        s"record type '${p.element}' is not retained"
      )
    else if (p.title.forall(t => TextNormalization.title(t).isEmpty))
      reject("MISSING_TITLE", Counters.MissingRequiredField, "title", "record has no usable title")
    else if (yearParsed.isLeft) {
      val (r, c, m) = yearParsed.swap.toOption.get
      reject(r, c, "year", m)
    } else if (p.authors.isEmpty)
      reject("NO_AUTHORS", Counters.MissingRequiredField, "author", "record has no author")
    else {
      val year = yearParsed.toOption.get
      if (year < settings.yearStart || year > settings.yearEnd)
        reject(
          "YEAR_OUT_OF_WINDOW",
          Counters.OutOfScope,
          "year",
          s"year $year outside ${settings.yearStart}-${settings.yearEnd}"
        )
      else build(in, p, key, year, settings)
    }
  }

  private def build(
      in: SourceInput,
      p: DblpParsed,
      key: String,
      year: Int,
      settings: DblpSettings
  ): NormalizeResult = {
    val c = new RejectCollector(in, Producer, Version, Some(key))
    def valueReject(path: String, reason: String, msg: String): Unit =
      c.identifier(path, reason, msg)

    // Reject path `ee[i]`: i is the source ordinal of the `<ee>` element (DblpEe.ordinal).
    val doiLinks = p.ees.filter(e => isDoiLink(e.value))
    val dois = doiLinks.flatMap { ee =>
      val d = Doi.normalize(ee.value)
      if (d.isEmpty)
        valueReject(
          s"ee[${ee.ordinal}]",
          "INVALID_DOI",
          s"DOI link '${ee.value.take(200)}' is not a DOI"
        )
      d
    }.distinct
    val doi =
      if (dois.size <= 1) dois.headOption
      else {
        valueReject(
          "ee",
          "MULTIPLE_DOIS",
          s"${dois.size} different DOIs (${dois.sorted(IdOrdering).mkString(", ")}); none chosen"
        )
        None
      }
    val title = p.title.get
    val normalizedTitle = TextNormalization.title(title)
    val venueName = (if (p.element == "article") p.journal.orElse(p.booktitle)
                     else p.booktitle.orElse(p.journal)).map(_.trim).filter(_.nonEmpty)
    val venueId = venueName.flatMap(v =>
      VenueId.fromNormalizedName(settings.venuePolicyVersion, TextNormalization.title(v)).toOption
    )
    WorkId.preferred(doi, Some(key), None, None) match {
      case Left(err) =>
        c.reject(
          "INVALID_WORK_ID",
          Counters.SchemaFailure,
          Vector(violation("workId", ViolationCode.MalformedId, err))
        )
      case Right(None) =>
        c.reject(
          "INVALID_WORK_ID",
          Counters.SchemaFailure,
          Vector(violation("workId", ViolationCode.MalformedId, "no work identifier"))
        )
      case Right(Some(workId)) =>
        val prov = in.provenance(key, Producer, Version)
        val mentions = p.authors.zipWithIndex.map { case (a, i) =>
          val orcid = a.orcid.filter(_.nonEmpty).flatMap { raw =>
            val o = Orcid.normalize(raw)
            if (o.isEmpty)
              valueReject(
                s"author[$i].orcid",
                "INVALID_ORCID",
                s"orcid '${raw.take(64)}' fails the ORCID grammar or check character"
              )
            o
          }
          AuthorMention(
            AuthorMention.SchemaVersion,
            AuthorMentionId.of(S, key, i + 1).toOption.get,
            workId,
            S,
            key,
            i + 1,
            a.name,
            TextNormalization.name(a.name),
            orcid,
            None,
            Vector.empty,
            Vector.empty,
            prov
          )
        }
        val venue = for {
          vid <- venueId
          name <- venueName
        } yield Venue(Venue.SchemaVersion, vid, name, None, Vector.empty, prov)
        val work = WorkRecord(
          WorkRecord.SchemaVersion,
          workId,
          S,
          key,
          Some(p.element),
          title,
          normalizedTitle,
          Some(year),
          venue.filter(passes(_)).map(_.venueId),
          venueName,
          doi,
          Some(key),
          None,
          None,
          mentions,
          Vector.empty,
          None,
          prov
        )
        val violations = Validator.validate(work)
        if (violations.nonEmpty)
          c.reject("CONTRACT_VIOLATION", Counters.SchemaFailure, fromCore(violations))
        else {
          // A derived venue that fails its contract is a counted reject, never filtered silently.
          val venueOut = venue.flatMap(c.keep("venue", _)).map(Emission.VenueRec(_, 1))
          c.accept(Vector(Emission.Work(work)) ++ venueOut.toVector)
        }
    }
  }
}
