package scholarchain.storage.dynamodb

import scholarchain.core.config.QueryServiceConfig
import scholarchain.core.ids.{ContentHash, IdempotencyRecordId, JobId}
import scholarchain.core.model.{
  IdempotencyRecord, IdempotencyState, QueryJob, QueryJobState, UtcTimestamp
}
import scholarchain.storage.common.{Clock, Retrier, StorageError}
import scholarchain.storage.dynamodb.AttrValue.S
import scholarchain.storage.dynamodb.Item.Item

/** Helpers shared by the two service-table repositories. */
private[dynamodb] object ServiceItems {
  val WriterTokenAttr = "writerToken"
  val TtlAttr = "expiresAt"

  /** Epoch seconds of a `core` UtcTimestamp (the record was validated before this is called). */
  def epochSeconds(ts: String): Either[StorageError, Long] =
    UtcTimestamp.parse(ts).map(_.getEpochSecond).toRight(
      StorageError.Invalid("timestamp is not a UTC ISO-8601 instant")
    )

  def describe(vs: Vector[scholarchain.core.validation.Violation]): String =
    vs.map(v => s"${v.path}=${v.code}").distinct.sorted.mkString(",")

  def expired(item: Item, nowSeconds: Long): Boolean =
    Item.long(item, TtlAttr).exists(_ <= nowSeconds)
}

/**
 * The asynchronous query-job ledger (`core` QueryJob, `query-job-v1`) in the QueryJob table
 * (`servicesRuntime.tables.queryJobs`, access pattern QJ1): one item per job under `jobId`,
 * `recordKey = JOB`.
 *
 *   - `create`: a new job only (QUEUED, attempt 1, version 0, validated by the `core` validator),
 *     written with `attribute_not_exists`. The identical record again (a retried create) is
 *     `Unchanged`; a different record under the same job ID (including the same job after it has
 *     moved on) is CONFLICT and the stored record is left untouched.
 *   - `get`: re-verifies the payload hash (CORRUPT on mismatch), decodes and validates the record,
 *     and checks it is the requested job at the stored version. An item past its TTL is absent
 *     (DynamoDB deletes expired items lazily).
 *   - `transition(current, next)`: refused unless `core` `QueryJob.checkTransition(current, next)`
 *     is empty (INVALID_REQUEST naming the violated paths and codes, for example
 *     `next.state=INVALID_TRANSITION`). The replace is conditional on the stored `version` AND the
 *     stored content hash being those of `current` (`#a0 = :v0 AND #a1 = :v1`), so a caller holding
 *     a stale or fabricated `current` cannot overwrite; a lost race is CONDITION_FAILED and the
 *     caller re-reads. A retried write whose first attempt was applied (lost response) is
 *     recognised by its per-write `writerToken` and reported as success.
 *   - TTL: numeric `expiresAt` = epoch seconds of the record's `updatedAt` +
 *     `servicesRuntime.query.jobTtlSeconds`, refreshed by every transition, so a running job never
 *     expires under its worker.
 */
final class QueryJobLedgerRepository(
    store: DynamoStore,
    retrier: Retrier,
    clock: Clock,
    jobTtlSeconds: Long,
    newToken: () => String = () => java.util.UUID.randomUUID().toString
) {
  require(
    jobTtlSeconds >= QueryJobLedgerRepository.MinTtlSeconds &&
      jobTtlSeconds <= QueryJobLedgerRepository.MaxTtlSeconds,
    s"jobTtlSeconds must be within ${QueryJobLedgerRepository.MinTtlSeconds}..${QueryJobLedgerRepository.MaxTtlSeconds}"
  )
  import ServiceItems.*
  private val T = LogicalTable.QueryJob
  val RecordKey = "JOB"
  val PayloadAttr = "jobJson"

  private def key(jobId: String): Item = Map("jobId" -> S(jobId), "recordKey" -> S(RecordKey))

  private def item(job: QueryJob, json: String, token: String): Either[StorageError, Item] =
    epochSeconds(job.updatedAt).map { updated =>
      Map(
        "jobId" -> S(job.jobId),
        "recordKey" -> S(RecordKey),
        "jobQueryId" -> S(job.queryId),
        "state" -> S(job.state.wire),
        "version" -> AttrValue.n(job.version),
        "jobSchemaVersion" -> S(job.schemaVersion),
        PayloadAttr -> S(json),
        ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(json)),
        TtlAttr -> AttrValue.n(updated + jobTtlSeconds),
        WriterTokenAttr -> S(token)
      )
    }

  /** Writes a new job once (see the class comment). */
  def create(job: QueryJob): Either[StorageError, WriteOutcome] =
    if (job == null) Left(StorageError.Invalid("job is null"))
    else
      for {
        json <- Records.encode(job)
        _ <-
          if (job.state == QueryJobState.Queued && job.attempt == 1 && job.version == 0L)
            Right(())
          else Left(StorageError.Invalid("a new job must be QUEUED, attempt 1, version 0"))
        it <- item(job, json, newToken())
        out <- ImmutableWrites.put(store, retrier, T, it)
      } yield out

  private def raw(jobId: String): Either[StorageError, Option[Item]] =
    retrier.run(_ => store.getItem(T, key(jobId))).result

  /** The job, if present and not expired (see the class comment). */
  def get(jobId: String): Either[StorageError, Option[QueryJob]] =
    if (!JobId.isValid(jobId)) Left(StorageError.Invalid("malformed job ID"))
    else
      raw(jobId).flatMap {
        case None => Right(None)
        case Some(it) if expired(it, clock.nowMillis() / 1000L) => Right(None)
        case Some(it) =>
          for {
            json <- Records.verified(it, PayloadAttr)
            job <- Records.decode[QueryJob](json)
            _ <-
              if (job.jobId != jobId)
                Left(StorageError.Corrupt(s"job item $jobId holds job ${job.jobId}"))
              else if (!Item.long(it, "version").contains(job.version))
                Left(StorageError.Corrupt(s"job $jobId: version attribute differs from the record"))
              else Right(())
          } yield Some(job)
      }

  /** Replaces `current` by `next` (see the class comment); returns `next` once stored. */
  def transition(current: QueryJob, next: QueryJob): Either[StorageError, QueryJob] =
    if (current == null || next == null) Left(StorageError.Invalid("current and next are required"))
    else {
      val vs = QueryJob.checkTransition(current, next)
      if (vs.nonEmpty) Left(StorageError.Invalid(describe(vs)))
      else
        for {
          currentJson <- Records.encode(current)
          nextJson <- Records.encode(next)
          token = newToken()
          it <- item(next, nextJson, token)
          condition = WriteCondition.AttributesEqual(
            Vector(
              "version" -> AttrValue.n(current.version),
              ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(currentJson))
            )
          )
          out <- retrier.run(_ => store.putItem(T, it, condition)).result match {
            case Right(()) => Right(next)
            case Left(cf @ StorageError.ConditionFailed(_)) =>
              raw(next.jobId).flatMap {
                case Some(stored)
                    if Item.str(stored, WriterTokenAttr).contains(token) &&
                      Item.str(stored, ImmutableWrites.ContentHashAttr)
                        .contains(ContentHash.ofText(nextJson)) =>
                  Right(next)
                case _ => Left(cf)
              }
            case Left(other) => Left(other)
          }
        } yield out
    }
}

object QueryJobLedgerRepository {

  /** The `core` range of `servicesRuntime.query.jobTtlSeconds`, re-checked here. */
  val MinTtlSeconds = 3600L
  val MaxTtlSeconds = 34560000L

  /** The ledger with the TTL of `servicesRuntime.query.jobTtlSeconds`. */
  def fromConfig(
      store: DynamoStore,
      retrier: Retrier,
      clock: Clock,
      cfg: QueryServiceConfig
  ): QueryJobLedgerRepository =
    new QueryJobLedgerRepository(store, retrier, clock, cfg.jobTtlSeconds.toLong)
}

/** Result of [[IdempotencyRepository.claim]] and [[IdempotencyRepository.takeOver]]. */
sealed abstract class ClaimOutcome extends Product with Serializable
object ClaimOutcome {

  /**
   * This call owns the key: the record was written (or its lost-response retry was recognised by
   * this call's own writer token). Ownership is never inferred from record equality.
   */
  case object Claimed extends ClaimOutcome

  /**
   * A live (unexpired) record already holds the key: the caller compares `requestHash` (same body:
   * replay or wait for the original; different body: conflict). For `takeOver` it is the record
   * that won instead (another takeover, or the completed record); it may even equal the `next` the
   * caller proposed (two takers with the same clock reading), and it still is not the caller's.
   */
  final case class Existing(record: IdempotencyRecord) extends ClaimOutcome
}

/**
 * Idempotency-Key records (`core` IdempotencyRecord, `idempotency-record-v1`) in the Idempotency
 * table (`servicesRuntime.tables.idempotency`, access pattern ID1): one item per `recordId`
 * (`IdempotencyRecordId`, a hash over principal, operation and the key's ContentHash),
 * `recordKey = IDEMPOTENCY`. The raw Idempotency-Key is never an input here: the record holds only
 * `keyHash`, and no error message quotes `keyHash` or `requestHash`.
 *
 *   - `claim(record)`: an IN_PROGRESS record, validated, whose lifetime (`expiresAt - createdAt`)
 *     is at most `servicesRuntime.query.idempotencyTtlSeconds` and whose `expiresAt` is still in
 *     the future. Written with `attribute_not_exists(#pk) OR #ttl <= :now`: absent or expired
 *     records are claimed (`Claimed`); a live record is returned as `Existing(record)` (verified
 *     and decoded) and is not touched. A retried put whose first attempt was applied is recognised
 *     by its `writerToken` (`Claimed`). If the competing record vanishes or expires between the
 *     failed put and the re-read, the claim is attempted once more; a second such race is TRANSIENT
 *     (retryable by the caller).
 *   - `complete(claimed, jobId)`: replaces the claimed record by its COMPLETED copy (with `jobId`
 *     for ASYNC, validated by `core`), conditional on the stored record still being exactly
 *     `claimed`: `state = IN_PROGRESS AND requestHash = :rh AND contentHash = :claimedHash`. A
 *     different stored record (completed already, or re-claimed after expiry) is CONDITION_FAILED;
 *     a lost-response retry is recognised by its token. The TTL is unchanged.
 *   - `takeOver(stale, next)`: single-flight hand-over of a stale IN_PROGRESS record (its holder is
 *     presumed dead) to a new holder. `next` must be `stale` with a strictly later `createdAt` and
 *     nothing else changed. Written with `state = IN_PROGRESS AND requestHash = :rh AND contentHash =
 *     :staleHash AND #ttl > :now` (`:now` read again for every attempt), so of any number of
 *     concurrent takeovers of the same `stale`, exactly one is `Claimed`; every other sees
 *     `Existing(winner)`. See the method comment for the outcomes.
 *   - `get(recordId)`: verified, decoded and validated; expired records are absent.
 *   - TTL: numeric `expiresAt` = epoch seconds of the record's `expiresAt`.
 */
final class IdempotencyRepository(
    store: DynamoStore,
    retrier: Retrier,
    clock: Clock,
    maxTtlSeconds: Long,
    newToken: () => String = () => java.util.UUID.randomUUID().toString
) {
  require(
    maxTtlSeconds >= IdempotencyRepository.MinTtlSeconds &&
      maxTtlSeconds <= IdempotencyRepository.MaxTtlSeconds,
    s"maxTtlSeconds must be within ${IdempotencyRepository.MinTtlSeconds}..${IdempotencyRepository.MaxTtlSeconds}"
  )
  import ServiceItems.*
  private val T = LogicalTable.Idempotency
  val RecordKey = "IDEMPOTENCY"
  val PayloadAttr = "recordJson"

  /** Claim attempts when the competing record disappears between the put and the re-read. */
  private val ClaimRounds = 2

  private def key(recordId: String): Item =
    Map("recordId" -> S(recordId), "recordKey" -> S(RecordKey))

  private def nowSeconds(): Long = clock.nowMillis() / 1000L

  private def item(r: IdempotencyRecord, json: String, token: String): Either[StorageError, Item] =
    epochSeconds(r.expiresAt).map { exp =>
      Map(
        "recordId" -> S(r.recordId),
        "recordKey" -> S(RecordKey),
        "state" -> S(r.state.wire),
        "requestHash" -> S(r.requestHash),
        "claimedAt" -> S(r.createdAt),
        PayloadAttr -> S(json),
        ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(json)),
        TtlAttr -> AttrValue.n(exp),
        WriterTokenAttr -> S(token)
      )
    }

  private def raw(recordId: String): Either[StorageError, Option[Item]] =
    retrier.run(_ => store.getItem(T, key(recordId))).result

  private def decodeItem(recordId: String, it: Item): Either[StorageError, IdempotencyRecord] =
    for {
      json <- Records.verified(it, PayloadAttr)
      r <- Records.decode[IdempotencyRecord](json)
      _ <-
        if (r.recordId == recordId) Right(())
        else Left(StorageError.Corrupt(s"idempotency item $recordId holds another record"))
    } yield r

  private def ownWrite(stored: Option[Item], token: String, json: String): Boolean =
    stored.exists(s =>
      Item.str(s, WriterTokenAttr).contains(token) &&
        Item.str(s, ImmutableWrites.ContentHashAttr).contains(ContentHash.ofText(json))
    )

  /** Claims the key for this request (see the class comment). */
  def claim(record: IdempotencyRecord): Either[StorageError, ClaimOutcome] =
    if (record == null) Left(StorageError.Invalid("record is null"))
    else
      for {
        json <- Records.encode(record)
        _ <-
          if (record.state == IdempotencyState.InProgress) Right(())
          else Left(StorageError.Invalid("only an IN_PROGRESS record can be claimed"))
        created <- epochSeconds(record.createdAt)
        expires <- epochSeconds(record.expiresAt)
        _ <-
          if (expires - created <= maxTtlSeconds) Right(())
          else Left(StorageError.Invalid(
            s"record lifetime ${expires - created}s exceeds the configured ${maxTtlSeconds}s"
          ))
        _ <-
          if (expires > nowSeconds()) Right(())
          else Left(StorageError.Invalid("record is already expired"))
        out <- claimRounds(record, json, 1)
      } yield out

  private def claimRounds(
      record: IdempotencyRecord,
      json: String,
      round: Int
  ): Either[StorageError, ClaimOutcome] = {
    val token = newToken()
    item(record, json, token).flatMap { it =>
      val condition = WriteCondition.NotExistsOrExpired("recordId", TtlAttr, nowSeconds())
      retrier.run(_ => store.putItem(T, it, condition)).result match {
        case Right(()) => Right(ClaimOutcome.Claimed)
        case Left(StorageError.ConditionFailed(_)) =>
          raw(record.recordId).flatMap { stored =>
            if (ownWrite(stored, token, json)) Right(ClaimOutcome.Claimed)
            else
              stored match {
                case Some(s) if !expired(s, nowSeconds()) =>
                  decodeItem(record.recordId, s).map(ClaimOutcome.Existing(_))
                case _ if round < ClaimRounds => claimRounds(record, json, round + 1)
                case _ =>
                  Left(StorageError.Transient(
                    s"idempotency record ${record.recordId}: claim raced with expiry; retry"
                  ))
              }
          }
        case Left(other) => Left(other)
      }
    }
  }

  /**
   * Completes a claimed record (see the class comment). `jobId` names the job of an ASYNC request
   * (it must equal the claimed record's `jobId` when that is already set); SYNC requests pass None.
   * Returns the stored COMPLETED record.
   */
  def complete(
      claimed: IdempotencyRecord,
      jobId: Option[String]
  ): Either[StorageError, IdempotencyRecord] =
    if (claimed == null || jobId == null) Left(StorageError.Invalid("claimed record is required"))
    else
      for {
        claimedJson <- Records.encode(claimed)
        _ <-
          if (claimed.state == IdempotencyState.InProgress) Right(())
          else Left(StorageError.Invalid("only an IN_PROGRESS record can be completed"))
        _ <-
          (claimed.jobId, jobId) match {
            case (Some(a), Some(b)) if a != b =>
              Left(StorageError.Invalid("jobId differs from the claimed record's jobId"))
            case _ => Right(())
          }
        completed =
          claimed.copy(state = IdempotencyState.Completed, jobId = jobId.orElse(claimed.jobId))
        json <- Records.encode(completed)
        token = newToken()
        it <- item(completed, json, token)
        condition = WriteCondition.AttributesEqual(
          Vector(
            "state" -> S(IdempotencyState.InProgress.wire),
            "requestHash" -> S(claimed.requestHash),
            ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(claimedJson))
          )
        )
        out <- retrier.run(_ => store.putItem(T, it, condition)).result match {
          case Right(()) => Right(completed)
          case Left(cf @ StorageError.ConditionFailed(_)) =>
            raw(claimed.recordId).flatMap(stored =>
              if (ownWrite(stored, token, json)) Right(completed) else Left(cf)
            )
          case Left(other) => Left(other)
        }
      } yield out

  /**
   * Takes over `stale`, an IN_PROGRESS record whose holder is presumed dead (the caller decides
   * that from its in-progress window), by replacing it with `next` = `stale` with a strictly later
   * `createdAt` (the new holder's claim time). `expiresAt` is unchanged, so the takeover never
   * extends the record's life.
   *
   * Refused with INVALID_REQUEST before any request when: either record is null or invalid under
   * `core`; either is not IN_PROGRESS; `next` differs from `stale` in anything but `createdAt`; or
   * `next.createdAt` is not strictly after `stale.createdAt` (`next.createdAt < expiresAt` is a
   * `core` rule). If `stale.expiresAt` has already passed, the result is NOT_FOUND, also before any
   * request: the record is claimable afresh, which is a runtime fact, not a caller error.
   *
   * Outcomes:
   *   - `Right(Claimed)`: `next` was written by this call (or its lost-response retry was
   *     recognised by this call's writer token and `next`'s content hash) and is still live.
   *   - `Right(Existing(current))`: a live record holds the key and it is not this call's write:
   *     another takeover won, or the record was completed. `current` is verified and decoded.
   *   - `Left(StorageError.NotFound)`: the record is absent or expired (including this call's own
   *     write if it has expired since); claim the key afresh with `claim`.
   *   - any other `Left`: the write's or the re-read's own failure.
   *
   * No error message quotes `keyHash` or `requestHash`.
   */
  def takeOver(
      stale: IdempotencyRecord,
      next: IdempotencyRecord
  ): Either[StorageError, ClaimOutcome] =
    if (stale == null || next == null) Left(StorageError.Invalid("stale and next are required"))
    else
      for {
        staleJson <- Records.encode(stale)
        nextJson <- Records.encode(next)
        _ <-
          if (
            stale.state == IdempotencyState.InProgress && next.state == IdempotencyState.InProgress
          )
            Right(())
          else Left(StorageError.Invalid("only an IN_PROGRESS record can be taken over"))
        _ <-
          if (next == stale.copy(createdAt = next.createdAt)) Right(())
          else Left(StorageError.Invalid("next must equal stale except for createdAt"))
        staleCreated <- instant(stale.createdAt)
        nextCreated <- instant(next.createdAt)
        _ <-
          if (nextCreated.isAfter(staleCreated)) Right(())
          else Left(StorageError.Invalid("next.createdAt must be strictly after stale.createdAt"))
        expires <- epochSeconds(stale.expiresAt)
        _ <-
          if (expires > nowSeconds()) Right(())
          else Left(gone(stale.recordId))
        out <- takeOverPut(stale, staleJson, next, nextJson)
      } yield out

  private def instant(ts: String): Either[StorageError, java.time.Instant] =
    UtcTimestamp.parse(ts).toRight(StorageError.Invalid("timestamp is not a UTC ISO-8601 instant"))

  private def gone(recordId: String): StorageError =
    StorageError.NotFound(s"idempotency record $recordId is absent or expired; claim it afresh")

  private def takeOverPut(
      stale: IdempotencyRecord,
      staleJson: String,
      next: IdempotencyRecord,
      nextJson: String
  ): Either[StorageError, ClaimOutcome] = {
    val token = newToken()
    val expected = Vector(
      "state" -> S(IdempotencyState.InProgress.wire),
      "requestHash" -> S(stale.requestHash),
      ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(staleJson))
    )
    item(next, nextJson, token).flatMap { it =>
      // The liveness bound is read again for every attempt: a retry after a backoff must not use
      // the clock reading of the first attempt.
      retrier.run(_ =>
        store.putItem(T, it, WriteCondition.AttributesEqualAndLive(expected, TtlAttr, nowSeconds()))
      ).result match {
        case Right(()) => Right(ClaimOutcome.Claimed)
        case Left(StorageError.ConditionFailed(_)) =>
          raw(stale.recordId).flatMap {
            case None => Left(gone(stale.recordId))
            // Expiry first: an expired record, even this call's own write, may be claimed afresh
            // by anyone, so it is never reported as held.
            case Some(s) if expired(s, nowSeconds()) => Left(gone(stale.recordId))
            case s @ Some(_) if ownWrite(s, token, nextJson) => Right(ClaimOutcome.Claimed)
            case Some(s) => decodeItem(stale.recordId, s).map(ClaimOutcome.Existing(_))
          }
        case Left(other) => Left(other)
      }
    }
  }

  /** The live record under `recordId` (see the class comment). */
  def get(recordId: String): Either[StorageError, Option[IdempotencyRecord]] =
    if (!IdempotencyRecordId.isValid(recordId))
      Left(StorageError.Invalid("malformed idempotency record ID"))
    else
      raw(recordId).flatMap {
        case None => Right(None)
        case Some(it) if expired(it, nowSeconds()) => Right(None)
        case Some(it) => decodeItem(recordId, it).map(Some(_))
      }
}

object IdempotencyRepository {

  /** The `core` range of `servicesRuntime.query.idempotencyTtlSeconds`, re-checked here. */
  val MinTtlSeconds = 3600L
  val MaxTtlSeconds = 2592000L

  /** The repository bounded by `servicesRuntime.query.idempotencyTtlSeconds`. */
  def fromConfig(
      store: DynamoStore,
      retrier: Retrier,
      clock: Clock,
      cfg: QueryServiceConfig
  ): IdempotencyRepository =
    new IdempotencyRepository(store, retrier, clock, cfg.idempotencyTtlSeconds.toLong)
}
