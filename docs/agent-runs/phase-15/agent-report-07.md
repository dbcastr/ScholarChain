# Phase 15 agent report 07: infra-engineer, repair 02 (M1, M4, test_derive gate)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report. The harness flagged one line as matching a settings-json pattern. The orchestrator checked it: it is check.sh G3 output ("JSON OK .claude/settings.json") listing a parsed file, not an instruction.

STATUS: COMPLETE

All three items are fixed. `./scripts/check.sh` passed all 12 gates on this tree. G3 now passes with the uncommitted deletion of experiments/example-query-load/manifest.json still there. No Terraform resource changed. Nothing was applied or deployed, and no S3-backend plan was run.

OWNER: infra-engineer

WORK ORDER: Phase 15 repair 02, infra-engineer part: review-report-02 findings M1 and M4, plus the RISKS note that no gate ran test_derive.py.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/scripts/lib/repo-json.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-repo-json.sh

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/scripts/check.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-terraform-scaling.sh (untracked since WO-02)
- /home/daniel/Projects/ScholarChain/infra/terraform/tests/scaling_alarms_experiment.tftest.hcl (untracked since WO-02)
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md (the G2 no-flap paragraph)
- /home/daniel/Projects/ScholarChain/scripts/README.md (self-test list: the scaling test, test-repo-json and G12)
- I did not touch experiments/**. G12 only runs test_derive.py.

WHAT CHANGED:

M1 (the "only target-tracking policies" guard could never fail):
- Why it cannot stay a tftest assertion: a terraform test reaches resources only by address. It cannot list every aws_appautoscaling_policy in the module, so an assertion over the two known policies can never fail.
- I removed that assertion. Lines 183 and 210 still assert TargetTrackingScaling on both policies. The tftest header now says where the rule lives and why.
- The rule is now a static check, `policy_guard`, in test-terraform-scaling.sh. It requires:
  - the root module declares exactly the aws_appautoscaling_policy resources `cpu` and `requests` (labels quoted or bare, leading blanks allowed);
  - no module call;
  - no *.tf.json file.
- It runs in T1 on infra/terraform, and on every mutated copy before the tftest.
- New mutation g, `step-scaling-policy`, appends a valid StepScaling policy to autoscaling.tf: scale-in by -1, `for_each` limited to an autoscaled query-api.
  - Observed: "static policy guard exit 1, terraform test exit 0".
  - So the tftest alone still passes, which confirms the reviewer's point, and the test as a whole now fails as required.
  - The six earlier mutations still fail through the tftest (guard exit 0, test exit 1).
- Over-block, accepted: a declaration inside a `/* */` comment counts as a policy.

M4 (G3 parsed index entries, not the work tree):
- G3 now calls `sc_repo_json_parse` from scripts/lib/repo-json.sh.
- It lists `git ls-files -z --cached --others --exclude-standard -- '*.json'`, sorted and de-duplicated.
- A path that no longer exists in the work tree prints "JSON SKIP <path> (deleted in the work tree)" and does not fail.
- Every other path is parsed from the work tree. A dangling symbolic link fails.
- Ignored files are never listed.
- The summary line gives three counts: parsed, untracked, skipped.
- test-repo-json.sh (17 checks):
  - J1: check.sh wiring. check.sh sources the library, json_parse calls it, G3 runs json_parse, and no other `git ls-files` remains.
  - J2: a throwaway repository with an invalid untracked file (FAIL, exit 1), a deleted index entry (SKIP, never FAIL), a file staged for deletion and an ignored invalid file (both not listed), a name with a space and a leading dash, exact counts, and the exact path list.
  - J3: passes once the invalid file is removed, so the deletion alone does not fail it.
  - J4: a tracked file made invalid in the work tree fails.
- I did not demonstrate the old G3 logic failing these fixtures. The guard refused my scratch command because of a recursive rm, and I did not retry. By reading the old code: it lists only index entries, so it fails on the deleted path and never sees the untracked invalid file.

Risk (no gate ran test_derive.py):
- New gate G12 runs `timeout 900 python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`. A non-zero exit fails the gate.
- No -B is needed: the test sets `sys.dont_write_bytecode`, and no __pycache__ appeared.
- The check.sh header and the final line now say 12 gates.
- experiments/tools/derive.py and test_derive.py were last changed at 15:57:18 and 15:57:21 local time. The check started at 15:58:42, so G12 ran on experiment-engineer's current files (24 tests).

COMMANDS RUN:
- terraform fmt -check -recursive infra/terraform; terraform -chdir=infra/terraform validate -no-color
- scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders
- checkov -d infra/terraform --compact (run twice: --quiet, then without it to print the count line)
- bash -n and shellcheck -x -P SCRIPTDIR -S style on check.sh, lib/repo-json.sh, test-repo-json.sh and test-terraform-scaling.sh
- bash scripts/tests/test-repo-json.sh; bash scripts/tests/test-terraform-scaling.sh; bash scripts/tests/test-script-docs.sh
- python3 -I -W error::ResourceWarning experiments/tools/test_derive.py
- sc_repo_json_parse on the real tree
- ./scripts/check.sh (one run, in the background)
- The guard refused three commands, and I did not retry variants:
  - a python heredoc edit of check.sh, because its text named a constitutional file (I used Edit instead);
  - a scratch demonstration that used a recursive rm;
  - one unrelated read-only diff.

TEST RESULTS:
- test-repo-json: "17 passed, 0 failed"
- test-terraform-scaling: "16 passed, 0 failed", including "Success! 6 passed, 0 failed." and all 7 mutations failing the test as intended
- test-script-docs: "97 passed, 0 failed"
- test_derive.py: "Ran 24 tests ... OK", exit 0
- ./scripts/check.sh, results in target/check/20261119T215842Z-f8471f068571:
  - G3 output:
    - "JSON OK .claude/settings.json"
    - "JSON OK .mcp.json"
    - "JSON SKIP experiments/example-query-load/manifest.json (deleted in the work tree)"
    - "JSON files parsed: 172 (8 untracked, not ignored); skipped: 1 deleted in the work tree"
    - "G3 PASS (1s)"
  - Gates:
    - G1 PASS 5s
    - G2 PASS 78s ("test-hooks: 796 passed, 0 failed")
    - G3 PASS 1s
    - G4 PASS 0s
    - G5 PASS 602s ("[success] Total time: 580 s (0:09:40.0)")
    - G6 PASS 40s ("validate-datasets: OK")
    - G7 PASS 1s
    - G8 PASS 15s
    - G9 PASS 447s ("==> [script-tests] RESULT PASS 22 test files")
    - G10 PASS 1s
    - G11 PASS 7s
    - G12 PASS 0s ("Ran 24 tests in 0.065s", "OK")
  - Final line: "==> [check] RESULT PASS all 12 gates passed". Exit code 0.
  - No infra/**, scripts/** or experiments/tools file was modified after the check finished.

VALIDATION RESULTS:
- fmt: exit 0
- validate: "Success! The configuration is valid."
- bash -n: clean on all changed scripts (G7 also clean)
- shellcheck: clean (G8: "no findings")
- checkov: "Passed checks: 809, Failed checks: 0, Skipped checks: 29", the same as agent-report-04

PLAN SUMMARY (local-backend review plan against empty state, so not deployable):
- "add=341 change=0 destroy=0 replace=0". This is identical to agent-report-04: this repair changes no resource, only a test file and comments.
- Stateful resource actions 44, all creates. Stateful deletions or replacements 0.
- IAM resource changes 34, all creates. This repair adds no IAM change.
- High-cost creations 8: the four fixed services at 1, query-api, the ALB, the NAT gateway, the Neptune instance.
- High-cost capacity increases 1: aws_appautoscaling_target.service["query-api"] max_capacity none -> 2.
- PLAN CHECKSUM sha256:df73855b5aa8256c3d783eabbad3620567641c1dac7f06da4990eade3829173a, directory infra/terraform/.terraform/plans/course/20261119T215753Z-defaults.
- The checksum differs from agent-report-04's, although the counts are the same. Earlier runs also gave a new checksum each time (assumed: the run metadata is in the plan file). The S3-backend plan is still the authoritative one.

REQUIRED ENVIRONMENT VARIABLES (names only): unchanged from agent-report-04 (AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs, SCHOLARCHAIN_SMOKE_API_KEY, optional SCHOLARCHAIN_API_BASE_URL; SCHOLARCHAIN_EXPERIMENT_API_KEY for experiments). G12 needs none.

HUMAN APPROVAL POINTS: unchanged from agent-report-04. This repair adds no IAM, cost or resource change.

ASSUMPTIONS:
- The root module loads only the top-level *.tf and *.tf.json files of infra/terraform, which is Terraform's documented behaviour. The guard relies on this, and refuses module calls and *.tf.json files.
- test_derive.py makes no network call and writes only to temporary directories. This comes from its docstring and the `dont_write_bytecode` line. I checked that no __pycache__ appeared, but did not audit its code.

RISKS:
- G12 now depends on experiment-engineer's files. If check.sh runs while they are mid-edit, it can fail for a transient reason.
- The static guard reads text, not HCL. It over-blocks on a `/* */`-commented declaration.
- G3 still accepts an empty *.json file, as before (`jq empty` succeeds on it). I did not change that.

MANUAL ACTION REQUIRED:
- None for G3: it passes before the commit now.
- The earlier manual actions from agent-report-04 remain: the experiment-operator profile, describe-alarms after the apply, and the optional Bedrock quota request.

BLOCKED-ON OWNER: none

BLOCKED-ON EVIDENCE: none

NEXT GATE: the focused re-review (review-report-03) of the infrastructure and scripts diff, then human sign-off of the S3-backend plan. No apply.
