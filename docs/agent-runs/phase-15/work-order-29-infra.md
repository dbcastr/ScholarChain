# Phase 15 work order 29: infra-engineer (consumers of er-memory-preflight-v2 and of the name-index exclusions)

Routed by the orchestrator on 2026-11-24. These are the consumer follow-ups of work orders 27 and 28, which must land before the next pipeline run. Runs in parallel with work-order-30 (experiment-engineer, experiments/** only).

## Evidence
- agent-report-59: the ER preflight line is now `er-memory-preflight-v2` with coefficients 3250 B per candidate and 7800 B per mention, GcHeadroom 1.5. The 10K line at 6g reads:
  `entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`.
  - Observed p15-10k-02 figures: maximum heap after GC 3280 MiB, 0 Full GC, peak job-tree RSS 5,835,440 kB, minimum MemAvailable 2,772,188 kB.
  - Consumers named by entity-resolution-engineer:
    - infra/emr/steps/scholarchain-stage.sh:18, 541 (`ER_PREFLIGHT_RE` matches v1 only) and 555 (writes `"version":"er-memory-preflight-v1"`). With v2 the stage record's memoryPreflight and erStderr.memoryPreflight become null.
    - scripts/tests/test-emr-stage-jvm.sh:422, 440, 555 and scripts/tests/lib/emr-node.sh:104, 172-173 (v1 stub lines).
    - infra/terraform/README.md:809-853, infra/terraform/variables.tf:816-823 (the 10k heap justification cites v1 numbers) and scripts/README.md:516.
- agent-report-60: name-index-load now writes `reports/storage-load/run=<erRunId>/rejects/<target>.exclusions.jsonl` and reports `policyExclusions`; `rejected` covers integrity rejects only. The flag set is unchanged.
  - The loader IAM grant `reports/storage-load/run=*/rejects/*` (iam.tf:385) is inferred to cover the new file.

## Task
1. Make the stage script accept `er-memory-preflight-v[0-9]+`, record the captured version in the stage record instead of the literal, and keep parsing v1 lines (historical records).
2. Update the test stubs and add cases for: a real v2 line parsing with its version recorded, a v1 line still parsing, and an unknown malformed line being rejected as before. Each new case must fail against the old regex.
3. Update the documentation to the v2 numbers and the observed 10K figures: infra/terraform/README.md:809-853, the variables.tf 10k heap justification, scripts/README.md:516.
   - Keep the 10k heap at 6g.
   - **Do not change the 50K heap, instance type or capacity.** That is decided at A's go/no-go. Record only, as a documented risk, that v2 projects 26.74 GiB recommended (5× candidates) and 45.86 GiB (10×) against the configured 12g.
4. Confirm, read-only, that the iam.tf grant covers `<target>.exclusions.jsonl` with no Terraform change. Optionally add one sentence to the `loader_max_rejects` description saying that name-index-load policy exclusions are not rejects. Do not change the value.
5. Do not implement the proposed `--max-exclusion-fraction` guard. Give a short assessment of it (wiring, the config-contract alternative, and its cost) for the human to decide.
6. Run bash -n and shellcheck on the changed scripts, the changed script tests, and `scripts/check.sh`. If the only failures are in experiments/tools (experiment-engineer, work-order-30, in progress), report them without touching that tree; the orchestrator will ask for a final check.sh run once both orders are done.

Constraints: write only under infra/** and scripts/**. No plan, no apply, no AWS mutation, no commits. Return the common report contract with `git diff -- infra scripts | sha256sum`.
