# Phase 15 review report 13: code-reviewer, work order 19 change set (dashboard repair after deploy 1)

Archived by the orchestrator on 2026-11-23, condensed from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: read-only review of the uncommitted infra/** and scripts/** changes against HEAD 75ef1bb (author's report: agent-report-44).
COMMANDS RUN:
- git diff on every changed file; full reads of both new files and the related .tf, test and check files;
- apply.log and deployment-report.md; the G9 dashboard section of check.log;
- `bash -n` and `shellcheck -x` on the new script (clean); `terraform fmt -check -recursive` (clean).
- The guard refused one command ending `; echo rc=$?`; it was not retried, and the two checks were run separately.
TEST RESULTS: not run (not on the reviewer's allowlist). Observed in the author's check.log, lines 2735-2747: T1 "1 passed, 0 failed"; all 5 mutations fail with exit 1; "test-terraform-dashboard: 7 passed, 0 failed"; G9 PASS.

VERDICT: APPROVE (no critical or major findings; 2 minor)

FINDINGS:
1. minor | infra/terraform/tests/dashboard_body.tftest.hcl:20-22 and 109-116
   - The comment and error_message say widget 11 has one RunningTaskCount row and one DesiredTaskCount row per service. The assertion checks only the row count (2 × scaled services) and the title. Two RunningTaskCount rows, or rows naming the wrong service, would pass.
   - The PutDashboard defect class is fully covered.
   - Fix: assert the metric names and services per row, or reword the comment.
   - Owner: infra-engineer.
2. minor (pre-existing) | scripts/check.sh:33-41
   - The G9 header lists only 4 test-terraform tests as not fully offline. dashboard, ingress, scaling, passrole and course-inputs are missing.
   - Documentation drift only. Owner: infra-engineer.

VERIFIED:
- **F1:** `concat([], [...]...)` gives exactly 4 rows (query-api running and desired, then graph-api running and desired). Each row has 6 strings and a final label object. The order is stable because `local.scaled_services` is a constant list (autoscaling.tf:55). The empty and one-element cases are safe. The fix matches the 56 errors at widgets/11/metrics/0..27.
- **F2:**
  - The SEARCH syntax, schema braces, MetricName quoting, statistic names, HCL and JSON escaping, and `$${LABEL}` → `${LABEL}` are correct.
  - Ids and yAxis are unchanged, and the statistics match the old SUM/AVG/MAX.
  - The series set is the same as `SCHEMA ... GROUP BY`.
  - The documentation quote was not checked (no documentation tool). The change is safe either way.
- **Test:**
  - It asserts on `jsondecode(dashboard_body)`, the exact PutDashboard input. The mocks fill only dimension strings, so they cannot hide a structural defect.
  - Mutation a reproduces the deploy-1 code exactly and fails closed through `try()`. Mutations b-e check their own edit and expect specific messages.
  - The assertions are strong. The script follows the existing pattern and runs in G9 through the glob.
- **Sweep:** all 12 widgets checked by hand (grid, overlap, region, view, period, stat, row shape, rendering keys, text widget). Nothing else PutDashboard would refuse.
- **Deploy 2 estimate:** plausible.
  - Replace 9 task definitions.
  - Change about 11: 6 services, the state machine, the dashboard, pipeline_states, service_rollback_states, pipeline_operator.
  - No add or destroy.
- **IAM, supporting evidence:** in deploy 1, both policy data sources finished their reads (apply.log lines 100 and 104) long before the dashboard error, yet no "Modifying" line appeared. This is consistent with the apply-time re-plan finding no difference from live. It supports "no effective change" and weakens the UNVERIFIED permission concern for a pipeline run. It is still an inference until the clean-tree plan.
- **Docs:** the README rows and comment lists match.

RISKS:
- The test encodes the documented schema, not the service validator.
- F2 has not been viewed on a live dashboard.
- The deploy-2 counts are unverified.

NEXT GATE: route the minor findings (fix now or defer, the human's choice); human commit; clean-tree plan, with widget 11 nesting checked in the plan text; plan approval.
