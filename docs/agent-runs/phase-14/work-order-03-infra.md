# Phase 14 work order 03: infra-engineer (wire record-run-manifest; repair review-report-01 findings)

Routed by the orchestrator on 2026-11-14. Inputs: agent-report-02.md (storage-engineer's interface) and review-report-01.md (findings 1-3, all minor).

```text
Use the infra-engineer agent for Phase 14 work order 03. Author and plan only. Never apply. Make no AWS mutation. This change joins your uncommitted work order 01 diff (approved in docs/agent-runs/phase-14/review-report-01.md) to form commit C1.

Part 1: wire the new storage step into the bounded pipeline (infra/terraform/workflow.tf and related files).
storage-engineer added `record-run-manifest` to StorageLoaderMain (docs/agent-runs/phase-14/agent-report-02.md, section "ITEM 5"). Without it, deploy 2's query-api and query-worker exit at startup (review-report-01, "DEPLOY-2 BLOCKER CLAIM: CONFIRMED").
- Add the states CheckStageRecords -> RecordRunManifest -> RecordRunManifestExit -> MetricsLoad:
  - ECS RunTask .sync on the existing storage-loader task definition, with the same environment;
  - command shape like local.cmd_metrics: '<task_bound>', 'java', '-cp', '<services_image_jar>', 'scholarchain.storage.cli.StorageLoaderMain', 'record-run-manifest', '--graph-run-id', <spark record runId>, '--graph-run-dir', <spark record runDirectory>;
  - no --max-rejects flag (it would exit 2).
- Choose a short, justified wall-clock bound in a new variable (the step makes 3 small S3 GETs and at most 3 DynamoDB calls), with the same `timeout --signal=TERM --kill-after=60` pattern and the same start-failure retry as the other ECS states.
- Use the same exit-code check pattern as the other ECS states: 0 continues. Any other code fails as ScholarChain.LoadStageFailed, and a missing exit code as ScholarChain.TaskExitCodeMissing. Codes: 1 internal, 2 usage, 3 config, 4 manifest refused, 5 store failure, 8 conflict.
- Update the toggle guards and bounds: ecs_launches_worst_case gains one launch, and pipeline_worst_case_seconds gains the new bound plus the start margin. pipeline_timeout_minutes must still cover the sum, both with and without Neptune; adjust the default and the README figures if needed. Make sure scripts/run-bounded-pipeline.sh's --max-wait-minutes default still covers it.
- IAM: storage-engineer expects that the existing loader role already grants every needed action (PipelineTables, ListRunDirectoryGraph, ReadRunDirectories, UseDataKeyThroughServices):
  - s3:GetObject on graph/spark-graph-analytics/run=*/*;
  - s3:ListBucket with that prefix;
  - dynamodb:PutItem with a condition on run-ledger, and GetItem;
  - kms:Decrypt through S3 and DynamoDB.
  Confirm this from iam.tf (cite lines). Change IAM only if something is missing, and keep it least-privilege.
- Update the infra/terraform/README.md stage diagram, stage table, timing and cost text, and every script, self-test or doc that lists the pipeline stages (including the run manifest and stage-record expectations of run-bounded-pipeline.sh, if it enumerates stages).

Part 2: repair the three minor findings from docs/agent-runs/phase-14/review-report-01.md (read the full text there):
1. Add self-tests for deploy.sh gate 5's new branches (the plan-derived base URL, exit 23 when the output is missing, exit 11 when the variable differs) and for cleanup.sh's T6 inventory (tfvars name reading, the JMESPath queries, zone parsing). Tests never execute a gated script, so move that logic into scripts/lib functions and test them with the stub aws. Show each new test failing against a deliberately broken copy of the function in a scratch location.
2. Strengthen the read-only check in scripts/tests/test-script-docs.sh:
   - join continuation lines first;
   - match any `(aws|sc_aws) (route53|route53domains|acm)` call, raw `aws` included;
   - require every operation to match ^(list|get|describe)-.
   Show it failing on a scratch copy of cleanup.sh that contains a write call.
3. Add `length(var.api_domain_name) <= 64` (ACM's limit on the first domain name; cite the ACM API reference through the AWS documentation tools).

Do not touch: modules/** (storage-engineer's new files are under review separately), infra/terraform/backends/course.s3.hcl, or constitutional files. cleanup.sh's argument grammar stays unchanged.

Validation (paste the exact output):
- terraform fmt -check and validate;
- scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders, with and without --all-toggles. Compare the counts with work order 01 (280/0/0/0 and 333/0/0/0) and list every changed resource;
- checkov;
- ./scripts/check.sh, which must pass 11/11.

Return the report contract (docs/agents.md section 10), plus the state-machine diff summary, the timing arithmetic, the IAM confirmation, and the finding-by-finding repair evidence.
```
