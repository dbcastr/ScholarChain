# Phase 15 agent report 50: infra-engineer, work order 22 (ER heap sizing and stage-script hardening)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Orchestrator verification (read-only):
  - `git diff | sha256sum` = 90a9d0ae5cb7aae21c294af883d9a10f7f0889f94d7b303b4a6f777b1ac082f7, equal to the agent's value;
  - 14 files, 659 insertions, 92 deletions;
  - target/check/20261124T021739Z-29d93402bb5f/check.log: "[check] RESULT PASS all 12 gates passed".

STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: work-order-22-infra.md, plus the orchestrator's optional diagnostics addendum (GC log and memory sampler). Both parts of the addendum were implemented.

## Values
- **Headroom on m5.xlarge: 10 GiB** (measured; it was 4). The derivation:
  - 16384 − 8398 MiB available = 7986 MiB not available to ER;
  - plus 1024 MiB of ResolveCli non-heap (estimated);
  - plus a 1024 MiB margin;
  - = 9.80 GiB, rounded up to 10.
  - The guard (locals.tf) now uses a per-type headroom map (workflow.tf `er_heap_headroom_gib_by_type`) and refuses a type that has no entry.
- **Headroom for other types (derived, to re-measure on their first run):** m5.2xlarge and r5.xlarge 13 GiB; m5.4xlarge and r5.2xlarge 20 GiB; r5.4xlarge 32 GiB.
- **ER heap:** samples 6 GiB, 10k 6 GiB (was 10), 50k 12 GiB (kept).
  - 6 GiB is 1.5× the recommendedXmx of 4.00 and 2.25× the liveFloor of 2.66 measured in p15-10k-01.
- **Consequence:** 50k on m5.xlarge is now refused at plan time.

## 50K options (prices: Pricing API, us-east-1 on-demand, EC2 + EMR)
Projection with 5× mentions: 5× candidates gives liveFloor 13.32 GiB and a recommended heap of 19.98 GiB; 10× candidates gives 22.73 and 34.10 GiB.

| Option | Largest ER heap | Fits | Primary $/h |
|---|---|---|---|
| (a) m5.xlarge | 6 GiB | no | 0.240 |
| (b1) r5.xlarge | 19 GiB | 5× only, LOW_HEADROOM | 0.315 |
| (b2) r5.2xlarge | 44 GiB | both | 0.630 (about +$1.56 for a 4 h worst case) |
| (c) ER as a YARN container on a core node | about 10-11 GiB | no, and needs new code | +$0.63/h or more |

Recommendation: **(b2), for the 50K run only**, as a separate scale-change plan with cost approval. The 50k heap would be sized from entity-resolution-engineer's re-calibration on the 10K rerun's evidence (likely 34-40 GiB). The same plan would raise emr_stage_timeout_minutes and emr_ebs_size_gb. Not implemented.

## Stage-script hardening (infra/emr/steps/scholarchain-stage.sh)
- Jobs (PipelineDriver, ResolveCli, spark-submit) run in the background through `run_job`, and the script waits interruptibly.
- A TERM/INT trap stops the job's process tree and publishes FAILED with `failure: signal`, `signal`, and `exitStatus` 143 or 130.
- An EXIT trap publishes FAILED with `failure: unrecorded-exit` on any non-zero exit that has no final record.
- A RUNNING record is published before the ER JVM starts, and again with the memory-preflight line.
- ResolveCli runs with `-XX:+ExitOnOutOfMemoryError` and `-Xlog:gc:stdout:time,uptime`. An out-of-memory exit gives `resolve-failed` with `outOfMemory: true`.
- During ResolveCli, /proc/meminfo and job-RSS samples go to stdout at the start, every 30 s and at the end.
- Record schema stays pipeline-stage-record-v2. It adds the RUNNING status and the `phase`, `signal` and `outOfMemory` members. The agent states that CheckStageRecords and the run script's reader are unaffected.

## Validation
- test-emr-stage-jvm: 130 passed / 0 failed. New: J10, and mutations MJ13-MJ17.
- test-emr-stage-script: 113/0. test-emr-stage-classpath: 70/0.
- test-terraform-course-inputs: 26/0. course_inputs.tftest.hcl: 18 passed, including:
  - 10 GiB refused, 7 GiB refused, 6 GiB accepted;
  - r5.2xlarge accepts 44 and refuses 45;
  - 50k on m5.xlarge refused.
- checkov: 809 passed, 0 failed, 29 skipped. fmt, validate, bash -n and shellcheck all PASS.
- scripts/check.sh: G1-G12 PASS (G5 sbt check 832 s, G9 script self-tests 665 s); markTestRun touched.
- The guard refused 3 of the agent's commands (two grep forms and a `command -v`). They were not retried.

## Expected next plan (not run)
- About 1 in-place change: the state machine definition (`--jvm-max-heap 10g` becomes `6g`).
- No add, destroy, IAM change or stateful replacement.
- The stage script reaches the cluster through the release artifacts of the new P.

ASSUMPTIONS:
- The 1 GiB non-heap and the 1 GiB margin are estimated, not measured with NMT.
- The derived headroom values assume EMR's documented daemon-heap table applies to emr-spark-8.1.0 (UNVERIFIED).
- EMR's TERM reaches the stage's bash.

RISKS:
- 6 GiB may still be too small. That would now be a fast, recorded outOfMemory failure.
- SIGKILL cannot be trapped; the RUNNING record is the fallback for that case.
- 50k cannot be planned until the human chooses option (b).

NEXT GATE: code-reviewer, then the human commit, then a new P, jars and image, plan.sh, plan approval, deploy 3, and a new pipeline approval with a new run_id. The 50K option is a separate human decision.
