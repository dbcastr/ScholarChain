package scholarchain.rag.embedding

import scholarchain.core.config.{BedrockEmbeddingConfig, ScholarChainConfig, VoyageEmbeddingConfig}
import scholarchain.storage.aws.AwsStorage
import scholarchain.storage.common.{Clock, Sleeper}
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider

/**
 * The transports of the embedding providers, opened only when their provider is the configured one:
 * the Bedrock Runtime `InvokeModel` port and the HTTPS port of the Voyage API. Each returns what
 * closes it.
 */
final case class EmbeddingTransports(
    bedrock: () => Either[String, (InvokeModelPort, AutoCloseable)],
    voyage: () => Either[String, (HttpPort, AutoCloseable)]
)

object EmbeddingTransports {
  private val noop: AutoCloseable = () => ()

  /**
   * The deployed transports: the Bedrock Runtime client built like the storage clients (Region and
   * `storageRuntime.http` bounds, SDK retries off, the given credentials), and the JDK HTTP client
   * with `storageRuntime.http.connectionTimeoutMs` as its connect timeout and redirects disabled.
   */
  def aws(config: ScholarChainConfig, credentials: AwsCredentialsProvider): EmbeddingTransports =
    EmbeddingTransports(
      () =>
        AwsStorage.spec(config, credentials).map { spec =>
          val client = BedrockInvokePort.client(spec)
          (new BedrockInvokePort(client), client)
        },
      () =>
        Right((
          new JdkHttpPort(
            JdkHttpPort.client(config.storageRuntime.http.connectionTimeoutMs.toLong)
          ),
          noop
        ))
    )
}

/**
 * Selection of the one embedding client of a deployment from `models.embedding` (core
 * `EmbeddingProviderConfig`). Pipeline embedding (embed-work, the direct path) and query embedding
 * (the services) build their client here from the same configuration, so they always use the same
 * provider and model version ([[EmbeddingModelVersion.fromConfig]]).
 *
 *   - `bedrock`: [[BedrockEmbedder.paced]], one Titan request per text, paced to
 *     `models.bedrock.embeddingRequestsPerMinute`;
 *   - `voyage`: [[voyage]], batched requests to `models.voyage.apiBaseUrl`, paced to
 *     `requestsPerMinute` and `tokensPerMinute`, with the API key from the environment variable
 *     [[VoyageApiKey.EnvVar]]. Document requests are bounded by `requestTimeoutSeconds`, query
 *     requests by [[EmbeddingCallPolicy.queryAttemptMs]] (at most
 *     `storageRuntime.http.apiCallAttemptTimeoutMs`), each over the whole HTTP exchange
 *     ([[JdkHttpPort]]). A missing or empty key, or a `requestTimeoutSeconds` above
 *     `storageRuntime.http.apiCallTimeoutMs` (the attempt bound `core`'s visibility-timeout rule
 *     budgets per message), refuses the client before any transport is opened.
 */
object EmbeddingClients {

  /** The Voyage API key, when the configured provider is voyage (checked at startup). */
  def apiKey(config: ScholarChainConfig, env: Map[String, String])
      : Either[String, Option[VoyageApiKey]] =
    config.models.embedding match {
      case _: VoyageEmbeddingConfig => VoyageApiKey.fromEnv(env).map(Some(_))
      case _ => Right(None)
    }

  /** The Voyage attempt bound must fit the per-attempt bound `core` budgets. */
  def checkVoyageTimeout(config: ScholarChainConfig, v: VoyageEmbeddingConfig)
      : Either[String, Unit] =
    if (
      v.requestTimeoutSeconds.toLong * 1000L <= config.storageRuntime.http.apiCallTimeoutMs.toLong
    )
      Right(())
    else
      Left(
        s"models.voyage.requestTimeoutSeconds * 1000 (${v.requestTimeoutSeconds * 1000L}) must not " +
          s"exceed storageRuntime.http.apiCallTimeoutMs (${config.storageRuntime.http.apiCallTimeoutMs}): " +
          "the core visibility-timeout rule budgets each embedding attempt at apiCallTimeoutMs"
      )

  /** The paced Voyage client over `port`. */
  def voyage(
      port: HttpPort,
      version: EmbeddingModelVersion,
      config: ScholarChainConfig,
      settings: VoyageEmbeddingConfig,
      key: VoyageApiKey,
      clock: Clock,
      sleeper: Sleeper,
      jitter: () => Double
  ): ResilientEmbeddingClient = {
    val document = settings.requestTimeoutSeconds.toLong * 1000L
    val backend = new VoyageEmbedder(
      port,
      version,
      settings,
      key,
      EmbeddingCallPolicy.queryAttemptMs(config, document)
    )
    new ResilientEmbeddingClient(
      backend,
      new EmbeddingRateLimiter(
        settings.requestsPerMinute,
        Some(settings.tokensPerMinute.toLong),
        clock,
        sleeper
      ),
      EmbeddingCallPolicy.documents(config, backend.attemptTimeoutMs),
      EmbeddingCallPolicy.queries(config, backend.queryAttemptTimeoutMs),
      clock,
      sleeper,
      jitter
    )
  }

  /** The configured provider's client over the given transports; the caller closes it. */
  def of(
      config: ScholarChainConfig,
      env: Map[String, String],
      transports: EmbeddingTransports,
      clock: Clock,
      sleeper: Sleeper,
      jitter: () => Double
  ): Either[String, (ResilientEmbeddingClient, AutoCloseable)] =
    EmbeddingModelVersion.fromConfig(config.models, config.s3Vectors).flatMap { version =>
      config.models.embedding match {
        case b: BedrockEmbeddingConfig =>
          transports.bedrock().map { case (port, closer) =>
            (
              BedrockEmbedder.paced(
                new BedrockEmbedder(port, version),
                config,
                b,
                clock,
                sleeper,
                jitter
              ),
              closer
            )
          }
        case v: VoyageEmbeddingConfig =>
          for {
            key <- VoyageApiKey.fromEnv(env)
            _ <- checkVoyageTimeout(config, v)
            opened <- transports.voyage()
          } yield (voyage(opened._1, version, config, v, key, clock, sleeper, jitter), opened._2)
      }
    }

  /**
   * The deployed client ([[EmbeddingTransports.aws]], the system clock, blocking sleeps, random
   * jitter). Services: `EmbeddingClients.fromConfig(config.scholarChain, credentials, sys.env)`,
   * then pass the client (a [[QueryEmbedder]]) to `CollaborationWorkflow.forErRun`.
   */
  def fromConfig(
      config: ScholarChainConfig,
      credentials: AwsCredentialsProvider,
      env: Map[String, String]
  ): Either[String, (ResilientEmbeddingClient, AutoCloseable)] =
    of(
      config,
      env,
      EmbeddingTransports.aws(config, credentials),
      Clock.system,
      Sleeper.blocking,
      () => java.util.concurrent.ThreadLocalRandom.current().nextDouble()
    )
}
