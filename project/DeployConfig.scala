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
 *   6. Image platform and manifest shape: every ECS runtime_platform in the top-level
 *      infra/terraform .tf files is LINUX/X86_64 (read, never written; owner infra-engineer), and
 *      the dockerLocal command passes exactly
 *      `--platform linux/amd64 --provenance=false --sbom=false`, so the image is one linux/amd64
 *      manifest with no attestation (ECR basic scanning does not scan an image index). After the
 *      build, dockerLocal also checks the stored image with checkImageInspect, judged against the
 *      image store that detectImageStore identifies from `docker info` (unknown store: fail).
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
   * Haiku 4.5 US inference profile, `policy-check` S3 roots and the dblp DTD snapshot prefix. The
   * embedding provider is `bedrock`, consistent with the Titan model ID, so the dummy configuration
   * takes the Bedrock path; the Voyage API-key secret ARN uses the same account and Region, as core
   * requires under `voyage` (agent-report-72, work order 41). They are not real resources and are
   * used only by this check.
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
    "SCHOLARCHAIN_EMBEDDING_PROVIDER" -> "bedrock",
    "SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN" ->
      "arn:aws:secretsmanager:us-east-1:000000000000:secret:scholarchain-dummy-voyage-api-key",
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
  // 6. Image platform and manifest shape (Phase 14 work order 06)
  // ---------------------------------------------------------------------------------------------

  /** ECS task platform: every runtime_platform block of the task definitions in terraformDir. */
  val ecsOperatingSystemFamily = "LINUX"
  val ecsCpuArchitecture = "X86_64"

  /** The OCI platform that matches the ECS task platform. */
  val imageOs = "linux"
  val imageArchitecture = "amd64"
  val imagePlatform = s"$imageOs/$imageArchitecture"

  /** Terraform root whose task definitions fix the ECS runtime platform (owner infra-engineer). */
  val terraformDir = "infra/terraform"

  /**
   * BuildKit output flags: exactly one platform, no provenance and no SBOM attestation. Without
   * them, Docker Engine 29 with BuildKit and the containerd image store stores the tag as an OCI
   * image index holding the image manifest and an attestation manifest, and `docker push` sends
   * that index. In the Phase 14 redeploy ECR basic scanning scanned the image manifest on push
   * (COMPLETE), not the index the tag named: the index had no scan (smoke check R2:scan,
   * ScanNotFoundException) and the attestation manifest's scan FAILED as unsupported (observed by
   * read-only inspection, infra/terraform/README.md "ECR image scanning"; that an index is never
   * scanned is an observed fact, not a documented rule for basic scanning). With these flags the
   * tag is a single image manifest, so the tag names the scanned image (observed with Docker Engine
   * 29.9.1, buildx 0.38.0, BuildKit 0.34.0).
   */
  val imageOutputArgs: Seq[String] =
    Seq("--platform", imagePlatform, "--provenance=false", "--sbom=false")

  /** The whole `docker build` command of `sbt dockerLocal`. */
  def dockerBuildCommand(root: File, context: File, gitSha: String, tag: String): Seq[String] =
    Seq("docker", "build", "--file", (root / dockerfilePath).getAbsolutePath) ++
      buildContextArgs(root) ++ imageOutputArgs ++
      Seq("--build-arg", s"GIT_SHA=$gitSha", "--tag", tag, context.getAbsolutePath)

  /** Flags that would add attestations, change the exporter, or change the builder. */
  private val forbiddenBuildFlags = Seq("--attest", "--output", "-o", "--push", "--builder")

  /**
   * A `docker build` command yields one linux/amd64 image manifest with no attestation: exactly one
   * `--platform linux/amd64`, exactly `--provenance=false` and `--sbom=false`, and none of
   * forbiddenBuildFlags.
   */
  def checkBuildCommand(cmd: Seq[String]): Seq[String] = {
    val errors = Seq.newBuilder[String]
    if (cmd.take(2) != Seq("docker", "build"))
      errors += s"not a `docker build` command: ${cmd.take(2).mkString(" ")}"
    val words = cmd.drop(2)
    def flagWords(flag: String): Seq[String] =
      words.filter(w => w == flag || w.startsWith(flag + "="))
    val platforms = words.zipWithIndex.collect {
      case ("--platform", i) => words.lift(i + 1).getOrElse("")
      case (w, _) if w.startsWith("--platform=") => w.stripPrefix("--platform=")
    }
    if (platforms != Seq(imagePlatform))
      errors +=
        s"docker build must pass exactly one `--platform $imagePlatform` (the ECS task platform $ecsOperatingSystemFamily/$ecsCpuArchitecture), found ${if (
            platforms.isEmpty
          ) "none"
          else platforms.mkString(", ")}"
    Seq("--provenance", "--sbom").foreach { flag =>
      val found = flagWords(flag)
      if (found != Seq(s"$flag=false"))
        errors +=
          s"docker build must pass exactly `$flag=false` (an attestation turns the image into an index that ECR basic scanning does not scan), found ${if (
              found.isEmpty
            ) "none"
            else found.mkString(" ")}"
    }
    forbiddenBuildFlags.flatMap(flagWords).foreach { w =>
      errors += s"docker build must not pass $w (attestations, exporter or builder are fixed)"
    }
    errors.result()
  }

  /**
   * `docker info --format` template, one line: the storage driver, `|`, and DriverStatus as JSON (a
   * list of [key, value] string pairs). The daemon's image store is identified from this, never
   * from the image itself (repair 09): with the containerd image store Docker reports DriverStatus
   * `[["driver-type","io.containerd.snapshotter.v1"]]` (observed with Docker Engine 29.9.1, driver
   * `overlayfs`); a classic graph driver reports its own status keys and no `driver-type`.
   */
  val storeInfoFormat: String = """{{.Driver}}|{{json .DriverStatus}}"""

  /** The image store of the local Docker daemon, as identified by detectImageStore. */
  sealed trait ImageStore { def label: String }
  final case class ContainerdStore(driver: String) extends ImageStore {
    def label = s"containerd ($containerdDriverType, driver $driver)"
  }
  final case class ClassicStore(driver: String) extends ImageStore {
    def label = s"classic (graph driver $driver)"
  }
  final case class UnknownStore(reason: String) extends ImageStore {
    def label = s"unknown ($reason)"
  }

  private val containerdDriverType = "io.containerd.snapshotter.v1"

  /** Docker's classic graph drivers. One of these with no `driver-type` status means classic. */
  private val classicGraphDrivers =
    Seq("overlay2", "fuse-overlayfs", "btrfs", "zfs", "vfs", "aufs", "devicemapper")

  private val jsonStr = "\"((?:[^\"\\\\]|\\\\.)*)\""
  private val statusPair = s"\\[\\s*$jsonStr\\s*,\\s*$jsonStr\\s*\\]"
  private val statusList = s"\\[\\s*(?:$statusPair\\s*(?:,\\s*$statusPair\\s*)*)?\\]"

  /**
   * Identifies the image store from one line of `docker info --format storeInfoFormat`. Containerd:
   * DriverStatus is a well-formed pair list whose only `driver-type` entry is
   * io.containerd.snapshotter.v1. Classic: a known classic graph driver, a well-formed pair list
   * with no `driver-type` entry, and no mention of containerd or a snapshotter. Anything else
   * (another driver-type, two of them, an unknown driver, malformed or missing output) is unknown,
   * which checkImageInspect rejects: the store is never guessed.
   */
  def detectImageStore(line: String): ImageStore = {
    val t = line.trim
    val bar = t.indexOf('|')
    if (bar <= 0) UnknownStore(s"unexpected docker info output: $t")
    else {
      val driver = t.substring(0, bar).trim
      val status = t.substring(bar + 1).trim
      val pairs: Option[Seq[(String, String)]] =
        if (status == "null") Some(Nil)
        else if (status.matches(statusList))
          Some(statusPair.r.findAllMatchIn(status).map(m => m.group(1) -> m.group(2)).toSeq)
        else None
      pairs match {
        case None => UnknownStore(s"unparsable DriverStatus for driver '$driver': $status")
        case Some(ps) =>
          val driverTypes = ps.filter(_._1 == "driver-type").map(_._2)
          if (driverTypes == Seq(containerdDriverType)) ContainerdStore(driver)
          else if (driverTypes.nonEmpty)
            UnknownStore(s"driver '$driver' with driver-type ${driverTypes.mkString(", ")}")
          else if (!classicGraphDrivers.contains(driver))
            UnknownStore(
              s"driver '$driver' is not a classic graph driver and reports no driver-type"
            )
          else if (
            status.toLowerCase.contains("containerd") || status.toLowerCase.contains("snapshotter")
          )
            UnknownStore(s"driver '$driver' status mentions containerd: $status")
          else ClassicStore(driver)
      }
    }
  }

  /**
   * `docker image inspect --format` template, one line of six `|`-separated fields: Id, Os,
   * Architecture, Variant, and the media type and digest of the stored top-level descriptor. The
   * Docker API sets Descriptor only for an image store that can hold multi-platform images (the
   * containerd store); whether an empty pair is acceptable is decided by the store that
   * detectImageStore identified, never by the absence itself. Map lookups with `index` because the
   * inspect document omits an empty Variant.
   */
  val inspectFormat: String =
    """{{index . "Id"}}|{{index . "Os"}}|{{index . "Architecture"}}|""" +
      """{{with index . "Variant"}}{{.}}{{end}}|""" +
      """{{with index . "Descriptor"}}{{index . "mediaType"}}{{end}}|""" +
      """{{with index . "Descriptor"}}{{index . "digest"}}{{end}}"""

  private val manifestMediaTypes = Seq(
    "application/vnd.oci.image.manifest.v1+json",
    "application/vnd.docker.distribution.manifest.v2+json"
  )
  private val indexMediaTypes = Seq(
    "application/vnd.oci.image.index.v1+json",
    "application/vnd.docker.distribution.manifest.list.v2+json"
  )

  /**
   * Judges one line of `docker image inspect --format inspectFormat <tag>` given the image store of
   * the same daemon. The local image must be linux/amd64 with no variant. Then, by store:
   *   - containerd: a Descriptor is required, and it must be a single image manifest whose digest
   *     is the image ID. The top-level descriptor is what `docker push` sends unchanged, so an
   *     index here (where BuildKit puts attestation manifests) is exactly the R2:scan failure, and
   *     a missing Descriptor (a CLI/daemon pairing that omits it) leaves the shape unverified:
   *     fail.
   *   - classic: no Descriptor is expected (the classic store holds neither an index nor an
   *     attestation; push sends one Docker schema 2 manifest). A Descriptor contradicts the store
   *     identification: fail.
   *   - unknown: fail closed.
   * Returns (errors, summary).
   */
  def checkImageInspect(tag: String, store: ImageStore, line: String): (Seq[String], String) = {
    val f = line.trim.split("\\|", -1).toSeq
    if (f.size != 6)
      (
        Seq(s"$tag: unexpected docker image inspect output (${f.size} fields, expected 6): $line"),
        ""
      )
    else {
      val Seq(id, os, arch, variant, mediaType, digest) = f
      val errors = Seq.newBuilder[String]
      if (os != imageOs || arch != imageArchitecture || variant.nonEmpty)
        errors +=
          s"$tag: platform is $os/$arch${if (variant.isEmpty) "" else "/" + variant}, expected $imagePlatform (ECS runtime_platform $ecsOperatingSystemFamily/$ecsCpuArchitecture)"
      val noDescriptor = mediaType.isEmpty && digest.isEmpty
      val shape = store match {
        case UnknownStore(reason) =>
          errors +=
            s"$tag: the Docker image store could not be identified from `docker info` ($reason), so the stored image shape cannot be verified; refusing (fail closed)"
          ""
        case ClassicStore(_) if noDescriptor =>
          "no stored descriptor (the classic store holds no index or attestation; docker push sends one Docker schema 2 manifest)"
        case ClassicStore(_) =>
          errors +=
            s"$tag: docker info identifies the classic image store, but docker image inspect reports a Descriptor ($mediaType $digest); the evidence is inconsistent, refusing (fail closed)"
          ""
        case ContainerdStore(_) if noDescriptor =>
          errors +=
            s"$tag: the containerd image store is in use but docker image inspect reports no Descriptor (a docker CLI/daemon pairing that omits it), so an image index cannot be ruled out; refusing (fail closed). Use a docker CLI whose inspect output includes Descriptor"
          ""
        case ContainerdStore(_) if manifestMediaTypes.contains(mediaType) =>
          if (digest != id)
            errors += s"$tag: top-level manifest digest $digest differs from image ID $id"
          s"single image manifest $mediaType $digest (docker push sends this manifest)"
        case ContainerdStore(_) if indexMediaTypes.contains(mediaType) =>
          errors +=
            s"$tag: stored as an image index ($mediaType $digest), which docker push sends as is; BuildKit keeps attestation manifests in it and ECR basic scanning does not scan an index. Build with ${imageOutputArgs.mkString(" ")}"
          ""
        case ContainerdStore(_) =>
          errors += s"$tag: unexpected top-level media type '$mediaType' ($digest)"
          ""
      }
      (errors.result(), s"$os/$arch, image store ${store.label}, $shape, image ID $id")
    }
  }

  /**
   * Removes `#` and `//` line comments, quote-aware (a `#` or `//` inside a string literal is
   * kept). A line whose string literal holds a template interpolation (`${` or `%{`), where nested
   * quotes would make the scan unreliable, is kept whole, so the strip can only keep text, never
   * drop text that is not a comment. Block comments are kept; anything they hold is judged as code
   * (fail closed).
   */
  def stripTfLineComments(text: String): String =
    text.split("\n", -1).map { line =>
      var inString = false
      var i = 0
      var cut = -1
      var keepWhole = false
      while (i < line.length && cut < 0 && !keepWhole) {
        val c = line.charAt(i)
        if (inString) {
          if (c == '\\') i += 1
          else if (c == '"') inString = false
          else if ((c == '$' || c == '%') && i + 1 < line.length && line.charAt(i + 1) == '{')
            keepWhole = true
        } else if (c == '"') inString = true
        else if (c == '#') cut = i
        else if (c == '/' && i + 1 < line.length && line.charAt(i + 1) == '/') cut = i
        i += 1
      }
      if (keepWhole || cut < 0) line else line.substring(0, cut)
    }.mkString("\n")

  /** `name` as a whole HCL identifier (not part of a longer name, not an attribute reference). */
  private def tfToken(name: String): String = s"(?<![A-Za-z0-9_.\\-])$name(?![A-Za-z0-9_\\-])"

  /**
   * Every `operating_system_family` and `cpu_architecture` token in the given Terraform files
   * (anywhere outside `#` and `//` line comments, at any position on a line, including single-line
   * blocks and object literals) must be an assignment `<name> = "<expected literal>"` followed only
   * by the end of the line, `,` or `}`. Any other occurrence (another value, a variable or
   * expression, a quoted or `:` key, a declaration, a mention in a string) fails closed. Every
   * `runtime_platform` token must open a literal block (`runtime_platform {`; a `dynamic` block
   * fails closed), and the numbers of runtime_platform blocks, operating_system_family assignments
   * and cpu_architecture assignments must be equal and at least one. So a single-line block, which
   * HCL limits to one argument, always fails closed, even `runtime_platform { cpu_architecture =
   * "X86_64" }`: its operating system is not stated. `files` are (relative path, content).
   */
  def checkEcsPlatform(files: Seq[(String, String)]): Seq[String] = {
    val errors = Seq.newBuilder[String]
    val code = files.map { case (rel, text) => rel -> stripTfLineComments(text) }
    def lineOf(text: String, offset: Int): Int = text.substring(0, offset).count(_ == '\n') + 1
    val counts = Seq(
      "operating_system_family" -> ecsOperatingSystemFamily,
      "cpu_architecture" -> ecsCpuArchitecture
    ).map { case (attr, expected) =>
      val literal = "\"" + expected + "\""
      val accepted =
        ("(?m)" + tfToken(attr) + "[ \\t]*=(?!=)[ \\t]*" + java.util.regex.Pattern.quote(
          literal
        ) + "(?=[ \\t]*(?:\\r?$|[,}]))").r
      val n = code.map { case (rel, text) =>
        val starts = accepted.findAllMatchIn(text).map(_.start).toSet
        val all = tfToken(attr).r.findAllMatchIn(text).toSeq
        all.filterNot(m => starts.contains(m.start)).foreach { m =>
          val rest = text.substring(m.start).takeWhile(_ != '\n').trim
          errors +=
            s"$rel:${lineOf(text, m.start)}: `$rest` is not `$attr = $literal`; the image is built for $imagePlatform ($attr = $literal), so every $attr must be that literal (change DeployConfig.imagePlatform with it)"
        }
        starts.size
      }.sum
      if (n == 0)
        errors +=
          s"no runtime_platform $attr = $literal in $terraformDir/*.tf; the image platform $imagePlatform cannot be matched to the ECS task platform"
      attr -> n
    }
    val blockRe = (tfToken("runtime_platform") + "[ \\t]*\\{").r
    val blocks = code.map { case (rel, text) =>
      val starts = blockRe.findAllMatchIn(text).map(_.start).toSet
      val all = tfToken("runtime_platform").r.findAllMatchIn(text).toSeq
      all.filterNot(m => starts.contains(m.start)).foreach { m =>
        errors +=
          s"$rel:${lineOf(text, m.start)}: runtime_platform is not a literal `runtime_platform {` block (a dynamic or computed platform cannot be matched to $imagePlatform)"
      }
      starts.size
    }.sum
    val countText =
      (("runtime_platform blocks" -> blocks) +: counts.map { case (a, n) =>
        s"$a assignments" -> n
      }).map { case (k, n) => s"$n $k" }.mkString(", ")
    if ((blocks +: counts.map(_._2)).distinct.size != 1)
      errors +=
        s"$terraformDir/*.tf: $countText; every runtime_platform block must state both operating_system_family and cpu_architecture literally (a single-line block can hold only one)"
    errors.result()
  }

  /** The top-level Terraform files of terraformDir as (relative path, content). */
  def terraformFiles(root: File)
      : Seq[(String, String)] = (root / terraformDir * "*.tf").get.sortBy(_.getName).map(f =>
    s"$terraformDir/${f.getName}" -> IO.read(f)
  )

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
          "embedding provider that is neither bedrock nor voyage",
          Some(text.getBytes(StandardCharsets.UTF_8)),
          env("SCHOLARCHAIN_EMBEDDING_PROVIDER" -> "policy-check"),
          Core,
          "ScholarChainConfig.from",
          "models.embeddingProvider"
        ),
        (
          "embedding provider voyage with the Bedrock embedding model ID",
          Some(text.getBytes(StandardCharsets.UTF_8)),
          env("SCHOLARCHAIN_EMBEDDING_PROVIDER" -> "voyage"),
          Core,
          "ScholarChainConfig.from",
          "models.embeddingModel"
        ),
        (
          "Voyage API-key secret reference that is not a Secrets Manager ARN",
          Some(text.getBytes(StandardCharsets.UTF_8)),
          env("SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN" -> "policy-check-voyage-api-key"),
          Core,
          "ScholarChainConfig.from",
          "models.voyage.apiKeySecretArn"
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

    // Build command (pure): the real command builder, then one flag broken at a time.
    val cmd = dockerBuildCommand(new File("/selftest"), new File("/selftest/ctx"), "0" * 40, "t:x")
    def without(ws: String*): Seq[String] = cmd.filterNot(ws.contains)
    def replaced(from: String, to: String*): Seq[String] =
      cmd.flatMap(w => if (w == from) to else Seq(w))
    val buildCases: Seq[(String, Seq[String], Boolean)] = Seq(
      ("the dockerLocal command", cmd, true),
      (
        "--platform=linux/amd64 form",
        without("--platform", imagePlatform) :+ s"--platform=$imagePlatform",
        true
      ),
      ("no --platform", without("--platform", imagePlatform), false),
      ("linux/arm64", replaced(imagePlatform, "linux/arm64"), false),
      ("two platforms", replaced(imagePlatform, s"$imagePlatform,linux/arm64"), false),
      ("a second --platform", cmd ++ Seq("--platform", imagePlatform), false),
      ("no --provenance=false", without("--provenance=false"), false),
      ("--provenance=mode=min", replaced("--provenance=false", "--provenance=mode=min"), false),
      ("no --sbom=false", without("--sbom=false"), false),
      ("--sbom=true", replaced("--sbom=false", "--sbom=true"), false),
      ("--attest", cmd ++ Seq("--attest", "type=provenance"), false),
      ("--output", cmd :+ "--output=type=registry", false),
      ("--push", cmd :+ "--push", false),
      ("--builder", cmd ++ Seq("--builder", "container"), false),
      ("not docker build", "docker" +: "buildx" +: cmd.drop(1), false)
    )
    buildCases.foreach { case (label, c, accept) =>
      if (checkBuildCommand(c).isEmpty != accept)
        fail(s"checkBuildCommand ${if (accept) "rejected" else "accepted"} '$label'")
    }

    // Image store identification (pure, synthetic `docker info` output).
    val containerdInfo = "overlayfs|[[\"driver-type\",\"io.containerd.snapshotter.v1\"]]"
    val classicInfo = "overlay2|[[\"Backing Filesystem\",\"extfs\"],[\"Supports d_type\"," +
      "\"true\"],[\"Using metacopy\",\"false\"],[\"Native Overlay Diff\",\"true\"]," +
      "[\"userxattr\",\"false\"]]"
    val storeCases: Seq[(String, String, String)] = Seq(
      ("containerd snapshotter (Docker 29)", containerdInfo, "containerd"),
      ("classic overlay2", classicInfo, "classic"),
      ("classic vfs, null status", "vfs|null", "classic"),
      ("containerd driver name without driver-type", "overlayfs|null", "unknown"),
      (
        "another driver-type",
        "overlayfs|[[\"driver-type\",\"io.containerd.snapshotter.v2\"]]",
        "unknown"
      ),
      (
        "two driver-type entries",
        "overlayfs|[[\"driver-type\",\"io.containerd.snapshotter.v1\"],[\"driver-type\",\"x\"]]",
        "unknown"
      ),
      (
        "classic driver whose status mentions containerd",
        "overlay2|[[\"Backing Filesystem\",\"containerd\"]]",
        "unknown"
      ),
      ("malformed status", "overlay2|[[\"Backing Filesystem\"]]", "unknown"),
      ("no driver", "|[]", "unknown"),
      ("template error text", "template parsing error: function \"x\" not defined", "unknown")
    )
    def storeKind(s: ImageStore): String = s match {
      case ContainerdStore(_) => "containerd"
      case ClassicStore(_) => "classic"
      case UnknownStore(_) => "unknown"
    }
    storeCases.foreach { case (label, line, kind) =>
      val got = storeKind(detectImageStore(line))
      if (got != kind) fail(s"detectImageStore identified '$label' as $got, expected $kind")
    }

    // Image inspect lines (pure, synthetic inspect output) under each identified store.
    val containerd = detectImageStore(containerdInfo)
    val classic = detectImageStore(classicInfo)
    val unknown = detectImageStore("overlayfs|null")
    val dm = "sha256:" + hexA
    val di = "sha256:" + hexB
    val oci = "application/vnd.oci.image.manifest.v1+json"
    val storeSpecificCases: Seq[(String, ImageStore, String, Boolean)] = Seq(
      ("classic store without Descriptor", classic, s"$dm|linux|amd64|||", true),
      ("containerd store without Descriptor", containerd, s"$dm|linux|amd64|||", false),
      ("unknown store without Descriptor", unknown, s"$dm|linux|amd64|||", false),
      ("unknown store with an OCI image manifest", unknown, s"$dm|linux|amd64||$oci|$dm", false),
      ("classic store with a Descriptor", classic, s"$dm|linux|amd64||$oci|$dm", false),
      (
        "classic store with an OCI image index",
        classic,
        s"$di|linux|amd64||application/vnd.oci.image.index.v1+json|$di",
        false
      ),
      ("classic store, arm64", classic, s"$dm|linux|arm64|||", false)
    )
    storeSpecificCases.foreach { case (label, store, line, accept) =>
      if (checkImageInspect("selftest", store, line)._1.isEmpty != accept)
        fail(s"checkImageInspect ${if (accept) "rejected" else "accepted"} '$label'")
    }
    // Under the containerd store (the store dockerLocal runs on in this project).
    val inspectCases: Seq[(String, String, Boolean)] = Seq(
      ("OCI image manifest", s"$dm|linux|amd64||$oci|$dm", true),
      (
        "Docker schema 2 manifest",
        s"$dm|linux|amd64||application/vnd.docker.distribution.manifest.v2+json|$dm",
        true
      ),
      ("seven fields", s"$dm|linux|amd64||||", false),
      ("OCI image index", s"$di|linux|amd64||application/vnd.oci.image.index.v1+json|$di", false),
      (
        "Docker manifest list",
        s"$di|linux|amd64||application/vnd.docker.distribution.manifest.list.v2+json|$di",
        false
      ),
      ("arm64", s"$dm|linux|arm64||$oci|$dm", false),
      ("windows", s"$dm|windows|amd64||$oci|$dm", false),
      ("a variant", s"$dm|linux|amd64|v2|$oci|$dm", false),
      ("manifest digest differs from the ID", s"$dm|linux|amd64||$oci|$di", false),
      ("unknown media type", s"$dm|linux|amd64||application/json|$dm", false),
      ("media type without digest", s"$dm|linux|amd64||$oci|", false),
      ("five fields", s"$dm|linux|amd64||$oci", false),
      ("template error text", "template parsing error: map has no entry for key", false)
    )
    inspectCases.foreach { case (label, line, accept) =>
      if (checkImageInspect("selftest", containerd, line)._1.isEmpty != accept)
        fail(s"checkImageInspect ${if (accept) "rejected" else "accepted"} '$label' (containerd)")
    }

    // ECS runtime platform in Terraform (pure, synthetic files).
    def tf(os: String, arch: String): (String, String) =
      "selftest/compute.tf" ->
        s"  runtime_platform {\n    operating_system_family = $os\n    cpu_architecture        = $arch\n  }\n"
    def oneLine(attr: String): (String, String) =
      "selftest/third.tf" -> s"  runtime_platform { $attr }\n"
    val linux = "\"" + ecsOperatingSystemFamily + "\""
    val x86 = "\"" + ecsCpuArchitecture + "\""
    val ecsCases: Seq[(String, Seq[(String, String)], Boolean)] = Seq(
      ("LINUX/X86_64 twice", Seq(tf(linux, x86), tf(linux, x86)), true),
      ("ARM64", Seq(tf(linux, "\"ARM64\"")), false),
      ("one of two task definitions on ARM64", Seq(tf(linux, x86), tf(linux, "\"ARM64\"")), false),
      ("Windows", Seq(tf("\"WINDOWS_SERVER_2022_CORE\"", x86)), false),
      ("architecture from a variable", Seq(tf(linux, "var.cpu_architecture")), false),
      ("no runtime_platform", Seq("selftest/compute.tf" -> "resource \"x\" \"y\" {}\n"), false),
      (
        "third task definition with a single-line ARM64 block",
        Seq(tf(linux, x86), tf(linux, x86), oneLine("cpu_architecture = \"ARM64\"")),
        false
      ),
      (
        // HCL allows one argument in a single-line block, so its operating system is never stated.
        "third task definition with a single-line X86_64 block (fails closed)",
        Seq(tf(linux, x86), tf(linux, x86), oneLine(s"cpu_architecture = $x86")),
        false
      ),
      (
        "single-line ARM64 block after a closing brace",
        Seq(
          tf(linux, x86),
          "selftest/b.tf" -> "  } runtime_platform { cpu_architecture = \"ARM64\" }\n"
        ),
        false
      ),
      (
        "ARM64 in an object literal after a string holding //",
        Seq(
          tf(linux, x86),
          "selftest/b.tf" ->
            "locals { p = { note = \"see // docs\", cpu_architecture = \"ARM64\" } }\n"
        ),
        false
      ),
      (
        "ARM64 after a string holding #",
        Seq(tf(linux, x86), "selftest/b.tf" -> "x = { a = \"#\", cpu_architecture = \"ARM64\" }\n"),
        false
      ),
      (
        "ARM64 after an interpolation holding #",
        Seq(
          tf(linux, x86),
          "selftest/b.tf" -> "x = { a = \"${\"#\"}\", cpu_architecture = \"ARM64\" }\n"
        ),
        false
      ),
      (
        "commented-out ARM64 lines",
        Seq(
          tf(linux, x86),
          "selftest/b.tf" -> "# cpu_architecture = \"ARM64\"\n  // cpu_architecture = \"ARM64\"\n"
        ),
        true
      ),
      (
        "trailing comment after the literal",
        Seq(tf(linux, x86 + " # matches imagePlatform")),
        true
      ),
      (
        "a value expression starting with the literal",
        Seq(tf(linux, x86 + " == var.a ? \"ARM64\" : " + x86)),
        false
      ),
      (
        "a quoted cpu_architecture key",
        Seq(tf(linux, x86), "selftest/b.tf" -> "x = { \"cpu_architecture\" = \"ARM64\" }\n"),
        false
      ),
      (
        "a cpu_architecture variable declaration",
        Seq(tf(linux, x86), "selftest/b.tf" -> "variable \"cpu_architecture\" {}\n"),
        false
      ),
      (
        "a dynamic runtime_platform block",
        Seq(
          tf(linux, x86),
          "selftest/b.tf" ->
            ("dynamic \"runtime_platform\" {\n  content {\n" +
              s"    operating_system_family = $linux\n    cpu_architecture = $x86\n  }\n}\n")
        ),
        false
      )
    )
    ecsCases.foreach { case (label, files, accept) =>
      if (checkEcsPlatform(files).isEmpty != accept)
        fail(s"checkEcsPlatform ${if (accept) "rejected" else "accepted"} '$label'")
    }

    errors.result()
  }

  // ---------------------------------------------------------------------------------------------
  // The gate
  // ---------------------------------------------------------------------------------------------

  /**
   * Runs rules 1 to 6 against the committed file and Dockerfile. `discoveredMainClasses` are the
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
        checkEcsPlatform(terraformFiles(root)) ++
        checkBuildCommand(dockerBuildCommand(root, scratch, "0" * 40, "scholarchain-services:x")) ++
        selfTest(text, dockerText, coreClasspath, sparkClasspath, scratch)
      val readers = (coreReaders ++ sparkReaders).map(shortName).mkString(", ")
      val summary =
        s"$sourcePath sha256=${sha256Hex(bytes)}, ${BuildPolicy.configPlaceholders(text).size} " +
          s"placeholders covered, loaded by ConfigLoader.load then $readers; $dockerfilePath " +
          s"copies it from build context $buildContextName to $imagePath (0444, root); " +
          s"pipeline main classes ${pipelineMainClasses.map(shortName).mkString(", ")}; " +
          s"dockerLocal builds ${imageOutputArgs.mkString(" ")} for ECS " +
          s"$ecsOperatingSystemFamily/$ecsCpuArchitecture in $terraformDir; self-test"
      (errors, summary)
    }
  }
}
