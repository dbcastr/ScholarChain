package scholarchain.core.ids

import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, CodingErrorAction, StandardCharsets}

/**
 * Normalization and validation of external identifiers, mirroring
 * `datasets/schemas/identifiers.yaml` (schema_version identifiers-v2, owner dataset-engineer).
 *
 * Every function returns `None` for invalid input. Nothing is repaired: a value that does not match
 * the published grammar is rejected, never guessed.
 */
object Doi {

  /**
   * HTTP(S) resolver forms. A DOI inside a URL is percent-encoded (DOI Handbook encoding rules for
   * DOI names in URLs, RFC 3986: a literal `%` in a DOI name is written `%25` in a URL), so only
   * these forms are decoded.
   */
  private val UrlPrefixes = Vector(
    "https://doi.org/",
    "http://doi.org/",
    "https://dx.doi.org/",
    "http://dx.doi.org/"
  )

  /** The `doi:` display form. It carries the DOI name verbatim and is never percent-decoded. */
  private val DisplayPrefix = "doi:"
  private val Grammar = """10(\.[0-9]+)+/.+""".r

  /**
   * Canonical DOI, byte-precisely:
   *   1. Reject input containing an unpaired UTF-16 surrogate (not a Unicode string). Trim leading
   *      and trailing characters <= U+0020 (`String.trim`).
   *   2. If the result starts (folding ASCII `A`-`Z` only) with `https://doi.org/`,
   *      `http://doi.org/`, `https://dx.doi.org/`, or `http://dx.doi.org/`, strip that prefix and
   *      percent-decode the rest as UTF-8 exactly once (every `%` must start `%XX` with two ASCII
   *      hex digits, and the decoded bytes must be valid UTF-8; otherwise reject).
   *   3. Otherwise, if it starts (folding ASCII `A`-`Z` only) with `doi:`, strip that prefix and do
   *      not decode. Otherwise (a bare DOI) do not decode. A literal `%` in a bare or `doi:` DOI is
   *      part of the DOI name.
   *   4. Require `10(.[0-9]+)+/` followed by a non-empty suffix with no whitespace, ISO control, or
   *      Unicode space-separator character.
   *   5. Lowercase ASCII `A`-`Z` only.
   * The output is a bare DOI, which normalizes to itself: `normalize(normalize(x)) == normalize(x)`
   * for every accepted `x`, so `isCanonical(normalize(x).get)` always holds.
   */
  def normalize(raw: String): Option[String] =
    if (raw == null || hasUnpairedSurrogate(raw)) None
    else {
      val trimmed = raw.trim
      val name = UrlPrefixes.find(p => startsWithAsciiIgnoreCase(trimmed, p)) match {
        case Some(p) => percentDecode(trimmed.substring(p.length))
        case None =>
          if (startsWithAsciiIgnoreCase(trimmed, DisplayPrefix))
            Some(trimmed.substring(DisplayPrefix.length))
          else Some(trimmed)
      }
      name.filter(isValidCanonicalShape).map(foldAsciiCase)
    }

  /** True when `s` is already a canonical (bare) DOI: normalizing it is the identity. */
  def isCanonical(s: String): Boolean = normalize(s).contains(s)

  private def isValidCanonicalShape(s: String): Boolean =
    Grammar.pattern.matcher(s).matches() && !s.exists(c => IdText.isForbiddenChar(c))

  private def hasUnpairedSurrogate(s: String): Boolean = !UnicodeText.isWellFormed(s)

  private def foldAsciiChar(c: Char): Char = if (c >= 'A' && c <= 'Z') (c + 32).toChar else c

  private def foldAsciiCase(s: String): String = s.map(foldAsciiChar)

  /**
   * Prefix test folding ASCII `A`-`Z` only. Unicode case folding is deliberately not used: it would
   * match, for example, U+212A KELVIN SIGN against `k` or U+017F LONG S against `s`.
   */
  private def startsWithAsciiIgnoreCase(s: String, lowerPrefix: String): Boolean =
    s.length >= lowerPrefix.length &&
      (0 until lowerPrefix.length).forall(i => foldAsciiChar(s.charAt(i)) == lowerPrefix.charAt(i))

  private def hexValue(c: Char): Int =
    if (c >= '0' && c <= '9') c - '0'
    else if (c >= 'a' && c <= 'f') c - 'a' + 10
    else if (c >= 'A' && c <= 'F') c - 'A' + 10
    else -1

  private def percentDecode(s: String): Option[String] =
    if (s.indexOf('%') < 0) Some(s)
    else {
      val out = new java.io.ByteArrayOutputStream()
      var i = 0
      var ok = true
      while (ok && i < s.length) {
        val c = s.charAt(i)
        if (c == '%') {
          if (i + 2 < s.length) {
            val hi = hexValue(s.charAt(i + 1))
            val lo = hexValue(s.charAt(i + 2))
            if (hi < 0 || lo < 0) ok = false
            else out.write((hi << 4) | lo)
            i += 3
          } else ok = false
        } else {
          val next = s.indexOf('%', i)
          val end = if (next < 0) s.length else next
          out.write(s.substring(i, end).getBytes(StandardCharsets.UTF_8))
          i = end
        }
      }
      if (!ok) None
      else {
        val decoder = StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
        try Some(decoder.decode(ByteBuffer.wrap(out.toByteArray)).toString)
        catch { case _: CharacterCodingException => None }
      }
    }
}

object Orcid {
  private val Grammar = """([0-9]{4}-){3}[0-9]{3}[0-9X]""".r
  private val UriPrefixes = Vector("https://orcid.org/", "http://orcid.org/")

  /** ISO/IEC 7064 MOD 11-2 check character over 15 ASCII digits. */
  def checkCharacter(base15: String): Char = {
    var total = 0
    base15.foreach(ch => total = (total + (ch - '0')) * 2)
    val result = (12 - total % 11) % 11
    if (result == 10) 'X' else ('0' + result).toChar
  }

  /**
   * Canonical ORCID iD: trim; strip `https://orcid.org/` or `http://orcid.org/`; require the
   * 16-character grammar with uppercase X; require a valid MOD 11-2 check character.
   */
  def normalize(raw: String): Option[String] =
    if (raw == null) None
    else {
      val trimmed = raw.trim
      val bare = UriPrefixes.find(p => trimmed.startsWith(p)) match {
        case Some(p) => trimmed.substring(p.length)
        case None => trimmed
      }
      if (!Grammar.pattern.matcher(bare).matches()) None
      else {
        val digits = bare.replace("-", "")
        if (checkCharacter(digits.substring(0, 15)) == digits.charAt(15)) Some(bare) else None
      }
    }

  def isCanonical(s: String): Boolean = normalize(s).contains(s)
}

/** OpenAlex entity kinds and their ID letters. */
sealed abstract class OpenAlexEntity(val letter: Char)
object OpenAlexEntity {
  case object Work extends OpenAlexEntity('W')
  case object Author extends OpenAlexEntity('A')
  case object Source extends OpenAlexEntity('S')
  case object Institution extends OpenAlexEntity('I')
  case object Topic extends OpenAlexEntity('T')
  case object Keyword extends OpenAlexEntity('K')
  case object Publisher extends OpenAlexEntity('P')
  case object Funder extends OpenAlexEntity('F')
  case object Award extends OpenAlexEntity('G')

  val all: Vector[OpenAlexEntity] =
    Vector(Work, Author, Source, Institution, Topic, Keyword, Publisher, Funder, Award)

  def fromLetter(c: Char): Option[OpenAlexEntity] = all.find(_.letter == c)
}

object OpenAlexId {
  private val Grammar = """(?i)(https://openalex\.org/)?([WAISTKPFG])([0-9]+)""".r
  private val CanonicalGrammar = """[WAISTKPFG][0-9]+""".r

  /**
   * Canonical OpenAlex ID: trim; accept the bare or `https://openalex.org/` form
   * case-insensitively; return the uppercase entity letter plus digits.
   */
  def normalize(raw: String): Option[String] =
    if (raw == null) None
    else {
      val m = Grammar.pattern.matcher(raw.trim)
      if (!m.matches()) None
      else Some(m.group(2).toUpperCase(java.util.Locale.ROOT) + m.group(3))
    }

  /** Canonical ID restricted to one entity kind. */
  def normalize(raw: String, kind: OpenAlexEntity): Option[String] =
    normalize(raw).filter(_.charAt(0) == kind.letter)

  def isCanonical(s: String): Boolean =
    s != null && CanonicalGrammar.pattern.matcher(s).matches()

  def kindOf(canonical: String): Option[OpenAlexEntity] =
    if (isCanonical(canonical)) OpenAlexEntity.fromLetter(canonical.charAt(0)) else None
}

/** dblp record keys: opaque, case-sensitive, verbatim (basis: observed). */
object DblpKey {
  private val Grammar = """[^\s/"]+(/[^\s/"]+)+""".r

  def isValid(s: String): Boolean =
    s != null && Grammar.pattern.matcher(s).matches() && !s.exists(c => IdText.isForbiddenChar(c))
}

/** OpenCitations Meta identifiers, verbatim (basis: observed). */
object Omid {
  private val Grammar = """omid:(br|ra)/[0-9]+""".r

  def isValid(s: String): Boolean = s != null && Grammar.pattern.matcher(s).matches()

  def isBibliographicResource(s: String): Boolean = isValid(s) && s.startsWith("omid:br/")
}

/**
 * ROR IDs as carried by OpenAlex (`https://ror.org/<id>`). Only the observed shape is checked; the
 * ROR checksum is UNVERIFIED in identifiers-v2 and is deliberately not validated.
 */
object Ror {
  private val Grammar = """(?i)https://ror\.org/([0-9a-z]+)""".r
  private val BareGrammar = """[0-9a-z]+""".r

  /** The lowercase bare ROR suffix, from the URL form. */
  def normalize(raw: String): Option[String] =
    if (raw == null) None
    else {
      val m = Grammar.pattern.matcher(raw.trim)
      if (m.matches()) Some(m.group(1).toLowerCase(java.util.Locale.ROOT)) else None
    }

  def isCanonicalBare(s: String): Boolean = s != null && BareGrammar.pattern.matcher(s).matches()
}

/** Character rules shared by identifier validators. */
object IdText {

  /** Whitespace, ISO control, and Unicode space separators are never allowed inside an ID. */
  def isForbiddenChar(c: Char): Boolean =
    Character.isWhitespace(c) || Character.isISOControl(c) || Character.isSpaceChar(c)
}

/**
 * Source-specific work identifiers kept on `WorkRecord.externalIds` (work-v2) so that no source
 * identifier is lost. Identifiers with a dedicated WorkRecord field (DOI, dblp key, OpenAlex work
 * ID, OMID) are reserved here and must use that field instead.
 *
 * `idType` grammar: `[a-z][a-z0-9]*` (lowercase ASCII letters and digits, starting with a letter).
 * Known types are validated and normalized; any other type must carry a value that is a non-empty
 * token without whitespace, ISO control, or Unicode space-separator characters.
 *   - `pmid`: PubMed ID, `[1-9][0-9]{0,9}`. Accepts `https://pubmed.ncbi.nlm.nih.gov/<id>` (also
 *     http, with an optional trailing `/`) and `pmid:<id>`.
 *   - `pmcid`: PubMed Central ID, `PMC[1-9][0-9]{0,9}`. Accepts
 *     `https://www.ncbi.nlm.nih.gov/pmc/articles/<id>` (also http, optional trailing `/`); the
 *     `PMC` prefix is case-folded to upper case.
 *   - `mag`: Microsoft Academic Graph ID, `[1-9][0-9]{0,19}`.
 * Nothing is repaired beyond these documented prefix and case rules.
 */
object WorkExternalId {
  val Pmid = "pmid"
  val Pmcid = "pmcid"
  val Mag = "mag"

  /** Types that have a dedicated WorkRecord field and are therefore not allowed here. */
  val ReservedTypes: Set[String] = Set("doi", "dblp", "openalex", "omid")

  private val TypeGrammar = """[a-z][a-z0-9]*""".r
  private val PmidGrammar = """[1-9][0-9]{0,9}""".r
  private val PmcidGrammar = """PMC[1-9][0-9]{0,9}""".r
  private val MagGrammar = """[1-9][0-9]{0,19}""".r
  private val PubMedUrl = """(?i)https?://pubmed\.ncbi\.nlm\.nih\.gov/([^/]+)/?""".r
  private val PmcUrl = """(?i)https?://www\.ncbi\.nlm\.nih\.gov/pmc/articles/([^/]+)/?""".r

  def isValidType(idType: String): Boolean =
    idType != null && TypeGrammar.pattern.matcher(idType).matches() &&
      !ReservedTypes.contains(idType)

  /** True when `value` is the canonical form for `idType`. */
  def isValid(idType: String, value: String): Boolean =
    isValidType(idType) && value != null &&
      (idType match {
        case Pmid => PmidGrammar.pattern.matcher(value).matches()
        case Pmcid => PmcidGrammar.pattern.matcher(value).matches()
        case Mag => MagGrammar.pattern.matcher(value).matches()
        case _ => value.nonEmpty && !value.exists(c => IdText.isForbiddenChar(c))
      })

  /** Canonical value for `idType`, or `None` when the type is reserved or the value is invalid. */
  def normalize(idType: String, raw: String): Option[String] =
    if (raw == null || !isValidType(idType)) None
    else {
      val t = raw.trim
      val candidate = idType match {
        case Pmid =>
          val m = PubMedUrl.pattern.matcher(t)
          if (m.matches()) m.group(1)
          else if (t.regionMatches(true, 0, "pmid:", 0, 5)) t.substring(5)
          else t
        case Pmcid =>
          val m = PmcUrl.pattern.matcher(t)
          val bare = if (m.matches()) m.group(1) else t
          if (bare.regionMatches(true, 0, "PMC", 0, 3)) "PMC" + bare.substring(3) else bare
        case _ => t
      }
      Some(candidate).filter(isValid(idType, _))
    }
}
