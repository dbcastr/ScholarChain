package scholarchain.er.text

import java.text.Normalizer
import java.util.Locale

/**
 * Text normalization for matching, policy `er-normalization-v1`. Pure, locale-independent
 * functions. Normalization prepares comparison keys only; source records are never rewritten.
 *
 *   - Unicode: NFKD, then nonspacing marks (Mn) and format characters (Cf) removed, then lowercase
 *     with `Locale.ROOT` (`Jürgen` -> `jurgen`, full-width letters folded, soft hyphens dropped).
 *     ZERO WIDTH SPACE (U+200B) is a word break.
 *   - Whitespace: every Unicode whitespace or space-separator run (including NBSP, U+2000..U+200A,
 *     U+3000, tabs, and line breaks) becomes one ASCII space; the result is trimmed.
 *   - Punctuation: in titles and venues every character that is not a letter, digit, or spacing
 *     mark becomes a space.
 *   - Title markup: XML/HTML/MathML tags are removed (their text kept), character references
 *     (`&amp;`, `&#233;`, `&#xE9;`) are decoded, TeX math delimiters `$` and `\(`/`\)` are dropped,
 *     and TeX commands such as `\emph{x}` keep only their argument.
 *   - Names: see [[PersonName.parse]] (initials, name order, particles, dblp homonym suffixes).
 *   - DOI prefixes: see `scholarchain.er.ids.ExactIds.doi`.
 */
object Normalize {
  val PolicyVersion = "er-normalization-v1"

  private val ZeroWidthSpace = 0x200b

  /** NFKD, drop Mn and Cf (U+200B becomes a space), lowercase. */
  def fold(s: String): String =
    if (s == null) ""
    else {
      val d = Normalizer.normalize(s, Normalizer.Form.NFKD)
      val sb = new java.lang.StringBuilder(d.length)
      var i = 0
      while (i < d.length) {
        val cp = d.codePointAt(i)
        val t = Character.getType(cp)
        if (cp == ZeroWidthSpace) sb.append(' '): Unit
        else if (t != Character.NON_SPACING_MARK && t != Character.FORMAT)
          sb.appendCodePoint(cp): Unit
        i += Character.charCount(cp)
      }
      sb.toString.toLowerCase(Locale.ROOT)
    }

  private def isSpace(cp: Int): Boolean =
    Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == ZeroWidthSpace

  /** Collapses every whitespace run to one ASCII space and trims. */
  def whitespace(s: String): String =
    if (s == null) ""
    else {
      val sb = new java.lang.StringBuilder(s.length)
      var pending = false
      var i = 0
      while (i < s.length) {
        val cp = s.codePointAt(i)
        if (isSpace(cp)) pending = true
        else {
          if (pending && sb.length > 0) sb.append(' '): Unit
          pending = false
          sb.appendCodePoint(cp): Unit
        }
        i += Character.charCount(cp)
      }
      sb.toString
    }

  private val Tag = """<[^<>]{0,200}>""".r
  private val NamedEntity = """&(amp|lt|gt|quot|apos|nbsp);""".r
  private val DecEntity = """&#([0-9]{1,7});""".r
  private val HexEntity = """&#[xX]([0-9a-fA-F]{1,6});""".r
  private val TexCommandWithArg = """\\[a-zA-Z]+\s*\{([^{}]*)\}""".r
  private val TexCommand = """\\[a-zA-Z]+""".r

  private def codePointText(cp: Int): String =
    if (cp >= 0 && cp <= Character.MAX_CODE_POINT && !(cp >= 0xd800 && cp <= 0xdfff))
      new String(Character.toChars(cp))
    else " "

  /** Removes title markup and decodes character references; the text content is kept. */
  def stripMarkup(s: String): String =
    if (s == null) ""
    else {
      var t = Tag.replaceAllIn(s, " ")
      t = NamedEntity.replaceAllIn(
        t,
        m =>
          java.util.regex.Matcher.quoteReplacement(m.group(1) match {
            case "amp" => "&"
            case "lt" => "<"
            case "gt" => ">"
            case "quot" => "\""
            case "apos" => "'"
            case _ => " "
          })
      )
      t = DecEntity.replaceAllIn(
        t,
        m => java.util.regex.Matcher.quoteReplacement(codePointText(m.group(1).toInt))
      )
      t = HexEntity.replaceAllIn(
        t,
        m =>
          java.util.regex.Matcher.quoteReplacement(codePointText(Integer.parseInt(m.group(1), 16)))
      )
      // Repeated so nested commands (\textbf{\emph{x}}) unwrap.
      var prev = ""
      var guard = 0
      while (prev != t && guard < 8) {
        prev = t
        t = TexCommandWithArg.replaceAllIn(
          t,
          m => java.util.regex.Matcher.quoteReplacement(m.group(1))
        )
        guard += 1
      }
      t = TexCommand.replaceAllIn(t, " ")
      t.replace("\\(", " ").replace("\\)", " ").replace("$", " ").replace("{", "").replace("}", "")
    }

  private def isWordChar(cp: Int): Boolean =
    Character.isLetterOrDigit(cp) || Character.getType(cp) == Character.COMBINING_SPACING_MARK

  private def keepWords(s: String): String = {
    val sb = new java.lang.StringBuilder(s.length)
    var pending = false
    var i = 0
    while (i < s.length) {
      val cp = s.codePointAt(i)
      if (isWordChar(cp)) {
        if (pending && sb.length > 0) sb.append(' '): Unit
        pending = false
        sb.appendCodePoint(cp): Unit
      } else pending = true
      i += Character.charCount(cp)
    }
    sb.toString
  }

  /** Normalized title or venue: markup removed, folded, punctuation to spaces, collapsed. */
  def title(raw: String): String = keepWords(fold(stripMarkup(raw)))

  /** Tokens of a normalized title. */
  def tokens(normalized: String): Vector[String] =
    if (normalized == null) Vector.empty else normalized.split(' ').toVector.filter(_.nonEmpty)

  /** Title tokens without the stop words. */
  def contentTokens(normalized: String): Vector[String] = tokens(normalized).filterNot(StopWords)

  val StopWords: Set[String] = Set(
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

  /** First code point of a token (never a lone surrogate); empty for "". */
  def firstCodePoint(token: String): String =
    if (token.isEmpty) "" else token.substring(0, token.offsetByCodePoints(0, 1))

  def codePointLength(token: String): Int = token.codePointCount(0, token.length)
}

/**
 * A person name split for matching. `given` and `family` are folded tokens; an initial is a
 * one-code-point given token.
 */
final case class PersonName(
    givenNames: Vector[String],
    family: Vector[String],
    homonymSuffix: Option[String]
) {
  def tokens: Vector[String] = givenNames ++ family
  def normalized: String = tokens.mkString(" ")
  def initials: String = givenNames.map(Normalize.firstCodePoint).mkString
  def familyKey: String = family.mkString(" ")
  def isEmpty: Boolean = tokens.isEmpty
}

object PersonName {
  private val HomonymSuffix = """^(.*\S)\s+([0-9]{4})$""".r
  private val GenerationalSuffixes = Set("jr", "sr", "ii", "iii", "iv")
  private val Particles =
    Set(
      "van",
      "von",
      "der",
      "den",
      "de",
      "del",
      "della",
      "di",
      "da",
      "du",
      "dos",
      "la",
      "le",
      "ten",
      "ter",
      "bin",
      "al"
    )

  /** Splits a raw-name token on dots and hyphens; an all-capital 2-3 letter token is initials. */
  private def splitRawToken(raw: String, givenPosition: Boolean): Vector[String] = {
    val pieces = raw.split("[.\\-]").toVector.filter(_.nonEmpty)
    pieces.flatMap { p =>
      val isInitialsRun = givenPosition && p.length >= 2 && p.length <= 3 &&
        p.forall(c => Character.isUpperCase(c) && Character.isLetter(c))
      if (isInitialsRun) p.map(_.toString).toVector else Vector(p)
    }
  }

  private def foldTokens(rawTokens: Vector[String]): Vector[String] =
    rawTokens.flatMap(t => Normalize.tokens(Normalize.fold(t).filter(c => c != '\'')))
      .flatMap(t => Normalize.tokens(t.map(c => if (Character.isLetterOrDigit(c)) c else ' ')))

  /**
   * Parses a raw name.
   *   - A trailing dblp homonym suffix (space and four digits) is split off after folding.
   *   - `Family, Given` (a comma) is name-order inverted; otherwise the last token is the family
   *     name and nobiliary particles directly before it (`van der`, `de`, ...) join it.
   *   - Generational suffixes (`Jr.`, `III`) are dropped.
   *   - Given names split on dots and hyphens (`J.-P.` -> `j p`, `Jean-Pierre` -> `jean pierre`);
   *     an all-capital two- or three-letter given token is a run of initials (`JP` -> `j p`).
   */
  def parse(raw: String): PersonName = {
    val cleaned = Normalize.whitespace(Normalize.stripMarkup(if (raw == null) "" else raw))
    val (body, suffix) = Normalize.fold(cleaned).trim match {
      case HomonymSuffix(_, s) =>
        (
          cleaned.trim.replaceAll("""\s*\S+$""", ""),
          Some(s.map(c => Character.digit(c, 10)).mkString)
        )
      case _ => (cleaned, None)
    }
    def dropGenerational(ts: Vector[String]): Vector[String] =
      ts.filterNot(t => GenerationalSuffixes.contains(Normalize.fold(t).replace(".", "")))
    val comma = body.indexOf(',')
    if (comma >= 0) {
      val familyRaw = dropGenerational(Normalize.tokens(body.substring(0, comma)))
      val rest = body.substring(comma + 1).split(",").toVector.flatMap(Normalize.tokens)
      val givenRaw = dropGenerational(rest)
      PersonName(
        foldTokens(givenRaw.flatMap(splitRawToken(_, givenPosition = true))),
        foldTokens(familyRaw),
        suffix
      )
    } else {
      val raw = dropGenerational(Normalize.tokens(body))
      if (raw.isEmpty) PersonName(Vector.empty, Vector.empty, suffix)
      else {
        val init = raw.init
        val particleStart = {
          var i = init.size
          while (i > 0 && Particles.contains(Normalize.fold(init(i - 1)))) i -= 1
          // Keep at least one given token when the name starts with a particle-like word.
          if (i == 0 && init.nonEmpty) 1 else i
        }
        val givenRaw = init.take(particleStart)
        val familyRaw = init.drop(particleStart) :+ raw.last
        PersonName(
          foldTokens(givenRaw.flatMap(splitRawToken(_, givenPosition = true))),
          foldTokens(familyRaw),
          suffix
        )
      }
    }
  }

  /**
   * Given-name compatibility: aligned given tokens are compatible when equal or when one is an
   * initial equal to the other's first code point; a missing middle name is compatible. Returns
   * `None` when either side has no given name (unknown).
   */
  def givenCompatible(x: PersonName, y: PersonName): Option[Boolean] =
    if (x.givenNames.isEmpty || y.givenNames.isEmpty) None
    else Some(x.givenNames.zip(y.givenNames).forall { case (p, q) => tokenCompatible(p, q) })

  def tokenCompatible(p: String, q: String): Boolean =
    p == q ||
      (Normalize.codePointLength(p) == 1 && Normalize.firstCodePoint(q) == p) ||
      (Normalize.codePointLength(q) == 1 && Normalize.firstCodePoint(p) == q)

  /** Both first given names are full (longer than an initial) and different. */
  def fullGivenConflict(x: PersonName, y: PersonName): Boolean =
    (x.givenNames.headOption, y.givenNames.headOption) match {
      case (Some(p), Some(q)) =>
        Normalize.codePointLength(p) > 1 && Normalize.codePointLength(q) > 1 && p != q
      case _ => false
    }

  /**
   * Weak compatibility used by identity rules: same family name and compatible given names, or the
   * same token multiset in another order (`Quor Bexa` / `Bexa Quor`).
   */
  def compatible(x: PersonName, y: PersonName): Boolean =
    !x.isEmpty && !y.isEmpty && (
      (x.familyKey == y.familyKey && givenCompatible(x, y).getOrElse(true)) ||
        sameTokensReordered(x, y)
    )

  def sameTokensReordered(x: PersonName, y: PersonName): Boolean =
    x.tokens.size >= 2 && x.tokens.sorted == y.tokens.sorted && x.tokens != y.tokens
}

/**
 * Name-variant compatibility, rule `er-name-compat-v1`. It guards identifier-based merges (an equal
 * ORCID, for example) against misattributed identifiers: two names that no variant rule explains
 * are "incompatible", and an identifier that joins them is treated as contested.
 *
 * Both names are first parsed by [[PersonName.parse]] (normalization `er-normalization-v1`), so
 * case, diacritics (`Hälvorsk` = `Halvorsk`), punctuation, the `Family, Given` order, generational
 * suffixes, and the dblp homonym suffix are already removed. Two parsed names are compatible when
 * any of these holds:
 *   - V0 `NO_NAME`: either name is empty (no name evidence either way);
 *   - V1 `SAME_TOKENS`: the same token multiset in any order (`Quor Bexa` / `Bexa Quor`,
 *     `Ana Rubio Sanz` / `Ana Rubio-Sanz`);
 *   - V2 `FAMILY_AND_GIVEN`: the family names agree (equal, or one name's family tokens are a
 *     subset of the other's, as with compound or hyphenated family names) and the given names
 *     agree: either side has no given name, or the shorter given-name list aligns, in order, with a
 *     subsequence of the longer one where each aligned pair is equal or an initial of the other
 *     (`R.` / `Rune`, `Rune K.` / `Rune`, `J. Peter` / `Peter`);
 *   - V3 `SWAPPED_ORDER`: V2 holds after reading one name in the other order (family name first),
 *     as for `Bexa Q.` / `Quor Bexa`, where a family-first name also carries an initial.
 * Anything else is incompatible, deliberately conservatively: different family names (including a
 * family-name change), different full given names (`Wen` / `Wei`, nicknames such as `Bob` /
 * `Robert`), and transliteration variants are incompatible under v1. Relaxing any of these is a new
 * rule version, decided by the human architect from the gold set.
 */
object NameVariants {
  val Version = "er-name-compat-v1"

  def compatible(x: PersonName, y: PersonName): Boolean =
    x.isEmpty || y.isEmpty || x.tokens.sorted == y.tokens.sorted || parts(x, y) ||
      swapped(y).exists(parts(x, _)) || swapped(x).exists(parts(_, y))

  private def parts(x: PersonName, y: PersonName): Boolean =
    familyCompatible(x, y) && givenCompatible(x.givenNames, y.givenNames)

  /** The name read family-first: its given names become the family name and vice versa. */
  private def swapped(n: PersonName): Option[PersonName] =
    if (n.givenNames.isEmpty || n.family.isEmpty) None
    else Some(PersonName(n.family, n.givenNames, n.homonymSuffix))

  private def familyCompatible(x: PersonName, y: PersonName): Boolean =
    x.family.nonEmpty && y.family.nonEmpty && {
      val (fx, fy) = (x.family.toSet, y.family.toSet)
      fx.subsetOf(fy) || fy.subsetOf(fx)
    }

  private def givenCompatible(gx: Vector[String], gy: Vector[String]): Boolean =
    if (gx.isEmpty || gy.isEmpty) true
    else {
      val (short, long) = if (gx.size <= gy.size) (gx, gy) else (gy, gx)
      // In-order alignment: the shorter list must match a subsequence of the longer one under
      // token compatibility (dynamic programming over the two short lists).
      val ok = Array.fill(short.size + 1, long.size + 1)(false)
      for (j <- 0 to long.size) ok(0)(j) = true
      for (i <- 1 to short.size; j <- 1 to long.size)
        ok(i)(j) = ok(i)(j - 1) ||
          (ok(i - 1)(j - 1) && PersonName.tokenCompatible(short(i - 1), long(j - 1)))
      ok(short.size)(long.size)
    }
}
