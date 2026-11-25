# Phase 15 agent report 82: infra-engineer, voyage flip (Deploy B) plus review-19 findings 4-5 (work order 46)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- Orchestrator verification:
  - `git diff -U0` of the deployed config shows exactly the 5 index lines (-v1 → -v2);
  - course.tfvars shows exactly provider voyage, target 10250, max_units 10500;
  - deployed config sha256 02091909aa85ddf4c5fb4a8fba37785116393fdf5020a8ae9bb35205429dcec9;
  - full tracked diff over modules, infra and scripts, including the work order 49 rag changes: sha256 e8340369d7a623fe806467da518be1ae95c6e971085a337a989530e7fd318a12, plus 2 new rag test files.

STATUS: COMPLETE
OWNER: infra-engineer

## Change (infra only; modules untouched)
- **Flip, 23 value lines:**
  - course.tfvars:159-161 → `"voyage"`, 10250, 10500;
  - 5 index lines → -v2 in the deployed file and the 10k/50k/samples inputs. The 10k input is byte-identical to the deployed file.
- **Finding 4 (variables.tf, `embed_work_max_input_tokens` description):** the overshoot is now stated per provider: bedrock 10 × 8192 = 81,920; voyage 10 × 32,000 = 320,000. Checked against EmbeddingCommands.scala:648/787 and EmbeddingModelVersion.scala:53/80.
- **Finding 5 (locals.tf about :229, README about :716):** the references now point to Composition.openEngine, reached from Composition.service and openWorker, with AwsRuntime's Openers.
- **Config sha:** 02091909…, not the 14db9f8a… predicted in agent-report-78. The prediction could not be reproduced and was probably computed on a pre-final draft. The committed file is byte-identical to the test's own voyage state builder (P1). Use 02091909… as authoritative.

## Validation
- test-terraform-embedding-provider.sh 47/0. P0 now checks the committed voyage state; P2/P3 check the bedrock state in copies; P5 mutations fail as intended.
- **`scripts/check.sh`: RESULT PASS, all 12 gates passed** (target/check/20261125T030945Z-40813b11d7c9; G5 901 s, G9 1346 s).
  - sbt: 402, 402, 159, 507, rag 445, 224, 125, 15, 137, 286, 5, all 0 failed; checkDeployConfig OK, sha 02091909….
- checkov: 810 passed, 0 failed, 30 skipped.

## Expected Deploy B plan (from code; UNVERIFIED until plan.sh)
- **Key injection:** SCHOLARCHAIN_VOYAGE_API_KEY (valueFrom the secret) into query-api, query-worker and embed-work only.
- **IAM:**
  - execution-role `ReadVoyageApiKey` (GetSecretValue on that one secret; iam.tf:103);
  - S3 Vectors data-plane grants move -v1 → -v2 (loader, query-api, query-worker);
  - **Titan InvokeModel removed** from the loader and the runtime roles under voyage; Haiku synthesis and verification stay.
- **Other:** new task-definition revisions for all families (shared env provider=voyage, model voyage-4-lite); new config object key; state machine and services updated.
- No index replaced (v1 and v2 both via for_each, unchanged); the secret is unchanged; no DynamoDB, Neptune, bucket or KMS change. enable_nat is already true.

## Risks
- Smoke runs against the empty -v2 indexes, so semantic context is empty until the first Voyage run.
- The queued Titan messages must be purged before p15-10k-05 (max-dead-letters 0).
- Switching back to bedrock needs its own plan and apply, because the Titan grants are removed. This is intended.
