# Phase 15 work order 68: infra-engineer, fix the four minor findings of review-report-25

Issued by the orchestrator on 2026-11-25. The human prefers fixing minor findings rather than deferring them.
- **Starting point:** HEAD dfeca3d plus the uncommitted infra/** and scripts/** diff of work order 66 (tracked diff sha256 b0bb0181…). Review-report-25 (APPROVE) is in docs/agent-runs/phase-15/review-report-25.md. Read it.
- **Only one agent runs at a time.**

## Fixes
1. **Finding 1, wording only.** In scripts/lib/stateful-gate.sh (header, :15-17, :47-48), the scripts/deploy.sh header (:33-37) and infra/terraform/README.md (:1077, :1483, and any other place that says the TTY check stops agents):
   - state that the terminal check refuses ordinary non-interactive callers only;
   - state that the controls are the human-written exact `stateful_deletions_approved` count plus the permission prompt, and that the human runs plan B in their own terminal by procedure.
   - Do not touch .claude/** (any guard hardening is factory-engineer's and is not part of this order).
2. **Finding 2.** In scripts/lib/neptune-load-only.sh (:155-156, :165), README:1202 and the workflow.tf outcome naming if needed:
   - the exit-6 PASS message must not claim the errors were logged. Say that a recorded load failed, that the loader requested its stored errors, and that the stream should be checked for the loader details or a "details unavailable" line.
   - Keep exit 0, and keep the run-manifest fields consistent. If you rename the outcome label, update the tftest and the lib tests.
3. **Finding 3.** Add S1 cases to scripts/tests/test-stateful-gate-lib.sh, each expected in stateful_deletions_or_replacements:
   - an `aws_neptune_cluster` `["delete"]`;
   - an `aws_dynamodb_table` `["create","delete"]`;
   - a deposed `["delete"]` entry.

   Then confirm by mutation that changing plan-summary.jq:40 to `select(is_replace)` fails the tests, and restore it byte-identical (cmp).
4. **Finding 4.** In stateful-gate.sh:44-45, require `^[1-9][0-9]{0,3}$` and compare as strings. Add tests for `010` vs 8, a 20-digit value, `0`, `+4`, ` 4` and `4.0`, all refused.

## Validation and limits
- bash -n, shellcheck, and terraform fmt -check/validate/test if Terraform changed. Then the new and affected tests, and `scripts/check.sh` once at the end with its exact summary.
- **The expected next plan must remain unchanged:** no stateful or destructive change at the defaults.
- Write only infra/** and scripts/**. No plan.sh, no apply, no AWS mutations, no commit. Never print credentials.
- Return the common report contract with the new `git diff HEAD -- infra scripts | sha256sum` and the sha256 of each new or changed untracked file.
