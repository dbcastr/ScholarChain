package scholarchain.hadoop.sources

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.VenueId
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{RejectRecord, SourceType, Venue}
import scholarchain.hadoop.TestSupport

/**
 * Wrongly typed JSON fields are counted rejects, never silently absent; derived entities that fail
 * their contracts are counted rejects, never filtered; reject excerpts and messages stay
 * well-formed UTF-16 (phase 04 round 3).
 */
class TypedFieldsSuite extends munit.FunSuite {
  private def oa(json: String): NormalizeResult =
    OpenAlexNormalizer.normalize(
      TestSupport.input(SourceType.OpenAlex, json, "2026-10-14"),
      OpenAlexNormalizer.Entity.Works
    )
  private def cr(json: String): NormalizeResult =
    CrossrefNormalizer.normalize(
      TestSupport.input(SourceType.Crossref, json, "2026-10-21"),
      "venue-name-v1"
    )

  private def works(r: NormalizeResult) = r.emissions.collect { case Emission.Work(w) => w }

  /** Rejects, each checked to encode as a valid core RejectRecord. */
  private def rejects(r: NormalizeResult): Vector[RejectRecord] = {
    val rs = r.emissions.collect { case Emission.Reject(x) => x }
    rs.foreach(x => assert(CoreJson.encode(x).isRight, s"invalid reject: $x"))
    rs
  }

  private def counts(r: NormalizeResult): Map[String, Int] =
    r.counters.groupBy(identity).map { case (k, v) => k -> v.size }

  private def summary(r: NormalizeResult): Vector[(String, Boolean, Vector[String])] =
    rejects(r).map(x => (x.reasonCode, x.recordRetained, x.violations.map(_.path)))
      .sortBy(_._3.mkString)

  test("OpenAlex publication_year of the wrong type: value reject, work kept without a year") {
    val cases = Vector(
      """{"id":"W5","title":"T","publication_year":"2020"}""" -> "WRONG_FIELD_TYPE",
      """{"id":"W5","title":"T","publication_year":{"y":2020}}""" -> "WRONG_FIELD_TYPE",
      """{"id":"W5","title":"T","publication_year":2020.5}""" -> "MALFORMED_YEAR",
      """{"id":"W5","title":"T","publication_year":1e12}""" -> "MALFORMED_YEAR"
    )
    cases.foreach { case (json, reason) =>
      val r = oa(json)
      assertEquals(works(r).map(_.year), Vector(None), json)
      assertEquals(summary(r), Vector((reason, true, Vector("publication_year"))), json)
      assertEquals(counts(r), Map("openalex.ACCEPTED" -> 1, "openalex.INVALID_VALUE" -> 1), json)
    }
    // Absent and null are absent, with no reject; a whole number is the year.
    for (
      j <- Vector(
        """{"id":"W5","title":"T"}""",
        """{"id":"W5","title":"T","publication_year":null}"""
      )
    ) {
      assertEquals(rejects(oa(j)), Vector.empty, j)
      assertEquals(works(oa(j)).map(_.year), Vector(None), j)
    }
    assertEquals(
      works(oa("""{"id":"W5","title":"T","publication_year":2020}""")).map(_.year),
      Vector(Some(2020))
    )
  }

  test("OpenAlex authorships that is not an array rejects the whole work") {
    val r = oa("""{"id":"W7","title":"T","authorships":{"raw_author_name":"Ann Lee"}}""")
    assertEquals(works(r), Vector.empty)
    assertEquals(summary(r), Vector(("WRONG_FIELD_TYPE", false, Vector("authorships"))))
    assertEquals(counts(r), Map("openalex.REJECTED" -> 1, "openalex.SCHEMA_FAILURE" -> 1))
    assertEquals(rejects(r).head.sourceRecordId, Some("W7"))
  }

  test("OpenAlex topics and authorship institutions that are not arrays are value rejects") {
    val r = oa(
      """{"id":"W8","title":"T","topics":{"id":"T1"},""" +
        """"authorships":[{"raw_author_name":"Ann Lee","institutions":"I1"}]}"""
    )
    val w = works(r).head
    assertEquals((w.topicIds, w.authors.head.institutionIds), (Vector.empty, Vector.empty))
    assertEquals(
      summary(r),
      Vector(
        ("WRONG_FIELD_TYPE", true, Vector("authorships[0].institutions")),
        ("WRONG_FIELD_TYPE", true, Vector("topics"))
      )
    )
    assertEquals(counts(r), Map("openalex.ACCEPTED" -> 1, "openalex.INVALID_VALUE" -> 2))
  }

  test("Crossref author that is not an array rejects the whole work") {
    val r = cr("""{"DOI":"10.1234/c2","title":["T"],"author":{"given":"Ann","family":"Lee"}}""")
    assertEquals(works(r), Vector.empty)
    assertEquals(summary(r), Vector(("WRONG_FIELD_TYPE", false, Vector("author"))))
    assertEquals(counts(r), Map("crossref.REJECTED" -> 1, "crossref.SCHEMA_FAILURE" -> 1))
  }

  test("Crossref dates: every date is checked; the year comes from the first well-formed one") {
    val r = cr(
      """{"DOI":"10.1234/c1","title":["T"],"issued":{"date-parts":[["2020"]]},""" +
        """"published":{"date-parts":[[2019,5]]},"published-print":"2018",""" +
        """"published-online":{"date-parts":[[2018.5]]}}"""
    )
    assertEquals(works(r).map(_.year), Vector(Some(2019)))
    assertEquals(
      summary(r),
      Vector(
        ("WRONG_FIELD_TYPE", true, Vector("issued.date-parts")),
        ("MALFORMED_YEAR", true, Vector("published-online.date-parts")),
        ("WRONG_FIELD_TYPE", true, Vector("published-print"))
      )
    )
    assertEquals(counts(r), Map("crossref.ACCEPTED" -> 1, "crossref.INVALID_VALUE" -> 3))
    // date-parts as an object, and a first element that is not an array.
    assertEquals(
      summary(cr("""{"DOI":"10.1234/c3","title":["T"],"issued":{"date-parts":{"y":2020}}}""")),
      Vector(("WRONG_FIELD_TYPE", true, Vector("issued.date-parts")))
    )
    assertEquals(
      summary(cr("""{"DOI":"10.1234/c4","title":["T"],"issued":{"date-parts":[2020]}}""")),
      Vector(("WRONG_FIELD_TYPE", true, Vector("issued.date-parts")))
    )
    // Crossref's "unknown date" forms are absent, not rejected.
    for (d <- Vector("""[[null]]""", """[[]]""", """[]""", """null""")) {
      val u = cr(s"""{"DOI":"10.1234/c5","title":["T"],"issued":{"date-parts":$d}}""")
      assertEquals((works(u).map(_.year), rejects(u)), (Vector(None), Vector.empty), d)
    }
  }

  test("a derived entity that fails its contract becomes a counted reject, never filtered") {
    val in = TestSupport.input(SourceType.OpenAlex, "{}", "2026-10-14")
    val prov = in.provenance("W1", "hadoop.test", "test-v1")
    val vid = VenueId.fromOpenAlex("https://openalex.org/S1").get
    val bad = Venue(Venue.SchemaVersion, vid, "   ", None, Vector.empty, prov)
    NormalizeSupport.checkDerived(
      in,
      "hadoop.test",
      "test-v1",
      "W1",
      "primary_location.source",
      bad
    ) match {
      case Right(v) => fail(s"invalid venue passed: $v")
      case Left(r) =>
        assertEquals(
          rejects(r).map(x =>
            (x.reasonCode, x.recordRetained, x.sourceRecordId, x.violations.map(_.path))
          ),
          Vector((
            "DERIVED_CONTRACT_VIOLATION",
            true,
            Some("W1"),
            Vector("primary_location.source.name")
          ))
        )
        assertEquals(r.counters, Vector("openalex.DERIVED_REJECTED"))
    }
    val good = bad.copy(name = "Journal")
    assertEquals(
      NormalizeSupport.checkDerived(in, "hadoop.test", "test-v1", "W1", "x", good),
      Right(good)
    )
  }

  test("a reject excerpt never ends in half a surrogate pair; messages are well-formed") {
    val raw = ("x" * 1999) + ("😀" * 3)
    val in = SourceInput(
      SourceType.Dblp,
      "2026-10-03",
      TestSupport.RunId,
      "dblp/x.xml",
      "byte:0",
      raw,
      raw.getBytes(StandardCharsets.UTF_8),
      2000
    )
    val r = in.reject(
      "hadoop.test",
      "test-v1",
      None,
      "TEST_REASON",
      Vector(NormalizeSupport.violation("title", "TEST_REASON", "'" + "😀".take(1) + "'"))
    )
    assertEquals(r.rawExcerpt, "x" * 1999)
    assertEquals(r.violations.head.message, "'�'")
    assert(CoreJson.encode(r).isRight)
    assertEquals(NormalizeSupport.excerpt("ab😀", 3), "ab")
    assertEquals(NormalizeSupport.excerpt("ab😀", 4), "ab😀")
    assertEquals(NormalizeSupport.excerpt("abc", 2), "ab")
    assertEquals(NormalizeSupport.wellFormed("a\ude00b\ud83d"), "a�b�")
    assertEquals(NormalizeSupport.wellFormed("ok 😀"), "ok 😀")
  }
}
