# Phase 15 agent report 46: deploy-engineer, deploy 2 (SUCCEEDED)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Evidence: reports/deployments/20261124T000249Z-f8b4c9315562/ (deployment-report.md, apply.log, deployed-images.json, deployment.json, outputs.json, pre-deploy-state.json, smoke-test.json) and reports/releases/20261124T000249Z-f8b4c9315562.md.
- Orchestrator verification (read-only):
  - deployment.json: result SUCCEEDED, headSha 8ecbb5d, planSha256 e385e020…, account 577638354140, us-east-1;
  - smoke-test.json: 72 results, 72 passed, failures 0;
  - apply.log line 60: "Apply complete! Resources: 9 added, 8 changed, 9 destroyed."

STATUS: COMPLETE
OWNER: deploy-engineer
WORK ORDER: deploy 2, fix forward after deploy 1 APPLY_FAILED. Approved commit f8b4c9315562a4cf66d093554180d92b13119f71, plan sha256:e385e020e6271bd909e873e8d0c1ed1c1746f5260596911f7580ebe731011dfb, approval docs/agent-runs/phase-15/plan-aproval-2.md.

## Preflight
- HEAD 8ecbb5d354da8ad6650cd5f2f6f301fff231b9ee, a child of C' that changes only the approval record. The tree was clean.
- The checksum agrees across the file, plan.sha256, the metadata and the approval record. Plan metadata: tree_dirty false, s3, defaults, image_tag = git_sha.
- Account 577638354140 (STS and gate 5), us-east-1, course, cost bound USD 20.
- 0 RUNNING executions on the pipeline and service-rollback state machines, both before and after the deploy.

## Execution
- `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261123T235240Z-defaults --approval-record docs/agent-runs/phase-15/plan-aproval-2.md`: exit 0. It ran the full smoke test itself.
- Apply: 9 added, 8 changed, 9 destroyed.
  - The 9 task definitions were replaced (:14 -> :15).
  - Changed: 6 services, the pipeline state machine, and aws_cloudwatch_dashboard.main, which succeeded.
- The planned 11 changes became 8 at apply time. The 3 IAM role policies (pipeline_operator, pipeline_states, service_rollback_states) were computed at apply and found identical, so no IAM call was made: there are no "Modifying" lines. GetRolePolicy statement IDs were identical in order before and after: 9, 19 and 11. Deploy 1's concern about pipeline_states does not hold. Only the IDs were compared, not the bodies.

## Verification
- ECR f8b4c93 digest sha256:c0a90c568bcc2b7127deba8bf4120368401167fb8c000ed3063b2963c0c10842, pushed 2026-11-24T00:02:59Z. It equals the local image ID and every running task's digest.
- Scan: CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6 (the same as earlier releases).
- Services on :15, each with a single PRIMARY deployment, rollout COMPLETED: evidence-api, explain-api, jobs-api and query-api 1/1; query-worker 1/1; graph-api 0/0 by design. Pipeline task definitions storage-loader, embed-enqueue and embed-work at :15, ACTIVE.
- Dashboard scholarchain-course-overview: 12 widgets (was 9). Widget 11 was accepted.
- Neptune cluster scholarchain-course-graph (1.4.8.1) and instance scholarchain-course-graph-0 (db.t4g.medium, private): available.
- ALB targets healthy. 19 alarms OK.
- Smoke test 72/72:
  - R1-R4: image, scan, 9 task definitions, running revisions;
  - S1-S6: 8 DynamoDB tables with PITR, 8 public access blocks, 5 vector indexes, 4 queues, 2 state machines;
  - H1 401, H2 404, H3, H4;
  - Q1 200 (qry-8031797f-…, not abstained), Q2 5/5 claims cited;
  - E1 200 with provenance; X1 plan within bounds;
  - I1 idempotent replay, I2 409;
  - ERR 400.
- Final lines: "RESULT PASS deployed revision f8b4c93… verified in course" and "[deploy] RESULT PASS deployed f8b4c93… (HEAD 8ecbb5d…) to course (577638354140/us-east-1)".

## Rollback
None. Rollback target :14 (cf94167); the :14 revisions are kept ACTIVE by skip_destroy.

## Notes
- Guard refusals were each resolved by changing the agent's own command, without retrying a variant:
  - a grep with an escaped `|`, replaced by the Read tool;
  - an aws-mcp script that used `collections` without importing it, rewritten with a dict;
  - a bare `sha256sum *`, which named a gated script; the files were listed by name instead.
- Assumptions:
  - "No IAM call" is inferred from apply.log and the unchanged statement IDs.
  - Model IDs are from outputs.json: Haiku 4.5 for synthesis and verification, Titan embed v2.

RISKS:
- The applied plan is stale; do not reuse it.
- No post-deploy `scripts/plan.sh` has been run, so "no drift" is not proven.
- 4 HIGH image findings.

NEXT GATE: human review; commit the evidence (a bounded pipeline run needs outputs.json committed and its own approval record).
