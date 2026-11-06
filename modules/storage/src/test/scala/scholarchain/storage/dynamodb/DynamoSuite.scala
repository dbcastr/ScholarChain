package scholarchain.storage.dynamodb

import scholarchain.core.ids.{ContentHash, EvidenceBundleId, EvidenceId}
import scholarchain.core.model.{
  AnswerClaim,
  AnswerProvenance,
  AnswerResponse,
  EvidenceBundle,
  EvidenceItem,
  EvidenceType,
  MatchDecision,
  MatchEntityKind,
  MatchOutcome,
  QueryOperation,
  QueryPlan,
  RunManifest,
  SourceSnapshot,
  SourceType,
  VerificationStatus
}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.StorageFixtures.FakeClock
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.AttrValue.S

class DynamoSuite extends munit.FunSuite {
  import StorageFixtures.*

  // ---- table designs -------------------------------------------------------------------------

  test(
    "every table names explicit keys, and every access pattern is served by the table key or a declared GSI"
  ) {
    assertEquals(TableDesigns.all.map(_.table), LogicalTable.values)
    TableDesigns.all.foreach { d =>
      assert(d.keys.partitionKey.nonEmpty)
      assert(d.accessPatterns.nonEmpty, d.table.name)
      d.accessPatterns.foreach { p =>
        p.op match {
          case AccessOp.GetItem => ()
          case AccessOp.Query(index, usesPrefix) =>
            val ks = d.keyFor(index)
            assert(ks.isDefined, s"${d.table.name} ${p.id}: index $index not declared")
            if (usesPrefix)
              assert(ks.get.sortKey.isDefined, s"${p.id} needs a sort key for begins_with")
        }
      }
      d.gsis.foreach { g =>
        assert(
          d.accessPatterns.exists(_.op == AccessOp.Query(Some(g.name), true)) ||
            d.accessPatterns.exists(_.op == AccessOp.Query(Some(g.name), false)),
          s"GSI ${g.name} is unused"
        )
      }
      assert(d.gsis.size <= 20)
    }
  }

  test("TTL is set only where data is disposable, and audit tables are immutable") {
    assertEquals(
      TableDesigns.all.filter(_.ttlAttribute.isDefined).map(_.table),
      Vector(LogicalTable.QuerySession, LogicalTable.QueryJob, LogicalTable.Idempotency)
    )
    TableDesigns.all.filter(_.ttlAttribute.isDefined).foreach(d =>
      assert(d.ttlJustification.isDefined, d.table.name)
    )
    // The disposable service tables are mutable only for their one record kind.
    assertEquals(TableDesigns.QueryJob.mutableItems, Vector("JOB"))
    assertEquals(TableDesigns.Idempotency.mutableItems, Vector("IDEMPOTENCY"))
    assertEquals(LogicalTable.values, LogicalTable.pipelineTables ++ LogicalTable.serviceTables)
    Vector(
      TableDesigns.EvidenceBundle,
      TableDesigns.ArtifactRegistry,
      TableDesigns.EntityLinkCache,
      TableDesigns.ResearcherMetricCache
    )
      .foreach(d => assert(d.immutable && d.ttlAttribute.isEmpty, d.table.name))
    assertEquals(TableDesigns.RunLedger.mutableItems, Vector("HEAD", "EMB#BUDGET"))
  }

  // ---- conditional-write semantics ------------------------------------------------------------

  private def artifact(hash: String) = ArtifactRecord(
    "graph/test",
    "v1",
    GraphRun,
    "s3://graph-bucket/x",
    hash,
    "graph-node-v1",
    "test"
  )

  test(
    "put-if-absent: first write Created, identical rewrite Unchanged, different content Conflict and original kept"
  ) {
    val store = new InMemoryDynamoStore
    val repo = new ArtifactRegistryRepository(store, retrier())
    val h1 = ContentHash.ofText("one")
    assertEquals(repo.put(artifact(h1)), Right(WriteOutcome.Created))
    assertEquals(repo.put(artifact(h1)), Right(WriteOutcome.Unchanged))
    assert(repo.put(
      artifact(ContentHash.ofText("two"))
    ).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(repo.versions("graph/test", 10).map(_.map(_.contentHash)), Right(Vector(h1)))
    assertEquals(store.writeCount, 1)
  }

  /** Applies the first put, then reports a transient error as if the response were lost. */
  private final class LostResponseStore(inner: InMemoryDynamoStore) extends DynamoStore {
    var lost = 0
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition): Either[StorageError, Unit] =
      inner.putItem(t, item, c).flatMap { _ =>
        if (lost == 0) { lost += 1; Left(StorageError.Transient("connection reset after write")) }
        else Right(())
      }
    def getItem(t: LogicalTable, key: Item.Item): Either[StorageError, Option[Item.Item]] =
      inner.getItem(t, key)
    def query(
        t: LogicalTable,
        i: Option[String],
        c: KeyCondition,
        l: Int,
        s: Option[Item.Item]
    ): Either[StorageError, QueryPage] =
      inner.query(t, i, c, l, s)
  }

  test("throttling is retried until the conditional write succeeds") {
    val store = new InMemoryDynamoStore
    val repo = new ArtifactRegistryRepository(store, retrier())
    store.injectFailures(StorageError.Throttled("1"), StorageError.Transient("2"))
    assertEquals(repo.put(artifact(ContentHash.ofText("one"))), Right(WriteOutcome.Created))
    assertEquals(store.callCount, 3)
  }

  test(
    "a write whose response is lost is reconciled by the retry to Unchanged: one item, no duplicate, no error"
  ) {
    val inner = new InMemoryDynamoStore
    val lossy = new LostResponseStore(inner)
    val repo = new ArtifactRegistryRepository(lossy, retrier())
    assertEquals(repo.put(artifact(ContentHash.ofText("one"))), Right(WriteOutcome.Unchanged))
    assertEquals(lossy.lost, 1)
    assertEquals(inner.itemCount(LogicalTable.ArtifactRegistry), 1)
    assertEquals(inner.writeCount, 1)
  }

  test("the write policy refuses replacement on immutable tables and on non-HEAD ledger items") {
    val store = new InMemoryDynamoStore
    val item = Map("artifactName" -> S("a"), "version" -> S("v"), "contentHash" -> S("x"))
    assert(store.putItem(
      LogicalTable.ArtifactRegistry,
      item,
      WriteCondition.VersionEquals("version", 1)
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    val event =
      Map("runId" -> S(GraphRun), "recordKey" -> S("EVENT#0000000001"), "version" -> AttrValue.n(1))
    assert(store.putItem(
      LogicalTable.RunLedger,
      event,
      WriteCondition.VersionEquals("version", 1)
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(store.putItem(
      LogicalTable.RunLedger,
      event,
      WriteCondition.NotExists("recordKey")
    ).isLeft)
  }

  test("item size, key length, and key presence limits are enforced") {
    val store = new InMemoryDynamoStore
    val big = Map("artifactName" -> S("a"), "version" -> S("v"), "blob" -> S("x" * (400 * 1024)))
    assert(store.putItem(
      LogicalTable.ArtifactRegistry,
      big,
      WriteCondition.NotExists("artifactName")
    ).left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    val longSk = Map("artifactName" -> S("a"), "version" -> S("v" * 1025))
    assert(store.putItem(
      LogicalTable.ArtifactRegistry,
      longSk,
      WriteCondition.NotExists("artifactName")
    ).left.exists(_.isInstanceOf[StorageError.LimitExceeded]))
    val noSk = Map("artifactName" -> S("a"))
    assert(store.putItem(
      LogicalTable.ArtifactRegistry,
      noSk,
      WriteCondition.NotExists("artifactName")
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(Item.sizeOf(Map("ab" -> S("cde"))) == 5L)
  }

  test("condition expressions use placeholders only") {
    val c = WriteCondition.NotExists("runId")
    assertEquals(c.expression, "attribute_not_exists(#pk)")
    assertEquals(c.names, Map("#pk" -> "runId"))
    val v = WriteCondition.VersionEquals("version", 3)
    assertEquals(v.expression, "#v = :expected")
    assertEquals(v.values, Map(":expected" -> AttrValue.N("3")))
  }

  // ---- RunLedger --------------------------------------------------------------------------------

  private val manifest: RunManifest = RunManifest
    .create(
      "spark-graph-analytics",
      "b" * 40,
      ContentHash.ofText("cfg"),
      Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")),
      Vector.empty,
      Map.empty,
      1
    )
    .toOption
    .get

  test("run manifests are recorded once and read back verified; stage index lists them") {
    val store = new InMemoryDynamoStore
    val ledger = new RunLedgerRepository(store, retrier())
    assertEquals(
      ledger.recordManifest(manifest, "s3://graph-bucket/m.json"),
      Right(WriteOutcome.Created)
    )
    assertEquals(
      ledger.recordManifest(manifest, "s3://graph-bucket/m.json"),
      Right(WriteOutcome.Unchanged)
    )
    assert(ledger.recordManifest(
      manifest,
      "s3://graph-bucket/other.json"
    ).isRight) // same manifest JSON, same hash
    assertEquals(ledger.getManifest(manifest.runId), Right(Some(manifest)))
    val page = store.query(
      LogicalTable.RunLedger,
      Some("byStage"),
      KeyCondition("pipelineStage", S("spark-graph-analytics"), None, None),
      10,
      None
    )
    assertEquals(page.map(_.items.flatMap(Item.str(_, "runId"))), Right(Vector(manifest.runId)))
  }

  test(
    "status head moves only along allowed transitions and only from the version read (optimistic concurrency)"
  ) {
    val store = new InMemoryDynamoStore
    val ledger = new RunLedgerRepository(store, retrier())
    val h1 = ledger.createHead(GraphRun, RunStatus.Pending).toOption.get
    assert(ledger.createHead(
      GraphRun,
      RunStatus.Pending
    ).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    val h2 = ledger.transition(h1, RunStatus.Running).toOption.get
    // A second writer still holding version 1 loses.
    assert(ledger.transition(
      h1,
      RunStatus.Running
    ).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    assert(ledger.transition(
      h2,
      RunStatus.Pending
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    val h3 = ledger.transition(h2, RunStatus.Succeeded).toOption.get
    assertEquals(ledger.head(GraphRun), Right(Some(h3)))
    assertEquals(h3.version, 3L)
  }

  test("events are append-only and idempotent per sequence number") {
    val store = new InMemoryDynamoStore
    val ledger = new RunLedgerRepository(store, retrier())
    assertEquals(
      ledger.appendEvent(GraphRun, 1, "LOAD_STARTED", "neptune"),
      Right(WriteOutcome.Created)
    )
    assertEquals(
      ledger.appendEvent(GraphRun, 1, "LOAD_STARTED", "neptune"),
      Right(WriteOutcome.Unchanged)
    )
    assert(ledger.appendEvent(
      GraphRun,
      1,
      "LOAD_FAILED",
      "neptune"
    ).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(ledger.appendEvent(GraphRun, 2, "LOAD_DONE", "ok"), Right(WriteOutcome.Created))
    assertEquals(ledger.events(GraphRun, 10).map(_.map(_._1)), Right(Vector(1L, 2L)))
  }

  test("load claims are granted once; later claimants see the claim and its submission") {
    val store = new InMemoryDynamoStore
    val ledger = new RunLedgerRepository(store, retrier())
    val plan = "c" * 64
    assertEquals(
      ledger.claimLoad(GraphRun, "neptune-vertices", plan, "s3://b/p/"),
      Right(LoadClaim.Claimed)
    )
    assertEquals(
      ledger.claimLoad(GraphRun, "neptune-vertices", plan, "s3://b/p/"),
      Right(LoadClaim.AlreadyClaimed("s3://b/p/"))
    )
    assertEquals(ledger.submission(GraphRun, "neptune-vertices", plan), Right(None))
    assertEquals(
      ledger.recordSubmission(GraphRun, "neptune-vertices", plan, "load-1"),
      Right(WriteOutcome.Created)
    )
    assertEquals(ledger.submission(GraphRun, "neptune-vertices", plan), Right(Some("load-1")))
  }

  // ---- EntityLinkCache ----------------------------------------------------------------------------

  private def decision(source: String, outcome: MatchOutcome) = MatchDecision(
    MatchDecision.SchemaVersion,
    MatchEntityKind.Researcher,
    source,
    r(0),
    Map("nameSimilarity" -> 0.97),
    Vector("exact-name"),
    outcome,
    0.97,
    Vector("NAME_MATCH"),
    "er-v1",
    None,
    None,
    "2026-10-20T00:00:00Z",
    GraphRun,
    prov("er.match", "er-v1", Vector(source))
  )

  test(
    "entity links: point lookup by mention, and the sparse byTarget index lists only ACCEPTED mentions"
  ) {
    val store = new InMemoryDynamoStore
    val repo = new EntityLinkCacheRepository(store, retrier())
    val accepted = decision(mention(1, 1), MatchOutcome.Accepted)
    val rejected = decision(mention(2, 1), MatchOutcome.Rejected)
    assertEquals(repo.put(accepted), Right(WriteOutcome.Created))
    assertEquals(repo.put(rejected), Right(WriteOutcome.Created))
    assertEquals(repo.put(accepted), Right(WriteOutcome.Unchanged))
    assertEquals(repo.get(mention(1, 1), "er-v1", GraphRun), Right(Some(accepted)))
    assertEquals(repo.acceptedMentions(r(0), "er-v1", GraphRun, 10), Right(Vector(mention(1, 1))))
    assert(repo.put(accepted.copy(provenance =
      null
    )).left.exists(_.isInstanceOf[StorageError.Invalid]))
  }

  // ---- QuerySession -------------------------------------------------------------------------------

  private val queryId = "qry-test-1"
  private val plan = QueryPlan(
    QueryPlan.SchemaVersion,
    queryId,
    "planner-v1",
    ContentHash.ofText("who?"),
    None,
    None,
    Vector(QueryOperation.DirectCoauthors),
    Some(Window),
    Vector.empty,
    Vector(r(0)),
    Vector.empty,
    Vector.empty,
    Vector.empty,
    None,
    10,
    5,
    2
  )

  test(
    "query sessions: plan written once with TTL; expired items are not returned even before TTL deletion"
  ) {
    val store = new InMemoryDynamoStore
    val clock = new FakeClock(1000000L)
    val repo = new QuerySessionRepository(store, retrier(), clock, 3600L)
    assertEquals(repo.putPlan(plan), Right(WriteOutcome.Created))
    assertEquals(repo.putPlan(plan), Right(WriteOutcome.Unchanged))
    assertEquals(repo.getPlan(queryId), Right(Some(plan)))
    val item = store.items(LogicalTable.QuerySession).head
    assertEquals(Item.long(item, "expiresAt"), Some(1000L + 3600L))
    clock.now += 3601L * 1000L
    assertEquals(repo.getPlan(queryId), Right(None))
    intercept[IllegalArgumentException](new QuerySessionRepository(store, retrier(), clock, 10L))
  }

  // ---- EvidenceBundle -----------------------------------------------------------------------------

  private def evidenceBundle: EvidenceBundle = {
    val edgeEv = EvidenceItem(
      EvidenceItem.SchemaVersion,
      EvidenceId.of(EvidenceType.CoauthorEdge, e01.edgeId, GraphRun).toOption.get,
      EvidenceType.CoauthorEdge,
      e01.edgeId,
      Vector(r(0), r(1)),
      None,
      "s3://graph-bucket/x",
      None,
      None,
      Some(Window),
      None,
      None,
      prov("spark.coauthor-graph", Policy, Vector(e01.edgeId))
    )
    val s = summary(r(0), "researcher-profile", "Profile text.", Vector(r(0)), Some(Window))
    val textEv = EvidenceItem(
      EvidenceItem.SchemaVersion,
      EvidenceId.of(EvidenceType.TextChunk, s.chunkId, GraphRun).toOption.get,
      EvidenceType.TextChunk,
      s.chunkId,
      Vector(r(0)),
      None,
      "s3://rag-bucket/y",
      Some(s.chunkId),
      None,
      Some(Window),
      Some(0.1),
      Some(s.text),
      s.provenance
    )
    val ids = Vector(edgeEv.evidenceId, textEv.evidenceId)
    EvidenceBundle(
      EvidenceBundle.SchemaVersion,
      EvidenceBundleId.of(queryId, ids).toOption.get,
      queryId,
      GraphRun,
      "bundle-builder-v1",
      Vector(r(0)),
      Vector(edgeEv),
      Vector(textEv)
    )
  }

  test(
    "evidence bundles: items then header, read back exactly, found by query, never overwritten"
  ) {
    val store = new InMemoryDynamoStore
    val repo = new EvidenceBundleRepository(store, retrier())
    val b = evidenceBundle
    assertEquals(repo.put(b), Right(WriteOutcome.Created))
    assertEquals(store.itemCount(LogicalTable.EvidenceBundle), 3)
    assertEquals(repo.put(b), Right(WriteOutcome.Unchanged))
    assertEquals(repo.get(b.bundleId), Right(Some(b)))
    assertEquals(repo.bundlesForQuery(queryId, 5), Right(Vector(b.bundleId)))
    val tampered = b.copy(builderVersion = "bundle-builder-v2")
    assert(repo.put(tampered).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(repo.get(b.bundleId), Right(Some(b)))
  }

  test("an invalid bundle (misplaced evidence) is refused before any write") {
    val store = new InMemoryDynamoStore
    val repo = new EvidenceBundleRepository(store, retrier())
    val b = evidenceBundle
    val misplaced = b.copy(graphEvidence = b.semanticContext, semanticContext = b.graphEvidence)
    assert(repo.put(misplaced).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(store.writeCount, 0)
  }

  test("answers are stored once per query") {
    val store = new InMemoryDynamoStore
    val repo = new QuerySessionRepository(store, retrier(), new FakeClock(0L), 86400L)
    val b = evidenceBundle
    val answer = AnswerResponse(
      AnswerResponse.SchemaVersion,
      queryId,
      false,
      "r0 and r1 coauthored two works.",
      Vector(AnswerClaim(
        "claim-1",
        "They coauthored two works.",
        Vector(b.graphEvidence.head.evidenceId),
        VerificationStatus.Verified,
        None
      )),
      b.bundleId,
      b.evidenceIds,
      AnswerProvenance(
        GraphRun,
        "planner-v1",
        Vector("synthesis-v1"),
        Vector("model-x"),
        ContentHash.ofText("a")
      )
    )
    assertEquals(repo.putAnswer(answer), Right(WriteOutcome.Created))
    assertEquals(repo.getAnswer(queryId), Right(Some(answer)))
    assert(repo.putAnswer(answer.copy(summary =
      "different"
    )).left.exists(_.isInstanceOf[StorageError.Conflict]))
  }

  test("query pages respect Limit and resume from the last evaluated key") {
    val store = new InMemoryDynamoStore
    val ledger = new RunLedgerRepository(store, retrier())
    (1 to 5).foreach(i => ledger.appendEvent(GraphRun, i.toLong, "E", s"$i"))
    val cond = KeyCondition("runId", S(GraphRun), Some("recordKey"), Some("EVENT#"))
    val p1 = store.query(LogicalTable.RunLedger, None, cond, 2, None).toOption.get
    val p2 = store.query(LogicalTable.RunLedger, None, cond, 2, p1.lastEvaluatedKey).toOption.get
    val p3 = store.query(LogicalTable.RunLedger, None, cond, 2, p2.lastEvaluatedKey).toOption.get
    assertEquals(
      (p1.items ++ p2.items ++ p3.items).flatMap(Item.str(_, "recordKey")),
      (1 to 5).map(i => f"EVENT#$i%010d").toVector
    )
    assertEquals(p3.lastEvaluatedKey, None)
  }

  // ---- RunLedger HEAD: lost responses (finding F3) ------------------------------------------------

  /** Applies a put, then reports TRANSIENT as if its response were lost, while `lose` is set. */
  private final class LosingStore(inner: InMemoryDynamoStore) extends DynamoStore {
    var lose = false
    var lost = 0
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition): Either[StorageError, Unit] =
      inner.putItem(t, item, c).flatMap { _ =>
        if (lose) { lose = false; lost += 1; Left(StorageError.Transient("response lost")) }
        else Right(())
      }
    def getItem(t: LogicalTable, key: Item.Item): Either[StorageError, Option[Item.Item]] =
      inner.getItem(t, key)
    def query(
        t: LogicalTable,
        i: Option[String],
        c: KeyCondition,
        l: Int,
        s: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, i, c, l, s)
  }

  private def tokens(prefix: String): () => String = {
    var n = 0
    () => { n += 1; s"$prefix-$n" }
  }

  test(
    "HEAD writes whose response was lost are recognized as the caller's own by the writer token"
  ) {
    val inner = new InMemoryDynamoStore
    val lossy = new LosingStore(inner)
    val ledger = new RunLedgerRepository(lossy, retrier(), tokens("a"))
    lossy.lose = true
    // createHead: applied, response lost, the retry fails its condition, the re-read finds a-1.
    assertEquals(
      ledger.createHead(GraphRun, RunStatus.Pending),
      Right(RunHead(GraphRun, RunStatus.Pending, 1L))
    )
    lossy.lose = true
    val h2 = ledger.transition(RunHead(GraphRun, RunStatus.Pending, 1L), RunStatus.Running)
    assertEquals(h2, Right(RunHead(GraphRun, RunStatus.Running, 2L)))
    assertEquals(lossy.lost, 2)
    assertEquals(ledger.head(GraphRun), Right(Some(RunHead(GraphRun, RunStatus.Running, 2L))))
    // Exactly one HEAD item, written twice (create, one transition): no double apply.
    assertEquals(inner.itemCount(LogicalTable.RunLedger), 1)
    assertEquals(inner.writeCount, 2)
    assertEquals(
      inner.items(LogicalTable.RunLedger).head.get("writerToken"),
      Some(AttrValue.S("a-2"))
    )
  }

  test("a concurrent writer making the same transition still loses: tokens differ") {
    val store = new InMemoryDynamoStore
    val a = new RunLedgerRepository(store, retrier(), tokens("a"))
    val b = new RunLedgerRepository(store, retrier(), tokens("b"))
    val h1 = a.createHead(GraphRun, RunStatus.Pending).toOption.get
    assert(b.createHead(GraphRun, RunStatus.Pending).left.exists(
      _.isInstanceOf[StorageError.ConditionFailed]
    ))
    assertEquals(a.transition(h1, RunStatus.Running).map(_.version), Right(2L))
    // b read version 1 and asks for the same move: same status and version now stored, but not
    // b's token, so b is told it lost the race.
    assert(b.transition(h1, RunStatus.Running).left.exists(
      _.isInstanceOf[StorageError.ConditionFailed]
    ))
  }

  // ---- KEYS_ONLY projections (fake parity with DynamoDB) ----------------------------------------

  test("KEYS_ONLY indexes return only table and index key attributes, as DynamoDB does") {
    val store = new InMemoryDynamoStore
    val ledger = new RunLedgerRepository(store, retrier())
    assertEquals(
      ledger.recordManifest(manifest, "s3://graph-bucket/m.json"),
      Right(WriteOutcome.Created)
    )
    val stage = store.query(
      LogicalTable.RunLedger,
      Some("byStage"),
      KeyCondition("pipelineStage", S(manifest.pipelineStage), None, None),
      10,
      None
    ).toOption.get
    assertEquals(
      stage.items.map(_.keySet),
      Vector(Set("runId", "recordKey", "pipelineStage", "stageSortKey"))
    )
    val bundles = new EvidenceBundleRepository(store, retrier())
    bundles.put(evidenceBundle)
    val byQuery = store.query(
      LogicalTable.EvidenceBundle,
      Some("byQuery"),
      KeyCondition("queryId", S(queryId), None, None),
      10,
      None
    ).toOption.get
    assertEquals(byQuery.items.map(_.keySet), Vector(Set("bundleId", "recordKey", "queryId")))
    // ALL projections still return whole items.
    val art = new ArtifactRegistryRepository(store, retrier())
    art.put(artifact(ContentHash.ofText("one")))
    assertEquals(art.byRun(GraphRun, 10).map(_.map(_.uri)), Right(Vector("s3://graph-bucket/x")))
  }

  // ---- every declared access pattern, against data that must not leak in -------------------------

  private val otherManifest: RunManifest = RunManifest
    .create(
      "hadoop-parse",
      "c" * 40,
      ContentHash.ofText("cfg2"),
      Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03")),
      Vector.empty,
      Map.empty,
      1
    )
    .toOption
    .get

  test("RL1-RL5: manifest, events and claims, head, stage index and submissions are run-scoped") {
    val store = new InMemoryDynamoStore
    val ledger = new RunLedgerRepository(store, retrier())
    val plan = "d" * 64
    Vector(manifest -> "s3://graph-bucket/a.json", otherManifest -> "s3://graph-bucket/b.json")
      .foreach { case (m, uri) => assert(ledger.recordManifest(m, uri).isRight) }
    Vector(GraphRun, OtherRun).foreach { run =>
      assert(ledger.appendEvent(run, 1, "STARTED", run).isRight)
      assert(ledger.claimLoad(run, "neptune-vertices", plan, s"s3://b/$run/").isRight)
      assert(ledger.claimLoad(run, "neptune-relationships", plan, s"s3://b/$run/r/").isRight)
      assert(ledger.recordSubmission(run, "neptune-vertices", plan, s"load-$run").isRight)
      assert(ledger.createHead(run, RunStatus.Pending).isRight)
    }
    // RL1
    assertEquals(ledger.getManifest(otherManifest.runId), Right(Some(otherManifest)))
    // RL2: events and claims of one run only, and never each other's records.
    assertEquals(ledger.events(GraphRun, 10).map(_.map(_._3)), Right(Vector(GraphRun)))
    assertEquals(
      ledger.loadClaims(GraphRun, 10),
      Right(Vector(
        LoadClaimRecord("neptune-relationships", plan, s"s3://b/$GraphRun/r/"),
        LoadClaimRecord("neptune-vertices", plan, s"s3://b/$GraphRun/")
      ))
    )
    // RL3
    assertEquals(ledger.head(OtherRun), Right(Some(RunHead(OtherRun, RunStatus.Pending, 1L))))
    // RL4: only the run IDs of the asked stage (KEYS_ONLY: the reader needs only runId).
    assertEquals(ledger.runsOfStage("spark-graph-analytics", 10), Right(Vector(manifest.runId)))
    assertEquals(ledger.runsOfStage("hadoop-parse", 10), Right(Vector(otherManifest.runId)))
    // RL5
    assertEquals(
      ledger.submission(OtherRun, "neptune-vertices", plan),
      Right(Some(s"load-$OtherRun"))
    )
    assertEquals(ledger.submission(GraphRun, "neptune-relationships", plan), Right(None))
  }

  test("EL1-EL3: mention lookups are scoped to one policy version (and run) by key prefix") {
    val store = new InMemoryDynamoStore
    val repo = new EntityLinkCacheRepository(store, retrier())
    val m = mention(1, 1)
    val a = decision(m, MatchOutcome.Accepted)
    val laterRun =
      a.copy(runId = OtherRun, provenance = prov("er.match", "er-v1", Vector(m), OtherRun))
    // A policy version whose label extends "er-v1": its prefix "er-v10#" must not match "er-v1#".
    val otherPolicy = a.copy(policyVersion = "er-v10")
    Vector(a, laterRun, otherPolicy, decision(mention(2, 1), MatchOutcome.Accepted))
      .foreach(d => assertEquals(repo.put(d), Right(WriteOutcome.Created)))
    // EL1
    assertEquals(repo.get(m, "er-v1", OtherRun), Right(Some(laterRun)))
    // EL2
    assertEquals(
      repo.decisionsForMention(m, "er-v1", 10).map(_.map(_.runId).toSet),
      Right(Set(GraphRun, OtherRun))
    )
    assertEquals(repo.decisionsForMention(m, "er-v10", 10), Right(Vector(otherPolicy)))
    // EL3
    assertEquals(repo.acceptedMentions(r(0), "er-v1", OtherRun, 10), Right(Vector(m)))
    assertEquals(
      repo.acceptedMentions(r(0), "er-v1", GraphRun, 10).map(_.toSet),
      Right(Set(m, mention(2, 1)))
    )
  }

  /** Fails every put whose `recordKey` is `HEADER` (a bundle whose commit marker never landed). */
  private final class NoHeader(inner: InMemoryDynamoStore) extends DynamoStore {
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition): Either[StorageError, Unit] =
      if (Item.str(item, "recordKey").contains("HEADER")) Left(StorageError.Invalid("injected"))
      else inner.putItem(t, item, c)
    def getItem(t: LogicalTable, key: Item.Item): Either[StorageError, Option[Item.Item]] =
      inner.getItem(t, key)
    def query(
        t: LogicalTable,
        i: Option[String],
        c: KeyCondition,
        l: Int,
        s: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, i, c, l, s)
  }

  test("QS1, EB1-EB3, AR1-AR3: point and bundle reads, uncommitted bundles invisible") {
    val store = new InMemoryDynamoStore
    val b = evidenceBundle
    val bundles = new EvidenceBundleRepository(store, retrier())
    assert(bundles.put(b).isRight)
    // EB1 (whole bundle) and EB2 (one item of a committed bundle)
    assertEquals(bundles.get(b.bundleId), Right(Some(b)))
    val ev = b.graphEvidence.head
    assertEquals(bundles.evidenceItem(b.bundleId, ev.evidenceId), Right(Some(ev)))
    assertEquals(bundles.evidenceItem(b.bundleId, "ev-missing"), Right(None))
    // EB3
    assertEquals(bundles.bundlesForQuery(queryId, 10), Right(Vector(b.bundleId)))
    assertEquals(bundles.bundlesForQuery("qry-other", 10), Right(Vector.empty))
    // A bundle whose header never landed is not readable item by item either.
    val partial = new InMemoryDynamoStore
    assert(new EvidenceBundleRepository(new NoHeader(partial), retrier()).put(b).isLeft)
    assert(partial.itemCount(LogicalTable.EvidenceBundle) > 0)
    val reader = new EvidenceBundleRepository(partial, retrier())
    assertEquals(reader.evidenceItem(b.bundleId, ev.evidenceId), Right(None))
    assertEquals(reader.get(b.bundleId), Right(None))
    // QS1
    val sessions = new QuerySessionRepository(store, retrier(), new FakeClock(0L), 3600L)
    assert(sessions.putPlan(plan).isRight)
    assertEquals(sessions.getPlan(queryId), Right(Some(plan)))
    assertEquals(sessions.getAnswer(queryId), Right(None))
    // AR1-AR3
    val art = new ArtifactRegistryRepository(store, retrier())
    val one = artifact(ContentHash.ofText("one"))
    val other = one.copy(version = "v2", runId = OtherRun)
    Vector(one, other, one.copy(artifactName = "graph/else")).foreach(x =>
      assert(art.put(x).isRight)
    )
    assertEquals(art.get("graph/test", "v2"), Right(Some(other)))
    assertEquals(art.get("graph/test", "v3"), Right(None))
    assertEquals(art.versions("graph/test", 10).map(_.map(_.version)), Right(Vector("v1", "v2")))
    assertEquals(art.byRun(OtherRun, 10), Right(Vector(other)))
  }

  test("every declared access pattern is covered by a test that reads it against distractor data") {
    val coveredBy = Map(
      "RL1" -> "RL1-RL5",
      "RL2" -> "RL1-RL5",
      "RL3" -> "RL1-RL5",
      "RL4" -> "RL1-RL5",
      "RL5" -> "RL1-RL5",
      "RL6" -> "EmbeddingLedgerSuite",
      "RL7" -> "EmbeddingLedgerSuite",
      "RL8" -> "EmbeddingLedgerSuite",
      "EL1" -> "EL1-EL3",
      "EL2" -> "EL1-EL3",
      "EL3" -> "EL1-EL3",
      "EL4" -> "ResearcherNameIndexSuite",
      "EL5" -> "ResearcherNameIndexSuite",
      "QS1" -> "QS1, EB1-EB3",
      "EB1" -> "QS1, EB1-EB3",
      "EB2" -> "QS1, EB1-EB3",
      "EB3" -> "QS1, EB1-EB3",
      "EB4" -> "QueryAuditRepositorySuite",
      "EB5" -> "EvidenceLookupSuite",
      "QJ1" -> "QueryJobLedgerSuite",
      "ID1" -> "IdempotencyRepositorySuite",
      "AR1" -> "QS1, EB1-EB3",
      "AR2" -> "QS1, EB1-EB3",
      "AR3" -> "QS1, EB1-EB3",
      "RM1" -> "MetricWindowsSuite",
      "RM2" -> "MetricWindowsSuite",
      "RM3" -> "MetricWindowsSuite"
    )
    assertEquals(
      TableDesigns.all.flatMap(_.accessPatterns.map(_.id)).toSet,
      coveredBy.keySet
    )
    // Every pattern names its key layout or reader method; descriptions are not just shapes.
    TableDesigns.all.flatMap(_.accessPatterns).foreach(p =>
      assert(p.description.contains(": "), p.id)
    )
  }
}
