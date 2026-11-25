# Phase 15 work order 45: infra-engineer, Deploy A (bedrock-state) variant of the course environment, and worker concurrency

Issued by the orchestrator on 2026-11-24 under decision-14. Inputs: agent-report-75 (your deploy-ordering approval point 1), agent-report-76 (rag risk: concurrency 4 gives ≤ 4 texts per Voyage request), agent-report-77.

**Only one agent runs at a time.**

## Why
Terraform creates the Voyage secret empty, and ECS cannot start tasks whose secret has no value. So the first apply of this change set must be bedrock-state:
- it creates the secret and the -v2 indexes;
- it injects no key;
- services keep serving the Titan v1 vectors.

The human then writes the key. A later small voyage-flip commit (work order 46) becomes Deploy B.

## Task
1. **Course environment in bedrock state** (the tested P2 shape):
   - `embedding_provider = "bedrock"` in environments/course.tfvars;
   - the -v1 index names in infra/config/scholarchain-config-course.yaml and the 3 byte-identical input files;
   - the bedrock targets satisfying your ≤ 9,900 guard. Keep 9,250 and the matching hard bound, as before decision-14. The 10250 / 10500 values move to the voyage-flip commit;
   - anything else the bedrock-state tree needs for your preconditions.
   - Make the voyage flip a clean, small, documented diff. List exactly which lines work order 46 will change back.
2. **Worker concurrency (optional; your call with justification).** rag-engineer suggests `embeddingWorker.concurrency: 10`, so that one receive batch becomes one Voyage request (rag worst case 320 s per batch).
   - Check the core visibility rule (`ceil(receiveBatchSize / min(concurrency, receiveBatchSize))` in the course YAML comments).
   - Check the Bedrock pacing implications: the shared limiter keeps Titan at 60 requests per minute regardless.
   - If you change it, decide whether it belongs in this commit or in work order 46.
3. **Validation:** the tftests and script tests for the bedrock state, then **`scripts/check.sh` once at the end**, with its exact output in the report. This is the full-gate run for the commit, and the tree now includes the rag, services, storage, core and build changes, so all 12 gates should pass. Also report the resulting deployed-config sha256.
4. Do not run plan.sh.

## Limits
- Write only infra/** and scripts/**. No apply. Read-only aws-mcp only.
- Never print the client CIDR, budget address or any credential.
- Return the common report contract.
