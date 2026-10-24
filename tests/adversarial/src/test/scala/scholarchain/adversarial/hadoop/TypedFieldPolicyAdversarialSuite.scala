package scholarchain.adversarial.hadoop

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.core.model.{RejectRecord, SourceType}
import scholarchain.hadoop.sources.{CrossrefNormalizer, NormalizeResult, OpenAlexNormalizer}

/**
 * The typed-field policy of the OpenAlex and Crossref normalizers (hadoop round 3):
 *
 *   - a team-defining collection (OpenAlex `authorships`, Crossref `author`) that is present but
 *     not an array rejects the whole record (WRONG_FIELD_TYPE, counted as SCHEMA_FAILURE);
 *   - any other present, wrongly typed value is a value reject inside a retained record
 *     (WRONG_FIELD_TYPE or MALFORMED_YEAR, recordRetained = true, counted as INVALID_VALUE);
 *   - when the record is wholly rejected anyway, its value violations are folded into the single
 *     whole-record reject (policy `reject-folding-v1`, see RejectFoldingAdversarialSuite) and are
 *     neither written as "record retained" rejects nor counted as INVALID_*;
 *   - JSON `null` (and Crossref's `[]` / `[[null]]` dates) means absent and is not rejected;
 *   - stated in both normalizers' scaladoc: "a present value is never treated as absent without a
 *     reject".
 *
 * Every case pins the reject reason, path, retained flag, counters, and what was emitted.
 */
class TypedFieldPolicyAdversarialSuite extends munit.FunSuite {

  private val O = SourceType.OpenAlex
  private val C = SourceType.Crossref

  private def oa(json: String): NormalizeResult =
    OpenAlexNormalizer.normalize(input(O, json), OpenAlexNormalizer.Entity.Works)

  private def cr(json: String): NormalizeResult =
    CrossrefNormalizer.normalize(input(C, json), "venue-name-v1")

  private val ann =
    """{"author":{"id":"https://openalex.org/A1","display_name":"Ann Lee"},"raw_author_name":"Ann Lee"}"""

  /** (reasonCode, first violation path, recordRetained) of every reject. */
  private def shape(rs: Vector[RejectRecord]): Vector[(String, String, Boolean)] =
    rs.map(r => (r.reasonCode, r.violations.headOption.map(_.path).getOrElse(""), r.recordRetained))

  // ------------------------------------------------------------------------------------------
  // Whole-record rejects for team-defining collections
  // ------------------------------------------------------------------------------------------

  test("OpenAlex: authorships of any non-array kind rejects the whole work, nothing else") {
    val kinds = Vector("{}", s"""{"0":$ann}""", "\"Ann Lee\"", "42", "true", "\"[]\"")
    kinds.foreach { k =>
      val r = oa(s"""{"id":"W1","doi":"10.1234/a","title":"T","authorships":$k}""")
      assertAccountedFor(r, O)
      assertEquals(works(r), Vector.empty, k)
      assertEquals(shape(validRejects(r)), Vector(("WRONG_FIELD_TYPE", "authorships", false)), k)
      assertEquals(counts(r), Map("openalex.REJECTED" -> 1, "openalex.SCHEMA_FAILURE" -> 1), k)
    }
  }

  test("Crossref: author of any non-array kind rejects the whole work, nothing else") {
    val kinds = Vector("{}", """{"given":"Ann","family":"Lee"}""", "\"Ann Lee\"", "7", "false")
    kinds.foreach { k =>
      val r = cr(s"""{"DOI":"10.1234/c","title":["T"],"author":$k}""")
      assertAccountedFor(r, C)
      assertEquals(works(r), Vector.empty, k)
      assertEquals(shape(validRejects(r)), Vector(("WRONG_FIELD_TYPE", "author", false)), k)
      assertEquals(counts(r), Map("crossref.REJECTED" -> 1, "crossref.SCHEMA_FAILURE" -> 1), k)
    }
  }

  test("null and empty team collections are absent: accepted with no authors, no reject") {
    for (
      j <- Vector(
        """{"id":"W2","title":"T","authorships":null}""",
        """{"id":"W2","title":"T","authorships":[]}"""
      )
    ) {
      val r = oa(j)
      assertEquals(
        (validWorks(r).map(_.authors.size), validRejects(r)),
        (Vector(0), Vector.empty),
        j
      )
    }
    for (
      j <- Vector(
        """{"DOI":"10.1234/n","title":["T"],"author":null}""",
        """{"DOI":"10.1234/n","title":["T"],"author":[]}"""
      )
    ) {
      val r = cr(j)
      assertEquals(
        (validWorks(r).map(_.authors.size), validRejects(r)),
        (Vector(0), Vector.empty),
        j
      )
    }
  }

  test("a whole-record reject never comes with 'record retained' rejects for the same record") {
    // recordRetained = true means "a rejected value inside a record that was otherwise retained"
    // (core RejectRecord). When the record itself is rejected, no reject for it may claim that
    // the record was retained, and the INVALID_* counters must not count values of a record that
    // was never written.
    val cases = Vector(
      // A wrongly typed year (value reject) plus an authorship with no name (contract reject).
      "openalex year + nameless author" -> oa(
        """{"id":"W3","title":"T","publication_year":"2020","authorships":[{"author":{"id":"https://openalex.org/A9"}}]}"""
      ),
      // An invalid DOI (value reject) plus an authorship with no name.
      "openalex bad doi + nameless author" -> oa(
        """{"id":"W4","doi":"not-a-doi","title":"T","authorships":[{"author":{"id":"https://openalex.org/A9"}}]}"""
      ),
      // A wrongly typed date (value reject) plus a nameless author (contract reject).
      "crossref date + nameless author" -> cr(
        """{"DOI":"10.1234/w","title":["T"],"issued":{"date-parts":[["2020"]]},"author":[{"given":"Ann"},{}]}"""
      )
    )
    val got = cases.map { case (label, r) =>
      val rs = validRejects(r)
      label -> (works(r).size, rs.count(!_.recordRetained), rs.count(_.recordRetained))
    }
    assertEquals(got, cases.map { case (label, _) => label -> (0, 1, 0) })
  }

  // ------------------------------------------------------------------------------------------
  // Value rejects inside retained records
  // ------------------------------------------------------------------------------------------

  test("OpenAlex publication_year: every wrong type or shape is one value reject, year absent") {
    val cases = Vector(
      "\"2020\"" -> "WRONG_FIELD_TYPE",
      "true" -> "WRONG_FIELD_TYPE",
      "{}" -> "WRONG_FIELD_TYPE",
      "[2020]" -> "WRONG_FIELD_TYPE",
      "2020.5" -> "MALFORMED_YEAR",
      "1e9" -> "MALFORMED_YEAR",
      "-1e12" -> "MALFORMED_YEAR"
    )
    cases.foreach { case (y, reason) =>
      val r = oa(s"""{"id":"W5","title":"T","publication_year":$y,"authorships":[$ann]}""")
      assertAccountedFor(r, O)
      assertEquals(validWorks(r).map(w => (w.year, w.authors.size)), Vector((None, 1)), y)
      assertEquals(shape(validRejects(r)), Vector((reason, "publication_year", true)), y)
      assertEquals(counts(r), Map("openalex.ACCEPTED" -> 1, "openalex.INVALID_VALUE" -> 1), y)
    }
    // A whole number written with a fraction part is a whole number.
    val ok = oa("""{"id":"W5","title":"T","publication_year":2020.0}""")
    assertEquals((validWorks(ok).map(_.year), validRejects(ok)), (Vector(Some(2020)), Vector.empty))
  }

  test("OpenAlex topics and authorship institutions of the wrong kind: value reject, work kept") {
    val r = oa(
      s"""{"id":"W6","title":"T","topics":{"id":"https://openalex.org/T1","display_name":"X"},"authorships":[{"author":{"display_name":"Ann Lee"},"raw_author_name":"Ann Lee","institutions":"https://openalex.org/I1"}]}"""
    )
    assertAccountedFor(r, O)
    val w = validWorks(r)
    assertEquals(
      w.map(x => (x.topicIds, x.authors.map(_.institutionIds))),
      Vector((Vector.empty, Vector(Vector.empty)))
    )
    assertEquals(
      shape(validRejects(r)).sorted,
      Vector(
        ("WRONG_FIELD_TYPE", "authorships[0].institutions", true),
        ("WRONG_FIELD_TYPE", "topics", true)
      )
    )
    assertEquals(counts(r), Map("openalex.ACCEPTED" -> 1, "openalex.INVALID_VALUE" -> 2))
  }

  test("Crossref dates: every key is checked; the year comes from the first well-formed one") {
    val r = cr(
      """{"DOI":"10.1234/d","title":["T"],"issued":"2020","published":{"date-parts":[[2019]]},"published-online":{"date-parts":[["x"]]}}"""
    )
    assertAccountedFor(r, C)
    assertEquals(validWorks(r).map(_.year), Vector(Some(2019)))
    assertEquals(
      shape(validRejects(r)).sorted,
      Vector(
        ("WRONG_FIELD_TYPE", "issued", true),
        ("WRONG_FIELD_TYPE", "published-online.date-parts", true)
      )
    )
    assertEquals(counts(r), Map("crossref.ACCEPTED" -> 1, "crossref.INVALID_VALUE" -> 2))
  }

  test("Crossref dates: wrong shapes are value rejects; null, [] and [[null]] are absent") {
    val wrong = Vector(
      """{"date-parts":"2020"}""" -> ("WRONG_FIELD_TYPE", "issued.date-parts"),
      """{"date-parts":[2020]}""" -> ("WRONG_FIELD_TYPE", "issued.date-parts"),
      """{"date-parts":{"0":[2020]}}""" -> ("WRONG_FIELD_TYPE", "issued.date-parts"),
      """[[2020]]""" -> ("WRONG_FIELD_TYPE", "issued"),
      """{"date-parts":[[2020.5]]}""" -> ("MALFORMED_YEAR", "issued.date-parts"),
      """{"date-parts":[[true]]}""" -> ("WRONG_FIELD_TYPE", "issued.date-parts")
    )
    wrong.foreach { case (d, (reason, path)) =>
      val r = cr(s"""{"DOI":"10.1234/e","title":["T"],"issued":$d}""")
      assertAccountedFor(r, C)
      assertEquals(validWorks(r).map(_.year), Vector(None), d)
      assertEquals(shape(validRejects(r)), Vector((reason, path, true)), d)
    }
    val absent = Vector(
      "null",
      "{}",
      """{"date-parts":null}""",
      """{"date-parts":[]}""",
      """{"date-parts":[[null]]}""",
      """{"date-parts":[[]]}"""
    )
    absent.foreach { d =>
      val r = cr(s"""{"DOI":"10.1234/e","title":["T"],"issued":$d}""")
      assertEquals((validWorks(r).map(_.year), validRejects(r)), (Vector(None), Vector.empty), d)
    }
  }

  test("Crossref: a huge whole-number year never wraps to a plausible year") {
    // 4294969316 = 2^32 + 2020 and -4294965276 = -2^32 + 2020: an Int truncation would give 2020.
    for (y <- Vector("4294969316", "-4294965276", "1e300")) {
      val r = cr(s"""{"DOI":"10.1234/h","title":["T"],"issued":{"date-parts":[[$y]]}}""")
      assertAccountedFor(r, C)
      assertEquals(works(r).flatMap(_.year).filter(y => y >= 1000 && y <= 3000), Vector.empty, y)
      validRejects(r)
    }
  }

  // ------------------------------------------------------------------------------------------
  // Identity-bearing fields: wrong types must not silently change identity
  // ------------------------------------------------------------------------------------------

  test("wrongly typed DOI and ORCID values are reported, not silently treated as absent") {
    // The DOI decides the work ID (doi:... instead of openalex:W...) and both identifiers drive
    // exact-ID joins. A present DOI or ORCID of the wrong JSON type that is dropped without a
    // reject silently changes a stable ID and loses a join key.
    val cases = Vector(
      ("openalex doi as number", "doi", oa("""{"id":"W7","doi":101,"title":"T"}""")),
      (
        "openalex doi as array",
        "doi",
        oa("""{"id":"W8","doi":["https://doi.org/10.1234/x"],"title":"T"}""")
      ),
      (
        "openalex author.orcid as number",
        "authorships[0].author.orcid",
        oa(
          """{"id":"W9","title":"T","authorships":[{"author":{"display_name":"Ann Lee","orcid":18250097},"raw_author_name":"Ann Lee"}]}"""
        )
      ),
      (
        "crossref author ORCID as object",
        "author[0].ORCID",
        cr(
          """{"DOI":"10.1234/o","title":["T"],"author":[{"given":"Ann","family":"Lee","ORCID":{"uri":"https://orcid.org/0000-0002-1825-0097"}}]}"""
        )
      )
    )
    val silent = cases.collect {
      case (label, path, r) if !validRejects(r).exists(_.violations.exists(_.path == path)) =>
        s"$label: no reject at '$path'; works ${works(r).map(w => (w.workId, w.authors.map(_.orcid)))}"
    }
    assertEquals(silent, Vector.empty[String])
  }
}
