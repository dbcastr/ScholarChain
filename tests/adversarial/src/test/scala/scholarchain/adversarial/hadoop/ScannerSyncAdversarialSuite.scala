package scholarchain.adversarial.hadoop

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.hadoop.dblp.{DblpRecordScanner, ScannedRecord}

/**
 * Adversarial checks of the split synchronization design of the dblp record scanner (format
 * `dblp-record-boundary-v2`, hadoop round 3).
 *
 * The scanner promises (scaladoc of DblpRecordInputFormat, corrected in hadoop round 4): every
 * record is read exactly once wherever split boundaries fall, except at a boundary `x` where one of
 * these is open at `x + W` (`W` = the sync window = `maxRecordBytes`):
 *   - an XML comment or CDATA section, whatever it contains;
 *   - a record that contains a nested record start tag.
 * These tests check both halves of that statement: constructs that close within the window never
 * leak at any boundary, and constructs longer than the window leak only at boundaries inside the
 * documented residual region, never elsewhere. A seeded generator plants the text the bound warns
 * about (`<![CDATA[` inside comments, `-->` inside CDATA, fake records and end tags, `<!-->`,
 * `<!--->`) and checks the bound literally at every boundary.
 */
class ScannerSyncAdversarialSuite extends munit.FunSuite {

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

  private def scan(bytes: Array[Byte], start: Long, end: Long, max: Int): Vector[ScannedRecord] = {
    val in = new ByteArrayInputStream(bytes, start.toInt, bytes.length - start.toInt)
    val s = new DblpRecordScanner(in, start, end, elements, max)
    Iterator.continually(s.next()).takeWhile(_.isDefined).map(_.get).toVector
  }

  private def text(r: ScannedRecord): String = new String(r.bytes, StandardCharsets.ISO_8859_1)

  private def latin1(s: String): Array[Byte] = s.getBytes(StandardCharsets.ISO_8859_1)

  private val prolog =
    "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n" +
      "<!DOCTYPE dblp SYSTEM \"dblp-2023-06-28.dtd\">\n<dblp>\n"

  /** Split boundaries `b` at which two readers ([0,b) and [b,len)) disagree with one reader. */
  private def splitMismatches(bytes: Array[Byte], max: Int): Vector[Int] = {
    val whole =
      scan(bytes, 0, bytes.length.toLong, max).map(r => (r.offset, r.status, r.bytes.toVector))
    (1 until bytes.length).toVector.filter { b =>
      val got = (scan(bytes, 0, b.toLong, max) ++ scan(bytes, b.toLong, bytes.length.toLong, max))
        .map(r => (r.offset, r.status, r.bytes.toVector))
      got != whole
    }
  }

  /** What the two readers of the first mismatching boundary returned, for failure messages. */
  private def diagnose(bytes: Array[Byte], max: Int, bs: Vector[Int]): String =
    bs.headOption.fold("") { b =>
      def show(rs: Vector[ScannedRecord]) =
        rs.map(r => s"${r.offset}:${r.status}:${esc(text(r).take(45))}").mkString("\n    ")
      s"first mismatch at boundary $b (${bs.size} in total)\n  whole:\n    " +
        show(scan(bytes, 0, bytes.length.toLong, max)) +
        s"\n  reader [0,$b):\n    " + show(scan(bytes, 0, b.toLong, max)) +
        s"\n  reader [$b,end):\n    " + show(scan(bytes, b.toLong, bytes.length.toLong, max))
    }

  /** Builds a file while recording the byte span `[start, end)` of named constructs. */
  private final class Layout {
    private val sb = new StringBuilder(prolog)
    private var spans = Vector.empty[(String, Int, Int)]
    def add(s: String): Layout = { sb.append(s); this }
    def span(label: String, s: String): Layout = {
      val start = sb.length
      sb.append(s)
      spans :+= ((label, start, sb.length))
      this
    }
    def spanAt(label: String, start: Int, end: Int): Layout = {
      spans :+= ((label, start, end))
      this
    }
    def bytes: Array[Byte] = latin1(sb.toString)
    def all: Vector[(String, Int, Int)] = spans
  }

  /**
   * The documented residual region of a construct `[start, end)` for window `w`: the boundaries `x`
   * at which the construct is still open at `x + w`, that is `start < x + w < end`.
   */
  private def residual(spans: Vector[(String, Int, Int)], w: Int)(x: Int): Boolean =
    spans.exists { case (_, start, end) => start < x + w && x + w < end }

  private def fake(key: String): String = article(key = s"journals/adv/PHANTOM-$key")

  test("comments and CDATA with fake records: exactly once at every split when the file < W") {
    // The whole file fits in the sync window, so no boundary x has x + W inside a construct: the
    // documented residual region is empty and every boundary must agree with one reader.
    val max = 1 << 16
    val l = new Layout()
      .add(article(key = "journals/adv/S1") + "\n")
      .add("<!--" + fake("C1") + ("z" * 600) + "<www key=\"homepages/adv/PHANTOM-C2\"/>" + " -->\n")
      // `-->` is legal in character data; it is a sync poison inside a record.
      .add(article(key = "journals/adv/S2", title = "flow a --> b") + "\n")
      // A top-level CDATA section holding a fake record (not well-formed dblp, but scanned).
      .add("<![CDATA[" + fake("D1") + ("q" * 400) + "]]>\n")
      // A CDATA section inside a record holding a comment terminator and a fake start tag.
      .add(
        article(
          key = "journals/adv/S3",
          title = "<![CDATA[ x --> <article key=\"journals/adv/PHANTOM-D2\"> y ]]>"
        ) + "\n"
      )
      .add(article(key = "journals/adv/S4") + "\n</dblp>\n")
    val bytes = l.bytes
    assert(bytes.length < max)
    val whole = scan(bytes, 0, bytes.length.toLong, max)
    assertEquals(
      whole.map(r => (r.element, r.status, text(r).take(40))),
      Vector(
        ("article", Complete, """<article key="journals/adv/S1" mdate="20"""),
        ("article", Complete, """<article key="journals/adv/S2" mdate="20"""),
        ("article", Complete, """<article key="journals/adv/S3" mdate="20"""),
        ("article", Complete, """<article key="journals/adv/S4" mdate="20""")
      )
    )
    val bad = splitMismatches(bytes, max)
    assertEquals(bad.size, 0, diagnose(bytes, max, bad))
  }

  test("well-formed input with W < file: leaks only inside the documented residual region") {
    val max = 256
    val l = new Layout()
      .add(article(key = "journals/adv/R1") + "\n")
      .span("short comment", "<!--" + fake("short") + "-->")
      .add("\n" + article(key = "journals/adv/R2", title = "a --> b") + "\n")
      .span(
        "long comment",
        "<!--" + fake("L1") + ("z" * 300) + fake("L2") + ("z" * 150) + "-->"
      )
      .add("\n" + article(key = "journals/adv/R3") + "\n")
      .span("CDATA", "<![CDATA[" + ("q" * 200) + fake("L3") + ("q" * 250) + "]]>")
      .add("\n" + article(key = "journals/adv/R4") + "\n" + article(key = "journals/adv/R5"))
      .add("\n</dblp>\n")
    val bytes = l.bytes
    val whole = scan(bytes, 0, bytes.length.toLong, max)
    assertEquals(
      whole.map(r => text(r).take(40)).filter(_.contains("PHANTOM")),
      Vector.empty[String]
    )
    assertEquals(whole.size, 5)
    val outside = splitMismatches(bytes, max).filterNot(residual(l.all, max))
    assertEquals(
      outside.size,
      0,
      s"boundaries outside the residual region that read a record twice or not at all: " +
        s"$outside; spans ${l.all}; " + diagnose(bytes, max, outside)
    )
  }

  test("a closed comment that starts after x + W is never read as records") {
    // Minimal case. The window [x, x + W) ends inside R1, after the legal `-->` text in its title
    // (the last poison, L). The comment after R1 opens and closes after x + W, so it is outside
    // the documented residual region. Scanning from L, the sync view enters the comment
    // correctly, but the fake `</article>` inside the comment is also a poison and restarts the
    // top-level state, so the fake `<www>` after it becomes sync(x) and is read as a record.
    val max = 256
    val r1 = article(key = "journals/adv/M1", title = "a --> b" + (" pad" * 20))
    val l = new Layout()
      .add(r1 + "\n")
      .span("comment", "<!--" + fake("M") + "<www key=\"homepages/adv/PHANTOM-W\"/>-->")
      .add("\n" + article(key = "journals/adv/M2") + "\n</dblp>\n")
    val bytes = l.bytes
    val (_, cStart, _) = l.all.head
    // Boundaries in R1 whose window ends after R1's `-->` and before the comment opens.
    val arrow = new String(bytes, StandardCharsets.ISO_8859_1).indexOf("-->") + 3
    val probe = (1 until bytes.length).filter(x => x + max > arrow && x + max <= cStart)
    assert(
      probe.nonEmpty,
      "fixture: some boundary must have its window end between L and the comment"
    )
    val bad = splitMismatches(bytes, max).filter(probe.contains)
    assertEquals(bad.size, 0, s"$bad; comment span ${l.all}; " + diagnose(bytes, max, bad))
  }

  test("an OVERSIZE record with a nested record tag leaks only inside its residual region") {
    val max = 300
    val big = """<article key="journals/adv/OV1"><title>""" + ("y" * 400) +
      """</title><note><www key="homepages/adv/Inner"/></note>""" + ("w" * 300) +
      """<author>A B</author><year>2020</year></article>"""
    val l = new Layout()
      .add(article(key = "journals/adv/OV0") + "\n")
      .span("oversize record", big)
      .add("\n" + article(key = "journals/adv/OV2") + "\n</dblp>\n")
    val bytes = l.bytes
    val whole = scan(bytes, 0, bytes.length.toLong, max)
    assertEquals(whole.head.status, Complete)
    assertEquals(whole(1).status, Oversize)
    assert(text(whole.last).startsWith("""<article key="journals/adv/OV2""""))
    val outside = splitMismatches(bytes, max).filterNot(residual(l.all, max))
    assertEquals(outside.size, 0, s"$outside; spans ${l.all}; " + diagnose(bytes, max, outside))
  }

  test("self-closing records: quoted '>' and '/>', spaces, and newlines; exact at every split") {
    val recs = Vector(
      """<www key="homepages/adv/a>b" mdate="2020-01-01"/>""",
      """<www key='homepages/adv/Q' />""",
      """<person key="persons/adv/x/>y" mdate="2020-01-01"><author>P Q</author></person>""",
      "<www key=\"homepages/adv/T\"\n  mdate=\"2020-01-01\"\n/>",
      article(key = "journals/adv/SC1")
    )
    val bytes = latin1(prolog + recs.mkString("\n") + "\n</dblp>\n")
    val whole = scan(bytes, 0, bytes.length.toLong, 1 << 20)
    assertEquals(whole.map(text), recs)
    assertEquals(whole.map(_.status).distinct, Vector(Complete))
    assertEquals(splitMismatches(bytes, 1 << 20), Vector.empty[Int])
  }

  test("an unbalanced quote in a self-closing start tag is rejected and fabricates nothing") {
    // Not well-formed: the attribute value never closes. Whatever the scanner does, it must not
    // emit a COMPLETE record that silently contains the following records' bytes, and the
    // following records must either be read or be inside a non-COMPLETE (rejected) raw record.
    val bad = """<www key="homepages/adv/U1/>"""
    val after = Vector(article(key = "journals/adv/U2"), article(key = "journals/adv/U3"))
    val bytes = latin1(prolog + bad + "\n" + after.mkString("\n") + "\n</dblp>\n")
    val whole = scan(bytes, 0, bytes.length.toLong, 1 << 20)
    val completeTexts = whole.filter(_.status == Complete).map(text)
    assert(
      !completeTexts.exists(t => t.startsWith("<www") && t.contains("journals/adv/U2")),
      s"a COMPLETE www record swallowed the next article: ${whole.map(r =>
          (r.status, text(r).take(80))
        )}"
    )
    val lost = after.filterNot(a =>
      completeTexts.contains(a) ||
        whole.exists(r => r.status != Complete && text(r).contains(a))
    )
    assertEquals(lost, Vector.empty[String])
    whole.foreach(r => validRejects(dblp(text(r), r.status)))
  }

  // ------------------------------------------------------------------------------------------
  // The corrected residual bound, checked on generated files
  // ------------------------------------------------------------------------------------------

  /**
   * A random file of top-level records, comments, and CDATA sections whose contents are the
   * misleading text the scaladoc names. Every comment and CDATA section (top level or inside a
   * record) and every record holding a nested record start tag is recorded as a residual span.
   * Records are shorter than the window, so none is OVERSIZE.
   */
  private def generated(seed: Long, w: Int): (Array[Byte], Vector[(String, Int, Int)], Int) = {
    val rnd = new scala.util.Random(seed)
    def pick[A](xs: Vector[A]): A = xs(rnd.nextInt(xs.size))
    def filler(n: Int) = "z" * rnd.nextInt(n)
    val fakes = Vector(
      """<article key="journals/g/PHANTOM">""",
      """<www key="homepages/g/PHANTOM"/>""",
      """<inproceedings key="conf/g/PHANTOM"><title>p</title></inproceedings>""",
      "</article>",
      "</www>"
    )
    val inComment = fakes ++ Vector("<![CDATA[", "]]>", "<!--", "- -", "]]", "->")
    val inCdata = fakes ++ Vector("-->", "<!--", "<![CDATA[", "]]", "]>", "--")
    val l = new Layout()
    var real = 0
    def comment(body: Vector[String]): String =
      pick(Vector("<!--", "<!-->", "<!--->")) + body.mkString(filler(20)) + filler(w) + "-->"
    def cdata(body: Vector[String]): String =
      "<![CDATA[" + body.mkString(filler(20)) + filler(w) + "]]>"
    for (i <- 0 until 6 + rnd.nextInt(6)) {
      rnd.nextInt(6) match {
        case 0 =>
          l.span("comment", comment(Vector.fill(1 + rnd.nextInt(3))(pick(inComment))))
        case 1 =>
          l.span("cdata", cdata(Vector.fill(1 + rnd.nextInt(3))(pick(inCdata))))
        case 2 =>
          real += 1
          l.add(s"""<www key="homepages/g/w$i" a="x>y/>z"/>""")
        case _ =>
          real += 1
          // Inside a record: legal `-->` text, and possibly a comment or CDATA section without
          // a record end tag (a record ends at its first end tag, so none may hide inside).
          val el = pick(Vector("article", "inproceedings"))
          val inner = rnd.nextInt(4) match {
            case 0 => "<!--" + pick(Vector("<![CDATA[", "]]>", "<www key=\"x/PH\"/>")) + "-->"
            case 1 => "<![CDATA[" + pick(Vector("-->", "<!--", "<article key=\"x/PH\">")) + "]]>"
            case _ => ""
          }
          val rec = s"""<$el key="g/r$i"><title>a --> b$inner</title><year>2020</year></$el>"""
          assert(rec.length < w, "fixture: records are shorter than the window")
          if (inner.nonEmpty) {
            // The inner construct is a residual span of its own; a fake start tag inside it
            // also makes the whole record one.
            val start = l.bytes.length
            l.add(rec)
            val innerAt = start + rec.indexOf(inner)
            l.spanAt("inner", innerAt, innerAt + inner.length)
            if (inner.contains("<www") || inner.contains("<article"))
              l.spanAt("record with nested start tag", start, start + rec.length): Unit
          } else l.add(rec)
      }
      l.add(pick(Vector("\n", " ", "")))
    }
    l.add("\n</dblp>\n")
    (l.bytes, l.all, real)
  }

  test("generated files: every split outside the corrected residual region is exact") {
    val failures = for {
      seed <- (1L to 40L).toVector
      w <- Vector(128, 192)
      (bytes, spans, real) = generated(seed * 7919 + w, w)
      whole = scan(bytes, 0, bytes.length.toLong, w)
      outside = splitMismatches(bytes, w).filterNot(residual(spans, w))
      problem <- Vector(
        Option.when(whole.map(text).exists(_.contains("PHANTOM")) || whole.size != real)(
          s"seed $seed W $w: one reader read ${whole.size} records, expected $real: " +
            whole.map(r => esc(text(r).take(40))).mkString(" | ")
        ),
        Option.when(outside.nonEmpty)(
          s"seed $seed W $w: boundaries outside the residual region: $outside; spans $spans; " +
            diagnose(bytes, w, outside)
        )
      ).flatten
    } yield problem
    assertEquals(failures.take(3), Vector.empty[String])
  }

  test("a comment holding '<![CDATA[' and fake records, closed before x + W, never leaks") {
    // The case the corrected scaladoc names: a CDATA opener inside a comment could mislead a
    // view that entered the comment; as long as the comment closes before x + W it must not.
    val max = 200
    val l = new Layout()
      .add(article(key = "journals/adv/K1", title = "a --> b") + "\n")
      .span("comment", "<!--<![CDATA[" + fake("K") + "<www key=\"homepages/adv/PHANTOM-K\"/>-->")
      .add("\n" + article(key = "journals/adv/K2") + "\n")
      .span("cdata", "<![CDATA[ x ]]>")
      .add("\n" + article(key = "journals/adv/K3") + "\n</dblp>\n")
    val bytes = l.bytes
    assertEquals(
      scan(bytes, 0, bytes.length.toLong, max).map(r => text(r).take(31)),
      Vector(
        """<article key="journals/adv/K1" """,
        """<article key="journals/adv/K2" """,
        """<article key="journals/adv/K3" """
      )
    )
    val outside = splitMismatches(bytes, max).filterNot(residual(l.all, max))
    assertEquals(outside, Vector.empty[Int], s"spans ${l.all}; " + diagnose(bytes, max, outside))
  }
}
