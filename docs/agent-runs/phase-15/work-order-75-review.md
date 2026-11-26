# Phase 15 work order 75: code-reviewer, review the plan A change and the db.r8g.large plan B specification

Issued by the orchestrator on 2026-11-26 after agent-report-102.
- **Scope:** read-only review of the uncommitted infra/** and scripts/** diff against HEAD 8157b54 (sha256 ab8aab8714fe6ed5e771fa02c4284ed2d0a2298068cbff4cb3ac11f36fd5988d).
- **Focus:**
  1. **Plan A safety:** is `neptune_deletion_protection = false` the only effective change, with no Neptune instance or class change, no stateful deletion, and the expected plan in agent-report-102 credible?
  2. **The class validation in variables.tf:** correct, with no break for cleanup_mode, serverless or other code paths, and tests that bite.
  3. **Plan B specification:**
     - do the three lines give exactly the 4 documented stateful replacements?
     - is r8g.large orderable and compatible with the parameter group family (per the agent's evidence)?
     - is the high-cost flag expected?
  4. **README accuracy:**
     - the procedure steps, the cost figures, the scale-back path and apply_immediately;
     - the loadParallelism reasoning (MEDIUM = vCPUs/2 = 1 thread on 2 vCPUs) against the AWS loader docs.
  5. **Ownership.**
- No sbt or check.sh (the agent's check.sh passed: target/check/20261126T010742Z-8157b5427a17). Do not run gated scripts.
- Return APPROVE or REQUEST_CHANGES with file:line findings.
