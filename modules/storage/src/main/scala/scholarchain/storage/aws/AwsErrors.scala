package scholarchain.storage.aws

import scala.util.control.NonFatal

import scholarchain.storage.common.StorageError
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.exception.{
  ApiCallAttemptTimeoutException,
  ApiCallTimeoutException,
  SdkClientException,
  SdkException,
  SdkServiceException
}
import software.amazon.awssdk.services.dynamodb.model as ddb
import software.amazon.awssdk.services.neptunedata.model as nep
import software.amazon.awssdk.services.s3.model as s3m
import software.amazon.awssdk.services.s3vectors.model as vec
import software.amazon.awssdk.services.sqs.model as sqsm

/**
 * Maps AWS SDK exceptions onto the [[StorageError]] taxonomy, so the storage [[Retrier]] decides
 * exactly as it does against the in-memory fakes: THROTTLED and TRANSIENT are retried, everything
 * else fails fast. SDK-level retries are disabled on every client (see [[AwsClients]]); this
 * mapping is the only retry input.
 *
 * Classification order: the generated exception class of the service (most specific), then the
 * error code, then the HTTP status, then the client-side exception kind. A client-side timeout is a
 * TIMEOUT for a bounded read query (the bound is the answer, never retried) and TRANSIENT for any
 * other call. Messages carry the operation, the error code, the HTTP status and the request ID,
 * never request payloads or credentials.
 */
object AwsErrors {

  /** What kind of call failed; decides how a client-side timeout is classified. */
  sealed abstract class CallKind extends Product with Serializable
  object CallKind {
    case object Write extends CallKind
    case object Read extends CallKind
    case object BoundedQuery extends CallKind
  }

  /** Error codes that mean throttling across the four services (in addition to HTTP 429). */
  val ThrottlingCodes: Set[String] = Set(
    "Throttling",
    "ThrottlingException",
    "ThrottledException",
    "TooManyRequestsException",
    "ProvisionedThroughputExceededException",
    "RequestLimitExceeded",
    "RequestThrottled",
    "RequestThrottledException",
    "SlowDown",
    "BandwidthLimitExceeded"
  )

  /** Error codes that mean the principal lacks permission (DynamoDB sends these with HTTP 400). */
  val AccessDeniedCodes: Set[String] =
    Set("AccessDenied", "AccessDeniedException", "UnrecognizedClientException")

  def errorCode(e: SdkServiceException): String = e match {
    case a: AwsServiceException =>
      Option(a.awsErrorDetails()).flatMap(d => Option(d.errorCode())).getOrElse("")
    case _ => ""
  }

  private def describe(op: String, e: SdkServiceException): String = {
    val code = errorCode(e)
    val req = Option(e.requestId()).filter(_.nonEmpty).map(r => s", request $r").getOrElse("")
    val codePart = if (code.isEmpty) e.getClass.getSimpleName else code
    s"$op: $codePart (HTTP ${e.statusCode()}$req)"
  }

  private def describeClient(op: String, e: Throwable): String =
    s"$op: ${e.getClass.getSimpleName}"

  /** Classification shared by every service once the service-specific classes are exhausted. */
  def generic(op: String, kind: CallKind, e: Throwable): StorageError = e match {
    case _: ApiCallTimeoutException | _: ApiCallAttemptTimeoutException =>
      if (kind == CallKind.BoundedQuery)
        StorageError.Timeout(s"${describeClient(op, e)}: client-side time budget exceeded")
      else StorageError.Transient(s"${describeClient(op, e)}: client-side time budget exceeded")
    case s: SdkServiceException =>
      val code = errorCode(s)
      val status = s.statusCode()
      if (s.isThrottlingException || ThrottlingCodes.contains(code) || status == 429)
        StorageError.Throttled(describe(op, s))
      else if (status >= 500 || status == 408) StorageError.Transient(describe(op, s))
      else if (status == 403 || AccessDeniedCodes.contains(code))
        StorageError.AccessDenied(describe(op, s))
      else if (status == 404) StorageError.NotFound(describe(op, s))
      else if (status == 412) StorageError.ConditionFailed(describe(op, s))
      else StorageError.Invalid(describe(op, s))
    case c: SdkClientException => StorageError.Transient(describeClient(op, c))
    case s: SdkException if s.retryable() => StorageError.Transient(describeClient(op, s))
    case _: java.io.IOException | _: java.io.UncheckedIOException =>
      StorageError.Transient(describeClient(op, e))
    case other => StorageError.Invalid(describeClient(op, other))
  }

  /** S3 (general purpose buckets). */
  def s3(op: String, kind: CallKind, e: Throwable): StorageError = e match {
    case x: s3m.NoSuchKeyException => StorageError.NotFound(describe(op, x))
    case x: s3m.NoSuchBucketException => StorageError.NotFound(describe(op, x))
    case x: SdkServiceException if x.statusCode() == 412 =>
      StorageError.ConditionFailed(describe(op, x))
    // 409 ConditionalRequestConflict: a concurrent conditional write on the key; retry.
    case x: SdkServiceException if x.statusCode() == 409 => StorageError.Transient(describe(op, x))
    case other => generic(op, kind, other)
  }

  /** DynamoDB. */
  def dynamoDb(op: String, kind: CallKind, e: Throwable): StorageError = e match {
    case x: ddb.ConditionalCheckFailedException => StorageError.ConditionFailed(describe(op, x))
    case x: ddb.ProvisionedThroughputExceededException => StorageError.Throttled(describe(op, x))
    case x: ddb.RequestLimitExceededException => StorageError.Throttled(describe(op, x))
    case x: ddb.ThrottlingException => StorageError.Throttled(describe(op, x))
    case x: ddb.InternalServerErrorException => StorageError.Transient(describe(op, x))
    case x: ddb.TransactionConflictException => StorageError.Transient(describe(op, x))
    case x: ddb.ReplicatedWriteConflictException => StorageError.Transient(describe(op, x))
    case x: ddb.ResourceNotFoundException => StorageError.NotFound(describe(op, x))
    case x: ddb.IndexNotFoundException => StorageError.NotFound(describe(op, x))
    case x: ddb.ItemCollectionSizeLimitExceededException =>
      StorageError.LimitExceeded(describe(op, x))
    case x: SdkServiceException
        if errorCode(x) == "ValidationException" &&
          Option(x.getMessage).exists(_.contains("Item size has exceeded")) =>
      StorageError.LimitExceeded(describe(op, x))
    case other => generic(op, kind, other)
  }

  /** S3 Vectors. ConflictException is a condition failure (exists or concurrently changed). */
  def s3Vectors(op: String, kind: CallKind, e: Throwable): StorageError = e match {
    case x: vec.TooManyRequestsException => StorageError.Throttled(describe(op, x))
    case x: vec.ServiceUnavailableException => StorageError.Transient(describe(op, x))
    case x: vec.InternalServerException => StorageError.Transient(describe(op, x))
    case x: vec.RequestTimeoutException => StorageError.Transient(describe(op, x))
    case x: vec.NotFoundException => StorageError.NotFound(describe(op, x))
    case x: vec.ConflictException => StorageError.ConditionFailed(describe(op, x))
    case x: vec.ServiceQuotaExceededException => StorageError.LimitExceeded(describe(op, x))
    case x: vec.ValidationException => StorageError.Invalid(describe(op, x))
    case x: vec.AccessDeniedException => StorageError.AccessDenied(describe(op, x))
    case other => generic(op, kind, other)
  }

  /**
   * Amazon SQS. OverLimit (too many in-flight messages) and batch-size violations are limits;
   * malformed batches, contents and receipt handles are invalid requests; KMS throttling is
   * retried.
   */
  def sqs(op: String, kind: CallKind, e: Throwable): StorageError = e match {
    case x: sqsm.RequestThrottledException => StorageError.Throttled(describe(op, x))
    case x: sqsm.KmsThrottledException => StorageError.Throttled(describe(op, x))
    case x: sqsm.QueueDoesNotExistException => StorageError.NotFound(describe(op, x))
    case x: sqsm.ResourceNotFoundException => StorageError.NotFound(describe(op, x))
    case x: sqsm.OverLimitException => StorageError.LimitExceeded(describe(op, x))
    case x: sqsm.BatchRequestTooLongException => StorageError.LimitExceeded(describe(op, x))
    case x: sqsm.TooManyEntriesInBatchRequestException =>
      StorageError.LimitExceeded(describe(op, x))
    case x: sqsm.EmptyBatchRequestException => StorageError.Invalid(describe(op, x))
    case x: sqsm.BatchEntryIdsNotDistinctException => StorageError.Invalid(describe(op, x))
    case x: sqsm.InvalidBatchEntryIdException => StorageError.Invalid(describe(op, x))
    case x: sqsm.InvalidMessageContentsException => StorageError.Invalid(describe(op, x))
    case x: sqsm.ReceiptHandleIsInvalidException => StorageError.Invalid(describe(op, x))
    case x: sqsm.KmsAccessDeniedException => StorageError.AccessDenied(describe(op, x))
    case other => generic(op, kind, other)
  }

  /** Neptune data API (bulk loader and openCypher). */
  def neptune(op: String, kind: CallKind, e: Throwable): StorageError = e match {
    case x: nep.ThrottlingException => StorageError.Throttled(describe(op, x))
    case x: nep.TooManyRequestsException => StorageError.Throttled(describe(op, x))
    case x: nep.TimeLimitExceededException => StorageError.Timeout(describe(op, x))
    case x: nep.ClientTimeoutException =>
      if (kind == CallKind.BoundedQuery) StorageError.Timeout(describe(op, x))
      else StorageError.Transient(describe(op, x))
    case x: nep.ServerShutdownException => StorageError.Transient(describe(op, x))
    case x: nep.InternalFailureException => StorageError.Transient(describe(op, x))
    case x: nep.ConcurrentModificationException => StorageError.Transient(describe(op, x))
    case x: nep.CancelledByMaintenanceException => StorageError.Transient(describe(op, x))
    case x: nep.MemoryLimitExceededException => StorageError.LimitExceeded(describe(op, x))
    case x: nep.QueryLimitExceededException => StorageError.LimitExceeded(describe(op, x))
    case x: nep.QueryLimitException => StorageError.LimitExceeded(describe(op, x))
    case x: nep.QueryTooLargeException => StorageError.LimitExceeded(describe(op, x))
    case x: nep.BulkLoadIdNotFoundException => StorageError.NotFound(describe(op, x))
    case x: nep.ResourceNotFoundException => StorageError.NotFound(describe(op, x))
    case x: nep.MalformedQueryException => StorageError.Invalid(describe(op, x))
    case x: nep.ReadOnlyViolationException => StorageError.Invalid(describe(op, x))
    case x: nep.AccessDeniedException => StorageError.AccessDenied(describe(op, x))
    case other => generic(op, kind, other)
  }

  /**
   * Runs one SDK call and maps any non-fatal exception with `classify`. Fatal errors (out of
   * memory, interrupts) propagate.
   */
  def call[A](op: String, kind: CallKind, classify: (String, CallKind, Throwable) => StorageError)(
      f: => A
  ): Either[StorageError, A] =
    try Right(f)
    catch { case NonFatal(e) => Left(classify(op, kind, e)) }
}
