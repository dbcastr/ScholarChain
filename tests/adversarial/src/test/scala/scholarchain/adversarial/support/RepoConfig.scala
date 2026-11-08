package scholarchain.adversarial.support

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import scholarchain.core.config.{ConfigDocument, ConfigError, ConfigLoader, ServicesConfig}

/**
 * The `scholarchain-config-v1` contract example (owned by domain-engineer, read here in place,
 * never copied) with a dummy environment: every `${SCHOLARCHAIN_...}` placeholder gets an obviously
 * fake value. No real account, bucket, endpoint, or credential is used.
 */
object RepoConfig {

  /** The repository root: the nearest ancestor of the working directory that has `build.sbt`. */
  lazy val root: Path = {
    var p = Paths.get(System.getProperty("user.dir")).toAbsolutePath
    while (p != null && !Files.exists(p.resolve("build.sbt"))) p = p.getParent
    if (p == null) throw new IllegalStateException("repository root (build.sbt) not found")
    // A test project directory has no build.sbt of its own, so this is the repository root.
    p
  }

  lazy val exampleText: String = new String(
    Files.readAllBytes(
      root.resolve(
        "modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml"
      )
    ),
    StandardCharsets.UTF_8
  )

  val Env: Map[String, String] = Map(
    "SCHOLARCHAIN_ENVIRONMENT" -> "adv",
    "SCHOLARCHAIN_AWS_REGION" -> "test-region-1",
    "SCHOLARCHAIN_AWS_ACCOUNT_ID" -> "000000000000",
    "SCHOLARCHAIN_RAW_BUCKET" -> "dummy-raw",
    "SCHOLARCHAIN_CURATED_BUCKET" -> "dummy-curated",
    "SCHOLARCHAIN_GRAPH_BUCKET" -> "dummy-graph",
    "SCHOLARCHAIN_RAG_BUCKET" -> "dummy-rag",
    "SCHOLARCHAIN_REPORTS_BUCKET" -> "dummy-reports",
    "SCHOLARCHAIN_LOGS_BUCKET" -> "dummy-logs",
    "SCHOLARCHAIN_NEPTUNE_ENDPOINT" -> "dummy-neptune.invalid",
    "SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT" -> "dummy-neptune-ro.invalid",
    "SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN" ->
      "arn:aws:iam::000000000000:role/dummy-neptune-load",
    "SCHOLARCHAIN_VECTOR_BUCKET" -> "dummy-vectors",
    "SCHOLARCHAIN_EMBEDDING_QUEUE_URL" ->
      "https://sqs.test-region-1.amazonaws.com/000000000000/dummy-embedding-queue",
    "SCHOLARCHAIN_EMBEDDING_DLQ_URL" ->
      "https://sqs.test-region-1.amazonaws.com/000000000000/dummy-embedding-dlq",
    "SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE" -> "dummy-run-ledger",
    "SCHOLARCHAIN_DDB_ENTITY_LINK_CACHE_TABLE" -> "dummy-entity-link-cache",
    "SCHOLARCHAIN_DDB_QUERY_SESSION_TABLE" -> "dummy-query-session",
    "SCHOLARCHAIN_DDB_EVIDENCE_BUNDLE_TABLE" -> "dummy-evidence-bundle",
    "SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE" -> "dummy-artifact-registry",
    "SCHOLARCHAIN_DDB_RESEARCHER_METRIC_CACHE_TABLE" -> "dummy-researcher-metric-cache",
    "SCHOLARCHAIN_EMBEDDING_MODEL_ID" -> "dummy-embedding-model",
    "SCHOLARCHAIN_SYNTHESIS_MODEL_ID" -> "dummy-synthesis-model",
    "SCHOLARCHAIN_VERIFICATION_MODEL_ID" -> "dummy-verification-model",
    "SCHOLARCHAIN_HADOOP_INPUT_ROOT" -> "file:///dummy/input",
    "SCHOLARCHAIN_HADOOP_OUTPUT_ROOT" -> "file:///dummy/output",
    "SCHOLARCHAIN_DBLP_DTD_DIR" -> "file:///dummy/dtd",
    "SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID" -> ("run-" + "a" * 64),
    "SCHOLARCHAIN_SERVICES_ER_RUN_ID" -> ("run-" + "b" * 64),
    "SCHOLARCHAIN_QUERY_JOB_QUEUE_URL" ->
      "https://sqs.test-region-1.amazonaws.com/000000000000/dummy-query-job-queue",
    "SCHOLARCHAIN_QUERY_JOB_DLQ_URL" ->
      "https://sqs.test-region-1.amazonaws.com/000000000000/dummy-query-job-dlq",
    "SCHOLARCHAIN_DDB_QUERY_JOB_TABLE" -> "dummy-query-job",
    "SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE" -> "dummy-idempotency"
  )

  def doc(
      text: String = exampleText,
      env: Map[String, String] = Env
  ): Either[Vector[ConfigError], ConfigDocument] =
    ConfigLoader.fromText(text, "scholarchain-config-v1.example.yaml", env)

  lazy val services: ServicesConfig =
    doc().flatMap(ServicesConfig.from).fold(
      e => throw new IllegalStateException(e.mkString("; ")),
      identity
    )

  /*
   * Version labels the example configures and production compares against. Fixtures that must
   * agree with a configuration read from the example take these, never a copied literal, so a
   * corrected example cannot silently turn a positive fixture into an "other policy" case.
   */

  /** `entityResolution.policyVersion`: the resolver refuses candidates of any other ER policy. */
  lazy val erPolicyVersion: String = services.scholarChain.entityResolution.policyVersion

  /** `graph.policyVersion`: the graph policy of the served binding (services Composition). */
  lazy val graphPolicyVersion: String = services.scholarChain.graph.policyVersion

  /** `servicesRuntime.binding.metricVersion`: rag reads metric rows only under this label. */
  lazy val metricVersion: String = services.servicesRuntime.binding.metricVersion
}
