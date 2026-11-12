# ScholarChain infrastructure (Terraform)

Owner: infra-engineer. Reviewed by code-reviewer; every plan is signed by the human architect
before deploy-engineer applies it with `scripts/deploy.sh`. Nothing here is applied by an agent.

## Layout

| Path | Contents |
|---|---|
| `versions.tf`, `providers.tf`, `backend.tf` | Terraform `~> 1.17.0`, AWS provider `= 6.72.0`, required tags, S3 backend (partial) |
| `variables.tf`, `locals.tf`, `outputs.tf` | Inputs, derived values and toggle guards, outputs used by the scripts |
| `config.tf` | Reads `../config/scholarchain-config-<env>.yaml`, checks it against the infrastructure, uploads it for EMR |
| `foundation.tf` | Data KMS key, alert topic, USD budget, API-key secret container, cost-allocation tags |
| `network.tf` | VPC in two pinned AZs, public/app/data subnets, NAT toggle, endpoints, flow logs, security groups |
| `iam.tf` | Runtime, execution, loader, Neptune bulk-load, EMR, Step Functions and deployment roles |
| `data_lake.tf` | Zone buckets (raw, curated, graph, rag, reports, logs), artifacts, access logs |
| `dynamodb.tf`, `vectors.tf`, `neptune.tf` | The eight tables, the vector bucket and five indexes, the Neptune cluster |
| `emr.tf`, `workflow.tf` | EMR security configuration and scripts, SQS, the bounded-pipeline state machine (EMR stages, then loader and embedding tasks), EventBridge |
| `compute.tf`, `ingress.tf`, `observability.tf` | ECR, ECS, service and pipeline task definitions, services, Cloud Map, ALB, metrics, dashboard, alarms |
| `environments/*.tfvars` | Environment values (no secrets); `course-all-toggles.tfvars` is review-only |
| `backends/*.s3.hcl.example` | S3 backend settings, copied to `*.s3.hcl` after the state bucket exists |
| `bootstrap/state-backend/` | Separate root module that creates the state bucket (run once by a human) |
| `../emr/` | EMR bootstrap action and the stage script run by the state machine |
| `../config/scholarchain-config-<env>.yaml` | The deployment configuration of the environment (decision D1); `local-pipeline.env.example` holds the local placeholder values |

Every derived value cites its source in a comment: table keys from
`modules/storage/.../dynamodb/TableDesigns.scala`, vector index specs from
`modules/storage/.../vectors/VectorModel.scala` and the `s3Vectors` section of the configuration
contract, bucket zones from `modules/storage/.../s3/S3Layout.scala`, services and ports from
`modules/services/.../Mains.scala` and the example configuration.

## Deployment configuration (decision D1)

One committed file per environment, `infra/config/scholarchain-config-<env>.yaml` (owner
infra-engineer), is the configuration of every runtime of that environment:

| Runtime | How it gets the file |
|---|---|
| ECS services and pipeline tasks | build-engineer copies it into the services image at `/opt/scholarchain/config/scholarchain-config.yaml`; every task definition sets `SCHOLARCHAIN_CONFIG_FILE` to that path (`services_config_file`) |
| EMR pipeline stages | `config.tf` uploads the same file to `config/<env>/<sha256>/scholarchain-config.yaml` in the artifacts bucket; the state machine and the standing cluster name that key literally, and the bootstrap action refuses a download whose sha256 differs from the key |
| `scripts/run-bounded-pipeline.sh --local` | reads the file directly, with local placeholder values |

Every environment-specific value is a `${SCHOLARCHAIN_*}` placeholder (33 in the course file).
The core loader resolves the whole document, so Terraform supplies every placeholder:
`runtime_environment` for the services, and `pipeline_environment` for EMR and the pipeline
tasks. The pipeline environment differs only in the two services-binding run IDs, which it sets to
a fixed sentinel (`run-` and 64 zeros), because no pipeline stage reads them, the services bind to
runs that a pipeline run produces, and a constant value keeps the resolved configuration hash
(part of every pipeline run ID) stable.

`config.tf` refuses a plan when the file disagrees with the infrastructure: an unsupplied
placeholder, a `configVersion` other than `scholarchain-config-v1`, `hadoop.snapshots` keys other
than the five raw-zone dataset IDs, a malformed `hadoop.snapshots.dblp`, or a difference in the
vector dimension, distance metric or index names, the embedding and query-job queue visibility
timeouts, redrive counts and long-poll waits, the five service ports, or the Neptune port.

The approval binding follows from this. A configuration change is a reviewed plan (the S3 object
key and the state machine change) at a commit whose image contains the same file. The pipeline
script takes no `--config` in cloud mode: it refuses to run unless the file committed at the
approved commit has the checksum recorded in the deployment outputs (`pipeline_config.sha256`),
and the pipeline approval record binds that outputs file by `outputs_sha256`. This closes the
Phase 12 review finding M3.

## Raw-zone inputs (decision D2, raw-layout-v1)

Raw objects live at the raw bucket root in the dataset manifest layout
`<dataset_id>/snapshot_date=YYYY-MM-DD/` for `dblp`, `openalex`, `orcid`, `crossref` and
`opencitations`. `SCHOLARCHAIN_HADOOP_INPUT_ROOT` is `s3://<raw-bucket>/` (Hadoop refuses a key
prefix), and `SCHOLARCHAIN_DBLP_DTD_DIR` is `s3://<raw-bucket>/dblp/snapshot_date=<d>/`, where `<d>`
is `hadoop.snapshots.dblp` read from the configuration file, so the two cannot disagree. The EMR
instance role reads only `<dataset_id>/snapshot_date=*/*` in the raw bucket.

The course configuration's `hadoop.inputs` globs name the committed bounded samples in a
`samples/` directory of each snapshot prefix, the same globs that match
`modules/hadoop/local-raw-zone`, so a local and a cloud run read the same records. Before the
first cloud run the human uploads (with the deployment principal, SSE-KMS by bucket default):

| Local source | Raw-bucket prefix |
|---|---|
| `datasets/samples/dblp/` | `dblp/snapshot_date=2026-10-03/samples/` |
| the pinned `dblp-2023-06-28.dtd` (dataset manifest `objects`) | `dblp/snapshot_date=2026-10-03/` |
| `datasets/samples/openalex/` | `openalex/snapshot_date=2026-10-14/samples/` |
| `datasets/samples/crossref/` | `crossref/snapshot_date=2026-10-21/samples/` |
| `datasets/samples/opencitations/` | `opencitations/snapshot_date=2026-09-08/samples/` |

ORCID is not ingested in the course environment (`orcidSummaries: []`): the full ORCID input is a
tar.gz that the Hadoop input format cannot read. A larger input scope (for example the full dblp
release `dblp-2026-10-03.xml.gz`) is a reviewed configuration change with a cost estimate.

## Bounded pipeline stages (decision D5)

```text
ValidateRunInput (neptuneLoad is a boolean; false when enable_neptune is false)
-> CreateCluster -> HadoopStage -> EntityResolutionStage -> SparkStage -> TerminateCluster
-> ReadEntityResolutionRecord -> ReadSparkRecord -> CheckStageRecords
-> MetricsLoad -> NameIndexLoad -> EmbedEnqueue
-> EmbedWork (rerun after a wait while it exits 9, at most embed_work_max_iterations sessions)
[-> NeptuneLoadOptedIn -> NeptuneLoad   only when enable_neptune, and NeptuneLoad only when the
                                        run's approval record has neptune_load: true]
-> PipelineSucceeded
```

Every ECS state is followed by an exit-code check on its success output: the task's only
(essential) container must report exit code 0 (`Containers[0].ExitCode`; `containers[0].exitCode`
is accepted too, because the casing of the `.sync` output is not documented, a Phase 14 first-run
check). For embed-work, 9 goes to the rerun loop. Any other code fails as
`ScholarChain.LoadStageFailed`, and a missing exit code as `ScholarChain.TaskExitCodeMissing`. A
`States.TaskFailed` from the task is still caught as before.

The EMR cluster is terminated right after Spark, so the loader and embedding stages add no EMR
time. They run as ECS RunTask `.sync` on Fargate (no service, so zero idle cost) in the private
app subnets with the `loader-tasks` security group (gateway and interface endpoints, the NAT when
it exists, Neptune 8182), on the services image, under the `loader` role, whose policy is exactly
the union of the two entry-point interface tables (storage `StorageLoaderMain`, rag
`RagEmbeddingMain`). The Spark run directory is `graph/spark-graph-analytics/run=<id>/`, the
stage name of the Spark run manifest. Run IDs and canonical run directories come from the EMR
stage records (`reports/pipeline/<execution>/<stage>.json`, schema
`pipeline-stage-record-v2`), which the state machine reads and checks before any loader runs.

| Stage | Task (CPU / memory) | Bound (in-container `timeout`; the state adds 300 s for start) |
|---|---|---|
| Each EMR step | transient cluster | `emr_stage_timeout_minutes` = 60 |
| `metrics-load`, `name-index-load` | storage-loader, 1 vCPU / 4 GB | `loader_task_timeout_seconds` = 1800 s |
| `neptune-load` | storage-loader, 1 vCPU / 4 GB | `neptune_load_max_wait_seconds` + 900 = 2700 s |
| `embed-enqueue` | embed-enqueue, 1 vCPU / 4 GB | `embed_enqueue_timeout_seconds` = 3600 s |
| `embed-work` (per session) | embed-work, 1 vCPU / 2 GB | `embed_work_max_duration_seconds` + visibility 1200 + 60 = 2160 s |

Every task's first command word is its wall-clock bound, run through `timeout --signal=TERM
--kill-after=60`, so a hung task ends even if Step Functions cannot stop it. Any non-zero exit fails
the execution, except embed-work's exit 9, which is retried after `embed_work_retry_wait_seconds`
(1200 s) up to `embed_work_max_iterations` (3) sessions and then fails as
`ScholarChain.EmbeddingIncomplete`. The toggle guards require the wait to be at least
`embedding_queue_visibility_seconds` (1200), so messages a session left in flight are visible
again when the next session starts. Rejected records fail a stage at `loader_max_rejects` = 0 and
dead letters at `embed_work_max_dead_letters` = 0. `pipeline_timeout_minutes` (620) is a backstop
that the toggle guards require to cover the sum of the stage bounds plus the RunTask start-failure
retry waits (`AmazonECS.Unknown`, at most 60 + 120 s of waiting per ECS launch, which only happen
when a task could not start): 563 minutes with the course defaults (6 ECS launches), 616 with
Neptune (7). `scripts/run-bounded-pipeline.sh` waits at most `--max-wait-minutes` (default 640)
for the execution. The toggle guards also refuse `neptune_load_poll_interval_seconds` above
`neptune_load_max_wait_seconds`, which neptune-load would otherwise reject at run time.

### Neptune: one graph run per cluster (opt-in, last)

- **One graph run per cluster.** The storage loader takes a put-if-absent lock, the
  ArtifactRegistry item (`neptune-graph/<cluster identifier>`, `CURRENT`), whose `runId` is the
  first graph run it loads. That run holds the cluster for ever. Every pipeline run has a new
  code version `P`, so it also has a new graph run ID.
- **CONFLICT behaviour.** neptune-load for any other graph run fails with CONFLICT (exit 8) after
  writing its load files under `graph/neptune-load/run=<id>/` (put-if-absent) and before any load
  claim or Neptune submission. In the state machine that is `ScholarChain.LoadStageFailed`.
  Because NeptuneLoad is the last stage, the metrics, name-index and embedding stages have already
  completed when it fails.
- **Opt-in.** The per-run approval record must say `neptune_load: true` or `neptune_load: false`
  (a missing or other value is refused). `true` is accepted only when the deployment has
  `enable_neptune`, and only when one consistent DynamoDB `GetItem` of the lock item, run under the
  pipeline-operator principal before the execution starts, finds no item. A held lock or a failed
  read refuses the run. The record's value reaches the state machine as `neptuneLoad`;
  `ValidateRunInput` refuses a non-boolean value (and `true` without `enable_neptune`) before any
  EMR spend. With `false`, the run skips NeptuneLoad and succeeds after embeddings.
- **Replacing the graph.** Loading a different graph run needs a graph reset: clearing the Neptune
  cluster's data and the lock item. That is data destruction. The human architect approves and
  executes it; no agent runs it, and no repository script performs it. Until then, every run uses
  `neptune_load: false`.
- **A failed load is not resumable.** A NeptuneLoad that fails after the lock is taken (exit 5, 6
  or 7, or the execution's own timeout firing during NeptuneLoad) leaves the cluster held by an
  incomplete, possibly partially loaded graph run. The pipeline cannot resume it: a new run has a
  new commit `P` and so a new graph run ID, and the pre-run check refuses a held lock. Recovery is
  the same human-approved, human-executed graph reset.
- **Residual race.** The pre-run check and the load are minutes apart. If another run took the lock
  in between, NeptuneLoad still fails with CONFLICT, after the other stages. Run one pipeline at a
  time.

## Remote state

`backend.tf` declares a partial S3 backend. The human creates the state bucket once with
`bootstrap/state-backend` (versioned, SSE-KMS, public access blocked, TLS-only, deletion denied),
writes `backends/<env>.s3.hcl` from its `backend_config` output, and commits it. Locking uses the
S3 lock object (`use_lockfile = true`); the S3 backend's DynamoDB locking is deprecated, so there
is no lock table. Phase 12 plans use `scripts/plan.sh --local-backend`, which plans in a private
temporary copy against an empty local state and is refused by `deploy.sh`.

## Plan, apply and cleanup

```text
scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders   # review
scripts/plan.sh --env course --local-backend --all-toggles --readonly-profile --review-placeholders
scripts/plan.sh --env course                       # deploy path (S3 backend), human signs checksum
scripts/deploy.sh --env course --plan-dir <dir> --approval-record <committed file>   # deploy-engineer
scripts/cleanup.sh --env course --dry-run          # inventory only
scripts/cleanup.sh --env course --execute --confirm course/<account>   # human architect only
```

`scripts/plan.sh` records in `metadata.json` the commit, dirty flag, target account (read with
`sts get-caller-identity` and required to be in `allowed_account_ids`) and Region, the plan file
and directory, the checksum and the counts; `summary.json` adds every action on a stateful
resource type, the deletions or replacements among them, IAM changes with per-action counts and
high-cost creations. The full plan output is printed and kept in `plan.log`. All scripts, their
inputs and their evidence are listed in `scripts/README.md`.

### Human approval flow for a deployment (exact order)

A commit cannot contain its own SHA, so the approval is a separate, later commit that changes
nothing but the approval record. `scripts/deploy.sh` (and the cloud mode of
`scripts/run-bounded-pipeline.sh`) checks this binding and fails closed on any other drift.

1. **Commit the code** (commit `C`). From that clean commit build the services image
   (`sbt dockerLocal`, tagged `scholarchain-services:<C>`) and, for pipeline runs, the job jars
   (`sbt packageJobs`).
2. **Plan** at `C` from the clean tree with the S3 backend: `scripts/plan.sh --env course`.
   `metadata.json` in the plan directory records `git_sha: C`, `tree_dirty: false`,
   `image_tag: C` and the plan checksum; the plan directory is under `.terraform/` (gitignored),
   so the tree stays clean.
3. **Commit the approval record** (commit `A`, a child of `C`). Write
   `docs/agent-runs/phase-NN/plan-approval.md` with one `key: value` per line:
   `environment`, `region`, `account_id`, `git_sha` (= `C`, copied from `metadata.json`),
   `plan_sha256`, `cost_bound_usd`, `approved_by`. Commit **only** that file. A deployment record
   never approves a pipeline run (see the next section).
4. **Deploy** at `A`: deploy-engineer runs
   `scripts/deploy.sh --env course --plan-dir <plan dir from step 2> --approval-record docs/agent-runs/phase-NN/plan-approval.md`.
5. **Commit the deployment evidence** that deploy.sh wrote to `reports/deployments/<D>/`
   (untracked, so the tree is dirty until then): `deployment.json` (with the ECR image digest),
   `pre-deploy-state.json`, `outputs.json`, `deployed-images.json` (image digest, every task
   definition's family and revision, the digests the running tasks report), `smoke-test.json`
   and `apply.log`. Owner of that path: deploy-engineer.

When the plan enables services and ingress, deploy.sh also requires `SCHOLARCHAIN_SMOKE_API_KEY`
and `SCHOLARCHAIN_API_BASE_URL` (the https host the certificate names) before any mutation: the
smoke test then runs one real bounded query, fetches the evidence of a cited claim, checks the
idempotent replay and an expected error path (`scripts/smoke-test.sh` header). The ALB routes only
`/v1/...` paths, so `/readyz` is not reachable from outside; health is the ALB target health of
each API (outputs `api_target_groups`), and readiness is shown by the served API requests. This
inference is an accepted limitation (human decision 2026-11-11, Phase 13 repair 01): no readiness
route is exposed and the target groups keep their `/healthz` check; graph-api's readiness is not
verified by the smoke test. See `scripts/README.md` "Known limitation".

The script refuses (exit 20, 21, 22 or 23, before any mutation) if the tree is dirty; if the plan
was local-backend, review-variant, dirty or placeholder; if the plan checksum differs from the
metadata or the record; if the record's `git_sha` differs from the plan's; if the record is a
symbolic link, is not committed as a regular file, differs from its committed blob, or lives
outside `docs/agent-runs/`; if HEAD does not descend from `C`; or if `git diff C HEAD` lists any
path other than the record. Any later code or infrastructure commit therefore requires a new plan
and a new approval. Record fields are read from the blob committed at HEAD, not the working file.

### Human approval flow for a bounded pipeline run (exact order)

One record authorizes **one** cloud run of `scripts/run-bounded-pipeline.sh`, at one commit `P`,
against one committed outputs file, before an expiry.

1. A deployment is live and has egress for EMR and the Fargate loader tasks (`enable_nat` or
   `enable_interface_endpoints`), the raw-zone inputs are uploaded (see "Raw-zone inputs"), and
   its evidence, at least `reports/deployments/<D>/outputs.json`, is committed together with any
   earlier pipeline-run evidence. Call that commit `P`; the tree is clean at `P`.
2. At `P`, from the clean tree: `sbt clean packageJobs`. Every job jar must carry
   `ScholarChain-Git-Sha: <P>`, `ScholarChain-Git-Dirty: false` and its `ScholarChain-Job` name in
   `META-INF/MANIFEST.MF` (contract in `scripts/lib/provenance.sh`), and be newer than `P`'s
   commit time and every tracked build input. `clean` matters: a cached assembly keeps an older
   modification time and an older manifest.
3. Write a new record, for example `docs/agent-runs/phase-NN/pipeline-approval-<run_id>.md`, and
   commit **only** that file (commit `R`, a child of `P`):

   ```text
   environment: course
   region: us-east-1
   account_id: <12 digits>
   git_sha: <P>
   outputs_sha256: <sha256sum of reports/deployments/<D>/outputs.json>
   run_id: <6-40 characters of a-z, 0-9 and '-', new for every run>
   expires_utc: <YYYY-MM-DDTHH:MM:SSZ, at most 72 hours after commit R>
   cost_bound_usd: 25
   approved_by: <name>
   pipeline_run_approved: true
   neptune_load: <true|false>
   ```

   `neptune_load` is required: `true` opts this run in to the Neptune load, which is accepted only
   for a deployment with `enable_neptune` whose cluster holds no graph run yet (see "Neptune: one
   graph run per cluster"); otherwise write `false`.

4. **Run** at `R`: deploy-engineer runs
   `scripts/run-bounded-pipeline.sh --env course --approval-record <record> --outputs-file reports/deployments/<D>/outputs.json`
   (no `--config`: the run uses the deployed configuration, and the script refuses unless the
   committed `infra/config/scholarchain-config-course.yaml` matches `pipeline_config.sha256` in the
   outputs file).
5. Commit the run's evidence (`reports/deployments/pipeline-runs/<stamp>-<P12>-<run_id>/`,
   `run-manifest.json` schema `bounded-pipeline-run-v5`: dataset snapshots, start time, per-stage
   run IDs and output directories, stage-record and EMR log prefixes, configuration checksum,
   jar provenance) before any further run. The next run repeats steps 1-4 with a new `P`, new jars and a new `run_id`.

What the pipeline record's `git_sha` names: `P`, the commit whose tree the jars were built from.
It is also the run's code version, which every stage record and output carries. The services
image stays at the deployment's commit `C` (`image_tag` in the outputs file, copied to the run
manifest as `deployedImageTag`). `P` may differ from `C` only by committed evidence and records.
The loader and embedding tasks run image `C` and read what `P`'s job jars wrote, so any other
change could break a stage after the EMR spend. The script enforces this: it refuses when
`git diff --name-only --no-renames C P` lists any path outside `reports/**` and
`docs/agent-runs/**`, and prints every refused path. A code, build, schema, configuration,
Terraform or script change needs a new deployment plan first. `--no-renames` makes a file moved
from the code into `reports/` count by its old path too. `C` must be present in the local
repository. The run manifest records the C..P paths as `deployedCommitDiff`.

Why a separate record instead of allowing evidence paths in the binding diff: the outputs file is
the script's trust root for the artifacts bucket, KMS key, state machine and account. If
`reports/deployments/**` were allowed to differ from the approved commit, the outputs file (or a
new one) could change after approval without re-approval, and a path allowlist widens what passes
the one binding rule shared by `deploy.sh` and the pipeline. A per-run record names the commit
that already contains the evidence and binds the outputs file by checksum, and the one-run bound
below needs a fresh record per run anyway (one `run_id`), so this costs no extra human step.

Run bound: the execution is named `run-<P12>-<run_id>`. The script refuses if a committed run
manifest already records that `run_id`, if an execution of that name exists (read-only
`DescribeExecution`), or if `expires_utc` has passed or is more than 72 hours after the record's
commit. Step Functions itself refuses a second STANDARD execution with the same name for 90 days
after the first closes, so StartExecution cannot start a second run from one record within its
validity even if the script's own checks were bypassed. Cost of one run (estimates, m5.xlarge at
USD 0.24/h per node from the toggle table): with the defaults (primary plus at most 3 nodes, about
USD 0.99/h including 64 GiB gp3 per node, three EMR steps of at most 60 minutes each, and a 1-hour
idle tail that applies only when termination fails) about USD 4 of EMR, plus the loader and
embedding stages (under USD 0.30 of Fargate and under USD 0.31 of Bedrock tokens at their
bounds; see "Cost"); with every EMR variable at its validated maximum (primary plus 6 nodes,
128 GiB each, three 240-minute steps, 2-hour idle tail) about USD 25 of EMR, the whole monthly
bound. Raising `emr_stage_timeout_minutes`, `pipeline_timeout_minutes`,
`emr_max_capacity_instances`, `emr_ebs_size_gb`, `emr_idle_timeout_seconds` or any loader or
embedding bound is a reviewed expensive scale change.

The script refuses (exit 20, 21, 22 or 24, before any upload or execution) if the tree is dirty;
if the record is not a committed regular file under `docs/agent-runs/` identical to its blob, lacks
a key, has expired or reuses a `run_id`; if `git diff P HEAD` lists any path other than the record;
if the outputs file is not committed under `reports/deployments/` or its checksum differs; if the
Region or account disagree; or if any job jar fails the provenance checks.

### Human approval flow for an experiment run (exact order)

`scripts/run-experiment.sh` mirrors the pipeline flow: one record authorizes **one** run of one
committed manifest at one commit `E`, before an expiry. The manifest schema (JSON, six kinds for
the specification's experiments A-F, bounded integer parameters only, no command, path, URL or
shell fragment) is in the header of `scripts/lib/experiment.sh`; command lines, inputs and outputs
are in `scripts/README.md`.

1. experiment-engineer commits `experiments/<id>/manifest.json`. For kinds A-C
   (`pipeline-baseline`, `pipeline-burst`, `embedding-backlog`) the measured pipeline run's
   evidence (`reports/deployments/pipeline-runs/<run>/run-manifest.json`) is already committed;
   the pipeline run itself is started by deploy-engineer under its own record. Call that commit
   `E`; the tree is clean at `E`. `scripts/run-experiment.sh --validate-manifest <file>` checks
   the manifest offline.
2. The human writes a new record, for example
   `docs/agent-runs/phase-NN/experiment-approval-<run_id>.md`, and commits **only** that file
   (commit `R`, a child of `E`):

   ```text
   experiment_id: <id>
   manifest_path: experiments/<id>/manifest.json
   manifest_sha256: <sha256sum of the manifest>
   git_sha: <E>
   environment: course
   region: us-east-1
   account_id: <12 digits>
   outputs_sha256: <sha256sum of reports/deployments/<D>/outputs.json>
   pipeline_run_manifest_sha256: <sha256sum of the pipeline run manifest; kinds A-C only>
   run_id: <6-40 characters of a-z, 0-9 and '-', new for every run>
   expires_utc: <YYYY-MM-DDTHH:MM:SSZ, at most 72 hours after commit R>
   cost_bound_usd: <equal to the manifest's costBoundUsd, at most 25>
   approved_by: <name>
   experiment_run_approved: true
   failure_trigger: <optional; kind failure-recovery only>
   ```

   `failure_trigger` is optional and accepted only for kind `failure-recovery`: 1-64 characters
   of `[A-Za-z0-9._-]` naming the approved safe failure that the human triggers during the
   observation window (for example `stop-one-query-worker-task`). It is recorded as
   `runIds.failureTrigger` in `run-record.json` and never executed. Any other kind, or another
   grammar, is refused at the approval gate (exit 21).

3. experiment-engineer runs, at `R`,
   `scripts/run-experiment.sh --manifest experiments/<id>/manifest.json --approval-record <record> --outputs-file reports/deployments/<D>/outputs.json`
   (plus `--pipeline-run-manifest <file>` for kinds A-C). `--dry-run` runs every gate and stops.
4. The raw results in `experiments/<id>/raw/<run_id>/` (immutable: an existing directory is
   refused, exit 26) are committed before any later run. A failed run still writes
   `run-record.json` with status FAILED, the reason and the start and end times, also after an
   unplanned exit or a signal (INT, TERM, HUP), through the run guard in
   `scripts/lib/experiment.sh` (exit 72). Raw results with secret-like text are recorded FAILED
   (locations only, never the text) before any SUCCEEDED record is written.

The script refuses (exit 20, 21, 22, 25 or 26, before any experiment traffic) if the tree is
dirty; if the manifest is not committed at `experiments/<id>/manifest.json` or is invalid; for
kind `retrieval-modes`, which the deployed API cannot express (query-request-v1 has no retrieval
mode); if the record is not a committed regular file under `docs/agent-runs/` identical to its
blob, lacks a key, disagrees with the manifest (path, sha256, ID, environment, Region, cost bound),
has expired, or reuses a `run_id`; if `git diff E HEAD` lists any path other than the record; if
the outputs file or the pipeline run manifest is not committed with the recorded checksum; or if
the caller's account differs from the record and the deployment. Query-load cost is bounded before
the run: levels x requests x USD 0.10 (the per-question bound above) must not exceed the
manifest's `costBoundUsd`.

### Rollback path

`scripts/rollback.sh` never calls `ecs:UpdateService` itself, and the release-deployer role has
no `ecs:UpdateService` grant: UpdateService has no IAM condition key for the desired count, so a
direct grant could scale a service past `max_tasks_per_service`. Rollback starts the
`<prefix>-service-rollback` state machine (`workflow.tf`) once per service. Its only task passes
`Cluster` (fixed), `Service` and `TaskDefinition` to UpdateService and nothing else, and its role
accepts only task definitions of this stack's families, so desired counts and network settings
stay as Terraform declared them. Authorization is either deploy.sh's own failed deployment
(`deployment.json` in state `VERIFICATION_FAILED`, under 2 hours old, and the failed revision
live in ECS) or a committed human approval record bound to the state file's checksum.

### Standing EMR cluster replacement

`bootstrap_action` arguments force replacement of `aws_emr_cluster`. The standing cluster
(`enable_emr`) therefore installs the release named by `emr_standing_code_version`, not
`image_tag`, so a plan at a new commit does not touch it. Changing `emr_standing_code_version`
(or the release label, instance types, security configuration, pipeline environment key, or the
configuration file, whose sha256 is part of the configuration key)
replaces the cluster and loses HDFS and node-local data; all job inputs, outputs and stage
records live in S3, so nothing durable is lost. `scripts/plan.sh` lists the replacement under
"stateful deletions or replacements" for the human to see before signing.

`cleanup_mode` is the explicit cleanup switch: outside it, DynamoDB tables, Neptune and the ALB
have deletion protection, buckets deny `s3:DeleteBucket`, the vector bucket denies index and
bucket deletion, and nothing is force-destroyed. Only `scripts/cleanup.sh` sets it. Its
cleanup-mode step refuses to apply a plan that would delete or replace anything; pass the
deployment's extra variable files with `--var-file` so the plan matches the deployed stack.

### Cleanup policy

`scripts/cleanup.sh --dry-run` lists every target first (T1 state, T2 tagged resources, T3 active
EMR clusters, executions and tasks, T4 bucket contents including all object versions, and T5 the
tagged resources grouped by the specification's cleanup categories with the treatment of each). It
makes only read calls and writes only the local inventory. With nothing deployed it is still
meaningful: it records the empty "before" baseline (every section absent or empty).

| Category | Treatment by `--execute` |
|---|---|
| Ephemeral EMR resources | running pipeline executions stopped, active environment clusters terminated (X1); EMR configuration destroyed (X3) |
| ECS services and tasks | pipeline tasks stopped (X1); services, task definitions and cluster destroyed (X3) |
| Load balancers and networking | ALB (deletion protection lifted in X2), VPC, subnets, NAT, endpoints destroyed (X3) |
| Neptune | deletion protection lifted (X2), cluster destroyed (X3) |
| DynamoDB tables | deletion protection lifted (X2), tables destroyed (X3) |
| S3 Vectors indexes and bucket | deletion denial lifted (X2), destroyed (X3) |
| Optional OpenSearch | not part of this stack |
| ECR images | repository and images destroyed (X3) |
| S3 buckets and retained evidence | emptied (all versions) and destroyed (X3); the evidence required for grading is in Git, so `--execute` refuses a dirty tree (everything committed first) |
| Terraform state | kept: the state bucket belongs to `bootstrap/state-backend`, which cleanup never touches |
| KMS and Secrets Manager | the data key enters its 7-day deletion window (X4 lists it as retained); the API-key secret is deleted without a recovery window (`recovery_window_in_days = 0` in cleanup mode; it holds only key digests) |

Preserved on purpose: the Git history (all inventories, deployment and pipeline evidence,
experiment raw results, archives and phase records), the remote state, and the KMS key during its
window. The before and after inventories are written to
`reports/deployments/cleanup/<stamp>/` and committed by the human, who explains every retained
resource. Cloud copies of logs and reports are deleted only after their evidence is committed;
if the instructor requires another archival location first, the human archives there before
running `--execute`.

## Cost (estimates)

Human decision: USD 25 per month. All figures are **estimates** for us-east-1, on-demand, without
free-tier credits unless stated. Sources: the AWS Price List API (`pricing:GetProducts`, read on
2026-11-08) for NAT gateway, interface endpoint, ALB, Neptune instance and EMR/EC2 rates; the AWS
Fargate pricing page example (per-second rates) for Fargate; the remaining rates (KMS, Secrets
Manager, public IPv4, CloudWatch, ECR, S3, Neptune storage and I/O, Neptune Serverless Standard)
are AWS list prices that were not re-read in this phase and are marked UNVERIFIED. Monthly figures
use 730 hours.

### Course defaults (every toggle off, every service at 0 tasks)

| Item | Estimate per month |
|---|---|
| KMS customer managed key (1) | USD 1.00 (UNVERIFIED list price) |
| Secrets Manager secret (1) | USD 0.40 (UNVERIFIED) |
| S3 storage and requests (bounded samples, under 1 GB) | under USD 0.10 |
| DynamoDB on-demand (8 tables, idle) and PITR on near-empty tables | about USD 0 |
| S3 Vectors (idle storage) | about USD 0 |
| CloudWatch alarms: 6 alarms = 4 standard alarm metrics + 2 DynamoDB throttle Metrics Insights alarms analyzing up to 16 metrics (8 tables each) = up to 20 alarm metrics | USD 0 to 1.00 with the 10 free alarm metrics; up to USD 2.00 without them (USD 0.10 per alarm metric-month, UNVERIFIED list price) |
| CloudWatch dashboard (1, more than 50 metrics), empty log groups | USD 0 to 3.00 (UNVERIFIED) |
| ECR storage (up to 10 images of about 0.3 GB, once pushed) | up to USD 0.35 |
| VPC flow logs to S3 (idle VPC) | under USD 0.05 |
| Step Functions (pipeline and service-rollback state machines), EventBridge, SNS, SQS, Budgets (idle) | about USD 0 |
| **Total** | **about USD 1.50 to 6.90** |

Alarm billing is per alarm metric, not per alarm: a metric-math alarm is billed for each metric
in its expression and a Metrics Insights query alarm for each metric its query analyzes
(https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/cloudwatch_billing.html). The two
service alarms (5 and 6 metrics) exist only with `enable_services` and add 11 alarm metrics
(about USD 1.10/month) while it is on.

### Toggles (incremental, while enabled)

| Toggle | Hourly | 730 h | Notes |
|---|---|---|---|
| `enable_nat` | USD 0.050 | USD 36.50 | NAT USD 0.045/h (Price List) + EIP public IPv4 USD 0.005/h (UNVERIFIED) + USD 0.045/GB processed |
| `enable_interface_endpoints` (11 endpoints, 1 subnet) | USD 0.110 | USD 80.30 | USD 0.01 per endpoint per subnet-hour (Price List) + USD 0.01/GB; 2 subnets double it |
| `enable_services`, per service at 1 task, 0.5 vCPU / 1 GB | USD 0.0247 | USD 18.02 | query-api, graph-api, query-worker; vCPU USD 0.04048/h, GB USD 0.004446/h (Fargate page) |
| `enable_services`, per service at 1 task, 0.25 vCPU / 0.5 GB | USD 0.0124 | USD 9.01 | jobs-api, evidence-api, explain-api |
| `enable_services`, all six at 1 task | USD 0.111 | USD 81.10 | plus Cloud Map hosted zone USD 0.50/month and Container Insights metrics (UNVERIFIED) |
| `enable_ingress` (ALB) | USD 0.041 | USD 29.57 | USD 0.0225/h + at least 1 LCU at USD 0.008/h (Price List) + 2 public IPv4 at USD 0.005/h |
| `enable_neptune`, db.t4g.medium writer | USD 0.093 | USD 67.89 | Standard (Price List); + storage USD 0.10/GB-month, I/O USD 0.20/million (UNVERIFIED); CPU credits USD 0.15/vCPU-h above baseline |
| `enable_neptune` with `neptune_serverless`, minimum 1 NCU | about USD 0.16 | about USD 117 | Standard NCU rate UNVERIFIED (the Price List page returned only I/O-Optimized, USD 0.217/NCU-h) |
| `enable_emr` or one pipeline run: primary + 1 core m5.xlarge | USD 0.494 | USD 361 | 2 x (EC2 USD 0.192 + EMR USD 0.048) (Price List) + 2 x 64 GB gp3 at USD 0.08/GB-month (UNVERIFIED); at the maximum of 3 core/task nodes about USD 0.99/h |
| Amazon Bedrock, services (Claude Haiku 4.5, US inference profile; D3) | per token | n/a | USD 1 per million input and USD 5 per million output tokens (list price, UNVERIFIED, not re-read). One model call is bounded by `ragRuntime.maxInputTokens` 24000 and `maxOutputTokens` 2048, about USD 0.034; with `operations.maxWorkflowRetries` 2, at most 3 calls per call site and question, about USD 0.10. Only while `enable_services` serves queries |

### Per pipeline run: loader and embedding stages (estimates)

Fargate rates from the toggle table (vCPU USD 0.04048/h, GB USD 0.004446/h): 1 vCPU / 4 GB is
USD 0.0583/h (storage-loader, embed-enqueue), 1 vCPU / 2 GB is USD 0.0494/h (embed-work). Titan
Text Embeddings V2: USD 0.02 per million input tokens (list price used by rag's
`estimatedUsdAtListPrice`, not re-read in this phase, UNVERIFIED). The tasks exist only during a run.

| Item | Course sample (typical, estimate) | Bound (every stage at its timeout) |
|---|---|---|
| metrics-load, name-index-load, embed-enqueue (4 GB) | about 5 minutes each: USD 0.015 | 2100 + 2100 + 3900 s: USD 0.13 |
| neptune-load (only with `enable_neptune`; Neptune itself is the toggle row above) | about 5 minutes: USD 0.005 | 3000 s: USD 0.05 |
| embed-work (2 GB) | one session of a few minutes: USD 0.004 | 3 sessions of 2460 s: USD 0.10 |
| **Fargate subtotal** | **about USD 0.02-0.03** | **USD 0.23, or 0.28 with Neptune** |
| Titan V2 tokens | a few hundred text units, about 0.1 million tokens: under USD 0.01 | 3 sessions x (`embed_work_max_input_tokens` 5,000,000 + overshoot 81,920) = 15.25 million tokens: USD 0.31. embed-enqueue also refuses a run whose estimate exceeds `embedding_max_estimated_tokens` (10 million, USD 0.20) before anything is queued |

So one run costs about USD 4 of EMR plus under USD 0.05 of loading and embedding for the course
sample, and at most about USD 0.60 of loading and embedding at every bound. Interface endpoints or
the NAT gateway must be enabled for the run (toggle rows above); they dominate the non-EMR cost
while enabled (USD 0.05-0.11 per hour).

A bounded demonstration (NAT, all six services at 1 task, ALB and Neptune for 3 hours, plus one
one-hour pipeline run) is therefore about USD 0.88 + USD 0.50 = USD 1.40 before Bedrock tokens.
Any always-on expensive tier alone exceeds the USD 25 bound, which is why each is a reviewed
toggle and `scripts/cleanup.sh` removes them afterwards.
