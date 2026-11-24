# Phase 15 decision 12: defer the review-report-17 minors; 10K rerun next (recorded by the orchestrator, 2026-11-24)

- Code-reviewer returned APPROVE for the work-order 27-30 change set (combined diff 685f42ee…). It reported 3 minor documentation findings:
  - experiments/README.md:172 and :829 (experiment-engineer);
  - infra/terraform/README.md:117 (infra-engineer).
- The orchestrator recommended deferring them: fixing them would invalidate the 12/12 check.sh run on this tree. **The human chose "Lets do the 10k rerun"** without requesting the fixes, so they are deferred to the next fix batch.
- Deferred human decisions:
  - an exclusion-share bound (agent-reports 60 and 62);
  - the b-pipeline-burst manifest note (only if B is still planned).
- Deadline context: submission is due Wednesday 2026-11-25, 23:00 CST. The 10K rerun gets one attempt.
- Not decided here: the scope cuts the orchestrator proposed (50K, B, C collection, the ORCID follow-up) and documentation timing; the human said to hold off on documentation for now.
