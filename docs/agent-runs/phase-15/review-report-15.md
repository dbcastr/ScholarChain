# Phase 15 review report 15: code-reviewer, re-review of the review-report-14 repairs (work order 22 follow-up)

Archived by the orchestrator on 2026-11-24, condensed from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: re-review of infra-engineer's repair of review-report-14 findings 1-6 (agent-report-51). Uncommitted diff under infra/** and scripts/** against HEAD 29d9340.

COMMANDS RUN:
- `git diff | sha256sum` = 083f947d2e202c0be2b671e0b271652d131b80e57dd65457e813613886c2d919 (matches; 15 files, +1062/−112, all infra-engineer territory, no .tf change since review 14);
- per-file diffs;
- shellcheck on the stage script, stubs/aws and lib/emr-node.sh: clean;
- `bash -n`: OK;
- check.log and summary.json read with the Read tool.
- One command was refused by the guard (a shell variable in a log path). It was not retried.

TEST RESULTS: not run (read-only). From check.log, run 20261124T032041Z (java 17.0.21.1, bash 5.3.9):
- jvm 151/0, with every J10, J11 and MJ13-MJ21 check ok;
- script 121/0, including G1 and G2;
- 12/12 gates.
- The reviewer cannot prove the logged tree is byte-identical, but the log postdates the changes and its contents match.

VERDICT: APPROVE. No new findings.

VERIFIED:
- **F1:** the RECORD_FINAL/RECORD_PUBLISHED split. on_signal keeps a published record, re-publishes an interrupted final file unchanged (an idempotent S3 PUT), and otherwise writes FAILED/signal. on_exit ignores TERM and INT. Covered by a J10 slow-publish case and MJ18.
- **F2:** run_aux and run_aux_to cover the copies, `hadoop fs -test`/`-cat`, the YARN listings and the waits between polls, the marker I/O and the record publishes. The remaining foreground work (preflight probes, at most 120 s) is documented. Covered by the J10 copy case, G1, G2 and MJ19.
- **F3:** awk sum; J10 requires a non-zero jobTreeRss; MJ20.
- **F4:** stage validation before the traps; exit 2 with no object written; MJ21.
- **F5:** README:112-130 corrected.
- **F6:**
  - Spark and Hadoop signal cases, and a process-group (setsid) case;
  - J11 on a real JVM: the options exit 0, and heap exhaustion exits 3.
  - Out-of-memory wording names the kind, sanitised and escaped; Metaspace is tested.
- **No regressions:**
  - one final record per path; die 5 on a failed publish unchanged; success paths unchanged; RUNNING written only before final records; record path, schema v2 and attempt unchanged; earlier cases pass with their old exit codes;
  - errexit/pipefail contexts, run_aux exit status and stdout, and quoting are all correct;
  - stop_job's `pgrep -P $$` plus job_tree kills only intended processes, with no long-lived helper;
  - AUX_PID and JOB_PID are separate.
- **New risks considered and judged acceptable:** polling cost (negligible), PID reuse (unrealistic), SIG_IGN inheritance (timeout resets TERM).

ASSUMPTIONS:
- bash 5.2 on AL2023 still returns a reaped background job's status through `wait PID` (the author used 5.3).
- GNU timeout and procps-ng pgrep behave as assumed.

RISKS:
- An interrupted SUCCEEDED publish is re-published while the step exits 143. The bucket then shows SUCCEEDED inside a FAILED execution. This fails closed for the state machine, but run manifests and experiment derivations could show it. Untested.
- J11 prints SKIP, and check.sh still passes, on a machine without java or javac.
- The incident risks are unchanged:
  - the 6 GiB margin on m5.xlarge rests on one snapshot;
  - preflight calibration is pending;
  - SIGKILL during the trap's 30 s publish leaves only the RUNNING record;
  - the signal bound is 120 s during a preflight probe.
- 50K is blocked on m5.xlarge until the human decides option (b).

NEXT GATE: the human commit, then a new P, release artifacts, scripts/plan.sh, plan and cost approval, deploy, and a new pipeline approval with a new run_id.
