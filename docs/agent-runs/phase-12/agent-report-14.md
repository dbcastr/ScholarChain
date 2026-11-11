# Phase 12, agent report 14: infra-engineer (repair 11 step 11a: F1, F4, F5, ExitCode check, F6)

Archived verbatim by the orchestrator.

```text
I fixed F1, F4, F5, F6 and added the exit-code check on every ECS task, all in infra/** and scripts/**. All gates pass, `pipeline_timeout_minutes` did not need to change, and both plans are below. I ran no apply, no gated script and no sbt, and committed nothing.

STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 12 (reopened), repair 11, step 11a: F1 (reorder plus opt-in), F4, F5, defensive ExitCode check, F6.

FILES CREATED: none in the repository. Scratch only, under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/ (console copy, logic-test.sh).

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/infra/terraform/workflow.tf
  - New order: ValidateRunInput -> EMR stages -> MetricsLoad -> NameIndexLoad -> EmbedEnqueue -> EmbedWork loop -> [NeptuneLoadOptedIn -> NeptuneLoad] -> PipelineSucceeded.
  - Each ECS state now stores its result at `$.lastTask` and is followed by a `<state>Exit` check.
  - New Fail states: TaskExitCodeMissing and RunInputInvalid. The existing States.TaskFailed Catch path is unchanged.
- /home/daniel/Projects/ScholarChain/infra/terraform/locals.tf: two new plan-time guards (F4, F5).
- /home/daniel/Projects/ScholarChain/infra/terraform/variables.tf: `embed_work_retry_wait_seconds` default 600 -> 1200; two descriptions updated.
- /home/daniel/Projects/ScholarChain/infra/terraform/iam.tf: pipeline_operator gets two statements, only when `enable_neptune` is true (listed under IAM changes).
- /home/daniel/Projects/ScholarChain/scripts/run-bounded-pipeline.sh: the `neptune_load` field, the Neptune lock check, the C..P gate, the `neptuneLoad` execution input, run manifest v4.
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md: new stage diagram and exit-code rule; new section "Neptune: one graph run per cluster (opt-in, last)" (one graph run per cluster, CONFLICT behaviour, the opt-in field, human-only reset, the race between check and load); `neptune_load` added to the record format; the C..P rule; new wait and worst-case numbers.

F1: HOW IT WORKS
- Approval record field: `neptune_load: true|false`. It is required, and anything other than exactly `true` or `false` is refused (exit 21).
- The script refuses `true` when the deployment has `enable_neptune = false`. It sends the value as `"neptuneLoad": <bool>` in the execution input.
- ValidateRunInput refuses a missing or non-boolean value, or `true` while Neptune is off, before any EMR spend.
- NeptuneLoad runs only when `enable_neptune` and `neptuneLoad` are both true. A failed NeptuneLoad (including CONFLICT, exit 8) still fails the run as LoadStageFailed, but only after metrics, the name index and embeddings have finished.
- How the lock key is derived, from modules/storage (read only), so no BLOCKED-ON was needed:
  - clusterKey is the first DNS label of `neptune.endpoint`, trimmed and lower-cased, and must match `[a-z0-9][a-z0-9-]{0,62}` (LoaderCommands.scala:152-157).
  - The config maps that endpoint to `SCHOLARCHAIN_NEPTUNE_ENDPOINT`.
  - The table keys are `artifactName` and `version` (TableDesigns.scala:254-257). The holder is in attribute `runId` (Repositories.scala:850-859).
  - The lock item is (`neptune-graph/<clusterKey>`, `CURRENT`) (NeptuneBulkLoad.scala:237-259).
- The check itself, run before the execution starts:
  - Endpoint: outputs `runtime_environment.SCHOLARCHAIN_NEPTUNE_ENDPOINT`, which must equal `neptune_endpoints.writer`.
  - Table: `runtime_environment.SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE`, which must equal `dynamodb_tables["artifact-registry"]`.
  - One `dynamodb get-item --consistent-read`, retried because it is idempotent.
  - Any Item in the response refuses the run (exit 21) and names the holder. A failed read refuses with exit 40.

F4: Default retry wait is now 1200 s, and a new guard requires `embed_work_retry_wait_seconds >= embedding_queue_visibility_seconds`. Worst case with the new default and order: 545 min with course defaults, 595 min with Neptune (terraform console: 32700 s and 35700 s). The timeout of 600 min (36000 s) still covers both.

F5: CROSS-FLAG RULES REVIEWED
1. neptune-load: `--poll-interval-seconds <= --max-wait-seconds` (LoaderCommands.scala:146-148). This was the missing one; a guard is added.
2. name-index-load: `--graph-run-id` and `--graph-run-dir` must come together (:438-442). Both are always in the fixed command array and CheckStageRecords requires both, so no guard is needed.
3. metrics-load, embed-enqueue, embed-work: their parsers have no cross-flag rules. Where a flag meets a config value (max-units, max-messages, max-duration), the smaller wins and nothing fails. NameIndexBounds.of checks ranges only. Every per-flag range sits inside the Terraform validations.
4. The parser rules (unknown flag, flag given twice, missing value) cannot fail, because the command arrays are fixed.
5. The in-container `timeout` bounds are derived in Terraform from the CLI bounds, so they always agree.

EXIT-CODE CHECK
- Every `<state>Exit` check: exit 0 goes to the next stage; any other numeric code goes to LoadStageFailed; no numeric code goes to TaskExitCodeMissing. For EmbedWork, 9 goes to the rerun loop.
- Each rule is guarded with IsPresent and IsNumeric before the comparison. Containers[0] is safe because each pipeline task definition has exactly one, essential, container.
- Sources:
  - https://docs.aws.amazon.com/step-functions/latest/dg/connect-ecs.html (the .sync pattern)
  - https://docs.aws.amazon.com/step-functions/latest/apireference/API_TaskSucceededEventDetails.html (the output is "the full JSON response from a resource")
  - https://docs.aws.amazon.com/AmazonECS/latest/APIReference/API_Container.html (`exitCode`, Integer)
  - https://docs.aws.amazon.com/step-functions/latest/dg/state-choice.html (the And-with-IsPresent pattern)
- No AWS page states the key casing of the .sync output, so both `Containers[0].ExitCode` and `containers[0].exitCode` are accepted. This is UNVERIFIED and is a Phase 14 check.

F6
- The script refuses when `git diff --name-only --no-renames -z C P --` lists any path outside `reports/**` and `docs/agent-runs/**`, and prints each refused path. C is outputs `image_tag`, P is the record's `git_sha`.
- `--no-renames` makes a file moved from the code into reports/ count by its old path too.
- C must exist locally (exit 11); a failed diff is exit 21.
- The run manifest records the C..P paths as `deployedCommitDiff`.

COMMANDS RUN:
- Read-only reads of the review and repair reports, the storage, rag and core sources, and the scripts.
- AWS docs searches and reads: aws-docs and aws-mcp search_documentation/read_documentation (no AWS API call).
- terraform fmt, init -backend=false -lockfile=readonly, and validate on the root and bootstrap modules.
- checkov.
- bash -n and shellcheck.
- terraform console -plan on a scratch copy with a local backend, read-only profile, both toggle values, plus one negative-guard run.
- A synthetic logic test of the new script code (bash, a throwaway git repository in /tmp, no AWS).
- scripts/plan.sh for both variants, twice. The final runs are below; the first runs were made before a comment-only edit.

TEST RESULTS:
- sbt not run (no Scala changed).
- logic-test.sh: 16 of 16 ok. Covered: cluster key from the endpoint (normal, upper case and spaces, empty, leading dash, URL scheme), the C..P rule (evidence only, a rename out of the code refused, empty diff, missing commit), the lock response (empty, `{}`, held, held with empty item, invalid JSON), and `neptuneLoad` typed as a boolean.
- Negative guard check: the plan fails with "embed_work_retry_wait_seconds must be at least ..." and "neptune_load_poll_interval_seconds must not exceed ...".

VALIDATION RESULTS (exact output):
- terraform fmt -recursive -check, root: exit=0 (re-run after the last edit)
- terraform validate, root: "Success! The configuration is valid." (re-run after the last edit)
- terraform fmt -recursive -check, bootstrap: exit=0
- terraform validate, bootstrap: "Success! The configuration is valid."
- checkov 3.4.3: "Passed checks: 799, Failed checks: 0, Skipped checks: 29" (unchanged; run before the final comment-only edit)
- bash -n: "bash -n: all 10 files OK"
- shellcheck -x -P SCRIPTDIR -S style scripts/*.sh scripts/lib/*.sh infra/emr/bootstrap/*.sh infra/emr/steps/*.sh (repository root, own call): exit=0, no findings
- terraform console, enable_neptune = true: StartAt ValidateRunInput, 34 states.
  - EmbedWorkExit: NeptuneLoadOptedIn / EmbedWorkSessionsLeft / LoadStageFailed / default TaskExitCodeMissing.
  - NeptuneLoadOptedIn: NeptuneLoad / PipelineSucceeded / default RunInputInvalid.
  - NeptuneLoadExit: PipelineSucceeded / LoadStageFailed / TaskExitCodeMissing.
  - Retry wait 1200; worst case 35700 s against a 36000 s timeout.
  - pipeline_operator includes ReadNeptuneGraphLock and DecryptGraphLockReadThroughDynamoDB.
- terraform console, enable_neptune = false: 31 states.
  - EmbedWorkExit 0 goes to PipelineSucceeded; NeptuneLoad and NeptuneLoadOptedIn are absent.
  - ValidateRunInput requires `BooleanEquals false`; worst case 32700 s.
  - No lock statements in pipeline_operator.

PLAN SUMMARY (scripts/plan.sh, local backend, read-only profile, us-east-1; review plans from a dirty tree with the placeholder address):
| Variant | Add/Change/Destroy/Replace | Stateful repl. | IAM resources | High-cost | sha256 |
|---|---|---|---|---|---|
| defaults (20261111T050655Z-defaults) | 270/0/0/0 (unchanged) | 0 | 32 | 0 | 62cbee54f4a809994cda9032759676ef556dc42bbe2b0647096c001c6dd135cd |
| all toggles (20261111T050721Z-all-toggles) | 329/0/0/0 (unchanged) | 0 | 32 | 21 (same list) | bd6938cb0b058ecd74693642c58f86652747856ba35a683c36414b5460f74655 |
- The secret scan passed and the notification address is redacted. No new resources and no new standing cost.
- IAM changes (policy contents only, all-toggles variant), both on aws_iam_role_policy.pipeline_operator:
  - ReadNeptuneGraphLock: `dynamodb:GetItem` on the artifact-registry table ARN, condition `ForAllValues:StringEquals dynamodb:LeadingKeys = neptune-graph/scholarchain-course-graph`.
  - DecryptGraphLockReadThroughDynamoDB: `kms:Decrypt` on the data key, condition `kms:ViaService = dynamodb.us-east-1.amazonaws.com`.
  - The defaults variant has no IAM change.

REQUIRED ENVIRONMENT VARIABLES (names only): SCHOLARCHAIN_AWS_READONLY_PROFILE (plans), TF_VAR_budget_notification_email (real plans), AWS_PROFILE (deployment principal for runs).

HUMAN APPROVAL POINTS:
- Sign the two review plan checksums above.
- Approve the bound change `embed_work_retry_wait_seconds` 600 -> 1200 s. `pipeline_timeout_minutes` stays 600.
- Approve the security change: the two conditional pipeline_operator statements.
- Approve the new run procedure:
  - every pipeline record needs `neptune_load`;
  - at most one Neptune run per cluster;
  - replacing the graph is a human-approved, human-executed reset (data destruction);
  - a run is refused when P differs from the deployed C outside reports/** and docs/agent-runs/**, so any code change needs a redeploy first.
- New failure names: ScholarChain.TaskExitCodeMissing and ScholarChain.RunInputInvalid. The run manifest schema moves to bounded-pipeline-run-v4.

PHASE 14 FIRST-RUN CHECKS:
- The key casing in the ECS .sync success output. If it is neither of the two accepted forms, every ECS stage fails as TaskExitCodeMissing after the EMR spend; check the first run's history for `$.lastTask`.
- Whether a non-zero exit raises States.TaskFailed or shows up as success. Both paths are handled now.
- Whether `kms:Decrypt` through DynamoDB alone is enough for the lock GetItem on the CMK-encrypted table. If not, the read fails, the script exits 40 and nothing starts.
- The CLI's get-item output when no item exists (an empty output and `{}` are both handled).
- Carried over: the Cause key casing, and EMRFS `_$folder$` marker objects.

ASSUMPTIONS:
- The deployed commit C equals outputs `image_tag`; deploy.sh gate 2 requires image tag = git_sha.
- Neptune's writer endpoint starts with the cluster identifier (lower case), as storage assumes.

RISKS:
- The worst-case sum does not count the RunTask start-failure retry waits (`AmazonECS.Unknown`, up to 60 + 120 s per ECS state, 7 states with Neptune). In that unlikely case the total could reach about 616 min, so the overall timeout could fire before a stage's own bound. If you want this covered, raise `pipeline_timeout_minutes` to 620 and the script's `--max-wait-minutes` default to 640; I did not change either.
- The lock check and NeptuneLoad are minutes apart. Another run could take the lock in between; NeptuneLoad would then fail with CONFLICT after the other stages. Documented: run one pipeline at a time.
- F2 (rag-engineer) and F3 (storage-engineer) are outside my scope. Review-report-03 M1 and N1-N5 stay deferred.

MANUAL ACTION REQUIRED: Add `neptune_load:` to every new pipeline approval record. Keep commit C fetched in the local repository used for runs.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code review of the infrastructure diff (step 11d) and human sign-off of the plan; no apply.
```
