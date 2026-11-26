# Phase 15 work order 70: infra-engineer, review-26 comment fix

Issued by the orchestrator on 2026-11-25. The human prefers fixing minor findings.
- **Starting point:** HEAD dfeca3d plus the uncommitted WO66/WO68 diff (tracked sha256 df067df5…).
- **Fix (comments only):** reword scripts/lib/neptune-load-only.sh:12-13 and infra/terraform/tests/neptune_load_only.tftest.hcl:12 to say that the loader requests Neptune's stored loader errors and logs them, or a "details unavailable" line (as workflow.tf:222-224 does). Change no code and no assertions.
- **Validation:**
  - bash -n and shellcheck on the lib;
  - terraform fmt -check;
  - test-neptune-load-only-lib.sh and test-terraform-neptune-load-only.sh;
  - then scripts/check.sh once with its exact summary.
- **Limits:** write only these two files. No plan, apply, AWS mutation or commit.
- **Report:** the new `git diff HEAD -- infra scripts | sha256sum` (it should be unchanged, because both files are untracked) and the two files' new sha256 values.
