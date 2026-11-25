# Phase 15 work order 46: infra-engineer, voyage flip (Deploy B) plus review-19 findings 4-5

Issued by the orchestrator on 2026-11-25 under decision-14.

Status:
- Deploy A (bedrock state, b8e1019) is live (agent-report-80): the -v2 indexes exist, and the secret exists.
- The human wrote the Voyage key into the secret: one version, AWSCURRENT, checked through DescribeSecret metadata only.
- The human reports the training opt-out is done.
- rag-engineer's review-19 fixes 1-3 are in the working tree (agent-report-81) and go in the same commit.

**Only one agent runs at a time.**

## Task
1. **Voyage flip**, exactly the 23 value lines you listed in agent-report-78:
   - course.tfvars:159-161 → `"voyage"`, 10250, 10500;
   - `-v1"` → `-v2"` on the 5 index lines in each of the 4 config files.
   - Confirm the deployed config sha256 equals your predicted 14db9f8a58fcc0c312d1c4d4ade37f13792f528486c90de1035c31219e4c182f. If it differs, explain why.
2. **Review-19 finding 4** (variables.tf:1151): correct the token-overshoot wording for voyage (receiveBatchSize × 32,000).
3. **Review-19 finding 5** (locals.tf:230, README.md:716): replace the stale `AwsRuntime.scala engineFor` references with the current location (Composition.openEngine / Composition.service, AwsRuntime openers).
4. **Validation:** the tftests and script tests in the voyage state (P0 on the committed files now in voyage), then **`scripts/check.sh` once at the end**, with its exact summary in the report. The tree includes rag-engineer's work order 49 changes, so this is the full gate for the Deploy B commit.
5. **Expected Deploy B plan** (from code; do not run plan.sh):
   - key injection into query-api, query-worker and embed-work;
   - the execution-role ReadVoyageApiKey grant;
   - the vector data-plane grants moving to -v2;
   - task definitions, config object, state machine, services.
   - Confirm that no stateful resource is replaced and the v1 indexes stay.
6. Do not run plan.sh.

## Limits
- Write only infra/** and scripts/**. No apply. Read-only aws-mcp only.
- Never print the client CIDR, budget address or any credential, and never read the secret value.
- Return the common report contract.
