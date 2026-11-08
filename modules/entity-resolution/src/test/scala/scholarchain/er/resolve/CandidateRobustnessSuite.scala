package scholarchain.er.resolve

import scholarchain.core.json.CoreJson
import scholarchain.core.model.{CandidateRef, MatchEntityKind, MatchOutcome, SourceType}
import scholarchain.er.Fx
import scholarchain.er.Fx.Au
import scholarchain.er.policy.PolicyFixtures

/**
 * Phase 11 D2: one contract-valid candidate must never abort a whole resolver run. Each case below
 * is a candidate that core's MatchCandidate contract accepts but that the resolver cannot or need
 * not decide; it becomes a typed CandidateReject and the rest of the run is resolved.
 */
class CandidateRobustnessSuite extends munit.FunSuite {
  import SourceType.*

  private val settings =
    ResolverSettings(PolicyFixtures.policy, Fx.RunId, "2026-10-22T00:00:00Z", None)

  // Two dblp records that carry one DOI, so both have the work ID doi:10.5555/er-synthetic.d1.
  private val y1 = Fx.work(
    Dblp,
    "journals/er-synthetic/Y1",
    "A study of graphs",
    Some(2020),
    Some("Synthetic Journal"),
    Vector(Au("Ann Lee")),
    doi = Some("10.5555/er-synthetic.d1")
  )
  private val y2 = Fx.work(
    Dblp,
    "journals/er-synthetic/Y2",
    "A study of graphs (extended)",
    Some(2021),
    Some("Synthetic Journal"),
    Vector(Au("Ann Lee")),
    doi = Some("10.5555/er-synthetic.d1")
  )
  private val other = Fx.work(
    Dblp,
    "journals/er-synthetic/Y3",
    "Unrelated",
    Some(2020),
    Some("Synthetic Journal"),
    Vector(Au("Bo Chen"))
  )

  test(
    "duplicate DOI: a WORK candidate of two records with one work ID is SAME_WORK_ID, not an abort"
  ) {
    assertEquals(y1.workId, y2.workId, "one DOI is one work ID")
    val c = Fx.wc(y1, y2)
    assert(CoreJson.encode(c).isRight, "the candidate is contract-valid")
    val r = Resolver.run(Fx.inputs(Vector(y1, y2, other), Vector(c)), settings)
    assertEquals(r.candidateRejects, Vector(CandidateReject(c.candidateId, "SAME_WORK_ID")))
    assertEquals(r.pairDecisions, Vector.empty)
    assertEquals(r.pairMatchDecisions, Vector.empty)
    assert(r.pairMatchDecisions.forall(d => d.sourceId != d.targetId))
    // Every mention of the run is still resolved.
    assertEquals(r.researchers.size, 3)
    assertEquals(r.assignments.size, 3)
    r.assignments.foreach(a => assert(CoreJson.encode(a).isRight))
  }

  test("duplicate DOI next to a decidable WORK candidate: the decidable one is still decided") {
    val w4 = Fx.work(
      Crossref,
      "10.5555/er-synthetic.d4",
      "A study of graphs",
      Some(2020),
      Some("Synthetic Journal"),
      Vector(Au("Ann Lee"))
    )
    val same = Fx.wc(y1, y2)
    val decidable = Fx.wc(y1, w4)
    val r = Resolver.run(Fx.inputs(Vector(y1, y2, w4), Vector(same, decidable)), settings)
    assertEquals(r.candidateRejects.map(_.reason), Vector("SAME_WORK_ID"))
    assertEquals(r.pairDecisions.map(_.candidateId), Vector(decidable.candidateId))
    // Same bibliographic fields, two different DOIs: an exact-ID conflict, decided as CONFLICT.
    assertEquals(r.pairDecisions.head.outcome, MatchOutcome.Conflict)
    assertEquals(r.pairMatchDecisions.size, 1)
  }

  test("a WORK candidate side whose source record belongs to another work is WORK_ID_MISMATCH") {
    // Contract-valid (id == workId on each side) but the dblp record Y3 has another work ID, so
    // features over it would describe a different pair than the candidate names.
    val forged = CandidateRef(y1.workId, Dblp, other.sourceRecordId, y1.workId)
    val w4 = Fx.work(
      Crossref,
      "10.5555/er-synthetic.d4",
      "Unrelated",
      Some(2020),
      Some("Synthetic Journal"),
      Vector(Au("Bo Chen"))
    )
    val c = scholarchain.core.model.MatchCandidate
      .create(
        MatchEntityKind.Work,
        forged,
        Fx.ref(w4),
        Map("hadoop.feature" -> 1.0),
        Vector("W|fixture"),
        "blocking-v1",
        "match-features-v1",
        scholarchain.core.model.Provenance.canonical(
          Vector(Fx.snap(Dblp), Fx.snap(Crossref)),
          Vector(other.sourceRecordId, w4.sourceRecordId),
          Fx.RunId,
          "hadoop.candidates",
          "candidates-v1",
          None
        )
      )
      .fold(e => throw new AssertionError(e), identity)
    assert(CoreJson.encode(c).isRight, CoreJson.encode(c).toString)
    val r = Resolver.run(Fx.inputs(Vector(other, w4), Vector(c)), settings)
    assertEquals(r.candidateRejects, Vector(CandidateReject(c.candidateId, "WORK_ID_MISMATCH")))
    assertEquals(r.pairDecisions, Vector.empty)
    assertEquals(r.researchers.size, 2)
  }
}
