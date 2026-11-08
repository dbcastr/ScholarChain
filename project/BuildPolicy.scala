import java.util.zip.ZipFile

import scala.collection.JavaConverters._

import sbt._

/**
 * Executable build policy checked by `checkBuildPolicy` (part of `sbt check`) and by `verifyJobJar`
 * (part of `sbt packageJobs`).
 *
 * Encodes the module dependency table in CLAUDE.md, the Scala-version split, the dependency-scope
 * laws, the one-JSON-library and one-test-framework laws, what each deployable artifact may bundle,
 * and the version-pinning rules, so that a violating build change fails instead of relying on
 * review alone. Owner: build-engineer.
 */
object BuildPolicy {

  /** Allowed direct inter-module classpath edges (CLAUDE.md table), by logical module. */
  val allowedModuleEdges: Map[String, Set[String]] = Map(
    "core" -> Set.empty,
    "hadoop" -> Set("core"),
    "entityResolution" -> Set("core"),
    "sparkAnalytics" -> Set("core"),
    "storage" -> Set("core"),
    "rag" -> Set("core", "storage"),
    "services" -> Set("core", "storage", "rag")
  )

  /** Cross-built variant projects -> the logical module they build (same sources). */
  val variants: Map[String, String] = Map("core2_13" -> "core")

  def logical(p: String): String = variants.getOrElse(p, p)

  /** Projects compiled with Versions.scala213. Every other project uses Versions.scala. */
  val scala213Projects: Set[String] = Set("sparkAnalytics", "core2_13", "sparkAdversarialTests")

  /** Runtime modules: must never reach hadoop or sparkAnalytics, directly or transitively. */
  val runtimeModules: Set[String] = Set("storage", "rag", "services")
  val batchModules: Set[String] = Set("hadoop", "sparkAnalytics")

  /** Modules packaged as EMR job jars. */
  val jobModules: Set[String] = Set("hadoop", "entityResolution", "sparkAnalytics")

  /**
   * Cross-module test projects under tests/: may depend on modules, Test scope only, and no project
   * may depend on them. All are Scala 3 except sparkAdversarialTests (Scala 2.13).
   */
  val testProjects: Set[String] =
    Set(
      "contractTests",
      "integrationTests",
      "adversarialTests",
      "endToEndTests",
      "sparkAdversarialTests"
    )

  /**
   * Test projects restricted to an exact set of dependencies. A test project not listed here may
   * depend on any production project of its own Scala version (checkEdgeScalaVersions).
   * sparkAdversarialTests exists only to test the Scala 2.13 Spark job across modules, so it may
   * see exactly sparkAnalytics and the 2.13 core it is built on.
   */
  val testProjectAllowedDeps: Map[String, Set[String]] =
    Map("sparkAdversarialTests" -> Set("sparkAnalytics", "core2_13"))

  /** The aggregating root; it has no classpath dependencies. */
  val rootProject = "scholarchain"

  /** Organizations that EMR supplies and that therefore must be Provided (or Test). */
  val emrSuppliedOrgs: Set[String] = Set("org.apache.hadoop", "org.apache.spark")

  /** True for the EMR-supplied organizations and their sub-organizations (hadoop.thirdparty). */
  def isEmrSupplied(organization: String): Boolean =
    emrSuppliedOrgs.exists(o => organization == o || organization.startsWith(o + "."))

  /** A dependency pattern: an organization, and a base artifact name (None = any artifact). */
  final case class Pattern(org: String, name: Option[String]) {
    def matches(m: ModuleID): Boolean =
      m.organization == org && name.forall(n => baseName(m.name) == n)
    override def toString: String = s"$org:${name.getOrElse("*")}"
  }
  private def org(o: String): Pattern = Pattern(o, None)
  private def art(o: String, n: String): Pattern = Pattern(o, Some(n))

  /** The single approved test framework (munit). Its artifacts must be Test scope. */
  val approvedTestFramework: Seq[Pattern] =
    Seq(art("org.scalameta", "munit"), art("org.scalameta", "munit-diff"))

  /** Any other test framework or test library: rejected in every scope (one test framework). */
  val otherTestFrameworks: Seq[Pattern] = Seq(
    org("org.scalatest"),
    org("org.scalatestplus"),
    org("org.scalacheck"),
    org("org.specs2"),
    art("com.lihaoyi", "utest"),
    art("junit", "junit"),
    org("org.junit.jupiter"),
    org("org.junit.vintage"),
    org("org.testng"),
    art("dev.zio", "zio-test"),
    art("dev.zio", "zio-test-sbt"),
    org("com.disneystreaming"),
    art("org.scalameta", "munit-scalacheck")
  )

  /** Logging implementations and bindings: Runtime (or Test) scope only. */
  val loggingImpls: Seq[Pattern] = Seq(
    art("ch.qos.logback", "logback-classic"),
    art("ch.qos.logback", "logback-core"),
    art("org.slf4j", "slf4j-simple"),
    art("org.slf4j", "slf4j-nop"),
    art("org.slf4j", "slf4j-jdk14"),
    art("org.slf4j", "slf4j-log4j12"),
    art("org.slf4j", "slf4j-reload4j"),
    art("org.apache.logging.log4j", "log4j-core"),
    art("org.apache.logging.log4j", "log4j-slf4j-impl"),
    art("org.apache.logging.log4j", "log4j-slf4j2-impl"),
    art("ch.qos.reload4j", "reload4j"),
    art("log4j", "log4j")
  )

  /** JSON libraries other than uPickle: rejected in every scope (one JSON library). */
  val otherJsonLibraries: Seq[Pattern] = Seq(
    org("io.circe"),
    art("com.typesafe.play", "play-json"),
    art("org.playframework", "play-json"),
    org("org.json4s"),
    org("com.github.plokhotnyuk.jsoniter-scala"),
    org("io.spray"),
    art("dev.zio", "zio-json"),
    art("com.fasterxml.jackson.module", "jackson-module-scala"),
    // Plain Jackson is a JSON library too. Only declared dependencies are checked, so Spark's
    // Provided, transitive jackson-databind/jackson-core stay allowed.
    art("com.fasterxml.jackson.core", "jackson-databind"),
    art("com.fasterxml.jackson.core", "jackson-core"),
    org("io.argonaut"),
    org("com.google.code.gson"),
    org("org.json")
  )

  /** AWS SDK for Java v2 organization; every module of it must resolve to Versions.awsSdk. */
  val awsSdkOrg = "software.amazon.awssdk"

  /**
   * The one HTTP client of the runtime AWS SDK: the synchronous Apache HttpClient 4 client. Chosen
   * over url-connection-client for its bounded, configurable connection pool (maximum connections,
   * acquisition timeout, connection time-to-live, idle reaper), which a long-running multi-threaded
   * service needs. Its jars (apache-client, httpclient 4.5.13, httpcore 4.4.16, commons-codec
   * 1.17.1, commons-logging 1.2) add about 1.6 MB.
   */
  val approvedAwsHttpClient = "apache-client"

  /**
   * Other SDK HTTP clients: forbidden on runtime classpaths (storage, rag, services) and therefore
   * in the service image. The SDK service modules pull apache5-client and netty-nio-client at
   * runtime scope, so storage excludes them on every SDK dependency (build.sbt awsSdkModule).
   */
  val otherAwsHttpClients: Set[String] =
    Set("netty-nio-client", "apache5-client", "url-connection-client", "aws-crt-client")

  /**
   * AWS SDK modules allowed only in Test scope: named-profile SSO credential resolution for the
   * opt-in storage integration suite and the opt-in real-Bedrock smoke test of rag. Deployed
   * services use their ECS task role, never SSO.
   */
  val testOnlyLibraries: Seq[Pattern] = Seq(art(awsSdkOrg, "sso"), art(awsSdkOrg, "ssooidc"))

  /**
   * The exact set of AWS SDK v2 modules each project may declare, artifact -> scope ("compile" or
   * "test"). A project not listed declares none. checkAwsSdkDeclarations fails on any declared SDK
   * module outside this table, on a scope mismatch, on an entry that is not declared, and on a
   * declaration that does not exclude every other SDK HTTP client (build.sbt awsSdkModule). Compile
   * modules of storage and rag reach services and the service image by design (rag and services
   * depend on storage); none may reach an EMR job jar (checkJobJarAwsSdk).
   *   - storage: S3, DynamoDB, S3 Vectors, Neptune data API, SQS (bounded embedding work queue),
   *     and the one approved HTTP client; SSO modules for the opt-in integration suite.
   *   - rag: Bedrock Runtime (embedding and model calls); SSO modules for the opt-in real-Bedrock
   *     smoke test.
   */
  val allowedAwsSdkModules: Map[String, Map[String, String]] = Map(
    "storage" -> Map(
      "s3" -> "compile",
      "dynamodb" -> "compile",
      "s3vectors" -> "compile",
      "neptunedata" -> "compile",
      "sqs" -> "compile",
      approvedAwsHttpClient -> "compile",
      "sso" -> "test",
      "ssooidc" -> "test"
    ),
    "rag" -> Map(
      "bedrockruntime" -> "compile",
      "sso" -> "test",
      "ssooidc" -> "test"
    )
  )

  /**
   * The Scala runtime, by origin: the standard library jars (scala-library, scala-reflect) and the
   * Scala 3 library. Scala platform modules such as org.scala-lang.modules:scala-xml are ordinary
   * libraries, not the runtime, even though their classes live under `scala/`.
   */
  val scalaRuntimeArtifacts: Set[String] = Set("scala-library", "scala-reflect", "scala3-library_3")

  def isScalaRuntime(m: ModuleID): Boolean =
    m.organization == "org.scala-lang" && scalaRuntimeArtifacts.contains(m.name)

  /** Scala platform modules (scala-xml, scala-parallel-collections, ...). */
  val scalaModulesOrg = "org.scala-lang.modules"

  private val CrossSuffix = """_(2\.1[0-3]|3)$""".r

  /** Artifact name without a Scala cross-version suffix such as `_2.13` or `_3`. */
  def baseName(name: String): String = CrossSuffix.replaceFirstIn(name, "")

  private val ExactVersion = """^[0-9]+(\.[0-9]+)+([.-][0-9A-Za-z]+)*$""".r

  /**
   * True for an exact release: digits and dots plus optional qualifiers, no ranges or snapshots.
   */
  def isExact(rev: String): Boolean = {
    val r = rev.trim
    ExactVersion.pattern.matcher(r).matches() && !r.toLowerCase.contains("snapshot")
  }

  private def scopeOf(m: ModuleID): String = m.configurations.getOrElse("compile").toLowerCase

  /** Every production module and variant must exist as a project (so both cores always build). */
  def checkProjectsPresent(projects: Set[String]): Seq[String] =
    (allowedModuleEdges.keySet ++ variants.keySet ++ testProjects + rootProject).toSeq.sorted
      .filterNot(projects)
      .map(p => s"expected project '$p' is missing from the build")

  /** Configuration mappings of a plain compile edge, as sbt reports them. */
  val plainCompileMappings: Set[String] =
    Set("compile", "compile->compile", "compile->default(compile)")

  /**
   * The only production edges that may carry more than a plain compile mapping: services tests
   * reuse rag's and storage's test fixtures. Each such edge must be exactly `compile->compile;
   * test->test` (testFixtureMapping): the compile half is the approved module edge, the test half
   * adds the dependency's Test classes and Test-scope libraries to services/Test only. Every other
   * non-compile edge (another pair, `test->compile`, `compile->test`, a runtime mapping, a test
   * half alone) is rejected by checkGraph. Exact project ids, not logical modules.
   */
  val testFixtureEdges: Set[(String, String)] = Set("services" -> "rag", "services" -> "storage")
  val testFixtureMapping: Seq[String] = Seq("compile->compile", "test->test")

  private def mappingList(conf: String): Seq[String] =
    conf.toLowerCase.split(";").map(_.trim).filter(_.nonEmpty).toSeq

  /** True if `conf` is exactly the two testFixtureMapping mappings, in any order, once each. */
  private def isTestFixtureMapping(conf: String): Boolean = {
    val ms = mappingList(conf)
    ms.size == testFixtureMapping.size && ms.toSet == testFixtureMapping.toSet
  }

  /** Checks project edges. `edges` maps project id to (dependency id, configuration mapping). */
  def checkGraph(edges: Map[String, Seq[(String, String)]]): Seq[String] = {
    val errors = Seq.newBuilder[String]
    val production = allowedModuleEdges.keySet ++ variants.keySet
    val known = production ++ testProjects + rootProject
    edges.keys.filterNot(known).foreach { p =>
      errors +=
        s"project '$p' is not in the approved module table (CLAUDE.md); route to build-engineer"
    }
    edges.foreach { case (p, deps) =>
      if (production.contains(p)) {
        val allowed = allowedModuleEdges(logical(p))
        deps.foreach { case (d, conf) =>
          if (!allowed.contains(logical(d)))
            errors +=
              s"illegal module edge $p -> $d (allowed: ${allowed.toSeq.sorted.mkString(", ")})"
          val plain = plainCompileMappings.contains(conf.toLowerCase.trim)
          val fixture = testFixtureEdges.contains(p -> d)
          if (fixture && !plain && !isTestFixtureMapping(conf))
            errors +=
              s"module edge $p -> $d must be a plain compile edge or exactly '${testFixtureMapping.mkString(";")}', found '$conf'"
          else if (!fixture && !plain)
            errors += s"module edge $p -> $d must be a plain compile edge, found '$conf'"
        }
      } else if (testProjects.contains(p)) {
        val allowedDeps = testProjectAllowedDeps.getOrElse(p, production)
        deps.foreach { case (d, conf) =>
          if (!production.contains(d))
            errors += s"test project $p may depend only on production modules, found $d"
          else if (!allowedDeps.contains(d))
            errors +=
              s"test project $p may depend only on ${allowedDeps.toSeq.sorted.mkString(", ")}, found $d"
          val mappings = conf.toLowerCase.split(";").map(_.trim).filter(_.nonEmpty)
          if (mappings.isEmpty || !mappings.forall(_.startsWith("test->")))
            errors += s"test project $p -> $d must be Test scope only (test->...), found '$conf'"
        }
      } else if (p == rootProject && deps.nonEmpty) {
        errors +=
          s"root project must only aggregate, found classpath edges ${deps.map(_._1).mkString(", ")}"
      }
    }
    // Nothing depends on a test project: its classes and Test-scope libraries (Hadoop, Spark,
    // munit) must never reach a module, an EMR job jar, or the service image.
    edges.toSeq.sortBy(_._1).foreach { case (p, deps) =>
      deps.collect { case (d, _) if testProjects.contains(d) => d }.foreach { d =>
        errors += s"project $p depends on test project $d; no project may depend on a test project"
      }
    }
    // Transitive check: runtime modules never reach batch modules.
    def reach(p: String, seen: Set[String]): Set[String] =
      edges.getOrElse(p, Nil).map(_._1).filterNot(seen).foldLeft(seen) { (acc, d) =>
        reach(d, acc + d)
      }
    runtimeModules.foreach { r =>
      val bad = reach(r, Set.empty).map(logical).intersect(batchModules)
      if (bad.nonEmpty) errors += s"runtime module $r reaches batch module(s) ${bad.mkString(", ")}"
    }
    errors.result()
  }

  private def samePath(a: File, b: File): Boolean =
    a.toPath.toAbsolutePath.normalize == b.toPath.toAbsolutePath.normalize

  /**
   * A Compile, Runtime, or assembly classpath (`entries`: file and resolved module, if any) carries
   * nothing from test sources: no project's Test class directory (`testClassDirs`; test resources
   * are copied there too), no other `test-classes` directory, and no test framework or Test-only
   * library (munit, any other test framework, the SSO credential modules). Guards the services
   * image against the test->test half of testFixtureEdges.
   */
  def checkNoTestArtifacts(
      name: String,
      entries: Seq[(File, Option[ModuleID])],
      testClassDirs: Seq[File]
  ): Seq[String] =
    entries.flatMap { case (f, module) =>
      val dirError =
        if (testClassDirs.exists(samePath(_, f)) || f.getName == "test-classes")
          Seq(s"$name contains the test class directory $f; test sources must not reach it")
        else Nil
      val moduleError = module.toSeq.flatMap { m =>
        val testOnly = approvedTestFramework.exists(_.matches(m)) ||
          otherTestFrameworks.exists(_.matches(m)) || testOnlyLibraries.exists(_.matches(m))
        if (testOnly)
          Seq(
            s"$name contains Test-only library ${m.organization}:${m.name}:${m.revision}; it must stay on Test classpaths"
          )
        else Nil
      }
      dirError ++ moduleError
    }

  /**
   * The test->test edges work: each required dependency's Test class directory (`required`, module
   * -> directory) is on the given Test classpath. Fails if a fixture edge is dropped or loses its
   * test half while services tests still rely on it.
   */
  def checkTestFixtureClasspath(
      name: String,
      classpath: Seq[File],
      required: Map[String, File]
  ): Seq[String] =
    required.toSeq.sortBy(_._1).collect {
      case (module, dir) if !classpath.exists(samePath(_, dir)) =>
        s"$name lacks $module's test classes ($dir); the test->test edge is missing"
    }

  /**
   * Self-test of the graph and test-artifact rules on synthetic inputs, run by checkBuildPolicy so
   * that a weakened rule fails `sbt check`. Returns one error per case whose verdict is wrong.
   */
  def checkPolicySelfTest(): Seq[String] = {
    val fixture = testFixtureMapping.mkString(";")
    val baseEdges: Map[String, Seq[(String, String)]] = Map(
      "core" -> Nil,
      "storage" -> Seq("core" -> "compile->compile"),
      "rag" -> Seq("core" -> "compile->compile", "storage" -> "compile->compile"),
      "services" -> Seq("core" -> "compile->compile")
    )
    def withServices(extra: (String, String)*) =
      baseEdges.updated("services", baseEdges("services") ++ extra)
    val graphCases: Seq[(String, Map[String, Seq[(String, String)]], Boolean)] = Seq(
      ("plain compile edges", withServices("rag" -> "compile", "storage" -> "compile"), true),
      ("services fixture edges", withServices("rag" -> fixture, "storage" -> fixture), true),
      (
        "fixture edges, reversed order",
        withServices("rag" -> "test->test;compile->compile", "storage" -> "compile"),
        true
      ),
      (
        "services -> core test->test",
        baseEdges.updated("services", Seq("core" -> fixture, "rag" -> "compile")),
        false
      ),
      (
        "rag -> storage test->test",
        baseEdges.updated(
          "rag",
          Seq("core" -> "compile->compile", "storage" -> fixture)
        ),
        false
      ),
      ("services -> rag test->test only", withServices("rag" -> "test->test"), false),
      (
        "services -> rag test->compile",
        withServices("rag" -> "compile->compile;test->compile"),
        false
      ),
      ("services -> rag compile->test", withServices("rag" -> "compile->test"), false),
      (
        "services -> rag extra runtime mapping",
        withServices("rag" -> s"$fixture;runtime->test"),
        false
      ),
      ("services -> rag duplicated mapping", withServices("rag" -> s"$fixture;test->test"), false)
    )
    // Cross-module test projects: the Scala 2.13 Spark test project and its exact edges.
    val sparkEdges = baseEdges ++ Map(
      "core2_13" -> Nil,
      "sparkAnalytics" -> Seq("core2_13" -> "compile->compile"),
      "hadoop" -> Seq("core" -> "compile->compile")
    )
    def withSparkTests(deps: (String, String)*) =
      sparkEdges.updated("sparkAdversarialTests", deps)
    val sparkTestDeps = Seq("sparkAnalytics" -> "test->compile", "core2_13" -> "test->compile")
    val testProjectCases: Seq[(String, Map[String, Seq[(String, String)]], Boolean)] = Seq(
      ("sparkAdversarialTests exact edges", withSparkTests(sparkTestDeps: _*), true),
      (
        "sparkAdversarialTests -> sparkAnalytics compile",
        withSparkTests("sparkAnalytics" -> "compile->compile", "core2_13" -> "test->compile"),
        false
      ),
      (
        "sparkAdversarialTests -> hadoop",
        withSparkTests(sparkTestDeps :+ ("hadoop" -> "test->compile"): _*),
        false
      ),
      (
        "sparkAdversarialTests -> storage",
        withSparkTests(sparkTestDeps :+ ("storage" -> "test->compile"): _*),
        false
      ),
      (
        "sparkAnalytics -> sparkAdversarialTests",
        withSparkTests(sparkTestDeps: _*).updated(
          "sparkAnalytics",
          Seq("core2_13" -> "compile->compile", "sparkAdversarialTests" -> "compile->compile")
        ),
        false
      ),
      (
        "adversarialTests -> sparkAdversarialTests",
        withSparkTests(sparkTestDeps: _*)
          .updated("adversarialTests", Seq("sparkAdversarialTests" -> "test->compile")),
        false
      ),
      (
        "services -> sparkAdversarialTests test->test",
        withSparkTests(sparkTestDeps: _*).updated(
          "services",
          Seq("core" -> "compile->compile", "sparkAdversarialTests" -> "test->test")
        ),
        false
      )
    )
    val graphErrors = (graphCases ++ testProjectCases).collect {
      case (label, edges, accept) if checkGraph(edges).isEmpty != accept =>
        s"policy self-test: checkGraph ${if (accept) "rejected" else "accepted"} '$label'"
    }
    val testDir = new File("/selftest/modules/rag/target/scala-3/test-classes")
    val mainDir = new File("/selftest/modules/rag/target/scala-3/classes")
    val munit = ("org.scalameta" % "munit_3" % "1.0.0")
    val sso = (awsSdkOrg % "sso" % "2.0.0")
    val s3 = (awsSdkOrg % "s3" % "2.0.0")
    val artifactCases: Seq[(String, Seq[(File, Option[ModuleID])], Boolean)] = Seq(
      ("main classes and a library", Seq(mainDir -> None, new File("/s3.jar") -> Some(s3)), true),
      ("a test class directory", Seq(mainDir -> None, testDir -> None), false),
      ("munit", Seq(new File("/munit.jar") -> Some(munit)), false),
      ("the SSO module", Seq(new File("/sso.jar") -> Some(sso)), false)
    )
    val artifactErrors = artifactCases.collect {
      case (label, entries, accept)
          if checkNoTestArtifacts("selftest", entries, Seq(testDir)).isEmpty != accept =>
        s"policy self-test: checkNoTestArtifacts ${if (accept) "rejected" else "accepted"} '$label'"
    }
    val sparkSql = ("org.apache.spark" % "spark-sql_2.13" % Versions.spark)
    val dependencyCases: Seq[(String, String, Seq[ModuleID], Boolean)] = Seq(
      (
        "2.13 test project: auto scala-library, Test-scope spark-sql",
        "sparkAdversarialTests",
        Seq("org.scala-lang" % "scala-library" % Versions.scala213, sparkSql % Test),
        true
      ),
      (
        "2.13 test project: Provided spark-sql",
        "sparkAdversarialTests",
        Seq(sparkSql % Provided),
        false
      ),
      (
        "2.13 test project: spark-sql off the ledger version",
        "sparkAdversarialTests",
        Seq(("org.apache.spark" % "spark-sql_2.13" % "0.0.1") % Test),
        false
      ),
      (
        "Scala 3 test project: compile-scope scala-library 2.13",
        "adversarialTests",
        Seq("org.scala-lang" % "scala-library" % Versions.scala213),
        false
      )
    )
    val dependencyErrors = dependencyCases.collect {
      case (label, p, mods, accept)
          if checkTestProjectDependencies(Map(p -> mods)).isEmpty != accept =>
        s"policy self-test: checkTestProjectDependencies ${if (accept) "rejected" else "accepted"} '$label'"
    }
    graphErrors ++ artifactErrors ++ dependencyErrors
  }

  /** Every classpath edge joins two projects with the same Scala version (no 2.13/3 mixing). */
  def checkEdgeScalaVersions(
      edges: Map[String, Seq[(String, String)]],
      versions: Map[String, String]
  ): Seq[String] =
    edges.toSeq.flatMap { case (p, deps) =>
      deps.collect {
        case (d, _) if versions.get(p) != versions.get(d) =>
          s"edge $p -> $d mixes Scala ${versions.getOrElse(p, "?")} and ${versions.getOrElse(d, "?")}"
      }
    }

  /** Checks pinning, scopes, and allowed libraries of declared dependencies, per project. */
  def checkDependencies(byProject: Map[String, Seq[ModuleID]]): Seq[String] = {
    val errors = Seq.newBuilder[String]
    byProject.foreach { case (p, mods) =>
      mods.foreach { m =>
        val id = s"${m.organization}:${m.name}:${m.revision}"
        val scope = scopeOf(m)
        if (!isExact(m.revision)) errors += s"$p: floating, snapshot, or non-exact version $id"
        if (isEmrSupplied(m.organization) && !(scope == "provided" || scope == "test"))
          errors += s"$p: EMR-supplied $id must be Provided, found '$scope'"
        if (approvedTestFramework.exists(_.matches(m)) && scope != "test")
          errors += s"$p: test library $id must be Test scope, found '$scope'"
        otherTestFrameworks.find(_.matches(m)).foreach { pat =>
          errors += s"$p: $id ($pat) is a second test framework; munit is the only one allowed"
        }
        if (loggingImpls.exists(_.matches(m)) && !(scope == "runtime" || scope == "test"))
          errors += s"$p: logging implementation $id must be Runtime (or Test), found '$scope'"
        otherJsonLibraries.find(_.matches(m)).foreach { pat =>
          errors += s"$p: $id ($pat) is a second JSON library; uPickle is the only one allowed"
        }
        if (runtimeModules.contains(p) && isEmrSupplied(m.organization))
          errors += s"$p: runtime module must not declare Hadoop or Spark ($id)"
        if (testOnlyLibraries.exists(_.matches(m)) && scope != "test")
          errors +=
            s"$p: $id is for the opt-in integration suite and must be Test scope, found '$scope'"
      }
    }
    errors.result()
  }

  /**
   * Declared AWS SDK v2 modules per project equal allowedAwsSdkModules exactly (artifact and
   * scope), and every declaration excludes all of otherAwsHttpClients, so that the approved client
   * stays the only one on runtime classpaths. Version alignment is checked on the resolved
   * classpaths (checkRuntimeClasspaths).
   */
  def checkAwsSdkDeclarations(byProject: Map[String, Seq[ModuleID]]): Seq[String] =
    byProject.toSeq.sortBy(_._1).flatMap { case (p, mods) =>
      val sdk = mods.filter(_.organization == awsSdkOrg)
      val allowed = allowedAwsSdkModules.getOrElse(p, Map.empty)
      val declared = sdk.map(m => m.name -> scopeOf(m))
      val errors = Seq.newBuilder[String]
      declared.groupBy(_._1).collect { case (n, ds) if ds.size > 1 => n }.toSeq.sorted.foreach {
        n => errors += s"$p: AWS SDK module $awsSdkOrg:$n is declared more than once"
      }
      declared.foreach { case (n, scope) =>
        allowed.get(n) match {
          case None =>
            errors +=
              s"$p: AWS SDK module $awsSdkOrg:$n is not in BuildPolicy.allowedAwsSdkModules; route to build-engineer"
          case Some(expected) if expected != scope =>
            errors += s"$p: AWS SDK module $awsSdkOrg:$n must be '$expected' scope, found '$scope'"
          case _ => ()
        }
      }
      allowed.keySet.diff(declared.map(_._1).toSet).toSeq.sorted.foreach { n =>
        errors +=
          s"$p: BuildPolicy.allowedAwsSdkModules lists $awsSdkOrg:$n, which the project does not declare"
      }
      sdk.foreach { m =>
        val excluded = m.exclusions.filter(_.organization == awsSdkOrg).map(_.name).toSet
        val missing = otherAwsHttpClients.diff(excluded).toSeq.sorted
        if (missing.nonEmpty)
          errors +=
            s"$p: AWS SDK module $awsSdkOrg:${m.name} does not exclude ${missing.mkString(", ")}; declare it with awsSdkModule"
      }
      errors.result()
    }

  /**
   * EMR job jars bundle no AWS SDK v2 module: the SDK is a runtime-module dependency (storage, rag,
   * services) and reaches the service image only. A job that needs S3 uses the Hadoop file system
   * that EMR supplies.
   */
  def checkJobJarAwsSdk(bundled: Map[String, Seq[ModuleID]]): Seq[String] =
    bundled.toSeq.filter { case (artifact, _) => jobModules.contains(artifact) }.sortBy(_._1)
      .flatMap { case (artifact, mods) =>
        mods.filter(_.organization == awsSdkOrg).map { m =>
          s"$artifact job jar would bundle AWS SDK module ${m.organization}:${m.name}:${m.revision}; the AWS SDK belongs to runtime modules only"
        }
      }

  /**
   * The Scala library that sbt declares for project `p` (autoScalaLibrary): scala-library at
   * Versions.scala213 for a Scala 2.13 project, scala3-library at Versions.scala otherwise.
   */
  private def isAutoScalaLibrary(p: String, m: ModuleID): Boolean =
    m.organization == "org.scala-lang" && {
      if (scala213Projects.contains(p))
        m.name == "scala-library" && m.revision == Versions.scala213
      else baseName(m.name) == "scala3-library" && m.revision == Versions.scala
    }

  /**
   * Cross-module test projects (tests/) declare Test-scope dependencies only, so nothing they add
   * can reach a compile or runtime classpath (and no project depends on them; see checkGraph). A
   * test project that runs Hadoop jobs (adversarialTests) or Spark jobs (sparkAdversarialTests)
   * declares Hadoop or Spark itself, because the batch modules' Provided jars do not propagate;
   * those declarations must use the ledger versions that the module compiles against and EMR runs
   * (Versions.hadoop, Versions.spark), and an SLF4J binding must be Versions.slf4jHadoop, the line
   * of the slf4j-api that Hadoop resolves.
   */
  def checkTestProjectDependencies(byProject: Map[String, Seq[ModuleID]]): Seq[String] =
    byProject.toSeq.filter { case (p, _) => testProjects.contains(p) }.flatMap { case (p, mods) =>
      mods.flatMap { m =>
        val id = s"${m.organization}:${m.name}:${m.revision}"
        val scope = scopeOf(m)
        val scopeError =
          // The Scala library that sbt adds to every project (autoScalaLibrary) is exempt.
          if (scope != "test" && !isAutoScalaLibrary(p, m))
            Seq(s"$p: test project dependency $id must be Test scope, found '$scope'")
          else Nil
        val expected =
          if (m.organization == "org.apache.hadoop") Some(Versions.hadoop)
          else if (m.organization == "org.apache.spark") Some(Versions.spark)
          else if (loggingImpls.exists(_.matches(m)) && m.organization == "org.slf4j")
            Some(Versions.slf4jHadoop)
          else None
        val versionError = expected.filter(_ != m.revision).map { v =>
          s"$p: $id must use the ledger version $v that the production module uses"
        }
        scopeError ++ versionError
      }
    }

  /**
   * Resolved (transitive) classpaths that each artifact bundles must not contain Hadoop or Spark:
   * the job jars (EMR supplies both) and the service image (CLAUDE.md rule 3).
   */
  def checkBundledClasspaths(bundled: Map[String, Seq[ModuleID]]): Seq[String] =
    bundled.toSeq.flatMap { case (artifact, mods) =>
      mods.filter(m => isEmrSupplied(m.organization)).map { m =>
        s"$artifact bundles ${m.organization}:${m.name}:${m.revision} (transitively); Hadoop and Spark must stay Provided by EMR and out of service images"
      }
    }

  /**
   * Resolved classpaths of the runtime modules (storage, rag, services Runtime, and storage Test)
   * may carry the AWS SDK, but only as one aligned release (Versions.awsSdk, the BOM guarantee),
   * with exactly the approved synchronous HTTP client and no other SDK HTTP client, no Netty, and
   * no AWS SDK v1. Hadoop and Spark are refused here as on every bundled classpath (rule 3).
   */
  def checkRuntimeClasspaths(classpaths: Map[String, Seq[ModuleID]]): Seq[String] =
    classpaths.toSeq.sortBy(_._1).flatMap { case (cp, mods) =>
      val errors = Seq.newBuilder[String]
      def id(m: ModuleID) = s"${m.organization}:${m.name}:${m.revision}"
      val sdk = mods.filter(_.organization == awsSdkOrg)
      sdk.filter(_.revision != Versions.awsSdk).foreach { m =>
        errors +=
          s"$cp resolves ${id(m)}; every AWS SDK module must be Versions.awsSdk ${Versions.awsSdk}"
      }
      sdk.filter(m => otherAwsHttpClients(m.name)).foreach { m =>
        errors +=
          s"$cp resolves ${id(m)}; the only AWS SDK HTTP client allowed is $approvedAwsHttpClient (exclude it in awsSdkModule)"
      }
      if (sdk.nonEmpty && !sdk.exists(_.name == approvedAwsHttpClient))
        errors += s"$cp has AWS SDK modules but not the approved HTTP client $approvedAwsHttpClient"
      mods.filter(_.organization == "io.netty").foreach { m =>
        errors += s"$cp resolves ${id(m)}; Netty must not reach runtime classpaths"
      }
      mods.filter(_.organization == "com.amazonaws").foreach { m =>
        errors += s"$cp resolves AWS SDK v1 ${id(m)}; runtime code uses AWS SDK v2 only"
      }
      mods.filter(m => isEmrSupplied(m.organization)).foreach { m =>
        errors += s"$cp resolves ${id(m)}; Hadoop and Spark must never reach runtime modules"
      }
      errors.result()
    }

  /**
   * EMR job jars bundle no logging implementation or SLF4J binding: the cluster supplies the
   * logging backend with Hadoop and Spark, and a bundled binding would compete with it. A binding
   * declared in Test scope (for readable LocalJobRunner failures) never reaches the bundled
   * (Runtime) classpath; this check fails if one ever does, for example through a Runtime-scope
   * declaration or a transitive dependency.
   */
  def checkJobJarLogging(bundled: Map[String, Seq[ModuleID]]): Seq[String] =
    bundled.toSeq.filter { case (artifact, _) => jobModules.contains(artifact) }.flatMap {
      case (artifact, mods) =>
        mods.filter(m => loggingImpls.exists(_.matches(m))).map { m =>
          s"$artifact job jar would bundle logging implementation ${m.organization}:${m.name}:${m.revision}; EMR supplies the logging backend, keep bindings in Test scope"
        }
    }

  /**
   * The hadoop project's Test-scope SLF4J binding (slf4j-simple, Versions.slf4jHadoop) must be from
   * the same SLF4J line as the slf4j-api that Provided Hadoop resolves: SLF4J 1.7 finds bindings
   * through StaticLoggerBinder and 2.x through ServiceLoader providers, so a mismatched binding is
   * silently ignored (NOP logging) or drags a different slf4j-api onto the test classpath.
   * `providedHadoop` holds the non-evicted Provided modules of the hadoop project.
   */
  def checkHadoopTestBinding(providedHadoop: Seq[ModuleID]): Seq[String] = {
    val apis = providedHadoop.filter(m => m.organization == "org.slf4j" && m.name == "slf4j-api")
    if (apis.isEmpty)
      Seq(
        "hadoop: Provided Hadoop no longer resolves org.slf4j:slf4j-api; revisit the Test-scope binding (Versions.slf4jHadoop)"
      )
    else
      apis.filter(_.revision != Versions.slf4jHadoop).map { m =>
        s"hadoop: Provided Hadoop resolves slf4j-api ${m.revision}, but Versions.slf4jHadoop (Test-scope slf4j-simple) is ${Versions.slf4jHadoop}; they must be equal"
      }
  }

  /**
   * A job jar must not bundle any artifact that its Provided EMR dependencies (Hadoop or Spark and
   * their transitive closure) already supply on the cluster: the bundled copy would duplicate or
   * clash with the cluster's (for example parquet or jackson under Spark). The Scala runtime is
   * handled by checkJobScalaRuntime.
   *
   * Exception: a Scala platform module (org.scala-lang.modules, for example scala-xml or
   * scala-parallel-collections) that EMR's Spark already supplies. The job then relies on EMR's
   * copy: the jar excludes it (assemblyExcludedJars, verified by verifyJobJar), and every version
   * of it in the Provided resolution, including one evicted by a newer version that core asks for,
   * must equal the version the job compiles against, because EMR's version is the one that runs.
   * `provided` holds every module report of the Provided configuration (evicted included).
   */
  def checkBundledOverlapsProvided(
      artifact: String,
      bundled: Seq[ModuleID],
      provided: Seq[(ModuleID, Boolean)]
  ): Seq[String] = {
    val providedVersions: Map[(String, String), Set[String]] =
      provided.groupBy { case (m, _) => m.organization -> m.name }.map { case (k, ms) =>
        k -> ms.map(_._1.revision).toSet
      }
    bundled
      .filterNot(_.organization == "org.scala-lang")
      .flatMap { m =>
        providedVersions.get(m.organization -> m.name).toSeq.flatMap { versions =>
          val id = s"${m.organization}:${m.name}:${m.revision}"
          if (m.organization != scalaModulesOrg)
            Seq(
              s"$artifact bundles $id, which its Provided Hadoop/Spark dependencies already supply on EMR; depend on the Provided copy instead"
            )
          else if (versions != Set(m.revision))
            Seq(
              s"$artifact compiles against $id, but EMR's Spark supplies ${versions.toSeq.sorted.mkString(", ")}, which wins at run time; pin the ledger entry to the EMR version"
            )
          else Nil
        }
      }
  }

  /** Scala platform modules that the job takes from its Provided (EMR) classpath, by org:name. */
  def emrSuppliedScalaModules(provided: Seq[ModuleID]): Set[(String, String)] =
    provided.filter(_.organization == scalaModulesOrg).map(m => m.organization -> m.name).toSet

  /**
   * Scala runtime handling of job jars: Scala 3 jobs shade their bundled runtime; the Scala 2.13
   * Spark job bundles no Scala runtime and only `_2.13` artifacts.
   */
  def checkJobScalaRuntime(
      shadesScala: Map[String, Boolean],
      sparkPackagesScala: Boolean,
      sparkBundled: Seq[ModuleID]
  ): Seq[String] = {
    val errors = Seq.newBuilder[String]
    shadesScala.foreach { case (p, shades) =>
      val expected = !scala213Projects.contains(p)
      if (shades != expected)
        errors += s"$p job jar: shading of the Scala runtime must be $expected, found $shades"
    }
    if (sparkPackagesScala)
      errors += "sparkAnalytics job jar must not bundle scala-library (EMR supplies Scala 2.13)"
    sparkBundled.foreach { m =>
      val foreignCross = m.name.endsWith("_3") || m.name.endsWith("_2.12")
      val scala3Runtime = m.organization == "org.scala-lang" && m.name.startsWith("scala3-")
      if (foreignCross || scala3Runtime)
        errors +=
          s"sparkAnalytics bundles ${m.organization}:${m.name}:${m.revision}, which is not a Scala 2.13 artifact"
    }
    errors.result()
  }

  def checkScalaVersions(byProject: Map[String, String]): Seq[String] =
    byProject.toSeq.collect {
      case (p, v) if scala213Projects.contains(p) && v != Versions.scala213 =>
        s"$p: scalaVersion $v must be Versions.scala213 (${Versions.scala213})"
      case (p, v) if !scala213Projects.contains(p) && v != Versions.scala =>
        s"$p: scalaVersion $v must be Scala 3 Versions.scala (${Versions.scala}); only ${scala213Projects.toSeq.sorted.mkString(" and ")} use 2.13"
    }

  /** Every ledger entry is an exact release. */
  def checkLedger(): Seq[String] = {
    val entries = Seq(
      "scala" -> Versions.scala,
      "scala213" -> Versions.scala213,
      "hadoop" -> Versions.hadoop,
      "spark" -> Versions.spark,
      "upickle" -> Versions.upickle,
      "slf4j" -> Versions.slf4j,
      "slf4jHadoop" -> Versions.slf4jHadoop,
      "logback" -> Versions.logback,
      "munit" -> Versions.munit,
      "awsSdk" -> Versions.awsSdk,
      "scalafmt" -> Versions.scalafmt,
      "sbt" -> Versions.sbt
    ) ++ Versions.sbtPlugins.toSeq
    val errors = entries.collect {
      case (k, v) if !isExact(v) => s"Versions.$k = '$v' is not an exact release"
    }
    val releaseErrors =
      if (Versions.javaRelease.matches("[0-9]+")) Nil
      else Seq(s"Versions.javaRelease = '${Versions.javaRelease}' must be a Java release number")
    val image = Versions.javaRuntimeImage
    val imageErrors =
      if (!isPinnedImage(image))
        Seq(
          s"Versions.javaRuntimeImage must be pinned by tag and digest (name:tag@sha256:<64 hex>), found '$image'"
        )
      else Nil
    errors ++ releaseErrors ++ imageErrors
  }

  /**
   * `[registry[:port]/]name:tag@sha256:<64 lowercase hex>`. Both the tag and the digest are
   * required: the digest is the real pin, the tag keeps the Java version readable and checkable.
   */
  private val PinnedImage =
    """^([a-z0-9.-]+(:[0-9]+)?/)?[a-z0-9]+([._/-][a-z0-9]+)*:[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}@sha256:[0-9a-f]{64}$""".r

  def isPinnedImage(image: String): Boolean = PinnedImage.pattern.matcher(image).matches()

  /**
   * .sbt files in project/ that IDE tooling generates and .gitignore excludes (Metals writes
   * project/metals.sbt with sbt-bloop). They are never committed, so checkMirrors skips them, but
   * only while .gitignore lists them; every other .sbt file in project/ is checked.
   */
  val generatedPluginFiles: Set[String] = Set("metals.sbt")

  /** Dockerfiles that must exist (each with at least one FROM line equal to the ledger image). */
  val requiredDockerfiles: Seq[String] = Seq("packaging/services/Dockerfile")

  private val PluginLine =
    """^\s*addSbtPlugin\(\s*"([^"]+)"\s*%\s*"([^"]+)"\s*%\s*"([^"]+)"\s*\)\s*$""".r

  /**
   * Satellite pins mirror the ledger exactly: build.properties sbt.version, every addSbtPlugin in
   * the project-level .sbt files, the .scalafmt.conf version, and Dockerfile base images.
   */
  def checkMirrors(root: File): Seq[String] = {
    val errors = Seq.newBuilder[String]

    // .scalafmt.conf
    val fmtConf = root / ".scalafmt.conf"
    val VersionLine = """^\s*version\s*=\s*"?([^"\s]+)"?\s*$""".r
    val fmtVersion = IO.readLines(fmtConf).collectFirst { case VersionLine(v) => v }
    if (!fmtVersion.contains(Versions.scalafmt))
      errors +=
        s".scalafmt.conf version ${fmtVersion.getOrElse("<missing>")} != Versions.scalafmt ${Versions.scalafmt}"

    // project/build.properties
    val props = root / "project" / "build.properties"
    val SbtLine = """^\s*sbt\.version\s*=\s*(\S*)\s*$""".r
    val sbtVersions =
      if (props.exists) IO.readLines(props).collect { case SbtLine(v) => v } else Nil
    sbtVersions match {
      case Seq(v) if v == Versions.sbt && isExact(v) => ()
      case Seq(v) =>
        errors +=
          s"project/build.properties sbt.version '$v' must be exactly Versions.sbt ${Versions.sbt}"
      case other =>
        errors += s"project/build.properties must set sbt.version exactly once, found ${other.size}"
    }

    // project/*.sbt plugin pins (committed files; git-ignored generated files are skipped)
    val ignored = {
      val gi = root / ".gitignore"
      if (gi.exists) IO.readLines(gi).map(_.trim).toSet else Set.empty[String]
    }
    def gitIgnored(name: String): Boolean =
      Seq(name, s"project/$name", s"/project/$name").exists(ignored)
    if (!(root / "project" / "plugins.sbt").exists)
      errors += "project/plugins.sbt is missing"
    val pluginFiles = (root / "project" * "*.sbt").get
      .filterNot(f => generatedPluginFiles(f.getName) && gitIgnored(f.getName))
      .sortBy(_.getName)
    val declared = Seq.newBuilder[(String, String)]
    pluginFiles.foreach { f =>
      val rel = s"project/${f.getName}"
      IO.readLines(f).zipWithIndex.foreach { case (raw, i) =>
        val line = raw.trim
        if (!line.startsWith("//")) {
          line match {
            case PluginLine(o, n, v) =>
              declared += (s"$o:$n" -> v)
              if (!isExact(v)) errors += s"$rel:${i + 1}: plugin $o:$n version '$v' is not exact"
            case _ if line.contains("addSbtPlugin") =>
              errors +=
                s"$rel:${i + 1}: addSbtPlugin must be one literal org % name % exact-version pin"
            case _ if line.contains("libraryDependencies") || line.contains("resolvers") =>
              errors += s"$rel:${i + 1}: only addSbtPlugin pins are allowed in the meta-build"
            case _ => ()
          }
        }
      }
    }
    val plugins = declared.result()
    plugins.groupBy(_._1).collect { case (k, vs) if vs.size > 1 => k }.foreach { k =>
      errors += s"plugin $k is declared more than once"
    }
    plugins.foreach { case (k, v) =>
      Versions.sbtPlugins.get(k) match {
        case None => errors += s"plugin $k is not in Versions.sbtPlugins"
        case Some(l) if l != v => errors += s"plugin $k version $v != Versions.sbtPlugins $l"
        case _ => ()
      }
    }
    Versions.sbtPlugins.keySet.diff(plugins.map(_._1).toSet).foreach { k =>
      errors += s"Versions.sbtPlugins entry $k has no addSbtPlugin in project/*.sbt"
    }

    // Dockerfiles: the required ones must exist, and every Dockerfile under packaging/ must have
    // at least one FROM line, each naming exactly Versions.javaRuntimeImage.
    requiredDockerfiles.filterNot(r => (root / r).exists).foreach { r =>
      errors += s"$r is missing"
    }
    val dockerfiles = (root / "packaging" ** "Dockerfile").get.sortBy(_.getPath)
    dockerfiles.foreach { f =>
      val rel = f.relativeTo(root).map(_.getPath).getOrElse(f.getPath)
      val froms = IO.readLines(f).map(_.trim).filter(_.toUpperCase.startsWith("FROM "))
      if (froms.isEmpty) errors +=
        s"$rel: no FROM line (base image must be Versions.javaRuntimeImage)"
      froms.foreach { line =>
        val image = line.split("\\s+").drop(1).find(!_.startsWith("--")).getOrElse("<missing>")
        if (image != Versions.javaRuntimeImage)
          errors += s"$rel: base image $image != Versions.javaRuntimeImage"
      }
    }
    errors.result()
  }

  /**
   * Source of truth for the opt-in storage integration suite's variable names (owned by
   * storage-engineer). The build only reads it; it never writes there.
   */
  val storageIntegrationProfile: String =
    "modules/storage/src/test/scala/scholarchain/storage/integration/IntegrationProfile.scala"

  /** A string literal that is exactly a SCHOLARCHAIN_STORAGE_IT* variable name. */
  private val StorageItName = "\"(SCHOLARCHAIN_STORAGE_IT[A-Z0-9_]*)\"".r

  /** The SCHOLARCHAIN_STORAGE_IT* names declared as string literals in the given source text. */
  def declaredStorageIntegrationVars(source: String): Set[String] =
    StorageItName.findAllMatchIn(source).map(_.group(1)).toSet

  /**
   * The names the build forwards to the storageIntegration JVM must equal, as a set and without
   * duplicates, the SCHOLARCHAIN_STORAGE_IT* names declared in storageIntegrationProfile, so a
   * variable added to (or dropped from) the suite fails `sbt check` until the build forwards it.
   * Offline: reads one source file, never the environment.
   */
  def checkStorageIntegrationEnv(root: File, forwarded: Seq[String]): Seq[String] = {
    val src = root / storageIntegrationProfile
    if (!src.exists)
      Seq(s"$storageIntegrationProfile is missing; cannot verify storageIntegration env forwarding")
    else {
      val declared = declaredStorageIntegrationVars(IO.read(src))
      val fwd = forwarded.toSet
      val dupes = forwarded.diff(forwarded.distinct).distinct
      val notForwarded = (declared -- fwd).toSeq.sorted
      val undeclared = (fwd -- declared).toSeq.sorted
      (if (declared.isEmpty)
         Seq(s"$storageIntegrationProfile declares no SCHOLARCHAIN_STORAGE_IT* names")
       else Nil) ++
        dupes.map(n => s"storageIntegrationEnv lists $n more than once") ++
        notForwarded.map(n =>
          s"$n is declared in $storageIntegrationProfile but not forwarded by storageIntegrationEnv"
        ) ++
        undeclared.map(n =>
          s"storageIntegrationEnv forwards $n, which $storageIntegrationProfile does not declare"
        )
    }
  }

  /**
   * Sources of truth for the opt-in rag suites' environment (owned by rag-engineer and
   * domain-engineer respectively). The build only reads them; it never writes there.
   *   - ragIntegrationProfile declares the SCHOLARCHAIN_RAG_IT* names;
   *   - ragTestSources is searched so that a suite reading a SCHOLARCHAIN_RAG_IT* name directly,
   *     outside the profile, is caught too;
   *   - configLoaderSource declares `val ConfigFileEnvVar = "..."`;
   *   - configExample is core's complete configuration v1 example, whose ${SCHOLARCHAIN_*}
   *     placeholders are the names ragIntegration forwards for the deployment configuration file.
   */
  val ragIntegrationProfile: String =
    "modules/rag/src/test/scala/scholarchain/rag/integration/RagIntegrationProfile.scala"
  val ragTestSources: String = "modules/rag/src/test/scala"
  val configLoaderSource: String =
    "modules/core/src/main/scala/scholarchain/core/config/ConfigLoader.scala"
  val configExample: String =
    "modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml"

  /** A string literal that is exactly a SCHOLARCHAIN_RAG_IT* variable name. */
  private val RagItName = "\"(SCHOLARCHAIN_RAG_IT[A-Z0-9_]*)\"".r

  /** ConfigLoader's declaration of the configuration-file variable. */
  private val ConfigFileDecl = "val\\s+ConfigFileEnvVar\\s*=\\s*\"([A-Z0-9_]+)\"".r

  /** A configuration placeholder, as ConfigLoader resolves it: `${SCHOLARCHAIN_...}`. */
  private val Placeholder = "\\$\\{(SCHOLARCHAIN_[A-Z0-9_]+)\\}".r

  /** The SCHOLARCHAIN_RAG_IT* names declared as string literals in the given source text. */
  def declaredRagIntegrationVars(source: String): Set[String] =
    RagItName.findAllMatchIn(source).map(_.group(1)).toSet

  /** The distinct ${SCHOLARCHAIN_*} placeholder names in a configuration file's text. */
  def configPlaceholders(text: String): Set[String] =
    Placeholder.findAllMatchIn(text).map(_.group(1)).toSet

  /**
   * Placeholders in a deployment configuration file that ragIntegration does not forward, sorted.
   * Used by ragIntegration before forking (names only; values are never read or printed).
   */
  def unforwardedPlaceholders(text: String, forwarded: Seq[String]): Seq[String] =
    (configPlaceholders(text) -- forwarded.toSet).toSeq.sorted

  /** Set equality without duplicates between a forwarded list and its source of truth. */
  private def sameNames(
      listName: String,
      forwarded: Seq[String],
      sourceName: String,
      declared: Set[String]
  ): Seq[String] = {
    val fwd = forwarded.toSet
    forwarded.diff(forwarded.distinct).distinct.map(n => s"$listName lists $n more than once") ++
      (declared -- fwd).toSeq.sorted.map(n =>
        s"$n is declared in $sourceName but not forwarded by $listName"
      ) ++
      (fwd -- declared).toSeq.sorted.map(n =>
        s"$listName forwards $n, which $sourceName does not declare"
      )
  }

  /**
   * The ragIntegration forwarded environment must match its sources of truth, so that a variable
   * added to (or dropped from) the rag suites or the configuration contract fails `sbt check` until
   * the build forwards it:
   *   1. ragIntegrationEnv equals the SCHOLARCHAIN_RAG_IT* names declared in ragIntegrationProfile,
   *      and no other rag test source uses a SCHOLARCHAIN_RAG_IT* name the profile does not
   *      declare;
   *   2. configFileEnv equals ConfigLoader.ConfigFileEnvVar;
   *   3. configPlaceholderEnv equals the placeholders of configExample.
   * Offline: reads source files, never the environment.
   */
  def checkRagIntegrationEnv(
      root: File,
      ragIntegrationEnv: Seq[String],
      configFileEnv: String,
      configPlaceholderEnv: Seq[String]
  ): Seq[String] = {
    def required(rel: String)(f: String => Seq[String]): Seq[String] = {
      val src = root / rel
      if (!src.isFile) Seq(s"$rel is missing; cannot verify ragIntegration env forwarding")
      else f(IO.read(src))
    }
    val profile = required(ragIntegrationProfile) { text =>
      val declared = declaredRagIntegrationVars(text)
      if (declared.isEmpty) Seq(s"$ragIntegrationProfile declares no SCHOLARCHAIN_RAG_IT* names")
      else {
        val elsewhere = ((root / ragTestSources) ** "*.scala").get
          .filterNot(_ == root / ragIntegrationProfile)
          .flatMap { f =>
            (declaredRagIntegrationVars(IO.read(f)) -- declared).toSeq.sorted.map(n =>
              s"${IO.relativize(root, f).getOrElse(f.toString)} uses $n, which " +
                s"$ragIntegrationProfile does not declare (declare it there so the build forwards it)"
            )
          }
        sameNames("ragIntegrationEnv", ragIntegrationEnv, ragIntegrationProfile, declared) ++
          elsewhere
      }
    }
    val configFile = required(configLoaderSource) { text =>
      ConfigFileDecl.findFirstMatchIn(text).map(_.group(1)) match {
        case None => Seq(s"$configLoaderSource declares no ConfigFileEnvVar")
        case Some(n) if n != configFileEnv =>
          Seq(s"configFileEnv is $configFileEnv but $configLoaderSource reads $n")
        case Some(_) => Nil
      }
    }
    val placeholders = required(configExample) { text =>
      val declared = configPlaceholders(text)
      if (declared.isEmpty) Seq(s"$configExample has no $${SCHOLARCHAIN_*} placeholders")
      else sameNames("configPlaceholderEnv", configPlaceholderEnv, configExample, declared)
    }
    profile ++ configFile ++ placeholders
  }

  private def entryNames(jar: File): Vector[String] = {
    val zip = new ZipFile(jar)
    try zip.entries().asScala.map(_.getName).toVector
    finally zip.close()
  }

  private def classEntries(jars: Seq[File]): Set[String] =
    jars.filter(_.isFile).flatMap(entryNames).filter(_.endsWith(".class")).toSet

  /**
   * Inspects a built EMR job jar. No Hadoop or Spark classes in any job jar, and no unshaded Scala
   * runtime classes, judged by origin: a class whose path occurs in one of `runtimeJars`
   * (scala-library, scala-reflect, scala3-library on the job's classpath). Shaded (Scala 3) jobs
   * must carry the renamed runtime; unshaded (Scala 2.13) jobs must carry no shaded runtime and no
   * class of `emrScalaModuleJars` (Scala platform modules that EMR's Spark supplies). Other
   * `scala/` classes, for example a scala-lang.modules jar in a job where EMR does not supply it,
   * are ordinary bundled library classes. Returns (errors, summary).
   */
  def inspectJobJar(
      jar: File,
      shadesScala: Boolean,
      runtimeJars: Seq[File],
      emrScalaModuleJars: Seq[File]
  ): (Seq[String], String) = {
    val names = entryNames(jar)
    def count(prefix: String) = names.count(n => n.startsWith(prefix) && !n.endsWith("/"))
    val runtimeClasses = classEntries(runtimeJars)
    val emrModuleClasses = classEntries(emrScalaModuleJars)
    val spark = count("org/apache/spark/")
    val hadoopClasses = count("org/apache/hadoop/")
    val scalaPrefixed = count("scala/")
    val runtime = names.count(runtimeClasses)
    val emrModules = names.count(emrModuleClasses)
    val shaded = count("scholarchain/shaded/scala/")
    val awsSdk = count("software/amazon/awssdk/")
    val errors = Seq.newBuilder[String]
    if (runtimeClasses.isEmpty)
      errors += "no Scala runtime jar found on the classpath; cannot verify the Scala runtime"
    if (spark > 0) errors += s"$spark org/apache/spark/ entries (Spark must be Provided)"
    if (hadoopClasses > 0)
      errors += s"$hadoopClasses org/apache/hadoop/ entries (Hadoop must be Provided)"
    if (runtime > 0)
      errors +=
        s"$runtime unshaded Scala runtime classes (scala-library/scala-reflect/scala3-library)"
    if (emrModules > 0)
      errors += s"$emrModules classes of Scala modules that EMR's Spark already supplies"
    if (shadesScala && shaded == 0)
      errors += "no scholarchain/shaded/scala/ entries; the Scala 3 runtime was not shaded"
    if (!shadesScala && shaded > 0)
      errors += s"$shaded shaded Scala entries in a Scala 2.13 job jar (EMR supplies Scala)"
    if (awsSdk > 0)
      errors += s"$awsSdk software/amazon/awssdk/ entries (the AWS SDK belongs to runtime modules)"
    val summary =
      s"${names.size} entries; Scala runtime classes=$runtime, EMR-supplied Scala module " +
        s"classes=$emrModules, all scala/=$scalaPrefixed, scholarchain/shaded/scala/=$shaded, " +
        s"org/apache/spark/=$spark, org/apache/hadoop/=$hadoopClasses, " +
        s"software/amazon/awssdk/=$awsSdk"
    (errors.result(), summary)
  }

  /** Resource files that the AWS SDK discovers at run time and that the assembly must keep. */
  def isSdkRegistrationFile(path: String): Boolean =
    path.startsWith("software/amazon/awssdk/") && path.endsWith("/execution.interceptors")

  private def nonBlankLines(bytes: Array[Byte]): Set[String] =
    new String(bytes, "UTF-8").split("\r?\n").map(_.trim).filter(l =>
      l.nonEmpty && !l.startsWith("#")
    ).toSet

  /** (entry name -> non-blank lines) of every entry selected by `select` in the given jars. */
  private def textEntries(jars: Seq[File], select: String => Boolean): Map[String, Set[String]] =
    jars.filter(_.isFile).flatMap { jar =>
      val zip = new ZipFile(jar)
      try
        zip.entries().asScala.filter(e => !e.isDirectory && select(e.getName)).map { e =>
          val in = zip.getInputStream(e)
          try e.getName -> nonBlankLines(IO.readBytes(in))
          finally in.close()
        }.toVector
      finally zip.close()
    }.groupBy(_._1).map { case (k, vs) => k -> vs.flatMap(_._2).toSet }

  val sdkHttpServiceFile = "META-INF/services/software.amazon.awssdk.http.SdkHttpService"

  /**
   * Inspects the services assembly jar (the service image content). No Hadoop, Spark, or Netty
   * classes (CLAUDE.md rule 3; one AWS SDK HTTP client); the SDK's ServiceLoader file must name
   * exactly the approved HTTP client; every META-INF/services file and every AWS SDK
   * execution.interceptors file found in the runtime classpath jars must be present in the assembly
   * with all of its lines (no dropped provider or interceptor registrations). Returns (errors,
   * summary).
   */
  def inspectServicesJar(jar: File, runtimeJars: Seq[File]): (Seq[String], String) = {
    val names = entryNames(jar)
    def count(prefix: String) = names.count(n => n.startsWith(prefix) && !n.endsWith("/"))
    val spark = count("org/apache/spark/")
    val hadoopClasses = count("org/apache/hadoop/")
    val netty = count("io/netty/") + count("software/amazon/awssdk/http/nio/")
    val apache5 = count("software/amazon/awssdk/http/apache5/")
    val urlConn = count("software/amazon/awssdk/http/urlconnection/")
    val codegen = count("codegen-resources/")
    def registration(n: String) = isSdkRegistrationFile(n) || n.startsWith("META-INF/services/")
    val expected = textEntries(runtimeJars, registration)
    val actual = textEntries(Seq(jar), registration)
    val errors = Seq.newBuilder[String]
    if (spark > 0) errors += s"$spark org/apache/spark/ entries (Spark must stay out of services)"
    if (hadoopClasses > 0)
      errors += s"$hadoopClasses org/apache/hadoop/ entries (Hadoop must stay out of services)"
    if (netty > 0) errors += s"$netty Netty or SDK async HTTP client entries"
    if (apache5 + urlConn > 0)
      errors +=
        s"${apache5 + urlConn} entries of an SDK HTTP client other than $approvedAwsHttpClient"
    if (!names.contains("software/amazon/awssdk/http/apache/ApacheHttpClient.class"))
      errors += s"the approved SDK HTTP client $approvedAwsHttpClient is missing"
    actual.get(sdkHttpServiceFile) match {
      case Some(lines) if lines == Set("software.amazon.awssdk.http.apache.ApacheSdkHttpService") =>
        ()
      case other =>
        errors +=
          s"$sdkHttpServiceFile must list only ApacheSdkHttpService, found ${other.getOrElse(Set.empty).toSeq.sorted.mkString(", ")}"
    }
    if (!expected.keys.exists(_.startsWith("META-INF/services/software.amazon.awssdk.")))
      errors += "no AWS SDK ServiceLoader registrations on the runtime classpath; cannot verify"
    expected.toSeq.sortBy(_._1).foreach { case (path, lines) =>
      actual.get(path) match {
        case None => errors += s"$path is on the runtime classpath but missing from the assembly"
        case Some(got) if !lines.subsetOf(got) =>
          errors += s"$path lost registrations: ${(lines -- got).toSeq.sorted.mkString(", ")}"
        case _ => ()
      }
    }
    val interceptors = expected.keys.count(isSdkRegistrationFile)
    val summary =
      s"${names.size} entries; org/apache/spark/=$spark, org/apache/hadoop/=$hadoopClasses, " +
        s"netty/async=$netty, other SDK HTTP clients=${apache5 + urlConn}, " +
        s"codegen-resources/=$codegen, execution.interceptors files kept=$interceptors, " +
        s"META-INF/services files kept=${expected.size - interceptors}"
    (errors.result(), summary)
  }
}
