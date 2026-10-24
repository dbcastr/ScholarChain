package scholarchain.hadoop.sources

import java.nio.file.Files

import scala.jdk.CollectionConverters.*

import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  CitationLink,
  ExternalId,
  ResearcherProfileEvidence,
  SourceType,
  WorkRecord
}
import scholarchain.core.validation.Validator
import scholarchain.hadoop.TestSupport

class SourceNormalizerSuite extends munit.FunSuite {
  private def lines(rel: String): Vector[String] =
    Files.readAllLines(TestSupport.samples.resolve(rel)).asScala.toVector.filter(_.trim.nonEmpty)

  private def works(r: NormalizeResult) = r.emissions.collect { case Emission.Work(w) => w }
  private def rejects(r: NormalizeResult) = r.emissions.collect { case Emission.Reject(x) => x }

  test("OpenAlex work: IDs, authorships with author IDs, ORCIDs, institutions, topics, venue") {
    val line =
      lines("openalex/works-linked-to-dblp-sample.jsonl").find(_.contains("W4230827018")).get
    val r = OpenAlexNormalizer.normalize(
      TestSupport.input(SourceType.OpenAlex, line, "2026-10-14"),
      OpenAlexNormalizer.Entity.Works
    )
    val w: WorkRecord = works(r).head
    assertEquals(w.workId, "doi:10.1007/978-0-387-31439-6_559")
    assertEquals(w.openAlexWorkId, Some("W4230827018"))
    assertEquals(w.sourceRecordId, "W4230827018")
    assertEquals(w.year, Some(2014))
    val a = w.authors.head
    assertEquals(a.openAlexAuthorId, Some("A5101659620"))
    assertEquals(a.orcid, Some("0000-0002-7919-2206"))
    assertEquals(a.institutionIds, Vector("openalex:I102322142"))
    assertEquals(
      a.rawAffiliations,
      Vector("Department of Psychology, Rutgers University, Piscataway, NJ, USA")
    )
    assert(w.topicIds.contains("openalex:T10481"))
    assert(w.venueId.exists(_.startsWith("openalex:S")))
    assertEquals(Validator.validate(w), Vector.empty)
    val inst = r.emissions.collect { case Emission.InstitutionRec(i, rank) => (i, rank) }
    assertEquals(inst.map(_._1.institutionId), Vector("openalex:I102322142"))
    assertEquals(inst.head._1.rorId, Some("05vt9qd57"))
    assertEquals(inst.head._2, 1)
    assert(r.emissions.exists {
      case Emission.TopicRec(t, 1) => t.topicId == "openalex:T10481"; case _ => false
    })
  }

  test("OpenAlex work: source-specific ids (mag) are kept on work-v2 externalIds") {
    val line =
      lines("openalex/snapshot-2026-10-14-works-sample.jsonl").find(_.contains("W2635008134")).get
    val r = OpenAlexNormalizer.normalize(
      TestSupport.input(SourceType.OpenAlex, line, "2026-10-14"),
      OpenAlexNormalizer.Entity.Works
    )
    val w = works(r).head
    assertEquals(w.schemaVersion, "work-v2")
    assertEquals(w.externalIds, Vector(ExternalId("mag", "2635008134")))
    assertEquals(w.doi, Some("10.13140/rg.2.2.36202.38084"))
    assertEquals(w.openAlexWorkId, Some("W2635008134"))
    assertEquals(rejects(r), Vector.empty)
    assertEquals(Validator.validate(w), Vector.empty)
    val json = CoreJson.encode(w).toOption.get
    assert(json.contains(""""externalIds":[{"idType":"mag","value":"2635008134"}]"""), json)
  }

  test("OpenAlex work: pmid, pmcid, numeric mag normalized; bad ids are counted value rejects") {
    val line =
      """{"id":"https://openalex.org/W7","title":"T","ids":{"openalex":"https://openalex.org/W7","doi":"https://doi.org/10.1/X","pmid":"https://pubmed.ncbi.nlm.nih.gov/12345678","pmcid":"https://www.ncbi.nlm.nih.gov/pmc/articles/pmc998877","mag":42,"bad_type":"v","omid":"omid:br/1"},"authorships":[]}"""
    val r = OpenAlexNormalizer.normalize(
      TestSupport.input(SourceType.OpenAlex, line, "2026-10-14"),
      OpenAlexNormalizer.Entity.Works
    )
    val w = works(r).head
    assertEquals(
      w.externalIds,
      Vector(
        ExternalId("mag", "42"),
        ExternalId("pmcid", "PMC998877"),
        ExternalId("pmid", "12345678")
      )
    )
    assertEquals(Validator.validate(w), Vector.empty)
    // `bad_type` is outside the core type grammar; `omid` is reserved (dedicated field).
    val rs = rejects(r)
    assertEquals(rs.map(_.violations.head.path).sorted, Vector("ids.bad_type", "ids.omid"))
    assert(rs.forall(x => x.reasonCode == "INVALID_EXTERNAL_ID" && x.recordRetained))
    rs.foreach(x => assertEquals(Validator.validate(x), Vector.empty))

    val bad = OpenAlexNormalizer.normalize(
      TestSupport.input(
        SourceType.OpenAlex,
        """{"id":"https://openalex.org/W8","title":"T","ids":{"pmid":"PMID-abc"},"authorships":[]}""",
        "2026-10-14"
      ),
      OpenAlexNormalizer.Entity.Works
    )
    assertEquals(works(bad).head.externalIds, Vector.empty)
    assertEquals(rejects(bad).map(_.violations.head.path), Vector("ids.pmid"))
  }

  test("OpenAlex entity files: institution, source, topic (rank 0) and author profile evidence") {
    def one(rel: String, e: OpenAlexNormalizer.Entity) =
      OpenAlexNormalizer.normalize(
        TestSupport.input(SourceType.OpenAlex, lines(rel).head, "2026-10-14"),
        e
      )
    val i = one(
      "openalex/snapshot-2026-10-14-institutions-sample.jsonl",
      OpenAlexNormalizer.Entity.Institutions
    )
    assert(i.emissions.exists {
      case Emission.InstitutionRec(x, 0) => x.institutionId == "openalex:I4210119691" &&
        x.rorId.contains("02ns86471") && x.countryCode.contains("ES");
      case _ => false
    })
    val s =
      one("openalex/snapshot-2026-10-14-sources-sample.jsonl", OpenAlexNormalizer.Entity.Sources)
    assert(s.emissions.exists {
      case Emission.VenueRec(v, 0) => v.venueId == "openalex:S4306505282" &&
        v.venueType.contains("journal");
      case _ => false
    })
    val t =
      one("openalex/snapshot-2026-10-14-topics-sample.jsonl", OpenAlexNormalizer.Entity.Topics)
    assert(t.emissions.exists {
      case Emission.TopicRec(x, 0) => x.topicId == "openalex:T13311" && x.description.isDefined;
      case _ => false
    })
    val a =
      one("openalex/snapshot-2026-10-14-authors-sample.jsonl", OpenAlexNormalizer.Entity.Authors)
    val p: ResearcherProfileEvidence = a.emissions.collect { case Emission.Profile(x) => x }.head
    assertEquals(p.openAlexAuthorId, Some("A5130357810"))
    assertEquals(p.normalizedName, "yohana arsen rutaba")
    assertEquals(Validator.validate(p), Vector.empty)
  }

  test("OpenAlex: abstract rebuilt from the inverted index and referenced by content hash") {
    val line =
      """{"id":"https://openalex.org/W1","title":"T","abstract_inverted_index":{"world":[1],"hello":[0]},"authorships":[]}"""
    val r = OpenAlexNormalizer.normalize(
      TestSupport.input(SourceType.OpenAlex, line, "2026-10-14"),
      OpenAlexNormalizer.Entity.Works
    )
    val abs = r.emissions.collect { case Emission.Abstract(a) => a }.head
    assertEquals(abs.text, "hello world")
    assertEquals(works(r).head.abstractTextRef, Some(abs.contentHash))
  }

  test("OpenAlex: malformed JSON, missing id, missing title, invalid DOI") {
    def reason(line: String) =
      rejects(OpenAlexNormalizer.normalize(
        TestSupport.input(SourceType.OpenAlex, line),
        OpenAlexNormalizer.Entity.Works
      )).map(_.reasonCode)
    assertEquals(reason("{not json"), Vector("MALFORMED_JSON"))
    assertEquals(reason("""{"title":"x"}"""), Vector("MISSING_KEY"))
    assertEquals(reason("""{"id":"https://openalex.org/A1","title":"x"}"""), Vector("MISSING_KEY"))
    assertEquals(reason("""{"id":"W1"}"""), Vector("MISSING_TITLE"))
    val r = OpenAlexNormalizer.normalize(
      TestSupport.input(SourceType.OpenAlex, """{"id":"W1","title":"x","doi":"not-a-doi"}"""),
      OpenAlexNormalizer.Entity.Works
    )
    assertEquals(works(r).head.workId, "openalex:W1")
    assertEquals(
      rejects(r).map(r => (r.reasonCode, r.recordRetained)),
      Vector(("INVALID_DOI", true))
    )
  }

  test("Crossref: DOI key, given+family names, ORCID, affiliations, issued year, container venue") {
    val line = lines("crossref/works-synthetic-sample.jsonl").head
    val r = CrossrefNormalizer.normalize(
      TestSupport.input(SourceType.Crossref, line, "2026-10-21"),
      "venue-name-v1"
    )
    val w = works(r).head
    assertEquals(w.workId, "doi:10.5555/scholarchain-synthetic.0001")
    assertEquals(w.sourceRecordId, "10.5555/scholarchain-synthetic.0001")
    assertEquals(w.year, Some(2021))
    assertEquals(
      w.authors.map(_.rawName),
      Vector("Ilsa Varnquist", "T. Quellen", "Adaeze Okonkwo Lind")
    )
    assertEquals(
      w.authors.map(_.orcid),
      Vector(Some("0000-0000-0000-001X"), None, Some("0000-0000-0000-0028"))
    )
    assertEquals(
      w.authors.head.rawAffiliations,
      Vector("Synthetic Institute of Collaboration Studies")
    )
    assertEquals(w.venueName, Some("ScholarChain Synthetic Journal"))
    assertEquals(Validator.validate(w), Vector.empty)
    assertEquals(
      rejects(CrossrefNormalizer.normalize(
        TestSupport.input(SourceType.Crossref, """{"title":["x"]}"""),
        "venue-name-v1"
      )).map(_.reasonCode),
      Vector("MISSING_KEY")
    )
  }

  test("ORCID: profile evidence with names, other names, organizations, and claimed DOIs") {
    val xml =
      TestSupport.read(TestSupport.samples.resolve("orcid/synthetic/0000-0000-0000-001X.xml"))
    val r = OrcidNormalizer.normalize(TestSupport.input(SourceType.Orcid, xml, "2025-10-20"))
    val p = r.emissions.collect { case Emission.Profile(x) => x }.head
    assertEquals(p.orcid, Some("0000-0000-0000-001X"))
    assertEquals(p.sourceRecordId, "0000-0000-0000-001X")
    assertEquals(p.displayName, "Ilsa Varnquist")
    assertEquals(p.nameVariants, Vector("I. Varnquist"))
    assertEquals(p.rawAffiliations, Vector("Synthetic Institute of Collaboration Studies"))
    assertEquals(
      p.workDois,
      Vector("10.5555/scholarchain-synthetic.0001", "10.5555/scholarchain-synthetic.0004")
    )
    assertEquals(Validator.validate(p), Vector.empty)
  }

  test("ORCID: locked-record error documents and name-private records are rejected with reasons") {
    def reason(file: String) = {
      val xml = TestSupport.read(TestSupport.samples.resolve(s"orcid/summaries-2025/$file"))
      rejects(OrcidNormalizer.normalize(TestSupport.input(SourceType.Orcid, xml, "2025-10-20")))
    }
    val locked = reason("0000-0001-5029-1000.xml")
    assertEquals(locked.map(_.reasonCode), Vector("ORCID_ERROR_DOCUMENT"))
    assertEquals(locked.head.sourceRecordId, Some("0000-0001-5029-1000"))
    assertEquals(reason("0000-0001-5148-9000.xml").map(_.reasonCode), Vector("MISSING_NAME"))
    assertEquals(
      rejects(OrcidNormalizer.normalize(TestSupport.input(
        SourceType.Orcid,
        "<record"
      ))).map(_.reasonCode),
      Vector("MALFORMED_XML")
    )
  }

  test(
    "OpenCitations: endpoints keep every identifier; several DOIs give no work ID and a conflict reject"
  ) {
    val (e, problems) = OpenCitationsNormalizer.endpoint(
      "omid:br/06703289943 openalex:W4230827018 doi:10.1007/978-0-387-31439-6_559 pmid:123"
    )
    assertEquals(e.workId, Some("doi:10.1007/978-0-387-31439-6_559"))
    assertEquals(e.omids, Vector("omid:br/06703289943"))
    assertEquals(e.openAlexWorkIds, Vector("W4230827018"))
    assertEquals(e.otherIds, Vector("pmid:123"))
    assertEquals(problems, Vector.empty)
    val (m, p2) = OpenCitationsNormalizer.endpoint("doi:10.1/a doi:10.1/b")
    assertEquals(m.workId, None)
    assertEquals(p2, Vector("2 different values for DOI"))
    val line = lines("opencitations/citations-and-references-of-dblp-sample.jsonl").head
    val r = OpenCitationsNormalizer.normalize(TestSupport.input(
      SourceType.OpenCitations,
      line,
      "2026-09-08"
    ))
    val c: CitationLink = r.emissions.collect { case Emission.Citation(x) => x }.head
    assertEquals(c.oci, "06102217277-06703289943")
    assertEquals(c.cited.workId, Some("doi:10.1007/978-0-387-31439-6_559"))
    assertEquals(c.journalSelfCitation, Some(false))
    assertEquals(Validator.validate(c), Vector.empty)
  }
}
