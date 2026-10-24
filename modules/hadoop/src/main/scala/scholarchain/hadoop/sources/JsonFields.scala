package scholarchain.hadoop.sources

/** Null-safe accessors over parsed JSON (ujson). Absent and JSON null are both `None`. */
object JsonFields {
  def field(v: ujson.Value, k: String): Option[ujson.Value] =
    v.objOpt.flatMap(_.get(k)).filter(_ != ujson.Null)

  def path(v: ujson.Value, ks: String*): Option[ujson.Value] =
    ks.foldLeft(Option(v))((acc, k) => acc.flatMap(field(_, k)))

  def str(v: ujson.Value, ks: String*): Option[String] =
    path(v, ks*).flatMap(_.strOpt).map(_.trim).filter(_.nonEmpty)

  def arr(v: ujson.Value, ks: String*): Vector[ujson.Value] =
    path(v, ks*).flatMap(_.arrOpt).map(_.toVector.filter(_ != ujson.Null)).getOrElse(Vector.empty)

  def strs(v: ujson.Value, ks: String*): Vector[String] =
    arr(v, ks*).flatMap(_.strOpt).map(_.trim).filter(_.nonEmpty)

  /** A whole-number JSON value as Int (JSON numbers are doubles; fractional values are None). */
  def int(v: ujson.Value, ks: String*): Option[Int] =
    path(v, ks*).flatMap(_.numOpt).filter(d => d == math.rint(d) && math.abs(d) < 1e9).map(_.toInt)

  def bool(v: ujson.Value, ks: String*): Option[Boolean] =
    path(v, ks*).flatMap(_.boolOpt)

  /** The JSON kind of a value, for reject messages. */
  def kind(v: ujson.Value): String = v match {
    case ujson.Str(_) => "a string"
    case ujson.Num(_) => "a number"
    case ujson.Bool(_) => "a boolean"
    case ujson.Obj(_) => "an object"
    case ujson.Arr(_) => "an array"
    case ujson.Null => "null"
  }

  /**
   * A typed whole-number field. Absent or null: `Right(None)`. A whole number below 1e9 in
   * magnitude: `Right(Some(n))`. Anything else (a string such as `"2020"`, a fractional or huge
   * number, an object, ...) is `Left(description)`, so the caller can report it instead of treating
   * a present value as absent.
   */
  def typedInt(v: ujson.Value, ks: String*): Either[String, Option[Int]] =
    path(v, ks*) match {
      case None => Right(None)
      case Some(ujson.Num(d)) if d == math.rint(d) && math.abs(d) < 1e9 => Right(Some(d.toInt))
      case Some(ujson.Num(d)) => Left(s"the number $d is not a whole number below 1e9")
      case Some(other) => Left(s"${kind(other)} where a number is required")
    }

  /**
   * A typed array field. Absent or null: `Right(empty)`. An array: its non-null elements. Anything
   * else (an object, a string, ...) is `Left(description)`.
   */
  def typedArr(v: ujson.Value, ks: String*): Either[String, Vector[ujson.Value]] =
    path(v, ks*) match {
      case None => Right(Vector.empty)
      case Some(ujson.Arr(xs)) => Right(xs.toVector.filter(_ != ujson.Null))
      case Some(other) => Left(s"${kind(other)} where an array is required")
    }
}

/**
 * Typed JSON accessors that report instead of guessing (policy: a present value is never treated as
 * absent without a reject). Absent keys and JSON `null` are absent and never reported. A present
 * value of the wrong JSON kind is reported once through `report(path, description)` and then
 * treated as absent; the caller turns the report into a reject (normally a WRONG_FIELD_TYPE value
 * reject, see [[RejectCollector.wrongType]]). Strings are trimmed; an empty or blank string is
 * absent.
 *
 * `at` is the JSON path of the object `v` (`""` for the record root); reported paths are `at.name`,
 * and array elements `at.name[i]` with `i` the index in the source array (nulls included), so a
 * path always names the offending value in the raw record.
 */
final class TypedFields(report: (String, String) => Unit) {
  import JsonFields.kind

  def pathOf(at: String, name: String): String = if (at.isEmpty) name else s"$at.$name"

  private def get(v: ujson.Value, name: String): Option[ujson.Value] =
    v.objOpt.flatMap(_.get(name)).filter(_ != ujson.Null)

  private def wrong(path: String, found: ujson.Value, wanted: String): Unit =
    report(path, s"${kind(found)} where $wanted is required")

  /** A string field. */
  def str(v: ujson.Value, at: String, name: String): Option[String] =
    get(v, name).flatMap {
      case ujson.Str(s) => Some(s.trim).filter(_.nonEmpty)
      case other => wrong(pathOf(at, name), other, "a string"); None
    }

  /** An object field. */
  def obj(v: ujson.Value, at: String, name: String): Option[ujson.Value] =
    get(v, name).flatMap {
      case o: ujson.Obj => Some(o)
      case other => wrong(pathOf(at, name), other, "an object"); None
    }

  /** An array field: its non-null elements with their paths. */
  def arr(v: ujson.Value, at: String, name: String): Vector[(ujson.Value, String)] =
    get(v, name) match {
      case None => Vector.empty
      case Some(ujson.Arr(xs)) =>
        val p = pathOf(at, name)
        xs.toVector.zipWithIndex.collect { case (x, i) if x != ujson.Null => (x, s"$p[$i]") }
      case Some(other) => wrong(pathOf(at, name), other, "an array"); Vector.empty
    }

  /** An array of objects; a non-object element is reported and skipped. */
  def objs(v: ujson.Value, at: String, name: String): Vector[(ujson.Value, String)] =
    arr(v, at, name).filter {
      case (_: ujson.Obj, _) => true
      case (other, p) => wrong(p, other, "an object"); false
    }

  /** An array of strings; a non-string element is reported and skipped; blank ones are absent. */
  def strs(v: ujson.Value, at: String, name: String): Vector[String] = strsAt(v, at, name).map(_._1)

  /**
   * [[strs]] with each string's element path (`at.name[i]`, `i` the index in the source array), so
   * a caller that rejects one element's value can name exactly that element.
   */
  def strsAt(v: ujson.Value, at: String, name: String): Vector[(String, String)] =
    arr(v, at, name).flatMap {
      case (ujson.Str(s), p) => Some(s.trim).filter(_.nonEmpty).map(_ -> p)
      case (other, p) => wrong(p, other, "a string"); None
    }
}
