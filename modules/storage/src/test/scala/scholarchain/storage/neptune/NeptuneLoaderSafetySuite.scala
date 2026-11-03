package scholarchain.storage.neptune

import java.util.concurrent.{CyclicBarrier, Executors, TimeUnit}

import scala.collection.mutable.{ArrayBuffer, Queue}

import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  ArtifactRegistryRepository,
  DynamoStore,
  InMemoryDynamoStore,
  Item,
  KeyCondition,
  LogicalTable,
  QueryPage,
  RunLedgerRepository,
  WriteCondition
}
import scholarchain.storage.s3.{InMemoryObjectStore, S3Layout}

/**
 * Failure paths of [[NeptuneLoader]]: the relationship load never runs ahead of a vertex load that
 * is not known to be submitted, and the one-graph-run-per-cluster rule is atomic.
 */
class NeptuneLoaderSafetySuite extends munit.FunSuite {
  import StorageFixtures.*

  private def input(runId: String): NeptunePlanInput =
    if (runId == GraphRun)
      NeptunePlanInput(
        GraphRun,
        sparkRunDir,
        source("graph-nodes", allNodes.map(nodeRow)),
        source(
          "graph-edges",
          Vector(authored, resolves).map(edgeRow) ++
            coauthorEdges.map(e => edgeRow(coauthorGraphEdge(e)))
        ),
        source("coauthor-edges", coauthorEdges.map(coauthorRow)),
        source("supporting-work-ids", supportingRows),
        CoauthorSource.CoauthorEdges,
        1000,
        1000
      )
    else
      NeptunePlanInput(
        runId,
        sparkRunDir,
        source(
          "graph-nodes",
          allNodes.map(n => nodeRow(n.copy(provenance = n.provenance.copy(runId = runId))))
        ),
        source("graph-edges", Vector.empty),
        source("coauthor-edges", Vector.empty),
        source("supporting-work-ids", Vector.empty),
        CoauthorSource.CoauthorEdges,
        1000,
        1000
      )

  private def plan(runId: String = GraphRun): NeptuneLoadPlan =
    NeptuneLoadPlanner.plan(input(runId)).fold(e => fail(e), identity)

  /** Fails the next `start` calls with the queued errors; records every request it forwards. */
  private final class FailingLoader(inner: InMemoryNeptuneBulkLoader) extends NeptuneBulkLoader {
    val failures: Queue[StorageError] = Queue.empty
    def start(r: BulkLoadRequest): Either[StorageError, String] =
      if (failures.nonEmpty) Left(failures.dequeue()) else inner.start(r)
    def status(id: String): Either[StorageError, LoadStatus] = inner.status(id)
  }

  /** Fails every RunLedger put whose sort key starts with `prefix` (non-retryable). */
  private final class FailingPuts(inner: DynamoStore, prefix: String) extends DynamoStore {
    def putItem(t: LogicalTable, i: Item.Item, c: WriteCondition): Either[StorageError, Unit] =
      if (t == LogicalTable.RunLedger && Item.str(i, "recordKey").exists(_.startsWith(prefix)))
        Left(StorageError.Invalid(s"injected failure for $prefix"))
      else inner.putItem(t, i, c)
    def getItem(t: LogicalTable, k: Item.Item): Either[StorageError, Option[Item.Item]] =
      inner.getItem(t, k)
    def query(
        t: LogicalTable,
        i: Option[String],
        c: KeyCondition,
        l: Int,
        s: Option[Item.Item]
    ): Either[StorageError, QueryPage] = inner.query(t, i, c, l, s)
  }

  private final class Env(ledgerStore: DynamoStore => DynamoStore = identity) {
    val objects = new InMemoryObjectStore(buckets)
    val dynamo = new InMemoryDynamoStore
    val bulk = new InMemoryNeptuneBulkLoader(64)
    val failing = new FailingLoader(bulk)
    val ledger = new RunLedgerRepository(dynamo, retrier())
    def loader(store: DynamoStore = ledgerStore(dynamo), cluster: String = "test-cluster") =
      new NeptuneLoader(
        objects,
        new S3Layout(storageConfig),
        new RunLedgerRepository(store, retrier()),
        new ArtifactRegistryRepository(store, retrier()),
        failing,
        cluster,
        neptuneConfig,
        "us-east-1"
      )
    def relationshipRequests: Vector[BulkLoadRequest] =
      bulk.submitted.filter(_.source.endsWith("/relationships/"))
    def claimedTargets: Vector[String] =
      ledger.loadClaims(GraphRun, 10).fold(e => fail(e.toString), identity).map(_.target)
  }

  test(
    "a failed vertex start holds the relationship load on every rerun; its claim is not consumed"
  ) {
    val env = new Env
    val p = plan()
    assert(p.relationshipFiles.nonEmpty && p.nodeFiles.nonEmpty)
    // The loader queue is full when the vertex load is submitted: the claim is taken, no job.
    env.failing.failures.enqueue(StorageError.Throttled("loader queue is full"))
    assert(env.loader().execute(p).left.exists(_.isInstanceOf[StorageError.Throttled]))
    assertEquals(env.bulk.submitted, Vector.empty)
    (1 to 2).foreach { attempt =>
      val rerun = env.loader().execute(p).fold(e => fail(e.toString), identity)
      assert(
        rerun.vertexLoad.isInstanceOf[LoadStep.ClaimedWithoutSubmission],
        s"rerun $attempt: ${rerun.vertexLoad}"
      )
      assert(
        rerun.relationshipLoad.isInstanceOf[LoadStep.HeldForVertices],
        s"rerun $attempt: ${rerun.relationshipLoad}"
      )
      assert(rerun.operatorActionRequired)
    }
    // Zero relationship submissions, and the relationship claim is still free.
    assertEquals(env.relationshipRequests, Vector.empty)
    assertEquals(env.bulk.submitted, Vector.empty)
    assertEquals(env.claimedTargets, Vector("neptune-vertices"))
  }

  test(
    "a vertex job started without a recorded submission also holds relationships (no dependency-free load)"
  ) {
    // The vertex job is accepted by Neptune, but recording the submission fails.
    val env = new Env(store => new FailingPuts(store, "SUBMIT#neptune-vertices#"))
    val p = plan()
    assert(env.loader().execute(p).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env.bulk.submitted.size, 1)
    val rerun = env.loader(store = env.dynamo).execute(p).fold(e => fail(e.toString), identity)
    assert(rerun.vertexLoad.isInstanceOf[LoadStep.ClaimedWithoutSubmission], rerun.toString)
    assert(rerun.relationshipLoad.isInstanceOf[LoadStep.HeldForVertices], rerun.toString)
    assertEquals(env.relationshipRequests, Vector.empty)
    assertEquals(env.claimedTargets, Vector("neptune-vertices"))
  }

  test("after a normal vertex submission, relationships are submitted with the vertex dependency") {
    val env = new Env
    val ex = env.loader().execute(plan()).fold(e => fail(e.toString), identity)
    val vertexId = ex.vertexLoad match {
      case LoadStep.Submitted(id) => id
      case o => fail(o.toString)
    }
    assertEquals(env.relationshipRequests.map(_.dependencies), Vector(Vector(vertexId)))
    assert(!ex.operatorActionRequired)
  }

  /**
   * Runs `hook` once, during the first ArtifactRegistry call of this store: a read is answered
   * before the hook runs and a write is applied after it, so the hook's work lands exactly in the
   * window between this loader's check and its write.
   */
  private final class Interleaving(inner: DynamoStore) extends DynamoStore {
    var hook: () => Unit = () => ()
    private var fired = false
    private def fire(t: LogicalTable): Unit =
      if (!fired && t == LogicalTable.ArtifactRegistry) { fired = true; hook() }
    def putItem(t: LogicalTable, i: Item.Item, c: WriteCondition): Either[StorageError, Unit] = {
      fire(t); inner.putItem(t, i, c)
    }
    def getItem(t: LogicalTable, k: Item.Item): Either[StorageError, Option[Item.Item]] = {
      val r = inner.getItem(t, k); fire(t); r
    }
    def query(
        t: LogicalTable,
        i: Option[String],
        c: KeyCondition,
        l: Int,
        s: Option[Item.Item]
    ): Either[StorageError, QueryPage] = {
      val r = inner.query(t, i, c, l, s); fire(t); r
    }
  }

  test("two graph runs racing for one cluster: exactly one takes the lock and submits") {
    val env = new Env
    val a = plan(GraphRun)
    val b = plan(OtherRun)
    val racing = new Interleaving(env.dynamo)
    var resultB: Option[Either[StorageError, LoadExecution]] = None
    racing.hook = () => resultB = Some(env.loader(store = env.dynamo).execute(b))
    val resultA = env.loader(store = racing).execute(a)
    // Run B entered between run A's lock check and its write; B holds the cluster, A is refused.
    assert(resultB.exists(_.isRight), resultB.toString)
    assert(resultA.left.exists(_.isInstanceOf[StorageError.Conflict]), resultA.toString)
    assert(resultA.left.exists(_.message.contains(OtherRun)), resultA.toString)
    assert(env.bulk.submitted.nonEmpty)
    assert(env.bulk.submitted.forall(_.source.contains(s"run=$OtherRun/")), env.bulk.submitted)
    // The lock item names run B; a rerun of B is still allowed (same run, Unchanged).
    val registry = new ArtifactRegistryRepository(env.dynamo, retrier())
    assertEquals(
      registry.get("neptune-graph/test-cluster", "CURRENT").map(_.map(_.runId)),
      Right(Some(OtherRun))
    )
    assert(env.loader().execute(b).isRight)
    assert(env.loader().execute(a).left.exists(_.isInstanceOf[StorageError.Conflict]))
    // Another cluster is independent.
    assert(env.loader(cluster = "other-cluster").execute(a).isRight)
  }

  test("concurrent loaders of two runs on threads: one winner per cluster, every time") {
    val pool = Executors.newFixedThreadPool(2)
    try
      (1 to 10).foreach { round =>
        val env = new Env
        val plans = Vector(plan(GraphRun), plan(OtherRun))
        val barrier = new CyclicBarrier(2)
        val results = ArrayBuffer.empty[Either[StorageError, LoadExecution]]
        val futures = plans.map(p =>
          pool.submit(new Runnable {
            def run(): Unit = {
              barrier.await(10, TimeUnit.SECONDS)
              val r = env.loader().execute(p)
              results.synchronized { results += r; () }
            }
          })
        )
        futures.foreach(_.get(30, TimeUnit.SECONDS))
        assertEquals(results.count(_.isRight), 1, s"round $round: $results")
        assertEquals(
          results.count(_.left.exists(_.isInstanceOf[StorageError.Conflict])),
          1,
          s"round $round"
        )
        val runs =
          env.bulk.submitted.map(r => if (r.source.contains(GraphRun)) GraphRun else OtherRun)
        assertEquals(runs.distinct.size, 1, s"round $round: ${env.bulk.submitted}")
      }
    finally { pool.shutdownNow(); () }
  }
}
