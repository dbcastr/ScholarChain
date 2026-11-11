# Phase 12, agent report 11: infra-engineer (repair 09 new step 5: D1, D2, D3, D5, account pin, re-plan)

Archived verbatim by the orchestrator.

```text
I ran no apply, no gated script and no sbt. Both review plans pass and nothing is committed. D1, D2, D3 and D5 are implemented, the account is pinned, and M3 is closed. All static checks pass.

STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 12 (reopened), new step 5 (repair 09). D1 deployment config file, D2 raw layout, D3 models,
D5 loader and embedding ECS tasks plus Step Functions stages, account pin, script updates, re-plan of both variants.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/infra/config/scholarchain-config-course.yaml
    The D1 deployment config: a complete scholarchain-config-v1 document with 33 ${SCHOLARCHAIN_*} placeholders.
    - Structure follows the core example.
    - entityResolution values come from modules/entity-resolution/config/er-local.yaml.
    - graph and sparkAnalytics values come from modules/spark/config/spark-local-bounded.yaml. The example's
      algorithm names are not ones the Spark job implements, so the Spark values were used.
    - hadoop uses raw-layout-v1 globs on samples/; orcidSummaries is [].
    - Service ports are 8081-8085 and the Neptune port is 8182.
- /home/daniel/Projects/ScholarChain/infra/config/local-pipeline.env.example
    Local dummy values for the 30 placeholders that the script does not set itself. No URL schemes.
- /home/daniel/Projects/ScholarChain/infra/terraform/config.tf
    Reads the config file and checks it at plan time (preconditions):
    - every placeholder in the file is supplied by Terraform;
    - configVersion is scholarchain-config-v1;
    - the hadoop.snapshots keys are the 5 raw dataset IDs, and the dblp date is well-formed;
    - vector dimension, metric and index names match the Terraform values;
    - both queues' visibility timeout, redrive count and long-poll wait match;
    - the 5 service ports and the Neptune port match.
    It uploads the file as aws_s3_object.pipeline_config at config/<env>/<sha256>/scholarchain-config.yaml.

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/):
- infra/terraform/locals.tf
  - The raw zone_prefix is now "" (comment fixed).
  - SCHOLARCHAIN_HADOOP_INPUT_ROOT is s3://<raw>/.
  - SCHOLARCHAIN_DBLP_DTD_DIR is s3://<raw>/dblp/snapshot_date=<hadoop.snapshots.dblp read from the config>/.
  - New pipeline_environment, which sets both services-binding run IDs to the sentinel run-<64 zeros>.
  - The Bedrock ARN logic is rewritten.
  - Toggle guards added: inference-profile Regions present; pipeline timeout covers the sum of the stage bounds.
- infra/terraform/variables.tf
  - Removed hadoop_input_prefix and dblp_dtd_prefix.
  - Model defaults are now the D3 Haiku profile, with validation.
  - New: inference_profile_regions, RunId validation on the services run IDs, emr_stage_timeout_minutes, and
    15 loader and embedding bounds.
  - pipeline_timeout_minutes default 180 -> 600 (see RISKS).
- infra/terraform/iam.tf
  - Loader role rewritten to the exact union of the two interface tables; the stale comment is removed.
  - Task-role Bedrock statements: the profile, plus the foundation model in us-east-1, us-east-2 and us-west-2,
    conditioned on bedrock:InferenceProfileArn (the AWS-documented pattern).
  - ecs_execution can write to the 3 new log groups.
  - The EMR raw read is now <ds>/snapshot_date=*/* for the 5 dataset IDs.
  - pipeline_states gains RunTask, StopTask, DescribeTasks, TagResource, PassRole and the ECS events rule, plus
    a read of reports/pipeline/*.
  - config/* removed from release_deployer and pipeline_operator.
- infra/terraform/compute.tf: 3 pipeline task definitions (storage-loader 1 vCPU / 4 GB, embed-enqueue
  1 vCPU / 4 GB, embed-work 1 vCPU / 2 GB) with an in-container `timeout` entryPoint, and 3 log groups.
- infra/terraform/workflow.tf: new pipeline definition, described below.
- infra/terraform/network.tf: loader_tasks security group, chained to the endpoints, the NAT and Neptune on
  8182 (with a checkov skip, justified).
- infra/terraform/emr.tf: pipeline.env uses pipeline_environment; the standing cluster uses the Terraform config key.
- infra/terraform/outputs.tf: new pipeline_config and pipeline_task_definition_arns outputs.
- infra/terraform/environments/course.tfvars: allowed_account_ids = ["577638354140"].
- infra/terraform/environments/course-all-toggles.tfvars: model placeholders removed; RunId-shaped run placeholders.
- infra/terraform/README.md: new config, raw layout and pipeline stage sections; cost tables; approval flow.
- infra/emr/bootstrap/install-scholarchain.sh: new key regex; the downloaded config's sha256 must equal the key;
  /etc/scholarchain/config-sha256 written.
- infra/emr/steps/scholarchain-stage.sh
  - Spark output root is now graph/spark-graph-analytics/ (rag BLOCKED-ON 1).
  - Stage records are pipeline-stage-record-v2, adding runId, configSha256 and canonical run directories with a
    trailing slash.
  - Run IDs are validated, and Spark's printed run directory must be the canonical one.
- scripts/run-bounded-pipeline.sh: cloud and local changes, described below.
- scripts/plan.sh: the private copy now also includes infra/config (needed by config.tf).
- scripts/cleanup.sh: inventory T3 lists running cluster tasks; --execute X1 stops pipeline tasks.
  Argument grammar unchanged.
- scripts/smoke-test.sh: R3 also checks the 3 pipeline task definitions use the image SHA.

PIPELINE STATE MACHINE (workflow.tf)
- Flow:
  CreateCluster -> Hadoop -> ER -> Spark -> TerminateCluster
  -> ReadEntityResolutionRecord, ReadSparkRecord (aws-sdk:s3:getObject on reports/pipeline/<execution>/<stage>.json)
  -> CheckStageRecords (v2, SUCCEEDED, run IDs and canonical run directories present)
  -> MetricsLoad -> NameIndexLoad [-> NeptuneLoad only when enable_neptune]
  -> EmbedEnqueue -> EmbedWork -> PipelineSucceeded
- EMR is terminated before any loader runs, so the loaders add no EMR cost.
- Each EMR step now has TimeoutSeconds = emr_stage_timeout_minutes (60).
- Each ECS stage's first command word is its wall-clock bound in seconds (passed to `timeout`); the state
  timeout is that bound plus 300 s.
- embed-work exit 9: wait 600 s, then rerun, up to 3 sessions; after that the execution fails as
  ScholarChain.EmbeddingIncomplete. Any other failure goes to LoadStageFailed.
- embed-enqueue gets --code-version = var.image_tag and --attempt = $.attempt.
- terraform console confirmed the state graph, the timeouts (2100/2100/3000/3900/2460 s; EMR 3600 s; record
  reads 60 s) and the exact command arrays.

run-bounded-pipeline.sh
- Cloud mode:
  - Refuses --config and --env-file.
  - New gate: the committed config at P must equal outputs pipeline_config.sha256, and the deployed key must
    carry that checksum.
  - No longer uploads the config; the execution input no longer has configKey.
  - The run manifest is bounded-pipeline-run-v3 and records the config file, sha256 and key plus the pipeline
    task definition ARNs.
  - Default --max-wait-minutes 200 -> 620.
- Local mode:
  - --config defaults to the course config and --env-file to local-pipeline.env.example.
  - It sets SCHOLARCHAIN_HADOOP_INPUT_ROOT=modules/hadoop/local-raw-zone,
    SCHOLARCHAIN_DBLP_DTD_DIR=<that>/dblp/snapshot_date=<dblp snapshot parsed from the config>, and the output
    root.
  - It refuses an env file that sets any of those three.

COMMANDS RUN:
- Read-only aws-mcp (one call, us-east-1): bedrock ListFoundationModels (provider Anthropic) and
  ListInferenceProfiles (SYSTEM_DEFINED).
  - anthropic.claude-haiku-4-5-20251001-v1:0 is ACTIVE with inferenceTypesSupported [INFERENCE_PROFILE] only.
  - Profile us.anthropic.claude-haiku-4-5-20251001-v1:0 routes to us-east-1, us-east-2 and us-west-2.
- AWS docs searches and reads: Step Functions ECS integration and IAM, .sync semantics, Bedrock geographic
  cross-Region IAM.
- terraform fmt / init -backend=false -lockfile=readonly / validate on the root and bootstrap modules.
- checkov.
- bash -n and shellcheck.
- scripts/plan.sh (both variants, twice; the final runs are below).
- terraform console on a private scratch copy with a local backend (no state written).
- Scratch checks (outside the repository): placeholder coverage, glob expansion against the local raw zone, and
  the local-mode parser and env grammar.

TEST RESULTS: sbt not run. I changed no Scala, and the Stop hook does not treat infra/** or scripts/** as
relevant. Scratch checks:
- placeholder coverage:
    placeholders in config: 33 / missing in env example: [] / extra in env example: [] /
    missing in terraform locals: [] / terraform keys not in config: []
- every course glob matches under modules/hadoop/local-raw-zone:
    dblp [2]; openalexWorks [1, 1]; openalexAuthors, openalexInstitutions, openalexSources, openalexTopics [1] each;
    crossrefWorks [2]; opencitations [1]; orcidSummaries [] (empty by design)
- local-mode parser: course config -> 2026-10-03; local raw zone dblp prefix exists; DTD present;
  env example: 30 assignments accepted; remote schemes [] in both files

VALIDATION RESULTS (final runs, exact output):
- terraform fmt -recursive -check (root): exit=0
- terraform validate (root): "Success! The configuration is valid."
- terraform fmt -recursive -check (bootstrap): exit=0
- terraform validate (bootstrap): "Success! The configuration is valid."
- checkov 3.x, infra/terraform: "Passed checks: 799, Failed checks: 0, Skipped checks: 29"
  - Before: 767 / 0 / 28.
  - New skip: CKV2_AWS_5 on aws_security_group.loader_tasks. The group is attached by ECS RunTask
    NetworkConfiguration inside the state machine definition JSON, which checkov cannot resolve. Same rationale
    as the 3 EMR-managed security group skips.
- bash -n, all 10 files: "bash -n: all 10 files OK"
- shellcheck -x -P SCRIPTDIR -S style scripts/*.sh scripts/lib/*.sh infra/emr/bootstrap/*.sh infra/emr/steps/*.sh
  (one command, repository root): exit=0, no findings.

PLAN SUMMARY (scripts/plan.sh, local backend, read-only profile, us-east-1; review plans: dirty tree, placeholder address):
| Variant | Add/Change/Destroy/Replace | Stateful repl. | IAM | High-cost | sha256 |
|---|---|---|---|---|---|
| course defaults (20261111T030744Z-defaults) | 270/0/0/0 (was 255) | 0 | 32 (unchanged) | 0 | f7f832889ce4c03ae97ddfdadfb634fa3ac6f24a36ca933df365e179a999718c |
| all toggles (20261111T030801Z-all-toggles) | 329/0/0/0 (was 313) | 0 | 32 (unchanged) | 21 (unchanged list) | 6592d0960eb206a2f74ca49b5109545e459b0f2fd12df9b03f116236b8a147f4 |
- Plan directories are under infra/terraform/.terraform/plans/course/. The secret scan found no secret-like
  text and the notification address is redacted in both plans.
- +15 resources in the defaults plan:
  - 3 aws_ecs_task_definition and 3 aws_cloudwatch_log_group;
  - 1 security group, 4 egress rules and 2 ingress rules;
  - 1 aws_s3_object (the config) and 1 terraform_data (config guards).
  - All toggles adds one more: the loader's NAT HTTPS egress rule.
- IAM: no new IAM resource; 32 IAM resources, unchanged. Policy contents changed for:
  - loader (rewritten and narrowed: QueryVectors, DeleteVectors, GetVectorBucket, neptune ReadDataViaQuery,
    kms:Encrypt and broad curated/* and graph/* reads removed; scoped run-directory reads and ListBucket with
    s3:prefix conditions);
  - the 6 task roles (Bedrock profile pattern);
  - ecs_execution (log groups);
  - emr_ec2 (raw scope);
  - pipeline_states (ECS and stage records);
  - release_deployer and pipeline_operator (config/* removed).
- No new standing hourly resource: the pipeline tasks are transient, and the course monthly estimate is unchanged.

COST (README updated, estimates):
- Per run, loaders and embedding on Fargate:
  - course sample: about USD 0.02-0.03;
  - every stage at its bound: USD 0.23 (USD 0.28 with Neptune).
- Bedrock Titan V2 token bound:
  - 3 sessions x (5,000,000 + 81,920) = 15.25M tokens, about USD 0.31;
  - embed-enqueue also refuses any run estimated above 10M tokens (USD 0.20);
  - course sample: under USD 0.01.
- EMR per run is still about USD 4 at the defaults (3 x 60-minute steps).
- Haiku 4.5 (services only): at most about USD 0.10 per question per call site (list price UNVERIFIED).

REQUIRED ENVIRONMENT VARIABLES (names only): SCHOLARCHAIN_AWS_READONLY_PROFILE (plans),
TF_VAR_budget_notification_email (real plans), AWS_PROFILE (deployment principal, for deploy and cleanup),
SCHOLARCHAIN_SMOKE_API_KEY (optional). Runtime: the 33 SCHOLARCHAIN_* placeholders plus SCHOLARCHAIN_CONFIG_FILE,
all supplied by Terraform; SCHOLARCHAIN_API_KEYS_DOCUMENT comes from Secrets Manager by ARN (services only).

HUMAN APPROVAL POINTS:
- Sign the review plans (checksums above). A deployable plan still needs a clean commit and the S3 backend
  (Phase 14).
- Approve the new bounds and defaults:
  - pipeline_timeout_minutes 180 -> 600 (the backstop); EMR billing is now bounded separately by
    emr_stage_timeout_minutes = 60;
  - the loader and embedding bounds;
  - loader_max_rejects = 0 and embed_work_max_dead_letters = 0 (any reject or dead letter fails the run).
- Approve the security changes: the IAM policy contents listed above and the new loader security group.
- Approve the data choice: the course inputs are the committed samples, and ORCID is not ingested.

FOR BUILD-ENGINEER (next step):
- Source file: infra/config/scholarchain-config-course.yaml.
- In-image path: /opt/scholarchain/config/scholarchain-config.yaml. It must be readable by uid 10001; the root
  filesystem is read-only at runtime. Terraform's SCHOLARCHAIN_CONFIG_FILE (var.services_config_file) points there.
- The copy must be byte-identical. Terraform output pipeline_config.sha256 is the sha256 of the committed file.
- The image must keep /opt/scholarchain/app.jar and coreutils `timeout` on PATH: the pipeline task definitions
  run `timeout --signal=TERM --kill-after=60 <secs> java -cp /opt/scholarchain/app.jar <MainClass> ...`.
  Changing the jar path breaks the loader tasks.
- Load check: run ConfigLoader on the packaged file, then ScholarChainConfig.from, ServicesRuntimeConfig.from,
  HadoopConfig.from and EntityResolutionConfig.from (and Spark's GraphAnalyticsConfig if reachable). Dummy
  values must be shape-valid; use one 12-digit account throughout:
  - SCHOLARCHAIN_AWS_ACCOUNT_ID=000000000000; SCHOLARCHAIN_AWS_REGION=us-east-1; SCHOLARCHAIN_ENVIRONMENT=course
  - SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN=arn:aws:iam::000000000000:role/policy-check
  - 4 distinct SQS URLs of the form https://sqs.us-east-1.amazonaws.com/000000000000/<name>, for
    EMBEDDING_QUEUE_URL, EMBEDDING_DLQ_URL, QUERY_JOB_QUEUE_URL and QUERY_JOB_DLQ_URL
  - SERVICES_GRAPH_RUN_ID and SERVICES_ER_RUN_ID = run-<64 hex>
  - 8 distinct DDB_* table names (QUERY_JOB and IDEMPOTENCY differ from each other and from the six)
  - Any non-empty bucket and vector bucket names and Neptune hostnames
  - EMBEDDING_MODEL_ID=amazon.titan-embed-text-v2:0; SYNTHESIS_MODEL_ID and VERIFICATION_MODEL_ID =
    us.anthropic.claude-haiku-4-5-20251001-v1:0
  - HADOOP_INPUT_ROOT=s3://policy-check-raw/, HADOOP_OUTPUT_ROOT=s3://policy-check-curated/curated/hadoop/,
    DBLP_DTD_DIR=s3://policy-check-raw/dblp/snapshot_date=2026-10-03/
  - The full name list is the 33 placeholders: the 30 in infra/config/local-pipeline.env.example plus the 3
    HADOOP and DTD ones. Its local values are not URL-shaped, so they do not pass ScholarChainConfig.from;
    use the values above instead.
- Only `course` exists. Another environment would need a per-environment image path (a D1 follow-up).

ASSUMPTIONS:
1. The course config is correct by construction. Every section is copied from a file that the core,
   entity-resolution or Spark tests already load, and the Terraform preconditions pass. I could not run the
   Scala loader. Unsure points:
   - core's tolerance of quoted string algorithm parameters together with ScholarChainConfig.from (Spark's
     config loads them through core GraphConfig);
   - empty orcidSummaries is accepted, per core's "empty means unused" wording.
2. The pipeline-environment sentinel run ID is safe: no pipeline stage reads servicesRuntime, and configHash is
   used only for run identity. I found no runtime cross-check against the services' hash.
3. The bounded course scope is the committed samples under samples/. The human uploads them (README table).
4. The US geographic profile was chosen over the global one, to keep data in US Regions.

RISKS (UNVERIFIED; Phase 14 first-run checks):
- A failed ECS runTask.sync raises States.TaskFailed with a Cause holding the task JSON. I check both
  Containers[0].ExitCode and containers[0].exitCode; if neither is present, the run fails closed.
- The aws-sdk:s3:getObject Body string is parsed with States.StringToJson.
- Choice And short-circuits after IsPresent.
- RunTask with PropagateTags needs ecs:TagResource with ecs:CreateAction.
- The Spark printed run directory equals the canonical prefix; the stage script refuses otherwise.
- Storage's ListObjectsV2 prefixes start with the run directory, as the s3:prefix conditions require.
- I do not rely on Step Functions stopping a task on a state timeout: the in-container `timeout` is the bound.
- Editing the config file replaces the standing EMR cluster (documented).
- review-report-03 M1, M2 and N1-N5 stay deferred. Only the config part of M2 is now enforced.

MANUAL ACTION REQUIRED (human):
- Before the first cloud run, upload the samples and the pinned dblp-2023-06-28.dtd to the raw-bucket prefixes
  in the README.
- Enable Bedrock model access for Claude Haiku 4.5 (Anthropic first-use form) and Titan Text Embeddings V2.
- The earlier manual actions still apply: state bucket, TF_VAR_budget_notification_email, deployment principal,
  API-key secret, ACM certificate and client CIDRs.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: build-engineer packages the config and adds the load check (new step 6); then code review of the
infrastructure diff and human sign-off of the plan; no apply
```
