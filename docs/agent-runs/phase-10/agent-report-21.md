# Phase 10 agent report 21: service-engineer (repair-14, F1 doc correction, second pass)

Archived verbatim by the orchestrator.

Orchestrator note, correcting the note in agent-report-20.md:
- The sbt server pid 2593898 started at 15:54:04. That is the same second QueryService.scala was last edited in repair-13 (review-report-07 observed 15:54:04).
- It was therefore most likely started by the PostToolUse format hook, not by the agent's `sbt check`. agent-report-20's claim that the server was "already running before I started" its `sbt check` is consistent with this.
- "sbt 2.0.11" is the version of the system launcher jar (`~/.cache/sbt/boot/sbt-launch/2.0.11`). The build itself runs sbt 1.12.15, as `project/build.properties` pins.
- My earlier note in agent-report-20 said the report was "appears to be inaccurate". That was wrong, and I withdraw it.
- During this run, the idle server and the agent's separate `-batch` JVM were both alive at once. Only one build was executing, as disclosed below.

```text
STATUS: COMPLETE
OWNER: service-engineer
WORK ORDER: Phase 10, repair-14. A doc-only fix for review-report-07 F1. It also covers the TTL nit and the recovery-path observation. Two scaladoc comments changed. No code or test changes.

Summary: both comments now describe outcomes by which writes were applied. `sbt check` passed with EXIT=0. One change from the work order's suggested wording: I did not say a RUNNING_ELSEWHERE last delivery is settled. The code skips settling for that reason (QueryWorker.scala:394-395, and the scaladoc at 755). The doc names only outcomes I traced through the code (see the checks below).

FILES CREATED: none

FILES MODIFIED (scaladoc only):
- /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/app/QueryService.scala: the `failUnqueued` scaladoc, now lines 325-347 (it was 325-340). The method body is unchanged and now sits at 348-358.
- /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/worker/QueryWorker.scala: the exception note at the end of the class-level carrier-invariant paragraph, now lines 214-218 (it was 214-217). The rest of the invariant text is byte-identical.

1. QueryService.scala, `failUnqueued` doc

BEFORE:
  /**
   * An unkeyed ASYNC job whose message could not be enqueued: QUEUED -> RUNNING -> FAILED
   * (`ENQUEUE_FAILED`), each a conditional ledger transition, best effort within the request
   * budget. A lost race on the first write means a worker received a message after all (an enqueue
   * whose response was lost) and owns the job, so nothing more is done. If a ledger write fails:
   *   - the first write fails: the job stays QUEUED;
   *   - the first write lands and the second fails: the job stays RUNNING, with no message of its
   *     own if the enqueue really failed (the one exception to the worker's carrier invariant, see
   *     `QueryWorker`).
   * When the enqueue really failed, the job stays so until its ledger TTL expires (`jobTtlSeconds`
   * after its last transition). When the enqueue in fact landed (only its response was lost), a
   * worker later receives its message: a QUEUED job is claimed and run as usual, and a stale
   * RUNNING attempt (older than the worker's `maxTimeoutMs`) is taken over and run again, or failed
   * `ATTEMPTS_EXHAUSTED` when its attempts are used up. That is bounded wasted work. In every case
   * the job ID was never returned, so no client can observe the job.
   */

AFTER (as stored, after the PostToolUse scalafmt hook rewrapped one line):
  /**
   * An unkeyed ASYNC job whose message could not be enqueued: QUEUED -> RUNNING -> FAILED
   * (`ENQUEUE_FAILED`), each a conditional ledger transition, best effort within the request
   * budget. A lost race on the first write means a worker received a message after all (an enqueue
   * whose response was lost) and owns the job, so nothing more is done. A call can return Left
   * although its write was applied (a bulkhead timeout or interrupt, or a non-retryable error after
   * the write landed), and any Left ends this cleanup, so what is left depends on which writes were
   * applied, not on what each call returned:
   *   - the first write not applied: the job stays QUEUED;
   *   - the first write applied (even when its result was lost) and the job not then failed: it
   *     stays RUNNING, with no message of its own if the enqueue really failed (the one exception
   *     to the worker's carrier invariant, see `QueryWorker`).
   * When the enqueue really failed, the job stays so until its ledger TTL expires (`jobTtlSeconds`
   * after the `updatedAt` of its last applied ledger write: its create, or its QUEUED -> RUNNING
   * write). When the enqueue in fact landed (only its response was lost), a worker later receives
   * its message and recovers the job through its usual paths, which run it again or fail it. For
   * example: a QUEUED job is claimed and run as usual; a RUNNING one is taken over once stale
   * (older than the worker's `maxTimeoutMs`) and run again, or failed `ATTEMPTS_EXHAUSTED` when its
   * attempts are used up; a RUNNING one whose deliveries all arrive before it is stale (each left
   * unacknowledged, `RUNNING_ELSEWHERE`) is redriven to the dead-letter queue, whose drain fails it
   * `DELIVERY_EXHAUSTED` once it is stale. That is bounded wasted work. In every case the job ID
   * was never returned, so no client can observe the job.
   */

2. QueryWorker.scala, the exception note (only these lines changed)

BEFORE:
 * running job without a message to recover it. This invariant covers the worker's claims. The one
 * exception is the Query API's unkeyed `failUnqueued` cleanup (`QueryService`): when its enqueue
 * failed and its RUNNING -> FAILED write fails, the job stays RUNNING with no message, but its ID
 * was never returned to a client, and it expires by its ledger TTL.

AFTER:
 * running job without a message to recover it. This invariant covers the worker's claims. The one
 * exception is the Query API's unkeyed `failUnqueued` cleanup (`QueryService`): when its enqueue
 * failed and its QUEUED -> RUNNING write was applied but its RUNNING -> FAILED write was not, the
 * job stays RUNNING with no message, but its ID was never returned to a client, and it expires by
 * its ledger TTL.

Wording note: I wrote "its RUNNING -> FAILED write was not [applied]" rather than "no FAILED write followed". It covers both cases: the FAILED write never attempted, and attempted but not applied. That matches item 1's "applied" basis.

Claims checked against the code (line numbers are after the edit):

QueryService doc:
- The cleanup is a for-comprehension of two `storeCall` transitions on the request budget: QueryService.scala:349-357. `storeCall` goes through `req.budget.limit` and `store.call(limit)`: 269-272.
- "A call can return Left although its write was applied (a bulkhead timeout or interrupt...)": when the timeout passes, Bulkhead.run cancels the future and returns `TimedOut`, while the task may already have written (Resilience.scala:169-174). An interrupt does the same (177-181).
- "...or a non-retryable error after the write landed": QueryJobs.scala:143-154. Only a ConditionFailed is read back by `writerToken` (145-152). Any other Left is passed straight through (154).
- "any Left ends this cleanup": for-comprehension short-circuit at QueryService.scala:350-357. A Left from `running` means the FAILED transition is never attempted.
- Lost-race sentence (kept): unkeyed job IDs are fresh (`newJobIds`; review-07 cited 584, now about 591). `failUnqueued` is called only when `record.isEmpty` (315).
- "the first write not applied: the job stays QUEUED": the job was created QUEUED (291, 295) and nothing else is written.
- "the first write applied ... and the job not then failed: it stays RUNNING": the applied write stores `queued.start(...)` (352).
- "no message of its own if the enqueue really failed": `failUnqueued` runs only on the enqueue Left branch (314-316).
- TTL: `expiresAt = epochSeconds(record.updatedAt) + jobTtlSeconds` is set in `item` (QueryJobs.scala:73, 83). `item` is used by both `create` (98) and `transition` (136), and documented at 49-51. `get` treats an expired item as absent (111). So the TTL counts from the `updatedAt` of the last applied write: the create if the job stayed QUEUED, otherwise the QUEUED -> RUNNING write.
- "a QUEUED job is claimed and run as usual": QueryWorker.scala:629-636. `carry` is a no-op for an attempt-1 message (610). `start` is at 833-835.
- "taken over once stale (older than `maxTimeoutMs`)": `stale` means age >= maxTimeoutMs (589-590), and handle routes a stale RUNNING job to `storedFirst` then `takeOver` (640-641).
- "run again": takeOver requeues, enqueues a carrier, then starts (651-657).
- "or failed `ATTEMPTS_EXHAUSTED`": `attempt >= maxAttempts` leads to `fail(r, job, JobError.Abandoned)` (649). Abandoned has code "ATTEMPTS_EXHAUSTED" (1000-1002).
- "deliveries all arrive before it is stale (each left unacknowledged, `RUNNING_ELSEWHERE`)": same attempt, so not superseded and not stale: `Unacked(RunningElsewhere)` (638-640, 940).
- Such a last delivery is NOT settled: the guard `reason != QueryWorker.RunningElsewhere` (394-395) and the `lastDelivery` scaladoc (755) both say so. SQS therefore redrives it.
- "whose drain fails it `DELIVERY_EXHAUSTED` once it is stale": the drain runs each poll loop (494). `deadLetter` sends a RUNNING, non-superseded job to `settle(job, JobError.DeliveryExhausted, own = _ => false, m)` (821-822).
- Inside `settle`: a RUNNING job that is not stale is `Busy(RUNNING_ELSEWHERE)` and keeps its dead letter (728-729). Once stale, `carry` is a no-op (job not QUEUED, 610). With no stored answer, `terminalNow` writes FAILED with `error` (737), and DeliveryExhausted has code "DELIVERY_EXHAUSTED" (992-994).
- "which run it again or fail it": the takeover runs it again; the ATTEMPTS_EXHAUSTED and drain paths fail it. The text is introduced as "For example" and is not meant to be exhaustive.
- Why I did not name TIMEOUT: TIMEOUT comes only from `lastDelivery` with reason `JOB_TIME_LIMIT` (769). For a job that `failUnqueued` left RUNNING, that happens only after a takeover's own rerun overruns on its last delivery, which "run it again" already covers. A RUNNING_ELSEWHERE last delivery never reaches the settle (394-395). Naming "last-delivery settle ... TIMEOUT" as a direct recovery of that job would have been inaccurate, so I left it out.
- "the job ID was never returned": the enqueue Left returns `e` (314-317), so the yield that returns `QueryOutcome.Queued` (319-322) is never reached.

QueryWorker note:
- The condition matches item 1 and the code at QueryService.scala:349-357, as checked above.
- "expires by its ledger TTL": QueryJobs.scala:83 and 111.

COMMANDS RUN:
- Read on review-report-07.md, repair-14.md, agent-report-20.md, QueryService.scala (280-379), QueryWorker.scala (190-268, 365-474, 485-500, 580-839), storage QueryJobs.scala (1-159, read only), and Resilience.scala (150-184, read only). Plus read-only `grep` and `sed` on QueryWorker.scala and QueryService.scala.
- `cat .scalafmt.conf`
- Pre-run process check: `pgrep -af java` and `ps -o pid,lstart,etime,cmd`. Observed before my run:
  - pid 2593898, STARTED "Fri Nov  6 15:54:04 2026", ELAPSED 15:43. Command: `java -Dfile.encoding=UTF-8 -Dsbt.io.virtual=true -Dsbt.script=/usr/bin/sbt -Xms1024m -Xmx1024m -Xss4M -XX:ReservedCodeCacheSize=128m -Dscala.ext.dirs=/home/daniel/.sbt/1.0/java9-rt-ext-ubuntu_17_0_20_1 -jar /home/daniel/.cache/sbt/boot/sbt-launch/2.0.11/sbt-launch-2.0.11.jar --detach-stdio`
  - Its cwd is /home/daniel/Projects/ScholarChain. project/target/active.json points to a server socket under ~/.sbt/1.0/server/03f888fa7398c7a0d9a4/sock.
  - `pgrep -af java` also matched my own bash command line, which contained the word "java"; that was not an sbt process.
  - Note: 2.0.11 is the launcher jar. The build itself reports "welcome to sbt 1.12.15".
- `sbt -batch check > /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/sbt-check-r14.log 2>&1` ran once from the repo root, in the background, from 16:10:42 to 16:20:27.
- Disclosure: `-batch` did NOT connect to the existing server. It started its own JVM (pid 2636938, started 16:10:42, `... sbt-launch-2.0.11.jar check`). So for the length of my run, the idle pre-existing server 2593898 and my batch JVM ran at the same time. Only one build (mine) was executing; I saw no sign that 2593898 was doing work, but I did not check. I did not kill 2593898, and it is still running.
- `awk` line-width check: no doc line is over 100. Three pre-existing code lines in QueryWorker.scala are over 100 (now 81, 374, 426); I did not touch them.
- No hook blocked any command in this run.

TEST RESULTS (sbt check, EXIT=0, appended to the log by my wrapper):
- Every "Passed: Total" line, in log order: 363, 363, 130, 381 (Ignored 2), 194, 260 (Ignored 3), 101, 119, 135, 3. All show Failed 0, Errors 0.
- The totals match agent-report-20; this pass made no test changes.
- Tail exactly as observed (ANSI color codes removed):
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 539 s (0:08:59.0), completed Nov 6, 2026, 4:20:25 PM
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite started
scholarchain.contracts.core.RejectRecordUnicodeContractSuite: finished 0.119s
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite finished: 0 failed, 0 ignored, 3 total 0.126s
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 1 s, completed Nov 6, 2026, 4:20:26 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 6, 2026, 4:20:26 PM
EXIT=0

VALIDATION RESULTS:
- checkBuildPolicy line, exactly as observed:
[info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
- The scalafmt check covered the two changed sources and passed. There are no `[error]` lines in the log.
- The marker files were written only by sbt's markTestAttempt and markTestRun tasks. I did not touch them.

ROUTE TABLE AND STATUS MAPPING: unchanged (doc-only repair). The timeout policy and auth method are also unchanged.

ASSUMPTIONS:
- A retryable lost response on a transition comes back as success through the writerToken read-back (QueryJobs.scala:145-152). So the "applied but Left" cases are limited to the bulkhead timeout or interrupt and non-retryable errors, as the doc says.
- The services tree is untracked in git, so there is no diff. The BEFORE and AFTER texts above are the record of the change.

RISKS:
- Doc accuracy only. The residual behaviour the human accepted in repair-13 is unchanged.
- The pre-existing sbt server pid 2593898 is still running. My run used a separate JVM alongside it, as disclosed above.

MANUAL ACTION REQUIRED: none. The human may want to stop the idle sbt server pid 2593898 before the next sbt run.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: a short code-reviewer re-review of these two doc comments, then the human architect ratifies Phase 10.
```
