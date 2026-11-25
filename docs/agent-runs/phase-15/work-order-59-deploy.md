# Phase 15 work order 59: deploy-engineer, deploy 9 (10K rerun fix), sent in the prompt only (/deploy)

Issued by the orchestrator on 2026-11-25 after the human said "deploy". It was kept out of the tree so the deploy could run on a clean tree, and archived afterwards.

- **Deploy target:**
  - commit f94571963fbe0bae69dd8ff4ae8420715252b871, at HEAD 84b794c "plan approval 9", which adds only plan-approval-9.md;
  - plan 5ef85b95efe9cd67062983bce62678235ee94d896afb68f99c10ae307a09445c (agent-report-90);
  - course / 577638354140 / us-east-1, cost bound USD 20.
- **Gates checked by the orchestrator:**
  - clean tree;
  - plan from scripts/plan.sh;
  - review-reports 21 and 22 APPROVE;
  - check.sh PASS;
  - local image present;
  - environment variables present.
- **Run:** only scripts/deploy.sh, smoke-test.sh, and rollback.sh for this deploy only. No edits, no commit, no destructive repair, no credentials printed.
- **Verify:**
  - the apply summary;
  - the image digest against the running tasks;
  - 9 families on the new revision with voyage/voyage-4-lite, and the Voyage secret in exactly query-api, query-worker and embed-work;
  - the live NeptuneLoad and execution timeouts;
  - config key b5803b33…;
  - smoke results;
  - the outputs.json sha256.
