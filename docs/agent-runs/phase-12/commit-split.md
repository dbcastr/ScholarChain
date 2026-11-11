# Phase 12: commit split (human decision, 2026-11-11)

Human decision: "Ok lets keep phase 12, infra agent work only. Then we will make a follow up as a seperate commit."

The orchestrator prepares the lists below. The human architect stages and commits; agents never commit.

## Commit 1: Phase 12 (infra-engineer only)

Paths:
- `infra/**`: the Terraform root and bootstrap modules, both `.terraform.lock.hcl` files, the environment tfvars, the backend example, `infra/config/*`, the EMR bootstrap and step scripts, the README.
- `scripts/**`: plan, deploy, rollback, smoke-test, run-bounded-pipeline, cleanup, `lib/common.sh`, `lib/provenance.sh`.
- `docs/agent-runs/phase-12/**`: all phase evidence, including this file and, when the human writes them, `human-gate.md` and `commit.txt`.
  - Evidence stays in one directory so that its cross-references keep working.
  - The reports of the other owners (agent-report-04 to 10, 12, 13, 15, 17, test-report-01, review-report-04 and ratification-d4.md) describe code that lands in commit 2.

The plan checksums stay valid. Terraform reads only `infra/terraform`, `infra/config` and `infra/emr` (config.tf:16, emr.tf:49-60), and plan.sh copies only `infra/`. So the plans to sign are unchanged:
- defaults: 988da00f1c3ba55f935db2d2ce65c4ffdeb8a91ea92112fc8cb81514b849ef5f
- all toggles: 7c1486ef0ce69c010559d0b224978ab8f6d6ddb1fad7580d8f8c69b2cc2dac9c

Known consequence: commit 1 on its own is not runnable end to end. Nothing is applied or deployed before Phase 14, so this is consistency only:
- the pipeline task definitions name `StorageLoaderMain` and `RagEmbeddingMain`, which arrive in commit 2;
- `scripts/lib/provenance.sh` checks jar manifest stamps that the build writes only after commit 2 (`project/JobProvenance.scala`);
- `run-bounded-pipeline.sh --local` reads `modules/hadoop/local-raw-zone/` and expects raw-layout-v1 support in Hadoop, both from commit 2.

The Scala sources in commit 1 are identical to HEAD 26e878b, which passed `sbt check` at the Phase 11 gate. The orchestrator did not run `sbt check` on the commit-1 tree by itself.

## Commit 2: Phase 12 follow-up (the other owners' D1-D5 and review-fix work)

| Owner | Paths | Evidence |
|---|---|---|
| factory-engineer (D4, ratified) | `.claude/agents/{code-reviewer,deploy-engineer,infra-engineer}.md`, `.claude/hooks/{guard-dangerous,test-hooks,validate-agent-files}.sh`, `.claude/settings.json`, `docs/agents.md` | agent-report-05, review-report-04, ratification-d4.md |
| build-engineer | `build.sbt`, `project/JobProvenance.scala`, `project/DeployConfig.scala`, `packaging/services/Dockerfile` | agent-report-04, agent-report-12 |
| domain-engineer | `modules/core/**` (HadoopConfig glob validation, example yaml, ConfigSuite) | agent-report-09 |
| hadoop-engineer | `modules/hadoop/**` (RawLayout, PipelineDriver, NormalizeJob, configs, `local-raw-zone/`, tests) | agent-report-08, agent-report-10 |
| storage-engineer | `modules/storage/**` (loader CLI, S3Layout, MetricsLoader, VectorLoader, VectorWriter, StorageComponents, ResearcherNameIndexLoader, tests) | agent-report-06, -15, -17 |
| rag-engineer | `modules/rag/**` (embedding CLI, RetryingEmbedder, SemanticUnits, tests) | agent-report-07, agent-report-13 |
| test-engineer | `tests/adversarial/**` (AdversarialPipelineSuite) | test-report-01 |

The verified state is commit 1 plus commit 2, which is exactly the working tree:
- `sbt check` passed: 2374 passed, 0 failed, 5 ignored (agent-report-17);
- review-report-06: APPROVE.

## Suggested commands (human)

The index currently has some paths staged from before the reset, including `build.sbt` and `project/JobProvenance.scala`. Clear the index first, so commit 1 holds only infra-engineer's work:

```text
git restore --staged .
git add infra scripts docs/agent-runs/phase-12
git status            # check: only infra/, scripts/, docs/agent-runs/phase-12/ are staged
git commit            # e.g. "phase-12 infra-engineer: AWS infrastructure in Terraform and operational scripts"

# human gate record, as in earlier phases (human-gate.md, commit.txt)
git commit            # e.g. "human-gate: phase 12"

git add .claude/agents .claude/hooks .claude/settings.json docs/agents.md build.sbt project packaging modules tests
git status            # check: nothing unintended; .claude/settings.local.json and .claude/.last-test-* stay out
git commit            # e.g. "phase-12 follow-up: D1-D5 cross-module changes and review fixes"
```

Before the second `git add`, check that `.claude/settings.local.json`, the test markers, `target/` and `.terraform/` are untracked or ignored. They are not in the current `git status` list, so they are ignored today.
