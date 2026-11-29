# Phase 17 agent report 03: deploy-engineer, release manifest (verbatim)

```text
STATUS: COMPLETE
OWNER: deploy-engineer
WORK ORDER: Phase 17 final release manifest, written only from committed or archived evidence. No deployment, no script execution, no AWS or aws-mcp calls (offline by decision-01).

I wrote the manifest with all 9 required sections. Fields that are still open are marked HUMAN TO FILL IN or MISSING.

Findings you need to know:

1. **The tested commit is not the deployed commit.** I compared b4ac442 (deployed) with 7533bfb (tested) using `git diff --stat ... -- modules build.sbt project packaging prompts infra scripts`: 19 files changed, 3055 insertions(+), 98 deletions(-).
   - `modules/**`, `build.sbt`, `project/**`, `packaging/**` and `prompts/**` have 0 changes. The `prompts/` tree hash is `a3fc88e7...` at both commits.
   - `infra/**` has 3 changed files: `infra/terraform/README.md`, `infra/terraform/iam.tf` and a `.tftest.hcl` file.
   - `scripts/**` has 16 changed files: `cleanup.sh`, `run-experiment.sh`, `check.sh`, their libraries and tests. `deploy.sh`, `rollback.sh`, `smoke-test.sh` and `run-bounded-pipeline.sh` are unchanged.
   - The service image is built from `app.jar` plus `infra/config/scholarchain-config-course.yaml` (`packaging/services/Dockerfile` lines 27 and 35). None of those inputs changed, but the image was not rebuilt, so whether a rebuild gives the same digest is not verified.
   - `iam.tf` adds `elasticmapreduce:ListBootstrapActions` to `experiment_operator`. Commit 558745d calls it "unapplied", and no deployment record exists after b4ac442. So the Terraform configuration at 7533bfb differs from what plan 2fd39e49 applied.
2. **Plan checksum verified.** `sha256sum plan.tfplan` in the git-ignored local plan directory `infra/terraform/.terraform/plans/course/20261126T075225Z-defaults` gives `2fd39e49cb34476489d948a5345ae52aec36be10c682f43887a29d594c63fec3`. It matches `plan.sha256`, `metadata.json`, `deployment.json` and `plan-approval-13.md`. Terraform 1.17.1, AWS provider 6.72.0.
3. **The jars and image used different builds.** p15-10k-07 ran jars built at 0825c30, and its pipeline tasks ran the 7a29e24 image (digest `848a2b89...`, task definitions `:25`), not the b4ac442 image. b4ac442 only rebound the services to that run's ER and graph run IDs. Between 0825c30 and b4ac442, only `infra/terraform/environments/course.tfvars` and `scripts/run-experiment.sh` changed among the deployable paths.
4. **Runtime prompt version found.** The b4ac442 release record says the runtime prompt version "was not read". I took it from `experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/explain.jsonl`, which is bound to b4ac442's outputs.json: `promptVersions` shows answer-synthesis-v6, semantic-context-preamble-v1 and abstention-v1, and `modelId` is `us.anthropic.claude-haiku-4-5-20251001-v1:0`.
5. **The job jars are gone from disk** (`ls`: No such file or directory), presumably removed by the `sbt clean check` runs. Only the recorded jarProvenance checksums remain. They were not rebuilt in Phase 17.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/reports/releases/phase-17-final-release-manifest.md
- I did not write a JSON twin. Existing `reports/releases/` records are Markdown only, and a second file would have to be kept in step every time the checksums are refreshed.

FILES MODIFIED: none. No existing release or deployment record was edited.

COMMANDS RUN (read-only):
- `git status --porcelain`, `git rev-parse`, `git diff --stat` / `--name-only` (b4ac442..7533bfb and 0825c30..b4ac442, per path), `git log --oneline`, `git merge-base --is-ancestor`, `git check-ignore -v`.
- `sha256sum` on the plan file, the documentation, the evidence, the experiment run records and the prompts.
- `cat`, `sed -n`, `grep`, `ls`, and `python3 -I -c` JSON readers on archived files (outputs.json, smoke-test.json, the e0 run-record).
- Three commands were refused by the guard: a loop with a glob plus python, a grep regex read as naming cleanup.sh, and a `$B..$H` glued expansion. I did not retry variants; I used plain literal commands instead. These are known over-blocks, not defects.

TEST RESULTS: No smoke test was run (offline). From the evidence:
- Archived smoke test of b4ac442: 77/77 passed, failures 0 (recounted from smoke-test.json).
- test-report: `sbt clean check` 2726 passed, 0 failed, 5 ignored, in the clean clone and in the working tree.
- Hook regression: 796 passed, 0 failed.
- deploy-engineer did not run sbt.

VALIDATION RESULTS:
- The recomputed sha256 of the archived deployment files (outputs `22a4ef3e...`, deployed-images, deployment.json, smoke-test, pre-deploy-state, apply.log) match deployment-report.md.
- The p15-10k-07 files match run-report.md.
- The config sha256 `b5803b33...` matches the run manifest and the smoke test.

PREFLIGHT: Not applicable; nothing was executed. HEAD is 7533bfb. The tree is not clean, which is expected: it holds the Phase 17 documentation plus this new file.

DEPLOYED REVISIONS AND IMAGE DIGESTS (historical; the environment is destroyed):
- Image `sha256:a9d266bc482fd000ccc0694776e2025cb993a9819c97d7da8ab703d8d2a52d51`, tag b4ac442..., repository `${var.project}/${var.environment}/services` (`scholarchain/course/services`).
- All 9 task-definition families at `:26`.

HEALTH AND ALARMS: Nothing is live, so none were read. The 2026-11-27 after-inventory shows 0 managed resources in Terraform state, and nothing in its "still billing" category.

ROLLBACK ACTIONS: none.

ASSUMPTIONS:
- "docs/*.md" means the top-level `docs/*.md` files except `docs/agents.md`. Those are the only Phase 17 documentation paths in git status.
- Phase 16 runs with no outputsFile in their run record are labelled "offline".

RISKS:
- The documentation checksums go stale if code review changes any document. The manifest gives one `sha256sum` command to regenerate them, and the first 13 lines of the block are the documentation files.
- The "destroyed" final state was last read on 2026-11-27 and not re-checked (offline).
- The untagged IAM role `ScholarChain` exists outside Terraform.

MANUAL ACTION REQUIRED (human):
- Fill in the Phase 17 documentation commit (section 1) and the human release decision (section 9).
- Decide whether to keep or remove the `ScholarChain` IAM role.
- No committed record documents a release approval for b4ac442. The manifest does not imply one.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: human review of the release manifest. If the documentation changes after code review, ask me to refresh the checksum block. Archive under docs/agent-runs/phase-17.
```
