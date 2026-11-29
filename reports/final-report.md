# ScholarChain final report

Owner: documentation-engineer. Written 2026-11-28 in Phase 17 and revised the same day in Phase 17 repairs 01 and 02.
Final-gate state at this revision:
- Final test run: `sbt clean check` passed in a clean clone of `7533bfb` and in the working tree, 2,726 passed,
  0 failed and 5 ignored each; `.claude/hooks/test-hooks.sh` 796 passed, 0 failed
  ([`test-report.md`](../docs/agent-runs/phase-17/test-report.md)).
- Release manifest: [`phase-17-final-release-manifest.md`](releases/phase-17-final-release-manifest.md). The human
  fills in the Phase 17 documentation commit and the release decision.
- Code review: APPROVE ([`review-report-02.md`](../docs/agent-runs/phase-17/review-report-02.md)) with 3 minor
  findings, repaired in [`repair-02.md`](../docs/agent-runs/phase-17/repair-02.md); a confirmation review
  (review-report-03) follows. Before that, review 01 returned REQUEST_CHANGES
  ([`review-report-01.md`](../docs/agent-runs/phase-17/review-report-01.md)), repaired in
  [`repair-01.md`](../docs/agent-runs/phase-17/repair-01.md).
- Human gate: pending.

Student: `Daniel Castro` (`<dcast24@uic.edu>`)

**How to read this report.** Every number is copied from a committed file, and the file is named next to it. Result
tables link to raw or derived evidence under `experiments/**` or `reports/**`. Interpretation is kept apart from
measured values. Phase 17 is offline: it made no AWS call, and the environment had been destroyed on 2026-11-27
([`reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md`](deployments/cleanup/20261127T044752Z/inventory-after-summary.md)).
The full evaluation, with every interval and caveat, is [`docs/evaluation.md`](../docs/evaluation.md); this report
summarizes it and adds the engineering story.

Companion documents: [`README.md`](../README.md), [`docs/architecture.md`](../docs/architecture.md),
[`docs/data-lineage.md`](../docs/data-lineage.md), [`docs/api-reference.md`](../docs/api-reference.md),
[`docs/deliverables.md`](../docs/deliverables.md), [`docs/threat-model.md`](../docs/threat-model.md),
[`docs/service-limits.md`](../docs/service-limits.md), [`docs/runbook.md`](../docs/runbook.md),
[`docs/demo-script.md`](../docs/demo-script.md), [`docs/agents.md`](../docs/agents.md).

---

## 1. Problem and motivation

Bibliographic databases list who wrote what, but the questions research managers and scientists ask are about
structure: who collaborates broadly rather than repeatedly with the same few people, how far apart two researchers
are in the coauthorship graph, and who connects otherwise separate groups. Answering these questions needs three
things that a single database rarely offers together: identity resolution across sources (the same person appears
under different name forms and identifiers), graph computation over the whole collaboration network, and an
explanation of each answer that a reader can check.

ScholarChain addresses this with a pipeline that resolves author mentions from DBLP and three enrichment sources into
canonical researchers, builds a temporal weighted coauthorship graph, computes collaboration metrics with Spark,
stores the graph and metrics in purpose-built stores, and answers natural-language questions with an LLM that may
only state claims backed by evidence IDs. The course specification frames the central problem and its three
sub-questions ([`docs/assignment/scholarchain-spec.md`](../docs/assignment/scholarchain-spec.md), "Required final
capability").

A second motivation is methodological. The system was built by a controlled team of Claude Code subagents under a
written constitution, with one owner per artifact, deterministic hooks and human gates. The report therefore also
evaluates that factory (section 19).

## 2. The three research questions and the required metrics

1. **Breadth and team size.** Which researchers have the broadest collaboration networks, and which publish with the
   largest author teams? Metrics: publication count, distinct coauthor count, total coauthor occurrences, average and
   maximum coauthors per paper, weighted degree, and the papers responsible for the maximum team size.
2. **Connectivity.** How connected are researchers through coauthors? Metrics: direct collaborators, shortest
   coauthorship paths, connected components and their sizes, hop counts, and sampled distance estimates.
3. **Bridges.** Which researchers connect otherwise separate communities? Metrics: communities, a bridge measure, and
   k-core (coreness).

The Spark stage implements these as configured in
[`infra/config/scholarchain-config-course.yaml`](../infra/config/scholarchain-config-course.yaml) lines 196-252:
communities by weighted label propagation (`community-label-propagation-v1`, at most 10 iterations), a bridge score
defined as cross-community degree (`bridge-cross-community-degree-v1`), components and k-core with at most 50
iterations, bounded path search (depth 6, at most 8 sources and 16 pairs), and a sampled effective-diameter estimate
(quantile 0.9). Metrics are computed per time window; the configured windows are "1936-2026", "2003-2014" and
"2015-2026" (line 201).

**Measured limitation of the windows.** The 10K input holds only Works from 2010 to 2026, so "2003-2014" covers 5
years of data, not 12, and the configuration's claim that it is comparable with "2015-2026" does not hold for this
input ([`docs/evaluation.md`](../docs/evaluation.md) section 0.3).

## 3. Dataset selection and licenses

The dataset manifest [`datasets/dataset-manifest.yaml`](../datasets/dataset-manifest.yaml) and
[`datasets/licenses/license-records.md`](../datasets/licenses/license-records.md) record each source.

| Dataset | Role | Snapshot used in the 10K runs | License (manifest) |
|---|---|---|---|
| dblp XML | primary bibliography, authorship, venues | 2026-10-03 | CC0 1.0 (ODC-BY 1.0 also granted) |
| OpenAlex | DOI-driven subsets: authors, institutions, topics | 2026-11-23 | CC0 1.0 |
| ORCID Public Data File | identity evidence | 2026-10-22 | CC0 1.0 |
| Crossref (REST API by DOI) | work matching, metadata | 2026-11-23 | bibliographic facts; Crossref-generated data CC0; abstracts keep their copyright |
| OpenCitations | optional | not ingested in course runs (decision-08) | CC0 1.0 |

Snapshot dates: the p15-10k-07 run report, "Identity"
([run report](deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md)).

The input is a bounded subset: "10,621 dblp works (V10: 5 venue streams, 2010-2026)" (manifest lines 45 and 161, as
cited in [`docs/evaluation.md`](../docs/evaluation.md) section 0.3). The subset is DBLP plus three linked datasets,
which is the specification's minimum portfolio. A 50K input exists in configuration
([`infra/config/inputs/scholarchain-config-course-50k.yaml`](../infra/config/inputs/scholarchain-config-course-50k.yaml))
but was never run (section 23).

## 4. Agentic software factory architecture

The repository was built by 18 Claude Code subagents plus the main session as orchestrator
([`docs/agents.md`](../docs/agents.md) sections 1 and 9). The topology is hub and spoke: subagents never invoke one
another, and a subagent that needs another owner's work returns `STATUS: BLOCKED-ON` with that owner named. The
orchestrator routes the dependency and re-runs the blocked agent in a fresh context. Each phase ran in a fresh
session and normally produced one human-ratified commit ([`CLAUDE.md`](../CLAUDE.md), "How work happens here").

The constitution has four layers:

1. **Memory and rules:** [`CLAUDE.md`](../CLAUDE.md) (identity, module boundaries, commands, definition of done,
   invariants) and [`docs/agents.md`](../docs/agents.md) (ownership map, routing, escalation, the deterministic floor).
2. **Role files:** `.claude/agents/*.md`, one per agent, each with owned paths, tool fence, refusal boundaries and a
   report contract.
3. **Hooks:** `.claude/hooks/guard-dangerous.sh` (dangerous commands), `guard-ownership.sh` (one writer per artifact),
   `format-scala.sh`, `verify-tests-ran.sh` (Stop hook), `validate-agent-files.sh`, and `test-hooks.sh` (regression
   cases).
4. **Permissions and MCP:** `.claude/settings.json` (deny, ask and allow rules; no bypass mode) and `.mcp.json`
   (read-only GitHub, read-only AWS inspection through `aws-mcp`, Terraform registry docs, AWS docs).

The definition of done requires `sbt check` to pass, a feature test for every behavior change, provenance on every
record, an honest structured report, and the phase's reviewer or test gate plus human ratification (CLAUDE.md,
"Definition of done").

## 5. Authority and ownership design

Every artifact class has exactly one creating agent ([`docs/agents.md`](../docs/agents.md) section 2). The module
graph enforces the same idea in the build: `core` depends on nothing inside ScholarChain; Hadoop, entity resolution
and Spark exchange data only through versioned files; runtime modules (`storage`, `rag`, `services`) never depend on
Hadoop or Spark, so those jars cannot reach service images (CLAUDE.md, "Module dependency boundaries").

Reviewers never fix findings; owners do. code-reviewer has no write tools and a read-only shell allowlist enforced by
the guard. test-engineer may write only under `tests/**`. No agent approves or commits its own work. The one declared
shared-file split is between build-engineer (structure of `project/Versions.scala`) and dependency-updater (version
strings) ([`docs/agents.md`](../docs/agents.md) section 3).

Interpretation: the ownership map made routing explicit, at a cost. Upstream owners collected the dependency stalls:
domain-engineer had 13 of 20 reports BLOCKED-ON and hadoop-engineer 7 of 11
([`docs/evaluation.md`](../docs/evaluation.md) section 6).

## 6. Human gates and repair loops

The human architect ratified every phase and committed it with a `human-gate: phase NN` commit (16 so far; `git log
--grep human-gate`). The human also wrote every cloud approval: 27 plan approvals, 15 pipeline approvals, 15
experiment approvals and 1 Neptune load-only approval at the factory-evidence run's commit `2ef2b6f`, plus 28 decision
records ([`manual_interventions.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/manual_interventions.csv)).

Repair loops are recorded as append-only files: findings, owner, change summary and rerun evidence
([`docs/agent-runs/README.md`](../docs/agent-runs/README.md)). Across phases there were 98 repair files and 93
work-order files; Phase 15 routed most repairs as work orders (84), so repair files undercount there
([`repairs_per_phase.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/repairs_per_phase.csv)).

### Authorship and manual-edit disclosure

The specification asks the report to separate four kinds of work. The table is built from each phase's
`human-gate.md` and the Phase 16 factory evidence.

| Kind | Evidence |
|---|---|
| Agent-generated and accepted without code change | Phases 02-04 and 06-16 state "No manual edits" and Phase 01 "ACCEPTED without change to agent-authored artifacts"; Phase 05 discloses the manual gold set (`docs/agent-runs/phase-*/human-gate.md`). Report-level COMPLETE shares per owner are in [`first_pass_proxy.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/first_pass_proxy.csv) (a proxy, not item-level acceptance) |
| Agent-generated and repaired by another agent | the repair and work-order files above; review verdicts 79 APPROVE and 28 REQUEST_CHANGES ([`review_verdicts.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/review_verdicts.csv)) |
| Agent-generated and manually edited | none disclosed in code. One commit's authorship is unresolved: `f920af1` (Scala 2.13 and Spark 4.1.1 upgrade) is called a build-engineer change in one record and a direct human change in another; the human chose "Disclose only" ([`docs/evaluation.md`](../docs/evaluation.md) section 6) |
| Human-authored prompts, labels, decisions and explanations | phase prompts; the entity-resolution gold labels ("Manually created the gold set with my own judgement", [`docs/agent-runs/phase-05/human-gate.md`](../docs/agent-runs/phase-05/human-gate.md)); every approval and decision record; the human gates |

Two further disclosures belong here. First, the Phase 16 answer ratings were **drafted by a model
(experiment-engineer) and accepted by the human with zero changes**, contrary to the pre-registered plan
([`docs/evaluation.md`](../docs/evaluation.md) sections 0.2 and 4). Second, some cloud actions were done by the human
outside the scripts, as designed: uploading raw data and writing the Voyage key with the human's own credentials
([`scripts/README.md`](../scripts/README.md) "Human approval points"), and a targeted `terraform destroy` of the last 3
resources at cleanup ([`docs/agent-runs/phase-15/agent-report-147.md`](../docs/agent-runs/phase-15/agent-report-147.md)
lines 10-13).

## 7. Hadoop pipeline

**Why Hadoop MapReduce.** The raw sources are large, line- or record-oriented files (the dblp XML release is about 6 GB
decompressed, per [`datasets/scripts/subset-dblp.sh`](../datasets/scripts/subset-dblp.sh) line 83). Parsing,
normalization, identifier extraction, blocking-key generation and pair expansion are embarrassingly parallel per record
or per key, which is what MapReduce does well. Running them first, as plain jobs with explicit counters and reject
files, also gives a clean contract to the later stages: Spark reads versioned Hadoop outputs, never raw sources
(CLAUDE.md, "Architecture invariants").

**What it does.** Five MapReduce jobs run in order on EMR: normalize, identifiers, blocking, candidates and teams
([experiment A summary](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/summary.md), "MapReduce job index
totals"). dblp records are cut at `hadoop.dblp.maxRecordBytes` (rejected as OVERSIZE), the DTD is resolved only inside
the snapshot prefix, and invalid records become reject records ([`docs/threat-model.md`](../docs/threat-model.md)
section 3).

**Measured (run p15-10k-07, 2026-11-26).** Counters from
[`job-counters.json`](../experiments/a-pipeline-baseline/raw/a-p15-10k-07-r1/job-counters.json):

| Stage | Input records | Rejected | Output records |
|---|---|---|---|
| normalize | 61,207 | 20 | 61,187 |
| identifiers | 59,021 | not reported | 59,175 |
| blocking | 30,222 | not reported | 1,209,155 |
| candidates | 1,209,155 | not reported | 842,092 |
| teams | 30,222 | not reported | 137,697 |

The Hadoop step took 15 min 06 s on EMR
([run report](deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md) "Stage timeline").
The job index lists 5 jobs, 97 maps and 27 reduces. MapReduce job-history events and shuffle bytes were **not
collected** ("INCOMPLETE COLLECTION", experiment A summary).

## 8. Entity-resolution method and evaluation

**Method.** Blocking keys from Hadoop produce candidate pairs (842,092 at 10K scale). The resolver decides each pair by
one of three paths, EXACT_ID, DETERMINISTIC_BIBLIOGRAPHIC and PROBABILISTIC, under `er-policy-v2` with an accept
threshold of 0.90 and a reject threshold of 0.15 (config lines 189-194). An LLM adjudication band (0.35-0.85) is
configured and its schema exists, but **no LLM adjudicator is implemented**: the CLI accepts only `none` or `fake`
([`docs/evaluation.md`](../docs/evaluation.md) section 1). The ER JVM runs on the EMR primary node with a 6 GiB heap
for the 10K input ([`infra/terraform/variables.tf`](../infra/terraform/variables.tf) lines 927-934).

**Evaluation (gold set, human-labelled).** Source:
[`p16-er-gold-r1`](../experiments/p16-evaluation/derived/p16-er-gold-r1/summary.md);
[`er_by_stratum.csv`](../experiments/p16-evaluation/derived/p16-er-gold-r1/er_by_stratum.csv),
[`er_intervals.csv`](../experiments/p16-evaluation/derived/p16-er-gold-r1/er_intervals.csv),
[`er_by_path.csv`](../experiments/p16-evaluation/derived/p16-er-gold-r1/er_by_path.csv).

| Scope | n decided | Precision | Recall | F1 | Coverage |
|---|---|---|---|---|---|
| all (unweighted) | 225 | 1 (189/189; Wilson 0.98008-1) | 0.949749 (189/199; Wilson 0.909984-0.972479) | 0.974227 | 0.977778 |
| non-obvious (descriptive) | 26 | undefined (0 accepted) | 0 (0/4) | undefined | 0.884615 |
| weighted estimate | | 1 | 0.957176 (0.91034-0.988218) | 0.978119 | 0.982127 |

| Path | n | Precision | Recall |
|---|---|---|---|
| DETERMINISTIC_BIBLIOGRAPHIC | 180 | 1 | 0.994253 |
| EXACT_ID | 17 | 1 | 0.823529 |
| PROBABILISTIC | 28 | 1 | 0.25 |
| LLM | 0 | not feasible | |

At 10K scale (no gold labels), 137,980 mentions resolved and 1,961 were unresolved, a mention coverage of 0.985987
([`er_10k_coverage.csv`](../experiments/p16-evaluation/derived/p16-er-gold-r1/er_10k_coverage.csv)).

**Interpretation.** No non-match was accepted, but precision rests on only 26 non-match labels. Errors are misses,
concentrated on hard pairs. Recall is conditional on blocking, so these figures are upper bounds on end-to-end recall
([`docs/evaluation.md`](../docs/evaluation.md) section 1).

## 9. Spark coauthorship graph and collaboration analytics

**Why Spark.** Graph construction joins mentions, resolutions and works and then runs iterative algorithms
(components, label propagation, k-core) over hundreds of thousands of edges per window. Spark keeps intermediate data
partitioned across executors and supports iterative jobs with checkpointing; MapReduce would write every iteration to
disk. Spark runs on the same transient EMR cluster after Hadoop, reading Hadoop's versioned outputs.

**What it builds.** Undirected coauthor edges canonicalized by ordered researcher IDs, without self-pairs, with joint
publication counts and representative works; per-window metric rows; communities, bridge scores, coreness, components
and bounded paths (CLAUDE.md invariants; config lines 196-252).

**Measured (run p15-10k-07).** 42,633 canonical researchers, of which 28,347 have metrics in some window and 14,286
in none ([`spark-run-report.json`](../experiments/a-pipeline-baseline/raw/a-p15-10k-07-r1/spark-run-report.json),
`counters`). The graph loaded into Neptune has 195,491 nodes and 491,875 relationships, of which 242,251 are
`COAUTHORED_WITH` ([run report](deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md)
"NeptuneLoad"). The Spark step took 10 min 28 s; Spark totals were 16,780 tasks, 1,702 stages and 731 jobs
([`spark_totals.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/spark_totals.csv)).

**Graph correctness.** An independent standard-library Python recomputation checked the export
([`p16-graph-integrity-r1`](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/summary.md);
[`integrity.csv`](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/integrity.csv),
[`metric_recompute.csv`](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/metric_recompute.csv)).

| Check | Result |
|---|---|
| Referential integrity, ID uniqueness, canonical pair order, no self-pairs, coauthor-edge support | 0 failures on every record (for example 242,251 coauthor edges) |
| Degree, components, coreness, community size in "1936-2026" and "2003-2014" | 0 failures |
| bridgeScore equals recomputed cross-community degree | agreement 0.810139 ("1936-2026"), 0.894106 ("2003-2014"), 0.806422 ("2015-2026") |
| "2015-2026" componentSize | 19,219 of 23,639 rows differ; the partition differs in one component ("0"): 1,134 recomputed vs 1,132 exported |
| Known small graphs (owner tests) | 44 of 44 Spark test cases passed ([`measure_coverage.csv`](../experiments/p16-evaluation/derived/p16-spark-known-graphs-r1/measure_coverage.csv)) |

**Interpretation.** The graph structure is clean. The bridge score and the "2015-2026" window are not: the bridge
disagreement is present in every window and is not explained by different communities, and "2015-2026" is internally
inconsistent. The causes were not determined; both are findings for spark-engineer
([`docs/evaluation.md`](../docs/evaluation.md) section 2).

## 10. Storage architecture

**Why these stores.** Each store matches one access pattern:

- **S3** holds raw, curated, graph, RAG, report and log zones as immutable, versioned files. It is the cheap, durable
  exchange format between pipeline stages and the provenance anchor for every derived record.
- **Amazon Neptune** holds the property graph and serves bounded openCypher traversals (neighbours, paths, component
  and community membership). A graph database answers multi-hop questions without scanning tables.
- **DynamoDB** holds operational state that needs single-digit-millisecond key lookups and conditional writes: run
  ledger, metric and ranking cache, name index, query sessions, evidence bundles, idempotency records and the
  artifact registry (8 tables, on demand, point-in-time recovery; smoke checks S1,
  [`smoke-test.json`](deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json)).
- **S3 Vectors** holds embeddings for semantic context (section 11).

Loaders are idempotent and bounded. Audit and ledger writes are conditional (`attribute_not_exists`), the Neptune graph
lock is put-if-absent, and every load refuses an input above `storageRuntime.load.maxRecords` (1,500,000) before it
writes anything ([`docs/threat-model.md`](../docs/threat-model.md) sections 6 and 8). At 10K scale MetricsLoad wrote
60,477 items and NameIndexLoad 84,061, with 0 retries and 0 throttles (run report "Counts").

## 11. S3 Vectors and the optional OpenSearch design

**Why S3 Vectors.** The semantic layer needs a few tens of thousands of vectors, filtered by metadata, at low idle cost.
S3 Vectors is serverless storage with per-index metadata filtering and no always-on cluster, which fits a course budget
better than a provisioned vector database.

**Design.** Five logical indexes (researcher profiles, community summaries, paper abstracts, collaboration paths,
topic and institution summaries), 1,024 dimensions, cosine distance (config lines 91-103). Embeddings started with
Bedrock Titan Text Embeddings V2, whose on-demand quota is 60 requests per minute and not adjustable. Run p15-10k-04
failed on that quota, and Phase 15 decision-14 moved embeddings to Voyage `voyage-4-lite` in a second index set
(`-v2`) ([`docs/service-limits.md`](../docs/service-limits.md) sections 2-3). Of 78,785 prepared semantic units, the
selection policy embedded 10,250 ([run report](deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md)
"Embedding").

**OpenSearch: not implemented.** No OpenSearch resource exists in Terraform, and the comparison was not done
([`docs/evaluation.md`](../docs/evaluation.md) section 9).

## 12. Runtime collaboration-analysis agents

The runtime workflow lives in `modules/rag/src/main/scala/scholarchain/rag/workflow/`:

1. **Query planner** (`QueryPlanner.scala`): a deterministic, rule-based parser to a typed plan with allowlisted
   operations. It never calls a model.
2. **Researcher resolver** (`ResearcherResolver.scala`): names to canonical IDs through the DynamoDB name index.
3. **Graph stages** (`GraphStages.scala`): bounded, parameterized Neptune and metric-store reads.
4. **Semantic context** (`../context/SemanticContext.scala`): S3 Vectors retrieval, escaped into a data block.
5. **Synthesis** (`Synthesis.scala`, `ModelPort.scala`): Claude Haiku 4.5 through the US inference profile, versioned
   prompt `answer-synthesis-v6` ([`prompts/answer-synthesis/`](../prompts/answer-synthesis/)), schema-validated output,
   bounded concurrency (`ModelCallLimiter.scala`, 8 concurrent calls) and at most 2 retries.
6. **Verification and answer** (`Answer.scala`, `ClaimText.scala`): deterministic claim verification against the
   evidence bundle; only verified claims are shown; unsupported claims are labelled.

**Why this split.** Exact quantities (counts, paths, components, bridges, k-core) must come from graph or metric
stores, never from vector similarity (CLAUDE.md invariants). The model is used only to phrase claims over evidence
it is given, and a deterministic verifier decides what is shown.

## 13. Microservice architecture and API

Six Scala 3 services run on ECS Fargate from one image tagged with the Git SHA: query-api, jobs-api, evidence-api,
explain-api, graph-api (deployed at 0 tasks) and query-worker
([deployment report](deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md) "Deployed revisions"). An HTTPS
ALB fronts them; every route except health needs a bearer API key with a route scope
([`ApiKeys.scala`](../modules/services/src/main/scala/scholarchain/services/auth/ApiKeys.scala)). Services use
bulkheads, circuit breakers and per-dependency time limits
([`Resilience.scala`](../modules/services/src/main/scala/scholarchain/services/resilience/Resilience.scala)).

**Why microservices on Fargate.** The read paths (evidence, explain) are cheap and latency-sensitive; the query path is
slow and model-bound; asynchronous jobs need a worker. Separate services let each scale and fail independently, and
Fargate removes host management. The specification requires at least three independently deployable services.

The route reference is [`docs/api-reference.md`](../docs/api-reference.md).

## 14. Terraform architecture

All AWS infrastructure is Terraform under `infra/terraform/` (CLAUDE.md security invariants). Files are organized by
concern: foundation (KMS, budget, secrets), network, data lake, DynamoDB, vectors, Neptune, EMR, compute (ECR, ECS),
ingress, DNS, workflow (Step Functions), autoscaling, observability and IAM
([`infra/terraform/README.md`](../infra/terraform/README.md) file table). Feature toggles (`enable_nat`,
`enable_services`, `enable_ingress`, `enable_neptune`, ...) and guarded variables bound every capacity value; a value
outside a validated range is an "expensive scale change" that needs a reviewed diff
([`infra/terraform/variables.tf`](../infra/terraform/variables.tf)). State lives in a separate bootstrap module: a
versioned, KMS-encrypted S3 bucket with S3-native locking
([`infra/terraform/bootstrap/state-backend/main.tf`](../infra/terraform/bootstrap/state-backend/main.tf)).

Static checks: 15 Terraform test files under [`infra/terraform/tests/`](../infra/terraform/tests/). The last
recorded full-configuration checkov run is 810 passed, 0 failed, 30 skipped
([`agent-report-102.md`](../docs/agent-runs/phase-15/agent-report-102.md), committed 2026-11-25 in `5b8bf8e`); the
later `iam.tf` grant was scanned on that file only, 283 passed and 0 failed
([`agent-report-119.md`](../docs/agent-runs/phase-15/agent-report-119.md)). checkov was not replayed in Phase 17.

## 15. Build, deployment, experiment and reproduction automation

- **Build:** a multi-project sbt build; `sbt check` is the definition of done ([`build.sbt`](../build.sbt) lines
  1013-1020). The Phase 15 human-gate commit `1fe6f30` built from a fresh clone with 2,726 tests passed, 5 ignored and 0
  failed in 1,194.2 s ([`clean_build.csv`](../experiments/p16-evaluation/derived/p16-clean-build-r1/clean_build.csv)).
  The Phase 17 final test run repeated this on `7533bfb`: `sbt clean check` in a clean clone, 2,726 passed, 0 failed,
  5 ignored ([`test-report.md`](../docs/agent-runs/phase-17/test-report.md)).
- **Scripts:** `check.sh`, `package.sh`, `plan.sh`, `deploy.sh`, `smoke-test.sh`, `rollback.sh`,
  `run-bounded-pipeline.sh`, `run-experiment.sh`, `archive-evidence.sh` and `cleanup.sh`
  ([`scripts/README.md`](../scripts/README.md)). There is no CI workflow (human decision, 2026-11-11, same file).
  The last archived `check.sh` run passed 12 of 12 gates on 2026-11-26
  ([`summary.json`](deployments/phase-15-final/evidence/checks/20261126T223133Z-d21424efd82f/summary.json)).
- **Deployment:** every deployment is bound to a committed human approval of the plan checksum, account, Region and
  cost (27 of 27; [`deployment_summary.csv`](../experiments/p16-evaluation/derived/p16-deploy-records-r1/deployment_summary.csv)).
  The procedure is [`docs/runbook.md`](../docs/runbook.md) section 2.
- **Experiments:** `run-experiment.sh` refuses an uncommitted manifest or approval record, writes immutable raw
  results, and `derive.py` regenerates tables and plots from raw only. 7 of 7 Phase 15 derived directories (112 files,
  19 SVG plots among them) were regenerated identically in Phase 16
  ([`docs/evaluation.md`](../docs/evaluation.md) section 7).

## 16. Security and threat model

The threat model is [`docs/threat-model.md`](../docs/threat-model.md). In short: retrieved text is data, the planner
is deterministic and allowlisted, graph queries are parameterized templates, every model output is schema-validated,
and claims are verified deterministically; secrets live in Secrets Manager and API keys are held as digests; IAM
roles are separated by function, including separate deployment and runtime roles; data is encrypted with a rotated
customer-managed key and TLS is enforced; images are immutable; audit writes are conditional; and destructive or
high-cost actions need the human, enforced for agents by hooks.

The main residual risks are: no WAF or per-principal rate limit; no CloudTrail trail defined in Terraform; null
`contentHash` on sampled export records; and the bridgeScore inconsistency, which a faithful serving chain passes
through to answers.

## 17. Elasticity experiments

All experiment runs are listed in [`experiments/README.md`](../experiments/README.md). Each ran once, so no run-to-run
variability exists.

| Experiment | Run | Status | What it measured | Evidence |
|---|---|---|---|---|
| A pipeline baseline | a-p15-10k-07-r1 | SUCCEEDED | 10K pipeline, EMR managed scaling | [summary](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/summary.md) |
| B pipeline burst (50K) | none | **not run** (decision-22) | | [`decision-22-b-and-50k-limitation.md`](../docs/agent-runs/phase-15/decision-22-b-and-50k-limitation.md) |
| b0 EMR scaling (supplement) | none | **not run** | | [`experiments/README.md`](../experiments/README.md) |
| C embedding backlog | c-p15-10k-05-r1 | **FAILED** ("list-instance-groups failed") | | [run record](../experiments/c-embedding-backlog/raw/c-p15-10k-05-r1/run-record.json) |
| C embedding backlog | c-p15-10k-05-r2 | SUCCEEDED | SQS drain of 10,250 messages | [summary](../experiments/c-embedding-backlog/derived/c-p15-10k-05-r2/summary.md) |
| D query load | d-query-load-p15-10k-07-r1 | SUCCEEDED | 1, 2, 4, 8 clients x 8 requests | [summary](../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/summary.md) |
| D query scaling | d-query-scaling-p15-10k-07-r1 | SUCCEEDED | ECS scale-out 1 to 2 and scale-in | [summary](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/summary.md) |
| E retrieval modes | none | **not built** (decision-16: only fused retrieval exists) | | [`decision-16-experiment-e-limitation.md`](../docs/agent-runs/phase-15/decision-16-experiment-e-limitation.md) |
| e0 fused retrieval | e0-fused-retrieval-p15-10k-07-r1 | SUCCEEDED | 33 labelled questions | [derived](../experiments/e0-fused-retrieval/derived/e0-fused-retrieval-p15-10k-07-r1/) |
| F failure recovery | f-p15-10k-07-r1 | SUCCEEDED | poison message and worker stop | [summary](../experiments/f-failure-recovery/derived/f-p15-10k-07-r1/summary.md) |

**D-load** ([`dload_levels.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/dload_levels.csv); n = 8
per level, descriptive; plotted in [`reports/figures/d-load-throughput-latency.md`](figures/d-load-throughput-latency.md)):

| Clients | Errors | Throughput (rps) | p50 ms (interval) | max ms |
|---|---|---|---|---|
| 1 | 0 | 0.153301 | 6394 (6255-6859) | 6978 |
| 2 | 0 | 0.306384 | 6369 (6291-6590) | 6700 |
| 4 | 0 | 0.552448 | 6750 (6551-7432) | 7589 |
| 8 | 0 | 1.028807 | 7290 (7136-7321) | 7776 |

**ECS scaling** ([`scaling_delays.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/scaling_delays.csv);
[`dscale_latency.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/dscale_latency.csv)):

| Event | Delay (60 s resolution) |
|---|---|
| trigger to DesiredTaskCount increase | 300-420 s |
| trigger to RunningTaskCount increase | 360-480 s |
| load end to DesiredTaskCount decrease | 1,029.531-1,149.531 s |

Latency did not change measurably with scale-out: p50 5,943 ms before (n 63) and 5,993 ms after (n 38), with
overlapping intervals.

**EMR managed scaling (A):** 2 scale-out and 1 scale-in provisioned events at 300 s resolution, maximum 3 nodes
running ([experiment A summary](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/summary.md)). The trigger
is left-censored and the two delay rows come from different episodes, so they support no delay claim.

**Recovery (F):** query-worker degraded at 17:46:48Z and recovered at 17:47:17Z, 29 s, upper bound 58 s; the
query-job DLQ recorded 1 message sent, received and deleted
([`recovery.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/recovery.csv)).

**Embedding backlog (C r2):** 5.0323 messages per active second; drain 2,100 s (CloudWatch) or 3,236.936 s (history);
0 dead letters visible ([C r2 summary](../experiments/c-embedding-backlog/derived/c-p15-10k-05-r2/summary.md)).

**Interpretation.** Throughput scaled with clients while p50 rose from about 6.4 s to 7.3 s. Most latency is probably
model synthesis: Bedrock's account-level average latency peaked at about 5.7 s (D-load) and 5.8 s (D-scaling), but
Neptune and vector latency were not measured, so the rest cannot be broken down. ECS reacts in minutes; scale-in takes
about 17-19 minutes after load ends ([`docs/evaluation.md`](../docs/evaluation.md) section 5).

## 18. Retrieval and answer evaluation

Source: [`p16-answer-audit-r1-retrieval`](../experiments/p16-evaluation/derived/p16-answer-audit-r1-retrieval/summary.md)
and [`p16-answer-audit-r1`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/summary.md), over the 33 e0
answers. Only fused retrieval exists.

| Retrieval metric (31 non-probe questions) | n | Value | Interval |
|---|---|---|---|
| plan exact | 31 | 1 | CP 0.887811-1 |
| identity correct | 20 | 0.4 | CP 0.19119-0.639457 |
| graph set recall (not Recall@K) | 26 | 0.457692 | bootstrap 0.273077-0.65 |
| graph set precision | 14 | 0.640636 | bootstrap 0.420021-0.868393 |
| semantic MRR | 9 | 0.666667 | none (n < 10) |

([`retrieval_overall.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1-retrieval/retrieval_overall.csv))

| Answer measure | k / n | Value |
|---|---|---|
| claims VERIFIED by the system | 55 / 61 | 0.901639 (Wilson 0.801554-0.954135) |
| claims CONTRADICTED | 0 / 61 | 0 |
| independent audit agrees with the export | 53 / 53 | 1 |
| served metric records equal the export row | 59 / 59 | 1 |
| answers that abstained | 21 / 33 | |
| abstention correct (expected equals actual) | 13 / 31 | 0.419355 |

([`claim_support.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/claim_support.csv),
[`abstention_and_validity.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/abstention_and_validity.csv);
abstention reasons plotted in [`reports/figures/e0-abstention-reasons.md`](figures/e0-abstention-reasons.md))

Of the 21 abstentions, 13 were identity failures, 4 synthesis failures (`OUTPUT_TRUNCATED`, `OUTPUT_INVALID`), 2
model abstentions, 1 not found and 1 the planner defect of decision-21
([`abstention_reasons.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/abstention_reasons.csv)).
Coauthor-edge and graph-path answer validity on real data is n = 0, because every such question abstained.

Answer ratings (model-drafted, human-reviewed, accepted unchanged): mean usefulness 4.08 for answered and 2.76 for
abstained answers; 3 of 21 abstentions rated appropriate
([`ratings_summary.csv`](../experiments/p16-evaluation/derived/p16-answer-rating-r1/ratings_summary.csv)).

**Interpretation.** What the system shows is mostly verified, and numbers and IDs match the export. But "agrees with
the export" is serving fidelity, and the export itself fails recomputation for bridgeScore and one window. Identity
resolution dominates the losses: questions whose identity did not resolve had graph set recall 0, and resolved ones
had 1 (exploratory split, [`retrieval_by_identity.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1-retrieval/retrieval_by_identity.csv)).

## 19. Agentic factory evaluation

Source: [`p16-factory-evidence-r1`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/summary.md),
deterministic parses of committed text at commit `2ef2b6f`.

| Measure | Value | Evidence |
|---|---|---|
| Evidence files, agent reports, review reports, deployment records, commits | 761, 300, 107, 27, 127 | summary.md |
| Agent reports by status | COMPLETE 238, BLOCKED-ON 46, FAILED 12, no status 4 | [`reports_by_agent.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/reports_by_agent.csv) |
| Review verdicts | APPROVE 79, REQUEST_CHANGES 28 | [`review_verdicts.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/review_verdicts.csv) |
| Reviewer findings (parsed; a lower bound that undercounts) | critical 11, major 40, minor 215, nit 11 | [`findings_by_severity.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/findings_by_severity.csv) |
| Repair files, work orders | 98, 93 | [`repairs_per_phase.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/repairs_per_phase.csv) |
| Guard-dangerous blocks among candidate disclosure lines (model-classified) | 146 | [`disclosure-classification-v1.csv`](../experiments/p16-factory-evidence/classifications/disclosure-classification-v1.csv) |

**Interpretation.** The review gate fired often: 28 of 107 reviews asked for changes, and Phase 11 needed 26 repair
files. The severity parser misses most findings (11 of 37 recovered in a spot-check, 0 of 8 major), so the severity
counts are lower bounds only. No guard-ownership refusal was found among the candidates, which shows neither that
violations were attempted nor that none were ([`docs/evaluation.md`](../docs/evaluation.md) section 6). The floor has a
false-positive cost: the guard refused read-only commands during the Phase 16 write-up (six), and five shell
commands of the Phase 17 documentation work, all over-blocks (four read-only).

## 20. Cost analysis

**No billed cost is in the repository.** The cleanup record asked the orchestrator to "re-query Cost Explorer on or
after 2026-11-28" ([`agent-report-147.md`](../docs/agent-runs/phase-15/agent-report-147.md) line 71); no result is
committed. Every figure below is an estimate at list prices, as its source says.

**Budget and approvals.** The monthly AWS Budget is USD 25 with notifications at 50 % and 80 %
([`infra/terraform/foundation.tf`](../infra/terraform/foundation.tf) lines 337-347). The human accepted that the
standing environment, about USD 6.65 per day after Phase 15 cycle 1, may exceed it, and named per-run costs as the
main concern ([`decision-02-budget-runs.md`](../docs/agent-runs/phase-15/decision-02-budget-runs.md) item 1). Approval
records bound each action: USD 20 per plan approval, USD 10 per pipeline run, and per-experiment bounds from USD 0.10
to USD 12 (`cost_bound_usd` in `docs/agent-runs/phase-14/` and `phase-15/` approval files).

**Standing cost drivers (estimates).** From [`infra/terraform/README.md`](../infra/terraform/README.md) "Cost
(estimates)" and the Neptune class table:

| Item | Per day |
|---|---|
| NAT gateway (`enable_nat`) | USD 1.20 |
| Services (4 Fargate tasks) and ALB, added in Phase 14 deploy 2 | about USD 2.5 |
| Neptune writer db.t4g.medium (Phase 15 cycle 1) | USD 2.23 |
| Neptune writer db.r8g.large (generation 2, introduced after run p15-10k-06 failed on db.t4g.medium) | USD 6.62 |

**Per-run estimates.**

| Run | Estimate | Source |
|---|---|---|
| Pipeline p15-10k-07 (run-attributable; excludes Neptune and services) | about USD 1.0-1.8 | [run report](deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md) "Cost estimate" |
| Pipeline p15-10k-02 | about USD 0.70 | [run report](deployments/pipeline-runs/20261124T065527Z-e1442f07fe82-p15-10k-02/run-report.md) |
| Pipeline p15-10k-01 (failed at ER) | about USD 0.35 of EMR | [incident](../docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md) section 2 |
| Experiment A, EMR only | USD 0.5709 | [`cost_estimate.json`](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/cost_estimate.json) |
| d-query-load: Bedrock / query-api Fargate | USD 0.377952 / 0.004114 | [`cost_per_query.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/cost_per_query.csv) |
| d-query-scaling: Bedrock / Fargate | USD 1.41732 / 0.025508 | same |
| e0-fused-retrieval: Bedrock / Fargate | USD 0.374152 / 0.006994 | same |
| Phase 16 and Phase 17 | USD 0 (offline) | [`docs/evaluation.md`](../docs/evaluation.md) section 0.1; decision-01 (Phase 17) |
| Residual after cleanup | about USD 1.50 per month (state key, hosted zone) | [inventory-after-summary.md](deployments/cleanup/20261127T044752Z/inventory-after-summary.md) |

**Interpretation.** The largest cost drivers were standing resources, not runs: the Neptune writer (especially the
db.r8g.large generation, USD 6.62 per day), the NAT gateway and the always-on services. A single 10K pipeline run was
estimated at about USD 1-2, and Bedrock dominated the query-side estimates. A total for Phases 14-15 cannot be stated
from committed evidence: the environment changed configuration many times between 2026-11-15 and 2026-11-27, and no
bill was committed.

## 21. Failures and incident analysis

Failures are kept in the record. Sources: [`deployment_summary.csv`](../experiments/p16-evaluation/derived/p16-deploy-records-r1/deployment_summary.csv),
pipeline `run-manifest.json` files under [`reports/deployments/pipeline-runs/`](deployments/pipeline-runs/), and
[`docs/runbook.md`](../docs/runbook.md) section 5, which lists each failure with its cause and fix.

- **Deployments: 7 of 27 failed** (2 APPLY_FAILED, 2 VERIFICATION_FAILED_NO_ROLLBACK_TARGET, 2 ROLLBACK_FAILED, 1
  ROLLED_BACK). The first, Phase 14 deploy 1 on 2026-11-15, created 180 of 280 resources and then failed on all seven
  data buckets with S3 `InvalidTag`: the `Purpose` tag values held characters S3 refuses, which no local plan, checkov
  run or `terraform validate` caught
  ([deploy 1 report](deployments/20261115T194642Z-c5b5694d5024/deployment-report.md); release record
  [NOT RELEASED](releases/20261115T194642Z-c5b5694d5024.md)). Others failed on an image-scan check that queried an OCI
  index, on abstaining smoke queries, on a missing `iam:PassRole` in the rollback role, on an invalid dashboard body,
  and on an explain time limit.
- **Pipeline runs: 13 of 16 failed** (Phase 14: 7 of 8; Phase 15: 6 of 8). The causes moved downstream run by run:
  IAM and KMS permissions, EMR application and network settings, the ER heap on the primary node, reject accounting,
  load-size bounds, the Titan quota, and Neptune memory. Run p15-10k-07 succeeded end to end on 2026-11-26.
- **Experiment C r1 failed** ("list-instance-groups failed"); r2 collected the same source run.
- **Cleanup** was refused once at X2 and then stopped at X3 on an S3 Vectors `DeleteIndex` AccessDenied ("explicit
  deny in a resource-based policy",
  [`destroy-apply.log`](deployments/cleanup/20261127T041036Z/destroy-apply.log) lines 902-909). The cleanup
  record infers that the removal of the deny statement had not yet propagated; that cause is an inference, not an
  observation
  ([`agent-report-147.md`](../docs/agent-runs/phase-15/agent-report-147.md) line 10). The human finished the cleanup
  with a targeted destroy.

**Incidents.** Two incident reports exist:
1. [`2026-11-24-deploy3-explain-504.md`](../docs/incidents/2026-11-24-deploy3-explain-504.md): a 2,500 ms explain
   time limit returned 504 on a storage-cold first request (2,678 ms); the automatic rollback ran; the limit became
   6,000 ms.
2. [`2026-11-24-p15-10k-01-er-step-failure.md`](../docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md): the ER
   step died with SIGTERM under primary-node memory starvation from a 10 GiB heap. The first hypothesis (kernel OOM)
   was refuted by Addendum A and kept in the record.

Interpretation: most failures were found by the first real cloud call that exercised a path: S3 tag validation,
EMR application lists, quotas, memory. Offline tests and plans did not predict them. The gates did their job, in that
each failure stopped before data loss and left evidence. The cost was many approval-deploy cycles.

## 22. Threats to validity

From [`docs/evaluation.md`](../docs/evaluation.md) section 8, in short:

- Every experiment ran once; many answer cells have n of 2-14.
- One ER labeler; 199 of 225 gold labels are matches, so precision is weakly identified; recall is conditional on
  blocking; the gold corpus is the sample corpus, not the 10K input.
- Graph checks test internal consistency, not real-world truth; two inputs exist only on the human's disk.
- Retrieval labels are rules over the same Spark run the services serve; only 10,250 of about 78K semantic units were
  embedded.
- The answer ratings are a model draft accepted unchanged; the drafter and the answer model are both Claude models.
- Factory evidence is self-reported and assembled by the orchestrator; the severity parser undercounts.
- Cost figures are estimates at list prices; the clean build ran on the same workstation with shared caches.

## 23. Limitations

- **Not performed in Phase 17:** the local bounded pipeline replay (`scripts/run-bounded-pipeline.sh --local`),
  by human decision ([`decision-01-scope.md`](../docs/agent-runs/phase-17/decision-01-scope.md)). Its last recorded run
  was exit 0 on 2026-11-12 ([`docs/agent-runs/phase-13/gate-summary.md`](../docs/agent-runs/phase-13/gate-summary.md)
  line 38). It was also not performed in Phase 16.
- **Offline final state.** The environment is destroyed; query and evidence examples come from the archived smoke
  test of `b4ac442` (77 of 77,
  [`smoke-test.json`](deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json)) and the e0 run. The final gate's
  cloud items are met against this documented state, not a live one (decision-01).
- **Not implemented:** graph-only and vector-only retrieval modes (so experiment E), an LLM entity-resolution
  adjudicator, and the optional OpenSearch tier.
- **Not run:** experiment B, the b0 supplement and the 50K run (decision-22: A's projection needs an ER heap of 26.74
  GiB against 12 GiB, and an export of 5,325,410 records against a 2,500,000 limit;
  [experiment A summary](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/summary.md)).
- **Known defects:** bridgeScore and the "2015-2026" window (section 9); the planner's ID-after-cue defect
  (decision-21; probe q11 abstained as predicted); abstentions that still serve claims (q14, q28); window labels that do
  not describe the data.
- **Missing measurements:** Neptune and vector-query latency, MapReduce shuffle bytes, 10K per-path ER counts,
  aggregate Recall@K, and rating consistency ([`docs/evaluation.md`](../docs/evaluation.md) section 9).
- **Release.** The Phase 17 release manifest is
  [`phase-17-final-release-manifest.md`](releases/phase-17-final-release-manifest.md); its release decision is the
  human's. The last per-deployment release record marks `b4ac442` as a release candidate pending human release
  approval ([release record](releases/20261126T075813Z-b4ac4421c8a4.md)).
- **The tested commit is not the deployed commit.** The final test run tested `7533bfb`; the last deployment was
  `b4ac442` (plan `2fd39e49...`, image `sha256:a9d266bc...`). Between them `modules/**`, `build.sbt`, `project/**`,
  `packaging/**` and `prompts/**` are unchanged; `scripts/**` (16 files) and `infra/terraform/iam.tf` changed, plus
  `infra/terraform/README.md` and one Terraform test. The image was not rebuilt from `7533bfb`. The `iam.tf` change,
  an `elasticmapreduce:ListBootstrapActions` grant on `experiment_operator`, was not in deployment plan `2fd39e49`. It
  was applied by the Phase 15 cleanup-mode apply (X2,
  [`cleanup-mode-apply.log`](deployments/cleanup/20261127T041036Z/cleanup-mode-apply.log) lines 88-89), whose `.tf`
  files are identical to `7533bfb`, and was then destroyed by the X3 destroy. The documented final state is
  destroyed, 0 managed resources ([`20261127T044752Z/`](deployments/cleanup/20261127T044752Z/)). The pipeline run
  p15-10k-07 ran jars built at `0825c30` and the `7a29e24` image (release manifest sections 1 and 5).

## 24. Lessons learned

1. **The cloud is the real test of infrastructure code.** S3 tag characters, EMR application lists, Bedrock quotas
   and Neptune memory were all found by the first apply or run, not by plans, checkov or `terraform validate`
   (section 21). Budget for several approval-deploy cycles, and make each one cheap and gated.
2. **Bounded, refusing loaders pay off.** Every load that hit a bound refused the whole input before writing, so
   failed runs left no partial state to clean (p15-10k-03, p15-10k-05).
3. **Identity resolution is the bottleneck of the answer layer.** Most low retrieval scores trace to unresolved
   names, not to the graph store (section 18). Investing in the resolver would move more metrics than tuning
   retrieval.
4. **Independent recomputation finds what tests on small graphs do not.** 44 of 44 known-graph tests passed while
   the 10K bridge scores disagreed with a recomputation (section 9).
5. **A strict agent floor has a real false-positive cost,** visible as refused read-only commands. It was accepted on
   purpose; the over-blocks are listed in [`docs/agents.md`](../docs/agents.md) section 7.
6. **Pre-registration only helps if it is followed.** The rating step departed from the plan; the write-up records the
   departure rather than hiding it (section 6).

## 25. Reproduction and cleanup instructions

- **Local:** `sbt check` (definition of done) or `./scripts/check.sh` (12 non-cloud gates); `sbt packageJobs`;
  `sbt dockerLocal`; `scripts/run-bounded-pipeline.sh --local` (not replayed in Phase 16 or 17). Exact commands and
  their Phase 17 replay status are in [`README.md`](../README.md).
- **Cloud:** plan, approval record, `/deploy`, smoke test, bounded pipeline, experiments, rollback and escalation are
  in [`docs/runbook.md`](../docs/runbook.md) sections 2-7. Re-check the limits in
  [`docs/service-limits.md`](../docs/service-limits.md) first.
- **Experiments and evaluation:** derive commands in [`experiments/README.md`](../experiments/README.md) and
  [`docs/evaluation.md`](../docs/evaluation.md) Appendix A.
- **Cleanup:** `scripts/cleanup.sh --env course --dry-run` for the inventory; the human runs
  `scripts/cleanup.sh --env course --execute --confirm course/<account-id>` ([`docs/runbook.md`](../docs/runbook.md)
  section 8). The documented final state: 0 managed resources in Terraform state, nothing billing by the hour
  ([inventory-after-summary.md](deployments/cleanup/20261127T044752Z/inventory-after-summary.md)).
- **Agent replay:** invoke each agent as `Use the <agent> agent to ...` ([`docs/agents.md`](../docs/agents.md) section
  9); phase prompts and reports are under [`docs/agent-runs/`](../docs/agent-runs/).
