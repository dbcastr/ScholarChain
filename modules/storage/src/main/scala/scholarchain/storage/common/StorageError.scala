package scholarchain.storage.common

/**
 * Failures a storage port can report. Every adapter (in-memory fake or AWS SDK) maps its native
 * errors onto exactly these cases, so loaders, retry, and rejected-record capture behave the same
 * against a fake and against the service.
 *
 * `retryable` is the only input to the retry decision: throttling and transient service errors are
 * retried with backoff; everything else fails fast.
 */
sealed abstract class StorageError(val code: String, val retryable: Boolean)
    extends Product
    with Serializable {
  def message: String
  override def toString: String = s"$code: $message"
}

object StorageError {

  /** A conditional write found the item or object already present (or the version moved). */
  final case class ConditionFailed(message: String) extends StorageError("CONDITION_FAILED", false)

  /** An immutable record exists under the same key with different content. Never overwritten. */
  final case class Conflict(message: String) extends StorageError("CONFLICT", false)

  /** The service throttled the request (DynamoDB throughput, S3 SlowDown, S3 Vectors TPS). */
  final case class Throttled(message: String) extends StorageError("THROTTLED", true)

  /** A transient service or network failure (HTTP 5xx, connection reset, timeout on write). */
  final case class Transient(message: String) extends StorageError("TRANSIENT", true)

  /**
   * The request is malformed for the service (validation error); retrying cannot help. This is the
   * only class a batch writer may bisect on: it can be caused by one record of the batch.
   */
  final case class Invalid(message: String) extends StorageError("INVALID_REQUEST", false)

  /**
   * The caller's principal may not perform the operation (HTTP 403, AccessDenied). Never about one
   * record of a batch: retrying or splitting cannot help, the whole operation fails fast.
   */
  final case class AccessDenied(message: String) extends StorageError("ACCESS_DENIED", false)

  /** A documented service limit (item size, batch size, metadata size, key length) is exceeded. */
  final case class LimitExceeded(message: String) extends StorageError("LIMIT_EXCEEDED", false)

  /** A resource (bucket, table, index) that must exist does not. */
  final case class NotFound(message: String) extends StorageError("NOT_FOUND", false)

  /** A bounded read exceeded its time budget. Not retried: the bound is the answer. */
  final case class Timeout(message: String) extends StorageError("TIMEOUT", false)

  /** Stored bytes do not match their recorded content hash. */
  final case class Corrupt(message: String) extends StorageError("CORRUPT", false)
}
