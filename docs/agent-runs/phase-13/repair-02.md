# Phase 13, repair 02

Routed by the orchestrator after review-report-02 (APPROVE, one nit) and the step 2 operator runs (agent-report-03, agent-report-04).

## Findings routed to infra-engineer

| Finding | Severity | Source | Action |
|---|---|---|---|
| R1: X1 has no failing case for the vectorLimit bound, the queryId equality or the schemaVersion condition | nit | review-report-02 | Add stub scenarios and test cases (for example `explain-over-vector` with vectorLimit 51, an explain response with another queryId, and one with a wrong schemaVersion), so that removing any single X1 condition fails the suite. |
| S1: the archive's top-level SHA256SUMS skips every nested file named SHA256SUMS (`find . -type f ! -name SHA256SUMS` in `scripts/lib/evidence.sh`), contrary to the header's "SHA256SUMS over every other file" | minor | agent-report-03 (deploy-engineer) | Exclude only the top-level `./SHA256SUMS`. Add a self-test with a nested SHA256SUMS that fails against the old code. Do not modify the existing archive under `reports/deployments/phase-13-plan/` (deploy-engineer territory, immutable evidence). |

## Noted, not routed

- The spark run report's `configHash` (sha256:4794c325...) differs from the run manifest's `configSha256` (afacc652..., file bytes). This is probably a canonical-configuration hash, reported by experiment-engineer as unverified. It is recorded for the gate summary. infra-engineer may state in the report which hash the run manifest records and why. No change is required.
- The dirty-tree gate (exit 20) of run-experiment.sh is not reachable with an uncommitted manifest, because the committed-manifest gate (exit 21) runs first. infra-engineer may add a library-level self-test for the clean-tree check if one is cheap. Not required.
- The cleanup dry run failed on invalid session credentials (agent-report-03). This is a human decision, not a script defect.

## Runs required after the repair

1. `bash -n` and shellcheck on every changed file (gated scripts in their own tool call).
2. `./scripts/check.sh` in the working tree (no arguments, one sbt at a time). Report every gate and the self-test counts.

Write only under `scripts/**`. Do not execute gated scripts. Do not commit.
