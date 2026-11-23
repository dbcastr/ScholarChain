# Phase 15 repair 05: findings of reviews 07a and 07b, fixed before commit C2

Routed by the orchestrator on 2026-11-22.

- **Triggers:**
  - review-report-07a: APPROVE, with 2 minor findings;
  - review-report-07b: REQUEST_CHANGES, with 1 major and 5 minor findings.
- **Why fix before the commit** (orchestrator default; reversible):
  - The major finding would invalidate the human's laptop run after its longest step.
  - The C..P rule refuses a pipeline run when infra/**, scripts/** or experiments/** change after the deploy.
  - Module fixes need a rebuilt image anyway, so fixing now costs nothing extra.
- **Order:** the human limits parallel agents to 2.
  1. dataset-engineer with storage-engineer;
  2. entity-resolution-engineer with experiment-engineer;
  3. infra-engineer last, with the final full ./scripts/check.sh over the whole tree.
- **Re-review:** after the repairs, one code-reviewer checks only the repaired lines.

| # | Source | Severity | Owner | Location | Change |
|---|---|---|---|---|---|
| 1 | 07b-1 | major | dataset-engineer | datasets/README.md:90; subset-dblp.sh:84; sc_acquire.py:216-230 | Put the venue lists under `$W`. Refuse a dirty tree, or venue or input files inside the repository, before each generator starts, so the human finds out before the long steps. |
| 2 | 07b-2 | minor | dataset-engineer | sc_acquire.py:1733, :1567; dataset-manifest.yaml:495 | Make the provenance text match the code: "no email:email element". Or make the code match the stronger text. Pick one and test it. |
| 3 | 07b-3 | minor | dataset-engineer | sc_acquire.py:2175-2179 | Cross-check every uploaded batch (OpenAlex 50K works and entities; every 10K Crossref and OpenAlex filter batch) against its retrieval or filter YAML SHA-256. Add a tamper test. |
| 4 | 07a-1 | minor | storage-engineer | BoundedParallel.scala:125-130 | Catch every Throwable in the worker: record it, set `stopped`, rethrow it after join. Add a test with a fatal Error. Make the scaladoc true. |
| 5 | 07a-2 | minor | entity-resolution-engineer | ResolveCli.scala:44-56 | Either use an encoder with `onMalformedInput(REPLACE)` and `onUnmappableCharacter(REPLACE)` to keep the old bytes, or qualify the claim. Preferred: keep the old bytes, with a test using an unpaired surrogate. |
| 6 | 07b-6 | minor | experiment-engineer | experiments/README.md:56, :146, :158; b-pipeline-burst notes | Embed-enqueue is 8192 MiB on both inputs. The 10K and 50K runs differ in input globs, the export limit (unset against 2,500,000) and the ER heap (10g against 12g). |
| 7 | 07b-4 | minor | infra-engineer | infra/terraform/README.md:704; variables.tf:948; run-bounded-pipeline.sh:193-194 | 720 minutes is this project's validation bound on `pipeline_timeout_minutes`, not a Step Functions maximum. |
| 8 | 07b-5 | minor | infra-engineer | infra/terraform/README.md:108 | Name the per-input differences: globs, export limit, ER heap. |

Gates:
- Each owner runs its own gate.
- infra-engineer runs the final full ./scripts/check.sh after every other repair has landed, with no file changing during it.
- Rerun evidence: agent-report-27 onwards.
