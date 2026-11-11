# Phase 12, agent report 17: storage-engineer (repair 12: the N1 storage text, neptune-load exit 7)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 12 (reopened), repair 12, the storage part of N1. Reword the neptune-load exit-7 (NeptuneLoadTimeout) message so it is accurate both for a CLI rerun and in the cloud pipeline, check the other failure texts that can appear after the lock is taken, and pin the new wording in a test.

The exit-7 message is reworded and pinned by a test. No other text needed changing. Both gates passed, with the same counts as the baseline.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/cli/LoaderCommands.scala (in `NeptuneLoadCommand.poll`, lines 206-212, only the exit-7 message). The new text is:
  `"Neptune loads <ids> not terminal after <n> ms (--max-wait-seconds <s>); only a rerun with the same --graph-run-id resumes polling. The cluster's graph lock is held by this run, so a different graph run gets CONFLICT (exit 8) until a human-approved reset"`
  It adds no endpoint, secret or other new value.
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/cli/LoaderCliSuite.scala (test "neptune-load: LOAD_FAILED exits 6; a timeout exits 7 and a rerun resumes polling"). It gains three assertions on `t.summary("error")`:
  - it contains "only a rerun with the same --graph-run-id resumes polling";
  - it contains "a different graph run gets CONFLICT (exit 8)";
  - it does not contain the old "a rerun polls them again".
  No test asserted the old text before.
- Both files sit under `modules/storage/src/{main,test}/scala/scholarchain/storage/cli/`, which git still shows as untracked, so `git diff` does not show these edits. No file outside modules/storage/** was touched.

Review of the other texts (item 2):
- Exit 6, LOAD_FAILED: `"Neptune load $id: $d"`. It says nothing about recovery, so it is unchanged.
- Exit 5, status-read failure: `CliFailure.store(s"Neptune loader status of $id", e)`. It says nothing about recovery, so it is unchanged.
- The `--help` exit-code descriptions in `LoaderCli.scala` (`ExitCodes.descriptions`): 6 is "Neptune bulk load failed" and 7 is "Neptune bulk load not terminal within --max-wait-seconds". The Scaladoc of ExitCodes.NeptuneLoadFailed and NeptuneLoadTimeout says nothing about recovery either. All unchanged.
- "exit 8" in the new message is correct. `lockCluster` returns `StorageError.Conflict` when another graph run holds the lock (NeptuneBulkLoad.scala:250-256), and `CliFailure.store` maps Conflict to `ExitCodes.OperatorAction` (8). `poll` runs only after `execute` has taken the lock, so "held by this run" is correct whenever exit 7 can occur.

COMMANDS RUN:
- `pgrep -fa sbt-launch` and `ps -eo pid,args | grep ...`: no sbt process before starting. The only matches were my own shell.
- `sbt -batch storage/test`
- `sbt -batch check` (exit code 0)

TEST RESULTS:
- `sbt -batch storage/test`:
  `[info] Passed: Total 425, Failed 0, Errors 0, Passed 425, Ignored 2`
  `[success] Total time: 34 s, completed Nov 11, 2026, 12:05:23 AM`
  LoaderCliSuite: 0 failed, 0 ignored, 21 total.
- `sbt -batch check`:
  [info] Passed: Total 381, Failed 0, Errors 0, Passed 381
  [info] Passed: Total 381, Failed 0, Errors 0, Passed 381
  [info] Passed: Total 140, Failed 0, Errors 0, Passed 140
  [info] Passed: Total 425, Failed 0, Errors 0, Passed 425, Ignored 2
  [info] Passed: Total 292, Failed 0, Errors 0, Passed 292, Ignored 3
  [info] Passed: Total 196, Failed 0, Errors 0, Passed 196
  [info] Passed: Total 116, Failed 0, Errors 0, Passed 116
  [info] Passed: Total 137, Failed 0, Errors 0, Passed 137
  [info] Passed: Total 15, Failed 0, Errors 0, Passed 15
  [info] Passed: Total 286, Failed 0, Errors 0, Passed 286
  [success] Total time: 672 s (0:11:12.0), completed Nov 11, 2026, 12:17:14 AM
  [info] Passed: Total 5, Failed 0, Errors 0, Passed 5
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] Total time: 0 s, completed Nov 11, 2026, 12:17:15 AM
- The sum is 2374 passed, 0 failed, 5 ignored, which equals the baseline. storage is 425 with 2 ignored. The count did not change because I added assertions to an existing test, not a new test.
- `.claude/.last-test-run` mtime: 2026-11-11 00:17:15.

VALIDATION RESULTS: the format check, compile, all tests and the AWS-free contract tests passed as part of `sbt check`, and markTestRun ran.

IDEMPOTENCY AND BOUNDS EVIDENCE: no behaviour change; only the message text changed. The existing assertions in the same test still pass:
- polling stops within `--max-wait-seconds` (sleeps exactly 5000 and 5000 ms; the clock never moves past 12 s);
- a rerun with the same `--graph-run-id` resumes as ALREADY_SUBMITTED;
- it submits no new job (2 submissions in total).

ASSUMPTIONS:
- I took "human-approved reset" to mean the same destructive reset described in infra-engineer's README and script-header warning. The message names no procedure or resource.

RISKS:
- The Scaladoc of `NeptuneLoadCommand` (LoaderCommands.scala:115-116) still says "A rerun finds its files and claims present and polls the recorded jobs again, so retrying after a timeout is safe." It is source documentation, not a failure or help text, so I left it alone because the work order says to change nothing else. It is true for a rerun of the CLI with the same arguments, but it has the same ambiguity about pipeline runs. If you want it to say "a rerun with the same --graph-run-id", it is a one-line repair for storage-engineer.

MANUAL ACTION REQUIRED: none
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: contract tests and bounded load test, code review
```
