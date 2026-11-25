# Phase 15 work order 58: infra-engineer, plan for the 10K rerun fix (prompt-only)

Issued by the orchestrator on 2026-11-25 after the human said "run the plan".

- **Preconditions (orchestrator):**
  - HEAD f945719, tree clean;
  - `git diff --diff-filter=M 54e82e8 f945719 -- infra scripts | sha256sum` = df64a53d80dd515723d8b50dc56ebdb1d0650baf52b3ed564c07d5c8691ffd83, equal to review-report-22;
  - deployed config sha256 b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd;
  - local image for f945719 present; the four plan environment variables present (checked by presence only).
- By committing f945719, the human signed off on the pipeline_timeout_minutes validation cap raise from 720 to 750.

## Task
Run exactly `scripts/plan.sh --env course` once. Write nothing to the repository. No apply, no deploy, no commit. Never print credentials, the client CIDR or the budget address.

## Expected plan (agent-reports 86, 87 and 89)
- Config object replaced: 02091909… → b5803b33….
- 9 task definitions replaced (image f945719).
- Updated in place: the state machine (NeptuneLoad command bound 4500 s, wait 3600, state timeout 4800, execution timeout 750 min), 6 services, 4 terraform_data.
- About 10 to add, 11-14 to change, 10 to destroy.
- None of these: a stateful change, an IAM content change, a change to cpu, memory or count, or a new recurring cost.

## Report
- Plan directory, plan.sha256 and the counts.
- Every replaced or updated resource, and any difference from the expected plan.
- Common report contract.
