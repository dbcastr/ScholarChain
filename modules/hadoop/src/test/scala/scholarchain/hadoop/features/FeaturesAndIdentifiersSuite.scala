package scholarchain.hadoop.features

import scholarchain.core.model.{AuthorMention, Provenance, SourceSnapshot, SourceType, WorkRecord}
import scholarchain.hadoop.TestSupport
import scholarchain.core.model.{CandidateRef, MatchCandidate}
import scholarchain.hadoop.jobs.IdentifierJob
import scholarchain.core.model.MatchEntityKind

class FeaturesAndIdentifiersSuite extends munit.FunSuite {

  private def member(
      id: String,
      name: String,
      source: SourceType = SourceType.Dblp,
      srid: String = "a/b",
      orcid: Option[String] = None,
      suffix: Option[String] = None,
      coauthors: Vector[String] = Vector.empty,
      year: Option[Int] = Some(2020)
  ) = BlockMember(
    "R",
    id,
    source,
    "2026-10-03",
    srid,
    s"dblp:$srid",
    name,
    suffix,
    orcid,
    None,
    coauthors,
    Vector.empty,
    "a title",
    year,
    "venue",
    None,
    Vector.empty,
    3
  )

  test("researcher features are deterministic and exact for hand-checked pairs") {
    val x = member(
      "mention:dblp:a/b#1",
      "ilsa varnquist",
      suffix = Some("0001"),
      coauthors = Vector("tomasz quellen", "adaeze okonkwo-lind")
    )
    val y = member(
      "mention:dblp:c/d#2",
      "ilsa varnquist",
      srid = "c/d",
      suffix = Some("0002"),
      coauthors = Vector("lorenzo meridan", "tomasz quellen"),
      year = Some(2022)
    )
    val f = MatchFeatures.researcher(x, y)
    assertEquals(f("nameExact"), 1.0)
    assertEquals(f("surnameEqual"), 1.0)
    assertEquals(f("firstNameEqual"), 1.0)
    assertEquals(f("homonymSuffixConflict"), 1.0)
    assertEquals(f("coauthorOverlap"), 1.0)
    assertEquals(f("coauthorJaccard"), 1.0 / 3.0)
    assertEquals(f("yearGap"), 2.0)
    assertEquals(f("sameSourceRecord"), 0.0)
    assert(!f.contains("orcidEqual"), "ORCID features are omitted when either side has none")
    assertEquals(MatchFeatures.researcher(x, y), f)
    val o = MatchFeatures.researcher(
      member("mention:dblp:a/b#1", "a b", orcid = Some("0000-0000-0000-001X")),
      member(
        "mention:crossref:10.1/x#1",
        "a b",
        source = SourceType.Crossref,
        orcid = Some("0000-0000-0000-0028")
      )
    )
    assertEquals((o("orcidEqual"), o("orcidConflict"), o("sameSource")), (0.0, 1.0, 0.0))
  }

  test("work features compare titles, years, venues, authors, and DOIs") {
    def w(title: String, year: Int, doi: Option[String], n: Int, src: SourceType) =
      member("dblp:x/y", "", source = src).copy(
        kind = "W",
        normalizedTitle = title,
        year = Some(year),
        doi = doi,
        authorCount = n,
        authorSurnames = Vector("varnquist", "quellen").take(n)
      )
    val f = MatchFeatures.work(
      w("a study of x", 2021, Some("10.1/a"), 2, SourceType.Dblp),
      w("a study of y", 2022, Some("10.1/b"), 1, SourceType.Crossref)
    )
    assertEquals(f("titleExact"), 0.0)
    assertEquals(f("titleTokenJaccard"), 3.0 / 5.0)
    assertEquals(f("yearGap"), 1.0)
    assertEquals(f("doiConflict"), 1.0)
    assertEquals(f("authorCountDiff"), 1.0)
    assertEquals(f("authorSurnameJaccard"), 0.5)
  }

  test("match candidates come from core MatchCandidate.create: canonical sides, formula ID") {
    val a = CandidateRef("mention:crossref:10.1/x#1", SourceType.Crossref, "10.1/x", "doi:10.1/x")
    val b = CandidateRef("mention:dblp:a/b#1", SourceType.Dblp, "a/b", "dblp:a/b")
    val id = MatchCandidate.idOf(MatchEntityKind.Researcher, a, b, "blocking-v1").toOption.get
    assert(id.matches("cand-[0-9a-f]{64}"))
    // The ID does not depend on argument order (core canonicalizes the side keys) ...
    assertEquals(MatchCandidate.idOf(MatchEntityKind.Researcher, b, a, "blocking-v1"), Right(id))
    // ... but does depend on the blocking policy, and a self-pair has no ID.
    assertNotEquals(MatchCandidate.idOf(MatchEntityKind.Researcher, a, b, "blocking-v2"), Right(id))
    assert(MatchCandidate.idOf(MatchEntityKind.Researcher, a, a, "blocking-v1").isLeft)
    val prov = Provenance.canonical(
      Vector(
        SourceSnapshot(SourceType.Crossref, "2026-10-21"),
        SourceSnapshot(SourceType.Dblp, "2026-10-03")
      ),
      Vector("10.1/x", "a/b"),
      TestSupport.RunId,
      "hadoop.candidates",
      "candidates-v1",
      None
    )
    val c = MatchCandidate
      .create(
        MatchEntityKind.Researcher,
        b,
        a,
        Map("nameExact" -> 1.0),
        Vector("R|x|y", "R|a|b", "R|x|y"),
        "blocking-v1",
        "match-features-v1",
        prov
      )
      .toOption
      .get
    assertEquals((c.a, c.b, c.candidateId), (a, b, id))
    assertEquals(c.blockKeys, Vector("R|a|b", "R|x|y"))
    assertEquals(scholarchain.core.validation.Validator.validate(c), Vector.empty)
  }

  test("exact identifier extraction: work IDs, mention ORCIDs and OpenAlex author IDs") {
    val prov = Provenance.canonical(
      Vector(SourceSnapshot(SourceType.OpenAlex, "2026-10-14")),
      Vector("W1"),
      TestSupport.RunId,
      "p",
      "p-v1",
      None
    )
    val m = AuthorMention(
      AuthorMention.SchemaVersion,
      "mention:openalex:W1#1",
      "doi:10.1/x",
      SourceType.OpenAlex,
      "W1",
      1,
      "A",
      "a",
      Some("0000-0000-0000-001X"),
      Some("A9"),
      Vector.empty,
      Vector.empty,
      prov
    )
    val w = WorkRecord(
      WorkRecord.SchemaVersion,
      "doi:10.1/x",
      SourceType.OpenAlex,
      "W1",
      None,
      "T",
      "t",
      None,
      None,
      None,
      Some("10.1/x"),
      None,
      Some("W1"),
      None,
      Vector(m),
      Vector.empty,
      None,
      prov
    )
    val keys = IdentifierJob.ofWork(w).map { case (k, mem) => (k, mem.ref) }
    assertEquals(
      keys.toSet,
      Set(
        ("doi:10.1/x", "work:openalex:W1"),
        ("openalex:W1", "work:openalex:W1"),
        ("orcid:0000-0000-0000-001X", "mention:openalex:W1#1"),
        ("openalex:A9", "mention:openalex:W1#1")
      )
    )
    assertEquals(IdentifierJob.levelOf("openalex:A9"), IdentifierJob.PersonTypes)
    assertEquals(IdentifierJob.levelOf("openalex:W1"), IdentifierJob.WorkTypes)
  }

  test("identifier sort keys: repeated refs stay contiguous; the smallest source record ID wins") {
    def m(ref: String, srid: String) = scholarchain.core.model.IdMember(
      ref,
      "citation-endpoint",
      SourceType.OpenCitations,
      srid,
      None,
      None,
      Vector.empty
    )
    val members = Vector(
      m("work:dblp:a/bc", "a/bc"),
      m("citation-endpoint:doi:10.1/x", "0601-0699"),
      m("work:dblp:a/b", "a/b"),
      m("citation-endpoint:doi:10.1/x", "0601-0602")
    )
    // Byte order of the sort keys (the shuffle order) groups each ref and orders by source ID.
    val sorted = members.map(IdentifierJob.sortKeyOf).sorted
    assertEquals(
      sorted.map(IdentifierJob.refOf),
      Vector(
        "citation-endpoint:doi:10.1/x",
        "citation-endpoint:doi:10.1/x",
        "work:dblp:a/b",
        "work:dblp:a/bc"
      )
    )
    assertEquals(sorted.head, "citation-endpoint:doi:10.1/x\t0601-0602")
    assertEquals(IdentifierJob.refOf("work:dblp:a/b"), "work:dblp:a/b")
  }
}
