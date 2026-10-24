package scholarchain.hadoop.sources

import java.nio.charset.StandardCharsets

import org.apache.hadoop.io.Text
import scholarchain.core.model.{RejectRecord, SourceType}
import scholarchain.hadoop.TestSupport
import scholarchain.hadoop.dblp.{DblpNormalizer, DblpRawRecord, DblpSettings, DtdEntities}
import scholarchain.hadoop.jobs.NormalizeJob

/**
 * Round 6, review finding 2: repeated invalid values inside one record give distinct reject paths
 * (dblp `ee[i]`, ORCID `works.external-id[k]` and `organization[k]`), so no two retained rejects of
 * one record are byte-identical; and the reject reducer counts whatever it collapses.
 */
class RejectIndexSuite extends munit.FunSuite {
  private val dtd = DtdEntities
    .parse(TestSupport.read(TestSupport.fixtureDtdDir.resolve("dblp-2023-06-28.dtd")))
    .fold(e => throw new AssertionError(e), identity)
  private val settings =
    DblpSettings(Set("article", "inproceedings", "incollection"), 1990, 2026, "venue-name-v1")

  private def dblp(record: String): NormalizeResult = {
    val bytes = record.getBytes(StandardCharsets.ISO_8859_1)
    val in = SourceInput(
      SourceType.Dblp,
      "2026-10-03",
      TestSupport.RunId,
      "dblp/x.xml",
      "byte:7",
      record,
      bytes,
      2000
    )
    DblpNormalizer.normalize(in, DblpRawRecord.Complete, dtd, settings)
  }

  private def rejects(r: NormalizeResult): Vector[RejectRecord] =
    r.emissions.collect { case Emission.Reject(x) => x }
  private def counts(r: NormalizeResult): Map[String, Int] =
    r.counters.groupBy(identity).map { case (k, v) => k -> v.size }
  private def paths(r: NormalizeResult): Vector[(String, String)] =
    rejects(r).flatMap(_.violations.map(v => (v.path, v.code)))
  private def json(r: RejectRecord): String = upickle.default.write(r)

  test("dblp: the same invalid DOI link twice gives ee[i] paths at the source <ee> ordinals") {
    // ee ordinals: 0 a non-DOI link, 1 an empty element, 2 and 4 the same bad DOI link, 3 a valid
    // DOI link. Empty and non-DOI elements still count, so the paths are ee[2] and ee[4].
    val r = dblp(
      """<article key="journals/x/Y1"><author>Ann Lee</author><title>T</title><year>2020</year>""" +
        "<journal>J</journal><ee>https://example.org/paper</ee><ee> </ee>" +
        "<ee>https://doi.org/not-a-doi</ee><ee>https://doi.org/10.1234/ok</ee>" +
        "<ee>https://doi.org/not-a-doi</ee></article>"
    )
    assertEquals(paths(r), Vector(("ee[2]", "INVALID_DOI"), ("ee[4]", "INVALID_DOI")))
    assert(rejects(r).forall(_.recordRetained))
    val js = rejects(r).map(json)
    assertEquals(js.distinct.size, 2, "the two rejects must not be byte-identical")
    assertEquals(counts(r)("dblp.INVALID_IDENTIFIER"), 2)
    assertEquals(counts(r)("dblp.ACCEPTED"), 1)
  }

  test("dblp: MULTIPLE_DOIS stays unindexed (a violation about the whole ee list)") {
    val r = dblp(
      """<article key="journals/x/Y2"><author>Ann Lee</author><title>T</title><year>2020</year>""" +
        "<journal>J</journal><ee>https://doi.org/10.1234/a</ee><ee>https://doi.org/10.1234/b</ee>" +
        "</article>"
    )
    assertEquals(paths(r), Vector(("ee", "MULTIPLE_DOIS")))
  }

  private def orcidXml(body: String) =
    s"""<?xml version="1.0" encoding="UTF-8"?>
       |<record:record xmlns:common="http://www.orcid.org/ns/common" xmlns:record="http://www.orcid.org/ns/record" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details" xmlns:activities="http://www.orcid.org/ns/activities" xmlns:work="http://www.orcid.org/ns/work" xmlns:employment="http://www.orcid.org/ns/employment">
       |<common:orcid-identifier><common:path>0000-0002-1825-0097</common:path></common:orcid-identifier>
       |<person:person><person:name><personal-details:given-names>Josiah</personal-details:given-names></person:name></person:person>
       |<activities:activities-summary>$body</activities:activities-summary>
       |</record:record>""".stripMargin

  private def extId(t: String, v: String, rel: String = "self") =
    s"<common:external-id><common:external-id-type>$t</common:external-id-type>" +
      s"<common:external-id-value>$v</common:external-id-value>" +
      s"<common:external-id-relationship>$rel</common:external-id-relationship></common:external-id>"

  private def org(name: String, ror: Option[String]) =
    s"<common:organization><common:name>$name</common:name>" +
      ror.fold("")(r =>
        "<common:disambiguated-organization>" +
          s"<common:disambiguated-organization-identifier>$r</common:disambiguated-organization-identifier>" +
          "<common:disambiguation-source>ROR</common:disambiguation-source>" +
          "</common:disambiguated-organization>"
      ) + "</common:organization>"

  test("ORCID: one invalid DOI in two work summaries gives works.external-id[k] ordinals") {
    // external-id elements inside works, document order: 0 bad DOI (group), 1 an ISBN, 2 bad DOI
    // (work summary), 3 a valid DOI, 4 the bad DOI again but part-of (not self: not read).
    val body =
      "<activities:works><activities:group><common:external-ids>" + extId("doi", "not-a-doi") +
        extId("isbn", "123") + "</common:external-ids><work:work-summary><common:external-ids>" +
        extId("doi", "not-a-doi") + extId("doi", "10.1234/ok") +
        extId("doi", "not-a-doi", "part-of") +
        "</common:external-ids></work:work-summary></activities:group></activities:works>"
    val r = OrcidNormalizer.normalize(TestSupport.input(SourceType.Orcid, orcidXml(body)))
    assertEquals(
      paths(r),
      Vector(("works.external-id[0]", "INVALID_DOI"), ("works.external-id[2]", "INVALID_DOI"))
    )
    assertEquals(rejects(r).map(json).distinct.size, 2)
    assertEquals(counts(r)("orcid.INVALID_IDENTIFIER"), 2)
    val profile = r.emissions.collect { case Emission.Profile(p) => p }
    assertEquals(profile.map(_.workDois), Vector(Vector("10.1234/ok")))
  }

  test("ORCID: one invalid ROR in two organizations gives organization[k] ordinals") {
    // organization elements, document order: 0 without disambiguation, 1 a bad ROR, 2 a valid
    // ROR, 3 the same bad ROR again.
    val body =
      "<activities:employments><employment:employment-summary>" + org("A", None) +
        "</employment:employment-summary><employment:employment-summary>" +
        org("B", Some("not-a-ror")) + "</employment:employment-summary>" +
        "<employment:employment-summary>" + org("C", Some("https://ror.org/05dxps055")) +
        "</employment:employment-summary><employment:employment-summary>" +
        org("D", Some("not-a-ror")) + "</employment:employment-summary></activities:employments>"
    val r = OrcidNormalizer.normalize(TestSupport.input(SourceType.Orcid, orcidXml(body)))
    assertEquals(
      paths(r),
      Vector(("organization[1]", "INVALID_ROR"), ("organization[3]", "INVALID_ROR"))
    )
    assertEquals(rejects(r).map(json).distinct.size, 2)
    assertEquals(counts(r)("orcid.INVALID_IDENTIFIER"), 2)
    val profile = r.emissions.collect { case Emission.Profile(p) => p }.head
    assertEquals(profile.institutionIds.size, 1)
    assertEquals(profile.rawAffiliations, Vector("A", "B", "C", "D"))
  }

  test("reject reducer helper: equal adjacent values are written once and counted as collapsed") {
    val written = Vector.newBuilder[String]
    val values = Vector("a", "a", "b", "c", "c", "c").map(new Text(_))
    val collapsed = NormalizeJob.emitDistinct(
      java.util.Arrays.asList(values*),
      s => { written += s; () }
    )
    assertEquals(written.result(), Vector("a", "b", "c"))
    assertEquals(collapsed, 3L)
    // emitted == written + collapsed
    assertEquals(values.size.toLong, 3L + collapsed)
    val none = NormalizeJob.emitDistinct(java.util.Arrays.asList(new Text("x")), _ => ())
    assertEquals(none, 0L)
  }
}
