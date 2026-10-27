package scholarchain.core.json

import scala.util.control.NonFatal

import scholarchain.core.ids.IdOrdering
import scholarchain.core.validation.{Validator, Violation, ViolationCode}
import upickle.default.{read, readwriter, write, ReadWriter, Reader, Writer}

/**
 * Codecs for map-valued fields. Maps are written as JSON objects with keys sorted by IdOrdering, so
 * the bytes never depend on hash-map iteration order and stay identical across compilers, JVM
 * runtimes, and runs. Record companions import these explicitly.
 */
object MapCodecs {
  implicit val sortedStringMapRW: ReadWriter[Map[String, String]] =
    readwriter[ujson.Value].bimap[Map[String, String]](
      m => sortedObj(m.toVector.map { case (k, v) => k -> (ujson.Str(v): ujson.Value) }),
      v => v.obj.toVector.map { case (k, x) => k -> x.str }.toMap
    )

  implicit val sortedDoubleMapRW: ReadWriter[Map[String, Double]] =
    readwriter[ujson.Value].bimap[Map[String, Double]](
      m => sortedObj(m.toVector.map { case (k, v) => k -> (ujson.Num(v): ujson.Value) }),
      v => v.obj.toVector.map { case (k, x) => k -> x.num }.toMap
    )

  private def sortedObj(entries: Vector[(String, ujson.Value)]): ujson.Value = {
    val obj = ujson.Obj()
    entries.sortBy(_._1)(IdOrdering).foreach { case (k, v) => obj.value.update(k, v) }
    obj
  }
}

/** Why decoding or encoding a record failed. */
sealed abstract class CodecError extends Product with Serializable {
  def violations: Vector[Violation]
}
object CodecError {

  /** Not JSON, wrong JSON shape, unknown key, missing key, or unknown enum value. */
  final case class Malformed(message: String) extends CodecError {
    def violations: Vector[Violation] = Vector(Violation("", "MALFORMED_JSON", message))
  }

  /** Well-formed JSON whose record violates the contract. */
  final case class Invalid(violations: Vector[Violation]) extends CodecError
}

/**
 * The single entry point for contract JSON. Decoding checks the schema version before the typed
 * read (so an unsupported version is reported as such, not as a shape error), reads strictly
 * (unknown keys rejected), and then validates. Encoding validates before writing.
 */
object CoreJson {

  def decode[A](json: String)(implicit r: Reader[A], v: Validator[A]): Either[CodecError, A] =
    parse(json).flatMap(value => decodeValue[A](value))

  def decodeValue[A](
      value: ujson.Value
  )(implicit r: Reader[A], v: Validator[A]): Either[CodecError, A] =
    schemaCheck(value, v.schemaVersions).flatMap { _ =>
      val typed =
        try Right(read[A](value))
        catch { case NonFatal(e) => Left(CodecError.Malformed(describe(e))) }
      typed.flatMap { a =>
        val vs = v.validate(a)
        if (vs.isEmpty) Right(a) else Left(CodecError.Invalid(vs))
      }
    }

  def encode[A](a: A)(implicit w: Writer[A], v: Validator[A]): Either[CodecError, String] = {
    val vs = v.validate(a)
    if (vs.isEmpty) Right(write(a)) else Left(CodecError.Invalid(vs))
  }

  /** Writes without validation. For tests and diagnostics only; producers use `encode`. */
  def writeUnchecked[A](a: A)(implicit w: Writer[A]): String = write(a)

  private def parse(json: String): Either[CodecError, ujson.Value] =
    try Right(ujson.read(json))
    catch { case NonFatal(e) => Left(CodecError.Malformed(describe(e))) }

  private def schemaCheck(value: ujson.Value, supported: Set[String]): Either[CodecError, Unit] =
    if (supported.isEmpty) Right(())
    else
      value.objOpt.flatMap(_.get("schemaVersion")) match {
        case Some(ujson.Str(s)) if supported.contains(s) => Right(())
        case Some(ujson.Str(s)) =>
          Left(
            CodecError.Invalid(
              Vector(
                Violation(
                  "schemaVersion",
                  ViolationCode.UnsupportedSchemaVersion,
                  s"unsupported schema version '$s' (supported: ${supported.toVector.sorted.mkString(", ")})"
                )
              )
            )
          )
        case Some(_) => Left(CodecError.Malformed("schemaVersion must be a string"))
        case None => Left(CodecError.Malformed("missing schemaVersion"))
      }

  /** The exception chain as `Class: message` parts (uPickle wraps causes with the JSON path). */
  private def describe(e: Throwable): String = {
    val parts = Vector.newBuilder[String]
    var cur: Throwable = e
    var depth = 0
    while (cur != null && depth < 8) {
      parts += s"${cur.getClass.getSimpleName}: ${Option(cur.getMessage).getOrElse("")}"
      cur = if (cur.getCause eq cur) null else cur.getCause
      depth += 1
    }
    parts.result().mkString(" <- ")
  }
}
