# Phase 15 agent report 09: experiment-engineer, step 1e (experiment D under the Haiku quota; N2)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 15 step 1e. Redesign experiment D for the Haiku quota of 10 requests per minute (decision-04, no increase), evaluate the scale-out options and recommend one, update the manifest notes, experiments/README.md and the gate plan, validate the changed manifests, run the derive self-test, and fix review-report-03 N2 in derive.py. Limits: no AWS calls, no runs, no commits, writes only under experiments/**.

Summary:
- **The sweep fits under the quota.** `d-query-load` is now 4 levels (1, 2, 4, 8 clients) x 8 requests, with 120 s pauses. That is at most 8 Haiku calls in any minute, whatever the latency. Bound USD 3.20.
- **Recommendation: option (ii).** infra-engineer sets `service_autoscaling_request_target = 4` in `infra/terraform/environments/course.tfvars` (default 10 in variables.tf; course.tfvars does not set it today). With that, `d-query-scaling` (2 clients x 120 requests, 25 min tail) scales query-api from 1 to 2 tasks and back to 1 with every query answered. Bound USD 12.00, unchanged.
- **D bounds total USD 15.20**, within the accepted USD 18.40. Expected real cost is about USD 1.90.
- **N2 is fixed** in derive.py, which is now v6 and has 26 tests.

FILES CREATED: none in the repository. One scratch file: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/mutate_n2.py (the revert check).

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/experiments/d-query-load/manifest.json (sha256 db1c1082…)
  - levels [1,2,4,8]; requestsPerLevel 8; pause 120 s; period 60 s; tail 0
  - maxDurationMinutes 45 -> 30; costBoundUsd 6.40 -> 3.20
  - notes rewritten (1889 characters)
- /home/daniel/Projects/ScholarChain/experiments/d-query-scaling/manifest.json (690cec1c…)
  - concurrencyLevels [5] -> [2]; requestsPerLevel 120; tail 25 min
  - maxDurationMinutes 45 and costBoundUsd 12.00, both unchanged
  - notes rewritten (1995 characters), with the request-target-4 precondition
- /home/daniel/Projects/ScholarChain/experiments/README.md (ec84cf59…)
  - status line, layout row and both manifest rows
  - new section "Experiment D under the Haiku quota of 10 per minute (step 1e, current design)": facts, per-minute arithmetic, options table, recommendation, the exact infrastructure change, why 4, timing, preconditions and the gate plan
  - the step 1b design, recommendation (a) and the demand table marked as superseded history
  - new section "derive.py v6"
  - also updated: the operator session, budget, G2, R3, R4, R6 and execution-order steps 5-6
- /home/daniel/Projects/ScholarChain/experiments/tools/derive.py (1f6da354…): N2 fix; generator `scholarchain-experiment-derive-v6`.
- /home/daniel/Projects/ScholarChain/experiments/tools/test_derive.py (b49893d4…): 2 new tests and 3 updated assertions.

DESIGN 1: d-query-load (sweep)
Inputs:
- An answered query makes exactly 1 Haiku call and takes about 15.8 s.
- The clients are a closed loop. All clients of a level start together, so a level of c clients sends waves of c requests, one wave every 15.8 s.
- A 60 s window holds at most 4 waves, so c clients running for a minute make up to 4c calls. That is under 10 only for c <= 2.

So the level size is what bounds the calls:
- 8 requests per level means at most 8 calls per level, at any latency.
- The 120 s pause is longer than 60 s, so no 60 s window holds calls from two levels.
- Result: at most 8 per minute, in sliding windows as well as calendar minutes.

| Level | Clients x requests | Waves | Duration | Most calls in any 60 s | Most ALB requests per calendar minute | Peak concurrent model calls per task |
|---|---|---|---|---|---|---|
| 1 | 1 x 8 | 8 of 1 | 126 s | 4 (calls at 1.8/17.6/33.4/49.2 s; next at 65.0 s) | 4 | 1 |
| 2 | 2 x 4 | 4 of 2 | 63 s | 8 | 8 | 2 |
| 4 | 4 x 2 | 2 of 4 | 32 s | 8 | 8 | 4 |
| 8 | 8 x 1 | a burst of 8 at level start | 16-21 s | 8, within about 2 s | 8 | 8, equal to maxConcurrentLlmCalls, so no permit wait |

- **Bursts at level start** are 1, 2, 4 and 8 calls; the largest is the whole level.
- **Separable minutes:** the runner sleeps 120 s after a level's last response. Any 120 s interval contains one whole calendar minute with no requests.
- **Timeline:** 0-126, 246-309, 429-461 and 581-597 s, about 10 minutes. Worst case 21 minutes: 15 sequential requests at the 60 s client limit plus the pauses.
- **No scale-out at target 10 or 4.** Two minutes above 4 would need 10 requests, so at most 1 consecutive minute is above target (the high alarm is assumed 3 of 3, UNVERIFIED).

DESIGN 2: scale-out and scale-in
At target 10, no unthrottled load can scale out: 3 minutes above 10 need 33 requests, and the quota allows 30.

| Option | Verdict | Bound | Expected cost |
|---|---|---|---|
| (i) b2, 5 clients | Throttled. About 10 answers plus about 40 abstentions per minute (estimate), with 2 immediate retries each. The 2.4 min load ends before the second task is up. This measures the quota | USD 12.00 | about USD 0.30 |
| **(ii) target 4, 2 clients (recommended)** | Unthrottled scale-out and scale-in | **USD 12.00** | **about USD 1.50 Bedrock, under USD 0.05 Fargate** |
| (iii-a) 3 clients, target 10 | A milder b2, still throttled | USD 12.00 | about USD 1.20 |
| (iii-b) 2 clients, target 10 | No scale-out | USD 12.00 | about USD 1.50 |

Nothing else fits the runner's schema: the question and the mode are fixed, and there is no pacing.

Why target 4 holds (2 clients, 7.6 per minute):
- **Load per minute:** each calendar minute holds 3-4 waves, so 6 or 8 requests (README table: 8, 8, 8, 8, 6).
- **Scale-out:** at 1 task, 6-8 > 4, so the policy asks for ceil(7.6 / 4) = 2 tasks.
- **No flapping:** at 2 tasks each gets 3-4 per minute, which is not above 4. Removing one would give 6-8 > 4, so there is no scale-in during the load.
- **Idle traffic is 0:**
  - ALB health checks are not counted in RequestCount or RequestCountPerTarget. This is from knowledge of the documentation, not re-read in this step. infra-engineer's observation agrees: 0 in every minute for 6 hours on healthy, health-checked target groups.
  - ECS container health checks run inside the task.
  - query-api does not call graph-api through the ALB. In a read-only grep of services and rag main code, graph-api appears only as a service kind.
- **Limits of the design:**
  - The scale-out is reliable while latency is at or below 20 s.
  - The quota holds at 8 calls per 60 s while latency is above 15 s. Between 12 and 15 s it reaches 10, the quota but not above it.
  - Rejected alternatives: target 3, target 2 with 1 client, and target 5 (reasons in the README).

Expected timing, with t = 0 at the first request:

| Event | Expected time |
|---|---|
| desired count 2 | t = 3-5 min |
| second task healthy | t = 5-7 min |
| both tasks serve | until the load ends at 15.8 min |
| desired count 1 | t = 32-34 min |
| running count 1 | t = 34-36 min |
| end of the tail | t = 40.8 min, plus one metric period (5-7 min margin) |

The runner cuts the tail only if the load takes more than 19 minutes. The second task adds no answer capacity, because the quota is account-wide. The run measures the scaling mechanism and its timing, and the write-up must say so.

Infra change, for infra-engineer with the human's approval:
- Set `service_autoscaling_request_target = 4` in `infra/terraform/environments/course.tfvars`.
- Expected plan: an in-place update of `aws_appautoscaling_policy.requests["query-api"]` target_value 10 -> 4.
- The variable is shared, so graph-api gets the same target in cycle 2.
- The tftest compares against the variable, so no literal 10 needs to change there. Only the prose in the infra README and the autoscaling.tf comments says 10.
- It can go into C1' before the S3-backend plan.

GATE PLAN:
- `d-query-scaling` at target 4 shows the ECS scale-out and scale-in. The fallback is b0, the EMR scale evidence.
- `d-query-load` shows the four-level sweep at fixed capacity.
- Order: d-query-load first, then d-query-scaling, and the second only if the first showed no BEDROCK THROTTLED and a level-2 answered p50 of at least 15 s.

N2 FIX (derive.py v6):
- New `cost_estimate.json` fields:
  - `clusterLifetimeSeconds`;
  - `integralCoveredSeconds`, the union of the paired periods clipped to the lifetime;
  - `integralCoverageFraction`;
  - `integralOmitsPeriods`: true when a timestamp was skipped or the coverage is below the lifetime, and null for the labelled fallback;
  - `integralBoundNote`, which says the figure is relative to the Maximum-per-period integral and is not a bound on real worker-hours.
- The `method` text says the same. `integralIsLowerBound` is removed. summary.json `emr` gains `costIntegralCoverageFraction` and `costIntegralOmitsPeriods`.
- New tests:
  - `test_emr_cost_uncovered_leading_period`, the reviewer's input: 900 of 1500 s covered, fraction 0.6, flag true with 0 skipped timestamps;
  - `test_emr_cost_full_coverage_not_flagged`, a control: flag false, coverage 1.
- Updated assertions: the gap test now expects 900 of 1500 s covered; the fallback test expects null coverage fields; the version test expects v6.

COMMANDS RUN:
- Read-only:
  - the decision, report, work-order and review files;
  - scripts/lib/experiment.sh, and the query-load part of scripts/run-experiment.sh (grep and sed -n);
  - infra/terraform autoscaling.tf, variables.tf, outputs.tf, course.tfvars and the tftest (grep);
  - the course config (grep), and grep of services main code for graph-api.
- Edits with Write and Edit; sed -i on the derive version line and to shorten the manifest notes.
- `jq` for the notes lengths.
- `python3 -I .../scratchpad/mutate_n2.py`.
- `scripts/run-experiment.sh --validate-manifest`, twice, one call each.
- The self-test twice.
- git status, find and sha256sum.
- The guard refused two commands as false positives on file text: a find combined with a grep, and a python heredoc edit. I did not retry variants and used separate calls or the Edit tool.
- No AWS, terraform, sbt or git-write commands.

TEST RESULTS:
- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`, final run, exit 0:
```
----------------------------------------------------------------------
Ran 26 tests in 0.171s

OK
```
  All 26 test lines printed `ok`, including test_emr_cost_full_coverage_not_flagged and test_emr_cost_uncovered_leading_period.
- Revert check: "coverage ignored (v5 flag): exit 1, failing tests ['test_emr_cost_uncovered_leading_period']" / "coverage not clipped to lifetime: exit 1, failing tests ['test_emr_cost_full_coverage_not_flagged']" / "fallback claims completeness: exit 1, failing tests ['test_pipeline_capacity_events_and_cost']" / "all mutations killed".
- sbt check was not run: only experiments/** changed, which is outside the test-gate pattern, as in earlier steps.

VALIDATION RESULTS (exact output):
- `==> [run-experiment] STEP validate manifest (offline)` / `==> [run-experiment] RESULT PASS manifest experiments/d-query-load/manifest.json is valid (kind query-load); validation only, nothing was run`
- `==> [run-experiment] STEP validate manifest (offline)` / `==> [run-experiment] RESULT PASS manifest experiments/d-query-scaling/manifest.json is valid (kind query-load); validation only, nothing was run`
- No __pycache__, derived/ or raw/ directory is left under experiments/.

RUN RECORDS: none; no experiment ran.
RAW RESULT LOCATIONS: none.
DERIVED RESULTS AND LIMITATIONS: no derived results.
- Sweep: 8 samples per level, so p95 is close to the maximum.
- Scaling run: the second task adds no answer capacity.
- Timing rests on the UNVERIFIED alarm shapes (3 of 3 and 15 of 15).
COST: USD 0 this step. Bounds: d-query-load USD 3.20 and d-query-scaling USD 12.00, total USD 15.20 against the accepted USD 18.40. Expected about USD 0.40 + USD 1.50 of Bedrock, plus under USD 0.05 of Fargate.

ASSUMPTIONS:
- 15.8 s latency (one smoke sample) and 1 Haiku call per answered query.
- The managed alarms are 3 of 3 high and 15 of 15 low, and the low threshold is below the target. All UNVERIFIED, but the no-flap argument does not depend on the low alarm.
- ALB health checks are excluded from RequestCount. This comes from knowledge of the documentation plus infra-engineer's observation.
- rag-engineer's limiter allows 8 concurrent model calls per task.
- ingress_allowed_cidrs keeps outside traffic off the ALB.

RISKS:
- Bedrock's enforcement granularity is unknown. If 4 successive scaling-run latencies average 15 s or less, a minute reaches 10 calls (the quota, not above it). At an average of 12 s or less it would throttle. derive flags any throttle.
- Above about 20 s of latency the scale-out becomes unreliable.
- Target 4 also applies in normal course use: more than 4 queries per minute sustained for 3 minutes adds a second task (max 2).
- The check.sh evidence at target/check/20261119T215842Z-f8471f068571 is now older than experiments/tools and the manifests. G12 and G3 need a fresh `./scripts/check.sh` before ratification.

MANUAL ACTION REQUIRED:
- The human decides on option (ii), meaning the request target 4.
- If approved, route infra-engineer to set it in course.tfvars and update the G2 prose, ideally before the C1' plan.
- After the apply, read describe-alarms (read-only).
- Re-run ./scripts/check.sh, then commit experiments/**.

BLOCKED-ON OWNER: none for this step. d-query-scaling's run precondition depends on infra-engineer's change and the human's approval.
BLOCKED-ON EVIDENCE: none.
NEXT GATE: the human decides on the request target and reviews the manifests and derive v6. Then a reproducible run with immutable raw results, reviewed by the human.
