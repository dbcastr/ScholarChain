# Phase 17 correction 02: line citation in repair-01

Recorded by the orchestrator on 2026-11-28. Source: agent-report-05, RISKS.

`repair-01.md` ("Orchestrator check of finding 2") cites `cleanup-mode-plan.log` lines 1157 and 1318 as the grant. **Line 1157 is not the grant.** It sits in `data.aws_iam_policy_document.emr_ec2`, whose old policy already held `ListBootstrapActions`. Only line 1318, in the experiment_operator data source with its header at 1264, shows the grant. The conclusion of the check does not change: the grant was planned at line 1318 and applied according to `cleanup-mode-apply.log:88-89`.

Second note from the same report: review-report-01 says `git diff --stat a0acffc 7533bfb -- infra` changes only `infra/terraform/README.md`. deploy-engineer found no differing infra file at all. Either way the `.tf` files are identical, so the conclusion stands. code-reviewer re-checks this in review-report-02.

`repair-01.md` is left unchanged because evidence is append-only.
