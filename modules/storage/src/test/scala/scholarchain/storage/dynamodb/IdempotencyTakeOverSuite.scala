package scholarchain.storage.dynamodb

import java.util.concurrent.{Callable, CyclicBarrier, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger

import scholarchain.core.ids.{ContentHash, QueryId}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{IdempotencyRecord, IdempotencyState, QueryExecutionMode}
import scholarchain.storage.ServicesStorageFixtures
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.Item.Item

/**
 * `IdempotencyRepository.takeOver(stale, next)` (access pattern ID1): single-flight hand-over of a
 * stale IN_PROGRESS record. Of any number of concurrent takeovers of the same stale record exactly
 * one is Claimed and every other sees Existing(winner); a completed record is Existing; an expired
 * or absent record is NOT_FOUND (also when it expires between the precondition and the write, or
 * retries); a lost response is recognised by the writer token, never by record equality; every
 * precondition is refused before any request; no error quotes keyHash or requestHash.
 */
class IdempotencyTakeOverSuite extends munit.FunSuite {
  import ServicesStorageFixtures.*
  import StorageFixtures.{retrier, FakeClock}

  private val T = LogicalTable.Idempotency
  private val RawKey = "client-key-0001"
  private val Lifetime = 3600L

  /** The stale record: claimed at NowMillis, its holder presumed dead. */
  private val Stale: IdempotencyRecord = idempotency(rawKey = RawKey, lifetimeSeconds = Lifetime)

  /**
   * A store whose next PutItem first runs `beforePut` (to move the clock while it is in flight).
   */
  private final class HookStore(inner: DynamoStore) extends DynamoStore {
    @volatile var beforePut: () => Unit = () => ()
    def putItem(t: LogicalTable, item: Item, c: WriteCondition): Either[StorageError, Unit] = {
      val hook = beforePut
      beforePut = () => ()
      hook()
      inner.putItem(t, item, c)
    }
    def getItem(t: LogicalTable, key: Item): Either[StorageError, Option[Item]] =
      inner.getItem(t, key)
    def query(
        t: LogicalTable,
        index: Option[String],
        c: KeyCondition,
        limit: Int,
        start: Option[Item]
    ): Either[StorageError, QueryPage] = inner.query(t, index, c, limit, start)
  }

  private final class Env {
    val clock = new FakeClock(NowMillis)
    val dynamo = new InMemoryDynamoStore
    val scripted = new ScriptedDynamoStore(dynamo)
    val hook = new HookStore(scripted)
    private val n = new AtomicInteger(0)
    def repo(prefix: String = "token"): IdempotencyRepository = {
      val tokens: () => String = () => s"$prefix-${n.incrementAndGet()}"
      new IdempotencyRepository(hook, retrier(), clock, IdempotencyTtlSeconds.toLong, tokens)
    }

    val stale: IdempotencyRecord = Stale
    def claimStale(): Unit = assertEquals(repo("claim").claim(stale), Right(ClaimOutcome.Claimed))
    def stored: Item = { assertEquals(dynamo.itemCount(T), 1); dynamo.items(T).head }
  }

  private def later(r: IdempotencyRecord, seconds: Long): IdempotencyRecord =
    r.copy(createdAt = ts(seconds))

  private def hashOf(r: IdempotencyRecord): String =
    ContentHash.ofText(CoreJson.encode(r).toOption.get)

  private def noSecretsIn(e: StorageError, r: IdempotencyRecord): Unit = {
    assert(!e.message.contains(r.keyHash), e)
    assert(!e.message.contains(r.requestHash), e)
    assert(!e.message.contains(RawKey), e)
  }

  test("a takeover replaces the stale claim by next: claimedAt moves, TTL and the rest do not") {
    val env = new Env
    env.claimStale()
    val next = later(env.stale, 120L)
    env.clock.now = NowMillis + 120L * 1000L
    assertEquals(env.repo().takeOver(env.stale, next), Right(ClaimOutcome.Claimed))
    val it = env.stored
    assertEquals(Item.str(it, "claimedAt"), Some(next.createdAt))
    assertEquals(Item.str(it, "state"), Some("IN_PROGRESS"))
    assertEquals(Item.str(it, "requestHash"), Some(env.stale.requestHash))
    assertEquals(Item.str(it, "contentHash"), Some(hashOf(next)))
    assertEquals(
      Item.long(it, "expiresAt"),
      Some(java.time.Instant.parse(env.stale.expiresAt).getEpochSecond)
    )
    assertEquals(env.repo().get(env.stale.recordId), Right(Some(next)))
    // The exact condition: state, request hash and the stale record's content hash, plus liveness
    // read at the time of the write.
    assertEquals(
      env.scripted.puts.last._3,
      WriteCondition.AttributesEqualAndLive(
        Vector(
          "state" -> AttrValue.S("IN_PROGRESS"),
          "requestHash" -> AttrValue.S(env.stale.requestHash),
          "contentHash" -> AttrValue.S(hashOf(env.stale))
        ),
        "expiresAt",
        NowMillis / 1000L + 120L
      )
    )
    // The presumed-dead holder that comes back cannot complete its stale claim; the new holder can.
    assert(env.repo().complete(env.stale, None).left.exists(
      _.isInstanceOf[StorageError.ConditionFailed]
    ))
    assertEquals(env.repo().complete(next, None).map(_.state), Right(IdempotencyState.Completed))
    // The new holder's record can itself be taken over later (a chain, not a one-off).
    val env2 = new Env
    env2.claimStale()
    assertEquals(env2.repo().takeOver(env2.stale, next), Right(ClaimOutcome.Claimed))
    assertEquals(env2.repo().takeOver(next, later(next, 600L)), Right(ClaimOutcome.Claimed))
    assertEquals(env2.repo().get(next.recordId), Right(Some(later(next, 600L))))
  }

  test("scripted interleaving: the second takeover of the same stale record is Existing(winner)") {
    val env = new Env
    env.claimStale()
    val a = later(env.stale, 100L)
    val b = later(env.stale, 101L)
    assertEquals(env.repo("a").takeOver(env.stale, a), Right(ClaimOutcome.Claimed))
    assertEquals(env.repo("b").takeOver(env.stale, b), Right(ClaimOutcome.Existing(a)))
    assertEquals(env.repo().get(env.stale.recordId), Right(Some(a)))
    // B's write never landed: the stored item is A's (A's token, A's content).
    assertEquals(Item.str(env.stored, "writerToken").map(_.startsWith("a-")), Some(true))
  }

  test(
    "two takers with the same clock reading propose identical records: one Claimed, the other " +
      "Existing even though the stored record equals its own proposal"
  ) {
    val env = new Env
    env.claimStale()
    val next = later(env.stale, 100L)
    assertEquals(env.repo("a").takeOver(env.stale, next), Right(ClaimOutcome.Claimed))
    assertEquals(env.repo("b").takeOver(env.stale, next), Right(ClaimOutcome.Existing(next)))
    // The same instance retrying the same takeover as a new call is not the owner either.
    val same = env.repo("a")
    assertEquals(same.takeOver(env.stale, next), Right(ClaimOutcome.Existing(next)))
  }

  /** Runs `takers` takeovers of the same stale record on real threads released together. */
  private def race(takers: Int, proposal: Int => IdempotencyRecord): Unit = {
    val env = new Env
    env.claimStale()
    val barrier = new CyclicBarrier(takers)
    // Every taker passes its preconditions, then all put at the same instant.
    val store = new DynamoStore {
      def putItem(t: LogicalTable, item: Item, c: WriteCondition) = {
        barrier.await(10, TimeUnit.SECONDS)
        env.scripted.putItem(t, item, c)
      }
      def getItem(t: LogicalTable, key: Item) = env.scripted.getItem(t, key)
      def query(t: LogicalTable, i: Option[String], c: KeyCondition, l: Int, s: Option[Item]) =
        env.scripted.query(t, i, c, l, s)
    }
    val repos = (0 until takers).map { i =>
      val n = new AtomicInteger(0)
      new IdempotencyRepository(
        store,
        retrier(),
        env.clock,
        IdempotencyTtlSeconds.toLong,
        () => s"taker$i-${n.incrementAndGet()}"
      )
    }
    val pool = Executors.newFixedThreadPool(takers)
    val results =
      try {
        val futures = (0 until takers).map(i =>
          pool.submit(new Callable[Either[StorageError, ClaimOutcome]] {
            def call() = repos(i).takeOver(env.stale, proposal(i))
          })
        )
        futures.map(_.get(30, TimeUnit.SECONDS))
      } finally { pool.shutdownNow(); () }
    val winners = results.zipWithIndex.collect { case (Right(ClaimOutcome.Claimed), i) => i }
    assertEquals(winners.size, 1, results)
    val winner = proposal(winners.head)
    assertEquals(env.repo().get(env.stale.recordId), Right(Some(winner)))
    assertEquals(
      Item.str(env.stored, "writerToken").map(_.startsWith(s"taker${winners.head}-")),
      Some(true)
    )
    results.zipWithIndex.filterNot(_._2 == winners.head).foreach { case (r, i) =>
      assertEquals(r, Right(ClaimOutcome.Existing(winner)), s"taker $i")
    }
    assertEquals(env.scripted.puts.size, 1 + takers) // the claim plus one put per taker
  }

  test("two concurrent takeovers (real threads, released together): one Claimed, one Existing") {
    (1 to 25).foreach(round => race(2, i => later(Stale, 100L + 10L * round + i)))
  }

  test("eight concurrent takeovers, distinct and identical proposals: exactly one Claimed") {
    (1 to 10).foreach(_ => race(8, i => later(Stale, 200L + i)))
    (1 to 10).foreach(_ => race(8, _ => later(Stale, 300L)))
  }

  test("a completed record is Existing(completed) and is left untouched") {
    val env = new Env
    env.claimStale()
    val done = env.repo().complete(env.stale, None).toOption.get
    val before = env.stored
    assertEquals(
      env.repo().takeOver(env.stale, later(env.stale, 100L)),
      Right(ClaimOutcome.Existing(done))
    )
    assertEquals(env.stored, before)
    // Also when the completion lands between another taker's takeover and this one.
    val env2 = new Env
    env2.claimStale()
    val a = later(env2.stale, 100L)
    assertEquals(env2.repo().takeOver(env2.stale, a), Right(ClaimOutcome.Claimed))
    val aDone = env2.repo().complete(a, None).toOption.get
    assertEquals(
      env2.repo().takeOver(env2.stale, later(env2.stale, 101L)),
      Right(ClaimOutcome.Existing(aDone))
    )
  }

  test("after expiry: NOT_FOUND before any request; the key can then be claimed afresh") {
    val env = new Env
    env.claimStale()
    val calls = env.dynamo.callCount
    env.clock.now = NowMillis + Lifetime * 1000L // expiresAt <= now: expired
    val r = env.repo().takeOver(env.stale, later(env.stale, 100L))
    assert(r.left.exists(_.isInstanceOf[StorageError.NotFound]), r)
    r.left.foreach(noSecretsIn(_, env.stale))
    assertEquals(env.dynamo.callCount, calls)
    val fresh = idempotency(rawKey = RawKey, createdAt = Lifetime)
    assertEquals(env.repo().claim(fresh), Right(ClaimOutcome.Claimed))
  }

  test(
    "a record that expires between the precondition and the write is NOT_FOUND and not replaced"
  ) {
    val env = new Env
    env.claimStale()
    val before = env.stored
    val expiry = NowMillis + Lifetime * 1000L
    // The first clock reading (the precondition) is one second before expiry; every later one
    // (the condition's :now, the re-read) is at expiry.
    val reads = new AtomicInteger(0)
    val ticking = new scholarchain.storage.common.Clock {
      def nowMillis(): Long = if (reads.getAndIncrement() == 0) expiry - 1000L else expiry
    }
    val repo =
      new IdempotencyRepository(env.hook, retrier(), ticking, IdempotencyTtlSeconds.toLong)
    val r = repo.takeOver(env.stale, later(env.stale, 100L))
    assert(r.left.exists(_.isInstanceOf[StorageError.NotFound]), r)
    r.left.foreach(noSecretsIn(_, env.stale))
    assertEquals(env.stored, before)
    assertEquals(env.scripted.puts.size, 2)
  }

  test("liveness is read again for each retry: expiry during the backoff is NOT_FOUND") {
    val env = new Env
    env.claimStale()
    val before = env.stored
    // Attempt 1 is not applied (TRANSIENT); the record expires before attempt 2 is sent.
    env.scripted.next(env.scripted.FailBefore(StorageError.Transient("reset")))
    env.hook.beforePut = () => env.clock.now = NowMillis + Lifetime * 1000L
    val r = env.repo().takeOver(env.stale, later(env.stale, 100L))
    assert(r.left.exists(_.isInstanceOf[StorageError.NotFound]), r)
    assertEquals(env.stored, before)
    val conds = env.scripted.puts.drop(1).map(_._3).toVector
    assertEquals(
      conds.collect { case c: WriteCondition.AttributesEqualAndLive => c.nowEpochSeconds },
      Vector(NowMillis / 1000L, NowMillis / 1000L + Lifetime)
    )
  }

  test("an absent record is NOT_FOUND after one conditional put and one read") {
    val env = new Env
    val r = env.repo().takeOver(env.stale, later(env.stale, 100L))
    assert(r.left.exists(_.isInstanceOf[StorageError.NotFound]), r)
    r.left.foreach(noSecretsIn(_, env.stale))
    assertEquals(env.dynamo.itemCount(T), 0)
    assertEquals(env.dynamo.callCount, 2)
  }

  test("lost response: a retried takeover whose first attempt was applied is Claimed") {
    val env = new Env
    env.claimStale()
    val next = later(env.stale, 100L)
    env.scripted.next(env.scripted.ApplyThenFail(StorageError.Transient("reset")))
    assertEquals(env.repo("a").takeOver(env.stale, next), Right(ClaimOutcome.Claimed))
    assertEquals(env.repo().get(env.stale.recordId), Right(Some(next)))
    // The claim, then two puts: applied-but-unacknowledged, and the retry's failed condition.
    assertEquals(env.scripted.puts.size, 3)
    // Another taker of the same stale record still loses.
    assertEquals(env.repo("b").takeOver(env.stale, next), Right(ClaimOutcome.Existing(next)))
  }

  test("lost response, but the own write has expired by the re-read: NOT_FOUND, never Claimed") {
    val env = new Env
    env.claimStale()
    val next = later(env.stale, 100L)
    env.scripted.next(env.scripted.ApplyThenFail(StorageError.Transient("reset")))
    // The applied write is followed by expiry before the retry and its re-read.
    val repo = env.repo("a")
    env.scripted.failWhen = { it =>
      if (Item.str(it, "claimedAt").contains(next.createdAt)) {
        env.clock.now = NowMillis + Lifetime * 1000L
      }
      true
    }
    val r = repo.takeOver(env.stale, next)
    assert(r.left.exists(_.isInstanceOf[StorageError.NotFound]), r)
    assertEquals(Item.str(env.stored, "writerToken").map(_.startsWith("a-")), Some(true))
  }

  test("every precondition is refused before any request, without quoting either hash") {
    val env = new Env
    val stale = env.stale
    val next = later(stale, 100L)
    val completed = stale.copy(state = IdempotencyState.Completed)
    val invalid: Vector[(String, IdempotencyRecord, IdempotencyRecord)] = Vector(
      ("null stale", null, next),
      ("null next", stale, null),
      ("invalid stale", stale.copy(requestHash = "sha256:short"), next),
      ("invalid next", stale, next.copy(keyHash = RawKey)),
      ("COMPLETED stale", completed, later(completed, 100L)),
      ("COMPLETED next", stale, next.copy(state = IdempotencyState.Completed)),
      ("other body", stale, next.copy(requestHash = ContentHash.ofText("""{"question":"x"}"""))),
      (
        "other query",
        stale,
        next.copy(queryId =
          QueryId.fromUuid(java.util.UUID.fromString("00000000-0000-4000-8000-00000000000b"))
        )
      ),
      ("longer life", stale, next.copy(expiresAt = ts(Lifetime + 60L))),
      ("shorter life", stale, next.copy(expiresAt = ts(Lifetime - 60L))),
      ("other mode", stale, next.copy(mode = QueryExecutionMode.Async)),
      (
        "other key",
        stale,
        idempotency(rawKey = "client-key-0002", lifetimeSeconds = Lifetime, createdAt = 100L)
      ),
      ("same createdAt", stale, stale),
      ("earlier createdAt", later(stale, 50L), later(stale, 10L)),
      ("createdAt at expiry", stale, later(stale, Lifetime))
    )
    invalid.foreach { case (name, s, n) =>
      val r = env.repo().takeOver(s, n)
      assert(r.left.exists(_.isInstanceOf[StorageError.Invalid]), s"$name -> $r")
      r.left.foreach(noSecretsIn(_, stale))
    }
    assertEquals(env.dynamo.callCount, 0)
    assert(env.scripted.puts.isEmpty)
  }

  test("Existing is verified: a tampered winner is CORRUPT, not served") {
    val env = new Env
    env.claimStale()
    assert(env.repo().takeOver(env.stale, later(env.stale, 100L)).isRight)
    val it = env.stored
    val tampered =
      it.updated("recordJson", AttrValue.S(Item.str(it, "recordJson").get.replace("SYNC", "ASYNC")))
    assert(env.dynamo.putItem(
      T,
      tampered,
      WriteCondition.AttributesEqual(Vector("state" -> AttrValue.S("IN_PROGRESS")))
    ).isRight)
    val r = env.repo().takeOver(env.stale, later(env.stale, 101L))
    assert(r.left.exists(_.isInstanceOf[StorageError.Corrupt]), r)
    r.left.foreach(noSecretsIn(_, env.stale))
  }
}
