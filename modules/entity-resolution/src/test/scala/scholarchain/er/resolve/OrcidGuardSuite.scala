package scholarchain.er.resolve

import scholarchain.core.model.{MatchCandidate, MatchOutcome, SourceType, WorkRecord}
import scholarchain.er.Fx
import scholarchain.er.Fx.Au

/**
 * Over-merge guards on ORCID seeding (review findings 1 and 2 of Phase 05). Every name and
 * identifier is synthetic; the shared iD is the synthetic `Fx.OrcidC`.
 */
object OrcidGuardFixtures {
  import SourceType.*

  val orcid: String = Fx.OrcidC
  val orcidRid: String = "orcid:" + orcid

  // Finding 1, dblp homonym case: dblp splits the name into two persons, both carry one ORCID.
  val h1: WorkRecord = Fx.work(
    Dblp,
    "journals/er-synthetic/H1",
    "Spectral bounds for sparse graphs",
    Some(2019),
    Some("Synthetic Journal"),
    Vector(Au("Rune Halvorsk 0001", Some(orcid)), Au("Pia Rolf"))
  )
  val h2: WorkRecord = Fx.work(
    Dblp,
    "journals/er-synthetic/H2",
    "Flow bounds in dense graphs",
    Some(2021),
    Some("Flow Letters"),
    Vector(Au("Rune Halvorsk 0002", Some(orcid)), Au("Uno Berg"))
  )

  // Finding 1, same-record case: two authorships of one OpenAlex work carry one ORCID.
  val s1: WorkRecord = Fx.work(
    OpenAlex,
    "W999101",
    "Team paper on temporal graphs",
    Some(2020),
    None,
    Vector(Au("Rune Halvorsk", Some(orcid)), Au("R. Halvorsk", Some(orcid)), Au("Pia Rolf"))
  )

  // Finding 2: one ORCID on two fully incompatible names (a misattributed iD).
  val n1: WorkRecord = Fx.work(
    Dblp,
    "journals/er-synthetic/N1",
    "Kernel surveys",
    Some(2018),
    Some("Kernel Workshop"),
    Vector(Au("Maren Rossiter", Some(orcid)), Au("Cara Moreau"))
  )
  val n2: WorkRecord = Fx.work(
    OpenAlex,
    "W999102",
    "Photonic lattices",
    Some(2022),
    None,
    Vector(Au("Wen Zhaolin", Some(orcid)), Au("Dev Tanaka"))
  )

  // Finding 2, allowed variants: initials, inverted order, diacritics, middle initial, reordered.
  val v1: WorkRecord = Fx.work(
    Dblp,
    "journals/er-synthetic/V1",
    "Bounded walks",
    Some(2017),
    Some("Synthetic Journal"),
    Vector(Au("Rune Halvorsk", Some(orcid)), Au("Pia Rolf"))
  )
  val v2: WorkRecord = Fx.work(
    Crossref,
    "10.5555/er-synthetic.v2",
    "Bounded walks II",
    Some(2018),
    Some("Synthetic Journal"),
    Vector(Au("Halvorsk, R.", Some(orcid)), Au("Uno Berg"))
  )
  val v3: WorkRecord = Fx.work(
    OpenAlex,
    "W999103",
    "Bounded walks III",
    Some(2019),
    None,
    Vector(Au("Rune K. Hälvorsk", Some(orcid)), Au("Dev Tanaka"))
  )
  val v4: WorkRecord = Fx.work(
    OpenAlex,
    "W999104",
    "Bounded walks IV",
    Some(2020),
    None,
    Vector(Au("Halvorsk Rune", Some(orcid)), Au("Cara Moreau"))
  )

  // Review-02 finding B: contested pair with no candidate between them, bridged by a mention
  // without an ORCID. dblp splits the name into two persons that share one iD (contested); a
  // Crossref mention without an iD shares title words, venue, and coauthors with both.
  val b1: WorkRecord = Fx.work(
    Dblp,
    "journals/er-synthetic/B1",
    "Graph kernels",
    Some(2019),
    Some("Kernel Workshop"),
    Vector(Au("Iko Brannvald 0001", Some(orcid)), Au("Cara Moreau"), Au("Dev Tanaka"))
  )
  val b2: WorkRecord = Fx.work(
    Dblp,
    "journals/er-synthetic/B2",
    "Graph kernels revisited",
    Some(2021),
    Some("Kernel Workshop"),
    Vector(Au("Iko Brannvald 0002", Some(orcid)), Au("Cara Moreau"), Au("Dev Tanaka"))
  )
  val bd: WorkRecord = Fx.work(
    Crossref,
    "10.5555/er-synthetic.bd",
    "Kernel surveys",
    Some(2020),
    Some("Kernel Workshop"),
    Vector(Au("Iko Brannvald"), Au("Cara Moreau"), Au("Dev Tanaka"))
  )

  def m(w: WorkRecord, pos: Int) = w.authors(pos - 1)

  def settings = ResolverFixtures.settings(None)
}

class OrcidGuardSuite extends munit.FunSuite {
  import OrcidGuardFixtures.*

  private def run(works: Vector[WorkRecord], cands: Vector[MatchCandidate]) =
    Resolver.run(Fx.inputs(works, cands), settings)
  private def pair(r: ResolutionResult, c: MatchCandidate) =
    r.pairDecisions.find(_.candidateId == c.candidateId).get
  private def assignment(r: ResolutionResult, mentionId: String) =
    r.assignments.find(_.sourceId == mentionId).get

  /** Pair outcomes and cluster assignments must tell the same story. */
  private def assertAgreement(r: ResolutionResult): Unit = {
    val rid = r.assignments.map(a => a.sourceId -> a.targetId).toMap
    r.pairDecisions.filter(_.entityKind.wire == "RESEARCHER").foreach { d =>
      val same = rid(d.a.id) == rid(d.b.id)
      d.outcome match {
        case MatchOutcome.Accepted =>
          assert(same, s"${d.candidateId} is ACCEPTED but its mentions are in two researchers")
        case MatchOutcome.Rejected | MatchOutcome.Conflict =>
          assert(!same, s"${d.candidateId} is ${d.outcome.wire} but its mentions were merged")
        case MatchOutcome.Unresolved => ()
      }
    }
    // One researcher per ORCID-anchored ID: an orcid: researcher ID is never split.
    val orcidResearchers = r.researchers.flatMap(_.orcid)
    assertEquals(orcidResearchers.distinct.size, orcidResearchers.size)
  }

  test("dblp homonym case: one ORCID on two dblp persons is CONFLICT and is not merged") {
    val c = Fx.rc(m(h1, 1), m(h2, 1))
    val r = run(Vector(h1, h2), Vector(c))
    val d = pair(r, c)
    assertEquals(d.outcome, MatchOutcome.Conflict)
    assert(d.rulesFired.contains("ORCID_EQUAL_DBLP_HOMONYM_DISAGREE"), d.rulesFired.toString)
    val a1 = assignment(r, m(h1, 1).mentionId)
    val a2 = assignment(r, m(h2, 1).mentionId)
    assertNotEquals(a1.targetId, a2.targetId)
    // The contested ORCID anchors neither researcher, and both assignments say CONFLICT.
    assert(a1.targetId != orcidRid && a2.targetId != orcidRid, (a1.targetId, a2.targetId).toString)
    assertEquals(a1.decision, MatchOutcome.Conflict)
    assertEquals(a2.decision, MatchOutcome.Conflict)
    assert(a1.reasonCodes.contains("ORCID_GROUP_CONTESTED"), a1.reasonCodes.toString)
    assert(!a1.reasonCodes.contains("ORCID_SEED"), a1.reasonCodes.toString)
    assert(r.researchers.forall(_.orcid.isEmpty))
    assertAgreement(r)
  }

  test("same-record case: two authorships of one record sharing an ORCID are CONFLICT, unmerged") {
    val c = Fx.rc(m(s1, 1), m(s1, 2))
    val r = run(Vector(s1), Vector(c))
    val d = pair(r, c)
    assertEquals(d.outcome, MatchOutcome.Conflict)
    assert(d.rulesFired.contains("SAME_RECORD_ORCID_EQUAL"), d.rulesFired.toString)
    val a1 = assignment(r, m(s1, 1).mentionId)
    val a2 = assignment(r, m(s1, 2).mentionId)
    assertNotEquals(a1.targetId, a2.targetId, "two coauthors of one record collapsed into one")
    assertEquals((a1.decision, a2.decision), (MatchOutcome.Conflict, MatchOutcome.Conflict))
    assertAgreement(r)
  }

  test("same-record case without a candidate pair: seeding still refuses to merge the group") {
    val r = run(Vector(s1), Vector.empty)
    val a1 = assignment(r, m(s1, 1).mentionId)
    val a2 = assignment(r, m(s1, 2).mentionId)
    assertNotEquals(a1.targetId, a2.targetId)
    assertEquals((a1.decision, a2.decision), (MatchOutcome.Conflict, MatchOutcome.Conflict))
  }

  test("a contested ORCID group stays unmerged even through an accepted third mention") {
    // v1 shares the ORCID and a compatible name with both h1 and h2 (which dblp splits): the
    // whole group is contested, so v1 cannot bridge h1 and h2 either.
    val c12 = Fx.rc(m(h1, 1), m(h2, 1))
    val cv1 = Fx.rc(m(h1, 1), m(v1, 1))
    val cv2 = Fx.rc(m(h2, 1), m(v1, 1))
    val r = run(Vector(h1, h2, v1), Vector(c12, cv1, cv2))
    val rids = Vector(h1, h2, v1).map(w => assignment(r, m(w, 1).mentionId).targetId)
    assertEquals(rids.distinct.size, 3, rids.toString)
    Vector(cv1, cv2).foreach { c =>
      val d = pair(r, c)
      assertEquals(d.outcome, MatchOutcome.Conflict, d.reasonCodes.toString)
      assert(d.reasonCodes.contains("ORCID_GROUP_CONTESTED"), d.reasonCodes.toString)
    }
    assertAgreement(r)
  }

  test("contested members without a candidate pair are not merged through a no-ORCID bridge") {
    // A and B share a contested ORCID and have no A-B candidate; D has no ORCID and an accepted
    // candidate to each. Only the guard's pairwise cannot-links keep A and B apart.
    val (a, b, d) = (m(b1, 1), m(b2, 1), m(bd, 1))
    val da = Fx.rc(d, a)
    val db = Fx.rc(d, b)
    val r = run(Vector(b1, b2, bd), Vector(da, db))
    assert(r.pairDecisions.forall(p => Set(da, db).map(_.candidateId).contains(p.candidateId)))
    val ra = assignment(r, a.mentionId).targetId
    val rb = assignment(r, b.mentionId).targetId
    assertNotEquals(ra, rb, "contested members A and B were merged through D")
    assert(ra != orcidRid && rb != orcidRid, (ra, rb).toString)
    val links = Vector(pair(r, da), pair(r, db))
    // The policy accepts both links on their own evidence; clustering applies one and refuses the
    // other as a transitive cannot-link.
    assertEquals(links.count(_.outcome == MatchOutcome.Accepted), 1, links.map(_.outcome).toString)
    val refused = links.filter(_.outcome == MatchOutcome.Conflict)
    assertEquals(refused.size, 1, links.map(l => (l.outcome, l.reasonCodes)).toString)
    assert(
      refused.head.reasonCodes.contains("TRANSITIVE_CANNOT_LINK"),
      refused.head.reasonCodes.toString
    )
    assert(refused.head.rulesFired.contains("CLUSTER_CONSTRAINT"), refused.head.rulesFired.toString)
    assertAgreement(r)
  }

  test("equal ORCID with incompatible names is CONFLICT and is not seeded") {
    val c = Fx.rc(m(n1, 1), m(n2, 1))
    val r = run(Vector(n1, n2), Vector(c))
    val d = pair(r, c)
    assertEquals(d.outcome, MatchOutcome.Conflict)
    assert(d.rulesFired.contains("ORCID_EQUAL_NAME_INCOMPATIBLE"), d.rulesFired.toString)
    val a1 = assignment(r, m(n1, 1).mentionId)
    val a2 = assignment(r, m(n2, 1).mentionId)
    assertNotEquals(a1.targetId, a2.targetId)
    assert(a1.targetId != orcidRid && a2.targetId != orcidRid)
    assertEquals((a1.decision, a2.decision), (MatchOutcome.Conflict, MatchOutcome.Conflict))
    assertAgreement(r)
  }

  test("equal ORCID with incompatible names and no candidate pair is not seeded either") {
    val r = run(Vector(n1, n2), Vector.empty)
    assertNotEquals(
      assignment(r, m(n1, 1).mentionId).targetId,
      assignment(r, m(n2, 1).mentionId).targetId
    )
  }

  test(
    "allowed variants (initials, inverted order, diacritics, middle initial, reordered) still seed"
  ) {
    val cs = Vector(
      Fx.rc(m(v1, 1), m(v2, 1)),
      Fx.rc(m(v1, 1), m(v3, 1)),
      Fx.rc(m(v1, 1), m(v4, 1)),
      Fx.rc(m(v2, 1), m(v3, 1))
    )
    val r = run(Vector(v1, v2, v3, v4), cs)
    cs.foreach { c =>
      val d = pair(r, c)
      assertEquals((d.outcome, d.rulesFired), (MatchOutcome.Accepted, Vector("ORCID_EQUAL")))
    }
    Vector(v1, v2, v3, v4).foreach { w =>
      val a = assignment(r, m(w, 1).mentionId)
      assertEquals(a.targetId, orcidRid)
      assertEquals(a.decision, MatchOutcome.Accepted)
      assert(a.reasonCodes.contains("ORCID_SEED"), a.reasonCodes.toString)
    }
    assertAgreement(r)
  }

  test("pair outcomes and assignments agree on the resolver fixtures") {
    import ResolverFixtures.*
    assertAgreement(Resolver.run(Fx.inputs(works, candidates), settings(None)))
  }
}
