# Phase 15 agent report 49: incident-responder, Addendum A to INC-20261124-p15-10k-01

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report. The work order was sent by message: add the human's manual log reads (summarised by the orchestrator) as an addendum, writing only the incident file.
- File: docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md. The status line is updated; "superseded by Addendum A" notes are added to sections 5, 8, 9 and 10; a new Addendum A (A.1-A.7) is at the end. Sections 1-10 are otherwise unchanged.

STATUS: COMPLETE
OWNER: incident-responder

## Findings
- **Refuted:**
  - H1, a kernel OOM kill: there is no oom-killer line, and the exit code is 143, not 137.
  - H2, a heap OutOfMemoryError; H3, an application exception; H4, a record-publish failure.
- **Mechanism (VERIFIED):** the EMR instance controller on the primary stopped at 00:57:18 and restarted at 00:57:24. The ER step's process tree ended with SIGTERM (ret 143) before any stage record was written.
- **Leading trigger, H7 (UNVERIFIED):** memory starvation on the primary. A 10 GiB max heap against 8,398 MiB available, with no swap, caused page-cache thrash and health-check failure, and the instance controller restarted.
  - Gaps: there is no instance-controller log and no memory reading during ER. G1 would have had to grow the committed heap well past the 2.66 GiB live floor.
- **H8 (rank 2):** the instance controller restarted for a reason unrelated to ER. It cannot be excluded.
- **The 7-minute gap (VERIFIED):** about 5.5 min of addStep.sync detection latency (00:57:40, reported at 01:03:11), then 91 s of termination.
- **Measured input:** 842,092 candidates and 139,941 mentions.
- **Data integrity:** unchanged. No repair is needed.
- The agent's Bash heredoc append was refused by the guard because the text named a docs/agent-runs path. It was not retried; the agent used the Write tool in its own territory.

## Follow-ups
- infra-engineer: work order 22, already routed.
- Suggested additions, forwarded by the orchestrator to infra-engineer as optional: periodic `free -m`/vmstat output and a GC log in the ER step log.
- 50K projection (UNVERIFIED, linear): a recommended heap of about 20 GiB, so decision-08 option (a) (12 GiB on m5.xlarge) is not viable.
- entity-resolution-engineer: calibrate the preflight coefficients from the next run's measured peak heap.
- documentation-engineer: a runbook entry on instance-controller restarts and on reading the KMS-encrypted evidence.

RISKS:
- At -Xmx6g the margin is about 1.2 GiB if the roughly 7 GiB of daemons is steady-state. The 7 GiB comes from one snapshot just after Hadoop.
- H8 could recur whatever the heap size.
- Reads 6 (jstack) and 7 (Hadoop counters) were not done, so the 40% CPU after the failure is still unexplained.

MANUAL ACTION REQUIRED (human): commit the incident report; decide on KMS read access for incident inspection; approve the work order 22 plan and cost, then a new rerun approval record.

NEXT GATE: infra-engineer work order 22, then code review, commit, plan approval, deploy 3, and a new 10K run approval.
