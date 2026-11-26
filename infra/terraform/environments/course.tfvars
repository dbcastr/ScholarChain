# course environment (human decisions 2026-11-08: Region us-east-1, environment course,
# cost bound USD 25/month). No secrets and no personal data: the alert address is
# TF_VAR_budget_notification_email, the allowed client CIDRs are TF_VAR_ingress_allowed_cidrs
# (Phase 14 repair 27; the repository is public), and the image tag is the Git SHA that
# scripts/plan.sh passes as TF_VAR_image_tag.
#
# Phase 14 deploy 2 (below) turned on the services and the ALB on top of deploy 1 (NAT). Phase 15
# cycle 1 turns Neptune on (human decision docs/agent-runs/phase-15/decision-neptune-on.md). The
# interface endpoints and the standing EMR cluster stay off. Every expensive tier is a reviewed
# change to this file (or a reviewed -var override recorded with the plan approval), and the
# cleanup script removes it afterwards.

environment = "course"
region      = "us-east-1"

# The approved account (supplied by the human architect on 2026-11-10; not a secret). The provider
# refuses to plan or apply against any other account, and scripts/deploy.sh refuses an empty list.
allowed_account_ids = ["577638354140"]

budget_limit_usd = 25

# Deploy 1 of Phase 14 (human decision 2026-11-14): foundations plus the NAT gateway, so the
# bounded pipeline's Fargate loader and embedding tasks and EMR have egress, and so the services
# reach Bedrock, S3 Vectors and the other AWS APIs without interface endpoints.
# Deploy 2 of Phase 14 (work order 15, repair 27): enable_services and enable_ingress on, to pass
# the Phase 14 gate (services healthy, image digests, an evidence-backed smoke query from the
# loaded sample data, no critical alarm). The served graph run was loaded without a Neptune graph
# (neptune_load false), and the smoke query (a top-5 ranking) is answered from the DynamoDB metric
# and ranking records and S3 Vectors, with no Neptune read.
# Phase 15 cycle 1 (work order 01, human decision 2026-11-19 "we should have neptune on to test
# experiments"): enable_neptune on, with the variables.tf defaults: one db.t4g.medium writer
# (neptune_serverless false, neptune_reader_count 0; USD 0.093/h Standard, us-east-1 Price List),
# deletion protection and a final snapshot (cleanup_mode false). The cluster starts EMPTY. The
# next bounded pipeline run whose approval record says `neptune_load: true` loads its own graph
# run, and one cluster holds one graph run for ever (infra/terraform/README.md "Neptune: one graph
# run per cluster"). Cycle 2 (graph-api to 1 and the services bound to that run) is a later
# reviewed change. Do NOT turn Neptune off by setting enable_neptune = false alone: with
# cleanup_mode false the cluster has deletion protection, so such a plan deletes the instance and
# then fails on the cluster, which stays billed for storage. Turning it off needs either
# scripts/cleanup.sh (human-run; no final snapshot) or a reviewed change that first lifts the
# protection for Neptune only (infra/terraform/README.md "Turning Neptune off later").
enable_nat                 = true
enable_interface_endpoints = false
enable_services            = true
enable_ingress             = true
enable_neptune             = true
enable_emr                 = false
enable_flow_logs           = true

# Smallest counts that pass scripts/smoke-test.sh and the Phase 14 gate (infra/terraform/README.md
# "Phase 14 deploy 2"): the smoke test calls query-api (Q1, I1, I2, ERR), jobs-api (H2),
# evidence-api (E1) and explain-api (X1), one task each. graph-api stays at 0 in Phase 15 cycle 1:
# its readiness probe and every route read Neptune, the cluster holds no graph until a pipeline run
# loads one, and the smoke test does not call it (with an empty cluster the probe would pass, but
# every graph route would answer "not found"). Changing a count is an expensive scale change
# (reviewed plan plus human approval).
# Autoscaling (Phase 15 work order 02, G2; autoscaling.tf): query-api and graph-api are scaled
# between service_autoscaling_min_tasks 1 and service_autoscaling_max_tasks 2 on the request rate
# while their count here is above 0; for them this value is the starting count. graph-api at 0
# gets a scalable target with min = max = 0, which holds it at 0 (and setting a scaled service
# back to 0 here stops its tasks); cycle 2 sets it to 1, which raises the bounds to 1..2.
# query-worker = 1 is a FLAGGED item for the human at plan review (work order 02, item 9):
# Experiment F needs a running worker to show the job queue's retry and dead-letter path (query-job
# maxReceiveCount 3). USD 0.0247/h (0.5 vCPU, 1 GB), USD 0.59/day. It has not run in the cloud
# before: deploy.sh waits for it to stabilize, so a worker that cannot start fails the deployment's
# verification and triggers the service rollback. Set it back to 0 to drop the item.
service_desired_counts = {
  query-api    = 1
  jobs-api     = 1
  evidence-api = 1
  graph-api    = 0
  explain-api  = 1
  query-worker = 1
}

# Request target of the autoscaling request policy (Phase 15 work order 04, human decision
# docs/agent-runs/phase-15/decision-05-request-target.md): 4 ALB requests per task per minute,
# FILL(RequestCountPerTarget, 0), instead of the variables.tf default of 10. Why: the Bedrock quota
# L-CCA5DF70 (cross-region requests per minute for Claude Haiku 4.5) is 10 in this account and
# stays at 10 (decision-04), and every answered query makes at least one Haiku call. At target 10
# no unthrottled load can scale out (3 minutes above 10 need 33 calls, the quota allows 30).
# Experiment D part 2 (experiments/d-query-scaling, 2 clients, about 7.6 requests per minute)
# stays under the quota and, at target 4, scales query-api from 1 to 2 tasks and back
# (experiments/README.md, step 1e). Normal-use effect: more than 4 queries per minute to query-api
# for 3 minutes adds a second task (service_autoscaling_max_tasks 2, so never more than 2), and it
# is removed after about 15 quiet minutes (alarm shape UNVERIFIED). The variable is shared, so graph-api gets the same
# target once cycle 2 sets its count to 1.
service_autoscaling_request_target = 4

# The runs the services serve: bounded pipeline run p15-10k-07 (reports/deployments/
# pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json; Phase 15 work order
# 88, cycle 2). The graph run is that run's Spark run and the ER run its entity-resolution run.
# The graph run has its RunLedger manifest (RecordRunManifest CREATED, contentHash
# sha256:e63c89bb38796cd9e9556a113bf2eaa97a005b94058af4d51f9a96b3a52ae0fe), 58,077 metric and
# 2,400 ranking items (MetricsLoad) and 84,061 name-index items (NameIndexLoad), and its graph is
# the one in Neptune generation 2 (scholarchain-course-graph-g2: 195,491 nodes and 491,875
# relationships, NeptuneLoad exit 0). 10,250 Voyage voyage-4-lite vectors in the -v2 indexes are
# current for its selection. Counts are from that run's run-report.md and agent-report-109.
# Before work order 88 the services served p14-sample-08 (graph run run-ca9c3d30..., ER run
# run-19fac4e6...). These two values reach the service task definitions and the
# runtime_environment output (both from locals.tf runtime_environment; outputs.tf:20-22), which
# experiment D's precondition reads from the deployment's outputs.json. The pipeline task
# definitions get a fixed sentinel instead (pipeline_environment).
services_graph_run_id = "run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576"
services_er_run_id    = "run-5ca9b969db36930b85310ead4aa0a545ed789e46e3357370bda83b2e36e59b6d"

# The client addresses allowed to reach the ALB on 443 are NOT set here: export
# TF_VAR_ingress_allowed_cidrs (an HCL list such as '["<address>/32"]') before scripts/plan.sh and
# scripts/deploy.sh. plan.sh refuses this file if it assigns ingress_allowed_cidrs, and refuses an
# unset or empty value while enable_ingress is true (variables.tf, scripts/lib/ingress.sh).

# API hostname (dns.tf). The domain and its public hosted zone were registered by the human
# through Route 53 Domains and stay outside Terraform (read with a data source, never created,
# imported or deleted). The ACM certificate and its DNS validation record were created in deploy 1,
# so the certificate is already ISSUED when deploy 2 turns enable_ingress on.
api_hosted_zone_name = "scholarchaindcast24.click"
api_domain_name      = "api.scholarchaindcast24.click"

# Course inputs (Phase 15 work orders 13 and 17; decisions 07 and 08; infra/terraform/README.md
# "Course inputs"). DEPLOY 1 (10K baseline) is selected: the deployed file
# infra/config/scholarchain-config-course.yaml is a byte-identical copy of
# infra/config/inputs/scholarchain-config-course-10k.yaml. The OpenAlex and Crossref snapshot
# dates of both dblp-subset-v2 input files are filled in (2026-11-23, the retrieval date recorded
# in the return set datasets/subsets/subset-v2/). Deploy 2 (50K burst): copy the 50k file byte for
# byte over the deployed file and set "50k"; since work order 22 its 12 GiB ER heap also needs a
# larger primary node (emr_primary_instance_type, a separate plan and cost approval), because an
# m5.xlarge primary allows at most 6 GiB. The samples input stays the default of
# scripts/run-bounded-pipeline.sh --local. config.tf refuses a plan whose deployed file is not the
# named input's file or holds a snapshot that is not a date.
pipeline_input = "10k"

# Embedding provider and selection targets (Phase 15 decision-14, work orders 43 and 45). One
# provider is active per deployment and both stay configured (infra/terraform/README.md "Embedding
# provider"). The three lines embedding_provider, embedding_selection_target and
# embedding_max_units below, and the five s3Vectors.indexes names of the deployed configuration and
# of the three input files (infra/config), are ONE switch with exactly two states:
#
#   state    embedding_provider  target  max_units  index names  model
#   bedrock  "bedrock"           9250    20000      <base>-v1    Titan Text Embeddings V2 (Bedrock)
#   voyage   "voyage"            10250   10500      <base>-v2    voyage-4-lite (Voyage API)
#
# bedrock: decision-08's target 9,250, within the toggle guards' Bedrock capacity (three 3300 s
#   embed-work sessions at 60 Titan calls per minute: at most 9,900), and --max-units 20,000, the
#   variables.tf default every run before decision-14 used (the unit cap is the minimum with
#   embeddingQueue.maxEnqueuePerRun, also 20,000).
# voyage: decision-14's at least 10,000 real vectors per run: target 10,250 and hard bound
#   --max-units 10,500 (real units only, never padded; 78,785 eligible units at 10K,
#   agent-report-70). The capacity guard refuses this target under bedrock. Needs enable_nat
#   (toggle guards) and a value in the Voyage API-key secret. Instructor approval of the endpoint is
#   recorded on the human's word (decision-14 item 1).
# config.tf terraform_data.embedding_provider_binding refuses a plan whose index names are not the
# selected provider's set; scripts/tests/test-terraform-embedding-provider.sh plans both states.
#
# ORDER (README "Embedding provider", work orders 45 and 46): ECS cannot start query-api,
# query-worker or embed-work while the Voyage API-key secret has no value, and Terraform creates
# that secret empty. So the apply that creates the secret and the -v2 indexes (Deploy A) is the
# bedrock state and injects nothing; the services keep serving the Titan -v1 vectors. The human then
# writes the key, and only then is the voyage state planned and applied (Deploy B). Human gates
# before the first Voyage run: the Voyage organisation is opted out of training (decision-14 item
# 5), and the 1,934 Titan messages still queued from run p15-10k-04 are decided (a Voyage worker
# dead-letters them as MODEL_MISMATCH; agent-report-71).
#
# The candidate cap stays the variables.tf default (400000). The embedding timeouts are the
# variables.tf defaults since work order 43 (embed_enqueue_timeout_seconds 1200,
# embed_work_max_duration_seconds 3300, three sessions). Since work order 54 the course file sets
# neptune_load_max_wait_seconds 3600 and pipeline_timeout_minutes 750 (below, before
# cleanup_mode); worst case 739 minutes with Neptune (709 with the variables.tf defaults).
# --max-export-records follows pipeline_input (embedding_max_export_records_by_input below).
embedding_selection_policy = "embedding-selection-v1"
embedding_provider         = "voyage"
embedding_selection_target = 10250
embedding_max_units        = 10500

# --max-export-records of embed-enqueue per input (Phase 15 work order 33, after run p15-10k-03
# failed at EmbedEnqueue: the 10K Spark export declares 1,065,082 records, above the 1,000,000 of
# storageRuntime.load.maxRecords; agent-report-65). 10k: 1,500,000 (about 40% above the observed
# 1,065,082). From agent-report-24's probe (about 2.1 KB per row at its peak with synthetic rows,
# and its 1.3-1.5x factor for real rows), 1,065,082 rows need about 2.2 GB of heap (2.9-3.3 GB
# with real rows) and 1,500,000 rows about 3.1 GB (4.1-4.7 GB with real rows). The heap is 6 GiB
# (75% of the 8192 MiB embed-enqueue task below). An export above the bound is refused cleanly
# (exit 4, nothing written). 50k: unchanged at the variables.tf default 2,500,000. samples: flag
# omitted.
embedding_max_export_records_by_input = {
  samples = 0
  "10k"   = 1500000
  "50k"   = 2500000
}

# FLAGGED SCALE CHANGE for the human at plan review (agent-reports 21 and 24): storage-loader and
# embed-enqueue at 8192 MiB (was 4096), cpu unchanged at 1024. storage-loader needs it for the 10K
# Neptune load (the planner's synthetic 10K load peaked at 1.7 GB of a 3 GB heap; real rows are
# larger); embed-enqueue needs it for the 50K export (about 3.5-4 GB with real rows). One setting
# for both runs keeps task size out of the per-input differences (which are the globs, the export
# limit and the ER heap; infra/terraform/README.md "Course inputs"). The extra 4 GB
# costs USD 0.0178 per task-hour (Fargate GB-hour USD 0.004446). storage-loader runs four tasks per
# run (record-run-manifest, metrics-load, name-index-load, neptune-load) and embed-enqueue one: at
# expected task times (about 20 minutes in all) under USD 0.01 per run, at every stage bound
# about USD 0.053 per run: storage-loader 600 + 2100 + 2100 + 4800 = 9600 s (the NeptuneLoad state
# bound is 4800 s with neptune_load_max_wait_seconds 3600 below, work order 54) plus embed-enqueue
# 1200 s = 10800 s at USD 0.0178/h (4 GB x USD 0.004446/GB-h).
pipeline_task_size = {
  storage-loader = { cpu = 1024, memory = 8192 }
  embed-enqueue  = { cpu = 1024, memory = 8192 }
  embed-work     = { cpu = 1024, memory = 2048 }
}

# Neptune bulk-load wait (Phase 15 work order 54, after agent-reports 85 and 86). The 10K Neptune
# planner input declares 1,200,213 records (run p15-10k-05, refused at the old maxRecords before
# any load). The bulk-load throughput of the db.t4g.medium writer at loadParallelism MEDIUM was
# never measured, and the variables.tf default wait of 1800 s would fail a slow load with exit 7
# at the very end of a run of about two hours. 3600 s (module default unchanged); neptune-load's
# task bound becomes 3600 + 900 = 4500 s and the NeptuneLoad state timeout 4800 s. A longer wait
# costs nothing unless the load actually takes that long (the writer is billed either way).
neptune_load_max_wait_seconds = 3600

# The execution backstop must cover the stage-bound sum (toggle guard in locals.tf): 42540 s
# (709 minutes) with Neptune at the 1800 s wait, plus 1800 s, is 44340 s = 739 minutes. 750
# keeps the earlier 11-minute margin. The variable's validation bound was raised from 720 to 750
# for this (variables.tf; a reviewed decision, work order 54). scripts/run-bounded-pipeline.sh
# waits 770 minutes by default, above it.
pipeline_timeout_minutes = 750

# Graph reset, PLAN A of two (Phase 15 work order 74, 2026-11-26; infra/terraform/README.md
# "Replacing the graph: human procedure", step 1). Diagnostics run p15-10k-06-diag-01
# (agent-report-101) found the root cause of the failed 10K load: OUT_OF_MEMORY_ERROR on the
# db.t4g.medium writer while loading nodes/AuthorMention-00000.csv (parsingErrors 0). The human
# decision is a larger writer class, created by plan B's cluster replacement. This line only lifts
# the deletion protection of the Neptune cluster, in place and without an outage, so that plan B
# can delete the generation-1 cluster (with its final snapshot). Expected plan: the cluster
# updated in place (deletion_protection true -> false) plus the routine changes of a new commit;
# stateful deletions or replacements: 0. The instance class is deliberately NOT changed here: a
# class change of the generation-1 instance would resize (outage) an instance that plan B deletes.
# loadParallelism stays MEDIUM (infra/config/scholarchain-config-course.yaml): on a 2-vCPU writer
# MEDIUM is already one loader thread (vCPUs / 2), so lowering it does not reduce memory per thread.
# Keep the window until plan B short: the cluster is unprotected.
#
# PLAN B (README step 2; not set yet): replace this block with exactly these three lines, so the
# new cluster is created protected, on the larger class, with a new identifier and a free lock:

neptune_cluster_generation  = 2
neptune_instance_class      = "db.r8g.large"
neptune_deletion_protection = true


cleanup_mode = false
