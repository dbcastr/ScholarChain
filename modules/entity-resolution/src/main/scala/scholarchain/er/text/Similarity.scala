package scholarchain.er.text

/** String and set similarity measures used by the feature functions. All results are in [0, 1]. */
object Similarity {

  /** |a ∩ b| / |a ∪ b|; 0 when both are empty. */
  def jaccard[A](a: Set[A], b: Set[A]): Double =
    if (a.isEmpty && b.isEmpty) 0.0
    else (a intersect b).size.toDouble / (a union b).size.toDouble

  /** Jaro similarity over code points. */
  def jaro(s: String, t: String): Double = {
    val a = s.codePoints().toArray
    val b = t.codePoints().toArray
    if (a.isEmpty && b.isEmpty) 1.0
    else if (a.isEmpty || b.isEmpty) 0.0
    else {
      val window = math.max(0, math.max(a.length, b.length) / 2 - 1)
      val am = new Array[Boolean](a.length)
      val bm = new Array[Boolean](b.length)
      var matches = 0
      var i = 0
      while (i < a.length) {
        val lo = math.max(0, i - window)
        val hi = math.min(b.length - 1, i + window)
        var j = lo
        var found = false
        while (!found && j <= hi) {
          if (!bm(j) && a(i) == b(j)) {
            am(i) = true
            bm(j) = true
            matches += 1
            found = true
          }
          j += 1
        }
        i += 1
      }
      if (matches == 0) 0.0
      else {
        var k = 0
        var transpositions = 0
        i = 0
        while (i < a.length) {
          if (am(i)) {
            while (!bm(k)) k += 1
            if (a(i) != b(k)) transpositions += 1
            k += 1
          }
          i += 1
        }
        val m = matches.toDouble
        (m / a.length + m / b.length + (m - transpositions / 2.0) / m) / 3.0
      }
    }
  }

  /** Jaro-Winkler with the standard prefix scale 0.1 and a prefix of at most four code points. */
  def jaroWinkler(s: String, t: String): Double = {
    val j = jaro(s, t)
    val a = s.codePoints().toArray
    val b = t.codePoints().toArray
    var prefix = 0
    while (prefix < 4 && prefix < a.length && prefix < b.length && a(prefix) == b(prefix))
      prefix += 1
    math.min(1.0, j + prefix * 0.1 * (1.0 - j))
  }
}
