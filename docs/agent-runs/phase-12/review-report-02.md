# Phase 12, review report 02: code-reviewer (re-review after repair 01)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 12 re-review after repair loop 01. Read-only, adversarial review of the complete diff (all untracked files under infra/** and scripts/**), the current plan summaries, and the agent's claims in agent-report-02.md.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- git status --porcelain --untracked-files=all; git ls-files reports
- Read of every changed file: all infra/terraform/*.tf, both tfvars files, README.md, both infra/emr scripts, and all six scripts plus scripts/lib/common.sh. Also read JobService.scala and the SqsMessageQueue SDK calls.
- grep on StableIds, build.sbt (how the image tag and job-jar names are built) and .gitignore
- jq on summary.json and metadata.json of 20261109T053217Z-defaults and 20261109T053516Z-all-toggles; cat on plan.sha256
- find -newer: no infra or script file is newer than the last plan
- grep of plan.txt for secret and e-mail patterns, and for UpdateService/PassRole
- One refusal: `git check-ignore` is not on the reviewer allowlist. I read .gitignore instead and did not retry.

TEST RESULTS: not run (reviewer is read-only). I relied on the orchestrator's observed shellcheck, bash -n, fmt -check and validate runs in repair-02.md and did not repeat them.

VALIDATION RESULTS:
- Plan counts match the plan files:
  - defaults: 255 add, 0 change, 0 destroy, 0 replace, 0 stateful deletions or replacements, 32 IAM, 0 high-cost; sha256 0500f821...cca2
  - all-toggles: 313 add, 0 replace, 0 stateful, 32 IAM, 21 high-cost (6 ECS services, standing EMR, ALB, NAT, 1 Neptune instance, 11 interface endpoints); sha256 dbf07344...a044
- Both plan metadata files record tree_dirty=true, backend=local and placeholder_email=true, so deploy.sh refuses them, as intended.
- No source file is newer than the plans, so both tfvars files passed the new validations in those plan runs.
- plan.txt has 0 matches for AKIA/ASIA, private keys, SecretString or e-mail addresses.
- IAM resource count checked by hand: 15 roles + 15 inline policies + 1 attachment + 1 instance profile = 32.

VERDICT: APPROVE
No critical or major finding remains. The minor and nit findings below should be routed to infra-engineer. None of them blocks the plan sign-off.

RESOLUTION TABLE (findings 1-12 from review 01)
| # | Status | Evidence |
|---|---|---|
| 1 | Resolved | data_lake.tf:134-153 now combines Null=false with StringNotEquals, so a request with no header is not denied. The explicit `--sse aws:kms --sse-kms-key-id` uploads are at run-bounded-pipeline.sh:256-257 and scholarchain-stage.sh:81. The key reaches the stage script through pipeline.env (emr.tf:80; the script requires it at :69) and the scripts through outputs.tf:90. The roles have kms GenerateDataKey/Decrypt through s3. |
| 2 | Resolved | common.sh:147-166 together with deploy.sh:95-115 and run-bounded-pipeline.sh:192-193. Reasoned case, HEAD = C + record commit: C is an ancestor; the record is tracked, unmodified and under docs/agent-runs/; `git diff --name-only --no-renames C HEAD` lists only the record, so it passes. Bypasses checked: (a) a record commit that also touches other files lists those files, so exit 21; (b) a merge commit is judged on its tree, so it passes only if the tree equals C plus the record (correct); (c) a rename shows both paths with --no-renames, so it is refused; (d) a record outside docs/agent-runs/ is refused at :156; (e) a plan from a dirty tree is refused by deploy.sh:93, and `terraform.tfvars`/`*.auto.tfvars` are not gitignored, so they make the tree dirty. Residual nit N2 below. |
| 3 | Resolved | iam.tf:116-175 and 259-284. Grants are per action and per queue, and both query-api and query-worker now cover the DLQ. They match the four SDK calls in SqsMessageQueue.scala:83/118/142/162. |
| 4 | Resolved | smoke-test.sh:194-195 uses `job-smoke-<epoch>`, which matches StableIds.scala:669. JobService.scala:31-40 returns 404 for a well-formed unknown ID. |
| 5 | Partially resolved (residual accepted) | rollback.sh:90-102 and 139-144 add a VERIFICATION_FAILED record under 2 hours old and a live ECS check, and the approval path is bound to the state-file checksum. It can still be bypassed at script level: --state-file may be any path, and deployment.json is a self-attested local file. Someone who can write two JSON files can claim VERIFICATION_FAILED with gitSha set to the live tag and roll a healthy service back to any ACTIVE revision of the stack's families. Capacity cannot change. Any locally written attestation has this property; the real controls are the `ask` prompt and the guard's operator binding on rollback.sh. Recommend stating this in the rollback.sh header. Not blocking. |
| 6 | Resolved | deploy.sh:148-164. An output failure exits 30. Empty outputs are accepted only when the plan only creates. A non-empty state must contain all five outputs. |
| 7 | Resolved | emr.tf:92-100 and 151-161 pin the standing cluster to var.emr_standing_code_version (validated at variables.tf:379-388; required when enable_emr, locals.tf:258-261). The README explains the replacement, and the all-toggles plan shows 0 replacements. |
| 8 | Resolved | iam.tf:889-904: release_deployer no longer has ecs:UpdateService. The service-rollback state machine (workflow.tf:374-417) fixes Cluster and accepts only Service and TaskDefinition, so DesiredCount, network and capacity fields cannot be set. Its role (iam.tf:1025-1040) scopes UpdateService to service/<cluster>/* with ArnEquals ecs:cluster and ArnLike ecs:task-definition `<prefix>-*:*`. rollback.sh can run under release_deployer: it needs describe-task-definition, describe-services, list-tasks and describe-tasks within the cluster, and Start/DescribeExecution. The missing iam:PassRole is UNVERIFIED (U2). |
| 9 | Resolved (UNVERIFIED runtime behaviour, U1) | iam.tf:707-740: a ResourceTag condition, and PassRole split with iam:PassedToService elasticmapreduce.amazonaws.com* and ec2.amazonaws.com*, as AmazonEMRFullAccessPolicy_v2 does. pipeline_operator ObserveClusters is now tag-conditioned (iam.tf:962-971). |
| 10 | Resolved | run-bounded-pipeline.sh:56-82. The file is parsed, never sourced. Names must match SCHOLARCHAIN_[A-Z0-9_]+, and values must be single-quoted, double-quoted without $, backtick or backslash, or bare text. `export "NAME=value"` does not evaluate anything. No shell-evaluation path remains. AWS_* names cannot be overridden, and AWS_CONFIG_FILE/credentials point to /dev/null before parsing. Residual nit N3. |
| 11 | Resolved | cleanup.sh:121-136 counts all versions with list-object-versions. --var-file is at :57-61. The X2 gate at :178-185 refuses any delete or replace. Every cleanup_mode-dependent attribute updates in place (force_destroy, deletion_protection, deletion_window_in_days, recovery_window_in_days, final_snapshot_identifier, force_delete), so the gate does not misfire on a matching variable set. |
| 12 | Resolved | variables.tf:221-238 (at most 8 canonical blocks, each /16 or narrower; 203.0.113.0/24 passes), :283/:294 (DynamoDB 1-1000), :421-466 (tasks 1-4, cpu 256/512/1024, memory 512-4096 in steps of 512). Residual nit N4. |

Review-01 UNVERIFIED items:
- Lifecycle overlap: rules collapsed into one per bucket (data_lake.tf:85-101, 226-245).
- Neptune egress: added, TCP 443 to the S3 prefix list only (network.tf:391-398). The S3 endpoint is on the data route table (network.tf:147).
- EMR local-disk KMS: the statement is added (iam.tf:630-634).
- rds trust: the documented rationale is accepted (iam.tf:422-439).
- Alarm cost: the README table is corrected (README.md:125-136), and the totals add up to USD 1.40-6.90.

NEW FINDINGS (severity | file:line | failure scenario | impact | owner)

1. minor | scripts/run-bounded-pipeline.sh:211-226 (code version taken from the record at :192)
- Failure scenario: the human runs `sbt packageJobs` at commit B, then commits code changes as C without rebuilding. target/ is gitignored, so the tree is still clean. The script uploads B's jars to releases/<C>/. The EMR stages then run them with `--code-version C` (scholarchain-stage.sh), and every stage record and job output claims C.
- Why the script cannot catch it: jar names are `scholarchain-<name>-<version>.jar` (build.sbt:332) with no SHA, and nothing ties the jar to C. Contrast the services image, which sbt tags `<sha>` or `<sha>-dirty` (build.sbt:598-599).
- Impact: wrong provenance for every pipeline output (CLAUDE.md definition of done, item 3). The run manifest records jar checksums but not that the jars were built from C.
- Fix options: refuse jars whose mtime is older than C's commit time. Better, have packageJobs embed the Git SHA in the jar or a sidecar file and check it; that part is a build-engineer change routed separately.
- Owner: infra-engineer

2. minor | infra/terraform/README.md:63-67 (also scripts/run-bounded-pipeline.sh:25-28; evidence directory created at scripts/deploy.sh:130-131)
- Failure scenario: the README says one record may also approve a pipeline run (`pipeline_run_approved: true`). deploy.sh writes its evidence to reports/deployments/<id>/, which is tracked-directory content and not gitignored. That evidence is untracked, so run-bounded-pipeline.sh exits 20 (dirty tree). If the human commits the evidence (commit E), `git diff C..E` lists reports/deployments/... and sc_require_approved_commit exits 21.
- The `--outputs-file` the pipeline needs normally comes from that same evidence directory, which makes this worse.
- Impact: the documented combined flow can never pass. It fails closed. The workaround is a new record with git_sha = E, committed alone, but that is undocumented and contradicts "git_sha (= C)".
- Fix: document the separate pipeline approval, with git_sha set to the latest commit that includes the deployment evidence, and the outputs file location.
- Owner: infra-engineer

3. nit | scripts/lib/common.sh:113-132
- sc_require_tracked_file and sc_repo_relpath accept a committed symlink as the approval record. git compares only the link target, so the content read by sc_record_field can change after commit without git noticing. This needs a human to commit a symlink.
- Fix: refuse `-L "$path"`, and compare git's stored blob (`git cat-file -p HEAD:<rel>`) instead of the working file.
- Owner: infra-engineer

4. nit | scripts/run-bounded-pipeline.sh:130-132
- Local mode refuses only the literal `s3://`. A value such as `s3a://bucket/x` or an https endpoint in the env file or config passes.
- With credentials removed, an anonymous or unsigned request is still possible, so "no cloud calls, guaranteed" (header :12) is overstated.
- Fix: refuse `s3a://`, `s3n://` and `https://` too, or soften the claim.
- Owner: infra-engineer

5. nit | infra/terraform/variables.tf:581-591
- emr_idle_timeout_seconds and emr_ebs_size_gb have no validation bound, unlike the other capacity variables. Example: an idle timeout of 604800 s leaves a timed-out transient cluster idle for up to 7 days, about USD 83 at the default size, above the USD 25 bound.
- Fix: validate, for example, 600-7200 s and 32-256 GiB.
- Owner: infra-engineer

6. nit | scripts/run-bounded-pipeline.sh:184-193
- An approval record with `pipeline_run_approved: true` authorizes unlimited cloud runs at the same commit. There is no run nonce, count or expiry.
- At the maximum of about USD 0.99/h for 180 minutes, roughly 9 runs exceed USD 25. The per-invocation `ask` prompt is the only limit.
- Owner: infra-engineer

UNVERIFIED (not provable from the files; each fails closed and visibly)
- U1 (agent assumption 1): during RunJobFlow, the implicit authorization of PutManagedScalingPolicy/PutAutoTerminationPolicy may not carry aws:ResourceTag/Project (iam.tf:707-716). If it does not, the first pipeline run fails at CreateCluster. A low-risk hedge is a second statement for the same actions conditioned on aws:RequestTag/Project. Statements are ORed, so this keeps the scope.
- U2 (agent assumption 2): ECS may require iam:PassRole for the task and execution roles on UpdateService. If so, rollback.sh exits 61. The service circuit breaker (rollback=true, compute.tf:209-212) still reverts deployments that fail to stabilize.
- U3: the service-rollback ResultSelector assumes PascalCase AWS SDK response fields (`$.Service.ServiceArn`, workflow.tf:391-395). If that is wrong, the execution fails after UpdateService has already run, and rollback.sh reports 61 although the rollback happened.
- U4: the LocalDiskEncryptionKey statement (iam.tf:630-634) gives the EMR instance role direct Decrypt/GenerateDataKey on the data key with no ViaService or encryption-context limit. The practical exposure is small because the role has no other data-plane reads of KMS-encrypted secrets, but the scope is wider than the S3 statement.
- U5: the Neptune S3-egress conclusion rests on two combined documentation pages. The rule is harmless either way.
- Plan checksums were not recomputed (binary plans are out of scope). plan.sha256 matches metadata.json for both plans.

GATE RE-CHECK
- No unexplained stateful replacement: 0 in both plans. The standing EMR replacement trigger is documented in emr.tf and the README.
- IAM scoped: 32 resources, each matched to its SDK calls. release_deployer has no UpdateService. Rollback goes through a fixed-parameter state machine.
- Nothing public: public-access blocks on every bucket; bucket, queue and topic policies are Deny statements plus scoped service principals; Neptune in data subnets with no internet route; ALB limited to validated CIDRs.
- Bounded defaults: every toggle is off and every desired count is 0. Defaults are estimated at USD 1.40-6.90/month against the USD 25 budget. The toggle hourly table is arithmetically consistent.
- No secrets in source or plan text: verified.
- Script contract: strict mode, step markers, dirty-tree refusal, SHA tags, revision verification, plan output shown in full, and cleanup that lists targets first and requires a human. The jar provenance gap (finding 1) and the combined-flow documentation (finding 2) are the exceptions.
- Ownership: only untracked files under infra/**, scripts/** and docs/agent-runs/**; no tracked file modified.

ASSUMPTIONS: IAM evaluation semantics as documented by AWS. Terraform applies a saved plan from its embedded configuration snapshot. The `ask` permission rule and the guard's operator binding on rollback.sh and run-bounded-pipeline.sh are in force, as docs/agents.md section 7 describes.

RISKS:
- deploy.sh must run under a principal that can `terraform apply`, which is effectively administrative. So the release_deployer narrowing protects rollback.sh and incident use, not the deploy run itself.
- An approval record is any committed file under docs/agent-runs/** that contains the keys. The orchestrator writes there, so the human's commit of commit A is the only control on who authored the record.
- U1-U3 surface at the first Phase 14 run.

MANUAL ACTION REQUIRED: none from the reviewer. Unchanged from report 01: the human signs the plan checksums and performs the manual actions in agent-report-02.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes minor findings 1-2 and nits 3-6 to infra-engineer, now or in Phase 13 at the human's discretion, and records U1-U3 as Phase 14 first-run checks. Then the human signs the plan.
```
