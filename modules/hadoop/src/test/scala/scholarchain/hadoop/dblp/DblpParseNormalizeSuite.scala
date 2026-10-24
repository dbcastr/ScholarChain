package scholarchain.hadoop.dblp

import java.nio.charset.StandardCharsets
import java.nio.file.Files

import scholarchain.core.ids.{AuthorMentionId, ContentHash}
import scholarchain.core.model.{SourceSnapshot, SourceType, WorkRecord}
import scholarchain.core.validation.Validator
import scholarchain.hadoop.TestSupport
import scholarchain.hadoop.mr.Counters
import scholarchain.hadoop.sources.{Emission, NormalizeResult, SourceInput}

class DblpParseNormalizeSuite extends munit.FunSuite {
  private val dtd = DtdEntities
    .parse(TestSupport.read(TestSupport.fixtureDtdDir.resolve("dblp-2023-06-28.dtd")))
    .fold(e => throw new AssertionError(e), identity)
  private val settings =
    DblpSettings(Set("article", "inproceedings", "incollection"), 1990, 2026, "venue-name-v1")

  private def input(record: String): SourceInput = {
    val bytes = record.getBytes(StandardCharsets.ISO_8859_1)
    SourceInput(
      SourceType.Dblp,
      "2026-10-03",
      TestSupport.RunId,
      "dblp/x.xml",
      "byte:7",
      record,
      bytes,
      2000
    )
  }

  private def norm(record: String, status: String = DblpRawRecord.Complete): NormalizeResult =
    DblpNormalizer.normalize(input(record), status, dtd, settings)

  private def works(r: NormalizeResult): Vector[WorkRecord] =
    r.emissions.collect { case Emission.Work(w) => w }
  private def rejects(r: NormalizeResult) = r.emissions.collect { case Emission.Reject(x) => x }

  private val synthetic = new String(
    Files.readAllBytes(TestSupport.samples.resolve("dblp/dblp-synthetic-coauthorship-sample.xml")),
    StandardCharsets.ISO_8859_1
  )
  private def record(key: String): String = {
    val start = synthetic.lastIndexOf('<', synthetic.indexOf(s"""key="$key""""))
    val element = synthetic.substring(start + 1).takeWhile(_.isLetter)
    synthetic.substring(start, synthetic.indexOf(s"</$element>", start) + element.length + 3)
  }

  test("DTD entity declarations are read; parameter entities are ignored") {
    assertEquals(dtd.entities.get("uuml"), Some("ü"))
    assertEquals(dtd.entities.get("eacute"), Some("é"))
    assert(!dtd.entities.contains("field"))
    assert(DtdEntities.parse("""<!ENTITY bad "&nope;">""").isLeft)
  }

  test("the real dblp DTD format (entity lines with trailing comments) parses") {
    val text = """<!ENTITY reg   "&#174;">
                 |    <!ENTITY Agrave  "&#192;" ><!-- capital A, grave accent -->
                 |<!ENTITY % titlecontents "#PCDATA|sub">""".stripMargin
    assertEquals(DtdEntities.parse(text).map(_.entities), Right(Map("reg" -> "®", "Agrave" -> "À")))
  }

  test("prolog: encoding and DOCTYPE system ID are read from the file head") {
    val head = synthetic.take(200).getBytes(StandardCharsets.ISO_8859_1)
    assertEquals(DblpProlog.parse(head), Right(DblpProlog("ISO-8859-1", "dblp-2023-06-28.dtd")))
    assert(DblpProlog.parse("<dblp>".getBytes(StandardCharsets.US_ASCII)).isLeft)
  }

  test("parse: entities resolved, title markup flattened, authors in order with ORCIDs, ees kept") {
    val p = DblpXml.parse(record("journals/scholarchain-synthetic/VarnquistQO21"), dtd).toOption.get
    assertEquals(p.element, "article")
    assertEquals(
      p.authors.map(_.name),
      Vector("Ilsa Varnquist 0001", "Tomasz Qüellen", "Adaeze Okonkwo-Lind")
    )
    assertEquals(
      p.authors.map(_.orcid),
      Vector(Some("0000-0000-0000-001X"), None, Some("0000-0000-0000-0028"))
    )
    assertEquals(p.title, Some("Bounded Coauthor Graphs for Temporal Collaboration Analysis."))
    assertEquals(p.year, Some("2021"))
    assertEquals(p.journal, Some("ScholarChain Synth. J."))
    assertEquals(p.ees, Vector(DblpEe(0, "https://doi.org/10.5555/SCHOLARCHAIN-SYNTHETIC.0001")))
    assertEquals(p.urls.size, 1)
  }

  test(
    "parse: an entity the DTD does not declare is UNKNOWN_ENTITY, malformed XML is MALFORMED_XML"
  ) {
    assertEquals(
      DblpXml.parse(
        """<article key="a/b"><title>&bogus;</title></article>""",
        dtd
      ).left.map(_.code),
      Left("UNKNOWN_ENTITY")
    )
    assertEquals(
      DblpXml.parse("""<article key="a/b"><title>x</article>""", dtd).left.map(_.code),
      Left("MALFORMED_XML")
    )
  }

  test(
    "normalize: a dblp article becomes a valid WorkRecord with ordered mentions and provenance"
  ) {
    val raw = record("journals/scholarchain-synthetic/VarnquistQO21")
    val r = norm(raw)
    val w = works(r).head
    assertEquals(w.workId, "doi:10.5555/scholarchain-synthetic.0001")
    assertEquals(w.doi, Some("10.5555/scholarchain-synthetic.0001"))
    assertEquals(w.dblpKey, Some("journals/scholarchain-synthetic/VarnquistQO21"))
    assertEquals(w.normalizedTitle, "bounded coauthor graphs for temporal collaboration analysis")
    assertEquals(w.year, Some(2021))
    assertEquals(w.recordType, Some("article"))
    assertEquals(w.authors.map(_.position), Vector(1, 2, 3))
    assertEquals(
      w.authors.map(_.normalizedName),
      Vector("ilsa varnquist", "tomasz quellen", "adaeze okonkwo-lind")
    )
    assertEquals(w.authors.map(_.rawName).head, "Ilsa Varnquist 0001")
    assertEquals(
      w.authors.map(_.mentionId),
      (1 to 3).map(i =>
        AuthorMentionId.of(SourceType.Dblp, w.sourceRecordId, i).toOption.get
      ).toVector
    )
    assertEquals(w.provenance.sources, Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")))
    assertEquals(
      w.provenance.sourceRecordIds,
      Vector("journals/scholarchain-synthetic/VarnquistQO21")
    )
    assertEquals(w.provenance.runId, TestSupport.RunId)
    assertEquals(w.provenance.producerVersion, "dblp-normalize-v1")
    assertEquals(
      w.provenance.contentHash,
      Some(ContentHash.ofBytes(raw.getBytes(StandardCharsets.ISO_8859_1)))
    )
    assert(w.venueId.exists(_.startsWith("sc-venue:venue-name-v1:")))
    assertEquals(Validator.validate(w), Vector.empty)
    assertEquals(r.counters, Vector("dblp.ACCEPTED"))
    assert(r.emissions.exists {
      case Emission.VenueRec(v, 1) => v.name == "ScholarChain Synth. J."; case _ => false
    })
  }

  test("normalize: a record without year is rejected (MISSING_YEAR), never defaulted") {
    val r = norm(record("journals/scholarchain-synthetic/Aranwyn00"))
    assertEquals(works(r), Vector.empty)
    assertEquals(rejects(r).map(_.reasonCode), Vector("MISSING_YEAR"))
    assertEquals(r.counters.toSet, Set("dblp.REJECTED", s"dblp.${Counters.MissingRequiredField}"))
    assertEquals(rejects(r).head.sourceRecordId, Some("journals/scholarchain-synthetic/Aranwyn00"))
    assertEquals(rejects(r).head.inputLocator, "byte:7")
  }

  test(
    "normalize: unsupported record types and records without authors are rejected with reasons"
  ) {
    assertEquals(
      rejects(norm(record("conf/scholarchain-synthetic/2022"))).map(_.reasonCode),
      Vector("UNSUPPORTED_RECORD_TYPE")
    )
    assertEquals(
      rejects(norm(record("homepages/scholarchain-synthetic/1"))).map(_.reasonCode),
      Vector("UNSUPPORTED_RECORD_TYPE")
    )
    val noAuthor = """<article key="j/x/1"><title>T.</title><year>2020</year></article>"""
    assertEquals(rejects(norm(noAuthor)).map(_.reasonCode), Vector("NO_AUTHORS"))
  }

  test("normalize: an invalid ORCID attribute keeps the record and writes a value reject") {
    val r = norm(record("journals/scholarchain-synthetic/KitahameT99"))
    val w = works(r).head
    assertEquals(w.authors.map(_.orcid), Vector(None, None))
    val rj = rejects(r)
    assertEquals(rj.map(_.reasonCode), Vector("INVALID_ORCID"))
    assert(rj.head.recordRetained)
    assert(r.counters.contains("dblp.INVALID_IDENTIFIER"))
    assert(r.counters.contains("dblp.ACCEPTED"))
  }

  test(
    "normalize: two different DOIs are a conflict; no DOI is guessed, the dblp key is the work ID"
  ) {
    val rec =
      """<article key="j/x/Two"><author>A B</author><title>T.</title><year>2020</year><journal>J</journal>
        |<ee>https://doi.org/10.1/a</ee><ee>https://doi.org/10.1/b</ee><ee>https://www.wikidata.org/entity/Q1</ee></article>""".stripMargin
    val r = norm(rec)
    val w = works(r).head
    assertEquals(w.doi, None)
    assertEquals(w.workId, "dblp:j/x/Two")
    assertEquals(rejects(r).map(_.reasonCode), Vector("MULTIPLE_DOIS"))
    // the same DOI twice (case variants) is one DOI
    val same = rec.replace("10.1/b", "10.1/A")
    assertEquals(works(norm(same)).head.workId, "doi:10.1/a")
  }

  test("normalize: missing key, malformed key, bad year, out-of-window, truncated record") {
    def reason(rec: String, status: String = DblpRawRecord.Complete) =
      rejects(norm(rec, status)).map(_.reasonCode)
    assertEquals(
      reason("""<article><author>A</author><title>T</title><year>2020</year></article>"""),
      Vector("MISSING_KEY")
    )
    assertEquals(
      reason(
        """<article key="nokeyslash"><author>A</author><title>T</title><year>2020</year></article>"""
      ),
      Vector("MALFORMED_KEY")
    )
    assertEquals(
      reason(
        """<article key="a/b"><author>A</author><title>T</title><year>20x0</year></article>"""
      ),
      Vector("MALFORMED_YEAR")
    )
    assertEquals(
      reason(
        """<article key="a/b"><author>A</author><title>T</title><year>1985</year></article>"""
      ),
      Vector("YEAR_OUT_OF_WINDOW")
    )
    assertEquals(
      reason("""<article key="a/b"><author>A</author>""", DblpRawRecord.Truncated),
      Vector("TRUNCATED")
    )
    assertEquals(
      norm("""<article key="a/b"><author>A</author>""", DblpRawRecord.Truncated).counters.toSet,
      Set("dblp.REJECTED", "dblp.TRUNCATED_RECORD")
    )
  }

  test("normalize: duplicate author names in one record stay two positions") {
    val w = works(norm(record("conf/scholarchain-synthetic/VarnquistM22"))).head
    assertEquals(
      w.authors.map(_.normalizedName),
      Vector("ilsa varnquist", "lorenzo meridan", "lorenzo meridan")
    )
    assertEquals(w.authors.map(_.mentionId).distinct.size, 3)
  }
}
