// ScholarChain sbt multi-project build. Owner: build-engineer.
//
// Versions live only in project/Versions.scala (plus the checked mirrors it documents).
// The module graph mirrors the table in CLAUDE.md and is enforced by `checkBuildPolicy`
// (project/BuildPolicy.scala), which `sbt check` runs.
//
// Scala versions: Scala 3 (Versions.scala) everywhere, except the Spark job `sparkAnalytics`,
// which compiles with Versions.scala213 to match Spark on EMR (the application-specific release
// emr-spark-8.1.0 ships Scala 2.13.17 with Spark 4.1.1-amzn-0). `core` is cross-built with
// sbt-projectmatrix into two projects over the same sources: `core` (Scala 3, used by every
// other module) and `core2_13` (Scala 2.13, used only by sparkAnalytics and by the 2.13
// cross-module test project `sparkAdversarialTests`, which tests sparkAnalytics from tests/).
//
// Environment input surface: the build reads environment variables, by name, only inside the two
// opt-in AWS integration tasks, which `sbt check` never runs; each forwards the listed names that
// are set to its forked test JVM:
//   - `storageIntegration` (storage/AwsIntegration/test): the eight names in storageIntegrationEnv,
//     SCHOLARCHAIN_STORAGE_IT (enable, "1"), SCHOLARCHAIN_STORAGE_IT_PROFILE (AWS named profile),
//     SCHOLARCHAIN_STORAGE_IT_REGION, SCHOLARCHAIN_STORAGE_IT_BUCKET, SCHOLARCHAIN_STORAGE_IT_TABLE,
//     SCHOLARCHAIN_STORAGE_IT_VECTOR_BUCKET, SCHOLARCHAIN_STORAGE_IT_VECTOR_INDEX,
//     SCHOLARCHAIN_STORAGE_IT_NEPTUNE_READER. Must equal storage's IntegrationProfile.scala.
//   - `ragIntegration` (rag/AwsIntegration/test): the seven SCHOLARCHAIN_RAG_IT* names in
//     ragIntegrationEnv (must equal rag's RagIntegrationProfile.scala), SCHOLARCHAIN_CONFIG_FILE
//     (configFileEnv; must equal core's ConfigLoader.ConfigFileEnvVar), and the 33 configuration
//     placeholder names in configPlaceholderEnv (must equal the ${SCHOLARCHAIN_*} placeholders of
//     core's scholarchain-config-v1.example.yaml). Before forking, ragIntegration also reads the
//     file named by SCHOLARCHAIN_CONFIG_FILE (placeholder names only, never printing values) and
//     refuses to run if it references a placeholder outside configPlaceholderEnv.
// checkBuildPolicy fails `sbt check` if any of these lists drifts from its source of truth. Other
// external inputs: the `git` and `docker` executables on PATH (dockerLocal), and `git` with the
// repository at the build root for the job jar provenance stamp (jobGitProvenance, read by
// packageJobs and by checkBuildPolicy; project/JobProvenance.scala). The stamp's git calls run with
// every GIT_* variable removed, so no environment variable influences it. The committed deployment
// configuration infra/config/scholarchain-config-course.yaml (owner infra-engineer) is read, never
// written, by checkDeployConfig (part of `sbt check`) and is the named build context of dockerLocal
// (project/DeployConfig.scala); its placeholders are filled from fixed dummy values in that file,
// never from the environment. dockerLocal needs BuildKit (`docker build --build-context`,
// `--provenance=false`, `--sbom=false`) and reads `docker info` (storage driver and DriverStatus
// only) to identify the image store. checkDeployConfig also reads, never writes, the top-level
// infra/terraform/*.tf files (owner infra-engineer) to match the image platform (linux/amd64) to
// every ECS runtime_platform (LINUX/X86_64).

import scala.sys.process.{Process, ProcessLogger}

ThisBuild / organization := "scholarchain"
ThisBuild / version := "0.1.0"
ThisBuild / scalaVersion := Versions.scala
ThisBuild / scalafmtOnCompile := false

// projectFacts and the job-jar flags are read through ScopeFilters or other projects in
// checkBuildPolicy, which lintUnused cannot see.
Global / excludeLintKeys ++= Set(projectFacts, jobJarShadesScala)

// Memory budget: at most one forked test JVM at a time across the whole build. hadoop,
// sparkAnalytics, adversarialTests and sparkAdversarialTests each fork a test JVM with -Xmx2g
// (forkedJvmTests); with this limit `sbt test` and `sbt check` peak at the sbt JVM plus one such
// fork, whatever the number of forking projects, which fits the ~11 GB development machine. This is
// sbt's default rule (Tags.limit(Tags.ForkedTestGroup, 1)); it is stated here because the decision
// to run sparkAdversarialTests inside `sbt check` relies on it. Unforked test projects keep running
// in parallel inside the sbt JVM.
Global / concurrentRestrictions += Tags.limit(Tags.ForkedTestGroup, 1)

// Job jar provenance (jobAssemblyBase): git HEAD and dirty flag of the repository at the build
// root, read when the task runs (once per sbt command: within one command a job jar and its
// verifyJobJar check see the same values). Fails, never guesses, when git cannot answer.
ThisBuild / jobGitProvenance := JobProvenance.readGit((ThisBuild / baseDirectory).value)

// ---------------------------------------------------------------------------------------------
// Keys
// ---------------------------------------------------------------------------------------------

lazy val markTestAttempt =
  taskKey[Unit]("Touch .claude/.last-test-attempt (first step of sbt check).")
lazy val markTestRun =
  taskKey[Unit]("Touch .claude/.last-test-run; runs only after every earlier check step passed.")
lazy val checkBuildPolicy =
  taskKey[Unit]("Fail if the module graph, dependency scopes, or version pins violate policy.")
lazy val checkDeployConfig =
  taskKey[Unit]("Fail unless the packaged deployment configuration loads with core's loader.")
lazy val verifyJobJar =
  taskKey[File]("Build this EMR job jar with assembly and fail if its contents violate policy.")
lazy val jobGitProvenance =
  taskKey[JobProvenance.Git]("Git HEAD and dirty flag, read when a job jar is assembled.")
lazy val jobJarShadesScala =
  settingKey[Boolean]("True if the job jar bundles a shaded Scala runtime (Scala 3 jobs).")
lazy val emrScalaModuleJars =
  taskKey[Seq[File]]("Jars of Scala modules (org.scala-lang.modules) that EMR supplies (Provided).")
lazy val verifyServicesJar =
  taskKey[File]("Build the services assembly jar and fail if its contents violate policy.")
lazy val dockerBuildLocal =
  taskKey[String]("Build the local services image tagged with the Git SHA; returns the tag.")
lazy val hadoopLocalRunClasspath =
  taskKey[Classpath]("Classpath of the forked local hadoop/run and hadoop/runMain.")
lazy val projectFacts =
  settingKey[(String, String, Seq[ModuleID])]("(project id, scalaVersion, libraryDependencies).")

// Opt-in AWS integration tests of the storage and rag modules: same test sources and classes as
// Test (extends Test), but runs only the munit tag below. Invoked only by the `storageIntegration`
// and `ragIntegration` aliases (awsIntegrationSettings).
lazy val AwsIntegrationTest = config("awsIntegration").extend(Test)
lazy val awsIntegrationTag = "AwsIntegration"
// Names only, never values. Must equal IntegrationProfile.AllVars, i.e. the SCHOLARCHAIN_STORAGE_IT*
// names in BuildPolicy.storageIntegrationProfile; checkBuildPolicy fails `sbt check` on drift.
lazy val storageIntegrationEnv = Seq(
  "SCHOLARCHAIN_STORAGE_IT",
  "SCHOLARCHAIN_STORAGE_IT_PROFILE",
  "SCHOLARCHAIN_STORAGE_IT_REGION",
  "SCHOLARCHAIN_STORAGE_IT_BUCKET",
  "SCHOLARCHAIN_STORAGE_IT_TABLE",
  "SCHOLARCHAIN_STORAGE_IT_VECTOR_BUCKET",
  "SCHOLARCHAIN_STORAGE_IT_VECTOR_INDEX",
  "SCHOLARCHAIN_STORAGE_IT_NEPTUNE_READER"
)

// Opt-in AWS suites of rag (BedrockSmokeSuite, AwsIngestionSuite), run only by the `ragIntegration`
// alias in the same AwsIntegrationTest configuration. Names only, never values. The forwarded set
// is closed: exactly the three lists below, each checked by BuildPolicy.checkRagIntegrationEnv.
// Must equal the SCHOLARCHAIN_RAG_IT* names declared in BuildPolicy.ragIntegrationProfile (and used
// anywhere in rag's test sources).
lazy val ragIntegrationEnv = Seq(
  "SCHOLARCHAIN_RAG_IT",
  "SCHOLARCHAIN_RAG_IT_PROFILE",
  "SCHOLARCHAIN_RAG_IT_REGION",
  "SCHOLARCHAIN_RAG_IT_MODEL_ID",
  "SCHOLARCHAIN_RAG_IT_DIMENSION",
  "SCHOLARCHAIN_RAG_IT_GRAPH_RUN_ID",
  "SCHOLARCHAIN_RAG_IT_CODE_VERSION"
)
// The deployment configuration file selected by core's ConfigLoader (AwsIngestionSuite). Must equal
// ConfigLoader.ConfigFileEnvVar (BuildPolicy.configLoaderSource).
lazy val configFileEnv = "SCHOLARCHAIN_CONFIG_FILE"
// The ${SCHOLARCHAIN_*} placeholder names of configuration v1. A deployment file's placeholders
// cannot be enumerated statically, so the build forwards this fixed list, which must equal the
// placeholders of core's complete v1 example (BuildPolicy.configExample), and ragIntegration refuses
// to run a file that references any other placeholder (BuildPolicy.unforwardedPlaceholders).
lazy val configPlaceholderEnv = Seq(
  "SCHOLARCHAIN_ENVIRONMENT",
  "SCHOLARCHAIN_AWS_REGION",
  "SCHOLARCHAIN_AWS_ACCOUNT_ID",
  "SCHOLARCHAIN_RAW_BUCKET",
  "SCHOLARCHAIN_CURATED_BUCKET",
  "SCHOLARCHAIN_GRAPH_BUCKET",
  "SCHOLARCHAIN_RAG_BUCKET",
  "SCHOLARCHAIN_REPORTS_BUCKET",
  "SCHOLARCHAIN_LOGS_BUCKET",
  "SCHOLARCHAIN_NEPTUNE_ENDPOINT",
  "SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT",
  "SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN",
  "SCHOLARCHAIN_VECTOR_BUCKET",
  "SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE",
  "SCHOLARCHAIN_DDB_ENTITY_LINK_CACHE_TABLE",
  "SCHOLARCHAIN_DDB_QUERY_SESSION_TABLE",
  "SCHOLARCHAIN_DDB_EVIDENCE_BUNDLE_TABLE",
  "SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE",
  "SCHOLARCHAIN_DDB_RESEARCHER_METRIC_CACHE_TABLE",
  "SCHOLARCHAIN_EMBEDDING_QUEUE_URL",
  "SCHOLARCHAIN_EMBEDDING_DLQ_URL",
  "SCHOLARCHAIN_EMBEDDING_MODEL_ID",
  "SCHOLARCHAIN_SYNTHESIS_MODEL_ID",
  "SCHOLARCHAIN_VERIFICATION_MODEL_ID",
  "SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID",
  "SCHOLARCHAIN_SERVICES_ER_RUN_ID",
  "SCHOLARCHAIN_DDB_QUERY_JOB_TABLE",
  "SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE",
  "SCHOLARCHAIN_QUERY_JOB_QUEUE_URL",
  "SCHOLARCHAIN_QUERY_JOB_DLQ_URL",
  "SCHOLARCHAIN_HADOOP_INPUT_ROOT",
  "SCHOLARCHAIN_HADOOP_OUTPUT_ROOT",
  "SCHOLARCHAIN_DBLP_DTD_DIR"
)
lazy val ragIntegrationForwardedEnv =
  ragIntegrationEnv ++ Seq(configFileEnv) ++ configPlaceholderEnv

// The listed variables that are set when the task runs (unset names are not forwarded).
def forwardedEnv(names: Seq[String]): Map[String, String] =
  names.flatMap(n => sys.env.get(n).map(n -> _)).toMap

// Settings of a module with opt-in AWS suites tagged `AwsIntegration`:
//   - Test (and so `sbt check`) excludes the tag, so those suites never run there, whatever the
//     operator's opt-in switches say: `sbt check` is AWS-free by construction.
//   - AwsIntegrationTest runs only the tagged tests, in a forked JVM whose extra environment is
//     `env`. sbt cannot clear a forked JVM's environment, so the JVM also inherits the sbt process
//     environment; each suite reads only its documented names and skips unless enabled.
// All inside inConfig so that forkOptions reads this configuration's javaOptions and envVars
// (outside it, Defaults.forkOptionsTask would read the project-level keys instead).
def awsIntegrationSettings(env: Def.Initialize[Task[Map[String, String]]]): Seq[Setting[_]] =
  Seq(
    Test / testOptions +=
      Tests.Argument(TestFrameworks.MUnit, s"--exclude-tags=$awsIntegrationTag")
  ) ++ inConfig(AwsIntegrationTest)(
    Defaults.testTasks ++ Seq(
      testOptions :=
        Seq(Tests.Argument(TestFrameworks.MUnit, s"--include-tags=$awsIntegrationTag")),
      fork := true,
      javaOptions := Seq("-Xmx512m"),
      envVars := env.value,
      forkOptions := Defaults.forkOptionsTask.value
    )
  )

// ---------------------------------------------------------------------------------------------
// Shared settings
// ---------------------------------------------------------------------------------------------

// Same strictness intent for both compilers: fixed encoding, Java 17 platform API (-release 17),
// deprecation, feature and unchecked warnings, unused imports/privates/locals/implicits, discarded
// values, and every warning fatal. Scala 2.13 honours -release 17 (which also sets the bytecode
// target), so both compilers emit Java 17 class files for the Java 17 EMR runtime.
def scalacOptionsFor(scalaBinary: String): Seq[String] =
  if (scalaBinary == "3")
    Seq(
      "-encoding",
      "utf8",
      "-release",
      Versions.javaRelease,
      "-deprecation",
      "-feature",
      "-unchecked",
      "-Wunused:imports,privates,locals,implicits",
      "-Wvalue-discard",
      "-Werror"
    )
  else
    Seq(
      "-encoding",
      "utf8",
      "-release",
      Versions.javaRelease,
      "-deprecation",
      "-feature",
      "-unchecked",
      // Scala 3 compatible syntax where 2.13 supports it (for example `import a.*`) and Scala 3
      // migration warnings, which -Werror turns into errors. -Xsource:3 is the warning-only
      // migration mode; -Xsource:3-cross would additionally switch 2.13 to Scala 3 semantics and is
      // deliberately not used, because the shared core sources must behave identically under both
      // compilers and any such difference should surface as a warning, not as silent divergence.
      "-Xsource:3",
      // 2.13 spellings of the 2.12 -Ywarn-*/-Xfatal-warnings flags: same categories, same strictness.
      "-Wunused:imports,privates,locals,implicits",
      "-Wvalue-discard",
      "-Werror"
    )

lazy val commonSettings = Seq(
  scalacOptions ++= scalacOptionsFor(scalaBinaryVersion.value),
  javacOptions ++= Seq("--release", Versions.javaRelease, "-encoding", "UTF-8"),
  libraryDependencies += "org.scalameta" %% "munit" % Versions.munit % Test,
  publish / skip := true,
  projectFacts := ((thisProject.value.id, scalaVersion.value, libraryDependencies.value))
)

// Spark 4.1 and Hadoop local runners on Java 17 need these module openings
// (the list Spark itself applies via JavaModuleOptions).
lazy val jvm17Opens = Seq(
  "-XX:+IgnoreUnrecognizedVMOptions",
  "--add-opens=java.base/java.lang=ALL-UNNAMED",
  "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED",
  "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
  "--add-opens=java.base/java.io=ALL-UNNAMED",
  "--add-opens=java.base/java.net=ALL-UNNAMED",
  "--add-opens=java.base/java.nio=ALL-UNNAMED",
  "--add-opens=java.base/java.util=ALL-UNNAMED",
  "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
  "--add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED",
  "--add-opens=java.base/jdk.internal.ref=ALL-UNNAMED",
  "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
  "--add-opens=java.base/sun.nio.cs=ALL-UNNAMED",
  "--add-opens=java.base/sun.security.action=ALL-UNNAMED",
  "--add-opens=java.base/sun.util.calendar=ALL-UNNAMED",
  "-Djdk.reflect.useDirectMethodHandle=false"
)

// slf4j-simple (the hadoop project's Test-scope SLF4J binding) is configured by system properties,
// so no logging configuration file is needed: WARN and above, to stderr. That level carries
// LocalJobRunner's job failure stack traces while hiding per-task progress. Override for one
// session with, for example,
//   set hadoop/Test/javaOptions += "-Dorg.slf4j.simpleLogger.defaultLogLevel=info"
lazy val simpleLoggerOpts = Seq(
  "-Dorg.slf4j.simpleLogger.defaultLogLevel=warn",
  "-Dorg.slf4j.simpleLogger.logFile=System.err"
)

lazy val forkedJvmTests = Seq(
  Test / fork := true,
  Test / javaOptions ++= jvm17Opens ++ Seq("-Xmx2g")
)

// Test runtime for Hadoop LocalJobRunner runs: forked JVM with the Java 17 opens and slf4j-simple
// configured by system properties. Shared by the hadoop module and the adversarialTests project.
lazy val hadoopLocalTestSettings = forkedJvmTests ++ Seq(
  Test / javaOptions ++= simpleLoggerOpts
)

// Hadoop on a cross-module test classpath. The hadoop module's Hadoop jars are Provided, and Provided
// dependencies do not propagate through dependsOn, so a test project that runs Hadoop jobs declares
// them itself, Test scope only, at the same ledger versions (BuildPolicy.checkTestProjectDependencies).
lazy val hadoopTestDependencies = Seq(
  "org.apache.hadoop" % "hadoop-client-api" % Versions.hadoop % Test,
  "org.apache.hadoop" % "hadoop-client-runtime" % Versions.hadoop % Test,
  "org.slf4j" % "slf4j-simple" % Versions.slf4jHadoop % Test
)

// AWS SDK for Java v2 module at the ledger release (Versions.awsSdk; the BOM's single version,
// enforced by BuildPolicy.checkRuntimeClasspaths). Every SDK service module pulls apache5-client and
// netty-nio-client at runtime scope; both are excluded on every SDK dependency (the exclusions travel
// with storage's module descriptor to rag and services) so that apache-client, declared explicitly,
// is the one HTTP client on runtime classpaths and in the service image.
def awsSdkModule(name: String): ModuleID =
  ("software.amazon.awssdk" % name % Versions.awsSdk).excludeAll(
    BuildPolicy.otherAwsHttpClients.toSeq.sorted.map(c =>
      ExclusionRule("software.amazon.awssdk", c)
    ): _*
  )

lazy val assemblyMergeSettings = Seq(
  assembly / assemblyMergeStrategy := {
    val default = (assembly / assemblyMergeStrategy).value
    locally {
      case "module-info.class" => MergeStrategy.discard
      case PathList("META-INF", "versions", _, "module-info.class") => MergeStrategy.discard
      case PathList("META-INF", file)
          if file.endsWith(".SF") || file.endsWith(".DSA") || file.endsWith(".RSA") =>
        MergeStrategy.discard
      // AWS SDK registrations. The SDK 2.57.6 jars register through ServiceLoader files under
      // META-INF/services (SdkHttpService, and one SdkWarmUpProvider per service jar at the same
      // path), which the sbt-assembly default merges with filterDistinctLines. They ship no
      // execution.interceptors and no codegen-resources files; should a jar add an interceptor
      // registration file, the SDK reads every copy at run time, so keep the union of their lines.
      // verifyServicesJar fails if any registration line of the runtime classpath is dropped.
      case path if BuildPolicy.isSdkRegistrationFile(path) => MergeStrategy.filterDistinctLines
      case other => default(other)
    }
  }
)

// Every project's Test class directory (test sources and test resources compile or copy there).
lazy val testClassDirFilter = ScopeFilter(inAnyProject, inConfigurations(Test))

// (file, resolved module if any) of each classpath entry, for BuildPolicy.checkNoTestArtifacts.
def classpathEntries(cp: Classpath): Seq[(File, Option[ModuleID])] =
  cp.map(a => a.data -> a.get(moduleID.key))

// Non-evicted modules of the Provided configuration (what EMR supplies).
def providedModules(report: UpdateReport): Seq[ModuleReport] =
  report.configuration(Provided.toConfigRef).toSeq.flatMap(_.modules).filterNot(_.evicted)

// EMR job artifacts (packageJobs). Provided Hadoop and Spark are excluded by sbt-assembly.
// verifyJobJar builds the jar and checks its entries (BuildPolicy.inspectJobJar). The Scala
// runtime is recognised by origin: the scala-library, scala-reflect and scala3-library jars on
// this job's classpath.
//
// Provenance stamp (project/JobProvenance.scala; consumed by scripts/lib/provenance.sh): the main
// section of each job jar's META-INF/MANIFEST.MF carries ScholarChain-Git-Sha (git rev-parse HEAD),
// ScholarChain-Git-Dirty (true when git status --porcelain --untracked-files=normal is non-empty)
// and ScholarChain-Job (the sbt project id). The values come from the jobGitProvenance task, so they
// are read each time the assembly runs, never at load time. If git cannot answer for this build's
// repository, the task fails and no jar is built: a placeholder SHA is never stamped. sbt-assembly
// builds the manifest from `assembly / packageOptions` and discards bundled jars' manifests
// (default merge strategy), and the manifest is part of its cache key, so a new commit rebuilds the
// jar. checkBuildPolicy checks this configuration for all three jobs; verifyJobJar checks the
// stamp in every built jar.
lazy val jobAssemblyBase = assemblyMergeSettings ++ Seq(
  assembly / assemblyJarName := s"scholarchain-${name.value}-${version.value}.jar",
  assembly / packageOptions += Package.ManifestAttributes(
    JobProvenance.attributes(thisProject.value.id, (ThisBuild / jobGitProvenance).value): _*
  ),
  emrScalaModuleJars := {
    val provided = providedModules(update.value)
    val emrModules = BuildPolicy.emrSuppliedScalaModules(provided.map(_.module))
    provided
      .filter(r => emrModules.contains(r.module.organization -> r.module.name))
      .flatMap(_.artifacts.map(_._2))
  },
  verifyJobJar := {
    val log = streams.value.log
    val jar = assembly.value
    val runtimeJars = scalaInstance.value.libraryJars.toSeq ++
      (Compile / dependencyClasspath).value
        .filter(_.get(moduleID.key).exists(BuildPolicy.isScalaRuntime))
        .map(_.data)
    val emrJars = emrScalaModuleJars.value
    val emrModules = if (jobJarShadesScala.value) Nil else emrJars
    val (contentErrors, contentSummary) =
      BuildPolicy.inspectJobJar(jar, jobJarShadesScala.value, runtimeJars.distinct, emrModules)
    val stamp =
      JobProvenance.attributes(thisProject.value.id, (ThisBuild / jobGitProvenance).value)
    val stampErrors =
      JobProvenance.checkJar(jar, thisProject.value.id, BuildPolicy.jobModules, stamp)
    val errors = contentErrors ++ stampErrors
    val summary = contentSummary + "; manifest " + stamp.map { case (k, v) => s"$k=$v" }
      .mkString(", ")
    if (errors.nonEmpty) {
      errors.foreach(e => log.error(s"verifyJobJar: $e"))
      throw new MessageOnlyException(s"verifyJobJar: ${errors.size} violation(s) in ${jar.getName}")
    }
    log.info(s"verifyJobJar: OK ${jar.getName} ($summary)")
    jar
  }
)

// Scala 3 jobs (hadoop, entityResolution): the bundled Scala 3 runtime (scala3-library and
// scala-library 2.13.x) is shaded so it cannot clash with the Scala 2.13.17 runtime that EMR puts
// on the classpath. EMR's Scala is now the same binary version as the one Scala 3 bundles, so the
// two scala-library jars differ only by patch level and would silently shadow each other: shading
// is what keeps the cluster's copy authoritative for Spark and the bundled copy authoritative for
// this job's Scala 3 code.
lazy val shadedScalaJobAssemblySettings = jobAssemblyBase ++ Seq(
  jobJarShadesScala := true,
  assembly / assemblyShadeRules := Seq(
    ShadeRule.rename("scala.**" -> "scholarchain.shaded.scala.@1").inAll
  )
)

// Scala 2.13 Spark job: EMR supplies the Scala 2.13 runtime with Spark, so the jar bundles no
// scala-library and applies no shading. Scala platform modules that Spark also supplies (for
// example scala-xml and scala-parallel-collections, which spark-core_2.13 4.1.1 depends on) are
// taken from EMR and not bundled; their versions must match
// (BuildPolicy.checkBundledOverlapsProvided).
lazy val sparkJobAssemblySettings = jobAssemblyBase ++ Seq(
  jobJarShadesScala := false,
  assemblyPackageScala / assembleArtifact := false,
  assembly / assemblyExcludedJars := {
    val emrModules =
      BuildPolicy.emrSuppliedScalaModules(providedModules(update.value).map(_.module))
    (assembly / fullClasspath).value.filter(
      _.get(moduleID.key).exists(m => emrModules.contains(m.organization -> m.name))
    )
  }
)

def module(id: String, dir: String): Project =
  Project(id, file(dir)).settings(commonSettings)

// Cross-module test projects under tests/: no main sources; Test scope only.
def testProject(id: String, dir: String): Project =
  Project(id, file(dir)).settings(
    commonSettings,
    Compile / unmanagedSourceDirectories := Nil,
    Compile / unmanagedResourceDirectories := Nil
  )

// The Scala 3 cross-module test projects see the Scala 3 modules. sparkAnalytics and core2_13 are
// Scala 2.13 and cannot share a classpath with Scala 3 code: they are tested across modules by the
// Scala 2.13 project sparkAdversarialTests (below), and through their versioned data contracts.
lazy val allModules: Seq[ClasspathDep[ProjectReference]] =
  Seq[ProjectReference](core.jvm(Versions.scala), hadoop, entityResolution, storage, rag, services)
    .map(p => p % "test->compile")

// ---------------------------------------------------------------------------------------------
// Production modules (edges exactly as in CLAUDE.md)
// ---------------------------------------------------------------------------------------------

// Cross-built: project `core` (Scala 3) and project `core2_13` (Scala 2.13).
// Shared sources (src/{main,test}/scala) must compile under both compilers and are formatted with
// the scala213source3 dialect. Version-specific sources go in src/{main,test}/scala-3 (core only,
// scala3 dialect) and src/{main,test}/scala-2.13 (core2_13 only); see .scalafmt.conf.
// No cross-build shim is needed: the 2.13 standard library already supplies
// scala.jdk.CollectionConverters and the 2.13 collection API that the Scala 3 row uses, so neither
// row depends on scala-collection-compat. defaultAxes keeps the Scala 3 row's id plain `core` (the
// name used in the module table); the 2.13 row gets the suffix `2_13`.
lazy val core = (projectMatrix in file("modules/core"))
  .defaultAxes(VirtualAxis.jvm, VirtualAxis.scalaABIVersion(Versions.scala))
  .settings(
    commonSettings,
    libraryDependencies += "com.lihaoyi" %% "upickle" % Versions.upickle
  )
  .jvmPlatform(scalaVersions = Seq(Versions.scala, Versions.scala213))

lazy val hadoop = module("hadoop", "modules/hadoop")
  .dependsOn(core.jvm(Versions.scala))
  .settings(
    hadoopLocalTestSettings,
    shadedScalaJobAssemblySettings,
    libraryDependencies ++= Seq(
      "org.apache.hadoop" % "hadoop-client-api" % Versions.hadoop % Provided,
      "org.apache.hadoop" % "hadoop-client-runtime" % Versions.hadoop % Provided,
      // Test-scope SLF4J binding: never bundled in the job jar (checkJobJarLogging, verifyJobJar).
      "org.slf4j" % "slf4j-simple" % Versions.slf4jHadoop % Test
    ),
    // Local driver runs from sbt without an exported classpath, for example
    //   sbt "hadoop/runMain scholarchain.hadoop.pipeline.PipelineDriver
    //        -D mapreduce.framework.name=local -D fs.defaultFS=file:///
    //        --config modules/hadoop/config/hadoop-local-bounded.yaml
    //        --code-version <sha> --attempt 1"
    // Forked JVM with the Java 17 opens; working directory is the repository root, so relative
    // --config paths resolve there; the forked JVM inherits sbt's process variables (the driver's
    // config placeholders). Classpath: Compile/fullClasspath (which includes Provided Hadoop) plus
    // the Test-scope slf4j-simple jar. That jar is only on this local run classpath; the job jar
    // never contains it.
    Compile / run / fork := true,
    Compile / run / javaOptions ++= jvm17Opens ++ simpleLoggerOpts ++ Seq("-Xmx2g"),
    Compile / run / baseDirectory := (ThisBuild / baseDirectory).value,
    Compile / run / outputStrategy := Some(StdoutOutput),
    Compile / run / mainClass := Some("scholarchain.hadoop.pipeline.PipelineDriver"),
    hadoopLocalRunClasspath := (Compile / fullClasspath).value ++
      (Test / dependencyClasspath).value.filter(
        _.get(moduleID.key).exists(m => m.organization == "org.slf4j" && m.name == "slf4j-simple")
      ),
    Compile / run :=
      Defaults
        .runTask(hadoopLocalRunClasspath, Compile / run / mainClass, Compile / run / runner)
        .evaluated,
    Compile / runMain :=
      Defaults.runMainTask(hadoopLocalRunClasspath, Compile / run / runner).evaluated
  )

lazy val entityResolution = module("entityResolution", "modules/entity-resolution")
  .dependsOn(core.jvm(Versions.scala))
  .settings(shadedScalaJobAssemblySettings)

lazy val sparkAnalytics = module("sparkAnalytics", "modules/spark")
  .dependsOn(core.jvm(Versions.scala213))
  .settings(
    scalaVersion := Versions.scala213,
    forkedJvmTests,
    sparkJobAssemblySettings,
    libraryDependencies += "org.apache.spark" %% "spark-sql" % Versions.spark % Provided
  )

lazy val storage = module("storage", "modules/storage")
  .dependsOn(core.jvm(Versions.scala))
  .configs(AwsIntegrationTest)
  .settings(
    libraryDependencies ++= Seq(
      "org.slf4j" % "slf4j-api" % Versions.slf4j,
      // Runtime adapters (S3, DynamoDB, S3 Vectors, Neptune data API, SQS embedding work queue)
      // and their one sync HTTP client. They reach rag and services, and so the service image, by
      // design. The declared set is exactly BuildPolicy.allowedAwsSdkModules("storage").
      awsSdkModule("s3"),
      awsSdkModule("dynamodb"),
      awsSdkModule("s3vectors"),
      awsSdkModule("neptunedata"),
      awsSdkModule("sqs"),
      awsSdkModule(BuildPolicy.approvedAwsHttpClient),
      // Named-profile IAM Identity Center (SSO) credentials for the opt-in integration suite only;
      // ProfileCredentialsProvider loads these modules reflectively for sso_* profiles.
      awsSdkModule("sso") % Test,
      awsSdkModule("ssooidc") % Test
    ),
    // `sbt check` (storage/Test) never runs the AWS-tagged tests; storageIntegration runs only
    // them, forked, with exactly the eight SCHOLARCHAIN_STORAGE_IT* variables forwarded.
    awsIntegrationSettings(Def.task(forwardedEnv(storageIntegrationEnv)))
  )

lazy val rag = module("rag", "modules/rag")
  .dependsOn(core.jvm(Versions.scala), storage)
  .configs(AwsIntegrationTest)
  .settings(
    libraryDependencies ++= Seq(
      "org.slf4j" % "slf4j-api" % Versions.slf4j,
      // Amazon Bedrock embedding and model calls. The SDK core and the one HTTP client
      // (apache-client) come from storage; awsSdkModule excludes every other SDK HTTP client. The
      // declared set is exactly BuildPolicy.allowedAwsSdkModules("rag").
      awsSdkModule("bedrockruntime"),
      // Named-profile IAM Identity Center (SSO) credentials for the opt-in real-Bedrock smoke test
      // only (storage's Test-scope copies do not propagate through dependsOn). Never in the image.
      awsSdkModule("sso") % Test,
      awsSdkModule("ssooidc") % Test
    ),
    // `sbt check` (rag/Test) never runs the AWS-tagged suites (real Bedrock calls); ragIntegration
    // runs only them, forked, with exactly ragIntegrationForwardedEnv forwarded, after refusing a
    // configuration file whose placeholders are outside configPlaceholderEnv. Relative
    // SCHOLARCHAIN_CONFIG_FILE paths resolve against modules/rag, the forked JVM's working directory.
    awsIntegrationSettings(Def.task {
      val base = baseDirectory.value
      val log = streams.value.log
      sys.env.get(configFileEnv).map(_.trim).filter(_.nonEmpty).foreach { path =>
        val f = if (file(path).isAbsolute) file(path) else base / path
        val problems =
          if (!f.isFile)
            Seq(s"$configFileEnv names no readable file (relative paths resolve against $base)")
          else BuildPolicy.unforwardedPlaceholders(IO.read(f), configPlaceholderEnv).map(n =>
            s"the $configFileEnv file references placeholder $n, which ragIntegration does not forward (configPlaceholderEnv)"
          )
        if (problems.nonEmpty) {
          problems.foreach(p => log.error(s"ragIntegration: $p"))
          throw new MessageOnlyException(s"ragIntegration: ${problems.size} environment problem(s)")
        }
      }
      forwardedEnv(ragIntegrationForwardedEnv)
    })
  )

// services tests reuse rag's and storage's test fixtures (in-memory ports, sample graphs) to drive
// the real rag workflow end to end. The test->test half of these two edges adds their Test class
// directories and Test-scope libraries to services/Test only; Compile, Runtime, the assembly, and
// so the service image are unchanged. BuildPolicy.testFixtureEdges permits exactly these two
// mappings, and checkBuildPolicy (checkNoTestArtifacts) fails if any test class directory or
// Test-only library reaches the services Compile, Runtime, or assembly classpath.
lazy val services = module("services", "modules/services")
  .dependsOn(
    core.jvm(Versions.scala),
    storage % "compile->compile;test->test",
    rag % "compile->compile;test->test"
  )
  .settings(
    assemblyMergeSettings,
    assembly / assemblyJarName := s"scholarchain-services-${version.value}.jar",
    libraryDependencies ++= Seq(
      "org.slf4j" % "slf4j-api" % Versions.slf4j,
      "ch.qos.logback" % "logback-classic" % Versions.logback % Runtime
    ),
    // The services assembly, checked: no Hadoop, Spark, Netty or second SDK HTTP client, and no
    // dropped AWS SDK interceptor or ServiceLoader registration (BuildPolicy.inspectServicesJar).
    verifyServicesJar := {
      val log = streams.value.log
      val jar = assembly.value
      val runtimeJars = (Runtime / fullClasspath).value.map(
        _.data
      ).filter(_.getName.endsWith(".jar"))
      // What the assembly packs must carry no test classes or Test-only libraries (test->test).
      val testClassDirs = (Test / classDirectory).all(testClassDirFilter).value
      val inputErrors = BuildPolicy.checkNoTestArtifacts(
        "services/assembly",
        classpathEntries((assembly / fullClasspath).value),
        testClassDirs
      )
      val (jarErrors, summary) = BuildPolicy.inspectServicesJar(jar, runtimeJars)
      // The pipeline entry points that the ECS task definitions run from app.jar (decision D5).
      val mainClassErrors = DeployConfig.missingMainClassEntries(jar).map(m =>
        s"pipeline entry point $m is missing from the assembly (${DeployConfig.imageJarPath} in the image)"
      )
      val errors = inputErrors ++ jarErrors ++ mainClassErrors
      if (errors.nonEmpty) {
        errors.foreach(e => log.error(s"verifyServicesJar: $e"))
        throw new MessageOnlyException(
          s"verifyServicesJar: ${errors.size} violation(s) in ${jar.getName}"
        )
      }
      log.info(
        s"verifyServicesJar: OK ${jar.getName} ($summary; pipeline main classes " +
          s"${DeployConfig.pipelineMainClasses.mkString(", ")} present)"
      )
      jar
    },
    // Build context: the staged app.jar (target/docker-context) plus the BuildKit named context
    // `deploy-config` = infra/config, from which the Dockerfile copies the committed deployment
    // configuration (project/DeployConfig.scala). The configuration is never copied by the build.
    // After the build, the image is inspected with coreutils only (no application code runs, no
    // network, read-only root filesystem): the configuration's sha256 read as uid 10001 must equal
    // the committed file's, it must be root-owned with mode 0444, and `timeout` must be on PATH.
    // The build passes `--platform linux/amd64 --provenance=false --sbom=false` (the ECS task
    // platform, no attestations), and `docker image inspect` must show one linux/amd64 image
    // manifest, not an index: ECR basic scanning does not scan an index (Phase 14, R2:scan).
    dockerBuildLocal := {
      val log = streams.value.log
      val jar = verifyServicesJar.value
      val root = (ThisBuild / baseDirectory).value
      val context = target.value / "docker-context"
      IO.delete(context)
      IO.createDirectory(context)
      IO.copyFile(jar, context / "app.jar")
      val sha = Process(Seq("git", "rev-parse", "HEAD"), root).!!.trim
      val dirty = Process(Seq("git", "status", "--porcelain"), root).!!.trim.nonEmpty
      val tag = s"scholarchain-services:$sha${if (dirty) "-dirty" else ""}"
      // One linux/amd64 image manifest, no provenance or SBOM attestation (DeployConfig rule 6).
      val cmd = DeployConfig.dockerBuildCommand(root, context, sha, tag)
      val cmdErrors = DeployConfig.checkBuildCommand(cmd)
      if (cmdErrors.nonEmpty) {
        cmdErrors.foreach(e => log.error(s"dockerLocal: $e"))
        throw new MessageOnlyException(s"dockerLocal: ${cmdErrors.size} build command violation(s)")
      }
      log.info(s"dockerLocal: ${cmd.mkString(" ")}")
      val exit = Process(cmd, root) ! ProcessLogger(line => log.info(line), line => log.info(line))
      if (exit != 0)
        throw new MessageOnlyException(s"dockerLocal: docker build failed with exit code $exit")
      def inImage(user: Seq[String], entrypoint: String, args: String*): String = {
        val run = Seq("docker", "run", "--rm", "--network", "none", "--read-only") ++ user ++
          Seq("--entrypoint", entrypoint, tag) ++ args
        val out = new StringBuilder
        val code = Process(run, root) !
          ProcessLogger(l => out.append(l).append('\n'), l => log.warn(l))
        if (code != 0)
          throw new MessageOnlyException(
            s"dockerLocal: image check '${(entrypoint +: args).mkString(" ")}' exited $code"
          )
        out.toString.trim
      }
      // Shape of the stored image: with the containerd image store its top-level descriptor is
      // what `docker push` sends; it must be one linux/amd64 image manifest (no index, so no
      // attestation manifest). The image store is identified first from `docker info` (read-only,
      // local daemon); an unidentified store, or a containerd store whose inspect output has no
      // Descriptor, fails closed. Local only: no registry, no network.
      val infoOut = new StringBuilder
      val infoCode =
        Process(Seq("docker", "info", "--format", DeployConfig.storeInfoFormat), root) !
          ProcessLogger(l => infoOut.append(l).append('\n'), l => log.warn(l))
      val store =
        if (infoCode != 0) DeployConfig.UnknownStore(s"docker info exited $infoCode")
        else DeployConfig.detectImageStore(infoOut.toString.trim)
      log.info(s"dockerLocal: image store ${store.label}")
      val inspectOut = new StringBuilder
      val inspectCode =
        Process(
          Seq("docker", "image", "inspect", "--format", DeployConfig.inspectFormat, tag),
          root
        ) !
          ProcessLogger(l => inspectOut.append(l).append('\n'), l => log.warn(l))
      if (inspectCode != 0)
        throw new MessageOnlyException(
          s"dockerLocal: docker image inspect $tag exited $inspectCode"
        )
      val (shapeErrors, shapeSummary) =
        DeployConfig.checkImageInspect(tag, store, inspectOut.toString.trim)
      val asApp = Seq("--user", DeployConfig.imageUser)
      val expected = DeployConfig.sha256Hex(IO.readBytes(root / DeployConfig.sourcePath))
      val actual =
        inImage(asApp, "sha256sum", DeployConfig.imagePath).split("\\s+").headOption.getOrElse("")
      val ownerMode = inImage(Nil, "stat", "-c", "%u:%g:%a", DeployConfig.imagePath)
      val timeoutVersion = inImage(asApp, "timeout", "--version").linesIterator.toSeq.headOption
      val imageErrors = shapeErrors ++
        (if (actual != expected)
           Seq(
             s"${DeployConfig.imagePath} sha256 $actual != ${DeployConfig.sourcePath} sha256 $expected"
           )
         else Nil) ++
        (if (ownerMode != DeployConfig.imageFileOwnerMode)
           Seq(
             s"${DeployConfig.imagePath} uid:gid:mode is $ownerMode, expected ${DeployConfig.imageFileOwnerMode}"
           )
         else Nil)
      if (imageErrors.nonEmpty) {
        imageErrors.foreach(e => log.error(s"dockerLocal: $e"))
        throw new MessageOnlyException(s"dockerLocal: ${imageErrors.size} image check failure(s)")
      }
      log.info(
        s"dockerLocal: image checks OK (${DeployConfig.imagePath} sha256=$actual equals " +
          s"${DeployConfig.sourcePath}; uid:gid:mode $ownerMode; readable as ${DeployConfig.imageUser}; " +
          s"timeout on PATH: ${timeoutVersion.getOrElse("?")}; image shape: $shapeSummary)"
      )
      log.info(s"dockerLocal: built $tag")
      tag
    }
  )

// ---------------------------------------------------------------------------------------------
// Cross-module tests (owner: test-engineer). Dependencies are Test scope only.
// contractTests, adversarialTests (Scala 3) and sparkAdversarialTests (Scala 2.13) are AWS-free
// and run in `sbt check`.
// integrationTests and endToEndTests are format-checked and compiled by `sbt check`, but their
// tests run only when invoked explicitly (they may need emulators or a deployed environment).
// ---------------------------------------------------------------------------------------------

lazy val contractTests = testProject("contractTests", "tests/contracts").dependsOn(allModules: _*)
// adversarialTests runs Hadoop LocalJobRunner pipelines (src/test/scala-hadoop) next to its plain
// unit suites (src/test/scala). The whole project gets the hadoop module's test runtime (Hadoop
// jars in Test scope, forked JVM, Java 17 opens, slf4j-simple): one Test configuration keeps a
// single `adversarialTests/test` step in `sbt check`, and forking the unit suites too costs one JVM
// start. scala-hadoop stays a separate source root so that the Hadoop-API-dependent tests are
// visible as such. Nothing here reaches a job jar or the service image: test projects are depended
// on by no project (checkGraph) and declare Test scope only (checkTestProjectDependencies).
lazy val adversarialTests =
  testProject("adversarialTests", "tests/adversarial")
    .dependsOn(allModules: _*)
    .settings(
      hadoopLocalTestSettings,
      libraryDependencies ++= hadoopTestDependencies,
      Test / unmanagedSourceDirectories += (Test / sourceDirectory).value / "scala-hadoop"
    )
// sparkAdversarialTests: Scala 2.13 known-graph and adversarial tests of the Spark job (bridges,
// k-core, degree, components, paths) that only sparkAnalytics can compute. Edges: exactly
// sparkAnalytics and core2_13, both test->compile (BuildPolicy.testProjectAllowedDeps). Spark is
// Provided in sparkAnalytics and Provided does not pass through dependsOn, so spark-sql is declared
// here at Test scope, at the ledger version (BuildPolicy.checkTestProjectDependencies). Same forked
// test runtime as sparkAnalytics (Java 17 opens, -Xmx2g); the build-wide one-fork-at-a-time limit
// above keeps it from running next to another forked test JVM. Its tests run in `sbt check`
// (aggregated by the root): they are AWS-free, local Spark only. No project depends on it
// (checkGraph), so its classes and Test-scope Spark never reach a job jar or the service image.
// The forked JVM's working directory is tests/spark-adversarial.
lazy val sparkAdversarialTests =
  testProject("sparkAdversarialTests", "tests/spark-adversarial")
    .dependsOn(
      sparkAnalytics % "test->compile",
      core.jvm(Versions.scala213) % "test->compile"
    )
    .settings(
      scalaVersion := Versions.scala213,
      forkedJvmTests,
      libraryDependencies += "org.apache.spark" %% "spark-sql" % Versions.spark % Test
    )
lazy val integrationTests =
  testProject("integrationTests", "tests/integration").dependsOn(allModules: _*)
lazy val endToEndTests = testProject("endToEndTests", "tests/end-to-end").dependsOn(allModules: _*)

// ---------------------------------------------------------------------------------------------
// Root
// ---------------------------------------------------------------------------------------------

lazy val scholarchain = (project in file("."))
  .aggregate(
    core.projectRefs ++ Seq[ProjectReference](
      hadoop,
      entityResolution,
      sparkAnalytics,
      storage,
      rag,
      services,
      adversarialTests,
      sparkAdversarialTests
    ): _*
  )
  .settings(
    name := "scholarchain",
    publish / skip := true,
    Compile / unmanagedSourceDirectories := Nil,
    Test / unmanagedSourceDirectories := Nil,
    projectFacts := ((thisProject.value.id, scalaVersion.value, libraryDependencies.value)),
    markTestAttempt / aggregate := false,
    markTestRun / aggregate := false,
    checkBuildPolicy / aggregate := false,
    checkDeployConfig / aggregate := false,
    // The deployment configuration packaged into the services image (project/DeployConfig.scala):
    // infra/config/scholarchain-config-course.yaml, with shape-valid dummy values for exactly its
    // placeholders, must load with core's ConfigLoader and every reader of its consumers (core's
    // Runtime classpath for the Scala 3 readers; sparkAnalytics' Runtime classpath, which holds
    // core2_13 and no Spark, for GraphAnalyticsConfig); the Dockerfile must copy that file to the
    // in-image path; storage and rag must define the pipeline main classes; plus a negative
    // self-test. Reflection in an isolated class loader: no project, no module edge. Offline.
    checkDeployConfig := {
      val log = streams.value.log
      val root = (ThisBuild / baseDirectory).value
      def jarsAndDirs(cp: Classpath): Seq[File] = cp.map(_.data).filter(_.exists)
      val (errors, summary) = DeployConfig.check(
        root,
        jarsAndDirs((core.jvm(Versions.scala) / Runtime / fullClasspath).value),
        jarsAndDirs((sparkAnalytics / Runtime / fullClasspath).value),
        (storage / Compile / discoveredMainClasses).value ++
          (rag / Compile / discoveredMainClasses).value,
        target.value / "deploy-config-selftest"
      )
      if (errors.nonEmpty) {
        errors.foreach(e => log.error(s"checkDeployConfig: $e"))
        throw new MessageOnlyException(s"checkDeployConfig: ${errors.size} violation(s)")
      }
      log.info(s"checkDeployConfig: OK ($summary)")
    },
    markTestAttempt := {
      val marker = (ThisBuild / baseDirectory).value / ".claude" / ".last-test-attempt"
      IO.touch(marker, setModified = true)
      streams.value.log.info(s"markTestAttempt: touched $marker")
    },
    markTestRun := {
      val marker = (ThisBuild / baseDirectory).value / ".claude" / ".last-test-run"
      IO.touch(marker, setModified = true)
      streams.value.log.info(s"markTestRun: all check steps passed; touched $marker")
    },
    checkBuildPolicy := {
      val log = streams.value.log
      val root = (ThisBuild / baseDirectory).value
      // Runs first and fails the policy check on its own violations.
      checkDeployConfig.value
      val facts = projectFacts.all(ScopeFilter(inAnyProject)).value
      val edges = buildDependencies.value.classpath.map { case (ref, deps) =>
        ref.project -> deps.map(d => d.project.project -> d.configuration.getOrElse("compile"))
      }
      def modulesOf(cp: Classpath): Seq[ModuleID] = cp.flatMap(_.get(moduleID.key))
      // What each artifact bundles: the Runtime classpath without Provided (what sbt-assembly
      // packs) for the EMR job jars, and the services Runtime classpath for the service image.
      val bundled = Map(
        "hadoop" -> modulesOf((hadoop / Runtime / managedClasspath).value),
        "entityResolution" -> modulesOf((entityResolution / Runtime / managedClasspath).value),
        "sparkAnalytics" -> modulesOf((sparkAnalytics / Runtime / managedClasspath).value),
        "services" -> modulesOf((services / Runtime / managedClasspath).value)
      )
      // Every Provided module report, evicted ones included: an evicted entry is a version that
      // Hadoop or Spark asked for, which EMR therefore ships.
      def providedOf(report: UpdateReport): Seq[(ModuleID, Boolean)] =
        report
          .configuration(Provided.toConfigRef)
          .toSeq
          .flatMap(_.modules)
          .map(r => r.module -> r.evicted)
      val provided = Map(
        "hadoop" -> providedOf((hadoop / update).value),
        "entityResolution" -> providedOf((entityResolution / update).value),
        "sparkAnalytics" -> providedOf((sparkAnalytics / update).value)
      )
      val jarShadesScala = Map(
        "hadoop" -> (hadoop / jobJarShadesScala).value,
        "entityResolution" -> (entityResolution / jobJarShadesScala).value,
        "sparkAnalytics" -> (sparkAnalytics / jobJarShadesScala).value
      )
      // Resolved classpaths of the runtime modules, where the AWS SDK lives (checkRuntimeClasspaths).
      val runtimeClasspaths = Map(
        "storage" -> modulesOf((storage / Runtime / managedClasspath).value),
        "storage/Test" -> modulesOf((storage / Test / managedClasspath).value),
        "rag" -> modulesOf((rag / Runtime / managedClasspath).value),
        "rag/Test" -> modulesOf((rag / Test / managedClasspath).value),
        "services" -> bundled("services"),
        "services/Test" -> modulesOf((services / Test / managedClasspath).value)
      )
      // The services test->test edges (BuildPolicy.testFixtureEdges): rag's and storage's Test class
      // directories must be on services/Test, and no test class directory or Test-only library may
      // be on the services Compile, Runtime, or assembly classpath (what the image contains).
      val testClassDirs = (Test / classDirectory).all(testClassDirFilter).value
      val servicesTestFixtures =
        BuildPolicy.checkTestFixtureClasspath(
          "services/Test",
          (services / Test / fullClasspath).value.map(_.data),
          Map(
            "rag" -> (rag / Test / classDirectory).value,
            "storage" -> (storage / Test / classDirectory).value
          )
        ) ++ Seq(
          "services/Compile" -> (services / Compile / fullClasspath).value,
          "services/Runtime" -> (services / Runtime / fullClasspath).value,
          "services/assembly" -> (services / assembly / fullClasspath).value
        ).flatMap { case (name, cp) =>
          BuildPolicy.checkNoTestArtifacts(name, classpathEntries(cp), testClassDirs)
        }
      // EMR job jars: what each assembly packs carries no test class directory (of any project,
      // the cross-module test projects included) and no Test-only library.
      val jobTestArtifacts = Seq(
        "hadoop/assembly" -> (hadoop / assembly / fullClasspath).value,
        "entityResolution/assembly" -> (entityResolution / assembly / fullClasspath).value,
        "sparkAnalytics/assembly" -> (sparkAnalytics / assembly / fullClasspath).value
      ).flatMap { case (name, cp) =>
        BuildPolicy.checkNoTestArtifacts(name, classpathEntries(cp), testClassDirs)
      }
      // Job jar provenance stamp: each job's effective assembly manifest carries well-formed
      // ScholarChain-Git-Sha, -Git-Dirty and -Job attributes, and bundled jars' manifests are
      // discarded. Evaluating packageOptions reads git (jobGitProvenance) but builds no jar.
      val manifestPath = "META-INF/MANIFEST.MF"
      val discard = MergeStrategy.discard.name
      val jobProvenance = Seq(
        "hadoop" -> (
          (hadoop / assembly / packageOptions).value,
          (hadoop / assembly / assemblyMergeStrategy).value(manifestPath).name
        ),
        "entityResolution" -> (
          (entityResolution / assembly / packageOptions).value,
          (entityResolution / assembly / assemblyMergeStrategy).value(manifestPath).name
        ),
        "sparkAnalytics" -> (
          (sparkAnalytics / assembly / packageOptions).value,
          (sparkAnalytics / assembly / assemblyMergeStrategy).value(manifestPath).name
        )
      )
      val jobProvenanceErrors =
        BuildPolicy.jobModules.toSeq.sorted.filterNot(jobProvenance.map(_._1).toSet).map { j =>
          s"job module $j has no provenance-stamp check in checkBuildPolicy"
        } ++ jobProvenance.flatMap { case (job, (options, strategy)) =>
          JobProvenance.checkAssemblyConfig(job, BuildPolicy.jobModules, options, strategy, discard)
        } ++
          JobProvenance.selfTest(BuildPolicy.jobModules, target.value / "job-provenance-selftest")
      val sparkPackagesScala = (sparkAnalytics / assemblyPackageScala / assembleArtifact).value
      val scalaVersions = facts.map(f => f._1 -> f._2).toMap
      val errors =
        BuildPolicy.checkProjectsPresent(scalaVersions.keySet) ++
          BuildPolicy.checkPolicySelfTest() ++
          BuildPolicy.checkGraph(edges) ++
          servicesTestFixtures ++
          jobTestArtifacts ++
          jobProvenanceErrors ++
          BuildPolicy.checkEdgeScalaVersions(edges, scalaVersions) ++
          BuildPolicy.checkDependencies(facts.map(f => f._1 -> f._3).toMap) ++
          BuildPolicy.checkAwsSdkDeclarations(facts.map(f => f._1 -> f._3).toMap) ++
          BuildPolicy.checkTestProjectDependencies(facts.map(f => f._1 -> f._3).toMap) ++
          BuildPolicy.checkScalaVersions(scalaVersions) ++
          BuildPolicy.checkBundledClasspaths(bundled) ++
          BuildPolicy.checkRuntimeClasspaths(runtimeClasspaths) ++
          BuildPolicy.checkJobJarLogging(bundled) ++
          BuildPolicy.checkJobJarAwsSdk(bundled) ++
          BuildPolicy.checkHadoopTestBinding(
            provided("hadoop").collect { case (m, evicted) if !evicted => m }
          ) ++
          provided.toSeq.flatMap { case (job, p) =>
            BuildPolicy.checkBundledOverlapsProvided(job, bundled(job), p)
          } ++
          BuildPolicy.checkJobScalaRuntime(
            jarShadesScala,
            sparkPackagesScala,
            bundled("sparkAnalytics")
          ) ++
          BuildPolicy.checkLedger() ++
          BuildPolicy.checkMirrors(root) ++
          BuildPolicy.checkStorageIntegrationEnv(root, storageIntegrationEnv) ++
          BuildPolicy.checkRagIntegrationEnv(
            root,
            ragIntegrationEnv,
            configFileEnv,
            configPlaceholderEnv
          )
      if (errors.nonEmpty) {
        errors.foreach(e => log.error(s"checkBuildPolicy: $e"))
        throw new MessageOnlyException(s"checkBuildPolicy: ${errors.size} violation(s)")
      }
      log.info(
        s"checkBuildPolicy: OK (${facts.size} projects; policy self-test, module graph, " +
          "services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), " +
          "no test artifacts in job jar inputs, job jar provenance manifest stamp (3 jobs), " +
          "Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, " +
          "storageIntegration and ragIntegration env, packaged deployment configuration)"
      )
    }
  )

// ---------------------------------------------------------------------------------------------
// Aliases. A failing step aborts the alias, so markTestRun runs only when all earlier steps pass.
// The root aggregate covers core (Scala 3), core2_13, sparkAnalytics (Scala 2.13), the other
// modules, adversarialTests, and sparkAdversarialTests (Scala 2.13), so `fmt`, `check`'s format
// checks, `Test/compile` and `test` include them.
// ---------------------------------------------------------------------------------------------

lazy val explicitTestProjects = Seq("contractTests", "integrationTests", "endToEndTests")

addCommandAlias(
  "fmt",
  (Seq("scalafmtSbt", "scalafmtAll") ++ explicitTestProjects.map(p => s"$p/scalafmtAll"))
    .mkString("; ")
)

addCommandAlias(
  "check",
  (Seq("markTestAttempt", "scalafmtSbtCheck", "scalafmtCheckAll") ++
    explicitTestProjects.map(p => s"$p/scalafmtCheckAll") ++
    Seq("checkBuildPolicy", "Test/compile") ++
    explicitTestProjects.map(p => s"$p/Test/compile") ++
    Seq("test", "contractTests/test", "markTestRun")).mkString("; ")
)

addCommandAlias(
  "packageJobs",
  "hadoop/verifyJobJar; entityResolution/verifyJobJar; sparkAnalytics/verifyJobJar"
)

addCommandAlias("dockerLocal", "services/dockerBuildLocal")

// Opt-in AWS storage integration tests (never part of `check`). Skips unless
// SCHOLARCHAIN_STORAGE_IT=1 and the other SCHOLARCHAIN_STORAGE_IT* variables are set; see the
// environment input surface at the top of this file.
addCommandAlias("storageIntegration", "storage/AwsIntegration/test")

// Opt-in AWS rag suites (never part of `check`; rag/Test excludes them). Skip unless
// rag-integration.properties has enabled=true and SCHOLARCHAIN_RAG_IT=1; see the environment input
// surface at the top of this file.
addCommandAlias("ragIntegration", "rag/AwsIntegration/test")
