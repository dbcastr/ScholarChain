package scholarchain.rag.workflow

import java.util.Locale
import java.util.regex.Pattern

import scholarchain.core.ids.{ContentHash, IdOrdering, NameKey, QueryId, ResearcherId}
import scholarchain.core.model.{CollaborationMetric, QueryOperation, QueryPlan, TimeWindow}
import scholarchain.core.validation.Validator
import scholarchain.rag.text.TextNormalization

/**
 * A typed plan plus the derived values every later stage reads from it. `rankingSize` is the number
 * of ranks requested from the stored exact ranking, `comparisonWindows` the configured windows a
 * TEMPORAL_COMPARISON reads, `notes` what the planner assumed (default window, clipped bounds),
 * shown in the answer. `unparsedNames` are the person references the planner found after a person
 * cue ("coauthors of ...", "worked with ...") but could not read as a researcher name (a single
 * word, or no name at all); the workflow abstains on them instead of answering about nobody or
 * about whoever vector similarity would pick.
 */
final case class PlannedQuery(
    plan: QueryPlan,
    rankingSize: Int,
    comparisonWindows: Vector[TimeWindow],
    notes: Vector[String],
    unparsedNames: Vector[String] = Vector.empty
)

/** Why a question produced no plan. The workflow answers with an abstention. */
final case class PlanRefusal(code: String, message: String)

/**
 * QueryPlannerAgent (`query-planner-v1`): a deterministic, rule-based parser from question text to
 * a typed `core` QueryPlan. It never calls a model and never produces query text: the plan holds
 * only allowlisted [[QueryOperation]] values, one [[CollaborationMetric]], a validated window, and
 * names, IDs, topics and institutions that passed fixed character grammars and length bounds. Graph
 * and vector stores are reached later only through storage's parameterized templates and typed
 * filters, so no part of the question can become database code. The plan is a deterministic
 * (rule-based) plan, so `modelId` and `promptVersion` are null.
 *
 * Extraction rules (all on the `text-normalization-v1` form of the question):
 *   - Researcher IDs: `orcid:` and `sc-researcher:` tokens that pass `core` ResearcherId.
 *   - Names: double-quoted spans, and runs of 2..4 title-case words (an upper-case letter followed
 *     by a lower-case letter, or an initial such as `J.`) that are not question words and not
 *     institution names. A name may contain only letters, spaces, `.`, `'` and `-`.
 *   - Names after person cues, in any letter case: the words after "co-authors of", "collaborators
 *     of", "collaborations of", "communities of", "worked with", "collaborated with", "co-authored
 *     with", "published with", "between X and Y", "does X have", "has X co-authored" or "what does
 *     X work on", "research of", "work of", "works of", "publications of", "papers of", "career
 *     of", "expertise of", "contributions of", "what is X known for", "is X known for" (and "X's
 *     co-authors"), up to a function word, at most four. Two to four such words that pass the name
 *     grammar are a name ("wei zhang", "WEI ZHANG"); a single word, or a cue with no word after it,
 *     is an unparsed name ([[PlannedQuery.unparsedNames]]). After "about" ("tell me about", "what
 *     about", "about", ...) only a single word is a person reference (unparsed, so the answer
 *     abstains); a longer lowercase phrase there stays a topic (see `AboutCues`).
 *   - Institutions: title-case runs that contain an institution word (University, Institute,
 *     Laboratory, ...), or follow "at".
 *   - Topics: the phrase after "working on", "work on", "research on", "about", "in the area of" or
 *     "topic", up to a clause boundary; letters, digits, spaces and `-` only.
 *   - Windows: "between Y1 and Y2", "from Y1 to Y2", "Y1-Y2", "since Y1" (to the default window's
 *     end), "in Y". The first window is the plan window; with none, the default window.
 *   - Operations and the ranking metric: fixed keyword rules (see [[QueryPlanner.classify]]).
 */
final class QueryPlanner(cfg: WorkflowConfig) {
  import QueryPlanner.*

  private val s = cfg.settings

  def plan(queryId: String, question: String): Either[PlanRefusal, PlannedQuery] =
    if (!QueryId.isValid(queryId)) Left(PlanRefusal("INVALID_QUERY_ID", "malformed query ID"))
    else if (question == null) Left(PlanRefusal("EMPTY_QUESTION", "no question"))
    else if (question.codePointCount(0, question.length) > MaxQuestionCodePoints)
      Left(PlanRefusal("QUESTION_TOO_LONG", s"more than $MaxQuestionCodePoints characters"))
    else
      TextNormalization.normalize(question) match {
        case Left(e) => Left(PlanRefusal("MALFORMED_TEXT", e))
        case Right(q) if q.isEmpty => Left(PlanRefusal("EMPTY_QUESTION", "no question"))
        case Right(q) => fromNormalized(queryId, question, q)
      }

  private def fromNormalized(
      queryId: String,
      raw: String,
      q: String
  ): Either[PlanRefusal, PlannedQuery] = {
    val lower = q.toLowerCase(Locale.ROOT)
    val notes = Vector.newBuilder[String]
    val ids = IdToken.findAll(q).filter(ResearcherId.isValid).distinct
    val institutions = extractInstitutions(q)
    val titleNames = extractNames(q, institutions)
    val (cueNames, unparsed) = extractCueNames(q, titleNames, ids, institutions)
    val names = (titleNames ++ cueNames).distinctBy(n => NameKey.of(n).getOrElse(n))
    val topics = extractTopics(lower)
    for {
      windows <- extractWindows(lower)
      _ <- refuseIf(
        names.size > s.maxResearcherNames,
        "TOO_MANY_NAMES",
        s"the question names more than ${s.maxResearcherNames} researchers"
      )
      _ <- refuseIf(
        names.exists(n => n.codePointCount(0, n.length) > s.maxNameLength),
        "NAME_TOO_LONG",
        s"a researcher name is longer than ${s.maxNameLength} characters"
      )
      _ <- refuseIf(
        (topics ++ institutions).exists(t => t.codePointCount(0, t.length) > s.maxFilterTermLength),
        "FILTER_TOO_LONG",
        s"a topic or institution is longer than ${s.maxFilterTermLength} characters"
      )
      people = names.size + ids.size
      c = classify(lower, people, windows.size, topics.nonEmpty, institutions.nonEmpty)
      window = windows.headOption.getOrElse {
        notes += s"no window was named; the default window ${show(cfg.defaultWindow)} is used"
        cfg.defaultWindow
      }
      requestedTop = TopN.firstGroup(lower).map(_.toInt)
      graphLimit = {
        val asked = requestedTop.getOrElse(
          if (c.metric.isDefined) s.defaultRankingSize else cfg.bounds.maxGraphLimit
        )
        val bounded = math.max(1, math.min(asked, cfg.bounds.maxGraphLimit))
        if (requestedTop.exists(_ > bounded))
          notes += s"top ${requestedTop.get} exceeds the bound; limited to $bounded"
        bounded
      }
      depth = {
        val asked = WithinHops.firstGroup(lower).map(_.toInt).getOrElse(cfg.bounds.maxPathDepth)
        val bounded = math.max(1, math.min(asked, cfg.bounds.maxPathDepth))
        if (asked > bounded) notes += s"path depth $asked exceeds the bound; limited to $bounded"
        bounded
      }
      plan = QueryPlan(
        QueryPlan.SchemaVersion,
        queryId,
        PlannerVersion,
        ContentHash.ofText(raw),
        None,
        None,
        c.operations,
        Some(window),
        names,
        ids,
        topics,
        institutions,
        Vector.empty,
        c.metric,
        graphLimit,
        math.min(s.semanticTopKPerIndex, cfg.bounds.maxVectorLimit),
        depth
      )
      _ <- (Validator.validate(plan) ++ QueryPlan.checkBounds(plan, cfg.bounds)) match {
        case Vector() => Right(())
        case vs =>
          Left(PlanRefusal("INVALID_PLAN", vs.map(v => s"${v.path}=${v.code}").mkString(",")))
      }
    } yield {
      val comparison =
        if (c.operations.contains(QueryOperation.TemporalComparison)) cfg.windows else Vector.empty
      if (!cfg.windows.contains(window))
        notes += s"exact metrics exist only for the windows ${cfg.windows.map(show).mkString(", ")}"
      PlannedQuery(
        plan,
        math.min(graphLimit, cfg.rankingDepth),
        comparison,
        notes.result(),
        unparsed
      )
    }
  }

  private def refuseIf(cond: Boolean, code: String, msg: => String): Either[PlanRefusal, Unit] =
    if (cond) Left(PlanRefusal(code, msg)) else Right(())

  private def extractWindows(lower: String): Either[PlanRefusal, Vector[TimeWindow]] = {
    val found = Vector.newBuilder[(Int, TimeWindow)]
    val bad = Vector.newBuilder[String]
    def add(at: Int, a: Int, b: Int): Unit =
      TimeWindow.of(a, b) match {
        case Right(w) => found += at -> w
        case Left(_) => bad += s"$a-$b"
      }
    val covered = scala.collection.mutable.ArrayBuffer.empty[(Int, Int)]
    def free(m: java.util.regex.Matcher) =
      !covered.exists { case (s0, e0) => m.start() < e0 && m.end() > s0 }
    Vector(Between, Range).foreach { p =>
      val m = p.matcher(lower)
      while (m.find()) if (free(m)) {
        add(m.start(), m.group(1).toInt, m.group(2).toInt)
        covered += m.start() -> m.end()
      }
    }
    val since = Since.matcher(lower)
    while (since.find()) if (free(since)) {
      add(
        since.start(),
        since.group(1).toInt,
        math.max(since.group(1).toInt, cfg.defaultWindow.endYear)
      )
      covered += since.start() -> since.end()
    }
    val single = InYear.matcher(lower)
    while (single.find()) if (free(single)) {
      add(single.start(), single.group(1).toInt, single.group(1).toInt)
      covered += single.start() -> single.end()
    }
    bad.result() match {
      case Vector() => Right(found.result().sortBy(_._1).map(_._2).distinct)
      case bs =>
        Left(PlanRefusal("INVALID_WINDOW", s"start year after end year: ${bs.mkString(", ")}"))
    }
  }

  private def extractInstitutions(q: String): Vector[String] = {
    val out = Vector.newBuilder[String]
    val m = TitleRun.matcher(q)
    while (m.find()) {
      val run = trimRun(m.group())
      val words = run.split(' ').toVector
      val before = q.substring(0, m.start()).trim.toLowerCase(Locale.ROOT)
      if (words.exists(InstitutionWords.contains) || (before.endsWith(" at") && words.size >= 2))
        if (FilterGrammar.matcher(run).matches()) out += run
    }
    IdOrdering.canonicalSet(out.result())
  }

  private def extractNames(q: String, institutions: Vector[String]): Vector[String] = {
    val quoted = Vector.newBuilder[String]
    val qm = Quoted.matcher(q)
    while (qm.find()) {
      val n = qm.group(1).trim
      if (NameGrammar.matcher(n).matches()) quoted += n
    }
    val runs = Vector.newBuilder[String]
    val m = TitleRun.matcher(q)
    while (m.find()) {
      // Possessives ("Diaz's") and trailing marks are not part of a name.
      val all = trimRun(m.group()).split(' ').toVector
        .map(_.replaceAll("(?:['’]s|['’\\-]+)$", ""))
      // A person's name never contains a connector word: "A B and C D" is two names.
      val segments = all.foldLeft(Vector(Vector.empty[String])) { (acc, w) =>
        if (ConnectorWords.contains(w)) acc :+ Vector.empty else acc.init :+ (acc.last :+ w)
      }
      val inInstitution = all.exists(InstitutionWords.contains)
      segments.foreach { seg =>
        val words = seg.dropWhile(w => StopWords.contains(w))
        val run = words.mkString(" ")
        if (
          !inInstitution && words.size >= 2 && words.size <= 4 &&
          !institutions.exists(_.contains(run)) && NameGrammar.matcher(run).matches()
        ) runs += run
      }
    }
    (quoted.result() ++ runs.result()).distinct
  }

  /**
   * Person references after the fixed person cues, read case-insensitively. Returns the names that
   * the title-case rule missed and the references that are no readable name. A reference already
   * covered (case-insensitively) by an extracted name, ID or institution is skipped.
   */
  private def extractCueNames(
      q: String,
      names: Vector[String],
      ids: Vector[String],
      institutions: Vector[String]
  ): (Vector[String], Vector[String]) = {
    val found = Vector.newBuilder[String]
    val unparsed = Vector.newBuilder[String]
    val known = (names ++ institutions).flatMap(NameKey.of)
    def coveredBy(words: Vector[String]): Boolean = {
      val k = NameKey.of(words.mkString(" "))
      val text = words.mkString(" ")
      ids.exists(text.contains) ||
      k.exists(x => known.exists(n => n == x || n.startsWith(x + " ") || x.startsWith(n + " ")))
    }
    def lowerOf(w: String) = w.toLowerCase(Locale.ROOT)
    def consider(words: Vector[String]): Unit = {
      val text = words.mkString(" ")
      if (words.isEmpty) ()
      else if (
        coveredBy(words) || NotPeople.contains(lowerOf(words.head)) ||
        words.exists(w => InstitutionWords.exists(_.equalsIgnoreCase(w)))
      ) ()
      else if (words.size >= 2 && NameGrammar.matcher(text).matches()) found += text
      else unparsed += text
    }
    def split(raw: String): Vector[String] =
      raw.trim.split("\\s+").toVector.filter(_.nonEmpty)
        .map(_.replaceAll("(?:['’]s|['’\\-.]+)$", ""))
        .filter(_.nonEmpty)
    PersonCues.foreach { pat =>
      val m = pat.matcher(q)
      while (m.find())
        (1 to m.groupCount()).map(g => Option(m.group(g)).getOrElse("")).foreach { raw =>
          if (raw.trim.isEmpty) {
            if (ids.isEmpty && names.isEmpty) unparsed += "(no name after the person cue)"
          } else
            consider(
              split(raw)
                .dropWhile(w => Determiners.contains(lowerOf(w)))
                .takeWhile(w => !BoundaryWords.contains(lowerOf(w)))
                .take(4)
            )
        }
    }
    // "about" cues: only a single-word reference is a person reference (see AboutCues).
    AboutCues.foreach { pat =>
      val m = pat.matcher(q)
      while (m.find())
        Option(m.group(1)).map(split).getOrElse(Vector.empty)
          .dropWhile(w => Determiners.contains(lowerOf(w)))
          .takeWhile(w => !BoundaryWords.contains(lowerOf(w)))
          .take(4) match {
          case Vector(w) if !AboutNotPeople.contains(lowerOf(w)) => consider(Vector(w))
          case _ => ()
        }
    }
    // A possessive before a cue ("wei zhang's coauthors"): words read backwards from the cue.
    val pm = PossessiveCue.matcher(q)
    while (pm.find())
      consider(
        split(pm.group(1)).reverse
          .takeWhile(w => !BoundaryWords.contains(lowerOf(w)) && !Determiners.contains(lowerOf(w)))
          .take(4).reverse
      )
    (found.result().distinct, unparsed.result().distinct)
  }

  private def extractTopics(lower: String): Vector[String] = {
    val out = Vector.newBuilder[String]
    val m = TopicCue.matcher(lower)
    while (m.find()) {
      val t = m.group(1).trim.stripSuffix("?").trim
      val cut = TopicStop.split(t).headOption.getOrElse("").trim
      if (cut.nonEmpty && FilterGrammar.matcher(cut).matches() && !cut.contains(" at "))
        out += cut
    }
    IdOrdering.canonicalSet(out.result())
  }
}

/** Operations and ranking metric chosen by the keyword rules. */
final case class Classification(
    operations: Vector[QueryOperation],
    metric: Option[CollaborationMetric]
)

object QueryPlanner {
  val PlannerVersion = "query-planner-v1"
  val MaxQuestionCodePoints = 2000

  private def p(s: String): Pattern = Pattern.compile(s, Pattern.UNICODE_CHARACTER_CLASS)

  implicit final class PatternOps(private val pat: Pattern) extends AnyVal {
    def findAll(s: String): Vector[String] = {
      val m = pat.matcher(s)
      val b = Vector.newBuilder[String]
      while (m.find()) b += m.group()
      b.result()
    }
    def firstGroup(s: String): Option[String] = {
      val m = pat.matcher(s)
      if (m.find()) Some(m.group(1)) else None
    }
    def in(s: String): Boolean = pat.matcher(s).find()
  }

  private val Year = "((?:1[89]|2[0-9])[0-9]{2})"
  private val Between = p(s"\\b(?:between|from)\\s+$Year\\s+(?:and|to|until|through)\\s+$Year\\b")
  private val Range = p(s"\\b$Year\\s*(?:-|–|—|to)\\s*$Year\\b")
  private val Since = p(s"\\b(?:since|after)\\s+$Year\\b")
  private val InYear = p(s"\\b(?:in|during)\\s+$Year\\b")
  private val TopN = p("\\btop\\s+([0-9]{1,6})\\b")
  private val WithinHops = p("\\bwithin\\s+([0-9]{1,3})\\s+(?:hops?|steps?)\\b")
  private val IdToken = p("\\b(?:orcid:[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{3}[0-9X]|" +
    "sc-researcher:[a-z0-9]+(?:-[a-z0-9]+)*-v[1-9][0-9]*:[0-9a-f]{64})")

  /** A run of title-case words (or initials) separated by single spaces. */
  private val TitleWord = "(?:\\p{Lu}\\p{Ll}[\\p{L}'’\\-]*|\\p{Lu}\\.)"
  private val TitleRun = p(s"$TitleWord(?: (?:$TitleWord|of|for|and|de|van|von|der|da|la))*")
  private val Quoted = p("[\"“]([^\"”]{1,300})[\"”]")
  private val NameGrammar = p("\\p{L}[\\p{L}.'’\\-]*(?: \\p{L}[\\p{L}.'’\\-]*){1,5}")
  private val FilterGrammar = p("[\\p{L}\\p{N}][\\p{L}\\p{N}'’\\- ]{0,299}")
  private val TopicCue = p(
    "\\b(?:working on|work on|works on|research on|researching|about|in the area of|" +
      "in the field of|on the topic of|topic|topics)\\s+([\\p{L}\\p{N}][\\p{L}\\p{N}'’\\- ]{1,200})"
  )
  private val TopicStop = p(
    "\\s(?:between|since|from|during|in|at|and who|who|which|that|with|by|for|or|compared|" +
      "versus|vs)\\s|\\s(?:in|during|since)$"
  )

  private val ConnectorWords = Set("of", "for", "and", "de", "van", "von", "der", "da", "la")

  /** A person reference after a cue: up to six words (cut later at a boundary word). */
  private val Ref = "((?:[\\p{L}][\\p{L}\\p{M}.'’\\-]*)(?:\\s+[\\p{L}][\\p{L}\\p{M}.'’\\-]*){0,5})?"
  private def ci(s: String): Pattern =
    Pattern.compile(s, Pattern.UNICODE_CHARACTER_CLASS | Pattern.CASE_INSENSITIVE)

  /** The person cues; each group is one person reference. */
  private val PersonCues: Vector[Pattern] = Vector(
    ci(s"\\b(?:co-?authors?|collaborators?|collaborations|communit(?:y|ies)) of\\s*$Ref"),
    ci(s"\\b(?:worked|collaborated|co-?authored|published) with\\s*$Ref"),
    ci(s"\\bbetween\\s+(?![0-9])$Ref\\s+and\\s+(?![0-9])$Ref"),
    ci(s"\\bdoes\\s+$Ref\\s+have\\b"),
    ci(s"\\b(?:has|have|did)\\s+$Ref\\s+(?:co-?authored|collaborated|worked|published)\\b"),
    ci(s"\\bwhat (?:does|did)\\s+$Ref\\s+(?:work|research|study)"),
    ci(s"\\b(?:research|work|works|publications|papers|career|expertise|contributions) of\\s*$Ref"),
    ci(s"\\b(?:what|who)\\s+(?:is|was|are|were)\\s+$Ref\\s+known for\\b"),
    ci(s"\\b(?:is|was)\\s+$Ref\\s+known for\\b")
  )

  /**
   * The "about" cues ("tell me about X", "what about X", "about X"). "about" is also the topic cue
   * ("papers about graph databases"), so a reference after it is read as a person only when it is a
   * single word: that word becomes an unparsed name and the workflow abstains (fail-safe, also for
   * a one-word topic such as "about clustering"). A multi-word lowercase reference stays a topic (a
   * title-case one is read as a name by the title-case rule).
   */
  private val AboutCues: Vector[Pattern] = Vector(
    ci(s"\\b(?:tell (?:me|us) (?:more )?about|what about|how about|talk about|know about|" +
      s"information about|details about|anything about|something about|about)\\s+$Ref")
  )

  /** A possessive person reference before a cue word; the reference is read backwards. */
  private val PossessiveCue = ci(
    "((?:[\\p{L}][\\p{L}\\p{M}.\\-]*\\s+){0,5}[\\p{L}][\\p{L}\\p{M}.\\-]*)['’]s\\s+" +
      "(?:co-?authors?|collaborators?|collaborations|communit(?:y|ies)|papers|publications|" +
      "teams?|research)\\b"
  )

  /** Words that end a person reference (function words, verbs and measure words). */
  private val BoundaryWords: Set[String] = Set(
    "at",
    "in",
    "on",
    "of",
    "for",
    "during",
    "since",
    "between",
    "from",
    "to",
    "until",
    "and",
    "or",
    "with",
    "without",
    "about",
    "who",
    "whom",
    "which",
    "that",
    "have",
    "has",
    "had",
    "work",
    "works",
    "worked",
    "working",
    "research",
    "researches",
    "study",
    "studies",
    "change",
    "changed",
    "compare",
    "compared",
    "over",
    "before",
    "after",
    "by",
    "as",
    "is",
    "are",
    "was",
    "were",
    "be",
    "been",
    "do",
    "does",
    "did",
    "within",
    "through",
    "reach",
    "reached",
    "publish",
    "published",
    "coauthor",
    "coauthored",
    "co-author",
    "co-authored",
    "collaborate",
    "collaborated",
    "connected",
    "linked",
    "path",
    "paths",
    "team",
    "teams",
    "largest",
    "rank",
    "ranks",
    "ranked",
    "most",
    "more",
    "than",
    "versus",
    "vs",
    "like",
    "directly",
    "together",
    "ever",
    "also",
    "both",
    "the",
    "a",
    "an",
    "her",
    "his",
    "their",
    "its",
    "via",
    "hops",
    "hop",
    "steps",
    "who",
    "what",
    "which",
    "how",
    "many",
    "much",
    "are",
    "list",
    "show",
    "name",
    "tell",
    "me",
    "give",
    "find",
    "explain",
    "describe"
  )

  /** Single words after an "about" cue that name a subject, not a person. */
  private val AboutNotPeople: Set[String] = Set(
    "collaboration",
    "collaborations",
    "coauthorship",
    "coauthorships",
    "research",
    "topic",
    "topics",
    "path",
    "paths",
    "component",
    "components",
    "team",
    "teams",
    "ranking",
    "rankings",
    "bridge",
    "bridges",
    "metric",
    "metrics",
    "evidence",
    "that",
    "what",
    "how",
    "why",
    "which",
    "who",
    "whom",
    "whose",
    "everything",
    "anything",
    "something",
    "nothing"
  )

  /** Leading words that are not part of a name. */
  private val Determiners: Set[String] =
    Set("the", "a", "an", "her", "his", "their", "its", "my", "our", "dr", "dr.", "prof", "prof.")

  /** References that are not a particular person. */
  private val NotPeople: Set[String] = Set(
    "researchers",
    "researcher",
    "people",
    "person",
    "someone",
    "anyone",
    "everyone",
    "everybody",
    "anybody",
    "somebody",
    "them",
    "him",
    "her",
    "me",
    "us",
    "you",
    "it",
    "this",
    "these",
    "those",
    "whom",
    "others",
    "other",
    "each",
    "all",
    "any",
    "authors",
    "author",
    "coauthors",
    "collaborators",
    "scientists",
    "members",
    "groups",
    "communities",
    "community",
    "teams",
    "institutions",
    "papers",
    "works",
    "publications"
  )

  private def trimRun(run: String): String = {
    val ws = run.split(' ').toVector
    ws.reverse.dropWhile(ConnectorWords.contains).reverse.mkString(" ")
  }

  val InstitutionWords: Set[String] = Set(
    "University",
    "Universität",
    "Université",
    "Universidad",
    "Institute",
    "Institut",
    "Laboratory",
    "Laboratories",
    "Lab",
    "Labs",
    "Center",
    "Centre",
    "College",
    "School",
    "Academy",
    "Hospital",
    "Foundation",
    "Corporation",
    "Inc."
  )

  /** Title-case words that start questions or name measures; never part of a person's name. */
  val StopWords: Set[String] = Set(
    "Who",
    "What",
    "Which",
    "Where",
    "When",
    "Why",
    "How",
    "Is",
    "Are",
    "Was",
    "Were",
    "Does",
    "Do",
    "Did",
    "Has",
    "Have",
    "Can",
    "Could",
    "Should",
    "Would",
    "Will",
    "Compare",
    "Show",
    "List",
    "Find",
    "Give",
    "Tell",
    "Explain",
    "Describe",
    "Rank",
    "Top",
    "The",
    "In",
    "Between",
    "From",
    "Since",
    "Among",
    "Within",
    "And",
    "Or",
    "Of",
    "For",
    "With",
    "Me",
    "Please",
    "Ignore",
    "Return",
    "System",
    "Researcher",
    "Researchers"
  )

  private val Bridge = p("\\bbridg(?:e|es|ing)\\b|\\bbroker|\\bbetweenness\\b|\\bstructural hole")
  private val Community = p("\\bcommunit(?:y|ies)\\b")
  private val Component =
    p("\\bcomponents?\\b|\\bsame (?:connected )?(?:cluster|part of the graph)")
  private val PathCue = p(
    "\\bpaths?\\b|\\bshortest\\b|\\bconnected to\\b|\\bconnected\\b|\\bdegrees? of separation\\b|" +
      "\\bhops?\\b|\\bchain of co-?authors?\\b|\\blinked\\b"
  )
  private val Direct = p(
    "\\bco-?authors? of\\b|\\bcollaborators? of\\b|\\bworked with\\b|\\bcollaborated with\\b|" +
      "\\bco-?authored with\\b|\\bpublished with\\b|\\bdirect (?:co-?authors?|collaborators?)\\b|" +
      "\\bwho (?:has|have|did) .{0,60}(?:co-?author|collaborat)|\\b(?:list|show|name) .{0,40}" +
      "(?:co-?authors?|collaborators?)\\b|'s (?:co-?authors?|collaborators?)\\b"
  )
  private val TeamSize = p(
    "\\bteam sizes?\\b|\\blargest teams?\\b|\\bbiggest teams?\\b|\\bmaximum team\\b|" +
      "\\bmost co-?authors on (?:a|one) (?:single )?paper\\b|\\blargest (?:author|collaboration) " +
      "(?:team|group)s?\\b|\\bbiggest paper\\b"
  )
  private val AverageTeam = p("\\baverage (?:team|number of co-?authors|co-?authors)")
  private val RankingCue = p(
    "\\bmost\\b|\\btop\\b|\\brank(?:ed|ing|s)?\\b|\\bhighest\\b|\\bleading\\b|\\bstrongest\\b|\\bbroadest\\b|" +
      "\\blargest\\b|\\bbiggest\\b|\\bhow many\\b|\\bnumber of\\b|\\bcount\\b"
  )
  private val Breadth = p(
    "\\bdistinct co-?authors?\\b|\\bdifferent co-?authors?\\b|\\bmost co-?authors\\b|" +
      "\\bmost collaborators\\b|\\bbroadest\\b|\\bbreadth\\b|\\bhow many co-?authors\\b|" +
      "\\bnumber of co-?authors\\b|\\bunique co-?authors?\\b|\\bmost connected\\b|\\bbest connected\\b"
  )
  private val Intensity = p(
    "\\brepeated collaborations?\\b|\\bstrongest collaborations?\\b|\\bintensity\\b|\\bintense\\b|" +
      "\\bweighted degree\\b|\\bstrongest repeated\\b|\\bmost joint\\b"
  )
  private val Publications = p(
    "\\bmost (?:publications|papers)\\b|\\bmost prolific\\b|\\bpublication counts?\\b|" +
      "\\bhow many (?:publications|papers)\\b|\\bnumber of (?:publications|papers)\\b"
  )
  private val Occurrences = p("\\bco-?author occurrences\\b|\\btotal co-?authors?\\b")
  private val Coreness = p("\\bcoreness\\b|\\bk-core\\b|\\bcore number\\b")
  private val Temporal = p(
    "\\bchanged?\\b|\\bover time\\b|\\btrends?\\b|\\bgrow(?:n|th)?\\b|\\bdeclin|\\bevolv|" +
      "\\bbefore and after\\b|\\bacross (?:the )?windows\\b"
  )
  private val Semantic = p(
    "\\bwhy\\b|\\bexplain\\b|\\bdescribe\\b|\\bresearch (?:areas?|interests?|themes?)\\b|" +
      "\\bwhat (?:does|do|did) .{0,80}(?:work|research|study)|\\bknown for\\b|\\bsummar|" +
      "\\bwhat (?:is|are) .{0,80}about\\b"
  )

  /**
   * The keyword rules. `people` is the number of named researchers and IDs. Bridge cues select
   * BRIDGE_RANKING with BRIDGE_SCORE; ranking, "how many" and team-size cues select
   * RESEARCHER_RANKING (or MAXIMUM_TEAM_SIZE) with the measure the question names; without a named
   * measure there is no ranking (there is no universal ranking formula). Path cues need two
   * researchers; direct-coauthor cues need one. Two windows imply TEMPORAL_COMPARISON. A plan with
   * no other operation explains (SEMANTIC_EXPLANATION).
   */
  def classify(
      lower: String,
      people: Int,
      windows: Int,
      hasTopic: Boolean,
      hasInstitution: Boolean
  ): Classification = {
    val ops = Vector.newBuilder[QueryOperation]
    val bridge = Bridge.in(lower)
    val team = TeamSize.in(lower) || AverageTeam.in(lower)
    val metric: Option[CollaborationMetric] =
      if (bridge) Some(CollaborationMetric.BridgeScore)
      else if (AverageTeam.in(lower)) Some(CollaborationMetric.AverageCoauthorsPerPaper)
      else if (team) Some(CollaborationMetric.MaximumCoauthorsOnOnePaper)
      else if (Coreness.in(lower)) Some(CollaborationMetric.Coreness)
      else if (Intensity.in(lower)) Some(CollaborationMetric.WeightedDegree)
      else if (Publications.in(lower)) Some(CollaborationMetric.PublicationCount)
      else if (Occurrences.in(lower)) Some(CollaborationMetric.TotalCoauthorOccurrences)
      else if (Breadth.in(lower)) Some(CollaborationMetric.DistinctCoauthorCount)
      else None
    val ranking = metric.isDefined && (RankingCue.in(lower) || bridge || team || people > 0)
    if (bridge) ops += QueryOperation.BridgeRanking
    if (team) ops += QueryOperation.MaximumTeamSize
    if (ranking && !bridge && !team) ops += QueryOperation.ResearcherRanking
    val path = PathCue.in(lower) && people >= 2
    if (path) ops += QueryOperation.ShortestPath
    if (Direct.in(lower) && people >= 1) ops += QueryOperation.DirectCoauthors
    if (Component.in(lower)) ops += QueryOperation.ComponentLookup
    if (Community.in(lower)) ops += QueryOperation.CommunityComparison
    if (windows >= 2 || (Temporal.in(lower) && people + (if (ranking) 1 else 0) >= 1))
      ops += QueryOperation.TemporalComparison
    if (hasTopic) ops += QueryOperation.TopicFilter
    if (hasInstitution) ops += QueryOperation.InstitutionFilter
    val chosen = ops.result().distinct
    val semanticOnly = chosen.forall(o =>
      o == QueryOperation.TopicFilter || o == QueryOperation.InstitutionFilter
    )
    val withSemantic =
      if (Semantic.in(lower) || semanticOnly) chosen :+ QueryOperation.SemanticExplanation
      else chosen
    Classification(withSemantic.distinct, if (ranking) metric else None)
  }

  def show(w: TimeWindow): String = s"${w.startYear}-${w.endYear}"
}
