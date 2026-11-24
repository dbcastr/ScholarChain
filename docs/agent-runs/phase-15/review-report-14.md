# Phase 15 review report 14: code-reviewer, work order 22 change set (ER heap sizing and stage-script hardening)

Archived by the orchestrator on 2026-11-24, condensed from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: read-only adversarial review of the uncommitted infra/** and scripts/** changes against HEAD 29d9340. The author's report claims were withheld from the reviewer.

COMMANDS RUN:
- `git diff | sha256sum` = 90a9d0ae… (matches; 14 files, +659/−92);
- per-file diffs and reads;
- shellcheck: clean, apart from SC1091 info lines in the tests;
- `bash -n`, and `terraform fmt -check`;
- the gated scripts were read with the Read tool only.

TEST RESULTS: not run (read-only). Cited from target/check/20261124T021739Z-29d93402bb5f/check.log:
- jvm 130/0, script 113/0, classpath 70/0, course-inputs 26/0 (tftest 18 passed);
- 12/12 gates.
- The reviewer could not prove the logged tree is byte-identical to the reviewed diff (summary.json treeDirty true).

VERDICT: APPROVE (no critical or major findings; 6 minor)

FINDINGS (all minor, owner infra-engineer):
1. **scholarchain-stage.sh:611-629, 404-409. A signal during a final record publish overwrites that record with FAILED/signal.**
   - The overwritten record can be stage_fail, unrecorded-exit or even SUCCEEDED. Diagnostics are lost, but the outcome still fails closed.
   - Fix: a "final published" flag that on_signal respects; `trap '' TERM INT` at the start of on_exit; a J10 case with a slow stub aws.
2. **scholarchain-stage.sh:1391-1664 (various). Only PipelineDriver, ResolveCli and spark-submit react to a signal at once.**
   - Other long foreground commands defer the trap: the ER input copy (up to 1800 s), the publish copies, Hadoop YARN polling, `hadoop fs -cat`.
   - Before this change bash died immediately. A cost and latency regression, bounded by emr_stage_timeout.
   - The header claims signals are handled "at once".
   - Fix: run_job for those commands, or document the bound.
3. **scholarchain-stage.sh:555-557. jobTreeRss undercounts.**
   - IFS is `$'\n\t'`, so padded `ps -o rss=` values with leading blanks fail `^[0-9]+$` and are dropped.
   - The J10 regex accepts 0.
   - Fix: strip blanks or sum with awk, and assert > 0.
4. **scholarchain-stage.sh:631-634, 1665-1667. An unknown stage name now reaches the EXIT trap.**
   - The trap publishes a FAILED record at a key derived from the unvalidated stage string, which also goes unescaped into the JSON.
   - Fix: validate hadoop|entity-resolution|spark (die 2) before installing the traps.
5. **infra/terraform/README.md:112, 120. Docs drift.** The README still says the 10k/50k deployments differ in exactly three values; 50k now also needs the primary type, the timeout and EBS.
6. **test-emr-stage-jvm.sh J10, emr-node.sh:144. Test gaps.**
   - The signal path is tested only for ER, only by bash PID, never with a process-group SIGTERM.
   - The hadoop and spark trap_record branches are untested.
   - The stub java skips every -X word.
   - Fix: hadoop and spark signal cases; a process-group variant; a real `java -XX:+ExitOnOutOfMemoryError -Xlog:gc:stdout:time,uptime -version` check.

VERIFIED:
- **Main signal path:** wait is interrupted, the job tree is killed, exactly one FAILED record is written, and on_exit adds nothing (J10, MJ13, MJ16).
- **errexit/pipefail are safe** around run_job.
- **Existing records and exit codes are unchanged.** New: die 3 in the Hadoop stage now leaves FAILED/unrecorded-exit.
- **Out-of-memory exit** handling is consistent with HotSpot.
- **Record compatibility:** the RUNNING status cannot overwrite a final record or be taken for success. Checked against:
  - CheckStageRecords (workflow.tf:741-757), which requires SUCCEEDED;
  - the run script's reader (:586-607), which reads only stage, runId and runDirectory;
  - no Scala reader exists.
- **Terraform arithmetic:**
  - m5.xlarge 10034 MiB → 10 GiB → 6 GiB maximum heap;
  - derived values recompute to 13, 20 and 32 GiB, labelled DERIVED;
  - the guard refuses 7, 10 and 13 on m5.xlarge, 45 on r5.2xlarge, and an unrecorded type; it accepts the course defaults.
- **Expected plan:** only the state-machine definition changes (10g → 6g). course.tfvars is comment-only.
- **Security:** memory samples and GC lines carry numbers only. No IAM, network or secret change.

RISKS:
- 6 GiB is tight on m5.xlarge (about 7 GiB against 8.2 GiB available; the headroom comes from one snapshot).
- The trap publish can be lost under SIGKILL or a starved node; the RUNNING record is the fallback.
- A tiny orphan window exists between `"$@" &` and `JOB_PID=$!`.
- A non-heap OutOfMemoryError is reported as "ran out of heap".
- 50K needs a separate decision on the primary node size.

NEXT GATE: the human decides whether to fix findings 1-6 before the commit (none blocks ratification); then the commit, a new P, artifacts, plan, approval, deploy and a new pipeline approval.
