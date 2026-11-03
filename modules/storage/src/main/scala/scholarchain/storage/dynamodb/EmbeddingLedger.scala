package scholarchain.storage.dynamodb

import scholarchain.core.ids.{ContentHash, Hashing, RunId}
import scholarchain.storage.common.{Clock, Retrier, StorageError}
import scholarchain.storage.dynamodb.AttrValue.{Bool, S}
import scholarchain.storage.dynamodb.Item.Item

/** Result of reserving enqueue slots in a run's embedding budget. */
sealed abstract class BudgetOutcome extends Product with Serializable
object BudgetOutcome {

  /** `n` slots reserved; `reserved` is the run's total after the reservation. */
  final case class Reserved(reserved: Long, cap: Long) extends BudgetOutcome

  /** Not enough slots left; nothing was reserved. */
  final case class Exhausted(reserved: Long, cap: Long) extends BudgetOutcome
}

/** How a unit of work ended (EMB#DONE). */
object EmbeddingOutcome {

  /** A new vector was embedded and written. */
  val Written = "WRITTEN"

  /** The key already held this text, model and metadata: nothing written, nothing embedded. */
  val Unchanged = "UNCHANGED"

  /**
   * The key held this text under this model with another run's metadata: the stored vector was put
   * again with this run's metadata (run, text pointer, community, window, facets), not re-embedded.
   */
  val MetadataRefreshed = "METADATA_REFRESHED"
  val values: Set[String] = Set(Written, Unchanged, MetadataRefreshed)
}

/** How a message reached the dead-letter queue (EMB#DLQ). */
object DeadLetterRoute {

  /** The worker sent it to the DLQ and deleted it from the queue (permanent failure). */
  val Moved = "MOVED"

  /** It failed on its last allowed receive; SQS redrives it on the next receive. */
  val Redrive = "REDRIVE"
}

/** One failed processing attempt of a received message. */
final case class EmbeddingAttempt(
    runId: String,
    workId: String,
    chunkId: String,
    indexName: String,
    receiveCount: Int,
    code: String,
    retryable: Boolean,
    detail: String,
    messageId: String,
    receiptHandle: String
)

/**
 * A unit of work that finished: its vector is stored with this text and model. `receiveCount` is
 * the SQS receive count of the message that finished it, or 0 when no message was involved (a
 * metadata refresh by the enqueuer or the direct loader).
 */
final case class EmbeddingDone(
    runId: String,
    workId: String,
    chunkId: String,
    indexName: String,
    textHash: String,
    modelVersion: String,
    outcome: String,
    receiveCount: Int
)

/**
 * A message that went (or will go) to the dead-letter queue. `recordKey` is the work ID when the
 * message parsed, otherwise `body-<sha256 of the body>`.
 */
final case class EmbeddingDeadLetter(
    runId: String,
    recordKey: String,
    code: String,
    detail: String,
    receiveCount: Int,
    route: String
)

/** Aggregate of one run's embedding records (bounded read; `truncated` when more exist). */
final case class EmbeddingRunSummary(
    runId: String,
    claimed: Int,
    sent: Int,
    done: Map[String, Int],
    failedAttempts: Int,
    retryableAttempts: Int,
    deadLettered: Map[String, Int],
    budgetReserved: Long,
    budgetCap: Long,
    truncated: Boolean
) {
  def doneTotal: Int = done.values.sum
}

/**
 * Embedding records in the RunLedger table (partition `runId`, the run that produced the text
 * units), all written with conditional puts:
 *   - `EMB#CLAIM#<workId>` (immutable): the unit was accepted into the queue for this run;
 *   - `EMB#SENT#<workId>` (immutable): its message was sent (first message ID kept);
 *   - `EMB#BUDGET` (mutable, optimistic version + writer token): enqueue slots reserved for the run
 *     and the cap;
 *   - `EMB#ATTEMPT#<workId>#<receiveCount:4>#<delivery hash 16>` (immutable): one failed attempt,
 *     with its error code and whether it is retried; the per-unit retry count is the number of
 *     these;
 *   - `EMB#DONE#<workId>` (immutable): the vector is stored, with outcome WRITTEN, UNCHANGED or
 *     METADATA_REFRESHED ([[EmbeddingOutcome]]); the first outcome is kept (a duplicate delivery
 *     finds it and only deletes its message). Metadata refreshes by the enqueuer and the direct
 *     loader are recorded here too, with receive count 0;
 *   - `EMB#DLQ#<recordKey>` (immutable): the unit was dead-lettered, and how.
 * Access patterns RL6 (begins_with `EMB#` of a run: [[summary]]; begins_with
 * `EMB#ATTEMPT#<workId>#`: [[attempts]]), RL7 (GetItem of claim, sent, done) and RL8 (GetItem and
 * versioned put of the budget item).
 */
final class EmbeddingLedgerRepository(
    store: DynamoStore,
    retrier: Retrier,
    clock: Clock,
    newToken: () => String = () => java.util.UUID.randomUUID().toString
) {
  private val T = LogicalTable.RunLedger
  val BudgetKey = "EMB#BUDGET"
  val MaxDetailChars = 1000

  private def key(runId: String, recordKey: String): Item =
    Map("runId" -> S(runId), "recordKey" -> S(recordKey))

  private def checkRun(runId: String): Either[StorageError, Unit] =
    if (RunId.isValid(runId)) Right(())
    else Left(StorageError.Invalid(s"malformed run ID '$runId'"))

  private def put(item: Item, hashParts: Vector[String]): Either[StorageError, WriteOutcome] =
    ImmutableWrites.put(
      store,
      retrier,
      T,
      item +
        (ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(hashParts.mkString("\u0000"))))
    )

  private def exists(runId: String, recordKey: String): Either[StorageError, Option[Item]] =
    checkRun(runId).flatMap(_ => retrier.run(_ => store.getItem(T, key(runId, recordKey))).result)

  private def clip(s: String): String =
    if (s == null) "" else if (s.length <= MaxDetailChars) s else s.take(MaxDetailChars)

  def claim(
      runId: String,
      workId: String,
      indexName: String,
      chunkId: String,
      textHash: String,
      modelVersion: String
  ): Either[StorageError, WriteOutcome] =
    checkRun(runId).flatMap { _ =>
      put(
        key(runId, s"EMB#CLAIM#$workId") ++ Map(
          "workId" -> S(workId),
          "indexName" -> S(indexName),
          "chunkId" -> S(chunkId),
          "textHash" -> S(textHash),
          "modelVersion" -> S(modelVersion)
        ),
        Vector("CLAIM", runId, workId, indexName, chunkId, textHash, modelVersion)
      )
    }

  def claimed(runId: String, workId: String): Either[StorageError, Boolean] =
    exists(runId, s"EMB#CLAIM#$workId").map(_.isDefined)

  /** Records the send; a resend of the same work is Unchanged and keeps the first message ID. */
  def recordSent(
      runId: String,
      workId: String,
      messageId: String
  ): Either[StorageError, WriteOutcome] =
    checkRun(runId).flatMap { _ =>
      put(
        key(runId, s"EMB#SENT#$workId") ++ Map(
          "workId" -> S(workId),
          "messageId" -> S(messageId),
          "sentAt" -> AttrValue.n(clock.nowMillis())
        ),
        Vector("SENT", runId, workId)
      )
    }

  def sent(runId: String, workId: String): Either[StorageError, Boolean] =
    exists(runId, s"EMB#SENT#$workId").map(_.isDefined)

  /**
   * Reserves `n` enqueue slots of the run's budget `cap`. The budget item is created on first use
   * and then replaced only under its version (optimistic concurrency, at most 8 rounds against
   * concurrent enqueuers). A lost response is recognized by the writer token, so one reservation is
   * never counted twice by this caller. A stored cap different from `cap` is a CONFLICT.
   */
  def reserve(runId: String, n: Int, cap: Long): Either[StorageError, BudgetOutcome] =
    if (n < 1) Left(StorageError.Invalid("reserve at least one slot"))
    else
      checkRun(runId).flatMap { _ =>
        def attempt(round: Int): Either[StorageError, BudgetOutcome] =
          exists(runId, BudgetKey).flatMap { current =>
            val reserved = current.flatMap(Item.long(_, "reserved")).getOrElse(0L)
            val version = current.flatMap(Item.long(_, "version")).getOrElse(0L)
            val storedCap = current.flatMap(Item.long(_, "cap"))
            if (storedCap.exists(_ != cap))
              Left(StorageError.Conflict(s"run $runId budget cap is ${storedCap.get}, not $cap"))
            else if (reserved + n > cap) Right(BudgetOutcome.Exhausted(reserved, cap))
            else {
              val token = newToken()
              val item = key(runId, BudgetKey) ++ Map(
                "reserved" -> AttrValue.n(reserved + n),
                "cap" -> AttrValue.n(cap),
                "version" -> AttrValue.n(version + 1),
                "writerToken" -> S(token)
              )
              val condition =
                if (current.isEmpty) WriteCondition.NotExists("runId")
                else WriteCondition.VersionEquals("version", version)
              retrier.run(_ => store.putItem(T, item, condition)).result match {
                case Right(()) => Right(BudgetOutcome.Reserved(reserved + n, cap))
                case Left(StorageError.ConditionFailed(m)) =>
                  exists(runId, BudgetKey).flatMap {
                    case Some(now)
                        if Item.str(now, "writerToken").contains(token) &&
                          Item.long(now, "version").contains(version + 1) =>
                      Right(BudgetOutcome.Reserved(reserved + n, cap))
                    case _ if round < 8 => attempt(round + 1)
                    case _ => Left(StorageError.Transient(s"budget of $runId contended: $m"))
                  }
                case Left(e) => Left(e)
              }
            }
          }
        attempt(1)
      }

  def budget(runId: String): Either[StorageError, Option[(Long, Long)]] =
    exists(runId, BudgetKey).map(_.flatMap(it =>
      for { r <- Item.long(it, "reserved"); c <- Item.long(it, "cap") } yield (r, c)
    ))

  def recordAttempt(a: EmbeddingAttempt): Either[StorageError, WriteOutcome] =
    checkRun(a.runId).flatMap { _ =>
      val delivery = Hashing.sha256Hex(s"${a.messageId}\u0000${a.receiptHandle}".getBytes("UTF-8"))
      val rk = f"EMB#ATTEMPT#${a.workId}#${a.receiveCount}%04d#${delivery.take(16)}"
      put(
        key(a.runId, rk) ++ Map(
          "workId" -> S(a.workId),
          "chunkId" -> S(a.chunkId),
          "indexName" -> S(a.indexName),
          "receiveCount" -> AttrValue.n(a.receiveCount),
          "code" -> S(a.code),
          "retryable" -> Bool(a.retryable),
          "detail" -> S(clip(a.detail)),
          "at" -> AttrValue.n(clock.nowMillis())
        ),
        Vector("ATTEMPT", a.runId, rk, a.code)
      )
    }

  /** The failed attempts of one unit (its retry history), at most `limit`. */
  def attempts(
      runId: String,
      workId: String,
      limit: Int
  ): Either[StorageError, Vector[(Int, String, Boolean)]] =
    checkRun(runId).flatMap { _ =>
      retrier
        .run(_ =>
          store.query(
            T,
            None,
            KeyCondition("runId", S(runId), Some("recordKey"), Some(s"EMB#ATTEMPT#$workId#")),
            limit,
            None
          )
        )
        .result
        .map(_.items.flatMap(it =>
          for {
            rc <- Item.long(it, "receiveCount")
            code <- Item.str(it, "code")
            retry <- it.get("retryable").collect { case Bool(b) => b }
          } yield (rc.toInt, code, retry)
        ))
    }

  def recordDone(d: EmbeddingDone): Either[StorageError, WriteOutcome] =
    if (!EmbeddingOutcome.values.contains(d.outcome))
      Left(StorageError.Invalid(s"outcome ${d.outcome}"))
    else
      checkRun(d.runId).flatMap { _ =>
        put(
          key(d.runId, s"EMB#DONE#${d.workId}") ++ Map(
            "workId" -> S(d.workId),
            "chunkId" -> S(d.chunkId),
            "indexName" -> S(d.indexName),
            "textHash" -> S(d.textHash),
            "modelVersion" -> S(d.modelVersion),
            "outcome" -> S(d.outcome),
            "receiveCount" -> AttrValue.n(d.receiveCount),
            "at" -> AttrValue.n(clock.nowMillis())
          ),
          Vector("DONE", d.runId, d.workId, d.chunkId, d.indexName, d.textHash, d.modelVersion)
        )
      }

  /** The first recorded outcome of a unit, if it finished. */
  def done(runId: String, workId: String): Either[StorageError, Option[String]] =
    exists(runId, s"EMB#DONE#$workId").map(_.flatMap(Item.str(_, "outcome")))

  def recordDeadLetter(d: EmbeddingDeadLetter): Either[StorageError, WriteOutcome] =
    checkRun(d.runId).flatMap { _ =>
      put(
        key(d.runId, s"EMB#DLQ#${d.recordKey}") ++ Map(
          "code" -> S(d.code),
          "detail" -> S(clip(d.detail)),
          "receiveCount" -> AttrValue.n(d.receiveCount),
          "route" -> S(d.route),
          "at" -> AttrValue.n(clock.nowMillis())
        ),
        Vector("DLQ", d.runId, d.recordKey)
      )
    }

  /** Aggregates up to `maxItems` embedding records of a run (paginated, bounded). */
  def summary(runId: String, maxItems: Int): Either[StorageError, EmbeddingRunSummary] =
    if (maxItems < 1) Left(StorageError.Invalid("maxItems must be >= 1"))
    else
      checkRun(runId).flatMap { _ =>
        var items = Vector.empty[Item]
        var start: Option[Item] = None
        var more = true
        var err: Option[StorageError] = None
        while (more && err.isEmpty && items.size < maxItems) {
          retrier
            .run(_ =>
              store.query(
                T,
                None,
                KeyCondition("runId", S(runId), Some("recordKey"), Some("EMB#")),
                maxItems - items.size,
                start
              )
            )
            .result match {
            case Left(e) => err = Some(e)
            case Right(page) =>
              items = items ++ page.items
              start = page.lastEvaluatedKey
              more = start.isDefined
          }
        }
        err.toLeft {
          def rk(it: Item) = Item.str(it, "recordKey").getOrElse("")
          def kind(p: String) = items.filter(rk(_).startsWith(p))
          val attempts = kind("EMB#ATTEMPT#")
          val budgetItem = items.find(rk(_) == BudgetKey)
          EmbeddingRunSummary(
            runId,
            kind("EMB#CLAIM#").size,
            kind("EMB#SENT#").size,
            kind("EMB#DONE#").groupBy(Item.str(_, "outcome").getOrElse("?")).map { case (k, v) =>
              k -> v.size
            },
            attempts.size,
            attempts.count(_.get("retryable").contains(Bool(true))),
            kind("EMB#DLQ#").groupBy(Item.str(_, "route").getOrElse("?")).map { case (k, v) =>
              k -> v.size
            },
            budgetItem.flatMap(Item.long(_, "reserved")).getOrElse(0L),
            budgetItem.flatMap(Item.long(_, "cap")).getOrElse(0L),
            more
          )
        }
      }
}
