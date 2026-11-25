package scholarchain.storage.neptune

import java.nio.charset.StandardCharsets

import scholarchain.core.config.{NeptuneConfig, NeptuneLoadParallelism}
import scholarchain.core.ids.ContentHash
import scholarchain.storage.common.StorageError
import scholarchain.storage.dynamodb.{
  ArtifactRecord,
  ArtifactRegistryRepository,
  LoadClaim,
  RunLedgerRepository,
  WriteOutcome
}
import scholarchain.storage.s3.{ObjectMetadata, ObjectStore, PutOutcome, S3Layout, S3Location}

/**
 * The body of a Neptune bulk-loader request (`POST /loader`), openCypher format. `iamRoleArn` is
 * the role attached to the cluster for reading the load prefix and `region` the cluster Region;
 * both come from configuration. `dependencies` makes the relationship load wait for the vertex
 * load. `updateSingleCardinalityProperties` stays FALSE: a reload of the same plan must not change
 * values, and a different run is refused before submission.
 */
final case class BulkLoadRequest(
    source: String,
    iamRoleArn: String,
    region: String,
    parallelism: NeptuneLoadParallelism,
    dependencies: Vector[String]
) {
  def toJson: String =
    ujson.write(
      ujson.Obj(
        "source" -> source,
        "format" -> "opencypher",
        "iamRoleArn" -> iamRoleArn,
        "region" -> region,
        "failOnError" -> "TRUE",
        "parallelism" -> parallelism.wire,
        "updateSingleCardinalityProperties" -> "FALSE",
        "queueRequest" -> "TRUE",
        "dependencies" -> ujson.Arr.from(dependencies.map(ujson.Str(_)))
      )
    )
}

object BulkLoadRequest {
  private val RoleArn = """arn:aws[a-z-]*:iam::[0-9]{12}:role/[A-Za-z0-9+=,.@_/-]{1,512}""".r
  private val Region = """[a-z]{2}(-[a-z]+)+-[0-9]""".r

  def validate(r: BulkLoadRequest): Either[String, Unit] =
    if (!r.source.startsWith("s3://") || !r.source.endsWith("/"))
      Left("source must be an s3:// prefix ending in '/'")
    else if (!RoleArn.pattern.matcher(r.iamRoleArn).matches())
      Left("iamRoleArn is not an IAM role ARN")
    else if (!Region.pattern.matcher(r.region).matches()) Left(s"region '${r.region}' is malformed")
    else Right(())
}

sealed abstract class LoadStatus(val wire: String) extends Product with Serializable
object LoadStatus {
  case object InQueue extends LoadStatus("LOAD_IN_QUEUE")
  case object InProgress extends LoadStatus("LOAD_IN_PROGRESS")
  case object Completed extends LoadStatus("LOAD_COMPLETED")
  final case class Failed(detail: String) extends LoadStatus("LOAD_FAILED")
}

/**
 * Neptune bulk-loader port. Only the loading process holds an implementation; runtime services get
 * [[GraphReader]] only, which has no write operation.
 */
trait NeptuneBulkLoader {
  def start(request: BulkLoadRequest): Either[StorageError, String]
  def status(loadId: String): Either[StorageError, LoadStatus]

  /**
   * The loader's details and first error page for `loadId` (at most `maxErrors` entries, capped at
   * [[LoadDiagnostics.MaxErrorsPerPage]]); read only after a load ends in a non-success status. The
   * default has no details beyond [[status]]; the AWS adapter asks the loader for them.
   */
  def diagnostics(loadId: String, maxErrors: Int): Either[StorageError, LoadDiagnostics] =
    status(loadId).map(s => LoadDiagnostics.statusOnly(loadId, s))
}

/** Records requests; returns deterministic load IDs; enforces the queue limit. */
final class InMemoryNeptuneBulkLoader(queueLimit: Int) extends NeptuneBulkLoader {
  private val requests = Vector.newBuilder[BulkLoadRequest]
  private var n = 0
  private val statuses = scala.collection.mutable.Map.empty[String, LoadStatus]

  def submitted: Vector[BulkLoadRequest] = synchronized(requests.result())

  def start(request: BulkLoadRequest): Either[StorageError, String] = synchronized {
    BulkLoadRequest.validate(request) match {
      case Left(m) => Left(StorageError.Invalid(m))
      case Right(())
          if statuses.values.count(s => s == LoadStatus.InQueue || s == LoadStatus.InProgress) >=
            queueLimit =>
        Left(StorageError.Throttled("loader queue is full"))
      case Right(()) =>
        n += 1
        val id = f"load-$n%08d"
        requests += request
        statuses.update(id, LoadStatus.InQueue)
        Right(id)
    }
  }

  def status(loadId: String): Either[StorageError, LoadStatus] = synchronized {
    statuses.get(loadId).toRight(StorageError.NotFound(s"load $loadId"))
  }

  def complete(loadId: String): Unit = synchronized(statuses.update(loadId, LoadStatus.Completed))
}

/**
 * What one execution of a plan did. Rerunning a completed plan yields only skips. When
 * `operatorActionRequired` is true nothing more will happen on a rerun: a human must inspect the
 * vertex load named in `vertexLoad` (see [[LoadStep.ClaimedWithoutSubmission]]).
 */
final case class LoadExecution(
    planHash: String,
    filesCreated: Int,
    filesAlreadyPresent: Int,
    vertexLoad: LoadStep,
    relationshipLoad: LoadStep
) {
  def operatorActionRequired: Boolean = (vertexLoad, relationshipLoad) match {
    case (LoadStep.ClaimedWithoutSubmission(_), _) | (_, LoadStep.ClaimedWithoutSubmission(_)) =>
      true
    case (_, LoadStep.HeldForVertices(_)) => true
    case _ => false
  }
}

sealed abstract class LoadStep extends Product with Serializable
object LoadStep {
  final case class Submitted(loadId: String) extends LoadStep
  final case class AlreadySubmitted(loadId: String) extends LoadStep

  /**
   * Claimed earlier but no submission was recorded: the loader call failed or timed out after the
   * claim (the job may or may not exist in Neptune), or the process crashed between claim and
   * submit. Never resubmitted blindly; an operator checks the cluster's loader jobs and decides.
   */
  final case class ClaimedWithoutSubmission(sourceUri: String) extends LoadStep

  /**
   * The relationship load was neither claimed nor submitted because the vertex step is not known to
   * be submitted (`vertexStep` names it). Its claim stays free, so once the operator has resolved
   * the vertex load, a rerun submits relationships with the vertex job as dependency.
   */
  final case class HeldForVertices(vertexStep: String) extends LoadStep
  case object NothingToLoad extends LoadStep
}

/**
 * Executes a [[NeptuneLoadPlan]] idempotently:
 *   1. writes every CSV file and the plan manifest with put-if-absent under
 *      `graph/neptune-load/run=<runId>/plan=<planHash>/` (identical bytes are no-ops);
 *   2. takes the cluster's graph lock: one ArtifactRegistry item `(neptune-graph/<clusterKey>,
 *      CURRENT)` written with `attribute_not_exists`, whose content is the graph run ID. The first
 *      run to write it owns the cluster; the same run again is Unchanged; any other run gets a
 *      CONFLICT, atomically, even when two loaders race. Replacing a graph needs a human-approved
 *      reset, which this code never performs. The plan of the run is then recorded as
 *      `(neptune-graph/<clusterKey>, <runId>)`;
 *   3. claims the vertex load in the RunLedger with a conditional write and submits it only on a
 *      fresh claim;
 *   4. claims and submits the relationship load, depending on the vertex load, only when the vertex
 *      step is Submitted, AlreadySubmitted or NothingToLoad. Any other vertex state (a claim
 *      without a recorded submission) leaves the relationship claim untouched and returns
 *      [[LoadStep.HeldForVertices]] for the operator.
 * The loader role ARN and the parallelism come from `core` NeptuneConfig (`bulkLoadRoleArn`,
 * `loadParallelism`); `region` is `core` ApplicationConfig `region` (the cluster's Region).
 */
final class NeptuneLoader(
    objects: ObjectStore,
    layout: S3Layout,
    ledger: RunLedgerRepository,
    registry: ArtifactRegistryRepository,
    loader: NeptuneBulkLoader,
    clusterKey: String,
    neptune: NeptuneConfig,
    region: String
) {
  private val iamRoleArn = neptune.bulkLoadRoleArn
  private val parallelism = neptune.loadParallelism
  val VertexTarget = "neptune-vertices"
  val RelationshipTarget = "neptune-relationships"

  private def lift[A](e: Either[String, A]): Either[StorageError, A] =
    e.left.map(StorageError.Invalid(_))

  private def writeFile(
      plan: NeptuneLoadPlan,
      path: String,
      bytes: Array[Byte]
  ): Either[StorageError, PutOutcome] =
    for {
      loc <- lift(layout.neptuneLoadFile(plan.graphRunId, plan.planHash, path))
      out <- objects.putIfAbsent(
        loc,
        bytes,
        ObjectMetadata(
          ContentHash.ofBytes(bytes),
          NeptuneLoadPlanner.PlanSchemaVersion,
          plan.graphRunId,
          if (path.endsWith(".csv")) "text/csv" else "application/json",
          Vector(s"plan:${plan.planHash}")
        )
      )
    } yield out

  private def prefix(plan: NeptuneLoadPlan, sub: String): Either[StorageError, S3Location] =
    lift(layout.neptuneLoadFile(plan.graphRunId, plan.planHash, s"$sub/x")).map(l =>
      l.copy(key = l.key.dropRight(1))
    )

  private def step(
      plan: NeptuneLoadPlan,
      target: String,
      source: S3Location,
      dependencies: Vector[String]
  ): Either[StorageError, LoadStep] =
    ledger.claimLoad(plan.graphRunId, target, plan.planHash, source.uri).flatMap {
      case LoadClaim.Claimed =>
        for {
          id <-
            loader.start(BulkLoadRequest(source.uri, iamRoleArn, region, parallelism, dependencies))
          _ <- ledger.recordSubmission(plan.graphRunId, target, plan.planHash, id)
        } yield LoadStep.Submitted(id)
      case LoadClaim.AlreadyClaimed(uri) =>
        ledger.submission(plan.graphRunId, target, plan.planHash).map {
          case Some(id) => LoadStep.AlreadySubmitted(id)
          case None => LoadStep.ClaimedWithoutSubmission(uri)
        }
    }

  val LockVersion = "CURRENT"

  /**
   * The cluster's graph lock (see step 2 above): a single put-if-absent item whose content is the
   * run ID, so exactly one graph run can ever hold it.
   */
  private def lockCluster(graphArtifact: String, runId: String): Either[StorageError, Unit] =
    registry.put(
      ArtifactRecord(
        graphArtifact,
        LockVersion,
        runId,
        s"neptune-graph://$clusterKey/run=$runId",
        ContentHash.ofText(s"neptune-graph-lock|$clusterKey|$runId"),
        NeptuneLoadPlanner.PlanSchemaVersion,
        "storage.neptune-loader"
      )
    ) match {
      case Right(WriteOutcome.Created | WriteOutcome.Unchanged) => Right(())
      case Left(StorageError.Conflict(_)) =>
        val holder = registry.get(graphArtifact, LockVersion).toOption.flatten.map(_.runId)
        Left(
          StorageError.Conflict(
            s"cluster $clusterKey already holds graph run ${holder.getOrElse("<unknown>")}; " +
              s"loading $runId requires a human-approved graph reset"
          )
        )
      case Left(e) => Left(e)
    }

  def execute(plan: NeptuneLoadPlan): Either[StorageError, LoadExecution] = {
    val files = (plan.nodeFiles ++ plan.relationshipFiles).map(f => f.path -> f.bytes) :+
      ("load-plan.json" -> plan.manifestJson.getBytes(StandardCharsets.UTF_8))
    val graphArtifact = s"neptune-graph/$clusterKey"
    for {
      outcomes <- files.foldLeft[Either[StorageError, Vector[PutOutcome]]](Right(Vector.empty)) {
        case (acc, (path, bytes)) => acc.flatMap(os => writeFile(plan, path, bytes).map(os :+ _))
      }
      _ <- lockCluster(graphArtifact, plan.graphRunId)
      manifestLoc <- lift(layout.neptuneLoadFile(plan.graphRunId, plan.planHash, "load-plan.json"))
      _ <- registry.put(
        ArtifactRecord(
          graphArtifact,
          plan.graphRunId,
          plan.graphRunId,
          manifestLoc.uri,
          ContentHash.ofText(plan.manifestJson),
          NeptuneLoadPlanner.PlanSchemaVersion,
          "storage.neptune-loader"
        )
      ).flatMap {
        case WriteOutcome.Created | WriteOutcome.Unchanged => Right(())
      }
      vertexSource <- prefix(plan, "nodes")
      relSource <- prefix(plan, "relationships")
      vertices <-
        if (plan.nodeFiles.isEmpty) Right(LoadStep.NothingToLoad)
        else step(plan, VertexTarget, vertexSource, Vector.empty)
      relationships <-
        if (plan.relationshipFiles.isEmpty) Right(LoadStep.NothingToLoad)
        else
          vertices match {
            case LoadStep.Submitted(id) => step(plan, RelationshipTarget, relSource, Vector(id))
            case LoadStep.AlreadySubmitted(id) =>
              step(plan, RelationshipTarget, relSource, Vector(id))
            case LoadStep.NothingToLoad => step(plan, RelationshipTarget, relSource, Vector.empty)
            case other => Right(LoadStep.HeldForVertices(other.toString))
          }
    } yield LoadExecution(
      plan.planHash,
      outcomes.count(_ == PutOutcome.Created),
      outcomes.count(_ == PutOutcome.AlreadyPresent),
      vertices,
      relationships
    )
  }
}
