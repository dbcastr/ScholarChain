# Phase 15 work order 85: infra-engineer, prepare the 50K deployment (input switch, decision-08 option (b))

Issued by the orchestrator on 2026-11-26 after agent-report-109. The 10K run p15-10k-07 succeeded. The human asked for the 50K run now (experiment B's input).

## Goal
- An uncommitted, reviewed diff that makes `pipeline_input = "50k"` plannable and runnable with `neptune_load: false`.
- Author and validate only. No plan.sh, no apply, no deploy; those follow after review and the human's commit.

## Required changes (infra/terraform/README.md "Course inputs"; course.tfvars:110-121; variables.tf:902-925)
1. `pipeline_input = "50k"`. Make infra/config/scholarchain-config-course.yaml a byte-identical copy of infra/config/inputs/scholarchain-config-course-50k.yaml.
2. **Decision-08 option (b):** set `emr_primary_instance_type` and `er_jvm_max_heap_gib_by_input["50k"]`, sized from the 10K counters.
   - The 10K counters: candidates 842,092, mentions 139,941, liveFloor 3.57 GiB, recommendedXmx 5.35 GiB; resolveMs 226,851 in p15-10k-07.
   - er-memory-preflight-v2 projects recommendedXmx 26.74 GiB at 5x candidates and 45.86 GiB at 10x (agent-report-59).
   - The expected 50K range is 1.5-10M candidates and 550-750k mentions (agent-report-18).
   - Propose the instance type and heap that cover a realistic upper bound with the measured headroom rule (local.er_heap_headroom_gib_by_type). Record the new type's memory and headroom in workflow.tf if it is not recorded yet.
   - State the hourly price, and what happens if the preflight still says INSUFFICIENT (a clean refusal before resolve, not a starved node).
3. `emr_stage_timeout_minutes` and `emr_ebs_size_gb`, from agent-report-22's estimates: ER 12-83 min at 50K; ER disk 8-55 GB against the 64 GiB default. Check that the pipeline_timeout_minutes toggle guard still holds.
4. `--max-export-records` stays 2,500,000 at 50k. Check it against the embed-enqueue heap (8192 MiB task, about 6 GiB heap) using agent-report-24's per-row estimate.

## Questions to answer in the report (read-only, from the code and Terraform)
- **a) Mixed data:** with `neptune_load: false`, Neptune keeps the 10K graph (run-ae9b974a…, lock held). MetricsLoad, NameIndexLoad and EmbedEnqueue write 50K data to DynamoDB and S3 Vectors. What will the services serve afterwards, and is that consistent? Does running D/F later on the 10K data need a switch back to 10k (another plan and deploy)?
- **b) Embedding at 50K:** selection target 10,250 from about 176-328k units. How many new Voyage calls are expected (content-keyed reuse of 10K units), and at what estimated cost and drain time against embed-work's three 3300 s sessions?
- **c) Raw data:** are the subset-v2-50k raw-zone prefixes present? Read-only aws-mcp ListObjectsV2, counts only.
- **d) Neptune scale-back:** can `neptune_instance_class = "db.t4g.medium"` (generation 2, in place, applied in the maintenance window) be in the same plan without affecting the 50K run? Recommend yes or no. Do not include it unless the human asks.
- **e) Cost:** total for the 50K run at list prices (EMR with the larger primary, Fargate, Voyage, DynamoDB), compared with agent-report-18's USD 3.00-6.60. Propose a cost bound.

## Constraints
- Terraform files, infra/config and README only. Run `terraform fmt -check` and `validate`, the scripts/tests that cover config.tf and the toggle guards, and `scripts/check.sh` if the diff touches scripts.
- Never print the client CIDR, the budget address or any secret. No `terraform show -json` listings.
- aws-mcp read-only. Do not commit.
- Return the infra-engineer report contract, with the diff sha256 (`git diff HEAD -- infra scripts | sha256sum`).
