# Phase 12 work order

Owning agent: `infra-engineer` (`infra/**`, `scripts/**`). Reviewer: `code-reviewer` (read-only). Gate: the human architect. Source: the course specification, "Phase 12: create the AWS infrastructure in Terraform".

## Work order (verbatim from the specification)

```text
Use the infra-engineer agent to create the ScholarChain AWS infrastructure under infra/terraform and the approved operational scripts under scripts.

Required Terraform modules or equivalent organization:

1. Foundation
- Provider versions pinned.
- Remote state design documented.
- Required tags.
- Budget and cost-allocation tags where course accounts allow.

2. Network
- VPC in at least two Availability Zones.
- Public subnets only for approved ingress components.
- Private application and data subnets.
- Route tables, NAT or controlled egress, and VPC endpoints where justified.
- Security groups chained by service role rather than broad CIDR access.

3. Identity and encryption
- Least-privilege roles for EMR, ECS tasks, Step Functions, deployment execution, loaders, and runtime readers.
- Separate runtime and deployment permissions.
- KMS keys or approved AWS-managed encryption choices.
- Secrets Manager records referenced by ARN, never secret values in Terraform source or plans.

4. Data lake
- Raw, curated, graph, RAG, artifact, log, and report S3 buckets or prefixes.
- Versioning where needed.
- Encryption, public-access blocking, lifecycle rules, and deletion safeguards.
- Glue catalog resources when used.

5. EMR
- Hadoop and Spark applications.
- Managed scaling or instance-fleet policy.
- Log and bootstrap configuration.
- Bounded default capacity.
- Spot task capacity only when failure behavior is handled.

6. DynamoDB
- Required tables and indexes.
- On-demand or autoscaled provisioned capacity with justification.
- Point-in-time recovery where appropriate.

7. Neptune
- Cluster or serverless configuration.
- Subnet and parameter groups.
- Encryption, backups, deletion protection for non-ephemeral environments.
- Loader role and read-only runtime role.

8. S3 Vectors
- Vector bucket resources.
- Index resources for every required index.
- Encryption, tags, and access policies.
- Use current Terraform provider resources supported at implementation time and pin the provider version.

9. Optional OpenSearch
- Deploy only when used by an implemented and evaluated hot or hybrid tier.
- Define access, encryption, logging, and capacity policy.

10. Runtime compute
- ECR repositories with immutable Git SHA tags and scan-on-push.
- ECS cluster and Fargate task definitions.
- Services for query, graph retrieval, vector retrieval, ranking, answer synthesis, verification, and workers, or a justified consolidation that preserves independent scaling where needed.
- Internal service discovery and approved ingress.

11. Workflow and messaging
- Step Functions state machines.
- SQS queues and dead-letter queues.
- EventBridge rules when used.

12. Observability
- CloudWatch log groups.
- Dashboards and alarms.
- Metrics for EMR, ECS, SQS, Neptune, DynamoDB, S3 Vectors clients, API latency, LLM usage, and errors.

13. Cost and safety
- Bounded defaults.
- Environment-specific variable files without secrets.
- Deletion protection for stateful resources in persistent environments.
- Explicit cleanup mode for the course environment.

Required scripts:
- plan.sh
- deploy.sh
- rollback.sh
- smoke-test.sh
- run-bounded-pipeline.sh
- cleanup.sh

Script requirements:
- bash strict mode.
- No interactive prompts inside agent-run scripts.
- Refuse dirty source trees before deployment.
- Tag images by Git SHA.
- Print greppable step markers.
- Verify the deployed revision.
- Fail loudly with evidence.
- Never hide terraform plan output.
- Cleanup requires explicit human invocation and lists affected resources before deletion.

Run terraform fmt -check, terraform validate, a non-destructive plan, shell syntax checks, and security scans selected by the team.
Present the complete plan summary, add/change/destroy counts, estimated high-cost resources, stateful replacements, IAM changes, and required human actions. Do not apply.
```

Gate (from the specification):

- Terraform plan contains no unexplained destroy or replacement of stateful resources.
- IAM policies are scoped to actual resources and actions.
- Buckets and databases are not public.
- Default capacity is bounded.
- Secrets do not appear in source or plan output.
- Human reviews and signs the plan before any apply.
- Code reviewer approves the infrastructure diff.

## Human decisions recorded at phase start (2026-11-08)

| Decision | Answer |
|---|---|
| Credentials for the non-destructive plan | The read-only profile named by `SCHOLARCHAIN_AWS_READONLY_PROFILE`, with a **local** backend for this phase only. The S3 remote-state design is documented, not initialized, because the state bucket does not exist yet. |
| Region and environment | `us-east-1`, environment `course` |
| Cost bound | **USD 25 per month** for the project |

## Orchestrator sequencing

1. **infra-engineer** authors Terraform and scripts, runs fmt, validate, checkov, shellcheck, `bash -n`, and the non-destructive plan, and reports. It does not apply.
2. **code-reviewer** reviews the infrastructure diff and the plan summary read-only. It returns `APPROVE` or `REQUEST_CHANGES`.
3. **Repair loop:** findings are routed to infra-engineer, or to the owning agent when a finding is outside `infra/**` and `scripts/**`. Each loop is recorded as `repair-NN.md`. The code-reviewer re-reviews until `APPROVE` or human escalation.
4. The human reviews and signs the plan. **No apply in this phase.** Apply and deployment are Phase 14 (deploy-engineer).

## Orchestrator constraints added to the work order

### Repository state at the start of the phase

- Phase 11 is ratified and committed (`02ce5bf` human-gate). The aws-mcp switch is committed (`26e878b`). The tree is clean.
- `infra/terraform/` holds only `.gitkeep`. `scripts/` is empty.
- Tooling on this machine: Terraform v1.17.1, checkov, shellcheck, AWS CLI, and Docker. tflint, tfsec, and trivy are not installed. `SCHOLARCHAIN_AWS_READONLY_PROFILE` is set in the environment. Never print its value or any credential.
- Memory is about 11 GB. Do not start sbt unless the Stop-hook test marker requires it, and then run only one sbt process.

### What the infrastructure must serve (read these instead of guessing)

- The runtime configuration contract is the `SCHOLARCHAIN_*` environment variables that the modules read: buckets (raw, curated, graph, RAG, logs, reports), the vector bucket, eight DynamoDB tables (`RUN_LEDGER`, `ARTIFACT_REGISTRY`, `ENTITY_LINK_CACHE`, `EVIDENCE_BUNDLE`, `IDEMPOTENCY`, `QUERY_JOB`, `QUERY_SESSION`, `RESEARCHER_METRIC_CACHE`), the embedding and query-job queues with their DLQs, Neptune writer and reader endpoints, the Neptune bulk-load role ARN, the API keys document (a Secrets Manager reference), and the Bedrock model IDs. Find them with `grep -rhoE '"SCHOLARCHAIN_[A-Z0-9_]+"' modules`. Derive table keys and indexes, vector index names, dimensions and distance metric, queue semantics, and S3 prefixes from `modules/core`, `modules/storage` (including `storage/vectors`, the DynamoDB adapters, and the Neptune loader), `modules/rag`, `modules/services`, and `datasets/dataset-manifest.yaml`. Cite the source file for each derived value. If a value is not determinable from the repository, make it a variable and list it under ASSUMPTIONS. Never edit those modules.
- One services image (`packaging/services/Dockerfile`, owner build-engineer) serves every microservice. The ECS task definition supplies the main class as the container command. Find the `*Main` objects under `modules/services`. The image is tagged with the Git SHA by `sbt dockerLocal`.
- Hadoop and Spark job artifacts come from `sbt packageJobs`.

### Cost bound: USD 25 per month

USD 25 per month is far below the always-on price of the full stack. A NAT gateway, Neptune (serverless or provisioned), an EMR cluster, interface VPC endpoints, and always-on Fargate services each approach or exceed it alone. Design for this budget:

- **Bounded, off-by-default expensive tiers.** Use explicit toggle variables (for example `enable_neptune`, `enable_emr`, `enable_nat`, `enable_services`, `enable_interface_endpoints`). The `course` defaults leave expensive always-on resources disabled or at zero (ECS desired count 0, no standing EMR cluster, so EMR runs as a transient cluster or job-scoped definition started by the bounded pipeline). A bounded run or demo enables them through a reviewed variable change, and cleanup removes them afterwards. Every resource the work order requires must still be fully defined in code and must be validated with every toggle on.
- Prefer zero-idle-cost choices where they do not weaken security: S3 and DynamoDB gateway endpoints, DynamoDB on-demand, and S3 Vectors (pay per use). Justify any standing hourly resource.
- An AWS Budget of USD 25 per month, with alerts at forecast and actual thresholds. The notification address is a variable with no default, supplied at plan time (`TF_VAR_...`). It must never be committed.
- The report must include a cost table: the estimated monthly cost with the `course` defaults, and the hourly cost of each toggle when enabled (EMR, Neptune, NAT, Fargate per service, interface endpoints). State the estimation source and method, and mark figures as estimates.

### Plan

- Use a local backend for this phase only (for example `terraform init` with a local backend override or `-backend=false` plus a separate local-state plan directory, whichever `scripts/plan.sh` documents). Keep the S3 and DynamoDB-lock remote-state configuration in code and documentation, ready for the deploy path. Do not create the state bucket.
- Run the plan through `scripts/plan.sh` with `AWS_PROFILE` taken from `SCHOLARCHAIN_AWS_READONLY_PROFILE` and Region `us-east-1`. Plan both the `course` defaults and, if feasible, an all-toggles-on variant, so that reviewers see every resource. Report add, change, and destroy counts for each, plus the plan file's checksum.
- Plan output, the plan file, and any state stay out of Git (generated paths). Verify that no secret value appears in the plan output. If the plan cannot run (for example because of a permissions gap in the read-only principal), report the exact error and continue with fmt, validate, and scans. Do not request broader credentials.

### Scripts

- Write the six required scripts. Phase 13 adds `check.sh`, `package.sh`, `run-experiment.sh`, and `archive-evidence.sh`. Do not write those now unless a Phase 12 script strictly needs a shared helper (for example `scripts/lib/common.sh`).
- Follow the operational script contract in `docs/agents.md` section 7. `deploy.sh` refuses a dirty tree and requires the recorded human approval of the plan checksum. `cleanup.sh --dry-run` makes no mutation and lists targets first. `run-bounded-pipeline.sh --local` makes no cloud calls. `rollback.sh` has a rollback gate. `smoke-test.sh` verifies the deployed revision against the Git SHA.
- Do not execute `deploy.sh`, `rollback.sh`, `cleanup.sh`, or cloud-mode `run-bounded-pipeline.sh`. You may run `bash -n`, shellcheck, `--help`, `cleanup.sh --dry-run` only if it is guaranteed read-only, and `run-bounded-pipeline.sh --local` only if it needs no cloud access.

### Guard notes

- `command -v` is refused by the guard (wrapper with an unresolved option). Use `which`.
- Write long, brace-heavy files with the Write tool, not Bash heredocs.
- Cloud inspection is read-only and goes only through aws-mcp `aws___run_script` with literal `call_boto3` calls, or through read-only AWS CLI. Each aws-mcp call raises a human prompt, so use them sparingly (for example to confirm S3 Vectors and Neptune Serverless availability or the account ID).

### Boundaries and evidence

- Write only under `infra/**` and `scripts/**`. Changes needed elsewhere (`.gitignore` entries for `.terraform/`, plan files or state go to build-engineer; constitutional changes go to factory-engineer) are returned **once** as `BLOCKED-ON`, after all independent work is done, listing every dependency.
- Report the exact output of every validation command, with pass and fail counts for checkov and shellcheck. Disclose each checkov skip with a justification, or as a finding left open. A command is reported as passing only when its successful output was observed in that run.
- Do not commit, tag, or push.
