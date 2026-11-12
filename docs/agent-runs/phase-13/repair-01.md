# Phase 13, repair 01

Routed by the orchestrator after review-report-01 (REQUEST_CHANGES).

## Human decisions (2026-11-11), after agent-report-01

| Decision | Answer |
|---|---|
| ALB readiness gap (`/readyz` not routed by the ALB) | **Accept inference.** Health is ALB target health (the ALB's `/healthz` probes); readiness is shown by requests the four APIs actually served. No readiness route is exposed, and the target-group health check is not pointed at `/readyz`. The limitation must be documented in `scripts/README.md` and the `smoke-test.sh` header. |
| Clean-checkout proof | **Re-run outside /tmp** after the repairs, at `/home/daniel/Projects/ScholarChain-clean-checkout`, with no constitutional change. The /tmp limitation of the `validate-agent-files.sh` guard probes (guard-ownership.sh allows every path under /tmp) is recorded in the gate summary, not fixed in this phase. |

## Findings routed

| Finding | Severity | Owner | Action |
|---|---|---|---|
| F1 `sc_cw_export` passes the GetMetricData response through argv (E2BIG above 128 KiB) | major | infra-engineer | Feed it through stdin or a file. Add a self-test with a response larger than 131072 bytes. |
| F2 `archive-evidence.sh` source dirs not confined; the symlink check is defeated by a trailing slash; `--release-dir` can copy credentials | major | infra-engineer | Resolve each source with `pwd -P`, require the documented root per option, refuse symlinks anywhere in the resolved path and in copied files, and extend the forbidden names (docker `config.json` under `.docker`, `.netrc`, `.npmrc`, `.pypirc`, gh `hosts.yml`, `.git-credentials`, `*.tfstate*`, key and credential files). Add self-tests for each refusal. |
| F3 `run-experiment.sh` has no EXIT/signal trap after `mkdir "$raw"`; it exits 72 after writing SUCCEEDED | minor | infra-engineer | Add a trap that writes a FAILED run-record.json with the reason and timestamps on any unplanned exit or signal. On a leak-scan failure, record FAILED (or a distinct status) and do not leave SUCCEEDED behind. |
| F4 smoke self-tests: duplicate-replay passes on the header alone; no failing case for I2 or X1 | minor | infra-engineer | Add a scenario that sends the replay header with a different queryId or answer hash, plus failing cases for I2 and X1. |
| F5 `run-experiment.sh` and `archive-evidence.sh` have mode 0644 | minor | human architect | The human runs `chmod +x` on both files (the guard refuses chmod on gated scripts for agents). |
| F6 `check.sh` header claim about `.terraform/` | nit | infra-engineer | Correct the header (or move the cache), and keep it Git-ignored. |
| F7 `sc_leak_scan` fails open on grep exit 2 and stops at NUL bytes | nit | infra-engineer | Fail closed on grep errors, and scan binary files too (`-a`), or refuse to copy them. |
| F8 undocumented approval key `failure_trigger` | nit | infra-engineer | Document it in the header, `scripts/README.md` and the record template in `infra/terraform/README.md`, or remove it. |

Reviewer risk, accepted and noted for the gate: `archive-evidence.sh` cannot identify its operator, so either operator could write into the other's territory with the wrong `--kind`. The operator binding of each kind is documented in the script and is code-review and human-gate controlled.

## Runs required after the repairs (exact output in the report)

1. `bash -n` and shellcheck on every script (gated scripts in their own tool call).
2. `./scripts/check.sh` in the working tree (no arguments).
3. Clean-checkout proof: `git clone --no-hardlinks` HEAD into `/home/daniel/Projects/ScholarChain-clean-checkout` (remove a previous clone there first only if it is that clone). Apply the Phase 13 working-tree changes (tracked diff plus the new untracked files under `scripts/` and `infra/`, excluding `.terraform/`). Run `./scripts/check.sh` there, never at the same time as step 2. Report every gate. If the guard refuses writes at that path, report the exact refusal and stop that step.
