package scholarchain.hadoop.sources

import scala.util.control.NonFatal

import scholarchain.core.ids.{Doi, IdOrdering, Omid, OpenAlexEntity, OpenAlexId, WorkId}
import scholarchain.core.model.SourceType
import scholarchain.core.validation.Validator
import scholarchain.core.model.{CitationEndpoint, CitationLink}
import scholarchain.hadoop.mr.Counters
import scholarchain.hadoop.sources.JsonFields.*
import scholarchain.hadoop.sources.NormalizeSupport.*

/**
 * OpenCitations normalizer `opencitations-normalize-v1` (Index API v2 citation objects, one per
 * line). The OCI is the record key (missing: MISSING_KEY). `citing` and `cited` are space-separated
 * prefixed identifiers (`omid:br/...`, `doi:...`, `openalex:W...`, others such as `pmid:` kept
 * verbatim in `otherIds`). Each endpoint gets `WorkId.preferred(doi, None, openalex, omid)` when it
 * has exactly one value per identifier type; an endpoint with several DOIs (or several OpenAlex
 * IDs, or OMIDs) gets no work ID and a value reject (conflict), never a guessed one.
 *
 * `oci`, `citing`, and `cited` that are not strings are whole-record rejects (MISSING_KEY,
 * MISSING_ENDPOINT) naming the JSON kind; an OCI with an unpaired surrogate is MISSING_KEY. Other
 * fields are typed ([[TypedFields]], WRONG_FIELD_TYPE value rejects); `journal_sc` and `author_sc`
 * other than `yes`/`no` are INVALID_FLAG value rejects (INVALID_VALUE), never read as `false`.
 * Value rejects follow [[RejectCollector]] (`reject-folding-v1`).
 */
object OpenCitationsNormalizer {
  val Producer = "hadoop.opencitations-normalize"
  val Version = "opencitations-normalize-v1"
  private val S = SourceType.OpenCitations

  def endpoint(raw: String): (CitationEndpoint, Vector[String]) = {
    val parts = raw.split("\\s+").toVector.filter(_.nonEmpty)
    val problems = Vector.newBuilder[String]
    val dois = Vector.newBuilder[String]
    val oas = Vector.newBuilder[String]
    val omids = Vector.newBuilder[String]
    val others = Vector.newBuilder[String]
    parts.foreach { p =>
      if (p.startsWith("doi:")) {
        Doi.normalize(p.substring(4)) match {
          case Some(d) => dois += d
          case None => problems += s"invalid DOI '${p.take(200)}'"
        }
      } else if (p.startsWith("openalex:")) {
        OpenAlexId.normalize(p.substring(9), OpenAlexEntity.Work) match {
          case Some(o) => oas += o
          case None => problems += s"invalid OpenAlex work ID '${p.take(100)}'"
        }
      } else if (p.startsWith("omid:")) {
        if (Omid.isBibliographicResource(p)) omids += p
        else problems += s"invalid OMID '${p.take(100)}'"
      } else others += p
    }
    val d = IdOrdering.canonicalSet(dois.result())
    val o = IdOrdering.canonicalSet(oas.result())
    val m = IdOrdering.canonicalSet(omids.result())
    val multi = Vector("DOI" -> d, "OpenAlex work ID" -> o, "OMID" -> m).collect {
      case (n, vs) if vs.size > 1 => s"${vs.size} different values for $n"
    }
    val workId =
      if (multi.nonEmpty) None
      else WorkId.preferred(d.headOption, None, o.headOption, m.headOption).toOption.flatten
    (
      CitationEndpoint(workId, d, o, m, IdOrdering.canonicalSet(others.result())),
      problems.result() ++ multi
    )
  }

  def normalize(in: SourceInput): NormalizeResult = {
    def reject(srid: Option[String], reason: String, counterName: String, p: String, msg: String) =
      rejected(
        S,
        in.reject(Producer, Version, srid, reason, Vector(violation(p, reason, msg))),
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
        def describe(name: String, found: Option[ujson.Value], invalid: String): String =
          found match {
            case None => s"missing $name"
            case Some(ujson.Str(_)) => s"$invalid $name"
            case Some(other) => s"$name is ${kind(other)} where a string is required"
          }
        val ociField = field(v, "oci")
        ociField.collect { case ujson.Str(o) => o.trim }.filter(o =>
          o.nonEmpty && !o.exists(Character.isWhitespace) && isWellFormed(o)
        ) match {
          case None =>
            reject(
              None,
              "MISSING_KEY",
              Counters.MissingKey,
              "oci",
              describe("OCI", ociField, "malformed")
            )
          case Some(oci) =>
            val c = new RejectCollector(in, Producer, Version, Some(oci))
            val j = c.json
            val citingField = field(v, "citing")
            val citedField = field(v, "cited")
            (j.str(v, "", "citing"), j.str(v, "", "cited")) match {
              case (Some(citing), Some(cited)) =>
                val (a, pa) = endpoint(citing)
                val (b, pb) = endpoint(cited)
                (pa.map("citing" -> _) ++ pb.map("cited" -> _)).foreach { case (p, msg) =>
                  c.identifier(p, "IDENTIFIER_CONFLICT", msg)
                }
                def flag(name: String): Option[Boolean] =
                  j.str(v, "", name).flatMap {
                    case "yes" => Some(true)
                    case "no" => Some(false)
                    case other =>
                      c.field(name, "INVALID_FLAG", s"'${other.take(20)}' is not 'yes' or 'no'")
                      None
                  }
                val link = CitationLink(
                  CitationLink.SchemaVersion,
                  oci,
                  a,
                  b,
                  j.str(v, "", "creation"),
                  j.str(v, "", "timespan"),
                  flag("journal_sc"),
                  flag("author_sc"),
                  in.provenance(oci, Producer, Version)
                )
                val vs = Validator.validate(link)
                if (vs.nonEmpty)
                  c.reject("CONTRACT_VIOLATION", Counters.SchemaFailure, fromCore(vs))
                else c.accept(Vector(Emission.Citation(link)))
              case (citing, _) =>
                // A wrongly typed endpoint was reported by `j.str` and is folded in here.
                val (p, f) = if (citing.isEmpty) ("citing", citingField) else ("cited", citedField)
                c.reject(
                  "MISSING_ENDPOINT",
                  Counters.MissingRequiredField,
                  Vector(violation(p, "MISSING_ENDPOINT", describe(p, f, "empty")))
                )
            }
        }
    }
  }
}
