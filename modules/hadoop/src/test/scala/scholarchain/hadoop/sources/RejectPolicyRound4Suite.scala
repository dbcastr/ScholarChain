package scholarchain.hadoop.sources

import java.nio.charset.StandardCharsets

import scholarchain.core.json.CoreJson
import scholarchain.core.model.{RejectRecord, SourceType}
import scholarchain.core.validation.Validator
import scholarchain.hadoop.TestSupport

/**
 * Phase 04 round 4 policies of the JSON normalizers:
 *
 *   - typed identity fields: a DOI, ORCID, or other present value of the wrong JSON type is a
 *     WRONG_FIELD_TYPE reject at its path, never silently absent (test-report-02 defect 2);
 *   - reject folding (`reject-folding-v1`): a wholly rejected record yields exactly one reject,
 *     with `recordRetained = false`, the value violations folded in after its own, and only the
 *     REJECTED and reason counters (test-report-02 defect 3);
 *   - every string of every reject is well-formed Unicode, whatever the input.
 */
class RejectPolicyRound4Suite extends munit.FunSuite {
  private val O = SourceType.OpenAlex
  private val C = SourceType.Crossref
  private val N = SourceType.OpenCitations

  private def oa(
      json: String,
      entity: OpenAlexNormalizer.Entity = OpenAlexNormalizer.Entity.Works
  ) =
    OpenAlexNormalizer.normalize(TestSupport.input(O, json, "2026-10-14"), entity)
  private def cr(json: String) =
    CrossrefNormalizer.normalize(TestSupport.input(C, json, "2026-10-21"), "venue-name-v1")
  private def oc(json: String) =
    OpenCitationsNormalizer.normalize(TestSupport.input(N, json, "2026-09-08"))

  private def works(r: NormalizeResult) = r.emissions.collect { case Emission.Work(w) => w }

  /** Rejects, each checked to be a valid core RejectRecord that encodes and survives UTF-8. */
  private def rejects(r: NormalizeResult): Vector[RejectRecord] = {
    val rs = r.emissions.collect { case Emission.Reject(x) => x }
    rs.foreach { x =>
      assertEquals(Validator.validate(x), Vector.empty, x.toString)
      val json = CoreJson.encode(x).fold(e => fail(s"encode: $e"), identity)
      val back = new String(json.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)
      assertEquals(CoreJson.decode[RejectRecord](back), Right(x))
    }
    rs
  }

  private def counts(r: NormalizeResult): Map[String, Int] =
    r.counters.groupBy(identity).map { case (k, v) => k -> v.size }

  /** (reason, retained, path, code) of every violation of every reject, in order. */
  private def flat(r: NormalizeResult): Vector[(String, Boolean, String, String)] =
    rejects(r).flatMap(x => x.violations.map(v => (x.reasonCode, x.recordRetained, v.path, v.code)))

  private val ann = """{"author":{"display_name":"Ann Lee"},"raw_author_name":"Ann Lee"}"""

  // ---------------------------------------------------------------------------------------------
  // Defect 2: typed DOI and ORCID values
  // ---------------------------------------------------------------------------------------------

  test(
    "OpenAlex: a DOI of the wrong JSON type is a WRONG_FIELD_TYPE reject; the work keeps its ID"
  ) {
    for (
      (doi, kind) <- Vector(
        "101" -> "a number",
        """["https://doi.org/10.1234/x"]""" -> "an array",
        "{}" -> "an object"
      )
    ) {
      val r = oa(s"""{"id":"W7","doi":$doi,"title":"T","authorships":[$ann]}""")
      assertEquals(works(r).map(w => (w.workId, w.doi)), Vector(("openalex:W7", None)), doi)
      val rs = rejects(r)
      assertEquals(
        rs.map(x => (x.reasonCode, x.recordRetained, x.violations.map(_.path))),
        Vector(("WRONG_FIELD_TYPE", true, Vector("doi"))),
        doi
      )
      assertEquals(rs.head.violations.head.message, s"doi is $kind where a string is required")
      assertEquals(counts(r), Map("openalex.ACCEPTED" -> 1, "openalex.INVALID_VALUE" -> 1), doi)
    }
  }

  test("OpenAlex and Crossref: an ORCID of the wrong JSON type is reported at its path") {
    val o = oa(
      """{"id":"W9","title":"T","authorships":[{"author":{"display_name":"Ann Lee","orcid":18250097},"raw_author_name":"Ann Lee"}]}"""
    )
    assertEquals(works(o).flatMap(_.authors.map(_.orcid)), Vector(None))
    assertEquals(
      flat(o),
      Vector(("WRONG_FIELD_TYPE", true, "authorships[0].author.orcid", "WRONG_FIELD_TYPE"))
    )
    val c = cr(
      """{"DOI":"10.1234/o","title":["T"],"author":[{"given":"Ann","family":"Lee","ORCID":{"uri":"https://orcid.org/0000-0002-1825-0097"}}]}"""
    )
    assertEquals(works(c).flatMap(_.authors.map(_.orcid)), Vector(None))
    assertEquals(flat(c), Vector(("WRONG_FIELD_TYPE", true, "author[0].ORCID", "WRONG_FIELD_TYPE")))
    assertEquals(counts(c), Map("crossref.ACCEPTED" -> 1, "crossref.INVALID_VALUE" -> 1))
    val a = oa(
      """{"id":"https://openalex.org/A5","display_name":"Ann Lee","orcid":["0000-0002-1825-0097"]}""",
      OpenAlexNormalizer.Entity.Authors
    )
    assertEquals(flat(a), Vector(("WRONG_FIELD_TYPE", true, "orcid", "WRONG_FIELD_TYPE")))
  }

  test(
    "OpenAlex audit: nested objects, venue, institutions, abstract, ids, and strings are typed"
  ) {
    val r = oa(
      """{"id":"W10","title":"T","type":5,"ids":"pmid:1",
        |"primary_location":{"source":{"id":"https://openalex.org/W1","display_name":"V"}},
        |"abstract_inverted_index":{"a":[0],"b":"1"},
        |"authorships":[{"author":"Ann Lee","raw_author_name":"Ann Lee",
        |  "institutions":[{"id":"https://openalex.org/I1","display_name":"U","country_code":"es"},"I2"],
        |  "affiliations":[{"institution_ids":["https://openalex.org/I3","bogus"]}],
        |  "raw_affiliation_strings":["U",7]}],
        |"topics":[{"id":"https://openalex.org/T1","display_name":["X"]}]}""".stripMargin
    )
    val w = works(r)
    assertEquals(w.size, 1)
    assertEquals(w.head.recordType, None)
    assertEquals(w.head.venueId, None)
    assertEquals(w.head.abstractTextRef, None)
    assertEquals(w.head.externalIds, Vector.empty)
    assertEquals(w.head.authors.head.rawAffiliations, Vector("U"))
    assertEquals(w.head.authors.head.institutionIds, Vector("openalex:I1", "openalex:I3"))
    assertEquals(
      flat(r).map(x => (x._3, x._4)).sorted,
      Vector(
        "abstract_inverted_index" -> "WRONG_FIELD_TYPE",
        "authorships[0].affiliations[0].institution_ids[1]" -> "INVALID_INSTITUTION_ID",
        "authorships[0].author" -> "WRONG_FIELD_TYPE",
        "authorships[0].institutions[0].country_code" -> "INVALID_COUNTRY_CODE",
        "authorships[0].institutions[1]" -> "WRONG_FIELD_TYPE",
        "authorships[0].raw_affiliation_strings[1]" -> "WRONG_FIELD_TYPE",
        "ids" -> "WRONG_FIELD_TYPE",
        "primary_location.source.id" -> "INVALID_VENUE_ID",
        "topics[0].display_name" -> "WRONG_FIELD_TYPE",
        "type" -> "WRONG_FIELD_TYPE"
      )
    )
    assert(flat(r).forall(_._2), "every reject of a retained work is a retained-value reject")
    assertEquals(counts(r)("openalex.ACCEPTED"), 1)
    assertEquals(counts(r).getOrElse("openalex.REJECTED", 0), 0)
  }

  test("Crossref and OpenCitations audit: wrong types and unknown flags are reported") {
    val c = cr(
      """{"DOI":"10.1234/a","title":["T",3],"container-title":"J","abstract":42,"type":true,
        |"author":[{"given":"Ann","family":"Lee","affiliation":["U"]}]}""".stripMargin
    )
    assertEquals(
      works(c).map(w => (w.venueName, w.abstractTextRef, w.recordType)),
      Vector((None, None, None))
    )
    assertEquals(
      flat(c).map(x => (x._3, x._4)).sorted,
      Vector(
        "abstract" -> "WRONG_FIELD_TYPE",
        "author[0].affiliation[0]" -> "WRONG_FIELD_TYPE",
        "container-title" -> "WRONG_FIELD_TYPE",
        "title[1]" -> "WRONG_FIELD_TYPE",
        "type" -> "WRONG_FIELD_TYPE"
      )
    )
    val n = oc(
      """{"oci":"1-2","citing":"omid:br/1","cited":"omid:br/2","journal_sc":"maybe","creation":2020}"""
    )
    assertEquals(
      n.emissions.collect { case Emission.Citation(l) => (l.journalSelfCitation, l.creation) },
      Vector((None, None))
    )
    assertEquals(
      flat(n).map(x => (x._3, x._4, x._2)).sorted,
      Vector(("creation", "WRONG_FIELD_TYPE", true), ("journal_sc", "INVALID_FLAG", true))
    )
    // A wrongly typed key or endpoint is a whole-record reject that says so.
    val k = oc("""{"oci":12,"citing":"omid:br/1","cited":"omid:br/2"}""")
    assertEquals(
      rejects(k).map(x => (x.reasonCode, x.violations.head.message)),
      Vector(("MISSING_KEY", "OCI is a number where a string is required"))
    )
    val e = oc("""{"oci":"1-2","citing":["omid:br/1"],"cited":"omid:br/2"}""")
    assertEquals(
      flat(e),
      Vector(
        ("MISSING_ENDPOINT", false, "citing", "MISSING_ENDPOINT"),
        ("MISSING_ENDPOINT", false, "citing", "WRONG_FIELD_TYPE")
      )
    )
    val d = cr("""{"DOI":10,"title":["T"]}""")
    assertEquals(
      rejects(d).map(x => (x.reasonCode, x.violations.head.message)),
      Vector(("MISSING_KEY", "DOI is a number where a string is required"))
    )
  }

  // ---------------------------------------------------------------------------------------------
  // Defect 3: folding into the whole-record reject
  // ---------------------------------------------------------------------------------------------

  test("a whole-record reject is the only reject and carries the folded value violations") {
    val nameless = """[{"author":{"id":"https://openalex.org/A9"}}]"""
    val o = oa(
      s"""{"id":"W3","doi":"not-a-doi","title":"T","publication_year":"2020","authorships":$nameless}"""
    )
    assertEquals(works(o), Vector.empty)
    val ro = rejects(o)
    assertEquals(
      ro.map(x => (x.reasonCode, x.recordRetained)),
      Vector(("CONTRACT_VIOLATION", false))
    )
    // Own violations first, then the folded ones in the order found.
    assertEquals(
      ro.head.violations.map(v => (v.path, v.code)).dropWhile(_._2 != "INVALID_DOI"),
      Vector("doi" -> "INVALID_DOI", "publication_year" -> "WRONG_FIELD_TYPE")
    )
    assert(ro.head.violations.head.path.startsWith("authors"), ro.head.violations.toString)
    assertEquals(counts(o), Map("openalex.REJECTED" -> 1, "openalex.SCHEMA_FAILURE" -> 1))

    val c = cr(
      """{"DOI":"10.1234/w","title":["T"],"issued":{"date-parts":[["2020"]]},"author":[{"given":"Ann","ORCID":"x"},{}]}"""
    )
    val rc = rejects(c)
    assertEquals(
      rc.map(x => (x.reasonCode, x.recordRetained)),
      Vector(("CONTRACT_VIOLATION", false))
    )
    assertEquals(
      rc.head.violations.map(v => (v.path, v.code)).filter(v =>
        v._2 != "MISSING_FIELD" && !v._1.startsWith("authors")
      ),
      Vector("issued.date-parts" -> "WRONG_FIELD_TYPE", "author[0].ORCID" -> "INVALID_ORCID")
    )
    assertEquals(counts(c), Map("crossref.REJECTED" -> 1, "crossref.SCHEMA_FAILURE" -> 1))

    // Missing title after a bad DOI: MISSING_TITLE first, the DOI violation folded after it.
    val t = oa("""{"id":"W4","doi":"not-a-doi","title":7}""")
    assertEquals(
      flat(t),
      Vector(
        ("MISSING_TITLE", false, "title", "MISSING_TITLE"),
        ("MISSING_TITLE", false, "doi", "INVALID_DOI"),
        ("MISSING_TITLE", false, "title", "WRONG_FIELD_TYPE")
      )
    )
    assertEquals(counts(t), Map("openalex.REJECTED" -> 1, "openalex.MISSING_REQUIRED_FIELD" -> 1))

    // OpenCitations: an endpoint conflict folded into the contract reject of the citation.
    val n = oc("""{"oci":"1-2","citing":"doi:not-a-doi","cited":"omid:br/2"}""")
    val rn = rejects(n)
    assertEquals(
      rn.map(x => (x.reasonCode, x.recordRetained)),
      Vector(("CONTRACT_VIOLATION", false))
    )
    assert(
      rn.head.violations.exists(v => v.path == "citing" && v.code == "IDENTIFIER_CONFLICT"),
      rn
    )
    assertEquals(counts(n), Map("opencitations.REJECTED" -> 1, "opencitations.SCHEMA_FAILURE" -> 1))
  }

  test("a retained record still writes each value reject on its own, with its counter") {
    val r = oa(
      s"""{"id":"W5","doi":"not-a-doi","title":"T","publication_year":"2020","authorships":[$ann]}"""
    )
    assertEquals(
      rejects(r).map(x => (x.reasonCode, x.recordRetained)).sorted,
      Vector(("INVALID_DOI", true), ("WRONG_FIELD_TYPE", true))
    )
    assertEquals(
      counts(r),
      Map(
        "openalex.ACCEPTED" -> 1,
        "openalex.INVALID_IDENTIFIER" -> 1,
        "openalex.INVALID_VALUE" -> 1
      )
    )
  }

  // ---------------------------------------------------------------------------------------------
  // Well-formed text in every reject (core MALFORMED_UNICODE rule)
  // ---------------------------------------------------------------------------------------------

  test("unpaired surrogates in JSON never reach a reject or an accepted record") {
    // JSON escapes can encode lone surrogates; the raw line itself is ASCII.
    val cases = Vector(
      // A lone surrogate in an `ids` key appears in a violation path.
      oa("""{"id":"W11","title":"T","ids":{"x\ud83e":"1"},"authorships":[""" + ann + "]}"),
      // In a title: the work fails the core contract (MALFORMED_UNICODE) and is rejected.
      oa("""{"id":"W12","title":"cut \ud83e","authorships":[""" + ann + "]}"),
      // In an ORCID value quoted by a message.
      cr("""{"DOI":"10.1234/s","title":["T"],"author":[{"given":"Ann","ORCID":"\udd16"}]}"""),
      // In the record key: never used as a source record ID.
      oc("""{"oci":"1-\ud83e","citing":"omid:br/1","cited":"omid:br/2"}"""),
      // In a quoted endpoint identifier.
      oc("""{"oci":"1-2","citing":"doi:10.1/\ud83e","cited":"omid:br/2"}""")
    )
    cases.foreach { r =>
      rejects(r) // validates and round-trips every reject through UTF-8
      works(r).foreach(w => assertEquals(Validator.validate(w), Vector.empty))
    }
    assertEquals(works(cases(1)), Vector.empty)
    assertEquals(rejects(cases(1)).map(_.reasonCode), Vector("CONTRACT_VIOLATION"))
    assertEquals(
      rejects(cases(3)).map(x => (x.reasonCode, x.sourceRecordId)),
      Vector(("MISSING_KEY", None))
    )
  }

  test("SourceInput.reject withholds an ill-formed source record ID and repairs paths") {
    val in = TestSupport.input(O, "{}")
    val r = in.reject(
      "hadoop.test",
      "test-v1",
      Some("W1\ud83e"),
      "TEST_REASON",
      Vector(NormalizeSupport.violation("ids.k\udd16", "TEST_REASON", "m"))
    )
    assertEquals(r.sourceRecordId, None)
    assertEquals(
      r.violations.map(v => (v.path, v.code)),
      Vector("ids.k�" -> "TEST_REASON", "sourceRecordId" -> "MALFORMED_TEXT")
    )
    assertEquals(Validator.validate(r), Vector.empty)
  }
}
