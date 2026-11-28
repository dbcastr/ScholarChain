# Phase 16 repair 05: perf_tables.py timestamp-offset defect (perf-tables-v2)

Recorded by the orchestrator on 2026-11-28.

## Trigger
agent-report-15. perf-tables-v1 `parse_time` drops the `-06:00` offset of the frozen CloudWatch exports. Every CloudWatch time comes out 6 h early. The pre-registered D-scaling before/after split (PLAN.md 6.3: T1 19:07:00Z, T2 19:09:00Z) therefore came out empty, and the scale-in delay came out negative.

## Routing
- Owner: experiment-engineer. The tool lives in experiments/tools/**, its own territory.
- The orchestrator authorises the repair because it brings the derived output back to the pre-registered plan. It does not change an analysis rule.
- The raw run p16-perf-tables-r1 stays as it is. run-record.json binds offline_run.py and p16common.py, not perf_tables.py, so the re-derive reads the same immutable raw directory.

## Work order (issued to experiment-engineer)
1. perf_tables.py becomes perf-tables-v2:
   - `parse_time` honours ISO-8601 offsets and `Z`, and refuses a timestamp with no zone (fail closed);
   - the derive fails closed when the D-scaling "before" segment is empty.
2. Add self-test cases:
   - a `-06:00` fixture that asserts T1 = 19:07Z;
   - a no-zone timestamp that is refused;
   - an empty "before" segment that fails.
3. The EMR episode selection (`first_change`) is not changed. Changing it after seeing the data would be a post-hoc rule change. The cross-episode pairing is reported in summary.md as a limitation.
4. Re-derive p16-perf-tables-r1 to the same default output, overwriting the v1 files.
5. Run every Phase 16 tool self-test.
6. Report the corrected values.

A read-only code-reviewer check of the diff follows before the human commits.

## Rerun evidence: agent report 16 (experiment-engineer), condensed by the orchestrator. Values are copied exactly.

STATUS: COMPLETE. OWNER: experiment-engineer. WORK ORDER: repair-05 (above).

- **Tool files:**
  - perf_tables.py: 020e6bb4…7b12 -> ac4d909683f63fc73e13391d6d975eff0975229bd7f54a566313c787aa984be8 (perf-tables-v2)
  - test_perf_tables.py: fad25fe5…454c -> b7fa10b5e510a1ac06294dc302109c8bd54f805fc72554a7b1982280de1f75ab
- **v2 changes:**
  - parse_time maps Z to +00:00 and uses fromisoformat, so offsets and fractional seconds are kept.
  - parse_time refuses a missing zone, an empty value, a non-string and a non-ISO value (P16Error).
  - dscale_rows refuses an empty "before" segment.
  - emr_episode_note writes the limitation line, from data only.
  - first_change and scaling_rows are unchanged.
- **Tests:**
  - test_perf_tables: 10 tests, OK (was 4).
  - A mutation check with v1 parse_time patched in: 4 of the 5 new zone tests fail.
  - All 11 Phase 16 self-tests are OK, 155 tests in total.
  - `sbt check` passed (125 / 137 / 286 / 15 / 5, all passed, markTestRun touched).
- **Raw files unchanged:** run-record.json ad3a4584…57f7 and inputs-verified.json 6a35a611…a7d669. All 10 input hashes were re-verified.
- **dscale_latency.csv (v2):**

  | segment | n | p50 | p50 interval | p95 | p95 interval | basis |
  |---|---|---|---|---|---|---|
  | before | 63 | 5943 | [5894, 6056] | 6617 | [6261, 6758] | block bootstrap |
  | transition | 19 | 5964 | — | 9906 | — | descriptive |
  | after | 38 | 5993 | [5935, 6057] | 6361 | [6177, 6666] | block bootstrap |

  The whole-run rows are unchanged.
- **summary.md:** T1 2026-11-26T19:07:00Z, T2 19:09:00Z. This matches PLAN.md 6.3.
- **scaling_delays.csv (v2):**

  | system | trigger (UTC) | response (UTC) | delay (s) |
  |---|---|---|---|
  | ECS | 19:01Z | desired increase, 19:07Z | [300, 420] |
  | ECS | 19:01Z | running increase, 19:08Z | [360, 480] |
  | ECS | load end 19:12:50Z | desired decrease, 19:31Z | [1029.531, 1149.531] (v1 had [0, -20450.469]) |
  | EMR (A) | 04:34Z | Requested increase, 04:59Z | [1200, 1800] |
  | EMR (A) | 04:34Z | Running increase, 04:39Z | [0, 600] |

  The EMR limitation line about the different episodes was added to summary.md.
- **Byte-identical to v1:** dload_levels, e0_latency, recovery, cost_per_query and spark_totals.
- **Changed:**
  - dscale_latency: dae3bd37…5b25
  - scaling_delays: fb2808b8…e5d7
  - summary.md: 3acac43d…3e3df
  - derived-manifest.json: 2029055e…bfc9
- **Guard:** no refusals. **Cost:** USD 0.
- **NEXT GATE:** code-reviewer check of the tool diff, then the human commits.
