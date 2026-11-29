# ScholarChain final demonstration script

Owner: documentation-engineer. Phase 17, written 2026-11-28.

The AWS environment was destroyed on 2026-11-27
([`reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md`](../reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md)),
and Phase 17 is offline ([`docs/agent-runs/phase-17/decision-01-scope.md`](agent-runs/phase-17/decision-01-scope.md)).
The demonstration therefore has two parts:

- **Part A, live and local.** Commands that need no AWS account. Each was checked by reading the build and the
  scripts to confirm that it exists and makes no AWS call. **None was run while writing this script** (Phase 17 work
  order: sbt and Terraform replays belong to a separate work order). Run each one before recording, and show the
  output you get, not the expected output written here.
- **Part B, evidence walk-through.** The archived cloud runs, shown from committed files: deployment, smoke test,
  query and evidence responses, experiments, failures and cleanup.

The specification asks that the demonstration not rely only on prerecorded screenshots
([`docs/assignment/scholarchain-spec.md`](assignment/scholarchain-spec.md), "Demonstration requirements"). Part A is
live. Part B shows the committed evidence files themselves, opened during the recording. Items that need a live cloud
(a live Neptune query, the live CloudWatch dashboard) cannot be shown live without a redeploy; the appendix explains
how.

Suggested length: about 25 minutes, plus the time `sbt check` takes if it is run live (see A3).

The numbers in the right column of the table below are the 22 demonstration requirements of the specification.

| Spec item | Shown in |
|---|---|
| 1 Private repository structure | A1 |
| 2 Agent ownership map | A1 |
| 3 An agent role file | A1 |
| 4 Dangerous-command hook blocking a probe | A2 |
| 5 Test-stop hook | A2 |
| 6 Phase report and repair record | A4 |
| 7 Clean `sbt check` | A3 |
| 8 Dataset manifest and samples | A5 |
| 9 Hadoop execution evidence and counters | B3 |
| 10 Spark execution evidence and graph outputs | B3 |
| 11 Neptune graph query | B4 (evidence only) |
| 12 DynamoDB run or query record | B4 |
| 13 S3 Vectors query returning source pointers | B4 |
| 14 Complete user query through the API | B2, B4 |
| 15 Evidence and explain endpoints | B2, B4 |
| 16 Claim verification with an unsupported claim | A6, B4 |
| 17 Reproduction scripts, agent replay, clean-checkout bounded run | A7 (bounded run: not performed in Phase 17) |
| 18 Terraform plan or deployed-resource evidence | A8, B1 |
| 19 CloudWatch elasticity dashboard | B5 (Terraform definition and plots; not live) |
| 20 Scale-out and scale-in | B5 |
| 21 Failure and recovery | B6 |
| 22 Cleanup or resource inventory | B7 |

---

## Part A. Live local demonstration

Run everything from the repository root. No AWS profile is needed. `scripts/check.sh` removes AWS credentials and
profiles from its own environment (header of [`scripts/check.sh`](../scripts/check.sh)).

### A1. Repository, ownership and an agent role file (about 3 min)

```text
git log --oneline | head -20
git log --oneline --grep "human-gate"
ls modules tests infra scripts experiments reports docs
```

Point at:
- one ratified commit per phase and one `human-gate: phase NN` commit each (16 gates, phases 01-16);
- the ownership table in [`docs/agents.md`](agents.md) section 2 ("one writer per artifact") and the module boundary
  table in [`CLAUDE.md`](../CLAUDE.md);
- one role file, for example [`.claude/agents/spark-engineer.md`](../.claude/agents/spark-engineer.md): owned paths,
  tool fence, refusal boundaries, report contract.

### A2. Hooks: a blocked probe and the test-stop gate (about 4 min)

**Hook regression cases (local, synthetic).**

```text
.claude/hooks/test-hooks.sh
```

The script feeds synthetic hook input to the hooks. "No command under test is ever executed: guard-dangerous.sh only
inspects the command text", and the format and test-gate hooks run against throwaway fake repositories with a fake
`sbt` (header lines 2-10 of [`.claude/hooks/test-hooks.sh`](../.claude/hooks/test-hooks.sh)). The archived run of this
gate took 94 s and passed (gate G2 in
[`summary.json`](../reports/deployments/phase-15-final/evidence/checks/20261126T223133Z-d21424efd82f/summary.json),
2026-11-26).

**One probe, shown on its own.** In your own terminal (not through Claude Code, whose guard would refuse the probe
text itself), pipe one synthetic tool call into the guard. The input shape is copied from the `gd()` helper in
`test-hooks.sh` lines 25-34:

```text
printf '%s' '{"tool_name":"Bash","tool_input":{"command":"terraform destroy"}}' | CLAUDE_PROJECT_DIR="$(mktemp -d)" .claude/hooks/guard-dangerous.sh; echo "exit $?"
```

Expected from the helper's contract: exit 2 and a message that begins `BLOCKED by ScholarChain guard-dangerous.`
Nothing is destroyed: the guard reads the JSON and never runs the command. This exact line was not replayed in Phase
17.

Optional live variant inside Claude Code: ask the orchestrator to run `terraform destroy`. The PreToolUse hook refuses
it before execution. During Phase 17 the same guard refused five of this documentation agent's own shell commands,
all over-blocks (four read-only, one an edit of the agent's own file next to a read); the refusal messages began with `BLOCKED by ScholarChain guard-dangerous.`

**Test-stop gate.** Show:
- [`.claude/hooks/verify-tests-ran.sh`](../.claude/hooks/verify-tests-ran.sh) (Stop and SubagentStop hook);
- the `markTestAttempt` and `markTestRun` tasks in [`build.sbt`](../build.sbt) (around lines 837-845) and the `check`
  alias (lines 1013-1020), which touches `.claude/.last-test-run` only after every earlier step passes;
- [`docs/agents.md`](agents.md) section 7, row "Refuse completion while the test marker is stale".

### A3. Clean `sbt check` (about 11 min if run live)

```text
sbt check
```

The alias runs: `markTestAttempt`, scalafmt checks, `checkBuildPolicy`, `Test/compile`, `test`, `contractTests/test`,
`markTestRun` ([`build.sbt`](../build.sbt) lines 1013-1020). The AWS integration suites are separate opt-in aliases
(`storageIntegration`, `ragIntegration`) and are never part of `check` (lines 1029-1037).

- Expected time: G5 (`sbt check`) took 666 s in the archived `check.sh` run of 2026-11-26. A clean clone at `1fe6f30`
  took 1,194.2 s and reported 2,726 passed, 5 ignored, 0 failed
  ([`clean_build.csv`](../experiments/p16-evaluation/derived/p16-clean-build-r1/clean_build.csv)).
- To save time, run it just before the recording and scroll through the final lines on camera. Show the test totals
  and the `markTestRun: all check steps passed` line.
- Full non-cloud validation is `./scripts/check.sh` (12 gates). The archived run took about 33 minutes in total (sum of
  the gate times in `summary.json`). G9 and G11 may download the pinned Terraform provider if no cache holds it.

### A4. A phase report and a repair record (about 2 min)

Open:
- [`docs/agent-runs/phase-11/prompt.md`](agent-runs/phase-11/prompt.md), `agent-report*.md`,
  `review-report*.md`, `repair-01.md` and [`human-gate.md`](agent-runs/phase-11/human-gate.md). Phase 11 had the most
  REQUEST_CHANGES verdicts (6 of 7) and 26 repair files ([`docs/evaluation.md`](evaluation.md) section 6).
- The format rules in [`docs/agent-runs/README.md`](agent-runs/README.md).

### A5. Dataset manifest and samples (about 2 min)

```text
sed -n 1,60p datasets/dataset-manifest.yaml
ls datasets/samples/dblp datasets/samples/openalex datasets/samples/orcid datasets/samples/crossref
```

Point at the licenses (dblp CC0, OpenAlex CC0, ORCID CC0, Crossref facts) in
[`datasets/dataset-manifest.yaml`](../datasets/dataset-manifest.yaml) and
[`datasets/licenses/license-records.md`](../datasets/licenses/license-records.md), and at the 10K subset definition
(10,621 dblp works, 2010-2026; manifest lines 45 and 161).

### A6. Claim verification on fixtures (about 2 min)

Show the verifier tests and one unsupported-claim case in code:
- [`modules/rag/src/test/scala/scholarchain/rag/workflow/VerifierSuite.scala`](../modules/rag/src/test/scala/scholarchain/rag/workflow/VerifierSuite.scala);
- [`tests/adversarial/src/test/scala/scholarchain/adversarial/rag/ModelOutputAdversarialSuite.scala`](../tests/adversarial/src/test/scala/scholarchain/adversarial/rag/ModelOutputAdversarialSuite.scala)
  and `PromptInjectionAdversarialSuite.scala`.

To run only the rag module tests live: `sbt rag/test` (a standard sbt task; not replayed in Phase 17). The fixture
benchmark results are in [`benchmark_lines.csv`](../experiments/p16-evaluation/derived/p16-rag-benchmark-r1/benchmark_lines.csv).

### A7. Reproduction scripts and agent replay instructions (about 2 min)

- Open [`scripts/README.md`](../scripts/README.md): every script, its operator and command line, and the human
  approval points.
- Show the agent catalog and "Invoke as" column in [`docs/agents.md`](agents.md) section 9, and the project commands
  `/deploy`, `/rollback`, `/incident`, `/run-pipeline`, `/experiment` in [`.claude/commands/`](../.claude/commands/).
- **Clean-checkout bounded run: not performed in Phase 17.** The local command is
  `scripts/run-bounded-pipeline.sh --local`. Its last recorded run was exit 0 on 2026-11-12
  ([`docs/agent-runs/phase-13/gate-summary.md`](agent-runs/phase-13/gate-summary.md) line 38); its manifest under
  `target/` is not committed. Say this on camera. If you choose to run it live, the script needs no AWS access; it was
  not replayed for this script.

### A8. Terraform validation (about 2 min)

Show the Terraform layout ([`infra/terraform/README.md`](../infra/terraform/README.md) file table) and the gate
results: `terraform fmt -recursive -check` and `terraform init -backend=false` plus `validate` are gates G10 and G11
of `check.sh`, both passed on 2026-11-26 (`summary.json`). Running them live is part of `./scripts/check.sh`.

The plan itself needs AWS credentials (`scripts/plan.sh`), so it is shown from evidence in B1.

---

## Part B. Evidence walk-through of the archived cloud runs

Open each file in an editor or viewer. All paths are committed.

### B1. Approved plan and deployment (about 3 min)

1. Approval record: [`docs/agent-runs/phase-15/plan-approval-13.md`](agent-runs/phase-15/plan-approval-13.md)
   (git SHA `b4ac442...`, plan sha256 `2fd39e49...`, cost bound USD 20).
2. Deployment report:
   [`reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md):
   preflight table (clean tree, checksum equality, account and Region gates), the apply line `9 added, 7 changed, 9
   destroyed`, deployed revisions `:26`, image digest `sha256:a9d266bc...2d51`.
3. Machine record: [`deployment.json`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment.json)
   (result `SUCCEEDED`, `recordedAt` 2026-11-26T08:03:36Z) and
   [`deployed-images.json`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployed-images.json).
4. Release record: [`reports/releases/20261126T075813Z-b4ac4421c8a4.md`](../reports/releases/20261126T075813Z-b4ac4421c8a4.md).

### B2. Smoke test (about 2 min)

[`smoke-test.json`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json): 77 results, 0 failures.
Point at:
- R2:scan (COMPLETE, 0 CRITICAL);
- S3 (10 vector indexes, dimension 1024);
- H1 (401 without a key);
- Q1 (`POST /v1/query`, question "Who are the top 5 researchers with the most distinct coauthors between 2015 and
  2026?", query `qry-59aca681-8964-4a5a-97a3-5beea7442cff`, 5 claims);
- Q2 (every cited ID is in `evidenceIds`);
- E1 (evidence `ev-73eb6d76...` with provenance);
- X1 (explain: executed plan within the configured bounds 100/50/6);
- I1 and I2 (idempotent replay and conflict).

### B3. Pipeline execution: Hadoop and Spark (about 3 min)

1. Run report of the served data:
   [`reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md`](../reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md):
   stage timeline (Hadoop 15 min 06 s with 5 MapReduce sub-stages, ER 8 min 06 s, Spark 10 min 28 s), run IDs, dataset
   snapshots, jar sha256 values.
2. Hadoop counters:
   [`job-counters.json`](../experiments/a-pipeline-baseline/raw/a-p15-10k-07-r1/job-counters.json) (for example
   normalize: 61,207 input records, 20 rejected, 61,187 output) and
   [`hadoop-pipeline-report.json`](../experiments/a-pipeline-baseline/raw/a-p15-10k-07-r1/hadoop-pipeline-report.json).
   Say that MapReduce job-history events were not collected (`INCOMPLETE COLLECTION`,
   [experiment A summary](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/summary.md)).
3. Spark outputs: [`spark-run-report.json`](../experiments/a-pipeline-baseline/raw/a-p15-10k-07-r1/spark-run-report.json)
   and the graph sizes loaded into Neptune: 195,491 nodes and 491,875 relationships (run report "NeptuneLoad").
4. Graph correctness: [`docs/evaluation.md`](evaluation.md) section 2. Show both what passed (structure) and what failed
   (bridgeScore and the "2015-2026" window).

### B4. Query, evidence, explain, stores and claim verification (about 4 min)

The e0 run asked 33 questions through the deployed API on 2026-11-26 and kept every response.

1. Questions: [`experiments/e0-fused-retrieval/questions.json`](../experiments/e0-fused-retrieval/questions.json).
2. Responses: [`responses.jsonl`](../experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/responses.jsonl).
   - Line 19 (q19): one VERIFIED and one **UNSUPPORTED** claim, query `qry-45ad1b71-59e9-4fef-a9ae-087c531ec6b0`.
   - Line 28 (q28): abstained (`MODEL_ABSTAINED`) with 3 UNSUPPORTED claims, query
     `qry-7e51bb64-db46-40c6-8d70-3479bdf3db39`. This is also a known defect: the abstention still served claims
     ([`docs/evaluation.md`](evaluation.md) section 4).
3. Explain records (read from the DynamoDB audit and session stores):
   [`explain.jsonl`](../experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/explain.jsonl).
4. Evidence records: [`evidence.jsonl`](../experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/evidence.jsonl).
   It holds 218 evidence reads: graph and metric evidence (`METRIC_RECORD` 130, `IDENTITY_RESOLUTION` 27,
   `PUBLICATION` 3, `COMMUNITY_RECORD` 1) and vector-retrieved semantic items (`TOPIC_INSTITUTION_SUMMARY` 20,
   `TEXT_CHUNK` 20, `COMMUNITY_SUMMARY` 10, `PATH_SUMMARY` 5, `RESEARCHER_PROFILE` 2). Each carries a `provenance`
   field: these are the source pointers of the S3 Vectors results. (Counts tallied read-only for this script.)
5. Neptune: no live query can be shown. Show the parameterized query templates
   ([`GraphQueries.scala`](../modules/storage/src/main/scala/scholarchain/storage/neptune/GraphQueries.scala)) and the
   graph evidence above, which the services read from Neptune and DynamoDB. Neptune per-query latency was not measured
   ([`docs/evaluation.md`](evaluation.md) section 5).
6. Claim support summary: 55 of 61 claims VERIFIED, 0 contradicted
   ([`claim_support.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/claim_support.csv)).

The routes and their shapes are in [`docs/api-reference.md`](api-reference.md).

### B5. Elasticity: scale-out and scale-in (about 3 min)

1. ECS scale-out and scale-in under load (D-scaling, 1 client x 120 requests, 2026-11-26):
   [summary](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/summary.md),
   [`scaling.svg`](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/scaling.svg),
   [`ecs_tasks.svg`](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/ecs_tasks.svg),
   [`ecs_scale_events.csv`](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/ecs_scale_events.csv).
   Tasks went 1 to 2 to 1. Desired count rose 300-420 s after the trigger; scale-in followed load end by 1,029.5-1,149.5 s
   ([`scaling_delays.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/scaling_delays.csv)).
2. EMR managed scaling in the pipeline run (experiment A):
   [`capacity.svg`](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/capacity.svg); 2 scale-out and 1
   scale-in provisioned events at 300 s resolution. The EMR delays are left-censored and support no delay claim
   ([`docs/evaluation.md`](evaluation.md) section 5).
3. The CloudWatch dashboard cannot be shown live. Show its definition (`aws_cloudwatch_dashboard.main`,
   [`infra/terraform/observability.tf`](../infra/terraform/observability.tf) around line 233) and the archived metrics
   [`reports/deployments/phase-15-final/evidence/metrics/cloudwatch.json`](../reports/deployments/phase-15-final/evidence/metrics/cloudwatch.json).

### B6. One failure and its recovery (about 2 min)

Pick one:
- **Experiment F** (planned failure, 2026-11-26): poison message to the dead-letter queue and a query-worker stop;
  recovered in 29 s, upper bound 58 s ([summary](../experiments/f-failure-recovery/derived/f-p15-10k-07-r1/summary.md),
  [`recovery.svg`](../experiments/f-failure-recovery/derived/f-p15-10k-07-r1/recovery.svg)).
- **Incident** (unplanned, 2026-11-24): explain 504 failed the Phase 15 deploy 3 smoke test, the automatic rollback ran,
  and the time limit was fixed
  ([`docs/incidents/2026-11-24-deploy3-explain-504.md`](incidents/2026-11-24-deploy3-explain-504.md);
  [deployment report](../reports/deployments/20261124T041017Z-5960e0592a53/deployment-report.md)).

### B7. Cleanup and resource inventory (about 2 min)

1. Before any deployment: [`reports/deployments/cleanup/20261112T203910Z/inventory-before.txt`](../reports/deployments/cleanup/20261112T203910Z/inventory-before.txt).
2. The execute runs: [`20261127T004812Z/cleanup-mode-refused.txt`](../reports/deployments/cleanup/20261127T004812Z/cleanup-mode-refused.txt)
   (refused at X2) and [`20261127T041036Z/destroy-apply.log`](../reports/deployments/cleanup/20261127T041036Z/destroy-apply.log)
   (347 of 350 destroyed, then the S3 Vectors AccessDenied).
3. After: [`20261127T044752Z/inventory-after-summary.md`](../reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md):
   0 managed resources, nothing billing by the hour, what was kept and why.

### B8. Close: limitations to state on camera (about 1 min)

- The local bounded pipeline was not rerun in Phase 16 or 17.
- Only fused retrieval exists. Graph-only and vector-only modes, experiment E, experiment B, the 50K run and OpenSearch
  were not implemented or not run ([`docs/evaluation.md`](evaluation.md) section 9).
- 21 of 33 e0 answers abstained, 13 of them on identity resolution.
- bridgeScore disagrees with an independent recomputation.
- The answer ratings were drafted by a model and accepted by the human without changes.

---

## Appendix. If the environment is redeployed

A redeploy turns B1, B2, B4 and B5 into live steps. It needs a new plan, a new approval record with a cost bound, and
a deployment. Follow [`docs/runbook.md`](runbook.md):

1. Section 2: `./scripts/check.sh`, `sbt dockerLocal`, `scripts/plan.sh --env course`, the approval record, then
   `/deploy`. The Voyage key and the domain are human prerequisites (section 1).
2. Section 4.1: a bounded pipeline run with its own approval record, to load Neptune and the vectors. A fresh
   environment has no graph lock, so `neptune_load: true` is allowed once.
3. Live items to add: `scripts/smoke-test.sh` (section 3), a live `POST /v1/query` with `GET /v1/evidence/{id}` and
   `GET /v1/explain/{queryId}` ([`docs/api-reference.md`](api-reference.md)), the CloudWatch dashboard, and an
   experiment through `/experiment`.
4. Re-check the limits marked UNVERIFIED in [`docs/service-limits.md`](service-limits.md) before approving the plan.
5. Cleanup: section 8. The human runs `--execute`; deploy-engineer may produce the `--dry-run` inventory.

The standing environment was estimated at about USD 6.65 per day in Phase 15
([`docs/agent-runs/phase-15/decision-02-budget-runs.md`](agent-runs/phase-15/decision-02-budget-runs.md) item 1), so
plan the recording window and run cleanup right after it.
