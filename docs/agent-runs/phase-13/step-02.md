# Phase 13, step 2: operator runs of the guard-bound scripts

Assembled by the orchestrator after review-report-02 (APPROVE). The human set mode 755 on `scripts/run-experiment.sh` and `scripts/archive-evidence.sh` (F5) on 2026-11-12. The orchestrator observed it with `stat`.

The purpose is to exercise, by their bound operators, the non-mutating paths of scripts that infra-engineer was not allowed to execute. No cloud mutation is permitted. No experiment is run.

## 2a. experiment-engineer

1. `./scripts/run-experiment.sh --help`.
2. Write one example manifest, `experiments/example-query-load/manifest.json`, following the schema in the `run-experiment.sh` header and `scripts/README.md`. Mark it as an example in its own fields where the schema allows. Use the smallest bounds the schema permits. It stays uncommitted.
3. Run `run-experiment.sh` against it and record the refusal: it must refuse an uncommitted manifest and a dirty tree, with the documented exit code, and create nothing under `experiments/example-query-load/raw/`.
4. Make a second copy in your scratch space or under `experiments/example-invalid/` with one forbidden field (for example a `command` key or a URL value). Run the validation path and record the refusal and the exit code. Delete that invalid copy afterwards (it is yours, under `experiments/**`).
5. `./scripts/run-bounded-pipeline.sh --local`, only if it makes no cloud call. Read the script first, use the documented local inputs, and record the run manifest (`bounded-pipeline-run-v2`) it writes. Run at most one sbt or JVM-heavy process at a time. If it needs artifacts from `scripts/package.sh`, the latest package is `target/package/20261111T190310Z-109fb36e1b92`.

## 2b. deploy-engineer

1. Archive the Phase 13 evidence locally (no AWS call):
   `scripts/archive-evidence.sh --kind deployment --id phase-13-plan --plan-dir infra/terraform/.terraform/plans/course/20261111T175903Z-defaults --plan-dir infra/terraform/.terraform/plans/course/20261111T175934Z-all-toggles --check-dir target/check/20261111T194833Z-109fb36e1b92 --package-dir target/package/20261111T190310Z-109fb36e1b92`
   Use the exact options from `scripts/archive-evidence.sh --help` if they differ. Verify that `archive.json` and `SHA256SUMS` exist and that no `plan.tfplan`, state or secret was copied.
2. The cleanup inventory, as the whole tool call and in exactly this form: `scripts/cleanup.sh --env course --dry-run`. Record the inventory path and summarize every section. Nothing is expected to exist yet. Never print credentials or profile names.

## Both

- Do not commit, tag, or push. Report with the common report contract, and include the exact output of every command.
