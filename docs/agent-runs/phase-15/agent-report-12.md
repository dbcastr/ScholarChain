# Phase 15 agent report 12: experiment-engineer, step 1f (D notes accuracy; derive.py v7)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report.

Orchestrator diff check (2026-11-19):
- `grep -i "whatever the latency|holds at any latency"` over both D manifests and experiments/README.md finds one remaining match, README.md:107. It refers to the no-scale-out conclusion ("holds at any latency, because retries add Bedrock calls, not ALB requests"), which review-report-05 said to keep.
- jq confirms d-query-load is costBoundUsd 3.2, maxDurationMinutes 30, levels [1,2,4,8] x 8, pause 120, notes 1982 characters; d-query-scaling is 12, 45, [2] x 120, tail 25, notes 1991 characters. No parameter changed.

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 15 step 1f. A text-only fix for review-report-05 finding 1, plus the RISKS items on the README R6 text and on the d-query-scaling go condition. I also did optional item 4: derive.py v7. No AWS calls, no runs, no commits. All writes are under experiments/**.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/experiments/d-query-load/manifest.json (notes only)
- /home/daniel/Projects/ScholarChain/experiments/d-query-scaling/manifest.json (notes only)
- /home/daniel/Projects/ScholarChain/experiments/README.md
- /home/daniel/Projects/ScholarChain/experiments/tools/derive.py (v6 -> v7)
- /home/daniel/Projects/ScholarChain/experiments/tools/test_derive.py (26 -> 27 cases)

Changes:
1. Finding 1, the call bound:
   - **d-query-load notes:** "QUOTA: a level makes at most 8 FIRST attempts, plus up to 2 immediate retries for each attempt rejected or failed in under about 9.6 s; the 120 s pause exceeds 60 s, so no 60 s window holds two levels. Without retries that is at most 8 Haiku calls per minute (2 under the quota); 3 retries in one level would pass it."
     - "whatever the latency" is removed.
     - The level-1 figure of at most 4 in any 60 s stays under the existing "At 15.8 s:" prefix, so it is tied to that latency.
     - The no-scale-out conclusion now reads "at most 1 consecutive minute is above target at any latency". This is kept on purpose: retries add Bedrock calls, not ALB requests.
     - "Any throttle is reported as BEDROCK THROTTLED, never re-tuned; derive compares the per-minute synthesis Invocations with 8."
   - **d-query-scaling notes:** "any 60 s holds at most 8 FIRST attempts (10, the quota, if 4 successive latencies average 15 s or less), plus up to 2 immediate retries for each attempt rejected or failed in under about 9.6 s; any throttle is reported as BEDROCK THROTTLED."
   - **README:**
     - The "Facts" section now has a Retries bullet: StructuredCaller, maxWorkflowRetries 2, retry when the time left is at least the failed attempt's latency, no backoff, so a first attempt that fails in under about 9.6 s is retried at once.
     - The part 1 paragraph states the first-attempts bound and the reviewer's example (11 calls in about 8 s). It also says the 2-call margin absorbs at most 2 retries, and that a throttle is reported as BEDROCK THROTTLED.
     - "This holds at any latency" is replaced. The scale-out conclusion holds at any latency because retries do not add ALB requests; the level-1 figure of 4 per minute holds only while L >= 15 s.
     - Also updated to "first attempts" wording: the table rows for d-query-load and option (ii), the scaling "Quota" bullet, R3, and the pointer under "Haiku demand versus 10 requests per minute". The step 1b and 1c history text is left as history.
   - No parameter, costBoundUsd or maxDurationMinutes changed (I checked with jq).
   - Notes lengths: 1982 (d-query-load) and 1991 (d-query-scaling), both 2000 or fewer. To fit the limit I shortened some wording:
     - d-query-load: the worst-case sentence and the pause sentence.
     - d-query-scaling: the tfvars path ("course.tfvars (infra-engineer)"), "(accepted)", and the describe-alarms aside.
     - d-query-scaling: the separate "scale-out is reliable while latency stays at or below 20 s" sentence. Its content moved into the go condition.
2. **R6:** the heading and text now say the limit is implemented in modules/rag (ModelCallLimiter, policy model-call-limit-v1, work order 03 and repair 03, review-report-05 APPROVE) and reaches the cloud only with the C1' commit and deploy. The Facts bullet says the same. The deployed Phase 14 state is still unenforced until then. I checked the policy name `model-call-limit-v1` in ModelCallLimiter.scala:181.
3. **Go condition:** "a level-2 answered p50 of 15 s to about 20 s (above 20 s expect no scale-out)" is now in the d-query-scaling notes, README precondition 3 (with the reason: minutes with 2 waves break the 3-minute high-alarm run), execution-order step 6, and the latency-robustness bullet.
4. **derive.py v7** (generator scholarchain-experiment-derive-v7):
   - New constant SYNTHESIS_FIRST_ATTEMPT_BOUND_PER_MINUTE = 8. It is a D design value; the applied quota is still read from bedrock-quotas.json.
   - New queryLoad.bedrockSynthesis fields: firstAttemptBoundPerMinute, maxInvocationsPerMinute, minutesAboveFirstAttemptBound, minutesAboveFirstAttemptBoundUtc, firstAttemptBoundNote.
   - The new fields are null unless the Invocations series has data and a 60 s period.
   - summary.md adds a "SYNTHESIS CALLS ABOVE THE DESIGN BOUND" line when any minute is above 8.
   - The docstring is updated, and the README has a new "derive.py v7" section.
   - Tests:
     - New test_synthesis_invocations_compared_with_first_attempt_bound. It covers 8 (within), 9 (above), a 300 s series (null) and an empty series (null).
     - Added assertions in test_query_load_scaling_tail_and_bedrock (20 per minute: 6 minutes above, line present) and in test_bedrock_throttles_flagged_per_minute (max 2: 0 above, line absent).

COMMANDS RUN:
- Read-only: cat, sed -n, grep, jq on the review report, manifests, README, derive.py and test_derive.py; grep for model-call-limit-v1 in modules/rag; git diff --stat and git status on experiments/; find for __pycache__, raw/ and derived/.
- Text edits with python3 -I string replacement (each replacement had to match exactly once) and with the Edit tool.
- Two guard refusals, neither retried as written:
  - A Bash heredoc that edited test_derive.py was refused. Unquoted `*` in the test code was read as a glob that could name a gated script, so the file did not change. I made the same edits with the Edit tool.
  - A mutation loop with variable paths was refused: the guard read a variable in command position. I re-ran it with literal paths in separate calls.
- Mutation check in scratch copies under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/ (mut-ge: `>=` instead of `>`; mut-noperiod: the 60 s period check removed). Both runs gave "FAIL: test_synthesis_invocations_compared_with_first_attempt_bound ... Ran 27 tests ... FAILED (failures=1)".
- The validations below, one call per manifest.

TEST RESULTS (exact output):
```
$ python3 -I -W error::ResourceWarning experiments/tools/test_derive.py
...
test_synthesis_invocations_compared_with_first_attempt_bound (__main__.DeriveTests.test_synthesis_invocations_compared_with_first_attempt_bound) ... ok
...
----------------------------------------------------------------------
Ran 27 tests in 0.203s

OK
```
All 27 cases printed "ok" (the full list was shown in the first run; the final run's tail is above). sbt check was not run, because no Scala or build file changed.

VALIDATION RESULTS (exact output):
```
$ scripts/run-experiment.sh --validate-manifest experiments/d-query-load/manifest.json
==> [run-experiment] STEP validate manifest (offline)
==> [run-experiment] RESULT PASS manifest experiments/d-query-load/manifest.json is valid (kind query-load); validation only, nothing was run
$ scripts/run-experiment.sh --validate-manifest experiments/d-query-scaling/manifest.json
==> [run-experiment] STEP validate manifest (offline)
==> [run-experiment] RESULT PASS manifest experiments/d-query-scaling/manifest.json is valid (kind query-load); validation only, nothing was run
```
- Notes lengths (jq): 1982 and 1991.
- No __pycache__, .pyc, raw/ or derived/ under experiments/.

RUN RECORDS: none (no run).
RAW RESULT LOCATIONS: none.
DERIVED RESULTS AND LIMITATIONS: none produced. derive v7 limitations, as stated in firstAttemptBoundNote:
- It compares calendar-minute Sums, so a minute at or below 8 does not prove that every sliding 60 s window was.
- From knowledge (UNVERIFIED): AWS/Bedrock Invocations counts successful calls, and throttled attempts are in InvocationThrottles.
- The series is account-wide for the model ID.
- A minute above 8 is a measured comparison, not a cause: retries and other callers in the account both add calls.
COST: USD 0.

ASSUMPTIONS:
- The 9.6 s figure is (21 s deadline - about 1.8 s before synthesis) / 2, as in the review.
- The 8 in derive.py is a design constant tied to the step 1e/1f D manifests, not an environment value. If D's design changes, this constant changes too, under a new generator version.

RISKS:
- Bumping the generator to v7 changes the derived-manifest version string. No derived results exist yet, so nothing needs re-deriving.
- The notes are within 9-18 characters of the 2000 limit, so any further addition needs a cut elsewhere.
- The check.sh evidence still predates the experiments/** edits. G3 and G12 need a fresh ./scripts/check.sh before ratification (unchanged from review-report-05).

MANUAL ACTION REQUIRED:
- The human re-runs ./scripts/check.sh before ratification.
- The human's decision on service_autoscaling_request_target = 4 is still open.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator does a diff check of finding 1 (no re-review beyond that was requested). derive.py v7 is a small behaviour addition, so a code-reviewer look at derive.py and test_derive.py is advisable. Then comes the human's request-target decision, the C1' plan, and ratification. Later: reproducible runs, with immutable raw results reviewed by the human.
