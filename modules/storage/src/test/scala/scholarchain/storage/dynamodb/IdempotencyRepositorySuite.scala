package scholarchain.storage.dynamodb

import scholarchain.core.model.{IdempotencyState, QueryExecutionMode}
import scholarchain.storage.ServicesStorageFixtures
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError

/**
 * Idempotency records (access pattern ID1): claim with put-if-absent-or-expired, live records
 * returned as Existing, completion conditional on the claimed record still being IN_PROGRESS with
 * the same request hash, lost responses told apart from races, TTL from the record's `expiresAt`,
 * and no raw Idempotency-Key anywhere in storage or in errors.
 */
class IdempotencyRepositorySuite extends munit.FunSuite {
  import ServicesStorageFixtures.*
  import StorageFixtures.{retrier, FakeClock}

  private val T = LogicalTable.Idempotency
  private val RawKey = "client-key-0001"

  private final class Env {
    val clock = new FakeClock(NowMillis)
    val dynamo = new InMemoryDynamoStore
    val scripted = new ScriptedDynamoStore(dynamo)
    private var n = 0
    val tokens: () => String = () => { n += 1; s"token-$n" }
    val repo =
      new IdempotencyRepository(scripted, retrier(), clock, IdempotencyTtlSeconds.toLong, tokens)
  }

  private def epoch(ts: String): Long = java.time.Instant.parse(ts).getEpochSecond

  private def allText(items: Vector[Item.Item]): String = items.map(_.toString).mkString("\n")

  test(
    "claim: absent is Claimed; a live record is Existing and untouched; the raw key is never stored"
  ) {
    val env = new Env
    val rec = idempotency(rawKey = RawKey)
    assertEquals(env.repo.claim(rec), Right(ClaimOutcome.Claimed))
    assertEquals(env.repo.claim(rec), Right(ClaimOutcome.Existing(rec)))
    val otherBody = idempotency(rawKey = RawKey, body = """{"question":"another"}""")
    env.repo.claim(otherBody) match {
      case Right(ClaimOutcome.Existing(existing)) =>
        assertEquals(existing, rec)
        assertNotEquals(existing.requestHash, otherBody.requestHash)
      case other => fail(s"expected Existing, got $other")
    }
    assertEquals(env.dynamo.itemCount(T), 1)
    val it = env.dynamo.items(T).head
    assertEquals(Item.str(it, "recordId"), Some(rec.recordId))
    assertEquals(Item.str(it, "recordKey"), Some("IDEMPOTENCY"))
    assertEquals(Item.long(it, "expiresAt"), Some(epoch(rec.expiresAt)))
    assert(!allText(env.dynamo.items(T)).contains(RawKey))
    assertEquals(env.repo.get(rec.recordId), Right(Some(rec)))
  }

  test(
    "claim refuses COMPLETED, over-long, already expired and malformed records before any write"
  ) {
    val env = new Env
    val rec = idempotency(rawKey = RawKey)
    val checks = Vector(
      rec.copy(state = IdempotencyState.Completed),
      idempotency(lifetimeSeconds = IdempotencyTtlSeconds.toLong + 1L),
      idempotency(createdAt = -7200L, lifetimeSeconds = 3600L),
      rec.copy(keyHash = RawKey), // a raw key where its hash belongs
      rec.copy(requestHash = "sha256:short")
    )
    checks.foreach { bad =>
      val r = env.repo.claim(bad)
      assert(r.left.exists(_.isInstanceOf[StorageError.Invalid]), s"$bad -> $r")
      assert(r.left.forall(e => !e.message.contains(RawKey)), r)
    }
    assertEquals(env.dynamo.callCount, 0)
  }

  test("an expired record is absent and can be claimed again by a new request") {
    val env = new Env
    val first = idempotency(rawKey = RawKey, lifetimeSeconds = 3600L)
    assertEquals(env.repo.claim(first), Right(ClaimOutcome.Claimed))
    env.clock.now = NowMillis + 3600L * 1000L
    assertEquals(env.repo.get(first.recordId), Right(None))
    val second = idempotency(rawKey = RawKey, createdAt = 3600L, body = """{"question":"later"}""")
    assertEquals(env.repo.claim(second), Right(ClaimOutcome.Claimed))
    assertEquals(env.repo.get(second.recordId), Right(Some(second)))
    val cond = env.scripted.puts.last._3
    assertEquals(cond.expression, "attribute_not_exists(#pk) OR #ttl <= :now")
    assertEquals(cond.values, Map(":now" -> AttrValue.n(epoch(ts(3600L)))))
  }

  test("complete: SYNC replaces the claim by its COMPLETED copy once; stale claims fail") {
    val env = new Env
    val rec = idempotency(rawKey = RawKey)
    assertEquals(env.repo.claim(rec), Right(ClaimOutcome.Claimed))
    val done = env.repo.complete(rec, None)
    assertEquals(done.map(_.state), Right(IdempotencyState.Completed))
    assertEquals(env.repo.get(rec.recordId), done.map(Some(_)))
    // The same claim cannot complete twice, and a claim with another body cannot complete it.
    assert(env.repo.complete(rec, None).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    val forged = idempotency(rawKey = RawKey, body = """{"question":"forged"}""")
    assert(env.repo.complete(
      forged,
      None
    ).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    assertEquals(env.repo.get(rec.recordId), done.map(Some(_)))
    // TTL unchanged by completion.
    assertEquals(Item.long(env.dynamo.items(T).head, "expiresAt"), Some(epoch(rec.expiresAt)))
    // A SYNC record never names a job.
    val env2 = new Env
    assert(env2.repo.claim(rec).isRight)
    assert(env2.repo.complete(rec, Some(JobA)).left.exists(_.isInstanceOf[StorageError.Invalid]))
  }

  test("complete: ASYNC needs its job ID, which must match a job ID set at claim time") {
    val env = new Env
    val rec = idempotency(rawKey = RawKey, mode = QueryExecutionMode.Async)
    assertEquals(env.repo.claim(rec), Right(ClaimOutcome.Claimed))
    assert(env.repo.complete(rec, None).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env.repo.complete(rec, Some(JobA)).map(_.jobId), Right(Some(JobA)))

    val env2 = new Env
    val withJob =
      idempotency(rawKey = "client-key-0002", mode = QueryExecutionMode.Async, jobId = Some(JobA))
    assert(env2.repo.claim(withJob).isRight)
    assert(env2.repo.complete(
      withJob,
      Some("job-other-2")
    ).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env2.repo.complete(withJob, None).map(_.jobId), Right(Some(JobA)))
  }

  test("a claim completed after its record expired and was re-claimed is CONDITION_FAILED") {
    val env = new Env
    val first = idempotency(rawKey = RawKey, lifetimeSeconds = 3600L)
    assert(env.repo.claim(first).isRight)
    env.clock.now = NowMillis + 4000L * 1000L
    val second = idempotency(rawKey = RawKey, createdAt = 4000L)
    assertEquals(env.repo.claim(second), Right(ClaimOutcome.Claimed))
    assert(env.repo.complete(first, None).left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    assertEquals(env.repo.get(second.recordId), Right(Some(second)))
  }

  test("lost responses: a retried claim or completion that was applied is reported as success") {
    val env = new Env
    val rec = idempotency(rawKey = RawKey)
    env.scripted.next(env.scripted.ApplyThenFail(StorageError.Transient("reset")))
    assertEquals(env.repo.claim(rec), Right(ClaimOutcome.Claimed))
    // A second request with the same key still sees the record as Existing (no double claim).
    assertEquals(env.repo.claim(rec), Right(ClaimOutcome.Existing(rec)))
    env.scripted.next(env.scripted.ApplyThenFail(StorageError.Transient("reset")))
    assertEquals(env.repo.complete(rec, None).map(_.state), Right(IdempotencyState.Completed))
  }

  test("a claim racing with expiry is retried once, then TRANSIENT") {
    val env = new Env
    val rec = idempotency(rawKey = RawKey)
    env.scripted.next(env.scripted.FailBefore(StorageError.ConditionFailed("raced")))
    assertEquals(env.repo.claim(rec), Right(ClaimOutcome.Claimed))
    val env2 = new Env
    env2.scripted.next(
      env2.scripted.FailBefore(StorageError.ConditionFailed("raced")),
      env2.scripted.FailBefore(StorageError.ConditionFailed("raced"))
    )
    val r = env2.repo.claim(rec)
    assert(r.left.exists(e => e.isInstanceOf[StorageError.Transient] && e.retryable), r)
    assertEquals(env2.dynamo.itemCount(T), 0)
  }

  test("get refuses malformed IDs and verifies the stored payload") {
    val env = new Env
    val rec = idempotency(rawKey = RawKey)
    assert(env.repo.claim(rec).isRight)
    val calls = env.dynamo.callCount
    assert(env.repo.get(RawKey).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env.dynamo.callCount, calls)
    val it = env.dynamo.items(T).head
    val tampered =
      it.updated("recordJson", AttrValue.S(Item.str(it, "recordJson").get.replace("SYNC", "ASYNC")))
    assert(env.dynamo.putItem(
      T,
      tampered,
      WriteCondition.AttributesEqual(Vector("state" -> AttrValue.S("IN_PROGRESS")))
    ).isRight)
    assert(env.repo.get(rec.recordId).left.exists(_.isInstanceOf[StorageError.Corrupt]))
  }

  test("the bound comes from servicesRuntime.query.idempotencyTtlSeconds") {
    val env = new Env
    val repo = IdempotencyRepository.fromConfig(env.dynamo, retrier(), env.clock, query)
    val tooLong = idempotency(lifetimeSeconds = query.idempotencyTtlSeconds.toLong + 1L)
    assert(repo.claim(tooLong).left.exists(_.message.contains(s"${query.idempotencyTtlSeconds}s")))
    intercept[IllegalArgumentException](new IdempotencyRepository(
      env.dynamo,
      retrier(),
      env.clock,
      10L
    ))
  }
}
