package scholarchain.hadoop.dblp

import java.io.StringReader
import javax.xml.stream.{XMLInputFactory, XMLStreamConstants}

import scala.util.control.NonFatal

/**
 * General entities declared by a dblp DTD (`<!ENTITY name "value">`; parameter entities `%` are
 * ignored). Values are decoded character references (`&#252;`, `&#xFC;`) or literal text.
 */
final case class DtdEntities(entities: Map[String, String])

object DtdEntities {
  private val Decl = """<!ENTITY\s+([A-Za-z_][A-Za-z0-9._-]*)\s+"([^"]*)"\s*>""".r
  private val CharRef = """&#(x[0-9A-Fa-f]+|[0-9]+);""".r

  /** Parses entity declarations; values with unsupported references are an error. */
  def parse(dtdText: String): Either[String, DtdEntities] = {
    val found = Decl.findAllMatchIn(dtdText).toVector.map(m => m.group(1) -> m.group(2))
    val decoded = found.map { case (name, value) =>
      val out = new java.lang.StringBuilder
      var i = 0
      var ok = true
      while (ok && i < value.length) {
        if (value.charAt(i) == '&') {
          CharRef.findPrefixMatchOf(value.substring(i)) match {
            case Some(m) =>
              val g = m.group(1)
              val cp =
                try {
                  if (g.startsWith("x")) Integer.parseInt(g.substring(1), 16)
                  else Integer.parseInt(g)
                } catch { case _: NumberFormatException => -1 }
              // A surrogate or out-of-range code point is not a character: unsupported value
              // (appending it would put an unpaired surrogate into every record using it).
              if (cp < 0 || cp > Character.MAX_CODE_POINT || (cp >= 0xd800 && cp <= 0xdfff))
                ok = false
              else {
                out.appendCodePoint(cp)
                i += m.matched.length
              }
            case None => ok = false
          }
        } else { out.append(value.charAt(i)); i += 1 }
      }
      if (ok) Right(name -> out.toString) else Left(s"entity '$name' has an unsupported value")
    }
    val errs = decoded.collect { case Left(e) => e }
    if (errs.nonEmpty) Left(errs.mkString("; "))
    else if (found.isEmpty) Left("no general entity declarations found")
    else Right(DtdEntities(decoded.collect { case Right(kv) => kv }.toMap))
  }
}

/** The DOCTYPE system ID and declared encoding of a dblp file prolog. */
final case class DblpProlog(encoding: String, systemId: String)

object DblpProlog {
  private val Encoding = """<\?xml[^>]*encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""".r
  private val Doctype = """<!DOCTYPE\s+dblp\s+SYSTEM\s+["']([^"']+)["']""".r

  /** Reads the prolog from the first bytes of a dblp file (ASCII-compatible). */
  def parse(head: Array[Byte]): Either[String, DblpProlog] = {
    val text = new String(head, java.nio.charset.StandardCharsets.ISO_8859_1)
    for {
      enc <- Encoding.findFirstMatchIn(text).map(_.group(1)).toRight("no XML encoding declaration")
      sys <- Doctype.findFirstMatchIn(text).map(_.group(1)).toRight("no DOCTYPE dblp SYSTEM id")
      _ <-
        Either.cond(!sys.contains('/') && !sys.contains('\\'), (), "system ID is not a file name")
    } yield DblpProlog(enc, sys)
  }
}

/**
 * One non-empty `ee` element and its source ordinal: the 0-based position of the element among all
 * `ee` children of the record, in document order, empty ones included.
 */
final case class DblpEe(ordinal: Int, value: String)

/** One `author` or `editor` element. */
final case class DblpPerson(name: String, orcid: Option[String])

/** The fields ScholarChain reads from one dblp record element. */
final case class DblpParsed(
    element: String,
    key: Option[String],
    mdate: Option[String],
    publtype: Option[String],
    authors: Vector[DblpPerson],
    editors: Vector[DblpPerson],
    title: Option[String],
    year: Option[String],
    journal: Option[String],
    booktitle: Option[String],
    volume: Option[String],
    number: Option[String],
    pages: Option[String],
    publisher: Option[String],
    ees: Vector[DblpEe],
    urls: Vector[String],
    crossref: Option[String]
)

/** A parse failure with a stable reason code. */
final case class DblpParseError(code: String, message: String)

/**
 * Parses one raw dblp record (parser `dblp-xml-v1`). Named entity references are resolved against
 * the DTD's declarations (an unknown entity is a parse error, never guessed). The record is then
 * read with StAX with DTD processing and external entities disabled. Title text includes the text
 * of inline markup (`<i>`, `<sub>`, ...) without the tags.
 */
object DblpXml {
  val ParserVersion = "dblp-xml-v1"
  private val Predefined = Set("amp", "lt", "gt", "quot", "apos")

  private def factory(): XMLInputFactory = {
    // The JDK's built-in StAX implementation, not whichever provider the classpath offers, so the
    // parse is the same locally and on EMR.
    val f = XMLInputFactory.newDefaultFactory()
    f.setProperty(XMLInputFactory.SUPPORT_DTD, false)
    f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    f.setProperty(XMLInputFactory.IS_COALESCING, true)
    f.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false)
    f
  }

  /**
   * Replaces DTD-defined named entities by numeric character references. CDATA sections and
   * comments are copied verbatim: references are not recognised inside them (XML 1.0 sections 2.5
   * and 2.7), so a literal `&` there is legal. An unterminated section is copied to the end and
   * left for the XML parser to reject.
   */
  def resolveEntities(text: String, dtd: DtdEntities): Either[DblpParseError, String] = {
    val out = new StringBuilder(text.length + 16)
    var i = 0
    var err: Option[DblpParseError] = None
    def copyThrough(terminator: String): Unit = {
      val close = text.indexOf(terminator, i)
      val stop = if (close < 0) text.length else close + terminator.length
      out.append(text.substring(i, stop))
      i = stop
    }
    while (err.isEmpty && i < text.length) {
      val ch = text.charAt(i)
      if (ch == '<' && text.startsWith("<![CDATA[", i)) copyThrough("]]>")
      else if (ch == '<' && text.startsWith("<!--", i)) copyThrough("-->")
      else if (ch == '&') {
        val semi = text.indexOf(';', i + 1)
        val name = if (semi > i + 1 && semi - i <= 40) text.substring(i + 1, semi) else ""
        if (name.startsWith("#") || Predefined.contains(name)) {
          out.append(text.substring(i, semi + 1))
          i = semi + 1
        } else if (
          name.nonEmpty && name.forall(c => c.isLetterOrDigit || c == '.' || c == '_' || c == '-')
        ) {
          dtd.entities.get(name) match {
            case Some(v) =>
              v.codePoints().forEach(cp => { out.append("&#").append(cp).append(';'); () })
              i = semi + 1
            case None =>
              err = Some(DblpParseError(
                "UNKNOWN_ENTITY",
                s"entity '&$name;' is not declared by the DTD"
              ))
          }
        } else err = Some(DblpParseError("MALFORMED_XML", "bare '&' or malformed entity reference"))
      } else { out.append(ch); i += 1 }
    }
    err.toLeft(out.toString)
  }

  def parse(recordText: String, dtd: DtdEntities): Either[DblpParseError, DblpParsed] =
    resolveEntities(recordText, dtd).flatMap(parseResolved)

  private def parseResolved(xml: String): Either[DblpParseError, DblpParsed] = {
    val reader =
      try factory().createXMLStreamReader(new StringReader(xml))
      catch { case NonFatal(e) => return Left(DblpParseError("MALFORMED_XML", msg(e))) }
    try {
      var element = ""
      var key: Option[String] = None
      var mdate: Option[String] = None
      var publtype: Option[String] = None
      val authors = Vector.newBuilder[DblpPerson]
      val editors = Vector.newBuilder[DblpPerson]
      val ees = Vector.newBuilder[DblpEe]
      var eeOrdinal = 0
      val urls = Vector.newBuilder[String]
      val single = scala.collection.mutable.LinkedHashMap.empty[String, String]
      var depth = 0
      var field: Option[String] = None
      var fieldOrcid: Option[String] = None
      val text = new StringBuilder
      while (reader.hasNext) {
        reader.next() match {
          case XMLStreamConstants.START_ELEMENT =>
            depth += 1
            val name = reader.getLocalName
            if (depth == 1) {
              element = name
              key = Option(reader.getAttributeValue(null, "key"))
              mdate = Option(reader.getAttributeValue(null, "mdate"))
              publtype = Option(reader.getAttributeValue(null, "publtype"))
            } else if (depth == 2) {
              field = Some(name)
              fieldOrcid = Option(reader.getAttributeValue(null, "orcid"))
              text.clear()
            }
          case XMLStreamConstants.CHARACTERS | XMLStreamConstants.CDATA |
              XMLStreamConstants.SPACE =>
            if (depth >= 2) text.append(reader.getText)
          case XMLStreamConstants.END_ELEMENT =>
            if (depth == 2) {
              val value = text.toString.replaceAll("\\s+", " ").trim
              field match {
                case Some("author") => authors += DblpPerson(value, fieldOrcid.map(_.trim))
                case Some("editor") => editors += DblpPerson(value, fieldOrcid.map(_.trim))
                case Some("ee") =>
                  if (value.nonEmpty) ees += DblpEe(eeOrdinal, value)
                  eeOrdinal += 1
                case Some("url") => if (value.nonEmpty) urls += value
                case Some(f) => if (!single.contains(f)) single.update(f, value)
                case None => ()
              }
              field = None
            }
            depth -= 1
          case _ => ()
        }
      }
      def one(f: String): Option[String] = single.get(f).filter(_.nonEmpty)
      Right(
        DblpParsed(
          element,
          key,
          mdate,
          publtype,
          authors.result(),
          editors.result(),
          one("title"),
          one("year"),
          one("journal"),
          one("booktitle"),
          one("volume"),
          one("number"),
          one("pages"),
          one("publisher"),
          ees.result(),
          urls.result(),
          one("crossref")
        )
      )
    } catch {
      // StAX providers also throw unchecked exceptions for malformed input.
      case NonFatal(e) => Left(DblpParseError("MALFORMED_XML", msg(e)))
    } finally reader.close()
  }

  private def msg(e: Throwable): String =
    Option(e.getMessage).getOrElse(e.getClass.getSimpleName).replaceAll("\\s+", " ").take(300)
}
