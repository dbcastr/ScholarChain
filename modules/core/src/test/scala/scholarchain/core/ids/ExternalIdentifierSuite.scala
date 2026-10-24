package scholarchain.core.ids

/**
 * External identifier rules mirrored from datasets/schemas/identifiers.yaml (identifiers-v2). Only
 * synthetic identifiers are used: DOI prefix 10.5555 and the synthetic ORCID iDs.
 */
class ExternalIdentifierSuite extends munit.FunSuite {

  test("DOI: resolver prefixes are stripped case-insensitively and ASCII letters are lowercased") {
    val expected = Some("10.5555/scholarchain-synthetic.0001")
    assertEquals(Doi.normalize("https://doi.org/10.5555/SCHOLARCHAIN-SYNTHETIC.0001"), expected)
    assertEquals(Doi.normalize("http://doi.org/10.5555/scholarchain-synthetic.0001"), expected)
    assertEquals(Doi.normalize("https://dx.doi.org/10.5555/scholarchain-synthetic.0001"), expected)
    assertEquals(Doi.normalize("HTTP://DX.DOI.ORG/10.5555/Scholarchain-Synthetic.0001"), expected)
    assertEquals(Doi.normalize("doi:10.5555/scholarchain-synthetic.0001"), expected)
    assertEquals(Doi.normalize("DOI:10.5555/scholarchain-synthetic.0001"), expected)
    assertEquals(Doi.normalize("  10.5555/scholarchain-synthetic.0001  "), expected)
  }

  test("DOI: only URL forms are percent-decoded, as UTF-8; only Basic Latin A-Z is case-folded") {
    assertEquals(Doi.normalize("https://doi.org/10.5555/a%2Fb"), Some("10.5555/a/b"))
    assertEquals(Doi.normalize("https://doi.org/10.5555/caf%C3%A9"), Some("10.5555/café"))
    assertEquals(Doi.normalize("http://dx.doi.org/10.5555/a%25b"), Some("10.5555/a%b"))
    assertEquals(Doi.normalize("10.5555/CAFÉ"), Some("10.5555/cafÉ"))
  }

  test("DOI: bare and doi: forms are never percent-decoded; '%' is a literal DOI character") {
    assertEquals(Doi.normalize("10.5555/a%2Fb"), Some("10.5555/a%2fb"))
    assertEquals(Doi.normalize("10.5555/a%2541"), Some("10.5555/a%2541"))
    assertEquals(Doi.normalize("doi:10.5555/a%2541"), Some("10.5555/a%2541"))
    assertEquals(Doi.normalize("DOI:10.5555/a%zz"), Some("10.5555/a%zz"))
    assertEquals(Doi.normalize("10.5555/a%"), Some("10.5555/a%"))
  }

  test("DOI: in URL forms, malformed escapes, invalid UTF-8, and non-ASCII hex are rejected") {
    assertEquals(Doi.normalize("https://doi.org/10.5555/a%zz"), None)
    assertEquals(Doi.normalize("https://doi.org/10.5555/a%4"), None)
    assertEquals(Doi.normalize("https://doi.org/10.5555/a%C3"), None)
    assertEquals(Doi.normalize("https://doi.org/10.5555/a%٤١"), None)
    assertEquals(Doi.normalize("https://doi.org/10.5555/a%20b"), None)
  }

  test("DOI: prefix matching folds ASCII only; unpaired surrogates are rejected") {
    // U+212A KELVIN SIGN and U+017F LONG S must not be read as 'k' / 's'.
    assertEquals(Doi.normalize("http\u017F://doi.org/10.5555/x"), None)
    assertEquals(Doi.normalize("10.5555/x\uD800"), None)
    assertEquals(Doi.normalize("https://doi.org/10.5555/x\uDC00y"), None)
    assertEquals(Doi.normalize("10.5555/\uD83D\uDE00"), Some("10.5555/\uD83D\uDE00"))
  }

  test("DOI: normalization is idempotent; the reviewer's a%2541 input stays valid") {
    // Round-1 failure: fromDoi("10.5555/a%2541") produced doi:10.5555/a%41, which isValid rejected.
    assertEquals(WorkId.fromDoi("10.5555/a%2541"), Some("doi:10.5555/a%2541"))
    assert(WorkId.isValid("doi:10.5555/a%2541"))
    assertEquals(WorkId.fromDoi("https://doi.org/10.5555/a%2541"), Some("doi:10.5555/a%41"))
    assert(WorkId.isValid("doi:10.5555/a%41"))
    val inputs = Vector(
      "10.5555/a%2541",
      "10.5555/A%2541",
      "doi:10.5555/a%2541",
      "https://doi.org/10.5555/a%2541",
      "https://doi.org/10.5555/a%252541",
      "HTTPS://DX.DOI.ORG/10.5555/A%25B",
      "https://doi.org/10.5555/caf%C3%A9",
      "10.5555/a%zz",
      "10.5555/a%",
      "  doi:10.5555/SCHOLARCHAIN-SYNTHETIC.0001 ",
      "https://doi.org/10.5555/doi%3A10.1%2Fx",
      "10.1002/(SICI)1097-4571(199806)49:8<693::AID-ASI4>3.0.CO;2-0",
      "10.5555/x#y?z"
    )
    inputs.foreach { x =>
      val n = Doi.normalize(x)
      assert(n.isDefined, s"$x should be accepted")
      n.foreach { c =>
        assertEquals(Doi.normalize(c), Some(c), s"normalize is not a fixed point on $x")
        assert(Doi.isCanonical(c), s"normalize($x) = $c is not canonical")
        assertEquals(WorkId.fromDoi(c), WorkId.fromDoi(x))
        assert(WorkId.fromDoi(x).forall(WorkId.isValid), s"fromDoi($x) is not a valid work ID")
      }
    }
  }

  test("DOI: grammar requires directory 10, numeric registrant segments, and a suffix") {
    assertEquals(Doi.normalize("11.5555/x"), None)
    assertEquals(Doi.normalize("10.5555/"), None)
    assertEquals(Doi.normalize("10./x"), None)
    assertEquals(Doi.normalize("10.55a5/x"), None)
    assertEquals(Doi.normalize("10.5555/a b"), None)
    assertEquals(Doi.normalize("10.5555/a b"), None)
    assertEquals(Doi.normalize(""), None)
    assertEquals(Doi.normalize(null), None)
    assertEquals(Doi.normalize("10.5555.1/x"), Some("10.5555.1/x"))
  }

  test("DOI: canonical form is a fixed point") {
    assert(Doi.isCanonical("10.5555/scholarchain-synthetic.0001"))
    assert(!Doi.isCanonical("10.5555/SCHOLARCHAIN-SYNTHETIC.0001"))
    assert(!Doi.isCanonical("doi:10.5555/x"))
    assert(!Doi.isCanonical("https://doi.org/10.5555/x"))
    assert(Doi.isCanonical("10.5555/a%2541"))
    assert(Doi.isCanonical("10.5555/a%41"))
  }

  test("ORCID: MOD 11-2 check character on synthetic iDs") {
    assertEquals(Orcid.checkCharacter("000000000000001"), 'X')
    assertEquals(Orcid.checkCharacter("000000000000002"), '8')
    assertEquals(Orcid.checkCharacter("000000000000003"), '6')
    assertEquals(Orcid.checkCharacter("000000000000004"), '4')
  }

  test("ORCID: valid synthetic iDs normalize, URI forms are stripped") {
    assertEquals(Orcid.normalize("0000-0000-0000-001X"), Some("0000-0000-0000-001X"))
    assertEquals(
      Orcid.normalize("https://orcid.org/0000-0000-0000-0028"),
      Some("0000-0000-0000-0028")
    )
    assertEquals(
      Orcid.normalize("http://orcid.org/0000-0000-0000-0036"),
      Some("0000-0000-0000-0036")
    )
  }

  test("ORCID: bad checksum, lowercase x, and wrong shapes are rejected, never repaired") {
    assertEquals(Orcid.normalize("0000-0000-0000-0045"), None)
    assertEquals(Orcid.normalize("0000-0000-0000-001x"), None)
    assertEquals(Orcid.normalize("0000000000000001X"), None)
    assertEquals(Orcid.normalize("0000-0000-0000-01X"), None)
    assertEquals(Orcid.normalize("orcid:0000-0000-0000-001X"), None)
    assertEquals(Orcid.normalize(null), None)
  }

  test("OpenAlex: bare and URL forms, case-insensitive, canonical uppercase letter") {
    assertEquals(OpenAlexId.normalize("https://openalex.org/w123"), Some("W123"))
    assertEquals(OpenAlexId.normalize("HTTPS://OPENALEX.ORG/A42"), Some("A42"))
    assertEquals(OpenAlexId.normalize("i7"), Some("I7"))
    assertEquals(OpenAlexId.normalize("X123"), None)
    assertEquals(OpenAlexId.normalize("W"), None)
    assertEquals(OpenAlexId.normalize("W12a"), None)
  }

  test("OpenAlex: entity kind restriction") {
    assertEquals(OpenAlexId.normalize("A42", OpenAlexEntity.Author), Some("A42"))
    assertEquals(OpenAlexId.normalize("A42", OpenAlexEntity.Work), None)
    assertEquals(OpenAlexId.kindOf("T9"), Some(OpenAlexEntity.Topic))
    assertEquals(OpenAlexId.kindOf("t9"), None)
  }

  test("dblp key: opaque slash-separated, case-sensitive, no whitespace or quotes") {
    assert(DblpKey.isValid("journals/scholarchain-synthetic/VarnquistQO21"))
    assert(DblpKey.isValid("homepages/scholarchain-synthetic/1"))
    assert(!DblpKey.isValid("noslash"))
    assert(!DblpKey.isValid("journals//x"))
    assert(!DblpKey.isValid("journals/a b"))
    assert(!DblpKey.isValid("journals/a\"b"))
    assert(!DblpKey.isValid("/journals/x"))
  }

  test("OMID and ROR shapes") {
    assert(Omid.isValid("omid:br/06202769680"))
    assert(Omid.isValid("omid:ra/1"))
    assert(Omid.isBibliographicResource("omid:br/1"))
    assert(!Omid.isBibliographicResource("omid:ra/1"))
    assert(!Omid.isValid("omid:xx/1"))
    assertEquals(Ror.normalize("https://ror.org/0ABCdef12"), Some("0abcdef12"))
    assertEquals(Ror.normalize("ror.org/0abcdef12"), None)
    assert(Ror.isCanonicalBare("0abcdef12"))
    assert(!Ror.isCanonicalBare("0ABC"))
  }

  test("work external IDs: pmid, pmcid, and mag normalization (synthetic values)") {
    import WorkExternalId.normalize
    assertEquals(normalize("pmid", "https://pubmed.ncbi.nlm.nih.gov/90000001"), Some("90000001"))
    assertEquals(normalize("pmid", "http://PubMed.ncbi.nlm.nih.gov/90000001/"), Some("90000001"))
    assertEquals(normalize("pmid", "PMID:90000001"), Some("90000001"))
    assertEquals(normalize("pmid", " 90000001 "), Some("90000001"))
    assertEquals(normalize("pmid", "090000001"), None)
    assertEquals(normalize("pmid", "9000x"), None)
    assertEquals(
      normalize("pmcid", "https://www.ncbi.nlm.nih.gov/pmc/articles/pmc9000001/"),
      Some("PMC9000001")
    )
    assertEquals(normalize("pmcid", "PMC9000001"), Some("PMC9000001"))
    assertEquals(normalize("pmcid", "9000001"), None)
    assertEquals(normalize("mag", "9000000001"), Some("9000000001"))
    assertEquals(normalize("mag", "https://openalex.org/W9000000001"), None)
  }

  test("work external IDs: reserved and malformed types are refused, other types are tokens") {
    WorkExternalId.ReservedTypes.foreach { t =>
      assert(!WorkExternalId.isValidType(t), t)
      assertEquals(WorkExternalId.normalize(t, "10.5555/x"), None)
    }
    assertEquals(WorkExternalId.ReservedTypes, Set("doi", "dblp", "openalex", "omid"))
    assert(!WorkExternalId.isValidType("PMID"))
    assert(!WorkExternalId.isValidType("open-alex"))
    assert(!WorkExternalId.isValidType(""))
    assert(WorkExternalId.isValid("wikidata", "Q90000001"))
    assert(!WorkExternalId.isValid("wikidata", "Q 9"))
    assert(!WorkExternalId.isValid("wikidata", ""))
    assert(WorkExternalId.isValid("pmid", "90000001"))
    assert(!WorkExternalId.isValid("pmid", "https://pubmed.ncbi.nlm.nih.gov/90000001"))
  }
}
