package scholarchain.rag.text

import java.text.Normalizer

import scholarchain.core.ids.UnicodeText

/**
 * Unicode policy of every text rag renders, chunks or embeds (`text-normalization-v1`):
 *
 *   1. The input must be well-formed UTF-16 (no unpaired surrogate); otherwise it is refused, never
 *      repaired, because UTF-8 cannot represent it.
 *   2. Unicode Normalization Form C (NFC).
 *   3. Every code point of general category Cc (control), Cf (format, including bidi overrides and
 *      zero-width characters), Zl, Zp, and every whitespace or space separator is replaced by
 *      U+0020. Removing Cf characters keeps hidden directionality or zero-width tricks out of the
 *      embedded text and out of the semantic context shown to a model.
 *   4. Runs of U+0020 collapse to one; leading and trailing spaces are removed.
 *   5. NFC again (step 3 never creates a composable sequence, so this is a no-op kept for safety).
 *
 * The result is idempotent: `normalize(normalize(s)) == normalize(s)`. Literal values (names,
 * titles, venues) are additionally bounded in code points by [[literal]]; a longer value is cut at
 * a code-point boundary and ends with `...` (ASCII), so truncation is deterministic.
 */
object TextNormalization {
  val Version = "text-normalization-v1"
  val Ellipsis = "..."

  private def isBlankLike(cp: Int): Boolean =
    Character.getType(cp) match {
      case Character.CONTROL | Character.FORMAT | Character.LINE_SEPARATOR |
          Character.PARAGRAPH_SEPARATOR | Character.SPACE_SEPARATOR => true
      case _ => Character.isWhitespace(cp)
    }

  /** The normalized text, or why it is refused. */
  def normalize(raw: String): Either[String, String] =
    if (raw == null) Left("text is missing")
    else if (!UnicodeText.isWellFormed(raw))
      Left(s"text has an unpaired surrogate at index ${UnicodeText.firstUnpairedSurrogate(raw)}")
    else {
      val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
      val sb = new java.lang.StringBuilder(nfc.length)
      var pendingSpace = false
      var i = 0
      while (i < nfc.length) {
        val cp = nfc.codePointAt(i)
        if (isBlankLike(cp)) pendingSpace = sb.length > 0
        else {
          if (pendingSpace) { sb.append(' '); () }
          pendingSpace = false
          sb.appendCodePoint(cp)
        }
        i += Character.charCount(cp)
      }
      Right(Normalizer.normalize(sb.toString, Normalizer.Form.NFC))
    }

  def codePointLength(s: String): Int = s.codePointCount(0, s.length)

  /** The first `n` code points of `s` (all of `s` when shorter). */
  def takeCodePoints(s: String, n: Int): String =
    if (n <= 0) ""
    else if (codePointLength(s) <= n) s
    else s.substring(0, s.offsetByCodePoints(0, n))

  /**
   * A normalized literal of at most `maxCodePoints` code points (>= 8). An empty result after
   * normalization is refused: a literal always says something.
   */
  def literal(raw: String, maxCodePoints: Int): Either[String, String] = {
    require(maxCodePoints >= 8, "literal bound must be >= 8 code points")
    normalize(raw).flatMap { n =>
      if (n.isEmpty) Left("literal is empty after normalization")
      else if (codePointLength(n) <= maxCodePoints) Right(n)
      else Right(takeCodePoints(n, maxCodePoints - Ellipsis.length).stripTrailing() + Ellipsis)
    }
  }
}
