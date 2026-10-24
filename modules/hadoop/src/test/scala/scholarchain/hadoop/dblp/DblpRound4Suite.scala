package scholarchain.hadoop.dblp

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

import scholarchain.core.model.SourceType
import scholarchain.core.validation.Validator
import scholarchain.hadoop.TestSupport
import scholarchain.hadoop.sources.{Emission, SourceInput}

/**
 * Phase 04 round 4: the split synchronization view honours comments and CDATA sections it entered
 * itself (test-report-02 defect 1), dblp whole-record rejects fold value violations (defect 3), and
 * character references that are not characters never produce unpaired surrogates.
 */
class DblpRound4Suite extends munit.FunSuite {
  private val elements = Set("article", "inproceedings", "www")

  private def scan(bytes: Array[Byte], start: Long, end: Long, max: Int) = {
    val in = new ByteArrayInputStream(bytes, start.toInt, bytes.length - start.toInt)
    val s = new DblpRecordScanner(in, start, end, elements, max)
    Iterator.continually(s.next()).takeWhile(_.isDefined).map(_.get).toVector
  }

  private def view(text: String): SyncView = {
    val v = new SyncView(0L, elements, 13)
    text.getBytes(StandardCharsets.ISO_8859_1).zipWithIndex.foreach { case (b, i) =>
      v.feed(b & 0xff, i.toLong)
    }
    v
  }

  private def article(key: String, title: String = "T") =
    s"""<article key="journals/x/$key"><author>A B</author><title>$title</title><year>2020</year></article>"""

  test("sync view: a record end tag or ]]> inside a comment it entered does not end the comment") {
    val inComment = view("""<!--</article><www key="homepages/x/P"/>-->""")
    assertEquals(inComment.found, -1L)
    assertEquals(inComment.lastPoison, 43L) // every poison still counts for L
    val inCdata = view("""<![CDATA[]]]]--></article><www key="homepages/x/P"/>]]>""")
    assertEquals(inCdata.found, -1L)
    // `<!-->` is not a closed comment (the terminator must lie wholly after `<!--`).
    assertEquals(view("""<!--><www key="homepages/x/P"/>-->""").found, -1L)
    val after = view("""<!-- x --><www key="homepages/x/R"/>""")
    assertEquals(after.found, 10L)
  }

  test("a comment holding fake records after the sync window is never read at any split") {
    // Minimal reproduction of the round-2 adversarial case, with the window ending between the
    // legal `-->` in R1's title and the comment.
    val max = 256
    val r1 = article("R1", "a --> b" + (" pad" * 60))
    val comment = "<!--" + article("PHANTOM") + """<www key="homepages/x/PHANTOM-W"/>-->"""
    val text = "<dblp>\n" + r1 + "\n" + comment + "\n" + article("R2") + "\n</dblp>\n"
    val bytes = text.getBytes(StandardCharsets.ISO_8859_1)
    val cStart = text.indexOf("<!--")
    val cEnd = cStart + comment.length
    val arrow = text.indexOf("-->") + 3
    val whole = scan(bytes, 0, bytes.length.toLong, max).map(r => (r.offset, r.status))
    assertEquals(whole.size, 2)
    val bad = (1 until bytes.length).filter { b =>
      (scan(bytes, 0, b.toLong, max) ++ scan(bytes, b.toLong, bytes.length.toLong, max))
        .map(r => (r.offset, r.status)) != whole
    }
    // Boundaries whose window ends after L (R1's `-->`) and before the comment: the round-2 defect.
    val probe = (1 until bytes.length).filter(x => x + max > arrow && x + max <= cStart)
    assert(probe.nonEmpty)
    assertEquals(bad.filter(probe.contains).toVector, Vector.empty[Int])
    // And nothing leaks outside the documented residual region (comment open at x + W).
    assertEquals(bad.filterNot(x => cStart < x + max && x + max < cEnd).toVector, Vector.empty[Int])
  }

  private val dtd = DtdEntities
    .parse(TestSupport.read(TestSupport.fixtureDtdDir.resolve("dblp-2023-06-28.dtd")))
    .fold(e => throw new AssertionError(e), identity)
  private val settings = DblpSettings(Set("article"), 1990, 2026, "venue-name-v1")

  private def norm(record: String) = {
    val in = SourceInput(
      SourceType.Dblp,
      "2026-10-03",
      TestSupport.RunId,
      "dblp/x.xml",
      "byte:0",
      record,
      record.getBytes(StandardCharsets.ISO_8859_1),
      2000
    )
    DblpNormalizer.normalize(in, DblpRawRecord.Complete, dtd, settings)
  }

  test("dblp: a contract reject folds the record's value violations and is the only reject") {
    // An invalid DOI link (value violation) plus an author whose name has no letters (contract).
    val r = norm(
      """<article key="journals/x/F1"><author>&#x200D;</author><title>T</title><year>2020</year><ee>https://doi.org/not-a-doi</ee></article>"""
    )
    val rs = r.emissions.collect { case Emission.Reject(x) => x }
    assertEquals(r.emissions.collect { case Emission.Work(w) => w }, Vector.empty)
    assertEquals(
      rs.map(x => (x.reasonCode, x.recordRetained)),
      Vector(("CONTRACT_VIOLATION", false))
    )
    assertEquals(
      rs.head.violations.last.path -> rs.head.violations.last.code,
      "ee[0]" -> "INVALID_DOI"
    )
    assertEquals(r.counters.sorted, Vector("dblp.REJECTED", "dblp.SCHEMA_FAILURE"))
  }

  test("character references to surrogates are errors, never unpaired surrogates in text") {
    assert(DtdEntities.parse("""<!ENTITY bad "&#xD83E;">""").isLeft)
    assert(DtdEntities.parse("""<!ENTITY big "&#x110000;">""").isLeft)
    assert(DtdEntities.parse("""<!ENTITY huge "&#99999999999;">""").isLeft)
    val r = norm(
      """<article key="journals/x/S1"><author>A B</author><title>cut &#55358;</title><year>2020</year></article>"""
    )
    assertEquals(r.emissions.collect { case Emission.Work(w) => w }, Vector.empty)
    val rs = r.emissions.collect { case Emission.Reject(x) => x }
    assertEquals(rs.size, 1)
    assertEquals(Validator.validate(rs.head), Vector.empty)
  }
}
