package scholarchain.storage.dynamodb

import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError

/**
 * RunLedger embedding records: conditional, immutable writes; the versioned budget item; and the
 * access patterns RL6 (summary and per-unit attempts), RL7 (claim, sent, done) and RL8 (budget),
 * each read against distractor data of another run and another unit.
 */
class EmbeddingLedgerSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val W1 = "ewk-" + "1" * 64
  private val W2 = "ewk-" + "2" * 64

  private def env(token: () => String = () => java.util.UUID.randomUUID().toString) = {
    val store = new InMemoryDynamoStore
    val clock = new FakeClock(5000L)
    (store, new EmbeddingLedgerRepository(store, retrier(), clock, token))
  }

  private def attempt(run: String, work: String, rc: Int, retry: Boolean = true) =
    EmbeddingAttempt(
      run,
      work,
      "chunk-x",
      "researcher-profile-v1",
      rc,
      "TRANSIENT_FAILURE",
      retry,
      "throttled",
      s"m-$rc",
      s"h-$rc"
    )

  test("RL7: claim, sent and done are immutable conditional writes; repeats are Unchanged") {
    val (store, l) = env()
    assertEquals(
      l.claim(GraphRun, W1, "researcher-profile-v1", "chunk-1", "sha256:" + "a" * 64, "m-v1"),
      Right(WriteOutcome.Created)
    )
    assertEquals(
      l.claim(GraphRun, W1, "researcher-profile-v1", "chunk-1", "sha256:" + "a" * 64, "m-v1"),
      Right(WriteOutcome.Unchanged)
    )
    // The same key with other content is a CONFLICT, never an overwrite.
    assert(l.claim(
      GraphRun,
      W1,
      "researcher-profile-v1",
      "chunk-1",
      "sha256:" + "b" * 64,
      "m-v1"
    ).left.exists(
      _.isInstanceOf[StorageError.Conflict]
    ))
    // Distractors: the same work in another run, another work in this run.
    l.claim(OtherRun, W2, "researcher-profile-v1", "chunk-2", "sha256:" + "a" * 64, "m-v1")
    assertEquals(
      (l.claimed(GraphRun, W1), l.claimed(GraphRun, W2), l.claimed(OtherRun, W1)),
      (Right(true), Right(false), Right(false))
    )
    assertEquals(l.recordSent(GraphRun, W1, "msg-1"), Right(WriteOutcome.Created))
    // A resend records nothing new: the first message ID is kept.
    assertEquals(l.recordSent(GraphRun, W1, "msg-2"), Right(WriteOutcome.Unchanged))
    assertEquals(l.sent(GraphRun, W1), Right(true))
    assertEquals(l.sent(OtherRun, W1), Right(false))
    val done = EmbeddingDone(
      GraphRun,
      W1,
      "chunk-1",
      "researcher-profile-v1",
      "sha256:" + "a" * 64,
      "m-v1",
      EmbeddingOutcome.Written,
      1
    )
    assertEquals(l.recordDone(done), Right(WriteOutcome.Created))
    // A duplicate delivery that found the vector unchanged keeps the first outcome.
    assertEquals(
      l.recordDone(done.copy(outcome = EmbeddingOutcome.Unchanged, receiveCount = 2)),
      Right(WriteOutcome.Unchanged)
    )
    assertEquals(l.done(GraphRun, W1), Right(Some(EmbeddingOutcome.Written)))
    assertEquals(l.done(GraphRun, W2), Right(None))
    assert(l.recordDone(done.copy(outcome = "MAYBE")).isLeft)
    assert(l.claim(
      "not-a-run",
      W1,
      "i",
      "c",
      "h",
      "m"
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    val sentItem = store.items(LogicalTable.RunLedger).find(i =>
      Item.str(i, "recordKey").contains(s"EMB#SENT#$W1")
    ).get
    assertEquals(Item.str(sentItem, "messageId"), Some("msg-1"))
  }

  test("RL8: the run budget is created once, version-replaced, bounded, and shared") {
    val (store, l) = env()
    assertEquals(l.reserve(GraphRun, 3, 5L), Right(BudgetOutcome.Reserved(3L, 5L)))
    assertEquals(l.reserve(GraphRun, 3, 5L), Right(BudgetOutcome.Exhausted(3L, 5L)))
    assertEquals(l.reserve(GraphRun, 2, 5L), Right(BudgetOutcome.Reserved(5L, 5L)))
    assertEquals(l.reserve(OtherRun, 5, 5L), Right(BudgetOutcome.Reserved(5L, 5L)))
    assertEquals(l.budget(GraphRun), Right(Some((5L, 5L))))
    assert(l.reserve(GraphRun, 1, 9L).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assert(l.reserve(GraphRun, 0, 5L).isLeft)
    // Only the budget item is mutable: every other EMB# record is put-if-absent.
    assertEquals(TableDesigns.RunLedger.mutableItems, Vector("HEAD", "EMB#BUDGET"))
    val budgetItem = store.items(LogicalTable.RunLedger).find(i =>
      Item.str(i, "recordKey").contains("EMB#BUDGET") && Item.str(i, "runId").contains(GraphRun)
    ).get
    assertEquals(Item.long(budgetItem, "version"), Some(2L))
  }

  test("RL8: a lost race re-reads and retries; a lost response is recognized by the writer token") {
    val tokens = Iterator.from(1).map(i => s"t$i")
    val (store, l) = env(() => tokens.next())
    l.reserve(GraphRun, 1, 10L)
    // Another enqueuer moves the budget between this caller's read and write.
    val racing = new DynamoStore {
      private var raced = false
      def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) = {
        if (!raced) {
          raced = true
          store.putItem(
            t,
            item ++ Map(
              "reserved" -> AttrValue.n(3),
              "version" -> AttrValue.n(2),
              "writerToken" -> AttrValue.S("other")
            ),
            c
          ): Unit
        }
        store.putItem(t, item, c)
      }
      def getItem(t: LogicalTable, k: Item.Item) = store.getItem(t, k)
      def query(t: LogicalTable, i: Option[String], c: KeyCondition, n: Int, s: Option[Item.Item]) =
        store.query(t, i, c, n, s)
    }
    val l2 =
      new EmbeddingLedgerRepository(racing, retrier(), new FakeClock(0L), () => tokens.next())
    assertEquals(l2.reserve(GraphRun, 2, 10L), Right(BudgetOutcome.Reserved(5L, 10L)))
    // A write that was applied but whose response was lost: the retry sees ConditionFailed, re-reads,
    // finds its own token, and does not reserve twice.
    val lossy = new DynamoStore {
      private var lost = false
      def putItem(t: LogicalTable, item: Item.Item, c: WriteCondition) = {
        val r = store.putItem(t, item, c)
        if (!lost && r.isRight) { lost = true; Left(StorageError.Transient("connection reset")) }
        else r
      }
      def getItem(t: LogicalTable, k: Item.Item) = store.getItem(t, k)
      def query(t: LogicalTable, i: Option[String], c: KeyCondition, n: Int, s: Option[Item.Item]) =
        store.query(t, i, c, n, s)
    }
    val l3 = new EmbeddingLedgerRepository(lossy, retrier(), new FakeClock(0L), () => tokens.next())
    assertEquals(l3.reserve(GraphRun, 1, 10L), Right(BudgetOutcome.Reserved(6L, 10L)))
    assertEquals(l.budget(GraphRun), Right(Some((6L, 10L))))
  }

  test("RL6: per-unit attempts (retry history) and the run summary, against distractors") {
    val (_, l) = env()
    (1 to 3).foreach(rc => l.recordAttempt(attempt(GraphRun, W1, rc)))
    l.recordAttempt(attempt(GraphRun, W1, 3)) // the same attempt again: Unchanged, not a fourth
    l.recordAttempt(attempt(GraphRun, W2, 1, retry = false))
    l.recordAttempt(attempt(OtherRun, W1, 1))
    assertEquals(
      l.attempts(GraphRun, W1, 10),
      Right(Vector(
        (1, "TRANSIENT_FAILURE", true),
        (2, "TRANSIENT_FAILURE", true),
        (3, "TRANSIENT_FAILURE", true)
      ))
    )
    assertEquals(l.attempts(GraphRun, W2, 10).map(_.size), Right(1))
    l.claim(GraphRun, W1, "researcher-profile-v1", "chunk-1", "sha256:" + "a" * 64, "m-v1")
    l.claim(GraphRun, W2, "researcher-profile-v1", "chunk-2", "sha256:" + "b" * 64, "m-v1")
    l.recordSent(GraphRun, W1, "msg-1")
    l.reserve(GraphRun, 2, 10L)
    l.recordDeadLetter(EmbeddingDeadLetter(
      GraphRun,
      W1,
      "TRANSIENT_FAILURE",
      "last receive",
      3,
      DeadLetterRoute.Redrive
    ))
    l.recordDeadLetter(EmbeddingDeadLetter(
      GraphRun,
      W2,
      "EMBED_REJECTED",
      "too long",
      1,
      DeadLetterRoute.Moved
    ))
    l.recordDone(EmbeddingDone(
      OtherRun,
      W1,
      "chunk-1",
      "researcher-profile-v1",
      "sha256:" + "a" * 64,
      "m-v1",
      EmbeddingOutcome.Written,
      1
    ))
    val s = l.summary(GraphRun, 100).fold(e => fail(e.toString), identity)
    assertEquals((s.claimed, s.sent, s.doneTotal), (2, 1, 0))
    assertEquals((s.failedAttempts, s.retryableAttempts), (4, 3))
    assertEquals(s.deadLettered, Map(DeadLetterRoute.Redrive -> 1, DeadLetterRoute.Moved -> 1))
    assertEquals((s.budgetReserved, s.budgetCap, s.truncated), (2L, 10L, false))
    // The read is bounded: fewer items than exist is reported as truncated.
    assertEquals(l.summary(GraphRun, 3).map(_.truncated), Right(true))
    val other = l.summary(OtherRun, 100).toOption.get
    assertEquals((other.done, other.failedAttempts), (Map(EmbeddingOutcome.Written -> 1), 1))
  }
}
