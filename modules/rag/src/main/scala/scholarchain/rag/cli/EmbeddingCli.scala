package scholarchain.rag.cli

import scala.util.control.NonFatal

import scholarchain.core.config.ScholarChainConfig
import scholarchain.rag.embedding.{
  BedrockInvokePort,
  EmbeddingClients,
  EmbeddingModelVersion,
  EmbeddingTransports,
  HttpPort,
  InvokeModelPort,
  ResilientEmbeddingClient,
  VoyageApiKey
}
import scholarchain.storage.embedding.ModelBindingCheckError
import scholarchain.storage.{StorageComponents, StoragePorts}
import scholarchain.storage.aws.AwsStorage
import scholarchain.storage.cli.{
  AwsLoaderRuntime, CliFailure, CommandOutcome, ExitCodes, Flags, LoaderCli
}
import scholarchain.storage.common.{Clock, Sleeper}
import scholarchain.storage.queue.MessageQueue
import software.amazon.awssdk.auth.credentials.{AwsCredentialsProvider, DefaultCredentialsProvider}

/**
 * Exit codes of the rag embedding entry points: storage's loader codes ([[ExitCodes]], same values
 * and meanings) plus [[WorkRemaining]]. The Neptune codes 6 and 7 are never returned here.
 */
object EmbeddingExitCodes {
  val Ok: Int = ExitCodes.Ok
  val Internal: Int = ExitCodes.Internal
  val Usage: Int = ExitCodes.Usage
  val Configuration: Int = ExitCodes.Configuration
  val Input: Int = ExitCodes.Input
  val Store: Int = ExitCodes.Store
  val OperatorAction: Int = ExitCodes.OperatorAction

  /**
   * `embed-work` did not confirm a drained queue: it stopped at `--max-messages`, the wall-clock
   * bound or `--max-input-tokens`, messages remain in flight, or the queue's counts could not be
   * read because of a retryable error (throttling, a transient outage) after retries. Nothing
   * failed for good; the remaining messages stay on the queue and a rerun continues with them and
   * reads the counts again.
   */
  val WorkRemaining = 9

  val descriptions: Vector[(Int, String)] = Vector(
    Ok ->
      ("ok (embed-enqueue: units enqueued or found done; " +
        "embed-work: queue drained, confirmed by readable queue counts)"),
    Internal -> "internal error",
    Usage -> "usage error",
    Configuration -> "configuration error",
    Input ->
      ("input or contract violation, a unit or spend cap exceeded (nothing enqueued), " +
        "or rejects or dead letters over the allowed maximum"),
    Store -> "store, queue or model failure after retries",
    OperatorAction ->
      "operator action required (queue redrive mismatch, index bound to another model, conflict)",
    WorkRemaining ->
      ("embed-work stopped at a bound, with messages in flight, or with queue counts unreadable " +
        "after retryable errors, before the queue was confirmed drained; rerun to continue")
  )
}

/**
 * The summary line every run ends with (schema `rag-embedding-summary-v1`), on standard output. It
 * has exactly the fields of storage's `storage-loader-summary-v1` with the same types, so one
 * parser reads both: `schemaVersion, command, status, exitCode, runId, loaded, skipped, rejected,
 * durationMs, details, error`. `status` is `OK` (exit 0), `INCOMPLETE` (exit 9) or `FAILED`. Model
 * usage and spend are in `details` (`estimatedTokens` for `embed-enqueue`, `embedding`, and under
 * the bedrock provider also `bedrock`, for `embed-work`).
 */
final case class EmbeddingSummary(
    command: String,
    exitCode: Int,
    runId: Option[String],
    loaded: Long,
    skipped: Long,
    rejected: Long,
    durationMs: Long,
    details: ujson.Obj,
    error: Option[String]
) {
  def status: String =
    if (exitCode == EmbeddingExitCodes.Ok) "OK"
    else if (exitCode == EmbeddingExitCodes.WorkRemaining) "INCOMPLETE"
    else "FAILED"

  def toJson: String =
    ujson.write(
      ujson.Obj(
        "schemaVersion" -> EmbeddingSummary.SchemaVersion,
        "command" -> command,
        "status" -> status,
        "exitCode" -> exitCode,
        "runId" -> runId.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
        "loaded" -> loaded.toDouble,
        "skipped" -> skipped.toDouble,
        "rejected" -> rejected.toDouble,
        "durationMs" -> durationMs.toDouble,
        "details" -> details,
        "error" -> error.fold[ujson.Value](ujson.Null)(ujson.Str(_))
      )
    )
}

object EmbeddingSummary {
  val SchemaVersion = "rag-embedding-summary-v1"
}

/**
 * The process-level dependencies of the embedding entry points: time, and the clients opened from
 * the configuration. [[AwsEmbeddingRuntime]] in deployments; tests pass in-memory fakes.
 */
trait EmbeddingRuntime {
  def clock: Clock
  def sleeper: Sleeper
  def jitter(): Double

  /** S3, DynamoDB and S3 Vectors ports, and what closes their clients. */
  def openPorts(config: ScholarChainConfig): Either[String, (StoragePorts, AutoCloseable)]

  /** The SQS embedding queue port (`embeddingQueue`). */
  def openQueue(config: ScholarChainConfig): Either[String, (MessageQueue, AutoCloseable)]

  /**
   * The Bedrock Runtime `InvokeModel` port (`embed-work` only, opened only under the bedrock
   * provider).
   */
  def openModel(config: ScholarChainConfig): Either[String, (InvokeModelPort, AutoCloseable)]

  /**
   * The HTTPS port of the Voyage API (`embed-work` only, opened only under the voyage provider).
   */
  def openVoyage(config: ScholarChainConfig): Either[String, (HttpPort, AutoCloseable)]
}

/**
 * The deployed runtime: the default AWS credentials chain (the ECS task role in a Fargate task; no
 * credential is read from configuration or arguments), Region and HTTP bounds from
 * `application.region` and `storageRuntime.http` for every client. S3, DynamoDB and S3 Vectors are
 * storage's loader ports ([[AwsLoaderRuntime]]), SQS is storage's queue adapter
 * (`AwsStorage.messageQueue`), Bedrock is rag's `InvokeModel` adapter with SDK retries disabled,
 * and the Voyage API is reached with the JDK HTTP client ([[JdkHttpPort]]).
 */
object AwsEmbeddingRuntime extends EmbeddingRuntime {
  val clock: Clock = Clock.system
  val sleeper: Sleeper = Sleeper.blocking
  def jitter(): Double = java.util.concurrent.ThreadLocalRandom.current().nextDouble()

  private lazy val credentials: AwsCredentialsProvider =
    DefaultCredentialsProvider.builder().build()

  def openPorts(config: ScholarChainConfig): Either[String, (StoragePorts, AutoCloseable)] =
    AwsLoaderRuntime.openPorts(config)

  def openQueue(config: ScholarChainConfig): Either[String, (MessageQueue, AutoCloseable)] =
    AwsStorage.messageQueue(config, credentials).map { case (q, clients) => (q, clients) }

  def openModel(config: ScholarChainConfig): Either[String, (InvokeModelPort, AutoCloseable)] =
    AwsStorage.spec(config, credentials).map { spec =>
      val client = BedrockInvokePort.client(spec)
      (new BedrockInvokePort(client), client)
    }

  def openVoyage(config: ScholarChainConfig): Either[String, (HttpPort, AutoCloseable)] =
    EmbeddingTransports.aws(config, credentials).voyage()
}

/**
 * Everything a command needs once configuration and clients are open. `embedding` is the configured
 * provider's client ([[EmbeddingClients]]), present for commands that need the model.
 */
final class EmbeddingContext(
    val config: ScholarChainConfig,
    val ports: StoragePorts,
    val components: StorageComponents,
    val queue: MessageQueue,
    val embedding: Option[ResilientEmbeddingClient],
    val version: EmbeddingModelVersion,
    val runtime: EmbeddingRuntime,
    val log: String => Unit
)

/** One subcommand: its flags, usage text, pure argument parsing, and its run. */
trait EmbeddingCommand {
  type Args
  def name: String
  def flags: Set[String]
  def usage: String
  def needsModel: Boolean
  def parse(flags: Flags): Either[CliFailure, Args]
  def run(args: Args, ctx: EmbeddingContext): CommandOutcome
}

/**
 * Removes values that identify the deployment from output lines: SQS queue URLs and, once the
 * configuration is loaded, its AWS account ID (a storage error can quote a queue URL or ARN).
 * Secret values are never in the configuration, so none can reach the output.
 */
final class OutputRedactor {
  @volatile var accountId: Option[String] = None
  @volatile var apiKey: Option[VoyageApiKey] = None
  private val QueueUrl = """https://sqs\.[A-Za-z0-9.-]+/[0-9]{12}/[A-Za-z0-9_-]{1,80}""".r

  def remember(config: ScholarChainConfig): Unit =
    accountId = Option(config.application.awsAccountId)

  /** Defensive: the Voyage API key is never printed, but any line holding it is redacted too. */
  def rememberKey(key: Option[VoyageApiKey]): Unit = apiKey = key

  def apply(line: String): String = {
    val noKey = apiKey.fold(line)(_.redact(line))
    val noUrls = QueueUrl.replaceAllIn(noKey, "<sqs-queue-url>")
    accountId.filter(_.nonEmpty).fold(noUrls)(a => noUrls.replace(a, "<account-id>"))
  }
}

/**
 * The rag embedding dispatcher: one main class ([[scholarchain.rag.cli.RagEmbeddingMain]]) with two
 * subcommands for the queued embedding path, so one ECS task definition family on the services
 * image runs both by changing only the command:
 *
 * {{{
 * java -cp <services assembly> scholarchain.rag.cli.RagEmbeddingMain <command> --flag value...
 *   embed-enqueue  Spark graph run -> rendered text units -> S3 text + SQS embedding work
 *   embed-work     SQS embedding work -> configured provider (Bedrock Titan V2 or Voyage
 *                  voyage-4-lite) -> S3 Vectors (bounded session)
 * }}}
 *
 * Order of work, as for storage's loaders: arguments are parsed first (exit 2, nothing read); then
 * the configuration is loaded with storage's `LoaderCli.loadConfig` (`core` ConfigLoader from the
 * file named by `SCHOLARCHAIN_CONFIG_FILE`, `${SCHOLARCHAIN_*}` placeholders from the environment;
 * exit 3), the embedding model version is derived from `models.embeddingModel`,
 * `models.embeddingProvider` and `s3Vectors.dimension` (exit 3), and, for a command that calls the
 * model under the voyage provider, the API key is read from [[VoyageApiKey.EnvVar]] (missing or
 * empty: exit 3, the value never printed). Then the storage clients are opened and the startup
 * model guard runs: storage's `indexBinder.checkModel` over the configured index catalog must find
 * every index unbound or bound to the configured model version (bound to another model: exit 8;
 * unreadable binding: exit 5), before any queue message, text or vector is touched. Then the queue
 * and the embedding client ([[EmbeddingClients]]) are opened and the command runs. No other
 * environment variable is read. The last line on standard output is the [[EmbeddingSummary]] JSON;
 * progress and errors go to standard error. No secret value and no retrieved text is printed.
 */
object EmbeddingCli {
  val commands: Vector[EmbeddingCommand] = Vector(EnqueueCommand, WorkCommand)

  def usage: String =
    (Vector(
      "usage: scholarchain.rag.cli.RagEmbeddingMain <command> [--flag value]...",
      "configuration: core ConfigLoader from SCHOLARCHAIN_CONFIG_FILE, placeholders from SCHOLARCHAIN_* variables",
      "commands:"
    ) ++ commands.map(c => s"  ${c.usage}") ++
      Vector("exit codes:") ++
      EmbeddingExitCodes.descriptions.map { case (c, d) => s"  $c  $d" }).mkString("\n")

  /**
   * Runs one command and returns its exit code. `out` receives exactly one line, the summary; `err`
   * receives usage text, progress and error messages.
   */
  def run(
      args: Seq[String],
      env: Map[String, String],
      runtime: EmbeddingRuntime,
      out: String => Unit,
      err: String => Unit
  ): Int = {
    val started = runtime.clock.nowMillis()
    val redact = new OutputRedactor
    val errLine: String => Unit = line => err(redact(line))
    val commandName = args.headOption.getOrElse("")
    def finish(o: CommandOutcome): Int = {
      val code = o.failure.fold(EmbeddingExitCodes.Ok)(_.exitCode)
      o.failure.foreach(f => errLine(s"$commandName: ${f.message}"))
      out(
        redact(
          EmbeddingSummary(
            if (commandName.isEmpty) "none" else commandName,
            code,
            o.runId,
            o.loaded,
            o.skipped,
            o.rejected,
            math.max(0L, runtime.clock.nowMillis() - started),
            o.details,
            o.failure.map(_.message)
          ).toJson
        )
      )
      code
    }
    commands.find(_.name == commandName) match {
      case None =>
        errLine(usage)
        finish(CommandOutcome.failed(
          None,
          CliFailure.usage(
            if (commandName.isEmpty) "no command given" else s"unknown command '$commandName'"
          )
        ))
      case Some(cmd) =>
        val outcome =
          try execute(cmd, args.drop(1), env, runtime, errLine, redact)
          catch {
            case NonFatal(e) =>
              CommandOutcome.failed(
                None,
                CliFailure(EmbeddingExitCodes.Internal, s"internal error: ${e.getClass.getName}")
              )
          }
        if (outcome.failure.exists(_.exitCode == EmbeddingExitCodes.Usage))
          errLine(s"  ${cmd.usage}")
        finish(outcome)
    }
  }

  /**
   * The startup model guard: every configured index must be unbound or bound to `version`
   * (storage's read-only `checkModel`). Bound to another model: exit 8 (a new model needs the new
   * index set); an unreadable binding: exit 5 (fail closed); a malformed label: exit 3.
   */
  def modelGuard(
      components: StorageComponents,
      version: EmbeddingModelVersion
  ): Either[CliFailure, Unit] =
    components.indexBinder.checkModel(components.vectorCatalog, version.label) match {
      case Right(_) => Right(())
      case Left(e: ModelBindingCheckError.Mismatched) =>
        Left(CliFailure(EmbeddingExitCodes.OperatorAction, s"model guard: ${e.message}"))
      case Left(e: ModelBindingCheckError.Unreadable) =>
        Left(CliFailure(EmbeddingExitCodes.Store, s"model guard: ${e.message}"))
      case Left(e: ModelBindingCheckError.InvalidModel) =>
        Left(CliFailure(EmbeddingExitCodes.Configuration, s"model guard: ${e.message}"))
    }

  private def execute(
      cmd: EmbeddingCommand,
      rest: Seq[String],
      env: Map[String, String],
      runtime: EmbeddingRuntime,
      err: String => Unit,
      redact: OutputRedactor
  ): CommandOutcome = {
    val prepared = for {
      flags <- Flags.parse(rest, cmd.flags)
      args <- cmd.parse(flags)
      config <- LoaderCli.loadConfig(env)
      _ = redact.remember(config)
      version <- EmbeddingModelVersion
        .fromConfig(config.models, config.s3Vectors)
        .left
        .map(e => CliFailure(EmbeddingExitCodes.Configuration, s"configuration: $e"))
      key <-
        if (!cmd.needsModel) Right(None)
        else
          EmbeddingClients.apiKey(config, env).left.map(e =>
            CliFailure(EmbeddingExitCodes.Configuration, s"configuration: $e")
          )
      _ = redact.rememberKey(key)
    } yield (args, config, version)
    prepared match {
      case Left(f) => CommandOutcome.failed(None, f)
      case Right((args, config, version)) =>
        val closers = scala.collection.mutable.ArrayBuffer.empty[AutoCloseable]
        def opened[A](what: String, r: Either[String, (A, AutoCloseable)]): Either[CliFailure, A] =
          r.left.map(e => CliFailure(EmbeddingExitCodes.Configuration, s"$what: $e")).map { p =>
            closers += p._2
            p._1
          }
        try {
          val ctx = for {
            ports <- opened("clients", runtime.openPorts(config))
            components <- StorageComponents
              .from(config, ports, runtime.clock, runtime.sleeper, () => runtime.jitter())
              .left
              .map(e => CliFailure(EmbeddingExitCodes.Configuration, s"configuration: $e"))
            _ <- modelGuard(components, version)
            queue <- opened("embedding queue client", runtime.openQueue(config))
            embedding <-
              if (!cmd.needsModel) Right(None)
              else
                opened(
                  "embedding client",
                  EmbeddingClients.of(
                    config,
                    env,
                    EmbeddingTransports(
                      () => runtime.openModel(config),
                      () => runtime.openVoyage(config)
                    ),
                    runtime.clock,
                    runtime.sleeper,
                    () => runtime.jitter()
                  )
                ).map(Some(_))
          } yield new EmbeddingContext(
            config,
            ports,
            components,
            queue,
            embedding,
            version,
            runtime,
            err
          )
          ctx match {
            case Left(f) => CommandOutcome.failed(None, f)
            case Right(c) => cmd.run(args, c)
          }
        } finally
          closers.reverseIterator.foreach { c =>
            try c.close()
            catch { case NonFatal(_) => () }
          }
    }
  }
}

/**
 * The main class of the rag embedding entry points (see [[EmbeddingCli]] for commands,
 * configuration and exit codes). The process exits with the command's exit code.
 */
object RagEmbeddingMain {
  def main(args: Array[String]): Unit = {
    val code = EmbeddingCli.run(
      args.toVector,
      sys.env,
      AwsEmbeddingRuntime,
      line => { System.out.println(line); System.out.flush() },
      line => System.err.println(line)
    )
    sys.exit(code)
  }
}
