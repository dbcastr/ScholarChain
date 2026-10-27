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
// other module) and `core2_13` (Scala 2.13, used only by sparkAnalytics).
//
// Environment input surface: this build reads NO environment variables. Its only external
// inputs are the `git` and `docker` executables on PATH (used by dockerLocal alone).

import scala.sys.process.{Process, ProcessLogger}

ThisBuild / organization := "scholarchain"
ThisBuild / version := "0.1.0"
ThisBuild / scalaVersion := Versions.scala
ThisBuild / scalafmtOnCompile := false

// projectFacts and the job-jar flags are read through ScopeFilters or other projects in
// checkBuildPolicy, which lintUnused cannot see.
Global / excludeLintKeys ++= Set(projectFacts, jobJarShadesScala)

// ---------------------------------------------------------------------------------------------
// Keys
// ---------------------------------------------------------------------------------------------

lazy val markTestAttempt =
  taskKey[Unit]("Touch .claude/.last-test-attempt (first step of sbt check).")
lazy val markTestRun =
  taskKey[Unit]("Touch .claude/.last-test-run; runs only after every earlier check step passed.")
lazy val checkBuildPolicy =
  taskKey[Unit]("Fail if the module graph, dependency scopes, or version pins violate policy.")
lazy val verifyJobJar =
  taskKey[File]("Build this EMR job jar with assembly and fail if its contents violate policy.")
lazy val jobJarShadesScala =
  settingKey[Boolean]("True if the job jar bundles a shaded Scala runtime (Scala 3 jobs).")
lazy val emrScalaModuleJars =
  taskKey[Seq[File]]("Jars of Scala modules (org.scala-lang.modules) that EMR supplies (Provided).")
lazy val dockerBuildLocal =
  taskKey[String]("Build the local services image tagged with the Git SHA; returns the tag.")
lazy val hadoopLocalRunClasspath =
  taskKey[Classpath]("Classpath of the forked local hadoop/run and hadoop/runMain.")
lazy val projectFacts =
  settingKey[(String, String, Seq[ModuleID])]("(project id, scalaVersion, libraryDependencies).")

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

lazy val assemblyMergeSettings = Seq(
  assembly / assemblyMergeStrategy := {
    val default = (assembly / assemblyMergeStrategy).value
    locally {
      case "module-info.class" => MergeStrategy.discard
      case PathList("META-INF", "versions", _, "module-info.class") => MergeStrategy.discard
      case PathList("META-INF", file)
          if file.endsWith(".SF") || file.endsWith(".DSA") || file.endsWith(".RSA") =>
        MergeStrategy.discard
      case other => default(other)
    }
  }
)

// Non-evicted modules of the Provided configuration (what EMR supplies).
def providedModules(report: UpdateReport): Seq[ModuleReport] =
  report.configuration(Provided.toConfigRef).toSeq.flatMap(_.modules).filterNot(_.evicted)

// EMR job artifacts (packageJobs). Provided Hadoop and Spark are excluded by sbt-assembly.
// verifyJobJar builds the jar and checks its entries (BuildPolicy.inspectJobJar). The Scala
// runtime is recognised by origin: the scala-library, scala-reflect and scala3-library jars on
// this job's classpath.
lazy val jobAssemblyBase = assemblyMergeSettings ++ Seq(
  assembly / assemblyJarName := s"scholarchain-${name.value}-${version.value}.jar",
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
    val (errors, summary) =
      BuildPolicy.inspectJobJar(jar, jobJarShadesScala.value, runtimeJars.distinct, emrModules)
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

// Cross-module test projects are Scala 3, so they see the Scala 3 modules. sparkAnalytics and
// core2_13 are Scala 2.13 and cannot share a classpath with Scala 3 code; Spark outputs are tested
// across modules through their versioned data contracts instead.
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
  .settings(
    libraryDependencies += "org.slf4j" % "slf4j-api" % Versions.slf4j
  )

lazy val rag = module("rag", "modules/rag")
  .dependsOn(core.jvm(Versions.scala), storage)
  .settings(
    libraryDependencies += "org.slf4j" % "slf4j-api" % Versions.slf4j
  )

lazy val services = module("services", "modules/services")
  .dependsOn(core.jvm(Versions.scala), storage, rag)
  .settings(
    assemblyMergeSettings,
    assembly / assemblyJarName := s"scholarchain-services-${version.value}.jar",
    libraryDependencies ++= Seq(
      "org.slf4j" % "slf4j-api" % Versions.slf4j,
      "ch.qos.logback" % "logback-classic" % Versions.logback % Runtime
    ),
    dockerBuildLocal := {
      val log = streams.value.log
      val jar = assembly.value
      val root = (ThisBuild / baseDirectory).value
      val dockerfile = root / "packaging" / "services" / "Dockerfile"
      val context = target.value / "docker-context"
      IO.delete(context)
      IO.createDirectory(context)
      IO.copyFile(jar, context / "app.jar")
      val sha = Process(Seq("git", "rev-parse", "HEAD"), root).!!.trim
      val dirty = Process(Seq("git", "status", "--porcelain"), root).!!.trim.nonEmpty
      val tag = s"scholarchain-services:$sha${if (dirty) "-dirty" else ""}"
      val cmd = Seq(
        "docker",
        "build",
        "--file",
        dockerfile.getAbsolutePath,
        "--build-arg",
        s"GIT_SHA=$sha",
        "--tag",
        tag,
        context.getAbsolutePath
      )
      log.info(s"dockerLocal: ${cmd.mkString(" ")}")
      val exit = Process(cmd, root) ! ProcessLogger(line => log.info(line), line => log.info(line))
      if (exit != 0)
        throw new MessageOnlyException(s"dockerLocal: docker build failed with exit code $exit")
      log.info(s"dockerLocal: built $tag")
      tag
    }
  )

// ---------------------------------------------------------------------------------------------
// Cross-module tests (owner: test-engineer). Dependencies are Test scope only.
// contractTests and adversarialTests are AWS-free and run in `sbt check`.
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
      adversarialTests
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
      val sparkPackagesScala = (sparkAnalytics / assemblyPackageScala / assembleArtifact).value
      val scalaVersions = facts.map(f => f._1 -> f._2).toMap
      val errors =
        BuildPolicy.checkProjectsPresent(scalaVersions.keySet) ++
          BuildPolicy.checkGraph(edges) ++
          BuildPolicy.checkEdgeScalaVersions(edges, scalaVersions) ++
          BuildPolicy.checkDependencies(facts.map(f => f._1 -> f._3).toMap) ++
          BuildPolicy.checkTestProjectDependencies(facts.map(f => f._1 -> f._3).toMap) ++
          BuildPolicy.checkScalaVersions(scalaVersions) ++
          BuildPolicy.checkBundledClasspaths(bundled) ++
          BuildPolicy.checkJobJarLogging(bundled) ++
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
          BuildPolicy.checkMirrors(root)
      if (errors.nonEmpty) {
        errors.foreach(e => log.error(s"checkBuildPolicy: $e"))
        throw new MessageOnlyException(s"checkBuildPolicy: ${errors.size} violation(s)")
      }
      log.info(
        s"checkBuildPolicy: OK (${facts.size} projects; module graph, Scala versions, scopes, " +
          "bundled classpaths, pins, mirrors)"
      )
    }
  )

// ---------------------------------------------------------------------------------------------
// Aliases. A failing step aborts the alias, so markTestRun runs only when all earlier steps pass.
// The root aggregate covers core (Scala 3), core2_13, sparkAnalytics (Scala 2.13), the other
// modules, and adversarialTests.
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
