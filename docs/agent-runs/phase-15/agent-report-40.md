# Phase 15 agent report 40: infra-engineer, final check for commit C3

Archived by the orchestrator on 2026-11-23, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-17-infra.md, item C3 final gate, run after your message that dataset-engineer had finished (agent-report-39).

The final `./scripts/check.sh` passed all 12 gates (exit 0), and `checkDeployConfig` loaded the 10k deployed config. Nothing in the tree changed while it ran.

## Final check.sh
- Check path: `target/check/20261123T213013Z-5c4c1dd52191` (commit 5c4c1dd52191b84f50849066529447d9498cc8e8, dirty tree).
- Full log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/check-wo17.log
- No other JVM was running when it started. It ran once and was not interrupted or restarted.
```
    G1 PASS 15s agent constitution (validate-agent-files.sh)
    G2 PASS 163s hook regression cases (test-hooks.sh)
    G3 PASS 1s JSON configuration parse
    G4 PASS 0s hook syntax (bash -n)
    G5 PASS 880s sbt check (format, build policy, compile, tests, contract tests, markTestRun)
    G6 PASS 134s dataset validation (offline)
    G7 PASS 0s shell syntax (bash -n) of scripts/, stubs and infra/emr/
    G8 PASS 33s shellcheck -x -P SCRIPTDIR -S style
    G9 PASS 850s script self-tests (stub aws and curl; registry access only for an uncached pinned provider)
    G10 PASS 0s terraform fmt -recursive -check
    G11 PASS 14s terraform init -backend=false and validate
    G12 PASS 1s experiment derivation self-tests (test_derive.py, python3 -I)
CHECK RESULTS target/check/20261123T213013Z-5c4c1dd52191
==> [check] RESULT PASS all 12 gates passed
```

**checkDeployConfig loaded the 10k file.** Line from G5:
`checkDeployConfig: OK (infra/config/scholarchain-config-course.yaml sha256=d6b42464b01cce917876d468de938a0151b9e5c6c13e932cc6446eda4816bb39, 33 placeholders covered, loaded by ConfigLoader.load then ScholarChainConfig, ServicesRuntimeConfig, ServicesConfig, HadoopConfig, EntityResolutionConfig, GraphAnalyticsConfig; ...)`
- That sha256 is the 10k input's: `infra/config/inputs/scholarchain-config-course-10k.yaml` = `d6b42464...`.
- G5 also printed "markTestRun: all check steps passed; touched .../.claude/.last-test-run".

Other lines from the log:
- G6: "validate-return: OK (return set; 11 provenance files, cross-file checks, privacy scan)" and "validate-datasets: OK".
- G7: "bash -n: 54 files checked". G8: "shellcheck: no findings".
- G9: "RESULT PASS 24 test files". Within it, test-config-course-inputs passed 25 of 25 (including the new C5 upload checks) and test-terraform-course-inputs passed 25 of 25.

## Tree hashes before and after check.sh
| | Before | After |
|---|---|---|
| `git diff HEAD` sha256 (150,334 bytes) | `fd5e5f68af285232a9371a5f897f6ab90267c0a268129ad5a9bb5e391b5f4a34` | `fd5e5f68af285232a9371a5f897f6ab90267c0a268129ad5a9bb5e391b5f4a34` |
| Untracked content outside `docs/` (17 files) | `954017825ac91b0891f6cbc05e78a3f885f0ed52bfdfca582ca17c0d5b050e2f` | `954017825ac91b0891f6cbc05e78a3f885f0ed52bfdfca582ca17c0d5b050e2f` |

- Both hashes are unchanged, so nothing changed under source control and no untracked file outside `docs/` changed during the run.
- How the untracked hash is defined: sha256 over the sorted sha256sum-format lines (`<file sha256>  <path>`) of `git ls-files --others --exclude-standard`, for paths outside `docs/`.
- Why it excludes all of `docs/` rather than just `docs/agent-runs`: the guard refuses any command that names `docs/agent-runs`, and it also refused an `xargs sha256sum` pipeline. So I used a read-only Python helper, /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/tree_hash.py.
- Every untracked file under `docs/` is phase evidence under `docs/agent-runs/`: 5 before the run and 6 after. The added file appeared during the run; I did not create it, and it is outside both hashes.

FILES CREATED: none in this step. Earlier in this work order: /home/daniel/Projects/ScholarChain/scripts/tests/lib/config-upload.py
FILES MODIFIED: none in this step. The work-order files are the ones listed in my previous report.

COMMANDS RUN:
- `python3 -I .../scratchpad/tree_hash.py <repo>`, before and after the check
- `git status --short`, `free -m`, and a `ps` check for JVMs
- `./scripts/check.sh`, once, in the background
- `grep` on the check log
- The guard refused two commands, and I did not retry either as a variant:
  - a hash pipeline that named `docs/agent-runs`;
  - an `xargs -d` pipeline.

TEST RESULTS: check.sh passed all 12 gates, with G9 running 24 script test files. The earlier individual runs are in my previous report.
VALIDATION RESULTS:
- fmt: G10 PASS.
- validate: G11 PASS.
- bash -n: G7 PASS (54 files).
- shellcheck: G8 PASS.
- checkov (earlier this work order): 770 passed, 0 failed, 23 skipped.

PLAN SUMMARY (unchanged from my previous report; local backend, review only):
- add=343, change=0, destroy=0, replace=0.
- 0 stateful replacements.
- 34 IAM creates, all against the empty state; no IAM file changed.
- 8 high-cost creations and 1 capacity increase.
- PLAN CHECKSUM sha256:fb1f084f471d5ac2b3dcc7819f8e31a337fa9305694a1770a346b27b5b979671
- PLAN DIRECTORY infra/terraform/.terraform/plans/course/20261123T210609Z-defaults
- No S3-backend plan was run.

REQUIRED ENVIRONMENT VARIABLES (names only): SCHOLARCHAIN_AWS_READONLY_PROFILE; TF_VAR_budget_notification_email and TF_VAR_ingress_allowed_cidrs (deploy plans).

HUMAN APPROVAL POINTS (unchanged):
1. Sign off the switch to the 10K input for deploy 1, at config sha256 `d6b42464...`. It needs an S3-backend plan, your approval of it, and a new services image.
2. Each run now reads about 2.25 GB of raw input instead of KB-scale samples, so EMR time and S3 request costs grow with it.
3. Before deploy 2, decide on `emr_stage_timeout_minutes` (or `emr_max_capacity_instances`) for 50K using deploy 1's measured HadoopStage time. My estimate for 50K is 35-50 minutes against the 60-minute limit; I changed nothing.
4. `datasets/subsets/subset-v2/` has to be committed in this phase, because test C5 reads it.

ASSUMPTIONS: as in my previous report. The ORCID split precedence and the per-node container count are not verified on the cluster.

RISKS: as in my previous report:
- 50K HadoopStage timing.
- ER memory with real ORCID records is not measured.
- The C3 and C5 tests read files owned by dataset-engineer, so a later change there can fail them.

MANUAL ACTION REQUIRED: code review of the infrastructure diff, human sign-off of the approval points, and the commit (by the human).

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: code review of the infrastructure diff and human sign-off of the plan. No apply.
