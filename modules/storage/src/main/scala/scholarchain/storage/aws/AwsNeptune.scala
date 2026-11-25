package scholarchain.storage.aws

import java.time.Duration

import scala.jdk.CollectionConverters.*

import scholarchain.storage.aws.AwsErrors.CallKind
import scholarchain.storage.common.StorageError
import scholarchain.storage.neptune.{
  BulkLoadRequest,
  CypherExecutor,
  CypherRequest,
  LoadDiagnostics,
  LoadStatus,
  NeptuneBulkLoader
}
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model.{
  ExecuteOpenCypherQueryRequest,
  Format,
  GetLoaderJobStatusRequest,
  Parallelism,
  StartLoaderJobRequest
}

/**
 * [[NeptuneBulkLoader]] on the Neptune data API (`neptunedata` StartLoaderJob and
 * GetLoaderJobStatus), against the cluster's writer endpoint. Only the loading process builds one;
 * runtime services never receive it.
 */
final class AwsNeptuneBulkLoader(client: NeptunedataClient) extends NeptuneBulkLoader {

  def startRequest(r: BulkLoadRequest): Either[StorageError, StartLoaderJobRequest] =
    BulkLoadRequest.validate(r).left.map(StorageError.Invalid(_)).map { _ =>
      StartLoaderJobRequest
        .builder()
        .source(r.source)
        .format(Format.OPENCYPHER)
        .s3BucketRegion(r.region)
        .iamRoleArn(r.iamRoleArn)
        .failOnError(java.lang.Boolean.TRUE)
        .parallelism(Parallelism.fromValue(r.parallelism.wire))
        .updateSingleCardinalityProperties(java.lang.Boolean.FALSE)
        .queueRequest(java.lang.Boolean.TRUE)
        .dependencies(r.dependencies.asJava)
        .build()
    }

  def start(request: BulkLoadRequest): Either[StorageError, String] =
    startRequest(request).flatMap(req =>
      AwsErrors.call("neptune:StartLoaderJob", CallKind.Write, AwsErrors.neptune)(
        client.startLoaderJob(req)
      ).flatMap { r =>
        Option(r.payload())
          .flatMap(p => Option(p.get("loadId")))
          .filter(_.nonEmpty)
          .toRight(StorageError.Corrupt("StartLoaderJob response has no loadId"))
      }
    )

  def status(loadId: String): Either[StorageError, LoadStatus] =
    AwsErrors.call("neptune:GetLoaderJobStatus", CallKind.Read, AwsErrors.neptune)(
      client.getLoaderJobStatus(GetLoaderJobStatusRequest.builder().loadId(loadId).build())
    ).flatMap { r =>
      SdkCodecs
        .fromDocument(r.payload())
        .toOption
        .flatMap(p => p.objOpt.flatMap(_.get("overallStatus")).flatMap(_.objOpt))
        .flatMap(_.get("status").flatMap(_.strOpt))
        .toRight(StorageError.Corrupt(s"load $loadId: status payload has no overallStatus.status"))
        .map(AwsNeptuneBulkLoader.statusOf)
    }

  /**
   * `GetLoaderJobStatus` with `details=true`, `errors=true`, `page=1` and `errorsPerPage` bounded
   * to 1..[[LoadDiagnostics.MaxErrorsPerPage]] (Phase 15 work order 61).
   */
  def diagnosticsRequest(loadId: String, maxErrors: Int): GetLoaderJobStatusRequest =
    GetLoaderJobStatusRequest
      .builder()
      .loadId(loadId)
      .details(java.lang.Boolean.TRUE)
      .errors(java.lang.Boolean.TRUE)
      .page(Integer.valueOf(1))
      .errorsPerPage(
        Integer.valueOf(math.max(1, math.min(maxErrors, LoadDiagnostics.MaxErrorsPerPage)))
      )
      .build()

  override def diagnostics(loadId: String, maxErrors: Int): Either[StorageError, LoadDiagnostics] =
    AwsErrors.call("neptune:GetLoaderJobStatus details", CallKind.Read, AwsErrors.neptune)(
      client.getLoaderJobStatus(diagnosticsRequest(loadId, maxErrors))
    ).flatMap { r =>
      SdkCodecs
        .fromDocument(r.payload())
        .flatMap(p => LoadDiagnostics.fromPayload(loadId, p, maxErrors))
        .left
        .map(StorageError.Corrupt(_))
    }
}

object AwsNeptuneBulkLoader {

  /**
   * Loader status strings: not started and queued are InQueue, in progress is InProgress, completed
   * is Completed, and every other value (cancelled, failed, S3 read or access errors, write
   * conflicts, unknown values) is Failed with the status string.
   */
  def statusOf(s: String): LoadStatus = s match {
    case "LOAD_NOT_STARTED" | LoadStatus.InQueue.wire => LoadStatus.InQueue
    case LoadStatus.InProgress.wire => LoadStatus.InProgress
    case LoadStatus.Completed.wire => LoadStatus.Completed
    case other => LoadStatus.Failed(other)
  }
}

/**
 * [[CypherExecutor]] on the Neptune data API (`ExecuteOpenCypherQuery`), built against the
 * cluster's reader endpoint (`NeptuneConfig.readerEndpoint`) with read-only runtime credentials.
 *
 * The template text and the JSON parameters are sent separately (parameterized openCypher). The
 * request's time budget is enforced client-side as the per-request API-call and attempt timeouts;
 * an exceeded budget is TIMEOUT and is not retried. The `neptunedata` ExecuteOpenCypherQuery
 * request has no per-query timeout field (checked against the 2.57.6 model classes), so the
 * server-side bound is the cluster's `neptune_query_timeout` parameter (Terraform, infra-engineer),
 * which must not exceed `NeptuneConfig.queryTimeoutMs`.
 */
final class AwsCypherExecutor(client: NeptunedataClient) extends CypherExecutor {

  def queryRequest(request: CypherRequest): ExecuteOpenCypherQueryRequest = {
    val budget = Duration.ofMillis(request.timeoutMs.toLong)
    ExecuteOpenCypherQueryRequest
      .builder()
      .openCypherQuery(request.text)
      .parameters(ujson.write(request.parameters))
      .overrideConfiguration(
        AwsRequestOverrideConfiguration
          .builder()
          .apiCallTimeout(budget)
          .apiCallAttemptTimeout(budget)
          .build()
      )
      .build()
  }

  def run(request: CypherRequest): Either[StorageError, Vector[ujson.Obj]] =
    if (request.timeoutMs < 1) Left(StorageError.Invalid("query time budget must be >= 1 ms"))
    else
      AwsErrors.call(
        s"neptune:ExecuteOpenCypherQuery ${request.templateId}",
        CallKind.BoundedQuery,
        AwsErrors.neptune
      )(client.executeOpenCypherQuery(queryRequest(request))).flatMap { r =>
        SdkCodecs.fromDocument(r.results()).left.map(StorageError.Corrupt(_)).flatMap {
          case ujson.Arr(rows) =>
            SdkCodecs
              .sequence(rows.toVector.map {
                case o: ujson.Obj => Right(o)
                case _ => Left("result row is not an object")
              })
              .left
              .map(m => StorageError.Corrupt(s"${request.templateId}: $m"))
          case ujson.Null => Right(Vector.empty)
          case _ => Left(StorageError.Corrupt(s"${request.templateId}: results is not a list"))
        }
      }
}
