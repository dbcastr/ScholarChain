package scholarchain.hadoop.sources

import scala.util.control.NonFatal

import scholarchain.core.ids.{
  AuthorMentionId,
  ContentHash,
  Doi,
  IdOrdering,
  InstitutionId,
  OpenAlexEntity,
  OpenAlexId,
  Orcid,
  Ror,
  TopicId,
  VenueId,
  WorkExternalId,
  WorkId
}
import scholarchain.core.model.{
  AuthorMention,
  ExternalId,
  Institution,
  Provenance,
  SourceType,
  Topic,
  Venue,
  WorkRecord
}
import scholarchain.core.validation.Validator
import scholarchain.core.model.{RejectViolation, ResearcherProfileEvidence, WorkAbstract}
import scholarchain.hadoop.mr.Counters
import scholarchain.hadoop.sources.JsonFields.*
import scholarchain.hadoop.sources.NormalizeSupport.*
import scholarchain.hadoop.text.TextNormalization

/**
 * OpenAlex normalizer `openalex-normalize-v1` (standard-format JSON Lines, one entity per line).
 *
 *   - works: WorkRecord (ID `WorkId.preferred(doi, None, openAlexWorkId, None)`), AuthorMentions in
 *     `authorships` array order with OpenAlex author IDs, ORCIDs, raw affiliation strings, and
 *     institution IDs; derived Venue (primary location source), Institutions, and Topics (rank 1);
 *     the abstract rebuilt from `abstract_inverted_index` when present (WorkAbstract, referenced by
 *     content hash from `abstractTextRef`).
 *   - authors: ResearcherProfileEvidence. institutions, sources, topics: Institution, Venue, Topic
 *     (rank 0).
 * Missing, malformed, or non-string `id`: MISSING_KEY. Unparseable JSON: SCHEMA_FAILURE. Missing
 * title or display name: MISSING_REQUIRED_FIELD. Invalid DOI, ORCID, venue, institution, topic, or
 * external IDs inside a retained record: value reject (INVALID_IDENTIFIER); an invalid
 * `country_code`: value reject INVALID_COUNTRY_CODE (INVALID_VALUE).
 *
 * Wrongly typed fields (policy: a present value is never treated as absent without a reject):
 *   - `authorships` that is not an array rejects the whole work (WRONG_FIELD_TYPE, counted as
 *     SCHEMA_FAILURE): the author list defines mentions, the team, and coauthor pairs, so a work
 *     without it would publish a false team.
 *   - Every other field read, at any depth (`doi`, `title`, `type`, `ids`, `primary_location` and
 *     its `source`, each authorship and its `author`, `orcid`, `id`, `institutions`,
 *     `affiliations`, `raw_affiliation_strings`, `topics`, `abstract_inverted_index`, and the
 *     fields of author, institution, source, and topic entities), is read through [[TypedFields]]:
 *     a value of the wrong JSON kind is a value reject at its path (WRONG_FIELD_TYPE, counted as
 *     INVALID_VALUE) and is then absent. A wrongly typed DOI therefore leaves the work on its
 *     OpenAlex ID, visibly. `publication_year` that is not a whole number is WRONG_FIELD_TYPE or
 *     MALFORMED_YEAR.
 *   - A derived Venue, Institution, Topic, or WorkAbstract that fails its core contract is a reject
 *     (DERIVED_CONTRACT_VIOLATION, record retained, counted as DERIVED_REJECTED), never dropped, at
 *     the source path of the element it was built from (for example
 *     `authorships[0].institutions[1]`, `topics[2]`). The work never references a rejected derived
 *     entity: `venueId` and `venueName`, a mention's `institutionIds` entry, a `topicIds` entry,
 *     and `abstractTextRef` are set only for a derived entity emitted with the work. An ID that is
 *     referenced on its own, without a derived entity (an `affiliations[].institution_ids` element,
 *     a topic without a display name), is kept as before.
 *   - Value rejects for one element of a string array name that element, for example
 *     `authorships[0].affiliations[0].institution_ids[1]`.
 *
 * Value rejects follow [[RejectCollector]] (`reject-folding-v1`): written on their own only when
 * the record is retained; folded into the single whole-record reject otherwise.
 */
object OpenAlexNormalizer {
  val Producer = "hadoop.openalex-normalize"
  val Version = "openalex-normalize-v1"
  private val S = SourceType.OpenAlex

  sealed abstract class Entity(val name: String)
  object Entity {
    case object Works extends Entity("works")
    case object Authors extends Entity("authors")
    case object Institutions extends Entity("institutions")
    case object Sources extends Entity("sources")
    case object Topics extends Entity("topics")
    val all: Vector[Entity] = Vector(Works, Authors, Institutions, Sources, Topics)
  }

  private def collector(in: SourceInput, srid: String): RejectCollector =
    new RejectCollector(in, Producer, Version, Some(srid))

  private def missing(
      c: RejectCollector,
      reason: String,
      counter: String,
      path: String,
      msg: String
  ) =
    c.reject(reason, counter, Vector(violation(path, reason, msg)))

  private def reject(in: SourceInput, srid: Option[String], reason: String, counter: String)(
      vs: Vector[RejectViolation]
  ): NormalizeResult = rejected(S, in.reject(Producer, Version, srid, reason, vs), counter)

  def normalize(in: SourceInput, entity: Entity): NormalizeResult = {
    val parsed =
      try Right(ujson.read(in.raw))
      catch { case NonFatal(e) => Left(Option(e.getMessage).getOrElse("unparseable").take(300)) }
    parsed match {
      case Left(msg) =>
        reject(in, None, "MALFORMED_JSON", Counters.SchemaFailure)(
          Vector(violation("", "MALFORMED_JSON", msg))
        )
      case Right(v) if v.objOpt.isEmpty =>
        reject(in, None, "MALFORMED_JSON", Counters.SchemaFailure)(
          Vector(violation("", "MALFORMED_JSON", "a JSON object is required"))
        )
      case Right(v) =>
        val kind = entity match {
          case Entity.Works => OpenAlexEntity.Work
          case Entity.Authors => OpenAlexEntity.Author
          case Entity.Institutions => OpenAlexEntity.Institution
          case Entity.Sources => OpenAlexEntity.Source
          case Entity.Topics => OpenAlexEntity.Topic
        }
        field(v, "id") match {
          case Some(ujson.Str(raw)) if OpenAlexId.normalize(raw.trim, kind).isDefined =>
            val id = OpenAlexId.normalize(raw.trim, kind).get
            entity match {
              case Entity.Works => work(in, v, id)
              case Entity.Authors => author(in, v, id)
              case Entity.Institutions => institutionEntity(in, v, id)
              case Entity.Sources => sourceEntity(in, v, id)
              case Entity.Topics => topicEntity(in, v, id)
            }
          case found =>
            val what = s"OpenAlex ${entity.name} id"
            val msg = found match {
              case None => s"missing $what"
              case Some(ujson.Str(_)) => s"malformed $what"
              case Some(other) => s"$what is ${JsonFields.kind(other)} where a string is required"
            }
            reject(in, None, "MISSING_KEY", Counters.MissingKey)(
              Vector(violation("id", "MISSING_KEY", msg))
            )
        }
    }
  }

  /**
   * Rebuilds abstract text from an inverted index (word -> positions), in position order. An index
   * that is not an object, or any word whose positions are not an array of whole numbers, is one
   * WRONG_FIELD_TYPE value reject and no abstract (a partial abstract would be wrong text).
   */
  private def abstractText(c: RejectCollector, v: ujson.Value): Option[String] = {
    val p = "abstract_inverted_index"
    c.json.obj(v, "", p).flatMap { idx =>
      val entries = idx.obj.toVector
      val words = entries.map { case (word, positions) =>
        positions match {
          case ujson.Arr(ps) if ps.forall {
                case ujson.Num(d) => d == math.rint(d) && d >= 0 && d < Int.MaxValue
                case _ => false
              } =>
            Right(ps.toVector.map(n => (n.num.toInt, word)))
          case _ => Left(word)
        }
      }
      val bad = words.collect { case Left(w) => w }
      if (bad.nonEmpty) {
        c.wrongType(
          p,
          s"an object with ${bad.size} word(s) whose positions are not an array of whole numbers"
        )
        None
      } else {
        val text = words.collect { case Right(ws) => ws }.flatten.sortBy(_._1).map(_._2)
          .mkString(" ").trim
        if (text.isEmpty) None else Some(text)
      }
    }
  }

  private def institutionFrom(
      c: RejectCollector,
      v: ujson.Value,
      at: String,
      prov: Provenance
  ): Option[Institution] = {
    val j = c.json
    val id = j.str(v, at, "id").flatMap { raw =>
      val id = InstitutionId.fromOpenAlex(raw)
      if (id.isEmpty)
        c.identifier(
          j.pathOf(at, "id"),
          "INVALID_INSTITUTION_ID",
          s"'${raw.take(100)}' is not an institution ID"
        )
      id
    }
    val ror = j.str(v, at, "ror").flatMap { r =>
      val n = Ror.normalize(r)
      if (n.isEmpty)
        c.identifier(j.pathOf(at, "ror"), "INVALID_ROR", s"'${r.take(100)}' is not a ROR URL")
      n
    }
    val cc = j.str(v, at, "country_code").flatMap { s =>
      if (s.length == 2 && s.forall(ch => ch >= 'A' && ch <= 'Z')) Some(s)
      else {
        c.field(
          j.pathOf(at, "country_code"),
          "INVALID_COUNTRY_CODE",
          s"'${s.take(20)}' is not an ISO 3166-1 alpha-2 code"
        )
        None
      }
    }
    val name = j.str(v, at, "display_name")
    for {
      i <- id
      n <- name
    } yield Institution(Institution.SchemaVersion, i, n, ror, cc, prov)
  }

  /** `ids` keys carried by dedicated WorkRecord fields (`doi`, `openAlexWorkId`). */
  private val DedicatedIdKeys: Set[String] = Set("doi", "openalex")

  /**
   * Source-specific work identifiers from the OpenAlex `ids` object that have no dedicated
   * WorkRecord field (`pmid`, `pmcid`, `mag`, and any other non-reserved type), normalized by
   * core's `WorkExternalId` and returned as a canonical set. Values may be JSON strings or whole
   * numbers. Nothing is lost silently: a value that does not normalize, or a type core does not
   * allow on `externalIds`, is a value reject (INVALID_EXTERNAL_ID, record retained); an `ids` that
   * is not an object is a WRONG_FIELD_TYPE value reject.
   */
  private def externalIds(c: RejectCollector, v: ujson.Value): Vector[ExternalId] = {
    val entries = c.json.obj(v, "", "ids").map(_.obj.toVector).getOrElse(Vector.empty)
    val ids = entries.flatMap { case (idType, raw) =>
      val text = raw match {
        case ujson.Str(s) => Some(s)
        case ujson.Num(d) if d == math.rint(d) && math.abs(d) < 1e18 => Some(d.toLong.toString)
        case _ => None
      }
      if (DedicatedIdKeys.contains(idType) || raw == ujson.Null) None
      else
        text.flatMap(WorkExternalId.normalize(idType, _)) match {
          case Some(value) => Some(ExternalId(idType, value))
          case None =>
            c.identifier(
              s"ids.$idType",
              "INVALID_EXTERNAL_ID",
              s"'${ujson.write(raw).take(200)}' is not a valid $idType work identifier"
            )
            None
        }
    }
    ExternalId.canonical(ids)
  }

  private def work(in: SourceInput, v: ujson.Value, wid: String): NormalizeResult = {
    val c = collector(in, wid)
    val j = c.json
    val prov = in.provenance(wid, Producer, Version)
    val doi = j.str(v, "", "doi").flatMap { raw =>
      val d = Doi.normalize(raw)
      if (d.isEmpty) c.identifier("doi", "INVALID_DOI", s"'${raw.take(200)}' is not a DOI")
      d
    }
    val titleField = j.str(v, "", "title")
    val displayName = j.str(v, "", "display_name")
    titleField.orElse(displayName) match {
      case None =>
        missing(c, "MISSING_TITLE", Counters.MissingRequiredField, "title", "work has no title")
      case Some(t) if TextNormalization.title(t).isEmpty =>
        missing(
          c,
          "MISSING_TITLE",
          Counters.MissingRequiredField,
          "title",
          "title has no letters or digits"
        )
      case Some(_) if typedArr(v, "authorships").isLeft =>
        val msg = typedArr(v, "authorships").left.toOption.getOrElse("")
        c.reject(
          WrongFieldType,
          Counters.SchemaFailure,
          Vector(violation("authorships", WrongFieldType, s"authorships is $msg"))
        )
      case Some(t) =>
        val workId = WorkId.preferred(doi, None, Some(wid), None).toOption.flatten.get
        val year = typedInt(v, "publication_year") match {
          case Right(y) => y
          case Left(msg) =>
            val reason = if (field(v, "publication_year").exists(_.numOpt.isDefined))
              "MALFORMED_YEAR"
            else WrongFieldType
            c.field("publication_year", reason, s"publication_year is $msg")
            None
        }
        val venue = j.obj(v, "", "primary_location")
          .flatMap(pl => j.obj(pl, "primary_location", "source"))
          .flatMap { s =>
            val at = "primary_location.source"
            val vid = j.str(s, at, "id").flatMap { raw =>
              val o = VenueId.fromOpenAlex(raw)
              if (o.isEmpty)
                c.identifier(
                  s"$at.id",
                  "INVALID_VENUE_ID",
                  s"'${raw.take(100)}' is not a source ID"
                )
              o
            }
            val name = j.str(s, at, "display_name")
            val sourceType = j.str(s, at, "type")
            val issns = IdOrdering.canonicalSet(j.strs(s, at, "issn"))
            for {
              id <- vid
              n <- name
            } yield Venue(Venue.SchemaVersion, id, n, sourceType, issns, prov)
          }
        // A work references only derived entities that pass their contracts (`passes`); the
        // others are reported through `c.keep` below when the work is retained.
        val venueRef = venue.filter(passes(_))
        val institutions = Vector.newBuilder[(Institution, String)]
        val mentions = j.arr(v, "", "authorships").zipWithIndex.map { case ((raw, p), i) =>
          // A non-object authorship is reported and read as an empty one: the mention then has
          // no name, so the whole work fails its contract and the report is folded into that
          // reject. The author position is never renumbered around it.
          val a = raw match {
            case o: ujson.Obj => o
            case other =>
              c.wrongType(p, s"${kind(other)} where an object is required")
              ujson.Obj()
          }
          val rawAuthorName = j.str(a, p, "raw_author_name")
          val author = j.obj(a, p, "author")
          val pa = s"$p.author"
          val authorName = author.flatMap(j.str(_, pa, "display_name"))
          val rawName = rawAuthorName.orElse(authorName).getOrElse("")
          val orcid = author.flatMap(j.str(_, pa, "orcid")).flatMap { raw =>
            val o = Orcid.normalize(raw)
            if (o.isEmpty)
              c.identifier(s"$pa.orcid", "INVALID_ORCID", s"'${raw.take(64)}' is not an ORCID")
            o
          }
          val authorId = author.flatMap(j.str(_, pa, "id")).flatMap { raw =>
            val o = OpenAlexId.normalize(raw, OpenAlexEntity.Author)
            if (o.isEmpty)
              c.identifier(s"$pa.id", "INVALID_OPENALEX_AUTHOR", s"'${raw.take(100)}'")
            o
          }
          val insts = j.objs(a, p, "institutions").flatMap { case (iv, ip) =>
            institutionFrom(c, iv, ip, prov).map(_ -> ip)
          }
          institutions ++= insts
          val affiliationIds = j.objs(a, p, "affiliations").flatMap { case (af, ap) =>
            j.strsAt(af, ap, "institution_ids").flatMap { case (raw, ep) =>
              val id = InstitutionId.fromOpenAlex(raw)
              if (id.isEmpty)
                c.identifier(
                  ep,
                  "INVALID_INSTITUTION_ID",
                  s"'${raw.take(100)}' is not an institution ID"
                )
              id
            }
          }
          AuthorMention(
            AuthorMention.SchemaVersion,
            AuthorMentionId.of(S, wid, i + 1).toOption.get,
            workId,
            S,
            wid,
            i + 1,
            rawName,
            TextNormalization.name(rawName),
            orcid,
            authorId,
            j.strs(a, p, "raw_affiliation_strings"),
            IdOrdering.canonicalSet(
              insts.collect { case (inst, _) if passes(inst) => inst.institutionId } ++
                affiliationIds
            ),
            prov
          )
        }
        val topicPairs = j.objs(v, "", "topics").flatMap { case (tv, tp) =>
          val id = j.str(tv, tp, "id").flatMap { raw =>
            val id = TopicId.fromOpenAlex(raw)
            if (id.isEmpty) c.identifier(s"$tp.id", "INVALID_TOPIC_ID", s"'${raw.take(100)}'")
            id
          }
          val name = j.str(tv, tp, "display_name")
          id.map(tid => (tid, name, tp))
        }
        // A derived Topic needs a name; a topic ID without one stays on the work only.
        val topics = topicPairs.collect { case (tid, Some(name), tp) =>
          (Topic(Topic.SchemaVersion, tid, name, None, prov), tp)
        }
        val topicRefs = topicPairs.collect { case (tid, None, _) => tid } ++
          topics.collect { case (topic, _) if passes(topic) => topic.topicId }
        val abs = abstractText(c, v).map(text =>
          WorkAbstract(
            WorkAbstract.SchemaVersion,
            workId,
            S,
            wid,
            text,
            ContentHash.ofText(text),
            prov
          )
        )
        val w = WorkRecord(
          WorkRecord.SchemaVersion,
          workId,
          S,
          wid,
          j.str(v, "", "type"),
          t,
          TextNormalization.title(t),
          year,
          venueRef.map(_.venueId),
          venueRef.map(_.name),
          doi,
          None,
          Some(wid),
          None,
          mentions,
          IdOrdering.canonicalSet(topicRefs),
          abs.filter(passes(_)).map(_.contentHash),
          prov,
          externalIds(c, v)
        )
        val vs = Validator.validate(w)
        if (vs.nonEmpty) c.reject("CONTRACT_VIOLATION", Counters.SchemaFailure, fromCore(vs))
        else {
          // Derived entities are checked against their contracts; a failure is a counted reject.
          val derived: Vector[Emission] =
            venue.flatMap(c.keep("primary_location.source", _)).map(Emission.VenueRec(_, 1))
              .toVector ++
              institutions.result().flatMap { case (i, ip) =>
                c.keep(ip, i).map(Emission.InstitutionRec(_, 1))
              } ++
              topics.flatMap { case (t, tp) =>
                c.keep(tp, t).map(Emission.TopicRec(_, 1))
              } ++
              abs.flatMap(c.keep("abstract_inverted_index", _)).map(Emission.Abstract(_)).toVector
          c.accept(Vector(Emission.Work(w)) ++ derived)
        }
    }
  }

  private def author(in: SourceInput, v: ujson.Value, aid: String): NormalizeResult = {
    val c = collector(in, aid)
    val j = c.json
    val prov = in.provenance(aid, Producer, Version)
    val displayName = j.str(v, "", "display_name")
    val orcid = j.str(v, "", "orcid").flatMap { raw =>
      val o = Orcid.normalize(raw)
      if (o.isEmpty) c.identifier("orcid", "INVALID_ORCID", s"'${raw.take(64)}' is not an ORCID")
      o
    }
    def institutionId(path: String)(raw: String): Option[String] = {
      val id = InstitutionId.fromOpenAlex(raw)
      if (id.isEmpty)
        c.identifier(path, "INVALID_INSTITUTION_ID", s"'${raw.take(100)}' is not an institution ID")
      id
    }
    val insts =
      j.objs(v, "", "last_known_institutions").flatMap { case (i, ip) =>
        j.str(i, ip, "id").flatMap(institutionId(s"$ip.id"))
      } ++
        j.objs(v, "", "affiliations").flatMap { case (a, ap) =>
          j.obj(a, ap, "institution")
            .flatMap(j.str(_, s"$ap.institution", "id"))
            .flatMap(institutionId(s"$ap.institution.id"))
        }
    val variants =
      j.strs(v, "", "display_name_alternatives") ++ j.strs(v, "", "raw_author_names")
    displayName match {
      case None =>
        missing(
          c,
          "MISSING_NAME",
          Counters.MissingRequiredField,
          "display_name",
          "author has no display name"
        )
      case Some(name) =>
        val p = ResearcherProfileEvidence(
          ResearcherProfileEvidence.SchemaVersion,
          S,
          aid,
          orcid,
          Some(aid),
          name,
          TextNormalization.name(name),
          variants.distinct.filter(_ != name),
          IdOrdering.canonicalSet(insts),
          Vector.empty,
          Vector.empty,
          prov
        )
        val vs = Validator.validate(p)
        if (vs.nonEmpty) c.reject("CONTRACT_VIOLATION", Counters.SchemaFailure, fromCore(vs))
        else c.accept(Vector(Emission.Profile(p)))
    }
  }

  private def institutionEntity(in: SourceInput, v: ujson.Value, iid: String): NormalizeResult = {
    val c = collector(in, iid)
    institutionFrom(c, v, "", in.provenance(iid, Producer, Version)) match {
      case None =>
        missing(
          c,
          "MISSING_NAME",
          Counters.MissingRequiredField,
          "display_name",
          "institution has no display name"
        )
      case Some(i) =>
        val vs = Validator.validate(i)
        if (vs.nonEmpty) c.reject("CONTRACT_VIOLATION", Counters.SchemaFailure, fromCore(vs))
        else c.accept(Vector(Emission.InstitutionRec(i, 0)))
    }
  }

  private def sourceEntity(in: SourceInput, v: ujson.Value, sid: String): NormalizeResult = {
    val c = collector(in, sid)
    val j = c.json
    val name = j.str(v, "", "display_name")
    val sourceType = j.str(v, "", "type")
    val issns = IdOrdering.canonicalSet(j.strs(v, "", "issn"))
    (VenueId.fromOpenAlex(sid), name) match {
      case (Some(vid), Some(n)) =>
        val venue =
          Venue(
            Venue.SchemaVersion,
            vid,
            n,
            sourceType,
            issns,
            in.provenance(sid, Producer, Version)
          )
        val vs = Validator.validate(venue)
        if (vs.nonEmpty) c.reject("CONTRACT_VIOLATION", Counters.SchemaFailure, fromCore(vs))
        else c.accept(Vector(Emission.VenueRec(venue, 0)))
      case _ =>
        missing(
          c,
          "MISSING_NAME",
          Counters.MissingRequiredField,
          "display_name",
          "source has no display name"
        )
    }
  }

  private def topicEntity(in: SourceInput, v: ujson.Value, tid: String): NormalizeResult = {
    val c = collector(in, tid)
    val j = c.json
    val name = j.str(v, "", "display_name")
    val description = j.str(v, "", "description")
    (TopicId.fromOpenAlex(tid), name) match {
      case (Some(id), Some(n)) =>
        val t =
          Topic(Topic.SchemaVersion, id, n, description, in.provenance(tid, Producer, Version))
        val vs = Validator.validate(t)
        if (vs.nonEmpty) c.reject("CONTRACT_VIOLATION", Counters.SchemaFailure, fromCore(vs))
        else c.accept(Vector(Emission.TopicRec(t, 0)))
      case _ =>
        missing(
          c,
          "MISSING_NAME",
          Counters.MissingRequiredField,
          "display_name",
          "topic has no display name"
        )
    }
  }
}
