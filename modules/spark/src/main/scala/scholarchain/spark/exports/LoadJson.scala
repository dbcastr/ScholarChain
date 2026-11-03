package scholarchain.spark.exports

import scholarchain.core.ids.IdOrdering
import scholarchain.spark.graph.IntegrityCode

/** Why one row could not be written to the load export. `field` is the dotted path of the value. */
final case class EncodeError(code: String, field: String, detail: String)

/**
 * The JSON Lines encoding of the load export (`graph-load-export-v1`), one row per line.
 *
 * It is generic over the export row case classes in `Rows.scala`, so every field of a row is
 * written, in declaration order, including the partition columns that `partitionBy` removes from
 * the Parquet data files. A new field added to a row type therefore reaches the load export without
 * a second edit here. The encoding is the one storage-engineer's `SparkExportRows` decodes:
 *   - `Option`: `None` is an explicit JSON `null`, `Some(x)` is `x`;
 *   - `Seq`: a JSON array, in the row's own order (the rows already hold canonical sets);
 *   - `Map`: a JSON object with string keys sorted by `IdOrdering` (the order `core` uses for its
 *     map codecs), so the bytes never depend on hash-map iteration order;
 *   - a nested case class (the `ProvRow` provenance): a nested object, whose `sources` are already
 *     `<sourceType>/<snapshot>` strings;
 *   - `Int` and `Long`: a JSON integer with no decimal point. A `Long` beyond 2^53 cannot be read
 *     back exactly by a JSON reader that holds numbers as doubles (ujson does), so it is refused
 *     (`LOAD_EXPORT_UNREPRESENTABLE_INTEGER`) rather than silently rounded;
 *   - `Double`: a JSON number; NaN and the infinities have no JSON form and are refused
 *     (`LOAD_EXPORT_NON_FINITE_DOUBLE`);
 *   - `String` and `Boolean`: as themselves. Any other type is a programming error and is refused
 *     (`LOAD_EXPORT_UNENCODABLE_VALUE`).
 * A refused row is never written with a substitute value: the caller fails the run.
 */
object LoadJson {

  /** The largest integer magnitude a double holds exactly. */
  val MaxExactInteger: Long = 1L << 53

  def line(row: Product): Either[EncodeError, String] =
    obj(row, "").map(o => ujson.write(o))

  def obj(row: Product, prefix: String): Either[EncodeError, ujson.Obj] = {
    val out = ujson.Obj()
    val names = row.productElementNames
    val values = row.productIterator
    var error: Option[EncodeError] = None
    while (error.isEmpty && names.hasNext) {
      val name = names.next()
      val path = if (prefix.isEmpty) name else s"$prefix.$name"
      value(values.next(), path) match {
        case Right(v) => out.value.update(name, v)
        case Left(e) => error = Some(e)
      }
    }
    error.toLeft(out)
  }

  private def all(
      items: Iterator[(Any, String)]
  ): Either[EncodeError, Vector[ujson.Value]] = {
    val out = Vector.newBuilder[ujson.Value]
    var error: Option[EncodeError] = None
    while (error.isEmpty && items.hasNext) {
      val (v, path) = items.next()
      value(v, path) match {
        case Right(x) =>
          val _ = out += x
        case Left(e) => error = Some(e)
      }
    }
    error.toLeft(out.result())
  }

  def value(v: Any, path: String): Either[EncodeError, ujson.Value] =
    v match {
      case null =>
        Left(EncodeError(IntegrityCode.LoadExportUnencodableValue, path, "null reference"))
      case None => Right(ujson.Null)
      case Some(x) => value(x, path)
      case s: String => Right(ujson.Str(s))
      case b: Boolean => Right(ujson.Bool(b))
      case i: Int => Right(ujson.Num(i.toDouble))
      case l: Long =>
        if (l <= MaxExactInteger && l >= -MaxExactInteger) Right(ujson.Num(l.toDouble))
        else
          Left(
            EncodeError(
              IntegrityCode.LoadExportUnrepresentableInteger,
              path,
              s"integer $l exceeds 2^53 and cannot be read back exactly"
            )
          )
      case d: Double =>
        if (java.lang.Double.isFinite(d)) Right(ujson.Num(d))
        else
          Left(EncodeError(IntegrityCode.LoadExportNonFiniteDouble, path, s"non-finite double $d"))
      case m: scala.collection.Map[?, ?] =>
        val entries = m.toVector
        if (entries.exists(e => !e._1.isInstanceOf[String]))
          Left(EncodeError(IntegrityCode.LoadExportUnencodableValue, path, "map key is not text"))
        else {
          val sorted = entries
            .map { case (k, x) => (k.asInstanceOf[String], x) }
            .sortBy(_._1)(IdOrdering)
          all(sorted.iterator.map { case (k, x) => (x, s"$path{$k}") }).map { vs =>
            val o = ujson.Obj()
            sorted.map(_._1).zip(vs).foreach { case (k, x) => o.value.update(k, x) }
            o
          }
        }
      case s: scala.collection.Seq[?] =>
        all(s.iterator.zipWithIndex.map { case (x, i) => (x, s"$path[$i]") }).map(ujson.Arr.from(_))
      case p: Product => obj(p, path)
      case other =>
        Left(
          EncodeError(
            IntegrityCode.LoadExportUnencodableValue,
            path,
            s"unsupported type ${other.getClass.getName}"
          )
        )
    }
}
