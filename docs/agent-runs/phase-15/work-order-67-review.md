# Phase 15 work order 67: code-reviewer, review the load-only diagnostics mode and the graph-reset mechanism

Issued by the orchestrator on 2026-11-25 after agent-report-96.
- **Scope:** read-only review of the uncommitted infra/** and scripts/** diff against HEAD dfeca3d.
  - `git diff HEAD -- infra scripts | sha256sum` = b0bb0181e8ee7c212b9ad17889161a0ac6251af1a97d15bd422801be6b078265;
  - plus the 6 untracked new files listed in agent-report-96.
- **This is a security change.** It adds new IAM statements, and the new deploy.sh gate 6 changes when an agent may apply a plan.
- **Focus:**
  1. **Isolation:** can the load-only input reach any EMR or other stage, or can a pipeline input reach the load-only states? Is ValidateRunInput strict for both shapes, and does an older state machine refuse the new input?
  2. **Inverse lock gate:** in the state machine and in the script. Is it fail-closed on a missing item, another holder or a read error? Is the run directory derived and not injectable?
  3. **Argument parity:** does NeptuneLoadOnly pass exactly the pipeline's neptune-load arguments (same task definition, bound and retry), so the plan hash and claims match?
  4. **IAM least privilege:**
     - the pipeline_states GetItem with the LeadingKeys condition (is ForAllValues safe here, and is there no empty-set bypass?);
     - kms:Decrypt via DynamoDB;
     - no operator change.
  5. **Script result logic:**
     - exit 6 with LOAD_FAILED_ERRORS_LOGGED gives PASS, and every other state gives 70 or 71;
     - the approval-record gates (no `pipeline_run_approved`, manifest sha, expiry, descent from dfeca3d);
     - evidence written under reports/** only.
  6. **Task B:**
     - with the defaults, is the next plan free of any stateful or destructive change (the identifier, protection, snapshot and log group names unchanged at generation 1)?
     - is the two-plan procedure correct (deletion protection first; final snapshot naming per generation)?
     - does anything in the repository clear Neptune data?
  7. **deploy.sh gate 6 (stateful-gate.sh):**
     - correct detection of stateful deletions and replacements from the plan JSON;
     - the exact-count and TTY requirements;
     - no bypass and no false negative;
     - its effect on routine plans.
  8. **Test quality** (mutation-sensitive) and ownership (only infra/** and scripts/**).
- No sbt and no check.sh (the agent's check.sh passed: target/check/20261125T214125Z-dfeca3d4fa52). Read-only `terraform fmt -check` and `bash -n`/shellcheck are fine if your allowlist permits them.
- Return APPROVE or REQUEST_CHANGES with file:line findings and severities.
