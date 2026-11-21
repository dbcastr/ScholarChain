# Phase 15 agent report 03: experiment-engineer, step 1b (manifest and derivation update)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 15 step 1b, preparation only. (1) Revise D so the four-level sweep and a demonstrable scale-out and scale-in both fit the runner's rules. (2) Update out-of-date notes in every manifest and in experiments/README.md. (3) Make derive.py handle the work order 02 raw files and show collectionErrors. (4) Recommend what to do with example-query-load. (5) Validate every manifest. No AWS calls, no runs, no commits, writes only under experiments/**.

Summary: one run cannot do both jobs within the rules, so D is now two manifests. d-query-load is the sweep at fixed capacity. d-query-scaling is new and is the run the gate needs: one query-api scale-out and one scale-in. All 9 manifests pass offline validation, and the derivation self-test passes 16 tests (it was 11). Three findings need routing (R1-R3 below). R2 contradicts a claim in agent report 02.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/experiments/d-query-scaling/manifest.json (sha256 63ea649c…)

FILES MODIFIED (all untracked, under experiments/):
- /home/daniel/Projects/ScholarChain/experiments/d-query-load/manifest.json (d311a77f…)
- /home/daniel/Projects/ScholarChain/experiments/a-pipeline-baseline/manifest.json (f4e5d488…)
- /home/daniel/Projects/ScholarChain/experiments/b-pipeline-burst/manifest.json (cdf6fa6c…)
- /home/daniel/Projects/ScholarChain/experiments/b0-emr-scaling-sample-07/manifest.json (4fd03074…)
- /home/daniel/Projects/ScholarChain/experiments/c-embedding-backlog/manifest.json (5eed14ea…)
- /home/daniel/Projects/ScholarChain/experiments/e-retrieval-modes/manifest.json (9176e7d5…)
- /home/daniel/Projects/ScholarChain/experiments/f-failure-recovery/manifest.json (30025a59…)
- /home/daniel/Projects/ScholarChain/experiments/README.md (fd4b5d34…): the D design and arithmetic, budget, gap status, risks, execution order
- /home/daniel/Projects/ScholarChain/experiments/tools/derive.py (a0d90294…; generator version is now v2)
- /home/daniel/Projects/ScholarChain/experiments/tools/test_derive.py (a2c127f3…)
- experiments/example-query-load was not touched.

COMMANDS RUN:
- Read-only inspection: cat, sed -n, grep, git diff, git ls-files, git log, jq, sha256sum, and the Read tool.
- `scripts/run-experiment.sh --validate-manifest <manifest>`, one call per manifest. C and F were validated again after a notes fix.
- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`, several times.
- No AWS, terraform, sbt or pipeline commands.
- The guard refused two read-only commands: a grep next to the runner's file name, and a for-loop with `$f`. I used the Read tool and a single jq call instead, and did not retry variants.

TEST RESULTS:
- Final run of `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`: "Ran 16 tests in 0.090s / OK".
- New tests:
  - test_pipeline_counters_instances_and_collection_errors:
    - collection errors and placeholder files appear at the top of summary.md, and a placeholder is never read as data;
    - instance timeline: peak of 2 core instances, 1 added after the cluster was ready, 1 removed before termination, with its reason code;
    - a cost estimate from the instance timeline (exactly 1.0 instance-hour, USD 0.24);
    - MapReduce jobs from the history events: durations 90 s and 60 s, a FAILED job, an Avro union-wrapped job name, and a duplicate history event skipped;
    - the runner's job-counters.json double-counts that duplicate, and derive reports runnerJobCountersAgree = false;
    - Hadoop sub-stage counter sums and Spark dataset record counts;
    - the Neptune maximum inside the NeptuneLoad state.
  - test_pipeline_soft_reads_all_failed: every new A/B read failed. The derivation still completes, reports 4 errors, and names the placeholder file that run-record.json does not list. Missing values stay missing, never zero.
  - test_query_load_scaling_tail_and_bedrock:
    - scale-out at +240 s and scale-in 960 s after the load ended;
    - fractional Container Insights averages are rounded half-up to task levels;
    - 6 periods above the request target;
    - the phase of each event (during load, after load);
    - Bedrock estimate: USD 1.4976 at the default token prices and USD 2.9952 at overridden prices, which are recorded in derived-manifest.json.
  - test_record_without_collection_errors_field: a run record written before work order 02 is labelled as such.
  - test_dead_letter_seen_only_in_cloudwatch: the 15 s samples show no dead letter, but the DLQ Sent/Deleted sums show 1 and 1.
- `sbt check` was not run. Only experiments/** changed, which the test-gate pattern and build.sbt do not cover, as in step 1.

VALIDATION RESULTS (exact output, each in its own call):
- `==> [run-experiment] STEP validate manifest (offline)` then `==> [run-experiment] RESULT PASS manifest experiments/a-pipeline-baseline/manifest.json is valid (kind pipeline-baseline); validation only, nothing was run`
- The same two lines, with RESULT PASS, for:
  - b-pipeline-burst (pipeline-burst)
  - b0-emr-scaling-sample-07 (pipeline-burst)
  - c-embedding-backlog (embedding-backlog), passing again after the notes fix
  - d-query-load (query-load)
  - d-query-scaling (query-load)
  - e-retrieval-modes (retrieval-modes)
  - f-failure-recovery (failure-recovery), passing again after the notes fix
  - example-query-load (query-load)
- Notes lengths, all within the 2000 limit: 1936 (A), 1626 (B), 1632 (b0), 1595 (C), 1759 (D sweep), 1725 (D scaling), 1116 (E), 1777 (F).

TASK 1: D DESIGN AND ARITHMETIC
Inputs:
- The Phase 14 smoke SYNC query took 15.8 s. It made one Haiku call of 11.7 s, with 5785 input and 1339 output tokens (deployment-report.md lines 136 and 141-145). That is one sample.
- maxConcurrentLlmCalls is 8, and the synchronous deadline is 21 s.
- Rate = c x 60 / L requests per minute. A level lasts R x L / c seconds.

Why one run cannot do both:
- Four levels allow at most 62 requests per level (levels x requestsPerLevel <= 250).
- The ramp 1/2/4/8 x 62 with no pauses would stay above target for 367 s.
- But level 1 alone takes 980 s, the bound is USD 24.80, the per-level CloudWatch windows blur without pauses, and the last levels run on 2 tasks.

Manifest 1, d-query-load (sweep): levels [1,4,8,16] x 16, 120 s pauses, tail 0, maxDurationMinutes 45.
- Level 1 about 253 s, level 4 about 64 s, level 8 about 40 s, level 16 about 21-25 s. About 13 minutes in total; worst case 29.
- The request policy cannot scale out: at most one minute per level can exceed 10 requests, because two would need 22 requests and a level has 16.
- Bound: 4 x 16 x 0.10 = USD 6.40.

Manifest 2, d-query-scaling (scale-out and scale-in): concurrencyLevels [5], requestsPerLevel 120, scaleInTailMinutes 25, maxDurationMinutes 45.
- Rate: 5 x 60 / 15.8 = 19.0 requests per minute, 1.9 x the target.
- Duration: 24 x 15.8 = 379 s, at least 5 full minutes above target. The high alarm needs 3 (UNVERIFIED).
- At the 21-25 s deadline-capped latency the rate is still 12-14 per minute for 8-10 minutes.
- 5 clients is below the 8 concurrent LLM calls the service allows.
- Expected: desired count 2 about 4-5 minutes in. Scale-in 15-20 minutes after the load (infra estimate). The 25 minute tail gives 5 minutes of margin.
- Bound: 1 x 120 x 0.10 = USD 12.00.
- Leaner option: 5 x 100 requests (bound USD 10.00, 5.3 minutes of load). Less load than that is unreliable.

Expected real cost, separate from the declared bounds:
- Per question: 5785 x 1e-6 + 1339 x 5e-6 = USD 0.0125 at the Haiku 4.5 list prices of USD 1 and USD 5 per million tokens (UNVERIFIED).
- Sweep: about USD 0.80, at most about USD 2.40 if every request retried twice.
- Scaling run: about USD 1.50, at most about USD 4.50 with retries, plus about USD 0.01 for the second task.
- The declared bounds add up to USD 18.40. They are the runner's ceilings, not expected spend.

Essential versus optional:
- Essential for the gate: d-query-scaling.
- Cheap backup: b0 (EMR, under USD 0.01).
- Needed for the spec but not the gate: A, C, d-query-load, F.
- Optional: B.
- Blocked: E.
- No runnable experiment needs cycle 2. query-api autoscaling, query-worker and the Neptune series all arrive with cycle 1, and the runner calls no /v1/graph route.

TASK 2: NOTES UPDATED
- The question window is now 2015-2026.
- Autoscaling is described as authored.
- G1 status: authored, under review, not applied.
- F: query-worker = 1 and the actual dead-letter path (R2).
- A/B/b0: the new counters, the ListInstances timeline, Neptune series, and the remaining Spark gap.
- C: G3 is justified rather than open.
- E: Neptune is no longer the blocker; G9 is.
- The A, B and b0 collection bounds rose from USD 0.10 to USD 0.25. The worst case for the bounded job-history download is 2.5 GB, about USD 0.23 of egress. The expected cost is under USD 0.01.

TASK 3: DERIVE.PY
New derived outputs:
- collection_errors.csv
- emr_instances.csv, emr_instance_events.csv
- mapreduce_jobs.csv, hadoop_stage_counters.csv, spark_datasets.csv
- requests_per_target.csv, ecs_scale_events.csv, scaling.svg
- dlq_cloudwatch.csv, neptune.svg
- cost_estimate.json gains instanceTimelineEstimate.
- summary.json gains queryLoad.scaling and queryLoad.bedrockSynthesis.

How collection errors are shown:
- summary.md always has a "Collection errors" section above the measurements.
- When any read failed, the first line is a bold warning: "INCOMPLETE COLLECTION: N read(s) failed".
- Raw files holding {"error": ...} are never parsed as data.

TASK 4: example-query-load
Recommendation: delete it. It is committed (f5140ff) and still passes validation. The runner needs only a tracked, valid manifest, so an approval record written by mistake would run it. I did not delete it.

RUN RECORDS: none. No experiment ran.
RAW RESULT LOCATIONS: none.
DERIVED RESULTS AND LIMITATIONS:
- Derived results: none, because there are no runs.
- Tool limitations:
  - The per-target request rate divides by running tasks, not healthy targets, so it approximates ALBRequestCountPerTarget.
  - Scale timing is at 60 s resolution.
  - The Bedrock token series are account-wide per model ID.
  - Spark task counts and shuffle bytes are still not collected.
COST: USD 0 this step. Expected incremental cost of all runnable experiments: about USD 2.6, plus the baseline pipeline run (about USD 0.20-0.30). The standing environment (about USD 6.65/day) dominates.

ASSUMPTIONS:
- Latency at concurrency 5 is close to the single 15.8 s smoke sample.
- The managed alarms need 3 datapoints to scale out and about 15 to scale in.
- Haiku 4.5 list prices.
- The runner runs on the human's machine, so S3 reads leave AWS as internet egress.

RISKS (for routing):
- R1 (infra-engineer): query-api is I/O-bound, so its CPU may stay under 54 % during the load, which would put the CPU policy's low alarm in ALARM. Auto Scaling re-invokes a policy every minute while its alarm is in ALARM, so query-api could scale in during the load and alternate between 1 and 2 tasks (UNVERIFIED). derive.py reports this as scaleInDuringLoad.
- R2 (infra-engineer, documentation): report 02 says dlq_not_empty stays in ALARM until the malformed message expires or is purged. The code says otherwise:
  - modules/storage/src/main/scala/scholarchain/storage/queue/QueryJobQueue.scala:182-205 copies the malformed body to the DLQ and deletes it;
  - QueryWorker.scala:458-495 drains the DLQ in the same poll, recording and deleting the copy.
  So the DLQ should empty within seconds (UNVERIFIED in the cloud).
- R3 (human, read-only check): the Haiku 4.5 quotas are unknown. d-query-scaling needs about 19 calls and about 150,000 tokens per minute. Requests throttled fast would shorten the load and could prevent the scale-out.
- R4: level 16 of the sweep may trigger the query-api p95 latency alarm.
- G7: do not commit raw results until the baseline pipeline run has finished.

MANUAL ACTION REQUIRED:
- Decide on deleting example-query-load.
- Accept the D bounds (USD 6.40 and USD 12.00) or choose the 5 x 100 variant.
- Check the Bedrock quotas read-only.
- Commit experiments/** together with the cycle-1 change set.
- For F, send the malformed message at about minute 2 and stop the query-worker task at about minute 8, with failure_trigger poison-message-then-stop-query-worker.

BLOCKED-ON OWNER: none for this step. Running anything still needs the infra change set reviewed and applied (deploy-engineer), and the experiment-operator profile created by the human.
BLOCKED-ON EVIDENCE: none.
NEXT GATE: the human reviews and commits the manifests and tools. After that: a reproducible run and immutable raw results, reviewed by the human.
