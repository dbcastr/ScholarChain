package scholarchain.services.runtime

import software.amazon.awssdk.auth.credentials.{AwsCredentialsProvider, DefaultCredentialsProvider}

import scholarchain.core.config.ServicesConfig
import scholarchain.rag.embedding.{BedrockInvokePort, EmbeddingClients}
import scholarchain.rag.workflow.{BedrockConverseModel, BedrockConversePort, WorkflowClock}
import scholarchain.services.auth.Authenticator
import scholarchain.services.http.{LogSink, RequestIdSource}
import scholarchain.storage.common.{Clock, Sleeper}
import scholarchain.storage.aws.{AwsClientSet, AwsStorage}

/**
 * The AWS side of the six processes: SDK clients built by storage's and rag's adapters from
 * `ServicesConfig` (Region, HTTP pool and timeouts from `application.region` and
 * `storageRuntime.http`; table names from `dynamodb.tables` and `servicesRuntime.tables`; the job
 * queue from `servicesRuntime.query`; the graph on the Neptune reader endpoint; the synthesis model
 * from `models.*`; the query embedder from `models.embeddingProvider`), with the default
 * credentials chain (the ECS task role in deployments). Each process opens only the clients it
 * needs ([[Composition.service]], [[Composition.openWorker]]): evidence, explain and jobs never
 * open Neptune, Bedrock or the embedder, graph-api opens only Neptune, and only query-api and the
 * worker open the job queue and the query embedder (the only processes given the Voyage API key).
 * Not exercised by `sbt check` (no AWS calls); everything it hands over is composed by
 * [[Composition]], which is tested with fakes.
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
      ).left.map { e =>
        clients.close()
        e
      }
    } yield (
      new Common(config, ports, storage, auth, Clock.system, log, RequestIdSource.system),
      clients
    )

  /**
   * The AWS openers of a process, each called only by the processes that need it. The engine is the
   * Neptune reader, the configured provider's query embedder (rag's `EmbeddingClients`, with the
   * Voyage API key read from `env` under voyage; a missing key is a startup failure whose reason
   * never holds the key), and the Bedrock synthesis model.
   */
  private def openers(
      c: Common,
      creds: AwsCredentialsProvider,
      env: Map[String, String],
      service: String
  ): Composition.Openers = {
    val cfg = c.config.scholarChain
    Composition.Openers(
      jobQueue = () =>
        AwsStorage.queryJobQueue(c.config, creds, Composition.rejectLog(c.log(service))),
      engine = () =>
        Composition.openEngine(
          c,
          graph = () => AwsStorage.graphExecutor(cfg, creds),
          embedder =
            () => QueryEmbedding.open(env)(EmbeddingClients.fromConfig(cfg, creds, env)),
          model = () =>
            AwsStorage.spec(cfg, creds).map { spec =>
              val client = BedrockInvokePort.client(spec)
              (new BedrockConverseModel(new BedrockConversePort(client)), client)
            },
          WorkflowClock.system
        ),
      graph = () => AwsStorage.graphExecutor(cfg, creds)
    )
  }

  def assemble(
      kind: ServiceKind,
      config: ServicesConfig,
      auth: Authenticator,
      env: Map[String, String]
  ): Either[String, Assembled] = {
    val creds = credentials()
    common(config, auth, creds, LogSink.slf4j).flatMap { case (c, clients) =>
      Composition.service(kind, c, openers(c, creds, env, kind.id)) match {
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

  def worker(config: ServicesConfig, env: Map[String, String]): Either[String, WorkerRunner] = {
    val creds = credentials()
    val noAuth: Authenticator = _ => Left(scholarchain.services.auth.AuthFailure.Missing)
    common(config, noAuth, creds, LogSink.slf4j).flatMap { case (c, clients) =>
      Composition.openWorker(c, openers(c, creds, env, "query-worker")) match {
        case Left(e) =>
          clients.close()
          Left(e)
        case Right((w, extra)) =>
          Right(new WorkerRunner(
            w,
            config.servicesRuntime.http.drainSeconds,
            () =>
              (extra :+ clients).foreach(x =>
                try x.close()
                catch { case scala.util.control.NonFatal(_) => () }
              ),
            Composition.workerWarmUp(c)
          ))
      }
    }
  }
}
