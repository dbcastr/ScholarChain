# Phase 14 agent report 03: infra-engineer (work order 03)

Archived verbatim by the orchestrator on 2026-11-15.

```text
STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 14 work order 03 (docs/agent-runs/phase-14/work-order-03-infra.md). Part 1 wires storage-loader `record-run-manifest` into the bounded pipeline. Part 2 repairs the three minor findings of review-report-01. I authored and planned only. Nothing was applied and no AWS resource was changed. This joins the uncommitted work order 01 diff to form commit C1.

Summary: the RecordRunManifest stage is wired and the timing guard was raised to cover it. The three findings are repaired. Both review plans keep the work order 01 counts (280/0/0/0 and 333/0/0/0), checkov and `./scripts/check.sh` (11/11) pass, and no IAM change was needed. Three human approvals are needed: the timeout default raised from 620 to 640 minutes, the move of gate 5 and T6 code into a shared library, and the test-time copies of cleanup.sh (details under HUMAN APPROVAL POINTS).

FILES CREATED:
- /home/daniel/Projects/ScholarChain/scripts/lib/api-hostname.sh: sc_api_smoke_inputs (deploy.sh gate 5), sc_tfvar_dns_name and sc_api_dns_inventory (cleanup.sh T6)
- /home/daniel/Projects/ScholarChain/scripts/tests/test-api-hostname-lib.sh: 52 assertions against the stub aws
- /home/daniel/Projects/ScholarChain/scripts/tests/lib/aws-calls.sh: a static scanner for AWS CLI calls, used by the read-only check

FILES MODIFIED (work order 03 changes only; the work order 01 changes in the same files are unchanged):
- /home/daniel/Projects/ScholarChain/infra/terraform/workflow.tf: the new state, its command, the bounds, comments, and the LoadStageFailed cause text
- /home/daniel/Projects/ScholarChain/infra/terraform/variables.tf: new variable record_manifest_task_timeout_seconds (default 300, integer 120-900); pipeline_timeout_minutes default 620 -> 640 with new figures; api_domain_name `length <= 64`; loader_max_rejects description
- /home/daniel/Projects/ScholarChain/infra/terraform/compute.tf: comment only (subcommand list)
- /home/daniel/Projects/ScholarChain/infra/terraform/iam.tf: comment only (interface table rows for record-run-manifest); no policy change
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md: stage diagram, a stage paragraph, stage-table row, timing text and arithmetic, cost row and subtotal
- /home/daniel/Projects/ScholarChain/scripts/run-bounded-pipeline.sh: --max-wait-minutes default 640 -> 660; header text
- /home/daniel/Projects/ScholarChain/scripts/deploy.sh: gate 5 now calls `sc_api_smoke_inputs "$plan_json"` and sources the library
- /home/daniel/Projects/ScholarChain/scripts/cleanup.sh: T6 now calls the library functions; argument grammar unchanged
- /home/daniel/Projects/ScholarChain/scripts/tests/stubs/aws: answers the three T6 read calls from fixture files (STUB_FIXTURES, STUB_FAIL_OP)
- /home/daniel/Projects/ScholarChain/scripts/tests/test-script-docs.sh: the strengthened read-only check, write-call copies of cleanup.sh, wiring checks for gate 5 and T6, pipeline-stage and timing checks
- /home/daniel/Projects/ScholarChain/scripts/README.md: self-test section

COMMANDS RUN:
- Reads: Read and grep over the work order, both reports, workflow.tf, iam.tf, compute.tf, variables.tf, locals.tf, data_lake.tf, dynamodb.tf, the scripts, the course config and Retry.scala.
- AWS docs: search_documentation, then read_documentation on API_RequestCertificate.
- terraform fmt -recursive -check -diff; terraform validate (in infra/terraform).
- bash -n on the new and changed files; the gated scripts one per call (deploy.sh, cleanup.sh, run-bounded-pipeline.sh).
- shellcheck -x -P SCRIPTDIR -S style on scripts/*.sh, scripts/lib/*.sh, scripts/tests/*.sh, scripts/tests/lib/*.sh and the stubs.
- bash scripts/tests/test-api-hostname-lib.sh; bash scripts/tests/test-script-docs.sh; scripts/tests/run-script-tests.sh.
- Mutation drivers (scratch only):
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/mutate-api-hostname.sh
  - /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/mutate-aws-calls.sh
- scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders, with and without --all-toggles.
- Two guard probes, which failed by design: TF_VAR_pipeline_timeout_minutes=575 plan.sh (defaults) and TF_VAR_pipeline_timeout_minutes=628 plan.sh --all-toggles.
- checkov -d infra/terraform --framework terraform --skip-path bootstrap --compact --quiet
- ./scripts/check.sh
- No aws-mcp run_script call and no AWS CLI call.

TEST RESULTS (observed):
- ./scripts/check.sh: `RESULT PASS all 11 gates passed`, check exit=0, CHECK RESULTS target/check/20261115T054603Z-b8e614c5eb50
    G1 PASS 5s agent constitution (validate-agent-files.sh)
    G2 PASS 79s hook regression cases (test-hooks.sh)
    G3 PASS 0s JSON configuration parse
    G4 PASS 0s hook syntax (bash -n)
    G5 PASS 605s sbt check (format, build policy, compile, tests, contract tests, markTestRun)
    G6 PASS 39s dataset validation (offline)
    G7 PASS 0s shell syntax (bash -n) of scripts/, stubs and infra/emr/
    G8 PASS 6s shellcheck -x -P SCRIPTDIR -S style
    G9 PASS 19s script self-tests (stub aws and curl)
    G10 PASS 0s terraform fmt -recursive -check
    G11 PASS 7s terraform init -backend=false and validate
- sbt lines from G5:
    [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
    Passed totals 381, 381, 140, 444 (2 ignored), 292 (3 ignored), 196, 116, 137, 15, 286, 5; Failed 0 everywhere
- Script tests: `test-api-hostname-lib: 52 passed, 0 failed`; `test-script-docs: 59 passed, 0 failed`; `[script-tests] RESULT PASS 6 test files`.

VALIDATION RESULTS:
- fmt: `terraform fmt -recursive -check` rc=0. validate: "Success! The configuration is valid." Both also passed inside check.sh (G10, G11).
- bash -n: OK on every file; G7 checked 29 files.
- shellcheck 0.11.0: 29 files, no findings.
- checkov 3.4.3: "Passed checks: 764, Failed checks: 0, Skipped checks: 23" (the existing inline skips; same as work order 01).

PLAN SUMMARY (review plans: local backend, dirty tree, placeholder email; deploy.sh refuses these by design):
- Defaults: TARGET account 577638354140, Region us-east-1, environment course, commit b8e614c5eb50 (dirty).
  - add=280 change=0 destroy=0 replace=0.
  - stateful 40 creates, 0 deletions or replacements; IAM 32 creates.
  - high-cost: aws_nat_gateway.main[0].
  - PLAN CHECKSUM sha256:4e08466eb27077439f18dc10d187ac23fb1c905ec4ed3e845e3f5e56bf90f60b, in infra/terraform/.terraform/plans/course/20261115T054355Z-defaults.
- All toggles: add=333 change=0 destroy=0 replace=0.
  - stateful 45 creates, 0 deletions; IAM 32 creates.
  - high-cost (21): 6 ECS services, the standing EMR cluster, the ALB, the NAT gateway, the Neptune instance, 11 interface endpoints.
  - PLAN CHECKSUM sha256:88652e49f246abb9a18054c76adb3b5b85fc2a44381ef0edf3bd080943622042, in .../20261115T054415Z-all-toggles.
- Compared with work order 01 (280/0/0/0 and 333/0/0/0): counts identical. plan.txt is byte-identical in both variants (diff of 0 lines), because in an empty-state plan the state machine `definition` shows as "(known after apply)".
- Changed resource, by configuration: only aws_sfn_state_machine.pipeline (its definition JSON). There is no new resource, no IAM policy change, no stateful replacement and no new high-cost resource.
- The two guard probes show Terraform's own worst-case figures:
  - defaults: "local.pipeline_worst_case_seconds is 34560 ... (576 minutes with these variables)";
  - all toggles: "local.pipeline_worst_case_seconds is 37740 ... (629 minutes with these variables)".
  - Their failed plan directories (20261115T054506Z-defaults, 20261115T054523Z-all-toggles) are local and Git-ignored.

STATE-MACHINE DIFF SUMMARY (workflow.tf):
- CheckStageRecords: the success branch's Next changes from "MetricsLoad" to "RecordRunManifest"; Default stays StageRecordsInvalid.
- New state RecordRunManifest, generated by the existing loader_states loop:
  - Task arn:aws:states:::ecs:runTask.sync on aws_ecs_task_definition.pipeline["storage-loader"];
  - the same ecs_run_common (Fargate, private app subnets, loader-tasks security group, no public IP) and the same task environment;
  - TimeoutSeconds = 300 + 300 = 600; Retry = ecs_retry (AmazonECS.Unknown, 60 s x2, backoff 2); Catch = States.ALL -> LoadStageFailed; ResultPath $.lastTask; Next "RecordRunManifestExit".
- Command: States.Array('300', 'java', '-cp', '/opt/scholarchain/app.jar', 'scholarchain.storage.cli.StorageLoaderMain', 'record-run-manifest', '--graph-run-id', $.records.spark.parsed.runId, '--graph-run-dir', $.records.spark.parsed.runDirectory). There is no --max-rejects. The entry point stays `timeout --signal=TERM --kill-after=60`.
- New state RecordRunManifestExit, generated by the loader_exit_states loop:
  - exit 0 -> MetricsLoad;
  - any other numeric code -> LoadStageFailed (1, 2, 3, 4, 5, 8);
  - no numeric code -> TaskExitCodeMissing;
  - both key casings (Containers[0].ExitCode, containers[0].exitCode) are checked with IsPresent and IsNumeric.
- LoadStageFailed: its Cause adds the meaning of record-run-manifest exits 4 and 8.

TIMING ARITHMETIC (course defaults; Terraform confirmed both totals):
- Choice of bound: 300 s (variable record_manifest_task_timeout_seconds).
  - A normal run is seconds: JVM start plus at most 3 GETs (each capped at 4 MiB) and 3 DynamoDB calls.
  - With the course config (storageRuntime.retry.maxElapsedMs 60000 plus a last attempt of http.apiCallTimeoutMs 60000), one call can take about 120 s at worst. 300 s covers two such exhausted calls.
  - A longer stall means a sustained outage. The stage then ends with exit 124 (LoadStageFailed), and a rerun is safe (put-if-absent; an identical replay exits 0).
  - A bound of 780 s or more would let all 6 calls exhaust their retries, so a store failure would show as exit 5 instead of 124. This trade-off is documented in the variable description.
- Defaults (no Neptune):
  - cluster creation 1800 + EMR steps 3 x 3600 + termination 1800 = 14400
  - stage-record reads 2 x (3 x 60 + 30) = 420
  - record-run-manifest 300 + 300 = 600 (new)
  - metrics-load and name-index-load 2 x 2100 = 4200
  - embed-enqueue 3900
  - embed-work 3 x 2460 = 7380, plus waits 2 x 1200 = 2400
  - retry waits 7 launches x 180 = 1260 (previously 6)
  - total 34560 s = 576 min (previously 563)
- With Neptune: add 3000 for neptune-load and 180 for the eighth launch: 37740 s = 629 min (previously 616).
- The old default of 620 no longer covers 629, so pipeline_timeout_minutes is now 640, and run-bounded-pipeline.sh --max-wait-minutes defaults to 660. Both are still within the 10-720 validation.
- Cost: record-run-manifest at 1 vCPU / 4 GB is about USD 0.001 typical and USD 0.01 at its bound. The Fargate subtotal at every bound becomes USD 0.24 (0.29 with Neptune).

IAM CONFIRMATION (current iam.tf line numbers): no change was needed.
- The task role of the storage-loader task definition is aws_iam_role.loader: compute.tf:208 `task_role_arn = aws_iam_role.loader.arn`. The policy is attached at iam.tf:524.
- PipelineTables (iam.tf:401-403): dynamodb:GetItem, PutItem and Query on local.table_arns for loader_tables, which includes "run-ledger" (iam.tf:382).
  - The `attribute_not_exists(runId)` condition is set in the request by ImmutableWrites; IAM does not condition PutItem. That is the existing behaviour, shared with the other run-ledger writers.
  - record-run-manifest uses no Query and no GSI.
- ListRunDirectoryGraph (iam.tf:413-423, the dynamic statement over loader_list_spec, graph = local.graph_run_prefix at iam.tf:387): s3:ListBucket on the graph bucket with StringLike s3:prefix "graph/spark-graph-analytics/run=*" (iam.tf:378, 416, 420-421).
- ReadRunDirectories (iam.tf:427-430): s3:GetObject on "<graph bucket>/graph/spark-graph-analytics/run=*/*". This covers run-manifest.json, load-exports/_manifest.json and graph-analytics-manifest.json.
- UseDataKeyThroughServices (iam.tf:511-517): kms:Decrypt, GenerateDataKey and DescribeKey on aws_kms_key.data, with kms:ViaService in loader_kms_via, which includes s3 and dynamodb (iam.tf:385). The graph bucket is SSE-KMS with that key (data_lake.tf:54-55) and so are the tables (dynamodb.tf:75-77).
- The state machine role's RunPipelineTasks (iam.tf:902-909) already allows ecs:RunTask on every pipeline task-definition family in this cluster, storage-loader included.
- The bucket-policy denies (TLS-only, non-KMS write, deletion) do not affect a TLS GetObject.

FINDING-BY-FINDING REPAIR EVIDENCE:

Finding 1 (no tests for gate 5 branches or T6):
- The logic moved into /home/daniel/Projects/ScholarChain/scripts/lib/api-hostname.sh:
  - deploy.sh calls `sc_api_smoke_inputs "$plan_json"`, still before the evidence directory and the apply;
  - cleanup.sh calls sc_tfvar_dns_name (both names) and sc_api_dns_inventory.
- T6 now filters the JSON responses with jq, passing names with --arg, instead of JMESPath literals. The same three read operations are called. A JMESPath literal cannot be checked offline (no jmespath engine outside the real CLI), and jq filters can be. Names can no longer be spliced into a query.
- The new test (52 assertions) covers:
  - the plan-derived base URL;
  - exit 23 when the output is missing;
  - exit 11 when SCHOLARCHAIN_API_BASE_URL differs or the key is missing or malformed;
  - exit 2 for a malformed URL;
  - services off or ingress off require nothing;
  - unreadable JSON is exit 23;
  - the key is never printed;
  - gate 5 makes no AWS call;
  - tfvars: the last assignment wins across files, an explicit "" clears, comments, indented lines, longer variable names and unsafe values do not count, a bad variable name is exit 2, a missing file is exit 11;
  - certificate, zone and record filters, the public zone chosen over a private one, the bare zone ID passed on, each failed call reported while T6 continues, no AWS call when the names are unset or unsafe, and only the three read calls made.
- The test found two real defects in its first runs, both fixed:
  - jq `.InUse // "unknown"` printed "unknown" for InUse=false;
  - the scanner, described under finding 2.
- Mutation proof (mutate-api-hostname.sh): broken copies of the library in the scratchpad, selected through SC_T_API_HOSTNAME_LIB. All 11 mutants make the test fail (exit 1):

| Mutant | Failed assertions |
|---|---|
| m1 wrong jq path | 7 |
| m2 missing output passes | 2 |
| m3 different env var ignored | 2 |
| m4 first line of a file wins | 1 |
| m4b first file wins | 3 |
| m4c explicit "" does not clear | 1 |
| m5 record filter without the leading dot | 1 |
| m6 certificate filter by suffix | 1 |
| m7 zone filter ignores private zones | 4 |
| m8 zone ID keeps its /hostedzone/ prefix | 7 |

- m4 first survived, because no fixture had two assignments in one file. I added that case and two cross-file mutants (m4b, m4c).

Finding 2 (weak read-only check):
- New scanner sc_t_aws_service_ops / sc_t_aws_ops_read_only in scripts/tests/lib/aws-calls.sh:
  - joins backslash continuations first;
  - matches any word that ends in `aws` or `sc_aws`, raw `aws` included (also `$(sc_aws`, `json="$(sc_aws`, `/usr/bin/aws`);
  - skips global options;
  - treats a non-literal or missing operation as "?";
  - requires every operation to match ^(list|get|describe)-.
- It scans cleanup.sh and every scripts/lib file cleanup.sh sources, because T6 now lives in a library.
- A positive control requires exactly "acm list-certificates; route53 list-hosted-zones-by-name; route53 list-resource-record-sets". This control caught the first scanner defect (it missed `json="$(sc_aws`).
- Write-call copies: at test time, 7 copies of cleanup.sh are made, each with one added write call, in the test's private temp directory (removed at exit, never executed). All 7 are refused:
  - `aws route53domains delete-domain`
  - `aws route53 change-tags-for-resource`
  - `sc_aws route53 \` with change-resource-record-sets on the next line
  - `SC_AWS_TIMEOUT=60 sc_aws acm request-certificate`
  - `timeout 60 aws --no-cli-pager --region us-east-1 route53 create-hosted-zone`
  - `sc_aws acm "$op"`
  - `sc_aws route53domains` with the operation on the next line and no backslash
- A read call split over a continuation line must be accepted.
- Mutation proof (mutate-aws-calls.sh): weakened scanners selected through SC_T_AWS_CALLS_LIB. All 6 make test-script-docs fail:

| Mutant | Failed assertions |
|---|---|
| w1 sc_aws only | 3 |
| w2 no continuation join | 1, via the positive control (it first survived, because "?" already fails closed) |
| w3 any operation counts as a read | 7 |
| w4 dynamic operation passes | 2 |
| w5 global options not skipped | 1 |
| w6 the old one-line grep | 7 |

Finding 3 (ACM name length):
- api_domain_name validation now requires `length(var.api_domain_name) <= 64`, and the error message and description say so.
- Source: ACM API Reference, RequestCertificate, DomainName (https://docs.aws.amazon.com/acm/latest/APIReference/API_RequestCertificate.html): "In compliance with RFC 5280, the length of the domain name (technically, the Common Name) that you provide cannot exceed 64 octets (characters), including periods."
- The current value api.scholarchaindcast24.click is 29 characters.
- Not probed in a plan: course.tfvars sets the value, and -var-file beats TF_VAR_*, so plan.sh cannot override it.

REQUIRED ENVIRONMENT VARIABLES (names only): unchanged.
- SCHOLARCHAIN_AWS_READONLY_PROFILE (review plans); TF_VAR_budget_notification_email; SCHOLARCHAIN_SMOKE_API_KEY and optionally SCHOLARCHAIN_API_BASE_URL (deploy 2).
- Test-only: SC_T_API_HOSTNAME_LIB and SC_T_AWS_CALLS_LIB, for mutation checks only; the stub isolation still applies.

HUMAN APPROVAL POINTS:
1. pipeline_timeout_minutes default 620 -> 640, and --max-wait-minutes default 640 -> 660. This is a timing-bound change; the cost is negligible (the extra time is Fargate only, not EMR).
2. New bound record_manifest_task_timeout_seconds = 300 (range 120-900), with the exit 124 vs exit 5 trade-off above.
3. deploy.sh gate 5 and cleanup.sh T6 now run code from scripts/lib/api-hostname.sh. Behaviour is the same except:
   - an unreadable plan JSON now refuses with exit 23 instead of skipping the smoke-input check;
   - T6 prints `true`/`false` instead of `True`/`False` for InUse, and filters with jq instead of JMESPath;
   - in the tfvars name reader, an explicit `""` in a later file now clears the name (Terraform semantics), and a value must be followed only by an optional comment.
4. test-script-docs.sh makes copies of cleanup.sh's content in its private temp directory, which is removed at exit, to show that the check refuses write calls. The copies are never executed. Reject this if copies of a gated script are unwanted even inside a test; the alternative is synthetic fixtures only.
5. The work order 01 approval points still stand (NAT cost, removal of ingress_certificate_arn, the base-URL source, the smoke question).

ASSUMPTIONS:
- Worst-case time per call (about 120 s) comes from Retry.scala's maxElapsedMs check plus one last attempt bounded by apiCallTimeoutMs. It assumes the SDK's own retries fit inside apiCallTimeout.
- ACM ListCertificates returns InUse in each summary. A missing field prints "unknown".
- The state machine definition was checked through code, the test-script-docs static assertions and the Terraform guard figures, not through a rendered definition: it stays unknown in an empty-state plan. terraform console and terraform show are not on my allow list.

RISKS:
- In an empty-state review plan, a definition error inside the state machine JSON only surfaces at apply, through Step Functions validation. The new states reuse the generators of the existing loader states, which lowers this risk.
- The scanner is a heuristic. It does not see a service or operation held in a variable assigned elsewhere, or calls made through another wrapper name (residual 6 style). It fails closed only when the call word and service are literal.
- `rag` BenchmarkSuite flakiness (from agent-report-02) did not show in this run.

MANUAL ACTION REQUIRED: code review of this diff together with the work order 01 diff and storage-engineer's four modules/storage files; human sign-off of the C1 plan. Before deploy 2, `services_graph_run_id` must name the run that RecordRunManifest recorded.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code review of the infrastructure diff and human sign-off of the plan; no apply
```
