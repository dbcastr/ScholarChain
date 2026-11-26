# Phase 15 agent report 97: infra-engineer, review-25 minor findings fixed (work order 68)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- **Orchestrator verification:**
  - `git diff HEAD -- infra scripts | sha256sum` = df067df53d2faa87b97fc89309475236d6091237b3b8c1a5f1af03ec1dff715a (was b0bb0181…);
  - untracked files (sha256 prefix):
    - neptune_load_only.tftest.hcl ec04852d…
    - neptune-load-only.sh 616ab99b…
    - stateful-gate.sh 6b6e4e65…
    - test-neptune-load-only-lib.sh 02eae316…
    - test-stateful-gate-lib.sh ba058a7c…
    - test-terraform-neptune-load-only.sh 782fcb2f…
  - check log target/check/20261125T223555Z-dfeca3d4fa52: "==> [check] RESULT PASS all 12 gates passed".

STATUS: COMPLETE
OWNER: infra-engineer

## Fixes
1. **Finding 1 (wording):** the stateful-gate.sh header and its refusal message, the deploy.sh gate-6 header, infra/terraform/README.md and scripts/README.md now say:
   - the terminal check refuses ordinary non-interactive callers only, and a pty wrapper such as `script -qec` would pass it;
   - the controls are the human-written exact `stateful_deletions_approved` count plus the permission prompt;
   - by procedure, the human runs plan B in their own terminal.

   One README cross-reference now points to step 4 (the apply). .claude/** was not touched.
2. **Finding 2:**
   - outcome renamed `LOAD_FAILED_ERRORS_LOGGED` → `LOAD_FAILED_ERRORS_REQUESTED`, and state `NeptuneLoadOnlyErrorsLogged` → `NeptuneLoadOnlyErrorsRequested` (workflow.tf, tftest, lib, tests, READMEs);
   - new PASS message: `neptune-load exit 6: a recorded load failed and the loader requested its stored errors (the expected diagnostics outcome); check the log stream for the loader details or a "loader details of <id> unavailable" line`;
   - exit 0, 70 and 71 and the manifest fields are unchanged.
3. **Finding 3:** new S1 cases, each expected in stateful_deletions_or_replacements:
   - a Neptune cluster `["delete"]`, alongside a stateless pure delete, which must not be listed;
   - `aws_dynamodb_table` `["create","delete"]`;
   - a deposed `["delete"]`.

   Mutating plan-summary.jq:40 to `select(is_replace)` fails 2 of them. The file was restored, cmp identical, with no diff against HEAD.
4. **Finding 4:** the count must match `^[1-9][0-9]{0,3}$` and is compared as a string.
   - Refused: `010` (8 deletions), a 20-digit value, `0`, `+4`, ` 4`, `4 `, `4.0`, `04`, `10000`, `-4`, `4e0` and `0x4`.
   - Mutation back to the old code fails 4 tests; the file was restored.

## Validation
- terraform fmt -check and validate: OK. bash -n: OK. shellcheck -x on 7 scripts: no findings.
- Tests: test-stateful-gate-lib 44/0, test-neptune-load-only-lib 108/0, test-terraform-neptune-load-only 19/0 (tftest 6 passed; 8 mutations fail as expected), test-plan-summary 10/0.
- **scripts/check.sh:** `==> [check] RESULT PASS all 12 gates passed` (G5 sbt check 719 s; G9 `RESULT PASS 30 test files`).
- checkov was not rerun; the Terraform change is a state and string rename plus comments.

## Plan expectation
- Unchanged from agent-report-96: no stateful or destructive change at the defaults, and no new IAM.

## Risks
- The terminal check is a speed bump, not a control (now documented).
- Optional guard hardening (factory-engineer) was not done.
- The residuals of review-report-25 still apply.
