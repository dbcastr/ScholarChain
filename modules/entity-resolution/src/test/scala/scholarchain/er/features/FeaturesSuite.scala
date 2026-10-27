package scholarchain.er.features

import scholarchain.core.model.{SourceType, WorkRecord}
import scholarchain.er.Fx
import scholarchain.er.Fx.Au
import scholarchain.er.input.MatchContext

class FeaturesSuite extends munit.FunSuite {
  import SourceType.*

  private val w1 = Fx.work(
    Dblp,
    "journals/er-synthetic/A1",
    "Bounded coauthor graphs",
    Some(2020),
    Some("Synthetic Journal"),
    Vector(
      Au("Ilsa Varnquist 0001", Some(Fx.OrcidA), institutions = Vector("ror:05synth01")),
      Au("Tomas Quellen"),
      Au("Ada Lind")
    ),
    doi = Some("10.5555/er-synthetic.a1")
  )
  private val w1cr = Fx.work(
    Crossref,
    "10.5555/er-synthetic.a1",
    "Bounded Coauthor Graphs",
    Some(2020),
    Some("Synthetic Journal"),
    Vector(Au("Varnquist, I."), Au("T. Quellen"), Au("A. Lind"))
  )
  private val w2 = Fx.work(
    Dblp,
    "journals/er-synthetic/A2",
    "Temporal bridges",
    Some(2023),
    Some("Synthetic Conference"),
    Vector(
      Au("Ilsa Varnquist 0002", Some(Fx.OrcidB), institutions = Vector("ror:05synth02")),
      Au("Tomas Quellen")
    )
  )
  private val w3 = Fx.work(
    Dblp,
    "journals/er-synthetic/A3",
    "Unrelated topic",
    Some(2010),
    None,
    Vector(Au("Ilsa Varnquist"), Au("Ilsa Varnquist"))
  )

  private def ctx(ws: Vector[WorkRecord]) = {
    new MatchContext(
      Fx.inputs(
        ws,
        Vector.empty,
        profiles =
          Vector(Fx.orcidProfile(Fx.OrcidA, "Ilsa Varnquist", Vector("10.5555/er-synthetic.a1"))),
        citations =
          Vector(Fx.citation("01-02", "10.5555/er-synthetic.a1", "10.5555/er-synthetic.zz"))
      )
    )
  }

  private val c = ctx(Vector(w1, w1cr, w2, w3))
  private def m(w: WorkRecord, pos: Int) = c.mentions(w.authors(pos - 1).mentionId)

  test("identifier features: ORCID conflict and dblp homonym conflict when both sides carry them") {
    val f = Features.researcher(m(w1, 1), m(w2, 1), c)
    assertEquals(f(F.OrcidConflict), 1.0)
    assertEquals(f(F.OrcidEqual), 0.0)
    assertEquals(f(F.DblpHomonymConflict), 1.0)
    assertEquals(f(F.InstitutionDisjoint), 1.0)
  }

  test("missing inputs omit the feature instead of defaulting it") {
    val f = Features.researcher(m(w1cr, 1), m(w2, 1), c)
    assert(!f.contains(F.OrcidEqual), "no ORCID on the Crossref side")
    assert(!f.contains(F.DblpHomonymConflict), "homonym numbers only compare dblp with dblp")
    assert(!f.contains(F.InstitutionOverlap))
    assert(!f.contains(F.PositionEqual), "author order is only compared on one work")
  }

  test("name features: initials and name order across sources") {
    val f = Features.researcher(m(w1, 1), m(w1cr, 1), c)
    assertEquals(f(F.FamilyEqual), 1.0)
    assertEquals(f(F.GivenCompatible), 1.0)
    assertEquals(f(F.InitialsEqual), 1.0)
    assertEquals(f(F.FullGivenConflict), 0.0)
    assertEquals(f(F.NameExact), 0.0)
  }

  test("author order: same work across sources gives position and counterpart features") {
    val f = Features.researcher(m(w1, 1), m(w1cr, 1), c)
    assertEquals(f(F.SameWork), 1.0)
    assertEquals(f(F.PositionEqual), 1.0)
    assertEquals(f(F.CounterpartsOnOtherRecord), 1.0)
    assertEquals(f(F.CounterpartElsewhere), 0.0)
    val wrong = Features.researcher(m(w1, 1), m(w1cr, 2), c)
    assertEquals(
      wrong(F.CounterpartElsewhere),
      1.0,
      "Varnquist's counterpart on Crossref is position 1"
    )
  }

  test("coauthor overlap counts shared normalized coauthor names") {
    val f = Features.researcher(m(w1, 1), m(w2, 1), c)
    assertEquals(f(F.CoauthorOverlap), 1.0) // tomas quellen
    assertEqualsDouble(f(F.CoauthorJaccard), 1.0 / 2, 1e-12)
  }

  test("ORCID profile claims: a compatible name on a DOI listed by the profile") {
    assertEquals(m(w1cr, 1).orcidProfileClaims, Set(Fx.OrcidA))
    assertEquals(m(w1cr, 2).orcidProfileClaims, Set.empty[String])
  }

  test("citation neighbourhood and source reliability") {
    val f = Features.researcher(m(w1, 1), m(w2, 1), c)
    assertEquals(f(F.CitationLinked), 0.0)
    assertEqualsDouble(f(F.SourceReliabilityMin), SourceReliability.of(Dblp), 0.0)
    val g = Features.researcher(m(w1cr, 1), m(w2, 1), c)
    assertEqualsDouble(g(F.SourceReliabilityMin), SourceReliability.of(Crossref), 0.0)
  }

  test("same record: two positions of one record are flagged") {
    val f = Features.researcher(m(w3, 1), m(w3, 2), c)
    assertEquals(f(F.SameSourceRecord), 1.0)
    assertEquals(f(F.NameExact), 1.0)
  }

  test("work features compare every exact identifier scheme") {
    val a = Fx.work(
      Crossref,
      "10.5555/er-synthetic.w1",
      "A title",
      Some(2020),
      None,
      Vector(Au("A Lind"))
    )
    val b = Fx.work(
      Crossref,
      "10.5555/er-synthetic.w2",
      "A title",
      Some(2020),
      None,
      Vector(Au("A Lind"))
    )
    val cc = ctx(Vector(a, b))
    val f = Features.work(
      cc.worksByRecord((Crossref, a.sourceRecordId)),
      cc.worksByRecord((Crossref, b.sourceRecordId)),
      cc
    )
    assertEquals(f(F.idConflict(scholarchain.er.ids.ExactIds.Scheme.Doi)), 1.0)
    assertEquals(f(F.TitleExact), 1.0)
    assertEquals(f(F.AuthorSequenceEqual), 1.0)
    assert(!f.contains(F.idEqual(scholarchain.er.ids.ExactIds.Scheme.Arxiv)))
  }
}
