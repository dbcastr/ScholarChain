package scholarchain.hadoop.teams

import scholarchain.core.ids.{AuthorMentionId, IdOrdering}
import scholarchain.core.model.{AuthorMention, Provenance, SourceSnapshot, SourceType, WorkRecord}
import scholarchain.core.validation.Validator
import scholarchain.hadoop.TestSupport

class PairExpansionSuite extends munit.FunSuite {
  private val key = "journals/test/P"

  private def work(n: Int): WorkRecord = {
    val prov = Provenance.canonical(
      Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")),
      Vector(key),
      TestSupport.RunId,
      "hadoop.dblp-normalize",
      "dblp-normalize-v1",
      Some("sha256:" + "b" * 64)
    )
    val ms = (1 to n).toVector.map { i =>
      AuthorMention(
        AuthorMention.SchemaVersion,
        AuthorMentionId.of(SourceType.Dblp, key, i).toOption.get,
        s"dblp:$key",
        SourceType.Dblp,
        key,
        i,
        s"Author $i",
        s"author $i",
        None,
        None,
        Vector.empty,
        Vector.empty,
        prov
      )
    }
    WorkRecord(
      WorkRecord.SchemaVersion,
      s"dblp:$key",
      SourceType.Dblp,
      key,
      Some("article"),
      "T",
      "t",
      Some(2020),
      None,
      None,
      None,
      Some(key),
      None,
      None,
      ms,
      Vector.empty,
      None,
      prov
    )
  }

  private def m(i: Int) = s"mention:dblp:$key#$i"

  test("pair counts are n * (n - 1) / 2 for 1, 2, 3, 4, and 12 authors") {
    Vector(1 -> 0, 2 -> 1, 3 -> 3, 4 -> 6, 12 -> 66).foreach { case (n, expected) =>
      val pairs = PairExpansion.pairs(work(n), TestSupport.RunId).toVector
      assertEquals(pairs.size, expected, s"n = $n")
      assertEquals(PairExpansion.pairCount(n), expected.toLong)
    }
  }

  test("one author: a team and an authorship, no pairs") {
    val w = work(1)
    assertEquals(PairExpansion.team(w, TestSupport.RunId).mentionIds, Vector(m(1)))
    assertEquals(PairExpansion.authorships(w, TestSupport.RunId).map(_.position), Vector(1))
    assert(PairExpansion.pairs(w, TestSupport.RunId).isEmpty)
  }

  test("two and three authors: the exact hand-checked pairs with positions") {
    val two = PairExpansion.pairs(work(2), TestSupport.RunId).toVector
    assertEquals(
      two.map(p => (p.mentionIdA, p.positionA, p.mentionIdB, p.positionB)),
      Vector((m(1), 1, m(2), 2))
    )
    val three = PairExpansion.pairs(work(3), TestSupport.RunId).toVector
    assertEquals(
      three.map(p => (p.positionA, p.positionB)).toSet,
      Set((1, 2), (1, 3), (2, 3))
    )
    assert(three.forall(_.teamSize == 3))
  }

  test("pairs are canonical by IdOrdering even when '#10' sorts before '#2'") {
    val pairs = PairExpansion.pairs(work(12), TestSupport.RunId).toVector
    val p = pairs.find(x => Set(x.positionA, x.positionB) == Set(2, 10)).get
    assertEquals(p.mentionIdA, m(10))
    assertEquals(p.positionA, 10)
    assertEquals(p.mentionIdB, m(2))
    assertEquals(p.positionB, 2)
    assert(pairs.forall(x => IdOrdering.compare(x.mentionIdA, x.mentionIdB) < 0))
    assertEquals(pairs.map(x => Set(x.positionA, x.positionB)).distinct.size, 66)
    assert(pairs.forall(x => x.positionA != x.positionB))
  }

  test("every pair, team, and authorship is valid and carries work, year, and provenance") {
    val w = work(4)
    val pairs = PairExpansion.pairs(w, TestSupport.RunId).toVector
    pairs.foreach { p =>
      assertEquals(Validator.validate(p), Vector.empty)
      assertEquals(p.workId, w.workId)
      assertEquals(p.year, Some(2020))
      assertEquals(p.provenance.sourceRecordIds, Vector(key))
      assertEquals(p.provenance.sources, Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")))
      assertEquals(p.provenance.runId, TestSupport.RunId)
      assertEquals(p.provenance.producer, "hadoop.teams")
      assertEquals(p.provenance.contentHash, w.provenance.contentHash)
    }
    assertEquals(Validator.validate(PairExpansion.team(w, TestSupport.RunId)), Vector.empty)
    PairExpansion.authorships(w, TestSupport.RunId).foreach(a =>
      assertEquals(Validator.validate(a), Vector.empty)
    )
    assert(PairExpansion.authorships(w, TestSupport.RunId).forall(_.researcherId.isEmpty))
  }

  test("pair counts do not overflow for very large teams") {
    assertEquals(PairExpansion.pairCount(100000), 4999950000L)
    assertEquals(PairExpansion.pairCount(0), 0L)
  }
}
