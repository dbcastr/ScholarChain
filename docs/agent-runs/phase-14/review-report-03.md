# Phase 14 review report 03: code-reviewer (work order 03, infra-engineer)

Archived verbatim by the orchestrator on 2026-11-15.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Read-only review of Phase 14 work order 03 (docs/agent-runs/phase-14/work-order-03-infra.md), as the uncommitted infra/** and scripts/** diff against HEAD b8e614c. I also re-checked the work order 01 behaviour I approved in review-report-01.md.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN:
- git diff HEAD on: --stat; workflow.tf; variables.tf, compute.tf, iam.tf, locals.tf; README.md; deploy.sh; cleanup.sh, run-bounded-pipeline.sh, stubs/aws; test-script-docs.sh; scripts/README.md.
- grep on: variable defaults; tfvars overrides; the guard precondition; the jar path and entry point; the record-run-manifest flags in RecordRunManifestCommand.scala (interface check only); sc_aws, sc_die, sc_https_base_url and sc_api_key_ok in common.sh; stale 563/616/620 figures; SC_T_* in check.sh, run-script-tests.sh and the harness; the check.log totals.
- jq on the summary.json of both review plans.
- grep of Terraform's guard figures in the author's scratch guard-probe outputs.
- ls and cat of the author's mutation drivers and outputs, and mtimes of the changed files.
- Read of: the work order; agent-report-02 and agent-report-03; review-report-01; workflow.tf lines 140-780; iam.tf 370-526 and 895-924; compute.tf 160-234; api-hostname.sh; aws-calls.sh; test-api-hostname-lib.sh; run-script-tests.sh; check.sh 60-139; deploy.sh 84-173; cleanup.sh 80-124; run-bounded-pipeline.sh 100-219 and 480-620; two mutant outputs.
- I did not read plan.tfplan or any state file, did not run sbt, and executed no script. Three read-only greps were refused by guard over-blocks: a filename containing "env", grep on run-bounded-pipeline.sh, and the word "env -i" in a pattern. I used Read instead.

TEST RESULTS: not run (the reviewer is read-only). From target/check/20261115T054603Z-b8e614c5eb50/check.log:
- "RESULT PASS all 11 gates passed"
- "test-api-hostname-lib: 52 passed, 0 failed"
- "test-script-docs: 59 passed, 0 failed"
- "RESULT PASS 6 test files"
- The log (23:58 local) is newer than every changed file (last edit 23:43).

VALIDATION RESULTS:
- summary.json: add=280 change=0 destroy=0 replace=0 for defaults, and 333/0/0/0 for all toggles. Both match the report.
- Guard probes: "local.pipeline_worst_case_seconds is 34560" (TF_VAR=575) and "...is 37740" (TF_VAR=628).
- checkov.out: Passed 764, Failed 0, Skipped 23.

VERDICT: APPROVE. There is no critical or major finding. Three minor findings go to infra-engineer.

FINDINGS: severity | file:line | failure input | expected impact | owning agent

1. minor | scripts/tests/test-api-hostname-lib.sh:29, scripts/tests/test-script-docs.sh:34, scripts/check.sh:73-77, scripts/tests/run-script-tests.sh:13-16
   - Failure input: SC_T_API_HOSTNAME_LIB or SC_T_AWS_CALLS_LIB is exported in the shell that runs ./scripts/check.sh, for example left over from a mutation session. Neither check.sh nor run-script-tests.sh unsets them, and the tests source the named file without any notice.
   - Expected impact: G9 tests a file other than the repository library or scanner. check.sh can then report 11/11 PASS while the committed scripts/lib/api-hostname.sh or the read-only scanner is untested or broken. This is a gate that would pass if the behaviour broke.
   - Suggested fix: unset both variables in check.sh next to the existing unset block and in run-script-tests.sh. Or have each test print a loud "OVERRIDE ACTIVE" line, and have run-script-tests.sh refuse when either variable is set.
   - Owner: infra-engineer

2. minor | scripts/tests/lib/aws-calls.sh:23-24
   - Failure input: append `"aws" route53domains delete-domain --domain-name example.org` (or `'sc_aws' route53 change-tags-for-resource ...`) to a copy of cleanup.sh.
   - Why it is missed: `sub(/^.*[^A-Za-z0-9_]/, "", word)` strips everything up to the closing quote, so the word becomes empty and the call is skipped. Neither verb is on the deny list in test-script-docs.sh, so both the read-only check and the positive control still pass.
   - Expected impact: the check backing "cleanup makes no Route 53 or ACM write call" misses a quoted command word. The author's RISKS cover variables and other wrapper names, not a quoted literal.
   - Suggested fix: remove quotes and backslashes from the word before the suffix test, for example `gsub(/["\047\\]/, "", word)`, and add a mutant copy for it.
   - Owner: infra-engineer

3. minor | scripts/lib/api-hostname.sh:21-23
   - Failure input: none at run time. This is a documentation claim. The comment says SC_API_BASE_URL_FROM_PLAN "is the result, read by the caller", but deploy.sh, the only production caller (line 159), never reads it. Only test-api-hostname-lib.sh:50 does. smoke-test.sh takes the base URL from outputs.json (deploy.sh:156).
   - Expected impact: a misleading interface comment. Fix it, or drop the variable and test the success message instead.
   - Owner: infra-engineer

Points the work order asked about, all checked with no defect found:

1. State machine (workflow.tf)
   - CheckStageRecords now goes to RecordRunManifest (626). The loader_states and loader_exit_states loops generate RecordRunManifest and RecordRunManifestExit (369, 379-441). MetricsLoad is still reachable, through RecordRunManifestExit, so Step Functions will not report an unreachable state.
   - The command is States.Array('300', 'java', '-cp', '/opt/scholarchain/app.jar', 'scholarchain.storage.cli.StorageLoaderMain', 'record-run-manifest', '--graph-run-id', $.records.spark.parsed.runId, '--graph-run-dir', $.records.spark.parsed.runDirectory).
     - There is no --max-rejects (321-324).
     - Both JSONPaths exist in the state input: ResultPath $.records.spark plus ResultSelector parsed (466, 478), already checked IsPresent in CheckStageRecords.
     - The flags match RecordRunManifestCommand.scala:27 (graph-run-id, graph-run-dir).
     - The task, environment and network come from the same storage-loader task definition and ecs_run_common.
   - TimeoutSeconds is 300+300; Retry is ecs_retry; Catch is ecs_catch. ResultPath $.lastTask is identical to the other loaders.
   - The exit check uses exit_rules.task: code0 goes to MetricsLoad, any present numeric code goes to LoadStageFailed, and the default is TaskExitCodeMissing. Both key casings are checked, each with IsPresent and IsNumeric.
   - No new intrinsic or path construct is introduced, so I see no ASL error that would only surface at apply.
   - run-bounded-pipeline.sh enumerates only the EMR stage records (hadoop, entity-resolution, spark at 582). record-run-manifest writes no stage record, so no change is needed there.

2. Timing
   - Recomputed from the code with the defaults (no tfvars override):
     - 1800 + 10800 + 1800 = 14400
     - record reads 420
     - record-run-manifest 600
     - metrics-load and name-index-load 4200
     - embed-enqueue 3900
     - embed-work 3 x 2460 = 7380, plus waits 2400
     - start-failure retry waits 7 x 180 = 1260 (ecs_retry: 60 + 120)
     - Total 34560 s = 576 min. With Neptune: +3000 +180 = 37740 s = 629 min.
   - The guard (locals.tf:317) is `pipeline_timeout_minutes*60 >= worst`. 640 covers both cases. --max-wait-minutes 660 exceeds 640, and both are within 10-720.
   - The README figures and the Fargate cost (+USD 0.01 at the bound) agree.

3. IAM: no change is needed, confirmed.
   - The storage-loader task role is aws_iam_role.loader (compute.tf:208).
   - PipelineTables (iam.tf:401-403) includes run-ledger (382).
   - ListRunDirectoryGraph (412-424) is s3:prefix "graph/spark-graph-analytics/run=*".
   - ReadRunDirectories (426-434) covers the 3 manifests.
   - UseDataKeyThroughServices (510-519) has s3 and dynamodb in loader_kms_via (385).
   - RunPipelineTasks (902-910) covers storage-loader.
   - The ListBucket statement from review-report-02's risk is unchanged; see RISKS for its 404/403 caveat.

4. api-hostname.sh refactor
   - Gate 5 is still called at deploy.sh:159, after gates 1-4 and terraform show, and before mkdir of the evidence directory, any push and the apply.
   - Its semantics are the same, plus one stricter case: unreadable plan JSON is now exit 23, where the old [[ $(jq) ]] silently skipped.
   - T6 makes only the three read calls. jq gets the names through --arg. The zone ID is checked against ^[A-Z0-9]{1,32}$ before it is used.
   - sc_tfvar_dns_name: the variable name is validated before it goes into the sed regex. The last value wins across files and within a file, and an explicit "" clears. This matches Terraform's later -var-file precedence.
   - All 52 assertions exist in the test, none is a non-null check, and the stub log assertions are real (the stub logs `aws %q...`).
   - The mutation evidence holds. The drivers and the outputs in the scratchpad exist, and I read two of the outputs: m3 fails 2 assertions and m4 fails 1, as reported.

5. Scanner and the copies of cleanup.sh
   - The copies are written only in sc_t_tmp's mktemp -d directory (mode 700), are removed by the EXIT trap, are created without the execute bit, and are only read by awk.
   - The test is run as `bash scripts/tests/test-script-docs.sh`, a name that matches no gated script, so the guard's D4 binding (which checks command text) is neither triggered nor weakened.
   - Inside the test this is a `cat cleanup.sh > copy`, which the guard refuses inline. It is allowed here only because script contents are residual 3. Leaving that choice to the human (approval point 4) is right. A synthetic file holding only the added call, scanned together with the real cleanup.sh and its libraries, gives the same coverage without copying the script.

6. ACM limit
   - `length(var.api_domain_name) <= 64` is in the validation (variables.tf). The description cites API_RequestCertificate DomainName (64 octets, RFC 5280). That matches my knowledge of the page; I did not re-fetch it.

7. Documentation: apart from finding 3, I found no claim in infra/terraform/README.md, scripts/README.md, the variable descriptions or the script headers that the code does not back.

ASSUMPTIONS:
- My knowledge of the ACM 64-octet text, not re-fetched.
- The per-call worst case of about 120 s behind the 300 s bound comes from the author's reading of Retry.scala (modules/** is out of scope).

RISKS:
- UNVERIFIED: S3 may evaluate the ListBucket permission behind a GetObject on a missing key without an s3:prefix context. If so, the prefix-conditioned ListRunDirectoryGraph statement does not count, and a missing run-manifest.json returns 403 (exit 5) instead of 404 (exit 4).
  - iam.tf:354 and README claim 404.
  - The impact is diagnostic only: both codes end in LoadStageFailed.
  - Confirm on the first cloud run, or with the S3 documentation.
- The mutation runs (mutants at 23:41, scanner-mutants at 23:42) predate the last edits of api-hostname.sh (23:42:47) and test-script-docs.sh (23:43:11). The final suite passes, but the mutant evidence is from a version one or two minutes older.
- agent-report-03 says "All 11 mutants", but its table and the driver have 10 (m1, m2, m3, m4, m4b, m4c, m5, m6, m7, m8). That is a report accuracy issue in docs/agent-runs, not a defect in the code.
- Not changed by work order 03:
  - The timing model counts start-failure retry waits but not the duration of each failed attempt.
  - cleanup.sh:109 reads `region` first-wins from the env tfvars only, while T6 is last-wins across files.

MANUAL ACTION REQUIRED: the human decides the author's approval points 1-4: the timeout 640 and wait 660, the 300 s bound, the library move, and the cleanup.sh copies (synthetic fixtures are an equal-strength alternative). Before deploy 2, services_graph_run_id must name the recorded run.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes the three minor findings to infra-engineer (none blocks the C1 plan or deploy 1), then re-review after repair and human sign-off of the C1 plan.
```
