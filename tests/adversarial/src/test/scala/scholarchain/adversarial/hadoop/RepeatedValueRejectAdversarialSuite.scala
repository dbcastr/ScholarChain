package scholarchain.adversarial.hadoop

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.adversarial.hadoop.RepeatedRejectFixtures as F
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{RejectRecord, SourceType}
import scholarchain.hadoop.sources.{NormalizeResult, OrcidNormalizer}

/**
 * Code review phase 04, finding 2, at the normalizer level: the same invalid value repeated inside
 * one source record must yield one distinct retained reject per occurrence, each with an indexed
 * path, and one counter increment per reject. Byte-identical rejects are collapsed by the normalize
 * reducer, so any two equal rejects here mean counters and reject outputs disagree downstream (the
 * LocalJobRunner check is in AdversarialPipelineSuite, fixture D).
 */
class RepeatedValueRejectAdversarialSuite extends munit.FunSuite {

  private def pc(r: RejectRecord): Vector[(String, String)] =
    r.violations.map(v => (v.path, v.code))

  private def assertDistinctRetained(
      label: String,
      r: NormalizeResult,
      src: SourceType,
      expected: Vector[(String, String)]
  ): Vector[RejectRecord] = {
    assertAccountedFor(r, src)
    val rs = validRejects(r)
    assert(rs.forall(_.recordRetained), s"$label: $rs")
    // One violation per value reject; the multiset of (path, code) is exactly the expected one.
    assertEquals(rs.map(_.violations.size), Vector.fill(rs.size)(1), label)
    assertEquals(rs.flatMap(pc).sorted, expected.sorted, label)
    // The reducer collapses byte-identical values: every encoded reject must differ.
    val wire = rs.map(x => CoreJson.encode(x).fold(e => fail(e.toString), identity))
    assertEquals(
      wire.distinct.size,
      wire.size,
      s"$label: identical rejects: ${wire.mkString("\n")}"
    )
    // One counter increment per reject written.
    assertEquals(
      counts(r),
      Map(s"${src.wire}.ACCEPTED" -> 1, s"${src.wire}.INVALID_IDENTIFIER" -> expected.size),
      label
    )
    rs
  }

  test("dblp: the same invalid DOI <ee> twice yields ee[1] and ee[2], not one collapsed path") {
    val rs = assertDistinctRetained(
      "dblp repeated ee",
      dblp(F.dblpRecord, charset = java.nio.charset.StandardCharsets.UTF_8),
      SourceType.Dblp,
      F.dblpExpected
    )
    assert(rs.forall(_.sourceRecordId.contains(F.DblpKey)), rs)
    // The work itself is kept, without a DOI (no valid DOI link).
    val ws = validWorks(dblp(F.dblpRecord, charset = java.nio.charset.StandardCharsets.UTF_8))
    assertEquals(ws.map(w => (w.sourceRecordId, w.doi)), Vector((F.DblpKey, None)))
  }

  test("ORCID: a repeated invalid DOI and a repeated invalid ROR yield indexed, distinct rejects") {
    val r = OrcidNormalizer.normalize(input(SourceType.Orcid, F.orcidXml))
    val rs = assertDistinctRetained("orcid repeated", r, SourceType.Orcid, F.orcidExpected)
    assert(rs.forall(_.sourceRecordId.contains(F.OrcidId)), rs)
    val ps = profiles(r)
    assertEquals(
      ps.map(p => (p.sourceRecordId, p.workDois, p.institutionIds)),
      Vector((F.OrcidId, Vector.empty[String], Vector.empty[String]))
    )
  }

  test("index-less paths are gone for the repeated-element rejects") {
    val all =
      validRejects(dblp(F.dblpRecord, charset = java.nio.charset.StandardCharsets.UTF_8)) ++
        validRejects(OrcidNormalizer.normalize(input(SourceType.Orcid, F.orcidXml)))
    val bare = all.flatMap(pc).map(_._1).filter(p =>
      p == "ee" || p == "works.external-id" || p == "organization"
    )
    assertEquals(bare, Vector.empty[String])
  }
}
