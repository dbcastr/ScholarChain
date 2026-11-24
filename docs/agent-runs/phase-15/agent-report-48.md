# Phase 15 agent report 48: incident-responder, diagnosis of the p15-10k-01 ER step failure

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report. The human instruction was "Send incident responder to help me troubleshoot". The work order was sent in the prompt only: strictly read-only, no recovery, writes limited to docs/incidents/**.
- Full report: docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md (INC-20261124-p15-10k-01, 10 sections). The manual reads are in section 9.

STATUS: COMPLETE. The diagnosis is done. The root cause is probable but not confirmed, because the decisive logs are KMS-encrypted.
OWNER: incident-responder

## Root cause (ranked)
- **H1, most likely (UNVERIFIED).** The EMR primary node (m5.xlarge, 16 GiB) ran out of memory while ResolveCli ran with -Xmx10g. The step's processes were killed before scholarchain-stage.sh could write its FAILED record. Evidence:
  - VERIFIED: no ER stage record exists, although every handled failure path writes one.
  - VERIFIED: stdout.gz was last uploaded at 00:53:16, before the failure, while stderr and controller were uploaded at 00:58:21.
  - VERIFIED that the file exists, content unread: a new primary console log appeared at 00:57.
  - VERIFIED: primary CPU averaged 75% and peaked at 99.8% at 00:55, which looks like GC or memory-reclaim thrash for a single-threaded resolver.
  - VERIFIED: the Hadoop export is 2.33 GB against 0.71 MB for p14-sample-08; candidates are 982 MB, about 9,240x.
  - VERIFIED config: er_heap_headroom_gib = 4 for at least 8 primary daemon JVMs. The figure was never measured.
- **H2:** a Java heap OutOfMemoryError inside ResolveCli. Possibly the first half of H1.
- **H3:** a data-dependent exception. Unlikely.
- **H4:** the record publish failed. Contradicted by the evidence.
- **Ruled out (VERIFIED):**
  - step arguments: DescribeStep matches workflow.tf;
  - classpath and input path: the Hadoop output is complete (111 objects, _SUCCESS markers, graph-export-manifest.json);
  - the state machine and the timeout (60 min).
- **The 7-minute gap (VERIFIED via CloudTrail):** TerminateJobFlows was called at 01:03:12, 5 min 32 s after the step failed. The delay is probably addStep.sync polling latency (UNVERIFIED). It is not a cause.

## Data integrity
- Hadoop output intact; no partial ER output (curated/entity-resolution holds only the Phase 14 runs).
- Spark, the vector store, DynamoDB and Neptune were not reached. No repair is needed.

## Recommended fixes
1. infra-engineer (primary): EMR primary memory sizing in Terraform. Candidates are r5.xlarge (32 GiB) or larger, an ER heap sized from the measured preflight, and a measured headroom. Re-assess the 50K plan (decision-08 (a)). This is an expensive scale change and needs human cost approval.
2. infra-engineer: harden scholarchain-stage.sh with -XX:+ExitOnOutOfMemoryError, a RUNNING record before the JVM starts, and optionally an EXIT trap.
3. infra-engineer, code-reviewer and the human (a security change): decide how incident inspection reads logs and history encrypted with KMS key d1e38f78. Either a scoped kms:Decrypt grant, or a documented procedure where the human runs the reads.
4. entity-resolution-engineer (secondary): re-measure the er-memory-preflight-v1 coefficients on the real 10K export, and decide whether a streaming resolver is needed before 50K.

## Rerun impact
- Fix 1 alone changes Terraform variables only. It needs a new P', plan.sh, plan and cost approval, a deploy, and a new pipeline approval record with a new run_id.
- Fix 2 needs new P artifacts; fix 4 needs new jars.
- Any new P reruns the Hadoop stage (about 16 min).

## Agent notes
- Guard refusals were not retried as variants: a missing `import json`, a `__name__` attribute, and a Bash `ls`/`grep` naming docs/agent-runs.
- S3 GetObject on the step logs and EMR GetManagedScalingPolicy were denied by IAM/KMS.
- RISK: about 40% primary CPU after the step ended (01:00-01:05) is unexplained, possibly an orphaned ResolveCli. Manual read 6 (jstack) checks this.

MANUAL ACTION REQUIRED: the human runs the read-only commands in incident report section 9, with a profile that can decrypt KMS key d1e38f78: stderr, controller and stdout of the step; the primary console log at 00:57; instance-state logs; jstack; the Hadoop counters; the Step Functions execution history.

NEXT GATE: the human's manual reads confirm or refute H1. The orchestrator then routes fixes 1-2 to infra-engineer, and fix 4 to entity-resolution-engineer if needed. Human cost approval for the scale change; human decision on fix 3.
