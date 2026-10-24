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
  /** Scala 3 LTS line: every project except the Spark job and the 2.12 variant of core. */
  val scala = "3.3.8"

  /**
   * Scala 2.12 for the Spark job (sparkAnalytics) and the 2.12 cross-build of core. Must equal the
   * Scala version of Spark on the target EMR release (emr-7.14.0 ships Scala 2.12.18).
   */
  val scala212 = "2.12.18"

  /** Java release targeted by scalac and javac (EMR 7.x default runtime and the service image). */
  val javaRelease = "17"

  // EMR-supplied runtime (Provided scope). Matched to Amazon EMR release emr-7.14.0:
  // Hadoop 3.4.2-amzn, Spark 3.5.8-amzn (built for Scala 2.12.18 on the cluster).
  val hadoop = "3.4.2"
  val spark = "3.5.8"

  // Single JSON library for the whole codebase (published for Scala 3 and 2.12).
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
   * Cross-build shim for core (scala.jdk.CollectionConverters and 2.13-style collection APIs on
   * 2.12). Must equal the version that Spark on EMR supplies (spark-core_2.12 3.5.8 declares
   * 2.7.0): the Spark job takes it from EMR, and checkBuildPolicy fails on a mismatch.
   */
  val scalaCollectionCompat = "2.7.0"

  // Single test framework (published for Scala 3 and 2.12).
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
