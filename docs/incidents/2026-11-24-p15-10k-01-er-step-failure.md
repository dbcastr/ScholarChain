# Incident INC-20261124-p15-10k-01: entity-resolution EMR step failed in bounded pipeline run p15-10k-01

Owner: incident-responder. Diagnosis only (read-only). No recovery action was executed.
Status: **updated by Addendum A (end of file).** The kernel OOM hypothesis is refuted. The probable cause is an EMR instance-controller restart that sent SIGTERM (ret 143) to the step, under primary-node memory starvation from a 10 GiB ER heap. The mechanism is VERIFIED; the trigger is UNVERIFIED. The original diagnosis (sections 1-10) is kept below unchanged as the record. Where the addendum disagrees with it, the addendum wins.

Every finding is marked **VERIFIED** (observed in this diagnosis) or **UNVERIFIED** (inferred).

## 1. Identity

| Field | Value |
|---|---|
| Incident ID | INC-20261124-p15-10k-01 |
| Environment, account, Region | course, 577638354140, us-east-1 |
| Run ID | p15-10k-01 (approval record docs/agent-runs/phase-15/pipeline-approval-p15-10k-01.md, now consumed) |
| Step Functions execution | arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-0cf78956af9b-p15-10k-01 |
| Code version P | 0cf78956af9b5c4ae8c2dde8d344f617de0d9b62 |
| Configuration | infra/config/scholarchain-config-course.yaml, sha256 d6b42464b01cce917876d468de938a0151b9e5c6c13e932cc6446eda4816bb39 (input 10k) |
| EMR cluster | j-020841118FHF2H3D1AKQ, release emr-spark-8.1.0 (Spark 4.1.1), StepConcurrencyLevel 1 |
| Primary node | i-0e43b98313c0a93f7, m5.xlarge (16 GiB), 64 GiB gp3 |
| Failed step | s-02486453MOD7AHJ4ES32 `entity-resolution` |
| Preceding step | s-088702729UV21300TCXB `hadoop-normalize` (COMPLETED) |
| Hadoop run | run-986dfd900a81fade8b8f936312f9a7ebbfef058d6fbb59d255a9556af9c7487f, YARN application_1795480207829_0001 to _0005 |
| Evidence of the run | reports/deployments/pipeline-runs/20261124T010517Z-0cf78956af9b-p15-10k-01/ (run-manifest.json, run-report.md); docs/agent-runs/phase-15/agent-report-47.md |

## 2. Start, end, detection, impact

- **Start:** 2026-11-24T00:49:25Z, when the ER step started. The step failed at 00:57:40Z. (VERIFIED, EMR DescribeStep)
- **End:** 2026-11-24T01:05:20Z, when the run manifest was recorded with status FAILED. The cluster was TERMINATED at 01:04:43Z. (VERIFIED)
- **Detection source:** the operator's bounded-pipeline script exited 70 with "execution ... ended FAILED" (deploy-engineer, agent-report-47). No CloudWatch alarm fired for the pipeline. (VERIFIED from the run report)
- **User-visible impact:** none on serving. The query services kept serving the previously loaded graph. The 10K dataset was not produced: no ER, Spark, embedding or Neptune output. The decision-08 measurements (EmbedEnqueue duration, 10K counters for the 50K go/no-go) are still missing, and the approval record is consumed. Cost was about USD 0.35 of EMR (run report).

## 3. Timeline (UTC, 2026-11-24)

| Time | Event | Source | Status |
|---|---|---|---|
| 00:25:56 | Execution started; cluster created | run manifest, DescribeCluster | VERIFIED |
| 00:30:44 | Cluster ready (1 primary + 1 core m5.xlarge) | DescribeCluster | VERIFIED |
| 00:30:52-00:46:34 | hadoop-normalize step COMPLETED; hadoop.json SUCCEEDED (00:46:33) | ListSteps, ListObjectsV2 | VERIFIED |
| 00:34:54 | Managed scaling added 2 core nodes (i-097b8ca6bad668196, i-06235663cb2ab20a8) | EMR ListInstances | VERIFIED |
| 00:49:24 | AddJobFlowSteps for `entity-resolution` | CloudTrail | VERIFIED |
| 00:49:25 | ER step started with args `bash /opt/scholarchain/bin/scholarchain-stage.sh entity-resolution --code-version 0cf78956... --attempt 1 --execution run-0cf78956af9b-p15-10k-01 --adjudicator none --jvm-max-heap 10g` | DescribeStep | VERIFIED |
| 00:50:22 | Managed scaling removed 2 core nodes (i-0d16c8dd4d48ef7e3, i-097b8ca6bad668196), "Instance group was resized" | ListInstances | VERIFIED. Not relevant: ER runs only on the primary node, from local disk |
| 00:50-00:55 | Primary CPU average 48.4%, max 56.4% | CloudWatch AWS/EC2 CPUUtilization (5-min) | VERIFIED |
| 00:53:16 | Last upload of step stdout.gz (560 B) and syslog.gz (140 B) | S3 LastModified | VERIFIED |
| 00:55-01:00 | Primary CPU average 75.4%, **max 99.8%** | CloudWatch | VERIFIED |
| 00:57 | New primary-node console log `console.log-2026-11-24-00-57.gz` (843 B). It is the only non-boot console log on any of the 4 nodes | S3 listing | VERIFIED existence; content UNVERIFIED (KMS). Addendum A: it records an instance-controller restart, not an OOM kill |
| 00:57:40 | ER step FAILED; EMR FailureDetails empty | DescribeStep, ListSteps | VERIFIED |
| 00:58:21 | Upload of step stderr.gz (174 B), controller.gz (1338 B) and the 00:57 console log. stdout.gz was **not** re-uploaded | S3 LastModified | VERIFIED |
| 01:00-01:05 | Primary CPU average 40.8%, max 46.2% after the step had ended | CloudWatch | VERIFIED; cause UNVERIFIED |
| 01:03:12 | TerminateJobFlows (TerminateAfterFailure state) | CloudTrail | VERIFIED |
| 01:04:43 | Cluster TERMINATED, USER_REQUEST | DescribeCluster | VERIFIED |
| 01:05:20 | Run manifest recorded FAILED | run-manifest.json | VERIFIED |

**The 7-minute gap is explained (VERIFIED):** the state machine did not call TerminateJobFlows until 01:03:12, 5 min 32 s after the step ended. Termination then took 91 s. The cause of the 5.5-minute delay before Step Functions acted is UNVERIFIED. The likeliest cause is the polling latency of the `addStep.sync` integration; the execution history (KMS) would show the TaskFailed timestamp. It is not a cause of the failure. It only adds about 6 minutes of EMR time to every failed run.

## 4. Evidence collected

1. **Step arguments match Terraform (VERIFIED).** DescribeStep args equal `infra/terraform/workflow.tf` EntityResolutionStage (`States.Array('bash', local.stage_script, 'entity-resolution', ..., '--jvm-max-heap', '${local.er_jvm_max_heap_gib}g')`), with `er_jvm_max_heap_gib_by_input["10k"] = 10` (variables.tf). The stage script accepts every option (`infra/emr/steps/scholarchain-stage.sh` lines 310-331). ResolveCli receives only options from its `Options` set (ResolveCli.scala lines 206-216). No argument or classpath mismatch.
2. **Input layout is complete (VERIFIED).** The Hadoop run directory holds 111 objects, 2,325,659,010 bytes, `_SUCCESS` in normalize, identifiers, blocking, candidates and teams, and `graph-export-manifest.json` (5,222 B). The ER stage copies `${hadoop_run}/*` (all 2.33 GB) to `/mnt/scholarchain/<execution>/hadoop-export` on the primary's 64 GiB volume. Disk is not a plausible limit: input 2.33 GB plus an estimated output of a few GB.
3. **The input is about 3,270 times larger than the last passing run's (VERIFIED sizes).**

   | | p14-sample-08 (passed; ER 41 s, default heap) | p15-10k-01 (failed after 8 min 15 s at -Xmx10g) | Ratio |
   |---|---|---|---|
   | Whole export | 710,381 B | 2,325,659,010 B | about 3,270x |
   | candidates/match-candidates | 106,251 B | 981,722,842 B | about 9,240x |
   | normalize/mentions | 64,711 B | 103,654,930 B | about 1,600x |
   | blocking/drafts | 122,706 B | 857,117,571 B | about 6,990x |

   Candidates grew much faster than mentions. The ER JVM holds every candidate, mention and decision in memory (MemoryPreflight.scala header).
4. **No ER output and no stage record (VERIFIED).** `reports/pipeline/run-0cf78956af9b-p15-10k-01/` holds only `hadoop.json`. `curated/entity-resolution/` holds 49 objects: the two Phase 14 runs (24 objects each) plus the prefix marker. No partial ER publish exists.
5. **Every handled failure path writes a FAILED record (VERIFIED by reading the script).** Under `set -euo pipefail`, the ER branch (lines 1335-1392) calls `stage_fail` on every non-zero exit: input copy, `ResolveCli` exit (including a JVM OutOfMemoryError exit or exit 137 from a killed java), no run ID, and publish. `stage_fail` first prints `==> [scholarchain-stage] entity-resolution: failure ...` to **stdout**, then publishes the record. `er_stderr_members` always returns 0. The only way to get no record is one of these: the bash process itself died, the whole step process tree was killed, or `record`'s `aws s3 cp` failed after `stage_fail` had already printed to stdout.
6. **stdout did not change after 00:53:16, but stderr and controller did (VERIFIED LastModified).** This implies `stage_fail` never printed. The assumption is that the EMR log pusher uploads every changed file on its final push (UNVERIFIED but standard). So the script was killed while ResolveCli was running, before it could record anything.
7. **Primary-node kernel activity at the failure minute (VERIFIED existence).** `node/i-0e43b98313c0a93f7/daemons/instance-state/console.log-2026-11-24-00-57.gz` was created at 00:57 and uploaded together with the step's stderr and controller. Every other console log on the 4 nodes is from boot (00:26-00:34). Kernel OOM-killer messages go to the console. Content UNVERIFIED. (Addendum A: the content shows an instance-controller restart, not an OOM kill.)
8. **CPU signature of memory pressure (VERIFIED metric, UNVERIFIED interpretation).** The resolver is single-threaded, about 25% of 4 vCPUs. In the 00:55 window the primary averaged 75% and peaked at 99.8%. That pattern fits G1 running back-to-back full collections near `-Xmx`, or kernel reclaim thrash.
9. **Primary-node memory budget (VERIFIED from logs listing and Terraform; sizes UNVERIFIED).** The primary runs at least 8 JVM daemons, all seen in its log tree: HDFS NameNode, KMS, YARN ResourceManager, proxy server, timeline server, Livy, Spark History Server, ZooKeeper, plus the EMR instance controller. The Terraform guard assumes they fit in `er_heap_headroom_gib = 4` (workflow.tf line 318), but that figure was never measured. A JVM at `-Xmx10g` commits up to 10 GiB of heap plus native memory (metaspace, GC structures, code cache, threads), so expect an RSS of about 10.5-11 GiB. Together that is likely above the roughly 15.3 GiB the OS sees on an m5.xlarge.
10. **Prior warning (VERIFIED, agent-report-22).**
    - The preflight coefficients (2400 B per candidate, 6000 B per mention) are a lower bound measured on synthetic records. "Real records carry longer strings."
    - Verdict OK "can still run out of memory".
    - A 10,000-work probe at -Xmx6g exhausted an 11 GB workstation.
    - At about 1.0-2.0M candidates (UNVERIFIED estimate from 982 MB of candidate lines), the preflight floor is about 3.5-5.7 GB. That gives verdict OK at 10 GiB, so the preflight would not have refused the run. That fits the step running for about 6 minutes instead of refusing in seconds.
11. **The primary node stayed up until termination (VERIFIED).** It was TERMINATED at 01:04:43 with the cluster, and its daemon logs were pushed until 01:04:32. This rules out loss of the node before 00:57:40.

## 5. Root cause

(Superseded by Addendum A.4.)

**Most likely (H1, probable, UNVERIFIED until the logs are read): memory exhaustion on the EMR primary node while ResolveCli resolved the 10K export at `-Xmx10g`. The step's process tree was killed before the stage script could write its FAILED record.**

- **Contributing cause A (infra sizing).** A 10 GiB ER heap on a 16 GiB m5.xlarge primary that also hosts about 8 Hadoop/Spark daemon JVMs. The 4 GiB headroom guard is an unmeasured assumption.
- **Contributing cause B (ER memory model).** The real 10K export needs more heap than the synthetic-record coefficients predict, so the preflight passed (OK) and the JVM ran into heap exhaustion with GC thrash.
- **Contributing cause C (observability).** The stage script's failure handling assumes the bash process survives. It writes no record before the long-running job starts and has no exit trap, and the JVM has no `-XX:+ExitOnOutOfMemoryError`. Also, the EMR logs and the Step Functions history are encrypted with KMS key d1e38f78-5340-4ce6-8d89-8f409c292bf8, which the inspection principal cannot use. So the failure looked silent.

Ranked alternatives (first diagnosis; re-ranked in Addendum A.3):

| # | Hypothesis | For | Against | Rank |
|---|---|---|---|---|
| H1 | Primary-node memory exhaustion: kernel OOM killer or the step tree killed (exit 137 class) | No record; stdout unchanged after 00:53; console log at 00:57; CPU 99.8%; 3,270x input; 10 GiB heap plus about 8 daemons on 16 GiB | Which process was killed, and why bash did not survive, are unknown (a single killed java would leave bash alive to call `stage_fail`) | 1 |
| H2 | Java heap OutOfMemoryError in ResolveCli (exit 1), with no kernel kill | CPU pattern (GC thrash); real records larger than synthetic | Would normally give exit 1, then `stage_fail`, a stdout line and a record. None appeared. 174 B of gzipped stderr is small for an OOM stack trace | 2. It may be the first half of H1 |
| H3 | Data-dependent application exception (decode or validation) | none specific | Would exit 2 quickly with a record; 8 minutes and the CPU profile do not fit | 3 |
| H4 | Record publish failed (S3/KMS) | none | `stage_fail` prints to stdout before publishing, but stdout did not change | 4 |
| H5 | Step arguments, classpath, input path or state-machine error | none | Args match Terraform and the script; the input is complete; the step ran for 8 minutes | ruled out |
| H6 | Step timeout or node loss | none | The timeout is 60 minutes; the primary stayed up until 01:04:43 | ruled out |

**Owner of the fix: infra-engineer (primary), entity-resolution-engineer (secondary).**

## 6. Recovery action

None executed. No rollback applies: this is not a release regression, and the work order is diagnosis only. No rerun, redrive, scale change, cleanup or data repair was done. Smoke tests were not run because no recovery was executed.

## 7. Data-integrity assessment

- Hadoop output for run-986dfd90... is complete and unchanged: 111 objects, all 5 `_SUCCESS` markers (VERIFIED). It can be reused by a rerun with the same content address (Hadoop sub-stages skip on `_SUCCESS` plus a verification marker).
- No ER output was published and no partial ER directory exists (VERIFIED).
- Spark, S3 Vectors, DynamoDB metrics and name index, and Neptune were not reached (VERIFIED from stage records and the run report). The Neptune graph lock was absent before the run and NeptuneLoad never ran. It was not re-read after the failure, because the ArtifactRegistry table is KMS-encrypted (UNVERIFIED that it is still absent; expected absent).
- **No data-integrity issue. No destructive or repair action is needed.** No escalation for data, security or destructive action is triggered, except the optional IAM change in 8.4, which is a security change.

## 8. Recommended fixes and follow-up owners

(Superseded by Addendum A.5 and A.7.)

1. **Human (MANUAL ACTION, first):** run the reads in section 9 to confirm or refute H1 and to get the real candidate and mention counts.
2. **infra-engineer: ER memory sizing (Terraform; expensive scale change, human cost approval).**
   - Set `emr_primary_instance_type` for the 10k input to a memory-sized type already in `local.emr_instance_memory_gib`, for example `r5.xlarge` (32 GiB) or `r5.2xlarge` (64 GiB). Size `er_jvm_max_heap_gib_by_input["10k"]` from the measured preflight `recommendedXmx` (section 9, item 1) with margin.
   - Replace `er_heap_headroom_gib = 4` with a value measured from the primary daemons' RSS (instance-state log, section 9, item 5).
   - Re-assess `"50k" = 12` on m5.xlarge (decision-08 option (a)). If 10K does not fit in 10 GiB on m5.xlarge, option (a) is not viable.
3. **infra-engineer: stage-script hardening (`infra/emr/steps/scholarchain-stage.sh`).**
   - Start ResolveCli with `-XX:+ExitOnOutOfMemoryError`, so heap exhaustion becomes a fast exit and a `resolve-failed` record instead of GC thrash. Optionally add `-Xlog:gc*` to the step log.
   - Publish a RUNNING (or STARTED) ER record before launching the JVM, so a killed step still leaves evidence.
   - Copy the preflight line into that record as soon as it appears.
   - Consider an EXIT trap that publishes a FAILED record on unexpected exit. It cannot catch SIGKILL of bash itself, hence the RUNNING record.
4. **infra-engineer, code-reviewer, human (security change):** decide how incident inspection reads EMR step logs and Step Functions history encrypted with key d1e38f78-.... For example, a scoped `kms:Decrypt` for the inspection principal limited to the logs bucket and states (via `kms:ViaService` / encryption context), or a documented human-run read procedure. This is not in incident-responder's scope; it needs human approval.
5. **entity-resolution-engineer:** re-measure the `er-memory-preflight-v1` coefficients against the real 10K export, using the counters and the preflight and resources lines from section 9. Raise them (new version label) so that `enforce` refuses a heap that cannot hold the real data instead of letting the node thrash. Evaluate whether a streaming or two-pass resolver is needed before 50K (agent-report-22 already names it as a separate work order).
6. **Orchestrator:** the 5.5-minute delay before TerminateAfterFailure (section 3) is a cost item. Optional infra-engineer follow-up.

**Rerun requirements.**
- The minimal fix (item 2) is a Terraform variable change only: no module code change and no new job-jar content. It still needs a new commit P', `scripts/plan.sh`, human plan and cost approval, deploy-engineer apply (state machine and cluster configuration), and a new pipeline approval record with a new run_id.
- Item 3 changes the stage script, which is installed from the release at P by the bootstrap action, so it also needs a new P and new release artifacts.
- Item 5 would change `modules/entity-resolution`, so it needs new jars.
- The existing Hadoop output can be reused by a rerun only if the content address (code version, configuration, snapshots, attempt) is unchanged. A new P changes it, so expect Hadoop to run again (about 16 minutes).

## 9. Manual reads for the human (read-only; a profile that can decrypt KMS key d1e38f78-5340-4ce6-8d89-8f409c292bf8)

(Done by the human on 2026-11-24; results in Addendum A.1.)

Replace `<profile>` with your own decrypt-capable read profile. All commands are read-only.

1. `! aws --profile <profile> s3 cp s3://scholarchain-course-logs-577638354140/logs/emr/j-020841118FHF2H3D1AKQ/steps/s-02486453MOD7AHJ4ES32/stderr.gz - | gunzip`
   Look for the `entity-resolution: memory preflight er-memory-preflight-v1: candidates=N mentions=M liveFloor=... recommendedXmx=... maxHeap=... verdict=...` line, `java.lang.OutOfMemoryError`, `Killed`, or any other `entity-resolution:` line.
2. `! aws --profile <profile> s3 cp s3://scholarchain-course-logs-577638354140/logs/emr/j-020841118FHF2H3D1AKQ/steps/s-02486453MOD7AHJ4ES32/controller.gz - | gunzip`
   Look for the exit code. 137 (or "killed") means SIGKILL and confirms H1. 1 means an uncaught JVM exception (H2). 2 means refused input or config (H3). Also look for the process run time.
3. `! aws --profile <profile> s3 cp s3://scholarchain-course-logs-577638354140/logs/emr/j-020841118FHF2H3D1AKQ/steps/s-02486453MOD7AHJ4ES32/stdout.gz - | gunzip`
   Expect the last line to be `==> [scholarchain-stage] entity-resolution: ResolveCli adjudicator=none on ... with -Xmx10g`, with no `failure resolve-failed` line.
4. `! aws --profile <profile> s3 cp s3://scholarchain-course-logs-577638354140/logs/emr/j-020841118FHF2H3D1AKQ/node/i-0e43b98313c0a93f7/daemons/instance-state/console.log-2026-11-24-00-57.gz - | gunzip`
   Look for `invoked oom-killer`, `Out of memory: Killed process <pid> (<name>)` and `oom-kill:` with `anon-rss`. These name the process killed and its size.
5. `! aws --profile <profile> s3 cp s3://scholarchain-course-logs-577638354140/logs/emr/j-020841118FHF2H3D1AKQ/node/i-0e43b98313c0a93f7/daemons/instance-state/instance-state.log-2026-11-24-00-45.gz - | gunzip | less`
   Use the `free -m` and top/ps sections to measure the primary daemons' RSS before ER, for the headroom value. Repeat for `instance-state.log-2026-11-24-01-00.gz` to see the state after the failure.
6. `! aws --profile <profile> s3 cp s3://scholarchain-course-logs-577638354140/logs/emr/j-020841118FHF2H3D1AKQ/node/i-0e43b98313c0a93f7/daemons/instance-state/jstack.log-2026-11-24-01-02.gz - | gunzip | grep -n -i "ResolveCli\|scholarchain"`
   Check whether the ResolveCli JVM was still alive at 01:02, which would explain the 40% CPU after the step ended.
7. `! aws --profile <profile> s3 cp s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-986dfd900a81fade8b8f936312f9a7ebbfef058d6fbb59d255a9556af9c7487f/snapshot=crossref-2026-11-23_dblp-2026-10-03_openalex-2026-11-23_orcid-2026-10-22/reports/candidates-counters.json -`
   Check `RESEARCHER.MATCH_CANDIDATES` and `WORK.MATCH_CANDIDATES`. Also read `blocking-counters.json` and `pipeline-report.json` in the same prefix: the agent-report-22 Q4 counters for the 50K go/no-go.
8. `! aws --profile <profile> stepfunctions get-execution-history --execution-arn arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-0cf78956af9b-p15-10k-01 --reverse-order --max-items 20`
   Check the `TaskFailed` event of EntityResolutionStage (`error`, `cause`, timestamp), which explains the detection delay.

## 10. Preventive tests and controls

(Superseded by Addendum A.7.)

| Control | Owner |
|---|---|
| Stage-script test: a fake java exiting 137 (and one killed with its parent) still leaves a RUNNING or FAILED ER record; the ER JVM command line includes `-XX:+ExitOnOutOfMemoryError` | infra-engineer (scripts/tests) |
| Terraform guard: ER heap plus a measured primary-daemon headroom must not exceed the primary's memory; headroom recorded from instance-state evidence | infra-engineer |
| MemoryPreflight coefficients calibrated on a real-record fixture, with a test whose real-sized candidate line fails the old constants | entity-resolution-engineer |
| Pre-run check for the next tier: project candidates from the Hadoop counters through the preflight formula before approving a run | entity-resolution-engineer (method), deploy-engineer (records it) |
| Runbook entry: reading KMS-encrypted EMR step and console logs and the Step Functions history during an incident | documentation-engineer |

## Addendum A (2026-11-24): results of the section 9 reads, re-ranked root cause

Source: the human ran the section 9 reads with a decrypt-capable profile. The orchestrator summarised the output, and incident-responder judged it. Labels: **VERIFIED** means observed in the human's output as summarised. **UNVERIFIED** means inferred. Read item 6 (jstack at 01:02) and item 7 (Hadoop counters) were not reported back. The preflight line supplies the candidate and mention counts instead.

### A.1 New evidence

| Read | Observation | Status |
|---|---|---|
| controller.gz | Child pid 24423 started at 00:49:25. At 00:57:39 the step runner was re-created, re-attached ("Continually wait process 24423") and found "Process 24423 is not active". The step ended with "Command exiting with ret '143'", which is 128 + 15 = **SIGTERM**, not 137 (SIGKILL) and not 1 (uncaught exception) | VERIFIED |
| stderr.gz | One line: `entity-resolution: memory preflight er-memory-preflight-v1: candidates=842092 mentions=139941 liveFloor=2.66 GiB recommendedXmx=4.00 GiB maxHeap=10.00 GiB verdict=OK`. No OutOfMemoryError, no exception, and no `resources` line, so ResolveCli never finished | VERIFIED |
| Primary console.log-2026-11-24-00-57 | **No oom-killer line.** At 00:57:18 the healthSignalMonitor stopped. `systemctl is-active metricscollector` returned 1 (not active). Then "AppShutDownActioner: Applications are ready to shut down" and "InstanceController successfully stopped". At 00:57:24 "About to start instance controller" and a new instance controller JVM (pid 27663) started. The logpusher (pid 4009, since 00:26) kept running | VERIFIED |
| Primary log prefix | No instance-controller log beyond `libinstance-controller.log-2026-11-24-00-26.gz`, so **the reason for the restart cannot be observed**. The cluster is terminated, so the on-node logs are gone | VERIFIED |
| Step Functions history | The TaskFailed of EntityResolutionStage carries only the DescribeStep body (State FAILED, empty StateChangeReason, EndDateTime 00:57:40Z). EntityResolutionStage exited at 01:03:11, TerminateAfterFailure was submitted at 01:03:12, the cluster was TERMINATED at 01:04:43, and ExecutionFailed (ScholarChain.PipelineFailed, generic cause) came at 01:05:10 | VERIFIED |
| instance-state.log-2026-11-24-00-45 (snapshot at 00:47:53, after Hadoop, before ER) | `free -m`: total 15791, used 7022, free 6926, buff/cache 1842, **available 8398 MiB**, **swap 0**. 15 distinct JVMs with RSS (MiB): hadoop 1861 and 835; yarn 568, 418 and 269; root 469, 452, 427 and 230; mapred 393; hdfs 374; spark 359; livy 184; kms 178; zookeeper 95. The sum is about 7,110 MiB, which agrees with "used" | VERIFIED. Whether every listed JVM is a long-lived daemon is UNVERIFIED: some may be left over from the Hadoop step |

### A.2 Corrections to the first diagnosis

- **H1 as written (a kernel OOM kill, exit 137 class) is refuted.** There is no oom-killer line and the step exited 143. The 00:57 console log records an instance-controller restart, not an OOM event. My inference about its content in section 4 item 7 was wrong.
- **Still valid:** the script never reached `stage_fail`, so no record was written (section 4 items 5-6). This is now consistent with the evidence: the process tree was terminated from outside while ResolveCli was still running. The script has no TERM or EXIT trap and writes no record before the long-running job starts (VERIFIED by reading `scholarchain-stage.sh`).
- **H2 (Java heap OutOfMemoryError) is refuted.** stderr has no error. The preflight verdict was OK, with a live floor of 2.66 GiB against a 10 GiB maximum heap. Section 5's contributing cause B (the real export needs more heap than predicted) is not supported: the run never reached a heap limit.
- **H3 (application exception) and H4 (record publish failure) are refuted.** stderr holds only the preflight line, and no `stage_fail` output exists.
- **The 7-minute gap is now fully VERIFIED.** The step ended at 00:57:40, but the `addStep.sync` task did not report failure until 01:03:11 (5 min 31 s of integration latency). Termination took 91 s. This was not a cause of the failure.
- **The input size is now measured:** 842,092 candidates and 139,941 mentions. That is inside the agent-report-22 estimate for 10K (0.3-2M candidates, 110-150k mentions). Section 8 item 2's suggestion of a larger primary for 10K is no longer needed on this evidence.

### A.3 Re-ranked hypotheses

| # | Hypothesis | Evidence for | Evidence against or gaps | Rank |
|---|---|---|---|---|
| H7 | **Memory starvation of the primary node, without a kernel OOM kill.** The ER JVM was allowed to grow to a 10 GiB heap plus non-heap memory, against 8.2 GiB available and no swap. The kernel reclaimed page cache, including the file-backed code pages of the daemon JVMs, so the node thrashed. Health checks failed (metricscollector not active), the EMR instance controller restarted itself, and the step's process tree received SIGTERM (ret 143) | The mechanism is VERIFIED: instance-controller stop at 00:57:18 and start at 00:57:24, step process gone by 00:57:39, ret 143. VERIFIED facts that fit the cause: 8,398 MiB available before ER; swap 0; `-Xmx10g`; the restart came about 6 minutes into ResolveCli, after a 16-minute Hadoop step at 18-25% CPU without incident; primary CPU averaged 75% and peaked at 99.8% in the 00:55 window. Thrash-level reclaim usually does not trigger the OOM killer while page cache can still be evicted | **The cause is UNVERIFIED.** There is no instance-controller log and no memory reading during ER. The live heap need was only about 2.66-4 GiB, so the JVM reaching about 8+ GiB RSS relies on G1 expanding the committed heap toward `-Xmx` under allocation pressure. That is plausible (G1 sizes the heap to meet its GC-time goal) but was not observed | 1 |
| H8 | The instance controller restarted for a reason unrelated to ER, for example a metricscollector or EMR agent fault, and the SIGTERM to the step was collateral | metricscollector not active is the only stated trigger | No such restart during the Hadoop step or (as far as recorded) in the Phase 14 runs; CPU and memory signals point at ER. The restart reason cannot be observed | 2 |
| H1 | Kernel OOM kill | none | No oom-killer line; ret 143 | refuted |
| H2 to H4 | Heap OutOfMemoryError, application exception, publish failure | none | See A.2 | refuted |
| H5, H6 | Arguments, paths or state machine; timeout or node loss | none | See section 5 | ruled out |

Whether the instance controller sends SIGTERM to running steps when it stops gracefully is not documented in this evidence (UNVERIFIED). The sequence matches it, but the old step runner's own log of the signal is not available.

I agree with the orchestrator's reading, with two qualifications. First, the trigger (memory starvation) is UNVERIFIED and H8 cannot be excluded. Second, the "about 7 GiB of daemons" figure is a single snapshot taken just after the Hadoop step and may include transient JVMs.

### A.4 Updated root cause

**Probable root cause (mechanism VERIFIED, cause UNVERIFIED):** the EMR instance controller on the primary node stopped and restarted at 00:57:18-00:57:24, and the ER step's process tree was terminated with SIGTERM (ret 143). The most likely trigger is memory starvation of the primary node. `er_jvm_max_heap_gib_by_input["10k"] = 10` let the ResolveCli heap grow beyond the roughly 8.2 GiB the node had free beside its daemons, and the node had no swap.

Contributing causes:

- **A, infra sizing (VERIFIED):** the Terraform guard `er_heap_headroom_gib = 4` against a nominal 16 GiB understates the measured daemon use of about 6.9-7.1 GiB on a node with 15.4 GiB (15,791 MiB) visible to the OS. The guard passed 10 GiB, which does not fit. The measured need was far smaller: the preflight recommends 4.00 GiB.
- **B, observability (VERIFIED):** the stage script cannot record a run that is terminated from outside, because it has no TERM or EXIT trap and no RUNNING record before ResolveCli. The JVM has no `-XX:+ExitOnOutOfMemoryError`. The EMR logs and the Step Functions history need a KMS decrypt that the inspection principal lacks. Nothing measured memory during the step: no CloudWatch agent and no `free`/`vmstat` in the step log.
- **Not a cause:** the ER application and its memory model. The run never reached a heap limit. The preflight coefficients are still uncalibrated on real records, because the peak heap was never measured. This affects the 50K plan, not this failure.

**Owner of the fix: infra-engineer.** entity-resolution-engineer follows up on calibration only.

### A.5 Updated recommended fixes

1. **infra-engineer, already routed as docs/agent-runs/phase-15/work-order-22-infra.md:**
   - Lower the 10k heap to about 6 GiB. Check: 6 GiB heap plus about 0.5-1 GiB non-heap is about 7 GiB, against 8.2 GiB available. That leaves about 1.2 GiB, or more if the 00:47:53 snapshot included transient JVMs. It is tight but 1.5x the preflight recommendation of 4.00 GiB.
   - Replace the 4 GiB headroom with the measured value (about 7-7.5 GiB on this release). Base the guard on the memory the OS sees, not the nominal size. Include a non-heap allowance in the guard.
   - Add a TERM/EXIT trap that publishes a FAILED record within a short timeout. This is best-effort: bash runs the trap only after the foreground pipeline returns, and a following SIGKILL defeats it.
   - Publish a RUNNING record before ResolveCli starts. This is the robust part.
   - Add `-XX:+ExitOnOutOfMemoryError`.
   - Recommended additions for work order 22 (incident-responder suggestion, for the orchestrator to route):
     - write `free -m` (or `vmstat`) to the step log at intervals during ER, and enable GC logging (`-Xlog:gc*`), so the next run measures peak RSS and peak heap;
     - optionally publish primary-node memory to CloudWatch (agent), which would have answered this incident directly.
2. **infra-engineer, 50K options report (in work order 22).** Projection (UNVERIFIED; assumes linear growth, while candidates may grow faster than linearly with block sizes): about 5x gives about 4.2M candidates and 0.7M mentions. That is a preflight floor of about 13.3 GiB and a recommended heap of about 20 GiB. It does not fit beside about 7 GiB of daemons on m5.xlarge. Decision-08 option (a) (12 GiB on m5.xlarge) is not viable on this evidence. A memory-sized primary (for example r5.2xlarge, 64 GiB) or a streaming resolver is needed. Both need human cost approval or a new work order.
3. **entity-resolution-engineer (lower priority, not a fix for this failure):** calibrate the `er-memory-preflight-v1` coefficients from the next run's measured peak heap at 842,092 candidates and 139,941 mentions. Only then raise them under a new version label if needed. Prerequisite for the 50K decision.
4. **infra-engineer, code-reviewer and human (security change, unchanged from 8.4):** read access for incident inspection to the EMR logs and Step Functions history encrypted with key d1e38f78-5340-4ce6-8d89-8f409c292bf8. This incident needed a human-run read for every decisive fact.
5. **Optional (infra-engineer):** shorten the time from step failure to TerminateAfterFailure (5.5 minutes of `addStep.sync` latency per failed run). Cost only.

**Rerun requirements (updated):** no `modules/entity-resolution` code change is needed for the 10K rerun. Work order 22 changes Terraform (the heap value, the guard and the state-machine arguments) and the stage script, which the bootstrap installs from release P. A rerun therefore needs:
- a new commit P';
- new release artifacts (the jar contents are unchanged apart from the embedded Git SHA);
- `scripts/plan.sh`, then human approval of the plan and cost, then a deploy-engineer apply;
- a new pipeline approval record with a new run_id.

The Hadoop stage runs again under the new P' (about 16 minutes).

### A.6 Data-integrity assessment (unchanged)

No data-integrity issue. The Hadoop output is intact. No ER, Spark, vector, DynamoDB or Neptune write happened. The Neptune lock was not re-read (KMS) and is expected to be absent. No repair or destructive action is needed. Recovery action: none (unchanged).

### A.7 Updated follow-up owners and preventive controls

| Follow-up | Owner | Status |
|---|---|---|
| 10k heap about 6 GiB, measured headroom, guard on visible memory plus a non-heap allowance, TERM/EXIT trap, RUNNING record, `-XX:+ExitOnOutOfMemoryError`, 50K options report | infra-engineer | Routed: docs/agent-runs/phase-15/work-order-22-infra.md |
| Memory telemetry during ER (`free`/`vmstat` in the step log, GC log, optional CloudWatch agent) | infra-engineer | Recommended addition to work order 22 (orchestrator to route) |
| Stage-script test: a SIGTERM to the step leaves a RUNNING or FAILED ER record; the ER command line has the configured `-Xmx` and `-XX:+ExitOnOutOfMemoryError` | infra-engineer (scripts/tests) | With work order 22 |
| Terraform guard test: heap plus non-heap allowance plus measured headroom must fit within the primary's visible memory (10 GiB on m5.xlarge must be rejected) | infra-engineer | With work order 22 |
| Preflight coefficient calibration from the next run's measured peak; 50K go/no-go | entity-resolution-engineer | After the 10K rerun |
| KMS read access for incident inspection (security change) | infra-engineer, code-reviewer, human | Open |
| Runbook: EMR instance-controller restarts, reading KMS-encrypted EMR and Step Functions evidence | documentation-engineer | Open |
| 10K rerun with a new approval record | deploy-engineer, after human approval | After work order 22 is applied |
