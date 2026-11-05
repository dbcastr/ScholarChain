package scholarchain.core.config

/** A configuration problem. Messages name keys and variable names, never resolved values. */
final case class ConfigError(path: String, message: String)

/** Parsed configuration tree. */
sealed abstract class ConfigValue extends Product with Serializable

object ConfigValue {

  /** Ordered mapping with unique keys. */
  final case class Mapping(entries: Vector[(String, ConfigValue)]) extends ConfigValue {
    def get(key: String): Option[ConfigValue] = entries.find(_._1 == key).map(_._2)
  }

  /** Sequence of scalars. */
  final case class Sequence(items: Vector[Scalar]) extends ConfigValue

  /**
   * A scalar. `text` is the value after unquoting (and, once resolved, after placeholder
   * substitution). `fromEnvironment` is true only when the whole scalar was exactly one
   * `${SCHOLARCHAIN_...}` placeholder (no surrounding literal text). `containsPlaceholder` is true
   * when the scalar contained at least one placeholder anywhere (whole or partial); literal-only
   * sections such as `ragRuntime` reject such scalars.
   */
  final case class Scalar(
      text: String,
      quoted: Boolean,
      fromEnvironment: Boolean,
      containsPlaceholder: Boolean = false
  ) extends ConfigValue
}

/**
 * Reader for the ScholarChain configuration YAML subset (a strict subset of YAML 1.2; every
 * accepted file is valid YAML with the same meaning):
 *   - block mappings `key: value` and `key:` followed by a more-indented block; keys match
 *     `[A-Za-z][A-Za-z0-9_-]*`; duplicate keys are errors
 *   - block sequences of scalars (`- value`) and flow sequences of scalars (`[a, "b", 3]`)
 *   - scalars: plain, double-quoted (escapes \" \\ \n \t only), or single-quoted ('' escape)
 *   - `#` comments at line start or after whitespace; indentation by spaces only
 * Rejected with an error: tabs, anchors, aliases, tags, block scalars (| >), flow mappings,
 * document markers, multi-line scalars, nested sequences, and empty values.
 */
object ConfigYaml {
  private val KeyValue = """([A-Za-z][A-Za-z0-9_-]*):(?:[ ]+(.*))?""".r
  private val ReservedStart = Set('&', '*', '!', '|', '>', '{', '}', '%', '@', '`', ']')

  private final case class Line(number: Int, indent: Int, content: String)

  def parse(text: String, sourceName: String): Either[Vector[ConfigError], ConfigValue.Mapping] = {
    val errors = Vector.newBuilder[ConfigError]
    val lines = Vector.newBuilder[Line]
    val raw = text.split("\n", -1).toVector
    raw.zipWithIndex.foreach { case (l0, i) =>
      val n = i + 1
      val l = if (l0.endsWith("\r")) l0.dropRight(1) else l0
      if (l.indexOf('\r') >= 0) errors += err(sourceName, n, "carriage return inside a line")
      val indent = l.takeWhile(_ == ' ').length
      if (l.drop(indent).startsWith("\t") || l.take(indent + 1).contains('\t'))
        errors += err(sourceName, n, "tab indentation is not allowed")
      stripComment(l) match {
        case Left(e) => errors += err(sourceName, n, e)
        case Right(stripped) =>
          val content = stripped.trim
          if (content.nonEmpty) {
            if (content == "---" || content == "...")
              errors += err(sourceName, n, "document markers are not supported")
            else lines += Line(n, indent, content)
          }
      }
    }
    val pre = errors.result()
    if (pre.nonEmpty) Left(pre)
    else {
      val ls = lines.result()
      if (ls.isEmpty) Left(Vector(ConfigError("", s"$sourceName: empty configuration")))
      else if (ls.head.indent != 0)
        Left(Vector(err(sourceName, ls.head.number, "the top level must not be indented")))
      else {
        val p = new Parser(ls, sourceName)
        val root = p.mapping(0, 0, "")
        val errs = p.errors
        if (errs.nonEmpty) Left(errs)
        else if (root._2 != ls.size)
          Left(Vector(err(sourceName, ls(root._2).number, "unexpected indentation")))
        else Right(root._1)
      }
    }
  }

  private def err(source: String, line: Int, msg: String): ConfigError =
    ConfigError("", s"$source:$line: $msg")

  /** Removes a trailing comment that is outside quotes. */
  private def stripComment(l: String): Either[String, String] = {
    var i = 0
    var inDouble = false
    var inSingle = false
    var cut = -1
    while (cut < 0 && i < l.length) {
      val c = l.charAt(i)
      if (inDouble) {
        if (c == '\\') i += 1
        else if (c == '"') inDouble = false
      } else if (inSingle) {
        if (c == '\'') inSingle = false
      } else if (c == '"') inDouble = true
      else if (c == '\'') inSingle = true
      else if (c == '#' && (i == 0 || l.charAt(i - 1) == ' ')) cut = i
      i += 1
    }
    if (cut >= 0) Right(l.substring(0, cut))
    else if (inDouble || inSingle) Left("unterminated quoted string")
    else Right(l)
  }

  private final class Parser(lines: Vector[Line], source: String) {
    private val errs = Vector.newBuilder[ConfigError]
    def errors: Vector[ConfigError] = errs.result()

    private def fail(line: Line, msg: String): Unit = {
      errs += err(source, line.number, msg)
      ()
    }

    /** Parses a mapping whose keys sit at `indent`, starting at line index `start`. */
    def mapping(start: Int, indent: Int, path: String): (ConfigValue.Mapping, Int) = {
      var i = start
      val entries = Vector.newBuilder[(String, ConfigValue)]
      val seen = scala.collection.mutable.Set.empty[String]
      var done = false
      while (!done && i < lines.size) {
        val line = lines(i)
        if (line.indent < indent) done = true
        else if (line.indent > indent) {
          fail(line, "unexpected indentation")
          i += 1
        } else if (line.content.startsWith("-")) {
          fail(line, "a sequence item is not allowed here")
          i += 1
        } else {
          val m = KeyValue.pattern.matcher(line.content)
          if (!m.matches()) {
            fail(line, "expected 'key: value' (keys match [A-Za-z][A-Za-z0-9_-]*)")
            i += 1
          } else {
            val key = m.group(1)
            val rest = Option(m.group(2)).map(_.trim).getOrElse("")
            val keyPath = if (path.isEmpty) key else s"$path.$key"
            if (!seen.add(key)) fail(line, s"duplicate key '$keyPath'")
            if (rest.nonEmpty) {
              inlineValue(line, rest).foreach(v => entries += (key -> v))
              i += 1
            } else if (i + 1 < lines.size && lines(i + 1).indent > indent) {
              val child = lines(i + 1)
              if (child.content == "-" || child.content.startsWith("- ")) {
                val (seq, next) = sequence(i + 1, child.indent)
                entries += (key -> seq)
                i = next
              } else {
                val (map, next) = mapping(i + 1, child.indent, keyPath)
                entries += (key -> map)
                i = next
              }
            } else {
              fail(line, s"key '$keyPath' has no value")
              i += 1
            }
          }
        }
      }
      (ConfigValue.Mapping(entries.result()), i)
    }

    private def sequence(start: Int, indent: Int): (ConfigValue.Sequence, Int) = {
      var i = start
      val items = Vector.newBuilder[ConfigValue.Scalar]
      var done = false
      while (!done && i < lines.size) {
        val line = lines(i)
        if (line.indent < indent) done = true
        else if (line.indent > indent) {
          fail(line, "nested structures inside sequences are not supported")
          i += 1
        } else if (line.content == "-" || line.content.startsWith("- ")) {
          val item = line.content.drop(1).trim
          if (item.isEmpty) fail(line, "empty sequence item")
          else if (item.startsWith("[") || item.startsWith("- ") || looksLikeMapping(item))
            fail(line, "sequence items must be scalars")
          else scalar(line, item).foreach(items += _)
          i += 1
        } else done = true
      }
      (ConfigValue.Sequence(items.result()), i)
    }

    private def looksLikeMapping(s: String): Boolean =
      !s.startsWith("\"") && !s.startsWith("'") && (s.contains(": ") || s.endsWith(":"))

    private def inlineValue(line: Line, s: String): Option[ConfigValue] =
      if (s.startsWith("[")) flow(line, s) else scalar(line, s)

    private def flow(line: Line, s: String): Option[ConfigValue] =
      if (!s.endsWith("]")) {
        fail(line, "flow sequence must end with ']' on the same line")
        None
      } else {
        val body = s.substring(1, s.length - 1).trim
        if (body.isEmpty) Some(ConfigValue.Sequence(Vector.empty))
        else {
          val parts = splitFlow(body)
          val items = parts.map(p => (p.trim, p.trim.isEmpty))
          if (items.exists(_._2)) {
            fail(line, "empty item in flow sequence")
            None
          } else if (items.exists(p => p._1.startsWith("[") || p._1.startsWith("{"))) {
            fail(line, "nested flow collections are not supported")
            None
          } else {
            val scalars = items.map(p => scalar(line, p._1))
            if (scalars.exists(_.isEmpty)) None else Some(ConfigValue.Sequence(scalars.flatten))
          }
        }
      }

    private def splitFlow(body: String): Vector[String] = {
      val out = Vector.newBuilder[String]
      val cur = new StringBuilder
      var inDouble = false
      var inSingle = false
      var i = 0
      while (i < body.length) {
        val c = body.charAt(i)
        if (inDouble) {
          cur.append(c)
          if (c == '\\' && i + 1 < body.length) { cur.append(body.charAt(i + 1)); i += 1 }
          else if (c == '"') inDouble = false
        } else if (inSingle) {
          cur.append(c)
          if (c == '\'') inSingle = false
        } else if (c == ',') {
          out += cur.toString
          cur.clear()
        } else {
          if (c == '"') inDouble = true
          if (c == '\'') inSingle = true
          cur.append(c)
        }
        i += 1
      }
      out += cur.toString
      out.result()
    }

    private def scalar(line: Line, s: String): Option[ConfigValue.Scalar] =
      if (s.startsWith("\"")) doubleQuoted(line, s)
      else if (s.startsWith("'")) singleQuoted(line, s)
      else if (ReservedStart.contains(s.charAt(0)) || s.startsWith("- ") || s == "-") {
        fail(line, s"unsupported YAML construct starting with '${s.charAt(0)}'")
        None
      } else if (s.contains(": ") || s.endsWith(":")) {
        fail(line, "plain scalars must not contain ': ' (quote the value)")
        None
      } else if (s == "~" || s == "null" || s == "Null" || s == "NULL") {
        fail(line, "null values are not allowed; omit the key or give a value")
        None
      } else Some(ConfigValue.Scalar(s, quoted = false, fromEnvironment = false))

    private def doubleQuoted(line: Line, s: String): Option[ConfigValue.Scalar] = {
      val sb = new StringBuilder
      var i = 1
      var closed = -1
      var ok = true
      while (ok && closed < 0 && i < s.length) {
        val c = s.charAt(i)
        if (c == '\\') {
          if (i + 1 >= s.length) ok = false
          else {
            s.charAt(i + 1) match {
              case '"' => sb.append('"')
              case '\\' => sb.append('\\')
              case 'n' => sb.append('\n')
              case 't' => sb.append('\t')
              case _ => ok = false
            }
            i += 2
          }
        } else if (c == '"') closed = i
        else {
          sb.append(c)
          i += 1
        }
      }
      if (!ok) {
        fail(line, "unsupported escape in double-quoted string (allowed: \\\" \\\\ \\n \\t)")
        None
      } else if (closed < 0) {
        fail(line, "unterminated double-quoted string")
        None
      } else if (s.substring(closed + 1).trim.nonEmpty) {
        fail(line, "unexpected text after a quoted string")
        None
      } else Some(ConfigValue.Scalar(sb.toString, quoted = true, fromEnvironment = false))
    }

    private def singleQuoted(line: Line, s: String): Option[ConfigValue.Scalar] = {
      val sb = new StringBuilder
      var i = 1
      var closed = -1
      while (closed < 0 && i < s.length) {
        val c = s.charAt(i)
        if (c == '\'') {
          if (i + 1 < s.length && s.charAt(i + 1) == '\'') { sb.append('\''); i += 2 }
          else closed = i
        } else {
          sb.append(c)
          i += 1
        }
      }
      if (closed < 0) {
        fail(line, "unterminated single-quoted string")
        None
      } else if (s.substring(closed + 1).trim.nonEmpty) {
        fail(line, "unexpected text after a quoted string")
        None
      } else Some(ConfigValue.Scalar(sb.toString, quoted = true, fromEnvironment = false))
    }
  }
}
