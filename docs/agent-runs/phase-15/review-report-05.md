# Phase 15 review report 05: code-reviewer on rag repair 03 and experiment D step 1e

Archived by the orchestrator on 2026-11-19, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15 review 05 (read-only). Scope 1 re-reviews rag-engineer's repair 03 (repair-03.md, author report agent-report-11.md) against review-report-04 findings 1 and 2 and item R. Scope 2 reviews experiment-engineer's step 1e (agent-report-09.md, decision-04-d-quota.md): the D manifests, experiments/README.md, and derive.py v6 with test_derive.py.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN (all read-only):
- `cat -n`/`sed -n`: ModelCallLimiter.scala, ModelPort.scala (StructuredCaller 600-850), ModelCallLimitSuite.scala (all 693 lines), CollaborationWorkflow.scala (210-235, 495-512), BedrockEmbedder.scala, AwsClients.scala, scripts/run-experiment.sh (76-100, 300-440, 600-760), scripts/lib/experiment.sh (10-48), autoscaling.tf (1-175), course.tfvars, variables.tf, experiments/README.md (40-420, 600-700), derive.py (84-108, 940-1080), test_derive.py (395-540).
- `git diff`: ModelPort.scala, CollaborationWorkflow.scala, WorkflowConfig.scala. `git status --porcelain` on modules, tests, prompts and experiments.
- `ls -l --time-style=full-iso` and `find -newer` comparing target/rag-repair-03/sbt-check.log with the modules/rag sources.
- `grep`: the sbt-check and mutation logs, the course config, every withPermit and StructuredCaller call site, every service_autoscaling_request_target reference, and the derive fields.
- `diff`: the target/rag-repair-03/backup copies against the live files.
- `find experiments` for raw/, derived/ and __pycache__. `jq` on the manifest notes lengths.
- One guard refusal: a grep with `\|` in the same call as the gated runner script. I did not retry it as written. I split the pattern into `-e` options in a separate call.
TEST RESULTS: not run (the reviewer is read-only). I read target/rag-repair-03/sbt-check.log:
- 0 `[error]` lines;
- ModelCallLimitSuite 21/21, rag 374 passed with 3 ignored;
- scalafmt checked;
- `markTestRun: all check steps passed` at 17:31:45.
I read the mutation logs:
- M1 fails 1 test (the maxWaitMs reserve test, line 314);
- M1b fails 2 (both finding-1 tests);
- M2 fails 2 (both finding-2 tests).
I did not run test_derive.py. Its 26/26 result and the revert check are the author's.
VALIDATION RESULTS:

Scope 1 (rag repair 03): findings 1 and 2 and item R are fixed, and I found no regressions.
- Finding 1 (reserve):
  - StructuredCaller passes `reserve = if (n == 1) 0 else lastLatency` (ModelPort.scala:783). lastLatency is the invocation's own latency, measured inside the permit.
  - The limiter clamps the reserve to >= 0 (ModelCallLimiter.scala:92). The budget is `max(0, remaining - reserve)` (:135).
  - Negative or zero time left gives budget 0. There is then no wait, no tryAcquire, and the outcome is TIMED_OUT with grantedTooLate=false.
  - Unknown remainingMs (None) ignores the reserve and polls until deadlinePassed. This matches the retry rule, whose outOfTime check also does nothing when the time left is unknown, and the scaladoc says so.
  - In production remainingMs is always `Some(deadlineMs - elapsed)` (CollaborationWorkflow.scala:504), so the None path is test-only.
- Finding 2 (re-check after the wait):
  - At :159-160 the permit is usable only if `acquired && !deadlinePassed() && remaining.forall(l => l > 0 && l >= reserve)`. This is the same `>=` comparison as the retry rule at ModelPort.scala:722, so the two cannot disagree.
  - A permit granted too late is released once (:161). The fatal-sink path releases only `if (usable)` (:172), so nothing is released twice.
- Releases: I checked every path.
  - Granted too late: released at :161.
  - Interrupted: no permit is held when tryAcquire throws.
  - Sink throws during the interrupt: the error is attached as suppressed and the InterruptedException is rethrown, with no permit held.
  - Fatal sink after a usable grant: the permit is released.
  - Body: released in the finally block.
- Counter invariant `waits == waitsGranted + timeouts + interrupted`: it holds on every path. The paths are:
  - the fast path, which counts no wait (an interrupt flag already set throws before waits++);
  - budget <= 0 or deadline passed: timeout;
  - tryAcquire false: timeout;
  - granted but unusable: timeout;
  - usable: granted, including when the fatal sink then releases the permit;
  - InterruptedException: interrupted.
- Tests: the four new tests fail without their fix (mutation logs). The finding-2 tests and the maxWaitMs test are deterministic: the state changes while the holder still holds the permit, or remainingMs is constant. I found no flakiness except the residual timing risk below.
- Log freshness:
  - The newest modules/rag source mtime is 17:16:53.8 (ModelPort.scala and the suite).
  - The check took 828 s and completed at 17:31:45, so it started at about 17:17:57, after every change.
  - `find modules/rag -newer sbt-check.log` lists nothing.
- Ownership: only modules/rag changed. tests/adversarial is unedited and still uses the two-argument constructor. That constructor now has the test-only scaladoc. It is not @deprecated, because of `-deprecation -Werror`, which I accept.
- Small report inaccuracy: target/rag-repair-03/backup/ModelPort.scala differs from the live file by a two-line scaladoc reflow (fmt ran after the cmp). The code is identical, and the sbt check ran on the final file.

Scope 2 (experiment D step 1e):
- Runner behaviour (scripts/run-experiment.sh 690-736):
  - The clients of a level are started back to back in the background, so they effectively start together.
  - Each client is closed-loop and sequential.
  - `per/level` requests are split across the clients, with the remainder going to the first clients.
  - The runner waits for every client, then sleeps `pauseBetweenLevelsSeconds`. So the 120 s are counted from the level's last response, as claimed.
  - The deadline is run start + maxDurationMinutes (:334). Clients stop starting requests at the deadline. The tail is cut when `now + tail + period > deadline`, which for d-query-scaling means a load longer than 19 min, as claimed.
- Per-minute arithmetic (first attempts): correct.
  - Each level is at most 8 requests. 120 s > 60 s, so no 60 s window spans two levels.
  - The level 1 call times 1.8 + 15.8k s are right: at most 4 in any 60 s.
  - The level-start bursts are 1/2/4/8.
  - Scaling run: at most 5 calls per client in a 60 s window needs 4 consecutive latencies under 15 s, so 8 at 15.8 s and 10 between 12 and 15 s, as stated.
  - Caveat in finding 1.
- Request-target-4 design (conditional, because target 4 is NOT set: course.tfvars has no service_autoscaling_request_target, and variables.tf:515 defaults to 10):
  - The policy tracks FILL(RequestCountPerTarget, 0) (autoscaling.tf:85-129). Idle minutes are therefore 0 even when the ALB publishes no datapoint, and scale-in cannot stall on insufficient data.
  - RequestCountPerTarget is per target group (requests divided by healthy targets), so an uneven per-task split does not matter.
  - At 1 task, 6-8 > 4 in every minute while L <= 20 s, which leads to desired 2 at the max of 2.
  - At 2 tasks: 3-4 per target. Some 6-request minutes fall below an assumed low threshold of 3.6, but never 15 in a row during the load. The policy also refuses a scale-in that would give 6-8 > 4. So no flapping.
  - After the load: 15 minutes of zeros, so desired 1 at about 32-34 min. The 25 min tail ending at 40.8 min leaves margin. The timing table is consistent, given the UNVERIFIED alarm shapes it states.
  - The sweep cannot scale out at 4 or 10: two minutes above 4 need at least 10 requests.
- What the plan would show if the value were set:
  - one in-place update, `aws_appautoscaling_policy.requests["query-api"]` target_tracking_scaling_policy_configuration.target_value 10 -> 4;
  - a change to output `service_autoscaling["query-api"].request_target` (outputs.tf:77), 10 -> 4;
  - 0 to add, 1 to change, 0 to destroy.
  - graph-api is at count 0, so it has no policy and no change.
  - The only other reference is the tftest, which compares against the variable (tftest.hcl:193), so no test literal changes.
- Cost bounds:
  - Runner formula (experiment.sh:136): 4 x 8 x 0.10 = 3.20, and 1 x 120 x 0.10 = 12.00. Both are within their costBoundUsd. The total of 15.20 is within the accepted 6.40 + 12.00 = 18.40 (decision-02).
  - The 0.10 per question covers the worst case of 3 Haiku calls (3 x 0.0125).
  - maxDurationMinutes 30 covers the 21-minute worst case.
- Manifest notes:
  - Lengths are 1889 and 1995, so at most 2000.
  - The R6 statement "Level 8 equals operations.maxConcurrentLlmCalls (8 per task), so no permit wait is expected" is accurate now that the limiter exists. It is the workflow's per-process limiter, and query-api runs one process per task.
  - The d-query-scaling precondition names the correct run-record field (resourceLimits.serviceAutoscaling query-api request_target), and derive reads it (derive.py:1371, 1417).
- N2 fix: correct.
  - The covered seconds are the union of the paired periods clipped to [c0, c1] (derive.py:1017-1043): sorted merge, adjacent spans merged, zero overlaps dropped.
  - The fraction is covered / lifetime. omits is skipped > 0 or covered < lifetime. The fallback gives null fields.
  - The bound note and method text no longer claim a lower bound. `integralIsLowerBound` is gone from derive.py; the README mentions it only as v5 history.
  - Both new tests fail against the v5 rule or without the clipping, by inspection: the leading-period test sees skipped 0, so the v5 flag would be false; the full-coverage test would get 1500 covered against a 1300 s lifetime without clipping.
- Leftovers: no raw/, derived/, __pycache__ or .pyc anywhere under experiments/.

VERDICT: APPROVE (scope 1 and scope 2). Scope 2 is approved as a design that depends on the human approving service_autoscaling_request_target = 4. There is one minor finding, routed to experiment-engineer. It does not block.

FINDINGS:
1. minor | experiments/d-query-load/manifest.json:16 (notes: "at most 8 per minute in every minute, whatever the latency (2 under the quota)"), experiments/README.md:72-73 and :98 ("This holds at any latency"), experiments/d-query-scaling/manifest.json:16 ("any 60 s holds at most 8 calls")
   - Claim: "at most 8 Haiku calls per level" is true only while every request makes exactly 1 Haiku call. That is the case at the observed 11.7 s Haiku latency, not at any latency.
   - Code: StructuredCaller retries a rejected reply or a transient failure whenever the time left is at least the attempt's latency (ModelPort.scala:716-724, 736-737, 765-766). maxWorkflowRetries is 2 (course config:223), so a query can make up to 3 calls. Before synthesis about 1.8 s of the 21 s deadline are gone, so any first attempt that fails in under about 9.6 s is retried at once with no backoff.
   - Failure input: sweep level 8. 8 concurrent queries reach synthesis at about 1.8 s. Three replies are rejected (for example NOT_A_JSON_OBJECT), or fail with a transient 5xx, after 6 s. At 7.8 s, 13.2 s >= 6 s are left, so all three retry at once. That makes 11 Haiku calls within about 8 s, above the quota of 10. The throttled calls then fail in milliseconds and retry again.
   - Impact: the "2 under the quota" margin absorbs at most 2 retries per level. The human's quota decision (decision-04) rests on a latency-independent guarantee that the code does not give. A throttle would be reported (BEDROCK THROTTLED), not hidden, and the cost bound still holds. No data is lost.
   - Fix (text only):
     - State the bound as at most 8 first attempts per level (or per 60 s at L > 15 s), plus up to 2 retries for each attempt rejected or failed in under about 9.6 s.
     - Remove "whatever the latency" and "This holds at any latency". The level-1 figure of 4 per minute needs L >= 15 s, while the at-most-one-minute-above-target conclusion holds at any latency.
     - Optionally, have derive compare the per-minute Bedrock Invocations of the synthesis model with 8.
   - Owner: experiment-engineer.

ASSUMPTIONS:
- WorkflowClock.system and Semaphore timed waits share the monotonic clock in production, as in review 04.
- Application Auto Scaling's managed alarms are 3 of 3 (high) and 15 of 15 with a threshold of about 0.9 x target (low). They are UNVERIFIED, and the design labels them so. The no-flap argument also holds without the low-alarm assumption, because of the documented "won't scale in if removing capacity would bring the metric above target" rule.
- The production remainingMs and deadlinePassed closures are pure arithmetic on the stage timer and do not throw.

RISKS (not findings):
- Limiter hardening: if remainingMs() or deadlinePassed() ever threw a non-interrupt exception, the counted wait would have no outcome. Inside the post-wait check (ModelCallLimiter.scala:159-160), a granted permit would also leak. This cannot happen with today's closures. A try/finally around the check would close it.
- Timing in ModelCallLimitSuite "a retry whose permit would leave less than the last attempt's latency is not invoked": it uses real time. If the setup up to the retry decision took more than about 600 ms (thread start plus the waiting==1 poll), outOfTime would stop the retry first and the reason assertion would fail. Forked test groups are limited to 1 (build.sbt:61), so the risk is low.
- No test drives the sink-throws-during-interrupt path. The code is correct by inspection (suppressed, then rethrown, no permit held).
- d-query-scaling's go condition checks a level-2 p50 of at least 15 s (the quota side) but has no upper bound. Above about 20 s, minutes with 2 waves break the 3-minute high-alarm run, and the run would show no scale-out. That would be reported, not hidden.
- experiments/README.md R6 still reads "Being fixed ... rag-engineer is enforcing it". After this approval and C1' it can say the limiter is implemented. The step 1b "no runtime code enforces it" text is marked as superseded history.
- Target 4 also scales query-api in normal course use, above 4 queries per minute for 3 minutes. The README states this.
- The check.sh evidence predates the experiments/** edits. agent-report-09 notes that G3/G12 need a fresh ./scripts/check.sh before ratification.

MANUAL ACTION REQUIRED:
- The human decides on service_autoscaling_request_target = 4. If approved, infra-engineer sets it in course.tfvars and updates the "target 10" prose. The plan should show exactly the one in-place policy update and the output change described above.
- The human re-runs ./scripts/check.sh before ratification.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes minor finding 1 to experiment-engineer (text fix; no re-review needed beyond a diff check), records the human's request-target decision, then runs the C1' plan and the human ratification.
