import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.ZipFile

import scala.util.control.NonFatal

import sbt._

/**
 * The deployment configuration packaged into the services image (human decision D1, Phase 12) and
 * the `sbt check` gate on it (`checkDeployConfig`, which `checkBuildPolicy` depends on). Owner:
 * build-engineer. The configuration file is owned by infra-engineer; the build only reads it.
 *
 * One source of truth: `docker build` receives `infra/config` as the BuildKit named build context
 * `deploy-config` (buildContextArgs), and packaging/services/Dockerfile copies the committed file
 * from that context to imagePath. Nothing copies the file into packaging/ or the staged context.
 *
 * The gate, offline and deterministic (it reads committed files, never the environment):
 *   1. Placeholder coverage: dummyValues names exactly the ${SCHOLARCHAIN_*} placeholders of the
 *      committed file (no missing, unused, duplicate or empty entry).
 *   2. Load: the committed file is loaded, through its path, by core's own loader exactly as the
 *      runtimes load it (ConfigLoader.load with the dummy values as the environment), then read by
 *      ScholarChainConfig.from (storage and rag CLIs), ServicesRuntimeConfig.from,
 *      ServicesConfig.from (the services), HadoopConfig.from and EntityResolutionConfig.from. The
 *      Scala 2.13 build of core loads it again for Spark's GraphAnalyticsConfig.from. Every Left
 *      fails the gate with its ConfigError paths and messages (which name keys and variables, never
 *      values).
 *   3. Dockerfile: exactly one instruction writes imagePath, and it is
 *      `COPY --from=deploy-config --chmod=0444 <sourceName> <imagePath>` (root-owned, read-only to
 *      uid 10001); an earlier RUN creates its directory with `mkdir -p` (a directory that COPY
 *      creates implicitly inherits --chmod=0444 and loses its search bit); app.jar stays at
 *      imageJarPath; the last USER is 10001:10001.
 *   4. The pipeline entry points that Terraform runs from app.jar (pipelineMainClasses) are main
 *      classes of the runtime modules that the services assembly packs.
 *   5. A negative self-test (selfTest) shows that each rule rejects a broken input.
 *
 * Core's loader is reached by reflection in an isolated class loader built from the module's own
 * Runtime classpath (core for Scala 3, sparkAnalytics with core2_13 for Scala 2.13, Spark excluded
 * because it is Provided). This adds no project and no module edge (CLAUDE.md module table), and no
 * source outside the build.
 */
object DeployConfig {

  /** Directory of the committed deployment configuration (owner infra-engineer). */
  val sourceDir = "infra/config"

  /** The `course` environment's file; the only environment (agent-report-11). */
  val sourceName = "scholarchain-config-course.yaml"
  val sourcePath = s"$sourceDir/$sourceName"

  /** In-image path; Terraform's var.services_config_file (SCHOLARCHAIN_CONFIG_FILE) points here. */
  val imagePath = "/opt/scholarchain/config/scholarchain-config.yaml"

  /** In-image jar; the ECS task definitions run `java -cp <imageJarPath> <MainClass>`. */
  val imageJarPath = "/opt/scholarchain/app.jar"

  /** BuildKit named build context that maps to sourceDir. */
  val buildContextName = "deploy-config"

  /** Owner uid:gid and octal mode of imagePath in the image: root-owned, read-only to everyone. */
  val imageFileOwnerMode = "0:0:444"

  /** The fixed non-root runtime identity of the image. */
  val imageUser = "10001:10001"

  val dockerfilePath = "packaging/services/Dockerfile"

  /** Pipeline entry points run from app.jar by the ECS pipeline task definitions (decision D5). */
  val pipelineMainClasses: Seq[String] =
    Seq("scholarchain.storage.cli.StorageLoaderMain", "scholarchain.rag.cli.RagEmbeddingMain")

  /** The `docker build` arguments that make sourceDir the named context buildContextName. */
  def buildContextArgs(root: File): Seq[String] =
    Seq("--build-context", s"$buildContextName=${(root / sourceDir).getAbsolutePath}")

  private val hexA = "0123456789abcdef" * 4
  private val hexB = "fedcba9876543210" * 4
  private val sqs = "https://sqs.us-east-1.amazonaws.com/000000000000/"

  /**
   * Shape-valid dummy values, one per placeholder of the committed file (agent-report-11, "FOR
   * BUILD-ENGINEER"): one 12-digit account throughout, us-east-1, four distinct SQS URLs, run IDs
   * `run-<64 hex>`, eight distinct DynamoDB table names, Titan Text Embeddings V2 and the Claude
   * Haiku 4.5 US inference profile, `policy-check` S3 roots and the dblp DTD snapshot prefix. They
   * are not real resources and are used only by this check.
   */
  val dummyValues: Seq[(String, String)] = Seq(
    "SCHOLARCHAIN_ENVIRONMENT" -> "course",
    "SCHOLARCHAIN_AWS_REGION" -> "us-east-1",
    "SCHOLARCHAIN_AWS_ACCOUNT_ID" -> "000000000000",
    "SCHOLARCHAIN_RAW_BUCKET" -> "policy-check-raw",
    "SCHOLARCHAIN_CURATED_BUCKET" -> "policy-check-curated",
    "SCHOLARCHAIN_GRAPH_BUCKET" -> "policy-check-graph",
    "SCHOLARCHAIN_RAG_BUCKET" -> "policy-check-rag",
    "SCHOLARCHAIN_REPORTS_BUCKET" -> "policy-check-reports",
    "SCHOLARCHAIN_LOGS_BUCKET" -> "policy-check-logs",
    "SCHOLARCHAIN_NEPTUNE_ENDPOINT" ->
      "policy-check.cluster-abcdefghijkl.us-east-1.neptune.amazonaws.com",
    "SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT" ->
      "policy-check.cluster-ro-abcdefghijkl.us-east-1.neptune.amazonaws.com",
    "SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN" -> "arn:aws:iam::000000000000:role/policy-check",
    "SCHOLARCHAIN_VECTOR_BUCKET" -> "policy-check-vectors",
    "SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE" -> "policy-check-run-ledger",
    "SCHOLARCHAIN_DDB_ENTITY_LINK_CACHE_TABLE" -> "policy-check-entity-link-cache",
    "SCHOLARCHAIN_DDB_QUERY_SESSION_TABLE" -> "policy-check-query-session",
    "SCHOLARCHAIN_DDB_EVIDENCE_BUNDLE_TABLE" -> "policy-check-evidence-bundle",
    "SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE" -> "policy-check-artifact-registry",
    "SCHOLARCHAIN_DDB_RESEARCHER_METRIC_CACHE_TABLE" -> "policy-check-researcher-metric-cache",
    "SCHOLARCHAIN_EMBEDDING_QUEUE_URL" -> s"${sqs}policy-check-embedding",
    "SCHOLARCHAIN_EMBEDDING_DLQ_URL" -> s"${sqs}policy-check-embedding-dlq",
    "SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> "amazon.titan-embed-text-v2:0",
    "SCHOLARCHAIN_SYNTHESIS_MODEL_ID" -> "us.anthropic.claude-haiku-4-5-20251001-v1:0",
    "SCHOLARCHAIN_VERIFICATION_MODEL_ID" -> "us.anthropic.claude-haiku-4-5-20251001-v1:0",
    "SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID" -> s"run-$hexA",
    "SCHOLARCHAIN_SERVICES_ER_RUN_ID" -> s"run-$hexB",
    "SCHOLARCHAIN_DDB_QUERY_JOB_TABLE" -> "policy-check-query-jobs",
    "SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE" -> "policy-check-idempotency",
    "SCHOLARCHAIN_QUERY_JOB_QUEUE_URL" -> s"${sqs}policy-check-query-jobs",
    "SCHOLARCHAIN_QUERY_JOB_DLQ_URL" -> s"${sqs}policy-check-query-jobs-dlq",
    "SCHOLARCHAIN_HADOOP_INPUT_ROOT" -> "s3://policy-check-raw/",
    "SCHOLARCHAIN_HADOOP_OUTPUT_ROOT" -> "s3://policy-check-curated/curated/hadoop/",
    "SCHOLARCHAIN_DBLP_DTD_DIR" -> "s3://policy-check-raw/dblp/snapshot_date=2026-10-03/"
  )

  private val corePkg = "scholarchain.core.config."

  /** Readers applied to the Scala 3 core document (each object has `from(ConfigDocument)`). */
  val coreReaders: Seq[String] =
    Seq(
      "ScholarChainConfig",
      "ServicesRuntimeConfig",
      "ServicesConfig",
      "HadoopConfig",
      "EntityResolutionConfig"
    ).map(corePkg + _)

  /** Readers applied to the Scala 2.13 core document (Spark job). */
  val sparkReaders: Seq[String] = Seq("scholarchain.spark.config.GraphAnalyticsConfig")

  // ---------------------------------------------------------------------------------------------
  // 1. Placeholder coverage
  // ---------------------------------------------------------------------------------------------

  /** dummyValues (`values`) covers exactly the placeholders of `text`, once each, non-empty. */
  def checkCoverage(text: String, values: Seq[(String, String)]): Seq[String] = {
    val names = values.map(_._1)
    val used = BuildPolicy.configPlaceholders(text)
    if (used.isEmpty) Seq(s"$sourcePath has no $${SCHOLARCHAIN_*} placeholders; cannot verify it")
    else
      names.diff(names.distinct).distinct.map(n => s"DeployConfig.dummyValues lists $n twice") ++
        values.collect {
          case (n, v) if v.trim.isEmpty => s"DeployConfig.dummyValues $n is empty"
        } ++
        (used -- names).toSeq.sorted.map(n =>
          s"$sourcePath uses placeholder $n, which DeployConfig.dummyValues lacks (add a shape-valid dummy value)"
        ) ++
        (names.toSet -- used).toSeq.sorted.map(n =>
          s"DeployConfig.dummyValues lists $n, which $sourcePath does not use (remove it)"
        )
  }

  // ---------------------------------------------------------------------------------------------
  // 2. Load through core's loader (reflection in an isolated class loader)
  // ---------------------------------------------------------------------------------------------

  /** One problem reported by a loader: the reader, the ConfigError path, and its message. */
  final case class Finding(reader: String, path: String, message: String) {
    override def toString: String =
      s"$reader: ${if (path.isEmpty) "<document>" else path}: $message"
  }

  /** Reflective access to Scala objects and values of one isolated class loader. */
  private final class Reflect(cl: ClassLoader) {
    def cls(name: String): Class[_] = Class.forName(name, true, cl)
    def module(name: String): AnyRef = cls(name + "$").getField("MODULE$").get(null)
    def call(target: AnyRef, method: String, args: Seq[(Class[_], AnyRef)]): AnyRef =
      target.getClass.getMethod(method, args.map(_._1): _*).invoke(target, args.map(_._2): _*)

    private val mapClass = cls("scala.collection.immutable.Map")
    private val iterableOnce = cls("scala.collection.IterableOnce")
    private val iterator = cls("scala.collection.Iterator")
    private val leftClass = cls("scala.util.Left")
    private val rightClass = cls("scala.util.Right")

    def scalaMap(entries: Seq[(String, String)]): AnyRef = {
      val update = mapClass.getMethod("updated", classOf[Object], classOf[Object])
      entries.foldLeft(call(module("scala.collection.immutable.Map"), "empty", Nil)) {
        case (m, (k, v)) => update.invoke(m, k, v)
      }
    }

    def some(x: AnyRef): AnyRef =
      cls("scala.Some").getConstructor(classOf[Object]).newInstance(x).asInstanceOf[AnyRef]

    /** A Scala `Either[Vector[ConfigError], A]`: Left as (path, message) pairs, Right as is. */
    def either(x: AnyRef): Either[Seq[(String, String)], AnyRef] = {
      val value = x.getClass.getMethod("value").invoke(x)
      if (leftClass.isInstance(x)) Left(configErrors(value))
      else if (rightClass.isInstance(x)) Right(value)
      else throw new IllegalStateException(s"expected a scala.util.Either, found ${x.getClass}")
    }

    private def configErrors(errors: AnyRef): Seq[(String, String)] = {
      val it = iterableOnce.getMethod("iterator").invoke(errors)
      val hasNext = iterator.getMethod("hasNext")
      val next = iterator.getMethod("next")
      val out = Seq.newBuilder[(String, String)]
      while (hasNext.invoke(it).asInstanceOf[Boolean]) {
        val e = next.invoke(it)
        out +=
          (e.getClass.getMethod("path").invoke(e).toString ->
            e.getClass.getMethod("message").invoke(e).toString)
      }
      out.result()
    }
  }

  private def shortName(fqcn: String): String = fqcn.substring(fqcn.lastIndexOf('.') + 1)

  private def describe(t: Throwable): String =
    s"${t.getClass.getName}${Option(t.getMessage).map(m => s": $m").getOrElse("")}"

  /**
   * Loads `file` with core's `ConfigLoader.load(env, Some(path))` from `classpath` (a module's
   * Runtime classpath, in a class loader whose parent is the platform loader, so the sbt JVM's
   * Scala 2.12 library is invisible), then applies each reader's `from(ConfigDocument)`. Returns
   * every ConfigError, labelled with `label` and the reader; empty means every reader accepted it.
   */
  def load(
      label: String,
      classpath: Seq[File],
      file: File,
      env: Seq[(String, String)],
      readers: Seq[String]
  ): Seq[Finding] = {
    val loader = new URLClassLoader(
      classpath.map(_.toURI.toURL).toArray,
      ClassLoader.getPlatformClassLoader
    )
    val thread = Thread.currentThread
    val previous = thread.getContextClassLoader
    thread.setContextClassLoader(loader)
    try {
      val r = new Reflect(loader)
      val docClass = r.cls(corePkg + "ConfigDocument")
      val loaded = r.call(
        r.module(corePkg + "ConfigLoader"),
        "load",
        Seq(
          r.cls("scala.collection.immutable.Map") -> r.scalaMap(env.sortBy(_._1)),
          r.cls("scala.Option") -> r.some(file.toPath)
        )
      )
      r.either(loaded) match {
        case Left(errors) =>
          errors.map { case (p, m) => Finding(s"$label ConfigLoader.load", p, m) }
        case Right(doc) =>
          readers.flatMap { reader =>
            val result = r.call(r.module(reader), "from", Seq(docClass -> doc))
            r.either(result).left.toSeq.flatten.map { case (p, m) =>
              Finding(s"$label ${shortName(reader)}.from", p, m)
            }
          }
      }
    } catch {
      case e: InvocationTargetException =>
        Seq(Finding(label, "", s"core's loader threw ${describe(e.getCause)}"))
      case NonFatal(e) =>
        Seq(Finding(label, "", s"cannot call core's loader reflectively: ${describe(e)}"))
      case e: LinkageError =>
        Seq(Finding(label, "", s"cannot call core's loader reflectively: ${describe(e)}"))
    } finally {
      thread.setContextClassLoader(previous)
      loader.close()
    }
  }

  /** Both loads of one file: Scala 3 core readers, then the Scala 2.13 core and Spark reader. */
  def loadAll(
      coreClasspath: Seq[File],
      sparkClasspath: Seq[File],
      file: File,
      env: Seq[(String, String)]
  ): Seq[Finding] =
    load("core", coreClasspath, file, env, coreReaders) ++
      load("core2_13", sparkClasspath, file, env, sparkReaders)

  // ---------------------------------------------------------------------------------------------
  // 3. Dockerfile
  // ---------------------------------------------------------------------------------------------

  /** A Dockerfile instruction: keyword (upper case) and the rest, continuation lines joined. */
  private final case class Instruction(keyword: String, args: String)

  private def instructions(dockerfile: String): Seq[Instruction] = {
    val logical = Seq.newBuilder[String]
    val current = new StringBuilder
    dockerfile.split("\r?\n").foreach { raw =>
      val line = raw.trim
      if (current.isEmpty && (line.isEmpty || line.startsWith("#"))) ()
      else if (line.startsWith("#")) () // comment inside a continued instruction
      else if (line.endsWith("\\")) current.append(line.dropRight(1)).append(' ')
      else {
        current.append(line)
        logical += current.toString
        current.clear()
      }
    }
    if (current.nonEmpty) logical += current.toString
    logical.result().filter(_.trim.nonEmpty).map { l =>
      val t = l.trim
      val i = t.indexWhere(_.isWhitespace)
      if (i < 0) Instruction(t.toUpperCase, "")
      else Instruction(t.substring(0, i).toUpperCase, t.substring(i).trim)
    }
  }

  /** The directory of an absolute file path, without a trailing slash. */
  private def configDirOf(path: String): String = path.substring(0, path.lastIndexOf('/'))

  /** (flags, sources, destination) of a shell-form COPY/ADD; None for the JSON form. */
  private def copyParts(args: String): Option[(Seq[String], Seq[String], String)] =
    if (args.startsWith("[")) None
    else {
      val words = args.split("\\s+").toSeq.filter(_.nonEmpty)
      val (flags, operands) = words.span(_.startsWith("--"))
      if (operands.size < 2) None else Some((flags, operands.init, operands.last))
    }

  /**
   * The Dockerfile packages the committed configuration and keeps the runtime contract: exactly one
   * COPY/ADD writes imagePath (or anything under its directory), it is `COPY --from=deploy-config
   * --chmod=0444 <sourceName> <imagePath>` with no --chown (so root owns it and uid 10001 can read
   * but not write it), it is the only instruction that reads the deploy-config context, an earlier
   * RUN creates its directory with `mkdir -p`, no RUN touches the file, app.jar is copied to
   * imageJarPath, and the last USER is imageUser.
   */
  def checkDockerfile(rel: String, dockerfile: String): Seq[String] = {
    val all = instructions(dockerfile)
    val copies = all.filter(i => i.keyword == "COPY" || i.keyword == "ADD")
    val errors = Seq.newBuilder[String]
    copies.filter(c => copyParts(c.args).isEmpty).foreach { c =>
      errors += s"$rel: ${c.keyword} ${c.args}: use the shell form `COPY [--flags] <src>... <dest>`"
    }
    val parsed = copies.flatMap(c => copyParts(c.args).map(p => (c, p)))
    val configDir = imagePath.substring(0, imagePath.lastIndexOf('/') + 1)
    val toConfig = parsed.filter { case (_, (_, _, dest)) =>
      dest == imagePath || dest.startsWith(configDir) || dest == configDir.dropRight(1)
    }
    toConfig match {
      case Seq((c, (flags, sources, dest))) =>
        val expectedFlags = Set(s"--from=$buildContextName", "--chmod=0444")
        if (c.keyword != "COPY")
          errors += s"$rel: $imagePath must be written by COPY, not ${c.keyword}"
        if (dest != imagePath)
          errors += s"$rel: the configuration must be copied to exactly $imagePath, found $dest"
        if (sources != Seq(sourceName))
          errors +=
            s"$rel: the configuration COPY must take exactly $sourceName from the $buildContextName context ($sourcePath), found ${sources.mkString(" ")}"
        if (flags.toSet != expectedFlags || flags.size != expectedFlags.size)
          errors +=
            s"$rel: the configuration COPY must have exactly the flags ${expectedFlags.toSeq.sorted.mkString(" ")} (root-owned, read-only), found ${flags.mkString(" ")}"
      case Seq() =>
        errors +=
          s"$rel: no COPY writes $imagePath; expected `COPY --from=$buildContextName --chmod=0444 $sourceName $imagePath`"
      case many =>
        errors += s"$rel: ${many.size} COPY/ADD instructions write under $configDir; expected one"
    }
    parsed.filter { case (_, (flags, _, _)) =>
      flags.contains(s"--from=$buildContextName")
    }.filterNot(toConfig.contains).foreach { case (c, _) =>
      errors +=
        s"$rel: ${c.keyword} ${c.args}: only the configuration COPY may read the $buildContextName context"
    }
    all.filter(i => i.keyword == "RUN" && i.args.contains(imagePath)).foreach { i =>
      errors +=
        s"$rel: RUN ${i.args}: no RUN may touch $imagePath (it must stay byte-identical, root-owned, mode 0444)"
    }
    // The directory must exist before the COPY: BuildKit gives a directory that COPY creates
    // implicitly the COPY's --chmod=0444, which removes its search bit (uid 10001 then cannot reach
    // the file; observed with Docker Engine 29.9.1).
    val mkdir = s"mkdir -p ${configDir.dropRight(1)}"
    val copyIndex = toConfig.headOption.map(t => all.indexOf(t._1)).getOrElse(-1)
    val mkdirIndex = all.indexWhere(i =>
      i.keyword == "RUN" && i.args.split("\\s*&&\\s*").exists(_.trim == mkdir)
    )
    if (copyIndex >= 0 && (mkdirIndex < 0 || mkdirIndex > copyIndex))
      errors +=
        s"$rel: a RUN before the configuration COPY must create its directory with `$mkdir` (otherwise COPY creates it with mode 0444 and uid 10001 cannot reach the file)"
    parsed.filter { case (_, (_, _, dest)) => dest == imageJarPath } match {
      case Seq((c, (flags, sources, _)))
          if c.keyword == "COPY" && flags.isEmpty &&
            sources == Seq("app.jar") =>
        ()
      case Seq() =>
        errors +=
          s"$rel: no COPY writes $imageJarPath; the ECS task definitions run java -cp $imageJarPath"
      case other =>
        errors +=
          s"$rel: $imageJarPath must be written once, by `COPY app.jar $imageJarPath`, found ${other.size} instruction(s): ${other.map(
              o => s"${o._1.keyword} ${o._1.args}"
            ).mkString("; ")}"
    }
    all.filter(_.keyword == "USER").lastOption match {
      case Some(u) if u.args == imageUser => ()
      case other =>
        errors +=
          s"$rel: the last USER must be $imageUser (the configuration is read-only to it), found ${other.map(_.args).getOrElse("<none>")}"
    }
    errors.result()
  }

  // ---------------------------------------------------------------------------------------------
  // 4. Pipeline entry points and the jar
  // ---------------------------------------------------------------------------------------------

  /** pipelineMainClasses that are not among the discovered main classes of the runtime modules. */
  def checkMainClasses(discovered: Seq[String]): Seq[String] =
    pipelineMainClasses.filterNot(discovered.contains).map { m =>
      s"pipeline entry point $m is not a main class of storage or rag; the ECS pipeline task definitions run it from $imageJarPath"
    }

  /** pipelineMainClasses whose class file is missing from the built services assembly jar. */
  def missingMainClassEntries(jar: File): Seq[String] = {
    val zip = new ZipFile(jar)
    try
      pipelineMainClasses.filter(m => zip.getEntry(m.replace('.', '/') + ".class") == null)
    finally zip.close()
  }

  def sha256Hex(bytes: Array[Byte]): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).map(b => f"${b & 0xff}%02x").mkString

  // ---------------------------------------------------------------------------------------------
  // 5. Negative self-test
  // ---------------------------------------------------------------------------------------------

  /**
   * Each rule must reject a broken input, and must reject it for the expected reason: a case passes
   * only if a finding names the expected reader and ConfigError path. File mutations are anchored
   * on key names (never on values) and must match exactly once in the committed file, so a mutation
   * can never silently become a no-op. Returns one error per wrong verdict.
   */
  def selfTest(
      text: String,
      dockerfile: String,
      coreClasspath: Seq[File],
      sparkClasspath: Seq[File],
      scratch: File
  ): Seq[String] = {
    val errors = Seq.newBuilder[String]
    def fail(msg: String): Unit = errors += s"deploy config self-test: $msg"

    // Coverage (pure).
    val unlisted = "SCHOLARCHAIN_POLICY_CHECK_UNLISTED"
    val withUnlisted = text + "\npolicyCheckUnlisted: \"${" + unlisted + "}\"\n"
    val coverageCases: Seq[(String, String, Seq[(String, String)], String)] = Seq(
      ("unlisted placeholder in the file", withUnlisted, dummyValues, unlisted),
      ("dummy value missing", text, dummyValues.tail, dummyValues.head._1),
      (
        "unused dummy value",
        text,
        dummyValues :+ ("SCHOLARCHAIN_POLICY_CHECK_UNUSED" -> "x"),
        "SCHOLARCHAIN_POLICY_CHECK_UNUSED"
      ),
      ("duplicate dummy value", text, dummyValues :+ dummyValues.head, dummyValues.head._1),
      (
        "empty dummy value",
        text,
        dummyValues.updated(0, dummyValues.head._1 -> " "),
        dummyValues.head._1
      )
    )
    coverageCases.foreach { case (label, t, values, name) =>
      if (!checkCoverage(t, values).exists(_.contains(name)))
        fail(s"checkCoverage accepted '$label'")
    }

    // Loader cases: the committed file with one change, written to `scratch` and loaded by path.
    IO.delete(scratch)
    IO.createDirectory(scratch)
    def mutate(label: String, anchor: String, replacement: String): Option[String] = {
      val re = ("(?m)" + anchor).r
      val n = re.findAllMatchIn(text).size
      if (n != 1) {
        fail(
          s"'$label': anchor /$anchor/ matches $n times in $sourcePath (expected 1); update DeployConfig.selfTest"
        )
        None
      } else Some(re.replaceFirstIn(text, replacement))
    }
    def env(overrides: (String, String)*): Seq[(String, String)] =
      dummyValues.map { case (k, v) => k -> overrides.toMap.getOrElse(k, v) }
    val ledgerTable = dummyValues.toMap.apply("SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE")
    // Which loads a case runs: the Scala 3 core readers, the Scala 2.13 core and Spark reader, or both.
    val Core = Seq("core")
    val Spark = Seq("core2_13")
    val Both = Core ++ Spark
    // (label, file bytes or None if the anchor failed, environment, loads, reader, path prefix)
    val loaderCases
        : Seq[(String, Option[Array[Byte]], Seq[(String, String)], Seq[String], String, String)] =
      Seq(
        (
          "account ID that is not 12 digits",
          Some(text.getBytes(StandardCharsets.UTF_8)),
          env("SCHOLARCHAIN_AWS_ACCOUNT_ID" -> "policy-check"),
          Core,
          "ScholarChainConfig.from",
          "application.awsAccountId"
        ),
        (
          "query-job queue URL that is not an SQS URL",
          Some(text.getBytes(StandardCharsets.UTF_8)),
          env("SCHOLARCHAIN_QUERY_JOB_QUEUE_URL" -> "policy-check-query-jobs"),
          Core,
          "ServicesRuntimeConfig.from",
          "servicesRuntime.query.jobQueueUrl"
        ),
        (
          "services query-job table equal to the run-ledger table",
          Some(text.getBytes(StandardCharsets.UTF_8)),
          env("SCHOLARCHAIN_DDB_QUERY_JOB_TABLE" -> ledgerTable),
          Core,
          "ServicesConfig.from",
          "servicesRuntime.tables.queryJobs"
        ),
        (
          "unlisted placeholder (core refuses it too)",
          Some(withUnlisted.getBytes(StandardCharsets.UTF_8)),
          dummyValues,
          Both,
          "ConfigLoader.load",
          "policyCheckUnlisted"
        ),
        (
          "unsupported configVersion",
          mutate("configVersion", "^configVersion:.*$", "configVersion: \"scholarchain-config-v0\"")
            .map(_.getBytes(StandardCharsets.UTF_8)),
          dummyValues,
          Both,
          "ConfigLoader.load",
          "configVersion"
        ),
        (
          "entity-resolution thresholds out of order",
          mutate("acceptThreshold", "^(  acceptThreshold:).*$", "$1 0.0")
            .map(_.getBytes(StandardCharsets.UTF_8)),
          dummyValues,
          Core,
          "EntityResolutionConfig.from",
          "entityResolution"
        ),
        (
          "hadoop.inputRoot written as a literal",
          mutate("inputRoot", "^(  inputRoot:).*$", "$1 \"s3://policy-check-raw/\"")
            .map(_.getBytes(StandardCharsets.UTF_8)),
          dummyValues,
          Core,
          "HadoopConfig.from",
          "hadoop.inputRoot"
        ),
        (
          "sparkAnalytics.maxDriverRows below the Spark bounds",
          mutate("maxDriverRows", "^(  maxDriverRows:).*$", "$1 1")
            .map(_.getBytes(StandardCharsets.UTF_8)),
          dummyValues,
          Spark,
          "GraphAnalyticsConfig.from",
          "sparkAnalytics"
        ),
        (
          "not valid UTF-8",
          Some(text.getBytes(StandardCharsets.UTF_8) ++ Array(0xff.toByte, 0xfe.toByte)),
          dummyValues,
          Both,
          "ConfigLoader.load",
          ""
        )
      )
    loaderCases.zipWithIndex.foreach {
      case ((_, None, _, _, _, _), _) => () // the anchor failure is already reported
      case ((label, Some(bytes), environment, loads, reader, pathPrefix), i) =>
        val f = scratch / s"case-$i.yaml"
        IO.write(f, bytes)
        val runs: Seq[(String, Seq[Finding])] = loads.map {
          case "core" => "core" -> load("core", coreClasspath, f, environment, coreReaders)
          case v => v -> load(v, sparkClasspath, f, environment, sparkReaders)
        }
        runs.foreach { case (variant, findings) =>
          val expected = findings.exists(x =>
            x.reader == s"$variant $reader" && x.path.startsWith(pathPrefix)
          )
          if (!expected)
            fail(
              s"'$label' was not rejected by $variant $reader at ${if (pathPrefix.isEmpty)
                  "<document>"
                else pathPrefix}*; findings: ${if (findings.isEmpty) "none"
                else findings.mkString("; ")}"
            )
        }
    }

    // Dockerfile cases (pure, on a synthetic Dockerfile).
    val goodCopy = s"COPY --from=$buildContextName --chmod=0444 $sourceName $imagePath"
    val goodRun = s"RUN useradd scholarchain && mkdir -p ${configDirOf(imagePath)}"
    val good = Seq(
      "FROM base",
      goodRun,
      s"COPY app.jar $imageJarPath",
      goodCopy,
      s"USER $imageUser",
      s"""ENTRYPOINT ["java", "-cp", "$imageJarPath"]"""
    )
    def swap(from: String, to: String*): String =
      good.flatMap(l => if (l == from) to else Seq(l)).mkString("\n")
    val dockerCases: Seq[(String, String, Boolean)] = Seq(
      ("the expected Dockerfile", good.mkString("\n"), true),
      (
        "continuation lines and comments",
        swap(
          goodCopy,
          s"COPY --from=$buildContextName \\",
          "# read-only",
          s"  --chmod=0444 $sourceName $imagePath"
        ),
        true
      ),
      ("no configuration COPY", swap(goodCopy), false),
      (
        "copied from the main context",
        swap(goodCopy, s"COPY --chmod=0444 $sourceName $imagePath"),
        false
      ),
      (
        "another destination",
        swap(
          goodCopy,
          s"COPY --from=$buildContextName --chmod=0444 $sourceName /opt/scholarchain/config.yaml"
        ),
        false
      ),
      (
        "another source file",
        swap(
          goodCopy,
          s"COPY --from=$buildContextName --chmod=0444 local-pipeline.env.example $imagePath"
        ),
        false
      ),
      (
        "writable mode",
        swap(goodCopy, s"COPY --from=$buildContextName --chmod=0666 $sourceName $imagePath"),
        false
      ),
      (
        "no --chmod",
        swap(goodCopy, s"COPY --from=$buildContextName $sourceName $imagePath"),
        false
      ),
      (
        "owned by uid 10001",
        swap(
          goodCopy,
          s"COPY --from=$buildContextName --chmod=0444 --chown=10001:10001 $sourceName $imagePath"
        ),
        false
      ),
      ("ADD instead of COPY", swap(goodCopy, goodCopy.replaceFirst("COPY", "ADD")), false),
      ("copied twice", swap(goodCopy, goodCopy, goodCopy), false),
      (
        "a second file from the deploy-config context",
        swap(
          goodCopy,
          goodCopy,
          s"COPY --from=$buildContextName local-pipeline.env.example /tmp/x"
        ),
        false
      ),
      (
        "RUN changes the configuration",
        swap(goodCopy, goodCopy, s"RUN chmod 0666 $imagePath"),
        false
      ),
      (
        "configuration directory not created before the COPY",
        swap(goodRun, "RUN useradd scholarchain"),
        false
      ),
      (
        "configuration directory created after the COPY",
        swap(goodCopy, goodCopy, s"RUN mkdir -p ${configDirOf(imagePath)}")
          .replace(goodRun, "RUN useradd scholarchain"),
        false
      ),
      ("app.jar moved", swap(s"COPY app.jar $imageJarPath", "COPY app.jar /app.jar"), false),
      ("runs as root", swap(s"USER $imageUser", "USER root"), false),
      (
        "JSON-form configuration COPY",
        swap(goodCopy, s"""COPY ["$sourceName", "$imagePath"]"""),
        false
      )
    )
    dockerCases.foreach { case (label, d, accept) =>
      if (checkDockerfile("selftest/Dockerfile", d).isEmpty != accept)
        fail(s"checkDockerfile ${if (accept) "rejected" else "accepted"} '$label'")
    }
    if (dockerfile.isEmpty) fail(s"$dockerfilePath is empty")

    // Main classes (pure).
    if (checkMainClasses(pipelineMainClasses).nonEmpty)
      fail("checkMainClasses rejected the pipeline entry points")
    if (checkMainClasses(pipelineMainClasses.tail).isEmpty)
      fail(s"checkMainClasses accepted a missing ${pipelineMainClasses.head}")

    errors.result()
  }

  // ---------------------------------------------------------------------------------------------
  // The gate
  // ---------------------------------------------------------------------------------------------

  /**
   * Runs rules 1 to 5 against the committed file and Dockerfile. `discoveredMainClasses` are the
   * main classes of storage and rag. Returns (errors, summary).
   */
  def check(
      root: File,
      coreClasspath: Seq[File],
      sparkClasspath: Seq[File],
      discoveredMainClasses: Seq[String],
      scratch: File
  ): (Seq[String], String) = {
    val file = root / sourcePath
    val dockerfile = root / dockerfilePath
    if (!file.isFile) (Seq(s"$sourcePath is missing (owner infra-engineer)"), "")
    else if (!dockerfile.isFile) (Seq(s"$dockerfilePath is missing"), "")
    else {
      val bytes = IO.readBytes(file)
      val text = new String(bytes, StandardCharsets.UTF_8)
      val dockerText = IO.read(dockerfile)
      val coverage = checkCoverage(text, dummyValues)
      // Only a fully covered file is loaded: an unlisted placeholder is reported once, by name.
      val findings =
        if (coverage.isEmpty) loadAll(coreClasspath, sparkClasspath, file, dummyValues) else Nil
      val errors = coverage ++
        findings.map(f => s"$sourcePath does not load: $f") ++
        checkDockerfile(dockerfilePath, dockerText) ++
        checkMainClasses(discoveredMainClasses) ++
        selfTest(text, dockerText, coreClasspath, sparkClasspath, scratch)
      val readers = (coreReaders ++ sparkReaders).map(shortName).mkString(", ")
      val summary =
        s"$sourcePath sha256=${sha256Hex(bytes)}, ${BuildPolicy.configPlaceholders(text).size} " +
          s"placeholders covered, loaded by ConfigLoader.load then $readers; $dockerfilePath " +
          s"copies it from build context $buildContextName to $imagePath (0444, root); " +
          s"pipeline main classes ${pipelineMainClasses.map(shortName).mkString(", ")}; self-test"
      (errors, summary)
    }
  }
}
