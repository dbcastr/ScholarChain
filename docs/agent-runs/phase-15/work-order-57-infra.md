# Phase 15 work order 57: infra-engineer, fix review-21's three minor documentation findings

Issued by the orchestrator on 2026-11-25. The human asked for all three findings to be fixed before the commit. This supersedes the deferral proposed in decision-15.

Same working tree: keep the work order 53 and 54 changes. **Only one agent runs at a time.**

## Findings (review-report-21)
1. infra/terraform/README.md:1031 still says `pipeline_timeout_minutes` is "at most 720 by this project's validation". The cap is now 10-750 (variables.tf:857).
2. The worst-case cost figures still use the 2700 s Neptune bound (3000 s with the start margin): course.tfvars:188-189 and README.md:2302, :2305, :2315. In course the Neptune state bound is now 4800 s.
   - Recompute from the code:
     - storage-loader bounds: 9600 s, or 10800 s with embed-enqueue's 1200 s;
     - about USD 0.053 for the extra 4 GB;
     - neptune-load about USD 0.101;
     - Fargate subtotal with Neptune about USD 0.44.
   - Use the README's own rates and state them.
3. The "shared by" list for storageRuntime.load.maxRecords is incomplete. It omits:
   - vector-load (modules/storage LoaderCommands.scala:688);
   - embed-enqueue's fallback when `--max-export-records` is omitted (modules/rag EmbeddingCommands.scala:235);
   - rag `loadBatch` = min(maxRecords, maxEnqueuePerRun) (EmbeddingPipeline.scala:57).

   **Fix it in both README.md:169 and the config comment** (deployed course config). Re-copy the 10k input byte-identically, regenerate the 50k input per rule C1, and report the new config sha256 values. Keep the comment free of the literal input-name tokens, as you did in work order 53.

## Validation
- Targeted tests (test-config-course-inputs, test-terraform-course-inputs, test-script-docs, test-terraform-embedding-provider).
- Then **`scripts/check.sh` once at the end**, with its exact summary.
- Confirm that the only non-comment change in the config files is still `maxRecords: 1500000`.

## Limits
- Write only infra/** and scripts/**. No plan.sh, no apply, no commit, no concurrent sbt. Never print credentials.
- Return the common report contract, including the new config sha256 values.
