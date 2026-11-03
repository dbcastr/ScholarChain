/**
 * ScholarChain version ledger: the single source of library, language, plugin, and tool versions.
 *
 * Structure (entries added or removed): build-engineer. Version string values of existing entries:
 * dependency-updater (patch and minor; major only with human approval).
 *
 * Some pins must also appear outside this file because sbt or another tool reads them before (or
 * without) compiling this ledger. Each such satellite pin mirrors an entry below, and
 * checkBuildPolicy (part of `sbt check`) fails when a mirror is missing, differs from the ledger,
 * or is not an exact release:
 *   - project/build.properties : sbt.version (mirrors `sbt`)
 *   - project/plugins.sbt (required) and any other committed .sbt file in project/ : every
 *     addSbtPlugin version (mirrors `sbtPlugins`). Git-ignored IDE files (project/metals.sbt) are
 *     skipped.
 *   - .scalafmt.conf : scalafmt-core `version` (mirrors `scalafmt`)
 *   - packaging/services/Dockerfile (required) and every other Dockerfile under packaging/ : at
 *     least one FROM line, and every FROM image equals `javaRuntimeImage`
 * When bumping one of these entries, change the mirror in the same edit.
 *
 * Rules: exact releases only. No ranges, "+", "latest", or -SNAPSHOT. checkBuildPolicy enforces
 * this for every ledger entry, every mirror above, and every declared libraryDependencies entry.
 */
object Versions {

  // Language and bytecode target.
  /** Scala 3 LTS line: every project except the Spark job and the 2.13 variant of core. */
  val scala = "3.3.8"

  /**
   * Scala 2.13 for the Spark job (sparkAnalytics) and the 2.13 cross-build of core. Must equal the
   * Scala version of Spark on the target EMR release: the application-specific release
   * emr-spark-8.1.0 (LTS, first released 2026-09-08) ships Scala 2.13.17 with Spark 4.1.1-amzn-0.
   */
  val scala213 = "2.13.17"

  /**
   * Java release targeted by scalac and javac. emr-spark-8.1.0 defaults to Amazon Corretto 17 for
   * both Spark (17, 21 available) and Hadoop (17, 11, 8 available); the service image is the same.
   */
  val javaRelease = "17"

  // EMR-supplied runtime (Provided scope). Matched to the Amazon EMR application-specific release
  // emr-spark-8.1.0: Hadoop 3.4.2-amzn-3, Spark 4.1.1-amzn-0, built for Scala 2.13.17 on the
  // cluster. The community coordinates below are the base versions of those -amzn builds.
  val hadoop = "3.4.2"
  val spark = "4.1.1"

  // Single JSON library for the whole codebase (published for Scala 3 and 2.13).
  val upickle = "4.4.3"

  // Logging: API at compile scope, implementation at Runtime scope only.
  val slf4j = "2.0.17"
  val logback = "1.5.38"

  /**
   * SLF4J line that Hadoop 3.4.2 ships (its slf4j-api 1.7.36). Used only for the hadoop project's
   * Test-scope binding org.slf4j:slf4j-simple, so LocalJobRunner failures in tests and in local
   * `hadoop/run` show their stack traces instead of being dropped by SLF4J's NOP fallback. Must
   * equal the slf4j-api version that Provided Hadoop resolves (checkBuildPolicy); change it
   * together with `hadoop`.
   */
  val slf4jHadoop = "1.7.36"

  /**
   * AWS SDK for Java v2: the release line of the software.amazon.awssdk:bom. Used by the storage
   * runtime adapters (s3, dynamodb, s3vectors, neptunedata, sqs), their single synchronous HTTP
   * client (apache-client), rag's bedrockruntime, and the Test-scope sso and ssooidc modules
   * (storage and rag); the per-project set is BuildPolicy.allowedAwsSdkModules. sbt 1.x cannot
   * import a Maven BOM, so the BOM's guarantee (one SDK version for every module) is enforced
   * instead by checkBuildPolicy: every software.amazon.awssdk module resolved on a storage, rag, or
   * services classpath must equal this entry. s3vectors was first published in 2.32.0; 2.57.6 was
   * the Maven Central <release> of both software.amazon.awssdk:bom and
   * software.amazon.awssdk:s3vectors when added (2026-10-28), and its BOM lists s3vectors and
   * neptunedata.
   */
  val awsSdk = "2.57.6"

  // Single test framework (published for Scala 3 and 2.13).
  val munit = "1.3.6"

  // scalafmt-core used by sbt-scalafmt (mirrored in .scalafmt.conf).
  val scalafmt = "3.11.5"

  // sbt launcher version (mirrored in project/build.properties).
  val sbt = "1.12.15"

  /** sbt plugins, "organization:name" -> version (mirrored in project/plugins.sbt). */
  val sbtPlugins: Map[String, String] = Map(
    "org.scalameta:sbt-scalafmt" -> "2.6.2",
    "com.eed3si9n:sbt-assembly" -> "2.5.0",
    "com.eed3si9n:sbt-projectmatrix" -> "0.11.0"
  )

  // Container base image for services. Pinned by tag and manifest-list digest; both are required
  // (name:tag@sha256:<64 hex>).
  val javaRuntimeImage =
    "eclipse-temurin:17.0.20.1_1-jre-noble@sha256:07fa0356cf354c5252947575f42ed42aa6fd921f36438b7bc77ad81c31c537dd"
}
