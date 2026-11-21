# Phase 15 agent report 06: experiment-engineer, step 1d (derive.py v4 and notes)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 15 step 1d.
1. Update experiments/tools/derive.py and test_derive.py for the repair 01 runner changes (agent-report-04).
2. Correct the manifest notes and experiments/README.md where they are now wrong.
3. Re-run the self-test and validate every changed manifest.
Limits: no AWS calls, no runs, no commits; writes only under experiments/**.

Summary:
- derive.py is now v4 and handles every runner change in agent-report-04. The self-test grew from 17 to 20 cases, and all pass.
- On the same input, derive's recomputations match the runner's own functions exactly.
- Three manifests changed, notes only, and each validates. No parameter or `costBoundUsd` changed.

FILES CREATED: none in the repository. Scratch files only, under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/: mutate.py, xcheck_inputs.py, xcheck_runner.sh, xcheck_compare.py, set_notes.py, notes/*.txt, xcheck/.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/experiments/tools/derive.py (sha256 096c7149…). Generator version is now scholarchain-experiment-derive-v4.
- /home/daniel/Projects/ScholarChain/experiments/tools/test_derive.py (2265aa09…)
- /home/daniel/Projects/ScholarChain/experiments/README.md (28c29692…)
- /home/daniel/Projects/ScholarChain/experiments/d-query-scaling/manifest.json (c4e3cb4b…): notes only, 1850 -> 1994 characters.
- /home/daniel/Projects/ScholarChain/experiments/d-query-load/manifest.json (cde2c590…): notes only, 1839 -> 1989 characters.
- /home/daniel/Projects/ScholarChain/experiments/f-failure-recovery/manifest.json (5fcf8cf5…): notes only, 1777 -> 1928 characters.
- Each notes field was replaced by a script that refuses to write if any other field would change. Bounds after the edit:
  - d-query-scaling: cost bound 12, maxDurationMinutes 45, parameters [5] x 120, tail 25.
  - d-query-load: 6.4, 45, levels [1,4,8,16] x 16.
  - f-failure-recovery: 0.1, 25, 20 min observation, 15 s polls.

TASK 1, derive.py v4:
- **requests.csv:**
  - The header must be exactly the 9-column or the 11-column format, and every line must have the header's field count. A malformed `abstained`/`abstention_code` pair stops the derivation (a code with false, an empty or lowercase code with true, any other flag).
  - Per level in levels.csv (new columns appended): answered, abstained, outcome_unknown (a 2xx reply with no flag), answered p50/p95/p99, abstained p50/p95, answered_throughput_rps and abstained_throughput_rps.
  - New abstention_codes.csv. requests_per_minute.csv and bedrock_per_minute.csv gain answered and abstained columns.
  - The summary.md level table adds answered, abstained, answered p50/p95 and answered throughput.
  - 9-column files are still read: answered and abstained stay empty (missing, never 0), summary.md opens with "REQUESTS.CSV FORMAT: 9 columns…", and notMeasured names the gap.
- **runIds.requestOutcomes:** recomputed with the runner's definitions (http200 means status 200 exactly; answered and abstained follow the column whatever the status) and compared in queryLoad.requestOutcomes.agree (true, false, or null when absent).
- **Bedrock quotas:**
  - Read from bedrock-quotas.json (sha256-checked); otherwise from resourceLimits.bedrockQuotas when the raw file is absent.
  - Shown as "**BEDROCK QUOTAS (applied value read by the runner at run time): L-CCA5DF70 (name) = 10 [bedrock-quotas.json]**", directly after BEDROCK THROTTLED.
  - When missing, the line gives the reason: "read failed: …", the collectionErrors text, or "not recorded … older than Phase 15 repair 01".
  - The BEDROCK THROTTLED text now states the abstained/ok counts and codes for 11-column files. A new ABSTENTIONS line appears when any 2xx reply was an abstention.
- **Job history:** jobCounters.mapreduceJobHistory = {filesKept, filesAttempted, filesNotKept, collectionErrors, totalsComplete, meaning}.
  - When totalsComplete is false, emr.notCollected gains "part of the MapReduce job history".
  - Older records get null with an explanation.
  - Files skipped by the size or count bound are not counted as attempted; they appear only in collectionErrors.
- **Hadoop counters:**
  - derive no longer reads OUTPUT_RECORDS anywhere. It recomputes each stage from hadoop-pipeline-report.json under hadoop-stage-output-counters-v1, with the runner's own anchored patterns.
  - Rejected counts only REJECTED or `<dataset>`.REJECTED (DERIVED_REJECTED is excluded). Unknown stages or unmatched counters give null, never 0.
  - Each stage is compared with job-counters.json hadoop.stages. hadoop_stage_counters.csv columns: stage, status, input_records, rejected_records, output_records, output_counter, counters, runner_agrees.
  - Summary fields: hadoopOutputCounterPolicy, runnerHadoopOutputCounterPolicy, runnerHadoopStagesAgree, hadoopStagesWithoutOutputCounter.
  - The counter names were checked read-only against modules/hadoop: JobSupport.scala Counters, and the PipelineDriver key format "scholarchain.`<stage>`/`<name>`".
- **service_autoscaling:** queryLoad.scaling gains followsLoad, followsLoadNote and requestMetric. Older outputs give null and "not recorded".
- **maxDurationMinutes 1..100:** derive does not read it. All 9 manifests are within the bound.

TASK 2, notes and README:
- README:
  - Status line: step 1d.
  - Autoscaling inputs rewritten: FILL(RequestCountPerTarget,0), both policies with scale-in, scale-in needs both ready, describe-alarms check.
  - d-query-scaling timing replaced with agent-report-04's table: desired 2 at 3-5 min; second task healthy at 5-7 min, about when the load ends, so it may serve little traffic; desired 1 at 22-24 min; running 1 at 24-26 min; tail ends at 31.3 min with 5-7 min margin.
  - At quota 10, the second task would come up after the about 2.4-minute load (estimate).
  - The applied value 10 confirmed by GetServiceQuota.
  - The quota-recording text now says the runner records the quota.
  - New sections "Experiment-operator session (repair 01)" and "derive.py v4 (step 1d)".
  - Gap rows G1, G2 and G5 updated.
  - R1 marked fixed, R2 resolved, R5 fixed with its remaining limitation (codes are best-effort from the summary text).
  - Execution order: commit the example deletion (it clears G3), profile with duration_seconds 7200, describe-alarms after the apply, assume the role right before the run, the DLQ expectation for F.
- **Session limits:** 7200 s role, maxDurationMinutes 1..100 leaving 20 minutes, role chaining or an SSO source capping the session at 1 hour, and the 45-minute manifests fitting only in a fresh session.
- **DLQ behaviour for F:** the worker drains the DLQ within seconds (QueryJobQueue.scala 182-205, QueryWorker.scala 458-495). The dlq_not_empty alarm fires for one 5-minute period or not at all and returns to OK without a purge.
- **Manifest notes** (d-query-scaling, d-query-load, f-failure-recovery) carry the same corrections. a, b, b0, c and e needed none.

COMMANDS RUN:
- Read-only reads with Read, sed -n, grep and jq: agent reports 04 and 05, derive.py, test_derive.py, the README, the manifests, scripts/lib/experiment.sh, scripts/run-experiment.sh, scripts/lib/metrics.sh, infra/terraform/outputs.tf, the infra README sections, and the modules/hadoop counter names.
- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`: three runs (1 expected failure, then OK, then the final OK).
- A mutation check (scratch mutate.py): 8 in-memory mutations of derive, and every one made a test fail.
- A cross-check: xcheck_runner.sh sourced scripts/lib/experiment.sh and ran its pure functions sc_experiment_job_counters and sc_experiment_request_outcomes locally (jq and awk only, no AWS) on synthetic input. xcheck_compare.py compared the results with derive.
- set_notes.py three times. Two refusals for length over 2000; I shortened the text and the third pass wrote.
- `scripts/run-experiment.sh --validate-manifest` three times, each in its own call.
- The guard refused two commands, and I did not retry variants: a jq for-loop (a `$f` command word) and a sed with `$/`. I used single jq calls and the Edit tool instead.
- No AWS, terraform, sbt or git-write commands.

TEST RESULTS:
- Final run of `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`: "Ran 20 tests in 0.051s" / "OK".
- New tests: test_query_load_answered_abstained_and_quotas, test_runner_outcome_mismatch_and_quota_read_failure, test_requests_csv_malformed_refused.
- Updated tests: the pipeline counters test now uses real counter names plus an OUTPUT_RECORDS decoy, checks a runner mismatch on the teams stage, and records 3 job-history files read with 2 kept. The 9-column, soft-read and scaling tests gained assertions.
- The first run failed exactly as expected: the old fixture's invented OUTPUT_RECORDS counter was no longer read.
- Cross-check output:
  - "stage normalize in 150 rej 10 out 140 agree True … candidates … out 11 agree True … hadoop policy hadoop-stage-output-counters-v1 all stages agree True"
  - requestOutcomes from derive and the runner are both {"abstained": 5, "abstentionCodes": {"DEADLINE_EXCEEDED": 1, "MODEL_TRANSIENT": 4}, "answered": 5, "http200": 11, "requests": 12}: "requestOutcomes agree True".
- sbt check was not run: only experiments/** changed, which is outside the test-gate pattern, as in steps 1 to 1c.

VALIDATION RESULTS (exact output):
- `==> [run-experiment] STEP validate manifest (offline)` / `==> [run-experiment] RESULT PASS manifest experiments/d-query-scaling/manifest.json is valid (kind query-load); validation only, nothing was run`
- `==> [run-experiment] STEP validate manifest (offline)` / `==> [run-experiment] RESULT PASS manifest experiments/d-query-load/manifest.json is valid (kind query-load); validation only, nothing was run`
- `==> [run-experiment] STEP validate manifest (offline)` / `==> [run-experiment] RESULT PASS manifest experiments/f-failure-recovery/manifest.json is valid (kind failure-recovery); validation only, nothing was run`

RUN RECORDS: none; no experiment ran.
RAW RESULT LOCATIONS: none.
DERIVED RESULTS AND LIMITATIONS:
- No derived results, because there are no runs.
- Abstention codes are the runner's best-effort reading of the answer summary. The audited code is in the explain record.
- requests_per_target.csv still approximates the policy metric from ALB RequestCount, because the runner exports no RequestCountPerTarget.
- AWS/Bedrock series remain account-wide.
COST: USD 0 this step.

RECOMMENDATION (report only, not applied; the human accepted the current D bounds):
- In d-query-scaling the second task is expected healthy at about 5-7 min, while the load ends at about 6.3 min, so it may serve little load.
- If the human wants both tasks to serve traffic, a new reviewed manifest version could use requestsPerLevel 190 (5 clients, about 10 min at about 19 per minute):
  - bound 190 x USD 0.10 = USD 19.00, within the USD 25 schema cap and the 250 levels-times-requests limit;
  - expected Bedrock about USD 2.40;
  - maxDurationMinutes 45 still fits: load 10 + tail 25 + 1 period = 36 min, desired 1 at about 26-28 min, about 5-8 min of margin.
- This only helps once L-CCA5DF70 is at least 30. At 10, throttled abstentions shorten any load to a few minutes.
- A cheaper middle option: 160 requests, about 8.4 min of load, USD 16.00.

ASSUMPTIONS:
- The timing figures come from infra-engineer and rest on the UNVERIFIED alarm shape (3 of 3 high, 15 of 15 low).
- A requests.csv file never mixes formats, because the runner writes the header once per run.
- Strict refusal of a malformed requests.csv is preferred to a partial derivation, which is the existing derive policy for raw data.

RISKS:
- Bedrock quota 10 (unchanged): D results will be dominated by throttling until the quota is raised. They are now measurable as abstentions.
- Finding for infra-engineer (optional, non-blocking): export ALB RequestCountPerTarget (and HealthyHostCount) for query-api, so derive can check the policy metric directly instead of approximating it.
- G3 of ./scripts/check.sh fails until the human commits the example-query-load deletion (agent-report-04).

MANUAL ACTION REQUIRED:
- Commit the experiments/** changes and the example-query-load deletion with the cycle-1 change set; this clears G3.
- Decide whether to raise L-CCA5DF70 (recommendation (a) of step 1c stands).
- Optionally decide on a longer d-query-scaling load, as a new reviewed manifest.
- After the apply, create the profile with duration_seconds 7200 and run the read-only describe-alarms check.

BLOCKED-ON OWNER: none.
BLOCKED-ON EVIDENCE: none.
NEXT GATE: the human reviews and commits the manifests and tools, and resolves the quota. Then a reproducible run and immutable raw results, reviewed by the human.
