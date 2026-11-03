package scholarchain.rag.text

/** A half-open range `[start, end)` of UTF-16 indices into a rendered text. */
final case class Span(start: Int, end: Int)

/**
 * A text produced by a versioned template. `literalSpans` mark the parts copied from source records
 * (names, titles, venues, identifiers); everything else is template text, which may contain digits
 * only where the template wrote a year ([[TextBuilder.year]]). The exact-metric guard relies on
 * this split: a number inside a title is source data, a number in template text would be a claim.
 */
final case class RenderedText(templateId: String, text: String, literalSpans: Vector[Span]) {

  /** The text with every literal replaced by `#` characters (same length), for template checks. */
  def templateOnly: String = {
    val chars = text.toCharArray
    literalSpans.foreach(s => java.util.Arrays.fill(chars, s.start, s.end, '#'))
    new String(chars)
  }
}

/**
 * Builds one rendered text. Template text ([[fixed]]) is restricted to printable ASCII without
 * digits; numbers enter only as years ([[year]], 1000..2999); source values enter only as
 * already-normalized literals ([[literal]]), which are recorded as spans. A violation of these
 * rules is a programming error in a template, so it throws.
 */
final class TextBuilder(templateId: String) {
  private val sb = new java.lang.StringBuilder
  private val spans = Vector.newBuilder[Span]

  def fixed(s: String): TextBuilder = {
    require(
      s.forall(c => c >= ' ' && c <= '~' && !(c >= '0' && c <= '9')),
      s"template text must be printable ASCII without digits: '$s'"
    )
    sb.append(s)
    this
  }

  def year(y: Int): TextBuilder = {
    require(y >= 1000 && y <= 2999, s"year $y outside 1000..2999")
    sb.append(y)
    this
  }

  /** Appends a literal that has already passed [[TextNormalization.literal]]. */
  def literal(value: String): TextBuilder = {
    require(value.nonEmpty, "literal must be non-empty")
    val start = sb.length
    sb.append(value)
    spans += Span(start, sb.length)
    this
  }

  /** Appends `items` separated by `sep`, each item rendered by `f`. */
  def list[A](items: Vector[A], sep: String)(f: A => Unit): TextBuilder = {
    items.zipWithIndex.foreach { case (a, i) =>
      if (i > 0) { fixed(sep); () }
      f(a)
    }
    this
  }

  def build: RenderedText = RenderedText(templateId, sb.toString, spans.result())
}
