package scholarchain.adversarial.hadoop

import java.nio.charset.{Charset, StandardCharsets}

import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  AuthorMention,
  CitationLink,
  RejectRecord,
  ResearcherProfileEvidence,
  SourceType,
  WorkRecord
}
import scholarchain.hadoop.dblp.{DblpNormalizer, DblpSettings, DtdEntities}
import scholarchain.hadoop.sources.{Emission, NormalizeResult, SourceInput}

/**
 * Shared fixtures for the cross-module adversarial tests of the Hadoop stage (owner:
 * test-engineer). Everything here drives the real `modules/hadoop` code paths; nothing is
 * re-implemented.
 */
object Adv {
  val RunId: String = "run-" + "c" * 64
  val Snapshot = "2026-10-03"
  val MaxExcerpt = 2000

  /** Status strings of DblpRawRecord (the class itself extends a Hadoop Writable). */
  val Complete = "COMPLETE"
  val Truncated = "TRUNCATED"
  val Oversize = "OVERSIZE"

  /** The HTML 4 ISO 8859-1 entity names for U+00A0..U+00FF, in code-point order. */
  val Latin1Names: Vector[String] = Vector(
    "nbsp",
    "iexcl",
    "cent",
    "pound",
    "curren",
    "yen",
    "brvbar",
    "sect",
    "uml",
    "copy",
    "ordf",
    "laquo",
    "not",
    "shy",
    "reg",
    "macr",
    "deg",
    "plusmn",
    "sup2",
    "sup3",
    "acute",
    "micro",
    "para",
    "middot",
    "cedil",
    "sup1",
    "ordm",
    "raquo",
    "frac14",
    "frac12",
    "frac34",
    "iquest",
    "Agrave",
    "Aacute",
    "Acirc",
    "Atilde",
    "Auml",
    "Aring",
    "AElig",
    "Ccedil",
    "Egrave",
    "Eacute",
    "Ecirc",
    "Euml",
    "Igrave",
    "Iacute",
    "Icirc",
    "Iuml",
    "ETH",
    "Ntilde",
    "Ograve",
    "Oacute",
    "Ocirc",
    "Otilde",
    "Ouml",
    "times",
    "Oslash",
    "Ugrave",
    "Uacute",
    "Ucirc",
    "Uuml",
    "Yacute",
    "THORN",
    "szlig",
    "agrave",
    "aacute",
    "acirc",
    "atilde",
    "auml",
    "aring",
    "aelig",
    "ccedil",
    "egrave",
    "eacute",
    "ecirc",
    "euml",
    "igrave",
    "iacute",
    "icirc",
    "iuml",
    "eth",
    "ntilde",
    "ograve",
    "oacute",
    "ocirc",
    "otilde",
    "ouml",
    "divide",
    "oslash",
    "ugrave",
    "uacute",
    "ucirc",
    "uuml",
    "yacute",
    "thorn",
    "yuml"
  )
  require(Latin1Names.size == 96, "Latin-1 entity table must cover U+00A0..U+00FF")

  /** A DTD in dblp syntax: the Latin-1 entities, a parameter entity, and dblp-style comments. */
  val DtdText: String =
    (Vector("""<!ENTITY % field "author|editor|title">""") ++
      Latin1Names.zipWithIndex.map { case (n, i) =>
        s"""<!ENTITY $n "&#${160 + i};"> <!-- U+${(160 + i).toHexString.toUpperCase} -->"""
      }).mkString("\n")

  lazy val dtd: DtdEntities =
    DtdEntities.parse(DtdText).fold(e => throw new AssertionError(e), identity)

  val settings: DblpSettings =
    DblpSettings(Set("article", "inproceedings", "incollection"), 1936, 2026, "venue-name-v1")

  def input(
      source: SourceType,
      raw: String,
      charset: Charset = StandardCharsets.UTF_8,
      locator: String = "byte:0",
      maxExcerpt: Int = MaxExcerpt
  ): SourceInput = {
    val bytes = raw.getBytes(charset)
    SourceInput(source, Snapshot, RunId, "adversarial/input", locator, raw, bytes, maxExcerpt)
  }

  /** Normalizes one dblp record (decoded as the dblp files declare: ISO-8859-1 by default). */
  def dblp(
      record: String,
      status: String = Complete,
      charset: Charset = StandardCharsets.ISO_8859_1
  ): NormalizeResult =
    DblpNormalizer.normalize(input(SourceType.Dblp, record, charset), status, dtd, settings)

  /** A dblp article with the given parts; `extra` is inserted verbatim before `</article>`. */
  def article(
      key: String = "journals/adv/A1",
      authors: Seq[String] = Seq("Ann Lee"),
      title: String = "A Title.",
      year: String = "2020",
      extra: String = ""
  ): String =
    s"""<article key="$key" mdate="2026-01-01">""" +
      authors.map(a => s"<author>$a</author>").mkString +
      s"<title>$title</title><year>$year</year><journal>J. Adv.</journal>$extra</article>"

  def works(r: NormalizeResult): Vector[WorkRecord] =
    r.emissions.collect { case Emission.Work(w) => w }

  def profiles(r: NormalizeResult): Vector[ResearcherProfileEvidence] =
    r.emissions.collect { case Emission.Profile(p) => p }

  def citations(r: NormalizeResult): Vector[CitationLink] =
    r.emissions.collect { case Emission.Citation(c) => c }

  def rejects(r: NormalizeResult): Vector[RejectRecord] =
    r.emissions.collect { case Emission.Reject(x) => x }

  def mentions(r: NormalizeResult): Vector[AuthorMention] = works(r).flatMap(_.authors)

  /** Counter increments of a result as name -> count. */
  def counts(r: NormalizeResult): Map[String, Int] =
    r.counters.groupBy(identity).map { case (k, v) => k -> v.size }

  /**
   * Every reject must be a valid core RejectRecord: it encodes through the core validator and
   * decodes back to an equal value. Returns the rejects.
   */
  def validRejects(r: NormalizeResult): Vector[RejectRecord] = {
    val rs = rejects(r)
    rs.foreach { x =>
      val json = CoreJson
        .encode(x)
        .fold(
          e => throw new AssertionError(esc(s"reject is not a valid RejectRecord: $e\n$x")),
          identity
        )
      val back = CoreJson
        .decode[RejectRecord](json)
        .fold(e => throw new AssertionError(esc(s"reject does not decode: $e\n$json")), identity)
      if (back != x) throw new AssertionError(esc(s"reject does not round-trip:\n$x\n$back"))
    }
    rs
  }

  /** Every work emitted must be a valid core WorkRecord (encode validates). */
  def validWorks(r: NormalizeResult): Vector[WorkRecord] = {
    val ws = works(r)
    ws.foreach(w =>
      CoreJson.encode(w).fold(e => throw new AssertionError(esc(s"invalid work: $e\n$w")), identity)
    )
    ws
  }

  /**
   * No silent drop: a normalizer result either accepts the record (`<src>.ACCEPTED` and at least
   * one non-reject emission) or rejects it (`<src>.REJECTED` and a whole-record reject with
   * recordRetained = false). Exactly one of the two holds.
   *
   * Folding (policy `reject-folding-v1`, every normalizer): a wholly rejected record has exactly
   * one reject, no "record retained" reject, no other emission, and exactly two counter increments
   * (REJECTED and its reason counter); its value violations live inside that reject.
   */
  def assertAccountedFor(r: NormalizeResult, source: SourceType): Unit = {
    val c = counts(r)
    val accepted = c.getOrElse(s"${source.wire}.ACCEPTED", 0)
    val rejected = c.getOrElse(s"${source.wire}.REJECTED", 0)
    val wholeRejects = rejects(r).count(!_.recordRetained)
    val kept = r.emissions.count {
      case Emission.Reject(_) => false
      case _ => true
    }
    val retainedRejects = rejects(r).count(_.recordRetained)
    val ok =
      (accepted == 1 && rejected == 0 && wholeRejects == 0 && kept >= 1) ||
        (accepted == 0 && rejected == 1 && wholeRejects == 1 && retainedRejects == 0 &&
          kept == 0 && r.counters.size == 2)
    if (!ok)
      throw new AssertionError(
        s"record not accounted for: ACCEPTED=$accepted REJECTED=$rejected " +
          s"wholeRejects=$wholeRejects retainedRejects=$retainedRejects kept=$kept " +
          s"counters=${r.counters}"
      )
  }

  def hasUnpairedSurrogate(s: String): Boolean = {
    var i = 0
    var bad = false
    while (!bad && i < s.length) {
      val c = s.charAt(i)
      if (Character.isHighSurrogate(c)) {
        if (i + 1 < s.length && Character.isLowSurrogate(s.charAt(i + 1))) i += 2
        else bad = true
      } else if (Character.isLowSurrogate(c)) bad = true
      else i += 1
    }
    bad
  }

  /** ASCII-only rendering (\\uXXXX for every other UTF-16 unit) for failure messages. */
  def esc(s: String): String =
    s.flatMap(c => if (c < 128 && !Character.isISOControl(c)) c.toString else f"\\u${c.toInt}%04x")
}
