package scholarchain.rag.text

import java.util.regex.Pattern

/** One place where a text states or appears to state an exact graph metric. */
final case class MetricFinding(kind: String, excerpt: String, offset: Int)

/**
 * The exact-metric rule for semantic text (`exact-metric-guard-v1`).
 *
 * Exact counts, shortest paths and their lengths, components, communities and their sizes, bridge
 * scores and k-core values come from the graph and metric stores, never from embedded text or
 * vector similarity. rag enforces this in three layers:
 *
 *   1. Render inputs carry no metric values at all (see `scholarchain.rag.render`): a template
 *      cannot print a count it never receives.
 *   2. [[checkRendered]]: in template text (literals masked) every digit run must be a year
 *      (exactly four digits, 1000..2999); template text never contains a count or a score.
 *   3. [[scan]]: any text (Spark summaries, abstracts, retrieved documents) is searched for a
 *      metric term next to a stand-alone number that is not a year. Units whose text has findings
 *      are refused by the embedding pipeline; retrieved text with findings is labelled in the
 *      semantic context, and every number in retrieved text is marked non-authoritative.
 *
 * Numbers inside identifiers (`run-<hex>`, `name-v1`, ORCID digits) are not stand-alone and are
 * ignored. A count that happens to look like a year (for example "2015 publications") is not
 * detected by [[scan]]; layer 1 and 2 still exclude it from rag renderings.
 */
object ExactMetricGuard {
  val PolicyVersion = "exact-metric-guard-v1"

  val NonYearNumber = "NON_YEAR_NUMBER_IN_TEMPLATE"
  val MetricStatement = "METRIC_STATEMENT"

  /** Terms that name a collaboration or graph measure (case-insensitive, whole words). */
  val MetricTerms: Vector[String] = Vector(
    "publications?",
    "papers?",
    "works?",
    "co-?authors?",
    "collaborators?",
    "collaborations?",
    "occurrences?",
    "teams?",
    "team size",
    "degree",
    "components?",
    "communit(?:y|ies)",
    "researchers",
    "members",
    "bridges?",
    "bridging",
    "betweenness",
    "centrality",
    "coreness",
    "k-core",
    "core number",
    "hops?",
    "path length",
    "joint",
    "edges?",
    "neighbou?rs?",
    "rank(?:ed|ing)?",
    "scores?"
  )

  private val Term = MetricTerms.mkString("(?:", "|", ")")
  private val Number = """(?<![\p{L}\p{N}_:/.\-])(\d+(?:[.,]\d+)?)(?![\p{L}\p{N}_:/\-])"""
  private val TermThenNumber =
    Pattern.compile(s"(?iu)\\b$Term\\b[^.;\\n]{0,40}?$Number")
  private val NumberThenTerm =
    Pattern.compile(s"(?iu)$Number[^.;\\n\\d]{0,16}?\\b$Term\\b")
  private val DigitRun = Pattern.compile("""\d+""")

  /** True for a year as templates and sources write it: four digits within 1000..2999. */
  def isYear(n: String): Boolean =
    n.length == 4 && n.forall(_.isDigit) && n.charAt(0) >= '1' && n.charAt(0) <= '2'

  private def excerpt(text: String, start: Int, end: Int): String =
    text.substring(math.max(0, start), math.min(text.length, end)).take(80)

  /** Metric statements in any text: a metric term next to a stand-alone non-year number. */
  def scan(text: String): Vector[MetricFinding] =
    if (text == null) Vector.empty
    else {
      val out = Vector.newBuilder[MetricFinding]
      Vector(TermThenNumber, NumberThenTerm).foreach { p =>
        val m = p.matcher(text)
        while (m.find()) {
          if (!isYear(m.group(1))) out +=
            MetricFinding(MetricStatement, excerpt(text, m.start(), m.end()), m.start())
        }
      }
      out.result().distinctBy(_.offset).sortBy(_.offset)
    }

  /**
   * Findings in a rendered text: non-year numbers in template text, plus metric statements in the
   * template text with every literal masked (a title such as "Top 10 bridges" is source data).
   */
  def checkRendered(r: RenderedText): Vector[MetricFinding] = {
    val masked = r.templateOnly
    val numbers = Vector.newBuilder[MetricFinding]
    val m = DigitRun.matcher(masked)
    while (m.find()) {
      if (!isYear(m.group())) numbers +=
        MetricFinding(NonYearNumber, excerpt(masked, m.start() - 20, m.end() + 20), m.start())
    }
    (numbers.result() ++ scan(masked)).sortBy(_.offset)
  }
}
