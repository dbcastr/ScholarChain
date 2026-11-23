# Phase 15 work order 19: infra-engineer, dashboard repair after deploy 1 (fix forward)

Issued by the orchestrator on 2026-11-23. The human chose option (a), fix forward, after deploy 1 ended APPLY_FAILED (agent-report-43; reports/deployments/20261123T224734Z-cf94167280aa/).

## Defect
`aws_cloudwatch_dashboard.main` (infra/terraform/observability.tf:233) was refused by PutDashboard: `InvalidParameterInput`, 56 validation errors at `/widgets/11/properties/metrics/0..27`, "Should be array". Located by the orchestrator, not yet confirmed by the owner: the C1' "Autoscaled services" widget (observability.tf:221) wraps its rows in `flatten()`, which flattens every level. 2 services × 2 rows × 7 elements become 28 strings, but each entry must be an array of strings, optionally ending with one rendering-options object.

## Task (infra/** only)
1. Fix the widget so `metrics` is a list of rows, flattened one level only.
2. Sweep every dashboard widget, and any other CloudWatch JSON built in HCL (alarms with metric queries, if any), for the same class of defect. Check each widget body against the CloudWatch dashboard body structure: metric widgets, text widgets, `region`, `view`, `stat`, `period`, and any `annotations`, `yAxis` or `properties` keys used. Report what you checked. Cite the AWS documentation you relied on.
3. Add a test that fails on this defect: every entry of every metric widget's `metrics` is a list whose elements are strings, optionally followed by a final object. Use terraform test assertions on the rendered dashboard body or locals, or a script test over `terraform show -json` of the local-backend review plan, whichever fits the existing test layout. Mutation-check it: the test must fail on the current `flatten()` and pass after the fix.
4. Explain from the HCL what `aws_iam_role_policy.pipeline_states` and `aws_iam_role_policy.service_rollback_states` will change. Deploy 1 never applied them, and in plan 12c2b330 their content was known only after apply. The task definitions are now at revision :14, so say whether the next plan is expected to show a no-op content change for these two or a real statement change, and name any statement that differs. A read-only aws-mcp GetRolePolicy on the two live policies is allowed for this comparison.
5. State what the next S3-backend plan is expected to contain. The state now holds deploy 1's partial apply at image cf94167; the next commit has a new SHA and image tag. Estimate the expected add, change, destroy and replace counts and name the resources.

## Gates
- terraform fmt and validate, all tftests including the new one, and checkov (no new failures).
- The local-backend review plan, with its summary.
- Final `./scripts/check.sh`: report the check path, the 12 gate lines, and before-and-after tree hashes.
- No S3-backend plan, no apply, no commits. Do not edit reports/** or docs/agent-runs/**.

End with the common report contract, including HUMAN APPROVAL POINTS.
