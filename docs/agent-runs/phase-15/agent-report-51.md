# Phase 15 agent report 51: infra-engineer, review-report-14 findings 1-6 (decision-10)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Orchestrator verification (read-only):
  - `git diff | sha256sum` = 083f947d2e202c0be2b671e0b271652d131b80e57dd65457e813613886c2d919, equal to the agent's value; 15 files, +1062/−112;
  - target/check/20261124T032041Z-29d93402bb5f/check.log: "[check] RESULT PASS all 12 gates passed".

STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: follow-up to work order 22: fix review-report-14 findings 1-6 (the human chose "fix now", decision-10).

## Per-finding changes (infra/emr/steps/scholarchain-stage.sh unless noted)
1. **Final records are kept.**
   - `RECORD_PUBLISHED` is set only after a successful final publish, and `RECORD_FINAL` once the final file is written.
   - `on_signal` keeps a published record, and re-publishes an interrupted final file unchanged. It writes FAILED/signal only when no final record exists.
   - `on_exit` starts with `trap '' TERM INT`.
   - Test: a slow stub upload signalled during stage_fail keeps `resolve-failed` (mutation MJ18).
2. **Signals are handled within about 1 s during long commands.** A new `run_aux` helper (0.2 s polling) runs:
   - the ER input copy, the publish copies and `hadoop fs -test`;
   - `hadoop fs -cat`, the YARN listings and the waits between polls;
   - the marker read and write, and every record publish.

   Preflight probes stay in the foreground, bounded by their own timeouts (at most 120 s). This is documented in the header and in infra/terraform/README.md, and the "at once" claims are removed. Tests: TERM during the ER input copy (MJ19), and TERM during the Hadoop YARN listing (G2).
3. **jobTreeRss** is summed with awk. J10 requires it to be above 0 (MJ20).
4. **Stage name validated** (hadoop|entity-resolution|spark) with die 2 before the traps are set. Test: an unknown stage exits 2 and the bucket holds 0 objects (MJ21).
5. **infra/terraform/README.md:** the "exactly three values" and "everything else is the same" wording is replaced. 50k also needs emr_primary_instance_type, emr_stage_timeout_minutes and emr_ebs_size_gb under option (b).
6. **Tests added:**
   - Hadoop TERM (G1) and Spark TERM, each checking the FAILED record fields;
   - a process-group TERM (setsid, `kill -TERM -<pgid>`);
   - real-JVM section J11 on OpenJDK 17: `-XX:+ExitOnOutOfMemoryError -Xlog:gc:stdout:time,uptime -version` exits 0, and a 32 MiB heap fill exits 3 with the HotSpot message. A missing java or javac gives SKIP.
- **Optional risks, also fixed:**
  - orphan window: `stop_job` kills every descendant of `$$`;
  - out-of-memory wording: "ran out of memory (OutOfMemoryError: <kind>)", with a Metaspace test.

Files changed in this round: the stage script, infra/terraform/README.md, scripts/README.md, scripts/tests/stubs/aws, scripts/tests/lib/emr-node.sh, test-emr-stage-jvm.sh and test-emr-stage-script.sh. No Terraform .tf change.

## Validation
- jvm 151/0, script 121/0, classpath 70/0, course-inputs 26/0, script-docs 97/0.
- scripts/check.sh: G1-G12 PASS (G5 sbt check 866 s, G9 828 s).
- fmt, validate, bash -n and shellcheck PASS. checkov was not re-run (no Terraform change since 809/0).
- The guard refused two shell edits (a heredoc, and inline python with `$k`/`$@`). They were not retried; the Edit tool was used instead.

## Expected plan
Unchanged from agent-report-50: about 1 in-place change (state machine, ER argument 10g → 6g); no IAM change and no replacements.

ASSUMPTIONS:
- `sleep 0.2` and `pgrep` exist on the EMR node (AL2023).
- The ExitOnOutOfMemoryError behaviour was verified on OpenJDK 17; Corretto 17 on EMR is UNVERIFIED.

RISKS:
- A signal during a preflight probe is delayed up to 120 s (documented).
- A tiny window between writing the final file and setting RECORD_FINAL can still give FAILED/signal.
- An interrupted SUCCEEDED publish is re-published but the step exits 143; the state machine fails the run.
- SIGKILL is covered only by the RUNNING record.

NEXT GATE: code-reviewer re-review, then the human commit, a new P and artifacts, plan, approval, deploy and a new pipeline approval.
