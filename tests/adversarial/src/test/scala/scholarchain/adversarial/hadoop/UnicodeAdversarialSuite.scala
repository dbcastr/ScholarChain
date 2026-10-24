package scholarchain.adversarial.hadoop

import java.nio.charset.StandardCharsets
import java.text.Normalizer

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.core.ids.{Doi, Orcid}
import scholarchain.core.model.SourceType
import scholarchain.hadoop.features.{BlockMember, BlockingKeys, MatchFeatures}
import scholarchain.hadoop.text.TextNormalization

/**
 * Adversarial Unicode through the dblp parser and normalizer, text normalization
 * (`text-normalization-v2`), blocking keys (`blocking-v1`), and match features: NFC vs NFD,
 * homoglyphs, combining marks, zero-width and bidi format characters, RTL scripts, surrogate pairs
 * and emoji, and full-width digits in years and identifiers.
 */
class UnicodeAdversarialSuite extends munit.FunSuite {

  private def name(raw: String): String = TextNormalization.name(raw)
  private def keys(raw: String): Vector[String] = BlockingKeys.researcher(name(raw))

  /** One dblp record through the parser and normalizer, decoded as UTF-8. */
  private def dblpUtf8(record: String) = dblp(record, charset = StandardCharsets.UTF_8)

  // ------------------------------------------------------------------------------------------
  // Canonical equivalence and combining marks
  // ------------------------------------------------------------------------------------------

  test("NFC and NFD spellings of a name normalize, block, and parse identically") {
    val nfc = "Ren\u00e9e M\u00fcller-\u0160imi\u0107"
    val nfd = Normalizer.normalize(nfc, Normalizer.Form.NFD)
    assertNotEquals(nfc, nfd)
    assertEquals(name(nfc), "renee muller-simic")
    assertEquals(name(nfd), name(nfc))
    assertEquals(keys(nfd), keys(nfc))
    assertEquals(keys(nfc), Vector("R|muller-simic|r", "R|renee|m"))
    val fromNfc = validWorks(dblpUtf8(article(authors = Seq(nfc)))).head.authors.head
    val fromNfd = validWorks(dblpUtf8(article(authors = Seq(nfd)))).head.authors.head
    assertEquals(fromNfd.normalizedName, fromNfc.normalizedName)
    // The raw name is kept byte-for-byte (provenance), only the normalized form is folded.
    assertEquals(fromNfd.rawName, nfd)
    assertEquals(fromNfc.rawName, nfc)
  }

  test("stacked and stray combining marks are removed (Zalgo text)") {
    val zalgo = "W\u0301\u0302\u0303\u0304\u0305e\u0306\u0307\u0308i\u0309 W\u030a\u030ba\u030cng"
    assertEquals(name(zalgo), "wei wang")
    assertEquals(keys(zalgo), keys("Wei Wang"))
    // A combining mark with no base character, alone, normalizes to nothing.
    assertEquals(name("\u0301\u0308"), "")
    val r = dblpUtf8(article(authors = Seq("\u0301\u0308")))
    assertEquals(validRejects(r).map(_.reasonCode), Vector("CONTRACT_VIOLATION"))
    assert(validRejects(r).head.violations.exists(_.path.endsWith("normalizedName")))
    assertAccountedFor(r, SourceType.Dblp)
  }

  test("spacing combining marks (Indic vowel signs) do not split a name into extra tokens") {
    // "Amit Kumar" in Devanagari: U+093F and U+093E are spacing combining marks (Mc), part of
    // the word. Two words in must give two name tokens out, or surname and initial keys break.
    val amitKumar = "\u0905\u092e\u093f\u0924 \u0915\u0941\u092e\u093e\u0930"
    val tokens = name(amitKumar).split(' ').toVector
    assertEquals(tokens.size, 2, s"normalized '${name(amitKumar)}'")
  }

  // ------------------------------------------------------------------------------------------
  // Homoglyphs and confusables
  // ------------------------------------------------------------------------------------------

  test("homoglyphs are not folded: Cyrillic and Latin look-alikes give distinct keys") {
    val latin = "Anna Lee"
    val cyrillic = "\u0410nna L\u0435\u0435" // Cyrillic A and ie
    assertNotEquals(name(cyrillic), name(latin))
    assertEquals(name(cyrillic), "\u0430nna l\u0435\u0435")
    assertEquals(keys(latin), Vector("R|lee|a", "R|anna|l"))
    assertEquals(keys(cyrillic), Vector("R|l\u0435\u0435|\u0430", "R|\u0430nna|l"))
    assert(keys(latin).intersect(keys(cyrillic)).isEmpty)
    // Greek capital omicron vs Latin O in a DOI suffix: different DOIs, no silent merge.
    assertNotEquals(Doi.normalize("10.1234/\u039f1"), Doi.normalize("10.1234/O1"))
  }

  test("compatibility forms (ligatures, math letters, full-width) fold to the plain form") {
    assertEquals(name("\ufb01ona \ud835\udc00rcher"), "fiona archer")
    assertEquals(name("\uff37\uff45\uff49 \uff37\uff41\uff4e\uff47"), "wei wang")
    assertEquals(keys("\uff37\uff45\uff49 \uff37\uff41\uff4e\uff47"), keys("Wei Wang"))
    assertEquals(TextNormalization.title("\uff24\uff45\uff45\uff50 \u2460"), "deep 1")
  }

  // ------------------------------------------------------------------------------------------
  // Zero-width, format, and bidi characters
  // ------------------------------------------------------------------------------------------

  test("bidi and zero-width characters at token edges are removed without changing tokens") {
    val variants = Vector(
      "\u200fWei Wang\u200f",
      "\u202aWei\u202c Wang",
      "\ufeffWei Wang",
      "Wei \u200bWang",
      "Wei\u200e Wang"
    )
    variants.foreach(v => assertEquals(name(v), "wei wang", v.map(_.toInt.toHexString).mkString))
  }

  test("zero-width and soft-hyphen characters inside a word do not split the word") {
    // U+00AD SOFT HYPHEN is a declared dblp DTD entity (&shy;); U+200D, U+200C, and U+2060 are
    // joiners or non-breaking format characters (category Cf) that never mark a word boundary.
    val inside = Vector(
      "Hans M\u00fcl\u00adler",
      "Hans M\u00fc\u200dller",
      "Hans M\u00fcl\u200cler",
      "Hans M\u00fcl\u2060ler"
    )
    val got = inside.map(v => v.map(c => f"${c.toInt}%04X").mkString(" ") -> name(v))
    assertEquals(got.filter(_._2 != "hans muller"), Vector.empty[(String, String)])
    // Through the dblp parser with the DTD entity too.
    val w = validWorks(dblp(article(authors = Seq("Hans M&uuml;l&shy;ler")))).head
    assertEquals(w.authors.head.normalizedName, "hans muller")
    assertEquals(BlockingKeys.researcher(w.authors.head.normalizedName).head, "R|muller|h")
  }

  test("RTL names: Arabic and Hebrew letters are kept in logical order; overrides are dropped") {
    val arabic = "\u200f\u0639\u0644\u064a \u062d\u0633\u0646\u200f" // Ali Hassan
    assertEquals(name(arabic), "\u0639\u0644\u064a \u062d\u0633\u0646")
    assertEquals(keys(arabic), Vector("R|\u062d\u0633\u0646|\u0639", "R|\u0639\u0644\u064a|\u062d"))
    // Visual spoofing with RIGHT-TO-LEFT OVERRIDE: the logical text is what is normalized.
    val spoof = "Bob \u202eyelk\u202c"
    assertEquals(name(spoof), "bob yelk")
    val r = dblpUtf8(article(authors = Seq(arabic, spoof), title = "\u202eepyT\u202c Title"))
    val w = validWorks(r).head
    assertEquals(w.authors.map(_.rawName), Vector(arabic.trim, spoof))
    assertEquals(w.normalizedTitle, "epyt title")
  }

  // ------------------------------------------------------------------------------------------
  // Surrogate pairs and emoji
  // ------------------------------------------------------------------------------------------

  test("emoji and symbols are separators in titles; an emoji-only name is a contract reject") {
    assertEquals(
      TextNormalization.title("Deep \ud83e\udd16 Learning\ud83d\ude00!"),
      "deep learning"
    )
    val r = dblpUtf8(article(authors = Seq("Ann Lee", "\ud83e\udd16\ud83d\ude00")))
    assertEquals(works(r), Vector.empty)
    val rej = validRejects(r)
    assertEquals(rej.map(_.reasonCode), Vector("CONTRACT_VIOLATION"))
    assert(rej.head.violations.exists(_.path.endsWith("normalizedName")), rej.head.violations)
    assertEquals(counts(r), Map("dblp.REJECTED" -> 1, "dblp.SCHEMA_FAILURE" -> 1))
  }

  test("supplementary-plane letters survive normalization as whole code points") {
    val n =
      "\ud842\udfb7\u7530 \u592a\u90ce" // \ud842\udfb7\u7530 \u592a\u90ce (U+20BB7 is outside the BMP)
    assertEquals(name(n), n)
    val w = validWorks(dblpUtf8(article(authors = Seq(n), title = "\ud842\udfb7 Study"))).head
    assertEquals(w.authors.head.normalizedName, n)
    assertEquals(w.normalizedTitle, "\ud842\udfb7 study")
    // Numeric character references to supplementary code points decode to surrogate pairs.
    val e = validWorks(dblp(article(title = "Smile &#128512; &#x1F600; now"))).head
    assertEquals(e.title, "Smile \ud83d\ude00 \ud83d\ude00 now")
    // References to surrogate code points are not characters.
    assertEquals(
      validRejects(dblp(article(title = "&#xD83D;&#xDE00;"))).map(_.reasonCode),
      Vector("MALFORMED_XML")
    )
  }

  test("blocking initials are whole code points, never a lone surrogate") {
    // U+20BB7 and U+20B9F share the high surrogate U+D842 but are different characters.
    val a = "\ud842\udfb7 Lee"
    val b = "\ud842\udf9f Lee"
    // Compared in escaped form: a lone surrogate in a failure message is not encodable.
    val ka = keys(a).map(esc)
    val kb = keys(b).map(esc)
    assert(!keys(a).exists(hasUnpairedSurrogate), s"lone surrogate in $ka")
    assert(!keys(b).exists(hasUnpairedSurrogate), s"lone surrogate in $kb")
    assertEquals(ka, Vector("R|lee|\ud842\udfb7", "R|\ud842\udfb7|l").map(esc))
    assert(ka.intersect(kb).isEmpty, s"different initials share a block: $ka / $kb")
    val ma = BlockMember.ofWork(validWorks(dblpUtf8(article(authors = Seq(a)))).head, Snapshot, 50)
    val mb = BlockMember.ofWork(
      validWorks(dblpUtf8(article(key = "journals/adv/A2", authors = Seq(b)))).head,
      Snapshot,
      50
    )
    val f = MatchFeatures.researcher(ma(1), mb(1))
    assertEquals(f.get("firstInitialEqual"), Some(0.0))
  }

  test("a reject excerpt cut at maxExcerptChars never splits a surrogate pair") {
    // Place the first emoji's high surrogate at UTF-16 index 1999, so take(2000) cuts the pair.
    val prefix = article(title = "\u0000", year = "20x0").indexOf('\u0000')
    val title = ("x" * (1999 - prefix)) + ("\ud83d\ude00" * 20)
    val record = article(title = title, year = "20x0")
    assert(Character.isHighSurrogate(record.charAt(1999)))
    val r = DblpNormalizerFor.utf8(record, maxExcerpt = 2000)
    val rej = validRejects(r)
    assertEquals(rej.map(_.reasonCode), Vector("MALFORMED_YEAR"))
    assert(!hasUnpairedSurrogate(rej.head.rawExcerpt), "excerpt ends in a lone high surrogate")
  }

  // ------------------------------------------------------------------------------------------
  // Full-width digits in years and identifiers
  // ------------------------------------------------------------------------------------------

  test("full-width digits in a year are MALFORMED_YEAR, never read as a number") {
    for (y <- Vector("\uff12\uff10\uff12\uff10", "\u0662\u0660\u0662\u0660", "2020\u200b")) {
      val r = dblpUtf8(article(year = y))
      val rej = validRejects(r)
      assertEquals(rej.map(_.reasonCode), Vector("MALFORMED_YEAR"), y)
      assertEquals(counts(r), Map("dblp.REJECTED" -> 1, "dblp.SCHEMA_FAILURE" -> 1), y)
    }
    // ASCII digits with surrounding whitespace are fine (whitespace is collapsed and trimmed).
    assertEquals(validWorks(dblp(article(year = " 2020\n"))).map(_.year), Vector(Some(2020)))
  }

  test(
    "full-width digits in ORCIDs and DOIs are invalid identifiers (value rejects, record kept)"
  ) {
    val fwOrcid = "\uff10\uff10\uff10\uff10-\uff10\uff10\uff10\uff12-1825-0097"
    assertEquals(Orcid.normalize(fwOrcid), None)
    assertEquals(Doi.normalize("\uff11\uff10.1234/abc"), None)
    val rec =
      s"""<article key="journals/adv/FW1"><author orcid="$fwOrcid">Josiah Carberry</author>""" +
        "<title>T</title><year>2020</year><journal>J</journal>" +
        "<ee>https://doi.org/\uff11\uff10.1234/abc</ee></article>"
    val r = dblpUtf8(rec)
    val w = validWorks(r)
    assertEquals(
      w.map(x => (x.workId, x.doi, x.authors.head.orcid)),
      Vector(
        ("dblp:journals/adv/FW1", None, None)
      )
    )
    val rej = validRejects(r)
    assertEquals(rej.map(_.reasonCode).sorted, Vector("INVALID_DOI", "INVALID_ORCID"))
    assert(rej.forall(_.recordRetained))
    assertEquals(
      counts(r),
      Map("dblp.ACCEPTED" -> 1, "dblp.INVALID_IDENTIFIER" -> 2)
    )
  }

  test("a full-width dblp homonym suffix is not left behind as a surname token") {
    // dblp writes homonym numbers as ' 0001'. The same suffix in full-width digits must not
    // become the surname after NFKD folding (it would put every such name in block R|0001|..).
    val n = name("Wei Wang \uff10\uff10\uff10\uff11")
    assertEquals(n, "wei wang", s"normalized '$n'")
    assertEquals(name("Wei Wang 0001"), "wei wang")
  }

  // ------------------------------------------------------------------------------------------
  // text-normalization-v2: format characters (Cf) removed, U+200B still a word break
  // ------------------------------------------------------------------------------------------

  test("supplementary-plane format characters (tag characters) are removed as whole code points") {
    // U+E0020 TAG SPACE and U+E0001 LANGUAGE TAG are category Cf outside the BMP (surrogate pairs).
    val tagSpace = "\udb40\udc20"
    val langTag = "\udb40\udc01"
    val got = Vector(
      name("Hans M\u00fcl" + tagSpace + "ler"),
      name(langTag + "Hans M\u00fcller"),
      TextNormalization.title("Deep" + tagSpace + "Learning")
    )
    assert(!got.exists(hasUnpairedSurrogate), got.map(esc).toString)
    assertEquals(got.map(esc), Vector("hans muller", "hans muller", "deeplearning"))
  }

  test("U+200B ZERO WIDTH SPACE stays a word break, also next to removed format characters") {
    assertEquals(name("Hans M\u00fcl\u200bler"), "hans mul ler")
    assertEquals(name("Ann\u200d\u200bLee"), "ann lee")
    assertEquals(name("Ann\u200b\u00adLee"), "ann lee")
    assertEquals(TextNormalization.title("Deep\u200bLearning"), "deep learning")
    assertEquals(TextNormalization.title("Deep\u00adLearning"), "deeplearning")
    assertEquals(keys("Hans M\u00fcl\u200bler").head, "R|ler|h")
  }

  test("a name or title made only of format characters is rejected, never accepted as empty") {
    val onlyCf = "\u200d\u2060\u00ad\ufeff"
    assertEquals(name(onlyCf), "")
    assertEquals(name("\u200b\u200b"), "")
    val r = dblpUtf8(article(authors = Seq(onlyCf)))
    assertAccountedFor(r, SourceType.Dblp)
    assertEquals(
      (works(r), validRejects(r).map(_.reasonCode)),
      (Vector.empty, Vector("CONTRACT_VIOLATION"))
    )
    val t = dblpUtf8(article(title = "\u00ad\u200d"))
    assertAccountedFor(t, SourceType.Dblp)
    assertEquals(
      (works(t), validRejects(t).map(_.reasonCode)),
      (Vector.empty, Vector("MISSING_TITLE"))
    )
  }

  test("format characters inside a homonym suffix do not hide it; the raw name keeps them") {
    val raw = "Wei Wang 00\u200d01"
    assertEquals((name(raw), TextNormalization.homonymSuffix(raw)), ("wei wang", Some("0001")))
    val w = validWorks(dblpUtf8(article(authors = Seq(raw)))).head
    assertEquals(esc(w.authors.head.rawName), esc(raw))
    assertEquals(w.authors.head.normalizedName, "wei wang")
  }
}

/** dblp normalization with a configurable excerpt limit and UTF-8 decoding. */
object DblpNormalizerFor {
  def utf8(record: String, maxExcerpt: Int) =
    scholarchain.hadoop.dblp.DblpNormalizer.normalize(
      input(SourceType.Dblp, record, StandardCharsets.UTF_8, maxExcerpt = maxExcerpt),
      Complete,
      dtd,
      settings
    )
}
