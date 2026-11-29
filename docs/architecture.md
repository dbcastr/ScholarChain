# ScholarChain architecture

Owner: documentation-engineer (Phase 17). Every diagram here is drawn from the code and Terraform
as committed, not from the course specification's recommended design. Each section names its
sources. Section 7 lists what the specification asks for or offers as optional that was not
implemented, or was implemented differently.

Related documents: data flow and identifiers in [`data-lineage.md`](data-lineage.md); routes in
[`api-reference.md`](api-reference.md); agent ownership in [`agents.md`](agents.md) (constitutional,
owned by factory-engineer); threat model, limits and runbook in
[`threat-model.md`](threat-model.md), [`service-limits.md`](service-limits.md) and
[`runbook.md`](runbook.md).

**State of the environment.** The cloud environment was deployed, used for the Phase 15
experiments, and destroyed on 2026-11-27. The Terraform state then held 0 managed resources
([`reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md`](../reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md)).
The runtime diagrams describe the last deployed configuration
([`infra/terraform/environments/course.tfvars`](../infra/terraform/environments/course.tfvars),
deployment `20261126T075813Z-b4ac4421c8a4`).

## 1. Build time: the agentic factory

The repository was built by Claude Code subagents under a one-writer ownership map. The
authoritative description is [`docs/agents.md`](agents.md); this diagram only summarizes it.

```text
Human architect (ratifies phases, approves plans, deployments, cost; commits; runs cleanup)
        |
        v
Claude Code main session = orchestrator (writes work orders and docs/agent-runs/** only)
        |   hub and spoke: subagents never call each other
        +--> factory-engineer         CLAUDE.md, docs/agents.md, .claude/**, .mcp.json
        +--> build-engineer           build.sbt, project/**, packaging/**
        +--> domain-engineer          modules/core
        +--> dataset-engineer         datasets/**
        +--> hadoop-engineer          modules/hadoop
        +--> entity-resolution-eng.   modules/entity-resolution
        +--> spark-engineer           modules/spark
        +--> storage-engineer         modules/storage
        +--> rag-engineer             modules/rag, prompts/**
        +--> service-engineer         modules/services
        +--> test-engineer            tests/**
        +--> code-reviewer            read-only verdicts
        +--> infra-engineer           infra/**, scripts/**
        +--> deploy-engineer          reports/deployments/**, reports/releases/**
        +--> experiment-engineer      experiments/**, load-tests/**
        +--> documentation-engineer   README.md, docs/** (with exceptions)
        +--> incident-responder       docs/incidents/**
        +--> dependency-updater       version values, reports/dependency-updates/**
        |
        v
Deterministic floor: .claude/settings.json permission rules and the hooks
guard-dangerous.sh, guard-ownership.sh, format-scala.sh, verify-tests-ran.sh,
validate-agent-files.sh (docs/agents.md section 7)
        |
        v
Repository + phase evidence under docs/agent-runs/phase-NN/ (one phase, one human commit)
```

Sources: [`CLAUDE.md`](../CLAUDE.md), [`docs/agents.md`](agents.md) sections 1, 2 and 7,
[`.claude/agents/`](../.claude/agents/), [`.claude/hooks/`](../.claude/hooks/).

## 2. Build time: sbt projects and module dependencies

```text
                         +-----------------+
                         |  core (Scala 3) |  shared records, stable IDs, JSON, config contracts
                         +-----------------+
                          ^   ^   ^   ^   ^
          +---------------+   |   |   |   +-------------------+
          |                   |   |   |                       |
   +-------------+  +------------------+  +---------+   +-----------+
   | hadoop      |  | entityResolution |  | storage |<--| rag       |
   | (Scala 3)   |  | (Scala 3)        |  |         |   |           |
   +-------------+  +------------------+  +---------+   +-----------+
                                               ^              ^
                                               |              |
                                          +-----------------------+
                                          | services              |  depends on core, storage, rag
                                          +-----------------------+

   +----------------------+        +-------------------------+
   | core2_13 (Scala 2.13)|<-------| sparkAnalytics          |  modules/spark, Scala 2.13
   +----------------------+        +-------------------------+

   Test-only projects (depended on by nothing):
   adversarialTests (tests/adversarial)          -> core, hadoop, entityResolution, storage, rag, services
   contractTests, integrationTests, endToEndTests -> same set (Test scope)
   sparkAdversarialTests (tests/spark-adversarial, Scala 2.13) -> sparkAnalytics, core2_13
```

- Edges are exactly those in [`build.sbt`](../build.sbt) (`dependsOn` of each project) and match
  the table in [`CLAUDE.md`](../CLAUDE.md). `checkBuildPolicy`, part of `sbt check`, checks the
  module graph, scopes, pins and that no test artifact reaches a job jar or the services image.
- `core` is cross-built with `sbt-projectmatrix` for Scala 3.3.8 (`core`) and 2.13.17
  (`core2_13`), because Spark on the target EMR release (emr-spark-8.1.0, Spark 4.1.1) runs
  Scala 2.13 ([`project/Versions.scala`](../project/Versions.scala)).
- Hadoop, entity resolution and Spark never depend on each other. They exchange versioned files
  (the Hadoop `graph-export-manifest-v1`, the run manifests and JSON Lines or Parquet datasets),
  as described in [`data-lineage.md`](data-lineage.md).
- `services` has two Test-scope-only edges to `storage` and `rag` test classes (`test->test`);
  `checkBuildPolicy` rejects any test class on its Compile or Runtime classpath or in the
  assembly.
- Artifacts: `sbt packageJobs` builds three EMR job jars (hadoop, entityResolution,
  sparkAnalytics, each stamped with its Git SHA); `sbt dockerLocal` builds the one services image
  `scholarchain-services:<sha>` from [`packaging/services/Dockerfile`](../packaging/services/Dockerfile).
  No Hadoop or Spark jar is in the services image (`verifyServicesJar`).

## 3. Build time: the bounded data pipeline

The pipeline is one Step Functions state machine (`aws_sfn_state_machine.pipeline`,
[`infra/terraform/workflow.tf`](../infra/terraform/workflow.tf)). The EMR stages run on a transient
cluster that the state machine creates and terminates; the load and embedding stages run as ECS
RunTask on Fargate with the services image. The stage order below is from
[`infra/terraform/README.md`](../infra/terraform/README.md), "Bounded pipeline stages".

```text
S3 raw bucket  <dataset_id>/snapshot_date=YYYY-MM-DD/...   (dblp, openalex, crossref, orcid)
        |
        |  Step Functions: scholarchain-<env>-pipeline
        |  ValidateRunInput -> CreateCluster (EMR emr-spark-8.1.0, m5.xlarge, transient)
        v
+---------------- EMR cluster -------------------------------------------------------+
| HadoopStage  (PipelineDriver, 5 MapReduce jobs on YARN)                            |
|   normalize -> identifiers                                                         |
|            -> blocking -> candidates                                               |
|            -> teams                                                                |
|   writes s3://<curated>/curated/hadoop/run=<id>/snapshot=<tag>/  + graph-export    |
|   manifest                                                                         |
|      |                                                                             |
| EntityResolutionStage (ResolveCli, single JVM, -Xmx6g on the primary node)         |
|   writes s3://<curated>/curated/entity-resolution/run=<id>/                        |
|      |                                                                             |
| SparkStage (GraphAnalyticsJob, spark-submit client mode)                           |
|   writes s3://<graph>/graph/spark-graph-analytics/run=<id>/  (Parquet + load       |
|   exports + manifests)                                                             |
+------------------------------------------------------------------------------------+
        |  TerminateCluster
        |  ReadEntityResolutionRecord -> ReadSparkRecord -> CheckStageRecords
        |  (stage records s3://<reports>/reports/pipeline/<execution>/<stage>.json)
        v
+---------------- ECS RunTask on Fargate (services image) ---------------------------+
| RecordRunManifest  storage-loader record-run-manifest -> DynamoDB run-ledger       |
| MetricsLoad        storage-loader metrics-load        -> DynamoDB researcher-      |
|                                                          metric-cache              |
| NameIndexLoad      storage-loader name-index-load     -> DynamoDB entity-link-cache|
| EmbedEnqueue       rag embed-enqueue                  -> SQS embedding queue,      |
|                                                          DynamoDB run-ledger EMB#  |
| EmbedWork (loop)   rag embed-work                     -> embedding provider, S3    |
|                                                          Vectors, S3 rag bucket    |
| [NeptuneLoadOptedIn -> NeptuneLoad]  storage-loader neptune-load                   |
|                     -> S3 graph/neptune-load/run=<id>/plan=<hash>/ -> Neptune bulk |
|                        loader; lock item in DynamoDB artifact-registry             |
+------------------------------------------------------------------------------------+
        |
        v
PipelineSucceeded       (failure, timeout, abort -> EventBridge rule -> SNS alerts topic)
```

- Each ECS state checks the container exit code. embed-work exit 9 means "more work" and is
  retried after a wait, at most `embed_work_max_iterations` (3) sessions. NeptuneLoad runs only
  when Neptune is enabled and the run's approval record says `neptune_load: true`. One Neptune
  cluster holds exactly one graph run (put-if-absent lock in the artifact-registry table).
- The operator starts the execution with `scripts/run-bounded-pipeline.sh --env course ...`
  ([`scripts/run-bounded-pipeline.sh`](../scripts/run-bounded-pipeline.sh) header). The same three
  EMR stages can run locally with `--local` (MapReduce local mode, local Spark, no AWS); the load
  and embedding stages run only in the cloud.
- Last complete run: p15-10k-07, 2026-11-26, SUCCEEDED in 1 h 21 min, including the Neptune load
  ([`reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md`](../reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md)).

## 4. Runtime: query path

```text
Client (HTTPS, Authorization: Bearer <key>)
   |
   v
Route 53 alias api.<zone>  ->  ACM certificate  ->  Application Load Balancer (public subnets)
   |   listener rules by path: /v1/query*  /v1/jobs/*  /v1/evidence/*  /v1/graph/*  /v1/explain/*
   v
ECS cluster on Fargate (private app subnets), one image, one task definition per service
   |
   +-- query-api (8081) ---- SYNC: runs the collaboration workflow in-process ------------+
   |        |                ASYNC: writes query-job (DynamoDB), sends to SQS query-job   |
   |        v                                                                             |
   |   SQS query-job queue (+ DLQ) --> query-worker (no port): same workflow, job ledger   |
   |                                                                                       |
   |   Collaboration workflow (modules/rag CollaborationWorkflow), stages in order:        |
   |     query-planner (deterministic keyword rules, query-planner-v1)                     |
   |     researcher-resolver (name index, DynamoDB entity-link-cache)                      |
   |     collaboration-metrics (DynamoDB researcher-metric-cache, top-k and per window)    |
   |     path-finder, community-analyst (Neptune reader, bounded openCypher templates)     |
   |     semantic-context (query embedding -> S3 Vectors QueryVectors -> S3 text, hash     |
   |                       checked against the vector metadata)                            |
   |     evidence-builder (evidence-bundle-v1, deterministic and semantic lists apart)     |
   |     answer-synthesis (Amazon Bedrock Converse, Claude Haiku 4.5, prompt               |
   |                       answer-synthesis-v6, schema-validated output)                   |
   |     claim-verification (deterministic; unsupported claims rejected or labelled)       |
   |     audit (DynamoDB: query-session plan and answer, evidence-bundle bundle and        |
   |            query-audit-v2 record)                                                     |
   |                                                                                       |
   +-- jobs-api (8082)     DynamoDB query-job, stored answers                              |
   +-- evidence-api (8083) DynamoDB evidence-bundle (byEvidence index)                     |
   +-- explain-api (8085)  DynamoDB evidence-bundle (audit), query-session (plan)          |
   +-- graph-api (8084)    Neptune reader (node and 1-hop neighbors); desired count 0      |
```

- Services, ports, path patterns and main classes: `local.services` in
  [`infra/terraform/locals.tf`](../infra/terraform/locals.tf) and
  [`Mains.scala`](../modules/services/src/main/scala/scholarchain/services/Mains.scala).
  Per-service wiring: [`Composition.scala`](../modules/services/src/main/scala/scholarchain/services/runtime/Composition.scala)
  (query-api and the worker open the Neptune reader, the query embedder and the Bedrock model;
  graph-api opens only the Neptune reader; jobs, evidence and explain read DynamoDB only).
- Stage names are the ones recorded in archived explain responses
  ([`experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/explain.jsonl`](../experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/explain.jsonl)).
  The planner is rule-based ([`QueryPlanner.scala`](../modules/rag/src/main/scala/scholarchain/rag/workflow/QueryPlanner.scala)).
  `models.verificationModel` is configured but not invoked: claim verification is deterministic
  ([`infra/config/scholarchain-config-course.yaml`](../infra/config/scholarchain-config-course.yaml), `models` comment).
- Exact counts, ranks, paths, components, communities, bridges and coreness come from DynamoDB
  metric records and Neptune; vector similarity only supplies semantic context
  ([`CLAUDE.md`](../CLAUDE.md), architecture invariants).
- Query embeddings use the active embedding provider. In the final deployment that was Voyage
  `voyage-4-lite` over the NAT gateway, with the API key injected by ECS from Secrets Manager;
  earlier deployments used Amazon Titan Text Embeddings V2 on Bedrock
  ([`infra/terraform/README.md`](../infra/terraform/README.md), "Embedding provider";
  `embedding_provider = "voyage"` in `course.tfvars`).
- Autoscaling: query-api and graph-api are Application Auto Scaling targets (1 to 2 tasks, ALB
  request count and CPU policies) ([`infra/terraform/autoscaling.tf`](../infra/terraform/autoscaling.tf));
  the other services run a fixed count. Final counts: query-api, jobs-api, evidence-api,
  explain-api and query-worker 1 each, graph-api 0.

## 5. Runtime: AWS deployment topology

```text
Region us-east-1, one VPC in two pinned Availability Zones                (network.tf)
+---------------------------------------------------------------------------------------+
| public subnets   ALB (HTTPS 443, client CIDRs from TF_VAR_ingress_allowed_cidrs), NAT  |
| app subnets      ECS Fargate services and pipeline tasks; EMR transient cluster        |
| data subnets     Neptune cluster (port 8182; writer db.r8g.large in the final config)  |
| gateway endpoints S3, DynamoDB; interface endpoints off in course; VPC flow logs on    |
+---------------------------------------------------------------------------------------+
Regional services:
  S3 buckets        raw, curated, graph, rag, reports, logs, artifacts: SSE-KMS with the data
                    key; plus an access-logs bucket with SSE-S3 (AES256); all with public
                    access blocked and versioning (data_lake.tf)
  S3 Vectors        one vector bucket, two index sets of five (-v1 Titan, -v2 Voyage),
                    dimension 1024, cosine (vectors.tf)
  DynamoDB          8 tables: run-ledger, entity-link-cache, query-session, evidence-bundle,
                    artifact-registry, researcher-metric-cache, query-job, idempotency
                    (dynamodb.tf; keys from storage TableDesigns.scala); PITR on
  SQS               embedding + DLQ, query-job + DLQ, TLS-only policy (workflow.tf)
  Step Functions    pipeline, service-rollback (workflow.tf)
  EMR               security configuration and stage scripts; transient clusters created by
                    the pipeline state machine; the standing cluster is off (enable_emr false)
  ECS + ECR         cluster, one ECR repository (services), 6 service and 3 pipeline task
                    definitions (compute.tf); Cloud Map private DNS namespace
  Bedrock           Claude Haiku 4.5 through the US inference profile (synthesis); Titan
                    Text Embeddings V2 when embedding_provider = bedrock
  Secrets Manager   api-keys document (digests only), Voyage API key (foundation.tf)
  KMS               one data key for buckets, tables, queues, logs, state machines
  Observability     CloudWatch log groups, metric filters, 9 alarm definitions (19 alarms in
                    the last deployment, all OK per its deployment report), dashboard;
                    EventBridge rules (pipeline failed, EMR cluster failed, ECS task failed to
                    start) -> SNS alerts topic; AWS Budgets monthly budget (observability.tf,
                    workflow.tf, foundation.tf)
  Route 53 + ACM    certificate and alias record in the human-owned hosted zone (dns.tf)
Outside the stack:  Terraform state bucket (bootstrap/state-backend), the hosted zone and domain
                    registration (human-owned), the Voyage API (external HTTPS endpoint)
```

Sources: the resource list of `infra/terraform/*.tf` and the Layout table of
[`infra/terraform/README.md`](../infra/terraform/README.md). The smoke test of the last deployment
checked 8 DynamoDB tables with PITR, 8 buckets with all public access blocks on, 10 vector
indexes of dimension 1024, 4 queues and both state machines ACTIVE
([`reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json)).

IAM roles (one per duty, [`infra/terraform/iam.tf`](../infra/terraform/iam.tf)): ECS execution,
service task, loader, Neptune bulk load, EMR service and EC2, pipeline state machine,
service-rollback state machine, pipeline operator, release deployer and experiment operator.

## 6. Deployment path

```text
commit C --sbt dockerLocal--> image scholarchain-services:<C>
         --scripts/plan.sh --env course--> plan.tfplan + plan.sha256 + summary.json
human: approval record (account, Region, git_sha C, plan sha256, cost bound) committed alone (A)
deploy-engineer at A: scripts/deploy.sh --env course --plan-dir ... --approval-record ...
   gates 1-6 -> record pre-deploy ECS state -> push image tag <C> -> terraform apply <plan file>
   -> wait for services -> scripts/smoke-test.sh -> evidence reports/deployments/<stamp>-<sha12>/
   on failure: VERIFICATION_FAILED -> scripts/rollback.sh --from-deploy (service-rollback SFN)
```

Source: [`scripts/deploy.sh`](../scripts/deploy.sh) header. The runbook
([`runbook.md`](runbook.md)) covers operation; the README lists the exact commands.

## 7. Not implemented, optional, or implemented differently

| Specification item | Status in this repository | Evidence |
|---|---|---|
| Optional OpenSearch tier (hybrid BM25, facets, hot tier) | **Not implemented.** No OpenSearch resource in Terraform, no adapter in `modules/storage`. S3 Vectors is the only semantic tier | `infra/terraform/*.tf` resource list; `modules/storage` sources |
| Datasets arXiv, Semantic Scholar, Papers with Code (named in the spec's J02) | **Not selected.** Semantic Scholar was considered and rejected (key-gated, ODC-BY); arXiv and Papers with Code were not evaluated | [`datasets/dataset-manifest.yaml`](../datasets/dataset-manifest.yaml) `portfolio.considered_not_selected` |
| OpenCitations | Normalizer implemented and in the manifest; **not ingested in course runs** (`opencitations: []`) | manifest `portfolio.not_ingested_in_course_runs`; course configuration `hadoop.inputs` |
| Spec job chain J01-J09 | Implemented as five MapReduce jobs; J09 is a manifest written by the Hadoop driver, not a separate job | [`data-lineage.md`](data-lineage.md) section 3 |
| LLM adjudication of ambiguous entity matches | **No model-backed adjudicator.** The request and response schemas, the prompt (`er-adjudication-prompt-v1`) and a deterministic local fake exist; `ResolveCli` accepts only `--adjudicator none\|fake`, and every course run used `none`, so band pairs stay unresolved | [`ResolveCli.scala`](../modules/entity-resolution/src/main/scala/scholarchain/er/pipeline/ResolveCli.scala); p15-10k-07 `run-manifest.json` `input.adjudicator`; [`docs/evaluation.md`](evaluation.md) section 9 ("LLM ER path: n = 0") |
| Separate runtime agent services (spec "Runtime microservice graph") | The agents are stages of one in-process workflow inside query-api and query-worker; the five APIs plus the worker are the independently deployable services | section 4 |
| Verification model | Configured (core requires it) but **not invoked**; verification is deterministic | course configuration `models` comment |
| graph-api in the cloud | Implemented and tested; **desired count 0 in every recorded deployment**, so never served | `service_desired_counts` in `course.tfvars`; deployment outputs |
| Graph neighbors beyond 1 hop | **Not served.** `MaxNeighborDepth = 1` | [`GraphQueries.scala`](../modules/storage/src/main/scala/scholarchain/storage/neptune/GraphQueries.scala) |
| Query constraints `window`, `graphLimit`, `vectorLimit`, `maxPathDepth` | Refused with 422; only `timeoutMs` is applied | [`api-reference.md`](api-reference.md) section 3.1 |
| OpenAPI document | **Not produced**; [`api-reference.md`](api-reference.md) and the frozen wire examples stand in | `git ls-files` |
| Standing EMR cluster with managed scaling | Defined in Terraform behind `enable_emr`, **off in course**; each run uses a transient cluster | `course.tfvars` |
| VPC interface endpoints | Defined, **off in course** (`enable_interface_endpoints = false`); egress through the NAT gateway | `course.tfvars` |
| Optional CI workflows (`.github/workflows/`) | **None**, by human decision (2026-11-11); `scripts/check.sh` is the validation entry point | [`scripts/README.md`](../scripts/README.md) first paragraph |
| 50K input run | **Not run.** The m5.xlarge primary node allows at most 6 GiB of ER heap, and Terraform refuses `pipeline_input = "50k"` on it | [`infra/terraform/README.md`](../infra/terraform/README.md), entity-resolution heap section; only `p15-10k-*` runs exist under `reports/deployments/pipeline-runs/` |
| `/readyz` through the ALB | Not exposed; readiness is inferred from served requests (accepted limitation) | [`scripts/README.md`](../scripts/README.md) |
| Spec recommended S3 layout (`works/snapshot=.../run_id=...`) | Different, run-scoped layout `<zone>/<stage>/run=<runId>/` | [`data-lineage.md`](data-lineage.md) section 2 |
