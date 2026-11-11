# Phase 12, repair 09: steps 2 to 4 complete; reorder of steps 5 and 6; infra work order

## Status after steps 2 to 4

- **storage-engineer** (`agent-report-06.md`): D2 S3Layout and the D5 loader entry point `StorageLoaderMain` (neptune-load, metrics-load, name-index-load, vector-load).
- **rag-engineer** (`agent-report-07.md`): the D5 embedding entry point `RagEmbeddingMain` (embed-enqueue, embed-work). It found that the SparkStage path in infra is wrong.
- **hadoop-engineer** (`agent-report-08.md`, `agent-report-10.md`): D2 `raw-layout-v1`.
- **domain-engineer** (`agent-report-09.md`): the core contract wording and load-time glob validation.
- **test-engineer** (`test-report-01.md`): adversarial fixtures moved to raw-layout-v1, plus one new layout test. **`sbt check` is green**: 2369 passed, 0 failed, 5 ignored (pre-existing), and `.last-test-run` was touched at 2026-11-10 19:48:45.
- **Orchestrator `sbt check` (19:28-19:34), run to satisfy the Stop hook:** 10 projects green. `adversarialTests` failed to compile because test-engineer was editing that file during the run. test-engineer's later run supersedes it. Log: `/tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/orch-check.log`.

## Reorder

repair-05 had build-engineer (step 5) before infra-engineer (step 6). D1, however, has build-engineer package a config file that infra-engineer writes, so infra-engineer now goes first:
- **New step 5, infra-engineer:** D1 config file, D2, D3, D5 wiring, account ID, re-plan.
- **New step 6, build-engineer:** package `infra/config/scholarchain-config-course.yaml` into the services image, and add a build-policy check that the packaged file loads with the `core` config loader.

## Guard over-blocks observed in this phase (follow-up for factory-engineer; not blocking)

1. code-reviewer: a `grep` on `scripts/cleanup.sh` was refused (review-report-04). Not reproduced.
2. hadoop-engineer: a python3 heredoc that edits test files was refused as a gated-script execution (agent-report-10).
3. test-engineer: a shell-variable file path, and a sed script with `$/d` and `$( )`, were refused (test-report-01).
4. Orchestrator: `find ... -not -path '*/target/*'` combined with `pgrep` was refused, because the glob was read as possibly naming a gated script (the D4 whole-command rule).
5. Pre-existing: `guard-dangerous.sh` fails open if `_lib.sh` is missing (review-report-04).
