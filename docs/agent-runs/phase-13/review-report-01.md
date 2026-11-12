# Phase 13, review report 01: code-reviewer (full Phase 13 diff)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 13 read-only review of the full working-tree diff against HEAD 109fb36: /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-13/prompt.md, with the owner's claims in /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-13/agent-report-01.md
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- git diff --stat; git diff of scripts/lib/common.sh, scripts/lib/provenance.sh, scripts/deploy.sh, scripts/plan.sh, scripts/cleanup.sh, scripts/run-bounded-pipeline.sh, scripts/smoke-test.sh, infra/terraform/outputs.tf, infra/terraform/README.md
- I read every new file: check.sh, package.sh, run-experiment.sh, archive-evidence.sh, lib/experiment.sh, lib/evidence.sh, lib/metrics.sh, scripts/README.md, tests/run-script-tests.sh, tests/test-smoke-test.sh, tests/test-experiment-lib.sh, tests/test-evidence-lib.sh, tests/lib/harness.sh, tests/stubs/aws, tests/stubs/curl
- I checked the cited contracts in Routes.scala, QueryService.scala, Idempotency.scala, ApiError.scala, Wire.scala, Pipeline.scala, ReadServices.scala (EvidenceService), core Runtime.scala (QueryPlan, AnswerClaim, AnswerProvenance, AnswerResponse) and core StableIds.scala. I also read ingress.tf, locals.tf (api_services, path_patterns), variables.tf, outputs.tf, the course config yaml, course.tfvars, workflow.tf, infra/emr/steps/scholarchain-stage.sh, build.sbt (dockerLocal dirty tag), and the PipelineDriver and GraphAnalyticsJob log lines.
- shellcheck -x -P SCRIPTDIR -S style on the 16 non-gated files: SHELLCHECK-CLEAN. The same on the 6 gated scripts, in a separate call: SHELLCHECK-GATED-CLEAN.
- ls -la of scripts/, lib/, tests/ and datasets/scripts (file modes).
TEST RESULTS: not run (the reviewer is read-only). The owner reports check.sh exit 0 and self-tests 64/30/37 passed. I did not observe either.
VALIDATION RESULTS: shellcheck reports no findings on all 22 shell files I checked (observed).
VERDICT: REQUEST_CHANGES

FINDINGS:

F1 | major | /home/daniel/Projects/ScholarChain/scripts/lib/metrics.sh:146
- **Defect:** sc_cw_export passes the whole GetMetricData response to jq as one argv string (`--argjson r "$raw"`). Linux limits a single execve argument to 131,072 bytes (MAX_ARG_STRLEN). Above that, jq fails with E2BIG and sc_cw_export returns non-zero.
- **Failure scenario 1, query-load (experiment D):** about 106 series (6 services x 4, 5 ALB target groups x 6, 2 query-job queues x 6, 8 tables x 4, 8 Bedrock). At a 60 s period over a 20-minute window that is about 2,300 datapoints. The AWS CLI prints indented JSON at roughly 70 bytes per datapoint, so about 160 KB. This is an arithmetic estimate, not observed.
  - run-experiment.sh:487 calls `fail_run "cloudwatch get-metric-data failed"` after all paid Bedrock traffic was sent. The fetched metrics are discarded and the run is recorded FAILED with a misleading reason.
  - The same applies to embedding-backlog and failure-recovery, and to pipeline-baseline/burst over runs of more than about an hour.
- **Failure scenario 2, archive-evidence.sh:219** (`--metrics-*`, 177 series across the three sets at 60 s): fails with exit 40 for windows of only tens of minutes.
- **Evidence:** metrics.sh:142-148; run-experiment.sh:338-344, 400-402, 487, 535; archive-evidence.sh:214-220. No self-test exercises sc_cw_export.
- **Fix:** feed the response through stdin or a file (`jq ... <<<"$raw"` or `--slurpfile`).
- **Owner:** infra-engineer

F2 | major | /home/daniel/Projects/ScholarChain/scripts/archive-evidence.sh:148-161 and 196-205 (also lib/evidence.sh:15-25)
- **Defect:** no source directory is confined to its documented root (target/check/, target/package/, infra/terraform/.terraform/plans/, reports/deployments/, reports/releases/, experiments/<id>/raw/). Any absolute path is accepted.
- The symlink check `[[ -d "$dir" && ! -L "$dir" ]]` only looks at the last path component. A trailing slash (`link/`) defeats it, because lstat follows the link.
- `--release-dir` copies every *.json, *.md, *.txt and *.sha256 file in the directory.
- **Failure input:** `scripts/archive-evidence.sh --kind deployment --id x --release-dir /home/<user>/.docker`.
  - It copies config.json, which holds the ECR login token that deploy.sh's `docker login` writes (unless a credential helper is configured), into reports/deployments/x/evidence/releases/.docker/config.json for commit.
  - sc_ev_forbidden_name does not match it (basename config.json; the path does not match secret/, secrets/, .aws or .ssh).
  - The base64 `auth` value matches nothing in SC_LEAK_PATTERNS.
  - The guard's SECRET_RE matches `\.docker/config\.json` only when that text is in the command line, not a directory argument.
- **Impact:** breaks "never copy a secret" and the required path-traversal and symlink handling.
- **Fix:** resolve each source with pwd -P and require the expected root, and add docker/gh/netrc-style names to the forbidden list.
- **Owner:** infra-engineer

F3 | minor | /home/daniel/Projects/ScholarChain/scripts/run-experiment.sh:290-301 (header lines 95-96; infra/terraform/README.md "A failed run still writes run-record.json")
- **Defect:** a FAILED run-record.json is written only by explicit fail_run calls. After `mkdir "$raw"` there is no EXIT or signal trap.
- **Failure scenario:** any of these leaves a partial raw directory with no run record, contrary to the documented contract:
  - a set -e exit (for example the unguarded `date -d` at lines 369-370 and 482-483, or a jq error);
  - sc_die inside sc_cw_number;
  - SIGTERM, for example an agent tool-call timeout during a query-load or failure-recovery run of up to 720 minutes.
- **Impact:** no data is overwritten (the run_id is then refused with 26), but the run's start time, limits and status are lost.
- **Related nit:** line 553 exits 72 after writing status SUCCEEDED when the leak scan fires.
- **Owner:** infra-engineer

F4 | minor | /home/daniel/Projects/ScholarChain/scripts/tests/stubs/curl:124-125 and scripts/tests/test-smoke-test.sh:114-120
- **Defect:** in the "duplicate-replay" scenario the stub both returns a new queryId and omits the Idempotent-Replayed header.
- **Failure scenario:** I1 fails on the header alone, so a regression that dropped the queryId/answerHash comparison in smoke-test.sh:300 (the actual "no duplicate created" check) still passes the suite.
- I2 (409 IDEMPOTENCY_CONFLICT) and X1 (plan bounds) have no failing case either: a check that always returned true would pass.
- **Fix:** add a scenario that sends the header with a different queryId, plus failing cases for I2 and X1.
- **Owner:** infra-engineer

F5 | minor | /home/daniel/Projects/ScholarChain/scripts/run-experiment.sh and /home/daniel/Projects/ScholarChain/scripts/archive-evidence.sh (mode 0644; ls -la observed)
- **Failure scenario:** committed as 100644, the documented direct invocations (`scripts/run-experiment.sh ...`, `scripts/archive-evidence.sh ...`) exit 126 (Permission denied) in a clean checkout.
- The clean-checkout proof copied files with tar, which preserves the local mode, so it did not reveal this.
- **Owner:** human architect (set +x at commit, as the owner's MANUAL ACTION 1 says). The guard prevents infra-engineer from fixing it.

F6 | nit | /home/daniel/Projects/ScholarChain/scripts/check.sh:29-30 vs 157
- **Defect:** the header says the repository's .terraform/ is not touched, but TF_PLUGIN_CACHE_DIR defaults to infra/terraform/.terraform/plugin-cache and is created there.
- **Impact:** a documentation claim only (the path is Git-ignored).
- **Owner:** infra-engineer

F7 | nit | /home/daniel/Projects/ScholarChain/scripts/lib/common.sh:223-225
- **Defect:** sc_leak_scan fails open:
  - grep exit 2 (unreadable file or other error) is reported as "no secret";
  - `-I` stops scanning a file at the first NUL byte.
- **Impact:** low today, because every caller copies or keeps only readable text. But "every copied file is scanned" (archive-evidence.sh:51-53) is stronger than the code.
- **Owner:** infra-engineer

F8 | nit | /home/daniel/Projects/ScholarChain/scripts/run-experiment.sh:537
- **Defect:** it reads an approval-record key `failure_trigger` that is not documented in the script header, scripts/README.md or the infra/terraform/README.md record template.
- **Owner:** infra-engineer

Verified as correct (no finding):
- **deploy.sh:** the gate 1-4 code is unchanged in the diff. The new smoke-input check sits in gate 5, before the evidence mkdir, the pre-deploy-state write, the push and the apply. Only the clean SHA tag is pushed (dockerLocal tags a dirty build `-dirty`, build.sbt:648-649). deployed-images.json records the ECR digest and the task-definition revisions.
- **smoke-test.sh against the services code:**
  - routes, the 401 from Pipeline:120-122, the 404 from JobService;
  - the Idempotency-Key and Idempotent-Replayed header names (Routes.scala:35-42);
  - the 409 IDEMPOTENCY_CONFLICT on the same key with another body (QueryService:412);
  - the 400 INVALID_REQUEST for a blank question with detail field "question" and retryable false (QueryService:186, ApiError.scala);
  - evidence via `?bundleId=` (ReadServices:70-74);
  - the ev-/bundle- hex64 and qry-/job- grammars;
  - the QueryPlan fields and retrieval bounds (ScholarChainConfig bounds = retrieval.*);
  - ALB path patterns and target-group keys.
  - The API key reaches curl only on stdin (printf builtin, `-H @-`), and every curl call has `--max-time`.
- **Test harness:** after prepending the stubs it refuses unless `which` resolves aws and curl to them.
- **cleanup.sh:** the argument parser is byte-identical to HEAD (guard D4 dry-run form unaffected). The new dirty-tree refusal is execute-only and fires before any mutation.
- **check.sh:** exits 90 if any gate fails. It unsets AWS credentials, profiles and endpoints and disables IMDS.
- **lib/experiment.sh:** closed key set; fixed kind allowlist; integer-only parameters with bounds; "://" refused anywhere; manifest values reach commands only as validated integers or grammar-checked strings.
- **run-experiment.sh:** requires the manifest committed and identical to its HEAD blob, a committed record under docs/agent-runs/ bound to sha256, commit, account, Region, cost and expiry (at most 72 h), a clean tree, and HEAD = E plus only the record. A raw directory that already exists is refused (26), and every gate runs before mkdir.
- **outputs.tf:** adds outputs only.

ASSUMPTIONS:
- The F1 sizes are arithmetic estimates from the series counts and the AWS CLI's indented JSON. The mechanism itself (a single argv string over 131,072 bytes gives E2BIG) is a Linux kernel limit, and it applies to the code as written.
- The F2 docker scenario assumes no Docker credential helper is configured. Without one, `docker login` stores the auth in config.json.

RISKS:
- archive-evidence.sh cannot tell which operator is running it. deploy-engineer can run `--kind experiment` and write into experiments/** (experiment-engineer territory). This is a policy gap the script cannot close.
- The live smoke test (H3 target health right after services-stable, and Q1 not abstaining on real data) is unverified until Phase 14. A false failure triggers an automatic rollback.
- The clean-checkout gate is not proven: G1 failed under /tmp (factory-engineer dependency), and run-bounded-pipeline.sh --local v2 was not run.

MANUAL ACTION REQUIRED: the human sets +x on scripts/run-experiment.sh and scripts/archive-evidence.sh at commit (F5).
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: orchestrator routes F1-F4 and F6-F8 to infra-engineer and F5 to the human architect; re-review after repair.
```
