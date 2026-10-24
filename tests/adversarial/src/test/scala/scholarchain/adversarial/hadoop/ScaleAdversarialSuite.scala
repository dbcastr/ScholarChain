package scholarchain.adversarial.hadoop

import scholarchain.adversarial.hadoop.Adv.*
import scholarchain.core.ids.IdOrdering
import scholarchain.core.json.CoreJson
import scholarchain.core.model.WorkRecord
import scholarchain.hadoop.features.{BlockMember, BlockingKeys, MatchFeatures}
import scholarchain.hadoop.teams.PairExpansion

/**
 * Common names and giant teams at the function level: blocking keys of very common names, bounded
 * coauthor context, homonym features, pair counts without overflow, and full pair expansion of a
 * 1000-author paper parsed from dblp XML. The reducer-level bounds (maxBlockSize,
 * maxPairExpansionTeamSize, OVERSIZE_* counters) are covered by the LocalJobRunner suite.
 */
class ScaleAdversarialSuite extends munit.FunSuite {

  private def keysOf(raw: String): Vector[String] =
    BlockingKeys.researcher(scholarchain.hadoop.text.TextNormalization.name(raw))

  test("spellings of one very common name share the surname-initial block") {
    val spellings = Vector(
      "Wei Wang",
      "WANG Wei",
      "W. Wang",
      "Wei Wang 0001",
      "Wei Wang 0137",
      "W\u00e9i W\u00e1ng",
      "We\u0301i Wa\u0301ng",
      "\uff37\uff45\uff49 \uff37\uff41\uff4e\uff47",
      "  wei   wang  "
    )
    spellings.foreach(s => assert(keysOf(s).contains("R|wang|w"), s"$s -> ${keysOf(s)}"))
    // Hyphenated and one-token forms are different keys (documented blocking-v1 behavior).
    assertEquals(keysOf("Wei-Wang"), Vector("R|wei-wang|"))
    assertEquals(keysOf("Wang"), Vector("R|wang|"))
    assertEquals(keysOf(""), Vector.empty)
  }

  test("homonym suffixes of the same common name are a feature conflict, not a merge") {
    def member(key: String, name: String) =
      BlockMember.ofWork(
        validWorks(dblp(article(key = key, authors = Seq(name)))).head,
        Snapshot,
        50
      )(1)
    val a = member("journals/adv/H1", "Wei Wang 0001")
    val b = member("journals/adv/H2", "Wei Wang 0002")
    val c = member("journals/adv/H3", "Wei Wang 0001")
    assertEquals((a.normalizedName, a.homonymSuffix), ("wei wang", Some("0001")))
    assertEquals(MatchFeatures.researcher(a, b).get("homonymSuffixConflict"), Some(1.0))
    assertEquals(MatchFeatures.researcher(a, c).get("homonymSuffixConflict"), Some(0.0))
    assertEquals(MatchFeatures.researcher(a, b)("nameExact"), 1.0)
  }

  // ------------------------------------------------------------------------------------------
  // Giant teams
  // ------------------------------------------------------------------------------------------

  test("pairCount is n(n-1)/2 as a Long with no Int overflow (values computed in Python)") {
    val expected = Vector(
      0 -> 0L,
      1 -> 0L,
      2 -> 1L,
      3 -> 3L,
      100 -> 4950L,
      101 -> 5050L,
      1000 -> 499500L,
      1500 -> 1124250L,
      65536 -> 2147450880L,
      65537 -> 2147516416L,
      100000 -> 4999950000L,
      Int.MaxValue -> 2305843005992468481L
    )
    assertEquals(expected.map { case (n, _) => n -> PairExpansion.pairCount(n) }, expected)
    assert(PairExpansion.pairCount(65537) > Int.MaxValue.toLong)
    assertEquals(PairExpansion.pairCount(-5), 0L)
  }

  private def giant(n: Int, key: String = "journals/adv/Giant"): WorkRecord = {
    val authors = (1 to n).map(i => s"Given$i Family$i")
    val r = dblp(article(key = key, authors = authors, title = "A Giant Team."))
    assertEquals(validRejects(r), Vector.empty)
    validWorks(r).head
  }

  test("a 1000-author paper parses and expands to exactly 499500 distinct canonical pairs") {
    val w = giant(1000)
    assertEquals(w.authors.size, 1000)
    assertEquals(w.authors.map(_.position), (1 to 1000).toVector)
    val team = PairExpansion.team(w, RunId)
    assertEquals(team.teamSize, 1000)
    assertEquals(team.mentionIds, w.authors.map(_.mentionId))
    CoreJson.encode(team).fold(e => fail(e.toString), identity)
    val auths = PairExpansion.authorships(w, RunId)
    assertEquals(auths.map(_.position), (1 to 1000).toVector)
    auths.foreach(a => CoreJson.encode(a).fold(e => fail(e.toString), identity))

    var count = 0L
    val seen = new java.util.HashSet[(String, String)]()
    val byId = w.authors.map(m => m.mentionId -> m.position).toMap
    PairExpansion.pairs(w, RunId).foreach { p =>
      count += 1
      assert(IdOrdering.compare(p.mentionIdA, p.mentionIdB) < 0, s"not canonical: $p")
      assert(seen.add((p.mentionIdA, p.mentionIdB)), s"duplicate pair $p")
      assertEquals((byId(p.mentionIdA), byId(p.mentionIdB)), (p.positionA, p.positionB))
      assertEquals((p.workId, p.year, p.teamSize), (w.workId, Some(2020), 1000))
      if (count % 997 == 1) CoreJson.encode(p).fold(e => fail(e.toString), _ => ())
    }
    assertEquals(count, 499500L)
    assertEquals(count, PairExpansion.pairCount(1000))
    // '#10' sorts before '#2' in IdOrdering; positions follow the IDs, not the sort order.
    assert(seen.contains((
      "mention:dblp:journals/adv/Giant#10",
      "mention:dblp:journals/adv/Giant#2"
    )))
  }

  test("pair expansion is lazy: a 1500-author team is counted without materializing pairs") {
    val w = giant(1500, "journals/adv/Giant1500")
    val it = PairExpansion.pairs(w, RunId)
    assertEquals(it.take(3).size, 3)
    assertEquals(PairExpansion.pairs(w, RunId).size.toLong, 1124250L)
  }

  test("repeated names in one team are distinct positions, never self-pairs") {
    val w = validWorks(dblp(article(authors = Seq("Wei Wang", "Wei Wang", "Wei Wang")))).head
    val ps = PairExpansion.pairs(w, RunId).toVector
    assertEquals(ps.map(p => (p.positionA, p.positionB)).sorted, Vector((1, 2), (1, 3), (2, 3)))
    assert(ps.forall(p => p.mentionIdA != p.mentionIdB))
  }

  test("a giant team's blocking members carry bounded coauthor context") {
    val w = giant(1000, "journals/adv/GiantB")
    val members = BlockMember.ofWork(w, Snapshot, 50)
    assertEquals(members.size, 1001)
    assertEquals(members.head.kind, "W")
    assertEquals(members.head.authorSurnames.size, 50)
    assertEquals(members.head.authorCount, 1000)
    assert(members.tail.forall(m => m.coauthors.size == 50 && m.authorCount == 1000))
    assert(members.tail.forall(m => !m.coauthors.contains(m.normalizedName)))
    // One distinct researcher block pair per author: no artificial common block.
    val keys = members.tail.flatMap(m => BlockingKeys.of(m, 3))
    assertEquals(keys.distinct.size, 2000)
  }
}
