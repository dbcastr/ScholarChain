# Phase 15 work order 30: experiment-engineer (derive mirror for er-memory-preflight-v2)

Routed by the orchestrator on 2026-11-24. This is a consumer follow-up of work order 28 and must land before the next pipeline run. Runs in parallel with work-order-29 (infra-engineer, infra/** and scripts/** only).

## Evidence (agent-report-59)
- modules/entity-resolution MemoryPreflight.scala now has version `er-memory-preflight-v2`, LiveBytesPerCandidate 3250 (was 2400), LiveBytesPerMention 7800 (was 6000), GcHeadroom 1.5 (unchanged). Line format and verdict semantics are unchanged apart from the version token.
- New 10K line: `entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`.
- Consumers named by entity-resolution-engineer:
  - experiments/tools/derive.py:158, 191, 204-205 (regex), 1009-1019 (mirror 2400/6000), 1106, 1128, 1151;
  - experiments/tools/test_derive.py:1255, 1461-1463, where `test_er_preflight_mirror` asserts v1, 2400 and 6000 and **now fails**;
  - experiments/README.md:73, 174, 784; experiments/b-pipeline-burst/manifest.json:12.

## Task
1. Update derive.py so that it parses v2 lines with the v2 coefficients, still parses historical v1 lines with the v1 coefficients (keyed by the version token), and refuses an unknown version rather than guessing. Bump the derive version per your module's convention.
2. Update test_derive.py: the mirror test checks the v2 constants against MemoryPreflight.scala. Add cases for v1 and v2 lines and for an unknown version, each failing against the old code.
3. Update experiments/README.md where it states the preflight version or coefficients.
4. **Do not edit experiments/b-pipeline-burst/manifest.json** (manifests are human-approved). Report what line 12 says and whether it needs a change.
5. Do not alter or regenerate any raw results under experiments/*/raw/.
6. Run the derive tests the way scripts/check.sh runs them, and report the exact output.

Constraints: write only under experiments/** (excluding raw/). No AWS calls, no commits. Return the common report contract with `git diff -- experiments | sha256sum`.
