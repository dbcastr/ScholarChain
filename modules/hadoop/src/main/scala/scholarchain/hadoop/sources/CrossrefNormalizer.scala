package scholarchain.hadoop.sources

import scala.util.control.NonFatal

import scholarchain.core.ids.{AuthorMentionId, ContentHash, Doi, Orcid, VenueId, WorkId}
import scholarchain.core.model.{AuthorMention, SourceType, Venue, WorkRecord}
import scholarchain.core.validation.Validator
import scholarchain.core.model.WorkAbstract
import scholarchain.hadoop.mr.Counters
import scholarchain.hadoop.sources.JsonFields.*
import scholarchain.hadoop.sources.NormalizeSupport.*
import scholarchain.hadoop.text.TextNormalization

/**
 * Crossref normalizer `crossref-normalize-v1` (REST API work messages, one per line).
 *
 * `DOI` is the record key (missing or invalid: MISSING_KEY) and the work ID (`doi:<DOI>`). Title:
 * first `title`. Year: first date part of `issued`, else `published`, `published-print`,
 * `published-online`. Venue: first `container-title` (name-hash venue ID, rank 1). Authors in
 * `author` array order: `given family` (or `name` for organizations), `ORCID`, and
 * `affiliation[].name` as raw affiliations. `abstract` (JATS) is kept as text with tags removed.
 *
 * Wrongly typed fields (a present value is never treated as absent without a reject):
 *   - `author` that is not an array rejects the whole work (WRONG_FIELD_TYPE, counted as
 *     SCHEMA_FAILURE): the author list defines mentions, the team, and coauthor pairs.
 *   - A date (`issued`, `published`, ...) that is not an object, whose `date-parts` is not an array
 *     of arrays, or whose first part is not a number (for example `[["2020"]]`), is a value reject
 *     (WRONG_FIELD_TYPE, record retained, counted as INVALID_VALUE); a fractional first part is
 *     MALFORMED_YEAR. The year then comes from the next well-formed date, if any. `null` parts and
 *     empty arrays mean "unknown" in Crossref and are absent, not rejected. Every date key is
 *     checked, not only the one used.
 *   - A derived Venue or WorkAbstract that fails its core contract is a reject
 *     (DERIVED_CONTRACT_VIOLATION, record retained, counted as DERIVED_REJECTED), and the work does
 *     not reference it: `venueId` and `abstractTextRef` are set only for a derived entity that is
 *     emitted with the work (`venueName` stays, as the source's own text).
 *   - Every other field read (`DOI` aside, which is the key: a non-string DOI is MISSING_KEY with
 *     the kind in the message), at any depth (`title` and its elements, `container-title`, `type`,
 *     `abstract`, each author and its `given`, `family`, `name`, `ORCID`, `affiliation` and their
 *     `name`), is read through [[TypedFields]]: a value of the wrong JSON kind is a value reject at
 *     its path (WRONG_FIELD_TYPE, counted as INVALID_VALUE) and is then absent.
 *
 * Value rejects follow [[RejectCollector]] (`reject-folding-v1`): written on their own only when
 * the record is retained; folded into the single whole-record reject otherwise.
 */
object CrossrefNormalizer {
  val Producer = "hadoop.crossref-normalize"
  val Version = "crossref-normalize-v1"
  private val S = SourceType.Crossref

  def normalize(in: SourceInput, venuePolicyVersion: String): NormalizeResult = {
    def reject(
        srid: Option[String],
        reason: String,
        counterName: String,
        path: String,
        msg: String
    ) =
      rejected(
        S,
        in.reject(Producer, Version, srid, reason, Vector(violation(path, reason, msg))),
        counterName
      )
    val parsed =
      try Right(ujson.read(in.raw))
      catch { case NonFatal(e) => Left(Option(e.getMessage).getOrElse("unparseable").take(300)) }
    parsed match {
      case Left(m) => reject(None, "MALFORMED_JSON", Counters.SchemaFailure, "", m)
      case Right(v) if v.objOpt.isEmpty =>
        reject(None, "MALFORMED_JSON", Counters.SchemaFailure, "", "a JSON object is required")
      case Right(v) =>
        field(v, "DOI") match {
          case Some(ujson.Str(raw)) if Doi.normalize(raw.trim).isDefined =>
            val doi = Doi.normalize(raw.trim).get
            val c = new RejectCollector(in, Producer, Version, Some(doi))
            val title = c.json.strs(v, "", "title").headOption
            title.filter(t => TextNormalization.title(t).nonEmpty) match {
              case None =>
                c.reject(
                  "MISSING_TITLE",
                  Counters.MissingRequiredField,
                  Vector(violation("title", "MISSING_TITLE", "no usable title"))
                )
              case Some(_) if typedArr(v, "author").isLeft =>
                val msg = s"author is ${typedArr(v, "author").left.toOption.getOrElse("")}"
                c.reject(
                  WrongFieldType,
                  Counters.SchemaFailure,
                  Vector(violation("author", WrongFieldType, msg))
                )
              case Some(t) => build(in, c, v, doi, t, venuePolicyVersion)
            }
          case found =>
            val msg = found match {
              case None => "missing DOI"
              case Some(ujson.Str(_)) => "invalid DOI"
              case Some(other) => s"DOI is ${kind(other)} where a string is required"
            }
            reject(None, "MISSING_KEY", Counters.MissingKey, "DOI", msg)
        }
    }
  }

  private val DateKeys = Vector("issued", "published", "published-print", "published-online")

  /**
   * The year of one Crossref date field: `Right(None)` when absent or unknown, `Right(Some(y))`, or
   * `Left((path, reason, message))` when present but wrongly typed. A whole number is taken as is
   * (an out-of-range year then fails the WorkRecord contract).
   */
  private def dateYear(v: ujson.Value, k: String): Either[(String, String, String), Option[Int]] =
    field(v, k) match {
      case None => Right(None)
      case Some(d) if d.objOpt.isEmpty =>
        Left((k, WrongFieldType, s"$k is ${kind(d)} where an object is required"))
      case Some(d) =>
        val p = s"$k.date-parts"
        field(d, "date-parts") match {
          case None => Right(None)
          case Some(ujson.Arr(outer)) =>
            outer.headOption.filter(_ != ujson.Null) match {
              case None => Right(None)
              case Some(ujson.Arr(parts)) =>
                parts.headOption.filter(_ != ujson.Null) match {
                  case None => Right(None)
                  case Some(ujson.Num(n)) if n == math.rint(n) => Right(Some(n.toInt))
                  case Some(ujson.Num(n)) =>
                    Left((p, "MALFORMED_YEAR", s"$p year $n is not a whole number"))
                  case Some(other) =>
                    Left((
                      p,
                      WrongFieldType,
                      s"$p year is ${kind(other)} where a number is required"
                    ))
                }
              case Some(other) =>
                Left((p, WrongFieldType, s"$p[0] is ${kind(other)} where an array is required"))
            }
          case Some(other) =>
            Left((p, WrongFieldType, s"$p is ${kind(other)} where an array is required"))
        }
    }

  private def build(
      in: SourceInput,
      c: RejectCollector,
      v: ujson.Value,
      doi: String,
      title: String,
      venuePolicyVersion: String
  ): NormalizeResult = {
    val j = c.json
    val prov = in.provenance(doi, Producer, Version)
    val workId = WorkId.fromDoi(doi).get
    val dates = DateKeys.map(k => dateYear(v, k))
    dates.foreach {
      case Left((path, reason, msg)) => c.field(path, reason, msg)
      case Right(_) => ()
    }
    val year = dates.collectFirst { case Right(Some(y)) => y }
    val venueName = j.strs(v, "", "container-title").headOption
    val venueId = venueName.flatMap(n =>
      VenueId.fromNormalizedName(venuePolicyVersion, TextNormalization.title(n)).toOption
    )
    val mentions = j.arr(v, "", "author").zipWithIndex.map { case ((raw, p), i) =>
      // A non-object author is reported and read as an empty one: the mention then has no name,
      // so the whole work fails its contract and the report is folded into that reject.
      val a = raw match {
        case o: ujson.Obj => o
        case other =>
          c.wrongType(p, s"${kind(other)} where an object is required")
          ujson.Obj()
      }
      val givenName = j.str(a, p, "given")
      val family = j.str(a, p, "family")
      val orgName = j.str(a, p, "name")
      val name = (givenName.toVector ++ family.toVector).mkString(" ") match {
        case "" => orgName.getOrElse("")
        case n => n
      }
      val orcid = j.str(a, p, "ORCID").flatMap { r =>
        val o = Orcid.normalize(r)
        if (o.isEmpty) c.identifier(s"$p.ORCID", "INVALID_ORCID", s"'${r.take(64)}'")
        o
      }
      AuthorMention(
        AuthorMention.SchemaVersion,
        AuthorMentionId.of(S, doi, i + 1).toOption.get,
        workId,
        S,
        doi,
        i + 1,
        name,
        TextNormalization.name(name),
        orcid,
        None,
        j.objs(a, p, "affiliation").flatMap { case (af, ap) => j.str(af, ap, "name") },
        Vector.empty,
        prov
      )
    }
    val abs = j.str(v, "", "abstract")
      .map(_.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim)
      .filter(_.nonEmpty)
      .map(t =>
        WorkAbstract(WorkAbstract.SchemaVersion, workId, S, doi, t, ContentHash.ofText(t), prov)
      )
    val venue = for {
      id <- venueId
      n <- venueName
    } yield Venue(Venue.SchemaVersion, id, n, None, Vector.empty, prov)
    // The work references a derived entity only when that entity passes its contract and is
    // therefore emitted with it; a rejected one is reported below and never referenced.
    val w = WorkRecord(
      WorkRecord.SchemaVersion,
      workId,
      S,
      doi,
      j.str(v, "", "type"),
      title,
      TextNormalization.title(title),
      year,
      venue.filter(passes(_)).map(_.venueId),
      venueName,
      Some(doi),
      None,
      None,
      None,
      mentions,
      Vector.empty,
      abs.filter(passes(_)).map(_.contentHash),
      prov
    )
    val vs = Validator.validate(w)
    if (vs.nonEmpty) c.reject("CONTRACT_VIOLATION", Counters.SchemaFailure, fromCore(vs))
    else {
      // Derived entities are checked against their contracts; a failure is a counted reject.
      val venueOut = venue.flatMap(c.keep("container-title", _)).map(Emission.VenueRec(_, 1))
      val abstractOut = abs.flatMap(c.keep("abstract", _)).map(Emission.Abstract(_))
      c.accept(Vector(Emission.Work(w)) ++ venueOut.toVector ++ abstractOut.toVector)
    }
  }
}
