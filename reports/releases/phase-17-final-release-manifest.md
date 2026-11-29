# Phase 17 final release manifest

Author: deploy-engineer. Phase 17 work order (orchestrator, 2026-11-28; prompt-only). Written 2026-11-28 from committed or archived evidence only. **Revision 3** (2026-11-28), after `docs/agent-runs/phase-17/review-report-02.md` (repair routing in `docs/agent-runs/phase-17/repair-02.md`). Revision 2 followed `docs/agent-runs/phase-17/review-report-01.md` (repair routing in `docs/agent-runs/phase-17/repair-01.md`).

Phase 17 is offline by human decision (`docs/agent-runs/phase-17/decision-01-scope.md`). Nothing was deployed for this manifest, no script was executed, and no AWS call was made (no aws-mcp). Every value below is copied from the cited file or was recomputed locally (`git`, `sha256sum`). A value that is not in the evidence is written `MISSING`, with the reason.

**Release status: NOT RELEASED. No system is running.** The last release candidate, b4ac442, has no recorded human release approval, and its environment was destroyed in the Phase 15 cleanup. See section 9.

### Revision history

| Revision | Date | Change |
|---|---|---|
| 1 | 2026-11-28 | Initial manifest (`docs/agent-runs/phase-17/agent-report-03-release-manifest.md`) |
| 2 | 2026-11-28 | After review-report-01. Finding 2: the `experiment_operator` ListBootstrapActions grant is no longer called unapplied. Plan `2fd39e49` is the last **deployment** plan and did not contain the grant. The last Terraform applies were the cleanup X2 cleanup-mode apply, which applied the grant, and the X3 destroy, from a0acffc, whose `.tf` files are identical to 7533bfb. The human then ran a targeted destroy of the last 3 resources (sections 1, 3 and 9). Finding 7: the AWS account ID is replaced by `<account-id>`, pointing to the approval record (sections 2 and 3). Section 8 recomputed after documentation-engineer's repair (`agent-report-04-docs-repair.md`). `infra/terraform/iam.tf`, review-report-01 and agent-report-04 were added to the list |
| 3 | 2026-11-28 | After review-report-02 (routing in `repair-02.md`). Finding 1: section 1 no longer calls the grant "the only changed line in the `iam.tf` diff". It is the only non-comment change (new line 1484); the other 11 changed lines are the `experiment_operator` policy comment block (old lines 1407-1408 replaced by new lines 1407-1415). agent-report-04 line 47 makes the same wrong claim; it is archived and is cited, not changed. Line citation: the X3 explicit-deny text is cited as `destroy-apply.log` lines 902-909 (902 is the error header, 909 the explicit-deny text), not line 902 alone (section 3). Section 8 recomputed after documentation-engineer's repair 02 (`agent-report-06-docs-repair-02.md`): README.md, docs/deliverables.md, docs/threat-model.md and reports/final-report.md changed. review-report-02, repair-02 and agent-report-06 were added to the list |

## 1. Source commit

| Field | Value | Source |
|---|---|---|
| Tested commit (final test run) | `7533bfbb9891ef8cfaa1fe39c562bcec03337370` (HEAD, "human-gate: phase 16") | `docs/agent-runs/phase-17/test-report.md`; `git rev-parse HEAD` |
| Last deployed commit | `b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8` (approved commit), deployed from HEAD `ebfff5d46b080d846a9dd03e4923bea46c6d448c` (b4ac442 plus only the approval record) | `reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment.json` (`gitSha`, `headSha`) |
| Phase 17 documentation commit | **HUMAN TO FILL IN at the gate:** `__________________________________________` | The commit does not exist yet. The human creates it. |
| Ancestry | b4ac442 is an ancestor of 7533bfb. There are 53 commits in b4ac442..7533bfb | `git merge-base --is-ancestor`; `git log --oneline` |

### Deployable source changed between b4ac442 (deployed) and 7533bfb (tested)

Command: `git diff --stat b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8 7533bfbb9891ef8cfaa1fe39c562bcec03337370 -- modules build.sbt project packaging prompts infra scripts`. Result: 19 files changed, 3055 insertions(+), 98 deletions(-).

| Path | Files changed |
|---|---|
| `modules/**` | 0 |
| `build.sbt` | 0 |
| `project/**` | 0 |
| `packaging/**` | 0 |
| `prompts/**` | 0. The git tree hash of `prompts/` is `a3fc88e7dd57ee8622d3409212818c87cd59b27b` at both commits |
| `infra/**` | 3: `infra/terraform/README.md`, `infra/terraform/iam.tf`, `infra/terraform/tests/scaling_alarms_experiment.tftest.hcl` |
| `scripts/**` | 16: `scripts/README.md`, `scripts/check.sh`, `scripts/cleanup.sh`, `scripts/lib/common.sh`, `scripts/lib/experiment.sh`, `scripts/lib/ingress.sh`, `scripts/lib/x2-gate.sh`, `scripts/run-experiment.sh`, `scripts/tests/fixtures/experiment-cli-operations.txt`, `scripts/tests/lib/aws-calls.sh`, `scripts/tests/lib/harness.sh`, `scripts/tests/stubs/curl`, `scripts/tests/test-experiment-cli-ops.sh`, `scripts/tests/test-experiment-query-set.sh`, `scripts/tests/test-ingress-cidrs.sh`, `scripts/tests/test-x2-gate-lib.sh` |

Commits touching `infra/` or `scripts/` in that range: `558745d` (experiment C runner fix; its message calls the `experiment_operator` ListBootstrapActions grant "unapplied", which was true when it was committed; the grant was applied later by the cleanup X2 apply, see below), `495e374` (e0-fused-retrieval runner), `a0acffc` (cleanup X2 gate). `git log a0acffc..7533bfb -- infra` lists no commit.

**The tested commit is not the deployed commit.** Deployable source under `infra/**` and `scripts/**` changed after b4ac442:
- `infra/terraform/iam.tf` adds `elasticmapreduce:ListBootstrapActions` to `data.aws_iam_policy_document.experiment_operator`. That grant line (new line 1484) is the only non-comment change in `git diff b4ac442 7533bfb -- infra/terraform/iam.tf` (10 insertions, 2 deletions). The other 11 changed lines are a policy comment block, the header comment of the `experiment_operator` policy: old lines 1407-1408 are replaced by new lines 1407-1415, which document the EMR actions including ListBootstrapActions. Comments do not change the plan. (agent-report-04 line 47 calls the grant the single changed line; that is wrong for the same reason, see `docs/agent-runs/phase-17/repair-02.md`.) No deployment record after `20261126T075813Z-b4ac4421c8a4` exists under `reports/deployments/`, so the last **deployment** plan, `2fd39e49...`, did not contain the grant. The grant was applied later, outside any deployment, by the Phase 15 cleanup X2 cleanup-mode apply on 2026-11-27, and then destroyed by the X3 destroy:
  - `reports/deployments/cleanup/20261127T041036Z/cleanup-mode-plan.log` lines 1264-1266 and 1318: the `experiment_operator` policy document, read again during apply, with `+ "elasticmapreduce:ListBootstrapActions"`.
  - The same file, lines 4035-4036: in-place update of `aws_iam_role_policy.experiment_operator`. The old policy's EMR statement, lines 4071-4075, lacks the action.
  - `cleanup-mode-apply.log` lines 88-89: `aws_iam_role_policy.experiment_operator: Modifications complete`.
  - `destroy-apply.log` lines 180-185: the same policy, `Destruction complete`.

  Both X2 and X3 ran from a0acffc, whose `.tf` files are identical to 7533bfb (section 3, "Last Terraform applies").
- `scripts/deploy.sh`, `scripts/rollback.sh`, `scripts/smoke-test.sh` and `scripts/run-bounded-pipeline.sh` are not in the changed list. `scripts/cleanup.sh` and `scripts/run-experiment.sh` and their libraries are.

The image inputs did not change: the service image copies `app.jar`, built from `modules/**` with `build.sbt` and `project/**`, and `scholarchain-config-course.yaml` (`packaging/services/Dockerfile` lines 27 and 35). `modules/**`, `build.sbt`, `project/**`, `packaging/**` and `infra/config/**` have no changes in the range. The image was not rebuilt from 7533bfb, so whether a rebuild would give the same digest is not verified.

## 2. Image digests (HISTORICAL: the environment was destroyed)

Source: `reports/deployments/20261126T075813Z-b4ac4421c8a4/deployed-images.json` and `deployment-report.md`.

| Field | Value |
|---|---|
| Image digest | `sha256:a9d266bc482fd000ccc0694776e2025cb993a9819c97d7da8ab703d8d2a52d51` |
| Image tag | `b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8` (immutable Git SHA) |
| Image reference | `<account-id>.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:a9d266bc482fd000ccc0694776e2025cb993a9819c97d7da8ab703d8d2a52d51`. `<account-id>` is the `account_id` field of `docs/agent-runs/phase-15/plan-approval-13.md`. The full reference is in `deployed-images.json` |
| ECR repository name pattern | `${var.project}/${var.environment}/services`, `image_tag_mutability = "IMMUTABLE"` (`infra/terraform/compute.tf` line 15). Deployed value `scholarchain/course/services` |
| Digest agreement | Equal to the local image ID, to `deployment.json` `imageDigest`, and to the `imageDigest` of all 5 running service tasks (deployed-images.json `services[].runningTasks[]`) |
| Image scan (smoke R2) | COMPLETE: CRITICAL 0, HIGH 40, MEDIUM 63, LOW 8 |
| Current existence | The ECR repository no longer exists: "ECR repositories: 0" (`reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md`). The digest is a historical record only |

Task definition revisions (all ACTIVE when recorded, image `.../scholarchain/course/services:b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8`):

| Family | Revision | Running when recorded |
|---|---|---|
| scholarchain-course-evidence-api | 26 | 1/1 |
| scholarchain-course-explain-api | 26 | 1/1 |
| scholarchain-course-jobs-api | 26 | 1/1 |
| scholarchain-course-query-api | 26 | 1/1 |
| scholarchain-course-query-worker | 26 | 1/1 |
| scholarchain-course-graph-api | 26 | 0/0 (desired 0) |
| scholarchain-course-pipeline-embed-enqueue | 26 | pipeline task |
| scholarchain-course-pipeline-embed-work | 26 | pipeline task |
| scholarchain-course-pipeline-storage-loader | 26 | pipeline task |

Rollback target recorded before that deploy: `:25` for all 6 services, image `7a29e243067c3bcaf2b01af8a97f14fd0f2e3464` (`pre-deploy-state.json`). After cleanup, 9 families x 27 revisions = 243 task-definition revisions remain ACTIVE (kept by `skip_destroy`; `inventory-after-summary.md`).

## 3. Terraform

### Last deployment plan (2fd39e49)

This is the plan of the last **deployment**. It is not the last Terraform apply (see "Last Terraform applies" below). It did not contain the `experiment_operator` ListBootstrapActions grant (section 1).

| Field | Value | Source |
|---|---|---|
| Plan directory | `infra/terraform/.terraform/plans/course/20261126T075225Z-defaults` (local, git-ignored by `.gitignore:30 .terraform/`; not committed) | `deployment-report.md`; `git check-ignore -v` |
| Plan checksum | `2fd39e49cb34476489d948a5345ae52aec36be10c682f43887a29d594c63fec3` | Recomputed on 2026-11-28 (revision 1): `sha256sum plan.tfplan` = `2fd39e49cb34476489d948a5345ae52aec36be10c682f43887a29d594c63fec3`. **Matches** `plan.sha256`, `metadata.json` `plan_sha256`, `deployment.json` `planSha256` and the approval record |
| Plan metadata | environment course, variant defaults, backend s3, account `<account-id>` (the same account as the approval record below), Region us-east-1, git_sha b4ac442..., tree_dirty false, image_tag b4ac442..., var file `infra/terraform/environments/course.tfvars`, created 2026-11-26T07:52:44Z | `.../20261126T075225Z-defaults/metadata.json` |
| Plan summary | add 0, change 10, destroy 0, replace 9. stateful_deletions_or_replacements [], stateful_actions [], high_cost_creations [], high_cost_capacity_increases [], instance_class_changes [] | `.../summary.json` |
| Apply result | `Apply complete! Resources: 9 added, 7 changed, 9 destroyed.` | `reports/deployments/20261126T075813Z-b4ac4421c8a4/apply.log`, `deployment-report.md` |
| Approval record | `docs/agent-runs/phase-15/plan-approval-13.md`: environment course, region us-east-1, account_id `<account-id>` (recorded in that file; not repeated here), git_sha b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8, plan_sha256 2fd39e49..., cost_bound_usd 20, approved_by recorded in the file | that file |
| Terraform version (apply) | 1.17.1 | `metadata.json` `terraform_version` |
| AWS provider version | 6.72.0 | `metadata.json` `aws_provider_version`; `infra/terraform/.terraform.lock.hcl` (`version = "6.72.0"`) |
| Version constraints | `required_version = "~> 1.17.0"`; aws `version = "= 6.72.0"` | `infra/terraform/versions.tf` lines 9 and 14 |

### Last Terraform applies (Phase 15 cleanup, 2026-11-27)

**Configuration of the scripted cleanup run 20261127T041036Z: a0acffc.**
- `docs/agent-runs/phase-15/agent-report-147.md` items 1 and 2: the first execute attempt ran at c32f8f4 and was refused at X2. The fix was committed as a0acffc, and then the second run, 20261127T041036Z, executed.
- The evidence commit `492068c` ("cleanup"), which adds only the 7 files of that run directory, has parent `a0acffcba731e7bbdf55852d2b18c7a288d96b2c`.
- The after-inventory (`reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md` line 11) recorded HEAD `a0acffcba731e7bbdf55852d2b18c7a288d96b2c`, with the 20261127T041036Z directory still untracked.
- The run logs themselves record no commit, so a0acffc is taken from these three records.
- `git diff --name-only a0acffc 7533bfb -- infra` lists no file. The `.tf` files, and everything else under `infra/`, are identical to 7533bfb.

| Order | Operation | Evidence | Result |
|---|---|---|---|
| 1 | X2 cleanup-mode apply (`scripts/cleanup.sh --execute`, run 20261127T041036Z, human-executed) | `cleanup-mode-plan.log`, `cleanup-mode.tfplan`, `cleanup-mode-apply.log`, `cleanup-mode-tolerated.txt` | `Apply complete! Resources: 9 added, 40 changed, 9 destroyed.` (`cleanup-mode-apply.log` line 174), with 9 tolerated task-definition replacements. **This apply applied the ListBootstrapActions grant**: `aws_iam_role_policy.experiment_operator: Modifications complete` (lines 88-89; plan lines 1318 and 4035-4036) |
| 2 | X3 destroy (same run) | `destroy-plan.log`, `destroy.tfplan`, `destroy-apply.log` | Destroyed **347 of 350** addresses, including `aws_iam_role_policy.experiment_operator` (lines 180-185) and `aws_iam_role.experiment_operator` (lines 306-309). Then exited 30 on S3 Vectors `DeleteIndex` (collaboration-community-v1): `AccessDeniedException ... with an explicit deny in a resource-based policy` (lines 902-909: 902 is the `Error: deleting S3 Vectors Index` header, 909 the explicit-deny text). X4 (after-inventory) never ran |
| 3 | Human's targeted destroy, in the human's own terminal | `docs/agent-runs/phase-15/agent-report-147.md` item 3; `docs/agent-runs/phase-15/commit.txt` | `terraform destroy -var-file=environments/course.tfvars -var cleanup_mode=true` with `-target` on the last **3** addresses: `aws_s3vectors_index.this["communities"]`, `aws_s3vectors_vector_bucket.semantic`, `aws_kms_key.data`. Reported output tail: "Destroy complete! Resources: 3 destroyed." deploy-engineer did not see that output. No commit is recorded for this command. The after-inventory that followed recorded HEAD a0acffc |

### Documented final state: destroyed

| Step | Evidence | Result |
|---|---|---|
| After-inventory | `reports/deployments/cleanup/20261127T044752Z/` (`inventory-after-summary.md`, `inventory-before.txt` from `scripts/cleanup.sh --env course --dry-run --var-file infra/terraform/environments/course.tfvars` at 2026-11-27T04:47:55Z) | T1: only 4 data sources remain in state. **0 managed resources in Terraform state.** Category (b), "still billing, needs human action": none |
| Kept on purpose (outside the stack) | same summary | State bucket and state KMS key (bootstrap), hosted zone, 243 ACTIVE task-definition revisions, data KMS key pending deletion until 2026-12-04T04:43:36Z |
| **Outside Terraform** | same summary, "IAM roles containing scholarchain" | IAM role **`ScholarChain`** (path /, created 2026-11-15, **no tags**, no description). It is not a Terraform name (stack roles are `scholarchain-course-*`). The human must decide whether to keep or remove it. Also outside Terraform: the Container Insights log group `/aws/ecs/containerinsights/scholarchain-course-cluster/performance` |

So "the archived plan matches the deployed environment" cannot hold, because no environment exists. The archived deployment plan `2fd39e49` also does not describe the last applies. Those ran the cleanup-mode and destroy plans (`cleanup-mode.tfplan`, `destroy.tfplan`, checksums in section 8) from a0acffc, whose `.tf` files are identical to 7533bfb. The documented final state is "destroyed, 0 managed resources in state", by the evidence above. That state is from 2026-11-27 and was not re-read in Phase 17 (offline).

### Phase 17 local replay (part A)

Source: `docs/agent-runs/phase-17/agent-report-02-docs-A.md` lines 32-38. Run in `infra/terraform` with no backend or state access:
- `terraform fmt -check -recursive`: exit 0.
- `terraform init -backend=false -input=false` (scratch `TF_DATA_DIR`): "Terraform has been successfully initialized!" (aws 6.72.0 from the cache and the lock file).
- `terraform validate`: "Success! The configuration is valid.", exit 0. The same init and validate on `bootstrap/state-backend` were also valid.
- Terraform binary version of that replay: **MISSING**. The report does not record it.

deploy-engineer did not run Terraform in Phase 17.

## 4. Dataset snapshots

Source: `datasets/dataset-manifest.yaml` (sha256 in section 8). Course runs ingest dblp, OpenAlex, ORCID and Crossref (`portfolio.ingested_in_course_runs`). OpenCitations is not ingested. The p15-10k-07 run manifest records `datasetSnapshots` dblp 2026-10-03, openalex 2026-11-23, orcid 2026-10-22, crossref 2026-11-23.

| Source | Snapshot / version | Course-run raw prefix (10K input) | Checksums recorded |
|---|---|---|---|
| dblp | `dblp-2026-10-03` (snapshot_date 2026-10-03, DOI 10.4230/dblp.xml.2026-10-03) | `dblp/snapshot_date=2026-10-03/subset-v2-10k/` (10,621 works, 6,593,261 bytes) | Release `dblp-2026-10-03.xml.gz` sha256 `20e45961bec5610dc07b8e932ccd27a2387534cfa12c92a24289fe873aebe969`, published md5 `cbd329100ea1bbb2873fa2f6d414ea00`. DTD `dblp-2023-06-28.dtd` sha256 `03ec35cb34a4227572a0e89da407b06b6e44a6cc23e19cabc3b49b702a5f897d`, md5 `96e4283e71886dec2173718957293648`. SHA256SUMS sha256: 10K `5d7e86b7afaa72734c498eb69d26b9d3aeb438207fde42dd28e3b2f4383fad75`, 50K `16aa89a6d0c6f3cd418fe4dab1116fa0f940b3a7ae310bd0be4cdf2da63aa38a` |
| OpenAlex | `openalex-2026-10-14` (samples only). Course run: DOI-driven API subset, `course_run_snapshot_date` 2026-11-23 | `openalex/snapshot_date=2026-11-23/subset-v2-10k/` | SHA256SUMS sha256: 10K `c027f85fdd5ec972124fa635f7e997a8bdeed0868b1caacca52b5509fc0071ae`, 50K `69d28834157099e6997358af41b3b2e40067c373bf7fd8e9ab92726cdc357577`. No full-snapshot checksum: the snapshot was not downloaded |
| ORCID | `ORCID_2026_10` (snapshot_date 2026-10-22, DOI 10.23640/07243.34697766.v1). Committed samples come from `ORCID_2025_10` | `orcid/snapshot_date=2026-10-22/subset-v2-10k/` (12,416 records) | Archive `ORCID_2026_10_summaries.tar.gz` sha256 `9862de6bfcbc5f7f31f0baa7868db2eb33cf0637be4336535f1d453cbc90c680`, published md5 `a55a16fe0b292bda03cc6016546c8984`. SHA256SUMS sha256: 10K `ecd2ac282a74668dce73f3a5ab416f2efb5b40c42f82c162e462ee99f89b0dd5`, 50K `c44fd1de87a595513aa55fb12596cbdf723b116b9a88c613ea9b5722b31363f4` |
| Crossref | `crossref-rest-api-2026-11-23` (REST API by DOI, snapshot_date 2026-11-23) | `crossref/snapshot_date=2026-11-23/subset-v2-10k/` | SHA256SUMS sha256: 10K `0cd9b4559e2330167c8ea5c8c020ae419eacc6874ab2e50d0cb40da7f2084a3c`, 50K `8d833e4524cc5cb548386d78e65fe54232d89a1bb6345544be964d1b72738355`. No Public Data File checksum: it was not downloaded |
| OpenCitations (optional) | `opencitations-index-csv-figshare-24356626-v8` (snapshot_date 2026-09-08) | not ingested in course runs (decision-08) | Published md5 `642bf5f9f06c925cfdd298af9f8484ef`. sha256 `TBD-at-retrieval` in the manifest: **MISSING**, because it was never retrieved |

Raw-zone upload totals (`subset_v2.course_run.raw_zone_upload`): 8 prefixes, 77,400 objects, 14,408,497,959 bytes, full object list sha256 `977cc818cf0da5346d91ac1c27a9d11854996871d63209d6d1477c5c420b347f`. Return set commit `5c4c1dd52191b84f50849066529447d9498cc8e8`. The raw-zone bucket was destroyed in the Phase 15 cleanup ("all 8 data buckets ... absent", `inventory-after-summary.md` T4). These checksums are therefore the provenance record, not a live copy.

## 5. Run IDs

### Pipeline run bound to the final deployment

Source: `reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json` and `run-report.md`.

| Field | Value |
|---|---|
| Pipeline run ID | `p15-10k-07`, status SUCCEEDED, execution `run-0825c30b1f1f-p15-10k-07`, started 2026-11-26T04:29:18Z |
| Code version of the run (jars) | `0825c30b1f1f462463f9d225412da2979494b3ac` (HEAD `b90f75472f751399cb2451e073ee6f0234661941` = that commit plus the approval record) |
| Image used by the run's pipeline tasks | `7a29e243067c3bcaf2b01af8a97f14fd0f2e3464` (deploy 12), digest `sha256:848a2b890da20d034d4030fd0001f58af5c89fb78835393340b949849a0ee779`, task definitions `:25` (run-report.md). Not the b4ac442 image |
| Hadoop stage run ID | `run-a4dbf1a624d70e097302c67927315096ff31459f3966f611ac6142d66c1a12f7` |
| ER stage run ID | `run-5ca9b969db36930b85310ead4aa0a545ed789e46e3357370bda83b2e36e59b6d` |
| Graph (Spark) stage run ID | `run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576` |
| Binding in b4ac442 | `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID` = the graph run ID and `SCHOLARCHAIN_SERVICES_ER_RUN_ID` = the ER run ID, in all 6 service task definitions `:26` and in outputs.json `runtime_environment` (`deployment-report.md`, "Run binding") |
| Configuration | `infra/config/scholarchain-config-course.yaml`, sha256 `b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd`. The file at 7533bfb still has this sha256 (recomputed) |
| Approval record | `docs/agent-runs/phase-15/pipeline-approval-p15-10k-07.md` |
| Results recorded | Neptune load 687,366 (195,491 nodes + 491,875 relationships). EmbedEnqueue refreshed 10,250 vectors (run-report.md) |

Between 0825c30 (the jars) and b4ac442 (the deployed image), only `infra/terraform/environments/course.tfvars` and `scripts/run-experiment.sh` changed among `modules/**`, `build.sbt`, `project/**`, `packaging/**`, `prompts/**`, `infra/**` and `scripts/**` (`git diff --name-only`).

### Frozen experiment run IDs

Each row points to its raw evidence directory, `experiments/<id>/raw/<runId>/`.

| Phase | Experiment | Run ID | Status | Commit | Deployment bound (outputs file) |
|---|---|---|---|---|---|
| 15 | a-pipeline-baseline | `a-p15-10k-07-r1` | SUCCEEDED | a0a1ea7feae7c58a4ab183d6391c0fdaac364dba | `reports/deployments/20261126T035850Z-7a29e243067c/outputs.json`, pipeline run p15-10k-07 |
| 15 | c-embedding-backlog | `c-p15-10k-05-r1` | FAILED | aa1599965919cb58dea7386ca40d2276bf999292 | `reports/deployments/20261125T042437Z-7042af6c08c7/outputs.json`, pipeline run p15-10k-05 |
| 15 | c-embedding-backlog | `c-p15-10k-05-r2` | SUCCEEDED | 558745d91085a6c163cb2d9db98e62edd71447f7 | same as r1 |
| 15 | d-query-load | `d-query-load-p15-10k-07-r1` | SUCCEEDED | dd278e89afde1c972f1ca10b8fc3b8d64a6ce095 | `reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json` |
| 15 | d-query-scaling | `d-query-scaling-p15-10k-07-r1` | SUCCEEDED | d4ae2650d791b240a057a75117e7b1bc487e020f | b4ac442 outputs.json |
| 15 | e0-fused-retrieval | `e0-fused-retrieval-p15-10k-07-r1` | SUCCEEDED | 495e37454a6eaba13e2ce9c233b5cf922f4b0d22 | b4ac442 outputs.json (sha256 22a4ef3e...) |
| 15 | f-failure-recovery | `f-p15-10k-07-r1` | SUCCEEDED | d2eaf760f82344c026194ce9d1893a5527105a16 | b4ac442 outputs.json |
| 16 | p16-answer-audit | `p16-answer-audit-r1` | SUCCEEDED | c283edd41d52d088be9ea594e21f4875f275f007 | offline (Phase 16 decision-01) |
| 16 | p16-answer-rating | `p16-answer-rating-r1` | SUCCEEDED | 16d66bb2d26df689ce0f78c53588a78f2d3f1405 | offline |
| 16 | p16-clean-build | `p16-clean-build-r1` | SUCCEEDED | 6af32310b62ef4d24cefde9d2bce25162b0f6a65 | offline |
| 16 | p16-deploy-records | `p16-deploy-records-r1` | SUCCEEDED | 2c6c868ff069795ef78435fc2c16cdf2679aa455 | offline |
| 16 | p16-er-gold | `p16-er-gold-r1` | SUCCEEDED | 2f78350675c41184faad7b9eb197f41e352189f5 | offline |
| 16 | p16-factory-evidence | `p16-factory-evidence-r1` | SUCCEEDED | 2ef2b6fbcdbe7480680773675a647e374cb663c3 | offline |
| 16 | p16-graph-integrity | `p16-graph-integrity-r1` | SUCCEEDED | 4df714e3216c0ee628ea6021f936b06d6e1a6109 | offline |
| 16 | p16-perf-tables | `p16-perf-tables-r1` | SUCCEEDED | 0460fb12b97ce33faf2d7b4150d57689193037da | offline |
| 16 | p16-rag-benchmark | `p16-rag-benchmark-r1` | SUCCEEDED | 7f16e59bcbc8c7a8eae56eb467078e8affdf2d24 | offline |
| 16 | p16-repro-regen | `p16-repro-regen-r1` | SUCCEEDED | c51627436cfde89e97248a10868ee9d886a40b5b | offline |
| 16 | p16-spark-known-graphs | `p16-spark-known-graphs-r1` | SUCCEEDED | 5aada495aad80c75cc84235fa3114e4f0938bdf5 | offline |

Status and commit come from each `run-record.json`, and the outputs bindings from its `outputsFile.path`. "Offline" means the run record names no deployment outputs file. `b-pipeline-burst`, `b0-emr-scaling-sample-07` and `e-retrieval-modes` have a manifest and no raw run directory, so no run ID exists (see `experiments/README.md`). `experiments/p16-evaluation/` holds `PLAN.md` and `derived/` only.

## 6. Prompt versions and model versions

| Item | Value | Source |
|---|---|---|
| Synthesis model | `us.anthropic.claude-haiku-4-5-20251001-v1:0` | b4ac442 `outputs.json` `runtime_environment.SCHOLARCHAIN_SYNTHESIS_MODEL_ID` |
| Verification model | `us.anthropic.claude-haiku-4-5-20251001-v1:0` | `outputs.json` `runtime_environment.SCHOLARCHAIN_VERIFICATION_MODEL_ID` |
| Embedding provider / model | `voyage` / `voyage-4-lite` | `outputs.json` `runtime_environment.SCHOLARCHAIN_EMBEDDING_PROVIDER` and `..._MODEL_ID`, `embedding.value` |
| Embedding dimension / metric | 1024 / cosine | `infra/config/scholarchain-config-course.yaml` `s3Vectors.dimension`, `s3Vectors.distanceMetric`. Smoke checks S1 to S6 (deployment-report.md): "10 vector indexes (dimension 1024)" |
| Active vector indexes (voyage set) | researcher-profile-v2, collaboration-community-v2, paper-abstract-v2, collaboration-path-v2, topic-institution-summary-v2 | `outputs.json` `vector_indexes` |
| Configuration model keys | `models.synthesisModel`, `models.verificationModel`, `models.embeddingProvider`, `models.embeddingModel`, all placeholders resolved from the Terraform environment | `infra/config/scholarchain-config-course.yaml` lines 285-289 |
| Prompt versions observed at runtime on b4ac442 | `answer-synthesis-v6`, `semantic-context-preamble-v1`, `abstention-v1`. Schemas `answer-synthesis-output-v2`, `graph-evidence-v2`. Explain records show `"modelId":"us.anthropic.claude-haiku-4-5-20251001-v1:0"` | `experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/explain.jsonl` (`promptVersions` fields, bound to b4ac442 outputs.json). The earlier release record says the runtime prompt version "was not read". It is now taken from this raw file |
| Prompt tree | `prompts/` git tree `a3fc88e7dd57ee8622d3409212818c87cd59b27b`, identical at b4ac442 and 7533bfb. File sha256 values are in section 8 | `git rev-parse <commit>:prompts` |

Prompt files (all under `prompts/`): `answer-synthesis/answer-synthesis-v1.txt` to `-v6.txt`, `answer-synthesis/abstention-v1.txt`, `answer-synthesis/metric-glossary-v1.txt`, `-v2.txt`, `answer-synthesis/answer-synthesis-output-v1.schema.json`, `-v2.schema.json`, `answer-synthesis/graph-evidence-v1.schema.json`, `-v2.schema.json`, `semantic-context/semantic-context-preamble-v1.txt`, `semantic-context/semantic-context-v1.schema.json`.

## 7. Test counts

| Run | Commit | Result | Source |
|---|---|---|---|
| `sbt clean check` in a clean clone | 7533bfb | **2726 passed, 0 failed, 5 ignored**, EXIT=0, markTestRun reached | `docs/agent-runs/phase-17/test-report.md` |
| `sbt clean check` in the working tree | 7533bfb plus Phase 17 documentation (no non-`.md` change) | 2726 passed, 0 failed, 5 ignored, EXIT=0 | same |
| Per project (both runs) | | core 402; core2_13 402; hadoop 125; entityResolution 159; sparkAnalytics 137; storage 526 (2 ignored); rag 445 (3 ignored); services 224; adversarialTests 286; sparkAdversarialTests 15; contractTests 5 | same |
| Ignored (5) | | Opt-in AWS suites: storage `AwsStorageIntegrationSuite`, `AwsVectorIngestionSuite`; rag `AwsIngestionSuite`, `BedrockSmokeSuite`, `SynthesisSmokeSuite` | same |
| Hook regression `.claude/hooks/test-hooks.sh` | working tree | **796 passed, 0 failed**, exit 0 | same |
| Final archived smoke test | b4ac442 in course (destroyed since) | **77/77 PASS**, failures 0, checked 2026-11-26T08:03:36Z, `RESULT PASS deployed revision b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8 verified in course` | `reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json` (`failures` 0, 77 results all `passed: true`, recounted 2026-11-28); `deployment-report.md` |
| Smoke query | b4ac442 | qry-59aca681-8964-4a5a-97a3-5beea7442cff: abstained false, 5 claims. Answer hash sha256:45fbe7ba2c21ef720944ef0c5aade362289d498245bbe41e66d2ede0a5f84d27. Bundle bundle-4c53942e00def8e631840cbb72f035c60913705e824f97658bf33ff779001d92. Evidence ev-73eb6d76a246169b86ab87533382977e322e63534cafb2a0811cb30657434116 | `deployment-report.md` |

`tests/integration` and `tests/end-to-end` hold no tests (test-report). The smoke test ran on b4ac442, not on 7533bfb.

## 8. Artifact checksums

### Job jars and image (recorded values; not rebuilt in Phase 17)

Source: `run-manifest.json` `jarProvenance` of p15-10k-07. All three were built at `0825c30b1f1f462463f9d225412da2979494b3ac` with `manifestGitDirty: false`, and uploaded with SHA256SUMS to `releases/0825c30b1f1f462463f9d225412da2979494b3ac/` in the artifacts bucket. That bucket was destroyed in the cleanup.

| Artifact | sha256 |
|---|---|
| `modules/hadoop/target/scala-3.3.8/scholarchain-hadoop-0.1.0.jar` | `fa645122633bce50c1796201f79813275c0caa2460795d4426bbdd64c6c9bcf0` |
| `modules/entity-resolution/target/scala-3.3.8/scholarchain-entityResolution-0.1.0.jar` | `cb364918688f8943c895fc0c84b1e63bbd14e6791d20af00c5fff45813246615` |
| `modules/spark/target/scala-2.13/scholarchain-sparkAnalytics-0.1.0.jar` | `4d7a6100cc13d0b199b96ead8e61389108118a0d6b2d5b56fd564f6f36c140ca` |
| Service image b4ac442 (digest) | `sha256:a9d266bc482fd000ccc0694776e2025cb993a9819c97d7da8ab703d8d2a52d51` |

The jars were not rebuilt in Phase 17. They are no longer on disk: `ls` of the three paths on 2026-11-28 returned "No such file or directory", consistent with the `sbt clean check` runs of the final test. So these values cannot be recomputed now.

### Files (sha256sum, recomputed 2026-11-28 for revision 3)

Regenerate with one command from the repository root, then replace the block below with its output:

```text
sha256sum README.md docs/api-reference.md docs/architecture.md docs/data-lineage.md docs/deliverables.md docs/demo-script.md docs/evaluation.md docs/runbook.md docs/service-limits.md docs/threat-model.md reports/final-report.md reports/figures/d-load-throughput-latency.md reports/figures/e0-abstention-reasons.md reports/deployments/20261126T075813Z-b4ac4421c8a4/apply.log reports/deployments/20261126T075813Z-b4ac4421c8a4/deployed-images.json reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment.json reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json reports/deployments/20261126T075813Z-b4ac4421c8a4/pre-deploy-state.json reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json reports/releases/20261126T075813Z-b4ac4421c8a4.md docs/agent-runs/phase-15/plan-approval-13.md reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/script-output.log reports/deployments/cleanup/20261127T041036Z/cleanup-mode-apply.log reports/deployments/cleanup/20261127T041036Z/cleanup-mode-plan.log reports/deployments/cleanup/20261127T041036Z/cleanup-mode-tolerated.txt reports/deployments/cleanup/20261127T041036Z/cleanup-mode.tfplan reports/deployments/cleanup/20261127T041036Z/destroy-apply.log reports/deployments/cleanup/20261127T041036Z/destroy-plan.log reports/deployments/cleanup/20261127T041036Z/destroy.tfplan reports/deployments/cleanup/20261127T041036Z/init.log reports/deployments/cleanup/20261127T041036Z/inventory-before.txt reports/deployments/cleanup/20261127T044752Z/init.log reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md reports/deployments/cleanup/20261127T044752Z/inventory-before.txt docs/agent-runs/phase-15/agent-report-147.md datasets/dataset-manifest.yaml infra/config/scholarchain-config-course.yaml infra/terraform/.terraform.lock.hcl infra/terraform/versions.tf infra/terraform/iam.tf docs/agent-runs/phase-17/test-report.md docs/agent-runs/phase-17/agent-report-02-docs-A.md docs/agent-runs/phase-17/decision-01-scope.md docs/agent-runs/phase-17/review-report-01.md docs/agent-runs/phase-17/agent-report-04-docs-repair.md docs/agent-runs/phase-17/review-report-02.md docs/agent-runs/phase-17/repair-02.md docs/agent-runs/phase-17/agent-report-06-docs-repair-02.md experiments/a-pipeline-baseline/raw/a-p15-10k-07-r1/run-record.json experiments/c-embedding-backlog/raw/c-p15-10k-05-r1/run-record.json experiments/c-embedding-backlog/raw/c-p15-10k-05-r2/run-record.json experiments/d-query-load/raw/d-query-load-p15-10k-07-r1/run-record.json experiments/d-query-scaling/raw/d-query-scaling-p15-10k-07-r1/run-record.json experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/run-record.json experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/explain.jsonl experiments/f-failure-recovery/raw/f-p15-10k-07-r1/run-record.json experiments/p16-answer-audit/raw/p16-answer-audit-r1/run-record.json experiments/p16-answer-rating/raw/p16-answer-rating-r1/run-record.json experiments/p16-clean-build/raw/p16-clean-build-r1/run-record.json experiments/p16-deploy-records/raw/p16-deploy-records-r1/run-record.json experiments/p16-er-gold/raw/p16-er-gold-r1/run-record.json experiments/p16-factory-evidence/raw/p16-factory-evidence-r1/run-record.json experiments/p16-graph-integrity/raw/p16-graph-integrity-r1/run-record.json experiments/p16-perf-tables/raw/p16-perf-tables-r1/run-record.json experiments/p16-rag-benchmark/raw/p16-rag-benchmark-r1/run-record.json experiments/p16-repro-regen/raw/p16-repro-regen-r1/run-record.json experiments/p16-spark-known-graphs/raw/p16-spark-known-graphs-r1/run-record.json prompts/answer-synthesis/abstention-v1.txt prompts/answer-synthesis/answer-synthesis-output-v1.schema.json prompts/answer-synthesis/answer-synthesis-output-v2.schema.json prompts/answer-synthesis/answer-synthesis-v1.txt prompts/answer-synthesis/answer-synthesis-v2.txt prompts/answer-synthesis/answer-synthesis-v3.txt prompts/answer-synthesis/answer-synthesis-v4.txt prompts/answer-synthesis/answer-synthesis-v5.txt prompts/answer-synthesis/answer-synthesis-v6.txt prompts/answer-synthesis/graph-evidence-v1.schema.json prompts/answer-synthesis/graph-evidence-v2.schema.json prompts/answer-synthesis/metric-glossary-v1.txt prompts/answer-synthesis/metric-glossary-v2.txt prompts/semantic-context/semantic-context-preamble-v1.txt prompts/semantic-context/semantic-context-v1.schema.json
```

The first 13 lines are the Phase 17 documentation set (README.md, docs/*.md except docs/agents.md, reports/final-report.md, reports/figures/*). They were recomputed for revision 3 after documentation-engineer's repair 02 (`agent-report-06-docs-repair-02.md`). Four of them changed from revision 2: README.md, docs/deliverables.md, docs/threat-model.md and reports/final-report.md. (Revision 2 had recomputed them after repair 01, `agent-report-04-docs-repair.md`.) They change again if the documentation changes after the confirmation review. Everything after them is committed or archived evidence and should not change; all of the revision 2 values are unchanged. Revision 2 added `infra/terraform/iam.tf` (the configuration that carries the grant), `docs/agent-runs/phase-17/review-report-01.md` and `docs/agent-runs/phase-17/agent-report-04-docs-repair.md`. Revision 3 adds `docs/agent-runs/phase-17/review-report-02.md`, `docs/agent-runs/phase-17/repair-02.md` and `docs/agent-runs/phase-17/agent-report-06-docs-repair-02.md`.

This manifest cannot contain its own checksum. Take it from the human's Phase 17 documentation commit (`git rev-parse <commit>:reports/releases/phase-17-final-release-manifest.md` gives its blob hash).

```text
b95a85ca613f29f51f833cca4aa535c381881484a681e29a030d640a7b7f5d54  README.md
4ba98a9ab03a88a26e3c547eab581b89f0be58f7716c214b9a6623fa23259fc2  docs/api-reference.md
115ceed2fef3527edc560ac9cd72a872e37237c2a86b97d8f2bd447b9c160569  docs/architecture.md
604610eeb2c90688dbc07896d7cff738e976d65f0c108b6747046ecaca3c1320  docs/data-lineage.md
d3026d5ebaeeb2ac125a6cd9237b29ae0c3ade5fb24448f9e18d645527a807d1  docs/deliverables.md
60182d005c220b0c4c8d7bf3e74a164ca630835d57061051a68a423599b11b79  docs/demo-script.md
7d734efe1f6d5714d9d91e29e5008acf614f7d38ef12720ff59e6112bf6241b7  docs/evaluation.md
94405bceb64071581dbba5b5d66fcc3293d06b131486afa1bfa55a1c0f6ad071  docs/runbook.md
bc49ffa3a77967a705d7b16059e87345cc73e659d1022c8bf1ac0379c65f4074  docs/service-limits.md
4eeedbebe76406bbe3234c61bf725a92c0cd5917f8b4845cc1321b673ea359dd  docs/threat-model.md
027812310872ec06614141a866fa2aa5e95ad0d5a487b4588ada90e64cf028e9  reports/final-report.md
a8a2c590c73f9b73f71c2623dfadb3c779eae7393c900c4b0d3a09a18d6209b9  reports/figures/d-load-throughput-latency.md
5ce7b4360cd584d4f152fbcf081b5feef507aa652e8757abeec772d99bbc75a1  reports/figures/e0-abstention-reasons.md
238f0b50f000498392396cbf8cd1307c7b1194b5f788fcb5a8e5f18c6f0fd76d  reports/deployments/20261126T075813Z-b4ac4421c8a4/apply.log
5ba50b8f59d5c365a0eb5901b9ff6f0ff340b95ee24648671bd2b83217e89a19  reports/deployments/20261126T075813Z-b4ac4421c8a4/deployed-images.json
bc3cf2be6050fb6d241d694262ceb1dfc4093adbcbe7322aca98330e1f13df49  reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md
ed3863819c9b86c74e1a55ac90a4ad90391ba308c4b3900a3971ceddf6431be7  reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment.json
22a4ef3e9666a17eb0ff8474dcddd124d6fb9d1bb2f0f725a1869ca00ce2c0ab  reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json
dd24b66c2a5b995f378c28f168e10949c984a1e123cba501bbdddfc43df351eb  reports/deployments/20261126T075813Z-b4ac4421c8a4/pre-deploy-state.json
99a31c0e0b104f066134cbe7137cab3948d5ea9e02c7c68a994bbf66d43b3581  reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json
8f26eadc4ea29ab7a8f92c66999da7df1720be5e11ae2d3365b561046533fd92  reports/releases/20261126T075813Z-b4ac4421c8a4.md
f84f1671f7837b490e52d0bfac32840f7f2536c419b9619e6914c716f981cf0a  docs/agent-runs/phase-15/plan-approval-13.md
6f7674d2b786d0f6dd75f641194bfb1e7133601cfe2725c9ba54dadcf6ad522f  reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json
645e7a1c98fbf7dd8f6c7d5e4a84c840455cdd4f954f7df761fae17e9ed538a8  reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md
3cbc901d2c7de7085bccd79d04158c56ec3cd2323a9601c7d9847e038009709f  reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/script-output.log
1bb42279e696c1f456f18186530d038754c1edadd4c9f82aa3d7ceb51b486ae7  reports/deployments/cleanup/20261127T041036Z/cleanup-mode-apply.log
29545de1bb0f2ae388fa8291c719df9c26310d7baea88e0589fef9fc2128b7b0  reports/deployments/cleanup/20261127T041036Z/cleanup-mode-plan.log
134d3fbed434ab9b76e5520243a9b5a7a9af61fdb19f36ef6d6c965a0ea4acaf  reports/deployments/cleanup/20261127T041036Z/cleanup-mode-tolerated.txt
da98d74a6db221addef39a2d211800ff29d03ff84e3b5e08adf33d381af243aa  reports/deployments/cleanup/20261127T041036Z/cleanup-mode.tfplan
e5dc476ba0c264a01611c0b2984977426f8fd6cc699bcc94cb61584934afdcbc  reports/deployments/cleanup/20261127T041036Z/destroy-apply.log
0f75cf692474a05e126d4e1c71e45c09473bd0ac1837fc2a81d45bf8bdfaf784  reports/deployments/cleanup/20261127T041036Z/destroy-plan.log
2c285eac44a629d5cb83c97cc2725be5ec0043f2a947d434ab4d7bb5cd0efed2  reports/deployments/cleanup/20261127T041036Z/destroy.tfplan
1d17bf8a03adccbeaac0ff838efc4477adf468a04807fc9dbc7960fcfd3e4b2f  reports/deployments/cleanup/20261127T041036Z/init.log
964591c8c6eef6fc405e9ba720e077a744e8e000eac913c857d698b1d3ed2d4c  reports/deployments/cleanup/20261127T041036Z/inventory-before.txt
1d17bf8a03adccbeaac0ff838efc4477adf468a04807fc9dbc7960fcfd3e4b2f  reports/deployments/cleanup/20261127T044752Z/init.log
ec276fb7dea1735e2dce84840174cb5bc6197ab4e6259e81ac3b9680c4cbbad8  reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md
b8c3c1cde249c5c8c60389f5437d98073c776535e9a62ebfbea6ac778d2c8d54  reports/deployments/cleanup/20261127T044752Z/inventory-before.txt
846030712b384604a41f8a2104f9cae57dcd09c79d5be92adaeaa65d2546cc88  docs/agent-runs/phase-15/agent-report-147.md
957ba63d54fefdf82617cabbaddb3b8bc72a18a00c49924e8f10f07803f24a1e  datasets/dataset-manifest.yaml
b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd  infra/config/scholarchain-config-course.yaml
2e78ae807522652a8739aeb592d4528b6ec62e337fac6c840bffeefd745346db  infra/terraform/.terraform.lock.hcl
096a8dd04ee5bd838214031974e897f8db02b28a8da7f82fa3a8ecbf0a2d6151  infra/terraform/versions.tf
f98a7d2aa6f1a8adf3b961b212fd2e9a55962d83e78bad5e81f7597e836de5ba  infra/terraform/iam.tf
71e46bc4e5288164d05a53b354b857ad247a5446ee0c4e0ffcf550dc37e3a6b9  docs/agent-runs/phase-17/test-report.md
f8db48ef8d1813cd051e65fea6a3f3b5e888ed7eefa72f1226a6b77e31924689  docs/agent-runs/phase-17/agent-report-02-docs-A.md
6ec2c5a4d02045524d52b9c4d141ffc969ba93da2ca9b67d0118330cd6aa68f2  docs/agent-runs/phase-17/decision-01-scope.md
cf6a365a06e911ce5631730a956ee3c360e6ad5732acec5bf97d939447fb4ba0  docs/agent-runs/phase-17/review-report-01.md
a6bf912f561bb9064934bfa6c68a0d80dc4f1ad7743b894de11b0b91e48ef2d0  docs/agent-runs/phase-17/agent-report-04-docs-repair.md
8071f43bb865e4830daaf218a62dff696e29869378a56797623cf61b3675b71b  docs/agent-runs/phase-17/review-report-02.md
b82af4cb19be1a14b9f649977f6b50a95fcdaf258486add84dcde992619ec12c  docs/agent-runs/phase-17/repair-02.md
a1c76968a326b7f76c5df9bf0b1723a0759208ddc3e6094fdd20522fa621cf25  docs/agent-runs/phase-17/agent-report-06-docs-repair-02.md
ffa4e581c1492daa920a7a64d7735b9817158465e1c01b3ab30590c37fcbc373  experiments/a-pipeline-baseline/raw/a-p15-10k-07-r1/run-record.json
586c70cac0ca59b9540ce79ceaa06eaae98449925a864b4b6329c90bdab971c7  experiments/c-embedding-backlog/raw/c-p15-10k-05-r1/run-record.json
0049bd2034acc7935459eccd6f1319ed2c9bd0da278b227cff30a2a791f25337  experiments/c-embedding-backlog/raw/c-p15-10k-05-r2/run-record.json
07ff9511076f30c37190112cc15d412ac55920bd3f5ffbe04d0e06e49ce439b1  experiments/d-query-load/raw/d-query-load-p15-10k-07-r1/run-record.json
b41cc4dc2d927985e37437459f9cb008885afc174e3f769fde81056c358adc85  experiments/d-query-scaling/raw/d-query-scaling-p15-10k-07-r1/run-record.json
98e4d428b4b86fd6bc3bc292389e3da95c577fc6e4c08367a617630142de00b5  experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/run-record.json
783c4bb00bd59c0f447ca42c330334f1a5e22aa876590f5a4cba27f579330b31  experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/explain.jsonl
1bbbc4279c7317899579d851383acb262f63ddd73531eea794dfccc7a208d169  experiments/f-failure-recovery/raw/f-p15-10k-07-r1/run-record.json
8041ad6916f11cba85f3a7af4d14f6608da4b91715fb94d185dcfc64f83f78e0  experiments/p16-answer-audit/raw/p16-answer-audit-r1/run-record.json
e81ef7f8675084e88db73b4c5bbad599c79e2702079c67dfc720331895200dd5  experiments/p16-answer-rating/raw/p16-answer-rating-r1/run-record.json
e44dddac6d03deedb55c6a207e79115e78709df57534b985122c04d430747a2f  experiments/p16-clean-build/raw/p16-clean-build-r1/run-record.json
eba27ce7395749379330e14b0af8dd0c25b1b0035ba06f4d841fe8f3bce33c02  experiments/p16-deploy-records/raw/p16-deploy-records-r1/run-record.json
3ea7def1e75d915752381d0d45b1283346b102cca8eded186ba7605af7bf89cc  experiments/p16-er-gold/raw/p16-er-gold-r1/run-record.json
b7e21523beece844fb92c8832ce7b958bd7427d798327da277d8216113341417  experiments/p16-factory-evidence/raw/p16-factory-evidence-r1/run-record.json
b9e111d3f7658c4fe7032c7f2c72323fcf85e214659cda23e1a718cec8a15dd9  experiments/p16-graph-integrity/raw/p16-graph-integrity-r1/run-record.json
ad3a45842e951f171885714187eb68989871715d1a6d995c10382eef854f57f7  experiments/p16-perf-tables/raw/p16-perf-tables-r1/run-record.json
9a6336c4650c9b5532cf6ac94af673034ea34ec709c1b99bb23ef48a76df18d5  experiments/p16-rag-benchmark/raw/p16-rag-benchmark-r1/run-record.json
242af5c88a2bf8bcbe12f73dcd6eeb01a145a24f72f3f3534ed56c1706b8c373  experiments/p16-repro-regen/raw/p16-repro-regen-r1/run-record.json
6235ce12c478cbb03af624f256a01729dc6a96fc781612c3ed59ac5a9cc9d8e1  experiments/p16-spark-known-graphs/raw/p16-spark-known-graphs-r1/run-record.json
d67afc3bb6e098c64e2d0d7e8642559797f26b15e8df0bd106e9750e0f4eda50  prompts/answer-synthesis/abstention-v1.txt
3f567e0350328c8445d16e182e16068f1d32c4cd86d0ebcfe47ff1db446c33a1  prompts/answer-synthesis/answer-synthesis-output-v1.schema.json
3d2ce955dd8187a13b90fa8cd8902a0c3c27a7291d23ac29a1e8980dcbccdca8  prompts/answer-synthesis/answer-synthesis-output-v2.schema.json
e37d45f945e984c4c03e591b8552470d11f9ced03ce3786cceb6bfd6b18bcac8  prompts/answer-synthesis/answer-synthesis-v1.txt
00ea5f8da225f32e7ed2c2c91d01fb9691e53e6aa12a3277fa0ad00ab0fcc6e8  prompts/answer-synthesis/answer-synthesis-v2.txt
9a8a4b62b6792793ef273e0df54bc8097d9b8376d617d89c722aa58493a83def  prompts/answer-synthesis/answer-synthesis-v3.txt
ec8965e2f851b64e9a92f35eb5d7176c6f7a90e8137c71b148a9930c4ea7b21b  prompts/answer-synthesis/answer-synthesis-v4.txt
18062e52fccbc395fbf9cb82236038b340d8c4402879953a56fa0fe60c78268e  prompts/answer-synthesis/answer-synthesis-v5.txt
23d8497d050ff031740fb42c6415094123872ec936cab6a8ac377185a74e820b  prompts/answer-synthesis/answer-synthesis-v6.txt
d1ecde8549d9b158fde9981548670a942a122f38895ad6dadb22cc40ecc37b49  prompts/answer-synthesis/graph-evidence-v1.schema.json
c89ed5b19a17f46c6efeb7add15e130a5b0cf89d363a69784396b6a3b1c7ec53  prompts/answer-synthesis/graph-evidence-v2.schema.json
9059b401c82b63f374babc52b2b5b7dc20a7446d9671386f964e7bccc28b9deb  prompts/answer-synthesis/metric-glossary-v1.txt
9756d08e32eebfa0d49dae5555ddad525afc81253649540a7c1859b2dc71b1fd  prompts/answer-synthesis/metric-glossary-v2.txt
4ec6097e081b27bf7e4fdbd431f03172e99a835500c58036f307db919b72b330  prompts/semantic-context/semantic-context-preamble-v1.txt
c00e874cf0b74675cdd672637d43e797f59f7e9ac373d8309dcd972a7ff9cbaf  prompts/semantic-context/semantic-context-v1.schema.json
```

The archived values are consistent with the earlier records: outputs.json `22a4ef3e...`, deployed-images.json `5ba50b8f...`, deployment.json `ed386381...`, smoke-test.json `99a31c0e...`, pre-deploy-state.json `dd24b66c...` and apply.log `238f0b50...` equal `deployment-report.md`. The three p15-10k-07 files equal `run-report.md`, and the config `b5803b33...` equals the run manifest and smoke X1.

The deployment plan file (`infra/terraform/.terraform/plans/course/20261126T075225Z-defaults/plan.tfplan`, sha256 `2fd39e49...`) is not in this block, because it is git-ignored and is not committed evidence. Its checksum was verified in section 3 (revision 1; not re-hashed for revision 2). The plans of the last applies, `cleanup-mode.tfplan` and `destroy.tfplan`, are committed and are in the block above.

## 9. Release status

| Item | Status |
|---|---|
| Running system | **None.** The course environment was destroyed (section 3). This is not a released, running system |
| Release candidate b4ac442 | `reports/releases/20261126T075813Z-b4ac4421c8a4.md`: "Deployment status: SUCCEEDED. This is a release candidate pending human release approval." **No committed record documents a human release approval** (`docs/agent-runs/phase-17/correction-01-starting-state.md`) |
| Tested commit vs deployed commit | 7533bfb is not b4ac442. `infra/**` (3 files) and `scripts/**` (16 files) changed. The image inputs did not change (section 1). The `iam.tf` ListBootstrapActions grant was not in deployment plan `2fd39e49`. It was applied by the cleanup X2 cleanup-mode apply and destroyed by X3 (section 3) |
| Final gate "Terraform validates and the archived plan matches the deployed environment or documented final state" | Validate: part A replayed `terraform fmt -check -recursive` and `terraform validate`, both exit 0. Plans: `2fd39e49` is the last **deployment** plan, and it did not contain the `experiment_operator` ListBootstrapActions grant. The last Terraform applies were the cleanup X2 cleanup-mode apply, which applied the grant (`cleanup-mode-apply.log` lines 88-89), and the X3 destroy. Both ran from a0acffc, whose `.tf` files are identical to 7533bfb. Their archived plans are `cleanup-mode.tfplan` and `destroy.tfplan`. The human then ran a targeted destroy of the last 3 resources. Final state: destroyed, 0 managed resources in Terraform state (`reports/deployments/cleanup/20261127T044752Z/`, 2026-11-27). Not re-read in Phase 17 |
| Final gate "The bounded pipeline can be rerun" | **Not performed in Phase 17** (decision-01: the human chose not to run `scripts/run-bounded-pipeline.sh --local`). Last cloud run: p15-10k-07 (2026-11-26) |
| Final gate "Release manifest is complete" | This file. Fields still open: the Phase 17 documentation commit, the human release decision, and the MISSING values listed below |
| MISSING values | Terraform binary version of the part A replay (not recorded). OpenCitations sha256 (never retrieved). Job jar bytes (no longer on disk; recorded checksums only) |
| **Human release decision** | **HUMAN TO FILL IN:** decision `____________` (for example: accepted as the final course submission state / not released), by `____________`, on `____________`, commit `____________` |
