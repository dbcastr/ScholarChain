# Phase 15 work order 76: infra-engineer, fix the two minor findings of review-report-27

Issued by the orchestrator on 2026-11-26. The human prefers fixing minor findings.
- **Starting point:** HEAD 8157b54 plus the uncommitted WO74 diff (tracked sha256 ab8aab87…). Read docs/agent-runs/phase-15/review-report-27.md.
- **Only one agent runs at a time.**

## Fixes
1. **Finding 1:** in scripts/lib/plan-summary.jq, flag an in-place `instance_class` change on `aws_neptune_cluster_instance` (an update whose before and after `instance_class` differ) as a high-cost capacity increase, or in a dedicated list that plan.sh prints next to the existing high-cost lines.
   - Make sure plan.sh's summary prints it and deploy.sh is unaffected, unless you judge that it should also need an explicit record field. If so, explain why. Do not add a new gate without a reason.
   - Do not change the stateful-deletion logic.
   - Add cases to scripts/tests/test-plan-summary.sh:
     - a class increase t4g → r8g flagged;
     - a no-class update not flagged;
     - a create still flagged as before.
   - Show by mutation that the new cases fail without the fix, then restore the code.
   - State whether the expected plan A summary changes. It should not: plan A has no instance change.
2. **Finding 2:** reword neptune_load_only.tftest.hcl:445 to say that course.tfvars carries plan B's class after step 2. Comment only.

## Validation and limits
- bash -n and shellcheck on the changed scripts, terraform fmt -check and the affected tests, then `scripts/check.sh` once with its exact summary.
- Write only infra/** and scripts/**. No plan.sh, apply, AWS mutation or commit.
- Report the new `git diff HEAD -- infra scripts | sha256sum`.
