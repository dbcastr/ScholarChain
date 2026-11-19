package scholarchain.storage.cli

import scala.util.control.NonFatal

import scholarchain.core.config.{ConfigLoader, ScholarChainConfig}
import scholarchain.storage.{StorageComponents, StoragePorts}
import scholarchain.storage.aws.{AwsStorage, S3ObjectStore}
import scholarchain.storage.common.{Clock, Sleeper, StorageError}
import scholarchain.storage.neptune.NeptuneBulkLoader
import software.amazon.awssdk.auth.credentials.{AwsCredentialsProvider, DefaultCredentialsProvider}

/**
 * Exit codes of the storage loader entry points. Every code is distinct and stable; Step Functions
 * and the ECS task definitions match on them.
 */
object ExitCodes {

  /** Loaded (or found already loaded); rejects within `--max-rejects`. */
  val Ok = 0

  /** An unexpected internal error (a bug); the summary names only the exception class. */
  val Internal = 1

  /** Missing, unknown, repeated or malformed arguments. Nothing was read or written. */
  val Usage = 2

  /**
   * The configuration could not be loaded (`SCHOLARCHAIN_CONFIG_FILE` unset or unreadable, a
   * `SCHOLARCHAIN_*` placeholder variable unset, a section invalid) or a client could not be built
   * from it. Nothing was read or written.
   */
  val Configuration = 3

  /**
   * The input violates its contract (missing or mismatching manifest, wrong run or ER policy, over
   * the configured record bound) or more records were rejected than `--max-rejects` allows. The
   * rejects report is written. Every loader applies `--max-rejects` first to the rejects it finds
   * without a store write (validation and build rejects) and then refuses before its first Neptune,
   * DynamoDB, text-document or vector write (summary `written` or `submitted` false). Only rejects
   * found during the write can fail the bound after items were written: existing content conflicts,
   * oversize candidates of name-index-load, and for vector-load also duplicate keys inside the load
   * and service rejections.
   */
  val Input = 4

  /** A store call failed (throttled or transient after retries, access denied, not found). */
  val Store = 5

  /** A Neptune bulk-load job ended in LOAD_FAILED or another failed loader status. */
  val NeptuneLoadFailed = 6

  /** A Neptune bulk-load job did not reach a terminal status within `--max-wait-seconds`. */
  val NeptuneLoadTimeout = 7

  /**
   * A human decision is needed: an immutable record exists with other content (CONFLICT), the
   * Neptune cluster holds another graph run, or a load claim has no recorded submission.
   */
  val OperatorAction = 8

  val descriptions: Vector[(Int, String)] = Vector(
    Ok -> "ok",
    Internal -> "internal error",
    Usage -> "usage error",
    Configuration -> "configuration error",
    Input ->
      "input or contract violation, or rejects over --max-rejects (validation rejects refuse before any item is loaded)",
    Store -> "store failure",
    NeptuneLoadFailed -> "Neptune bulk load failed",
    NeptuneLoadTimeout -> "Neptune bulk load not terminal within --max-wait-seconds",
    OperatorAction -> "operator action required (conflict, cluster lock, unconfirmed load claim)"
  )
}

/** Why a command stopped. `message` never contains a secret value. */
final case class CliFailure(exitCode: Int, message: String)

object CliFailure {
  def usage(m: String): CliFailure = CliFailure(ExitCodes.Usage, m)
  def input(m: String): CliFailure = CliFailure(ExitCodes.Input, m)

  /** A store error as an exit code: CONFLICT needs a human, request errors are input errors. */
  def store(what: String, e: StorageError): CliFailure = e match {
    case _: StorageError.Conflict => CliFailure(ExitCodes.OperatorAction, s"$what: $e")
    case _: StorageError.Invalid | _: StorageError.LimitExceeded =>
      CliFailure(ExitCodes.Input, s"$what: $e")
    case _ => CliFailure(ExitCodes.Store, s"$what: $e")
  }
}

/**
 * `--name value` arguments. Every name must be declared by the command, appear at most once, and
 * have a value; anything else is a usage error.
 */
final class Flags private (values: Map[String, String]) {
  def optional(name: String): Option[String] = values.get(name)

  def required(name: String): Either[CliFailure, String] =
    values.get(name).toRight(CliFailure.usage(s"--$name is required"))

  def int(name: String, min: Int, max: Int): Either[CliFailure, Int] =
    required(name).flatMap(v =>
      v.toIntOption.filter(i => i >= min && i <= max)
        .toRight(CliFailure.usage(s"--$name must be an integer within $min..$max"))
    )
}

object Flags {
  def parse(args: Seq[String], allowed: Set[String]): Either[CliFailure, Flags] = {
    @annotation.tailrec
    def go(rest: List[String], acc: Map[String, String]): Either[CliFailure, Flags] = rest match {
      case Nil => Right(new Flags(acc))
      case flag :: tail if !flag.startsWith("--") =>
        Left(CliFailure.usage(s"unexpected argument '$flag'"))
      case flag :: tail =>
        val name = flag.drop(2)
        if (!allowed.contains(name)) Left(CliFailure.usage(s"unknown flag --$name"))
        else if (acc.contains(name)) Left(CliFailure.usage(s"--$name given twice"))
        else
          tail match {
            case v :: more if !v.startsWith("--") && v.trim.nonEmpty =>
              go(more, acc.updated(name, v))
            case _ => Left(CliFailure.usage(s"--$name needs a value"))
          }
    }
    go(args.toList, Map.empty)
  }
}

/**
 * The structured summary line every run ends with (schema `storage-loader-summary-v1`), on standard
 * output: `loaded` counts records this run created, `skipped` records found already present (or
 * collapsed duplicates; see `details`), `rejected` refused records (written to the rejects report).
 * The counts are those reached before a failure.
 */
final case class LoaderSummary(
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
  def status: String = if (exitCode == ExitCodes.Ok) "OK" else "FAILED"

  def toJson: String =
    ujson.write(
      ujson.Obj(
        "schemaVersion" -> LoaderSummary.SchemaVersion,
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

object LoaderSummary {
  val SchemaVersion = "storage-loader-summary-v1"
}

/** What a command reached: counts so far, and the failure that stopped it, if any. */
final case class CommandOutcome(
    runId: Option[String],
    loaded: Long,
    skipped: Long,
    rejected: Long,
    details: ujson.Obj,
    failure: Option[CliFailure]
)

object CommandOutcome {
  def failed(runId: Option[String], f: CliFailure): CommandOutcome =
    CommandOutcome(runId, 0, 0, 0, ujson.Obj(), Some(f))
}

/**
 * The process-level dependencies of the loaders: time, and the AWS clients opened from the
 * configuration. [[AwsLoaderRuntime]] in deployments; tests pass in-memory fakes.
 */
trait LoaderRuntime {
  def clock: Clock
  def sleeper: Sleeper
  def jitter(): Double

  /** S3, DynamoDB and S3 Vectors ports, and what closes their clients. */
  def openPorts(config: ScholarChainConfig): Either[String, (StoragePorts, AutoCloseable)]

  /** The Neptune bulk loader on the writer endpoint (`neptune-load` only). */
  def openBulkLoader(config: ScholarChainConfig): Either[String, (NeptuneBulkLoader, AutoCloseable)]
}

/**
 * The deployed runtime: the default AWS credentials chain (the ECS task role in a Fargate task; no
 * credential is read from configuration or arguments), Region and HTTP bounds from
 * `application.region` and `storageRuntime.http`, table names from `dynamodb.tables`, the Neptune
 * writer endpoint from `neptune.endpoint` and `neptune.port`. Objects up to
 * [[S3ObjectStore.MaxObjectBytesCap]] are read (Spark part files).
 */
object AwsLoaderRuntime extends LoaderRuntime {
  val clock: Clock = Clock.system
  val sleeper: Sleeper = Sleeper.blocking
  def jitter(): Double = java.util.concurrent.ThreadLocalRandom.current().nextDouble()

  private lazy val credentials: AwsCredentialsProvider =
    DefaultCredentialsProvider.builder().build()

  def openPorts(config: ScholarChainConfig): Either[String, (StoragePorts, AutoCloseable)] =
    AwsStorage.ports(config, credentials, S3ObjectStore.MaxObjectBytesCap).map {
      case (ports, clients) => (ports, clients)
    }

  def openBulkLoader(config: ScholarChainConfig)
      : Either[String, (NeptuneBulkLoader, AutoCloseable)] =
    AwsStorage.bulkLoader(config, credentials).map { case (loader, clients) => (loader, clients) }
}

/** Everything a command needs once configuration and ports are open. */
final class LoaderContext(
    val config: ScholarChainConfig,
    val components: StorageComponents,
    val runtime: LoaderRuntime,
    val log: String => Unit
)

/** One subcommand: its flags, usage text, pure argument parsing, and its run. */
trait LoaderCommand {
  type Args
  def name: String
  def flags: Set[String]
  def usage: String
  def parse(flags: Flags): Either[CliFailure, Args]
  def run(args: Args, ctx: LoaderContext): CommandOutcome
}

/**
 * The storage loader dispatcher. One main class ([[scholarchain.storage.cli.StorageLoaderMain]])
 * with five subcommands, so one ECS task definition family on the services image runs every loader
 * by changing only the command:
 *
 * {{{
 * java -cp <services assembly> scholarchain.storage.cli.StorageLoaderMain <command> --flag value...
 *   record-run-manifest  committed Spark graph run's run-manifest.json -> RunLedger (runId, MANIFEST)
 *   neptune-load     Spark graph run -> Neptune bulk load (submit, then poll to a terminal state)
 *   metrics-load     Spark researcher-metrics -> DynamoDB ResearcherMetricCache
 *   name-index-load  entity-resolution run -> DynamoDB EntityLinkCache name index
 *   vector-load      embedded-units directory -> S3 text documents and S3 Vectors
 * }}}
 *
 * Order of work: arguments are parsed first (exit 2, nothing read); then the configuration is
 * loaded exactly as the services load it, with `core` ConfigLoader from the file named by
 * `SCHOLARCHAIN_CONFIG_FILE` whose `${SCHOLARCHAIN_*}` placeholders are resolved from the
 * environment (exit 3); then the ports are opened and the command runs. No other environment
 * variable is read. The last line on standard output is the [[LoaderSummary]] JSON; progress and
 * errors go to standard error. No secret value is ever printed: configuration errors name keys,
 * never values.
 */
object LoaderCli {
  val commands: Vector[LoaderCommand] =
    Vector(
      RecordRunManifestCommand,
      NeptuneLoadCommand,
      MetricsLoadCommand,
      NameIndexLoadCommand,
      VectorLoadCommand
    )

  def usage: String =
    (Vector(
      "usage: scholarchain.storage.cli.StorageLoaderMain <command> [--flag value]...",
      "configuration: core ConfigLoader from SCHOLARCHAIN_CONFIG_FILE, placeholders from SCHOLARCHAIN_* variables",
      "commands:"
    ) ++ commands.map(c => s"  ${c.usage}") ++
      Vector("exit codes:") ++
      ExitCodes.descriptions.map { case (c, d) => s"  $c  $d" }).mkString("\n")

  /** Loads and types the configuration from `SCHOLARCHAIN_CONFIG_FILE` (the services' path). */
  def loadConfig(env: Map[String, String]): Either[CliFailure, ScholarChainConfig] =
    ConfigLoader.load(env).flatMap(ScholarChainConfig.from).left.map(errs =>
      CliFailure(
        ExitCodes.Configuration,
        "configuration: " + errs.map(e => s"${e.path}: ${e.message}").mkString("; ")
      )
    )

  /**
   * Runs one command and returns its exit code. `out` receives exactly one line, the summary; `err`
   * receives usage text, progress and error messages.
   */
  def run(
      args: Seq[String],
      env: Map[String, String],
      runtime: LoaderRuntime,
      out: String => Unit,
      err: String => Unit
  ): Int = {
    val started = runtime.clock.nowMillis()
    val commandName = args.headOption.getOrElse("")
    def finish(o: CommandOutcome): Int = {
      val code = o.failure.fold(ExitCodes.Ok)(_.exitCode)
      o.failure.foreach(f => err(s"$commandName: ${f.message}"))
      out(
        LoaderSummary(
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
      code
    }
    commands.find(_.name == commandName) match {
      case None =>
        err(usage)
        finish(CommandOutcome.failed(
          None,
          CliFailure.usage(
            if (commandName.isEmpty) "no command given" else s"unknown command '$commandName'"
          )
        ))
      case Some(cmd) =>
        val outcome =
          try execute(cmd, args.drop(1), env, runtime, err)
          catch {
            case NonFatal(e) =>
              CommandOutcome.failed(
                None,
                CliFailure(ExitCodes.Internal, s"internal error: ${e.getClass.getName}")
              )
          }
        if (outcome.failure.exists(_.exitCode == ExitCodes.Usage)) err(s"  ${cmd.usage}")
        finish(outcome)
    }
  }

  private def execute(
      cmd: LoaderCommand,
      rest: Seq[String],
      env: Map[String, String],
      runtime: LoaderRuntime,
      err: String => Unit
  ): CommandOutcome = {
    val prepared = for {
      flags <- Flags.parse(rest, cmd.flags)
      args <- cmd.parse(flags)
      config <- loadConfig(env)
    } yield (args, config)
    prepared match {
      case Left(f) => CommandOutcome.failed(None, f)
      case Right((args, config)) =>
        runtime.openPorts(config) match {
          case Left(e) =>
            CommandOutcome.failed(None, CliFailure(ExitCodes.Configuration, s"clients: $e"))
          case Right((ports, closer)) =>
            try
              StorageComponents.from(
                config,
                ports,
                runtime.clock,
                runtime.sleeper,
                () => runtime.jitter()
              ) match {
                case Left(e) =>
                  CommandOutcome.failed(
                    None,
                    CliFailure(ExitCodes.Configuration, s"configuration: $e")
                  )
                case Right(components) =>
                  cmd.run(args, new LoaderContext(config, components, runtime, err))
              }
            finally
              try closer.close()
              catch { case NonFatal(_) => () }
        }
    }
  }
}

/**
 * The main class of the storage loaders (see [[LoaderCli]] for commands, configuration and exit
 * codes). The process exits with the command's exit code.
 */
object StorageLoaderMain {
  def main(args: Array[String]): Unit = {
    val code = LoaderCli.run(
      args.toVector,
      sys.env,
      AwsLoaderRuntime,
      line => { System.out.println(line); System.out.flush() },
      line => System.err.println(line)
    )
    sys.exit(code)
  }
}
