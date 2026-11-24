# Deployment report: 20261124T041017Z-5960e0592a53 (Phase 15 deploy 3, course)

Author: deploy-engineer. Written 2026-11-24T04:27Z.

**Result: FAILED. Verification failed, then the automatic rollback completed but its own check failed on timing.**
- `scripts/deploy.sh` exited 61. `deployment.json` result: `ROLLBACK_FAILED`.
- The apply succeeded: `Apply complete! Resources: 9 added, 8 changed, 9 destroyed.`
- The full smoke test of 5960e05 failed 2 checks: X1, and H4:explain-api. `GET /v1/explain/{queryId}` returned 504 (application `errorCode TIMEOUT`, latency 2678 ms).
- The automatic rollback (`scripts/rollback.sh --from-deploy`) started 6 service-rollback executions, and all 6 SUCCEEDED. Its ECS-only verification then failed one check, `R4:query-worker:rollout primary rollout IN_PROGRESS`, and the script exited 61.
- query-worker reached steady state with rollout COMPLETED at 04:19:53Z. deploy.sh wrote `ROLLBACK_FAILED` at 04:19:45Z, 8 s earlier.
- At about 04:24Z deploy-engineer re-ran the same ECS-only smoke test that rollback.sh runs (restored SHA f8b4c93, 6 services). It passed 16/16.
- **Live now:** all 6 services are on `:15` (f8b4c93), one PRIMARY deployment each, rollout COMPLETED.
- **Mixed state:** the parts the apply changed outside the ECS services were not rolled back. These are the pipeline task definitions `:16`, the pipeline state machine and the EMR stage script. Terraform state also still names `:16` for the services. Details are in "Live state after rollback (drift)" below.

## Preflight (verified before execution)

| Check | Observed |
|---|---|
| Working tree | `git status --porcelain` empty (checked twice, the second time just before deploy.sh) |
| HEAD | 2850fbc76d53fae4cad53dccf5946def4ad96311, a child of C''. `git diff --stat 5960e05 HEAD` lists only `docs/agent-runs/phase-15/plan-approval-3.md` (7 insertions). deploy.sh gate 4 confirmed the same |
| Approved commit C'' | 5960e0592a53f09d8b1e6c93095a23f1956d546a. It is the approval record's `git_sha` and the plan metadata's `git_sha` and `image_tag` |
| Plan | `infra/terraform/.terraform/plans/course/20261124T040311Z-defaults`<br>- backend s3, variant defaults, tree_dirty false, placeholders false.<br>- Terraform 1.17.1, AWS provider 6.72.0, var file infra/terraform/environments/course.tfvars.<br>- Counts: add 0, change 11, destroy 0, replace 9.<br>- summary.json: no stateful actions, no high-cost creations or capacity increases, 3 IAM updates (pipeline_operator, pipeline_states, service_rollback_states).<br>- Resource types: 6 ecs_service, 9 ecs_task_definition, 3 iam_role_policy, 1 s3_object, 1 sfn_state_machine. This matches the expected contents |
| Plan checksum | `sha256sum plan.tfplan` = `plan.sha256` = metadata = approval record = f4b80cac35231e849291cbe00970f0f81bec651142f04d71fbd9ddd1bcde0637 |
| Approval record | `docs/agent-runs/phase-15/plan-approval-3.md` (committed in 2850fbc): environment course, region us-east-1, account_id 577638354140, cost_bound_usd 20, approved_by the human architect |
| Account / Region | 577638354140 / us-east-1.<br>- aws-mcp read-only principal: STS GetCallerIdentity.<br>- Deploy principal: deploy.sh gate 5 passed |
| Environment inputs | AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs (1 CIDR block, equal to the plan's, per gate 5), SCHOLARCHAIN_SMOKE_API_KEY and SCHOLARCHAIN_AWS_READONLY_PROFILE are set. No values were printed |
| Local image | `scholarchain-services:5960e0592a53f09d8b1e6c93095a23f1956d546a`, ID sha256:c8a37b3a5474931b23ec8c5f5d728c0f9c2bceda04d88b9df091f1464d0a543f |
| Stage script | `md5sum infra/emr/steps/scholarchain-stage.sh` = 793927c11a320e350fc170dd97ca47de (the plan's source_hash), 101676 bytes |
| Running executions | 0 RUNNING on `scholarchain-course-pipeline` and 0 on `scholarchain-course-service-rollback` (ListExecutions, statusFilter RUNNING, just before the deploy) |
| IAM before | GetRolePolicy statement counts: pipeline_operator 9, pipeline_states 19, service_rollback_states 11. Statement IDs and actions were captured |
| Stage object before | `s3://scholarchain-course-artifacts-577638354140/emr/steps/scholarchain-stage.sh`: ETag "7ecdbeecf6d34571d683a464b4c96198", VersionId 1kb4bU.LCeFjP8ENSkaZUlNVrgCWby95, 85945 bytes, SSE aws:kms, LastModified 2026-11-23T22:47:48Z |

## Execution

`scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261124T040311Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-3.md`

1. Gates 1 to 5 passed.
2. Pre-deployment state was recorded. Rollback target: `:15` for all 6 services, previous image tag f8b4c93.
3. The image was pushed to ECR: tag 5960e05..., digest sha256:c8a37b3a5474931b23ec8c5f5d728c0f9c2bceda04d88b9df091f1464d0a543f. This equals the local image ID.
4. Apply: `Apply complete! Resources: 9 added, 8 changed, 9 destroyed.`
   - 9 task definitions replaced (`:15` to `:16`).
   - 6 services modified.
   - `aws_s3_object.emr_stage` modified.
   - `aws_sfn_state_machine.pipeline` modified.
   - No `Modifying` line for the 3 IAM role policies. Their deferred documents were read, and they were no-ops (confirmed below).
5. Services reached steady state on `:16`. deployed-images.json was written with no errors.
6. Smoke test: 2 checks failed (X1, H4:explain-api). The other checks passed: R1 to R4, S1 to S6, H1 to H3, Q1, Q2, E1, I1, I2, ERR, and H4 for query-api, jobs-api and evidence-api.
7. Rollback gate: deploy.sh wrote `VERIFICATION_FAILED` and called rollback.sh `--from-deploy 20261124T041017Z-5960e0592a53`.
   - rollback.sh passed its target-family, authorization, account and target-revision gates.
   - It started 6 service-rollback executions, 04:15:35Z to 04:16:07Z. All 6 SUCCEEDED.
   - `ecs wait services-stable` returned for all 6 services.
   - Its ECS-only smoke test then failed `R4:query-worker:rollout` (IN_PROGRESS). rollback.sh exited 61, and deploy.sh wrote `ROLLBACK_FAILED` and exited 61.

## Deployed revisions and image digests

| Item | Value |
|---|---|
| Image (ECR) | 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:c8a37b3a5474931b23ec8c5f5d728c0f9c2bceda04d88b9df091f1464d0a543f (tag 5960e0592a53f09d8b1e6c93095a23f1956d546a) |
| Image scan | COMPLETE: CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8 |
| Task definitions created | Revision 16 of scholarchain-course-{evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker, pipeline-embed-enqueue, pipeline-embed-work, pipeline-storage-loader}, all on services:5960e05 (smoke R3) |
| During verification (04:14Z) | The 5 running services ran `:16` tasks reporting digest sha256:c8a37b3a... (deployed-images.json). graph-api: desired 0 |
| After rollback (live now) | All 6 services on `:15` (image f8b4c93, digest sha256:c0a90c56... per the deploy 2 record). One PRIMARY deployment each, rollout COMPLETED, running 1/1 (graph-api 0/0). query-worker completed last, at 04:19:53Z |

### Post-deploy checks requested in the work order (read-only, aws-mcp)

1. **Pipeline state machine heap argument: UNVERIFIED live.**
   - The read-only principal cannot read the definition. DescribeStateMachine without `includedData` fails with KmsAccessDeniedException: kms:Decrypt on key d1e38f78-... is denied to `user/ScholarChain-READONLY`.
   - With `includedData=METADATA_ONLY` the call returns status ACTIVE, revisionId 1afcca80-c2e8-449b-b7f2-467e07aa0b08, and definition `{}`, so no heap argument can be checked.
   - The plan text cannot settle it either. It shows the old line `'--jvm-max-heap', '10g'` as removed, and the new definition is known only after apply.
   - Indirect evidence:
     - apply.log has `aws_sfn_state_machine.pipeline: Modifications complete`.
     - At 5960e05, workflow.tf line 689 renders `'--jvm-max-heap', '${local.er_jvm_max_heap_gib}g'`, with `er_jvm_max_heap_gib = lookup(var.er_jvm_max_heap_gib_by_input, var.pipeline_input, 0)`.
     - Its default for `10k` is 6, and outputs.json `pipeline_config.input` is `10k`. So the source implies `'6g'` and no `'10g'`. This is not confirmed against the live definition.
2. **IAM role policies: no change.**
   - GetRolePolicy after the deploy: pipeline_operator 9, pipeline_states 19, service_rollback_states 11 statements.
   - Compared with the pre-deploy capture: no Sid added or removed, no action set changed, and no statement with Principal, NotPrincipal or NotAction.
   - apply.log shows no modification of these 3 resources.
3. **Stage script object: updated, but the ETag cannot be compared with the MD5.**
   - Before: ETag "7ecdbeecf6d34571d683a464b4c96198", VersionId 1kb4bU.LCeFjP8ENSkaZUlNVrgCWby95, 85945 bytes.
   - After: ETag "c246ebe00f1a2fb9c4f9d041cfe26133", VersionId rW4DTjNLrQel.nYwm.4ZCnj6n7.y4__u, 101676 bytes, LastModified 2026-11-24T04:10:32Z, SSE aws:kms (key d1e38f78-...).
   - The ETag is **not** an MD5 under SSE-KMS. It does not equal 793927c11a320e350fc170dd97ca47de, and the earlier ETag 7ecdbeec... did not equal the f8b4c93 file's MD5 076be19e... either.
   - Indirect match: the new ContentLength 101676 equals the size of the file at 5960e05, and the old 85945 equals the size at f8b4c93.
4. **Neptune, alarms and queues:** see the next section.

## Smoke test

Full smoke test of 5960e05 (smoke-test.json, checkedAt 2026-11-24T04:15:21Z): **2 failures.**

| Check | Result |
|---|---|
| X1 | FAIL: `GET /v1/explain/{queryId} -> 504; plan null within graphLimit 100, vectorLimit 50, maxPathDepth 6` |
| H4:explain-api | FAIL: `GET /v1/explain/{id} served 504` |
| All others | PASS. This includes Q1 (qry-805b4473-4726-4246-94d6-1679dfd154f5, 200, not abstained), Q2 (5 claims, 5 citing evidence), E1 (200 with provenance), I1 (idempotent replay, same answer hash), I2 (409), ERR (400) and H3 (all targets healthy) |

Diagnosis (read-only, CloudWatch Logs `/scholarchain/course/ecs/explain-api`). This is evidence only, not a root cause:
- At 04:15:20.247Z explain-api logged `route /v1/explain/{queryId}`, `status 504`, `latencyMs 2678`, `errorCode TIMEOUT`, `principal smoke-test`. It was the first explain request served by the `:16` task, which had warmed up at 04:11:32Z (warmup_completed, elapsedMs 5594, all steps OK).
- Deploy 2's smoke explain call (2026-11-24T00:08:05Z, f8b4c93) returned 200 in 1944 ms.
- `git diff --stat f8b4c93 5960e05 -- modules prompts infra/config` is empty. The application code, prompts and runtime configuration are identical to the release that passed. Only the image build differs (digest c8a37b3a... versus c0a90c56...).
- The evidence is consistent with an explain-path latency close to an internal time limit. That is not established. Diagnosis belongs to incident-responder, and any code or config change to service-engineer, rag-engineer or storage-engineer.

Rollback verification by rollback.sh (04:19Z): 15 PASS, 1 FAIL (`R4:query-worker:rollout primary rollout IN_PROGRESS`).

Re-verification by deploy-engineer, after query-worker completed:
`scripts/smoke-test.sh --env course --expect-sha f8b4c9315562a4cf66d093554180d92b13119f71 --ecs-only --cluster scholarchain-course-cluster --services query-api,query-worker,evidence-api,explain-api,jobs-api,graph-api`
Result: `RESULT PASS deployed revision f8b4c9315562a4cf66d093554180d92b13119f71 verified in course`, 16 checks, 16 PASS. These are revision checks only. The HTTP checks (including X1) were **not** re-run against the restored revision. Re-running them would need an outputs file whose image_tag is f8b4c93, and the only one is deploy 2's committed evidence, which deploy-engineer did not overwrite.

## Health and alarms (read-only, about 04:21Z)

- CloudWatch: 19 `scholarchain-course` alarms, 0 not OK.
- SQS: embedding, embedding-dlq, query-job and query-job-dlq all have 0 visible, 0 in flight and 0 delayed messages.
- Neptune: cluster scholarchain-course-graph available (1.4.8.1). Instance scholarchain-course-graph-0 available, db.t4g.medium, not publicly accessible.
- Step Functions: 0 RUNNING pipeline executions. The 6 rollback executions `rollback-<service>-20261124T0415..Z` all SUCCEEDED.
- ECS: the 6 services are steady on `:15`. Events show steady states between 04:16:55Z and 04:19:53Z.

## Rollback

- Policy followed: the automatic rollback of this failed in-progress deployment, through `scripts/rollback.sh --from-deploy`, invoked by deploy.sh. deploy-engineer ran no other mutation.
- Outcome: the services are restored to `:15` (f8b4c93) and verified at the ECS level (16/16). The script's verdict is FAIL (exit 61) because it ran the rollout check before query-worker's ECS rollout finished. `ecs wait services-stable` returned while query-worker's rolloutState was still IN_PROGRESS.
- Script defect routed to infra-engineer: rollback.sh's wait step does not wait for `rolloutState == COMPLETED`, but its smoke test requires it. deploy.sh already has a similar wait for desired counts.

### Live state after rollback (drift; not reverted by rollback.sh, which only touches ECS services)

| Resource | Live | Terraform state |
|---|---|---|
| 6 ECS services | `:15` (f8b4c93) | `:16` (5960e05) |
| Task definitions `:16` (9 families) | ACTIVE, image 5960e05 | `:16` |
| Pipeline task definitions used by the pipeline state machine | `:16`, image 5960e05 (pipeline_task_definition_arns in outputs.json) | same |
| `aws_sfn_state_machine.pipeline` | Updated by the apply (revision 1afcca80-...). Expected ER heap 6g per source, UNVERIFIED live | same |
| `emr/steps/scholarchain-stage.sh` | New script, 101676 bytes, VersionId rW4DTjNLrQel.nYwm.4ZCnj6n7.y4__u | same |
| IAM role policies | Unchanged | Unchanged |

So a bounded pipeline run started now would use the 5960e05 pipeline tasks, the new stage script and the updated state machine. The runtime APIs serve f8b4c93. The application code is identical between the two commits. The next deployment needs a reviewed re-plan and new approval (plan.sh, human approval, deploy.sh), because this plan is now applied and stale.

## Evidence (this directory)

| File | sha256 |
|---|---|
| apply.log | e8f2a000db6f0e3676ab4d8ba8550e9d4ee56dc56e1cad0cc7a8ca697cb50f64 |
| deployed-images.json | fc2e47d3ceffdcf2d242ac91d985cfe1b21a35a930e3eb735ba2291cdf3e3621 |
| deployment.json (result ROLLBACK_FAILED) | 1d1607c4c0a9ff6e88c5ff51dee3bbce36f1869ff44bf6f13bb63c2519f24780 |
| outputs.json | c551d98625ce71b12dc3295e620d05ed5c2f347c4261a543a8b33053f602c35c |
| pre-deploy-state.json | ca93bdedba5c63ab489f48f9330e88a55600527dd90c6f93c1eaae01e149c04b |
| prior-outputs.err (empty) | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 |
| smoke-test.json (full smoke of 5960e05; 2 failures) | e586454b838c108263dba16399c59085d86d9f0196f80b8ea85f63be18a4f666 |
| deployment-report.md | this file |

rollback.sh's own ECS-only smoke output, and deploy-engineer's re-verification, are not written to files by the script. They are quoted above from the console output.

## Notes

- The read-only principal lacks kms:Decrypt on the data key, so the state machine definition cannot be inspected through aws-mcp. Verifying the heap argument needs a principal with that permission (human), or an infra-engineer change to the read-only inspection path. Changing that principal is a security change and needs human approval.
- The deploy cost is negligible and within the USD 20 bound: 9 new task definition revisions, 1 S3 object version and 1 ECR image. No new billable capacity.
