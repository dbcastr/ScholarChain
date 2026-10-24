package scholarchain.adversarial.hadoop

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.core.model.SourceType
import scholarchain.hadoop.sources.{
  CrossrefNormalizer,
  NormalizeResult,
  OpenAlexNormalizer,
  OpenCitationsNormalizer,
  OrcidNormalizer
}

/**
 * Missing, empty, null, and wrongly typed fields in dblp, OpenAlex, Crossref, ORCID, and
 * OpenCitations records. Each case pins the exact reject reason code and counters; every reject
 * must be a valid core RejectRecord and every record must be accepted or rejected, never dropped.
 */
class MissingFieldAdversarialSuite extends munit.FunSuite {

  /** The single whole-record reject of `r`: its reason code and the counter increments. */
  private def rejectedAs(r: NormalizeResult, source: SourceType): (String, Map[String, Int]) = {
    assertAccountedFor(r, source)
    val whole = validRejects(r).filter(!_.recordRetained)
    assertEquals(whole.size, 1, s"expected one whole-record reject: ${r.emissions}")
    (whole.head.reasonCode, counts(r))
  }

  private def rej(src: SourceType, reason: String, counter: String): (String, Map[String, Int]) =
    (reason, Map(s"${src.wire}.REJECTED" -> 1, s"${src.wire}.$counter" -> 1))

  // ------------------------------------------------------------------------------------------
  // dblp
  // ------------------------------------------------------------------------------------------

  test("dblp: no authors, no year, no title, empty title, editors only") {
    val D = SourceType.Dblp
    val noAuthors = article(authors = Nil)
    val noYear = """<article key="journals/adv/NY"><author>A B</author><title>T</title></article>"""
    val noTitle =
      """<article key="journals/adv/NT"><author>A B</author><year>2020</year></article>"""
    val blankTitle = article(title = "  \n ")
    val editorsOnly =
      """<article key="journals/adv/ED"><editor>E F</editor><title>T</title><year>2020</year></article>"""
    val emptyYear = article(year = "")
    assertEquals(
      rejectedAs(dblp(noAuthors), D),
      rej(D, "NO_AUTHORS", "MISSING_REQUIRED_FIELD")
    )
    assertEquals(rejectedAs(dblp(noYear), D), rej(D, "MISSING_YEAR", "MISSING_REQUIRED_FIELD"))
    assertEquals(rejectedAs(dblp(emptyYear), D), rej(D, "MISSING_YEAR", "MISSING_REQUIRED_FIELD"))
    assertEquals(rejectedAs(dblp(noTitle), D), rej(D, "MISSING_TITLE", "MISSING_REQUIRED_FIELD"))
    assertEquals(
      rejectedAs(dblp(blankTitle), D),
      rej(D, "MISSING_TITLE", "MISSING_REQUIRED_FIELD")
    )
    assertEquals(
      rejectedAs(dblp(editorsOnly), D),
      rej(D, "NO_AUTHORS", "MISSING_REQUIRED_FIELD")
    )
    // The reject names the record it rejected.
    assertEquals(
      validRejects(dblp(noYear)).head.sourceRecordId,
      Some("journals/adv/NY")
    )
  }

  test("dblp: missing, empty, whitespace, and malformed keys") {
    val D = SourceType.Dblp
    val noKey = """<article><author>A B</author><title>T</title><year>2020</year></article>"""
    val emptyKey = article(key = "")
    val blankKey = article(key = "   ")
    val slashless = article(key = "noslash")
    val spaced = article(key = "journals/adv/has space")
    val trailing = article(key = "journals/adv/")
    assertEquals(rejectedAs(dblp(noKey), D), rej(D, "MISSING_KEY", "MISSING_KEY"))
    assertEquals(rejectedAs(dblp(emptyKey), D), rej(D, "MISSING_KEY", "MISSING_KEY"))
    assertEquals(rejectedAs(dblp(blankKey), D), rej(D, "MISSING_KEY", "MISSING_KEY"))
    for (k <- Vector(slashless, spaced, trailing))
      assertEquals(rejectedAs(dblp(k), D), rej(D, "MALFORMED_KEY", "MISSING_KEY"), k)
    assertEquals(validRejects(dblp(noKey)).head.sourceRecordId, None)
  }

  test("dblp: an empty author element is a contract reject naming the author path") {
    val r = dblp(article(authors = Seq("Ann Lee", "")))
    assertEquals(
      rejectedAs(r, SourceType.Dblp),
      rej(SourceType.Dblp, "CONTRACT_VIOLATION", "SCHEMA_FAILURE")
    )
    val paths = validRejects(r).head.violations.map(_.path)
    assert(paths.exists(p => p.contains("authors[1]") && p.endsWith("rawName")), paths)
  }

  test("dblp: year outside the configured window is OUT_OF_SCOPE, year 0000 too") {
    val D = SourceType.Dblp
    assertEquals(
      rejectedAs(dblp(article(year = "1935")), D),
      rej(
        D,
        "YEAR_OUT_OF_WINDOW",
        "OUT_OF_SCOPE"
      )
    )
    assertEquals(
      rejectedAs(dblp(article(year = "2027")), D),
      rej(
        D,
        "YEAR_OUT_OF_WINDOW",
        "OUT_OF_SCOPE"
      )
    )
    assertEquals(
      rejectedAs(dblp(article(year = "0000")), D),
      rej(
        D,
        "YEAR_OUT_OF_WINDOW",
        "OUT_OF_SCOPE"
      )
    )
    assertEquals(
      rejectedAs(dblp(article(year = "-2020")), D),
      rej(
        D,
        "MALFORMED_YEAR",
        "SCHEMA_FAILURE"
      )
    )
    assertEquals(
      rejectedAs(dblp(article(year = "20200")), D),
      rej(
        D,
        "MALFORMED_YEAR",
        "SCHEMA_FAILURE"
      )
    )
  }

  // ------------------------------------------------------------------------------------------
  // OpenAlex
  // ------------------------------------------------------------------------------------------

  private val O = SourceType.OpenAlex
  private def oaWork(json: String) =
    OpenAlexNormalizer.normalize(input(O, json), OpenAlexNormalizer.Entity.Works)
  private def oa(entity: OpenAlexNormalizer.Entity, json: String) =
    OpenAlexNormalizer.normalize(input(O, json), entity)

  private val goodAuthorship =
    """{"author":{"id":"https://openalex.org/A1","display_name":"Ann Lee"},"raw_author_name":"Ann Lee"}"""

  test("OpenAlex works: a complete minimal record is accepted (control)") {
    val r = oaWork(
      s"""{"id":"https://openalex.org/W100","doi":"https://doi.org/10.1234/X","title":"T","publication_year":2020,"authorships":[$goodAuthorship]}"""
    )
    assertAccountedFor(r, O)
    assertEquals(
      validWorks(r).map(w => (w.workId, w.year, w.authors.map(_.openAlexAuthorId))),
      Vector(("doi:10.1234/x", Some(2020), Vector(Some("A1"))))
    )
  }

  test("OpenAlex works: missing id, wrong-kind id, missing or null or blank title") {
    assertEquals(rejectedAs(oaWork("""{"title":"T"}"""), O), rej(O, "MISSING_KEY", "MISSING_KEY"))
    assertEquals(rejectedAs(oaWork("{}"), O), rej(O, "MISSING_KEY", "MISSING_KEY"))
    assertEquals(
      rejectedAs(oaWork("""{"id":"https://openalex.org/A5","title":"T"}"""), O),
      rej(O, "MISSING_KEY", "MISSING_KEY")
    )
    assertEquals(
      rejectedAs(oaWork("""{"id":null,"title":"T"}"""), O),
      rej(O, "MISSING_KEY", "MISSING_KEY")
    )
    for (
      t <- Vector(
        """{"id":"W1"}""",
        """{"id":"W1","title":null,"display_name":null}""",
        """{"id":"W1","title":"","display_name":"   "}""",
        """{"id":"W1","title":42}""",
        """{"id":"W1","title":"!!! ..."}"""
      )
    )
      assertEquals(rejectedAs(oaWork(t), O), rej(O, "MISSING_TITLE", "MISSING_REQUIRED_FIELD"), t)
    // display_name stands in for a missing title.
    assertEquals(
      validWorks(oaWork("""{"id":"W1","title":null,"display_name":"Shown"}""")).map(_.title),
      Vector("Shown")
    )
  }

  test("OpenAlex works: unparseable JSON, a non-object, and a truncated line are MALFORMED_JSON") {
    for (
      j <- Vector(
        """{"id":"W1","title":"T"""",
        """[{"id":"W1"}]""",
        "null",
        "\"W1\"",
        """{"id":"W1",}"""
      )
    )
      assertEquals(rejectedAs(oaWork(j), O), rej(O, "MALFORMED_JSON", "SCHEMA_FAILURE"), j)
  }

  test("OpenAlex works: an authorship with no usable name rejects the whole work") {
    val r = oaWork(
      """{"id":"W2","title":"T","authorships":[{"author":{"id":"https://openalex.org/A1"}}]}"""
    )
    assertEquals(rejectedAs(r, O), rej(O, "CONTRACT_VIOLATION", "SCHEMA_FAILURE"))
  }

  test("OpenAlex works: absent optional fields are absent, not defaulted") {
    val r = oaWork("""{"id":"W3","title":"T"}""")
    val w = validWorks(r).head
    assertEquals(
      (w.year, w.doi, w.venueId, w.authors, w.topicIds, w.externalIds, w.abstractTextRef),
      (None, None, None, Vector.empty, Vector.empty, Vector.empty, None)
    )
    assertEquals(w.workId, "openalex:W3")
  }

  test("OpenAlex authors, institutions, sources, topics: missing names are MISSING_NAME") {
    import OpenAlexNormalizer.Entity.*
    val cases = Vector(
      Authors -> """{"id":"https://openalex.org/A9"}""",
      Authors -> """{"id":"A9","display_name":null}""",
      Institutions -> """{"id":"https://openalex.org/I9","ror":"https://ror.org/abc123"}""",
      Sources -> """{"id":"https://openalex.org/S9"}""",
      Topics -> """{"id":"https://openalex.org/T9","display_name":""}"""
    )
    cases.foreach { case (e, j) =>
      assertEquals(rejectedAs(oa(e, j), O), rej(O, "MISSING_NAME", "MISSING_REQUIRED_FIELD"), j)
    }
    for (e <- Vector(Authors, Institutions, Sources, Topics))
      assertEquals(
        rejectedAs(oa(e, """{"display_name":"X"}"""), O),
        rej(
          O,
          "MISSING_KEY",
          "MISSING_KEY"
        )
      )
  }

  test("OpenAlex/Crossref: wrongly typed fields are reported, not silently treated as absent") {
    // Each value is present but has the wrong JSON type or shape. Treating it as absent loses
    // source data without a reject or counter; the contract is that nothing is dropped silently.
    val cases = Vector(
      (
        "openalex publication_year as string",
        "publication_year",
        oaWork("""{"id":"W5","title":"T","publication_year":"2020"}""")
      ),
      (
        "openalex publication_year fractional",
        "publication_year",
        oaWork("""{"id":"W6","title":"T","publication_year":2020.5}""")
      ),
      (
        "openalex authorships as object",
        "authorships",
        oaWork(s"""{"id":"W7","title":"T","authorships":$goodAuthorship}""")
      ),
      (
        "crossref date-parts as strings",
        "issued",
        CrossrefNormalizer.normalize(
          input(
            SourceType.Crossref,
            """{"DOI":"10.1234/c1","title":["T"],"issued":{"date-parts":[["2020"]]}}"""
          ),
          "venue-name-v1"
        )
      ),
      (
        "crossref author as object",
        "author",
        CrossrefNormalizer.normalize(
          input(
            SourceType.Crossref,
            """{"DOI":"10.1234/c2","title":["T"],"author":{"given":"Ann","family":"Lee"}}"""
          ),
          "venue-name-v1"
        )
      )
    )
    val silent = cases.collect {
      case (label, field, r)
          if !validRejects(r).exists(_.violations.exists(_.path.startsWith(field))) =>
        s"$label: no reject mentions '$field'; emitted ${works(r).map(w => (w.year, w.authors.size))}"
    }
    assertEquals(silent, Vector.empty[String])
  }

  // ------------------------------------------------------------------------------------------
  // Crossref
  // ------------------------------------------------------------------------------------------

  private val C = SourceType.Crossref
  private def cr(json: String) = CrossrefNormalizer.normalize(input(C, json), "venue-name-v1")

  test("Crossref: missing or invalid DOI, missing or empty title, nameless author") {
    assertEquals(rejectedAs(cr("""{"title":["T"]}"""), C), rej(C, "MISSING_KEY", "MISSING_KEY"))
    assertEquals(
      rejectedAs(cr("""{"DOI":"not-a-doi","title":["T"]}"""), C),
      rej(C, "MISSING_KEY", "MISSING_KEY")
    )
    assertEquals(
      rejectedAs(cr("""{"DOI":null,"title":["T"]}"""), C),
      rej(C, "MISSING_KEY", "MISSING_KEY")
    )
    for (
      t <- Vector(
        """{"DOI":"10.1234/a"}""",
        """{"DOI":"10.1234/a","title":[]}""",
        """{"DOI":"10.1234/a","title":[""]}""",
        """{"DOI":"10.1234/a","title":"T"}"""
      )
    )
      assertEquals(rejectedAs(cr(t), C), rej(C, "MISSING_TITLE", "MISSING_REQUIRED_FIELD"), t)
    assertEquals(
      rejectedAs(cr("""{"DOI":"10.1234/a","title":["T"],"author":[{"given":"Ann"},{}]}"""), C),
      rej(C, "CONTRACT_VIOLATION", "SCHEMA_FAILURE")
    )
    assertEquals(
      rejectedAs(cr("""{"DOI":"10.1234/a","title":["T"]"""), C),
      rej(C, "MALFORMED_JSON", "SCHEMA_FAILURE")
    )
  }

  test("Crossref: no date at all gives no year; an impossible year is a contract reject") {
    val w = validWorks(cr("""{"DOI":"10.1234/a","title":["T"]}""")).head
    assertEquals((w.workId, w.year, w.authors), ("doi:10.1234/a", None, Vector.empty))
    val huge = cr("""{"DOI":"10.1234/b","title":["T"],"issued":{"date-parts":[[1e12]]}}""")
    assertEquals(rejectedAs(huge, C), rej(C, "CONTRACT_VIOLATION", "SCHEMA_FAILURE"))
  }

  // ------------------------------------------------------------------------------------------
  // ORCID
  // ------------------------------------------------------------------------------------------

  private val R = SourceType.Orcid
  private def orcidXml(path: Option[String], givenName: Option[String], family: Option[String]) = {
    val p = path.fold("")(x => s"<common:path>$x</common:path>")
    val names =
      (givenName.map(g => s"<personal-details:given-names>$g</personal-details:given-names>") ++
        family.map(f =>
          s"<personal-details:family-name>$f</personal-details:family-name>"
        )).mkString
    s"""<?xml version="1.0" encoding="UTF-8"?>
       |<record:record xmlns:common="http://www.orcid.org/ns/common" xmlns:record="http://www.orcid.org/ns/record" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details">
       |<common:orcid-identifier>$p</common:orcid-identifier>
       |<person:person><person:name>$names</person:name></person:person>
       |</record:record>""".stripMargin
  }
  private def orcid(xml: String) = OrcidNormalizer.normalize(input(R, xml))

  test("ORCID: a complete minimal summary is accepted (control)") {
    val r = orcid(orcidXml(Some("0000-0002-1825-0097"), Some("Josiah"), Some("Carberry")))
    assertAccountedFor(r, R)
    assertEquals(
      profiles(r).map(p => (p.sourceRecordId, p.displayName, p.normalizedName)),
      Vector(("0000-0002-1825-0097", "Josiah Carberry", "josiah carberry"))
    )
  }

  test("ORCID: missing or invalid iD, missing name, empty or truncated file") {
    assertEquals(
      rejectedAs(orcid(orcidXml(None, Some("J"), Some("C"))), R),
      rej(R, "MISSING_KEY", "MISSING_KEY")
    )
    assertEquals(
      rejectedAs(orcid(orcidXml(Some("0000-0002-1825-0098"), Some("J"), Some("C"))), R),
      rej(R, "MISSING_KEY", "MISSING_KEY")
    )
    assertEquals(
      rejectedAs(orcid(orcidXml(Some(""), Some("J"), Some("C"))), R),
      rej(R, "MISSING_KEY", "MISSING_KEY")
    )
    assertEquals(
      rejectedAs(orcid(orcidXml(Some("0000-0002-1825-0097"), None, None)), R),
      rej(R, "MISSING_NAME", "MISSING_REQUIRED_FIELD")
    )
    assertEquals(
      rejectedAs(orcid(orcidXml(Some("0000-0002-1825-0097"), Some("  "), Some(""))), R),
      rej(R, "MISSING_NAME", "MISSING_REQUIRED_FIELD")
    )
    assertEquals(rejectedAs(orcid(""), R), rej(R, "MALFORMED_XML", "SCHEMA_FAILURE"))
    val full = orcidXml(Some("0000-0002-1825-0097"), Some("J"), Some("C"))
    assertEquals(
      rejectedAs(orcid(full.take(full.length / 2)), R),
      rej(R, "MALFORMED_XML", "SCHEMA_FAILURE")
    )
  }

  // ------------------------------------------------------------------------------------------
  // OpenCitations
  // ------------------------------------------------------------------------------------------

  private val N = SourceType.OpenCitations
  private def oc(json: String) = OpenCitationsNormalizer.normalize(input(N, json))

  test("OpenCitations: a complete minimal citation is accepted (control)") {
    val r =
      oc("""{"oci":"0601-0602","citing":"omid:br/0601 doi:10.1234/A","cited":"omid:br/0602"}""")
    assertAccountedFor(r, N)
    assertEquals(
      citations(r).map(c => (c.oci, c.citing.workId, c.cited.workId)),
      Vector(("0601-0602", Some("doi:10.1234/a"), Some("omid:br/0602")))
    )
  }

  test("OpenCitations: missing or blank OCI, missing endpoints, malformed JSON") {
    assertEquals(
      rejectedAs(oc("""{"citing":"omid:br/1","cited":"omid:br/2"}"""), N),
      rej(N, "MISSING_KEY", "MISSING_KEY")
    )
    assertEquals(
      rejectedAs(
        oc("""{"oci":"06 01-02","citing":"omid:br/1","cited":"omid:br/2"}"""),
        N
      ),
      rej(N, "MISSING_KEY", "MISSING_KEY")
    )
    for (
      j <- Vector(
        """{"oci":"1-2","citing":"omid:br/1"}""",
        """{"oci":"1-2","cited":"omid:br/1"}""",
        """{"oci":"1-2","citing":"","cited":"omid:br/1"}""",
        """{"oci":"1-2","citing":null,"cited":null}"""
      )
    )
      assertEquals(rejectedAs(oc(j), N), rej(N, "MISSING_ENDPOINT", "MISSING_REQUIRED_FIELD"), j)
    assertEquals(rejectedAs(oc("""{"oci":"1-2","""), N), rej(N, "MALFORMED_JSON", "SCHEMA_FAILURE"))
  }

  test("OpenCitations: an endpoint whose only identifier is invalid is rejected, not emptied") {
    // Policy reject-folding-v1 (the same policy TypedFieldPolicyAdversarialSuite pins): the
    // record is wholly rejected, so it gets exactly one reject (recordRetained = false). The value
    // violation that made the endpoint empty (the invalid DOI, IDENTIFIER_CONFLICT at `citing`)
    // is not written as a separate "record retained" reject; it is folded into the whole-record
    // reject after the record's own violations, keeping its path and code, and is not counted as
    // INVALID_IDENTIFIER.
    val r = oc("""{"oci":"1-2","citing":"doi:not-a-doi","cited":"omid:br/2"}""")
    assertAccountedFor(r, N)
    assertEquals(citations(r), Vector.empty)
    val rs = validRejects(r)
    assertEquals(
      rs.map(x => (x.reasonCode, x.recordRetained, x.sourceRecordId)),
      Vector(("CONTRACT_VIOLATION", false, Some("1-2")))
    )
    val vs = rs.head.violations
    val folded = vs.indexWhere(v => v.path == "citing" && v.code == "IDENTIFIER_CONFLICT")
    assert(folded > 0, s"the invalid DOI must be folded after the record's own violations: $vs")
    assert(vs(folded).message.contains("not-a-doi"), vs(folded))
    assertEquals(vs.count(_.code == "IDENTIFIER_CONFLICT"), 1, vs)
    assert(
      vs.take(folded).forall(_.code != "IDENTIFIER_CONFLICT"),
      s"the record's own violations come first: $vs"
    )
    assertEquals(counts(r), Map("opencitations.REJECTED" -> 1, "opencitations.SCHEMA_FAILURE" -> 1))
  }
}
