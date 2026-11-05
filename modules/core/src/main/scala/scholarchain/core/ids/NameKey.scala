package scholarchain.core.ids

import java.text.Normalizer
import java.util.Locale

/**
 * Researcher name lookup keys, formula `name-key-v1` (frozen by golden values in
 * NameKeyContractSuite). One function shared by the producer of the researcher name index (storage)
 * and its reader (rag), so a user-supplied name and an indexed display name meet on the same key. A
 * key is a lookup value only: it is never an identifier, never part of a stable ID, and never query
 * text.
 *
 * `of(name)`, in order:
 *   1. Reject (`None`) a null string or one that is not well-formed Unicode ([[UnicodeText]]).
 *   2. Fold: Unicode NFKD (compatibility forms: full-width, ligatures, mathematical alphanumerics,
 *      circled and superscript letters), then remove nonspacing marks (category Mn: diacritics) and
 *      format characters (category Cf: soft hyphen, ZWJ, ZWNJ, word joiner, BOM, bidi controls)
 *      without a trace. ZERO WIDTH SPACE (U+200B) is the one Cf exception: it becomes a space.
 *   3. Case: `toLowerCase`, `toUpperCase`, then `toLowerCase` again, all with `Locale.ROOT`: a
 *      locale-independent approximation of full case folding. `ß`, `ẞ` and `SS` all become `ss`
 *      (lowering first is what folds `ẞ`, whose upper case is itself), dotless `ı` becomes `i`, and
 *      Greek sigma follows Java's final-sigma rule (`ς` at the end of a word, `σ` elsewhere,
 *      whichever was typed). Then fold (step 2) again, because case mapping can emit decomposable
 *      characters or combining marks (`ǰ` upper-cases to `J` + U+030C).
 *   4. Words: a code point is a word character when it is a letter (`Character.isLetter`), a
 *      decimal digit (`Character.isDigit`), or a spacing combining mark (category Mc, for example
 *      Devanagari vowel signs). Every other code point (whitespace of any kind, punctuation,
 *      hyphens, apostrophes, symbols, controls, enclosing marks) is a separator. The
 *      apostrophe-like modifier letters U+02BB and U+02BC are separators too, like `'` and U+2019.
 *      Runs of separators become one ASCII space; leading and trailing separators are removed.
 *   5. A trailing dblp homonym suffix, a final word of exactly four ASCII digits after at least one
 *      other word (`wei zhang 0001`), is removed, repeatedly, so `of` is idempotent. Full-width
 *      digits were already folded in step 2.
 *   6. An empty result is `None`.
 *
 * Deliberate non-goals: cross-script confusables (Cyrillic `а` U+0430 versus Latin `a`) are not
 * merged, since UTS #39 skeletons are not available in the JDK and merging scripts could join
 * distinct names; the result differs only when the JDK's Unicode tables differ for the characters
 * involved.
 */
object NameKey {
  val Version = "name-key-v1"

  private val ZeroWidthSpace = 0x200b
  private val ModifierTurnedComma = 0x02bb
  private val ModifierApostrophe = 0x02bc

  def of(name: String): Option[String] =
    if (name == null || !UnicodeText.isWellFormed(name)) None
    else {
      val cased =
        fold(name).toLowerCase(Locale.ROOT).toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT)
      val key = stripHomonymSuffix(words(fold(cased)))
      if (key.isEmpty) None else Some(key)
    }

  /** True when `key` is a valid `name-key-v1` key: non-empty and `of(key) == Some(key)`. */
  def isKey(key: String): Boolean = key != null && key.nonEmpty && of(key).contains(key)

  /** NFKD, then Mn and Cf removed, with U+200B turned into a space. */
  private def fold(s: String): String = {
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
    sb.toString
  }

  private def isWordChar(cp: Int): Boolean =
    cp != ModifierTurnedComma && cp != ModifierApostrophe &&
      (Character.isLetter(cp) || Character.isDigit(cp) ||
        Character.getType(cp) == Character.COMBINING_SPACING_MARK)

  /** Word characters kept, separator runs collapsed to one ASCII space, ends trimmed. */
  private def words(s: String): String = {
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

  /** Removes trailing four-ASCII-digit words while at least one other word remains. */
  @scala.annotation.tailrec
  private def stripHomonymSuffix(key: String): String = {
    val space = key.lastIndexOf(' ')
    if (space <= 0) key
    else {
      val last = key.substring(space + 1)
      if (last.length == 4 && last.forall(c => c >= '0' && c <= '9'))
        stripHomonymSuffix(key.substring(0, space))
      else key
    }
  }
}
