# Phase 12, agent report 16: infra-engineer (repair 12: timeout 620, N1 documentation)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 12 (reopened), repair 12. Two human decisions from 2026-11-10: (1) raise the pipeline timeout to 620 minutes and the script's wait to 640, and include the RunTask start-retry waits in the worst-case guard; (2) document N1 (a NeptuneLoad that fails after the lock cannot be resumed).

Both decisions are done, and every gate passes. The plans have the same counts as before (270/0/0/0 and 329/0/0/0) and two new checksums, listed under HUMAN APPROVAL POINTS. The exit-7 text "a rerun polls them again" is only in storage code, so I left it alone; it is routed to storage-engineer under RISKS. Nothing was applied, no gated script was run, sbt was not run, and nothing was committed.

FILES CREATED: none in the repository. Scratch copy only: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/r12b (infra/ copied without .terraform, with a local-backend override, used only for terraform console).

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/infra/terraform/variables.tf
  - `pipeline_timeout_minutes` default changed from 600 to 620.
  - Description updated: range 10-720, the guard now includes the start-retry waits, worst case is 563 minutes (defaults) and 616 (Neptune), and the script waits 640 minutes by default.
  - The validation range 10-720 is unchanged, because 620 fits.
- /home/daniel/Projects/ScholarChain/infra/terraform/workflow.tf
  - The worst-case arithmetic lives here, as `local.pipeline_worst_case_seconds`. The locals.tf guard only compares against that value, so this is where the arithmetic had to change.
  - New local `ecs_start_retry_wait_seconds`: derived from `local.ecs_retry[0]` as sum over i < MaxAttempts of IntervalSeconds × BackoffRate^i, which is 60 + 120 = 180 s. If the retry settings change, the guard follows automatically.
  - New local `ecs_launches_worst_case`: 3 + (enable_neptune ? 1 : 0) + embed_work_max_iterations. The 3 are metrics, name-index and enqueue.
  - New term added to the sum: launches × 180 s. The comment is updated.
  - Retries, state timeouts and the state machine definition are unchanged.
- /home/daniel/Projects/ScholarChain/infra/terraform/locals.tf: the guard's error message now mentions the start-retry waits. The condition is unchanged: `pipeline_timeout_minutes * 60 >= local.pipeline_worst_case_seconds`. So the guard now covers the retry waits cleanly.
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md
  - The bounds paragraph (formerly lines 135-139) now says: timeout 620; the guard covers stage bounds plus start-retry waits; 563 minutes with defaults (6 ECS launches) and 616 with Neptune (7); the script waits up to 640 by default. The old sentence about what was left out is removed.
  - New bullet in "Neptune: one graph run per cluster", titled "A failed load is not resumable". It covers exit 5, 6 or 7, or the execution timeout during NeptuneLoad; the cluster stays held by an incomplete graph run; no pipeline resume is possible (new P, new graph run ID, the pre-run check refuses a held lock); recovery is the same human-approved, human-executed reset.
- /home/daniel/Projects/ScholarChain/scripts/run-bounded-pipeline.sh
  - The same N1 bullet is added in the header, under the neptune_load record-field text.
  - `max_wait` default changed from 620 to 640, and its comment now names pipeline_timeout_minutes = 620.

COMMANDS RUN:
- Reads: review-report-06, agent-report-14, review-report-05 (the line about 720), workflow.tf, locals.tf, variables.tf, README.md, run-bounded-pipeline.sh (whole file), plan.sh header, LoaderCommands.scala:195-215 (read only).
- Three Bash calls were refused by guard-dangerous. I did not retry a variant of any of them:
  - Two greps of run-bounded-pipeline.sh, a false match on the D4 rule. I used the Read tool instead.
  - One `rm -rf "$S"` of a scratch directory. I used a new directory instead.
  - The `terraform console -plan` negative check (615 minutes) was refused for `pipeline_timeout_minutes=$m` (a variable glued to text). That check was not run; see TEST RESULTS.
- terraform fmt -recursive -check; terraform init -backend=false -lockfile=readonly; terraform validate (root).
- checkov 3.4.3 on infra/terraform.
- bash -n scripts/run-bounded-pipeline.sh.
- shellcheck from the repository root, in its own call.
- terraform console on the scratch copy (local backend, empty state, no plan) for both variants.
- scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders, with and without --all-toggles.

TEST RESULTS:
- sbt not run (no Scala changed; the work order says no sbt).
- terraform console, defaults: [worst_case, retry_wait, launches, timeout_s] = [33780, 180, 6, 37200]. That is 563 minutes against a 620-minute timeout.
- terraform console, all toggles (Neptune): [36960, 180, 7, 37200]. That is 616 minutes against 620, matching review-report-06's hand calculation (36960 s).
- Not run: the negative guard check (615 minutes with Neptune must be refused). The guard condition is unchanged and the console shows the new local equals 36960. Code review can confirm it.

VALIDATION RESULTS (exact output):
- terraform fmt -recursive -check (root): "fmt exit=0"
- terraform validate (root): "Success! The configuration is valid." with validate exit=0
- checkov 3.4.3: "Passed checks: 799, Failed checks: 0, Skipped checks: 29" (unchanged)
- bash -n scripts/run-bounded-pipeline.sh: "bash -n exit=0"
- shellcheck -x -P SCRIPTDIR -S style scripts/*.sh scripts/lib/*.sh infra/emr/bootstrap/*.sh infra/emr/steps/*.sh (repository root, own call): no output, no findings
- The bootstrap module was not touched and not re-run.

Does 640 fit the script's own bound? Yes. The script checks `--max-wait-minutes` against `^[1-9][0-9]{0,3}$` (1-9999), so 640 fits. The "720" in review-report-05 RISKS is the Terraform maximum for `pipeline_timeout_minutes`, not a script limit. The default 640 is still below that 720 maximum. If someone raises `pipeline_timeout_minutes` above 640, the operator has to pass a larger `--max-wait-minutes`, or the script exits 71 while the execution keeps running under its own timeout. This was already true before (620 vs 720), and I did not add a cross-check.

PLAN SUMMARY (scripts/plan.sh, local backend, read-only profile, us-east-1; review plans from a dirty tree with the placeholder address; both plans were made after the last edit):
| Variant | Add/Change/Destroy/Replace | Stateful repl. | IAM resources | High-cost | sha256 |
|---|---|---|---|---|---|
| defaults (20261111T055954Z-defaults) | 270/0/0/0 (unchanged) | 0 | 32 | 0 | 988da00f1c3ba55f935db2d2ce65c4ffdeb8a91ea92112fc8cb81514b849ef5f |
| all toggles (20261111T060019Z-all-toggles) | 329/0/0/0 (unchanged) | 0 | 32 | 21 (same list) | 7c1486ef0ce69c010559d0b224978ab8f6d6ddb1fad7580d8f8c69b2cc2dac9c |
- Secret scan passed; the notification address is redacted.
- The only change to resources is the state machine's TimeoutSeconds (36000 to 37200). No IAM policy change, no new resources, no new standing cost.
- Plan directories: /home/daniel/Projects/ScholarChain/infra/terraform/.terraform/plans/course/20261111T055954Z-defaults and /home/daniel/Projects/ScholarChain/infra/terraform/.terraform/plans/course/20261111T060019Z-all-toggles

REQUIRED ENVIRONMENT VARIABLES (names only): SCHOLARCHAIN_AWS_READONLY_PROFILE (plans), TF_VAR_budget_notification_email (real plans), AWS_PROFILE (deployment principal for runs).

HUMAN APPROVAL POINTS:
- Sign the new review plan checksums. They replace 62cbee54… and bd6938cb…:
  - defaults: 988da00f1c3ba55f935db2d2ce65c4ffdeb8a91ea92112fc8cb81514b849ef5f
  - all toggles: 7c1486ef0ce69c010559d0b224978ab8f6d6ddb1fad7580d8f8c69b2cc2dac9c
- Approve the bound change: `pipeline_timeout_minutes` from 600 to 620 (at most 20 more minutes of Fargate and Step Functions time; no EMR exposure, because the cluster is terminated before the ECS stages), and the script's `--max-wait-minutes` default from 620 to 640.
- Still pending from repair 11: the two conditional pipeline_operator statements (security change) and the run procedure (neptune_load, one graph run per cluster, the human-only reset, the C..P rule).

ASSUMPTIONS:
- A failed RunTask attempt (AmazonECS.Unknown) takes negligible time apart from the retry wait. The 4-minute gap between 616 and 620 absorbs the API call time of up to 14 failed attempts.
- A state's TimeoutSeconds applies to each attempt. That is how the existing arithmetic already treats the record-read retries.

RISKS:
- For storage-engineer, not edited: modules/storage/src/main/scala/scholarchain/storage/cli/LoaderCommands.scala:209. The exit-7 (NeptuneLoadTimeout) message says "a rerun polls them again". That is wrong for the pipeline: a rerun has a new P, so a new graph run ID, and the pre-run gate refuses the held lock. It needs a text fix and probably a matching test assertion. This text is not in any infra or script file.
- Unchanged from before: `pipeline_timeout_minutes` can be raised to 720, which is above the script's default wait (see the "640" note above).
- Carried over: the Phase 14 first-run checks from agent-report-14 and review-report-06, and review-report-06 RISKS about sc_record_field taking the first token.

MANUAL ACTION REQUIRED: none new. Carried over: add `neptune_load:` to every pipeline approval record, and keep commit C fetched in the local repository used for runs.
BLOCKED-ON OWNER: none. The LoaderCommands.scala:209 text is for the orchestrator to route to storage-engineer; it does not block this repair.
BLOCKED-ON EVIDENCE: none
NEXT GATE: code review of the infrastructure diff and human sign-off of the plan; no apply
```
