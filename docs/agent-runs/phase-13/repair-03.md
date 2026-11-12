# Phase 13, repair 03

Routed by the orchestrator at the human's instruction ("Fix T1 and T2", 2026-11-12), after review-report-03 (APPROVE, two optional nits).

## Findings routed to infra-engineer

| Finding | Severity | Action |
|---|---|---|
| T1: the throwaway-repository clean-tree test (`scripts/tests/test-experiment-lib.sh`, about lines 279-284) does not clear `GIT_DIR`, `GIT_WORK_TREE` or `GIT_INDEX_FILE`, so an inherited `GIT_DIR` would make it act on the real repository | nit | Clear these variables for the test's git steps (for example with `env -u GIT_DIR -u GIT_WORK_TREE -u GIT_INDEX_FILE`), or clear them for every self-test in the harness's isolation function (`sc_t_isolate` in `scripts/tests/lib/harness.sh`), whichever is cleaner. Add a self-test that exports a `GIT_DIR` pointing at a second throwaway repository and shows the clean-tree test still uses its own repository. That test must fail against the current code. It must never point any variable at the real repository. |
| T2: the assertion "SHA256SUMS does not list the top-level SHA256SUMS" (`scripts/tests/test-evidence-lib.sh:66`) passes vacuously, because no top-level SHA256SUMS exists when `sc_ev_checksums` runs | nit | Make the assertion able to fail: run `sc_ev_checksums` on a stage that already has a top-level SHA256SUMS (or run it twice on the same stage), and assert that the top-level file is absent and the line count is exact. Show that it fails when the `! -path ./SHA256SUMS` exclusion is removed (in a scratch copy, not in the repository). |

## Runs required after the repair

1. `bash -n` and shellcheck on every changed file.
2. `./scripts/check.sh` in the working tree (no arguments, one sbt at a time). Report every gate and the self-test counts.

Write only under `scripts/**`. Do not execute gated scripts. Do not commit.
