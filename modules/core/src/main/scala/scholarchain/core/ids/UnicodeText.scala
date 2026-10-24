package scholarchain.core.ids

/**
 * Well-formed Unicode check shared by identifier normalizers and record validation.
 *
 * A JVM `String` is a sequence of UTF-16 code units. It is a Unicode string only when every high
 * surrogate (U+D800..U+DBFF) is immediately followed by a low surrogate (U+DC00..U+DFFF) and no low
 * surrogate appears without a preceding high surrogate. UTF-8 (the encoding of every persisted
 * ScholarChain contract: Hadoop `Text`, S3 objects, DynamoDB strings) cannot represent an unpaired
 * surrogate; Java's encoder silently replaces it with `?`. Core therefore rejects such strings
 * instead of writing them.
 */
object UnicodeText {

  /** Index of the first unpaired surrogate in `s`, or -1 when `s` is well-formed. */
  def firstUnpairedSurrogate(s: String): Int = {
    var i = 0
    while (i < s.length) {
      val c = s.charAt(i)
      if (Character.isHighSurrogate(c)) {
        if (i + 1 < s.length && Character.isLowSurrogate(s.charAt(i + 1))) i += 2
        else return i
      } else if (Character.isLowSurrogate(c)) return i
      else i += 1
    }
    -1
  }

  /** True when `s` contains no unpaired UTF-16 surrogate (so it has an exact UTF-8 encoding). */
  def isWellFormed(s: String): Boolean = firstUnpairedSurrogate(s) < 0
}
