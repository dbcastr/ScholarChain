# Phase 15 review report 25: code-reviewer, the load-only diagnostics mode and the graph-reset mechanism (work order 67, APPROVE with 4 minor)

Archived by the orchestrator on 2026-11-25, condensed from the reviewer's report.
- **Scope:** the uncommitted infra/** and scripts/** diff against HEAD dfeca3d (tracked diff sha256 b0bb0181…, confirmed by the reviewer) plus the 6 new files of agent-report-96.
- **Reviewer checks:** shellcheck -x (no findings) and terraform fmt -check (OK). No tests run (read-only).

VERDICT: APPROVE

## Verified
1. **Isolation:**
   - the load-only rule needs mode == "neptune-load-only" and a `run-*` graphRunId (workflow.tf:906); the pipeline rule needs `$.mode` absent (:625);
   - the NeptuneLoadOnly* states reach only each other or Fail states;
   - an older state machine refuses the input, and the script refuses earlier (exit 11) without the output.
2. **Inverse lock gate, fail-closed in both places:**
   - state machine: a missing item gives LockNotHeldByRun, and a read error gives Failed;
   - script: free or another holder gives exit 21, and a bad read gives 40;
   - the run directory cannot be injected (derived from graphRunId, which must equal the lock holder, or from the checked outputs);
   - the p15-10k-06 manifest's spark location equals the derived directory.
3. **Argument parity:**
   - same task definition, command, bounds and retry;
   - the planner and CSV code are unchanged f945719..dfeca3d, so the plan hash matches;
   - planner drift would end in CONFLICT, never a resubmission.
4. **IAM:**
   - ForAllValues on LeadingKeys is safe for GetItem-only on one table;
   - kms:Decrypt is limited by kms:ViaService;
   - the operator policy is unchanged at generation 1;
   - no Neptune reset permission anywhere.
5. **Script result logic:**
   - exit 0 for LOAD_FAILED_ERRORS_LOGGED and LOAD_COMPLETED;
   - 70 for inconsistent output, FAILED, TIMED_OUT or ABORTED; 71 for RUNNING;
   - record cross-refusals, manifest sha, expiry, descent from dfeca3d and execution-name checks hold;
   - evidence is written only under reports/deployments/pipeline-runs/.
6. **Task B:**
   - at the defaults, the identifier, protection, snapshot and log group names are byte-identical to HEAD;
   - the two-plan order is correct, with per-generation snapshot names;
   - nothing clears Neptune data.
7. **Gate 6:**
   - placed before the evidence, the image push and the apply;
   - reads the checksum-verified plan JSON through plan-summary.jq;
   - the stateful type list covers every stateful type in the root module;
   - routine plans are unaffected.
8. **Ownership:** only infra/** and scripts/**.

## Findings (all minor, owner infra-engineer)
1. **TTY check overstated (stateful-gate.sh:15-17, 47-48; deploy.sh header 33-37; README:1077, :1483).** An agent can run `script -qec 'scripts/deploy.sh …' /dev/null`: the guard unwraps `script -c` and allows deploy.sh for deploy-engineer, and the pty makes `[[ -t 0 ]]` true.
   - The real controls are the human-written exact count and the permission prompt (`script` matches no allow rule).
   - Fix: reword the docs and the lib header.
   - Optional constitutional hardening (factory-engineer): refuse deploy.sh under pty-allocating wrappers for agents.
2. **The PASS message can overclaim (neptune-load-only.sh:155-156, :165; README:1202; the outcome name).** Exit 6 with a failed detail call ("loader details of <id> unavailable") still prints "logged the stored Neptune loader errors". Fix: reword it to "requested its stored errors; check the stream for the details or a 'details unavailable' line". Keep exit 0.
3. **Gate 6's deletion detection is not mutation-tested (test-stateful-gate-lib.sh:67-82; test-plan-summary.sh).** Changing plan-summary.jq:40 to `select(is_replace)` passes all tests, yet a pure `["delete"]` (for example enable_neptune = false) or a deposed delete would pass gate 6. Fix: add cases for a Neptune cluster `["delete"]`, a DynamoDB `["create","delete"]` and a deposed `["delete"]`.
4. **The count compare is not exact (stateful-gate.sh:44-45).** `010` passes for 8 deletions (octal), and a 20-digit value wraps. Fix: require `^[1-9][0-9]{0,3}$` and compare as strings.

## Residual risks
- The pipeline_states inline policy size against the 10,240-character limit was not computed (the apply would show it).
- The Step Functions DynamoDB getItem, KMS-via-DynamoDB and Choice/Format behaviour have not been exercised live.
- Plan B deletes the old audit and slowquery log groups. The loader diagnostics persist in the pipeline-storage-loader group.
- The 88-minute default wait can outlast a 1-hour MFA session.
