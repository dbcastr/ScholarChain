# Phase 15 agent report 61: experiment-engineer, work order 30 (derive mirror for er-memory-preflight-v2)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Orchestrator verification (read-only): `git diff -- experiments | sha256sum` = 4afd5f0e0f124809bbdffbaa833051321d84a077297d4bdd34777999c0bfbe87, as reported (derive.py, test_derive.py, README.md).
- 10K heap discrepancy settled: infra/terraform/variables.tf:832-839 sets `er_jvm_max_heap_gib_by_input` 10k = 6 (WO22). experiments/README.md:172 ("10k: 10") and the b-pipeline-burst manifest notes are stale.

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: work-order-30-experiment.md.

## Change (derive v8 → v9)
- Preflight coefficients are chosen by version token: v1 (2400, 6000, 1.5) and v2 (3250, 7800, 1.5); current is v2. A line with an unknown version is refused, flagged in summary.md, and A's burstProjection is refused with it.
- liveFloor and recommendedXmx are recomputed per line with Java half-up rounding, and inconsistent lines are flagged. A decimal comma is accepted.
- The burst projection always uses v2, the version the next ER applies.

## Tests
- `timeout 900 python3 -I -W error::ResourceWarning experiments/tools/test_derive.py` (the G12 form): failed before the edit (test_er_preflight_mirror); after it, `Ran 33 tests … OK`, exit 0.
- The new tests fail against v8 (4 failures, 3 errors). 7 scratch mutations (M1-M7) were each caught.
- `sbt check` not run (nothing in its scope changed). The guard refused one sed loop; it was not retried.

## Findings
- At the real 10K counts, the linear 5× projection is INSUFFICIENT at 12 GiB under both v1 and v2, so B's condition (1) fails and fallback (b) applies. This is hand-computed from agent-report-59, not from a raw A run.
- experiments/b-pipeline-burst/manifest.json:12 (notes, DRAFT) still cites derive v8 and preflight v1 (2400/6000). It needs a human-approved edit to v9/v2; not edited.
- Until infra-engineer updates `ER_PREFLIGHT_RE` (work order 29), a v2 run's stage record has memoryPreflight null, and derive reports the line as not collected.

RISKS: v2 rests on one data point.

MANUAL ACTION REQUIRED: the human approves the b-pipeline-burst manifest note update (only if B is still planned); experiments/README.md:172 should read 10k: 6.

NEXT GATE: code review with the rest of the change set.
