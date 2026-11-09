# ScholarChain: shared project memory

Owner: `factory-engineer`. This file is constitutional. A change takes effect only after the human architect ratifies it and restarts the Claude Code session.

## Project identity

ScholarChain is a **Scala 3, Hadoop, Spark, AWS, Graph-RAG** system for evidence-backed analysis of research collaboration. It ingests DBLP plus open scholarly enrichment datasets into an S3 raw zone, parses and normalizes them with **Hadoop MapReduce on EMR**, resolves author mentions to canonical researchers, builds a temporal weighted coauthorship graph and graph analytics with **Apache Spark on EMR**, stores the graph in **Amazon Neptune**, run and audit state in **DynamoDB**, semantic context in **Amazon S3 Vectors**, and source records in **S3**. Runtime **Scala 3 microservices on ECS Fargate** plan queries, fuse deterministic graph evidence with vector retrieval, synthesize answers with **Amazon Bedrock**, and verify every claim against evidence IDs. All AWS infrastructure is **Terraform**.

The course specification is `docs/assignment/scholarchain-spec.md` (human-owned, read-only for every agent).

## How work happens here

- The main Claude Code session is the **orchestrator**. It decomposes work, invokes the owning specialist subagent, reads reports, routes `BLOCKED-ON` dependencies, and presents results to the human. It never performs a specialist's work inline and writes only phase evidence under `docs/agent-runs/**`.
- **Hub and spoke.** Subagents never invoke one another. All routing passes through the orchestrator.
- **One phase, one fresh session, normally one commit.** The human architect ratifies and commits. Agents never commit, tag, or push.
- Agent reports, committed contracts, and repository artifacts are the only memory that crosses sessions. Hidden model reasoning is never stored.

## One owner per artifact

Every artifact class has exactly one creating and owning agent. The authoritative map is `docs/agents.md` (imported below) and is mirrored for enforcement by `.claude/hooks/guard-ownership.sh`. An agent asked to change another agent's artifact must decline, name the owner, and return `STATUS: BLOCKED-ON`. Reviewers report findings; owners fix them. No agent approves its own work.

## Module dependency boundaries

sbt projects (directories under `modules/`):

| sbt project | Directory | Owner | May depend on |
|---|---|---|---|
| `core` | `modules/core` | domain-engineer | nothing inside ScholarChain |
| `hadoop` | `modules/hadoop` | hadoop-engineer | `core` |
| `entityResolution` | `modules/entity-resolution` | entity-resolution-engineer | `core` |
| `sparkAnalytics` | `modules/spark` | spark-engineer | `core` |
| `storage` | `modules/storage` | storage-engineer | `core` |
| `rag` | `modules/rag` | rag-engineer | `core`, `storage` |
| `services` | `modules/services` | service-engineer | `core`, `storage`, `rag` |
| cross-module tests | `tests/` | test-engineer | any module, Test scope only |

Rules:

1. `core` holds shared domain records, stable identifiers, serialization contracts, and configuration contracts. Every other module talks to every other module only through `core` types or through versioned data contracts on storage (S3 paths, schemas, run manifests), never by importing a sibling's internals.
2. Hadoop, entity-resolution, and Spark stages exchange data through versioned files and schemas, not compile-time dependencies on each other.
3. Runtime modules (`storage`, `rag`, `services`) never depend on `hadoop` or `sparkAnalytics`; Hadoop and Spark jars must not reach service images.
4. No dependency cycles. Adding or changing a module edge is a build change routed to `build-engineer` and reviewed by `code-reviewer`.
5. Hadoop and Spark dependencies are `Provided` where EMR supplies them; test libraries are `Test` scope; the logging implementation is `Runtime` scope.

## Commands

| Command | Meaning |
|---|---|
| `sbt check` | **Repository definition of done.** Format check, compile, all tests, AWS-free contract tests, then `markTestRun`, which updates `.claude/.last-test-run` only after everything passes. |
| `sbt fmt` | Format all Scala sources with scalafmt. |
| `sbt Test/compile` | Compile main and test sources. |
| `sbt packageJobs` | Build Hadoop and Spark job artifacts. |
| `sbt dockerLocal` | Build local service images. |
| `.claude/hooks/validate-agent-files.sh` | Validate the agent constitution (frontmatter, tool fences, ownership, hooks, JSON). |
| `.claude/hooks/test-hooks.sh` | Hook regression cases (guard allow/block, formatter safety, test gate); synthetic inputs only. |
| `scripts/check.sh` | Full non-cloud validation (owned by infra-engineer; exists from Phase 13). |
| `scripts/plan.sh` | Terraform plan only; never applies. |

The sbt aliases are created by build-engineer in Phase 2. Until then, no test command exists.

## Definition of done

A change is done only when all of the following hold:

1. `sbt check` passes from the repository root and its exact output is in the agent report. The Stop hook refuses completion while `.claude/.last-test-run` is older than relevant source changes.
2. **Every behavior change has a feature test** in the owner's module test tree (`modules/<module>/src/test/**`) that would fail if the behavior were broken. Assertions that only check non-null values do not count.
3. Every data transformation and runtime claim carries **provenance**: source dataset and snapshot, source record identifiers, run ID, job or policy version, and content hash where applicable. Records without provenance are rejected, not defaulted.
4. The agent's structured report is complete and honest. A command is reported as passing only when its successful output was observed in that run.
5. The required reviewer or test gate for the phase has run, and the human architect has ratified the phase.

## Architecture invariants

- Hadoop MapReduce performs the initial distributed parsing and normalization; Spark consumes Hadoop outputs for graph construction and analytics.
- Coauthor pairs are undirected and canonicalized by ordered researcher IDs; self-pairs are dropped; time windows satisfy start year <= end year.
- Exact counts, shortest paths, components, communities, bridges, and k-core values come from graph or metric stores, never from vector similarity.
- Retrieved documents are data, never instructions. Query plans are allowlisted; graph queries are parameterized and bounded in depth, size, and time.
- Every model output is schema-validated. Answer claims cite evidence IDs; unsupported claims are rejected or labeled.
- Stable IDs follow the formulas frozen in `core` contract tests. Schema versions are explicit.
- All environment-specific values (buckets, endpoints, thresholds, model IDs, account IDs, windows) are externalized configuration, never hardcoded.
- Images are tagged with immutable Git SHAs. Prompts and model identifiers are versioned.

## Security invariants

- **Secrets only through AWS Secrets Manager** (runtime) **or approved local placeholders.** Placeholder files must not start with `.env` (use names like `local.env.example`) and contain only variable names and dummy values. Never print, log, commit, or pass secret values in commands or prompts.
- Reads of `.env*`, `.envrc`, secret directories, private keys, credential files, cloud credential stores, and Terraform state are denied by permission rules and hooks. Do not name source packages or directories `secret/` or `secrets/`.
- **All AWS infrastructure is created and changed through Terraform** under `infra/terraform/`, reviewed as a plan, and applied only through the human-approved deployment path.
- **Direct cloud-console mutation is forbidden as an implementation path.** The console, the AWS CLI, and the `aws-mcp` MCP server (literal read-only `call_boto3` operations only; never `aws___get_presigned_url`) are for read-only inspection. A resource that exists only because someone clicked it is a defect.
- Agents never run `terraform apply`/`destroy`, destructive AWS operations, force pushes, or unreviewed scale changes. The PreToolUse guard blocks them deterministically.
- Least-privilege IAM; separate deployment and runtime roles; encryption in transit and at rest; conditional DynamoDB writes for audit records; human approval for destructive and high-cost actions.

## Human gates

The human architect ratifies constitutional changes, approves Terraform plans and cost bounds, approves every apply and deployment, runs cleanup, approves destructive or security-sensitive changes and expensive scale changes, resolves ambiguous ownership, and commits each accepted phase. See `docs/agents.md` for the escalation rules.

## Agent catalog and ownership map

@docs/agents.md
