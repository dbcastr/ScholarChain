package scholarchain.adversarial.hadoop

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.core.model.SourceType
import scholarchain.hadoop.dblp.{DblpProlog, DblpRecordScanner, DblpXml, DtdEntities, ScannedRecord}
import scholarchain.hadoop.sources.OrcidNormalizer
import scholarchain.hadoop.text.TextNormalization

/**
 * Adversarial XML for the dblp record reader, entity resolution, the dblp parser and normalizer,
 * and the ORCID XML normalizer: malformed markup, entity tricks (XXE, billion laughs, undefined,
 * numeric, DTD Latin-1), CDATA, comments, look-alike tags, BOM, truncation, oversize records, and
 * records that straddle input-split boundaries.
 */
class XmlAdversarialSuite extends munit.FunSuite {

  private val elements = Set(
    "article",
    "inproceedings",
    "proceedings",
    "book",
    "incollection",
    "phdthesis",
    "mastersthesis",
    "www",
    "person",
    "data"
  )

  private def scan(bytes: Array[Byte], start: Long, end: Long, max: Int = 1 << 20) = {
    val in = new ByteArrayInputStream(bytes, start.toInt, bytes.length - start.toInt)
    val s = new DblpRecordScanner(in, start, end, elements, max)
    Iterator.continually(s.next()).takeWhile(_.isDefined).map(_.get).toVector
  }

  private def text(r: ScannedRecord): String = new String(r.bytes, StandardCharsets.ISO_8859_1)

  private def latin1(s: String): Array[Byte] = s.getBytes(StandardCharsets.ISO_8859_1)

  private val prolog =
    "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n" +
      "<!DOCTYPE dblp SYSTEM \"dblp-2023-06-28.dtd\">\n<dblp>\n"

  private def reasonOf(xml: String): (String, Map[String, Int]) = {
    val r = dblp(xml)
    val rs = validRejects(r)
    assertEquals(rs.size, 1, s"exactly one reject expected: $rs")
    assertEquals(works(r), Vector.empty)
    assertAccountedFor(r, SourceType.Dblp)
    (rs.head.reasonCode, counts(r))
  }

  // ------------------------------------------------------------------------------------------
  // Malformed markup
  // ------------------------------------------------------------------------------------------

  test("unclosed and mismatched inner tags are SCHEMA_FAILURE rejects with reason MALFORMED_XML") {
    val unclosed =
      """<article key="journals/adv/U1"><author>Ann Lee<title>T</title><year>2020</year></article>"""
    val mismatched =
      """<article key="journals/adv/U2"><author>Ann Lee</author><title>T</titel><year>2020</year></article>"""
    val bareAmp = article(key = "journals/adv/U3", title = "R&D Systems")
    val unquotedAttr = """<article key=journals/adv/U4><title>T</title></article>"""
    for (x <- Vector(unclosed, mismatched, bareAmp, unquotedAttr)) {
      val (reason, c) = reasonOf(x)
      assertEquals(reason, "MALFORMED_XML", x)
      assertEquals(c, Map("dblp.REJECTED" -> 1, "dblp.SCHEMA_FAILURE" -> 1), x)
    }
    val r = validRejects(dblp(unclosed)).head
    assertEquals(r.sourceRecordId, None)
    assertEquals(r.recordRetained, false)
    assertEquals(r.rawExcerpt, unclosed)
    assertEquals(r.rawLength, unclosed.length.toLong)
    assertEquals(r.stage, "normalize")
    assertEquals(r.runId, RunId)
  }

  test("a DOCTYPE or processing instruction inside a record is rejected, not interpreted") {
    val doctype =
      """<article key="journals/adv/D1"><!DOCTYPE x [<!ENTITY e "boom">]><title>&e;</title><author>A B</author><year>2020</year></article>"""
    val (reason, _) = reasonOf(doctype)
    assert(Set("MALFORMED_XML", "UNKNOWN_ENTITY").contains(reason), reason)
  }

  // ------------------------------------------------------------------------------------------
  // Entities
  // ------------------------------------------------------------------------------------------

  test("&amp;, numeric references, and DTD Latin-1 entities decode to the same text") {
    val variants = Vector(
      "M&uuml;ller",
      "M&#252;ller",
      "M&#xFC;ller",
      "M&#xfc;ller",
      "M\u00fcller"
    )
    val names = variants.map { n =>
      val r = dblp(article(authors = Seq(s"Hans $n"), title = "R&amp;D &lt;b&gt; Systems"))
      assertAccountedFor(r, SourceType.Dblp)
      val w = validWorks(r).head
      assertEquals(w.title, "R&D <b> Systems")
      assertEquals(w.normalizedTitle, "r d b systems")
      (w.authors.head.rawName, w.authors.head.normalizedName)
    }
    assertEquals(names.distinct, Vector(("Hans M\u00fcller", "hans muller")))
    // Every one of the 96 Latin-1 entities resolves to its code point.
    Latin1Names.zipWithIndex.foreach { case (n, i) =>
      assertEquals(dtd.entities.get(n), Some(new String(Character.toChars(160 + i))), n)
    }
  }

  test("an undefined entity is UNKNOWN_ENTITY, never guessed or dropped") {
    val (reason, c) = reasonOf(article(title = "Caf&eacutee; &notdeclared; Systems"))
    assertEquals(reason, "UNKNOWN_ENTITY")
    assertEquals(c, Map("dblp.REJECTED" -> 1, "dblp.SCHEMA_FAILURE" -> 1))
    // HTML entities outside Latin-1 are not in the dblp DTD either.
    assertEquals(reasonOf(article(title = "A &mdash; B"))._1, "UNKNOWN_ENTITY")
    // Entity names are case-sensitive: &UUML; is not &Uuml;.
    assertEquals(reasonOf(article(authors = Seq("M&UUML;ller A")))._1, "UNKNOWN_ENTITY")
  }

  test("malformed references (no semicolon, overlong name, invalid code points) are rejected") {
    val cases = Vector(
      article(title = "Fish &amp Chips"),
      article(title = "x &" + ("a" * 60) + "; y"),
      article(title = "nul &#0; char"),
      article(title = "lone &#xD800; surrogate"),
      article(title = "beyond &#x110000; unicode"),
      article(title = "bad &#xZZ; hex")
    )
    cases.foreach { x =>
      assertEquals(reasonOf(x)._1, "MALFORMED_XML", x)
    }
  }

  test("XXE: external entities in the DTD are never declared, read, or resolved") {
    val dir = Files.createTempDirectory("xxe")
    val canary = dir.resolve("canary.txt")
    Files.write(canary, "CANARY-XXE-7f3a".getBytes(StandardCharsets.UTF_8))
    val evilDtd =
      s"""<!ENTITY auml "&#228;">
         |<!ENTITY xxe SYSTEM "${canary.toUri}">
         |<!ENTITY xxe2 PUBLIC "-//X//Y" "${canary.toUri}">
         |<!ENTITY % ext SYSTEM "${canary.toUri}"> %ext;
         |""".stripMargin
    val d = DtdEntities.parse(evilDtd).fold(e => fail(e), identity)
    assertEquals(d.entities, Map("auml" -> "\u00e4"))
    val rec = article(title = "Leak &xxe; here", authors = Seq("A &xxe2;"))
    val r = scholarchain.hadoop.dblp.DblpNormalizer.normalize(
      input(SourceType.Dblp, rec, StandardCharsets.ISO_8859_1),
      Complete,
      d,
      settings
    )
    val rs = validRejects(r)
    assertEquals(rs.map(_.reasonCode), Vector("UNKNOWN_ENTITY"))
    assert(!r.emissions.toString.contains("CANARY"), "the external file was read")
    // DblpXml.parse alone, too.
    assertEquals(DblpXml.parse(rec, d).left.map(_.code), Left("UNKNOWN_ENTITY"))
  }

  test("XXE: a DOCTYPE system ID that is a path or URL is refused (no DTD path traversal)") {
    def prologOf(system: String) =
      DblpProlog.parse(latin1(
        s"""<?xml version="1.0" encoding="ISO-8859-1"?>\n<!DOCTYPE dblp SYSTEM "$system">\n<dblp>"""
      ))
    assertEquals(prologOf("dblp.dtd"), Right(DblpProlog("ISO-8859-1", "dblp.dtd")))
    for (
      bad <- Vector(
        "../../etc/passwd",
        "http://evil.example/x.dtd",
        "file:///etc/passwd",
        "..\\secret.dtd"
      )
    )
      assert(prologOf(bad).isLeft, bad)
  }

  test("XXE in ORCID XML: an internal-subset external entity is rejected and never resolved") {
    val dir = Files.createTempDirectory("xxe-orcid")
    val canary = dir.resolve("canary.txt")
    Files.write(canary, "CANARY-ORCID-91c2".getBytes(StandardCharsets.UTF_8))
    val xml =
      s"""<?xml version="1.0" encoding="UTF-8"?>
         |<!DOCTYPE r [<!ENTITY xxe SYSTEM "${canary.toUri}">]>
         |<record:record xmlns:common="http://www.orcid.org/ns/common" xmlns:record="http://www.orcid.org/ns/record" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details">
         |<common:orcid-identifier><common:path>0000-0002-1825-0097</common:path></common:orcid-identifier>
         |<person:person><person:name><personal-details:given-names>&xxe;</personal-details:given-names>
         |<personal-details:family-name>Carberry</personal-details:family-name></person:name></person:person>
         |</record:record>""".stripMargin
    val r = OrcidNormalizer.normalize(input(SourceType.Orcid, xml))
    assert(!r.emissions.toString.contains("CANARY"), "the external file was read")
    val rs = validRejects(r)
    assertEquals(rs.map(_.reasonCode), Vector("MALFORMED_XML"))
    assertEquals(counts(r), Map("orcid.REJECTED" -> 1, "orcid.SCHEMA_FAILURE" -> 1))
  }

  test("billion laughs: nested DTD entities are refused; the ORCID parser does not expand them") {
    val lol = (1 to 9).map { i =>
      val prev = if (i == 1) "lol" else s"&lol${i - 1};"
      s"""<!ENTITY lol$i "${Vector.fill(10)(prev).mkString}">"""
    }.mkString("\n")
    assert(DtdEntities.parse("""<!ENTITY lol "lol">""" + "\n" + lol).isLeft)
    val xml =
      s"""<?xml version="1.0"?>
         |<!DOCTYPE r [<!ENTITY lol "lol">
         |$lol
         |]>
         |<record xmlns:common="http://www.orcid.org/ns/common"><common:orcid-identifier><common:path>&lol9;</common:path></common:orcid-identifier></record>""".stripMargin
    val started = System.nanoTime()
    val r = OrcidNormalizer.normalize(input(SourceType.Orcid, xml))
    val seconds = (System.nanoTime() - started) / 1e9
    assert(seconds < 10.0, s"took $seconds s")
    assertEquals(validRejects(r).map(_.reasonCode), Vector("MALFORMED_XML"))
    assert(r.emissions.toString.length < 20000, "entity expansion leaked into the output")
  }

  test("DTD entity values cannot inject markup: they decode to text, not elements") {
    val d = DtdEntities
      .parse("""<!ENTITY evil "&#60;author&#62;Injected Person&#60;/author&#62;">""")
      .fold(e => fail(e), identity)
    val p = DblpXml.parse(article(title = "Hello &evil;", authors = Seq("Ann Lee")), d)
      .fold(e => fail(e.toString), identity)
    assertEquals(p.title, Some("Hello <author>Injected Person</author>"))
    assertEquals(p.authors.map(_.name), Vector("Ann Lee"))
    // A literal '&' produced by a character reference is text, not a new entity reference.
    val q = DblpXml.parse(article(title = "&#38;xxe;"), dtd).fold(e => fail(e.toString), identity)
    assertEquals(q.title, Some("&xxe;"))
  }

  // ------------------------------------------------------------------------------------------
  // CDATA, comments, look-alike tags
  // ------------------------------------------------------------------------------------------

  test("CDATA and comments inside fields are text and ignored markup respectively") {
    val r = dblp(
      article(
        title = "<![CDATA[Fast <Loose> ]]>Ty<!-- hidden -->ping",
        authors = Seq("Ann <!-- x -->Lee", "<![CDATA[Bo Kim]]>")
      )
    )
    val w = validWorks(r).head
    assertEquals(w.title, "Fast <Loose> Typing")
    assertEquals(w.normalizedTitle, "fast loose typing")
    assertEquals(w.authors.map(_.rawName), Vector("Ann Lee", "Bo Kim"))
  }

  test("CDATA and comments are opaque to the entity pre-pass (a literal & in CDATA is legal)") {
    // XML 1.0 section 2.7: CDATA content is character data, '&' needs no escaping there, and
    // references inside CDATA or comments are not expanded. The record below is well-formed.
    val r = dblp(
      article(
        key = "journals/adv/CD1",
        title = "<![CDATA[Fast & Loose &uuml;]]><!-- &undeclared; -->",
        authors = Seq("Ann Lee")
      )
    )
    assertEquals(validRejects(r).map(_.reasonCode), Vector.empty[String])
    assertEquals(validWorks(r).map(_.title), Vector("Fast & Loose &uuml;"))
  }

  test("nested look-alike tags in titles do not start or end records") {
    val title =
      "On <i>article</i> and <sub>inproceedings</sub>: the &lt;article key=\"x/y\"&gt; element"
    val file = prolog +
      article(key = "journals/adv/L1", title = title) + "\n" +
      "<articles><www>not records</www></articles>\n" +
      "<article-like key=\"x/y\">no</article-like>\n<ARTICLE key=\"x/z\">no</ARTICLE>\n" +
      article(key = "journals/adv/L2") + "\n</dblp>\n"
    val bytes = latin1(file)
    val rs = scan(bytes, 0, bytes.length.toLong)
    // <www> inside <articles> is a dblp record element, so it is (correctly) a record.
    assertEquals(
      rs.map(r => (r.element, r.status)),
      Vector(("article", Complete), ("www", Complete), ("article", Complete))
    )
    val w = validWorks(dblp(text(rs.head))).head
    assertEquals(w.title, "On article and inproceedings: the <article key=\"x/y\"> element")
    assertEquals(w.sourceRecordId, "journals/adv/L1")
  }

  test(
    "a comment or CDATA containing an end tag ends the raw record early: rejected, next intact"
  ) {
    val evil =
      """<article key="journals/adv/C1"><title>A<!-- </article> -->B</title><author>X Y</author><year>2020</year></article>"""
    val bytes = latin1(prolog + evil + "\n" + article(key = "journals/adv/C2") + "\n</dblp>\n")
    val rs = scan(bytes, 0, bytes.length.toLong)
    assertEquals(rs.size, 2)
    val first = dblp(text(rs.head))
    assertEquals(validRejects(first).map(_.reasonCode), Vector("MALFORMED_XML"))
    assertEquals(validWorks(dblp(text(rs(1)))).map(_.sourceRecordId), Vector("journals/adv/C2"))
  }

  // ------------------------------------------------------------------------------------------
  // Record boundaries and input splits
  // ------------------------------------------------------------------------------------------

  /** Records read by two readers split at byte b, compared with one reader over the file. */
  private def splitMismatches(bytes: Array[Byte]): Vector[Int] = {
    val whole = scan(bytes, 0, bytes.length.toLong).map(r => (r.offset, r.bytes.toVector))
    (0 to bytes.length).toVector.filter { b =>
      val got = (scan(bytes, 0, b.toLong) ++ scan(bytes, b.toLong, bytes.length.toLong))
        .map(r => (r.offset, r.bytes.toVector))
      got != whole
    }
  }

  test("records with entities, CDATA, multi-byte text and attributes split at every boundary") {
    val file = prolog +
      article(key = "journals/adv/S1", title = "R&amp;D &uuml; <![CDATA[x < y]]>") + "\n" +
      """<inproceedings key="conf/adv/S2" mdate="2020-01-01"><author orcid="0000-0002-1825-0097">Gr&#246;&#223;e</author><title>B</title><year>2021</year><booktitle>C</booktitle></inproceedings>""" +
      "\n<www key=\"homepages/adv/S3\"><title>H</title></www>\n" +
      article(key = "journals/adv/S4", title = "\u00e9t\u00e9") + "\n</dblp>\n"
    val bytes = latin1(file)
    assertEquals(scan(bytes, 0, bytes.length.toLong).size, 4)
    assertEquals(splitMismatches(bytes), Vector.empty[Int])
  }

  test("a fake record inside a comment or CDATA is never read, wherever the split falls") {
    val inComment = prolog +
      article(key = "journals/adv/K1") + "\n" +
      "<!-- " + article(key = "journals/adv/PHANTOM-COMMENT") + " -->\n" +
      article(key = "journals/adv/K2") + "\n</dblp>\n"
    val inCdata = prolog +
      article(
        key = "journals/adv/K3",
        title = "<![CDATA[" + "<article key=\"journals/adv/PHANTOM-CDATA\">" + "]]>"
      ) + "\n</dblp>\n"
    val failures = Vector(inComment, inCdata).map { f =>
      val bytes = latin1(f)
      val whole = scan(bytes, 0, bytes.length.toLong)
      assert(!whole.exists(r => text(r).startsWith("<article key=\"journals/adv/PHANTOM")))
      splitMismatches(bytes)
    }
    assertEquals(
      failures,
      Vector(Vector.empty[Int], Vector.empty[Int]),
      "split boundaries (byte offsets) at which a phantom record was read, per input " +
        "(comment, CDATA); the format promises each record exactly once wherever splits fall"
    )
  }

  test("a UTF-8 byte-order mark before the prolog changes nothing but offsets") {
    val body = prolog + article(key = "journals/adv/B1") + "\n</dblp>\n"
    val plain = latin1(body)
    val bom = Array[Byte](0xef.toByte, 0xbb.toByte, 0xbf.toByte) ++ plain
    assertEquals(
      DblpProlog.parse(bom.take(4096)),
      Right(DblpProlog("ISO-8859-1", "dblp-2023-06-28.dtd"))
    )
    val a = scan(plain, 0, plain.length.toLong)
    val b = scan(bom, 0, bom.length.toLong)
    assertEquals(b.map(_.offset), a.map(_.offset + 3))
    assertEquals(b.map(_.bytes.toVector), a.map(_.bytes.toVector))
    assertEquals(splitMismatches(bom), Vector.empty[Int])
  }

  test("a truncated tail is one TRUNCATED reject carrying the partial bytes") {
    val cut = """<article key="journals/adv/T2"><author>G H</author><title>Cut"""
    val bytes = latin1(prolog + article(key = "journals/adv/T1") + "\n" + cut)
    val rs = scan(bytes, 0, bytes.length.toLong)
    assertEquals(rs.map(_.status), Vector(Complete, Truncated))
    assertEquals(text(rs(1)), cut)
    val r = dblp(text(rs(1)), Truncated)
    val rej = validRejects(r)
    assertEquals(rej.map(_.reasonCode), Vector("TRUNCATED"))
    assertEquals(rej.head.rawLength, cut.length.toLong)
    assertEquals(counts(r), Map("dblp.REJECTED" -> 1, "dblp.TRUNCATED_RECORD" -> 1))
    assertAccountedFor(r, SourceType.Dblp)
  }

  test("oversize records: exactly maxRecordBytes is complete; one byte more is OVERSIZE") {
    val big = article(key = "journals/adv/O1", title = "x" * 5000)
    val next = article(key = "journals/adv/O2")
    val bytes = latin1(prolog + big + "\n" + next + "\n</dblp>\n")
    val exact = scan(bytes, 0, bytes.length.toLong, max = big.length)
    assertEquals(exact.map(_.status), Vector(Complete, Complete))
    val over = scan(bytes, 0, bytes.length.toLong, max = big.length - 1)
    assertEquals(over.map(_.status), Vector(Oversize, Complete))
    assertEquals(over.head.bytes.length, big.length - 1)
    assertEquals(text(over(1)), next)
    val small = scan(bytes, 0, bytes.length.toLong, max = 256)
    assertEquals(small.map(_.status), Vector(Oversize, Complete))
    assertEquals(small.head.bytes.length, 256)
    val r = dblp(text(small.head), Oversize)
    assertEquals(validRejects(r).map(_.reasonCode), Vector("OVERSIZE"))
    assertEquals(counts(r), Map("dblp.REJECTED" -> 1, "dblp.TRUNCATED_RECORD" -> 1))
  }

  test("an oversize record that contains a nested record-like element yields no phantom work") {
    val big = """<article key="journals/adv/O3"><title>""" + ("y" * 400) +
      """</title><note><www key="homepages/adv/Inner"/></note><author>A B</author><year>2020</year></article>"""
    val bytes = latin1(prolog + big + "\n</dblp>\n")
    val rs = scan(bytes, 0, bytes.length.toLong, max = 300)
    // Whatever the reader finds after the oversize prefix must not become a retained work.
    val outcomes = rs.map(r => dblp(text(r), r.status))
    assertEquals(outcomes.flatMap(works), Vector.empty)
    assertEquals(rs.head.status, Oversize)
    outcomes.foreach(validRejects)
  }

  test("self-closing records are complete records rejected for missing fields") {
    val bytes = latin1(prolog + """<article/>""" + "\n</dblp>\n")
    val rs = scan(bytes, 0, bytes.length.toLong)
    assertEquals(rs.map(_.status), Vector(Complete))
    assertEquals(validRejects(dblp(text(rs.head))).map(_.reasonCode), Vector("MISSING_KEY"))
  }

  test("a self-closing record with attributes does not swallow the records after it") {
    val file = prolog +
      """<www key="homepages/adv/E1" mdate="2020-01-01"/>""" + "\n" +
      article(key = "journals/adv/E2") + "\n" +
      article(key = "journals/adv/E3") + "\n</dblp>\n"
    val bytes = latin1(file)
    val rs = scan(bytes, 0, bytes.length.toLong)
    assertEquals(
      rs.map(r => (r.element, r.status)),
      Vector(("www", Complete), ("article", Complete), ("article", Complete)),
      s"raw records read: ${rs.map(r => (r.offset, r.status, text(r).take(60)))}"
    )
  }

  test("text normalization of a title made only of markup and punctuation is empty") {
    assertEquals(TextNormalization.title(" -- !!! ... \u00b7 "), "")
    assertEquals(reasonOf(article(title = "<i>...</i> --"))._1, "MISSING_TITLE")
  }
}
