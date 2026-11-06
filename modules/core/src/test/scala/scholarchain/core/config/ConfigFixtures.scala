package scholarchain.core.config

import scholarchain.core.TestResources

/** The example configuration and a dummy environment for it (dummy values only). */
object ConfigFixtures {
  val ExampleText: String =
    TestResources.text("/scholarchain/core/config/scholarchain-config-v1.example.yaml")

  val Env: Map[String, String] = Map(
    "SCHOLARCHAIN_ENVIRONMENT" -> "test",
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
}
