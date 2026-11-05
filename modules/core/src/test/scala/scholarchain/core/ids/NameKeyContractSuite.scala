package scholarchain.core.ids

/**
 * Frozen golden values of `name-key-v1`. Storage builds the researcher name index with these keys
 * and rag looks names up with them; changing any expected value here changes which researchers a
 * name finds and requires a new formula version (and a rebuilt index), never an edit in place.
 */
class NameKeyContractSuite extends munit.FunSuite {

  private def cp(codePoints: Int*): String =
    codePoints.map(c => new String(Character.toChars(c))).mkString

  /**
   * (description, input, expected key). Inputs use escapes so invisible characters are explicit.
   */
  private val Golden: Vector[(String, String, String)] = Vector(
    // casing and plain ASCII
    ("plain", "Ilsa Varnquist", "ilsa varnquist"),
    ("upper case", "ILSA VARNQUIST", "ilsa varnquist"),
    ("mixed case", "iLsA vArNqUiSt", "ilsa varnquist"),
    // diacritics, precomposed and decomposed
    ("acute, precomposed", "José O'Neil", "jose o neil"),
    ("acute, decomposed", "José O'Neil", "jose o neil"),
    ("upper case with diacritic", "JOSÉ O’NEIL", "jose o neil"),
    ("umlauts", "Jürgen Müller", "jurgen muller"),
    ("ring and diaeresis", "Ångström", "angstrom"),
    ("cedilla and tilde", "François Peña", "francois pena"),
    ("caron", "Dušan Čech", "dusan cech"),
    ("stacked marks (Vietnamese)", "Nguyễn Văn", "nguyen van"),
    // letters with no decomposition keep their identity
    ("stroke L has no decomposition", "Łukasz Kowalski", "łukasz kowalski"),
    ("slashed O has no decomposition", "Øyvind", "øyvind"),
    // case folding beyond simple lower-casing
    ("sharp s", "Straße", "strasse"),
    ("capital sharp s", "STRAẞE", "strasse"),
    ("already folded ss", "STRASSE", "strasse"),
    ("dotted capital I", "İsmail", "ismail"),
    ("dotless i", "ısmail", "ismail"),
    ("Greek final sigma kept at word end", "Σωκράτης", "σωκρατης"),
    ("Greek medial sigma typed at word end", "σωκρατησ", "σωκρατης"),
    // compatibility forms (NFKD)
    ("full-width letters and ideographic space", "Ｗｅｉ　Ｚｈａｎｇ", "wei zhang"),
    ("ligature fi", "ﬁona", "fiona"),
    ("mathematical bold", cp(0x1d400, 0x1d41d, 0x1d41a), "ada"),
    ("circled letter", "Ⓐda", "ada"),
    ("long s", "Roſa", "rosa"),
    // whitespace of every kind
    ("surrounding and repeated spaces", "  Wei   Zhang  ", "wei zhang"),
    ("tab and newlines", "Wei\t\r\nZhang", "wei zhang"),
    ("no-break space", "Wei Zhang", "wei zhang"),
    ("em space and narrow no-break space", "Wei  Zhang", "wei zhang"),
    ("zero width space is a word break", "Wei​Zhang", "wei zhang"),
    ("control character is a separator", "Wei\u0000Zhang", "wei zhang"),
    // invisible format characters vanish without a word break
    ("zero width joiner", "Wei‍Zhang", "weizhang"),
    ("soft hyphen", "Mül­ler", "muller"),
    ("byte order mark", "﻿Wei Zhang", "wei zhang"),
    ("bidi marks", "‎Wei Zhang‏", "wei zhang"),
    // punctuation, apostrophes, hyphens, symbols
    ("hyphenated given name", "Jean-Pierre Lefèvre", "jean pierre lefevre"),
    ("initials with dots", "J. R. R. Tolkien", "j r r tolkien"),
    ("comma name order is not reordered", "Zhang, Wei", "zhang wei"),
    ("modifier letter apostrophe", "OʼNeil", "o neil"),
    ("en dash", "Smith–Jones", "smith jones"),
    ("emoji", "Wei " + cp(0x1f600) + " Zhang", "wei zhang"),
    // dblp homonym suffixes and other digits
    ("dblp homonym suffix", "Wei Zhang 0001", "wei zhang"),
    ("full-width homonym suffix", "Wei Zhang ０００１", "wei zhang"),
    ("repeated four-digit words", "Wei Zhang 0001 0002", "wei zhang"),
    ("three digits are kept", "Wei Zhang 001", "wei zhang 001"),
    ("five digits are kept", "Wei Zhang 00012", "wei zhang 00012"),
    ("a lone four-digit word is kept", "2024", "2024"),
    ("digits inside a word are kept", "Wei2 Zhang", "wei2 zhang"),
    // other scripts
    ("Han", "张伟", "张伟"),
    ("Japanese iteration mark (Lm) is a letter", "佐々木", "佐々木"),
    ("Devanagari spacing vowel signs (Mc) are kept", "निखिल", "निखिल"),
    ("Devanagari virama (Mn) is removed", "विक्रम", "विकरम"),
    ("Hangul decomposes to conjoining jamo", "김민준", "김민준"),
    ("Cyrillic", "Анна", "анна"),
    ("Arabic", "محمد", "محمد")
  )

  test("golden values of name-key-v1") {
    assertEquals(NameKey.Version, "name-key-v1")
    Golden.foreach { case (what, input, expected) =>
      assertEquals(NameKey.of(input), Some(expected), what)
    }
  }

  test("every golden key is a fixed point (idempotent) and passes isKey") {
    Golden.foreach { case (what, _, expected) =>
      assertEquals(NameKey.of(expected), Some(expected), what)
      assert(NameKey.isKey(expected), what)
    }
  }

  test("keys contain only word characters separated by single ASCII spaces") {
    Golden.foreach { case (what, _, expected) =>
      assert(!expected.startsWith(" ") && !expected.endsWith(" ") && !expected.contains("  "), what)
      assert(expected.forall(ch => ch != '\t' && ch != ' ' && !Character.isISOControl(ch)), what)
    }
  }

  test("spellings of one name share a key") {
    val variants = Vector(
      "José O'Neil",
      "jose o neil",
      "JOSE O NEIL",
      "José  O’Neil",
      "Ｊｏｓｅ Ｏ'Ｎｅｉｌ",
      " josé o-neil "
    )
    assertEquals(variants.flatMap(NameKey.of).distinct, Vector("jose o neil"))
  }

  test("deliberate non-goals: cross-script confusables and name order stay distinct") {
    // Cyrillic a (U+0430) looks like Latin a but is a different letter.
    assertNotEquals(NameKey.of("аnna"), NameKey.of("anna"))
    assertNotEquals(NameKey.of("Zhang Wei"), NameKey.of("Wei Zhang"))
    assertNotEquals(NameKey.of("Łukasz"), NameKey.of("Lukasz"))
  }

  test("names with no word characters and malformed text have no key") {
    Vector(
      null,
      "",
      "   ",
      " 　\t",
      "'-.,;",
      "‍­﻿",
      "́̈",
      cp(0x1f600)
    ).foreach(s => assertEquals(NameKey.of(s), None, String.valueOf(s)))
    assertEquals(NameKey.of("Wei\ud800 Zhang"), None, "unpaired high surrogate")
    assertEquals(NameKey.of("\udc00Wei"), None, "unpaired low surrogate")
  }

  test("isKey accepts only canonical keys") {
    assert(NameKey.isKey("wei zhang"))
    Vector("Wei Zhang", " wei zhang", "wei  zhang", "wei zhang 0001", "josé", "", null)
      .foreach(s => assert(!NameKey.isKey(s), String.valueOf(s)))
  }
}
