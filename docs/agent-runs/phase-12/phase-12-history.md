# Phase 12 history: the original phase, the follow-up, and what had to change

Assembled by the orchestrator on 2026-11-11 at the human's request: "lets just make documentation of the original phase 12 and the follow up and what we had to change". Every statement points to the evidence file it comes from, in this directory unless noted.

## 1. Summary

Phase 12 (spec: "create the AWS infrastructure in Terraform") was completed, reviewed, signed and committed once on 2026-11-10. That is the **original Phase 12**.

The original infrastructure described a cloud pipeline that could not yet run. The agents had reported five dependencies outside infra-engineer's territory (agent-report-01, BLOCKED-ON 1-5). The human decided them as D1-D5 (repair-05) and chose to resolve them inside Phase 12 instead of in a later phase. The human removed the two commits from `main` with `git reset` (the reflog shows `reset: moving to HEAD~1` at 15:46 on 2026-11-10), and the phase was reopened. That work is the **follow-up**.

The follow-up changed the original infrastructure (section 4). It also needed work from seven other agents in their own modules (section 5), and it went through two more code reviews (section 6).

| | Original Phase 12 | After the follow-up |
|---|---|---|
| Commits | `b436878` phase-12 infra-engineer, `6d487f9` human-gate: phase 12 (still in the reflog, not on `main`) | not committed yet |
| Defaults plan | 255 add, sha256 `978c16d4…cc23` (signed in `6d487f9:human-gate.md`) | 270 add, sha256 `988da00f…ef5f` |
| All-toggles plan | 313 add, sha256 `1c188d27…a928` | 329 add, sha256 `7c1486ef…ac9c` |
| Final review | review-report-03: APPROVE | review-report-06: APPROVE |
| `sbt check` | agent-report-04 (build-engineer) | 2374 passed, 0 failed, 5 ignored (agent-report-17) |
| Agents | infra-engineer, build-engineer, code-reviewer | plus factory-, storage-, rag-, hadoop-, domain- and test-engineer |

## 2. The original Phase 12 (2026-11-08 to 2026-11-10)

### What was built

**infra-engineer** (agent-report-01, -02, -03) wrote the Terraform and the scripts.

Terraform under `infra/terraform/`:
- **Foundation and networking:** foundation, network, IAM and KMS, a data lake with 7 buckets.
- **Data and compute services:** EMR, DynamoDB, Neptune (toggle), S3 Vectors, ECR and ECS Fargate (services toggle).
- **Pipeline, ingress and observability:** a Step Functions pipeline running a transient EMR cluster through Hadoop, then ER, then Spark; SQS with DLQs; an ALB (toggle); CloudWatch dashboards and alarms.
- **Budget and state:** a budget, and a bootstrap module for the remote-state bucket.
- **Cost controls:** every expensive tier (NAT, interface endpoints, Neptune, standing EMR, services, ALB) is off by default, which gives an estimated USD 1.40-6.90 a month against the USD 25 bound.

Scripts and EMR files:
- `scripts/`: plan, deploy, rollback, smoke-test, run-bounded-pipeline, cleanup, `lib/common.sh`, `lib/provenance.sh`.
- `infra/emr/`: the EMR bootstrap and stage scripts.

**build-engineer** (agent-report-04, routed in repair-04) stamped each Hadoop and Spark job jar with `ScholarChain-Git-Sha`, `-Git-Dirty` and `-Job` (`project/JobProvenance.scala`, `build.sbt`). With these stamps, `scripts/lib/provenance.sh` can prove that a jar was built from the approved commit.

### Reviews and repairs

| Review | Verdict | What happened |
|---|---|---|
| review-report-01 | REQUEST_CHANGES | Majors: an S3 Deny on a missing SSE header, an approval binding that could never be met, missing SQS DLQ IAM, a smoke probe ID that failed the JobId grammar. Fixed in repair-01 and agent-report-02. |
| review-report-02 | APPROVE | 2 minor findings and 4 nits: the human chose "Fix now" (repair-02, -03, -04, agent-report-03, -04). |
| review-report-03 | APPROVE | 3 minor findings and 5 nits remained (M1-M3, N1-N5): the human chose "Defer to Phase 13". |

### Gate (`6d487f9`)

The human signed the defaults plan `978c16d4…` and accepted the code with no manual edits. The gate summary of the time (`b436878:docs/agent-runs/phase-12/gate-summary.md`) listed what was still open:
- M1-M3 and N1-N5;
- five deferred BLOCKED-ON items:
  1. no deployment config file in the services image;
  2. no executable entry points for the loaders or the embedding worker;
  3. no dependency-level logs or metrics in the services;
  4. the raw-zone layout disagreed between the dataset manifest, `S3Layout` and the Hadoop inputs;
  5. the guard refused even non-executing checks of the gated scripts, and blocked deploy-engineer's cleanup dry-run.

## 3. Why Phase 12 was reopened

Items 1, 2 and 4 meant that the committed pipeline could not run:
- its ECS stages had no programs to call;
- the services image had no config;
- Hadoop would have read the raw data from a folder layout that no other component used.

Item 5 blocked a documented operator step.

The human made these decisions (repair-05; human-inputs.md):

| Decision | Content |
|---|---|
| D1 | infra-engineer owns `infra/config/scholarchain-config-<env>.yaml`; build-engineer packages it into the services image. |
| D2 | The canonical raw layout is the dataset manifest's: `s3://<raw-bucket>/<dataset_id>/snapshot_date=YYYY-MM-DD/` (raw-layout-v1). |
| D3 | Claude Haiku 4.5 for answer synthesis and claim verification ("Lets start with Haiku 4.5"). |
| D4 | Change the guard ("Both fixes"). Ratified ("i ratify"), with a session restart (ratification-d4.md). |
| D5 | Build the loader and embedding entry points before Phase 13. |
| Scope | "Do not make it post gate, it is going to be an addition to phase 12." The account ID 577638354140 was supplied for `allowed_account_ids`. |

## 4. What had to change in the original infrastructure

`git diff --stat b436878 -- infra scripts`: 17 files changed, 1769 insertions, 341 deletions. Three new files: `infra/config/scholarchain-config-course.yaml`, `infra/config/local-pipeline.env.example`, `infra/terraform/config.tf`.

### 4.1 From decisions D1-D5 (agent-report-11)

- **Deployment config (D1):**
  - New `infra/config/scholarchain-config-course.yaml`: a complete scholarchain-config-v1 document with 33 `${SCHOLARCHAIN_*}` placeholders and empty `orcidSummaries`. The full ORCID input is a tar.gz that Hadoop cannot read.
  - New `config.tf`. At plan time it checks that the file agrees with Terraform: placeholders, version, snapshot keys, vector settings, queue settings and ports. It uploads the file under its sha256.
  - The EMR bootstrap refuses a config whose checksum does not match. The bounded-pipeline script refuses a config that differs from the deployed one; this closed review-report-03 M3.
- **Raw layout (D2):**
  - The Hadoop input root is now the raw bucket root.
  - The DTD folder is derived from the DBLP snapshot date in the config.
  - The EMR raw read is limited to `<dataset>/snapshot_date=*/*`.
  - Bug fix found by rag-engineer: the Spark output path is now `graph/spark-graph-analytics/`.
- **Models (D3):**
  - One read-only AWS call confirmed that Haiku 4.5 is active in the account and is served only through the US inference profile `us.anthropic.claude-haiku-4-5-20251001-v1:0`, which routes to us-east-1, us-east-2 and us-west-2.
  - The task-role Bedrock permissions are limited to that profile and its destination models.
- **Entry points (D5):**
  - Three new ECS task definitions: storage-loader, embed-enqueue, embed-work.
  - New pipeline stages after Spark: EMR is terminated, the stage records are checked, then metrics-load, name-index-load, embed-enqueue, and embed-work (rerun on exit 9).
  - A new loader security group.
  - The loader IAM role was rewritten to the exact calls the code makes.
- **Account:** `allowed_account_ids = ["577638354140"]`.

### 4.2 From the follow-up reviews (agent-report-14, -16)

| Finding | Change |
|---|---|
| F1 (major, review-report-05) | Neptune allows one graph run per cluster, and each run makes a new graph run ID, so a second Neptune run would fail before the embedding stages. **Change:**<br>- NeptuneLoad now runs last;<br>- it runs only when the per-run approval record says `neptune_load: true`;<br>- the script refuses that when the cluster already holds a graph;<br>- the README documents the human-only reset.<br>This adds one IAM read for pipeline_operator, scoped to the lock item and present only when Neptune is enabled. |
| F4 | The embed-work retry wait went from 600 to 1200 s, so it is never shorter than the queue visibility timeout. Enforced at plan time. |
| F5 | Plan-time guard: the Neptune poll interval may not exceed the maximum wait. |
| Defensive check | Every ECS stage checks its container's exit code. A missing exit code fails the run. |
| F6 (= review-report-03 M2) | A run is refused if the pipeline commit differs from the deployed commit outside `reports/**` and `docs/agent-runs/**`. |
| Timeout (review-report-06) | The pipeline timeout went from 180 (original) to 620 minutes, and the script's wait to 640. The worst-case guard now includes ECS start retries: 563 minutes with the defaults, 616 with Neptune. EMR is bounded separately at 60 minutes per step. |
| N1 (review-report-06) | Documented: a Neptune load that fails after taking the lock cannot be resumed by the pipeline. |

Scripts:
- `run-bounded-pipeline.sh` has the largest change: the config gate, `neptune_load`, the lock check, the commit gate, run manifest v4, and local mode on the new layout.
- `cleanup.sh` gains inventory and stopping of pipeline ECS tasks; its argument grammar is unchanged (D4 dependency).
- `smoke-test.sh` checks the new task definitions' image.
- `plan.sh` includes `infra/config` in its private copy.

The resource counts went from 255 to 270 (defaults) and from 313 to 329 (all toggles). There are still 32 IAM resources, and no standing cost was added.

## 5. What other agents had to change, and why

Each agent changed only its own module (docs/agents.md section 2). Every change passed `sbt check` and code review.

| Agent | Evidence | Change | Why |
|---|---|---|---|
| factory-engineer | agent-report-05, review-report-04, ratification-d4.md | Guard rules for gated scripts. Non-executing checks (`bash -n`, shellcheck, readers) are allowed for every actor. deploy-engineer may run exactly `scripts/cleanup.sh --env <env> --dry-run [--var-file X.tfvars]...`. Changes to settings, docs/agents.md and three agent files. | D4, BLOCKED-ON item 5 |
| storage-engineer | agent-report-06, -15, -17 | `StorageLoaderMain` (neptune-load, metrics-load, name-index-load, vector-load); `S3Layout` raw paths. Later: metrics-load and vector-load refuse over-limit rejects before any write, and the Neptune timeout message was reworded. | D5, D2; review-report-05 F3; review-report-06 N1 |
| rag-engineer | agent-report-07, -13 | `RagEmbeddingMain` (embed-enqueue, embed-work, exit 9 = rerun). Later: unreadable queue counts no longer count as "drained". | D5; review-report-05 F2 |
| hadoop-engineer | agent-report-08, -10 | `RawLayout` (raw-layout-v1), `PipelineDriver` and `NormalizeJob` on the new layout; `local-raw-zone/` for local runs. | D2 |
| domain-engineer | agent-report-09 | The core config contract describes raw-layout-v1, and old-style globs are refused when a config loads. | D2 |
| test-engineer | test-report-01 | Moved 14 adversarial pipeline tests to the new layout, plus one test that files outside the snapshot folder are never read. | D2 broke the old fixtures |
| build-engineer | agent-report-12 | Packages the config file into the image (read-only, byte-identical). A check in `sbt check` loads it through all six config readers. Found and fixed a Docker permission bug. | D1 |

## 6. Follow-up reviews

| Review | Verdict | Content |
|---|---|---|
| review-report-04 | APPROVE | The D4 guard change: the floor was not weakened. |
| review-report-05 | REQUEST_CHANGES | Full review of the reopened phase. All seams were verified: commands, flags, exit codes, S3 paths, stage records, config placeholders, and IAM against real calls. Findings F1 (major) to F6. The human chose to fix all of them (repair-11). |
| review-report-06 | APPROVE | All repairs verified. One documentation finding (N1) and an optional timeout hardening, both done (repair-12). |

## 7. Final state, and what is still open

- **Verification:**
  - `sbt check`: 2374 passed, 0 failed, 5 ignored, with no source newer than the marker.
  - terraform fmt, validate, shellcheck and `bash -n` all pass.
  - checkov: 799 passed, 0 failed, 29 skipped.
- **Plans to sign:** defaults `988da00f1c3ba55f935db2d2ce65c4ffdeb8a91ea92112fc8cb81514b849ef5f`, all toggles `7c1486ef0ce69c010559d0b224978ab8f6d6ddb1fad7580d8f8c69b2cc2dac9c`. Approval points, the Phase 14 first-run checks, manual actions and residual risks are in gate-summary.md.
- **Closed from the original deferral list:** M2 (by F6) and M3 (by D1). BLOCKED-ON items 1, 2, 4 and 5 are resolved.
- **Still deferred to Phase 13** (build, deployment and experiment automation): M1 and N1-N5 from review-report-03, plus the small script notes in gate-summary.md.
- **Still open, outside Phase 13:**
  - S3 Vectors client metrics (BLOCKED-ON item 3, narrowed). LLM usage is covered by native Bedrock metrics.
  - The guard over-blocks listed for factory-engineer.

## 8. Where things are

- **Original Phase 12:** the commits `b436878` and `6d487f9` are in the reflog. They can be inspected with `git show b436878` and `git show 6d487f9:docs/agent-runs/phase-12/human-gate.md`.
- **Follow-up:** the current working tree, which is the original plus all the changes above. A verified copy of every changed or new file (139 files) was saved to `/home/daniel/scholarchain-backups/phase12-followup-20261111.tar.gz` (sha256 `b40cdd765468d8cc5128bebd26ea632e715436fbb2330a6add67242fdb38c00e`).
- **commit-split.md:** an earlier plan to commit infra-engineer's files separately. It is kept as a record. How Phase 12 is finally committed is the human's decision.
