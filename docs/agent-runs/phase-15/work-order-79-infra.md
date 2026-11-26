# Phase 15 work order 79: infra-engineer, review-28 test fix and an all-green check.sh

Issued by the orchestrator on 2026-11-26.
- **Starting point:** HEAD 8157b54 plus:
  - the uncommitted infra/** and scripts/** diff of work orders 74 and 76 (sha256 985fbbea…);
  - storage-engineer's test-only fix of the flaky LoaderScaleSuite (modules/storage diff sha256 38766414…, agent-report-104). Leave it untouched.
- **Only one agent runs at a time.**

## Fix
- **Review-report-28 finding** (docs/agent-runs/phase-15/review-report-28.md): in scripts/tests/test-plan-summary.sh, assert plan.sh's per-entry lines as well as the headings:
  - the `  - <address> instance_class <before> -> <after>` entry print (plan.sh:277);
  - the capacity-increase entry print (plan.sh:275).

  Make the assertions fail if the entry print were deleted. Show this by mutation, then restore the code.

## Validation and limits
- bash -n and shellcheck on the test, then the test itself.
- **`scripts/check.sh` once at the end, with its exact summary.** This run is the all-green evidence for the combined tree: infra, scripts and the storage test fix.
- Write only scripts/** (and infra/** if needed). No plan.sh, apply, AWS or commit.
- Report the new `git diff HEAD -- infra scripts | sha256sum` and the unchanged `git diff HEAD -- modules/storage | sha256sum`.
