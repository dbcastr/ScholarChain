package scholarchain.services.runtime

import software.amazon.awssdk.auth.credentials.{AwsCredentialsProvider, DefaultCredentialsProvider}

import scholarchain.core.config.ServicesConfig
import scholarchain.rag.embedding.{BedrockEmbedder, BedrockInvokePort}
import scholarchain.rag.workflow.{BedrockConverseModel, BedrockConversePort, WorkflowClock}
import scholarchain.services.auth.Authenticator
import scholarchain.services.http.{LogSink, RequestIdSource}
import scholarchain.storage.common.{Clock, Sleeper}
import scholarchain.storage.aws.{AwsClientSet, AwsStorage}

/**
 * The AWS side of the six processes: SDK clients built by storage's and rag's adapters from
 * `ServicesConfig` (Region, HTTP pool and timeouts from `application.region` and
 * `storageRuntime.http`; table names from `dynamodb.tables` and `servicesRuntime.tables`; the job
 * queue from `servicesRuntime.query`; the graph on the Neptune reader endpoint; Bedrock models from
 * `models.*`), with the default credentials chain (the ECS task role in deployments). Each process
 * opens only the clients it needs: evidence, explain and jobs never open Neptune or Bedrock, and
 * only query-api and the worker open the job queue. Not exercised by `sbt check` (no AWS calls);
 * everything it hands over is composed by [[Composition]], which is tested with fakes.
 */
object AwsRuntime {

  /**
   * Largest S3 object the services read (semantic text documents, small JSON chunks). A safety
   * bound of the services, not an environment value.
   */
  val MaxObjectBytes: Long = 4L * 1024L * 1024L

  def credentials(): AwsCredentialsProvider = DefaultCredentialsProvider.builder().build()

  private def common(
      config: ServicesConfig,
      auth: Authenticator,
      creds: AwsCredentialsProvider,
      log: String => LogSink
  ): Either[String, (Common, AwsClientSet)] =
    for {
      opened <- AwsStorage.servicePorts(config, creds, MaxObjectBytes)
      (ports, clients) = opened
      storage <- Composition.storage(
        config,
        ports,
        Clock.system,
        Sleeper.blocking,
        () => scala.util.Random.nextDouble()
      )
    } yield (
      new Common(config, ports, storage, auth, Clock.system, log, RequestIdSource.system),
      clients
    )

  /** The engine of query-api and the worker: Neptune reader, Bedrock embedder and model. */
  private def engineFor(c: Common, creds: AwsCredentialsProvider) =
    for {
      g <- AwsStorage.graphExecutor(c.config.scholarChain, creds)
      (executor, graphClients) = g
      e <- BedrockEmbedder.fromConfig(c.config.scholarChain, creds)
      (embedder, embedClient) = e
      spec <- AwsStorage.spec(c.config.scholarChain, creds)
      modelClient = BedrockInvokePort.client(spec)
      model = new BedrockConverseModel(new BedrockConversePort(modelClient))
      engine <- Composition.engine(c, executor, embedder.embedQuery, model, WorkflowClock.system)
    } yield (engine, Vector[AutoCloseable](graphClients, embedClient, modelClient))

  def assemble(
      kind: ServiceKind,
      config: ServicesConfig,
      auth: Authenticator
  ): Either[String, Assembled] = {
    val creds = credentials()
    common(config, auth, creds, LogSink.slf4j).flatMap { case (c, clients) =>
      val built: Either[String, (Assembled, Vector[AutoCloseable])] = kind match {
        case ServiceKind.QueryApi =>
          for {
            q <- AwsStorage.queryJobQueue(config, creds, Composition.rejectLog(c.log("query-api")))
            (queue, queueClients) = q
            e <- engineFor(c, creds)
            (engine, engineClients) = e
          } yield (Composition.queryApi(c, engine, queue), queueClients +: engineClients)
        case ServiceKind.JobsApi => Right((Composition.jobsApi(c), Vector.empty))
        case ServiceKind.EvidenceApi => Right((Composition.evidenceApi(c), Vector.empty))
        case ServiceKind.ExplainApi => Right((Composition.explainApi(c), Vector.empty))
        case ServiceKind.GraphApi =>
          AwsStorage.graphExecutor(config.scholarChain, creds).map { case (executor, g) =>
            (Composition.graphApi(c, executor), Vector(g))
          }
      }
      built match {
        case Left(e) =>
          clients.close()
          Left(e)
        case Right((a, extra)) =>
          Right(new Assembled(
            a.kind,
            a.pipeline,
            a.health,
            a.limits,
            a.warmUpSteps,
            (extra :+ clients).map(x => () => x.close())
          ))
      }
    }
  }

  def worker(config: ServicesConfig): Either[String, WorkerRunner] = {
    val creds = credentials()
    val noAuth: Authenticator = _ => Left(scholarchain.services.auth.AuthFailure.Missing)
    common(config, noAuth, creds, LogSink.slf4j).flatMap { case (c, clients) =>
      val built = for {
        q <- AwsStorage.queryJobQueue(config, creds, Composition.rejectLog(c.log("query-worker")))
        (queue, queueClients) = q
        _ <- queue.verify().left.map(e => s"job queue verification: ${e.code}")
        e <- engineFor(c, creds)
        (engine, engineClients) = e
        w <- Composition.worker(c, engine, queue)
      } yield new WorkerRunner(
        w,
        config.servicesRuntime.http.drainSeconds,
        () => (queueClients +: engineClients :+ clients).foreach(_.close()),
        Composition.workerWarmUp(c)
      )
      built.left.foreach(_ => clients.close())
      built
    }
  }
}
