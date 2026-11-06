package scholarchain.storage.dynamodb

import scholarchain.core.ids.ContentHash
import scholarchain.core.model.{QueryJobError, QueryJobState}
import scholarchain.storage.ServicesStorageFixtures
import scholarchain.storage.StorageFixtures
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.AttrValue.S

/**
 * QueryJob ledger (access pattern QJ1): put-if-absent creation, payload-hash-verified reads,
 * transitions validated by `core` `QueryJob.checkTransition` and conditional on the stored version
 * and content hash, lost races and lost responses told apart, and the numeric TTL derived from the
 * job's `updatedAt` and `servicesRuntime.query.jobTtlSeconds`.
 */
class QueryJobLedgerSuite extends munit.FunSuite {
  import ServicesStorageFixtures.*
  import StorageFixtures.{retrier, FakeClock}

  private val T = LogicalTable.QueryJob

  private final class Env {
    val clock = new FakeClock(NowMillis)
    val dynamo = new InMemoryDynamoStore
    val scripted = new ScriptedDynamoStore(dynamo)
    private var n = 0
    val tokens: () => String = () => { n += 1; s"token-$n" }
    val ledger =
      new QueryJobLedgerRepository(scripted, retrier(), clock, JobTtlSeconds.toLong, tokens)
    def item: Item.Item = dynamo.items(T).head
  }

  private def epoch(ts: String): Long = java.time.Instant.parse(ts).getEpochSecond

  test("create writes a QUEUED job once: identical again is Unchanged, different is CONFLICT") {
    val env = new Env
    val job = queued()
    assertEquals(env.ledger.create(job), Right(WriteOutcome.Created))
    assertEquals(env.ledger.create(job), Right(WriteOutcome.Unchanged))
    val other = queued(at = ts(5))
    assert(env.ledger.create(other).left.exists(_.isInstanceOf[StorageError.Conflict]))
    assertEquals(env.dynamo.itemCount(T), 1)
    assertEquals(env.ledger.get(JobA), Right(Some(job)))
    // Item attributes: key, state, numeric version and TTL from updatedAt + jobTtlSeconds.
    val it = env.item
    assertEquals(Item.str(it, "recordKey"), Some("JOB"))
    assertEquals(Item.str(it, "state"), Some("QUEUED"))
    assertEquals(Item.long(it, "version"), Some(0L))
    assertEquals(Item.long(it, "expiresAt"), Some(epoch(job.updatedAt) + 604800L))
  }

  test("create refuses invalid and non-new jobs before any request") {
    val env = new Env
    val job = queued()
    val running = job.start(ts(1))
    assert(env.ledger.create(running).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(env.ledger.create(job.copy(attempt =
      2
    )).left.exists(_.isInstanceOf[StorageError.Invalid]))
    assert(env.ledger.create(job.copy(version =
      1L
    )).left.exists(_.isInstanceOf[StorageError.Invalid]))
    val noHash = env.ledger.create(job.copy(questionHash = "not-a-hash"))
    assert(noHash.left.exists(e =>
      e.isInstanceOf[StorageError.Invalid] && e.message.contains("questionHash")
    ))
    assert(env.ledger.create(null).isLeft)
    assertEquals(env.dynamo.callCount, 0)
  }

  test("get verifies the stored payload hash, the job ID and the version attribute") {
    val env = new Env
    val job = queued()
    assert(env.ledger.create(job).isRight)
    val tampered =
      env.item.updated(
        "jobJson",
        S(env.item("jobJson").asInstanceOf[S].value.replace("QUEUED", "RUNNING"))
      )
    assert(env.dynamo.putItem(
      T,
      tampered,
      WriteCondition.AttributesEqual(Vector("version" -> AttrValue.n(0L)))
    ).isRight)
    assert(env.ledger.get(JobA).left.exists(_.isInstanceOf[StorageError.Corrupt]))

    val env2 = new Env
    assert(env2.ledger.create(job).isRight)
    val wrongVersion = env2.item.updated("version", AttrValue.n(7L))
    assert(env2.dynamo.putItem(
      T,
      wrongVersion,
      WriteCondition.AttributesEqual(Vector("version" -> AttrValue.n(0L)))
    ).isRight)
    assert(env2.ledger.get(JobA).left.exists(_.isInstanceOf[StorageError.Corrupt]))

    assertEquals(env.ledger.get("job-absent"), Right(None))
    val before = env.dynamo.callCount
    assert(env.ledger.get("not a job id").left.exists(_.isInstanceOf[StorageError.Invalid]))
    assertEquals(env.dynamo.callCount, before)
  }

  test("transitions follow the core rules; each one bumps the version and refreshes the TTL") {
    val env = new Env
    val q = queued()
    assert(env.ledger.create(q).isRight)
    val running = q.start(ts(10))
    assertEquals(env.ledger.transition(q, running), Right(running))
    val progressed = running.progress("planning", ts(20))
    assertEquals(env.ledger.transition(running, progressed), Right(progressed))
    val done = progressed.succeed(ts(30))
    assertEquals(env.ledger.transition(progressed, done), Right(done))
    assertEquals(env.ledger.get(JobA), Right(Some(done)))
    assertEquals(Item.long(env.item, "version"), Some(3L))
    assertEquals(Item.str(env.item, "state"), Some("SUCCEEDED"))
    assertEquals(Item.long(env.item, "expiresAt"), Some(epoch(ts(30)) + 604800L))
    // A terminal job has no successor.
    val again = done.copy(version = 4L, updatedAt = ts(40))
    assert(env.ledger.transition(done, again).left.exists(e =>
      e.isInstanceOf[StorageError.Invalid] && e.message.contains("INVALID_TRANSITION")
    ))
  }

  test("a disallowed or inconsistent transition is INVALID_REQUEST and writes nothing") {
    val env = new Env
    val q = queued()
    assert(env.ledger.create(q).isRight)
    val writes = env.dynamo.writeCount
    val skip = q.copy(
      state = QueryJobState.Succeeded,
      startedAt = Some(ts(1)),
      finishedAt = Some(ts(2)),
      updatedAt = ts(2),
      version = 1L
    )
    val r = env.ledger.transition(q, skip)
    assert(r.left.exists(e => e.message.contains("next.state=INVALID_TRANSITION")), r)
    val noBump = q.start(ts(1)).copy(version = 0L)
    assert(env.ledger.transition(
      q,
      noBump
    ).left.exists(_.message.contains("next.version=INCONSISTENT")))
    val failNoError = q.start(ts(1))
    val failed = failNoError.fail(QueryJobError("TIMEOUT", "The workflow timed out.", true), ts(2))
    assert(env.ledger.transition(q, failed).left.exists(_.message.contains("INVALID_TRANSITION")))
    assertEquals(env.dynamo.writeCount, writes)
    assertEquals(env.ledger.get(JobA), Right(Some(q)))
  }

  test("a lost race is CONDITION_FAILED: of two workers starting one job, exactly one wins") {
    val env = new Env
    val q = queued()
    assert(env.ledger.create(q).isRight)
    val first = q.start(ts(10))
    val second = q.start(ts(11))
    assertEquals(env.ledger.transition(q, first), Right(first))
    val lost = env.ledger.transition(q, second)
    assert(lost.left.exists(_.isInstanceOf[StorageError.ConditionFailed]), lost)
    assertEquals(env.ledger.get(JobA), Right(Some(first)))
  }

  test("a current record with the right version but other content cannot overwrite") {
    val env = new Env
    val q = queued()
    assert(env.ledger.create(q).isRight)
    val forged = q.copy(questionHash = ContentHash.ofText("another question"))
    val r = env.ledger.transition(forged, forged.start(ts(10)))
    assert(r.left.exists(_.isInstanceOf[StorageError.ConditionFailed]), r)
    assertEquals(env.ledger.get(JobA), Right(Some(q)))
  }

  test("a retried transition whose first attempt was applied (lost response) succeeds once") {
    val env = new Env
    val q = queued()
    assert(env.ledger.create(q).isRight)
    val running = q.start(ts(10))
    env.scripted.next(env.scripted.ApplyThenFail(StorageError.Transient("connection reset")))
    assertEquals(env.ledger.transition(q, running), Right(running))
    assertEquals(env.ledger.get(JobA), Right(Some(running)))
    // The retry was a conditional put that failed; the token re-read told it apart from a race.
    val conditions = env.scripted.puts.drop(1).map(_._3)
    assertEquals(conditions.size, 2)
    assert(conditions.forall(_.isInstanceOf[WriteCondition.AttributesEqual]))
  }

  test("an expired job is absent; the TTL bound comes from configuration") {
    val env = new Env
    assert(env.ledger.create(queued()).isRight)
    env.clock.now = NowMillis + 604800L * 1000L
    assertEquals(env.ledger.get(JobA), Right(None))
    val fromConfig = QueryJobLedgerRepository.fromConfig(env.dynamo, retrier(), env.clock, query)
    val other = queued(jobId = "job-other-1", at = ts(0))
    assert(fromConfig.create(other).isRight)
    val stored = env.dynamo.items(T).find(Item.str(_, "jobId").contains("job-other-1")).get
    assertEquals(Item.long(stored, "expiresAt"), Some(epoch(ts(0)) + query.jobTtlSeconds.toLong))
    intercept[IllegalArgumentException](new QueryJobLedgerRepository(
      env.dynamo,
      retrier(),
      env.clock,
      60L
    ))
  }

  test("the job table is mutable only for the JOB item and never accepts unconditional writes") {
    val design = TableDesigns.QueryJob
    assertEquals(design.mutableItems, Vector("JOB"))
    assertEquals(design.ttlAttribute, Some("expiresAt"))
    val store = new InMemoryDynamoStore
    val other = Map[String, AttrValue](
      "jobId" -> S(JobA),
      "recordKey" -> S("OTHER"),
      "version" -> AttrValue.n(0L)
    )
    assert(store.putItem(
      T,
      other,
      WriteCondition.AttributesEqual(Vector("version" -> AttrValue.n(0L)))
    ).left.exists(
      _.isInstanceOf[StorageError.Invalid]
    ))
  }
}
