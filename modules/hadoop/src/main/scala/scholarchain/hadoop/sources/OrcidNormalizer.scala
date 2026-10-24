package scholarchain.hadoop.sources

import java.io.StringReader
import javax.xml.stream.{XMLInputFactory, XMLStreamConstants}

import scala.util.control.NonFatal

import scholarchain.core.ids.{Doi, IdOrdering, InstitutionId, Orcid}
import scholarchain.core.model.SourceType
import scholarchain.core.validation.Validator
import scholarchain.core.model.ResearcherProfileEvidence
import scholarchain.hadoop.mr.Counters
import scholarchain.hadoop.sources.NormalizeSupport.*
import scholarchain.hadoop.text.TextNormalization

/**
 * The fields read from one ORCID record summary XML.
 *
 * `rorIds` pairs each ROR-disambiguated organization identifier with the 0-based ordinal of its
 * enclosing `organization` element among all `organization` elements of the document (document
 * order). `doiValues` pairs each self-relationship DOI value with the 0-based ordinal of its
 * `external-id` element among all `external-id` elements inside `works` (document order, every type
 * and relationship counted). The ordinals index the reject paths `organization[k]` and
 * `works.external-id[k]`.
 */
final case class OrcidSummary(
    path: Option[String],
    givenNames: Option[String],
    familyName: Option[String],
    creditName: Option[String],
    otherNames: Vector[String],
    organizations: Vector[String],
    rorIds: Vector[(Int, String)],
    doiValues: Vector[(Int, String)],
    errorResponseCode: Option[String],
    errorMessage: Option[String]
)

/**
 * ORCID normalizer `orcid-normalize-v1` (one record summary XML per input file): a
 * ResearcherProfileEvidence with the iD, name forms (credit name, given plus family, other names),
 * employment and education organization names, ROR-disambiguated organizations, and the DOIs of
 * self-relationship work external IDs. Missing or invalid iD: MISSING_KEY. No public name:
 * MISSING_REQUIRED_FIELD. Malformed XML: SCHEMA_FAILURE. Invalid DOI or ROR values: value rejects.
 */
object OrcidNormalizer {
  val Producer = "hadoop.orcid-normalize"
  val Version = "orcid-normalize-v1"
  private val S = SourceType.Orcid

  def parse(xml: String): Either[String, OrcidSummary] = {
    val f = XMLInputFactory.newDefaultFactory()
    f.setProperty(XMLInputFactory.SUPPORT_DTD, false)
    f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    f.setProperty(XMLInputFactory.IS_COALESCING, true)
    f.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true)
    val r =
      try f.createXMLStreamReader(new StringReader(xml))
      catch { case NonFatal(e) => return Left(Option(e.getMessage).getOrElse("bad XML")) }
    try {
      val stack = scala.collection.mutable.ArrayBuffer.empty[String]
      val text = new StringBuilder
      var path: Option[String] = None
      var givenName: Option[String] = None
      var family: Option[String] = None
      var credit: Option[String] = None
      val others = Vector.newBuilder[String]
      val orgs = Vector.newBuilder[String]
      val rors = Vector.newBuilder[(Int, String)]
      val dois = Vector.newBuilder[(Int, String)]
      var orgCount = 0
      var extCount = 0
      var extOrdinal = -1
      // Ordinals of the open organization elements (innermost last).
      val openOrgs = scala.collection.mutable.ArrayBuffer.empty[Int]
      var disambId: Option[String] = None
      var disambSource: Option[String] = None
      var extType: Option[String] = None
      var extValue: Option[String] = None
      var extRel: Option[String] = None
      var errorCode: Option[String] = None
      var errorMessage: Option[String] = None
      def inside(name: String) = stack.contains(name)
      while (r.hasNext) {
        r.next() match {
          case XMLStreamConstants.START_ELEMENT =>
            stack += r.getLocalName
            text.clear()
            r.getLocalName match {
              case "organization" =>
                openOrgs += orgCount
                orgCount += 1
              case "disambiguated-organization" => disambId = None; disambSource = None
              case "external-id" =>
                extType = None; extValue = None; extRel = None
                if (inside("works")) { extOrdinal = extCount; extCount += 1 }
              case _ => ()
            }
          case XMLStreamConstants.CHARACTERS | XMLStreamConstants.CDATA => text.append(r.getText)
          case XMLStreamConstants.END_ELEMENT =>
            val name = r.getLocalName
            val t = Option(text.toString.trim).filter(_.nonEmpty)
            name match {
              case "path" if inside("orcid-identifier") && path.isEmpty => path = t
              case "given-names" if inside("name") => givenName = t
              case "family-name" if inside("name") => family = t
              case "credit-name" if inside("name") => credit = t
              case "content" if inside("other-name") => t.foreach(others += _)
              case "name" if inside("organization") => t.foreach(orgs += _)
              case "disambiguated-organization-identifier" => disambId = t
              case "disambiguation-source" => disambSource = t
              case "disambiguated-organization" =>
                // Outside any organization element (not valid ORCID): ordinal -1, path unindexed.
                if (disambSource.contains("ROR"))
                  disambId.foreach(id => rors += ((openOrgs.lastOption.getOrElse(-1), id)))
              case "organization" => if (openOrgs.nonEmpty) openOrgs.dropRightInPlace(1)
              case "external-id-type" => extType = t
              case "external-id-value" => extValue = t
              case "external-id-relationship" => extRel = t
              case "response-code" if inside("error") => errorCode = t
              case "developer-message" if inside("error") => errorMessage = t
              case "external-id" if inside("works") =>
                if (extType.contains("doi") && extRel.forall(_ == "self"))
                  extValue.foreach(v => dois += ((extOrdinal, v)))
              case _ => ()
            }
            if (stack.nonEmpty) stack.dropRightInPlace(1)
            text.clear()
          case _ => ()
        }
      }
      Right(
        OrcidSummary(
          path,
          givenName,
          family,
          credit,
          others.result(),
          orgs.result(),
          rors.result(),
          dois.result(),
          errorCode,
          errorMessage
        )
      )
    } catch {
      case NonFatal(e) => Left(Option(e.getMessage).getOrElse("bad XML").take(300))
    } finally r.close()
  }

  def normalize(in: SourceInput): NormalizeResult = {
    def reject(srid: Option[String], reason: String, counterName: String, p: String, msg: String) =
      rejected(
        S,
        in.reject(Producer, Version, srid, reason, Vector(violation(p, reason, msg))),
        counterName
      )
    parse(in.raw) match {
      case Left(m) =>
        reject(None, "MALFORMED_XML", Counters.SchemaFailure, "", m.replaceAll("\\s+", " "))
      case Right(s) if s.errorResponseCode.isDefined =>
        // ORCID publishes locked or deactivated records as error documents (response code 409).
        val srid = s.errorMessage.flatMap(m =>
          """https://orcid.org/([0-9X-]{19})""".r.findFirstMatchIn(m)
        ).flatMap(m => Orcid.normalize(m.group(1)))
        reject(
          srid,
          "ORCID_ERROR_DOCUMENT",
          Counters.UnsupportedRecord,
          "error",
          s"error document with response code ${s.errorResponseCode.get} (locked or unavailable record)"
        )
      case Right(s) =>
        s.path.flatMap(Orcid.normalize) match {
          case None => reject(
              None,
              "MISSING_KEY",
              Counters.MissingKey,
              "orcid-identifier",
              "missing or invalid iD"
            )
          case Some(orcid) =>
            val full = (s.givenNames.toVector ++ s.familyName.toVector).mkString(" ")
            s.creditName.orElse(Option(full).filter(_.nonEmpty)) match {
              case None =>
                reject(
                  Some(orcid),
                  "MISSING_NAME",
                  Counters.MissingRequiredField,
                  "person.name",
                  "no public name"
                )
              case Some(display) =>
                val c = new RejectCollector(in, Producer, Version, Some(orcid))
                def valueRej(p: String, reason: String, msg: String): Unit =
                  c.identifier(p, reason, msg)
                val dois = s.doiValues.flatMap { case (k, d) =>
                  val n = Doi.normalize(d)
                  if (n.isEmpty)
                    valueRej(s"works.external-id[$k]", "INVALID_DOI", s"'${d.take(200)}'")
                  n
                }
                val insts = s.rorIds.flatMap { case (k, r) =>
                  val n = InstitutionId.fromRor(r)
                  if (n.isEmpty)
                    valueRej(
                      if (k >= 0) s"organization[$k]" else "disambiguated-organization",
                      "INVALID_ROR",
                      s"'${r.take(100)}'"
                    )
                  n
                }
                val p = ResearcherProfileEvidence(
                  ResearcherProfileEvidence.SchemaVersion,
                  S,
                  orcid,
                  Some(orcid),
                  None,
                  display,
                  TextNormalization.name(display),
                  (Vector(full).filter(_.nonEmpty) ++ s.otherNames).distinct.filter(_ != display),
                  IdOrdering.canonicalSet(insts),
                  s.organizations.distinct,
                  IdOrdering.canonicalSet(dois),
                  in.provenance(orcid, Producer, Version)
                )
                val vs = Validator.validate(p)
                if (vs.nonEmpty)
                  c.reject("CONTRACT_VIOLATION", Counters.SchemaFailure, fromCore(vs))
                else c.accept(Vector(Emission.Profile(p)))
            }
        }
    }
  }
}
