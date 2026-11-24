package scholarchain.storage.loaders

import scholarchain.core.ids.{ContentHash, Hashing, IdOrdering, NameKey, ResearcherId}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  CanonicalResearcher,
  GraphNodeType,
  MatchDecision,
  MatchEntityKind,
  MatchOutcome,
  Provenance
}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.{RejectCode, StorageError}
import scholarchain.storage.dynamodb.AttrValue.S
import scholarchain.storage.dynamodb.{
  DynamoResearcherNameIndex,
  DynamoStore,
  InMemoryDynamoStore,
  InMemoryResearcherNameIndex,
  Item,
  LogicalTable,
  NameIndexKeys,
  ResearcherAffiliation,
  ResearcherNameCandidate,
  ResearcherNameIndex,
  KeyCondition,
  QueryPage,
  ResearcherNameMarker,
  WriteCondition
}

/**
 * The researcher name index end to end: ER outputs (CanonicalResearcher, per-mention assignment
 * MatchDecisions) plus Spark Institution nodes -> builder -> EntityLinkCache (EL4/EL5) -> reader,
 * against distractor data of another ER policy and run. Every assertion fails if the rule it names
 * is broken.
 */
class ResearcherNameIndexSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val ErPolicy = "er-v1"
  private val ErRun: String = "run-" + Hashing.sha256Hex("er-run".getBytes("UTF-8"))
  private val OtherErRun: String = "run-" + Hashing.sha256Hex("er-run-2".getBytes("UTF-8"))
  private val Uri = s"s3://curated-bucket/entity-resolution/run=$ErRun/researchers/"
  private val Mit = "ror:042nb2s44"
  private val Stanford = "ror:00f54p054"
  private val Orcid = "0000-0002-1825-0097"
  private val OrcidResearcher: String = ResearcherId.fromOrcid(Orcid).get
  private val R4v2: String = "sc-researcher:er-v2:" + Hashing.sha256Hex("r4v2".getBytes("UTF-8"))

  private def m(i: Int): String = mention(i, 1)

  private def researcher(
      rid: String,
      display: String,
      variants: Vector[String],
      institutions: Vector[String],
      mentions: Vector[String],
      run: String = ErRun,
      policy: String = ErPolicy
  ): CanonicalResearcher =
    CanonicalResearcher(
      CanonicalResearcher.SchemaVersion,
      rid,
      display,
      ResearcherId.orcidOf(rid),
      Vector.empty,
      IdOrdering.canonicalSet(variants),
      IdOrdering.canonicalSet(institutions),
      mentions.size.toLong,
      policy,
      Provenance.canonical(Vector(Dblp), mentions, run, "entity-resolution.resolve", policy, None)
    )

  private def assignment(
      mentionId: String,
      rid: String,
      outcome: MatchOutcome,
      confidence: Double,
      run: String = ErRun,
      policy: String = ErPolicy
  ): MatchDecision =
    MatchDecision(
      MatchDecision.SchemaVersion,
      MatchEntityKind.Researcher,
      mentionId,
      rid,
      Map("cluster.size" -> 1.0),
      Vector("CLUSTER_ASSIGNMENT"),
      outcome,
      confidence,
      Vector("CLUSTER_MEMBER"),
      policy,
      None,
      None,
      "2026-11-01T00:00:00Z",
      run,
      Provenance.canonical(
        Vector(Dblp),
        Vector(mentionId),
        run,
        "entity-resolution.resolve",
        policy,
        None
      )
    )

  private def json[A](a: A)(implicit
      w: upickle.default.Writer[A],
      v: scholarchain.core.validation.Validator[A]
  ): ujson.Value = ujson.read(CoreJson.encode(a).fold(e => fail(e.toString), identity))

  // ---- the ER world ------------------------------------------------------------------------------
  //  r0 "Wei Zhang" (MIT): m1 0.97, m2 0.95 ACCEPTED         -> indexed, confidence 0.95
  //  r1 "Wei Zhang" (Stanford, no name in the graph): m3 ACCEPTED -> indexed: a same-name pair
  //  r2 "Greta Lindqvist": m4 ACCEPTED, m5 CONFLICT         -> NOT_ACCEPTED, not indexed
  //  r3 "José O'Neil": mentionCount 2, one decision         -> DECISIONS_INCOMPLETE
  //  orcid "Ana Lima": m7 ACCEPTED                          -> indexed with its ORCID
  //  r5 has two different decisions for m9                  -> CONFLICTING_DUPLICATE
  //  m8 targets r4, which has no researcher record          -> MISSING_ENDPOINT

  private val researchersRows: Vector[ujson.Value] = Vector(
    researcher(
      r(0),
      "Wei Zhang",
      Vector("Wei Zhang", "Wei Zhang 0001"),
      Vector(Mit),
      Vector(m(1), m(2))
    ),
    researcher(
      r(1),
      "Wei Zhang",
      Vector("Wei Zhang 0002", "Zhang Wei"),
      Vector(Stanford),
      Vector(m(3))
    ),
    researcher(
      r(2),
      "Greta Lindqvist",
      Vector("Greta Lindqvist"),
      Vector.empty,
      Vector(m(4), m(5))
    ),
    researcher(r(3), "José O'Neil", Vector("José O'Neil"), Vector.empty, Vector(m(6), m(10))),
    researcher(
      OrcidResearcher,
      "Ana Lima",
      Vector("Ana Lima", "A. Lima"),
      Vector(Mit),
      Vector(m(7))
    ),
    researcher(r(5), "Kim Park", Vector("Kim Park"), Vector.empty, Vector(m(9)))
  ).map(json(_))

  private val assignmentRows: Vector[ujson.Value] = Vector(
    assignment(m(1), r(0), MatchOutcome.Accepted, 0.97),
    assignment(m(2), r(0), MatchOutcome.Accepted, 0.95),
    assignment(m(2), r(0), MatchOutcome.Accepted, 0.95), // identical duplicate: collapses
    assignment(m(3), r(1), MatchOutcome.Accepted, 0.99),
    assignment(m(4), r(2), MatchOutcome.Accepted, 0.99),
    assignment(m(5), r(2), MatchOutcome.Conflict, 0.40),
    assignment(m(6), r(3), MatchOutcome.Accepted, 0.99),
    assignment(m(7), OrcidResearcher, MatchOutcome.Accepted, 1.0),
    assignment(m(8), r(4), MatchOutcome.Accepted, 0.99),
    assignment(m(9), r(5), MatchOutcome.Accepted, 0.99),
    assignment(m(9), r(5), MatchOutcome.Accepted, 0.98),
    assignment(m(11), r(0), MatchOutcome.Accepted, 0.99, policy = "er-v2"),
    assignment(m(12), r(0), MatchOutcome.Accepted, 0.99, run = OtherErRun)
  ).map(json(_))

  private val institutionNodes: Vector[ujson.Value] = Vector(
    nodeRow(node(Mit, GraphNodeType.Institution, Map("name" -> "Network Science Institute"))),
    nodeRow(node(w(1), GraphNodeType.Work, Map("title" -> "ignored")))
  )

  private def input(
      researchers: Vector[ujson.Value] = researchersRows,
      assignments: Vector[ujson.Value] = assignmentRows,
      names: Option[Vector[ujson.Value]] = Some(institutionNodes),
      policy: String = ErPolicy,
      run: String = ErRun
  ): NameIndexInput =
    NameIndexInput(
      policy,
      run,
      source("er-researchers", researchers),
      source("er-assignments", assignments),
      Uri,
      names.map(ns => InstitutionNameSource(GraphRun, source("graph-nodes", ns)))
    )

  private def bounds(maxIds: Int = 100, maxRecords: Int = 1000): NameIndexBounds =
    NameIndexBounds.of(maxIds, maxRecords).fold(e => fail(e), identity)

  private def loaded(): (InMemoryDynamoStore, NameIndexLoadReport) = {
    val store = new InMemoryDynamoStore
    val rep = new ResearcherNameIndexLoader(store, retrier()).load(input(), bounds())
      .fold(e => fail(e.toString), identity)
    (store, rep)
  }

  private def index(store: InMemoryDynamoStore, policy: String = ErPolicy, run: String = ErRun) =
    DynamoResearcherNameIndex(store, retrier(), policy, run).fold(e => fail(e.toString), identity)

  private def key(name: String): String = NameKey.of(name).get

  // ---- builder rules -----------------------------------------------------------------------------

  test(
    "only researchers whose every assignment is ACCEPTED are indexed; every refusal is a coded reject"
  ) {
    val b =
      ResearcherNameIndexBuilder.build(input(), bounds()).fold(e => fail(e.toString), identity)
    assertEquals(
      b.candidates.map(_.researcherId),
      IdOrdering.canonicalSet(Vector(r(0), r(1), OrcidResearcher))
    )
    def codesOf(k: String): Set[String] =
      b.rejects.filter(_.recordKey == k).flatMap(_.codes).toSet
    // r2 (one CONFLICT among complete decisions) is a policy exclusion, never a reject.
    assertEquals(codesOf(r(2)), Set.empty[String])
    assert(!b.rejects.exists(_.codes.contains(RejectCode.NotAccepted)), b.rejects)
    assertEquals(
      b.exclusions.map(e => (e.researcherId, e.reason, e.outcomes)),
      Vector((r(2), RejectCode.NotAccepted, Vector(ExcludedOutcomeCount("CONFLICT", 1))))
    )
    assertEquals(codesOf(r(3)), Set(RejectCode.DecisionsIncomplete))
    assertEquals(codesOf(r(5)), Set(RejectCode.ConflictingDuplicate))
    assertEquals(codesOf(m(9)), Set(RejectCode.ConflictingDuplicate))
    assertEquals(codesOf(m(8)), Set(RejectCode.MissingEndpoint))
    assertEquals(codesOf(m(11)), Set(RejectCode.PolicyMismatch))
    assertEquals(codesOf(m(12)), Set(RejectCode.RunMismatch))
    assert(b.rejects.forall(_.target == ResearcherNameIndexBuilder.Target))
    // Every excluded researcher with a name leaves a marker under its key; r4 (MISSING_ENDPOINT)
    // has no researcher record, so no name and no marker.
    assertEquals(
      b.markers.map(m => (m.nameKey, m.markerId, m.researcherId, m.reason)).toSet,
      Set(
        (key("Greta Lindqvist"), r(2), Some(r(2)), RejectCode.NotAccepted),
        (key("José O'Neil"), r(3), Some(r(3)), RejectCode.DecisionsIncomplete),
        (key("Kim Park"), r(5), Some(r(5)), RejectCode.ConflictingDuplicate)
      )
    )
    assertEquals(
      b.markers,
      b.markers.sortBy(m => (m.nameKey, m.markerId))(Ordering.Tuple2(IdOrdering, IdOrdering))
    )
    assert(!b.markers.exists(_.researcherId.contains(r(4))))
  }

  // ---- policy exclusions (Phase 15 work order 27) -------------------------------------------------

  private val mixedR: String = rid("mixed-outcomes")
  private val mixedRecord: CanonicalResearcher =
    researcher(
      mixedR,
      "Lena Novak",
      Vector("Lena Novak", "L. Novak"),
      Vector(Mit),
      Vector(m(40), m(41), m(42), m(43), m(44))
    )

  /** One researcher with every non-ACCEPTED outcome, plus an accepted one. */
  private def mixedInput(maxIds: Int = 100): (NameIndexInput, NameIndexBounds) =
    (
      input(
        researchers = Vector(
          json(mixedRecord),
          json(researcher(rid("ok"), "Omar Haddad", Vector.empty, Vector.empty, Vector(m(45))))
        ),
        assignments = Vector(
          assignment(m(40), mixedR, MatchOutcome.Accepted, 0.99),
          assignment(m(41), mixedR, MatchOutcome.Conflict, 0.51),
          assignment(m(42), mixedR, MatchOutcome.Conflict, 0.52),
          assignment(m(43), mixedR, MatchOutcome.Rejected, 0.20),
          assignment(m(44), mixedR, MatchOutcome.Unresolved, 0.60),
          assignment(m(45), rid("ok"), MatchOutcome.Accepted, 0.99)
        ).map(json(_)),
        names = None
      ),
      bounds(maxIds = maxIds)
    )

  test("a policy exclusion lists its outcomes, mentions, markers and provenance; it is no reject") {
    val (in, bd) = mixedInput(maxIds = 2)
    val b = ResearcherNameIndexBuilder.build(in, bd).fold(e => fail(e.toString), identity)
    assertEquals(b.candidates.map(_.researcherId), Vector(rid("ok")))
    assertEquals(b.rejects, Vector.empty, "a policy exclusion is not a reject")
    assertEquals(b.exclusions.size, 1)
    val e = b.exclusions.head
    assertEquals(e.schemaVersion, NameIndexExclusion.SchemaVersion)
    assertEquals((e.target, e.dataset), (ResearcherNameIndexBuilder.Target, "er-researchers"))
    assertEquals((e.researcherId, e.reason), (mixedR, RejectCode.NotAccepted))
    assertEquals(
      e.outcomes,
      Vector(
        ExcludedOutcomeCount("CONFLICT", 2),
        ExcludedOutcomeCount("REJECTED", 1),
        ExcludedOutcomeCount("UNRESOLVED", 1)
      )
    )
    assertEquals(e.mentionCount, 5L)
    // Bounded by maxIdsPerList (2) with the true count beside it; the ACCEPTED m40 is not listed.
    assertEquals(
      e.notAcceptedMentionIds,
      IdOrdering.canonicalSet(Vector(m(41), m(42), m(43), m(44))).take(2)
    )
    assertEquals(e.notAcceptedMentionCount, 4)
    assertEquals((e.erPolicyVersion, e.erRunId, e.sourceUri), (ErPolicy, ErRun, Uri))
    assertEquals(e.provenance.runId, ErRun)
    assertEquals(e.provenance.sources, Vector(Dblp))
    assertEquals(e.provenance.sourceRecordIds, Vector(mixedR))
    assertEquals(e.provenance.producerVersion, ResearcherNameIndex.Version)
    assertEquals(
      e.provenance.contentHash,
      Some(ContentHash.ofText(CoreJson.encode(mixedRecord).toOption.get))
    )
    // The markers stay exactly as before: one NOT_ACCEPTED marker per name key.
    assertEquals(
      b.markers.map(x => (x.nameKey, x.markerId, x.researcherId, x.reason)),
      Vector(
        (key("L. Novak"), mixedR, Some(mixedR), RejectCode.NotAccepted),
        (key("Lena Novak"), mixedR, Some(mixedR), RejectCode.NotAccepted)
      )
    )
    assertEquals(e.markerCount, 2)
    assertEquals(b.markers.size, b.exclusions.map(_.markerCount).sum, "markersBuilt = sum of keys")
    // Summary counts: researchers per outcome (one researcher under several) and decisions.
    assertEquals(
      NameIndexExclusion.researchersByOutcome(b.exclusions),
      Vector("CONFLICT" -> 1, "REJECTED" -> 1, "UNRESOLVED" -> 1)
    )
    assertEquals(
      NameIndexExclusion.assignmentsByOutcome(b.exclusions),
      Vector("CONFLICT" -> 2, "REJECTED" -> 1, "UNRESOLVED" -> 1)
    )
    // The loader writes the markers, passes the exclusions through and reports no reject.
    val store = new InMemoryDynamoStore
    val rep = new ResearcherNameIndexLoader(store, retrier()).load(in, bd)
      .fold(e => fail(e.toString), identity)
    assertEquals(rep.rejects, Vector.empty)
    assertEquals(rep.exclusions, b.exclusions)
    assertEquals((rep.candidatesCreated, rep.markersCreated), (1, 2))
    val l =
      index(store).candidatesByName(key("Lena Novak"), 5).fold(e => fail(e.toString), identity)
    assertEquals(l.candidates, Vector.empty)
    assertEquals(
      l.markers.map(x => (x.markerId, x.reason)),
      Vector(mixedR -> RejectCode.NotAccepted)
    )
  }

  test("integrity before policy: missing decisions are DECISIONS_INCOMPLETE even with a CONFLICT") {
    val (in, bd) = mixedInput()
    // m44 (UNRESOLVED) has no decision any more: 4 decisions for 5 mentions.
    val dropped = in.copy(assignments =
      source(
        "er-assignments",
        Vector(
          assignment(m(40), mixedR, MatchOutcome.Accepted, 0.99),
          assignment(m(41), mixedR, MatchOutcome.Conflict, 0.51),
          assignment(m(42), mixedR, MatchOutcome.Conflict, 0.52),
          assignment(m(43), mixedR, MatchOutcome.Rejected, 0.20),
          assignment(m(45), rid("ok"), MatchOutcome.Accepted, 0.99)
        ).map(json(_))
      )
    )
    val b = ResearcherNameIndexBuilder.build(dropped, bd).fold(e => fail(e.toString), identity)
    assertEquals(b.exclusions, Vector.empty, "an incomplete researcher is never a policy exclusion")
    assertEquals(
      b.rejects.map(x => (x.recordKey, x.codes)),
      Vector(mixedR -> Vector(RejectCode.DecisionsIncomplete))
    )
    assert(b.rejects.head.detail.contains("CONFLICT=2"), b.rejects.head.detail)
    assertEquals(b.markers.map(_.reason).distinct, Vector(RejectCode.DecisionsIncomplete))
  }

  test(
    "a candidate carries names, accepted source IDs, affiliations, min confidence, ER run and provenance"
  ) {
    val b =
      ResearcherNameIndexBuilder.build(input(), bounds()).fold(e => fail(e.toString), identity)
    val c0 = b.candidates.find(_.researcherId == r(0)).get
    assertEquals(c0.displayName, "Wei Zhang")
    assertEquals(c0.nameKeys, Vector("wei zhang")) // "Wei Zhang 0001": homonym suffix stripped
    assertEquals(c0.sourceIds, IdOrdering.canonicalSet(Vector(m(1), m(2))))
    assertEquals(c0.sourceIdCount, 2L)
    assertEqualsDouble(c0.confidence, 0.95, 0.0)
    assertEquals(
      c0.affiliations,
      Vector(ResearcherAffiliation(Mit, Some("Network Science Institute")))
    )
    assertEquals(c0.affiliationNamesRunId, Some(GraphRun))
    assertEquals((c0.erPolicyVersion, c0.erRunId, c0.sourceUri), (ErPolicy, ErRun, Uri))
    assertEquals(c0.provenance.runId, ErRun)
    assertEquals(c0.provenance.sourceRecordIds, Vector(r(0)))
    val source = researcher(
      r(0),
      "Wei Zhang",
      Vector("Wei Zhang", "Wei Zhang 0001"),
      Vector(Mit),
      Vector(m(1), m(2))
    )
    assertEquals(
      c0.provenance.contentHash,
      Some(ContentHash.ofText(CoreJson.encode(source).toOption.get))
    )
    val c1 = b.candidates.find(_.researcherId == r(1)).get
    assertEquals(c1.nameKeys, Vector("wei zhang", "zhang wei"))
    assertEquals(c1.affiliations, Vector(ResearcherAffiliation(Stanford, None)), "no invented name")
    val orcid = b.candidates.find(_.researcherId == OrcidResearcher).get
    assertEquals(orcid.orcid, Some(Orcid))
    assertEquals(orcid.nameKeys, Vector("a lima", "ana lima"))
  }

  test("without an institution-name source, affiliations keep their IDs and no names") {
    val b = ResearcherNameIndexBuilder.build(input(names = None), bounds())
      .fold(e => fail(e.toString), identity)
    val c0 = b.candidates.find(_.researcherId == r(0)).get
    assertEquals(c0.affiliations, Vector(ResearcherAffiliation(Mit, None)))
    assertEquals(c0.affiliationNamesRunId, None)
  }

  test("rows without provenance, or of another ER run or policy, are rejected, never defaulted") {
    // No name key ("---" has none), so this row cannot be marked and cannot collide on a name key
    // either: it is a reject, not a refusal. A *named* one refuses the load (tested below).
    val noProv: ujson.Value = ujson.Obj.from(
      json(researcher(r(0), "---", Vector.empty, Vector.empty, Vector(m(1), m(2))))
        .obj.toSeq.map { case (k, v) => k -> (if (k == "provenance") ujson.Null else v) }
    )
    val decisionNoProv: ujson.Value = ujson.Obj.from(
      json(assignment(m(3), r(1), MatchOutcome.Accepted, 0.99)).obj.toSeq.filter(_._1 !=
        "provenance")
    )
    val otherRun = json(researcher(
      r(1),
      "Wei Zhang",
      Vector.empty,
      Vector(Stanford),
      Vector(m(3)),
      run = OtherErRun
    ))
    val otherPolicy = json(researcher(
      OrcidResearcher,
      "Ana Lima",
      Vector.empty,
      Vector.empty,
      Vector(m(7)),
      policy = "er-v2"
    ))
    val b = ResearcherNameIndexBuilder
      .build(
        input(
          researchers = Vector(noProv, otherRun, otherPolicy, ujson.Str("not an object")),
          assignments = Vector(decisionNoProv) ++ assignmentRows.take(2)
        ),
        bounds()
      )
      .fold(e => fail(e.toString), identity)
    assertEquals(b.candidates, Vector.empty)
    val codes = b.rejects.flatMap(_.codes).toSet
    assert(codes.contains(RejectCode.MissingProvenance), b.rejects)
    // An absent provenance key is MISSING_PROVENANCE too, not merely a malformed row.
    assertEquals(
      b.rejects.filter(_.recordKey == m(3)).flatMap(_.codes),
      Vector(RejectCode.MissingProvenance),
      b.rejects
    )
    assert(codes.contains(RejectCode.RunMismatch))
    assert(codes.contains(RejectCode.PolicyMismatch))
    assert(codes.contains(RejectCode.MalformedRow) || codes.contains(RejectCode.ContractViolation))
    // The decisions of r0 now have no researcher record.
    assert(b.rejects.exists(r =>
      r.recordKey == m(1) && r.codes == Vector(RejectCode.MissingEndpoint)
    ))
  }

  test("bounds: lists are truncated with their true counts; too many input rows refuse the load") {
    val b = ResearcherNameIndexBuilder.build(input(), bounds(maxIds = 1))
      .fold(e => fail(e.toString), identity)
    val c0 = b.candidates.find(_.researcherId == r(0)).get
    assertEquals(c0.sourceIds, Vector(IdOrdering.canonicalSet(Vector(m(1), m(2))).head))
    assertEquals(c0.sourceIdCount, 2L)
    // r1 has two name keys and maxIdsPerList 1: not indexed, OVERSIZE.
    assert(!b.candidates.exists(_.researcherId == r(1)))
    assert(b.rejects.exists(x => x.recordKey == r(1) && x.codes == Vector(RejectCode.Oversize)))
    assert(
      ResearcherNameIndexBuilder.build(input(), bounds(maxRecords = 5))
        .left.exists(_.isInstanceOf[StorageError.LimitExceeded])
    )
    assert(NameIndexBounds.of(0, 10).isLeft)
    assert(NameIndexBounds.of(NameIndexBounds.HardMaxIdsPerList + 1, 10).isLeft)
  }

  test(
    "a name without a key, or whose key exceeds the key bound, is not indexed; its candidate is"
  ) {
    val long = "a" * (ResearcherNameIndex.MaxNameKeyBytes + 1)
    val rows = Vector(
      json(researcher(r(0), "Wei Zhang", Vector("—", long), Vector.empty, Vector(m(1), m(2))))
    )
    val store = new InMemoryDynamoStore
    val rep = new ResearcherNameIndexLoader(store, retrier())
      .load(input(researchers = rows, assignments = assignmentRows.take(2)), bounds())
      .fold(e => fail(e.toString), identity)
    assertEquals(rep.candidatesCreated, 1)
    assertEquals(rep.nameEntriesCreated, 1)
    assertEquals(rep.rejects.count(_.codes == Vector(RejectCode.NameKeyUnavailable)), 2)
    val idx = index(store)
    assertEquals(
      idx.candidatesByName("wei zhang", 5).map(_.candidates.map(_.researcherId)),
      Right(Vector(r(0)))
    )
    assert(idx.candidatesByName(long, 5).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(idx.candidateById(r(0)).map(_.map(_.nameKeys)), Right(Some(Vector("wei zhang"))))
  }

  // ---- reads ---------------------------------------------------------------------------------------

  test(
    "a shared name returns both researchers in researcher-ID order: no silent single resolution"
  ) {
    val (store, rep) = loaded()
    assertEquals((rep.candidatesCreated, rep.candidatesUnchanged), (3, 0))
    val idx = index(store)
    val both = idx.candidatesByName(key("Wei Zhang"), 5).fold(e => fail(e.toString), identity)
    assertEquals(both.candidates.map(_.researcherId), Vector(r(0), r(1)))
    assertEquals(both.markers, Vector.empty)
    assert(!both.possiblyMore && !both.contested && both.mayResolve)
    assert(IdOrdering.compare(r(0), r(1)) < 0)
    // Spellings meet on the same key; the dblp homonym suffix does not separate them.
    assertEquals(
      idx.candidatesByName(key("WEI  ZHANG 0002"), 5).map(_.candidates.map(_.researcherId)),
      Right(Vector(r(0), r(1)))
    )
    assertEquals(
      idx.candidatesByName(key("Zhang, Wei"), 5).map(_.candidates.map(_.researcherId)),
      Right(Vector(r(1)))
    )
    // limit 1 returns the first by ID: a full page means "possibly more".
    assertEquals(
      idx.candidatesByName("wei zhang", 1).map(_.candidates.map(_.researcherId)),
      Right(Vector(r(0)))
    )
    assertEquals(
      idx.candidatesByName(key("Ana Lima"), 5).map(_.candidates.map(_.orcid)),
      Right(Vector(Some(Orcid)))
    )
  }

  test(
    "non-ACCEPTED, incomplete and conflicting researchers are no candidates, but leave a marker"
  ) {
    val (store, _) = loaded()
    val idx = index(store)
    Vector(
      "Greta Lindqvist" -> (r(2), RejectCode.NotAccepted),
      "José O'Neil" -> (r(3), RejectCode.DecisionsIncomplete),
      "Kim Park" -> (r(5), RejectCode.ConflictingDuplicate)
    ).foreach { case (name, (rid, reason)) =>
      val l = idx.candidatesByName(key(name), 5).fold(e => fail(e.toString), identity)
      assertEquals(l.candidates, Vector.empty, name)
      assertEquals(
        l.markers.map(m => (m.markerId, m.researcherId, m.reason)),
        Vector((rid, Some(rid), reason)),
        name
      )
      assert(l.contested && !l.mayResolve, name)
    }
    assertEquals(idx.candidateById(r(2)), Right(None))
    assertEquals(idx.candidateById(r(3)), Right(None))
    assertEquals(idx.candidateById(r(5)), Right(None))
    assertEquals(idx.candidateById(r(0)).map(_.map(_.confidence)), Right(Some(0.95)))
  }

  test(
    "limit must be 1..50 and the key a name-key-v1 key; IDs are validated; nothing is sent otherwise"
  ) {
    val (store, _) = loaded()
    val idx = index(store)
    val before = store.callCount
    Vector(0, -1, ResearcherNameIndex.MaxCandidates + 1).foreach { l =>
      assert(
        idx.candidatesByName("wei zhang", l).left.exists(_.isInstanceOf[StorageError.Invalid]),
        l
      )
    }
    Vector("Wei Zhang", " wei zhang", "wei  zhang", "", "wei zhang 0001", "x' OR 1=1").foreach {
      k =>
        assert(idx.candidatesByName(k, 5).left.exists(_.isInstanceOf[StorageError.Invalid]), k)
    }
    assert(idx.candidateById("Wei Zhang").left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(store.callCount, before)
    assert(idx.candidatesByName("wei zhang", ResearcherNameIndex.MaxCandidates).isRight)
  }

  test("reads are scoped to one ER policy and run: another load of the same names never leaks in") {
    val (store, _) = loaded()
    val otherRows = Vector(json(researcher(
      R4v2,
      "Wei Zhang",
      Vector.empty,
      Vector.empty,
      Vector(m(20)),
      run = OtherErRun,
      policy = "er-v2"
    )))
    val otherDecisions = Vector(json(assignment(
      m(20),
      R4v2,
      MatchOutcome.Accepted,
      0.99,
      run = OtherErRun,
      policy = "er-v2"
    )))
    val rep = new ResearcherNameIndexLoader(store, retrier())
      .load(input(otherRows, otherDecisions, None, "er-v2", OtherErRun), bounds())
      .fold(e => fail(e.toString), identity)
    assertEquals(rep.candidatesCreated, 1)
    assertEquals(
      index(store).candidatesByName("wei zhang", 50).map(_.candidates.map(_.researcherId)),
      Right(Vector(r(0), r(1)))
    )
    assertEquals(
      index(store, "er-v2", OtherErRun).candidatesByName("wei zhang", 50)
        .map(_.candidates.map(_.researcherId)),
      Right(Vector(R4v2))
    )
    assertEquals(index(store).candidateById(R4v2), Right(None))
    assertEquals(index(store, "er-v2", OtherErRun).candidateById(r(0)), Right(None))
    // Same policy, another run: also invisible.
    assertEquals(
      index(store, ErPolicy, OtherErRun).candidatesByName("wei zhang", 50)
        .map(l => (l.candidates, l.markers)),
      Right((Vector.empty, Vector.empty))
    )
    assert(DynamoResearcherNameIndex(store, retrier(), "bad policy", ErRun).isLeft)
    assert(DynamoResearcherNameIndex(store, retrier(), ErPolicy, "run-x").isLeft)
  }

  test("reads are read-only and retried through throttling; a non-retryable error is returned") {
    val (store, _) = loaded()
    val idx = index(store)
    val writes = store.writeCount
    store.injectFailures(StorageError.Throttled("slow"), StorageError.Transient("503"))
    assertEquals(idx.candidatesByName("wei zhang", 5).map(_.candidates.size), Right(2))
    store.injectFailures(StorageError.Throttled("slow"))
    assert(idx.candidateById(r(0)).exists(_.isDefined))
    store.injectFailures(StorageError.AccessDenied("no"))
    assert(idx.candidatesByName(
      "wei zhang",
      5
    ).left.exists(_.isInstanceOf[StorageError.AccessDenied]))
    assertEquals(store.writeCount, writes)
  }

  // ---- idempotency and immutability ---------------------------------------------------------------

  test("a rerun of the same load writes nothing (all Unchanged)") {
    val (store, first) = loaded()
    assertEquals(
      (first.candidatesCreated, first.nameEntriesCreated, first.markersCreated),
      (3, 5, 3)
    )
    val writes = store.writeCount
    val second = new ResearcherNameIndexLoader(store, retrier()).load(input(), bounds())
      .fold(e => fail(e.toString), identity)
    assertEquals(
      (
        second.candidatesCreated,
        second.candidatesUnchanged,
        second.nameEntriesCreated,
        second.nameEntriesUnchanged,
        second.markersCreated,
        second.markersUnchanged
      ),
      (0, 3, 0, 5, 0, 3)
    )
    assertEquals(store.writeCount, writes)
    assertEquals(second.rejects, first.rejects)
  }

  test("a different record for an indexed researcher is EXISTING_CONFLICT; the stored one stays") {
    val (store, _) = loaded()
    val changed = researchersRows.updated(
      0,
      json(researcher(
        r(0),
        "Wei Zhang",
        Vector("Wei Zhang", "Zhang Wei"),
        Vector(Mit),
        Vector(m(1), m(2))
      ))
    )
    val rep =
      new ResearcherNameIndexLoader(store, retrier()).load(input(researchers = changed), bounds())
        .fold(e => fail(e.toString), identity)
    assert(rep.rejects.exists(x =>
      x.recordKey == r(0) && x.codes == Vector(RejectCode.ExistingConflict)
    ))
    assertEquals(rep.candidatesCreated, 0)
    val idx = index(store)
    assertEquals(idx.candidateById(r(0)).map(_.map(_.nameKeys)), Right(Some(Vector("wei zhang"))))
    // The new variant was never a candidate key of r0, but the refused record marks both of its
    // keys: neither name may now resolve silently.
    assertEquals(rep.markersCreated, 2)
    val zw = idx.candidatesByName("zhang wei", 5).fold(e => fail(e.toString), identity)
    assertEquals(zw.candidates.map(_.researcherId), Vector(r(1)))
    assertEquals(
      zw.markers.map(m => (m.markerId, m.reason)),
      Vector(r(0) -> RejectCode.ExistingConflict)
    )
    val wz = idx.candidatesByName("wei zhang", 5).fold(e => fail(e.toString), identity)
    assertEquals(wz.candidates.map(_.researcherId), Vector(r(0), r(1)))
    assertEquals(
      wz.markers.map(m => (m.markerId, m.reason)),
      Vector(r(0) -> RejectCode.ExistingConflict)
    )
    assert(!wz.mayResolve && !zw.mayResolve)
    // Rerunning the conflicting load changes nothing more.
    val writes = store.writeCount
    val again =
      new ResearcherNameIndexLoader(store, retrier()).load(input(researchers = changed), bounds())
        .fold(e => fail(e.toString), identity)
    assertEquals((again.markersCreated, again.markersUnchanged), (0, 5))
    assertEquals(store.writeCount, writes)
  }

  test("tampered or dangling index items are CORRUPT, never returned as candidates") {
    val (store, _) = loaded()
    val idx = index(store)
    // A name entry for a key the candidate does not list, with the right hash.
    val c0Item = store.items(LogicalTable.EntityLinkCache)
      .find(it => Item.str(it, "sourceId").contains(NameIndexKeys.candidatePk(r(0)))).get
    val hash = Item.str(c0Item, "contentHash").get
    val c0 = idx.candidateById(r(0)).toOption.flatten.get
    def put(it: Item.Item) =
      assert(store.putItem(
        LogicalTable.EntityLinkCache,
        it,
        WriteCondition.NotExists("sourceId")
      ).isRight)
    put(NameIndexKeys.nameItem("forged name", c0, hash))
    assert(idx.candidatesByName("forged name", 5).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    // A name entry written for another version of the candidate.
    put(NameIndexKeys.nameItem(
      "stale name",
      c0.copy(nameKeys = Vector("stale name")),
      ContentHash.ofText("x")
    ))
    assert(idx.candidatesByName("stale name", 5).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    // A name entry whose candidate was never written.
    put(NameIndexKeys.nameItem("ghost", c0.copy(researcherId = r(4)), hash))
    assert(idx.candidatesByName("ghost", 5).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    // A name entry under a key the candidate does list, written for another candidate version.
    val fresh = new InMemoryDynamoStore
    assert(fresh.putItem(
      LogicalTable.EntityLinkCache,
      c0Item,
      WriteCondition.NotExists("sourceId")
    ).isRight)
    assert(fresh.putItem(
      LogicalTable.EntityLinkCache,
      NameIndexKeys.nameItem("wei zhang", c0, ContentHash.ofText("older candidate")),
      WriteCondition.NotExists("sourceId")
    ).isRight)
    assert(index(fresh).candidatesByName(
      "wei zhang",
      5
    ).left.exists(_.isInstanceOf[StorageError.Corrupt]))
    // A candidate payload that does not match its hash.
    val json0 = Item.str(c0Item, NameIndexKeys.CandidateAttr).get
    val forged = c0Item ++ Map(
      "sourceId" -> S(NameIndexKeys.candidatePk(r(4))),
      NameIndexKeys.CandidateAttr -> S(json0.replace("Wei Zhang", "Wei Zhan"))
    )
    put(forged)
    assert(idx.candidateById(r(4)).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  // ---- contract: DynamoDB index and in-memory fake ------------------------------------------------

  test("the in-memory index and the DynamoDB index answer every lookup identically") {
    val b =
      ResearcherNameIndexBuilder.build(input(), bounds()).fold(e => fail(e.toString), identity)
    val (store, _) = loaded()
    val impls: Vector[ResearcherNameIndex] = Vector(
      index(store),
      InMemoryResearcherNameIndex(
        b.candidates,
        ErPolicy,
        ErRun,
        b.markers
      ).fold(e => fail(e.toString), identity)
    )
    val lookups = Vector(
      ("kim park", 5),
      ("jose o'neil", 1),
      (key("José O'Neil"), 1),
      ("wei zhang", 5),
      ("wei zhang", 1),
      ("zhang wei", 5),
      ("ana lima", 50),
      ("greta lindqvist", 5),
      ("nobody", 5),
      ("Wei Zhang", 5),
      ("wei zhang", 0),
      ("wei zhang", 51)
    )
    lookups.foreach { case (k, l) =>
      val results = impls.map(_.candidatesByName(k, l).left.map(_.code))
      assertEquals(results(0), results(1), s"$k $l")
    }
    (researchers.take(6) :+ OrcidResearcher :+ "bad").foreach { id =>
      val results = impls.map(_.candidateById(id).left.map(_.code))
      assertEquals(results(0), results(1), id)
    }
  }

  test(
    "the in-memory index refuses candidates of another run, invalid ones, or provenance-free ones"
  ) {
    val b =
      ResearcherNameIndexBuilder.build(input(), bounds()).fold(e => fail(e.toString), identity)
    val c = b.candidates.head
    assert(InMemoryResearcherNameIndex(b.candidates, ErPolicy, OtherErRun).isLeft)
    assert(InMemoryResearcherNameIndex(Vector(c, c), ErPolicy, ErRun).isLeft)
    val badProvRun = c.copy(provenance = c.provenance.copy(runId = OtherErRun))
    assert(InMemoryResearcherNameIndex(Vector(badProvRun), ErPolicy, ErRun).isLeft)
    val noProv = c.copy(provenance = null)
    assert(InMemoryResearcherNameIndex(Vector(noProv), ErPolicy, ErRun).isLeft)
    val noHash = c.copy(provenance = c.provenance.copy(contentHash = None))
    assert(CoreJson.encode(noHash).isLeft)
    val badConfidence = c.copy(confidence = 1.5)
    assert(CoreJson.encode(badConfidence).isLeft)
    val rawKey = c.copy(nameKeys = Vector("Wei Zhang"))
    assert(CoreJson.encode(rawKey).isLeft)
    assertEquals(
      CoreJson.decode[ResearcherNameCandidate](CoreJson.encode(c).toOption.get),
      Right(c)
    )
    // Markers are held to the same rules.
    val mk = b.markers.head
    assert(InMemoryResearcherNameIndex(Vector.empty, ErPolicy, ErRun, Vector(mk)).isRight)
    assert(InMemoryResearcherNameIndex(Vector.empty, ErPolicy, OtherErRun, Vector(mk)).isLeft)
    assert(InMemoryResearcherNameIndex(Vector.empty, ErPolicy, ErRun, Vector(mk, mk)).isLeft)
    val badReason = mk.copy(reason = "WHATEVER")
    assert(InMemoryResearcherNameIndex(Vector.empty, ErPolicy, ErRun, Vector(badReason)).isLeft)
    val noMarkerProv = mk.copy(provenance = null)
    assert(InMemoryResearcherNameIndex(Vector.empty, ErPolicy, ErRun, Vector(noMarkerProv)).isLeft)
  }

  // ---- markers: excluded homonyms are never invisible ----------------------------------------------

  private def rid(tag: String, policy: String = ErPolicy): String =
    s"sc-researcher:$policy:" + Hashing.sha256Hex(tag.getBytes("UTF-8"))

  /** Two "Wei Zhang"s; A (the larger ID) has one CONFLICT among ACCEPTED, B is all ACCEPTED. */
  private val (homonymA, homonymB): (String, String) = {
    val x = rid("homonym-x")
    val y = rid("homonym-y")
    if (IdOrdering.compare(x, y) > 0) (x, y) else (y, x)
  }

  private val homonymARecord: CanonicalResearcher =
    researcher(
      homonymA,
      "Wei Zhang",
      Vector("Wei Zhang"),
      Vector(Mit),
      Vector(m(30), m(31), m(32), m(33))
    )

  private def homonymInput(): NameIndexInput =
    input(
      researchers = Vector(
        json(homonymARecord),
        json(researcher(
          homonymB,
          "Wei Zhang",
          Vector("Wei Zhang"),
          Vector(Stanford),
          Vector(m(34))
        ))
      ),
      assignments = Vector(
        assignment(m(30), homonymA, MatchOutcome.Accepted, 0.99),
        assignment(m(31), homonymA, MatchOutcome.Accepted, 0.98),
        assignment(m(32), homonymA, MatchOutcome.Conflict, 0.51),
        assignment(m(33), homonymA, MatchOutcome.Accepted, 0.97),
        assignment(m(34), homonymB, MatchOutcome.Accepted, 0.99)
      ).map(json(_)),
      names = None
    )

  /** The DynamoDB index after loading `in`, and the in-memory index over the same build. */
  private def bothIndexes(
      in: NameIndexInput,
      bd: NameIndexBounds = bounds()
  ): (InMemoryDynamoStore, Vector[ResearcherNameIndex]) = {
    val b = ResearcherNameIndexBuilder.build(in, bd).fold(e => fail(e.toString), identity)
    val store = new InMemoryDynamoStore
    new ResearcherNameIndexLoader(
      store,
      retrier()
    ).load(in, bd).fold(e => fail(e.toString), identity)
    (
      store,
      Vector(
        index(store),
        InMemoryResearcherNameIndex(b.candidates, ErPolicy, ErRun, b.markers)
          .fold(e => fail(e.toString), identity)
      )
    )
  }

  test("mixed homonyms: one contested and one ACCEPTED 'Wei Zhang' return B plus a marker for A") {
    val (_, impls) = bothIndexes(homonymInput())
    impls.foreach { idx =>
      val l = idx.candidatesByName("wei zhang", 5).fold(e => fail(e.toString), identity)
      assertEquals(l.candidates.map(_.researcherId), Vector(homonymB))
      assertEquals(
        l.markers.map(m => (m.nameKey, m.markerId, m.researcherId, m.reason)),
        Vector(("wei zhang", homonymA, Some(homonymA), RejectCode.NotAccepted))
      )
      assert(l.contested, "a marker makes the name contested")
      assert(!l.mayResolve, "a contested name must not resolve to B")
      assert(!l.possiblyMore)
      assertEquals(idx.candidateById(homonymA), Right(None))
      assert(idx.candidateById(homonymB).exists(_.isDefined))
      // The marker: researcher, reason, ER run, policy, provenance; nothing resolvable.
      val mk = l.markers.head
      assertEquals((mk.erPolicyVersion, mk.erRunId, mk.sourceUri), (ErPolicy, ErRun, Uri))
      assertEquals(mk.provenance.runId, ErRun)
      assertEquals(mk.provenance.sourceRecordIds, Vector(homonymA))
      assertEquals(mk.provenance.sources, Vector(Dblp))
      assertEquals(mk.provenance.producerVersion, ResearcherNameIndex.Version)
      assertEquals(
        mk.provenance.contentHash,
        Some(ContentHash.ofText(CoreJson.encode(homonymARecord).toOption.get))
      )
      assertEquals(
        ujson.read(CoreJson.encode(mk).fold(e => fail(e.toString), identity)).obj.keySet.toSet,
        Set(
          "schemaVersion",
          "nameKey",
          "markerId",
          "researcherId",
          "reason",
          "erPolicyVersion",
          "erRunId",
          "sourceUri",
          "provenance"
        ),
        "no display name, source IDs, affiliations or confidence"
      )
    }
  }

  test("markers come first and count toward the limit and the 'possibly more' rule") {
    val (_, impls) = bothIndexes(homonymInput())
    assert(IdOrdering.compare(homonymA, homonymB) > 0, "A's ID sorts after B's")
    impls.foreach { idx =>
      def at(limit: Int) =
        idx.candidatesByName("wei zhang", limit).fold(e => fail(e.toString), identity)
      val one = at(1)
      assertEquals((one.markers.map(_.markerId), one.candidates), (Vector(homonymA), Vector.empty))
      assert(one.possiblyMore && !one.mayResolve, "the marker fills the page")
      val two = at(2)
      assertEquals(two.entryCount, 2)
      assertEquals(two.candidates.map(_.researcherId), Vector(homonymB))
      assert(two.possiblyMore, "a page filled by a marker and a candidate is full")
      val three = at(3)
      assertEquals(three.entryCount, 2)
      assert(!three.possiblyMore && three.contested && !three.mayResolve)
    }
    // Without any marker, an unfull page of one candidate may resolve.
    val (_, plain) = bothIndexes(input())
    plain.foreach { idx =>
      val l = idx.candidatesByName(key("Zhang, Wei"), 5).fold(e => fail(e.toString), identity)
      assert(l.mayResolve && !l.contested && !l.possiblyMore)
      assert(!idx.candidatesByName(key("Zhang, Wei"), 1).toOption.get.mayResolve, "full page")
    }
  }

  test("every exclusion reason that knows a name leaves a marker under each of its keys") {
    val dup = rid("dup")
    val over = rid("over")
    val run = rid("run")
    val pol = rid("pol", "er-v2")
    val prov = rid("prov")
    def obj(r: CanonicalResearcher)(f: ujson.Obj => Unit): ujson.Value = {
      val o = json(r).obj
      val v = ujson.Obj.from(o.toSeq)
      f(v)
      v
    }
    val rows: Vector[ujson.Value] = Vector(
      json(researcher(dup, "Dana Dup", Vector("Dana Dup"), Vector.empty, Vector(m(40)))),
      json(researcher(dup, "Dana Dup", Vector("D. Dup"), Vector.empty, Vector(m(40)))),
      json(researcher(
        over,
        "Olga Over",
        Vector("O. Over", "Olga O."),
        Vector.empty,
        Vector(m(41))
      )),
      json(researcher(
        run,
        "Rita Run",
        Vector.empty,
        Vector.empty,
        Vector(m(42)),
        run = OtherErRun
      )),
      json(researcher(
        pol,
        "Paul Pol",
        Vector.empty,
        Vector.empty,
        Vector(m(43)),
        policy = "er-v2"
      )),
      obj(researcher(prov, "Mia Prov", Vector.empty, Vector.empty, Vector(m(44)))) { v =>
        v("provenance") = ujson.Obj.from(v("provenance").obj.toSeq :+ ("runId" -> ujson.Str("bad")))
      },
      obj(researcher(rid("contract"), "Carl Contract", Vector.empty, Vector.empty, Vector(m(45)))) {
        v => v("researcherId") = ujson.Str("not-a-researcher-id")
      },
      obj(researcher(rid("mal"), "Mal Formed", Vector.empty, Vector.empty, Vector(m(46)))) { v =>
        v.obj.remove("mentionCount"); ()
      },
      ujson.Str("not an object")
    )
    val decisions = Vector(
      assignment(m(40), dup, MatchOutcome.Accepted, 0.99),
      assignment(m(41), over, MatchOutcome.Accepted, 0.99)
    ).map(json(_))
    val in = input(researchers = rows, assignments = decisions, names = None)
    val b =
      ResearcherNameIndexBuilder.build(in, bounds(maxIds = 2)).fold(e => fail(e.toString), identity)
    assertEquals(b.candidates, Vector.empty)
    def markersAt(name: String) =
      b.markers.filter(_.nameKey == key(name)).map(m =>
        (m.reason, m.researcherId, m.markerId.startsWith(ResearcherNameMarker.RowPrefix))
      )
    assertEquals(markersAt("Dana Dup"), Vector((RejectCode.ConflictingDuplicate, Some(dup), false)))
    assertEquals(markersAt("D. Dup"), Vector((RejectCode.ConflictingDuplicate, Some(dup), false)))
    Vector("Olga Over", "O. Over", "Olga O.").foreach { n =>
      assertEquals(markersAt(n), Vector((RejectCode.Oversize, Some(over), false)), n)
    }
    assertEquals(markersAt("Rita Run"), Vector((RejectCode.RunMismatch, Some(run), true)))
    assertEquals(markersAt("Paul Pol"), Vector((RejectCode.PolicyMismatch, Some(pol), true)))
    assertEquals(markersAt("Mia Prov"), Vector((RejectCode.MissingProvenance, Some(prov), true)))
    assertEquals(markersAt("Carl Contract"), Vector((RejectCode.ContractViolation, None, true)))
    assertEquals(markersAt("Mal Formed"), Vector((RejectCode.MalformedRow, Some(rid("mal")), true)))
    // A named row without readable source provenance refuses the build: see the N4 tests below.
    // An unreadable row has no name: no marker, but it stays counted.
    assert(b.rejects.exists(_.codes == Vector(RejectCode.MalformedRow)))
    assertEquals(b.markers.size, 2 + 3 + 5)
    // Row markers name the refused row by its hash.
    val runRow = b.markers.find(_.researcherId.contains(run)).get
    assertEquals(
      runRow.markerId,
      ResearcherNameMarker.rowMarkerId(ContentHash.ofText(ujson.write(rows(3))))
    )
    assertEquals(runRow.provenance.runId, ErRun)
    // Every marker is written and found by name.
    val store = new InMemoryDynamoStore
    val rep = new ResearcherNameIndexLoader(store, retrier()).load(in, bounds(maxIds = 2))
      .fold(e => fail(e.toString), identity)
    assertEquals((rep.markersCreated, rep.candidatesCreated), (b.markers.size, 0))
    b.markers.foreach { mk =>
      val l = index(store).candidatesByName(mk.nameKey, 50).fold(e => fail(e.toString), identity)
      assert(l.markers.contains(mk) && l.contested && !l.mayResolve, mk)
    }
  }

  test("a candidate the table refuses as OVERSIZE at write time is marked under each key") {
    val b =
      ResearcherNameIndexBuilder.build(input(), bounds()).fold(e => fail(e.toString), identity)
    val c1 = b.candidates.find(_.researcherId == r(1)).get
    val store = new InMemoryDynamoStore
    store.injectFailures(StorageError.LimitExceeded("item exceeds 400 KB"))
    val rep = new ResearcherNameIndexLoader(store, retrier())
      .write(NameIndexBuild(Vector(c1), Vector.empty, Vector.empty), "er-researchers")
      .fold(e => fail(e.toString), identity)
    assertEquals((rep.candidatesCreated, rep.nameEntriesCreated, rep.markersCreated), (0, 0, 2))
    assert(rep.rejects.exists(x => x.recordKey == r(1) && x.codes == Vector(RejectCode.Oversize)))
    c1.nameKeys.foreach { k =>
      val l = index(store).candidatesByName(k, 5).fold(e => fail(e.toString), identity)
      assertEquals(l.candidates, Vector.empty)
      assertEquals(l.markers.map(m => (m.markerId, m.reason)), Vector(r(1) -> RejectCode.Oversize))
    }
  }

  test("an excluded researcher with more keys than the marker bound refuses the whole load") {
    def tok(i: Int): String =
      Vector(i / 676, (i / 26) % 26, i % 26).map(d => ('a' + d).toChar).mkString.capitalize
    val names = (0 to NameIndexBounds.HardMaxMarkerKeys).map(i => s"Wei ${tok(i)}").toVector
    val rows = Vector(json(researcher(rid("many"), "Wei Many", names, Vector.empty, Vector(m(50)))))
    val ds = Vector(json(assignment(m(50), rid("many"), MatchOutcome.Conflict, 0.5)))
    val res = ResearcherNameIndexBuilder.build(input(rows, ds, None), bounds())
    assert(res.left.exists(_.isInstanceOf[StorageError.LimitExceeded]), res.map(_.markers.size))
    val store = new InMemoryDynamoStore
    assert(new ResearcherNameIndexLoader(
      store,
      retrier()
    ).load(input(rows, ds, None), bounds()).isLeft)
    assertEquals(store.writeCount, 0)
  }

  test("tampered, moved or foreign marker entries are CORRUPT, never dropped from a lookup") {
    val (store, _) = loaded()
    val greta = key("Greta Lindqvist")
    val item = store.items(LogicalTable.EntityLinkCache).find(it =>
      Item.str(it, NameIndexKeys.KindAttr).contains(NameIndexKeys.MarkerKind) &&
        Item.str(it, "sourceId").contains(NameIndexKeys.namePk(greta))
    ).get
    val json0 = Item.str(item, NameIndexKeys.MarkerAttr).get
    def rehashed(j: String): Item.Item =
      item ++ Map(NameIndexKeys.MarkerAttr -> S(j), "contentHash" -> S(ContentHash.ofText(j)))
    def lookupIn(nameKey: String, it: Item.Item) = {
      val s = new InMemoryDynamoStore
      assert(s.putItem(
        LogicalTable.EntityLinkCache,
        it,
        WriteCondition.NotExists("sourceId")
      ).isRight)
      index(s).candidatesByName(nameKey, 5)
    }
    def corrupt(nameKey: String, it: Item.Item, why: String): Unit =
      assert(lookupIn(nameKey, it).left.exists(_.isInstanceOf[StorageError.Corrupt]), why)
    // The untouched entry reads back as its marker.
    assertEquals(
      lookupIn(greta, item).map(_.markers.map(_.reason)),
      Right(Vector(RejectCode.NotAccepted))
    )
    corrupt(
      greta,
      item +
        (NameIndexKeys.MarkerAttr ->
          S(json0.replace(RejectCode.NotAccepted, RejectCode.DecisionsIncomplete))),
      "payload changed, hash not"
    )
    corrupt(greta, rehashed(json0.replace(RejectCode.NotAccepted, "WHATEVER")), "invalid marker")
    corrupt(
      greta,
      rehashed(json0.replace("\"nameKey\":\"" + greta + "\"", "\"nameKey\":\"kim park\"")),
      "listed under another key"
    )
    corrupt(
      "kim park",
      item + ("sourceId" -> S(NameIndexKeys.namePk("kim park"))),
      "moved to another name"
    )
    corrupt(
      greta,
      item + ("policyRun" -> S(NameIndexKeys.markerSk(ErPolicy, ErRun, r(5)))),
      "sort key names another marker"
    )
    corrupt(greta, item + (NameIndexKeys.KindAttr -> S(NameIndexKeys.NameEntryKind)), "item kind")
    corrupt(greta, rehashed(json0.replace(ErRun, OtherErRun)), "marker of another run")
    // A forged marker next to real candidates fails the whole lookup: candidates are never
    // returned without the markers of their name.
    val forged = item ++ Map(
      "sourceId" -> S(NameIndexKeys.namePk("wei zhang")),
      NameIndexKeys.MarkerAttr -> S(json0.replace(greta, "wei zhang"))
    )
    assert(store.putItem(
      LogicalTable.EntityLinkCache,
      forged,
      WriteCondition.NotExists("sourceId")
    ).isRight)
    assert(index(store).candidatesByName(
      "wei zhang",
      5
    ).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test("a changed marker for an existing key is EXISTING_CONFLICT; the stored marker stays") {
    val (store, _) = loaded()
    // r2 now has no CONFLICT decision but one mention without a decision: DECISIONS_INCOMPLETE.
    val changed =
      assignmentRows.filterNot(_ == json(assignment(m(5), r(2), MatchOutcome.Conflict, 0.40)))
    val rep =
      new ResearcherNameIndexLoader(store, retrier()).load(input(assignments = changed), bounds())
        .fold(e => fail(e.toString), identity)
    assert(
      rep.rejects.exists(x =>
        x.recordKey == r(2) && x.codes == Vector(RejectCode.ExistingConflict)
      ),
      rep.rejects
    )
    assertEquals((rep.markersCreated, rep.markersUnchanged), (0, 2))
    assertEquals(
      index(store).candidatesByName(key("Greta Lindqvist"), 5).map(_.markers.map(_.reason)),
      Right(Vector(RejectCode.NotAccepted))
    )
  }

  // ---- N4: a named exclusion that cannot be marked refuses the whole load -----------------------

  /** Delegates to `inner`, but refuses every marker put under one of `failKeys` with `error`. */
  private final class MarkerRefusingStore(
      val inner: InMemoryDynamoStore,
      failKeys: Set[String],
      error: StorageError
  ) extends DynamoStore {
    var refused = 0
    def putItem(
        table: LogicalTable,
        item: Item.Item,
        condition: WriteCondition
    ): Either[StorageError, Unit] =
      if (
        Item.str(item, NameIndexKeys.KindAttr).contains(NameIndexKeys.MarkerKind) &&
        failKeys.exists(k => Item.str(item, "sourceId").contains(NameIndexKeys.namePk(k)))
      ) { refused += 1; Left(error) }
      else inner.putItem(table, item, condition)
    def getItem(table: LogicalTable, key: Item.Item): Either[StorageError, Option[Item.Item]] =
      inner.getItem(table, key)
    def query(
        table: LogicalTable,
        index: Option[String],
        condition: KeyCondition,
        limit: Int,
        exclusiveStartKey: Option[Item.Item]
    ): Either[StorageError, QueryPage] =
      inner.query(table, index, condition, limit, exclusiveStartKey)
  }

  private def ofKind(store: InMemoryDynamoStore, kind: String): Vector[Item.Item] =
    store.items(LogicalTable.EntityLinkCache)
      .filter(it => Item.str(it, NameIndexKeys.KindAttr).contains(kind))

  private def nameEntriesUnder(store: InMemoryDynamoStore, k: String): Vector[Item.Item] =
    ofKind(store, NameIndexKeys.NameEntryKind)
      .filter(it => Item.str(it, "sourceId").contains(NameIndexKeys.namePk(k)))

  /** homonymInput, with A's researcher row replaced by `f` of its JSON. */
  private def homonymInputWithA(f: ujson.Obj => Unit): NameIndexInput = {
    val a = ujson.Obj.from(json(homonymARecord).obj.toSeq)
    f(a)
    val base = homonymInput()
    base.copy(researchers =
      source(
        "er-researchers",
        Vector(
          a,
          json(researcher(
            homonymB,
            "Wei Zhang",
            Vector("Wei Zhang"),
            Vector(Stanford),
            Vector(m(34))
          ))
        )
      )
    )
  }

  test(
    "N4 build time: a named row whose sources cannot be read refuses the load; nothing written"
  ) {
    val variants: Vector[(String, ujson.Obj => Unit)] = Vector(
      "provenance null" -> (v => v("provenance") = ujson.Null),
      "sources not a list" ->
        (v =>
          v("provenance") =
            ujson.Obj.from(v("provenance").obj.toSeq :+ ("sources" -> ujson.Str("x")))
        ),
      "sources empty" ->
        (v =>
          v("provenance") = ujson.Obj.from(v("provenance").obj.toSeq :+ ("sources" -> ujson.Arr()))
        ),
      "only a variant is named" -> { v =>
        v("displayName") = ujson.Num(42)
        v("provenance") = ujson.Null
      }
    )
    variants.foreach { case (why, f) =>
      val in = homonymInputWithA(f)
      val built = ResearcherNameIndexBuilder.build(in, bounds())
      assert(
        built.left.exists(_.isInstanceOf[StorageError.Invalid]),
        s"$why: ${built.map(_.candidates)}"
      )
      val msg = built.left.toOption.get.message
      assert(msg.startsWith(RejectCode.MarkerUnavailable), s"$why: $msg")
      assert(msg.contains(homonymA), s"$why: the refused record is named: $msg")
      assert(msg.contains("nothing was written"), msg)
      val store = new InMemoryDynamoStore
      val res = new ResearcherNameIndexLoader(store, retrier()).load(in, bounds())
      assert(res.left.exists(_.isInstanceOf[StorageError.Invalid]), why)
      assertEquals(store.writeCount, 0, why)
      assertEquals(ofKind(store, NameIndexKeys.NameEntryKind), Vector.empty, why)
      assertEquals(ofKind(store, NameIndexKeys.CandidateKind), Vector.empty, why)
      // B, the accepted homonym, is not resolvable at all: no silent unique "Wei Zhang".
      val l = index(store).candidatesByName("wei zhang", 5).fold(e => fail(e.toString), identity)
      assert(l.candidates.isEmpty && !l.mayResolve, why)
    }
    // The same row with readable sources is marked, and B is contested instead of unique.
    val (_, impls) = bothIndexes(homonymInput())
    impls.foreach(i => assert(i.candidatesByName("wei zhang", 5).exists(_.contested)))
  }

  test(
    "N4: an excluded row without any readable name is a reject only and does not block the load"
  ) {
    val variants: Vector[(String, ujson.Obj => Unit)] = Vector(
      "no string names, no provenance" -> { v =>
        v("displayName") = ujson.Num(42)
        v("nameVariants") = ujson.Arr()
        v("provenance") = ujson.Null
      },
      "names without a key, no provenance" -> { v =>
        v("displayName") = ujson.Str("---")
        v("nameVariants") = ujson.Arr(ujson.Str("..."))
        v("provenance") = ujson.Null
      }
    )
    variants.foreach { case (why, f) =>
      val in = homonymInputWithA(f)
      val store = new InMemoryDynamoStore
      val rep = new ResearcherNameIndexLoader(store, retrier()).load(in, bounds())
        .fold(e => fail(s"$why: ${e.toString}"), identity)
      assert(rep.rejects.exists(_.recordKey == homonymA), s"$why: counted: ${rep.rejects}")
      assert(!rep.rejects.exists(_.codes.contains(RejectCode.MarkerUnavailable)), why)
      assertEquals((rep.candidatesCreated, rep.nameEntriesCreated, rep.markersCreated), (1, 1, 0))
      val l = index(store).candidatesByName("wei zhang", 5).fold(e => fail(e.toString), identity)
      assertEquals(l.candidates.map(_.researcherId), Vector(homonymB), why)
    }
  }

  test("N4 write time: a build marker write that does not succeed refuses the load (step 1)") {
    val errors = Vector(
      StorageError.Invalid("bad marker item"),
      StorageError.LimitExceeded("item too large"),
      StorageError.AccessDenied("denied"),
      StorageError.Throttled("slow down"),
      StorageError.Transient("reset")
    )
    errors.foreach { err =>
      val inner = new InMemoryDynamoStore
      val store = new MarkerRefusingStore(inner, Set("wei zhang"), err)
      val res = new ResearcherNameIndexLoader(store, retrier()).load(homonymInput(), bounds())
      assert(res.left.exists(_.getClass == err.getClass), s"$err -> $res")
      val msg = res.left.toOption.get.message
      assert(msg.contains(RejectCode.MarkerUnavailable), msg)
      assert(msg.contains(s"marker $homonymA under 'wei zhang'"), msg)
      assert(
        msg.contains("0 marker(s), 0 candidate(s) and 0 name entries created"),
        s"exactly what was written: $msg"
      )
      assert(msg.contains("no name entry of this load was written under 'wei zhang'"), msg)
      assert(store.refused >= 1)
      assertEquals(inner.writeCount, 0, s"$err: nothing written")
      assertEquals(nameEntriesUnder(inner, "wei zhang"), Vector.empty)
      val l = index(inner).candidatesByName("wei zhang", 5).fold(e => fail(e.toString), identity)
      assert(l.candidates.isEmpty && !l.mayResolve, err)
    }
  }

  test(
    "N4 write time: a refused candidate's marker that fails refuses before any name entry (step 3)"
  ) {
    val b =
      ResearcherNameIndexBuilder.build(input(), bounds()).fold(e => fail(e.toString), identity)
    val c1 = b.candidates.find(_.researcherId == r(1)).get
    assertEquals(c1.nameKeys, Vector("wei zhang", "zhang wei"))
    val inner = new InMemoryDynamoStore
    // Another candidate is stored for r1, so r1 is refused as EXISTING_CONFLICT and must be marked.
    val other =
      NameIndexKeys.candidateItem(c1.copy(confidence = 0.5)).fold(e => fail(e.toString), identity)
    assert(inner.putItem(
      LogicalTable.EntityLinkCache,
      other,
      WriteCondition.NotExists("sourceId")
    ).isRight)
    val before = inner.writeCount
    val store = new MarkerRefusingStore(inner, Set("zhang wei"), StorageError.Invalid("refused"))
    val res = new ResearcherNameIndexLoader(store, retrier()).load(input(), bounds())
    assert(res.left.exists(_.isInstanceOf[StorageError.Invalid]), res)
    val msg = res.left.toOption.get.message
    assert(msg.contains(s"${RejectCode.ExistingConflict} marker ${r(1)} under 'zhang wei'"), msg)
    // 3 build markers + r1's marker under "wei zhang"; r0 and Ana Lima; no name entry.
    assert(msg.contains("4 marker(s), 2 candidate(s) and 0 name entries created"), msg)
    assert(msg.contains("no name entry of this load was written under 'zhang wei'"), msg)
    assertEquals(inner.writeCount - before, 4 + 2, "exactly what the message reports")
    assertEquals(ofKind(inner, NameIndexKeys.NameEntryKind), Vector.empty)
    assertEquals(ofKind(inner, NameIndexKeys.MarkerKind).size, 4)
    Vector("wei zhang", "zhang wei").foreach { k =>
      val l = index(inner).candidatesByName(k, 5).fold(e => fail(e.toString), identity)
      assert(l.candidates.isEmpty && !l.mayResolve, k)
    }
  }

  test(
    "N4 write time: a conflicting name entry's marker that fails leaves no name entry (step 4)"
  ) {
    val b =
      ResearcherNameIndexBuilder.build(input(), bounds()).fold(e => fail(e.toString), identity)
    val c1 = b.candidates.find(_.researcherId == r(1)).get
    def withConflict(): InMemoryDynamoStore = {
      val s = new InMemoryDynamoStore
      // A different name entry is stored for (wei zhang, r1); r0's entry under the same key sorts
      // first, so a writer that wrote entries before marking the conflict would expose r0.
      val stale = NameIndexKeys.nameItem("wei zhang", c1, ContentHash.ofText("stale"))
      assert(s.putItem(
        LogicalTable.EntityLinkCache,
        stale,
        WriteCondition.NotExists("sourceId")
      ).isRight)
      s
    }
    val inner = withConflict()
    val stored = ofKind(inner, NameIndexKeys.NameEntryKind)
    val before = inner.writeCount
    val store = new MarkerRefusingStore(inner, Set("wei zhang"), StorageError.Invalid("refused"))
    val res = new ResearcherNameIndexLoader(store, retrier()).load(input(), bounds())
    assert(res.left.exists(_.isInstanceOf[StorageError.Invalid]), res)
    val msg = res.left.toOption.get.message
    assert(msg.contains(s"${RejectCode.ExistingConflict} marker ${r(1)} under 'wei zhang'"), msg)
    assert(msg.contains("3 marker(s), 3 candidate(s) and 0 name entries created"), msg)
    assert(msg.contains("no name entry of this load was written under 'wei zhang'"), msg)
    assertEquals(inner.writeCount - before, 3 + 3, "exactly what the message reports")
    assertEquals(nameEntriesUnder(inner, "wei zhang"), stored, "only the pre-existing entry")
    assertEquals(ofKind(inner, NameIndexKeys.NameEntryKind), stored, "no name entry of this load")
    // Without the refusal the conflict is marked and every other entry is written.
    val ok = withConflict()
    val rep = new ResearcherNameIndexLoader(ok, retrier()).load(input(), bounds())
      .fold(e => fail(e.toString), identity)
    assert(rep.rejects.exists(x =>
      x.recordKey == r(1) && x.codes == Vector(RejectCode.ExistingConflict)
    ))
    assertEquals((rep.markersCreated, rep.nameEntriesCreated), (4, 4))
    assert(ofKind(ok, NameIndexKeys.MarkerKind).exists(it =>
      Item.str(it, "sourceId").contains(NameIndexKeys.namePk("wei zhang")) &&
        Item.str(it, "policyRun").contains(NameIndexKeys.markerSk(ErPolicy, ErRun, r(1)))
    ))
  }
}
