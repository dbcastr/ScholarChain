# Phase 15 work order 100: code-reviewer, re-review after review-report-32 (work orders 98 and 99)

Issued by the orchestrator on 2026-11-26 after agent-reports 118 and 119.

## Scope (read-only, against HEAD 80743fd)
- **infra/ and scripts/:** `git diff HEAD -- infra scripts | sha256sum` = 49f934f266d8f5d68e057abd20c7ad9d29f9e3f645bc2e1070fa492b9380b117 (work orders 95 and 99 together). Untracked:
  - scripts/tests/fixtures/experiment-cli-operations.txt (fb619c1a…);
  - scripts/tests/test-experiment-cli-ops.sh (2382968f…).
- **experiments/:** `git diff HEAD -- experiments | sha256sum` = 2d774fd5f479e4dff1a51daecb9316cf2115fc67d8629d3806d54b3369aca6b4 (derive v11, work orders 96 and 98).
- **Check evidence:** target/check/20261126T100025Z-80743fd4fd92, RESULT PASS. Confirm its start (04:00:25 CST) is after every reviewed file's mtime.

## Focus
- **Each review-32 finding:** is it fixed accurately, with tests that bite? Finding 1 especially: are there any remaining measured zeros from unavailable sources in derive.py, across all kinds?
- **The IAM change:**
  - is ListBootstrapActions scoped exactly like the other EMR reads (resource and condition)?
  - is nothing else widened?
  - is the tftest pin correct?
  - is the new policy-vs-fixture test sound (it parses iam.tf: can it be fooled)?
- **sc_experiment_write_through:** correct rename semantics, the exit codes, no data loss on success, and correct behaviour on a signal.
- **C:** the soft history read plus derive's handling of an {"error"} execution-history.json (cross-check the two work orders together).
- **The omittedOutputs mechanism:** consistency across summary.json, derived-manifest.json and summary.md; determinism.
- **The r1 raw and derived directories** stay unchanged: run-record.json 586c70ca…, summary.md 132e81f3….
- Ownership; no secrets, CIDR or budget address.

## Constraints
- No sbt, no gated scripts, no AWS.
- Return APPROVE or REQUEST_CHANGES with file:line findings.
