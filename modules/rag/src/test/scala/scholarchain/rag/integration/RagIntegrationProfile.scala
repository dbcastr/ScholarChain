package scholarchain.rag.integration

import java.util.Properties

import software.amazon.awssdk.auth.credentials.{AwsCredentialsProvider, ProfileCredentialsProvider}

/** munit tag of the opt-in AWS suites (the same tag name storage uses). */
object AwsIntegration extends munit.Tag("AwsIntegration")

/**
 * The opt-in switch and settings of rag's AWS suites (BedrockSmokeSuite, AwsIngestionSuite).
 *
 * How they run: ONLY through `sbt ragIntegration` (the `rag/AwsIntegration/test` configuration, a
 * forked JVM that receives exactly the names in [[AllVars]], `SCHOLARCHAIN_CONFIG_FILE` and the
 * configuration placeholders of core's v1 example; build-engineer's checkBuildPolicy keeps the
 * build's forwarded list equal to [[AllVars]]). `sbt check` never runs them: rag/Test excludes the
 * `AwsIntegration` tag, so they show as ignored there whatever this file or the environment says.
 * Within `sbt ragIntegration` a suite runs only when BOTH gates are also open:
 *
 *   1. `enabled=true` in the test resource `scholarchain/rag/rag-integration.properties` (false in
 *      the repository; flipped locally by the operator, never committed);
 *   2. `SCHOLARCHAIN_RAG_IT=1` in the environment.
 *
 * Otherwise every AWS test is skipped (`assume`). Only variable NAMES appear here; a new variable
 * must be declared in this object (as a string literal) so the build's drift check forwards it.
 *
 * The ingestion suite is run-scoped (see `BoundedIngestion.runScoped`): a random `it-<scope>` text
 * prefix, the five Terraform-provisioned `it-*` indexes (`it-` plus each production index name,
 * dimension `s3Vectors.dimension`), no DynamoDB writes, and cleanup of exactly what it recorded.
 *
 * Variables:
 *   - `SCHOLARCHAIN_RAG_IT`: "1" to enable.
 *   - `SCHOLARCHAIN_RAG_IT_PROFILE`: AWS named profile (IAM Identity Center or static), read only
 *     through the SDK's profile provider; credential values never pass through this code.
 *   - `SCHOLARCHAIN_RAG_IT_REGION`, `SCHOLARCHAIN_RAG_IT_MODEL_ID`,
 *     `SCHOLARCHAIN_RAG_IT_DIMENSION`: Bedrock smoke test target.
 *   - `SCHOLARCHAIN_RAG_IT_GRAPH_RUN_ID`, `SCHOLARCHAIN_RAG_IT_CODE_VERSION`: bounded ingestion
 *     input (the Spark graph run to render and the Git SHA of the code); the deployment
 *     configuration comes from `SCHOLARCHAIN_CONFIG_FILE` (core ConfigLoader) and its
 *     `SCHOLARCHAIN_*` placeholders.
 */
object RagIntegrationProfile {
  val Enable = "SCHOLARCHAIN_RAG_IT"
  val Profile = "SCHOLARCHAIN_RAG_IT_PROFILE"
  val Region = "SCHOLARCHAIN_RAG_IT_REGION"
  val ModelId = "SCHOLARCHAIN_RAG_IT_MODEL_ID"
  val Dimension = "SCHOLARCHAIN_RAG_IT_DIMENSION"
  val GraphRunId = "SCHOLARCHAIN_RAG_IT_GRAPH_RUN_ID"
  val CodeVersion = "SCHOLARCHAIN_RAG_IT_CODE_VERSION"

  val AllVars: Vector[String] =
    Vector(Enable, Profile, Region, ModelId, Dimension, GraphRunId, CodeVersion)

  lazy val properties: Properties = {
    val p = new Properties
    val in = getClass.getResourceAsStream("/scholarchain/rag/rag-integration.properties")
    try p.load(in)
    finally in.close()
    p
  }

  def prop(key: String): String =
    Option(
      properties.getProperty(key)
    ).map(_.trim).getOrElse(throw new IllegalStateException(s"missing $key"))

  def env(name: String): Option[String] = sys.env.get(name).map(_.trim).filter(_.nonEmpty)

  /** Why the AWS suites are skipped, or None when both gates are open. */
  def skipReason: Option[String] =
    if (prop("enabled") != "true") Some("rag-integration.properties enabled=false")
    else if (!env(Enable).contains("1")) Some(s"$Enable is not 1")
    else None

  /**
   * The deleter of the scoped run's S3 text objects. None today: storage's `ObjectStore` port has
   * no delete operation (requested from storage-engineer), and rag reaches S3 only through
   * storage's ports. Without it the ingestion suite refuses to start, so it can never leave text
   * objects behind.
   */
  val objectDeleter: Option[scholarchain.rag.ingest.ObjectDeleter] = None

  def credentials: AwsCredentialsProvider =
    ProfileCredentialsProvider.builder().profileName(
      env(Profile).getOrElse(throw new IllegalStateException(s"$Profile unset"))
    ).build()
}
