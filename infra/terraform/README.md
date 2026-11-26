# ScholarChain infrastructure (Terraform)

Owner: infra-engineer. Reviewed by code-reviewer; every plan is signed by the human architect
before deploy-engineer applies it with `scripts/deploy.sh`. Nothing here is applied by an agent.

## Layout

| Path | Contents |
|---|---|
| `versions.tf`, `providers.tf`, `backend.tf` | Terraform `~> 1.17.0`, AWS provider `= 6.72.0`, required tags, S3 backend (partial) |
| `variables.tf`, `locals.tf`, `outputs.tf` | Inputs, derived values and toggle guards, outputs used by the scripts |
| `config.tf` | Reads `../config/scholarchain-config-<env>.yaml`, checks it against the infrastructure and against the course input that `pipeline_input` names (`../config/inputs/`), uploads it for EMR |
| `foundation.tf` | Data KMS key, alert topic, USD budget, API-key secret container, cost-allocation tags |
| `network.tf` | VPC in two pinned AZs, public/app/data subnets, NAT toggle, endpoints, flow logs, security groups |
| `iam.tf` | Runtime, execution, loader, Neptune bulk-load, EMR, Step Functions, deployment and experiment-operator roles |
| `data_lake.tf` | Zone buckets (raw, curated, graph, rag, reports, logs), artifacts, access logs |
| `dynamodb.tf`, `vectors.tf`, `neptune.tf` | The eight tables, the vector bucket and five indexes, the Neptune cluster |
| `emr.tf`, `workflow.tf` | EMR security configuration and scripts, SQS, the bounded-pipeline state machine (EMR stages, then loader and embedding tasks), EventBridge |
| `compute.tf`, `autoscaling.tf`, `ingress.tf`, `observability.tf` | ECR, ECS, service and pipeline task definitions, services (fixed-count and autoscaled), Application Auto Scaling targets and policies, Cloud Map, ALB, metrics, dashboard, alarms (including API p95 latency) |
| `tests/scaling_alarms_experiment.tftest.hcl` | Phase 15 work order 02: the autoscaling switch and policies, the API latency alarms, and the experiment-operator role's exact read actions and KMS conditions. A mocked-provider plan (no AWS call) run by `scripts/tests/test-terraform-scaling.sh`, which also mutation-checks it |
| `tests/dashboard_body.tftest.hcl` | Phase 15 work order 19: the rendered CloudWatch dashboard body follows the documented body structure (each `metrics` entry an array of strings with an optional final rendering object, documented rendering keys, unique ids, at most one Metrics Insights query per metrics array, grid bounds, Region, view, period, stat, no overlap). Deploy 1 failed at PutDashboard because `flatten()` had removed every nesting level of the autoscaled-services rows. A mocked-provider plan (no AWS call) run by `scripts/tests/test-terraform-dashboard.sh`, which also mutation-checks it |
| `dns.tf` | API hostname: the DNS-validated ACM certificate, its validation record and (with `enable_ingress`) the alias record to the ALB, in the human-owned hosted zone (read with a data source, never managed) |
| `tags.tf`, `tests/tags.tftest.hcl` | Tag guard (Phase 14 repair 05): a plan fails when any tag key or value Terraform sends (provider default tags, RunJobFlow tags, every resource `tags`) has a character outside letters, digits, space and `+ - = . _ : /` (the DynamoDB set, the strictest of the tagged services), is too long, or starts with `aws:`, or when a resource would send more tags (provider default tags included) than its service allows: 10 for an S3 object, 50 otherwise (repair 06). The root variable `tag_guard_probes` is test input only (extra tag maps audited as if a resource of the named type sent them); no environment file sets it and no resource receives it. The test file is a mocked-provider plan (no AWS call) run by `scripts/tests/test-terraform-tags.sh` |
| `tests/state_machine_kms.tftest.hcl` | State machine KMS guard (Phase 14 repairs 12 and 13): for Step Functions' own use of the data key, each state machine's role may use the key (`kms:Decrypt`, `kms:GenerateDataKey`) only with `kms:EncryptionContext:aws:states:stateMachineArn` = its own ARN (built in `locals.tf`, not read from the resource), never with a `kms:ViaService` condition naming Step Functions, which never matches the execution role's direct KMS calls. Any other grant of those actions on the key in the role's policy must carry that encryption-context condition or a `kms:ViaService` condition naming another service (the pipeline role's `DecryptStageRecords`, `kms:Decrypt` through S3, is one); an unconditioned grant fails. The only other accepted shape is the log-delivery statement (repair 14): `kms:GenerateDataKey` only, with StringLike `kms:EncryptionContext:SourceArn` = this account's and Region's CloudWatch Logs ARNs, exactly one per role; and the key policy's only `delivery.logs.amazonaws.com` statement is `kms:Decrypt` with that same condition. EMR encryption with the data key (repairs 17 and 18): the pipeline role's only EMR statement is exactly `kms:Decrypt` and `kms:GenerateDataKey` with StringEquals `kms:ViaService` = `elasticmapreduce.<region>.amazonaws.com` (mandatory) and StringLikeIfExists `kms:EncryptionContext:aws:elasticmapreduce:clusterId` = `j-*` (the grant assertion accepts EMR only in that shape; plain StringLike fails), the key policy has exactly four EMR service-principal statements, the two documented ones each as a pair with mandatory `aws:SourceArn` in one and mandatory `aws:SourceAccount` in the other and every other documented key checked with `...IfExists`, the EMR service role's `kms:CreateGrant` requires `kms:GrantIsForAWSResource`, and the EMR roles keep their unconditioned log and local-disk prerequisites. A mocked-provider plan (no AWS call) run by `scripts/tests/test-terraform-state-machine-kms.sh` |
| `tests/emr_release.tftest.hcl`, `tests/emr_release_guard.tftest.hcl` | EMR release guard (Phase 14 repair 14): the transient and standing clusters request only applications that the release label offers, as recorded from `emr DescribeReleaseLabel` in `local.emr_release_applications` (`workflow.tf`); preconditions on the pipeline state machine and the standing cluster refuse anything else at plan time. The cluster tags, VPC, app subnets and EMR security groups carry `for-use-with-amazon-emr-managed-policies = true`. Mocked-provider plans (no AWS call) run by `scripts/tests/test-terraform-emr-release.sh` |
| `tests/emr_network.tftest.hcl` | EMR network guard (Phase 14 repairs 19 to 21): the EMR primary and core groups have the documented private-subnet egress (all traffic to both EMR instance groups, TCP 443 to the service-access group that EMR's service VPC endpoint uses, TCP to the S3 prefix list, TCP 443 to the interface endpoints) plus TCP 443 to 0.0.0.0/0 when the NAT gateway exists. The planned security-group rules that name an EMR group, as the rule's group or as its referenced group, must be exactly that set (TCP 0-65535 to the S3 prefix list) plus the interface endpoints group's TCP 443 ingress from primary and core, with no duplicate (EMR writes their inbound rules). Since repair 21 the assertion leaves a rule out only when both its group and its referenced group are known non-EMR mock IDs, so a rule on a literal `sg-` ID, a variable or a data-source ID is compared too. The assertion reads only the rule resources listed in its rule-coverage block; what keeps that list complete is the static text scan of `infra/terraform/*.tf` in `scripts/tests/test-terraform-emr-network.sh` (N1), which refuses an `aws_vpc_security_group_ingress_rule` or `aws_vpc_security_group_egress_rule` resource (any name Terraform accepts) missing from the list, any `aws_security_group_rule` resource, any inline `ingress` or `egress` block, attribute or `dynamic` block in an `aws_security_group` or `aws_default_security_group`, any `*.tf.json` file, any `module` block, any `resource` or `data` header not in the `terraform fmt` form, any literal `sg-` ID in a `.tf` or environment file, and any `aws_security_group(s)` data source. Residuals, covered by code review only: the scan reads text, not HCL (it fails closed on the forms it does not parse, as listed); it does not look for rules created by other means (a provisioner, another resource type that writes rules); and the assertion compares only the rule instances of the mocked plan with the tested variable files, so a rule whose `count` or `for_each` is empty under the mock is not compared. Preconditions on the pipeline state machine and the standing cluster (`local.emr_egress_violations`) refuse a plan without that egress, and a plan in which the nodes have no path to the AWS APIs they call (`aws_api_path`: the NAT gateway, or interface endpoints for `kms` and `elasticmapreduce`). `enable_nat` and `enable_interface_endpoints` both default to false, so a plan with the variables.tf defaults fails. A mocked-provider plan (no AWS call) run by `scripts/tests/test-terraform-emr-network.sh` |
| `tests/service_rollback_passrole.tftest.hcl` | Service-rollback PassRole guard (Phase 14 repair 32): the service-rollback state machine's role has exactly one `iam:PassRole` statement, exactly the execution role and the six service task roles (every role a service task definition names, no wildcard, not the loader role), with exactly StringEquals `iam:PassedToService` = `ecs-tasks.amazonaws.com`; and (repair 33) one `ecs:UpdateService` statement per service, whose only resource is that service's ARN and whose conditions are exactly ArnEquals `ecs:cluster` = the cluster and ArnLike `ecs:task-definition` = that service's own family (`<prefix>-<service>:*`, equal to its task definition's family), never `service/*` or `<prefix>-*:*`. A mocked-provider plan (no AWS call) run by `scripts/tests/test-terraform-service-rollback-passrole.sh`, which also mutation-checks it |
| `tests/neptune_load_only.tftest.hcl` | Phase 15 work order 66: the pipeline state machine's Neptune load-only mode (input rule, isolation from every EMR, record, loader and embedding state, the inverse lock read and check, the derived run directory, the command equal to NeptuneLoad's, the outcome states, the one-key IAM lock read, output `neptune_load_only`), its absence without Neptune, and the graph-reset variables (generation 1 keeps the deployed cluster; generation 2 renames the cluster, instance, final snapshot, log groups, lock key and IAM conditions and reuses the subnet group, parameter groups and security group; protection lifted; invalid generations refused). A mocked-provider plan (no AWS call) run by `scripts/tests/test-terraform-neptune-load-only.sh`, which also mutation-checks it |
| `environments/*.tfvars` | Environment values (no secrets); `course-all-toggles.tfvars` is review-only |
| `backends/*.s3.hcl.example` | S3 backend settings, copied to `*.s3.hcl` after the state bucket exists |
| `bootstrap/state-backend/` | Separate root module that creates the state bucket (run once by a human) |
| `../emr/` | EMR bootstrap action and the stage script run by the state machine |
| `../config/scholarchain-config-<env>.yaml` | The deployment configuration of the environment (decision D1): a byte-identical copy of one course input file; `local-pipeline.env.example` holds the local placeholder values |
| `../config/inputs/scholarchain-config-<env>-<input>.yaml` | The course input files (Phase 15 work order 13): `samples`, `10k`, `50k` ("Course inputs" below); `10k` is deployed (work order 17) |
| `tests/course_inputs.tftest.hcl`, `tests/course_inputs_unfilled.tftest.hcl`, `tests/course_inputs_filled.tftest.hcl` | Phase 15 work orders 13 and 17: the course values (the 10k input deployed with the return set's dates, input binding, embedding rebalance and worst case, selection and export flags, task memory, ER heap, dblp split size) and their refusals; the retrieval-date placeholder (put back in a private copy) refused by exactly `terraform_data.config_dates`; each committed dblp-subset-v2 input accepted. Mocked-provider plans (no AWS call) run by `scripts/tests/test-terraform-course-inputs.sh`, which also mutation-checks them |
| `tests/embedding_provider.tftest.hcl`, `tests/embedding_provider_bedrock.tftest.hcl` | Phase 15 work orders 43 and 45 (decision-14): the voyage and the bedrock state of the embedding provider switch ("Embedding provider"): environments, Voyage key injection, execution-role and loader grants, S3 Vectors grants on the active set, both index sets, the Bedrock capacity guard, and the refusals (provider and index names that disagree, voyage without NAT, overlapping or differently based index sets). Mocked-provider plans run by `scripts/tests/test-terraform-embedding-provider.sh` on the committed state and on both states in private copies, which also mutation-checks them |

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
placeholder, a `configVersion` other than `scholarchain-config-v1`, a `hadoop.snapshots` key that is
not a raw-zone dataset ID or a dataset with `hadoop.inputs` globs but no snapshot, a malformed
`hadoop.snapshots.dblp`, a deployed file that is not the course input `pipeline_input` names or a
snapshot date that is not a date (such as the placeholder `RETRIEVAL-DATE-UNSET`; "Course inputs"
below), or a difference in the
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

The samples input's `hadoop.inputs` globs (`inputs/scholarchain-config-course-samples.yaml`, the
deployed configuration through Phase 14) name the committed bounded samples in a `samples/`
directory of each snapshot prefix, the same globs that match `modules/hadoop/local-raw-zone`, so a
local and a cloud run read the same records. The deployed configuration now reads the 10K input
("Course inputs" below). For the samples input the human uploaded (with the deployment principal,
SSE-KMS by bucket default):

| Local source | Raw-bucket prefix |
|---|---|
| `datasets/samples/dblp/` | `dblp/snapshot_date=2026-10-03/samples/` |
| the pinned `dblp-2023-06-28.dtd` (dataset manifest `objects`) | `dblp/snapshot_date=2026-10-03/` |
| `datasets/samples/openalex/` | `openalex/snapshot_date=2026-10-14/samples/` |
| `datasets/samples/crossref/` | `crossref/snapshot_date=2026-10-21/samples/` |
| `datasets/samples/opencitations/` | `opencitations/snapshot_date=2026-09-08/samples/` |

The samples input does not ingest ORCID (`orcidSummaries: []`): the full ORCID input is a tar.gz
that the Hadoop input format cannot read. The 10K and 50K inputs ingest ORCID records extracted
from the ORCID 2026 public data file (next section). A larger input scope is a reviewed
configuration change with a cost estimate.

## Course inputs (Phase 15 work order 13; decisions 07 and 08)

Two course inputs of real DBLP works, about 10,000 (10K, the baseline: experiment A with the
Neptune load, and C, D and F) and about 50,000 (50K, the burst: experiment B), each with its
DOI-driven OpenAlex and Crossref subsets and its ORCID records (dataset manifest
`conventions.subset_v2`, rule dblp-subset-v2; the 10K input is a strict subset of the 50K input).
Three per-input values are selected by `pipeline_input` (table below). Since Phase 15 work order
22 the 50k deployment also needs values that `pipeline_input` does not select, so the two
deployments differ in more than these three:

| Per-input value | 10k | 50k |
|---|---|---|
| `hadoop.inputs` globs (the input file) | `subset-v2-10k/...` | `subset-v2-50k/...` |
| `embedding_max_export_records_by_input` (`--max-export-records`) | 1,500,000 (course.tfvars, work order 33; the export declares 1,065,082 records) | 2,500,000 |
| `er_jvm_max_heap_gib_by_input` (ER `-Xmx`) | 6 (work order 22) | 12 (needs a larger primary node; refused on m5.xlarge) |

Deploy 2 (50k) also needs decision-08 option (b), as a separate plan and cost approval:
- `emr_primary_instance_type`: a larger primary node, because the 12 GiB heap does not fit the
  6 GiB that an m5.xlarge primary allows, so the toggle guards refuse 50k on m5.xlarge;
- a longer `emr_stage_timeout_minutes`: agent-report-22 estimates 12-83 minutes for ER at 50K,
  against the 60-minute default;
- a larger `emr_ebs_size_gb`: 8-55 GB of ER disk at 50K, against the 64 GiB default.

These values and the larger 50k heap are chosen at that approval (work order 22 report). They are
not in `environments/course.tfvars` yet. Otherwise the two deployments are the same, including
storage-loader and embed-enqueue at 8192 MiB, the partitions, the selection target and the
embedding timeouts.

**Files.** Each input has one complete, reviewed configuration file:

| Input | File | Globs under each snapshot prefix |
|---|---|---|
| `samples` | `infra/config/inputs/scholarchain-config-course-samples.yaml` | `samples/` (the committed bounded samples) |
| `10k` | `infra/config/inputs/scholarchain-config-course-10k.yaml` | `subset-v2-10k/` |
| `50k` | `infra/config/inputs/scholarchain-config-course-50k.yaml` | `subset-v2-50k/` |

The deployed file `infra/config/scholarchain-config-course.yaml` (the one the services image and
the EMR stages read, decision D1) is a byte-identical copy of exactly one of them, and
`pipeline_input` in `environments/course.tfvars` names which. So each input has its own
configuration checksum: the deployed checksum (`pipeline_config.sha256`) is the input file's
sha256. The build files that package the configuration (`packaging/services/Dockerfile`,
`checkDeployConfig`) keep naming the deployed file, so no build change is needed.

The 10k and 50k files:
- differ from each other only in the input name (`scripts/tests/test-config-course-inputs.sh` checks
  that replacing `10k` with `50k` gives the other file byte for byte);
- differ from the samples input only in `hadoop.snapshots`, `hadoop.inputs`, `hadoop.partitions`
  and `storageRuntime.load.maxRecords` (the same test, on the parsed YAML), so every other value
  is one that core's loader already accepts;
- take their globs from the dataset manifest's `hadoop_globs_recommended` under
  `storage.course_run_prefix`, never `raw_prefix` (checked against the manifest):
  `subset-v2-<input>/*.xml` (dblp), `subset-v2-<input>/{works,authors,institutions,sources,topics}/*.jsonl`
  (OpenAlex, one glob each), `subset-v2-<input>/works/*.jsonl` (Crossref),
  `subset-v2-<input>/*/*.xml` (ORCID `<last3>/<iD>.xml`), and `opencitations: []`.

Values on both 10k and 50k (the samples input keeps its earlier values):

| Key | Value | Source |
|---|---|---|
| `hadoop.snapshots` | dblp `2026-10-03`, orcid `2026-10-22`, openalex and crossref `2026-11-23` (the retrieval date of the return set, filled in by work order 17); no opencitations key | decisions 07 and 08; agent-report-18 section 3; `datasets/subsets/subset-v2/` |
| `hadoop.inputs.opencitations` | `[]` | decision-08 (OpenCitations dropped) |
| `hadoop.partitions` | normalize 6, identifiers 3, blocking 6, candidates 6, teams 6 | decision-08 (agent-report-20) |
| `storageRuntime.load.maxRecords` | 1,500,000 (1,000,000 from agent-report-21, 100,000 before). Shared by every reader of the key: the Neptune planner (its four inputs together), the metrics load, the name-index load (researcher and assignment inputs, each bounded on its own), vector-load (the embedded-unit file's declared lines; storage `LoaderCommands` vector-load), embed-enqueue's export when `--max-export-records` is omitted (rag `EmbeddingCommands`; `course.tfvars` passes the flag for 10k and 50k, so neither falls back), and the rag direct path's `loadBatch` = min(maxRecords, `embeddingQueue.maxEnqueuePerRun`) = 20,000, unchanged (rag `EmbeddingPipeline`). Run p15-10k-05's 10K Neptune planner declared 1,200,213 records and was refused at 1,000,000; its metrics and name-index loads took 60,477 and 84,061 rows. The 50K Neptune input was not measured and is expected to exceed 1,500,000 | agent-report-21; agent-report-85, work order 53 |
| `storageRuntime.http.maxConnections` | 50, unchanged (at least 8 keeps the loaders' write concurrency at 8) | agent-report-21 |
| `sparkAnalytics.shufflePartitions`, `graphPartitions` | 8, unchanged: under 1M per-window coauthor edges at 50K is about 100k rows per partition, and at most 3 m5.xlarge core or task nodes run the executors, so more partitions add overhead, not parallelism | work order 13 item 2 |

**The retrieval dates (filled in, work order 17).** The OpenAlex and Crossref subsets are live API
data whose snapshot date is the UTC date their retrieval started (manifest: TBD-at-retrieval).
Both input files held the fail-closed placeholder `RETRIEVAL-DATE-UNSET` until the return set
(`datasets/subsets/subset-v2/`) existed. They now hold **2026-11-23** for openalex and crossref:
the `snapshot_date` of the return set's `crossref-retrieval`, `openalex-works-retrieval` and
`openalex-entities-retrieval` records, and of the uploaded `openalex/` and `crossref/` prefixes in
`raw-zone-upload.yaml` (retrievals started 2026-11-23T04:52Z). dblp `2026-10-03` and orcid
`2026-10-22` match the uploaded prefixes and the ORCID extract's archive. The placeholder stays
refused three times over, for any later input or re-retrieval:
`terraform_data.config_dates` refuses the plan (any snapshot that is not a YYYY-MM-DD date, or the
placeholder on any non-comment line); core's loader refuses it (`HadoopConfig` requires a date), so
`sbt check` (`checkDeployConfig`) fails on a deployed copy that still holds it; and the date cannot
reach the image or EMR without both. `tests/course_inputs_unfilled.tftest.hcl` shows that a
deployed copy of either input with the two dates put back to the placeholder is refused by
exactly `config_dates`.

**Checked against the upload** (`scripts/tests/test-config-course-inputs.sh` C5,
`lib/config-upload.py`): for both inputs, each of the 8 globs names a prefix of
`raw-zone-upload.yaml` with the same dataset, snapshot date and label, and matches uploaded data
objects and no `meta/` object. Observed on 2026-11-23 (sizes from the upload record):

| Glob (under `subset-v2-<input>/`) | 10k objects, bytes | 50k objects, bytes |
|---|---|---|
| dblp `*.xml` | 1, 6,593,261 | 1, 30,630,066 |
| OpenAlex `works/*.jsonl` | 3, 159,902,193 | 13, 809,738,582 |
| OpenAlex `authors/*.jsonl` | 3, 162,222,721 | 13, 774,519,058 |
| OpenAlex `institutions/*.jsonl` | 1, 35,461,777 | 2, 113,683,954 |
| OpenAlex `sources/*.jsonl` | 1, 9,793,637 | 1, 20,526,665 |
| OpenAlex `topics/*.jsonl` | 1, 3,409,534 | 1, 11,488,043 |
| Crossref `works/*.jsonl` | 2, 120,977,770 | 9, 527,211,479 |
| ORCID `*/*.xml` (`<last3>/<iD>.xml`; the prefix's other 4 objects are `meta/`, no `.xml`) | 12,416, 1,753,021,665 | 64,877, 9,836,992,398 |

**Selection: deploy 1 (10K) is selected.** `infra/config/scholarchain-config-course.yaml` is a
byte copy of `inputs/scholarchain-config-course-10k.yaml` (so `pipeline_config.sha256` is that
file's sha256) and `environments/course.tfvars` sets `pipeline_input = "10k"`. Plan, approve, deploy (a new services
image carries the file). Remaining edit, deploy 2 (50K burst): copy the 50k file byte for byte over
the deployed file and set `"50k"`.

`terraform_data.config_input_binding` refuses a plan in which the deployed file is not a
byte-identical copy of the input file `pipeline_input` names, or in which a glob lies outside
`samples/` or `subset-v2-<input>/`. The output `pipeline_config` records `input` and
`input_file`. Values that follow the input through maps keyed by `pipeline_input` (so step 3 needs
no other edit): `embedding_max_export_records_by_input` (`--max-export-records`, 1,500,000 for
10k and 2,500,000 for 50k in course.tfvars) and `er_jvm_max_heap_gib_by_input` (6 for samples
and 10k, 12 for 50k; since work order 22 the 50k value does not fit an m5.xlarge primary, so
deploy 2 also needs `emr_primary_instance_type`, a separate plan and cost approval).

**Scale of the real inputs (work order 17 item 3).** ORCID records average about 150 KB
(acquisition-record-01), about 10 times the 15-40 KB that hadoop-engineer's H-1 split estimate and
`CombineWholeFileInputFormat`'s comment assumed. Re-checked against the bounds, with no value
changed:
- ORCID splits. `CombineWholeFileInputFormat` sets its own 64 MiB bound (`setMaxSplitSize` wins over
  `-D mapreduce.input.fileinputformat.split.maxsize`, so `hadoop_split_max_bytes` does not touch it)
  and never cuts a file: at most `floor(T / 64 MiB) + 1` splits, **27 for 10K** (1,753,021,665 B,
  26.1 x 64 MiB) and **147 for 50K** (9,836,992,398 B). The other normalize inputs give 18 (10K)
  and 75 (50K) FileInputFormat splits at 32 MiB, so normalize runs about 45 and 222 map tasks.
  A map task holds one record at a time (at most 16 MiB, the extract's `max_record_bytes`).
- EMR stage timeout (`emr_stage_timeout_minutes` 60 per step). At about 4 map containers per
  m5.xlarge (EMR's default task configuration, not re-read for emr-spark-8.1.0) and at most 3 core
  or task nodes, 45 tasks are about 4 waves once managed scaling has added nodes. The samples run
  p14-sample-08 spent 6 min in HadoopStage, mostly fixed per-job overhead. 10K holds with
  margin (estimate 15-25 min). **50K needs attention:** about 19 waves of normalize maps plus
  five times the intermediate data in the four later jobs is an estimate of 35-50 min, close to the
  60-minute bound. Use deploy 1's measured HadoopStage time to decide, before deploy 2, whether to
  raise `emr_stage_timeout_minutes` (a reviewed, cost-approved change; the pipeline cap, 750 minutes in
  course since work order 54, then needs an equal cut elsewhere, which the toggle guards enforce) or `emr_max_capacity_instances`.
- EBS (`emr_ebs_size_gb` 64 per node). Hadoop outputs go to the curated bucket, so local disk
  holds only map spills and shuffle data (DefaultCodec), which are smaller than the input: about
  2.3 GB in total for 10K and 12 GB for 50K, spread over the nodes. Both fit.
- Glob expansion. `subset-v2-<input>/*/*.xml` lists each of up to about 1,100 `<last3>/`
  directories. The driver and the input format each expand it once, so this adds about 2,200
  S3 LIST calls per run. That costs some seconds to a minute, not a bound.

`scripts/run-bounded-pipeline.sh --local` reads the samples input file by default, whatever input
is deployed, because the local raw zone holds only the samples.

**Raw-zone layout** (uploaded by the human with the deployment principal; datasets/README.md
"subset-v2 runbook"): `dblp/snapshot_date=2026-10-03/subset-v2-<input>/dblp-subset-v2-<input>.xml`
(uncompressed, so it can be split), `openalex/snapshot_date=<retrieval date>/subset-v2-<input>/<entity>/*.jsonl`,
`crossref/snapshot_date=<retrieval date>/subset-v2-<input>/works/*.jsonl`,
`orcid/snapshot_date=2026-10-22/subset-v2-<input>/<last3>/<iD>.xml`. The EMR instance role already
reads `<dataset_id>/snapshot_date=*/*` of the raw bucket, so no IAM change is needed.

## EMR release and applications (Phase 14 repair 14)

The clusters use `var.emr_release_label` = `emr-spark-8.1.0`, the release `project/Versions.scala`
targets (Hadoop 3.4.2-amzn-3, Spark 4.1.1-amzn-0, Scala 2.13.17, Corretto 17). It is an
*application-specific* release ("AWS runtime for Apache Spark"). Its selectable applications are
AmazonCloudWatchAgent, JupyterEnterpriseGateway, Livy and Spark (`emr DescribeReleaseLabel`,
us-east-1, 2026-11-17). **Hadoop is not one of them**, so RunJobFlow refused `[Hadoop, Spark]`
in bounded pipeline run p14-sample-02 (`ValidationException: Specified application: Hadoop is
invalid.`). The clusters therefore request `var.emr_applications` = `["Spark"]`.

The Hadoop runtime is still on the cluster. The emr-spark-8.1.0 component table lists what "Amazon
EMR installs with this release": hadoop-client 3.4.2-amzn-3 ("Hadoop command-line clients such
as 'hdfs', 'hadoop', or 'yarn'"), hadoop-mapred ("MapReduce execution engine libraries for
running a MapReduce application"), the YARN ResourceManager and NodeManager, and the HDFS NameNode
and DataNode. The release also has the `mapred-site`, `mapred-env`, `yarn-site` and `hdfs-site`
classifications and a default Java version for Hadoop
(https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark810-release.html). Each stage step is
`command-runner.jar` running `infra/emr/steps/scholarchain-stage.sh`, which calls
`hadoop <driver class>` (the MapReduce jobs), `hadoop fs`, `java -cp` and `spark-submit`.

**MapReduce must run on YARN, not locally (Phase 14 repair 15).** Hadoop's built-in default of
`mapreduce.framework.name` is `local`, which runs a job in LocalJobRunner inside the client JVM on
the primary node. Such a run can succeed, and it would silently break the "Hadoop MapReduce runs
distributed on EMR" invariant. With Hadoop not a selected application, no AWS page says that EMR
still writes `mapreduce.framework.name = yarn` into `mapred-site.xml`. `PipelineDriver` sets no
override (`modules/hadoop/.../pipeline/PipelineDriver.scala`: `ToolRunner.run(new
Configuration(), ...)`, `Job.getInstance(conf)`). Three layers enforce YARN:

1. Both clusters carry the `mapred-site` classification `mapreduce.framework.name = yarn`
   (`local.emr_configurations` in `workflow.tf`, used by the RunJobFlow `Configurations` and the
   standing cluster's `configurations_json`). `mapred-site` is in the emr-spark-8.1.0
   classification table ("Change values in the MapReduce application's mapred-site.xml file").
   That table comes from the release page, because `DescribeReleaseLabel` returns applications,
   not classifications. If EMR still refused the classification, RunJobFlow would fail loudly at
   CreateCluster, before any step runs.
2. The stage script passes the generic option `-D mapreduce.framework.name=yarn` before the
   driver's own arguments. ToolRunner's GenericOptionsParser applies it to the configuration
   that `getConf` hands to `PipelineDriver.run`, so the jobs cannot fall back to `local` even if
   the classification were not applied.
3. The stage fails closed (exit 4, stage record `FAILED`) unless, for every
   `stage <name>: RAN` line the driver printed, the YARN ResourceManager lists a new `SUCCEEDED`
   MAPREDUCE application named `scholarchain-<name>` (every Hadoop job sets that job name, and
   MapReduce uses the job name as the YARN application name; Phase 14 repair 16 made the check
   per sub-stage instead of a count). The script compares read-only `yarn application -list`
   calls made before and after the job, so an earlier application of the same name never counts.
   The call after the job is repeated up to 12 times, 5 s apart, because the ResourceManager can
   report FINISHED a few seconds after the job client returns. An unrecognised, repeated or
   missing stage line fails closed, and so does a listing that fails (exit 3 before the job, exit
   4 after it).

**Reruns and the verification marker (Phase 14 repair 16).** The Hadoop run ID is a content
address that includes the attempt, so a rerun with the same `--attempt` gets the same run ID. The
driver then skips every sub-stage whose output already has `_SUCCESS`
(`SKIPPED_ALREADY_COMPLETE`) and submits no job. A skip proves nothing about where that output was
computed: the first execution may have run in LocalJobRunner and failed closed. So the stage
script writes a verification marker
`s3://<reports bucket>/reports/pipeline/hadoop-runs/<runId>.json` (schema
`hadoop-yarn-verification-v1`) only after a fully verified Hadoop stage. The marker holds the run
ID, run directory, code version, configuration checksum, attempt, and one entry per sub-stage: its
outcome (`RAN` or `EMPTY_INPUT`), the YARN application IDs that ran it, and the execution that
verified it. It is written in exactly one place, after every check, and before the `SUCCEEDED`
record. No failure path writes it. Every skipped sub-stage must be covered by the marker of the
same run (same run directory, code version, configuration and attempt; a `RAN` entry needs at
least one application ID), or the stage fails closed with `failure` `marker-missing` or
`marker-mismatch`. A partial rerun (some sub-stages skipped and covered, others `RAN` on YARN)
succeeds and extends the marker. Consequence: **after any Hadoop stage failure, rerun with a new
`--attempt`** (a new run ID). Every failure message says so. The alternatives were weaker:
deleting the unverified outputs is data destruction, which no agent performs, and recording a skip
as "trusted" would keep the unverified claim.

**Job counters (Phase 14 repair 16).** Each Hadoop job's mapper increments
`scholarchain.<stage>/[<source>.]INPUT_RECORDS` once per input record. A `RAN` sub-stage always
has input, because the jobs use LazyOutputFormat, so an upstream directory exists only when it
holds records. If the job client cannot fetch the counters after the ApplicationMaster exits (for
example when no MapReduce JobHistory server runs on a Spark-only cluster, UNVERIFIED for
emr-spark-8.1.0), the driver records empty counters, and its counter-based checks
(`dblpRecordBoundary`, `rejectReconciliation`) would pass on zeros. So the stage also fails
closed (`failure` `counters-absent` or `counters-unreadable`) unless the driver's
`<runDir>/reports/pipeline-report.json`, read with `hadoop fs -cat`, lists every sub-stage with
the status printed on stdout and every `RAN` sub-stage with an `INPUT_RECORDS` counter above 0.
The driver itself is unchanged. Making it fail when counters are unavailable is a hadoop-engineer
follow-up.

**Hadoop stage record.** The record carries the additive members `mapreduceFramework` (`yarn`
when this execution ran at least one verified job, `no-job-submitted` when every sub-stage was
skipped or empty and the marker covers them, `unverified` on a failure before YARN verification
passed) and `yarnApplicationIds` (this execution's applications). On success it also carries
`yarnVerificationMarker` and `verifiedSubStages` (the marker's entries, which hold the application
IDs of the skipped sub-stages). A `FAILED` record carries `runId` and `runDirectory` once the
driver printed them, and `failure`, a short reason code. The schema stays
`pipeline-stage-record-v2` because these members are additive: only the Hadoop record carries the
YARN members, the state machine reads only the entity-resolution and Spark records, and their own
additive failure members (repair 25) are described under "Java runtime, failure codes and Spark
launch" below. The script parses JSON with `python3`
(standard library; part of Amazon Linux 2023) and exits 3 before starting the job when it is
missing.

**Marker permissions.** The EMR instance role already writes `reports/*` of the reports bucket
(`WriteJobOutputs`). Reading the marker back needs the new statement
`ReadHadoopYarnVerificationMarkers`: `s3:GetObject` on
`<reports bucket>/reports/pipeline/hadoop-runs/run-*.json` only. The role reads nothing else in
that bucket, and `scripts/tests/test-emr-stage-script.sh` checks both properties in `iam.tf`. KMS
decryption goes through the existing `UseDataKeyThroughS3` statement. Residual: any principal that
can write `reports/pipeline/` (this role, which also runs the job code on the cluster, and any
principal with broad S3 write access in the account) could forge a marker. The marker guards
against an honest rerun of an unverified run, not against a malicious writer.

`yarn-site` is deliberately not set. MapReduce reducers need the NodeManager auxiliary service
`mapreduce_shuffle`, and no AWS page documents the default `yarn.nodemanager.aux-services` of a
Spark-only emr-spark-8 cluster. Overriding that list could remove Spark's own shuffle service,
which dynamic allocation needs. **Risk, UNVERIFIED until the next run:** if `mapreduce_shuffle`
is missing, the first MapReduce job with reducers fails at its shuffle. That failure is loud: the
stage exits 4 and the run ends through `TerminateAfterFailure`. It is not a silent local run.
Indirect evidence, not a statement: the emr-spark-8.1.0 component table includes `emr-s3-dist-cp`
(S3DistCp runs as a MapReduce job with reducers), and its classification table restarts a
"MapReduce-HistoryServer" for `mapred-site`, `mapred-env` and `yarn-site`. From repair 22 the
Hadoop stage prints the node's `yarn.nodemanager.aux-services` and `mapreduce.jobhistory.address`
in the step log before the job (a diagnostic; it enforces nothing).

### EMR S3 classpath (Phase 14 repair 22)

Bounded pipeline run p14-sample-05 (cluster `j-07194472L2U9ITNWXK21`) failed about 3 s after
`PipelineDriver` started, before any YARN job: the driver's first `FileSystem.get(s3://...)`
(`PipelineDriver.expandInputs`) threw `NoClassDefFoundError:
software/amazon/awssdk/core/exception/SdkException`. On emr-spark-8.x every `s3://` URI goes
through the S3A connector, which uses the AWS SDK for Java v2 ("All the EMR engines - Spark,
MapReduce, ... will use S3A as the default S3 connector",
https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-s3a-migrate.html; EMRFS and SDK v1 are
removed, https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark800-release.html; the release
ships AWS SDK for Java 2.44.5, https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark810-release.html).
The stack trace shows that the `hadoop` launcher found the class configured for the `s3` scheme
but not the SDK it links against.

**Why the `hadoop` CLI lacks the SDK (inference, not documented).** Hadoop is not an application
of this release, only components (`hadoop-client`, `hadoop-mapred`). The classpath additions that
EMR makes for its own S3 connector are recorded for Spark: EMR sets "the long list of default JAR
paths" in `spark.driver.extraClassPath` and `spark.executor.extraClassPath` in
`/etc/spark/conf/spark-defaults.conf` (https://repost.aws/knowledge-center/emr-spark-classnotfoundexception).
No AWS page states which directories the `hadoop` launcher's classpath includes on emr-spark-8.x,
and no AWS page lists the node paths of the SDK v2 or S3A jars for this release.

**Fix.** `infra/emr/steps/scholarchain-stage.sh` reads those two Spark properties on the node at
step time instead of hardcoding paths, and never bundles the SDK into a job jar (the build policy
already refuses `software/amazon/awssdk/` in job jars):

- every `hadoop` command of the Hadoop and entity-resolution stages (the driver, `hadoop fs -cat`,
  `-copyToLocal`, `-mkdir`, `-copyFromLocal`) runs with `HADOOP_CLASSPATH` = the
  `spark.driver.extraClassPath` entries (after `hadoop.jar` for the driver). The launcher appends
  `HADOOP_CLASSPATH` after Hadoop's own jars, so Hadoop's classes keep precedence;
- the MapReduce containers (ApplicationMaster and its output committer, map and reduce tasks)
  get `-D mapreduce.application.classpath=<the node's mapred-site.xml value, or Hadoop's default
  when unset>,<the spark.executor.extraClassPath entries>`. `PipelineDriver` passes ToolRunner's
  configuration to every `Job.getInstance`, so the option reaches every job. This is the property
  EMR documents for adding jars to each task's classpath
  (https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-launch-custom-jar-cli.html, "Third-party
  dependencies"). It is set per job and appended to the node's value, not set by a `mapred-site`
  classification, because a classification replaces EMR's value;
- before any YARN call, the stage fails with exit 3 and a `FAILED` record (`failure`
  `s3-classpath`) when any one of these checks fails (repairs 22 and 23):
  - a Spark property is missing, or a Spark-derived entry has an unexpected shape;
  - the **client** classpath as the launcher builds it lacks `SdkException`, `S3Client` (the
    SDK's S3 service module, not only its core) or `S3AFileSystem`. The script reads that
    classpath from `HADOOP_CLASSPATH=<driver entries> hadoop classpath --glob`, which prints the
    launcher's classpath with wildcards expanded (Hadoop Commands Guide, `classpath`,
    https://hadoop.apache.org/docs/stable/hadoop-project-dist/hadoop-common/CommandsManual.html#classpath),
    so it includes Hadoop's own jars and the effect of `/etc/hadoop/conf/hadoop-env.sh`. When
    the driver list holds the missing class but the effective classpath does not, the message
    says that `hadoop-env.sh` probably replaces `HADOOP_CLASSPATH` instead of appending to it;
  - the **container** classpath lacks `SdkException` or `S3Client`. It is checked on the primary
    node as a proxy for the core nodes, over the executor entries plus the `mapred-site` base
    entries that are plain paths there (entries with `$VAR`, `{{VAR}}` or `<CPS>` expand only in
    the container and are skipped). `S3AFileSystem` is not probed there: it is Hadoop's own and
    reaches the containers through `yarn.application.classpath` (inference from Hadoop's
    MRApps, not observed on a node). The Hadoop stage prints a warning-only diagnostic, never a
    failure, of whether `S3AFileSystem` is on the container list plus the plain-path entries of
    `yarn.application.classpath` in `yarn-site.xml` (entries with `$VAR` or `{{VAR}}` are not
    checked, so "not found" does not prove absence) (repair 24);
  - a `mapred-site` base entry has an unexpected shape. Base entries may also hold `:` and the
    literal `<CPS>` (Hadoop's colon and cross-platform forms); `,` is the list separator and
    never part of an entry;
  - `mapred-site.xml` marks `mapreduce.application.classpath` final (the `-D` value would be
    ignored silently).

  Each class check, client or container, names the missing class and lists the jars under
  `/usr/share/aws`, `/usr/lib/hadoop` and `/usr/lib/spark` that do provide it (diagnostic only).
  A class probe that fails for any other reason stops the stage with exit 3 and the probe's own
  output and exit status, never as a missing class (repair 24). The probed list reaches the probe
  through a file under the work directory, not as one argv string: Linux refuses a single
  `execve` argument over 131072 bytes (`MAX_ARG_STRLEN`, E2BIG), and the expanded line of
  `hadoop classpath --glob` can be longer. The last non-empty stdout line of that command is
  probed, so a banner or blank line before it does no harm.
  `mapreduce.application.classpath` and its `final` flag are read from
  `/etc/hadoop/conf/mapred-site.xml` only. No Hadoop command prints a resolved mapred-site key:
  `hdfs getconf -confKey` loads the core and HDFS resources, not mapred-site (from Hadoop's
  `GetConf` source, not checked on a node), and no command prints the `final` flag.

The Spark stage is unchanged: `spark-submit` applies the two properties itself, and our
`spark-defaults` classification sets only dynamic-allocation keys.
`tests/emr_release.tftest.hcl` refuses any classification with a classpath property and any
`*-env` classification on CreateCluster (mutation e in `scripts/tests/test-terraform-emr-release.sh`).
`scripts/tests/test-emr-stage-classpath.sh` runs the stages against a modelled node whose stubs
fail like the JVM when the SDK is unreachable; removing the client classpath reproduces
p14-sample-05. Its mutations show that each repair 23 check is needed: without it, an SDK-core-only
list or a `hadoop-env.sh` that replaces `HADOOP_CLASSPATH` passes the preflight and fails later as
exit 4 (`driver-failed`, or the MapReduce tasks), and the colon and `<CPS>` base forms are refused.
Repair 24 adds a client classpath line over 131072 bytes (passing it as one argv string again
fails with exit 126 and `Argument list too long`, which the stage reports as such) and a
`hadoop classpath --glob` that prints a banner and blank lines (taking the first line instead of
the last non-empty one fails).

**UNVERIFIED until the next run:** that `spark.driver.extraClassPath` and
`spark.executor.extraClassPath` exist on emr-spark-8.1.0 nodes and include the SDK v2 (if not, the
stage stops with exit 3 and names the jars that do hold it); that the core nodes have the
executor-list paths (Spark executors run there with the same list); that S3A finds no further
class missing on the `hadoop` classpath beyond the three probed; that `hadoop classpath --glob`
on emr-spark-8.1.0 prints the classpath on one stdout line, as the Hadoop guide describes; and the
output committer EMR configures for `s3://` output in MapReduce.

Other emr-spark-8.x changes that this stack meets
(https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark800-release.html):

- **No EMRFS.** `s3://` URIs are served by the EMR S3A connector (the default since emr-7.10.0;
  https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-s3a-migrate.html). No `emrfs-site`
  classification is used.
- **EMR service VPC endpoint in private subnets.** EMR creates an interface endpoint
  (`aws.api.<region>.emr-service-cell01`, tag `Name = emr-service-vpce`) in the cluster's VPC.
  AmazonEMRServicePolicy_v2 (v6) allows that only when the VPC, the subnet and the security group
  carry `for-use-with-amazon-emr-managed-policies = true`, so the VPC now carries the tag (the app
  subnets and EMR security groups already did). EMR writes the endpoint's inbound rule (HTTPS 443
  from the VPC CIDR on the service-access group, observed on 2026-11-17) and the intra-cluster
  inbound rules; it writes no outbound rule on custom managed groups, so Terraform owns the
  outbound rules ("EMR security groups: who writes which rule" below).
  The S3 gateway endpoint has no custom policy, so the EMR
  instance-data buckets are reachable. This endpoint is created by EMR, not by Terraform, so the
  destroy does not remove it. While it exists, deleting the subnets, security groups and VPC it
  uses can fail with DependencyViolation, and it bills hourly. `scripts/cleanup.sh` inventory T7
  lists it as `NOT-TERRAFORM EMR-CREATED` but does not delete it. Whether `--execute` should
  remove it is a pending human decision ("Cleanup policy"). Lifecycle (repair 17): the EMR
  documentation says EMR "provisions" it, or that you "create this VPC endpoint manually before
  launching a cluster"
  (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-clusters-in-a-vpc.html), and
  AmazonEMRServicePolicy_v2 grants `ec2:CreateVpcEndpoint` and `ec2:ModifyVpcEndpoint` but no
  delete action (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-iam-role.html), so EMR
  cannot remove it and it persists after the cluster. Reuse by the next cluster in the same VPC is
  inferred from those two actions, not documented. The first one (`vpce-040b14bba21f3edb2`, p14-sample-03)
  is in one app subnet, uses `scholarchain-course-emr-service-access` (whose inbound rule EMR
  writes; Terraform declares none on it), private DNS on, default full-access policy. It bills as an interface endpoint (per
  AZ-hour plus data processed; UNVERIFIED against current pricing).
- **EMR security groups: who writes which rule (Phase 14 repair 19).** Pipeline run
  p14-sample-04's cluster stayed in bootstrap for 31 min and EMR terminated it with
  `VALIDATION_ERROR` "The security group ... for the master instance ... does not have any egress
  rule": the groups had been declared with no rules, on the assumption that EMR writes all of
  them. EMR "creates any missing *inbound* rules" in the managed groups you specify, and for the
  private-subnet outbound minimum it states "Amazon EMR does not add this rule when you use a
  custom managed security group"
  (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-man-sec-groups.html), while the AWS
  provider removes the default allow-all egress of every group it creates. `network.tf` therefore
  splits ownership: EMR writes every inbound rule of the three groups (Terraform declares none, so
  no apply fails with `InvalidPermission.Duplicate` and none of EMR's rules is deleted), and
  Terraform writes the outbound rules of the primary and core groups as standalone
  `aws_vpc_security_group_egress_rule.emr` resources, each owning one rule ID. The groups keep no
  inline rules and `ignore_changes = [ingress, egress]`, so Terraform never reconciles the
  inline rule sets. Outbound rules, per group: all traffic to the primary and core groups; TCP
  443 to the service-access group (cluster manager through the EMR service VPC endpoint on
  emr-spark-8.x); all TCP to the S3 prefix list (the documented minimum, through the gateway
  endpoint); TCP 443 to the interface endpoints' group; and, with the NAT gateway, TCP 443 to
  0.0.0.0/0 for the AWS APIs without an endpoint in the VPC (KMS for local-disk encryption, EMR
  DescribeCluster, CloudWatch metrics, SSM). The documented default, all traffic to 0.0.0.0/0, is
  not used. Not added: 9443 (EMR 7.x and earlier only), DynamoDB (no EMR role or job uses it),
  Neptune (no EMR stage connects to it), and any egress on the service-access group (on
  emr-spark-8.x it is attached only to the interface endpoint, which initiates no connection).
  DNS (AmazonProvidedDNS), instance metadata and Amazon Time Sync are not filtered by security
  groups (https://docs.aws.amazon.com/vpc/latest/userguide/AmazonDNS-concepts.html).
  Phase 14 repair 20: without the NAT gateway, the guard requires interface endpoints (private
  DNS) for `kms` (each node's direct KMS call for the local-disk LUKS key) and
  `elasticmapreduce` (the instance role's DescribeCluster and List calls); the instance role
  grants no CloudWatch, CloudWatch Logs, SSM or STS action. The Neptune group no longer admits the
  EMR primary and core groups on 8182, and the interface endpoints group no longer admits the
  service-access group: no EMR step, bootstrap action or job connects to Neptune (the bulk load is
  the ECS task `storage-loader neptune-load`), and the service-access group initiates no
  connection. The Neptune group's description still says "and EMR": changing a security-group
  description replaces the group, so it is left as is.
- **Cluster tag.** The policy launches instances and volumes only with the request tag
  `for-use-with-amazon-emr-managed-policies = true`, so `local.emr_tags` (RunJobFlow `Tags`) and
  the standing cluster carry it
  (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-managed-iam-policies.html).

**KMS permissions for an EMR cluster that uses the data key (Phase 14 repairs 17 and 18).** The CreateCluster
state sets `LogEncryptionKmsKeyId` and the security configuration (EBS and local-disk encryption,
SSE-KMS) to the data key. Pipeline run p14-sample-03 terminated its cluster 6 s after RunJobFlow
("Missing Permission to KMS KEY"): EMR called `kms:GenerateDataKey` with the RunJobFlow caller's
credentials (the pipeline Step Functions role), and no statement allowed it. The full launch and run
path, audited against the AWS documentation:

| Who | Needs on the data key | Where |
|---|---|---|
| Cluster creator (pipeline Step Functions role) | `kms:GenerateDataKey`, `kms:Decrypt`, `kms:ViaService` = EMR (mandatory), context `aws:elasticmapreduce:clusterId` like `j-*` when present ([log encryption](https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-plan-debugging.html)) | `iam.tf` `EmrLogEncryptionThroughEmr` (new) |
| EMR service principals `elasticmapreduce` and `persistentappui.elasticmapreduce` | the two documented key policy statements (same page), each as a pair: one requires `aws:SourceArn` = this account's and Region's clusters, the other `aws:SourceAccount` = this account; the other source key, the cluster-ID context and (read/write) `kms:ViaService` = S3 are checked when present | `foundation.tf` `EmrValidateLogEncryptionKeyBySourceArn`, `EmrValidateLogEncryptionKeyBySourceAccount`, `EmrPersistentAppUiLogsBySourceArn`, `EmrPersistentAppUiLogsBySourceAccount` (new) |
| EMR service role | `kms:DescribeKey` (log encryption); key user for EBS root and storage volumes ([EBS](https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-encryption-enable.html)); `kms:CreateGrant` only with `kms:GrantIsForAWSResource` ([EBS User Guide](https://docs.aws.amazon.com/ebs/latest/userguide/ebs-encryption-requirements.html)) | `iam.tf` `EbsEncryption`, `EbsEncryptionGrants` (CreateGrant now conditioned) |
| EMR instance role | `kms:GenerateDataKey`, `kms:Decrypt` directly (LUKS key at launch and reboot, [KMS and EMR](https://docs.aws.amazon.com/kms/latest/developerguide/services-emr.html); log-encryption prerequisite); SSE-KMS reads and writes of inputs, artifacts, outputs, stage records and `logs/emr/*` through S3 | `iam.tf` `LocalDiskEncryptionKey`, `UseDataKeyThroughS3` (unchanged) |

Not applicable with the committed settings: the Spot service-linked role needs key access only for
encrypted AMIs or snapshots, and the cluster uses instance groups, not Auto Scaling groups. The
standing cluster (`enable_emr`) is created by the Terraform apply identity, which must hold the
same creator permissions (an administrator does through the key policy's account delegation).

**Unknown request context and the `...IfExists` design (repair 18, code review of repair 17).**
What CloudTrail shows: in the orchestrator's read-only `LookupEvents` (GenerateDataKey,
2026-11-17 04:31:50-04:32:10Z), the denied 04:32:01Z event (assumed-role
`scholarchain-course-pipeline-states`, invokedBy `elasticmapreduce.amazonaws.com`, AccessDenied)
has no `requestParameters` field at all, while every successful event in that window has
`requestParameters` with an `encryptionContext`. The run report's "encryptionContext: none"
transcribed the missing field. So the context EMR sends is UNKNOWN. A read-only `LookupEvents`
for GenerateDataKeyWithoutPlaintext, GenerateDataKey and Decrypt from 2026-11-10 to 2026-11-17
found no KMS call by the EMR service principals at all, so what they send is UNKNOWN too. If a
plain condition names a key that is absent, it evaluates false, and CreateCluster would fail again.
Each statement therefore keeps one mandatory scope that the evidence or the documentation
supports, and checks the other documented keys only when they are present:

| Statement | Mandatory | Checked when present | Trade-off |
|---|---|---|---|
| `EmrLogEncryptionThroughEmr` (pipeline role) | StringEquals `kms:ViaService` = `elasticmapreduce.<region>.amazonaws.com`. The key "only applies for Forward access sessions" ([KMS condition keys](https://docs.aws.amazon.com/kms/latest/developerguide/conditions-kms.html)), and the denied call was one (assumed-role credentials, invokedBy EMR) | StringLikeIfExists cluster-ID context `j-*` | If EMR omits the context, EMR in this Region, acting on this role's own requests, may generate or decrypt data keys under any context. Still only these two actions, only the data key, and never a direct call by the role |
| The key policy pairs `EmrValidateLogEncryptionKeyBySourceArn` / `...BySourceAccount` and `EmrPersistentAppUiLogsBySourceArn` / `...BySourceAccount` | ArnLike `aws:SourceArn` = this account's and Region's clusters in the `BySourceArn` statement of each pair, StringEquals `aws:SourceAccount` = this account in the `BySourceAccount` one | the other source key, StringLikeIfExists cluster-ID context, and (read/write pair) StringEqualsIfExists `kms:ViaService` = S3 | The [IAM reference](https://docs.aws.amazon.com/IAM/latest/UserGuide/reference_policies_condition-keys.html) gives both source keys the same availability ("only when the call to your resource is being made directly by an AWS service principal on behalf of a resource for which the configuration triggered the service-to-service request") and says "not all service integrations require the use of this global condition key", so neither is documented as always sent. The pair allows a call when at least one of them is present and names this account, and denies a call that carries neither. The EMR guide's own statements need `aws:SourceArn` (plain StringLike), so that case would break the documented configuration too. Accepted widening against the guide: a call without the cluster-ID context, or (read/write) a direct call that does not come through S3, is not denied by those keys. The cross-account confused-deputy scope stays mandatory |

No `kms:*`, no other key and no other principal is added. Follow-ups that stay open from the
repair 17 review: the EMR service role's `EbsEncryption` operations are unconditioned (minor 3),
and the EMR-created `elasticmapreduce` interface endpoint is outside Terraform (minor 4; see the
endpoint bullet above).

No standard release offers Hadoop together with Spark 4 and Scala 2.13. `emr-7.14.0` (the newest
`emr-7.x`) has Hadoop 3.4.2 with Spark 3.5.8, and there is no `emr-8.x` multi-engine release
(`ListReleaseLabels` with prefix `emr-8`: none, 2026-11-17). Moving to emr-7.x would need a
Spark and Scala version change in `project/**`.

**Guard.** `local.emr_release_applications` records the selectable applications per release
label. Preconditions on `aws_sfn_state_machine.pipeline` and `aws_emr_cluster.standing` fail
the plan (`scripts/plan.sh`) when the label is not recorded or an application is not selectable.
A new release label needs a new dated entry from `emr DescribeReleaseLabel` in the same reviewed
change. `tests/emr_release.tftest.hcl` and `tests/emr_release_guard.tftest.hcl` (gate G9) assert
it.

**Cleanup note.** The EMR service VPC endpoint is created by EMR, not by Terraform, and it is not
in the state. If EMR leaves it behind after the last cluster terminates (not documented, so
UNVERIFIED), it blocks the destroy of the app subnets and the EMR service-access security group.
The `scripts/cleanup.sh` inventory lists it in T7 as `NOT-TERRAFORM EMR-CREATED` (whatever tags
it carries), but `--execute` does not remove it; see "Pending human decision (T7)" under
"Cleanup policy" below.

### Java runtime, failure codes and Spark launch (Phase 14 repair 25)

Bounded pipeline run p14-sample-06 (cluster `j-0671282178RN1V9FG1DX`) passed the Hadoop stage
(the repair 22-24 classpath fix held: five MapReduce applications on YARN, marker written) and
failed in the entity-resolution stage (step `s-10034781HC4XC55UY2G2`) with
`UnsupportedClassVersionError: scholarchain/er/pipeline/ResolveCli ... (class file version 61.0),
this version of the Java Runtime only recognizes class file versions up to 52.0`. The step script
started `ResolveCli` with the bare `java` on `PATH`, which is Java 8 on the emr-spark-8.1.0 primary
node. The `hadoop` launcher, which had run `PipelineDriver` (also Java 17 class files), uses a Java
17 `JAVA_HOME`. The release installs Java 17, 11 and 8 for Hadoop and 17 and 21 for Spark
("emr-spark-8.1.0 default Java versions",
https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark810-release.html), and EMR selects an
application's JVM through `JAVA_HOME` in its environment classification: `hadoop-env` for Hadoop,
`spark-env` for primary-node Spark processes such as `spark-submit`, and the Hadoop configuration
for the Spark executors and the YARN ApplicationMaster
(https://docs.aws.amazon.com/emr/latest/ReleaseGuide/configuring-java8.html).

**Fix (runtime, no bytecode change; the project keeps targeting Java 17).**
`infra/emr/steps/scholarchain-stage.sh` never runs the bare `java` and hardcodes no JVM path:

- The Hadoop JVM is `JAVA_HOME` as `hadoop envvars` prints it (the launcher's computed environment
  after `/etc/hadoop/conf/hadoop-env.sh`, so the JVM that ran `PipelineDriver`). The fallbacks
  are `JAVA_HOME` of the step environment, then the `java` on `PATH`.
- `ResolveCli` runs on `<Hadoop JVM>/bin/java`.
- `spark-submit` gets `JAVA_HOME=<Hadoop JVM>`. Its launcher (`bin/spark-class`) then sources
  `/etc/spark/conf/spark-env.sh` with `set -a`, which may replace that value. The script models
  this by sourcing `spark-env.sh` the same way in a child bash, and checks the JVM that results.
  Explicit `spark.yarn.appMasterEnv.JAVA_HOME` and `spark.executorEnv.JAVA_HOME` values in
  `spark-defaults.conf` are checked on the primary node when they are plain paths. When they are
  unset, the containers get the NodeManager's `JAVA_HOME`, which already ran this execution's
  MapReduce tasks (Java 17 class files).
- Preflight: the jar's required class file version is the highest major version among the main
  class and every class under `scholarchain/` (class header bytes 6-7, read with python3
  `zipfile`). The JVM's limit is `java.class.version` from
  `<java> -XshowSettings:properties -version`. A JVM below the jar's version, or one that cannot
  be found or run, gives `FAILED` with `failure` `java-runtime` and exit 3 before the job. An
  unreadable header or a missing main class gives `jar-invalid`.

**Failure codes (additive; the schema stays `pipeline-stage-record-v2`).** The entity-resolution
and Spark `FAILED` records now carry `failure` and `failureDetail` (the script's own message).
For a failed command they also carry `exitStatus` and `failureExcerpt`: at most 12 lines of that
command's stderr, limited to Java exception lines, up to 3 stack frames each, and the job's own
error lines. Quoted text, e-mail addresses, ORCID iDs, AWS access key IDs, secret-looking
`key=value` pairs and URL query strings are redacted, non-ASCII characters are replaced, and each
line is cut at 320 characters. The full stderr still goes to the encrypted step log. Once the JVM
is known, both records carry `jvm` (`javaHome`, `javaBinary`, `javaSource`,
`javaSpecificationVersion`, `javaClassVersion`, `jarClassVersion`). The codes are:

| Stage | Code (exit) |
|---|---|
| both | `missing-input` (3), `python3-missing` (3), `java-runtime` (3), `jar-invalid` (3) |
| entity resolution | `s3-classpath` (3), `input-copy-failed` (4), `resolve-failed` (4), `no-run-id` (4), `publish-failed` (5) |
| Spark | `spark-submit-failed` (4), `no-run-id` (4), `run-dir-mismatch` (4) |

The state machine checks only `schemaVersion`, `status`, `runId` and `runDirectory`.
`scripts/run-bounded-pipeline.sh` embeds whole records with `jq` (its `stageRunIds` and
`outputLocations.stages` expressions are exercised on these records by
`scripts/tests/test-emr-stage-jvm.sh`). The smoke test does not read them.

**Spark-stage audit before its first run.** Findings and changes:

- `spark-submit` now gets `--master yarn` explicitly. `GraphAnalyticsJob` sets no master, and
  `spark-submit`'s own default without `spark.master` in `spark-defaults.conf` is `local[*]` on
  the primary node.
- The entity-resolution publication copies the local `run=<id>` directory into the existing
  parent `curated/entity-resolution/`. `hadoop fs -copyFromLocal` therefore creates exactly
  `<parent>/run=<id>/`. The earlier form copied `run=<id>/.` into a pre-created `run=<id>/`, and
  its result depends on how FsShell normalises a trailing `/.`, which was never observed. The stage
  then requires `<parent>/run=<id>/run-manifest.json` (`hadoop fs -test -f`; `publish-failed`
  otherwise). Spark's `EntityResolutionRun` and storage's `ErRunInput` read that file at the run
  prefix.
- Unchanged and consistent: client deploy mode; main class
  `scholarchain.spark.cli.GraphAnalyticsJob` and its options (`--config --hadoop-run --er-run
  --out --code-version --attempt --checkpoint-root`); the Scala 2.13 assembly
  `spark-analytics.jar` (`run-bounded-pipeline.sh` stages the only `scala-2.13` sparkAnalytics jar);
  no extra `--conf` (EMR's `spark-defaults.conf` supplies the S3A classpath; the cluster
  classification sets dynamic allocation); `--out s3://<graph>/graph/spark-graph-analytics/`,
  joined by the job with Hadoop `Path` to `.../run=<id>`, compared with the canonical prefix
  (s3a/s3 spelling and trailing slash ignored); the run ID from the job's
  `graph analytics run <id> -> <dir>` stdout line; the record's `runDirectory` ending in `/`, as
  `CheckStageRecords` requires; the EMR instance role reads `curated/*` and `graph/*` and writes
  `graph/*`. The checkpoint root `hdfs:///scholarchain/ckpt/<execution>` relies on HDFS being the
  default file system; the stage prints `fs.defaultFS` from `core-site.xml` as a diagnostic and does
  not enforce it.
- After the cluster terminates: `ReadEntityResolutionRecord` and `ReadSparkRecord` parse the
  records as JSON (the new members are validated values, `json_text` strings and a `json.dumps`
  array). `RecordRunManifest`, `MetricsLoad`, `NameIndexLoad` and `EmbedEnqueue` take only the
  run IDs and run directories from the records, in the forms `S3Layout` and
  `RecordRunManifestCommand` accept (`s3://<bucket>/<zone>/<stage>/run=<id>/`). `EmbedWork` takes
  no run input.

**Deployable delta:** `aws_s3_object.emr_stage` only (the script content). No IAM, state-machine or
other resource change.

## Embedding provider (Phase 15 decision-14, work orders 43 and 45)

One embedding provider is active per deployment; both stay configured. `embedding_provider`
(variables.tf; default `bedrock`; `environments/course.tfvars` holds one of the two course states
below) selects:

| | `bedrock` | `voyage` |
|---|---|---|
| Model (`SCHOLARCHAIN_EMBEDDING_MODEL_ID`) | `embedding_model_id` (`amazon.titan-embed-text-v2:0`) | `voyage_embedding_model_id` (`voyage-4-lite`, 1024 dimensions, float) |
| `SCHOLARCHAIN_EMBEDDING_PROVIDER` | `bedrock` | `voyage` |
| Active index set (`s3Vectors.indexes` of the deployed file) | `vector_indexes` (`<base>-v1`, bound to Titan) | `voyage_vector_indexes` (`<base>-v2`, bound to voyage-4-lite by its first write) |
| S3 Vectors data-plane grants (loader, query-api, query-worker) | the -v1 set only | the -v2 set only |
| Bedrock InvokeModel on the embedding model (loader role) | yes | no (Haiku synthesis grants unchanged) |
| `SCHOLARCHAIN_VOYAGE_API_KEY` (ECS secret from the Voyage secret, by ARN) | not injected | injected into `query-api`, `query-worker` and the `embed-work` pipeline task only |
| Execution role `secretsmanager:GetSecretValue` on the Voyage secret | no | yes |
| Network | NAT or interface endpoints | NAT required (toggle guard; `api.voyageai.com:443` through the existing `workload_https_nat` rules) |

The services that embed query text are `query-api` and `query-worker`, the two processes whose
engine opens the embedder (`modules/services/.../runtime/Composition.scala` `openEngine`, reached
from `Composition.service` for `query-api` and `Composition.openWorker` for the worker, with the
embedder opener supplied by `AwsRuntime`'s `Openers`); jobs, evidence, explain and graph never
embed. In the pipeline only `embed-work` embeds (`embed-enqueue` renders, selects and queues
units). Pipeline and query embedding always use the
same provider and model: every runtime reads the same file and environment.

Both index sets always exist in the one vector bucket (`aws_s3vectors_index.this` keeps the -v1
addresses, `aws_s3vectors_index.voyage` adds the -v2 set with the same specification). An index is
bound to one model by storage's put-if-absent binding record (agent-report-71), and queries carry
no model of their own, so `config.tf` `terraform_data.embedding_provider_binding` refuses a plan
whose deployed configuration names the other provider's set, whose provider, model or secret ARN
is a literal instead of the Terraform placeholder, or whose two sets share a name or differ in
base names. The configuration names the set literally: switching the provider is
`embedding_provider` plus the five index names of the deployed file and the three input files
(a reviewed copy, like a change of input; the provider sections themselves never change).
`scripts/smoke-test.sh` S3 checks every index of both sets (output `vector_index_sets`); the
`vector_indexes` output is the active set.

**The two course states (work order 45).** In the course environment the switch is exactly these
lines, and nothing else differs between the states:

| State | `course.tfvars` `embedding_provider` | `embedding_selection_target` | `embedding_max_units` | `s3Vectors.indexes` (deployed file and the three input files) |
|---|---|---|---|---|
| bedrock (Deploy A) | `"bedrock"` | 9250 (decision-08; within the 9,900-call Bedrock capacity) | 20000 (the default every run before decision-14 used) | `<base>-v1`, 5 lines per file |
| voyage (Deploy B) | `"voyage"` | 10250 (decision-14: at least 10,000 real vectors) | 10500 (decision-14 hard bound) | `<base>-v2`, 5 lines per file |

So a switch is 3 lines of `course.tfvars` and 20 index lines in `infra/config` (23 lines in all);
the comments are written for both states and do not change. The tests do not change either:
`tests/course_inputs.tftest.hcl` expects the target and `--max-units` of whichever state
`course.tfvars` selects, the no-NAT fixtures of `tests/emr_network.tftest.hcl` take the index names
the configuration carries, and `scripts/tests/test-terraform-embedding-provider.sh` checks that
the committed files are exactly one state, plans both states in private copies, and runs the
course-input and EMR-network tests in the state that is not committed. The commit of work order
45 holds the bedrock state; work order 46 changes it to the voyage state.

`embeddingWorker.concurrency` is 10 (work order 45; 4 before), equal to
`embeddingQueue.receiveBatchSize`, under both providers. Under voyage one received batch becomes
one Voyage request of up to 10 texts (rag `BatchingTextEmbedder`; with 4, each request carried at
most 4 texts, about 2,600 requests for 10,250 units instead of about 1,025), and core's
visibility rule has one round per batch, 320 s, instead of three, 960 s, within the 1200 s
visibility timeout. Under bedrock it changes no pace: the rate limiter that every thread of the
process shares starts at most 60 Titan calls per minute, evenly spaced with no burst, so the
p15-10k-04 throttling cannot come back through more threads; S3 Vectors writes happen after the
batch's embedding calls and are unchanged.

**The Voyage API-key secret** (`aws_secretsmanager_secret.voyage_api_key`, name
`<project>/<env>/voyage-api-key`, data key, no version and no value in Terraform; USD 0.40/month)
exists under both providers, because the configuration's `models.voyage.apiKeySecretArn`
placeholder must resolve everywhere. Its ARN, never its value, is
`SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN` in every runtime environment and in the `embedding`
output.

**Safe ordering for the first switch to voyage (required).** ECS refuses to start a task whose
secret has no value, and the secret is created empty by Terraform. An apply that created the
secret and selected voyage in one step would therefore roll query-api and query-worker onto task
definitions that cannot start (deployment circuit breaker, `deploy.sh` verification failure and
service rollback). So:

1. **Deploy A (bootstrap, bedrock).** The bedrock state above (the commit of work order 45:
   `embedding_provider = "bedrock"`, target 9250, `--max-units` 20000, and the -v1 index names in
   the deployed file and the three input files; `scripts/tests/test-terraform-embedding-provider.sh`
   P0 plans it as committed). The plan creates the Voyage secret (empty), the five -v2 indexes, and the
   environment and IAM additions; nothing is injected and the services keep Titan and the -v1
   indexes. Human approval of plan, account, Region and cost as usual.
2. **Human writes the key** into the secret, with the human's own credentials, outside the
   repository and without echoing it (for example read it into a shell variable with
   `read -rs`, then `aws secretsmanager put-secret-value --secret-id <ARN from the embedding
   output> --secret-string "$VAR"`, then unset the variable). No agent reads, prints or passes it.
   A read-only check that a current version exists, without its value:
   `aws secretsmanager describe-secret --secret-id <ARN> --query 'VersionIdsToStages'`.
3. **Human opts the Voyage organisation out of training** (zero-day retention), decision-14 item 5.
4. **Deploy B (voyage).** The voyage state above (work order 46: the 23 lines of the table, no
   other change). The plan injects the key into query-api, query-worker and embed-work,
   grants the execution role the secret, moves the S3 Vectors grants to the -v2 set and drops the
   Bedrock embedding grant. Smoke tests run against the empty -v2 indexes (semantic context is
   empty until the first Voyage pipeline run; agent-report-71).
5. **Before the first Voyage pipeline run**, the human decides about the 1,934 Titan messages of
   rag run run-8d8eedf0... still in the embedding queue: a Voyage worker dead-letters them as
   MODEL_MISMATCH, and with `embed_work_max_dead_letters` 0 the first session would exit 4.
   Purging is data destruction, so only the human does it.

If the secret already holds a value (it is created once and kept), any later switch is a single
reviewed plan in either direction: the 23 lines of the table. Switching back to bedrock restores
the bedrock state, including its target (the toggle guards refuse 10,250 under bedrock: three
3300 s sessions at 60 requests per minute allow at most 9,900); the Titan vectors in the -v1
indexes are untouched and served again.

## Bounded pipeline stages (decision D5)

```text
ValidateRunInput (neptuneLoad is a boolean; false when enable_neptune is false)
-> CreateCluster -> HadoopStage -> EntityResolutionStage -> SparkStage -> TerminateCluster
-> ReadEntityResolutionRecord -> ReadSparkRecord -> CheckStageRecords
-> RecordRunManifest (RunLedger MANIFEST item of the Spark graph run)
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

The first Fargate stage, `RecordRunManifest` (storage-loader `record-run-manifest --graph-run-id
<id> --graph-run-dir <dir>`, Phase 14), records the Spark graph run in the run ledger: it reads
the run's `run-manifest.json`, requires the Spark commit marker and the manifest's provenance, and
writes the RunLedger `MANIFEST` item put-if-absent (an identical replay exits 0). query-api and
query-worker start only for a `services_graph_run_id` that has this item, so a run is servable only
after this stage. Exit 4 (uncommitted run or missing provenance, nothing written) and exit 8 (a
different manifest is already stored for the run; never overwritten, operator action) fail the
execution as `ScholarChain.LoadStageFailed` before any loader writes, like every other non-zero
code (1 internal, 2 usage, 3 configuration, 5 store failure). It needs no IAM change: the `loader`
role already grants RunLedger `GetItem`/`PutItem`, `ListBucket` and `GetObject` on the Spark run
directories, and the data key through S3 and DynamoDB.

| Stage | Task (CPU / memory) | Bound (in-container `timeout`; the state adds 300 s for start) |
|---|---|---|
| Each EMR step | transient cluster | `emr_stage_timeout_minutes` = 60 |
| `record-run-manifest` | storage-loader, 1 vCPU / 8 GB (course) | `record_manifest_task_timeout_seconds` = 300 s |
| `metrics-load`, `name-index-load` | storage-loader, 1 vCPU / 8 GB (course) | `loader_task_timeout_seconds` = 1800 s |
| `neptune-load` | storage-loader, 1 vCPU / 8 GB (course) | `neptune_load_max_wait_seconds` + 900: 2700 s at the default 1800, 4500 s in course (3600; work order 54) |
| `embed-enqueue` | embed-enqueue, 1 vCPU / 8 GB (course) | `embed_enqueue_timeout_seconds` = 1200 s (work order 43; 900 s since decision-08, 3600 before) |
| `embed-work` (per session) | embed-work, 1 vCPU / 2 GB | `embed_work_max_duration_seconds` 3300 (work order 43; 3600 since decision-08, 900 before) + visibility 1200 + 60 = 4560 s |

The task sizes are the variables.tf defaults (4 GB for storage-loader and embed-enqueue) except
where `environments/course.tfvars` sets 8 GB for the 10K and 50K inputs (flagged scale change,
"Course inputs" and the cost section).

Every task's first command word is its wall-clock bound, run through `timeout --signal=TERM
--kill-after=60`, so a hung task ends even if Step Functions cannot stop it. Any non-zero exit fails
the execution, except embed-work's exit 9, which is retried after `embed_work_retry_wait_seconds`
(1200 s) up to `embed_work_max_iterations` (3) sessions and then fails as
`ScholarChain.EmbeddingIncomplete`. The toggle guards require the wait to be at least
`embedding_queue_visibility_seconds` (1200), so messages a session left in flight are visible
again when the next session starts. Rejected records fail a stage at `loader_max_rejects` = 0 and
dead letters at `embed_work_max_dead_letters` = 0. `pipeline_timeout_minutes` (720 by default, 750 in `course.tfvars`) is a backstop
that the toggle guards require to cover the sum of the stage bounds plus the RunTask start-failure
retry waits (`AmazonECS.Unknown`, at most 60 + 120 s of waiting per ECS launch, which only happen
when a task could not start): 656 minutes with the course defaults (7 ECS launches), 709 with
Neptune (8) at the default Neptune wait of 1800 s, and 739 minutes with the course wait of 3600 s
(work order 54). `scripts/run-bounded-pipeline.sh` waits at most `--max-wait-minutes` (default 770)
for the execution.

Worst-case arithmetic with the course defaults (seconds), since Phase 15 work order 43
(decision-14): cluster creation 1800 + three EMR steps 3 x 3600 + termination 1800 = 14400; two
stage-record reads 2 x (3 x 60 + 30) = 420; record-run-manifest 300 + 300 = 600; metrics-load and
name-index-load 2 x (1800 + 300) = 4200; embed-enqueue 1200 + 300 = 1500; embed-work
3 x (4560 + 300) = 14580 plus two waits 2 x 1200 = 2400; start-failure retry waits 7 x 180 = 1260.
Sum 39360 s = 656 minutes. With Neptune add neptune-load 2700 + 300 = 3000 and one more launch 180:
42540 s = 709 minutes, 11 minutes under 720 minutes (decision-08 values: 666 and 719; before the
decision-08 rebalance: 576 and 629).

Work order 54 (after agent-reports 85 and 86): the 10K Neptune planner input declares 1,200,213
records, and the bulk-load throughput of the db.t4g.medium writer was never measured, so
`course.tfvars` sets `neptune_load_max_wait_seconds` = 3600 (the variables.tf default stays 1800).
neptune-load's bound becomes 3600 + 900 = 4500 s and its state timeout 4800 s, so the course worst
case is 42540 + 1800 = 44340 s = 739 minutes. `course.tfvars` sets `pipeline_timeout_minutes` = 750
(the same 11-minute margin), and the variable's validation bound was raised from 720 to 750
(variables.tf, 10-750) for it, a reviewed decision. That bound is this project's own, not a Step
Functions limit: a Standard workflow may run up to one year. Raising it further is a reviewed cost
decision (EMR is bounded separately by `emr_stage_timeout_minutes`, but the standing environment
bills for the whole run). The course headroom is those 11 minutes (660 s): any stage bound with
Neptune that grows by more (for example `loader_task_timeout_seconds`, which counts twice, or
`emr_stage_timeout_minutes`, which counts three times) needs an equal cut elsewhere, and the
toggle guard refuses the plan until then. `tests/course_inputs.tftest.hcl` pins the three sums
(656, 709 at the default wait, 739 with the course wait) and refuses 738 and 751. The toggle guards also refuse `neptune_load_poll_interval_seconds` above
`neptune_load_max_wait_seconds`, which neptune-load would otherwise reject at run time.

**Embedding rebalance and selection (decision-08, agent-reports 19 and 24; decision-14, work order 43).**
- Work order 43 (decision-14): embed-enqueue took 720 s for 9,250 units in run p15-10k-04 (bound
  900 s); linear scaling gives about 800-820 s at 10,250-10,500 units (agent-report-71), about 10%
  headroom. `embed_enqueue_timeout_seconds` is therefore 1200 s (about 46% above the projection).
  With Neptune the extra 300 s would make the worst case 724 minutes, above the 720-minute bound,
  so each embed-work session is cut from 3600 s to 3300 s (three sessions, 900 s in all), which
  gives 709 minutes. Why the session length and not the session count: with voyage one session is
  expected to carry the whole 10,250-unit selection (agent-report-71 estimates 4-10 vectors/s for
  the worker's serial batch pipeline, 17-45 minutes, UNVERIFIED), so 3 x 3300 s is about 4-11 times
  the estimate and keeps the retry semantics of decision-08 (a session that exits 9 is rerun);
  with bedrock three 3300 s sessions allow at most 9,900 Titan calls at 60 per minute, and the
  toggle guards refuse a bedrock selection target above that (agent-report-70 showed that even
  9,250 of 10,800 was not enough once throttled retries used up SQS receives).
- Course targets (`environments/course.tfvars`, one per provider state, "Embedding provider"
  above): bedrock state 9250 with `embedding_max_units` (`--max-units`) 20000; voyage state
  (decision-14) 10250 with `--max-units` 10500, so a few rejects still leave at least 10,000 real
  vectors. The variables.tf default target stays 9250 (bedrock-sized). The target is
  validated up to 10500; rag's own caps (EmbeddingSelection.MaxTargetCap and MaxVectorsCap,
  10,000 before rag work order 42) are checked at run time. `embedding_max_estimated_tokens` stays
  10,000,000: run p15-10k-04 estimated 2.82M tokens for 9,250 units (about 305 per unit), so
  10,500 units are about 3.2M. `embed_work_max_input_tokens` stays 5,000,000 per session (the whole
  selection fits one session). `embed_work_max_dead_letters` stays 0: a dead letter is a lost
  vector to inspect, not something to absorb in the 250-unit margin.
- embed-work (decision-08): three sessions of 3600 s allowed about 10,800 Titan calls at the 60
  requests/minute quota (not adjustable). The selection target 9,250 left about 14% for throttling
  and retries; run p15-10k-04 showed that was not enough (agent-report-70).
- embed-enqueue (decision-08): 900 s (was 3600). The 3600 s came from an interface note, not a measurement. The
  task reads the five export datasets, renders and selects units, and enqueues at most 10,000
  (925 SendMessageBatch calls of 10). Estimate for the 50K export at the upper row estimate
  (about 2.3M rows): the recorded probe throughputs give about 2-3 minutes of decode on a laptop
  (storage's planner built 767k rows in 43 s and the name index read 850k rows in 63 s,
  agent-report-21). Twice that for one Fargate vCPU, plus rendering, selection and about
  1 minute of queueing, gives about 5-8 minutes; the 10K input takes about 1-2 minutes. 900 s is
  therefore about 2x the 50K estimate. It is an estimate, not a measurement: agent-report-24's
  probe recorded heap only, and the probe was not re-run in work order 13 (machine memory).
  The 10K run's EMR-to-loader timings (the EmbedEnqueue state's duration in the execution history)
  check it before 50K. If it is short, a reviewed change raises `embed_enqueue_timeout_seconds` and
  cuts another bound by the same amount (Neptune headroom above).
- `embedding_selection_policy` (course: `embedding-selection-v1`; default `none` passes no
  selection flag, the earlier command), `embedding_selection_target` (default 9250; course 9250 in
  the bedrock state, 10250 in the voyage state; validated 1..10500), `embedding_max_candidate_units` (400000) go to `cmd_enqueue` as
  `--selection-policy`, `--selection-target`, `--max-candidate-units`. The toggle guards check the
  CLI's cross-flag rules at plan time: target <= `embedding_max_units` (default 20000; course 20000
  in the bedrock state, 10500 in the voyage state) and <= `embeddingQueue.maxEnqueuePerRun`
  (20000), candidate cap >= target.
- `--max-export-records` (agent-report-24): from `embedding_max_export_records_by_input` for the
  deployed input; omitted for samples (bound: the samples file's `storageRuntime.load.maxRecords`,
  100,000; the 10k and 50k files set 1,500,000 since work order 53),
  1,500,000 for 10k in course.tfvars (work order 33: run p15-10k-03's export declared 1,065,082
  records and was refused at the 1,000,000 bound; the variables.tf default still omits it),
  2,500,000 for 50k (the most an 8192 MiB embed-enqueue task holds with headroom; an export above
  it is refused cleanly). It does not change the rag run ID.

**Entity-resolution heap and memory preflight (agent-report-22; decision-08 option (a)).** The ER
step passes `--jvm-max-heap <n>g` (from `er_jvm_max_heap_gib_by_input`: 6 for samples and 10k,
12 for 50k), and the stage runs
`java -cp <jar> -XX:+ExitOnOutOfMemoryError -Xlog:gc:stdout:time,uptime -Xmx<n>g ResolveCli`.
Without `-Xmx` the JVM default is a quarter of the node (4 GiB on m5.xlarge), which fits about 0.9M
candidates. The toggle guards keep the heap at most the primary node's memory minus the headroom of
its instance type (`local.er_heap_headroom_gib_by_type` in workflow.tf), for instance types
recorded in `local.emr_instance_memory_gib` and that map (an unrecorded type refuses the plan).

ER headroom (Phase 15 work order 22, after run p15-10k-01, whose ER step at `-Xmx10g` starved the
m5.xlarge primary until the EMR instance controller restarted and stopped the step with SIGTERM;
docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md). The earlier flat 4 GiB was never
measured. m5.xlarge is now **measured**: before ER the primary showed 15791 MiB total, 8398 MiB
available, no swap (instance-state log of 00:45), so 16384 - 8398 = 7986 MiB is not available
against the nominal 16 GiB; plus 1024 MiB of ResolveCli non-heap (estimate) and a 1024 MiB margin
gives 9.80 GiB, rounded to **10 GiB**: at most **6 GiB** of heap, which the 10k input uses.
The other types are **derived** from the documented EMR default daemon heaps (13 GiB for
m5.2xlarge and r5.xlarge, 20 for m5.4xlarge and r5.2xlarge, 32 for r5.4xlarge) and must be
re-measured on their first run.

10K heap evidence (Phase 15 work order 29; agent-report-59). The preflight is
`er-memory-preflight-v2` (3250 B per candidate, 7800 B per mention, GC headroom 1.5, calibrated
on run p15-10k-02; v1 used 2400 / 6000 B and estimated 2.66 / 4.00 GiB for the same counts, about
17% below the observed live heap). At the 10K counts its line is
`entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`.
Observed in p15-10k-02 at `-Xmx6g`: maximum heap after GC 3280 MiB, 0 Full GC, peak job-tree RSS
5,835,440 kB (about 5.57 GiB) and minimum MemAvailable 2,772,188 kB (about 2.64 GiB) on the
m5.xlarge primary. The 10k heap stays **6 GiB**: 1.12x the v2 recommendation and 1.68x the floor.
The margin is thin: a 10K input with about 12% more candidates and mentions is `LOW_HEADROOM`
(the run proceeds), and one with about 68% more is `INSUFFICIENT` (the run is refused before
decoding). The calibration rests on one data point.

Stage-script hardening (same work order; infra/emr/steps/scholarchain-stage.sh, header "Signals"):
- A RUNNING ER record is published before the JVM starts, and again with the memory-preflight line.
- The TERM/INT and EXIT traps stop every descendant process and publish a FAILED record (failure
  `signal` or `unrecorded-exit`). A final record that is already written is kept, or published
  again unchanged when the signal interrupted its copy.
- The stage name is checked (exit 2) before the traps are set.
- ResolveCli exits at once on an OutOfMemoryError (`outOfMemory` true; the detail names the kind),
  and logs every collection to the step stdout.
- The stage prints node memory samples every 30 s while ResolveCli runs.

How fast a signal is handled:
- Within about 1 s while one of these runs, because they all run in the background behind short
  interruptible waits:
  - the jobs;
  - the ER input copy and publish copies, `hadoop fs -test` and `-cat`;
  - the YARN listings and the waits between them;
  - the marker read and write, and every record publish.
- Up to the probe's own timeout while a preflight probe runs, because the probes still run in the
  foreground: `hadoop classpath --glob` 120 s, `hadoop envvars` 60 s, each JVM version probe 60 s,
  sourcing spark-env.sh 60 s.
- The trap's own record publish adds up to 30 s.
- Every case stays inside `emr_stage_timeout_minutes`. The ER stage
record carries `jvmMaxHeap`, `erStderr` (the job's
`entity-resolution: memory preflight er-memory-preflight-v<N>: ... verdict=<V>` and
`entity-resolution: resources ... readMs=.. resolveMs=.. writeMs=..` lines, verbatim, each only when
it has its exact shape) and the parsed `memoryPreflight` and `resources`. `memoryPreflight.version`
is the label the line carries (`er-memory-preflight-v2` since work order 28; historical records
hold `er-memory-preflight-v1`, and v1 lines still parse; work order 29). Before work order 29 the
stage accepted v1 lines only, so a v2 line would have left both members null. The state machine reads
that record (ReadEntityResolutionRecord), so the lines are in the execution history, where
experiment-engineer's derivation reads them for the 50K go/no-go. A preflight refusal (exit 2,
`resolve-failed`) carries its verdict in the FAILED record too.

Option (a) decided the 50K run after the 10K run: project the 50K candidates from the 10K run's
`MATCH_CANDIDATES` through the preflight formula, and run 50K on m5.xlarge if they fit about
12 GiB. Since work order 22 option (a) is not possible: an m5.xlarge primary allows at most 6 GiB,
so a plan with `pipeline_input = "50k"` on m5.xlarge is refused by the toggle guards.
**Risk, recorded only (work order 29; not changed):** `er-memory-preflight-v2` projects for 50K
(5x the 10K mentions) a recommendedXmx of 26.74 GiB at 5x the 10K candidates and 45.86 GiB at 10x
(liveFloor 17.83 / 30.57 GiB). Both are `INSUFFICIENT` against the configured
`er_jvm_max_heap_gib_by_input["50k"]` = 12. The 50K heap, the primary instance type and the
capacity are decided at the 50K go/no-go, from a 50K measurement where possible. The 50K run
needs option (b), a separate plan and cost approval:
`emr_primary_instance_type` (for example `r5.2xlarge`, 64 GiB; empty today, so the primary node
uses `emr_instance_type` like every node), a larger `er_jvm_max_heap_gib_by_input["50k"]`, a longer
`emr_stage_timeout_minutes` and a larger `emr_ebs_size_gb` (each counted in the worst case that
`pipeline_timeout_minutes`, at most 750 by this project's validation (720 before work order 54; course sets 750 for its 739-minute worst case), must cover, or in the cost). The Spark driver also runs on the primary node (`spark-submit --deploy-mode
client`, infra/emr/steps/scholarchain-stage.sh). The stage passes no `--driver-memory` and the
cluster configuration sets no `spark.driver.memory`, so the driver takes EMR's default, which EMR
sizes from the smaller of the primary and core instance types
(https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark-configure.html, "Spark defaults set
by Amazon EMR"). A larger primary node alone therefore gives the ER JVM more memory but leaves the
driver's default as it is with m5.xlarge core nodes; changing `emr_instance_type` (every node)
raises both. Whether emr-spark-8.1.0 applies that rule is UNVERIFIED.

**dblp splits (agent-report-20).** The Hadoop step passes `--split-max-bytes 33554432`
(`hadoop_split_max_bytes`), and the stage adds
`-D mapreduce.input.fileinputformat.split.maxsize=33554432` to PipelineDriver. A FileInputFormat
split is max(minSize, min(maxSize, blockSize)), so whatever the cluster's `fs.s3a.block.size`
(Hadoop default 32 MiB; an EMR override is UNVERIFIED), an uncompressed 70 MB dblp subset gets 3
mappers and a 250 MB one 8 (a 64 or 128 MiB block size alone would give 1-2). Effect on the other
inputs: the OpenAlex and Crossref JSONL files (each at most 64,000,000 bytes, a few per entity) get
at most 2 splits each instead of 1-2, which only adds map tasks, and line records split safely;
the later sub-stages' intermediate inputs split the same way; the ORCID input
(CombineWholeFileInputFormat) sets its own split bound and is unaffected. Output does not depend on
split boundaries. The Hadoop stage record carries `splitMaxBytes`.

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
- **Replacing the graph.** Loading a different graph run needs an empty graph store and a free
  lock. Since Phase 15 work order 66 the graph reset is a **cluster replacement through
  Terraform**: raising `neptune_cluster_generation` gives a new, empty cluster with a new
  identifier (`<prefix>-graph-g<N>`), and because the lock key is the first DNS label of the
  writer endpoint, a new, free lock key. That is data destruction (the old cluster and its
  partial graph are deleted after a final snapshot). The human architect approves both plans and
  applies the destructive one in their own terminal, by procedure. deploy.sh gate 6 refuses it
  without the human-written exact `stateful_deletions_approved` count, and its terminal check
  refuses ordinary non-interactive callers only (a pty-allocating wrapper would pass it; such a
  wrapper raises the permission prompt). No agent runs it, and no repository code clears Neptune data. Exact steps: "Replacing the graph:
  human procedure" below. Until then, every run uses `neptune_load: false`.
- **A failed load is not resumable by a new pipeline run.** A NeptuneLoad that fails after the lock
  is taken (exit 5, 6 or 7, or the execution's own timeout firing during NeptuneLoad) leaves the
  cluster held by an incomplete, possibly partially loaded graph run. A new pipeline run cannot
  resume it: it has a new commit `P` and so a new graph run ID, and the pre-run check refuses a
  held lock. Two things remain possible. (1) The **Neptune load-only diagnostics run** reruns the
  neptune-load of the graph run that holds the lock, with the deployed image: it resubmits nothing
  that run already claimed, polls the recorded load IDs and requests and logs Neptune's stored
  loader errors, or a "details unavailable" line when that request fails (section "Neptune load-only diagnostics run" below). Run it before any reset: the loader job
  statuses live in the old cluster and go with it. (2) Recovery for a new load is the human
  graph reset above. The same failed graph run can **not** be loaded into the new cluster: its
  RunLedger load claims (keyed by graph run, target and plan hash, not by cluster) still name the
  old cluster's load IDs, so neptune-load would poll IDs the new cluster does not know (a store
  failure, exit 5). The next load is a new pipeline run (new `P`, new graph run ID) with
  `neptune_load: true`, after the root cause of the failed load is fixed.
- **Residual race.** The pre-run check and the load are minutes apart. If another run took the lock
  in between, NeptuneLoad still fails with CONFLICT, after the other stages. Run one pipeline at a
  time.

### Neptune load-only diagnostics run (Phase 15 work order 66, Task A)

**Why.** Pipeline run p15-10k-06 (agent-report-92) ended at NeptuneLoad with exit 6: the vertex
bulk load `cb882447-...` reported `LOAD_CANCELLED_DUE_TO_ERRORS`, the relationship load
`951e7773-...` was submitted, and the lock is held by graph run
`run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e`. The row-level cause was
never logged. The storage change in `dfeca3d` makes neptune-load fetch and log Neptune's stored
loader errors (privacy-bounded), and a rerun for the same graph run with the same arguments
resubmits nothing: the lock is Unchanged for the same run, the load claims answer
AlreadySubmitted, the recorded load IDs are polled, the stored errors are requested and logged
(or a "details unavailable" line when that request fails), and it exits 6 again.
The cluster is private (no bastion, no VPN, ECS Exec off), so this rerun is the only way to read
the errors.

**Mechanism chosen: a state machine input mode** (option (i) of the work order), not a direct
`RunTask` by the operator (option (ii)).
- The pipeline state machine accepts a second input shape, `{"mode": "neptune-load-only",
  "graphRunId": "<run>"}` (`workflow.tf` `local.neptune_load_only_states`; only with
  `enable_neptune`). `ValidateRunInput` routes it to `NeptuneLoadOnlyReadLock` (one consistent
  DynamoDB `GetItem` of the lock item), `NeptuneLoadOnlyLockHeldByRun` (continues only when the
  lock's `runId` equals `graphRunId`; otherwise `NeptuneLoadOnlyLockNotHeldByRun`, a Fail state,
  and nothing runs), `NeptuneLoadOnlyRunDirectory` (the canonical
  `s3://<graph>/graph/spark-graph-analytics/run=<graphRunId>/`, derived, never an input) and
  `NeptuneLoadOnly`, which is the pipeline's NeptuneLoad task: the same storage-loader task
  definition, the same `neptune-load --graph-run-id --graph-run-dir --max-rejects
  --max-wait-seconds --poll-interval-seconds` command built from the same Terraform variables,
  the same bound (4800 s in course), retry and network. So the plan hash (48086334...) and the
  claims are the pipeline's. Exit 0 goes to `NeptuneLoadOnlyLoadCompleted`, exit 6 (success output
  or the `States.TaskFailed` cause) to `NeptuneLoadOnlyErrorsRequested`; each records
  `{outcome, neptuneLoadExitCode}` at `$.loadOnlyOutcome` and ends in the Succeed state
  `NeptuneLoadOnlySucceeded`. Any other exit code, a timeout or a start failure ends in
  `NeptuneLoadOnlyFailed` (the pipeline-failed alert fires). No EMR cluster and no other stage
  can be reached from these states (`tests/neptune_load_only.tftest.hcl` "isolation").
- A pipeline input must not carry `mode` any more (the pipeline rule requires it absent), and the
  load-only input carries no `codeVersion` and no `neptuneLoad`, so a state machine deployed
  before this change refuses it at `ValidateRunInput` (RunInputInvalid) before any EMR spend.
- Least privilege. The operator (pipeline-operator role) needs nothing new: it already holds
  `states:StartExecution` on this state machine, `DescribeExecution` on its executions,
  `kms:Decrypt` through Step Functions, and the one-key lock `GetItem`. The state machine role
  gains two statements, only with `enable_neptune`: `ReadNeptuneGraphLockForLoadOnly`
  (`dynamodb:GetItem` on ArtifactRegistry, `ForAllValues:StringEquals dynamodb:LeadingKeys =
  neptune-graph/<cluster>`, the same scope as the operator's pre-run read) and
  `DecryptGraphLockReadThroughDynamoDB` (`kms:Decrypt` on the data key through DynamoDB only).
  It already holds RunTask of the storage-loader family and PassRole of the loader and execution
  roles. Option (ii) would have given the human operator principal `ecs:RunTask` on the
  storage-loader family plus `iam:PassRole` on the loader and ECS execution roles, with a free
  command override: that principal could then run any storage-loader subcommand (every loader
  writes) with any arguments, outside the state machine's bounds and audit trail. Option (i) fixes
  the command in the reviewed definition; the only input is a run ID the state machine checks
  against the lock.
- The mode cannot load a graph run into a free cluster (the lock check), and it resubmits nothing
  the held run already claimed. It would submit only a load of that same run that was never
  claimed, which is the loader's own resume behaviour for the lock holder. For run-cdd1c95b...
  both loads are claimed and submitted, so it submits nothing.
- Output `neptune_load_only` announces the mode (`supported`, schema `neptune-load-only-v1`,
  `cluster_key`, `lock_artifact`, `cluster_generation`, the storage-loader `log_group`
  `/scholarchain/course/ecs/pipeline-storage-loader`, `log_stream_prefix`
  `pipeline/storage-loader/`, `state_timeout_seconds` and `start_retry_wait_seconds`).

**Script.** No new gated script name (the guard binds each gated script to its operator; a new
name would be a constitutional change): `scripts/run-bounded-pipeline.sh --env course
--neptune-load-only --approval-record <record> --outputs-file reports/deployments/<D>/outputs.json
[--max-wait-minutes M] [--dry-run]`, operator deploy-engineer. Gates, each before
StartExecution: clean tree; the record is committed alone on top of `P` and unexpired; `run_id`
unused; outputs file committed and bound by sha256; deployed configuration equals the committed
file; `C..P` only under `reports/**` and `docs/agent-runs/**`; egress; `enable_neptune`; the
outputs announce the mode for the cluster key of the writer endpoint; the deployed commit `C`
descends from `dfeca3d` (the loader diagnostics; an older image would exit 6 again without
logging); the graph run manifest named by the record is committed under
`reports/deployments/pipeline-runs/`, has the record's sha256, and is a `bounded-pipeline-run-v5`
cloud run that opted in to the Neptune load against this cluster and whose Spark run and run
directory are the graph run's; the account; the **inverse lock gate** (one consistent `GetItem`
finds the lock item held by exactly `graph_run_id`; a free cluster, another holder or a failed
read refuses); no execution named `neptune-load-only-<P12>-<run_id>` exists. No job jar, no
upload. Default wait: the state timeout plus the start-retry waits plus 5 minutes (88 minutes in
course).

**Approval record** (written and committed alone by the human, commit `R`, a child of `P`):

```text
environment: course
region: us-east-1
account_id: 577638354140
git_sha: <P: the commit holding the committed outputs.json of the deployment that runs the dfeca3d-or-later image and this state machine>
outputs_sha256: <sha256sum of reports/deployments/<D>/outputs.json>
run_id: <6-40 of a-z, 0-9 and '-', new, for example p15-10k-06-diag-01>
expires_utc: <YYYY-MM-DDTHH:MM:SSZ, at most 72 hours after commit R>
cost_bound_usd: 1
approved_by: <name>
neptune_load_only_approved: true
graph_run_id: run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e
graph_run_manifest: reports/deployments/pipeline-runs/20261125T191648Z-a25f84bf522e-p15-10k-06/run-manifest.json
graph_run_manifest_sha256: ede2234cc79ce6334d74ccad4a088984ec9fcdedef3b60b9b62be242c24a2c44
```

The record must not carry `pipeline_run_approved`, and a pipeline record must not carry
`neptune_load_only_approved` (one record, one kind of run). The manifest checksum above is that
of the committed p15-10k-06 manifest (computed 2026-11-25; agent-report-92 quotes ede2234c...).
The current deployment (deploy 9, `f94571963fbe`, outputs sha256 `0e3df394...`) does not qualify:
it predates `dfeca3d` and has no `neptune_load_only` output, so the script refuses it (exit 11).

**Result and evidence.** The script judges the run by the outcome the state machine records,
not by exit 6 alone (`scripts/lib/neptune-load-only.sh` `sc_nlo_result`). SUCCEEDED with
`LOAD_FAILED_ERRORS_REQUESTED` (neptune-load exit 6) is the **expected** diagnostics outcome:
`RESULT PASS load-only execution ...: neptune-load exit 6: a recorded load failed and the loader
requested its stored errors (the expected diagnostics outcome); check the log stream for the
loader details or a "loader details of <id> unavailable" line`, exit 0. Exit 6 does not prove
that the details were logged: the loader's detail request itself can fail, and it then logs
`neptune-load: loader details of <id> unavailable (...)` instead. The outcome is named
`LOAD_FAILED_ERRORS_REQUESTED` for that reason (review-report-25 finding 2).
`LOAD_COMPLETED` also passes. Lock not held, another exit code (for example 5 when Neptune no
longer keeps the job status), a timeout or a start failure is exit 70; still running is 71.
Either way it writes `reports/deployments/pipeline-runs/<stamp>-<P12>-<run_id>/run-manifest.json`
(schema `neptune-load-only-run-v1`): the execution, the outcome (status, error, recorded outcome
and exit code, the task's exit code, ARN, task definition, stop reason and command), the graph
run and its source manifest, the lock check, and `neptuneLoadLog` (Region, log group
`/scholarchain/course/ecs/pipeline-storage-loader`, stream `pipeline/storage-loader/<task id>`).
That stream holds, for each failed load, either the loader errors (codes, file tail, record
number, privacy-bounded messages) or the "details unavailable" line; it is readable read-only
with `logs:GetLogEvents`. Cost: one storage-loader Fargate task for a few
minutes (at most the 4800 s bound), a few state transitions and two DynamoDB reads: cents.

**Flow.** (1) Deploy the change through a reviewed plan (next paragraph) and commit the
deployment evidence (commit `P`). (2) Commit the record above (commit `R`). (3) deploy-engineer
runs the script (optionally `--dry-run` first, which reads the lock but starts nothing). (4)
Commit the run evidence, read the loader errors, route the root cause to storage-engineer. (5)
Only then consider the graph reset below.

**Expected next plan** (this change at its defaults, `scripts/plan.sh --env course` at the new
commit against the deploy 9 state): replace the 6 service and 3 pipeline task definitions (new
image tag; the storage-loader image now carries the dfeca3d diagnostics); update in place the ECS
services, `aws_sfn_state_machine.pipeline` (ValidateRunInput gains the load-only rule and the
pipeline rule requires no `mode`; 12 `NeptuneLoadOnly*` states; new Comment and RunInputInvalid
cause), `aws_iam_role_policy.pipeline_states` (+ `ReadNeptuneGraphLockForLoadOnly`,
+ `DecryptGraphLockReadThroughDynamoDB`, and the re-rendered task definition ARNs) and possibly
`aws_iam_role_policy.service_rollback_states` (re-rendered task definition ARNs, as in every plan
at a new commit); a new output `neptune_load_only`. No Neptune, DynamoDB, S3, vector, queue, KMS
or secret change, no stateful deletion or replacement, no high-cost creation. The cluster keeps
`scholarchain-course-graph` and its deletion protection (`neptune_cluster_generation` 1 and
`neptune_deletion_protection` true by default). `aws_iam_role_policy.pipeline_operator` renders
the same lock key as before (`local.neptune_lock_artifact`), so it does not change.

### Replacing the graph: human procedure (Phase 15 work order 66, Task B)

**Mechanism.** Two default-off variables (`variables.tf`):
- `neptune_cluster_generation` (default 1). Generation 1 is the deployed identifier
  `scholarchain-course-graph`; generation N >= 2 is `scholarchain-course-graph-g<N>`
  (`locals.tf`). The identifier forces replacement of the cluster, its instance
  (`<identifier>-0`) and its two log groups (`/aws/neptune/<identifier>/audit` and
  `/slowquery`). The new cluster is empty, its endpoint is new, and so is the lock key
  `neptune-graph/<identifier>`: the new cluster is free. Generations only go up (generation 1's
  old lock item would meet a reused identifier).
- `neptune_deletion_protection` (default true). The cluster's protection is
  `local.protect && var.neptune_deletion_protection`. false lifts it for Neptune alone (cleanup
  mode lifts it for everything), in place: Neptune applies `DeletionProtection` immediately,
  whatever `apply_immediately` says (ModifyDBCluster API reference: `ApplyImmediately` "only
  affects NewDBClusterIdentifier"), with no outage (Neptune user guide, "Deleting a DB Instance").

**Why replacement, and not something else.** Neptune's fast reset (`/system`
`initiateDatabaseReset`/`performDatabaseReset`) keeps the cluster and its endpoint, so the lock key
stays held and the lock item would also have to be deleted. It needs an HTTPS client inside the
VPC with `neptune-db:ResetDatabase`; there is no bastion, no VPN, ECS Exec is off, the console
cannot query Neptune, and a repository task that calls it would be code that clears Neptune data,
which this work order excludes. A point-in-time restore to before the load also creates a new
cluster, so it gains nothing over an empty one. Replacement needs only Terraform, which the
human already reviews and applies.

**Analysis.**
- **Deletion protection.** With protection on, Terraform's replacement would delete the instance
  (the API allows deleting the last instance of a protected cluster) and then fail at
  `DeleteDBCluster`, leaving a cluster without an instance that is still billed for storage. So
  protection is lifted first, in its own plan, and set back to true in the replacing plan (the
  new cluster is created protected).
- **Final snapshot.** Outside cleanup mode the old cluster is deleted with the final snapshot
  `<old identifier>-final` (`scholarchain-course-graph-final`), taken from the old state's
  values. It holds the partial graph of the failed load; Terraform does not manage it, so it stays
  until the human deletes it (USD 0.021/GB-month; the graph is small). Deleting a cluster deletes
  its automated backups. The name must be free, or the cluster deletion fails after the
  instance is gone (precheck below). Each generation has its own snapshot name, so later resets do
  not collide.
- **Reused, unchanged:** the subnet group `scholarchain-course-graph`, the cluster and instance
  parameter groups `scholarchain-course-graph-cluster` and `-instance`, the security group
  `scholarchain-course-neptune` and its rules, and the bulk-load role and its policy (attached to
  the new cluster at creation through `iam_roles`). Their names do not carry the identifier.
- **Endpoint propagation.** `SCHOLARCHAIN_NEPTUNE_ENDPOINT` and `..._READER_ENDPOINT` change, so
  the 6 service and 3 pipeline task definitions are replaced and the ECS services roll (they are
  replaced anyway at a new commit); `emr/env/pipeline.env` is updated in place; the deployment
  configuration object `config/<env>/<sha256>/` does not change (it holds placeholders only). The
  `neptune-db` ARN carries the cluster resource ID, so the services' `ReadGraph`, the loader's
  `NeptuneBulkLoad`, and both lock reads (pipeline-operator and pipeline-states,
  `dynamodb:LeadingKeys`) are updated in place; so are the state machine (lock key), the
  dashboard's Neptune widgets and the `neptune-cpu` alarm (dimension `DBClusterIdentifier`).
- **Downtime and cost.** Neptune is unavailable from the instance deletion until the new instance
  is available: delete instance, delete cluster with final snapshot, create cluster, create
  instance, about 30-60 minutes (UNVERIFIED for this account). graph-api runs 0 tasks; query-api
  makes no Neptune call at startup, readiness or warm-up; the served graph run
  (`services_graph_run_id`) was never loaded into Neptune. No double billing (destroy before
  create). Since work order 74 the generation-2 writer is created on db.r8g.large: the instance
  rate rises from USD 0.093/h to USD 0.276/h (see "Writer class for generation 2" below); add the
  snapshot storage. The class does not change the downtime estimate (the new instance is created
  either way; creation time per class UNVERIFIED). The apply can exceed deploy.sh's default
  Terraform timeout of 3600 s: run it with `SC_TF_TIMEOUT=7200`.
- **The old lock items.** `neptune-graph/scholarchain-course-graph` with version `CURRENT`
  (`runId` run-cdd1c95b...) and with version `run-cdd1c95b...` (its plan record) stay in
  ArtifactRegistry. They are harmless: the loader and both lock reads use the new key, and the
  pipeline-operator and state machine roles can no longer even read the old one. Recommendation:
  **keep them** as the record of which graph run held generation 1. Deleting them is DynamoDB
  data destruction (human only) and is needed only if generation 1's identifier were ever reused,
  which the procedure forbids. If the human nevertheless decides to delete the `CURRENT` item,
  the exact command (human principal, not an agent) is:

  ```bash
  aws dynamodb delete-item --region us-east-1 \
    --table-name scholarchain-course-artifact-registry \
    --key '{"artifactName":{"S":"neptune-graph/scholarchain-course-graph"},"version":{"S":"CURRENT"}}' \
    --condition-expression 'runId = :r' \
    --expression-attribute-values '{":r":{"S":"run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e"}}'
  ```

- **The old load claims.** The RunLedger claims of run-cdd1c95b... (keyed by graph run, target and
  plan hash) keep the old cluster's load IDs. They are why the same graph run cannot be loaded
  into the new cluster (see "A failed load is not resumable by a new pipeline run"). The next load
  is a new pipeline run with a new graph run ID; no claim needs deleting.
- **plan.sh and deploy.sh.** `scripts/plan.sh` never refuses a plan: its summary prints "stateful
  deletions or replacements: N" with every address, and `summary.json` and the counts record it.
  Before work order 66, deploy.sh applied any plan whose checksum the human approved, so
  deploy-engineer could have executed the replacement. **deploy.sh gate 6** (since work order 66,
  `scripts/lib/stateful-gate.sh`) refuses a plan with any stateful deletion or replacement unless
  the record carries `stateful_deletions_approved: <exactly that count>` (a plain decimal 1-9999,
  compared as a string) and standard input is an interactive terminal. The terminal check refuses
  ordinary non-interactive callers only; it is not proof that a human is present, because a
  pty-allocating wrapper (for example `script -qec ...`) would pass it (review-report-25 finding
  1). The controls are the exact count, which only the human writes in the committed record after
  reading the plan summary, and the permission prompt, which such a wrapper raises (no allow rule
  matches it). By procedure the human applies that one plan, with deploy.sh, in their own
  terminal, which keeps deploy.sh's evidence, image push, service wait and smoke test. The first plan
  (protection off) has no stateful deletion and goes the normal way through deploy-engineer.
  Rollback caveat: if the smoke test failed after the replacement, deploy.sh's automatic rollback
  would return the services to task definitions that name the deleted cluster's endpoint; the
  smoke test reads no Neptune, so this is unlikely, and a forward fix (a new plan) recovers.

**Procedure** (human architect; agents do not run steps marked HUMAN):
0. Prerequisites. (a) The load-only diagnostics run above is done, its evidence committed and the
   loader errors read: the old cluster's job statuses are deleted with it. (b) The root-cause fix
   is planned; otherwise the next load fails the same way and holds the new cluster too. For the
   failed 10K load (diagnostics run p15-10k-06-diag-01, agent-report-101: `OUT_OF_MEMORY_ERROR` on
   `nodes/AuthorMention-00000.csv`, parsingErrors 0) the fix is the larger writer class of step 2
   (human decision of work order 74), so no repository code change is needed. (c) No pipeline
   execution is RUNNING. (d) Read-only precheck that the final
   snapshot name is free: `aws neptune describe-db-cluster-snapshots --region us-east-1
   --db-cluster-snapshot-identifier scholarchain-course-graph-final` must fail with
   `DBClusterSnapshotNotFoundFault` (if the snapshot exists, stop: the deletion would fail after
   the instance is gone).
1. **Plan A, protection off (non-destructive).** `environments/course.tfvars` carries
   `neptune_deletion_protection = false` with a dated comment since work order 74 (the block
   before `cleanup_mode`, which also quotes plan B's lines). Commit it (`C1`), `sbt dockerLocal` at
   `C1`, `scripts/plan.sh --env course`. Expected summary (the routine shape of a new commit, as in
   plan 10, plus the cluster):
   - update in place `aws_neptune_cluster.graph[0]` (`deletion_protection` true -> false, nothing
     else; no instance change, the class stays db.t4g.medium);
   - replace the 6 service and 3 pipeline task definitions (the image tag is the new commit's SHA;
     deploy.sh gate 2 requires it, so a new commit always replaces them even though the image
     content is unchanged);
   - update in place the 6 ECS services, `aws_sfn_state_machine.pipeline` and the 3 IAM role
     policies that name task definitions (`pipeline_operator`, `pipeline_states`,
     `service_rollback_states`);
   - counts: add 0, change 11, destroy 0, replace 9; "stateful resource actions: 1"
     (`aws_neptune_cluster.graph[0]` update); "stateful deletions or replacements: 0"; "high-cost
     creations: 0"; "high-cost capacity increases: 0"; "high-cost instance class changes (in
     place; the writer restarts): 0".

   Any stateful deletion, any Neptune instance change, or any other difference: stop. Approve the
   checksum as usual; deploy-engineer runs deploy.sh (gate 6 passes: no stateful deletion);
   commit the evidence. Keep the window until step 2 short: the cluster is unprotected.
2. **Plan B, replacement (destructive).** In `course.tfvars` replace the plan A block's
   `neptune_deletion_protection = false` with exactly these three lines (and update the block's
   comment):

   ```hcl
   neptune_cluster_generation  = 2
   neptune_instance_class      = "db.r8g.large"
   neptune_deletion_protection = true
   ```

   (`neptune_deletion_protection = true` may instead be removed: true is the default.) Commit
   (`C2`), `sbt dockerLocal` at `C2`, `scripts/plan.sh --env course`. Expected
   summary: "stateful deletions or replacements: 4" exactly `aws_neptune_cluster.graph[0]`,
   `aws_neptune_cluster_instance.graph[0]`, `aws_cloudwatch_log_group.neptune["audit"]` and
   `aws_cloudwatch_log_group.neptune["slowquery"]`; high-cost creation
   `aws_neptune_cluster_instance.graph[0]` (created as `scholarchain-course-graph-g2-0` with
   `instance_class` db.r8g.large); "high-cost instance class changes ...: 0" (that list holds
   in-place class updates only; the replaced instance is the high-cost creation); the 9 task
   definitions replaced; in-place updates of
   the ECS services, the state machine, `pipeline_env`, the dashboard, the `neptune-cpu` alarm and
   the IAM role policies named above (task roles, loader, pipeline_operator, pipeline_states). The
   class adds no fifth stateful replacement: the instance is already replaced because its
   identifier changes, and the class is only an attribute of the new instance. The parameter
   groups, subnet group and security group are not changed. No DynamoDB, S3, vector, queue, KMS
   or secret deletion: if any appears, stop.
3. **Record (HUMAN).** The normal plan approval record plus `stateful_deletions_approved: 4`
   (list the four addresses as comment lines), committed alone.
4. **Apply (HUMAN, own terminal, deployment principal).**
   `SC_TF_TIMEOUT=7200 scripts/deploy.sh --env course --plan-dir <plan dir> --approval-record <record>`.
   Gate 6 passes only with the exact count and a terminal on standard input (the terminal check
   refuses ordinary non-interactive callers only). Commit the deployment evidence.
5. **Verify (read-only, any operator).** `DescribeDBClusters` lists
   `scholarchain-course-graph-g2` available with `DeletionProtection` true and no
   `scholarchain-course-graph`; `DescribeDBInstances` lists `scholarchain-course-graph-g2-0`
   with `DBInstanceClass` db.r8g.large; the snapshot `scholarchain-course-graph-final` is available; the
   new `outputs.json` has `neptune_endpoints.writer` starting with `scholarchain-course-graph-g2.`
   and `neptune_load_only.cluster_key` `scholarchain-course-graph-g2`. The next pipeline record
   with `neptune_load: true` passes the pre-run lock check (no item under
   `neptune-graph/scholarchain-course-graph-g2`).
6. **Next load.** After the root-cause fix is deployed: a new pipeline run (new `P`, new graph run
   ID) with `neptune_load: true`. Later resets repeat steps 1-5 with generation 3, 4, ...

Recovery: if plan B's apply fails after the instance was deleted (protection still on because
step 1 was skipped, or the snapshot name taken), the old cluster remains without an instance
(storage still billed). Fix the cause (step 1, or a free snapshot name), plan again (Terraform then
plans the cluster replacement and the instance creation), approve and apply as in steps 3-4.
Deleting the final snapshot later is data destruction by the human:
`aws neptune delete-db-cluster-snapshot --region us-east-1 --db-cluster-snapshot-identifier scholarchain-course-graph-final`.

#### Writer class for generation 2 (Phase 15 work order 74)

**Why.** The 10K bulk load failed on the db.t4g.medium writer with `OUT_OF_MEMORY_ERROR`
("Out of memory error. Resume load and try again.") after 30,628 records of
`nodes/AuthorMention-00000.csv` (139,941 rows), with no parsing or datatype error (agent-report-101).
The selected load is about 195K vertices and 250K edges. Neptune gives about two thirds of an
instance's memory to the buffer-pool cache and divides the rest among the execution threads (two
per vCPU); an out-of-memory error means one thread needed more than its share, and "the time to add
more thread memory is when you encounter an OutOfMemoryException"
(https://docs.aws.amazon.com/neptune/latest/userguide/instance-types.html). The t3 and t4g classes
are "not intended for use in a production environment" (same page), and the operational guide
recommends loading on a larger instance and scaling down afterwards
(https://docs.aws.amazon.com/neptune/latest/userguide/best-practices-general-basic.html, "Loading
faster using a temporary larger instance").

**Choice: db.r8g.large** (Graviton4, memory-optimized, 2 vCPU, 16 GiB). It has the same vCPU count
as db.t4g.medium (so the same number of threads) and four times the memory, so roughly four times
the memory per thread (inference from the allocation model above; that loader threads follow it is
UNVERIFIED). Checked 2026-11-26 (read-only):
- orderable for engine 1.4.8.1 in us-east-1, in every Availability Zone including the data
  subnets' us-east-1c and us-east-1d, with standard and I/O-Optimized storage
  (`DescribeOrderableDBInstanceOptions`); parameter group family `neptune1.4`
  (`DescribeDBEngineVersions`), the family of the existing groups;
- price (`pricing:GetProducts`, AmazonNeptune, us-east-1, effective 2026-11-01, Standard storage
  configuration, which this cluster uses):

| Class | vCPU, memory | USD/h | per day | 730 h |
|---|---|---|---|---|
| db.t4g.medium (generation 1, default) | 2, 4 GiB | 0.093 | 2.23 | 67.89 |
| **db.r8g.large (generation 2)** | 2, 16 GiB | **0.276** | **6.62** | **201.48** |
| db.r7g.large (same price, older Graviton3) | 2, 16 GiB | 0.276 | 6.62 | 201.48 |
| db.r6g.large | 2, 16 GiB | 0.3287 | 7.89 | 239.95 |
| db.r5.large, db.r6i.large, db.r7i.large | 2, 16 GiB | 0.348 | 8.35 | 254.04 |
| db.x2g.large (fallback, see below) | 2, 32 GiB | 0.5472 | 13.13 | 399.46 |

db.r8g.large is the cheapest memory-optimized class orderable for 1.4.8.1 (tied with db.r7g.large,
and newer). Its extra cost over generation 1 is USD 0.183/h (USD 4.39/day). Left running for a
month it alone is about eight times the USD 25 course bound, so the writer is meant to run on it
only for the load and the experiments that need the graph, then be scaled back (below) or turned
off.

**Nothing else depends on the class.** The cluster and instance parameter groups (`neptune1.4`;
`neptune_enable_audit_log`, `neptune_query_timeout`) hold no class-dependent setting; the lookup
cache (r5d only) and the other class-specific features are not used; the `neptune-cpu` alarm and
the dashboard are per cluster, not per class. `neptune_instance_class` accepts only the reviewed
classes db.t4g.medium and db.r8g.large (variables.tf validation; any other class is a reviewed diff
with a cost estimate).

**loadParallelism stays MEDIUM.** The loader sends `parallelism` from `neptune.loadParallelism` of
the deployed configuration (`infra/config/scholarchain-config-course.yaml` line 80, MEDIUM, a
byte-identical copy of the 10k input file; packaged into the services image as
`/opt/scholarchain/config/scholarchain-config.yaml`, `SCHOLARCHAIN_CONFIG_FILE`; core has no
default). MEDIUM is vCPUs / 2 threads, LOW is vCPUs / 8, HIGH (the loader's default) is vCPUs and
OVERSUBSCRIBE is vCPUs x 2
(https://docs.aws.amazon.com/neptune/latest/userguide/load-api-reference-load.html). On a 2-vCPU
writer MEDIUM is already one thread, and LOW cannot be fewer, so lowering it does not give a thread
more memory; it was not HIGH or OVERSUBSCRIBE, so nothing changes. The comment above the setting
("MEDIUM uses half of the writer's vCPUs (db.t4g.medium: 2)") stays true for db.r8g.large (also 2
vCPUs); it is left unchanged so that the configuration object and the image stay byte-identical.

**Fallback.** If the load still fails with `OUT_OF_MEMORY_ERROR` on db.r8g.large, a larger size
of the same family does not help much: memory per thread grows only slightly with size, because
vCPUs and memory grow together. The class with more memory per thread is db.x2g.large (2 vCPU,
32 GiB, USD 0.5472/h, orderable for 1.4.8.1). That needs another reviewed diff (the validation
list) and another graph reset (the failed load holds the generation-2 lock).

#### After the load: scaling the writer back (a later human decision)

Once the 10K graph is loaded and the runs that need a fast writer are done, the writer can return
to db.t4g.medium without losing the graph (the data lives in the cluster volume, not in the
instance):

- **Change.** In `course.tfvars` set `neptune_instance_class = "db.t4g.medium"` (or remove the
  line), keeping `neptune_cluster_generation = 2`. Expected plan: `aws_neptune_cluster_instance.graph[0]`
  update in place (`instance_class` db.r8g.large -> db.t4g.medium), the routine changes of a new
  commit, "stateful deletions or replacements: 0" (deploy.sh gate 6 passes, so deploy-engineer can
  apply it after the usual approval), and "high-cost instance class changes (in place; the writer
  restarts): 1" listing exactly `aws_neptune_cluster_instance.graph[0] instance_class
  db.r8g.large -> db.t4g.medium`. `scripts/plan.sh` lists every in-place class change of a Neptune
  instance in either direction (work order 76, review-report-27 finding 1), because an increase
  such as db.t4g.medium -> db.r8g.large (about 3x the rate, a writer restart) is neither a creation
  nor a count increase and was otherwise invisible in the summary. Any listed class change other
  than the one the human intended: stop. The list is a review item; no deploy.sh gate reads it
  (the human approves the plan checksum after reading the summary, and the approval record's
  `cost_bound_usd` already carries the cost decision). The writer's identifier, endpoint and lock key do not change
  (tftest `graph_reset_scale_back_class`).
- **When it takes effect.** The instance has `apply_immediately = false`, so Neptune applies the
  class change in the next maintenance window (`sun:08:30-sun:09:30` UTC), and db.r8g.large is
  billed until then (up to about USD 46 for a week). Applying it at once needs a reviewed change
  that makes `apply_immediately` configurable (not implemented). Either way the single writer
  restarts on the new class: a short outage of Neptune (duration UNVERIFIED); graph-api is the only
  Neptune reader.
- **Effect.** Queries keep working on the loaded graph, but with a quarter of the buffer-pool cache
  and thread memory; any later bulk load (a new graph run needs a new generation anyway) would hit
  the same out-of-memory error, so a later reset sets db.r8g.large again with the new generation.
- **Alternative.** If Neptune is no longer needed at all, turning it off ("Turning Neptune off
  later") saves the whole instance rate instead.

## Human prerequisites (outside Terraform)

Two things are created by the human architect, once, outside this root module. Terraform depends
on them but never creates, imports, changes or deletes them, and `scripts/cleanup.sh` leaves them
in place.

### State bucket

Created with the separate `bootstrap/state-backend` root module; see "Remote state" below.

### Domain and hosted zone

The API is served at `https://<api_domain_name>` with a certificate that names that host, so the
environment needs a public DNS name in a Route 53 public hosted zone of the deployment account.
For the course environment (human decision 2026-11-14) the human registered
`scholarchaindcast24.click` through Route 53 Domains in account 577638354140; the registrar
created its public hosted zone (NS and SOA records only). `environments/course.tfvars` names them:

```hcl
api_hosted_zone_name = "scholarchaindcast24.click"
api_domain_name      = "api.scholarchaindcast24.click"
```

What `dns.tf` does with them:

| Object | Owner | Created when | Removed by |
|---|---|---|---|
| Domain registration (annual, auto-renew on) | human | before Phase 14, by the human | never by Terraform or any script |
| Public hosted zone and its NS/SOA records | human | by the registrar | never by Terraform or any script (`data "aws_route53_zone"`) |
| ACM public certificate for `api_domain_name` (DNS validation, non-exportable) | Terraform | whenever both names are set (deploy 1 already) | the cleanup destroy (X3) |
| Validation CNAME `_<token>.<api_domain_name>` in the zone | Terraform | with the certificate | the cleanup destroy (X3) |
| `aws_acm_certificate_validation` (waits until ACM reports ISSUED, at most 30 minutes) | Terraform | with the certificate | the cleanup destroy (no AWS object) |
| Alias A record `api_domain_name` -> ALB | Terraform | only with `enable_ingress` | the cleanup destroy (X3), or turning `enable_ingress` off |

The certificate does not depend on `enable_ingress`: a non-exportable public ACM certificate is
free and DNS validation takes minutes, so deploy 1 (ingress off) issues it and the ALB of deploy 2
attaches an already issued certificate. The validation wait runs in parallel with the rest of the
first apply and is bounded at 30 minutes, inside the 3600 s Terraform timeout of
`scripts/deploy.sh`. If it times out (for example because the zone's delegation is broken), the
apply fails and ACM keeps trying for up to 72 hours; a new plan and apply then finds it issued.

`enable_ingress` fails closed without both names (toggle guard), and the HTTPS listener takes its
certificate only from `aws_acm_certificate_validation.api`, which exists only once ACM has issued
the certificate. The former `ingress_certificate_arn` input is removed: a free-form ARN could name
a certificate for another host, an expired one or one still pending, and a plan cannot tell.
Records are created with `allow_overwrite = false`, so a record of the same name that the human
created makes the apply fail instead of being taken over. The deployment outputs record the API
base URL (`api_base_url`, empty while ingress is off) and the certificate (`api_certificate`).

Principals. Terraform apply runs under the human-held administrative principal (`iam.tf` defines
no role for it), which needs `acm:RequestCertificate`, `acm:DescribeCertificate`,
`acm:ListTagsForCertificate`, `acm:AddTagsToCertificate`, `acm:DeleteCertificate`,
`route53:ListHostedZones`, `route53:GetHostedZone`, `route53:ListTagsForResource`,
`route53:ChangeResourceRecordSets` (only on this zone), `route53:ListResourceRecordSets` and
`route53:GetChange`. Review plans under the read-only principal
(`scripts/plan.sh --readonly-profile`) read the zone; once the certificate is in the state, plans
also read it (`acm:DescribeCertificate`, `acm:ListTagsForCertificate`) and its records
(`route53:ListResourceRecordSets`). A read-only policy such as `ReadOnlyAccess` covers these. The
release-deployer and pipeline-operator roles need none of them.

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
   Exception (deploy.sh gate 6, Phase 15 work order 66): a plan whose summary lists stateful
   deletions or replacements is data destruction. Its record also carries
   `stateful_deletions_approved: <that count>`, and by procedure the human architect runs this
   command in their own terminal. deploy.sh refuses it without the exact count, and its terminal
   check refuses ordinary non-interactive callers only (a pty-allocating wrapper would pass it);
   the controls are the human-written exact count and the permission prompt. Example: step 4 of
   "Replacing the graph: human procedure".
5. **Commit the deployment evidence** that deploy.sh wrote to `reports/deployments/<D>/`
   (untracked, so the tree is dirty until then): `deployment.json` (with the ECR image digest),
   `pre-deploy-state.json`, `outputs.json`, `deployed-images.json` (image digest, every task
   definition's family and revision, the digests the running tasks report), `smoke-test.json`
   and `apply.log`. Owner of that path: deploy-engineer.

When the plan enables services and ingress, deploy.sh also requires `SCHOLARCHAIN_SMOKE_API_KEY`
and the plan's `api_base_url` output (`https://<api_domain_name>`, the host the Terraform-managed
certificate names; an optional `SCHOLARCHAIN_API_BASE_URL` must equal it) before any mutation: the
smoke test then runs one real bounded query (a top-5 ranking in the latest configured analysis
window of `graph.windows`), fetches the evidence of a cited claim, checks the
idempotent replay and an expected error path (`scripts/smoke-test.sh` header). The ALB routes only
`/v1/...` paths, so `/readyz` is not reachable from outside; health is the ALB target health of
each API (outputs `api_target_groups`), and readiness is shown by the served API requests. This
inference is an accepted limitation (human decision 2026-11-11, Phase 13 repair 01): no readiness
route is exposed and the target groups keep their `/healthz` check; graph-api's readiness is not
verified by the smoke test. See `scripts/README.md` "Known limitation".

#### ECR image scanning (Phase 14 repair 08)

Scanning is ECR **basic** scanning (no charge). Amazon Inspector enhanced scanning is not used
(it is billed per image). The repository sets `image_scanning_configuration { scan_on_push = true }`
(`compute.tf`). Terraform does not manage a registry scanning configuration
(`aws_ecr_registry_scanning_configuration`), and repair 08 adds none. The reasons:

- Verified by read-only inspection on 2026-11-15 (account 577638354140, us-east-1): the registry
  scanning configuration is `scanType BASIC`, `rules []`, and
  `BatchGetRepositoryScanningConfiguration` reports the effective setting of
  `scholarchain/course/services` as `scanFrequency SCAN_ON_PUSH` with no applied filters.
  The deploy 2 image manifest (`sha256:b2e01acc...`) **was** scanned on push (COMPLETE at
  23:32:51Z, 11 s after the push). Only the OCI image index that the tag names
  (`sha256:34d7ea50...`) has no scan (`ScanNotFoundException`), and the BuildKit attestation
  manifest's scan is `FAILED` (`UnsupportedImageError`). The empty registry rules therefore do not
  override the repository setting. The failing check read the index, not the image.
- Documented: with basic scanning, repositories that match no scan-on-push filter are set to
  MANUAL ([image-scanning-filters](https://docs.aws.amazon.com/AmazonECR/latest/userguide/image-scanning-filters.html),
  [image-scanning-basic](https://docs.aws.amazon.com/AmazonECR/latest/userguide/image-scanning-basic.html)).
  The repository-level `PutImageScanningConfiguration` API "is being deprecated, in favor of
  specifying the image scanning configuration at the registry level"
  ([API reference](https://docs.aws.amazon.com/AmazonECR/latest/APIReference/API_PutImageScanningConfiguration.html)).
  The new basic scanning does not fill `imageScanStatus` in `DescribeImages`. Use
  `DescribeImageScanFindings` instead ([image-scanning](https://docs.aws.amazon.com/AmazonECR/latest/userguide/image-scanning.html)).
- Not documented for basic scanning (UNVERIFIED as a rule; observed once): that an image index
  itself is never scanned. AWS documents this for Inspector enhanced scanning only ("Amazon
  Inspector scans individual image manifests, not manifest lists",
  [re:Post](https://repost.aws/knowledge-center/amazon-ecr-unsupported-image-scan)).
- A registry scanning configuration is a **single, account-wide, per-Region** setting. Once it
  has any rule, every repository in the account and Region whose name matches no filter becomes
  MANUAL, including a repository that sets `scan_on_push = true` (documented filter semantics).
  Terraform would own the whole registry setting, and destroying the resource (cleanup) would
  reset it for every repository. Today the account has one repository, so a rule would change
  nothing that is observable now. It is not needed while the repository setting is effective, so
  repair 08 leaves it out to keep the blast radius at zero.
- If AWS retires the repository-level setting, scan on push stops silently. `R2:scan` then fails
  closed ("no scan exists ... ScanNotFoundException") and does not pass. The remedy is then a
  reviewed `aws_ecr_registry_scanning_configuration` with `scan_type = "BASIC"` and one rule
  `scan_frequency = "SCAN_ON_PUSH"`, with a `WILDCARD` filter equal to the exact repository name
  `scholarchain/course/services`. A filter with no `*` matches every name that contains it, so
  the full name is the narrowest filter. That rule is a security-relevant, account-wide change
  and needs human approval.

The smoke test (`R2:scan`, `scripts/smoke-test.sh` header) resolves an image index to its single
linux/amd64 image, ignores attestation manifests, and waits a bounded time for a COMPLETE scan
(poll 10 s, at most 300 s). It fails on any CRITICAL finding. The deployment principal
`release-deployer` already holds the three read-only ECR actions it uses on the repository
(`ecr:DescribeImages`, `ecr:BatchGetImage`, `ecr:DescribeImageScanFindings`; `iam.tf`).

The script refuses (exit 20, 21, 22 or 23, before any mutation) if the tree is dirty; if the plan
was local-backend, review-variant, dirty or placeholder; if the plan checksum differs from the
metadata or the record; if the record's `git_sha` differs from the plan's; if the record is a
symbolic link, is not committed as a regular file, differs from its committed blob, or lives
outside `docs/agent-runs/`; if HEAD does not descend from `C`; or if `git diff C HEAD` lists any
path other than the record. Any later code or infrastructure commit therefore requires a new plan
and a new approval. Record fields are read from the blob committed at HEAD, not the working file.

### Phase 14 deploy 2: services and ingress on (work order 15, repair 27)

`environments/course.tfvars` turns on `enable_services` and `enable_ingress` on top of deploy 1
(NAT on). `enable_neptune`, `enable_interface_endpoints` and `enable_emr` stay off. The services
serve the runs of bounded pipeline run p14-sample-08: graph run
`run-ca9c3d303757ff3416c05498816b76591c6e63c00ff110cd29e5382812a3e765` (RunLedger manifest,
720 metric and ranking items, 86 name-index items, 222 vectors) and ER run
`run-19fac4e6bd8f7f78cba4208025ac8dcb8d27a11f6ef09f0a3a4c7c4534519adf`. That graph run has no
Neptune graph.

**Desired counts.** query-api, jobs-api, evidence-api and explain-api run 1 task each; graph-api
and query-worker run 0. The smoke test calls exactly those four APIs (Q1, I1, I2 and ERR on
query-api; H2 on jobs-api; E1 on evidence-api; X1 on explain-api). graph-api's readiness probe
and every graph route read Neptune, so with Neptune off it could be live (ALB `/healthz`) but
never ready. The smoke query is SYNC and runs inside query-api, so the worker (ASYNC only) is not
needed. With 0 tasks the smoke test records `R4:<service>` as "desired 0" and skips their H3.
Raising either to 1 adds USD 0.0247/h (USD 0.59/day) and is a reviewed change.

**Why the smoke query works without Neptune** (code audit, repair 27):

- Startup: query-api builds its Neptune client from `neptune.readerEndpoint`, which is the
  placeholder `neptune-disabled.invalid` with Neptune off (`locals.tf`). The client is only
  built, never called at startup (`modules/storage/.../aws/AwsClients.scala` `neptuneData`).
  Startup also reads the graph run's RunLedger manifest from DynamoDB and binds the ER run's
  DynamoDB name index (`modules/services/.../runtime/Composition.scala` `binding`,
  `modules/rag/.../workflow/CollaborationWorkflow.scala` `forErRun`).
- Readiness: query-api checks the query-audit store, the job ledger, the idempotency table and
  the job queue. jobs-api checks the ledger and the audit store, evidence-api the evidence
  bundles, and explain-api the audit store. None of them reads Neptune. Only graph-api's probe
  does (`Composition.scala` `graphApi`).
- Query path: the question is "Who are the top 5 researchers with the most distinct coauthors
  between 2015 and 2026?" (`scripts/smoke-test.sh`, the latest `graph.windows` entry). The
  planner reads it as RESEARCHER_RANKING with DISTINCT_COAUTHOR_COUNT and no named researcher
  (`QueryPlanner.scala` `classify`). So the resolver has nothing to resolve. The metrics agent
  reads the stored top-k ranking and each ranked metric record from DynamoDB (`GraphStages.scala`
  `CollaborationMetricsAgent`; `MetricsReader.topK`, `metricsWithCommunitySize`). The path,
  direct-coauthor and community agents read Neptune only for DIRECT_COAUTHORS, SHORTEST_PATH,
  COMMUNITY_COMPARISON and BRIDGE_RANKING, which this plan does not have. Semantic context comes
  from S3 Vectors with a Titan V2 query embedding. Evidence, explain and jobs are DynamoDB reads.
- Data: the 2015-2026 window of the committed DBLP samples holds three retained papers with
  coauthors (2021: 3 authors; 2022: 2 and 3 authors) and one 12-author paper (2023). So the
  stored distinct-coauthor ranking for that window is not empty.
- Models: answer synthesis uses `models.synthesisModel`, which is Terraform
  `synthesis_model_id`, by default `us.anthropic.claude-haiku-4-5-20251001-v1:0` (Claude Haiku
  4.5 through the US inference profile; D3), called with Bedrock Converse. The query embedding
  uses `models.embeddingModel` = `amazon.titan-embed-text-v2:0`. `models.verificationModel` is
  required but never invoked (claim verification is deterministic). The task role grants
  `bedrock:InvokeModel` on exactly these (`iam.tf`). The human reports both models enabled in the
  account.
- UNVERIFIED until the deployment: whether the model's answer passes schema validation and claim
  verification for this sample, so that Q1 gets `abstained: false` and Q2 gets a cited claim. The
  offline tests exercise the path only with fake models.

**Toggle guards for this combination** (`locals.tf` `terraform_data.toggle_guards`, all hold):
services with egress (NAT on); ingress with services, `api_domain_name` and
`api_hosted_zone_name`; both names set; services with both run IDs (well-formed `run-<64 hex>`);
every inference-profile model with a listed geography (`us`); each desired count within
0..`max_tasks_per_service` (2); and, new in repair 27, ingress with a non-empty
`ingress_allowed_cidrs`. The EMR and Neptune guards do not apply (both off).

**Expected plan delta** against deploy 1 (plan 0f1faf98 at 3d9675f), when the plan is made at a
new commit `C`. The real plan from `scripts/plan.sh` is authoritative.

| Action | Count | Resources |
|---|---|---|
| create | 32 | `aws_service_discovery_private_dns_namespace.internal` (1), `aws_service_discovery_service.api` (5), `aws_ecs_service.service` (6: four at 1 task, graph-api and query-worker at 0), `aws_lb.api` (1), `aws_lb_target_group.api` (5), `aws_lb_listener.https` (1), `aws_lb_listener_rule.api` (5), `aws_route53_record.api_alias` (1), `aws_cloudwatch_metric_alarm.api_5xx` (1), `aws_cloudwatch_metric_alarm.startup_failures` (1), `aws_cloudwatch_metric_alarm.alb_unhealthy` (5) |
| replace | 9 | `aws_ecs_task_definition.service` (6: new image tag `C`, and the services' run IDs) and `aws_ecs_task_definition.pipeline` (3: new image tag), as in every deploy at a new commit |
| update in place | 4 | `aws_sfn_state_machine.pipeline` (new pipeline task definition ARNs and `--code-version`); `aws_iam_role_policy.pipeline_operator` and `aws_iam_role_policy.pipeline_states` (their documents reference the replaced pipeline task definitions, so the `policy` is "(known after apply)"; re-rendered with no expected permission change); `terraform_data.toggle_guards` (input `services`/`ingress` false -> true; no AWS object) |
| no change | | `aws_vpc_security_group_ingress_rule.alb_https`, the ACM certificate and its validation record, every stateful resource, `aws_s3_object.emr_stage` (its script is unchanged since 2a49cb0, before 3d9675f) |

Terraform's summary line should read "41 to add, 4 to change, 9 to destroy". In `summary.json`
that is add 32, change 4, destroy 0 and replace 9. Expect no stateful action and two entries in
`iam_changes`, `aws_iam_role_policy.pipeline_operator` and `aws_iam_role_policy.pipeline_states`,
each `["update"]`. Every earlier plan at a new commit showed the same two
(`.terraform/plans/course/20261118T042227Z-defaults/plan.log` lines 1234 and 1329, and its
`summary.json`): they are re-rendered because the pipeline task definitions are replaced, with no
expected permission change. No other role or policy depends on `enable_services`,
`enable_ingress` or the services' run IDs (`iam.tf`: `release_deployer` and
`service_rollback_states` use the cluster ARN and name patterns; `ecs_execution` the log groups,
which exist with services off, and the API-key secret). Expect five high-cost creations:
`aws_lb.api[0]` and the four ECS services with tasks.

**Cost** (us-east-1 list prices from the toggle table below; estimates):

| Item | Hourly | Per day | 730 h |
|---|---|---|---|
| Fargate: query-api (0.5 vCPU, 1 GB) | USD 0.0247 | USD 0.59 | USD 18.02 |
| Fargate: jobs-api, evidence-api, explain-api (0.25 vCPU, 0.5 GB each) | USD 0.0370 | USD 0.89 | USD 27.03 |
| ALB (USD 0.0225/h + 1 LCU + 2 public IPv4) | USD 0.0405 | USD 0.97 | USD 29.57 |
| Cloud Map private DNS namespace (hosted zone) | | USD 0.02 | USD 0.50 (UNVERIFIED) |
| 16 new alarm metrics (5 + 6 in the two service alarms, 5 ALB alarms) | | USD 0.05 | up to USD 1.60 (UNVERIFIED; 10 alarm metrics are free) |
| Container Insights metrics, log ingestion, ALB access logs | | small | a few USD at most (UNVERIFIED) |
| **New in deploy 2** | **about USD 0.10** | **about USD 2.5** | **about USD 77** |
| Already running from deploy 1: NAT gateway, plus the course baseline | USD 0.05 + baseline | USD 1.25-1.45 | USD 38-43 |
| **Whole environment while deploy 2 is up** | **about USD 0.16** | **about USD 3.8** | **about USD 115-120** |
| Bedrock per smoke run (Q1: one workflow, Haiku 4.5, bounded tokens; I1 replays) | | at most about USD 0.10 per run | |

The whole environment uses the USD 25 monthly bound in about 6.5 days, before what this month has
already spent (NAT since deploy 1, eight pipeline runs). Keep deploy 2 up only for the gate
evidence: a 4-hour window is about USD 0.65. Then run cleanup, or have a reviewed plan turn
`enable_services`, `enable_ingress` and `enable_nat` off.

**Environment variables the human exports (names only).** They go in the shell that launches the
Claude Code session for the deploy, because deploy-engineer's commands inherit that environment.

- Before `scripts/plan.sh --env course`: `AWS_PROFILE` (a principal that can read the state and
  plan), `TF_VAR_budget_notification_email` and `TF_VAR_ingress_allowed_cidrs`. The second is an
  HCL list such as `'["<address>/32"]'`, with the same CIDR as deploy 1, so the existing ALB rule
  is not changed. `TF_PLUGIN_CACHE_DIR` is optional.
- Before `scripts/deploy.sh` (deploy-engineer): `AWS_PROFILE` (deployment principal),
  `TF_VAR_budget_notification_email`, `TF_VAR_ingress_allowed_cidrs` (it must equal the plan's
  value; gate 5 compares them without printing either) and `SCHOLARCHAIN_SMOKE_API_KEY`.
  `SCHOLARCHAIN_API_BASE_URL` is optional and must equal `https://api.scholarchaindcast24.click`
  if set.

**Allowed client CIDRs are not committed** (repair 27). `ingress_allowed_cidrs` is
`sensitive = true` and comes only from `TF_VAR_ingress_allowed_cidrs`. `scripts/plan.sh` refuses
a variable file that assigns it (exit 2), and refuses `enable_ingress` with the variable unset,
empty or `[]` (exit 11). `--review-placeholders` substitutes the RFC 5737 range TEST-NET-1 and
sets `placeholder_ingress_cidrs: true`, which `deploy.sh` refuses. The toggle guards refuse an
empty list too. The ALB rule stays keyed by the CIDR string with an unmarked `cidr_ipv4`, so
exporting the same value plans no change to the deployed rule (`network.tf` comment;
`tests/ingress_cidrs.tftest.hcl`). Because the instance address carries the value, `plan.sh`,
`deploy.sh` and `cleanup.sh` pass Terraform's output through `sc_redact_ingress`
(`scripts/lib/ingress.sh`) before printing it or writing `plan.log`, `plan.txt`, `apply.log`
or the cleanup logs and inventory. What the filter guarantees (repair 28):

- the exact CIDRs of `TF_VAR_ingress_allowed_cidrs`, and their addresses, are replaced on every
  line;
- whatever the environment holds (also unset or different), every IPv4 literal is replaced on a
  line that names `alb_https` (refresh, `Destroying...` and other apply lines, plan headers, state
  lists, the cleanup refusal list), on a `# (because key [...])` reason line, inside an
  `alb_https` plan block (the block goes on through the reason line under its header and a `-/+`
  opener), and in a diagnostic whose `with` line names `alb_https`. So an old CIDR after the
  address changed, or the deployed CIDR in a teardown plan with the variable unset, is hidden in
  those places.

It does not guarantee more: a value that is not in the environment and appears anywhere else
cannot be recognised. The backstops are `sc_ingress_leak_scan`, which looks for the exact values
and for IPv4 literals in a wider `alb_https` scope, written independently of the filter
(`plan.sh` exits 31 on a trace and leaves its files under the gitignored `.terraform/`), and
`sc_ingress_scrub_file`, with which `deploy.sh` (on `apply.log`) and `cleanup.sh` (an EXIT trap
over its evidence `.log` and `.txt` files) replace every IPv4 literal of a file in which the
scan still finds a trace. The scan's scope is wider than the filter's but has the same kind of
limit: an old value that is outside every `alb_https` context is found by neither. The terminal
copy of the stream is filtered only, never scanned.
`cleanup.sh --execute` also refuses (exit 11), before any mutation, a variable that is unset or
differs from the CIDRs of the rule in the state. Copies committed before repair 27 (earlier plan
logs, apply logs and phase records) still hold the old literal. The human handles history at
publish time.

**Export the two personal or secret values only for the plan and deploy session.** Set
`TF_VAR_ingress_allowed_cidrs` and `SCHOLARCHAIN_SMOKE_API_KEY` in the terminal that launches the
Claude Code session for the plan and the deploy, not in `~/.profile` or `~/.bashrc`, and
`unset TF_VAR_ingress_allowed_cidrs SCHOLARCHAIN_SMOKE_API_KEY` (or close that terminal) when the
deploy is recorded. Every agent command in a session inherits its environment, so an environment
dump (`env`, `printenv`, `set`, a diagnostic that lists variables) in any later session started
from that shell could capture them.

#### Smoke-test API key (human procedure; agents never run it)

The API services authenticate `Authorization: Bearer <key>` against the `api-keys-v1` document
in the Secrets Manager secret `scholarchain/course/api-keys-document`
(`modules/services/.../auth/ApiKeys.scala`). The document holds only SHA-256 digests.

- **Principal and scopes.** Use `principalId` `smoke-test` (grammar `[a-z0-9][a-z0-9-]{0,63}`).
  Grant exactly the scopes that the smoke test's routes require (`routes/Routes.scala`):
  `query:write` (POST /v1/query: Q1, I1, I2, ERR), `jobs:read` (GET /v1/jobs/{id}: H2),
  `evidence:read` (GET /v1/evidence/{id}: E1) and `explain:read` (GET /v1/explain/{id}: X1).
  Do not grant `graph:read` or `metrics:read`; the smoke test calls neither. Evidence and explain
  reads are scoped to the principal that asked the query, so one key must serve every step.
- **Digest.** `ApiKeys.digest` is SHA-256 over the key's UTF-8 bytes, with no trailing newline.
  `ApiKeys.digestHex` is lowercase hex (`java.util.HexFormat.of()`), and the document parser
  accepts only `[0-9a-f]{64}`. `printf '%s' ... | sha256sum` produces exactly that.
- **Key format.** 32 to 512 characters of `[A-Za-z0-9._~+/=-]`. A base64 encoding of 32 random
  bytes (44 characters) qualifies.
- **When it is read.** ECS injects the secret into each API task as
  `SCHOLARCHAIN_API_KEYS_DOCUMENT` when the task starts (`compute.tf` `secrets`, `valueFrom` the
  secret ARN). The process parses it once at startup (`Composition.authenticator`) and never
  re-reads it. So write the document **before** `scripts/deploy.sh` runs. On 2026-11-18 the secret
  had **no version at all** (read-only `DescribeSecret`: no `VersionIdsToStages`). Without a value,
  ECS cannot start the API tasks, the services never stabilize, and deploy.sh records
  VERIFICATION_FAILED. There is then no previous service revision to roll back to (exit 50). A
  document changed after the deploy takes effect only when the tasks are replaced by the next
  approved deployment.
- **Writer.** The human's own administrative credentials, not the read-only profile and not an
  agent. The principal needs `secretsmanager:PutSecretValue` on the secret, plus
  `kms:GenerateDataKey` and `kms:Decrypt` on the data key through Secrets Manager. The key policy
  delegates to IAM.

Run these commands in a private terminal, ideally the one that will launch the deploy session, so
the exported key is inherited. Nothing below puts the key or the document on a command line or in
the shell history. `printf` is a bash builtin, the digest reaches jq through the environment, and
the AWS CLI reads the document from a file.

Paste the block as a whole. Each step prints only a status line, and every check sets `sc_ok`
to `false` when it prints `STOP`. Step 4 (`put-secret-value`) runs only inside an `if` that
requires `sc_ok` to still be `true`, so a `STOP` in steps 1-3 never writes the secret. The block
uses no `set -e`, because in an interactive shell that would close the terminal on the first
failing command. Before pasting, set `AWS_PROFILE` to your own administrative profile; step 5
reads the secret back, so that principal also needs `secretsmanager:GetSecretValue` (and
`kms:Decrypt` through Secrets Manager). The document holds only the digest, and step 5 compares
it in the shell and prints only `match` or `mismatch`.

```bash
set +x   # never trace these commands
sc_ok=true
# 1. Generate the key into the environment without echoing it (32 random bytes, base64, 44 chars).
SCHOLARCHAIN_SMOKE_API_KEY="$(openssl rand -base64 32 | tr -d '\n')"
export SCHOLARCHAIN_SMOKE_API_KEY
if [[ "$SCHOLARCHAIN_SMOKE_API_KEY" =~ ^[A-Za-z0-9._~+/=-]{32,512}$ ]]; then echo "key: well formed"; else echo "key: STOP"; sc_ok=false; fi
# 2. Its digest, as ApiKeys.digest computes it: SHA-256 of the UTF-8 bytes, lowercase hex.
SC_DIGEST="$(printf '%s' "$SCHOLARCHAIN_SMOKE_API_KEY" | sha256sum | cut -d' ' -f1)"
if [[ "$SC_DIGEST" =~ ^[0-9a-f]{64}$ ]]; then echo "digest: 64 lowercase hex"; else echo "digest: STOP"; sc_ok=false; fi
# 3. The api-keys-v1 document in a private temporary file (mktemp creates it mode 0600), checked
#    to hold exactly one key whose digest is the one computed in step 2.
doc="$(mktemp "${TMPDIR:-/tmp}/api-keys-v1.XXXXXX")" || doc=""
if [[ -n "$doc" ]] &&
  SC_DIGEST="$SC_DIGEST" jq -n '{schemaVersion: "api-keys-v1",
    keys: [{principalId: "smoke-test", sha256: env.SC_DIGEST,
            scopes: ["query:write", "jobs:read", "evidence:read", "explain:read"]}]}' >"$doc" &&
  SC_DIGEST="$SC_DIGEST" jq -e '(.keys | length) == 1 and .keys[0].sha256 == env.SC_DIGEST' "$doc" >/dev/null; then
  echo "document: ok"
else
  echo "document: STOP"; sc_ok=false
fi
# 4. Only when steps 1-3 all passed: write it as the secret's new current version with your own
#    credentials. The output shows only the ARN, the version ID and its stages, never the value.
if [[ "$sc_ok" == true ]]; then
  if aws secretsmanager put-secret-value --region us-east-1 \
    --secret-id scholarchain/course/api-keys-document --secret-string "file://${doc}" \
    --query '{arn: ARN, versionId: VersionId, stages: VersionStages}' --output json; then
    echo "secret: written"
  else
    echo "secret: STOP (put-secret-value failed)"; sc_ok=false
  fi
else
  echo "secret: NOT WRITTEN (a step above printed STOP; fix it and paste the block again)"
fi
# 5. Read-only check: the exported key hashes to the digest now stored as the current version.
#    Both values stay in shell variables; only match or mismatch is printed.
if [[ "$sc_ok" == true ]]; then
  sc_stored="$(aws secretsmanager get-secret-value --region us-east-1 \
    --secret-id scholarchain/course/api-keys-document --query SecretString --output text |
    jq -r '[.keys[] | select(.principalId == "smoke-test") | .sha256] | if length == 1 then .[0] else "" end')" || sc_stored=""
  sc_exported="$(printf '%s' "$SCHOLARCHAIN_SMOKE_API_KEY" | sha256sum | cut -d' ' -f1)"
  if [[ -n "$sc_stored" && "$sc_stored" == "$sc_exported" ]]; then echo "exported key vs stored digest: match"; else echo "exported key vs stored digest: mismatch (STOP)"; fi
fi
# 6. Remove the temporary file and the helper variables (keep SCHOLARCHAIN_SMOKE_API_KEY).
[[ -z "$doc" ]] || rm -f -- "$doc"
unset SC_DIGEST doc sc_ok sc_stored sc_exported
```

`put-secret-value` replaces the whole document. To add a later key (for example a demo client),
rebuild the document with every entry. Keep the smoke-test key in a password manager or in a mode
0600 file outside the repository. Only its digest is stored in AWS, and a lost key means issuing
a new one and redeploying. Re-export `SCHOLARCHAIN_SMOKE_API_KEY` in any shell that runs the
deploy.

#### Deploy 2 order (summary)

1. Commit this change (commit `C`), then build the image at `C` from the clean tree
   (`sbt dockerLocal`).
2. Write the API-key document (procedure above). This can happen any time before step 5.
3. Export the plan variables, then run `scripts/plan.sh --env course`. Check the counts against
   the table above. In particular, `aws_vpc_security_group_ingress_rule.alb_https` must not be in
   the change list.
4. Commit the approval record (commit `A`), as in "Human approval flow for a deployment".
5. Export the deploy variables in the session environment. deploy-engineer then runs
   `scripts/deploy.sh --env course --plan-dir <dir> --approval-record <record>`.

### Phase 15 cycle 1: Neptune on (work order 01)

`environments/course.tfvars` sets `enable_neptune = true` on top of Phase 14 deploy 2 (human
decision `docs/agent-runs/phase-15/decision-neptune-on.md`). It keeps the `variables.tf`
defaults: one db.t4g.medium writer (`neptune_serverless` false, `neptune_reader_count` 0), engine
1.4.8.1 (family `neptune1.4`), 7-day automated backups, deletion protection and a final snapshot
(`cleanup_mode` false). On 2026-11-19, `DescribeDBEngineVersions` still listed 1.4.8.1 and
`DescribeOrderableDBInstanceOptions` listed db.t4g.medium for it in five us-east-1 Availability
Zones. No Neptune cluster, snapshot, subnet group or cluster parameter group of this stack existed
then, so nothing collides with the new names. graph-api stays at 0 (query-worker goes to 1 only through work order 02)
and `services_graph_run_id` / `services_er_run_id` stay as they are. The cluster starts **empty**.

**What the toggle adds.** These rows compare two local-backend review plans of 2026-11-19, with
Neptune off and on: 322 and 330 creations.

| Change | Resources |
|---|---|
| create (8) | `aws_neptune_subnet_group.graph[0]` (data subnets), `aws_neptune_cluster_parameter_group.graph[0]` (audit log on, `neptune_query_timeout` 20000 ms), `aws_neptune_parameter_group.graph[0]`, `aws_cloudwatch_log_group.neptune["audit"]` and `["slowquery"]` (data key, `log_retention_days`), `aws_neptune_cluster.graph[0]` (encrypted with the data key, IAM database authentication, bulk-load role attached), `aws_neptune_cluster_instance.graph[0]` (writer, not publicly accessible; the one high-cost creation), `aws_cloudwatch_metric_alarm.neptune_cpu[0]` |
| IAM, update in place | `aws_iam_role_policy.task` for query-api, graph-api and query-worker: + `ReadGraph` (`neptune-db:ReadDataViaQuery`, `neptune-db:GetQueryStatus` on the cluster's `neptune-db` ARN). `aws_iam_role_policy.loader`: + `NeptuneBulkLoad` (`neptune-db:StartLoaderJob`, `neptune-db:GetLoaderJobStatus`, same ARN). `aws_iam_role_policy.pipeline_operator`: + `ReadNeptuneGraphLock` (`dynamodb:GetItem` on ArtifactRegistry, `dynamodb:LeadingKeys` = `neptune-graph/scholarchain-course-graph`) and + `DecryptGraphLockReadThroughDynamoDB` (`kms:Decrypt` through DynamoDB only) |
| update in place | `aws_sfn_state_machine.pipeline` (`NeptuneLoadOptedIn` and `NeptuneLoad` appear, EmbedWork's success goes to `NeptuneLoadOptedIn`, `ValidateRunInput` accepts `neptuneLoad: true`); `aws_cloudwatch_dashboard.main` (Neptune widget) |
| replace | the 6 service and 3 pipeline task definitions: `SCHOLARCHAIN_NEPTUNE_ENDPOINT` and `SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT` change from `neptune-disabled.invalid` to the cluster endpoints. Every deploy at a new commit replaces them anyway (new image tag), and the 6 ECS services are updated in place to the new revisions |
| unchanged | the Neptune security group and its rules, the bulk-load role and its policy (both exist with Neptune off), and every DynamoDB, S3, S3 Vectors, SQS, KMS and Secrets Manager resource (no attribute of theirs depends on `enable_neptune`) |

A local-backend plan only creates resources, so the real delta comes from `scripts/plan.sh --env course`
at the committed change. Against the deploy 14 state, expect: create 8, replace 9 (the task
definitions), update in place for the 6 ECS services, the state machine, the dashboard and the IAM
role policies above, plus `pipeline_states` and possibly `service_rollback_states` (both re-rendered
because the task definitions are replaced, as in every earlier plan at a new commit). Expect no
stateful deletion or replacement. `summary.json` lists four new stateful creations: the cluster, the instance and the two Neptune log groups.

**Running services.** The task definitions change, so deploy.sh rolls the four running APIs to new
revisions. query-api builds its Neptune client from the reader endpoint but makes no Neptune call
at startup, readiness or warm-up (`Composition.scala` `queryApi`, `warmUpSteps`). The smoke query
(a top-5 ranking) reads no Neptune, so the smoke test is unaffected. deploy.sh waits only for
services with desired > 0, and the smoke test records graph-api as "desired 0" (query-worker runs 1 task with work order 02, flagged below).
The cluster and its instance take minutes to create (UNVERIFIED for this account; Neptune
instances commonly take 10-20 minutes). The task definitions need only the cluster endpoint,
which exists before the instance. Everything stays inside deploy.sh's apply bound
(`SC_TF_TIMEOUT` 3600 s).

**graph-api against an empty cluster (for cycle 2).** Its readiness probe is
`reader.node(<probe researcher ID>)` (`Composition.scala` `graphApi`). `GraphReader.node`
(`modules/storage/.../neptune/GraphQueries.scala`) returns `Right(None)` when no vertex matches,
and the probe passes on any `Right`. So graph-api becomes **ready on an empty cluster** once IAM
authentication and the network path work. Readiness therefore does not prove that a graph is
loaded, and every graph route on an empty cluster answers "not found". Cycle 2 must show the loaded
graph some other way: the NeptuneLoad stage's exit 0 and the lock item's `runId` equal to the new
`services_graph_run_id`. graph-api does not read the run ledger binding.

**The Neptune-loading pipeline run after cycle 1.** Nothing more is needed in Terraform or the
scripts. The per-run approval record carries `neptune_load: true`. run-bounded-pipeline.sh requires
`toggles.neptune` true in the cycle-1 outputs file, and reads the lock key from that file's
`SCHOLARCHAIN_NEPTUNE_ENDPOINT` (first DNS label `scholarchain-course-graph`, which equals
`neptune_endpoints.writer`, and is exactly what `LoaderCommands.clusterKey` derives). It reads the
table from `SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE`, and it reads the lock with one consistent
`GetItem`, which the pipeline-operator role now holds. The state machine runs NeptuneLoad last
(storage-loader `neptune-load`, bound 2700 s; 4500 s in course since work order 54). The worst case with Neptune was 629 minutes, inside
`pipeline_timeout_minutes` 640, and the script waited 660 (cycle 1; since Phase 15 work order 13:
719, 720 and 740; since work order 43: 709, 720 and 740; since work order 54 in course: 739, 750
and 770, "Bounded pipeline stages"). Ordering constraints:

- `P` (the pipeline record's commit) may differ from the cycle-1 deployed commit `C` only under
  `reports/**` and `docs/agent-runs/**`. Commit any `experiments/**` file either with or before
  the cycle-1 change (so that it is part of `C`), or after the pipeline run. A commit between the
  deployment and the run makes run-bounded-pipeline.sh refuse (exit 21).
- The run's IDs are new. The resolved configuration, and so every stage's run ID, now includes
  the real Neptune endpoints instead of the placeholder.
- One cluster holds one graph run for ever (see "Neptune: one graph run per cluster"). Only one
  run may opt in. A failed NeptuneLoad after the lock is taken needs a human graph reset.

**Turning Neptune off later.** With `cleanup_mode` false the cluster has deletion protection. A
plan that only sets `enable_neptune = false` destroys the instance and then fails on the cluster
deletion. The cluster is left with no instance: storage is still billed, and the state needs a
reviewed follow-up. The supported full removal is `scripts/cleanup.sh`, which destroys the cluster
without a final snapshot. Since Phase 15 work order 66 the Neptune-only protection variable
`neptune_deletion_protection` exists: removing Neptune alone is a first plan with
`neptune_deletion_protection = false` (in place, no outage), then a second plan with
`enable_neptune = false`, which deletes the cluster and its instance (deploy.sh gate 6: a
human-run apply). Outside cleanup mode the deletion takes
the final snapshot `scholarchain-course-graph-final`. Terraform does not manage it, so it stays
(USD 0.021/GB-month) until a human deletes it. A second enable/disable cycle would collide with
that snapshot name. Either removal is a destructive change that the human approves.

**Cost.** From `pricing:GetProducts`, AmazonNeptune, us-east-1, read 2026-11-19 (effective
2026-08-01):

| Item | Rate | Per day | 730 h |
|---|---|---|---|
| db.t4g.medium writer, Standard storage configuration | USD 0.093/h | USD 2.23 | USD 67.89 |
| Storage (General Purpose) | USD 0.10/GB-month | about USD 0 for the course sample | |
| I/O requests | USD 0.20 per million | about USD 0 at sample scale | |
| Backup and final snapshot storage | USD 0.021/GB-month | about USD 0 (automated backups up to the volume size are free: UNVERIFIED) | |
| CPU credits above baseline (burstable class) | USD 0.15/vCPU-h (the Price List row names db.t3; t4g UNVERIFIED) | only under sustained load, for example experiment D | |
| Audit and slow-query log ingestion, one alarm | CloudWatch list prices (UNVERIFIED) | cents | about USD 0.10 for the alarm |

The whole environment while cycle 1 is up: deploy 2 (about USD 3.8/day: NAT, four API tasks,
ALB, baseline) plus Neptune USD 2.23/day is **about USD 6.0/day**. The month-to-date spend from
the AWS Budgets `scholarchain-course-monthly` was USD 10.87 of USD 25 on 2026-11-19, forecast USD
13.65 before this change. At USD 6.0/day the rest of the bound lasts about 2.3 days, before any
pipeline run (USD 0.20-0.30 for the bounded sample, as p14-sample-08 cost; about USD 4 of EMR at
the stage bounds) or Bedrock tokens. A Neptune free trial for new Neptune accounts may exist
(UNVERIFIED, not counted). Work order 02 (next section) adds about USD 0.62/day more.

**Phase 15 cycle 1 order (summary).** Commit this change together with work order 02 (one commit
`C`, see the next section), build the image at `C`, run `scripts/plan.sh --env course` from the
clean tree, check the delta above and the next section's, commit the plan approval record, and
deploy-engineer runs `scripts/deploy.sh`. Commit the deployment evidence. Then follow "Human
approval flow for a bounded pipeline run" with `neptune_load: true` and the new `outputs.json`.

### Phase 15 work order 02: experiment infrastructure (same change set as cycle 1)

Source: the gaps of `docs/agent-runs/phase-15/agent-report-01.md` that infra-engineer owns. They
land in the same commit and plan as cycle 1: a later change under `infra/**` or `scripts/**`
before the Neptune-loading pipeline run would make run-bounded-pipeline.sh refuse that run (the
C..P rule, G7).

**G1, experiment-operator role** (`iam.tf` `experiment_operator`, output
`experiment_operator_role_arn`). Read-only and exactly the runner's calls: Step Functions
DescribeExecution and GetExecutionHistory on pipeline executions; `kms:Decrypt` through Step
Functions with the documented encryption context `aws:states:stateMachineArn` = the pipeline
state machine; EMR ListClusters (no resource-level permission exists), DescribeCluster,
ListBootstrapActions, ListSteps, ListInstanceGroups, ListInstances and GetManagedScalingPolicy on
clusters tagged `Project` (DescribeCluster, ListInstanceGroups and ListBootstrapActions are the
three actions of the AWS CLI's composite `emr describe-cluster`, which fails when any of them is
denied; ListBootstrapActions was added by Phase 15 work order 99, review-report-32 finding 2;
ListInstanceFleets, which that command calls instead of ListInstanceGroups for a fleet cluster,
is not granted because the pipeline creates instance-group clusters only); S3 GetObject of the Hadoop `pipeline-report.json`, the Spark `spark-run-report.json`
and `logs/emr/*`, ListBucket on `logs/emr/`, and `kms:Decrypt` through S3; SQS GetQueueAttributes
on the four queues; ECS DescribeServices on this cluster; CloudWatch GetMetricData (resource `*`
only); and, since repair 01, Service Quotas GetServiceQuota on the Bedrock quotas listed in
`experiment_bedrock_quota_codes` (default `L-CCA5DF70`, "Cross-region model inference requests
per minute for Anthropic Claude Haiku 4.5"). There is no write, no secret read, and no DynamoDB, Neptune or Bedrock access. It is
assumed through the deployer trust with MFA, like the other operator roles. `run-experiment.sh`
no longer fails a run when GetManagedScalingPolicy (or any later collection read) is denied. The
raw file holds `{"error": ...}`, run-record.json lists the read under `collectionErrors`, and
`resourceLimits.emrManagedScaling` is null. The gap stays visible and is never dropped.

**Experiment-operator session** (repair 01, reviewer risk R-a). The runner cannot refresh an MFA
session without a prompt, so a run must finish inside one session. The role's
`max_session_duration` is 7200 s, and the manifest schema now bounds `maxDurationMinutes` at 100
(was 720), which leaves 20 minutes for the gates, the final CloudWatch export and the record. The
AWS CLI profile must ask for it: `duration_seconds = 7200` (the CLI default is 3600). Role chaining
caps any session at one hour whatever the role allows
([IAM: role sessions](https://docs.aws.amazon.com/IAM/latest/UserGuide/id_roles_use_switch-role-console.html),
[troubleshooting](https://docs.aws.amazon.com/IAM/latest/UserGuide/troubleshoot_roles.html)). The
full 2 hours therefore need a source profile with an IAM user's credentials and `mfa_serial`. With
an IAM Identity Center (SSO) or other assumed-role source, the session is 1 hour, which covers
every current manifest (at most 45 minutes) when the session is fresh: assume the role right
before the run. No current manifest becomes invalid.

**G2, ECS autoscaling** (`autoscaling.tf`, `compute.tf`; repaired in Phase 15 repair 01, findings
1 and 2 of review-report-01). query-api and graph-api move to `aws_ecs_service.scaled` (moved
blocks, no replacement), which ignores `desired_count`. Every other service stays in
`aws_ecs_service.service` and keeps following `service_desired_counts` (query-worker included).
Bounds: `service_autoscaling_min_tasks` 1 and `service_autoscaling_max_tasks` 2. The toggle guards
require min <= max <= `max_tasks_per_service`, and a scaled service's count must be 0 or within
[min, max].

Policies. Each autoscaled service has two target-tracking policies, both with scale-in enabled:

- **requests**, the scaling metric: customized metric math `FILL(requests, 0)`, where `requests` is
  `AWS/ApplicationELB` `RequestCountPerTarget` (Sum, one minute) of the service's own target group,
  target `service_autoscaling_request_target` requests per task per minute: default 10 in
  `variables.tf`, and **4** in the course environment (`course.tfvars`, Phase 15 work order 04,
  human decision `docs/agent-runs/phase-15/decision-05-request-target.md`; see "Request target 4"
  below). FILL turns a
  minute without a datapoint into 0, so the metric never has insufficient data (target tracking
  "does not perform scale in" on insufficient data). AWS documents `FILL(m1,0)` for exactly this
  case ([target tracking considerations](https://docs.aws.amazon.com/comprehend/latest/dg/targettracking.html))
  and supports metric math in target tracking for ECS services
  ([metric math](https://docs.aws.amazon.com/autoscaling/application/userguide/application-auto-scaling-target-tracking-metric-math.html)).
  Observed in this account on 2026-11-19 (read-only GetMetricData, 6 hours, one-minute periods):
  the ALB published `RequestCountPerTarget` = 0 every minute for each target group with healthy
  targets, nothing for graph-api's empty target group, and `FILL(m, 0)` returned 360 zeros for
  both. (The earlier design's premise, "no datapoint for a minute without requests", was wrong
  for target groups with healthy targets.)
- **cpu**, `ECSServiceAverageCPUUtilization`, target 60 %: a second scale-out trigger for
  CPU-bound load, and a second condition for scale-in.

Why request count: both services are I/O-bound. query-api waits seconds on Bedrock; graph-api
waits on Neptune. So the request rate follows demand when CPU may not.

Why the service no longer flaps (finding 1). Before the repair the request policy could only scale
out, so the CPU policy alone decided scale-in, and idle CPU during I/O-bound load removed the
second task again after each cooldown. Application Auto Scaling "will scale out ... if any of the
target tracking policies are ready for scale out, but will scale in only if all of the target
tracking policies (with the scale-in portion enabled) are ready to scale in", and with several
policies it "scales based on the policy that provides the largest capacity"
([how target tracking works, "Multiple scaling policies"](https://docs.aws.amazon.com/autoscaling/application/userguide/target-tracking-scaling-policy-overview.html);
the same rule on the [ECS page](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/service-autoscaling-targettracking.html)).
Now the request policy has scale-in enabled, so it must agree to every scale-in. While requests
arrive at R per minute in total, it asks for ceil(R / T) tasks (T the request target, 4 in the
course environment), and target tracking "won't
scale-in if it calculates that removing a minimum unit of capacity would likely bring the metric
back above the target value" (same overview page). With R above T per minute, removing the second
task would put the remaining one above target, so there is no scale-in during the load, whatever
the CPU says. Once the load ends, FILL gives 0, the CPU is idle, both policies are ready, and the
service scales in to the minimum. The tftest `scaling no-flap` assertions pin this configuration
(request policy scale-in enabled, FILL in its metric, both policies target tracking), and
`test-terraform-scaling.sh` checks that disabling the request policy's scale-in, removing FILL,
or pointing the metric at another service's target group fails the test. "No other policy" (a
StepScaling scale-in would not be vetoed by the target-tracking policies) cannot be a tftest
assertion, because a terraform test cannot enumerate every resource of a type. It is a static
check in `test-terraform-scaling.sh` (the root module declares exactly the policies `cpu` and
`requests`, no module call and no `*.tf.json` file), and an extra StepScaling policy on
query-api fails it (Phase 15 repair 02, review-report-02 finding M1).

Expected timing. The managed alarms' datapoint rules are not in the documentation. The values
below (high alarm 3 of 3 one-minute datapoints above the target; low alarm 15 of 15 below about
90 % of the target) are the commonly observed defaults and are UNVERIFIED for this account. After
the apply, read them with `aws cloudwatch describe-alarms --alarm-name-prefix
TargetTracking-service/scholarchain-course-cluster/query-api` (read-only: `EvaluationPeriods`,
`DatapointsToAlarm`, `Threshold`). Cooldowns: scale-out 60 s, scale-in 300 s. Task start: Fargate
start and image pull (about 1 minute), then the ALB health check (2 healthy checks 15 s apart; 90 s
grace period). A scale-in removes the task through ALB deregistration (70 s delay).

| Event (load starts at t = 0 and stays above the target, 4 requests per minute in the course environment) | Expected time |
|---|---|
| high alarm on the request metric (3 one-minute datapoints, plus 1-2 minutes of metric delay); desired count 2 | t = 3-5 min |
| second task running and healthy in the target group | t = 5-7 min |
| during the load: no scale-in (the request policy keeps asking for 2) | until the load ends |
| load ends at t = L; low alarm on the request metric after 15 zero datapoints plus metric delay; desired count 1 (the CPU low alarm is already in ALARM, the 300 s scale-in cooldown has passed) | L + 16-18 min |
| running count 1 (deregistration 70 s, task stop) | L + 17-20 min |

Application Auto Scaling also turns scale-in off while an ECS deployment is in progress (ECS page
above), so no scale-in happens during `deploy.sh`.

**Request target 4** (Phase 15 work order 04; human decision
`docs/agent-runs/phase-15/decision-05-request-target.md`; design in experiment-engineer's step 1e,
`experiments/README.md`, reviewed in review-report-05). `course.tfvars` sets
`service_autoscaling_request_target = 4`; the `variables.tf` default stays 10.

- Why: the Bedrock quota `L-CCA5DF70`, cross-region requests per minute for Claude Haiku 4.5, has
  the applied value **10** in this account and Region (read-only GetServiceQuota, 2026-11-19), and
  it stays at 10 (decision-04). Every answered query makes at least one Haiku call. At target 10 no
  unthrottled load can scale out: 3 minutes above 10 need 33 requests, and the quota allows 30. A
  throttled query abstains with `MODEL_TRANSIENT` (HTTP 200), often faster than an answered query,
  so a throttled run would measure the quota, not the scaling. A quota increase is a human decision
  outside Terraform.
- Normal-use effect: more than 4 queries per minute to query-api, sustained for 3 minutes, adds a
  second query-api task (maximum 2, `service_autoscaling_max_tasks`); after about 15 minutes below
  the target it is removed again (alarm shapes UNVERIFIED, see above). One extra 0.5 vCPU / 1 GB
  task costs about USD 0.025 per hour while it runs. The variable is shared, so graph-api gets the
  same target once cycle 2 sets its count to 1.
- Plan effect against the deploy 14 state: no in-place update. Deploy 14 had no autoscaling
  resources, so `aws_appautoscaling_policy.requests["query-api"]` is a **create** with
  `target_tracking_scaling_policy_configuration.target_value` 4. `aws_appautoscaling_policy.cpu["query-api"]`
  (target 60) and `aws_appautoscaling_target.service["query-api"]` (min 1, max 2) are creates too,
  and the output `service_autoscaling` is **new**, with `["query-api"].request_target` 4. The
  target value adds no resource action to the C1' change; only the attribute value differs. An
  in-place update of the requests policy (`target_value` 10 -> 4, output 10 -> 4) applies only
  against a C1' state applied without decision-05. The tftest compares the policy with the
  variable, so no test literal changes.

Experiment D, `d-query-scaling` (experiment-engineer's step 1e design: 2 closed-loop clients x 120
requests, about 7.6 requests per minute at 15.8 s per answered query, so under the quota, then a
25-minute `scaleInTailMinutes`):

- Each calendar minute holds 3 or 4 waves of 2 requests, so 6-8 requests: above 4 per task at 1
  task, so the high alarm and desired 2 are expected at t = 3-5 minutes (ceil(7.6 / 4) = 2; max 2).
- The second task is expected healthy at t = 5-7 minutes; both tasks serve until the load ends at
  about t = 15.8 minutes.
- During the load at 2 tasks (3-4 per task, not above 4): removing a task would give 6-8 > 4, so no
  scale-in and no flapping. derive.py's `scaleInDuringLoad` is expected to stay false.
- After the load: desired 1 at about t = 32-34 minutes, running 1 at about t = 34-36 minutes. The
  tail ends at about t = 40.8 minutes, plus one metric period, which leaves about 5-7 minutes of
  margin. If the deployed low alarm needs more than 15 datapoints, the margin shrinks accordingly:
  check `describe-alarms` before the run.
- The scale-out is reliable while the answered latency stays at or below about 20 s (above that,
  minutes with only 2 waves break the 3-minute high-alarm run). The second task adds no answer
  capacity, because the quota is account-wide: the run measures the scaling mechanism and its
  timing. The sweep `d-query-load` (at most 8 requests per level, 120 s pauses) cannot scale out at
  target 4 or 10.
- `requests.csv` records `abstained` and `abstention_code` per request, and
  `runIds.requestOutcomes` counts them, so D separates answers from abstentions; any throttle is
  reported as BEDROCK THROTTLED.

How the switch works (symmetric since repair 01, finding 2). Every scaled service has a scalable
target while `enable_services` is on (`local.scaled_target_bounds`):

| Configured count | Target bounds | Policies |
|---|---|---|
| above 0, `enable_ingress` on | [min, max] = [1, 2] | request and CPU |
| 0 | min = max = 0 (holds the service at 0 tasks) | none |
| above 0, `enable_ingress` off | min = max = count | none (no request metric to follow) |

`RegisterScalableTarget` moves an active resource's capacity into the bounds, also on an update of
an existing target ([API reference](https://docs.aws.amazon.com/autoscaling/application/APIReference/API_RegisterScalableTarget.html)).
ECS services accept a minimum of 0, and `MinCapacity=0,MaxCapacity=0` is the documented way to
take a target to zero
([Application Auto Scaling tutorial](https://docs.aws.amazon.com/autoscaling/application/userguide/application-auto-scaling-tutorial.html)).
So graph-api stays at 0 in cycle 1. Cycle 2 sets its count to 1 in `course.tfvars`: the bounds
change from 0/0 to 1/2, the policies are created, and the update starts one task. Setting a scaled
service back to 0 now stops its tasks (before the repair the target was removed and the last count
stayed).

How deploys and rollbacks behave:

- `deploy.sh` waits for every service whose configured count is above 0. The `ecs_services`
  output is the configured count, not the live one. Before `services-stable`, deploy.sh now waits
  (at most 30 x 10 s) until ECS reports a desired count above 0. An autoscaled service gets its
  count from Application Auto Scaling asynchronously after the target update, and
  `services-stable` on a desired count of 0 succeeds at once (reviewer risk R-b; it matters in
  cycle 2, when graph-api's target goes from 0/0 to 1/2).
- Application Auto Scaling turns scale-in off while an ECS deployment runs.
- A Terraform apply no longer resets a scaled service's count.
- The service-rollback state machine passes only the task definition, so a rollback keeps the
  current count.
- `scripts/plan.sh` lists `high_cost_capacity_increases` in `summary.json` and in the printed
  summary (finding 3): an ECS service whose `desired_count` goes up on update (query-worker 0 -> 1
  against the deploy 14 state) and a scalable target whose `max_capacity` goes up (query-api's new
  target, max 2). graph-api's 0/0 target is not listed.
- At plan review, the real S3-backend plan must show `aws_ecs_service.service["query-api"]` and
  `["graph-api"]` as "has moved to" `aws_ecs_service.scaled[...]`, with no destroy of an ECS
  service, and two new scalable targets (query-api 1/2, graph-api 0/0).

**G3, embedding workers (justification; not implemented).** Embedding is one bounded batch per
pipeline run: `embed-enqueue` refuses more than `embedding_max_units` units or
`embedding_max_estimated_tokens`. Sequential `embed-work` sessions (RunTask, at most
`embed_work_max_iterations`, each bounded in messages, tokens and time) drain the queue inside the
state machine, so cost and duration are bounded deterministically. The binding constraint is the
Bedrock quota, not worker count: p14-sample-08 saw 497 InvocationThrottles with one worker. More
workers would add throttles, not throughput. A backlog-scaled design would need four things:

- a long-running embed-worker ECS service (desired 0..N);
- target tracking on a metric-math metric, `ApproximateNumberOfMessagesVisible` /
  `RunningTaskCount`;
- the state machine waiting on queue drain instead of the RunTask loop;
- a daemon mode of `RagEmbeddingMain embed-work` with SIGTERM drain (rag-engineer code; today
  each session exits with code 9 when it stops at a bound).

That is not a small infrastructure-only change. Experiment C can still measure queue depth,
throttling and drain time on the bounded design.

**G4, API latency alarms** (`observability.tf` `api_latency_p95`). One alarm per API target group
fires on p95 `TargetResponseTime` above `api_latency_p95_threshold_seconds`: query-api 20 s (the
synchronous deadline is 21 s), graph-api, jobs-api, evidence-api and explain-api 2 s. It needs 3
of 5 one-minute periods, and missing data is not breaching. A dashboard widget shows the p95 per
API, and a second widget shows the scaled services' running and desired tasks.

**G5, experiment counters and metrics** (`scripts/run-experiment.sh`, `scripts/lib/experiment.sh`,
`scripts/lib/metrics.sh`). For A and B, the runner also collects these raw files, all listed with
sha256 in `run-record.json`:

- `emr-instances.json` (ListInstances, with each instance's start and end, for capacity over time);
- `hadoop-pipeline-report.json` (the driver's `scholarchain.<stage>/<name>` counters) and
  `spark-run-report.json`, from the run directories in the committed run manifest;
- `mapreduce-job-events.jsonl` (the job-level events of the MapReduce job history files under the
  cluster's EMR log prefix, at most 50 files of 50 MB);
- `job-counters.json`: launched, failed and killed tasks, shuffle bytes, record counts and failed
  jobs per MapReduce job; per Hadoop sub-stage `inputRecords` (`INPUT_RECORDS`),
  `rejectedRecords` (`REJECTED`) and `outputRecords` from the stage's real output counter (policy
  `hadoop-stage-output-counters-v1`: normalize `<dataset>.ACCEPTED`, identifiers `GROUPS`, teams
  `EMITTED_PAIR`, blocking `CANDIDATE_DRAFTS`, candidates `<kind>.MATCH_CANDIDATES`; no Hadoop job
  defines an `OUTPUT_RECORDS` counter, review-report-01 finding 4).

Every job history file that is skipped (size or count bound), cannot be read, cannot be
decompressed, or holds no job-level event is one `collectionErrors` entry in `run-record.json`.
`runIds.mapreduceJobHistoryFiles` counts only the files whose events were kept, and the result
line prints `collectionErrors=<n>` (finding 5).

Two limits apply. That EMR archives the job history under the log URI is UNVERIFIED: when no
file is found, `job-counters.json` says `available: false`. Spark task counts and shuffle bytes
exist in no source that outlives the transient cluster. They are recorded as a gap (null with a
reason), never as 0. Closing that gap needs a Spark event log in S3 (an EMR configuration change,
which risks the Spark stage) or task metrics in the Spark run report (spark-engineer). With
`enable_neptune`, the services, recovery and pipeline metric sets add 8 AWS/Neptune series:

- `CPUUtilization`, `FreeableMemory`, `BufferCacheHitRatio`, `MainRequestQueuePendingRequests`;
- `TotalRequestsPerSec`, `OpenCypherRequestsPerSec`, `TotalClientErrorsPerSec`,
  `TotalServerErrorsPerSec`.

Neptune publishes no per-query latency metric.

**G6, Experiment B burst (design; not implemented in this change).** A per-run selector: an
approval-record key `pipeline_profile: baseline|burst`, passed as the execution input
`configProfile`. A Choice state in the state machine picks one of two Terraform-managed
configuration objects: today's file, and an `infra/config/scholarchain-config-course-burst.yaml`
that differs only in the `sparkAnalytics` and Hadoop partition values and, if chosen, the raw
snapshot. run-bounded-pipeline.sh then checks the selected file's sha256. A and B both run from
one deployed commit, and A's configuration is unchanged. Not implemented now, for two reasons:

- On the 256 KiB bounded corpus, more partitions only make more, tinier tasks. They finish in
  seconds, well before a managed-scaling node can start (minutes). p14-sample-08 showed no
  capacity change at minimum capacity. So partitions alone very likely measure nothing.
- A meaningful burst needs a larger input. That is owned by dataset-engineer (the sample rule
  caps samples at 256 KiB), and the human uploads it.

B runs last, after cycle 2, which is a deployment anyway. So the selector and the burst
configuration can land with cycle 2 without an extra deployment. Until then, b0 (the incidental
scale-out of p14-sample-07) is the cheapest EMR scale-out evidence.

**G8, query-load question.** The runner now builds the question from the committed configuration:
the top 5 by distinct coauthors in the latest `graph.windows` window (2015-2026), worded exactly as
in smoke-test.sh. It records the question as `runIds.queryLoadQuestion`. A second, Neptune-reading
request is deferred, because it can only measure Neptune once cycle 2 binds a graph and runs
graph-api. The design is an allowlisted manifest enum, for example `graph-neighbors`. It would
call graph-api with a researcher ID taken from the experiment's own ranking answer
(`GET /v1/evidence/{id}` `researcherIds`, checked against the ResearcherId grammar). It needs no
hard-coded environment value, but it needs the `graph:read` scope on the experiment key. Runner
changes do not touch the C..P rule for experiments (it binds pipeline runs only). So this can land
after the Neptune-loading pipeline run without a deployment.

**Experiment F, query-worker = 1 (flagged for the human at plan review).** `course.tfvars` sets
query-worker to 1, at USD 0.0247/h (USD 0.59/day), so F can show the job queue's retry and
dead-letter path (maxReceiveCount 3). The worker has never run in the cloud. If it cannot start,
deploy.sh's stabilization wait fails the verification and rolls back the services. Set it to 0 to
drop the item. No failure-injection script is added (a new ECS-mutating script would need a guard
binding, a constitutional change). The human triggers the safe failure from their own terminal,
with their own credentials, during F's observation window. It is recorded in the approval record's
`failure_trigger`. Two safe triggers, and what the code says they do (read in repair 01; not yet
observed in the cloud):

- Stop one query-worker task (`aws ecs stop-task --cluster scholarchain-course-cluster --task
  <task ARN> --reason experiment-F`). ECS starts a replacement; a job the stopped task held is
  redelivered after its visibility timeout and retried, up to maxReceiveCount 3.
- Send one malformed message to the query-job queue. The worker does not retry it and it does not
  wait in the dead-letter queue: `QueryJobQueue.receive` (modules/storage, `QueryJobQueue.scala`
  lines 182-205) copies the malformed body to the dead-letter queue, deletes it from the job
  queue and writes a `MALFORMED_MESSAGE` reject record; `QueryWorker.run` (modules/services,
  `QueryWorker.scala` lines 458-495) drains the dead-letter queue after every poll, and a
  malformed dead letter is recorded and deleted (never re-sent). So the dead-letter queue empties
  within seconds of the copy. The `dlq_not_empty` alarm (`ApproximateNumberOfMessagesVisible`
  Maximum over 300 s, 1 of 1) may fire for one 5-minute period or not at all, depending on SQS's
  sampling, and returns to OK on the next period without a purge. Only when the copy or the
  delete fails does SQS redrive the message after maxReceiveCount receives. (The earlier report's
  statement that the alarm stays in ALARM until the message expires or is purged was wrong.)

**Cost of work order 02** (list prices; alarm metrics USD 0.10/month each, UNVERIFIED; the account
may already use its 10 free alarm metrics):

| Item | Standing per day | Per experiment |
|---|---|---|
| G1 experiment-operator role | USD 0 | USD 0 |
| G2 autoscaling: query-api scalable target, 2 policies, 4 managed alarms (the request alarms on a metric-math metric are billed per metric in the expression, UNVERIFIED for managed alarms); graph-api's 0/0 target has no policy and no alarm | about USD 0.02 (USD 0.60/month) | a second query-api task while scaled out: USD 0.0247/h (about USD 0.01-0.02 for a 30-60 minute D run) |
| G2 in cycle 2: graph-api target and policies | about USD 0.02 more | as above |
| G4 five latency alarms | about USD 0.02 (USD 0.50/month) | 0 |
| G5 extra reads and 8 Neptune series | 0 | under USD 0.001 (GetMetricData USD 0.01 per 1000 metrics; S3 GETs) |
| G8 question, G6 design | 0 | 0 |
| query-worker = 1 (flagged) | USD 0.59 | 0 |
| **Work order 02 total** | **about USD 0.63/day** (USD 0.04 without query-worker) | **under USD 0.05** beyond each manifest's own bound |
| With cycle 1 (Neptune USD 2.23/day) and deploy 2 (about USD 3.8/day) | **about USD 6.66/day** for the whole environment | |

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
   graph run per cluster"); otherwise write `false`. A rerun of only the neptune-load of the graph
   run that holds the lock uses a different record and `--neptune-load-only` ("Neptune load-only
   diagnostics run").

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
committed manifest at one commit `E`, before an expiry. The manifest schema is in the header of
`scripts/lib/experiment.sh`: JSON, with no command, path, URL or shell fragment. It has six kinds
for the specification's experiments A-F, with bounded integer parameters only. A seventh kind,
`query-set` (Phase 15 work order 117), runs the fused-retrieval evaluation of decisions 19 and 20,
and its one string parameter is a sha256. Command lines, inputs and outputs are in
`scripts/README.md`; query-set has its own section there.

1. experiment-engineer commits `experiments/<id>/manifest.json`. For kinds A-C
   (`pipeline-baseline`, `pipeline-burst`, `embedding-backlog`) the measured pipeline run's
   evidence (`reports/deployments/pipeline-runs/<run>/run-manifest.json`) is already committed;
   the pipeline run itself is started by deploy-engineer under its own record. Call that commit
   `E`; the tree is clean at `E`. `scripts/run-experiment.sh --validate-manifest <file>` checks
   the manifest offline.
   For kind `query-set`, the same commit `E` also holds the question set
   `experiments/<id>/questions.json` (schema `scholarchain-question-set-v1`). Its sha256 is the
   manifest's `questionsSha256`, so the record binds it through `manifest_sha256`; the record has
   no extra key. `--validate-manifest` also checks the question set's shape, sha256 and count.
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
   (locations only, never the text) before any SUCCEEDED record is written. A FAILED record is
   written only after the same scans (review-report-38). When a scan finds something, the
   locations are added to the reason, and the message says the human decides before anything is
   committed. Without a hit, the message says to commit the files.
   For query-set, which keeps response bodies (decision-20), the scans also refuse:
   - the experiment API key;
   - the API host (the runner relativizes it before writing);
   - any IPv4 CIDR;
   - the addresses of `TF_VAR_ingress_allowed_cidrs`, when it is set.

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

For kind `query-set`, the cost bound is `questionCount` x USD 0.10, which must not exceed
`costBoundUsd`. For example, 30 questions need a bound of at least USD 3.00 (decision-20).
`(questionCount - 1) x pauseBetweenQuestionsSeconds` must also fit in `maxDurationMinutes`. The
script additionally refuses a query-set run in these cases:
- the question set is not committed at `experiments/<id>/questions.json`, or differs from its
  HEAD blob (exit 21);
- the question set is invalid, its sha256 differs from `questionsSha256`, or its count differs
  from `questionCount` (exit 25);
- `SCHOLARCHAIN_EXPERIMENT_API_KEY` or `SCHOLARCHAIN_API_BASE_URL` is missing or malformed
  (exit 11);
- the outputs file shows no running `query-api` or `explain-api` task, or no `evidence-api` task
  when `maxEvidenceReadsPerQuery` > 0 (exit 25).

The key needs the scopes `query:write`, `explain:read` and `evidence:read`.

query-set adds no AWS operation and no IAM action. The calls go over HTTPS to the API, plus
query-load's Bedrock quota and CloudWatch reads, so the `experiment_operator` policy is unchanged.

### Rollback path

`scripts/rollback.sh` never calls `ecs:UpdateService` itself, and the release-deployer role has
no `ecs:UpdateService` grant: UpdateService has no IAM condition key for the desired count, so a
direct grant could scale a service past `max_tasks_per_service`. Rollback starts the
`<prefix>-service-rollback` state machine (`workflow.tf`) once per service. Its only task passes
`Cluster` (fixed), `Service` and `TaskDefinition` to UpdateService and nothing else, so desired
counts and network settings stay as Terraform declared them. Its role has one UpdateService
statement per service (Phase 14 repair 33, review 35): the resource is exactly that service's ARN
(`service/<prefix>-cluster/<service>`), with ArnEquals `ecs:cluster` = the cluster and ArnLike
`ecs:task-definition` = `task-definition/<prefix>-<service>:*`, so no service can be switched to
another service's task definition (and with it to that service's task role and code).
`scripts/rollback.sh` refuses the same mismatch (exit 62) before it reads AWS or starts any
execution. UpdateService to a task definition that names an execution role
and a task role needs `iam:PassRole` on both, so the role may also pass exactly the shared
execution role and the six service task roles, only to `ecs-tasks.amazonaws.com`
(`PassServiceTaskRoles`, Phase 14 repair 32: deploy 3's automatic rollback failed with
AccessDenied on `iam:PassRole` for the execution role; smoke check S6 only checks that the state
machine is ACTIVE). `tests/service_rollback_passrole.tftest.hcl` fails when that statement is
missing, loses its condition, uses a wildcard resource, misses a role that a service task
definition names, names another role, or when an UpdateService statement is missing for a
service, covers `service/*` or a family wildcard, or binds a service to another service's family.
Authorization is either deploy.sh's own failed deployment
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
EMR clusters, executions and tasks, T4 bucket contents including all object versions, T5 the
tagged resources grouped by the specification's cleanup categories with the treatment of each, and
T6 the ACM certificates of the API hostname and that hostname's records in the human-owned zone,
T7 the VPC endpoints in the stack VPC, each marked `terraform` or `NOT-TERRAFORM`, with EMR's
`emr-service-vpce` marked `EMR-CREATED`). It makes only read calls and writes only the local
inventory. With nothing deployed the dry-run is still meaningful: it records the empty "before"
baseline (every section absent or empty).

In T7 an endpoint is `terraform` only when it is not `EMR-CREATED`, its service name starts with
`com.amazonaws.` (the only kind `network.tf` creates), and it carries this stack's default tags
(`ManagedBy = terraform`, `Project`, `Environment`). `EMR-CREATED` (tag `Name = emr-service-vpce`
or an `emr-service` service name) always means `NOT-TERRAFORM`, because EMR may copy the
cluster tags, which include the stack's default tags, onto the endpoint it creates.

**Pending human decision (T7).** The destroy (X3) removes only Terraform's endpoints. A
`NOT-TERRAFORM` endpoint, typically the one EMR creates for emr-spark-8.x private-subnet
clusters, stays behind. It can make the destroy fail with DependencyViolation on a subnet,
security group or the VPC, and it bills hourly. Today `--execute` does not remove it: the human
removes it in a separate reviewed action, then re-runs cleanup. Whether `--execute` should gain
a step that deletes these endpoints is for the human to approve. Such a step would delete only
NOT-TERRAFORM endpoints of the stack VPC, listed first.

| Category | Treatment by `--execute` |
|---|---|
| Ephemeral EMR resources | running pipeline executions stopped, active environment clusters terminated (X1); EMR configuration destroyed (X3) |
| ECS services and tasks | pipeline tasks stopped (X1); services, task definitions and cluster destroyed (X3) |
| Load balancers and networking | ALB (deletion protection lifted in X2), VPC, subnets, NAT and Terraform's endpoints destroyed (X3); a NOT-TERRAFORM endpoint such as EMR's `emr-service-vpce` is listed by T7 and not removed (pending human decision above) |
| Neptune | deletion protection lifted (X2), cluster destroyed (X3) |
| DynamoDB tables | deletion protection lifted (X2), tables destroyed (X3) |
| S3 Vectors indexes and bucket | deletion denial lifted (X2), destroyed (X3) |
| Optional OpenSearch | not part of this stack |
| ECR images | repository and images destroyed (X3) |
| S3 buckets and retained evidence | emptied (all versions) and destroyed (X3); the evidence required for grading is in Git, so `--execute` refuses a dirty tree (everything committed first) |
| Terraform state | kept: the state bucket belongs to `bootstrap/state-backend`, which cleanup never touches |
| KMS and Secrets Manager | the data key enters its 7-day deletion window (X4 lists it as retained); the API-key secret is deleted without a recovery window (`recovery_window_in_days = 0` in cleanup mode; it holds only key digests) |
| API certificate and DNS records | the ACM certificate, its validation CNAME and the alias A record are destroyed (X3); T6 lists them before and after |
| Domain and hosted zone | kept: human-owned and outside Terraform (data source only); cleanup makes no Route 53 or ACM write call, and the destroy touches only the records Terraform created |

Preserved on purpose: the Git history (all inventories, deployment and pipeline evidence,
experiment raw results, archives and phase records), the remote state, the KMS key during its
window, and the human-owned domain registration and hosted zone (their charges continue: USD 0.50
per month for the zone plus the annual registration, until the human deletes them). The before and after inventories are written to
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
| ACM public certificate of the API hostname (non-exportable) | USD 0 (public certificates that are not exportable are free; list price, UNVERIFIED) |
| Route 53 records in the human-owned zone (validation CNAME; alias A with ingress) | USD 0 for the records; standard queries USD 0.40 per million, alias queries to the ALB free (list price, UNVERIFIED) |
| **Total** | **about USD 1.50 to 6.90** |

Paid by the human outside Terraform, and not removed by cleanup: the Route 53 hosted zone,
USD 0.50 per month plus its query charges (list price, UNVERIFIED), and the domain registration
(annual, auto-renew on).

**Phase 14 deploy 1** (`course.tfvars` as of Phase 14 work order 01) is the course defaults plus
`enable_nat`: add USD 0.050 per hour (USD 1.20 per day, USD 36.50 for a full month; toggle table
below). Left on for a whole month the NAT gateway alone exceeds the USD 25 bound, so deploy 1 is
meant to run only until the pipeline run and deploy 2 are done, followed by cleanup or a reviewed
change that turns `enable_nat` off.

**Phase 14 deploy 2** (`course.tfvars` as of repair 27) adds the services (4 tasks) and the ALB:
about USD 0.10 per hour (USD 2.5 per day) on top of deploy 1, about USD 3.8 per day for the whole
environment. See "Phase 14 deploy 2" above for the breakdown.

**Phase 15 cycle 1** (`course.tfvars` as of Phase 15 work order 01) adds the Neptune db.t4g.medium
writer: USD 0.093 per hour (USD 2.23 per day, USD 67.89 for a full month; Price List re-read
2026-11-19), about USD 6.0 per day for the whole environment. See "Phase 15 cycle 1" above.
Phase 15 work order 02 (same change set) adds query-worker at 1 (USD 0.59/day, flagged), eight
alarm metrics (autoscaling and latency, about USD 0.03/day) and a second query-api task only while
scaled out: about USD 6.65 per day for the whole environment. See "Phase 15 work order 02" above.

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
| `enable_neptune`, db.t4g.medium writer | USD 0.093 | USD 67.89 | Standard (Price List); + storage USD 0.10/GB-month, I/O USD 0.20/million, backup and snapshot storage USD 0.021/GB-month (Price List, re-read 2026-11-19); CPU credits USD 0.15/vCPU-h above baseline (Price List row for db.t3; t4g UNVERIFIED) |
| `enable_neptune`, db.r8g.large writer (graph reset generation 2, work order 74) | USD 0.276 | USD 201.48 | Standard (Price List, effective 2026-11-01, read 2026-11-26); not burstable (no CPU credits); same storage, I/O and snapshot rates; meant only for the load and the runs that need the graph, then scaled back ("After the load: scaling the writer back") |
| `enable_neptune` with `neptune_serverless`, minimum 1 NCU | about USD 0.16 | about USD 117 | Standard NCU rate UNVERIFIED (the Price List page returned only I/O-Optimized, USD 0.217/NCU-h) |
| `enable_emr` or one pipeline run: primary + 1 core m5.xlarge | USD 0.494 | USD 361 | 2 x (EC2 USD 0.192 + EMR USD 0.048) (Price List) + 2 x 64 GB gp3 at USD 0.08/GB-month (UNVERIFIED); at the maximum of 3 core/task nodes about USD 0.99/h |
| Amazon Bedrock, services (Claude Haiku 4.5, US inference profile; D3) | per token | n/a | USD 1 per million input and USD 5 per million output tokens (list price, UNVERIFIED, not re-read). One model call is bounded by `ragRuntime.maxInputTokens` 24000 and `maxOutputTokens` 2048, about USD 0.034; with `operations.maxWorkflowRetries` 2, at most 3 calls per call site and question, about USD 0.10. Only while `enable_services` serves queries |

### Per pipeline run: loader and embedding stages (estimates)

Fargate rates from the toggle table (vCPU USD 0.04048/h, GB USD 0.004446/h): 1 vCPU / 8 GB is
USD 0.0761/h (storage-loader and embed-enqueue in `course.tfvars` since Phase 15 work order 13;
1 vCPU / 4 GB, the variables.tf default, is USD 0.0583/h), 1 vCPU / 2 GB is USD 0.0494/h
(embed-work). Titan Text Embeddings V2: USD 0.02 per million input tokens (list price used by
rag's `estimatedUsdAtListPrice`, not re-read in this phase, UNVERIFIED). The tasks exist only
during a run. Bounds below use the Phase 15 values (embed-enqueue 900 s, embed-work sessions of
3600 s; 8 GB tasks; since work order 43 1200 s and 3300 s, which changes the bounds below by less
than USD 0.01). With voyage the embedding tokens are billed by Voyage AI (voyage-4-lite USD 0.02
per million tokens, the first 200M tokens free; decision-14), not Bedrock.

| Item | Course sample (typical, estimate) | Bound (every stage at its timeout) |
|---|---|---|
| record-run-manifest (8 GB) | about 1 minute: USD 0.001 | 600 s: USD 0.013 |
| metrics-load, name-index-load (8 GB) | about 5 minutes each: USD 0.013 | 2100 + 2100 s: USD 0.089 |
| embed-enqueue (8 GB) | about 5 minutes: USD 0.006 | 1200 s: USD 0.025 |
| neptune-load (only with `enable_neptune`; Neptune itself is the toggle row above) | about 5 minutes: USD 0.006 | 4800 s (course: `neptune_load_max_wait_seconds` 3600 + 900 + the 300 s start margin; work order 54): USD 0.101 (3000 s, USD 0.063, at the variables.tf default 1800) |
| embed-work (2 GB) | one session of a few minutes: USD 0.004 | 3 sessions of 3600 + 1200 + 60 + 300 = 5160 s: USD 0.21 |
| **Fargate subtotal** | **about USD 0.03** | **USD 0.34, or 0.44 with the course Neptune bound (0.40 at the default wait)** |
| Titan V2 tokens | a few hundred text units, about 0.1 million tokens: under USD 0.01 | 3 sessions x (`embed_work_max_input_tokens` 5,000,000 + overshoot 81,920) = 15.25 million tokens: USD 0.31. embed-enqueue also refuses a run whose estimate exceeds `embedding_max_estimated_tokens` (10 million, USD 0.20) before anything is queued, and the selection keeps at most 10,000 units |

So one run costs about USD 4 of EMR plus under USD 0.05 of loading and embedding for the course
sample, and at most about USD 0.75 of loading and embedding at every bound (Fargate 0.44 with the
course Neptune bound, at the rates above: 1 vCPU / 8 GB USD 0.0761/h, so 4800 s is USD 0.101;
plus Titan tokens 0.31). Interface endpoints or
the NAT gateway must be enabled for the run (toggle rows above); they dominate the non-EMR cost
while enabled (USD 0.05-0.11 per hour).

The 8 GB task size (flagged scale change) adds USD 0.0178 per task-hour over 4 GB: under USD 0.01
per run at the expected task times (about 20 minutes of storage-loader and embed-enqueue time in
all), about USD 0.053 at every bound (USD 0.0178/h x 10800 s: storage-loader 600 + 2100 + 2100 +
4800 = 9600 s with the course Neptune bound, plus embed-enqueue 1200 s; work order 54). One setting serves both inputs, so task size is not among
the per-input differences ("Course inputs": the globs, the export limit and the ER heap).

### Per run with the 10K and 50K inputs (estimates, UNVERIFIED)

From agent-report-18 section 1 (list prices not re-read in this change), with the Phase 15
embedding values (9,250 selected units, about 154 tokens each, at least 167 minutes of embed-work
at 60 Titan requests per minute):

| Item | 10K baseline (Neptune load, about 9,250 vectors) | 50K burst (no Neptune load, about 9,250 vectors) |
|---|---|---|
| EMR (transient cluster, 1-3 m5.xlarge core or task nodes plus the primary) | USD 0.30-0.80 | USD 0.80-2.50 |
| Fargate (loaders, enqueue, three embed-work sessions of up to an hour) | USD 0.25-0.35 | USD 0.30-0.50 |
| DynamoDB writes | USD 0.05-0.15 | USD 0.20-0.50 |
| Titan tokens (about 1.4 million) | about USD 0.03 | about USD 0.03 |
| S3 Vectors storage and PUTs (about 9,250 x 1024 float32, 40-60 MB) | under USD 0.05 | under USD 0.05 |
| Neptune I/O | USD 0.05-0.50 | none |
| Standing environment during the run (NAT, services, ALB, Neptune; about USD 6.65 per day) | 6-9 h: USD 1.65-2.50 | 6-11 h: USD 1.70-3.05 |
| **Total per run** | **about USD 2.40-4.40** | **about USD 3.00-6.60** |

Option (b) for 50K (a larger primary node, decision-08) adds the instance difference for the
transient cluster's lifetime only (for example r5.2xlarge instead of m5.xlarge for the primary;
price not re-read, UNVERIFIED) and is a separate plan and cost approval. The worst-case EMR time
is bounded by `emr_stage_timeout_minutes` (3 x 60 minutes).

A bounded demonstration (NAT, all six services at 1 task, ALB and Neptune for 3 hours, plus one
one-hour pipeline run) is therefore about USD 0.88 + USD 0.50 = USD 1.40 before Bedrock tokens.
Any always-on expensive tier alone exceeds the USD 25 bound, which is why each is a reviewed
toggle and `scripts/cleanup.sh` removes them afterwards.
