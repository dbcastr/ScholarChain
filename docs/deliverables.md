# ScholarChain deliverable index

Owner: documentation-engineer (Phase 17). This index maps every deliverable the course
specification asks for ([`docs/assignment/scholarchain-spec.md`](assignment/scholarchain-spec.md))
to repository paths, and says plainly where a deliverable is missing, partial or not performed.
It covers the "Required deliverables" table (D01-D20), the Phase 17 documentation list, the
"Required factory artifacts", the per-phase agent evidence, the README requirements, the test
inventory, the incident and cleanup requirements, and the final-gate items.

Status words: **present**, **partial** (present with a stated gap), **missing**, **not performed**
(an activity that did not happen), **pending** (not yet done at the time of this revision).

## 1. Required deliverables D01-D20

| ID | Deliverable | Status | Where |
|---|---|---|---|
| D01 | Private Git repository (source, history, tags, instructor access) | partial | This repository and its history. Tags and instructor access are human actions outside the repository; no agent may tag (guard rule) |
| D02 | Agentic constitution | present | [`CLAUDE.md`](../CLAUDE.md), [`docs/agents.md`](agents.md), [`.claude/agents/`](../.claude/agents/) (18 files), [`.claude/settings.json`](../.claude/settings.json), [`.claude/hooks/`](../.claude/hooks/), [`.claude/commands/`](../.claude/commands/), [`.mcp.json`](../.mcp.json). Tool versions: [`project/Versions.scala`](../project/Versions.scala), [`infra/terraform/versions.tf`](../infra/terraform/versions.tf), `.mcp.json` pins (described in `docs/agents.md` section 8). Agent invocation: `docs/agents.md` section 9 |
| D03 | Agent run evidence | present for phases 01-16; Phase 17 in progress | [`docs/agent-runs/`](agent-runs/) (section 4 below) |
| D04 | Deterministic build | present | [`build.sbt`](../build.sbt), [`project/`](../project/), [`.scalafmt.conf`](../.scalafmt.conf); `sbt clean check` passed in a clean clone of 7533bfb in Phase 17 ([`test-report.md`](agent-runs/phase-17/test-report.md); README, "Build and test") |
| D05 | Dataset package | present | [`datasets/dataset-manifest.yaml`](../datasets/dataset-manifest.yaml), [`datasets/schemas/`](../datasets/schemas/), [`datasets/samples/`](../datasets/samples/) (each sample with a `.provenance.yaml` sidecar holding its sha256), [`datasets/licenses/license-records.md`](../datasets/licenses/license-records.md), [`datasets/scripts/`](../datasets/scripts/) (bounded fetch, subset, validate), [`datasets/subsets/subset-v2/`](../datasets/subsets/subset-v2/) (course-run return set), [`datasets/README.md`](../datasets/README.md) |
| D06 | Hadoop package | present | [`modules/hadoop/`](../modules/hadoop/) (jobs, tests, configs, local raw zone); job contracts in [`docs/data-lineage.md`](data-lineage.md) section 4; run script `scripts/run-bounded-pipeline.sh`; EMR stage script [`infra/emr/steps/scholarchain-stage.sh`](../infra/emr/steps/scholarchain-stage.sh) |
| D07 | Entity-resolution package | partial | [`modules/entity-resolution/`](../modules/entity-resolution/) (features, policy, thresholds, adjudication request and response schemas, prompt, evaluation harness), gold set [`modules/entity-resolution/gold/`](../modules/entity-resolution/gold/), evaluation [`docs/evaluation.md`](evaluation.md) section 1 and [`experiments/p16-er-gold/`](../experiments/p16-er-gold/). Gap: no model-backed LLM adjudicator; course runs used `adjudicator: none` |
| D08 | Spark package | present | [`modules/spark/`](../modules/spark/), [`tests/spark-adversarial/`](../tests/spark-adversarial/) (known graphs); output schemas in [`docs/data-lineage.md`](data-lineage.md) section 6; bounded run results in the p15-10k-07 run manifest and [`docs/evaluation.md`](evaluation.md) section 2 |
| D09 | Storage package | present (OpenSearch optional, not implemented) | [`modules/storage/`](../modules/storage/): S3, Neptune, DynamoDB, S3 Vectors and SQS adapters and loaders. No OpenSearch adapter ([`docs/architecture.md`](architecture.md) section 7) |
| D10 | Runtime collaboration-analysis package | present | [`modules/rag/`](../modules/rag/) (planning, retrieval, fusion, synthesis, verification, tests), [`prompts/`](../prompts/) (versioned prompts and output schemas) |
| D11 | Microservices package | present | [`modules/services/`](../modules/services/); API reference [`docs/api-reference.md`](api-reference.md); frozen wire examples [`modules/services/src/test/resources/scholarchain/services/wire/`](../modules/services/src/test/resources/scholarchain/services/wire/). No OpenAPI document |
| D12 | Terraform package | present | [`infra/terraform/`](../infra/terraform/), environment values [`infra/terraform/environments/`](../infra/terraform/environments/), deployment configuration [`infra/config/`](../infra/config/). Validation: `terraform fmt -check` and `validate` replayed in Phase 17. Plans: checksums in the deployment reports and the archived review plans [`reports/deployments/phase-13-plan/evidence/`](../reports/deployments/phase-13-plan/evidence/). Security scan: the last recorded full-configuration checkov run is 810 passed, 0 failed, 30 skipped, in [`docs/agent-runs/phase-15/agent-report-102.md`](agent-runs/phase-15/agent-report-102.md) (Phase 15, committed 2026-11-25 in 5b8bf8e). The later `iam.tf` grant was scanned on that file only: 283 passed, 0 failed ([`agent-report-119.md`](agent-runs/phase-15/agent-report-119.md)). An earlier full run, 809 passed, 0 failed, 29 skipped on 2026-11-20 ([`gate-summary.md`](agent-runs/phase-15/gate-summary.md)), is superseded. Not replayed in Phase 17 |
| D13 | Reproducibility automation | present (CI optional, none) | [`scripts/`](../scripts/) (`check.sh`, `package.sh`, `plan.sh`, `deploy.sh`, `smoke-test.sh`, `rollback.sh`, `run-bounded-pipeline.sh`, `run-experiment.sh`, `archive-evidence.sh`, `cleanup.sh`), reference [`scripts/README.md`](../scripts/README.md), self-tests [`scripts/tests/`](../scripts/tests/). No `.github/workflows/` (human decision 2026-11-11) |
| D14 | Deployment package | present (the human fills in the documentation commit and the release decision in the manifest) | Deployments with image digests, deployed revisions and smoke tests: [`reports/deployments/<stamp>-<sha12>/`](../reports/deployments/) (27 attempts; last `20261126T075813Z-b4ac4421c8a4`, 77/77 smoke PASS). Per-deployment release records: [`reports/releases/`](../reports/releases/). Rollback evidence: `reports/deployments/20261119T040908Z-f54ce9e35303/` (ROLLED_BACK) and the two ROLLBACK_FAILED records (`20261119T013909Z-539dba9b5dc2`, `20261124T041017Z-5960e0592a53`). Phase 17 release manifest: [`reports/releases/phase-17-final-release-manifest.md`](../reports/releases/phase-17-final-release-manifest.md) (deploy-engineer). It records the tested commit 7533bfb, the last deployed commit b4ac442 and the gap between them (section 8 below) |
| D15 | Experiment package | partial | [`experiments/`](../experiments/): manifests, raw results (`experiments/<id>/raw/`), derived tables and SVG plots (`experiments/<id>/derived/`), tools [`experiments/tools/`](../experiments/tools/). Elasticity: `d-query-scaling` (ECS scale-out and scale-in) and `a-pipeline-baseline` (EMR managed scaling). Failure run: `f-failure-recovery`. Load generator: the `query-load` kind of `scripts/run-experiment.sh` (`scripts/lib/experiment.sh`); [`load-tests/`](../load-tests/) is empty. **Not performed:** `b-pipeline-burst`, `b0-emr-scaling-sample-07` and `e-retrieval-modes` (manifest only, no raw run) |
| D16 | Evaluation package | present | [`docs/evaluation.md`](evaluation.md) (entity, graph, retrieval, answer, performance, factory, reproducibility; threats to validity, missing data, negative results); derived evidence [`experiments/p16-evaluation/derived/`](../experiments/p16-evaluation/derived/) |
| D17 | Documentation package | present | [`README.md`](../README.md), [`docs/architecture.md`](architecture.md), [`docs/data-lineage.md`](data-lineage.md), [`docs/threat-model.md`](threat-model.md), [`docs/service-limits.md`](service-limits.md), [`docs/runbook.md`](runbook.md), [`docs/evaluation.md`](evaluation.md), [`docs/api-reference.md`](api-reference.md), this index |
| D18 | Final report | present | [`reports/final-report.md`](../reports/final-report.md), figures [`reports/figures/`](../reports/figures/) |
| D19 | Demonstration video | **missing** from the repository | The script is [`docs/demo-script.md`](demo-script.md). A recording and its link are a human action; the cloud environment no longer exists, so a live demonstration needs a redeploy |
| D20 | Cleanup evidence | present | Before: [`reports/deployments/cleanup/20261112T203910Z/inventory-before.txt`](../reports/deployments/cleanup/20261112T203910Z/inventory-before.txt) (pre-deployment baseline), [`reports/deployments/cleanup/20261127T041036Z/inventory-before.txt`](../reports/deployments/cleanup/20261127T041036Z/inventory-before.txt) (before the destroy). Execute logs: `reports/deployments/cleanup/20261127T041036Z/`. After and retained-state explanation: [`reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md`](../reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md). The scripted destroy stopped on an S3 Vectors `DeleteIndex` AccessDenied; the human finished with a targeted destroy of the 3 remaining addresses |

## 2. Phase 17 required documentation

| Required item | Path | Status |
|---|---|---|
| README with identities, summary, architecture, prerequisites, build, local test, Terraform plan, deployment, bounded data run, query examples, cleanup, known limitations | [`README.md`](../README.md) | present; the student name and university email are placeholders that the human fills in (Phase 17 decision-01) |
| Architecture with build-time and runtime diagrams | [`docs/architecture.md`](architecture.md) | present |
| `docs/agents.md` referenced, not rewritten | [`docs/agents.md`](agents.md) | present (factory-engineer) |
| Data lineage | [`docs/data-lineage.md`](data-lineage.md) | present |
| Threat model | [`docs/threat-model.md`](threat-model.md) | present |
| Service limits and Region availability | [`docs/service-limits.md`](service-limits.md) | present |
| Runbook | [`docs/runbook.md`](runbook.md) | present |
| Evaluation | [`docs/evaluation.md`](evaluation.md) | present (Phase 16, updated in Phase 17) |
| Final report | [`reports/final-report.md`](../reports/final-report.md) | present |
| Demo script | [`docs/demo-script.md`](demo-script.md) | present |
| API specification or route reference | [`docs/api-reference.md`](api-reference.md) | present (route reference; no OpenAPI) |
| Complete deliverable index | this file | present |
| Release manifest (commit SHA, image digests, plan checksum, dataset snapshots, run IDs, prompt and model versions, test counts, artifact checksums) | [`reports/releases/phase-17-final-release-manifest.md`](../reports/releases/phase-17-final-release-manifest.md) | present (deploy-engineer); the human fills in the Phase 17 documentation commit and the release decision |
| Final read-only repository review | [`review-report-01.md`](agent-runs/phase-17/review-report-01.md), [`review-report-02.md`](agent-runs/phase-17/review-report-02.md) | APPROVE (review-report-02) with 3 minor findings, repaired in [`repair-02.md`](agent-runs/phase-17/repair-02.md); a confirmation review (review-report-03) follows and is pending at this revision. Before that, review 01 returned REQUEST_CHANGES (2 major, 7 minor findings), repaired in [`repair-01.md`](agent-runs/phase-17/repair-01.md) |
| Final test run (`sbt clean check`) | [`test-report.md`](agent-runs/phase-17/test-report.md) | present: passed in a clean clone of 7533bfb and in the working tree, 2726 passed, 0 failed, 5 ignored each; hooks 796 passed, 0 failed |

## 3. Required factory artifacts

| Artifact | Path |
|---|---|
| `CLAUDE.md` | [`CLAUDE.md`](../CLAUDE.md) |
| `docs/agents.md` | [`docs/agents.md`](agents.md) |
| Subagent files | [`.claude/agents/`](../.claude/agents/) (18 agents; catalog in `docs/agents.md` section 9) |
| `.claude/settings.json` | [`.claude/settings.json`](../.claude/settings.json) |
| `guard-dangerous.sh`, `format-scala.sh`, `verify-tests-ran.sh`, `validate-agent-files.sh` | [`.claude/hooks/`](../.claude/hooks/) (also `guard-ownership.sh` and `test-hooks.sh`) |
| `/deploy`, `/rollback`, `/incident`, `/run-pipeline`, `/experiment` | [`.claude/commands/`](../.claude/commands/) |
| `.mcp.json` | [`.mcp.json`](../.mcp.json) (github, aws-mcp, terraform, aws-docs; `docs/agents.md` section 8) |
| `docs/agent-runs/` | [`docs/agent-runs/`](agent-runs/), format in [`docs/agent-runs/README.md`](agent-runs/README.md) |

## 4. Agent run evidence per phase

Each phase directory holds `prompt.md`, the agent reports, the review and test reports where
applicable, the repair records, `human-gate.md` and `commit.txt`. Counts from `git ls-files`
(Phase 17 is in progress):

| Phase | Directory | Agent reports | Review reports | Test reports | Repairs | `human-gate.md` | `commit.txt` |
|---|---|---|---|---|---|---|---|
| 01 | [`phase-01`](agent-runs/phase-01/) | 1 | 0 | 0 | 0 | yes | yes |
| 02 | [`phase-02`](agent-runs/phase-02/) | 1 | 3 | 0 | 2 | yes | yes |
| 03 | [`phase-03`](agent-runs/phase-03/) | 2 | 3 | 0 | 2 | yes | yes |
| 04 | [`phase-04`](agent-runs/phase-04/) | 13 | 2 | 4 | 3 | yes | yes |
| 05 | [`phase-05`](agent-runs/phase-05/) | 9 | 3 | 0 | 5 | yes | yes |
| 06 | [`phase-06`](agent-runs/phase-06/) | 3 | 2 | 0 | 2 | yes | yes |
| 07 | [`phase-07`](agent-runs/phase-07/) | 12 | 3 | 0 | 3 | yes | yes |
| 08 | [`phase-08`](agent-runs/phase-08/) | 11 | 2 | 0 | 4 | yes | yes |
| 09 | [`phase-09`](agent-runs/phase-09/) | 12 | 6 | 0 | 8 | yes | yes |
| 10 | [`phase-10`](agent-runs/phase-10/) | 21 | 8 | 0 | 14 | yes | yes |
| 11 | [`phase-11`](agent-runs/phase-11/) | 23 | 7 | 2 | 26 | yes | yes |
| 12 | [`phase-12`](agent-runs/phase-12/) | 17 | 6 | 1 | 12 | yes | yes |
| 13 | [`phase-13`](agent-runs/phase-13/) | 6 | 4 | 0 | 3 | yes | yes |
| 14 | [`phase-14`](agent-runs/phase-14/) | 8 | 8 | 0 | 4 | yes | yes |
| 15 | [`phase-15`](agent-runs/phase-15/) | 147 | 44 | 0 | 5 | yes | yes |
| 16 | [`phase-16`](agent-runs/phase-16/) | 21 | 12 | 0 | 9 | yes | yes |
| 17 | [`phase-17`](agent-runs/phase-17/) | in progress | | | | pending (human) | pending (human) |

The specification's "Phase 0: plant the seed agent" has no `phase-00` directory; the first
recorded phase is `phase-01`. Counts are file-name matches ("agent-report", "review-report",
"test-report", "repair"), not a judgement of content; test results of many phases are inside the
agent reports.

## 5. README requirements (specification section "README requirements")

| Requirement | README section |
|---|---|
| Project title, identities, problem statement | title, "Authors", "Problem" |
| Architecture and agentic workflow summaries | "Architecture", "Agentic workflow" |
| Local software, AWS prerequisites, environment variable names | "Prerequisites", "Environment variables" |
| Format, compile, test, package commands | "Build and test", "Packaging" |
| Bounded local or cloud sample | "Bounded data run" |
| Terraform format, validate, plan | "Terraform" |
| Automation commands and variables; deployment and smoke test | "Deployment", "Environment variables" |
| API query examples | "Query examples" |
| Experiment reproduction | "Experiments and evaluation" |
| Final report and video links | "Reports and demonstration" (video: missing) |
| Cleanup commands | "Cleanup" |
| Known limitations | "Known limitations" |
| Deliverable index | links here |
| "Reproducing the agentic workflow" (specification section "Submission logistics") | "Reproducing the agentic workflow" |

## 6. Required test inventory

The specification asks for at least 25 meaningful tests covering the classes below. The Phase 17
final test run (`sbt clean check` in a clean clone of 7533bfb) reported 2726 passed, 0
failed, 5 ignored ([`test-report.md`](agent-runs/phase-17/test-report.md)). Representative suites:

| Class | Example suites |
|---|---|
| Parser | `modules/hadoop/.../dblp/DblpParseNormalizeSuite.scala`, `DblpRecordBoundarySuite.scala`, `sources/SourceNormalizerSuite.scala` |
| Stable IDs | `modules/core/src/test/scala/scholarchain/core/ids/` |
| Serialization | `modules/core/src/test/scala/scholarchain/core/json/`, wire fixtures under `modules/core/src/test/resources/scholarchain/core/wire/`, `modules/services/.../api/WireContractSuite.scala` |
| Hadoop mapper and reducer | `modules/hadoop/.../pipeline/PipelineIntegrationSuite.scala`, `teams/PairExpansionSuite.scala`, `tests/adversarial/src/test/scala-hadoop/` |
| Entity features and thresholds | `modules/entity-resolution/.../features/FeaturesSuite.scala`, `policy/MatchPolicySuite.scala` |
| Small known-graph Spark | `modules/spark/src/test/scala/scholarchain/spark/KnownGraphs.scala`, `algorithms/AlgorithmSuite.scala`, `tests/spark-adversarial/.../KnownGraphPipelineSuite.scala` |
| Storage contracts | `modules/storage/src/test/scala/scholarchain/storage/` (DynamoDB, Neptune, S3, vector suites) |
| Vector metadata | `modules/storage/.../vectors/VectorSuite.scala`, `embedding/IndexModelBindingSuite.scala` |
| RAG structured output | `modules/rag/.../workflow/ModelOutputSuite.scala`, `ReplyShapeSuite.scala` |
| Prompt injection | `modules/rag/.../workflow/PlannerInjectionSuite.scala`, `tests/adversarial/.../rag/PromptInjectionAdversarialSuite.scala` |
| Claim verification | `modules/rag/.../workflow/VerifierSuite.scala` |
| API | `modules/services/src/test/scala/scholarchain/services/routes/`, `tests/adversarial/.../services/ApiAdversarialSuite.scala` |
| Idempotency | `modules/services/.../routes/IdempotencyTakeOverSuite.scala`, `modules/storage/.../dynamodb/IdempotencyRepositorySuite.scala` |
| Failure and retry | `modules/services/.../resilience/ResilienceSuite.scala`, `modules/storage/.../common/RetryBatchingSuite.scala` |
| Configuration | `modules/core/src/test/scala/scholarchain/core/config/`, `tests/contracts/.../config/ExampleConfigContractSuite.scala` |
| End-to-end bounded fixture | `modules/services/src/test/scala/scholarchain/services/EndToEndSuite.scala`, `modules/hadoop/.../pipeline/PipelineIntegrationSuite.scala` |

`tests/integration/` and `tests/end-to-end/` hold only `.gitkeep` files: they are compiled by
`sbt check` but contain no tests. The opt-in AWS suites (`sbt storageIntegration`,
`sbt ragIntegration`) are never part of `sbt check`.

## 7. Incident, rollback and cleanup requirements

| Requirement | Where |
|---|---|
| Safe incident exercises and reports | [`docs/incidents/2026-11-24-deploy3-explain-504.md`](incidents/2026-11-24-deploy3-explain-504.md), [`docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md`](incidents/2026-11-24-p15-10k-01-er-step-failure.md); the failure-recovery experiment [`experiments/f-failure-recovery/`](../experiments/f-failure-recovery/) |
| Rollback | [`scripts/rollback.sh`](../scripts/rollback.sh); recorded rollbacks in `reports/deployments/` (section 1, D14); procedure in [`docs/runbook.md`](runbook.md) |
| Cleanup path, before and after inventories, retained resources | [`scripts/cleanup.sh`](../scripts/cleanup.sh); evidence in section 1, D20; policy in [`infra/terraform/README.md`](../infra/terraform/README.md) "Cleanup policy". Retained after cleanup: the Terraform state bucket and its KMS key (bootstrap), the data KMS key in its deletion window until 2026-12-04, the human-owned hosted zone, 243 ACTIVE ECS task-definition revisions (kept by `skip_destroy`), one ECS Container Insights log group, and an untagged IAM role `ScholarChain` outside Terraform (inventory-after summary) |

## 8. Final-gate items (Phase 17)

| Gate item | Status | Evidence |
|---|---|---|
| `sbt clean check` succeeds from a clean checkout | passed: test-engineer ran `sbt clean check` in a clean clone of 7533bfb and in the working tree, 2726 passed, 0 failed, 5 ignored each; `.claude/hooks/test-hooks.sh` 796 passed, 0 failed | [`test-report.md`](agent-runs/phase-17/test-report.md) |
| Tested commit versus deployed commit | The tested commit is 7533bfb; the last deployment was b4ac442 (plan `2fd39e49...`, image `sha256:a9d266bc...`). Between them `modules/**`, `build.sbt`, `project/**`, `packaging/**` and `prompts/**` are unchanged; `scripts/**` (16 files) and `infra/terraform/iam.tf` changed, plus `infra/terraform/README.md` and one Terraform test. The image was not rebuilt from 7533bfb. The `iam.tf` change (an `elasticmapreduce:ListBootstrapActions` grant on `experiment_operator`) was not in deployment plan `2fd39e49`; it was applied by the Phase 15 cleanup-mode apply (X2, `cleanup-mode-apply.log` lines 88-89), whose `.tf` files are identical to 7533bfb, and then destroyed by the X3 destroy. The pipeline run p15-10k-07 ran jars built at 0825c30 and the 7a29e24 image | [release manifest](../reports/releases/phase-17-final-release-manifest.md) sections 1 and 5; [`cleanup-mode-apply.log`](../reports/deployments/cleanup/20261127T041036Z/cleanup-mode-apply.log) |
| Terraform validates; archived plan matches the documented final state | `fmt -check` and `validate` replayed in Phase 17: passed. Documented final state: destroyed, 0 managed resources. The last Terraform applies through `scripts/cleanup.sh` were the cleanup X2 apply and the X3 destroy, with `.tf` files identical to 7533bfb (row above); their archived plans are `cleanup-mode.tfplan` and `destroy.tfplan`. They were followed by the human's targeted destroy of the last 3 addresses (`aws_s3vectors_index.this["communities"]`, `aws_s3vectors_vector_bucket.semantic`, `aws_kms_key.data`), run in the human's own terminal: no archived plan and no recorded commit; the after-inventory that followed recorded HEAD a0acffc | README "Terraform"; [`agent-report-147.md`](agent-runs/phase-15/agent-report-147.md) item 3; [`inventory-after-summary.md`](../reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md); [`reports/deployments/cleanup/20261127T044752Z/`](../reports/deployments/cleanup/20261127T044752Z/) |
| README commands replayed | partial: the local commands were replayed; cloud commands are labelled "not replayed in Phase 17" with their last observed evidence | README |
| The bounded pipeline can be rerun | **not performed in Phase 17** (decision-01). Last local run observed 2026-11-12 ([`docs/agent-runs/phase-13/gate-summary.md`](agent-runs/phase-13/gate-summary.md)); last cloud run p15-10k-07, 2026-11-26 | [`docs/agent-runs/phase-17/decision-01-scope.md`](agent-runs/phase-17/decision-01-scope.md) |
| Query and evidence examples work | from archived evidence only: smoke test 77/77 and experiment e0 of deployment b4ac442 | [`docs/api-reference.md`](api-reference.md) section 4 |
| Final reviewer returns APPROVE | APPROVE (review-report-02), with 3 minor findings repaired in repair-02; a confirmation review (review-report-03) follows and is pending at this revision. Review 01 had returned REQUEST_CHANGES (2 major, 7 minor findings), repaired in repair-01 | [`review-report-01.md`](agent-runs/phase-17/review-report-01.md), [`repair-01.md`](agent-runs/phase-17/repair-01.md), [`review-report-02.md`](agent-runs/phase-17/review-report-02.md), [`repair-02.md`](agent-runs/phase-17/repair-02.md) |
| Cleanup rehearsed in a safe environment | the Phase 15 cleanup of the course environment (dry runs and the execute run) | section 1, D20 |
| Release manifest complete | present; open fields: the Phase 17 documentation commit and the release decision (human), and the values the manifest marks MISSING | [`reports/releases/phase-17-final-release-manifest.md`](../reports/releases/phase-17-final-release-manifest.md) |
