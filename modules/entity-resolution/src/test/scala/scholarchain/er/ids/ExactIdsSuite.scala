package scholarchain.er.ids

import scholarchain.core.model.{ExternalId, SourceType}
import scholarchain.er.Fx
import scholarchain.er.ids.ExactIds.{Agreement, Scheme}

class ExactIdsSuite extends munit.FunSuite {

  test("DOI: tolerant prefixes normalize to the core canonical DOI") {
    val canonical = Some("10.5555/scholarchain-synthetic.0001")
    Vector(
      "10.5555/ScholarChain-Synthetic.0001",
      "doi:10.5555/scholarchain-synthetic.0001",
      "DOI: 10.5555/scholarchain-synthetic.0001",
      "  https://doi.org/10.5555/scholarchain-synthetic.0001 ",
      "http://dx.doi.org/10.5555/scholarchain-synthetic.0001",
      "doi.org/10.5555/scholarchain-synthetic.0001",
      "dx.doi.org/10.5555/SCHOLARCHAIN-synthetic.0001"
    ).foreach(raw => assertEquals(ExactIds.doi(raw), canonical, raw))
    assertEquals(ExactIds.doi("10.5555"), None)
    assertEquals(ExactIds.doi("not a doi"), None)
    assertEquals(ExactIds.doi(null), None)
  }

  test("arXiv: new and old style, prefixes, URLs, versions, and the arXiv DOI") {
    Vector(
      "2101.00001",
      "arXiv:2101.00001v3",
      "https://arxiv.org/abs/2101.00001v2",
      "http://arxiv.org/pdf/2101.00001v1.pdf",
      "10.48550/arXiv.2101.00001"
    ).foreach(raw => assertEquals(ExactIds.arxiv(raw), Some("2101.00001"), raw))
    assertEquals(ExactIds.arxiv("math.gt/0309136v1"), Some("math.GT/0309136"))
    assertEquals(ExactIds.arxiv("arXiv:hep-th/9901001"), Some("hep-th/9901001"))
    assertEquals(ExactIds.arxiv("2101.001"), None)
    assertEquals(ExactIds.arxiv("10.5555/x"), None)
  }

  test("Semantic Scholar: paper SHA from bare or URL form; corpus IDs are a separate scheme") {
    val sha = "0123456789abcdef0123456789abcdef01234567"
    assertEquals(ExactIds.s2Paper(sha.toUpperCase), Some(sha))
    assertEquals(
      ExactIds.s2Paper(s"https://www.semanticscholar.org/paper/Some-Title/$sha"),
      Some(sha)
    )
    assertEquals(ExactIds.s2Paper("12345"), None)
    assertEquals(ExactIds.s2Corpus("CorpusId:12345"), Some("12345"))
    assertEquals(ExactIds.s2Corpus("012345"), None)
  }

  test("repository URL: forge URLs normalize to https://host/owner/repo") {
    val canonical = Some("https://github.com/scholarchain-synthetic/graph-tools")
    Vector(
      "https://github.com/ScholarChain-Synthetic/Graph-Tools",
      "http://www.github.com/scholarchain-synthetic/graph-tools/",
      "https://github.com/scholarchain-synthetic/graph-tools.git",
      "git@github.com:scholarchain-synthetic/graph-tools.git",
      "https://github.com/scholarchain-synthetic/graph-tools/tree/main/src?x=1#readme"
    ).foreach(raw => assertEquals(ExactIds.repositoryUrl(raw), canonical, raw))
    assertEquals(
      ExactIds.repositoryUrl("https://git.example.org/Group/Sub/Repo.git"),
      Some("https://git.example.org/Group/Sub/Repo")
    )
    assertEquals(ExactIds.repositoryUrl("https://github.com/only-owner"), None)
    assertEquals(ExactIds.repositoryUrl("ftp://github.com/a/b"), None)
    assertEquals(ExactIds.repositoryUrl("github.com/a/b"), None)
  }

  test("ORCID and OpenAlex delegate to core, including the ORCID check character") {
    assertEquals(ExactIds.orcid("https://orcid.org/" + Fx.OrcidA), Some(Fx.OrcidA))
    assertEquals(ExactIds.orcid("0000-0000-0000-0045"), None) // bad check character
    assertEquals(ExactIds.openAlexAuthor("https://openalex.org/a999"), Some("A999"))
    assertEquals(ExactIds.openAlexAuthor("W999"), None)
  }

  test("work identifier sets read dedicated fields and external-ID aliases") {
    val w = Fx.work(
      SourceType.Crossref,
      "10.48550/arxiv.2101.00001",
      "A synthetic preprint",
      Some(2021),
      None,
      Vector(Fx.Au("Ilsa Varnquist")),
      externalIds = Vector(
        ExternalId("repourl", "https://github.com/Synth/Repo.git"),
        ExternalId("pmid", "12345")
      )
    )
    val ids = ExactIds.ofWork(w)
    assertEquals(ids(Scheme.Doi), Set("10.48550/arxiv.2101.00001"))
    assertEquals(ids(Scheme.Arxiv), Set("2101.00001"))
    assertEquals(ids(Scheme.RepositoryUrl), Set("https://github.com/synth/repo"))
    assertEquals(ids(Scheme.Pmid), Set("12345"))
  }

  test("agreement: equal when the sets intersect, disagree when both are known and disjoint") {
    assertEquals(ExactIds.compare(Set("a"), Set("a", "b")), Agreement.Equal)
    assertEquals(ExactIds.compare(Set("a"), Set("b")), Agreement.Disagree)
    assertEquals(ExactIds.compare(Set.empty, Set("b")), Agreement.Absent)
  }
}
