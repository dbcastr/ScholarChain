package scholarchain.core.validation

import scholarchain.core.ids.{
  ContentHash,
  IdOrdering,
  RunId,
  SnapshotDate,
  UnicodeText,
  VersionLabel
}

/** One validation failure. `code` is a stable machine-readable value from [[ViolationCode]]. */
final case class Violation(path: String, code: String, message: String)

/** Stable violation codes. Consumers match on these, never on messages. */
object ViolationCode {
  val MissingProvenance = "MISSING_PROVENANCE"
  val NullField = "NULL_FIELD"
  val UnsupportedSchemaVersion = "UNSUPPORTED_SCHEMA_VERSION"
  val MalformedId = "MALFORMED_ID"
  val IdMismatch = "ID_MISMATCH"
  val ConfidenceOutOfRange = "CONFIDENCE_OUT_OF_RANGE"
  val NonFiniteNumber = "NON_FINITE_NUMBER"
  val UnorderedPair = "UNORDERED_PAIR"
  val SelfPair = "SELF_PAIR"
  val InvalidTimeWindow = "INVALID_TIME_WINDOW"
  val EmptyField = "EMPTY_FIELD"
  val InvalidValue = "INVALID_VALUE"
  val Inconsistent = "INCONSISTENT"
  val DuplicateValue = "DUPLICATE_VALUE"

  /** A set-valued field that is not in canonical (IdOrdering-sorted) order. */
  val NonCanonicalOrder = "NON_CANONICAL_ORDER"
  val MissingEvidence = "MISSING_EVIDENCE"
  val MisplacedEvidence = "MISPLACED_EVIDENCE"
  val BoundExceeded = "BOUND_EXCEEDED"

  /** A state change that the record's transition rules do not allow (for example a query job). */
  val InvalidTransition = "INVALID_TRANSITION"

  /**
   * A string anywhere in a record (field, option, collection element, map key or value, nested
   * record) contains an unpaired UTF-16 surrogate and so has no UTF-8 encoding.
   */
  val MalformedUnicode = "MALFORMED_UNICODE"
}

/** Validation type class. `schemaVersions` is the supported set for versioned top-level records. */
trait Validator[A] {
  def schemaVersions: Set[String]
  def validate(a: A): Vector[Violation]
}

object Validator {
  def apply[A](supported: Set[String])(f: A => Vector[Violation]): Validator[A] =
    new Validator[A] {
      val schemaVersions: Set[String] = supported
      def validate(a: A): Vector[Violation] = f(a)
    }

  def validate[A](a: A)(implicit v: Validator[A]): Vector[Violation] = v.validate(a)

  def isValid[A](a: A)(implicit v: Validator[A]): Boolean = v.validate(a).isEmpty
}

/**
 * Finds null references anywhere inside a record tree (case classes, collections, options). JSON
 * `null` in a non-optional position decodes to a JVM null; this scan turns that into a violation.
 */
object NullScan {
  def find(value: Any, path: String): Vector[String] = value match {
    case null => Vector(path)
    case o: Option[?] => o.toVector.flatMap(v => find(v, path))
    case m: Map[?, ?] =>
      m.toVector.flatMap { case (k, v) =>
        find(k, s"$path{key}") ++ find(v, s"$path[$k]")
      }
    case it: Iterable[?] =>
      it.toVector.zipWithIndex.flatMap { case (v, i) => find(v, s"$path[$i]") }
    case p: Product =>
      (0 until p.productArity).toVector.flatMap(i => find(p.productElement(i), s"$path.$i"))
    case _ => Vector.empty
  }
}

/**
 * Finds strings that are not well-formed Unicode (see [[UnicodeText]]) anywhere inside a record
 * tree. Paths use the same `Prefix.index` form as [[NullScan]]; map keys are reported at
 * `path{key}` and values at `path[i]` (the entry's position in IdOrdering of keys, which does not
 * depend on hash-map iteration order and so is the same across compilers and runs, and the path
 * itself never quotes the malformed text). Returns (path, offending UTF-16 index) pairs.
 */
object TextScan {
  def find(value: Any, path: String): Vector[(String, Int)] = value match {
    case null => Vector.empty
    case s: String =>
      val i = UnicodeText.firstUnpairedSurrogate(s)
      if (i < 0) Vector.empty else Vector(path -> i)
    case o: Option[?] => o.toVector.flatMap(v => find(v, path))
    case m: Map[?, ?] =>
      val entries = m.toVector.sortBy { case (k, _) => String.valueOf(k) }(IdOrdering)
      entries.zipWithIndex.flatMap { case ((k, v), i) =>
        find(k, s"$path{key}[$i]") ++ find(v, s"$path[$i]")
      }
    case it: Iterable[?] =>
      it.toVector.zipWithIndex.flatMap { case (v, i) => find(v, s"$path[$i]") }
    case p: Product =>
      (0 until p.productArity).toVector.flatMap(i => find(p.productElement(i), s"$path.$i"))
    case _ => Vector.empty
  }
}

/** Mutable accumulator used inside validators. Not shared across threads. */
final class Checks {
  private val buf = Vector.newBuilder[Violation]

  def fail(path: String, code: String, message: String): Unit = {
    buf += Violation(path, code, message)
    ()
  }

  def check(cond: Boolean, path: String, code: String, message: => String): Unit =
    if (!cond) fail(path, code, message)

  def add(vs: Vector[Violation]): Unit = {
    buf ++= vs
    ()
  }

  def schema(path: String, value: String, supported: Set[String]): Unit =
    check(
      supported.contains(value),
      path,
      ViolationCode.UnsupportedSchemaVersion,
      s"unsupported schema version '$value' (supported: ${supported.toVector.sorted.mkString(", ")})"
    )

  def id(path: String, value: String, valid: String => Boolean, kind: String): Unit =
    check(valid(value), path, ViolationCode.MalformedId, s"malformed $kind ID '$value'")

  def optId(path: String, value: Option[String], valid: String => Boolean, kind: String): Unit =
    value.foreach(v => id(path, v, valid, kind))

  def ids(path: String, values: Vector[String], valid: String => Boolean, kind: String): Unit =
    values.zipWithIndex.foreach { case (v, i) => id(s"$path[$i]", v, valid, kind) }

  def distinct(path: String, values: Vector[String]): Unit =
    check(
      values.distinct.size == values.size,
      path,
      ViolationCode.DuplicateValue,
      "duplicate values"
    )

  /**
   * A set-valued field must be in canonical form: distinct (else DUPLICATE_VALUE) and sorted
   * ascending by IdOrdering (else NON_CANONICAL_ORDER), exactly as `IdOrdering.canonicalSet`
   * produces, so equal sets have one serialization.
   */
  def canonicalSet(path: String, values: Vector[String]): Unit =
    if (values.distinct.size != values.size)
      fail(path, ViolationCode.DuplicateValue, "duplicate values")
    else
      check(
        values == IdOrdering.canonicalSet(values),
        path,
        ViolationCode.NonCanonicalOrder,
        "values must be sorted ascending by Unicode code point"
      )

  def nonBlank(path: String, value: String): Unit =
    check(value.trim.nonEmpty, path, ViolationCode.EmptyField, "must not be blank")

  def version(path: String, value: String): Unit =
    check(
      VersionLabel.isValid(value),
      path,
      ViolationCode.InvalidValue,
      s"'$value' is not a version label like name-v1"
    )

  def window(path: String, start: Int, end: Int): Unit = {
    check(
      start <= end,
      path,
      ViolationCode.InvalidTimeWindow,
      s"start year $start exceeds end year $end"
    )
    year(s"$path.start", start)
    year(s"$path.end", end)
  }

  def year(path: String, y: Int): Unit =
    check(y >= 1 && y <= 9999, path, ViolationCode.InvalidValue, s"year $y outside 1..9999")

  def finite(path: String, d: Double): Unit =
    check(!d.isNaN && !d.isInfinite, path, ViolationCode.NonFiniteNumber, s"$d is not finite")

  def confidence(path: String, d: Double): Unit =
    if (d.isNaN || d.isInfinite) finite(path, d)
    else
      check(
        d >= 0.0 && d <= 1.0,
        path,
        ViolationCode.ConfidenceOutOfRange,
        s"confidence $d outside [0, 1]"
      )

  def nonNegative(path: String, n: Long): Unit =
    check(n >= 0, path, ViolationCode.InvalidValue, s"$n is negative")

  def result: Vector[Violation] = buf.result()
}

object Checks {

  /**
   * Standard entry point for a versioned top-level record: rejects null provenance, then any null
   * field, then runs the record-specific body.
   */
  def record[A <: Product](a: A, provenance: AnyRef, provenancePath: String = "provenance")(
      body: Checks => Unit
  ): Vector[Violation] =
    if (a == null) Vector(Violation("", ViolationCode.NullField, "record is null"))
    else if (provenance == null)
      Vector(Violation(provenancePath, ViolationCode.MissingProvenance, "provenance is missing"))
    else structure(a)(body)

  /**
   * Null scan, then the well-formed-Unicode scan, then the body. For records whose provenance is
   * checked by the body itself.
   *
   * Text rule (every core record, every string at any depth): a string containing an unpaired
   * UTF-16 surrogate is rejected with MALFORMED_UNICODE. Like a null, it short-circuits the body,
   * so no body violation message ever quotes malformed text. The violation message names only the
   * UTF-16 index, never the text.
   */
  def structure[A <: Product](a: A)(body: Checks => Unit): Vector[Violation] =
    if (a == null) Vector(Violation("", ViolationCode.NullField, "record is null"))
    else {
      val nulls = NullScan.find(a, a.productPrefix)
      if (nulls.nonEmpty)
        nulls.map(p => Violation(p, ViolationCode.NullField, "null value in a required field"))
      else {
        val malformed = TextScan.find(a, a.productPrefix)
        if (malformed.nonEmpty)
          malformed.map { case (p, i) =>
            Violation(
              p,
              ViolationCode.MalformedUnicode,
              s"unpaired UTF-16 surrogate at index $i; text must be well-formed Unicode"
            )
          }
        else {
          val c = new Checks
          body(c)
          c.result
        }
      }
    }

  def isRunId(s: String): Boolean = RunId.isValid(s)
  def isContentHash(s: String): Boolean = ContentHash.isValid(s)
  def isSnapshotDate(s: String): Boolean = SnapshotDate.isValid(s)
}
