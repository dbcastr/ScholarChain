package scholarchain.er.text

class NormalizeSuite extends munit.FunSuite {

  test("unicode: NFKD folding drops marks and format characters and lowercases") {
    assertEquals(Normalize.fold("Jürgen Müller"), "jurgen muller")
    assertEquals(Normalize.fold("Ｆｕｌｌ"), "full") // full-width letters
    assertEquals(Normalize.fold("Mül­ler"), "muller") // soft hyphen is not a break
    assertEquals(Normalize.fold("Zoë​Ann"), "zoe ann") // zero width space is a break
    assertEquals(Normalize.fold("İSTANBUL"), "istanbul") // Locale.ROOT, no Turkish dotless i
  }

  test("whitespace: every Unicode space run collapses to one ASCII space") {
    assertEquals(Normalize.whitespace("  a  b\tc d　e\n"), "a b c d e")
  }

  test("punctuation: titles keep only letters and digits") {
    assertEquals(
      Normalize.title("Graphs, Paths & Bridges: a (re)view!"),
      "graphs paths bridges a re view"
    )
    assertEquals(Normalize.title("k-Core decomposition."), "k core decomposition")
  }

  test("title markup: tags, character references, and TeX are removed, text kept") {
    assertEquals(Normalize.title("On <i>k</i>-cores in H<sub>2</sub>O"), "on k cores in h 2 o")
    assertEquals(Normalize.title("Fast &amp; Fair: caf&#233; caf&#xE9;"), "fast fair cafe cafe")
    assertEquals(
      Normalize.title("The \\emph{Rényi} entropy $O(n \\log n)$"),
      "the renyi entropy o n n"
    )
    assertEquals(Normalize.title("\\textbf{\\emph{Nested}} markup"), "nested markup")
    assertEquals(
      Normalize.title("<mml:math><mml:mi>x</mml:mi></mml:math> squared"),
      Normalize.title("x squared")
    )
  }

  test("names: comma form is name-order inverted") {
    val n = PersonName.parse("Varnquist, Ilsa")
    assertEquals(n.givenNames, Vector("ilsa"))
    assertEquals(n.family, Vector("varnquist"))
    assertEquals(n.normalized, PersonName.parse("Ilsa Varnquist").normalized)
  }

  test("names: initials with dots, hyphens, and capital runs split into initials") {
    assertEquals(PersonName.parse("J.-P. Serre").givenNames, Vector("j", "p"))
    assertEquals(PersonName.parse("J.P. Serre").givenNames, Vector("j", "p"))
    assertEquals(PersonName.parse("JP Serre").givenNames, Vector("j", "p"))
    assertEquals(PersonName.parse("Jean-Pierre Serre").givenNames, Vector("jean", "pierre"))
    assertEquals(PersonName.parse("Jean-Pierre Serre").initials, "jp")
    assertEquals(PersonName.parse("Serre, J.-P.").initials, "jp")
  }

  test("names: particles join the family name; generational suffixes are dropped") {
    val v = PersonName.parse("Ludo van der Berg")
    assertEquals(v.givenNames, Vector("ludo"))
    assertEquals(v.family, Vector("van", "der", "berg"))
    assertEquals(PersonName.parse("Martin Luther King Jr.").family, Vector("king"))
    assertEquals(PersonName.parse("King, Martin, Jr.").givenNames, Vector("martin"))
  }

  test("names: a dblp homonym suffix is split off, including full-width digits") {
    val n = PersonName.parse("Ilsa Varnquist 0001")
    assertEquals(n.homonymSuffix, Some("0001"))
    assertEquals(n.normalized, "ilsa varnquist")
    assertEquals(PersonName.parse("Ilsa Varnquist ０００２").homonymSuffix, Some("0002"))
    assertEquals(PersonName.parse("Ilsa Varnquist").homonymSuffix, None)
  }

  test("names: given-name compatibility over initials and missing middle names") {
    def p(s: String) = PersonName.parse(s)
    assertEquals(PersonName.givenCompatible(p("J. Smith"), p("John Smith")), Some(true))
    assertEquals(PersonName.givenCompatible(p("John Q. Smith"), p("John Smith")), Some(true))
    assertEquals(PersonName.givenCompatible(p("John Smith"), p("James Smith")), Some(false))
    assertEquals(PersonName.givenCompatible(p("J. Smith"), p("K. Smith")), Some(false))
    assertEquals(PersonName.givenCompatible(p("Smith"), p("John Smith")), None)
    assert(PersonName.fullGivenConflict(p("John Smith"), p("James Smith")))
    assert(!PersonName.fullGivenConflict(p("J. Smith"), p("James Smith")))
  }

  test("names: swapped order is detected as compatible, different families are not") {
    def p(s: String) = PersonName.parse(s)
    assert(PersonName.sameTokensReordered(p("Wang Wei"), p("Wei Wang")))
    assert(PersonName.compatible(p("Wang Wei"), p("Wei Wang")))
    assert(PersonName.compatible(p("Varnquist, I."), p("Ilsa Varnquist")))
    assert(!PersonName.compatible(p("Ilsa Varnquist"), p("Ilsa Varnberg")))
    assert(!PersonName.compatible(p(""), p("Ilsa Varnquist")))
  }
}

class SimilaritySuite extends munit.FunSuite {
  test("Jaro-Winkler matches the published reference values") {
    assertEqualsDouble(Similarity.jaroWinkler("martha", "marhta"), 0.9611, 1e-4)
    assertEqualsDouble(Similarity.jaroWinkler("dixon", "dicksonx"), 0.8133, 1e-4)
    assertEqualsDouble(Similarity.jaroWinkler("same", "same"), 1.0, 1e-12)
    assertEqualsDouble(Similarity.jaroWinkler("abc", "xyz"), 0.0, 1e-12)
  }

  test("Jaccard of two empty sets is 0, not 1") {
    assertEqualsDouble(Similarity.jaccard(Set.empty[String], Set.empty[String]), 0.0, 0.0)
    assertEqualsDouble(Similarity.jaccard(Set("a", "b"), Set("b", "c")), 1.0 / 3, 1e-12)
  }
}
