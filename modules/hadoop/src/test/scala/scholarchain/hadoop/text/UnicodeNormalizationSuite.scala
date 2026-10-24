package scholarchain.hadoop.text

import scholarchain.core.model.SourceType
import scholarchain.hadoop.features.{BlockMember, BlockingKeys, MatchFeatures}

/**
 * Text normalization policy `text-normalization-v2` and code-point-safe blocking (phase 04 round 3:
 * format characters, spacing combining marks, full-width homonym suffixes, supplementary-plane
 * initials). Sources are ASCII; every other character is a `\\u` escape.
 */
class UnicodeNormalizationSuite extends munit.FunSuite {
  import TextNormalization.name

  /** ASCII rendering for comparisons whose failure message could hold a lone surrogate. */
  private def esc(s: String): String =
    s.flatMap(c => if (c < 128) c.toString else f"\\u${c.toInt}%04x")

  private def member(normalizedName: String, id: String): BlockMember =
    BlockMember(
      "R",
      id,
      SourceType.Dblp,
      "2026-10-03",
      id,
      s"dblp:$id",
      normalizedName,
      None,
      None,
      None,
      Vector.empty,
      Vector.empty,
      "",
      None,
      "",
      None,
      Vector.empty,
      1
    )

  test("the policy version names v2") {
    assertEquals(TextNormalization.PolicyVersion, "text-normalization-v2")
  }

  test("format characters inside a word are removed, not turned into word breaks") {
    // SOFT HYPHEN (the dblp DTD entity &shy;), ZWJ, ZWNJ, WORD JOINER, LRM, and BOM (all Cf).
    val formats = Vector('­', '‍', '‌', '⁠', '‎', '﻿')
    val got = formats.map(c => f"U+${c.toInt}%04X" -> name(s"Hans Mül${c}ler"))
    assertEquals(got.filter(_._2 != "hans muller"), Vector.empty[(String, String)])
    assertEquals(
      BlockingKeys.researcher(name("Hans Mül­ler")),
      Vector("R|muller|h", "R|hans|m")
    )
    assertEquals(TextNormalization.title("Deep­Learning for‍ You"), "deeplearning for you")
  }

  test("ZERO WIDTH SPACE stays a word break (it is an explicit break opportunity)") {
    assertEquals(name("Wei​Wang"), "wei wang")
    assertEquals(TextNormalization.title("Deep​Learning"), "deep learning")
  }

  test("spacing combining marks (Mc) stay in the word; non-spacing marks (Mn) are folded") {
    // Devanagari "Amit Kumar": U+093F and U+093E are Mc (kept); U+0941 is Mn (folded away).
    val amitKumar = "अमित कुमार"
    val n = name(amitKumar)
    assertEquals(esc(n), esc("अमित कमार"))
    assertEquals(n.split(' ').length, 2)
    assertEquals(
      BlockingKeys.researcher(n).map(esc),
      Vector("R|कमार|अ", "R|अमित|क").map(esc)
    )
    assertEquals(esc(TextNormalization.title("अमित")), esc("अमित"))
  }

  test("a full-width homonym suffix is folded first, then stripped like the ASCII one") {
    val fw = "Wei Wang ０００１"
    assertEquals(name(fw), "wei wang")
    assertEquals(name("Wei Wang 0001"), "wei wang")
    assertEquals(TextNormalization.homonymSuffix(fw), Some("0001"))
    assertEquals(TextNormalization.homonymSuffix("Wei Wang 0001"), Some("0001"))
    assertEquals(TextNormalization.homonymSuffix("Wei Wang"), None)
    assertEquals(BlockingKeys.researcher(name(fw)), BlockingKeys.researcher("wei wang"))
    // Four digits alone are a name token, not a suffix.
    assertEquals(name("0001"), "0001")
  }

  test("blocking initials are whole code points, never a lone surrogate") {
    // U+20BB7 and U+20B9F share the high surrogate U+D842.
    val a = name("𠮷 Lee")
    val b = name("𠮟 Lee")
    assertEquals(
      BlockingKeys.researcher(a).map(esc),
      Vector("R|lee|𠮷", "R|𠮷|l").map(esc)
    )
    assert(BlockingKeys.researcher(a).intersect(BlockingKeys.researcher(b)).isEmpty)
    assertEquals(esc(TextNormalization.firstCodePoint("𠮷x")), esc("𠮷"))
    assertEquals(TextNormalization.firstCodePoint(""), "")
    assertEquals(TextNormalization.codePointLength("𠮷"), 1)
  }

  test("firstInitialEqual and firstNameEqual compare code points") {
    val f = MatchFeatures.researcher(
      member(name("𠮷 Lee"), "a/1"),
      member(name("𠮟 Lee"), "a/2")
    )
    assertEquals(f.get("firstInitialEqual"), Some(0.0))
    // A one-code-point given name is an initial, so firstNameEqual is not computed.
    assertEquals(f.get("firstNameEqual"), None)
    val g = MatchFeatures.researcher(
      member(name("𠮷田 Lee"), "a/3"),
      member(name("𠮷田 Lee"), "a/4")
    )
    assertEquals((g.get("firstInitialEqual"), g.get("firstNameEqual")), (Some(1.0), Some(1.0)))
  }
}
