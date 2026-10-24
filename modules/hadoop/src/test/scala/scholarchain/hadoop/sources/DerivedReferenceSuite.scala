package scholarchain.hadoop.sources

import scholarchain.core.json.CoreJson
import scholarchain.core.model.{RejectRecord, SourceType, WorkRecord}
import scholarchain.hadoop.TestSupport

/**
 * A retained work never references a derived entity that was rejected instead of emitted
 * (`abstractTextRef`, `venueId`, a mention's `institutionIds`, `topicIds`), and value rejects for
 * one array element name that element (phase 04 round 5).
 *
 * The rejected entities below carry an unpaired UTF-16 surrogate (a JSON `\ud83e` escape) in a
 * field the work does not copy, so the work itself passes its contract and only the derived entity
 * fails it (MALFORMED_UNICODE).
 */
class DerivedReferenceSuite extends munit.FunSuite {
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

  private def works(r: NormalizeResult): Vector[WorkRecord] = {
    val ws = r.emissions.collect { case Emission.Work(w) => w }
    ws.foreach(w => assert(CoreJson.encode(w).isRight, s"invalid work: $w"))
    ws
  }

  private def rejects(r: NormalizeResult): Vector[RejectRecord] = {
    val rs = r.emissions.collect { case Emission.Reject(x) => x }
    rs.foreach(x => assert(CoreJson.encode(x).isRight, s"invalid reject: $x"))
    rs
  }

  private def counts(r: NormalizeResult): Map[String, Int] =
    r.counters.groupBy(identity).map { case (k, v) => k -> v.size }

  private def abstracts(r: NormalizeResult): Vector[String] =
    r.emissions.collect { case Emission.Abstract(a) => a.contentHash }

  /** The one derived reject: retained, DERIVED_CONTRACT_VIOLATION, every path under `under`. */
  private def assertOneDerivedReject(r: NormalizeResult, under: String): Unit = {
    val rs = rejects(r)
    assertEquals(
      rs.map(x => (x.reasonCode, x.recordRetained)),
      Vector(
        ("DERIVED_CONTRACT_VIOLATION", true)
      )
    )
    assert(rs.head.violations.nonEmpty, rs)
    rs.head.violations.foreach(v =>
      assert(v.path.startsWith(s"$under."), s"path ${v.path} is not under $under")
    )
    assert(rs.head.violations.exists(_.code == "MALFORMED_UNICODE"), rs)
  }

  test("Crossref: a rejected abstract is not referenced; an emitted one is") {
    val bad = cr("""{"DOI":"10.1234/c","title":["T"],"abstract":"<p>Hello \ud83e world</p>"}""")
    assertEquals(works(bad).map(_.abstractTextRef), Vector(None))
    assertEquals(abstracts(bad), Vector.empty)
    assertOneDerivedReject(bad, "abstract")
    assertEquals(counts(bad), Map("crossref.ACCEPTED" -> 1, "crossref.DERIVED_REJECTED" -> 1))

    val good = cr("""{"DOI":"10.1234/c","title":["T"],"abstract":"<p>Hello world</p>"}""")
    assertEquals(abstracts(good).size, 1)
    assertEquals(works(good).map(_.abstractTextRef), Vector(Some(abstracts(good).head)))
    assertEquals(rejects(good), Vector.empty)
  }

  test("OpenAlex: a rejected abstract is not referenced; an emitted one is") {
    val bad = oa("""{"id":"W1","title":"T","abstract_inverted_index":{"Hello":[0],"\ud83e":[1]}}""")
    assertEquals(works(bad).map(_.abstractTextRef), Vector(None))
    assertEquals(abstracts(bad), Vector.empty)
    assertOneDerivedReject(bad, "abstract_inverted_index")
    assertEquals(counts(bad), Map("openalex.ACCEPTED" -> 1, "openalex.DERIVED_REJECTED" -> 1))

    val good = oa("""{"id":"W1","title":"T","abstract_inverted_index":{"Hello":[0],"x":[1]}}""")
    assertEquals(works(good).map(_.abstractTextRef), Vector(Some(abstracts(good).head)))
  }

  test("OpenAlex: a rejected venue leaves the work with no venueId or venueName") {
    def work(sourceType: String) =
      s"""{"id":"W2","title":"T","primary_location":{"source":""" +
        s"""{"id":"https://openalex.org/S1","display_name":"J","type":"$sourceType"}}}"""
    val bad = oa(work("""jour\ud83enal"""))
    assertEquals(works(bad).map(w => (w.venueId, w.venueName)), Vector((None, None)))
    assertEquals(r(bad).collect { case Emission.VenueRec(v, _) => v }, Vector.empty)
    assertOneDerivedReject(bad, "primary_location.source")
    assertEquals(counts(bad), Map("openalex.ACCEPTED" -> 1, "openalex.DERIVED_REJECTED" -> 1))

    val good = oa(work("journal"))
    assertEquals(
      works(good).map(w => (w.venueId, w.venueName)),
      Vector((Some("openalex:S1"), Some("J")))
    )
    assertEquals(
      r(good).collect { case Emission.VenueRec(v, _) => v.venueId },
      Vector("openalex:S1")
    )
  }

  private def r(x: NormalizeResult): Vector[Emission] = x.emissions

  test(
    "OpenAlex: a rejected institution is dropped from the mention unless referenced on its own"
  ) {
    // institutions[0] is valid; institutions[1] has a malformed name. I3 is also referenced by
    // the second authorship's affiliations, which keep it on that mention.
    val json =
      """{"id":"W3","title":"T","authorships":[""" +
        """{"raw_author_name":"Ann Lee","institutions":[""" +
        """{"id":"https://openalex.org/I1","display_name":"U1"},""" +
        """{"id":"https://openalex.org/I3","display_name":"U\ud83e3"}]},""" +
        """{"raw_author_name":"Bo Chen","institutions":[""" +
        """{"id":"https://openalex.org/I3","display_name":"U\ud83e3"}],""" +
        """"affiliations":[{"institution_ids":["https://openalex.org/I3"]}]}]}"""
    val res = oa(json)
    assertEquals(
      works(res).flatMap(_.authors.map(_.institutionIds)),
      Vector(Vector("openalex:I1"), Vector("openalex:I3"))
    )
    assertEquals(
      r(res).collect { case Emission.InstitutionRec(i, _) => i.institutionId },
      Vector("openalex:I1")
    )
    // Each reject names the source element it came from.
    val paths = rejects(res).map(x =>
      (x.reasonCode, x.recordRetained, x.violations.map(_.path.takeWhile(_ != '.')).distinct)
    )
    assertEquals(
      rejects(res).map(_.violations.head.path.split("\\.").take(2).mkString(".")),
      Vector("authorships[0].institutions[1]", "authorships[1].institutions[0]")
    )
    assert(paths.forall(p => p._1 == "DERIVED_CONTRACT_VIOLATION" && p._2), paths)
    assertEquals(counts(res), Map("openalex.ACCEPTED" -> 1, "openalex.DERIVED_REJECTED" -> 2))
  }

  test("OpenAlex: a rejected topic is not in topicIds; a nameless topic ID still is") {
    val json =
      """{"id":"W4","title":"T","topics":[""" +
        """{"id":"https://openalex.org/T1"},""" +
        """{"id":"https://openalex.org/T2","display_name":"Graphs"},""" +
        """{"id":"https://openalex.org/T3","display_name":"Bad\ud83e"}]}"""
    val res = oa(json)
    assertEquals(works(res).map(_.topicIds), Vector(Vector("openalex:T1", "openalex:T2")))
    assertEquals(
      r(res).collect { case Emission.TopicRec(t, _) => t.topicId },
      Vector("openalex:T2")
    )
    // The path is the source index (topics[2]), not the index among named topics.
    assertOneDerivedReject(res, "topics[2]")
    assertEquals(counts(res), Map("openalex.ACCEPTED" -> 1, "openalex.DERIVED_REJECTED" -> 1))
  }

  test("every emitted work references only emitted derived entities (all four kinds at once)") {
    val json =
      """{"id":"W5","title":"T",""" +
        """"primary_location":{"source":{"id":"https://openalex.org/S1","display_name":"J",""" +
        """"issn":["1234-\ud83e"]}},""" +
        """"authorships":[{"raw_author_name":"Ann Lee","institutions":[""" +
        """{"id":"https://openalex.org/I1","display_name":"\ud83e"}]}],""" +
        """"topics":[{"id":"https://openalex.org/T1","display_name":"\ud83e"}],""" +
        """"abstract_inverted_index":{"\ud83e":[0]}}"""
    val res = oa(json)
    val w = works(res)
    assertEquals(w.size, 1)
    val venues = r(res).collect { case Emission.VenueRec(v, _) => v.venueId }.toSet
    val insts = r(res).collect { case Emission.InstitutionRec(i, _) => i.institutionId }.toSet
    val topics = r(res).collect { case Emission.TopicRec(t, _) => t.topicId }.toSet
    assert(w.head.venueId.forall(venues), w.head)
    assert(w.head.authors.flatMap(_.institutionIds).forall(insts), w.head)
    assert(w.head.topicIds.forall(topics), w.head)
    assert(w.head.abstractTextRef.forall(abstracts(res).toSet), w.head)
    assertEquals(
      (w.head.venueId, w.head.authors.head.institutionIds, w.head.topicIds, w.head.abstractTextRef),
      (None, Vector.empty, Vector.empty, None)
    )
    assertEquals(
      rejects(res).map(_.violations.head.path.split("\\.").take(2).mkString(".")),
      Vector(
        "primary_location.source",
        "authorships[0].institutions[0]",
        "topics[0].Topic",
        "abstract_inverted_index.WorkAbstract"
      )
    )
    assertEquals(counts(res), Map("openalex.ACCEPTED" -> 1, "openalex.DERIVED_REJECTED" -> 4))
  }

  test("two invalid IDs in one institution_ids array get distinct element paths") {
    val json =
      """{"id":"W6","title":"T","authorships":[{"raw_author_name":"Ann Lee",""" +
        """"affiliations":[{"institution_ids":["bogus","https://openalex.org/I2","also-bad"]}]}]}"""
    val res = oa(json)
    assertEquals(
      rejects(res).map(x => (x.reasonCode, x.recordRetained, x.violations.map(_.path))),
      Vector(
        (
          "INVALID_INSTITUTION_ID",
          true,
          Vector("authorships[0].affiliations[0].institution_ids[0]")
        ),
        (
          "INVALID_INSTITUTION_ID",
          true,
          Vector("authorships[0].affiliations[0].institution_ids[2]")
        )
      )
    )
    assertEquals(works(res).flatMap(_.authors.map(_.institutionIds)), Vector(Vector("openalex:I2")))
    assertEquals(counts(res), Map("openalex.ACCEPTED" -> 1, "openalex.INVALID_IDENTIFIER" -> 2))
  }
}
