# Phase 15 review report 27: code-reviewer, plan A and the db.r8g.large plan B specification (work order 75, APPROVE with 2 minor)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.
- **Scope:** the uncommitted infra/** and scripts/** diff against HEAD 8157b54 (sha256 ab8aab87…, confirmed by the reviewer).
- **Reviewer checks:** fmt -check clean, bash -n clean, shellcheck info only (pre-existing SC1091).
- **Check evidence read:** check.log "RESULT PASS all 12 gates passed", the tftest 9/0 and the test script 22/0. The run started after the last file change.

VERDICT: APPROVE

## Verified
1. **Plan A is safe:**
   - the only non-comment change is `neptune_deletion_protection = false` (course.tfvars:233), used only at neptune.tf:92;
   - the instance class, identifier and instance are unchanged;
   - the expected counts are credible (change 11 = plan 10's 10 plus the cluster; replace 9; stateful deletions 0).
2. **Class validation:**
   - correct, and it doesn't affect serverless or cleanup_mode;
   - the variable has no other users;
   - the refusal test and mutation i bite. The scale-back test is weak but harmless.
3. **Plan B:**
   - exactly 4 stateful replacements by construction (everything derives from local.neptune_cluster_identifier);
   - the parameter group family is engine-based;
   - no class-dependent alarm;
   - the high-cost flag is expected (plan-summary.jq:50-51);
   - orderability and prices were accepted from the agent's evidence.
4. **README:**
   - the cost arithmetic checks out;
   - the load sizes match agent-report-101;
   - the loadParallelism reasoning matches the code and the AWS docs;
   - the scale-back path (in place, apply_immediately false, sun:08:30-09:30) is correct.
5. **Ownership:** clean.

## Findings (minor, owner infra-engineer)
1. **There is no high-cost signal for an in-place class increase (plan-summary.jq:56-61).** Uncommenting only `neptune_instance_class = "db.r8g.large"` gives an in-place instance update (about 3× the cost, plus a resize outage). The plan shows high-cost 0 and gate 6 passes, so a routine approval could apply it. This gap existed before the diff. Fix: flag an `instance_class` change on `aws_neptune_cluster_instance` in `high_cost_capacity_increases` (or a class-change list), with a test-plan-summary.sh case.
2. **A comment is wrong at C1 (neptune_load_only.tftest.hcl:445).** "because course.tfvars carries plan B's class" is not true until plan B. Fix: add "after step 2".

## Residual risks
- With apply_immediately false, plans before the maintenance window may show the scale-back again (UNVERIFIED).
- The plan B record's cost_bound_usd should reflect USD 6.62/day.
- OOM may persist (fallback x2g.large).
- The cluster is unprotected between plans A and B.
