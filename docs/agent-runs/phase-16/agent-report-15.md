# Phase 16 agent report 15: experiment-engineer, derive step for p16-perf-tables-r1 (verbatim)

The human ran the collector for p16-perf-tables-r1 at HEAD 72fab83 (decision-05). Its output was "SUCCEEDED raw results in /home/daniel/Projects/ScholarChain/experiments/p16-perf-tables/raw/p16-perf-tables-r1".

Orchestrator note: the raw run is valid. The derived tables produced by perf-tables-v1 are NOT committed. They are superseded by the perf-tables-v2 re-derive under repair-05, because of the timestamp-offset defect reported below.

STATUS: BLOCKED-ON
OWNER: experiment-engineer
WORK ORDER: Phase 16 derive step for run p16-perf-tables-r1 (experiment p16-perf-tables) under decision-05. Verify the raw output the human collected at HEAD 72fab83, then derive the tables with the script the manifest names, to its default output directory. Change nothing else.

Summary: the raw run checks out completely and can be committed. The derived tables are not fit to commit. `perf_tables.py` has a timestamp-parsing bug that corrupts the primary D-scaling result. The work order forbids editing tools, so the fix needs your go-ahead. Details are under DERIVED RESULTS AND LIMITATIONS.

FILES CREATED (all by the derive script, all untracked; see MANUAL ACTION REQUIRED before committing any of them):
- experiments/p16-evaluation/derived/p16-perf-tables-r1/dscale_latency.csv
- experiments/p16-evaluation/derived/p16-perf-tables-r1/dload_levels.csv
- experiments/p16-evaluation/derived/p16-perf-tables-r1/e0_latency.csv
- experiments/p16-evaluation/derived/p16-perf-tables-r1/scaling_delays.csv
- experiments/p16-evaluation/derived/p16-perf-tables-r1/recovery.csv
- experiments/p16-evaluation/derived/p16-perf-tables-r1/cost_per_query.csv
- experiments/p16-evaluation/derived/p16-perf-tables-r1/spark_totals.csv
- experiments/p16-evaluation/derived/p16-perf-tables-r1/summary.md
- experiments/p16-evaluation/derived/p16-perf-tables-r1/derived-manifest.json

FILES MODIFIED: none. No tool, manifest, raw file or production file was edited. Nothing was written under experiments/p16-answer-rating/ratings/. `git status` afterwards shows only the two untracked directories, the raw one and the derived one.

COMMANDS RUN:
- `ls -laR`, `cat` of the manifest, run-record.json and inputs-verified.json
- `sha256sum` of the two raw files, the manifest, offline_run.py, p16common.py, perf_tables.py and all 10 inputs
- `git diff --name-status 0460fb1 72fab83`; `git rev-parse HEAD 0460fb1`; `git diff --stat HEAD -- experiments/tools experiments/p16-perf-tables/manifest.json` (empty, so the tools and manifest are unchanged from HEAD)
- `python3 -I experiments/tools/perf_tables.py experiments/p16-perf-tables/raw/p16-perf-tables-r1` printed "DERIVED /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/p16-perf-tables-r1", exit 0
- read-only `grep` and `python3 -I -c` reads of the timestamp formats in the frozen CloudWatch, F and request inputs
- `python3 -I test_perf_tables.py` (the self-test uses a mkdtemp scratch directory outside the repo)
- GUARD REFUSAL, verbatim. The command was `date && for f in *.csv summary.md; do ...; done; ...; sha256sum *` run in the derived directory:
  "BLOCKED by ScholarChain guard-dangerous. The command names a gated operational script without executing it ('sha256sum *'), and also runs 'date', which is not a read-only command. Through a pipe, loop variable, assignment or command substitution it could execute the script, so the combination is refused (fail closed). Run the read-only check in its own tool call, or combine it only with read-only commands (...). Policy: CLAUDE.md and docs/agents.md (deterministic floor). Do not retry a variant of this command. If you believe this is wrong, stop and return STATUS: BLOCKED-ON with OWNER human architect and this message as evidence."
  I did not retry it in any form. I read the derived files with the Read tool, and the output hashes below come from derived-manifest.json, not from my own sha256sum.

TEST RESULTS: `test_perf_tables.py` ran 4 tests, all OK. Its fixtures use only `Z` timestamps, so it does not cover the offset bug below. `sbt check` was not run: no Scala or production source changed.

VALIDATION RESULTS (step 1, raw directory, read-only):
- run-record.json: status SUCCEEDED; sha256 ad3a45842e951f171885714187eb68989871715d1a6d995c10382eef854f57f7. derived-manifest.json records the same value as source.runRecordSha256.
- Raw files: the record lists one, inputs-verified.json, recorded 6a35a6117e76fd44bd87e62ee9db26b5b448c2cdb4b446f57046d09ca3a7d669, computed the same: MATCH. The directory holds only that file and run-record.json, so there are no unlisted files.
- Manifest: computed 5a9f1414f0757e40b51d6b68153d09f8832649e8d1421935f80ee1d410086fdf, which matches both the record and the expected value. The record's embedded manifest content matches the committed manifest.
- Collector binding: experiments/tools/offline_run.py is 6229229e23dfd2233a4d09b061d0bd9a4036f09878faa92fd3be5c4701ea591d, the same in the record and on disk (version scholarchain-offline-collector-v1). p16common.py is 5257bfcf31d8a3d4ad2e0289b06a53cd9bbd5390f3db1fb8d7db2f12d0af3b20, the same in the record (commonSha256), on disk and in derived-manifest.json. Both are unchanged from HEAD.
- Input bindings: all 10 match across manifest, run-record and inputs-verified.json, and each recomputes to the same hash on disk. The derive step re-verified them too, through `run_inputs`.
  dscale-requests 697718a9...682f0d, dscale-cloudwatch f56d6ab2...228e13, dscale-run-record b41cc4dc...adc85, dload-requests 7aee4c98...61202, dload-cloudwatch 2bbca3b2...5084a, e0-requests 850f546c...6bb6782, e0-cloudwatch 1632bfc0...3d2e3479, f-observations 93762ce1...6ba3a, a-spark-run-report 770c0cf1...37a6ae, a-cloudwatch e2a7f985...54ce0b
- commitSha 0460fb12b97ce33faf2d7b4150d57689193037da and headSha 72fab833a6982cab5422cc54409c99ccb96d8fd6. `git diff --name-status 0460fb1 72fab83` lists exactly one change: `A docs/agent-runs/phase-16/experiment-approval-p16-perf-tables-r1.md`. So only the approval record differs between them.
- Approval record binding: I took it from run-record.json and did not hash the file myself. Path docs/agent-runs/phase-16/experiment-approval-p16-perf-tables-r1.md, sha256 3ad94ebb49a20fc4970897dc51fe9430f8d9cc3aba25b4cf986eda826ce59ca0, approvedBy "Daniel", expires 2026-11-30T12:00:00Z.

RUN RECORDS: manifest experiments/p16-perf-tables/manifest.json (5a9f1414...086fdf); commit SHA 0460fb1 (head 72fab83); dataset snapshot: the frozen Phase 15 raw inputs listed above; environment local, Region null ("offline"); start 2026-11-28T07:10:02Z, end 2026-11-28T07:10:02Z; run ID p16-perf-tables-r1; tools git 2.53.0 and python 3.15.2; limits maxDurationMinutes 10, cost bound USD 0.

RAW RESULT LOCATIONS: experiments/p16-perf-tables/raw/p16-perf-tables-r1/ (run-record.json, inputs-verified.json)

DERIVED RESULTS AND LIMITATIONS (step 2):
Generator perf-tables-v1, experiments/tools/perf_tables.py, sha256 020e6bb498d8fe2f947d6165db5ad897056386e4c401fdb4a9f883847a477b12.

DEFECT FOUND (it affects the primary result):
- Every frozen CloudWatch export (D-scaling, D-load, e0, A) writes its timestamps with a `-06:00` offset, for example "2026-11-26T13:07:00-06:00".
- `perf_tables.parse_time` (lines 62-64) cuts the string to 19 characters and labels it UTC, dropping the offset. Every CloudWatch time therefore comes out 6 h early.
- Request times are epoch milliseconds and parse correctly. D-scaling's first request is 1795719644952 = 2026-11-26T19:00:44Z. The F observations use `Z` and parse correctly.
- Effects:
  - dscale_latency.csv: T1 = 2026-11-26T13:07:00Z and T2 = 13:09:00Z, where PLAN.md 6.3 says 19:07:00Z and 19:09:00Z. All 120 requests fall into "after", and "before" and "transition" have n = 0. **The primary before/after split is wrong.**
  - scaling_delays.csv, "load end" row: it compares the epoch load end (19:12:50Z) with a shifted CloudWatch time (13:31:00Z, really 19:31:00Z), giving delay_low 0 and delay_high -20450.469 s.
  - Every CloudWatch-derived `_utc` label in scaling_delays.csv and the segment bounds in summary.md are local wall-clock times wrongly marked Z.
- Unaffected:
  - dload_levels.csv, e0_latency.csv and recovery.csv do not use CloudWatch times. cost_per_query.csv and spark_totals.csv use sums or totals only.
  - The whole-run secondary rows in dscale_latency.csv do not depend on segment bounds.
  - The ECS and EMR increase delays (delay_low/high) are differences between two CloudWatch times, so the offset cancels. Their absolute labels are still wrong.
- Proposed repair (needs a work order, because this one forbids tool edits):
  - perf-tables-v2: make `parse_time` honour the offset, for example with `datetime.fromisoformat` after mapping Z to +00:00.
  - Add a self-test fixture with `-06:00` timestamps that asserts T1 = 19:07Z.
  - Optionally fail closed when the D-scaling "before" segment is empty.
- The raw run does not need to be redone: run-record.json binds only offline_run.py and p16common.py, not perf_tables.py. The fixed script overwrites the same file names in the same output directory.

Measured values as emitted. They are facts about this output; the rows marked AFFECTED are not valid.
- dscale_latency.csv (AFFECTED for the primary rows):
  - before: n 0. transition: n 0.
  - after: n 120, p50 5978 ms [block bootstrap 5909, 6021], p95 6488 ms [6350, 6758].
  - Whole run, block bootstrap (secondary): n 120, p50 5978 [5909, 6021], p95 6488 [6350, 6758], p99 6985 (point value).
  - Whole run, order statistics (secondary): p50 [5919, 6009], coverage 0.954948; p95 [6361, 9906], coverage 0.959428; p99 6985 point value.
- dload_levels.csv: n 8 per level, flagged descriptive (n < 10); the p50 interval is the order-statistic [X(2), X(7)], coverage 0.929687, as PLAN 6.3 allows.

  | level | throughput (rps) | p50 ms | p50 interval | max ms (= p95 = p99) |
  |---|---|---|---|---|
  | 1 | 0.153301 | 6394 | [6255, 6859] | 6978 |
  | 2 | 0.306384 | 6369 | [6291, 6590] | 6700 |
  | 4 | 0.552448 | 6750 | [6551, 7432] | 7589 |
  | 8 | 1.028807 | 7290 | [7136, 7321] | 7776 |

- e0_latency.csv: both p50 bounds are present, as committed.
  - Dropped (as derive v13): n 30, p50 4473, p95 19432.
  - Restored below every kept latency: n 33, p50 3621, p95 19432.
  - Negative-latency rows: q17 -422, q18 -178, q31 -125 ms. The raw rows are unchanged.
- scaling_delays.csv (labels shifted 6 h, as above):
  - ECS: trigger 13:01Z (labelled). Desired increase at 13:07Z, delay [300, 420] s. Running increase at 13:08Z, delay [360, 480] s. Scale-in: [0, -20450.469] s (AFFECTED).
  - EMR (A), 300 s resolution: trigger ContainerPending > 0 at 22:34 (labelled). TotalNodesRequested increase at 22:59, delay [1200, 1800]. TotalNodesRunning increase at 22:39, delay [0, 600].
- recovery.csv: query-worker last ok 2026-11-26T17:46:19Z, degraded 17:46:48Z, recovered 17:47:17Z; time to recover 29 s, upper bound 58 s; single episode.
- cost_per_query.csv (estimates, list prices, UNVERIFIED):

  | run | input tokens | output tokens | Bedrock USD | answered | USD per answered | task-hours | Fargate USD |
  |---|---|---|---|---|---|---|---|
  | d-query-load | 182912 | 39008 | 0.377952 | 32 | 0.011811 | 0.166667 | 0.004114 |
  | d-query-scaling | 685920 | 146280 | 1.41732 | 120 | 0.011811 | 1.033333 | 0.025508 |
  | e0-fused-retrieval | 239767 | 26877 | 0.374152 | 12 | 0.031179 | 0.283333 | 0.006994 |

- spark_totals.csv (A, decision-02): executorRunTimeMs 1679601; jobs 731; stages 1702; tasks 16780; outputBytes 261172461; outputRecords 1549306; shuffleReadBytes 1854361823; shuffleReadRecords 50124850; shuffleWriteBytes 1725921831; shuffleWriteRecords 47963462.
- Output hashes, from derived-manifest.json: cost_per_query.csv dd0caf47...38aaa; dload_levels.csv 664d29c4...acb31; dscale_latency.csv fc960339...43e89; e0_latency.csv 22122b27...87bb2; recovery.csv 85fea754...d4ae0; scaling_delays.csv d12a640a...5d999; spark_totals.csv 6ef5a72d...bcc37; summary.md 55c3d0ce...753c2.

Other anomalies (facts only):
- Empty strata: D-scaling "before" and "transition" are both n = 0. This comes from the defect.
- Negative latencies: three e0 rows (above). The D-scaling and D-load inputs had none, judging by the rows listed.
- A negative delay bound (-20450.469 s) in the scaling_delays scale-in row, from the defect.
- EMR (A): TotalNodesRequested is already 3 at the first sample (22:34 local), drops to 1 at 22:54 and returns to 3 at 22:59. `first_change` therefore reports the second rise (22:59) as the "Requested increase", while the "Running increase" (1 to 3 at 22:39) belongs to the first episode. The two EMR rows describe different episodes. This is independent of the timezone bug.
- CoreNodesPending has -2.0 at 23:04 and 23:09 local in the raw A export. It is not used by the script; this is just what the raw data holds.

Interval rules: no bootstrap is computed for any cell with n < 10, and every n < 10 cell is flagged descriptive. The D-load order-statistic p50 interval at n = 8 is what PLAN 6.3 specifies.

Identifying machine metadata in the raw files (decision-06 accepts it; listed only): run-record.json holds approvedBy "Daniel" and tool versions (git 2.53.0, python 3.15.2). Its workDirectory is recorded as "outside the repository (not recorded; scratch, not evidence)". There is no hostname, username path, home directory or OS string. inputs-verified.json holds only repository-relative paths and hashes.

COST: USD 0. Offline, no cloud traffic, no gated scripts.

ASSUMPTIONS:
- The `-06:00` offset is the collecting machine's local zone; the request epochs and PLAN.md 6.3 (19:07Z) agree with that reading.
- The hashes of the derived outputs are the generator's own records, because the guard refused my independent sha256sum of the whole directory.

RISKS: if the current derived directory is committed as the phase result, the primary D-scaling result (empty before/transition segments) and a negative scale-in delay would enter the evidence. The ECS and EMR absolute times would also be 6 h wrong.

MANUAL ACTION REQUIRED:
1. Commit the raw run only. It is valid and immutable: experiments/p16-perf-tables/raw/p16-perf-tables-r1/run-record.json and inputs-verified.json.
2. Do NOT commit experiments/p16-evaluation/derived/p16-perf-tables-r1/ yet. It will be overwritten in place by the repaired script.
3. Authorise a repair work order for perf_tables.py (perf-tables-v2, owner experiment-engineer, path experiments/tools/**): the timestamp-offset fix, a `-06:00` self-test fixture and, if you want, a decision on the EMR episode selection. Then rerun this derive step against the same raw run.

BLOCKED-ON OWNER: human architect / orchestrator. The fix is in experiment-engineer's own territory (experiments/tools/perf_tables.py), but this work order forbids tool edits, so it needs a new, authorised work order.

BLOCKED-ON EVIDENCE:
- perf_tables.py lines 62-64: `s.replace(".000", "").rstrip("Z")[:19]` followed by `tzinfo=utc`.
- experiments/d-query-scaling/raw/d-query-scaling-p15-10k-07-r1/cloudwatch.json line 2396: "2026-11-26T12:59:00-06:00".
- summary.md: T1 "2026-11-26T13:07:00Z", against PLAN.md 6.3 "19:07:00Z".
- dscale_latency.csv rows 2-3: n 0. scaling_delays.csv row 4: delay_high_s -20450.469.

NEXT GATE: reproducible run and immutable raw results reviewed by the human. The raw part is ready; the derived tables wait for the perf-tables-v2 repair and a re-derive.
