# Bounded pipeline run p15-10k-01: FAILED at the entity-resolution stage

Operator: deploy-engineer. Machine evidence: `run-manifest.json` (bounded-pipeline-run-v5) in this directory, written by `scripts/run-bounded-pipeline.sh`.

## Identity

| Field | Value |
|---|---|
| Run ID | p15-10k-01 |
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-0cf78956af9b-p15-10k-01` |
| Result | FAILED (script exit 70) |
| Environment, account, Region | course, 577638354140, us-east-1 |
| Code version P | 0cf78956af9b5c4ae8c2dde8d344f617de0d9b62 (HEAD 6b77e8d89714cba1b43a1e767726c64bebd643bf = P plus the approval record only) |
| Deployed image C | f8b4c9315562a4cf66d093554180d92b13119f71 (deploy 2; C..P has 13 paths, all under reports/ or docs/agent-runs/) |
| Approval record | docs/agent-runs/phase-15/pipeline-approval-p15-10k-01.md (expires 2026-11-26T12:00:00Z, cost bound USD 10, neptune_load true) |
| Outputs file | reports/deployments/20261124T000249Z-f8b4c9315562/outputs.json, sha256 baec7730afbe1b7571a9caa8cc1b60fccdec2ab00d058e1c19f20f717b185f2b |
| Configuration | infra/config/scholarchain-config-course.yaml, sha256 d6b42464b01cce917876d468de938a0151b9e5c6c13e932cc6446eda4816bb39 (input 10k), key config/course/d6b42464.../scholarchain-config.yaml |
| Dataset snapshots | dblp 2026-10-03; orcid 2026-10-22; crossref 2026-11-23; openalex 2026-11-23 (subset dblp-subset-v2, tier subset-v2-10k) |
| Job jars (sha256) | hadoop 255a5127adc7e67c369624fc0b41b9bb42738e747b586ffffd209fb9502e6223; entity-resolution 5bb9e9f2c6329418240cd06d2a7f49328a2c97ec258af2ee075214f7690dac66; spark-analytics e6a3dd94424f8cd6f33355eee2e9cc0bc40a8f7e68850f6aad467df1e891b409; uploaded to s3://scholarchain-course-artifacts-577638354140/releases/0cf78956af9b5c4ae8c2dde8d344f617de0d9b62/ |

## Preflight (all passed)

The tree was clean. The approval record was bound to P. The outputs checksum, Region, account (caller, record and outputs), and configuration checksum all matched. run_id was unused, the execution name was unused, NAT egress was present, enable_neptune was true, and the Neptune lock item `neptune-graph/scholarchain-course-graph` CURRENT was absent (the script read it with consistent read). Jar provenance checks passed for P. Read-only checks before the start: no RUNNING execution on scholarchain-course-pipeline, embedding queue and DLQ at 0, no active EMR cluster, Neptune cluster `available`.

## Stage timeline (UTC, 2026-11-24)

| Stage | Start | End | Duration | Outcome | Source |
|---|---|---|---|---|---|
| Execution start | 00:25:56 | | | | run manifest |
| CreateCluster (j-020841118FHF2H3D1AKQ, m5.xlarge primary and 1 m5.xlarge core, on-demand) | 00:25:56 | 00:30:44 (ready) | 4 min 48 s | OK | EMR DescribeCluster |
| HadoopStage (EMR step hadoop-normalize) | 00:30:52 | 00:46:34 | 15 min 42 s | COMPLETED; stage record SUCCEEDED (00:30:53-00:46:32) | EMR DescribeStep, hadoop.json |
| EntityResolutionStage (EMR step entity-resolution, s-02486453MOD7AHJ4ES32) | 00:49:25 | 00:57:40 | 8 min 15 s | **FAILED**; no stage record written; EMR gives no FailureDetails | EMR DescribeStep |
| TerminateAfterFailure (cluster terminated, USER_REQUEST by the state machine) | | 01:04:43 | | Cluster TERMINATED via the normal failure path; no manual termination | EMR DescribeCluster |
| SparkStage, RecordRunManifest, MetricsLoad, NameIndexLoad, EmbedEnqueue, EmbedWork, NeptuneLoad | | | | **Not reached** | no stage records; no ECS tasks started by Step Functions |
| Execution end (seen FAILED by the script) | | by 01:05:17 | about 39 min | FAILED | script output; manifest recordedAt 01:05:20 |

Hadoop sub-stages (all RAN, verified by this execution): normalize, identifiers, blocking, candidates, teams (YARN application_1795480207829_0001 to _0005). The Hadoop run ID is run-986dfd900a81fade8b8f936312f9a7ebbfef058d6fbb59d255a9556af9c7487f. Output: s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-986dfd900a81fade8b8f936312f9a7ebbfef058d6fbb59d255a9556af9c7487f/snapshot=crossref-2026-11-23_dblp-2026-10-03_openalex-2026-11-23_orcid-2026-10-22. The stage record carries no counters, and the YARN verification marker (s3://scholarchain-course-reports-577638354140/reports/pipeline/hadoop-runs/run-986dfd90....json) was not read.

There is an unexplained gap of about 7 minutes between the ER step failing (00:57:40) and the cluster ending (01:04:43). The execution history is encrypted with the KMS key d1e38f78-5340-4ce6-8d89-8f409c292bf8, and the read-only inspection principal cannot decrypt it, so the Step Functions error and cause were not observed.

## Failure evidence (for the owning agent)

- Failed stage: **EntityResolutionStage** (EMR step `entity-resolution`).
- Step logs (not read; their bodies were not inspected in this run): s3://scholarchain-course-logs-577638354140/logs/emr/j-020841118FHF2H3D1AKQ/steps/s-02486453MOD7AHJ4ES32/ holds controller.gz (1338 B), stdout.gz (560 B), stderr.gz (174 B), and syslog.gz (140 B). The YARN container logs for the ER step, if any, are under logs/emr/j-020841118FHF2H3D1AKQ/.
- Execution history: Step Functions GetExecutionHistory with a principal that holds kms:Decrypt on the key above.

## Required decision-08 and count fields

- EmbedEnqueue duration against the 900 s bound: **not measured**. EmbedEnqueue never ran, so the 900 s estimate is still unverified before the 50K run.
- Works, mentions, researchers, edges, units generated, embedded vectors: **not produced**. The run stopped before ER, Spark, and the embedding stages. Embedded vectors: 0 of the 9,250 target (hard bound 10,000).
- Neptune load: **not reached**. The graph lock was absent before the start and NeptuneLoad never ran, so the lock should still be free. Not re-verified after the failure, because the read-only principal cannot decrypt the ArtifactRegistry table. Rejected records: none reported (no loader ran).
- Embedding queue: 0 visible, 0 in flight. Embedding DLQ: 0 visible, 0 in flight (after the failure).
- Alarms in ALARM after the failure: only the two query-api target-tracking AlarmLow alarms (scale-in signals at idle; one since 2026-11-23T22:48Z, one since 2026-11-24T00:26Z). No pipeline, DLQ, or Neptune alarm.

## Cost estimate (against USD 10)

- EMR: 2 m5.xlarge on-demand for about 39 min (00:25:56-01:04:43), about 1.3 instance-hours at about USD 0.24/h (EC2 0.192 plus EMR 0.048, us-east-1 list price) ≈ **USD 0.31**, plus EBS gp3 for the same period (cents). NormalizedInstanceHours reports 32, which is a rounded normalized figure, not a billing figure.
- Fargate, Bedrock, S3 Vectors, Neptune bulk load: USD 0 (not reached).
- Total attributable to this run: **about USD 0.35, under USD 1**, far within the USD 10 bound. Standing deployment costs (NAT, Neptune instance, services) are not attributed to the run.

## Consequences

- The approval record p15-10k-01 is consumed. The execution name run-0cf78956af9b-p15-10k-01 cannot be reused, and the run manifest records the run_id. A re-run needs a new record (new run_id), and if code changes, a new P, new jars, and possibly a new deployment.
- Commit this directory (run-manifest.json, run-report.md) before any later run.
- Partial outputs remain in S3: the Hadoop run directory above, the release jars, and the hadoop.json stage record. No cleanup or repair was done.
- Evidence archive: not created. Neither the approval record nor the work order approves scripts/archive-evidence.sh for this run.
