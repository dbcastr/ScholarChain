package scholarchain.adversarial.hadoop

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.core.ids.{Doi, Orcid}
import scholarchain.core.model.{ExactIdGroup, SourceType}
import scholarchain.hadoop.features.{BlockMember, MatchFeatures}
import scholarchain.hadoop.jobs.IdentifierJob
import scholarchain.hadoop.sources.{CrossrefNormalizer, OpenAlexNormalizer}

/**
 * Duplicate and conflicting identifiers at the normalizer and key-function level: DOI case and URL
 * variants, one DOI on different works, several DOIs on one record, one ORCID on different names,
 * and conflicting versions of one source record. The shuffle-level consequences (DUPLICATE and
 * CONFLICT counters, quarantine) are covered by the LocalJobRunner suite under
 * `tests/adversarial/src/test/scala-hadoop` once that tree is wired into the build.
 */
class DuplicateIdAdversarialSuite extends munit.FunSuite {

  test("DOI case, resolver, display, and percent-encoded variants normalize to one DOI") {
    val variants = Vector(
      "10.1145/ABC.Def",
      "10.1145/abc.def",
      "  10.1145/abc.def\t",
      "https://doi.org/10.1145/abc.def",
      "HTTPS://DOI.ORG/10.1145/ABC.DEF",
      "http://dx.doi.org/10.1145/abc.def",
      "https://dx.doi.org/10.1145%2Fabc.def",
      "https://doi.org/10.1145/%41BC.DEF",
      "doi:10.1145/Abc.Def",
      "DOI:10.1145/abc.def"
    )
    assertEquals(variants.map(Doi.normalize).distinct, Vector(Some("10.1145/abc.def")))
    // Not variants: other hosts, no scheme, a trailing slash (a different DOI name), non-ASCII
    // case (only ASCII A-Z is folded), and a percent sign outside a URL (literal).
    assertEquals(Doi.normalize("https://www.doi.org/10.1145/abc.def"), None)
    assertEquals(Doi.normalize("doi.org/10.1145/abc.def"), None)
    assertEquals(Doi.normalize("10.1145/abc.def/"), Some("10.1145/abc.def/"))
    assertNotEquals(Doi.normalize("10.1145/\u00c4bc"), Doi.normalize("10.1145/\u00e4bc"))
    assertEquals(Doi.normalize("doi:10.1145/a%2Fb"), Some("10.1145/a%2fb"))
    assertEquals(Doi.normalize("https://doi.org/10.1145/a%2"), None)
    assertEquals(Doi.normalize("https://doi.org/10.1145/%FF"), None)
  }

  test("dblp: two ee links that are variants of one DOI give one DOI and no reject") {
    val r = dblp(
      article(
        key = "journals/adv/V1",
        extra =
          "<ee>https://doi.org/10.1145/ABC.Def</ee><ee>http://dx.doi.org/10.1145/abc.def</ee>" +
            "<ee>https://example.org/paper.pdf</ee>"
      )
    )
    assertEquals(validRejects(r), Vector.empty)
    assertEquals(
      validWorks(r).map(w => (w.workId, w.doi, w.dblpKey)),
      Vector(("doi:10.1145/abc.def", Some("10.1145/abc.def"), Some("journals/adv/V1")))
    )
    assertEquals(counts(r), Map("dblp.ACCEPTED" -> 1))
  }

  test("dblp: two different DOIs on one record pick neither and write MULTIPLE_DOIS") {
    val r = dblp(
      article(
        key = "journals/adv/V2",
        extra = "<ee>https://doi.org/10.1145/one</ee><ee>https://doi.org/10.1145/TWO</ee>"
      )
    )
    assertEquals(
      validWorks(r).map(w => (w.workId, w.doi)),
      Vector(("dblp:journals/adv/V2", None))
    )
    val rej = validRejects(r)
    assertEquals(rej.map(x => (x.reasonCode, x.recordRetained)), Vector(("MULTIPLE_DOIS", true)))
    assert(rej.head.violations.head.message.contains("10.1145/one, 10.1145/two"))
    assertEquals(counts(r), Map("dblp.ACCEPTED" -> 1, "dblp.INVALID_IDENTIFIER" -> 1))
  }

  test("one DOI on two different works: same work ID, distinct records, one exact-ID key") {
    def rec(key: String, author: String, title: String) =
      article(
        key = key,
        authors = Seq(author),
        title = title,
        extra = "<ee>https://doi.org/10.9999/SAME</ee>"
      )
    val w1 = validWorks(dblp(rec("journals/adv/S1", "Ann Lee", "First paper."))).head
    val w2 = validWorks(dblp(rec("journals/adv/S2", "Bo Kim", "Second paper."))).head
    assertEquals((w1.workId, w2.workId), ("doi:10.9999/same", "doi:10.9999/same"))
    assertNotEquals(w1.sourceRecordId, w2.sourceRecordId)
    assertNotEquals(w1.authors.head.mentionId, w2.authors.head.mentionId)
    val k1 = IdentifierJob.ofWork(w1)
    val k2 = IdentifierJob.ofWork(w2)
    assertEquals(k1.map(_._1).sorted, Vector("dblp:journals/adv/S1", "doi:10.9999/same"))
    assertEquals(k2.map(_._1).sorted, Vector("dblp:journals/adv/S2", "doi:10.9999/same"))
    val doiMembers = (k1 ++ k2).filter(_._1 == "doi:10.9999/same").map(_._2)
    assertEquals(
      doiMembers.map(_.ref),
      Vector("work:dblp:journals/adv/S1", "work:dblp:journals/adv/S2")
    )
    assertEquals(ExactIdGroup.keyOf("doi", "10.9999/same"), Some("doi:10.9999/same"))
  }

  test("the same DOI from dblp, OpenAlex, and Crossref lands on one work ID and one ID key") {
    val d = validWorks(dblp(article(extra = "<ee>https://doi.org/10.7777/X1</ee>"))).head
    val o = validWorks(OpenAlexNormalizer.normalize(
      input(
        SourceType.OpenAlex,
        """{"id":"https://openalex.org/W77","doi":"https://doi.org/10.7777/x1","title":"T"}"""
      ),
      OpenAlexNormalizer.Entity.Works
    )).head
    val c = validWorks(CrossrefNormalizer.normalize(
      input(SourceType.Crossref, """{"DOI":"10.7777/X1","title":["T"]}"""),
      "venue-name-v1"
    )).head
    assertEquals(Vector(d, o, c).map(_.workId).distinct, Vector("doi:10.7777/x1"))
    val keys = Vector(d, o, c).flatMap(IdentifierJob.ofWork).filter(_._1.startsWith("doi:"))
    assertEquals(keys.map(_._1).distinct, Vector("doi:10.7777/x1"))
    assertEquals(keys.map(_._2.ref).distinct.size, 3)
  }

  test("one ORCID on two different names joins on one exact-ID key and is an ORCID match") {
    val orcid = "0000-0002-1825-0097"
    val w1 = validWorks(dblp(
      s"""<article key="journals/adv/O1"><author orcid="$orcid">Josiah Carberry</author><title>A.</title><year>2020</year><journal>J</journal></article>"""
    )).head
    val w2 = validWorks(dblp(
      s"""<article key="journals/adv/O2"><author orcid="https://orcid.org/$orcid">J. S. Carberry-Smith</author><title>B.</title><year>2021</year><journal>J</journal></article>"""
    )).head
    assertEquals(w1.authors.head.orcid, Some(orcid))
    assertEquals(w2.authors.head.orcid, Some(orcid))
    val members = (IdentifierJob.ofWork(w1) ++ IdentifierJob.ofWork(w2))
      .filter(_._1 == s"orcid:$orcid")
      .map(_._2.ref)
    assertEquals(
      members,
      Vector("mention:dblp:journals/adv/O1#1", "mention:dblp:journals/adv/O2#1")
    )
    val m1 = BlockMember.ofWork(w1, Snapshot, 50)(1)
    val m2 = BlockMember.ofWork(w2, Snapshot, 50)(1)
    val f = MatchFeatures.researcher(m1, m2)
    assertEquals(
      (f("orcidEqual"), f("orcidConflict"), f("nameExact")),
      (1.0, 0.0, 0.0)
    )
  }

  test("ORCID variants: URL and bare forms agree; lowercase x and bad checksums are rejected") {
    assertEquals(
      Orcid.normalize("https://orcid.org/0000-0002-1694-233X"),
      Some("0000-0002-1694-233X")
    )
    assertEquals(Orcid.normalize("0000-0002-1694-233x"), None)
    assertEquals(Orcid.normalize("0000-0002-1825-0098"), None)
    assertEquals(Orcid.normalize("https://ORCID.org/0000-0002-1825-0097"), None)
    val r = dblp(
      """<article key="journals/adv/O3"><author orcid="0000-0002-1694-233x">A B</author><author orcid="0000-0002-1825-0098">C D</author><title>T</title><year>2020</year><journal>J</journal></article>"""
    )
    assertEquals(validWorks(r).flatMap(_.authors.map(_.orcid)), Vector(None, None))
    assertEquals(
      validRejects(r).map(x => (x.reasonCode, x.recordRetained, x.violations.head.path)),
      Vector(
        ("INVALID_ORCID", true, "author[0].orcid"),
        ("INVALID_ORCID", true, "author[1].orcid")
      )
    )
    assertEquals(counts(r), Map("dblp.ACCEPTED" -> 1, "dblp.INVALID_IDENTIFIER" -> 2))
  }

  test("conflicting versions of one dblp record: mention IDs collide even when work IDs differ") {
    // Version A has a DOI link, version B does not: the work IDs differ (doi: vs dblp:), so the
    // normalize reducer, which groups by work ID, sees them in different groups. Both versions
    // still mint the same mention IDs. The pipeline-level suite asserts the consequence.
    val a = validWorks(dblp(article(
      key = "journals/adv/CV",
      extra =
        "<ee>https://doi.org/10.5555/cv</ee>"
    ))).head
    val b = validWorks(dblp(article(key = "journals/adv/CV", title = "Changed title."))).head
    assertNotEquals(a.workId, b.workId)
    assertEquals(a.authors.map(_.mentionId), b.authors.map(_.mentionId))
    assertEquals(a.sourceRecordId, b.sourceRecordId)
    assertNotEquals(a.provenance.contentHash, b.provenance.contentHash)
  }
}
