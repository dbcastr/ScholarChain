package scholarchain.hadoop.text

import java.text.Normalizer

/**
 * Text normalization policy `text-normalization-v2` used for normalized titles, author names, venue
 * names, and blocking keys. Pure functions; no locale-dependent behavior.
 *
 *   - Unicode NFKD, then non-spacing marks (category Mn) removed: `Qüellen` -> `Quellen`.
 *   - Format characters (category Cf: soft hyphen U+00AD, ZWJ U+200D, ZWNJ U+200C, word joiner
 *     U+2060, bidi marks and embeddings, BOM) are removed without a trace: they never mark a word
 *     boundary, so `Mül<U+00AD>ler` is `muller`. The one exception is ZERO WIDTH SPACE (U+200B),
 *     which is an explicit word-break opportunity and acts as a separator.
 *   - Spacing combining marks (category Mc, for example Devanagari vowel signs) are part of the
 *     word, like letters; enclosing marks (Me) are separators.
 *   - Lowercase with `Locale.ROOT`.
 *   - Titles and venues: every character that is not a letter, digit, or spacing mark becomes a
 *     space.
 *   - Names: letters, digits, spacing marks, `-`, and `'` are kept; everything else becomes a
 *     space. A trailing dblp homonym suffix (a space and exactly four digits, for example
 *     `Manish Singh 0001`) is removed after NFKD folding, so full-width digits are recognised as a
 *     suffix too; the raw name keeps it.
 *   - Runs of spaces collapse to one; leading and trailing spaces are removed.
 *
 * v1 -> v2: format characters were separators, Mc marks were separators, and the homonym suffix was
 * stripped before folding (test-engineer phase 04 defects 4, 5, and 10).
 */
object TextNormalization {
  val PolicyVersion = "text-normalization-v2"

  private val HomonymSuffix = """^(.*\S)\s+([0-9]{4})$""".r

  private val ZeroWidthSpace = 0x200b

  /** NFKD, drop Mn marks and format characters (except U+200B), lowercase. */
  private def foldMarks(s: String): String = {
    val d = Normalizer.normalize(s, Normalizer.Form.NFKD)
    val sb = new java.lang.StringBuilder(d.length)
    var i = 0
    while (i < d.length) {
      val cp = d.codePointAt(i)
      val t = Character.getType(cp)
      val drop =
        t == Character.NON_SPACING_MARK || (t == Character.FORMAT && cp != ZeroWidthSpace)
      if (!drop) sb.appendCodePoint(cp): Unit
      i += Character.charCount(cp)
    }
    sb.toString.toLowerCase(java.util.Locale.ROOT)
  }

  private def keepOnly(s: String, keep: Int => Boolean): String = {
    val sb = new java.lang.StringBuilder(s.length)
    var i = 0
    var pendingSpace = false
    while (i < s.length) {
      val cp = s.codePointAt(i)
      if (keep(cp)) {
        if (pendingSpace && sb.length > 0) sb.append(' '): Unit
        pendingSpace = false
        sb.appendCodePoint(cp)
      } else pendingSpace = true
      i += Character.charCount(cp)
    }
    sb.toString
  }

  /** Word characters: letters, digits, and spacing combining marks (Mc). */
  private def isAlnum(cp: Int): Boolean =
    Character.isLetterOrDigit(cp) || Character.getType(cp) == Character.COMBINING_SPACING_MARK

  /** Normalized title or venue name; empty when nothing alphanumeric remains. */
  def title(raw: String): String =
    if (raw == null) "" else keepOnly(foldMarks(raw), isAlnum)

  /**
   * The dblp homonym suffix (`0001`) of a raw name, if present, in ASCII digits. The name is NFKD
   * folded first, so a full-width suffix is the same suffix.
   */
  def homonymSuffix(raw: String): Option[String] =
    if (raw == null) None
    else
      foldMarks(raw).trim match {
        case HomonymSuffix(_, suffix) => Some(suffix)
        case _ => None
      }

  /** A folded name without a trailing dblp homonym suffix. */
  private def stripHomonymSuffix(folded: String): String =
    folded.trim match {
      case HomonymSuffix(name, _) => name
      case other => other
    }

  /** Normalized person name; empty when nothing usable remains. */
  def name(raw: String): String =
    keepOnly(
      stripHomonymSuffix(foldMarks(if (raw == null) "" else raw)),
      cp => isAlnum(cp) || cp == '-' || cp == '\''
    ).split(' ')
      .map(t =>
        t.dropWhile(c => c == '-' || c == '\'').reverse.dropWhile(c =>
          c == '-' || c == '\''
        ).reverse
      )
      .filter(_.nonEmpty)
      .mkString(" ")

  /** Tokens of a normalized name (split on spaces and hyphens). */
  def nameTokens(normalizedName: String): Vector[String] =
    normalizedName.split("[ -]").toVector.filter(_.nonEmpty)

  /** The first code point of a token as a string (never a lone surrogate); empty for "". */
  def firstCodePoint(token: String): String =
    if (token.isEmpty) "" else token.substring(0, token.offsetByCodePoints(0, 1))

  /** Length of a token in code points. */
  def codePointLength(token: String): Int = token.codePointCount(0, token.length)

  /** Tokens of a normalized title. */
  def titleTokens(normalizedTitle: String): Vector[String] =
    normalizedTitle.split(' ').toVector.filter(_.nonEmpty)

  /** Short words skipped by title blocking keys (part of blocking policy `blocking-v1`). */
  val TitleStopWords: Set[String] = Set(
    "a",
    "an",
    "and",
    "as",
    "at",
    "by",
    "for",
    "from",
    "in",
    "into",
    "of",
    "on",
    "or",
    "the",
    "to",
    "via",
    "with"
  )
}
