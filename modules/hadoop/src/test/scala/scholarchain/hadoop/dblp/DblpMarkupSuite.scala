package scholarchain.hadoop.dblp

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import scholarchain.hadoop.TestSupport

/**
 * Record boundaries around markup (`dblp-record-boundary-v2`): self-closing records with
 * attributes, comments and CDATA sections at the top level and inside records, split
 * synchronization with small sync windows, the documented residual bound, and the entity pre-pass
 * leaving CDATA and comments alone.
 */
class DblpMarkupSuite extends munit.FunSuite {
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

  private def scan(
      bytes: Array[Byte],
      start: Long,
      end: Long,
      max: Int = 1 << 20,
      window: Int = 0
  ): Vector[ScannedRecord] = {
    val in = new ByteArrayInputStream(bytes, start.toInt, bytes.length - start.toInt)
    val s = new DblpRecordScanner(in, start, end, elements, max, window)
    Iterator.continually(s.next()).takeWhile(_.isDefined).map(_.get).toVector
  }

  private def latin1(s: String): Array[Byte] = s.getBytes(StandardCharsets.ISO_8859_1)

  private def keyOf(r: ScannedRecord): String =
    """key="([^"]+)"""".r
      .findFirstMatchIn(new String(r.bytes, StandardCharsets.ISO_8859_1))
      .map(_.group(1))
      .getOrElse("?")

  private val prolog =
    "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n" +
      "<!DOCTYPE dblp SYSTEM \"dblp-2023-06-28.dtd\">\n<dblp>\n"

  private def art(key: String, title: String = "T."): String =
    s"""<article key="$key" mdate="2020-01-01"><author>A B</author><title>$title</title>""" +
      "<year>2020</year><journal>J</journal></article>"

  private def whole(bytes: Array[Byte], window: Int) =
    scan(bytes, 0, bytes.length.toLong, window = window).map(r => (r.offset, r.bytes.toVector))

  /** Boundaries at which two readers do not reproduce the single-reader result. */
  private def splitMismatches(bytes: Array[Byte], window: Int = 0): Vector[Int] = {
    val expected = whole(bytes, window)
    (0 to bytes.length).toVector.filter { b =>
      val got =
        (scan(bytes, 0, b.toLong, window = window) ++
          scan(bytes, b.toLong, bytes.length.toLong, window = window))
          .map(r => (r.offset, r.bytes.toVector))
      got != expected
    }
  }

  // ------------------------------------------------------------------------------------------
  // Self-closing records
  // ------------------------------------------------------------------------------------------

  test("self-closing records with attributes are complete and do not swallow later records") {
    val file = prolog +
      """<www key="homepages/x/E1" mdate="2020-01-01"/>""" + "\n" +
      art("journals/x/E2") + "\n" +
      """<www key="homepages/x/a/>b" note='q"/>'/>""" + "\n" +
      art("journals/x/E3") + "\n</dblp>\n"
    val rs = scan(latin1(file), 0, file.length.toLong)
    assertEquals(
      rs.map(r => (r.element, r.status, keyOf(r))),
      Vector(
        ("www", DblpRawRecord.Complete, "homepages/x/E1"),
        ("article", DblpRawRecord.Complete, "journals/x/E2"),
        ("www", DblpRawRecord.Complete, "homepages/x/a/>b"),
        ("article", DblpRawRecord.Complete, "journals/x/E3")
      )
    )
    assertEquals(
      new String(rs.head.bytes, StandardCharsets.ISO_8859_1),
      """<www key="homepages/x/E1" mdate="2020-01-01"/>"""
    )
    assertEquals(splitMismatches(latin1(file)), Vector.empty[Int])
  }

  test("an unbalanced quote in a start tag still ends at the end tag") {
    val file = prolog + """<article key="journals/x/U1><title>T</title></article>""" + "\n" +
      art("journals/x/U2") + "\n</dblp>\n"
    val rs = scan(latin1(file), 0, file.length.toLong)
    assertEquals(rs.map(_.status), Vector(DblpRawRecord.Complete, DblpRawRecord.Complete))
    assertEquals(keyOf(rs(1)), "journals/x/U2")
  }

  // ------------------------------------------------------------------------------------------
  // Comments and CDATA
  // ------------------------------------------------------------------------------------------

  private val phantoms = prolog +
    art("journals/x/K1") + "\n" +
    "<!-- " + art("journals/x/PH1") + " -->\n" +
    "<![CDATA[" + art("journals/x/PH2") + "]]>\n" +
    art("journals/x/K2", title = "<![CDATA[<article key=\"journals/x/PH3\">]]>") + "\n" +
    art("journals/x/K3") + "\n" +
    art("journals/x/K4") + "\n</dblp>\n"

  test("top-level comments and CDATA sections are skipped with any record inside them") {
    val rs = scan(latin1(phantoms), 0, phantoms.length.toLong)
    assertEquals(
      rs.map(keyOf),
      Vector("journals/x/K1", "journals/x/K2", "journals/x/K3", "journals/x/K4")
    )
  }

  test("a phantom record in a comment or CDATA is never read, at any split boundary") {
    assertEquals(splitMismatches(latin1(phantoms)), Vector.empty[Int])
  }

  test("with a sync window smaller than the file, readers hand over exactly once") {
    val bytes = latin1(phantoms)
    // 200 bytes covers every comment and CDATA section of the fixture (each is < 150 bytes).
    assertEquals(splitMismatches(bytes, window = 200), Vector.empty[Int])
    // The hand-over is real: a reader starting early in the file returns the later records.
    val second = scan(bytes, 120L, bytes.length.toLong, window = 200).map(keyOf)
    assert(second.contains("journals/x/K4"), second.toString)
    assert(!second.exists(_.contains("PH")), second.toString)
  }

  test("many small splits with a small sync window read the samples exactly once") {
    for (
      name <- Vector(
        "dblp/dblp-synthetic-coauthorship-sample.xml",
        "dblp/dblp-2026-10-03-head-sample.xml"
      )
    ) {
      val data = Files.readAllBytes(TestSupport.samples.resolve(name))
      val expected = scan(data, 0, data.length.toLong).map(r => (r.offset, r.bytes.toVector))
      for (size <- Vector(37, 97, 256, 1000); window <- Vector(300, 1 << 20)) {
        val got = (0 until data.length by size).flatMap { s =>
          scan(data, s.toLong, math.min(s + size, data.length).toLong, window = window)
            .map(r => (r.offset, r.bytes.toVector))
        }.toVector
        assertEquals(got.map(_._1), expected.map(_._1), s"$name split $size window $window")
        assertEquals(got, expected, s"$name split $size window $window")
      }
    }
  }

  test("residual bound: only a comment still open sync-window bytes after a boundary can leak") {
    // A comment of ~760 bytes holding a record start tag. The boundary falls inside the comment,
    // 50 bytes before the phantom; the phantom's end tag is 175 bytes after the boundary.
    val pad = "x" * 300
    val file = prolog + art("journals/x/R1") + "\n<!-- " + pad + art("journals/x/PHANTOM") +
      pad + " -->\n" + art("journals/x/R2") + "\n</dblp>\n"
    val bytes = latin1(file)
    val b = file.indexOf("<article key=\"journals/x/PHANTOM") - 50
    def keys(window: Int) =
      (scan(bytes, 0, b.toLong, window = window) ++
        scan(bytes, b.toLong, bytes.length.toLong, window = window)).map(keyOf)
    // A window that reaches the comment's end: exact.
    assertEquals(keys(1000), Vector("journals/x/R1", "journals/x/R2"))
    // A window that ends inside the comment and before any poison: the documented residual.
    assertEquals(keys(100), Vector("journals/x/R1", "journals/x/PHANTOM", "journals/x/R2"))
    // The phantom's own end tag inside the window is a poison, so 200 bytes already suffice here.
    assertEquals(keys(200), Vector("journals/x/R1", "journals/x/R2"))
  }

  // ------------------------------------------------------------------------------------------
  // Entity pre-pass
  // ------------------------------------------------------------------------------------------

  private val dtd = DtdEntities.parse("""<!ENTITY uuml "&#252;">""").toOption.get

  test("the entity pre-pass copies CDATA sections and comments verbatim") {
    assertEquals(
      DblpXml.resolveEntities("<t><![CDATA[a & b &uuml;]]><!-- &nope; --> &uuml;</t>", dtd),
      Right("<t><![CDATA[a & b &uuml;]]><!-- &nope; --> &#252;</t>")
    )
    val parsed = DblpXml.parse(
      """<article key="a/b/c"><title><![CDATA[Fast & Loose &uuml;]]><!-- &x; --> &uuml;</title></article>""",
      dtd
    )
    assertEquals(parsed.map(_.title), Right(Some("Fast & Loose &uuml; ü")))
    // Outside CDATA and comments the rules are unchanged.
    assertEquals(
      DblpXml.resolveEntities("<t>a & b</t>", dtd).left.map(_.code),
      Left("MALFORMED_XML")
    )
    assertEquals(
      DblpXml.resolveEntities("<t>&nope;</t>", dtd).left.map(_.code),
      Left("UNKNOWN_ENTITY")
    )
    // An unterminated CDATA section is copied as is and left to the XML parser to reject.
    assertEquals(
      DblpXml.parse("""<article key="a/b/c"><title><![CDATA[x & y</title></article>""", dtd)
        .left.map(_.code),
      Left("MALFORMED_XML")
    )
  }
}
