# Phase 15 work order 22: infra-engineer (ER step sizing and stage-script hardening after p15-10k-01)

Routed by the orchestrator on 2026-11-24 after the incident diagnosis (agent-report-48, docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md) and the human's manual log reads. The human pasted the outputs into the session; they are summarised below.

## Evidence from the human's reads (VERIFIED)
- **Step controller.gz:** `Command exiting with ret '143'`. The step's child process (pid 24423) died from SIGTERM, not SIGKILL (137) and not an exception (1). The out-of-memory-killer hypothesis H1 is refuted.
- **Step stderr.gz:** `entity-resolution: memory preflight er-memory-preflight-v1: candidates=842092 mentions=139941 liveFloor=2.66 GiB recommendedXmx=4.00 GiB maxHeap=10.00 GiB verdict=OK`. There is no OutOfMemoryError and no application exception.
- **Primary console.log-2026-11-24-00-57:**
  - The EMR instance controller ran its shutdown hook at 00:57:18 ("Applications are ready to shut down", "InstanceController successfully stopped"). Just before that, `systemctl is-active metricscollector` returned non-zero.
  - It restarted at 00:57:24. At 00:57:39 the step runner re-attached and found process 24423 not active, so the step was marked FAILED.
  - There is no oom-killer line.
  - The instance controller's own log was not uploaded, so the reason for the restart is not observed.
- **Step Functions history:** generic States.TaskFailed / ScholarChain.PipelineFailed with no cause. The failure was detected at 01:03:11 (addStep.sync polling lag).
- **Primary memory at 00:47:53**, from instance-state.log-2026-11-24-00-45, the snapshot just before ER started at 00:49:25:
  - `free -m`: total 15791, used 7022, available 8398 MiB. No swap.
  - 15 distinct daemon JVMs, with RSS summing to about 7,110 MiB. The largest are two hadoop-user JVMs at 1861 and 835 MiB.

## Orchestrator reading (UNVERIFIED inference)
- ResolveCli could grow to 10 GiB of heap plus non-heap, more than the 8.2 GiB available on the m5.xlarge primary.
- The unmeasured `er_heap_headroom_gib = 4` (workflow.tf:318) understates the daemons' real use of about 7 GiB.
- The likely sequence: memory starvation with no swap, page-cache thrash (primary CPU peaked at 99.8% at 00:55), failed health checks, an instance-controller restart, and SIGTERM to the step's process tree. Because the stage script has no signal trap, no FAILED record was written.

## Work order
1. **ER heap for 10k:** set `er_jvm_max_heap_gib_by_input["10k"]` to fit the measured memory. The orchestrator suggests 6 GiB, above the 4 GiB recommendedXmx with margin. Justify the value from the numbers above.
2. **Headroom:** replace `er_heap_headroom_gib = 4` with a value derived from the measured daemon use plus JVM non-heap overhead for ResolveCli. Document the derivation and the evidence path in a comment. The locals.tf:393-399 guard must then refuse the old 10 GiB on m5.xlarge.
3. **Do not change instance types or capacity.** That would be an expensive scale change needing human cost approval.
   - Report the effect on the 50K tier: `er_jvm_max_heap_gib_by_input["50k"]` is 12 GiB under decision-08 option (a).
   - State whether the new headroom makes 50K impossible on m5.xlarge, and list options with an estimated cost: a larger primary (r5.xlarge, r5.2xlarge), or running ResolveCli as a YARN container on a core node.
   - Recommend one; do not implement it.
4. **Stage-script hardening** (infra/emr/steps/scholarchain-stage.sh, ER path; apply to other stages where the same gap exists):
   - trap TERM, INT and EXIT so a FAILED stage record is published with the signal or exit code;
   - publish a RUNNING record before the JVM starts, including the memory-preflight line;
   - start ResolveCli with `-XX:+ExitOnOutOfMemoryError`.
   - Keep record-schema compatibility with run-bounded-pipeline.sh's readers, or version it explicitly.
5. **Tests:**
   - a terraform test asserting the headroom guard refuses 10 GiB and accepts the new 10k value on m5.xlarge;
   - a script test for the trap path (a simulated SIGTERM produces a FAILED record);
   - update existing tests and README rows that encode the old numbers.
6. **Out of scope:**
   - the addStep.sync detection lag;
   - KMS read access for incident inspection (a human security decision, incident fix 3);
   - modules/entity-resolution (preflight coefficients).
7. **Validation:** run `scripts/check.sh` (which includes `sbt check`) and quote the exact result lines. Read-only aws-mcp only; no plan, no apply.

The result goes to code-reviewer, then the human commit, then a new P, image/jars, plan, approval, deploy and a new pipeline approval with a new run_id.
