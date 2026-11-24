# Phase 15 agent report 53: deploy-engineer, deploy 3 (ROLLBACK_FAILED: the smoke test failed and the automatic rollback restored the services)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Evidence (uncommitted when this report was archived):
  - reports/deployments/20261124T041017Z-5960e0592a53/: deployment-report.md, apply.log, deployed-images.json, deployment.json, outputs.json, pre-deploy-state.json, prior-outputs.err, smoke-test.json;
  - reports/releases/20261124T041017Z-5960e0592a53.md.
- Orchestrator verification (read-only):
  - deployment.json: result ROLLBACK_FAILED, gitSha 5960e05…, headSha 2850fbc…, planSha256 f4b80cac…, recordedAt 04:19:45Z;
  - smoke-test.json: X1 failed ("GET /v1/explain/{queryId} -> 504; plan null within graphLimit 100, vectorLimit 50, maxPathDepth 6") and H4:explain-api failed ("served 504"). The other checks passed.

STATUS: FAILED
OWNER: deploy-engineer
WORK ORDER: /deploy, Phase 15 deploy 3: C'' 5960e05, plan f4b80cac…, approval docs/agent-runs/phase-15/plan-approval-3.md.

## Sequence
1. **Preflight** passed:
   - clean tree; HEAD 2850fbc = C'' plus the approval record only;
   - the checksum agrees across the plan, metadata and record;
   - 0 RUNNING executions.
2. **deploy.sh:** the apply succeeded. The image 5960e05 was pushed with digest sha256:c8a37b3a…, equal to the local image ID. Revision :16 was created for 9 families.
3. **Smoke test of 5960e05:** 2 failures.
   - X1 and H4:explain-api: 504, errorCode TIMEOUT, 2678 ms. The explain-api log line is at 04:15:20.247Z.
   - Passing: R1-R4, the scan (CRITICAL 0), S1-S6, H1-H3, Q1, Q2, E1, I1, I2, ERR, and H4 for query, jobs and evidence.
4. **Automatic rollback** (deploy.sh → rollback.sh --from-deploy):
   - 6 rollback executions SUCCEEDED, and the services were restored to :15 (f8b4c93).
   - rollback.sh's ECS-only check failed on `R4:query-worker:rollout IN_PROGRESS`, so deploy.sh recorded ROLLBACK_FAILED at 04:19:45Z. query-worker's rollout completed at 04:19:53Z, 8 s later. deploy.sh exited 61.
5. **deploy-engineer's ECS-only re-verification** of f8b4c93: 16/16 PASS. The HTTP checks (X1 included) were not re-run against f8b4c93.

## Post-deploy checks
- **State machine heap argument: UNVERIFIED live.** DescribeStateMachine is refused with KmsAccessDeniedException, and METADATA_ONLY returns definition "{}".
  - apply.log shows "aws_sfn_state_machine.pipeline: Modifications complete", so '6g' is expected from the configuration.
- **IAM:** the 3 role policies are unchanged (9/19/11 statements, the same Sids and actions, no Principal, NotPrincipal or NotAction). No Modifying line in apply.log.
- **Stage script object:** a new version (VersionId rW4DTjNL…, 101676 bytes, the size of the file at 5960e05, LastModified 04:10:32Z). The ETag is not an MD5 under SSE-KMS.
- **Health:** Neptune available; 19 alarms OK; queues and DLQs 0.

## State now
- **Mixed.**
  - The 6 services run :15 (f8b4c93).
  - The pipeline side runs 5960e05: pipeline task definitions :16, the state machine, and the EMR stage script.
  - Terraform state records :16 for the services (drift).
- `git diff f8b4c93 5960e05 -- modules prompts infra/config` is empty, so the application code is identical between the two revisions.

ASSUMPTION: the explain 504 is latency close to a time limit, not a code change. Deploy 2's explain returned 200 in 1944 ms. This one timed out at 2678 ms on the first explain request after warmup. Not a root cause.

RISKS:
- The explain path may intermittently 504, including on f8b4c93 (its HTTP path was not re-verified).
- The applied plan is stale.
- A broad FilterLogEvents task (32051ca8-…) never returned.

BLOCKED-ON OWNER:
- infra-engineer: rollback.sh waits with `ecs wait services-stable`, but its smoke test requires rolloutState COMPLETED, which caused the false ROLLBACK_FAILED.
- incident-responder: diagnose the explain 504, and the mixed state and drift.
- human: whether the read-only principal needs kms:Decrypt for state machine definitions (a security change).

NEXT GATE: human review; commit the evidence; diagnose the explain 504; decide fix-forward (re-plan and redeploy).
