# Phase 15 agent report 123: experiment-engineer, experiment A run a-p15-10k-07-r1 (work order 106, prompt-only; SUCCEEDED with 5 collection errors)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- **Before the run:**
  - the tree was clean at HEAD cf9b9c9, which holds only experiment-approval-a-p15-10k-07-r1.md;
  - its parent is git_sha a0a1ea7;
  - the manifest (e868084c…), outputs.json (deploy 12, 1a5c22d1…) and pipeline run-manifest (6f7674d2…) hashes match the record.
- **After the run:**
  - raw/a-p15-10k-07-r1/run-record.json sha256 ffa4e581c1492daa920a7a64d7735b9817158465e1c01b3ab30590c37fcbc373;
  - derived/a-p15-10k-07-r1/summary.md sha256 14070fbea5436dc9756fd3b4f9fbc50f53a983ef9f2bc5b67c048a744c92ce6c;
  - summary.md line 7 and its burstProjection table read allConditionsMet False;
  - only the two new untracked A directories are present.

STATUS: COMPLETE
OWNER: experiment-engineer

## Run
- **Command:** run once, as a single tool call: `scripts/run-experiment.sh --manifest experiments/a-pipeline-baseline/manifest.json --approval-record docs/agent-runs/phase-15/experiment-approval-a-p15-10k-07-r1.md --outputs-file reports/deployments/20261126T035850Z-7a29e243067c/outputs.json --pipeline-run-manifest reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json`.
- **Result:** exit 0, `RESULT PASS … collectionErrors=5`. Collection ran 2026-11-26T16:16:07Z-16:16:35Z.
- **Derive:** derive.py v11 (sha256 1c244bc1…6874); the re-derive was byte-identical.
- **Principal:** the IAM user `ScholarChain` (decision-17 fallback). The human chose not to apply the experiment_operator ListBootstrapActions grant.
- **Cost:** under USD 0.01 (read-only), against the 0.25 bound.

## Measured: pipeline run p15-10k-07 (SUCCEEDED, 4,875.0 s, 24 states, 0 failures)
| Stage | State s | EMR step s |
|---|---|---|
| CreateCluster | 260.17 | |
| HadoopStage | 1132.49 | 906.24 |
| EntityResolutionStage | 531.23 | 486.12 |
| SparkStage | 833.35 | 628.20 |
| TerminateCluster | 59.45 | |
| RecordRunManifest | 50.87 | |
| MetricsLoad | 157.23 | |
| NameIndexLoad | 208.27 | |
| EmbedEnqueue | 721.51 | |
| EmbedWork | 64.56 | |
| NeptuneLoad | 855.30 | |

- **EMR:**
  - managed scaling 1-3; core/task count went 1→3→1→3→1→3→2→0;
  - 8 instances in total, at most 3 core at once; maxContainerPending 85;
  - estimated cost USD 0.5709 (2.38 instance-hours; EBS excluded).
- **Hadoop:**
  - normalize 61,207 in, 61,187 accepted;
  - blocking produced 1,209,155 candidate drafts and 842,092 candidates;
  - 139,941 mentions; 30,222 works; 137,697 team pairs; largest block 975.
- **Spark:** 17 datasets, 1,549,306 records. Graph nodes 195,491; edges 491,875; coauthor edges 242,251; communities 8,211; components 3,188; integrity violations 17,126.
- **ER:** heap 6 GiB; resolveMs 226,851; preflight recommends 5.35 GiB, verdict OK.
- **Neptune:** CPU max 98.85% (during NeptuneLoad), mean 16.34%; 0 errors. Query latency is not published.

## burstProjection (the 50K decision input)
- **ER at 5x:**
  - linear: 4,210,460 candidates and 699,705 mentions need **26.74 GiB** against the 12 GiB burst heap. INSUFFICIENT.
  - quadratic sensitivity: 103.21 GiB. INSUFFICIENT.
- **Export:** 5 × 1,065,082 = **5,325,410** records against the 2,500,000 limit. Does not fit.
- **ER duration projection:** 2,430.6 s linear, 12,153 s quadratic.
- **allConditionsMet: false.**

## Limitations
- **Collection errors (5):** none of the five MapReduce jhist files (normalize, identifiers, blocking, candidates, teams) gave a job-level event. MapReduce task counts, shuffle bytes and job totals are therefore missing (totalsComplete false). Stage counters come from hadoop-pipeline-report.json instead. The agent suspects a runner jhist-reader format mismatch (owner infra-engineer). This is not a pipeline failure.
- Spark task and shuffle data are not collected: no source outlives the transient cluster.
- The CloudWatch period is 300 s.
- The EMR cost is a list-price estimate.
- The INSTANCE_FAILURE codes at cluster end look like termination labelling. Unverified.
