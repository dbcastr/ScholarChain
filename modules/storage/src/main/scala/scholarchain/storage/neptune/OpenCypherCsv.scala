package scholarchain.storage.neptune

import scholarchain.core.ids.IdOrdering

/** Property types of the Neptune openCypher bulk-load CSV format that this loader writes. */
sealed abstract class CsvType(val wire: String) extends Product with Serializable
object CsvType {
  case object Str extends CsvType("String")
  case object Int32 extends CsvType("Int")
  case object Int64 extends CsvType("Long")
  case object Dbl extends CsvType("Double")
  case object Bool extends CsvType("Bool")
}

/** A typed property value; strings are written quoted, numbers and booleans bare. */
sealed abstract class CsvValue extends Product with Serializable {
  def csvType: CsvType
}
object CsvValue {
  final case class S(v: String) extends CsvValue { def csvType: CsvType = CsvType.Str }
  final case class I(v: Int) extends CsvValue { def csvType: CsvType = CsvType.Int32 }
  final case class L(v: Long) extends CsvValue { def csvType: CsvType = CsvType.Int64 }
  final case class D(v: Double) extends CsvValue { def csvType: CsvType = CsvType.Dbl }
  final case class B(v: Boolean) extends CsvValue { def csvType: CsvType = CsvType.Bool }
}

final case class NodeRow(id: String, label: String, properties: Map[String, CsvValue])

final case class RelationshipRow(
    id: String,
    startId: String,
    endId: String,
    relType: String,
    properties: Map[String, CsvValue]
)

/**
 * Writes the Neptune openCypher bulk-load CSV format: node files with `:ID` and `:LABEL` and
 * relationship files with `:ID`, `:START_ID`, `:END_ID`, `:TYPE`, followed by typed property
 * columns `name:Type`. Output is deterministic: rows sorted by ID under IdOrdering, columns sorted
 * by name, RFC 4180 quoting (every string quoted, embedded quotes doubled). An absent property is
 * an empty field.
 *
 * Property names must match `[A-Za-z][A-Za-z0-9_]*` (no ':' that would corrupt the header), and a
 * value may not contain CR or LF (multi-line quoted fields are not relied on; see the report).
 * Violations are returned as errors so the caller can reject the record.
 */
object OpenCypherCsv {
  private val NameGrammar = "[A-Za-z][A-Za-z0-9_]{0,127}"

  def checkName(name: String): Either[String, Unit] =
    if (name != null && name.matches(NameGrammar)) Right(())
    else Left(s"property name '$name' must match $NameGrammar")

  def checkValue(name: String, v: CsvValue): Either[String, Unit] = v match {
    case CsvValue.S(s) if s == null => Left(s"property $name is null")
    case CsvValue.S(s) if s.exists(c => c == '\n' || c == '\r') =>
      Left(s"property $name contains a line break")
    case CsvValue.D(d) if d.isNaN || d.isInfinite => Left(s"property $name is not finite")
    case _ => Right(())
  }

  def checkProperties(props: Map[String, CsvValue]): Either[String, Unit] =
    props.toVector.sortBy(_._1)(IdOrdering).foldLeft[Either[String, Unit]](Right(())) {
      case (acc, (k, v)) => acc.flatMap(_ => checkName(k)).flatMap(_ => checkValue(k, v))
    }

  def quote(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""

  private def render(v: CsvValue): String = v match {
    case CsvValue.S(s) => quote(s)
    case CsvValue.I(i) => i.toString
    case CsvValue.L(l) => l.toString
    case CsvValue.D(d) => java.math.BigDecimal.valueOf(d).toPlainString
    case CsvValue.B(b) => if (b) "true" else "false"
  }

  /** Column name -> type over all rows; a name used with two types is an error. */
  def columns(rows: Iterable[Map[String, CsvValue]]): Either[String, Vector[(String, CsvType)]] = {
    val m = scala.collection.mutable.Map.empty[String, CsvType]
    var conflict: Option[String] = None
    rows.foreach(_.foreach { case (k, v) =>
      m.get(k) match {
        case Some(t) if t != v.csvType =>
          conflict = Some(s"property $k has types ${t.wire} and ${v.csvType.wire}")
        case _ => m.update(k, v.csvType)
      }
    })
    conflict.toLeft(m.toVector.sortBy(_._1)(IdOrdering))
  }

  def nodes(rows: Vector[NodeRow]): Either[String, String] =
    columns(rows.map(_.properties)).map { cols =>
      val header =
        (Vector(":ID", ":LABEL") ++ cols.map { case (n, t) => s"$n:${t.wire}" }).mkString(",")
      val body = rows.sortBy(_.id)(IdOrdering).map { r =>
        (Vector(quote(r.id), quote(r.label)) ++ cols.map { case (n, _) =>
          r.properties.get(n).map(render).getOrElse("")
        })
          .mkString(",")
      }
      (header +: body).mkString("", "\n", "\n")
    }

  def relationships(rows: Vector[RelationshipRow]): Either[String, String] =
    columns(rows.map(_.properties)).map { cols =>
      val header =
        (Vector(":ID", ":START_ID", ":END_ID", ":TYPE") ++ cols.map { case (n, t) =>
          s"$n:${t.wire}"
        }).mkString(",")
      val body = rows.sortBy(_.id)(IdOrdering).map { r =>
        (Vector(quote(r.id), quote(r.startId), quote(r.endId), quote(r.relType)) ++
          cols.map { case (n, _) => r.properties.get(n).map(render).getOrElse("") }).mkString(",")
      }
      (header +: body).mkString("", "\n", "\n")
    }

  /**
   * Minimal RFC 4180 parser for the files written above (tests and load verification): returns the
   * header and the rows as raw field strings with quotes removed.
   */
  def parse(csv: String): Vector[Vector[String]] = {
    val out = Vector.newBuilder[Vector[String]]
    csv.split("\n", -1).filter(_.nonEmpty).foreach { line =>
      val fields = Vector.newBuilder[String]
      val cur = new StringBuilder
      var inQuotes = false
      var i = 0
      while (i < line.length) {
        val c = line.charAt(i)
        if (inQuotes) {
          if (c == '"' && i + 1 < line.length && line.charAt(i + 1) == '"') {
            cur.append('"'); i += 1
          } else if (c == '"') inQuotes = false
          else cur.append(c)
        } else if (c == '"') inQuotes = true
        else if (c == ',') { fields += cur.toString; cur.clear() }
        else cur.append(c)
        i += 1
      }
      fields += cur.toString
      out += fields.result()
    }
    out.result()
  }
}
