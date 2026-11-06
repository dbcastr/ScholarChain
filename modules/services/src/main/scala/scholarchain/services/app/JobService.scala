package scholarchain.services.app

import scholarchain.core.ids.JobId
import scholarchain.core.model.{AnswerResponse, QueryJob, QueryJobState}
import scholarchain.services.api.{JobLinks, JobResultResponse, JobStatusResponse, QueryLinks}
import scholarchain.services.http.{ApiError, ErrorDetail}
import scholarchain.services.resilience.Downstream
import scholarchain.services.resilience.Downstream.Fault
import scholarchain.storage.dynamodb.QueryJobLedgerRepository

/** The result of `GET /v1/jobs/{jobId}/result`: 200 when the job has finished, 202 before. */
final case class JobResultOutcome(status: Int, body: JobResultResponse)

/**
 * The Jobs API's application service: reads of the `query-job-v1` ledger and, for a SUCCEEDED job,
 * the audited answer through `CollaborationWorkflow.servableAnswer` (via [[AnswerEngine.stored]],
 * for the caller, who is the job's principal).
 *
 * Access is principal-scoped: a job is visible only to the principal that submitted it. A job of
 * another principal is answered exactly like a job that does not exist (404), so job IDs cannot be
 * probed across principals.
 */
final class JobService(
    ledger: QueryJobLedgerRepository,
    engine: AnswerEngine,
    store: Downstream,
    timeoutMs: Long
) {

  private def find(principalId: String, jobId: String): Either[ApiError, QueryJob] =
    if (!JobId.isValid(jobId))
      Left(ApiError.invalid(
        "a request identifier is malformed",
        ErrorDetail("jobId", "expected job-<id>")
      ))
    else
      store.call(timeoutMs)(ledger.get(jobId)) {
        case Left(e) => Left(Faults.storage(e))
        case Right(Some(j)) if j.principalId == principalId => Right(j)
        case Right(_) => Left(Fault.Client(ApiError.notFound("no job has this ID")))
      }

  def status(principalId: String, jobId: String): Either[ApiError, JobStatusResponse] =
    find(principalId, jobId).map(JobService.status)

  def result(principalId: String, jobId: String): Either[ApiError, JobResultOutcome] =
    find(principalId, jobId).flatMap { job =>
      job.state match {
        case QueryJobState.Succeeded =>
          store.call(timeoutMs)(engine.stored(job.queryId, principalId))(
            _.left.map(Faults.notServable)
          ).map(a =>
            JobResultOutcome(200, JobService.result(job, Some(a)))
          )
        case QueryJobState.Failed => Right(JobResultOutcome(200, JobService.result(job, None)))
        case _ => Right(JobResultOutcome(202, JobService.result(job, None)))
      }
    }
}

object JobService {

  def status(j: QueryJob): JobStatusResponse =
    JobStatusResponse(
      JobStatusResponse.SchemaVersion,
      j.jobId,
      j.queryId,
      j.state,
      j.stage,
      j.attempt,
      j.createdAt,
      j.updatedAt,
      j.startedAt,
      j.finishedAt,
      j.error,
      JobLinks.of(j.jobId, j.queryId)
    )

  def result(j: QueryJob, answer: Option[AnswerResponse]): JobResultResponse =
    JobResultResponse(
      JobResultResponse.SchemaVersion,
      j.jobId,
      j.queryId,
      j.state,
      answer,
      j.error,
      answer.map(QueryService.links(j.queryId, _)).getOrElse(
        QueryLinks(s"/v1/explain/${j.queryId}", Vector.empty)
      )
    )
}
