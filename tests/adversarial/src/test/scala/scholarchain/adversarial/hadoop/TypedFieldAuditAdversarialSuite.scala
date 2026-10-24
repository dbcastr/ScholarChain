package scholarchain.adversarial.hadoop

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.core.model.{RejectRecord, SourceType}
import scholarchain.hadoop.sources.{
  CrossrefNormalizer,
  Emission,
  NormalizeResult,
  OpenAlexNormalizer,
  OpenCitationsNormalizer
}

/**
 * The typed-field audit of hadoop round 4, field by field, plus the value rejects added in that
 * round (INVALID_VENUE_ID, INVALID_INSTITUTION_ID, INVALID_COUNTRY_CODE, INVALID_FLAG).
 *
 * Each audited field is planted, one at a time, into an otherwise valid record:
 *   - with a value of the wrong JSON kind: the record is still retained, and a WRONG_FIELD_TYPE
 *     reject names exactly that path (recordRetained = true, counted as INVALID_VALUE);
 *   - with JSON `null`: the field is absent and nothing is rejected.
 * The base records are checked first to produce no reject at all, so every reject seen in a mutated
 * record is caused by the mutation.
 */
class TypedFieldAuditAdversarialSuite extends munit.FunSuite {

  private val O = SourceType.OpenAlex
  private val C = SourceType.Crossref
  private val N = SourceType.OpenCitations

  private type Mut = ujson.Value => Unit

  private def run(src: SourceType, base: String, m: Mut)(f: String => NormalizeResult) = {
    val v = ujson.read(base)
    m(v)
    f(ujson.write(v))
  }

  private def shape(rs: Vector[RejectRecord]): Vector[(String, String, Boolean)] =
    rs.flatMap(r => r.violations.map(v => (v.code, v.path, r.recordRetained)))

  /**
   * For every (path, mutation-to-a-value) case: the wrong kind is reported at `path` and nowhere
   * else, the record is retained, and INVALID_VALUE counts it; `null` at the same place is absent.
   */
  private def audit(
      src: SourceType,
      base: String,
      f: String => NormalizeResult,
      cases: Vector[(String, (ujson.Value, ujson.Value) => Unit)],
      wrong: ujson.Value
  ): Unit = {
    val control = f(base)
    assertAccountedFor(control, src)
    assertEquals(validRejects(control), Vector.empty, s"base record must be clean: $base")
    val failures = cases.flatMap { case (path, set) =>
      val bad = run(src, base, v => set(v, wrong))(f)
      val nul = run(src, base, v => set(v, ujson.Null))(f)
      assertAccountedFor(bad, src)
      assertAccountedFor(nul, src)
      val badShape = shape(validRejects(bad))
      val problems = Vector(
        Option.when(counts(bad).get(s"${src.wire}.ACCEPTED").isEmpty)(s"record not retained"),
        Option.when(badShape != Vector(("WRONG_FIELD_TYPE", path, true)))(
          s"rejects $badShape, expected exactly WRONG_FIELD_TYPE at '$path'"
        ),
        Option.when(counts(bad).get(s"${src.wire}.INVALID_VALUE") != Some(1))(
          s"counters ${counts(bad)}"
        ),
        Option.when(validRejects(nul).nonEmpty)(s"null is not absent: ${shape(validRejects(nul))}")
      ).flatten
      problems.map(p => s"$path: $p")
    }
    assertEquals(failures, Vector.empty[String])
  }

  private def oa(e: OpenAlexNormalizer.Entity)(json: String) =
    OpenAlexNormalizer.normalize(input(O, json), e)
  private val works = oa(OpenAlexNormalizer.Entity.Works)
  private def cr(json: String) = CrossrefNormalizer.normalize(input(C, json), "venue-name-v1")
  private def oc(json: String) = OpenCitationsNormalizer.normalize(input(N, json))

  private val openAlexWork =
    """{"id":"W1","doi":"10.1234/a","title":"T","display_name":"T","type":"article",
      |"publication_year":2020,"ids":{"openalex":"https://openalex.org/W1"},
      |"primary_location":{"source":{"id":"https://openalex.org/S1","display_name":"J",
      |"type":"journal","issn":["1234-5678"]}},
      |"authorships":[{"author":{"id":"https://openalex.org/A1","display_name":"Ann Lee",
      |"orcid":"https://orcid.org/0000-0002-1825-0097"},"raw_author_name":"Ann Lee",
      |"institutions":[{"id":"https://openalex.org/I1","display_name":"U",
      |"ror":"https://ror.org/03yrm5c26","country_code":"US"}],
      |"affiliations":[{"institution_ids":["https://openalex.org/I2"]}],
      |"raw_affiliation_strings":["U, X"]}],
      |"topics":[{"id":"https://openalex.org/T1","display_name":"X"}],
      |"abstract_inverted_index":{"Hello":[0],"world":[1]}}""".stripMargin

  private def a0(v: ujson.Value) = v("authorships")(0)
  private def src(v: ujson.Value) = v("primary_location")("source")

  test("OpenAlex works: every audited field of the wrong kind is reported at its own path") {
    val cases: Vector[(String, (ujson.Value, ujson.Value) => Unit)] = Vector(
      "doi" -> ((v, x) => v("doi") = x),
      "title" -> ((v, x) => v("title") = x),
      "display_name" -> ((v, x) => v("display_name") = x),
      "type" -> ((v, x) => v("type") = x),
      "ids" -> ((v, x) => v("ids") = x),
      "primary_location" -> ((v, x) => v("primary_location") = x),
      "primary_location.source" -> ((v, x) => v("primary_location")("source") = x),
      "primary_location.source.id" -> ((v, x) => src(v)("id") = x),
      "primary_location.source.display_name" -> ((v, x) => src(v)("display_name") = x),
      "primary_location.source.type" -> ((v, x) => src(v)("type") = x),
      "primary_location.source.issn" -> ((v, x) => src(v)("issn") = x),
      "primary_location.source.issn[0]" -> ((v, x) => src(v)("issn")(0) = x),
      "authorships[0].raw_author_name" -> ((v, x) => a0(v)("raw_author_name") = x),
      "authorships[0].author" -> ((v, x) => a0(v)("author") = x),
      "authorships[0].author.display_name" -> ((v, x) => a0(v)("author")("display_name") = x),
      "authorships[0].author.orcid" -> ((v, x) => a0(v)("author")("orcid") = x),
      "authorships[0].author.id" -> ((v, x) => a0(v)("author")("id") = x),
      "authorships[0].institutions" -> ((v, x) => a0(v)("institutions") = x),
      "authorships[0].institutions[0]" -> ((v, x) => a0(v)("institutions")(0) = x),
      "authorships[0].institutions[0].id" -> ((v, x) => a0(v)("institutions")(0)("id") = x),
      "authorships[0].institutions[0].ror" -> ((v, x) => a0(v)("institutions")(0)("ror") = x),
      "authorships[0].institutions[0].display_name" ->
        ((v, x) => a0(v)("institutions")(0)("display_name") = x),
      "authorships[0].institutions[0].country_code" ->
        ((v, x) => a0(v)("institutions")(0)("country_code") = x),
      "authorships[0].affiliations" -> ((v, x) => a0(v)("affiliations") = x),
      "authorships[0].affiliations[0]" -> ((v, x) => a0(v)("affiliations")(0) = x),
      "authorships[0].affiliations[0].institution_ids" ->
        ((v, x) => a0(v)("affiliations")(0)("institution_ids") = x),
      "authorships[0].affiliations[0].institution_ids[0]" ->
        ((v, x) => a0(v)("affiliations")(0)("institution_ids")(0) = x),
      "authorships[0].raw_affiliation_strings" -> ((v, x) => a0(v)("raw_affiliation_strings") = x),
      "authorships[0].raw_affiliation_strings[0]" ->
        ((v, x) => a0(v)("raw_affiliation_strings")(0) = x),
      "topics" -> ((v, x) => v("topics") = x),
      "topics[0]" -> ((v, x) => v("topics")(0) = x),
      "topics[0].id" -> ((v, x) => v("topics")(0)("id") = x),
      "topics[0].display_name" -> ((v, x) => v("topics")(0)("display_name") = x),
      "abstract_inverted_index" -> ((v, x) => v("abstract_inverted_index") = x)
    )
    // A number is the wrong kind for every audited field (strings, objects, and arrays alike).
    audit(O, openAlexWork, works, cases, ujson.Num(7))
  }

  test("OpenAlex works: the wrongly typed value is really absent from what is emitted") {
    def one(m: Mut) = run(O, openAlexWork, m)(works)
    val doi = validWorks(one(v => v("doi") = 101))
    assertEquals(doi.map(w => (w.doi, w.workId.startsWith("doi:"))), Vector((None, false)))
    val venue = one(v => src(v)("id") = ujson.Arr("https://openalex.org/S1"))
    assertEquals(validWorks(venue).map(_.venueId), Vector(None))
    assertEquals(venue.emissions.collect { case Emission.VenueRec(x, _) => x }, Vector.empty)
    val orcid = validWorks(one(v => a0(v)("author")("orcid") = 18250097))
    assertEquals(orcid.flatMap(_.authors.map(_.orcid)), Vector(None))
    val cc = one(v => a0(v)("institutions")(0)("country_code") = true)
    // The derived institution is still emitted, with its name and ROR, but without a country.
    assertEquals(
      cc.emissions.collect { case Emission.InstitutionRec(i, _) =>
        (i.name, i.rorId.isDefined, i.countryCode)
      },
      Vector(("U", true, None))
    )
    // A non-object author keeps raw_author_name and its position; nothing is renumbered.
    val author = validWorks(one(v => a0(v)("author") = "Ann Lee"))
    assertEquals(
      author.flatMap(_.authors.map(m => (m.position, m.rawName, m.openAlexAuthorId))),
      Vector((1, "Ann Lee", None))
    )
  }

  private val openAlexAuthor =
    """{"id":"A1","display_name":"Ann Lee","orcid":"https://orcid.org/0000-0002-1825-0097",
      |"last_known_institutions":[{"id":"https://openalex.org/I1"}],
      |"affiliations":[{"institution":{"id":"https://openalex.org/I2"}}],
      |"display_name_alternatives":["A. Lee"],"raw_author_names":["Lee, Ann"]}""".stripMargin

  test("OpenAlex authors, institutions, sources, topics: audited fields") {
    audit(
      O,
      openAlexAuthor,
      oa(OpenAlexNormalizer.Entity.Authors),
      Vector(
        "orcid" -> ((v, x) => v("orcid") = x),
        "last_known_institutions" -> ((v, x) => v("last_known_institutions") = x),
        "last_known_institutions[0]" -> ((v, x) => v("last_known_institutions")(0) = x),
        "last_known_institutions[0].id" -> ((v, x) => v("last_known_institutions")(0)("id") = x),
        "affiliations[0]" -> ((v, x) => v("affiliations")(0) = x),
        "affiliations[0].institution" -> ((v, x) => v("affiliations")(0)("institution") = x),
        "affiliations[0].institution.id" ->
          ((v, x) => v("affiliations")(0)("institution")("id") = x),
        "display_name_alternatives" -> ((v, x) => v("display_name_alternatives") = x),
        "display_name_alternatives[0]" -> ((v, x) => v("display_name_alternatives")(0) = x),
        "raw_author_names[0]" -> ((v, x) => v("raw_author_names")(0) = x)
      ),
      ujson.Num(7)
    )
    audit(
      O,
      """{"id":"I1","display_name":"U","ror":"https://ror.org/03yrm5c26","country_code":"US"}""",
      oa(OpenAlexNormalizer.Entity.Institutions),
      Vector(
        "ror" -> ((v, x) => v("ror") = x),
        "country_code" -> ((v, x) => v("country_code") = x)
      ),
      ujson.Bool(true)
    )
    audit(
      O,
      """{"id":"S1","display_name":"J","type":"journal","issn":["1234-5678"]}""",
      oa(OpenAlexNormalizer.Entity.Sources),
      Vector(
        "type" -> ((v, x) => v("type") = x),
        "issn" -> ((v, x) => v("issn") = x),
        "issn[0]" -> ((v, x) => v("issn")(0) = x)
      ),
      ujson.Num(7)
    )
    audit(
      O,
      """{"id":"T1","display_name":"X","description":"D"}""",
      oa(OpenAlexNormalizer.Entity.Topics),
      Vector("description" -> ((v, x) => v("description") = x)),
      ujson.Num(7)
    )
  }

  private val crossrefWork =
    """{"DOI":"10.1234/c","title":["T"],"container-title":["J"],"type":"journal-article",
      |"abstract":"<jats:p>Hello</jats:p>","issued":{"date-parts":[[2020]]},
      |"author":[{"given":"Ann","family":"Lee","name":"Org",
      |"ORCID":"http://orcid.org/0000-0002-1825-0097","affiliation":[{"name":"U"}]}]}""".stripMargin

  test("Crossref: every audited field of the wrong kind is reported at its own path") {
    def au(v: ujson.Value) = v("author")(0)
    audit(
      C,
      crossrefWork,
      cr,
      Vector(
        "container-title" -> ((v, x) => v("container-title") = x),
        "container-title[0]" -> ((v, x) => v("container-title")(0) = x),
        "type" -> ((v, x) => v("type") = x),
        "abstract" -> ((v, x) => v("abstract") = x),
        "author[0].given" -> ((v, x) => au(v)("given") = x),
        "author[0].family" -> ((v, x) => au(v)("family") = x),
        "author[0].name" -> ((v, x) => au(v)("name") = x),
        "author[0].ORCID" -> ((v, x) => au(v)("ORCID") = x),
        "author[0].affiliation" -> ((v, x) => au(v)("affiliation") = x),
        "author[0].affiliation[0]" -> ((v, x) => au(v)("affiliation")(0) = x),
        "author[0].affiliation[0].name" -> ((v, x) => au(v)("affiliation")(0)("name") = x)
      ),
      ujson.Num(7)
    )
    // A wrongly typed first title with a usable second one: the second is the title.
    val r = cr(crossrefWork.replace("\"title\":[\"T\"]", "\"title\":[5,\"Second\"]"))
    assertEquals(validWorks(r).map(_.title), Vector("Second"))
    assertEquals(shape(validRejects(r)), Vector(("WRONG_FIELD_TYPE", "title[0]", true)))
  }

  private val citation =
    """{"oci":"1-2","citing":"omid:br/1","cited":"omid:br/2","creation":"2020-01-01",
      |"timespan":"P1Y","journal_sc":"no","author_sc":"yes"}""".stripMargin

  test("OpenCitations: creation, timespan, and both flags of the wrong kind are reported") {
    audit(
      N,
      citation,
      oc,
      Vector(
        "creation" -> ((v, x) => v("creation") = x),
        "timespan" -> ((v, x) => v("timespan") = x),
        "journal_sc" -> ((v, x) => v("journal_sc") = x),
        "author_sc" -> ((v, x) => v("author_sc") = x)
      ),
      ujson.Bool(true)
    )
  }

  // ------------------------------------------------------------------------------------------
  // The new value rejects of round 4
  // ------------------------------------------------------------------------------------------

  test("INVALID_FLAG: anything but yes or no is a value reject, never read as false") {
    for (bad <- Vector("Yes", "NO", "true", "false", "1", "0", "y", "yes!", "si")) {
      val r = oc(citation.replace("\"journal_sc\":\"no\"", s"\"journal_sc\":\"$bad\""))
      assertAccountedFor(r, N)
      val links = citations(r)
      assertEquals(
        links.map(l => (l.journalSelfCitation, l.authorSelfCitation)),
        Vector((None, Some(true))),
        bad
      )
      assertEquals(shape(validRejects(r)), Vector(("INVALID_FLAG", "journal_sc", true)), bad)
      assertEquals(validRejects(r).map(_.reasonCode), Vector("INVALID_FLAG"), bad)
      assertEquals(
        counts(r),
        Map("opencitations.ACCEPTED" -> 1, "opencitations.INVALID_VALUE" -> 1)
      )
    }
    // Both flags read exactly; blank is absent; surrounding spaces are trimmed.
    val ok = oc(citation.replace("\"journal_sc\":\"no\"", "\"journal_sc\":\"  \""))
    assertEquals(
      (citations(ok).map(l => (l.journalSelfCitation, l.authorSelfCitation)), validRejects(ok)),
      (Vector((None, Some(true))), Vector.empty)
    )
    val no = oc(citation)
    assertEquals(citations(no).map(_.journalSelfCitation), Vector(Some(false)))
  }

  test("INVALID_COUNTRY_CODE: only two upper-case ASCII letters; the institution is kept") {
    val I = OpenAlexNormalizer.Entity.Institutions
    for (bad <- Vector("us", "Us", "USA", "U", "U1", "ÜS", "ＵＳ", "U S")) {
      val r =
        oa(I)(ujson.write(ujson.Obj("id" -> "I1", "display_name" -> "U", "country_code" -> bad)))
      assertAccountedFor(r, O)
      assertEquals(
        r.emissions.collect { case Emission.InstitutionRec(i, _) => i.countryCode },
        Vector(None),
        esc(bad)
      )
      assertEquals(
        shape(validRejects(r)),
        Vector(("INVALID_COUNTRY_CODE", "country_code", true)),
        esc(bad)
      )
      assertEquals(counts(r), Map("openalex.ACCEPTED" -> 1, "openalex.INVALID_VALUE" -> 1))
    }
    // Inside a work: the derived institution is still emitted, without a country.
    val w = run(O, openAlexWork, v => a0(v)("institutions")(0)("country_code") = "usa")(works)
    assertEquals(
      w.emissions.collect { case Emission.InstitutionRec(i, _) => i.countryCode },
      Vector(None)
    )
    assertEquals(
      shape(validRejects(w)),
      Vector(("INVALID_COUNTRY_CODE", "authorships[0].institutions[0].country_code", true))
    )
    val ok = oa(I)("""{"id":"I1","display_name":"U","country_code":" GB "}""")
    assertEquals(
      ok.emissions.collect { case Emission.InstitutionRec(i, _) => i.countryCode },
      Vector(Some("GB"))
    )
  }

  test("INVALID_VENUE_ID: a source ID that is not a source; no venue, no venue reference") {
    for (bad <- Vector("https://openalex.org/W1", "https://openalex.org/I1", "S", "S1 S2", "x")) {
      val r = run(O, openAlexWork, v => src(v)("id") = bad)(works)
      assertAccountedFor(r, O)
      assertEquals(validWorks(r).map(w => (w.venueId, w.venueName)), Vector((None, None)), bad)
      assertEquals(r.emissions.collect { case Emission.VenueRec(x, _) => x }, Vector.empty, bad)
      assertEquals(
        shape(validRejects(r)),
        Vector(("INVALID_VENUE_ID", "primary_location.source.id", true)),
        bad
      )
      assertEquals(counts(r), Map("openalex.ACCEPTED" -> 1, "openalex.INVALID_IDENTIFIER" -> 1))
    }
  }

  test("INVALID_INSTITUTION_ID: in authorships, affiliations, and author entities") {
    val bad = "https://openalex.org/A9"
    val viaInst = run(O, openAlexWork, v => a0(v)("institutions")(0)("id") = bad)(works)
    assertEquals(
      shape(validRejects(viaInst)),
      Vector(("INVALID_INSTITUTION_ID", "authorships[0].institutions[0].id", true))
    )
    assertEquals(
      viaInst.emissions.collect { case Emission.InstitutionRec(i, _) => i },
      Vector.empty
    )
    val viaAff =
      run(O, openAlexWork, v => a0(v)("affiliations")(0)("institution_ids")(0) = bad)(works)
    assertEquals(
      validRejects(viaAff).map(r => (r.reasonCode, r.recordRetained)),
      Vector(("INVALID_INSTITUTION_ID", true))
    )
    assert(
      validRejects(viaAff).head.violations.head.path
        .startsWith("authorships[0].affiliations[0].institution_ids"),
      validRejects(viaAff)
    )
    // The invalid ID never reaches the mention; the valid one from `institutions` stays.
    assertEquals(
      validWorks(viaAff).flatMap(_.authors.map(_.institutionIds.size)),
      Vector(1)
    )
    for (
      (path, set) <- Vector[(String, ujson.Value => Unit)](
        "last_known_institutions[0].id" -> (v => v("last_known_institutions")(0)("id") = bad),
        "affiliations[0].institution.id" -> (v => v("affiliations")(0)("institution")("id") = bad)
      )
    ) {
      val r = run(O, openAlexAuthor, set)(oa(OpenAlexNormalizer.Entity.Authors))
      assertAccountedFor(r, O)
      assertEquals(shape(validRejects(r)), Vector(("INVALID_INSTITUTION_ID", path, true)), path)
      assertEquals(profiles(r).map(_.institutionIds.size), Vector(1), path)
      assertEquals(counts(r), Map("openalex.ACCEPTED" -> 1, "openalex.INVALID_IDENTIFIER" -> 1))
    }
  }
}
