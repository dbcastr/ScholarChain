package scholarchain.services.app

import scholarchain.rag.workflow.{NotServable, WorkflowError}
import scholarchain.services.http.{ApiError, ErrorCode, ErrorDetail}
import scholarchain.services.resilience.Downstream.Fault
import scholarchain.storage.common.StorageError

/**
 * Downstream errors onto the typed API error model. The client sees a fixed message per class;
 * downstream messages (which can name tables, buckets, endpoints, or quote stored data) are never
 * returned.
 */
object Faults {

  def storage(e: StorageError): Fault = e match {
    case _: StorageError.Invalid =>
      Fault.Client(ApiError.invalid("the store rejected the request identifiers or bounds"))
    case _: StorageError.LimitExceeded =>
      Fault.Client(ApiError.unsupported(
        "the lookup exceeds its bound; name the scope explicitly",
        ErrorDetail("bundleId", "give bundleId or queryId")
      ))
    case _: StorageError.Timeout =>
      Fault.Dependency(ApiError(
        ErrorCode.Timeout,
        "the store did not answer within its time budget"
      ))
    case _: StorageError.Throttled =>
      Fault.Dependency(ApiError(
        ErrorCode.Overloaded,
        "the store is throttling requests; retry later"
      ))
    case _: StorageError.Corrupt =>
      Fault.Dependency(ApiError(
        ErrorCode.DependencyFailed,
        "a stored record failed its integrity check"
      ))
    case _ =>
      Fault.Dependency(ApiError(
        ErrorCode.DependencyFailed,
        "the store could not serve the request"
      ))
  }

  /** Workflow errors of `CollaborationWorkflow.run` (codes as defined in rag). */
  def workflow(e: WorkflowError): Fault = e.code match {
    case "INVALID_REQUEST" => Fault.Client(ApiError.invalid("the workflow rejected the query"))
    case "AUDIT_FAILED" | "ANSWER_WRITE_FAILED" =>
      Fault.Dependency(ApiError(
        ErrorCode.DependencyFailed,
        "the answer could not be audited and stored, so it is not returned; retry the request"
      ))
    case _ => Fault.Dependency(ApiError(ErrorCode.Internal, "the query workflow failed"))
  }

  /**
   * A stored answer that `CollaborationWorkflow.servableAnswer` refuses: a failed read is a
   * retryable dependency failure; anything else (missing, unaudited, hash or audit mismatch) means
   * the stored answer must not be served.
   */
  def notServable(n: NotServable): Fault = n.code match {
    case "READ_FAILED" =>
      Fault.Dependency(ApiError(
        ErrorCode.DependencyFailed,
        "the stored answer could not be read; retry later"
      ))
    case _ =>
      Fault.Dependency(ApiError(
        ErrorCode.DependencyFailed,
        "the stored answer is not servable: it is missing or failed its audit checks"
      ))
  }
}
