# Phase 15 agent report 26: infra-engineer, work order 13 (configuration and Terraform for the 10K and 50K runs)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report, including its handling of the orchestrator's three notes from agent-report-25.

STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-13-infra.md (decisions 07 and 08; agent-reports 18-24), plus the coordinator's three notes from agent-report-25.

All gates pass: `terraform fmt`, `validate`, the tftests, checkov, the local-backend review plan and the full `./scripts/check.sh`. Nothing was applied or committed, and no S3-backend plan was run.

## How a deploy picks an input (item 1)

**Why the design differs from "two files plus a variable".** The services image copies one fixed file, `scholarchain-config-course.yaml`. That name is set in `packaging/services/Dockerfile` and checked by `checkDeployConfig` (both build-engineer's). And `sbt check` loads that file, so it cannot hold an unfilled date. So the deployed file name stays, and is always a byte-identical copy of one input file:
- Input files: `infra/config/inputs/scholarchain-config-course-{samples,10k,50k}.yaml`.
- `pipeline_input` in course.tfvars names which one is deployed; today it is `"samples"`, and the deployed file is the samples file (comment header changed only; values unchanged).
- No build-engineer change is needed.

**What refuses a bad configuration:**
- `terraform_data.config_input_binding` refuses a plan where the deployed file is not byte-identical to the named input file, or where a glob is outside `samples/` or `subset-v2-<input>/`.
- `terraform_data.config_dates` refuses any snapshot that is not YYYY-MM-DD, or `RETRIEVAL-DATE-UNSET` on any non-comment line.
- Core's loader also refuses the placeholder, so `sbt check` fails on a deployed copy that still holds it.

**Later edits:**
1. Fill the two dates (openalex, crossref) in both input files; nothing else changes.
2. Deploy 1: copy the 10k file over `infra/config/scholarchain-config-course.yaml` and set `pipeline_input = "10k"`.
3. Deploy 2: the same with the 50k file and `"50k"`.

The export limit and the ER heap are maps keyed by input, so step 3 needs no other edit.

**Side effect:** `run-bounded-pipeline.sh --local` now reads the samples input file by default, because the local raw zone holds only the samples. I edited this gated script but did not run it.

## Configuration values (item 2)

The 10k and 50k files differ only in the input name. Compared with the samples file, they change only these keys:
- **Globs:** taken from the manifest's `hadoop_globs_recommended` under `course_run_prefix`. `opencitations: []`.
- **Snapshots:** dblp 2026-10-03, orcid 2026-10-22, openalex and crossref `RETRIEVAL-DATE-UNSET`; the opencitations key is gone.
- **Partitions:** 6/3/6/6/6.
- **maxRecords:** 1,000,000.

Unchanged: `maxConnections` stays at 50. Spark `shufflePartitions` and `graphPartitions` stay at 8 on both inputs: under 1M edge rows at 50K is about 100k rows per partition, on at most 3 core or task nodes.

## Terraform and step script (items 3-8)

**Embedding timeouts (item 3).** `embed_work_max_duration_seconds` is now 3600 and `embed_enqueue_timeout_seconds` 900. `pipeline_timeout_minutes` defaults to 720, and the runner's default wait is 740.
- Worst case with Neptune: 43,140 s = 719 min, 1 minute under the 720 cap.
- Without Neptune: 39,960 s = 666 min.
- Both sums are pinned in a tftest.

**900 s for enqueue is an estimate, not a measurement.** agent-report-24 recorded heap, not time. I did not re-run its probe because another sbt JVM (pid 6822, 3.4 GB) was running and only about 5 GB was free. From the recorded probe throughputs, 50K enqueue should take about 5-8 minutes on Fargate and 10K about 1-2 minutes. Check the 10K run's EmbedEnqueue duration before running 50K.

**Selection flags (item 4).** New variables: `embedding_selection_policy` (default `none`, course value `embedding-selection-v1`), `embedding_selection_target` (9250, validated 1..10000) and `embedding_max_candidate_units` (400000).
- With policy `none` the enqueue command is exactly the earlier one.
- The toggle guards check target ≤ `--max-units`, target ≤ `maxEnqueuePerRun`, and candidate cap ≥ target.

**Export limit (item 5).** `embedding_max_export_records_by_input`: unset for samples and 10k, 2,500,000 for 50k.

**ER heap (item 7, notes 1 and 2).**
- `er_jvm_max_heap_gib_by_input`: 10 for samples and 10k, 12 for 50k (option (a)). It is passed as `--jvm-max-heap`, and the stage runs `java -cp <jar> -Xmx<n>g ResolveCli`.
- A toggle guard keeps the heap ≤ the primary node's memory minus 4 GiB, using a recorded instance-memory table; an unrecorded type is refused.
- The ER stage record now carries:
  - `jvmMaxHeap`;
  - `erStderr`: the `memory preflight er-memory-preflight-v1 ... verdict=` and `resources ... readMs resolveMs writeMs` lines, verbatim, each kept only if it matches its exact shape;
  - parsed `memoryPreflight` and `resources`.
- These also appear in a FAILED record, so a preflight refusal shows its verdict. The state machine reads this record, so the lines reach the execution history that derive.py parses.
- Instance type, `emr_stage_timeout_minutes` and EBS size are unchanged. For option (b), the new `emr_primary_instance_type` (empty means `emr_instance_type`) changes the primary node only.

**Spark driver (note 3).** The driver runs in client mode on the primary node. The stage passes no `--driver-memory` and the cluster config sets none, so the driver gets EMR's default. EMR's docs say that default follows the smaller of the primary and core instance types (https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark-configure.html). So a larger primary node alone gives ER more memory but leaves the driver's default unchanged; changing `emr_instance_type` raises both. Whether emr-spark-8.1.0 applies that rule is UNVERIFIED. This is in the infra README.

**dblp splits (item 8).** `hadoop_split_max_bytes` defaults to 33554432 and is passed as `--split-max-bytes`. The stage adds `-D mapreduce.input.fileinputformat.split.maxsize=33554432`, so a 70 MB dblp subset gets 3 mappers and a 250 MB one 8, whatever the S3A block size.
- Effect on JSONL inputs: OpenAlex and Crossref files (at most 64 MB each) get at most 2 splits; line records split safely.
- ORCID is unaffected (its input format sets its own split bound).
- The Hadoop record carries `splitMaxBytes`.

**Task memory (item 6).** See HUMAN APPROVAL POINTS.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/infra/config/inputs/scholarchain-config-course-samples.yaml
- /home/daniel/Projects/ScholarChain/infra/config/inputs/scholarchain-config-course-10k.yaml
- /home/daniel/Projects/ScholarChain/infra/config/inputs/scholarchain-config-course-50k.yaml
- /home/daniel/Projects/ScholarChain/infra/terraform/tests/course_inputs.tftest.hcl
- /home/daniel/Projects/ScholarChain/infra/terraform/tests/course_inputs_unfilled.tftest.hcl
- /home/daniel/Projects/ScholarChain/infra/terraform/tests/course_inputs_filled.tftest.hcl
- /home/daniel/Projects/ScholarChain/scripts/tests/test-config-course-inputs.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-terraform-course-inputs.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/lib/config-inputs.py

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/):
- infra/config/scholarchain-config-course.yaml (header only; byte copy of the samples input)
- infra/config/local-pipeline.env.example (comment)
- infra/terraform/config.tf
- infra/terraform/variables.tf
- infra/terraform/workflow.tf
- infra/terraform/locals.tf
- infra/terraform/outputs.tf (`pipeline_config.input` and `input_file`)
- infra/terraform/emr.tf (standing cluster primary type)
- infra/terraform/environments/course.tfvars
- infra/terraform/README.md
- infra/emr/steps/scholarchain-stage.sh
- scripts/run-bounded-pipeline.sh (default wait 740; `--local` default config)
- scripts/README.md
- scripts/tests/lib/emr-node.sh
- scripts/tests/lib/terraform-copy.sh
- scripts/tests/run-script-tests.sh
- scripts/tests/test-emr-stage-jvm.sh
- scripts/tests/test-emr-stage-script.sh
- scripts/tests/test-script-docs.sh

Not changed: `scripts/lib/experiment.sh`, so the manifest validator did not need a re-run.

COMMANDS RUN:
- `terraform fmt` (check, plus a format of workflow.tf) and `init -backend=false` / `validate` in a private TF_DATA_DIR.
- `checkov -d infra/terraform --framework terraform --quiet --compact --skip-path infra/terraform/bootstrap`.
- `bash -n` and `shellcheck` on the changed scripts.
- The new and changed self-tests individually.
- `scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders`.
- `./scripts/check.sh`.
- One aws-docs search, and the scratch generator `python3 -I gen_inputs.py` in the scratchpad.
- Guard refusals, none retried as a variant; I switched to the Edit or Write tool each time:
  - (1) a grep with `\|`;
  - (2) a grep over docs/agent-runs;
  - (3) a heredoc naming the pipeline script;
  - (4) a `timeout --signal` grep;
  - (5) `$D.init.log` glued to an expansion;
  - (6) two Python and sed edits holding `${...}` text.

TEST RESULTS:
- test-terraform-course-inputs: 21 passed, 0 failed.
  - course_inputs.tftest.hcl: Success! 14 passed, 0 failed.
  - Placeholder refusal, 10k and 50k (course_inputs_unfilled.tftest.hcl): 1 passed each; the plan is refused by exactly `terraform_data.config_dates`.
  - Filled dates, 10k and 50k (course_inputs_filled.tftest.hcl): 1 passed each.
  - Three mutations each make the tests fail.
- test-config-course-inputs: 19 passed, 0 failed.
- test-emr-stage-jvm: 102 passed, 0 failed.
- test-emr-stage-script: 113 passed, 0 failed.
- test-script-docs: 97 passed, 0 failed.

VALIDATION RESULTS:
- fmt: G10 PASS.
- validate: "Success! The configuration is valid." (G11 PASS).
- bash -n: "bash -n: 54 files checked" (G7 PASS).
- shellcheck: "shellcheck: no findings" (G8 PASS).
- checkov: "Passed checks: 770, Failed checks: 0, Skipped checks: 23".
- `./scripts/check.sh`, results in `target/check/20261123T002100Z-5c6081785bc1`, full log at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/check-wo13.log:
```
    G1 PASS 6s agent constitution (validate-agent-files.sh)
    G2 PASS 80s hook regression cases (test-hooks.sh)
    G3 PASS 0s JSON configuration parse
    G4 PASS 0s hook syntax (bash -n)
    G5 PASS 648s sbt check (format, build policy, compile, tests, contract tests, markTestRun)
    G6 PASS 61s dataset validation (offline)
    G7 PASS 0s shell syntax (bash -n) of scripts/, stubs and infra/emr/
    G8 PASS 16s shellcheck -x -P SCRIPTDIR -S style
    G9 PASS 485s script self-tests (stub aws and curl; registry access only for an uncached pinned provider)
    G10 PASS 0s terraform fmt -recursive -check
    G11 PASS 8s terraform init -backend=false and validate
    G12 PASS 0s experiment derivation self-tests (test_derive.py, python3 -I)
==> [check] RESULT PASS all 12 gates passed
```
  - G5 included `checkDeployConfig: OK (infra/config/scholarchain-config-course.yaml sha256=666269ad87caaf5cbbda6709cc8c68ba377c481f80451eaae2ff2911760c61cf ...)` and "markTestRun: all check steps passed".
  - G9: "RESULT PASS 24 test files".
  - No file changed after check.sh started.

PLAN SUMMARY (local backend, empty state, review only):
```
TARGET account 577638354140 Region us-east-1 environment course variant defaults commit 5c6081785bc151f99168a6610afe84b5052b274c (dirty tree)
add=343 change=0 destroy=0 replace=0
stateful resource actions: 44 {"create":44}
stateful deletions or replacements: 0
IAM resource changes: 34 {"create":34}
high-cost creations: 8 (query-api, evidence-api, explain-api, jobs-api, query-worker services; ALB; NAT gateway; Neptune instance)
high-cost capacity increases: 1 (aws_appautoscaling_target.service["query-api"] max_capacity none -> 2)
PLAN CHECKSUM sha256:29b0ee7f855a303f01c072305115060c3f6912ab4dfde1d5fc4d9306bacc4886
PLAN DIRECTORY infra/terraform/.terraform/plans/course/20261123T002019Z-defaults
```
- Spot-checked in the plan: the two new `terraform_data` guards; `config_input_binding` input `pipeline_input = "samples"` with the config sha above; storage-loader and embed-enqueue task definitions at memory "8192".
- IAM: no IAM file changed (the 34 are the existing roles, created against an empty state).
- Against the deployed state (S3 backend, not run), I expect these changes:
  - a new config S3 object key (header change);
  - an updated state machine definition (step args, timeouts, enqueue flags);
  - new storage-loader and embed-enqueue task-definition revisions (8192 MiB);
  - the updated stage-script object;
  - two new `terraform_data` resources.
- No stateful replacement is expected.

REQUIRED ENVIRONMENT VARIABLES (names only): SCHOLARCHAIN_AWS_READONLY_PROFILE (review plan), TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs (deploy plans).

HUMAN APPROVAL POINTS:
1. Flagged scale change: storage-loader and embed-enqueue go from 4096 to 8192 MiB (cpu stays 1024), set once in course.tfvars for both runs.
   - Why: storage-loader for the 10K Neptune load (agent-report-21); embed-enqueue for the 50K export (agent-report-24).
   - Cost: +USD 0.0178 per task-hour; under USD 0.01 per run at expected times, about USD 0.045 at every bound.
   - A single setting is simpler: both deployments then differ only in the input.
2. Timeouts and pipeline cap: embed-work 3600 s per session, enqueue 900 s, `pipeline_timeout_minutes` 720. With Neptune that leaves 1 minute of headroom under the Step Functions maximum. The 900 s enqueue bound is an estimate.
3. ER heap: 10g on 10K and 12g on 50K, both on m5.xlarge. Option (b), via `emr_primary_instance_type` and a larger heap, would be a separate plan and cost approval.
4. The input-selection design described above, which differs from the work order's "two configuration files plus a Terraform variable".
5. Later, with the return set: fill the dates, then for each deploy the copy plus `pipeline_input`, then an S3-backend plan and approval.

ASSUMPTIONS:
- 10K and 50K use the same retrieval dates (the 10K files are a filter of the 50K files); the test enforces equal dates.
- The instance memory table (m5 and r5 types) uses published EC2 values; I did not re-read them with DescribeInstanceTypes.
- `maxDriverRows` (2000) is left as is: spark-engineer's design keeps graph-scale results distributed.

RISKS:
- The 900 s enqueue bound is unmeasured.
- The 1-minute headroom under 720 means any longer bound needs an equal cut elsewhere; the guard enforces this.
- The ER preflight floors are lower bounds (agent-report-22).
- `--local` and the deployed file now differ by design once 10k or 50k is deployed.
- `config-inputs.py` reads `datasets/dataset-manifest.yaml`, which is uncommitted and owned by dataset-engineer; a later manifest change could fail test-config-course-inputs.
- The driver-memory rule for emr-spark-8.1.0 is UNVERIFIED.

MANUAL ACTION REQUIRED: code review of this diff; human sign-off of the approval points; and, after the return set exists, the date fill and an input switch (an infra-engineer follow-up or the human).

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: code review of the infrastructure diff and human sign-off of the plan; no apply
