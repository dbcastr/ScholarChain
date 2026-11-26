# Phase 15 agent report 103: infra-engineer, review-27 minor findings fixed (work order 76); check.sh G5 failed on a timing-dependent storage test

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.
- **Orchestrator verification:**
  - `git diff HEAD -- infra scripts | sha256sum` = 985fbbeae743427221a46701ff6b596cae165e20deaacc932d00fe525de11a76;
  - `git diff HEAD --stat -- modules` is empty;
  - check log target/check/20261126T015108Z-8157b5427a17: G5 failed in LoaderScaleSuite ("BoundedParallel: no element starts after a stop result…", LoaderScaleSuite.scala:653, `assert(started.get < 20 + 2 * 4 + 1)` failed with 31). The test sleeps 1 ms per element with 4 workers, so the bound depends on scheduling.

STATUS: BLOCKED-ON storage-engineer (flaky test) or a check.sh rerun; the infra work is complete
OWNER: infra-engineer

## Fixes
1. **Finding 1:** scripts/lib/plan-summary.jq has a new list `instance_class_changes`: `aws_neptune_cluster_instance` with actions exactly `["update"]` and a differing `instance_class`, as `{address, attribute, before, after}`.
   - plan.sh prints `high-cost instance class changes (in place; the writer restarts): N` and one line per entry.
   - It is a separate list (both directions, because jq cannot rank classes, so a scale-back is not called an increase). Replacements are not listed, since they are already high-cost creations.
   - No deploy.sh change and no new gate (a review signal; cost is carried by cost_bound_usd). The stateful-deletion filter is byte-identical.
   - test-plan-summary.sh 15/0 with new cases:
     - an increase listed with exact values;
     - the exact list (increase plus scale-back);
     - a no-class update not listed;
     - a create not listed;
     - the plan.sh line printed.
   - Mutations: (a) no filter fails 3; (b) `$a != null` fails 2; (c) creations included fails 2. Restored, with the sha256 verified.
   - **The plan A expectation is unchanged** apart from the new line "…: 0". The scale-back plan will show 1 entry, and plan B shows 0 plus its 1 high-cost creation (README updated).
2. **Finding 2:** the tftest comment at :445-446 now says plan B's class is in course.tfvars only after step 2.
- A comment in test-stateful-gate-lib.sh was updated (the jq line reference 40 → 51), and scripts/README.md describes the new cases.

## Validation
- bash -n and shellcheck -x on 3 scripts: OK. terraform fmt -check: OK.
- Tests: test-plan-summary 15/0, test-stateful-gate-lib 44/0, test-terraform-neptune-load-only 22/0.
- **scripts/check.sh:** `==> [check] RESULT FAIL 1 gate(s) failed (see target/check/20261126T015108Z-8157b5427a17/check.log)`. Only G5 failed (630 s: the LoaderScaleSuite timing assertion, 1 of 20). G1-G4 and G6-G12 passed (G9 1013 s).
