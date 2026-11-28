# Phase 16 review report 06: code-reviewer, repair-05 (perf-tables-v2)

Recorded by the orchestrator on 2026-11-28. The verdict and findings below are copied exactly; the reviewer's validation detail is condensed.

**VERDICT: APPROVE**

## Scope
Read-only review of the uncommitted diff (HEAD 72fab83) of experiments/tools/perf_tables.py and test_perf_tables.py, plus a spot-check of the untracked outputs in experiments/p16-evaluation/derived/p16-perf-tables-r1/.

## Validation (condensed)
1. **parse_time** (perf_tables.py:65-81) reads every timestamp source correctly:
   - CloudWatch -06:00 timestamps become the correct UTC instants;
   - F observations in Z read correctly;
   - requests use epoch ms and never reach parse_time.

   No naive datetime call remains in perf_tables.py or p16common.py. Naive, date-only, empty and None values all raise P16Error.
2. **Analysis rules are unchanged** against PLAN.md 6.3: segment assignment, T1/T2, the minimum segment size for bootstrap (30), block length and seed, the order-statistic intervals, first_change and scaling_rows. The diff only adds the empty-before refusal and a summary line.
3. **The new tests would fail against v1.** The reviewer checked their expected values by hand.
4. **The regenerated outputs match the raw inputs:**
   - T1 19:07:00Z and T2 19:09:00Z;
   - grep counts give before 63, transition 19 and after 38;
   - ECS delays [300, 420], [360, 480] and [1029.531, 1149.531];
   - EMR rows and the limitation line are correct;
   - recovery 29 s, upper bound 58 s;
   - the Bedrock estimate matches PLAN.

## Findings (copied exactly)
1. minor | experiments/tools/perf_tables.py:154-157 | The new guard refuses only an empty "before" segment. A D-scaling input where every request starts at or after T1 but before T2, or ends before T2, leaves "after" empty. dscale_rows then still writes a primary "segment after" row with n=0, empty p50 and p95 (percentile_nearest_rank returns None, p16common.py:459-460) and the label "descriptive". | The primary before/after comparison could be published with one side missing and no error. This does not affect the current run (after has n=38), and the work order only claimed the before-segment guard. | experiment-engineer (optional: extend the guard to "after", with a test).
2. minor (verification gap, not a code defect) | experiments/p16-evaluation/derived/p16-perf-tables-r1/derived-manifest.json:6 | The generator sha256 ac4d9096... for perf_tables.py could not be recomputed with the reviewer allowlist, which has no sha256sum and no python. | If the file changed after the outputs were regenerated, the manifest would pin a different generator. | experiment-engineer or orchestrator: confirm sha256 of the current perf_tables.py equals the recorded value before ratification.

## Risk noted by the reviewer
EMR TotalNodesRunning delay [0, 600]: the trigger is the first sample of the export window (04:34Z, ContainerPending 85, TotalNodesRequested already 3). The true trigger may come before the window, so the delay is left-censored. This was out of scope for repair-05 and is carried to the write-up.

## Tests
The guard refused python3 for the reviewer, as its read-only allowlist requires. The reviewer did not retry. The observed test output comes from experiment-engineer in repair-05 (agent report 16): test_perf_tables 10 tests OK; all 11 Phase 16 self-tests OK (155 tests); `sbt check` passed.

## Orchestrator disposition
- **Finding 2:** closed. The orchestrator ran `sha256sum experiments/tools/perf_tables.py` and got ac4d909683f63fc73e13391d6d975eff0975229bd7f54a566313c787aa984be8, the value derived-manifest.json records. test_perf_tables.py is b7fa10b5e510a1ac06294dc302109c8bd54f805fc72554a7b1982280de1f75ab, as reported.
- **Finding 1:** not repaired. It is optional and minor, and the current run has after n=38. It is listed in the end-of-phase tooling fix list together with the owner_test_tables and answer_audit label fixes.
- **EMR left-censoring:** carried to the documentation-engineer write-up as a stated limitation.
