# Phase 12 gate summary (assembled by the orchestrator for the human gate)

This is not the human gate record. The human architect writes `human-gate.md` and `commit.txt`. Nothing in Phase 12 has been committed, and **nothing has been applied**.

Phase 12 was reopened after the first gate draft, at the human's instruction: "Do not make it post gate, it is going to be an addition to phase 12". It now also covers decisions D1-D5 (repair-05), the step 5-7 work, and the repairs for review-report-05 and review-report-06. This file replaces the earlier draft.

## Phase gate status (spec Phase 12)

| Gate condition | Status | Evidence |
|---|---|---|
| The plan has no unexplained destroy or replacement of stateful resources | Met | Both final plans: 0 change, 0 destroy, 0 replace. The standing EMR replacement triggers (code version, and now the config key) are documented in `emr.tf` and the README. |
| IAM policies are scoped to actual resources and actions | Met | 32 IAM resources, unchanged in number.<br>- Policy contents were re-scoped for D1-D5: the loader role narrowed to the exact SDK calls; the task roles limited to the Haiku 4.5 inference profile plus its destination-Region models, conditioned on `bedrock:InferenceProfileArn`; emr_ec2 raw reads limited to `<dataset>/snapshot_date=*/*`; pipeline_states given the ECS RunTask set; pipeline_operator given the Neptune lock GetItem (LeadingKeys-conditioned, Neptune toggle only).<br>- Each was verified against the code's real access paths in review-report-05 and review-report-06. |
| Buckets and databases are not public | Met | Unchanged since review-report-03. The new loader security group is chained to the endpoints, NAT and Neptune 8182 only. |
| Default capacity is bounded | Met | No new standing resource; the pipeline ECS tasks are transient. The estimated `course` default cost is still USD 1.40-6.90/month against the USD 25 bound.<br>Per pipeline run: EMR about USD 4; Fargate USD 0.02-0.03 for the sample (USD 0.28 at every bound); Titan embeddings under USD 0.31 at the token bound. |
| Secrets do not appear in source or plan output | Met | The secret scan in plan.sh passes. The notification address is redacted. The packaged config holds placeholders only. |
| The human reviews and signs the plan before any apply | **Pending (human)** | See "Plans to sign". |
| Code reviewer approves the diff | Met | review-report-02, -03 and -04: APPROVE.<br>review-report-05: REQUEST_CHANGES (F1 major, F2-F6 minor), all repaired.<br>review-report-06: **APPROVE**. Its one documentation finding is fixed in repair-12. |

## Plans to sign (review plans; scripts/plan.sh, local backend, read-only profile, us-east-1)

| Plan | Directory (`infra/terraform/.terraform/plans/course/`) | Add / change / destroy / replace | IAM | High-cost | sha256 |
|---|---|---|---|---|---|
| `course` defaults | `20261111T055954Z-defaults` | 270 / 0 / 0 / 0 | 32 | 0 | `988da00f1c3ba55f935db2d2ce65c4ffdeb8a91ea92112fc8cb81514b849ef5f` |
| All toggles (review only) | `20261111T060019Z-all-toggles` | 329 / 0 / 0 / 0 | 32 | 21 | `7c1486ef0ce69c010559d0b224978ab8f6d6ddb1fad7580d8f8c69b2cc2dac9c` |

These supersede every earlier checksum: 978c16d4/1c188d27, f7f83288/6592d096, 62cbee54/bd6938cb. The orchestrator confirmed each recorded `plan.sha256` against `sha256sum plan.tfplan`.

These are **review plans**: dirty tree, local backend, placeholder notification address. `deploy.sh` refuses them by design. A deployable plan is made in Phase 14 at a clean commit with the S3 backend, and approved through the committed approval-record flow in `infra/terraform/README.md`.

The 21 high-cost resources in the all-toggles plan are 6 ECS services at 1 task, the standing EMR cluster, the ALB, the NAT gateway, 1 Neptune db.t4g.medium instance and 11 interface endpoints.

## Approval points for the human (in addition to the plan checksums)

1. **Bounds:**
   - `pipeline_timeout_minutes` 180 -> 620;
   - `emr_stage_timeout_minutes` 60 per EMR step (it bounds the EMR bill separately);
   - `run-bounded-pipeline.sh --max-wait-minutes` default 640;
   - `embed_work_retry_wait_seconds` 1200, at most 3 embed-work sessions;
   - the loader and embedding bounds in `variables.tf`, including `loader_max_rejects = 0` and `embed_work_max_dead_letters = 0`, so any reject or dead letter fails the run;
   - worst case 563 minutes with defaults and 616 with Neptune, both under the 620-minute timeout.
2. **Security changes** (IAM policy contents above, the new loader security group, and the two conditional pipeline_operator statements for the Neptune lock read).
3. **Data scope:** the cloud course inputs are the committed samples under `samples/`, with ORCID not ingested (empty `orcidSummaries`, because the full ORCID input is a tar.gz that Hadoop cannot read).
4. **Run procedure:**
   - Every pipeline approval record needs `neptune_load: true|false`.
   - Neptune holds one graph run per cluster. A failed Neptune load leaves the cluster held, and only a human-approved, human-executed reset recovers it.
   - A run is refused if the pipeline commit P differs from the deployed commit C outside `reports/**` and `docs/agent-runs/**`, so every code change needs a redeploy first.
5. **Models:**
   - Synthesis and verification use Claude Haiku 4.5 through the US cross-Region inference profile `us.anthropic.claude-haiku-4-5-20251001-v1:0`, which routes to us-east-1, us-east-2 and us-west-2.
   - Embeddings use Titan Text Embeddings V2 at 1024 dimensions.

## Orchestrator-observed verification (this session)

- `terraform fmt -recursive -check`: exit 0. `terraform validate`: "Success! The configuration is valid." Re-run after repair 12.
- `shellcheck -x -P SCRIPTDIR -S style` on every script (repository root): exit 0. `bash -n` on the 10 scripts: exit 0.
- Plan checksums verified against the plan files (above).
- `infra/config/scholarchain-config-course.yaml` sha256 `afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0` equals the in-image value reported by `sbt dockerLocal` (agent-report-12).
- `sbt check`: **2374 passed, 0 failed, 5 ignored** (pre-existing: storage 2, rag 3).
  - This is the final run, by storage-engineer in repair 12 (agent-report-17), completed 2026-11-11 00:17:14. markTestRun touched the marker at 00:17:15.
  - The orchestrator confirmed that no file under modules/, project/, packaging/, tests/, infra/config/ or build.sbt is newer than the marker.
  - Per project: core 381, core2_13 381, entity resolution 140, storage 425, services 196, rag 292, hadoop 116, spark 137, spark adversarial 15, adversarial 286, contracts 5.
- Earlier: `unzip -p` on the three job jars showed the `ScholarChain-Git-Sha`, `Git-Dirty` and `Job` stamps (closes review-report-03 UNVERIFIED-1).

Reported by agents and not re-run by the orchestrator:
- checkov 3.4.3: passed 799, failed 0, skipped 29. The one new skip, CKV2_AWS_5 on the loader security group, is justified in code.
- The hook regression suite (D4): 796 passed.
- infra-engineer's scratch logic tests: 16 of 16.
- The `terraform console` state-graph checks: 34 states with Neptune, 31 without.

## Changed paths

**Commit split (human decision, 2026-11-11):** the Phase 12 commit holds infra-engineer's work only: `infra/**`, `scripts/**` and this evidence directory. Every other path below goes into a separate follow-up commit. See `commit-split.md` for the exact lists, the commands, and what commit 1 cannot do on its own. The plan checksums are unaffected, because Terraform reads only `infra/`.

- New: `infra/**`:
  - Terraform root and bootstrap modules, environment tfvars, the backend example;
  - EMR bootstrap and step scripts, the README;
  - `infra/config/scholarchain-config-course.yaml` and `infra/config/local-pipeline.env.example`.
- New: `scripts/**`: plan, deploy, rollback, smoke-test, run-bounded-pipeline, cleanup, `lib/common.sh`, `lib/provenance.sh`.
- Build:
  - modified: `build.sbt`, `packaging/services/Dockerfile`;
  - new: `project/JobProvenance.scala`, `project/DeployConfig.scala`.
- Constitution (D4, ratified as recorded in `ratification-d4.md`): `.claude/hooks/guard-dangerous.sh`, `test-hooks.sh`, `validate-agent-files.sh`, `.claude/settings.json`, `docs/agents.md`, and the deploy-engineer, infra-engineer and code-reviewer agent files.
- core: `HadoopConfig.scala` (glob validation), the example yaml, `ConfigSuite`.
- hadoop:
  - new: `RawLayout.scala`, `local-raw-zone/` (symlinks to `datasets/samples`), and the RawLayout and LocalRawZone suites;
  - modified: `PipelineDriver.scala`, `NormalizeJob.scala`, `config/hadoop-local-*.yaml`.
- storage:
  - new: `cli/` (StorageLoaderMain and friends), `EmbeddedUnitFile.scala`, `ErRunInput.scala`;
  - modified: `S3Layout.scala`, `MetricsLoader.scala`, `VectorLoader.scala`, `VectorWriter.scala`, `StorageComponents.scala`, `ResearcherNameIndexLoader.scala`;
  - tests.
- rag: new `cli/` (RagEmbeddingMain and friends) and `RetryingEmbedder.scala`; `RagRun.manifest`; tests.
- tests: `tests/adversarial/.../AdversarialPipelineSuite.scala`.
- New: `docs/agent-runs/phase-12/**`.
- Commit `infra/terraform/.terraform.lock.hcl` and `infra/terraform/bootstrap/state-backend/.terraform.lock.hcl` (provider checksums). Plans, logs and `.terraform/` are gitignored.

## Evidence index

`docs/agent-runs/phase-12/`:
- prompt.md;
- agent-report-01 to agent-report-17;
- review-report-01 to review-report-06;
- test-report-01;
- repair-01 to repair-12;
- ratification-d4.md, human-inputs.md.

## Human decisions made in this phase

1. Plan credentials: the read-only profile with a local backend. Region and environment: us-east-1, `course`. Cost bound: **USD 25 per month**.
2. After review-report-02: "Fix now". After review-report-03: "Defer to Phase 13" (M1-M3, N1-N5).
3. **D1:** infra-engineer owns `infra/config/scholarchain-config-<env>.yaml`, and build-engineer packages it into the services image.
4. **D2:** the canonical raw layout is `s3://<raw-bucket>/<dataset_id>/snapshot_date=YYYY-MM-DD/` (raw-layout-v1).
5. **D3:** Claude Haiku 4.5 for synthesis and verification.
6. **D4:** the guard's gated-script rules ("Both fixes"), ratified ("i ratify") with a session restart.
7. **D5:** loader and embedding entry points before Phase 13, wired into the pipeline.
8. Phase 12 is reopened instead of adding a post-gate step. Account ID 577638354140 is pinned in `allowed_account_ids`.
9. After review-report-05:
   - F1 "Reorder + opt-in";
   - F2-F5 and the defensive ExitCode check "Fix now";
   - F6 (review-report-03 M2) "Fix now".
10. After review-report-06: timeout "Raise to 620"; the N1 documentation "Add warning now".

## Carried into the Phase 13 work order

From review-report-03, still open. M2 was closed by F6 and M3 by D1 (review-report-05 confirmed the closure).

| # | Severity | Owner | Item |
|---|---|---|---|
| M1 | minor | infra-engineer | `run-bounded-pipeline.sh`: write a STARTED run manifest right after StartExecution, or from an EXIT trap. |
| N1 | nit | infra-engineer | Unset inherited `SCHOLARCHAIN_*` variables in local mode. |
| N2 | nit | infra-engineer | Refuse a record whose committer time is in the future (beyond a small skew). |
| N3 | nit | infra-engineer | README deployment step 1 wrongly says to build the job jars at C. |
| N4 | nit | build-engineer | `JobProvenance.scala`: the git timeout fires only after stdout closes. Drain on a helper thread. |
| N5 | nit | build-engineer, with infra-engineer's `sc_tree_dirty` | Treat assume-unchanged and skip-worktree paths as dirty. |

Also for Phase 13, noted by reviewers and not raised as findings:
- `sc_record_field` takes the first token and the first occurrence of a key, so `neptune_load: true pending review` reads as `true` (review-report-06 RISKS).
- The bootstrap's environment grammar (2-12 characters) is narrower than `sc_validate_env_name` (review-report-05 RISKS).
- If `pipeline_timeout_minutes` is raised above 640, the operator must pass a larger `--max-wait-minutes`.
- agent-report-12 says `deploy.sh` runs `sbt dockerLocal`. It does not; it only requires a local image tagged with C (review-report-05 RISKS).
- The `NeptuneLoadCommand` Scaladoc (LoaderCommands.scala:115-116) still says a rerun after a timeout is safe, without "with the same --graph-run-id". It is source documentation only; the exit-7 message itself is fixed (agent-report-17 RISKS, storage-engineer).
- S3 Vectors client metrics: S3 Vectors publishes no CloudWatch metrics, and the services count vector calls only on their authenticated Prometheus `/metrics` endpoint. The dashboard therefore uses query-api latency and 5xx as a proxy, and says so (observability.tf:20-24, :182). The fix is a per-call dependency log line (service-engineer) plus a metric filter (infra-engineer). LLM usage is not a gap: it comes from the native AWS/Bedrock token, invocation, throttle and latency metrics per model.

## Status of the agent-report-01 BLOCKED-ON items

1. Deployment config file: **resolved** (D1; agent-report-11 and agent-report-12).
2. Loader and embedding entry points: **resolved** (D5; agent-report-06 and agent-report-07, wired in agent-report-11).
3. Dependency-level logs: **narrowed to S3 Vectors client metrics only**, carried forward (above). LLM usage is covered by native AWS/Bedrock metrics.
4. Raw-zone layout: **resolved** (D2; agent-report-06, -08, -09, -10, test-report-01).
5. Guard handling of gated scripts: **resolved** (D4; review-report-04 APPROVE, ratified).

## Guard over-blocks for factory-engineer (follow-up; none blocked any work)

Each was refused fail-closed and done another way:
1. code-reviewer: a `grep` on `scripts/cleanup.sh`, and a `grep` with a `*.tf` glob.
2. Python heredoc edits (hadoop-engineer, storage-engineer).
3. test-engineer: a shell-variable file path, and a sed script with `$/d` and `$( )`.
4. Orchestrator: `find ... -not -path '*/target/*'` combined with `pgrep` or `grep`.
5. Orchestrator: a heredoc append to an evidence file, and a `bash -c` wait loop, each refused because the text named the test-marker file.
6. infra-engineer: `rm -rf "$S"` on a scratch directory, and `pipeline_timeout_minutes=$m` (a variable glued to text).
7. Pre-existing: `guard-dangerous.sh` fails open if `_lib.sh` is missing (review-report-04).

## Phase 14 first-run checks (unverifiable from files; each fails closed and visibly)

1. RunJobFlow with managed scaling and auto-termination succeeds under the pipeline role.
2. The rollback UpdateService does not need `iam:PassRole`, and the service-rollback ResultSelector field names are correct.
3. The describe-execution pre-check returns ExecutionDoesNotExist, and a repeat name returns ExecutionAlreadyExists.
4. `sbt clean packageJobs` at a clean P produces `Dirty: false` jars that pass `sc_verify_job_jar`.
5. EMR nodes verify SHA256SUMS and the config checksum, and stage records upload with SSE-KMS.
6. The run manifest (v4) is written and committed.
7. Budget alerts arrive at the forecast and actual thresholds.
8. The key casing of the ECS `.sync` success output (`Containers[0].ExitCode` or `containers[0].exitCode`). If it is neither, every ECS stage fails as TaskExitCodeMissing; check `$.lastTask` in the first run's history.
9. Whether ECS `.sync` raises States.TaskFailed on a non-zero exit (both paths are handled), and the Cause key casing.
10. Step Functions Choice `And` short-circuits after IsPresent.
11. `kms:Decrypt` through DynamoDB is enough for the Neptune lock GetItem (otherwise exit 40, nothing starts), and the get-item output when no item exists.
12. EMRFS `_$folder$` marker objects inside run directories (they would trip the unlisted-file checks).
13. The Spark printed run directory equals the canonical prefix, and storage's ListObjectsV2 prefixes satisfy the `s3:prefix` conditions.

## Manual actions before Phase 14 (human)

- Create the state bucket from `infra/terraform/bootstrap/state-backend`, then write and commit `backends/course.s3.hcl`.
- Export `TF_VAR_budget_notification_email`; never commit it. Use a deployment IAM principal (`AWS_PROFILE`) separate from the read-only profile.
- Enable Bedrock model access for Claude Haiku 4.5 (the Anthropic first-use form) and Titan Text Embeddings V2.
- Before the first cloud run, upload the samples and the pinned `dblp-2023-06-28.dtd` to the raw-bucket prefixes in the README.
- After apply: write the `api-keys-v1` secret value, and provide the ACM certificate and client CIDRs before enabling ingress.
- Add `neptune_load:` to every pipeline approval record, and keep commit C fetched in the local repository used for runs.
- Optional: activate the cost-allocation tags.

## Residual risks the human accepts by ratifying

- The job-jar stamp is self-attested by the build. The binding rests on the human building at a clean commit.
- `sbt check` needs git and a repository at the build root. `sbt dockerLocal` needs BuildKit.
- `deploy.sh` must run under an effectively administrative principal.
- Rollback's local attestation is not a security boundary.
- An approval record is any committed file under `docs/agent-runs/**` with the required keys. The human's commit is the control on who authored it.
- One pipeline run at the validated EMR maxima can use about the whole USD 25 monthly bound.
- A single NAT gateway, one KMS key, and no EMR in-transit encryption.
- Nothing enforces one pipeline at a time. A second concurrent run can take the Neptune lock between the pre-run check and NeptuneLoad (documented).
- Some loader rejects are found only during the write (EXISTING_CONFLICT and the like), so a failed run can still leave items behind (agent-report-15 RISKS).
