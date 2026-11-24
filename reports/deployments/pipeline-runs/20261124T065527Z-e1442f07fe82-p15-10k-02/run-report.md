# Bounded pipeline run p15-10k-02: FAILED at NameIndexLoad (exit 4, 1,961 NOT_ACCEPTED rejects over --max-rejects 0)

Operator: deploy-engineer. Machine evidence in this directory:

- `run-manifest.json` (bounded-pipeline-run-v5, sha256 727a8ea4c4379a3a9f8f9cdd55f69e2d987bcaeafe79477219f093655edbabb9), written by `scripts/run-bounded-pipeline.sh`.
- `script-output.log`, the script's complete stdout and stderr.

The EMR stages (Hadoop, entity resolution, Spark), RecordRunManifest and MetricsLoad all succeeded. **ER at 6g succeeded in 8 min 12 s.** The run failed at the next stage, NameIndexLoad, before it wrote anything to DynamoDB. EmbedEnqueue, EmbedWork and NeptuneLoad were not reached.

## Identity

| Field | Value |
|---|---|
| Run ID | p15-10k-02 |
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-e1442f07fe82-p15-10k-02` |
| Result | FAILED (script exit 70); the execution started 05:59:16Z and stopped 06:55:04Z (55 min 48 s) |
| Environment, account, Region | course, 577638354140, us-east-1 |
| Code version P | e1442f07fe8221a403562a0772d532f40be711ed (HEAD b79ca9ce0d47731919fa2652a839cc534c9926fd = P plus the approval record only) |
| Deployed image C | 72cd839d93e66489b1ddbe667f62278b0d6a063c (deploy 4; C..P has 14 paths, all under reports/ or docs/agent-runs/) |
| Approval record | docs/agent-runs/phase-15/pipeline-approval-p15-10k-02.md (expires 2026-11-26T12:00:00Z, cost bound USD 10, neptune_load true, approved_by Daniel) |
| Outputs file | reports/deployments/20261124T054107Z-72cd839d93e6/outputs.json, sha256 317dcc4211aae68dc290fffe3fffb20ab28f75e8053dac2aedf43a2af0d089ea |
| Configuration | infra/config/scholarchain-config-course.yaml, sha256 a01f5d0f1ae78b05c89dbac28d75659266d121132d41d7d4abece1d4103028bf (input 10k), key config/course/a01f5d0f.../scholarchain-config.yaml |
| Dataset snapshots | dblp 2026-10-03; orcid 2026-10-22; crossref 2026-11-23; openalex 2026-11-23 |
| Job jars (sha256) | hadoop 2f6588df38fcd8db9dbe5ab3b01808b3e5653806a31c54a38ce5dfec78b42cff; entity-resolution 586ba32926cb29a4a66538a9b6434bc3477e95c240b37929d4a567dd18f33590; spark-analytics dd974c602cec0159788ef15221b1a47fde94bc9c55a3ad80b18338e70f00319e. Uploaded to s3://scholarchain-course-artifacts-577638354140/releases/e1442f07fe8221a403562a0772d532f40be711ed/ |
| Pipeline task definitions | storage-loader:17, embed-enqueue:17, embed-work:17 |

## Preflight (all passed)

**Checked by deploy-engineer before the start.**

- `git status --porcelain` was empty, HEAD was b79ca9c, and HEAD^ was P.
- The outputs sha256 and the configuration sha256 matched the record and the deployed `pipeline_config`.
- Read-only AWS checks:
  - 0 RUNNING executions on scholarchain-course-pipeline.
  - Embedding queue and DLQ: 0 visible, 0 in flight, 0 delayed.
  - No EMR cluster in any active state.
  - Neptune `scholarchain-course-graph` was `available`, with writer scholarchain-course-graph-0.

**Script gates, all passed (see `script-output.log`).**

- Clean tree, and the record is bound to P.
- The outputs are bound to the record.
- run_id and the execution name were unused.
- The deployed configuration equals the committed one.
- C..P paths are limited to reports/ and docs/agent-runs/.
- NAT egress is present.
- enable_neptune is true.
- The account matches.
- The Neptune lock `neptune-graph/scholarchain-course-graph` CURRENT was absent (consistent read).
- **Jar provenance passed for all three jars:** each was built at P, clean, and newer than the commit and its build inputs.

## Stage timeline (UTC, 2026-11-24)

| Stage | Start | End | Duration | Outcome | Source |
|---|---|---|---|---|---|
| CreateCluster (j-074885233Q1MU7DSDLQR, emr-spark-8.1.0, m5.xlarge primary and m5.xlarge core, on-demand) | 05:59:16.7 | 06:04:46.0 (ready) | 5 min 29 s | OK | EMR DescribeCluster |
| HadoopStage (step s-02819241GNTLJRFW3629 `hadoop-normalize`) | 06:05:09.8 | 06:20:56.0 | 15 min 46 s (record 06:05:10-06:20:54, 15 min 44 s) | COMPLETED; record SUCCEEDED | ListSteps, hadoop.json |
| (gap: Step Functions adds the next step) | 06:20:56 | 06:24:07 | 3 min 11 s | | ListSteps |
| EntityResolutionStage (step s-0707454VD7MLS4NYVBM `entity-resolution`, `--jvm-max-heap 6g`) | 06:24:07.9 | 06:32:24.0 | **8 min 16 s** (record 06:24:08-06:32:20, 8 min 12 s) | COMPLETED; RUNNING record published 06:25:07, final record SUCCEEDED 06:32:23 | ListSteps, S3 LastModified, entity-resolution.json |
| SparkStage (step s-0822315DYLRQJK2YRDD `spark-graph-analytics`) | 06:33:26.1 | 06:44:00.3 | 10 min 34 s (record 10 min 32 s) | COMPLETED; record SUCCEEDED | ListSteps, spark.json |
| Cluster termination (normal path; USER_REQUEST by the state machine) | 06:44:00 | 06:48:33.6 | 4 min 33 s | TERMINATED; no manual termination | DescribeCluster |
| RecordRunManifest (ECS task 8a738d30f4b34855b35ad05ed7c916b1) | 06:48:48.9 (created) / 06:49:09.5 (started) | 06:49:38.6 | 29 s running, 50 s with provisioning; durationMs 4,460 | exit 0; MANIFEST for graph run run-8ee0249f... CREATED, contentHash sha256:52b8626f4107dfc5430c5ee91cbd3dc48608ca12e5510cd2b345cbd5582c8d72 | ECS DescribeTasks, CloudWatch Logs |
| MetricsLoad (ECS task 40730fbe59a943a7ab9b72cfba7c19f4) | 06:49:40.8 / 06:49:57.9 | 06:52:07.8 | 2 min 10 s running (2 min 27 s total); durationMs 103,096 | exit 0; 58,077 metric items and 2,400 ranking items created, 0 rejected; 60,482 store calls, 5 throttled retries | ECS, CloudWatch Logs |
| **NameIndexLoad** (ECS task d8f832840f484453926e36df43968201) | 06:52:09.9 / 06:52:31.6 | 06:54:04.7 | 1 min 33 s running (1 min 55 s total); durationMs 67,376 | **exit 4 FAILED**: 1,961 rejected (all NOT_ACCEPTED) > `--max-rejects 0`; `written: false` (no DynamoDB write) | ECS, CloudWatch Logs |
| EmbedEnqueue, EmbedWork, NeptuneLoad | | | | **Not reached** (only 3 pipeline ECS tasks ran) | ECS ListTasks |
| Execution end | | 06:55:04.4 | 55 min 48 s total | FAILED | ListExecutions |
| Run manifest recorded | | 06:55:30 | | | run-manifest.json |

## Failure evidence (for the owning agents)

**Failed stage:** NameIndexLoad. The command was:

`storage-loader name-index-load --er-run-id run-83b492995bd449aa724090e410a577742f77efd22f795fef0e3b85b6e137e3fa --er-run-dir s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-83b49299.../ --graph-run-id run-8ee0249f... --graph-run-dir s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-8ee0249f.../ --max-ids-per-list 100 --max-rejects 0`.

**Loader summary,** from CloudWatch Logs `/scholarchain/course/ecs/pipeline-storage-loader`, stream `pipeline/storage-loader/d8f832840f484453926e36df43968201`:

```
name-index-load: 1961 rejected records exceed --max-rejects 0 (codes NOT_ACCEPTED); see s3://scholarchain-course-reports-577638354140/reports/storage-load/run=run-83b492995bd449aa724090e410a577742f77efd22f795fef0e3b85b6e137e3fa/rejects/dynamodb-researcher-name-index.jsonl
{"command":"name-index-load","status":"FAILED","exitCode":4,"loaded":0,"skipped":0,"rejected":1961,"durationMs":67376,
 "details":{"candidatesBuilt":40672,"markersBuilt":1963,"erPolicyVersion":"er-policy-v2","written":false,"rejectCodes":{"NOT_ACCEPTED":1961}}}
```

**Meaning,** from reading `modules/storage/src/main/scala/scholarchain/storage/loaders/ResearcherNameIndexLoader.scala`, lines 123-126 and 612-618:

- A researcher is indexed only when every one of its assignment decisions is ACCEPTED.
- A researcher with any CONFLICT, REJECTED or UNRESOLVED assignment becomes a NOT_ACCEPTED reject. It also gets a marker.
- Exit 4 (`ExitCodes.Input`, LoaderCli.scala) refuses before the first DynamoDB write when the rejects exceed `--max-rejects`.

**Why this happened on this input:**

- The real 10K data produced 1,961 such researchers. Every earlier passing run used samples (p14-sample-08 and before).
- The state machine passes `--max-rejects 0` to name-index-load.

**Interpretation (UNVERIFIED):** this looks like a policy and configuration mismatch, not a transient fault. Rerunning unchanged would fail the same way. Possible owners:

- infra-engineer: the `--max-rejects` value in the state machine.
- storage-engineer: whether NOT_ACCEPTED exclusions, which already get markers, should count against `--max-rejects`.
- entity-resolution-engineer: why 1,961 researchers have non-ACCEPTED assignments with `--adjudicator none`.

The human decides.

**Rejects report:** s3://scholarchain-course-reports-577638354140/reports/storage-load/run=run-83b49299.../rejects/dynamodb-researcher-name-index.jsonl (753,024 B, 06:53:40Z). It is KMS-encrypted and was not read.

**Execution history:** not read. Step Functions history is encrypted with KMS key d1e38f78-5340-4ce6-8d89-8f409c292bf8, and per the work order the state machine is not inspected.

## Decision-08 and count fields

- **EmbedEnqueue duration against the 900 s bound: not measured.** EmbedEnqueue was not reached, so the 900 s estimate is still unverified before the 50K run.

| Count | Value | Source |
|---|---|---|
| Mentions | 139,941 | ER stage record (memoryPreflight and resources) |
| ER match candidates | 842,092 | ER stage record |
| Researchers | not observed directly. The name index built 40,672 candidates and 1,963 markers (1,961 NOT_ACCEPTED + 2 other exclusions), which implies at least 42,633 decoded researchers (UNVERIFIED inference) | NameIndexLoad summary |
| Researcher metric items / ranking items | 58,077 / 2,400 (loaded) | MetricsLoad summary |
| Works, coauthor edges | not observed. The counts are in the Spark `graph-analytics-manifest.json` (68,256 B, KMS-encrypted, not read). Output sizes: coauthor-edges 7 objects, 45,380,652 B; graph-edges 13 objects, 98,947,682 B; graph-nodes 13 objects, 19,484,037 B | S3 listing |
| Units generated / vectors embedded | 0 / 0 against the 9,250 target and the 10,000 hard bound (embedding stages not reached) | ECS ListTasks |

## ER evidence for the 50K sizing

Everything below is from the final ER stage record, embedded in run-manifest.json. The RUNNING version of the record (06:25:07) was overwritten by the final record (06:32:23). It is KMS-encrypted, and this run did not capture it.

- **Memory preflight:** `er-memory-preflight-v1: candidates=842092 mentions=139941 liveFloor=2.66 GiB recommendedXmx=4.00 GiB maxHeap=6.00 GiB verdict=OK`.
- **Resources:** `readMs=84679 resolveMs=219042 writeMs=88347 maxHeapBytes=6442450944`. That is 6 min 32 s of the 8 min 12 s stage; the rest is input copy and publish.
- **JVM:** /usr/lib/jvm/jre-17, Java 17, class version 61; `jvmMaxHeap` 6g.
- **Duration:** stage record 8 min 12 s (06:24:08-06:32:20); EMR step 8 min 16 s.
- **Peak job-tree RSS and minimum MemAvailable: not observed.** The memory samples and GC log are in the ER step stdout, which is KMS-encrypted. Keys for the human to read:
  - s3://scholarchain-course-logs-577638354140/logs/emr/j-074885233Q1MU7DSDLQR/steps/s-0707454VD7MLS4NYVBM/stdout.gz (7,963 B)
  - .../stderr.gz (228 B), .../controller.gz (1,344 B), .../syslog.gz (170 B)
- **ER outputs** (s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-83b49299.../):

  | Directory | Objects | Bytes |
  |---|---|---|
  | decisions | 9 | 1,498,771,174 |
  | pair-decisions | 2 | 1,686,699,205 |
  | assignments | 2 | 216,975,198 |
  | researchers | 2 | 32,616,960 |
  | rejects | 3 | 0 |
  | adjudication | 2 | 0 |

Other step logs (not read):

- Hadoop: logs/emr/j-074885233Q1MU7DSDLQR/steps/s-02819241GNTLJRFW3629/ (stdout.gz 1,489 B).
- Spark: logs/emr/j-074885233Q1MU7DSDLQR/steps/s-0822315DYLRQJK2YRDD/ (stderr.gz 599,068 B, stdout.gz 8,808 B).

## Stage run IDs and output locations

| Stage | Run ID | Output |
|---|---|---|
| Hadoop | run-a2e933f5e66cb47984c1dd8c3957eca1a0f706dbd3f85f1a4dcd8906e587cb28 (YARN application_1795500216463_0001-0005; sub-stages normalize, identifiers, blocking, candidates, teams all RAN) | s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-a2e933f5.../snapshot=crossref-2026-11-23_dblp-2026-10-03_openalex-2026-11-23_orcid-2026-10-22 |
| Entity resolution | run-83b492995bd449aa724090e410a577742f77efd22f795fef0e3b85b6e137e3fa (policy er-policy-v2) | s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-83b49299.../ |
| Spark | run-8ee0249f4e89f74a1b5c5eb4d20732c387afc7ede866c5bb5e61ade5c2bece6a | s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-8ee0249f.../ |
| Stage records | | s3://scholarchain-course-reports-577638354140/reports/pipeline/run-e1442f07fe82-p15-10k-02/ (hadoop.json, entity-resolution.json, spark.json) |

## Neptune, DLQ, alarms

- **Neptune load: not reached.** No neptune-load task ran. The lock was absent before the start and the loader never ran, so the cluster should still hold no graph run (UNVERIFIED after the run: the ArtifactRegistry item was not re-read). Rejected Neptune records: none, because no load ran.
- **Embedding queue:** 0 visible, 0 in flight after the failure. **Embedding DLQ:** 0 visible, 0 in flight.
- **Alarms in ALARM after the failure:**
  - `scholarchain-course-pipeline-failed` (06:56:37Z): expected for this failure.
  - `scholarchain-course-dynamodb-write-throttles` (06:53:49Z). Probably MetricsLoad's 5 throttled writes, 06:50-06:52; NameIndexLoad wrote nothing. The attribution is UNVERIFIED.
  - The two query-api target-tracking AlarmLow scale-in alarms (since 2026-11-23T22:48Z and 2026-11-24T06:04Z), idle signals.

## Cost estimate (against USD 10)

- **EMR:** 7 m5.xlarge on-demand instances over the cluster's life, totalling about 147 instance-minutes, about 2.45 instance-hours:
  - the primary, 49 min;
  - the initial core node, 25 min;
  - five managed-scaling core nodes, 16 + 40 + 5 + 8.5 + 4.5 min.

  At about USD 0.24/h (EC2 0.192 plus EMR 0.048, us-east-1 list price), that is **about USD 0.59**, plus cents of EBS. NormalizedInstanceHours reports 56; it is a rounded normalized figure, not a billing figure.
- **Fargate:** 3 short storage-loader tasks, about 5 task-minutes in total, under USD 0.05.
- **DynamoDB:** about 60,500 on-demand writes from MetricsLoad, about USD 0.08.
- **Not incurred:** Bedrock, S3 Vectors and the Neptune bulk load, USD 0 (not reached).
- **Total attributable to this run: about USD 0.70, under USD 1, within the USD 10 bound.** Standing deployment costs are not attributed.

## Consequences and state left behind

**The approval record p15-10k-02 is consumed.** The execution name run-e1442f07fe82-p15-10k-02 cannot be reused, and this manifest records the run_id. Commit this directory before any later run.

**Partial outputs remain. No cleanup or repair was done.**

- S3: the Hadoop, ER and Spark run directories above, the release jars under releases/e1442f07.../, and the three stage records.
- Run ledger: a MANIFEST item for graph run run-8ee0249f... (RecordRunManifest, CREATED).
- ResearcherMetricCache: 58,077 metric items and 2,400 ranking items for graph run run-8ee0249f... (MetricsLoad).
- EntityLinkCache: nothing from NameIndexLoad (`written: false`).

**Open question for the human (UNVERIFIED):** whether the query services read the ranking or metric items of this graph run, whose pipeline did not complete.

Evidence archive: not created. Neither the approval record nor the work order approves scripts/archive-evidence.sh for this run.
