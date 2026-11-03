package scholarchain.storage.aws

import scholarchain.storage.StorageFixtures
import scholarchain.storage.aws.AwsErrors.CallKind
import scholarchain.storage.common.StorageError
import software.amazon.awssdk.awscore.exception.{AwsErrorDetails, AwsServiceException}
import software.amazon.awssdk.core.exception.{
  ApiCallAttemptTimeoutException,
  ApiCallTimeoutException,
  SdkClientException
}
import software.amazon.awssdk.services.dynamodb.model as ddb
import software.amazon.awssdk.services.neptunedata.model as nep
import software.amazon.awssdk.services.s3.model as s3m
import software.amazon.awssdk.services.s3vectors.model as vec

/**
 * The SDK exception mapping, with exception instances constructed in-process (no network). Each
 * case asserts the exact StorageError class, and the retry test proves the storage Retrier treats a
 * mapped SDK failure exactly as it treats the same error from a fake.
 */
class AwsErrorsSuite extends munit.FunSuite {

  private def details(code: String) = AwsErrorDetails.builder().errorCode(code).build()

  private def code(e: StorageError): String = e.code

  private val write = CallKind.Write

  test("DynamoDB exceptions map onto the storage taxonomy") {
    val cases: Vector[(Throwable, String)] = Vector(
      ddb.ConditionalCheckFailedException.builder().statusCode(400).build() -> "CONDITION_FAILED",
      ddb.ProvisionedThroughputExceededException.builder().statusCode(400).build() -> "THROTTLED",
      ddb.RequestLimitExceededException.builder().statusCode(400).build() -> "THROTTLED",
      ddb.ThrottlingException.builder().statusCode(400).build() -> "THROTTLED",
      ddb.InternalServerErrorException.builder().statusCode(500).build() -> "TRANSIENT",
      ddb.TransactionConflictException.builder().statusCode(400).build() -> "TRANSIENT",
      ddb.ResourceNotFoundException.builder().statusCode(400).build() -> "NOT_FOUND",
      ddb.ItemCollectionSizeLimitExceededException.builder().statusCode(400).build() ->
        "LIMIT_EXCEEDED",
      ddb.DynamoDbException
        .builder()
        .statusCode(400)
        .message("Item size has exceeded the maximum allowed size")
        .awsErrorDetails(details("ValidationException"))
        .build() -> "LIMIT_EXCEEDED",
      ddb.DynamoDbException
        .builder()
        .statusCode(400)
        .awsErrorDetails(details("ValidationException"))
        .build() -> "INVALID_REQUEST",
      // DynamoDB sends a missing permission as HTTP 400 AccessDeniedException: not a validation
      // error, so no batch writer may bisect on it.
      ddb.DynamoDbException
        .builder()
        .statusCode(400)
        .awsErrorDetails(details("AccessDeniedException"))
        .build() -> "ACCESS_DENIED",
      ddb.DynamoDbException.builder().statusCode(503).build() -> "TRANSIENT"
    )
    cases.foreach { case (e, expected) =>
      assertEquals(code(AwsErrors.dynamoDb("op", write, e)), expected, e.getClass.getSimpleName)
    }
  }

  test("S3 exceptions: 412 is a condition failure, 409 and 5xx transient, SlowDown throttled") {
    val cases: Vector[(Throwable, String)] = Vector(
      s3m.S3Exception.builder().statusCode(412).awsErrorDetails(details("PreconditionFailed"))
        .build() -> "CONDITION_FAILED",
      s3m.S3Exception.builder().statusCode(409).awsErrorDetails(details(
        "ConditionalRequestConflict"
      )).build() -> "TRANSIENT",
      s3m.S3Exception.builder().statusCode(503).awsErrorDetails(details("SlowDown"))
        .build() -> "THROTTLED",
      s3m.S3Exception.builder().statusCode(500).build() -> "TRANSIENT",
      s3m.NoSuchKeyException.builder().statusCode(404).build() -> "NOT_FOUND",
      s3m.NoSuchBucketException.builder().statusCode(404).build() -> "NOT_FOUND",
      s3m.S3Exception.builder().statusCode(403).awsErrorDetails(details("AccessDenied"))
        .build() -> "ACCESS_DENIED"
    )
    cases.foreach { case (e, expected) =>
      assertEquals(code(AwsErrors.s3("op", write, e)), expected, e.toString)
    }
  }

  test("S3 Vectors exceptions map onto the storage taxonomy") {
    val cases: Vector[(Throwable, String)] = Vector(
      vec.TooManyRequestsException.builder().statusCode(429).build() -> "THROTTLED",
      vec.ServiceUnavailableException.builder().statusCode(503).build() -> "TRANSIENT",
      vec.InternalServerException.builder().statusCode(500).build() -> "TRANSIENT",
      vec.RequestTimeoutException.builder().statusCode(408).build() -> "TRANSIENT",
      vec.NotFoundException.builder().statusCode(404).build() -> "NOT_FOUND",
      vec.ConflictException.builder().statusCode(409).build() -> "CONDITION_FAILED",
      vec.ServiceQuotaExceededException.builder().statusCode(402).build() -> "LIMIT_EXCEEDED",
      vec.ValidationException.builder().statusCode(400).build() -> "INVALID_REQUEST",
      vec.AccessDeniedException.builder().statusCode(403).build() -> "ACCESS_DENIED"
    )
    cases.foreach { case (e, expected) =>
      assertEquals(code(AwsErrors.s3Vectors("op", write, e)), expected, e.getClass.getSimpleName)
    }
  }

  test("Neptune exceptions: throttling retried, time limit is a TIMEOUT, limits and syntax fail") {
    val q = CallKind.BoundedQuery
    val cases: Vector[(Throwable, CallKind, String)] = Vector(
      (nep.ThrottlingException.builder().statusCode(500).build(), write, "THROTTLED"),
      (nep.TooManyRequestsException.builder().statusCode(429).build(), write, "THROTTLED"),
      (nep.TimeLimitExceededException.builder().statusCode(500).build(), q, "TIMEOUT"),
      (nep.ClientTimeoutException.builder().statusCode(408).build(), q, "TIMEOUT"),
      (nep.ClientTimeoutException.builder().statusCode(408).build(), write, "TRANSIENT"),
      (nep.ServerShutdownException.builder().statusCode(500).build(), write, "TRANSIENT"),
      (nep.ConcurrentModificationException.builder().statusCode(500).build(), write, "TRANSIENT"),
      (nep.MemoryLimitExceededException.builder().statusCode(500).build(), q, "LIMIT_EXCEEDED"),
      (nep.QueryTooLargeException.builder().statusCode(400).build(), q, "LIMIT_EXCEEDED"),
      (nep.BulkLoadIdNotFoundException.builder().statusCode(404).build(), write, "NOT_FOUND"),
      (nep.MalformedQueryException.builder().statusCode(400).build(), q, "INVALID_REQUEST"),
      (nep.ReadOnlyViolationException.builder().statusCode(400).build(), q, "INVALID_REQUEST"),
      (nep.AccessDeniedException.builder().statusCode(403).build(), q, "ACCESS_DENIED")
    )
    cases.foreach { case (e, kind, expected) =>
      assertEquals(code(AwsErrors.neptune("op", kind, e)), expected, e.getClass.getSimpleName)
    }
  }

  test("client-side failures: timeouts depend on the call kind, network errors are transient") {
    val callTimeout = ApiCallTimeoutException.builder().message("t").build()
    val attemptTimeout = ApiCallAttemptTimeoutException.builder().message("t").build()
    assertEquals(code(AwsErrors.generic("op", CallKind.BoundedQuery, callTimeout)), "TIMEOUT")
    assertEquals(code(AwsErrors.generic("op", CallKind.Write, callTimeout)), "TRANSIENT")
    assertEquals(code(AwsErrors.generic("op", CallKind.Read, attemptTimeout)), "TRANSIENT")
    val network = SdkClientException.builder().message("connection reset").build()
    assertEquals(code(AwsErrors.generic("op", CallKind.Read, network)), "TRANSIENT")
    assertEquals(
      code(AwsErrors.generic(
        "op",
        CallKind.Read,
        new java.io.UncheckedIOException(new java.io.IOException("x"))
      )),
      "TRANSIENT"
    )
    assertEquals(
      code(AwsErrors.generic("op", CallKind.Read, new IllegalStateException("x"))),
      "INVALID_REQUEST"
    )
    // Generic service fallbacks by status and error code.
    val throttledByCode = AwsServiceException.builder().statusCode(400).awsErrorDetails(details(
      "ThrottlingException"
    )).build()
    assertEquals(code(AwsErrors.generic("op", CallKind.Read, throttledByCode)), "THROTTLED")
    val tooMany = AwsServiceException.builder().statusCode(429).build()
    assertEquals(code(AwsErrors.generic("op", CallKind.Read, tooMany)), "THROTTLED")
  }

  test("only THROTTLED and TRANSIENT are retryable, as for the fakes") {
    val mapped = Vector(
      AwsErrors.dynamoDb("op", write, ddb.ProvisionedThroughputExceededException.builder().build()),
      AwsErrors.dynamoDb(
        "op",
        write,
        ddb.InternalServerErrorException.builder().statusCode(500).build()
      ),
      AwsErrors.dynamoDb("op", write, ddb.ConditionalCheckFailedException.builder().build()),
      AwsErrors.neptune(
        "op",
        CallKind.BoundedQuery,
        nep.TimeLimitExceededException.builder().build()
      )
    )
    assertEquals(mapped.map(_.retryable), Vector(true, true, false, false))
  }

  test(
    "the storage Retrier retries mapped SDK throttling and stops on a mapped condition failure"
  ) {
    val script = scala.collection.mutable.Queue[Throwable](
      ddb.ProvisionedThroughputExceededException.builder().statusCode(400).build(),
      ddb.InternalServerErrorException.builder().statusCode(500).build()
    )
    var calls = 0
    val outcome = StorageFixtures.retrier(maxAttempts = 4).run { _ =>
      AwsErrors.call("dynamodb:PutItem", write, AwsErrors.dynamoDb) {
        calls += 1
        if (script.nonEmpty) throw script.dequeue()
        "ok"
      }
    }
    assertEquals(outcome.result, Right("ok"))
    assertEquals((outcome.attempts, calls), (3, 3))

    var condCalls = 0
    val failed = StorageFixtures.retrier(maxAttempts = 4).run { _ =>
      AwsErrors.call("dynamodb:PutItem", write, AwsErrors.dynamoDb) {
        condCalls += 1
        throw ddb.ConditionalCheckFailedException.builder().statusCode(400).build()
      }
    }
    assert(failed.result.left.exists(_.isInstanceOf[StorageError.ConditionFailed]))
    assertEquals(condCalls, 1)
  }

  test("messages carry the operation, code and status, not request payloads") {
    val e = ddb.ConditionalCheckFailedException
      .builder()
      .statusCode(400)
      .requestId("REQ1")
      .message("secret-looking payload text")
      .awsErrorDetails(details("ConditionalCheckFailedException"))
      .build()
    val m = AwsErrors.dynamoDb("dynamodb:PutItem RunLedger", write, e).message
    assert(
      m.contains("dynamodb:PutItem RunLedger") && m.contains("HTTP 400") && m.contains("REQ1"),
      m
    )
    assert(!m.contains("payload"), m)
  }
}
