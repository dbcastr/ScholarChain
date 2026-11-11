# Phase 12, agent report 13: rag-engineer (repair 11 step 11b: F2, embed-work false drained)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 12 (reopened), repair 11, step 11b. Fix finding F2 from review-report-05: embed-work reported a drained queue (exit 0) even when it could not read the queue counts.

SUMMARY
- Fixed. If embed-work cannot read the queue counts after an empty receive, it no longer reports `queueDrained: true` and never exits 0. The reason, with the error code, is now in `stoppedBy`.
- The new test failed against the old code and passes against the fix.
- `sbt -batch rag/test` and `sbt -batch check` both pass. The total went from 2369 to 2371 (my 2 new tests), with 0 failed and 5 ignored.

EXIT-CODE CHOICE AND WHY
The choice uses `StorageError.retryable`. That flag is storage's only input for deciding whether to retry.
- Retryable errors (THROTTLED, TRANSIENT) that are still failing after the full retry budget give exit 9 (rerun later).
  - The condition is temporary, and rerunning the work is safe: units already done are only deleted, never embedded twice.
  - A rerun reads the counts again, so it can show the queue as drained. That matches exit 9's documented meaning ("nothing failed for good; rerun to continue").
- Every other error (ACCESS_DENIED, NOT_FOUND, INVALID_REQUEST, TIMEOUT, ...) gives exit 5. That code is already documented as "store, queue or model failure after retries", and rerunning cannot fix these errors.
  - I chose exit 5 directly instead of `CliFailure.store`, because that helper would turn INVALID_REQUEST into 4 (input violation). A failed queue-describe call is not an input violation.
  - TIMEOUT counts as non-retryable because storage defines it that way ("the bound is the answer").
- Precedence: the retryable case does not override other failures. If dead letters exceed `--max-dead-letters`, the exit is still 4. Otherwise that failure would be lost, because the next run does not count dead letters that were already moved. A separate test covers this.
- Hygiene: the failure message carries only the error code, never the AWS error text, because an AccessDenied message can contain the account ID and ARNs. The test uses an AccessDenied message that contains an account ARN, and the suite's existing check confirms the account ID never appears in the output.

WHAT IS RECORDED IN THE RUN DETAILS
- `stoppedBy` = `backlog-unavailable:<CODE>` (same pattern as the existing `fatal:<CODE>`)
- `queueDrained` = false
- `backlog` = `"unavailable: <CODE>"` (unchanged)
- `error` = "queue counts unavailable (<CODE>) after an empty receive; the queue is not known to be drained; rerun to confirm" for exit 9, or "embedding worker: queue counts unavailable (<CODE>) after an empty receive" for exit 5.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/cli/EmbeddingCommands.scala: the backlog check after an empty receive (the fix), the WorkCommand doc comment, and the exit-9 message.
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/cli/EmbeddingCli.scala: the `EmbeddingExitCodes.WorkRemaining` doc comment, and the `descriptions` entries for 0 and 9. That table is what `--help` prints as the exit-code table. modules/rag has no README.
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/cli/EmbeddingCliSuite.scala:
  - Test fake: `Rt` now gives the CLI a pass-through queue. After `failBacklog(Some(err))`, every `attributes` call on the work queue fails, but only once a receive has come back empty. The redrive check at the start of each slice still passes. It also counts the failed calls.
  - New test "unreadable queue counts after an empty receive are never drained (exit 9 or 5)":
    - THROTTLED: exit 9, `stoppedBy` = `backlog-unavailable:THROTTLED`, `queueDrained` false, backlog and error text as above, `maxAttempts` (3) attempts, all units written.
    - ACCESS_DENIED: exit 5, `stoppedBy` = `backlog-unavailable:ACCESS_DENIED`, a single attempt, no account ID printed.
    - Then, with readable counts: exit 0, `queue-drained`.
  - New test "dead letters over --max-dead-letters still exit 4 when the queue counts are throttled" (uses TRANSIENT).
  - Note: these files are untracked in this phase, so `git diff` does not show these changes.

COMMANDS RUN:
- `pgrep -fa sbt-launch`; `ps -eo pid,etime,cmd | grep -i "[s]bt"`: no sbt was running (only my own shell matched).
- `sbt -batch "rag/testOnly scholarchain.rag.cli.EmbeddingCliSuite"` with the new test and the old main code. This is the proof that the test catches the bug.
- `sbt -batch rag/test` (run twice; the second run's output was captured).
- `sbt -batch check`

TEST RESULTS:
- Before the fix (EmbeddingCliSuite only):
  - "==> X ... unreadable queue counts after an empty receive are never drained (exit 9 or 5) ... EmbeddingCliSuite.scala:590 assertEquals(throttled.code, EmbeddingExitCodes.WorkRemaining ...) Obtained 0, expected 9"
  - Summary at that point: `"status":"OK","exitCode":0,... "stoppedBy":"queue-drained","queueDrained":true,"backlog":"unavailable: THROTTLED"`
  - "[error] Failed: Total 17, Failed 1, Errors 0, Passed 16"
- After the fix, `sbt -batch rag/test`:
  - "[info] Passed: Total 292, Failed 0, Errors 0, Passed 292, Ignored 3" (was 290 with 3 ignored; +2)
  - EmbeddingCliSuite: "finished: 0 failed, 0 ignored, 18 total"
- `sbt -batch check` (exit 0), exact lines:
  - [info] Passed: Total 381, Failed 0, Errors 0, Passed 381
  - [info] Passed: Total 381, Failed 0, Errors 0, Passed 381
  - [info] Passed: Total 140, Failed 0, Errors 0, Passed 140
  - [info] Passed: Total 422, Failed 0, Errors 0, Passed 422, Ignored 2
  - [info] Passed: Total 292, Failed 0, Errors 0, Passed 292, Ignored 3
  - [info] Passed: Total 196, Failed 0, Errors 0, Passed 196
  - [info] Passed: Total 116, Failed 0, Errors 0, Passed 116
  - [info] Passed: Total 15, Failed 0, Errors 0, Passed 15
  - [info] Passed: Total 137, Failed 0, Errors 0, Passed 137
  - [info] Passed: Total 286, Failed 0, Errors 0, Passed 286
  - [success] Total time: 811 s (0:13:31.0), completed Nov 10, 2026, 11:03:40 PM
  - [info] Passed: Total 5, Failed 0, Errors 0, Passed 5
  - [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  - Sum: 2371 passed, 0 failed, 5 ignored (baseline 2369 + 2 new).

VALIDATION RESULTS:
- The scalafmt check inside `sbt check` passed.
- Only files under modules/rag/** were touched.
- No prompt files changed.

PROMPT AND MODEL VERSIONS: unchanged.
- No prompt changed.
- The embedding model version label is unchanged (`amazon.titan-embed-text-v2:0/titan-text-v2-codec-v1/dim-256/norm/float`).

GROUNDEDNESS AND RETRIEVAL RESULTS: not affected. This change touches only the embedding worker's exit code and audit details; the retrieval, synthesis and verification paths are untouched. The rag suite, which includes the retrieval, groundedness and injection tests, passes in full.

ASSUMPTIONS:
- The Step Functions rerun loop for exit 9 is bounded on the infra side, so a long throttling episode cannot loop forever. I did not check this; it is outside my scope.
- Storage's `retryable` flag is the right test for "transient".

RISKS:
- If GetQueueAttributes stays throttled for every run, the pipeline keeps taking the exit-9 path until the infra rerun bound is reached. That is correct (unknown is not success), but a run can now end at the rerun limit instead of falsely succeeding.
- If both a non-retryable counts failure (exit 5) and dead letters over the limit happen, the exit is 5, not 4. Both are failures, and the dead-letter counts are still in the details.

INTERFACE CHANGE FOR infra-engineer (no infra action needed, for information):
- Exit codes and their meanings are unchanged in kind: 0 still means drained, and any non-zero exit still means LoadStageFailed except 9.
- Exit 9 can now also come back when the queue counts could not be read because of throttling or a transient error. Exit 5 can now also come back when reading them failed for a non-retryable reason, for example missing `sqs:GetQueueAttributes` IAM permission (ACCESS_DENIED).
- The summary's `details.stoppedBy` has a new value, `backlog-unavailable:<CODE>`. Nothing under infra or scripts reads `stoppedBy` (I checked with grep).

MANUAL ACTION REQUIRED: none. The human commits the phase.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: retrieval and groundedness evaluation, code review (code-reviewer re-check of F2)
```
