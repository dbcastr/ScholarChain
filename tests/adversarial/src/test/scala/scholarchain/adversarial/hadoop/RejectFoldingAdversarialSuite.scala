package scholarchain.adversarial.hadoop

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.core.model.{RejectRecord, SourceType}
import scholarchain.hadoop.dblp.DblpNormalizer
import scholarchain.hadoop.sources.{
  CrossrefNormalizer,
  NormalizeResult,
  OpenAlexNormalizer,
  OpenCitationsNormalizer,
  OrcidNormalizer
}

/**
 * The reject folding policy `reject-folding-v1` (hadoop round 4), checked in all five normalizers
 * and all five OpenAlex entity kinds:
 *
 *   - a record that is retained writes each value reject on its own (recordRetained = true) with
 *     its counter (INVALID_IDENTIFIER or INVALID_VALUE);
 *   - a record that is wholly rejected writes exactly one reject (recordRetained = false), counted
 *     only as REJECTED plus the reason counter; its own violations come first, then every held
 *     value violation in the order it was found, with its original path and code.
 *
 * Each case is built in pairs: the same value problems in a record that is retained (control) and
 * in a record that is wholly rejected, so a normalizer that drops held violations, writes them
 * twice, or still writes "record retained" rejects for a rejected record fails here.
 */
class RejectFoldingAdversarialSuite extends munit.FunSuite {

  private val D = SourceType.Dblp
  private val O = SourceType.OpenAlex
  private val C = SourceType.Crossref
  private val R = SourceType.Orcid
  private val N = SourceType.OpenCitations

  private def oa(json: String, e: OpenAlexNormalizer.Entity = OpenAlexNormalizer.Entity.Works) =
    OpenAlexNormalizer.normalize(input(O, json), e)
  private def cr(json: String) = CrossrefNormalizer.normalize(input(C, json), "venue-name-v1")
  private def oc(json: String) = OpenCitationsNormalizer.normalize(input(N, json))
  private def orcid(xml: String) = OrcidNormalizer.normalize(input(R, xml))
  private def dblpUtf8(xml: String) =
    DblpNormalizer.normalize(
      input(D, xml, java.nio.charset.StandardCharsets.UTF_8),
      Complete,
      dtd,
      settings
    )

  private def pc(r: RejectRecord): Vector[(String, String)] =
    r.violations.map(v => (v.path, v.code))

  /**
   * Asserts the folded shape and returns the single reject: one whole-record reject with `reason`,
   * counters REJECTED and `reasonCounter` only, own violations (at least one, none of them a held
   * one) followed by exactly `held` as (path, code) in order.
   */
  private def assertFolded(
      label: String,
      r: NormalizeResult,
      src: SourceType,
      reason: String,
      reasonCounter: String,
      held: Vector[(String, String)]
  ): RejectRecord = {
    assertAccountedFor(r, src)
    val rs = validRejects(r)
    assertEquals(rs.map(x => (x.reasonCode, x.recordRetained)), Vector((reason, false)), label)
    assertEquals(
      counts(r),
      Map(s"${src.wire}.REJECTED" -> 1, s"${src.wire}.$reasonCounter" -> 1),
      label
    )
    val vs = pc(rs.head)
    assert(vs.size > held.size, s"$label: the record's own violations are missing: $vs")
    assertEquals(vs.takeRight(held.size), held, s"$label: folded violations, in order: $vs")
    assertEquals(
      vs.dropRight(held.size).filter(held.contains),
      Vector.empty,
      s"$label: a held violation appears among the record's own violations (written twice): $vs"
    )
    rs.head
  }

  /** Asserts the retained shape: each held violation is its own retained reject, counted. */
  private def assertRetained(
      label: String,
      r: NormalizeResult,
      src: SourceType,
      held: Vector[(String, String)],
      counters: Map[String, Int]
  ): Unit = {
    assertAccountedFor(r, src)
    val rs = validRejects(r)
    assert(rs.forall(_.recordRetained), s"$label: $rs")
    assertEquals(rs.map(x => pc(x)), held.map(Vector(_)), label)
    assertEquals(rs.map(_.reasonCode), held.map(_._2), label)
    assertEquals(counts(r), counters + (s"${src.wire}.ACCEPTED" -> 1), label)
  }

  // ------------------------------------------------------------------------------------------
  // dblp
  // ------------------------------------------------------------------------------------------

  private def dblpRec(second: String) =
    """<article key="journals/adv/F1"><author orcid="0000-0002-1825-0098">Ann Lee</author>""" +
      s"<author>$second</author><title>T</title><year>2020</year><journal>J</journal>" +
      """<ee>https://doi.org/not-a-doi</ee></article>"""

  test("dblp: value violations are folded into a CONTRACT_VIOLATION reject, in order") {
    // A DOI link that is not a DOI and an ORCID with a wrong check character (...0098). The ee
    // links are read before the authors, so INVALID_DOI is found, and folded, first. The record
    // has one <ee>, so its path carries ordinal 0 (review ruling (b): repeated elements are
    // indexed by their 0-based ordinal in the source record).
    val held = Vector(("ee[0]", "INVALID_DOI"), ("author[0].orcid", "INVALID_ORCID"))
    assertRetained(
      "dblp retained",
      dblpUtf8(dblpRec("Bo Chen")),
      D,
      held,
      Map("dblp.INVALID_IDENTIFIER" -> 2)
    )
    // A second author whose name has no letters: the mention fails its contract.
    val rej = assertFolded(
      "dblp folded",
      dblpUtf8(dblpRec("---")),
      D,
      "CONTRACT_VIOLATION",
      "SCHEMA_FAILURE",
      held
    )
    assertEquals(rej.sourceRecordId, Some("journals/adv/F1"))
  }

  // ------------------------------------------------------------------------------------------
  // OpenAlex works, authors, institutions, sources, topics
  // ------------------------------------------------------------------------------------------

  test("OpenAlex works: held violations fold into CONTRACT_VIOLATION and into early rejects") {
    def work(second: String, title: String = "\"title\":\"T\"") =
      s"""{"id":"W1","doi":"not-a-doi",$title,"publication_year":"2020","authorships":[""" +
        """{"author":{"display_name":"Ann Lee","orcid":"0000-0002-1825-0098"},"raw_author_name":"Ann Lee"},""" +
        s"""{"raw_author_name":"$second"}]}"""
    val held = Vector(
      ("doi", "INVALID_DOI"),
      ("publication_year", "WRONG_FIELD_TYPE"),
      ("authorships[0].author.orcid", "INVALID_ORCID")
    )
    assertRetained(
      "openalex retained",
      oa(work("Bo Chen")),
      O,
      held,
      Map("openalex.INVALID_IDENTIFIER" -> 2, "openalex.INVALID_VALUE" -> 1)
    )
    assertFolded(
      "openalex contract",
      oa(work("---")),
      O,
      "CONTRACT_VIOLATION",
      "SCHEMA_FAILURE",
      held
    )
    // Early whole-record rejects fold what was read before them: the DOI, and the wrongly typed
    // title that left the work without a title.
    val noTitle = assertFolded(
      "openalex missing title",
      oa(work("Bo Chen", "\"title\":42")),
      O,
      "MISSING_TITLE",
      "MISSING_REQUIRED_FIELD",
      Vector(("doi", "INVALID_DOI"), ("title", "WRONG_FIELD_TYPE"))
    )
    assertEquals(pc(noTitle).head, ("title", "MISSING_TITLE"))
    assertFolded(
      "openalex authorships not an array",
      oa("""{"id":"W1","doi":"not-a-doi","title":"T","authorships":{"a":1}}"""),
      O,
      "WRONG_FIELD_TYPE",
      "SCHEMA_FAILURE",
      Vector(("doi", "INVALID_DOI"))
    )
  }

  test("OpenAlex works: a non-object authorship is folded, positions are not renumbered") {
    val r = oa(
      """{"id":"W1","title":"T","authorships":[{"raw_author_name":"Ann Lee"},"Bo Chen"]}"""
    )
    assertFolded(
      "non-object authorship",
      r,
      O,
      "CONTRACT_VIOLATION",
      "SCHEMA_FAILURE",
      Vector(("authorships[1]", "WRONG_FIELD_TYPE"))
    )
  }

  test("OpenAlex authors: invalid ORCID and institution IDs fold into MISSING_NAME") {
    def author(name: String) =
      s"""{"id":"A1",$name"orcid":"0000-0002-1825-0098","last_known_institutions":[{"id":"https://openalex.org/W5"}]}"""
    val held =
      Vector(
        ("orcid", "INVALID_ORCID"),
        ("last_known_institutions[0].id", "INVALID_INSTITUTION_ID")
      )
    assertRetained(
      "author retained",
      oa(author("\"display_name\":\"Ann Lee\","), OpenAlexNormalizer.Entity.Authors),
      O,
      held,
      Map("openalex.INVALID_IDENTIFIER" -> 2)
    )
    assertFolded(
      "author no name",
      oa(author(""), OpenAlexNormalizer.Entity.Authors),
      O,
      "MISSING_NAME",
      "MISSING_REQUIRED_FIELD",
      held
    )
    assertFolded(
      "author name without letters",
      oa(author("\"display_name\":\"---\","), OpenAlexNormalizer.Entity.Authors),
      O,
      "CONTRACT_VIOLATION",
      "SCHEMA_FAILURE",
      held
    )
  }

  test("OpenAlex institutions, sources, topics: held violations fold into MISSING_NAME") {
    val I = OpenAlexNormalizer.Entity.Institutions
    assertRetained(
      "institution retained",
      oa("""{"id":"I1","display_name":"U","country_code":"usa","ror":"x"}""", I),
      O,
      Vector(("ror", "INVALID_ROR"), ("country_code", "INVALID_COUNTRY_CODE")),
      Map("openalex.INVALID_IDENTIFIER" -> 1, "openalex.INVALID_VALUE" -> 1)
    )
    assertFolded(
      "institution",
      oa("""{"id":"I1","country_code":"usa","ror":"x"}""", I),
      O,
      "MISSING_NAME",
      "MISSING_REQUIRED_FIELD",
      Vector(("ror", "INVALID_ROR"), ("country_code", "INVALID_COUNTRY_CODE"))
    )
    assertFolded(
      "source",
      oa("""{"id":"S1","type":7,"issn":["1234-5678",9]}""", OpenAlexNormalizer.Entity.Sources),
      O,
      "MISSING_NAME",
      "MISSING_REQUIRED_FIELD",
      Vector(("type", "WRONG_FIELD_TYPE"), ("issn[1]", "WRONG_FIELD_TYPE"))
    )
    assertFolded(
      "topic",
      oa("""{"id":"T1","description":{"x":1}}""", OpenAlexNormalizer.Entity.Topics),
      O,
      "MISSING_NAME",
      "MISSING_REQUIRED_FIELD",
      Vector(("description", "WRONG_FIELD_TYPE"))
    )
  }

  // ------------------------------------------------------------------------------------------
  // Crossref
  // ------------------------------------------------------------------------------------------

  test("Crossref: held violations fold into CONTRACT_VIOLATION and into MISSING_TITLE") {
    def work(second: String) =
      """{"DOI":"10.1234/f","title":["T"],"issued":{"date-parts":[["2020"]]},"author":[""" +
        """{"given":"Ann","family":"Lee","ORCID":"http://orcid.org/0000-0002-1825-0098"},""" +
        s"""{"family":"$second","affiliation":[{"name":5}]}]}"""
    val held = Vector(
      ("issued.date-parts", "WRONG_FIELD_TYPE"),
      ("author[0].ORCID", "INVALID_ORCID"),
      ("author[1].affiliation[0].name", "WRONG_FIELD_TYPE")
    )
    assertRetained(
      "crossref retained",
      cr(work("Chen")),
      C,
      held,
      Map("crossref.INVALID_IDENTIFIER" -> 1, "crossref.INVALID_VALUE" -> 2)
    )
    assertFolded(
      "crossref contract",
      cr(work("---")),
      C,
      "CONTRACT_VIOLATION",
      "SCHEMA_FAILURE",
      held
    )
    // A title of the wrong kind (string, or an array holding a number) leaves no title.
    for ((t, path) <- Vector("\"T\"" -> "title", "[5]" -> "title[0]"))
      assertFolded(
        s"crossref title $t",
        cr(s"""{"DOI":"10.1234/f","title":$t,"author":[]}"""),
        C,
        "MISSING_TITLE",
        "MISSING_REQUIRED_FIELD",
        Vector((path, "WRONG_FIELD_TYPE"))
      )
  }

  // ------------------------------------------------------------------------------------------
  // ORCID
  // ------------------------------------------------------------------------------------------

  private def orcidXml(givenNames: String) =
    s"""<?xml version="1.0" encoding="UTF-8"?>
       |<record:record xmlns:common="http://www.orcid.org/ns/common" xmlns:record="http://www.orcid.org/ns/record" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details" xmlns:activities="http://www.orcid.org/ns/activities">
       |<common:orcid-identifier><common:path>0000-0002-1825-0097</common:path></common:orcid-identifier>
       |<person:person><person:name><personal-details:given-names>$givenNames</personal-details:given-names></person:name></person:person>
       |<activities:activities-summary><activities:works><common:external-ids><common:external-id>
       |<common:external-id-type>doi</common:external-id-type><common:external-id-value>not-a-doi</common:external-id-value>
       |<common:external-id-relationship>self</common:external-id-relationship>
       |</common:external-id></common:external-ids></activities:works></activities:activities-summary>
       |</record:record>""".stripMargin

  test("ORCID: an invalid work DOI is folded into a CONTRACT_VIOLATION reject") {
    // The document has one external-id element, so its path carries ordinal 0.
    val held = Vector(("works.external-id[0]", "INVALID_DOI"))
    assertRetained(
      "orcid retained",
      orcid(orcidXml("Josiah")),
      R,
      held,
      Map("orcid.INVALID_IDENTIFIER" -> 1)
    )
    val rej =
      assertFolded(
        "orcid folded",
        orcid(orcidXml("---")),
        R,
        "CONTRACT_VIOLATION",
        "SCHEMA_FAILURE",
        held
      )
    assertEquals(rej.sourceRecordId, Some("0000-0002-1825-0097"))
  }

  // ------------------------------------------------------------------------------------------
  // OpenCitations
  // ------------------------------------------------------------------------------------------

  test("OpenCitations: identifier and flag violations fold; a wrongly typed endpoint folds") {
    def link(citing: String) =
      s"""{"oci":"1-2","citing":"$citing","cited":"omid:br/2 doi:bad","journal_sc":"Yes","author_sc":true}"""
    val held = Vector(
      ("cited", "IDENTIFIER_CONFLICT"),
      ("journal_sc", "INVALID_FLAG"),
      ("author_sc", "WRONG_FIELD_TYPE")
    )
    assertRetained(
      "opencitations retained",
      oc(link("omid:br/1")),
      N,
      held,
      Map("opencitations.INVALID_IDENTIFIER" -> 1, "opencitations.INVALID_VALUE" -> 2)
    )
    // `citing` holds only an invalid DOI: the endpoint is empty and the link fails its contract.
    assertFolded(
      "opencitations contract",
      oc(link("doi:not-a-doi")),
      N,
      "CONTRACT_VIOLATION",
      "SCHEMA_FAILURE",
      ("citing", "IDENTIFIER_CONFLICT") +: held
    )
    val missing = assertFolded(
      "opencitations endpoint of the wrong type",
      oc("""{"oci":"1-2","citing":5,"cited":"omid:br/2"}"""),
      N,
      "MISSING_ENDPOINT",
      "MISSING_REQUIRED_FIELD",
      Vector(("citing", "WRONG_FIELD_TYPE"))
    )
    assertEquals(pc(missing).head, ("citing", "MISSING_ENDPOINT"))
    assert(missing.violations.head.message.contains("a number"), missing.violations.head)
  }
}
