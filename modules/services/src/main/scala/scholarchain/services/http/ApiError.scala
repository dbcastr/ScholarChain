package scholarchain.services.http

import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * The closed set of API error codes (`error-v1`) and their HTTP statuses. Every error response of
 * every service uses exactly one of these codes. `retryable` tells a client whether the identical
 * request may succeed later (with the same Idempotency-Key for POST).
 */
enum ErrorCode(val wire: String, val status: Int, val retryable: Boolean) {
  case InvalidJson extends ErrorCode("INVALID_JSON", 400, false)
  case InvalidRequest extends ErrorCode("INVALID_REQUEST", 400, false)
  case Unauthenticated extends ErrorCode("UNAUTHENTICATED", 401, false)
  case Forbidden extends ErrorCode("FORBIDDEN", 403, false)
  case NotFound extends ErrorCode("NOT_FOUND", 404, false)
  case MethodNotAllowed extends ErrorCode("METHOD_NOT_ALLOWED", 405, false)
  case IdempotencyConflict extends ErrorCode("IDEMPOTENCY_CONFLICT", 409, false)
  case IdempotencyInProgress extends ErrorCode("IDEMPOTENCY_IN_PROGRESS", 409, true)
  case PayloadTooLarge extends ErrorCode("PAYLOAD_TOO_LARGE", 413, false)
  case UnsupportedMediaType extends ErrorCode("UNSUPPORTED_MEDIA_TYPE", 415, false)
  case UnsupportedConstraint extends ErrorCode("UNSUPPORTED_CONSTRAINT", 422, false)
  case Internal extends ErrorCode("INTERNAL", 500, true)
  case DependencyFailed extends ErrorCode("DEPENDENCY_FAILED", 502, true)
  case Overloaded extends ErrorCode("OVERLOADED", 503, true)
  case CircuitOpen extends ErrorCode("CIRCUIT_OPEN", 503, true)
  case NotReady extends ErrorCode("NOT_READY", 503, true)
  case Timeout extends ErrorCode("TIMEOUT", 504, true)
}

object ErrorCode {
  def fromWire(s: String): Option[ErrorCode] = ErrorCode.values.find(_.wire == s)
}

/** One field-level problem of a rejected request: a JSON path or parameter name and a reason. */
@allowUnknownKeys(false)
final case class ErrorDetail(field: String, issue: String)
object ErrorDetail {
  implicit val rw: ReadWriter[ErrorDetail] = macroRW
}

/**
 * An application error before it is rendered. `message` is a fixed, client-safe sentence chosen by
 * the services; it never carries downstream error text, stack traces, configuration values,
 * credentials, or request payloads.
 */
final case class ApiError(
    code: ErrorCode,
    message: String,
    details: Vector[ErrorDetail] = Vector.empty
)

object ApiError {
  def invalid(message: String, details: ErrorDetail*): ApiError =
    ApiError(ErrorCode.InvalidRequest, message, details.toVector)
  def notFound(message: String): ApiError = ApiError(ErrorCode.NotFound, message)
  def unsupported(message: String, details: ErrorDetail*): ApiError =
    ApiError(ErrorCode.UnsupportedConstraint, message, details.toVector)
}

/** The `error` object of an error response. */
@allowUnknownKeys(false)
final case class ErrorBody(
    code: String,
    status: Int,
    message: String,
    retryable: Boolean,
    requestId: String,
    traceId: String,
    details: Vector[ErrorDetail]
)
object ErrorBody {
  implicit val rw: ReadWriter[ErrorBody] = macroRW
}

/** Every error response body: `{"schemaVersion":"error-v1","error":{...}}`. */
@allowUnknownKeys(false)
final case class ErrorResponse(schemaVersion: String, error: ErrorBody)
object ErrorResponse {
  val SchemaVersion = "error-v1"
  implicit val rw: ReadWriter[ErrorResponse] = macroRW

  def of(e: ApiError, requestId: String, traceId: String): ErrorResponse =
    ErrorResponse(
      SchemaVersion,
      ErrorBody(
        e.code.wire,
        e.code.status,
        e.message,
        e.code.retryable,
        requestId,
        traceId,
        e.details
      )
    )
}
