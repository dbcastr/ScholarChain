package scholarchain.rag.selection

import scholarchain.core.ids.{ChunkId, ContentHash, IdOrdering, MetricRecordId}
import scholarchain.core.model.{Provenance, TimeWindow}
import scholarchain.rag.RagFixtures
import scholarchain.rag.ingest.BoundedIngestion
import scholarchain.rag.render.GraphRecords
import scholarchain.rag.units.{PreparedUnit, RagRun, SemanticUnits}
import scholarchain.storage.rows.{MetricsRow, SemanticSummary}

/**
 * Feature tests of the embedding-unit selection policy `embedding-selection-v1`: quota arithmetic,
 * the exact selected set on a known fixture, type quotas, determinism across input order, the
 * manifest record, refusal of unknown document types, and moving selected units to the final run.
 */
class EmbeddingSelectionSuite extends munit.FunSuite {
  import RagFixtures.r

  private val W1 = RagFixtures.Window // 2015-2026
  private val W2 = TimeWindow(2020, 2026)

  /** A metrics row of `key` in window W2 with the given distinct-coauthor count. */
  private def w2Row(key: String, distinctCoauthors: Long): MetricsRow = {
    val base = RagFixtures.metricsRow(r(key), 1.0)
    val id = r(key).id
    val m = base.metrics.copy(
      windowStartYear = W2.startYear,
      windowEndYear = W2.endYear,
      distinctCoauthorCount = distinctCoauthors,
      provenance = base.metrics.provenance.copy(sourceRecordIds =
        Vector(MetricRecordId.of(id, W2.startYear, W2.endYear, RagFixtures.MetricVersion)
          .toOption.get)
      )
    )
    base.copy(metrics = m)
  }

  /**
   * The fixture world plus two researchers in a second window: greta first there (5 coauthors) and
   * bruno second (4). Units: 10 profiles, 6 community summaries, 2 paths, 14 works, 8 topics, 4
   * institutions.
   */
  private lazy val records: GraphRecords = {
    val b = RagFixtures.records
    b.copy(metrics = b.metrics ++ Vector(w2Row("greta", 5), w2Row("bruno", 4)))
  }
  private lazy val prepared: Vector[PreparedUnit] = {
    val (us, rejects, _) = BoundedIngestion.prepare(RagFixtures.run, records)
    assertEquals(rejects, Vector.empty)
    us
  }

  private def settings(target: Int) =
    SelectionSettings.of(EmbeddingSelection.PolicyVersion, target).toOption.get

  private def select(units: Vector[PreparedUnit], target: Int, rs: GraphRecords = records) =
    EmbeddingSelection.select(units, rs, settings(target)).fold(e => fail(e), identity)

  private def triple(p: PreparedUnit): (String, String, Option[TimeWindow]) =
    (p.unit.documentType, p.unit.entityId, p.unit.window)

  // ---- quotas ---------------------------------------------------------------------------------

  test("quotas follow the shares and give spare slots to the next types in priority order") {
    val plenty = Map(
      "researcher-profile" -> 200000,
      "community-summary" -> 3000,
      "topic-summary" -> 500,
      "institution-summary" -> 300,
      "collaboration-path" -> 40,
      "work-summary" -> 50000
    )
    // Base 6000/1000/800/500/500/1200; topics, institutions and paths are short by 300+200+460,
    // and the 960 spare slots go to researcher profiles first.
    assertEquals(
      EmbeddingSelection.quotas(10000, plenty),
      Vector(
        "researcher-profile" -> 6960,
        "community-summary" -> 1000,
        "topic-summary" -> 500,
        "institution-summary" -> 300,
        "collaboration-path" -> 40,
        "work-summary" -> 1200
      )
    )
    // Rounding: floors 4/0/0/0/0/0 for target 7; the remainder 3 goes one each in priority order.
    assertEquals(
      EmbeddingSelection.quotas(7, plenty).map(_._2),
      Vector(5, 1, 1, 0, 0, 0)
    )
    // At most the target in total, and never more of a type than exists.
    val few = Map("researcher-profile" -> 3, "work-summary" -> 2)
    assertEquals(
      EmbeddingSelection.quotas(10000, few).toMap.filter(_._2 > 0),
      Map("researcher-profile" -> 3, "work-summary" -> 2)
    )
    (1 to 60).foreach { t =>
      val q = EmbeddingSelection.quotas(t, plenty)
      assertEquals(q.map(_._2).sum, t, s"target $t")
      q.foreach { case (k, n) => assert(n >= 0 && n <= plenty(k)) }
    }
  }

  // ---- the exact set --------------------------------------------------------------------------

  test("the exact selected set on the known fixture (target 10)") {
    val sel = select(prepared, 10)
    // Quotas for 10: floors 6/1/0/0/0/1, remainder 2 to profiles and communities.
    assertEquals(
      sel.outcome.selectedPerType,
      Vector(
        "researcher-profile" -> 7,
        "community-summary" -> 2,
        "topic-summary" -> 0,
        "institution-summary" -> 0,
        "collaboration-path" -> 0,
        "work-summary" -> 1
      )
    )
    // Profiles: best per-window rank. Window 2015-2026 by distinct coauthors, weighted degree:
    // carmen, alice, esther, bruno, dmitri, felix, greta, hector; window 2020-2026: greta, bruno.
    // carmen and greta rank first, then alice and bruno, then esther (greta and bruno with both
    // windows): 1 + 2 + 1 + 2 + 1 = 7 profiles. dmitri, felix and hector are left out.
    // Communities: two members each in 2015-2026 (one in 2020-2026); ties by community ID.
    // Works: the most recent work (W1009, 2024).
    val expected = Set[(String, String, Option[TimeWindow])](
      ("researcher-profile", r("carmen").id, Some(W1)),
      ("researcher-profile", r("greta").id, Some(W1)),
      ("researcher-profile", r("greta").id, Some(W2)),
      ("researcher-profile", r("alice").id, Some(W1)),
      ("researcher-profile", r("bruno").id, Some(W1)),
      ("researcher-profile", r("bruno").id, Some(W2)),
      ("researcher-profile", r("esther").id, Some(W1)),
      ("community-summary", "comm-biology-2015-2026", Some(W1)),
      ("community-summary", "comm-databases-2015-2026", Some(W1)),
      ("work-summary", "openalex:W1009", None)
    )
    assertEquals(sel.units.map(triple).toSet, expected)
    assertEquals(sel.units.size, 10)
    // Output in canonical chunk-ID order; the outcome lists exactly those IDs.
    assertEquals(sel.units.map(_.unit.chunkId), sel.units.map(_.unit.chunkId).sorted(IdOrdering))
    assertEquals(sel.outcome.selectedChunkIds, sel.units.map(_.unit.chunkId))
    assertEquals(sel.outcome.selected, 10)
    assertEquals(sel.outcome.unitsSeen, 44)
    assertEquals(sel.outcome.distinctChunkIds, 44)
    assertEquals(
      sel.outcome.seenPerType,
      Vector(
        "researcher-profile" -> 10,
        "community-summary" -> 6,
        "topic-summary" -> 8,
        "institution-summary" -> 4,
        "collaboration-path" -> 2,
        "work-summary" -> 14
      )
    )
  }

  test("type quotas: every type gets its share, and a run within the target selects every unit") {
    val sel = select(prepared, 20)
    // Floors 12/2/1/1/1/2 (+1 remainder to profiles = 13); profiles have only 10, so the 3 spare
    // slots go to community summaries (the next type with units left).
    assertEquals(
      sel.outcome.quotaPerType.map(_._2),
      Vector(10, 5, 1, 1, 1, 2)
    )
    assertEquals(sel.outcome.selectedPerType, sel.outcome.quotaPerType)
    val byType = sel.units.groupBy(_.unit.documentType).map { case (t, us) => t -> us.size }
    assertEquals(byType, sel.outcome.selectedPerType.filter(_._2 > 0).toMap)
    // Topics: the most works first (T103 query optimization, 5 works); institutions: most members,
    // ties by ID (I201); path: smallest path ID; works: 2024, then 2023.
    val picked = sel.units.map(p => p.unit.documentType -> p.unit.entityId).toSet
    assert(picked.contains("topic-summary" -> "openalex:T103"), picked)
    assert(picked.contains("institution-summary" -> "openalex:I201"), picked)
    assert(picked.contains("collaboration-path" -> RagFixtures.PathAliceToEsther), picked)
    assert(picked.contains("work-summary" -> "openalex:W1009"), picked)
    assert(picked.contains("work-summary" -> "openalex:W1006"), picked)

    assertEquals(sel.outcome.shortfall, 0)

    // Fewer eligible units than the target: every unit once, no padding, and the gap recorded.
    val all = select(prepared, 1000)
    assertEquals(all.outcome.selected, prepared.size)
    assertEquals(all.units.size, prepared.size, "no unit is repeated to reach the target")
    assertEquals(all.units.map(_.unit.chunkId).toSet, prepared.map(_.unit.chunkId).toSet)
    assertEquals(all.outcome.selectedPerType, all.outcome.seenPerType)
    assertEquals(all.outcome.shortfall, 1000 - 44)
    assertEquals(all.outcome.manifestParameters("embeddingSelection.shortfall"), "956")
    assertEquals(all.outcome.toJson("shortfall").num.toInt, 956)
  }

  // ---- determinism ----------------------------------------------------------------------------

  test("determinism: input order of units and graph records never changes the selection") {
    val reference = select(prepared, 10)
    val shuffledRecords = records.copy(
      nodes = new scala.util.Random(7).shuffle(records.nodes),
      edges = records.edges.reverse,
      metrics = new scala.util.Random(11).shuffle(records.metrics),
      coauthorEdges = records.coauthorEdges.reverse
    )
    Vector(
      prepared.reverse,
      new scala.util.Random(42).shuffle(prepared),
      new scala.util.Random(43).shuffle(prepared)
    ).foreach { order =>
      Vector(records, shuffledRecords).foreach { rs =>
        val again = select(order, 10, rs)
        assertEquals(again.outcome, reference.outcome)
        assertEquals(again.units.map(_.unit), reference.units.map(_.unit))
      }
    }
    // Identical copies of one unit collapse to one chunk ID but stay in the output, so the
    // pipeline can still detect a conflicting duplicate.
    val dup = select(prepared ++ prepared.take(3), 1000)
    assertEquals(dup.outcome.unitsSeen, prepared.size + 3)
    assertEquals(dup.outcome.distinctChunkIds, prepared.size)
    assertEquals(dup.outcome.selected, prepared.size)
    assertEquals(dup.units.size, prepared.size + 3)
  }

  // ---- manifest record ------------------------------------------------------------------------

  test("the manifest record names policy, target, shares, counts and the hash of the selection") {
    val sel = select(prepared, 10)
    val ps = sel.outcome.manifestParameters
    val hash = "sha256:" + scholarchain.core.ids.Hashing.sha256Hex(
      sel.units.map(_.unit.chunkId).sorted(IdOrdering).mkString("\n")
        .getBytes(java.nio.charset.StandardCharsets.UTF_8)
    )
    assertEquals(
      ps,
      Map(
        "embeddingSelection.policy" -> "embedding-selection-v1",
        "embeddingSelection.target" -> "10",
        "embeddingSelection.shares" ->
          ("researcher-profile=6000,community-summary=1000,topic-summary=800," +
            "institution-summary=500,collaboration-path=500,work-summary=1200"),
        "embeddingSelection.unitsSeen" -> "44",
        "embeddingSelection.distinctChunkIds" -> "44",
        "embeddingSelection.seenPerType" ->
          ("researcher-profile=10,community-summary=6,topic-summary=8," +
            "institution-summary=4,collaboration-path=2,work-summary=14"),
        "embeddingSelection.quotaPerType" ->
          ("researcher-profile=7,community-summary=2,topic-summary=0," +
            "institution-summary=0,collaboration-path=0,work-summary=1"),
        "embeddingSelection.selectedPerType" ->
          ("researcher-profile=7,community-summary=2,topic-summary=0," +
            "institution-summary=0,collaboration-path=0,work-summary=1"),
        "embeddingSelection.selected" -> "10",
        "embeddingSelection.shortfall" -> "0",
        "embeddingSelection.selectedChunkIdsSha256" -> hash
      )
    )
    // A different selection is a different hash; the record goes into a valid manifest whose run
    // ID differs from the run without a selection.
    assertNotEquals(select(prepared, 11).outcome.selectedChunkIdsSha256, hash)
    val args = (
      RagFixtures.CodeVersion,
      RagFixtures.ConfigHash,
      RagFixtures.GraphRunId,
      Vector(scholarchain.core.model.SourceType.Dblp -> RagFixtures.Snapshot),
      RagFixtures.modelVersion.label
    )
    val plain = RagRun.manifest(args._1, args._2, args._3, args._4, args._5, 1).toOption.get
    val withSel = RagRun.manifest(args._1, args._2, args._3, args._4, args._5, 1, ps).toOption.get
    assertNotEquals(withSel.runId, plain.runId)
    assertEquals(withSel.parameters -- ps.keySet, plain.parameters)
    assertEquals(
      RagRun.manifest(args._1, args._2, args._3, args._4, args._5, 1, Map.empty).map(_.runId),
      Right(plain.runId),
      "no extra parameters: the run ID is unchanged"
    )
    assert(
      RagRun.of(args._1, args._2, args._3, args._4, args._5, 1, Map("templateSet" -> "x")).isLeft,
      "an extra parameter never overwrites a base parameter"
    )
  }

  // ---- refusals and settings ------------------------------------------------------------------

  test("a document type without a share refuses the selection; settings are validated") {
    val text = "Keyword overview of quantum error correction research."
    val hash = ContentHash.ofText(text)
    val id = "keywords-quantum"
    val refs = Vector(id)
    val s = SemanticSummary(
      ChunkId.of(id, "semantic-summary-v1", "keyword-summary", None, hash).toOption.get,
      id,
      text,
      hash,
      "semantic-summary-v1",
      RagFixtures.MetricVersion,
      refs,
      None,
      RagFixtures.GraphRunId,
      Provenance.canonical(
        RagFixtures.Sources,
        refs,
        RagFixtures.GraphRunId,
        "spark.semantic-summaries",
        "semantic-summaries-v1",
        Some(hash)
      ),
      "keyword-summary"
    )
    val odd = SemanticUnits.fromSparkSummary(s, None).fold(e => fail(e.toString), identity)
    val refused = EmbeddingSelection.select(prepared :+ odd, records, settings(1000))
    assert(refused.left.exists(_.contains("keyword-summary")), refused.toString)

    // The hard bound: at most 12,000 real units per run (decision-14 raised it from 10,000 so the
    // course target 10,250 and hard bound 10,500 are accepted).
    assertEquals(EmbeddingSelection.MaxTargetCap, 12000)
    assert(SelectionSettings.of(EmbeddingSelection.PolicyVersion, 10250).isRight)
    assert(SelectionSettings.of(EmbeddingSelection.PolicyVersion, 10500).isRight)
    assert(SelectionSettings.of(EmbeddingSelection.PolicyVersion, 12000).isRight)
    assert(SelectionSettings.of(EmbeddingSelection.PolicyVersion, 12001).isLeft)
    assert(SelectionSettings.of("embedding-selection-v0", 10).isLeft)
    assert(SelectionSettings.of(EmbeddingSelection.PolicyVersion, 0).isLeft)
    assert(
      SelectionSettings.of(EmbeddingSelection.PolicyVersion, EmbeddingSelection.MaxTargetCap + 1)
        .isLeft
    )
  }

  test("selected units move to the final run with provenance intact; foreign units are refused") {
    val sel = select(prepared, 10)
    val to = RagRun.of(
      RagFixtures.CodeVersion,
      RagFixtures.ConfigHash,
      RagFixtures.GraphRunId,
      Vector(scholarchain.core.model.SourceType.Dblp -> RagFixtures.Snapshot),
      RagFixtures.modelVersion.label,
      1,
      sel.outcome.manifestParameters
    ).toOption.get
    sel.units.foreach { p =>
      val moved = SemanticUnits.rebind(p, RagFixtures.run, to).fold(e => fail(e.toString), identity)
      assertEquals(moved.unit.runId, to.runId)
      assertEquals(moved.unit.provenance.runId, to.runId)
      assertEquals(moved.unit.chunkId, p.unit.chunkId)
      assertEquals(moved.unit.text, p.unit.text)
      assertEquals(
        moved.unit.provenance.copy(runId = p.unit.provenance.runId),
        p.unit.provenance
      )
      // Moving from the wrong run is refused.
      assert(SemanticUnits.rebind(moved, RagFixtures.run, to).isLeft)
    }
    val otherGraph = RagRun(to.runId, "run-" + "0" * 64)
    assert(SemanticUnits.rebind(sel.units.head, RagFixtures.run, otherGraph).isLeft)
  }
}
