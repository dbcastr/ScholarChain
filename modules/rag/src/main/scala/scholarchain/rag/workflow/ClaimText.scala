package scholarchain.rag.workflow

import java.util.regex.Pattern

import scholarchain.core.ids.{
  CoauthorEdgeId, EvidenceBundleId, EvidenceId, MetricRecordId, ResearcherId, RunId, VersionLabel,
  WorkId
}
import scholarchain.core.model.{CollaborationMetric, TimeWindow}

/**
 * The text analysis of claim texts (`claim-text-v1`), used by the claim verifier. It only reads
 * text; nothing here becomes query text.
 *
 *   - Identifier tokens (whitespace-separated, with surrounding punctuation trimmed) that are
 *     researcher, work, evidence, edge, metric-record, run, bundle IDs or version labels, or any
 *     string of `knownIds`, are set aside before numbers are read, so the digits inside an ID are
 *     never read as a stated number. They are returned separately: researcher and work IDs are
 *     checked against the claim's evidence.
 *   - Numbers: every maximal run of Unicode decimal digits (`Character.isDigit`, any script, so
 *     full-width and Arabic-Indic digits count), with a decimal part after `.` or `,` and `,`
 *     followed by exactly three digits read as a thousands separator. Ranges joined by a hyphen,
 *     dash or slash ("2020-2026", "2020/2026") give both numbers. A number directly next to a
 *     letter (a unit or multiplier such as "12k", "3x", or a prefix such as "x3"), other than an
 *     ordinal suffix (st, nd, rd, th), or followed by `%`, is `qualified` and can never be backed
 *     by an exact value. Number words are numbers: "zero" (0), "one", "once", "a single" (1),
 *     "two", "twice" (2), "three", "thrice" (3), "four" to "nineteen", the tens words "twenty" to
 *     "ninety", and a tens word joined to a unit word by a hyphen or spaces ("thirty-one", "forty
 *     two") as one number; magnitude words (dozens, hundreds, thousands, millions, billions) are
 *     qualified. Ordinal words ("first" to "twentieth", and compounds such as "twenty-first") are
 *     numbers only in a rank context.
 *   - Number-word exclusions ([[NumberWordExclusions]]), fixed phrases in which the word is not a
 *     count: "one of", "one another", "one or more", "one by one", "no one", "any one", "each one",
 *     "every one", "the one", "this one", "that one", "which one", "on one", "at one"; "the two",
 *     "these two", "those two"; "on a single", "in a single".
 *   - Number roles ([[NumberRole]]), so that each number is bound to what it states:
 *     - WINDOW: a bound of a stated year range; checked only by the window rule;
 *     - RANK: a number with an ordinal suffix ("2nd"), after a rank word ("ranks 2", "ranked #2",
 *       "position 2"), after "number" or "no." ("number one", "no. 1"), or an ordinal word in a
 *       rank context ("ranks first", "first place"); a digit ordinal is parsed with bounds and one
 *       that does not fit an Int is a rank that cannot be checked ([[ordinalNumber]]);
 *     - YEAR: a four-digit number 1000..2999 after a year preposition ("in", "since", "during",
 *       "until", "till", "through", "from", "before", "after", "year", "years"), or alone in
 *       parentheses ("(2019)"), unless a count word follows it ("in 2015 papers") or a change verb
 *       precedes the preposition ("up from 2015"); its preposition is kept as [[Found.cue]], so the
 *       verifier can check the single-year forms against the assertion window;
 *     - COUNT: every other number, a range followed by a count word included ("2015-2026 distinct
 *       coauthors"), so a year can never back a count.
 *   - Windows: year ranges ("2020-2026", "2020–2026", "2020/2026", "2020 to 2026", "between 2020
 *     and 2026", "from 2020 to 2026").
 *   - Implied ranks ([[impliedRanks]]): superlative and ranking wording ("the most", "highest",
 *     "top", "leading", "more ... than anyone", "number one") implies rank 1; ordinal standings
 *     ("is second", "second by", "second-most", "3rd-largest", "runner-up") imply their rank; the
 *     bottom of a ranking ("fewest", "lowest", "last"), a range ("the top 3") and any other
 *     comparison ("more ... than Bruno", "outranks") imply a rank that cannot be checked. Such
 *     wording is the RANK measure.
 *   - Person-name spans: runs of two to four capitalized words (an upper-case letter first;
 *     all-caps words count), with name particles allowed between them, outside quoted text, after
 *     dropping leading function words; spans that contain an institution word are not person names.
 *   - Surname-like words ([[surnameTokens]]): single capitalized words that are no common word and
 *     sit inside a sentence, or start one as a possessive or before a person predicate ("Zhang
 *     works on ..."); the verifier requires each to be a covered researcher's name word or a known
 *     term.
 *   - Measure families: the measures the text talks about, from fixed phrase rules applied from the
 *     most specific to the most generic (each match is consumed), for example "joint publications"
 *     (a coauthor edge), "published"/"papers" (publications), "distinct coauthors" (breadth),
 *     "largest team" (maximum team size), "hops" (a path), "ranks" and implied ranks (a rank).
 */
object ClaimText {
  val Version = "claim-text-v1"

  /** What a stated number states (see the object description). */
  object NumberRole {
    val Count = "COUNT"
    val Rank = "RANK"
    val Year = "YEAR"
    val WindowBound = "WINDOW"
  }

  /**
   * A stated number. `cue` is set for a YEAR only: the lower-case year preposition before it ("in",
   * "since", "from", "until", ...), or "(" for a year alone in parentheses.
   */
  final case class Found(
      value: Double,
      qualified: Boolean,
      role: String = NumberRole.Count,
      cue: String = ""
  )

  private def p(s: String): Pattern =
    Pattern.compile(s, Pattern.UNICODE_CHARACTER_CLASS | Pattern.CASE_INSENSITIVE)

  private val Trim = "\"'“”‘’()[]{}<>.,;:!?"

  /** True when a token is an identifier or version label of one of the stable-ID families. */
  def isIdentifier(token: String): Boolean =
    ResearcherId.isValid(token) || WorkId.isValid(token) || EvidenceId.isValid(token) ||
      CoauthorEdgeId.isValid(token) || RunId.isValid(token) || EvidenceBundleId.isValid(token) ||
      MetricRecordId.isValid(token) || token.startsWith(PathFact.RefPrefix) ||
      (VersionLabel.isValid(token) && token.exists(_ == '-'))

  private def core(token: String): String =
    token.dropWhile(c => Trim.indexOf(c) >= 0).reverse.dropWhile(c => Trim.indexOf(c) >= 0).reverse

  /** The identifier tokens of `text` (as written, punctuation trimmed). */
  def identifiers(text: String, knownIds: Set[String] = Set.empty): Vector[String] =
    Option(text).getOrElse("").split("\\s+").toVector.map(core).filter(t =>
      t.nonEmpty && (knownIds.contains(t) || isIdentifier(t))
    )

  /** `text` with every identifier token replaced by a space. */
  def withoutIdentifiers(text: String, knownIds: Set[String] = Set.empty): String = {
    val ids = identifiers(text, knownIds).toSet
    if (ids.isEmpty) Option(text).getOrElse("")
    else
      text.split("(?<=\\s)|(?=\\s)").map { piece =>
        if (piece.trim.isEmpty) piece
        else if (ids.contains(core(piece))) " "
        else piece
      }.mkString
  }

  private val NumberWords: Map[String, Double] = Map(
    "zero" -> 0,
    "one" -> 1,
    "once" -> 1,
    "two" -> 2,
    "twice" -> 2,
    "three" -> 3,
    "thrice" -> 3,
    "four" -> 4,
    "five" -> 5,
    "six" -> 6,
    "seven" -> 7,
    "eight" -> 8,
    "nine" -> 9,
    "ten" -> 10,
    "eleven" -> 11,
    "twelve" -> 12,
    "thirteen" -> 13,
    "fourteen" -> 14,
    "fifteen" -> 15,
    "sixteen" -> 16,
    "seventeen" -> 17,
    "eighteen" -> 18,
    "nineteen" -> 19
  ).map { case (k, v) => k -> v.toDouble } ++ TensWords

  /** Tens words; a tens word joined to a unit word ("thirty-one", "forty two") is one number. */
  private lazy val TensWords: Map[String, Double] = Vector(
    "twenty",
    "thirty",
    "forty",
    "fifty",
    "sixty",
    "seventy",
    "eighty",
    "ninety"
  ).zipWithIndex.map { case (w, i) => w -> (20.0 + 10 * i) }.toMap
  private val UnitWords: Map[String, Double] =
    Vector("one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
      .zipWithIndex.map { case (w, i) => w -> (i + 1).toDouble }.toMap
  private val OrdinalWords: Map[String, Double] = Vector(
    "first",
    "second",
    "third",
    "fourth",
    "fifth",
    "sixth",
    "seventh",
    "eighth",
    "ninth",
    "tenth",
    "eleventh",
    "twelfth",
    "thirteenth",
    "fourteenth",
    "fifteenth",
    "sixteenth",
    "seventeenth",
    "eighteenth",
    "nineteenth",
    "twentieth"
  ).zipWithIndex.map { case (w, i) => w -> (i + 1).toDouble }.toMap
  private val UnitOrdinals: Map[String, Double] = OrdinalWords.filter(_._2 <= 9)

  /** A unit word or unit ordinal joined to a tens word by a hyphen or spaces. */
  private val UnitAfterTens = p(
    "^[\\s\\-‐‑]+(one|two|three|four|five|six|seven|eight|nine|first|second|third|fourth|" +
      "fifth|sixth|seventh|eighth|ninth)(?![\\p{L}\\p{N}])"
  )
  private val MagnitudeWords =
    Set("dozen", "dozens", "hundred", "hundreds", "thousand", "thousands", "million", "millions")
      ++ Set("billion", "billions")
  private val Word = p("(?<![\\p{L}\\p{N}])(\\p{L}+)(?![\\p{L}\\p{N}])")

  /**
   * Fixed phrases in which a number word is not a count: (word, words before it, words after it). A
   * phrase matches when the text around the word, compared case-insensitively, ends with `before`
   * and starts with `after`.
   */
  val NumberWordExclusions: Vector[(String, String, String)] = Vector(
    ("one", "", "of"),
    ("one", "", "another"),
    ("one", "", "or more"),
    ("one", "", "by one"),
    ("one", "one by", ""),
    ("one", "no", ""),
    ("one", "any", ""),
    ("one", "each", ""),
    ("one", "every", ""),
    ("one", "the", ""),
    ("one", "this", ""),
    ("one", "that", ""),
    ("one", "which", ""),
    ("one", "on", ""),
    ("one", "at", ""),
    ("two", "the", ""),
    ("two", "these", ""),
    ("two", "those", ""),
    ("single", "on a", ""),
    ("single", "in a", "")
  )

  private def wordsBefore(t: String, at: Int, n: Int): String =
    t.substring(0, at).toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\p{N}]+").toVector
      .filter(_.nonEmpty).takeRight(n).mkString(" ")
  private def wordsAfter(t: String, at: Int, n: Int): String =
    t.substring(at).toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\p{N}]+").toVector
      .filter(_.nonEmpty).take(n).mkString(" ")

  private def excluded(t: String, w: String, s: Int, e: Int): Boolean =
    NumberWordExclusions.exists { case (word, before, after) =>
      word == w &&
      (before.isEmpty || {
        val n = before.split(' ').length
        wordsBefore(t, s, n) == before
      }) &&
      (after.isEmpty || {
        val n = after.split(' ').length
        wordsAfter(t, e, n) == after
      })
    }

  private def isLetter(cp: Int): Boolean = Character.isLetter(cp)

  /** Words after a number that make it a count ("2015 distinct coauthors", "in 2019 papers"). */
  private val CountFollows = p(
    "^[\\s\\-‐‑]*(?:distinct|different|unique|joint|total|examined|other|others|more|fewer|" +
      "separate|shared|new|single|individual|co-?authors?|collaborators?|publications?|papers?|" +
      "works?|articles?|hops?|steps?|researchers?|members?|people|persons?|authors?|" +
      "communit(?:y|ies)|components?|teams?|occurrences?|times|citations?|venues?|" +
      "co-?authorships?|edges?|links?|neighbou?r(?:s|ing)?)(?![\\p{L}])"
  )
  // A rank context: after a rank word ("ranks 2", "ranked #2", "position 2"), after "#", and after
  // "number" or "no." ("number one", "no. 1" are rank 1, never a count of 1).
  private val RankBefore = p(
    "(?:\\brank(?:s|ed|ing)?|\\bposition|\\bplace[ds]?)\\s+(?:(?:as|at|in|of)\\s+)?(?:the\\s+)?" +
      "(?:#\\s*|no\\.\\s*|number\\s+)?$|#\\s*$|\\bnumber\\s+$|\\bno\\.\\s*$"
  )
  private val OrdinalPlace = p("^\\s+(?:place|position)\\b")
  private val YearBefore = p(
    "\\b(in|since|during|until|till|through|from|before|after|year|years)\\s+$"
  )
  private val ChangeBefore = p(
    "\\b(?:up|down|rose|risen|fell|fallen|grew|grown|increased|decreased|dropped|jumped|went)" +
      "\\s+(?:from|to)\\s+$"
  )

  private def countFollows(t: String, end: Int): Boolean =
    CountFollows.matcher(t.substring(end)).find()
  private def before(t: String, at: Int): String = t.substring(math.max(0, at - 40), at)
  private def rankBefore(t: String, at: Int): Boolean = RankBefore.matcher(before(t, at)).find()

  /** Every number stated in `text` (identifier tokens excluded), with its role. */
  def numbers(text: String, knownIds: Set[String] = Set.empty): Vector[Found] = {
    import NumberRole.*
    val t = withoutIdentifiers(text, knownIds)
    val n = t.length
    val ranges = rangeSpans(t)
    val out = Vector.newBuilder[Found]
    def cpAt(i: Int): Int = Character.codePointAt(t, i)
    def next(i: Int): Int = i + Character.charCount(cpAt(i))
    def digitsFrom(j: Int): Int = {
      var k = j; while (k < n && Character.isDigit(cpAt(k))) k = next(k); k
    }
    def value(from: Int, until: Int): BigDecimal = {
      val b = new StringBuilder
      var k = from
      while (k < until) { b.append(Character.digit(cpAt(k), 10)); k = next(k) }
      BigDecimal(b.toString)
    }
    var i = 0
    while (i < n) {
      if (Character.isDigit(cpAt(i))) {
        val start = i
        var end = digitsFrom(i)
        val intEnd = end
        var v = value(start, end)
        var more = true
        while (
          more && end < n && (t.charAt(end) == ',' || t.charAt(end) == '.') && end + 1 < n &&
          Character.isDigit(cpAt(end + 1))
        ) {
          val sep = t.charAt(end)
          val nx = digitsFrom(end + 1)
          val digits = t.codePointCount(end + 1, nx)
          if (sep == ',' && digits == 3) {
            v = v * 1000 + value(end + 1, nx)
            end = nx
          } else {
            v = v + value(end + 1, nx) / BigDecimal(10).pow(digits)
            end = nx
            more = false
          }
        }
        val prev = if (start > 0) Character.codePointBefore(t, start) else ' '.toInt
        val suffix = t.substring(end, math.min(end + 3, n)).toLowerCase(java.util.Locale.ROOT)
        val ordinal = Vector("st", "nd", "rd", "th").exists(o =>
          suffix.startsWith(o) && (end + 2 >= n || !isLetter(cpAt(end + 2)))
        )
        val after = if (end < n) cpAt(end) else ' '.toInt
        val qualified = isLetter(prev) || (isLetter(after) && !ordinal) || after == '%'.toInt
        val inRange = ranges.find { case (s, e, _) => start >= s && end <= e }
        val yearLike =
          end == intEnd && t.codePointCount(start, end) == 4 && v >= 1000 && v <= 2999
        val parenthesized =
          prev == '('.toInt && after == ')'.toInt
        val cue = {
          val yb = YearBefore.matcher(before(t, start))
          if (yb.find() && !ChangeBefore.matcher(before(t, start)).find())
            yb.group(1).toLowerCase(java.util.Locale.ROOT)
          else ""
        }
        val role =
          if (ordinal) Rank
          else
            inRange match {
              case Some((_, e, _)) => if (countFollows(t, e)) Count else WindowBound
              case None =>
                if (rankBefore(t, start)) Rank
                else if (yearLike && !countFollows(t, end) && (parenthesized || cue.nonEmpty))
                  Year
                else Count
            }
        val yearCue = if (role != Year) "" else if (cue.nonEmpty) cue else "("
        out += Found(v.toDouble, qualified, role, yearCue)
        i = end
      } else i = next(i)
    }
    val m = Word.matcher(t)
    var skipTo = -1
    while (m.find()) if (m.start(1) >= skipTo) {
      val w = m.group(1).toLowerCase(java.util.Locale.ROOT)
      val (s, e) = (m.start(1), m.end(1))
      def role = if (rankBefore(t, s)) NumberRole.Rank else NumberRole.Count
      val unit = if (TensWords.contains(w)) {
        val u = UnitAfterTens.matcher(t.substring(e))
        if (u.find()) Some((u.group(1).toLowerCase(java.util.Locale.ROOT), e + u.end(1)))
        else None
      } else None
      if (unit.isDefined) {
        // A compound ("thirty-one", "forty two", "twenty-first") is one number; its unit word is
        // never read again, so no exclusion applies to it.
        val (u, end) = unit.get
        skipTo = end
        if (UnitWords.contains(u)) out +=
          Found(TensWords(w) + UnitWords(u), qualified = false, role)
        else out += Found(TensWords(w) + UnitOrdinals(u), qualified = false, NumberRole.Rank)
      } else if (NumberWords.contains(w) && !excluded(t, w, s, e))
        out += Found(NumberWords(w), qualified = false, role)
      else if (w == "single" && wordsBefore(t, s, 1) == "a" && !excluded(t, w, s, e))
        out += Found(1.0, qualified = false, role)
      else if (
        OrdinalWords.contains(w) &&
        (rankBefore(t, s) || OrdinalPlace.matcher(t.substring(e)).find())
      ) out += Found(OrdinalWords(w), qualified = false, NumberRole.Rank)
      if (MagnitudeWords.contains(w)) out += Found(Double.NaN, qualified = true)
    }
    out.result()
  }

  private val Y = "(\\p{Nd}{4})"
  private val RangePatterns = Vector(
    p(s"\\bbetween\\s+$Y\\s+and\\s+$Y"),
    p(s"\\bfrom\\s+$Y\\s+(?:to|until|through)\\s+$Y"),
    p(s"(?<![\\p{N}])$Y\\s*(?:-|‐|‑|–|—|/|\\bto\\b|\\buntil\\b|\\bthrough\\b)\\s*$Y(?![\\p{N}])")
  )

  private def year(s: String): Int =
    s.codePoints().toArray.map(c => Character.digit(c, 10)).mkString.toInt

  /** The year ranges of an identifier-free text: (start, end, window), in text order. */
  private def rangeSpans(t: String): Vector[(Int, Int, TimeWindow)] = {
    val covered = scala.collection.mutable.ArrayBuffer.empty[(Int, Int, TimeWindow)]
    RangePatterns.foreach { pat =>
      val m = pat.matcher(t)
      while (m.find())
        if (!covered.exists { case (s, e, _) => m.start() < e && m.end() > s })
          covered += ((m.start(), m.end(), TimeWindow(year(m.group(1)), year(m.group(2)))))
    }
    covered.toVector
  }

  /** The year ranges stated in `text` (identifier tokens excluded). */
  def windows(text: String, knownIds: Set[String] = Set.empty): Vector[TimeWindow] =
    rangeSpans(withoutIdentifiers(text, knownIds)).map(_._3)

  private val Quoted = Pattern.compile("[\"“][^\"”]*[\"”]")
  private val NameWord = "\\p{Lu}[\\p{L}\\p{M}'’\\-]*\\.?"
  private val Particle = "(?:de|del|della|di|da|van|von|der|den|la|le|du|bin|al|el)"
  private val PersonSpan = Pattern.compile(
    s"(?<![\\p{L}\\p{N}_])$NameWord(?:\\s+(?:$Particle\\s+)?$NameWord)+(?![\\p{L}\\p{N}_])",
    Pattern.UNICODE_CHARACTER_CLASS
  )

  /** Capitalized words that start sentences or name measures; never part of a person's name. */
  private val FunctionWords: Set[String] = QueryPlanner.StopWords.map(_.toLowerCase) ++ Set(
    "the",
    "a",
    "an",
    "they",
    "their",
    "them",
    "this",
    "that",
    "these",
    "those",
    "it",
    "its",
    "he",
    "she",
    "his",
    "her",
    "both",
    "each",
    "no",
    "not",
    "on",
    "at",
    "by",
    "to",
    "as",
    "but",
    "so",
    "if",
    "verified",
    "partially",
    "supported",
    "note",
    "measures",
    "missing",
    "evidence",
    "name",
    "names"
  )
  private val InstitutionWordsLower = QueryPlanner.InstitutionWords.map(_.toLowerCase)

  /** Person-name spans of `text` (quoted text and identifier tokens excluded). */
  def personSpans(text: String, knownIds: Set[String] = Set.empty): Vector[String] = {
    val t = Quoted.matcher(withoutIdentifiers(text, knownIds)).replaceAll(" ")
    val m = PersonSpan.matcher(t)
    val out = Vector.newBuilder[String]
    while (m.find()) {
      val words = m.group().split("\\s+").toVector
        .map(_.replaceAll("(?:['’]s|['’\\-.]+)$", ""))
        .dropWhile(w => FunctionWords.contains(w.toLowerCase))
      val named = words.filterNot(w => w.matches(Particle))
      if (
        named.size >= 2 && named.size <= 4 &&
        !words.exists(w => InstitutionWordsLower.contains(w.toLowerCase))
      ) out += words.mkString(" ")
    }
    out.result().distinct
  }

  // ---- single surname-like tokens ----------------------------------------------------------------

  private val CapitalWord = Pattern.compile(
    "(?<![\\p{L}\\p{N}_])(\\p{Lu}\\p{Ll}[\\p{L}\\p{M}'’\\-]*)(?![\\p{L}\\p{N}_])",
    Pattern.UNICODE_CHARACTER_CLASS
  )

  /** Common words that start sentences in claims; never read as a surname. */
  val CommonWords: Set[String] = FunctionWords ++ Set(
    "research",
    "researcher",
    "researchers",
    "work",
    "works",
    "paper",
    "papers",
    "publication",
    "publications",
    "topic",
    "topics",
    "theme",
    "themes",
    "context",
    "document",
    "documents",
    "profile",
    "profiles",
    "abstract",
    "abstracts",
    "summary",
    "summaries",
    "study",
    "studies",
    "field",
    "area",
    "community",
    "communities",
    "component",
    "path",
    "team",
    "teams",
    "collaboration",
    "collaborations",
    "coauthor",
    "coauthors",
    "descriptive",
    "cited",
    "there",
    "here",
    "we",
    "you",
    "i",
    "one",
    "all",
    "some",
    "many",
    "most",
    "several",
    "other",
    "others",
    "such",
    "however",
    "also",
    "overall",
    "together",
    "in",
    "for",
    "with",
    "from",
    "of",
    "between",
    "among",
    "within",
    "across"
  )

  /** Verbs that, after a sentence-initial capitalized word, make it read as a person's name. */
  val PersonPredicates: Set[String] = Set(
    "works",
    "worked",
    "researches",
    "researched",
    "studies",
    "studied",
    "focuses",
    "focused",
    "publishes",
    "published",
    "writes",
    "wrote",
    "leads",
    "led",
    "is",
    "was",
    "has",
    "had",
    "collaborates",
    "collaborated",
    "coauthored",
    "co-authored",
    "authored",
    "investigates",
    "investigated",
    "develops",
    "developed",
    "proposes",
    "proposed",
    "specializes",
    "specialises",
    "specialized",
    "specialised",
    "contributes",
    "contributed",
    "received",
    "holds",
    "held",
    "joined",
    "teaches",
    "taught",
    "heads",
    "headed",
    "directs",
    "directed",
    "explores",
    "explored"
  )

  /**
   * Single capitalized words of `text` that read like a surname (quoted text and identifier tokens
   * excluded; possessives trimmed): a capitalized word (an upper-case letter then a lower-case one,
   * so acronyms are not read) that is no common word ([[CommonWords]]) and is either inside a
   * sentence, or starts a sentence and is possessive ("Zhang's") or followed by a person predicate
   * ([[PersonPredicates]], "Zhang works on ..."). The caller decides which of them are known terms.
   */
  def surnameTokens(text: String, knownIds: Set[String] = Set.empty): Vector[String] = {
    val t = Quoted.matcher(withoutIdentifiers(text, knownIds)).replaceAll(" ")
    val m = CapitalWord.matcher(t)
    val out = Vector.newBuilder[String]
    while (m.find()) {
      val raw = m.group(1)
      val possessive = raw.matches(".*['’]s")
      val w = raw.replaceAll("(?:['’]s|['’\\-]+)$", "")
      val lower = w.toLowerCase(java.util.Locale.ROOT)
      val head = t.substring(0, m.start(1)).replaceAll("[\\s\"'“”‘’()\\[\\]{}<>*-]+$", "")
      val sentenceStart = head.isEmpty || ".!?:;".indexOf(head.last) >= 0
      val nextWord = wordsAfter(t, m.end(1), 1)
      if (
        w.length >= 2 && !CommonWords.contains(lower) &&
        !InstitutionWordsLower.contains(lower) &&
        (!sentenceStart || possessive || PersonPredicates.contains(nextWord))
      ) out += w
    }
    out.result().distinct
  }

  /** The comparison key of a name or text: `title-key-v1`, padded so whole words compare. */
  def key(s: String): String = " " + TitleKey.of(s) + " "

  /** True when `text` mentions `name` as whole words, case-insensitively. */
  def mentions(text: String, name: String): Boolean = {
    val n = TitleKey.of(name)
    n.nonEmpty && key(text).contains(" " + n + " ")
  }

  // ---- implied ranks -----------------------------------------------------------------------------

  /**
   * A rank the text implies by superlative, ordinal or comparative wording. `rank` is None when the
   * wording cannot be checked against a stored rank (the fewest, the lowest, last, the top N, or a
   * comparison with another researcher).
   */
  final case class ImpliedRank(rank: Option[Int], phrase: String)

  private val OrdWord =
    "(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|\\p{Nd}+(?:st|nd|rd|th))"
  private val Upward =
    "(?:most|highest|largest|greatest|biggest|strongest|best|top|leading|ranked|ranking|" +
      "broadest|widest)"
  private val NotAuthorship = "(?![\\s\\-‐‑]*(?:authors?|authored|author['’]s|time|times)\\b)"
  private val Everyone =
    "(?:any(?:one|body)?(?:\\s+else)?|any\\s+other\\b|all(?:\\s+others?)?|every(?:one|body)" +
      "(?:\\s+else)?|the\\s+rest|others|other\\s+researchers)"
  private val TopNumberWords = "two|three|four|five|six|seven|eight|nine|ten|twenty"

  /**
   * The implied-rank rules, from the most specific to the most generic (each match is consumed):
   * (pattern, rank, where rank 0 means "read the ordinal in group 1" and -1 means unverifiable).
   */
  private val ImpliedRankRules: Vector[(Pattern, Int)] = Vector(
    // "second-most", "second highest", "3rd-largest", "first-ranked".
    p(s"\\b$OrdWord[\\s\\-‐‑]+$Upward\\b") -> 0,
    p("\\brunner[\\s\\-‐‑]*up\\b") -> 2,
    // "is second", "comes third", "ranks first" (not "was first author").
    p(
      "\\b(?:is|was|are|were|comes?|came|placed?|finish(?:es|ed)?|stands?|stood|ranks?|ranked)" +
        s"\\s+(?:the\\s+)?$OrdWord\\b$NotAuthorship"
    ) -> 0,
    // "second by distinct coauthors", "third among", "first overall".
    p(s"\\b$OrdWord\\s+(?:by|among|overall|across|on\\s+the\\s+(?:list|ranking))\\b") -> 0,
    // "the top 3", "top-ten": a range of ranks, not one rank.
    p(s"\\btop[\\s\\-‐‑]+(?:\\p{Nd}+|$TopNumberWords)\\b") -> -1,
    // Bottom of a ranking: no stored rank states it.
    p("(?<!\\bat\\s)\\b(?:fewest|lowest|smallest|weakest|least|bottom)\\b") -> -1,
    p(
      "\\b(?:is|was|ranks?|ranked|comes?|came|placed?|finish(?:es|ed)?)\\s+(?:the\\s+)?last\\b|" +
        "\\blast\\s+(?:place|position|by|among)\\b"
    ) -> -1,
    // "more ... than anyone", "no one has more": rank 1.
    p(
      "\\b(?:more|higher|greater|larger|bigger|stronger|broader|wider)\\b[^.;:!?]{0,80}?" +
        s"\\bthan\\s+$Everyone"
    ) -> 1,
    p("\\b(?:no(?:\\s*one|body)|no\\s+other\\s+\\p{L}+)\\s+(?:else\\s+)?(?:has|had)\\s+more\\b") ->
      1,
    // Any other comparison ("more ... than Bruno", "fewer ... than anyone"): not checkable.
    p(
      "\\b(?:more|fewer|less|higher|lower|greater|larger|smaller|bigger|stronger|weaker|" +
        "broader|wider)\\b[^.;:!?]{0,80}?\\bthan\\b|\\boutrank(?:s|ed)?\\b|\\bahead\\s+of\\b"
    ) -> -1,
    // Rank-1 superlatives.
    p(
      "(?<!\\bat\\s)\\bthe\\s+most\\b(?!\\s+(?:recent(?:ly)?|likely|common(?:ly)?|often|part)\\b)"
    ) -> 1,
    p(
      "(?<!\\bat\\s)\\bmost[\\s\\-‐‑]+(?:connected|prolific|central|productive|collaborative|" +
        "cited|frequent|distinct|different|unique|co-?authors?|collaborators?|publications?|" +
        "papers?|joint|repeated|co-?authored|weighted|bridging)\\b"
    ) -> 1,
    p(
      "\\b(?:highest|greatest|strongest|widest|broadest|foremost|leading|best|" +
        "number\\s+one|no\\.\\s*1|top(?:[\\s\\-‐‑]+ranked|[\\s\\-‐‑]+ranking)?)\\b" +
        "(?![\\s\\-‐‑]+(?:known|to|from|up|into|towards|of)\\b)"
    ) -> 1,
    // Idioms of first place: "tops the list", "heads the ranking", "leads the field", "unrivalled".
    p(
      "\\btops\\b|\\bheads\\s+(?:the\\s+)?(?:list|ranking|ranks)\\b|" +
        "\\bleads\\s+(?:the\\s+)?(?:list|ranking|ranks|field|all|everyone)\\b|" +
        "\\b(?:unrivall?ed|unmatched|unsurpassed|unequall?ed|peerless)\\b"
    ) -> 1,
    // "the largest", "biggest" (an own "largest team" is the maximum-team-size measure).
    p(
      "(?<!\\b(?:its|his|her|their|['’]s)\\s)\\b(?:largest|biggest)\\b" +
        "(?!\\s+(?:author\\s+|collaboration\\s+)?teams?\\b)"
    ) -> 1
  )

  /**
   * The rank of a digit ordinal ("2nd", "١٢th"), parsed with bounds: the leading Unicode decimal
   * digits as an Int, or None when there are none or the number does not fit an Int
   * ("99999999999th", "2147483648th"). None is a rank that cannot be checked, so the claim is
   * UNSUPPORTED; parsing never throws.
   */
  def ordinalNumber(ordinal: String): Option[Int] = {
    val cps =
      Option(ordinal).getOrElse("").codePoints().toArray.takeWhile(c => Character.isDigit(c))
    if (cps.isEmpty || cps.length > 10) None
    else cps.map(c => Character.digit(c, 10)).mkString.toIntOption
  }

  /**
   * The ranks `text` implies (quoted text and identifier tokens excluded): superlatives ("the
   * most", "highest", "top", "leading", "more ... than anyone") imply rank 1; ordinal standings
   * ("second", "second-most", "is third", "runner-up") imply their rank; the bottom of a ranking
   * ("the fewest", "lowest", "last"), a range ("the top 3") and comparisons with someone else
   * ("more ... than Bruno", "outranks") imply a rank no stored rank can state.
   */
  def impliedRanks(text: String, knownIds: Set[String] = Set.empty): Vector[ImpliedRank] = {
    var t = Quoted.matcher(withoutIdentifiers(text, knownIds)).replaceAll(" ")
    val out = Vector.newBuilder[ImpliedRank]
    ImpliedRankRules.foreach { case (pat, rank) =>
      val m = pat.matcher(t)
      val spans = Vector.newBuilder[(Int, Int)]
      while (m.find()) {
        val phrase = m.group().trim.replaceAll("\\s+", " ")
        val k: Option[Int] = rank match {
          case 0 =>
            val o = m.group(1).toLowerCase(java.util.Locale.ROOT)
            OrdinalWords.get(o).map(_.toInt).orElse(ordinalNumber(o))
          case -1 => None
          case r => Some(r)
        }
        out += ImpliedRank(k, phrase)
        spans += ((m.start(), m.end()))
      }
      spans.result().foreach { case (s, e) =>
        t = t.substring(0, s) + " " * (e - s) + t.substring(e)
      }
    }
    out.result()
  }

  // ---- measures ----------------------------------------------------------------------------------

  /** A measure a text can talk about. */
  sealed abstract class Measure(val label: String) extends Product with Serializable
  object Measure {
    final case class OfMetric(metric: CollaborationMetric) extends Measure(metric.wire)
    case object JointPublications extends Measure("JOINT_PUBLICATIONS")
    case object CrossCommunity extends Measure("CROSS_COMMUNITY_COAUTHORS")
    case object NeighbourCommunities extends Measure("NEIGHBOR_COMMUNITIES")
    case object CommunitySize extends Measure("COMMUNITY_SIZE")
    case object ComponentSize extends Measure("COMPONENT_SIZE")
    case object Hops extends Measure("PATH_HOPS")
    case object Rank extends Measure("RANK")
    case object Publications extends Measure("PUBLICATIONS")
    case object Coauthors extends Measure("COAUTHORS")
    case object Component extends Measure("COMPONENT")
    case object Community extends Measure("COMMUNITY")

    /** Generic families a descriptive claim may name without stating a measure. */
    val Generic: Set[Measure] = Set(Publications, Coauthors, Component, Community)
  }
  import Measure.*
  import CollaborationMetric as CM

  private val N = "\\p{Nd}+"
  private val MeasureRules: Vector[(Pattern, Measure)] =
    CM.values.toVector.map(m =>
      Pattern.compile(s"(?<![\\p{L}\\p{N}])${m.wire}(?![\\p{L}\\p{N}_])") -> OfMetric(m)
    ) ++ Vector(
      p("\\baverage (?:team(?: sizes?)?|number of co-?authors|co-?authors)\\b|" +
        "\\bco-?authors per (?:paper|publication|work)\\b|\\bper paper\\b") ->
        OfMetric(CM.AverageCoauthorsPerPaper),
      p("\\b(?:largest|biggest|maximum|max) (?:author |collaboration )?teams?(?: sizes?)?\\b|" +
        "\\bteam sizes?\\b|\\b(?:most )?co-?authors on (?:a|one) (?:single )?" +
        s"(?:paper|publication|work)\\b|$N[-‐ ]authors? (?:paper|publication|work|article)s?\\b") ->
        OfMetric(CM.MaximumCoauthorsOnOnePaper),
      p("\\bco-?author occurrences\\b|\\btotal (?:number of )?co-?authors?\\b|\\boccurrences\\b") ->
        OfMetric(CM.TotalCoauthorOccurrences),
      p("\\b(?:distinct|different|unique) (?:co-?authors?|collaborators?)\\b|" +
        "\\b(?:collaboration )?breadth\\b") -> OfMetric(CM.DistinctCoauthorCount),
      p("\\bweighted degree\\b|\\b(?:collaboration )?intensity\\b|" +
        "\\brepeated (?:joint )?(?:work|collaborations?|publications)\\b") ->
        OfMetric(CM.WeightedDegree),
      p("\\bbridge scores?\\b|\\bbetweenness\\b|\\bbridge importance\\b|\\bbrokerage\\b") ->
        OfMetric(CM.BridgeScore),
      p("\\bcoreness\\b|\\bk-core\\b|\\bcore number\\b") -> OfMetric(CM.Coreness),
      p("\\bjoint (?:publications?|papers?|works?)\\b|" +
        s"\\bco-?authored $N (?:publications?|papers?)\\b|\\bshared? $N (?:publications?|papers?)\\b") ->
        JointPublications,
      p("\\b(?:in|from|of|to) (?:an)?other communit(?:y|ies)\\b|\\bcross-communit(?:y|ies)\\b|" +
        "\\boutside (?:its|their|his|her) community\\b") -> CrossCommunity,
      p("\\bneighbou?r(?:ing)? communit(?:y|ies)\\b") -> NeighbourCommunities,
      p(s"\\bcommunity of $N\\b|\\bcommunity sizes?\\b|\\bcommunity (?:has|with) $N\\b") ->
        CommunitySize,
      p(s"\\bcomponent of $N\\b|\\bcomponent sizes?\\b|\\bcomponent (?:has|with) $N\\b") ->
        ComponentSize,
      p("\\bhops?\\b|\\bsteps?\\b|\\bdegrees? of separation\\b") -> Hops,
      p("\\branks?\\b|\\branked\\b|\\branking\\b") -> Rank,
      p("\\bpublications?\\b|\\bpapers?\\b|\\barticles?\\b|\\bpublished\\b|\\bpublishing\\b") ->
        Publications,
      p("\\bco-?authors?\\b|\\bcollaborators?\\b") -> Coauthors,
      p("\\bcomponents?\\b") -> Component,
      p("\\bcommunit(?:y|ies)\\b") -> Community
    )

  /** The measures `text` talks about (identifier tokens and quoted text excluded). */
  def measures(text: String, knownIds: Set[String] = Set.empty): Set[Measure] = {
    var t = Quoted.matcher(withoutIdentifiers(text, knownIds)).replaceAll(" ")
    val out = Set.newBuilder[Measure]
    // Superlative, ordinal and comparative wording states a rank ([[impliedRanks]]).
    if (impliedRanks(text, knownIds).nonEmpty) out += Rank
    MeasureRules.foreach { case (pat, measure) =>
      val m = pat.matcher(t)
      if (m.find()) {
        out += measure
        t = pat.matcher(t).replaceAll(" ")
      }
    }
    out.result()
  }

  /**
   * The measures that name what a count-bearing assertion counts: a claim that states a count must
   * name one of them (so a count is bound to its measure), for example DISTINCT_COAUTHOR_COUNT or
   * "distinct coauthors" (or plain "coauthors") for the distinct coauthor count, but never plain
   * "coauthors" for total coauthor occurrences or the weighted degree.
   */
  def countMeasures(a: SynthAssertion): Set[Measure] = {
    import AssertionKinds as K
    a.kind match {
      case K.MetricValue =>
        a.metric.toSet.flatMap { m =>
          Set[Measure](OfMetric(m)) ++
            (m match {
              case CM.DistinctCoauthorCount => Set(Coauthors)
              case CM.PublicationCount => Set(Publications)
              case _ => Set.empty
            })
        }
      case K.CoauthorEdge => Set(JointPublications, Publications)
      case K.Path => Set(Hops)
      case K.ComponentSize => Set(Measure.ComponentSize, Component)
      case K.CommunitySize => Set(Measure.CommunitySize, Community)
      case K.CrossCommunityCoauthors => Set(CrossCommunity)
      case K.NeighborCommunities => Set(NeighbourCommunities)
      case _ => Set.empty
    }
  }

  /**
   * The measures an assertion lets a claim's text talk about (the assertion's own measure and the
   * generic words that describe it).
   */
  def legitimate(a: SynthAssertion): Set[Measure] = {
    import AssertionKinds as K
    def metricWords(m: CollaborationMetric): Set[Measure] = m match {
      case CM.PublicationCount => Set(Publications)
      case CM.DistinctCoauthorCount | CM.TotalCoauthorOccurrences | CM.WeightedDegree =>
        Set(Coauthors)
      case CM.AverageCoauthorsPerPaper | CM.MaximumCoauthorsOnOnePaper => Set(Coauthors)
      case CM.BridgeScore => Set(Community, Component)
      case CM.Coreness => Set.empty
    }
    a.kind match {
      case K.MetricValue => a.metric.toSet.flatMap(m => metricWords(m) + OfMetric(m))
      case K.RankPosition =>
        a.metric.toSet.flatMap(m => metricWords(m) + OfMetric(m)) + Rank
      case K.CoauthorEdge => Set(JointPublications, Publications, Coauthors)
      case K.Path => Set(Hops, Coauthors)
      case K.SameComponent | K.DifferentComponent => Set(Component)
      case K.ComponentSize => Set(Measure.ComponentSize, Component)
      case K.SameCommunity | K.DifferentCommunity => Set(Community)
      case K.CommunitySize => Set(Measure.CommunitySize, Community)
      case K.CrossCommunityCoauthors => Set(CrossCommunity, Coauthors, Community)
      case K.NeighborCommunities => Set(NeighbourCommunities, Community, Coauthors)
      case K.Publication => Set(Publications, OfMetric(CM.MaximumCoauthorsOnOnePaper))
      case _ => Set.empty
    }
  }
}
