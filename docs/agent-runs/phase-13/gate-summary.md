# Phase 13 gate summary (assembled by the orchestrator for the human gate)

This is not the human gate record. The human architect writes `human-gate.md` and `commit.txt`. Nothing in Phase 13 has been committed, applied or deployed.

## Phase gate status (spec Phase 13)

| Gate condition | Status | Evidence |
|---|---|---|
| A clean checkout can run all non-cloud validation through the documented script | **Met**, with two caveats | `./scripts/check.sh` (11 gates, no AWS call, AWS credentials unset and IMDS disabled) passed 11/11 in a fresh clone at `/home/daniel/Projects/ScholarChain-clean-checkout` (agent-report-02, run 3).<br>Caveats:<br>- the clone shared this machine's sbt, ivy and coursier caches, so Maven downloads were not exercised (the Terraform provider was downloaded fresh);<br>- that clone run is at the repair 01 state. Repair 02 changed only self-tests and one `find` predicate in `scripts/lib/evidence.sh`, and the final working-tree run after repair 02 passed 11/11 (agent-report-05).<br>The first clone attempt under `/tmp` failed G1 only, because guard-ownership.sh allows every path under /tmp (repair-01). A checkout must not live under /tmp. |
| Terraform planning is reproducible and the plan checksum is archived | **Met** | `scripts/plan.sh` re-planned at the same inputs: defaults 270/0/0/0 (twice), all toggles 329/0/0/0, identical to Phase 12. 0 stateful replacements, 32 IAM creates, high-cost 0 and 21. `summary.json`, `plan.txt` and metadata are identical across runs; the checksum differs per plan file, because the plan zip embeds timestamps. That is why approval binds one file's checksum.<br>Archived by deploy-engineer in `reports/deployments/phase-13-plan/evidence/` (agent-report-03): defaults `b1e4160b04163f91565f253e5b10ad68b06dd010841c04ed88672f0e9dd3181f`, all toggles `7a026f18ee9ef5056fb3de65143124668643e1dae712cdea8810c63f55afd5aa`. These are **review plans** (dirty tree, local backend, placeholder address); deploy.sh refuses them by design. |
| Deployment cannot proceed without the documented human approval | **Met (by code and review; not executed)** | deploy.sh's clean-tree, plan-metadata, checksum, committed-approval-record and account gates are unchanged. New gates fire before any mutation (review-report-01, -02 and -03). The same pattern was observed at run time for experiments: run-experiment.sh refused an uncommitted manifest with exit 21 and created no raw directory (agent-report-04). |
| Smoke tests exercise a real bounded collaboration query | **Implemented and tested offline; the live run is Phase 14** (human decision 2026-11-11) | smoke-test.sh adds a bounded SYNC `POST /v1/query` (window 2015-2024, top 5, Idempotency-Key), an evidence fetch for a cited claim, an idempotent replay (header, queryId and answer hash), a 409 conflict, a 400 error path, and the plan bounds (100/50/6). The shapes come from modules/services and modules/core, verified by the reviewer. 106 offline self-tests with stub aws/curl; every X1 condition is mutation-tested. Readiness is inferred from served requests (accepted limitation). |
| The same scripts are used in the README reproduction instructions and final demonstration | **Pending, Phase 17** | `scripts/README.md` documents command lines, environment variable names, approval points, evidence paths and rollback behaviour. documentation-engineer writes the README reproduction text from it in Phase 17. |

## Reviews and repairs

| Round | Verdict | Findings |
|---|---|---|
| review-report-01 | REQUEST_CHANGES | F1 (major) the CloudWatch export passed the response through argv (E2BIG); F2 (major) archive sources were not confined (credential copy possible); F3, F4, F5 minor; F6-F8 nits |
| repair-01 (agent-report-02) | | All fixed, each with a self-test shown failing against the reverted code. F5 (file modes) was done by the human. |
| review-report-02 | **APPROVE** | R1 nit (X1 test strength) |
| step 2 operator runs (agent-report-03, -04) | | S1 (minor) nested SHA256SUMS left out of the archive's checksum list |
| repair-02 (agent-report-05) | | R1 and S1 fixed, with mutation proofs |
| review-report-03 | **APPROVE** | T1, T2 nits (test strength only): T1, the throwaway-repo self-test does not unset `GIT_DIR`/`GIT_WORK_TREE`; T2, one archive assertion is vacuous |
| repair-03 (agent-report-06) | | T1 and T2 fixed at the human's instruction, each shown failing against the unfixed code in scratch copies |
| review-report-04 | **APPROVE** | none. **No open findings remain.** |

## Orchestrator-observed verification

- File modes: `scripts/run-experiment.sh` and `scripts/archive-evidence.sh` are 755 (stat, 2026-11-12).
- The final `check.sh` run is `target/check/20261112T210913Z-109fb36e1b92`: 11/11 passed, finished 2026-11-12T21:57:44Z. review-report-04 confirmed that it started after the last edit under `scripts/**`.
- Final `sbt check` (in G5): 0 failed. Per project 381, 381, 140, 425 (2 ignored), 292 (3 ignored), 196, 116, 286, 137, 15, 5. That is 2374 passed, 5 ignored, the same as Phase 12. Script self-tests 319 passed, 0 failed (evidence 104, experiment 81, metrics 16, docs 12, smoke 106).

## Step 2 operator runs

- **experiment-engineer** (agent-report-04):
  - `run-experiment.sh --help` exit 0; example manifest valid; uncommitted manifest refused with 21 (also with `--dry-run`), no raw directory; `command` key refused with 25; URL refused with 25.
  - `run-bounded-pipeline.sh --local` exit 0: Hadoop, entity resolution and Spark ran with no AWS access. Manifest `target/bounded-pipeline/20261112T194053Z/run-manifest.json` (`bounded-pipeline-run-v2`, with dataset snapshots, run IDs and output locations).
  - Not shown at run time: the dirty-tree refusal (exit 20), because the manifest gate runs first. It is covered by a library self-test (repair 02).
  - The Spark `configHash` differs from the manifest's `configSha256` by design: canonical content versus file bytes (agent-report-05).
- **deploy-engineer** (agent-report-03):
  - Evidence archive created and `sha256sum -c` 10/10 OK. No plan.tfplan, state or credential file.
  - `scripts/cleanup.sh --env course --dry-run` **failed, exit 40**: `InvalidClientTokenId` at STS, because the session's default credentials are invalid. Nothing was written. Not a script defect: cleanup.sh uses the default credential chain, while plan.sh explicitly uses `SCHOLARCHAIN_AWS_READONLY_PROFILE`.

## Decisions for the human at the gate

1. **Cleanup dry run: done by the human** (step-02-cleanup-human.md). `reports/deployments/cleanup/20261112T203910Z/inventory-before.txt` shows no ScholarChain resource in the account, which is the pre-deployment baseline. Decide whether to commit it with the phase.
2. **`experiments/example-query-load/manifest.json`** (untracked; its notes say "EXAMPLE ONLY, NOT APPROVED"): commit it as the schema example, or delete it.
3. **`reports/deployments/phase-13-plan/evidence/`** (untracked; records `treeDirty: true`, and its top-level SHA256SUMS predates the S1 fix): commit it as is, or have deploy-engineer re-archive after the commit under a new ID.
4. **T1/T2 nits: fixed** (repair-03, review-report-04 APPROVE).
5. **`/home/daniel/Projects/ScholarChain-clean-checkout`** (a full clone with build output) can be deleted once you no longer need it as evidence.

## Carried into Phase 14

- Create the smoke-test API key and add its digest to the API-key secret. Export `SCHOLARCHAIN_SMOKE_API_KEY` and `SCHOLARCHAIN_API_BASE_URL` for deploy.sh (gate 5 requires them when services and ingress are on).
- Make the deployable plan at the clean Phase 13 commit with the S3 backend (`scripts/plan.sh --env course`), then follow the committed approval-record flow in `infra/terraform/README.md`.
- Fix the session's default AWS credentials, or set `AWS_PROFILE`, before any deploy-engineer AWS step.
- Optional (Phase 15): a retrieval-mode selector for experiment E (service-engineer / rag-engineer), and a CloudWatch export of Neptune, vector and LLM latency for experiment D.

## Files in the Phase 13 change set

- Modified: `infra/terraform/README.md`, `infra/terraform/outputs.tf` (2 outputs, no resource), `scripts/{cleanup,deploy,plan,run-bounded-pipeline,smoke-test}.sh`, `scripts/lib/{common,provenance}.sh`.
- New: `scripts/{check,package,run-experiment,archive-evidence}.sh`, `scripts/README.md`, `scripts/lib/{evidence,experiment,metrics}.sh`, `scripts/tests/**` (runner, harness, stubs, 5 test files).
- Evidence: `docs/agent-runs/phase-13/` (prompt, step-02, step-02-cleanup-human, agent reports 01-06, review reports 01-04, repairs 01-03, this summary). Pending your decisions: `experiments/example-query-load/`, `reports/deployments/phase-13-plan/`, `reports/deployments/cleanup/20261112T203910Z/`.
