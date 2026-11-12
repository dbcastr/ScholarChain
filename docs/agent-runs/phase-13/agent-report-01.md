# Phase 13, agent report 01: infra-engineer (scripts and automation)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON. All the infra-engineer work is done and validated. A few small dependencies outside my territory are still open; they are listed once below.
OWNER: infra-engineer
WORK ORDER: Phase 13, /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-13/prompt.md: reproducible build, deployment and experiment automation.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/scripts/check.sh: full non-cloud validation, 11 gates
- /home/daniel/Projects/ScholarChain/scripts/package.sh: job jars, services image, package manifest
- /home/daniel/Projects/ScholarChain/scripts/run-experiment.sh: gated, operator experiment-engineer
- /home/daniel/Projects/ScholarChain/scripts/archive-evidence.sh: gated, operators deploy-engineer and experiment-engineer
- /home/daniel/Projects/ScholarChain/scripts/lib/experiment.sh: manifest schema and validation
- /home/daniel/Projects/ScholarChain/scripts/lib/evidence.sh: archive copy, refusal rules, checksums, finalize
- /home/daniel/Projects/ScholarChain/scripts/lib/metrics.sh: fixed CloudWatch GetMetricData sets
- /home/daniel/Projects/ScholarChain/scripts/README.md: command lines, environment variable names, approval points, evidence paths, rollback behavior
- /home/daniel/Projects/ScholarChain/scripts/tests/run-script-tests.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-smoke-test.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-experiment-lib.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-evidence-lib.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/lib/harness.sh: refuses to run if the real aws or curl would resolve on PATH
- /home/daniel/Projects/ScholarChain/scripts/tests/stubs/aws
- /home/daniel/Projects/ScholarChain/scripts/tests/stubs/curl

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/scripts/plan.sh: now records the target account (sts get-caller-identity, with timeout and retry, stderr suppressed so a profile name is never printed). The account must be in allowed_account_ids (exit 22). Also adds `account_id` and `plan_dir` to metadata.json, and `stateful_actions`, `stateful_action_counts` and `iam_action_counts` to summary.json. It prints a TARGET line and uses the shared secret-scan pattern.
- /home/daniel/Projects/ScholarChain/scripts/deploy.sh:
  - New `deployed-images.json`: the ECR image digest (not only the tag), every service and pipeline task definition's family, revision and image, and for each running service its primary task definition plus the image digests its running tasks report.
  - `deployment.json` now carries `imageDigest`.
  - New end state SUCCEEDED_EVIDENCE_INCOMPLETE (exit 40, no rollback) when those reads fail after the smoke test passes.
  - Gate 5 now requires SCHOLARCHAIN_SMOKE_API_KEY and SCHOLARCHAIN_API_BASE_URL before any mutation when the plan enables services and ingress.
  - The clean-tree, plan-checksum and approval-record gates are unchanged.
- /home/daniel/Projects/ScholarChain/scripts/smoke-test.sh: details below.
- /home/daniel/Projects/ScholarChain/scripts/cleanup.sh: the argument grammar is unchanged.
  - New T5 section: the tagged resources grouped by the specification's cleanup categories. Local text processing only, no extra AWS call.
  - The cleanup policy is now documented in the header.
  - `--execute` now also refuses a dirty tree (exit 20), so evidence must be committed before a destroy.
- /home/daniel/Projects/ScholarChain/scripts/run-bounded-pipeline.sh: run manifests now record dataset snapshots, run IDs and output locations (local `bounded-pipeline-run-v2`, cloud `-v5`, which also adds `startedAt`, the stage-record prefix and the EMR log prefix).
- /home/daniel/Projects/ScholarChain/scripts/lib/common.sh:
  - Added exit codes 25, 26, 72, 90, 91, 92; the existing codes are unchanged.
  - New helpers: sc_env_region, sc_leak_scan (shared pattern SC_LEAK_PATTERNS), sc_https_base_url, sc_api_key_ok, sc_yaml_scalar.
  - SC_REPO_ROOT is now derived from the library's own location rather than the caller's working directory.
- /home/daniel/Projects/ScholarChain/scripts/lib/provenance.sh: added sc_config_snapshots_json.
- /home/daniel/Projects/ScholarChain/infra/terraform/outputs.tf: two new outputs, `api_target_groups` and `api_metric_dimensions`. These are outputs only; no resource changed.
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md: new sections for the experiment approval flow and the cleanup policy, plus notes on the smoke-test inputs, deployment evidence, plan metadata and run-manifest v5.

COMMANDS RUN (exact output where load-bearing):
1. `bash -n` on every shell file. Non-gated (18 files): "bash -n OK: 18 non-gated files". Gated (6 files, own call): "bash -n OK: 6 gated files".
   `shellcheck -x -P SCRIPTDIR -S style` (ShellCheck 0.11.0): "shellcheck: 18 non-gated files, no findings" and "shellcheck: 6 gated files, no findings". Total 24, the same count check.sh G7/G8 reports.
2. `./scripts/check.sh` in the working tree. Exit 0, all 11 gates passed:
   ```
   G1 PASS 16s agent constitution (validate-agent-files.sh)
   G2 PASS 169s hook regression cases (test-hooks.sh)
   G3 PASS 1s JSON configuration parse          (tracked JSON files parsed: 67)
   G4 PASS 0s hook syntax (bash -n)
   G5 PASS 841s sbt check (...)                  [success] Total time: 808 s; "markTestRun: all check steps passed; touched .../.claude/.last-test-run"
   G6 PASS 58s dataset validation (offline)      validate-datasets: OK
   G7 PASS 0s shell syntax                       bash -n: 24 files checked
   G8 PASS 11s shellcheck                        shellcheck: no findings
   G9 PASS 12s script self-tests                 RESULT PASS 3 test files
   G10 PASS 1s terraform fmt -recursive -check
   G11 PASS 13s terraform init -backend=false and validate   ("Success! The configuration is valid." for root and bootstrap)
   CHECK RESULTS target/check/20261111T175750Z-109fb36e1b92
   ==> [check] RESULT PASS all 11 gates passed
   ```
   check.log contains no secret-like text (sc_leak_scan), so it can be archived.
3. Clean-checkout proof. I cloned HEAD with `git clone --no-hardlinks` into /tmp/claude-1000/-home-daniel-Projects-ScholarChain/f3ab105b-e10f-4ba0-8862-c61418334db8/scratchpad/clean-checkout. I then copied the working-tree scripts/ and infra/ with `tar --exclude=.terraform`, and `diff -rq` against the repository printed IDENTICAL. Ran `./scripts/check.sh` there, never at the same time as another sbt. Exit 90:
   ```
   G1 FAIL 14s  G2 PASS 161s  G3 PASS  G4 PASS  G5 PASS 1415s (markTestRun touched the clone's marker)  G6 PASS 39s
   G7 PASS  G8 PASS 5s  G9 PASS 9s  G10 PASS  G11 PASS 19s (provider downloaded into the clone's plugin cache)
   ==> [check] RESULT FAIL 1 gate(s) failed
   ```
   - **Why G1 failed:** this is caused by where the clone lives, not by local untracked state. Six validate-agent-files.sh guard probes expect a block and got an allow, for example `FAIL guard-probe: expected block (rc 0) from guard-ownership.sh for {"tool_name":"Write","tool_input":{"file_path":".../clean-checkout/build.sbt"},...,"agent_type":"domain-engineer"}`. guard-ownership.sh lines 167-171 allow every path under /tmp before they check the repository, and the scratchpad path the work order specifies is under /tmp. The constitution files are byte-identical to HEAD, and G1 passes in the working tree, so a clean checkout outside /tmp is expected to pass G1. That last point was not run (UNVERIFIED).
   - **Shared machine state:** the clone used the machine's existing ~/.sbt, ivy and coursier dependency caches, so the Maven download path was not exercised.
   - **One later edit:** after this run I made a comment-only edit to the run-experiment.sh header. `bash -n` and shellcheck were re-run on it and were clean.
4. `./scripts/package.sh`. Exit 0: `RESULT PASS built 3 job jars and scholarchain-services:109fb36e1b92d205a48b6a6587bd95015d1256a3-dirty (DIRTY tree: not deployable)`. The manifest is target/package/20261111T190310Z-109fb36e1b92/package-manifest.json: `"dirty": true`, image tag `<sha>-dirty`, image_id `sha256:dc48f8754a5d77147a5126e0d941fcb9beb1265531462dcc09314656bb2bc980`. Job jars, each with ScholarChain-Git-Sha = 109fb36…, Dirty "true", and the expected Job name:
   - hadoop: sha256 4ec6452a…260b9a
   - entityResolution: sha256 6a49bb1f…b290e5
   - sparkAnalytics: sha256 3545e215…16c0b
5. `scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders`, run twice, and the same with `--all-toggles`. Results are in the plan summary below.
6. `checkov -d infra/terraform --framework terraform --quiet --compact`: "Passed checks: 799, Failed checks: 0, Skipped checks: 29". `terraform fmt -recursive -check infra/terraform` printed FMT-OK.
7. `scripts/run-bounded-pipeline.sh --local` was NOT run. The guard admits `--local` only for hadoop-, entity-resolution-, spark-, test- and experiment-engineer (guard-dangerous.sh line 1316). So the local-manifest v2 change is checked only by syntax and lint.

TEST RESULTS: offline self-tests via scripts/tests/run-script-tests.sh: test-smoke-test 64 passed, 0 failed; test-experiment-lib 30 passed, 0 failed; test-evidence-lib 37 passed, 0 failed. `sbt check` passed inside check.sh G5 in both runs.

VALIDATION RESULTS: terraform fmt PASS; terraform validate PASS (root and bootstrap); bash -n PASS (24 of 24 files); shellcheck no findings (24 files); checkov 0 failed.

PLAN SUMMARY (review plans: local backend, read-only profile, dirty tree, placeholder alert address; deploy.sh refuses all of them). Target account 577638354140, Region us-east-1, commit 109fb36 (dirty).
- **Course defaults:**
  - add=270 change=0 destroy=0 replace=0
  - stateful actions: 40, all creates
  - stateful deletions or replacements: 0
  - IAM changes: 32, all creates
  - high-cost creations: 0
  - checksum sha256:b1e4160b04163f91565f253e5b10ad68b06dd010841c04ed88672f0e9dd3181f (infra/terraform/.terraform/plans/course/20261111T175903Z-defaults)
  - repeat run: sha256:781790f0a0e5c1f7add807b915e8e7de44e578ad29bebf5e829f2d70adad197e (…/20261111T190720Z-defaults)
- **All toggles:**
  - add=329 change=0 destroy=0 replace=0
  - stateful actions: 45, all creates
  - stateful deletions or replacements: 0
  - IAM changes: 32, all creates
  - high-cost creations: 21 (6 ECS services, standing EMR cluster, ALB, NAT, Neptune instance, 11 interface endpoints)
  - checksum sha256:7a026f18ee9ef5056fb3de65143124668643e1dae712cdea8810c63f55afd5aa (…/20261111T175934Z-all-toggles)
- **Comparison with Phase 12:** the counts are identical (270/0/0/0 and 329/0/0/0). The only Terraform difference is the two new outputs, which appear under "Changes to Outputs" and are not resources.
- **Checksums are expected to differ from Phase 12 (988da00f…, 7c1486ef…) and between runs.** Two plans with identical inputs gave identical summary.json, identical plan.txt and identical metadata apart from directory, checksum and time, but different checksums. The plan file is a zip whose entries carry timestamps (`unzip -l` shows them), and each plan also embeds the image tag (HEAD). Plan content is reproducible; each checksum belongs to one plan file, which is why the human approves a specific file's checksum.

Smoke test design: the request and response shapes, headers, status codes and ID formats are all taken from the code; the file list is in the script header.
- **Health (H3):** /healthz and /readyz are not routed by the ALB (ingress.tf routes only /v1/... paths). Health is therefore the ALB target health of each API target group, which reflects the ALB's own /healthz probes.
- **Readiness (H4):** shown by served requests: query-api answered Q1, jobs-api H2, evidence-api E1, explain-api X1.
- **Bounded query (Q1/Q2):** one SYNC POST /v1/query with an Idempotency-Key. The question names the window (2015-2024) and the ranking size (5); timeoutMs is servicesRuntime.query.defaultTimeoutMs. graphLimit, vectorLimit and maxPathDepth cannot be sent as client constraints (they return 422 UNSUPPORTED_CONSTRAINT), so X1 checks the executed plan against the retrieval bounds in the configuration (100/50/6). All of these bounds are recorded in smoke-test.json (schema `smoke-test-v2`).
- **Idempotency (I1, I2):** the identical replay must carry Idempotent-Replayed: true, the same queryId and the same answer hash. The same key with a different body must return 409 IDEMPOTENCY_CONFLICT.
- **Error path (ERR):** a blank question must return 400 INVALID_REQUEST on the field "question".
- **Safety:** the API key goes to curl on stdin and every curl call has --max-time; the self-tests assert both.
- **Cost:** about USD 0.10 of Bedrock per smoke run at most, since only Q1 runs the workflow.

REQUIRED ENVIRONMENT VARIABLES (names only): SCHOLARCHAIN_AWS_READONLY_PROFILE, AWS_PROFILE, TF_VAR_budget_notification_email, TF_PLUGIN_CACHE_DIR (optional), SCHOLARCHAIN_SMOKE_API_KEY, SCHOLARCHAIN_API_BASE_URL, SCHOLARCHAIN_EXPERIMENT_API_KEY, SC_AWS_TIMEOUT and SC_TF_TIMEOUT (optional).

HUMAN APPROVAL POINTS:
- The Terraform plan checksum, account, Region and cost, in a plan-approval.md record committed alone; deploy.sh refuses without it.
- One pipeline record per run (unchanged).
- New: one experiment record per run, binding manifest_path, manifest_sha256, git_sha, environment, region, account_id, outputs_sha256, pipeline_run_manifest_sha256 (kinds A-C), run_id, expires_utc (at most 72 h), cost_bound_usd (must equal the manifest's), approved_by and experiment_run_approved. Flow in infra/terraform/README.md.
- A record for rollback of an accepted release.
- cleanup --execute: run by the human in an interactive terminal with --confirm course/<account>, from a clean tree.

GENERATED EVIDENCE PATHS (all Git-ignored; nothing was committed):
- target/check/20261111T175750Z-109fb36e1b92/{check.log,summary.json}
- target/package/20261111T190310Z-109fb36e1b92/{package-manifest.json,SHA256SUMS,build.log}
- infra/terraform/.terraform/plans/course/{20261111T175903Z-defaults,20261111T175934Z-all-toggles,20261111T190720Z-defaults}/
- the clone's target/check/20261111T181714Z-109fb36e1b92/
Suggested command for deploy-engineer's Phase 13 archive (local only, no AWS call):
`scripts/archive-evidence.sh --kind deployment --id phase-13-plan --plan-dir infra/terraform/.terraform/plans/course/20261111T175903Z-defaults --plan-dir infra/terraform/.terraform/plans/course/20261111T175934Z-all-toggles --check-dir target/check/20261111T175750Z-109fb36e1b92 --package-dir target/package/20261111T190310Z-109fb36e1b92`
It writes reports/deployments/phase-13-plan/evidence/ with archive.json and SHA256SUMS, and never copies plan.tfplan.

ROLLBACK BEHAVIOR: unchanged in design.
- deploy.sh records pre-deploy-state.json before it applies anything.
- On a failed service wait or smoke test it writes VERIFICATION_FAILED and calls rollback.sh --from-deploy. That rolls each service back through the service-rollback state machine (desired counts unchanged) and re-runs the smoke test in ECS-only mode against the previous tag.
- A first deployment ends VERIFICATION_FAILED_NO_ROLLBACK_TARGET (exit 50).
- After a rollback, Terraform state still references the newer revisions; the follow-up is a reviewed re-plan.
- Experiments and archives change no deployed service, and failed runs are recorded as FAILED, never discarded.

CLEANUP DRY RUN: `scripts/cleanup.sh --env course --dry-run` is read-only and meaningful while nothing is deployed.
- **AWS calls, all reads with timeouts:** sts get-caller-identity, tagging get-resources, emr list-clusters, stepfunctions list-executions, ecs list-tasks, s3api head-bucket and list-object-versions, s3vectors list-indexes.
- **No Terraform call:** infra/terraform/backends/course.s3.hcl does not exist (only the .example), so T1 is skipped with a warning.
- **Local write:** only reports/deployments/cleanup/<stamp>/inventory-before.txt, which is untracked, so the tree becomes dirty until it is committed.
- **What it is good for:** with nothing deployed, every section reports absent or empty. That is the "before" baseline the specification asks for, and it exercises the dry-run path against the real account.
- **Caveat:** it runs under deploy-engineer's session profile. If that profile is misconfigured, an AWS CLI error message could name it.

ASSUMPTIONS:
- Nothing has been applied yet: no backend file, no Phase 14. I did not check this with an AWS inspection call.
- JSON-only experiment manifests are acceptable (the specification allows YAML or JSON).
- The query-load cost bound uses USD 0.10 per question, the upper bound from the README.
- The smoke-test principal's key has the scopes query:write, jobs:read, evidence:read and explain:read.

RISKS:
- /readyz is not reachable through the ALB, so readiness is inferred from served requests. Real readiness probes would need per-service ALB listener rules with a URL rewrite. That is a network-exposure change for the human to decide; I did not implement it.
- Experiment E (retrieval modes) is schema-valid but refused at run time, because query-request-v1 has no retrieval-mode selector.
- Experiment D cannot collect Neptune or vector-query latency: those are not in CloudWatch, only in the services' Prometheus /metrics.
- run-experiment.sh, archive-evidence.sh and the changed parts of deploy.sh and cleanup.sh were checked only by syntax, lint and library self-tests. They were not executed (guard-bound to other operators).
- The local-mode changes to run-bounded-pipeline.sh were not run.

MANUAL ACTION REQUIRED:
1. The human architect must run `chmod +x scripts/run-experiment.sh scripts/archive-evidence.sh` (or set mode 100755 when committing). The Write tool creates mode 644 files, and the guard refuses chmod on gated scripts. Without this, experiment-engineer and deploy-engineer cannot run them in Phase 13 step 2.
2. Phase 14: create the smoke-test API key and add its digest to the API-key secret, then export SCHOLARCHAIN_SMOKE_API_KEY and SCHOLARCHAIN_API_BASE_URL for deploy.sh when services and ingress are on.
3. Decide on the ALB readiness gap above.
4. Re-plan with `scripts/plan.sh --env course` at the clean Phase 13 commit for any deployable checksum.

BLOCKED-ON OWNER:
- human architect: item 1 (file modes) and the ALB readiness decision.
- experiment-engineer: example manifests under experiments/<id>/manifest.json, needed for the refusal-path runs in step 2 and for Phase 15.
- one of hadoop-, entity-resolution-, spark-, test- or experiment-engineer: run `scripts/run-bounded-pipeline.sh --local` to exercise the v2 local manifest.
- factory-engineer: validate-agent-files.sh guard probes fail for a checkout under /tmp, which is why the clean-checkout proof at the mandated scratchpad path fails G1. Either make the probes independent of location or document that a checkout must not live under /tmp. The cleanup.sh dry-run grammar is unchanged, so no constitutional change is needed for it.
- documentation-engineer: README reproduction instructions in Phase 17, from scripts/README.md.
- service-engineer / rag-engineer (Phase 15, optional): a retrieval-mode selector for experiment E, and CloudWatch export of Neptune, vector and LLM latency for experiment D.
- build-engineer: none (target/ is already Git-ignored).

BLOCKED-ON EVIDENCE: guard refusal "scripts/deploy.sh may be executed only by deploy-engineer…" for any shell command naming a gated script, which covers chmod. Guard binding of `run-bounded-pipeline --local` at guard-dangerous.sh:1316. The clean-checkout G1 probe failures quoted above, with guard-ownership.sh lines 167-171.

NEXT GATE: code review of the infrastructure diff and human sign-off of the plan; no apply.
```
