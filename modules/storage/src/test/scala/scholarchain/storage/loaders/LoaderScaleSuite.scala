package scholarchain.storage.loaders

import java.lang.ref.WeakReference
import java.util.concurrent.{ConcurrentHashMap, ConcurrentLinkedQueue, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}

import scala.jdk.CollectionConverters.*

import scholarchain.core.ids.{Hashing, IdOrdering, ResearcherId}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  CanonicalResearcher,
  GraphNodeType,
  MatchDecision,
  MatchEntityKind,
  MatchOutcome,
  Provenance
}
import scholarchain.storage.{ConfigFixture, StorageComponents, StorageFixtures, StoragePorts}
import scholarchain.storage.common.{
  BoundedParallel,
  Clock,
  RejectCode,
  Retrier,
  RetryPolicy,
  Sleeper,
  StorageError,
  StoreCallCounts,
  WriteConcurrency
}
import scholarchain.storage.dynamodb.{
  DynamoStore,
  InMemoryDynamoStore,
  Item,
  KeyCondition,
  LogicalTable,
  QueryPage,
  TableDesigns,
  WriteCondition
}
import scholarchain.storage.rows.{RowError, RowSource, SourceRow}
import scholarchain.storage.s3.InMemoryObjectStore
import scholarchain.storage.vectors.InMemoryVectorStore

/**
 * The loaders at the Phase 15 scale (work order 09).
 *
 * Bounded write concurrency of metrics-load and name-index-load: the bound is reached and never
 * exceeded, the stored items and the report equal the sequential load, a replay changes nothing,
 * conditional-write conflicts are still detected, and throttled answers are retried and counted.
 *
 * Memory: the Neptune planner and the name-index builder keep no parsed input row once it is
 * decoded (measured: holding them exhausted a 3 GB heap at about 770,000 rows).
 */
class LoaderScaleSuite extends munit.FunSuite {
  import StorageFixtures.*

  // ---- row retention -----------------------------------------------------------------------------

  /** JSON Lines rows parsed afresh on every open; each produced row is weakly tracked. */
  private final class TrackedSource(name: String, values: Vector[ujson.Value], refs: Refs)
      extends RowSource {
    private val lines = values.map(ujson.write(_))
    def dataset: String = name
    def open(): Iterator[Either[RowError, SourceRow]] =
      RowSource.jsonLines(name, s"$name.jsonl", () => lines.iterator).open().map { r =>
        r.foreach(row => refs.add(row))
        r
      }
  }

  private final class Refs {
    private val refs = scala.collection.mutable.ArrayBuffer.empty[WeakReference[SourceRow]]
    def add(row: SourceRow): Unit = synchronized { refs += new WeakReference(row); () }
    def size: Int = synchronized(refs.size)

    /** Rows still reachable after full collections. */
    def live(): Int = {
      (1 to 3).foreach { _ => System.gc(); Thread.sleep(20) }
      synchronized(refs.count(_.get != null))
    }
  }

  /** `inner`, running `atEnd` once when its rows run out (while the consumer is still running). */
  private final class AtEnd(inner: RowSource, atEnd: () => Unit) extends RowSource {
    def dataset: String = inner.dataset
    def open(): Iterator[Either[RowError, SourceRow]] = {
      val it = inner.open()
      new Iterator[Either[RowError, SourceRow]] {
        private var done = false
        def hasNext: Boolean = {
          val h = it.hasNext
          if (!h && !done) { done = true; atEnd() }
          h
        }
        def next(): Either[RowError, SourceRow] = it.next()
      }
    }
  }

  test("the Neptune planner holds no parsed row of the inputs it has already read") {
    // Read order: graph-nodes, supporting-work-ids, graph-edges, coauthor-edges (last).
    val earlier = new Refs
    var liveAtEnd = -1
    val coauthors = new AtEnd(
      source("coauthor-edges", coauthorEdges.map(coauthorRow)),
      () => liveAtEnd = earlier.live()
    )
    val in = scholarchain.storage.neptune.NeptunePlanInput(
      GraphRun,
      sparkRunDir,
      new TrackedSource("graph-nodes", allNodes.map(nodeRow), earlier),
      new TrackedSource("graph-edges", Vector(authored, resolves).map(edgeRow), earlier),
      coauthors,
      new TrackedSource("supporting-work-ids", supportingRows, earlier),
      scholarchain.storage.neptune.CoauthorSource.CoauthorEdges,
      1000,
      1000
    )
    val plan = scholarchain.storage.neptune.NeptuneLoadPlanner.plan(in).fold(e => fail(e), identity)
    assert(plan.rejects.isEmpty, plan.rejects.toString)
    assertEquals(earlier.size, allNodes.size + 2 + supportingRows.size)
    // Holding the rows (the pre-repair planner) leaves all of them reachable here.
    assertEquals(liveAtEnd, 0)
  }

  test("the name-index builder holds no parsed researcher or assignment row while it builds") {
    // Read order: assignments, researchers, institution graph-nodes (last).
    val earlier = new Refs
    var liveAtEnd = -1
    val n = 30
    val rs = (0 until n).toVector.map(i => json(researcher(i)))
    val as = (0 until n).toVector.flatMap(i =>
      Vector(1, 2).map(p => json(assignment(mention(1000 + i, p), rid(i), MatchOutcome.Accepted)))
    )
    val nodes = new AtEnd(
      source("graph-nodes", Vector(nodeRow(node(w(1), GraphNodeType.Work)))),
      () => liveAtEnd = earlier.live()
    )
    val input = NameIndexInput(
      ErPolicy,
      ErRun,
      new TrackedSource("er-researchers", rs, earlier),
      new TrackedSource("er-assignments", as, earlier),
      Uri,
      Some(InstitutionNameSource(GraphRun, nodes))
    )
    val build = ResearcherNameIndexBuilder
      .build(input, NameIndexBounds.of(100, 1000).fold(e => fail(e), identity))
      .fold(e => fail(e.toString), identity)
    assertEquals(build.candidates.size, n)
    assertEquals(earlier.size, 3 * n)
    assertEquals(liveAtEnd, 0)
  }

  test(
    "the name-index builder still refuses an input over maxRecords, naming it, without writing"
  ) {
    val rs = (0 until 5).toVector.map(i => json(researcher(i)))
    val as = (0 until 5).toVector.flatMap(i =>
      Vector(1, 2).map(p => json(assignment(mention(1000 + i, p), rid(i), MatchOutcome.Accepted)))
    )
    def built(max: Int) =
      ResearcherNameIndexBuilder.build(
        NameIndexInput(
          ErPolicy,
          ErRun,
          source("er-researchers", rs),
          source("er-assignments", as),
          Uri,
          None
        ),
        NameIndexBounds.of(100, max).fold(e => fail(e), identity)
      )
    // 10 assignments, 5 researchers: a bound of 9 refuses the assignments, 4 the researchers first.
    assert(built(10).isRight)
    assert(
      built(9).left.exists(e =>
        e.isInstanceOf[StorageError.LimitExceeded] &&
          e.message.contains("er-assignments exceeds maxRecords 9")
      ),
      built(9).toString
    )
    assert(built(4).left.exists(_.message.contains("er-researchers exceeds maxRecords 4")))
  }

  // ---- fakes -------------------------------------------------------------------------------------

  /** A retrier that never sleeps and never runs out of elapsed budget (thread-safe). */
  private def retrier(maxAttempts: Int = 4): Retrier =
    new Retrier(
      RetryPolicy.of(maxAttempts, 1L, 2L, 10000L).toOption.get,
      new Clock { def nowMillis(): Long = 0L },
      new Sleeper { def sleep(millis: Long): Unit = () },
      () => 0.5
    )

  /**
   * Records the most store calls in flight at once. The first `gate` calls wait (up to
   * `waitMillis`) until `gate` calls are in flight together, so a loader that keeps `gate` calls in
   * flight reaches exactly that maximum, and a sequential one stays at 1.
   *
   * The wait returns as soon as the gate is reached, so a parallel case uses a long wait that only
   * a broken loader exhausts (work order 78: a short wait made the maximum depend on scheduling). A
   * sequential case never reaches a gate of 2, waits out the short wait once, and stays at 1 either
   * way.
   */
  private final class InFlightStore(inner: DynamoStore, gate: Int, waitMillis: Long = 30000L)
      extends DynamoStore {
    private val now = new AtomicInteger(0)
    val max = new AtomicInteger(0)
    private val latch = new CountDownLatch(gate)
    private def tracked[A](op: => A): A = {
      val n = now.incrementAndGet()
      max.accumulateAndGet(n, math.max): Unit
      try {
        latch.countDown()
        latch.await(waitMillis, TimeUnit.MILLISECONDS): Unit
        Thread.sleep(1)
        op
      } finally now.decrementAndGet(): Unit
    }
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) =
      tracked(inner.putItem(t, item, c))
    def getItem(t: LogicalTable, key: Item.Item) = tracked(inner.getItem(t, key))
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, c, limit, start)
  }

  /** Answers THROTTLED to the first put of every key (`always`: to every put). */
  private final class ThrottlingStore(inner: DynamoStore, always: Boolean = false)
      extends DynamoStore {
    private val seen = ConcurrentHashMap.newKeySet[String]()
    val throttledAnswers = new AtomicInteger(0)
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) = {
      val k = t.name + "|" +
        scholarchain.storage.dynamodb.ImmutableWrites.keyString(TableDesigns.of(t), item)
      if (always || seen.add(k)) {
        throttledAnswers.incrementAndGet()
        Left(StorageError.Throttled(s"slow down $k"))
      } else inner.putItem(t, item, c)
    }
    def getItem(t: LogicalTable, key: Item.Item) = inner.getItem(t, key)
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, c, limit, start)
  }

  private def conc(n: Int): WriteConcurrency = WriteConcurrency.of(n).fold(e => fail(e), identity)

  private def table(store: InMemoryDynamoStore, t: LogicalTable): Set[Item.Item] =
    store.items(t).toSet

  // ---- the metrics world -------------------------------------------------------------------------

  private def rid(i: Int): String =
    s"sc-researcher:er-v1:${Hashing.sha256Hex(s"concurrency-$i".getBytes("UTF-8"))}"

  /**
   * Rank items of a depth-10 load of at least 10 researchers: 2 windows x 7 metrics with a value
   * (the fixture's bridgeScore is None, so BRIDGE_SCORE has no ranking) x 10 ranks.
   */
  private val RankItems = 2 * 7 * 10

  /** `n` researchers in two windows: 2n metric items; ties on purpose (i % 7). */
  private def metricRows(n: Int, bump: Set[Int] = Set.empty): Vector[ujson.Value] =
    (0 until n).toVector.flatMap { i =>
      val extra = if (bump.contains(i)) 1000.0 else 0.0
      Vector(
        metricsRow(metrics(rid(i), Window, (i % 7).toLong + 1, (i % 5).toLong, i % 7 + extra)),
        metricsRow(metrics(rid(i), Window2, (i % 3).toLong + 1, (i % 4).toLong, i % 3 + extra))
      )
    }

  private def metricsPlan(rows: Vector[ujson.Value], depth: Int = 10): MetricsLoadPlan =
    new MetricsLoader(new InMemoryDynamoStore, retrier())
      .prepare(GraphRun, source("researcher-metrics", rows), depth, 100000)
      .fold(e => fail(e.toString), identity)

  private def writeMetrics(
      store: DynamoStore,
      plan: MetricsLoadPlan,
      c: WriteConcurrency,
      r: Retrier = retrier()
  ): Either[StorageError, MetricsLoadReport] = new MetricsLoader(store, r, c).write(plan)

  // ---- the ER world ------------------------------------------------------------------------------

  private val ErPolicy = "er-v1"
  private val ErRun: String = "run-" + Hashing.sha256Hex("concurrency-er-run".getBytes("UTF-8"))
  private val Uri = s"s3://curated-bucket/entity-resolution/run=$ErRun/researchers/"
  private val Names = Vector(
    "Wei Zhang",
    "Ana Lima",
    "Kim Park",
    "Greta Lindqvist",
    "Jose Oneil",
    "Maria Garcia",
    "Li Na",
    "Omar Haddad",
    "Sara Rossi",
    "Ivan Petrov",
    "Aiko Tanaka",
    "Tom Berg"
  )

  private def json[A](a: A)(implicit
      w: upickle.default.Writer[A],
      v: scholarchain.core.validation.Validator[A]
  ): ujson.Value = ujson.read(CoreJson.encode(a).fold(e => fail(e.toString), identity))

  private def researcher(i: Int): CanonicalResearcher = {
    val mentions = Vector(mention(1000 + i, 1), mention(1000 + i, 2))
    CanonicalResearcher(
      CanonicalResearcher.SchemaVersion,
      rid(i),
      Names(i % Names.size),
      ResearcherId.orcidOf(rid(i)),
      Vector.empty,
      IdOrdering.canonicalSet(Vector(Names(i % Names.size), Names((i + 1) % Names.size))),
      Vector.empty,
      mentions.size.toLong,
      ErPolicy,
      Provenance.canonical(
        Vector(Dblp),
        mentions,
        ErRun,
        "entity-resolution.resolve",
        ErPolicy,
        None
      )
    )
  }

  private def assignment(mentionId: String, target: String, outcome: MatchOutcome): MatchDecision =
    MatchDecision(
      MatchDecision.SchemaVersion,
      MatchEntityKind.Researcher,
      mentionId,
      target,
      Map("cluster.size" -> 2.0),
      Vector("CLUSTER_ASSIGNMENT"),
      outcome,
      0.95,
      Vector("CLUSTER_MEMBER"),
      ErPolicy,
      None,
      None,
      "2026-11-01T00:00:00Z",
      ErRun,
      Provenance.canonical(
        Vector(Dblp),
        Vector(mentionId),
        ErRun,
        "entity-resolution.resolve",
        ErPolicy,
        None
      )
    )

  /** `n` researchers, two mentions each; every 7th has a CONFLICT assignment (a marker). */
  private def nameIndexBuild(n: Int, renamed: Set[Int] = Set.empty): NameIndexBuild = {
    val rs = (0 until n).toVector.map { i =>
      val r = researcher(i)
      if (renamed.contains(i)) r.copy(displayName = r.displayName + " Renamed") else r
    }
    val as = (0 until n).toVector.flatMap { i =>
      Vector(
        assignment(mention(1000 + i, 1), rid(i), MatchOutcome.Accepted),
        assignment(
          mention(1000 + i, 2),
          rid(i),
          if (i % 7 == 3) MatchOutcome.Conflict else MatchOutcome.Accepted
        )
      )
    }
    val input = NameIndexInput(
      ErPolicy,
      ErRun,
      source("er-researchers", rs.map(json(_))),
      source("er-assignments", as.map(json(_))),
      Uri,
      None
    )
    ResearcherNameIndexBuilder
      .build(input, NameIndexBounds.of(100, 100000).fold(e => fail(e), identity))
      .fold(e => fail(e.toString), identity)
  }

  private def writeIndex(
      store: DynamoStore,
      build: NameIndexBuild,
      c: WriteConcurrency,
      r: Retrier = retrier()
  ): Either[StorageError, NameIndexLoadReport] =
    new ResearcherNameIndexLoader(store, r, c).write(build, "er-researchers")

  // ---- the bound ---------------------------------------------------------------------------------

  test("WriteConcurrency: within 1..32; from configuration it is min(8, http.maxConnections)") {
    assert(WriteConcurrency.of(0).isLeft)
    assert(WriteConcurrency.of(WriteConcurrency.Max + 1).isLeft)
    assertEquals(conc(WriteConcurrency.Max).value, 32)
    val http = ConfigFixture.config.storageRuntime.http
    assertEquals(WriteConcurrency.fromHttp(http.copy(maxConnections = 50)).value, 8)
    assertEquals(WriteConcurrency.fromHttp(http.copy(maxConnections = 3)).value, 3)
    assertEquals(WriteConcurrency.fromHttp(http.copy(maxConnections = 1)).value, 1)
    // The storage composition wires the configured bound (storage-config-v1: maxConnections 6)
    // into both DynamoDB loaders.
    val c = StorageComponents
      .from(
        ConfigFixture.config,
        StoragePorts(
          new InMemoryObjectStore(buckets),
          new InMemoryDynamoStore,
          new InMemoryVectorStore(Set(vectorBucket))
        ),
        Clock.system,
        Sleeper.blocking,
        () => 0.5
      )
      .fold(e => fail(e), identity)
    assertEquals(c.loadWriteConcurrency.value, 6)
    assertEquals(c.metricsLoader.concurrency.value, 6)
    assertEquals(c.researcherNameIndexLoader.concurrency.value, 6)
  }

  test("metrics-load keeps exactly the configured number of puts in flight, never more") {
    val plan = metricsPlan(metricRows(40))
    val parallel = new InFlightStore(new InMemoryDynamoStore, gate = 4)
    assert(writeMetrics(parallel, plan, conc(4)).isRight)
    assertEquals(parallel.max.get, 4)
    val sequential = new InFlightStore(new InMemoryDynamoStore, gate = 2, waitMillis = 2000L)
    assert(writeMetrics(sequential, plan, WriteConcurrency.Sequential).isRight)
    assertEquals(sequential.max.get, 1)
  }

  test("name-index-load keeps exactly the configured number of calls in flight, never more") {
    val build = nameIndexBuild(40)
    val parallel = new InFlightStore(new InMemoryDynamoStore, gate = 5)
    assert(writeIndex(parallel, build, conc(5)).isRight)
    assertEquals(parallel.max.get, 5)
  }

  // ---- same result as sequential, idempotent replay ----------------------------------------------

  test("metrics-load: concurrent writes store the same items and report as sequential writes") {
    val plan = metricsPlan(metricRows(60))
    val seqStore = new InMemoryDynamoStore
    val parStore = new InMemoryDynamoStore
    val seq = writeMetrics(
      seqStore,
      plan,
      WriteConcurrency.Sequential
    ).fold(e => fail(e.toString), identity)
    val par = writeMetrics(parStore, plan, conc(8)).fold(e => fail(e.toString), identity)
    assertEquals(par, seq)
    assertEquals((par.metricItemsCreated, par.rankingItemsCreated), (120, RankItems))
    val t = LogicalTable.ResearcherMetricCache
    assertEquals(table(parStore, t), table(seqStore, t))
    // Rankings read back identically (order, ties, ranks).
    val reader = (s: InMemoryDynamoStore) => new MetricsReader(s, retrier(), 100)
    scholarchain.core.model.CollaborationMetric.values.foreach { m =>
      assertEquals(
        reader(parStore).topK(GraphRun, Window, MetricVersion, m, 10),
        reader(seqStore).topK(GraphRun, Window, MetricVersion, m, 10)
      )
    }
  }

  test("metrics-load: a concurrent replay finds every item unchanged and writes nothing") {
    val plan = metricsPlan(metricRows(30))
    val store = new InMemoryDynamoStore
    val first = writeMetrics(store, plan, conc(8)).fold(e => fail(e.toString), identity)
    val writes = store.writeCount
    val again = writeMetrics(store, plan, conc(8)).fold(e => fail(e.toString), identity)
    assertEquals(store.writeCount, writes)
    assertEquals((again.metricItemsCreated, again.rankingItemsCreated), (0, 0))
    assertEquals(again.metricItemsUnchanged, first.metricItemsCreated)
    assertEquals(again.rankingItemsUnchanged, first.rankingItemsCreated)
    assertEquals(again.rejects, first.rejects)
  }

  test("name-index-load: concurrent writes store the same items and report as sequential writes") {
    val build = nameIndexBuild(60)
    assert(build.markers.nonEmpty, "the world must exercise the marker phase")
    val seqStore = new InMemoryDynamoStore
    val parStore = new InMemoryDynamoStore
    val seq =
      writeIndex(seqStore, build, WriteConcurrency.Sequential).fold(e => fail(e.toString), identity)
    val par = writeIndex(parStore, build, conc(8)).fold(e => fail(e.toString), identity)
    assertEquals(par, seq)
    assert(par.candidatesCreated > 40 && par.nameEntriesCreated > 40 && par.markersCreated > 0)
    val t = LogicalTable.EntityLinkCache
    assertEquals(table(parStore, t), table(seqStore, t))
    // Replay: everything unchanged, nothing written.
    val writes = parStore.writeCount
    val again = writeIndex(parStore, build, conc(8)).fold(e => fail(e.toString), identity)
    assertEquals(parStore.writeCount, writes)
    assertEquals(
      (again.candidatesCreated, again.nameEntriesCreated, again.markersCreated),
      (0, 0, 0)
    )
    assertEquals(
      (again.candidatesUnchanged, again.nameEntriesUnchanged, again.markersUnchanged),
      (par.candidatesCreated, par.nameEntriesCreated, par.markersCreated)
    )
  }

  // ---- conditional-write conflicts ---------------------------------------------------------------

  test(
    "metrics-load: concurrent writes still detect conflicts, keep stored items, rank only stored"
  ) {
    val conflicted = Set(2, 11, 17, 29)
    val t = LogicalTable.ResearcherMetricCache
    // A different metric record of this graph run is already stored for four researchers (both
    // windows), in two identical stores.
    val stale = metricsPlan(metricRows(30, bump = conflicted)).items.collect {
      case (mr, it) if conflicted.map(rid).contains(mr.metrics.researcherId) => it
    }
    assertEquals(stale.size, 8)
    def seeded(): InMemoryDynamoStore = {
      val s = new InMemoryDynamoStore
      stale.foreach(it =>
        assert(scholarchain.storage.dynamodb.ImmutableWrites.put(s, retrier(), t, it).isRight)
      )
      s
    }
    val store = seeded()
    val seqStore = seeded()
    val plan = metricsPlan(metricRows(30))
    val rep = writeMetrics(store, plan, conc(8)).fold(e => fail(e.toString), identity)
    val seq = writeMetrics(seqStore, plan, WriteConcurrency.Sequential)
      .fold(e => fail(e.toString), identity)
    val conflicts = rep.rejects.filter(_.codes == Vector(RejectCode.ExistingConflict))
    assertEquals(conflicts.map(_.recordKey).toSet, conflicted.map(rid))
    assertEquals(conflicts.size, 8)
    assertEquals(rep.metricItemsCreated, 60 - 8)
    // The stored records were not overwritten, and the conflicting researchers are not ranked.
    assert(stale.forall(store.items(t).contains))
    val ranked = store.items(t).filter(it => Item.str(it, "metricItemSk").isDefined)
    assert(ranked.nonEmpty)
    assert(!ranked.exists(it =>
      conflicted.map(rid).exists(r => Item.str(it, "researcherId").contains(r))
    ))
    // Exactly what the sequential write of the same plan on the same state does.
    assertEquals(rep, seq)
    assertEquals(table(store, t), table(seqStore, t))
  }

  test("name-index-load: concurrent writes detect a conflicting candidate and mark its keys") {
    val store = new InMemoryDynamoStore
    // Another candidate record is already stored for researchers 5 and 20 under this ER run.
    writeIndex(store, nameIndexBuild(30, renamed = Set(5, 20)), conc(8))
      .fold(e => fail(e.toString), identity)
    val seqStore = new InMemoryDynamoStore
    writeIndex(seqStore, nameIndexBuild(30, renamed = Set(5, 20)), WriteConcurrency.Sequential)
      .fold(e => fail(e.toString), identity)
    val par = writeIndex(store, nameIndexBuild(30), conc(8)).fold(e => fail(e.toString), identity)
    val seq = writeIndex(seqStore, nameIndexBuild(30), WriteConcurrency.Sequential)
      .fold(e => fail(e.toString), identity)
    val refused =
      par.rejects.filter(_.codes == Vector(RejectCode.ExistingConflict)).map(_.recordKey).toSet
    assertEquals(refused, Set(rid(5), rid(20)))
    assertEquals(par, seq)
    assertEquals(
      table(store, LogicalTable.EntityLinkCache),
      table(seqStore, LogicalTable.EntityLinkCache)
    )
  }

  // ---- throttling --------------------------------------------------------------------------------

  test("metrics-load: throttled puts are retried, counted, and give the same table") {
    val plan = metricsPlan(metricRows(25))
    val inner = new InMemoryDynamoStore
    val throttling = new ThrottlingStore(inner)
    val rep = writeMetrics(throttling, plan, conc(8)).fold(e => fail(e.toString), identity)
    val items = rep.metricItemsCreated + rep.rankingItemsCreated
    assertEquals(items, 50 + RankItems)
    assertEquals(rep.storeCalls, StoreCallCounts(2L * items, items.toLong, items.toLong))
    assertEquals(throttling.throttledAnswers.get, items)
    val reference = new InMemoryDynamoStore
    writeMetrics(reference, plan, WriteConcurrency.Sequential).fold(e => fail(e.toString), identity)
    assertEquals(
      table(inner, LogicalTable.ResearcherMetricCache),
      table(reference, LogicalTable.ResearcherMetricCache)
    )
  }

  test("metrics-load: throttling beyond the retry budget fails the load with THROTTLED, counted") {
    val plan = metricsPlan(metricRows(10))
    val res = writeMetrics(
      new ThrottlingStore(new InMemoryDynamoStore, always = true),
      plan,
      conc(4),
      retrier(3)
    )
    assert(res.left.exists(_.isInstanceOf[StorageError.Throttled]), res.toString)
  }

  test("name-index-load: throttled calls are retried and counted") {
    val build = nameIndexBuild(20)
    val inner = new InMemoryDynamoStore
    val rep = writeIndex(new ThrottlingStore(inner), build, conc(6))
      .fold(e => fail(e.toString), identity)
    val puts = rep.candidatesCreated + rep.nameEntriesCreated + rep.markersCreated
    // Every put is throttled once; every planned name entry is also read once (4a).
    assertEquals(rep.storeCalls.throttled, puts.toLong)
    assertEquals(rep.storeCalls.retries, puts.toLong)
    assertEquals(rep.storeCalls.calls, 2L * puts + rep.nameEntriesCreated)
    val reference = new InMemoryDynamoStore
    writeIndex(reference, build, WriteConcurrency.Sequential).fold(e => fail(e.toString), identity)
    assertEquals(
      table(inner, LogicalTable.EntityLinkCache),
      table(reference, LogicalTable.EntityLinkCache)
    )
  }

  // ---- the executor ------------------------------------------------------------------------------

  test("BoundedParallel: results in input order; one key runs in input order on one worker") {
    val order = new ConcurrentHashMap[String, Vector[Int]]()
    val items = (0 until 200).toVector
    val out = BoundedParallel.run(items, conc(8), (i: Int) => s"k${i % 5}") { i =>
      order.merge(s"k${i % 5}", Vector(i), (a, b) => a ++ b): Unit
      i * 2
    }(_ => false)
    assertEquals(out, items.map(i => Some(i * 2)))
    (0 until 5).foreach { k =>
      assertEquals(order.get(s"k$k"), items.filter(_ % 5 == k))
    }
  }

  /**
   * Brings BoundedParallel (one key per element, `concurrency` workers) to a stop at element
   * `stopAt` at a controlled point, with no timing assumption (work order 78).
   *
   * Elements before `heldFrom` run freely. The `concurrency - 1` elements `heldFrom until stopAt`
   * start and then wait inside their task, so they occupy every worker but one. Element `stopAt`
   * therefore runs on the last free worker, and no element after it can be dispatched until a
   * worker is free again. `stopAt` waits until the held elements are in flight and then ends its
   * task (returning the stop result, or throwing). The held elements return only after the thread
   * that ran `stopAt` has terminated (Thread.join: after it recorded the stop, with a
   * happens-before edge). So every element after `stopAt` is dispatched after the stop is visible,
   * and with a correct executor exactly the elements `0 to stopAt` start.
   *
   * An executor that ignores the stop keeps running elements after `stopAt` on that last worker
   * (they are not held), so `started` grows past `stopAt` and the test fails without hanging. The
   * waits are bounded only so that a broken executor fails instead of hanging; a timeout is
   * recorded in `problems` and fails the test.
   */
  private final class StopGate(concurrency: Int, val stopAt: Int) {
    val heldFrom: Int = stopAt - (concurrency - 1)
    require(concurrency >= 2 && heldFrom >= 0)
    private val waitSeconds = 30L
    private val inFlight = new CountDownLatch(concurrency - 1)
    private val stopperKnown = new CountDownLatch(1)
    private val stopper = new AtomicReference[Thread](null)
    val started: java.util.Set[Integer] = ConcurrentHashMap.newKeySet[Integer]()
    val problems = new ConcurrentLinkedQueue[String]()

    def task[B](i: Int)(result: => B): B = {
      started.add(i): Unit
      if (i >= heldFrom && i < stopAt) {
        inFlight.countDown()
        if (!stopperKnown.await(waitSeconds, TimeUnit.SECONDS))
          problems.add(s"element $i: element $stopAt never started"): Unit
        else {
          val t = stopper.get
          t.join(waitSeconds * 1000L)
          if (t.isAlive)
            problems.add(s"element $i: the worker of element $stopAt never ended"): Unit
        }
      } else if (i == stopAt) {
        if (!inFlight.await(waitSeconds, TimeUnit.SECONDS))
          problems.add(s"element $stopAt: the held elements were not all in flight"): Unit
        stopper.set(Thread.currentThread())
        stopperKnown.countDown()
      }
      result
    }

    def startedSet: Set[Int] = started.asScala.map(_.intValue).toSet
  }

  test("BoundedParallel: no element starts after a stop result; sequential stops exactly there") {
    val seqStarted = new AtomicInteger(0)
    val seq = BoundedParallel.run(
      (0 until 50).toVector,
      WriteConcurrency.Sequential,
      (i: Int) => i.toString
    ) { i => seqStarted.incrementAndGet(); i }(_ == 10)
    assertEquals(seq, (0 to 10).toVector.map(Some(_)) ++ Vector.fill(39)(None))
    assertEquals(seqStarted.get, 11)
    // Four workers: 0..16 run freely, 17..19 are in flight when element 20 produces the stop, and
    // 21..499 are dispatched only after the stop is visible, so none of them may start.
    val gate = new StopGate(concurrency = 4, stopAt = 20)
    val par = BoundedParallel.run((0 until 500).toVector, conc(4), (i: Int) => i.toString) { i =>
      gate.task(i)(i)
    }(_ == 20)
    assert(gate.problems.isEmpty, gate.problems.toString)
    assertEquals(gate.startedSet, (0 to 20).toSet)
    // In-flight elements finish and keep their results; every element after the stop is None.
    assertEquals(par, (0 to 20).toVector.map(Some(_)) ++ Vector.fill(479)(None))
  }

  test("BoundedParallel: a task that throws stops the run and the throwable reaches the caller") {
    val e = intercept[IllegalStateException] {
      BoundedParallel.run((0 until 100).toVector, conc(4), (i: Int) => i.toString) { i =>
        if (i == 7) throw new IllegalStateException("boom") else i
      }(_ => false)
    }
    assertEquals(e.getMessage, "boom")
  }

  // ---- fatal errors (review 07a finding 1) -------------------------------------------------------

  /**
   * The throwable of type `T` that `body` throws; fails when it returns normally (munit's
   * `intercept` does not catch fatal errors, so they are caught here explicitly).
   */
  private def thrown[T <: Throwable](body: => Any)(implicit ct: scala.reflect.ClassTag[T]): T = {
    val outcome =
      try Left(body)
      catch { case t: Throwable => Right(t) }
    outcome match {
      case Right(t: T) => t
      case Right(t) => fail(s"expected ${ct.runtimeClass.getSimpleName}, got $t")
      case Left(r) => fail(s"expected ${ct.runtimeClass.getSimpleName}, but it returned $r")
    }
  }

  test("BoundedParallel: a fatal Error in a worker reaches the caller; nothing starts after it") {
    // Four workers: 0..3 run freely, 4..6 are in flight when element 7 throws, and 8..399 are
    // dispatched only after the failure is visible, so none of them may start.
    val gate = new StopGate(concurrency = 4, stopAt = 7)
    val e = thrown[StackOverflowError] {
      BoundedParallel.run((0 until 400).toVector, conc(4), (i: Int) => i.toString) { i =>
        gate.task(i)(if (i == 7) throw new StackOverflowError("synthetic") else i)
      }(_ => false)
    }
    assertEquals(e.getMessage, "synthetic")
    assert(gate.problems.isEmpty, gate.problems.toString)
    assertEquals(gate.startedSet, (0 to 7).toSet)
  }

  /** Throws `fatal` from the put of the first item stored under a researcher in `doomed`. */
  private final class FatalStore(inner: DynamoStore, doomed: String, fatal: () => Throwable)
      extends DynamoStore {
    def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) =
      if (Item.str(item, "researcherId").contains(doomed)) throw fatal()
      else inner.putItem(t, item, c)
    def getItem(t: LogicalTable, key: Item.Item) = inner.getItem(t, key)
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, c, limit, start)
  }

  test("metrics-load: a fatal Error in a concurrent put fails the load, never a partial success") {
    val plan = metricsPlan(metricRows(40))
    Vector(WriteConcurrency.Sequential, conc(8)).foreach { c =>
      val store = new FatalStore(new InMemoryDynamoStore, rid(23), () => new LinkageError("lost"))
      // A Right here (with counts that leave out the failed items) is the defect.
      val e = thrown[LinkageError](writeMetrics(store, plan, c))
      assertEquals(e.getMessage, "lost", s"concurrency ${c.value}")
    }
  }

  test(
    "name-index-load: a fatal Error in a concurrent put fails the load, never a partial success"
  ) {
    val build = nameIndexBuild(40)
    Vector(WriteConcurrency.Sequential, conc(8)).foreach { c =>
      val store =
        new FatalStore(new InMemoryDynamoStore, rid(18), () => new InternalError("vm broke"))
      val e = thrown[InternalError](writeIndex(store, build, c))
      assertEquals(e.getMessage, "vm broke", s"concurrency ${c.value}")
    }
  }
}
